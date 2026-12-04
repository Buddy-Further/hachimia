// 12-04 前端审计 Component 1：核心聊天渲染、流式代码、工具卡、权限与输入框
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const web = process.env.CCAPP_TEST_WEB || fileURLToPath(new URL("../web/", import.meta.url));
const read = (f) => fs.readFileSync(path.join(web, "app", f), "utf8").replace(/\r\n/g, "\n");
const src02a = read("02a-md-stream.js"), src02c = read("02c-tool-timeline.js"), src03 = read("03-perm-status.js");
const src04 = read("04-session-flow.js"), src05 = read("05-composer.js");
const cutOf = (src) => (a, b) => { const i = src.indexOf(a), j = src.indexOf(b, i + a.length); assert.ok(i >= 0 && j > i, a); return src.slice(i, j); };

test("P0-1 底部确认条「全部允许」：判定函数提到外层，点击不再抛 ReferenceError，只放快照里的普通卡", () => {
  const cut = cutOf(src03);
  const render = cut("  function renderPermBar() {", "  permBar.addEventListener(\"click\"");
  assert.doesNotMatch(render, /const (simple|quick|isPlanOrAsk) =/, "不能再写在 renderPermBar 里");
  const code = cut("  const permToolLabel = ", "  const isPlanTool = ")
    + cut("  // 渲染与点击（「全部允许」复检）共用同一套判定", "  // 顶栏（输入框下）的权限标签");
  let handler = null;
  const answered = [];
  const P = (id, tool, guard) => ({ p: { id, tool, guard, input: {} } });
  const list = [P("a", "Bash"), P("b", "Edit"), P("c", "Read", { cat: "secret", what: "x" })];
  const ctx = {
    permBar: { addEventListener: (_, f) => { handler = f; }, classList: { toggle() {} }, innerHTML: "" },
    pendingPerms: () => list,
    permAnswer: (id, r) => answered.push([id, r.behavior]),
    renderPermBar: null,
    backToLatest: () => false,
    state: { settings: {} },
  };
  vm.runInNewContext(code + "\nglobalThis.render = renderPermBar;", ctx);
  assert.equal(typeof handler, "function");
  const btn = (cls, ids) => ({ classList: { contains: (c) => c === cls }, dataset: { ids: JSON.stringify(ids) } });
  const click = (b) => handler({ target: { closest: () => b } });
  assert.doesNotThrow(() => click(btn("pb-all", ["a", "b", "c", "zz"])));
  assert.deepEqual(answered, [["a", "allow"], ["b", "allow"]], "敏感卡、快照外的卡不放");
});

test("P3-1 ask_question：脏元素过滤后 data-q 仍是原始下标", () => {
  const cut = cutOf(src03);
  const expr = cut("        h = (Array.isArray(i.questions)", "        break;");
  const ctx = { i: { questions: [null, "bad", { question: "Q2", options: ["x"] }] }, p: { id: "p1" }, esc: (s) => String(s), t: (s) => s, h: "" };
  vm.runInNewContext(expr, ctx);
  assert.match(ctx.h, /data-q="2"/);
  assert.doesNotMatch(ctx.h, /data-q="0"/);
  assert.match(ctx.h, /name="pq-p1-2"/);
});

