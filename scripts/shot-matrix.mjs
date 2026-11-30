#!/usr/bin/env node
// Optional: node scripts/shot-matrix.mjs [输出目录]   —— 截图矩阵（v0.2.6 统一步骤行结构的验收用）
// 合成回环数据 + 无头 Chromium（关 GPU），截同一段对话在 5 套皮肤 × 深浅色 × 手机 360 / 平板 1024 × LTR / RTL（阿拉伯语）下的样子，
// 外加「统一结构」关掉时的手机基线，最后用 Chromium 自己把每组拼成一张对照图（不依赖 PIL）。只看排布，不是真机 WebView 验收。
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { startFrontendPerfServer } from "../gateway/tests/fixtures/frontend-perf-server.mjs";

const OUT = path.resolve(process.argv[2] || "shots");
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function until(fn, label, timeout = 15000) {
  const end = Date.now() + timeout; let v;
  while (Date.now() < end) { v = await fn(); if (v) return v; await sleep(40); }
  throw new Error("Timeout: " + label);
}
class CDP {
  constructor(ws) {
    this.ws = ws; this.seq = 0; this.pending = new Map(); this.handlers = new Map();
    ws.addEventListener("message", ({ data }) => {
      const m = JSON.parse(data);
      if (m.id) { const p = this.pending.get(m.id); if (!p) return; this.pending.delete(m.id); m.error ? p.reject(new Error(p.method + ": " + m.error.message)) : p.resolve(m.result); }
      else for (const fn of this.handlers.get(m.method) || []) fn(m.params);
    });
  }
  on(t, fn) { const l = this.handlers.get(t) || []; l.push(fn); this.handlers.set(t, l); }
  call(method, params = {}) { const id = ++this.seq; return new Promise((resolve, reject) => { this.pending.set(id, { resolve, reject, method }); this.ws.send(JSON.stringify({ id, method, params })); }); }
  async eval(expression) {
    const r = await this.call("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true, userGesture: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result?.value;
  }
}

const SKINS = [["native", ""], ["qiusuo", "qs-"], ["zhuyue", "zy-"], ["goucheng", "gc-"], ["shise", "ss-"]];
const THEMES = ["dark", "light"];
const PHONE = { width: 360, height: 1100, deviceScaleFactor: 1, mobile: true };
const TABLET = { width: 1024, height: 768, deviceScaleFactor: 1, mobile: false };

const READ = "Created At: 2026-12-01T06:45:37+08:00\nCompleted At: 2026-12-01T06:45:39+08:00\nShowing lines 236-241 of 613\n236: const a = 1;\n237: \n238:   if (a < 2) x();\n239: }\n240: // a fairly long comment line that should wrap inside the numbered code table on a narrow phone screen\n241: export default a;\n";
const SHELL = "Created At: 2026-12-01T06:44:47+08:00\nCompleted At: 2026-12-01T06:44:58+08:00\nCommand exited with code 1.\n\nCommand output:\nFAIL tests/a.test.mjs\n";

// 一段有代表性的对话：思考 → 步骤组（计划 / 连读 3 个文件 / 改文件 / 命令退出码 1）→ 正文
function buildScene(texts, READ, SHELL) {
  const sid = __cc.view.sessionId, run = "shot-" + Date.now();
  const b = (ev) => __cc.bus({ runId: run, sessionId: sid, ...ev });
  b({ type: "run_start", startedAt: Date.now() - 42000, text: texts.ask });
  b({ type: "thinking", text: texts.think });
  b({ type: "tool_use", id: run + "-p", name: "update_steps", input: { steps: [{ title: texts.s1, status: "done" }, { title: texts.s2, status: "in_progress" }, { title: texts.s3, status: "pending" }] } });
  b({ type: "tool_result", id: run + "-p", ok: true, text: "OK" });
  for (const f of ["01-core.js", "02c-tool-timeline.js", "04-session-flow.js"]) {
    b({ type: "tool_use", id: run + "-r" + f, name: "view_file", input: { AbsolutePath: "/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/app/" + f } });
    b({ type: "tool_result", id: run + "-r" + f, ok: true, text: READ });
  }
  b({ type: "tool_use", id: run + "-e", name: "replace_file_content", input: { TargetFile: "/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css", TargetContent: "a\nb\nc", ReplacementContent: "a\nB\nB2\nc" } });
  b({ type: "tool_result", id: run + "-e", ok: true, text: "done" });
  b({ type: "tool_use", id: run + "-c", name: "run_command", input: { CommandLine: "node scripts/test.mjs", toolSummary: texts.cmd } });
  b({ type: "tool_result", id: run + "-c", ok: true, text: SHELL });
  b({ type: "assistant_text", text: texts.answer });
  b({ type: "run_end", ok: true, endedAt: Date.now() });
  return new Promise((res) => requestAnimationFrame(() => requestAnimationFrame(() => {
    // 展开：最后一个步骤组、组里的连读折行、第一张读文件卡（看缩进引导线与行号代码表）
    const g = [...document.querySelectorAll("#live .tgroup")].at(-1);
    if (g && !g.classList.contains("open")) g.querySelector(".tg-head").click();
    const runRow = g && g.querySelector(".tg-run"); if (runRow) runRow.click();
    const rd = g && [...g.querySelectorAll(".tool")].find((c) => c.querySelector(".tool-meta")?.textContent);
    if (rd) rd.querySelector(".tool-head").click();
    document.getElementById("chat").scrollTop = 1e9;
    res(true);
  })));
}
const TEXTS = {
  zh: { ask: "把步骤行统一成一种结构", think: "先读三个前端文件，确认现有的行结构，再改样式。", s1: "读代码", s2: "改样式", s3: "跑测试", cmd: "运行前端测试", answer: "改好了：步骤行统一成「图标 · 内容 · 状态与箭头」，过程和正文之间加了分割线。\n\n- 只动排布\n- 不换皮肤" },
  ar: { ask: "وحّد بنية صفوف الخطوات", think: "سأقرأ ثلاثة ملفات أولًا ثم أعدّل الأنماط.", s1: "قراءة الشيفرة", s2: "تعديل الأنماط", s3: "تشغيل الاختبارات", cmd: "تشغيل اختبارات الواجهة", answer: "تم: صفوف الخطوات موحّدة الآن، مع خط فاصل بين العملية والإجابة.\n\n- الترتيب فقط\n- دون تغيير المظهر" },
};

await fs.mkdir(OUT, { recursive: true });
const base = process.env.TMPDIR || path.join(os.homedir(), ".cache");
const lock = path.join(base, "cccodroid-managed-ui-chromium.lock");
await fs.mkdir(lock);
const tmp = await fs.mkdtemp(path.join(base, "shot-"));
let fixture, browser, cdp, loads = 0;
const errors = [];
try {
  fixture = await startFrontendPerfServer();
  const profile = path.join(tmp, "p");
  browser = spawn(process.env.CHROMIUM_BIN || "chromium-headless", [
    "--headless=new", "--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage", "--no-zygote",
    "--remote-debugging-port=0", "--remote-debugging-address=127.0.0.1", "--user-data-dir=" + profile,
    "--no-first-run", "--disable-background-networking", "--disable-component-update", "--disable-sync", "--disable-extensions",
    "--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1", "--hide-scrollbars", "--window-size=1365,900", "about:blank",
  ], { env: { ...process.env, HOME: tmp, TMPDIR: tmp }, stdio: ["ignore", "ignore", "ignore"], detached: true });
  const port = await until(async () => { try { return Number((await fs.readFile(path.join(profile, "DevToolsActivePort"), "utf8")).split("\n")[0]); } catch { return false; } }, "Chromium startup");
  const targets = await (await fetch("http://127.0.0.1:" + port + "/json/list")).json();
  const ws = new WebSocket(targets.find((t) => t.type === "page").webSocketDebuggerUrl); await once(ws, "open"); cdp = new CDP(ws);
  cdp.on("Runtime.exceptionThrown", ({ exceptionDetails: d }) => errors.push(d.exception?.description || d.text));
  cdp.on("Page.loadEventFired", () => { loads++; });
  cdp.on("Fetch.requestPaused", ({ requestId, request }) => {
    const u = new URL(request.url);
    if (u.origin === fixture.origin || ["data:", "blob:"].includes(u.protocol)) cdp.call("Fetch.continueRequest", { requestId }).catch(() => {});
    else cdp.call("Fetch.failRequest", { requestId, errorReason: "BlockedByClient" }).catch(() => {});
  });
  await cdp.call("Runtime.enable"); await cdp.call("Page.enable"); await cdp.call("Fetch.enable", { patterns: [{ urlPattern: "*", requestStage: "Request" }] });
  const boot = async (lang) => {
    await cdp.call("Emulation.setDeviceMetricsOverride", PHONE);
    await cdp.call("Page.addScriptToEvaluateOnNewDocument", { source: `localStorage.setItem("ccapp.lang", ${JSON.stringify(lang)}); localStorage.setItem("cc.motion", "off");` });
    const before = loads;
    await cdp.call("Page.navigate", { url: fixture.origin + "/" });
    await until(() => loads > before, "load");
    await until(() => cdp.eval("!!(window.__cc?.srv.connected && __cc.state.sessions.length)"), "boot");
    await cdp.eval(`__cc.openSession("synthetic-session-1")`);
    await sleep(400);
    await sleep(300);
    await cdp.eval(`(${buildScene.toString()})(${JSON.stringify(TEXTS[lang])}, ${JSON.stringify(READ)}, ${JSON.stringify(SHELL)})`);
    await sleep(1500);   // 正文平滑吐字放完再截
  };
  const shots = {};
  const shoot = async (group, label, metrics, pref, flow) => {
    await cdp.call("Emulation.setDeviceMetricsOverride", metrics);
    await cdp.eval(`Theme.set(${JSON.stringify(pref)}); ${flow ? 'document.documentElement.dataset.flow = "lite";' : "delete document.documentElement.dataset.flow;"} new Promise(r => requestAnimationFrame(() => requestAnimationFrame(() => { document.getElementById("chat").scrollTop = 1e9; setTimeout(r, 120); })))`);
    const { data } = await cdp.call("Page.captureScreenshot", { format: "png" });
    (shots[group] = shots[group] || []).push({ label, data, w: metrics.width, h: metrics.height });
  };
  await boot("zh");
  for (const [skin, pre] of SKINS) for (const th of THEMES) await shoot("phone-lite", `${skin} · ${th}`, PHONE, pre + th, true);
  for (const [skin, pre] of SKINS) for (const th of THEMES) await shoot("phone-base", `${skin} · ${th}`, PHONE, pre + th, false);
  for (const [skin, pre] of SKINS) for (const th of THEMES) await shoot("tablet-lite", `${skin} · ${th}`, TABLET, pre + th, true);
  await boot("ar");
  for (const [skin, pre] of SKINS) for (const th of THEMES) await shoot("phone-rtl-lite", `${skin} · ${th}`, PHONE, pre + th, true);

  // 拼图：每组 5 列 × 2 行（每套皮肤一列，上深下浅），平板缩到一半宽
  await cdp.call("Page.navigate", { url: "about:blank" }); await sleep(300);
  const { frameTree } = await cdp.call("Page.getFrameTree");
  for (const [group, list] of Object.entries(shots)) {
    const scale = list[0].w > 600 ? 0.5 : 1, cw = Math.round(list[0].w * scale), ch = Math.round(list[0].h * scale);
    const cells = SKINS.map((_, si) => THEMES.map((_, ti) => list[si * 2 + ti]));
    const html = `<html><body style="margin:0;background:#888;font:14px sans-serif"><div style="display:grid;grid-template-columns:repeat(5,${cw}px);gap:8px;padding:8px">` +
      [0, 1].map((ti) => cells.map((c) => `<figure style="margin:0"><figcaption style="color:#fff;padding:2px 0">${c[ti].label}</figcaption><img style="width:${cw}px;height:${ch}px;display:block" src="data:image/png;base64,${c[ti].data}"></figure>`).join("")).join("") + `</div></body></html>`;
    await cdp.call("Page.setDocumentContent", { frameId: frameTree.frame.id, html });
    await sleep(500);
    const W = 8 + 5 * (cw + 8), H = 8 + 2 * (ch + 30);
    await cdp.call("Emulation.setDeviceMetricsOverride", { width: W, height: H, deviceScaleFactor: 1, mobile: false });
    await sleep(200);
    const { data } = await cdp.call("Page.captureScreenshot", { format: "jpeg", quality: 82 });
    await fs.writeFile(path.join(OUT, `sheet-${group}.jpg`), Buffer.from(data, "base64"));
    for (const s of list) await fs.writeFile(path.join(OUT, `${group}-${s.label.replace(/ · /g, "-")}.png`), Buffer.from(s.data, "base64"));
  }
  console.log(JSON.stringify({ out: OUT, groups: Object.keys(shots), errors }));
} finally {
  try { if (browser && browser.exitCode === null) process.kill(-browser.pid, "SIGKILL"); } catch {}
  await fixture?.close?.();
  await fs.rm(tmp, { recursive: true, force: true }).catch(() => {});
  await fs.rm(lock, { recursive: true, force: true }).catch(() => {});
}
