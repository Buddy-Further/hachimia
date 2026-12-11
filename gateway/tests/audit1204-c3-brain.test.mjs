// 12-04 审计 Component 3：brain/ 只读预览的查看器 / 链接 / Office / 多模态读图 / 中间目录软链回归
import "../gw/config.mjs";   // 放最前：没走 scripts/test.mjs（没有临时 home）就在这里拦下
import { test, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { CFG } from "../gw/config.mjs";
import { isBrainArtifact } from "../gw/pathguard.mjs";
import { imageRefs, inlineImages, inlineImagesSync } from "../gw/inlineimg.mjs";

fs.mkdirSync(CFG.home, { recursive: true });
fs.mkdirSync(CFG.workspace, { recursive: true });

const geminiDir = path.join(CFG.home, ".gemini");
const agyRoot = path.join(geminiDir, "antigravity-cli");
const brainRoot = path.join(agyRoot, "brain");
const convDir = path.join(brainRoot, "conv-c3-1204");
const uploadedDir = path.join(convDir, ".user_uploaded");
const sysGenDir = path.join(convDir, ".system_generated");
for (const d of [uploadedDir, sysGenDir]) fs.mkdirSync(d, { recursive: true });

const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.alloc(32)]);
const put = (p, b) => { fs.writeFileSync(p, b); return fs.realpathSync(p); };
const shot = put(path.join(convDir, "shot.png"), PNG);
const upPic = put(path.join(uploadedDir, "pic.png"), PNG);
const sysPic = put(path.join(sysGenDir, "x.png"), PNG);
const topPic = put(path.join(brainRoot, "top-c3.png"), PNG);
const notes = put(path.join(convDir, "notes.md"), Buffer.from("# notes\n"));
const fakePng = path.join(convDir, "fake.png");
fs.symlinkSync(notes, fakePng);   // 扩展名是 png、真实路径是 md
const secretPng = put(path.join(CFG.home, "c3-secret.png"), PNG);
const ON = { id: "custom-1", inlineImages: true };

after(() => {
  fs.rmSync(convDir, { recursive: true, force: true });
  fs.rmSync(topPic, { force: true });
  fs.rmSync(secretPng, { force: true });
});

// ── 后端 ────────────────────────────────────────────────────────────

test("P3-6 isBrainArtifact：.gemini / antigravity-cli 任一中间目录是软链就不认", () => {
  assert.equal(isBrainArtifact(shot), true);
  for (const dir of [geminiDir, agyRoot]) {
    const saved = dir + "-c3-real";
    fs.renameSync(dir, saved);
    try {
      fs.symlinkSync(saved, dir);
      const viaSym = path.join(brainRoot, "conv-c3-1204", "shot.png");
      assert.equal(isBrainArtifact(viaSym), false, `${path.basename(dir)} 是软链时不得放行`);
      assert.equal(isBrainArtifact(fs.realpathSync(viaSym)), false);
    } finally {
      fs.rmSync(dir, { force: true });
      fs.renameSync(saved, dir);
    }
  }
  assert.equal(isBrainArtifact(shot), true, "恢复后照常放行");
});

test("P2-12 inlineimg：brain/ 产物图片与前端缩略图一致放行；内部目录 / 顶层 / 非图片真身 / 私有目录一律不带", () => {
  assert.deepEqual(imageRefs(`看 @${shot} 和 @${upPic}，再看 @${shot}`), [shot, upPic]);
  const bl = inlineImagesSync(`@${shot}`, ON);
  assert.equal(bl.length, 1);
  assert.equal(bl[0].source.media_type, "image/png");
  assert.deepEqual(imageRefs(`@${sysPic} @${topPic} @${fakePng} @${secretPng}`), []);
  assert.deepEqual(inlineImagesSync(`@${sysPic} @${topPic} @${fakePng} @${secretPng}`, ON), []);
});

