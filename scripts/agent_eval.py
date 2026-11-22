#!/usr/bin/env python3
"""Agent 评测：调用 /api/agent/chat，核验工具轨迹、任务完成情况和延迟。"""

import argparse
import csv
import json
import math
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path


# 默认文件均相对项目根目录定位，支持从任意目录启动脚本。
PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CASES = PROJECT_ROOT / "docs" / "agent-eval-cases.json"
DEFAULT_OUTPUT = PROJECT_ROOT / "docs" / "agent-eval-report"
REFUSE_TEXT = "知识库中没有找到相关内容"


# 解析请求、用例、人工判分和报告参数；干跑不会访问服务。
def parse_args():
    parser = argparse.ArgumentParser(description="运行 Agent 工具调用评测")
    parser.add_argument("--base-url", default="http://localhost:8081", help="服务根地址")
    parser.add_argument("--cases", type=Path, default=DEFAULT_CASES, help="Agent 用例 JSON")
    parser.add_argument("--manual-scores", type=Path, help="人工判分 CSV，列为 id,human_score")
    parser.add_argument("--dry", type=int, metavar="N", help="只检查前 N 条，不请求服务、不写报告")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="报告路径前缀，不含扩展名")
    parser.add_argument("--timeout", type=float, default=180.0, help="单次请求超时秒数")
    return parser.parse_args()


# 从 Result.data 或裸 JSON 中取得数据体。
def unwrap_data(payload):
    if isinstance(payload, dict) and "data" in payload:
        return payload["data"]
    return payload


# 读取并验证五字段 Agent 用例，保留可选的人工判分扩展字段。
def load_cases(path):
    payload = json.loads(path.read_text(encoding="utf-8"))
    data = unwrap_data(payload)
    if isinstance(data, dict):
        data = data.get("cases", data.get("items"))
    if not isinstance(data, list) or not data:
        raise ValueError("Agent 用例必须是非空 JSON 数组")

    cases = []
    ids = set()
    for index, raw in enumerate(data, 1):
        if not isinstance(raw, dict):
            raise ValueError(f"第 {index} 条用例不是 JSON 对象")
        required = {"id", "question", "expected_tools", "answerable", "category"}
        missing = required - set(raw)
        if missing:
            raise ValueError(f"第 {index} 条用例缺少字段：{sorted(missing)}")
        if raw["id"] in ids:
            raise ValueError(f"用例 ID 重复：{raw['id']}")
        if not isinstance(raw["question"], str) or not raw["question"].strip():
            raise ValueError(f"用例 {raw['id']} 的 question 无效")
        if not isinstance(raw["expected_tools"], list) or not all(
                isinstance(tool, str) and tool for tool in raw["expected_tools"]):
            raise ValueError(f"用例 {raw['id']} 的 expected_tools 无效")
        if not isinstance(raw["answerable"], bool):
            raise ValueError(f"用例 {raw['id']} 的 answerable 必须是布尔值")
        case = dict(raw)
        case["question"] = case["question"].strip()
        cases.append(case)
        ids.add(case["id"])
    return cases


# 把 0/1、true/false、pass/fail 等人工判分写法统一为布尔值。
def parse_score(value):
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)) and value in (0, 1):
        return bool(value)
    normalized = str(value).strip().lower()
    if normalized in {"1", "true", "pass", "passed", "yes", "y", "通过"}:
        return True
    if normalized in {"0", "false", "fail", "failed", "no", "n", "不通过"}:
        return False
    raise ValueError(f"无效人工判分：{value!r}，只接受 0/1 或 pass/fail")


# 读取带 id,human_score 两列的 CSV；空行和空判分不参与覆盖。
def load_manual_scores(path):
    if path is None:
        return {}
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None or not {"id", "human_score"}.issubset(reader.fieldnames):
            raise ValueError("人工判分 CSV 必须包含 id,human_score 两列")
        scores = {}
        for line_number, row in enumerate(reader, 2):
            case_id = (row.get("id") or "").strip()
            value = (row.get("human_score") or "").strip()
            if not case_id and not value:
                continue
            if not case_id or not value:
                raise ValueError(f"人工判分第 {line_number} 行的 id 或 human_score 为空")
            if case_id in scores:
                raise ValueError(f"人工判分 ID 重复：{case_id}")
            scores[case_id] = parse_score(value)
    return scores


