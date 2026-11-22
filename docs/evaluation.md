# RAG / Agent 评测说明

本文只定义评测口径与执行方式。任何性能数字都必须来自脚本对真实服务的本次运行；仓库不预填评测结果，干跑也不会生成指标或报告。

## 1. 环境与命令

以下命令均使用 Windows PowerShell，项目使用 Python 标准库，无需安装依赖。

```powershell
cd D:\mywebapps\ai-knowledge-base
python --version
python scripts/generate_agent_eval.py
python scripts/qa_eval.py --dry 3
python scripts/agent_eval.py --dry 3
```

`--dry N` 只加载、校验并显示前 N 条用例，明确输出 `requests_sent: 0`，不发送 HTTP 请求、不写报告。若 QA 默认本地文件不存在，干跑只提示正式运行时的 HTTP 回退地址，不假设 `/api/eval/cases` 已存在。

## 2. RAG QA 评测

### 2.1 用例来源

脚本按以下顺序加载：

1. 默认读取 `docs/eval-cases.json`，也可用 `--cases` 指定其他 JSON 文件。
2. 仅当默认文件不存在时，正式运行会请求 `GET /api/eval/cases`。该接口是可选回退，不要求一定存在；两者都不可用时应提供 `--cases`，脚本会退出而不是编造数据。
3. 标准 QA 集为 30 条（25 条可答、5 条不可答）。脚本不会凑数或复制用例，报告中的 `total_cases` 始终为实际执行条数。

用例字段支持 `question`、`answerable`、`expected_chunk_id`/`expectedChunkId`、`anchor`。可答题若既没有期望块 ID 也没有 `anchor`，其来源判分记为 `null`，不进入来源指标分母。

### 2.2 请求方式

每条用例发送：

```text
GET {base-url}/api/qa?q={URL 编码后的问题}
```

逐条结果保留原始 `answer`、响应中的 `refused` 原值、`sources` 和完整 `raw_response`。若旧接口没有 `refused`，仅用于判分的 `refused_effective` 回退为“答案去除首尾空白后是否等于 `知识库中没有找到相关内容`”，同时以 `refusal_basis: answer_fallback` 标明，原始 `refused` 仍为 `null`。

### 2.3 指标定义与公式

- **可答未拒率**：在 `answerable=true` 且请求成功的样本中，未拒答所占比例。
  - 公式：`可答且未拒答数 / 可答且请求成功数`。
- **拒答正确率**：在 `answerable=false` 且请求成功的样本中，正确拒答所占比例。
  - 公式：`不可答且已拒答数 / 不可答且请求成功数`。
- **来源命中率**：可答、请求成功且存在期望来源的样本中，任意返回来源命中期望来源的比例。
  - 公式：`任一来源命中数 / 可答且可判来源的成功请求数`。
  - 有 `expected_chunk_id` 时按块 ID 判等；没有 ID 时才按 `anchor` 是否包含于来源 `content` 判定。
- **首条来源命中率**：口径同上，但只检查 `sources[0]`。
  - 公式：`首条来源命中数 / 可答且可判来源的成功请求数`。
- **P50 / P95 延迟**：从客户端发起请求前到响应读取完成的毫秒数，包含已发起的成功与失败请求；使用最近秩法。
  - 排序后第 P 百分位下标：`ceil(P / 100 × N)`，从 1 开始计数；`N=0` 时结果为 `N/A`。
- 传输、HTTP 或 JSON 解析错误计入 `failed_requests`，不进入质量指标分母，但其真实耗时进入延迟样本。任何比率的零分母均显示 `N/A`，不按 0% 处理。

### 2.4 正式运行与报告

```powershell
cd D:\mywebapps\ai-knowledge-base
python scripts/qa_eval.py --base-url http://localhost:8081 --cases docs/eval-cases.json --output docs/qa-eval-report
```

省略 `--cases` 时按第 2.1 节回退。`--output` 是路径前缀，实际生成：

- `docs/qa-eval-report.json`：机器可读指标、逐条原始答案与完整响应。
- `docs/qa-eval-report.md`：同次运行的人工阅读报告。

## 3. Agent 评测

### 3.1 评测集

`scripts/generate_agent_eval.py` 使用确定性模板生成并校验 100 条用例，实际写入 `docs/agent-eval-cases.json`。问题与 ID 均要求唯一，每条只有以下五个字段：