test("P2-12 inlineimg：brain/ 图片打开后 fstat 变成多链接（硬链替换）就不读", (t) => {
  const orig = fs.fstatSync;
  let bumped = false;
  t.mock.method(fs, "fstatSync", (fd, ...a) => {
    const s = orig(fd, ...a);
    if (!s.isFile()) return s;
    bumped = true;
    return Object.assign(Object.create(Object.getPrototypeOf(s)), s, { nlink: 2 });
  });
  assert.deepEqual(inlineImagesSync(`@${shot}`, ON), []);
  assert.equal(bumped, true);
});

test("P2-12 inlineimg：brain/ 硬链指向私有文件时 imageRefs 拒绝", (t) => {
  const hard = path.join(convDir, "hard.png");
  try { fs.linkSync(secretPng, hard); } catch (e) {
    if (/EPERM|EACCES|EXDEV|ENOTSUP/.test(String(e.code || ""))) return t.skip("文件系统禁止硬链");
    throw e;
  }
  try {
    assert.deepEqual(imageRefs(`@${hard}`), []);
    assert.deepEqual(inlineImagesSync(`@${hard}`, ON), []);
  } finally { fs.rmSync(hard, { force: true }); }
});

test("P2-12 inlineimg：brain/ 里的大图不交给 magick 缩（只走 Read）", async () => {
  const big = put(path.join(convDir, "big.png"), Buffer.concat([PNG, Buffer.alloc(4 * 1024 * 1024)]));
  const tmpDir = fs.mkdtempSync(path.join(CFG.workspace, "c3-shrink-"));
  const seen = [];
  const watcher = fs.watch(tmpDir, (_e, name) => seen.push(name));
  try {
    assert.deepEqual(await inlineImages(`@${big}`, ON, { tmpDir }), []);
    await new Promise((ok) => setTimeout(ok, 50));
    assert.deepEqual(seen.filter((n) => String(n).startsWith(".inline-work-")), [], "不得为 brain/ 大图建缩图工作目录");
  } finally {
    watcher.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
    fs.rmSync(big, { force: true });
  }
});

// ── 前端 vm 沙箱 ────────────────────────────────────────────────────

const readWeb = (rel) => fs.readFileSync(new URL(`../web/app/${rel}`, import.meta.url), "utf8");
const cut = (src, from, to) => {
  const a = src.indexOf(from);
  assert.ok(a >= 0, `切片起点不存在：${from}`);
  const b = to ? src.indexOf(to, a) : src.length;
  assert.ok(b > a, `切片终点不存在：${to}`);
  return src.slice(a, b);
};
function makeClassList(initial = []) {
  const set = new Set(initial);
  return {
    contains: (c) => set.has(c),
    add: (...cs) => { for (const c of cs) set.add(c); },
    remove: (...cs) => { for (const c of cs) set.delete(c); },
    toggle: (c, force) => {
      const on = force === undefined ? !set.has(c) : !!force;
      if (on) set.add(c); else set.delete(c);
      return on;
    },
  };
}
const escH = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const tr = (s, v) => (v ? s.replace(/\{(\w+)\}/g, (_, k) => String(v[k] ?? "")) : s);

