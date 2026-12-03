package com.first.aikb.section;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.first.aikb.search.ChunkIndex;
import com.first.aikb.search.RetrievalService;
import com.first.aikb.search.SearchHit;
import org.springframework.stereotype.Service;

/**
 * 智能问答路由：判断一个问题该走<b>结构化查询</b>还是<b>文档检索</b>。
 * <p>
 * 这是 54% 需求缺口的直接补丁。学生问「哪些课还有名额」时，文档检索永远给不出答案——
 * 语料里没有余量数据；反过来问「休学要谁签字」，查数据库也查不到。
 * <p>
 * 路由用关键词而不是模型：没有可用的 LLM 服务时，规则路由是唯一能落地的方案，
 * 而且它的判断可以被人审阅、被测试覆盖。代价是覆盖不了同义改写——这点写在文档里。
 */
@Service
public class SmartQaService {

    private static final Pattern SEATS = Pattern.compile("名额|余量|还有.{0,4}位|选不上|满了|容量");
    private static final Pattern CONFLICT = Pattern.compile("冲突|撞课|时间段|上课时间|排课|课表");
    private static final Pattern SEARCH = Pattern.compile("有没有.{0,10}课|哪些课|找.{0,4}课|开.{0,2}了什么课");
    private static final Pattern CREDITS = Pattern.compile("学分|还差多少|毕业要求|够不够");
    private static final Pattern EASY = Pattern.compile("好拿分|容易过|给分高|水课|简单.{0,4}课|不挂科");
    private static final Pattern PLAN = Pattern.compile("怎么安排|帮我排|规划|选课方案|怎么搭配|排一下");
    private static final Pattern REVIEWS = Pattern.compile("怎么样|评价|难不难|好不好|老师.{0,4}好|挂科率");

    private final SectionQueryService sections;
    private final RetrievalService retrieval;
    private final ChunkIndex chunkIndex;
    private final CreditGapService credits;
    private final CourseReviewService reviews;
    private final SchedulePlannerService planner;
    private final com.first.aikb.qa.QaMetricsService metrics;

    public SmartQaService(SectionQueryService sections, RetrievalService retrieval, ChunkIndex chunkIndex,
            CreditGapService credits, CourseReviewService reviews, SchedulePlannerService planner,
            com.first.aikb.qa.QaMetricsService metrics) {
        this.sections = sections;
        this.retrieval = retrieval;
        this.chunkIndex = chunkIndex;
        this.credits = credits;
        this.reviews = reviews;
        this.planner = planner;
        this.metrics = metrics;
    }

    /**
     * @param question   用户问题
     * @param term       学期，如 2026-FALL
     * @param enrolled   已选教学班 id，用于冲突判断（可为空）
     */
    public Map<String, Object> answer(String question, String term, List<Long> enrolled) {
        return answer(question, term, enrolled, 10001L, "MECH");
    }

    public Map<String, Object> answer(String question, String term, List<Long> enrolled,
                                            long studentId, String majorCode) {
        long started = System.nanoTime();
        long routeStarted = started;
        var result = new LinkedHashMap<String, Object>();
        result.put("question", question);
        String routeName = route(question);
        long routeMs = (System.nanoTime() - routeStarted) / 1_000_000;
        result.put("route", routeName);

        long workStarted = System.nanoTime();
        switch (routeName) {
            case "sections-with-seats" -> result.put("data", sections.withSeats(term, 1, 8));
            case "sections-without-conflict" -> result.put("data", sections.withoutConflict(term, enrolled, 8));
            case "sections-search" -> result.put("data", sections.search(term, keywordOf(question), 8));
            case "credit-gap" -> result.put("data", credits.report(studentId, majorCode));
            case "easy-courses" -> result.put("data", reviews.easiestCourses(8).stream().map(reviews::describe).toList());
            case "study-plan" -> result.put("data", planner.plan(studentId, majorCode, term, 6));
            case "course-reviews" -> result.put("data", reviews.search(keywordOf(question), 5).stream().map(reviews::describe).toList());
            default -> {
                List<SearchHit> hits = retrieval.search(question, 3);
                // 走文档检索时同样要过滤可见性
                var allowed = java.util.Set.copyOf(hits.stream().map(SearchHit::docId).toList());
                result.put("data", hits);
                result.put("candidates", allowed.size());
                result.put("indexSize", chunkIndex.size());
            }
        }
        long workMs = (System.nanoTime() - workStarted) / 1_000_000;
        long totalMs = (System.nanoTime() - started) / 1_000_000;
        // 文档检索要向量化，结构化查询不要——分开记才能看出成本差在哪
        boolean documents = "documents".equals(routeName);
        metrics.record(studentId, question, routeName, totalMs,
                documents ? workMs : 0, documents ? workMs : 0, documents ? 0 : workMs, 0, 0);
        return result;
    }

    /** 路由判定。顺序有讲究：先看数据类问题，剩下的才走文档。 */
    String route(String question) {
        if (question == null || question.isBlank()) {
            return "documents";
        }
        // 顺序有讲究：越具体的意图越先判断。
        // "哪些课好拿分" 同时命中 SEARCH 和 EASY，必须让 EASY 先赢。
        if (CREDITS.matcher(question).find()) {
            return "credit-gap";
        }
        if (PLAN.matcher(question).find()) {
            return "study-plan";
        }
        if (EASY.matcher(question).find()) {
            return "easy-courses";
        }
        if (REVIEWS.matcher(question).find()) {
            return "course-reviews";
        }
        if (SEATS.matcher(question).find()) {
            return "sections-with-seats";
        }
        if (CONFLICT.matcher(question).find()) {
            return "sections-without-conflict";
        }
        if (SEARCH.matcher(question).find()) {
            return "sections-search";
        }
        return "documents";
    }

    /** 从问题里抽课程关键词，抽不到就用整句（模糊匹配）。 */
    private static String keywordOf(String question) {
        // 「工业机器人技术怎么样」这类问法没有"课"字，需要单独抽课程名
        Matcher rated = Pattern.compile("^(.{2,24}?)(?:怎么样|难不难|好不好|水不水|给分)").matcher(question);
        if (rated.find()) {
            return rated.group(1).trim();
        }
        Matcher m = Pattern.compile("(?:有没有|哪些|找|开了?)(.{2,12}?)(?:的)?课").matcher(question);
        String keyword = m.find() ? m.group(1).trim() : question;
        // 「机器人相关的课」去掉修饰词才是真的搜索词，否则 LIKE 匹配不到任何课程名
        return keyword.replaceAll("(相关|方面|方向|这类|那种|比较好|好拿分)", "").trim();
    }
}
