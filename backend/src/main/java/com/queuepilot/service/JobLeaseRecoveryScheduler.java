
package com.queuepilot.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class JobLeaseRecoveryScheduler {

    private final JobLeaseRecoveryService jobLeaseRecoveryService;

    @Value("${queuepilot.lease-recovery.enabled:true}")
    private boolean enabled;

    @Value("${queuepilot.lease-recovery.batch-size:50}")
    private int batchSize;

    public JobLeaseRecoveryScheduler(
            JobLeaseRecoveryService jobLeaseRecoveryService
    ) {
        this.jobLeaseRecoveryService = jobLeaseRecoveryService;
    }

    @Scheduled(
            fixedDelayString =
                    "${queuepilot.lease-recovery.poll-interval-ms:5000}"
    )
    public void recoverExpiredLeases() {

        if (!enabled) {
            return;
        }

        try {
            int recoveredCount =
                    jobLeaseRecoveryService.recoverExpiredLeases(batchSize);

            if (recoveredCount > 0) {
                System.out.println(
                        "Recovered " + recoveredCount
                                + " expired job lease(s)"
                );
            }

        } catch (Exception exception) {
            System.err.println(
                    "Failed to recover expired job leases: "
                            + exception.getMessage()
            );
        }
    }
}
