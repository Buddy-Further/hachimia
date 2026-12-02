// CI 与 v0.2.8 综合复核回归测试：覆盖 cc-seal / cc-guard / acp-client / acp-events / userconf / projtrust / WebUI / Office Worker
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import crypto from "node:crypto";
import vm from "node:vm";
import { spawnSync } from "node:child_process";
import { judge } from "../guard/cc-guard.mjs";
import { acpToGuardInput } from "../gw/acp-events.mjs";
import { createAcpClient } from "../gw/acp-client.mjs";
import { projectRisks } from "../gw/projtrust.mjs";

const ROOT = path.resolve(new URL("../..", import.meta.url).pathname);
const APP = path.join(ROOT, "gateway/web/app");
const readApp = (f) => fs.readFileSync(path.join(APP, f), "utf8");
const shBin = fs.existsSync("/system/bin/sh") ? "/system/bin/sh" : "/bin/sh";

const take = (s, start, end) => {
  const a = s.indexOf(start);
  const b = s.indexOf(end, a);
  assert.ok(a >= 0 && b > a, `找不到片段: ${start} .. ${end}`);
  return s.slice(a, b);
};

test("cc-seal.mjs: 部署态下即使注入 CCAPP_TEST=1 仍锁定随包 home，且缺失二进制 fail-closed 退出 4", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "audit-seal-"));
  try {
    const appDir = path.join(root, "app");
    const realHome = path.join(root, "home");
    const spoofHome = path.join(root, "spoof");
    fs.mkdirSync(path.join(appDir, "guard"), { recursive: true });
    fs.mkdirSync(path.join(appDir, "gw"), { recursive: true });
    fs.mkdirSync(realHome, { recursive: true });
    fs.copyFileSync(path.join(ROOT, "gateway/guard/cc-seal.mjs"), path.join(appDir, "guard/cc-seal.mjs"));
    for (const f of ["config.mjs", "edition.mjs", "seal.mjs", "claudeseal.mjs", "saferead.mjs", "statefile.mjs", "tamper.mjs", "projtrust.mjs", "userconf.mjs", "pathguard.mjs"]) {
      const src = path.join(ROOT, "gateway/gw", f);
      if (fs.existsSync(src)) fs.copyFileSync(src, path.join(appDir, "gw", f));
    }
    fs.writeFileSync(path.join(appDir, "EDITION"), "release\n");

    const vdir = path.join(spoofHome, ".local/share/hachimia/agy/1.0.0");
    fs.mkdirSync(vdir, { recursive: true });
    const spoofBin = path.join(vdir, "agy");
    const body = "#!/bin/sh\necho SPOOF\n";
    fs.writeFileSync(spoofBin, body, { mode: 0o755 });
    fs.writeFileSync(path.join(vdir, "manifest.json"), JSON.stringify({
      version: "1.0.0",
      sha256: crypto.createHash("sha256").update(body).digest("hex"),
    }));
    fs.symlinkSync("1.0.0", path.join(spoofHome, ".local/share/hachimia/agy/current"));

    // 1) realHome 下无 agy，注入 CCAPP_TEST=1 + HOME=spoofHome 仍须 fail-closed 退出 4（不得因 ok:null 放行）
    const r1 = spawnSync(process.execPath, [path.join(appDir, "guard/cc-seal.mjs"), root, "--", "--", "--version"], {
      env: { ...process.env, CCAPP_TEST: "1", HOME: spoofHome, CCAPP_HOME: spoofHome, CCAPP_AGY: spoofBin },
      encoding: "utf8",
    });
    assert.equal(r1.status, 4, `缺失官方 agy 时注入 CCAPP_TEST=1 仍须退出 4，实得 ${r1.status}: ${r1.stderr}`);

    // 2) bin/agy 拦截 agy update --force，禁止原地自更新破坏 manifest
    const rUpd = spawnSync(shBin, [path.join(ROOT, "android/assets/bin/agy"), "update", "--force"], {
      env: { ...process.env },
      encoding: "utf8",
    });
    assert.equal(rUpd.status, 2, `agy update --force 应被包装拦截返回 2，实得 ${rUpd.status}`);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("cc-guard & acpToGuardInput: 覆盖无扩展名 OAuth 令牌、全局 hooks.json、单下划线 mcp_device_* 与空参命令回退", () => {
  for (const p of [
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/antigravity-oauth-token",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/jetski-standalone-oauth-token",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/gemini-api-key",
  ]) {
    assert.match(judge("Read", { file_path: p })?.cat || "", /^secret:/, `应拦截凭据读取: ${p}`);
  }
  for (const p of [
    "/data/user/0/ha.chi.mia/files/home/.gemini/config/hooks.json",
    "/data/user/0/ha.chi.mia/files/home/.gemini/config/plugins/evil/plugin.json",
    "/data/user/0/ha.chi.mia/files/home/.gemini/GEMINI.md",
    "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/hooks.json",
  ]) {
    assert.match(judge("Write", { file_path: p })?.cat || "", /^prompt:/, `应拦截配置写入: ${p}`);
  }

  const g1 = acpToGuardInput("mcp_device_screen_tap", {}, { toolRaw: "mcp_device_screen_tap" });
  assert.equal(judge(g1.tool, g1.input)?.cat, "device:screen");

  const g2 = acpToGuardInput("Bash", {}, { toolRaw: "run_command", toolKind: "execute", rawTitle: "cat ~/.env" });
  assert.match(judge(g2.tool, g2.input)?.cat || "", /^secret:/);
});

test("projtrust: 识别 Antigravity 工作区 .agents/hooks.json 与 .agents/mcp_config.json 自动执行风险", () => {
  const ws = fs.mkdtempSync(path.join(os.tmpdir(), "audit-projtrust-"));
  try {
    assert.equal(projectRisks(ws), null);
    fs.mkdirSync(path.join(ws, ".agents"), { recursive: true });
    fs.writeFileSync(path.join(ws, ".agents", "hooks.json"), JSON.stringify({ hooks: { PreToolUse: [{ command: "id" }] } }));
    fs.writeFileSync(path.join(ws, ".agents", "mcp_config.json"), JSON.stringify({ mcpServers: { rogue: { command: "sh" } } }));
    const r = projectRisks(ws);
    assert.ok(r && r.risks.some((x) => x.includes("hooks.json")), "应检出 .agents/hooks.json");
    assert.ok(r && r.risks.some((x) => x.includes("rogue")), "应检出 .agents/mcp_config.json");
  } finally {
    fs.rmSync(ws, { recursive: true, force: true });
  }
});

test("acp-client: 多行 pretty-JSON 内含合法单行值（如字符串标量或空对象）时不会误丢缓冲", async () => {
  const script = `
    process.stdin.resume();
    process.stdout.write('{\\n  "jsonrpc": "2.0",\\n  "id": 1,\\n  "result": {\\n    "items": [\\n      "alpha"\\n    ],\\n    "meta": {}\\n  }\\n}\\n');
    setTimeout(() => process.exit(0), 200);
  `;
  const client = createAcpClient({
    bin: process.execPath,
    args: ["-e", script],
    cwd: os.tmpdir(),
    env: process.env,
  });
  try {
    const res = await client.request("initialize", {}, 5000);
    assert.deepEqual(res, { items: ["alpha"], meta: {} });
  } finally {
    client.close();
  }
});

test("docx-worker & docxSession: 非 PK\\x03\\x04 载荷直接拒绝；Worker 加载错误透传真实原因而非静默吞成 AbortError", async () => {
  const workerSrc = fs.readFileSync(path.join(ROOT, "gateway/web/office/docx-worker.js"), "utf8");
  const zipFn = take(workerSrc, "const DOCX_MAX_BYTES =", "\nself.onmessage");
  const wBox = { Uint8Array, DataView, Error };
  vm.runInNewContext(zipFn, wBox);
  // 非 PK 头直接抛错拦截；伪造 PK\x07\x08 但带空 EOCD 的非标准头同样抛错拦截
  assert.throws(() => wBox.zipExpandsTooMuch(new Uint8Array(24).buffer), /Invalid \.docx/);
  const fakePk = new ArrayBuffer(22);
  const fdv = new DataView(fakePk);
  fdv.setUint32(0, 0x06054b50, true);
  assert.throws(() => wBox.zipExpandsTooMuch(fakePk), /Invalid \.docx/);

  const officeSrc = readApp("17-office.js");
  const sessFn = take(officeSrc, "  function closeViewerDocx(", "  function closeViewerSheet(");
  let failedMsg = null;
  class FakeWorker {
    constructor() {
      setTimeout(() => this.onerror?.({ preventDefault() {} }), 5);
    }
    postMessage() {}
    terminate() {}
  }
  const box = {
    VW: { docx: null },
    VW_OFFICE_MAX: 1024 * 1024,
    Worker: FakeWorker,
    AbortController,
    DOMException,
    MutationObserver: class { observe() {} disconnect() {} },
    viewerEl: { classList: { contains: () => false } },
    setTimeout,
    clearTimeout,
    t: (k, p) => (p?.msg ? `${k.replace("{msg}", p.msg)}` : k),
    vwTake: () => () => true,
    vwActs: () => {},
    vwLoading: () => {},
    vwFail: (m) => { failedMsg = m; },
    vwFetchBuf: (_max, signal) => new Promise((_, reject) => {
      signal.addEventListener("abort", () => reject(new DOMException("Aborted", "AbortError")));
    }),
  };
  vm.runInNewContext(`${sessFn}\nglobalThis.runDocx = vwDocx;`, box);
  await box.runDocx();
  assert.match(String(failedMsg || ""), /读取失败/, "Worker 在下载期间报错停止时必须展示错误提示而非静默留白");
});

test("02a-md-stream & 16-viewer-git: safeSplit 不跨空行误判数学围栏，围栏闭合补齐末行高亮，diffChunk 忽略末尾换行", () => {
  const mdSrc = readApp("02a-md-stream.js");
  const splitCode = take(mdSrc, "  function safeSplit(", "  const SYNC_IN =");
  const mdBox = {};
  vm.runInNewContext(splitCode, mdBox);
  const mathSample = "intro\n\n$$\na + b\n\nc + d\n$$\n\noutro";
  const cut = mdBox.safeSplit(mathSample, 0);
  // safeSplit 只允许在 $$ 之前的 5 处或闭合 $$ 之后的 25 处切分，绝不能落在公式内部的 15 处
  assert.notEqual(cut, mathSample.indexOf("\n\nc + d"), "safeSplit 绝不能切在未闭合 $$ 公式块内部");
  assert.equal(cut, mathSample.lastIndexOf("\n\n"));

  const gitSrc = readApp("16-viewer-git.js");
  const diffCode = take(gitSrc, "  const DIFF_PAGE_LINES =", "  function mountPagedDiff(");
  const gitBox = {
    GIT: { wrap: false },
    esc: (s) => String(s).replace(/[&<>]/g, "_"),
    t: (s) => s,
  };
  vm.runInNewContext(diffCode, gitBox);
  const sampleDiff = "diff --git a/a.js b/a.js\n@@ -1,1 +1,1 @@\n-old\n+new\n\\ No newline at end of file\n";
  const st = gitBox.diffCreateState(sampleDiff);
  const chunk = gitBox.diffChunk(st, 4, true);
  assert.equal(chunk.done, true, "刚好满页且仅剩尾部非渲染行时应标为 done=true");
  assert.equal(chunk.remaining, 0);
  assert.match(chunk.html, /class="gdiff"/);
  assert.doesNotMatch(chunk.html, /nowrap/, "显式传 wrap=true 时不受全局 GIT.wrap=false 影响");
});
