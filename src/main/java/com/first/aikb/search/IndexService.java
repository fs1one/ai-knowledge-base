package com.first.aikb.search;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.first.aikb.embed.DenseVectorCodec;
import com.first.aikb.embed.EmbeddingService;
import com.first.aikb.embed.SparseVectorCodec;
import com.first.aikb.embed.TfIdfEmbeddingService;
import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

@Service
@RequiredArgsConstructor
public class IndexService {

    private static final Logger log = LoggerFactory.getLogger(IndexService.class);

    private static final String SEP = "\\|";

    private final ChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;
    private final ChunkIndex chunkIndex;
    private final ElasticsearchService elasticsearchService;
    private final KnowledgeBaseLock knowledgeBaseLock;
    private final SparseVectorCodec codec = new SparseVectorCodec();
    private final DenseVectorCodec denseVectorCodec = new DenseVectorCodec();

    @Value("${app.index-strategy:paragraph}")
    private String defaultStrategy;

    @Value("${app.index-dir:./index}")
    private String indexDir;

    public RebuildResult rebuild(String strategy){
        return knowledgeBaseLock.write(() -> rebuildLocked(strategy));
    }

    private RebuildResult rebuildLocked(String strategy) {
        if (!"fixed".equals(strategy) && !"paragraph".equals(strategy) && !"sentence".equals(strategy)) {
            throw new IllegalArgumentException("strategy 只支持 fixed / paragraph");
        }
        long start = System.currentTimeMillis();

        List<Chunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getStrategy, strategy)
                .orderByAsc(Chunk::getDocId)
                .orderByAsc(Chunk::getSeq));
        if(chunks.isEmpty()){
            throw new IllegalStateException("没有 strategy=" + strategy + " 的块，先解析文档："
                    + "POST /api/doc/{id}/parse?strategy=" + strategy);
        }

        List<String> corpus = new ArrayList<>(chunks.size());
        for(Chunk c : chunks){
            corpus.add(c.getContent());
        }
        embeddingService.prepare(corpus);

        String modelId = embeddingService.modelId();
        boolean sparse = modelId.startsWith("tfidf");
        Set<Long> docIds = new LinkedHashSet<>();
        for(Chunk c : chunks){
            float[] vec = embeddingService.embed(c.getContent());
            // 空向量/一维向量在极小语料下也合法，日志不再直接读取 vec[1]。
            log.debug("chunk={} dim={} head={}", c.getId(), vec.length,
                    c.getContent().substring(0, Math.min(12, c.getContent().length())));
            c.setEmbeddingJson(sparse ? codec.encode(vec) : denseVectorCodec.encode(vec));
            c.setEmbeddingModel(modelId);
            chunkMapper.updateById(c);
            docIds.add(c.getDocId());
        }

        saveModel(strategy);

        int indexed = chunkIndex.reload(strategy);
        elasticsearchService.rebuild(strategy, chunks);

        long elapsed = System.currentTimeMillis() - start;
        log.info("索引重建完成：strategy={} 文档 {} 篇 / 块 {} 条 / 维度 {} / 耗时 {} ms",
                strategy, docIds.size(), chunks.size(), embeddingService.dim(), elapsed);
        return new RebuildResult(strategy, docIds.size(), chunks.size(), indexed, embeddingService.dim(), modelId,
                elapsed);
    }

    /**
     * 增量索引单个文档：只算这一篇的向量、只更新它在内存索引与 ES 里的条目。
     * <p>
     * 和 rebuild 的区别是复杂度：rebuild 是 O(全部块)，这里是 O(这篇的块)。
     * 真实规模下后者才是「能用」的前提——改一个文档不该让整个知识库停摆。
     * <p>
     * 一个诚实的限制：TF-IDF 的 IDF 依赖全语料，增量时仍要把全部内容读进来重算词表
     * （纯统计，很快），但编码只做这一篇。所以它是「编码增量化」，不是数学上严格增量。
     * 稠密向量（逐条编码）没有这个问题。生产上应周期性做一次全量 rebuild 校正。
     */
    public DocumentIndexResult indexDocument(long docId, String strategy) {
        return knowledgeBaseLock.write(() -> {
            long start = System.currentTimeMillis();
            // 内存索引只服务一种策略。策略不匹配时混入会让检索结果不可解释，
            // 所以这里退回全量重建而不是硬塞——宁可慢一次，不要悄悄脏掉。
            if (!chunkIndex.accepts(strategy)) {
                log.warn("文档策略 {} 与当前索引 {} 不一致，改用全量重建", strategy, chunkIndex.loadedStrategy());
                RebuildResult rebuilt = rebuildLocked(strategy);
                return new DocumentIndexResult(docId, strategy, rebuilt.chunksWritten(), rebuilt.chunksIndexed(),
                        System.currentTimeMillis() - start);
            }
            List<Chunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<Chunk>()
                    .eq(Chunk::getDocId, docId)
                    .eq(Chunk::getStrategy, strategy)
                    .orderByAsc(Chunk::getSeq));
            if (chunks.isEmpty()) {
                throw new IllegalStateException("文档 " + docId + " 没有 strategy=" + strategy + " 的块，先解析");
            }

            String modelId = embeddingService.modelId();
            boolean sparse = modelId.startsWith("tfidf");
            if (sparse) {
                // IDF 需要全语料：读内容重算词表，但不算所有块的向量
                List<String> corpus = chunkMapper.selectList(new LambdaQueryWrapper<Chunk>()
                                .eq(Chunk::getStrategy, strategy))
                        .stream().map(Chunk::getContent).toList();
                embeddingService.prepare(corpus);
            } else {
                embeddingService.prepare(chunks.stream().map(Chunk::getContent).toList());
            }

            for (Chunk chunk : chunks) {
                float[] vector = embeddingService.embed(chunk.getContent());
                chunk.setEmbeddingJson(sparse ? codec.encode(vector) : denseVectorCodec.encode(vector));
                chunk.setEmbeddingModel(modelId);
                chunkMapper.updateById(chunk);
            }

            saveModel(strategy);
            int total = chunkIndex.addOrReplace(docId, chunks);
            elasticsearchService.upsert(chunks);

            long elapsed = System.currentTimeMillis() - start;
            log.info("增量索引完成：doc={} 块 {} 条 / 索引总量 {} / 耗时 {} ms",
                    docId, chunks.size(), total, elapsed);
            return new DocumentIndexResult(docId, strategy, chunks.size(), total, elapsed);
        });
    }

    public record DocumentIndexResult(long docId, String strategy, int chunks, int indexTotal, long elapsedMs) {}

    @PostConstruct
    public void restoreOnStartup(){
        try{
            String vectorModelId = restore(defaultStrategy);

            if(vectorModelId != null){
                log.info("启动恢复完成：strategy={}，modelId={}", defaultStrategy, vectorModelId);
                return;
            }

            if(embeddingService.dim() > 0){
                int n = chunkIndex.reload(defaultStrategy);
                log.info("启动载入索引：strategy={} {} 块 / modelId={}",
                        defaultStrategy, n, embeddingService.modelId());
            } else {
                log.warn("向量模型未就绪（modelId{}），检索不可用：先确认 embedding 服务已启动",
                        embeddingService.modelId());
            }
        } catch (Exception e){
            log.warn("启动恢复索引失败，检索暂不可用；{}", e.getMessage());
        }
    }

    public String restore(String strategy){
        return knowledgeBaseLock.write(() -> restoreLocked(strategy));
    }

    private String restoreLocked(String strategy) {

        if(!(embeddingService instanceof TfIdfEmbeddingService tfidf)){
            return null;
        }

        TfIdfEmbeddingService tfidfService = (TfIdfEmbeddingService) embeddingService;

        Path file = modelPath(strategy);
        if(!Files.exists(file)){
            return null;
        }
        try{
            String[] parts = Files.readString(file).split(SEP, 3);
            if(parts.length != 3){
                throw new IllegalStateException("模型文件格式不对：" + file);
            }
            List<String> vocab = new ArrayList<>(Arrays.asList(parts[1].split("\n", -1)));
            String[] idfParts = parts[2].split(",");
            double[] idf = new double[idfParts.length];
            for(int i = 0; i< idfParts.length; i++){
                idf[i] = Double.parseDouble(idfParts[i]);
            }
            tfidf.restore(parts[0], vocab, idf);
        } catch (IOException e){
            throw new IllegalStateException("模型文件读取失败：" + file, e);
        }
        chunkIndex.reload(strategy);
        return tfidfService.modelId();
    }

    public String defaultStrategy(){
        return defaultStrategy;
    }

    private void saveModel(String strategy){
        
        if (!(embeddingService instanceof TfIdfEmbeddingService)) {
            return;
        }
        TfIdfEmbeddingService tfidfService = (TfIdfEmbeddingService) embeddingService;
        TfIdfEmbeddingService.Snapshot snapshot = tfidfService.snapshot();

        StringBuilder idfText = new StringBuilder(snapshot.idf().length * 8);
        for(int i = 0; i< snapshot.idf().length; i++){
            if(i > 0){
                idfText.append(',');
            }
            idfText.append(String.format("%.6f", snapshot.idf()[i]));
        }
        String content = snapshot.modelId() + "|" + String .join("\n", snapshot.vocab()) + "|" + idfText;
        try{
            Path dir = Path.of(indexDir);
            Files.createDirectories(dir);
            Files.writeString(modelPath(strategy), content);
        } catch(IOException e){
            throw new IllegalStateException("模型文件写入失败：" + modelPath(strategy), e);
        }
        log.info("模型已落盘；{}（词表 {} 维）", modelPath(strategy), snapshot.vocab().size());
    }

    private Path modelPath(String strategy){
        return Path.of(indexDir, "tfidf-" + strategy + ".model");
    }

    public record RebuildResult(
            String strategy,
            int docs,
            int chunksWritten,
            int chunksIndexed,
            int dim,
            String modelId,
            long elapsedMs
    ){
    }
}
