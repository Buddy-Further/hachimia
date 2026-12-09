#!/usr/bin/env node
/**
 * 解析第一刀（跨 holder 几何缓存）同包三态（OFF / VERIFY / ON）验证与交错 A/B 报告：
 * 1. VERIFY 正确性结论（8 组真机合成边界场景 + 1 轮完整 60 次 L3 影子双算；明确不计入性能）
 * 2. ->alt 精确匹配首帧与子段拆账（分报首次冷 miss swap#1 与后续暖复切 swap#4..58，OFF vs ON 配对 R1..R3）
 * 3. L3 整关指标与缓存占用/淘汰审计
 * 4. cold_scroll_dense 关/开交错零回退核验
 */
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

function pct(arr, q) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  return s[Math.min(s.length - 1, Math.floor(s.length * q))];
}

function median(arr) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  const m = Math.floor(s.length / 2);
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
}

function mean(arr) {
  if (!arr.length) return 0;
  return arr.reduce((a, b) => a + b, 0) / arr.length;
}

function f2(v) { return Number(v ?? 0).toFixed(2); }
function s2(v) { const n = Number(v ?? 0); return (n >= 0 ? '+' : '') + n.toFixed(2); }

function summarizeAltSplit(rows) {
  const cold = rows.filter(r => r.swap === 1);
  const warmAll = rows.filter(r => r.swap > 1);
  const warmExact = warmAll.filter(r => r.fmExact === true && Number.isFinite(r.fmTotalMs));
  const allExact = rows.filter(r => r.fmExact === true && Number.isFinite(r.fmTotalMs));
  const pick = (list, key) => list.map(r => Number(r[key] ?? 0));
  return {
    coldCount: cold.length,
    coldExactCount: cold.filter(r => r.fmExact === true).length,
    coldFmTotal: cold.map(r => Number(r.fmTotalMs ?? -1)),
    coldFmAnim: cold.map(r => Number(r.fmAnimMs ?? -1)),
    coldRebuildGeo: pick(cold, 'rebuildGeoMs'),
    coldPrimHoriz: pick(cold, 'primHoriz'),
    coldEdgeInRebuild: pick(cold, 'edgeInRebuild'),
    coldGeoHits: pick(cold, 'geoCacheHits'),
    coldGeoMisses: pick(cold, 'geoCacheMisses'),
    warmCount: warmAll.length,
    warmExactCount: warmExact.length,
    warmFmTotalP50: pct(pick(warmExact, 'fmTotalMs'), 0.5),
    warmFmTotalP95: pct(pick(warmExact, 'fmTotalMs'), 0.95),
    warmFmTotalMax: warmExact.length ? Math.max(...pick(warmExact, 'fmTotalMs')) : 0,
    warmFmAnimP50: pct(pick(warmExact, 'fmAnimMs'), 0.5),
    warmFmAnimP95: pct(pick(warmExact, 'fmAnimMs'), 0.95),
    warmRebuildGeoP50: pct(pick(warmAll, 'rebuildGeoMs'), 0.5),
    warmRebuildGeoP95: pct(pick(warmAll, 'rebuildGeoMs'), 0.95),
    warmRebuildGeoMax: warmAll.length ? Math.max(...pick(warmAll, 'rebuildGeoMs')) : 0,
    warmPrimHorizMean: mean(pick(warmAll, 'primHoriz')),
    warmPrimHorizTotal: pick(warmAll, 'primHoriz').reduce((a, b) => a + b, 0),
    warmEdgeInRebuildMean: mean(pick(warmAll, 'edgeInRebuild')),
    warmEdgeInRebuildTotal: pick(warmAll, 'edgeInRebuild').reduce((a, b) => a + b, 0),
    warmGeoHitsTotal: pick(warmAll, 'geoCacheHits').reduce((a, b) => a + b, 0),
    warmGeoMissesTotal: pick(warmAll, 'geoCacheMisses').reduce((a, b) => a + b, 0),
    warmGeoBypassedTotal: pick(warmAll, 'geoCacheBypassed').reduce((a, b) => a + b, 0),
    allExactCount: allExact.length,
    allExactFmTotalP50: pct(pick(allExact, 'fmTotalMs'), 0.5),
    allExactFmTotalP95: pct(pick(allExact, 'fmTotalMs'), 0.95),
  };
}

