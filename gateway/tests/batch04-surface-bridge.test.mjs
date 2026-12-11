// Batch 04 网关契约行为测试：#5 尾空格路径区分、#9 13 MiB 文本 stat/流式读/保存、#32 POST /api/settings 切接口即刻更新 keyMode
import "../gw/config.mjs";
import { test, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import vm from "node:vm";
import { CFG } from "../gw/config.mjs";
import { NEXT } from "../gw/http.mjs";
import { routeFiles } from "../gw/files.mjs";
import { routeSettings } from "../gw/settings.mjs";
import { PROVIDER, PROVIDERS_CFG } from "../gw/providers.mjs";

async function serve(...routes) {
  const srv = http.createServer(async (req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    for (const r of routes) {
      if ((await r(req, res, u, u.pathname)) !== NEXT) return;
    }
    res.writeHead(404).end();
  });
  await new Promise((ok) => srv.listen(0, "127.0.0.1", ok));
  after(() => srv.close());
  return `http://127.0.0.1:${srv.address().port}`;
}

const base = await serve(routeFiles, routeSettings);
const W = CFG.workspace;
fs.mkdirSync(W, { recursive: true });
const q = (s) => encodeURIComponent(s);

test("#5 仅差尾空格的一对文件在 files -> stat -> file -> save 四步保持隔离", async () => {
  const dir = path.join(W, "trailing-space-pair");
  fs.mkdirSync(dir, { recursive: true });
  const plain = path.join(dir, "report.txt");
  const spaced = path.join(dir, "report.txt ");
  fs.writeFileSync(plain, "plain-content", "utf8");
  fs.writeFileSync(spaced, "spaced-content", "utf8");

  const listRes = await fetch(`${base}/api/files?path=${q(dir)}`);
  assert.equal(listRes.status, 200);
  const listJson = await listRes.json();
  assert.deepEqual(
    listJson.entries.map((e) => e.name).sort(),
    ["report.txt", "report.txt "],
  );

  const statRes = await fetch(`${base}/api/file/stat?path=${q(spaced)}`);
  assert.equal(statRes.status, 200);
  const statJson = await statRes.json();
  assert.equal(statJson.path, fs.realpathSync(spaced));
  assert.equal(statJson.size, Buffer.byteLength("spaced-content"));
  assert.equal(statJson.dir, false);

  const readRes = await fetch(`${base}/api/file?path=${q(statJson.path)}`);
  assert.equal(readRes.status, 200);
  assert.equal(await readRes.text(), "spaced-content");
  const mtime = readRes.headers.get("x-mtime");
  assert.ok(Number(mtime) > 0, "GET /api/file must return x-mtime");

  const saveRes = await fetch(`${base}/api/file/save?path=${q(statJson.path)}&mtime=${q(mtime)}`, {
    method: "POST",
    body: "updated-spaced-content",
  });
  assert.equal(saveRes.status, 200);
  assert.equal(fs.readFileSync(spaced, "utf8"), "updated-spaced-content");
  assert.equal(fs.readFileSync(plain, "utf8"), "plain-content");
});

test("#9 13 MiB 文本文档可通过 /api/file/stat、流式 GET /api/file (含 x-mtime) 与 POST /api/file/save", async () => {
  const bigPath = path.join(W, "thirteen-mb.txt");
  const size = 13 * 1024 * 1024;
  const line = "0123456789abcdef".repeat(4); // 64 bytes
  const buf = Buffer.alloc(size);
  for (let off = 0; off < size; off += line.length) {
    buf.write(line, off, Math.min(line.length, size - off), "utf8");
  }
  fs.writeFileSync(bigPath, buf);

  const stRes = await fetch(`${base}/api/file/stat?path=${q(bigPath)}`);
  assert.equal(stRes.status, 200);
  const st = await stRes.json();
  assert.equal(st.size, size);
  assert.equal(st.kind, "text");

  const getRes = await fetch(`${base}/api/file?path=${q(st.path)}`);
  assert.equal(getRes.status, 200);
  const mtime = getRes.headers.get("x-mtime");
  assert.ok(Number(mtime) > 0, "13 MiB /api/file stream must expose x-mtime");
  const got = Buffer.from(await getRes.arrayBuffer());
  assert.equal(got.length, size);
  assert.equal(got.subarray(0, 64).toString("utf8"), line);

  const updated = Buffer.concat([Buffer.from("// edited header\n", "utf8"), buf.subarray(17)]);
  const saveRes = await fetch(`${base}/api/file/save?path=${q(st.path)}&mtime=${q(mtime)}`, {
    method: "POST",
    body: updated,
  });
  assert.equal(saveRes.status, 200);
  const savedJson = await saveRes.json();
  assert.equal(savedJson.ok, true);
  assert.equal(savedJson.size, size);
});

test("#32 POST /api/settings 切换官方登录与 API Key 接口后立即更新 PROVIDER 与 keyMode", async () => {
  const settingsFile = path.join(CFG.home, "ccapp-settings.json");
  const providersFile = path.join(CFG.home, "ccapp-providers.json");
  const prevSettingsRaw = fs.existsSync(settingsFile) ? fs.readFileSync(settingsFile, "utf8") : null;
  const prevProvidersRaw = fs.existsSync(providersFile) ? fs.readFileSync(providersFile, "utf8") : null;
  const prevId = PROVIDER.id;
  const prevCustom = PROVIDERS_CFG.providers["gemini-key"];
  try {
    PROVIDERS_CFG.providers["gemini-key"] = { ...(prevCustom || {}), apiKey: "test-key-123" };

    let r = await fetch(`${base}/api/settings`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ provider: "gemini-key" }),
    });
    assert.equal(r.status, 200);
    let j = await r.json();
    assert.equal(j.provider, "gemini-key");
    assert.equal(PROVIDER.id, "gemini-key");
    assert.equal(!!PROVIDER.login, false);

    r = await fetch(`${base}/api/settings`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ provider: "antigravity" }),
    });
    assert.equal(r.status, 200);
    j = await r.json();
    assert.equal(j.provider, "antigravity");
    assert.equal(PROVIDER.id, "antigravity");
    assert.equal(!!PROVIDER.login, true);
  } finally {
    if (prevCustom === undefined) delete PROVIDERS_CFG.providers["gemini-key"];
    else PROVIDERS_CFG.providers["gemini-key"] = prevCustom;
    await fetch(`${base}/api/settings`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ provider: prevId || "antigravity" }),
    });
    if (prevSettingsRaw === null) fs.rmSync(settingsFile, { force: true });
    else fs.writeFileSync(settingsFile, prevSettingsRaw);
    if (prevProvidersRaw === null) fs.rmSync(providersFile, { force: true });
    else fs.writeFileSync(providersFile, prevProvidersRaw);
  }
});

