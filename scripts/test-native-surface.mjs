#!/usr/bin/env node
// Isolated native-surface JS shim & assembled app.js contract tests (zero external dependencies).
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const SURF = path.join(ROOT, "android", "assets", "native-surface");
const WEB = path.join(ROOT, "gateway", "web");

let passed = 0;
function ok(cond, msg) {
  assert.ok(cond, msg);
  passed++;
}

// 1. Parse surface-shim.js & assembled 26-chunk gateway/web/app/*.js + surface-bridge-tail.js
const shimSrc = fs.readFileSync(path.join(SURF, "surface-shim.js"), "utf8");
new vm.Script(shimSrc, { filename: "surface-shim.js" });
ok(true, "surface-shim.js parses cleanly");

const tailSrc = fs.readFileSync(path.join(SURF, "surface-bridge-tail.js"), "utf8");
const chunks = fs.readdirSync(path.join(WEB, "app"))
  .filter((n) => n.endsWith(".js"))
  .sort()
  .map((n) => fs.readFileSync(path.join(WEB, "app", n), "utf8"));
ok(chunks.length >= 20, `found ${chunks.length} gateway/web/app/*.js chunks`);

let combined = chunks.join("\n").replace("(async function boot() {", "(async function __ccSurfaceDisabledBoot() { return; ");
const endIdx = combined.lastIndexOf("})();");
ok(endIdx > 0, "app.js ends with })();");
const assembled = combined.slice(0, endIdx) + "\n" + tailSrc + "\n})();\n";
new vm.Script(assembled, { filename: "assembled-surface-app.js" });
ok(true, "assembled 26-chunk app.js + surface-bridge-tail.js parses with zero syntax errors");

// 2. Execute surface-shim.js in a sandboxed VM and verify isolation, EventSource block, fetch proxy & theme echo suppression
const sent = [];
let portOnMessage = null;
const fakePort = {
  start() {},
  postMessage(raw) { sent.push(JSON.parse(raw)); },
  set onmessage(fn) { portOnMessage = fn; },
  get onmessage() { return portOnMessage; },
};

const listeners = new Map();
const cssProps = new Map();
let themeSetCalls = 0;

const sandbox = {
  console,
  URL,
  URLSearchParams,
  Headers,
  Response,
  EventTarget,
  DOMException,
  Uint8Array,
  ArrayBuffer,
  btoa: (s) => Buffer.from(s, "binary").toString("base64"),
  atob: (s) => Buffer.from(s, "base64").toString("binary"),
  location: { href: "https://test.surface.hachimia.invalid/surface.html", origin: "https://test.surface.hachimia.invalid" },
  document: {
    documentElement: {
      style: { setProperty: (k, v) => cssProps.set(k, v) },
    },
  },
  __CC_SURFACE_BOOT: {
    mode: "settings",
    cat: "general",
    sysDark: true,
    wallColor: "#4285f4",
    insets: { left: 0, top: 24, right: 0, bottom: 16 },
    prefs: { "ccapp.theme": "ss-dark", "ccapp.lang": "zh", "cc.profile": '{"name":"Tester"}' },
  },
  fetch: async () => { throw new Error("native fetch should not be called for /api/*"); },
  addEventListener(type, fn) {
    if (!listeners.has(type)) listeners.set(type, []);
    listeners.get(type).push(fn);
  },
};
sandbox.window = sandbox;
sandbox.Theme = {
  system() {},
  set(pref) {
    themeSetCalls++;
    // Simulate theme.js calling CCApp.*Pref and localStorage during apply
    sandbox.localStorage.setItem("ccapp.theme", pref);
    sandbox.CCApp.skinPref("shise");
    sandbox.CCApp.themePref("dark");
    sandbox.CCApp.skinPal("#111,#222", "#333,#444");
  },
};

vm.runInNewContext(shimSrc, sandbox, { filename: "surface-shim.js" });

// Insets applied immediately on boot
ok(cssProps.get("--safe-t") === "24px" && cssProps.get("--safe-b") === "16px", "boot insets applied to CSS custom properties");

// In-memory localStorage hydrated from boot prefs
ok(sandbox.localStorage.getItem("ccapp.theme") === "ss-dark", "localStorage reads initial theme pref");
ok(sandbox.localStorage.getItem("cc.profile") === '{"name":"Tester"}', "localStorage reads initial profile");

// BlockedEventSource
const es = new sandbox.EventSource("/api/events");
ok(es.readyState === 2, "EventSource is permanently CLOSED in isolated surface");

// Minimal CCApp surface in settings mode: host maintenance methods exposed, privileged host methods remain undefined
ok(sandbox.CCApp.nightMode() === true, "CCApp.nightMode reflects boot sysDark");
ok(sandbox.CCApp.wallColor() === "#4285f4", "CCApp.wallColor reflects boot wallColor");
for (const forbidden of ["keyed", "privShot", "ensureGateway", "unfreeze", "paneOpen"]) {
  ok(sandbox.CCApp[forbidden] === undefined, `settings mode CCApp does not expose privileged method ${forbidden}`);
}
ok(typeof sandbox.CCApp.pickDevkit === "function", "settings mode exposes CCApp.pickDevkit");
ok(typeof sandbox.CCApp.uninstall === "function", "settings mode exposes CCApp.uninstall");

