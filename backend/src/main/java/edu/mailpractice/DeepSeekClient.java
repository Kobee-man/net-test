package edu.mailpractice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Minimal DeepSeek chat-completions client (OpenAI-compatible wire format).
 *
 * <p>The key is read from configuration only ({@code DEEPSEEK_API_KEY} by default), is never logged and
 * never persisted. When no key is configured {@link #configured()} is false and callers fall back to the
 * offline rule engine instead of failing the request.
 */
@Component
public class DeepSeekClient {
    private final ObjectMapper json;
    private final HttpClient http;
    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final Duration timeout;

    public DeepSeekClient(ObjectMapper json,
                          @Value("${mail-system.ai.api-key:}") String apiKey,
                          @Value("${mail-system.ai.base-url:https://api.deepseek.com}") String baseUrl,
                          @Value("${mail-system.ai.model:deepseek-chat}") String model,
                          @Value("${mail-system.ai.timeout-seconds:45}") int timeoutSeconds) {
        this.json = json;
        this.apiKey = apiKey == null ? "" : apiKey.strip();
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.deepseek.com" : baseUrl.strip();
        this.model = model == null || model.isBlank() ? "deepseek-chat" : model.strip();
        this.timeout = Duration.ofSeconds(Math.max(5, Math.min(120, timeoutSeconds)));
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public boolean configured() { return !apiKey.isEmpty(); }

    public String model() { return model; }

    /**
     * One chat completion. {@code tools} may be null; {@code jsonMode} requests a JSON object reply.
     * Returns the assistant message node so callers can inspect {@code tool_calls}.
     */
    public JsonNode chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools, boolean jsonMode)
        throws AiUnavailable {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        payload.put("temperature", 0.1);
        payload.put("max_tokens", 900);
        payload.put("stream", false);
        if (tools != null && !tools.isEmpty()) {
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");
        }
        if (jsonMode) payload.put("response_format", Map.of("type", "json_object"));

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload), StandardCharsets.UTF_8))
                .build();
        } catch (Exception invalid) {
            throw new AiUnavailable("AI 请求构造失败");
        }

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException timeoutError) {
            throw new AiUnavailable("AI 服务响应超时");
        } catch (java.io.IOException io) {
            throw new AiUnavailable("无法连接 AI 服务");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AiUnavailable("AI 请求被取消");
        }

        if (response.statusCode() != 200) {
            // Status only: the upstream body could echo request content or key fragments.
            throw new AiUnavailable("AI 服务返回状态 " + response.statusCode());
        }
        try {
            JsonNode root = json.readTree(response.body());
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) throw new AiUnavailable("AI 服务未返回结果");
            return choices.get(0).path("message");
        } catch (AiUnavailable unavailable) {
            throw unavailable;
        } catch (Exception malformed) {
            throw new AiUnavailable("AI 返回内容无法解析");
        }
    }

    /** Raised for any upstream problem; the service converts it into the offline rule fallback. */
    public static class AiUnavailable extends RuntimeException {
        public AiUnavailable(String message) { super(message); }
    }
}
