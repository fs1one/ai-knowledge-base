package com.first.aikb.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 用真实100条评测夹具约束规划器，避免代码与数据集契约再次漂移。 */
class AgentPlannerFixturesTest {

    @Test
    void everyFixtureRoutesToItsDeclaredToolSet() throws Exception {
        JsonNode cases = new ObjectMapper().readTree(
                Path.of("docs", "agent-eval-cases.json").toFile());
        AgentPlanner planner = new AgentPlanner();
        for (JsonNode testCase : cases) {
            Set<String> expected = new LinkedHashSet<>();
            testCase.get("expected_tools").forEach(node -> expected.add(node.asText()));
            Set<String> actual = new LinkedHashSet<>();
            for (AgentAction action : planner.plan(testCase.get("question").asText()).actions()) {
                if ("tool".equals(action.type())) {
                    actual.add(action.toolName());
                }
            }
            assertEquals(expected, actual, testCase.get("id").asText()
                    + " 路由不一致：" + testCase.get("question").asText());
        }
    }
}
