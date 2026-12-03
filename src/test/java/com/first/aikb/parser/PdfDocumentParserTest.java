package com.first.aikb.parser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PdfDocumentParserTest {
    private final PdfDocumentParser parser = new PdfDocumentParser();

    @Test
    void extractsTextAndKeepsPageBoundariesForCitations() throws Exception {
        Path file = Files.createTempFile("pdf-parser-", ".pdf");
        try {
            try (PDDocument document = new PDDocument()) {
                addTextPage(document, "ASSESSMENT METHOD: final exam 70 percent");
                addTextPage(document, "ASSESSMENT METHOD: course work 30 percent");
                document.save(file.toFile());
            }

            String text = parser.parse(file);

            assertTrue(text.contains("[PDF 第 1 页]"));
            assertTrue(text.contains("[PDF 第 2 页]"));
            assertTrue(text.indexOf("final exam") < text.indexOf("[PDF 第 2 页]"));
            assertTrue(text.indexOf("[PDF 第 2 页]") < text.indexOf("course work"));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void reportsSupportOnlyForPdfAndDoesNotPretendToOcrScannedPages() throws Exception {
        assertTrue(parser.supports("pdf"));
        assertTrue(parser.supports("PDF"));
        assertFalse(parser.supports("txt"));
        Path file = Files.createTempFile("pdf-empty-page-", ".pdf");
        try {
            try (PDDocument document = new PDDocument()) {
                document.addPage(new PDPage());
                document.save(file.toFile());
            }
            assertEquals("", parser.parse(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void extractsTheOfficialHnist2024ComputerSciencePlanAndItsPrintedPages() throws Exception {
        Path syllabus = Path.of("docs", "policy-lookup", "湖南理工大学本科专业培养方案-2024.pdf")
                .toAbsolutePath();
        assertTrue(Files.isRegularFile(syllabus), "the official demo syllabus must ship with the repository");

        String text = parser.parse(syllabus);

        assertTrue(text.contains("计算机科学与技术"));
        assertTrue(text.contains("[PDF 第 74 页]"), "major overview source must retain its original PDF page");
        assertTrue(text.contains("[PDF 第 82 页]"), "course-table source must retain its original PDF page");
        assertTrue(text.contains("4124G1012 数据结构"), "the official computer-science course row must be searchable");
    }

    private static void addTextPage(PDDocument document, String text) throws Exception {
        PDPage page = new PDPage();
        document.addPage(page);
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
            stream.newLineAtOffset(50, 700);
            stream.showText(text);
            stream.endText();
        }
    }
}
