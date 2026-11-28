package com.first.aikb.agent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用本地 HttpServer 固定 book-system 的真实响应，验证两种历史约定都不会被误判。
 *
 * 为什么不连真的 book-system：单测要能在 CI 里跑，不能依赖 8080 上有服务；
 * 这里只锁死「响应体长什么样」这一层契约，网络与鉴权交给 end-to-end 评测。
 */
class BookSearchToolTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 起一个只回固定 body 的服务，返回 baseUrl；用 0 端口让系统分配，避免测试互相抢端口。 */
    private String startStub(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/books", exchange -> {
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private BookSearchTool tool(String baseUrl) {
        return new BookSearchTool(baseUrl, 2000, java.net.http.HttpClient.newHttpClient(), new ObjectMapper());
    }

    @Test
    void acceptsCurrentSuccessContractWithCodeOne() throws IOException {
        // 现版本 book-system：code=1 成功，字段名 message
        String baseUrl = startStub(200, "{\"code\":1,\"message\":\"success\","
                + "\"data\":[{\"bid\":13,\"title\":\"测试书\"}]}");
        Object result = tool(baseUrl).execute(Map.of("keyword", "测试"));
        assertTrue(result instanceof Map<?, ?>, "返回值应是包含 keyword/books 的 Map");
        Object books = ((Map<?, ?>) result).get("books");
        assertEquals(1, ((List<?>) books).size(), "成功时应把 data 列表直接透出");
    }

    @Test
    void acceptsLegacySuccessContractWithCodeTwoHundred() throws IOException {
        // 早期约定：code=200 成功、字段名 msg；两条契约都要兼容，否则跨项目集成会静默失败
        String baseUrl = startStub(200, "{\"code\":200,\"msg\":\"ok\",\"data\":[]}");
        Object result = tool(baseUrl).execute(Map.of("keyword", "空结果"));
        assertEquals(List.of(), ((Map<?, ?>) result).get("books"), "空列表是合法结果，不能当失败");
    }

    @Test
    void rejectsBusinessErrorWithDataNull() throws IOException {
        String baseUrl = startStub(200, "{\"code\":0,\"message\":\"未登录，请先登录\",\"data\":null}");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> tool(baseUrl).execute(Map.of("keyword", "Java")));
        assertTrue(error.getMessage().contains("未登录，请先登录"),
                "错误信息必须带出对端 message，否则排障时只能看到 null");
    }

    @Test
    void rejectsNonTwoHundredStatus() throws IOException {
        String baseUrl = startStub(500, "{}");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> tool(baseUrl).execute(Map.of("keyword", "Java")));
        assertTrue(error.getMessage().contains("500"), "HTTP 层错误要带出状态码");
    }
}
