#!/usr/bin/env node
// native-perf-probe.mjs —— 真机 ha.chi.nat 自动化流畅度诊断工具
// 用法：
//   node scripts/native-perf-probe.mjs snap <label> [--pkg ha.chi.nat] [--state /tmp/state.json]
//   node scripts/native-perf-probe.mjs views [--pkg ha.chi.nat]
//   node scripts/native-perf-probe.mjs compare <before.json> <after.json>
import { execSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const args = process.argv.slice(2);
const cmd = args[0] || "help";

function flagVal(name, fallback) {
  const i = args.indexOf(name);
  return i >= 0 && i + 1 < args.length ? args[i + 1] : fallback;
}

const pkg = flagVal("--pkg", "ha.chi.nat");
const statePath = flagVal("--state", path.join(os.tmpdir(), `hachimia-perf-${pkg}.json`));

function runPriv(shellCmd) {
  return execSync(`priv ${shellCmd}`, { encoding: "utf8", maxBuffer: 16 * 1024 * 1024 });
}

function grabInt(text, re) {
  const m = text.match(re);
  return m ? Number(m[1]) : 0;
}

function parseProfileData(gfx) {
  const blocks = gfx.split("---PROFILEDATA---");
  const frames = [];
  for (let b = 1; b < blocks.length; b += 2) {
    const lines = blocks[b].trim().split(/\r?\n/);
    if (lines.length < 2) continue;
    const hdr = lines[0].split(",").map((s) => s.trim());
    const idx = (name, fallback) => {
      const i = hdr.indexOf(name);
      return i >= 0 ? i : fallback;
    };
    const iFlags = idx("Flags", 0);
    const iIntended = idx("IntendedVsync", 2);
    const iVsync = idx("Vsync", 3);
    const iInput = idx("HandleInputStart", 5);
    const iAnim = idx("AnimationStart", 6);
    const iTrav = idx("PerformTraversalsStart", 7);
    const iDraw = idx("DrawStart", 8);
    const iInterval = idx("FrameInterval", 11);
    const iSyncQ = idx("SyncQueued", 14);
    const iSyncS = idx("SyncStart", 15);
    const iIssue = idx("IssueDrawCommandsStart", 16);
    const iSwap = idx("SwapBuffers", 17);
    const iDone = idx("FrameCompleted", 18);
    const iSwapDone = idx("SwapBuffersCompleted", 22);

    for (let i = 1; i < lines.length; i++) {
      const cols = lines[i].split(",").map((s) => Number(s.trim()));
      if (cols.length <= Math.max(iDone, iSyncQ)) continue;
      const intended = cols[iIntended];
      const done = cols[iDone];
      if (!intended || !done) continue;
      const total = (done - intended) / 1e6;
      if (total < 0 || total > 5000) continue;
      const swapDone = iSwapDone < cols.length && cols[iSwapDone] > 0 ? cols[iSwapDone] : cols[iSwap];
      frames.push({
        flags: cols[iFlags] || 0,
        vsyncNs: intended,
        intervalMs: iInterval < cols.length && cols[iInterval] > 0 ? cols[iInterval] / 1e6 : 8.33,
        total,
        queue: (cols[iInput] - cols[iVsync]) / 1e6,
        input: (cols[iAnim] - cols[iInput]) / 1e6,
        anim: (cols[iTrav] - cols[iAnim]) / 1e6,
        meas: (cols[iDraw] - cols[iTrav]) / 1e6,
        draw: (cols[iSyncQ] - cols[iDraw]) / 1e6,
        syncWait: (cols[iSyncS] - cols[iSyncQ]) / 1e6,
        sync: (cols[iIssue] - cols[iSyncS]) / 1e6,
        issue: (cols[iSwap] - cols[iIssue]) / 1e6,
        swap: (swapDone - cols[iSwap]) / 1e6,
        gpuWait: Math.max(0, (done - swapDone) / 1e6),
        uiCpu: (cols[iSyncQ] - cols[iInput]) / 1e6,
      });
    }
  }
  return frames;
}

function cmdSnap() {
  const label = args[1] && !args[1].startsWith("--") ? args[1] : "snap";
  const gfx = runPriv(`dumpsys gfxinfo ${pkg} framestats`);
  const mem = runPriv(`dumpsys meminfo ${pkg}`);

  const totalFrames = grabInt(gfx, /Total frames rendered:\s*(\d+)/);
  const jankyModern = grabInt(gfx, /Janky frames:\s*(\d+)/);
  const jankyLegacy = grabInt(gfx, /Janky frames \(legacy\):\s*(\d+)/);
  const slowUi = grabInt(gfx, /Number Slow UI thread:\s*(\d+)/);
  const slowDraw = grabInt(gfx, /Number Slow issue draw commands:\s*(\d+)/);
  const missedVsync = grabInt(gfx, /Number Missed Vsync:\s*(\d+)/);

  const histLine = (gfx.match(/^HISTOGRAM:\s*(.+)$/m) || [])[1] || "";
  const hist = {};
  for (const tok of histLine.trim().split(/\s+/)) {
    const m = tok.match(/^(\d+)ms=(\d+)$/);
    if (m) hist[Number(m[1])] = Number(m[2]);
  }

  const views = grabInt(mem, /Views:\s*(\d+)/);
  const pssKb = grabInt(mem, /TOTAL PSS:\s*(\d+)/);
  const nativeKb = grabInt(mem, /Native Heap:\s*(\d+)/);
  const gfxKb = grabInt(mem, /Graphics:\s*(\d+)/);
  const frames = parseProfileData(gfx);

  let prev = null;
  if (fs.existsSync(statePath)) {
    try { prev = JSON.parse(fs.readFileSync(statePath, "utf8")); } catch { prev = null; }
  }

  const cur = {
    ts: Date.now(), label, totalFrames, jankyModern, jankyLegacy, slowUi, slowDraw, missedVsync,
    hist, views, pssKb, nativeKb, gfxKb,
    lastVsyncNs: frames.length ? frames[frames.length - 1].vsyncNs : 0,
  };
  fs.writeFileSync(statePath, JSON.stringify(cur, null, 2));

  console.log(`=== [${label}] pkg=${pkg} Views=${views} PSS=${(pssKb / 1024).toFixed(1)}MB Native=${(nativeKb / 1024).toFixed(1)}MB Gfx=${(gfxKb / 1024).toFixed(1)}MB ===`);
  if (prev && totalFrames >= prev.totalFrames) {
    const dTot = totalFrames - prev.totalFrames;
    let over8 = 0, over12 = 0, over16 = 0, maxB = 0;
    const slowBuckets = [];
    for (const [msStr, cnt] of Object.entries(hist)) {
      const ms = Number(msStr);
      const d = cnt - (prev.hist[ms] || 0);
      if (d > 0) {
        if (ms >= 9) over8 += d;
        if (ms >= 13) over12 += d;
        if (ms >= 17) over16 += d;
        if (ms > maxB) maxB = ms;
        if (ms >= 9) slowBuckets.push(`${ms}ms=${d}`);
      }
    }
    const p8 = dTot ? ((over8 * 100) / dTot).toFixed(1) : "0.0";
    const p16 = dTot ? ((over16 * 100) / dTot).toFixed(1) : "0.0";
    console.log(`DELTA: +frames=${dTot} | >=9ms=${over8} (${p8}%) | >=13ms=${over12} | >=17ms=${over16} (${p16}%) | max=${maxB}ms | jankL=+${jankyLegacy - prev.jankyLegacy} jankM=+${jankyModern - prev.jankyModern} slowUI=+${slowUi - prev.slowUi} slowDraw=+${slowDraw - prev.slowDraw} missV=+${missedVsync - prev.missedVsync}`);
    if (slowBuckets.length) console.log(`SLOW BUCKETS: ${slowBuckets.join(" ")}`);
    const dv = views - prev.views;
    console.log(`MEM DELTA: Views=${dv >= 0 ? "+" : ""}${dv} PSS=${((pssKb - prev.pssKb) / 1024).toFixed(1)}MB Gfx=${((gfxKb - prev.gfxKb) / 1024).toFixed(1)}MB`);
  }

  const newFrames = prev && prev.lastVsyncNs ? frames.filter((f) => f.vsyncNs > prev.lastVsyncNs) : frames;
  if (newFrames.length) {
    const sorted = [...newFrames].sort((a, b) => a.total - b.total);
    const pct = (p) => sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * p))].total;
    const nOver8 = newFrames.filter((f) => f.total > 8.33).length;
    const nOver16 = newFrames.filter((f) => f.total > 16.67).length;
    console.log(`PROFILEDATA(new=${newFrames.length}, interval=${newFrames[newFrames.length - 1].intervalMs.toFixed(2)}ms): p50=${pct(0.5).toFixed(2)}ms p90=${pct(0.9).toFixed(2)}ms p95=${pct(0.95).toFixed(2)}ms p99=${pct(0.99).toFixed(2)}ms max=${sorted[sorted.length - 1].total.toFixed(2)}ms | >8.33ms=${nOver8} >16.67ms=${nOver16}`);
    const worst = [...newFrames].filter((f) => f.total > 8.33).sort((a, b) => b.total - a.total).slice(0, 6);
    for (const f of worst) {
      console.log(`  WORST tot=${f.total.toFixed(2)}ms | ui=${f.uiCpu.toFixed(1)} (q=${f.queue.toFixed(1)} in=${f.input.toFixed(1)} anim=${f.anim.toFixed(1)} meas=${f.meas.toFixed(1)} draw=${f.draw.toFixed(1)}) | sq=${f.syncWait.toFixed(1)} sync=${f.sync.toFixed(1)} issue=${f.issue.toFixed(1)} swap=${f.swap.toFixed(1)} gpuW=${f.gpuWait.toFixed(1)}`);
    }
  }
}

