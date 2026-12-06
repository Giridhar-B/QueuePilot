
package com.queuepilot.handler;

import com.queuepilot.entity.Job;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
public class PdfJobHandler implements JobHandler {

    @Override
    public String getJobType() {
        return "PDF";
    }

    @Override
    public Map<String, Object> execute(Job job) {
        Map<String, Object> payload = job.getPayload();

        Object content = payload.get("content");
        Object filename = payload.get("filename");

        if (!(content instanceof String) || ((String) content).isBlank()) {
            throw new IllegalArgumentException(
                    "PDF payload must contain valid 'content'"
            );
        }

        if (!(filename instanceof String) || ((String) filename).isBlank()) {
            throw new IllegalArgumentException(
                    "PDF payload must contain a valid 'filename'"
            );
        }

        Map<String, Object> result = new HashMap<>();
        result.put("status", "ACCEPTED");
        result.put("jobType", "PDF");
        result.put("filename", filename);
        result.put("message", "PDF payload validated successfully");

        return result;
    }
}
