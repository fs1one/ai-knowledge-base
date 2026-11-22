package com.first.aikb.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentPlannerTest {

    private final AgentPlanner planner = new AgentPlanner();

    @Test
    void plansBookSummaryAndNoteAsOrderedActions() {
        AgentPlan plan = planner.plan("查 Java 书单，总结并写笔记");
        assertEquals("book_list", plan.intent());
        assertEquals(List.of("book_search", "summarize", "write_note"), plan.actions().stream()
                .map(action -> "tool".equals(action.type()) ? action.toolName() : action.type()).toList());
    }

    @Test
    void multiStepUsesBookKnowledgeSummaryAndNoteInOrder() {
        AgentPlan plan = planner.plan(
                "先查书单并定位与“RAG 核心原理”有关的资料，再依据资料总结三个要点，最后写成《RAG 总结》笔记。");
        assertEquals("book_knowledge_note", plan.intent());
        assertEquals(List.of("book_search", "knowledge_search", "summarize", "write_note"),
                plan.actions().stream().map(action ->
                        "tool".equals(action.type()) ? action.toolName() : action.type()).toList());
    }

    @Test
    void routesUsageAndKnowledgeToCorrectTools() {
        assertEquals("usage_stats", planner.plan("统计问答次数和平均延迟").actions().get(0).toolName());
        assertEquals("knowledge_search", planner.plan("RAG 是什么").actions().get(0).toolName());
    }

    @Test
    void routesDocumentCountQuestionToStatsWithKeyword() {
        AgentPlan plan = planner.plan("请计算 JD 数据中 Java 出现的次数");
        assertEquals("usage_stats", plan.intent());
        assertEquals("Java", plan.actions().get(0).arguments().get("keyword"));
    }
}
