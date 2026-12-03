package com.first.aikb.chunk;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkerTest {

    @Test
    void fixedChunkerCountsUnicodeCodePointsAndKeepsOverlap() {
        List<String> result = FixedSizeChunker.split("A😀BCD", 3, 1);
        assertEquals(List.of("A😀B", "BCD"), result);
    }

    @Test
    void paragraphChunkerCombinesSmallParagraphsWithoutOverlap() {
        List<String> result = ParagraphChunker.split("第一段\n\n第二段\n\n第三段", 8, 2);
        assertEquals(2, result.size());
        assertEquals("第一段\n\n第二段", result.get(0));
        assertEquals("第三段", result.get(1));
    }

    @Test
    void paragraphChunkerKeepsPdfPagesInSeparateChunksForPreciseSources() {
        List<String> result = ParagraphChunker.split(
                "[PDF 第 1 页]\n\n课程目标：掌握基础知识。\n\n[PDF 第 2 页]\n\n考核方式：期末考试。", 400, 100);
        assertEquals(2, result.size());
        assertTrue(result.get(0).contains("[PDF 第 1 页]"));
        assertTrue(!result.get(0).contains("[PDF 第 2 页]"));
        assertTrue(result.get(1).contains("[PDF 第 2 页]"));
    }

    @Test
    void longPdfPagesRepeatPageMarkerAcrossEverySplit() {
        String body = "assessmentmethod ".repeat(80);
        List<String> result = ParagraphChunker.split("[PDF 第 9 页]\n\n" + body, 120, 20);
        assertTrue(result.size() > 1);
        assertTrue(result.stream().allMatch(piece -> piece.startsWith("[PDF 第 9 页] ")));
        assertTrue(result.stream().allMatch(piece -> piece.codePointCount(0, piece.length()) <= 120));
    }

    @Test
    void paragraphChunkerFallsBackForOversizedParagraph() {
        List<String> result = ParagraphChunker.split("abcdefgh", 3, 1);
        assertEquals(List.of("abc", "cde", "efg", "gh"), result);
    }

    @Test
    void invalidOverlapFailsFast() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> FixedSizeChunker.split("text", 3, 3));
        assertTrue(error.getMessage().contains("overlap"));
    }
}
