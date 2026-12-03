"""从语料里半自动生成评测集候选。

思路：不做「LLM 编问题」，而是从真实 chunk 里挑有信息量的句子，套模板反推问题，
并把那句话原样作为 anchor。这样：
- 问题一定能在语料里找到答案（anchor 就是答案出处）
- 生成的是候选，不是终稿，人工过一遍才算数

用法：
    py -3 scripts/generate_eval_cases.py --per-doc 2 --out docs/eval-candidates.json
    py -3 scripts/generate_eval_cases.py --per-doc 1 --only 学籍管理
"""
import argparse
import json
import os
import re
import subprocess
import sys

MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
DB = "ai_knowledge_base"

# 有信息量的句子：规定、条件、流程、数字
SIGNAL_WORDS = ["应当", "必须", "不得", "需要", "可以", "负责", "按照", "规定",
                "条件", "流程", "材料", "时间", "学分", "绩点", "学期"]

# 数字类信号（表格/统计类内容）
NUMBER_PATTERN = re.compile(r"\d+(?:\.\d+)?\s*(?:学分|分|个|小时|周|学期|年|月|日|%)")

# 太短或太长的句子不适合做 anchor
MIN_ANCHOR, MAX_ANCHOR = 18, 60


def sql(stmt, port, password):
    p = subprocess.run(
        [MYSQL, "-h", "127.0.0.1", "-P", str(port), "-uroot", f"-p{password}",
         "--default-character-set=utf8mb4", "-N", "-B", DB],
        input=stmt.encode("utf-8"), capture_output=True)
    if p.returncode != 0:
        print("SQL 失败：", p.stderr.decode("utf-8", "ignore")[:200])
        sys.exit(1)
    out = p.stdout.decode("utf-8", "ignore")
    return [line.rstrip("\r").split("\t") for line in out.split("\n") if line.strip()]


def sentences(text):
    parts = re.split(r"(?<=[。！？；])", text)
    return [p.strip() for p in parts if p.strip()]


def pick_sentence(chunk_text, used):
    """挑一句最有信息量的，且没被用过。"""
    best, best_score = None, 0
    for sentence in sentences(chunk_text):
        clean = re.sub(r"\s+", "", sentence)
        if not (MIN_ANCHOR <= len(clean) <= MAX_ANCHOR):
            continue
        if clean in used:
            continue
        score = sum(2 for w in SIGNAL_WORDS if w in clean)
        if NUMBER_PATTERN.search(clean):
            score += 3
        if score > best_score:
            best, best_score = clean, score
    return best


def to_question(sentence, doc_title):
    """按句子特征套模板。模板不求花哨，只求是人会问的话。"""
    topic = re.sub(r"(实施办法|管理办法|规定|细则|通知|流程|办法)$", "", doc_title).strip()
    if NUMBER_PATTERN.search(sentence):
        return f"{topic}的相关标准是什么？"
    if "流程" in sentence or "办理" in sentence:
        return f"{topic}的办理流程是什么？"
    if "条件" in sentence or "资格" in sentence:
        return f"{topic}需要什么条件？"
    if any(w in sentence for w in ["不得", "禁止", "违纪", "处理"]):
        return f"{topic}有哪些禁止性规定？"
    if "材料" in sentence:
        return f"{topic}需要提交哪些材料？"
    return f"{topic}是怎么规定的？"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--per-doc", type=int, default=2)
    ap.add_argument("--only", default="")
    ap.add_argument("--port", type=int, default=3308)
    ap.add_argument("--password", default="aikb-local-only")
    ap.add_argument("--out", default="docs/eval-candidates.json")
    ap.add_argument("--strategy", default="paragraph")
    args = ap.parse_args()

    rows = sql("SELECT id, name FROM doc WHERE status = 2 ORDER BY id;", args.port, args.password)
    if args.only:
        rows = [r for r in rows if args.only in r[1]]

    candidates = []
    for doc_id, doc_name in rows:
        title = re.sub(r"\.(md|pdf|txt)$", "", doc_name, flags=re.I).strip()
        chunks = sql(
            f"SELECT id, content FROM chunk WHERE doc_id = {doc_id} AND strategy = '{args.strategy}' "
            "ORDER BY seq;", args.port, args.password)
        used, picked = set(), 0
        # 每隔一段取一个，避免全挤在开头
        step = max(1, len(chunks) // max(1, args.per_doc * 3))
        for idx in range(0, len(chunks), step):
            if picked >= args.per_doc:
                break
            chunk_id, content = chunks[idx][0], "\t".join(chunks[idx][1:])
            anchor = pick_sentence(content, used)
            if not anchor:
                continue
            used.add(anchor)
            picked += 1
            candidates.append({
                "id": f"AUTO-{len(candidates) + 1:03d}",
                "question": to_question(anchor, title),
                "answerable": True,
                "anchor": anchor,
                "note": f"来源：{doc_name}（chunk {chunk_id}）",
            })

    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(candidates, f, ensure_ascii=False, indent=2)
    print(f"生成 {len(candidates)} 条候选 -> {args.out}")
    print(f"覆盖 {len(rows)} 篇文档，每篇最多 {args.per_doc} 条")
    print("\n注意：这是候选，不是终稿。问题模板机械，需要人工改写成学生真会问的话。")


if __name__ == "__main__":
    main()
