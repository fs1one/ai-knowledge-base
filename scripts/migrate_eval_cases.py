"""把 policy-lookup/qa-eval-cases.json 的 anchor 锚点解析成 expected_chunk_id，灌进 eval_case。

锚点匹配规则：在 chunk.content 里找包含 anchor 的第一条。
生成完会打印每条命中的 chunk 片段，便于人工确认锚点没有指错。

用法：
    python scripts/migrate_eval_cases.py --json docs/policy-lookup/qa-eval-cases.json --port 3308
"""
import argparse
import json
import os
import subprocess
import sys

MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
DB = "ai_knowledge_base"


def sql(stmt, port, password):
    p = subprocess.run(
        [MYSQL, "-h", "127.0.0.1", "-P", str(port), "-uroot", f"-p{password}",
         "--default-character-set=utf8mb4", "-N", "-B", DB],
        input=stmt.encode("utf-8"), capture_output=True,
    )
    if p.returncode != 0:
        print("SQL 失败：", p.stderr.decode("utf-8", "ignore")[:300])
        sys.exit(1)
    out = p.stdout.decode("utf-8", "ignore")
    return [line.rstrip("\r").split("\t") for line in out.split("\n") if line.strip()]


def esc(value):
    return value.replace("\\", "\\\\").replace("'", "\\'")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--json", default="docs/policy-lookup/qa-eval-cases.json")
    ap.add_argument("--port", type=int, default=3308)
    ap.add_argument("--password", default="aikb-local-only")
    ap.add_argument("--strategy", default="paragraph")
    args = ap.parse_args()
    args = ap.parse_args()

    with open(args.json, encoding="utf-8") as f:
        cases = json.load(f)

    sql("DELETE FROM eval_case;", args.port, args.password)

    matched = missed = 0
    for case in cases:
        anchor = (case.get("anchor") or "").strip()
        expected = ""
        if anchor:
            rows = sql(
                f"SELECT id, LEFT(content, 60) FROM chunk WHERE strategy='{args.strategy}' AND content LIKE '%{esc(anchor)}%' ORDER BY id LIMIT 1;",
                args.port, args.password)
            if rows:
                expected = rows[0][0]
                matched += 1
            else:
                missed += 1
                print(f"  MISS {case['id']}: anchor 未命中 -> {anchor[:30]}")
        answerable = "1" if case.get("answerable") else "0"
        sql(
            "INSERT INTO eval_case (question, expected_chunk_id, answerable, note) VALUES "
            f"('{esc(case['question'])}', {expected or 'NULL'}, {answerable}, '{esc(case.get('note', ''))}');",
            args.port, args.password)

    print(f"\n共 {len(cases)} 条：锚点命中 {matched}，未命中 {missed}")
    rows = sql("SELECT COUNT(*) FROM eval_case;", args.port, args.password)
    print(f"eval_case 现有 {rows[0][0]} 条")


if __name__ == "__main__":
    main()
