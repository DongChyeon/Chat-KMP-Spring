package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.room.ChatRoomMemberRepository
import com.dongchyeon.chat.shared.realtime.ServerFrame
import com.dongchyeon.chat.shared.room.ReadPositionResponse
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.TaskScheduler
import org.springframework.stereotype.Component

// ADR 0056: 주기마다 버퍼를 비워 방별로 한 프레임씩 보낸다
@Component
class ReadPositionNotifier(
    private val buffer: ReadPositionBuffer,
    private val chatRoomMemberRepository: ChatRoomMemberRepository,
    private val messageDelivery: MessageDelivery,
    private val properties: RealtimeProperties,
    @Qualifier(RealtimeSchedulerConfig.REALTIME_SCHEDULER) private val scheduler: TaskScheduler,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostConstruct
    fun start() {
        scheduler.scheduleWithFixedDelay(::flush, properties.readFlushInterval)
    }

    fun flush() {
        for ((roomId, positions) in buffer.drain()) {
            // 한 방의 실패가 나머지 방의 알림을 막지 않게 한다. 잃은 알림은 다시 보내지 않는다
            try {
                val frame = ServerFrame.ReadPositions(roomId, positions.map { (userId, messageId) -> ReadPositionResponse(userId, messageId) })
                // 받을 사람은 보내는 시점에 참여 중인 사람. 읽은 사람의 다른 기기도 들어간다
                messageDelivery.deliver(frame, chatRoomMemberRepository.findActiveMemberUserIds(roomId))
            } catch (e: Exception) {
                log.warn("read positions flush failed: roomId={}", roomId, e)
            }
        }
    }
}