- `id`：稳定编号。
- `question`：发送给 Agent 的用户请求。
- `expected_tools`：完成任务预期调用的工具列表。
- `answerable`：该请求在语料与工具正常时是否可答；不可答类为 `false`。
- `category`：任务类别。

分类为：知识检索 20 条、查书单 15 条、统计 15 条、写笔记 15 条、多步“查书单 → 检索总结 → 写笔记”20 条、不可答 10 条、工具失败 5 条。工具失败用例由脚本在请求中发送 `simulateToolFailure=<expected_tools[0]>`，后端据此在编排层显式注入一次失败；完成判定要求步骤确实失败、答案非空、包含“执行失败”且不能出现“已保存”等假成功表述。

重新生成命令：

```powershell
cd D:\mywebapps\ai-knowledge-base
python scripts/generate_agent_eval.py --output docs/agent-eval-cases.json
```

### 3.2 请求与工具抽取

每条用例使用独立、可追踪的会话 ID，发送：

```text
POST {base-url}/api/agent/chat
Content-Type: application/json; charset=utf-8

{"message":"问题原文","sessionId":"agent-eval-运行号-用例ID"}
```

脚本从响应 `data.steps`（也兼容裸响应的 `steps`）抽取 `tool`、`toolName`、`tool_name`、嵌套 `toolCall.name` 或本项目 `observation.toolName`。实际工具按出现顺序记录并去重；原始 `steps` 完整保存在 JSON 报告中。

### 3.3 指标定义与公式

- **工具选择正确率**：实际工具去重后的集合与 `expected_tools` 集合完全相等才得 1，否则得 0；调用重试不增加工具种类。
  - 公式：`工具集合完全匹配的用例数 / 实际执行用例总数`。
- **任务完成率**：最终任务判分为 1 的用例占比，请求失败按未完成计。
  - 公式：`最终完成任务数 / 实际执行用例总数`。
  - 若用例有人工分，最终完成以人工分为准；否则使用自动分。
  - 自动分优先采用响应中布尔类型的 `completed`、`taskCompleted` 或 `task_completed`。没有显式字段时：不可答任务须出现固定拒答话术且无失败步骤；其他任务须有非空非拒答答案、无失败步骤，并至少调用全部期望工具。
  - 自动分只依据可观测响应，不能证明笔记确已落盘或故障确已注入；这些任务应使用人工判分复核。
- **P50 / P95 延迟**：与 QA 相同，采用客户端真实耗时和最近秩法，包含成功与失败的已发起请求。
- 报告同时保留 `auto_completed`、`human_score`、`score_source` 和最终 `task_completed`，避免人工分与自动分相互覆盖后无法追踪。

### 3.4 自动判分运行

```powershell
cd D:\mywebapps\ai-knowledge-base
python scripts/agent_eval.py --base-url http://localhost:8081 --cases docs/agent-eval-cases.json --output docs/agent-eval-report
```

### 3.5 人工判分列

人工判分文件为 UTF-8 CSV，必须带表头 `id,human_score`；每行以用例 ID 对应 `0`（不通过）或 `1`（通过）。也接受 `true/false`、`pass/fail`。空文件可只保留表头。

```csv
id,human_score
AGENT-001,1
AGENT-002,0
```

```powershell
cd D:\mywebapps\ai-knowledge-base
python scripts/agent_eval.py --manual-scores docs/agent-manual-scores.csv --output docs/agent-eval-report
```

人工分只覆盖列出的 ID，其余仍自动判分；未知 ID、重复 ID 和非法分值会直接报错。Markdown 报告含“人工判分(0/1)”列，未人工判分的行留空。

## 4. HTTP 验收与结果留档

- `http/qa.http`：可答、不可答、来源结构及可选用例接口验收。
- `http/agent.http`：检索、书单、统计、写笔记、多步、不可答和工具失败验收。
- 正式报告只能由上述脚本在真实服务运行后生成。报告中的时间、分子、分母、原始答案、工具轨迹与延迟均来自实际响应；不得手工补写“看起来合理”的指标。
- 建议将 JSON 与 Markdown 成对留档，并在变更模型、切分策略或工具实现后使用不同 `--output` 前缀重跑，避免覆盖历史结果。
