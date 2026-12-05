
package com.queuepilot.service;

import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.OutboxEventRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxPublisherService {

    private static final int MAX_ERROR_LENGTH = 2000;

    private final OutboxEventRepository outboxEventRepository;

    private final String publisherId = UUID.randomUUID().toString();

    @Value("${queuepilot.outbox.batch-size:50}")
    private int batchSize;

    @Value("${queuepilot.outbox.lease-seconds:30}")
    private long leaseSeconds;

    public OutboxPublisherService(
            OutboxEventRepository outboxEventRepository
    ) {
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public List<OutboxEvent> claimPendingEvents() {

        Instant now = Instant.now();
        Instant leaseExpiry = now.plusSeconds(leaseSeconds);

        List<OutboxEvent> events =
                outboxEventRepository.findPendingEventsForUpdate(
                        now,
                        batchSize
                );

        for (OutboxEvent event : events) {
            event.claimForPublishing(
                    publisherId,
                    now,
                    leaseExpiry
            );
        }

        return events;
    }

    @Transactional
    public boolean markPublished(UUID eventId) {

        int updatedRows = outboxEventRepository.markPublishedIfOwned(
                eventId,
                publisherId,
                Instant.now()
        );

        return updatedRows == 1;
    }

    @Transactional
    public boolean recordFailure(UUID eventId, String error) {

        String safeError = error == null
                ? "Unknown publishing error"
                : error;

        if (safeError.length() > MAX_ERROR_LENGTH) {
            safeError = safeError.substring(0, MAX_ERROR_LENGTH);
        }

        int updatedRows = outboxEventRepository.recordFailureIfOwned(
                eventId,
                publisherId,
                safeError
        );

        return updatedRows == 1;
    }
}