// 2b. Zero-privilege invariant in mode="page" (pickDevkit/uninstall MUST remain undefined)
{
  const pageBox = {
    console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer,
    btoa: (s) => Buffer.from(s, "binary").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("binary"),
    location: { href: "https://page.surface.hachimia.invalid/surface.html", origin: "https://page.surface.hachimia.invalid" },
    document: { documentElement: { style: { setProperty() {} } } },
    __CC_SURFACE_BOOT: { mode: "page", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: {} },
    fetch: async () => new Response("ok", { status: 200 }),
    addEventListener() {},
  };
  pageBox.window = pageBox;
  vm.runInNewContext(shimSrc, pageBox, { filename: "surface-shim-page.js" });
  for (const forbidden of ["keyed", "privShot", "ensureGateway", "unfreeze", "pickDevkit", "uninstall", "paneOpen"]) {
    ok(pageBox.CCApp[forbidden] === undefined, `mode=page CCApp does not expose privileged method ${forbidden}`);
  }
}

// Handshake over WebMessagePort
for (const fn of listeners.get("message") || []) {
  fn({ data: "hachimia-surface", ports: [fakePort] });
}
ok(sent.some((m) => m.t === "ready"), "handshake posts ready message");

// Settings host maintenance actions dispatch over WebMessagePort
sent.length = 0;
sandbox.CCApp.pickDevkit();
sandbox.CCApp.uninstall("devkit");
ok(sent.length === 2 && sent[0].t === "action" && sent[0].act === "pick_devkit",
  "settings mode CCApp.pickDevkit dispatches pick_devkit action");
ok(sent[1].t === "action" && sent[1].act === "uninstall" && sent[1].item === "devkit",
  "settings mode CCApp.uninstall('devkit') dispatches uninstall action");

// Allowlisted pref syncs (including ccapp.ufonts catalog), unknown key stays local
sent.length = 0;
sandbox.localStorage.setItem("cc.profile", '{"name":"NewName"}');
sandbox.localStorage.setItem("ccapp.ufonts", '[{"id":"2c460a7a7106","name":"Geist","fmt":"ttf"}]');
sandbox.localStorage.setItem("random.non.sync.key", "123");
ok(sent.length === 2 && sent[0].t === "pref_set" && sent[0].k === "cc.profile"
  && sent[1].t === "pref_set" && sent[1].k === "ccapp.ufonts",
  "only allowlisted prefs including ccapp.ufonts sync to native");

// Theme echo suppression prevents infinite feedback loops
sent.length = 0;
portOnMessage({ data: JSON.stringify({ t: "theme", sysDark: false, themePref: "qs-light", uiJson: "{}" }) });
ok(themeSetCalls === 1, "incoming theme triggers Theme.set");
ok(sent.length === 0, "incoming theme suppresses theme_sync and pref_set echo back to native");

// /api/* fetch proxying over WebMessagePort
sent.length = 0;
const reqPromise = sandbox.fetch("/api/projects", {
  method: "POST",
  headers: { "Content-Type": "application/json", "X-CC-Lang": "zh" },
  body: JSON.stringify({ name: "Demo" }),
});
await new Promise((r) => setTimeout(r, 10));
ok(sent.length === 1 && sent[0].t === "api" && sent[0].method === "POST" && sent[0].path === "/api/projects",
  "fetch(/api/projects) dispatches api request over WebMessagePort");
portOnMessage({
  data: JSON.stringify({
    t: "api_res",
    id: sent[0].id,
    status: 200,
    ct: "application/json",
    mtime: "1796862000123",
    bodyB64: Buffer.from(JSON.stringify({ ok: true, id: "p1" })).toString("base64"),
  }),
});
const res = await reqPromise;
ok(res.status === 200, "proxied fetch resolves with status 200");
ok(res.headers.get("x-mtime") === "1796862000123", "proxied fetch forwards x-mtime header for viewer save conflict check");
const body = await res.json();
ok(body.ok === true && body.id === "p1", "proxied fetch decodes JSON response");

// Viewer preference keys sync to native
sent.length = 0;
sandbox.localStorage.setItem("cc.vw.wrap", "0");
sandbox.localStorage.setItem("cc.vw.mdmode", "edit");
ok(sent.length === 2 && sent[0].k === "cc.vw.wrap" && sent[1].k === "cc.vw.mdmode",
  "viewer preferences (cc.vw.wrap / cc.vw.mdmode) sync over bridge");

// Large binary upload (>512 KB, e.g. Chinese TTF/OTF font) streams via api_start/api_chunk/api_end
sent.length = 0;
const bigBytes = new Uint8Array(1_200_000);
for (let i = 0; i < bigBytes.length; i++) bigBytes[i] = (i * 31) & 0xff;
const fontPromise = sandbox.fetch("/api/fonts?name=LXGWWenKai.ttf", {
  method: "POST",
  headers: { "X-CC-Lang": "zh" },
  body: bigBytes,
});
await new Promise((r) => setTimeout(r, 30));
ok(sent.length >= 4 && sent[0].t === "api_start" && sent[0].path === "/api/fonts?name=LXGWWenKai.ttf" && sent[0].total === 1_200_000,
  "large font upload starts with api_start");
const uploadChunks = sent.filter((m) => m.t === "api_chunk");
ok(uploadChunks.length === 2 && sent[sent.length - 1].t === "api_end",
  "1.2 MB upload splits into two <=1 MB chunks terminated by api_end");
const reassembled = Buffer.concat(uploadChunks.map((c) => Buffer.from(c.b64, "base64")));
ok(reassembled.length === bigBytes.length && Buffer.compare(reassembled, Buffer.from(bigBytes)) === 0,
  "chunked binary upload reassembles byte-for-byte identically");
portOnMessage({
  data: JSON.stringify({
    t: "api_res",
    id: sent[0].id,
    status: 200,
    ct: "application/json",
    bodyB64: Buffer.from(JSON.stringify({ ok: true, font: { id: "abcdef012345", name: "LXGW", fmt: "ttf" } })).toString("base64"),
  }),
});
const fontRes = await fontPromise;
ok(fontRes.status === 200 && (await fontRes.json()).font.id === "abcdef012345", "chunked font upload resolves cleanly");

