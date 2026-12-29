package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.message.MessageRepository
import com.dongchyeon.chat.server.room.ChatRoomRepository
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.server.room.TestUser
import com.dongchyeon.chat.server.runConcurrently
import com.dongchyeon.chat.shared.message.MessageType
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.ServerFrame
import com.dongchyeon.chat.shared.room.RoomResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.data.repository.findByIdOrNull
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// ADR 0041, 0047, 0048: 입장/퇴장은 시스템 메시지로 저장하고, 커밋 뒤 (참여 중인 사람 + 당사자)의 모든 기기로 전달한다
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class SystemMessageTest(
    @LocalServerPort private val port: Int,
    @Autowired private val messageRepository: MessageRepository,
    @Autowired private val chatRoomRepository: ChatRoomRepository,
) {
    private val api = RoomTestClient(port)
    private val clients = mutableListOf<RealtimeTestClient>()

    @AfterEach
    fun cleanUp() = clients.forEach { it.close() }

    private fun connect(accessToken: String, userId: Long): RealtimeTestClient {
        val client = RealtimeTestClient.connect(port).also { clients.add(it) }
        client.send(ClientFrame.Auth(accessToken))
        assertEquals(ServerFrame.AuthOk(userId), client.receive())
        return client
    }

    private fun connect(user: TestUser) = connect(user.accessToken, user.id)

    private fun createGroup(owner: TestUser): Long = Json.decodeFromString<RoomResponse>(api.createGroup(owner, "방").body()).id

    private fun RealtimeTestClient.receiveSystem(type: MessageType, roomId: Long, subject: TestUser): ServerFrame.Message {
        val frame = assertIs<ServerFrame.Message>(receive())
        assertEquals(type, frame.message.type)
        assertEquals(roomId, frame.message.roomId)
        assertEquals(subject.id, frame.message.senderId)
        assertNull(frame.message.content) // 문구는 앱이 종류와 당사자로 만든다
        return frame
    }

    @Test
    fun `그룹 방에 처음 참여하면 기존 참여자와 당사자의 기기가 JOIN을 받는다`() {
        val owner = api.newUser()
        val guest = api.newUser("게스트")
        val roomId = createGroup(owner)
        val ownerClient = connect(owner)
        val guestClient = connect(guest)

        assertEquals(200, api.join(guest, roomId).statusCode())

        val received = ownerClient.receiveSystem(MessageType.JOIN, roomId, guest)
        assertEquals("게스트", received.message.senderNickname)
        assertEquals(received, guestClient.receiveSystem(MessageType.JOIN, roomId, guest))
    }

    @Test
    fun `나갔던 그룹 방에 다시 참여해도 JOIN을 받는다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val roomId = createGroup(owner)
        api.join(guest, roomId)
        api.leave(guest, roomId)
        val ownerClient = connect(owner)

        assertEquals(200, api.join(guest, roomId).statusCode())

        ownerClient.receiveSystem(MessageType.JOIN, roomId, guest)
    }

    @Test
    fun `그룹 방에서 나가면 남은 사람과 나간 당사자의 다른 기기가 LEAVE를 받는다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val roomId = createGroup(owner)
        api.join(guest, roomId)
        val ownerClient = connect(owner)
        val guestTablet = connect(api.login(guest, "tablet"), guest.id)

        assertEquals(204, api.leave(guest, roomId).statusCode())

        val received = ownerClient.receiveSystem(MessageType.LEAVE, roomId, guest)
        assertEquals(received, guestTablet.receiveSystem(MessageType.LEAVE, roomId, guest))
    }

    @Test
    fun `1대1 방은 나가면 LEAVE를 받고 다시 만들어 되살아날 때는 JOIN이 없다`() {
        val a = api.newUser()
        val b = api.newUser()
        val roomId = Json.decodeFromString<RoomResponse>(api.createDirect(a, b.id).body()).id
        val bClient = connect(b)

        api.leave(a, roomId)
        bClient.receiveSystem(MessageType.LEAVE, roomId, a)

        assertEquals(200, api.createDirect(a, b.id).statusCode())
        bClient.assertNoFrame()
        assertEquals(0, messageRepository.countByRoomIdAndType(roomId, MessageType.JOIN))
    }

    @Test
    fun `실패한 참여는 시스템 메시지를 저장하지도 보내지도 않는다`() {
        val owner = api.newUser()
        val roomId = createGroup(owner)
        val ownerClient = connect(owner)

        assertEquals(409, api.join(owner, roomId).statusCode())

        ownerClient.assertNoFrame()
        assertEquals(0, messageRepository.countByRoomIdAndType(roomId, MessageType.JOIN))
    }

    @Test
    fun `시스템 메시지도 방의 last_message_id를 갱신한다`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val roomId = createGroup(owner)
        val ownerClient = connect(owner)

        api.join(guest, roomId)

        val join = ownerClient.receiveSystem(MessageType.JOIN, roomId, guest)
        assertEquals(join.message.id, chatRoomRepository.findByIdOrNull(roomId)?.lastMessageId)
    }

    // ADR 0042: 동시 요청 중 성공한 한 번에만 남는다
    @Test
    fun `동시 재참여와 동시 퇴장에도 시스템 메시지는 한 줄씩`() {
        val owner = api.newUser()
        val guest = api.newUser()
        val roomId = createGroup(owner)
        api.join(guest, roomId)

        runConcurrently(THREADS) { api.leave(guest, roomId) }
        runConcurrently(THREADS) { api.join(guest, roomId) }

        assertEquals(2, messageRepository.countByRoomIdAndType(roomId, MessageType.JOIN)) // 처음 참여 + 재참여
        assertEquals(1, messageRepository.countByRoomIdAndType(roomId, MessageType.LEAVE))
    }

    companion object {
        private const val THREADS = 10
    }
}
