package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.shared.room.ReadPositionResponse
import com.dongchyeon.chat.shared.room.RoomType
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface ChatRoomMemberRepository : JpaRepository<ChatRoomMember, Long> {

    // 참여자 테이블을 자기 자신과 조인해 두 사람이 함께 속한 방을 찾는다 (ADR 0022)
    @Query(
        """
        select m1.room from ChatRoomMember m1
        join ChatRoomMember m2 on m2.room = m1.room
        where m1.user.id = :userId and m2.user.id = :otherUserId and m1.room.type = :type
        """,
    )
    fun findSharedRoom(userId: Long, otherUserId: Long, type: RoomType): ChatRoom?

    fun findByRoomIdAndUserId(roomId: Long, userId: Long): ChatRoomMember?

    // ADR 0042: 재참여와 퇴장이 정확히 한 번만 성공하도록 참여 행을 잠그고 읽는다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from ChatRoomMember m where m.room.id = :roomId and m.user.id = :userId")
    fun findByRoomIdAndUserIdForUpdate(roomId: Long, userId: Long): ChatRoomMember?

    // ADR 0028: 참여 중인 참여자만, 들어온 순서대로.
    // fetch join으로 사용자까지 이 쿼리에서 채운다. 일반 join이면 m.user가 프록시로 남아 참여자마다 users 조회가 나간다(N+1)
    @Query(
        """
        select m from ChatRoomMember m
        join fetch m.user
        where m.room.id = :roomId and m.leftAt is null
        order by m.id
        """,
    )
    fun findActiveMembers(roomId: Long): List<ChatRoomMember>

    // 실시간 전달 대상: 참여 중인 사람의 userId만 (ADR 0043). 사용자 행까지 읽을 필요가 없다
    @Query("select m.user.id from ChatRoomMember m where m.room.id = :roomId and m.leftAt is null")
    fun findActiveMemberUserIds(roomId: Long): List<Long>

    // ADR 0054: 읽음 위치를 messageId로 옮기고 바뀐 행 수(0 또는 1)를 돌려준다.
    // 영속성 컨텍스트를 거치지 않으므로, 이미 읽어 둔 ChatRoomMember의 lastReadMessageId는 옛 값이다
    @Modifying
    @Query(
        """
        update ChatRoomMember m set m.lastReadMessageId = :messageId
        where m.room.id = :roomId and m.user.id = :userId and m.leftAt is null and m.lastReadMessageId < :messageId
        """,
    )
    fun advanceLastRead(roomId: Long, userId: Long, messageId: Long): Int

    // 참여자별 읽음 위치 (ADR 0059)
    @Query(
        """
        select new com.dongchyeon.chat.shared.room.ReadPositionResponse(m.user.id, m.lastReadMessageId)
        from ChatRoomMember m
        where m.room.id = :roomId and m.leftAt is null
        order by m.id
        """,
    )
    fun findReadPositions(roomId: Long): List<ReadPositionResponse>

    // 방마다 내 읽음 위치 뒤의 메시지 수. 쿼리 한 번으로 구하고, 방마다 cap개까지만 센다 (ADR 0053).
    // 서브쿼리 안의 limit이 필요해 JPQL 대신 네이티브 SQL을 쓴다
    // count 옆의 limit은 이미 1행이 된 결과를 자르므로, 안쪽에서 먼저 cap행으로 자르고 센다
    @Query(
        nativeQuery = true,
        value = """
        select m.room_id as "roomId",
          (select count(*) from (
            select msg.id from messages msg
            where m.last_read_message_id < msg.id and m.room_id = msg.room_id
            limit :cap
          ) t) as "unreadCount"
        from chat_room_members m
        where m.user_id = :userId and m.room_id in (:roomIds)
        """,
    )
    fun countUnread(userId: Long, roomIds: Collection<Long>, cap: Int): List<RoomUnreadCount>

    // 내 채팅방 목록 한 페이지 (ADR 0024, 0040, 0049). 첫 페이지는 두 커서 값에 Long.MAX_VALUE가 들어온다.
    // 정렬값이 바뀌는 목록이라 인덱스로 받치지 못하고, 내 방을 모두 읽어 정렬한 뒤 자른다(ADR 0040에서 감수).
    // 나간 방은 빼고(ADR 0026), 개수는 limit 파라미터로 Spring Data가 붙인다(fetch first ? rows only)
    // 커서 다음 = 정렬값이 더 작거나, 같으면 room_id가 더 작은 방. 정렬값이 같은 방(메시지 없는 방은 모두 0)이 경계에서 빠지지 않는다.
    // or 전체를 괄호로 감싼다. and가 먼저 묶여 내 방·참여 중 조건이 한쪽에만 걸리면 남의 방이 섞인다
    @Query(
        """
        select r from ChatRoomMember m join m.room r
        where m.user.id = :userId and m.leftAt is null
          and (coalesce(r.lastMessageId, 0) < :cursorKey or (coalesce(r.lastMessageId, 0) = :cursorKey and r.id < :cursorRoomId))
        order by coalesce(r.lastMessageId, 0) desc, r.id desc
        """,
    )
    fun findMyRooms(userId: Long, cursorKey: Long, cursorRoomId: Long, limit: Limit): List<ChatRoom>

    // 1:1 방들의 상대 닉네임을 한 번에 (ADR 0029).
    // 상대가 나갔어도 그 방은 여전히 "그 사람과의 방"이므로 left_at은 보지 않는다
    @Query(
        """
        select new com.dongchyeon.chat.server.room.DirectPartner(m.room.id, u.nickname)
        from ChatRoomMember m join m.user u
        where m.room.id in :roomIds and m.user.id <> :userId
        """,
    )
    fun findDirectPartners(roomIds: Collection<Long>, userId: Long): List<DirectPartner>
}