// 3. Verify live_state bridge & visual icon parity assets
ok(tailSrc.includes("function __sfApplyLiveState(") && tailSrc.includes('msg.t === "live_state"'),
  "surface-bridge-tail hydrates live_state runs/acpBg/interrupted without duplicate SSE");
ok(tailSrc.includes("loadProjects()") && tailSrc.includes("loadSched()"),
  "surface-bridge-tail loads projects and sched metadata for sessions page filters");
ok(tailSrc.includes('__sfMode === "viewer"') && tailSrc.includes("async function __sfEnterViewer(")
    && tailSrc.includes("const __sfOrigOpenViewer = openViewer;")
    && !tailSrc.includes("async function openViewer("),
  "surface-bridge-tail preserves original openViewer for right-side viewer mode");
const hostCssSrc = fs.readFileSync(path.join(SURF, "surface-host.css"), "utf8");
ok(hostCssSrc.includes("html.surface-mode-viewer #viewer"),
  "surface-host.css displays #viewer full-bleed in viewer mode");

// 3b. Batch 04 behavioral tests: #4 (draft sync + flush + back confirm), #5 (trailing space), #9 (13 MiB stream GET + chunked save), #33 (i18n auto), #34 (sibling fs sync), #31 (no CODE tab in native-admin)

// #4: cc.draft:* syncs ONLY in viewer mode (page mode ignores dynamic draft keys)
{
  const vSent = [];
  let vPortOnMsg = null;
  const vPort = { start() {}, postMessage(r) { vSent.push(JSON.parse(r)); }, set onmessage(f) { vPortOnMsg = f; }, get onmessage() { return vPortOnMsg; } };
  const vListeners = new Map();
  const vBox = {
    console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer,
    btoa: (s) => Buffer.from(s, "binary").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("binary"),
    location: { href: "https://viewer.surface.hachimia.invalid/surface.html", origin: "https://viewer.surface.hachimia.invalid" },
    document: { documentElement: { style: { setProperty() {} } } },
    __CC_SURFACE_BOOT: { mode: "viewer", page: "/w/a.txt", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: {} },
    fetch: async () => new Response("ok", { status: 200 }),
    addEventListener(t, fn) { if (!vListeners.has(t)) vListeners.set(t, []); vListeners.get(t).push(fn); },
  };
  vBox.window = vBox;
  vm.runInNewContext(shimSrc, vBox, { filename: "surface-shim-viewer.js" });
  for (const forbidden of ["keyed", "privShot", "ensureGateway", "unfreeze", "pickDevkit", "uninstall", "paneOpen"]) {
    ok(vBox.CCApp[forbidden] === undefined, `mode=viewer CCApp does not expose privileged method ${forbidden}`);
  }
  for (const fn of vListeners.get("message") || []) fn({ data: "hachimia-surface", ports: [vPort] });
  vSent.length = 0;
  vBox.localStorage.setItem("cc.draft:/w/a.txt", JSON.stringify({ at: 1000, text: "unsaved" }));
  ok(vSent.some((m) => m.t === "pref_set" && m.k === "cc.draft:/w/a.txt"),
    "#4 viewer mode syncs cc.draft:<path> over bridge");
  vSent.length = 0;
  vBox.localStorage.removeItem("cc.draft:/w/a.txt");
  ok(vSent.some((m) => m.t === "pref_del" && m.k === "cc.draft:/w/a.txt"),
    "#4 viewer mode removes cc.draft:<path> via pref_del");
  // Non-viewer mode (sandbox from section 2, mode: "settings") must NOT sync cc.draft:*
  sent.length = 0;
  sandbox.localStorage.setItem("cc.draft:/w/a.txt", JSON.stringify({ at: 1000, text: "unsaved" }));
  ok(sent.length === 0, "#4 non-viewer mode does not sync cc.draft:* to native");
}

// #9: GET /api/file uses streaming nativeFetch (bypasses 12 MiB Base64 cap) and POST /api/file/save chunks 13 MiB body
{
  let nativeFetchUrl = "";
  const sSent = [];
  let sPortOnMsg = null;
  const sPort = { start() {}, postMessage(r) { sSent.push(JSON.parse(r)); }, set onmessage(f) { sPortOnMsg = f; }, get onmessage() { return sPortOnMsg; } };
  const sListeners = new Map();
  const sBox = {
    console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, TextEncoder,
    btoa: (s) => Buffer.from(s, "binary").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("binary"),
    location: { href: "https://viewer9.surface.hachimia.invalid/surface.html", origin: "https://viewer9.surface.hachimia.invalid" },
    document: { documentElement: { style: { setProperty() {} } } },
    __CC_SURFACE_BOOT: { mode: "viewer", page: "/w/big.txt", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: {} },
    fetch: async (url) => {
      nativeFetchUrl = String(url);
      return new Response(new Uint8Array(13 * 1024 * 1024), { status: 200, headers: { "x-mtime": "1796862000999" } });
    },
    addEventListener(t, fn) { if (!sListeners.has(t)) sListeners.set(t, []); sListeners.get(t).push(fn); },
  };
  sBox.window = sBox;
  vm.runInNewContext(shimSrc, sBox, { filename: "surface-shim-13mb.js" });
  for (const fn of sListeners.get("message") || []) fn({ data: "hachimia-surface", ports: [sPort] });
  sSent.length = 0;

  const fileRes = await sBox.fetch("/api/file?path=%2Fw%2Fbig.txt");
  ok(nativeFetchUrl.includes("/api/file?path=%2Fw%2Fbig.txt") && sSent.length === 0,
    "#9 GET /api/file delegates to streaming nativeFetch instead of 12 MiB WebMessagePort Base64 buffer");
  ok(fileRes.headers.get("x-mtime") === "1796862000999" && (await fileRes.arrayBuffer()).byteLength === 13 * 1024 * 1024,
    "#9 streaming GET /api/file preserves x-mtime and 13 MiB payload");

  const save13 = "a".repeat(13 * 1024 * 1024);
  const savePromise = sBox.fetch("/api/file/save?path=%2Fw%2Fbig.txt&mtime=1796862000999", {
    method: "POST",
    body: save13,
  });
  await new Promise((r) => setTimeout(r, 40));
  ok(sSent[0]?.t === "api_start" && sSent[0].total === 13 * 1024 * 1024 && sSent[sSent.length - 1]?.t === "api_end",
    "#9 POST /api/file/save with 13 MiB text chunks via api_start/api_chunk/api_end");
  sPortOnMsg({ data: JSON.stringify({ t: "api_res", id: sSent[0].id, status: 200, ct: "application/json", bodyB64: Buffer.from('{"ok":true,"size":13631488,"mtime":1796862001000}').toString("base64") }) });
  const saveRes = await savePromise;
  ok(saveRes.status === 200 && (await saveRes.json()).ok === true, "#9 13 MiB save resolves cleanly");
}

