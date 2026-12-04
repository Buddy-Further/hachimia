// 12-04 前端审计 Component 4：设置页、项目/定时页、终端、用量月报与 CSS。
// 能在 node 里跑的段落抽出来用桩跑真函数（同 async-guards-177.test.mjs）；纯 DOM / 样式的用源码锚点锁行为。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";

const read = (f) => fs.readFileSync(new URL("../web/" + f, import.meta.url), "utf8");
const take = (src, start, end) => { const a = src.indexOf(start), b = src.indexOf(end, a); assert.ok(a >= 0 && b > a, start); return src.slice(a, b); };
const later = () => { let ok; const p = new Promise((r) => { ok = r; }); return { p, ok }; };
const tick = () => new Promise((r) => setImmediate(r));

test("P1-10：agy 卸载后（missing）点「安装」带上版本号，宿主无 latest 时按渠道回落，不再回「先检查更新」", () => {
  const dev = read("app/10-settings-device.js");
  assert.ok(dev.includes("const insVer = isCli && (it.state === \"missing\" || (it.state === \"error\" && !it.current))"), "未安装或卸载后出错的 CLI 项算出要装的版本");
  assert.ok(dev.includes("it.latest || (st.channel === \"pinned\" && st.pin) || (st.channel === \"latest\" ? \"latest\" : \"stable\")"), "先用 latest，再按渠道 / 固定版本回落");
  assert.ok(dev.includes("data-ver=\"${esc(insVer)}\""), "版本号挂在按钮上");
  assert.ok(dev.includes("post(\"/api/app/upd_apply\", ver ? { item, version: ver } : { item })"), "点击时随请求带上 version");
  const up = fs.readFileSync(new URL("../../android/java/ha/chi/mia/Updater.java", import.meta.url), "utf8");
  assert.ok(up.includes("ver = claudeApplyVer(ver, claude.latest, env.claudeOff(), channel(), pinVer());"), "宿主 apply 里统一走回落逻辑");
  assert.ok(up.includes("static String claudeApplyVer(String ver, String latest, boolean off, String channel, String pin)"), "回落逻辑是可单测的静态函数（Java 单测见 UpdaterDevkitStagedTest）");
});

test("P1-10：loadUpd 在 agy 卸载后出错（current/latest 均空）仍渲染「重试」且带上渠道版本 data-ver", async () => {
  const dev = read("app/10-settings-device.js");
  const code = take(dev, "    const UPD_TEXT =", "  /** Antigravity CLI (agy) 版本选单：");
  const mkCl = (init = []) => {
    const s = new Set(init);
    return { add: (...c) => c.forEach((x) => s.add(x)), remove: (...c) => c.forEach((x) => s.delete(x)), toggle: (c, f) => (f === undefined ? (s.has(c) ? s.delete(c) : s.add(c)) : (f ? s.add(c) : s.delete(c))), contains: (c) => s.has(c) };
  };
  let statusPayload = null;
  const pinnedOpt = { textContent: "" };
  const els = {
    "upd-notices": { checked: true },
    "upd-ghproxy": { checked: false },
    "upd-field": { classList: mkCl(["hidden"]) },
    "upd-auto": { checked: true },
    "upd-channel": { value: "", querySelector: (s) => (s === "option[value=pinned]" ? pinnedOpt : null) },
    "upd-flavor-row": { classList: mkCl(["hidden"]) },
    "upd-flavor": { value: "" },
    "upd-flavor-now": { textContent: "" },
    "upd-items": { innerHTML: "", insertAdjacentHTML() {} },
    "upd-last": { classList: mkCl(), textContent: "" },
  };
  const box = {
    $: (id) => els[id] || null,
    state: { settings: {} },
    setVisit: 1,
    setVisible: () => true,
    viewRead: (_k, _rev, _ok, fn) => fn(),
    api: async () => statusPayload,
    t: (s, v) => (v ? s.replace(/\{(\w+)\}/g, (_, k) => String(v[k] ?? "")) : s),
    esc: (x) => String(x).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c])),
    fmtSize: (n) => `${n} B`,
    window: {},
    Date,
    Math,
    clearTimeout() {},
    setTimeout: () => 1,
  };
  vm.runInNewContext(code + "\nglobalThis.loadUpd = loadUpd;", box);

  // 1) channel = "stable"，claude 卸载后出错（current: "", latest: ""）
  statusPayload = {
    ok: true,
    auto: true,
    channel: "stable",
    items: [{ id: "claude", name: "Antigravity CLI (agy)", state: "error", current: "", latest: "", message: "net err" }],
  };
  await box.loadUpd(true);
  assert.match(els["upd-items"].innerHTML, /<button[^>]*data-item="claude"[^>]*data-ver="stable"[^>]*>重试<\/button>/);

  // 2) channel = "pinned", pin = "2.1.0"
  statusPayload = {
    ok: true,
    auto: true,
    channel: "pinned",
    pin: "2.1.0",
    items: [{ id: "claude", name: "Antigravity CLI (agy)", state: "error", current: "", latest: "" }],
  };
  await box.loadUpd(true);
  assert.match(els["upd-items"].innerHTML, /<button[^>]*data-item="claude"[^>]*data-ver="2\.1\.0"[^>]*>重试<\/button>/);

  // 3) channel = "latest"
  statusPayload = {
    ok: true,
    auto: true,
    channel: "latest",
    items: [{ id: "claude", name: "Antigravity CLI (agy)", state: "error", current: "", latest: "" }],
  };
  await box.loadUpd(true);
  assert.match(els["upd-items"].innerHTML, /<button[^>]*data-item="claude"[^>]*data-ver="latest"[^>]*>重试<\/button>/);

  // 4) 已安装（current 非空）且无 latest 时不显示重试（保持原条件）
  statusPayload = {
    ok: true,
    auto: true,
    channel: "stable",
    items: [{ id: "claude", name: "Antigravity CLI (agy)", state: "error", current: "2.0.0", latest: "" }],
  };
  await box.loadUpd(true);
  assert.doesNotMatch(els["upd-items"].innerHTML, />重试<\/button>/);
});

