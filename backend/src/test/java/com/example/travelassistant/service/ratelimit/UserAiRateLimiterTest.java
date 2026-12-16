package com.example.travelassistant.service.ratelimit;

import com.example.travelassistant.config.AiProperties;
import com.example.travelassistant.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserAiRateLimiterTest {

    @Test
    void shouldEnforceSlidingWindowPerUserAndRecoverAfterWindow() {
        AiProperties properties = new AiProperties();
        properties.setRateLimitEnabled(true);
        properties.setRateLimitMaxRequests(2);
        properties.setRateLimitWindowSeconds(60);

        AtomicLong currentMillis = new AtomicLong(1_000_000L);
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(currentMillis.get());
            }
        };

        UserAiRateLimiter limiter = new UserAiRateLimiter(properties, mutableClock);

        assertDoesNotThrow(() -> limiter.checkAndAcquire(1L));
        assertDoesNotThrow(() -> limiter.checkAndAcquire(1L));
        assertThrows(BusinessException.class, () -> limiter.checkAndAcquire(1L));

        // 其他用户不受影响
        assertDoesNotThrow(() -> limiter.checkAndAcquire(2L));

        // 超过时间窗口后恢复配额
        currentMillis.addAndGet(61_000L);
        assertDoesNotThrow(() -> limiter.checkAndAcquire(1L));
    }

    @Test
    void shouldBypassWhenDisabled() {
        AiProperties properties = new AiProperties();
        properties.setRateLimitEnabled(false);
        properties.setRateLimitMaxRequests(1);

        UserAiRateLimiter limiter = new UserAiRateLimiter(properties);
        assertDoesNotThrow(() -> limiter.checkAndAcquire(1L));
        assertDoesNotThrow(() -> limiter.checkAndAcquire(1L));
    }
}
