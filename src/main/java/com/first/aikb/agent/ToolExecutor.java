package com.first.aikb.agent;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 集中执行工具并进行有限重试；参数错误不重试，运行异常按短退避最多重试指定次数。
 */
@Component
public class ToolExecutor {

    private final Map<String, AgentTool> tools;
    private final int maxRetries;
    private final long backoffMs;
    private final Sleeper sleeper;

    @Autowired
    public ToolExecutor(List<AgentTool> tools,
                        @Value("${app.agent.tool-retries:2}") int maxRetries,
                        @Value("${app.agent.tool-backoff-ms:50}") long backoffMs) {
        this(tools, maxRetries, backoffMs, Thread::sleep);
    }

    ToolExecutor(List<AgentTool> tools, int maxRetries, long backoffMs, Sleeper sleeper) {
        Map<String, AgentTool> registry = new LinkedHashMap<>();
        for (AgentTool tool : tools) {
            if (registry.putIfAbsent(tool.name(), tool) != null) {
                throw new IllegalStateException("重复的工具名称: " + tool.name());
            }
        }
        this.tools = java.util.Collections.unmodifiableMap(registry);
        this.maxRetries = Math.max(0, maxRetries);
        this.backoffMs = Math.max(0, backoffMs);
        this.sleeper = sleeper;
    }

    public ToolResult execute(String toolName, Map<String, Object> arguments) {
        long started = System.nanoTime();
        AgentTool tool = tools.get(toolName);
        if (tool == null) {
            return ToolResult.failure(toolName, "未知工具: " + toolName, 0, elapsedMs(started));
        }

        Map<String, Object> safeArguments = arguments == null ? Map.of() : arguments;
        int attempts = 0;
        while (true) {
            attempts++;
            try {
                Object data = tool.execute(safeArguments);
                return ToolResult.success(toolName, data, attempts, elapsedMs(started));
            } catch (IllegalArgumentException e) {
                return ToolResult.failure(toolName, e.getMessage(), attempts, elapsedMs(started));
            } catch (Exception e) {
                if (attempts > maxRetries) {
                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    return ToolResult.failure(toolName, message, attempts, elapsedMs(started));
                }
                try {
                    // 线性短退避，避免本地服务瞬时抖动时形成紧密重试循环。
                    sleeper.sleep(backoffMs * attempts);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return ToolResult.failure(toolName, "工具重试等待被中断", attempts, elapsedMs(started));
                }
            }
        }
    }

    public List<ToolDescriptor> descriptors() {
        return tools.values().stream().map(AgentTool::descriptor).toList();
    }

    public boolean contains(String toolName) {
        return tools.containsKey(toolName);
    }

    private static long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