test("P2-13：重进进行中的登录卡，方式（企业）跟着走、已画出的地址记成已开不再重弹浏览器", async () => {
  const s = read("app/09-settings.js");
  const calls = [];
  const box = {
    state: { provView: "agy", loginMethod: "enterprise" }, t: (k) => k, esc: (x) => x, pLabel: () => "", pHint: () => "",
    api: async () => ({ pending: true, url: "https://accounts.example/auth" }),
    paintLoginState() {}, watchLogin: (p, m) => calls.push(["watch", m]), paintLoginFlow: (u, m) => calls.push(["paint", u, m]),
  };
  const mine = { isConnected: true, textContent: "" };
  const host = { innerHTML: "", querySelector: () => mine };
  vm.runInNewContext("let loginUrlOpened = \"\";\n" + take(s, "  async function renderLoginCard(box, p) {", "  function paintLoginState(") +
    "\nglobalThis.f = { renderLoginCard, opened: () => loginUrlOpened };", box);
  await box.f.renderLoginCard(host, { id: "agy" });
  assert.deepEqual(calls, [["watch", "enterprise"], ["paint", "https://accounts.example/auth", "enterprise"]], "轮询与说明块都拿到 enterprise");
  assert.equal(box.f.opened(), "https://accounts.example/auth", "轮询看到同一地址不会再 openExternal、也不重画清掉授权码");
});

test("P2-14：进项目页连画三次只拉一份详情；离页的迟到回执不写全局", async () => {
  const s = read("app/14-projects-sched.js");
  let gate = later();
  const urls = [];
  const box = {
    PJ: { cur: "p1", detail: null }, curPage: "projects", t: (k) => k, esc: (x) => x, pageHead: () => "",
    renderProjects() {}, api: async (u) => { urls.push(u); await gate.p; return { project: { id: "p1" } }; },
  };
  vm.runInNewContext(take(s, "  async function renderProject(box) {", "  function leaveProjectDetail()") + "\nglobalThis.f = { renderProject };", box);
  const pane = { innerHTML: "", querySelector: () => null };
  const ps = [box.f.renderProject(pane), box.f.renderProject(pane), box.f.renderProject(pane)];
  await tick();
  assert.deepEqual(urls, ["/api/projects/p1"], "同一项目详情在途时不并发再拉");
  vm.runInContext("curPage = \"sched\"", box);   // 拉的途中切去别页
  gate.ok();
  await Promise.all(ps);
  assert.equal(box.PJ.detail, null, "已离开项目页：不写 PJ.detail、不往下画");
  assert.equal(box.PJ.dLoad, null, "在途标记收回，下次进来照常拉");
  // 回到项目页再画：重新拉
  vm.runInContext("curPage = \"projects\"", box);
  gate = later();
  const p4 = box.f.renderProject(pane);
  await tick();
  assert.equal(urls.length, 2, "收回后能重新发起");
  vm.runInContext("PJ.cur = null", box);
  gate.ok();
  await p4;
});

