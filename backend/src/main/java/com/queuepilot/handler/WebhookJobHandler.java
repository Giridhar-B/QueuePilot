
package com.queuepilot.handler;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.entity.Job;
import com.queuepilot.exception.NonRetryableJobException;
import com.queuepilot.exception.RetryableJobException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

@Component
public class WebhookJobHandler implements JobHandler {

    private static final Duration REQUEST_TIMEOUT =
            Duration.ofSeconds(15);

    private static final int MAX_RESPONSE_BODY_LENGTH = 2000;

    private static final int MAX_RESPONSE_BYTES =
            MAX_RESPONSE_BODY_LENGTH * 4;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final boolean allowPrivateAddresses;

    @Autowired
    public WebhookJobHandler() {
        this(false);
    }

    /*
     * Package-private constructor for local HTTP integration tests.
     * Production Spring configuration uses the constructor above.
     */
    WebhookJobHandler(boolean allowPrivateAddresses) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        this.objectMapper = new ObjectMapper();
        this.allowPrivateAddresses = allowPrivateAddresses;
    }

    @Override
    public String getJobType() {
        return "WEBHOOK";
    }

    @Override
    public Map<String, Object> execute(Job job) {

        Map<String, Object> payload = job.getPayload();

        if (payload == null) {
            throw new NonRetryableJobException(
                    "Webhook payload must not be null"
            );
        }

        Object urlValue = payload.get("url");
        Object methodValue = payload.get("method");
        Object body = payload.get("body");

        if (!(urlValue instanceof String url) || url.isBlank()) {
            throw new NonRetryableJobException(
                    "Webhook payload must contain a valid 'url' field"
            );
        }

        if (!(methodValue instanceof String method)
                || method.isBlank()) {
            throw new NonRetryableJobException(
                    "Webhook payload must contain a valid 'method' field"
            );
        }

        String normalizedMethod = method.toUpperCase(Locale.ROOT);

        if (!normalizedMethod.matches("GET|POST|PUT|PATCH|DELETE")) {
            throw new NonRetryableJobException(
                    "Unsupported webhook HTTP method: " + method
            );
        }

        URI uri;

        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException exception) {
            throw new NonRetryableJobException(
                    "Invalid webhook URL",
                    exception
            );
        }

        validateUrl(uri);

        if (body != null
                && (normalizedMethod.equals("GET")
                || normalizedMethod.equals("DELETE"))) {

            throw new NonRetryableJobException(
                    "Webhook body is not supported for GET or DELETE"
            );
        }

        HttpRequest.BodyPublisher bodyPublisher =
                HttpRequest.BodyPublishers.noBody();

        if (body != null) {
            try {
                String jsonBody = objectMapper.writeValueAsString(body);

                bodyPublisher = HttpRequest.BodyPublishers.ofString(
                        jsonBody
                );

            } catch (JsonProcessingException exception) {
                throw new NonRetryableJobException(
                        "Webhook body could not be serialized as JSON",
                        exception
                );
            }
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .method(normalizedMethod, bodyPublisher)
                .build();

        long startedAt = System.nanoTime();

        try {
            HttpResponse<String> response = httpClient.send(
                    request,
                    responseInfo -> new BoundedStringBodySubscriber()
            );

            long durationMs = Duration.ofNanos(
                    System.nanoTime() - startedAt
            ).toMillis();

            int statusCode = response.statusCode();

            if (statusCode >= 200 && statusCode < 300) {
                return buildResult(
                        url,
                        normalizedMethod,
                        statusCode,
                        response.body(),
                        durationMs
                );
            }

            String errorMessage = "Webhook endpoint returned HTTP "
                    + statusCode;

            if (statusCode == 408
                    || statusCode == 429
                    || statusCode >= 500) {

                throw new RetryableJobException(errorMessage);
            }

            throw new NonRetryableJobException(errorMessage);

        } catch (HttpTimeoutException exception) {
            throw new RetryableJobException(
                    "Webhook request timed out",
                    exception
            );

        } catch (IOException exception) {
            throw new RetryableJobException(
                    "Webhook delivery failed due to an I/O error",
                    exception
            );

        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();

            throw new RetryableJobException(
                    "Webhook request was interrupted",
                    exception
            );
        }
    }

    /*
     * Reads at most MAX_RESPONSE_BYTES into memory.
     * Additional response bytes are consumed and discarded.
     */
    private static class BoundedStringBodySubscriber
            implements BodySubscriber<String> {

        private final ByteArrayOutputStream outputStream =
                new ByteArrayOutputStream(MAX_RESPONSE_BYTES);

        private final CompletableFuture<String> body =
                new CompletableFuture<>();

        private Flow.Subscription subscription;

        private int bytesRead;

        @Override
        public CompletionStage<String> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {

            for (ByteBuffer buffer : buffers) {

                int remainingCapacity =
                        MAX_RESPONSE_BYTES - bytesRead;

                int bytesToRead = Math.min(
                        buffer.remaining(),
                        remainingCapacity
                );

                if (bytesToRead > 0) {

                    byte[] bytes = new byte[bytesToRead];

                    buffer.get(bytes);

                    outputStream.write(bytes, 0, bytes.length);

                    bytesRead += bytesToRead;
                }

                // Consume the remaining buffer without storing excess data.
                buffer.position(buffer.limit());
            }

            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            body.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {

            String responseBody = outputStream.toString(
                    StandardCharsets.UTF_8
            );

            if (responseBody.length() > MAX_RESPONSE_BODY_LENGTH) {
                responseBody = responseBody.substring(
                        0,
                        MAX_RESPONSE_BODY_LENGTH
                );
            }

            body.complete(responseBody);
        }
    }

    private void validateUrl(URI uri) {

        String scheme = uri.getScheme();

        if (!uri.isAbsolute()
                || uri.getHost() == null
                || scheme == null
                || !(scheme.equalsIgnoreCase("http")
                || scheme.equalsIgnoreCase("https"))
                || uri.getUserInfo() != null
                || uri.getFragment() != null) {

            throw new NonRetryableJobException(
                    "Webhook URL must be an absolute HTTP or HTTPS URL"
            );
        }

        if (allowPrivateAddresses) {
            return;
        }

        String host = uri.getHost();

        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }

        InetAddress[] addresses;

        try {
            addresses = InetAddress.getAllByName(host);

        } catch (UnknownHostException exception) {
            throw new RetryableJobException(
                    "Could not resolve webhook hostname",
                    exception
            );
        }

        if (addresses.length == 0) {
            throw new RetryableJobException(
                    "Webhook hostname resolved to no IP addresses"
            );
        }

        for (InetAddress address : addresses) {

            if (!isPublicAddress(address)) {
                throw new NonRetryableJobException(
                        "Webhook URL resolves to a private or reserved IP address"
                );
            }
        }
    }

    private boolean isPublicAddress(InetAddress address) {

        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {

            return false;
        }

        byte[] bytes = address.getAddress();

        if (bytes.length == 4) {
            return isPublicIpv4(bytes);
        }

        if (bytes.length == 16) {
            return isPublicIpv6(bytes);
        }

        return false;
    }

    private boolean isPublicIpv4(byte[] ip) {

        return !matchesIpv4(ip, 0, 8)
                && !matchesIpv4(ip, 100, 10, 64, 10)
                && !matchesIpv4(ip, 192, 0, 0, 24)
                && !matchesIpv4(ip, 192, 0, 2, 24)
                && !matchesIpv4(ip, 192, 88, 99, 24)
                && !matchesIpv4(ip, 198, 18, 15)
                && !matchesIpv4(ip, 198, 51, 100, 24)
                && !matchesIpv4(ip, 203, 0, 113, 24)
                && !matchesIpv4(ip, 224, 4)
                && !matchesIpv4(ip, 240, 4);
    }

    /*
     * Checks IPv4 CIDR ranges.
     *
     * Examples:
     * matchesIpv4(ip, 10, 8) checks 10.0.0.0/8.
     * matchesIpv4(ip, 172, 16, 12) checks 172.16.0.0/12.
     */
    private boolean matchesIpv4(
            byte[] ip,
            int firstOctet,
            int prefixLength
    ) {
        return matchesIpv4(ip, firstOctet, 0, 0, prefixLength);
    }

    private boolean matchesIpv4(
            byte[] ip,
            int firstOctet,
            int secondOctet,
            int prefixLength
    ) {
        return matchesIpv4(
                ip,
                firstOctet,
                secondOctet,
                0,
                prefixLength
        );
    }

    private boolean matchesIpv4(
            byte[] ip,
            int firstOctet,
            int secondOctet,
            int thirdOctet,
            int prefixLength
    ) {
        if (ip.length != 4) {
            return false;
        }

        int address = ((ip[0] & 0xFF) << 24)
                | ((ip[1] & 0xFF) << 16)
                | ((ip[2] & 0xFF) << 8)
                | (ip[3] & 0xFF);

        int network = (firstOctet << 24)
                | (secondOctet << 16)
                | (thirdOctet << 8);

        int mask = (int) (0xFFFFFFFFL << (32 - prefixLength));

        return (address & mask) == (network & mask);
    }

    private boolean isPublicIpv6(byte[] ip) {

        // IPv6 unique-local addresses: fc00::/7
        if (matchesIpv6(ip, 0xFC, 7)) {
            return false;
        }

        // IPv6 documentation range: 2001:db8::/32
        if (matchesIpv6(ip, 0x20, 0x01, 0x0D, 0xB8, 32)) {
            return false;
        }

        // IPv6 discard-only range: 100::/64
        if (matchesIpv6(ip, 0x01, 64)) {
            return false;
        }

        return true;
    }

    private boolean matchesIpv6(
            byte[] ip,
            int firstByte,
            int prefixLength
    ) {
        return matchesIpv6(ip, firstByte, 0, 0, 0, prefixLength);
    }

    private boolean matchesIpv6(
            byte[] ip,
            int firstByte,
            int secondByte,
            int thirdByte,
            int fourthByte,
            int prefixLength
    ) {
        if (ip.length != 16) {
            return false;
        }

        byte[] network = new byte[16];

        network[0] = (byte) firstByte;
        network[1] = (byte) secondByte;
        network[2] = (byte) thirdByte;
        network[3] = (byte) fourthByte;

        int fullBytes = prefixLength / 8;
        int remainingBits = prefixLength % 8;

        for (int i = 0; i < fullBytes; i++) {
            if (ip[i] != network[i]) {
                return false;
            }
        }

        if (remainingBits == 0) {
            return true;
        }

        int mask = 0xFF << (8 - remainingBits);

        return (ip[fullBytes] & mask)
                == (network[fullBytes] & mask);
    }

    private Map<String, Object> buildResult(
            String url,
            String method,
            int statusCode,
            String responseBody,
            long durationMs
    ) {
        Map<String, Object> result = new HashMap<>();

        result.put("status", "DELIVERED");
        result.put("jobType", "WEBHOOK");
        result.put("url", url);
        result.put("method", method);
        result.put("httpStatus", statusCode);
        result.put("durationMs", durationMs);

        if (responseBody != null && !responseBody.isBlank()) {
            String truncatedBody = responseBody.length()
                    > MAX_RESPONSE_BODY_LENGTH
                    ? responseBody.substring(
                            0,
                            MAX_RESPONSE_BODY_LENGTH
                    )
                    : responseBody;

            result.put("responseBody", truncatedBody);
        }

        return result;
    }
}
