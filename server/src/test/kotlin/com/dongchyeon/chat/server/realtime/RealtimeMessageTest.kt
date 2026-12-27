package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.room.ChatRoomRepository
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.server.room.TestUser
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.message.MessageType
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.ServerFrame
import com.dongchyeon.chat.shared.room.RoomResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.data.repository.findByIdOrNull
import org.springframework.web.socket.WebSocketSession
import java.io.IOException
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// ADR 0034~0036, 0043, 0046: SEND → 저장 → SEND_ACK → 참여 중인 사람의 모든 기기로 MESSAGE
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class RealtimeMessageTest(
    @LocalServerPort private val port: Int,
    @Autowired private val registry: RealtimeSessionRegistry,
    @Autowired private val chatRoomRepository: ChatRoomRepository,
) {
    private val api = RoomTestClient(port)
    private val clients = mutableListOf<RealtimeTestClient>()
    private val fakes = mutableListOf<Pair<RealtimePrincipal, WebSocketSession>>()

    @AfterEach
    fun cleanUp() {
        clients.forEach { it.close() }
        fakes.forEach { (principal, session) -> registry.unregister(principal, session) }
    }

    private fun connect(accessToken: String, userId: Long): RealtimeTestClient {
        val client = RealtimeTestClient.connect(port).also { clients.add(it) }
        client.send(ClientFrame.Auth(accessToken))
        assertEquals(ServerFrame.AuthOk(userId), client.receive())
        return client
    }

    private fun connect(user: TestUser) = connect(user.accessToken, user.id)

    private fun groupWith(owner: TestUser, vararg others: TestUser): Long {
        val roomId = Json.decodeFromString<RoomResponse>(api.createGroup(owner, "방").body()).id
        others.forEach { api.join(it, roomId) }
        return roomId
    }

    // 보관소에 직접 넣는 가짜 연결. 보내기가 느리거나 실패하는 받는 사람을 흉내 낸다
    private fun registerFake(userId: Long, deviceId: String, onSend: () -> Unit) {
        val session = mock(WebSocketSession::class.java)
        `when`(session.id).thenReturn("fake-${UUID.randomUUID()}")
        `when`(session.isOpen).thenReturn(true)
        doAnswer { onSend() }.`when`(session).sendMessage(any())
        val principal = RealtimePrincipal(userId, deviceId)
        registry.register(principal, session)
        fakes.add(principal to session)
    }

    @Test
    fun `보낸 사람은 SEND_ACK를 받고 참여자는 같은 메시지를 MESSAGE로 받는다`() {
        val a = api.newUser("에이")
        val b = api.newUser("비")
        val roomId = groupWith(a, b)
        val clientA = connect(a)
        val clientB = connect(b)

        clientA.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "안녕"))

        val ack = assertIs<ServerFrame.SendAck>(clientA.receive())
        assertEquals("r1", ack.requestId)
        assertEquals(roomId, ack.message.roomId)
        assertEquals(MessageType.TEXT, ack.message.type)
        assertEquals(a.id, ack.message.senderId)
        assertEquals("에이", ack.message.senderNickname)
        assertEquals("안녕", ack.message.content)
        assertEquals(ServerFrame.Message(ack.message), clientB.receive())
        clientA.assertNoFrame() // 보낸 연결은 SEND_ACK만 받는다
    }

    @Test
    fun `보낸 사람의 다른 기기도 MESSAGE를 받는다`() {
        val a = api.newUser()
        val roomId = groupWith(a)
        val phone = connect(a)
        val tablet = connect(api.login(a, "tablet"), a.id)

        phone.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "내 다른 기기로"))

        val ack = assertIs<ServerFrame.SendAck>(phone.receive())
        assertEquals(ServerFrame.Message(ack.message), tablet.receive())
    }

    @Test
    fun `나간 사람은 MESSAGE를 받지 않는다`() {
        val a = api.newUser()
        val b = api.newUser()
        val roomId = groupWith(a, b)
        api.leave(b, roomId)
        val clientA = connect(a)
        val clientB = connect(b)

        clientA.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "나간 사람에게는 안 감"))

        assertIs<ServerFrame.SendAck>(clientA.receive())
        clientB.assertNoFrame()
    }

    @Test
    fun `참여하지 않은 방에 보내면 NOT_ROOM_MEMBER를 받고 연결은 유지된다`() {
        val a = api.newUser()
        val other = api.newUser()
        val roomId = groupWith(other)
        val client = connect(a)

        client.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "hi"))
        assertEquals(ServerFrame.Error(ErrorCode.NOT_ROOM_MEMBER, "r1"), client.receive())

        client.send(ClientFrame.Send(requestId = "r2", roomId = roomId, content = "hi"))
        assertEquals(ServerFrame.Error(ErrorCode.NOT_ROOM_MEMBER, "r2"), client.receive())
    }

    @Test
    fun `빈 내용이나 너무 긴 내용은 INVALID_MESSAGE_CONTENT를 받는다`() {
        val a = api.newUser()
        val roomId = groupWith(a)
        val client = connect(a)

        client.send(ClientFrame.Send(requestId = "blank", roomId = roomId, content = "   "))
        assertEquals(ServerFrame.Error(ErrorCode.INVALID_MESSAGE_CONTENT, "blank"), client.receive())

        client.send(ClientFrame.Send(requestId = "long", roomId = roomId, content = "a".repeat(1001)))
        assertEquals(ServerFrame.Error(ErrorCode.INVALID_MESSAGE_CONTENT, "long"), client.receive())
    }

    @Test
    fun `메시지를 저장하면 방의 last_message_id가 그 메시지 id가 된다`() {
        val a = api.newUser()
        val roomId = groupWith(a)
        val client = connect(a)

        client.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "첫 메시지"))
        val ack = assertIs<ServerFrame.SendAck>(client.receive())

        assertEquals(ack.message.id, chatRoomRepository.findByIdOrNull(roomId)?.lastMessageId)
    }

    @Test
    fun `한 연결에 보내다 실패해도 나머지 연결에는 전달된다`() {
        val a = api.newUser()
        val b = api.newUser()
        val c = api.newUser()
        val roomId = groupWith(a, b, c)
        // b의 연결 중 먼저 등록된 쪽이 실패하도록 실제 연결보다 먼저 넣는다
        registerFake(b.id, "broken") { throw IOException("broken pipe") }
        val clientA = connect(a)
        val clientB = connect(b)
        val clientC = connect(c)

        clientA.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "전달 실패 격리"))

        val ack = assertIs<ServerFrame.SendAck>(clientA.receive())
        assertEquals(ServerFrame.Message(ack.message), clientB.receive())
        assertEquals(ServerFrame.Message(ack.message), clientC.receive())
    }

    // ADR 0036의 알려진 한계: 전달은 SEND를 받은 스레드에서 차례로 하고, 한 연결의 프레임은 하나씩 처리된다
    @Test
    fun `느린 받는 사람 한 명이 보낸 사람의 다음 SEND를 늦춘다`() {
        val a = api.newUser()
        val b = api.newUser()
        val roomId = groupWith(a, b)
        registerFake(b.id, "slow") { Thread.sleep(1_000) }
        val clientA = connect(a)

        val start = System.nanoTime()
        clientA.send(ClientFrame.Send(requestId = "r1", roomId = roomId, content = "첫째"))
        clientA.send(ClientFrame.Send(requestId = "r2", roomId = roomId, content = "둘째"))

        assertIs<ServerFrame.SendAck>(clientA.receive())
        val firstAck = Duration.ofNanos(System.nanoTime() - start)
        assertIs<ServerFrame.SendAck>(clientA.receive())
        val secondAck = Duration.ofNanos(System.nanoTime() - start)

        println("[느린 받는 사람] 첫째 SEND_ACK: ${firstAck.toMillis()}ms, 둘째 SEND_ACK: ${secondAck.toMillis()}ms")
        assertTrue(firstAck < Duration.ofMillis(500), "첫째 SEND_ACK는 전달보다 먼저 나간다: $firstAck")
        assertTrue(secondAck >= Duration.ofMillis(900), "둘째 SEND는 첫째의 전달이 끝난 뒤에 처리된다: $secondAck")
    }
}
