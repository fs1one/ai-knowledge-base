-- 问答反馈闭环：记录用户评价，并归因失败类型
-- 目的：回答「这条答错，是没召回、排序低，还是生成错」
ALTER TABLE qa_log
  ADD COLUMN feedback TINYINT NOT NULL DEFAULT 0 COMMENT '0未评 1有用 -1无用',
  ADD COLUMN correct_chunk_id BIGINT NULL COMMENT '用户指认的正确答案来源块，可选',
  ADD COLUMN attribution VARCHAR(32) NULL COMMENT 'RETRIEVAL_EMPTY/RETRIEVAL_MISS/RANKING_LOW/GENERATION_ERROR/UNKNOWN',
  ADD COLUMN feedback_note VARCHAR(500) NULL,
  ADD COLUMN retry_count INT NOT NULL DEFAULT 0 COMMENT '同一问题被重复提问次数，高频说明语料有洞';

CREATE INDEX idx_qa_log_feedback ON qa_log (feedback, created_at);
CREATE INDEX idx_qa_log_attribution ON qa_log (attribution, created_at);
