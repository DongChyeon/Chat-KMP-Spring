package com.dongchyeon.chat.server.realtime

import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

// ADR 0056: 방마다 사람별 최신 읽음 위치만 모은다. 여러 WebSocket 스레드가 record를, 스케줄러 스레드가 drain을 부른다.
// 메모리에만 있어 서버가 죽으면 사라진다. 위치는 DB에 있으므로 다음 조회 때 바로잡힌다
@Component
class ReadPositionBuffer {
    private val positions = ConcurrentHashMap<Long, Map<Long, Long>>() // roomId → (userId → messageId)

    fun record(roomId: Long, userId: Long, messageId: Long) {
        positions.compute(roomId) { _, users ->
            val current = users.orEmpty()
            // 커밋한 순서와 여기 도착하는 순서는 다를 수 있다. 큰 위치만 남긴다
            current + (userId to maxOf(current[userId] ?: 0, messageId))
        }
    }

    // 모인 것을 꺼내고 비운다
    // TODO(learn): 꺼내는 사이에 들어온 record가 사라지지 않게 하기 — 힌트: 복사와 삭제 사이의 틈, 방 하나씩 원자적으로 꺼내기
    fun drain(): Map<Long, Map<Long, Long>> {
        val drained = positions.toMap()
        positions.clear()
        return drained
    }
}
