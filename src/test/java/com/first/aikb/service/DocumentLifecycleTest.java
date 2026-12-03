package com.first.aikb.service;

import com.first.aikb.embed.TfIdfEmbeddingService;
import com.first.aikb.entity.Doc;
import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.IndexService;
import com.first.aikb.search.ElasticsearchService;
import com.first.aikb.search.SearchHit;
import com.first.aikb.mapper.ChunkMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 使用真实 H2 事务、Mapper、Parser、TF-IDF 和内存索引，不接触本机 MySQL/模型。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:lifecycle;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "app.embedding.provider=tfidf", "app.elasticsearch.enabled=false",
        "mybatis-plus.configuration.log-impl=org.apache.ibatis.logging.nologging.NoLoggingImpl"
})
class DocumentLifecycleTest {
    private static final Path ROOT = temporaryDirectory();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        registry.add("app.index-dir", () -> ROOT.resolve("index").toString());
    }

    @Autowired DocService documents;
    @Autowired IndexService indexes;
    @Autowired ChunkIndex search;
    @Autowired JdbcTemplate jdbc;
    @Autowired ChunkMapper chunks;
    @MockitoSpyBean TfIdfEmbeddingService embedding;
    @MockitoSpyBean ElasticsearchService elasticsearch;

    @BeforeEach
    void schemaAndCorpus() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS doc (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
                    name VARCHAR(255) NOT NULL, stored_name VARCHAR(64), size BIGINT DEFAULT 0,
                    chunk_count INT DEFAULT 0, strategy VARCHAR(16) DEFAULT 'paragraph',
                    status INT DEFAULT 0, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chunk (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_id BIGINT NOT NULL,
                    seq INT NOT NULL, strategy VARCHAR(16), content TEXT NOT NULL,
                    char_count INT, embedding_json TEXT, embedding_model VARCHAR(64),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    CONSTRAINT reject_fixture CHECK (content <> 'FAIL_DATABASE'),
                    UNIQUE (doc_id, strategy, seq))
                """);
        jdbc.execute("CREATE TABLE IF NOT EXISTS deletion_guard (doc_id BIGINT REFERENCES doc(id))");
        jdbc.update("DELETE FROM deletion_guard");
        jdbc.update("DELETE FROM chunk");
        jdbc.update("DELETE FROM doc");
        // TF-IDF 会排除出现在全部块中的词；两份不同语料确保真实非零向量。
        Long background = documents.upload(file("background.txt", "NOTEBOOK unrelated reference"));
        documents.parse(background, "paragraph");
    }

    @Test
    void replacementRemovesAlphaImmediatelyAndBravoIsSearchableAfterRebuild() throws IOException {
        Long id = alpha();
        Doc old = document(id);
        Long oldChunkId = documents.chunks(id, null).get(0).getId();
        assertEquals(1, search.search("ALPHA", 3).size());

        var result = documents.replace(id, file("manual.txt", "BRAVO"), "paragraph");

        assertEquals(id, result.docId());
        assertEquals(1, result.chunkCount());
        assertTrue(result.needsRebuild());
        assertTrue(search.search("ALPHA", 3).isEmpty(), "更新提交后即失效，不依赖后续重建");
        assertFalse(Files.exists(stored(old)));
        assertEquals("BRAVO", Files.readString(stored(document(id))));
        assertNotEquals(oldChunkId, documents.chunks(id, null).get(0).getId());
        assertFalse(chunks.selectSearchableChunkIds().contains(oldChunkId));

        indexes.rebuild("paragraph");
        assertTrue(search.search("ALPHA", 3).isEmpty());
        assertEquals(id, search.search("BRAVO", 3).get(0).docId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"paragraph", "fixed"})
    void parsesAndIndexesPdfSyllabusWithSearchablePageCitations(String strategy) throws Exception {
        Long id = alpha();
        var result = documents.replace(id, pdf("software-engineering-syllabus.pdf",
                "ASSESSMENT METHOD: final exam 70 percent " + "examcontent ".repeat(80),
                "PROJECT WORK: team project 30 percent " + "projectdetails ".repeat(80)), strategy);

        assertTrue(result.chunkCount() >= 2);
        var chunksForDoc = documents.chunks(id, null);
        assertTrue(chunksForDoc.stream().allMatch(c -> c.getContent().startsWith("[PDF 第 ")
                && c.getContent().codePointCount(0, c.getContent().length()) <= 400));
        assertTrue(chunksForDoc.stream().filter(c -> c.getContent().contains("examcontent"))
                .allMatch(c -> c.getContent().contains("[PDF 第 1 页]")));
        assertTrue(chunksForDoc.stream().filter(c -> c.getContent().contains("projectdetails"))
                .allMatch(c -> c.getContent().contains("[PDF 第 2 页]")));
        assertTrue(search.search("ALPHA", 3).isEmpty());
        indexes.rebuild(strategy);
        var hits = search.search("team project", 3);
        assertTrue(hits.stream().anyMatch(h -> h.docId().equals(id)
                && h.snippet().contains("[PDF 第 2 页]")));
    }

    @Test
    void searchesTheOfficialHnistComputerSciencePlanWithPageTraceability() throws Exception {
        var plan = Path.of("docs", "policy-lookup", "湖南理工大学本科专业培养方案-2024.pdf")
                .toAbsolutePath();
        Long id = documents.upload(new MockMultipartFile("file", plan.getFileName().toString(),
                "application/pdf", Files.readAllBytes(plan)));
        documents.parse(id, "paragraph");
        assertTrue(documents.chunks(id, null).stream().anyMatch(chunk ->
                chunk.getContent().contains("[PDF 第 82 页]") && chunk.getContent().contains("4124G1012")));

        indexes.rebuild("paragraph");

        var hits = search.search("4124G1012", 3);
        assertTrue(hits.stream().anyMatch(hit -> id.equals(hit.docId())
                && hit.snippet().contains("[PDF 第 86 页]") && hit.snippet().contains("4124G1012")),
                () -> hits.stream().map(hit -> hit.docId() + ":" + hit.snippet()).toList().toString());
    }

    @Test
    void searchSnippetKeepsThePdfPageAndCentersOnTheMatchedCourseCode() throws Exception {
        var plan = Path.of("docs", "policy-lookup", "湖南理工大学本科专业培养方案-2024.pdf")
                .toAbsolutePath();
        Long id = documents.upload(new MockMultipartFile("file", plan.getFileName().toString(),
                "application/pdf", Files.readAllBytes(plan)));
        documents.parse(id, "paragraph");
        indexes.rebuild("paragraph");

        var hits = search.search("4124G1012", 10);

        SearchHit courseHit = hits.stream().filter(hit -> id.equals(hit.docId())
                && hit.snippet().contains("4124G1012")).findFirst().orElseThrow();
        assertTrue(courseHit.snippet().contains("[PDF 第 82 页]"), courseHit.snippet());
    }

    @Test
    void replacementAlsoRemovesOldChunksFromOtherStrategies() {
        Long id = alpha();
        documents.parse(id, "fixed");
        assertEquals(2, documents.chunks(id, null).size());
        documents.replace(id, file("manual.txt", "BRAVO"), "paragraph");
        assertTrue(documents.chunks(id, "fixed").isEmpty());
        assertEquals("BRAVO", documents.chunks(id, null).get(0).getContent());
    }

    @Test
    void esCleanupFailureKeepsCommittedReplacementAndInvalidatesOldCandidates() {
        Long id = alpha();
        Long obsolete = documents.chunks(id, null).get(0).getId();
        doThrow(new IllegalStateException("injected ES outage")).when(elasticsearch).deleteDocument(id);
        documents.replace(id, file("manual.txt", "BRAVO"), "paragraph");
        assertTrue(search.search("ALPHA", 3).isEmpty());
        assertFalse(chunks.selectSearchableChunkIds().contains(obsolete));
        assertEquals("BRAVO", documents.chunks(id, null).get(0).getContent());
    }

    @Test
    void emptyParsedReplacementPreservesOldFileChunksMetadataAndIndex() throws IOException {
        Long id = alpha();
        Doc old = document(id);
        long filesBefore = fileCount();
        assertThrows(IllegalArgumentException.class,
                () -> documents.replace(id, file("manual.txt", " \n\t "), "paragraph"));
        assertOldVersion(id, old, filesBefore);
    }

    @Test
    void databaseInsertFailureRollsBackDeletedChunksAndNewMetadata() throws IOException {
        Long id = alpha();
        Doc old = document(id);
        long filesBefore = fileCount();
        assertThrows(RuntimeException.class,
                () -> documents.replace(id, file("manual.txt", "FAIL_DATABASE"), "paragraph"));
        assertOldVersion(id, old, filesBefore);
    }

    @Test
    void failedFileWriteCleansPartialFileAndPreservesPublishedVersion() throws IOException {
        Long id = alpha();
        Doc old = document(id);
        long filesBefore = fileCount();
        MultipartFile broken = mock(MultipartFile.class);
        when(broken.getOriginalFilename()).thenReturn("manual.txt");
        doAnswer(call -> {
            Files.writeString(call.getArgument(0, Path.class), "partial");
            throw new IOException("injected disk failure");
        }).when(broken).transferTo(any(Path.class));
        assertThrows(IllegalStateException.class, () -> documents.replace(id, broken, "paragraph"));
        assertOldVersion(id, old, filesBefore);
    }

    @Test
    void deletionFailureRollsBackChunksAndKeepsFileAndIndex() throws IOException {
        Long id = alpha();
        Doc old = document(id);
        long filesBefore = fileCount();
        jdbc.update("INSERT INTO deletion_guard(doc_id) VALUES (?)", id);
        assertThrows(RuntimeException.class, () -> documents.delete(id));
        assertOldVersion(id, old, filesBefore);
    }

    @Test
    void deletionRemovesFileChunksAndSearchResults() {
        Long id = alpha();
        Path oldFile = stored(document(id));
        documents.delete(id);
        assertTrue(documents.list().stream().noneMatch(d -> id.equals(d.getId())));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chunk WHERE doc_id=?", Integer.class, id));
        assertFalse(Files.exists(oldFile));
        assertTrue(search.search("ALPHA", 3).isEmpty());
        indexes.rebuild("paragraph");
        assertTrue(search.search("ALPHA", 3).isEmpty());
    }

    @Test
    void reparseInvalidatesOldChunkIdsUntilRebuild() {
        Long id = alpha();
        Long oldId = documents.chunks(id, null).get(0).getId();
        documents.parse(id, "paragraph");
        assertNotEquals(oldId, documents.chunks(id, null).get(0).getId());
        // 行为变更：parse 结束会做增量索引，新内容立刻可检索，不再需要手动 rebuild。
        // 这条断言原本验证「重建前旧版本不可见」，现在验证「增量索引立即生效」。
        assertEquals(id, search.search("ALPHA", 3).get(0).docId());
        indexes.rebuild("paragraph");
        assertEquals(id, search.search("ALPHA", 3).get(0).docId());
    }

    @Test
    void concurrentRebuildCannotRepublishOldVersionAfterReplacement() throws Exception {
        Long id = alpha();
        CountDownLatch embeddingStarted = new CountDownLatch(1);
        CountDownLatch allowEmbedding = new CountDownLatch(1);
        CountDownLatch replacementStarted = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        doAnswer(call -> {
            if ("ALPHA".equals(call.getArgument(0)) && paused.compareAndSet(false, true)) {
                embeddingStarted.countDown();
                assertTrue(allowEmbedding.await(5, TimeUnit.SECONDS));
            }
            return call.callRealMethod();
        }).when(embedding).embed(anyString());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> rebuilding = workers.submit(() -> indexes.rebuild("paragraph"));
            assertTrue(embeddingStarted.await(5, TimeUnit.SECONDS));
            Future<?> replacing = workers.submit(() -> {
                replacementStarted.countDown();
                documents.replace(id, file("manual.txt", "BRAVO"), "paragraph");
            });
            assertTrue(replacementStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> replacing.get(150, TimeUnit.MILLISECONDS));
            allowEmbedding.countDown();
            rebuilding.get(5, TimeUnit.SECONDS);
            replacing.get(5, TimeUnit.SECONDS);
            assertTrue(search.search("ALPHA", 3).isEmpty());
            indexes.rebuild("paragraph");
            assertEquals(id, search.search("BRAVO", 3).get(0).docId());
        } finally {
            allowEmbedding.countDown();
            workers.shutdownNow();
        }
    }

    private Long alpha() {
        Long id = documents.upload(file("manual.txt", "ALPHA"));
        documents.parse(id, "paragraph");
        indexes.rebuild("paragraph");
        return id;
    }

    private void assertOldVersion(Long id, Doc old, long filesBefore) throws IOException {
        assertEquals(old.getStoredName(), document(id).getStoredName());
        assertEquals(2, document(id).getStatus());
        assertEquals("ALPHA", Files.readString(stored(old)));
        assertEquals("ALPHA", documents.chunks(id, null).get(0).getContent());
        assertEquals(id, search.search("ALPHA", 3).get(0).docId());
        assertEquals(filesBefore, fileCount());
    }

    private long fileCount() throws IOException {
        try (var files = Files.list(ROOT.resolve("uploads"))) {
            return files.count();
        }
    }

    private Doc document(Long id) {
        return documents.list().stream().filter(d -> id.equals(d.getId())).findFirst().orElseThrow();
    }

    private Path stored(Doc doc) {
        return ROOT.resolve("uploads").resolve(doc.getStoredName());
    }

    private static MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile pdf(String name, String... pages) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (PDDocument document = new PDDocument()) {
            for (String text : pages) {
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
            document.save(output);
        }
        return new MockMultipartFile("file", name, "application/pdf", output.toByteArray());
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("aikb-lifecycle-");
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
