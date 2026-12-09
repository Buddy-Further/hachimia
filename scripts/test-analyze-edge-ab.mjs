#!/usr/bin/env node
import assert from 'node:assert/strict';
import { analyzeEdgeAbReport } from './analyze-edge-ab.mjs';

function makeAltTimeline(count, { total, anim, draw, reb, edgeTot, edgeElig, edgeHit, edgeNat, edgeReb, edgeRebNat, edgeDrw, edgeDrwNat }) {
  const tl = [];
  for (let i = 0; i < count; i++) {
    const swap = i * 3 + 1;
    tl.push({
      swap, dir: 'alt', status: 'displayed', fmExact: true,
      fmTotalMs: total, fmAnimMs: anim, fmDrawMs: draw, rebuildGeoMs: reb,
      edgeTotal: edgeTot, edgeEligible: edgeElig, edgeHits: edgeHit, edgeNative: edgeNat,
      edgeInRebuild: edgeReb, edgeNativeInRebuild: edgeRebNat,
      edgeInDraw: edgeDrw, edgeNativeInDraw: edgeDrwNat
    });
  }
  return tl;
}

const sample = {
  meta: { seed: 4575192, refreshHz: 120, windowPx: '3408x2272', skin: 'qiusuo', dark: false, peakTempC: 29.0 },
  summary: { circuitTrip: '', totalFallbacks: 0 },
  scenarios: {
    edge_l3_r1_off: { p95Ms: 22.0, over8ms: 65, frames: 101 },
    edge_l3_r1_on: { p95Ms: 19.5, over8ms: 58, frames: 101 },
    edge_cold_alt_r1_off: { p95Ms: 36.0, over8ms: 28, frames: 50 },
    edge_cold_alt_r1_on: { p95Ms: 24.0, over8ms: 20, frames: 50 }
  },
  l3SwitchDiag: {
    edge_verify_suite: { submitted: 60, displayed: 60, fmExactMatched: 60, fmApproxMatched: 0, unattributedTimings: { timedSumMs: 0 } },
    edge_l3_r1_off: {
      timeline: makeAltTimeline(4, { total: 22.0, anim: 5.0, draw: 9.0, reb: 0.3, edgeTot: 216, edgeElig: 0, edgeHit: 0, edgeNat: 216, edgeReb: 0, edgeRebNat: 0, edgeDrw: 202, edgeDrwNat: 202 })
    },
    edge_l3_r1_on: {
      timeline: makeAltTimeline(4, { total: 19.5, anim: 4.8, draw: 6.8, reb: 0.3, edgeTot: 216, edgeElig: 216, edgeHit: 216, edgeNat: 0, edgeReb: 0, edgeRebNat: 0, edgeDrw: 202, edgeDrwNat: 0 })
    },
    edge_cold_alt_r1_off: {
      timeline: makeAltTimeline(10, { total: 36.0, anim: 22.0, draw: 7.0, reb: 16.0, edgeTot: 1194, edgeElig: 0, edgeHit: 0, edgeNat: 1194, edgeReb: 978, edgeRebNat: 978, edgeDrw: 202, edgeDrwNat: 202 })
    },
    edge_cold_alt_r1_on: {
      timeline: makeAltTimeline(10, { total: 24.0, anim: 12.0, draw: 5.5, reb: 8.0, edgeTot: 1194, edgeElig: 1194, edgeHit: 1185, edgeNat: 9, edgeReb: 978, edgeRebNat: 9, edgeDrw: 202, edgeDrwNat: 0 })
    }
  },
  edgeWidthComparison: {
    syntheticVerify: {
      allPassed: true, caseCount: 1, totalVerifyHits: 48, totalVerifyMismatches: 0, firstMismatch: '',
      cases: [{ name: 'letter_sp_zero_vs_001em', pass: true, calls: 96, eligible: 96, hits: 48, nativeMeasures: 48, sigSwitches: 5, verifyHits: 48, verifyMismatches: 0, firstMismatch: '', note: 'w0=25 w005=27' }]
    },
    stageEdgeStats: {
      edge_verify_suite: { mode: 'VERIFY', geoMode: 'ON', geoHits: 228, geoMisses: 12, calls: 5200, eligible: 5200, hits: 5191, misses: 9, blockedByLetterSp: 0, sigSwitches: 0, nativeMeasures: 9, verifyHits: 5191, verifyMismatches: 0, firstMismatch: '' },
      edge_l3_r1_off: { mode: 'OFF', geoMode: 'ON', geoHits: 228, geoMisses: 12, calls: 5200, eligible: 0, hits: 0, misses: 0, blockedByLetterSp: 5200, sigSwitches: 0, nativeMeasures: 5200 },
      edge_l3_r1_on: { mode: 'ON', geoMode: 'ON', geoHits: 228, geoMisses: 12, calls: 5200, eligible: 5200, hits: 5191, misses: 9, blockedByLetterSp: 0, sigSwitches: 0, nativeMeasures: 9 }
    }
  }
};

const out = analyzeEdgeAbReport(sample);
assert.match(out, /共比对 5239 次真实命中，最终整数占位宽度错配 0 次/);
assert.match(out, /OFF 202\.00->202\.00 \| ON 202\.00->0\.00/);
assert.match(out, /正式三轮合计 >8\.33ms 帧数：OFF 65\/101 .* -> ON 58\/101 .* \(Δ -7 帧\)/);
assert.match(out, /978\.00->9\.00 \| 202\.00->0\.00/);
console.log('PASS test-analyze-edge-ab');