test("P3-1 ask_question：缺 q.question 的项不渲染，.pa-answer 提交绝不发出 \"undefined\" 键", async () => {
  const cut = cutOf(src03);
  const code = cut("  const PERMS = new Map();", "  function permDone(id, behavior, o = {})");
  const apiCalls = [], toasts = [];
  const makeCl = (init = []) => {
    const s = new Set(init);
    return { add: (...c) => c.forEach((x) => s.add(x)), remove: (...c) => c.forEach((x) => s.delete(x)), contains: (c) => s.has(c), toggle: (c, f) => (f === undefined ? (s.has(c) ? s.delete(c) : s.add(c)) : (f ? s.add(c) : s.delete(c))) };
  };
  const makeCardEl = () => {
    let clickFn = null;
    let qNodes = [];
    const denyEl = { classList: makeCl(["hidden"]), querySelector: () => ({ value: "", focus() {} }) };
    const card = {
      dataset: {},
      classList: makeCl(),
      _html: "",
      get innerHTML() { return this._html; },
      set innerHTML(v) {
        this._html = String(v);
        qNodes = [...this._html.matchAll(/<div class="perm-q" data-q="(\d+)">([\s\S]*?)<input class="perm-other"/g)].map((m) => {
          const inputs = [...m[2].matchAll(/<input[^>]*value="([^"]*)"/g)].map((im) => ({ value: im[1], checked: false }));
          const other = { value: "" };
          return {
            dataset: { q: m[1] },
            inputs,
            other,
            querySelector: (sel) => (sel === ".perm-other" ? other : null),
            querySelectorAll: (sel) => (sel === "input:checked" ? inputs.filter((x) => x.checked) : []),
          };
        });
      },
      querySelector: (sel) => {
        if (sel === ".perm-deny") return denyEl;
        if (sel === ".perm-deny textarea") return { value: "", focus() {} };
        return null;
      },
      querySelectorAll: (sel) => (sel === ".perm-q" ? qNodes : []),
      addEventListener: (ev, fn) => { if (ev === "click") clickFn = fn; },
      clickBtn: (cls) => clickFn({ target: { closest: (s) => (s === "button" ? { classList: makeCl([cls]), dataset: {} } : null) } }),
      injectQNode: (node) => { qNodes.push(node); },
    };
    return card;
  };
  const ctx = {
    $: () => ({ addEventListener() {}, classList: { toggle() {} }, innerHTML: "" }),
    document: { createElement: () => makeCardEl() },
    esc: (s) => String(s),
    t: (s) => s,
    uiI: () => "",
    state: { permissionMode: "default", settings: {} },
    srv: { runs: [] },
    TOOL_CARDS: new Map(),
    runViews: new Map(),
    liveEl: { appendChild() {} },
    toast: (m, err) => toasts.push({ m, err }),
    api: async (u, o) => { apiCalls.push({ u, body: JSON.parse(o.body) }); return {}; },
    permDone: () => {},
    Map, Set, Array, Object, String, JSON,
  };
  vm.runInNewContext(code + "\nglobalThis.__p = { PERMS, PermCard };", ctx);

  const p = {
    id: "p-ask-1",
    tool: "ask_question",
    input: { questions: [null, { options: ["NoQ"] }, { question: "RealQ", options: ["X"] }] },
  };
  const el = ctx.__p.PermCard(p, "r1");
  ctx.__p.PERMS.set(p.id, { p, runId: "r1", el, done: false });

  assert.equal(el.innerHTML.includes("NoQ"), false, "缺少 q.question 的项不得渲染");
  assert.doesNotMatch(el.innerHTML, /data-q="[01]"/);
  assert.match(el.innerHTML, /data-q="2"/);
  assert.equal(el.querySelectorAll(".perm-q").length, 1);

  // 选中 RealQ 的选项 X 并注入一个假造的 data-q="1"（指向无 question 的 { options: ["NoQ"] }），提交绝不能带出 "undefined" 键
  el.querySelectorAll(".perm-q")[0].inputs[0].checked = true;
  el.injectQNode({
    dataset: { q: "1" },
    querySelector: () => ({ value: "" }),
    querySelectorAll: () => [{ value: "NoQ" }],
  });
  await el.clickBtn("pa-answer");
  assert.equal(apiCalls.length, 1);
  assert.deepEqual(apiCalls[0].body.answers, { RealQ: "X" });
  assert.equal("undefined" in apiCalls[0].body.answers, false);

  // 如果只有缺少 q.question 的项被选，不得提交、提示先选回答
  const pOnlyMissing = { id: "p-ask-2", tool: "ask_question", input: { questions: [{ options: ["NoQ"] }] } };
  const el2 = ctx.__p.PermCard(pOnlyMissing, "r1");
  ctx.__p.PERMS.set(pOnlyMissing.id, { p: pOnlyMissing, runId: "r1", el: el2, done: false });
  assert.equal(el2.querySelectorAll(".perm-q").length, 0);
  el2.injectQNode({ dataset: { q: "0" }, querySelector: () => ({ value: "typed" }), querySelectorAll: () => [] });
  await el2.clickBtn("pa-answer");
  assert.equal(apiCalls.length, 1, "无合法 question 不得发 /api/perm/answer");
  assert.equal(toasts.length, 1);
});

