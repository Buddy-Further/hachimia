#!/usr/bin/env node
/**
 * 第二刀 A（CodeEdgeMetricsCache 非零 letterSpacing 查表）同包三态校验与交错 A/B 报告解析器。
 * 用法：node scripts/analyze-edge-ab.mjs <edge-width-ab-*.json>
 */
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

function pct(arr, p) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  return s[Math.min(s.length - 1, Math.floor(s.length * p))];
}

function median(arr) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  const m = Math.floor(s.length / 2);
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
}

function sum(arr) { return arr.reduce((a, b) => a + b, 0); }
function mean(arr) { return arr.length ? sum(arr) / arr.length : 0; }
function f2(v) { return Number(v || 0).toFixed(2); }
function s2(v) { return (v >= 0 ? '+' : '') + f2(v); }

function pickAltRows(diag, filterFn) {
  if (!diag || !Array.isArray(diag.timeline)) return [];
  return diag.timeline.filter((r) => r.dir === 'alt' && r.status === 'displayed' && filterFn(r));
}

function isExactFm(r) {
  return r.fmTotalMs > 0 && (r.fmExact === true || r.fmExact === undefined);
}

export function analyzeEdgeAbReport(data) {
  const meta = data.meta || {};
  const sc = data.scenarios || {};
  const l3 = data.l3SwitchDiag || {};
  const edge = data.edgeWidthComparison || {};
  const syn = edge.syntheticVerify || null;
  const stStats = edge.stageEdgeStats || {};

  const lines = [];
  lines.push(`=== L3 边缘字宽缓存 A/B 报告 | Seed ${meta.seed} | ${meta.refreshHz}Hz | ${meta.windowPx} | ${meta.skin}/${meta.dark ? 'dark' : 'light'} ===`);
  lines.push(`summary: trip=${data.summary?.circuitTrip || 'none'} fallbacks=${data.summary?.totalFallbacks ?? 0} temp=${meta.peakTempC}C`);
  lines.push('');

  // 1. VERIFY 影子双算校验
  lines.push('【1. 真机 VERIFY 影子双算校验（严禁用于性能汇报）】');
  if (syn) {
    lines.push(`合成边界 ${syn.caseCount} 场景：allPassed=${syn.allPassed} | verifyHits=${syn.totalVerifyHits} | verifyMismatches=${syn.totalVerifyMismatches}${syn.firstMismatch ? ' | first=' + syn.firstMismatch : ''}`);
    for (const c of (syn.cases || [])) {
      lines.push(`  - [${c.pass ? 'PASS' : 'FAIL'}] ${c.name}: calls=${c.calls} elig=${c.eligible} hits=${c.hits} native=${c.nativeMeasures} sigSw=${c.sigSwitches} verify=${c.verifyHits} mismatch=${c.verifyMismatches}${c.note ? ' (' + c.note + ')' : ''}${c.firstMismatch ? ' MISMATCH=' + c.firstMismatch : ''}`);
    }
  } else {
    lines.push('合成边界场景：缺失');
  }
  const vStat = stStats.edge_verify_suite;
  const vDiag = l3.edge_verify_suite;
  if (vStat) {
    lines.push(`L3 真实 60 切 MODE_VERIFY：calls=${vStat.calls} elig=${vStat.eligible} hits=${vStat.hits} misses=${vStat.misses} blockedLs=${vStat.blockedByLetterSp} native=${vStat.nativeMeasures} | verifyHits=${vStat.verifyHits} | verifyMismatches=${vStat.verifyMismatches} | geoMode=${vStat.geoMode}`);
    if (vStat.firstMismatch) lines.push(`  L3 VERIFY 首个错配：${vStat.firstMismatch}`);
  }
  if (vDiag) {
    lines.push(`L3 VERIFY 切换归因：submitted=${vDiag.submitted} displayed=${vDiag.displayed} fmExact=${vDiag.fmExactMatched} fmApprox=${vDiag.fmApproxMatched} unattrTime=${f2(vDiag.unattributedTimings?.timedSumMs)}ms`);
  }
  const totVHits = (syn?.totalVerifyHits || 0) + (vStat?.verifyHits || 0);
  const totVMis = (syn?.totalVerifyMismatches || 0) + (vStat?.verifyMismatches || 0);
  lines.push(`>>> VERIFY 总计：共比对 ${totVHits} 次真实命中，最终整数占位宽度错配 ${totVMis} 次 <<<`);
  lines.push('');

  // 2. 暖复切交错 A/B（edge_l3_r1..r3，去 warmup，两臂几何缓存均 ON）
  lines.push('【2. L3 暖复切交错 A/B（两臂几何缓存均 ON，仅切非零字距开关，去 warmup）】');
  lines.push('轮次 | 整关 P95 OFF/ON (Δms) | >8.33ms帧 OFF/ON (Δ帧) | 暖->alt 首帧 P95 OFF/ON (Δms) | 暖->alt draw P95 OFF/ON (Δms) | 绘制期请求->实际测宽/切 OFF vs ON');
  const dStageP95 = [], dWarmAltP95 = [], dWarmDrawP95 = [];
  let sumOver8Off = 0, sumFramesOff = 0, sumOver8On = 0, sumFramesOn = 0;
  const warmOffAll = [], warmOnAll = [];
  const l3ColdOffAll = [], l3ColdOnAll = [];

  for (const r of ['r1', 'r2', 'r3']) {
    const kOff = `edge_l3_${r}_off`, kOn = `edge_l3_${r}_on`;
    const sOff = sc[kOff], sOn = sc[kOn];
    const dOff = l3[kOff], dOn = l3[kOn];
    if (!sOff || !sOn || !dOff || !dOn) continue;

    const wOff = pickAltRows(dOff, (x) => x.swap > 1 && isExactFm(x));
    const wOn = pickAltRows(dOn, (x) => x.swap > 1 && isExactFm(x));
    warmOffAll.push(...wOff);
    warmOnAll.push(...wOn);
    l3ColdOffAll.push(...pickAltRows(dOff, (x) => x.swap === 1 && isExactFm(x)));
    l3ColdOnAll.push(...pickAltRows(dOn, (x) => x.swap === 1 && isExactFm(x)));

    const dpStage = sOn.p95Ms - sOff.p95Ms;
    const altP95Off = pct(wOff.map((x) => x.fmTotalMs), 0.95);
    const altP95On = pct(wOn.map((x) => x.fmTotalMs), 0.95);
    const dpAlt = altP95On - altP95Off;
    const drwP95Off = pct(wOff.map((x) => x.fmDrawMs), 0.95);
    const drwP95On = pct(wOn.map((x) => x.fmDrawMs), 0.95);
    const dpDrw = drwP95On - drwP95Off;

    dStageP95.push(dpStage);
    dWarmAltP95.push(dpAlt);
    dWarmDrawP95.push(dpDrw);
    sumOver8Off += (sOff.over8ms || 0); sumFramesOff += (sOff.frames || 0);
    sumOver8On += (sOn.over8ms || 0); sumFramesOn += (sOn.frames || 0);

    const drawReqOff = mean(wOff.map((x) => x.edgeInDraw || 0));
    const drawNatOff = mean(wOff.map((x) => x.edgeNativeInDraw || 0));
    const drawReqOn = mean(wOn.map((x) => x.edgeInDraw || 0));
    const drawNatOn = mean(wOn.map((x) => x.edgeNativeInDraw || 0));
    lines.push(
      `${r.toUpperCase()} | ${f2(sOff.p95Ms)}/${f2(sOn.p95Ms)} (${s2(dpStage)}) | ` +
      `${sOff.over8ms}/${sOff.frames} vs ${sOn.over8ms}/${sOn.frames} (${(sOn.over8ms - sOff.over8ms) >= 0 ? '+' : ''}${sOn.over8ms - sOff.over8ms}) | ` +
      `${f2(altP95Off)}/${f2(altP95On)} (${s2(dpAlt)}, n=${wOff.length}/${wOn.length}) | ` +
      `${f2(drwP95Off)}/${f2(drwP95On)} (${s2(dpDrw)}) | ` +
      `OFF ${f2(drawReqOff)}->${f2(drawNatOff)} | ON ${f2(drawReqOn)}->${f2(drawNatOn)}`
    );
  }
  if (dStageP95.length) {
    lines.push(`三对中位变化：整关 ΔP95 ${s2(median(dStageP95))} ms | 暖->alt 首帧 ΔP95 ${s2(median(dWarmAltP95))} ms | 暖->alt draw ΔP95 ${s2(median(dWarmDrawP95))} ms`);
    lines.push(`正式三轮合计 >8.33ms 帧数：OFF ${sumOver8Off}/${sumFramesOff} (${f2(sumFramesOff ? sumOver8Off * 100 / sumFramesOff : 0)}%) -> ON ${sumOver8On}/${sumFramesOn} (${f2(sumFramesOn ? sumOver8On * 100 / sumFramesOn : 0)}%) (Δ ${sumOver8On - sumOver8Off >= 0 ? '+' : ''}${sumOver8On - sumOver8Off} 帧)`);
  }
  if (warmOffAll.length && warmOnAll.length) {
    lines.push(formatPooledAlt('暖复切合并 OFF', warmOffAll));
    lines.push(formatPooledAlt('暖复切合并 ON ', warmOnAll));
  }
  lines.push('');

  // 3. 独立冷首显交错 A/B（edge_cold_alt_r1..r2，每轮 10 次、共 20 次独立冷 ->alt）
  lines.push('【3. 独立冷首显 ->alt 交错 A/B（每次 ->alt 前清几何+边宽缓存，80ms 节奏，n=20/臂）】');
  lines.push('轮次 | >8.33ms帧 OFF/ON | 冷->alt 首帧 P50 OFF/ON (Δms) | 冷->alt 首帧 P95 OFF/ON (Δms) | rebuildGeo P95 OFF/ON | 重建测宽/切 OFF->ON | 绘制测宽/切 OFF->ON');
  const coldOffAll = [], coldOnAll = [];
  const dColdP50 = [], dColdP95 = [];
  let cOver8Off = 0, cFramesOff = 0, cOver8On = 0, cFramesOn = 0;

  for (const r of ['r1', 'r2']) {
    const kOff = `edge_cold_alt_${r}_off`, kOn = `edge_cold_alt_${r}_on`;
    const sOff = sc[kOff], sOn = sc[kOn];
    const dOff = l3[kOff], dOn = l3[kOn];
    if (!sOff || !sOn || !dOff || !dOn) continue;

    const cOff = pickAltRows(dOff, (x) => isExactFm(x));
    const cOn = pickAltRows(dOn, (x) => isExactFm(x));
    coldOffAll.push(...cOff);
    coldOnAll.push(...cOn);
    cOver8Off += (sOff.over8ms || 0); cFramesOff += (sOff.frames || 0);
    cOver8On += (sOn.over8ms || 0); cFramesOn += (sOn.frames || 0);

    const p50Off = pct(cOff.map((x) => x.fmTotalMs), 0.50);
    const p50On = pct(cOn.map((x) => x.fmTotalMs), 0.50);
    const p95Off = pct(cOff.map((x) => x.fmTotalMs), 0.95);
    const p95On = pct(cOn.map((x) => x.fmTotalMs), 0.95);
    dColdP50.push(p50On - p50Off);
    dColdP95.push(p95On - p95Off);

    const rebP95Off = pct(cOff.map((x) => x.rebuildGeoMs || 0), 0.95);
    const rebP95On = pct(cOn.map((x) => x.rebuildGeoMs || 0), 0.95);
    const rebNatOff = mean(cOff.map((x) => x.edgeNativeInRebuild || 0));
    const rebNatOn = mean(cOn.map((x) => x.edgeNativeInRebuild || 0));
    const drwNatOff = mean(cOff.map((x) => x.edgeNativeInDraw || 0));
    const drwNatOn = mean(cOn.map((x) => x.edgeNativeInDraw || 0));

    lines.push(
      `${r.toUpperCase()} | ${sOff.over8ms}/${sOff.frames} vs ${sOn.over8ms}/${sOn.frames} | ` +
      `${f2(p50Off)}/${f2(p50On)} (${s2(p50On - p50Off)}, n=${cOff.length}/${cOn.length}) | ` +
      `${f2(p95Off)}/${f2(p95On)} (${s2(p95On - p95Off)}) | ` +
      `${f2(rebP95Off)}/${f2(rebP95On)} | ` +
      `${f2(rebNatOff)}->${f2(rebNatOn)} | ${f2(drwNatOff)}->${f2(drwNatOn)}`
    );
  }
  if (coldOffAll.length && coldOnAll.length) {
    lines.push(`两对冷首显中位变化：ΔP50 ${s2(median(dColdP50))} ms | ΔP95 ${s2(median(dColdP95))} ms | >8.33ms 帧 OFF ${cOver8Off}/${cFramesOff} -> ON ${cOver8On}/${cFramesOn}`);
    lines.push(formatPooledAlt('独立冷首显合并 OFF', coldOffAll));
    lines.push(formatPooledAlt('独立冷首显合并 ON ', coldOnAll));
  }
  if (l3ColdOffAll.length && l3ColdOnAll.length) {
    lines.push(`附：常规 L3 swap#1 冷首显 (n=${l3ColdOffAll.length}/${l3ColdOnAll.length}): OFF [${l3ColdOffAll.map((x) => f2(x.fmTotalMs)).join(', ')}]ms | ON [${l3ColdOnAll.map((x) => f2(x.fmTotalMs)).join(', ')}]ms`);
  }
  lines.push('');

  // 4. 各阶段边宽缓存与几何缓存一致性审计
  lines.push('【4. 各阶段边宽缓存统计与几何缓存/PrecomputedText 一致性审计】');
  for (const [sid, st] of Object.entries(stStats)) {
    const altC = l3[sid]?.byDirection?.alt?.counters;
    const preStr = altC ? ` pre=${altC.precomputedHits ?? 0}/${altC.precomputedLookups ?? 0}` : '';
    lines.push(
      `  ${sid.padEnd(20)} edge=${String(st.mode).padEnd(6)} geo=${String(st.geoMode).padEnd(3)}(h=${st.geoHits}/m=${st.geoMisses})${preStr} ` +
      `calls=${st.calls} elig=${st.eligible} hits=${st.hits} misses=${st.misses} blkLs=${st.blockedByLetterSp} sigSw=${st.sigSwitches} native=${st.nativeMeasures}`
    );
  }

  return lines.join('\n');
}

