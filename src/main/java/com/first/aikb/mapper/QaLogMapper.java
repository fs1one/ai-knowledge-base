package com.first.aikb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.first.aikb.entity.QaLog;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

public interface QaLogMapper extends BaseMapper<QaLog> {

    /**
     * 单次聚合避免把全部日志载入内存；COALESCE 保证空表也返回可消费的零值。
     */
    @Select("""
            SELECT COUNT(*) AS queryCount,
                   COALESCE(AVG(latency_ms), 0) AS avgLatencyMs,
                   COALESCE(SUM(token_in), 0) AS totalTokenIn,
                   COALESCE(SUM(token_out), 0) AS totalTokenOut,
                   COALESCE(AVG(token_in), 0) AS avgTokenIn,
                   COALESCE(AVG(token_out), 0) AS avgTokenOut
            FROM qa_log
            """)
    Map<String, Object> selectUsageStats();

    /** 归因分布：哪类失败最多，决定下一轮先修什么。 */
    @Select("""
            SELECT COALESCE(attribution, 'UNKNOWN') AS attribution, COUNT(*) AS c
            FROM qa_log
            WHERE feedback = -1 AND created_at >= DATE_SUB(NOW(), INTERVAL #{days} DAY)
            GROUP BY COALESCE(attribution, 'UNKNOWN')
            ORDER BY c DESC
            """)
    List<Map<String, Object>> attributionCounts(@Param("days") int days);

    /** 被反复判错的问题：语料有洞或表达与语料差异过大。 */
    @Select("""
            SELECT question, COUNT(*) AS c, MAX(attribution) AS sampleAttribution
            FROM qa_log
            WHERE feedback = -1 AND created_at >= DATE_SUB(NOW(), INTERVAL #{days} DAY)
            GROUP BY question
            ORDER BY c DESC, MAX(created_at) DESC
            LIMIT 10
            """)
    List<Map<String, Object>> topNegativeQuestions(@Param("days") int days);
}
