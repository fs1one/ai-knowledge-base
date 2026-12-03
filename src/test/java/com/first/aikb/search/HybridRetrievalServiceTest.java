package com.first.aikb.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HybridRetrievalServiceTest {

    @Test
    void reciprocalRankFusionPromotesChunkSeenByBothRetrievers() {
        SearchHit denseFirst = hit(1);
        SearchHit shared = hit(2);
        SearchHit lexicalFirst = hit(3);
        List<SearchHit> fused = HybridRetrievalService.fuse(
                List.of(denseFirst, shared), List.of(lexicalFirst, shared), 3, 60);

        // 共同命中的2号同时获得两路排名分数，应高于只在单路出现的块。
        assertEquals(2L, fused.get(0).chunkId());
        assertEquals(3, fused.size());
        assertTrue(fused.get(0).score() > fused.get(1).score());
    }

    @Test
    void fusionDeduplicatesAndLimitsResults() {
        List<SearchHit> fused = HybridRetrievalService.fuse(
                List.of(hit(1), hit(2)), List.of(hit(2), hit(1)), 1, 60);
        assertEquals(1, fused.size());
    }

    @Test
    void snippetKeepsPdfPageAndMovesToTheMatchedText() {
        String chunk = "[PDF 第 86 页] " + "course table header ".repeat(10) + "4124G1012 Data Structures";
        SearchHit hit = SearchHit.of(1L, 2L, "paragraph", 0, 0.9, chunk, "4124G1012");
        assertTrue(hit.snippet().startsWith("[PDF 第 86 页]"));
        assertTrue(hit.snippet().contains("4124G1012"));
    }

    private static SearchHit hit(long id) {
        return SearchHit.of(id, 7L, "paragraph", 0, 0.5, "内容" + id);
    }
}