function codeHarness() {
  const cut = cutOf(src02a);
  let loads = 0;
  const ctx = {
    window: { hljs: { getLanguage: () => true, highlight: (s) => ({ value: "<b>" + s + "</b>" }) } },
    codeHighlightable: () => true,
    loadScript: () => { loads++; return Promise.resolve(); },
  };
  vm.runInNewContext(
    cut("  const SYNC_IN", "  const sameAttrs") + cut("  function syncKids(", "  /** 末尾是不是停在没收尾")
    + cut("  function finishLiveCode(", "  function syncCode(") + cut("  function hlText(", "  // 正在长的代码块：前缀")
    + "\nglobalThis.syncKids = syncKids; globalThis.finishLiveCode = finishLiveCode; globalThis.syncCode = () => true;", ctx);
  const mk = (text) => {
    const code = { isConnected: true, textContent: text, _html: null, set innerHTML(v) { this._html = v; } };
    const o = { nodeType: 1, _raw: "<div class=\"code-wrap\">X</div>", nextSibling: null, _live: { code, lang: "js", text } };
    const dst = { firstChild: o };
    const n = { nodeType: 1, outerHTML: o._raw, nextSibling: null };
    return { code, o, dst, src: { childNodes: [n] } };
  };
  return { ctx, mk, get loads() { return loads; } };
}

test("P1-1 流式代码块：闭合后渲染与闭合前逐字一致时也要收口补色（单行块整块上色）", () => {
  const h = codeHarness();
  const a = h.mk("console.log(1)");
  h.ctx.syncKids(a.dst, a.src, 0, false);
  assert.equal(a.o._live, null, "收口后不再是原地更新块");
  assert.equal(a.code._html, "<b>console.log(1)</b>", "最后一行（单行块就是整块）补上颜色");
  // 还没闭合、仍在末尾：继续原地更新，不提前收口
  const b = h.mk("let x");
  h.ctx.syncKids(b.dst, b.src, 0, true);
  assert.ok(b.o._live);
  assert.equal(b.code._html, null);
  // 文本已经被换掉（节点脱离/内容不一致）时不写
  const c = h.mk("abc"); c.code.textContent = "abd";
  h.ctx.finishLiveCode(c.o);
  assert.equal(c.code._html, null);
});

test("P1-1 库还没到：收口时去拉 hljs，回来再补色", async () => {
  const h = codeHarness();
  const hl = h.ctx.window.hljs; h.ctx.window.hljs = undefined;
  const a = h.mk("x = 1");
  h.ctx.finishLiveCode(a.o);
  assert.equal(h.loads, 1);
  h.ctx.window.hljs = hl;
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(a.code._html, "<b>x = 1</b>");
});

test("P2-1 流式 keepX：没人横向滚过就不读 scrollLeft", () => {
  const cut = cutOf(src02a);
  const block = cut("  function TextBlock(", "  function ThinkBlock(");
  const keep = block.slice(block.indexOf("    function keepX("), block.indexOf("    function tick("));
  assert.match(keep, /if \(!xTouched\) return \(\) => \{\};[\s\S]*querySelectorAll\(SEL\)/);
  assert.match(block, /tail\.addEventListener\("scroll", markX, \{ capture: true, passive: true \}\)/);
});

test("P1-2 子代理卡：.tool-open / .tool-peek 只在本卡这一层找，不碰子卡", () => {
  assert.match(src02c, /let openEl = card\.firstChild\?\.querySelector\(":scope > \.tool-open"\);/);
  assert.match(src02c, /const peek = card\.querySelector\(":scope > \.tool-peek"\)/);
  assert.doesNotMatch(src02c, /card\.querySelector\("\.tool-(open|peek)"\)/);
});

