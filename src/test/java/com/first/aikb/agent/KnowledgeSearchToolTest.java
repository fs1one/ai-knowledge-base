package com.first.aikb.agent;

import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.SearchHit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KnowledgeSearchToolTest {

    @Test
    void returnsFullChunkContentInsteadOfSnippet() {
        RetrievalService retrieval = mock(RetrievalService.class);
        ChunkMapper mapper = mock(ChunkMapper.class);
        when(retrieval.search("问题", 5)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.8, "短摘要")));
        Chunk chunk = new Chunk();
        chunk.setId(9L);
        chunk.setDocId(2L);
        chunk.setContent("这是超过一百二十字的完整正文，包含回答所需的关键事实。");
        when(mapper.selectBatchIds(any())).thenReturn(List.of(chunk));

        List<Map<String, Object>> result = new KnowledgeSearchTool(retrieval, mapper)
                .execute(Map.of("query", "问题"));

        assertEquals(chunk.getContent(), result.get(0).get("content"));
        assertEquals(9L, result.get(0).get("chunkId"));
    }
}
