"""批量导入语料到知识库：上传 → 解析 → 增量索引 → 校验。

用法：
    py -3 scripts/import_corpus.py --dir corpus --strategy sentence
    py -3 scripts/import_corpus.py --dir corpus --dry-run
    py -3 scripts/import_corpus.py --dir corpus --force   # 强制重新导入

设计取舍：
- 走真实 HTTP 接口而不是直接写库，这样导入路径和用户在网页上操作完全一致，
  不会出现「脚本能导、页面不能」的分叉。
- 每个文件独立失败，不因为一个坏文件中断整批——真实语料里总有解析不了的扫描件。
- 中文文件名用 RFC 2231 编码放在 Content-Disposition，服务端按 UTF-8 还原。
"""
import argparse
import http.client
import json
import mimetypes
import os
import sys
import urllib.parse

BASE_HOST = "127.0.0.1"
BASE_PORT = 8081
SUPPORTED = {".pdf", ".md", ".txt", ".markdown"}
# 说明文件和评测集不是语料，不参与导入
EXCLUDED = {"README.md", "qa-eval-cases.json"}


def multipart(field: str, filename: str, data: bytes, content_type: str):
    boundary = "----aikb" + os.urandom(8).hex()
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{field}"; '
        f"filename*=UTF-8''{urllib.parse.quote(filename)}\r\n"
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode()
    tail = f"\r\n--{boundary}--\r\n".encode()
    return head + data + tail, f"multipart/form-data; boundary={boundary}"


def request(method: str, path: str, body: bytes = None, headers: dict = None):
    conn = http.client.HTTPConnection(BASE_HOST, BASE_PORT, timeout=120)
    conn.request(method, path, body, headers or {})
    resp = conn.getresponse()
    raw = resp.read().decode("utf-8", "ignore")
    conn.close()
    try:
        return resp.status, json.loads(raw)
    except json.JSONDecodeError:
        return resp.status, {"raw": raw[:200]}


def upload(path: str):
    name = os.path.basename(path)
    mime = mimetypes.guess_type(name)[0] or "application/octet-stream"
    with open(path, "rb") as f:
        data = f.read()
    body, ctype = multipart("file", name, data, mime)
    return request("POST", "/api/doc/upload", body, {"Content-Type": ctype})


def parse_and_index(doc_id: int, strategy: str):
    status, payload = request(
        "POST", f"/api/doc/{doc_id}/parse?strategy={strategy}", b"", {"Content-Length": "0"})
    return status, payload


def existing_names():
    status, payload = request("GET", "/api/doc")
    if status != 200:
        return set()
    return {d.get("name") for d in (payload.get("data") or [])}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="corpus")
    ap.add_argument("--strategy", default="sentence")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--force", action="store_true", help="同名文档已存在时也重新导入（会产生重复）")
    args = ap.parse_args()

    if not os.path.isdir(args.dir):
        print(f"目录不存在：{args.dir}")
        sys.exit(1)

    files = []
    for root, _dirs, names in os.walk(args.dir):
        for name in sorted(names):
            if name in EXCLUDED:
                continue
            if os.path.splitext(name)[1].lower() in SUPPORTED:
                files.append(os.path.join(root, name))

    if not files:
        print(f"{args.dir} 里没有可导入的文件（支持 {', '.join(sorted(SUPPORTED))}）")
        sys.exit(1)

    # 默认防重复：同名文档已在库里就跳过。真实语料反复导入是常态，
    # 默认重复入库会让检索结果里出现两份相同内容。
    skip = set() if args.force else existing_names()
    print(f"待处理 {len(files)} 个文件（策略 {args.strategy}）\n")

    ok = skipped = failed = 0
    for path in files:
        rel = os.path.relpath(path, args.dir)
        name = os.path.basename(path)
        if name in skip:
            print(f"  SKIP  {rel}（已存在）")
            skipped += 1
            continue
        if args.dry_run:
            print(f"  DRY   {rel}")
            continue

        status, payload = upload(path)
        if status != 200:
            print(f"  FAIL  {rel} 上传失败：{payload}")
            failed += 1
            continue
        doc_id = payload.get("data")
        status, payload = parse_and_index(doc_id, args.strategy)
        if status != 200:
            print(f"  FAIL  {rel} 解析失败：{payload}")
            failed += 1
            continue
        chunks = payload.get("data")
        print(f"  OK    {rel} -> doc {doc_id}，{chunks} 块")
        ok += 1

    if args.dry_run:
        return

    status, payload = request("GET", "/api/index/status")
    total = payload.get("data")
    print(f"\n导入完成：成功 {ok}，跳过 {skipped}，失败 {failed}；索引现有 {total} 块")
    if failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
