package com.first.aikb.controller;

import java.util.Map;

import com.first.aikb.common.Result;
import com.first.aikb.qa.QaFeedbackService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 问答反馈闭环的两个入口：
 * <ul>
 *   <li>POST /api/qa/{logId}/feedback —— 用户判断有用/无用，可选指认正确来源块；</li>
 *   <li>GET  /api/qa/attribution —— 归因分布，决定下一轮先修检索还是先修生成。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api")
public class QaFeedbackController {
    private final QaFeedbackService feedback;

    public QaFeedbackController(QaFeedbackService feedback) {
        this.feedback = feedback;
    }

    public record FeedbackRequest(boolean helpful, Long correctChunkId, String note) {}

    @PostMapping("/qa/{logId}/feedback")
    public Result<Map<String, Object>> submit(@PathVariable("logId") long logId,
                                              @RequestBody FeedbackRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("反馈内容不能为空");
        }
        return Result.ok(feedback.record(logId, request.helpful(), request.correctChunkId(), request.note()));
    }

    @GetMapping("/qa/attribution")
    public Result<Map<String, Object>> attribution(
            @RequestParam(value = "days", defaultValue = "30") int days) {
        return Result.ok(feedback.attributionSummary(days));
    }
}
