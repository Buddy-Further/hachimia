// Antigravity 产物目录（~/.gemini/antigravity-cli/brain/<conv-id>/）只读查看与前端自动只读态回归测试
import "../gw/config.mjs";   // 放最前：没走 scripts/test.mjs（没有临时 home）就在这里拦下
import { test, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import vm from "node:vm";
import { CFG } from "../gw/config.mjs";
import { NEXT } from "../gw/http.mjs";
import { isBrainArtifact, isPrivate, zoneOf } from "../gw/pathguard.mjs";
import { pathBlocked, routeFiles, safeFilePath, safeWritePath } from "../gw/files.mjs";
import { routePreview } from "../gw/preview.mjs";
import { routeProjects } from "../gw/projects.mjs";

async function serve(...routes) {
  const srv = http.createServer(async (req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    for (const r of routes) if ((await r(req, res, u, u.pathname)) !== NEXT) return;
    res.writeHead(404).end();
  });
  await new Promise((ok) => srv.listen(0, "127.0.0.1", ok));
  after(() => srv.close());
  return `http://127.0.0.1:${srv.address().port}`;
}

const base = await serve(routeFiles, routePreview, routeProjects);
const raw = (p, opts) => fetch(base + p, opts);
const q = (s) => encodeURIComponent(s);

fs.mkdirSync(CFG.home, { recursive: true });
fs.mkdirSync(CFG.workspace, { recursive: true });

const agyRoot = path.join(CFG.home, ".gemini", "antigravity-cli");
const brainRoot = path.join(agyRoot, "brain");
const convDir = path.join(brainRoot, "conv-test-123");
const scratchDir = path.join(convDir, "scratch");
const uploadedDir = path.join(convDir, ".user_uploaded");
const sysGenDir = path.join(convDir, ".system_generated", "logs");
const hiddenDir = path.join(convDir, ".hidden");
const sshDir = path.join(convDir, ".ssh");
const topUploadedDir = path.join(brainRoot, ".user_uploaded");
const convFileUploadedDir = path.join(brainRoot, "conv-file-uploaded");

for (const d of [scratchDir, uploadedDir, sysGenDir, hiddenDir, sshDir, topUploadedDir, convFileUploadedDir]) {
  fs.mkdirSync(d, { recursive: true });
}

const walkthrough = path.join(convDir, "walkthrough.md");
const scratchMd = path.join(scratchDir, "a.md");
const picPng = path.join(uploadedDir, "pic.png");
const brainHtml = path.join(convDir, "index.html");
const brainApk = path.join(convDir, "app.apk");
const sysTranscript = path.join(sysGenDir, "transcript.jsonl");
const hiddenMd = path.join(hiddenDir, "x.md");
const fileAsUploaded = path.join(convFileUploadedDir, ".user_uploaded");
const topUploadedImg = path.join(topUploadedDir, "x.png");
const topMd = path.join(brainRoot, "top.md");
const settingsJson = path.join(agyRoot, "settings.json");
const gatewayToken = path.join(CFG.home, ".gateway-token");
const secretProvider = path.join(convDir, "ccapp-providers.json");
const sshKey = path.join(sshDir, "id_rsa");

const PNG_BYTES = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x00]);
fs.writeFileSync(walkthrough, "# Walkthrough\n\nAll checks passed.\n");
fs.writeFileSync(scratchMd, "# Scratch\n\nNote A\n");
fs.writeFileSync(picPng, PNG_BYTES);
fs.writeFileSync(brainHtml, "<!doctype html><h1>Brain HTML</h1>\n");
fs.writeFileSync(brainApk, Buffer.from([0x50, 0x4b, 0x03, 0x04, 0x14, 0x00]));
fs.writeFileSync(sysTranscript, "{\"secret\":\"INTERNAL_TRANSCRIPT\"}\n");
fs.writeFileSync(hiddenMd, "HIDDEN_SECRET\n");
fs.writeFileSync(fileAsUploaded, "NOT_A_DIR\n");
fs.writeFileSync(topUploadedImg, PNG_BYTES);
fs.writeFileSync(topMd, "TOP_LEVEL_MD\n");
fs.writeFileSync(settingsJson, "{\"apiKey\":\"TOP_SECRET_SETTINGS\"}\n");
fs.writeFileSync(gatewayToken, "TOP_SECRET_GW_TOKEN\n");
fs.writeFileSync(secretProvider, "{\"key\":\"PROVIDER_SECRET\"}\n");
fs.writeFileSync(sshKey, "PRIVATE_SSH_KEY\n");

// 外部逃逸软链目标（落在 CFG.home 私有目录内、brain/ 之外）
const outsideDir = fs.mkdtempSync(path.join(CFG.home, "brain-sym-out-"));
const outsideLeak = path.join(outsideDir, "leak.md");
fs.writeFileSync(outsideLeak, "OUTSIDE_LEAK_CONTENT\n");

const symToToken = path.join(convDir, "escape-token.md");
const symToOutsideDir = path.join(convDir, "escape-dir");
fs.symlinkSync(gatewayToken, symToToken);
fs.symlinkSync(outsideDir, symToOutsideDir);

const wsFile = path.join(CFG.workspace, "normal-ws.md");
fs.writeFileSync(wsFile, "# Workspace Note\n");

