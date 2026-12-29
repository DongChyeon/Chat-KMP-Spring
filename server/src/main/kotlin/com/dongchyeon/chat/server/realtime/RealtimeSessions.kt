package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.shared.realtime.ServerFrame
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import java.io.IOException

private val log = LoggerFactory.getLogger("com.dongchyeon.chat.server.realtime.RealtimeSessions")

val realtimeJson = Json { ignoreUnknownKeys = true }

// WebSocketSession.sendMessage는 동시에 부르면 예외가 난다. 세션 단위로 직렬화한다 (ADR 0036)
fun WebSocketSession.sendFrame(frame: ServerFrame) {
    synchronized(this) {
        if (isOpen) sendMessage(TextMessage(realtimeJson.encodeToString(frame)))
    }
}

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
