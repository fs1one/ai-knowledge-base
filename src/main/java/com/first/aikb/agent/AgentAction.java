package com.first.aikb.agent;

import java.util.Map;

/**
 * ReAct 循环中的一个动作；type 为 tool 时调用工具，为 summarize 时调用本地模型。
 */
public record AgentAction(
        String type,
        String toolName,
        Map<String, Object> arguments,
        String reasoning
) {
    public static AgentAction tool(String toolName, Map<String, Object> arguments, String reasoning) {
        return new AgentAction("tool", toolName, arguments, reasoning);
    }

    public static AgentAction summarize(String reasoning) {
        return new AgentAction("summarize", null, Map.of(), reasoning);
    }
}
