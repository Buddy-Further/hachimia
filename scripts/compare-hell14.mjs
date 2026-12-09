#!/usr/bin/env node
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

function f2(v) { return Number(v ?? 0).toFixed(2); }
function f1(v) { return Number(v ?? 0).toFixed(1); }
function s2(v) { return (v >= 0 ? '+' : '') + f2(v); }
function s1(v) { return (v >= 0 ? '+' : '') + f1(v); }
function sInt(v) { return (v >= 0 ? '+' : '') + String(v); }

export function compareHell14(base, cur) {
  const bMeta = base.meta || {}, cMeta = cur.meta || {};
  const bSum = base.summary || {}, cSum = cur.summary || {};
  const bSc = base.scenarios || {}, cSc = cur.scenarios || {};

  const order = Object.keys(bSc);
  for (const id of Object.keys(cSc)) {
    if (!order.includes(id)) order.push(id);
  }

  const lines = [];
  lines.push(`=== 全 14 关炼狱复测对照（02:10 冻结基线 vs 当前三刀 ON）===`);
  lines.push(`基线: preset=${bMeta.preset} | seed=${bMeta.seed} | ${bMeta.refreshHz}Hz | ${bMeta.windowPx} | ${bMeta.skin}/${bMeta.dark ? 'dark' : 'light'} | temp=${bMeta.peakTempC}C | red=${bSum.redCount} yellow=${bSum.yellowCount} fallbacks=${bSum.totalFallbacks} trip=${bSum.circuitTrip || 'none'}`);
  lines.push(`当前: preset=${cMeta.preset} | seed=${cMeta.seed} | ${cMeta.refreshHz}Hz | ${cMeta.windowPx} | ${cMeta.skin}/${cMeta.dark ? 'dark' : 'light'} | temp=${cMeta.peakTempC}C | red=${cSum.redCount} yellow=${cSum.yellowCount} fallbacks=${cSum.totalFallbacks} trip=${cSum.circuitTrip || 'none'}`);
  const bNet = (bSum.pssEndMb ?? 0) - (bSum.pssBaseMb ?? 0);
  const cNet = (cSum.pssEndMb ?? 0) - (cSum.pssBaseMb ?? 0);
  lines.push(`全局 PSS: 基线 ${f1(bSum.pssBaseMb)} -> 峰 ${f1(bSum.pssPeakMb)} -> 末 ${f1(bSum.pssEndMb)} (净 ${s1(bNet)} MB) | 当前 ${f1(cSum.pssBaseMb)} -> 峰 ${f1(cSum.pssPeakMb)} -> 末 ${f1(cSum.pssEndMb)} (净 ${s1(cNet)} MB)`);

  lines.push('\n【1. 逐关核心指标对比（P95 / >8.33ms 帧数/总帧数 / fallback / 灯色）】');
  lines.push('关卡 | 灯色 | P95 基线→当前 (Δms) | >8.33ms帧/总帧 基线→当前 | jank% 基线→当前 | fallback | PSS前/峰/后(MB) 当前 (基线后)');
  let bOverSum = 0, bFrameSum = 0, cOverSum = 0, cFrameSum = 0;
  for (const id of order) {
    const b = bSc[id] || {};
    const c = cSc[id] || {};
    bOverSum += b.over8ms || 0;
    bFrameSum += b.frames || 0;
    cOverSum += c.over8ms || 0;
    cFrameSum += c.frames || 0;
    const dP95 = (c.p95Ms ?? 0) - (b.p95Ms ?? 0);
    const bOver = `${b.over8ms ?? 0}/${b.frames ?? 0}`;
    const cOver = `${c.over8ms ?? 0}/${c.frames ?? 0}`;
    const grade = `${b.grade || '?'}→${c.grade || '?'}`;
    const fb = `${b.fallbacks ?? 0}→${c.fallbacks ?? 0}`;
    const pss = `${f1(c.pssBeforeMb)}/${f1(c.pssPeakMb)}/${f1(c.pssAfterMb)} (基线后 ${f1(b.pssAfterMb)})`;
    lines.push(`${id.padEnd(25)} | ${grade.padEnd(13)} | ${f2(b.p95Ms)}→${f2(c.p95Ms)} (${s2(dP95)}) | ${bOver} → ${cOver} | ${f1(b.jankPct)}%→${f1(c.jankPct)}% | ${fb} | ${pss}`);
  }
  lines.push(`全14关累计 >8.33ms 帧: 基线 ${bOverSum}/${bFrameSum} -> 当前 ${cOverSum}/${cFrameSum} (Δover=${sInt(cOverSum - bOverSum)})`);

  lines.push('\n【2. 当前各红/黄灯关子阶段峰值与火焰 Top 3（用于排下一刀）】');
  const ranked = order
    .map((id) => ({ id, s: cSc[id] }))
    .filter((x) => x.s && x.s.grade !== 'GREEN')
    .sort((a, b) => (b.s.p95Ms ?? 0) - (a.s.p95Ms ?? 0));
  for (const { id, s } of ranked) {
    lines.push(`  [${s.grade}] ${id} | p95=${f2(s.p95Ms)}ms max=${f2(s.maxMs)}ms over8=${s.over8ms}/${s.frames} (${f1(s.jankPct)}%) | anim=${f2(s.peakAnimMs)} meas=${f2(s.peakMeasureMs)} draw=${f2(s.peakDrawMs)} issue=${f2(s.peakIssueMs)} gpu=${f2(s.peakGpuMs)} | views=${s.viewsBefore}->${s.viewsAfter} | heap=${f1(s.heapAfterMb)}MB`);
    for (const h of (s.hotspots || []).slice(0, 3)) {
      lines.push(`      hotspot: ${h}`);
    }
  }

  lines.push('\n【3. 逐关内存采样节点（PSS 增量排前）】');
  for (const id of order) {
    const b = bSc[id] || {}, c = cSc[id] || {};
    const bDelta = (b.pssAfterMb ?? 0) - (b.pssBeforeMb ?? 0);
    const cDelta = (c.pssAfterMb ?? 0) - (c.pssBeforeMb ?? 0);
    lines.push(`  ${id.padEnd(25)} | 基线 ${f1(b.pssBeforeMb)}→${f1(b.pssPeakMb)}→${f1(b.pssAfterMb)} (${s1(bDelta)}MB) | 当前 ${f1(c.pssBeforeMb)}→${f1(c.pssPeakMb)}→${f1(c.pssAfterMb)} (${s1(cDelta)}MB) | heap ${f1(b.heapAfterMb)}→${f1(c.heapAfterMb)}MB`);
  }
  return lines.join('\n');
}

const isCli = process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
if (isCli) {
  const basePath = process.argv[2] || '/sdcard/hachimia/parity/baseline-snapshot-step0/baseline-report-0210.json';
  const curPath = process.argv[3];
  if (!curPath) {
    console.error('Usage: node compare-hell14.mjs <baseline.json> <current.json>');
    process.exit(1);
  }
  const base = JSON.parse(fs.readFileSync(basePath, 'utf8'));
  const cur = JSON.parse(fs.readFileSync(curPath, 'utf8'));
  console.log(compareHell14(base, cur));
}
