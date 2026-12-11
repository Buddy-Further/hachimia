// R5 & R6 Web 额度展示、stale 缓存警示、已用口径、多模型组切换与文件拆分行为回归测试
import "../gw/config.mjs";
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";
import { appJs, appParts } from "../gw/http.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const WEB_DIR = path.join(ROOT, "gateway/web");

function bootMergedApp(apiResponder) {
  const html = fs.readFileSync(path.join(WEB_DIR, "index.html"), "utf8");
  const els = new Map();
  const created = [];
  const htmlClasses = new Set();
  for (const m of html.matchAll(/\bclass="([^"]+)"/g)) {
    for (const c of m[1].split(/\s+/)) if (c) htmlClasses.add(c);
  }

  class MockElement {}
  Object.defineProperty(MockElement.prototype, "value", {
    configurable: true,
    get() { return this._val ?? ""; },
    set(v) { this._val = String(v ?? ""); },
  });

  const makeClassList = (el) => {
    const s = new Set();
    return {
      add(...cs) { for (const c of cs) s.add(c); el._classStr = [...s].join(" "); },
      remove(...cs) { for (const c of cs) s.delete(c); el._classStr = [...s].join(" "); },
      toggle(c, f) {
        if (f === undefined) { if (s.has(c)) s.delete(c); else s.add(c); }
        else if (f) s.add(c);
        else s.delete(c);
        el._classStr = [...s].join(" ");
        return s.has(c);
      },
      contains(c) { return s.has(c); },
    };
  };

  const mkEl = (id = "", tag = "div") => {
    let _id = id, _html = "";
    const el = new MockElement();
    const listeners = {};
    Object.assign(el, {
      tagName: tag.toUpperCase(),
      style: { setProperty() {}, removeProperty() {} },
      dataset: {},
      _val: "",
      _classStr: "",
      checked: false,
      open: false,
      textContent: "",
      children: [],
      childNodes: [],
      files: [],
      options: [],
      hidden: false,
      disabled: false,
      scrollTop: 0,
      scrollHeight: 0,
      clientHeight: 800,
      offsetWidth: 360,
      offsetHeight: 40,
      isConnected: true,
      classList: makeClassList(el),
      addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
      removeEventListener(type, fn) {
        if (!listeners[type]) return;
        listeners[type] = listeners[type].filter((x) => x !== fn);
      },
      dispatchEvent(ev) {
        for (const fn of listeners[ev?.type] || []) fn(ev);
      },
      async trigger(type, ev = {}) {
        for (const fn of listeners[type] || []) await fn(ev);
      },
      setAttribute(k, v) {
        if (k === "id") { _id = String(v); els.set(_id, el); }
      },
      getAttribute() { return ""; },
      removeAttribute() {},
      hasAttribute() { return false; },
      appendChild(c) { this.children.push(c); if (c && c.id) els.set(c.id, c); return c; },
      insertBefore(c) { this.children.push(c); if (c && c.id) els.set(c.id, c); return c; },
      prepend(c) { this.children.unshift(c); if (c && c.id) els.set(c.id, c); return c; },
      append(...cs) { for (const c of cs) { this.children.push(c); if (c && c.id) els.set(c.id, c); } },
      before() {},
      after() {},
      remove() { if (_id && els.get(_id) === el) els.delete(_id); },
      replaceWith() {},
      insertAdjacentHTML(_p, s) {
        for (const m of String(s || "").matchAll(/\bid="([^"]+)"/g)) if (!els.has(m[1])) els.set(m[1], mkEl(m[1]));
      },
      insertAdjacentElement(_p, c) { if (c && c.id) els.set(c.id, c); return c; },
      focus() {},
      blur() {},
      click() {},
      select() {},
      scrollIntoView() {},
      contains() { return false; },
      closest(sel) {
        const clM = /^\.([A-Za-z0-9_-]+)$/.exec(sel);
        if (clM && htmlClasses.has(clM[1])) return mkEl("", "div");
        return null;
      },
      querySelector(sel) {
        const idM = /^#([A-Za-z0-9_-]+)$/.exec(sel);
        if (idM) return els.get(idM[1]) || null;
        if (sel === ".quota") return _html.includes('class="quota"') ? mkEl("", "div") : null;
        if (sel === ".qc-body") return mkEl("", "div");
        const clM = /^\.([A-Za-z0-9_-]+)$/.exec(sel);
        if (clM) return htmlClasses.has(clM[1]) ? mkEl("", "div") : null;
        return null;
      },
      querySelectorAll() { return []; },
      getBoundingClientRect() { return { top: 0, left: 0, width: 360, height: 40, bottom: 40, right: 360 }; },
    });
    Object.defineProperties(el, {
      id: { get() { return _id; }, set(v) { _id = String(v); if (_id) els.set(_id, el); } },
      className: {
        get() { return el._classStr; },
        set(v) {
          el._classStr = String(v || "");
          el.classList = makeClassList(el);
          for (const c of el._classStr.split(/\s+/)) if (c) el.classList.add(c);
        },
      },
      innerHTML: {
        get() { return _html; },
        set(v) {
          _html = String(v || "");
          for (const m of _html.matchAll(/\bid="([^"]+)"/g)) if (!els.has(m[1])) els.set(m[1], mkEl(m[1]));
          for (const m of _html.matchAll(/\bclass="([^"]+)"/g)) for (const c of m[1].split(/\s+/)) if (c) htmlClasses.add(c);
        },
      },
    });
    el.parentElement = el;
    el.parentNode = el;
    created.push(el);
    return el;
  };

  for (const m of html.matchAll(/<([a-zA-Z0-9-]+)[^>]*\bid="([^"]+)"/g)) els.set(m[2], mkEl(m[2], m[1]));

  const head = mkEl("head", "head");
  const body = mkEl("body", "body");
  const docEl = mkEl("html", "html");
  const store = new Map();
  const pageSub = {};

  const win = {
    HTMLSelectElement: MockElement,
    performance,
    location: { origin: "http://127.0.0.1:9793", href: "http://127.0.0.1:9793/", pathname: "/", search: "", hash: "", hostname: "127.0.0.1", port: "9793", protocol: "http:" },
    navigator: { userAgent: "Android WebView", language: "zh-CN", languages: ["zh-CN"], clipboard: { writeText: async () => {} } },
    innerWidth: 360,
    innerHeight: 800,
    devicePixelRatio: 2,
    visualViewport: { height: 800, width: 360, offsetTop: 0, addEventListener() {} },
    matchMedia: () => ({ matches: false, addEventListener() {}, addListener() {} }),
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent() {},
    Event,
    CustomEvent,
    requestAnimationFrame: () => 0,
    cancelAnimationFrame() {},
    setTimeout: () => 0,
    clearTimeout() {},
    setInterval: () => 0,
    clearInterval() {},
    getComputedStyle: () => new Proxy({}, { get: () => "" }),
    localStorage: { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, String(v)), removeItem: (k) => store.delete(k) },
    sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    fetch: async (u) => {
      const url = String(u);
      const data = apiResponder(url);
      return { ok: true, status: 200, headers: new Headers({ "content-type": "application/json" }), json: async () => data, text: async () => JSON.stringify(data) };
    },
    EventSource: class { addEventListener() {} close() {} },
    ResizeObserver: class { observe() {} disconnect() {} },
    IntersectionObserver: class { observe() {} disconnect() {} },
    MutationObserver: class { observe() {} disconnect() {} },
    URL,
    URLSearchParams,
    AbortController,
    Headers,
    Response,
    Request,
    TextEncoder,
    TextDecoder,
    CSS: { escape: (s) => String(s) },
    history: { pushState() {}, replaceState() {} },
    document: {
      head,
      body,
      documentElement: docEl,
      hidden: false,
      visibilityState: "visible",
      title: "hachimia",
      getElementById: (id) => els.get(id) || null,
      querySelector: (sel) => {
        const idM = /^#([A-Za-z0-9_-]+)$/.exec(sel);
        if (idM) return els.get(idM[1]) || null;
        return mkEl("", "div");
      },
      querySelectorAll: () => [],
      createElement: (t) => mkEl("", t),
      createElementNS: (_ns, t) => mkEl("", t),
      createTextNode: (s) => ({ nodeType: 3, textContent: s }),
      createDocumentFragment: () => mkEl("", "frag"),
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent() {},
      fonts: { ready: Promise.resolve(), add() {} },
    },
    console,
    I18N: { lang: "zh", langs: ["zh", "en"], t: (k, v) => (v ? String(k).replace(/\{(\w+)\}/g, (_, key) => String(v[key] ?? "")) : k), apply() {}, set() {} },
  };
  win.window = win;
  win.self = win;
  win.globalThis = win;

  const raw = appJs().toString("utf8");
  const marker = '  function usPaint() {';
  assert.ok(raw.includes(marker), "merged app.js must contain usPaint");
  let instrumented = raw.replace(
    marker,
    `  globalThis.__r56 = {
      quotaHtml, loginBrief, loadQuota, qbLoad, qbPaint, qcToggle, qcRender, loadAcctCard, refreshAcctCard, paintSetUsage, refreshStatus, loadUsage,
      usPaint, usDash, state, QB, setCurPage: (p) => { curPage = p; },
      mountPage: (n) => { if (typeof ensurePageMount === "function") ensurePageMount(n); },
      setCurModelHook: (fn) => { curModel = fn; },
      setPageSub: (p, s) => { pageSub[p] = s; },
      getQcEl: () => qcEl,
      setQcOpen: (el) => { qcEl = el; OV.open(el, { anchor: ctxBar, place: qcPlace, keep: true }); },
    };\n` + marker,
  );
  instrumented = instrumented.replace(
    "  function setPageSub(name, text) {",
    "  function setPageSub(name, text) { globalThis.__r56 && (globalThis.__r56.lastPageSub = { page: name, text });",
  );
  vm.runInNewContext(instrumented, win, { filename: "app.js" });
  // Trigger usage template mount so #us-kpis, #us-acct, #qb-warn-quota exist
  const tpl = els.get("tpl-tab-usage");
  if (tpl && win.__r56.mountPage) {
    // Parse <template id="tpl-tab-usage">...</template> IDs directly from HTML
    const tplMatch = html.match(/<template id="tpl-tab-usage">([\s\S]*?)<\/template>/);
    if (tplMatch) {
      els.get("tab-usage").innerHTML = tplMatch[1];
    }
    win.__r56.mountPage("usage");
  }
  return { win, els, created, pageSub, api: win.__r56 };
}

