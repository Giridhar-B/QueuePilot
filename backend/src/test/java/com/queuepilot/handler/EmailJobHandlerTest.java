
package com.queuepilot.handler;

import com.queuepilot.entity.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmailJobHandlerTest {

    private EmailJobHandler handler;

    @BeforeEach
    void setUp() {
        handler = new EmailJobHandler();
    }

    @Test
    void shouldReturnAcceptedResultForValidEmailPayload() {
        Job job = createJob(Map.of(
                "to", "user@example.com",
                "subject", "Welcome",
                "body", "Welcome to QueuePilot"
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result)
                .containsEntry("status", "ACCEPTED")
                .containsEntry("jobType", "EMAIL")
                .containsEntry("recipient", "user@example.com");
    }

    @Test
    void shouldRejectMissingRecipient() {
        Job job = createJob(Map.of(
                "subject", "Welcome",
                "body", "Welcome to QueuePilot"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectMissingSubject() {
        Job job = createJob(Map.of(
                "to", "user@example.com",
                "body", "Welcome to QueuePilot"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectMissingBody() {
        Job job = createJob(Map.of(
                "to", "user@example.com",
                "subject", "Welcome"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Job createJob(Map<String, Object> payload) {
        Job job = org.mockito.Mockito.mock(Job.class);
        org.mockito.Mockito.when(job.getPayload()).thenReturn(payload);
        return job;
    }
}