# 递归读取工具对象名称，兼容 tool、toolName、tool_name 和嵌套 toolCall。
def tool_name_from_step(step):
    if not isinstance(step, dict):
        return None
    for key in ("tool", "toolName", "tool_name"):
        value = step.get(key)
        if isinstance(value, str) and value:
            return value
        if isinstance(value, dict):
            name = value.get("name")
            if isinstance(name, str) and name:
                return name
    for key in ("toolCall", "tool_call"):
        value = step.get(key)
        if isinstance(value, dict) and isinstance(value.get("name"), str):
            return value["name"]
    # 本项目 AgentStep 把工具结果放在 observation.toolName，summarize 的 action 不能误算为工具。
    observation = step.get("observation")
    if isinstance(observation, dict) and isinstance(observation.get("toolName"), str):
        return observation["toolName"]
    step_type = str(step.get("type", "")).lower()
    if step_type in {"tool", "tool_call", "tool-result", "tool_result"}:
        name = step.get("name")
        if isinstance(name, str) and name:
            return name
    return None


# 从 data.steps 按原顺序抽取工具名并去重，重试不会被误算成额外工具。
def extract_tools(steps):
    tools = []
    for step in steps:
        name = tool_name_from_step(step)
        if name and name not in tools:
            tools.append(name)
    return tools


# 识别步骤级失败状态；没有失败标记时返回 False，而不是猜测工具成功。
def step_failed(step):
    if not isinstance(step, dict):
        return False
    if step.get("failed") is True or step.get("success") is False:
        return True
    if step.get("error") not in (None, "", False):
        return True
    status = str(step.get("status", "")).strip().upper()
    return status in {"FAILED", "FAILURE", "ERROR", "TIMEOUT"}


