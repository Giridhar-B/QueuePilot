
package com.queuepilot.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisConsumerGroupInitializer implements ApplicationRunner {

    private final StringRedisTemplate redisTemplate;
    private final String streamKey;
    private final String consumerGroup;
    private final boolean workerEnabled;

    public RedisConsumerGroupInitializer(
            StringRedisTemplate redisTemplate,
            @Value("${queuepilot.redis.stream-key:queuepilot:jobs}")
            String streamKey,
            @Value("${queuepilot.worker.consumer-group:queuepilot-workers}")
            String consumerGroup,
            @Value("${queuepilot.worker.enabled:true}")
            boolean workerEnabled
    ) {
        this.redisTemplate = redisTemplate;
        this.streamKey = streamKey;
        this.consumerGroup = consumerGroup;
        this.workerEnabled = workerEnabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!workerEnabled) {
            return;
        }

        try {
            redisTemplate.execute((RedisConnection connection) ->
                    connection.xGroupCreate(
                            streamKey.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            consumerGroup,
                            ReadOffset.from("0-0"),
                            true
                    )
            );
        } catch (Exception exception) {
            if (isGroupAlreadyExists(exception)) {
                return;
            }

            throw new IllegalStateException(
                    "Failed to initialize Redis consumer group: " + consumerGroup,
                    exception
            );
        }
    }

    private boolean isGroupAlreadyExists(Throwable exception) {
        Throwable current = exception;

        while (current != null) {
            String message = current.getMessage();

            if (message != null && message.contains("BUSYGROUP")) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }
}
