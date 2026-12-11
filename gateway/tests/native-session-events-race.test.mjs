import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { EventEmitter } from "node:events";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

import { CFG, PATHS } from "../gw/config.mjs";
import { RUNS } from "../gw/runs.mjs";
import { endRun, runEmit } from "../gw/queue.mjs";
import {
  _resetNativeForTest,
  highlightCode,
  loadUiBlocksSandbox,
  routeNative,
} from "../gw/native.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const UI_BLOCKS_SRC = fs.readFileSync(path.join(HERE, "..", "gw", "ui-blocks.js"), "utf8");
const plain = (v) => JSON.parse(JSON.stringify(v));

function makeMockRes() {
  const ee = new EventEmitter();
  let status = 200;
  const chunks = [];
  return Object.assign(ee, {
    destroyed: false,
    writableEnded: false,
    writableLength: 0,
    socket: { setNoDelay() {} },
    writeHead(code) { status = code; },
    setHeader() {},
    write(chunk) { chunks.push(Buffer.isBuffer(chunk) ? chunk.toString("utf8") : String(chunk)); return true; },
    end(chunk) {
      if (chunk) this.write(chunk);
      this.writableEnded = true;
      ee.emit("close");
    },
    destroy() { this.destroyed = true; ee.emit("close"); },
    get statusCode() { return status; },
    json() { return JSON.parse(chunks.join("")); },
    sseEvents() {
      const evs = [];
      for (const frame of chunks.join("").split("\n\n")) {
        let id = null, data = null;
        for (const l of frame.split("\n")) {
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

function makeMockReq(method, urlPath) {
  const req = Readable.from([]);
  req.method = method;
  req.url = urlPath;
  req.headers = {};
  return req;
}

test("回归：GET /api/native/session/:id 后连续 delta 合并入 run.log 时 skipRunId 不得重复拼接文本", async () => {
  const projDir = path.join(PATHS.projects, "test-native-race-1");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-race-delta-merge";
  const file = path.join(projDir, `${sid}.jsonl`);
  fs.writeFileSync(file, JSON.stringify({
    type: "user", uuid: "u-race-0", cwd: CFG.workspace, message: { role: "user", content: "hi" },
  }) + "\n");

  _resetNativeForTest();
  const run = {
    id: "r_race_merge", sessionId: sid, cwd: CFG.workspace, text: "q",
    startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
  };
  RUNS.set(run.id, run);
  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });
  let sse1 = null, sse2 = null;

  try {
    runEmit(run, { type: "run_start", text: "q" });
    runEmit(run, { type: "delta", text: "Para 1.\n\n" });

    const r1 = makeMockRes();
    await routeNative(makeMockReq("GET", `/api/native/session/${sid}`), r1, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
    assert.equal(r1.statusCode, 200);
    const page1 = r1.json();

    // 紧接着同一条 delta 被 record() 原地合并进 run.log[last].text，再做第二次快照与续传
    runEmit(run, { type: "delta", text: "Para 2.\n\n" });
    const r2 = makeMockRes();
    await routeNative(makeMockReq("GET", `/api/native/session/${sid}`), r2, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
    assert.equal(r2.statusCode, 200);
    const page2 = r2.json();

    runEmit(run, { type: "delta", text: "Para 3." });

    sse1 = makeMockRes();
    const u1 = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page1.busBoot}.${page1.busSeq}`)}&skipRunId=${encodeURIComponent(run.id)}`;
    await routeNative(makeMockReq("GET", u1), sse1, new URL("http://127.0.0.1" + u1), "/api/native/events");
    let doc1 = { schemaEpoch: page1.schemaEpoch, blocks: page1.blocks };
    for (const x of sse1.sseEvents()) doc1 = mod.applyNativePatch(doc1, x.ev);

    sse2 = makeMockRes();
    const u2 = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page2.busBoot}.${page2.busSeq}`)}&skipRunId=${encodeURIComponent(run.id)}`;
    await routeNative(makeMockReq("GET", u2), sse2, new URL("http://127.0.0.1" + u2), "/api/native/events");
    let doc2 = { schemaEpoch: page2.schemaEpoch, blocks: page2.blocks };
    for (const x of sse2.sseEvents()) doc2 = mod.applyNativePatch(doc2, x.ev);

    const prose1 = doc1.blocks.filter((b) => b.msgId === `live:${run.id}:a1` && (b.type === "msg_prose" || b.type === "paragraph")).map((b) => b.text).join("\n\n");
    const prose2 = doc2.blocks.filter((b) => b.msgId === `live:${run.id}:a1` && (b.type === "msg_prose" || b.type === "paragraph")).map((b) => b.text).join("\n\n");
    assert.equal(prose1, "Para 1.\n\nPara 2.\n\nPara 3.");
    assert.equal(prose2, "Para 1.\n\nPara 2.\n\nPara 3.");
    assert.deepEqual(plain(doc1.blocks), plain(doc2.blocks));
  } finally {
    if (run.pendTimer) clearTimeout(run.pendTimer);
    RUNS.delete(run.id);
    sse1?.destroy();
    sse2?.destroy();
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

test("回归：GET /api/native/session/:id 后运行在 /api/native/events 建连前 endRun 结束时不得擦除历史段落或卡在 streaming", async () => {
  const projDir = path.join(PATHS.projects, "test-native-race-2");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-race-endrun";
  const file = path.join(projDir, `${sid}.jsonl`);
  fs.writeFileSync(file, JSON.stringify({
    type: "user", uuid: "u-race-1", cwd: CFG.workspace, message: { role: "user", content: "hi" },
  }) + "\n");

  const mod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });

  // Case A: delta + endRun between session fetch and events connect
  {
    _resetNativeForTest();
    const run = {
      id: "r_race_end_a", sessionId: sid, cwd: CFG.workspace, text: "q",
      startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
    };
    RUNS.set(run.id, run);
    let sseRes = null;
    try {
      runEmit(run, { type: "run_start", text: "q" });
      runEmit(run, { type: "delta", text: "First paragraph.\n\n" });
      runEmit(run, { type: "delta", text: "Second paragraph." });

      const pRes = makeMockRes();
      await routeNative(makeMockReq("GET", `/api/native/session/${sid}`), pRes, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
      const page = pRes.json();

      runEmit(run, { type: "delta", text: "\n\nThird paragraph." });
      endRun(run);

      const evUrl = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page.busBoot}.${page.busSeq}`)}&skipRunId=${encodeURIComponent(page.liveRunId)}`;
      sseRes = makeMockRes();
      await routeNative(makeMockReq("GET", evUrl), sseRes, new URL("http://127.0.0.1" + evUrl), "/api/native/events");

      let doc = { schemaEpoch: page.schemaEpoch, blocks: page.blocks };
      for (const x of sseRes.sseEvents()) doc = mod.applyNativePatch(doc, x.ev);

      const prose = doc.blocks.filter((b) => b.msgId === `live:${run.id}:a1` && (b.type === "msg_prose" || b.type === "paragraph")).map((b) => b.text).join("\n\n");
      const head = doc.blocks.find((b) => b.blockId === `live:${run.id}:a1:head`);
      const foot = doc.blocks.find((b) => b.blockId === `live:${run.id}:a1:foot`);
      assert.equal(prose, "First paragraph.\n\nSecond paragraph.\n\nThird paragraph.");
      assert.equal(head?.streaming, false);
      assert.ok(foot, "run_end 后必须补全 msg_footer");
    } finally {
      if (run.pendTimer) clearTimeout(run.pendTimer);
      RUNS.delete(run.id);
      sseRes?.destroy();
    }
  }

  // Case B: immediate endRun right after session fetch
  {
    _resetNativeForTest();
    const run = {
      id: "r_race_end_b", sessionId: sid, cwd: CFG.workspace, text: "q",
      startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
    };
    RUNS.set(run.id, run);
    let sseRes = null;
    try {
      runEmit(run, { type: "run_start", text: "q" });
      runEmit(run, { type: "delta", text: "Only paragraph." });

      const pRes = makeMockRes();
      await routeNative(makeMockReq("GET", `/api/native/session/${sid}`), pRes, new URL(`http://127.0.0.1/api/native/session/${sid}`), `/api/native/session/${sid}`);
      const page = pRes.json();

      endRun(run);

      const evUrl = `/api/native/events?focus=${sid}&since=${encodeURIComponent(`${page.busBoot}.${page.busSeq}`)}&skipRunId=${encodeURIComponent(page.liveRunId)}`;
      sseRes = makeMockRes();
      await routeNative(makeMockReq("GET", evUrl), sseRes, new URL("http://127.0.0.1" + evUrl), "/api/native/events");

      let doc = { schemaEpoch: page.schemaEpoch, blocks: page.blocks };
      for (const x of sseRes.sseEvents()) doc = mod.applyNativePatch(doc, x.ev);

      const head = doc.blocks.find((b) => b.blockId === `live:${run.id}:a1:head`);
      const foot = doc.blocks.find((b) => b.blockId === `live:${run.id}:a1:foot`);
      assert.equal(head?.streaming, false, "run_end 后 head.streaming 必须转为 false");
      assert.ok(foot, "run_end 后必须生成 msg_footer");
    } finally {
      if (run.pendTimer) clearTimeout(run.pendTimer);
      RUNS.delete(run.id);
      sseRes?.destroy();
    }
  }

  fs.rmSync(file, { force: true });
  fs.rmSync(projDir, { recursive: true, force: true });
});

test("回归：/api/native/events 无论 focus 是否指向其他会话都必须透传 session_created", async () => {
  _resetNativeForTest();
  const run = {
    id: "r_sess_created_pt", sessionId: "sid-newly-created", cwd: CFG.workspace, text: "hi",
    startedAt: Date.now(), log: [], ended: false, pend: null, pendTimer: null,
  };
  RUNS.set(run.id, run);
  let sseOtherFocus = null;
  let sseBlankFocus = null;
  try {
    sseOtherFocus = makeMockRes();
    await routeNative(
      makeMockReq("GET", "/api/native/events?focus=sid-other-focused"),
      sseOtherFocus,
      new URL("http://127.0.0.1/api/native/events?focus=sid-other-focused"),
      "/api/native/events",
    );
    sseBlankFocus = makeMockRes();
    await routeNative(
      makeMockReq("GET", "/api/native/events"),
      sseBlankFocus,
      new URL("http://127.0.0.1/api/native/events"),
      "/api/native/events",
    );

    runEmit(run, { type: "session_created", sessionId: "sid-newly-created", runId: run.id, cwd: CFG.workspace });

    const hitOther = sseOtherFocus.sseEvents().find((x) => x.ev?.type === "session_created");
    const hitBlank = sseBlankFocus.sseEvents().find((x) => x.ev?.type === "session_created");
    assert.ok(hitOther, "focus 指向其他会话时也必须收到 session_created");
    assert.equal(hitOther.ev.sessionId, "sid-newly-created");
    assert.equal(hitOther.ev.runId, run.id);
    assert.ok(hitBlank, "无 focus（新对话页）时也必须收到 session_created");
    assert.equal(hitBlank.ev.sessionId, "sid-newly-created");
  } finally {
    if (run.pendTimer) clearTimeout(run.pendTimer);
    RUNS.delete(run.id);
    sseOtherFocus?.destroy();
    sseBlankFocus?.destroy();
  }
});
