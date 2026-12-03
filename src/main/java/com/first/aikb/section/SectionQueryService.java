package com.first.aikb.section;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 选课系统的结构化数据查询。
 * <p>
 * 这个类存在的理由：知识库能回答「休学怎么办」，但回答不了「我该选什么课」——
 * 前者是文档问题，后者是数据问题。评测里 54% 的问题答不了，根因就在这里。
 * <p>
 * 数据来源是选课系统的 {@code kb_sections / kb_meetings / kb_courses} 快照表，
 * 由同步脚本定期刷新。真实部署应该走服务间调用，这里用快照是为了让两个项目能独立跑。
 */
@Service
public class SectionQueryService {

    /** 一门可选的课：课程信息 + 余量 + 上课时间。 */
    public record SectionOption(long sectionId, String courseCode, String courseTitle, String teacher,
                                String location, int capacity, int remaining, String schedule) {}

    /** 一个上课时段。 */
    public record Slot(int dayOfWeek, int startPeriod, int endPeriod) {
        public String label() {
            return String.format("周%s 第%d-%d节", "一二三四五六日".charAt(Math.max(0, Math.min(6, dayOfWeek - 1))),
                    startPeriod, endPeriod);
        }

        public boolean overlaps(Slot other) {
            return dayOfWeek == other.dayOfWeek
                    && startPeriod < other.endPeriod
                    && endPeriod > other.startPeriod;
        }
    }

    private final JdbcTemplate db;

    public SectionQueryService(JdbcTemplate db) {
        this.db = db;
    }

    /** 还有余量的课，按余量从多到少。 */
    public List<SectionOption> withSeats(String term, int minSeats, int limit) {
        int want = Math.max(1, Math.min(limit, 50));
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT s.id, c.code, c.title, s.teacher, s.location, s.capacity, s.selected_count,
                       s.capacity - s.selected_count AS remaining
                FROM kb_sections s JOIN kb_courses c ON c.id = s.course_id
                WHERE s.term_code = ? AND s.capacity - s.selected_count >= ?
                ORDER BY remaining DESC, s.id
                LIMIT ?
                """, term, Math.max(1, minSeats), want);
        return rows.stream().map(row -> toOption(row, schedules(((Number) row.get("id")).longValue())))
                .toList();
    }

    /**
     * 与「已选课程」时间不冲突的课。
     * <p>
     * 这是学生问「什么时间段适合我」的真实答案：不是给他一堆时间表，而是筛掉撞课的。
     */
    public List<SectionOption> withoutConflict(String term, List<Long> enrolledSectionIds, int limit) {
        int want = Math.max(1, Math.min(limit, 50));
        List<Slot> busy = new ArrayList<>();
        for (Long id : enrolledSectionIds) {
            busy.addAll(schedules(id));
        }
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT s.id, c.code, c.title, s.teacher, s.location, s.capacity, s.selected_count,
                       s.capacity - s.selected_count AS remaining
                FROM kb_sections s JOIN kb_courses c ON c.id = s.course_id
                WHERE s.term_code = ? AND s.capacity - s.selected_count > 0
                ORDER BY remaining DESC, s.id
                LIMIT 200
                """, term);
        List<SectionOption> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long sectionId = ((Number) row.get("id")).longValue();
            if (enrolledSectionIds.contains(sectionId)) {
                continue;
            }
            List<Slot> slots = schedules(sectionId);
            boolean conflict = slots.stream().anyMatch(slot -> busy.stream().anyMatch(slot::overlaps));
            if (conflict) {
                continue;
            }
            result.add(toOption(row, slots));
            if (result.size() >= want) {
                break;
            }
        }
        return result;
    }

    /** 某门课的上课时段。 */
    public List<Slot> schedules(long sectionId) {
        return db.query("""
                SELECT day_of_week, start_period, end_period FROM kb_meetings WHERE section_id = ?
                ORDER BY day_of_week, start_period
                """, (rs, i) -> new Slot(rs.getInt("day_of_week"), rs.getInt("start_period"), rs.getInt("end_period")),
                sectionId);
    }

    /** 按课程名/教师模糊找课。 */
    public List<SectionOption> search(String term, String keyword, int limit) {
        int want = Math.max(1, Math.min(limit, 30));
        String like = "%" + (keyword == null ? "" : keyword.trim()) + "%";
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT s.id, c.code, c.title, s.teacher, s.location, s.capacity, s.selected_count,
                       s.capacity - s.selected_count AS remaining
                FROM kb_sections s JOIN kb_courses c ON c.id = s.course_id
                WHERE s.term_code = ? AND (c.title LIKE ? OR c.code LIKE ? OR s.teacher LIKE ?)
                ORDER BY remaining DESC, s.id LIMIT ?
                """, term, like, like, like, want);
        return rows.stream().map(row -> toOption(row, schedules(((Number) row.get("id")).longValue())))
                .toList();
    }

    private static SectionOption toOption(Map<String, Object> row, List<Slot> slots) {
        String schedule = slots.isEmpty() ? "未排课" : String.join("、", slots.stream().map(Slot::label).toList());
        return new SectionOption(
                ((Number) row.get("id")).longValue(),
                String.valueOf(row.get("code")),
                String.valueOf(row.get("title")),
                String.valueOf(row.get("teacher")),
                String.valueOf(row.get("location")),
                ((Number) row.get("capacity")).intValue(),
                ((Number) row.get("remaining")).intValue(),
                schedule);
    }
}
