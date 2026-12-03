package com.first.aikb.controller;

import java.util.Map;

import com.first.aikb.common.CurrentUser;
import com.first.aikb.common.Result;
import com.first.aikb.section.CourseReviewService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 课程评价的写入与查询。
 * <p>
 * 评价是这个知识库里唯一「用户不产生内容就没有价值」的部分——
 * 文档可以从官网抓，评价只能靠学生一条条写。
 */
@RestController
@RequestMapping("/api")
public class CourseReviewController {
    private final CourseReviewService reviews;
    private final CurrentUser currentUser;

    public CourseReviewController(CourseReviewService reviews, CurrentUser currentUser) {
        this.reviews = reviews;
        this.currentUser = currentUser;
    }

    public record ReviewRequest(Long sectionId, int rating, int difficulty, int workload, String comment) {}

    @PostMapping("/courses/{courseId}/reviews")
    public Result<String> submit(@PathVariable("courseId") long courseId, @RequestBody ReviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("评价内容不能为空");
        }
        reviews.submit(courseId, request.sectionId(), currentUser.id(),
                request.rating(), request.difficulty(), request.workload(), request.comment());
        return Result.ok("ok");
    }

    @GetMapping("/courses/{courseId}/reviews")
    public Result<Map<String, Object>> summary(@PathVariable("courseId") long courseId) {
        return Result.ok(reviews.describe(reviews.summary(courseId)));
    }

    @GetMapping("/courses/easy")
    public Result<java.util.List<Map<String, Object>>> easiest() {
        return Result.ok(reviews.easiestCourses(10).stream().map(reviews::describe).toList());
    }
}