test("R5 & R6 Web UI: stale 缓存警示、已用口径与多模型组切换真实行为", async () => {
  const now = Date.now();
  const reset5h = Math.floor(now / 1000) + 7200;
  const resetWk = Math.floor(now / 1000) + 4 * 86400;
  let activeModel = "gemini-4-neon";
  let loginPayload = {
    loggedIn: true,
    email: "user@example.com",
    limits: {
      at: now,
      stale: true,
      staleReason: "eligibility",
      fiveHour: { used: 12, resetsAt: reset5h },
      sevenDay: { used: 20, resetsAt: resetWk },
      groups: [
        { key: "gemini", name: "Gemini", shortName: "Gemini", fiveHour: { used: 12, resetsAt: reset5h }, sevenDay: { used: 20, resetsAt: resetWk } },
        { key: "3p", name: "Claude/GPT", shortName: "Claude/GPT", fiveHour: { used: 88, resetsAt: reset5h }, sevenDay: { used: 115, resetsAt: resetWk } },
      ],
    },
  };

  const env = bootMergedApp((url) => {
    if (url.startsWith("/api/status")) {
      return {
        provider: "antigravity",
        providerLabel: "Google Antigravity",
        keyMode: "login",
        hasKey: true,
        model: activeModel,
        permissionMode: "default",
        workspace: "/tmp/ws",
        providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true, active: true }],
        auth: { loggedIn: true, email: "user@example.com" },
      };
    }
    if (url.startsWith("/api/login/status")) return loginPayload;
    if (url.startsWith("/api/providers")) return { active: "antigravity", providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true }] };
    if (url.startsWith("/api/models")) return { models: [{ id: "gemini-4-neon" }, { id: "claude-opus-5-5" }] };
    if (url.startsWith("/api/usage")) return { hours: {}, quarters: {}, since: now - 86400e3, imported: true };
    if (url.startsWith("/api/sessions")) return { items: [], pinned: [], trash: 0 };
    if (url.startsWith("/api/projects")) return { items: [] };
    return { ok: true, items: [] };
  });

  await new Promise((r) => setTimeout(r, 80));
  const { api, els } = env;
  api.setCurModelHook(() => activeModel);

  // 1) quotaHtml: 显式「已用 {n}%」、超 100% 数值如实显示而进度条夹到 100%、stale 时渲染 .tiny.warn.quota-stale
  const htmlStale = api.quotaHtml(loginPayload.limits);
  assert.match(htmlStale, /已用 12%/);
  assert.match(htmlStale, /已用 20%/);
  assert.match(htmlStale, /已用 88%/);
  assert.match(htmlStale, /已用 115%/);
  assert.match(htmlStale, /style="width:100%"/);
  assert.match(htmlStale, /class="tiny warn quota-stale"[^>]*>订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）</);

  // 2) loginBrief: 明确写「5 小时已用」「每周已用」，stale 时 lvl >= 1 且尾部带「 · 缓存」
  const brStale = api.loginBrief(loginPayload.limits);
  assert.equal(brStale.lvl, 1, "低使用率但 stale 时警告级别应提升至少为 1");
  assert.match(brStale.text, /^5 小时已用 12% · 每周已用 20% · 缓存$/);

  // 3) loadQuota: 写入 usDash.quotaLimits，paintSetUsage 显示「已用 20%」和 stale 提示
  api.setCurPage("usage");
  await api.loadQuota();
  assert.equal(api.usDash.quotaLimits.stale, true);
  assert.equal(els.get("set-us-quota").textContent, "已用 20%");
  assert.match(els.get("set-us-quota-sub").innerHTML, /class="tiny warn quota-stale"[^>]*>订阅额度同步失败，当前显示旧缓存/);

  // 4) usPaint: 多模型组默认匹配 Gemini，渲染 .seg.us-qseg 与 stale 告警，副标题为「本周已用 20%」
  let kpiHtml = els.get("us-kpis").innerHTML;
  assert.match(kpiHtml, /本周已用 · Gemini/);
  assert.match(kpiHtml, /class="seg us-qseg"/);
  assert.match(kpiHtml, /data-qg="gemini" class="on"/);
  assert.match(kpiHtml, /data-qg="3p"/);
  assert.match(kpiHtml, /5 小时已用 12%/);
  assert.match(kpiHtml, /class="tiny warn quota-stale"[^>]*>订阅额度同步失败，当前显示旧缓存/);
  assert.equal(api.lastPageSub.page, "usage");
  assert.equal(api.lastPageSub.text, "本周已用 20%");

  // 点击切换到 3p 组：立即切为 Claude/GPT，数字如实显示 115%，标题与 5 小时副行同步切换
  await els.get("us-kpis").trigger("click", {
    target: { closest: (sel) => (sel === "[data-qg]" ? { dataset: { qg: "3p" } } : null) },
  });
  kpiHtml = els.get("us-kpis").innerHTML;
  assert.match(kpiHtml, /本周已用 · Claude\/GPT/);
  assert.match(kpiHtml, /<span class="n num">115%<\/span>/);
  assert.match(kpiHtml, /5 小时已用 88%/);
  assert.match(kpiHtml, /data-qg="3p" class="on"/);
  assert.equal(api.lastPageSub.page, "usage");
  assert.equal(api.lastPageSub.text, "本周已用 115%");

  // 未手动切换过时按当前模型自动默认匹配 claude|gpt -> 3p
  api.usDash.quotaGroup = "";
  activeModel = "claude-opus-5-5";
  api.usPaint();
  assert.match(els.get("us-kpis").innerHTML, /本周已用 · Claude\/GPT/);

  // 5) qbLoad + qcRender + loadAcctCard：stale 提示均透过 quotaHtml 生效
  api.setCurPage("usage");
  await api.loadAcctCard(false);
  assert.match(els.get("us-acct-cur").innerHTML, /class="tiny warn quota-stale"[^>]*>订阅额度同步失败，当前显示旧缓存/);

  const qcCard = env.win.document.createElement("div");
  api.setQcOpen(qcCard);
  await api.qbLoad(false);
  assert.match(qcCard.innerHTML, /class="tiny warn quota-stale"[^>]*>订阅额度同步失败，当前显示旧缓存/);
  assert.match(api.loginBrief(api.QB.cur.limits).text, / · 缓存$/);

  // 6) 非 stale 且单组（无 groups）回落：无 stale 告警、无 .us-qseg、标题「本周已用 · 官方账户」
  activeModel = "gemini-4-neon";
  api.usDash.quotaGroup = "";
  loginPayload = {
    loggedIn: true,
    email: "user@example.com",
    limits: {
      at: now,
      fiveHour: { used: 18, resetsAt: reset5h },
      sevenDay: { used: 34, resetsAt: resetWk },
    },
  };
  await api.loadQuota();
  const singleHtml = els.get("us-kpis").innerHTML;
  assert.doesNotMatch(singleHtml, /quota-stale/);
  assert.doesNotMatch(singleHtml, /us-qseg/);
  assert.match(singleHtml, /本周已用 · 官方账户/);
  assert.match(singleHtml, /5 小时已用 18%/);
  assert.equal(api.lastPageSub.page, "usage");
  assert.equal(api.lastPageSub.text, "本周已用 34%");
  const brFresh = api.loginBrief(loginPayload.limits);
  assert.equal(brFresh.lvl, 0);
  assert.doesNotMatch(brFresh.text, /缓存/);
  assert.match(brFresh.text, /已用 18%/);
  assert.match(brFresh.text, /已用 34%/);
});

