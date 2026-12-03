"""检索策略横向对比：纯向量 / 纯 BM25 / RRF 融合，同一评测集、同一语料。

前置：应用以 8081 启动且已建索引；BM25 与 RRF 需要 Elasticsearch（compose 的 hybrid profile）。

用法：
    PowerShell:  $env:DB_PASSWORD="你的密码"
    python scripts/retrieval_compare.py
    python scripts/retrieval_compare.py --topk 5 --output docs/retrieval-comparison.md

判分口径与 scripts/eval.py 完全一致：
    可答题按 expected_chunk_id 判命中；recall@k 用"正确块是否出现在前 k"；MRR 用 1/rank。
    不可答题不参与检索对比（拒答属于生成层，另见 qa_eval.py）。
"""
import argparse
import json
import os
import subprocess
import sys
import urllib.parse
import urllib.request

MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
DB = "ai_knowledge_base"
BASE = "http://localhost:8081"
PW = os.environ.get("DB_PASSWORD", "aikb-local-only")
PORT = os.environ.get("DB_PORT", "3308")
MODES = ["vector", "bm25", "rrf"]


def sql(stmt):
    p = subprocess.run(
        [MYSQL, "-h", "127.0.0.1", "-P", PORT, "-uroot", f"-p{PW}", "--default-character-set=utf8mb4", "-N", "-B", DB],
        input=stmt.encode("utf-8"), capture_output=True,
    )
    if p.returncode != 0:
        print("SQL 失败：", p.stderr.decode("utf-8", "ignore")[:300])
        sys.exit(1)
    out = p.stdout.decode("utf-8", "ignore")
    return [line.rstrip("\r").split("\t") for line in out.split("\n") if line.strip()]


def compare(question, topk):
    url = BASE + "/api/search/compare?q=" + urllib.parse.quote(question) + f"&topK={topk}"
    with urllib.request.urlopen(url, timeout=60) as r:
        return json.loads(r.read().decode("utf-8")).get("data") or {}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--topk", type=int, default=5)
    ap.add_argument("--output", default="")
    args = ap.parse_args()

    rows = sql(
        "SELECT question, IFNULL(expected_chunk_id,''), answerable, note "
        "FROM eval_case WHERE answerable = 1 ORDER BY id;"
    )
    if not rows:
        print("eval_case 为空，先执行 docs/eval-cases.sql")
        sys.exit(1)

    stats = {m: {"n": 0, "hit1": 0, "hit3": 0, f"hit{args.topk}": 0, "rr": 0.0} for m in MODES}
    missing = set()

    for question, exp, _ans, note in rows:
        data = compare(question, args.topk)
        if not data:
            missing.add("none")
            continue
        exp_id = int(exp) if exp else -1
        for mode in MODES:
            hits = data.get(mode)
            if hits is None:
                missing.add(mode)
                continue
            got = [h["chunkId"] for h in hits]
            s = stats[mode]
            s["n"] += 1
            if got and got[0] == exp_id:
                s["hit1"] += 1
            if exp_id in got[:3]:
                s["hit3"] += 1
            if exp_id in got:
                s[f"hit{args.topk}"] += 1
                s["rr"] += 1.0 / (got.index(exp_id) + 1)
            else:
                print(f"  MISS[{mode}] {note:16s} exp={exp_id} got={got[:3]}")

    lines = []
    lines.append("| 策略 | 样本 | recall@1 | recall@3 | recall@%d | MRR |" % args.topk)
    lines.append("|---|---:|---:|---:|---:|---:|")
    for mode in MODES:
        s = stats[mode]
        n = max(s["n"], 1)
        lines.append(
            f"| {mode} | {s['n']} | {100*s['hit1']/n:.1f}% | {100*s['hit3']/n:.1f}% | "
            f"{100*s[f'hit{args.topk}']/n:.1f}% | {s['rr']/n:.3f} |"
        )
    table = "\n".join(lines)
    print()
    print(table)
    if missing:
        print(f"\n注意：以下策略在本环境未返回数据（ES 未启用？）：{', '.join(sorted(missing))}")
    if args.output:
        with open(args.output, "w", encoding="utf-8") as f:
            f.write("# 检索策略横向对比\n\n" + table + "\n")
        print(f"\n已写入 {args.output}")


if __name__ == "__main__":
    main()
