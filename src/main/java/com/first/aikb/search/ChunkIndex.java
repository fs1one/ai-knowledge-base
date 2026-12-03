package com.first.aikb.search;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.first.aikb.embed.DenseVectorCodec;
import com.first.aikb.embed.EmbeddingService;
import com.first.aikb.embed.SparseVectorCodec;
import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ChunkIndex implements RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(ChunkIndex.class);

    private final ChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;
    private final KnowledgeBaseLock knowledgeBaseLock;
    private final SparseVectorCodec codec = new SparseVectorCodec();
    private final DenseVectorCodec denseVectorCodec = new DenseVectorCodec();

    private volatile List<Entry> entries = List.of();
    /** 当前内存索引对应的切分策略；空表示尚未加载。混入其它策略的块会让检索结果不可解释。 */
    private volatile String loadedStrategy = "";

    public String loadedStrategy() { return loadedStrategy; }

    public boolean accepts(String strategy) { return loadedStrategy.isEmpty() || loadedStrategy.equals(strategy); }

    private record Entry(Long chunkId, Long docId, String strategy, Integer seq, String content, float[] vector){
    }

    public int reload(String strategy) {
        return knowledgeBaseLock.write(() -> reloadLocked(strategy));
    }

    private int reloadLocked(String strategy){

        String currentModel = embeddingService.modelId();

        int dim = embeddingService.dim();

        if(dim <= 0 || currentModel.contains("untrained")){
            entries = List.of();
            log.warn("向量模型未就绪（modelId={}, dim={}），索引为空", currentModel, dim);
            return 0;
        }

        boolean sparse = currentModel.startsWith("tfidf");

        List<Chunk> rows = chunkMapper.selectList(new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getStrategy, strategy)
                .isNotNull(Chunk::getEmbeddingJson)
                .eq(Chunk::getEmbeddingModel, currentModel));

        List<Entry> loaded = new ArrayList<> (rows.size());
        int skipped = 0;
        for(Chunk row :rows){
            float[] v = sparse
                    ? codec.decode(row.getEmbeddingJson(), dim)
                    : denseVectorCodec.decode(row.getEmbeddingJson(), dim);

            boolean empty = true;
            for(float x : v){
                if(x != 0f){
                    empty = false;
                    break;
                }
            }
            if(empty) {
                skipped++;
                continue;
            }
            loaded.add(new Entry(row.getId(), row.getDocId(), row.getStrategy(), row.getSeq(),
                    row.getContent(), v));
        }
        this.entries = loaded;
        this.loadedStrategy = strategy;
        log.info("索引载入完成：{} 块可用，跳过 {} 块向量（模型 {}，维度 {}）",
                loaded.size(), skipped, currentModel, dim);
        return loaded.size();
    }
    @Override
    public List<SearchHit> search(String question, int topK){
        return knowledgeBaseLock.read(() -> searchLocked(question, topK));
    }

    /**
     * 带可见性过滤的检索。
     * <p>
     * 过滤发生在<b>打分阶段</b>而不是取完 topK 再裁剪——否则前 k 条会被无权文档占满，
     * 用户实际能看到的条数远少于 topK。
     *
     * @param allowedDocIds 可见文档集合；null 表示全部可见
     */
    public List<SearchHit> search(String question, int topK, java.util.Set<Long> allowedDocIds) {
        return knowledgeBaseLock.read(() -> searchLocked(question, topK, allowedDocIds));
    }

    private List<SearchHit> searchLocked(String question, int topK) {
        return searchLocked(question, topK, null);
    }

    private List<SearchHit> searchLocked(String question, int topK, java.util.Set<Long> allowedDocIds) {
        List<Entry> snapshot = this.entries;
        if(snapshot.isEmpty()){
            return List.of();
        }
        int k = Math.max(1, Math.min(topK, 20));
        float[] q = embeddingService.embed(question);

        List<Scored> scored = new ArrayList<>(snapshot.size());
        for(Entry e : snapshot){
            if(allowedDocIds != null && !allowedDocIds.contains(e.docId())){
                continue;
            }
            double dot = 0;
            float[] v = e.vector();
            int len = Math.min(q.length, v.length);
            for(int i = 0; i < len; i++){
                dot += (double) v[i] * q[i];
            }
            if(dot > 0){
                scored.add(new Scored(e, dot));
            }
        }
        if(scored.isEmpty()){
            return List.of();
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());

        List<SearchHit> hits = new ArrayList<>(k);
        for(int i = 0; i < Math.min(k, scored.size()); i++){
            Entry e = scored.get(i).entry();
            hits.add(SearchHit.of(e.chunkId(), e.docId(), e.strategy(), e.seq(), scored.get(i).score(),
                    e.content(), question));
        }
        return hits;
    }

    /** 文档重切分或删除后立即移除旧块，避免数据库已变而内存仍返回旧答案。 */
    /**
     * 增量：把一个文档的全部条目换掉，其它文档不受影响。
     * <p>
     * 比 reload 快在只处理这一个文档——真实规模下"改一篇文档"从"重载全部块"降到
     * "只处理这一篇"。注意条目必须已带 embeddingJson，否则静默跳过。
     */
    public int addOrReplace(long docId, java.util.List<Chunk> chunks) {
        return knowledgeBaseLock.write(() -> {
            String currentModel = embeddingService.modelId();
            boolean sparse = currentModel.startsWith("tfidf");
            int dim = embeddingService.dim();

            var merged = new java.util.ArrayList<Entry>(entries.size() + chunks.size());
            for (Entry entry : entries) {
                if (!Long.valueOf(docId).equals(entry.docId())) {
                    merged.add(entry);
                }
            }
            for (Chunk chunk : chunks) {
                if (chunk.getEmbeddingJson() == null || chunk.getEmbeddingModel() == null
                        || !chunk.getEmbeddingModel().equals(currentModel) || dim <= 0) {
                    continue;
                }
                float[] vector = sparse
                        ? codec.decode(chunk.getEmbeddingJson(), dim)
                        : denseVectorCodec.decode(chunk.getEmbeddingJson(), dim);
                merged.add(new Entry(chunk.getId(), chunk.getDocId(), chunk.getStrategy(),
                        chunk.getSeq(), chunk.getContent(), vector));
            }
            entries = List.copyOf(merged);
            loadedStrategy = chunks.isEmpty() ? loadedStrategy : chunks.get(0).getStrategy();
            return merged.size();
        });
    }

    public void evictDocument(long docId) {
        knowledgeBaseLock.write(() -> {
            entries = entries.stream().filter(entry -> !Long.valueOf(docId).equals(entry.docId())).toList();
            return null;
        });
    }

    public int size(){
        return entries.size();
    }

    private record Scored(Entry entry, double score){
    }
}
