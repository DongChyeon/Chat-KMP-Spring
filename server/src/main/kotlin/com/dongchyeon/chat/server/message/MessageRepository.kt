package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.shared.message.MessageType
import org.springframework.data.jpa.repository.JpaRepository

interface MessageRepository : JpaRepository<Message, Long> {
    fun countByRoomIdAndType(roomId: Long, type: MessageType): Long
}
