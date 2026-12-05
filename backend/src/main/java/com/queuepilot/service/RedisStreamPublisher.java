
package com.queuepilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.entity.OutboxEvent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
public class RedisStreamPublisher {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final String streamKey;

    public RedisStreamPublisher(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${queuepilot.redis.stream-key:queuepilot:jobs}")
            String streamKey
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.streamKey = streamKey;
    }

    public RecordId publish(OutboxEvent event) {

        Map<String, String> fields = new HashMap<>();

        fields.put("eventId", event.getId().toString());
        fields.put("eventType", event.getEventType());
        fields.put("payload", serializePayload(event));
        fields.put("createdAt", event.getCreatedAt().toString());

        MapRecord<String, String, String> record =
                MapRecord.create(streamKey, fields);

        return redisTemplate.opsForStream().add(record);
    }

    private String serializePayload(OutboxEvent event) {
        try {
            return objectMapper.writeValueAsString(event.getPayload());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "Failed to serialize outbox event payload",
                    exception
            );
        }
    }
}
