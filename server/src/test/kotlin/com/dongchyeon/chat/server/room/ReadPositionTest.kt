package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.server.message.MessageService
import com.dongchyeon.chat.shared.CursorPage
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.room.ReadPositionResponse
import com.dongchyeon.chat.shared.room.RoomResponse
import com.dongchyeon.chat.shared.room.RoomRules
import com.dongchyeon.chat.shared.room.RoomSummaryResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 읽음 위치와 안 읽은 수 (ADR 0052~0054, 0057~0059)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class ReadPositionTest(
    @LocalServerPort port: Int,
    @Autowired private val messageService: MessageService,
    @Autowired private val readService: ReadService,
    @Autowired private val memberRepository: ChatRoomMemberRepository,
    @Autowired transactionManager: PlatformTransactionManager,
) {
    private val api = RoomTestClient(port)
    private val tx = TransactionTemplate(transactionManager)

    @Test
    fun `읽음 위치는 앞으로만 움직이고 늦게 온 작은 id는 무시한다`() {
        val (a, b, room) = groupOfTwo()
        val (m1, m2) = (1..2).map { say(a, room, "m$it") }

        assertTrue(readService.markRead(b.id, room, m2))
        assertFalse(readService.markRead(b.id, room, m1)) // 늦게 도착한 작은 id
        assertFalse(readService.markRead(b.id, room, m2)) // 같은 id 재전송
        assertEquals(m2, position(b, room))
    }

    // 예측 질문의 상황: 큰 id의 UPDATE가 커밋되기 전에 작은 id의 UPDATE가 실행된다
    @Test
    fun `커밋 전인 UPDATE와 겹치면 기다렸다가 바뀐 값으로 다시 비교한다`() {
        val (a, b, room) = groupOfTwo()
        val (small, big) = (1..2).map { say(a, room, "m$it") }

        lateinit var tablet: CompletableFuture<Int>
        val phoneRows = tx.execute {
            val rows = memberRepository.advanceLastRead(room, b.id, big)
            tablet = CompletableFuture.supplyAsync { tx.execute { memberRepository.advanceLastRead(room, b.id, small) } }
            Thread.sleep(300)
            assertFalse(tablet.isDone, "행 잠금을 기다려야 한다")
            rows
        }

        assertEquals(1, phoneRows)
        assertEquals(0, tablet.get(3, TimeUnit.SECONDS))
        assertEquals(big, position(b, room))
    }

    @Test
    fun `안 읽은 수는 읽음 위치 뒤의 메시지 수이고 보낸 사람은 0이다`() {
        val (a, b, room) = groupOfTwo()
        val ids = (1..3).map { say(a, room, "m$it") }

        assertEquals(3, unread(b, room))
        assertEquals(0, unread(a, room))
        readService.markRead(b.id, room, ids[0])
        assertEquals(2, unread(b, room))
        say(b, room, "답장") // ADR 0058: 보내면 앞 메시지까지 읽은 것이 된다
        assertEquals(0, unread(b, room))
        assertEquals(1, unread(a, room))
    }

    @Test
    fun `안 읽은 수는 방마다 따로, 상한보다 하나 더까지만 센다`() {
        val a = api.newUser()
        val b = api.newUser()
        val busy = groupWith(a, b)
        val quiet = groupWith(a, b)
        repeat(RoomRules.UNREAD_COUNT_MAX + 5) { say(a, busy, "m$it") }
        say(a, quiet, "하나")

        assertEquals(RoomRules.UNREAD_COUNT_MAX + 1, unread(b, busy))
        assertEquals(1, unread(b, quiet))
    }

    @Test
    fun `다시 참여하면 읽음 위치가 자기 JOIN에서 시작한다`() {
        val (a, b, room) = groupOfTwo()
        api.leave(b, room)
        val missed = say(a, room, "나가 있던 동안")
        assertEquals(listOf(a.id), positions(a, room).map { it.userId }) // 나간 사람은 세지 않는다

        api.join(b, room)

        assertTrue(position(b, room) > missed)
        assertEquals(0, unread(b, room))
    }

    @Test
    fun `다른 방의 메시지나 참여하지 않은 방은 거절한다`() {
        val (a, b, room) = groupOfTwo()
        val otherMessage = say(a, groupWith(a, b), "다른 방")
        val mine = say(a, room, "이 방")
        val stranger = api.newUser()

        assertEquals(ErrorCode.INVALID_REQUEST, assertFailsWith<ApiException> { readService.markRead(b.id, room, otherMessage) }.code)
        assertEquals(ErrorCode.INVALID_REQUEST, assertFailsWith<ApiException> { readService.markRead(b.id, room, Long.MAX_VALUE) }.code)
        assertEquals(ErrorCode.NOT_ROOM_MEMBER, assertFailsWith<ApiException> { readService.markRead(stranger.id, room, mine) }.code)
        api.assertError(api.readPositions(stranger, room), 403, ErrorCode.NOT_ROOM_MEMBER)
    }

    private fun groupOfTwo(): Triple<TestUser, TestUser, Long> {
        val a = api.newUser()
        val b = api.newUser()
        return Triple(a, b, groupWith(a, b))
    }

    private fun groupWith(owner: TestUser, guest: TestUser): Long {
        val room = Json.decodeFromString<RoomResponse>(api.createGroup(owner, "방").body()).id
        api.join(guest, room)
        return room
    }

    private fun say(user: TestUser, room: Long, content: String) = messageService.sendText(user.id, room, content).message.id

    private fun positions(user: TestUser, room: Long): List<ReadPositionResponse> {
        val response = api.readPositions(user, room)
        assertEquals(200, response.statusCode(), response.body())
        return Json.decodeFromString(response.body())
    }

    private fun position(user: TestUser, room: Long) = positions(user, room).single { it.userId == user.id }.lastReadMessageId

    private fun unread(user: TestUser, room: Long): Int =
        Json.decodeFromString<CursorPage<RoomSummaryResponse>>(api.myRooms(user).body()).items.single { it.id == room }.unreadCount
}
