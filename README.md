# AI 知识库：学生选课助手

> 不是「RAG 知识库」，也不是「选课系统」。
> 是**把文档、业务数据、主观评价三条链路合起来回答学生问题**的助手。

## 它能回答什么

| 学生问 | 走哪条路 | 输出 |
|---|---|---|
| 休学申请表要谁签字 | 文档检索 | 教务处流程原文 |
| 哪些课还有名额 | 业务库 | 课程 + 余量 + 上课时间 |
| 什么时间段适合我 | 业务库 + 冲突计算 | 已排除撞课的选项 |
| 我还差多少学分 | 业务库 | 分模块缺口 + 补课建议 |
| 哪些课好拿分 | 评价库 | 推荐度/难度排名 |
| 工业机器人技术怎么样 | 评价库 | 评分 + 学生评论 |
| **帮我排一下下学期的课** | **三者组合** | **可解释的选课方案** |

## 三条链路的边界

这是设计里最重要的一件事——**分清楚每条链路能答什么，比把任何一条做到极致都重要**。

| 链路 | 数据量 | 能答 | 答不了 |
|---|---|---|---|
| 文档 | 43 篇 / 2314 块 | 规定、流程、条件 | 余量、冲突、评价 |
| 业务库 | 56 门课 / 71 个班 | 名额、时间、学分 | 好不好过、老师怎么样 |
| 评价库 | 414 条评价 | 难度、推荐度、口碑 | 必须有人用才有价值 |

## 快速启动

```powershell
# 1. 依赖：MySQL 8（端口 3308）、Redis、Elasticsearch 8.15（端口 9200）
docker run -d --name aikb-mysql -p 3308:3306 -e MYSQL_ROOT_PASSWORD=aikb-local-only -e MYSQL_DATABASE=ai_knowledge_base mysql:8.4
docker run -d --name aikb-es -p 9200:9200 -e discovery.type=single-node -e 'xpack.security.enabled=false' docker.elastic.co/elasticsearch/elasticsearch:8.15.5

# 2. 建表
mysql -h127.0.0.1 -P3308 -uroot -paikb-local-only ai_knowledge_base < docs/schema.sql
mysql -h127.0.0.1 -P3308 -uroot -paikb-local-only ai_knowledge_base < docs/migration-feedback.sql
mysql -h127.0.0.1 -P3308 -uroot -paikb-local-only ai_knowledge_base < docs/migration-visibility.sql
mysql -h127.0.0.1 -P3308 -uroot -paikb-local-only ai_knowledge_base < docs/migration-reviews.sql

# 3. 导入语料
py -3 scripts/import_corpus.py --dir corpus --strategy paragraph

# 4. 生成模拟课表与评价
py -3 scripts/seed_sections.py
mysql ... -e "source docs/seed-sections.sql"

# 5. 启动
mvn -DskipTests package
java -jar target/ai-knowledge-base-0.0.1-SNAPSHOT.jar `
  --spring.datasource.url="jdbc:mysql://localhost:3308/ai_knowledge_base?..." `
  --spring.datasource.username=root --spring.datasource.password=aikb-local-only `
  --app.embedding.provider=tfidf --app.elasticsearch.enabled=true `
  --app.demo-student-id=10001
```

无 embedding 服务时用 `--app.embedding.provider=tfidf`，能跑通全链路；
接 bge 需要 model-server（见 `model-server/`）。

## 接口

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/api/qa/smart?q=&term=&enrolled=` | **智能问答（自动路由）** |
| GET | `/api/qa/attribution?days=30` | 失败归因分布 |
| POST | `/api/qa/{logId}/feedback` | 反馈评价 |
| POST | `/api/courses/{id}/reviews` | 提交课程评价（需修过） |
| GET | `/api/courses/easy` | 好拿分排名 |
| POST | `/api/doc/upload` | 上传文档 |
| POST | `/api/doc/{id}/parse?strategy=` | 解析（自动增量索引） |
| PUT | `/api/doc/{id}/visibility` | 设置可见性 |
| GET | `/api/search/compare?q=` | 三策略对比（vector/bm25/rrf） |

## 文档索引

**核心设计**
| 文档 | 内容 |
|---|---|
| [docs/smart-routing.md](docs/smart-routing.md) | 路由：什么问题走哪条链路 |
| [docs/schedule-planner.md](docs/schedule-planner.md) | 选课规划器：三层约束 + 贪心 |
| [docs/credit-and-seed.md](docs/credit-and-seed.md) | 学分缺口 + 机械专业课程体系 |
| [docs/course-reviews.md](docs/course-reviews.md) | 评价：好拿分指数 + 样本门槛 |

**检索与索引**
| 文档 | 内容 |
|---|---|
| [docs/retrieval-comparison.md](docs/retrieval-comparison.md) | vector/bm25/rrf 对比 |
| [docs/sentence-window.md](docs/sentence-window.md) | 句子窗口（对标 LlamaIndex，实测不如段落） |
| [docs/incremental-index.md](docs/incremental-index.md) | 增量索引（15s → 1.3s） |
| [docs/access-control.md](docs/access-control.md) | 文档级权限 |

**评测**
| 文档 | 内容 |
|---|---|
| [docs/real-questions.md](docs/real-questions.md) | **28 条真实问题，BM25 反超，46% 能答** |
| [docs/eval-v2.md](docs/eval-v2.md) | 评测集 v2 及其偏差 |
| [docs/feedback-loop.md](docs/feedback-loop.md) | 四种归因闭环 |

**语料**
| 文档 | 内容 |
|---|---|
| [corpus/README.md](corpus/README.md) | 目录规范、命名、规模参考 |

## 实测数据汇总

| 项 | 数字 |
|---|---|
| 语料 | 43 篇 / 9.8 MB / 2314 块 |
| 增量索引 | 15 秒 → **1.3 秒**（11.7 倍） |
| 检索（真实问题） | BM25 69.2% > RRF 61.5% > vector 53.8% |
| 真实问题覆盖率 | **46%**（13/28 可答） |
| 课程数据 | 56 门 / 71 班 / 100 时段 |
| 评价数据 | 414 条 / 56 门课 |
| 测试 | 64 通过 |

## 已知限制

| 限制 | 影响 |
|---|---|
| **没有真实认证** | `CurrentUser` 是配置项，不是授权依据；评价可被冒充 |
| **课程数据是模拟的** | 课程名真实，教师/容量/时间是生成的 |
| **评价数据是模拟的** | 414 条全部 seed 生成，证明机制不通口碑 |
| 关键词路由 | 覆盖不了同义改写（「能不能挤进去」会走错分支） |
| 快照有延迟 | 余量数据可能滞后，选课高峰会误导学生 |
| 没有学期分配 | 规划器只能按名称排除毕业设计 |
| 前端原始 | 接口全通，界面还是初始页面 |

## 这个项目证明了什么

1. **评测方法决定了能看见什么**：用自己编的问题测，三种检索策略都是 85.7%；用真实问题测，BM25 反超、覆盖率只剩 46%。同一个系统，两套评测，两种结论。
2. **承认边界比做到极致重要**：文档检索把召回做到 90% 也答不了「哪些课还有名额」——那不是检索的问题。
3. **增量不是优化，是可用性**：3 个文档时全量重建 15 秒能忍，300 个文档时 20 分钟没人用。
