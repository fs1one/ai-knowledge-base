package com.first.aikb.controller;

import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.ElasticsearchService;
import com.first.aikb.search.HybridRetrievalService;
import com.first.aikb.search.IndexService;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.SearchHit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * /api/search/compare 的装配契约：
 * ES 未启用时只返回 vector；启用后三路齐全。对比脚本据此判断环境是否齐备。
 */
class SearchCompareTest {

    private static final List<SearchHit> HITS =
            List.of(new SearchHit(1L, 10L, "vector", 1, 0.9, "snippet"));

    private SearchController controller(boolean esEnabled, boolean hybridPresent) {
        ChunkIndex index = mock(ChunkIndex.class);
        when(index.search(anyString(), anyInt())).thenReturn(HITS);

        ElasticsearchService es = mock(ElasticsearchService.class);
        when(es.enabled()).thenReturn(esEnabled);
        when(es.search(anyString(), anyInt())).thenReturn(HITS);

        HybridRetrievalService hybrid = mock(HybridRetrievalService.class);
        when(hybrid.search(anyString(), anyInt())).thenReturn(HITS);

        ObjectProvider<ElasticsearchService> esProvider = mock(ObjectProvider.class);
        when(esProvider.getIfAvailable()).thenReturn(es);
        ObjectProvider<HybridRetrievalService> hybridProvider = mock(ObjectProvider.class);
        when(hybridProvider.getIfAvailable()).thenReturn(hybridPresent ? hybrid : null);

        var expander = mock(com.first.aikb.search.SentenceWindowExpander.class);
        when(expander.expand(any())).thenAnswer(inv -> inv.getArgument(0));

        var visibility = mock(com.first.aikb.search.DocVisibilityService.class);
        when(visibility.visibleDocIds(anyLong())).thenReturn(null);   // null = 全部可见

        return new SearchController(mock(RetrievalService.class), index, mock(IndexService.class),
                esProvider, hybridProvider, expander, visibility, mock(com.first.aikb.common.CurrentUser.class));
    }

    @Test
    void withoutElasticsearchOnlyVectorIsReturned() {
        var result = controller(false, false).compare("RAG 是什么", 5);
        assertEquals(Set.of("vector"), result.getData().keySet());
    }

    @Test
    void withElasticsearchAllThreeModesAreReturned() {
        var result = controller(true, true).compare("RAG 是什么", 5);
        assertEquals(Set.of("vector", "bm25", "rrf"), result.getData().keySet());
    }

    @Test
    void hybridWithoutBm25StillExposesRrf() {
        // ES 关掉但 hybrid bean 存在时，rrf 仍可给出（内部会自行降级到纯向量）。
        var result = controller(false, true).compare("RAG 是什么", 5);
        assertEquals(Set.of("vector", "rrf"), result.getData().keySet());
    }
}
