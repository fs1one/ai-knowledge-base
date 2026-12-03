package com.first.aikb.service;

import com.first.aikb.entity.Chunk;
import com.first.aikb.entity.Doc;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface DocService {
    Long upload(MultipartFile file);

    ReplacementResult replace(Long docId, MultipartFile file, String strategy);

    record ReplacementResult(Long docId, int chunkCount, boolean needsRebuild) {}

    int parse(Long docId, String strategy);

    List<Doc> list();

    List<Chunk> chunks(Long docId, String strategy);

    void delete(Long docId);
}
