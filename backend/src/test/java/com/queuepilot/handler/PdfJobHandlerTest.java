
package com.queuepilot.handler;

import com.queuepilot.entity.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfJobHandlerTest {

    private PdfJobHandler handler;

    @BeforeEach
    void setUp() {
        handler = new PdfJobHandler();
    }

    @Test
    void shouldAcceptValidPdfPayload() {
        Job job = createJob(Map.of(
                "content", "QueuePilot job report",
                "filename", "job-report.pdf"
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result)
                .containsEntry("status", "ACCEPTED")
                .containsEntry("jobType", "PDF")
                .containsEntry("filename", "job-report.pdf");
    }

    @Test
    void shouldRejectMissingContent() {
        Job job = createJob(Map.of("filename", "job-report.pdf"));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectMissingFilename() {
        Job job = createJob(Map.of("content", "QueuePilot job report"));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectBlankContent() {
        Job job = createJob(Map.of(
                "content", "   ",
                "filename", "job-report.pdf"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectBlankFilename() {
        Job job = createJob(Map.of(
                "content", "QueuePilot job report",
                "filename", "   "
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