after(() => {
  fs.rmSync(agyRoot, { recursive: true, force: true });
  fs.rmSync(gatewayToken, { force: true });
  fs.rmSync(outsideDir, { recursive: true, force: true });
  fs.rmSync(wsFile, { force: true });
});

// 绑定挂载别名检查（/data/user/0/<pkg> <-> /data/data/<pkg>）
const realHome = fs.realpathSync(CFG.home);
const aliasMatch = /^\/data\/(user\/0|data)\/([^/]+)(\/.*)$/.exec(realHome);
const alias = (p) => (aliasMatch && aliasMatch[1] === "data"
  ? p.replace(/^\/data\/data\//, "/data/user/0/")
  : p.replace(/^\/data\/user\/0\//, "/data/data/"));
const haveAlias = !!aliasMatch && fs.existsSync(alias(realHome)) && alias(realHome) !== realHome;

async function withDataDir(dir, fn) {
  const old = process.env.CCAPP_DATA_DIR;
  process.env.CCAPP_DATA_DIR = dir;
  try { return await fn(); } finally {
    if (old == null) delete process.env.CCAPP_DATA_DIR;
    else process.env.CCAPP_DATA_DIR = old;
  }
}

test("1. 正常只读放行：walkthrough.md / scratch/a.md / .user_uploaded/pic.png 走 stat + file 且带 readonly: true 与沙箱头", async () => {
  assert.equal(isBrainArtifact(""), false);
  assert.equal(isBrainArtifact(null), false);
  assert.equal(isBrainArtifact(undefined), false);
  assert.equal(isBrainArtifact(123), false);
  assert.equal(isBrainArtifact(fs.realpathSync(wsFile)), false);

  const cases = [
    { file: walkthrough, kind: "text", body: Buffer.from("# Walkthrough\n\nAll checks passed.\n") },
    { file: scratchMd, kind: "text", body: Buffer.from("# Scratch\n\nNote A\n") },
    { file: picPng, kind: "image", body: PNG_BYTES },
  ];

  for (const c of cases) {
    const real = fs.realpathSync(c.file);
    assert.equal(isBrainArtifact(real), true, `${real} 应被 isBrainArtifact 放行`);

    const sr = await raw(`/api/file/stat?path=${q(c.file)}`);
    assert.equal(sr.status, 200, `${c.file} stat 应为 200`);
    const sj = await sr.json();
    assert.equal(sj.dir, false);
    assert.equal(sj.readonly, true, `${c.file} stat 必须返回 readonly: true`);
    assert.equal(sj.path, real);
    assert.equal(sj.size, c.body.length);
    assert.equal(sj.kind, c.kind);

    const fr = await raw(`/api/file?path=${q(c.file)}`);
    assert.equal(fr.status, 200, `${c.file} file 应为 200`);
    assert.equal(fr.headers.get("content-security-policy"), "sandbox");
    assert.equal(fr.headers.get("x-content-type-options"), "nosniff");
    const got = Buffer.from(await fr.arrayBuffer());
    assert.deepEqual(got, c.body);
  }

  // file:// URL 形式读取同样生效
  const fileUrlRes = await raw(`/api/file?path=${q("file://" + fs.realpathSync(walkthrough))}`);
  assert.equal(fileUrlRes.status, 200);
  assert.equal(await fileUrlRes.text(), "# Walkthrough\n\nAll checks passed.\n");

  // 普通工作区文件 stat 不应带 readonly: true
  const wsStat = await (await raw(`/api/file/stat?path=${q(wsFile)}`)).json();
  assert.equal(wsStat.dir, false);
  assert.equal(wsStat.readonly, undefined);
});

test("2. 绑定挂载别名一致性：/data/data/<pkg> 与 /data/user/0/<pkg> 行为完全一致", { skip: !haveAlias && "本机没有 /data/data 绑定挂载别名" }, async () => {
  await withDataDir(`/data/user/0/${aliasMatch[2]}`, async () => {
    const sr = await raw(`/api/file/stat?path=${q(alias(walkthrough))}`);
    assert.equal(sr.status, 200);
    const sj = await sr.json();
    assert.equal(sj.readonly, true);

    const fr = await raw(`/api/file?path=${q(alias(walkthrough))}`);
    assert.equal(fr.status, 200);
    assert.equal(await fr.text(), "# Walkthrough\n\nAll checks passed.\n");

    for (const blocked of [sysTranscript, topMd, settingsJson]) {
      assert.equal((await raw(`/api/file/stat?path=${q(alias(blocked))}`)).status, 403, `别名 stat 必须拦截 ${blocked}`);
      assert.equal((await raw(`/api/file?path=${q(alias(blocked))}`)).status, 403, `别名 file 必须拦截 ${blocked}`);
    }
  });
});

test("3. 严格 403 拦截：隐藏目录、顶级文件、凭据文件、目录探测/列目录与软链逃逸", async () => {
  const blockedFiles = [
    sysTranscript,
    hiddenMd,
    fileAsUploaded,
    topUploadedImg,
    topMd,
    settingsJson,
    gatewayToken,
    secretProvider,
    sshKey,
    symToToken,
    path.join(symToOutsideDir, "leak.md"),
    path.join(convDir, "..", "..", "settings.json"),
  ];

  for (const p of blockedFiles) {
    try { assert.equal(isBrainArtifact(fs.realpathSync(p)), false, `isBrainArtifact 不得放行 ${p}`); } catch {}
    const sr = await raw(`/api/file/stat?path=${q(p)}`);
    assert.equal(sr.status, 403, `stat 必须返回 403: ${p}`);
    const fr = await raw(`/api/file?path=${q(p)}`);
    assert.equal(fr.status, 403, `file 必须返回 403: ${p}`);
    const body = await fr.text();
    assert.equal(body.includes("TOP_SECRET"), false);
    assert.equal(body.includes("OUTSIDE_LEAK"), false);
    assert.equal(body.includes("INTERNAL_TRANSCRIPT"), false);
  }

  // 目录 stat 与 /api/files 列目录在 brain/ 下全部 403
  for (const d of [brainRoot, convDir, scratchDir, uploadedDir]) {
    assert.equal((await raw(`/api/file/stat?path=${q(d)}`)).status, 403, `目录 stat 必须 403: ${d}`);
    assert.equal((await raw(`/api/files?path=${q(d)}`)).status, 403, `/api/files 必须 403: ${d}`);
  }
});

test("4. brain 目录本身是软链时：isBrainArtifact 与 /api/file* 一律 403", async () => {
  const realBrainSaved = path.join(agyRoot, "brain-real-backup");
  const symTarget = path.join(agyRoot, "brain-sym-target");
  const symConv = path.join(symTarget, "conv-sym");
  fs.mkdirSync(symConv, { recursive: true });
  const targetFile = path.join(symConv, "walkthrough.md");
  fs.writeFileSync(targetFile, "SYMLINK_BRAIN_SECRET\n");

  fs.renameSync(brainRoot, realBrainSaved);
  try {
    fs.symlinkSync(symTarget, brainRoot);
    const viaSym = path.join(brainRoot, "conv-sym", "walkthrough.md");
    assert.equal(isBrainArtifact(fs.realpathSync(viaSym)), false);
    assert.equal((await raw(`/api/file/stat?path=${q(viaSym)}`)).status, 403);
    const fr = await raw(`/api/file?path=${q(viaSym)}`);
    assert.equal(fr.status, 403);
    assert.equal((await fr.text()).includes("SYMLINK_BRAIN_SECRET"), false);
  } finally {
    fs.rmSync(brainRoot, { recursive: true, force: true });
    fs.renameSync(realBrainSaved, brainRoot);
    fs.rmSync(symTarget, { recursive: true, force: true });
  }
});

test("5. 硬链（st.nlink > 1）拦截：拒绝通过硬链读取私有文件", async (t) => {
  const hardSecret = path.join(CFG.home, "hard-secret.txt");
  const hardLink = path.join(convDir, "hard.md");
  fs.writeFileSync(hardSecret, "HARDLINK_SECRET\n");
  let linked = false;
  try {
    fs.linkSync(hardSecret, hardLink);
    linked = true;
  } catch (e) {
    if (!/EPERM|EACCES|EXDEV|ENOTSUP/.test(String(e.code || ""))) throw e;
  }

  try {
    if (linked) {
      const r = safeFilePath(hardLink, { allowBrainRead: true });
      assert.equal(r.status, 403);
      assert.equal(r.error, "forbidden");
      assert.equal((await raw(`/api/file/stat?path=${q(hardLink)}`)).status, 403);
      const fr = await raw(`/api/file?path=${q(hardLink)}`);
      assert.equal(fr.status, 403);
      assert.equal((await fr.text()).includes("HARDLINK_SECRET"), false);
    } else {
      // 文件系统禁止硬链时，模拟 statSync 返回 nlink > 1 验证防御分支
      const origStat = fs.statSync;
      const realWalkthrough = fs.realpathSync(walkthrough);
      const mStat = t.mock.method(fs, "statSync", (p, ...a) => {
        const s = origStat(p, ...a);
        if (String(p) === realWalkthrough) return Object.assign(Object.create(Object.getPrototypeOf(s)), s, { nlink: 2 });
        return s;
      });
      try {
        const r = safeFilePath(walkthrough, { allowBrainRead: true });
        assert.equal(r.status, 403);
        assert.equal(r.error, "forbidden");
        assert.equal((await raw(`/api/file/stat?path=${q(walkthrough)}`)).status, 403);
        assert.equal((await raw(`/api/file?path=${q(walkthrough)}`)).status, 403);
      } finally {
        mStat.mock.restore();
      }
    }

    // fstatSync TOCTOU 复核：statSync 时 nlink=1，open 后 fstatSync 变成 nlink=2 → 403
    const origFstat = fs.fstatSync;
    let bumped = false;
    const mFstat = t.mock.method(fs, "fstatSync", (fd, ...a) => {
      const s = origFstat(fd, ...a);
      if (!bumped && s.isFile()) {
        bumped = true;
        return Object.assign(Object.create(Object.getPrototypeOf(s)), s, { nlink: 2 });
      }
      return s;
    });
    try {
      const fr = await raw(`/api/file?path=${q(walkthrough)}`);
      assert.equal(fr.status, 403);
      assert.equal(bumped, true);
    } finally {
      mFstat.mock.restore();
    }
  } finally {
    fs.rmSync(hardLink, { force: true });
    fs.rmSync(hardSecret, { force: true });
  }
});

test("6. 零写/预览/项目放宽：pathBlocked/safeFilePath(默认)/save/new/mkdir/rename/delete/preview/projects 一律 403", async () => {
  const realWalk = fs.realpathSync(walkthrough);
  assert.equal(pathBlocked(realWalk), true);
  assert.equal(zoneOf(realWalk), "private");
  assert.equal(isPrivate(realWalk), true);

  // safeFilePath 默认不带 allowBrainRead 时必须 403
  const def = safeFilePath(walkthrough);
  assert.equal(def.status, 403);
  assert.equal(def.error, "forbidden");

  // safeWritePath 必须 403
  assert.equal(safeWritePath(walkthrough).status, 403);
  assert.equal(safeWritePath(path.join(convDir, "fresh.md")).status, 403);

  const origBody = fs.readFileSync(walkthrough, "utf8");
  const mtime = fs.statSync(walkthrough).mtimeMs;

  // POST /api/file/save → 403 且不改内容
  const saveRes = await raw(`/api/file/save?path=${q(walkthrough)}&mtime=${mtime}&force=1`, {
    method: "POST",
    body: "TAMPERED",
  });
  assert.equal(saveRes.status, 403);
  assert.equal(fs.readFileSync(walkthrough, "utf8"), origBody);

  // POST /api/file/new → 403 且不建文件
  const freshFile = path.join(convDir, "fresh-new.md");
  const newRes = await raw(`/api/file/new?path=${q(freshFile)}`, { method: "POST" });
  assert.equal(newRes.status, 403);
  assert.equal(fs.existsSync(freshFile), false);

  // POST /api/file/mkdir → 403 且不建目录
  const freshDir = path.join(convDir, "fresh-dir");
  const mkdirRes = await raw(`/api/file/mkdir?path=${q(freshDir)}`, { method: "POST" });
  assert.equal(mkdirRes.status, 403);
  assert.equal(fs.existsSync(freshDir), false);

  // POST /api/file/rename → 403 且原文件还在
  const renRes = await raw(`/api/file/rename?from=${q(walkthrough)}&name=renamed.md`, { method: "POST" });
  assert.equal(renRes.status, 403);
  assert.equal(fs.existsSync(walkthrough), true);
  assert.equal(fs.existsSync(path.join(convDir, "renamed.md")), false);

  // POST /api/file/delete → 403 且原文件还在
  const delRes = await raw(`/api/file/delete?path=${q(walkthrough)}`, { method: "POST" });
  assert.equal(delRes.status, 403);
  assert.equal(fs.existsSync(walkthrough), true);

  // POST /api/preview → 403
  const pvRes = await raw("/api/preview", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ path: brainHtml }),
  });
  assert.equal(pvRes.status, 403);

  // POST /api/projects → 403
  for (const dir of [convDir, brainRoot]) {
    const pjRes = await raw("/api/projects", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ name: "brain-proj", mode: "dir", path: dir }),
    });
    assert.equal(pjRes.status, 403, `POST /api/projects 对 ${dir} 必须返回 403`);
  }
});

