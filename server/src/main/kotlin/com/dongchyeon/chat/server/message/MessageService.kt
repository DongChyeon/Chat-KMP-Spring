package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.server.room.ChatRoomMemberRepository
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.message.MessageResponse
import com.dongchyeon.chat.shared.message.MessageRules
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import kotlin.time.toKotlinInstant

@Service
class MessageService(
    private val chatRoomMemberRepository: ChatRoomMemberRepository,
    private val messageRepository: MessageRepository,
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
        room.updateLastMessage(checkNotNull(message.id)) // ADR 0040, 0046: dirty checking으로 커밋 때 함께 반영된다

        val recipients = chatRoomMemberRepository.findActiveMemberUserIds(roomId)
        return SentMessage(message.toResponse(), recipients)
    }
}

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
