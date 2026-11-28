package com.first.aikb.agent;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 通过可配置 HTTP 地址查询图书服务；连接、请求超时及非 2xx 响应都会进入统一失败结果。
 */
@Component
public class BookSearchTool implements AgentTool {

    private final String baseUrl;
    private final long timeoutMs;
    private final String token;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public BookSearchTool(@Value("${app.agent.book-base-url:http://localhost:8080}") String baseUrl,
                          @Value("${app.agent.book-timeout-ms:3000}") long timeoutMs,
                          @Value("${app.agent.book-token:}") String token,
                          ObjectMapper objectMapper) {
        this(baseUrl, timeoutMs, token, HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1, timeoutMs))).build(), objectMapper);
    }

    BookSearchTool(String baseUrl, long timeoutMs, HttpClient httpClient, ObjectMapper objectMapper) {
        this(baseUrl, timeoutMs, "", httpClient, objectMapper);
    }

    BookSearchTool(String baseUrl, long timeoutMs, String token,
                   HttpClient httpClient, ObjectMapper objectMapper) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.timeoutMs = Math.max(1, timeoutMs);
        this.token = token == null ? "" : token.trim();
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "book_search";
    }

    @Override
    public String description() {
        return "调用 book-system 的 /books 接口按关键词查询图书";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of("keyword", Map.of("type", "string", "description", "图书关键词")),
                "required", List.of("keyword"),
                "additionalProperties", false);
    }

    @Override
    public Object execute(Map<String, Object> arguments) throws IOException {
        String keyword = KnowledgeSearchTool.requiredText(arguments, "keyword");
        String encoded = URLEncoder.encode(keyword, StandardCharsets.UTF_8);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/books?keyword=" + encoded))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Accept", "application/json")
                .GET();
        if (!token.isBlank()) {
            // book-system 的 /books 有 JWT 拦截；无 token 时的 401 会明确进入工具失败结果。
            builder.header("Authorization", "Bearer " + token);
        }
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("book-system 返回 HTTP " + response.statusCode());
            }
            String body = response.body();
            Object books = body == null || body.isBlank() ? List.of() : objectMapper.readValue(body, Object.class);
            // book-system 使用统一 Result 包装，只把 data 中的真实书单交给后续总结。
            if (books instanceof Map<?, ?> wrapper && wrapper.containsKey("data")) {
                // 对端有两套历史响应约定：早期 code=200 表示成功，现版本 code=1 成功、code=0 失败且字段名为 message。
                // 因此这里不绑定任何具体数字，只认「data 是列表即成功」——失败分支的 data 恒为 null，语义稳定。
                Object data = wrapper.get("data");
                if (!(data instanceof List<?>)) {
                    Object message = wrapper.get("message") != null ? wrapper.get("message") : wrapper.get("msg");
                    throw new IllegalStateException("book-system 业务错误：" + message);
                }
                books = data;
            }
            return Map.of("keyword", keyword, "books", books);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("book-system 请求被中断", e);
        }
    }
}
