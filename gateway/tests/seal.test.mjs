// 发行版封口：环境变量收口（gw/edition.mjs）与记忆目录软链 / 超大文件检查（gw/seal.mjs）
import "../gw/config.mjs";
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { CFG } from "../gw/config.mjs";
import { _setSealed, sealEnv } from "../gw/edition.mjs";
import { memoryDir, scanMemory, sealMemoryCheck } from "../gw/seal.mjs";

const H = (rel) => path.join(CFG.home, rel);
const put = (abs, s) => { fs.mkdirSync(path.dirname(abs), { recursive: true }); fs.writeFileSync(abs, s); };
const W = () => path.join(CFG.home, "sealproj");
function fresh() {
  for (const r of [".claude", ".claude.json", ".cache/ccapp-seal", "sealproj"]) fs.rmSync(H(r), { recursive: true, force: true });
  fs.mkdirSync(W(), { recursive: true });
  _setSealed(true);
}

test("sealEnv：能让外部另找配置 / 记忆的变量清掉", () => {
  const e = { PATH: "/bin", CLAUDE_CONFIG_DIR: "/evil", CLAUDE_CODE_ADDITIONAL_DIRECTORIES_CLAUDE_MD: "1", CLAUDE_COWORK_MEMORY_PATH_OVERRIDE: "/x", CLAUDE_CODE_DISABLE_AUTO_MEMORY: "1" };
  _setSealed(true); sealEnv(e);
  assert.deepEqual(e, { PATH: "/bin" });
});

test("记忆目录：软链的记忆文件不读，拦下时记成 symlink 而不是 toolarge", () => {
  fresh();
  const dir = memoryDir(W());
  fs.mkdirSync(dir, { recursive: true });
  put(H("secret.md"), "机密内容");
  fs.symlinkSync(H("secret.md"), path.join(dir, "leak.md"));
  const res = sealMemoryCheck(W());
  assert.ok(res && res.found.length === 1);
  assert.equal(res.found[0].hits[0].cat, "symlink");
  assert.deepEqual(res.skipped, []);
  fs.rmSync(H("secret.md"), { force: true });
});

test("超大记忆文件：跳过+提示，改名移出，不整轮拦", () => {
  fresh();
  const dir = memoryDir(W());
  const big = path.join(dir, "huge.md");
  put(big, "x".repeat(1200 * 1024));
  const res = sealMemoryCheck(W());
  assert.ok(res);
  assert.deepEqual(res.found, []);
  assert.ok(res.skipped.includes(big));
  assert.equal(fs.existsSync(big), false);
  assert.equal(fs.existsSync(big + ".ccapp-skip"), true);
  assert.deepEqual(scanMemory(dir).found, []);
});
