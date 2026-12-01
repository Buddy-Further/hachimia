// v0.2.7 波次 3 回归测试：PDF 释放与并发限流、DOCX Worker + CSP、Diff 分页与行号快路径、压缩包/定时任务竞态、touch-action、终端与离页定时器清理
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const gw = fileURLToPath(new URL("../", import.meta.url));
const web = process.env.CCAPP_TEST_WEB || path.join(gw, "web");
const readWeb = (rel) => fs.readFileSync(path.join(web, rel), "utf8");
const readGw = (rel) => fs.readFileSync(path.join(gw, rel), "utf8");
const cut = (src, a, b) => {
  const i = src.indexOf(a);
  assert.ok(i >= 0, "missing start marker: " + a);
  const j = src.indexOf(b, i);
  assert.ok(j > i, "missing end marker: " + b);
  return src.slice(i, j);
};

test("主源静态 CSP 移除 unsafe-eval，docx-worker 校验 ZIP 炸弹并可独立转换最小 docx", async () => {
  const httpSrc = readGw("gw/http.mjs");
  const safeBlock = cut(httpSrc, "const STATIC_SAFE = {", "};");
  assert.doesNotMatch(safeBlock, /'unsafe-eval'/, "主源静态 CSP 不应再含 'unsafe-eval'");
  assert.match(safeBlock, /wasm-unsafe-eval/);

  const workerSrc = readWeb("office/docx-worker.js");
  const mammothSrc = readWeb("office/mammoth.browser.min.js");
  const replies = [];
  const ctx = {
    console, setTimeout, clearTimeout, ArrayBuffer, Uint8Array, DataView, Int32Array, Uint16Array, Uint32Array, Float64Array,
    TextDecoder, TextEncoder, Blob, URL, atob, btoa,
    importScripts: (u) => { if (u === "/office/mammoth.browser.min.js") vm.runInContext(mammothSrc, sandbox); },
    postMessage: (m) => replies.push(m),
  };
  ctx.self = ctx; ctx.globalThis = ctx;
  const sandbox = vm.createContext(ctx);
  vm.runInContext(workerSrc, sandbox);

  // 1) 伪造 EOCD 声明展开总大小超 256MB 的 ZIP 炸弹应被 code=tooBig 拦截
  const bomb = new ArrayBuffer(120);
  const dv = new DataView(bomb);
  dv.setUint16(0, 0x4b50, true);          // PK
  dv.setUint32(4, 0x02014b50, true);      // Central Directory Header at offset 4
  dv.setUint32(4 + 24, 200 * 1024 * 1024, true); // > 128MB single entry
  const eocd = 120 - 22;
  dv.setUint32(eocd, 0x06054b50, true);
  dv.setUint16(eocd + 10, 1, true);
  dv.setUint32(eocd + 12, 46, true);
  dv.setUint32(eocd + 16, 4, true);
  await ctx.onmessage({ data: { id: 1, op: "convert", buffer: bomb } });
  assert.equal(replies.length, 1);
  assert.equal(replies[0].error?.code, "tooBig");

  // 2) 真实最小 stored .docx 转换成功
  const te = new TextEncoder();
  const crcTable = new Uint32Array(256);
  for (let i = 0; i < 256; i++) { let c = i; for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1); crcTable[i] = c >>> 0; }
  const crc32 = (b) => { let c = 0xffffffff; for (let i = 0; i < b.length; i++) c = crcTable[(c ^ b[i]) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };
  const entries = [
    ["[Content_Types].xml", '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>'],
    ["_rels/.rels", '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>'],
    ["word/document.xml", '<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Wave3 OK</w:t></w:r></w:p></w:body></w:document>'],
  ];
  const parts = [], cds = []; let off = 0;
  for (const [name, content] of entries) {
    const nb = te.encode(name), db = te.encode(content), crc = crc32(db);
    const lh = new ArrayBuffer(30 + nb.length), lv = new DataView(lh);
    lv.setUint32(0, 0x04034b50, true); lv.setUint16(4, 20, true); lv.setUint32(14, crc, true);
    lv.setUint32(18, db.length, true); lv.setUint32(22, db.length, true); lv.setUint16(26, nb.length, true);
    new Uint8Array(lh, 30).set(nb);
    const cd = new ArrayBuffer(46 + nb.length), cv = new DataView(cd);
    cv.setUint32(0, 0x02014b50, true); cv.setUint16(4, 20, true); cv.setUint16(6, 20, true);
    cv.setUint32(16, crc, true); cv.setUint32(20, db.length, true); cv.setUint32(24, db.length, true);
    cv.setUint16(28, nb.length, true); cv.setUint32(42, off, true);
    new Uint8Array(cd, 46).set(nb);
    parts.push(new Uint8Array(lh), db); cds.push(new Uint8Array(cd));
    off += 30 + nb.length + db.length;
  }
  const cdSize = cds.reduce((a, b) => a + b.length, 0);
  const eocd2 = new ArrayBuffer(22), ev2 = new DataView(eocd2);
  ev2.setUint32(0, 0x06054b50, true); ev2.setUint16(8, entries.length, true); ev2.setUint16(10, entries.length, true);
  ev2.setUint32(12, cdSize, true); ev2.setUint32(16, off, true);
  const all = [...parts, ...cds, new Uint8Array(eocd2)];
  const docx = new Uint8Array(all.reduce((a, b) => a + b.length, 0));
  let pos = 0; for (const u of all) { docx.set(u, pos); pos += u.length; }

  await ctx.onmessage({ data: { id: 2, op: "convert", buffer: docx.buffer } });
  assert.equal(replies.length, 2);
  assert.equal(replies[1].value?.html, "<p>Wave3 OK</p>");
});

