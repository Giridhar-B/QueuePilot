
package com.queuepilot.handler;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobHandlerRegistryTest {

    private static class TestHandler implements JobHandler {

        private final String jobType;

        TestHandler(String jobType) {
            this.jobType = jobType;
        }

        @Override
        public String getJobType() {
            return jobType;
        }

        @Override
        public Map<String, Object> execute(
                com.queuepilot.entity.Job job
        ) {
            return Map.of();
        }
    }

    @Test
    void shouldReturnHandlerForRegisteredJobType() {
        JobHandler emailHandler = new TestHandler("EMAIL");

        JobHandlerRegistry registry =
                new JobHandlerRegistry(List.of(emailHandler));

        assertThat(registry.getHandler("EMAIL"))
                .isSameAs(emailHandler);
    }

    @Test
    void shouldHandleJobTypesCaseInsensitively() {
        JobHandler emailHandler = new TestHandler("EMAIL");

        JobHandlerRegistry registry =
                new JobHandlerRegistry(List.of(emailHandler));

        assertThat(registry.getHandler("email"))
                .isSameAs(emailHandler);
    }

    @Test
    void shouldRejectUnknownJobType() {
        JobHandlerRegistry registry =
                new JobHandlerRegistry(List.of(
                        new TestHandler("EMAIL")
                ));

        assertThatThrownBy(() -> registry.getHandler("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("No handler registered for job type: UNKNOWN");
    }

    @Test
    void shouldRejectDuplicateHandlers() {
        assertThatThrownBy(() ->
                new JobHandlerRegistry(List.of(
                        new TestHandler("EMAIL"),
                        new TestHandler("EMAIL")
                ))
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate job handler registered for type: EMAIL");
    }

    @Test
    void shouldRejectBlankJobType() {
        JobHandlerRegistry registry =
                new JobHandlerRegistry(List.of(
                        new TestHandler("EMAIL")
                ));

        assertThatThrownBy(() -> registry.getHandler(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Job type must not be blank");
    }
}
