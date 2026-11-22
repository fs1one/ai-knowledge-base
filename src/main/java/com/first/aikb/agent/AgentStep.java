package com.first.aikb.agent;

/**
 * 单步 ReAct 审计轨迹，token 与费用仅在实际调用 LLM 的总结步计入。
 */
public record AgentStep(
        int step,
        String reasoning,
        String action,
        Object observation,
        long latencyMs,
        boolean success,
        int tokenIn,
        int tokenOut,
        double estimatedCost
) {
}
