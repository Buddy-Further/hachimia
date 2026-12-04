// cc.freezeLog 接入诊断 zip + #9 冷启动渲染后 1.5s 轻量自检闭环回归测试
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const WEB = path.join(HERE, "..", "web", "app");
const src19 = fs.readFileSync(path.join(WEB, "19-boot.js"), "utf8");
const src04 = fs.readFileSync(path.join(WEB, "04-session-flow.js"), "utf8");
const src08 = fs.readFileSync(path.join(WEB, "08-extensions.js"), "utf8");

function cut(src, from, to) {
  const a = src.indexOf(from);
  const b = src.indexOf(to, a);
  assert.ok(a >= 0 && b > a, `切片边界不存在：${from} -> ${to}`);
  return src.slice(a, b);
}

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

test("19-boot.js：inspectChatBlank 精准识别 7 类空白异常且正常场景不误报", () => {
  const box = {};
  vm.runInNewContext(
    cut(src19, "  function inspectChatBlank(m) {", "  function measureChatBlank(") + "\nglobalThis.inspectChatBlank = inspectChatBlank;",
    box
  );
  const okBase = {
    expectedMsgs: 12,
    msgCount: 12,
    hasLoading: false,
    vw: 412,
    vh: 860,
    chatH: 680,
    chatScrollH: 5200,
    chatTop: 4520,
    histH: 5200,
    histScrollH: 5200,
    liveScrollH: 0,
    chatVis: "visible",
    histVis: "visible",
    chatOp: 1,
    histOp: 1,
    visCount: 1,
  };
  assert.deepEqual({ ...box.inspectChatBlank(okBase) }, { abnormal: false, reason: "" });
  assert.deepEqual({ ...box.inspectChatBlank({ ...okBase, expectedMsgs: 0, msgCount: 0, visCount: 0 }) }, { abnormal: false, reason: "" });
  assert.deepEqual({ ...box.inspectChatBlank({ ...okBase, vh: 180, chatH: 20 }) }, { abnormal: false, reason: "" });
  assert.deepEqual({ ...box.inspectChatBlank({ ...okBase, vh: 0, chatH: 0 }) }, { abnormal: false, reason: "" });

  assert.equal(box.inspectChatBlank({ ...okBase, msgCount: 0 }).reason, "empty_dom");
  assert.equal(box.inspectChatBlank({ ...okBase, hasLoading: true }).reason, "stuck_loading");
  assert.equal(box.inspectChatBlank({ ...okBase, chatH: 12 }).reason, "chat_collapsed");
  assert.equal(box.inspectChatBlank({ ...okBase, histH: 0, histScrollH: 0, liveScrollH: 0 }).reason, "hist_collapsed");
  assert.equal(box.inspectChatBlank({ ...okBase, histOp: 0 }).reason, "invisible_layer");
  assert.equal(box.inspectChatBlank({ ...okBase, chatVis: "hidden" }).reason, "invisible_layer");
  assert.equal(box.inspectChatBlank({ ...okBase, chatTop: -40 }).reason, "scroll_oob");
  assert.equal(box.inspectChatBlank({ ...okBase, chatTop: 5300 }).reason, "scroll_oob");
  assert.equal(box.inspectChatBlank({ ...okBase, visCount: 0 }).reason, "no_visible_msg");
});

