#!/usr/bin/env node
// 用法：node scripts/analyze-l3-diag.mjs <l3-diag-*.json>
import { readFileSync } from 'node:fs';

const PRESET = 'L3 分方向诊断（探针关/开）';
const ROUNDS = ['r1', 'r2', 'r3'];
const DIRS = ['diff', 'alt', 'base'];
const fmt = n => (Number.isFinite(n) ? n.toFixed(2) : '-');
const signed = n => (n > 0 ? '+' : '') + fmt(n);
const median = arr => {
  const s = [...arr].sort((a, b) => a - b);
  const m = s.length >> 1;
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
};
const pctStats = arr => {
  if (!arr.length) return { p50: 0, p95: 0, max: 0, mean: 0 };
  const s = [...arr].sort((a, b) => a - b);
  const sum = s.reduce((a, b) => a + b, 0);
  return {
    p50: s[Math.min(s.length - 1, Math.floor(s.length * 0.50))],
    p95: s[Math.min(s.length - 1, Math.floor(s.length * 0.95))],
    max: s[s.length - 1],
    mean: sum / s.length,
  };
};

export function analyze(report) {
  const { meta, summary, scenarios, l3SwitchDiag } = report ?? {};
  if (meta?.preset !== PRESET) throw new Error(`meta.preset 应为「${PRESET}」，实际为「${meta?.preset}」`);
  if (!l3SwitchDiag) throw new Error('缺少 l3SwitchDiag 字段');
  const highHz = (meta.refreshHz ?? 120) >= 100;
  const countKey = highHz ? 'over8ms' : 'over16ms';

  const lines = [];
  lines.push(`=== ${PRESET} | Seed ${meta.seed} | ${meta.refreshHz}Hz | ${meta.windowPx} | ${meta.skin}/${meta.dark ? 'dark' : 'light'} ===`);
  lines.push(`summary: trip=${summary.circuitTrip || 'none'} fallbacks=${summary.totalFallbacks} temp=${meta.peakTempC}C`);
  lines.push('');
  lines.push('【1. 探针开关开销对照（去 warmup，配对 Δ = ON - OFF）】');
  lines.push('轮次 | 帧数 OFF/ON | P50 OFF/ON | P95 OFF/ON (ms) | ΔP95 | 超预算 OFF/ON (%) | Δ占比 | peakAnim OFF/ON');
  const dp95s = [], drates = [];
  for (const r of ROUNDS) {
    const off = scenarios[`l3_diag_${r}_off`];
    const on = scenarios[`l3_diag_${r}_on`];
    if (!off || !on) throw new Error(`缺少场景 l3_diag_${r}_off/on`);
    const offRate = 100 * off[countKey] / Math.max(1, off.frames);
    const onRate = 100 * on[countKey] / Math.max(1, on.frames);
    const dp95 = on.p95Ms - off.p95Ms;
    const dr = onRate - offRate;
    dp95s.push(dp95); drates.push(dr);
    lines.push(`${r.toUpperCase()} | ${off.frames}/${on.frames} | ${fmt(off.p50Ms)}/${fmt(on.p50Ms)} | ${fmt(off.p95Ms)}/${fmt(on.p95Ms)} | ${signed(dp95)} | ${fmt(offRate)}/${fmt(onRate)} | ${signed(dr)} | ${fmt(off.peakAnimMs)}/${fmt(on.peakAnimMs)}`);
  }
  lines.push(`三对中位开销：ΔP95 ${signed(median(dp95s))} ms | Δ超预算占比 ${signed(median(drates))} 个百分点`);

  lines.push('');
  lines.push('【2. 分方向切换耗时与未展示统计（warmup + r1_on ~ r3_on）】');
  for (const r of ['warmup', ...ROUNDS]) {
    const key = `l3_diag_${r}_on`;
    const d = l3SwitchDiag[key];
    if (!d) continue;
    lines.push(`--- ${key}: submitted=${d.submitted} displayed=${d.displayed} supCommit=${d.supersededBeforeCommit} supDraw=${d.supersededBeforeDraw} skipPending=${d.skippedPendingUpdateDraws} fmExact=${d.fmExactMatched} fmApprox=${d.fmApproxMatched} fmUnmatchedDisp=${d.fmUnmatchedDisplayed} ---`);
    lines.push('方向 | sub/com/disp (supC/supD) | sub->com p50/p95 | com->draw p50/p95 | sub->draw p50/p95 | 首帧 total p50/p95/max (anim/meas/draw/issue/gpu p95)');
    for (const dir of DIRS) {
      const x = d.byDirection[dir];
      lines.push(
        `${dir.padEnd(4)} | ${x.submitted}/${x.committed}/${x.displayed} (${x.supersededBeforeCommit}/${x.supersededBeforeDraw})`
        + ` | ${fmt(x.submitToCommitMs.p50)}/${fmt(x.submitToCommitMs.p95)}`
        + ` | ${fmt(x.commitToDrawMs.p50)}/${fmt(x.commitToDrawMs.p95)}`
        + ` | ${fmt(x.submitToDrawMs.p50)}/${fmt(x.submitToDrawMs.p95)}`
        + ` | ${fmt(x.firstFrameTotalMs.p50)}/${fmt(x.firstFrameTotalMs.p95)}/${fmt(x.firstFrameTotalMs.max)}`
        + ` (${fmt(x.firstFrameAnimMs.p95)}/${fmt(x.firstFrameMeasMs.p95)}/${fmt(x.firstFrameDrawMs.p95)}/${fmt(x.firstFrameIssueMs.p95)}/${fmt(x.firstFrameGpuMs.p95)})`
      );
    }
  }

  // 【3. 按次切换子段拆账与最慢帧配对（仅当 timeline 含 setTextPrecompMs 时输出）】
  const allSwaps = { diff: [], alt: [], base: [] };
  const unattrList = [];
  for (const r of ROUNDS) {
    const d = l3SwitchDiag[`l3_diag_${r}_on`];
    if (!d) continue;
    if (d.unattributedTimings) unattrList.push(`${r}:${fmt(d.unattributedTimings.timedSumMs)}ms`);
    for (const row of d.timeline || []) {
      if (row.status === 'displayed' && Number.isFinite(row.setTextPrecompMs) && allSwaps[row.dir]) {
        allSwaps[row.dir].push({ round: r, ...row });
      }
    }
  }
  const hasTimings = DIRS.some(dir => allSwaps[dir].length > 0);
  if (hasTimings) {
    lines.push('');
    lines.push('【3. 按切换子段拆账（r1_on ~ r3_on 合并，按单次切换配对，不叠加独立 P95）】');
    if (unattrList.length) lines.push(`未归因子段耗时：${unattrList.join(' | ')}`);
    lines.push('方向(n) | 指标 | p50 | p95 | max | mean (ms)');
    const tCols = [
      ['fmAnimMs', row => row.fmAnimMs],
      ['setTextPrecompMs', row => row.setTextPrecompMs],
      ['setTextPlainMs', row => row.setTextPlainMs],
      ['rebuildGeoMs', row => row.rebuildGeoMs],
      ['codeMeasureMs', row => row.codeMeasureMs],
      ['tableMeasureMs', row => row.tableMeasureMs],
      ['timedSumMs', row => row.timedSumMs],
      ['animMinusTimedMs', row => (Number.isFinite(row.fmAnimMs) ? row.fmAnimMs - row.timedSumMs : NaN)],
    ];
    for (const dir of DIRS) {
      const list = allSwaps[dir];
      for (const [name, fn] of tCols) {
        const vals = list.map(fn).filter(Number.isFinite);
        const st = pctStats(vals);
        if (st.max === 0 && name !== 'fmAnimMs' && name !== 'timedSumMs' && name !== 'animMinusTimedMs') continue;
        lines.push(`${`${dir}(${list.length})`.padEnd(8)} | ${name.padEnd(17)} | ${fmt(st.p50).padStart(6)} | ${fmt(st.p95).padStart(6)} | ${fmt(st.max).padStart(6)} | ${fmt(st.mean).padStart(6)}`);
      }
    }
    lines.push('');
    lines.push('最慢单次切换逐帧配对（按 fmAnimMs 降序）：');
    lines.push('方向  | 轮次#次(gen)   | total  | anim   | meas | draw | setPre(n)   | setPln(n)  | rebGeo(n)   | codeM | tblM  | anim-sum | edgeReb/Tot (pre/pln/drw)');
    const topPlan = [['alt', 6], ['diff', 4], ['base', 3]];
    for (const [dir, lim] of topPlan) {
      const sorted = [...allSwaps[dir]]
        .filter(x => Number.isFinite(x.fmAnimMs))
        .sort((a, b) => b.fmAnimMs - a.fmAnimMs)
        .slice(0, lim);
      for (const x of sorted) {
        const tag = `${x.round}#${x.swap}(${x.gen})`.padEnd(14);
        const rem = x.fmAnimMs - x.timedSumMs;
        lines.push(
          `${dir.padEnd(5)} | ${tag} | ${fmt(x.fmTotalMs).padStart(6)} | ${fmt(x.fmAnimMs).padStart(6)} | ${fmt(x.fmMeasMs).padStart(4)} | ${fmt(x.fmDrawMs).padStart(4)}`
          + ` | ${fmt(x.setTextPrecompMs).padStart(5)}(${String(x.setPrecompCnt ?? 0).padStart(2)})`
          + ` | ${fmt(x.setTextPlainMs).padStart(5)}(${String(x.setPlainCnt ?? 0).padStart(1)})`
          + ` | ${fmt(x.rebuildGeoMs).padStart(5)}(${String(x.rebuildGeoCnt ?? 0).padStart(2)})`
          + ` | ${fmt(x.codeMeasureMs).padStart(5)} | ${fmt(x.tableMeasureMs).padStart(5)} | ${signed(rem).padStart(8)}`
          + ` | ${x.edgeInRebuild ?? 0}/${x.edgeTotal ?? 0} (${x.edgeInSetPrecomp ?? 0}/${x.edgeInSetPlain ?? 0}/${x.edgeInDraw ?? 0})`
        );
      }
    }
  }

  lines.push('');
  lines.push('【4. 分方向细粒度计数（取 r1_on / r2_on / r3_on 之和）】');
  const keys = [
    'paraFormatCalls', 'builtCacheHits', 'builtCacheMisses',
    'precomputedLookups', 'precomputedHits', 'precomputedMisses',
    'setRichCalls', 'setTextSkipPrecomp', 'setTextSkipPlain', 'setTextPrecomp', 'setTextParamsMismatch', 'setTextPlain',
    'rebuildFromBind', 'rebuildFromLayout', 'rebuildFromLayoutPosOnly', 'rebuildFromSelection', 'rebuildFromOther',
    'rebuildActualGeoPasses', 'rebuildWastedBeforeDraw', 'rebuildWastedAfterBind', 'rebuildWastedAfterLayout',
    'paraDraws', 'primaryHorizontalCalls', 'primaryHorizontalDupOffsets', 'secondaryHorizontalCalls',
    'codeBindCalls', 'codeBoundKeyHits', 'codeSetTextCalls', 'codeHlCacheHits', 'codeHlCacheMisses', 'codeMeasureCalls', 'codeLayoutCalls',
    'tableMeasureCalls',
    'edgeCalls', 'edgeCallsInRebuild', 'edgeCallsInSetTextPrecomp', 'edgeCallsInSetTextPlain', 'edgeCallsInParaDraw',
    'edgeEligible', 'edgeCacheHits', 'edgeCacheMisses', 'edgeBlockedByLetterSp', 'edgeIneligibleOther', 'edgeSigSwitches',
  ];
  const sums = { diff: {}, alt: {}, base: {}, total: {} };
  for (const k of keys) { sums.diff[k] = 0; sums.alt[k] = 0; sums.base[k] = 0; sums.total[k] = 0; }
  for (const r of ROUNDS) {
    const d = l3SwitchDiag[`l3_diag_${r}_on`];
    if (!d) continue;
    for (const dir of DIRS) {
      const c = d.byDirection[dir]?.counters || {};
      for (const k of keys) sums[dir][k] += (c[k] || 0);
    }
    const tc = d.totalCounters || {};
    for (const k of keys) sums.total[k] += (tc[k] || 0);
  }
  lines.push('指标 | diff | alt | base | total(含未归因)');
  for (const k of keys) {
    lines.push(`${k.padEnd(28)} | ${sums.diff[k]} | ${sums.alt[k]} | ${sums.base[k]} | ${sums.total[k]}`);
  }
  return lines.join('\n');
}

if (import.meta.main) {
  if (process.argv.length !== 3) {
    console.error('用法：node scripts/analyze-l3-diag.mjs <l3-diag-*.json>');
    process.exit(1);
  }
  console.log(analyze(JSON.parse(readFileSync(process.argv[2], 'utf8'))));
}
