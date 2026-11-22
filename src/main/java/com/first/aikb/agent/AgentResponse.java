package com.first.aikb.agent;

import java.util.List;

/**
 * Agent 聊天统一响应，costBasis 明确披露 token 估算与本地模型零成本口径。
 */
public record AgentResponse(
        String sessionId,
        String intent,
        String answer,
        List<AgentStep> steps,
        long totalLatencyMs,
        int tokenIn,
        int tokenOut,
        double estimatedCost,
        String costBasis
) {
}
