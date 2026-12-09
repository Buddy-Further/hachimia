// Wave 3C Web 端竞态、性能与交互边界回归测试
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";

const readApp = (name) => fs.readFileSync(new URL(`../web/app/${name}`, import.meta.url), "utf8");
const styleCss = fs.readFileSync(new URL("../web/style.css", import.meta.url), "utf8");
const take = (src, start, end) => {
  const a = src.indexOf(start);
  assert.ok(a >= 0, "missing start: " + start);
  const b = src.indexOf(end, a);
  assert.ok(b > a, "missing end: " + end);
  return src.slice(a, b);
};

test("B7B-01/02/03：RTL 上下文条改用 background-image，且保留用户指定的 ::after 与 reduced-motion 规则", () => {
  assert.match(styleCss, /html\[dir="rtl"\]:not\(\[data-skin="zhuyue"\]\) #ctxbar:not\(\.warn\):not\(\.danger\) #ctxtxt\{background-image:linear-gradient/);
  assert.match(styleCss, /html\[dir="rtl"\] #ctxbar:is\(\.warn,\.danger\) #ctxtxt\{background-image:linear-gradient/);
  assert.ok(styleCss.includes("#ctxbar::after"), "#ctxbar::after 触控区未改动");
  assert.ok(styleCss.includes("prefers-reduced-motion:reduce"), "reduced-motion 规则未改动");
});

test("7A-01 & 7A-02：草稿多槽 losts 保底、空 idem 不误清、draftSwap 不预删且 k1 豁免 LRU 淘汰", () => {
  const src05 = readApp("05-composer.js");
  const store = {}, offers = [], offloads = [];
  const box = {
    localStorage: {
      getItem: (k) => (k in store ? store[k] : null),
      setItem: (k, v) => { store[k] = String(v); },
    },
    view: { sessionId: "s1" },
    state: { attachments: [] },
    inputEl: { value: "", focus() {} },
    draftChip: { classList: { add() {}, remove() {} } },
    toast() {}, t: (s) => s,
    normAtts: (l) => (Array.isArray(l) ? l.filter((a) => a && typeof a.path === "string") : []),
    shareDone: (l, drop) => offloads.push({ l, drop }),
    renderAttachments() {}, autoGrow() {},
    draftOffer: (text, opt) => offers.push({ text, opt }),
    setTimeout, clearTimeout,
  };
  vm.runInNewContext(
    "let draftLast = '', draftStash = '', draftStashOpt = null;\n" +
    take(src05, "  const DRAFTS_KEY", "  /** 输入框有字或附件栏里有东西") +
    "\nglobalThis.f = { draftsRead, draftsSave, draftPersist, draftSwap, draftAdopt, draftKeepSent, draftSentIdem, draftDropLost, lostLive, lostListOf };",
    box,
  );
  const f = box.f;
  // 连续两条未确认消息都保留
  f.draftKeepSent("s1", "第一条", [], "idem_1");
  f.draftKeepSent("s1", "第二条", [{ path: "/a.png" }], "idem_2");
  assert.equal(f.draftSentIdem("s1", "第一条"), "idem_1");
  assert.equal(f.draftSentIdem("s1", "第二条"), "idem_2");
  // 空 idem 绝不误清任何槽
  f.draftDropLost("s1", "");
  assert.equal(f.draftSentIdem("s1", "第一条"), "idem_1");
  assert.equal(f.draftSentIdem("s1", "第二条"), "idem_2");
  // 精准删除 idem_1，保留 idem_2
  f.draftDropLost("s1", "idem_1");
  assert.equal(f.draftSentIdem("s1", "第一条"), null);
  assert.equal(f.draftSentIdem("s1", "第二条"), "idem_2");

  // 超过 30 条草稿时切入最旧的 k1：不预删且豁免淘汰
  const all = {};
  const now = Date.now();
  all["k_old_target"] = { text: "目标草稿正文", att: [{ path: "/keep.txt" }], at: now - 100000 };
  for (let i = 0; i < 32; i++) {
    all["other_" + i] = { text: "草稿" + i, att: [], at: now - i * 100 };
  }
  store["cc.drafts"] = JSON.stringify(all);
  box.inputEl.value = "当前草稿";
  f.draftSwap("cur_s", "k_old_target");
  const after = JSON.parse(store["cc.drafts"]);
  assert.equal(box.inputEl.value, "目标草稿正文");
  assert.ok(after["k_old_target"], "draftSwap 不得提前删掉或淘汰目标会话 k1");
  assert.equal(after["k_old_target"].text, "目标草稿正文");
  assert.ok(Object.keys(after).length <= 30, "总条数仍受 30 条上限控制");
});

test("7A-08 & 7A-09：首条失败阻断第二条分叉 + uploading 按会话隔离 + 无裸 fetch", async () => {
  const src05 = readApp("05-composer.js");
  assert.ok(!src05.includes('fetch("/api/upload'), "uploadFiles 不应再直接调用裸 fetch");
  const sentPosts = [];
  const toasts = [];
  let clearCount = 0;
  const code = `
const state = { attachments: [], pendingModel: null };
const inputEl = { value: "", focus() {}, setSelectionRange() {} };
const view = { sessionId: "", gen: 1, projectId: null, lastRunId: null, firstSend: null,
  cids: new Set(), cidRuns: new Map(), runIds: new Set() };
const srv = { run: null, runs: [], queueAll: [], max: 3 };
let draftEpoch = 1, draftLast = "", lastSendAt = 0, renameBusy = "", pickCopy = 0;
const setTimeout = (fn) => 42;
const clearTimeout = (id) => { if (id === 42) clearCount++; };
const t = (s, v) => String(s).replace(/\\{(\\w+)\\}/g, (_, k) => String(v && v[k] !== undefined ? v[k] : ""));
const fmtSize = (n) => n + "B";
const toast = (m, isErr) => toasts.push({ m, isErr: !!isErr });
const toastAct = (m) => toasts.push({ m, act: true });
const hidePopup = () => {};
const backToLatest = () => {};
const newConversation = () => {};
const openExternal = () => {};
const addSysMsg = () => ({ querySelectorAll: () => [] });
const loadSessions = () => {};
const openDrawer = () => {};
const atCap = () => false;
const renderAttachments = () => {};
const syncInterject = () => {};
const autoGrow = () => {};
const clearAttachments = () => { state.attachments = []; };
const draftPersist = () => {};
const draftPutAway = () => {};
const draftOwner = (ep, key) => key || "";
const draftKeepSent = () => true;
const draftSentIdem = () => null;
const draftDropLost = () => {};
const api = (url, opt) => { sentPosts.push(JSON.parse(opt.body)); return Promise.resolve({ id: "R2", started: true }); };
${take(src05, "  const BIG_ATT = 20 << 20;", "  let lastSendAt = 0;")}
globalThis.__h = { send, view, inputEl, uploading, setEpoch: (e) => { draftEpoch = e; } };
`;
  const ctx = { sentPosts, toasts, get clearCount() { return clearCount; }, set clearCount(v) { clearCount = v; } };
  // 简化 clearCount 传参
  const box = { sentPosts, toasts, onClear: () => { clearCount++; } };
  vm.runInNewContext(code.replace("clearCount++", "onClear()"), box);
  const h = box.__h;

  // 7A-08：前一条 firstSend 失败（rejected）时，第二条必须中止而不另起孤儿会话
  let resPrior;
  h.view.firstSend = new Promise((r) => { resPrior = r; });
  h.inputEl.value = "第二条消息";
  const p2 = h.send();
  resPrior("rejected");
  await p2;
  assert.equal(sentPosts.length, 0, "前一条失败时第二条不得发出 POST");
  assert.equal(clearCount, 1, "prior 提前结束应清理 15s 定时器");
  assert.equal(h.inputEl.value, "第二条消息", "第二条原文应回填输入框");

  // 7A-09：其他会话正在上传时，不阻塞当前会话发送
  h.view.sessionId = "sess-B";
  h.setEpoch(2);
  h.uploading.set(1, { ep: 1, key: "sess-A" });
  h.inputEl.value = "会话 B 的消息";
  await h.send();
  assert.equal(sentPosts.length, 1, "会话 A 上传中不应阻塞会话 B 发送");
  assert.equal(sentPosts[0].message, "会话 B 的消息");

  // 本会话上传中仍然拦截
  h.uploading.set(2, { ep: 2, key: "sess-B" });
  h.inputEl.value = "会话 B 第二条";
  await h.send();
  assert.equal(sentPosts.length, 1, "当前会话正在上传时仍应拦住发送");
});

test("7A-04 & 7A-05：权限卡重建后失败解锁新卡，且 inferredGone 允许权威快照恢复", async () => {
  const src03 = readApp("03-perm-status.js");
  const makeEl = () => {
    const cls = new Set();
    return {
      isConnected: true,
      parentNode: {},
      classList: { add: (...a) => a.forEach((c) => cls.add(c)), remove: (...a) => a.forEach((c) => cls.delete(c)), toggle: (c, v) => (v ? cls.add(c) : cls.delete(c)), has: (c) => cls.has(c) },
      querySelector: () => ({ remove() {}, classList: { toggle() {} }, innerHTML: "", before() {} }),
      querySelectorAll: () => [],
      addEventListener() {},
      remove() { this.isConnected = false; },
    };
  };
  let rejectApi;
  const code = `
const TOOL_CARDS = new Map();
const srv = { runs: [], run: null };
const state = { permissionMode: "default" };
const $ = () => ({ innerHTML: "", classList: { toggle() {} } });
const esc = (s) => String(s ?? "");
const t = (s) => s;
const toast = () => {};
const renderPermBar = () => {};
const scrollDown = () => {};
const askNotice = () => {};
const syncCardFlags = () => {};
const PermCard = () => makeEl();
const api = () => new Promise((_, rej) => { rejectApi = rej; });
const PERMS = new Map();
const PERM_ANSWERED = new Set();
const permToolBase = () => "AskUserQuestion";
const isAskTool = () => true;
const isPlanTool = () => false;
const permWhat = () => "";
${take(src03, "  async function permAnswer(id, body)", "  /** 整页盖着对话时有新的确认请求")}
globalThis.__p = { PERMS, PERM_ANSWERED, permAnswer, permDone, onPermRequest, getRej: () => rejectApi };
`;
  const box = { makeEl, setTimeout, clearTimeout };
  vm.runInNewContext(code, box);
  const p = box.__p;
  p.onPermRequest({ id: "P1", runId: "R1", tool: "AskUserQuestion", input: {} });
  const firstRec = p.PERMS.get("P1");
  const ansP = p.permAnswer("P1", { behavior: "allow" });
  assert.equal(firstRec.busy, true);
  // 模拟在途期间连接重放重建卡片（旧卡断链 → onPermRequest 重建新卡并继承 busy）
  firstRec.el.isConnected = false;
  p.onPermRequest({ id: "P1", runId: "R1", tool: "AskUserQuestion", input: {} });
  const rebuilt = p.PERMS.get("P1");
  assert.notEqual(rebuilt, firstRec);
  assert.equal(rebuilt.busy, true, "重建后的卡应继承在途 busy 状态");
  // POST 失败后应解锁新卡
  p.getRej()(new Error("network"));
  await ansP;
  assert.equal(rebuilt.busy, false, "失败后应解锁当前 PERMS.get(id) 对应的新卡");
  assert.equal(rebuilt.el.classList.has("busy"), false);

  // 7A-04：旧快照误标 inferredGone，不应进入 PERM_ANSWERED，且新权威快照可恢复
  p.permDone("P1", "gone", { inferred: true });
  assert.equal(p.PERM_ANSWERED.has("P1"), false, "inferredGone 不得写进 PERM_ANSWERED");
  assert.equal(p.PERMS.get("P1").inferredGone, true);
  p.onPermRequest({ id: "P1", runId: "R1", tool: "AskUserQuestion", input: {} });
  assert.equal(p.PERMS.get("P1").done, false, "权威快照重发 P1 后应恢复为可操作状态");
  assert.equal(p.PERMS.get("P1").inferredGone, false);
});

test("7A-06：SSE 解析或 onBus 抛错不推进 lastEventId，消费抛错触发重连", () => {
  const src04 = readApp("04-session-flow.js");
  const created = [];
  let shouldThrow = false;
  const box = {
    view: { sessionId: "s1", runIds: new Set() },
    srv: { connected: true, foreign: false, runs: [] },
    Date: { now: () => 1000 },
    console: { error() {} },
    document: { hidden: false },
    window: {},
    t: (s) => s,
    api: () => Promise.resolve({}),
    onBus: (ev) => { if (shouldThrow) throw new Error("boom"); },
    setConn() {}, setStatus() {},
    setTimeout: (fn) => 1, clearTimeout() {},
    EventSource: class { constructor(url) { this.url = url; this.readyState = 1; created.push(this); } close() { this.closed = true; } },
  };
  vm.runInNewContext(
    take(src04, "  let es = null, lastEventId", "  /** 回前台把界面状态和网关对一遍") +
    "\nglobalThis.__b = { connectBus, cursor: () => lastEventId };",
    box,
  );
  box.__b.connectBus(false);
  const es0 = created[0];
  es0.onmessage({ data: '{"type":"hb"}', lastEventId: "b1.1" });
  assert.equal(box.__b.cursor(), "b1.1");
  // 畸形 JSON 不推进游标
  es0.onmessage({ data: "{bad-json", lastEventId: "b1.2" });
  assert.equal(box.__b.cursor(), "b1.1", "JSON 解析失败不得推进 lastEventId");
  // onBus 抛错时清游标并断线重连
  shouldThrow = true;
  es0.onmessage({ data: '{"type":"delta","text":"x"}', lastEventId: "b1.3" });
  assert.equal(box.__b.cursor(), "", "onBus 抛错必须清空游标触发完整对账");
  assert.equal(es0.dead, true);
  assert.equal(es0.closed, true);
});

test("7A-10/11/13/14：开放围栏增量追加、TOOL_VERB null 原型、timeline finally 复位、agents 节点复用", () => {
  const src02a = readApp("02a-md-stream.js");
  const src02b = readApp("02b-tool-render.js");
  const src02c = readApp("02c-tool-timeline.js");
  const src03b = readApp("03b-agents.js");

  // 7A-10：fenceOpenState 逻辑
  const fns = {};
  vm.runInNewContext(
    take(src02a, "  function fenceOpenState(s)", "  // ── 正在长的代码块原地更新") +
    "\nglobalThis.fenceOpenState = fenceOpenState; globalThis.fenceOpen = fenceOpen;",
    fns,
  );
  assert.deepEqual({ ...fns.fenceOpenState("hello\n```js\nconst a = 1;") }, { open: true, bodyReady: true });
  assert.deepEqual({ ...fns.fenceOpenState("hello\n```js") }, { open: true, bodyReady: false });
  assert.deepEqual({ ...fns.fenceOpenState("hello\n```js\nconst a = 1;\n```\n") }, { open: false, bodyReady: false });
  assert.equal(fns.fenceOpen("plain text"), false);
  assert.ok(src02a.includes("queueStreamFollow()"), "7A-11：流式滚底合帧至 queueStreamFollow");

  // 7A-13
  assert.ok(src02b.includes("const TOOL_VERB = Object.create(null);"), "TOOL_VERB 应使用 Object.create(null)");
  assert.match(src02c, /finally\s*\{\s*drawing\s*=\s*false;\s*\}/, "ToolTimeline.draw 必须在 finally 复位 drawing");

  // 7A-14
  assert.ok(src03b.includes("children: new Map()"), "AG 应维护 children 索引");
  assert.ok(src03b.includes("rowNodes"), "AG.tick 应原地更新计时节点而非重建整树");
});

test("B8-13 & B8-01~22：Git 空选禁发、查看器去重、5h 额度文案、存储剔除锁定项与终端防泄漏", () => {
  const src16 = readApp("16-viewer-git.js");
  const src13 = readApp("13-nav-menus.js");
  const src14 = readApp("14-projects-sched.js");
  const src19 = readApp("19-boot.js");
  const src11 = readApp("11-usage.js");
  const src09b = readApp("09b-quota-brief.js");
  const src12 = readApp("12-model-caps.js");
  const src09 = readApp("09-settings.js");
  const src18 = readApp("18-terminal.js");
  const src10b = readApp("10b-storage.js");

  // B8-13（用户已批准）
  assert.ok(!src16.includes("（全部改动）"), "B8-13：移除空选自动回退到全部改动");
  assert.match(src16, /\$\("git-ask"\)\.onclick\s*=\s*\(\)\s*=>\s*\{\s*const files = \[\.\.\.GIT\.sel\];\s*if \(!files\.length\) return;/);

  // B8-01
  assert.ok(src16.includes("VW.textLoad && VW.textLoad.gen === gen && VW.textLoad.mode === mode"));

  // B8-02
  assert.ok(src13.includes("leaveProjectDetail()"));
  assert.ok(src14.includes("function isProjectInstrDirty()") && src14.includes("function flushPendingUiReload()"));
  assert.ok(src19.includes("isProjectInstrDirty()"));

  // B6-26 / B8-22
  assert.ok(src11.includes("const isWeekly = !!(selGroup ? selGroup.sevenDay : usDash.quota);"));
  assert.ok(src11.includes('t("5 小时已用 · 官方账户")'));
  assert.ok(src11.includes("(q5 && q5 !== q)"));

  // B8-03 / B8-04 / B8-05
  assert.ok(src09b.includes("pendingId:") && src09b.includes("function commitQuotaLimits("));
  assert.ok(src19.indexOf("state.serverStatus = s;") < src19.indexOf("const effPid ="));
  assert.ok(src12.includes("QB.pendingId && QB.pendingId !== want"));

  // B8-06 / B8-08
  assert.ok(src12.includes("loadedProv !== browse"));
  assert.ok(src12.includes("const keySaveGen = new Map();"));

  // B8-07 / B8-09
  assert.ok(src09.includes("state.provView !== id"));
  assert.ok(src09.includes("let loginStartSeq = 0;"));

  // B8-10 / B8-11
  assert.ok(src14.includes('if (name === "ext") loadExt();'));
  assert.ok(src14.includes('api("/api/sched/" + encodeURIComponent(id))'));

  // B8-15 / B8-21
  assert.ok(src18.includes("if (a.rt) { clearTimeout(a.rt); a.rt = 0; }"));
  assert.ok(src18.includes("a.disposed = true;"));
  assert.ok(src18.includes("apiRaw(`/api/term/${encodeURIComponent(a.id)}/in`"));

  // B8-16：过滤 inUse / active 锁定项
  assert.ok(src10b.includes("const stSelectable ="));
  assert.ok(src10b.includes("filter((rel) => selectable.has(rel))"));
});