// #4 & #5: Assembled app.js + surface-bridge-tail.js viewer VM tests (trailing space path + dirty flush + back confirm)
{
  const classObservers = new Map();
  const ElProto = {
    get value() { return this._val || ""; },
    set value(v) { this._val = String(v ?? ""); },
    get parentNode() { return (this._pn = this._pn || makeEl("pn")); },
  };
  const makeEl = (id) => {
    const cls = new Set();
    const evs = new Map();
    const notifyCls = () => {
      const obs = classObservers.get(el);
      if (obs) for (const fn of obs) fn([{ target: el }]);
    };
    const el = Object.assign(Object.create(ElProto), {
      id,
      textContent: "",
      innerHTML: "",
      title: "",
      readOnly: false,
      scrollTop: 0,
      clientHeight: 600,
      clientWidth: 400,
      style: { setProperty() {}, removeProperty() {}, cssText: "" },
      dataset: {},
      children: [],
      options: [],
      firstElementChild: null,
      lastElementChild: null,
      classList: {
        add(c) { cls.add(c); notifyCls(); },
        remove(c) { cls.delete(c); notifyCls(); },
        toggle(c, on) { if (on === undefined) { if (cls.has(c)) cls.delete(c); else cls.add(c); } else if (on) cls.add(c); else cls.delete(c); notifyCls(); },
        contains(c) { return cls.has(c); },
      },
      parentElement: { querySelector: () => makeEl("sub"), closest: () => null },
      querySelector: () => makeEl("q"),
      querySelectorAll: () => [],
      addEventListener(t, fn) { if (!evs.has(t)) evs.set(t, []); evs.get(t).push(fn); },
      removeEventListener() {},
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      append() {},
      prepend() {},
      after() {},
      before() {},
      replaceChildren() {},
      insertAdjacentHTML() {},
      contains: () => false,
      remove() {},
      dispatchEvent(e) { for (const fn of evs.get(e.type) || []) fn(e); },
      setAttribute() {},
      getAttribute() { return ""; },
      removeAttribute() {},
      hasAttribute: () => false,
      closest: () => null,
      focus() {},
      blur() {},
      setSelectionRange() {},
      scrollIntoView() {},
      click() { for (const fn of evs.get("click") || []) fn({ target: this, preventDefault() {}, stopImmediatePropagation() {} }); },
    });
    return el;
  };
  const els = new Map();
  const getEl = (id) => { if (!els.has(id)) els.set(id, makeEl(id)); return els.get(id); };
  getEl("viewer").classList.add("hidden");
  getEl("lightbox").classList.add("hidden");
  const docListeners = new Map();
  const winListeners = new Map();
  const apiCalls = [];
  const sentMsgs = [];
  let confirmReply = false;
  let confirmCalls = 0;

  const activeTimers = new Set();
  const trackTimeout = (fn, ms, ...a) => {
    const id = setTimeout(() => { activeTimers.delete(id); fn(...a); }, ms);
    if (id.unref) id.unref();
    activeTimers.add(id);
    return id;
  };
  const trackInterval = (fn, ms, ...a) => {
    const id = setInterval(fn, ms, ...a);
    if (id.unref) id.unref();
    activeTimers.add(id);
    return id;
  };
  const untrackTimer = (id) => { activeTimers.delete(id); clearTimeout(id); clearInterval(id); };
  const vAppBox = {
    console, URL, URLSearchParams, Headers, Response, AbortController, AbortSignal, EventTarget, DOMException, Uint8Array, ArrayBuffer, TextEncoder, TextDecoder, Map, Set, Promise,
    setTimeout: trackTimeout, clearTimeout: untrackTimer, setInterval: trackInterval, clearInterval: untrackTimer, performance, requestAnimationFrame: (f) => trackTimeout(f, 0), cancelAnimationFrame: untrackTimer,
    MutationObserver: class {
      constructor(cb) { this.cb = cb; }
      observe(target) {
        if (!classObservers.has(target)) classObservers.set(target, []);
        classObservers.get(target).push(this.cb);
      }
      disconnect() {}
    },
    ResizeObserver: class { observe() {} disconnect() {} },
    IntersectionObserver: class { observe() {} disconnect() {} },
    CustomEvent: class { constructor(t, o) { this.type = t; this.detail = o?.detail; } },
    HTMLSelectElement: class { get value() { return this._val || ""; } set value(v) { this._val = String(v); } },
    HTMLInputElement: class { get value() { return this._val || ""; } set value(v) { this._val = String(v); } },
    HTMLTextAreaElement: class { get value() { return this._val || ""; } set value(v) { this._val = String(v); } },
    matchMedia: () => ({ matches: false, addEventListener() {} }),
    innerWidth: 1024,
    innerHeight: 768,
    visualViewport: { height: 768, addEventListener() {} },
    I18N: { lang: "zh", pref: "zh", t: (s) => s, apply() {} },
    Theme: { pref: "ss-light", skin: "shise", set() {}, apply() {}, setType() {}, type: { fs: "m" }, fonts: [] },
    localStorage: (() => {
      const m = new Map();
      return {
        getItem: (k) => (m.has(k) ? m.get(k) : null),
        setItem: (k, v) => { m.set(k, String(v)); sentMsgs.push({ t: "pref_set", k, v: String(v) }); },
        removeItem: (k) => { m.delete(k); sentMsgs.push({ t: "pref_del", k }); },
      };
    })(),
    sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    location: { href: "https://v.surface.hachimia.invalid/surface.html", origin: "https://v.surface.hachimia.invalid", search: "", hash: "" },
    navigator: { languages: ["zh-CN"], language: "zh-CN" },
    confirm: () => { confirmCalls++; return confirmReply; },
    alert: () => {},
    getComputedStyle: () => ({ lineHeight: "20px", paddingTop: "8px", paddingLeft: "8px", paddingRight: "8px", font: "14px mono", tabSize: "2", whiteSpace: "pre-wrap", wordBreak: "normal", overflowWrap: "break-word" }),
    __ccSurfaceSend: (m) => sentMsgs.push(m),
    __ccSurfaceBoot: { mode: "viewer", page: "/w/report.txt ", sub: "", prefs: {} },
    document: {
      hidden: false,
      readyState: "complete",
      documentElement: { classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } }, dataset: {}, style: { setProperty() {} } },
      head: makeEl("head"),
      body: makeEl("body"),
      getElementById: (id) => getEl(id),
      querySelector: (s) => (s === ".top-acts" || s === "#tb-tools .tb-in" ? getEl(s) : null),
      querySelectorAll: () => [],
      createElement: () => makeEl("dyn"),
      createDocumentFragment: () => makeEl("frag"),
      addEventListener(t, fn) { if (!docListeners.has(t)) docListeners.set(t, []); docListeners.get(t).push(fn); },
      dispatchEvent() {},
      execCommand: () => true,
    },
    addEventListener(t, fn) { if (!winListeners.has(t)) winListeners.set(t, []); winListeners.get(t).push(fn); },
    fetch: async (url) => {
      const u = String(url);
      apiCalls.push(u);
      if (u.startsWith("/api/file/stat?")) {
        const p = new URL(u, "https://x").searchParams.get("path");
        return new Response(JSON.stringify({ path: p, dir: false, size: 12, mtime: 1001, kind: "text" }), { status: 200, headers: { "content-type": "application/json" } });
      }
      if (u.startsWith("/api/file?")) {
        return new Response("hello spaced", { status: 200, headers: { "x-mtime": "1001", "content-type": "text/plain" } });
      }
      if (u.startsWith("/api/git/status?")) {
        return new Response(JSON.stringify({ notRepo: true }), { status: 200, headers: { "content-type": "application/json" } });
      }
      return new Response(JSON.stringify({}), { status: 200, headers: { "content-type": "application/json" } });
    },
  };
  vAppBox.window = vAppBox;
  vm.runInNewContext(assembled, vAppBox, { filename: "viewer-behavior.js" });
  await new Promise((r) => setTimeout(r, 40));

  const statCall = apiCalls.find((u) => u.startsWith("/api/file/stat?"));
  ok(statCall === "/api/file/stat?path=%2Fw%2Freport.txt%20",
    `#5 __sfEnterViewer preserves trailing space in /api/file/stat, got: ${statCall}`);

  // Simulate editing #vw-text -> dirty state + pagehide draft flush + back confirm
  const ta = getEl("vw-text");
  ta.value = "edited spaced draft";
  ta.dispatchEvent({ type: "input" });
  ok(sentMsgs.some((m) => m.t === "viewer_dirty" && m.dirty === true && m.path === "/w/report.txt "),
    "#4 editing viewer emits viewer_dirty=true with canonical path");

  for (const fn of winListeners.get("pagehide") || []) fn({ type: "pagehide" });
  const flushedDraft = sentMsgs.find((m) => m.t === "pref_set" && m.k === "cc.draft:/w/report.txt ");
  ok(flushedDraft && JSON.parse(flushedDraft.v).text === "edited spaced draft",
    "#4 pagehide flushes unsaved draft immediately before WebView teardown");

  sentMsgs.length = 0;
  confirmReply = false;
  vAppBox.__ccSurfaceCtrl.onMessage({ t: "back", id: 1 });
  ok(confirmCalls === 1 && !getEl("viewer").classList.contains("hidden")
    && sentMsgs.some((m) => m.t === "back_res" && m.id === 1 && m.handled === true)
    && !sentMsgs.some((m) => m.t === "action" && m.act === "close"),
    "#4 cancelling back confirmation keeps dirty viewer open");

  confirmReply = true;
  vAppBox.__ccSurfaceCtrl.onMessage({ t: "back", id: 2 });
  await new Promise((r) => setTimeout(r, 220));
  ok(confirmCalls === 2 && getEl("viewer").classList.contains("hidden")
    && sentMsgs.some((m) => m.t === "pref_del" && m.k === "cc.draft:/w/report.txt ")
    && sentMsgs.some((m) => m.t === "viewer_dirty" && m.dirty === false)
    && sentMsgs.some((m) => m.t === "action" && m.act === "close"),
    "#4 confirming back discard closes viewer, clears draft, and emits viewer_dirty=false + close");
  for (const id of activeTimers) { clearTimeout(id); clearInterval(id); }
  activeTimers.clear();
}

