package com.first.aikb.agent;

import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.SearchHit;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 复用知识库检索服务，不向 Agent 暴露底层索引实现。
 */
@Component
public class KnowledgeSearchTool implements AgentTool {

    private final RetrievalService retrievalService;
    private final ChunkMapper chunkMapper;

    public KnowledgeSearchTool(RetrievalService retrievalService, ChunkMapper chunkMapper) {
        this.retrievalService = retrievalService;
        this.chunkMapper = chunkMapper;
    }

    @Override
    public String name() {
        return "knowledge_search";
    }

    @Override
    public String description() {
        return "在本地知识库中检索与问题相关的文本片段";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of("type", "string", "description", "检索问题"),
                        "topK", Map.of("type", "integer", "minimum", 1, "maximum", 10, "default", 5)),
                "required", List.of("query"),
                "additionalProperties", false);
    }

    @Override
    public List<Map<String, Object>> execute(Map<String, Object> arguments) {
        String query = requiredText(arguments, "query");
        int topK = optionalPositiveInt(arguments, "topK", 5, 10);
        List<SearchHit> hits = retrievalService.search(query, topK);
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<Long> ids = hits.stream().map(SearchHit::chunkId).toList();
        Map<Long, Chunk> chunks = new HashMap<>();
        for (Chunk chunk : chunkMapper.selectBatchIds(ids)) {
            chunks.put(chunk.getId(), chunk);
        }
        List<Map<String, Object>> result = new ArrayList<>(hits.size());
        for (SearchHit hit : hits) {
            Chunk chunk = chunks.get(hit.chunkId());
            // 必须返回完整正文：120 字 snippet 会让本地小模型看不到答案细节，从而误拒。
            String content = chunk == null ? hit.snippet() : chunk.getContent();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("chunkId", hit.chunkId());
            row.put("docId", hit.docId());
            row.put("score", hit.score());
            row.put("content", content);
            result.add(row);
        }
        return result;
    }

    static String requiredText(Map<String, Object> arguments, String key) {
        Object value = arguments.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " 必须是非空字符串");
        }
        return text.trim();
    }

    static int optionalPositiveInt(Map<String, Object> arguments, String key, int defaultValue, int max) {
        Object value = arguments.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(key + " 必须是整数");
        }
        int result = number.intValue();
        if (result < 1 || result > max || number.doubleValue() != result) {
            throw new IllegalArgumentException(key + " 必须是 1 到 " + max + " 的整数");
        }
        return result;
    }
}
