-- 延迟与成本度量：qa_log 扩展路由与分段耗时
ALTER TABLE qa_log
  ADD COLUMN route VARCHAR(32) NULL COMMENT '路由分支：documents / sections-with-seats / study-plan ...',
  ADD COLUMN embed_ms INT NOT NULL DEFAULT 0 COMMENT '向量化耗时',
  ADD COLUMN retrieval_ms INT NOT NULL DEFAULT 0 COMMENT '检索耗时',
  ADD COLUMN structured_ms INT NOT NULL DEFAULT 0 COMMENT '结构化查询耗时';

CREATE INDEX idx_qa_log_route ON qa_log (route, created_at);
