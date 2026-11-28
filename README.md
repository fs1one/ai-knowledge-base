# AI Knowledge Base

本地可运行的 RAG + Agent 项目：上传 TXT/Markdown → 两种切分 → TF-IDF / bge 向量 → Top-K / ES 混合检索 → 带检索来源的问答 → 多工具 Agent 与 MCP。

## 功能状态

- [x] TXT / Markdown 上传、解析、文档列表、分块查看、删除
- [x] 定长重叠与段落感知两种切分，Unicode 码点边界
- [x] TF-IDF 基线、bge-small-zh 语义向量、MySQL JSON 向量存储
- [x] 内存 Top-K、可选 Elasticsearch BM25 + 向量 RRF 混合检索
- [x] LLM 问答、固定拒答、SSE 事件流、问答日志、延迟与 token 统计
- [x] 30 条 RAG 用例；100 条 Agent 用例及自动/人工判分脚本
- [x] 4 个 Agent 工具：知识检索、书单查询、用量统计、写笔记
- [x] 有界短期记忆、最多 4 步编排、工具重试、失败降级
- [x] MCP JSON-RPC：`initialize`、`ping`、`tools/list`、`tools/call`
- [x] 单页演示、Dockerfile、Compose、本地模型服务

**明确边界**：当前是单用户学习/演示项目；不做角色权限、多租户、PDF/OCR、ANN 向量库和公网认证。来源后缀表示“检索命中”，不等于逐句引用证明。SSE 当前在完整生成后分段推送，不是模型逐 token 解码。

## 架构

```text
TXT/MD → Parser → fixed/paragraph Chunker → chunk(MySQL)
                                             ↓
                              TF-IDF 或 bge Embedding
                                             ↓
Question → RetrievalService ──→ ChunkIndex（内存余弦）
                    └────────→ ES BM25（可选）→ RRF 融合
                                             ↓
                               LLM → 拒答/引用清理 → qa_log

Agent → Planner → ToolExecutor（重试/退避）
                 ├─ knowledge_search
                 ├─ book_search
                 ├─ usage_stats
                 └─ write_note → agent_note
       → 短期记忆 → LLM 总结/降级 → 步骤轨迹与 token 统计
```

## 本地启动

前置：JDK 17+、Maven 3.9+、MySQL 8、Python 3.11+，以及本地 bge/Qwen 模型。不要把数据库密码或模型权重提交进仓库。

```powershell
cd D:\mywebapps\ai-knowledge-base
$env:DB_PASSWORD="你的MySQL密码"
# 全新库执行 docs/schema.sql；Day1~Day8 老库只需执行 docs/migration-v2.sql
# docs/eval-cases.sql 是“重置30条评测夹具”的脚本，会清空 eval_case，生产库不要执行。
scripts\dev-start.bat
mvn spring-boot:run
```

打开 `http://localhost:8081`。默认模型目录：

- `D:/mywebapps/.models/models--BAAI--bge-small-zh-v1.5`（脚本自动进入 snapshots 下的有效快照）
- `D:/mywebapps/.models/Qwen2.5-1.5B-Instruct`

可通过 `EMBED_MODEL`、`LLM_MODEL` 环境变量覆盖。book_search 默认访问 `http://localhost:8080/books`；该服务有 JWT 时配置 `BOOK_TOKEN`。

## Docker Compose

模型权重通过 volume 挂载，不写入镜像。默认账户和关闭 ES 安全只适用于本机 demo。

```powershell
cd D:\mywebapps\ai-knowledge-base
$env:DB_PASSWORD="仅本机使用的强密码"
docker compose up --build
```

启用 ES 混合检索：

```powershell
cd D:\mywebapps\ai-knowledge-base
$env:DB_PASSWORD="仅本机使用的强密码"
$env:ES_ENABLED="true"
docker compose --profile hybrid up --build
```

ES 就绪后重新调用 `POST /api/index/rebuild?strategy=paragraph`，把当前块写入 BM25 索引。公网发布还需要云服务器、反向代理、HTTPS、鉴权与限流；本仓库不伪装已经完成这些外部资源步骤。

## 核心接口

| 方法 | 路径 | 用途 |
|---|---|---|
| POST | `/api/doc/upload` | multipart `file`，仅 TXT/MD |
| GET | `/api/doc` | 文档列表 |
| POST | `/api/doc/{id}/parse?strategy=paragraph` | 解析切分 |
| GET | `/api/doc/{id}/chunks` | 查看真实分块 |
| DELETE | `/api/doc/{id}` | 删除文档、分块和索引 |
| POST | `/api/index/rebuild?strategy=paragraph` | 全量向量化并发布新内存索引 |
| GET | `/api/search?q=&topK=3` | Top-K / 混合检索 |
| GET/POST | `/api/qa` | 非流式问答 |
| GET | `/api/qa/stream?q=` | SSE：retrieval → token → done/error |
| POST | `/api/agent/chat` | `{message, sessionId}` 多步任务 |
| GET | `/api/agent/tools` | 工具与 JSON Schema |
| GET/DELETE | `/api/agent/memory/{sessionId}` | 查看/清除短期记忆 |
| POST | `/mcp` | MCP JSON-RPC 2.0 |

