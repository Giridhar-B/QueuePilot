package com.queuepilot.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

@Service
public class ApiKeyRateLimiter {

    private static final String RATE_LIMIT_KEY_PREFIX =
            "queuepilot:rate-limit:";

    private static final DefaultRedisScript<Long> INCREMENT_SCRIPT;

    static {
        INCREMENT_SCRIPT = new DefaultRedisScript<>();

        INCREMENT_SCRIPT.setScriptText("""
                local current = redis.call('INCR', KEYS[1])

                if current == 1 then
                    redis.call('PEXPIRE', KEYS[1], ARGV[1])
                end

                return current
                """);

        INCREMENT_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redisTemplate;

    @Value("${queuepilot.rate-limit.enabled:true}")
    private boolean enabled;

    @Value("${queuepilot.rate-limit.requests-per-window:100}")
    private int requestsPerWindow;

    @Value("${queuepilot.rate-limit.window:PT1M}")
    private Duration window;

    public ApiKeyRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public boolean isAllowed(String keyHash) {

        if (!enabled) {
            return true;
        }

        if (requestsPerWindow < 1
                || window == null
                || window.isZero()
                || window.isNegative()) {
            throw new IllegalStateException(
                    "Invalid API rate-limit configuration"
            );
        }

        String redisKey = RATE_LIMIT_KEY_PREFIX + keyHash;

        Long requestCount = redisTemplate.execute(
                INCREMENT_SCRIPT,
                List.of(redisKey),
                String.valueOf(window.toMillis())
        );

        if (requestCount == null) {
            throw new IllegalStateException(
                    "Redis did not return a rate-limit counter"
            );
        }

        return requestCount <= requestsPerWindow;
    }

    public long getRetryAfterSeconds() {
        return Math.max(1, window.toSeconds());
    }
}