test("19-boot.js：scheduleColdBlankCheck 先本地自愈，再按防循环冷却自动恢复或降级提示", () => {
  function runCase({ secondMetrics, hasBridge = true, tried = false, lastUnfrozeAt = 0 }) {
    const timers = [];
    const logs = [];
    const unfroze = [];
    const toasts = [];
    let moCancelled = 0, scrolled = 0;
    const ss = new Map();
    if (tried) ss.set("cc.coldBlankTried", "1");
    if (lastUnfrozeAt) ss.set("cc.unfrozeAt", String(lastUnfrozeAt));
    let callIdx = 0;
    const broken = {
      expectedMsgs: 8, msgCount: 8, hasLoading: false, vw: 412, vh: 860,
      chatH: 680, chatScrollH: 4000, chatTop: 3320, histH: 4000, histScrollH: 4000, liveScrollH: 0,
      chatVis: "visible", histVis: "visible", chatOp: 1, histOp: 0, visCount: 1,
    };
    const box = {
      FZ_AT_KEY: "cc.unfrozeAt",
      FZ_BLANK_TRIED_KEY: "cc.coldBlankTried",
      view: { gen: 3, sessionId: "s1", histOk: true, loading: false },
      curPage: null,
      document: { hidden: false, documentElement: { classList: { contains: () => false } } },
      $: () => ({ classList: { contains: () => true } }),
      histEl: { style: { opacity: "0", transform: "translateY(8px)" } },
      MO: { cancel: () => { moCancelled++; } },
      scrollDown: () => { scrolled++; },
      measureChatBlank: () => (++callIdx === 1 ? broken : secondMetrics),
      recordFreezeLog: (why, diag) => logs.push({ why, diag }),
      toastAct: (msg, act, fn) => toasts.push({ msg, act, fn }),
      t: (s) => s,
      Date,
      sessionStorage: {
        getItem: (k) => (ss.has(k) ? ss.get(k) : null),
        setItem: (k, v) => ss.set(k, String(v)),
      },
      window: {
        CCApp: hasBridge ? { unfreeze: () => {} } : null,
        __ccUnfreeze: (why, diag) => unfroze.push({ why, diag }),
      },
      setTimeout: (fn, ms) => { timers.push({ fn, ms }); return timers.length; },
    };
    const code =
      cut(src19, "  function inspectChatBlank(m) {", "  function measureChatBlank(") + "\n" +
      cut(src19, "  let coldBlankArmed = true;", "  // ── 滚动冻结脱困") + "\n" +
      "globalThis.scheduleColdBlankCheck = scheduleColdBlankCheck;";
    vm.runInNewContext(code, box);

    box.scheduleColdBlankCheck(3, 8);
    // 第二次调用应被 coldBlankArmed 拦截
    box.scheduleColdBlankCheck(3, 8);
    assert.equal(timers.length, 1);
    assert.equal(timers[0].ms, 1500);
    timers[0].fn();
    assert.equal(moCancelled, 1);
    assert.equal(scrolled, 1);
    assert.equal(box.histEl.style.opacity, "");
    assert.equal(timers.length, 2);
    assert.equal(timers[1].ms, 300);
    timers[1].fn();
    return { logs, unfroze, toasts, ss };
  }

  // 1) 本地自愈成功：只静默记 cold_blank_healed，不跳页不弹提示
  const healed = runCase({
    secondMetrics: {
      expectedMsgs: 8, msgCount: 8, hasLoading: false, vw: 412, vh: 860,
      chatH: 680, chatScrollH: 4000, chatTop: 3320, histH: 4000, histScrollH: 4000, liveScrollH: 0,
      chatVis: "visible", histVis: "visible", chatOp: 1, histOp: 1, visCount: 1,
    },
  });
  assert.equal(healed.logs.length, 1);
  assert.equal(healed.logs[0].why, "cold_blank_healed");
  assert.equal(healed.logs[0].diag.reason, "invisible_layer");
  assert.equal(healed.unfroze.length, 0);
  assert.equal(healed.toasts.length, 0);

  // 2) 复检仍异常 + 首次冷启动 + 冷却外：自动触发一次 cold_blank 并记 cc.coldBlankTried
  const stillBad = {
    expectedMsgs: 8, msgCount: 8, hasLoading: false, vw: 412, vh: 860,
    chatH: 680, chatScrollH: 4000, chatTop: 3320, histH: 4000, histScrollH: 4000, liveScrollH: 0,
    chatVis: "visible", histVis: "visible", chatOp: 1, histOp: 1, visCount: 0,
  };
  const autoRec = runCase({ secondMetrics: stillBad, hasBridge: true, tried: false, lastUnfrozeAt: 0 });
  assert.equal(autoRec.unfroze.length, 1);
  assert.equal(autoRec.unfroze[0].why, "cold_blank");
  assert.equal(autoRec.unfroze[0].diag.reason, "no_visible_msg");
  assert.equal(autoRec.ss.get("cc.coldBlankTried"), "1");
  assert.equal(autoRec.toasts.length, 0);

  // 3) 已经自动恢复过一次仍然异常：禁止循环跳页，改记 cold_blank_prompt 并弹 toastAct
  const fallback = runCase({ secondMetrics: stillBad, hasBridge: true, tried: true, lastUnfrozeAt: 0 });
  assert.equal(fallback.unfroze.length, 0);
  assert.equal(fallback.logs.length, 1);
  assert.equal(fallback.logs[0].why, "cold_blank_prompt");
  assert.equal(fallback.toasts.length, 1);
  assert.equal(fallback.toasts[0].msg, "消息区显示异常");
  assert.equal(fallback.toasts[0].act, "立即恢复");
  fallback.toasts[0].fn();
  assert.equal(fallback.unfroze.length, 1);

  // 4) 60s 冷却期内同样不自动跳页
  const cooled = runCase({ secondMetrics: stillBad, hasBridge: true, tried: false, lastUnfrozeAt: Date.now() - 10_000 });
  assert.equal(cooled.unfroze.length, 0);
  assert.equal(cooled.toasts.length, 1);
});

test("前端接线：打包诊断前同步 freezeLog，冷启动首屏挂 1.5s 自检", () => {
  const shareBlock = cut(src08, '$("btn-share-logs").addEventListener("click",', '// 恢复初始设置');
  assert.match(shareBlock, /await syncFreezeLog\(\)/);
  assert.ok(shareBlock.indexOf("syncFreezeLog()") < shareBlock.indexOf('/api/app/share_logs'),
    "必须先同步 freezeLog 再调用 /api/app/share_logs");
  assert.match(src04, /scheduleColdBlankCheck\(gen, expectedMsgs\)/);
  assert.match(src19, /syncFreezeLog\(\)\.catch\(\(\) => \{\}\)/);
});
