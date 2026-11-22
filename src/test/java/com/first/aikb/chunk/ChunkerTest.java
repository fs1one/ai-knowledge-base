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
