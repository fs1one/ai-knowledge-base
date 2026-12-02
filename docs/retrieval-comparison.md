# 检索策略横向对比

## 为什么单独做这一组

README 里已有的两行对照（TF-IDF / bge-small）比较的是**嵌入方案**，不是**检索策略**。
`HybridRetrievalService` 里的 RRF 融合一直只有"实现了"这件事，没有"比纯向量好多少"的数字。

这里补的正是缺的那组：**同一评测集、同一语料，纯向量 / 纯 BM25 / RRF 三路的结果对比**。

## 新增能力

`GET /api/search/compare?q=...&topK=5` —— 一次请求返回三种策略的 Top-K：

```json
{
  "data": {
    "vector": [{"chunkId": 12, "score": 0.83, ...}],
    "bm25":   [{"chunkId": 12, "score": 7.41, ...}],
    "rrf":    [{"chunkId": 12, "score": 0.032, ...}]
  }
}
```

- `vector`：`ChunkIndex` 内存余弦，永远可用；
- `bm25` / `rrf`：需要 Elasticsearch（`ES_ENABLED=true` 或 compose 的 `hybrid` profile），未启用时只返回 `vector`；
- RRF 用 `app.elasticsearch.rrf-k`（默认 60），候选池 `max(10, topK*3)`，与线上检索口径一致。

## 跑法

```powershell
# 1. 起全套（含 ES）
docker compose --profile hybrid up --build

# 2. 建索引（把 uploads 里的语料写进向量库与 BM25）
curl -X POST "http://localhost:8081/api/index/rebuild?strategy=paragraph"

# 3. 灌评测集（30 条，含 expected_chunk_id）
mysql -uroot -p ai_knowledge_base < docs/eval-cases.sql

# 4. 对比
$env:DB_PASSWORD="你的密码"
python scripts/retrieval_compare.py --topk 5 --output docs/retrieval-comparison.md
```

脚本判分口径与 `scripts/eval.py` 完全一致：可答题按 `expected_chunk_id` 判命中，`recall@k` 看正确块是否在前 k，MRR 取 `1/rank`。不可答题不参与检索对比（拒答属于生成层，见 `qa_eval.py`）。

## 结果

> 本轮**未实跑**：需要拉起 mysql + embed + llm + elasticsearch 四个容器并加载本地模型（冷启动约 10 分钟），当前不在该环境的运行窗口内。
> 脚本与端点已就绪，跑完把输出贴到下面这张表即可。

| 策略 | 样本 | recall@1 | recall@3 | recall@5 | MRR |
|---|---:|---:|---:|---:|---:|
| vector | — | — | — | — | — |
| bm25 | — | — | — | — | — |
| rrf | — | — | — | — | — |

## 预期与判读方法

不预填数字。跑完后按这三条判断：

1. **BM25 在精确词上应该赢**：评测集里 `C1/C2/C3/C4`（数字类）、`D1/D2`（专有名词）大概率 BM25 排得更前；
2. **向量在口语化改写上应该赢**：`B1–B8` 是原问题改写，语义匹配占优；
3. **RRF 的价值看"有没有在任何一类上明显掉队"**：融合的意义是稳，不是某一类最高。如果 RRF 的 recall@3 都低于单路最大值，说明 `rrf-k` 需要调。

## 与 P2-2 的关系

- **重排（rerank）**：当前没有 reranker 实现。要对比"召回 20 → 精排 5"，需要引入 bge-reranker 或调用模型服务；`/api/search/compare` 的 candidate pool 已经是 `topK*3`，接 rerank 只需在 `fuse` 后再加一层。
- **分块对比**：`docs/day6.md`/`day7.md` 已有"固定 800 字 vs 段落 400 字"两行，同一评测集可直接复跑，本轮未动。
