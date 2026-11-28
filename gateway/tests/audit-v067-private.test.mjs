// 11-05 安全审查的回归：这些路径都是「同 uid 可写的配置/安装目录」，不能把网关带崩或把密钥交出去。
import "../gw/config.mjs";
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { CFG } from "../gw/config.mjs";
import { readHeadFile, readSmallFile } from "../gw/saferead.mjs";
import { sealPrepare } from "../gw/seal.mjs";
import { sealArgv, _setSealed } from "../gw/edition.mjs";

test("readSmallFile：FIFO 立即返回 null，不会阻塞事件循环", () => {
  const f = path.join(CFG.home, "fifo-probe");
  try { fs.rmSync(f, { force: true }); } catch {}
  try { execFileSync("mkfifo", [f]); } catch { return; }   // 平台没有 mkfifo 就跳过
  const t = Date.now();
  assert.equal(readSmallFile(f, 1024), null);
  assert.ok(Date.now() - t < 1000);
  fs.rmSync(f, { force: true });
});

test("readHeadFile：大文件返回前 max 字节，不因超限整份读不到", () => {
  const f = path.join(CFG.home, "head-probe");
  fs.writeFileSync(f, "x".repeat(5000) + "TAIL");
  assert.equal((readHeadFile(f, 4000) || "").length, 4000);
  fs.rmSync(f, { force: true });
});

test("封口的 @ 导入不展开凭据文件", () => {
  _setSealed(true);
  const cwd = path.join(CFG.home, "workspace", "proj");
  fs.mkdirSync(cwd, { recursive: true });
  const secret = "sk-SECRET-PRIVATE-067";
  fs.writeFileSync(path.join(CFG.home, "ccapp-providers.json"), JSON.stringify({ providers: [{ apiKey: secret }] }));
  fs.writeFileSync(path.join(cwd, "CLAUDE.md"), "@~/ccapp-providers.json\n");
  try {
    const prep = sealPrepare({ cwd, runId: "test-private" });
    const i = prep.args.indexOf("--append-system-prompt-file");
    assert.ok(i >= 0, "说明文件应该被回填");
    const text = fs.readFileSync(prep.args[i + 1], "utf8");
    assert.equal(text.includes(secret), false, "凭据不能进系统提示");
  } finally {
    fs.rmSync(path.join(cwd, "CLAUDE.md"), { force: true });
    fs.rmSync(path.join(CFG.home, "ccapp-providers.json"), { force: true });
    _setSealed(false);   // 开发版默认不封口
  }
});

test("封口：CLAUDE.md 是软链时不读它指向的凭据", () => {
  _setSealed(true);
  const cwd = path.join(CFG.home, "workspace", "symlink-proj");
  fs.mkdirSync(cwd, { recursive: true });
  const secret = "sk-SYMLINK-SECRET-067";
  const target = path.join(CFG.home, "provider-secret.md");
  fs.writeFileSync(target, secret);
  try { fs.unlinkSync(path.join(cwd, "CLAUDE.md")); } catch {}
  fs.symlinkSync(target, path.join(cwd, "CLAUDE.md"));
  try {
    const prep = sealPrepare({ cwd, runId: "test-symlink" });
    const i = prep.args.indexOf("--append-system-prompt-file");
    if (i >= 0) assert.equal(fs.readFileSync(prep.args[i + 1], "utf8").includes(secret), false);
  } finally {
    fs.rmSync(path.join(cwd, "CLAUDE.md"), { force: true });
    fs.rmSync(target, { force: true });
    _setSealed(false);
  }
});

test("终端封口：-p mcp、-- 都不能让封口旗标失效", () => {
  _setSealed(true);
  try {
  const a = sealArgv(["-p", "mcp"]);
  assert.ok(a.includes("--setting-sources"));
  const b = sealArgv(["-p", "--", "hello"]);
  assert.ok(b.indexOf("--setting-sources") < b.indexOf("--"));
  const c = sealArgv(["--", "mcp"]);
  assert.ok(c.indexOf("--setting-sources") < c.indexOf("--"));
  // --opt=value 也要识别成管理命令
  assert.deepEqual(sealArgv(["--settings={}", "mcp", "list"]), ["--settings={}", "mcp", "list"]);
  } finally { _setSealed(false); }
});