function viewerSandbox(opts = {}) {
  const calls = { office: [], arcAll: [], fetch: [], insert: [], close: 0, arcPost: [], actsSet: 0 };
  let actsClick = null;
  let arcBarClick = null;
  let currentTa = null;
  let crumbs = [];
  const viewerEl = { classList: makeClassList(["hidden"]) };
  const vwActsEl = {
    _html: "",
    get innerHTML() { return this._html; },
    set innerHTML(v) { this._html = String(v); calls.actsSet++; },
    addEventListener(type, fn) { if (type === "click") actsClick = fn; },
  };
  const vwArcPrevEl = { classList: makeClassList(), innerHTML: "", querySelector: () => null };
  const vwBodyEl = {
    _html: "",
    clientWidth: 360,
    get innerHTML() { return this._html; },
    set innerHTML(v) {
      this._html = String(v);
      crumbs = [...this._html.matchAll(/<span class="crumb[^"]*"([^>]*)>([\s\S]*?)<\/span>/g)].map((m) => {
        const attrs = m[1];
        const dataset = {};
        const adi = attrs.match(/data-adi="(-?\d+)"/);
        if (adi) dataset.adi = adi[1];
        const dp = attrs.match(/data-p="([^"]*)"/);
        if (dp) dataset.p = dp[1];
        return { dataset, text: m[2] };
      });
      currentTa = this._html.includes('id="vw-text"') ? {
        value: "", readOnly: false, scrollTop: 0, clientHeight: 600, classList: makeClassList(),
        parentElement: { querySelector: () => ({ style: {}, classList: makeClassList(), addEventListener() {}, innerHTML: "" }) },
        addEventListener() {}, setSelectionRange() {},
      } : null;
    },
    querySelector: (sel) => {
      if (sel === ".vw-arc-list") return { addEventListener() {}, querySelectorAll: () => [] };
      if (sel === ".fs-arcbar") return { addEventListener(type, fn) { if (type === "click") arcBarClick = fn; }, querySelector: () => null };
      if (sel === ".vw-html") return opts.htmlFrame || null;
      return null;
    },
    addEventListener() {},
  };
  const els = { viewer: viewerEl, "vw-name": { textContent: "", title: "" }, "vw-info": { textContent: "" }, "vw-acts": vwActsEl, "vw-body": vwBodyEl, "vw-arc-prev": vwArcPrevEl };
  const prefs = new Map();
  const ctx = {
    $: (id) => (id === "vw-text" ? currentTa : els[id] || null),
    document: { hidden: false, documentElement: { dataset: {} }, execCommand() {}, createElement: () => ({ style: {}, classList: makeClassList(), appendChild() {}, remove() {} }) },
    window: { addEventListener() {}, devicePixelRatio: 1 },
    MO: { cancel() {}, hide(el, _c, _ms, cb) { el.classList.add("hidden"); cb?.(); } },
    localStorage: { getItem: (k) => (prefs.has(k) ? prefs.get(k) : null), setItem: (k, v) => prefs.set(k, v), removeItem: (k) => prefs.delete(k) },
    indexedDB: { open: () => { throw new Error("idb skipped"); } },
    fetch: async (u) => {
      calls.fetch.push(u);
      return { ok: true, status: 200, headers: { get: (k) => (k.toLowerCase() === "x-mtime" ? "1" : null) }, arrayBuffer: async () => new TextEncoder().encode("# T\n\nbody\n").buffer };
    },
    api: async () => ({ notRepo: true }),
    post: async () => ({}),
    confirm: () => false,
    toast: () => {},
    t: tr,
    tk: (s) => s,
    esc: escH,
    fmtSize: (n) => `${n} B`,
    fileUrl: (p, dl) => `/api/file?path=${encodeURIComponent(p)}${dl ? "&download=1" : ""}`,
    shareIco: () => "<svg/>",
    shareFile: () => {},
    insertAtCursor: (s) => calls.insert.push(s),
    extImg: () => "",
    renderMd: (txt) => `<p>${txt}</p>`,
    enhanceMd: () => {},
    kindIcon: (k) => k,
    canShare: () => true,
    stopPaneMedia: () => {},
    fsViewerOrigin: () => null,
    closeViewerSheet: () => {},
    closeViewerPdf: () => {},
    closeViewerDocx: () => {},
    closeViewer: () => { calls.close++; viewerEl.classList.add("hidden"); },
    vwOffice: () => { calls.office.push(1); },
    arcExtractDlg: (o) => calls.arcAll.push(o),
    arcPost: opts.arcPost || ((op, body) => { calls.arcPost.push({ op, body }); return new Promise(() => {}); }),   // 一直在读：留住「全部解压」顶栏供断言
    arcCrumbs: opts.arcCrumbs || (() => ""),
    arcAskPassword: async () => null,
    TextDecoder, Uint8Array, URL, URLSearchParams,
    ResizeObserver: class { observe() {} disconnect() {} },
    IntersectionObserver: class { observe() {} disconnect() {} },
    getComputedStyle: () => ({ lineHeight: "20px", paddingTop: "0", paddingRight: "0", paddingLeft: "0", padding: "0", font: "14px mono", tabSize: "2", whiteSpace: "pre-wrap", wordBreak: "normal", overflowWrap: "anywhere" }),
    setTimeout: () => 1, clearTimeout: () => {}, setInterval: () => 1, clearInterval: () => {},
    requestAnimationFrame: () => 1, cancelAnimationFrame: () => {},
    Math, Date,
  };
  const code = cut(readWeb("16-viewer-git.js"), '  const viewerEl = $("viewer");', "");
  vm.runInNewContext(`${code}\nglobalThis.__v = { VW, openViewer, vwLoadText, vwRenderText, mdImgSrc, vwArcRender, vwArcLoad, vwHtmlReload, vwRenderActs };`, ctx);
  const click = (a) => actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a } } : null) } });
  const clickCrumb = (c) => arcBarClick({ target: { closest: (s) => (s === ".crumb" ? c : null) } });
  return { v: ctx.__v, ctx, calls, click, clickCrumb, crumbs: () => crumbs, acts: () => vwActsEl.innerHTML, body: () => vwBodyEl.innerHTML };
}

