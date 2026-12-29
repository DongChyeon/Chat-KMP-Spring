package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.shared.error.ErrorCode
import org.springframework.http.HttpStatus
import java.util.Base64

// ADR 0024: 앱은 커서를 해석하지 않고 그대로 돌려보낸다.
// ADR 0039: 커서에 방향을 담는다. 이전 페이지(id 내림차순)와 이어받기(id 오름차순)를 커서 하나로 이어 간다
object MessageCursor {
    private const val VERSION = "v1"
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    enum class Direction(val code: String) { BEFORE("b"), AFTER("a") }

    data class Position(val direction: Direction, val messageId: Long)

    fun encode(position: Position): String =
        encoder.encodeToString("$VERSION:${position.direction.code}:${position.messageId}".toByteArray())

    fun decode(cursor: String): Position {
        val parts = runCatching { String(decoder.decode(cursor)) }.getOrNull()?.split(":")
        val position = parts
            ?.takeIf { it.size == 3 && it[0] == VERSION }
            ?.let { (_, code, id) ->
                val direction = Direction.entries.firstOrNull { it.code == code }
                val messageId = id.toLongOrNull()
                if (direction != null && messageId != null) Position(direction, messageId) else null
            }
            ?.takeIf { it.messageId >= 0 }
        return position ?: throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CURSOR, "잘못된 커서입니다.")
    }
}
