package com.dongchyeon.chat.server.realtime

import org.slf4j.LoggerFactory
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import java.io.IOException

private val log = LoggerFactory.getLogger("com.dongchyeon.chat.server.realtime.RealtimeSessions")

// 보내기와 같은 락으로 묶는다. 다른 스레드가 보내는 중에 닫기 프레임이 섞여 나가지 않게 한다 (ADR 0036)
fun WebSocketSession.closeQuietly(status: CloseStatus) {
    synchronized(this) {
        if (!isOpen) return
        try {
            close(status)
        } catch (e: IOException) {
            log.warn("ws close failed: session={}", id, e)
        }
    }
}
