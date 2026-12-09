#!/usr/bin/env node
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

function pct(arr, p) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  return s[Math.min(s.length - 1, Math.floor(s.length * p))];
}
function med(arr) { return pct(arr, 0.5); }
function mean(arr) { return arr.length ? arr.reduce((a, b) => a + b, 0) / arr.length : 0; }
function f2(v) { return Number(v || 0).toFixed(2); }
function s2(v) { return (v >= 0 ? '+' : '') + f2(v); }

export function summarizeDirection(l3Stage, dirName, minSwapExclusive = -1) {
  const tl = (l3Stage?.timeline || []).filter(
    (r) => r.dir === dirName && r.status === 'displayed' && r.fmExact && r.swap > minSwapExclusive
  );
  const tot = tl.map((r) => r.fmTotalMs);
  const anim = tl.map((r) => r.fmAnimMs);
  const draw = tl.map((r) => r.fmDrawMs);
  const cm = tl.map((r) => r.codeMeasureMs ?? 0);
  const hits = tl.reduce((a, r) => a + (r.codeWidthHits || 0), 0);
  const misses = tl.reduce((a, r) => a + (r.codeWidthMisses || 0), 0);
  const bypass = tl.reduce((a, r) => a + (r.codeWidthBypassed || 0), 0);
  const over833 = tot.filter((v) => v > 8.33).length;
  return {
    n: tl.length,
    totalP50: pct(tot, 0.5),
    totalP95: pct(tot, 0.95),
    totalMax: tot.length ? Math.max(...tot) : 0,
    animP50: pct(anim, 0.5),
    animP95: pct(anim, 0.95),
    drawP50: pct(draw, 0.5),
    codeMeasP50: pct(cm, 0.5),
    codeMeasP95: pct(cm, 0.95),
    codeMeasMean: mean(cm),
    hits, misses, bypass, over833,
  };
}

export function splitStageOver833(scenario, l3Stage) {
  const totalFrames = scenario?.frames || 0;
  const totalOver = scenario?.over8ms || 0;
  const tl = (l3Stage?.timeline || []).filter((r) => r.status === 'displayed' && r.fmExact);
  const swapOver = tl.filter((r) => r.fmTotalMs > 8.33).length;
  const nonSwapFrames = Math.max(0, totalFrames - tl.length);
  const nonSwapOver = Math.max(0, totalOver - swapOver);
  return { totalFrames, totalOver, swapFrames: tl.length, swapOver, nonSwapFrames, nonSwapOver };
}

