// Wave C 全面审计行为回归测试：覆盖 P1-01 / P1-07 / P1-31..P1-40 / P1-43..P1-46 / P2-19..P2-23
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { chatViewSrc } from "./fixtures/chat-view-src.mjs";

const ROOT = path.resolve(new URL("../..", import.meta.url).pathname);
const APP = path.join(ROOT, "gateway/web/app");
const readApp = (f) => fs.readFileSync(path.join(APP, f), "utf8");
const take = (s, start, end) => {
  const a = s.indexOf(start);
  const b = s.indexOf(end, a);
  assert.ok(a >= 0 && b > a, `找不到片段: ${start} .. ${end}`);
  return s.slice(a, b);
};

// ── P1-31: acp-session-switched 真正切换 view.sessionId 并刷新持久化/标题/模型/侧栏 ──
test("P1-31 acp-session-switched init 真正把 view.sessionId 切到新会话而非卡死在旧 A", () => {
  const flow = readApp("04-session-flow.js");
  const adoptFn = take(flow, "  function adoptSwitchedSession(", "  const switchedRuns = new Set();");
  const initCase = take(flow, '      case "init": {', '      case "caps_updated":');
  const calls = [];
  const view = { sessionId: "sess-old-A", runIds: new Set(["r1"]), cursor: 4096, next: 8192, title: "旧标题", pendNav: { sid: "sess-old-A" } };
  const srv = { runs: [{ id: "r1", sessionId: "sess-old-A" }] };
  const runSid = new Map([["r1", "sess-old-A"]]);
  const switchedRuns = new Set(["r1"]);
  const box = {
    view, srv, runSid, switchedRuns,
    state: { model: "" },
    syncWindow: () => calls.push("syncWindow"),
    draftAdopt: (n, o) => calls.push(["draftAdopt", n, o]),
    adoptPendingModel: () => calls.push("adoptPendingModel"),
    saveUiState: () => calls.push("saveUiState"),
    paintTitle: () => calls.push("paintTitle"),
    refreshSessModel: () => calls.push("refreshSessModel"),
    renderSessions: () => calls.push("renderSessions"),
    pickViewRun: () => calls.push("pickViewRun"),
    renderRunStrip: () => calls.push("renderRunStrip"),
    detachRun: (id) => calls.push(["detachRun", id]),
    paintModel: (m) => calls.push(["paintModel", m]),
    setPermChip: (m) => calls.push(["setPermChip", m]),
    cacheCapsFromInit: () => {},
  };
  vm.runInNewContext(`${adoptFn}\nglobalThis.onInit = (ev) => { switch (ev.type) { ${initCase} } };`, box);
  box.onInit({ type: "init", runId: "r1", sessionId: "sess-new-B", model: "gemini-3", permissionMode: "default" });
  assert.equal(view.sessionId, "sess-new-B", "view.sessionId 必须切到新会话 B");
  assert.equal(view.cursor, 0);
  assert.equal(view.next, null);
  assert.equal(view.title, "");
  assert.equal(view.pendNav, null);
  assert.equal(runSid.get("r1"), "sess-new-B");
  assert.equal(srv.runs[0].sessionId, "sess-new-B");
  assert.ok(!calls.some((c) => Array.isArray(c) && c[0] === "detachRun"), "已登记 switchedRuns 不得 detachRun");
  assert.deepEqual(calls.find((c) => Array.isArray(c) && c[0] === "draftAdopt"), ["draftAdopt", "sess-new-B", "sess-old-A"]);
  assert.ok(calls.includes("saveUiState"));
  assert.ok(calls.includes("refreshSessModel"));
  assert.ok(calls.includes("renderRunStrip"));
});

// ── P1-32: 404 首屏清理 .hist-loading 并把 blankNew 判真/假 ──
test("P1-32 blankNew 遇到 .hist-loading 或 .hist-err 必须返回 false", () => {
  const flow = readApp("04-session-flow.js");
  const fn = take(flow, "  function blankNew()", "  function newConversation(");
  const mkBox = (selHit) => {
    const box = {
      view: { sessionId: null, projectId: null, runIds: new Set(), cids: new Set(), lastRunId: null },
      histEl: { querySelector: (q) => (selHit && q.includes(selHit) ? {} : null) },
      liveEl: { querySelector: () => null },
    };
    vm.runInNewContext(`${fn}\nglobalThis.blankNew = blankNew;`, box);
    return box.blankNew();
  };
  assert.equal(mkBox(null), true);
  assert.equal(mkBox(".hist-loading"), false);
  assert.equal(mkBox(".hist-err"), false);
});