test("P2-14：定时任务页只在自己可见时改顶栏标题", () => {
  const s = read("app/14-projects-sched.js");
  const fn = take(s, "  async function renderSched() {", "  async function renderTask(box) {");
  assert.ok(fn.includes("if (curPage === \"sched\") setOv(\"\");"), "列表重画离页时不清别页的标题");
  assert.ok(!/^\s*setOv\(""\);/m.test(fn), "不再无条件 setOv(\"\")");
  assert.ok(take(s, "  async function renderTask(box) {", "    const pauseNow").includes("if (curPage === \"sched\") setOv(x.name);"), "详情同理");
});

test("P2-15：终端断线退避重连只提示一次；连回来后标签恢复成活着", async () => {
  const s = read("app/18-terminal.js");
  const out = [], sources = [];
  let renders = 0;
  class FakeES {
    static CLOSED = 2;
    constructor(u) { this.u = u; this.readyState = 0; this.l = {}; sources.push(this); }
    addEventListener(k, f) { this.l[k] = f; }
    close() { this.readyState = 2; }
  }
  const timers = [];
  const box = {
    EventSource: FakeES, t: (k) => k, Promise,
    TERM: { list: [{ id: "T1", alive: true }], inst: new Map([["T1", {}]]), gen: 0 },
    termCurrent: () => true, termFlush() {}, termOutput: (a, d) => out.push(d), renderTermTabs: () => { renders++; },
    api: async () => ({ terms: [{ id: "T1", alive: true }] }),
    setTimeout: (f) => { timers.push(f); return timers.length; }, clearTimeout() {}, encodeURIComponent,
  };
  vm.runInNewContext(take(s, "  function termAttach(a) {", "  /** 粘住的 Ctrl") + "\nglobalThis.f = { termAttach };", box);
  const a = { id: "T1", xt: { write() {} }, closedRetries: 0 };
  box.f.termAttach(a);
  for (let i = 0; i < 3; i++) {
    const es = sources.at(-1);
    es.readyState = 2; es.onerror();
    await timers.shift()();   // 退避到点：探活通过 → 新建连接
  }
  assert.equal(sources.length, 4, "每轮退避都新建了连接");
  assert.equal(out.filter((d) => d.includes("正在重连")).length, 1, "重连提示只写一行，不随每次退避重复追加");
  box.TERM.list[0].alive = false;   // 断线期间列表刷新把它标成了已退出
  sources.at(-1).onopen();
  assert.equal(box.TERM.list[0].alive, true, "连上即恢复活着");
  assert.ok(renders >= 1, "并刷新标签");
  assert.equal(a.lost, false, "断线标记清掉，下次断线会再提示");
  assert.equal(a.closedRetries, 0);
});

test("P2-16：拾色 / 勾陈纸色变了也重画月报，且只在月报看得见时画", () => {
  const s = read("app/11-usage.js");
  assert.ok(s.includes("const usReportOpen = () => pageVisible(\"usage\") && !$(\"us-field\").classList.contains(\"hidden\");"), "可见性守卫");
  assert.ok(s.includes("const usRepaint = () => { if (us.raw && $(\"us-card\") && usReportOpen()) usRender(); };"), "重画前先看月报是否可见");
  for (const id of ["user-accent", "shise-vars", "gc-paper"]) assert.ok(s.includes(`document.getElementById("${id}")`), "盯住 #" + id);
});

