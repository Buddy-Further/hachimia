import assert from 'node:assert/strict';
import { analyzeCodeWidthAb } from './analyze-code-width-ab.mjs';

function makeTimeline(diffMeas, diffTot, baseMeas, baseTot, isOn, isCold = false) {
  const tl = [];
  for (let i = 0; i < 60; i++) {
    const dir = i % 3 === 0 ? 'diff' : (i % 3 === 1 ? 'alt' : 'base');
    const cold = dir === 'diff' ? (isCold || i === 0) : (dir === 'base' ? (isCold || i === 2) : false);
    const cm = dir === 'diff' ? (cold ? 7.3 : diffMeas) : (dir === 'base' ? (cold ? 2.9 : baseMeas) : 0);
    const tot = dir === 'diff' ? (cold ? 21.0 : diffTot) : (dir === 'base' ? (cold ? 17.5 : baseTot) : 25.0);
    tl.push({
      swap: i, dir, status: 'displayed', fmExact: true,
      fmTotalMs: tot, fmAnimMs: cm + 3.0, fmDrawMs: 3.3,
      codeMeasureMs: cm,
      codeWidthHits: (isOn && !cold && dir !== 'alt') ? 1 : 0,
      codeWidthMisses: (isOn && cold && dir !== 'alt') ? 1 : 0,
      codeWidthBypassed: 0,
    });
  }
  return {
    submitted: 60, displayed: 60, fmExactMatched: 60,
    unattributedTimings: { timedSumMs: 0 },
    totalCounters: { precomputedHits: 280, precomputedLookups: 300 },
    timeline: tl,
  };
}

const mkMeta = (mode, hits, misses, vm = 0) => ({
  mode, calls: hits + misses, eligible: hits + misses, hits, misses, bypassed: 0,
  evictions: 0, verifyChecks: mode === 'VERIFY' ? hits : 0, verifyMismatches: vm,
  entries: misses > 0 ? 2 : 0, usedBytes: misses > 0 ? 14000 : 0, firstMismatchDetail: '',
  geoMode: 'ON', geoHits: 228, geoMisses: 12, edgeMode: 'ON', edgeNative: 9,
});

const report = {
  meta: { seed: 4575192, refreshHz: 120, widthPx: 3408, heightPx: 2272, skin: 'qiusuo', dark: false },
  summary: { tripReason: 'none', totalFallbacks: 0, peakTempC: 27.5 },
  scenarios: {
    codew_r1_off: { frames: 101, over8ms: 94, p95Ms: 27.5 },
    codew_r1_on: { frames: 101, over8ms: 91, p95Ms: 26.2 },
    codew_r2_off: { frames: 101, over8ms: 93, p95Ms: 27.1 },
    codew_r2_on: { frames: 101, over8ms: 90, p95Ms: 25.8 },
    codew_r3_off: { frames: 101, over8ms: 92, p95Ms: 27.4 },
    codew_r3_on: { frames: 101, over8ms: 89, p95Ms: 26.0 },
    codew_cold_off: { frames: 101, over8ms: 93, p95Ms: 27.3 },
    codew_cold_on: { frames: 101, over8ms: 93, p95Ms: 27.4 },
  },
  l3SwitchDiag: {
    codew_r1_off: makeTimeline(7.3, 20.5, 2.9, 17.0, false),
    codew_r1_on: makeTimeline(4.8, 18.0, 2.0, 16.1, true),
    codew_r2_off: makeTimeline(7.2, 20.4, 2.8, 16.9, false),
    codew_r2_on: makeTimeline(4.7, 17.9, 1.9, 16.0, true),
    codew_r3_off: makeTimeline(7.4, 20.6, 2.9, 17.1, false),
    codew_r3_on: makeTimeline(4.9, 18.1, 2.0, 16.2, true),
    codew_cold_off: makeTimeline(7.3, 20.5, 2.9, 17.0, false, true),
    codew_cold_on: makeTimeline(7.35, 20.55, 2.92, 17.02, true, true),
  },
  codeWidthComparison: {
    syntheticVerify: {
      allOk: true, caseCount: 2, firstFailure: '',
      cases: [
        { name: 'l3_diff_106_lines', ok: true, detail: 'codeW=1015' },
        { name: 'widest_last_line_wider_than_viewport', ok: true, detail: 'maxScrollX=2200' },
      ],
    },
    stageWidthStats: {
      codew_verify: mkMeta('VERIFY', 38, 2, 0),
      codew_r1_off: mkMeta('OFF', 0, 0),
      codew_r1_on: mkMeta('ON', 38, 2),
      codew_r2_off: mkMeta('OFF', 0, 0),
      codew_r2_on: mkMeta('ON', 38, 2),
      codew_r3_off: mkMeta('OFF', 0, 0),
      codew_r3_on: mkMeta('ON', 38, 2),
      codew_cold_off: mkMeta('OFF', 0, 0),
      codew_cold_on: mkMeta('ON', 0, 40),
    },
    stackProfileOn: {
      totalSamples: 120,
      byDirection: {
        diff: { samples: 90, buckets: { static_layout_shaping: '48 (53.3%)', static_layout_linebreaker: '42 (46.7%)' }, topChains: [] },
      },
    },
  },
};

const res = analyzeCodeWidthAb(report);
assert.equal(res.verifyAllOk, true);
assert.ok(Math.abs(res.medianDiffCodeMeasP50Delta - (-2.5)) < 0.01);
assert.ok(Math.abs(res.medianDiffFirstFrameP95Delta - (-2.5)) < 0.01);
assert.ok(res.text.includes('widest_last_line_wider_than_viewport'));
assert.ok(res.text.includes('三轮合计: 整关 279→270 (-9)'));
console.log('PASS test-analyze-code-width-ab.mjs');
