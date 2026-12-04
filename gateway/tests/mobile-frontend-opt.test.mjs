// 移动端前端优化回归测试（P0 静态 Gzip + viewport + 历史滑动红线 / P1 隐藏面板 <template> 惰性挂载 / P2 超长代码块 Web Worker 高亮）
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
const cut = (src, a, b) => {
  const i = src.indexOf(a);
  assert.ok(i >= 0, "missing start marker: " + a);
  const j = src.indexOf(b, i);
  assert.ok(j > i, "missing end marker: " + b);
  return src.slice(i, j);
};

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

  // 1) 外部浏览器请求 app.js / style.css / index.html：走 gzip 且解压逐字节还原
  for (const [p, rawExpected] of [
    ["/style.css", fs.readFileSync(path.join(WEB, "style.css"))],
    ["/index.html", fs.readFileSync(path.join(WEB, "index.html"))],
  ]) {
    const r = await rawGet(port, p, { "accept-encoding": "br, gzip, deflate" });
    assert.equal(r.status, 200);
    assert.equal(r.headers["content-encoding"], "gzip", p + " 应返回 gzip");
    assert.match(String(r.headers["vary"] || ""), /accept-encoding/i);
    assert.ok(r.body.length < rawExpected.length * 0.5, `${p} gzip 后应显著变小 (${r.body.length} vs ${rawExpected.length})`);
    assert.deepEqual(zlib.gunzipSync(r.body), rawExpected, p + " 解压后必须逐字节一致");
  }

  // 2) app.js 连续两次请求（第二次命中缓存）均解压一致，且显著减重
  const appRaw = await rawGet(port, "/app.js", { "accept-encoding": "identity" });
  assert.equal(appRaw.status, 200);
  assert.equal(appRaw.headers["content-encoding"], undefined);
  const appGz1 = await rawGet(port, "/app.js", { "accept-encoding": "gzip" });
  const appGz2 = await rawGet(port, "/app.js", { "accept-encoding": "gzip" });
  assert.equal(appGz1.headers["content-encoding"], "gzip");
  assert.equal(appGz2.headers["content-encoding"], "gzip");
  assert.ok(appGz1.body.length < appRaw.body.length * 0.5);
  assert.deepEqual(zlib.gunzipSync(appGz1.body), appRaw.body);
  assert.deepEqual(zlib.gunzipSync(appGz2.body), appRaw.body);

  // 3) 带 X-CC-Nonce（App WebView 验签契约）：即使声明 Accept-Encoding: gzip 也绝不压缩，且 x-cc-mac 与原文匹配
  const nonce = "0123456789abcdef0123456789abcdef";
  const rApp = await rawGet(port, "/app.js", { "accept-encoding": "gzip", "x-cc-nonce": nonce });
  assert.equal(rApp.status, 200);
  assert.equal(rApp.headers["content-encoding"], undefined, "带 X-CC-Nonce 绝不能走 gzip");
  assert.deepEqual(rApp.body, appRaw.body);
  const wantMac = staticMac(nonce, "/app.js", appRaw.body, "127.0.0.1");
  if (wantMac) assert.equal(rApp.headers["x-cc-mac"], wantMac);

  // 4) gzip;q=0 / 带扩展参数或空格的 q=0 显式禁用时不压缩；x-gzip 可走 gzip
  for (const ae of ["gzip;q=0, identity", "gzip; foo=1; q=0", "gzip; q = 0"]) {
    const rQ0 = await rawGet(port, "/style.css", { "accept-encoding": ae });
    assert.equal(rQ0.status, 200);
    assert.equal(rQ0.headers["content-encoding"], undefined, `Accept-Encoding: ${ae} 不应压缩`);
  }
  const rXgz = await rawGet(port, "/style.css", { "accept-encoding": "x-gzip" });
  assert.equal(rXgz.status, 200);
  assert.equal(rXgz.headers["content-encoding"], "gzip");

  // 5) 小文本文件（<4KB）与已压缩二进制文件（.png）不压缩
  const rSmall = await rawGet(port, "/boot-guard.js", { "accept-encoding": "gzip" });
  assert.equal(rSmall.status, 200);
  assert.equal(rSmall.headers["content-encoding"], undefined);
  const rPng = await rawGet(port, "/icon.png", { "accept-encoding": "gzip" });
  assert.equal(rPng.status, 200);
  assert.equal(rPng.headers["content-encoding"], undefined);

  // 6) 静态流量配额归零
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(_staticForTest.pending(), 0);
});

