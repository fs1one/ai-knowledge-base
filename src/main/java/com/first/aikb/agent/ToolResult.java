package com.first.aikb.agent;

/**
 * 工具调用的稳定返回结构；失败时 error 必填，调用方不能把失败当成空结果。
 */
public record ToolResult(
        String toolName,
        boolean success,
        Object data,
        String error,
        int attempts,
        long latencyMs
) {
    public static ToolResult success(String toolName, Object data, int attempts, long latencyMs) {
        return new ToolResult(toolName, true, data, null, attempts, latencyMs);
    }

    public static ToolResult failure(String toolName, String error, int attempts, long latencyMs) {
        return new ToolResult(toolName, false, null, error, attempts, latencyMs);
    }
}
