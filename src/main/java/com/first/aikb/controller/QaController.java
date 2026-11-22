package com.first.aikb.controller;

import com.first.aikb.common.Result;
import com.first.aikb.qa.QaResult;
import com.first.aikb.qa.QaService;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@RestController
@RequestMapping("/api")
public class QaController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final QaService qaService;
    private final long streamTimeoutMs;
    // 独立有界小线程池承载慢模型，避免通用 commonPool 被 LLM 请求全部占住。
    private final ExecutorService streamExecutor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "qa-stream");
        thread.setDaemon(true);
        return thread;
    });

    public QaController(QaService qaService,
                        @Value("${app.llm.read-timeout-ms:240000}") long streamTimeoutMs) {
        this.qaService = qaService;
        this.streamTimeoutMs = Math.max(10_000, streamTimeoutMs + 10_000);
    }

    @GetMapping("/qa")
    public Result<QaResult> ask(@RequestParam("q") String q) {
        return Result.ok(qaService.ask(q));
    }

    @PostMapping("/qa")
    public Result<QaResult> askByPost(@RequestBody QaRequest request) {
        return Result.ok(qaService.ask(request == null ? null : request.q()));
    }

    /**
     * SSE 事件顺序：retrieval → 多个 token → done；异常统一为 error。
     * 当前本地服务先完整生成再分段推送，事件协议保持不变，后续可替换为真实增量解码。
     */
    @GetMapping(path = "/qa/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam("q") String q) {
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("q 不能为空");
        }
        SseEmitter emitter = new SseEmitter(streamTimeoutMs);
        streamExecutor.execute(() -> {
            try {
                QaResult result = qaService.ask(q, sources ->
                        send(emitter, "retrieval", Map.of("sources", sources)));
                int offset = 0;
                while (offset < result.answer().length()) {
                    int next = result.answer().offsetByCodePoints(offset,
                            Math.min(24, result.answer().codePointCount(offset, result.answer().length())));
                    String delta = result.answer().substring(offset, next);
                    send(emitter, "token", Map.of("delta", delta));
                    offset = next;
                }
                send(emitter, "done", result);
                emitter.complete();
            } catch (Exception e) {
                try {
                    send(emitter, "error", Map.of("message", e.getMessage() == null ? "问答失败" : e.getMessage()));
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    emitter.completeWithError(e);
                }
            }
        });
        return emitter;
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(JSON.writeValueAsString(data),
                    MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new IllegalStateException("SSE 客户端连接已断开", e);
        }
    }

    @PreDestroy
    void shutdown() {
        streamExecutor.shutdownNow();
    }

    public record QaRequest(String q) {
    }
}