// ── P1-33: applyState 清理所有已死轮次与非当前会话残留 PERMS ──
test("P1-33 applyState 在网关重启 hello 或超时快照时清理死轮次遗留 PERMS", () => {
  const flow = readApp("04-session-flow.js");
  const fn = take(flow, "  function applyState(s)", "\n  /** 网关给的中断记录");
  const doneCalls = [];
  const PERMS = new Map([
    ["p-dead-bg", { runId: "r-dead", done: false, p: { at: Date.now() - 100 } }],
    ["p-old-other", { runId: "r-other", done: false, p: { at: Date.now() - 5000 } }],
    ["p-live", { runId: "r-live", done: false, p: { at: Date.now() - 5000 } }],
  ]);
  const srv = { runs: [], run: null, connected: true, acpBg: {}, intr: [], queueAll: [], liveKey: "" };
  const box = {
    stateRev: 0,
    srv,
    view: { sessionId: "s1" },
    state: { settings: { permissionMode: "default", safeMode: false } },
    PERMS,
    runViews: new Map(),
    Date, Set, Map, Array, Object,
    showTamper() {}, showRecoverWarn() {}, intrList: (x) => x || [],
    pickViewRun() { srv.run = srv.runs[0] || null; },
    setPermChip() {}, refreshPlanActs() {}, isBusy: () => false,
    syncCtxPhase() {}, syncPlaceholder() {}, syncInterject() {}, renderQueue() {},
    permDone: (id, why) => { doneCalls.push([id, why]); PERMS.get(id).done = true; },
    syncLivePerms() {}, setStatus() {}, askNotice() {}, renderSessions() {},
    renderPermBar() {}, renderInterrupted() {}, renderRunStrip() {},
    t: (s) => s, idleStatus: () => "",
  };
  vm.runInNewContext(`let stateRev = 0;\n${fn}\nglobalThis.applyState = applyState;`, box);
  box.applyState({
    type: "hello",
    resume: true,
    runs: [{ id: "r-live", sessionId: "s1", perms: [{ id: "p-live" }] }, { id: "r-other", sessionId: "s2", perms: [] }],
  });
  assert.equal(PERMS.get("p-dead-bg").done, true, "已死轮次的未决 PERMS 必须清理");
  assert.equal(PERMS.get("p-old-other").done, true, "非当前会话已消失的未决 PERMS 必须清理");
  assert.equal(PERMS.get("p-live").done, false, "仍在活跃快照中的 PERMS 保留");
});

// ── P1-34: 单轮 perm_mode 不得覆写全局 settings / 其他轮次 ──
test("P1-34 带 runId 的 perm_mode 仅更新对应轮次，不污染全局 settings 与其他轮次", () => {
  const flow = readApp("04-session-flow.js");
  const body = take(flow, '      case "perm_mode":', '      case "perm_request":');
  const chips = [];
  const sel = { value: "bypassPermissions" };
  const box = {
    state: { settings: { permissionMode: "bypassPermissions" } },
    view: { runIds: new Set(["r-cur"]) },
    srv: {
      run: { id: "r-cur", permMode: "bypassPermissions" },
      runs: [{ id: "r-cur", permMode: "bypassPermissions" }, { id: "r-other", permMode: "default" }],
    },
    setPermChip: (m) => chips.push(m),
    $: (id) => (id === "set-perm" ? sel : null),
    refreshPlanActs() {},
  };
  vm.runInNewContext(`globalThis.onEv = (ev) => { switch (ev.type) { ${body} } };`, box);
  // 别的会话回放 plan 模式的 perm_mode
  box.onEv({ type: "perm_mode", runId: "r-other", mode: "plan" });
  assert.equal(box.state.settings.permissionMode, "bypassPermissions", "不得覆盖全局设置");
  assert.equal(sel.value, "bypassPermissions", "不得覆盖 #set-perm");
  assert.equal(box.srv.runs[0].permMode, "bypassPermissions", "不得覆盖当前轮次");
  assert.equal(box.srv.runs[1].permMode, "plan", "只更新目标轮次");
  assert.deepEqual(chips, [], "非当前视图轮次不得刷新 #perm-chip");

  // 当前视图轮次切到 acceptEdits
  box.onEv({ type: "perm_mode", runId: "r-cur", mode: "acceptEdits" });
  assert.equal(box.state.settings.permissionMode, "bypassPermissions");
  assert.deepEqual(chips, ["acceptEdits"]);
});

