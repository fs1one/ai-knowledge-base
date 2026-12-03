package com.first.aikb.qa;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.first.aikb.entity.Chunk;
import com.first.aikb.mapper.ChunkMapper;
import com.first.aikb.mapper.DocMapper;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.SearchHit;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QaServiceTest {

    private RetrievalService retrievalService;
    private ChunkMapper chunkMapper;
    private DocMapper docMapper;
    private LlmClient llmClient;
    private QaLogService logService;
    private QaService service;

    @BeforeEach
    void setUp() {
        // 纯单元测试没有 MyBatis 启动过程，需手动初始化 Chunk 的 Lambda 列缓存。
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Chunk.class);
        retrievalService = mock(RetrievalService.class);
        chunkMapper = mock(ChunkMapper.class);
        docMapper = mock(DocMapper.class);
        llmClient = mock(LlmClient.class);
        logService = mock(QaLogService.class);
        service = new QaService(retrievalService, chunkMapper, docMapper, llmClient, logService);
        ReflectionTestUtils.setField(service, "topK", 3);
        ReflectionTestUtils.setField(service, "maxTokens", 128);
        ReflectionTestUtils.setField(service, "maxContextChars", 2000);
    }

    @Test
    void answerRetainsValidCitationAndHonestSourceCaption() {
        Chunk chunk = new Chunk();
        chunk.setId(9L);
        chunk.setDocId(2L);
        chunk.setContent("RAG 是检索增强生成");
        when(retrievalService.search("RAG", 3)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.9, chunk.getContent())));
        when(chunkMapper.selectList(any())).thenReturn(List.of(chunk));
        when(docMapper.selectBatchIds(any())).thenReturn(List.of());
        when(llmClient.chatWithUsage(anyString(), anyInt())).thenReturn(
                new LlmClient.LlmResponse("RAG 是检索增强生成[1][4]", 12, 8, false));

        QaResult result = service.ask("RAG");

        assertFalse(result.refused());
        assertEquals("RAG 是检索增强生成[1][4]", result.rawAnswer());
        assertTrue(result.answer().contains("[1]"));
        assertFalse(result.answer().contains("[4]"));
        assertTrue(result.answer().contains("未做逐句对齐"));
        assertEquals(12, result.tokenIn());
        verify(logService).record(eq("RAG"), any(QaResult.class));
        assertEquals("文档 2", result.sources().get(0).documentName());
    }

    @Test
    void sourceUsesOfficialDocumentNameWhenAvailable() {
        Chunk chunk = new Chunk();
        chunk.setId(9L);
        chunk.setDocId(2L);
        chunk.setContent("每学期选课安排略有变动");
        com.first.aikb.entity.Doc document = new com.first.aikb.entity.Doc();
        document.setId(2L);
        document.setName("湖南理工大学选课办理流程.html");
        when(retrievalService.search("什么时候选课", 3)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.9, chunk.getContent())));
        when(chunkMapper.selectList(any())).thenReturn(List.of(chunk));
        when(docMapper.selectBatchIds(any())).thenReturn(List.of(document));
        when(llmClient.chatWithUsage(anyString(), anyInt())).thenReturn(
                new LlmClient.LlmResponse("每学期安排可能不同，应以当学期通知为准[1]", 12, 8, false));

        QaResult result = service.ask("什么时候选课");

        assertEquals("湖南理工大学选课办理流程.html", result.sources().get(0).documentName());
    }

    @Test
    void emptyRetrievalRefusesWithoutCallingLlm() {
        when(retrievalService.search("无关", 3)).thenReturn(List.of());
        QaResult result = service.ask("无关");
        assertTrue(result.refused());
        assertEquals(QaService.REFUSE, result.answer());
        verify(llmClient, never()).chatWithUsage(anyString(), anyInt());
        verify(logService).record(eq("无关"), any(QaResult.class));
    }

    @Test
    void removedChunksBetweenRetrievalAndSourceLoadingRefuseWithoutGenerating() {
        when(retrievalService.search("已撤下资料", 3)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.9, "旧内容")));
        when(chunkMapper.selectList(any())).thenReturn(List.of());

        QaResult result = service.ask("已撤下资料");

        assertTrue(result.refused());
        assertTrue(result.sources().isEmpty());
        verify(docMapper, never()).selectBatchIds(any());
        verify(llmClient, never()).chatWithUsage(anyString(), anyInt());
    }

    @Test
    void retriesOnceWhenJudgeConfirmsSourcesAreSufficient() {
        Chunk chunk = new Chunk();
        chunk.setId(9L);
        chunk.setDocId(2L);
        chunk.setContent("资料确实包含答案");
        when(retrievalService.search("问题", 3)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.8, chunk.getContent())));
        when(chunkMapper.selectList(any())).thenReturn(List.of(chunk));
        when(docMapper.selectBatchIds(any())).thenReturn(List.of());
        when(llmClient.chatWithUsage(anyString(), anyInt()))
                .thenReturn(new LlmClient.LlmResponse(QaService.REFUSE, 10, 3, false))
                .thenReturn(new LlmClient.LlmResponse("能", 5, 1, false))
                .thenReturn(new LlmClient.LlmResponse("基于资料的回答", 12, 6, false));

        QaResult result = service.ask("问题");

        assertFalse(result.refused());
        assertTrue(result.answer().startsWith("基于资料的回答"));
        assertEquals(27, result.tokenIn());
        assertEquals(10, result.tokenOut());
        verify(llmClient, times(3)).chatWithUsage(anyString(), anyInt());
    }

    @Test
    void keepsRefusalWhenJudgeSaysSourcesAreInsufficient() {
        Chunk chunk = new Chunk();
        chunk.setId(9L);
        chunk.setDocId(2L);
        chunk.setContent("主题相近但缺关键事实");
        when(retrievalService.search("问题", 3)).thenReturn(List.of(
                SearchHit.of(9L, 2L, "paragraph", 0, 0.8, chunk.getContent())));
        when(chunkMapper.selectList(any())).thenReturn(List.of(chunk));
        when(docMapper.selectBatchIds(any())).thenReturn(List.of());
        when(llmClient.chatWithUsage(anyString(), anyInt()))
                .thenReturn(new LlmClient.LlmResponse(QaService.REFUSE, 10, 3, false))
                .thenReturn(new LlmClient.LlmResponse("不能", 5, 1, false));

        QaResult result = service.ask("问题");

        assertTrue(result.refused());
        assertEquals(QaService.REFUSE, result.answer());
        verify(llmClient, times(2)).chatWithUsage(anyString(), anyInt());
    }

    @Test
    void normalizesEquivalentRefusalAndCleansOutOfRangeCitation() {
        assertEquals(QaService.REFUSE, QaService.normalizeRefusal("资料中没有相关信息"));
        assertEquals("答案[1]", QaService.sanitizeCitations("答案[1][3]", 2));
        assertTrue(QaService.isSufficient("能。"));
        assertFalse(QaService.isSufficient("不能，资料缺失"));
        assertFalse(QaService.isSufficient("可能"));
        assertEquals("A\n\nB", QaService.collapseDuplicateLines("A\nA\n\nB\n\nB"));
    }
}
