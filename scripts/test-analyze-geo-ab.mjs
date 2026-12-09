#!/usr/bin/env node
import assert from 'node:assert/strict';
import { analyzeGeoAbReport } from './analyze-geo-ab.mjs';

function makeAltRow(swap, fmTotalMs, fmAnimMs, rebuildGeoMs, primHoriz, edgeInRebuild, geoHits, geoMisses, fmExact = true) {
  return {
    swap, dir: 'alt', status: 'displayed', fmExact,
    fmTotalMs, fmAnimMs, rebuildGeoMs, primHoriz, edgeInRebuild,
    geoCacheHits: geoHits, geoCacheMisses: geoMisses, geoCacheBypassed: 0,
  };
}

const sample = {
  meta: { seed: 4575192, refreshHz: 120, windowPx: '3408x2272', skin: 'qiusuo', dark: false, peakTempC: 32.1 },
  summary: { circuitTrip: 'none', totalFallbacks: 0 },
  scenarios: {
    geo_l3_r1_off: { p95Ms: 44.5, jankPct: 76.2, peakAnimMs: 32.5 },
    geo_l3_r1_on: { p95Ms: 22.1, jankPct: 68.0, peakAnimMs: 13.0 },
    geo_cold_r1_off: { p50Ms: 5.2, p95Ms: 16.0, maxMs: 28.0, jankPct: 17.5, peakMeasureMs: 19.0 },
    geo_cold_r1_on: { p50Ms: 5.0, p95Ms: 15.6, maxMs: 27.2, jankPct: 16.2, peakMeasureMs: 18.5 },
  },
  l3SwitchDiag: {
    geo_verify_suite: { submitted: 60, displayed: 60, fmExactMatched: 60, fmApproxMatched: 0, unattributedTimings: { timedSumMs: 0 } },
    geo_l3_r1_off: {
      timeline: [
        makeAltRow(1, 45.0, 31.0, 24.0, 216, 978, 0, 0),
        makeAltRow(4, 44.0, 30.5, 23.5, 216, 978, 0, 0),
        makeAltRow(7, 46.0, 32.0, 25.0, 216, 978, 0, 0),
      ],
    },
    geo_l3_r1_on: {
      timeline: [
        makeAltRow(1, 45.2, 31.2, 24.1, 216, 978, 0, 12),
        makeAltRow(4, 19.0, 7.2, 0.15, 0, 0, 12, 0),
        makeAltRow(7, 19.5, 7.5, 0.18, 0, 0, 12, 0),
      ],
    },
  },
  geoCacheComparison: {
    syntheticVerify: {
      allPassed: true, caseCount: 2, totalVerifyHits: 12, totalVerifyMismatches: 0, firstMismatch: '',
      cases: [
        { name: 'auto_path_link_cross_holder', pass: true, hits: 1, misses: 1, verifyHits: 1, verifyMismatches: 0, firstMismatch: '', note: 'ok' },
        { name: 'trim_memory_release', pass: true, hits: 0, misses: 0, verifyHits: 0, verifyMismatches: 0, firstMismatch: '', note: 'after=0/0B' },
      ],
    },
    stageCacheStats: {
      geo_verify_suite: { mode: 'VERIFY', entries: 15, bytes: 18400, maxEntries: 256, maxBytes: 524288, hits: 228, misses: 15, bypassed: 0, evictions: 0, verifyHits: 228, verifyMismatches: 0, firstMismatch: '' },
      geo_l3_r1_off: { mode: 'OFF', entries: 0, bytes: 0, maxEntries: 256, maxBytes: 524288, hits: 0, misses: 0, bypassed: 0, evictions: 0, verifyHits: 0, verifyMismatches: 0, firstMismatch: '' },
      geo_l3_r1_on: { mode: 'ON', entries: 15, bytes: 18400, maxEntries: 256, maxBytes: 524288, hits: 228, misses: 15, bypassed: 0, evictions: 0, verifyHits: 0, verifyMismatches: 0, firstMismatch: '' },
      geo_cold_r1_on: { mode: 'ON', entries: 14, bytes: 17100, maxEntries: 256, maxBytes: 524288, hits: 14, misses: 14, bypassed: 0, evictions: 0, verifyHits: 0, verifyMismatches: 0, firstMismatch: '' },
    },
  },
};

const out = analyzeGeoAbReport(sample);
assert.match(out, /共影子比对 240 次真实命中，错配 0 次/);
assert.match(out, /暖->alt 精确首帧 ΔP95 -26\.50 ms/);
assert.match(out, /冷首显 ON\s+\(n=1, exact=1\): fmTotal=\[45\.20\]ms/);
assert.match(out, /primHoriz=0 \(0\.00\/切\)/);
assert.match(out, /冷滚配对中位变化：ΔP95 -0\.40 ms/);
console.log('PASS test-analyze-geo-ab');
