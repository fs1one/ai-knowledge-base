package com.first.aikb.controller;

import com.first.aikb.common.Result;
import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.ElasticsearchService;
import com.first.aikb.search.HybridRetrievalService;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.IndexService;
import com.first.aikb.search.SearchHit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SearchController {
    private final RetrievalService retrievalService;
    private final ChunkIndex chunkIndex;
    private final IndexService indexService;
    /** 下面两个只在 hybrid profile（ES 启用）下装配，用 ObjectProvider 避免强制依赖。 */
    private final ObjectProvider<ElasticsearchService> elasticsearchProvider;
    private final ObjectProvider<HybridRetrievalService> hybridProvider;
    private final com.first.aikb.search.SentenceWindowExpander windowExpander;
    private final com.first.aikb.search.DocVisibilityService visibility;
    private final com.first.aikb.common.CurrentUser currentUser;

    @GetMapping("/search")
    public Result<List<SearchHit>> search(@RequestParam("q") String q,
            @RequestParam(value = "topK", defaultValue = "3") int topK) {
        // 用户身份来自认证上下文，不接受请求参数覆盖
        long userId = currentUser.id();
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("q 不能为空");
        }
        // 可见性过滤在检索阶段完成，不在这里裁剪结果
        var allowed = visibility.visibleDocIds(userId);
        List<SearchHit> hits = (retrievalService instanceof ChunkIndex index && allowed != null)
                ? index.search(q, topK, allowed)
                : retrievalService.search(q, topK);
        if (allowed != null) {
            hits = hits.stream().filter(hit -> allowed.contains(hit.docId())).toList();
        }
        return Result.ok(windowExpander.expand(hits));
    }

    /**
     * 同一问题跑三种检索策略，用于评测集横向对比（scripts/retrieval_compare.py 消费）。
     * ES 未启用时只返回 vector，调用方据此判断环境是否齐备。
     */
    @GetMapping("/search/compare")
    public Result<Map<String, List<SearchHit>>> compare(
            @RequestParam("q") String q,
            @RequestParam(value = "topK", defaultValue = "5") int topK) {
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("q 不能为空");
        }
        Map<String, List<SearchHit>> modes = new LinkedHashMap<>();
        modes.put("vector", windowExpander.expand(chunkIndex.search(q, topK)));

        ElasticsearchService es = elasticsearchProvider.getIfAvailable();
        HybridRetrievalService hybrid = hybridProvider.getIfAvailable();
        if (es != null && es.enabled()) {
            modes.put("bm25", windowExpander.expand(es.search(q, topK)));
        }
        if (hybrid != null) {
            // 与线上检索完全同一条路径（内部 RRF 融合，含 ES 故障降级）。
            modes.put("rrf", windowExpander.expand(hybrid.search(q, topK)));
        }
        return Result.ok(modes);
    }

    @PostMapping("/index/rebuild")
    public Result<IndexService.RebuildResult> rebuild(
            @RequestParam(value = "strategy", defaultValue = "paragraph") String strategy){
        return Result.ok(indexService.rebuild(strategy));
    }

    @GetMapping("/index/status")
    public Result<Integer> status(){
        return Result.ok(chunkIndex.size());
    }
}
