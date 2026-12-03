# 反馈闭环：让 RAG 从 demo 变成产品

> 市场里能用的 RAG，算法和你差不多，差别在**闭环**。
> Demo 也能答对几条，但没有「答错了怎么办」的路径——这条路径就是产品。

## 问题：只说"答错了"没法改进

一条差评至少对应四种完全不同的修法：

| 归因 | 现象 | 该修什么 |
|---|---|---|
| `RETRIEVAL_EMPTY` | 检索结果为空 | 语料里没有这条信息 → 补文档 |
| `RETRIEVAL_MISS` | 召回了一批但不是正确那块 | 分块粒度 / 嵌入模型 |
| `RANKING_LOW` | 正确块召回了但没排第一 | 加 rerank / 调融合权重 |
| `GENERATION_ERROR` | 正确块排第一还答错 | prompt / 拒答阈值 / 换模型 |

混在一起就只能靠猜，四个方向乱试。

## 实现

**表变更**（`docs/migration-feedback.sql`）：

```sql
ALTER TABLE qa_log
  ADD COLUMN feedback TINYINT NOT NULL DEFAULT 0,      -- 0未评 1有用 -1无用
  ADD COLUMN correct_chunk_id BIGINT NULL,             -- 用户指认的正确来源
  ADD COLUMN attribution VARCHAR(32) NULL,             -- 归因结果
  ADD COLUMN feedback_note VARCHAR(500) NULL,
  ADD COLUMN retry_count INT NOT NULL DEFAULT 0;
```

**两个接口**：

```
POST /api/qa/{logId}/feedback
{"helpful": false, "correctChunkId": 3666, "note": "应该来自培养方案 PDF"}

GET /api/qa/attribution?days=30
```

**归因核心逻辑**（`QaFeedbackService.attribute`）只看两件事：正确块有没有被召回、排第几。

```java
if (cited.isEmpty())            return RETRIEVAL_EMPTY;
if (!cited.contains(correct))   return RETRIEVAL_MISS;
return cited.indexOf(correct) == 0 ? GENERATION_ERROR : RANKING_LOW;
```

判断简单，但**每种结果对应完全不同的修法**，这才是它的价值。

## 实测（四种情况全部命中）

| 场景 | cited_chunk_ids | 正确块位置 | 归因 |
|---|---|---|---|
| A | `10,20,30` | 不在 | `RETRIEVAL_MISS` ✓ |
| B | `10,3666,30` | 第 2 位 | `RANKING_LOW` ✓ |
| C | `3666,20,30` | 第 1 位 | `GENERATION_ERROR` ✓ |
| D | 空 | — | `RETRIEVAL_EMPTY` ✓ |

统计接口返回：

```json
{
  "windowDays": 30,
  "negativeTotal": 4,
  "byAttribution": {
    "RETRIEVAL_MISS": 1, "RANKING_LOW": 1,
    "GENERATION_ERROR": 1, "RETRIEVAL_EMPTY": 1
  },
  "topQuestions": [...]
}
```

**这张表就是下一轮的工作优先级**：如果 `RETRIEVAL_MISS` 最多，就先调分块；如果 `GENERATION_ERROR` 最多，就先改 prompt。

## 运营视角怎么用

```
每周看一次 /api/qa/attribution
  ├─ RETRIEVAL_EMPTY 高 → 看 topQuestions，这批问题是不是语料缺口
  ├─ RETRIEVAL_MISS 高  → 拿错例做分块 A/B
  ├─ RANKING_LOW 高     → 引入 rerank
  └─ GENERATION_ERROR 高 → 调 prompt、降拒答阈值
```

`topQuestions` 里同一个问题出现多次，说明**多个学生问同一个东西但语料没覆盖**——这是最该补的文档。

## 没做的

- **`retry_count` 没自动维护**：字段建好了，但「同一问题被重复提问」的判定还没实现（需要在提问时查历史）。留待下一轮。
- **前端没接反馈按钮**：接口可用，UI 没加。用 curl 能测。
- **没有自动评测**：评测集还是 11 条手工标注，扩到 200+ 才有统计意义（可以用 LLM 从语料反向生成 QA 对）。

## 为什么这一条比再优化算法重要

现在项目的检索算法已经调了三轮（vector/bm25/rrf、段落/句子），结论都是"小语料上差别不大"。

而闭环解决的是**方向问题**：不知道错在哪，调什么都是碰运气。有了归因，下一轮改动的收益可以被度量——这才是产品迭代和 demo 演示的区别。
