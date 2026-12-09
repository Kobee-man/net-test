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
 * OpenAI-compatible chat-completions client used with the caller's own provider key.
 *
 * <p>Base URL and model come from the provider catalog plus the user's saved settings; the key is supplied
 * per request and is never logged. Errors expose only the HTTP status so an upstream body cannot echo the
 * key or the mail content back into the UI.
 */
@Component
public class AiChatClient {
    private final ObjectMapper json;
    private final HttpClient http;
    private final Duration timeout;

    public AiChatClient(ObjectMapper json, @Value("${mail-system.ai.timeout-seconds:45}") int timeoutSeconds) {
        this.json = json;
        this.timeout = Duration.ofSeconds(Math.max(5, Math.min(120, timeoutSeconds)));
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public JsonNode chat(AiCredentials credentials, List<Map<String, Object>> messages,
                         List<Map<String, Object>> tools, boolean jsonMode) throws AiUnavailable {
        return chat(credentials, messages, tools, jsonMode, 900);
    }

    /** Cheap validation call used when saving a key: one short reply, no mail content involved. */
    public void verify(AiCredentials credentials) throws AiUnavailable {
        chat(credentials, List.of(Map.of("role", "user", "content", "仅回复 ok")), null, false, 4);
    }

    private JsonNode chat(AiCredentials credentials, List<Map<String, Object>> messages,
                          List<Map<String, Object>> tools, boolean jsonMode, int maxTokens) throws AiUnavailable {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("model", credentials.model());
        payload.put("messages", messages);
        payload.put("temperature", 0.1);
        payload.put("max_tokens", maxTokens);
        payload.put("stream", false);
        if (tools != null && !tools.isEmpty()) {
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");
        }
        if (jsonMode) payload.put("response_format", Map.of("type", "json_object"));

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(credentials.baseUrl().replaceAll("/+$", "") + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + credentials.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload), StandardCharsets.UTF_8))
                .build();
        } catch (Exception invalid) {
            throw new AiUnavailable("AI 请求构造失败");
        }

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException timeoutError) {
            throw new AiUnavailable("AI 平台响应超时");
        } catch (java.io.IOException io) {
            throw new AiUnavailable("无法连接 AI 平台，请检查网络");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AiUnavailable("AI 请求被取消");
        }

        if (response.statusCode() != 200) {
            throw new AiUnavailable(message(response.statusCode()));
        }
        try {
            JsonNode root = json.readTree(response.body());
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) throw new AiUnavailable("AI 平台未返回结果");
            return choices.get(0).path("message");
        } catch (AiUnavailable unavailable) {
            throw unavailable;
        } catch (Exception malformed) {
            throw new AiUnavailable("AI 返回内容无法解析");
        }
    }

    private String message(int status) {
        return switch (status) {
            case 400 -> "请求被平台拒绝（400），请检查模型名";
            case 401, 403 -> "密钥无效、已过期或无权使用该模型（" + status + "）";
            case 404 -> "模型名或接口地址不正确（404）";
            case 429 -> "平台限流或账户额度不足（429）";
            default -> status >= 500 ? "AI 平台暂时不可用（" + status + "）" : "AI 平台返回状态 " + status;
        };
    }

    /** Raised for any upstream problem; callers degrade to the offline rules or show the message on save. */
    public static class AiUnavailable extends RuntimeException {
        public AiUnavailable(String message) { super(message); }
    }
}