test("P1-8 / P1-9 查看器：brain/ 的 office、压缩包走只读兜底，不打 /api/office/pdf、不给「全部解压」", async () => {
  const s = viewerSandbox();
  const B = "/h/.gemini/antigravity-cli/brain/c1/";

  await s.v.openViewer(B + "deck.pptx", "office", 100, { readonly: true });
  assert.equal(s.calls.office.length, 0, "readonly office 不得调用 vwOffice");
  assert.ok(s.body().includes("这种文件没有内置预览。"));
  assert.ok(s.body().includes('data-a="share"'));
  assert.ok(!s.body().includes('data-a="apk"'));

  await s.v.openViewer(B + "bundle.zip", "archive", 100, { readonly: true });
  assert.ok(s.body().includes("这种文件没有内置预览。"));
  assert.ok(!s.acts().includes('data-a="arcall"'), "readonly 压缩包不得出现「全部解压」");
  assert.ok(!s.body().includes('data-a="astext"'), "zip 不给「当作文本打开」");
  s.v.VW.arc = { path: B + "bundle.zip" };   // 哪怕残留了会话，点 arcall 也不弹解压框
  s.click("arcall");
  assert.equal(s.calls.arcAll.length, 0);
  s.v.VW.arc = null;

  // 普通工作区照旧
  await s.v.openViewer("/w/deck.pptx", "office", 100);
  assert.equal(s.calls.office.length, 1);
  s.v.openViewer("/w/bundle.zip", "archive", 100);
  await new Promise((ok) => setImmediate(ok));
  assert.ok(s.acts().includes('data-a="arcall"'));
});

test("P2-10 查看器：brain/ 超大文本不给「下载」入口，也不说只能下载", async () => {
  const s = viewerSandbox();
  await s.v.openViewer("/h/.gemini/antigravity-cli/brain/c1/huge.log", "text", 32 * 1024 * 1024, { readonly: true });
  assert.ok(!s.body().includes("download"), "readonly 不得渲染 <a download>");
  assert.ok(!s.body().includes("只能下载查看"));
  assert.ok(s.body().includes("打不开：") && s.body().includes("只读"));
  await s.v.openViewer("/w/huge.log", "text", 32 * 1024 * 1024);
  assert.ok(s.body().includes("download") && s.body().includes("只能下载查看"), "非只读照旧给下载");
});

