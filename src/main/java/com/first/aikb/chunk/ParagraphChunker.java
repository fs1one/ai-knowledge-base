package com.first.aikb.chunk;

import java.util.ArrayList;
import java.util.List;

public final class ParagraphChunker {

    private ParagraphChunker() {
    }

    public static List<String> split(String text, int size, int overlap){
        if(size <= 0){
            throw new IllegalArgumentException("chunk 大小必须为正数：" + size);
        }
        if(overlap < 0 || overlap >= size){
            throw new IllegalArgumentException("overlap 必须 >= 0 且小于 size：" + overlap);
        }

        List<String> pieces = new ArrayList<>();
        if(text == null || text.isBlank()){
            return pieces;
        }

        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        List<String> paragraphs = toParagraphs(normalized);

        StringBuilder buffer = new StringBuilder();
        String activePdfMarker = null;
        for(String rawPara : paragraphs){
            String para = rawPara;
            if (para.startsWith("[PDF 第 ")) {
                flush(buffer, pieces);
                int pageMarkerEnd = para.indexOf(']');
                if (pageMarkerEnd > 0) {
                    activePdfMarker = para.substring(0, pageMarkerEnd + 1);
                    para = para.substring(pageMarkerEnd + 1).strip();
                    if (para.isEmpty()) {
                        continue;
                    }
                }
            }

            int prefixLength = activePdfMarker == null ? 0 : cpLen(activePdfMarker) + 1;
            int paraLen = cpLen(para);
            int available = size - prefixLength;

            if(paraLen > available){
                flush(buffer, pieces);
                int chunkSize = Math.max(1, available);
                int chunkOverlap = Math.min(overlap, chunkSize - 1);
                for (String piece : FixedSizeChunker.split(para, chunkSize, chunkOverlap)) {
                    pieces.add(activePdfMarker == null ? piece : activePdfMarker + " " + piece);
                }
                continue;
            }

            int addedLength = paraLen + (buffer.length() == 0 ? prefixLength : 2);
            if(buffer.length() > 0 && cpLen(buffer.toString()) + addedLength > size) {
                flush(buffer, pieces);
            }
            if(buffer.length() == 0 && activePdfMarker != null) {
                buffer.append(activePdfMarker).append(' ');
            } else if(buffer.length() > 0) {
                buffer.append("\n\n");
            }
            buffer.append(para);
        }
        flush(buffer, pieces);
        return pieces;
    }

    private static List<String> toParagraphs(String text){
        List<String> parts = splitAndTrim(text, "\n\\s*\n");
        if(parts.size() <= 1){
            parts = splitAndTrim(text, "\n");
        }
        return parts;
    }

    private static List<String> splitAndTrim(String text, String regex){
        List<String> out = new ArrayList<>();
        for(String s: text.split(regex)){
            String t = s.strip();
            if(!t.isEmpty()){
                out.add(t);
            }
        }
        return out;
    }

    private static void flush(StringBuilder buffer, List<String> pieces){
        if(buffer.length() > 0){
            pieces.add(buffer.toString());
            buffer.setLength(0);
        }
    }

    private static int cpLen(String s){
        return s.codePointCount(0, s.length());
    }
}


