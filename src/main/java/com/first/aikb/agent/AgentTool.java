package com.first.aikb.agent;

import java.util.Map;

/**
 * 所有 Agent 工具的统一边界；实现类负责参数校验，执行器负责重试与错误结构化。
 */
public interface AgentTool {

    String name();

    String description();

    Map<String, Object> inputSchema();

    Object execute(Map<String, Object> arguments) throws Exception;

    default ToolDescriptor descriptor() {
        return new ToolDescriptor(name(), description(), inputSchema());
    }
}
