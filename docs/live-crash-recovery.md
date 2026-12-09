# QueuePilot – Live Docker Worker-Crash Recovery Demonstration

## 1. Objective

This demonstration verifies QueuePilot's ability to recover an interrupted job after its worker container is forcefully terminated.

It validates the interaction between:

- PostgreSQL-backed job persistence.
- Worker execution leases.
- Heartbeats and lease renewal.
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
| Language | Java 21 |
| Backend | Spring Boot |
| Database | PostgreSQL 17 |
| Message transport | Redis Streams |
| Initial worker count | 1 |
| Job type | `WEBHOOK` |
| Webhook endpoint | `https://httpbin.org/delay/10` |
| Maximum attempts | 3 |

### 2.1 Temporary Demonstration Configuration

A temporary `docker-compose.demo.yml` override was used to shorten recovery intervals and make the demonstration practical.

| Configuration | Value |
|---|---:|
| Worker lease duration | 30 seconds |
| Worker heartbeat interval | 5 seconds |
| Pending-message idle threshold | 5,000 ms |
| Lease recovery polling interval | 2,000 ms |

These values were used specifically for the demonstration and should not be interpreted as the application's default production configuration.

The corresponding configuration was supplied through the temporary Docker Compose override. The exact environment-variable names are defined in that override file.

## 3. Demonstration Procedure

### Step 1: Start QueuePilot

Started PostgreSQL, Redis, the API, and one worker using Docker Compose with the temporary demonstration configuration.

### Step 2: Submit a Webhook Job

Submitted a `WEBHOOK` job targeting:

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

The API accepted the submission, and the job entered the `QUEUED` state before being picked up by the worker.

### Step 3: Verify Active Execution

Polled the job status endpoint until the job entered:

```text
RUNNING
```

This confirmed that a worker had claimed the job and started execution.

### Step 4: Forcefully Terminate the Worker

While the job was executing, terminated the worker container:

```bash
docker kill queuepilot-worker-1
```

Docker confirmed that the worker container was killed.

This simulated an unexpected worker failure rather than a graceful shutdown.

### Step 5: Verify the Interrupted Job State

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

The job was still marked `RUNNING` because its execution lease had not yet been recovered.

### Step 6: Start a Replacement Worker

Started a replacement worker using:

```bash
docker compose -f docker-compose.yml -f docker-compose.demo.yml up -d --scale worker=1 worker
```

The replacement worker shared the same PostgreSQL database and Redis instance.

### Step 7: Recover the Expired Execution Lease

The lease recovery service detected that the original worker's execution lease had expired.

The worker logs showed:

```text
Recovered 1 expired job lease(s)
```

The recovery process identified the abandoned execution and made the job eligible for another attempt.

The retry was scheduled and redispatched through the transactional outbox and Redis Streams processing flow.

### Step 8: Verify Successful Completion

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

The job completed successfully on its second execution attempt.

## 4. Observed Results

| Metric | Observed Result |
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
| Final completion timestamp | `2026-12-08T18:06:44.805714Z` |

### 4.1 Attempt-Level Database Evidence

The following query retrieves the persisted execution attempts associated with the demonstrated job:

```bash
docker exec -i queuepilot-postgres psql -U queuepilot -d queuepilot -c "SELECT attempt_number, worker_id, status, started_at, finished_at FROM job_attempts WHERE job_id='f164f581-7dcf-461f-88ed-c88727eee439' ORDER BY attempt_number;"
```

The query can be used to inspect the individual attempt records, including worker IDs, statuses, and timestamps.

The actual query output should be retained alongside this demonstration if detailed attempt-level evidence is required. No attempt-level values are inferred here beyond the verified job-level results.

**Final outcome:** The job was recovered and completed by a replacement worker on its second attempt.

## 5. What This Demonstrates

The live demonstration verified the following capabilities:

1. **Durable job persistence:** Job state remains available in PostgreSQL after worker termination.
2. **Execution lease management:** Active jobs are associated with execution leases.
3. **Heartbeat and lease renewal:** Active workers periodically renew their execution leases.
4. **Crash detection:** Expired leases allow the system to identify abandoned executions.
5. **Automatic recovery:** The recovery service makes interrupted jobs eligible for another attempt.
6. **Retry scheduling:** Recovered jobs are scheduled for another attempt according to the retry policy.
7. **Reliable redispatch:** The transactional outbox and Redis Streams provide the redispatch mechanism.
8. **Worker replacement:** Another worker can pick up and successfully complete the recovered job.

The demonstration specifically verifies PostgreSQL lease-based recovery. Redis pending-message recovery through `XCLAIM` is a separate mechanism and should not be confused with the expired database lease recovery observed here.

## 6. Delivery Semantics and Limitations

QueuePilot uses **at-least-once job processing**.

Worker crashes, message redelivery, or lease expiration can result in a job being executed more than once.

The database claim and lease mechanisms protect job state from outdated execution attempts. However, they do not provide a universal exactly-once guarantee for external side effects.

### 6.1 External Side-Effect Risk

In this demonstration, the first webhook request may have reached the external endpoint before the worker was terminated.

Consequently, the webhook could have been delivered twice:

1. The original worker may have sent the request before termination.
2. The replacement worker executed the recovered attempt and received a successful response.

The final `DELIVERED` result confirms that the replacement attempt received a successful HTTP response. It does not establish that the external endpoint processed only one request.

External operations should use idempotency mechanisms where supported. For webhook integrations, a stable idempotency key or event identifier can help the receiving service recognize repeated deliveries.

### 6.2 Scope of the Demonstration

This demonstration verifies one recorded worker-crash recovery scenario.

It does not establish:

- Exactly-once external delivery.
- That every possible crash timing has been tested.
- That an already-started external operation is automatically terminated when its worker loses its lease.
- That all infrastructure failures or message-delivery failure scenarios have been eliminated.

The demonstrated result validates the recovery path under the tested conditions, not universal failure-proof execution.

## 7. Cleanup

After completing the demonstration, the temporary Docker services and override file were removed without deleting persistent database volumes.

```bash
docker compose -f docker-compose.yml -f docker-compose.demo.yml down
rm docker-compose.demo.yml
```

The temporary demonstration configuration was not retained as part of the permanent application deployment configuration.

## 8. Conclusion

QueuePilot successfully recovered a running job after its worker container was forcefully terminated.

The job remained persisted in PostgreSQL, its expired execution lease was recovered, and the retry was redispatched through the transactional outbox and Redis Streams flow.

A replacement worker completed the webhook request successfully, moving the job from an interrupted first attempt to `SUCCEEDED` on its second attempt.

This provides a practical demonstration of QueuePilot's distributed job-processing and worker-recovery design while illustrating the at-least-once delivery semantics and external side-effect limitations associated with distributed execution.