function cmdViews() {
  const act = runPriv(`dumpsys activity ${pkg}`);
  const lines = act.split(/\r?\n/);
  let inVh = false;
  let total = 0, vis = 0, invis = 0, gone = 0;
  const counts = new Map();
  for (const line of lines) {
    if (line.includes("View Hierarchy:")) { inVh = true; continue; }
    if (inVh && /^    [A-Za-z]/.test(line) && !/^    [a-zA-Z0-9_$.]+\{/.test(line)) { inVh = false; continue; }
    if (!inVh) continue;
    const m = line.match(/([a-zA-Z0-9_$.]+)\{[0-9a-f]+/);
    if (!m) continue;
    const cls = m[1].split(".").pop();
    counts.set(cls, (counts.get(cls) || 0) + 1);
    total++;
    if (line.includes(" V.")) vis++;
    else if (line.includes(" I.")) invis++;
    else if (line.includes(" G.")) gone++;
  }
  console.log(`ATTACHED=${total} (V=${vis} I=${invis} G=${gone})`);
  const top = [...counts.entries()].sort((a, b) => b[1] - a[1]).slice(0, 20);
  for (const [k, v] of top) console.log(`${String(v).padStart(5)}  ${k}`);
}

function cmdCompare() {
  const p1 = args[1];
  const p2 = args[2];
  const candidates = [
    p1,
    "/sdcard/hachimia/parity/perf-report.json",
    "/sdcard/Download/hachimia-parity/perf-report.json",
  ].filter(Boolean);
  const f1 = candidates.find((p) => fs.existsSync(p));
  if (!f1) {
    console.error("找不到 perf-report.json；请先在 dev 包「外观与排版」底部运行「Dev · 运行真机流畅度压测」。");
    process.exit(1);
  }
  const r1 = JSON.parse(fs.readFileSync(f1, "utf8"));
  const r2 = p2 && fs.existsSync(p2) ? JSON.parse(fs.readFileSync(p2, "utf8")) : null;

  if (!r2) {
    console.log(`=== NativePerfBench Report (${f1}) ===`);
    const sm = r1.summary || {};
    console.log(`meta: preset=${r1.meta?.preset || "legacy"} seed=${r1.meta?.seed ?? "-"} skin=${r1.meta?.skin} dark=${r1.meta?.dark} hz=${r1.meta?.refreshHz} win=${r1.meta?.windowPx} dbg=${r1.meta?.debuggable ?? "?"} temp=${r1.meta?.peakTempC ?? "-"}C | red=${sm.redCount ?? "-"} yel=${sm.yellowCount ?? "-"} fb=${sm.totalFallbacks ?? 0} pss=${sm.pssBaseMb ?? "-"}->${sm.pssPeakMb ?? "-"}->${sm.pssEndMb ?? "-"}MB`);
    for (const [name, sc] of Object.entries(r1.scenarios || {})) {
      const icon = sc.grade === "RED" ? "🔴" : (sc.grade === "YELLOW" ? "🟡" : "🟢");
      const extra = [
        sc.peakAnimMs != null ? `anim=${sc.peakAnimMs}` : null,
        sc.peakMeasureMs != null ? `meas=${sc.peakMeasureMs}` : null,
        sc.peakDrawMs != null ? `draw=${sc.peakDrawMs}` : null,
        sc.peakIssueMs != null ? `issue=${sc.peakIssueMs}` : null,
        sc.peakGpuMs ? `gpu=${sc.peakGpuMs}` : null,
        sc.peakWorkMs ? `work=${sc.peakWorkMs}` : null,
        sc.parcelBytes ? `parcel=${(sc.parcelBytes / 1024).toFixed(1)}KB` : null,
      ].filter(Boolean).join(" ");
      console.log(`  ${icon} ${name.padEnd(24)} f=${String(sc.frames).padStart(4)} p50=${sc.p50Ms}ms p95=${sc.p95Ms}ms max=${sc.maxMs}ms >8ms=${sc.over8ms} >16ms=${sc.over16ms} | ${extra} | V:${sc.viewsBefore}->${sc.viewsAfter} fb=${sc.fallbacks}`);
      if (Array.isArray(sc.hotspots) && sc.hotspots.length) console.log(`      HOT: ${sc.hotspots[0]}`);
      if (Array.isArray(sc.redReasons) && sc.redReasons.length) console.log(`      RED: ${sc.redReasons.join(" ; ")}`);
    }
    return;
  }

  console.log(`=== Compare: BEFORE (${p1}) -> AFTER (${p2}) ===`);
  for (const name of new Set([...Object.keys(r1.scenarios || {}), ...Object.keys(r2.scenarios || {})])) {
    const a = r1.scenarios?.[name];
    const b = r2.scenarios?.[name];
    if (!a || !b) continue;
    const d95 = (b.p95Ms - a.p95Ms).toFixed(2);
    const dMax = (b.maxMs - a.maxMs).toFixed(2);
    const dV = (b.viewsAfter || 0) - (a.viewsAfter || 0);
    console.log(`  ${name.padEnd(22)} p95: ${a.p95Ms}->${b.p95Ms}ms (${Number(d95) >= 0 ? "+" : ""}${d95}) | max: ${a.maxMs}->${b.maxMs}ms (${Number(dMax) >= 0 ? "+" : ""}${dMax}) | >8.33ms: ${a.over8ms}->${b.over8ms} | views: ${a.viewsAfter}->${b.viewsAfter} (${dV >= 0 ? "+" : ""}${dV}) | fb: ${a.fallbacks}->${b.fallbacks}`);
  }
}

if (cmd === "snap") cmdSnap();
else if (cmd === "views") cmdViews();
else if (cmd === "compare" || cmd === "report") cmdCompare();
else {
  console.log("用法:\n  node scripts/native-perf-probe.mjs snap <label>\n  node scripts/native-perf-probe.mjs views\n  node scripts/native-perf-probe.mjs report [perf-report.json]\n  node scripts/native-perf-probe.mjs compare <before.json> <after.json>");
}
