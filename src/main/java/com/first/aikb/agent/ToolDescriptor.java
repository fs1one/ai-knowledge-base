package com.first.aikb.agent;

import java.util.Map;

/**
 * 对 REST 与 MCP 暴露的同一份工具元数据，inputSchema 使用 JSON Schema 子集。
 */
public record ToolDescriptor(
        String name,
        String description,
        Map<String, Object> inputSchema
) {
}
