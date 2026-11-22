package com.first.aikb.agent;

import com.first.aikb.entity.QaLog;
import com.first.aikb.mapper.QaLogMapper;
import com.first.aikb.qa.LlmClient;
import com.first.aikb.qa.QaResult;
import com.first.aikb.qa.QaService;
import com.first.aikb.search.SearchHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ReAct 风格执行器：逐步执行 reasoning/action/observation，最多四步，并把工具事实传给总结与笔记。
 */
@Service
public class AgentService {

    public static final String COST_BASIS_ESTIMATED =
            "部分模型响应缺少 usage，已按约 2 个 Unicode 码点/token 降级估算；本地模型 estimatedCost 固定为 0";
    public static final String COST_BASIS_EXACT =
            "token 来自模型服务 usage；本地模型 estimatedCost 固定为 0，不代表服务器与运维成本为 0";

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);

    private final AgentPlanner planner;
    private final ToolExecutor toolExecutor;
    private final AgentMemory memory;
    private final LlmClient llmClient;
    private final QaService qaService;
    private final QaLogMapper qaLogMapper;
    private final ObjectMapper objectMapper;
    private final int maxSteps;
    private final int maxTokens;

    public AgentService(AgentPlanner planner, ToolExecutor toolExecutor, AgentMemory memory,
                        LlmClient llmClient, QaService qaService, QaLogMapper qaLogMapper,
                        ObjectMapper objectMapper,
                        @Value("${app.agent.max-steps:4}") int maxSteps,
                        @Value("${app.agent.max-tokens:512}") int maxTokens) {
        this.planner = planner;
        this.toolExecutor = toolExecutor;
        this.memory = memory;
        this.llmClient = llmClient;
        this.qaService = qaService;
        this.qaLogMapper = qaLogMapper;
        this.objectMapper = objectMapper;
        this.maxSteps = Math.min(4, Math.max(1, maxSteps));
        this.maxTokens = Math.max(1, maxTokens);
    }

    public AgentResponse chat(AgentChatRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        long started = System.nanoTime();
        String sessionId = request.sessionId() == null || request.sessionId().isBlank()
                ? UUID.randomUUID().toString() : request.sessionId().trim();
        if (sessionId.length() > 64) {
            throw new IllegalArgumentException("sessionId 最多 64 个字符");
        }
        String message = request.message().trim();
        if (message.codePointCount(0, message.length()) > 1000) {
            throw new IllegalArgumentException("message 最多 1000 个字符");
        }
        AgentPlan plan = planner.plan(message);
        memory.append(sessionId, "user", message);

        List<AgentStep> steps = new ArrayList<>();
        ToolResult lastToolResult = null;
        String currentText = "";
        String terminalError = null;
        boolean noteSaved = false;
        boolean estimatedUsage = false;
        boolean delegatedToQa = false;

        int actionLimit = Math.min(maxSteps, plan.actions().size());
        for (int i = 0; i < actionLimit; i++) {
            AgentAction plannedAction = plan.actions().get(i);
            long stepStarted = System.nanoTime();
            if ("tool".equals(plannedAction.type())) {
                Map<String, Object> arguments = new LinkedHashMap<>(plannedAction.arguments());
                if ("write_note".equals(plannedAction.toolName())) {
                    arguments.put("sessionId", sessionId);
                    Object content = arguments.get("content");
                    if ((content == null || content.toString().isBlank()) && !currentText.isBlank()) {
                        arguments.put("content", currentText);
                    }
                }
                ToolResult result;
                if (request.simulateToolFailure() != null
                        && request.simulateToolFailure().equals(plannedAction.toolName())) {
                    result = ToolResult.failure(plannedAction.toolName(), "评测注入故障", 0, 0);
                } else {
                    result = toolExecutor.execute(plannedAction.toolName(), arguments);
                }
                steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), plannedAction.toolName(),
                        result, elapsedMs(stepStarted), result.success(), 0, 0, 0));
                if (!result.success()) {
                    terminalError = "工具 " + plannedAction.toolName() + " 执行失败：" + result.error();
                    break;
                }
                lastToolResult = result;
                noteSaved = "write_note".equals(result.toolName());
            } else if ("summarize".equals(plannedAction.type())) {
                if (lastToolResult == null || !lastToolResult.success()) {
                    terminalError = "总结缺少可用的工具结果";
                    break;
                }
                if ("knowledge_search".equals(lastToolResult.toolName())
                        && lastToolResult.data() instanceof List<?> hits && hits.isEmpty()) {
                    currentText = QaService.REFUSE;
                    steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), "summarize",
                            currentText, elapsedMs(stepStarted), true, 0, 0, 0));
                    continue;
                }

                if ("book_search".equals(lastToolResult.toolName())) {
                    // 书单是结构化结果，确定性格式化比让 1.5B 随机总结稳定，也避免误报“无资料”。
                    currentText = formatBooks(lastToolResult.data());
                    steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), "summarize",
                            currentText, elapsedMs(stepStarted), true, 0, 0, 0));
                    continue;
                }
                if ("knowledge_search".equals(lastToolResult.toolName())) {
                    // 知识答案统一走 QA 的两阶段链路；Agent 只负责选工具、串联和记录轨迹。
                    try {
                        QaResult grounded = qaService.ask(message);
                        currentText = grounded.answer();
                        delegatedToQa = true;
                        estimatedUsage |= grounded.estimatedUsage();
                        steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), "summarize",
                                currentText, elapsedMs(stepStarted), true, grounded.tokenIn(),
                                grounded.tokenOut(), 0));
                        continue;
                    } catch (RuntimeException e) {
                        log.warn("Agent 知识问答降级到工具原文：{}", e.getMessage());
                    }
                }
                int estimatedIn = estimateTokens(buildSummaryPrompt(message, sessionId, lastToolResult, false));
                try {
                    LlmClient.LlmResponse response = llmClient.chatWithUsage(
                            buildSummaryPrompt(message, sessionId, lastToolResult, false), maxTokens);
                    String summary = response.content();
                    if (summary == null || summary.isBlank()) {
                        throw new IllegalStateException("本地模型未返回有效总结");
                    }
                    // 与 QA 共用拒答归一：工具命中不等于资料足够，不能把同义拒答当答案。
                    currentText = QaService.normalizeRefusal(summary.trim());
                    int stepTokenIn = response.promptTokens();
                    int stepTokenOut = response.completionTokens();
                    estimatedUsage |= response.estimatedUsage();

                    if (QaService.REFUSE.equals(currentText)
                            && "knowledge_search".equals(lastToolResult.toolName())) {
                        LlmClient.LlmResponse judge = llmClient.chatWithUsage(
                                buildAgentSufficiencyPrompt(message, lastToolResult), 8);
                        stepTokenIn += judge.promptTokens();
                        stepTokenOut += judge.completionTokens();
                        estimatedUsage |= judge.estimatedUsage();
                        if (QaService.isSufficient(judge.content())) {
                            LlmClient.LlmResponse retry = llmClient.chatWithUsage(
                                    buildSummaryPrompt(message, sessionId, lastToolResult, true), maxTokens);
                            stepTokenIn += retry.promptTokens();
                            stepTokenOut += retry.completionTokens();
                            estimatedUsage |= retry.estimatedUsage();
                            currentText = QaService.normalizeRefusal(retry.content());
                            log.info("Agent 拒答恢复：充分性=能，重试后 refused={}",
                                    QaService.REFUSE.equals(currentText));
                        }
                    }
                    steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), "summarize",
                            currentText, elapsedMs(stepStarted), true, stepTokenIn, stepTokenOut, 0));
                } catch (RuntimeException e) {
                    currentText = fallback(lastToolResult);
                    estimatedUsage = true;
                    int tokenOut = estimateTokens(currentText);
                    String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    steps.add(new AgentStep(steps.size() + 1, plannedAction.reasoning(), "summarize",
                            Map.of("error", error, "fallback", currentText), elapsedMs(stepStarted),
                            false, estimatedIn, tokenOut, 0));
                }
            }
        }

        String answer;
        if (terminalError != null) {
            answer = terminalError + "。请检查依赖服务或稍后重试。";
        } else if ("usage_stats".equals(plan.intent()) && lastToolResult != null) {
            answer = formatUsage(lastToolResult.data());
        } else if (noteSaved) {
            answer = "笔记已保存" + noteIdSuffix(lastToolResult) + "。\n\n" + currentText;
        } else if (!currentText.isBlank()) {
            answer = currentText;
        } else {
            answer = lastToolResult == null ? "没有生成可返回的结果" : fallback(lastToolResult);
        }

        int tokenIn = steps.stream().mapToInt(AgentStep::tokenIn).sum();
        int tokenOut = steps.stream().mapToInt(AgentStep::tokenOut).sum();
        long totalLatency = elapsedMs(started);
        memory.append(sessionId, "assistant", answer);
        if (!delegatedToQa) {
            // QA 已写审计日志；再写一条会把同一批 token 和延迟重复计入统计。
            persistLog(message, answer, steps, totalLatency, tokenIn, tokenOut);
        }
        return new AgentResponse(sessionId, plan.intent(), answer, List.copyOf(steps), totalLatency,
                tokenIn, tokenOut, 0, estimatedUsage ? COST_BASIS_ESTIMATED : COST_BASIS_EXACT);
    }

    private String buildSummaryPrompt(String message, String sessionId, ToolResult toolResult,
                                      boolean confirmedSufficient) {
        StringBuilder prompt = new StringBuilder(2048);
        prompt.append("请只依据工具结果完成用户目标，不得补充工具结果之外的事实。\n")
                .append("用户目标：").append(message).append("\n");
        List<MemoryEntry> history = memory.recent(sessionId);
        int from = Math.max(0, history.size() - 6);
        if (from < history.size()) {
            prompt.append("近期对话：\n");
            for (MemoryEntry entry : history.subList(from, history.size())) {
                prompt.append(entry.role()).append("：").append(abbreviate(entry.content(), 500)).append('\n');
            }
        }
        prompt.append("工具 ").append(toolResult.toolName()).append(" 返回：\n")
                .append(abbreviate(toJson(toolResult.data()), 6000))
                .append("\n请直接给出简洁、可读的中文结果。\n");
        if (confirmedSufficient) {
            prompt.append("已确认工具结果包含回答所需信息，必须作答，禁止输出拒答话术。");
        } else {
            prompt.append("如果工具结果不足以完成用户目标，只输出：").append(QaService.REFUSE);
        }
        return prompt.toString();
    }

    private String buildAgentSufficiencyPrompt(String message, ToolResult toolResult) {
        return "判断工具结果是否足以完成用户目标。只输出“能”或“不能”，不要解释。\n"
                + "用户目标：" + message + "\n工具结果：\n"
                + abbreviate(toJson(toolResult.data()), 6000)
                + "\n判断：";
    }

    private String fallback(ToolResult result) {
        if ("knowledge_search".equals(result.toolName()) && result.data() instanceof List<?> hits) {
            if (hits.isEmpty()) {
                return QaService.REFUSE;
            }
            StringBuilder text = new StringBuilder("模型总结暂不可用，以下为知识库检索结果：");
            for (Object item : hits) {
                if (item instanceof SearchHit hit) {
                    text.append("\n- [chunk ").append(hit.chunkId()).append("] ").append(hit.snippet());
                } else if (item instanceof Map<?, ?> hit) {
                    text.append("\n- [chunk ").append(hit.get("chunkId")).append("] ")
                            .append(hit.get("content"));
                }
            }
            return text.toString();
        }
        return "模型总结暂不可用，以下为工具原始结果：\n" + toJson(result.data());
    }

    private static String formatBooks(Object data) {
        if (!(data instanceof Map<?, ?> result)) {
            return "书单查询结果：" + String.valueOf(data);
        }
        Object value = result.get("books");
        if (!(value instanceof List<?> books) || books.isEmpty()) {
            return "书单中没有找到匹配的书籍。";
        }
        StringBuilder text = new StringBuilder("共找到 ").append(books.size()).append(" 本书：");
        for (Object item : books) {
            if (!(item instanceof Map<?, ?> book)) {
                continue;
            }
            text.append("\n- 《").append(book.get("bookName")).append("》");
            if (book.get("author") != null) {
                text.append("，作者：").append(book.get("author"));
            }
            if (book.get("status") != null) {
                text.append("，状态：").append(book.get("status"));
            }
        }
        return text.toString();
    }

    private static String formatUsage(Object data) {
        if (!(data instanceof Map<?, ?> stats)) {
            return "使用统计：" + String.valueOf(data);
        }
        StringBuilder text = new StringBuilder()
                .append("知识库当前有 ").append(stats.get("docCount")).append(" 篇文档、")
                .append(stats.get("chunkCount")).append(" 个文本块（fixed ")
                .append(stats.get("fixedChunks")).append("，paragraph ")
                .append(stats.get("paragraphChunks")).append("）；平均每篇 ")
                .append(stats.get("avgChunksPerDoc")).append(" 块，最多 ")
                .append(stats.get("maxChunksPerDoc")).append(" 块。")
                .append("累计问答 ").append(stats.get("queryCount")).append(" 次，平均延迟 ")
                .append(stats.get("avgLatencyMs")).append(" ms；累计输入 token ")
                .append(stats.get("totalTokenIn")).append("，累计输出 token ")
                .append(stats.get("totalTokenOut")).append("。");
        if (stats.get("keyword") != null) {
            text.append("关键词“").append(stats.get("keyword")).append("”出现 ")
                    .append(stats.get("keywordOccurrences")).append(" 次，覆盖 ")
                    .append(stats.get("keywordChunks")).append(" 个文本块。");
        }
        return text.append("token 为日志累计值；优先来自模型 usage，缺失时才是降级估算。").toString();
    }

    private static String noteIdSuffix(ToolResult result) {
        if (result.data() instanceof Map<?, ?> data && data.get("noteId") != null) {
            return "（ID: " + data.get("noteId") + "）";
        }
        return "";
    }

    private void persistLog(String question, String answer, List<AgentStep> steps,
                            long totalLatency, int tokenIn, int tokenOut) {
        try {
            QaLog entry = new QaLog();
            entry.setUserId(1L);
            entry.setQuestion(question);
            entry.setAnswer(answer);
            entry.setCitedChunkIds(citedChunkIds(steps));
            entry.setLatencyMs((int) Math.min(Integer.MAX_VALUE, totalLatency));
            entry.setTokenIn(tokenIn);
            entry.setTokenOut(tokenOut);
            entry.setCreatedAt(LocalDateTime.now());
            qaLogMapper.insert(entry);
        } catch (RuntimeException e) {
            // 审计落库失败会明确告警，但不把已经完成的工具结果和回答丢弃。
            log.warn("Agent 问答日志落库失败：{}", e.getMessage());
        }
    }

    private static String citedChunkIds(List<AgentStep> steps) {
        List<String> ids = new ArrayList<>();
        for (AgentStep step : steps) {
            if (step.observation() instanceof ToolResult result && result.success()
                    && "knowledge_search".equals(result.toolName()) && result.data() instanceof List<?> hits) {
                for (Object item : hits) {
                    if (item instanceof SearchHit hit && hit.chunkId() != null) {
                        ids.add(hit.chunkId().toString());
                    } else if (item instanceof Map<?, ?> hit && hit.get("chunkId") != null) {
                        ids.add(hit.get("chunkId").toString());
                    }
                }
            }
        }
        return String.join(",", ids);
    }

    static int estimateTokens(String text) {
        // 与 LlmClient 的降级口径一致，避免同一项目出现两套无法对比的 token 数。
        return LlmClient.estimateTokens(text);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            return String.valueOf(value);
        }
    }

    private static String abbreviate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "…";
    }

    private static long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
