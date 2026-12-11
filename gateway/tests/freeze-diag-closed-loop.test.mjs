// freezeLog 诊断接口后端清洗与落盘回归测试
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { Readable } from "node:stream";

async function callRouteUi(routeUi, bodyStr) {
  const req = Readable.from([Buffer.from(bodyStr)]);
  req.method = "POST";
  let status = 0, body = "";
  const res = {
    writeHead(s) { status = s; },
    end(b) { body = String(b || ""); },
  };
  await routeUi(req, res, new URL("http://127.0.0.1/api/freeze"), "/api/freeze");
  return { status, body: body ? JSON.parse(body) : null };
}

test("uistore.mjs：sanitizeFreezeEntry 严格白名单清洗并剥离敏感字段与控制字符", async () => {
  const { sanitizeFreezeEntry } = await import("../gw/uistore.mjs");
  const clean = sanitizeFreezeEntry({
    at: "2026-12-04T06:00:00.000Z",
    why: "cold_blank",
    title: "绝密会话标题",
    sessionId: "sid-secret-123",
    text: "用户的消息正文",
    token: "sk-ant-secret",
    touch: ["12 touchstart chat\nFAKE LOG LINE", "20 touchend chat\r\t"],
    diag: {
      reason: "no_visible_msg",
      vw: 412.6,
      vh: 915.2,
      dpr: 2.625,
      chatH: 720,
      histOp: 0.02,
      histVis: "hidden",
      uaVer: "Chrome/134.0.6998.135",
      secretPath: "/data/user/0/ha.chi.mia/.claude.json",
      badVis: "none",
    },
  });
  assert.equal(clean.at, "2026-12-04T06:00:00.000Z");
  assert.equal(clean.why, "cold_blank");
  assert.equal("title" in clean, false);
  assert.equal("sessionId" in clean, false);
  assert.equal("text" in clean, false);
  assert.equal("token" in clean, false);
  assert.equal(clean.touch[0].includes("\n"), false);
  assert.equal(clean.touch[1].includes("\r"), false);
  assert.equal(clean.diag.reason, "no_visible_msg");
  assert.equal(clean.diag.vw, 413);
  assert.equal(clean.diag.dpr, 2.6);
  assert.equal(clean.diag.histVis, "hidden");
  assert.equal(clean.diag.uaVer, "Chrome/134.0.6998.135");
  assert.equal("secretPath" in clean.diag, false);

  const bad = sanitizeFreezeEntry({
    at: "not-iso",
    why: "injected_reason",
    diag: { reason: "evil", uaVer: "Mozilla/5.0 (Evil)", histVis: "evil" },
  });
  assert.equal(bad.why, "unknown");
  assert.equal(bad.diag, undefined);
});

test("uistore.mjs：POST /api/freeze 单条落盘与批量 entries 去重合并、上限截断", async () => {
  const { routeUi, FREEZE_FILE, readFreezeLog } = await import("../gw/uistore.mjs");
  fs.rmSync(FREEZE_FILE, { force: true });

  // 1) 单条上报落盘
  const r1 = await callRouteUi(routeUi, JSON.stringify({
    at: "2026-12-04T06:01:00.000Z",
    why: "manual",
    touch: ["10 touchstart title-block"],
    secretLeak: "should-drop",
  }));
  assert.equal(r1.status, 200);
  assert.deepEqual(r1.body, { ok: true });
  assert.equal(fs.existsSync(FREEZE_FILE), true);
  const rawDisk = fs.readFileSync(FREEZE_FILE, "utf8");
  assert.equal(rawDisk.includes("should-drop"), false);

  // 2) 批量同步去重（同 at + why 保留带 diag 的更完整版本）+ 超 10 条截留最新
  const batch = [
    {
      at: "2026-12-04T06:01:00.000Z",
      why: "manual",
      touch: ["10 touchstart title-block", "20 touchend title-block"],
      diag: { reason: "no_visible_msg", chatH: 600, visCount: 0 },
    },
  ];
  for (let i = 2; i <= 13; i++) {
    batch.push({
      at: `2026-12-04T06:${String(i).padStart(2, "0")}:00.000Z`,
      why: i % 2 === 0 ? "auto" : "cold_blank_healed",
      touch: [`${i} scroll chat`],
    });
  }
  const r2 = await callRouteUi(routeUi, JSON.stringify({ entries: batch }));
  assert.equal(r2.status, 200);
  assert.equal(r2.body.ok, true);
  assert.equal(r2.body.count, 10);

  const saved = readFreezeLog();
  assert.equal(saved.length, 10);
  assert.equal(saved[0].at, "2026-12-04T06:04:00.000Z");
  assert.equal(saved[9].at, "2026-12-04T06:13:00.000Z");

  // 3) 非对象请求体照常 400
  const rBad = await callRouteUi(routeUi, "[]");
  assert.equal(rBad.status, 400);
});
