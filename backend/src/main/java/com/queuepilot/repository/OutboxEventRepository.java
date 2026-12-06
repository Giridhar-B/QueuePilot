
package com.queuepilot.repository;

import com.queuepilot.entity.OutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository
        extends JpaRepository<OutboxEvent, UUID> {

    @Query(value = """
            SELECT *
            FROM outbox_events
            WHERE published_at IS NULL
              AND available_at <= :now
              AND (
                  lease_expires_at IS NULL
                  OR lease_expires_at <= :now
              )
            ORDER BY available_at ASC, created_at ASC
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> findPendingEventsForUpdate(
            @Param("now") Instant now,
            @Param("batchSize") int batchSize
    );

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE outbox_events
            SET published_at = :publishedAt,
                lease_owner = NULL,
                lease_expires_at = NULL,
                last_error = NULL
            WHERE id = :eventId
              AND lease_owner = :publisherId
              AND published_at IS NULL
            """, nativeQuery = true)
    int markPublishedIfOwned(
            @Param("eventId") UUID eventId,
            @Param("publisherId") String publisherId,
            @Param("publishedAt") Instant publishedAt
    );

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE outbox_events
            SET last_error = :error
            WHERE id = :eventId
              AND lease_owner = :publisherId
              AND published_at IS NULL
            """, nativeQuery = true)
    int recordFailureIfOwned(
            @Param("eventId") UUID eventId,
            @Param("publisherId") String publisherId,
            @Param("error") String error
    );
}
