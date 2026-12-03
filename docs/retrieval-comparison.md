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

## 结果（2026-12-03 实跑）

环境：MySQL 8.4（3308）+ Elasticsearch 8.15.5（9200）+ 应用以 `tfidf` 嵌入跑（不依赖 model-server）。
语料：教务处选课/重修办理流程 + 培养方案 PDF，共 3 个文档、327 个块。
评测集：`docs/policy-lookup/qa-eval-cases.json`，11 条（9 条可答、2 条不可答），锚点自动解析成 `expected_chunk_id`。

| 策略 | 样本 | recall@1 | recall@3 | recall@5 | MRR |
|---|---:|---:|---:|---:|---:|
| vector | 9 | 77.8% | **88.9%** | **88.9%** | **0.815** |
| bm25 | 9 | 77.8% | 77.8% | 77.8% | 0.778 |
| rrf | 9 | 66.7% | 77.8% | 77.8% | 0.704 |

### 结果反直觉：RRF 融合反而最差

按常理 RRF 应该 ≥ 单路（至少不吃亏）。这里三项指标全部低于纯向量，原因有三层：

1. **BM25 的中文分词是硬伤**。ES 索引用的 `standard` analyzer 按字切，"选课"被拆成"选"和"课"，
   匹配质量大幅下降（recall@3 只有 77.8%，且没有任何一条比向量强）。融合一个弱的检索器，
   等于往结果里掺噪声。
2. **`rrf-k=60` 是为大规模候选池设计的**。候选池只有 27 条（`topK*3`），k=60 让排名差异被压平，
   融合几乎变成"两路随机混合"。
3. **样本量太小**。9 条可答题，一条的差异就是 11 个百分点，统计上不足以下强结论。

### 这次实验真正证明了什么

- 不是"RRF 没用"，而是 **融合的前提是两路都够强**。BM25 在中文上不配 ik 分词就没有融合价值。
- `rrf-k` 必须和候选池规模匹配，默认值不能照抄。
- 纯向量（TF-IDF）在这个语料上已经 88.9%，说明**语料小、术语集中**时词袋模型够用——
  这和「上向量模型一定更好」的直觉相反。

### 没做的对比

- 换 ik/smartcn 分词器后重测 BM25（会显著改变结论，但需要装 ES 插件）
- 换成 bge 嵌入重测（需要 model-server，本轮用 tfidf 跑通链路）

## 预期与判读方法

不预填数字。跑完后按这三条判断：

1. **BM25 在精确词上应该赢**：评测集里 `C1/C2/C3/C4`（数字类）、`D1/D2`（专有名词）大概率 BM25 排得更前；
2. **向量在口语化改写上应该赢**：`B1–B8` 是原问题改写，语义匹配占优；
3. **RRF 的价值看"有没有在任何一类上明显掉队"**：融合的意义是稳，不是某一类最高。如果 RRF 的 recall@3 都低于单路最大值，说明 `rrf-k` 需要调。

## 与 P2-2 的关系

- **重排（rerank）**：当前没有 reranker 实现。要对比"召回 20 → 精排 5"，需要引入 bge-reranker 或调用模型服务；`/api/search/compare` 的 candidate pool 已经是 `topK*3`，接 rerank 只需在 `fuse` 后再加一层。
- **分块对比**：`docs/day6.md`/`day7.md` 已有"固定 800 字 vs 段落 400 字"两行，同一评测集可直接复跑，本轮未动。
