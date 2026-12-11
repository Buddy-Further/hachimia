// 静态 Gzip + hljs-worker 回归测试（P0 静态 Gzip 分流与 HMAC 验签隔离 / P2 超长代码块 Web Worker 高亮）
import "../gw/config.mjs";
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import vm from "node:vm";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";
import { serveStatic, _staticForTest } from "../gw/http.mjs";
import { staticMac } from "../gw/access.mjs";

const GW = fileURLToPath(new URL("../", import.meta.url));
const WEB = process.env.CCAPP_TEST_WEB || path.join(GW, "web");
const readWeb = (rel) => fs.readFileSync(path.join(WEB, rel), "utf8");

// ── P0: 外部浏览器静态 Gzip 分流与 App WebView HMAC 验签隔离 ──────────
function rawGet(port, reqPath, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: "127.0.0.1", port, path: reqPath, method: "GET", headers }, (res) => {
      const chunks = [];
      res.on("data", (c) => chunks.push(c));
      res.on("end", () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    });
    req.on("error", reject);
    req.end();
  });
}

test("P0 静态 Gzip：外部浏览器走 gzip 缓存减重，App WebView（带 X-CC-Nonce）与 q=0/小文件/二进制绝不压缩", async (t) => {
  const srv = http.createServer((req, res) => serveStatic(req, res, new URL(req.url, "http://x").pathname));
  await new Promise((ok) => srv.listen(0, "127.0.0.1", ok));
  t.after(() => srv.close());
  const port = srv.address().port;

  // 1) 外部浏览器请求大型文本静态资源（xterm.css / xterm.js）：走 gzip 且解压逐字节还原
  for (const [p, rawExpected] of [
    ["/xterm.css", fs.readFileSync(path.join(WEB, "xterm.css"))],
    ["/xterm.js", fs.readFileSync(path.join(WEB, "xterm.js"))],
  ]) {
    const r = await rawGet(port, p, { "accept-encoding": "br, gzip, deflate" });
    assert.equal(r.status, 200);
    assert.equal(r.headers["content-encoding"], "gzip", p + " 应返回 gzip");
    assert.match(String(r.headers["vary"] || ""), /accept-encoding/i);
    assert.ok(r.body.length < rawExpected.length * 0.5, `${p} gzip 后应显著变小 (${r.body.length} vs ${rawExpected.length})`);
    assert.deepEqual(zlib.gunzipSync(r.body), rawExpected, p + " 解压后必须逐字节一致");
  }

  // 2) xterm.js 连续两次请求（第二次命中缓存）均解压一致，且显著减重
  const jsRaw = await rawGet(port, "/xterm.js", { "accept-encoding": "identity" });
  assert.equal(jsRaw.status, 200);
  assert.equal(jsRaw.headers["content-encoding"], undefined);
  const jsGz1 = await rawGet(port, "/xterm.js", { "accept-encoding": "gzip" });
  const jsGz2 = await rawGet(port, "/xterm.js", { "accept-encoding": "gzip" });
  assert.equal(jsGz1.headers["content-encoding"], "gzip");
  assert.equal(jsGz2.headers["content-encoding"], "gzip");
  assert.ok(jsGz1.body.length < jsRaw.body.length * 0.5);
  assert.deepEqual(zlib.gunzipSync(jsGz1.body), jsRaw.body);
  assert.deepEqual(zlib.gunzipSync(jsGz2.body), jsRaw.body);

  // 3) 带 X-CC-Nonce（App WebView 验签契约）：即使声明 Accept-Encoding: gzip 也绝不压缩，且 x-cc-mac 与原文匹配
  const nonce = "0123456789abcdef0123456789abcdef";
  const rApp = await rawGet(port, "/xterm.js", { "accept-encoding": "gzip", "x-cc-nonce": nonce });
  assert.equal(rApp.status, 200);
  assert.equal(rApp.headers["content-encoding"], undefined, "带 X-CC-Nonce 绝不能走 gzip");
  assert.deepEqual(rApp.body, jsRaw.body);
  const wantMac = staticMac(nonce, "/xterm.js", jsRaw.body, "127.0.0.1");
  if (wantMac) assert.equal(rApp.headers["x-cc-mac"], wantMac);

  // 4) gzip;q=0 / 带扩展参数或空格的 q=0 显式禁用时不压缩；x-gzip 可走 gzip
  for (const ae of ["gzip;q=0, identity", "gzip; foo=1; q=0", "gzip; q = 0"]) {
    const rQ0 = await rawGet(port, "/xterm.css", { "accept-encoding": ae });
    assert.equal(rQ0.status, 200);
    assert.equal(rQ0.headers["content-encoding"], undefined, `Accept-Encoding: ${ae} 不应压缩`);
  }
  const rXgz = await rawGet(port, "/xterm.css", { "accept-encoding": "x-gzip" });
  assert.equal(rXgz.status, 200);
  assert.equal(rXgz.headers["content-encoding"], "gzip");

  // 5) 小文本文件（<4KB）与已压缩二进制文件（.jpg）不压缩
  const rSmall = await rawGet(port, "/xterm-addon-fit.js", { "accept-encoding": "gzip" });
  assert.equal(rSmall.status, 200);
  assert.equal(rSmall.headers["content-encoding"], undefined);
  const rJpg = await rawGet(port, "/qq-group.jpg", { "accept-encoding": "gzip" });
  assert.equal(rJpg.status, 200);
  assert.equal(rJpg.headers["content-encoding"], undefined);

  // 6) 静态流量配额归零
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(_staticForTest.pending(), 0);
});

