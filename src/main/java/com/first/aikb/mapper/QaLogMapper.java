package com.first.aikb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.first.aikb.entity.QaLog;
import org.apache.ibatis.annotations.Select;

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
}