test("P2-17 / P3-7：CSS 变量与减弱动效下保留等待圆点与光标", () => {
  const css = read("style.css");
  assert.ok(!css.includes("var(--sans)"), "不再引用未定义的 --sans");
  assert.ok(css.includes(".tool-body .tstep-ic{") && /\.tool-body \.tstep-ic\{[^}]*font-family:var\(--font-sans\)/.test(css), "步骤图标用 --font-sans");
  const stripped = css.replace(/\/\*[\s\S]*?\*\//g, "");
  const offRules = stripped.match(/html\[data-motion="off"\][^{]*\{[^}]*\}/g) || [];
  assert.ok(offRules.some((r) => r.includes(":is(.drawer-panel,")), "存在关动效主规则");
  assert.ok(offRules.some((r) => r.includes('[data-skin="qiusuo"]')), "存在求索关动效规则");
  for (const r of offRules) {
    assert.ok(!r.includes(".dots span") && !r.includes(".cursor"), `关动效规则不得停用等待圆点或光标: ${r}`);
  }
  const rmBlocks = [];
  for (const m of stripped.matchAll(/@media\s*\(\s*prefers-reduced-motion\s*:\s*reduce\s*\)\s*\{/g)) {
    let depth = 1, j = m.index + m[0].length;
    for (; j < stripped.length && depth; j++) {
      if (stripped[j] === "{") depth++;
      else if (stripped[j] === "}") depth--;
    }
    rmBlocks.push(stripped.slice(m.index, j));
  }
  assert.ok(rmBlocks.some((b) => b.includes(":is(.drawer-panel,")), "存在系统减少动态效果主规则");
  assert.ok(rmBlocks.some((b) => b.includes('html[data-skin="qiusuo"] .tool-state.run::before')), "存在求索系统减少动态效果规则");
  for (const b of rmBlocks) {
    assert.ok(!b.includes(".dots span") && !b.includes(".cursor"), `系统减少动态效果规则不得停用等待圆点或光标: ${b}`);
  }
});

test("P3-7：能力页从没读成过时，重画（前后台切换）仍显示读取失败而不是全 0 磁贴", () => {
  const s = read("app/12-model-caps.js");
  const fn = take(s, "  function renderCaps() {", "  // 搜索：同时筛命令卡片");
  assert.ok(fn.includes("if (!state.caps && state.capsErr) $(\"cap-tiles\").innerHTML ="), "renderCaps 自己分辨没读成过的情形");
  assert.ok(fn.includes("能力清单读取失败：{msg}"));
});

test("P3-7：压缩包面包屑按序号重建路径（\\r 等字符不经属性损坏），任务进度条脱离文档后不再画", () => {
  const s = read("app/06-files.js");
  const box = { esc: (x) => String(x).replace(/"/g, "&quot;"), kindIcon: () => "", dirOf: (p) => p.replace(/\/[^/]*$/, "") || "/" };
  vm.runInNewContext(take(s, "  function arcCrumbs(arc) {", "  function renderArcBar()") + "\nglobalThis.f = { arcCrumbs };", box);
  const html = box.f.arcCrumbs({ path: "/x/a.zip", name: "a.zip", dir: "d\r1/e" });
  assert.ok(!html.includes("data-ad="), "不再把包内路径写进属性");
  assert.deepEqual([...html.matchAll(/data-adi="(-?\d+)"/g)].map((m) => m[1]), ["-1", "0", "1"]);
  // 点击：按当前 arc.dir 的段重建
  const loads = [];
  let handler;
  const crumbsEl = { addEventListener: (k, f) => { handler = f; } };
  const box2 = { $: () => crumbsEl, state: { fs: { arc: { dir: "d\r1/e" } } }, arcLoad: (d) => loads.push(d), fsLoad() {} };
  vm.runInNewContext(take(s, "  $(\"fs-crumbs\").addEventListener(\"click\"", "  // ── 压缩包：浏览"), box2);
  const click = (adi) => handler({ target: { closest: () => ({ dataset: { adi } }) } });
  click("0"); click("1"); click("-1");
  assert.deepEqual(loads, ["d\r1", "d\r1/e", ""]);
  assert.ok(s.includes("if (!origin.arc) return key.isConnected ? key : null;"), "#fs-job 不在文档里就不画");
});
