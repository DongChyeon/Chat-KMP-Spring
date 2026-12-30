package com.dongchyeon.chat.shared.room

object RoomRules {
    const val NAME_MAX_LENGTH = 50
    const val PAGE_SIZE_DEFAULT = 20
    const val PAGE_SIZE_MAX = 50
    const val UNREAD_COUNT_MAX = 99 // 넘으면 "99+"로 보여 준다 (ADR 0053)

    fun isValidName(name: String): Boolean = name.isNotBlank() && name.length <= NAME_MAX_LENGTH
}
