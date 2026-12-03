package vn.rikkei.helpdesk.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSeconds) {

    public int effectiveTimeoutSeconds() {
        return timeoutSeconds > 0 ? timeoutSeconds : 20;
    }
}
