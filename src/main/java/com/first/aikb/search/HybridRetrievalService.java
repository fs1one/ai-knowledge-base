package com.first.aikb.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用 RRF 融合语义向量和 Elasticsearch BM25，避免把两种不同量纲的原始分数直接相加。
 */
@Primary
@Service
@ConditionalOnProperty(name = "app.elasticsearch.enabled", havingValue = "true")
public class HybridRetrievalService implements RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(HybridRetrievalService.class);

    private final ChunkIndex vectorSearch;
    private final ElasticsearchService elasticsearch;
    private final KnowledgeBaseLock knowledgeBaseLock;

    @Value("${app.elasticsearch.rrf-k:60}")
    private int rrfK;

    public HybridRetrievalService(ChunkIndex vectorSearch, ElasticsearchService elasticsearch,
                                  KnowledgeBaseLock knowledgeBaseLock) {
        this.vectorSearch = vectorSearch;
        this.elasticsearch = elasticsearch;
        this.knowledgeBaseLock = knowledgeBaseLock;
    }

    @Override
    public List<SearchHit> search(String question, int topK) {
        return knowledgeBaseLock.read(() -> searchLocked(question, topK));
    }

    private List<SearchHit> searchLocked(String question, int topK) {
        int candidateSize = Math.max(10, topK * 3);
        List<SearchHit> dense = vectorSearch.search(question, candidateSize);
        try {
            List<SearchHit> lexical = elasticsearch.search(question, candidateSize);
            return fuse(dense, lexical, topK, rrfK);
        } catch (RuntimeException e) {
            // ES 故障时保留向量结果，确保检索服务可降级而不是整站不可用。
            log.warn("ES 检索失败，降级为纯向量检索：{}", e.getMessage());
            return dense.stream().limit(Math.max(1, Math.min(topK, 20))).toList();
        }
    }

    /**
     * Reciprocal Rank Fusion：第 r 名贡献 1/(k+r)，只依赖排名，因此可融合异构检索器。
     */
    static List<SearchHit> fuse(List<SearchHit> dense, List<SearchHit> lexical, int topK, int rrfK) {
        Map<Long, SearchHit> representative = new LinkedHashMap<>();
        Map<Long, Double> scores = new LinkedHashMap<>();
        accumulate(dense, representative, scores, rrfK);
        accumulate(lexical, representative, scores, rrfK);

        List<Map.Entry<Long, Double>> ranked = new ArrayList<>(scores.entrySet());
        ranked.sort(Map.Entry.<Long, Double>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry::getKey));
        int limit = Math.max(1, Math.min(topK, 20));
        List<SearchHit> result = new ArrayList<>(limit);
        for (Map.Entry<Long, Double> entry : ranked.subList(0, Math.min(limit, ranked.size()))) {
            SearchHit hit = representative.get(entry.getKey());
            result.add(SearchHit.of(hit.chunkId(), hit.docId(), hit.strategy(), hit.seq(),
                    entry.getValue(), hit.snippet()));
        }
        return result;
    }

    private static void accumulate(List<SearchHit> hits, Map<Long, SearchHit> representative,
                                   Map<Long, Double> scores, int rrfK) {
        int rank = 0;
        for (SearchHit hit : hits) {
            if (hit == null || hit.chunkId() == null) {
                continue;
            }
            rank++;
            representative.putIfAbsent(hit.chunkId(), hit);
            scores.merge(hit.chunkId(), 1.0 / (Math.max(1, rrfK) + rank), Double::sum);
        }
    }
}
