
package com.queuepilot.controller;

import org.springframework.test.context.transaction.TestTransaction;

import com.queuepilot.security.ApiKeyRateLimiter;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.ApiKey;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.ApiKeyRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;
import com.queuepilot.service.ApiKeyService;

import org.junit.jupiter.api.Test;

import com.queuepilot.service.OutboxPublishingScheduler;

import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class JobControllerIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:17-alpine")
                    .withDatabaseName("queuepilot_test")
                    .withUsername("queuepilot")
                    .withPassword("queuepilot_test_password");

    @Container
    static final GenericContainer<?> redis =
            new GenericContainer<>("redis:7-alpine")
                    .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {

        registry.add("queuepilot.outbox.poll-interval-ms", () -> 3600000);

        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        registry.add("spring.data.redis.host", redis::getHost);
        registry.add(
                "spring.data.redis.port",
                () -> redis.getMappedPort(6379)
        );

        registry.add("queuepilot.worker.enabled", () -> false);
        registry.add("queuepilot.lease-recovery.enabled", () -> false);
        registry.add("queuepilot.outbox.enabled", () -> false);
    }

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

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OutboxPublishingScheduler outboxPublishingScheduler;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;   

    @Autowired
    private com.queuepilot.security.ApiKeyRateLimiter apiKeyRateLimiter;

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

    private Account createTestApiKey() {
        Account account = accountRepository.save(
                new Account("Integration Test Account")
        );

        createApiKey(account, RAW_API_KEY);

        return account;
    }

    private void createApiKey(Account account, String rawApiKey) {
        ApiKey apiKey = new ApiKey(
                account,
                "Integration Test Key",
                "qp_test",
                apiKeyService.hashApiKey(rawApiKey)
        );

        apiKeyRepository.save(apiKey);
    }

    private UUID submitJob(String rawApiKey) throws Exception {
        MvcResult result = mockMvc.perform(
                        post("/api/v1/jobs")
                                .header("X-API-Key", rawApiKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(JOB_REQUEST)
                )
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode response = objectMapper.readTree(
                result.getResponse().getContentAsString()
        );

        return UUID.fromString(response.get("id").asText());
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

    @Test
    void shouldRetrieveJobBelongingToAuthenticatedAccount()
            throws Exception {

        createTestApiKey();

        UUID jobId = submitJob(RAW_API_KEY);

        mockMvc.perform(get("/api/v1/jobs/{jobId}", jobId)
                        .header("X-API-Key", RAW_API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(jobId.toString()))
                .andExpect(jsonPath("$.jobType").value("EMAIL"))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.priority").value("HIGH"))
                .andExpect(jsonPath("$.attemptCount").value(0))
                .andExpect(jsonPath("$.payload.to")
                        .value("test@example.com"))
                .andExpect(jsonPath("$.claimToken").doesNotExist())
                .andExpect(jsonPath("$.workerId").doesNotExist());
    }

    @Test
    void shouldReturnNotFoundWhenRetrievingAnotherAccountsJob()
            throws Exception {

        createTestApiKey();

        Account anotherAccount = accountRepository.save(
                new Account("Another Account")
        );

        String anotherApiKey = "qp_another_account_key";
        createApiKey(anotherAccount, anotherApiKey);

        UUID anotherAccountsJobId = submitJob(anotherApiKey);

        mockMvc.perform(get(
                        "/api/v1/jobs/{jobId}",
                        anotherAccountsJobId
                )
                        .header("X-API-Key", RAW_API_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void shouldReturnPaginatedJobsForAuthenticatedAccount()
            throws Exception {

        createTestApiKey();

        submitJob(RAW_API_KEY);
        submitJob(RAW_API_KEY);

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("page", "0")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.number").value(0))
                .andExpect(jsonPath("$.size").value(1));
    }

    @Test
    void shouldFilterJobsByStatus() throws Exception {

        createTestApiKey();

        submitJob(RAW_API_KEY);
        submitJob(RAW_API_KEY);

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("status", "QUEUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].status")
                        .value("QUEUED"))
                .andExpect(jsonPath("$.content[1].status")
                        .value("QUEUED"));
    }

    @Test
    void shouldReturnEmptyPageWhenNoJobsMatchStatus()
            throws Exception {

        createTestApiKey();

        submitJob(RAW_API_KEY);

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("status", "SUCCEEDED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void shouldRejectInvalidStatusFilter() throws Exception {

        createTestApiKey();

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("status", "INVALID"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldRejectInvalidPaginationParameters() throws Exception {

        createTestApiKey();

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

        @Test
        void shouldPublishOutboxEventToRedisStreamAndMarkItPublished()
                throws Exception {

        createTestApiKey();

        UUID jobId = submitJob(RAW_API_KEY);

        List<com.queuepilot.entity.OutboxEvent> events =
                outboxEventRepository.findAll();

        assertThat(events).hasSize(1);

        UUID eventId = events.get(0).getId();

        assertThat(events.get(0).getPublishedAt()).isNull();

        // Enable the scheduler for this test only.
        ReflectionTestUtils.setField(
                outboxPublishingScheduler,
                "enabled",
                true
        );

        // Execute the actual outbox publishing flow.
        outboxPublishingScheduler.publishPendingEvents();

        // Verify the event was written to Redis.
        List<MapRecord<String, Object, Object>> records =
                redisTemplate.opsForStream().range(
                        "queuepilot:jobs",
                        Range.unbounded()
                );

        assertThat(records)
                .anySatisfy(record -> {
                        assertThat(record.getValue().get("eventId"))
                                .isEqualTo(eventId.toString());

                        assertThat(record.getValue().get("eventType"))
                                .isEqualTo("JOB_SUBMITTED");
                });

        // Verify PostgreSQL acknowledged the published event.
        Boolean published = jdbcTemplate.queryForObject(
                """
                SELECT published_at IS NOT NULL
                FROM outbox_events
                WHERE id = ?
                """,
                Boolean.class,
                eventId
        );

        assertThat(published).isTrue();
        }


        @Test
        void shouldRejectPayloadWithMoreThan100TopLevelEntries()
                throws Exception {

        createTestApiKey();

        StringBuilder payload = new StringBuilder("{");

        for (int i = 0; i < 101; i++) {
                if (i > 0) {
                payload.append(",");
                }

                payload.append("\"key")
                        .append(i)
                        .append("\":\"value\"");
        }

        payload.append("}");

        String request = """
                {
                        "type": "EMAIL",
                        "payload": %s
                }
                """.formatted(payload);

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isBadRequest());
        }

        @Test
        void shouldRejectPayloadLargerThan64KB() throws Exception {

        createTestApiKey();

        String largeValue = "x".repeat(65_536);

        String request = """
                {
                        "type": "EMAIL",
                        "payload": {
                        "data": "%s"
                        }
                }
                """.formatted(largeValue);

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isBadRequest());
        }

        @Test
        void shouldRejectIdempotencyKeyLongerThan255Characters()
                throws Exception {

        createTestApiKey();

        String longKey = "k".repeat(256);

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", longKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isBadRequest());
        }

        @Test
        void shouldAcceptPayloadWithinConfiguredLimits()
                throws Exception {

        createTestApiKey();

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isAccepted());
        }

        @Test
        void shouldRejectIdempotencyKeyWhenScheduledJobIsResubmittedImmediately()
                throws Exception {

        createTestApiKey();

        String scheduledRequest = JOB_REQUEST.replaceFirst(
                "\\{",
                "{\"availableAt\":\"2030-01-01T00:00:00Z\","
        );

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", "scheduled-job-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(scheduledRequest))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-API-Key", RAW_API_KEY)
                        .header("Idempotency-Key", "scheduled-job-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_REQUEST))
                .andExpect(status().isConflict());
        }

        @Test
        void shouldRejectRequestsWhenApiKeyRateLimitIsExceeded()
                throws Exception {

        String rawApiKey = "qp_rate_limit_test_key";

        Account account = accountRepository.save(
                new Account("Rate Limit Test Account")
        );

        createApiKey(account, rawApiKey);

        String keyHash = apiKeyService.hashApiKey(rawApiKey);
        String redisKey = "queuepilot:rate-limit:" + keyHash;

        ReflectionTestUtils.setField(
                apiKeyRateLimiter,
                "requestsPerWindow",
                2
        );

        try {
                mockMvc.perform(get("/api/v1/jobs")
                                .header("X-API-Key", rawApiKey))
                        .andExpect(status().isOk());

                mockMvc.perform(get("/api/v1/jobs")
                                .header("X-API-Key", rawApiKey))
                        .andExpect(status().isOk());

                mockMvc.perform(get("/api/v1/jobs")
                                .header("X-API-Key", rawApiKey))
                        .andExpect(status().isTooManyRequests())
                        .andExpect(header().exists("Retry-After"));

        } finally {
                redisTemplate.delete(redisKey);

                ReflectionTestUtils.setField(
                        apiKeyRateLimiter,
                        "requestsPerWindow",
                        100
                );
        }
        }        


        @Test
        void shouldCreateOnlyOneJobForConcurrentDuplicateSubmissions()
                throws Exception {

        // Use a unique API key because this test commits its setup transaction.
        String concurrentRawApiKey =
                RAW_API_KEY + "_" + UUID.randomUUID();

        Account account = accountRepository.save(
                new Account("Concurrent Integration Test Account")
        );
        createApiKey(account, concurrentRawApiKey);

        // Commit the account and API key so independent request transactions
        // can see them.
        TestTransaction.flagForCommit();
        TestTransaction.end();

        long initialJobCount = jobRepository.count();
        long initialOutboxCount = outboxEventRepository.count();

        String idempotencyKey = "concurrent-order-123";
        int requestCount = 8;

        ExecutorService executor =
                Executors.newFixedThreadPool(requestCount);

        CountDownLatch startGate = new CountDownLatch(1);

        try {
                List<Future<MvcResult>> futures = new ArrayList<>();

                for (int i = 0; i < requestCount; i++) {
                futures.add(executor.submit(() -> {
                        startGate.await();

                        return mockMvc.perform(
                                post("/api/v1/jobs")
                                        .header("X-API-Key", concurrentRawApiKey)
                                        .header("Idempotency-Key", idempotencyKey)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(JOB_REQUEST)
                        ).andReturn();
                }));
                }

                startGate.countDown();

                List<String> returnedJobIds = new ArrayList<>();

                for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(30, TimeUnit.SECONDS);

                assertThat(result.getResponse().getStatus()).isEqualTo(202);

                JsonNode response = objectMapper.readTree(
                        result.getResponse().getContentAsString()
                );

                returnedJobIds.add(response.get("id").asText());
                }

                assertThat(returnedJobIds)
                        .hasSize(requestCount)
                        .containsOnly(returnedJobIds.get(0));

                assertThat(jobRepository.count())
                        .isEqualTo(initialJobCount + 1);

                assertThat(outboxEventRepository.count())
                        .isEqualTo(initialOutboxCount + 1);

        } finally {
                executor.shutdownNow();
        }
        }





}
