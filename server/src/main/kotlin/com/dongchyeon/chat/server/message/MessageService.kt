package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.server.room.ChatRoom
import com.dongchyeon.chat.server.room.ChatRoomMemberRepository
import com.dongchyeon.chat.server.user.User
import com.dongchyeon.chat.shared.CursorPage
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.message.MessageResponse
import com.dongchyeon.chat.shared.message.MessageRules
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Limit
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import kotlin.time.toKotlinInstant

@Service
class MessageService(
    private val chatRoomMemberRepository: ChatRoomMemberRepository,
    private val messageRepository: MessageRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {

    // ADR 0035: 저장만 한다. 응답과 전달은 이 메서드가 끝나 커밋된 뒤 호출한 쪽이 한다
    @Transactional
    fun sendText(senderId: Long, roomId: Long, content: String): SentMessage {
        if (!MessageRules.isValidContent(content)) {
            throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_MESSAGE_CONTENT, "메시지는 1~${MessageRules.CONTENT_MAX_LENGTH}자여야 합니다.")
        }
        // ADR 0026: 나간 방에는 보낼 수 없다
        val member = chatRoomMemberRepository.findByRoomIdAndUserId(roomId, senderId)
        if (member == null || member.leftAt != null) {
            throw ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_ROOM_MEMBER, "참여 중인 방이 아닙니다.")
        }

        val room = member.room
        val message = messageRepository.save(Message.text(room, member.user, content))
        // ADR 0058: 보낸 사람은 자기 메시지까지 읽은 것으로 본다
        chatRoomMemberRepository.advanceLastRead(roomId, senderId, checkNotNull(message.id))
        room.updateLastMessage(checkNotNull(message.id)) // ADR 0040, 0046: dirty checking으로 커밋 때 함께 반영된다

        val recipients = chatRoomMemberRepository.findActiveMemberUserIds(roomId)
        return SentMessage(message.toResponse(), recipients)
    }

    // 메시지 이력 (ADR 0039, 0050, 0051). 셋 중 하나로 부른다.
    // - 아무것도 없으면 최신 페이지, cursor가 있으면 그 커서의 방향으로 이어서
    // - after가 있으면 그 id 뒤부터 오래된 순으로 (재연결 이어받기. 겹침 폭은 앱이 정한다)
    @Transactional(readOnly = true)
    fun history(userId: Long, roomId: Long, cursor: String?, after: Long?, size: Int): CursorPage<MessageResponse> {
        if (size !in 1..MessageRules.PAGE_SIZE_MAX) {
            throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, "size는 1~${MessageRules.PAGE_SIZE_MAX}이어야 합니다.")
        }
        if (cursor != null && after != null) {
            throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, "cursor와 after는 함께 보낼 수 없습니다.")
        }
        if (after != null && after < 0) {
            throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, "after는 0 이상이어야 합니다.")
        }
        // ADR 0026: 나간 방의 이력은 볼 수 없다
        val member = chatRoomMemberRepository.findByRoomIdAndUserId(roomId, userId)
        if (member == null || member.leftAt != null) {
            throw ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_ROOM_MEMBER, "참여 중인 방이 아닙니다.")
        }

        val position = when {
            cursor != null -> MessageCursor.decode(cursor)
            after != null -> MessageCursor.Position(MessageCursor.Direction.AFTER, after)
            else -> MessageCursor.Position(MessageCursor.Direction.BEFORE, Long.MAX_VALUE)
        }

        // 다음 페이지가 있는지 알기 위해 하나 더 가져온다 (ADR 0024)
        val limit = Limit.of(size + 1)
        val fetched = when (position.direction) {
            MessageCursor.Direction.BEFORE ->
                messageRepository.findBefore(roomId, member.visibleAfterMessageId, position.messageId, limit)
            MessageCursor.Direction.AFTER -> {
                // 이미 받은 것(after)과 보여 주면 안 되는 것(경계) 중 뒤쪽부터. 경계만 쓰면 커서가 앞으로 나아가지 않는다
                val lowerBound = maxOf(position.messageId, member.visibleAfterMessageId)
                messageRepository.findAfter(roomId, lowerBound, limit)
            }
        }

        val hasNext = fetched.size > size
        val messages = fetched.take(size)
        // 커서에는 응답에 담긴 마지막 메시지의 id와 방향을 넣는다
        val nextCursor = if (hasNext) {
            MessageCursor.encode(MessageCursor.Position(position.direction, checkNotNull(messages.last().id)))
        } else {
            null
        }
        return CursorPage(items = messages.map { it.toResponse() }, nextCursor = nextCursor)
    }

    // ADR 0041: 참여/퇴장을 처리하는 트랜잭션 안에서 불러야 한다. 그 트랜잭션이 롤백되면 메시지도 이벤트도 사라진다
    @Transactional(propagation = Propagation.MANDATORY)
    fun recordJoin(room: ChatRoom, user: User) = recordSystem(Message.join(room, user), room, user)

    @Transactional(propagation = Propagation.MANDATORY)
    fun recordLeave(room: ChatRoom, user: User) = recordSystem(Message.leave(room, user), room, user)

    private fun recordSystem(message: Message, room: ChatRoom, subject: User) {
        messageRepository.save(message)
        // ADR 0058: JOIN은 본인에게 안 읽은 메시지가 아니다. LEAVE의 당사자는 이미 나가서 바뀌는 행이 없다
        chatRoomMemberRepository.advanceLastRead(checkNotNull(room.id), checkNotNull(subject.id), checkNotNull(message.id))
        room.updateLastMessage(checkNotNull(message.id)) // ADR 0040, 0046

        // ADR 0048: 지금 참여 중인 사람 + 당사자. 퇴장이면 left_at이 채워진 당사자도 받는다
        val recipients = (chatRoomMemberRepository.findActiveMemberUserIds(checkNotNull(room.id)) + checkNotNull(subject.id)).distinct()
        // ADR 0047: 리스너는 커밋된 뒤에 전달한다
        eventPublisher.publishEvent(SystemMessageSaved(SentMessage(message.toResponse(), recipients)))
    }
}

data class SystemMessageSaved(val sent: SentMessage)

// 보낸 사람 자신도 recipientUserIds에 들어 있다. 다른 기기로도 받아야 한다
data class SentMessage(val message: MessageResponse, val recipientUserIds: List<Long>)

fun Message.toResponse() = MessageResponse(
    id = checkNotNull(id),
    roomId = checkNotNull(room.id),
    type = type,
    senderId = checkNotNull(sender.id),
    senderNickname = sender.nickname,
    content = content,
    createdAt = createdAt.toKotlinInstant(),
)