test("PDF 渲染队列限并发且渲染完/离屏释放必调 page.cleanup()，畸形宽高比被钳制", async () => {
  const src = readWeb("app/17-office.js");
  const slice = cut(src, "  const PDF_CONCURRENCY = 2;", "  function vwPdfPageNo()");
  let inflight = 0, maxInflight = 0, cleanups = 0;
  const resolvers = [];
  const doc = {
    getPage: async (n) => {
      inflight++; maxInflight = Math.max(maxInflight, inflight);
      const p = {
        getViewport: ({ scale }) => ({ width: 600 * scale, height: 800 * scale }),
        render: () => {
          let resolve;
          const promise = new Promise((r) => { resolve = r; });
          resolvers.push({ n, resolve: () => { inflight--; resolve(); } });
          return { promise, cancel: () => { inflight--; resolve(); } };
        },
        cleanup: () => { cleanups++; },
      };
      return p;
    },
  };
  const VW = { pdf: doc, pdfRatio: 1.4, zoom: 1, pdfLayout: null };
  const layout = VW.pdfLayout = { width: 344, queue: [], active: 0, frame: 0, rows: [] };
  const mkRow = (n) => ({
    dataset: { n: String(n) }, style: {}, clientWidth: 344,
    replaceChildren() {}, querySelector() { return null; }, appendChild() {},
  });
  const ctx = vm.createContext({
    VW, window: { devicePixelRatio: 1 },
    document: { createElement: () => ({ width: 0, height: 0, getContext: () => ({}) }) },
    requestAnimationFrame: (fn) => { fn(); return 1; },
    vwPdfPageNo: () => {}, t: (s) => s,
  });
  vm.runInContext(slice + "\nthis.api = { vwPdfClampRatio, vwPdfEnqueue, vwPdfRelease };", ctx);

  // 畸形比例钳制
  assert.equal(ctx.api.vwPdfClampRatio(0.0001), 0.15);
  assert.equal(ctx.api.vwPdfClampRatio(999), 10);
  assert.equal(ctx.api.vwPdfClampRatio(NaN), 1.414);

  // 同时入队 6 页，其中第 5 页在轮到前就离屏释放：最大并发必须 <= 2，所有实际渲染页都 cleanup
  const rows = [1, 2, 3, 4, 5, 6].map(mkRow);
  for (const r of rows) ctx.api.vwPdfEnqueue(layout, r);
  ctx.api.vwPdfRelease(rows[4]);
  await new Promise((r) => setTimeout(r, 5));
  assert.ok(maxInflight <= 2, "并发渲染数不得超过 2，实际=" + maxInflight);
  assert.equal(resolvers.length, 2);
  while (resolvers.length) {
    resolvers.shift().resolve();
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.ok(maxInflight <= 2, "全流程并发不得超过 2，实际=" + maxInflight);
  assert.equal(cleanups, 5, "5 个实际渲染页（第 5 页已跳过）均应调用 page.cleanup()");
});

test("diffHtml 按页限行、跨页续行号并截断超长压缩单行；gutDraw 不换行走快路径", () => {
  const src = readWeb("app/16-viewer-git.js");
  const diffSlice = cut(src, "  const DIFF_PAGE_LINES = 1500", "  async function gitShowDiff(");
  const ctx = vm.createContext({
    GIT: { wrap: false },
    esc: (s) => String(s).replace(/[&<>]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" }[c])),
    t: (s) => s,
  });
  vm.runInContext(diffSlice + "\nthis.api = { diffCreateState, diffChunk, diffHtml, DIFF_PAGE_LINES, DIFF_LINE_MAX };", ctx);

  // 1) 单行 20000 字符被截断到 DIFF_LINE_MAX + "…"
  const hugeLine = "diff --git a/min.js b/min.js\n@@ -1,1 +1,1 @@\n+" + "x".repeat(20000);
  const h1 = ctx.api.diffHtml(hugeLine);
  assert.ok(h1.length < 5000, "单行压缩代码必须被截断，实际长度=" + h1.length);
  assert.match(h1, /x{100}…/);

  // 2) 4000 行 diff 分页：每页上限 1500 行，跨页行号连续
  const lines = ["diff --git a/big.txt b/big.txt", "@@ -1,4000 +1,4000 @@"];
  for (let i = 1; i <= 4000; i++) lines.push("+line-" + i);
  const st = ctx.api.diffCreateState(lines.join("\n"));
  const p1 = ctx.api.diffChunk(st, 1500);
  assert.equal(p1.done, false);
  assert.match(p1.html, /<span class="no">1<\/span>/);
  const p2 = ctx.api.diffChunk(st, 1500);
  assert.equal(p2.done, false);
  assert.match(p2.html, /<span class="no">1499<\/span>/);
  const p3 = ctx.api.diffChunk(st, 1500);
  assert.equal(p3.done, true);
  assert.match(p3.html, /<span class="no">4000<\/span>/);

  // 3) gutDraw 不换行快路径与 gitRender 清 onclick
  assert.match(src, /function gitRender\(\) \{[\s\S]{0,120}\$\("git-body"\)\.onclick = null;/);
  const gut = cut(src, "  function gutDraw()", "  /** 从「文件:行号」点进来");
  assert.match(gut, /if \(nowrap\) \{[\s\S]*?hs\.fill\(h1\);/);
});

test("压缩包空 info 守卫、定时任务回包校验 task.id、分段条允许竖滑、终端与离页清理", () => {
  const files = readWeb("app/06-files.js");
  const arcBar = cut(files, "  function renderArcBar()", "  /** 打开一个压缩包");
  assert.match(arcBar, /arc && arc\.info/);
  assert.match(arcBar, /fs-newfile.*disabled = !!arc/);
  const fsCreate = cut(files, "  async function fsCreate(", "  async function fsRename(");
  assert.match(fsCreate, /state\.fs\.arc/);

  const sched = readWeb("app/14-projects-sched.js");
  assert.match(sched, /SC\.detail\?\.task\?\.id === id/);
  const pauseFn = cut(sched, "  function pausePageReads(", "  function resumePageReads(");
  assert.match(pauseFn, /CL\.pin = null/);
  assert.match(pauseFn, /clearTimeout\(sessQT\)/);

  const css = readWeb("style.css");
  assert.match(css, /\.seg-scroll\{[^}]*touch-action:pan-x pan-y/);
  assert.match(css, /\.mp-scroll\{[^}]*touch-action:pan-x pan-y/);

  const term = readWeb("app/18-terminal.js");
  assert.match(term, /function disposeTermInst\(/);
  assert.match(term, /for \(const oldId of \[\.\.\.TERM\.inst\.keys\(\)\]\) if \(!keep\.has\(oldId\)\) disposeTermInst\(oldId\)/);
  assert.match(term, /if \(gen !== TERM\.gen \|\| termEl\.classList\.contains\("hidden"\) \|\| termEl\._moLeave\) return;/);
  assert.match(term, /function termAttach\(a\) \{\n\s*if \(a\.es \|\| a\.exited \|\| !termCurrent\(a\)\) return;/);

  const core = readWeb("app/01-core.js");
  assert.match(core, /top\._moLift/);
  assert.match(core, /function closeLightbox\(\)[\s\S]*?removeAttribute\("src"\)/);

  const md = readWeb("app/02a-md-stream.js");
  assert.match(md, /REPLAY_FLUSH\.delete\(flushNow\)/);

  const sessions = readWeb("app/07-sessions.js");
  assert.match(sessions, /if \(sess\.q\.trim\(\) && curPage === "sessions"\) resessSearch\(\)/);

  const ext = readWeb("app/08-extensions.js");
  assert.match(ext, /dropReq\(k\)/);

  const usage = readWeb("app/11-usage.js");
  assert.match(usage, /typeof setOpen === "boolean" && setOpen/);

  const boot = readWeb("app/19-boot.js");
  assert.match(boot, /let settleTimer = 0;/);
  assert.match(boot, /\["lightbox", closeLightbox\]/);
});
