
package com.queuepilot.service;

import com.queuepilot.entity.OutboxEvent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class OutboxPublishingScheduler {

    private final OutboxPublisherService outboxPublisherService;
    private final RedisStreamPublisher redisStreamPublisher;

    @Value("${queuepilot.outbox.enabled:true}")
    private boolean enabled;

    public OutboxPublishingScheduler(
            OutboxPublisherService outboxPublisherService,
            RedisStreamPublisher redisStreamPublisher
    ) {
        this.outboxPublisherService = outboxPublisherService;
        this.redisStreamPublisher = redisStreamPublisher;
    }

    @Scheduled(fixedDelayString = "${queuepilot.outbox.poll-interval-ms:1000}")
    public void publishPendingEvents() {

        if (!enabled) {
            return;
        }

        List<OutboxEvent> events =
                outboxPublisherService.claimPendingEvents();

        for (OutboxEvent event : events) {
            try {
                redisStreamPublisher.publish(event);

                boolean acknowledged =
                        outboxPublisherService.markPublished(event.getId());

                if (!acknowledged) {
                    System.err.println(
                            "Could not acknowledge outbox event: "
                                    + event.getId()
                    );
                }

            } catch (Exception exception) {
                outboxPublisherService.recordFailure(
                        event.getId(),
                        exception.getMessage()
                );

                System.err.println(
                        "Failed to publish outbox event "
                                + event.getId()
                                + ": "
                                + exception.getMessage()
                );
            }
        }
    }
}
