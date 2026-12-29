package com.dongchyeon.chat.server.message

import com.dongchyeon.chat.shared.ApiPaths
import com.dongchyeon.chat.shared.CursorPage
import com.dongchyeon.chat.shared.message.MessageResponse
import com.dongchyeon.chat.shared.message.MessageRules
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
class MessageController(
    private val messageService: MessageService,
) {

    // 방에 들어갈 때는 cursor·after 없이 최신 페이지를, 재연결하면 after로 놓친 메시지를 받는다 (ADR 0039)
    @GetMapping(ApiPaths.ROOM_MESSAGES)
    fun history(
        @AuthenticationPrincipal userId: Long,
        @PathVariable roomId: Long,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) after: Long?,
        @RequestParam(required = false) size: Int?,
    ): CursorPage<MessageResponse> =
        messageService.history(userId, roomId, cursor, after, size ?: MessageRules.PAGE_SIZE_DEFAULT)
}
