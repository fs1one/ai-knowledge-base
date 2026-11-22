package com.first.aikb.agent;

import java.time.LocalDateTime;

/**
 * 一条短期对话记忆，timestamp 用于 API 展示，TTL 由会话最后访问时间计算。
 */
public record MemoryEntry(
        String role,
        String content,
        LocalDateTime timestamp
) {
}
