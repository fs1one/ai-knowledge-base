package com.first.aikb.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpServiceTest {

    private final AgentTool echo = new AgentTool() {
        public String name() { return "echo"; }
        public String description() { return "测试工具"; }
        public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
        public Object execute(Map<String, Object> arguments) { return Map.of("echo", arguments.get("text")); }
    };
    private final ToolExecutor executor = new ToolExecutor(List.of(echo), 0, 0, ignored -> { });
    private final McpService service = new McpService(executor, new ObjectMapper());

    @Test
    void listsAndCallsToolsThroughJsonRpc() {
        Map<String, Object> listed = service.handle(Map.of(
                "jsonrpc", "2.0", "id", 1, "method", "tools/list"));
        assertNotNull(listed.get("result"));

        Map<String, Object> called = service.handle(Map.of(
                "jsonrpc", "2.0", "id", 2, "method", "tools/call",
                "params", Map.of("name", "echo", "arguments", Map.of("text", "你好"))));
        Map<String, Object> result = (Map<String, Object>) called.get("result");
        assertEquals(false, result.get("isError"));
        assertTrue(result.get("structuredContent").toString().contains("你好"));
    }

    @Test
    void unknownMethodAndInvalidRequestReturnStandardErrors() {
        Map<String, Object> unknown = service.handle(Map.of(
                "jsonrpc", "2.0", "id", 1, "method", "resources/list"));
        assertEquals(-32601, ((Map<String, Object>) unknown.get("error")).get("code"));
        assertEquals(-32600, ((Map<String, Object>) service.handle("bad").get("error")).get("code"));
    }
}
