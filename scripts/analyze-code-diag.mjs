#!/usr/bin/env node
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

function pct(arr, q) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  const idx = q <= 0.5
    ? Math.floor((s.length - 1) * q)
    : Math.min(s.length - 1, Math.ceil(s.length * q) - 1);
  return s[idx];
}

function mean(arr) {
  if (!arr.length) return 0;
  let sum = 0;
  for (const v of arr) sum += v;
  return sum / arr.length;
}

function f2(v) { return Number.isFinite(v) ? v.toFixed(2) : 'n/a'; }
function f3(v) { return Number.isFinite(v) ? v.toFixed(3) : 'n/a'; }
function sign(v) { return (v >= 0 ? '+' : '') + f2(v); }

export function analyzeCodeDiagReport(report) {
  const meta = report.meta || {};
  const summary = report.summary || {};
  const scenarios = report.scenarios || {};
  const l3 = report.l3SwitchDiag || {};
  const cm = report.codeMeasureDiag || {};
  const cmStages = cm.stages || {};
  const cmMeta = cm.stageCacheMeta || {};

  const pairs = [
    ['R1', 'code_diag_r1_off', 'code_diag_r1_on'],
    ['R2', 'code_diag_r2_off', 'code_diag_r2_on'],
    ['R3', 'code_diag_r3_off', 'code_diag_r3_on'],
  ];

  const probeRows = [];
  for (const [label, offId, onId] of pairs) {
    const o = scenarios[offId];
    const n = scenarios[onId];
    if (!o || !n) continue;
    probeRows.push({
      label,
      offP50: o.p50Ms, onP50: n.p50Ms, dP50: n.p50Ms - o.p50Ms,
      offP95: o.p95Ms, onP95: n.p95Ms, dP95: n.p95Ms - o.p95Ms,
      offOver8: o.over8ms, offFrames: o.frames,
      onOver8: n.over8ms, onFrames: n.frames,
    });
  }

  const formalOnIds = ['code_diag_r1_on', 'code_diag_r2_on', 'code_diag_r3_on'].filter(id => l3[id] && cmStages[id]);

  function summarizeDirection(dir) {
    const fmTot = [], fmAnim = [], fmMeas = [], fmDraw = [], fmIssue = [], fmGpu = [];
    const binds = [];
    const measures = [];
    let hostM = 0, scrollM = 0, swapCount = 0;
    let swapOver8 = 0, swapTotal = 0;

    for (const id of formalOnIds) {
      const d = l3[id];
      const tl = (d.timeline || []).filter(x => x.dir === dir && x.fmExact);
      swapCount += tl.length;
      for (const x of tl) {
        fmTot.push(x.fmTotalMs);
        fmAnim.push(x.fmAnimMs);
        fmMeas.push(x.fmMeasMs);
        fmDraw.push(x.fmDrawMs);
        fmIssue.push(x.fmIssueMs);
        if (Number.isFinite(x.fmGpuMs)) fmGpu.push(x.fmGpuMs);
        swapTotal++;
        if (x.fmTotalMs > 8.33) swapOver8++;
      }
      const st = cmStages[id];
      hostM += st.hostOnMeasureByDir?.[dir] || 0;
      scrollM += st.scrollOnMeasureByDir?.[dir] || 0;
      for (const b of (st.binds || [])) if (b.dir === dir) binds.push(b);
      for (const m of (st.measures || [])) if (m.dir === dir) measures.push(m);
    }

    const holderIds = new Set();
    const transitions = new Map();
    let boundKeyHits = 0, hlHits = 0, setTextCalls = 0, textRefSame = 0, layBeforeTrue = 0, layAfterTrue = 0;
    const sliceMs = [], hlMs = [], setTextMs = [];
    let sampleBind = null;
    for (const b of binds) {
      holderIds.add(b.holderId);
      const tk = `${b.prevBlockId || '(empty)'}->${b.blockId || '(empty)'}`;
      transitions.set(tk, (transitions.get(tk) || 0) + 1);
      if (b.boundKeyHit) boundKeyHits++;
      if (b.hlHit) hlHits++;
      if (b.setTextCalled) setTextCalls++;
      if (b.textRefSame) textRefSame++;
      if (b.layoutBefore) layBeforeTrue++;
      if (b.layoutAfter) layAfterTrue++;
      sliceMs.push(b.sliceMs);
      hlMs.push(b.hlMs);
      setTextMs.push(b.setTextMs);
      if (!sampleBind) sampleBind = b;
    }

    const specDist = new Map();
    const layClassDist = new Map();
    const durMs = [];
    let layNullBefore = 0, layRebuilt = 0;
    let sampleMeas = null;
    const measPerSwap = new Map();
    for (const m of measures) {
      durMs.push(m.durMs);
      if (m.layoutBeforeId === 0) layNullBefore++;
      if (m.layoutRebuilt) layRebuilt++;
      const sk = `${m.wMode}(${m.wSize})x${m.hMode}(${m.hSize})`;
      specDist.set(sk, (specDist.get(sk) || 0) + 1);
      layClassDist.set(m.layoutClass, (layClassDist.get(m.layoutClass) || 0) + 1);
      const k = `${m.swap}`;
      measPerSwap.set(k, (measPerSwap.get(k) || 0) + 1);
      if (!sampleMeas) sampleMeas = m;
    }

    return {
      dir,
      stages: formalOnIds.length,
      swaps: swapCount,
      swapOver8, swapTotal,
      fm: {
        totP50: pct(fmTot, 0.5), totP95: pct(fmTot, 0.95), totMax: Math.max(0, ...fmTot),
        animP50: pct(fmAnim, 0.5), animP95: pct(fmAnim, 0.95),
        measP50: pct(fmMeas, 0.5), measP95: pct(fmMeas, 0.95),
        drawP50: pct(fmDraw, 0.5), drawP95: pct(fmDraw, 0.95),
        issueP50: pct(fmIssue, 0.5), gpuP50: pct(fmGpu, 0.5),
      },
      bind: {
        count: binds.length,
        uniqueHolders: holderIds.size,
        transitions: Object.fromEntries([...transitions.entries()].sort((a, b) => b[1] - a[1])),
        boundKeyHits, hlHits, setTextCalls, textRefSame, layBeforeTrue, layAfterTrue,
        rawChars: sampleBind?.rawChars ?? 0, rawLines: sampleBind?.rawLines ?? 0, rawTokens: sampleBind?.rawTokens ?? 0,
        dispChars: sampleBind?.dispChars ?? 0, dispLines: sampleBind?.dispLines ?? 0, dispTokens: sampleBind?.dispTokens ?? 0,
        truncated: sampleBind?.truncated ?? false,
        sliceP50: pct(sliceMs, 0.5), sliceP95: pct(sliceMs, 0.95),
        hlP50: pct(hlMs, 0.5), hlP95: pct(hlMs, 0.95),
        setTextP50: pct(setTextMs, 0.5), setTextP95: pct(setTextMs, 0.95),
      },
      measure: {
        count: measures.length,
        perSwap: swapCount > 0 ? measures.length / swapCount : 0,
        hostPerSwap: swapCount > 0 ? hostM / swapCount : 0,
        scrollPerSwap: swapCount > 0 ? scrollM / swapCount : 0,
        layNullBefore, layRebuilt,
        durP50: pct(durMs, 0.5), durP95: pct(durMs, 0.95), durMean: mean(durMs), durMax: Math.max(0, ...durMs),
        specDist: Object.fromEntries([...specDist.entries()].sort((a, b) => b[1] - a[1])),
        layClassDist: Object.fromEntries([...layClassDist.entries()].sort((a, b) => b[1] - a[1])),
        layoutWidth: sampleMeas?.layoutWidth ?? -1,
        layoutLines: sampleMeas?.layoutLines ?? -1,
        measW: sampleMeas?.measW ?? 0,
        measH: sampleMeas?.measH ?? 0,
        textChars: sampleMeas?.textChars ?? 0,
      },
    };
  }

  const frameSplit = [];
  for (const id of formalOnIds) {
    const sc = scenarios[id];
    const tl = l3[id].timeline || [];
    let swapOver8 = 0, swapTotal = 0;
    for (const x of tl) {
      if (!x.fmExact) continue;
      swapTotal++;
      if (x.fmTotalMs > 8.33) swapOver8++;
    }
    frameSplit.push({
      id,
      totalOver8: sc.over8ms,
      totalFrames: sc.frames,
      swapOver8,
      swapTotal,
      nonSwapOver8: sc.over8ms - swapOver8,
      nonSwapFrames: sc.frames - swapTotal,
    });
  }

  return {
    meta,
    summary,
    probeRows,
    diff: summarizeDirection('diff'),
    base: summarizeDirection('base'),
    frameSplit,
    stackProfile: cm.stackProfile || null,
    stageCacheMeta: cmMeta,
    l3,
    scenarios,
  };
}

