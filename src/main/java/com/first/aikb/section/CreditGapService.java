package com.first.aikb.section;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 学分缺口：回答「我还差多少学分」。
 * <p>
 * 这个问题文档检索永远答不了——培养方案 PDF 只写「专业核心要求 40 学分」，
 * 学生已修多少要查成绩。两个数据合起来才是答案。
 * <p>
 * 真实系统里模块划分来自培养方案（一门课可能属于多个模块），这里简化成单模块。
 */
@Service
public class CreditGapService {

    /** 一个模块的缺口。 */
    public record ModuleGap(String module, BigDecimal required, BigDecimal earned, BigDecimal gap) {}

    /** 总体情况：缺口 + 最该补的方向。 */
    public record CreditReport(long studentId, String majorCode, BigDecimal totalRequired,
                               BigDecimal totalEarned, BigDecimal totalGap,
                               List<ModuleGap> gaps, String advice) {}

    private final JdbcTemplate db;

    public CreditGapService(JdbcTemplate db) {
        this.db = db;
    }

    public CreditReport report(long studentId, String majorCode) {
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT r.module, r.required_credits,
                       COALESCE(c.earned_credits, 0) AS earned
                FROM kb_credit_requirements r
                LEFT JOIN kb_student_credits c ON c.module = r.module AND c.student_id = ?
                WHERE r.major_code = ?
                """, studentId, majorCode);
        if (rows.isEmpty()) {
            throw new IllegalStateException("没有专业 " + majorCode + " 的学分要求，先导入培养方案");
        }

        List<ModuleGap> gaps = new ArrayList<>();
        BigDecimal totalRequired = BigDecimal.ZERO;
        BigDecimal totalEarned = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            BigDecimal required = toDecimal(row.get("required_credits"));
            BigDecimal earned = toDecimal(row.get("earned"));
            gaps.add(new ModuleGap(String.valueOf(row.get("module")), required, earned,
                    required.subtract(earned).max(BigDecimal.ZERO)));
            totalRequired = totalRequired.add(required);
            totalEarned = totalEarned.add(earned);
        }
        // 缺口大的排前面：这是「下一步该补什么」的直接依据
        gaps.sort((a, b) -> b.gap().compareTo(a.gap()));

        return new CreditReport(studentId, majorCode, totalRequired, totalEarned,
                totalRequired.subtract(totalEarned).max(BigDecimal.ZERO), gaps, advise(gaps));
    }

    /** 建议只基于数据，不编：缺口最大的模块 + 该模块还有余量的课。 */
    private String advise(List<ModuleGap> gaps) {
        ModuleGap worst = gaps.stream().filter(g -> g.gap().signum() > 0)
                .findFirst().orElse(null);
        if (worst == null) {
            return "各模块学分已满足，注意核对毕业审核的其他要求";
        }
        int candidates = db.queryForObject("""
                SELECT COUNT(*) FROM kb_sections s JOIN kb_courses c ON c.id = s.course_id
                WHERE c.module = ? AND s.capacity > s.selected_count
                """, Integer.class, worst.module());
        var advice = new LinkedHashMap<String, Object>();
        advice.put("module", worst.module());
        advice.put("gap", worst.gap());
        advice.put("availableSections", candidates);
        return String.format("优先补「%s」：还差 %s 学分，当前有 %d 个班还有余量",
                worst.module(), worst.gap().stripTrailingZeros().toPlainString(), candidates);
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }
}
