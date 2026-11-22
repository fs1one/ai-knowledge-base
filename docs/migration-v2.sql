-- 老库增量迁移：只补新增表，不删除、不清空任何业务数据。
-- Day1~Day8 已包含 doc/chunk/qa_log/eval_case 及 anchor 字段，无需重复 ALTER。
USE ai_knowledge_base;

CREATE TABLE IF NOT EXISTS agent_note (
  id BIGINT NOT NULL AUTO_INCREMENT,
  session_id VARCHAR(64) NOT NULL,
  title VARCHAR(255) NOT NULL,
  content TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_session_created (session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent写笔记工具产出';

-- 极早期环境若缺 qa_log，可通过本段补齐；已存在时不会改动原表。
CREATE TABLE IF NOT EXISTS qa_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  question VARCHAR(1000) NOT NULL,
  answer TEXT NOT NULL,
  cited_chunk_ids VARCHAR(255) NULL,
  latency_ms INT NOT NULL DEFAULT 0,
  token_in INT NOT NULL DEFAULT 0,
  token_out INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_created (created_at),
  KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
