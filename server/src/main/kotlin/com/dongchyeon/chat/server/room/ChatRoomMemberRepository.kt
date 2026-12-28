package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.shared.room.RoomType
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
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

    // 내 채팅방 목록 한 페이지 (ADR 0024, 0040, 0049). 첫 페이지는 두 커서 값에 Long.MAX_VALUE가 들어온다.
    // 정렬값이 바뀌는 목록이라 인덱스로 받치지 못하고, 내 방을 모두 읽어 정렬한 뒤 자른다(ADR 0040에서 감수).
    // 나간 방은 빼고(ADR 0026), 개수는 limit 파라미터로 Spring Data가 붙인다(fetch first ? rows only)
    // TODO(learn): 커서 위치 (cursorKey, cursorRoomId) "다음"에 오는 방만 고르는 조건으로 바꾸기
    //  — 힌트: 정렬값이 커서와 같은 방이 페이지 경계에 걸칠 때(예측 질문의 30개 방). 지금 자리의 조건은 모든 방을 통과시킨다
    @Query(
        """
        select r from ChatRoomMember m join m.room r
        where m.user.id = :userId and m.leftAt is null
          and (:cursorKey = :cursorKey and :cursorRoomId = :cursorRoomId)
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
