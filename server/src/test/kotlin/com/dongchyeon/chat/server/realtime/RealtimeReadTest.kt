package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.message.MessageService
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.server.room.TestUser
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.ServerFrame
import com.dongchyeon.chat.shared.room.ReadPositionResponse
import com.dongchyeon.chat.shared.room.RoomResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import java.time.Duration
import kotlin.test.assertEquals

// READ 프레임과 모아 보내는 알림 (ADR 0055, 0056)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class RealtimeReadTest(
    @LocalServerPort private val port: Int,
    @Autowired private val messageService: MessageService,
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

    @Test
    fun `읽으면 ACK를 받고 참여자와 읽은 사람의 다른 기기가 새 위치를 받는다`() {
        val (a, b, room) = groupOfTwo()
        val id = messageService.sendText(a.id, room, "안녕").message.id
        val aClient = connect(a.accessToken, a.id)
        val bPhone = connect(b.accessToken, b.id)
        val bTablet = connect(api.login(b, "tablet"), b.id)

        bPhone.send(ClientFrame.Read("r1", room, id))

        assertEquals(ServerFrame.ReadAck("r1"), bPhone.receive())
        val expected = ServerFrame.ReadPositions(room, listOf(ReadPositionResponse(b.id, id)))
        assertEquals(expected, aClient.receive())
        assertEquals(expected, bTablet.receive())
    }

    @Test
    fun `이미 읽은 위치를 다시 보내면 ACK만 받고 알림은 없다`() {
        val (a, b, room) = groupOfTwo()
        val id = messageService.sendText(a.id, room, "안녕").message.id
        val aClient = connect(a.accessToken, a.id)
        val bClient = connect(b.accessToken, b.id)
        bClient.send(ClientFrame.Read("r1", room, id))
        aClient.receive()

        bClient.send(ClientFrame.Read("r2", room, id))

        aClient.assertNoFrame(Duration.ofMillis(1500)) // 알림 주기(1초)보다 길게 본다
    }

    @Test
    fun `참여하지 않은 방을 읽으면 요청 번호와 함께 오류를 받는다`() {
        val (a, _, room) = groupOfTwo()
        val id = messageService.sendText(a.id, room, "안녕").message.id
        val stranger = api.newUser()
        val client = connect(stranger.accessToken, stranger.id)

        client.send(ClientFrame.Read("r1", room, id))

        assertEquals(ServerFrame.Error(ErrorCode.NOT_ROOM_MEMBER, "r1"), client.receive())
    }

    private fun groupOfTwo(): Triple<TestUser, TestUser, Long> {
        val a = api.newUser()
        val b = api.newUser()
        val room = Json.decodeFromString<RoomResponse>(api.createGroup(a, "방").body()).id
        api.join(b, room)
        return Triple(a, b, room)
    }
}
