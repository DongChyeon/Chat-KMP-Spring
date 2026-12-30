package com.dongchyeon.chat.server.room

// countUnread 네이티브 쿼리의 결과 한 줄. 컬럼 별칭과 프로퍼티 이름이 같아야 한다
interface RoomUnreadCount {
    val roomId: Long
    val unreadCount: Long
}
