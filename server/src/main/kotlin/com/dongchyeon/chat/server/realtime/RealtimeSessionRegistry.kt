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

    fun unregister(principal: RealtimePrincipal, session: WebSocketSession) {
        // TODO(learn): 보관소에 등록된 세션이 이 session일 때만 지우기. 기기가 모두 빠지면 사용자 항목도 지우기
        //  힌트: register와 같은 키(userId) 단위로 원자적이어야 한다 — ConcurrentHashMap.computeIfPresent, null을 돌려주면 항목이 지워진다
        //  힌트: 세션 비교는 같은 객체인지(===)로 한다
    }

    fun sessionsOf(userId: Long): Collection<WebSocketSession> = sessions[userId]?.values.orEmpty()

    fun sessionOf(userId: Long, deviceId: String): WebSocketSession? = sessions[userId]?.get(deviceId)
}