// #33: i18n.js + surface-shim.js preserve "auto" across en -> ja without pinning resolved language
{
  const i18nSrc = fs.readFileSync(path.join(WEB, "i18n.js"), "utf8");
  function runLangBoot(langs) {
    const lSent = [];
    const lListeners = new Map();
    const lBox = {
      console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer,
      btoa: (s) => Buffer.from(s, "binary").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("binary"),
      I18N_LANGS: [{ code: "zh", name: "中文", match: ["zh"] }, { code: "en", name: "English", match: ["en"] }, { code: "ja", name: "日本語", match: ["ja"] }],
      navigator: { languages: langs, language: langs[0] },
      location: { href: "https://l.surface.hachimia.invalid/surface.html", origin: "https://l.surface.hachimia.invalid", search: "", pathname: "/surface.html", hash: "", reload() {} },
      history: { replaceState() {} },
      document: {
        readyState: "complete",
        documentElement: { style: { setProperty() {} }, lang: "", dir: "ltr" },
        getElementById: () => null,
        querySelectorAll: () => [],
        write() {},
        addEventListener() {},
      },
      __CC_SURFACE_BOOT: { mode: "settings", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: { "ccapp.lang": "auto" } },
      fetch: async () => new Response("{}", { status: 200 }),
      addEventListener(t, fn) { if (!lListeners.has(t)) lListeners.set(t, []); lListeners.get(t).push(fn); },
    };
    lBox.window = lBox;
    vm.runInNewContext(shimSrc, lBox, { filename: "surface-shim-lang.js" });
    vm.runInNewContext(i18nSrc, lBox, { filename: "i18n.js" });
    const lPort = { start() {}, postMessage(r) { lSent.push(JSON.parse(r)); }, set onmessage(_) {}, get onmessage() { return null; } };
    for (const fn of lListeners.get("message") || []) fn({ data: "hachimia-surface", ports: [lPort] });
    return { I18N: lBox.I18N, ls: lBox.localStorage, sent: lSent };
  }
  const enRun = runLangBoot(["en-US"]);
  const langSync = enRun.sent.find((m) => m.t === "theme_sync" && m.kind === "lang");
  ok(enRun.I18N.pref === "auto" && enRun.I18N.lang === "en" && langSync && langSync.pref === "auto",
    "#33 auto preference resolves en while reporting pref=auto to native bridge");
  const jaRun = runLangBoot(["ja-JP"]);
  ok(jaRun.I18N.pref === "auto" && jaRun.I18N.lang === "ja",
    "#33 rebuilt surface with auto preference follows OS switch en -> ja");

  // R2B-05: I18N.setLang waits for pref_ack before calling location.reload()
  const ackSent = [];
  const ackListeners = new Map();
  let ackPortOnMsg = null;
  let ackReloads = 0;
  const ackBox = {
    console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer, Map, Set, Promise,
    setTimeout, clearTimeout,
    btoa: (s) => Buffer.from(s, "binary").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("binary"),
    I18N_LANGS: [{ code: "zh", name: "中文", match: ["zh"] }, { code: "en", name: "English", match: ["en"] }, { code: "fr", name: "Français", match: ["fr"] }],
    navigator: { languages: ["zh-CN"], language: "zh-CN" },
    location: { href: "https://l.surface.hachimia.invalid/surface.html", origin: "https://l.surface.hachimia.invalid", search: "", pathname: "/surface.html", hash: "", reload() { ackReloads++; } },
    history: { replaceState() {} },
    document: { readyState: "complete", documentElement: { style: { setProperty() {} }, lang: "", dir: "ltr" }, getElementById: () => null, querySelectorAll: () => [], write() {}, addEventListener() {} },
    __CC_SURFACE_BOOT: { mode: "settings", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: { "ccapp.lang": "fr" } },
    fetch: async () => new Response("{}", { status: 200 }),
    addEventListener(t, fn) { if (!ackListeners.has(t)) ackListeners.set(t, []); ackListeners.get(t).push(fn); },
  };
  ackBox.window = ackBox;
  vm.runInNewContext(shimSrc, ackBox, { filename: "surface-shim-ack.js" });
  vm.runInNewContext(i18nSrc, ackBox, { filename: "i18n-ack.js" });
  const ackPort = { start() {}, postMessage(r) { ackSent.push(JSON.parse(r)); }, set onmessage(f) { ackPortOnMsg = f; }, get onmessage() { return ackPortOnMsg; } };
  for (const fn of ackListeners.get("message") || []) fn({ data: "hachimia-surface", ports: [ackPort] });
  ackSent.length = 0;
  ackBox.I18N.setLang("auto");
  ok(ackReloads === 0, "R2B-05 I18N.setLang defers location.reload until pref_ack");
  const ackReq = ackSent.find((m) => m.t === "pref_set" && m.k === "ccapp.lang" && m.v === "auto");
  ok(ackReq && ackReq.ackId > 0, "R2B-05 ccapp.lang pref_set carries ackId");
  ackPortOnMsg({ data: JSON.stringify({ t: "pref_ack", id: ackReq.ackId, k: "ccapp.lang" }) });
  await new Promise((r) => setTimeout(r, 10));
  ok(ackReloads === 1, "R2B-05 I18N.setLang triggers location.reload after pref_ack");
}

