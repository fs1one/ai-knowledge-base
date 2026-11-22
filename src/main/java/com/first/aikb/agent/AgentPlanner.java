package com.first.aikb.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 面向当前四类能力的确定性规划器；不依赖 LLM 输出 JSON，因此离线可测且失败模式可预测。
 */
@Component
public class AgentPlanner {

    private static final Pattern ABOUT_BOOKS = Pattern.compile(
            "(?:关于|围绕)([^，。,.;；]+?)(?:的)?(?:书单|图书|书籍)");
    private static final Pattern BEFORE_BOOKS = Pattern.compile(
            "([\\p{L}\\p{N}#+_.\\-]{1,40})\\s*(?:相关)?(?:书单|图书|书籍)");
    private static final Pattern TITLE = Pattern.compile("标题\\s*[:：]\\s*([^，。\\n]+)");
    private static final Pattern CONTENT = Pattern.compile("内容\\s*[:：]\\s*([\\s\\S]+)");
    private static final Pattern QUOTED = Pattern.compile("[“\"]([^”\"]{2,80})[”\"]");
    private static final Pattern STATS_KEYWORD = Pattern.compile(
            "(?i)\\b(Java|MySQL|Redis|Agent|Embedding|RAG|Python|Spring)\\b");

    public AgentPlan plan(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        String text = message.trim();
        String normalized = text.toLowerCase(Locale.ROOT);

        if (isUsageQuery(normalized)) {
            return new AgentPlan("usage_stats", List.of(AgentAction.tool(
                    "usage_stats", statsArguments(text),
                    "用户询问知识库或问答用量，直接聚合真实数据库计数")));
        }

        boolean writeNote = containsAny(normalized, "笔记", "记下", "write_note");
        if (isBookQuery(normalized)) {
            String keyword = extractBookKeyword(text);
            // 只有明确要“查资料并写笔记”的多步目标才追加检索，普通书单不能多调工具。
            boolean knowledgeStep = writeNote
                    && containsAny(normalized, "资料", "知识库", "定位", "检索");
            List<AgentAction> actions = new ArrayList<>();
            actions.add(AgentAction.tool("book_search", Map.of("keyword", keyword),
                    "先按关键词获取真实书单，避免凭模型记忆编造图书"));
            if (knowledgeStep) {
                // 多步任务必须先用知识库定位主题资料，再做总结；只有书单时不能凭空写资料结论。
                actions.add(AgentAction.tool("knowledge_search",
                        Map.of("query", extractKnowledgeQuery(text), "topK", 10),
                        "围绕用户指定主题检索知识库，为总结提供可追溯依据"));
            }
            actions.add(AgentAction.summarize(knowledgeStep
                    ? "只依据知识库片段总结主题，模型失败时保留原始片段"
                    : "基于上一步书单生成可读总结，模型不可用时仍保留原始工具信息"));
            if (writeNote) {
                Map<String, Object> note = new LinkedHashMap<>();
                note.put("title", extractTitle(text));
                note.put("content", "");
                actions.add(AgentAction.tool("write_note", note, "把本次总结持久化到当前会话"));
            }
            return new AgentPlan(knowledgeStep ? "book_knowledge_note" : "book_list", actions);
        }

        if (writeNote) {
            Map<String, Object> note = new LinkedHashMap<>();
            note.put("title", extractTitle(text));
            note.put("content", extractNoteContent(text));
            return new AgentPlan("write_note", List.of(AgentAction.tool(
                    "write_note", note, "用户明确要求保存笔记，写入指定标题和内容")));
        }

        return new AgentPlan("knowledge_qa", List.of(
                // Agent 比单轮 QA 多取候选：后续只调用一次总结，候选过少会因改写措辞漏掉答案。
                AgentAction.tool("knowledge_search", Map.of("query", text, "topK", 10),
                        "先从知识库取得可引用的相关内容"),
                AgentAction.summarize("只依据检索片段组织最终回答，并保留降级答复能力")));
    }

    private static boolean isUsageQuery(String text) {
        if (text.contains("usage_stats") || text.contains("使用统计")
                || text.contains("调用次数") || text.contains("问答次数")
                || text.contains("平均延迟") || text.contains("token统计")) {
            return true;
        }
        boolean asksMetric = containsAny(text, "统计", "汇总", "计算", "占比", "多少", "几次");
        boolean knowledgeMetric = containsAny(text, "文档", "资料", "文本块", "知识块", "块数",
                "书单", "次数", "多少次", "数量", "比例", "平均", "最长", "token");
        return asksMetric && knowledgeMetric;
    }

    private static Map<String, Object> statsArguments(String text) {
        Matcher matcher = STATS_KEYWORD.matcher(text);
        if (matcher.find()) {
            // 关键词是可选的，用于精确回答“Java 出现几次”；全局计数不依赖它。
            return Map.of("keyword", matcher.group(1));
        }
        return Map.of();
    }

    private static boolean isBookQuery(String text) {
        boolean bookWord = containsAny(text, "书单", "图书", "书籍", "书本");
        boolean queryVerb = containsAny(text, "查", "找", "搜索", "推荐", "列出", "清单",
                "有哪些", "看看", "有没有", "显示");
        return bookWord || text.contains("book_search")
                || (queryVerb && text.contains("书"));
    }

    private static String extractKnowledgeQuery(String text) {
        Matcher quoted = QUOTED.matcher(text);
        if (quoted.find()) {
            return quoted.group(1).trim();
        }
        return extractBookKeyword(text);
    }

    private static String extractBookKeyword(String text) {
        Matcher quoted = QUOTED.matcher(text);
        if (quoted.find()) {
            return quoted.group(1).trim();
        }
        Matcher about = ABOUT_BOOKS.matcher(text);
        if (about.find()) {
            return about.group(1).trim();
        }
        Matcher before = BEFORE_BOOKS.matcher(text);
        if (before.find()) {
            String candidate = before.group(1).trim();
            if (candidate.length() <= 30
                    && !containsAny(candidate, "查询", "查找", "搜索", "请", "帮我", "列出", "有哪些")) {
                return candidate;
            }
        }
        String cleaned = text.replaceAll(
                        "(?:请|帮我|给我|为我|麻烦|帮忙|查一下|查询|查找|搜索|推荐|列出|找出|一下|相关|有关|"
                                + "所有|全部|当前|目前|完整|可读|可借阅|格式|主题|方面|学习|书单|图书|书籍|"
                                + "总结|并|然后|写笔记|保存|笔记|与|的|里)", " ")
                .replaceAll("[，。,.;；!！?？]", " ")
                .trim().replaceAll("\\s+", " ");
        return cleaned.isBlank() ? "热门" : cleaned;
    }

    private static String extractTitle(String text) {
        Matcher book = Pattern.compile("《([^》]{2,80})》").matcher(text);
        if (book.find()) {
            return book.group(1).trim();
        }
        Matcher matcher = TITLE.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return text.length() <= 30 ? text : text.substring(0, 30);
    }

    private static String extractNoteContent(String text) {
        Matcher matcher = CONTENT.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        String cleaned = text.replaceFirst("^.*?(?:写笔记|记下|保存笔记)\\s*[:：]?", "").trim();
        return cleaned.isBlank() ? text : cleaned;
    }

    private static boolean containsAny(String text, String... candidates) {
        for (String candidate : candidates) {
            if (text.contains(candidate)) {
                return true;
            }
        }
        return false;
    }
}
