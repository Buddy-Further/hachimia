import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { EventEmitter } from "node:events";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

import { CFG, PATHS } from "../gw/config.mjs";
import { _setSealed, sealed } from "../gw/edition.mjs";
import { BOOT, onPublish, publish, routeBus } from "../gw/bus.mjs";
import { EMPTY_SHA, TOKEN, BOOT as ACC_BOOT, sigOk } from "../gw/access.mjs";
import { RUNS } from "../gw/runs.mjs";
import { runEmit } from "../gw/queue.mjs";
import { routeSessions } from "../gw/sessions.mjs";
import { routeBookmarks } from "../gw/bookmarks.mjs";
import { routeSessModel } from "../gw/sessmodel.mjs";
import {
  _resetNativeForTest,
  buildNativeSessionPage,
  canHotReloadWorkspace,
  getSchemaEpoch,
  highlightCode,
  loadUiBlocksSandbox,
  maybeHotReload,
  parseImageDimsFromBuf,
  routeNative,
} from "../gw/native.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const FIX_DIR = path.join(HERE, "fixtures", "native-blocks");
const UI_BLOCKS_SRC = fs.readFileSync(path.join(HERE, "..", "gw", "ui-blocks.js"), "utf8");

function makeMockRes() {
  const ee = new EventEmitter();
  let status = 200;
  let headers = {};
  const chunks = [];
  return Object.assign(ee, {
    destroyed: false,
    writableEnded: false,
    writableLength: 0,
    socket: { setNoDelay() {} },
    writeHead(code, h = {}) { status = code; headers = h; },
    setHeader(k, v) { headers[k.toLowerCase()] = v; },
    write(chunk) { chunks.push(Buffer.isBuffer(chunk) ? chunk.toString("utf8") : String(chunk)); return true; },
    end(chunk) {
      if (chunk) this.write(chunk);
      this.writableEnded = true;
      ee.emit("close");
    },
    destroy() { this.destroyed = true; ee.emit("close"); },
    get statusCode() { return status; },
    get headers() { return headers; },
    get text() { return chunks.join(""); },
    json() { return JSON.parse(chunks.join("")); },
    sseEvents() {
      const evs = [];
      for (const frame of chunks.join("").split("\n\n")) {
        const lines = frame.split("\n");
        let id = null, data = null;
        for (const l of lines) {
          if (l.startsWith("id: ")) id = l.slice(4);
          else if (l.startsWith("data: ")) data = l.slice(6);
        }
        if (data) {
          try { evs.push({ id, ev: JSON.parse(data) }); } catch {}
        }
      }
      return evs;
    },
  });
}

function makeMockReq(method, urlPath, { headers = {}, body = null } = {}) {
  const raw = body == null ? "" : (typeof body === "string" ? body : JSON.stringify(body));
  const req = Readable.from(raw ? [Buffer.from(raw, "utf8")] : []);
  req.method = method;
  req.url = urlPath;
  req.headers = Object.fromEntries(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), v]));
  return req;
}

const plain = (v) => JSON.parse(JSON.stringify(v));

// ── 1. 双向黄金快照契约（13 份全覆盖） ────────────────────────────────
test("黄金快照 01~13：ui-blocks.js 沙箱输出与全部黄金契约严格一致", () => {
  const files = fs.readdirSync(FIX_DIR).filter((f) => f.endsWith(".json")).sort();
  assert.ok(files.length >= 13, `期望至少 13 份黄金样本，实际 ${files.length}`);
  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });

  for (const name of files) {
    const fix = JSON.parse(fs.readFileSync(path.join(FIX_DIR, name), "utf8"));
    const fixOpts = fix.options || {};
    if (fix.kind === "markdown") {
      const got = mod.parseMarkdownBlocks(fix.input.text, {
        msgId: fix.input.msgId,
        role: fix.input.role,
        streaming: false,
        ...fixOpts,
      });
      assert.deepEqual(plain(got), fix.expectedBlocks, `${name} 块结构与黄金快照不一致`);
    } else if (fix.kind === "items") {
      const conv = mod.itemsToBlocks(fix.items, { pageKey: "p7", ...fixOpts });
      for (const b of conv.blocks) {
        if (b.type === "image" && b.path === "/remote/only/missing.png") b.missing = true;
        if (b.type === "image" && b.path === "/workspace/arch.png") { b.width = 1280; b.height = 720; }
      }
      assert.deepEqual(plain(conv.blocks), fix.expectedBlocks, `${name} itemsToBlocks 输出不一致`);
    } else if (fix.kind === "stream_equivalence") {
      const st = mod.createLiveTurnState(fix.runId, fix.sessionId, 1, fixOpts);
      const patches = [];
      let doc = { schemaEpoch: 1, blocks: [] };
      for (const ev of fix.events) {
        for (const p of mod.reduceLiveEvent(st, ev)) {
          patches.push(p);
          doc = mod.applyNativePatch(doc, p);
        }
      }
      assert.deepEqual(plain(patches), fix.expectedPatches, `${name} 增量原语序列漂移`);
      assert.deepEqual(plain(doc.blocks), fix.expectedBlocks, `${name} 归约结果与黄金块列表不一致`);
      // 若带 fullMarkdown，额外验证流式归约与单次全量解析完全等价
      if (fix.fullMarkdown) {
        const stFull = mod.createLiveTurnState(fix.runId, fix.sessionId, 1, fixOpts);
        let fullDoc = { schemaEpoch: 1, blocks: [] };
        const fullEvs = [
          fix.events[0],
          { type: "delta", runId: fix.runId, sessionId: fix.sessionId, text: fix.fullMarkdown },
          fix.events[fix.events.length - 1],
        ];
        for (const ev of fullEvs) {
          for (const p of mod.reduceLiveEvent(stFull, ev)) fullDoc = mod.applyNativePatch(fullDoc, p);
        }
        assert.deepEqual(plain(doc.blocks), plain(fullDoc.blocks), `${name} 流式增量归约与全量解析不等价`);
      }
    } else if (fix.kind === "reducer_patches") {
      let doc = { schemaEpoch: fix.initialEpoch, blocks: fix.initialBlocks };
      for (const p of fix.patches) doc = mod.applyNativePatch(doc, p);
      assert.equal(doc.schemaEpoch, fix.expectedEpoch, `${name} schemaEpoch 不符`);
      assert.deepEqual(plain(doc.blocks), fix.expectedBlocks, `${name} 乱序丢弃 / reset_live 结果不符`);
    }
  }
});

