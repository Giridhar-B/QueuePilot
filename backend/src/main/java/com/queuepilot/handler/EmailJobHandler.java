
package com.queuepilot.handler;

import com.queuepilot.entity.Job;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
public class EmailJobHandler implements JobHandler {

    @Override
    public String getJobType() {
        return "EMAIL";
    }

    @Override
    public Map<String, Object> execute(Job job) {
        Map<String, Object> payload = job.getPayload();

        Object recipient = payload.get("to");
        Object subject = payload.get("subject");
        Object body = payload.get("body");

        if (!(recipient instanceof String) || ((String) recipient).isBlank()) {
            throw new IllegalArgumentException(
                    "Email payload must contain a valid 'to' field"
            );
        }

        if (!(subject instanceof String) || ((String) subject).isBlank()) {
            throw new IllegalArgumentException(
                    "Email payload must contain a valid 'subject' field"
            );
        }

        if (!(body instanceof String) || ((String) body).isBlank()) {
            throw new IllegalArgumentException(
                    "Email payload must contain a valid 'body' field"
            );
        }

        Map<String, Object> result = new HashMap<>();
        result.put("status", "ACCEPTED");
        result.put("jobType", "EMAIL");
        result.put("recipient", recipient);
        result.put("message", "Email payload validated successfully");

        return result;
    }
}
