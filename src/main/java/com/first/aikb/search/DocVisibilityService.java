package com.first.aikb.search;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 文档可见性：决定一次检索能看到哪些文档。
 * <p>
 * <b>过滤必须发生在检索阶段，不能只在展示时裁剪</b>——否则 top-k 里塞满无权访问的文档，
 * 用户什么也拿不到；更糟的是，答案可能基于他看不到的内容生成，无法溯源。
 * <p>
 * 三种可见性：
 * <ul>
 *   <li>{@code public} —— 所有人可见；</li>
 *   <li>{@code team}   —— 同团队可见（按 team_id）；</li>
 *   <li>{@code private} —— 仅上传者可见。</li>
 * </ul>
 * 真实企业产品还会有 ACL 列表和部门树，这里保留最小可用的三档。
 */
@Service
public class DocVisibilityService {
    /** 未登录时的默认用户；真实系统应拒绝匿名检索。 */
    public static final long ANONYMOUS = 0L;

    private final JdbcTemplate db;

    public DocVisibilityService(JdbcTemplate db) {
        this.db = db;
    }

    /**
     * 该用户可见的文档 id 集合。
     * <p>
     * 返回 null 表示「全部可见」（全 public 时无需逐条过滤，省一次集合查找）。
     */
    public Set<Long> visibleDocIds(long userId) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, visibility, user_id, team_id FROM doc WHERE status = 2");
        Set<Long> allowed = new HashSet<>();
        boolean everything = true;
        for (Map<String, Object> row : rows) {
            long docId = ((Number) row.get("id")).longValue();
            String visibility = String.valueOf(row.get("visibility"));
            long ownerId = row.get("user_id") == null ? 0L : ((Number) row.get("user_id")).longValue();
            Object teamId = row.get("team_id");

            if ("public".equals(visibility) || ownerId == userId) {
                allowed.add(docId);
                continue;
            }
            everything = false;
            if ("team".equals(visibility) && teamId != null && inSameTeam(userId, ((Number) teamId).longValue())) {
                allowed.add(docId);
            }
        }
        return everything ? null : allowed;
    }

    /** 团队归属：当前用 doc.team_id 与用户团队比较，用户团队信息预留为配置。 */
    private boolean inSameTeam(long userId, long teamId) {
        List<Long> teams = db.queryForList(
                "SELECT team_id FROM user_team WHERE user_id = ?", Long.class, userId);
        return teams.contains(teamId);
    }

    /** 设置可见性；private 只能本人、team 需匹配 team_id、public 全员可见。 */
    public void update(long docId, String visibility, Long teamId) {
        String mode = visibility == null ? "public" : visibility.trim().toLowerCase();
        if (!List.of("private", "team", "public").contains(mode)) {
            throw new IllegalArgumentException("不支持的可见性：" + visibility + "（可选 private / team / public）");
        }
        if ("team".equals(mode) && teamId == null) {
            throw new IllegalArgumentException("team 可见性必须指定 teamId");
        }
        db.update("UPDATE doc SET visibility = ?, team_id = ? WHERE id = ?", mode,
                "team".equals(mode) ? teamId : null, docId);
    }

    /** 是否允许该用户查看这个文档（详情、删除等单文档操作使用）。 */
    public boolean canRead(long userId, long docId) {
        Set<Long> allowed = visibleDocIds(userId);
        return allowed == null || allowed.contains(docId);
    }
}