// ── P0: viewport 与真机滑动/视觉红线守卫 ────────────────────────────────
test("P0 HTML 与 CSS：viewport 与真机滑动/视觉红线守卫（禁止 .msg content-visibility:auto 与 #chat touch-action:pan-y）", () => {
  const html = readWeb("index.html");
  const css = readWeb("style.css");

  assert.match(html, /name="viewport"[^>]*interactive-widget=resizes-content/);
  // 真机滑动红线：禁止给 #chat / .drawer-panel 加 touch-action: pan-y，禁止给 .msg 加 content-visibility: auto（会引起 120Hz 甩动白闪/残影与高度突跳）
  const cssNoComment = css.replace(/\/\*[\s\S]*?\*\//g, "");
  assert.doesNotMatch(cssNoComment, /(?:#chat|\.drawer-panel)[^{]*\{[^}]*touch-action\s*:\s*pan-y/i);
  assert.doesNotMatch(cssNoComment, /content-visibility\s*:\s*auto/i);
});

// ── P1: 隐藏面板 <template> 惰性挂载 ────────────────────────────────────
test("P1 隐藏面板 <template>：index.html 5 个非首屏面板惰性包裹且 ensurePageMount 幂等挂载+翻译+绑定", () => {
  const html = readWeb("index.html");
  for (const name of ["usage", "caps", "help", "changelog", "ext"]) {
    assert.match(html, new RegExp(`<section id="tab-${name}" class="tab-pane hidden"><template id="tpl-tab-${name}">`), `tab-${name} 应包裹为 template`);
  }

  const core = readWeb("app/01-core.js");
  const block = cut(core, "  const PAGE_BINDERS = new Map()", "  // 复制到剪贴板");
  const hosts = {
    "tab-usage": { children: [], appendChild(n) { this.children.push(n); } },
    "tpl-tab-usage": { removed: false, content: { cloneNode(deep) { return { cloned: true, deep }; } }, remove() { this.removed = true; } },
  };
  const i18nApplied = [];
  const ctx = vm.createContext({
    $: (id) => hosts[id] || null,
    window: { I18N: { apply: (root) => i18nApplied.push(root) } },
  });
  ctx.I18N = ctx.window.I18N;
  vm.runInContext(block + "\nthis.api = { onPageMount, ensurePageMount };", ctx);

  let bindCount = 0;
  ctx.api.onPageMount("usage", () => { bindCount++; });
  assert.equal(bindCount, 0, "挂载前不执行绑定回调");
  ctx.api.ensurePageMount("usage");
  assert.equal(hosts["tab-usage"].children.length, 1);
  assert.equal(hosts["tab-usage"].children[0].deep, true);
  assert.equal(hosts["tpl-tab-usage"].removed, true);
  assert.deepEqual(i18nApplied, [hosts["tab-usage"]]);
  assert.equal(bindCount, 1);

  // 幂等：二次调用不重复克隆也不重复绑定
  ctx.api.ensurePageMount("usage");
  assert.equal(hosts["tab-usage"].children.length, 1);
  assert.equal(bindCount, 1);

  // 已挂载后再注册回调：立即执行
  let lateCount = 0;
  ctx.api.onPageMount("usage", () => { lateCount++; });
  assert.equal(lateCount, 1);

  // 无 template 的页面不报错
  assert.doesNotThrow(() => ctx.api.ensurePageMount("sessions"));
});

// ── P2: 同源 Classic Worker 语法高亮（hljs-worker.js + 01-core.js）─────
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

test("P2 enhanceMd 分级调度：≤160 行同步零闪烁、161~600 行进 Worker 异步回填与缓存、极长块素颜、重置/闲置回收 Worker", async () => {
  const core = readWeb("app/01-core.js");
  const source = cut(core, "  function codeHighlightable(", "\n  // ── 图片查看器");

  let syncCalls = 0, workerCreated = 0, workerTerminated = 0, workerJobs = 0;
  const liveWorkers = [];
  const timers = new Map();
  let nextTid = 1;

  class MockWorker {
    constructor(url) {
      assert.equal(url, "/vendor/hljs/hljs-worker.js");
      this.terminated = false;
      workerCreated++;
      liveWorkers.push(this);
    }
    postMessage(msg) {
      workerJobs++;
      this._lastMsg = msg;
    }
    reply(msg) {
      if (!this.terminated && this.onmessage) this.onmessage({ data: msg });
    }
    fail() {
      let prevented = false;
      if (!this.terminated && this.onerror) this.onerror({ preventDefault() { prevented = true; } });
      return prevented;
    }
    terminate() {
      if (!this.terminated) { this.terminated = true; workerTerminated++; }
    }
  }

  const HL_CACHE = new Map();
  const hlPut = (k, v) => { HL_CACHE.set(k, v); return v; };
  const mkCode = (text, lang = "javascript") => {
    const cls = new Set();
    return {
      textContent: text, dataset: { lang }, innerHTML: "", isConnected: true,
      classList: { add: (k) => cls.add(k), contains: (k) => cls.has(k) },
    };
  };
  const mkEl = (nodes) => ({
    contains: (n) => nodes.includes(n),
    querySelector: (s) => (s.startsWith("code") ? nodes.find((n) => !n.classList.contains("hl")) || null : null),
    querySelectorAll: (s) => (s.startsWith("code") ? nodes.filter((n) => !n.classList.contains("hl")) : []),
  });

  const ctx = vm.createContext({
    Worker: MockWorker,
    HL_CACHE,
    hlPut,
    setTimeout: (fn) => { const id = nextTid++; timers.set(id, fn); return id; },
    clearTimeout: (id) => { timers.delete(id); },
    window: { hljs: { getLanguage: (l) => l === "javascript", highlight: (t) => { syncCalls++; return { value: "SYNC:" + t }; } } },
    loadScript: () => Promise.resolve(),
  });
  vm.runInContext(source + "\nthis.api = { enhanceMd, hlWorkerReset };", ctx);

  const medText = Array.from({ length: 120 }, (_, i) => `const m${i} = ${i};`).join("\n");
  const longText = Array.from({ length: 220 }, (_, i) => `const v${i} = ${i};`).join("\n");
  const hugeText = "const z = 1;\n".repeat(650);
  const nodes = [mkCode(medText), mkCode(longText), mkCode(hugeText)];
  const el = mkEl(nodes);

  ctx.api.enhanceMd(el, false);
  await Promise.resolve(); await Promise.resolve();

  // ≤160 行同步高亮（不走 Worker，零先白后彩闪变）
  assert.equal(syncCalls, 1);
  assert.equal(nodes[0].innerHTML, "SYNC:" + medText);
  // 极长块不进同步也不进 Worker
  assert.equal(nodes[2].innerHTML, "");
  assert.equal(nodes[2].classList.contains("hl"), true);
  // >160 行长块已投递到 Worker
  assert.equal(workerCreated, 1);
  assert.equal(workerJobs, 1);
  assert.equal(nodes[1].innerHTML, "");

  // Worker 返回高亮结果，回填 DOM 并写入 HL_CACHE
  const w1 = liveWorkers[0];
  w1.reply({ id: w1._lastMsg.id, html: "WORKER_HTML" });
  await Promise.resolve(); await Promise.resolve();
  assert.equal(nodes[1].innerHTML, "WORKER_HTML");
  assert.equal(HL_CACHE.get("javascript\0" + longText), "WORKER_HTML");

  // 闲置定时器到期自动 terminate Worker，不留常驻后台 Isolate
  assert.equal(timers.size, 1);
  for (const fn of [...timers.values()]) fn();
  assert.equal(workerTerminated, 1);

  // 同样内容再次渲染：命中 HL_CACHE，零 Worker 启动
  const nCached = mkCode(longText);
  ctx.api.enhanceMd(mkEl([nCached]), false);
  await Promise.resolve(); await Promise.resolve();
  assert.equal(nCached.innerHTML, "WORKER_HTML");
  assert.equal(workerCreated, 1, "命中 HL_CACHE 不应重启 Worker");

  // 节点在 Worker 返回前已被摘除（isConnected=false）：丢弃过期回填
  const long2 = Array.from({ length: 190 }, (_, i) => `let b${i} = ${i};`).join("\n");
  const nDetached = mkCode(long2);
  ctx.api.enhanceMd(mkEl([nDetached]), false);
  assert.equal(workerCreated, 2);
  nDetached.isConnected = false;
  const w2 = liveWorkers[1];
  w2.reply({ id: w2._lastMsg.id, html: "STALE" });
  await Promise.resolve(); await Promise.resolve();
  assert.equal(nDetached.innerHTML, "", "已脱节节点不得被回填");

  // 切换会话（hlWorkerReset）：立刻回收 Worker 并安全 resolve 挂起请求
  const long3 = Array.from({ length: 200 }, (_, i) => `let c${i} = ${i};`).join("\n");
  const nReset = mkCode(long3);
  ctx.api.enhanceMd(mkEl([nReset]), false);
  ctx.api.hlWorkerReset();
  await Promise.resolve(); await Promise.resolve();
  assert.equal(workerTerminated, 2);
  assert.equal(nReset.innerHTML, "");

  // 未知语言（hljs 已加载且不支持）：零 Worker 启动
  const unknownLong = Array.from({ length: 200 }, (_, i) => `raw line ${i}`).join("\n");
  const nUnk = mkCode(unknownLong, "plaintext-unknown-xyz");
  const beforeUnk = workerCreated;
  ctx.api.enhanceMd(mkEl([nUnk]), false);
  await Promise.resolve(); await Promise.resolve();
  assert.equal(workerCreated, beforeUnk, "不支持的语言不得启动 Worker");
  assert.equal(nUnk.innerHTML, "");

  // Worker 出错：preventDefault 防顶栏报错，且后续不再重复启动坏 Worker
  const long4 = Array.from({ length: 210 }, (_, i) => `const d${i} = ${i};`).join("\n");
  const nFail = mkCode(long4);
  ctx.api.enhanceMd(mkEl([nFail]), false);
  const wFail = liveWorkers.at(-1);
  assert.equal(wFail.fail(), true, "Worker onerror 必须调用 preventDefault");
  await Promise.resolve(); await Promise.resolve();
  const afterFailWorkers = workerCreated;
  const long5 = Array.from({ length: 215 }, (_, i) => `const e${i} = ${i};`).join("\n");
  const nAfterFail = mkCode(long5);
  ctx.api.enhanceMd(mkEl([nAfterFail]), false);
  await Promise.resolve(); await Promise.resolve();
  assert.equal(workerCreated, afterFailWorkers, "Worker 标记损坏后不应反复重建");
});
