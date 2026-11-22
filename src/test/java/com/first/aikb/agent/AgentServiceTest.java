package com.first.aikb.agent;

import com.first.aikb.mapper.QaLogMapper;
import com.first.aikb.qa.LlmClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentServiceTest {

    @Test
    void injectedToolFailureReturnsHonestErrorWithoutCallingExecutor() {
        AgentPlanner planner = mock(AgentPlanner.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        AgentMemory memory = mock(AgentMemory.class);
        LlmClient llm = mock(LlmClient.class);
        QaLogMapper logs = mock(QaLogMapper.class);
        when(planner.plan(anyString())).thenReturn(new AgentPlan("knowledge_qa", List.of(
                AgentAction.tool("knowledge_search", Map.of("query", "RAG"), "检索"))));
        when(memory.recent(anyString())).thenReturn(List.of());

        AgentService service = new AgentService(planner, executor, memory, llm,
                mock(com.first.aikb.qa.QaService.class), logs, new ObjectMapper(), 4, 128);
        AgentResponse response = service.chat(
                new AgentChatRequest("s", "检索 RAG", "knowledge_search"));

        assertTrue(response.answer().contains("执行失败"));
        assertFalse(response.steps().get(0).success());
        verify(executor, never()).execute(anyString(), anyMap());
    }
}
