# QueuePilot – Worker Scaling Benchmark Analysis

## 1. Objective

This benchmark evaluates how QueuePilot's job-processing throughput and end-to-end latency change when scaling the number of worker containers.

The experiment compares:

- A single-worker configuration.
- A three-worker configuration.

The objective is to measure the impact of horizontal worker scaling on job-processing performance while checking whether the tested workload produces duplicate successful executions.

## 2. Test Environment

| Component | Configuration |
|---|---|
| Application | QueuePilot |
| Language | Java 21 |
| Backend | Spring Boot 4.1.2 |
| Database | PostgreSQL 17 |
| Message transport | Redis Streams |
| Runtime | Docker Compose |
| Job handler | EMAIL |
| Benchmark script | `scripts/benchmark.py` |

The same application version, workload configuration, machine, and Docker resource allocation were used for both worker configurations.

### 2.1 Hardware and Runtime Allocation

| Resource | Configuration |
|---|---|
| CPU | Intel Core i7-1360P (13th Gen) |
| Physical RAM | 15.69 GB |
| Docker CPU allocation | 16 CPUs |
| Docker memory allocation | Approximately 7.6 GiB |

Both configurations ran on the same machine and Docker resource allocation.

Both configurations ran on a single Docker host. This benchmark does not measure multi-host networking, cross-machine coordination, or distributed deployment performance.

## 3. Benchmark Methodology

The benchmark compared one worker against three workers under the same measured workload.

### 3.1 Workload Configuration

| Parameter | Value |
|---|---:|
| Worker configurations | 1 and 3 |
| Measured jobs per run | 300 |
| Benchmark runs per configuration | 3 |
| Warm-up jobs per run | 20 |
| Total measured jobs per configuration | 900 |
| Total measured jobs across both configurations | 1,800 |
| Maximum execution attempts | 1 |
| Job handler | EMAIL |

Each worker configuration completed three benchmark runs. Every run submitted 20 warm-up jobs followed by 300 measured jobs.

Warm-up jobs were excluded from the reported measured-job totals and performance calculations.

### 3.2 Latency Measurement

End-to-end job latency is calculated using the PostgreSQL timestamps:

```text
Latency = completed_at - created_at
```

This measures the elapsed time between job creation and completion.

It includes:

- Queue waiting time.
- Outbox publication and message delivery.
- Worker polling and job claiming.
- Handler execution.
- Completion persistence.

Therefore, the reported latency is not just the time spent inside the job handler.

### 3.3 Throughput Measurement

Throughput is calculated for each benchmark run as:

```text
Throughput =
    Successfully completed measured jobs
    /
    (Latest completion timestamp - Earliest creation timestamp)
```

The measurement window starts at the earliest creation timestamp among the measured jobs and ends at the latest completion timestamp among those jobs.

The reported average throughput is the arithmetic mean of the three run-level throughput measurements for each worker configuration.

### 3.4 Latency Percentiles

The benchmark calculates p50, p95, and p99 latency from the measured job latencies.

The percentile helper sorts the latency values and uses the nearest-index calculation:

```text
index = round((n - 1) × percentile / 100)
```

The value at the resulting index is reported as the percentile.

### 3.5 Recorded Metrics

The benchmark records:

- Average job-processing throughput.
- p50 end-to-end latency.
- p95 end-to-end latency.
- p99 end-to-end latency.
- Successful job count.
- Duplicate successful executions.

## 4. Benchmark Results

### 4.1 Performance Comparison

| Metric | 1 Worker | 3 Workers |
|---|---:|---:|
| Average throughput | 8.26 jobs/sec | 17.92 jobs/sec |
| p50 latency | 10.43 sec | 1.17 sec |
| p95 latency | 19.38 sec | 1.77 sec |
| p99 latency | 20.33 sec | 1.94 sec |
| Successful jobs | 900/900 | 900/900 |
| Duplicate successful executions | 0 | 0 |

### 4.2 Throughput Improvement

The throughput improvement is calculated as:

```text
Throughput improvement = 17.92 / 8.26
                       = 2.17x
```

The three-worker configuration achieved approximately **2.17 times the average throughput** of the single-worker configuration.

### 4.3 Scaling Efficiency

Assuming ideal linear scaling, the expected throughput with three workers would be:

```text
Ideal throughput = 8.26 × 3
                 = 24.78 jobs/sec
```

Observed scaling efficiency:

```text
Scaling efficiency = (17.92 / 24.78) × 100
                   = 72.3%
```

The measured scaling efficiency was approximately **72.4%** using the rounded benchmark values.

This indicates that adding workers improved throughput, although the system did not achieve perfectly linear scaling.

### 4.4 p95 Latency Reduction

