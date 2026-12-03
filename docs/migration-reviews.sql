-- 课程评价：回答「哪些课好拿分」「老师怎么样」「难不难」
CREATE TABLE IF NOT EXISTS kb_course_reviews (
  id BIGINT NOT NULL AUTO_INCREMENT,
  course_id BIGINT NOT NULL,
  section_id BIGINT NULL COMMENT '可选，针对具体教学班',
  student_id BIGINT NOT NULL,
  rating TINYINT NOT NULL COMMENT '综合推荐度 1-5',
  difficulty TINYINT NOT NULL COMMENT '难度 1-5，越大越难',
  workload TINYINT NOT NULL COMMENT '作业量 1-5',
  comment VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_review_student (course_id, student_id) COMMENT '一人一课一评，防刷',
  KEY idx_review_course (course_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课程评价（学生提交）';
