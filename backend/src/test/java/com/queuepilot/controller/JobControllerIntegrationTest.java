
package com.queuepilot.controller;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.ApiKey;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.ApiKeyRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;
import com.queuepilot.service.ApiKeyService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class JobControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ApiKeyService apiKeyService;

    private static final String RAW_API_KEY = "qp_test_integration_key";

    private static final String JOB_REQUEST = """
            {
                "type": "EMAIL",
                "payload": {
                    "to": "test@example.com",
                    "subject": "QueuePilot Test"
                },
                "priority": "HIGH"
            }
            """;

    private void createTestApiKey() {
        Account account = accountRepository.save(
                new Account("Integration Test Account")
        );

        ApiKey apiKey = new ApiKey(
                account,
                "Integration Test Key",
                "qp_test",
                apiKeyService.hashApiKey(RAW_API_KEY)
        );

        apiKeyRepository.save(apiKey);
    }

    @Test
    void shouldRejectRequestWithoutApiKey() throws Exception {

        mockMvc.perform(post("/api/v1/jobs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectRequestWithInvalidApiKey() throws Exception {

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", "invalid_api_key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldSubmitJobAndCreateOutboxEvent() throws Exception {

        createTestApiKey();

        long initialJobCount = jobRepository.count();
        long initialOutboxCount = outboxEventRepository.count();

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.type").value("EMAIL"))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.priority").value("HIGH"))
                .andExpect(jsonPath("$.attemptCount").value(0))
                .andExpect(jsonPath("$.maxAttempts").value(3));

        assertThat(jobRepository.count()).isEqualTo(initialJobCount + 1);
        assertThat(outboxEventRepository.count())
                .isEqualTo(initialOutboxCount + 1);
    }

    @Test
    void shouldReturnExistingJobForDuplicateIdempotentRequest()
            throws Exception {

        createTestApiKey();

        long initialJobCount = jobRepository.count();
        long initialOutboxCount = outboxEventRepository.count();

        String idempotencyKey = "order-123";

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isAccepted());

        assertThat(jobRepository.count()).isEqualTo(initialJobCount + 1);
        assertThat(outboxEventRepository.count())
                .isEqualTo(initialOutboxCount + 1);
    }

    @Test
    void shouldRejectIdempotencyKeyWithDifferentRequest()
            throws Exception {

        createTestApiKey();

        String idempotencyKey = "order-456";

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isAccepted());

        String differentRequest = """
                {
                    "type": "EMAIL",
                    "payload": {
                        "to": "different@example.com",
                        "subject": "Different Job"
                    },
                    "priority": "HIGH"
                }
                """;

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentRequest))
                .andExpect(status().isConflict());
    }
}
