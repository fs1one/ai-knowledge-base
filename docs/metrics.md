# 延迟与成本度量

> RAG 系统不讲 P99 和每次调用成本，等于没做工程。
> 这轮把度量做出来，结果比预期更有意思——**路由不只是能力扩展，还是成本优化**。

## 为什么要按路由分开看

文档检索和结构化查库的成本差两个数量级：前者要向量化（接 bge 还得调模型服务），后者就是一条 SQL。

混在一起算平均值没有任何指导意义。

## 实测（8 次真实调用，tfidf 嵌入）

| 路由 | 调用数 | P50 | 说明 |
|---|---:|---:|---|
| **documents** | 1 | **658 ms** | 向量化 + 余弦排序 |
| study-plan | 1 | 42 ms | 多表 join + 组合计算 |
| sections-with-seats | 1 | 14 ms | 单表查询 |
| sections-without-conflict | 1 | 13 ms | 查询 + 区间相交 |
| easy-courses | 1 | 12 ms | 聚合 + 排序 |
| sections-search | 1 | 10 ms | LIKE 查询 |
| credit-gap | 1 | 5 ms | 两次聚合 |
| course-reviews | 1 | 3 ms | 聚合 |

**658 ms vs 3–14 ms，差 50–200 倍。**

而且这还是本地 TF-IDF。接 bge 后文档检索要加一次模型服务调用，接 LLM 生成再加 2–5 秒——**一条文档类问题的成本可能是一百条结构化查询**。

## 这个数字改变了什么

原本做路由的理由是「文档答不了数据问题」（能力问题）。现在发现它同时是**成本优化**：

- 8 次调用里 7 次走结构化路径，总耗时 99 ms
- 如果全部走文档检索，光检索就是 8 × 658 ms ≈ 5.3 秒

**路由把 87% 的请求分流到了快 50 倍的路径上。**

这不是设计时想到的，是量出来才看见的。

## 成本模型

```yaml
app:
  llm:
    input-price-per-million: 0    # 本地模型不计费
    output-price-per-million: 0
```

只有外部 LLM 调用计费；本地 embedding 和 SQL 查询是零边际成本。

**这个配置必须诚实**：如果换成付费 API，把单价填进去，成本报表立即变成真实的钱。

## 百分位算法

```java
static double percentile(List<Integer> sorted, double p) {
    int index = (int) Math.ceil(p * sorted.size()) - 1;
    return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
}
```

最近邻法，和压测脚本口径一致——**同一套系统里百分位的算法必须统一**，否则两个地方报的 P99 对不上，没人知道该信哪个。

在 Java 里算而不是写 SQL 窗口函数：数据量万级以内，排序一遍更清楚，口径也能被单元测试覆盖。

## 采集点在哪

```java
long started = System.nanoTime();
String routeName = route(question);          // 路由判定耗时
...
long workMs = ...;                            // 业务执行耗时
metrics.record(studentId, question, routeName, totalMs,
        documents ? workMs : 0,               // embed_ms
        documents ? workMs : 0,               // retrieval_ms
        documents ? 0 : workMs,               // structured_ms
        tokenIn, tokenOut);
```

分段记录的意义：将来文档检索变慢，能立刻看出是向量化慢还是排序慢。

## 局限

| 局限 | 说明 |
|---|---|
| 样本只有 8 次 | 百分位在个位数样本上没有统计意义，P50=P95=P99 |
| 没有并发压测 | 单请求延迟 ≠ 并发下的表现 |
| 没有失败率 | 只记了耗时，没记错误 |
| route=unknown 4 条 | 是 `/api/qa`（LLM 问答）的历史记录，没写 route 字段 |

真正上线前要补：并发下的 P99、错误率、以及按用户/学院的成本分摊。

## 一句话

**「文档检索 658ms，结构化查询 5ms」这个数字，比任何架构图都能说明为什么要做路由。**

之前讲路由的理由是「能力」，现在有了「成本」——后者才是产品化的语言。