// #34: Two parallel Theme.js + surface-shim.js panes sync font size data-fs="xl" without echo
{
  const themeSrc = fs.readFileSync(path.join(WEB, "theme.js"), "utf8");
  function makeThemePane() {
    const pSent = [];
    const pListeners = new Map();
    let pPortOnMsg = null;
    const pPort = { start() {}, postMessage(r) { pSent.push(JSON.parse(r)); }, set onmessage(f) { pPortOnMsg = f; }, get onmessage() { return pPortOnMsg; } };
    const docEl = { dataset: {}, style: { setProperty() {} } };
    const pBox = {
      console, URL, URLSearchParams, Headers, Response, EventTarget, DOMException, Uint8Array, ArrayBuffer,
      btoa: (s) => Buffer.from(s, "binary").toString("base64"),
      atob: (s) => Buffer.from(s, "base64").toString("binary"),
      CSS: { supports: () => true },
      CustomEvent: class { constructor(t, o) { this.type = t; this.detail = o?.detail; } },
      matchMedia: () => ({ matches: false, addEventListener() {} }),
    innerWidth: 1024,
    innerHeight: 768,
    visualViewport: { height: 768, addEventListener() {} },
      location: { href: "https://t.surface.hachimia.invalid/surface.html", origin: "https://t.surface.hachimia.invalid", hash: "" },
      document: {
        documentElement: docEl,
        head: { appendChild() {} },
        getElementById: () => null,
        querySelector: () => null,
        querySelectorAll: () => [],
        createElement: () => ({ id: "", textContent: "" }),
        addEventListener() {},
        dispatchEvent() {},
      },
      __CC_SURFACE_BOOT: { mode: "page", sysDark: false, wallColor: "", insets: { left: 0, top: 0, right: 0, bottom: 0 }, prefs: { "ccapp.theme": "ss-light", "ccapp.fs": "m", "cc.ui": "{}" } },
      fetch: async () => new Response("{}", { status: 200 }),
      addEventListener(t, fn) { if (!pListeners.has(t)) pListeners.set(t, []); pListeners.get(t).push(fn); },
    };
    pBox.window = pBox;
    vm.runInNewContext(shimSrc, pBox, { filename: "surface-shim-theme.js" });
    vm.runInNewContext(themeSrc, pBox, { filename: "theme.js" });
    for (const fn of pListeners.get("message") || []) fn({ data: "hachimia-surface", ports: [pPort] });
    return { box: pBox, docEl, sent: pSent, deliver: (m) => pPortOnMsg({ data: JSON.stringify(m) }) };
  }
  const paneA = makeThemePane(), paneB = makeThemePane();
  ok(paneA.docEl.dataset.fs === "m" && paneB.docEl.dataset.fs === "m", "#34 both panes start at data-fs=m");
  paneA.sent.length = 0; paneB.sent.length = 0;
  const syncMsg = { t: "theme", sysDark: false, themePref: "ss-light", fs: "xl", uifont: "cc", readfont: "serif", uiJson: "{}" };
  paneA.deliver(syncMsg);
  paneB.deliver(syncMsg);
  ok(paneA.docEl.dataset.fs === "xl" && paneB.docEl.dataset.fs === "xl"
    && paneA.box.localStorage.getItem("ccapp.fs") === "xl" && paneB.box.localStorage.getItem("ccapp.fs") === "xl",
    "#34 theme broadcast updates localStorage ccapp.fs and data-fs=xl on both parallel panes");
  ok(paneA.sent.length === 0 && paneB.sent.length === 0,
    "#34 incoming theme font-size sync produces zero echo back to native");
}

