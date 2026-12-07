import json
import os
import re
import statistics
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
COMPOSE = [
    "docker", "compose",
    "-f", "docker-compose.yml",
    "-f", "docker-compose.benchmark.yml",
]

API_URL = os.getenv("QUEUEPILOT_API_URL", "http://localhost:8080")
JOB_COUNT = int(os.getenv("BENCHMARK_JOBS", "300"))
WARMUP_COUNT = int(os.getenv("BENCHMARK_WARMUP", "20"))
POLL_INTERVAL = 2
WAIT_TIMEOUT = 600


def load_env_file():
    env_file = ROOT / ".env"
    values = {}

    if env_file.exists():
        for line in env_file.read_text().splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip().strip("\"'")

    return values


ENV_FILE = load_env_file()
API_KEY = os.getenv(
    "QUEUEPILOT_API_KEY",
    ENV_FILE.get("QUEUEPILOT_API_KEY")
)

DB_USER = ENV_FILE.get("POSTGRES_USER", "queuepilot")
DB_NAME = ENV_FILE.get("POSTGRES_DB", "queuepilot")


def submit_job(idempotency_key):
    payload = {
        "type": "EMAIL",
        "payload": {
            "to": "benchmark@example.com",
            "subject": "QueuePilot benchmark",
            "body": "Synthetic benchmark job. No email is sent."
        },
        "priority": "NORMAL",
        "maxAttempts": 1,
        "timeoutSeconds": 120
    }

    request = urllib.request.Request(
        f"{API_URL}/api/v1/jobs",
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "X-API-Key": API_KEY,
            "Idempotency-Key": idempotency_key
        },
        method="POST"
    )

    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            if response.status != 202:
                raise RuntimeError(
                    f"Unexpected submission status: {response.status}"
                )
            return json.loads(response.read().decode("utf-8"))

    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        raise RuntimeError(
            f"Job submission failed: HTTP {error.code}: {body}"
        ) from error


def query_database(prefix):
    sql = f"""
    SELECT COALESCE(json_agg(row_to_json(x)), '[]'::json)::text
    FROM (
        SELECT
            j.status,
            j.attempt_count,
            CASE
                WHEN j.completed_at IS NOT NULL
                THEN EXTRACT(EPOCH FROM
                    (j.completed_at - j.created_at)
                ) * 1000
                ELSE NULL
            END AS latency_ms,
            (
                SELECT COUNT(*)
                FROM job_attempts a
                WHERE a.job_id = j.id
            ) AS attempt_rows,
            (
                SELECT COUNT(*)
                FROM job_attempts a
                WHERE a.job_id = j.id
                  AND a.status = 'SUCCEEDED'
            ) AS successful_attempts,
            (
                SELECT COALESCE(
                    json_agg(DISTINCT a.worker_id),
                    '[]'::json
                )
                FROM job_attempts a
                WHERE a.job_id = j.id
            ) AS worker_ids,
            EXTRACT(EPOCH FROM j.created_at) AS created_epoch,
            EXTRACT(EPOCH FROM j.completed_at) AS completed_epoch
        FROM jobs j
        WHERE j.idempotency_key LIKE '{prefix}%'
    ) x;
    """

    command = COMPOSE + [
        "exec", "-T", "postgres",
        "psql",
        "-U", DB_USER,
        "-d", DB_NAME,
        "-At",
        "-c", sql
    ]

    result = subprocess.run(
        command,
        cwd=ROOT,
        capture_output=True,
        text=True
    )

    if result.returncode != 0:
        raise RuntimeError(result.stderr.strip())

    output = result.stdout.strip()
    return json.loads(output) if output else []


def wait_for_completion(prefix, expected_count):
    deadline = time.time() + WAIT_TIMEOUT

    while time.time() < deadline:
        rows = query_database(prefix)

        terminal_count = sum(
            row["status"] in ("SUCCEEDED", "DEAD", "CANCELLED")
            for row in rows
        )

        print(
            f"\rCompleted: {terminal_count}/{expected_count}",
            end="",
            flush=True
        )

        if len(rows) == expected_count and terminal_count == expected_count:
            print()
            return rows

        time.sleep(POLL_INTERVAL)

    print()
    raise TimeoutError(
        f"Timed out waiting for {expected_count} jobs. "
        f"Found {len(rows)} jobs."
    )