function createViewerBridgeHarness(initialPrefs = {}, statFn = null, confirmFn = () => true) {
  const shimSrc = fs.readFileSync(new URL("../../android/assets/native-surface/surface-shim.js", import.meta.url), "utf8");
  const viewer16 = fs.readFileSync(new URL("../web/app/16-viewer-git.js", import.meta.url), "utf8");
  const viewer17 = fs.readFileSync(new URL("../web/app/17-office.js", import.meta.url), "utf8");
  const tailJs = fs.readFileSync(new URL("../../android/assets/native-surface/surface-bridge-tail.js", import.meta.url), "utf8");

  const sent = [];
  const elems = new Map();
  function makeEl(id) {
    if (elems.has(id)) return elems.get(id);
    const classes = new Set((id === "viewer" || id === "lightbox") ? ["hidden"] : []);
    const listeners = new Map();
    const el = {
      id,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      dataset: {},
      style: { setProperty() {} },
      classList: {
        add(c) { classes.add(c); },
        remove(c) { classes.delete(c); },
        toggle(c, on) { if (on) classes.add(c); else classes.delete(c); },
        contains(c) { return classes.has(c); },
      },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch(type, ev = {}) {
        for (const fn of (listeners.get(type) || [])) fn({ target: el, preventDefault() {}, stopImmediatePropagation() {}, ...ev });
      },
      querySelector(sel) {
        if (sel === "textarea" && id === "vw-body") return makeEl("vw-text");
        return makeEl(`${id}:${sel}`);
      },
      querySelectorAll() { return []; },
      setAttribute() {},
      removeAttribute() {},
      appendChild() {},
      replaceChildren() {},
      remove() {},
      focus() {},
      closest() { return null; },
      scrollIntoView() {},
      clientHeight: 200,
      scrollHeight: 200,
      scrollTop: 0,
      get parentElement() { return makeEl(`${id}:parent`); },
      children: [],
    };
    elems.set(id, el);
    return el;
  }

  let portOnMessage = null;
  const fakePort = {
    start() {},
    postMessage(raw) { sent.push(JSON.parse(raw)); },
    set onmessage(fn) { portOnMessage = fn; },
    get onmessage() { return portOnMessage; },
  };
  const winListeners = new Map();
  const sandbox = {
    console, URL, URLSearchParams, Headers, Request, Response, Blob, TextEncoder, TextDecoder,
    DOMException, EventTarget, Uint8Array, ArrayBuffer, Set, Map, Promise, Date, Math, JSON,
    setTimeout, clearTimeout, setInterval, clearInterval, requestAnimationFrame: (fn) => setTimeout(fn, 0), cancelAnimationFrame: clearTimeout,
    btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("latin1"),
    location: { href: "https://test.surface.hachimia.invalid/surface.html", origin: "https://test.surface.hachimia.invalid" },
    document: {
      hidden: false,
      documentElement: { classList: { add() {}, remove() {} }, style: { setProperty() {} } },
      addEventListener() {},
      createElement: () => makeEl("dyn"),
      createDocumentFragment: () => makeEl("frag"),
      querySelectorAll() { return []; },
    },
    addEventListener(type, fn) { winListeners.set(type, fn); },
    fetch: async () => new Response("original-text", { status: 200 }),
    MutationObserver: class { observe() {} disconnect() {} },
    ResizeObserver: class { observe() {} disconnect() {} },
    getComputedStyle: () => ({ lineHeight: "20px", paddingTop: "8px", font: "13px monospace", paddingLeft: "8px", paddingRight: "8px" }),
    __CC_SURFACE_BOOT: { mode: "viewer", page: "/w/init.txt", prefs: initialPrefs, insets: { top: 0, bottom: 0, left: 0, right: 0 } },
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(shimSrc, sandbox, { filename: "surface-shim.js" });
  winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
  sent.length = 0; // discard ready

  const appWrap = `(() => {
    const $ = (id) => globalThis.__hEl(id);
    const t = (s) => String(s);
    const tk = (s) => String(s);
    const esc = (s) => String(s ?? "");
    const toast = () => {};
    const confirm = (msg) => globalThis.__hConfirm(msg);
    const fmtSize = (n) => String(n);
    const fileUrl = (p) => "/api/file?path=" + encodeURIComponent(p);
    const dropReq = () => {};
    const stopPaneMedia = () => {};
    const MO = { cancel() {}, hide() {}, paneOut() { return ""; } };
    let fsViewerChanged = () => {};
    const fsViewerOrigin = () => null;
    const shareIco = () => "";
    const copyBtn = () => "";
    const ico = () => "";
    const extOf = (p) => { const d = String(p).lastIndexOf("."); return d > 0 ? String(p).slice(d + 1).toLowerCase() : ""; };
    const isPreviewable = () => false;
    const vwSaveBtn = () => "";
    const OV = { closeAll() {}, back() { return false; } };
    const PAGES = {}, SUBNAVS = {}, PJ = {}, SC = {}, sess = { mode: "list", sel: new Set() };
    const view = {}, srv = {}, uiGet = () => "";
    const refreshStatus = async () => {}, uiSync = async () => {}, loadFonts = async () => {};
    const loadSettings = async () => {}, loadProjects = async () => {}, loadSched = async () => {};
    const closeLightbox = () => {}, enterSetCat = () => {}, paintSetCats = () => {}, paintTitle = () => {};
    const pausePageReads = () => {}, resumePageReads = () => {}, pauseSetReads = () => {}, refreshSettings = () => {};
    const pagesNarrow = () => false, pjById = () => null, renderSessions = () => {}, loadSessions = async () => {};
    const loadTrash = async () => {}, loadCaps = async () => {}, loadExt = async () => {};
    const loadHelp = async () => {}, loadChangelog = async () => {}, loadBookmarks = async () => {};
    const loadQuota = async () => {}, loadUsage = async () => {}, loadEnergy = async () => {}, loadAcctCard = async () => {};
    const renderProjects = () => {}, renderSched = () => {}, schedPollSet = () => {}, refreshQuota = () => {};
    let setOpen = false, setCatOpen = null, setCatShown = "-", setBaseRead = null, curPage = null, pageSub = "", pageTitleOv = "";
    let api = async (u) => {
      if (String(u).startsWith("/api/file/stat")) {
        const p = decodeURIComponent(String(u).slice("/api/file/stat?path=".length));
        return globalThis.__hStat ? globalThis.__hStat(p) : { dir: false, kind: "text", path: "/w/init.txt", size: 10, readonly: false };
      }
      return {};
    };
    const indexedDB = { open() { return { set onerror(fn) { fn(); } }; } };
${viewer16}
${viewer17}
${tailJs}
    globalThis.__hApi = { VW, draftSave, draftClear, vwRenderActs, __sfFlushDraft, closeViewer, openViewer: __sfOrigOpenViewer };
  })();`;
  sandbox.__hEl = makeEl;
  sandbox.__hStat = statFn;
  sandbox.__hConfirm = confirmFn;
  vm.runInContext(appWrap, sandbox, { filename: "assembled-viewer.js" });
  return { sandbox, sent, makeEl, deliverToWeb: (obj) => portOnMessage({ data: JSON.stringify(obj) }) };
}

test("RT-B03 #vw-close 点击与硬件返回关闭脏查看器时同步立即上报 viewer_dirty(false)", async () => {
  const { sandbox, sent, makeEl, deliverToWeb } = createViewerBridgeHarness();
  const h = sandbox.__hApi;
  h.VW.path = "/w/dirty.txt";
  h.VW.dirty = true;
  makeEl("viewer").classList.remove("hidden");
  h.vwRenderActs([]);
  assert.ok(sent.some((m) => m.t === "viewer_dirty" && m.dirty === true && m.path === "/w/dirty.txt"));

  sent.length = 0;
  makeEl("vw-close").dispatch("click");
  assert.equal(h.VW.dirty, false);
  assert.deepEqual(
    sent.filter((m) => m.t === "viewer_dirty"),
    [{ t: "viewer_dirty", dirty: false, path: "" }],
    "#vw-close click must emit viewer_dirty(false) synchronously before 170ms MO.hide",
  );

  // Re-open dirty and test hardware back (__ccSurfaceCtrl back)
  h.VW.path = "/w/dirty2.txt";
  h.VW.dirty = true;
  h.VW.closing = false;
  makeEl("viewer").classList.remove("hidden");
  h.vwRenderActs([]);
  sent.length = 0;
  deliverToWeb({ t: "back", id: 99 });
  assert.equal(h.VW.dirty, false);
  assert.deepEqual(
    sent.filter((m) => m.t === "viewer_dirty"),
    [{ t: "viewer_dirty", dirty: false, path: "" }],
    "hardware back must emit viewer_dirty(false) synchronously",
  );
});

test("RT-B08 1 MiB 多引号文本 JSON > 1.5 MiB 时清除旧草稿；navigate 水合草稿无 pref_set 回环", async () => {
  const oldDraft = JSON.stringify({ at: 1000, text: "old-v1" });
  const { sandbox, sent, makeEl, deliverToWeb } = createViewerBridgeHarness({
    "cc.draft:/w/big.json": oldDraft,
  });
  const h = sandbox.__hApi;
  h.VW.path = "/w/big.json";
  h.VW.dirty = true;
  makeEl("vw-body");
  makeEl("vw-text").value = '"'.repeat(1024 * 1024); // 1 MiB quotes -> JSON.stringify > 2 MiB (> 1536 KiB)

  // 1) __sfFlushDraft clears stale localStorage draft and emits pref_del
  sent.length = 0;
  h.__sfFlushDraft();
  assert.equal(sandbox.localStorage.getItem("cc.draft:/w/big.json"), null,
    "oversized JSON draft must remove stale v1 from localStorage");
  assert.ok(sent.some((m) => m.t === "pref_del" && m.k === "cc.draft:/w/big.json"),
    "oversized JSON draft must emit pref_del to clear native draft");

  // 2) 16-viewer-git.js draftSave fallback also clears stale v1 when JSON > 1536 KiB
  sandbox.localStorage.setItem("cc.draft:/w/big.json", oldDraft);
  sent.length = 0;
  h.draftSave();
  await new Promise((r) => setTimeout(r, 860));
  assert.equal(sandbox.localStorage.getItem("cc.draft:/w/big.json"), null,
    "draftSave fallback must remove stale v1 when serialized JSON > 1536 KiB");
  assert.ok(sent.some((m) => m.t === "pref_del" && m.k === "cc.draft:/w/big.json"));
  h.VW.dirty = false;

  // 3) navigate with different msg.draft hydrates localStorage without pref_set echo
  sent.length = 0;
  const otherDraft = JSON.stringify({ at: 2000, text: "from-native" });
  deliverToWeb({ t: "navigate", page: "/w/other.txt", sub: "0", cat: "", draft: otherDraft });
  assert.equal(sandbox.localStorage.getItem("cc.draft:/w/other.txt"), otherDraft,
    "navigate must hydrate msg.draft for target file");
  assert.equal(sent.some((m) => m.t === "pref_set"), false,
    "navigate draft hydration must not echo pref_set back to native");

  // 4) navigate with identical msg.draft emits zero pref_set echo
  deliverToWeb({ t: "navigate", page: "/w/other.txt", sub: "0", cat: "", draft: otherDraft });
  assert.equal(sent.some((m) => m.t === "pref_set"), false);
  await new Promise((r) => setTimeout(r, 30));
});

test("R2B-01 & R2B-11 realpath alias 恢复草稿、navigate 覆盖旧 ls 与无草稿清除残留", async () => {
  const staleV1 = JSON.stringify({ at: 100, text: "stale-ls-v1" });
  const freshV2 = JSON.stringify({ at: 5000, text: "fresh-native-v2" });
  const sdDraft = JSON.stringify({ at: 3000, text: "sdcard-realpath-draft" });
  let confirmCalls = 0;
  const { sandbox, sent, deliverToWeb } = createViewerBridgeHarness(
    { "cc.draft:/w/c.txt": staleV1 },
    (p) => ({
      dir: false,
      kind: "text",
      path: p.replace(/^\/sdcard(?=\/)/, "/storage/emulated/0"),
      size: 10,
      readonly: false,
    }),
    () => { confirmCalls++; return true; },
  );
  await new Promise((r) => setTimeout(r, 30));
  sent.length = 0;

  // 1) R2B-11: navigate with msg.draft overrides stale in-memory ls without pref_set echo
  deliverToWeb({ t: "navigate", page: "/w/c.txt", sub: "0", cat: "", draft: freshV2 });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(sandbox.__hApi.VW.text, "fresh-native-v2",
    "R2B-11 newer msg.draft must override stale ls entry");
  assert.equal(sent.some((m) => m.t === "pref_set"), false,
    "R2B-11 hydrating msg.draft over stale ls must not echo pref_set");

  // 2) R2B-01: navigate /sdcard/... -> /api/file/stat realpath /storage/emulated/0/... restores draft
  sent.length = 0;
  deliverToWeb({ t: "navigate", page: "/sdcard/hachimia/notes.md", sub: "0", cat: "", draft: sdDraft });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(sandbox.__hApi.VW.text, "sdcard-realpath-draft",
    "R2B-01 __sfEnterViewer must map /sdcard draft to /storage/emulated/0 realpath");
  assert.ok(confirmCalls >= 2, "R2B-01 draft recovery prompt triggered");
  assert.equal(sent.some((m) => m.t === "pref_set"), false);

  // 3) R2B-11: navigate without msg.draft clears __sfHydratedDrafts[dk] so no stale hydrated draft remains
  sandbox.__hApi.VW.dirty = false;
  deliverToWeb({ t: "navigate", page: "/w/nodraft.txt", sub: "0", cat: "", draft: freshV2 });
  assert.equal(sandbox.localStorage.getItem("cc.draft:/w/nodraft.txt"), freshV2,
    "R2B-11 navigate with msg.draft hydrates __sfHydratedDrafts");
  deliverToWeb({ t: "navigate", page: "/w/nodraft.txt", sub: "0", cat: "" });
  assert.equal(sandbox.localStorage.getItem("cc.draft:/w/nodraft.txt"), null,
    "R2B-11 navigate without msg.draft clears __sfHydratedDrafts[dk]");
  await new Promise((r) => setTimeout(r, 30));
});

test("R2B-05 i18n.js setLang 在 native-surface 等待 pref_ack 后重载，普通浏览器同步重载", async () => {
  const shimSrc = fs.readFileSync(new URL("../../android/assets/native-surface/surface-shim.js", import.meta.url), "utf8");
  const langsSrc = fs.readFileSync(new URL("../web/langs.js", import.meta.url), "utf8");
  const i18nSrc = fs.readFileSync(new URL("../web/i18n.js", import.meta.url), "utf8");

  // 1) Native-surface mode: waits for pref_ack before location.reload()
  const sent = [];
  let portOnMsg = null;
  let reloadCalls = 0;
  const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
  const winListeners = new Map();
  const sBox = {
    console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Map, Set, Promise,
    setTimeout, clearTimeout,
    btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("latin1"),
    navigator: { languages: ["zh-CN"], language: "zh-CN" },
    location: { href: "https://test.surface.hachimia.invalid/surface.html", origin: "https://test.surface.hachimia.invalid", pathname: "/surface.html", search: "", hash: "", reload() { reloadCalls++; } },
    history: { replaceState() {} },
    alert(m) { throw new Error("unexpected alert: " + m); },
    document: { readyState: "complete", documentElement: { lang: "", dir: "ltr", style: { setProperty() {} } }, write() {}, getElementById: () => null, addEventListener() {} },
    addEventListener(t, fn) { winListeners.set(t, fn); },
    fetch: async () => new Response("", { status: 200 }),
    __CC_SURFACE_BOOT: { mode: "settings", prefs: { "ccapp.lang": "fr" }, insets: {} },
  };
  sBox.window = sBox;
  vm.createContext(sBox);
  vm.runInContext(shimSrc, sBox, { filename: "surface-shim.js" });
  winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
  vm.runInContext(langsSrc, sBox, { filename: "langs.js" });
  vm.runInContext(i18nSrc, sBox, { filename: "i18n.js" });
  sent.length = 0;

  sBox.I18N.setLang("auto");
  assert.equal(reloadCalls, 0, "R2B-05 reload must wait for pref_ack");
  const prefSet = sent.find((m) => m.t === "pref_set" && m.k === "ccapp.lang" && m.v === "auto");
  assert.ok(prefSet && prefSet.ackId > 0, "R2B-05 pref_set for ccapp.lang includes ackId");
  portOnMsg({ data: JSON.stringify({ t: "pref_ack", id: prefSet.ackId, k: "ccapp.lang" }) });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(reloadCalls, 1, "R2B-05 reload fires immediately after pref_ack arrives");

  // 2) Normal browser mode (no __ccSurfaceAwaitPref): reloads synchronously
  let browserReloads = 0;
  const lsMap = new Map([["ccapp.lang", "fr"]]);
  const bBox = {
    console, URL, URLSearchParams,
    navigator: { languages: ["zh-CN"], language: "zh-CN" },
    location: { pathname: "/", search: "", hash: "", reload() { browserReloads++; } },
    history: { replaceState() {} },
    localStorage: { getItem: (k) => lsMap.get(k) ?? null, setItem: (k, v) => lsMap.set(k, String(v)) },
    alert(m) { throw new Error("unexpected alert: " + m); },
    document: { readyState: "complete", documentElement: { lang: "", dir: "ltr" }, write() {}, getElementById: () => null, addEventListener() {} },
  };
  bBox.window = bBox;
  vm.createContext(bBox);
  vm.runInContext(langsSrc, bBox, { filename: "langs.js" });
  vm.runInContext(i18nSrc, bBox, { filename: "i18n.js" });
  bBox.I18N.setLang("en");
  assert.equal(browserReloads, 1, "R2B-05 normal browser mode keeps synchronous reload");
});

test("R2B-05 连续快速两次切换语言时，旧 pref_ack 不得抢先触发 location.reload()", async () => {
  const shimSrc = fs.readFileSync(new URL("../../android/assets/native-surface/surface-shim.js", import.meta.url), "utf8");
  const langsSrc = fs.readFileSync(new URL("../web/langs.js", import.meta.url), "utf8");
  const i18nSrc = fs.readFileSync(new URL("../web/i18n.js", import.meta.url), "utf8");

  const sent = [];
  let portOnMsg = null;
  let reloadCalls = 0;
  const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
  const winListeners = new Map();
  const sBox = {
    console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Map, Set, Promise,
    setTimeout, clearTimeout,
    btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("latin1"),
    navigator: { languages: ["zh-CN"], language: "zh-CN" },
    location: { href: "https://test.surface.hachimia.invalid/surface.html", origin: "https://test.surface.hachimia.invalid", pathname: "/surface.html", search: "", hash: "", reload() { reloadCalls++; } },
    history: { replaceState() {} },
    alert(m) { throw new Error("unexpected alert: " + m); },
    document: { readyState: "complete", documentElement: { lang: "", dir: "ltr", style: { setProperty() {} } }, write() {}, getElementById: () => null, addEventListener() {} },
    addEventListener(t, fn) { winListeners.set(t, fn); },
    fetch: async () => new Response("", { status: 200 }),
    __CC_SURFACE_BOOT: { mode: "settings", prefs: { "ccapp.lang": "zh" }, insets: {} },
  };
  sBox.window = sBox;
  vm.createContext(sBox);
  vm.runInContext(shimSrc, sBox, { filename: "surface-shim.js" });
  winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
  vm.runInContext(langsSrc, sBox, { filename: "langs.js" });
  vm.runInContext(i18nSrc, sBox, { filename: "i18n.js" });
  sent.length = 0;

  sBox.I18N.setLang("en");
  const p1 = sent.find((m) => m.t === "pref_set" && m.v === "en");
  sBox.I18N.setLang("ja");
  const p2 = sent.find((m) => m.t === "pref_set" && m.v === "ja");
  assert.ok(p1 && p2 && p2.ackId > p1.ackId);

  portOnMsg({ data: JSON.stringify({ t: "pref_ack", id: p1.ackId, k: "ccapp.lang" }) });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(reloadCalls, 0, "R2B-05 stale pref_ack(1) must NOT trigger reload before pref_ack(2)");

  portOnMsg({ data: JSON.stringify({ t: "pref_ack", id: p2.ackId, k: "ccapp.lang" }) });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(reloadCalls, 1, "R2B-05 reload fires once after latest pref_ack(2)");
});

test("R2B-01 & R2B-11 无草稿 navigate 必须清除旧内存 ls 残留与已删除 /sdcard 别名草稿", async () => {
  // 1) Boot /sdcard/note.txt with injected alias drafts -> discard -> navigate back without draft
  const oldAliasDraft = JSON.stringify({ at: 100, text: "OLD_DELETED_DRAFT" });
  const hAlias = createViewerBridgeHarness(
    {
      "cc.draft:/sdcard/note.txt": oldAliasDraft,
      "cc.draft:/storage/emulated/0/note.txt": oldAliasDraft,
    },
    (p) => ({
      dir: false,
      kind: "text",
      path: p.startsWith("/sdcard/") ? "/storage/emulated/0/" + p.slice(8) : p,
      size: 10,
      readonly: false,
    }),
    () => true,
  );
  await new Promise((r) => setTimeout(r, 20));
  hAlias.sandbox.__hApi.VW.path = "/storage/emulated/0/note.txt";
  hAlias.sandbox.__hApi.VW.dirty = false;
  hAlias.sandbox.__hApi.draftClear();
  hAlias.deliverToWeb({ t: "navigate", page: "/sdcard/note.txt", sub: "0", cat: "" });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(hAlias.sandbox.localStorage.getItem("cc.draft:/storage/emulated/0/note.txt"), null,
    "R2B-01+11 discarded /sdcard alias draft must NOT resurrect from ls store on no-draft navigate");

  // 2) Edited /w/evicted.txt written to ls store -> native evicts -> navigate without msg.draft must not read stale ls store
  const evictedDraft = JSON.stringify({ at: 200, text: "EVICTED_STALE_EDIT" });
  const hEvict = createViewerBridgeHarness({}, (p) => ({ dir: false, kind: "text", path: p, size: 10, readonly: false }), () => true);
  await new Promise((r) => setTimeout(r, 20));
  hEvict.sandbox.localStorage.setItem("cc.draft:/w/evicted.txt", evictedDraft);
  hEvict.deliverToWeb({ t: "navigate", page: "/w/other.txt", sub: "0", cat: "" });
  await new Promise((r) => setTimeout(r, 20));
  hEvict.deliverToWeb({ t: "navigate", page: "/w/evicted.txt", sub: "0", cat: "" });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(hEvict.sandbox.localStorage.getItem("cc.draft:/w/evicted.txt"), null,
    "R2B-11 no-draft navigate must not fall back to stale ls store draft after native eviction");
});

test("Warm standby + earlyHandshake inbox + prefs_sync zero-echo + PAGE/SETTINGS resume", async () => {
  const shimSrc = fs.readFileSync(new URL("../../android/assets/native-surface/surface-shim.js", import.meta.url), "utf8");
  const tailJs = fs.readFileSync(new URL("../../android/assets/native-surface/surface-bridge-tail.js", import.meta.url), "utf8");

  // 1) earlyHandshake triggers /__surface_ready, buffers pre-controller messages in inbox, and prefs_sync suppresses set/del echo
  {
    const fetched = [], sent = [];
    let portOnMsg = null;
    const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
    const winListeners = new Map();
    const box = {
      console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Set, Map, Promise,
      setTimeout, clearTimeout,
      btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("latin1"),
      location: { href: "https://early.surface.hachimia.invalid/surface.html", origin: "https://early.surface.hachimia.invalid" },
      document: { documentElement: { style: { setProperty() {} } } },
      addEventListener(t, fn) { winListeners.set(t, fn); },
      fetch: async (url) => { fetched.push(String(url)); return new Response(null, { status: 204 }); },
      __CC_SURFACE_BOOT: {
        mode: "page",
        earlyHandshake: true,
        prefs: { "cc.profile": '{"name":"Old"}', "cc.qbWarn": "1" },
        insets: { top: 0, bottom: 0, left: 0, right: 0 },
      },
    };
    box.window = box;
    vm.createContext(box);
    vm.runInContext(shimSrc, box, { filename: "surface-shim.js" });
    assert.deepEqual(fetched, ["/__surface_ready"], "earlyHandshake fires /__surface_ready immediately");

    winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
    assert.ok(sent.some((m) => m.t === "ready"), "port handshake posts ready");
    sent.length = 0;

    // Messages arriving before app.js registers __ccSurfaceCtrl must be queued in inbox, not dropped
    const received = [];
    portOnMsg({ data: JSON.stringify({ t: "live_state", state: { runs: [{ id: "r1" }] } }) });
    portOnMsg({ data: JSON.stringify({ t: "navigate", page: "usage", sub: "", cat: "" }) });
    box.__ccSurfaceCtrl = { onMessage(m) { received.push(m.t); } };
    box.__ccSurfaceCtrlReady();
    assert.deepEqual(received, ["live_state", "navigate"], "inbox drains queued controller messages in FIFO order");
    assert.ok(sent.some((m) => m.t === "ctrl_ready"), "__ccSurfaceCtrlReady emits ctrl_ready");

    // prefs_sync updates existing key and deletes omitted key with ZERO echo
    sent.length = 0;
    portOnMsg({ data: JSON.stringify({ t: "prefs_sync", prefs: { "cc.profile": '{"name":"New"}' } }) });
    assert.equal(box.localStorage.getItem("cc.profile"), '{"name":"New"}');
    assert.equal(box.localStorage.getItem("cc.qbWarn"), null);
    assert.equal(sent.length, 0, "prefs_sync setItem & removeItem must emit zero pref_set/pref_del echo");
  }

  // 2) PAGE & SETTINGS standby/resume lifecycle via real surface-bridge-tail.js
  function runModeHarness(mode, initialPage, initialCat) {
    const sent = [], events = [];
    const elems = new Map();
    function makeEl(id) {
      if (elems.has(id)) return elems.get(id);
      const classes = new Set((id === "pages" || id === "set-ov" || id === "lightbox") ? ["hidden"] : []);
      const el = {
        id, textContent: "", innerHTML: "", title: "", scrollTop: 42, dataset: {},
        style: { setProperty() {} },
        classList: {
          add(c) { classes.add(c); }, remove(c) { classes.delete(c); },
          toggle(c, on) { if (on) classes.add(c); else classes.delete(c); },
          contains(c) { return classes.has(c); },
        },
        addEventListener() {}, querySelector() { return null; }, querySelectorAll() { return []; },
        setAttribute() {}, scrollIntoView() { events.push("scroll:" + id); }, click() { events.push("click:" + id); },
      };
      elems.set(id, el);
      return el;
    }
    let portOnMsg = null;
    const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
    const winListeners = new Map();
    const tabUsage = makeEl("tab-usage"), tabBm = makeEl("tab-bookmarks");
    const box = {
      console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Set, Map, Promise,
      setTimeout, clearTimeout,
      btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("latin1"),
      location: { href: "https://warm.surface.hachimia.invalid/surface.html", origin: "https://warm.surface.hachimia.invalid" },
      document: {
        hidden: false,
        documentElement: { classList: { add() {}, remove() {} }, style: { setProperty() {} } },
        addEventListener() {},
        querySelectorAll(sel) { return sel.includes(".tab-pane") ? [tabUsage, tabBm] : []; },
      },
      addEventListener(t, fn) { winListeners.set(t, fn); },
      fetch: async () => new Response("{}", { status: 200 }),
      MutationObserver: class { observe() {} disconnect() {} },
      __CC_SURFACE_BOOT: { mode, page: initialPage, cat: initialCat, sessionId: "s1", cwd: "/w1", prefs: {}, insets: {} },
    };
    box.window = box;
    vm.createContext(box);
    vm.runInContext(shimSrc, box, { filename: "surface-shim.js" });
    winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
    const appWrap = `(() => {
      const $ = (id) => globalThis.__el(id);
      const t = (s) => String(s), esc = (s) => String(s ?? ""), toast = () => {}, confirm = () => true;
      const MO = { cancel() {} };
      const OV = { closeAll() { globalThis.__ev.push("ov-close"); }, back() { return false; } };
      const PAGES = { bookmarks: 1, usage: 1, sessions: 1, projects: 1, sched: 1 }, SUBNAVS = {};
      const PJ = { cur: null, detail: null }, SC = { cur: null, detail: null }, sess = { mode: "trash", sel: new Set(["x"]) };
      const view = { sessionId: "", cwd: "" }, srv = {}, uiGet = () => "";
      let openViewer = async () => {}, closeViewer = () => {}, fsViewerChanged = () => {};
      const refreshStatus = async () => {}, uiSync = async () => {}, loadFonts = async () => {};
      const loadSettings = async () => {}, loadProjects = async () => {}, loadSched = async () => {};
      const closeLightbox = () => {}, enterSetCat = () => {}, paintSetCats = () => { globalThis.__ev.push("paintSetCats:" + setCatOpen); };
      const paintProf = () => { globalThis.__ev.push("paintProf"); };
      const paintTitle = () => { $("app-title").textContent = curPage || ""; };
      const pausePageReads = (p, l) => { globalThis.__ev.push("pausePage:" + p + ":" + l); };
      const resumePageReads = () => {}, pauseSetReads = () => { globalThis.__ev.push("pauseSet"); };
      const refreshSettings = () => Promise.resolve();
      const pagesNarrow = () => false, pjById = () => null;
      const renderSessions = () => {}, loadSessions = async () => {}, loadTrash = async () => {};
      const loadCaps = async () => {}, loadExt = async () => {}, loadHelp = async () => {}, loadChangelog = async () => {};
      const loadBookmarks = async () => { globalThis.__ev.push("loadBookmarks"); };
      const loadQuota = async () => { globalThis.__ev.push("loadQuota"); }, loadUsage = async () => {}, loadEnergy = async () => {}, loadAcctCard = async () => {};
      const renderProjects = () => {}, renderSched = () => {}, schedPollSet = () => {}, refreshQuota = () => {};
      let setOpen = false, setCatOpen = null, setCatShown = "-", setBaseRead = Promise.resolve(), curPage = null, pageSub = "", pageTitleOv = "";
      const api = async () => ({});
${tailJs}
      globalThis.__state = () => ({ curPage, setOpen, setCatOpen, view, sessMode: sess.mode, sessSelSize: sess.sel.size });
    })();`;
    box.__el = makeEl;
    box.__ev = events;
    vm.runInContext(appWrap, box, { filename: "warm-surface.js" });
    return { box, sent, events, makeEl, deliver: (m) => portOnMsg({ data: JSON.stringify(m) }) };
  }

  // Mode.PAGE warm standby -> resume -> back without duplicate close
  const pageH = runModeHarness("page", "bookmarks", "");
  assert.equal(pageH.box.__state().curPage, "bookmarks");
  pageH.sent.length = 0; pageH.events.length = 0;
  pageH.deliver({ t: "standby" });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(pageH.box.__state().curPage, null, "PAGE standby clears curPage");
  assert.ok(pageH.makeEl("pages").classList.contains("hidden"), "PAGE standby hides #pages");
  assert.ok(pageH.events.includes("pausePage:bookmarks:true"), "PAGE standby pauses page reads");
  assert.equal(pageH.sent.filter((m) => m.t === "action" && m.act === "close").length, 0,
    "PAGE standby must NOT echo action(close) back to native");

  pageH.deliver({ t: "navigate", page: "sessions", sub: "", cat: "", sessionId: "s2", cwd: "/w2", resumed: true });
  await new Promise((r) => setTimeout(r, 10));
  const ps = pageH.box.__state();
  assert.equal(ps.curPage, "sessions");
  assert.equal(ps.view.sessionId, "s2", "resumed navigate updates view.sessionId");
  assert.equal(ps.view.cwd, "/w2", "resumed navigate updates view.cwd");
  assert.equal(ps.sessMode, "list", "resumed sessions navigate resets trash mode to list");
  assert.equal(ps.sessSelSize, 0, "resumed sessions navigate clears selection");
  assert.ok(!pageH.makeEl("pages").classList.contains("hidden"), "PAGE resume shows #pages");

  // Back on root page sends back_res(handled=false) without duplicate action(close)
  pageH.sent.length = 0;
  pageH.deliver({ t: "back", id: 7 });
  await new Promise((r) => setTimeout(r, 10));
  assert.ok(pageH.sent.some((m) => m.t === "back_res" && m.id === 7 && m.handled === false));
  assert.equal(pageH.sent.filter((m) => m.t === "action" && m.act === "close").length, 0,
    "back_res(handled=false) suppresses redundant action(close)");

  // Mode.SETTINGS warm standby -> resume with triggerIssue
  const setH = runModeHarness("settings", "", "general");
  assert.equal(setH.box.__state().setOpen, true);
  setH.sent.length = 0; setH.events.length = 0;
  setH.deliver({ t: "standby" });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(setH.box.__state().setOpen, false);
  assert.equal(setH.box.__state().setCatOpen, null, "SETTINGS standby resets setCatOpen");
  assert.equal(setH.makeEl("tab-settings").scrollTop, 0, "SETTINGS standby resets scrollTop");
  assert.ok(setH.events.includes("pauseSet"), "SETTINGS standby pauses settings polling");
  assert.equal(setH.sent.filter((m) => m.t === "action" && m.act === "close").length, 0,
    "SETTINGS standby must NOT echo action(close)");

  setH.events.length = 0;
  setH.deliver({ t: "navigate", page: "", sub: "", cat: "trouble", triggerIssue: true, resumed: true });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(setH.box.__state().setOpen, true);
  assert.equal(setH.box.__state().setCatOpen, "trouble");
  assert.ok(setH.events.includes("paintProf"), "SETTINGS resume refreshes profile fields");
  assert.ok(setH.events.includes("click:btn-issue"), "SETTINGS resume supports triggerIssue without WebView recreate");
});

test("Regression: bootSeq handshake, font fetch stream bypass, last-font clear, __sfRedirecting leak, UIS.d sync & hidden warm resume", async () => {
  const shimSrc = fs.readFileSync(new URL("../../android/assets/native-surface/surface-shim.js", import.meta.url), "utf8");
  const tailJs = fs.readFileSync(new URL("../../android/assets/native-surface/surface-bridge-tail.js", import.meta.url), "utf8");
  const themeSrc = fs.readFileSync(new URL("../../gateway/web/theme.js", import.meta.url), "utf8");

  // 1) bootSeq tags /__surface_ready?seq=3, GET /api/fonts/file/<id> bypasses port, and ufonts=[] clears deleted font
  {
    const nativeFetches = [], sent = [];
    let portOnMsg = null;
    const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
    const winListeners = new Map();
    const headChildren = [];
    const styleEls = new Map();
    const box = {
      console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Set, Map, Promise,
      setTimeout, clearTimeout,
      btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("latin1"),
      CSS: { supports: () => true },
      location: { href: "https://seq.surface.hachimia.invalid/surface.html", origin: "https://seq.surface.hachimia.invalid", hash: "" },
      document: {
        documentElement: { dataset: {}, style: { setProperty() {} } },
        head: { appendChild(el) { headChildren.push(el); if (el.id) styleEls.set(el.id, el); } },
        getElementById: (id) => styleEls.get(id) || null,
        createElement: () => ({ id: "", textContent: "" }),
        querySelector: () => null,
        querySelectorAll: () => [],
        addEventListener() {},
      },
      addEventListener(t, fn) { winListeners.set(t, fn); },
      fetch: async (url) => { nativeFetches.push(String(url)); return new Response(new Uint8Array([0, 1, 0, 0]), { status: 200 }); },
      __CC_SURFACE_BOOT: {
        mode: "page",
        earlyHandshake: true,
        bootSeq: 3,
        sysDark: true,
        prefs: {
          "ccapp.theme": "ss-dark",
          "ccapp.uifont": "u:0123456789ab",
          "ccapp.ufonts": '[{"id":"0123456789ab","name":"MyCJK","fmt":"ttf"}]',
        },
        insets: { top: 0, bottom: 0, left: 0, right: 0 },
      },
    };
    box.window = box;
    vm.createContext(box);
    vm.runInContext(shimSrc, box, { filename: "surface-shim.js" });
    vm.runInContext(themeSrc, box, { filename: "theme.js" });
    assert.deepEqual(nativeFetches, ["/__surface_ready?seq=3"], "earlyHandshake appends ?seq=<bootSeq>");

    winListeners.get("message")({ data: "hachimia-surface", ports: [fakePort] });
    sent.length = 0;

    // GET /api/fonts/file/<id> must go directly to nativeFetch, not Base64 WebMessagePort
    await box.fetch("/api/fonts/file/0123456789ab");
    assert.ok(nativeFetches.includes("/api/fonts/file/0123456789ab"), "GET /api/fonts/file/* streams via nativeFetch");
    assert.equal(sent.length, 0, "GET /api/fonts/file/* emits zero WebMessagePort api messages");

    // Verify custom font initially active in Theme.fonts and <style id="user-fonts">
    assert.equal(box.Theme.fonts.length, 1);
    assert.ok(styleEls.get("user-fonts").textContent.includes("0123456789ab"));

    // Deleting the last custom font sends ufonts="[]" and uifont="cc" -> clears Theme.fonts and @font-face with zero echo
    portOnMsg({ data: JSON.stringify({
      t: "theme", sysDark: true, themePref: "ss-dark", fs: "m", uifont: "cc", readfont: "serif", uiJson: "{}", ufonts: "[]",
    }) });
    assert.equal(box.Theme.fonts.length, 0, "theme ufonts=[] clears deleted last custom font from Theme.fonts");
    assert.equal(styleEls.get("user-fonts").textContent, "", "theme ufonts=[] removes stale @font-face CSS");
    assert.equal(sent.length, 0, "clearing last custom font emits zero echo back to native");
  }

  // 2) __sfRedirecting leak + UIS.d re-hydration + document.hidden warm resume race + wide-screen scroll/ghost cleanup
  function makeRichHarness(mode, initialPage, initialCat, initialUi = { accent: "#4285f4", staleKey: 1 }, bootOpts = {}) {
    const sent = [], events = [];
    const elems = new Map();
    const docListeners = new Map();
    const ghosts = [];
    const setMain = { scrollTop: 120 };
    const cmBox = { scrollIntoView() { events.push("scroll:cm-box"); } };
    let resolveBootSettings = null;
    const bootSettingsP = bootOpts.deferLoadSettings
      ? new Promise((r) => { resolveBootSettings = r; })
      : Promise.resolve();
    const apiCalls = [];
    let resolveUiGet = null;
    const uiGetP = bootOpts.deferUiGet
      ? new Promise((r) => { resolveUiGet = r; })
      : Promise.resolve(bootOpts.gatewayUi || {});
    function makeEl(id) {
      if (elems.has(id)) return elems.get(id);
      const classes = new Set((id === "pages" || id === "set-ov" || id === "lightbox") ? ["hidden"] : []);
      const el = {
        id, textContent: "", innerHTML: "", title: "", scrollTop: 77, dataset: {},
        style: { setProperty() {} },
        classList: {
          add(c) { classes.add(c); }, remove(c) { classes.delete(c); },
          toggle(c, on) { if (on) classes.add(c); else classes.delete(c); },
          contains(c) { return classes.has(c); },
        },
        addEventListener() {},
        querySelector(sel) {
          if (id === "tab-settings" && sel === ".set-main") return setMain;
          if (id === "help-body" && sel === ".cm-box") return cmBox;
          return null;
        },
        querySelectorAll(sel) {
          if (id === "tab-settings" && sel === ".mo-ghost") return ghosts.slice();
          return [];
        },
        setAttribute() {}, scrollIntoView() { events.push("scroll:" + id); }, click() { events.push("click:" + id); },
      };
      elems.set(id, el);
      return el;
    }
    let portOnMsg = null;
    const fakePort = { start() {}, postMessage(r) { sent.push(JSON.parse(r)); }, set onmessage(f) { portOnMsg = f; }, get onmessage() { return portOnMsg; } };
    const winListeners = new Map();
    const tabHelp = makeEl("tab-help"), tabProjects = makeEl("tab-projects"), tabCaps = makeEl("tab-caps");
    const box = {
      console, URL, URLSearchParams, Headers, Request, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Set, Map, Promise,
      CustomEvent: typeof CustomEvent === "function" ? CustomEvent : class { constructor(t, o) { this.type = t; this.detail = o && o.detail; } },
      setTimeout, clearTimeout,
      btoa: (s) => Buffer.from(s, "latin1").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("latin1"),
      location: { href: "https://rich.surface.hachimia.invalid/surface.html", origin: "https://rich.surface.hachimia.invalid" },
      document: {
        hidden: !!bootOpts.startHidden,
        documentElement: { classList: { add() {}, remove() {} }, style: { setProperty() {} } },
        addEventListener(t, fn) { if (!docListeners.has(t)) docListeners.set(t, []); docListeners.get(t).push(fn); },
        dispatchEvent(ev) { for (const fn of (docListeners.get(ev.type) || [])) fn(ev); },
        querySelectorAll(sel) { return sel.includes(".tab-pane") ? [tabHelp, tabProjects, tabCaps] : []; },
      },
      addEventListener(t, fn) { if (!winListeners.has(t)) winListeners.set(t, []); winListeners.get(t).push(fn); },
      fetch: async () => new Response("{}", { status: 200 }),
      MutationObserver: class { observe() {} disconnect() {} },
      __CC_SURFACE_BOOT: {
        mode, page: initialPage, cat: initialCat, sessionId: "s1", cwd: "/w1",
        triggerIssue: !!bootOpts.triggerIssue, focusProfile: !!bootOpts.focusProfile,
        ...(typeof bootOpts.nativeAccent === "string" ? { nativeAccent: bootOpts.nativeAccent } : {}),
        prefs: { "cc.ui": JSON.stringify(initialUi) }, insets: {},
      },
    };
    box.window = box;
    vm.createContext(box);
    vm.runInContext(shimSrc, box, { filename: "surface-shim.js" });
    for (const fn of (winListeners.get("message") || [])) fn({ data: "hachimia-surface", ports: [fakePort] });
    const appWrap = `(() => {
      const $ = (id) => globalThis.__el(id);
      const t = (s) => String(s), esc = (s) => String(s ?? ""), toast = () => {}, confirm = () => true;
      const MO = { cancel() {} };
      const OV = { closeAll() {}, back() { return false; } };
      const PAGES = { bookmarks: 1, usage: 1, sessions: 1, projects: 1, sched: 1, caps: 1, help: 1, ext: 1, changelog: 1 }, SUBNAVS = {};
      const PJ = { cur: null, detail: null }, SC = { cur: null, detail: null }, sess = { mode: "list", sel: new Set() };
      const view = { sessionId: "", cwd: "" }, srv = {};
      const UIS = { d: JSON.parse(localStorage.getItem("cc.ui") || "{}") };
      const uiKeyVer = new Map();
      const uiGet = (k) => UIS.d[k];
      const uiSet = (k, v) => {
        uiKeyVer.set(k, (uiKeyVer.get(k) || 0) + 1);
        if (v == null) delete UIS.d[k]; else UIS.d[k] = v;
        localStorage.setItem("cc.ui", JSON.stringify(UIS.d));
      };
      let openViewer = async () => {}, closeViewer = () => {}, fsViewerChanged = () => {};
      const refreshStatus = async () => {}, uiSync = async () => { globalThis.__ev.push("origUiSync"); }, loadFonts = async () => {};
      const loadSettings = () => globalThis.__bootSettingsP;
      const loadProjects = async () => { globalThis.__ev.push("loadProjects"); };
      const loadSched = async () => { globalThis.__ev.push("loadSched"); };
      const loadCaps = async () => { globalThis.__ev.push("loadCaps"); };
      const loadExt = async () => { globalThis.__ev.push("loadExt"); };
      const loadHelp = async () => { globalThis.__ev.push("loadHelp"); };
      const loadChangelog = async () => {}, loadBookmarks = async () => { globalThis.__ev.push("loadBookmarks"); };
      const loadQuota = async () => {}, loadUsage = async () => {}, loadEnergy = async () => {}, loadAcctCard = async () => {};
      const renderProjects = () => {}, renderSched = () => {}, schedPollSet = () => {}, refreshQuota = () => {};
      const renderSessions = () => {}, loadSessions = async () => {}, loadTrash = async () => {};
      const renderAccent = () => { globalThis.__ev.push("renderAccent:" + (uiGet("accent") || "")); };
      const renderPaper = () => { globalThis.__ev.push("renderPaper"); };
      const paintFonts = () => { globalThis.__ev.push("paintFonts"); };
      const closeLightbox = () => {};
      const enterSetCat = (c, r) => {
        if (document.hidden) { globalThis.__ev.push("enterSetCat:BLOCKED_HIDDEN"); return; }
        globalThis.__ev.push("enterSetCat:" + c + ":" + !!r);
      };
      const paintSetCats = () => { globalThis.__ev.push("paintSetCats:" + setCatOpen); enterSetCat(setCatOpen, false); };
      const paintProf = () => {}, paintTitle = () => { $("app-title").textContent = curPage || ""; };
      const pausePageReads = () => {}, pauseSetReads = () => {};
      const resumePageReads = (p) => { globalThis.__ev.push("resumePageReads:" + p); };
      const refreshSettings = () => { globalThis.__ev.push("refreshSettings"); return Promise.resolve(); };
      const pagesNarrow = () => false, pjById = () => null;
      let setOpen = false, setCatOpen = null, setCatShown = "-", setBaseRead = Promise.resolve(), curPage = null, pageSub = "", pageTitleOv = "";
      // Mirror 14-projects-sched.js visibilitychange handler registered BEFORE surface-bridge-tail.js
      document.addEventListener("visibilitychange", () => {
        if (!document.hidden) {
          if (setOpen) { setBaseRead = refreshSettings(false); enterSetCat(setCatOpen, true); }
          else if (curPage) resumePageReads(curPage);
        }
      });
      const api = async (u, opts) => {
        globalThis.__apiCalls.push({ u, opts });
        if (u === "/api/ui" && (!opts || !opts.method || opts.method === "GET")) return globalThis.__uiGetP;
        return {};
      };
${tailJs}
      globalThis.__ctrl = { openSettings, closeSettings, closePage, uiSet, getUis: () => ({ ...UIS.d }), getCurPage: () => curPage, getSetOpen: () => setOpen };
    })();`;
    box.__el = makeEl;
    box.__ev = events;
    box.__bootSettingsP = bootSettingsP;
    box.__apiCalls = apiCalls;
    box.__uiGetP = uiGetP;
    vm.runInContext(appWrap, box, { filename: "rich-surface.js" });
    const fireVis = (hidden) => {
      box.document.hidden = hidden;
      for (const fn of (docListeners.get("visibilitychange") || [])) fn();
    };
    const fireWin = (type) => {
      for (const fn of (winListeners.get(type) || [])) fn({});
    };
    return { box, sent, events, apiCalls, makeEl, setMain, ghosts, fireVis, fireWin, resolveBootSettings, resolveUiGet, deliver: (m) => portOnMsg({ data: JSON.stringify(m) }) };
  }

  // 2a) __sfRedirecting must NOT leak when Mode.PAGE opens Settings and later calls closePage()
  {
    const h = makeRichHarness("page", "bookmarks", "");
    h.sent.length = 0;
    h.box.__ctrl.openSettings("provider");
    assert.ok(h.sent.some((m) => m.t === "action" && m.act === "open_settings" && m.cat === "provider"));
    h.sent.length = 0;
    h.box.__ctrl.closePage();
    await new Promise((r) => setTimeout(r, 10));
    assert.ok(h.sent.some((m) => m.t === "action" && m.act === "close"),
      "closePage() after openSettings() in PAGE mode must still emit action(close), never leak __sfRedirecting");
  }

  // 2b) prefs_sync & theme re-hydrate UIS.d (stripping __proto__ and removing stale keys) and refresh Settings UI
  {
    const h = makeRichHarness("settings", "", "general", { accent: "#4285f4", staleKey: 1 });
    h.events.length = 0;
    h.deliver({ t: "prefs_sync", prefs: { "cc.ui": '{"accent":"#d23a2f","__proto__":{"polluted":1}}' } });
    const uis1 = h.box.__ctrl.getUis();
    assert.equal(uis1.accent, "#d23a2f", "prefs_sync re-hydrates UIS.d.accent");
    assert.equal("staleKey" in uis1, false, "prefs_sync removes deleted keys from UIS.d");
    assert.equal(({}).polluted, undefined, "prefs_sync strips __proto__ from UIS.d");

    h.deliver({ t: "theme", sysDark: false, themePref: "ss-light", fs: "m", uifont: "cc", readfont: "serif", uiJson: '{"accent":"#2f8a4c"}', ufonts: "[]" });
    assert.equal(h.box.__ctrl.getUis().accent, "#2f8a4c", "theme sync updates UIS.d.accent");
    assert.ok(h.events.includes("renderAccent:#2f8a4c"), "theme sync re-renders accent swatches in open Settings");
    assert.ok(h.events.includes("paintFonts"), "theme sync refreshes font preview controls in open Settings");

    // Native accent reset to default sends uiJson without accent -> deletes UIS.d.accent and re-renders default swatch
    h.events.length = 0;
    h.deliver({ t: "theme", sysDark: false, themePref: "ss-light", fs: "m", uifont: "cc", readfont: "serif", uiJson: '{"gcPaper":30}', ufonts: "[]" });
    assert.equal("accent" in h.box.__ctrl.getUis(), false, "accent reset removes accent key from UIS.d");
    assert.equal(h.box.__ctrl.getUis().gcPaper, 30, "accent reset preserves other keys in UIS.d");
    assert.ok(h.events.includes("renderAccent:"), "accent reset re-renders default swatch in open Settings");

    // Wide-screen .set-main, #set-cats scrollTop reset and .mo-ghost removal on standby
    let ghostRemoved = false;
    h.ghosts.push({ remove() { ghostRemoved = true; } });
    h.makeEl("set-cats").scrollTop = 99;
    h.deliver({ t: "standby" });
    assert.equal(h.setMain.scrollTop, 0, "SETTINGS standby resets wide-screen .set-main scrollTop");
    assert.equal(h.makeEl("set-cats").scrollTop, 0, "SETTINGS standby resets #set-cats scrollTop");
    assert.equal(ghostRemoved, true, "SETTINGS standby removes orphaned .mo-ghost elements");
  }

  // 2c) document.hidden === true warm resume race in Mode.PAGE (help+community & projects)
  {
    const h = makeRichHarness("page", "bookmarks", "");
    h.deliver({ t: "standby" });
    h.box.document.hidden = true;
    h.events.length = 0;
    h.deliver({ t: "navigate", page: "projects", sub: "", cat: "", resumed: true });
    // DOM flips immediately for zero flash, while loaders wait for visibilitychange
    assert.equal(h.box.__ctrl.getCurPage(), "projects");
    assert.ok(!h.makeEl("pages").classList.contains("hidden"), "PAGE hidden-resume shows #pages synchronously");
    assert.equal(h.events.includes("loadProjects"), false, "PAGE hidden-resume defers loadProjects while document.hidden=true");

    h.fireVis(false);
    assert.ok(h.events.includes("resumePageReads:projects"), "visibilitychange invokes resumePageReads");
    assert.ok(h.events.includes("loadProjects") && h.events.includes("loadSched"),
      "visibilitychange top-up runs loadProjects + loadSched omitted by resumePageReads");

    // Also test help with sub="community" under document.hidden=true
    h.deliver({ t: "standby" });
    h.box.document.hidden = true;
    h.events.length = 0;
    h.deliver({ t: "navigate", page: "help", sub: "community", cat: "", resumed: true });
    assert.equal(h.events.includes("loadHelp"), false);
    h.fireVis(false);
    await new Promise((r) => setTimeout(r, 210));
    assert.ok(h.events.includes("loadHelp") && h.events.includes("scroll:cm-box"),
      "visibilitychange top-up loads help and scrolls to community box");
  }

  // 2d) document.hidden === true warm resume race in Mode.SETTINGS with triggerIssue (zero duplicate refreshSettings)
  {
    const h = makeRichHarness("settings", "", "general");
    h.deliver({ t: "standby" });
    h.box.document.hidden = true;
    h.events.length = 0;
    h.deliver({ t: "navigate", page: "", sub: "", cat: "trouble", triggerIssue: true, resumed: true });
    assert.equal(h.box.__ctrl.getSetOpen(), true);
    assert.ok(!h.makeEl("set-ov").classList.contains("hidden"), "SETTINGS hidden-resume shows #set-ov synchronously");
    assert.equal(h.events.filter((e) => e === "refreshSettings").length, 0,
      "SETTINGS hidden-resume does not call refreshSettings while document.hidden=true");
    assert.equal(h.events.includes("click:btn-issue"), false, "triggerIssue waits until visible + refreshSettings");

    h.fireVis(false);
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(h.events.filter((e) => e === "refreshSettings").length, 1,
      "SETTINGS hidden-resume calls refreshSettings exactly once upon visibilitychange");
    assert.ok(h.events.includes("enterSetCat:trouble:true"), "SETTINGS hidden-resume loads category once visible");
    assert.ok(h.events.includes("click:btn-issue"), "SETTINGS hidden-resume triggers issue dialog after visible refresh");
  }

  // 2e) Delayed WasShown (>150ms) MUST NOT drop __sfResumePending while document.hidden===true;
  //     fallback timer only flushes once !document.hidden (when visibilitychange was missed)
  {
    // PAGE mode: document.hidden stays true past 150ms -> no premature flush -> late visibilitychange flushes top-up
    const hPage = makeRichHarness("page", "bookmarks", "");
    hPage.deliver({ t: "standby" });
    hPage.box.document.hidden = true;
    hPage.events.length = 0;
    hPage.deliver({ t: "navigate", page: "projects", sub: "", cat: "", resumed: true });
    await new Promise((r) => setTimeout(r, 180));
    assert.equal(hPage.events.includes("loadProjects"), false,
      "150ms timer must NOT flush loadProjects while document.hidden is still true");
    assert.equal(hPage.events.includes("loadSched"), false,
      "150ms timer must NOT flush loadSched while document.hidden is still true");
    hPage.fireVis(false);
    assert.ok(hPage.events.includes("resumePageReads:projects"), "late visibilitychange invokes resumePageReads");
    assert.ok(hPage.events.includes("loadProjects") && hPage.events.includes("loadSched"),
      "late visibilitychange after >150ms still runs projects/sched top-up");

    // PAGE mode: help+community delayed >150ms
    hPage.deliver({ t: "standby" });
    hPage.box.document.hidden = true;
    hPage.events.length = 0;
    hPage.deliver({ t: "navigate", page: "help", sub: "community", cat: "", resumed: true });
    await new Promise((r) => setTimeout(r, 180));
    assert.equal(hPage.events.includes("loadHelp"), false, "150ms timer preserves help pending while hidden");
    hPage.fireVis(false);
    await new Promise((r) => setTimeout(r, 210));
    assert.ok(hPage.events.includes("loadHelp") && hPage.events.includes("scroll:cm-box"),
      "late visibilitychange after >150ms loads help and scrolls to community box");

    // SETTINGS mode: delayed >150ms keeps triggerIssue & focusProfile intact until visible
    const hSet = makeRichHarness("settings", "", "general");
    hSet.deliver({ t: "standby" });
    hSet.box.document.hidden = true;
    hSet.events.length = 0;
    hSet.deliver({ t: "navigate", page: "", sub: "", cat: "trouble", triggerIssue: true, focusProfile: true, resumed: true });
    await new Promise((r) => setTimeout(r, 180));
    assert.equal(hSet.events.filter((e) => e === "refreshSettings").length, 0,
      "150ms timer must NOT run refreshSettings while document.hidden is still true");
    assert.equal(hSet.events.includes("click:btn-issue"), false,
      "150ms timer must NOT click btn-issue while hidden");
    assert.equal(hSet.events.includes("scroll:prof-name"), false,
      "150ms timer must NOT scroll prof-name while hidden");
    hSet.fireVis(false);
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(hSet.events.filter((e) => e === "refreshSettings").length, 1,
      "late visibilitychange runs refreshSettings once");
    assert.ok(hSet.events.includes("enterSetCat:trouble:true"), "late visibilitychange runs enterSetCat once visible");
    assert.ok(hSet.events.includes("click:btn-issue"), "late visibilitychange still triggers btn-issue");
    assert.ok(hSet.events.includes("scroll:prof-name"), "late visibilitychange still triggers focusProfile scroll");

    // Silent flip to !document.hidden without visibilitychange: 150ms fallback rescues PAGE & SETTINGS
    hPage.deliver({ t: "standby" });
    hPage.box.document.hidden = true;
    hPage.events.length = 0;
    hPage.deliver({ t: "navigate", page: "caps", sub: "", cat: "", resumed: true });
    hPage.box.document.hidden = false; // flipped without firing visibilitychange
    await new Promise((r) => setTimeout(r, 180));
    assert.ok(hPage.events.includes("loadCaps"),
      "150ms fallback timer rescues loadCaps once document.hidden becomes false without visibilitychange");

    hSet.deliver({ t: "standby" });
    hSet.box.document.hidden = true;
    hSet.events.length = 0;
    hSet.deliver({ t: "navigate", page: "", sub: "", cat: "trouble", triggerIssue: true, focusProfile: true, resumed: true });
    hSet.box.document.hidden = false; // flipped without firing visibilitychange
    await new Promise((r) => setTimeout(r, 310));
    assert.equal(hSet.events.filter((e) => e === "refreshSettings").length, 1,
      "150ms fallback rescues refreshSettings once document.hidden is false");
    assert.ok(hSet.events.includes("enterSetCat:trouble:false"), "150ms fallback rescues enterSetCat when visible");
    assert.ok(hSet.events.includes("click:btn-issue") && hSet.events.includes("scroll:prof-name"),
      "150ms fallback rescues triggerIssue & focusProfile when visible");
  }

  // 2f) __sfBootRun guards triggerIssue & focusProfile against standby and stale re-open
  {
    // Closed into standby BEFORE initial boot requests finish -> neither btn-issue nor focusProfile fires
    const hClosed = makeRichHarness("settings", "", "trouble", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true,
    });
    hClosed.events.length = 0;
    hClosed.deliver({ t: "standby" });
    hClosed.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 160));
    assert.equal(hClosed.events.includes("click:btn-issue"), false,
      "__sfBootRun must NOT click btn-issue after Settings entered standby");
    assert.equal(hClosed.events.includes("scroll:prof-name"), false,
      "__sfBootRun must NOT scroll prof-name after Settings entered standby");

    // Closed into standby AND re-opened to general (no extras) BEFORE initial boot finishes -> stale extras suppressed
    const hReopen = makeRichHarness("settings", "", "trouble", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true,
    });
    hReopen.events.length = 0;
    hReopen.deliver({ t: "standby" });
    hReopen.deliver({ t: "navigate", page: "", sub: "", cat: "general", triggerIssue: false, focusProfile: false, resumed: true });
    hReopen.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 160));
    assert.equal(hReopen.events.includes("click:btn-issue"), false,
      "stale boot triggerIssue must NOT fire on a subsequent Settings session");
    assert.equal(hReopen.events.includes("scroll:prof-name"), false,
      "stale boot focusProfile must NOT fire on a subsequent Settings session");

    // Closed into standby AFTER boot settled but BEFORE 120ms focusProfile timeout -> focusProfile suppressed
    const hMidTimer = makeRichHarness("settings", "", "general", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true,
    });
    hMidTimer.events.length = 0;
    hMidTimer.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 20));
    assert.ok(hMidTimer.events.includes("click:btn-issue"), "triggerIssue fires while Settings is still open");
    hMidTimer.deliver({ t: "standby" });
    await new Promise((r) => setTimeout(r, 140));
    assert.equal(hMidTimer.events.includes("scroll:prof-name"), false,
      "120ms focusProfile timeout must NOT scroll after Settings entered standby");

    // Normal open boot -> both triggerIssue and focusProfile fire
    const hOpen = makeRichHarness("settings", "", "general", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true,
    });
    hOpen.events.length = 0;
    hOpen.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 160));
    assert.ok(hOpen.events.includes("click:btn-issue"), "open Settings boot fires triggerIssue");
    assert.ok(hOpen.events.includes("scroll:prof-name"), "open Settings boot fires focusProfile");

    // Initial hidden cold boot -> defers triggerIssue/focusProfile until visible instead of firing while hidden
    const hBootHidden = makeRichHarness("settings", "", "trouble", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true, startHidden: true,
    });
    hBootHidden.events.length = 0;
    hBootHidden.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 160));
    assert.equal(hBootHidden.events.includes("click:btn-issue"), false,
      "hidden cold boot must NOT click btn-issue while document.hidden=true");
    assert.equal(hBootHidden.events.includes("scroll:prof-name"), false,
      "hidden cold boot must NOT scroll prof-name while document.hidden=true");
    hBootHidden.fireVis(false);
    await new Promise((r) => setTimeout(r, 160));
    assert.ok(hBootHidden.events.includes("click:btn-issue"),
      "hidden cold boot fires carried triggerIssue once visible");
    assert.ok(hBootHidden.events.includes("scroll:prof-name"),
      "hidden cold boot fires carried focusProfile once visible");

    // Backgrounded after already visible -> suppresses btn-issue & focusProfile while hidden
    const hBg = makeRichHarness("settings", "", "general", {}, {
      triggerIssue: true, focusProfile: true, deferLoadSettings: true,
    });
    hBg.events.length = 0;
    hBg.box.document.hidden = true;
    hBg.resolveBootSettings();
    await new Promise((r) => setTimeout(r, 160));
    assert.equal(hBg.events.includes("click:btn-issue"), false,
      "backgrounded Settings boot suppresses btn-issue while hidden");
    assert.equal(hBg.events.includes("scroll:prof-name"), false,
      "backgrounded Settings boot suppresses focusProfile while hidden");
  }

  // 2g) Silent !document.hidden flip AFTER 150ms without visibilitychange is still rescued by bounded retry & focus;
  //     closePage/closeSettings clears pending hidden resume cleanly; __sfPageSeq blocks stale help+community scroll
  {
    const hSilent = makeRichHarness("page", "bookmarks", "");
    hSilent.deliver({ t: "standby" });
    hSilent.box.document.hidden = true;
    hSilent.events.length = 0;
    hSilent.deliver({ t: "navigate", page: "projects", sub: "", cat: "", resumed: true });
    await new Promise((r) => setTimeout(r, 180)); // past first 150ms check while still hidden
    assert.equal(hSilent.events.includes("loadProjects"), false, "still hidden at 180ms -> not flushed");
    hSilent.box.document.hidden = false; // silent flip without visibilitychange AFTER 150ms
    await new Promise((r) => setTimeout(r, 340)); // rescued by bounded 300ms second check
    assert.ok(hSilent.events.includes("loadProjects") && hSilent.events.includes("loadSched"),
      "bounded fallback retry rescues silent !document.hidden flip after 150ms");

    // focus event rescues immediately once !document.hidden without waiting for next timer
    hSilent.deliver({ t: "standby" });
    hSilent.box.document.hidden = true;
    hSilent.events.length = 0;
    hSilent.deliver({ t: "navigate", page: "caps", sub: "", cat: "", resumed: true });
    hSilent.box.document.hidden = false;
    hSilent.fireWin("focus");
    assert.ok(hSilent.events.includes("loadCaps"), "window focus rescues pending resume when !document.hidden");

    // closePage clears pending hidden resume so later visibilitychange does nothing
    hSilent.deliver({ t: "standby" });
    hSilent.box.document.hidden = true;
    hSilent.events.length = 0;
    hSilent.deliver({ t: "navigate", page: "projects", sub: "", cat: "", resumed: true });
    hSilent.box.__ctrl.closePage();
    hSilent.fireVis(false);
    assert.equal(hSilent.events.includes("loadProjects"), false,
      "closePage() clears __sfResumePending before visibilitychange");

    // Rapid help+community -> standby -> plain help within 180ms must NOT scroll plain help to .cm-box
    const hHelp = makeRichHarness("page", "help", "");
    hHelp.events.length = 0;
    hHelp.deliver({ t: "navigate", page: "help", sub: "community", cat: "", resumed: true });
    await new Promise((r) => setTimeout(r, 20));
    hHelp.deliver({ t: "standby" });
    hHelp.deliver({ t: "navigate", page: "help", sub: "", cat: "", resumed: true });
    await new Promise((r) => setTimeout(r, 210));
    assert.equal(hHelp.events.includes("scroll:cm-box"), false,
      "__sfPageSeq suppresses stale 180ms community scroll on a newer plain help session");
  }

  // 2h) Cold-boot __sfBootUiSync reconciles explicit nativeAccent against stale gateway /api/ui
  {
    // Native reset (nativeAccent="") vs stale gateway {accent:"#d23a2f", gcPaper:30}
    const hReset = makeRichHarness("settings", "", "general", {}, {
      nativeAccent: "",
      gatewayUi: { accent: "#d23a2f", gcPaper: 30 },
    });
    await new Promise((r) => setTimeout(r, 30));
    const uisReset = hReset.box.__ctrl.getUis();
    assert.equal("accent" in uisReset, false,
      "cold-boot __sfBootUiSync must NOT resurrect stale gateway accent after native reset");
    assert.equal(uisReset.gcPaper, 30, "cold-boot __sfBootUiSync still syncs non-accent gateway keys");
    const postReset = hReset.apiCalls.find((c) => c.u === "/api/ui" && c.opts && c.opts.method === "POST");
    assert.ok(postReset && JSON.parse(postReset.opts.body).accent === null,
      "cold-boot __sfBootUiSync heals stale gateway /api/ui with accent:null");
    const badPrefSet = hReset.sent.find((m) => m.t === "pref_set" && m.k === "cc.ui" && String(m.v).includes("#d23a2f"));
    assert.equal(badPrefSet, undefined, "cold-boot __sfBootUiSync never echoes stale accent back to native");

    // Native reset when gateway only has stale accent -> zero cc.ui pref_set echo, heals gateway
    const hResetOnly = makeRichHarness("page", "bookmarks", "", {}, {
      nativeAccent: "",
      gatewayUi: { accent: "#d23a2f" },
    });
    await new Promise((r) => setTimeout(r, 30));
    assert.equal("accent" in hResetOnly.box.__ctrl.getUis(), false);
    assert.equal(hResetOnly.sent.some((m) => m.t === "pref_set" && m.k === "cc.ui"), false,
      "zero localStorage cc.ui write when only stale gateway accent differed");

    // User edits accent locally while GET /api/ui is still in flight -> preserves user edit
    const hInFlight = makeRichHarness("settings", "", "general", {}, {
      nativeAccent: "",
      deferUiGet: true,
    });
    hInFlight.box.__ctrl.uiSet("accent", "#0f8b8d");
    hInFlight.resolveUiGet({ accent: "#d23a2f", gcPaper: 40 });
    await new Promise((r) => setTimeout(r, 30));
    assert.equal(hInFlight.box.__ctrl.getUis().accent, "#0f8b8d",
      "in-flight user uiSet('accent') is preserved over both boot nativeAccent and stale gateway accent");
    assert.equal(hInFlight.box.__ctrl.getUis().gcPaper, 40);

    // Never-set nativeAccent (undefined) delegates directly to original uiSync()
    const hLegacy = makeRichHarness("settings", "", "general", { accent: "#4285f4" }, {});
    await new Promise((r) => setTimeout(r, 20));
    assert.ok(hLegacy.events.includes("origUiSync"),
      "absent nativeAccent delegates directly to original uiSync()");
  }
});
