package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.auth.AccessTokenVerifier
import com.dongchyeon.chat.server.auth.JwtAuthenticationException
import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.server.message.MessageService
import com.dongchyeon.chat.server.message.SentMessage
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.realtime.ClientFrame
import com.dongchyeon.chat.shared.realtime.RealtimeCloseCode
import com.dongchyeon.chat.shared.realtime.ServerFrame
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.TaskScheduler
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.atomic.AtomicReference

// 연결 하나의 상태: 인증 전 → 인증됨 (ADR 0031)
@Component
class RealtimeWebSocketHandler(
    private val accessTokenVerifier: AccessTokenVerifier,
    private val properties: RealtimeProperties,
    private val sessionRegistry: RealtimeSessionRegistry,
    private val messageService: MessageService,
    @Qualifier(RealtimeSchedulerConfig.REALTIME_SCHEDULER) private val scheduler: TaskScheduler,
) : TextWebSocketHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun afterConnectionEstablished(session: WebSocketSession) {
        log.info("ws connected: session={}", session.id)
        session.attributes[AUTH_STATE] = AtomicReference(AuthState.PENDING)
        // ADR 0031: authTimeout 안에 AUTH가 오지 않으면 닫는다. 인증 없이 자리만 차지하는 연결을 막는다
        val timeoutTask = scheduler.schedule({
            if (!session.isOpen) return@schedule
            // ADR 0044: 확인과 표시를 한 번에 한다. 실패했다면 AUTH가 먼저 AUTHENTICATED로 바꿨다
            if (!session.authState().compareAndSet(AuthState.PENDING, AuthState.TIMED_OUT)) return@schedule

            log.info("ws auth timeout: session={}", session.id)
            session.closeQuietly(CloseStatus(RealtimeCloseCode.AUTH_TIMEOUT, "auth timeout"))
        }, Instant.now().plus(properties.authTimeout))

        session.attributes[AUTH_TIMEOUT_TASK] = timeoutTask
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val frame = try {
            json.decodeFromString<ClientFrame>(message.payload)
        } catch (e: SerializationException) {
            if (session.principal() == null) {
                rejectAuth(session, ErrorCode.INVALID_REQUEST)
            } else {
                send(session, ServerFrame.Error(ErrorCode.INVALID_REQUEST))
            }
            return
        }

        val principal = session.principal()
        if (principal == null) {
            if (frame is ClientFrame.Auth) authenticate(session, frame) else rejectAuth(session, ErrorCode.UNAUTHORIZED)
            return
        }

        when (frame) {
            is ClientFrame.Auth -> send(session, ServerFrame.Error(ErrorCode.INVALID_REQUEST)) // 이미 인증된 연결
            is ClientFrame.Send -> handleSend(session, principal, frame)
        }
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        session.timeoutTask()?.cancel(false) // 인증 전에 끊긴 연결의 예약도 정리한다
        session.principal()?.let { sessionRegistry.unregister(it, session) }
        log.info("ws closed: session={}, userId={}, status={}", session.id, session.principal()?.userId, status)
    }

    private fun authenticate(session: WebSocketSession, frame: ClientFrame.Auth) {
        val verified = try {
            accessTokenVerifier.verify(frame.accessToken)
        } catch (e: JwtAuthenticationException) {
            rejectAuth(session, e.code)
            return
        }
        // ADR 0033: 로그아웃 때 이 기기의 연결만 닫으려면 deviceId가 있어야 한다
        val deviceId = verified.deviceId ?: run {
            rejectAuth(session, ErrorCode.INVALID_TOKEN)
            return
        }

        // ADR 0044: 실패했다면 타임아웃이 먼저 TIMED_OUT으로 바꿨다. 닫히는 중이므로 AUTH_OK를 보내지 않는다
        if (!session.authState().compareAndSet(AuthState.PENDING, AuthState.AUTHENTICATED)) {
            log.info("ws auth lost to timeout: session={}", session.id)
            return
        }
        // 이긴 뒤에는 타임아웃 작업이 할 일이 없다. 시작 전이면 예약을 지워 스케줄러 큐에서 뺀다
        session.timeoutTask()?.cancel(false)
        val principal = RealtimePrincipal(verified.userId, deviceId)
        session.attributes[PRINCIPAL] = principal
        val previous = sessionRegistry.register(principal, session)
        // 등록 전에 이미 끊겼다면 afterConnectionClosed의 정리가 먼저 지나갔다. 남은 항목을 직접 지운다
        if (!session.isOpen) {
            sessionRegistry.unregister(principal, session)
            return
        }
        send(session, ServerFrame.AuthOk(verified.userId))
        log.info("ws authenticated: session={}, userId={}, deviceId={}", session.id, verified.userId, deviceId)

        // ADR 0045: 같은 기기의 이전 연결은 새 연결로 대체한다
        if (previous != null && previous !== session) {
            log.info("ws replaced: old={}, new={}, userId={}, deviceId={}", previous.id, session.id, verified.userId, deviceId)
            previous.closeQuietly(CloseStatus(RealtimeCloseCode.REPLACED, "replaced"))
        }
    }

    // ADR 0035: sendText가 끝나 커밋된 뒤에 응답하고 전달한다. 저장에 실패하면 아무에게도 보내지 않는다
    private fun handleSend(session: WebSocketSession, principal: RealtimePrincipal, frame: ClientFrame.Send) {
        val sent = try {
            messageService.sendText(principal.userId, frame.roomId, frame.content)
        } catch (e: ApiException) {
            send(session, ServerFrame.Error(e.code, frame.requestId)) // ADR 0034: 검증 실패는 연결을 끊지 않는다
            return
        } catch (e: Exception) {
            log.error("ws send failed: session={}, userId={}, roomId={}", session.id, principal.userId, frame.roomId, e)
            send(session, ServerFrame.Error(ErrorCode.INTERNAL_ERROR, frame.requestId))
            return
        }

        send(session, ServerFrame.SendAck(frame.requestId, sent.message))
        deliver(session, sent)
    }

    // ADR 0036, 0043: 참여 중인 사람의 모든 기기로 한 번씩 보낸다
    private fun deliver(from: WebSocketSession, sent: SentMessage) {
        val frame = ServerFrame.Message(sent.message)
        for (userId in sent.recipientUserIds) {
            for (session in sessionRegistry.sessionsOf(userId)) {
                // 보낸 연결은 SEND_ACK로 같은 메시지를 이미 받았다. 같은 사람의 다른 기기에는 보낸다
                if (session === from) continue
                // 한 연결의 실패가 나머지 전달과 보낸 사람의 연결을 끊지 않게 연결마다 잡는다 (ADR 0036)
                try {
                    send(session, frame)
                } catch (e: IOException) {
                    log.warn("ws deliver failed: session={}, userId={}, messageId={}", session.id, userId, sent.message.id, e)
                }
            }
        }
    }

    // 인증 전 실패는 원인을 ERROR 프레임으로 알린 뒤 닫는다. close code만으로는 만료와 위조를 구분할 수 없다
    private fun rejectAuth(session: WebSocketSession, code: ErrorCode) {
        send(session, ServerFrame.Error(code))
        session.closeQuietly(CloseStatus(RealtimeCloseCode.AUTH_FAILED))
    }

    // WebSocketSession.sendMessage는 동시에 부르면 예외가 난다. 세션 단위로 직렬화한다 (ADR 0036)
    private fun send(session: WebSocketSession, frame: ServerFrame) {
        synchronized(session) {
            if (session.isOpen) session.sendMessage(TextMessage(json.encodeToString(frame)))
        }
    }

    private fun WebSocketSession.principal(): RealtimePrincipal? = attributes[PRINCIPAL] as RealtimePrincipal?

    private fun WebSocketSession.timeoutTask(): ScheduledFuture<*>? = attributes[AUTH_TIMEOUT_TASK] as ScheduledFuture<*>?

    @Suppress("UNCHECKED_CAST")
    private fun WebSocketSession.authState(): AtomicReference<AuthState> = attributes[AUTH_STATE] as AtomicReference<AuthState>

    companion object {
        private const val PRINCIPAL = "realtime.principal"
        private const val AUTH_TIMEOUT_TASK = "realtime.authTimeoutTask"
        private const val AUTH_STATE = "realtime.authState"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

// ADR 0044: 타임아웃과 AUTH 중 먼저 PENDING에서 벗어난 쪽만 이긴다
enum class AuthState { PENDING, AUTHENTICATED, TIMED_OUT }

data class RealtimePrincipal(val userId: Long, val deviceId: String)
