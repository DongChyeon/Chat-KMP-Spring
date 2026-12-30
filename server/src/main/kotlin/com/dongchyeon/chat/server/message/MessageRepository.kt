package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.shared.message.MessageType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface MessageRepository : JpaRepository<Message, Long> {
    fun existsByIdAndRoomId(id: Long, roomId: Long): Boolean

    fun countByRoomIdAndType(roomId: Long, type: MessageType): Long

    // 이력: beforeId보다 오래된 메시지를 최신순으로. 첫 페이지는 beforeId = Long.MAX_VALUE.
    // sender를 fetch join한다. 응답에 닉네임을 담으므로 일반 join이면 메시지마다 users 조회가 나간다(N+1)
    // ADR 0050, 0051: (visibleAfter, beforeId) 사이만 읽는다. (room_id, id) 인덱스의 한 범위라 경계에서 스캔이 멈춘다
    @Query(
        """
        select m from Message m join fetch m.sender
        where m.room.id = :roomId and m.id < :beforeId and m.id > :visibleAfter
        order by m.id desc
        """,
    )
    fun findBefore(roomId: Long, visibleAfter: Long, beforeId: Long, limit: Limit): List<Message>

    // 이어받기(ADR 0039): afterId보다 새 메시지를 오래된 순으로. 경계는 호출한 쪽이 afterId에 반영해 넘긴다
    @Query(
        """
        select m from Message m join fetch m.sender
        where m.room.id = :roomId and m.id > :afterId
        order by m.id asc
        """,
    )
    fun findAfter(roomId: Long, afterId: Long, limit: Limit): List<Message>
}
