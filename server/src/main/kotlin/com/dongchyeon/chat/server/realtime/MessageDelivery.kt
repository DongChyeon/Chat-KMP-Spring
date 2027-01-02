package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.message.SentMessage
import com.dongchyeon.chat.shared.realtime.ServerFrame
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketSession

// ADR 0036, 0043: 받을 사람의 모든 기기로 한 번씩 보낸다. 커밋된 뒤에만 불러야 한다 (ADR 0035)
@Component
class MessageDelivery(
    private val sessionRegistry: RealtimeSessionRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // except: SEND_ACK로 같은 메시지를 이미 받은 보낸 연결
    fun deliver(sent: SentMessage, except: WebSocketSession? = null) {
        deliver(ServerFrame.Message(sent.message), sent.recipientUserIds, except)
    }

    fun deliver(frame: ServerFrame, recipientUserIds: Collection<Long>, except: WebSocketSession? = null) {
        for (userId in recipientUserIds) {
            for (session in sessionRegistry.sessionsOf(userId)) {
                if (session === except) continue
                // 한 연결의 실패가 나머지 전달과 보낸 사람의 연결을 끊지 않게 연결마다 잡는다 (ADR 0036).
                // IOException만 잡으면 닫히는 중인 세션의 IllegalStateException 등이 새어 나가, 커밋 뒤 리스너에서는 이미 성공한 join/leave가 500이 된다
                try {
                    session.sendFrame(frame)
                } catch (e: Exception) {
                    log.warn("ws deliver failed: session={}, userId={}, frame={}", session.id, userId, frame.describe(), e)
                }
            }
        }
    }

    // 메시지 본문을 로그에 남기지 않는다
    private fun ServerFrame.describe() = if (this is ServerFrame.Message) "MESSAGE(${message.id})" else javaClass.simpleName
}
