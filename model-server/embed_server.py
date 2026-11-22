# -*- coding: utf-8 -*-
"""本地 SentenceTransformer 服务，保持 Ollama 的 POST /api/embed 协议。"""
import json
import os
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

# 必须在导入模型库前设置：权重只从本地目录读取，启动时不访问 Hugging Face。
os.environ.setdefault("HF_HUB_OFFLINE", "1")
os.environ.setdefault("TRANSFORMERS_OFFLINE", "1")
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")

import torch
from sentence_transformers import SentenceTransformer

def resolve_model_path(raw_path):
    """同时接受模型快照目录和 Hugging Face models--xxx 缓存根目录。"""
    path = Path(raw_path)
    if (path / "config.json").is_file():
        return path
    snapshots = path / "snapshots"
    if snapshots.is_dir():
        candidates = [item for item in snapshots.iterdir()
                      if (item / "config.json").is_file() and (item / "modules.json").is_file()]
        if candidates:
            return sorted(candidates)[-1]
    raise FileNotFoundError(f"找不到包含 config.json/modules.json 的模型快照：{path}")


MODEL_NAME = str(resolve_model_path(os.environ.get("MODEL_PATH") or (
    sys.argv[1] if len(sys.argv) > 1 else "D:/mywebapps/.models/models--BAAI--bge-small-zh-v1.5"
)))
PORT = int(os.environ.get("PORT") or (sys.argv[2] if len(sys.argv) > 2 else 8090))
BIND_HOST = os.environ.get("BIND_HOST", "127.0.0.1")
CACHE_DIR = os.environ.get("MODEL_CACHE_DIR", "D:/mywebapps/.models")

# CPU 推理和其他服务并行时，不抢占全部核心。
torch.set_num_threads(max(1, (torch.get_num_threads() or 4) // 2))
print(f"[embed] 正在加载本地模型：{MODEL_NAME}", flush=True)
model = SentenceTransformer(MODEL_NAME, cache_folder=CACHE_DIR, device="cpu")
DIM = model.get_sentence_embedding_dimension()
# 共享模型串行编码，避免并发请求在 CPU 上互相争抢内存和线程。
encode_lock = threading.Lock()
print(f"[embed] 就绪：维度={DIM}，监听 {BIND_HOST}:{PORT}", flush=True)


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path.split("?")[0] != "/api/embed":
            self._send(404, {"error": f"unsupported path: {self.path}"})
            return
        try:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0 or length > 4 * 1024 * 1024:
                raise ValueError("Content-Length 必须在 1～4 MiB 之间")
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            inp = body.get("input", "")
            texts = [inp] if isinstance(inp, str) else list(inp)
            if not texts or any(not isinstance(text, str) for text in texts):
                raise ValueError("input 必须是非空字符串或字符串数组")
        except (ValueError, UnicodeDecodeError, json.JSONDecodeError) as exc:
            self._send(400, {"error": f"bad request: {exc}"})
            return

        try:
            with encode_lock:
                vectors = model.encode(
                    texts,
                    normalize_embeddings=True,  # Java 使用点积作为余弦分数，必须归一化。
                    batch_size=8,
                    show_progress_bar=False,
                ).tolist()
            self._send(200, {
                "model": MODEL_NAME,
                "embeddings": vectors,
                "total_duration": 0,
                "load_duration": 0,
                "prompt_eval_count": sum(len(text) for text in texts),
            })
        except Exception as exc:
            print(f"[embed] 编码失败：{exc}", flush=True)
            self._send(500, {"error": f"encode failed: {exc}"})

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/health":
            self._send(200, {"ok": True, "model": MODEL_NAME, "dimension": DIM})
        elif path == "/api/tags":
            # 保留旧脚本的调试接口，方便检查模型是否成功加载。
            self._send(200, {"models": [{
                "name": MODEL_NAME,
                "model": MODEL_NAME,
                "size": 0,
                "details": {"embedding_length": DIM},
            }]})
        else:
            self._send(404, {"error": f"unsupported path: {self.path}"})

    def log_message(self, fmt, *args):
        pass


if __name__ == "__main__":
    server = ThreadingHTTPServer((BIND_HOST, PORT), Handler)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[embed] 已停止", flush=True)
