# Live Docker Worker-Crash Recovery Demonstration

## 1. Objective

This demonstration verifies QueuePilot's ability to recover an interrupted job after its worker container is forcefully terminated.

It validates the interaction between:

- PostgreSQL-backed job persistence.
- Worker execution leases.
- Lease expiration and recovery.
- Retry scheduling.
- Transactional outbox publishing.
- Redis Streams message delivery.
- Replacement worker execution.

The objective is to demonstrate that a job interrupted by a worker crash can be recovered and completed by another worker without manually resubmitting the job.

## 2. Test Environment

| Component | Configuration |
|---|---|
| Application | QueuePilot |
| Runtime | Docker Compose |
| Backend | Java 21, Spring Boot |
| Database | PostgreSQL 17 |
| Message transport | Redis Streams |
| Worker count | 1 worker initially |
| Job type | WEBHOOK |
| Webhook endpoint | `https://httpbin.org/delay/10` |
| Maximum attempts | 3 |

### Temporary demonstration configuration

A temporary `docker-compose.demo.yml` override was used to shorten recovery intervals and make the demonstration practical.

| Configuration | Value |
|---|---:|
| Worker lease duration | 30 seconds |
| Worker heartbeat interval | 5 seconds |
| Pending-message idle threshold | 5,000 ms |
| Lease recovery polling interval | 2,000 ms |

These values were used specifically for the demonstration and should not be interpreted as the application's default production configuration.

## 3. Demonstration Procedure

### Step 1: Start QueuePilot

Started PostgreSQL, Redis, the API, and one worker using Docker Compose with the temporary demonstration configuration.

### Step 2: Submit a webhook job

Submitted a WEBHOOK job targeting:

```text
https://httpbin.org/delay/10
```

The job was configured with:

```json
{
  "type": "WEBHOOK",
  "maxAttempts": 3
}
```

The job was accepted and entered the `QUEUED` state before being picked up by the worker.

### Step 3: Verify active execution

Polled the job status endpoint until the job entered:

```text
RUNNING
```

This confirmed that a worker had claimed the job and started execution.

### Step 4: Forcefully terminate the worker

While the job was executing, terminated the worker container:

```bash
docker kill queuepilot-worker-1
```

Docker confirmed that the worker container was killed.

This simulated an unexpected worker failure rather than a graceful shutdown.

### Step 5: Verify the interrupted job state

Queried the job through the API after terminating the worker.

The observed response included:

```json
{
  "attemptCount": 1,
  "completedAt": null,
  "status": "RUNNING",
  "lastError": null
}
```

The job remained persisted in PostgreSQL even though the worker responsible for its execution had terminated.

### Step 6: Start a replacement worker

Started a replacement worker using:

```bash
docker compose -f docker-compose.yml -f docker-compose.demo.yml up -d --scale worker=1 worker
```

The replacement worker shared the same PostgreSQL database and Redis instance.

### Step 7: Recover the expired execution lease

The lease recovery service detected that the original worker's execution lease had expired.

The worker logs showed:

```text
Recovered 1 expired job lease(s)
```

The abandoned job became eligible for another execution attempt.

The retry was scheduled and redispatched through the transactional outbox and Redis Streams processing flow.

### Step 8: Verify successful completion

The replacement worker picked up the recovered job and executed the webhook request successfully.

The final API response showed:

```json
{
  "attemptCount": 2,
  "completedAt": "2026-12-08T18:06:44.805714Z",
  "status": "SUCCEEDED",
  "lastError": null
}
```

The execution result contained:

```json
{
  "status": "DELIVERED",
  "durationMs": 11212,
  "httpStatus": 200
}
```

## 4. Observed Results

| Metric | Observed result |
|---|---|
| Job ID | `f164f581-7dcf-461f-88ed-c88727eee439` |
| Initial job status | `RUNNING` |
| Initial attempt count | 1 |
| Worker termination | Successful |
| PostgreSQL job persistence | Verified |
| Expired lease recovery | Successful |
| Recovery log | `Recovered 1 expired job lease(s)` |
| Final attempt count | 2 |
| Final HTTP status | 200 |
| Webhook result | `DELIVERED` |
| Final job status | `SUCCEEDED` |

**Final outcome: The job was successfully recovered and completed by a replacement worker on its second attempt.**

## 5. What This Demonstrates

The live demonstration verified the following capabilities:

1. **Durable job persistence:** Job state remains available in PostgreSQL after worker termination.
2. **Execution lease management:** Active jobs are associated with execution leases.
3. **Crash detection:** Expired leases allow the system to identify abandoned executions.
4. **Automatic recovery:** The recovery service makes interrupted jobs eligible for another attempt.
5. **Retry scheduling:** Recovered jobs are scheduled for another execution according to retry policy.
6. **Reliable redispatch:** The transactional outbox and Redis Streams provide the redispatch mechanism.
7. **Worker replacement:** Another worker can pick up and successfully complete the recovered job.

## 6. Delivery Semantics and Limitations

QueuePilot uses **at-least-once job processing**.

Worker crashes, message redelivery, or lease expiration can result in a job being executed more than once.

The database claim and lease mechanisms protect job state from outdated execution attempts. However, they do not provide a universal exactly-once guarantee for external side effects.

External operations should use idempotency mechanisms where supported.

This demonstration verifies the recorded worker-crash recovery scenario. It does not establish that every possible crash timing or external-service failure has been eliminated.

## 7. Cleanup

After completing the demonstration, the temporary Docker services and override file were removed without deleting persistent database volumes.

```bash
docker compose -f docker-compose.yml -f docker-compose.demo.yml down
rm docker-compose.demo.yml
```

The temporary demonstration configuration was not retained as part of the permanent application deployment configuration.

## 8. Conclusion

QueuePilot successfully recovered a running job after its worker container was forcefully terminated.

The job remained persisted in PostgreSQL, its expired execution lease was recovered, and the retry was redispatched through the outbox and Redis Streams flow.

A replacement worker completed the webhook request successfully, moving the job from an interrupted first attempt to `SUCCEEDED` on its second attempt.

This provides a practical demonstration of QueuePilot's distributed job-processing and worker-recovery design.