// ── 前端 vm 沙箱行为验证 ───────────────────────────────────────────────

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
      if (force === undefined) { if (set.has(c)) { set.delete(c); return false; } set.add(c); return true; }
      if (force) set.add(c); else set.delete(c);
      return !!force;
    },
  };
}

test("7. 前端 01-core.js：openPath 透传 readonly 与跳过 APK 安装；openLightbox 允许正常 brain 产物分享并拦截内部/显式只读路径", async () => {
  const src01 = readWeb("01-core.js");
  const lbBlock = cut(src01, "  // ── 图片查看器", "  // 代码复制 + 图片点击");
  const openPathBlock = cut(src01, "  // 回复 / 查看器里的本机路径", "  const onPathLink =");

  const viewerCalls = [];
  const installCalls = [];
  const shareCalls = [];
  const filesCalls = [];
  let statResult = null;
  let lbClick = null;

  const mkEl = (id, cls = []) => ({
    id,
    src: "",
    textContent: "",
    innerHTML: "",
    dataset: {},
    classList: makeClassList(cls),
    removeAttribute(a) { if (a === "src") this.src = ""; },
    addEventListener(type, fn) { if (type === "click") lbClick = fn; },
  });
  const elements = {
    "lightbox-img": mkEl("lightbox-img"),
    "lightbox-cap": mkEl("lightbox-cap"),
    "lightbox-dl": mkEl("lightbox-dl"),
    "viewer": mkEl("viewer", ["hidden"]),
  };
  const lightboxEl = mkEl("lightbox", ["hidden"]);

  const ctx = {
    $: (id) => elements[id] || null,
    lightboxEl,
    fileUrl: (p) => "/api/file?path=" + encodeURIComponent(p),
    shareIco: () => "<svg/>",
    esc: (s) => String(s),
    t: (s) => s,
    MO: { cancel() {}, hide(el, _c, _ms, cb) { el.classList.add("hidden"); cb?.(); } },
    shareFile: (p) => shareCalls.push(p),
    document: { addEventListener() {} },
    latest: () => () => true,
    api: async () => statResult,
    toast: () => {},
    closeViewer: () => {},
    VW: { dirty: false },
    openFiles: (p) => filesCalls.push(p),
    canShare: () => true,
    vwInstallApk: (p) => installCalls.push(p),
    openViewer: (...a) => viewerCalls.push(a),
  };

  vm.runInNewContext(`${lbBlock}\n${openPathBlock}\nglobalThis.__h = { openLightbox, openPath };`, ctx);
  const { openLightbox, openPath } = ctx.__h;

  // 7a. openPath 透传 readonly: true
  statResult = { path: "/h/.gemini/antigravity-cli/brain/c1/walkthrough.md", kind: "text", size: 120, dir: false, readonly: true };
  await openPath(statResult.path, 0);
  assert.deepEqual(JSON.parse(JSON.stringify(viewerCalls.at(-1))), [statResult.path, "text", 120, { readonly: true }]);

  // 7b. openPath 带行号 + readonly: true
  await openPath(statResult.path, 15);
  assert.deepEqual(JSON.parse(JSON.stringify(viewerCalls.at(-1))), [statResult.path, "text", 120, { line: 15, readonly: true }]);

  // 7c. brain/ 里的 .apk 不调 vwInstallApk，改为 readonly 打开查看器
  statResult = { path: "/h/.gemini/antigravity-cli/brain/c1/app.apk", kind: "archive", size: 500, dir: false, readonly: true };
  await openPath(statResult.path, 0);
  assert.equal(installCalls.length, 0);
  assert.deepEqual(JSON.parse(JSON.stringify(viewerCalls.at(-1))), [statResult.path, "archive", 500, { readonly: true }]);

  // 7d. 普通工作区 .apk 照常走 vwInstallApk
  statResult = { path: "/w/app.apk", kind: "archive", size: 500, dir: false };
  await openPath(statResult.path, 0);
  assert.deepEqual([...installCalls], ["/w/app.apk"]);

  // 7e. openLightbox 对正常 brain/ 产物允许分享；对 .system_generated / 顶层 / 隐藏段仍隐藏 #lightbox-dl
  const brainImg = "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/c1/.user_uploaded/pic.png";
  openLightbox(brainImg);
  assert.equal(elements["lightbox-dl"].classList.contains("hidden"), false);
  lbClick({ target: { closest: (s) => (s === "#lightbox-dl" ? elements["lightbox-dl"] : null) } });
  assert.deepEqual([...shareCalls], [brainImg]);

  for (const blockedImg of [
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/c1/.system_generated/logs/x.png",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/c1/.hidden/x.png",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/top.png",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/.user_uploaded/x.png",
  ]) {
    openLightbox(blockedImg);
    assert.equal(elements["lightbox-dl"].classList.contains("hidden"), true, `内部 brain 路径应隐藏分享：${blockedImg}`);
    lbClick({ target: { closest: (s) => (s === "#lightbox-dl" ? elements["lightbox-dl"] : null) } });
  }
  assert.deepEqual([...shareCalls], [brainImg]);

  // 7f. openLightbox 对普通聊天图片恢复显示 #lightbox-dl，即使在分屏打开时也是独立的
  openLightbox("/w/chat-pic.png");
  assert.equal(elements["lightbox-dl"].classList.contains("hidden"), false);
  lbClick({ target: { closest: (s) => (s === "#lightbox-dl" ? elements["lightbox-dl"] : null) } });
  assert.deepEqual([...shareCalls], [brainImg, "/w/chat-pic.png"]);

  // 7g. 显式传入 { readonly: true } 同样隐藏 #lightbox-dl
  openLightbox("/w/explicit-ro.png", { readonly: true });
  assert.equal(elements["lightbox-dl"].classList.contains("hidden"), true);
  lbClick({ target: { closest: (s) => (s === "#lightbox-dl" ? elements["lightbox-dl"] : null) } });
  assert.deepEqual([...shareCalls], [brainImg, "/w/chat-pic.png"]);
});

