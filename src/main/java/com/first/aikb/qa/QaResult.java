package com.first.aikb.qa;

import java.util.List;

public record QaResult(
        String answer,
        List<Source> sources,
        long elapsedMs,
        boolean refused,
        String rawAnswer,
        int tokenIn,
        int tokenOut,
        boolean estimatedUsage
) {
    public QaResult {
        sources = sources == null ? List.of() : List.copyOf(sources);
        rawAnswer = rawAnswer == null ? "" : rawAnswer;
    }

    /** 兼容 Day8 的三参数调用，旧测试和外部代码无需跟着改。 */
    public QaResult(String answer, List<Source> sources, long elapsedMs) {
        this(answer, sources, elapsedMs, QaService.REFUSE.equals(answer), "", 0, 0, true);
    }

    public record Source(
            int index,
            Long chunkId,
            Long docId,
            double score,
            String content,
            String documentName
    ) {
        public Source(int index, Long chunkId, Long docId, double score, String content) {
            this(index, chunkId, docId, score, content, "文档 " + docId);
        }
    }
}
