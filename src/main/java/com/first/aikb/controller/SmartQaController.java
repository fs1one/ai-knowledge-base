package com.first.aikb.controller;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.first.aikb.common.Result;
import com.first.aikb.section.SmartQaService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能问答入口：自动判断走结构化查询还是文档检索。
 * <p>
 * 和 /api/qa 的区别：那个只查文档，这个能回答「哪些课还有名额」「什么时间段不冲突」
 * 这类文档里没有答案的问题。
 */
@RestController
@RequestMapping("/api")
public class SmartQaController {
    private final SmartQaService service;

    public SmartQaController(SmartQaService service) {
        this.service = service;
    }

    @GetMapping("/qa/smart")
    public Result<Map<String, Object>> ask(
            @RequestParam("q") String question,
            @RequestParam(value = "term", defaultValue = "2026-FALL") String term,
            @RequestParam(value = "enrolled", defaultValue = "") String enrolled) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        List<Long> enrolledIds = Arrays.stream(enrolled.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(Long::parseLong).toList();
        return Result.ok(service.answer(question, term, enrolledIds));
    }
}