test("P2-2 ToolGroup 收口：挂在下一帧的 TG_DRAW 当场冲刷", () => {
  const cut = cutOf(src02c);
  const take = cut("    function takeDirty() {", "    function paintNow(");
  assert.match(take, /cancelAnimationFrame\(raf\)/);
  assert.match(take, /raf = 0;/);
  const tail = cut("      finish() { if (disposed) return;", "      dispose,\n");
  const lines = tail.split("\n").filter((l) => /^\s+(finish|stop|fail)\(\) \{ if \(disposed\) return; let f = release\(\);/.test(l));
  assert.equal(lines.length, 3);
  for (const l of lines) assert.match(l, /batching = false; f \|= takeDirty\(\);[\s\S]*f & TG_DRAW\) draw\(\)/, l.trim().slice(0, 12));
});

test("P2-3 运行中卡片只来了新输出：原地改实时输出 <pre>，不整块重建", () => {
  assert.match(src02c, /<pre data-live="1">\$\{esc\(liveOut\)\}<\/pre>/);
  const cut = cutOf(src02c);
  const upd = cut("        if (built && !result) {", "        api.onChange && api.onChange();");
  assert.match(upd, /!u\.name && !u\.input && liveOut \? bodyEl\.querySelector\(":scope > pre\[data-live\]"\)/);
  assert.match(upd, /lp\.textContent = liveOut/);
  assert.match(upd, /else \{ built = false; build\(\); \}/);
});

test("P2-4 inject：只有本地设置/压缩类命令才标 .sys，/plan /teamwork 保持正常气泡", () => {
  const cut = cutOf(src04);
  const inj = cut("      case \"inject\": {", "      case \"run_idle\":");
  assert.doesNotMatch(inj, /startsWith\("\/"\)/);
  const m = inj.match(/\/\^\\\/\(([^)]+)\)\\b\/i/);
  assert.ok(m, "要有同 run_start 的命令表");
  const run = cut("      case \"run_start\": {", "      case \"inject\":");
  assert.ok(run.includes(m[0]), "与 run_start 同一张表");
  const re = new RegExp("^\\/(" + m[1] + ")\\b", "i");
  assert.equal(re.test("/plan 做个计划"), false);
  assert.equal(re.test("/teamwork"), false);
  assert.equal(re.test("/model gemini"), true);
  assert.match(inj, /if \(ev\.text && /);
});

test("P2-5 detachRun / adoptSwitchedSession 状态清理", () => {
  const cut = cutOf(src04);
  const det = cut("  function detachRun(runId) {", "  function pickViewRun() {");
  assert.match(det, /if \(typeof statRun !== "undefined" && statRun === runId\) \{ statStop\(\); statEl\.textContent = statLast\[view\.sessionId\] \|\| ""; \}/);
  assert.match(det, /if \(view\.lastRunId === runId\) view\.lastRunId = null;/);
  const adopt = cut("  function adoptSwitchedSession(newSid, runId) {", "  const switchedRuns");
  assert.match(adopt, /olderEl\.classList\.add\("hidden"\)/);
  assert.match(adopt, /view\.tasks = null;/);
  assert.match(adopt, /view\.tasksHide = /);
  assert.ok(adopt.indexOf("view.tasks = null") < adopt.indexOf("renderRunStrip()"), "清完再刷任务条");
});

test("P2-8 锚点冷启动也挂首屏白屏自检（typeof 守卫）", () => {
  const cut = cutOf(src04);
  const land = cut("  async function landOnAnchor(page, gen, aObj) {", "  /** 回到最新");
  assert.match(land, /typeof scheduleColdBlankCheck === "function"\) scheduleColdBlankCheck\(gen, expectedMsgs\)/);
  assert.ok(land.indexOf("if (gen !== view.gen) return;") < land.indexOf("scheduleColdBlankCheck"), "代次过期不排");
});

