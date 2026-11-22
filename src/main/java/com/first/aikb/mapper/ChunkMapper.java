package com.first.aikb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.first.aikb.entity.Chunk;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Map;

public interface ChunkMapper extends BaseMapper<Chunk> {

    @Select("""
            SELECT COUNT(*) AS chunkCount,
                   COALESCE(SUM(strategy = 'fixed'), 0) AS fixedChunks,
                   COALESCE(SUM(strategy = 'paragraph'), 0) AS paragraphChunks
            FROM chunk
            """)
    Map<String, Object> selectChunkStats();

    /**
     * 关键词出现次数按字符差计算，适用于 Java/MySQL 等拉丁词；
     * 中文关键词仍可得到次数近似值，报告需注明这是文本统计而非分词计数。
     */
    @Select("""
            SELECT COALESCE(SUM((CHAR_LENGTH(content) - CHAR_LENGTH(REPLACE(content, #{keyword}, '')))
                     / CHAR_LENGTH(#{keyword})), 0) AS keywordOccurrences,
                   COALESCE(SUM(content LIKE CONCAT('%', #{keyword}, '%')), 0) AS keywordChunks
            FROM chunk
            """)
    Map<String, Object> selectKeywordStats(@Param("keyword") String keyword);
}
