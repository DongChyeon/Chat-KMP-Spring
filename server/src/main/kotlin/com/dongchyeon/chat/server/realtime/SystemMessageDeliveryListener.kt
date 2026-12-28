package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.message.SystemMessageSaved
import org.springframework.stereotype.Component

// ADR 0047: 입장/퇴장 메시지는 저장한 트랜잭션이 커밋된 뒤에만 전달한다.
// 받을 사람은 이벤트에 이미 담겨 있다. 여기서 다시 조회하지 않는다 (ADR 0048)
@Component
class SystemMessageDeliveryListener(
    private val messageDelivery: MessageDelivery,
) {

    // TODO(learn): 이 메서드가 저장한 트랜잭션이 커밋에 성공했을 때만 불리게 선언하기 — 힌트: @TransactionalEventListener, phase
    fun onSystemMessageSaved(event: SystemMessageSaved) {
        messageDelivery.deliver(event.sent)
    }
}
