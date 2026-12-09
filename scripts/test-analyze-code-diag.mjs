#!/usr/bin/env node
import assert from 'node:assert/strict';
import { analyzeCodeDiagReport, formatCodeDiagReport } from './analyze-code-diag.mjs';

const mkScenario = (p50Ms, p95Ms, over8ms, frames) => ({ p50Ms, p95Ms, over8ms, frames });
const mkTimeline = (diffTot, baseTot) => [
  { swap: 0, dir: 'diff', fmExact: true, fmTotalMs: diffTot, fmAnimMs: 10.5, fmMeasMs: 0.06, fmDrawMs: 3.2, fmIssueMs: 2.0, fmGpuMs: 2.4 },
  { swap: 1, dir: 'alt', fmExact: true, fmTotalMs: 22.0, fmAnimMs: 5.0, fmMeasMs: 0.05, fmDrawMs: 8.5, fmIssueMs: 2.9, fmGpuMs: 3.5 },
  { swap: 2, dir: 'base', fmExact: true, fmTotalMs: baseTot, fmAnimMs: 4.8, fmMeasMs: 0.05, fmDrawMs: 3.4, fmIssueMs: 2.5, fmGpuMs: 1.4 },
];
const mkDiagStage = (durDiff, durBase) => ({
  hostOnMeasureByDir: { diff: 1, alt: 0, base: 1, other: 0 },
  scrollOnMeasureByDir: { diff: 1, alt: 0, base: 1, other: 0 },
  binds: [
    {
      swap: 0, dir: 'diff', holderId: 1001, blockId: 'l3-diff', prevBlockId: 'cc-0',
      rawChars: 550000, rawLines: 12000, rawTokens: 1500, expanded: false, boundKeyHit: false,
      dispChars: 4950, dispLines: 106, dispTokens: 106, truncated: true, hlHit: true,
      setTextCalled: true, textRefSame: false, layoutBefore: true, layoutAfter: false,
      sliceMs: 0.12, hlMs: 0.02, setTextMs: 0.18,
    },
    {
      swap: 2, dir: 'base', holderId: 1001, blockId: 'cc-0', prevBlockId: 'l3-diff',
      rawChars: 1800, rawLines: 36, rawTokens: 72, expanded: false, boundKeyHit: false,
      dispChars: 1800, dispLines: 36, dispTokens: 72, truncated: false, hlHit: true,
      setTextCalled: true, textRefSame: false, layoutBefore: true, layoutAfter: false,
      sliceMs: 0.04, hlMs: 0.01, setTextMs: 0.09,
    },
  ],
  measures: [
    {
      swap: 0, dir: 'diff', holderId: 1001, blockId: 'l3-diff',
      wMode: 'UNSPECIFIED', wSize: 0, hMode: 'UNSPECIFIED', hSize: 0,
      layoutBeforeId: 0, layoutAfterId: 2002, layoutRebuilt: true, layoutClass: 'StaticLayout',
      layoutWidth: 1048576, layoutLines: 106, measW: 1120, measH: 5200, textChars: 4950, durMs: durDiff,
    },
    {
      swap: 2, dir: 'base', holderId: 1001, blockId: 'cc-0',
      wMode: 'UNSPECIFIED', wSize: 0, hMode: 'UNSPECIFIED', hSize: 0,
      layoutBeforeId: 0, layoutAfterId: 2003, layoutRebuilt: true, layoutClass: 'StaticLayout',
      layoutWidth: 1048576, layoutLines: 36, measW: 960, measH: 1800, textChars: 1800, durMs: durBase,
    },
  ],
});

const report = {
  meta: { seed: 4575192, refreshHz: 120, windowPx: '3408x2272', skin: 'qiusuo', dark: false, peakTempC: 29.0 },
  summary: { circuitTrip: '', totalFallbacks: 0 },
  scenarios: {
    code_diag_r1_off: mkScenario(13.0, 22.0, 62, 100),
    code_diag_r1_on: mkScenario(13.2, 22.3, 63, 100),
    code_diag_r2_off: mkScenario(12.8, 21.8, 60, 100),
    code_diag_r2_on: mkScenario(13.0, 22.0, 61, 100),
    code_diag_r3_off: mkScenario(13.1, 22.1, 61, 100),
    code_diag_r3_on: mkScenario(13.1, 22.2, 61, 100),
  },
  l3SwitchDiag: {
    code_diag_r1_on: { submitted: 3, displayed: 3, fmExactMatched: 3, timeline: mkTimeline(19.0, 14.0), byDirection: { alt: { counters: { precomputedHits: 280, precomputedLookups: 300 } } } },
    code_diag_r2_on: { submitted: 3, displayed: 3, fmExactMatched: 3, timeline: mkTimeline(18.5, 13.5), byDirection: { alt: { counters: { precomputedHits: 280, precomputedLookups: 300 } } } },
    code_diag_r3_on: { submitted: 3, displayed: 3, fmExactMatched: 3, timeline: mkTimeline(19.2, 14.2), byDirection: { alt: { counters: { precomputedHits: 280, precomputedLookups: 300 } } } },
  },
  codeMeasureDiag: {
    stageCacheMeta: {
      code_diag_r1_off: { probeOn: false, geoMode: 'ON', geoHits: 228, geoMisses: 12, edgeMode: 'ON', edgeNative: 9 },
      code_diag_r1_on: { probeOn: true, geoMode: 'ON', geoHits: 228, geoMisses: 12, edgeMode: 'ON', edgeNative: 9 },
    },
    stages: {
      code_diag_r1_on: mkDiagStage(6.4, 2.5),
      code_diag_r2_on: mkDiagStage(6.2, 2.4),
      code_diag_r3_on: mkDiagStage(6.6, 2.6),
    },
    stackProfile: {
      totalSamples: 100,
      byDirection: {
        diff: {
          samples: 70,
          buckets: { desired_width: '35 (50.0%)', static_layout_shaping: '25 (35.7%)', static_layout_linebreaker: '10 (14.3%)' },
          topChains: ['50.0% (35) Paint.nGetRunAdvance <- Layout.getDesiredWidth <- TextView.onMeasure'],
        },
      },
    },
  },
};

const a = analyzeCodeDiagReport(report);
assert.equal(a.probeRows.length, 3);
assert.equal(a.diff.swaps, 3);
assert.equal(a.diff.bind.dispChars, 4950);
assert.equal(a.diff.bind.dispLines, 106);
assert.equal(a.diff.bind.uniqueHolders, 1);
assert.equal(a.diff.measure.perSwap, 1);
assert.equal(a.diff.measure.layRebuilt, 3);
assert.equal(a.frameSplit[0].swapOver8, 3);
assert.equal(a.frameSplit[0].nonSwapOver8, 60);
const out = formatCodeDiagReport(a);
assert.ok(out.includes('4950 chars / 106 行'));
assert.ok(out.includes('cc-0->l3-diff'));
assert.ok(out.includes('desired_width'));
console.log('test-analyze-code-diag PASS');
