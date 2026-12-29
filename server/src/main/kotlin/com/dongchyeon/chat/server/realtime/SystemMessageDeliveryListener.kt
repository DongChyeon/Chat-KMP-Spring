package com.dongchyeon.chat.server.realtime

import com.dongchyeon.chat.server.message.SystemMessageSaved
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

// ADR 0047: 입장/퇴장 메시지는 저장한 트랜잭션이 커밋된 뒤에만 전달한다.
// 받을 사람은 이벤트에 이미 담겨 있다. 여기서 다시 조회하지 않는다 (ADR 0048)
@Component
class SystemMessageDeliveryListener(
    private val messageDelivery: MessageDelivery,
) {

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onSystemMessageSaved(event: SystemMessageSaved) {
        messageDelivery.deliver(event.sent)
    }
}