function formatPooledAlt(label, rows) {
  const tot = rows.map((x) => x.fmTotalMs);
  const anim = rows.map((x) => x.fmAnimMs);
  const drw = rows.map((x) => x.fmDrawMs);
  const reb = rows.map((x) => x.rebuildGeoMs || 0);
  const eTot = mean(rows.map((x) => x.edgeTotal || 0));
  const eElig = mean(rows.map((x) => x.edgeEligible || 0));
  const eHits = mean(rows.map((x) => x.edgeHits || 0));
  const eNat = mean(rows.map((x) => x.edgeNative || 0));
  const eReb = mean(rows.map((x) => x.edgeInRebuild || 0));
  const eRebNat = mean(rows.map((x) => x.edgeNativeInRebuild || 0));
  const eDrw = mean(rows.map((x) => x.edgeInDraw || 0));
  const eDrwNat = mean(rows.map((x) => x.edgeNativeInDraw || 0));
  return `${label} (n=${rows.length}): total p50=${f2(pct(tot, 0.50))} p95=${f2(pct(tot, 0.95))} max=${f2(Math.max(...tot))}ms | ` +
    `anim p50=${f2(pct(anim, 0.50))} p95=${f2(pct(anim, 0.95))} | draw p50=${f2(pct(drw, 0.50))} p95=${f2(pct(drw, 0.95))} | ` +
    `rebGeo p50=${f2(pct(reb, 0.50))} p95=${f2(pct(reb, 0.95))} | ` +
    `edge/切 tot=${f2(eTot)} elig=${f2(eElig)} hit=${f2(eHits)} native=${f2(eNat)} (reb ${f2(eReb)}->${f2(eRebNat)}, draw ${f2(eDrw)}->${f2(eDrwNat)})`;
}

const isCli = process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
if (isCli) {
  const p = process.argv[2];
  if (!p) {
    console.error('Usage: node scripts/analyze-edge-ab.mjs <edge-width-ab-*.json>');
    process.exit(1);
  }
  const data = JSON.parse(fs.readFileSync(p, 'utf8'));
  console.log(analyzeEdgeAbReport(data));
}
