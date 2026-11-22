package com.first.aikb.agent;

/**
 * sessionId 可省略，服务端会生成新会话；message 是一次 Agent 执行的用户目标。
 */
public record AgentChatRequest(
        String sessionId,
        String message,
        // 仅评测用：指定工具名后由编排层注入一次显式失败，验证降级而不影响正常请求。
        String simulateToolFailure
) {
    public AgentChatRequest(String sessionId, String message) {
        this(sessionId, message, null);
    }
}
