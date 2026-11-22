#!/usr/bin/env python3
"""RAG 问答评测：真实请求 /api/qa，输出保留原始响应的 JSON 与 Markdown 报告。"""

import argparse
import json
import math
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path


# 默认路径从脚本位置推导，避免依赖执行命令时的工作目录。
PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CASES = PROJECT_ROOT / "docs" / "eval-cases.json"
DEFAULT_OUTPUT = PROJECT_ROOT / "docs" / "qa-eval-report"
REFUSE_TEXT = "知识库中没有找到相关内容"


# 解析命令行参数；--dry 只加载并检查前 N 条，不发送请求或写报告。
def parse_args():
    parser = argparse.ArgumentParser(description="运行 RAG 问答评测")
    parser.add_argument("--base-url", default="http://localhost:8081", help="服务根地址")
    parser.add_argument("--cases", type=Path, default=DEFAULT_CASES, help="本地用例 JSON")
    parser.add_argument("--dry", type=int, metavar="N", help="干跑前 N 条，不请求服务、不写报告")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="报告路径前缀，不含扩展名")
    parser.add_argument("--timeout", type=float, default=120.0, help="单次请求超时秒数")
    return parser.parse_args()


# 从常见包装结构中取出真正的数据体，兼容 Result.data 和裸 JSON。
def unwrap_data(payload):
    if isinstance(payload, dict) and "data" in payload:
        return payload["data"]
    return payload


# 将接口或 JSON 中常见的布尔表示统一为布尔值，无法识别时返回 None。
def as_bool(value):
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)) and value in (0, 1):
        return bool(value)
    if isinstance(value, str):
        normalized = value.strip().lower()
        if normalized in {"1", "true", "yes", "y"}:
            return True
        if normalized in {"0", "false", "no", "n"}:
            return False
    return None


# 把本地或远程返回值规范为用例列表，并拒绝空问题和缺失的 answerable。
def normalize_cases(payload):
    data = unwrap_data(payload)
    if isinstance(data, dict):
        data = data.get("cases", data.get("items", data.get("records")))
    if not isinstance(data, list) or not data:
        raise ValueError("评测用例必须是非空 JSON 数组，或包含 cases/items/records 数组")

    cases = []
    for index, raw in enumerate(data, 1):
        if not isinstance(raw, dict):
            raise ValueError(f"第 {index} 条用例不是 JSON 对象")
        question = raw.get("question", raw.get("q"))
        answerable = as_bool(raw.get("answerable"))
        if not isinstance(question, str) or not question.strip():
            raise ValueError(f"第 {index} 条用例缺少 question")
        if answerable is None:
            raise ValueError(f"第 {index} 条用例缺少有效的 answerable")
        case = dict(raw)
        case["question"] = question.strip()
        case["answerable"] = answerable
        case["id"] = raw.get("id", index)
        cases.append(case)
    return cases


# 实际运行时优先读本地文件；仅默认文件不存在时才回退到可选的 HTTP 用例接口。
def load_cases(args):
    if args.cases.exists():
        return normalize_cases(json.loads(args.cases.read_text(encoding="utf-8"))), str(args.cases)
    if args.cases != DEFAULT_CASES:
        raise FileNotFoundError(f"指定的用例文件不存在：{args.cases}")
    if args.dry is not None:
        return [], f"本地文件不存在；实际运行将尝试 {args.base_url}/api/eval/cases"

    url = args.base_url.rstrip("/") + "/api/eval/cases"
    try:
        with urllib.request.urlopen(url, timeout=args.timeout) as response:
            payload = json.loads(response.read().decode("utf-8"))
    except (urllib.error.URLError, json.JSONDecodeError) as exc:
        raise RuntimeError(
            f"本地 {DEFAULT_CASES} 不存在，且无法从 {url} 获取用例：{exc}；"
            "请提供 --cases，或实现该可选接口"
        ) from exc
    return normalize_cases(payload), url


# 发送一次真实 QA 请求并保留完整响应；传输错误也作为结果返回，绝不伪造答案。
def request_qa(base_url, question, timeout):
    url = base_url.rstrip("/") + "/api/qa?q=" + urllib.parse.quote(question)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:
            raw_text = response.read().decode("utf-8")
            payload = json.loads(raw_text)
            elapsed_ms = (time.perf_counter() - started) * 1000
            return payload, elapsed_ms, None, response.status
    except urllib.error.HTTPError as exc:
        elapsed_ms = (time.perf_counter() - started) * 1000
        body = exc.read().decode("utf-8", errors="replace")
        return {"raw_body": body}, elapsed_ms, f"HTTP {exc.code}: {body[:500]}", exc.code
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
        elapsed_ms = (time.perf_counter() - started) * 1000
        return None, elapsed_ms, f"{type(exc).__name__}: {exc}", None


