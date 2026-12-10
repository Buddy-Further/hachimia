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
  }
});

function createViewerBridgeHarness(initialPrefs = {}) {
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
    const confirm = () => true;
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
      if (String(u).startsWith("/api/file/stat")) return { dir: false, kind: "text", path: "/w/init.txt", size: 10, readonly: false };
      return {};
    };
    const indexedDB = { open() { return { set onerror(fn) { fn(); } }; } };
${viewer16}
${viewer17}
${tailJs}
    globalThis.__hApi = { VW, draftSave, draftClear, vwRenderActs, __sfFlushDraft, closeViewer, openViewer: __sfOrigOpenViewer };
  })();`;
  sandbox.__hEl = makeEl;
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
