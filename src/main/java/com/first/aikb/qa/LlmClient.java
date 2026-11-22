package com.first.aikb.qa;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * OpenAI/Ollama 兼容聊天客户端。使用 JDK HttpClient 明确控制连接与读取超时，
 * 避免本地模型挂死时请求永久占用 Tomcat 线程。
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String baseUrl;
    private final HttpClient http;
    private final Duration readTimeout;

    public LlmClient(@Value("${app.llm.base-url:http://localhost:8091}") String baseUrl,
                     @Value("${app.llm.connect-timeout-ms:3000}") long connectTimeoutMs,
                     @Value("${app.llm.read-timeout-ms:240000}") long readTimeoutMs) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.readTimeout = Duration.ofMillis(Math.max(1000, readTimeoutMs));
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500, connectTimeoutMs)))
                .build();
    }

    /** 保留原接口，Agent 与已有问答链路可以直接复用。 */
    public String chat(String prompt, int maxTokens) {
        return chatWithUsage(prompt, maxTokens).content();
    }

    public LlmResponse chatWithUsage(String prompt, int maxTokens) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("prompt 不能为空");
        }
        String payload = JSON.writeValueAsString(Map.of(
                "messages", List.of(Map.of("role", "user", "content", prompt)),
                "max_tokens", Math.max(1, Math.min(maxTokens, 2048)),
                "stream", false));
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat"))
                .timeout(readTimeout)
                .header("Content-Type", "application/json;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("LLM HTTP " + response.statusCode() + "："
                        + abbreviate(response.body()));
            }
            Map<String, Object> root = JSON.readValue(response.body(), Map.class);
            String content = extractContent(root);
            if (content == null || content.isBlank()) {
                throw new IllegalStateException("LLM 返回中没有有效 content");
            }
            Map<String, Object> usage = root.get("usage") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            int promptTokens = intValue(usage, "prompt_tokens", -1);
            int completionTokens = intValue(usage, "completion_tokens", -1);
            boolean estimated = promptTokens < 0 || completionTokens < 0;
            if (promptTokens < 0) {
                promptTokens = estimateTokens(prompt);
            }
            if (completionTokens < 0) {
                completionTokens = estimateTokens(content);
            }
            return new LlmResponse(content, promptTokens, completionTokens, estimated);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("LLM 请求被中断", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("LLM 请求失败：" + e.getMessage(), e);
        }
    }

    /** 同时兼容现有本地服务的 message.content 与 OpenAI choices[0].message.content。 */
    private static String extractContent(Map<String, Object> root) {
        if (root.get("content") instanceof String direct) {
            return direct;
        }
        if (root.get("message") instanceof Map<?, ?> message && message.get("content") instanceof String text) {
            return text;
        }
        if (root.get("choices") instanceof List<?> choices && !choices.isEmpty()
                && choices.get(0) instanceof Map<?, ?> choice
                && choice.get("message") instanceof Map<?, ?> message
                && message.get("content") instanceof String text) {
            return text;
        }
        return null;
    }

    private static int intValue(Map<String, Object> map, String key, int fallback) {
        return map.get(key) instanceof Number number ? number.intValue() : fallback;
    }

    /**
     * 本地服务未返回 usage 时才使用粗估：按 Unicode 码点约 2 字符/token。
     * 返回值会带 estimated=true，报告不得把它写成 tokenizer 精确计数。
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, (text.codePointCount(0, text.length()) + 1) / 2);
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 300 ? body : body.substring(0, 300);
    }

    public record LlmResponse(String content, int promptTokens, int completionTokens,
                              boolean estimatedUsage) {
    }
}