test("P3-4 查看器：只读 md 源码态有「换行」；换文件 / 拆预览时「选取元素」复位；mdImgSrc.local 按文档目录解析", async () => {
  const s = viewerSandbox();
  const md = "/h/.gemini/antigravity-cli/brain/c1/walkthrough.md";
  await s.v.openViewer(md, "text", 20, { readonly: true });
  assert.equal(s.v.VW.mode, "md");
  assert.ok(!s.acts().includes('data-a="wrap"'), "预览态不给换行");
  s.click("edit");
  assert.equal(s.v.VW.mode, "edit");
  assert.ok(s.acts().includes('data-a="wrap"'), "只读 md 源码态（textarea）要有换行按钮");

  s.v.VW.picking = true;
  await s.v.openViewer("/w/a.txt", "text", 5);
  assert.equal(s.v.VW.picking, false);

  s.v.VW.path = md;
  assert.equal(s.v.mdImgSrc.local("implementation_plan.md"), "/h/.gemini/antigravity-cli/brain/c1/implementation_plan.md");
  assert.equal(s.v.mdImgSrc.local("./scratch/a%20b.md"), "/h/.gemini/antigravity-cli/brain/c1/scratch/a b.md");
  assert.equal(s.v.mdImgSrc.local("../c2/x.md"), "/h/.gemini/antigravity-cli/brain/c2/x.md");
  assert.equal(s.v.mdImgSrc(".user_uploaded/pic.png"), "/api/file?path=" + encodeURIComponent("/h/.gemini/antigravity-cli/brain/c1/.user_uploaded/pic.png"));
});

test("vwArcRender + arcCrumbs：data-adi 面包屑按序号重建含 \\r 的路径，「…」关闭查看器", async () => {
  const filesSrc = readWeb("06-files.js");
  const arcCrumbsBox = { esc: escH, kindIcon: (k) => `<i data-k="${k}"></i>` };
  vm.runInNewContext(
    cut(filesSrc, "  const dirOf =", "  function renderArcBar()") + "\nglobalThis.arcCrumbs = arcCrumbs;",
    arcCrumbsBox
  );
  const loaded = [];
  const s = viewerSandbox({
    arcCrumbs: arcCrumbsBox.arcCrumbs,
    arcPost: async (op, body) => {
      loaded.push({ op, dir: body.dir });
      return { dir: body.dir, kind: "zip", type: "zip", total: 1, bytes: 10, encrypted: false, entries: [] };
    },
  });
  s.v.VW.arc = {
    path: "/w/bundle.zip",
    name: "bundle.zip",
    dir: "sub\r1/inner",
    enc: "auto",
    password: "",
    encodings: ["auto"],
    seq: 0,
    info: { kind: "zip", type: "zip", total: 1, bytes: 10, encrypted: false },
    entries: [],
  };
  s.v.vwArcRender();

  const crumbs = s.crumbs();
  assert.equal(crumbs.length, 4);
  const cRootDot = crumbs.find((c) => c.dataset.p != null && c.dataset.adi == null);
  const cArc = crumbs.find((c) => c.dataset.adi === "-1");
  const cSub = crumbs.find((c) => c.dataset.adi === "0");
  assert.ok(cRootDot && cArc && cSub);

  // 点击 data-adi="0"：加载 "sub\r1"，不关闭查看器
  s.clickCrumb(cSub);
  await new Promise((ok) => setImmediate(ok));
  assert.deepEqual(loaded, [{ op: "list", dir: "sub\r1" }]);
  assert.equal(s.calls.close, 0);

  // 回到 "sub\r1/inner" 再点 data-adi="-1"：加载 ""
  s.v.VW.arc.dir = "sub\r1/inner";
  s.v.vwArcRender();
  s.clickCrumb(s.crumbs().find((c) => c.dataset.adi === "-1"));
  await new Promise((ok) => setImmediate(ok));
  assert.deepEqual(loaded, [{ op: "list", dir: "sub\r1" }, { op: "list", dir: "" }]);
  assert.equal(s.calls.close, 0);

  // 点击 "…" (data-p)：关闭查看器，不发起加载
  s.clickCrumb(s.crumbs().find((c) => c.dataset.p != null && c.dataset.adi == null));
  assert.equal(s.calls.close, 1);
  assert.equal(loaded.length, 2);
});

