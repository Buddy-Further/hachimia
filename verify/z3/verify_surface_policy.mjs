#!/usr/bin/env node
// verify_surface_policy.mjs — Runs Z3 on 04_surface_policy.smt2, compiles & runs
// VerifySurfacePolicy.java against REAL SurfaceRoutePolicy.java + SurfaceCachePolicy.java,
// and tests Node WHATWG new URL() + real Node http.createServer wire behavior!
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "../..");
const SMT_FILE = path.join(HERE, "04_surface_policy.smt2");
const JAVA_MODEL_DIR = path.join(REPO, "android/java/ha/chi/mia/ui/model");
const VERIFIER_JAVA = path.join(HERE, "VerifySurfacePolicy.java");
const SCRATCH = "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/z3";
const CLASSES_DIR = path.join(SCRATCH, "java-classes");

function unescapeSmtString(raw) {
  let out = raw.replace(/""/g, '"');
  out = out.replace(/\\u\{([0-9a-fA-F]+)\}/g, (_, h) => String.fromCodePoint(parseInt(h, 16)));
  return out;
}

function parseZ3(txt) {
  const out = {};
  let cur = null;
  for (const line of txt.split(/\r?\n/)) {
    const m = /^=== (\S+) ===$/.exec(line.trim());
    if (m) { cur = m[1]; out[cur] = { status: null, vars: {} }; continue; }
    if (!cur) continue;
    const t = line.trim();
    if (t === "sat" || t === "unsat" || t === "unknown") { out[cur].status = t; continue; }
    const re = /\(([A-Za-z0-9_-]+)\s+"((?:""|[^"])*)"\)/g;
    let ms;
    while ((ms = re.exec(line))) out[cur].vars[ms[1]] = unescapeSmtString(ms[2]);
  }
  return out;
}

const z3 = spawnSync("z3", [SMT_FILE], { encoding: "utf8" });
assert.equal(z3.status, 0, `z3 failed:\n${z3.stdout}\n${z3.stderr}`);
const res = parseZ3(z3.stdout);

assert.equal(res.Q1_API_TAB_SPLIT_TRAVERSAL.status, "sat");
assert.equal(res.Q2_STREAM_GET_TAB_TRAVERSAL.status, "sat");
assert.equal(res.Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH.status, "sat");
assert.equal(res.Q4_API_SPACE_AND_CTRL_CHARS.status, "sat");
assert.equal(res.Q5A_IMMUTABLE_VS_RESOLVE_CONTRADICTION.status, "sat");
assert.equal(res.Q5B_READY_PING_PATH_UNCHECKED.status, "sat");
assert.equal(res.Q6_UNSAT_DENIED_ALLOWED_DISJOINT.status, "unsat");
assert.equal(res.Q7_UNSAT_USER_FONT_ID_STRICT_HEX12.status, "unsat");
assert.equal(res.Q8_UNSAT_PREF_DRAFT_BOUNDS.status, "unsat");

const pChat   = res.Q1_API_TAB_SPLIT_TRAVERSAL.vars.p_chat;
const pPerm   = res.Q1_API_TAB_SPLIT_TRAVERSAL.vars.p_perm;
const pStream = res.Q2_STREAM_GET_TAB_TRAVERSAL.vars.p_stream;
const pApp    = res.Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH.vars.p_app;
const pIdx    = res.Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH.vars.p_idx;
const pLay    = res.Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH.vars.p_lay;
const pBg     = res.Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH.vars.p_bg;
const pSpace  = res.Q4_API_SPACE_AND_CTRL_CHARS.vars.p_space;
const pCtrl   = res.Q4_API_SPACE_AND_CTRL_CHARS.vars.p_ctrl;
const pHidden = res.Q5A_IMMUTABLE_VS_RESOLVE_CONTRADICTION.vars.p_hidden;
const pDir    = res.Q5A_IMMUTABLE_VS_RESOLVE_CONTRADICTION.vars.p_dir;
const pPing   = res.Q5B_READY_PING_PATH_UNCHECKED.vars.p;

