package com.dongchyeon.chat.server.auth

import com.dongchyeon.chat.server.realtime.RealtimeSessionRegistry
import com.dongchyeon.chat.server.realtime.closeQuietly
import com.dongchyeon.chat.shared.realtime.RealtimeCloseCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.socket.CloseStatus

@Service
class LogoutService(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val sessionRegistry: RealtimeSessionRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun logout(userId: Long, deviceId: String) {
        val deleted = refreshTokenRepository.deleteByUserIdAndDeviceId(userId, deviceId)
        log.info("logout: userId={}, deviceId={}, deleted={}", userId, deviceId, deleted)

        // ADR 0032, 0033: 그 기기의 실시간 연결을 닫는다. 롤백되면 로그아웃이 아니므로 커밋 뒤에 닫는다
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                sessionRegistry.sessionOf(userId, deviceId)?.closeQuietly(CloseStatus(RealtimeCloseCode.LOGGED_OUT, "logged out"))
            }
        })
    }
}