// ── 2. vm.runInNewContext(50ms) 无权限沙箱安全锁 ──────────────────────
test("vm.runInNewContext 沙箱拒绝 fs / process / require / eval / Function 并对死循环 50ms 熔断", () => {
  const probe = `
    exports.parseMarkdownBlocks = function() { return []; };
    exports.itemsToBlocks = function() { return { blocks: [], orphanToolResults: {} }; };
    exports.hasProcess = typeof process !== "undefined";
    exports.hasRequire = typeof require !== "undefined";
    exports.hasFs = typeof fs !== "undefined";
    exports.evalBlocked = (function() { try { eval("1+1"); return false; } catch (e) { return true; } })();
    exports.fnBlocked = (function() { try { new Function("return 1")(); return false; } catch (e) { return true; } })();
    exports.escapeBlocked = (function() { try { return !this.constructor.constructor("return process")(); } catch (e) { return true; } })();
  `;
  const mod = loadUiBlocksSandbox(probe);
  assert.equal(mod.hasProcess, false, "沙箱内不得暴露 process");
  assert.equal(mod.hasRequire, false, "沙箱内不得暴露 require");
  assert.equal(mod.hasFs, false, "沙箱内不得暴露 fs");
  assert.equal(mod.evalBlocked, true, "沙箱内禁止 eval");
  assert.equal(mod.fnBlocked, true, "沙箱内禁止 new Function");
  assert.equal(mod.escapeBlocked, true, "沙箱内禁止 constructor.constructor 逃逸");

  const t0 = Date.now();
  assert.throws(() => {
    loadUiBlocksSandbox("while (true) {}", { timeout: 50 });
  }, /timed out/i, "死循环必须在 50ms 内超时熔断");
  assert.ok(Date.now() - t0 < 1500, "超时熔断应迅速返回");
});

// ── 3. 工作区热重载 WITH_DEV_BRIDGE 硬门控与 reset_live 广播 ──────────
test("封包版未开 WITH_DEV_BRIDGE 时即使设 CCAPP_DEV_UIBLOCKS=1 也禁止热重载；开启后 ≥500ms 节流并广播 reset_live", async () => {
  const prevSealed = sealed();
  const prevEnv = process.env.CCAPP_DEV_UIBLOCKS;
  const wsHotFile = path.join(CFG.workspace, "ui-blocks.js");
  try {
    _resetNativeForTest();
    _setSealed(true);
    process.env.CCAPP_DEV_UIBLOCKS = "1";
    fs.writeFileSync(wsHotFile, UI_BLOCKS_SRC + "\n// hot-v1\n");

    assert.equal(canHotReloadWorkspace({ withDevBridge: false }), false, "SEALED=true 且无 WITH_DEV_BRIDGE 时绝不允许热重载");
    const denied = maybeHotReload({ withDevBridge: false, force: true });
    assert.equal(denied.allowed, false);
    assert.equal(denied.reloaded, false);
    assert.equal(getSchemaEpoch(), 1);

    // 挂一条原生 SSE 订阅以验证热重载广播 reset_live
    const sseReq = makeMockReq("GET", "/api/native/events");
    const sseRes = makeMockRes();
    await routeNative(sseReq, sseRes, new URL("http://127.0.0.1/api/native/events"), "/api/native/events");

    const ok1 = maybeHotReload({ withDevBridge: true, force: true });
    assert.equal(ok1.reloaded, true);
    assert.equal(ok1.schemaEpoch, 2);

    // 500ms 节流生效（非 force 立即重调应被节流）
    const throttled = maybeHotReload({ withDevBridge: true, force: false });
    assert.equal(throttled.throttled, true);
    assert.equal(throttled.reloaded, false);

    // 写入损坏脚本时保留旧版本且不抛崩
    fs.writeFileSync(wsHotFile, "syntax error {{{");
    const bad = maybeHotReload({ withDevBridge: true, force: true });
    assert.equal(bad.reloaded, false);
    assert.ok(bad.error);
    assert.equal(getSchemaEpoch(), 2);

    const resetEv = sseRes.sseEvents().find((x) => x.ev.type === "reset_live");
    assert.ok(resetEv, "热重载后应向原生 SSE 广播 reset_live");
    assert.equal(resetEv.ev.schemaEpoch, 2);
    sseRes.destroy();
  } finally {
    fs.rmSync(wsHotFile, { force: true });
    _setSealed(prevSealed);
    if (prevEnv === undefined) delete process.env.CCAPP_DEV_UIBLOCKS;
    else process.env.CCAPP_DEV_UIBLOCKS = prevEnv;
    _resetNativeForTest();
  }
});

// ── 4. vendor/hljs 分档高亮预算（流式 40 行/2KB，定稿 600 行/48KB） ──
test("vendor/hljs 分档预算：流式超 40 行/2KB 跳过高亮，定稿 41~600 行正常高亮，超 600 行跳过", () => {
  const shortJs = "const a = 1;\nfunction foo(x) { return x + a; }";
  assert.ok(highlightCode("js", shortJs, true).length > 0, "流式短代码块应有高亮 token");

  const lines50 = Array.from({ length: 50 }, (_, i) => `const v${i} = ${i};`).join("\n");
  assert.equal(highlightCode("js", lines50, true).length, 0, "流式 > 40 行必须跳过高亮保 60ms 零抖动");
  assert.ok(highlightCode("js", lines50, false).length > 0, "定稿 50 行必须高亮");

  const lines650 = Array.from({ length: 650 }, (_, i) => `const v${i} = ${i};`).join("\n");
  assert.equal(highlightCode("js", lines650, false).length, 0, "定稿 > 600 行必须跳过高亮");
});

