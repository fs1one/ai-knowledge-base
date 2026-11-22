package com.first.aikb.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_note")
public class AgentNote {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;
    private String title;
    private String content;
    private LocalDateTime createdAt;
}
