// 审计 12-04 · Component 2：uistore 冻屏日志清洗与落盘回归（P3-3）
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const srcUi = fs.readFileSync(path.join(HERE, "..", "gw", "uistore.mjs"), "utf8");

test("P3-3：uistore 保留布尔 hasLoading / ime，拒绝数值槽里的布尔/数组，未知 why 记「未知」", async () => {
  const { sanitizeFreezeEntry, routeUi, readFreezeLog, FREEZE_FILE } = await import("../gw/uistore.mjs");
  const e = sanitizeFreezeEntry({ at: "2026-12-04T06:00:00.000Z", why: "cold_blank", diag: { reason: "stuck_loading", hasLoading: true, ime: false } });
  assert.equal(e.diag.hasLoading, true);
  assert.equal(e.diag.ime, false);
  const bad = sanitizeFreezeEntry({
    why: "cold_blank",
    diag: { reason: "stuck_loading", hasLoading: "yes", ime: 1, vw: false, vh: true, dpr: true, chatOp: [], histOp: false },
  });
  assert.equal("hasLoading" in bad.diag, false);
  assert.equal("ime" in bad.diag, false);
  assert.equal("vw" in bad.diag, false, "vw: false 不得被 Number(false) 强转为 0");
  assert.equal("vh" in bad.diag, false, "vh: true 不得被 Number(true) 强转为 1");
  assert.equal("dpr" in bad.diag, false, "dpr: true 不得被 Number(true) 强转为 1");
  assert.equal("chatOp" in bad.diag, false, "chatOp: [] 不得被 Number([]) 强转为 0");
  assert.equal("histOp" in bad.diag, false, "histOp: false 不得被 Number(false) 强转为 0");

  // 进程内调用 routeUi + readFreezeLog 验证落盘 why 为 "unknown"
  fs.rmSync(FREEZE_FILE, { force: true });
  const req = Readable.from([Buffer.from(JSON.stringify({ at: "2026-12-04T07:00:00.000Z", why: "unknown_x", diag: { vw: false, chatOp: [] } }))]);
  req.method = "POST";
  let status = 0;
  await routeUi(req, { writeHead(s) { status = s; }, end() {} }, new URL("http://127.0.0.1/api/freeze"), "/api/freeze");
  assert.equal(status, 200);
  const saved = readFreezeLog();
  assert.equal(saved.length, 1);
  assert.equal(saved[0].why, "unknown");
  assert.equal(saved[0].diag, undefined);

  // 开启 LIVE 日志的子进程中调用 routeUi，核对实际日志写出「（未知）」而不是「（手动）」
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "c2-uistore-log-"));
  const logFile = path.join(tmpDir, "gateway.log");
  try {
    const childEnv = { ...process.env, CCAPP_TEST: "0", CCAPP_HOME: tmpDir, HOME: tmpDir, CCAPP_LOG: logFile };
    delete childEnv.NODE_TEST_CONTEXT;
    const uiUrl = new URL("../gw/uistore.mjs", import.meta.url).href;
    const script = `
      import { Readable } from "node:stream";
      import { routeUi, readFreezeLog } from ${JSON.stringify(uiUrl)};
      const req = Readable.from([Buffer.from(JSON.stringify({ at: "2026-12-04T07:00:00.000Z", why: "unknown_x" }))]);
      req.method = "POST";
      let st = 0;
      await routeUi(req, { writeHead(s) { st = s; }, end() {} }, new URL("http://127.0.0.1/api/freeze"), "/api/freeze");
      if (st !== 200) throw new Error("bad status " + st);
      if (readFreezeLog()[0]?.why !== "unknown") throw new Error("bad freeze log why");
    `;
    execFileSync(process.execPath, ["--input-type=module", "-e", script], { env: childEnv, stdio: "pipe" });
    const logText = fs.readFileSync(logFile, "utf8");
    assert.match(logText, /滚动冻结脱困（未知）/);
    assert.doesNotMatch(logText, /滚动冻结脱困（手动）/);
    assert.match(srcUi, /FREEZE_WHY_LABEL\[entry\?\.why\] \|\| "未知"/);
    assert.doesNotMatch(srcUi, /FREEZE_WHY_LABEL\[entry\?\.why\] \|\| "手动"/);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
    fs.rmSync(FREEZE_FILE, { force: true });
  }
});
