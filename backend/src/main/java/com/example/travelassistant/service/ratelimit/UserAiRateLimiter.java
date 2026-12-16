package com.example.travelassistant.service.ratelimit;

import com.example.travelassistant.config.AiProperties;
import com.example.travelassistant.exception.BusinessException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 基于 Caffeine + 滑动时间窗口的单用户 AI 请求限流器。
 */
@Component
public class UserAiRateLimiter {

    private final AiProperties aiProperties;
    private final Clock clock;
    private final Cache<Long, Deque<Long>> userBuckets;

    @Autowired
    public UserAiRateLimiter(AiProperties aiProperties) {
        this(aiProperties, Clock.systemUTC());
    }

    public UserAiRateLimiter(AiProperties aiProperties, Clock clock) {
        this.aiProperties = aiProperties;
        this.clock = clock;
        int windowSeconds = Math.max(10, aiProperties.getRateLimitWindowSeconds());
        this.userBuckets = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterAccess(Duration.ofSeconds(windowSeconds * 2L))
                .build();
    }

    /**
     * 尝试消耗一个 AI 调用配额；超出阈值直接抛出业务异常。
     */
    public void checkAndAcquire(Long userId) {
        if (!aiProperties.isRateLimitEnabled()) {
            return;
        }
        int maxRequests = Math.max(1, aiProperties.getRateLimitMaxRequests());
        long windowMillis = Math.max(1, aiProperties.getRateLimitWindowSeconds()) * 1000L;
        Long bucketKey = userId == null ? 0L : userId;

        Deque<Long> timestamps = userBuckets.get(bucketKey, key -> new ArrayDeque<>());
        long now = clock.millis();
        synchronized (timestamps) {
            long cutoff = now - windowMillis;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) {
                throw new BusinessException("AI 规划请求过于频繁，请在 " + aiProperties.getRateLimitWindowSeconds() + " 秒后重试");
            }
            timestamps.addLast(now);
        }
    }
}