// ── P1-35: ToolBlock / LazyCard 存活后台任务不被 stop/fail 标死，subDone 可从 err 恢复 ──
test("P1-35 存活后台任务在轮次中断/失败时不被标成中断，且 subDone 可把 err 恢复成 ok", () => {
  const chat = chatViewSrc();
  assert.match(chat, /stop\(\)\s*\{\s*if\s*\(disposed\)\s*return;\s*if\s*\(id && isToolActiveBg\(id\)\)\s*return;/);
  assert.match(chat, /fail\(\)\s*\{\s*if\s*\(disposed\)\s*return;\s*if\s*\(id && isToolActiveBg\(id\)\)\s*return;/);
  assert.match(chat, /api\.state === \(ok \? "ok" : "err"\) && result && result\.ok === ok/);
});

// ── P1-38: effectiveModel() 返回不含会话自身钉选的 inherited，followEff() 正确触发跨厂商确认 ──
test("P1-38 effectiveModel().inherited 与 followEff() 返回真实继承默认而非当前钉选", async () => {
  const { effectiveModel, setSessModel, clearSessModel } = await import("../gw/sessmodel.mjs");
  const { PROVIDER } = await import("../gw/providers.mjs");
  const sid = "test-p1-38-" + Date.now();
  setSessModel(sid, { model: "custom-pinned-model", effort: "high" });
  try {
    const eff = effectiveModel(sid);
    assert.equal(eff.own, true);
    assert.equal(eff.model, "custom-pinned-model");
    assert.ok(eff.inherited && typeof eff.inherited === "object", "必须返回 inherited 快照");
    assert.equal(eff.inherited.provider, PROVIDER.id);
    assert.notEqual(eff.inherited.model, "custom-pinned-model", "inherited.model 不得包含会话自身的钉选");
  } finally {
    clearSessModel(sid);
  }

  const mc = readApp("12-model-caps.js");
  const fn = take(mc, "    const followEff = () => {", "    const paintFollow = () => {");
  const box = {
    state: {
      settings: { model: "global-m", effort: "low" },
      sessEff: {
        own: true, provider: "prov-B", model: "model-B", effort: "high",
        inherited: { provider: "prov-A", model: "model-A", defaultModel: "model-A", effort: "medium", effortRun: "medium" },
      },
    },
    globalProv: () => "prov-A",
  };
  vm.runInNewContext(`${fn}\nglobalThis.followEff = followEff;`, box);
  assert.deepEqual({ ...box.followEff() }, { prov: "prov-A", model: "model-A", effort: "medium" });
});

// ── P1-39: toolPerm 正确处理 dontAsk 与 auto 模式 ──
test("P1-39 toolPerm 在 dontAsk 下对写/命令工具返回 deny，在 auto 下返回 rule", () => {
  const mc = readApp("12-model-caps.js");
  const fn = take(mc, "  const READ_TOOLS = new Set([", "  const permPill =");
  const box = { Set };
  vm.runInNewContext(`${fn}\nglobalThis.toolPerm = toolPerm;`, box);
  const empty = { allow: [], ask: [], deny: [] };
  assert.equal(box.toolPerm("read_file", "dontAsk", empty), "allow");
  assert.equal(box.toolPerm("run_command", "dontAsk", empty), "deny");
  assert.equal(box.toolPerm("edit_file", "dontAsk", empty), "deny");
  assert.equal(box.toolPerm("run_command", "auto", empty), "rule");
  assert.equal(box.toolPerm("read_file", "auto", empty), "allow");
  assert.equal(box.toolPerm("run_command", "dontAsk", { allow: ["run_command"], ask: [], deny: [] }), "allow");
});

// ── P2-21: compat-old.js 改写 :is(..., :has(...)) 不产出残缺非法选择器 ──
test("P2-21 compat-old.js rewriteHas 处理全部 style.css :has() 规则零非法锚点", () => {
  const compat = fs.readFileSync(path.join(ROOT, "gateway/web/compat-old.js"), "utf8");
  const css = fs.readFileSync(path.join(ROOT, "gateway/web/style.css"), "utf8");
  const helpers = take(compat, "  function splitTop(", "  function evalHas()");
  const box = { Set };
  vm.runInNewContext(`${helpers}\nglobalThis.rewriteHas = rewriteHas; globalThis.SPECS = SPECS;`, box);
  const hasSels = [...css.matchAll(/([^{};]*:has\([^}]*?)\{/g)].map((m) => m[1].trim()).filter(Boolean);
  assert.ok(hasSels.length >= 5, "应提取到 style.css 中的 :has() 选择器");
  for (const raw of hasSels) {
    const out = box.rewriteHas(raw);
    assert.ok(!out.includes(":has("), `rewriteHas 后不应残留 :has(: ${out}`);
  }
  for (const sp of box.SPECS) {
    // 括号必须平衡，不得出现 ".tool:is(.open," 这类非法残片
    let d = 0;
    for (const ch of sp.anchor) { if (ch === "(") d++; else if (ch === ")") d--; assert.ok(d >= 0, `右括号失衡: ${sp.anchor}`); }
    assert.equal(d, 0, `锚点括号未闭合: ${sp.anchor}`);
    assert.ok(!/,\s*$/.test(sp.anchor), `锚点不得以逗号结尾: ${sp.anchor}`);
  }
});

// ── P2-19: api() 非 GET 写请求立刻作废 API_INFLIGHT ──
test("P2-19 api() 发起 POST 请求后作废并发中的 GET /api/models 缓存", async () => {
  const core = readApp("01-core.js");
  const blk = take(core, "  const API_INFLIGHT = new Map();", "  async function apiOnce(");
  let calls = 0;
  let resolveFirst;
  const box = {
    Map, Set, Promise, String,
    apiOnce(p, opts) {
      calls++;
      if (calls === 1) return new Promise((r) => { resolveFirst = r; });
      return Promise.resolve({ call: calls, path: p, method: opts?.method || "GET" });
    },
  };
  vm.runInNewContext(`${blk}\nglobalThis.api = api; globalThis.API_INFLIGHT = API_INFLIGHT;`, box);
  const p1 = box.api("/api/models");
  const p1b = box.api("/api/models");
  assert.equal(calls, 1, "普通并发 GET 应复用同一次在途请求");
  await box.api("/api/settings", { method: "POST", body: "{}" });
  assert.equal(box.API_INFLIGHT.size, 0, "POST 必须清空 API_INFLIGHT");
  const p2 = box.api("/api/models");
  assert.equal(calls, 3, "POST 之后的 GET /api/models 必须发新请求");
  resolveFirst({ stale: true });
  assert.deepEqual(await p1, { stale: true });
  assert.deepEqual(await p1b, { stale: true });
  assert.deepEqual(await p2, { call: 3, path: "/api/models", method: "GET" });
});

// ── P1-40 & P1-43 & P1-45: CSS 层级、subnav 实色与 msg-acts 对比度 ──
test("P1-40 / P1-43 / P1-45 全局 z-index 梯度、#pages .subnav 实色与 .msg-acts 去半透", () => {
  const css = fs.readFileSync(path.join(ROOT, "gateway/web/style.css"), "utf8");
  assert.match(css, /html\.has-right #files[^{]*\{[^}]*z-index:40/);
  assert.match(css, /#drawer\{[^}]*z-index:70/);
  assert.match(css, /#sheet\{[^}]*z-index:75/);
  assert.match(css, /#toast\{[^}]*z-index:250/);
  assert.match(css, /#pages \.subnav\{[^}]*background:var\(--bg\)/);
  assert.match(css, /html\[data-skin="zhuyue"\]\[data-theme="light"\] #pages \.subnav\{background:var\(--bg2\)\}/);
  const msgActs = take(css, ".msg-acts button{", "}");
  assert.ok(!msgActs.includes("opacity:"), ".msg-acts button 不得再设常驻半透 opacity");
});

// ── P1-01 & P1-07: W^X linker64 回退与预发布版本号解析 ──
test("P1-01 / P1-07 全仓 W^X linker64 回退与 publish-devkit 预发布版本号防 NaN", () => {
  for (const rel of [
    "devkit/components/chromium/chromium-headless",
    "android/assets/bin/agy",
    "android/assets/bin/rg",
    "android/assets/pre/adb",
    "android/assets/scripts/install-agy.mjs",
    "devkit/devkit.mjs",
    "android/assets/bin/pkg.mjs",
    "devkit/devkit.json",
  ]) {
    const s = fs.readFileSync(path.join(ROOT, rel), "utf8");
    assert.ok(s.includes("/system/bin/linker64"), `${rel} 缺少 W^X /system/bin/linker64 回退`);
  }
  const pub = fs.readFileSync(path.join(ROOT, "scripts/publish-devkit.mjs"), "utf8");
  assert.match(pub, /replace\(\/-\.\*\$\/, ""\)/, "publish-devkit.mjs 应先剥离预发布后缀再拆整数");
  assert.match(pub, /Number\.isInteger/, "publish-devkit.mjs 应校验有限非负整数");
});
