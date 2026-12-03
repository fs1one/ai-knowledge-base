package com.first.aikb.section;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 课程评价：回答「哪些课好拿分」「老师怎么样」「难不难」。
 * <p>
 * 这三个问题是真实学生问得最多的，而任何教务处文档都不会有答案——它是主观数据，
 * 只能靠学生自己积累。这也是知识库唯一必须「有人用才有价值」的部分。
 * <p>
 * 聚合口径：
 * <ul>
 *   <li><b>给分松紧</b> = rating（推荐度）高 + difficulty（难度）低；</li>
 *   <li><b>作业多少</b> = workload；</li>
 *   <li>样本少于 3 条不参与排名——一条差评能毁掉一门课，样本太少没有参考价值。</li>
 * </ul>
 */
@Service
public class CourseReviewService {
    /** 参与推荐排名的最少评价数。 */
    private static final int MIN_SAMPLES = 3;

    /** 一门课的评价汇总。 */
    public record CourseRating(long courseId, String courseCode, String courseTitle,
                               double rating, double difficulty, double workload,
                               int sampleCount, List<String> highlights) {
        /** 好拿分指数：推荐度高、难度低。范围 -4 ~ 4，越大越好。 */
        public double easiness() {
            return rating - difficulty;
        }
    }

    private final JdbcTemplate db;

    public CourseReviewService(JdbcTemplate db) {
        this.db = db;
    }

    /** 提交一条评价；同一学生对同一门课只保留一条（更新）。 */
    @Transactional
    public void submit(long courseId, Long sectionId, long studentId,
                       int rating, int difficulty, int workload, String comment) {
        if (rating < 1 || rating > 5 || difficulty < 1 || difficulty > 5 || workload < 1 || workload > 5) {
            throw new IllegalArgumentException("评分必须在 1-5 之间");
        }
        // 产品红线：没修过这门课就不该评价。没有这条，评价可以被任意刷分，
        // 整个「好拿分排名」就失去意义。
        if (!hasTaken(studentId, courseId)) {
            throw new IllegalStateException("只有修过这门课的学生才能评价");
        }
        String text = comment == null ? null
                : (comment.strip().length() > 500 ? comment.strip().substring(0, 500) : comment.strip());
        db.update("""
                INSERT INTO kb_course_reviews (course_id, section_id, student_id, rating, difficulty, workload, comment)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE section_id = VALUES(section_id), rating = VALUES(rating),
                    difficulty = VALUES(difficulty), workload = VALUES(workload), comment = VALUES(comment),
                    created_at = CURRENT_TIMESTAMP
                """, courseId, sectionId, studentId, rating, difficulty, workload,
                text == null || text.isEmpty() ? null : text);
    }

    /** 该学生是否修过这门课（选课记录在 kb_enrollments）。 */
    private boolean hasTaken(long studentId, long courseId) {
        Integer count = db.queryForObject("""
                SELECT COUNT(*) FROM kb_enrollments e
                JOIN kb_sections s ON s.id = e.section_id
                WHERE e.student_id = ? AND s.course_id = ?
                """, Integer.class, studentId, courseId);
        return count != null && count > 0;
    }

    /** 某门课的评价汇总 + 样例评论。 */
    public CourseRating summary(long courseId) {
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT c.id, c.code, c.title,
                       AVG(r.rating) AS rating, AVG(r.difficulty) AS difficulty,
                       AVG(r.workload) AS workload, COUNT(*) AS samples
                FROM kb_courses c JOIN kb_course_reviews r ON r.course_id = c.id
                WHERE c.id = ? GROUP BY c.id, c.code, c.title
                """, courseId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("课程 " + courseId + " 还没有评价");
        }
        Map<String, Object> row = rows.get(0);
        return new CourseRating(courseId, String.valueOf(row.get("code")), String.valueOf(row.get("title")),
                toDouble(row.get("rating")), toDouble(row.get("difficulty")), toDouble(row.get("workload")),
                ((Number) row.get("samples")).intValue(), highlights(courseId));
    }

    /**
     * 好拿分的课：推荐度高、难度低，样本数达标才参与排名。
     * <p>
     * 用 rating - difficulty 排序而不是单独看评分——一门 5 星但难到挂科的课，不是学生想要的。
     */
    public List<CourseRating> easiestCourses(int limit) {
        int want = Math.max(1, Math.min(limit, 20));
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT c.id, c.code, c.title,
                       AVG(r.rating) AS rating, AVG(r.difficulty) AS difficulty,
                       AVG(r.workload) AS workload, COUNT(*) AS samples
                FROM kb_courses c JOIN kb_course_reviews r ON r.course_id = c.id
                GROUP BY c.id, c.code, c.title
                HAVING COUNT(*) >= ?
                ORDER BY (AVG(r.rating) - AVG(r.difficulty)) DESC, COUNT(*) DESC
                LIMIT ?
                """, MIN_SAMPLES, want);
        List<CourseRating> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            result.add(new CourseRating(id, String.valueOf(row.get("code")), String.valueOf(row.get("title")),
                    toDouble(row.get("rating")), toDouble(row.get("difficulty")), toDouble(row.get("workload")),
                    ((Number) row.get("samples")).intValue(), highlights(id)));
        }
        return result;
    }

    /** 按课程名找评价（学生问「XX课怎么样」）。 */
    public List<CourseRating> search(String keyword, int limit) {
        int want = Math.max(1, Math.min(limit, 10));
        String like = "%" + (keyword == null ? "" : keyword.trim()) + "%";
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT c.id, c.code, c.title,
                       AVG(r.rating) AS rating, AVG(r.difficulty) AS difficulty,
                       AVG(r.workload) AS workload, COUNT(*) AS samples
                FROM kb_courses c JOIN kb_course_reviews r ON r.course_id = c.id
                WHERE c.title LIKE ? OR c.code LIKE ?
                GROUP BY c.id, c.code, c.title
                ORDER BY COUNT(*) DESC LIMIT ?
                """, like, like, want);
        List<CourseRating> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            result.add(new CourseRating(id, String.valueOf(row.get("code")), String.valueOf(row.get("title")),
                    toDouble(row.get("rating")), toDouble(row.get("difficulty")), toDouble(row.get("workload")),
                    ((Number) row.get("samples")).intValue(), highlights(id)));
        }
        return result;
    }

    /** 取几条有内容的评论作为样例，最多 3 条。 */
    private List<String> highlights(long courseId) {
        return db.queryForList("""
                SELECT comment FROM kb_course_reviews
                WHERE course_id = ? AND comment IS NOT NULL AND CHAR_LENGTH(comment) >= 8
                ORDER BY created_at DESC LIMIT 3
                """, String.class, courseId);
    }

    private static double toDouble(Object value) {
        return value == null ? 0 : ((Number) value).doubleValue();
    }

    /** 给前端/接口用的字段序列化。 */
    public Map<String, Object> describe(CourseRating rating) {
        var map = new LinkedHashMap<String, Object>();
        map.put("courseId", rating.courseId());
        map.put("course", rating.courseCode() + " " + rating.courseTitle());
        map.put("rating", Math.round(rating.rating() * 10) / 10.0);
        map.put("difficulty", Math.round(rating.difficulty() * 10) / 10.0);
        map.put("workload", Math.round(rating.workload() * 10) / 10.0);
        map.put("easiness", Math.round(rating.easiness() * 10) / 10.0);
        map.put("samples", rating.sampleCount());
        map.put("comments", rating.highlights());
        return map;
    }
}
