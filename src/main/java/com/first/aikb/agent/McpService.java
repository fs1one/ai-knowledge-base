package com.first.aikb.agent;

import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单端点 MCP JSON-RPC 2.0 适配器，只声明并实现 tools 能力，不伪装支持资源或提示词。
 */
@Service
public class McpService {

    public static final String PROTOCOL_VERSION = "2025-03-26";

    private final ToolExecutor toolExecutor;
    private final ObjectMapper objectMapper;

    public McpService(ToolExecutor toolExecutor, ObjectMapper objectMapper) {
        this.toolExecutor = toolExecutor;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> handle(Object rawRequest) {
        if (!(rawRequest instanceof Map<?, ?> raw)) {
            return error(null, -32600, "请求必须是 JSON-RPC 2.0 对象");
        }
        Object id = raw.get("id");
        if (id != null && !(id instanceof String) && !(id instanceof Number)) {
            return error(null, -32600, "id 必须是字符串、数字或 null");
        }
        if (!"2.0".equals(raw.get("jsonrpc")) || !(raw.get("method") instanceof String method)
                || method.isBlank()) {
            return error(id, -32600, "jsonrpc 必须为 2.0，method 必须是非空字符串");
        }
        Object rawParams = raw.get("params");
        if (rawParams != null && !(rawParams instanceof Map<?, ?>)) {
            return error(id, -32602, "params 必须是对象");
        }
        Map<String, Object> params = stringKeyMap(rawParams);

        return switch (method) {
            case "initialize" -> result(id, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "ai-knowledge-base-agent", "version", "1.0.0")));
            case "ping" -> result(id, Map.of());
            // MCP 初始化通知按协议不需要响应体，由 Controller 返回 202。
            case "notifications/initialized" -> null;
            case "tools/list" -> result(id, Map.of("tools", toolExecutor.descriptors()));
            case "tools/call" -> callTool(id, params);
            default -> error(id, -32601, "未知方法: " + method);
        };
    }

    private Map<String, Object> callTool(Object id, Map<String, Object> params) {
        Object name = params.get("name");
        if (!(name instanceof String toolName) || toolName.isBlank()) {
            return error(id, -32602, "tools/call 需要非空字符串 name");
        }
        Object rawArguments = params.get("arguments");
        if (rawArguments != null && !(rawArguments instanceof Map<?, ?>)) {
            return error(id, -32602, "arguments 必须是对象");
        }
        if (!toolExecutor.contains(toolName)) {
            return error(id, -32602, "未知工具: " + toolName);
        }

        ToolResult toolResult = toolExecutor.execute(toolName, stringKeyMap(rawArguments));
        if (!toolResult.success()) {
            return result(id, Map.of(
                    "content", List.of(Map.of("type", "text", "text", "工具执行失败: " + toolResult.error())),
                    "isError", true,
                    "structuredContent", Map.of("error", toolResult.error(), "attempts", toolResult.attempts())));
        }
        Object structured = toolResult.data() instanceof Map<?, ?> ? toolResult.data()
                : Map.of("result", toolResult.data());
        return result(id, Map.of(
                "content", List.of(Map.of("type", "text", "text", toText(toolResult.data()))),
                "structuredContent", structured,
                "isError", false));
    }

    private String toText(Object value) {
        if (value instanceof String text) {
            return text;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            return String.valueOf(value);
        }
    }

    private static Map<String, Object> stringKeyMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("参数键必须是字符串");
                }
                result.put(key, entry.getValue());
            }
        }
        return result;
    }

    private static Map<String, Object> result(Object id, Object value) {
        Map<String, Object> response = envelope(id);
        response.put("result", value);
        return response;
    }

    private static Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> response = envelope(id);
        response.put("error", Map.of("code", code, "message", message));
        return response;
    }

    private static Map<String, Object> envelope(Object id) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        return response;
    }
}