export function formatCodeDiagReport(a) {
  const lines = [];
  const m = a.meta;
  lines.push(`=== L3 代码块测量诊断报告 (B0) | Seed ${m.seed} | ${m.refreshHz}Hz | ${m.windowPx} | ${m.skin}/${m.dark ? 'dark' : 'light'} ===`);
  lines.push(`summary: trip=${a.summary.circuitTrip || 'none'} fallbacks=${a.summary.totalFallbacks} temp=${m.peakTempC}C`);

  lines.push('\n【1. 探针关/开对照（均固定 GeoCache=ON + EdgeWidth=ON，去 warmup）】');
  lines.push('轮次 | 整关 P50 OFF/ON (Δms) | 整关 P95 OFF/ON (Δms) | >8.33ms帧 OFF vs ON');
  for (const r of a.probeRows) {
    lines.push(`${r.label} | ${f2(r.offP50)}/${f2(r.onP50)} (${sign(r.dP50)}) | ${f2(r.offP95)}/${f2(r.onP95)} (${sign(r.dP95)}) | ${r.offOver8}/${r.offFrames} vs ${r.onOver8}/${r.onFrames} (${r.onOver8 - r.offOver8 >= 0 ? '+' : ''}${r.onOver8 - r.offOver8})`);
  }
  if (a.probeRows.length) {
    lines.push(`三对中位探针差值：ΔP50 ${sign(pct(a.probeRows.map(r => r.dP50), 0.5))} ms | ΔP95 ${sign(pct(a.probeRows.map(r => r.dP95), 0.5))} ms`);
  }

  lines.push('\n【2. 正式三轮 ON 帧预算拆分（切换首帧 vs 非切换帧 >8.33ms）】');
  for (const s of a.frameSplit) {
    lines.push(`  ${s.id.padEnd(18)} 整关=${s.totalOver8}/${s.totalFrames} | 切换首帧=${s.swapOver8}/${s.swapTotal} | 非切换帧=${s.nonSwapOver8}/${s.nonSwapFrames}`);
  }

  for (const d of [a.diff, a.base]) {
    lines.push(`\n【3.${d.dir === 'diff' ? '1' : '2'} ->${d.dir} 正式三轮合并剖析 (n=${d.swaps} 精确首帧)】`);
    lines.push(`  首帧耗时: total p50=${f2(d.fm.totP50)} p95=${f2(d.fm.totP95)} max=${f2(d.fm.totMax)}ms | anim p50=${f2(d.fm.animP50)} p95=${f2(d.fm.animP95)} | meas p50=${f2(d.fm.measP50)} | draw p50=${f2(d.fm.drawP50)} p95=${f2(d.fm.drawP95)} | issue p50=${f2(d.fm.issueP50)} | gpu p50=${f2(d.fm.gpuP50)}`);
    lines.push(`  文本规模: 原文 ${d.bind.rawChars} chars / ${d.bind.rawLines} 行 / ${d.bind.rawTokens} tok -> 实际显示 ${d.bind.dispChars} chars / ${d.bind.dispLines} 行 / ${d.bind.dispTokens} tok (truncated=${d.bind.truncated})`);
    lines.push(`  绑定复用: binds=${d.bind.count} uniqueHolders=${d.bind.uniqueHolders} boundKeyHits=${d.bind.boundKeyHits} hlCacheHits=${d.bind.hlHits} setTextCalls=${d.bind.setTextCalls} textRefSame=${d.bind.textRefSame} layoutBeforeSetText=${d.bind.layBeforeTrue} layoutAfterSetText=${d.bind.layAfterTrue}`);
    lines.push(`  Holder 跳变: ${JSON.stringify(d.bind.transitions)}`);
    lines.push(`  绑定子段: slice p50=${f3(d.bind.sliceP50)} p95=${f3(d.bind.sliceP95)}ms | hl p50=${f3(d.bind.hlP50)} p95=${f3(d.bind.hlP95)}ms | setText p50=${f3(d.bind.setTextP50)} p95=${f3(d.bind.setTextP95)}ms`);
    lines.push(`  测量遍数: host=${f2(d.measure.hostPerSwap)}/切 | hScroll=${f2(d.measure.scrollPerSwap)}/切 | codeView=${f2(d.measure.perSwap)}/切 (total=${d.measure.count})`);
    lines.push(`  测量耗时: codeView.onMeasure p50=${f3(d.measure.durP50)} p95=${f3(d.measure.durP95)} mean=${f3(d.measure.durMean)} max=${f3(d.measure.durMax)}ms`);
    lines.push(`  Layout 状态: layoutNullBefore=${d.measure.layNullBefore}/${d.measure.count} layoutRebuilt=${d.measure.layRebuilt}/${d.measure.count} class=${JSON.stringify(d.measure.layClassDist)} layoutW=${d.measure.layoutWidth} layoutLines=${d.measure.layoutLines} meas=${d.measure.measW}x${d.measure.measH} textChars=${d.measure.textChars}`);
    lines.push(`  MeasureSpec 分布: ${JSON.stringify(d.measure.specDist)}`);
  }

  lines.push('\n【4. code_diag_stack 定向主线程系统栈剖析（仅在 CodeTextView.onMeasure 窗口采样）】');
  if (!a.stackProfile) {
    lines.push('  (无 stackProfile 数据)');
  } else {
    lines.push(`  总采样数: ${a.stackProfile.totalSamples}`);
    const byDir = a.stackProfile.byDirection || {};
    for (const dir of ['diff', 'base', 'alt', 'other']) {
      const dd = byDir[dir];
      if (!dd) continue;
      lines.push(`  ->${dir} (samples=${dd.samples}): buckets=${JSON.stringify(dd.buckets)}`);
      for (const ch of (dd.topChains || []).slice(0, 10)) {
        lines.push(`    - ${ch}`);
      }
    }
  }

  lines.push('\n【5. 各阶段缓存与 PrecomputedText 一致性审计】');
  for (const [id, st] of Object.entries(a.stageCacheMeta)) {
    const ld = a.l3[id];
    const altC = ld?.byDirection?.alt?.counters;
    const preStr = altC ? ` pre=${altC.precomputedHits}/${altC.precomputedLookups}` : '';
    const matchStr = ld ? ` disp=${ld.displayed}/${ld.submitted}(ex=${ld.fmExactMatched})` : '';
    const sc = a.scenarios[id];
    const p95Str = sc ? ` p95=${f2(sc.p95Ms)}ms` : '';
    lines.push(`  ${id.padEnd(22)} probe=${st.probeOn ? 'ON ' : 'OFF'} geo=${st.geoMode}(h=${st.geoHits}/m=${st.geoMisses}) edge=${st.edgeMode}(nat=${st.edgeNative})${preStr}${matchStr}${p95Str}`);
  }

  return lines.join('\n');
}

const isCli = process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
if (isCli) {
  const file = process.argv[2];
  if (!file) {
    console.error('Usage: node scripts/analyze-code-diag.mjs <code-diag-*.json>');
    process.exit(1);
  }
  const rep = JSON.parse(fs.readFileSync(file, 'utf8'));
  console.log(formatCodeDiagReport(analyzeCodeDiagReport(rep)));
}