// 1. Verify WHATWG new URL() normalization in Node (exact gateway/server.mjs:94 parser)
assert.equal(new URL(pChat, "http://127.0.0.1:9793").pathname, "/api/chat");
assert.equal(new URL(pPerm, "http://127.0.0.1:9793").pathname, "/api/perm/answer");
assert.equal(new URL(pStream, "http://127.0.0.1:9793").pathname, "/api/events");
console.log(`[node] WHATWG new URL() normalization CONFIRMED:`);
console.log(`  ${JSON.stringify(pChat)} -> ${new URL(pChat, "http://127.0.0.1:9793").pathname}`);
console.log(`  ${JSON.stringify(pPerm)} -> ${new URL(pPerm, "http://127.0.0.1:9793").pathname}`);
console.log(`  ${JSON.stringify(pStream)} -> ${new URL(pStream, "http://127.0.0.1:9793").pathname}`);

// 2. Compile & execute VerifySurfacePolicy.java against REAL SurfaceRoutePolicy & SurfaceCachePolicy
fs.rmSync(CLASSES_DIR, { recursive: true, force: true });
fs.mkdirSync(CLASSES_DIR, { recursive: true });
try {
  const jc = spawnSync("javac", [
    "-d", CLASSES_DIR,
    path.join(JAVA_MODEL_DIR, "SurfaceRoutePolicy.java"),
    path.join(JAVA_MODEL_DIR, "SurfaceCachePolicy.java"),
    VERIFIER_JAVA,
  ], { encoding: "utf8" });
  assert.equal(jc.status, 0, `javac failed:\n${jc.stdout}\n${jc.stderr}`);

  const jrun = spawnSync("java", [
    "-cp", CLASSES_DIR, "VerifySurfacePolicy",
    pChat, pPerm, pStream, pApp, pIdx, pLay, pBg, pSpace, pCtrl, pHidden, pDir, pPing,
  ], { encoding: "utf8" });
  assert.equal(jrun.status, 0, `java VerifySurfacePolicy failed:\n${jrun.stdout}\n${jrun.stderr}`);
  process.stdout.write(jrun.stdout);
} finally {
  fs.rmSync(CLASSES_DIR, { recursive: true, force: true });
}

// 3. Test REAL Node http.createServer (llhttp) wire behavior for raw \t, space, and \x7f
const srv = http.createServer((req, res) => {
  const u = new URL(req.url, "http://127.0.0.1:9793");
  res.writeHead(200, { "content-type": "application/json" });
  res.end(JSON.stringify({ rawUrl: req.url, pathname: u.pathname }));
});
await new Promise((ok) => srv.listen(0, "127.0.0.1", ok));
const port = srv.address().port;

const sendRawTarget = (target) => new Promise((resolve) => {
  const sock = net.connect(port, "127.0.0.1", () => {
    sock.write(`GET ${target} HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nConnection: close\r\n\r\n`);
  });
  let out = "";
  sock.on("data", (d) => (out += d.toString("latin1")));
  sock.on("end", () => resolve(out.split("\r\n")[0] + " | body=" + (out.split("\r\n\r\n")[1] || "")));
  sock.on("error", (e) => resolve("ERR:" + e.message));
});

try {
  console.log(`[node-http] wire probe TAB (${JSON.stringify(pChat)}): ${await sendRawTarget(pChat)}`);
  console.log(`[node-http] wire probe SPACE (${JSON.stringify(pSpace)}): ${await sendRawTarget(pSpace)}`);
  console.log(`[node-http] wire probe DEL (${JSON.stringify(pCtrl)}): ${await sendRawTarget(pCtrl)}`);
} finally {
  await new Promise((ok) => srv.close(ok));
}

console.log("\n[surface-policy] DONE: 9 Z3 queries verified against REAL Java SurfaceRoutePolicy/SurfaceCachePolicy + Node http/URL.");