```text
p95 reduction = ((19.38 - 1.77) / 19.38) × 100
              = 90.9%
```

The three-worker configuration showed approximately **90.9% lower p95 end-to-end latency** compared with the single-worker configuration.

## 5. Results Analysis

### 5.1 Horizontal Scaling

Increasing the worker count from one to three increased average throughput from 8.26 to 17.92 jobs per second.

This demonstrates that QueuePilot can process jobs concurrently across multiple worker containers.

Each worker's polling loop prevents overlapping poll executions, and messages fetched in a batch are processed sequentially. Running multiple worker containers allows different jobs to be processed concurrently across containers.

The single-worker throughput of 8.26 jobs/sec is an observed result for this workload and environment, not a fixed system capacity limit.

The benchmark did not isolate individual bottlenecks, so no specific cause is attributed to the measured throughput.

### 5.2 Latency Improvement

The p50, p95, and p99 latency measurements were all lower in the three-worker configuration.

The p95 latency reduction was particularly significant, indicating that jobs experienced substantially less end-to-end waiting time under the tested workload.

Jobs are submitted in a burst. Consequently, much of the latency improvement reflects faster queue draining rather than a reduction in the processing time of an individual job.

The latency results should therefore be interpreted as end-to-end workload measurements, not isolated handler execution benchmarks.

### 5.3 Execution Correctness

Both configurations completed all 900 measured jobs successfully.

The benchmark recorded zero duplicate successful executions in either configuration.

This is an observation from the tested workload. It does not establish exactly-once execution or guarantee that duplicate external side effects cannot occur during worker crashes, message redelivery, or other failure scenarios.

QueuePilot uses at-least-once processing semantics. PostgreSQL claim validation protects job state against stale executions, but external operations may still be repeated.

### 5.4 Scaling Overhead

The measured scaling efficiency was approximately 72.4%, rather than 100%.

The benchmark did not isolate the individual sources of scaling overhead.

Shared PostgreSQL and Redis resources, database coordination, worker polling, and container resource contention are potential contributors, but their individual impact was not measured.

These should be treated as possible explanations rather than confirmed bottlenecks.

## 6. Workload Limitations

The benchmark used the EMAIL handler, which currently validates the email job payload.

It does not send actual emails or perform a real external email delivery operation.

Consequently, the benchmark measures QueuePilot's job submission, dispatch, claiming, validation, and completion workflow under a lightweight handler workload.

It should not be interpreted as:

- A real email delivery performance benchmark.
- A CPU-intensive processing benchmark.
- A maximum system capacity measurement.
- A multi-host distributed deployment benchmark.
- A production-scale performance guarantee.

The measurements are specific to the tested machine, Docker allocation, worker configurations, and workload.

## 7. Reproducing the Benchmark

The benchmark script is located at:

`scripts/benchmark.py`

The benchmark deployment uses the following Docker Compose files:

- `docker-compose.yml`
- `docker-compose.benchmark.yml`

### 7.1 Single-Worker Configuration

Start the application with one worker:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --build --scale worker=1
```

### 7.2 Three-Worker Configuration

Start the application with three workers:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --build --scale worker=3
```

### 7.3 Run the Benchmark

Execute the benchmark script with a unique run identifier:

```bash
python scripts/benchmark.py <unique-run-id>
```

Each benchmark run submits:

1. 20 warm-up jobs.
2. 300 measured jobs.

To reproduce the recorded methodology:

1. Start the application with one worker.
2. Execute three benchmark runs using unique run identifiers.
3. Start the application with three workers.
4. Execute another three benchmark runs using different unique run identifiers.
5. Compare the resulting throughput, latency, and execution counts.

The script collects job completion data from PostgreSQL and calculates throughput and latency metrics.

Each run's results are saved as a JSON report in:

```text
benchmark-results/
```

**Important:** The benchmark submits actual jobs to the running QueuePilot instance. Running the script is not a read-only operation. Use a unique run identifier for each execution to keep benchmark results distinguishable.

## 8. Summary

The benchmark demonstrated measurable performance improvements when scaling QueuePilot from one worker to three workers under the tested lightweight job-processing workload.

Key findings:

- **2.17× throughput improvement** with three workers.
- **Approximately 72.4% measured scaling efficiency**.
- **90.9% reduction in p95 end-to-end latency**.
- **900 successful measured jobs** in each configuration.
- **Zero duplicate successful executions** observed in either configuration.

These results provide quantitative evidence that QueuePilot can process jobs concurrently across multiple worker containers and that horizontal scaling improves throughput under the tested workload.

The measurements are workload- and environment-specific. They demonstrate observed scaling behavior rather than guaranteeing exactly-once execution, maximum system capacity, or production performance.