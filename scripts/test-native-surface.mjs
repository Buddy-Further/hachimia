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

// Minimal CCApp surface (no privileged methods)
ok(sandbox.CCApp.nightMode() === true, "CCApp.nightMode reflects boot sysDark");
ok(sandbox.CCApp.wallColor() === "#4285f4", "CCApp.wallColor reflects boot wallColor");
for (const forbidden of ["keyed", "privShot", "ensureGateway", "unfreeze", "pickDevkit", "uninstall", "paneOpen"]) {
  ok(sandbox.CCApp[forbidden] === undefined, `CCApp does not expose privileged method ${forbidden}`);
}

// Handshake over WebMessagePort
for (const fn of listeners.get("message") || []) {
  fn({ data: "hachimia-surface", ports: [fakePort] });
}
ok(sent.some((m) => m.t === "ready"), "handshake posts ready message");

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

// 4. Verify production-protected paths remain untouched, and MainActivity.java obeys R2.1 + line-limit invariants
const dirty = execFileSync("git", ["status", "--porcelain", "--", "gateway/web", "android/AndroidManifest.xml", "scripts/build.sh"], {
  cwd: ROOT,
  encoding: "utf8",
}).trim();
ok(dirty === "", `production-protected files must have 0 modifications, got:\n${dirty}`);

const mainActPath = path.join(ROOT, "android/java/ha/chi/mia/MainActivity.java");
const mainActSrc = fs.readFileSync(mainActPath, "utf8");
const mainActLines = mainActSrc.split("\n").length - (mainActSrc.endsWith("\n") ? 1 : 0);
ok(mainActLines <= 3080, `MainActivity.java line count ${mainActLines} must be <= 3080`);
ok(mainActSrc.includes("if (AppConfig.BRIDGE_ONLY)") && mainActSrc.includes("bridgeShare = new MainBridgeShareHelper("),
  "MainActivity BRIDGE_ONLY branch delegates cold/hot intent & share handling to MainBridgeShareHelper");
ok(mainActSrc.includes("SurfaceSaveAsHelper.onActivityResult("),
  "MainActivity onActivityResult delegates SAF save_as results to SurfaceSaveAsHelper");

const shareHelperSrc = fs.readFileSync(path.join(ROOT, "android/java/ha/chi/mia/MainBridgeShareHelper.java"), "utf8");
ok(shareHelperSrc.includes("Notify.ACTION_OPEN") && shareHelperSrc.includes('"session"')
  && shareHelperSrc.includes("Intent.ACTION_SEND") && shareHelperSrc.includes("Intent.ACTION_SEND_MULTIPLE")
  && shareHelperSrc.includes("dialogGuard.guard(") && shareHelperSrc.includes("uris.size() > 32")
  && shareHelperSrc.includes("NativeHostBridge.hasProvedGatewayCredentials()"),
  "MainBridgeShareHelper enforces BRIDGE_ONLY gateway-ready gating, Notify session open, and guarded share limits");

console.log(`PASS test-native-surface (${passed} assertions)`);
