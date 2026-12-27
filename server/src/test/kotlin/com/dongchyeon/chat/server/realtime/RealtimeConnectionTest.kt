package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.TestcontainersConfiguration
import com.dongchyeon.chat.server.room.RoomTestClient
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.RealtimeCloseCode
import com.dongchyeon.chat.shared.realtime.ServerFrame
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

// ADR 0045: 기기당 연결 하나. ADR 0032, 0033: 로그아웃하면 그 기기의 연결만 닫는다
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class RealtimeConnectionTest(
    @LocalServerPort private val port: Int,
    @Autowired private val registry: RealtimeSessionRegistry,
) {
    private val api = RoomTestClient(port)
    private val clients = mutableListOf<RealtimeTestClient>()

    @AfterEach
    fun closeAll() = clients.forEach { it.close() }

    private fun connectAndAuth(accessToken: String, userId: Long): RealtimeTestClient {
        val client = RealtimeTestClient.connect(port).also { clients.add(it) }
        client.send(ClientFrame.Auth(accessToken))
        assertEquals(ServerFrame.AuthOk(userId), client.receive())
        return client
    }

    // 서버의 afterConnectionClosed는 클라이언트가 close를 받은 뒤에 따로 돈다. 정리될 때까지 기다린다
    private fun awaitUntil(timeout: Duration = Duration.ofSeconds(3), condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("$timeout 안에 조건을 만족하지 않았다")
            Thread.sleep(20)
        }
    }

    @Test
    fun `인증된 연결은 보관소에 등록되고 끊기면 지워진다`() {
        val user = api.newUser()
        val client = connectAndAuth(user.accessToken, user.id)
        assertNotNull(registry.sessionOf(user.id, "phone"))

        client.close()

        awaitUntil { registry.sessionOf(user.id, "phone") == null }
        assertTrue(registry.sessionsOf(user.id).isEmpty())
    }

    @Test
    fun `같은 기기로 다시 연결하면 이전 연결은 REPLACED로 닫히고 새 연결은 보관소에 남는다`() {
        val user = api.newUser()
        val old = connectAndAuth(user.accessToken, user.id)
        val oldSession = assertNotNull(registry.sessionOf(user.id, "phone"))

        val new = connectAndAuth(user.accessToken, user.id)

        assertEquals(RealtimeCloseCode.REPLACED, old.awaitClose())
        awaitUntil { !oldSession.isOpen }
        Thread.sleep(200) // 이전 연결의 afterConnectionClosed가 끝날 시간을 준다
        // 새 연결 직후에 보관소를 읽으면 이전 연결의 정리가 이미 지나갔을 수 있다. 다 끝난 뒤의 상태만 본다
        val current = assertNotNull(registry.sessionOf(user.id, "phone"), "이전 연결의 정리가 새 연결을 지웠다")
        assertTrue(current !== oldSession)
        assertTrue(current.isOpen)
        assertFalse(new.closeCode.isDone)
    }

    @Test
    fun `로그아웃하면 그 기기의 연결만 LOGGED_OUT으로 닫힌다`() {
        val user = api.newUser()
        val tabletToken = api.login(user, "tablet")
        val phone = connectAndAuth(user.accessToken, user.id)
        val tablet = connectAndAuth(tabletToken, user.id)

        assertEquals(204, api.logout(user.accessToken, "phone").statusCode())

        assertEquals(RealtimeCloseCode.LOGGED_OUT, phone.awaitClose())
        awaitUntil { registry.sessionOf(user.id, "phone") == null }
        assertFalse(tablet.closeCode.isDone)
        assertNotNull(registry.sessionOf(user.id, "tablet"))
        assertNull(registry.sessionOf(user.id, "phone"))
    }
}
