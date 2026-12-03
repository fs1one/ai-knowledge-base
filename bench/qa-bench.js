// 知识库问答压测：按路由混合打，看并发下的 P99 和 QPS
// 用法：node qa-bench.js
//   CONCURRENCY=50 REQUESTS=500 MIX=doc node qa-bench.js   # 只打文档类
//   CONCURRENCY=50 REQUESTS=500 MIX=structured node qa-bench.js
const BASE = process.env.BASE || 'http://127.0.0.1:8081';
const CONCURRENCY = Number(process.env.CONCURRENCY || 20);
const REQUESTS = Number(process.env.REQUESTS || 200);
const MIX = process.env.MIX || 'mixed';   // mixed | doc | structured

// 文档类：走向量检索，最慢
const DOC_QUESTIONS = [
  '休学申请表需要谁签字',
  '缓考什么条件',
  '重修报名在教务系统哪里点',
  '哪些课程不能申请缓考',
  '体育课和别的课撞了时间怎么办',
];

// 结构化：查库，快
const STRUCTURED_QUESTIONS = [
  '哪些课还有名额',
  '我还差多少学分',
  '哪些课好拿分',
  '工业机器人技术怎么样',
  '什么时间段适合我',
];

function pick(i) {
  if (MIX === 'doc') return DOC_QUESTIONS[i % DOC_QUESTIONS.length];
  if (MIX === 'structured') return STRUCTURED_QUESTIONS[i % STRUCTURED_QUESTIONS.length];
  // mixed：7 成结构化，接近真实分布
  return i % 10 < 3
    ? DOC_QUESTIONS[i % DOC_QUESTIONS.length]
    : STRUCTURED_QUESTIONS[i % STRUCTURED_QUESTIONS.length];
}

function pct(sorted, p) {
  if (!sorted.length) return 0;
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil(p * sorted.length) - 1));
  return sorted[idx];
}

async function main() {
  const lat = [];
  const byStatus = {};
  let next = 0;

  const started = Date.now();
  const workers = Array.from({ length: CONCURRENCY }, async () => {
    while (true) {
      const i = next++;
      if (i >= REQUESTS) return;
      const q = encodeURIComponent(pick(i));
      const t0 = performance.now();
      let status = 0;
      try {
        const res = await fetch(`${BASE}/api/qa/smart?q=${q}&term=2026-FALL&enrolled=1`);
        status = res.status;
        await res.text();
      } catch (e) {
        status = -1;
      }
      lat.push(performance.now() - t0);
      byStatus[status] = (byStatus[status] || 0) + 1;
    }
  });
  await Promise.all(workers);
  const elapsed = (Date.now() - started) / 1000;

  lat.sort((a, b) => a - b);
  const summary = {
    mix: MIX,
    concurrency: CONCURRENCY,
    requests: REQUESTS,
    elapsedSec: Number(elapsed.toFixed(2)),
    qps: Number((REQUESTS / elapsed).toFixed(1)),
    p50: Number(pct(lat, 0.5).toFixed(1)),
    p95: Number(pct(lat, 0.95).toFixed(1)),
    p99: Number(pct(lat, 0.99).toFixed(1)),
    max: Number((lat[lat.length - 1] || 0).toFixed(1)),
    byStatus,
  };
  console.log(JSON.stringify(summary, null, 2));
  require('fs').writeFileSync(
    `D:/lenovo/Documents/collab/bench/qa-${MIX}-c${CONCURRENCY}.json`,
    JSON.stringify(summary, null, 2));
}

main().catch((e) => { console.error('ERR', e); process.exit(1); });
