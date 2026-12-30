package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.server.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.ColumnDefault
import java.time.Instant

// ADR 0020: 사용자와 채팅방의 N:M을 푸는 중간 엔티티
@Entity
@Table(
    name = "chat_room_members",
    // ADR 0025: unique가 내 방 목록(user_id로 찾고 room_id 순서)을 겸하고, room_id 인덱스가 참여자 조회를 맡는다
    uniqueConstraints = [UniqueConstraint(columnNames = ["user_id", "room_id"])],
    indexes = [Index(name = "idx_chat_room_members_room_id", columnList = "room_id")],
)
class ChatRoomMember(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "room_id", nullable = false)
    val room: ChatRoom,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
        protected set

    @Column(nullable = false, updatable = false)
    val joinedAt: Instant = Instant.now()

    // ADR 0026: 나가도 행을 지우지 않고 나간 시각을 남긴다. null이면 참여 중이다
    var leftAt: Instant? = null
        protected set

    // ADR 0050, 0051: 이 id보다 큰 메시지만 보인다. 참여할 때 방의 last_message_id(없으면 0)를 넣는다.
    // 기본값 0은 ddl-auto가 기존 행에 칸을 추가할 때 쓴다(기존 참여자는 전체 이력을 본다)
    @ColumnDefault("0")
    @Column(nullable = false)
    var visibleAfterMessageId: Long = room.lastMessageId ?: 0
        protected set

    // ADR 0052: 이 id까지 읽었다. 참여할 때는 경계와 같은 값에서 시작한다 (ADR 0057).
    // 참여 중에는 엔티티로 바꾸지 않고 ChatRoomMemberRepository.advanceLastRead로만 옮긴다 (ADR 0054)
    @ColumnDefault("0")
    @Column(nullable = false)
    var lastReadMessageId: Long = visibleAfterMessageId
        protected set

    fun leave() {
        leftAt = Instant.now()
    }

    // 입장 메시지(JOIN)를 저장하기 전에 불러야 한다. 뒤에 부르면 경계가 JOIN의 id가 되어 본인에게 JOIN이 안 보인다
    fun rejoin() {
        leftAt = null
        visibleAfterMessageId = room.lastMessageId ?: 0
        lastReadMessageId = visibleAfterMessageId // ADR 0057
    }
}