test("vwHtmlReload：picking 为 true 时复位为 false 并重画动作栏", () => {
  const htmlFrame = { src: "" };
  const s = viewerSandbox({ htmlFrame });
  s.ctx.localStorage.setItem("cc.pvDevtools", "1");
  s.v.VW.path = "/w/index.html";
  s.v.VW.mode = "html";
  s.v.VW.readonly = false;
  s.v.VW.pv = { url: "http://127.0.0.1:9793/pv/1/index.html", net: false, blocked: 0 };
  s.v.VW.picking = true;
  s.v.vwRenderActs();
  assert.match(s.acts(), /class="btn  sm" data-a="pick"/, "选取态按钮高亮");
  const beforeCalls = s.calls.actsSet;

  s.v.vwHtmlReload();
  assert.equal(s.v.VW.picking, false, "vwHtmlReload 必须把 VW.picking 复位为 false");
  assert.equal(s.calls.actsSet, beforeCalls + 1, "必须调用 vwRenderActs 重画动作栏");
  assert.match(s.acts(), /class="btn ghost sm" data-a="pick"/, "选取态按钮取消高亮");
  assert.match(htmlFrame.src, /_r=\d+/);

  // 原本就不是 picking 时不重复重画动作栏
  const steadyCalls = s.calls.actsSet;
  s.v.vwHtmlReload();
  assert.equal(s.calls.actsSet, steadyCalls);
});

function inlineMdWith(mdImg) {
  const src = readWeb("01-core.js");
  const a = src.indexOf("  const PATH_RE ="), b = src.indexOf("\n  }\n", src.indexOf("  function inlineMd(s)")) + 4;
  return new Function("esc", "t", "mdImg", src.slice(a, b) + "\nreturn inlineMd;")(escH, (x) => x, mdImg);
}
const links = (h) => [...h.matchAll(/<a class="fpath" data-path="([^"]*)"[^>]*?(?: data-line="(\d+)")?>/g)].map((m) => (m[2] ? `${m[1]}:${m[2]}` : m[1]));

test("P2-11 01-core：查看器里的相对链接、file://localhost/、#锚点；危险协议与聊天里一概不认", () => {
  const base = "/h/.gemini/antigravity-cli/brain/c1";
  const img = (u) => "/api/file?path=" + encodeURIComponent(u);
  img.local = (u) => {
    const out = [];
    for (const seg of (base + "/" + u.split("/").map(decodeURIComponent).join("/")).split("/")) { if (seg === "..") out.pop(); else if (seg && seg !== ".") out.push(seg); }
    return "/" + out.join("/");
  };
  const md = inlineMdWith(img), chat = inlineMdWith(null);

  assert.deepEqual(links(md("看 [plan](implementation_plan.md) 和 [a](./scratch/a.md#L12)")), [`${base}/implementation_plan.md`, `${base}/scratch/a.md:12`]);
  assert.deepEqual(links(md("[x](../c2/task.md#summary)")), ["/h/.gemini/antigravity-cli/brain/c2/task.md"]);
  for (const bad of ["[x](javascript:alert(1))", "[x](JaVaScRiPt:alert)", "[x](data:text/html,1)", "[x](mailto:a@b.c)", "[x](//evil.example/a.md)", "[x](#section)", "[x](\\\\host\\a.md)", "[x](a%22b.md)"]) {
    const h = md(bad);
    assert.deepEqual(links(h), [], `不得生成路径链接：${bad}`);
    assert.ok(!/href="(?!#")/.test(h.replace(/<a class="weblink"[^>]*>/g, "")), `不得写入非 # 的 href：${bad}`);
  }
  assert.deepEqual(links(chat("[plan](implementation_plan.md)")), [], "聊天（无 mdImg）不解析相对链接");

  // file://localhost/ 与带锚点的绝对路径
  assert.deepEqual(links(chat("[x](file://localhost/data/a/b.md)")), ["/data/a/b.md"]);
  assert.deepEqual(links(chat("见 file://localhost/sdcard/x.md 。")), ["/sdcard/x.md"]);
  assert.deepEqual(links(chat("[x](/data/a/plan.md#summary)")), ["/data/a/plan.md"]);
  assert.deepEqual(links(chat("[x](/data/a/plan.md#L7-L9)")), ["/data/a/plan.md:7"]);
  assert.deepEqual(links(chat("看 /sdcard/notes#1.md")), ["/sdcard/notes#1.md"], "文件名自带 # 的不剥");
});