def percentile(values, percentile_value):
    ordered = sorted(values)
    if not ordered:
        return 0

    index = round((len(ordered) - 1) * percentile_value / 100)
    return ordered[index]


def run_batch(prefix, count):
    print(f"Submitting {count} jobs...")

    for index in range(count):
        submit_job(f"{prefix}{index:05d}")

        # Keep submission rate controlled and consistent.
        time.sleep(0.02)

    print("Waiting for PostgreSQL job completion...")
    return wait_for_completion(prefix, count)


def report(run_id, rows):
    successful = [r for r in rows if r["status"] == "SUCCEEDED"]
    failed = [r for r in rows if r["status"] != "SUCCEEDED"]

    latencies = [
        float(r["latency_ms"])
        for r in successful
        if r["latency_ms"] is not None
    ]

    duplicate_jobs = sum(
        int(r["attempt_count"]) > 1 for r in rows
    )

    all_workers = sorted({
        worker
        for row in rows
        for worker in (row["worker_ids"] or [])
    })

    if successful:
        start = min(float(r["created_epoch"]) for r in successful)
        finish = max(float(r["completed_epoch"]) for r in successful)
        elapsed = finish - start
        throughput = len(successful) / elapsed if elapsed > 0 else 0
    else:
        elapsed = 0
        throughput = 0

    print("\n========== BENCHMARK RESULTS ==========")
    print(f"Run ID:                 {run_id}")
    print(f"Total jobs:             {len(rows)}")
    print(f"Successful jobs:        {len(successful)}")
    print(f"Failed/other jobs:      {len(failed)}")
    print(f"Elapsed seconds:        {elapsed:.3f}")
    print(f"Throughput:             {throughput:.2f} jobs/sec")
    print(f"Latency p50:            {percentile(latencies, 50):.2f} ms")
    print(f"Latency p95:            {percentile(latencies, 95):.2f} ms")
    print(f"Latency p99:            {percentile(latencies, 99):.2f} ms")
    print(f"Duplicate-attempt jobs: {duplicate_jobs}")
    print(f"Worker IDs observed:    {', '.join(all_workers)}")

    if failed:
        print("\nNon-successful statuses:")
        for row in failed:
            print(f"  {row['status']}: {row['attempt_rows']} attempt rows")

    print("=======================================")

    output_dir = ROOT / "benchmark-results"
    output_dir.mkdir(exist_ok=True)

    output_file = output_dir / f"{run_id}.json"
    output_file.write_text(json.dumps({
        "run_id": run_id,
        "total_jobs": len(rows),
        "successful_jobs": len(successful),
        "failed_jobs": len(failed),
        "elapsed_seconds": elapsed,
        "throughput_jobs_per_second": throughput,
        "latency_ms": {
            "p50": percentile(latencies, 50),
            "p95": percentile(latencies, 95),
            "p99": percentile(latencies, 99)
        },
        "duplicate_attempt_jobs": duplicate_jobs,
        "worker_ids": all_workers,
        "jobs": rows
    }, indent=2))

    print(f"Saved results: {output_file.relative_to(ROOT)}")


def main():
    if len(sys.argv) != 2:
        print("Usage: python scripts/benchmark.py <unique-run-id>")
        sys.exit(1)

    run_id = sys.argv[1]

    if not re.fullmatch(r"[A-Za-z0-9-]{1,40}", run_id):
        raise ValueError("Run ID may contain only letters, numbers and hyphens.")

    if not API_KEY:
        raise RuntimeError(
            "QUEUEPILOT_API_KEY was not found in environment or .env"
        )

    if JOB_COUNT < 1 or WARMUP_COUNT < 0:
        raise ValueError("Invalid benchmark job counts.")

    print(f"Starting benchmark: {run_id}")
    print(f"Measured jobs: {JOB_COUNT}")
    print(f"Warm-up jobs: {WARMUP_COUNT}")

    if WARMUP_COUNT:
        print("\n--- Warm-up ---")
        run_batch(f"qpbench-{run_id}-warmup-", WARMUP_COUNT)

    print("\n--- Measured workload ---")
    rows = run_batch(
        f"qpbench-{run_id}-measure-",
        JOB_COUNT
    )

    report(run_id, rows)


if __name__ == "__main__":
    main()