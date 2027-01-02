package com.dongchyeon.chat.shared.room

import kotlinx.serialization.Serializable

// ADR 0059: 메시지별 안 읽은 사람 수는 앱이 "위치가 메시지 id보다 작은 사람 수"로 센다.
// 조회와 알림이 엇갈려 도착할 수 있으므로 앱은 사람별로 큰 위치만 남긴다
@Serializable
data class ReadPositionResponse(
    val userId: Long,
    val lastReadMessageId: Long,
)