test("Web 用量页冷启补画、按钮刷新中状态、?refresh=quota 快路径与过期自动刷新", async () => {
  const now = Date.now();
  const reset5h = Math.floor(now / 1000) + 7200;
  const resetWk = Math.floor(now / 1000) + 4 * 86400;
  const seenUrls = [];
  let failRefresh = false;
  let quotaCalls = 0;
  let cachedPayload = {
    loggedIn: true,
    email: "user@example.com",
    limits: {
      at: now - 120_000, // 2 分钟前的旧缓存
      fiveHour: { used: 22, resetsAt: reset5h },
      sevenDay: { used: 9, resetsAt: resetWk },
      groups: [{ key: "gemini", name: "Gemini", shortName: "Gemini", fiveHour: { used: 22, resetsAt: reset5h }, sevenDay: { used: 9, resetsAt: resetWk } }],
    },
  };
  let freshPayload = {
    loggedIn: true,
    email: "user@example.com",
    limits: {
      at: now,
      fiveHour: { used: 44, resetsAt: reset5h },
      sevenDay: { used: 11, resetsAt: resetWk },
      groups: [{ key: "gemini", name: "Gemini", shortName: "Gemini", fiveHour: { used: 44, resetsAt: reset5h }, sevenDay: { used: 11, resetsAt: resetWk } }],
    },
  };

  let releaseRefresh = null;
  const env = bootMergedApp((url) => {
    seenUrls.push(url);
    if (url.startsWith("/api/status")) {
      return {
        provider: "antigravity",
        providerLabel: "Google Antigravity",
        keyMode: "login",
        hasKey: true,
        model: "gemini-4-neon",
        permissionMode: "default",
        workspace: "/tmp/ws",
        providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true, active: true }],
        auth: { loggedIn: true, email: "user@example.com" },
      };
    }
    if (url === "/api/login/status?refresh=quota") {
      quotaCalls++;
      if (failRefresh) throw new Error("timeout");
      return freshPayload;
    }
    if (url.startsWith("/api/login/status")) return cachedPayload;
    if (url.startsWith("/api/providers")) return { active: "antigravity", providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true }] };
    if (url.startsWith("/api/usage")) return { hours: {}, quarters: {}, since: now - 86400e3, imported: true };
    return { ok: true, items: [] };
  });

  await new Promise((r) => setTimeout(r, 80));
  const { api, els, win } = env;

  // 1) 模拟原生 Surface 冷启竞态：先打开 usage 页时 serverStatus 为空 -> refreshStatus 回来后应自动补画 #us-acct-cur，并因缓存超过 15s 自动触发一次 ?refresh=quota
  api.state.serverStatus = null;
  api.QB.cur = null;
  els.get("us-acct-cur").innerHTML = "";
  els.get("us-acct-name").textContent = "";
  api.setCurPage("usage");
  await api.loadAcctCard(false);
  assert.equal(els.get("us-acct-cur").innerHTML, "", "serverStatus 未就绪前首次空画");
  await api.refreshStatus({ bootRetry: 0 });
  await new Promise((r) => setTimeout(r, 60));
  assert.equal(els.get("us-acct-name").textContent, "Google Antigravity");
  assert.match(els.get("us-acct-cur").innerHTML, /已用 44%/, "refreshStatus 到达并自动刷新过期缓存后应更新为最新 44%");
  assert.match(els.get("quota-note").textContent, /额度刚刚更新/, "loadAcctCard 应同步更新 #quota-note");
  assert.equal(quotaCalls, 1, "过期缓存打开用量页应仅自动触发 1 次 ?refresh=quota");
  assert.ok(seenUrls.includes("/api/login/status?refresh=quota"), "强刷应走 ?refresh=quota 快路径");

  // 2) 手动点击「刷新」：期间按钮禁用且文案切为「刷新中…」，结束后复原；接口报错时保留旧缓存不空白
  const origFetch = win.fetch;
  win.fetch = async (u) => {
    const url = String(u);
    if (url === "/api/login/status?refresh=quota") {
      await new Promise((res) => { releaseRefresh = res; });
      if (failRefresh) return { ok: false, status: 504, headers: new Headers({ "content-type": "application/json" }), json: async () => ({ error: "gateway_timeout" }), text: async () => '{"error":"gateway_timeout"}' };
    }
    return origFetch(u);
  };
  const btn = els.get("us-acct-ref");
  btn.isConnected = true;
  const pRef = api.refreshAcctCard(true);
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(btn.disabled, true, "刷新期间 #us-acct-ref 应禁用防连点");
  assert.equal(btn.textContent, "刷新中…", "刷新期间 #us-acct-ref 应显示「刷新中…」");
  freshPayload = {
    ...freshPayload,
    limits: {
      ...freshPayload.limits,
      fiveHour: { used: 51, resetsAt: reset5h },
      groups: [{ key: "gemini", name: "Gemini", shortName: "Gemini", fiveHour: { used: 51, resetsAt: reset5h }, sevenDay: { used: 11, resetsAt: resetWk } }],
    },
  };
  releaseRefresh();
  await pRef;
  assert.equal(btn.disabled, false, "刷新完成后按钮应恢复可点击");
  assert.equal(btn.textContent, "刷新", "刷新完成后按钮文案应恢复「刷新」");
  assert.match(els.get("us-acct-cur").innerHTML, /已用 51%/);

  // 3) 手动刷新失败时保留原缓存（51%）且恢复按钮
  failRefresh = true;
  const pFail = api.refreshAcctCard(true);
  await new Promise((r) => setTimeout(r, 15));
  releaseRefresh();
  await pFail;
  assert.equal(btn.disabled, false);
  assert.equal(btn.textContent, "刷新");
  assert.match(els.get("us-acct-cur").innerHTML, /已用 51%/, "刷新失败时必须保留原缓存不清空");
});