MCP 调用示例：

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"knowledge_search","arguments":{"query":"RAG 是什么","topK":3}}}
```

## 评测与实测基线

运行方式、指标分母、零分母处理和人工判分见 `docs/evaluation.md`。评测脚本不会编造数字；正式报告由真实 HTTP 响应生成。

```powershell
cd D:\mywebapps\ai-knowledge-base
python scripts/qa_eval.py --dry 3
python scripts/agent_eval.py --dry 3
python scripts/qa_eval.py --output docs/qa-eval-report
python scripts/agent_eval.py --output docs/agent-eval-report
```

历史检索对照（来自 `docs/day6.md`、`docs/day7.md` 的真实运行，不冒充本次复跑）：

| 配置 | recall@1 | recall@3 | MRR |
|---|---:|---:|---:|
| TF-IDF / 800 字 | 68.0% | 84.0% | 0.753 |
| bge-small-zh / 段落 400 字 | 72.0% | 92.0% | 0.800 |

本次端到端 QA 对照（本地 bge-small + Qwen2.5-1.5B，两阶段拒答，2026-11-28 复跑）：

| 指标 | 结果 |
|---|---:|
| 可答未拒率 | 22/25 = 88.0% |
| 拒答正确率 | 5/5 = 100% |
| 来源命中率 | 23/25 = 92.0% |
| 首条来源命中率 | 18/25 = 72.0% |
| P50 / P95 | 19.2s / 66.4s |

本次端到端 Agent 评测（100 条，2026-11-28 复跑）：

| 指标 | 结果 |
|---|---:|
| 工具选择正确率 | 100/100 = 100% |
| 任务完成率 | 97/100 = 97% |
| 知识检索完成 | 17/20（3 条为语料覆盖不足，非工具失败） |
| 书单 / 统计 / 笔记 / 多步 / 拒答 / 故障 | 各分类全通过 |
| P50 / P95 | 40ms / 48.9s（含大量毫秒级工具直答与 CPU LLM 调用） |

**评测前置条件**：`book_list` 15 条 + `multi_step` 20 条会真实调用 book-system。8080 未启动或未配 `BOOK_TOKEN` 时，这 35 条走工具失败分支，实测掉到工具选择 80/100、完成率 62/100。这组数字只能与「依赖就绪」的运行对比，混用会得出错误的回归结论。

30 条 QA 集位于 `docs/eval-cases.json`；100 条 Agent 集位于 `docs/agent-eval-cases.json`。Agent 工具故障由请求字段 `simulateToolFailure` 显式注入，报告会验证步骤失败与最终回答没有假成功。最新真实运行结果见 `docs/qa-eval-report.md` 与 `docs/agent-eval-report.md`。

## 检索并发压测

`scripts/search_bench.py` 只压 `/api/search`（embedding + 余弦排序），不含 LLM 调用——测的是项目自身代码，而不是本地模型推理速度。

```powershell
cd D:\mywebapps\ai-knowledge-base
py -3 scripts/search_bench.py --concurrency 20 --requests 200
```

2026-11-28 单机实测（Windows / JDK 26 / MySQL 8 / bge-small-zh，20 线程各 10 次）：

| 并发 | 请求数 | QPS | P50 | P95 | P99 | 失败 |
|---:|---:|---:|---:|---:|---:|---:|
| 20 | 200 | 83.26 | 237.1 ms | 250.8 ms | 252.5 ms | 0 |

口径：耗时从客户端发起请求到响应体读取完成，含一次 embedding HTTP 调用；分位数用最近秩法，与 `docs/evaluation.md` 一致。数字随机器与并发度变化，仓库只保留本机一次真实运行结果，不预填。

## 测试

```powershell
cd D:\mywebapps\ai-knowledge-base
mvn test
```

测试覆盖切分 Unicode/重叠、向量编解码、RRF、问答拒答与引用清理、Agent 规划/记忆/重试/故障注入、MCP 和 Spring 上下文。数据库与真实模型的端到端指标仍以评测脚本为准，不能由单元测试替代。`.github/workflows/ci.yml` 在每次 push/PR 执行 Maven 测试与评测脚本干跑。

## 设计记录与已知取舍

- 技术选型与 trade-off：`docs/decisions.md`
- 三行设计：`design/retrieval.md`、`design/qa.md`、`design/agent.md`
- 每日记录：`docs/dayN.md`
- 全新建表：`docs/schema.sql`（幂等、无删数）；老库增量：`docs/migration-v2.sql`

当前全量内存检索适合几千 chunk；到十万级应换 ANN/向量库。单实例 `ConcurrentHashMap` 记忆重启即丢失；多实例需 Redis。小模型的引用能力有限，因此接口同时保留 `sources` 原文与 `rawAnswer`，不将来源后缀包装成事实性证明。
