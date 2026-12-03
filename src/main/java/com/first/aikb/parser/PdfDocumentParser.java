package com.first.aikb.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;

/** Extracts searchable PDF text and keeps source page numbers for answer verification. */
@Component
public class PdfDocumentParser implements DocumentParser {
    @Override
    public boolean supports(String suffix) {
        return "pdf".equalsIgnoreCase(suffix);
    }

    @Override
    public String parse(Path file) throws IOException {
        try (PDDocument document = Loader.loadPDF(file.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document).strip();
                if (!pageText.isEmpty()) {
                    text.append("\n\n[PDF 第 ").append(page).append(" 页]\n")
                            .append(pageText);
                }
            }
            return text.toString().strip();
        }
    }
}