export function analyzeGeoAbReport(report) {
  const lines = [];
  const meta = report.meta || {};
  const sc = report.scenarios || {};
  const l3 = report.l3SwitchDiag || {};
  const gc = report.geoCacheComparison || {};
  const stStats = gc.stageCacheStats || {};

  lines.push(`=== L3 几何缓存 A/B 报告 | Seed ${meta.seed} | ${meta.refreshHz}Hz | ${meta.windowPx} | ${meta.skin}/${meta.dark ? 'dark' : 'light'} ===`);
  lines.push(`summary: trip=${report.summary?.circuitTrip} fallbacks=${report.summary?.totalFallbacks} temp=${meta.peakTempC}C`);
  lines.push('');

  // 1. VERIFY 正确性结果（不用于性能比较）
  lines.push('【1. 真机 VERIFY 影子双算校验（严禁用于性能汇报）】');
  const syn = gc.syntheticVerify;
  if (syn) {
    lines.push(`合成边界 8 场景：allPassed=${syn.allPassed} (${syn.caseCount}项) | verifyHits=${syn.totalVerifyHits} | verifyMismatches=${syn.totalVerifyMismatches}${syn.firstMismatch ? ' | first=' + syn.firstMismatch : ''}`);
    for (const c of (syn.cases || [])) {
      lines.push(`  - [${c.pass ? 'PASS' : 'FAIL'}] ${c.name}: hits=${c.hits} misses=${c.misses} verify=${c.verifyHits} mismatch=${c.verifyMismatches} (${c.note})${c.firstMismatch ? ' err=' + c.firstMismatch : ''}`);
    }
  } else {
    lines.push('合成边界场景：缺失');
  }
  const vL3 = stStats.geo_verify_suite;
  const vDiag = l3.geo_verify_suite;
  if (vL3) {
    lines.push(`L3 真实 60 切 MODE_VERIFY：hits=${vL3.hits} misses=${vL3.misses} bypassed=${vL3.bypassed} evict=${vL3.evictions} | verifyHits=${vL3.verifyHits} | verifyMismatches=${vL3.verifyMismatches}${vL3.firstMismatch ? ' | first=' + vL3.firstMismatch : ''} | entries=${vL3.entries} bytes=${vL3.bytes}`);
  }
  if (vDiag) {
    lines.push(`L3 VERIFY 切换归因：submitted=${vDiag.submitted} displayed=${vDiag.displayed} fmExact=${vDiag.fmExactMatched} fmApprox=${vDiag.fmApproxMatched} unattrTime=${f2(vDiag.unattributedTimings?.timedSumMs)}ms`);
  }
  const totalVerifyHits = Number(syn?.totalVerifyHits ?? 0) + Number(vL3?.verifyHits ?? 0);
  const totalVerifyMismatches = Number(syn?.totalVerifyMismatches ?? 0) + Number(vL3?.verifyMismatches ?? 0);
  lines.push(`>>> VERIFY 总计：共影子比对 ${totalVerifyHits} 次真实命中，错配 ${totalVerifyMismatches} 次 <<<`);
  lines.push('');

  // 2. L3 OFF vs ON 交错 A/B（每臂清缓存起点，精确匹配 ->alt 首帧拆冷/暖）
  lines.push('【2. L3 交错 A/B（每臂清几何缓存起点，同探针 OFF vs ON，去 warmup）】');
  lines.push('轮次 | 整关 P95 OFF/ON (Δms) | 超8ms占比 OFF/ON (Δpp) | peakAnim OFF/ON | 暖->alt 精确首帧 P95 OFF/ON (Δms) | 暖->alt rebuildGeo P95 OFF/ON (ms) | 暖->alt primHoriz/切 OFF/ON | 暖->alt edgeInReb/切 OFF/ON');
  const dStageP95 = [], dWarmAltP95 = [], dWarmGeoP95 = [];
  const offAltAll = [], onAltAll = [];

  for (const r of ['r1', 'r2', 'r3']) {
    const kOff = `geo_l3_${r}_off`, kOn = `geo_l3_${r}_on`;
    const sOff = sc[kOff], sOn = sc[kOn];
    const dOff = l3[kOff], dOn = l3[kOn];
    if (!sOff || !sOn || !dOff || !dOn) continue;
    const altOff = (dOff.timeline || []).filter(x => x.dir === 'alt');
    const altOn = (dOn.timeline || []).filter(x => x.dir === 'alt');
    offAltAll.push(...altOff);
    onAltAll.push(...altOn);
    const aOff = summarizeAltSplit(altOff);
    const aOn = summarizeAltSplit(altOn);
    const ds = sOn.p95Ms - sOff.p95Ms;
    const dw = aOn.warmFmTotalP95 - aOff.warmFmTotalP95;
    const dg = aOn.warmRebuildGeoP95 - aOff.warmRebuildGeoP95;
    dStageP95.push(ds); dWarmAltP95.push(dw); dWarmGeoP95.push(dg);
    lines.push(
      `${r.toUpperCase()} | ${f2(sOff.p95Ms)}/${f2(sOn.p95Ms)} (${s2(ds)}) | ${f2(sOff.jankPct)}%/${f2(sOn.jankPct)}% (${s2(sOn.jankPct - sOff.jankPct)}) | ` +
      `${f2(sOff.peakAnimMs)}/${f2(sOn.peakAnimMs)} | ${f2(aOff.warmFmTotalP95)}/${f2(aOn.warmFmTotalP95)} (${s2(dw)}, n=${aOff.warmExactCount}/${aOn.warmExactCount}) | ` +
      `${f2(aOff.warmRebuildGeoP95)}/${f2(aOn.warmRebuildGeoP95)} | ${f2(aOff.warmPrimHorizMean)}/${f2(aOn.warmPrimHorizMean)} | ${f2(aOff.warmEdgeInRebuildMean)}/${f2(aOn.warmEdgeInRebuildMean)}`
    );
  }
  lines.push(`三对中位变化：整关 ΔP95 ${s2(median(dStageP95))} ms | 暖->alt 精确首帧 ΔP95 ${s2(median(dWarmAltP95))} ms | 暖->alt rebuildGeo ΔP95 ${s2(median(dWarmGeoP95))} ms`);
  lines.push('');

  // 2B. 合并冷首显 (swap#1) vs 暖复切 (swap#4..58) 详表
  const sumOff = summarizeAltSplit(offAltAll);
  const sumOn = summarizeAltSplit(onAltAll);
  lines.push('【2B. ->alt 冷首显（swap#1，清缓存首帧）vs 暖复切（swap#4..58，r1..r3 合并）】');
  lines.push(`冷首显 OFF (n=${sumOff.coldCount}, exact=${sumOff.coldExactCount}): fmTotal=[${sumOff.coldFmTotal.map(f2).join(', ')}]ms | fmAnim=[${sumOff.coldFmAnim.map(f2).join(', ')}]ms | rebuildGeo=[${sumOff.coldRebuildGeo.map(f2).join(', ')}]ms | primHoriz=[${sumOff.coldPrimHoriz.join(', ')}] | edgeInReb=[${sumOff.coldEdgeInRebuild.join(', ')}]`);
  lines.push(`冷首显 ON  (n=${sumOn.coldCount}, exact=${sumOn.coldExactCount}): fmTotal=[${sumOn.coldFmTotal.map(f2).join(', ')}]ms | fmAnim=[${sumOn.coldFmAnim.map(f2).join(', ')}]ms | rebuildGeo=[${sumOn.coldRebuildGeo.map(f2).join(', ')}]ms | primHoriz=[${sumOn.coldPrimHoriz.join(', ')}] | edgeInReb=[${sumOn.coldEdgeInRebuild.join(', ')}] | geoHit/Miss=${sumOn.coldGeoHits.join(',')}/${sumOn.coldGeoMisses.join(',')}`);
  lines.push(`暖复切 OFF (n=${sumOff.warmCount}, exact=${sumOff.warmExactCount}): 精确首帧 p50=${f2(sumOff.warmFmTotalP50)} p95=${f2(sumOff.warmFmTotalP95)} max=${f2(sumOff.warmFmTotalMax)}ms | fmAnim p50=${f2(sumOff.warmFmAnimP50)} p95=${f2(sumOff.warmFmAnimP95)}ms | rebuildGeo p50=${f2(sumOff.warmRebuildGeoP50)} p95=${f2(sumOff.warmRebuildGeoP95)} max=${f2(sumOff.warmRebuildGeoMax)}ms | primHoriz=${sumOff.warmPrimHorizTotal} (${f2(sumOff.warmPrimHorizMean)}/切) | edgeInReb=${sumOff.warmEdgeInRebuildTotal} (${f2(sumOff.warmEdgeInRebuildMean)}/切)`);
  lines.push(`暖复切 ON  (n=${sumOn.warmCount}, exact=${sumOn.warmExactCount}): 精确首帧 p50=${f2(sumOn.warmFmTotalP50)} p95=${f2(sumOn.warmFmTotalP95)} max=${f2(sumOn.warmFmTotalMax)}ms | fmAnim p50=${f2(sumOn.warmFmAnimP50)} p95=${f2(sumOn.warmFmAnimP95)}ms | rebuildGeo p50=${f2(sumOn.warmRebuildGeoP50)} p95=${f2(sumOn.warmRebuildGeoP95)} max=${f2(sumOn.warmRebuildGeoMax)}ms | primHoriz=${sumOn.warmPrimHorizTotal} (${f2(sumOn.warmPrimHorizMean)}/切) | edgeInReb=${sumOn.warmEdgeInRebuildTotal} (${f2(sumOn.warmEdgeInRebuildMean)}/切) | geoHit/Miss/Byp=${sumOn.warmGeoHitsTotal}/${sumOn.warmGeoMissesTotal}/${sumOn.warmGeoBypassedTotal}`);
  lines.push(`全 ->alt 精确首帧（含冷+暖，n=${sumOff.allExactCount}/${sumOn.allExactCount}）：OFF p50=${f2(sumOff.allExactFmTotalP50)} p95=${f2(sumOff.allExactFmTotalP95)}ms -> ON p50=${f2(sumOn.allExactFmTotalP50)} p95=${f2(sumOn.allExactFmTotalP95)}ms (${s2(sumOn.allExactFmTotalP95 - sumOff.allExactFmTotalP95)}ms)`);
  lines.push('');

  // 3. 缓存占用与淘汰明细
  lines.push('【3. 各阶段缓存统计与字节预算审计】');
  for (const [sid, st] of Object.entries(stStats)) {
    lines.push(`  ${sid.padEnd(18)} mode=${String(st.mode).padEnd(6)} entries=${st.entries}/${st.maxEntries} bytes=${st.bytes}/${st.maxBytes} hits=${st.hits} misses=${st.misses} bypassed=${st.bypassed} evict=${st.evictions}`);
  }
  lines.push('');

  // 4. 冷滚回归核验（cold_scroll_dense OFF vs ON，无探针）
  lines.push('【4. cold_scroll_dense 关/开交错零回退核验（每臂清缓存、无探针）】');
  lines.push('轮次 | P50 OFF/ON | P95 OFF/ON (Δms) | max OFF/ON | 超8ms占比 OFF/ON (Δpp) | peakMeas OFF/ON | ON 缓存 hits/misses/bytes');
  const dColdP95 = [], dColdJank = [];
  for (const r of ['r1', 'r2']) {
    const kOff = `geo_cold_${r}_off`, kOn = `geo_cold_${r}_on`;
    const cOff = sc[kOff], cOn = sc[kOn];
    if (!cOff || !cOn) continue;
    const stOn = stStats[kOn] || {};
    const dp = cOn.p95Ms - cOff.p95Ms;
    const dj = cOn.jankPct - cOff.jankPct;
    dColdP95.push(dp); dColdJank.push(dj);
    lines.push(
      `${r.toUpperCase()} | ${f2(cOff.p50Ms)}/${f2(cOn.p50Ms)} | ${f2(cOff.p95Ms)}/${f2(cOn.p95Ms)} (${s2(dp)}) | ` +
      `${f2(cOff.maxMs)}/${f2(cOn.maxMs)} | ${f2(cOff.jankPct)}%/${f2(cOn.jankPct)}% (${s2(dj)}) | ` +
      `${f2(cOff.peakMeasureMs)}/${f2(cOn.peakMeasureMs)} | ${stOn.hits ?? 0}/${stOn.misses ?? 0}/${stOn.bytes ?? 0}B`
    );
  }
  if (dColdP95.length) {
    lines.push(`冷滚配对中位变化：ΔP95 ${s2(median(dColdP95))} ms | Δ超8ms占比 ${s2(median(dColdJank))} pp`);
  }

  return lines.join('\n');
}

const isCli = process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
if (isCli) {
  const p = process.argv[2];
  if (!p) {
    console.error('Usage: node scripts/analyze-geo-ab.mjs <geo-cache-ab-*.json>');
    process.exit(1);
  }
  const data = JSON.parse(fs.readFileSync(p, 'utf8'));
  console.log(analyzeGeoAbReport(data));
}