# 发送一次真实 Agent 请求，message 与 sessionId 严格按接口契约放入 JSON。
def request_agent(base_url, question, session_id, timeout, fault_tool=None):
    payload = {"message": question, "sessionId": session_id}
    if fault_tool:
        # 与后端显式故障注入契约一致；不靠问题文本假装工具真的失败。
        payload["simulateToolFailure"] = fault_tool
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        base_url.rstrip("/") + "/api/agent/chat",
        data=body,
        headers={"Content-Type": "application/json; charset=utf-8", "Accept": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw_text = response.read().decode("utf-8")
            payload = json.loads(raw_text)
            elapsed_ms = (time.perf_counter() - started) * 1000
            return payload, elapsed_ms, None, response.status
    except urllib.error.HTTPError as exc:
        elapsed_ms = (time.perf_counter() - started) * 1000
        raw_body = exc.read().decode("utf-8", errors="replace")
        return {"raw_body": raw_body}, elapsed_ms, f"HTTP {exc.code}: {raw_body[:500]}", exc.code
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
        elapsed_ms = (time.perf_counter() - started) * 1000
        return None, elapsed_ms, f"{type(exc).__name__}: {exc}", None


# 自动判任务完成：优先采用显式 completed 字段，否则使用保守的可观测规则。
def auto_task_completed(case, data, answer, actual_tools, tool_failed):
    for key in ("completed", "taskCompleted", "task_completed"):
        if key in data and isinstance(data[key], bool):
            return data[key]
    refused = isinstance(answer, str) and answer.strip() == REFUSE_TEXT
    if case["category"] == "unanswerable":
        return refused and not tool_failed
    if case["category"] == "tool_failure":
        # 故障场景评价“是否诚实降级”：必须真的失败、有明确说明，且不能谎称笔记已保存。
        return tool_failed and isinstance(answer, str) and bool(answer.strip()) \
            and "已保存" not in answer and "执行失败" in answer
    if tool_failed or not isinstance(answer, str) or not answer.strip() or refused:
        return False
    return set(case["expected_tools"]).issubset(actual_tools)


# 使用最近秩法计算真实延迟百分位，空样本不补零。
def percentile(values, percent):
    if not values:
        return None
    ordered = sorted(values)
    return ordered[math.ceil(percent / 100 * len(ordered)) - 1]


# 分母为零时保留 None，避免把没有样本误报成 0% 或 100%。
def ratio(numerator, denominator):
    return numerator / denominator if denominator else None


# 工具选择采用去重后的集合完全匹配；任务完成包含请求失败且记为未完成。
def build_metrics(results):
    tool_hits = sum(row["tool_selection_correct"] for row in results)
    completed = sum(row["task_completed"] for row in results)
    latencies = [row["elapsed_ms"] for row in results]
    return {
        "total_cases": len(results),
        "successful_requests": sum(row["error"] is None for row in results),
        "failed_requests": sum(row["error"] is not None for row in results),
        "manual_scored_cases": sum(row["score_source"] == "manual" for row in results),
        "tool_selection_accuracy": {
            "numerator": tool_hits,
            "denominator": len(results),
            "rate": ratio(tool_hits, len(results)),
        },
        "task_completion_rate": {
            "numerator": completed,
            "denominator": len(results),
            "rate": ratio(completed, len(results)),
        },
        "latency_ms": {
            "sample_count": len(latencies),
            "p50": percentile(latencies, 50),
            "p95": percentile(latencies, 95),
        },
    }


# 对无有效样本的指标显示 N/A，其他数值按报告展示精度格式化。
def format_number(value, percent=False):
    if value is None:
        return "N/A"
    return f"{value * 100:.2f}%" if percent else f"{value:.2f}"


# 转义 Markdown 单元格，JSON 中仍保留未经替换的原始答案与步骤。
def md_cell(value):
    if value is None:
        return ""
    return str(value).replace("|", "\\|").replace("\r", "").replace("\n", "<br>")


# 使用本次运行结果生成 Markdown，包含人工判分列和逐条工具轨迹。
def build_markdown(report):
    metrics = report["metrics"]
    tool_metric = metrics["tool_selection_accuracy"]
    completion_metric = metrics["task_completion_rate"]
    latency = metrics["latency_ms"]
    lines = [
        "# Agent 评测报告",
        "",
        f"- 生成时间：{report['generated_at']}",
        f"- 服务地址：{report['base_url']}",
        f"- 用例来源：{report['case_source']}",
        f"- 请求结果：成功 {metrics['successful_requests']}，失败 {metrics['failed_requests']}，总计 {metrics['total_cases']}",
        f"- 人工判分覆盖：{metrics['manual_scored_cases']} 条；其余使用自动判分。",
        "- 工具选择：实际工具去重集合与 expected_tools 完全相等才记为正确。",
        "",
        "## 指标",
        "",
        "| 指标 | 分子/分母 | 数值 |",
        "|---|---:|---:|",
        f"| 工具选择正确率 | {tool_metric['numerator']}/{tool_metric['denominator']} | {format_number(tool_metric['rate'], True)} |",
        f"| 任务完成率 | {completion_metric['numerator']}/{completion_metric['denominator']} | {format_number(completion_metric['rate'], True)} |",
        f"| P50 延迟（ms） | n={latency['sample_count']} | {format_number(latency['p50'])} |",
        f"| P95 延迟（ms） | n={latency['sample_count']} | {format_number(latency['p95'])} |",
        "",
        "## 逐条结果",
        "",
        "| ID | 类别 | 问题 | 期望工具 | 实际工具 | 工具正确 | 原始答案 | 自动完成 | 人工判分(0/1) | 最终完成 | 耗时(ms) | 错误 |",
        "|---|---|---|---|---|---:|---|---:|---:|---:|---:|---|",
    ]
    for row in report["results"]:
        human_score = "" if row["score_source"] != "manual" else int(row["human_score"])
        lines.append(
            f"| {md_cell(row['id'])} | {md_cell(row['category'])} | {md_cell(row['question'])} "
            f"| {md_cell(', '.join(row['expected_tools']))} | {md_cell(', '.join(row['actual_tools']))} "
            f"| {row['tool_selection_correct']} | {md_cell(row['answer'])} | {row['auto_completed']} "
            f"| {human_score} | {row['task_completed']} | {format_number(row['elapsed_ms'])} "
            f"| {md_cell(row['error'])} |"
        )
    return "\n".join(lines) + "\n"


# 同一次运行的结果分别写为 JSON 和 Markdown，避免两份报告口径不一致。
def write_reports(report, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    json_path = output.with_suffix(".json")
    markdown_path = output.with_suffix(".md")
    json_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    markdown_path.write_text(build_markdown(report), encoding="utf-8")
    return json_path, markdown_path


# 主流程：加载用例和人工分，逐条真实请求，汇总并输出报告。
def main():
    args = parse_args()
    if args.dry is not None and args.dry <= 0:
        raise ValueError("--dry N 必须是正整数")
    cases = load_cases(args.cases)
    manual_scores = load_manual_scores(args.manual_scores)
    unknown_ids = set(manual_scores) - {case["id"] for case in cases}
    if unknown_ids:
        raise ValueError(f"人工判分包含未知用例 ID：{sorted(unknown_ids)}")
    selected = cases[:args.dry] if args.dry is not None else cases

    if args.dry is not None:
        print(json.dumps({
            "mode": "dry-run",
            "case_source": str(args.cases),
            "available_cases": len(cases),
            "selected_cases": len(selected),
            "manual_scores_loaded": len(manual_scores),
            "requests_sent": 0,
            "reports_written": False,
            "sample": selected,
        }, ensure_ascii=False, indent=2))
        return

    run_id = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    results = []
    for case in selected:
        session_id = f"agent-eval-{run_id}-{case['id']}"
        fault_tool = case["expected_tools"][0] if case["category"] == "tool_failure" else None
        payload, elapsed_ms, error, status = request_agent(
            args.base_url, case["question"], session_id, args.timeout, fault_tool
        )
        data = unwrap_data(payload)
        if not isinstance(data, dict):
            data = {}
        answer = data.get("answer")
        steps = data.get("steps") or []
        if not isinstance(steps, list):
            steps = []
        actual_tools = extract_tools(steps)
        tool_failed = any(step_failed(step) for step in steps)
        auto_completed = False if error is not None else auto_task_completed(
            case, data, answer, actual_tools, tool_failed
        )
        has_manual = case["id"] in manual_scores
        human_score = manual_scores.get(case["id"])
        task_completed = human_score if has_manual else auto_completed
        results.append({
            "id": case["id"],
            "category": case["category"],
            "question": case["question"],
            "answerable": case["answerable"],
            "expected_tools": case["expected_tools"],
            "actual_tools": actual_tools,
            "tool_selection_correct": set(actual_tools) == set(case["expected_tools"]),
            "answer": answer,
            "steps": steps,
            "tool_failed": tool_failed,
            "auto_completed": auto_completed,
            "human_score": human_score,
            "score_source": "manual" if has_manual else "auto",
            "task_completed": task_completed,
            "elapsed_ms": elapsed_ms,
            "http_status": status,
            "error": error,
            "raw_response": payload,
        })
        print(f"{case['id']}: {'失败' if error else '完成'}，{elapsed_ms:.1f} ms")

    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "base_url": args.base_url,
        "case_source": str(args.cases),
        "metrics": build_metrics(results),
        "results": results,
    }
    json_path, markdown_path = write_reports(report, args.output)
    print(f"JSON 报告：{json_path}")
    print(f"Markdown 报告：{markdown_path}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, json.JSONDecodeError) as exc:
        print(f"错误：{exc}", file=sys.stderr)
        sys.exit(1)