// ── 5. 200 KB 单条消息复合游标切片 + 跨页 tool_result + PNG 宽高窥探 ──
test("/api/native/session/:id 支持 200KB 复合游标切片、跨页 tool_result 关联与本地图片头尺寸窥探", async () => {
  const projDir = path.join(PATHS.projects, "test-native-proj");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-big-200k-test";
  const file = path.join(projDir, `${sid}.jsonl`);

  // 造一个 1x1 真实 PNG 用于头尺寸窥探（1280x720）
  const pngFile = path.join(CFG.workspace, "probe-1280x720.png");
  const pngBuf = Buffer.alloc(32);
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(pngBuf, 0);
  pngBuf.writeUInt32BE(1280, 16);
  pngBuf.writeUInt32BE(720, 20);
  fs.writeFileSync(pngFile, pngBuf);
  assert.deepEqual(parseImageDimsFromBuf(pngBuf), { width: 1280, height: 720 });

  // 构造跨页 tool_use + tool_result + 200KB 超长回复 + 本地图片
  const bigParas = Array.from({ length: 180 }, (_, i) => `段落 #${i}：` + "超长回复内容测试".repeat(120)).join("\n\n");
  const lines = [
    JSON.stringify({ type: "user", uuid: "u-1", cwd: CFG.workspace, message: { role: "user", content: "执行命令并画图" } }),
    JSON.stringify({ type: "assistant", uuid: "a-1", message: { role: "assistant", content: [{ type: "tool_use", id: "toolu_x1", name: "run_command", input: { CommandLine: "echo hi" } }] } }),
    JSON.stringify({ type: "user", uuid: "u-tr1", message: { role: "user", content: [{ type: "tool_result", tool_use_id: "toolu_x1", content: "hi from cross page" }] } }),
    JSON.stringify({ type: "assistant", uuid: "a-img", message: { role: "assistant", content: [{ type: "text", text: `看图：\n\n${pngFile}\n\n/definitely/missing/img.png` }] } }),
    JSON.stringify({ type: "assistant", uuid: "a-big", message: { role: "assistant", content: [{ type: "text", text: bigParas }] } }),
  ];
  fs.writeFileSync(file, lines.join("\n") + "\n");

  try {
    // 第 1 页（最新，预算 60 块 -> 切到 a-big 尾部并用复合游标）
    const p1 = await buildNativeSessionPage(file, { id: sid, title: "大图大消息", cwd: CFG.workspace, blockBudget: 60 });
    assert.equal(p1.blocks.length, 60);
    assert.equal(p1.hasMore, true);
    assert.match(p1.cursor, /^\d+:[1-9]\d*$/, `超长消息应返回非零 blockIndex 复合游标，实际 ${p1.cursor}`);

    // 继续按复合游标往前翻直至读完全部块
    const seenIds = new Set(p1.blocks.map((b) => b.blockId));
    let cur = p1.cursor, more = p1.hasMore, guard = 0;
    const allPages = [p1];
    while (more && guard++ < 15) {
      const pn = await buildNativeSessionPage(file, { id: sid, title: "大图大消息", cwd: CFG.workspace, before: cur, blockBudget: 60 });
      for (const b of pn.blocks) {
        assert.equal(seenIds.has(b.blockId), false, `翻页出现重复 blockId: ${b.blockId}`);
        seenIds.add(b.blockId);
      }
      allPages.push(pn);
      cur = pn.cursor;
      more = pn.hasMore;
    }
    assert.equal(more, false, "应翻到文件头");
    const allBlocks = allPages.flatMap((p) => p.blocks);
    const imgOk = allBlocks.find((b) => b.type === "image" && b.path === pngFile);
    assert.ok(imgOk, "应提取出本地 PNG ImageBlock");
    assert.equal(imgOk.width, 1280);
    assert.equal(imgOk.height, 720);
    assert.equal(imgOk.missing, false);

    const imgMiss = allBlocks.find((b) => b.type === "image" && b.path === "/definitely/missing/img.png");
    assert.ok(imgMiss, "应提取出缺失图片 ImageBlock");
    assert.equal(imgMiss.missing, true);

    const tg = allBlocks.find((b) => b.type === "tool_group" && b.items?.some((it) => it.id === "toolu_x1"));
    assert.ok(tg, "应包含跨页工具组");
    const entry = tg.items.find((it) => it.id === "toolu_x1");
    assert.equal(entry.status, "done", "跨页 tool_result 必须回填状态为 done");
    assert.match(entry.outputPreview, /hi from cross page/);
  } finally {
    fs.rmSync(file, { force: true });
    fs.rmSync(pngFile, { force: true });
  }
});

// ── 6. /api/native/events 独立连接配额 + Last-Event-ID 续传 + 非总线变更广播 ──
test("/api/native/events 独立连接配额不被 35 条 WebView 流挤掉，且接收 Last-Event-ID 续传与全部会话元数据变更", async () => {
  // 1) 建立原生流
  const nReq = makeMockReq("GET", "/api/native/events");
  const nRes = makeMockRes();
  await routeNative(nReq, nRes, new URL("http://127.0.0.1/api/native/events"), "/api/native/events");
  const hello = nRes.sseEvents().find((x) => x.ev.type === "hello");
  assert.ok(hello, "原生流首帧应发 hello");
  const startSeq = hello.ev.busSeq;

  // 2) 连续开 35 条普通 /api/events 连接（超过 CLIENTS_MAX = 32），验证不会误杀原生流
  const webClients = [];
  for (let i = 0; i < 35; i++) {
    const r = makeMockReq("GET", "/api/events");
    const w = makeMockRes();
    await routeBus(r, w, new URL("http://127.0.0.1/api/events"), "/api/events");
    webClients.push(w);
  }
  assert.equal(nRes.destroyed, false, "普通 WebView 事件流满载不得误杀原生事件流");
  for (const w of webClients) w.destroy();

  // 3) 触发非总线元数据变更：rename / pin / misc / trash / restore / purge / bookmarks / sessmodel
  const projDir = path.join(PATHS.projects, "test-native-mut");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-mut-sess-1";
  const sf = path.join(projDir, `${sid}.jsonl`);
  fs.writeFileSync(sf, [
    JSON.stringify({ type: "user", uuid: "11111111-1111-1111-1111-111111111111", cwd: CFG.workspace, message: { role: "user", content: "hello mut" } }),
    JSON.stringify({ type: "assistant", uuid: "22222222-2222-2222-2222-222222222222", parentUuid: "11111111-1111-1111-1111-111111111111", message: { role: "assistant", content: [{ type: "text", text: "reply mut" }] } }),
  ].join("\n") + "\n");

  const callJson = async (router, method, p, body) => {
    const rq = makeMockReq(method, p, { body });
    const rs = makeMockRes();
    await router(rq, rs, new URL("http://127.0.0.1" + p), p);
    return rs;
  };
  await callJson(routeSessions, "POST", `/api/session/${sid}/rename`, { title: "新名称" });
  await callJson(routeSessions, "POST", `/api/session/${sid}/pin`, { pin: true });
  await callJson(routeSessions, "POST", `/api/session/${sid}/misc`, { misc: true });
  await callJson(routeBookmarks, "POST", "/api/bookmarks", { session: sid, uuid: "11111111-1111-1111-1111-111111111111", role: "user", para: 0, excerpt: "hello" });
  await callJson(routeSessModel, "POST", "/api/session-model", { id: sid, effort: "high" });
  const delRes = await callJson(routeSessions, "POST", `/api/session/${sid}/delmsg`, { which: "bot", userText: "hello mut", uuid: "11111111-1111-1111-1111-111111111111" });
  const delBody = delRes.json();
  if (delBody.ok && delBody.undo) {
    await callJson(routeSessions, "POST", `/api/session/${sid}/undodel`, { undo: delBody.undo });
  }
  await callJson(routeSessions, "POST", "/api/sessions/trash", { ids: [sid] });
  await callJson(routeSessions, "POST", "/api/trash/restore", { ids: [sid] });
  await callJson(routeSessions, "DELETE", `/api/session/${sid}`, null);
  await callJson(routeSessions, "POST", "/api/trash/purge", { ids: [sid] });

  const gotTypes = nRes.sseEvents().map((x) => `${x.ev.type}:${x.ev.op || ""}`);
  assert.ok(gotTypes.includes("session_meta:rename"), "应广播 rename");
  assert.ok(gotTypes.includes("session_meta:pin"), "应广播 pin");
  assert.ok(gotTypes.includes("session_meta:misc"), "应广播 misc");
  assert.ok(gotTypes.includes("bookmarks_changed:add"), "应广播 bookmarks");
  assert.ok(gotTypes.includes("session_model:"), "应广播 sessmodel");
  assert.ok(gotTypes.includes("session_msg_deleted:"), "应广播 delmsg");
  assert.ok(gotTypes.includes("session_msg_restored:"), "应广播 undodel");
  assert.ok(gotTypes.includes("sessions_changed:trash"), "应广播 trash");
  assert.ok(gotTypes.includes("sessions_changed:restore"), "应广播 restore");
  assert.ok(gotTypes.includes("sessions_changed:purge"), "应广播 purge");

  // 4) 用 Last-Event-ID 续传新开一条原生流，验证收到中间全部增量事件
  const r2 = makeMockReq("GET", "/api/native/events", { headers: { "last-event-id": `${BOOT}.${startSeq}` } });
  const w2 = makeMockRes();
  await routeNative(r2, w2, new URL("http://127.0.0.1/api/native/events"), "/api/native/events");
  const evs2 = w2.sseEvents();
  assert.equal(evs2[0].ev.type, "hello");
  assert.equal(evs2[0].ev.resume, true, "携带合法 Last-Event-ID 必须走 BUS.ring 续传");
  assert.ok(evs2.some((x) => x.ev.type === "session_meta" && x.ev.op === "rename"), "续传必须补发错过的 rename 事件");
  assert.equal(evs2[evs2.length - 1].ev.type, "sync");

  nRes.destroy();
  w2.destroy();
});

