import test from 'node:test';
import assert from 'node:assert/strict';
import { compare } from './compare-l4-width.mjs';

// 故意打乱场景顺序，A/B 帧数不等，预热极慢。没有读取或复制任何实测报告。
function fixture(hz = 120) {
  const scenarios = {};
  for (const [id, frames, p95Ms, over8ms, over16ms] of [
    ['warmup_b', 100, 110, 100, 100], ['warmup_a', 100, 210, 100, 100],
    ['r4_b', 200, 9, 12, 0], ['r4_a', 100, 11, 12, 0],
    ['r2_b', 200, 13, 40, 1], ['r2_a', 100, 12, 15, 1],
    ['r1_a', 100, 17, 20, 9], ['r1_b', 200, 12, 16, 2],
    ['r3_a', 100, 15, 10, 2], ['r3_b', 200, 12, 14, 2],
  ]) {
    scenarios[`l4_width_${id}`] = { frames, p95Ms, over8ms, over16ms, fallbacks: 0,
      jankPct: 100 * (hz >= 100 ? over8ms : over16ms) / frames, peakMeasureMs: 3 };
  }
  return { meta: { preset: 'L4 侧栏宽度对照', refreshHz: hz },
    summary: { circuitTrip: '', totalFallbacks: 0, totalStages: 10 }, scenarios };
}

test('按轮次 ID 配对；先按各自帧数求比率，再取四对差值中位数', () => {
  const out = compare(fixture(100));
  assert.deepEqual(out.split('\n').filter(line => /^R\d/.test(line)), [
    'R1 | 100/200 | 17.00/12.00 | -5.00 | 20.00/8.00 | -12.00 | 3.00/3.00',
    'R2 | 100/200 | 12.00/13.00 | +1.00 | 15.00/20.00 | +5.00 | 3.00/3.00',
    'R3 | 100/200 | 15.00/12.00 | -3.00 | 10.00/7.00 | -3.00 | 3.00/3.00',
    'R4 | 100/200 | 11.00/9.00 | -2.00 | 12.00/6.00 | -6.00 | 3.00/3.00',
  ]);
  assert.match(out, /ΔP95 -2\.50 ms；Δ超预算占比 -4\.50 个百分点/);
});

test('低刷按 >16.67 ms 计数', () => {
  const out = compare(fixture(60));
  assert.match(out, /over16ms\/frames/);
  assert.match(out, /9\.00\/1\.00 \| -8\.00/);
  assert.match(out, /Δ超预算占比 -0\.75 个百分点/);
});

for (const [name, mutate, error] of [
  ['错档位', r => { r.meta.preset = 'L4'; }, /preset/],
  ['刷新率无效', r => { r.meta.refreshHz = 0; }, /refreshHz/],
  ['熔断', r => { r.summary.circuitTrip = 'thermal'; }, /thermal/],
  ['缺预热', r => { delete r.scenarios.l4_width_warmup_a; }, /warmup_a/],
  ['缺配对', r => { delete r.scenarios.l4_width_r4_b; }, /r4_b/],
  ['场景数不一致', r => { r.summary.totalStages++; }, /totalStages/],
  ['汇总有降级', r => { r.summary.totalFallbacks++; }, /totalFallbacks/],
  ['预热有降级', r => { r.scenarios.l4_width_warmup_b.fallbacks++; }, /warmup_b.fallbacks/],
  ['样本太少', (_, b) => { b.frames = 19; }, /frames/],
  ['非整数计数', (_, b) => { b.over8ms = 1.5; }, /over8ms/],
  ['计数超过帧数', (_, b) => { b.over8ms = b.frames + 1; }, /over8ms/],
  ['比率不一致', (_, b) => { b.jankPct++; }, /jankPct/],
  ['P95 类型错误', (_, b) => { b.p95Ms = '3'; }, /p95Ms/],
  ['峰值为负', (_, b) => { b.peakMeasureMs = -1; }, /peakMeasureMs/],
]) {
  test(`拒绝：${name}`, () => {
    const r = fixture();
    mutate(r, r.scenarios.l4_width_r3_b);
    assert.throws(() => compare(r), error);
  });
}
