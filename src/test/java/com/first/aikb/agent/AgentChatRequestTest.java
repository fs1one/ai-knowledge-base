package com.first.aikb.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AgentChatRequestTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void deserializesWithoutFaultFieldForNormalClients() {
        AgentChatRequest request = json.readValue(
                "{\"sessionId\":\"s1\",\"message\":\"RAG 是什么\"}", AgentChatRequest.class);
        assertEquals("s1", request.sessionId());
        assertEquals("RAG 是什么", request.message());
        assertNull(request.simulateToolFailure());
    }

    @Test
    void deserializesFaultInjectionForEvaluation() {
        AgentChatRequest request = json.readValue(
                "{\"sessionId\":\"s2\",\"message\":\"检索\",\"simulateToolFailure\":\"knowledge_search\"}",
                AgentChatRequest.class);
        assertEquals("knowledge_search", request.simulateToolFailure());
    }
}
