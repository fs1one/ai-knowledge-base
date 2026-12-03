package com.first.aikb.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 句子窗口扩展：命中句子后，把前后各 N 句拼回来再交给生成层。
 * <p>
 * 这是 SentenceWindow 的另一半。只有"按句子索引"而不做窗口扩展，返回的是一句孤立的话，
 * 上下文不够，效果反而比段落切分差——实测 recall@3 从 88.9% 掉到 77.8%。
 * <p>
 * 设计上放在检索之后、生成之前，属于 LlamaIndex 里的 NodePostprocessor 位置。
 * 同一位置后面可以接 rerank，两者串行执行。
 */
@Component
public class SentenceWindowExpander {
    private final ChunkMapper chunks;
    private final int windowSize;

    public SentenceWindowExpander(ChunkMapper chunks,
            @Value("${app.retrieval.sentence-window:2}") int windowSize) {
        if (windowSize < 0 || windowSize > 20) {
            throw new IllegalArgumentException("sentence-window 必须在 0..20");
        }
        this.chunks = chunks;
        this.windowSize = windowSize;
    }

    /**
     * 对句子策略的命中做窗口扩展；其它策略原样返回。
     * <p>
     * 同一文档的多个命中会共享一次查询结果，避免 topK=5 打 5 次库。
     */
    public List<SearchHit> expand(List<SearchHit> hits) {
        if (windowSize == 0 || hits.isEmpty()) {
            return hits;
        }
        // docId -> 该文档的块序列，按需加载
        Map<Long, List<Chunk>> byDoc = new LinkedHashMap<>();
        List<SearchHit> expanded = new ArrayList<>(hits.size());
        for (SearchHit hit : hits) {
            if (!"sentence".equals(hit.strategy()) || hit.seq() == null || hit.docId() == null) {
                expanded.add(hit);
                continue;
            }
            List<Chunk> siblings = byDoc.computeIfAbsent(hit.docId(), this::loadDoc);
            expanded.add(withWindow(hit, siblings));
        }
        return expanded;
    }

    private List<Chunk> loadDoc(Long docId) {
        return chunks.selectList(new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getDocId, docId)
                .eq(Chunk::getStrategy, "sentence")
                .orderByAsc(Chunk::getSeq));
    }

    private SearchHit withWindow(SearchHit hit, List<Chunk> siblings) {
        int from = hit.seq() - windowSize;
        int to = hit.seq() + windowSize;
        StringBuilder text = new StringBuilder();
        for (Chunk chunk : siblings) {
            Integer seq = chunk.getSeq();
            if (seq == null || seq < from || seq > to) {
                continue;
            }
            if (!text.isEmpty()) {
                text.append(' ');
            }
            text.append(chunk.getContent());
        }
        if (text.isEmpty()) {
            return hit;
        }
        return new SearchHit(hit.chunkId(), hit.docId(), hit.strategy(), hit.seq(),
                hit.score(), text.toString());
    }
}
