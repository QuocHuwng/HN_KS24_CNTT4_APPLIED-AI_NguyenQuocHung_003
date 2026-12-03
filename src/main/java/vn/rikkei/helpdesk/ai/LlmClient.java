package vn.rikkei.helpdesk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Gọi API Chat Completions kiểu OpenAI bằng java.net.http.HttpClient. */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final long MAX_RETRY_AFTER_SECONDS = 3L;
    private static final long DEFAULT_RETRY_AFTER_SECONDS = 1L;

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.effectiveTimeoutSeconds()))
                .build();
    }

    public String complete(String systemPrompt, String userPrompt) {
        String endpoint = buildCompletionsUri();
        String payload = buildRequestPayload(systemPrompt, userPrompt);
        String authHeader = "Bearer " + (properties.apiKey() == null ? "" : properties.apiKey());
        Duration timeout = Duration.ofSeconds(properties.effectiveTimeoutSeconds());

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(timeout)
                    .header("Authorization", authHeader)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("Cấu hình URL dịch vụ LLM không hợp lệ");
            throw new AiUnavailableException("Dịch vụ AI tạm thời không phản hồi");
        }

        HttpResponse<String> response = sendWithRateLimitRetry(request);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("Dịch vụ LLM trả về mã HTTP {}", response.statusCode());
            throw new AiUnavailableException("Dịch vụ AI tạm thời không phản hồi");
        }

        try {
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (!contentNode.isTextual()) {
                throw new AiBadOutputException("Phản hồi LLM thiếu nội dung choices[0].message.content");
            }
            return contentNode.asText();
        } catch (AiBadOutputException e) {
            throw e;
        } catch (Exception e) {
            throw new AiBadOutputException("Không đọc được cấu trúc phản hồi từ LLM");
        }
    }

    private HttpResponse<String> sendWithRateLimitRetry(HttpRequest request) {
        HttpResponse<String> response = sendOnce(request);
        if (response.statusCode() == 429) {
            long delaySeconds = parseRetryAfterSeconds(response.headers().firstValue("Retry-After"));
            if (delaySeconds > 0) {
                sleepSeconds(delaySeconds);
            }
            response = sendOnce(request);
        }
        return response;
    }

    private HttpResponse<String> sendOnce(HttpRequest request) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Yêu cầu gọi LLM bị gián đoạn");
            throw new AiUnavailableException("Dịch vụ AI tạm thời không phản hồi");
        } catch (IOException e) {
            log.warn("Không kết nối được hoặc quá thời gian chờ dịch vụ LLM: {}", e.getClass().getSimpleName());
            throw new AiUnavailableException("Dịch vụ AI tạm thời không phản hồi");
        }
    }

    private long parseRetryAfterSeconds(Optional<String> headerValue) {
        if (headerValue.isEmpty()) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
        try {
            long seconds = Long.parseLong(headerValue.get().trim());
            if (seconds < 0) {
                return DEFAULT_RETRY_AFTER_SECONDS;
            }
            return Math.min(seconds, MAX_RETRY_AFTER_SECONDS);
        } catch (NumberFormatException e) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
    }

    private void sleepSeconds(long seconds) {
        try {
            Thread.sleep(seconds * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiUnavailableException("Dịch vụ AI tạm thời không phản hồi");
        }
    }

    private String buildCompletionsUri() {
        String base = properties.baseUrl() == null ? "" : properties.baseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    private String buildRequestPayload(String systemPrompt, String userPrompt) {
        Map<String, Object> body = Map.of(
                "model", properties.model() == null ? "" : properties.model(),
                "temperature", 0.1,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)));
        try {
            return objectMapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new AiUnavailableException("Không tạo được yêu cầu gửi dịch vụ AI");
        }
    }
}
