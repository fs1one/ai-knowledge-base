# -*- coding: utf-8 -*-
"""检索接口并发压测：只打 /api/search，不调用 LLM。

为什么单独压检索而不是压 /api/qa：
- /api/qa 的耗时被本地 CPU 推理支配（P50 20s 级），压它测的是模型速度，不是工程能力；
- /api/search 是纯检索链路（embedding + 余弦排序），它的 QPS 才是这个项目自己写的那部分代码的性能。

用法：
    python scripts/search_bench.py --concurrency 20 --requests 200
只依赖标准库，不引入压测框架，保证在 CI 或任意机器上能复现。
"""
import argparse
import json
import math
import statistics
import threading
import time
import urllib.parse
import urllib.request

def percentile(sorted_values, p):
    """最近秩法算分位数，与 docs/evaluation.md 的口径保持一致。"""
    if not sorted_values:
        return None
    # ceil(p/100*N) 得到 1 基下标，减 1 转成 0 基；越界时钳到两端
    idx = max(0, min(len(sorted_values) - 1, math.ceil(p / 100.0 * len(sorted_values)) - 1))
    return sorted_values[idx]


def one_request(url, timeout):
    """发一次请求并返回耗时（毫秒）；失败返回 (None, 错误信息)。

    耗时用 perf_counter 而不是 time.time，避免系统时钟调整影响统计。
    """
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(url, timeout=timeout) as resp:
            body = resp.read()
            if resp.status != 200:
                return None, "HTTP %s" % resp.status
            # 必须解析一次 JSON：只读到字节不代表业务成功，接口可能返回 code=500
            payload = json.loads(body.decode("utf-8"))
            if payload.get("code") not in (200, None):
                return None, "business code %s" % payload.get("code")
    except Exception as exc:  # 网络/超时/JSON 错误都算失败，计入失败率
        return None, str(exc)[:120]
    return (time.perf_counter() - start) * 1000.0, None


def run(args):
    url = "%s/api/search?q=%s&topK=%d" % (
        args.base_url.rstrip("/"),
        urllib.parse.quote(args.q),
        args.topk,
    )
    latencies = []
    errors = []
    lock = threading.Lock()
    # 固定总量而不是固定时长：结果可复现，不受机器瞬时负载影响
    total = args.requests
    per_thread = max(1, total // args.concurrency)

    if args.warmup:
        # 预热一次，避免第一次请求把 JIT 与连接建立成本算进 P95
        one_request(url, args.timeout)

    def worker():
        local_lat = []
        local_err = []
        for _ in range(per_thread):
            cost, err = one_request(url, args.timeout)
            if err:
                local_err.append(err)
            else:
                local_lat.append(cost)
        # 线程内先聚再合并，减少锁竞争对测量的干扰
        with lock:
            latencies.extend(local_lat)
            errors.extend(local_err)

    threads = [threading.Thread(target=worker) for _ in range(args.concurrency)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall_ms = (time.perf_counter() - started) * 1000.0

    latencies.sort()
    done = len(latencies)
    result = {
        "base_url": args.base_url,
        "q": args.q,
        "concurrency": args.concurrency,
        "requests_sent": total,
        "requests_ok": done,
        "requests_failed": len(errors),
        "wall_ms": round(wall_ms, 1),
        "qps": round(done / (wall_ms / 1000.0), 2) if wall_ms > 0 else None,
        "p50_ms": round(percentile(latencies, 50), 1) if done else None,
        "p95_ms": round(percentile(latencies, 95), 1) if done else None,
        "p99_ms": round(percentile(latencies, 99), 1) if done else None,
        "mean_ms": round(statistics.fmean(latencies), 1) if done else None,
        "error_samples": errors[:5],
    }
    print(json.dumps(result, ensure_ascii=False, indent=2))
    if errors:
        # 失败率不为 0 时明确退出码，避免把失败当成功写进报告
        return 1
    return 0


def main():
    parser = argparse.ArgumentParser(description="检索接口并发压测（仅 /api/search）")
    parser.add_argument("--base-url", default="http://localhost:8081")
    parser.add_argument("--q", default="切分策略", help="压测用的固定查询词，固定才能横向比较")
    parser.add_argument("--topk", type=int, default=3)
    parser.add_argument("--concurrency", type=int, default=20)
    parser.add_argument("--requests", type=int, default=200)
    parser.add_argument("--timeout", type=float, default=30.0)
    parser.add_argument("--warmup", action="store_true", default=True)
    args = parser.parse_args()
    raise SystemExit(run(args))


if __name__ == "__main__":
    main()