test("8. 前端 16-viewer-git.js：VW.readonly 完整只读行为、按钮抑制、编辑/保存封锁与 file:/// 图片解析", async () => {
  const src16 = readWeb("16-viewer-git.js");
  const viewerCode = cut(src16, '  const viewerEl = $("viewer");', "");

  const prefs = new Map([["cc.vw.mdmode", "edit"], ["cc.vw.htmlmode", "html"]]);
  const setPrefs = [];
  const fetchCalls = [];
  const apiCalls = [];
  const postCalls = [];
  const shareCalls = [];
  const insertCalls = [];
  const toasts = [];
  const execCalls = [];
  let actsClick = null;
  let currentTa = null;
  let fetchImpl = async () => ({
    ok: true,
    status: 200,
    headers: { get: (k) => (k.toLowerCase() === "x-mtime" ? "123456" : null) },
    arrayBuffer: async () => new TextEncoder().encode("# Title\n\nBody\n").buffer,
  });

  const makeTa = () => {
    const listeners = new Map();
    const gutIn = { style: { transform: "" }, innerHTML: "" };
    const gut = { style: {}, classList: makeClassList(), addEventListener() {} };
    return {
      value: "",
      readOnly: false,
      scrollTop: 0,
      clientHeight: 600,
      classList: makeClassList(),
      parentElement: {
        querySelector: (s) => (s === ".vw-gut-in" ? gutIn : s === ".vw-gut" ? gut : null),
      },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch(type, ev = {}) {
        const e = { type, defaultPrevented: false, preventDefault() { this.defaultPrevented = true; }, ...ev };
        for (const fn of listeners.get(type) || []) fn(e);
        return e;
      },
      setSelectionRange() {},
    };
  };

  const viewerEl = { classList: makeClassList(["hidden"]) };
  const vwName = { textContent: "", title: "" };
  const vwInfoEl = { textContent: "" };
  const vwActsEl = {
    innerHTML: "",
    addEventListener(type, fn) { if (type === "click") actsClick = fn; },
  };
  const vwBodyEl = {
    _html: "",
    clientWidth: 360,
    firstElementChild: null,
    get innerHTML() { return this._html; },
    set innerHTML(v) {
      this._html = String(v);
      currentTa = this._html.includes('id="vw-text"') ? makeTa() : null;
    },
    querySelector(s) {
      if (s === ".vw-html") return null;
      if (s === "video,audio") return { addEventListener() {} };
      return null;
    },
    addEventListener() {},
  };

  const els = {
    viewer: viewerEl,
    "vw-name": vwName,
    "vw-info": vwInfoEl,
    "vw-acts": vwActsEl,
    "vw-body": vwBodyEl,
  };

  const ctx = {
    $: (id) => (id === "vw-text" ? currentTa : els[id] || null),
    document: {
      hidden: false,
      documentElement: { dataset: {} },
      execCommand: (...a) => execCalls.push(a),
      createElement: () => ({ style: {}, classList: makeClassList(), appendChild() {}, remove() {} }),
      createDocumentFragment: () => ({ appendChild() {} }),
    },
    window: { addEventListener() {}, devicePixelRatio: 1, CCLayout: { raise() {} } },
    CCLayout: { raise() {} },
    MO: { cancel() {}, hide(el, _c, _ms, cb) { el.classList.add("hidden"); cb?.(); }, paneOut: () => "" },
    localStorage: {
      getItem: (k) => (prefs.has(k) ? prefs.get(k) : null),
      setItem: (k, v) => { setPrefs.push([k, v]); prefs.set(k, v); },
      removeItem: (k) => prefs.delete(k),
    },
    indexedDB: {
      open: () => { throw new Error("idb skipped in readonly"); },
    },
    fetch: (u, o) => { fetchCalls.push({ u, o }); return fetchImpl(u, o); },
    api: async (u, o) => { apiCalls.push({ u, o }); return { notRepo: true }; },
    post: async (u, b) => { postCalls.push({ u, b }); return {}; },
    confirm: () => false,
    prompt: () => null,
    toast: (msg, err) => toasts.push({ msg, err: !!err }),
    t: (s, v) => (v ? s.replace(/\{(\w+)\}/g, (_, k) => String(v[k] ?? "")) : s),
    tk: (s) => s,
    esc: (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c])),
    fmtSize: (n) => `${n} B`,
    fileUrl: (p, dl) => `/api/file?path=${encodeURIComponent(p)}${dl ? "&download=1" : ""}`,
    shareIco: () => "<svg/>",
    shareFile: (p) => shareCalls.push(p),
    insertAtCursor: (s) => insertCalls.push(s),
    openPdfToolbox: () => {},
    openWeb: () => {},
    openGit: () => {},
    openFiles: () => {},
    extImg: () => "",
    renderMd: (txt, imgFn) => `<p>${txt}|${imgFn ? imgFn(".user_uploaded/pic.png") : ""}</p>`,
    enhanceMd: () => {},
    diffHtml: (d) => d,
    gsTitle: (k) => k,
    kindIcon: (k) => k,
    canShare: () => true,
    stopPaneMedia: () => {},
    fsViewerChanged: () => {},
    fsViewerOrigin: () => null,
    closeViewerSheet: () => {},
    closeViewerPdf: () => {},
    closeViewerDocx: () => {},
    closeViewer: () => { viewerEl.classList.add("hidden"); },
    vwFail: (msg) => { vwBodyEl.innerHTML = `<div class="vw-empty">${msg}</div>`; },
    arcAskPassword: async () => null,
    arcExtractDlg: () => {},
    arcPost: async () => ({}),
    arcCrumbs: () => "",
    arcJoin: (a, b) => (a ? `${a}/${b}` : b),
    TextDecoder,
    Uint8Array,
    URL,
    URLSearchParams,
    ResizeObserver: class { observe() {} disconnect() {} },
    IntersectionObserver: class { observe() {} disconnect() {} },
    getComputedStyle: () => ({ lineHeight: "20px", paddingTop: "0", paddingRight: "0", paddingLeft: "0", padding: "0", font: "14px mono", tabSize: "2", whiteSpace: "pre-wrap", wordBreak: "normal", overflowWrap: "anywhere" }),
    setTimeout: () => 1,
    clearTimeout: () => {},
    setInterval: () => 1,
    clearInterval: () => {},
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    Math,
    Date,
  };

  vm.runInNewContext(`${viewerCode}\nglobalThis.__v = { VW, openViewer, vwLoadText, vwRenderText, vwRenderActs, vwActs, vwInfo, vwSave, vwFallback, mdImgSrc };`, ctx);
  const v = ctx.__v;

  // 8a. Markdown + VW.readonly = true：忽略 cc.vw.mdmode="edit"，默认开 "md" 预览，跳过 vwGitCheck / draftTake
  const mdPath = "/h/.gemini/antigravity-cli/brain/c1/walkthrough.md";
  await v.openViewer(mdPath, "text", 18, { readonly: true });
  assert.equal(v.VW.readonly, true);
  assert.equal(v.VW.mode, "md");
  assert.equal(apiCalls.some((c) => c.u.includes("/api/git/status")), false, "readonly 下不得调用 vwGitCheck");
  assert.ok(vwActsEl.innerHTML.includes('data-a="share"'), "readonly 顶栏允许分享按钮");
  assert.ok(!vwActsEl.innerHTML.includes('data-a="save"'), "readonly 顶栏不得出现保存按钮");
  assert.ok(vwActsEl.innerHTML.includes('data-a="edit"') && vwActsEl.innerHTML.includes("源码"), "readonly md 预览应显示「源码」切换按钮");
  assert.ok(vwActsEl.innerHTML.includes('data-a="insert"'), "仍保留插入 @路径");

  // vwInfo() 在 !VW.enc && VW.readonly 与 VW.enc && VW.readonly 均展示 · 只读
  v.vwInfo();
  assert.equal(vwInfoEl.textContent, "18 B · 只读");
  v.VW.enc = "GBK";
  v.vwInfo();
  assert.equal(vwInfoEl.textContent, "18 B · GBK · 只读");
  v.VW.enc = "";

  // 点击切换到源码态：不写 cc.vw.mdmode，不加载 CodeMirror，textarea.readOnly = true，显示「预览」且无保存
  setPrefs.length = 0;
  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "edit" } } : null) } });
  assert.equal(v.VW.mode, "edit");
  assert.equal(setPrefs.some(([k]) => k === "cc.vw.mdmode"), false, "readonly 切源码不得写 cc.vw.mdmode");
  assert.ok(currentTa, "readonly md 源码态必须使用只读 textarea");
  assert.equal(currentTa.readOnly, true);
  assert.ok(vwActsEl.innerHTML.includes('data-a="md"') && vwActsEl.innerHTML.includes("预览"));
  assert.ok(!vwActsEl.innerHTML.includes('data-a="save"'));
  assert.ok(vwActsEl.innerHTML.includes('data-a="share"'));

  // input / Ctrl+S / Tab 在只读 textarea 上均被拦截
  fetchCalls.length = 0;
  execCalls.length = 0;
  currentTa.dispatch("input");
  assert.equal(v.VW.dirty, false, "readonly 下 input 不得置 dirty");
  currentTa.dispatch("keydown", { ctrlKey: true, key: "s" });
  currentTa.dispatch("keydown", { key: "Tab" });
  assert.equal(fetchCalls.some((c) => c.u.includes("/api/file/save")), false, "readonly 下 Ctrl+S 不得发 /api/file/save");
  assert.equal(execCalls.length, 0, "readonly 下 Tab 不得调用 execCommand");

  // 切回预览态同样不写 cc.vw.mdmode
  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "md" } } : null) } });
  assert.equal(v.VW.mode, "md");
  assert.equal(setPrefs.some(([k]) => k === "cc.vw.mdmode"), false, "readonly 切预览不得写 cc.vw.mdmode");

  // 点击被屏蔽的写/预览动作（save / html）必须无副作用，share 与 insert 照常可用
  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "share" } } : null) } });
  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "save" } } : null) } });
  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "html" } } : null) } });
  assert.deepEqual([...shareCalls], [mdPath]);
  assert.equal(fetchCalls.some((c) => c.u.includes("/api/file/save")), false);
  assert.equal(postCalls.some((c) => c.u.includes("/api/preview")), false);

  actsClick({ target: { closest: (s) => (s === "[data-a]" ? { dataset: { a: "insert" } } : null) } });
  assert.deepEqual([...insertCalls], ["@" + mdPath]);

  // 8b. 直接调用 vwSave(false) / vwSave(true) 在 VW.readonly = true 时必须拒发 /api/file/save
  fetchCalls.length = 0;
  toasts.length = 0;
  v.VW.dirty = true;
  await v.vwSave(false);
  await v.vwSave(true);
  assert.equal(fetchCalls.length, 0);
  assert.ok(toasts.some((x) => x.msg === "只读" && x.err === true));
  v.VW.dirty = false;

  // 8c. HTML + VW.readonly = true：忽略 cc.vw.htmlmode="html"，直接进源码且不调 /api/preview，不显示「预览」按钮
  postCalls.length = 0;
  await v.openViewer("/h/.gemini/antigravity-cli/brain/c1/index.html", "text", 30, { readonly: true });
  assert.equal(v.VW.mode, "edit");
  assert.equal(postCalls.length, 0, "readonly html 不得调 /api/preview");
  assert.ok(currentTa && currentTa.readOnly === true);
  assert.ok(!vwActsEl.innerHTML.includes('data-a="html"'));
  assert.ok(!vwActsEl.innerHTML.includes('data-a="save"'));
  assert.ok(vwActsEl.innerHTML.includes('data-a="share"'));
  assert.ok(vwActsEl.innerHTML.includes('data-a="wrap"'), "非 md 只读源码保留换行按钮");

  // 8d. vwFallback / 超大文件 / 二进制文件在 VW.readonly 下隐藏 APK 安装与下载，保留分享入口
  v.VW.readonly = true;
  v.VW.path = "/h/.gemini/antigravity-cli/brain/c1/app.apk";
  v.VW.size = 100;
  v.vwFallback(v.VW.path);
  assert.ok(vwBodyEl.innerHTML.includes('data-a="share"'));
  assert.ok(!vwBodyEl.innerHTML.includes('data-a="apk"'));

  v.VW.size = 32 * 1024 * 1024;
  await v.vwLoadText("edit");
  assert.ok(vwBodyEl.innerHTML.includes('data-a="share"'));
  assert.ok(!vwBodyEl.innerHTML.includes("download"));

  v.VW.size = 16;
  fetchImpl = async () => ({
    ok: true,
    status: 200,
    headers: { get: () => "100" },
    arrayBuffer: async () => new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x00, 0x01]).buffer,
  });
  await v.vwLoadText("edit");
  assert.ok(vwBodyEl.innerHTML.includes('data-a="share"'));

  // 8e. mdImgSrc 对 file:/// 与 file://localhost/ 的归一化
  v.VW.path = mdPath;
  assert.equal(
    v.mdImgSrc("file:///data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/c1/.user_uploaded/pic.png"),
    "/api/file?path=" + encodeURIComponent("/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/c1/.user_uploaded/pic.png"),
  );
  assert.equal(
    v.mdImgSrc("file://localhost/data/a/shot%201.png"),
    "/api/file?path=" + encodeURIComponent("/data/a/shot 1.png"),
  );
  assert.equal(
    v.mdImgSrc(".user_uploaded/pic.png"),
    "/api/file?path=" + encodeURIComponent("/h/.gemini/antigravity-cli/brain/c1/.user_uploaded/pic.png"),
  );
});

