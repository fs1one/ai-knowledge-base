package com.first.aikb.qa;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.first.aikb.entity.QaLog;
import com.first.aikb.mapper.QaLogMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 问答反馈闭环：收集评价 → 归因 → 汇总。
 * <p>
 * 归因是这个类存在的理由。只说"这条答错了"没法改进，必须区分：
 * <ul>
 *   <li>{@code RETRIEVAL_EMPTY} —— 检索结果为空，语料里根本没有，该补语料；</li>
 *   <li>{@code RETRIEVAL_MISS} —— 召回了一批但不是正确那块，该调分块或嵌入；</li>
 *   <li>{@code RANKING_LOW} —— 正确块召回了但没排第一，该加 rerank；</li>
 *   <li>{@code GENERATION_ERROR} —— 正确块排第一还答错，该改 prompt 或换模型。</li>
 * </ul>
 * 四种原因对应四种完全不同的修法，混在一起就只能靠猜。
 */
@Service
public class QaFeedbackService {
    /** 归因类型，顺序即严重程度（越靠前越基础）。 */
    public enum Attribution {
        RETRIEVAL_EMPTY,
        RETRIEVAL_MISS,
        RANKING_LOW,
        GENERATION_ERROR,
        UNKNOWN
    }

    private final QaLogMapper mapper;

    public QaFeedbackService(QaLogMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 记录一条反馈并归因。
     *
     * @param logId          问答日志 id
     * @param helpful        true = 有用
     * @param correctChunkId 用户指认的正确答案来源块，可为空（为空则归因 UNKNOWN，进待人工池）
     * @param note           备注
     */
    @Transactional
    public Map<String, Object> record(long logId, boolean helpful, Long correctChunkId, String note) {
        QaLog log = mapper.selectById(logId);
        if (log == null) {
            throw new IllegalArgumentException("问答记录不存在：" + logId);
        }
        Attribution attribution = helpful ? null : attribute(log, correctChunkId);

        QaLog update = new QaLog();
        update.setId(logId);
        update.setFeedback((byte) (helpful ? 1 : -1));
        update.setCorrectChunkId(correctChunkId);
        update.setAttribution(attribution == null ? null : attribution.name());
        update.setFeedbackNote(trim(note));
        mapper.updateById(update);

        var result = new LinkedHashMap<String, Object>();
        result.put("logId", logId);
        result.put("helpful", helpful);
        result.put("attribution", attribution == null ? null : attribution.name());
        result.put("hint", hint(attribution));
        return result;
    }

    /** 归因核心：只看「正确块有没有召回、排第几」。 */
    private Attribution attribute(QaLog log, Long correctChunkId) {
        List<Long> cited = parseIds(log.getCitedChunkIds());
        if (correctChunkId == null || correctChunkId <= 0) {
            // 用户没指认来源，只能标记待人工复核
            return cited.isEmpty() ? Attribution.RETRIEVAL_EMPTY : Attribution.UNKNOWN;
        }
        if (cited.isEmpty()) {
            return Attribution.RETRIEVAL_EMPTY;
        }
        int rank = cited.indexOf(correctChunkId);
        if (rank < 0) {
            return Attribution.RETRIEVAL_MISS;
        }
        return rank == 0 ? Attribution.GENERATION_ERROR : Attribution.RANKING_LOW;
    }

    private static String hint(Attribution attribution) {
        if (attribution == null) {
            return null;
        }
        return switch (attribution) {
            case RETRIEVAL_EMPTY -> "语料里可能没有这条信息：检查是否需要补充文档";
            case RETRIEVAL_MISS -> "召回了错误内容：检查分块粒度与嵌入模型";
            case RANKING_LOW -> "正确内容召回了但排名靠后：加 rerank 或调整融合权重";
            case GENERATION_ERROR -> "正确内容排第一仍答错：检查 prompt、拒答阈值与模型能力";
            case UNKNOWN -> "未指明正确来源：进人工复核队列";
        };
    }

    private static List<Long> parseIds(String raw) {
        var ids = new ArrayList<Long>();
        if (raw == null || raw.isBlank()) {
            return ids;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                ids.add(Long.parseLong(trimmed));
            } catch (NumberFormatException ignored) {
                // 历史脏数据跳过，不影响归因
            }
        }
        return ids;
    }

    private static String trim(String note) {
        if (note == null) {
            return null;
        }
        String value = note.strip();
        if (value.isEmpty()) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    /** 归因分布：哪一类失败最多，决定下一轮先修什么。 */
    public Map<String, Object> attributionSummary(int days) {
        int window = Math.max(1, Math.min(days, 365));
        List<Map<String, Object>> rows = mapper.attributionCounts(window);
        long total = rows.stream().mapToLong(r -> ((Number) r.get("c")).longValue()).sum();
        var byAttribution = new LinkedHashMap<String, Object>();
        for (Map<String, Object> row : rows) {
            byAttribution.put(String.valueOf(row.get("attribution")), row.get("c"));
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("windowDays", window);
        result.put("negativeTotal", total);
        result.put("byAttribution", byAttribution);
        result.put("topQuestions", mapper.topNegativeQuestions(window));
        return result;
    }
}
