package com.first.aikb.search;

import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 直接调用 Elasticsearch REST API，只承担 BM25 关键词检索；向量仍由原有内存索引负责。
 * 不引入 ES Java Client，避免客户端版本与服务器版本耦合。
 */
@Service
public class ElasticsearchService {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final boolean enabled;
    private final String baseUrl;
    private final String index;
    private final HttpClient http;
    private final Duration requestTimeout;
    private final ChunkMapper chunkMapper;
    /** 有效块 id 缓存，60 秒过期。真实系统应该由文档变更事件主动失效。 */
    private static final long LIVE_IDS_TTL_MS = 60_000;
    private volatile Set<Long> liveIdsCache = Set.of();
    private volatile long liveIdsCachedAt = 0L;
    private final KnowledgeBaseLock knowledgeBaseLock;

    public ElasticsearchService(
            @Value("${app.elasticsearch.enabled:false}") boolean enabled,
            @Value("${app.elasticsearch.base-url:http://localhost:9200}") String baseUrl,
            @Value("${app.elasticsearch.index:aikb-chunks}") String index,
            @Value("${app.elasticsearch.timeout-ms:10000}") long timeoutMs,
            ChunkMapper chunkMapper, KnowledgeBaseLock knowledgeBaseLock) {
        this.enabled = enabled;
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.index = index;
        this.requestTimeout = Duration.ofMillis(Math.max(1000, timeoutMs));
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        this.chunkMapper = chunkMapper;
        this.knowledgeBaseLock = knowledgeBaseLock;
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * 重建指定切分策略的关键词索引。先删旧策略再 bulk 写入，防止重切分后残留孤儿块。
     */
    public void rebuild(String strategy, List<Chunk> chunks) {
        if (!enabled) {
            return;
        }
        ensureIndex();
        request("POST", "/" + index + "/_delete_by_query?conflicts=proceed&refresh=true",
                JSON.writeValueAsString(Map.of("query", Map.of("term", Map.of("strategy", strategy)))),
                "application/json");
        bulkWrite(chunks);
        log.info("ES 索引重建完成：strategy={}，{} 块", strategy, chunks.size());
    }

    /**
     * 增量写入：只 upsert 指定文档的块，不动索引里的其它内容。
     * <p>
     * 新增/更新单个文档时用它，避免全量 rebuild 的 delete_by_query + 重写全部块——
     * 真实规模下后者会让"改一个文档"变成"等半小时"。
     */
    public void upsert(List<Chunk> chunks) {
        if (!enabled || chunks.isEmpty()) {
            return;
        }
        ensureIndex();
        bulkWrite(chunks);
    }

    /** rebuild 与 upsert 共用的批量写入；Bulk API 单条失败也返回 200，必须查 errors。 */
    private void bulkWrite(List<Chunk> chunks) {
        StringBuilder bulk = new StringBuilder();
        for (Chunk chunk : chunks) {
            bulk.append(JSON.writeValueAsString(Map.of("index", Map.of("_id", chunk.getId())))).append('\n');
            bulk.append(JSON.writeValueAsString(Map.of(
                    "chunkId", chunk.getId(),
                    "docId", chunk.getDocId(),
                    "seq", chunk.getSeq(),
                    "strategy", chunk.getStrategy(),
                    "content", chunk.getContent()))).append('\n');
        }
        String response = request("POST", "/" + index + "/_bulk?refresh=true", bulk.toString(), "application/x-ndjson");
        Map<String, Object> parsed = JSON.readValue(response, Map.class);
        if (Boolean.TRUE.equals(parsed.get("errors"))) {
            throw new IllegalStateException("ES bulk 写入存在失败项，请检查索引映射与文档 id");
        }
    }

    public List<SearchHit> search(String question, int topK) {
        return knowledgeBaseLock.read(() -> searchLocked(question, topK));
    }

    /**
     * 有效块 id 集合，带 60 秒缓存。
     * <p>
     * 原来每次查询都跑一遍 {@code SELECT c.id FROM chunk c JOIN doc d ...}（2314 条）
     * 再把这 2314 个 id 塞进 ES 的 ids filter。单请求 658 ms 时看不出来，
     * 50 并发直接把库和 ES 一起打爆（实测 QPS 2.5、P50 19 秒）。
     * <p>
     * 代价：新增/删除文档后最多 60 秒才能被检索到。知识库场景可接受，
     * 更好的做法是由文档变更事件主动失效。
     */
    private Set<Long> liveIds() {
        long now = System.currentTimeMillis();
        Set<Long> cached = liveIdsCache;
        if (!cached.isEmpty() && now - liveIdsCachedAt < LIVE_IDS_TTL_MS) {
            return cached;
        }
        synchronized (this) {
            if (!liveIdsCache.isEmpty() && System.currentTimeMillis() - liveIdsCachedAt < LIVE_IDS_TTL_MS) {
                return liveIdsCache;
            }
            liveIdsCache = Set.copyOf(chunkMapper.selectSearchableChunkIds());
            liveIdsCachedAt = System.currentTimeMillis();
            return liveIdsCache;
        }
    }

    private List<SearchHit> searchLocked(String question, int topK) {
        if (!enabled) {
            return List.of();
        }
        // 有效 chunk id 缓存 60 秒。
        // 原来每次查询都跑一遍全表 join（2314 条）再塞进 ES 的 ids filter——
        // 单请求 658ms 时看不出来，50 并发直接把库和 ES 一起打爆（QPS 2.5）。
        // 代价是新增/删除文档后最多 60 秒才能被检索到，对知识库场景可接受。
        Set<Long> liveIds = liveIds();
        if (liveIds.isEmpty()) {
            return List.of();
        }
        String body = JSON.writeValueAsString(Map.of(
                "size", Math.max(1, Math.min(topK, 50)),
                "query", Map.of("bool", Map.of(
                        "must", List.of(Map.of("match", Map.of("content", question))),
                        "filter", List.of(Map.of("ids", Map.of("values",
                                liveIds.stream().map(String::valueOf).toList())))))));
        Map<String, Object> response = JSON.readValue(
                request("POST", "/" + index + "/_search", body, "application/json"), Map.class);
        Map<String, Object> hitsNode = (Map<String, Object>) response.get("hits");
        if (hitsNode == null) {
            return List.of();
        }
        List<Map<String, Object>> hits = (List<Map<String, Object>>) hitsNode.get("hits");
        List<SearchHit> result = new ArrayList<>();
        if (hits == null) {
            return result;
        }
        for (Map<String, Object> hit : hits) {
            Map<String, Object> source = (Map<String, Object>) hit.get("_source");
            if (source == null) {
                continue;
            }
            Long chunkId = asLong(source.get("chunkId"));
            if (!liveIds.contains(chunkId)) {
                continue;
            }
            result.add(SearchHit.of(chunkId, asLong(source.get("docId")),
                    String.valueOf(source.get("strategy")), asInt(source.get("seq")),
                    asDouble(hit.get("_score")), String.valueOf(source.get("content")), question));
        }
        return result;
    }

    public void deleteDocument(long docId) {
        if (!enabled) {
            return;
        }
        String body = JSON.writeValueAsString(Map.of("query", Map.of("term", Map.of("docId", docId))));
        request("POST", "/" + index + "/_delete_by_query?conflicts=proceed&refresh=true", body,
                "application/json");
    }

    private void ensureIndex() {
        HttpRequest request = baseRequest("/" + index).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 200) {
                return;
            }
            if (response.statusCode() != 404) {
                throw new IllegalStateException("检查 ES 索引失败：HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("检查 ES 索引被中断", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法连接 Elasticsearch：" + e.getMessage(), e);
        }
        String mapping = "{\"mappings\":{\"properties\":{"
                + "\"chunkId\":{\"type\":\"long\"},\"docId\":{\"type\":\"long\"},"
                + "\"seq\":{\"type\":\"integer\"},\"strategy\":{\"type\":\"keyword\"},"
                + "\"content\":{\"type\":\"text\"}}}}";
        request("PUT", "/" + index, mapping, "application/json");
    }

    private String request(String method, String path, String body, String contentType) {
        HttpRequest.Builder builder = baseRequest(path)
                .header("Content-Type", contentType + ";charset=UTF-8")
                .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("Elasticsearch HTTP " + response.statusCode() + "："
                        + abbreviate(response.body()));
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Elasticsearch 请求被中断", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Elasticsearch 请求失败：" + e.getMessage(), e);
        }
    }

    private HttpRequest.Builder baseRequest(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(requestTimeout);
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 300 ? body : body.substring(0, 300);
    }

    private static Long asLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer asInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static double asDouble(Object value) {
        return value == null ? 0 : ((Number) value).doubleValue();
    }
}
