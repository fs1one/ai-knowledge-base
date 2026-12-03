package com.first.aikb.section;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 选课规划：给定学生和学期，产出一份「补缺口 + 不撞课 + 课不太难」的组合。
 * <p>
 * 三个约束的优先级是明确的：
 * <ol>
 *   <li><b>hard</b>：时间不冲突、课程没修过、还有余量——违反任何一条这个组合就不能用；</li>
 *   <li><b>hard</b>：学分填满缺口——这是学生来问的目的；</li>
 *   <li><b>soft</b>：同等条件下优先「好拿分」的（推荐度高、难度低）。</li>
 * </ol>
 * 用贪心而不是求最优解：真实排课是 NP-hard，贪心能给出「够好且可解释」的方案，
 * 而且每一门为什么被选进来都能说清楚——这比一个黑箱最优解更有用。
 */
@Service
public class SchedulePlannerService {

    /** 一节课在方案里的样子。 */
    public record PlanItem(long sectionId, long courseId, String course, double credits,
                           String module, String schedule, Double easiness, String reason) {}

    /** 一份完整方案。 */
    public record StudyPlan(List<PlanItem> items, double plannedCredits,
                            Map<String, BigDecimal> remainingGap, List<String> notes) {}

    private final JdbcTemplate db;
    private final CreditGapService creditGap;
    private final SectionQueryService sections;

    public SchedulePlannerService(JdbcTemplate db, CreditGapService creditGap, SectionQueryService sections) {
        this.db = db;
        this.creditGap = creditGap;
        this.sections = sections;
    }

    /**
     * @param maxCourses 本次最多推荐几门，防止一口气给出 20 门
     */
    public StudyPlan plan(long studentId, String majorCode, String term, int maxCourses) {
        int limit = Math.max(1, Math.min(maxCourses, 12));
        var report = creditGap.report(studentId, majorCode);

        List<Long> enrolled = db.queryForList(
                "SELECT section_id FROM kb_enrollments WHERE student_id = ?", Long.class, studentId);
        Set<Long> enrolledCourses = new HashSet<>(db.queryForList("""
                SELECT DISTINCT s.course_id FROM kb_enrollments e
                JOIN kb_sections s ON s.id = e.section_id WHERE e.student_id = ?
                """, Long.class, studentId));

        // 已占用的时间段，用于冲突判断
        List<SectionQueryService.Slot> busy = new ArrayList<>();
        for (Long sectionId : enrolled) {
            busy.addAll(sections.schedules(sectionId));
        }

        var notes = new ArrayList<String>();
        var items = new ArrayList<PlanItem>();
        // 同一门课可能有多个班，方案里只能出现一次
        var pickedCourses = new HashSet<Long>();
        // 每日课数上限：不加这条，贪心会把课全塞进时段最宽松的那几天
        var perDay = new java.util.HashMap<Integer, Integer>();
        final int maxPerDay = 3;
        var remaining = new LinkedHashMap<String, BigDecimal>();
        double planned = 0;

        // 缺口大的模块先补——这是学生最该优先解决的
        for (var gap : report.gaps()) {
            if (gap.gap().signum() <= 0) {
                continue;
            }
            remaining.put(gap.module(), gap.gap());
            for (Map<String, Object> row : candidates(gap.module(), term, enrolledCourses)) {
                if (items.size() >= limit || remaining.get(gap.module()).signum() <= 0) {
                    break;
                }
                long sectionId = ((Number) row.get("section_id")).longValue();
                long courseId = ((Number) row.get("course_id")).longValue();
                double credits = ((Number) row.get("credits")).doubleValue();

                if (pickedCourses.contains(courseId)) {
                    continue;   // 同一门课的第二个班，跳过
                }
                // 别为了补 3 个学分塞一门 12 学分的毕业设计：超出缺口 2 学分以上就不要
                if (credits > remaining.get(gap.module()).doubleValue() + 2) {
                    continue;
                }

                var slots = sections.schedules(sectionId);
                boolean conflict = slots.stream().anyMatch(slot -> busy.stream().anyMatch(slot::overlaps));
                if (conflict) {
                    continue;
                }
                // 每天不超过 maxPerDay 门，避免方案看起来能用、实际排不出
                boolean tooCrowded = slots.stream().anyMatch(slot ->
                        perDay.getOrDefault(slot.dayOfWeek(), 0) + 1 > maxPerDay);
                if (tooCrowded) {
                    continue;
                }

                busy.addAll(slots);
                for (var slot : slots) {
                    perDay.merge(slot.dayOfWeek(), 1, Integer::sum);
                }
                pickedCourses.add(courseId);
                enrolledCourses.add(courseId);
                planned += credits;
                remaining.put(gap.module(), remaining.get(gap.module()).subtract(BigDecimal.valueOf(credits)));

                Double easiness = row.get("easiness") == null ? null : ((Number) row.get("easiness")).doubleValue();
                items.add(new PlanItem(sectionId, courseId,
                        row.get("code") + " " + row.get("title"), credits, gap.module(),
                        slots.isEmpty() ? "未排课" : String.join("、", slots.stream()
                                .map(SectionQueryService.Slot::label).toList()),
                        easiness, reason(credits, gap.module(), easiness)));
            }
            // 该模块没排满，说明可选课不够——如实告诉学生，而不是硬凑
            if (remaining.get(gap.module()).signum() > 0) {
                notes.add(String.format("「%s」还差 %s 学分，当前没有合适的课（余量/时间/未修约束下）",
                        gap.module(), remaining.get(gap.module()).stripTrailingZeros().toPlainString()));
            }
        }

        return new StudyPlan(items, planned, remaining, notes);
    }

    /**
     * 候选课：该模块、有余量、没修过；有评价的按 easiness 降序，没评价的排后面。
     */
    private List<Map<String, Object>> candidates(String module, String term, Set<Long> excludeCourses) {
        String notIn = excludeCourses.isEmpty() ? "0"
                : excludeCourses.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse("0");
        return db.queryForList("""
                SELECT s.id AS section_id, c.id AS course_id, c.code, c.title, c.credits,
                       s.capacity - s.selected_count AS remaining,
                       (AVG(r.rating) - AVG(r.difficulty)) AS easiness
                FROM kb_sections s
                JOIN kb_courses c ON c.id = s.course_id
                LEFT JOIN kb_course_reviews r ON r.course_id = c.id
                WHERE s.term_code = ? AND c.module = ?
                  AND s.capacity > s.selected_count
                  AND c.id NOT IN (%s)
                  -- 毕业设计/论文只给最后一学年；kb_courses 没有年级字段，
                  -- 真实系统应查培养方案的学期分配，这里先按名称排除
                  AND c.title NOT LIKE '%%毕业设计%%'
                  AND c.title NOT LIKE '%%毕业论文%%'
                GROUP BY s.id, c.id, c.code, c.title, c.credits, s.capacity, s.selected_count
                ORDER BY (easiness IS NULL), easiness DESC, remaining DESC
                """.formatted(notIn), term, module);
    }

    /** 每门课为什么被选进来——方案要能解释，不能是黑箱。 */
    private static String reason(double credits, String module, Double easiness) {
        if (easiness == null) {
            return String.format("补 %s %.1f 学分（暂无评价）", module, credits);
        }
        return String.format("补 %s %.1f 学分，好拿分指数 %.1f", module, credits, easiness);
    }
}
