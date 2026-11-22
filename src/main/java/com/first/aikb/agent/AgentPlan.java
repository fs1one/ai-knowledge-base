package com.first.aikb.agent;

import java.util.List;

/**
 * 确定性规划结果，执行时仍逐步记录 observation 并把上一步结果交给后续总结。
 */
public record AgentPlan(
        String intent,
        List<AgentAction> actions
) {
    public AgentPlan {
        actions = List.copyOf(actions);
    }
}
