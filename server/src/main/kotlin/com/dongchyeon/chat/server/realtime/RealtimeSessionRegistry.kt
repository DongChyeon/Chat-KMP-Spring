package com.dongchyeon.chat.server.realtime

import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketSession
import java.util.concurrent.ConcurrentHashMap

// 인증된 연결 보관소: userId → (deviceId → 세션). 기기당 연결 하나 (ADR 0045)
// 안쪽 맵은 바꿀 때마다 새로 만든다. 읽는 쪽은 락 없이 그 시점의 사본을 본다
@Component
class RealtimeSessionRegistry {
    private val sessions = ConcurrentHashMap<Long, Map<String, WebSocketSession>>()

    // 같은 기기의 이전 연결이 있었다면 돌려준다. 닫는 일은 부른 쪽이 compute 밖에서 한다
    fun register(principal: RealtimePrincipal, session: WebSocketSession): WebSocketSession? {
        var previous: WebSocketSession? = null
        sessions.compute(principal.userId) { _, devices ->
            val current = devices.orEmpty()
            previous = current[principal.deviceId]
            current + (principal.deviceId to session)
        }
        return previous
    }

    // 그 자리에 있는 세션이 나일 때만 지운다. 밀려난 이전 연결의 정리가 새 연결을 지우지 않게 한다 (ADR 0045)
    fun unregister(principal: RealtimePrincipal, session: WebSocketSession) {
        sessions.computeIfPresent(principal.userId) { _, devices ->
            if (devices[principal.deviceId] !== session) return@computeIfPresent devices
            val remaining = devices - principal.deviceId
            remaining.ifEmpty { null }
        }
    }

    fun sessionsOf(userId: Long): Collection<WebSocketSession> = sessions[userId]?.values.orEmpty()

    fun sessionOf(userId: Long, deviceId: String): WebSocketSession? = sessions[userId]?.get(deviceId)
}