test("用量页冷启最费对话补拉 /api/sessions：活会话显示真实标题，已删会话保留占位文案且 15s 内防重复拉取", async () => {
  const now = Date.now();
  const qKey = String(Math.floor(now / 900000));
  let sessCalls = 0;
  let releaseSessions = null;
  const usagePayload = {
    v: 2,
    since: now - 86400e3,
    imported: now - 3600e3,
    hours: {},
    quarters: {
      [qKey]: {
        m: 2, t: 2, tl: 4, i: 700_000_000, o: 5_000_000, c: 600_000_000,
        s: ["sid-deleted", "sid-live"],
        md: { "gemini-4-neon": 2 },
        mt: { "gemini-4-neon": 705_000_000 },
        st: { "sid-deleted": 400_000_000, "sid-live": 305_000_000 },
      },
    },
  };
  const env = bootMergedApp((url) => {
    if (url.startsWith("/api/usage")) return usagePayload;
    if (url.startsWith("/api/sessions")) {
      sessCalls++;
      return {
        total: 1,
        sessions: [{ id: "sid-live", title: "评估双前端收口并拆分 36 个 bug", mtime: now, created: now }],
      };
    }
    return { ok: true, items: [] };
  });
  await new Promise((r) => setTimeout(r, 60));
  const { api, els, win } = env;

  // 模拟 P4 隔离 WebView 冷启打开用量页：state.sessions 初始为空，且 /api/sessions 晚于 /api/usage 返回
  els.get("us-field").classList.add("hidden");
  api.state.sessions = [];
  sessCalls = 0;
  const origFetch = win.fetch;
  win.fetch = async (u) => {
    const url = String(u);
    if (url.startsWith("/api/sessions")) {
      await new Promise((res) => { releaseSessions = res; });
    }
    return origFetch(u);
  };
  api.setCurPage("usage");
  await api.loadUsage();
  // /api/usage 先回来时，#us-top 尚未拿到标题
  assert.match(els.get("us-top").innerHTML, /（较早或已删除的会话）/);
  // 放行 /api/sessions -> 自动重绘 #us-top
  assert.ok(releaseSessions, "loadUsage 应并发触发 /api/sessions 补拉");
  releaseSessions();
  await new Promise((r) => setTimeout(r, 40));
  assert.equal(sessCalls, 1, "冷启 loadUsage 应拉取 1 次 /api/sessions");
  assert.match(els.get("us-top").innerHTML, /评估双前端收口并拆分 36 个 bug/, "活会话应显示真实标题");
  assert.match(els.get("us-top").innerHTML, /（较早或已删除的会话）/, "已删除会话仍保留占位文案");

  // 15s 冷却期内再次 loadUsage 不重复打 /api/sessions
  win.fetch = origFetch;
  await api.loadUsage();
  assert.equal(sessCalls, 1, "15s 内已有会话列表时不重复拉取 /api/sessions");
});

