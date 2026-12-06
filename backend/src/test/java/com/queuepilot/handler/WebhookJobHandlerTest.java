
package com.queuepilot.handler;

import com.queuepilot.entity.Job;
import com.queuepilot.exception.NonRetryableJobException;
import com.queuepilot.exception.RetryableJobException;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookJobHandlerTest {

    private WebhookJobHandler handler;
    private HttpServer server;

    private int responseStatus;
    private String responseBody;

    private final AtomicReference<String> receivedMethod =
            new AtomicReference<>();

    private final AtomicReference<String> receivedBody =
            new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {

        handler = new WebhookJobHandler(true);

        responseStatus = 200;
        responseBody = "{\"message\":\"Webhook received\"}";

        receivedMethod.set(null);
        receivedBody.set(null);

        server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0),
                0
        );

        server.createContext("/webhook", exchange -> {

            receivedMethod.set(exchange.getRequestMethod());

            String requestBody = new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8
            );

            receivedBody.set(requestBody);

            byte[] response = responseBody.getBytes(
                    StandardCharsets.UTF_8
            );

            exchange.getResponseHeaders().set(
                    "Content-Type",
                    "application/json"
            );

            exchange.sendResponseHeaders(
                    responseStatus,
                    response.length
            );

            try (var outputStream = exchange.getResponseBody()) {
                outputStream.write(response);
            }
        });

        server.start();
    }

    @AfterEach
    void tearDown() {

        if (server != null) {
            server.stop(0);
        }
    }

    private String getWebhookUrl() {
        return "http://127.0.0.1:"
                + server.getAddress().getPort()
                + "/webhook";
    }

    @Test
    void shouldDeliverValidWebhookSuccessfully() {

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST",
                "body", Map.of(
                        "event", "job.completed"
                )
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result)
                .containsEntry("status", "DELIVERED")
                .containsEntry("jobType", "WEBHOOK")
                .containsEntry("url", getWebhookUrl())
                .containsEntry("method", "POST")
                .containsEntry("httpStatus", 200)
                .containsEntry(
                        "responseBody",
                        "{\"message\":\"Webhook received\"}"
                );

        assertThat(result.get("durationMs"))
                .isInstanceOf(Long.class);

        assertThat(receivedMethod.get())
                .isEqualTo("POST");

        assertThat(receivedBody.get())
                .contains("\"event\":\"job.completed\"");
    }

    @Test
    void shouldSupportHttpMethodsCaseInsensitively() {

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "post"
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result)
                .containsEntry("method", "POST")
                .containsEntry("status", "DELIVERED");

        assertThat(receivedMethod.get())
                .isEqualTo("POST");
    }

    @Test
    void shouldDeliverWebhookWithoutRequestBody() {

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST"
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result)
                .containsEntry("status", "DELIVERED")
                .containsEntry("httpStatus", 200);

        assertThat(receivedBody.get())
                .isEmpty();
    }

    @Test
    void shouldRejectMissingUrl() {

        Job job = createJob(Map.of(
                "method", "POST"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(NonRetryableJobException.class)
                .hasMessageContaining("url");
    }

    @Test
    void shouldRejectMissingMethod() {

        Job job = createJob(Map.of(
                "url", getWebhookUrl()
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(NonRetryableJobException.class)
                .hasMessageContaining("method");
    }

    @Test
    void shouldRejectUnsupportedHttpMethod() {

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "TRACE"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(NonRetryableJobException.class)
                .hasMessageContaining("Unsupported webhook HTTP method");
    }

    @Test
    void shouldRejectInvalidWebhookUrl() {

        Job job = createJob(Map.of(
                "url", "not-a-valid-url",
                "method", "POST"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(NonRetryableJobException.class);
    }

    @Test
    void shouldNotRetryWhenWebhookReturnsBadRequest() {

        responseStatus = 400;

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(NonRetryableJobException.class)
                .hasMessageContaining("400");
    }

    @Test
    void shouldRetryWhenWebhookReturnsServerError() {

        responseStatus = 500;

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("500");
    }

    @Test
    void shouldRetryWhenWebhookReturnsTooManyRequests() {

        responseStatus = 429;

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST"
        ));

        assertThatThrownBy(() -> handler.execute(job))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("429");
    }
    
    @Test
    void shouldRejectLocalhostUrlUsingProductionConstructor() {

        WebhookJobHandler productionHandler =
                new WebhookJobHandler();

        Job job = createJob(Map.of(
                "url", "http://127.0.0.1:8080/webhook",
                "method", "POST"
        ));

        assertThatThrownBy(() -> productionHandler.execute(job))
                .isInstanceOf(NonRetryableJobException.class);
    }

    @Test
    void shouldLimitLargeResponseBodyTo2000Characters() {

        responseBody = "A".repeat(10_000);

        Job job = createJob(Map.of(
                "url", getWebhookUrl(),
                "method", "POST"
        ));

        Map<String, Object> result = handler.execute(job);

        assertThat(result.get("responseBody"))
                .isEqualTo("A".repeat(2_000));
    }


    private Job createJob(Map<String, Object> payload) {

        Job job = org.mockito.Mockito.mock(Job.class);

        org.mockito.Mockito.when(job.getPayload())
                .thenReturn(payload);

        return job;
    }
}
