package com.first.aikb.controller;

import java.util.Map;

import com.first.aikb.common.Result;
import com.first.aikb.qa.QaMetricsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 延迟与成本看板：按路由分支看 P50/P95/P99 和 token 成本。 */
@RestController
@RequestMapping("/api")
public class QaMetricsController {
    private final QaMetricsService metrics;

    public QaMetricsController(QaMetricsService metrics) {
        this.metrics = metrics;
    }

    @GetMapping("/qa/metrics")
    public Result<Map<String, Object>> report(@RequestParam(value = "days", defaultValue = "7") int days) {
        return Result.ok(metrics.report(days));
    }
}