# 优先采用响应的 refused 字段；旧接口缺失时才用固定拒答话术兼容判分。
def refusal_state(data, answer):
    raw_refused = data.get("refused") if isinstance(data, dict) else None
    explicit = as_bool(raw_refused)
    if explicit is not None:
        return raw_refused, explicit, "response_refused"
    return raw_refused, isinstance(answer, str) and answer.strip() == REFUSE_TEXT, "answer_fallback"


# 从用例提取期望来源，支持数据库蛇形字段与 JSON 驼峰字段。
def expected_source(case):
    expected_id = case.get("expected_chunk_id", case.get("expectedChunkId", case.get("chunkId")))
    anchor = case.get("anchor")
    return expected_id, anchor


# 判断来源是否命中：有期望块 ID 时按 ID，缺失时才使用稳定 anchor 文本。
def source_match(sources, expected_id, anchor, first_only=False):
    if expected_id in (None, "") and not anchor:
        return None
    candidates = sources[:1] if first_only else sources
    if expected_id not in (None, ""):
        expected = str(expected_id)
        return any(str(source.get("chunkId", source.get("chunk_id", ""))) == expected
                   for source in candidates if isinstance(source, dict))
    return any(anchor in str(source.get("content", ""))
               for source in candidates if isinstance(source, dict))


# 使用最近秩法计算百分位，空样本返回 None，不补零。
def percentile(values, percent):
    if not values:
        return None
    ordered = sorted(values)
    rank = math.ceil(percent / 100 * len(ordered))
    return ordered[rank - 1]


# 安全计算比率，分母为零时返回 None，由报告展示为 N/A。
def ratio(numerator, denominator):
    return numerator / denominator if denominator else None


# 汇总真实样本的分子、分母、比率和请求耗时，失败请求不混入质量指标分母。
def build_metrics(results):
    successful = [row for row in results if row["error"] is None]
    answerable = [row for row in successful if row["answerable"]]
    unanswerable = [row for row in successful if not row["answerable"]]
    source_cases = [row for row in answerable if row["source_hit"] is not None]
    latencies = [row["elapsed_ms"] for row in results]

    answerable_hits = sum(not row["refused_effective"] for row in answerable)
    refusal_hits = sum(row["refused_effective"] for row in unanswerable)
    source_hits = sum(row["source_hit"] is True for row in source_cases)
    first_hits = sum(row["first_source_hit"] is True for row in source_cases)
    return {
        "total_cases": len(results),
        "successful_requests": len(successful),
        "failed_requests": len(results) - len(successful),
        "answerable_not_refused": {
            "numerator": answerable_hits,
            "denominator": len(answerable),
            "rate": ratio(answerable_hits, len(answerable)),
        },
        "unanswerable_refusal_correct": {
            "numerator": refusal_hits,
            "denominator": len(unanswerable),
            "rate": ratio(refusal_hits, len(unanswerable)),
        },
        "source_hit": {
            "numerator": source_hits,
            "denominator": len(source_cases),
            "rate": ratio(source_hits, len(source_cases)),
        },
        "first_source_hit": {
            "numerator": first_hits,
            "denominator": len(source_cases),
            "rate": ratio(first_hits, len(source_cases)),
        },
        "latency_ms": {
            "sample_count": len(latencies),
            "p50": percentile(latencies, 50),
            "p95": percentile(latencies, 95),
        },
    }


# 将百分比和毫秒格式化；没有有效样本时明确显示 N/A。
def format_number(value, percent=False):
    if value is None:
        return "N/A"
    return f"{value * 100:.2f}%" if percent else f"{value:.2f}"


# 转义 Markdown 表格中的特殊字符，同时保留答案原文到 JSON 报告。
def md_cell(value):
    if value is None:
        return "N/A"
    return str(value).replace("|", "\\|").replace("\r", "").replace("\n", "<br>")


