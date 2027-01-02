package com.dongchyeon.chat.server.realtime

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("realtime")
data class RealtimeProperties(
    val authTimeout: Duration,
    val readFlushInterval: Duration = Duration.ofSeconds(1), // 읽음 알림을 모으는 주기 (ADR 0056)
)
