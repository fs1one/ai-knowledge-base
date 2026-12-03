package com.first.aikb.chunk;

import java.util.ArrayList;
import java.util.List;

/**
 * 句子级切分：每个句子一个块。
 * <p>
 * 对应 LlamaIndex 的 SentenceWindow 思路的一半——<b>检索粒度细到句子</b>，匹配更准；
 * 另一半（命中后扩展前后窗口）在检索层做，因为窗口是"读时决定"的，不该固化进索引。
 * <p>
 * 段落切成 400 字是折中：块大了匹配不准，块小了上下文不够。句子切分把两件事分开：
 * 用句子匹配，用窗口补上下文。
 */
public final class SentenceChunker {
    /** 短于这个长度的句子不单独成块，避免"可以。""如下。"这类碎片占满索引。 */
    private static final int MIN_SENTENCE_CHARS = 8;
    /** 单句上限，超长的按逗号再切，防止整段没有句号时退化成一个巨型块。 */
    private static final int MAX_SENTENCE_CHARS = 240;

    private SentenceChunker() {
    }

    public static List<String> split(String text) {
        List<String> sentences = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return sentences;
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            current.append(c);
            if (isSentenceEnd(c)) {
                flush(current, sentences);
            }
        }
        flush(current, sentences);
        return sentences;
    }

    private static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；'
                || c == '.' || c == '!' || c == '?' || c == ';' || c == '\n';
    }

    private static void flush(StringBuilder buffer, List<String> out) {
        String sentence = buffer.toString().strip();
        buffer.setLength(0);
        if (sentence.isEmpty()) {
            return;
        }
        // 过短的句子并入上一块，避免碎片
        if (sentence.length() < MIN_SENTENCE_CHARS && !out.isEmpty()) {
            out.set(out.size() - 1, out.get(out.size() - 1) + sentence);
            return;
        }
        if (sentence.length() > MAX_SENTENCE_CHARS) {
            for (String piece : splitLong(sentence)) {
                out.add(piece);
            }
            return;
        }
        out.add(sentence);
    }

    /** 没有句号的超长段落按逗号切，尽量保证每块不超过上限。 */
    private static List<String> splitLong(String sentence) {
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (char c : sentence.toCharArray()) {
            current.append(c);
            if (current.length() >= MAX_SENTENCE_CHARS && (c == '，' || c == ',' || c == '、' || c == ' ')) {
                pieces.add(current.toString().strip());
                current.setLength(0);
            }
        }
        if (!current.isEmpty()) {
            pieces.add(current.toString().strip());
        }
        return pieces;
    }
}
