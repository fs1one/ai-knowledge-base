package com.first.aikb.qa;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 延迟与成本度量：按路由分支统计耗时分布和 token 成本。
 * <p>
 * 为什么必须按路由分开看：文档检索和结构化查库的成本差两个数量级——
 * 前者要向量化 + 可选 LLM，后者就是一条 SQL。混在一起的平均值没有任何指导意义。
 * <p>
 * 百分位在 Java 里算而不是 SQL：数据量在万级以内，排序一遍比写窗口函数清楚，
 * 而且 P95/P99 的口径能直接在代码里看到、被测试覆盖。
 */
@Service
public class QaMetricsService {

    /** 一条路由的统计。 */
    public record RouteStats(String route, int calls, double p50, double p95, double p99,
                             double avgMs, double maxMs) {}

    private final JdbcTemplate db;
    private final BigDecimal inputPrice;
    private final BigDecimal outputPrice;

    public QaMetricsService(JdbcTemplate db,
            @Value("${app.llm.input-price-per-million:0}") BigDecimal inputPrice,
            @Value("${app.llm.output-price-per-million:0}") BigDecimal outputPrice) {
        this.db = db;
        this.inputPrice = inputPrice;
        this.outputPrice = outputPrice;
    }

    /** 记一条问答的度量。失败不影响主流程。 */
    public void record(long userId, String question, String route, long totalMs,
                       long embedMs, long retrievalMs, long structuredMs,
                       int tokenIn, int tokenOut) {
        try {
            db.update("""
                    INSERT INTO qa_log (user_id, question, answer, latency_ms, route,
                                        embed_ms, retrieval_ms, structured_ms, token_in, token_out)
                    VALUES (?, ?, '', ?, ?, ?, ?, ?, ?, ?)
                    """, userId, truncate(question), (int) Math.min(Integer.MAX_VALUE, totalMs), route,
                    (int) Math.min(Integer.MAX_VALUE, embedMs), (int) Math.min(Integer.MAX_VALUE, retrievalMs),
                    (int) Math.min(Integer.MAX_VALUE, structuredMs), tokenIn, tokenOut);
        } catch (RuntimeException ignored) {
            // 度量失败不能影响答题
        }
    }

    /** 按路由聚合的延迟分布 + 成本估算。 */
    public Map<String, Object> report(int days) {
        int window = Math.max(1, Math.min(days, 180));
        List<String> routes = db.queryForList("""
                SELECT COALESCE(route, 'unknown') AS route FROM qa_log
                WHERE created_at >= DATE_SUB(NOW(), INTERVAL ? DAY)
                GROUP BY COALESCE(route, 'unknown') ORDER BY COUNT(*) DESC
                """, String.class, window);

        List<RouteStats> stats = new ArrayList<>();
        for (String route : routes) {
            List<Integer> latencies = db.queryForList("""
                    SELECT latency_ms FROM qa_log
                    WHERE COALESCE(route, 'unknown') = ? AND created_at >= DATE_SUB(NOW(), INTERVAL ? DAY)
                    ORDER BY latency_ms
                    """, Integer.class, route, window);
            if (latencies.isEmpty()) {
                continue;
            }
            stats.add(new RouteStats(route, latencies.size(),
                    percentile(latencies, 0.50), percentile(latencies, 0.95), percentile(latencies, 0.99),
                    round(latencies.stream().mapToInt(Integer::intValue).average().orElse(0)),
                    latencies.get(latencies.size() - 1)));
        }

        Map<String, Object> tokens = db.queryForMap("""
                SELECT COALESCE(SUM(token_in), 0) AS tokenIn, COALESCE(SUM(token_out), 0) AS tokenOut,
                       COUNT(*) AS calls
                FROM qa_log WHERE created_at >= DATE_SUB(NOW(), INTERVAL ? DAY)
                """, window);
        long tokenIn = ((Number) tokens.get("tokenIn")).longValue();
        long tokenOut = ((Number) tokens.get("tokenOut")).longValue();

        var result = new LinkedHashMap<String, Object>();
        result.put("windowDays", window);
        result.put("totalCalls", tokens.get("calls"));
        result.put("byRoute", stats);
        result.put("cost", cost(tokenIn, tokenOut));
        return result;
    }

    /** 成本只算外部调用；本地 tfidf 向量化和 SQL 查询不产生费用。 */
    private Map<String, Object> cost(long tokenIn, long tokenOut) {
        BigDecimal million = BigDecimal.valueOf(1_000_000);
        BigDecimal in = inputPrice.multiply(BigDecimal.valueOf(tokenIn)).divide(million, 6, java.math.RoundingMode.HALF_UP);
        BigDecimal out = outputPrice.multiply(BigDecimal.valueOf(tokenOut)).divide(million, 6, java.math.RoundingMode.HALF_UP);
        var map = new LinkedHashMap<String, Object>();
        map.put("tokenIn", tokenIn);
        map.put("tokenOut", tokenOut);
        map.put("inputPricePerMillion", inputPrice);
        map.put("outputPricePerMillion", outputPrice);
        map.put("estimatedUsd", in.add(out));
        map.put("note", "only external LLM calls are billed; local embedding and SQL are free");
        return map;
    }

    /** 最近邻法取分位数，与压测脚本口径一致。 */
    static double percentile(List<Integer> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        int index = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 1000 ? text.substring(0, 1000) : text;
    }
}
