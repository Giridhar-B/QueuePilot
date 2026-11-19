package com.queuepilot.repository;

import com.queuepilot.entity.OutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
}