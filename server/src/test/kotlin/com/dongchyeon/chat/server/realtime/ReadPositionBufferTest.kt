package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.runConcurrently
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

// ADR 0056
class ReadPositionBufferTest {
    private val buffer = ReadPositionBuffer()

    @Test
    fun `사람마다 가장 큰 위치 하나만 남고 꺼내면 비워진다`() {
        buffer.record(roomId = 1, userId = 7, messageId = 50)
        buffer.record(roomId = 1, userId = 7, messageId = 40)
        buffer.record(roomId = 1, userId = 8, messageId = 30)
        buffer.record(roomId = 2, userId = 7, messageId = 60)

        assertEquals(mapOf(1L to mapOf(7L to 50L, 8L to 30L), 2L to mapOf(7L to 60L)), buffer.drain())
        assertEquals(emptyMap(), buffer.drain())
    }

    // 서로 다른 사람으로 기록하므로 하나라도 사라지면 개수가 모자란다
    @Test
    fun `꺼내는 동안 들어온 기록도 이번이나 다음 번에 반드시 나온다`() {
        val running = AtomicInteger(WRITERS)
        val drained = runConcurrently(WRITERS + 1) { index ->
            val users = mutableListOf<Long>()
            if (index < WRITERS) {
                repeat(RECORDS) { buffer.record(roomId = it % ROOMS, userId = (index * RECORDS + it).toLong(), messageId = 1) }
                running.decrementAndGet()
            } else {
                while (running.get() > 0) users += buffer.drain().values.flatMap { it.keys }
            }
            users
        }.flatten() + buffer.drain().values.flatMap { it.keys }

        assertEquals(WRITERS * RECORDS, drained.toSet().size, "사라진 기록이 있다")
        assertEquals(drained.size, drained.toSet().size, "두 번 나온 기록이 있다")
    }

    companion object {
        private const val WRITERS = 4
        private const val RECORDS = 20_000
        private const val ROOMS = 10L
    }
}
