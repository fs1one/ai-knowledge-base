# -*- coding: utf-8 -*-
"""本地 Transformers 服务，保持旧脚本的 POST /chat 请求和响应格式。"""
import json
import os
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# 离线标记必须先于 transformers 导入，避免启动时联网检查模型元数据。
os.environ.setdefault("HF_HUB_OFFLINE", "1")
os.environ.setdefault("TRANSFORMERS_OFFLINE", "1")
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")

import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

MODEL = os.environ.get("MODEL_PATH") or (
    sys.argv[1] if len(sys.argv) > 1 else "D:/mywebapps/.models/Qwen2.5-1.5B-Instruct"
)
PORT = int(os.environ.get("PORT") or (sys.argv[2] if len(sys.argv) > 2 else 8091))
BIND_HOST = os.environ.get("BIND_HOST", "127.0.0.1")

torch.set_num_threads(max(1, (torch.get_num_threads() or 4) // 2))
print(f"[chat] 正在加载本地模型：{MODEL}", flush=True)
tok = AutoTokenizer.from_pretrained(MODEL)
# CPU 使用 float32；float16 的部分算子在 CPU 上不受支持或没有优化。
model = AutoModelForCausalLM.from_pretrained(MODEL, torch_dtype=torch.float32)
model.eval()
generate_lock = threading.Lock()
print(f"[chat] 就绪，监听 {BIND_HOST}:{PORT}/chat", flush=True)


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path.split("?")[0] != "/chat":
            self._send(404, {"error": f"unsupported path: {self.path}"})
            return
        try:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0 or length > 2 * 1024 * 1024:
                raise ValueError("Content-Length 必须在 1～2 MiB 之间")
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            messages = body.get("messages", [])
            max_new = int(body.get("max_tokens", 512))
            if not isinstance(messages, list) or not messages:
                raise ValueError("messages 不能为空")
            if not 1 <= max_new <= 2048:
                raise ValueError("max_tokens 必须在 1～2048 之间")
        except (ValueError, UnicodeDecodeError, json.JSONDecodeError) as exc:
            self._send(400, {"error": f"bad request: {exc}"})
            return

        try:
            # 使用模型自带聊天模板，不手工拼接 Qwen 的特殊 token。
            text = tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True)
            inputs = tok(text, return_tensors="pt")
            started = time.time()
            with generate_lock, torch.no_grad():
                out = model.generate(
                    **inputs,
                    max_new_tokens=max_new,
                    do_sample=False,
                    pad_token_id=tok.eos_token_id,
                    repetition_penalty=1.1,
                )
            # 去掉 prompt，只返回本次新生成的 token。
            reply = tok.decode(out[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True)
            elapsed = time.time() - started
            print(f"[chat] 输入 {inputs['input_ids'].shape[1]} token，耗时 {elapsed:.1f}s", flush=True)
            self._send(200, {
                "content": reply,
                "elapsed": round(elapsed, 1),
                # 这里直接取 tokenizer 张量长度，Java 无需再用字符数估算 token。
                "usage": {
                    "prompt_tokens": int(inputs["input_ids"].shape[1]),
                    "completion_tokens": int(out[0].shape[0] - inputs["input_ids"].shape[1]),
                },
            })
        except Exception as exc:
            print(f"[chat] 生成失败：{exc}", flush=True)
            self._send(500, {"error": str(exc)})

    def do_GET(self):
        if self.path.split("?")[0] == "/health":
            self._send(200, {"model": MODEL, "ok": True})
        else:
            self._send(404, {"error": "unsupported path"})

    def log_message(self, fmt, *args):
        pass


if __name__ == "__main__":
    server = ThreadingHTTPServer((BIND_HOST, PORT), Handler)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[chat] 已停止", flush=True)
