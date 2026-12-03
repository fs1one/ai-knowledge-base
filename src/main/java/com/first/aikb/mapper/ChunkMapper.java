package com.first.aikb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.first.aikb.entity.Chunk;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Map;
import java.util.List;

public interface ChunkMapper extends BaseMapper<Chunk> {

    /** ES 是派生索引；只允许当前主库中仍有效的块参与 BM25 候选集。 */
    @Select("SELECT c.id FROM chunk c JOIN doc d ON d.id = c.doc_id WHERE d.status = 2")
    List<Long> selectSearchableChunkIds();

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
