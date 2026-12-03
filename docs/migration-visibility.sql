-- 多用户与文档级权限
-- 企业知识库的硬需求：不同人看到不同文档，且过滤必须发生在检索阶段
ALTER TABLE doc
  ADD COLUMN visibility VARCHAR(16) NOT NULL DEFAULT 'public' COMMENT 'private/team/public',
  ADD COLUMN team_id BIGINT NULL COMMENT 'team 可见性时的团队 id';

CREATE INDEX idx_doc_visibility ON doc (visibility, user_id);

-- 用户与团队归属（最小实现；真实系统的用户体系来自 SSO/LDAP）
CREATE TABLE IF NOT EXISTS user_team (
  user_id BIGINT NOT NULL,
  team_id BIGINT NOT NULL,
  PRIMARY KEY (user_id, team_id),
  KEY idx_user_team_team (team_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;