#!/usr/bin/env node
// 用法：node scripts/compare-l4-width.mjs <perf-report.json>（只读单份报告）
import { readFileSync } from 'node:fs';

const PRESET = 'L4 侧栏宽度对照';
const MIN_FRAMES = 20; // 与 ChaosMetrics.evaluate 开始评估超预算占比的门槛一致
const rounds = ['r1', 'r2', 'r3', 'r4'];
const check = (ok, message) => { if (!ok) throw new Error(message); };
const fmt = n => n.toFixed(2);
const signed = n => (n > 0 ? '+' : '') + fmt(n);

export function compare(report) {
  const { meta, summary, scenarios } = report ?? {};
  check(meta?.preset === PRESET, `meta.preset 应为「${PRESET}」`);
  check(summary?.circuitTrip === '', `summary.circuitTrip 缺失或已熔断：${summary?.circuitTrip}`);
  check(summary.totalFallbacks === 0, `summary.totalFallbacks 应为 0，实际为 ${summary.totalFallbacks}`);
  check(Number.isFinite(meta.refreshHz) && meta.refreshHz > 0, 'meta.refreshHz 无效');
  // 复用报告 jankPct 的分档口径，而非假定任意刷新率下都有精确的预算计数。
  const highHz = meta.refreshHz >= 100;
  const countKey = highHz ? 'over8ms' : 'over16ms';
  const budget = highHz ? '8.33' : '16.67';

  function bucket(round, arm) {
    const key = `l4_width_${round}_${arm}`;
    const b = scenarios?.[key];
    check(b && typeof b === 'object' && !Array.isArray(b), `场景缺失或无效：${key}`);
    const { frames, p95Ms, peakMeasureMs, fallbacks, jankPct } = b;
    check(fallbacks === 0, `${key}.fallbacks 应为 0，实际为 ${fallbacks}`);
    check(Number.isSafeInteger(frames) && frames >= MIN_FRAMES, `${key}.frames 无效或少于 ${MIN_FRAMES} 帧：${frames}`);
    check(Number.isFinite(p95Ms) && p95Ms > 0 && p95Ms <= 10_000, `${key}.p95Ms 无效`);
    check(Number.isFinite(peakMeasureMs) && peakMeasureMs >= 0, `${key}.peakMeasureMs 无效`);
    const count = b[countKey];
    check(Number.isSafeInteger(count) && count >= 0 && count <= frames, `${key}.${countKey} 无效`);
    const rate = 100 * count / frames;
    // 导出器把 jankPct 四舍五入到两位；配对差用未舍入的计数占比计算。
    check(Number.isFinite(jankPct) && jankPct >= 0 && jankPct <= 100 && Math.abs(jankPct - rate) <= 0.005001,
      `${key}.jankPct 与 ${countKey}/frames 不符或无效`);
    return { frames, p95Ms, rate, peakMeasureMs };
  }

  bucket('warmup', 'a');
  bucket('warmup', 'b');
  const pairs = rounds.map(round => {
    const a = bucket(round, 'a'), b = bucket(round, 'b');
    return { round, a, b, dp95: b.p95Ms - a.p95Ms, dRate: b.rate - a.rate };
  });
  check(Object.keys(scenarios).length === 10 && summary.totalStages === 10,
    '应恰有 10 个场景（2 组预热 + 4 对测量）；请核对 scenarios 与 summary.totalStages');

  function pairedMedian(field) {
    const sorted = pairs.map(p => p[field]).sort((a, b) => a - b);
    return (sorted[1] + sorted[2]) / 2;
  }
  return [
    `${PRESET}：A = 260↔320 dp，B = 固定 290 dp。Δ = B−A；负值表示 B 较低。`,
    `超预算占比 = ${countKey}/frames（${meta.refreshHz} Hz，报告分档 >${budget} ms）。两组预热均不参与汇总。`,
    '轮次 | 帧数 A/B | P95 A/B (ms) | ΔP95 (ms) | 超预算 A/B (%) | Δ占比 (百分点) | 测量布局峰值 A/B (ms)',
    ...pairs.map(({ round, a, b, dp95, dRate }) => [round.toUpperCase(), `${a.frames}/${b.frames}`,
      `${fmt(a.p95Ms)}/${fmt(b.p95Ms)}`, signed(dp95), `${fmt(a.rate)}/${fmt(b.rate)}`, signed(dRate),
      `${fmt(a.peakMeasureMs)}/${fmt(b.peakMeasureMs)}`].join(' | ')),
    `四对差值的中位数：ΔP95 ${signed(pairedMedian('dp95'))} ms；Δ超预算占比 ${signed(pairedMedian('dRate'))} 个百分点。`,
    '测量布局峰值仅为各场景的单帧最大值，不是累计耗时。以上为描述性对照，不作显著性推断。',
  ].join('\n');
}

if (import.meta.main) {
  try {
    check(process.argv.length === 3, '用法：node scripts/compare-l4-width.mjs <perf-report.json>');
    console.log(compare(JSON.parse(readFileSync(process.argv[2], 'utf8'))));
  } catch (err) {
    console.error(`无法比较：${err.message}`);
    process.exitCode = 1;
  }
}
