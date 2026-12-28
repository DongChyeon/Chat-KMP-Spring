package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.shared.error.ErrorCode
import org.springframework.http.HttpStatus
import java.util.Base64

// ADR 0024: 앱은 커서를 해석하지 않고 그대로 돌려보낸다.
// ADR 0040, 0049: 정렬이 (coalesce(last_message_id, 0), room_id)라서 둘 다 담는다. v1(room_id만) 커서는 거절한다
object RoomCursor {
    private const val VERSION = "v2"
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    data class Position(val sortKey: Long, val roomId: Long)

    // 첫 페이지: 어떤 방보다도 앞선 위치
    val FIRST = Position(Long.MAX_VALUE, Long.MAX_VALUE)

    fun encode(position: Position): String =
        encoder.encodeToString("$VERSION:${position.sortKey}:${position.roomId}".toByteArray())

    fun decode(cursor: String): Position {
        val parts = runCatching { String(decoder.decode(cursor)) }.getOrNull()?.split(":")
        val position = parts
            ?.takeIf { it.size == 3 && it[0] == VERSION }
            ?.let { (_, sortKey, roomId) -> sortKey.toLongOrNull()?.let { key -> roomId.toLongOrNull()?.let { Position(key, it) } } }
            ?.takeIf { it.sortKey >= 0 && it.roomId > 0 }
        return position ?: throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CURSOR, "잘못된 커서입니다.")
    }
}

// 메시지 id는 1부터 시작하므로 0은 어떤 메시지보다 오래된 값이다 (ADR 0049)
val ChatRoom.sortKey: Long get() = lastMessageId ?: 0
