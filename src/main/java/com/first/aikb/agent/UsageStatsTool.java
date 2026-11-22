package com.first.aikb.agent;

import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.mapper.DocMapper;
import com.first.aikb.mapper.QaLogMapper;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 qa_log 聚合问答次数、延迟和 token；数据库无记录时返回零值而不是 null。
 */
@Component
public class UsageStatsTool implements AgentTool {

    private final QaLogMapper qaLogMapper;
    private final DocMapper docMapper;
    private final ChunkMapper chunkMapper;

    public UsageStatsTool(QaLogMapper qaLogMapper, DocMapper docMapper, ChunkMapper chunkMapper) {
        this.qaLogMapper = qaLogMapper;
        this.docMapper = docMapper;
        this.chunkMapper = chunkMapper;
    }

    @Override
    public String name() {
        return "usage_stats";
    }

    @Override
    public String description() {
        return "统计历史问答次数、平均延迟以及输入输出 token 用量";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "keyword", Map.of("type", "string",
                                "description", "可选，统计该关键词在知识块中的出现次数")),
                "additionalProperties", false);
    }

    @Override
    public Object execute(Map<String, Object> arguments) {
        Map<String, Object> usage = qaLogMapper.selectUsageStats();
        Map<String, Object> docs = docMapper.selectDocStats();
        Map<String, Object> chunks = chunkMapper.selectChunkStats();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queryCount", number(usage, "queryCount").longValue());
        result.put("avgLatencyMs", number(usage, "avgLatencyMs").doubleValue());
        result.put("totalTokenIn", number(usage, "totalTokenIn").longValue());
        result.put("totalTokenOut", number(usage, "totalTokenOut").longValue());
        result.put("avgTokenIn", number(usage, "avgTokenIn").doubleValue());
        result.put("avgTokenOut", number(usage, "avgTokenOut").doubleValue());
        result.put("docCount", number(docs, "docCount").longValue());
        result.put("avgChunksPerDoc", number(docs, "avgChunks").doubleValue());
        result.put("maxChunksPerDoc", number(docs, "maxChunks").longValue());
        result.put("chunkCount", number(chunks, "chunkCount").longValue());
        result.put("fixedChunks", number(chunks, "fixedChunks").longValue());
        result.put("paragraphChunks", number(chunks, "paragraphChunks").longValue());

        Object keyword = arguments.get("keyword");
        if (keyword instanceof String text && !text.isBlank()) {
            Map<String, Object> keywordStats = chunkMapper.selectKeywordStats(text.trim());
            result.put("keyword", text.trim());
            result.put("keywordOccurrences", number(keywordStats, "keywordOccurrences").longValue());
            result.put("keywordChunks", number(keywordStats, "keywordChunks").longValue());
        }
        return result;
    }

    private static Number number(Map<String, Object> row, String key) {
        if (row == null) {
            return 0;
        }
        Object value = row.get(key);
        if (value == null) {
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey().replace("_", "").equalsIgnoreCase(key)) {
                    value = entry.getValue();
                    break;
                }
            }
        }
        return value instanceof Number number ? number : 0;
    }
}
