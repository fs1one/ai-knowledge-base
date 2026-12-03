-- AI Knowledge Base 全新环境初始化脚本。
-- 可重复执行：只建库、建表，不删文档、不清空评测集，也不执行无条件 ALTER。
CREATE DATABASE IF NOT EXISTS ai_knowledge_base
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE ai_knowledge_base;

CREATE TABLE IF NOT EXISTS doc (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL COMMENT '上传者；当前单机演示固定为1',
  name VARCHAR(255) NOT NULL COMMENT '原始文件名',
  stored_name VARCHAR(64) NULL COMMENT 'UUID磁盘文件名',
  size BIGINT NOT NULL DEFAULT 0,
  chunk_count INT NOT NULL DEFAULT 0,
  strategy VARCHAR(16) NOT NULL DEFAULT 'fixed' COMMENT 'fixed/paragraph',
  status TINYINT NOT NULL DEFAULT 0 COMMENT '0待解析 1解析中 2完成 3失败',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档';

CREATE TABLE IF NOT EXISTS chunk (
  id BIGINT NOT NULL AUTO_INCREMENT,
  doc_id BIGINT NOT NULL,
  seq INT NOT NULL,
  strategy VARCHAR(16) NOT NULL DEFAULT 'fixed',
  content TEXT NOT NULL,
  char_count INT NOT NULL DEFAULT 0,
  embedding_json JSON NULL COMMENT 'TF-IDF稀疏JSON或Base64稠密向量JSON字符串',
  embedding_model VARCHAR(64) NULL COMMENT '模型指纹，防止混用不同模型向量',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_doc_strategy_seq (doc_id, strategy, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档分块';

CREATE TABLE IF NOT EXISTS qa_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  question VARCHAR(1000) NOT NULL,
  answer TEXT NOT NULL COMMENT '模型原始答案，便于审计拒答归一前后的差异',
  cited_chunk_ids VARCHAR(255) NULL COMMENT '本次检索命中的chunk id，不代表逐句引用',
  latency_ms INT NOT NULL DEFAULT 0,
  token_in INT NOT NULL DEFAULT 0,
  token_out INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  feedback TINYINT NOT NULL DEFAULT 0 COMMENT '0未评 1有用 -1无用',
  correct_chunk_id BIGINT NULL,
  attribution VARCHAR(32) NULL,
  feedback_note VARCHAR(500) NULL,
  retry_count INT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_created (created_at),
  KEY idx_user_created (user_id, created_at),
  KEY idx_qa_log_feedback (feedback, created_at),
  KEY idx_qa_log_attribution (attribution, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RAG与Agent问答审计';

CREATE TABLE IF NOT EXISTS eval_case (
  id BIGINT NOT NULL AUTO_INCREMENT,
  question VARCHAR(1000) NOT NULL,
  expected_chunk_id BIGINT NULL COMMENT '由anchor反查的缓存，重建后需回填',
  anchor VARCHAR(120) NULL COMMENT '期望块中的稳定原文',
  answerable TINYINT(1) NOT NULL DEFAULT 1,
  note VARCHAR(500) NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='30条RAG评测用例';

CREATE TABLE IF NOT EXISTS agent_note (
  id BIGINT NOT NULL AUTO_INCREMENT,
  session_id VARCHAR(64) NOT NULL,
  title VARCHAR(255) NOT NULL,
  content TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_session_created (session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent写笔记工具产出';