export function analyzeCodeWidthAb(report) {
  const meta = report.meta || {};
  const summary = report.summary || {};
  const scenarios = report.scenarios || {};
  const l3 = report.l3SwitchDiag || {};
  const cw = report.codeWidthComparison || {};
  const syn = cw.syntheticVerify || null;
  const ws = cw.stageWidthStats || {};
  const stackOn = cw.stackProfileOn || null;

  const pairs = [
    ['R1', 'codew_r1_off', 'codew_r1_on'],
    ['R2', 'codew_r2_off', 'codew_r2_on'],
    ['R3', 'codew_r3_off', 'codew_r3_on'],
  ];

  const lines = [];
  lines.push(`=== L3 代码宽度缓存 A/B 验收报告 (B1) | Seed ${meta.seed} | ${meta.refreshHz}Hz | ${meta.widthPx}x${meta.heightPx} | ${meta.skin}/${meta.dark ? 'dark' : 'light'} ===`);
  lines.push(`summary: trip=${summary.tripReason || 'none'} fallbacks=${summary.totalFallbacks ?? 0} temp=${summary.peakTempC ?? '?'}C`);

  // 1. VERIFY
  lines.push('\n【1. 双全新 Holder 合成 VERIFY + 真实 L3 60切 VERIFY（不计性能）】');
  if (syn) {
    lines.push(`  合成双 Holder 套件: allOk=${syn.allOk} cases=${syn.caseCount} firstFailure=${syn.firstFailure || 'none'}`);
    for (const c of syn.cases || []) {
      lines.push(`    [${c.ok ? 'PASS' : 'FAIL'}] ${c.name}: ${c.detail}`);
    }
  }
  const lv = ws.codew_verify;
  if (lv) {
    lines.push(`  真实 L3 codew_verify: mode=${lv.mode} eligible=${lv.eligible} hits=${lv.hits} misses=${lv.misses} verifyChecks=${lv.verifyChecks} verifyMismatches=${lv.verifyMismatches} firstMismatch=${lv.firstMismatchDetail || 'none'}`);
  }

  // 2. Warm ->diff paired (both strict warm swap>0 n=19 and full n=20)
  lines.push('\n【2. 暖复切 ->diff 逐轮配对（仅统计命中后的暖切 swap>0, n=19/臂；括号内为含首切冷 miss 全 20 切）】');
  lines.push('轮次 | codeMeas P50 OFF→ON (Δms) | codeMeas P95 OFF→ON (Δms) | 首帧 P50 OFF→ON (Δms) | 首帧 P95 OFF→ON (Δms) | 全20切首帧P95 OFF→ON (Δms) | ON命中/冷miss');
  const dCmP50 = [], dCmP95 = [], dTotP50 = [], dTotP95 = [], dAllP95 = [];
  for (const [label, offId, onId] of pairs) {
    const offW = summarizeDirection(l3[offId], 'diff', 0);
    const onW = summarizeDirection(l3[onId], 'diff', 0);
    const offA = summarizeDirection(l3[offId], 'diff', -1);
    const onA = summarizeDirection(l3[onId], 'diff', -1);
    dCmP50.push(onW.codeMeasP50 - offW.codeMeasP50);
    dCmP95.push(onW.codeMeasP95 - offW.codeMeasP95);
    dTotP50.push(onW.totalP50 - offW.totalP50);
    dTotP95.push(onW.totalP95 - offW.totalP95);
    dAllP95.push(onA.totalP95 - offA.totalP95);
    lines.push(
      `${label} | ${f2(offW.codeMeasP50)}→${f2(onW.codeMeasP50)} (${s2(onW.codeMeasP50 - offW.codeMeasP50)})`
      + ` | ${f2(offW.codeMeasP95)}→${f2(onW.codeMeasP95)} (${s2(onW.codeMeasP95 - offW.codeMeasP95)})`
      + ` | ${f2(offW.totalP50)}→${f2(onW.totalP50)} (${s2(onW.totalP50 - offW.totalP50)})`
      + ` | ${f2(offW.totalP95)}→${f2(onW.totalP95)} (${s2(onW.totalP95 - offW.totalP95)})`
      + ` | ${f2(offA.totalP95)}→${f2(onA.totalP95)} (${s2(onA.totalP95 - offA.totalP95)})`
      + ` | h=${onA.hits}/m=${onA.misses}`
    );
  }
  lines.push(`三对中位差值(->diff 暖19切): ΔcodeMeasP50=${s2(med(dCmP50))}ms | ΔcodeMeasP95=${s2(med(dCmP95))}ms | Δ首帧P50=${s2(med(dTotP50))}ms | Δ首帧P95=${s2(med(dTotP95))}ms | 全20切ΔP95=${s2(med(dAllP95))}ms`);

  // 3. Warm ->base paired
  lines.push('\n【3. 暖复切 ->base 逐轮配对（暖切 swap>2, n=19/臂）】');
  const bCmP50 = [], bTotP50 = [], bTotP95 = [];
  for (const [label, offId, onId] of pairs) {
    const offW = summarizeDirection(l3[offId], 'base', 2);
    const onW = summarizeDirection(l3[onId], 'base', 2);
    const onA = summarizeDirection(l3[onId], 'base', -1);
    bCmP50.push(onW.codeMeasP50 - offW.codeMeasP50);
    bTotP50.push(onW.totalP50 - offW.totalP50);
    bTotP95.push(onW.totalP95 - offW.totalP95);
    lines.push(
      `  ${label} | codeMeas P50 ${f2(offW.codeMeasP50)}→${f2(onW.codeMeasP50)} (${s2(onW.codeMeasP50 - offW.codeMeasP50)})`
      + ` | 首帧 P50 ${f2(offW.totalP50)}→${f2(onW.totalP50)} (${s2(onW.totalP50 - offW.totalP50)})`
      + ` | 首帧 P95 ${f2(offW.totalP95)}→${f2(onW.totalP95)} (${s2(onW.totalP95 - offW.totalP95)})`
      + ` | ON h=${onA.hits}/m=${onA.misses}`
    );
  }
  lines.push(`三对中位差值(->base 暖19切): ΔcodeMeasP50=${s2(med(bCmP50))}ms | Δ首帧P50=${s2(med(bTotP50))}ms | Δ首帧P95=${s2(med(bTotP95))}ms`);

  // 4. Cold miss pair
  if (l3.codew_cold_off && l3.codew_cold_on) {
    lines.push('\n【4. 独立冷 Miss 对照（codew_cold_off vs codew_cold_on，每次 ->diff/->base 前清空宽度缓存，n=20/方向）】');
    for (const dir of ['diff', 'base']) {
      const cOff = summarizeDirection(l3.codew_cold_off, dir, -1);
      const cOn = summarizeDirection(l3.codew_cold_on, dir, -1);
      lines.push(
        `  冷 ->${dir} (n=${cOff.n}/${cOn.n}): codeMeas P50 ${f2(cOff.codeMeasP50)}→${f2(cOn.codeMeasP50)} (${s2(cOn.codeMeasP50 - cOff.codeMeasP50)})`
        + ` | 首帧 P50 ${f2(cOff.totalP50)}→${f2(cOn.totalP50)} (${s2(cOn.totalP50 - cOff.totalP50)})`
        + ` | 首帧 P95 ${f2(cOff.totalP95)}→${f2(cOn.totalP95)} (${s2(cOn.totalP95 - cOff.totalP95)})`
        + ` | ON h=${cOn.hits}/m=${cOn.misses}/byp=${cOn.bypass}`
      );
    }
  }

  // 5. >8.33ms split
  lines.push('\n【5. 整关 >8.33ms 帧预算拆分（切换首帧 vs 非切换帧，正式三轮）】');
  let offSw = 0, onSw = 0, offNs = 0, onNs = 0, offTot = 0, onTot = 0;
  for (const [label, offId, onId] of pairs) {
    const so = splitStageOver833(scenarios[offId], l3[offId]);
    const sn = splitStageOver833(scenarios[onId], l3[onId]);
    offSw += so.swapOver; onSw += sn.swapOver;
    offNs += so.nonSwapOver; onNs += sn.nonSwapOver;
    offTot += so.totalOver; onTot += sn.totalOver;
    lines.push(
      `  ${label}: OFF 整关=${so.totalOver}/${so.totalFrames} (切换首帧=${so.swapOver}/${so.swapFrames}, 非切换=${so.nonSwapOver}/${so.nonSwapFrames})`
      + ` -> ON 整关=${sn.totalOver}/${sn.totalFrames} (切换首帧=${sn.swapOver}/${sn.swapFrames}, 非切换=${sn.nonSwapOver}/${sn.nonSwapFrames})`
    );
  }
  lines.push(`  三轮合计: 整关 ${offTot}→${onTot} (${s2(onTot - offTot).replace('.00', '')}) | 切换首帧 ${offSw}→${onSw} (${onSw - offSw >= 0 ? '+' : ''}${onSw - offSw}) | 非切换帧 ${offNs}→${onNs} (${onNs - offNs >= 0 ? '+' : ''}${onNs - offNs})`);

  // 6. Isolated stack profile on ON
  if (stackOn) {
    lines.push('\n【6. 隔离栈轮 codew_stack_on（ON 臂 CodeTextView.onMeasure 内部栈，不计性能）】');
    lines.push(`  总采样数: ${stackOn.totalSamples}`);
    for (const dir of ['diff', 'base']) {
      const dm = stackOn.byDirection?.[dir];
      if (!dm) continue;
      lines.push(`  ->${dir} (samples=${dm.samples}): buckets=${JSON.stringify(dm.buckets)}`);
      for (const ch of (dm.topChains || []).slice(0, 6)) lines.push(`    - ${ch}`);
    }
  }

  // 7. Parity audit
  lines.push('\n【7. 全阶段洁净度与三级缓存一致性审计】');
  for (const sid of Object.keys(ws)) {
    const w = ws[sid];
    const s = scenarios[sid] || {};
    const ld = l3[sid];
    const tc = ld?.totalCounters || {};
    const pre = ld ? `pre=${tc.precomputedHits}/${tc.precomputedLookups} disp=${ld.displayed}/${ld.submitted}(ex=${ld.fmExactMatched}) unattr=${ld.unattributedTimings?.timedSumMs}` : '';
    lines.push(
      `  ${sid.padEnd(18)} cw=${w.mode}(h=${w.hits}/m=${w.misses}/byp=${w.bypassed}/B=${w.usedBytes})`
      + ` geo=${w.geoMode}(h=${w.geoHits}/m=${w.geoMisses}) edge=${w.edgeMode}(nat=${w.edgeNative}) ${pre} p95=${f2(s.p95Ms)}ms`
    );
  }

  return {
    text: lines.join('\n'),
    medianDiffCodeMeasP50Delta: med(dCmP50),
    medianDiffFirstFrameP95Delta: med(dTotP95),
    verifyAllOk: Boolean(syn?.allOk) && (lv?.verifyMismatches ?? 0) === 0,
  };
}

const isCli = process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
if (isCli) {
  const file = process.argv[2];
  if (!file) { console.error('Usage: node scripts/analyze-code-width-ab.mjs <report.json>'); process.exit(2); }
  const report = JSON.parse(fs.readFileSync(file, 'utf8'));
  console.log(analyzeCodeWidthAb(report).text);
}
