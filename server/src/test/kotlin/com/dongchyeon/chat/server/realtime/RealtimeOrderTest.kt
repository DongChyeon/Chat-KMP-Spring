package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.server.room.TestUser
import com.dongchyeon.chat.server.runConcurrently
import com.dongchyeon.chat.shared.CursorPage
import com.dongchyeon.chat.shared.message.MessageResponse
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.ServerFrame
import com.dongchyeon.chat.shared.room.RoomResponse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import kotlin.test.assertEquals
import kotlin.test.assertIs

// ADR 0035~0037: 순서와 동시 전송. id는 insert 때 정해지고 전달은 커밋 뒤라, 보낸 사람이 여럿이면 받는 순서와 id 순서가 어긋날 수 있다
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class RealtimeOrderTest(
    @LocalServerPort private val port: Int,
) {
    private val api = RoomTestClient(port)
    private val clients = mutableListOf<RealtimeTestClient>()

    @AfterEach
    fun cleanUp() = clients.forEach { it.close() }

    private fun connect(user: TestUser): RealtimeTestClient {
        val client = RealtimeTestClient.connect(port).also { clients.add(it) }
        client.send(ClientFrame.Auth(user.accessToken))
        assertEquals(ServerFrame.AuthOk(user.id), client.receive())
        return client
    }

    private fun groupWith(owner: TestUser, vararg others: TestUser): Long {
        val roomId = Json.decodeFromString<RoomResponse>(api.createGroup(owner, "방").body()).id
        others.forEach { api.join(it, roomId) }
        return roomId
    }

    private fun RealtimeTestClient.receiveMessages(count: Int): List<MessageResponse> =
        List(count) { assertIs<ServerFrame.Message>(receive()).message }

    @Test
    fun `한 연결이 연달아 보낸 메시지는 받는 쪽에 보낸 순서대로, id 오름차순으로 도착한다`() {
        val a = api.newUser()
        val b = api.newUser()
        val roomId = groupWith(a, b)
        val clientA = connect(a)
        val clientB = connect(b)

        repeat(COUNT) { clientA.send(ClientFrame.Send(requestId = "r$it", roomId = roomId, content = "m$it")) }

        val acks = List(COUNT) { assertIs<ServerFrame.SendAck>(clientA.receive()) }
        assertEquals(List(COUNT) { "r$it" }, acks.map { it.requestId }) // 한 연결의 SEND는 하나씩 처리된다
        val received = clientB.receiveMessages(COUNT)
        assertEquals(List(COUNT) { "m$it" }, received.map { it.content })
        assertEquals(received.map { it.id }.sorted(), received.map { it.id })
    }

    @Test
    fun `여러 사람이 동시에 보내도 누락과 중복 없이 모두 저장되고 전달된다`() {
        val senders = List(SENDERS) { api.newUser() }
        val d = api.newUser()
        val roomId = groupWith(senders.first(), *senders.drop(1).toTypedArray(), d)
        val senderClients = senders.map { connect(it) }
        val clientD = connect(d)

        // 보낸 사람마다 한 스레드에서 COUNT개를 연달아 보낸다. 세 연결이 서버에서 동시에 처리된다
        runConcurrently(SENDERS) { i ->
            repeat(COUNT) { senderClients[i].send(ClientFrame.Send(requestId = "r$it", roomId = roomId, content = "$i-$it")) }
        }

        // 보낸 사람은 자기 SEND_ACK COUNT개와 다른 사람의 MESSAGE를 섞어서 받는다
        val sentIds = senderClients.flatMap { client ->
            List(COUNT * SENDERS) { client.receive() }.filterIsInstance<ServerFrame.SendAck>().map { it.message.id }
        }
        val received = clientD.receiveMessages(COUNT * SENDERS)
        clientD.assertNoFrame()

        // 누락·중복 없음: d가 받은 것 = 저장된 것 = 이력에 있는 것
        assertEquals(sentIds.sorted(), received.map { it.id }.sorted())
        val history = Json.decodeFromString<CursorPage<MessageResponse>>(api.history(d, roomId, after = 0, size = 100).body())
        // d는 참여할 때 경계가 생겼으므로 이력의 첫 줄은 d의 JOIN이다. 그 뒤의 텍스트만 비교한다
        assertEquals(sentIds.sorted(), history.items.drop(1).map { it.id })

        // 관찰: 받은 순서에서 id가 앞 프레임보다 작아진 횟수. 0일 때도 있고 아닐 때도 있다(보장 안 됨)
        val inversions = received.zipWithNext().count { (prev, next) -> next.id < prev.id }
        println("[동시 전송] d가 받은 ${received.size}개 중 id가 뒤집힌 횟수: $inversions")

        // 보장: 같은 보낸 사람(한 연결)의 메시지끼리는 보낸 순서대로 도착하고 id도 그 순서다. 한 스레드가 저장~전달을 끝내고 다음 SEND를 처리한다
        val bySender = received.groupBy { it.senderId }
        for ((_, messages) in bySender) {
            assertEquals(List(COUNT) { it }, messages.map { it.content!!.substringAfter("-").toInt() })
            val ids = messages.map { it.id }
            assertEquals(ids.sorted(), ids)
        }
    }

    companion object {
        private const val COUNT = 10
        private const val SENDERS = 3
    }
}
