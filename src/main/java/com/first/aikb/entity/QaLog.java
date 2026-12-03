package com.first.aikb.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("qa_log")
public class QaLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String question;
    private String answer;
    private String citedChunkIds;
    private Integer latencyMs;
    private Integer tokenIn;
    private Integer tokenOut;
    private LocalDateTime createdAt;

    /** 0 未评价 / 1 有用 / -1 无用 */
    private Byte feedback;
    /** 用户指认的正确答案来源块，用于归因 */
    private Long correctChunkId;
    /** 失败归因：RETRIEVAL_EMPTY / RETRIEVAL_MISS / RANKING_LOW / GENERATION_ERROR / UNKNOWN */
    private String attribution;
    private String feedbackNote;
    /** 同一问题被重复提问的次数，高频说明语料有洞 */
    private Integer retryCount;
}
