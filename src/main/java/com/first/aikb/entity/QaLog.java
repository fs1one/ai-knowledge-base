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
}