// ── P2: 同源 Classic Worker 语法高亮（hljs-worker.js）──────────────────
test("P2 hljs-worker.js：加载真实 highlight.min.js 高亮长代码块并拦截未知语言与超预算输入", () => {
  const workerSrc = readWeb("vendor/hljs/hljs-worker.js");
  const hljsSrc = readWeb("vendor/hljs/highlight.min.js");
  const replies = [];
  const ctx = {
    console,
    importScripts: (u) => {
      assert.equal(u, "/vendor/hljs/highlight.min.js");
      vm.runInContext(hljsSrc, sandbox);
    },
    postMessage: (m) => replies.push(m),
  };
  ctx.self = ctx;
  ctx.globalThis = ctx;
  const sandbox = vm.createContext(ctx);
  vm.runInContext(workerSrc, sandbox);

  // 1) 120 行 JS 代码块返回带 hljs- token 的真实高亮 HTML
  const longJs = Array.from({ length: 120 }, (_, i) => `const line_${i} = ${i} * 2; // comment`).join("\n");
  sandbox.onmessage({ data: { id: 1, lang: "javascript", text: longJs } });
  assert.equal(replies.length, 1);
  assert.equal(replies[0].id, 1);
  assert.equal(typeof replies[0].html, "string");
  assert.match(replies[0].html, /hljs-keyword/);
  assert.match(replies[0].html, /hljs-comment/);

  // 2) 不支持的语言返回 html: null 且标记 unknown: true
  sandbox.onmessage({ data: { id: 2, lang: "nonexistent-lang-xyz", text: "abc" } });
  assert.deepEqual({ ...replies[1] }, { id: 2, html: null, unknown: true });

  // 3) 超过 600 行或 48000 字预算返回 html: null
  sandbox.onmessage({ data: { id: 3, lang: "javascript", text: "const x = 1;\n".repeat(601) } });
  assert.deepEqual({ ...replies[2] }, { id: 3, html: null });
  sandbox.onmessage({ data: { id: 4, lang: "javascript", text: "a".repeat(48001) } });
  assert.deepEqual({ ...replies[3] }, { id: 4, html: null });

  // 4) 非法消息静默忽略
  sandbox.onmessage({ data: null });
  sandbox.onmessage({ data: { id: 0, lang: "js", text: "1" } });
  assert.equal(replies.length, 4);
});