test("M3 拆分与样式规范：分段行数均在红线内，style.css 含 .us-qseg/.quota-stale 无写死黑白与新增 !important", () => {
  const parts = appParts();
  for (const f of ["09-settings.js", "09b-quota-brief.js", "09c-settings-appearance.js", "11-usage.js"]) {
    assert.ok(parts.includes(f), `web/app 应包含 ${f}`);
    const lines = fs.readFileSync(path.join(WEB_DIR, "app", f), "utf8").split("\n").length - 1;
    assert.ok(lines <= 600, `${f} 行数 ${lines} 不得超过 600 行`);
    if (f === "09b-quota-brief.js" || f === "09c-settings-appearance.js") {
      assert.ok(lines <= 500, `新建拆出文件 ${f} 行数 ${lines} 应 <= 500 行`);
    }
  }
  const s12Lines = fs.readFileSync(path.join(WEB_DIR, "app/12-model-caps.js"), "utf8").split("\n").length - 1;
  assert.ok(s12Lines <= 830, `12-model-caps.js 只减不增，实际 ${s12Lines} 行`);

  const css = fs.readFileSync(path.join(WEB_DIR, "style.css"), "utf8");
  assert.match(css, /\.us-qhead\{/);
  assert.match(css, /\.us-qseg button\{/);
  assert.match(css, /\.quota-stale\{/);
  for (const cls of [".us-qhead", ".us-qseg button", ".quota-stale"]) {
    const rule = css.slice(css.indexOf(cls), css.indexOf("}", css.indexOf(cls)) + 1);
    assert.doesNotMatch(rule, /!important|#fff\b|#000\b|z-index/i, `${cls} 不得含 !important / 硬编码黑白 / z-index`);
  }
});
