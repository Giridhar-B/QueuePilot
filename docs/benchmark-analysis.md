# QueuePilot – Worker Scaling Benchmark Analysis

## 1. Objective

This benchmark evaluates how QueuePilot's job-processing throughput and execution latency change when scaling the number of worker containers.

The experiment compares:

- A single-worker configuration.
- A three-worker configuration.

The objective is to measure the impact of horizontal worker scaling on job-processing performance while checking for duplicate successful executions.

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

The benchmark used the same application and workload configuration for both worker configurations.

### Hardware and runtime allocation

| Resource | Configuration |
|---|---|
| CPU | Intel Core i7-1360P (13th Gen) |
| Physical RAM | 15.69 GB |
| Docker CPU allocation | 16 CPUs |
| Docker memory allocation | Approximately 7.6 GiB |

Both worker configurations were benchmarked on the same machine and Docker resource allocation.

Both configurations ran on a single Docker host. This benchmark does not measure multi-host networking, cross-machine coordination, or distributed deployment performance.

## 3. Benchmark Methodology

The benchmark compared one worker against three workers.

### Workload configuration

| Parameter | Value |
|---|---:|
| Worker configurations | 1 and 3 |
| Measured jobs per run | 300 |
| Benchmark runs per configuration | 3 |
| Warm-up jobs per run | 20 |
| Total measured jobs per configuration | 900 |
| Maximum execution attempts | 1 |
| Job handler | EMAIL |

Each worker configuration completed three benchmark runs, with 300 measured jobs per run.

Warm-up jobs were executed before collecting measurements.

Latency is measured end-to-end, from the job's `created_at` timestamp to its `completed_at` timestamp in PostgreSQL. It includes queue waiting time and job processing time.

Throughput is calculated as the number of successfully completed measured jobs divided by the elapsed time between the earliest job creation timestamp and the latest job completion timestamp in that run.

The benchmark recorded:

- Average job-processing throughput.
- p50 execution latency.
- p95 execution latency.
- p99 execution latency.
- Successful job count.
- Duplicate successful executions.

## 4. Benchmark Results

### Performance comparison

| Metric | 1 Worker | 3 Workers |
|---|---:|---:|
| Average throughput | 8.26 jobs/sec | 17.92 jobs/sec |
| p50 latency | 10.43 sec | 1.17 sec |
| p95 latency | 19.38 sec | 1.77 sec |
| p99 latency | 20.33 sec | 1.94 sec |
| Successful jobs | 900/900 | 900/900 |
| Duplicate successful executions | 0 | 0 |

### Throughput improvement

The throughput improvement was calculated as:

```text
Throughput improvement = 17.92 / 8.26

                         = 2.17x
```

The three-worker configuration achieved approximately **2.17 times the throughput** of the single-worker configuration.

### Scaling efficiency

Ideal throughput with three workers, assuming linear scaling:

```text
Ideal throughput = 8.26 × 3

                 = 24.78 jobs/sec
```

Observed scaling efficiency:

```text
Scaling efficiency = (17.92 / 24.78) × 100

                   = 72.4%
```

The measured scaling efficiency was approximately **72.4%**.

This indicates that adding workers improved throughput, although the system did not achieve perfectly linear scaling.

### p95 latency reduction

```text
p95 reduction = ((19.38 - 1.77) / 19.38) × 100

              = 90.9%
```

The three-worker configuration showed approximately **90.9% lower p95 latency** compared with the single-worker configuration.

## 5. Results Analysis

### 5.1 Horizontal scaling

Increasing the worker count from one to three increased average throughput from 8.26 to 17.92 jobs per second.

This demonstrates that QueuePilot can process jobs concurrently across multiple worker containers.

Each worker performs polling sequentially: overlapping poll executions are prevented, and messages fetched in a batch are processed one at a time. Running three worker containers allows jobs to be processed concurrently across containers.

The single-worker throughput of 8.26 jobs/sec is an observed result for this workload and environment, not a fixed system capacity limit. The benchmark did not isolate individual bottlenecks, so no specific cause is attributed to the measured throughput.

### 5.2 Latency improvement

The p50, p95, and p99 latency measurements were all lower in the three-worker configuration.

The reduction in p95 latency was particularly significant, indicating that jobs experienced substantially less waiting time under the tested workload.

### 5.3 Execution correctness

Both configurations completed all 900 measured jobs successfully.

The benchmark recorded zero duplicate successful executions in either configuration.

This is an observation from the tested workload, not a guarantee of exactly-once execution across all possible failure scenarios.

### 5.4 Scaling overhead

The measured scaling efficiency was 72.4%, rather than 100%.

The benchmark did not isolate the individual sources of scaling overhead. Shared PostgreSQL and Redis resources, database coordination, worker polling, and container resource contention are potential contributors, but their individual impact was not measured.

## 6. Workload Limitations

The benchmark used the EMAIL handler, which currently validates the email job payload.

It does not send actual emails or perform a real external email delivery operation.

Consequently, the benchmark measures QueuePilot's job submission, dispatch, claiming, validation, and completion workflow under a lightweight handler workload.

It should not be interpreted as:

- A real email delivery performance benchmark.
- A CPU-intensive processing benchmark.
- A maximum system capacity measurement.
- A production-scale performance guarantee.

The measurements are specific to the tested environment and workload.

## 7. Reproducing the Benchmark

The benchmark script is located at `scripts/benchmark.py`.

The benchmark deployment uses the following Docker Compose files:

- `docker-compose.yml`
- `docker-compose.benchmark.yml`

### Single-worker configuration

Start the application with one worker:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --build --scale worker=1
```

### Three-worker configuration

Start the application with three workers:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --build --scale worker=3
```

### Run the benchmark

Execute the benchmark script with a unique run identifier:

```bash
python scripts/benchmark.py <unique-run-id>
```

Each benchmark run submits 20 warm-up jobs followed by 300 measured jobs.

To reproduce the recorded methodology, execute three runs for each worker configuration, using a different run identifier for every execution.

The script collects job completion data from PostgreSQL and calculates throughput and latency metrics. Each run's results are saved as a JSON report in:

```text
benchmark-results/
```

**Note:** Run the benchmark separately for each worker configuration. The benchmark submits actual jobs to the running QueuePilot instance.

## 8. Summary

The benchmark demonstrated measurable performance improvements when scaling QueuePilot from one worker to three workers.

Key findings:

- **2.17× throughput improvement** with three workers.
- **72.4% measured scaling efficiency**.
- **90.9% reduction in p95 latency**.
- **900 successful jobs** in each configuration.
- **Zero duplicate successful executions** observed in either configuration.

These results demonstrate the effectiveness of horizontal worker scaling under the tested lightweight job-processing workload.

The benchmark provides quantitative evidence of QueuePilot's concurrent job-processing capabilities while acknowledging the limitations of the test environment and handler implementation.