test("P3-5 01-core：openLightbox 归一化连续斜杠 / ./ / ..：正常 brain 产物允许分享，内部隐藏路径仍拦截", () => {
  const src = readWeb("01-core.js");
  const block = cut(src, "  // ── 图片查看器", "  function closeLightbox()");
  const dl = { classList: makeClassList(), innerHTML: "" };
  const els = { "lightbox-img": { src: "" }, "lightbox-cap": { textContent: "" }, "lightbox-dl": dl };
  const ctx = { $: (id) => els[id], lightboxEl: { dataset: {}, classList: makeClassList(["hidden"]) }, fileUrl: (p) => p, shareIco: () => "", esc: (s) => s, t: (s) => s, MO: { cancel() {} } };
  vm.runInNewContext(`${block}\nglobalThis.__f = openLightbox;`, ctx);
  ctx.__f("/data/user/0/p/files/home/.gemini//antigravity-cli///brain/c1/a.png");
  assert.equal(dl.classList.contains("hidden"), false);
  ctx.__f("/data/user/0/p/files/home/.gemini/./antigravity-cli/brain/c1/.user_uploaded/a.png");
  assert.equal(dl.classList.contains("hidden"), false);
  ctx.__f("/data/user/0/p/files/home/.gemini/antigravity-cli/scratch/../brain/c1/.system_generated/logs/a.png");
  assert.equal(dl.classList.contains("hidden"), true);
  ctx.__f("/data/user/0/p/files/home/.gemini//antigravity-cli///brain/./top.png");
  assert.equal(dl.classList.contains("hidden"), true);
  ctx.__f("/data/user/0/p/files/home/.gemini/antigravity-cli/brain/c1/sub/../.hidden/a.png");
  assert.equal(dl.classList.contains("hidden"), true);
  ctx.__f("/data/user/0/p/files/home/.gemini/antigravity-cli/brain/.user_uploaded/a.png");
  assert.equal(dl.classList.contains("hidden"), true);
  ctx.__f("/data/user/0/p/files/home/.gemini/antigravity-cli/brain/../scratch/a.png");
  assert.equal(dl.classList.contains("hidden"), false);
  ctx.__f("/w/a.png");
  assert.equal(dl.classList.contains("hidden"), false);
});

test("P3-6 17-office：只读下文件太大不再叫人去点看不见的「原版式」/ 外部应用", async () => {
  const code = cut(readWeb("17-office.js"), "  const VW_OFFICE_MAX =", "  const PDF_CONCURRENCY =");
  const bodyEl = { innerHTML: "", querySelector: () => null };
  const VW = { path: "/h/.gemini/antigravity-cli/brain/c1/big.docx", kind: "docx", size: 64 * 1024 * 1024, gen: 1, mgen: 1, readonly: true };
  let fetched = 0;
  const ctx = {
    VW, $: (id) => (id === "vw-body" ? bodyEl : null), viewerEl: { classList: makeClassList() }, vwActs: () => {},
    shareIco: () => "", esc: escH, t: tr, fmtSize: (n) => `${n} B`, fileUrl: (p) => p, api: async () => ({}),
    fetch: async () => { fetched++; return { ok: false, status: 500 }; },
    closeViewerSheet: () => {}, closeViewerPdf: () => {},
    Worker: class { terminate() {} postMessage() {} }, MutationObserver: class { observe() {} disconnect() {} },
    AbortController, DOMException, DOMParser: class {}, Uint8Array, setTimeout: () => 1, clearTimeout: () => {},
  };
  vm.runInNewContext(`${code}\nglobalThis.__o = { vwDocx, vwSheet };`, ctx);
  await ctx.__o.vwDocx();
  assert.equal(fetched, 0, "超限先按大小拦，不读文件");
  assert.ok(!bodyEl.innerHTML.includes("原版式") && !bodyEl.innerHTML.includes("外部应用"), bodyEl.innerHTML);
  assert.ok(bodyEl.innerHTML.includes("只读"));

  VW.readonly = false;
  await ctx.__o.vwDocx();
  assert.ok(bodyEl.innerHTML.includes("原版式"), "非只读照旧提示切原版式");
});
