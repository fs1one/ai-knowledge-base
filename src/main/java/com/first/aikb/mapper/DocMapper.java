package com.first.aikb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.first.aikb.entity.Doc;
import org.apache.ibatis.annotations.Select;

import java.util.Map;

public interface DocMapper extends BaseMapper<Doc> {

    /** 已完成文档的块数分布；空表用 COALESCE 返回 0，Agent 不需要处理 null。 */
    @Select("""
            SELECT COUNT(*) AS docCount,
                   COALESCE(AVG(chunk_count), 0) AS avgChunks,
                   COALESCE(MAX(chunk_count), 0) AS maxChunks
            FROM doc WHERE status = 2
            """)
    Map<String, Object> selectDocStats();
}
