
package com.queuepilot.metrics;

import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;

@Component
public class JobMetrics {

    private final MeterRegistry meterRegistry;

    public JobMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordSubmission() {
        meterRegistry.counter(
                "queuepilot.jobs.submitted"
        ).increment();
    }

    public void recordExecution(String outcome, long durationNanos) {
        meterRegistry.counter(
                "queuepilot.jobs.executions",
                "outcome",
                outcome
        ).increment();

        meterRegistry.timer(
                "queuepilot.jobs.execution.duration",
                "outcome",
                outcome
        ).record(durationNanos, TimeUnit.NANOSECONDS);
    }
}
