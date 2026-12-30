package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.server.common.ApiException
import com.dongchyeon.chat.server.message.MessageRepository
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.room.ReadPositionResponse
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ReadService(
    private val chatRoomMemberRepository: ChatRoomMemberRepository,
    private val messageRepository: MessageRepository,
) {

    // 위치가 실제로 앞으로 움직였으면 true. 알림은 커밋된 뒤 호출한 쪽이 버퍼에 넣는다 (ADR 0056)
    @Transactional
    fun markRead(userId: Long, roomId: Long, messageId: Long): Boolean {
        requireActiveMember(roomId, userId)
        // 위치는 되돌릴 수 없다. 없는 큰 id를 받으면 앞으로 올 메시지까지 읽은 것이 된다
        if (!messageRepository.existsByIdAndRoomId(messageId, roomId)) {
            throw ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, "이 방의 메시지가 아닙니다.")
        }
        return chatRoomMemberRepository.advanceLastRead(roomId, userId, messageId) == 1
    }

    @Transactional(readOnly = true)
    fun positions(userId: Long, roomId: Long): List<ReadPositionResponse> {
        requireActiveMember(roomId, userId)
        return chatRoomMemberRepository.findReadPositions(roomId)
    }

    private fun requireActiveMember(roomId: Long, userId: Long) {
        val member = chatRoomMemberRepository.findByRoomIdAndUserId(roomId, userId)
        if (member == null || member.leftAt != null) {
            throw ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_ROOM_MEMBER, "참여 중인 방이 아닙니다.")
        }
    }
}
