import assert from 'node:assert/strict';
import { analyze } from './analyze-l3-diag.mjs';

const mkDir = (sub, com, disp, supC, supD, p95) => ({
  submitted: sub, committed: com, displayed: disp,
  supersededBeforeCommit: supC, supersededBeforeDraw: supD,
  submitToCommitMs: { n: com, p50: 1.0, p95: 2.0, max: 3.0 },
  commitToDrawMs: { n: disp, p50: 8.0, p95: 15.0, max: 18.0 },
  submitToDrawMs: { n: disp, p50: 9.0, p95: 17.0, max: 20.0 },
  fmMatched: disp,
  firstFrameTotalMs: { n: disp, p50: p95 * 0.5, p95, max: p95 + 2 },
  firstFrameAnimMs: { n: disp, p50: 5.0, p95: 12.0, max: 14.0 },
  firstFrameMeasMs: { n: disp, p50: 0.5, p95: 1.0, max: 1.2 },
  firstFrameDrawMs: { n: disp, p50: 2.0, p95: 4.0, max: 5.0 },
  firstFrameIssueMs: { n: disp, p50: 2.0, p95: 4.0, max: 5.0 },
  firstFrameGpuMs: { n: disp, p50: 1.5, p95: 3.0, max: 4.0 },
  counters: { paraFormatCalls: 10, builtCacheHits: 9, builtCacheMisses: 1, edgeBlockedByLetterSp: 5 },
});

const mkDiag = () => ({
  submitted: 60, displayed: 55, supersededBeforeCommit: 2, supersededBeforeDraw: 3,
  skippedPendingUpdateDraws: 1, fmExactMatched: 54, fmApproxMatched: 1, fmUnmatchedDisplayed: 0,
  byDirection: { diff: mkDir(20, 19, 18, 1, 1, 18.5), alt: mkDir(20, 20, 19, 0, 1, 41.2), base: mkDir(20, 19, 18, 1, 1, 14.0) },
  unattributedTimings: { timedSumMs: 0 },
  totalCounters: { paraFormatCalls: 30, builtCacheHits: 27, builtCacheMisses: 3, edgeBlockedByLetterSp: 15, edgeCallsInRebuild: 12 },
  timeline: [
    {
      swap: 1, gen: 101, dir: 'alt', status: 'displayed',
      fmTotalMs: 41.2, fmAnimMs: 30.0, fmMeasMs: 0.05, fmDrawMs: 6.5,
      setTextPrecompMs: 8.5, setTextPlainMs: 1.5, rebuildGeoMs: 16.0, codeMeasureMs: 0, tableMeasureMs: 0, timedSumMs: 26.0,
      setPrecompCnt: 11, setPlainCnt: 1, rebuildGeoCnt: 12, codeMeasCnt: 0, tableMeasCnt: 0,
      edgeTotal: 1194, edgeInRebuild: 864, edgeInSetPrecomp: 100, edgeInSetPlain: 20, edgeInDraw: 210,
    },
  ],
});

const mkSc = (p95, over8) => ({ frames: 100, p50Ms: 14.0, p95Ms: p95, over8ms: over8, over16ms: 40, peakAnimMs: 30.0 });

const report = {
  meta: { preset: 'L3 分方向诊断（探针关/开）', seed: 4575192, refreshHz: 120, windowPx: '3408x2272', skin: 'qiusuo', dark: false, peakTempC: 31.0 },
  summary: { circuitTrip: '', totalFallbacks: 0 },
  scenarios: {
    l3_diag_warmup_off: mkSc(42.0, 80), l3_diag_warmup_on: mkSc(42.5, 81),
    l3_diag_r1_off: mkSc(40.0, 75), l3_diag_r1_on: mkSc(40.5, 76),
    l3_diag_r2_off: mkSc(41.0, 78), l3_diag_r2_on: mkSc(40.8, 77),
    l3_diag_r3_off: mkSc(40.5, 76), l3_diag_r3_on: mkSc(41.0, 77),
  },
  l3SwitchDiag: {
    l3_diag_warmup_on: mkDiag(), l3_diag_r1_on: mkDiag(), l3_diag_r2_on: mkDiag(), l3_diag_r3_on: mkDiag(),
  },
};

const out = analyze(report);
assert.match(out, /ΔP95 \+0\.50 ms/);
assert.match(out, /按切换子段拆账/);
assert.match(out, /864\/1194 \(100\/20\/210\)/);
assert.match(out, /edgeBlockedByLetterSp\s+\|\s+15 \| 15 \| 15 \| 45/);
console.log('PASS test-analyze-l3-diag.mjs');