# 根据已经计算出的真实指标生成 Markdown，不填写任何预设结果。
def build_markdown(report):
    metrics = report["metrics"]
    lines = [
        "# RAG QA 评测报告",
        "",
        f"- 生成时间：{report['generated_at']}",
        f"- 服务地址：{report['base_url']}",
        f"- 用例来源：{report['case_source']}",
        f"- 请求结果：成功 {metrics['successful_requests']}，失败 {metrics['failed_requests']}，总计 {metrics['total_cases']}",
        "- 百分位算法：最近秩法；延迟样本包含已发起的成功与失败请求。",
        "",
        "## 指标",
        "",
        "| 指标 | 分子/分母 | 数值 |",
        "|---|---:|---:|",
    ]
    metric_rows = [
        ("可答未拒率", "answerable_not_refused", True),
        ("拒答正确率", "unanswerable_refusal_correct", True),
        ("来源命中率", "source_hit", True),
        ("首条来源命中率", "first_source_hit", True),
    ]
    for label, key, is_percent in metric_rows:
        item = metrics[key]
        lines.append(
            f"| {label} | {item['numerator']}/{item['denominator']} | "
            f"{format_number(item['rate'], is_percent)} |"
        )
    latency = metrics["latency_ms"]
    lines.extend([
        f"| P50 延迟（ms） | n={latency['sample_count']} | {format_number(latency['p50'])} |",
        f"| P95 延迟（ms） | n={latency['sample_count']} | {format_number(latency['p95'])} |",
        "",
        "## 逐条原始结果",
        "",
        "| ID | 问题 | 可答 | 原始答案 | refused 原值 | 判分拒答 | 来源命中 | 首条命中 | 耗时(ms) | 错误 |",
        "|---|---|---:|---|---|---:|---:|---:|---:|---|",
    ])
    for row in report["results"]:
        lines.append(
            f"| {md_cell(row['id'])} | {md_cell(row['question'])} | {row['answerable']} "
            f"| {md_cell(row['answer'])} | {md_cell(row['refused'])} | {row['refused_effective']} "
            f"| {md_cell(row['source_hit'])} | {md_cell(row['first_source_hit'])} "
            f"| {format_number(row['elapsed_ms'])} | {md_cell(row['error'])} |"
        )
    return "\n".join(lines) + "\n"


# 将 JSON 与 Markdown 写到同一前缀，确保两种报告来自同一次运行。
def write_reports(report, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    json_path = output.with_suffix(".json")
    markdown_path = output.with_suffix(".md")
    json_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    markdown_path.write_text(build_markdown(report), encoding="utf-8")
    return json_path, markdown_path


# 主流程：干跑仅显示样本；正式运行逐条请求、计算真实指标并落盘。
def main():
    args = parse_args()
    if args.dry is not None and args.dry <= 0:
        raise ValueError("--dry N 必须是正整数")
    cases, source = load_cases(args)
    selected = cases[:args.dry] if args.dry is not None else cases

    if args.dry is not None:
        print(json.dumps({
            "mode": "dry-run",
            "case_source": source,
            "available_cases": len(cases),
            "selected_cases": len(selected),
            "requests_sent": 0,
            "reports_written": False,
            "sample": selected,
        }, ensure_ascii=False, indent=2))
        return

    results = []
    for case in selected:
        payload, elapsed_ms, error, status = request_qa(args.base_url, case["question"], args.timeout)
        data = unwrap_data(payload)
        if not isinstance(data, dict):
            data = {}
        answer = data.get("answer")
        sources = data.get("sources") or []
        if not isinstance(sources, list):
            sources = []
        raw_refused, refused, refusal_basis = refusal_state(data, answer)
        expected_id, anchor = expected_source(case)
        if error is None and payload is not None:
            source_hit = source_match(sources, expected_id, anchor)
            first_hit = source_match(sources, expected_id, anchor, first_only=True)
        else:
            source_hit = first_hit = None
        results.append({
            "id": case["id"],
            "question": case["question"],
            "answerable": case["answerable"],
            "answer": answer,
            "refused": raw_refused,
            "refused_effective": refused,
            "refusal_basis": refusal_basis,
            "expected_chunk_id": expected_id,
            "anchor": anchor,
            "sources": sources,
            "source_hit": source_hit,
            "first_source_hit": first_hit,
            "elapsed_ms": elapsed_ms,
            "http_status": status,
            "error": error,
            "raw_response": payload,
        })
        print(f"{case['id']}: {'失败' if error else '完成'}，{elapsed_ms:.1f} ms")

    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "base_url": args.base_url,
        "case_source": source,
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
