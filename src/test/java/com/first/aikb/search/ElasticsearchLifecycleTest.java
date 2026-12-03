package com.first.aikb.search;

import com.first.aikb.mapper.ChunkMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 本地 HTTP 协议夹具，验证真实请求构造/响应解析；不冒充真实 ES 引擎集成测试。 */
class ElasticsearchLifecycleTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ChunkMapper chunks = mock(ChunkMapper.class);
    private final AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private HttpServer server;
    private ElasticsearchService service;
    private boolean ignoreFilter;
    private boolean unavailable;

    @BeforeEach
    void startHttpFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/test-chunks/_search", exchange -> {
            calls.incrementAndGet();
            Map<String, Object> body = JSON.readValue(exchange.getRequestBody().readAllBytes(), Map.class);
            requestBody.set(body);
            Map<String, Object> query = (Map<String, Object>) body.get("query");
            Map<String, Object> bool = (Map<String, Object>) query.get("bool");
            List<String> allowed = null;
            if (bool != null) {
                List<Map<String, Object>> filters = (List<Map<String, Object>>) bool.get("filter");
                allowed = (List<String>) ((Map<String, Object>) filters.get(0).get("ids")).get("values");
            }
            List<Map<String, Object>> selected = new ArrayList<>();
            // 11 是 ES 清理失败残留的旧块，分数高于仍有效的 12、13。
            for (long id : List.of(11L, 12L, 13L)) {
                if (ignoreFilter || allowed == null || allowed.contains(String.valueOf(id))) {
                    selected.add(Map.of("_score", 100.0 - id, "_source", Map.of(
                            "chunkId", id, "docId", id, "seq", 0,
                            "strategy", "paragraph", "content", "ALPHA-" + id)));
                }
            }
            int limit = ((Number) body.get("size")).intValue();
            byte[] response = JSON.writeValueAsString(Map.of("hits", Map.of("hits",
                    selected.stream().limit(limit).toList()))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(unavailable ? 503 : 200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        service = new ElasticsearchService(true, "http://127.0.0.1:" + server.getAddress().getPort(),
                "test-chunks", 1000, chunks, new KnowledgeBaseLock());
    }

    @AfterEach
    void stopHttpFixture() {
        server.stop(0);
    }

    @Test
    void excludesObsoleteIdsBeforeTopKSoTheyCannotDisplaceLiveResults() {
        when(chunks.selectSearchableChunkIds()).thenReturn(List.of(12L, 13L));
        List<SearchHit> hits = service.search("ALPHA", 1);
        assertEquals(1, hits.size());
        assertEquals(12L, hits.get(0).chunkId());
        Map<String, Object> query = (Map<String, Object>) requestBody.get().get("query");
        Map<String, Object> bool = (Map<String, Object>) query.get("bool");
        assertNotNull(bool.get("must"));
        assertNotNull(bool.get("filter"), "主库有效范围必须进入 ES 查询，不能只在 Top-K 后过滤");
    }

    @Test
    void alsoRejectsStaleHitsIfRemoteResponseIgnoresFilter() {
        when(chunks.selectSearchableChunkIds()).thenReturn(List.of(12L, 13L));
        ignoreFilter = true;
        assertEquals(List.of(12L, 13L), service.search("ALPHA", 3).stream().map(SearchHit::chunkId).toList());
    }

    @Test
    void noLiveChunksMeansNoRemoteSearchEvenIfEsStillContainsOldData() {
        when(chunks.selectSearchableChunkIds()).thenReturn(List.of());
        assertTrue(service.search("ALPHA", 3).isEmpty());
        assertEquals(0, calls.get());
    }

    @Test
    void hybridSearchFallsBackToVectorResultsOnEsFailure() {
        when(chunks.selectSearchableChunkIds()).thenReturn(List.of(12L));
        unavailable = true;
        ChunkIndex dense = mock(ChunkIndex.class);
        SearchHit live = SearchHit.of(12L, 12L, "paragraph", 0, 0.8, "ALPHA-12");
        when(dense.search("ALPHA", 10)).thenReturn(List.of(live));
        var hybrid = new HybridRetrievalService(dense, service, new KnowledgeBaseLock());
        assertEquals(List.of(live), hybrid.search("ALPHA", 1));
    }
}