test("P1-3 /login：回到最新触发的同会话重载不再吞掉登录链接气泡", () => {
  const cut = cutOf(src05);
  const lg = cut("    if (typed === \"/login\" || typed.startsWith(\"/login \")) {", "    if (typed.startsWith(\"/rename \")) {");
  assert.match(lg, /const sid0 = view\.sessionId \|\| null;\n\s+const switched = backToLatest\(\);/);
  assert.doesNotMatch(lg, /if \(lgen !== view\.gen\) return;/);
  assert.match(lg, /if \(!\(await settled\(\)\)\) return;/);
  // settled 的判定：同会话、重载落定（gen 已变、不在加载、不在重放）才画
  const fn = lg.slice(lg.indexOf("const settled = async"), lg.indexOf("try {"));
  const ctx = { view: { sessionId: "s1", gen: 5, loading: true }, busReplay: false, setTimeout, Date };
  vm.runInNewContext(`const sid0 = "s1", switched = true, lgen = 5; const sameSess = () => (view.sessionId || null) === sid0;\n${fn}\nglobalThis.settled = settled;`, ctx);
  const p = ctx.settled();
  setTimeout(() => { ctx.view.gen = 7; }, 30);
  setTimeout(() => { ctx.view.loading = false; }, 60);
  return p.then((ok) => assert.equal(ok, true));
});

test("P1-3 /login：等待期间切到别的会话就不画", async () => {
  const lg = cutOf(src05)("    if (typed === \"/login\"", "    if (typed.startsWith(\"/rename \")) {");
  const fn = lg.slice(lg.indexOf("const settled = async"), lg.indexOf("try {"));
  const ctx = { view: { sessionId: "s1", gen: 5, loading: false }, busReplay: false, setTimeout, Date };
  vm.runInNewContext(`const sid0 = "s1", switched = true, lgen = 5; const sameSess = () => (view.sessionId || null) === sid0;\n${fn}\nglobalThis.settled = settled;`, ctx);
  const p = ctx.settled();
  setTimeout(() => { ctx.view.sessionId = "s2"; }, 20);
  assert.equal(await p, false);
});

function fallbackHarness(drafts, input, atts = []) {
  const cut = cutOf(src05);
  let saved = null;
  const ctx = {
    draftsRead: () => JSON.parse(JSON.stringify(drafts)),
    draftsSave: (all) => { saved = all; return true; },
    inputEl: { value: input },
    state: { attachments: atts },
    normAtts: (l) => (Array.isArray(l) ? l.slice() : []),
    lostLive: (d) => (d && d.lost) || null,
    renderAttachments() {}, autoGrow() {},
    draftOfferLost() {},
    draftChip: { hidden: false, classList: { add(c) { if (c === "hidden") ctx.draftChip.hidden = true; } } },
  };
  vm.runInNewContext("let draftEpoch = 0, draftLast = \"\", draftStash = \"old\", draftStashOpt = { x: 1 };\n"
    + cut("  function draftFallbackNew(deadId) {", "  // 新会话（还没有会话号）的草稿")
    + "\nglobalThis.run = (id) => { draftFallbackNew(id); return { draftStash, draftStashOpt }; };", ctx);
  return { ctx, run: (id) => ctx.run(id), get saved() { return saved; } };
}

test("P3-2 会话 404 退回新对话：输入框里的字当场落到新对话槽，清掉死会话的「恢复误删」", () => {
  const h = fallbackHarness({ dead: { text: "x", att: [] }, "": { text: "旧", att: [], lost: { text: "L" } } }, "正在写", [{ path: "/a" }]);
  const st = h.run("dead");
  assert.equal(st.draftStash, "");
  assert.equal(st.draftStashOpt, null);
  assert.equal(h.ctx.draftChip.hidden, true);
  assert.ok(!("dead" in h.saved), "死会话的槽删掉");
  assert.equal(h.saved[""].text, "正在写");
  assert.deepEqual(h.saved[""].att, [{ path: "/a" }]);
  assert.deepEqual(h.saved[""].lost, { text: "L" }, "新对话槽的 lost 留着");
});

test("P3-2 输入框空着时照旧装回新对话草稿", () => {
  const h = fallbackHarness({ "": { text: "旧草稿", att: [] } }, "");
  h.run("dead");
  assert.equal(h.ctx.inputEl.value, "旧草稿");
  assert.ok(!("" in h.saved));
});
