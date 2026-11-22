package com.first.aikb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.first.aikb.chunk.ChunkWriter;
import com.first.aikb.chunk.FixedSizeChunker;
import com.first.aikb.chunk.ParagraphChunker;
import com.first.aikb.entity.Chunk;
import com.first.aikb.entity.Doc;
import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.mapper.DocMapper;
import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.ElasticsearchService;
import com.first.aikb.parser.DocumentParser;
import com.first.aikb.service.DocService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DocServiceImpl implements DocService {

    private static final Logger log = LoggerFactory.getLogger(DocServiceImpl.class);

    // 只开放真正有解析器的格式；允许 PDF 上传却在解析时失败会制造无效文档。
    private static final Set<String> ALLOWED = Set.of("md", "txt");

    private static final int CHUNK_SIZE = 400;

    private static final int CHUNK_OVERLAP = 100;

    private final DocMapper docMapper;
    private final ChunkMapper chunkMapper;
    private final ChunkWriter chunkWriter;
    private final List<DocumentParser> parsers;
    private final ChunkIndex chunkIndex;
    private final ElasticsearchService elasticsearchService;

    @Value("${app.upload-dir}")
    private String uploadDir;

    @Override
    public Long upload(MultipartFile file){
        if(file == null || file.isEmpty()){
            throw new IllegalArgumentException("文件为空");
        }

        String originName = file.getOriginalFilename();
        if (originName == null || originName.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        // 浏览器可能带完整路径，只保留最后一段，避免名称泄露本机目录。
        originName = originName.replace('\\', '/');
        originName = originName.substring(originName.lastIndexOf('/') + 1);
        String suffix = suffixOf(originName);
        if(!ALLOWED.contains(suffix)){
            throw new IllegalArgumentException("不支持的文件类型：" + suffix);
        }

        File dir = new File(uploadDir).getAbsoluteFile();
        if(!dir.exists() && !dir.mkdirs()){
            throw new IllegalStateException("无法创建上传目录：" + dir);
        }

        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + suffix;
        try{
            file.transferTo(new File(dir, storedName));
        } catch (IOException e){
            throw new IllegalStateException("文件保存失败", e);
        }


        Doc doc = new Doc();
        doc.setUserId(1L);
        doc.setName(originName);
        // 必须存磁盘文件名：解析时要用它拼出 uploadDir/stored_name，不存就永远找不到文件
        doc.setStoredName(storedName);
        doc.setSize(file.getSize());
        doc.setChunkCount(0);
        doc.setStatus(0);
        try {
            docMapper.insert(doc);
            return doc.getId();
        } catch (RuntimeException e) {
            // 数据库失败时清理刚上传的孤儿文件，避免磁盘和 doc 表长期不一致。
            try {
                Files.deleteIfExists(uploadDir().resolve(storedName));
            } catch (IOException cleanupError) {
                log.error("数据库写入失败后清理上传文件也失败：{}", storedName, cleanupError);
            }
            throw e;
        }
    }

    private static final Set<String> STRATEGIES = Set.of("fixed", "paragraph");

    @Override
    public int parse(Long docId, String strategy){
        String mode = normalizeStrategy(strategy);

        Doc doc = docMapper.selectById(docId);
        if(doc == null){
            throw new IllegalArgumentException("文档不存在：" + docId);
        }
        if(doc.getStoredName() == null || doc.getStoredName().isBlank()){
            throw new IllegalStateException("文档缺少 stored_name, 无法定位磁盘文件");
        }

        String suffix = suffixOf(doc.getName());
        DocumentParser parser = parsers.stream()
                .filter(p -> p.supports(suffix))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("暂不支持解析该类型：" + suffix));

        Path file = uploadDir().resolve(doc.getStoredName());
        if(!Files.exists(file)){
            throw new IllegalStateException("磁盘文件不存在：" + file);
        }

        updateStatus(docId, 1);

        try{
            String text = parser.parse(file);

            List<String> pieces = "fixed".equals(mode)
                    ? FixedSizeChunker.split(text, CHUNK_SIZE, CHUNK_OVERLAP)
                    : ParagraphChunker.split(text, CHUNK_SIZE, CHUNK_OVERLAP);

            if(pieces.isEmpty()){
                throw new IllegalStateException("解析结果为空：文件里没可切分的正文");
            }

            chunkWriter.replaceAll(docId, mode, pieces);
            // 新块尚未向量化，但旧块必须立刻失效，否则会继续检索到已删除内容。
            chunkIndex.evictDocument(docId);
            return pieces.size();
        } catch (IOException e){
            updateStatus(docId, 3);
            throw new IllegalStateException("读取文件夹失败：" + e.getMessage(), e);
        } catch (RuntimeException e){
            updateStatus(docId, 3);
            log.warn("解析失败 docId={} strategy={}: {}", docId, mode, e.getMessage());
            throw e;
        }
    }

    @Override
    public List<Doc> list() {
        return docMapper.selectList(new LambdaQueryWrapper<Doc>().orderByDesc(Doc::getId));
    }

    @Override
    public List<Chunk> chunks(Long docId, String strategy) {
        if (docMapper.selectById(docId) == null) {
            throw new IllegalArgumentException("文档不存在：" + docId);
        }
        LambdaQueryWrapper<Chunk> query = new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getDocId, docId)
                .orderByAsc(Chunk::getSeq);
        if (strategy != null && !strategy.isBlank()) {
            query.eq(Chunk::getStrategy, normalizeStrategy(strategy));
        }
        return chunkMapper.selectList(query);
    }

    @Override
    @Transactional
    public void delete(Long docId) {
        Doc doc = docMapper.selectById(docId);
        if (doc == null) {
            throw new IllegalArgumentException("文档不存在：" + docId);
        }
        chunkMapper.delete(new LambdaQueryWrapper<Chunk>().eq(Chunk::getDocId, docId));
        docMapper.deleteById(docId);
        chunkIndex.evictDocument(docId);
        try {
            elasticsearchService.deleteDocument(docId);
        } catch (RuntimeException e) {
            // 删除以数据库为准；ES 短暂不可用时保留待重建的孤儿文档，不让用户无法删除。
            log.warn("文档 {} 已从主库删除，但 ES 清理失败：{}", docId, e.getMessage());
        }
        if (doc.getStoredName() != null) {
            try {
                Files.deleteIfExists(uploadDir().resolve(doc.getStoredName()));
            } catch (IOException e) {
                // 数据已删除而文件清理失败时必须留下路径，方便后续补偿。
                log.error("文档已删除，但磁盘文件清理失败：{}", doc.getStoredName(), e);
            }
        }
    }

    private String normalizeStrategy(String raw){
        if(raw == null || raw.isBlank()){
            return "paragraph";
        }
        String mode = raw.trim().toLowerCase();
        if(!STRATEGIES.contains(mode)){
            throw new IllegalArgumentException("不支持的切分策略：" + raw + "(可选 fixed / paragraph)");
        }
        return mode;
    }

    private void updateStatus(Long docId, int status){
        docMapper.update(null, new LambdaUpdateWrapper<Doc>()
                .eq(Doc::getId, docId)
                .set(Doc::getStatus, status));
    }

    private Path uploadDir(){
        return new File(uploadDir).getAbsoluteFile().toPath();
    }

    private String suffixOf(String name){
        if(name == null || name.lastIndexOf(".") < 0){
            return "";
        }
        return name.substring(name.lastIndexOf(".") + 1).toLowerCase();
    }


}