// #31: native-admin retires CODE editor tab cleanly
{
  const adminHostSrc = fs.readFileSync(path.join(ROOT, "android/assets/native-admin/admin-host.js"), "utf8");
  const adminExtrasSrc = fs.readFileSync(path.join(ROOT, "android/assets/native-admin/admin-extras.js"), "utf8");
  const mkNode = (tag) => {
    const kids = [];
    return {
      tag,
      className: "",
      textContent: "",
      hidden: false,
      type: "",
      disabled: false,
      children: kids,
      style: { setProperty() {} },
      classList: { toggle() {} },
      setAttribute() {},
      append(...n) { kids.push(...n); },
      replaceChildren(...n) { kids.length = 0; kids.push(...n); },
      addEventListener() {},
      querySelector: () => null,
    };
  };
  const navNode = mkNode("nav"), pageNode = mkNode("div"), noticeNode = mkNode("div");
  const aWinListeners = new Map();
  const aBox = {
    console, JSON, Map, Promise, setTimeout, clearTimeout,
    scrollTo() {},
    document: {
      documentElement: { style: { setProperty() {} }, lang: "zh", dir: "ltr" },
      getElementById: (id) => (id === "page" ? pageNode : id === "sections" ? navNode : id === "notice" ? noticeNode : null),
      createElement: (tag) => mkNode(tag),
    },
    addEventListener(t, fn) { if (!aWinListeners.has(t)) aWinListeners.set(t, []); aWinListeners.get(t).push(fn); },
    removeEventListener() {},
  };
  aBox.window = aBox;
  vm.runInNewContext(adminHostSrc, aBox, { filename: "admin-host.js" });
  vm.runInNewContext(adminExtrasSrc, aBox, { filename: "admin-extras.js" });
  let aPortOnMsg = null;
  const aPort = { postMessage() {}, set onmessage(f) { aPortOnMsg = f; }, close() {} };
  for (const fn of aWinListeners.get("message") || []) fn({ isTrusted: true, data: "hachimia-tool", ports: [aPort] });
  aPortOnMsg({ data: JSON.stringify({ type: "init", section: "GIT", workspace: true, composer: true }) });
  const tabLabels = navNode.children.map((b) => b.textContent);
  ok(!tabLabels.includes("Code editor") && !tabLabels.includes("代码编辑"),
    `#31 native-admin hides retired CODE tab (got tabs: ${tabLabels.join(", ")})`);
}

const drawableDir = path.join(ROOT, "android/res/drawable");
for (const icon of ["ic_term.xml", "ic_palette.xml", "ic_settings.xml", "ic_swap.xml", "ic_logout.xml", "ic_bolt.xml", "ic_bolt_solid.xml"]) {
  ok(fs.existsSync(path.join(drawableDir, icon)), `vector drawable exists: ${icon}`);
}
const boltXml = fs.readFileSync(path.join(drawableDir, "ic_bolt.xml"), "utf8");
ok(boltXml.includes('fillColor="#00000000"') && boltXml.includes("strokeColor="),
  "ic_bolt.xml is stroke-only outline matching web caps icon");
const topbarSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/ui/shell/ChatTopbarMenu.java"), "utf8");
ok(topbarSrc.includes('"ic_term"') && topbarSrc.includes('"ic_palette"'),
  "ChatTopbarMenu uses production-aligned ic_term and ic_palette icons");
const acctSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/ui/shell/NativeSettingsEntry.java"), "utf8");
ok(acctSrc.includes('"ic_settings"') && acctSrc.includes('"ic_swap"') && acctSrc.includes('"ic_refresh"') && acctSrc.includes('"ic_logout"'),
  "NativeSettingsEntry uses production-aligned account menu icons");

// 4. Verify production-protected paths remain untouched, and P4 single-APK / SurfaceBridgeRouter contracts hold
const dirty = execFileSync("git", ["status", "--porcelain", "--", "gateway/web", "android/AndroidManifest.xml"], {
  cwd: ROOT,
  encoding: "utf8",
}).trim();
ok(dirty === "", `production-protected files must have 0 modifications, got:\n${dirty}`);

const mainActPath = path.join(ROOT, "android/java/ha/chi/mia/MainActivity.java");
const mainActSrc = fs.readFileSync(mainActPath, "utf8");
const mainActLines = mainActSrc.split("\n").length - (mainActSrc.endsWith("\n") ? 1 : 0);
ok(mainActLines <= 2200, `MainActivity.java line count ${mainActLines} must be <= 2200`);
ok(mainActSrc.includes("showNative(") && mainActSrc.includes("MainBridgeShareHelper"),
  "MainActivity P4 cutover uses showNative() and MainBridgeShareHelper");
ok(!mainActSrc.includes("showWeb(") && !mainActSrc.includes("writeGatewayCookie"),
  "MainActivity P4 cutover removes showWeb() and writeGatewayCookie");
ok(mainActSrc.includes("SurfaceSaveAsHelper.onActivityResult("),
  "MainActivity onActivityResult delegates SAF save_as results to SurfaceSaveAsHelper");
ok(!fs.existsSync(path.join(ROOT, "android/java-dev/ha/chi/mia/DevBridgeProvider.java")),
  "dual-APK DevBridgeProvider.java is absent");

const surfacePaneSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/ui/web/NativeWebSurfacePane.java"), "utf8");
ok(/new\s+SurfaceBridgeRouter\([\s\S]*?mode\s*==\s*Mode\.SETTINGS/.test(surfacePaneSrc),
  "NativeWebSurfacePane passes (mode == Mode.SETTINGS) as allowHostMaintenance to SurfaceBridgeRouter");

const routerSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/ui/web/SurfaceBridgeRouter.java"), "utf8");
const routerLines = routerSrc.split("\n").length - (routerSrc.endsWith("\n") ? 1 : 0);
ok(routerLines <= 450, `SurfaceBridgeRouter.java line count ${routerLines} must be <= 450`);
const actionStart = routerSrc.indexOf("void handleAction(");
const actionEnd = routerSrc.indexOf("void openExternalUrl(", actionStart);
const actionBody = actionStart >= 0 && actionEnd > actionStart ? routerSrc.slice(actionStart, actionEnd) : routerSrc;
ok(routerSrc.includes("boolean allowHostMaintenance"),
  "SurfaceBridgeRouter declares allowHostMaintenance gate");
ok(/if\s*\(\s*allowHostMaintenance\s*\)[\s\S]{0,120}NativeHostBridge\.requestPickDevkit\(/.test(actionBody)
  || /"pick_devkit"[\s\S]{0,120}allowHostMaintenance[\s\S]{0,120}NativeHostBridge\.requestPickDevkit\(/.test(actionBody),
  "SurfaceBridgeRouter gates pick_devkit on allowHostMaintenance");
ok(/"uninstall"[\s\S]{0,220}allowHostMaintenance[\s\S]{0,220}"devkit"[\s\S]{0,120}"claude"[\s\S]{0,120}"agy"[\s\S]{0,160}NativeHostBridge\.requestUninstall\(/.test(actionBody)
  || /"uninstall"[\s\S]{0,220}allowHostMaintenance[\s\S]{0,260}NativeHostBridge\.requestUninstall\([\s\S]{0,220}"devkit"/.test(actionBody),
  "SurfaceBridgeRouter gates uninstall on allowHostMaintenance and allowlists devkit/claude/agy");
ok(routerSrc.indexOf("NativeHostBridge.requestPickDevkit(") === routerSrc.lastIndexOf("NativeHostBridge.requestPickDevkit(")
  && routerSrc.indexOf("NativeHostBridge.requestUninstall(") === routerSrc.lastIndexOf("NativeHostBridge.requestUninstall("),
  "SurfaceBridgeRouter only invokes requestPickDevkit/requestUninstall inside gated handleAction");

const shareHelperSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/MainBridgeShareHelper.java"), "utf8");
ok(shareHelperSrc.includes("Notify.ACTION_OPEN") && shareHelperSrc.includes('"session"')
  && shareHelperSrc.includes("Intent.ACTION_SEND") && shareHelperSrc.includes("Intent.ACTION_SEND_MULTIPLE")
  && shareHelperSrc.includes("dialogGuard.guard(") && shareHelperSrc.includes("uris.size() > 32")
  && shareHelperSrc.includes("NativeHostBridge.hasProvedGatewayCredentials()"),
  "MainBridgeShareHelper enforces gateway-ready gating, Notify session open, and guarded share limits");

console.log(`PASS test-native-surface (${passed} assertions)`);
