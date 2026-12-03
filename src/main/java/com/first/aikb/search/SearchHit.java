package com.first.aikb.search;

public record SearchHit(
    Long chunkId,
    Long docId,
    String strategy,
    Integer seq,
    double score,
    String snippet
){
    public static SearchHit of(Long chunkId, Long docId, String strategy, Integer seq, double score,
                               String content) {
        return of(chunkId, docId, strategy, seq, score, content, null);
    }

    public static SearchHit of(Long chunkId, Long docId, String strategy, Integer seq, double score,
                               String content, String query) {
        String text = content == null ? "" : content;
        String snippet = excerpt(text, query);
        return new SearchHit(chunkId, docId, strategy, seq, score, snippet);
    }

    private static String excerpt(String text, String query) {
        int total = text.codePointCount(0, text.length());
        if (total <= 120) {
            return text;
        }
        String marker = null;
        int bodyStart = 0;
        if (text.startsWith("[PDF 第 ")) {
            int end = text.indexOf(']');
            if (end > 0) {
                marker = text.substring(0, end + 1);
                bodyStart = end + 1;
            }
        }
        int match = query == null || query.isBlank() ? -1
                : text.toLowerCase(java.util.Locale.ROOT).indexOf(query.strip().toLowerCase(java.util.Locale.ROOT));
        int start = match < 0 ? bodyStart : Math.max(bodyStart, match - (marker == null ? 35 : 8));
        int end = Math.min(text.length(), text.offsetByCodePoints(start,
                Math.min(120 - (marker == null ? 0 : marker.codePointCount(0, marker.length()) + 1),
                        text.codePointCount(start, text.length()))));
        if (match >= end && query != null) {
            start = Math.max(bodyStart, match);
            end = Math.min(text.length(), text.offsetByCodePoints(start,
                    Math.min(120 - (marker == null ? 0 : marker.codePointCount(0, marker.length()) + 1),
                            text.codePointCount(start, text.length()))));
        }
        String excerpt = (start > bodyStart ? "…" : "") + text.substring(start, end)
                + (end < text.length() ? "…" : "");
        return marker == null ? excerpt : marker + " " + excerpt;
    }
}
