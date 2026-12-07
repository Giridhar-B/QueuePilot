
package com.queuepilot.handler;

import com.queuepilot.entity.Job;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class ConcurrencyTestJobHandler implements JobHandler {

    private final CountDownLatch firstThreeWorkers = new CountDownLatch(3);
    private final AtomicInteger activeExecutions = new AtomicInteger(0);
    private final AtomicInteger maxConcurrentExecutions = new AtomicInteger(0);

    @Override
    public String getJobType() {
        return "CONCURRENCY_TEST";
    }

    @Override
    public Map<String, Object> execute(Job job) throws Exception {
        int active = activeExecutions.incrementAndGet();

        maxConcurrentExecutions.accumulateAndGet(active, Math::max);

        try {
            firstThreeWorkers.countDown();

            if (!firstThreeWorkers.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Three workers did not execute concurrently"
                );
            }

            return Map.of(
                    "message", "Concurrency test completed",
                    "jobId", job.getId().toString()
            );
        } finally {
            activeExecutions.decrementAndGet();
        }
    }

    public boolean awaitFirstThreeExecutions(
        long timeout,
        TimeUnit unit
    ) throws InterruptedException {
        return firstThreeWorkers.await(timeout, unit);
    }

    public int getMaxConcurrentExecutions() {
        return maxConcurrentExecutions.get();
    }
}
