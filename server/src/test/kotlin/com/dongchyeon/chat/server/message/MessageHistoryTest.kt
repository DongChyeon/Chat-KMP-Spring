package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.server.room.TestUser
import com.dongchyeon.chat.shared.CursorPage
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.message.MessageResponse
import com.dongchyeon.chat.shared.message.MessageType
import com.dongchyeon.chat.shared.room.RoomResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// 메시지 이력 (ADR 0039, 0050, 0051). 텍스트 메시지는 MessageService로 바로 저장한다. 전달은 RealtimeMessageTest가 본다
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class MessageHistoryTest(
    @LocalServerPort port: Int,
    @Autowired private val messageService: MessageService,
) {
    private val api = RoomTestClient(port)

    @Test
    fun `최신 페이지부터 최신순으로 받고 커서로 이전 페이지를 이어 받는다`() {
        val owner = api.newUser()
        val room = createGroup(owner)
        val ids = (1..5).map { say(owner, room, "m$it") }

        val first = page(api.history(owner, room, size = 2))
        assertEquals(listOf(ids[4], ids[3]), first.items.map { it.id })
        val second = page(api.history(owner, room, cursor = assertNotNull(first.nextCursor), size = 2))
        assertEquals(listOf(ids[2], ids[1]), second.items.map { it.id })
        val last = page(api.history(owner, room, cursor = assertNotNull(second.nextCursor), size = 2))
        assertEquals(listOf(ids[0]), last.items.map { it.id })
        assertNull(last.nextCursor)
    }

    @Test
    fun `나중에 참여한 사람은 참여하기 전 메시지를 보지 못하고 자기 JOIN부터 본다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val room = createGroup(owner)
        say(owner, room, "들어오기 전")
        api.join(guest, room)
        val after = say(owner, room, "들어온 뒤")

        val items = page(api.history(guest, room)).items

        assertEquals(listOf(MessageType.TEXT, MessageType.JOIN), items.map { it.type })
        assertEquals(after, items.first().id)
        assertEquals(3, page(api.history(owner, room)).items.size) // 방장은 전부 본다
    }

    @Test
    fun `나갔다 다시 참여하면 나가기 전 대화와 나가 있던 동안의 대화가 보이지 않는다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val room = createGroup(owner)
        api.join(guest, room)
        say(guest, room, "나가기 전")
        api.leave(guest, room)
        say(owner, room, "나가 있던 동안")
        api.join(guest, room)

        val items = page(api.history(guest, room)).items

        assertEquals(listOf(MessageType.JOIN), items.map { it.type })
        assertEquals(guest.id, items.single().senderId)
    }

    @Test
    fun `1대1 방이 되살아나면 나갔던 사람에게만 이전 대화가 보이지 않는다`() {
        val me = api.newUser()
        val partner = api.newUser()
        val room = Json.decodeFromString<RoomResponse>(api.createDirect(me, partner.id).body()).id
        say(me, room, "안녕")
        api.leave(me, room)
        say(partner, room, "어디 갔어")
        api.createDirect(partner, me.id) // 되살리기 (ADR 0026)

        assertEquals(emptyList(), page(api.history(me, room)).items)
        assertEquals(
            listOf(MessageType.TEXT, MessageType.LEAVE, MessageType.TEXT),
            page(api.history(partner, room)).items.map { it.type },
        )
    }

    @Test
    fun `after로 그 id 뒤부터 오래된 순으로 받고 커서로 이어 받는다`() {
        val owner = api.newUser()
        val room = createGroup(owner)
        val ids = (1..5).map { say(owner, room, "m$it") }

        val first = page(api.history(owner, room, after = ids[0], size = 2))
        assertEquals(listOf(ids[1], ids[2]), first.items.map { it.id })
        val last = page(api.history(owner, room, cursor = assertNotNull(first.nextCursor), size = 2))
        assertEquals(listOf(ids[3], ids[4]), last.items.map { it.id })
        assertNull(last.nextCursor)
    }

    @Test
    fun `after가 경계보다 앞이어도 참여하기 전 메시지는 내려가지 않는다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val room = createGroup(owner)
        say(owner, room, "들어오기 전")
        api.join(guest, room)
        val after = say(owner, room, "들어온 뒤")

        val items = page(api.history(guest, room, after = 0)).items

        assertEquals(listOf(MessageType.JOIN, MessageType.TEXT), items.map { it.type })
        assertEquals(after, items.last().id)
    }

    @Test
    fun `참여 중이 아니면 403`() {
        val owner = api.newUser()
        val stranger = api.newUser()
        val leaver = api.newUser()
        val room = createGroup(owner)
        api.join(leaver, room)
        api.leave(leaver, room)

        api.assertError(api.history(stranger, room), 403, ErrorCode.NOT_ROOM_MEMBER)
        api.assertError(api.history(leaver, room), 403, ErrorCode.NOT_ROOM_MEMBER)
    }

    @Test
    fun `잘못된 요청은 400`() {
        val owner = api.newUser()
        val room = createGroup(owner)
        val roomCursor = Base64.getUrlEncoder().withoutPadding().encodeToString("v2:0:5".toByteArray())

        api.assertError(api.history(owner, room, cursor = "garbage"), 400, ErrorCode.INVALID_CURSOR)
        api.assertError(api.history(owner, room, cursor = roomCursor), 400, ErrorCode.INVALID_CURSOR)
        api.assertError(api.history(owner, room, cursor = "x", after = 1), 400, ErrorCode.INVALID_REQUEST)
        api.assertError(api.history(owner, room, after = -1), 400, ErrorCode.INVALID_REQUEST)
        api.assertError(api.history(owner, room, size = 0), 400, ErrorCode.INVALID_REQUEST)
    }

    private fun createGroup(owner: TestUser): Long = Json.decodeFromString<RoomResponse>(api.createGroup(owner, "방").body()).id

    private fun say(user: TestUser, roomId: Long, content: String): Long = messageService.sendText(user.id, roomId, content).message.id

    private fun page(response: HttpResponse<String>): CursorPage<MessageResponse> {
        assertEquals(200, response.statusCode(), response.body())
        return Json.decodeFromString(response.body())
    }
}
