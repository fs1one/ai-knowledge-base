package com.first.aikb.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolExecutorTest {

    @Test
    void retriesTransientFailureUntilSuccess() {
        AtomicInteger calls = new AtomicInteger();
        AgentTool tool = tool("flaky", args -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("暂时不可用");
            }
            return "ok";
        });
        ToolExecutor executor = new ToolExecutor(List.of(tool), 2, 0, ignored -> { });
        ToolResult result = executor.execute("flaky", Map.of());
        assertTrue(result.success());
        assertEquals(3, result.attempts());
        assertEquals(3, calls.get());
    }

    @Test
    void invalidArgumentsAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        AgentTool tool = tool("validated", args -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException("参数错误");
        });
        ToolExecutor executor = new ToolExecutor(List.of(tool), 2, 0, ignored -> { });
        ToolResult result = executor.execute("validated", Map.of());
        assertFalse(result.success());
        assertEquals(1, result.attempts());
        assertEquals(1, calls.get());
    }

    @Test
    void unknownToolReturnsStructuredFailure() {
        ToolExecutor executor = new ToolExecutor(List.of(), 2, 0, ignored -> { });
        ToolResult result = executor.execute("missing", Map.of());
        assertFalse(result.success());
        assertEquals(0, result.attempts());
    }

    @FunctionalInterface
    private interface ToolBody {
        Object run(Map<String, Object> arguments) throws Exception;
    }

    private static AgentTool tool(String name, ToolBody body) {
        return new AgentTool() {
            public String name() { return name; }
            public String description() { return name; }
            public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
            public Object execute(Map<String, Object> arguments) throws Exception {
                return body.run(arguments);
            }
        };
    }
}
