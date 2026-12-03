package com.first.aikb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.first.aikb.chunk.ChunkWriter;
import com.first.aikb.chunk.FixedSizeChunker;
import com.first.aikb.chunk.ParagraphChunker;
import com.first.aikb.chunk.SentenceChunker;
import com.first.aikb.entity.Chunk;
import com.first.aikb.entity.Doc;
import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.mapper.DocMapper;
import com.first.aikb.parser.DocumentParser;
import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.ElasticsearchService;
import com.first.aikb.search.KnowledgeBaseLock;
import com.first.aikb.service.DocService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DocServiceImpl implements DocService {
    private static final Logger log = LoggerFactory.getLogger(DocServiceImpl.class);
    private static final Set<String> ALLOWED = Set.of("md", "txt", "pdf");
    private static final Set<String> STRATEGIES = Set.of("fixed", "paragraph", "sentence");
    private static final int CHUNK_SIZE = 400;
    private static final int CHUNK_OVERLAP = 100;

    private final DocMapper docMapper;
    private final ChunkMapper chunkMapper;
    private final ChunkWriter chunkWriter;
    private final List<DocumentParser> parsers;
    private final ChunkIndex chunkIndex;
    private final ElasticsearchService elasticsearchService;
    private final com.first.aikb.search.IndexService indexService;
    private final KnowledgeBaseLock knowledgeBaseLock;
    private final TransactionTemplate transactions;

    @Value("${app.upload-dir}")
    private String uploadDir;

    @Override
    public Long upload(MultipartFile file) {
        SavedFile saved = save(file);
        try {
            return knowledgeBaseLock.write(() -> transactions.execute(status -> {
                Doc doc = new Doc();
                doc.setUserId(1L); // 当前单用户；不能将客户端传入的 userId 当作授权依据。
                doc.setName(saved.name());
                doc.setStoredName(saved.storedName());
                doc.setSize(saved.size());
                doc.setStrategy("paragraph");
                doc.setChunkCount(0);
                doc.setStatus(0);
                docMapper.insert(doc);
                return doc.getId();
            }));
        } catch (RuntimeException e) {
            removeFile(saved.storedName());
            throw e;
        }
    }

    @Override
    public ReplacementResult replace(Long docId, MultipartFile file, String strategy) {
        String mode = normalizeStrategy(strategy);
        return knowledgeBaseLock.write(() -> {
            Doc old = requireDocument(docId);
            SavedFile saved = save(file);
            List<String> pieces;
            try {
                // 准备失败时不改元数据、不删块、不驱逐旧索引，旧资料仍可使用。
                pieces = split(saved.name(), resolveFile(saved.storedName()), mode);
                Doc replacement = new Doc();
                replacement.setId(docId);
                replacement.setName(saved.name());
                replacement.setStoredName(saved.storedName());
                replacement.setSize(saved.size());
                transactions.executeWithoutResult(status -> chunkWriter.replaceDocument(replacement, mode, pieces));
            } catch (RuntimeException e) {
                removeFile(saved.storedName());
                throw e;
            }
            // execute 返回时事务已提交；写锁仍持有，其他检索/重建看不到中间状态。
            invalidate(docId);
            removeFile(old.getStoredName());
            return new ReplacementResult(docId, pieces.size(), true);
        });
    }

    @Override
    public int parse(Long docId, String strategy) {
        String mode = normalizeStrategy(strategy);
        return knowledgeBaseLock.write(() -> {
            Doc doc = requireDocument(docId);
            List<String> pieces;
            try {
                pieces = split(doc.getName(), resolveFile(doc.getStoredName()), mode);
                transactions.executeWithoutResult(status -> chunkWriter.replaceAll(docId, mode, pieces));
            } catch (RuntimeException e) {
                // 重解析失败保留已发布版本的状态；首次解析失败才记为失败。
                if (!Integer.valueOf(2).equals(doc.getStatus())) {
                    docMapper.update(null, new LambdaUpdateWrapper<Doc>()
                            .eq(Doc::getId, docId).set(Doc::getStatus, 3));
                }
                throw e;
            }
            invalidate(docId);
            // 解析完立刻增量索引这一个文档，不必再手动 rebuild 全量
            indexService.indexDocument(docId, mode);
            return pieces.size();
        });
    }

    @Override
    public List<Doc> list() {
        return knowledgeBaseLock.read(() -> docMapper.selectList(
                new LambdaQueryWrapper<Doc>().orderByDesc(Doc::getId)));
    }

    @Override
    public List<Chunk> chunks(Long docId, String strategy) {
        return knowledgeBaseLock.read(() -> {
            requireDocument(docId);
            LambdaQueryWrapper<Chunk> query = new LambdaQueryWrapper<Chunk>()
                    .eq(Chunk::getDocId, docId).orderByAsc(Chunk::getSeq);
            if (strategy != null && !strategy.isBlank()) {
                query.eq(Chunk::getStrategy, normalizeStrategy(strategy));
            }
            return chunkMapper.selectList(query);
        });
    }

    @Override
    public void delete(Long docId) {
        knowledgeBaseLock.write(() -> {
            Doc doc = requireDocument(docId);
            transactions.executeWithoutResult(status -> {
                chunkMapper.delete(new LambdaQueryWrapper<Chunk>().eq(Chunk::getDocId, docId));
                if (docMapper.deleteById(docId) != 1) {
                    throw new IllegalStateException("文档删除失败：" + docId);
                }
            });
            invalidate(docId);
            removeFile(doc.getStoredName());
            return null;
        });
    }

    private void invalidate(Long docId) {
        chunkIndex.evictDocument(docId);
        try {
            elasticsearchService.deleteDocument(docId);
        } catch (RuntimeException e) {
            // ES 查询同时以主库有效 chunkId 限定候选集，清理失败也不会召回旧块。
            log.warn("文档 {} 已变更，ES 清理待重建补偿：{}", docId, e.getMessage());
        }
    }

    private Doc requireDocument(Long docId) {
        Doc doc = docMapper.selectById(docId);
        if (doc == null) {
            throw new IllegalArgumentException("文档不存在：" + docId);
        }
        return doc;
    }

    private List<String> split(String name, Path file, String mode) {
        String suffix = suffixOf(name);
        DocumentParser parser = parsers.stream().filter(p -> p.supports(suffix)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("暂不支持解析该类型：" + suffix));
        try {
            String text = parser.parse(file);
            List<String> pieces = "pdf".equals(suffix) ? splitPdf(text, mode)
                    : splitText(text, mode, CHUNK_SIZE);
            if (pieces.isEmpty()) {
                throw new IllegalArgumentException("解析结果为空：文件里没有可切分的正文");
            }
            return pieces;
        } catch (IOException e) {
            throw new IllegalStateException("读取文档失败：" + e.getMessage(), e);
        }
    }

    /** 两种策略都在单页内切分，并为每个块重复标注原 PDF 页码。 */
    private List<String> splitPdf(String text, String mode) {
        List<String> pieces = new ArrayList<>();
        for (String page : text.split("(?m)(?=^\\[PDF 第 \\d+ 页])")) {
            String trimmed = page.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            int markerEnd = trimmed.indexOf(']') + 1;
            String prefix = trimmed.substring(0, markerEnd) + " ";
            int bodySize = CHUNK_SIZE - prefix.codePointCount(0, prefix.length());
            for (String piece : splitText(trimmed.substring(markerEnd).strip(), mode, bodySize)) {
                pieces.add(prefix + piece);
            }
        }
        return pieces;
    }

    private List<String> splitText(String text, String mode, int size) {
        if ("sentence".equals(mode)) {
            return SentenceChunker.split(text);
        }
        return "fixed".equals(mode)
                ? FixedSizeChunker.split(text, size, CHUNK_OVERLAP)
                : ParagraphChunker.split(text, size, CHUNK_OVERLAP);
    }

    private SavedFile save(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件为空");
        }
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        String suffix = suffixOf(name);
        if (!ALLOWED.contains(suffix)) {
            throw new IllegalArgumentException("不支持的文件类型：" + suffix);
        }
        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + suffix;
        Path target = resolveFile(storedName);
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
            return new SavedFile(name, storedName, file.getSize());
        } catch (IOException | RuntimeException e) {
            removeFile(storedName);
            throw new IllegalStateException("文件保存失败", e);
        }
    }

    private Path resolveFile(String storedName) {
        if (storedName == null || storedName.isBlank()) {
            throw new IllegalStateException("文档缺少 stored_name，无法定位磁盘文件");
        }
        Path directory = Path.of(uploadDir).toAbsolutePath().normalize();
        Path file = directory.resolve(storedName).normalize();
        if (!file.startsWith(directory) || file.equals(directory)) {
            throw new IllegalStateException("文档存储路径无效");
        }
        return file;
    }

    private void removeFile(String storedName) {
        if (storedName == null) {
            return;
        }
        try {
            Files.deleteIfExists(resolveFile(storedName));
        } catch (IOException | RuntimeException e) {
            log.error("磁盘文件清理失败：{}", storedName, e);
        }
    }

    private String normalizeStrategy(String raw) {
        String mode = raw == null || raw.isBlank() ? "paragraph" : raw.trim().toLowerCase(Locale.ROOT);
        if (!STRATEGIES.contains(mode)) {
            throw new IllegalArgumentException("不支持的切分策略：" + raw + "（可选 fixed / paragraph / sentence）");
        }
        return mode;
    }

    private String suffixOf(String name) {
        return name == null || name.lastIndexOf('.') < 0 ? ""
                : name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private record SavedFile(String name, String storedName, long size) {}
}
