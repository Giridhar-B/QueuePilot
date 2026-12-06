
package com.queuepilot.handler;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class JobHandlerRegistry {

    private final Map<String, JobHandler> handlers;

    public JobHandlerRegistry(List<JobHandler> jobHandlers) {
        Map<String, JobHandler> registeredHandlers = new HashMap<>();

        for (JobHandler handler : jobHandlers) {
            String jobType = handler.getJobType().toUpperCase();

            JobHandler existingHandler =
                    registeredHandlers.putIfAbsent(jobType, handler);

            if (existingHandler != null) {
                throw new IllegalStateException(
                        "Duplicate job handler registered for type: " + jobType
                );
            }
        }

        this.handlers = Map.copyOf(registeredHandlers);
    }

    public JobHandler getHandler(String jobType) {
        if (jobType == null || jobType.isBlank()) {
            throw new IllegalArgumentException(
                    "Job type must not be blank"
            );
        }

        JobHandler handler = handlers.get(jobType.toUpperCase());

        if (handler == null) {
            throw new IllegalArgumentException(
                    "No handler registered for job type: " + jobType
            );
        }

        return handler;
    }
}