test("9. 前端 17-office.js：VW.readonly 下隐藏 aspdf / pdftools 入口，保留分享", async () => {
  const src17 = readWeb("17-office.js");
  const officeCode = cut(src17, "  const VW_OFFICE_MAX =", "  const PDF_CONCURRENCY =");

  const actsCalls = [];
  const bodyEl = {
    innerHTML: "",
    querySelector: (s) => (s === '[data-a="lo-install"]' || s === '[data-a="aspdf"]' ? { addEventListener() {} } : null),
  };
  const VW = { path: "/h/.gemini/antigravity-cli/brain/c1/report.pdf", kind: "pdf", size: 100, gen: 1, mgen: 1, readonly: true };

  const ctx = {
    VW,
    $: (id) => (id === "vw-body" ? bodyEl : null),
    viewerEl: { classList: makeClassList() },
    vwActs: (list) => actsCalls.push(list),
    shareIco: () => "<svg/>",
    esc: (s) => String(s),
    t: (s) => s,
    fmtSize: (n) => `${n} B`,
    fileUrl: (p) => "/api/file?path=" + encodeURIComponent(p),
    api: async () => ({}),
    fetch: async () => ({ ok: false, status: 403 }),
    closeViewerDocx: () => {},
    closeViewerSheet: () => {},
    closeViewerPdf: () => {},
    Worker: class { terminate() {} },
    MutationObserver: class { observe() {} disconnect() {} },
    AbortController,
    DOMException,
    DOMParser: class {},
    Uint8Array,
    setTimeout: () => 1,
    clearTimeout: () => {},
  };

  vm.runInNewContext(`${officeCode}\nglobalThis.__o = { vwFail, vwOfficeMissing, vwPdf, vwDocx, vwSheet };`, ctx);
  const o = ctx.__o;

  o.vwFail("转换失败", true);
  assert.ok(bodyEl.innerHTML.includes('data-a="share"'), "readonly vwFail 保留分享按钮");
  assert.ok(!bodyEl.innerHTML.includes('data-a="aspdf"'), "readonly vwFail 不得带转 PDF 按钮");

  o.vwOfficeMissing(true, () => true);
  assert.ok(bodyEl.innerHTML.includes('data-a="share"'), "readonly vwOfficeMissing 保留分享按钮");

  actsCalls.length = 0;
  await o.vwPdf();
  assert.equal(actsCalls[0].some(([, a]) => a === "pdftools"), false, "readonly vwPdf 不得带 pdftools");

  actsCalls.length = 0;
  VW.kind = "docx";
  await o.vwDocx();
  assert.equal(actsCalls[0].some(([, a]) => a === "aspdf"), false, "readonly vwDocx 不得带 aspdf");

  actsCalls.length = 0;
  VW.kind = "sheet";
  await o.vwSheet();
  assert.equal(actsCalls[0].some(([, a]) => a === "aspdf"), false, "readonly vwSheet 不得带 aspdf");
});