// ── 7. access.mjs SIG_SEEN 扩至 8000 并按 ts + 60e3 防重放 ────────────
test("access.mjs SIG_SEEN 支持 8000 容量防重放（超过旧 2000 上限仍拦截重放）", () => {
  const now = Date.now();
  const sign = (ts, nonce, p) => {
    const mac = crypto.createHmac("sha256", TOKEN)
      .update(`sig2:${ACC_BOOT}:127.0.0.2:GET:${ts}:${nonce}:${EMPTY_SHA}:${p}`)
      .digest("hex");
    return `${ts}.${nonce}.${mac}`;
  };
  const firstNonce = "a".repeat(32);
  const firstSig = sign(now, firstNonce, "/api/native/session/s1");
  assert.equal(sigOk(firstSig, "/api/native/session/s1"), true);

  // 再灌入 2500 条不同签名（超过老上限 2000，但仍在 8000 容量内）
  for (let i = 0; i < 2500; i++) {
    const n = i.toString(16).padStart(32, "0");
    assert.equal(sigOk(sign(now, n, "/api/native/session/s1"), "/api/native/session/s1"), true);
  }
  assert.equal(sigOk(firstSig, "/api/native/session/s1"), false, "2500 条内首个签名仍须被防重放拦截");
});

// ── 8. Wave 1 (RC-4): 35 条消息多轮会话复合游标连续向前翻页零丢块 + 跨页 tool_result 就地回填等价 ──
test("RC-4：35 轮多消息会话非零 blockIndex 复合游标连续向前翻页与全量解析 100% 零丢块等价，且跨页 tool_result 就地回填一致", async () => {
  const projDir = path.join(PATHS.projects, "test-native-rc4");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-rc4-35turns";
  const file = path.join(projDir, `${sid}.jsonl`);

  // 构造 35 轮对话（70+ JSONL 行，跨越 readSessionForward 旧 24 条上限），中间夹带多段正文与跨页 tool_use / tool_result
  const jsonLines = [];
  const rawItemsForCompare = [];
  for (let i = 0; i < 35; i++) {
    const uid = `u-rc4-${i}`;
    const aid = `a-rc4-${i}`;
    jsonLines.push(JSON.stringify({
      type: "user", uuid: uid, cwd: CFG.workspace,
      message: { role: "user", content: `第 ${i} 轮提问：请展开分析细节 #${i}` },
    }));
    if (i === 12 || i === 24) {
      const tid = `toolu_rc4_${i}`;
      jsonLines.push(JSON.stringify({
        type: "assistant", uuid: aid,
        message: {
          role: "assistant",
          content: [
            { type: "tool_use", id: tid, name: "read_file", input: { Path: `/tmp/f${i}.txt` } },
          ],
        },
      }));
      jsonLines.push(JSON.stringify({
        type: "user", uuid: `utr-rc4-${i}`,
        message: {
          role: "user",
          content: [{ type: "tool_result", tool_use_id: tid, content: `cross-page-output-${i}` }],
        },
      }));
      jsonLines.push(JSON.stringify({
        type: "assistant", uuid: `${aid}-post`,
        message: {
          role: "assistant",
          content: [{ type: "text", text: `工具 ${i} 执行完成。\n\n第 ${i} 轮第二段总结。\n\n第 ${i} 轮第三段结论。` }],
        },
      }));
    } else {
      jsonLines.push(JSON.stringify({
        type: "assistant", uuid: aid,
        message: {
          role: "assistant",
          content: [{
            type: "text",
            text: `第 ${i} 轮回答第一段。\n\n第 ${i} 轮回答第二段，包含 \`code_${i}\`。\n\n第 ${i} 轮回答第三段。`,
          }],
        },
      }));
    }
  }
  fs.writeFileSync(file, jsonLines.join("\n") + "\n");

  try {
    // 1) 用 blockBudget = 120 连续从尾部翻到头部，触发非零 blockIndex 复合游标（itemLimit=40 产出 > 120 块）
    const p1 = await buildNativeSessionPage(file, { id: sid, title: "35轮多消息", cwd: CFG.workspace, blockBudget: 120 });
    assert.equal(p1.blocks.length, 120, "首屏页应精确按 120 块截断");
    assert.equal(p1.hasMore, true);
    assert.match(p1.cursor, /^\d+:[1-9]\d*$/, `复合游标必须严格保持 2 段非零格式，实际 ${p1.cursor}`);

    const pages = [p1];
    const seenIds = new Set(p1.blocks.map((b) => b.blockId));
    let cur = p1.cursor;
    let more = p1.hasMore;
    let guard = 0;
    while (more && guard++ < 30) {
      const pn = await buildNativeSessionPage(file, { id: sid, title: "35轮多消息", cwd: CFG.workspace, before: cur, blockBudget: 120 });
      assert.ok(pn.blocks.length > 0, `翻页第 ${guard} 页不得返回空块列表 (before=${cur})`);
      for (const b of pn.blocks) {
        assert.equal(seenIds.has(b.blockId), false, `翻页出现重复 blockId: ${b.blockId}`);
        seenIds.add(b.blockId);
      }
      pages.unshift(pn);
      cur = pn.cursor;
      more = pn.hasMore;
    }
    assert.equal(more, false, "应完整翻到会话开头");

    const pagedBlocks = pages.flatMap((p) => p.blocks);

    // 2) 与单页大预算全量解析对比：块数、消息覆盖与跨页 tool_result 状态必须 100% 等价
    const single = await buildNativeSessionPage(file, { id: sid, title: "35轮多消息", cwd: CFG.workspace, blockBudget: 400 });
    // 收集全量页（如超过 400 块则继续翻，否则 single 即全量）
    let fullBlocks = single.blocks;
    if (single.hasMore) {
      const fullPages = [single];
      let fc = single.cursor, fm = single.hasMore, fg = 0;
      while (fm && fg++ < 10) {
        const fpn = await buildNativeSessionPage(file, { id: sid, title: "35轮多消息", cwd: CFG.workspace, before: fc, blockBudget: 400 });
        fullPages.unshift(fpn);
        fc = fpn.cursor; fm = fpn.hasMore;
      }
      fullBlocks = fullPages.flatMap((p) => p.blocks);
    }

    // 核对 35 轮所有 user 提问与所有 tool_group 全部零丢块
    for (let i = 0; i < 35; i++) {
      const hasUser = pagedBlocks.some((b) => b.type === "paragraph" && b.role === "user" && b.text.includes(`第 ${i} 轮提问`));
      assert.equal(hasUser, true, `第 ${i} 轮用户消息不得丢失`);
    }
    assert.equal(pagedBlocks.length, fullBlocks.length, `120 块分页总块数 (${pagedBlocks.length}) 必须等于全量块数 (${fullBlocks.length})`);

    // 校验两处工具组状态与输出预览（无论是否跨页都必须为 done 且带精确输出）
    for (const idx of [12, 24]) {
      const tid = `toolu_rc4_${idx}`;
      const tg = pagedBlocks.find((b) => b.type === "tool_group" && b.items?.some((it) => it.id === tid));
      assert.ok(tg, `应包含工具组 ${tid}`);
      assert.equal(tg.status, "done", `工具组 ${tid} 状态必须为 done`);
      const entry = tg.items.find((it) => it.id === tid);
      assert.equal(entry.status, "done", `工具项 ${tid} 状态必须为 done`);
      assert.equal(entry.outputPreview, `cross-page-output-${idx}`, `工具项 ${tid} 输出预览必须精确回填`);
    }
  } finally {
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 9. P2 书签精准锚点路由：GET /api/native/session/:id?anchor=<uuid>&off=<off> ──
test("P2：/api/native/session/:id?anchor=<uuid>&off=<off> 支持按字节偏移或全文扫描直接定位早期历史消息", async () => {
  const projDir = path.join(PATHS.projects, "test-native-anchor");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-anchor-jump-1";
  const file = path.join(projDir, `${sid}.jsonl`);

  const targetUuid = "33333333-3333-3333-3333-333333333333";
  let targetByteOff = -1;
  let content = "";
  for (let i = 0; i < 40; i++) {
    const uLine = JSON.stringify({
      type: "user", uuid: `u-anc-${i}`, cwd: CFG.workspace,
      message: { role: "user", content: `早期对话第 ${i} 问` },
    }) + "\n";
    content += uLine;
    const aid = i === 5 ? targetUuid : `a-anc-${i}`;
    if (i === 5) targetByteOff = Buffer.byteLength(content, "utf8");
    const aLine = JSON.stringify({
      type: "assistant", uuid: aid,
      message: { role: "assistant", content: [{ type: "text", text: `第 ${i} 轮回答\n\n第 ${i} 轮补充细节` }] },
    }) + "\n";
    content += aLine;
  }
  fs.writeFileSync(file, content);

  try {
    // 1) 带精确 off + anchor：一步直达第 5 轮，不靠 120 块尾部页
    const p1 = `/api/native/session/${sid}?anchor=${encodeURIComponent(targetUuid)}&off=${targetByteOff}&limit=60`;
    const r1 = makeMockReq("GET", p1);
    const w1 = makeMockRes();
    await routeNative(r1, w1, new URL("http://127.0.0.1" + p1), `/api/native/session/${sid}`);
    assert.equal(w1.statusCode, 200);
    const j1 = w1.json();
    assert.equal(j1.anchored, true, "命中锚点应标记 anchored=true");
    assert.ok(j1.blocks.some((b) => b.msgId === `a:${targetUuid}`), "返回块必须包含目标书签消息");
    assert.equal(j1.hasMore, true, "第 5 轮之前还有 0~4 轮，hasMore 应为 true");

    // 2) 不带 off（仅 anchor uuid）：全文回退扫描同样直达目标消息
    const p2 = `/api/native/session/${sid}?anchor=${encodeURIComponent(targetUuid)}&limit=60`;
    const r2 = makeMockReq("GET", p2);
    const w2 = makeMockRes();
    await routeNative(r2, w2, new URL("http://127.0.0.1" + p2), `/api/native/session/${sid}`);
    assert.equal(w2.statusCode, 200);
    const j2 = w2.json();
    assert.equal(j2.anchored, true);
    assert.ok(j2.blocks.some((b) => b.msgId === `a:${targetUuid}`), "仅传 anchor 也应精准命中目标消息");
  } finally {
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 10. M3: mergeProse 流式分片与 2400 字符上限全量等价 ────────────────
test("M3：mergeProse=true 任意分片流式归约与 parseMarkdownBlocks 逐字段等价（含 2400 字符拆块）", () => {
  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });
  const bigA = "A".repeat(1300);
  const bigB = "B".repeat(1300);
  const fullMd = `${bigA}\n\n${bigB}\n\n短段一 **加粗**\n\n短段二 \`code\`\n\n## 标题\n\n尾段`;
  const st = mod.createLiveTurnState("r_mp", "s_mp", 1, { mergeProse: true });
  let doc = { schemaEpoch: 1, blocks: [] };
  const push = (ev) => {
    for (const p of mod.reduceLiveEvent(st, ev)) doc = mod.applyNativePatch(doc, p);
  };
  push({ type: "run_start", runId: "r_mp", sessionId: "s_mp" });
  for (let i = 0; i < fullMd.length; i += 200) {
    push({ type: "delta", runId: "r_mp", sessionId: "s_mp", text: fullMd.slice(i, i + 200) });
  }
  push({ type: "run_end", runId: "r_mp", sessionId: "s_mp", aborted: false });

  const bodyOnly = doc.blocks.filter((b) => b.type !== "msg_header" && b.type !== "msg_footer");
  const direct = mod.parseMarkdownBlocks(fullMd, {
    msgId: "live:r_mp:a1", role: "assistant", streaming: false, idPrefix: "live:r_mp:a1:s0b", mergeProse: true,
  });
  assert.deepEqual(plain(bodyOnly), plain(direct), "分片流式合并应与单次全量解析 100% 等价");
  assert.equal(bodyOnly[0].type, "paragraph", "超 2400 字符首段不与次段合并，保持 paragraph");
  assert.equal(bodyOnly[1].type, "msg_prose", "bigB + 短段一应合并为 msg_prose");
});

// ── 11. M3: /api/native/session/:id + /api/native/events 原子快照去重 ────
test("M3：/api/native/session/:id 与 /api/native/events?since=...&skipRunId=... 原子建连零重复零丢帧", async () => {
  const projDir = path.join(PATHS.projects, "test-native-dedup");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-dedup-1";
  const file = path.join(projDir, `${sid}.jsonl`);
  fs.writeFileSync(file, JSON.stringify({
    type: "user", uuid: "u-dd-0", cwd: CFG.workspace, message: { role: "user", content: "历史问题" },
  }) + "\n");

  const run = {
    id: "r_dd_1", sessionId: sid, cwd: CFG.workspace, text: "实时提问",
    startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
  };
  RUNS.set(run.id, run);
  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });
  let sseRes = null, sseResStale = null;

  try {
    runEmit(run, { type: "run_start", text: "实时提问" });
    runEmit(run, { type: "delta", text: "第一段。\n\n" });
    runEmit(run, { type: "delta", text: "第二段。" }); // 故意留存在 run.pend 待 flushAllPending 冲刷

    const pReq = makeMockReq("GET", `/api/native/session/${sid}`);
    const pRes = makeMockRes();
    await routeNative(pReq, pRes, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
    assert.equal(pRes.statusCode, 200);
    const page = pRes.json();
    assert.equal(page.busBoot, BOOT);
    assert.ok(page.busSeq > 0);
    assert.equal(page.liveRunId, run.id);
    assert.ok(page.blocks.some((b) => b.type === "msg_prose" && b.text.includes("第二段")), "GET session 应先 flush 并合并 msg_prose");

    // 快照之后继续发射增量与工具调用
    runEmit(run, { type: "tool_use", id: "tu_dd", name: "read_file", input: { Path: "/tmp/x" } });
    runEmit(run, { type: "tool_result", id: "tu_dd", ok: true, text: "done_dd" });
    runEmit(run, { type: "delta", text: "后续正文。" });
    runEmit(run, { type: "run_end", aborted: false });

    const evUrl = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page.busBoot}.${page.busSeq}`)}&skipRunId=${encodeURIComponent(page.liveRunId)}`;
    sseRes = makeMockRes();
    await routeNative(makeMockReq("GET", evUrl), sseRes, new URL("http://127.0.0.1" + evUrl), "/api/native/events");
    const evs = sseRes.sseEvents();
    assert.equal(evs[0].ev.type, "hello");
    assert.equal(evs[0].ev.resume, true);
    assert.equal(evs.some((x) => x.ev.type === "patch_blocks" && x.ev.msgId === `live:${run.id}:u0`), false, "命中 skipRunId 不得重发历史用户块");
    assert.ok(evs.some((x) => x.ev.type === "update_block" && x.ev.patch?.entryPatches), "应下发 compactToolPatches entryPatches");

    let doc = { schemaEpoch: page.schemaEpoch, blocks: page.blocks };
    for (const x of evs) doc = mod.applyNativePatch(doc, x.ev);

    // 与从零完整重放整个会话+run.log 对比
    const fullPage = await buildNativeSessionPage(file, { id: sid, title: page.title, cwd: CFG.workspace, excludeFrom: run.startedAt, liveRun: run, mergeProse: true });
    assert.deepEqual(plain(doc.blocks), plain(fullPage.blocks), "原子快照 + skipRunId 增量归约必须与全量重放 100% 一致");

    // 过期 since 时 resume=false，必须忽略 skipRunId 并完整重放
    const staleUrl = `/api/native/events?focus=${sid}&since=oldboot.1&skipRunId=${encodeURIComponent(page.liveRunId)}`;
    sseResStale = makeMockRes();
    await routeNative(makeMockReq("GET", staleUrl), sseResStale, new URL("http://127.0.0.1" + staleUrl), "/api/native/events");
    const staleEvs = sseResStale.sseEvents();
    assert.equal(staleEvs[0].ev.resume, false);
    assert.ok(staleEvs.some((x) => x.ev.type === "patch_blocks" && x.ev.msgId === `live:${run.id}:u0`), "resume=false 时必须忽略 skipRunId 完整重放");
  } finally {
    if (run.pendTimer) clearTimeout(run.pendTimer);
    RUNS.delete(run.id);
    sseRes?.destroy();
    sseResStale?.destroy();
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 12. Wave 0 (#ctxbar): /api/native/session/:id contextTokens 契约 ────
test("Wave 0 (#ctxbar)：/api/native/session/:id 最新页与 anchor 返回 contextTokens，历史翻页与 post=null 压缩边界省略 contextTokens", async () => {
  const projDir = path.join(PATHS.projects, "test-native-ctx");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-ctx-tokens-1";
  const file = path.join(projDir, `${sid}.jsonl`);

  const targetUuid = "44444444-4444-4444-4444-444444444444";
  let targetByteOff = -1;
  let content = "";
  for (let i = 0; i < 30; i++) {
    content += JSON.stringify({
      type: "user", uuid: `u-ctx-${i}`, cwd: CFG.workspace,
      message: { role: "user", content: `上下文轮次 ${i}` },
    }) + "\n";
    const aid = i === 2 ? targetUuid : `a-ctx-${i}`;
    if (i === 2) targetByteOff = Buffer.byteLength(content, "utf8");
    content += JSON.stringify({
      type: "assistant", uuid: aid,
      message: {
        role: "assistant",
        id: `msg_${i}`,
        content: [{ type: "text", text: `第 ${i} 轮正文第一段。\n\n第 ${i} 轮正文第二段。` }],
        usage: { context_tokens: 1000 + i * 500 },
      },
    }) + "\n";
  }
  fs.writeFileSync(file, content);

  const getJson = async (urlPath) => {
    const rq = makeMockReq("GET", urlPath);
    const rs = makeMockRes();
    await routeNative(rq, rs, new URL("http://127.0.0.1" + urlPath), `/api/native/session/${sid}`);
    assert.equal(rs.statusCode, 200);
    return rs.json();
  };

  let liveRun = null;
  try {
    // 1) 最新页从 transcript usage 读取 contextTokens (i=29 => 1000 + 29*500 = 15500)
    const latest1 = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(latest1.contextTokens, 15500, "最新页应从 transcript usage 返回最新 contextTokens");
    assert.equal(latest1.hasMore, true);

    // 2) 历史翻页 (?before=...) 必须省略 contextTokens
    const older1 = await getJson(`/api/native/session/${sid}?before=${encodeURIComponent(latest1.cursor)}&limit=20`);
    assert.equal(Object.hasOwn(older1, "contextTokens"), false, "历史翻页 ?before=... 不得返回 contextTokens");

    // 3) 书签锚点 (?anchor=...) 应返回最新 contextTokens
    const anchored1 = await getJson(`/api/native/session/${sid}?anchor=${encodeURIComponent(targetUuid)}&off=${targetByteOff}&limit=20`);
    assert.equal(anchored1.anchored, true);
    assert.equal(anchored1.contextTokens, 15500, "带 anchor 路由也应返回最新 contextTokens");

    // 4) transcript compact_boundary 带 postTokens 覆盖旧 usage
    fs.appendFileSync(file, JSON.stringify({
      type: "system", subtype: "compact_boundary", uuid: "cb-1",
      compactMetadata: { postTokens: 4321 },
    }) + "\n");
    const latestCompacted = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(latestCompacted.contextTokens, 4321, "compact_boundary 应更新最新页 contextTokens");

    // 5) 活轮次 run.log 的 usage 与 compacted 优先覆盖，且 post: null / "" 时在压缩边界停扫并省略 contextTokens
    liveRun = {
      id: "r_ctx_live_1", sessionId: sid, cwd: CFG.workspace, text: "实时上下文测试",
      startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
    };
    RUNS.set(liveRun.id, liveRun);
    runEmit(liveRun, { type: "run_start", text: "实时上下文测试" });
    runEmit(liveRun, { type: "usage", contextTokens: 22334, contextWindow: 200000 });

    const liveLatest = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(liveLatest.contextTokens, 22334, "活轮次 usage 应覆盖 transcript contextTokens");

    const liveAnchored = await getJson(`/api/native/session/${sid}?anchor=${encodeURIComponent(targetUuid)}&off=${targetByteOff}&limit=20`);
    assert.equal(liveAnchored.contextTokens, 22334, "活轮次 usage 应同步覆盖 anchor 路由 contextTokens");

    const liveOlder = await getJson(`/api/native/session/${sid}?before=${encodeURIComponent(liveLatest.cursor)}&limit=20`);
    assert.equal(Object.hasOwn(liveOlder, "contextTokens"), false, "存在活轮次时历史翻页仍不得返回 contextTokens");

    // compacted 带 post: null 必须停在边界并省略 contextTokens（不得返回 0，也不得越界读取 22334 或 4321）
    runEmit(liveRun, { type: "compacted", post: null });
    const afterNullCompact = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(Object.hasOwn(afterNullCompact, "contextTokens"), false, "run.log compacted post: null 必须省略 contextTokens 且不返回 0");
    assert.equal(afterNullCompact.contextTokens, undefined);

    // compacted 带 post: "" 同样必须停在边界并省略 contextTokens
    liveRun.log.push({ type: "usage", contextTokens: 33445, sessionId: sid, runId: liveRun.id });
    liveRun.log.push({ type: "compacted", post: "", sessionId: sid, runId: liveRun.id });
    const afterEmptyCompact = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(Object.hasOwn(afterEmptyCompact, "contextTokens"), false, "run.log compacted post: \"\" 必须省略 contextTokens 且不越界");

    // 边界之后新来的 usage 正常生效，compacted 带有效数值也正常生效
    runEmit(liveRun, { type: "compacted", post: 5120 });
    const afterNumericCompact = await getJson(`/api/native/session/${sid}?limit=20`);
    assert.equal(afterNumericCompact.contextTokens, 5120, "compacted 带数值 post 时应返回 post");
  } finally {
    if (liveRun) {
      if (liveRun.pendTimer) clearTimeout(liveRun.pendTimer);
      RUNS.delete(liveRun.id);
    }
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 13. Wave 0 (#ctxbar): 未落盘新会话 (!found && live) 与 /api/native/events 透传 ──
test("Wave 0 (#ctxbar)：未落盘活轮次 (!found && live) 返回 contextTokens，/api/native/events 原样透传 usage/compacted/compacting", async () => {
  const sid = "native-unpersisted-ctx-1";
  const run = {
    id: "r_unpersisted_ctx", sessionId: sid, cwd: CFG.workspace, text: "未落盘首轮",
    startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
  };
  RUNS.set(run.id, run);
  let sseRes = null;

  try {
    runEmit(run, { type: "run_start", text: "未落盘首轮" });
    runEmit(run, { type: "delta", text: "正在回复中" });
    runEmit(run, { type: "usage", contextTokens: 18432, contextWindow: 200000 });

    const rq = makeMockReq("GET", `/api/native/session/${sid}`);
    const rs = makeMockRes();
    await routeNative(rq, rs, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
    assert.equal(rs.statusCode, 200);
    const page = rs.json();
    assert.equal(page.size, 0);
    assert.equal(page.liveRunId, run.id);
    assert.equal(page.contextTokens, 18432, "未落盘活轮次 (!found && live) 应返回 contextTokens");

    // 验证 /api/native/events 原样透传 usage / compacting / compacted
    sseRes = makeMockRes();
    const evUrl = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page.busBoot}.${page.busSeq}`)}`;
    await routeNative(
      makeMockReq("GET", evUrl),
      sseRes,
      new URL(`http://127.0.0.1${evUrl}`),
      "/api/native/events",
    );

    runEmit(run, { type: "compacting" });
    runEmit(run, { type: "compacted", post: 3210 });
    runEmit(run, { type: "usage", contextTokens: 3500, contextWindow: 200000 });

    const evs = sseRes.sseEvents().map((x) => x.ev);
    const compactingEv = evs.find((e) => e.type === "compacting" && e.runId === run.id);
    const compactedEv = evs.find((e) => e.type === "compacted" && e.runId === run.id);
    const usageEv = evs.find((e) => e.type === "usage" && e.runId === run.id);
    assert.ok(compactingEv, "SSE 应透传 compacting 事件");
    assert.equal(compactingEv.sessionId, sid);
    assert.ok(compactedEv, "SSE 应透传 compacted 事件");
    assert.equal(compactedEv.post, 3210);
    assert.ok(usageEv, "SSE 应透传 usage 事件");
    assert.equal(usageEv.contextTokens, 3500);
    assert.equal(usageEv.contextWindow, 200000);
  } finally {
    if (run.pendTimer) clearTimeout(run.pendTimer);
    RUNS.delete(run.id);
    sseRes?.destroy();
  }
});

// ── 14. R1.1(A): 本地路径 / file:/// / :line(:col) / 反引号路径 / WROTE_RE ──
test("R1.1(A)：ui-blocks.js 解析本地路径、带空格路径、file:///、反引号路径与 WROTE_RE 并防误伤与 ReDoS", () => {
  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode, timeout: 50 });

  const line = "打开 /sdcard/a.md、/data/a b.ts:12:4、file:///storage/emulated/0/%E6%96%87%E4%BB%B6.txt:8 和 `file:///data/a.md` 以及 `/sdcard/b.kt:9`，忽略 /api/file、1/2 与 foo/data/bar.txt。";
  const parsed = mod.parseInline(line);
  const links = parsed.spans.filter((s) => s.k === "link").map((s) => ({
    text: parsed.text.slice(s.s, s.e),
    url: s.a,
  }));
  assert.deepEqual(plain(links), [
    { text: "/sdcard/a.md", url: "/sdcard/a.md" },
    { text: "/data/a b.ts:12:4", url: "/data/a b.ts:12:4" },
    { text: "file:///storage/emulated/0/%E6%96%87%E4%BB%B6.txt:8", url: "/storage/emulated/0/文件.txt:8" },
    { text: "file:///data/a.md", url: "/data/a.md" },
    { text: "/sdcard/b.kt:9", url: "/sdcard/b.kt:9" },
  ]);
  const codes = parsed.spans.filter((s) => s.k === "code").map((s) => parsed.text.slice(s.s, s.e));
  assert.deepEqual(plain(codes), ["file:///data/a.md", "/sdcard/b.kt:9"]);

  // WROTE_RE：唯一文件匹配，重名歧义文件不猜测
  const res = mod.itemsToBlocks([
    { role: "tool_use", id: "t1", name: "write_file", input: { Path: "/data/ws/unique.ts" } },
    { role: "tool_result", id: "t1", ok: true, text: "ok" },
    { role: "tool_use", id: "t2", name: "edit_file", input: { TargetFile: "/data/ws/a/dup.js" } },
    { role: "tool_result", id: "t2", ok: true, text: "ok" },
    { role: "tool_use", id: "t3", name: "Edit", input: { file_path: "/data/ws/b/dup.js" } },
    { role: "tool_result", id: "t3", ok: true, text: "ok" },
    { role: "assistant", text: "已修改 unique.ts:18 和 `unique.ts:5`，但 dup.js 重名跳过，而 a/dup.js 唯一。" },
  ], { pageKey: "pw", cwd: "/data/ws" });
  const para = res.blocks.find((b) => b.type === "paragraph");
  assert.ok(para, "应产出段落块");
  const wLinks = para.spans.filter((s) => s.k === "link").map((s) => ({
    text: para.text.slice(s.s, s.e),
    url: s.a,
  }));
  assert.deepEqual(plain(wLinks), [
    { text: "unique.ts:18", url: "/data/ws/unique.ts:18" },
    { text: "unique.ts:5", url: "/data/ws/unique.ts:5" },
    { text: "a/dup.js", url: "/data/ws/a/dup.js" },
  ]);

  // ReDoS 防护：20KB 病态路径串与 50KB 重复反引号在 50ms 沙箱内迅速完成
  const evil = "/sdcard" + "/a b".repeat(4000) + " end";
  const t0 = Date.now();
  const rEvil = mod.parseInline(evil);
  assert.equal(rEvil.text, evil);
  assert.ok(Date.now() - t0 < 100, "路径解析不得产生灾难性回溯");

  for (const ticks of [30000, 50 * 1024]) {
    const bt = "`".repeat(ticks);
    const tBt = Date.now();
    const rBt = mod.parseInline(bt);
    assert.equal(rBt.text, bt);
    assert.ok(Date.now() - tBt < 50, `${ticks} 连续反引号必须在 50ms 内线性完成`);
  }

  // 含单层配平圆括号的 [label](url) 不应截断
  const parenMd = "[doc (v1)](/sdcard/a(1).md) 与 [note](</sdcard/My Files/b(2).md>)";
  const rParen = mod.parseInline(parenMd);
  const pLinks = rParen.spans.filter((s) => s.k === "link").map((s) => ({
    text: rParen.text.slice(s.s, s.e),
    url: s.a,
  }));
  assert.deepEqual(plain(pLinks), [
    { text: "doc (v1)", url: "/sdcard/a(1).md" },
    { text: "note", url: "/sdcard/My Files/b(2).md" },
  ]);

  // Defect #6：引号含空格路径、中文括号【「《、反引号 CLI 命令过滤与线性复杂度
  const edgeLine = '打开 "/sdcard/My Folder/a b.pdf"、\'/data/Sub Dir/x y.kt:7\'、【/sdcard/foo/bar.md】、「/sdcard/a.md」、《file:///sdcard/notes.md#L10-L20》，以及 `/sdcard/My Folder/report 2026.pdf`、`/data/data/ha.chi.mia/a.java:42`、`/sdcard/a.md#L10-L20`，但忽略 `/data/local/tmp/mytool --flag=1 foo`、`/data/local/tmp/mytool && echo ok`、`/data/local/tmp/mytool | grep x`、`/data/local/tmp/mytool key=val`。';
  const rEdge = mod.parseInline(edgeLine);
  const eLinks = rEdge.spans.filter((s) => s.k === "link").map((s) => ({
    text: rEdge.text.slice(s.s, s.e),
    url: s.a,
  }));
  assert.deepEqual(plain(eLinks), [
    { text: "/sdcard/My Folder/a b.pdf", url: "/sdcard/My Folder/a b.pdf" },
    { text: "/data/Sub Dir/x y.kt:7", url: "/data/Sub Dir/x y.kt:7" },
    { text: "/sdcard/foo/bar.md", url: "/sdcard/foo/bar.md" },
    { text: "/sdcard/a.md", url: "/sdcard/a.md" },
    { text: "file:///sdcard/notes.md#L10-L20", url: "/sdcard/notes.md#L10-L20" },
    { text: "/sdcard/My Folder/report 2026.pdf", url: "/sdcard/My Folder/report 2026.pdf" },
    { text: "/data/data/ha.chi.mia/a.java:42", url: "/data/data/ha.chi.mia/a.java:42" },
    { text: "/sdcard/a.md#L10-L20", url: "/sdcard/a.md#L10-L20" },
  ]);

  // 病态反引号串与长引号路径线性时间校验（50ms 预算内）
  for (const bad of [
    "`/sdcard/" + "a ".repeat(8000) + "`",
    "`/sdcard/ " + "a".repeat(20000) + "`",
    '打开 "' + "/sdcard" + "/a b".repeat(3000) + '" 看看',
  ]) {
    const tStart = Date.now();
    mod.parseInline(bad);
    assert.ok(Date.now() - tStart < 100, "病态输入必须线性时间完成（防 ReDoS）");
  }
});
