// SSE 半开假活检测、/api/state busSeq 滞后恢复、resume:true 无遮罩静默补发与对称状态机行为级回归测试
import "../gw/config.mjs";
import { test, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";
import { chatViewSrc } from "./fixtures/chat-view-src.mjs";

const { BOOT, routeBus, publish } = await import("../gw/bus.mjs");
const { runEmit, flushPend, snapshot } = await import("../gw/queue.mjs");
const { RUNS } = await import("../gw/runs.mjs");

const HERE = path.dirname(fileURLToPath(import.meta.url));
const APP_DIR = path.join(HERE, "..", "web", "app");
const src01 = fs.readFileSync(path.join(APP_DIR, "01-core.js"), "utf8");
const src02 = chatViewSrc();
const src04 = fs.readFileSync(path.join(APP_DIR, "04-session-flow.js"), "utf8");

const cut = (src, from, to) => {
  const a = src.indexOf(from);
  const b = to ? src.indexOf(to, a) : src.length;
  assert.ok(a >= 0 && b > a, `切片边界不存在：${from} -> ${to}`);
  return src.slice(a, b);
};

const servers = [];
after(() => {
  RUNS.delete("sse-stall-run");
  RUNS.delete("sse-pend-run");
  for (const s of servers) { s.closeAllConnections?.(); s.close(); }
});

async function startBusServer() {
  const s = http.createServer((req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    return routeBus(req, res, u, u.pathname);
  });
  servers.push(s);
  await new Promise((r) => s.listen(0, "127.0.0.1", r));
  return s.address().port;
}

function connectSse(port, reqPath, pauseMs = 0) {
  const sock = net.connect(port, "127.0.0.1", () => sock.write(`GET ${reqPath} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n`));
  let buf = "", closed = false;
  sock.setEncoding("utf8");
  sock.on("data", (d) => { buf += d; });
  sock.on("close", () => { closed = true; });
  if (pauseMs) { sock.pause(); setTimeout(() => sock.resume(), pauseMs); }
  return {
    sock,
    got: () => buf,
    async wait(pred, ms = 10000) {
      const t0 = Date.now();
      while (!pred(buf)) {
        if (Date.now() - t0 > ms || closed) return false;
        await new Promise((r) => setTimeout(r, 15));
      }
      return true;
    },
  };
}

const flush = async () => { for (let i = 0; i < 8; i++) await Promise.resolve(); };

// ── 1. 后端：/api/state busBoot/busSeq、hello.catchup、run.lastEvAt 与边界分支 ────────

test("后端 /api/state 返回 busBoot/busSeq 且不污染 snapshot()，runEmit 与 flushPend 同步刷新 lastEvAt", async () => {
  const port = await startBusServer();
  const t0 = Date.now() - 5000;
  const run = { id: "sse-stall-run", text: "hi", sessionId: "s-lag", startedAt: t0, lastEvAt: t0, log: [], pend: null, pendTimer: null, ended: false, perms: null };
  RUNS.set(run.id, run);
  try {
    const snapRaw = snapshot();
    assert.equal("busSeq" in snapRaw, false, "snapshot() 本身不应夹带 busSeq，避免 publishState 差 1 偏移");
    assert.equal("busBoot" in snapRaw, false);

    const beforeAt = Date.now();
    runEmit(run, { type: "tool_use", id: "t1", name: "Read", input: { path: "/a" } });
    assert.ok(run.lastEvAt >= beforeAt, "runEmit 应同步刷新 run.lastEvAt");

    const r1 = await fetch(`http://127.0.0.1:${port}/api/state`);
    assert.equal(r1.status, 200);
    const s1 = await r1.json();
    assert.equal(s1.busBoot, BOOT);
    assert.equal(typeof s1.busSeq, "number");
    assert.ok(s1.busSeq >= 1);
    const runView = s1.runs.find((x) => x.id === run.id);
    assert.ok(runView && runView.lastEvAt >= beforeAt, "/api/state 的 runInfo 应带出 lastEvAt");

    // 40ms 攒批中的 delta 尚未 publish，/api/state 不主动冲刷；显式 flushPend 后 busSeq 递增且 lastEvAt 同步推进
    const seqBeforePend = s1.busSeq;
    runEmit(run, { type: "text_delta", text: "第一句" });
    const sMid = await (await fetch(`http://127.0.0.1:${port}/api/state`)).json();
    assert.equal(sMid.busSeq, seqBeforePend, "/api/state 只报已 publish 的真实 busSeq");
    await new Promise((r) => setTimeout(r, 15));
    const beforeFlush = Date.now();
    flushPend(run);
    assert.ok(run.lastEvAt >= beforeFlush, "flushPend 应刷新 lastEvAt");
    const sAfter = await (await fetch(`http://127.0.0.1:${port}/api/state`)).json();
    assert.equal(sAfter.busSeq, seqBeforePend + 1);
  } finally {
    flushPend(run);
    RUNS.delete(run.id);
  }
});

test("后端 /api/events?since= 覆盖 catchup=0/N、since>BUS.seq、boot 失配、异常 why 及环溢出回退", async () => {
  const port = await startBusServer();
  const c0 = connectSse(port, "/api/events");
  assert.ok(await c0.wait((b) => b.includes('"type":"sync"')));
  const syncMatch = /id: ([0-9a-z]+\.\d+)\ndata: \{"type":"sync"\}/.exec(c0.got());
  assert.ok(syncMatch, "首次连接 tail sync 必须保持既有 id+data 格式");
  const cursor0 = syncMatch[1];
  const seq0 = Number(cursor0.split(".")[1]);
  c0.sock.destroy();

  // 1) 无积压续传：catchup === 0
  const cZero = connectSse(port, `/api/events?since=${encodeURIComponent(cursor0)}&why=vis`);
  assert.ok(await cZero.wait((b) => b.includes('"type":"sync"')));
  const hZero = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(cZero.got())[1]);
  cZero.sock.destroy();
  assert.equal(hZero.resume, true);
  assert.equal(hZero.catchup, 0);
  assert.equal(hZero.busSeq, seq0);

  // 2) 制造 3 条积压事件再续传（含异常 why 参数过滤验证）：catchup === 3
  publish({ type: "tool_use", runId: "r-x", id: "u1", name: "Read", input: {} });
  publish({ type: "tool_result", runId: "r-x", id: "u1", ok: true, text: "done" });
  publish({ type: "text_delta", runId: "r-x", text: "ok" });

  const cCatch = connectSse(port, `/api/events?since=${encodeURIComponent(cursor0)}&why=bad%0ainjection`);
  assert.ok(await cCatch.wait((b) => b.includes('"type":"sync"')));
  const rawCatch = cCatch.got();
  cCatch.sock.destroy();
  const hCatch = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(rawCatch)[1]);
  assert.equal(hCatch.resume, true);
  assert.equal(hCatch.catchup, 3);
  assert.equal(hCatch.busSeq, seq0 + 3);
  assert.ok(rawCatch.includes('"type":"tool_use"'));
  assert.ok(rawCatch.includes('"type":"tool_result"'));
  assert.ok(rawCatch.includes('"type":"text_delta"'));

  // 3) 未来游标 since > BUS.seq：不得误判 resume:true
  const cFuture = connectSse(port, `/api/events?since=${encodeURIComponent(`${BOOT}.${seq0 + 999}`)}&why=lag`);
  assert.ok(await cFuture.wait((b) => b.includes('"type":"sync"')));
  const hFuture = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(cFuture.got())[1]);
  cFuture.sock.destroy();
  assert.equal(hFuture.resume, false);
  assert.equal("catchup" in hFuture, false);

  // 4) boot 不匹配：resume === false 且不带 catchup
  const cBoot = connectSse(port, "/api/events?since=oldboot0.1&why=boot");
  assert.ok(await cBoot.wait((b) => b.includes('"type":"sync"')));
  const hBoot = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(cBoot.got())[1]);
  cBoot.sock.destroy();
  assert.equal(hBoot.resume, false);
  assert.equal("catchup" in hBoot, false);

  // 5) 同一 BOOT 下超过 32MB 环被挤出 → 正确回退 resume:false
  const cBeforeOverflow = connectSse(port, "/api/events");
  assert.ok(await cBeforeOverflow.wait((b) => b.includes('"type":"sync"')));
  const curOverflow = /id: ([0-9a-z]+\.\d+)\ndata: \{"type":"sync"\}/.exec(cBeforeOverflow.got())[1];
  cBeforeOverflow.sock.destroy();
  const chunk = "a".repeat(4 << 20);
  for (let i = 0; i < 10; i++) publish({ type: "pad", i, chunk });
  const cEvicted = connectSse(port, `/api/events?since=${encodeURIComponent(curOverflow)}&why=lag`);
  assert.ok(await cEvicted.wait((b) => b.includes('"type":"sync"')));
  const hEvicted = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(cEvicted.got())[1]);
  cEvicted.sock.destroy();
  assert.equal(hEvicted.resume, false, "环挤出后同 boot 旧游标应回退全量重放");
  assert.equal("catchup" in hEvicted, false);
});

test("后端 v0.2.2 探活：hello 带 cid；/api/bus/ping 认得的连接回 attached 并在流上写 pong，断开或未知 cid 回 attached=false", async () => {
  const port = await startBusServer();
  const c = connectSse(port, "/api/events");
  assert.ok(await c.wait((b) => b.includes('"type":"sync"')));
  const hello = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(c.got())[1]);
  assert.match(hello.cid, new RegExp(`^${BOOT}-[0-9a-z]+$`), "hello 应下发本连接的 cid");

  const r1 = await (await fetch(`http://127.0.0.1:${port}/api/bus/ping?cid=${encodeURIComponent(hello.cid)}&n=7`)).json();
  assert.equal(r1.attached, true);
  assert.equal(typeof r1.writable, "number");
  assert.ok(await c.wait((b) => b.includes('data: {"type":"pong","n":7}')), "pong 应写在同一条事件流上");
  assert.ok(!/id: [^\n]*\ndata: \{"type":"pong"/.test(c.got()), "pong 不带 id，不推进续传游标");

  const r2 = await (await fetch(`http://127.0.0.1:${port}/api/bus/ping?cid=nope&n=1`)).json();
  assert.equal(r2.attached, false, "未知 cid → attached=false");
  const r3 = await (await fetch(`http://127.0.0.1:${port}/api/bus/ping?cid=${encodeURIComponent(hello.cid)}&n=abc%0a`)).json();
  assert.equal(r3.attached, true);
  assert.ok(await c.wait((b) => b.includes('data: {"type":"pong","n":0}')), "非法 n 归零，不能注入事件流");

  c.sock.destroy();
  let gone = false;
  for (let i = 0; i < 100 && !gone; i++) {
    await new Promise((r) => setTimeout(r, 20));
    gone = (await (await fetch(`http://127.0.0.1:${port}/api/bus/ping?cid=${encodeURIComponent(hello.cid)}&n=2`)).json()).attached === false;
  }
  assert.ok(gone, "连接断开后同一 cid 应回 attached=false（前端据此立刻 why=gone 重连）");

  const c2 = connectSse(port, "/api/events");
  assert.ok(await c2.wait((b) => b.includes('"type":"sync"')));
  const hello2 = JSON.parse(/data: (\{"type":"hello".*?)\n\n/s.exec(c2.got())[1]);
  assert.notEqual(hello2.cid, hello.cid, "每条连接的 cid 都不同");
  c2.sock.destroy();
});

test("后端 v0.2.2：心跳不排到背压 / 补发队列后面；why 白名单收录 gone / nohello", () => {
  const src = fs.readFileSync(path.join(HERE, "..", "gw", "bus.mjs"), "utf8");
  assert.match(src, /for \(const c of BUS\.clients\) if \(!c\.__q\) busWrite\(c, 'data: \{"type":"hb"\}/);
  assert.match(src, /BUS_WHY_RE = \/\^\(stall\|lag\|boot\|connecting\|vis\|gone\|nohello\)\$\//);
});

// ── 2. 前端：/api/state 滞后检测、游标前进防误杀、并发乱序、resumeTail 避让与看门狗 ───

function createBusHarness({ api = () => Promise.resolve({ runs: [] }), hidden = false, withEnsure = false } = {}) {
  let now = 1_000_000;
  let nextTimer = 1, nextInterval = 1;
  const timers = new Map();
  const intervals = new Map();
  const listeners = {};
  const created = [];
  const applied = [];
  const busEvents = [];
  const statuses = [];
  let endReplayCalls = 0, resetReplayCalls = 0, ensureCalls = 0;

  class FakeEventSource {
    constructor(url) {
      this.url = url;
      this.readyState = 0;
      this.closed = false;
      created.push(this);
    }
    close() { this.closed = true; this.readyState = 2; }
  }

  const srv = { connected: false, foreign: false, runs: [], queue: [], queueAll: [], intr: [], max: 3 };
  const view = { sessionId: "s-1", gen: 1, runIds: new Set(), cids: new Set(), cidRuns: new Map(), gwBoot: "" };
  const runViews = new Map();

  const box = {
    view, srv, runViews, runSid: new Map(), PERMS: new Map(),
    Set, Map, JSON, Math, Number, String, Array, Object, Boolean, encodeURIComponent,
    Date: { now: () => now },
    console: { error() {}, log() {} },
    document: { hidden, addEventListener: (name, fn) => { listeners[name] = fn; } },
    window: withEnsure ? { CCApp: { ensureGateway: () => { ensureCalls++; } } } : {},
    t: (s) => s,
    api,
    onBus: (ev) => busEvents.push(ev),
    setStatus: (s, k) => statuses.push([s, k]),
    applyState: (s) => { applied.push(s); srv.runs = s.runs || []; },
    statRun: null, statEl: { textContent: "" }, statLast: {}, statStop() {},
    permDone() {},
    busReplay: false,
    endReplay: () => { box.busReplay = false; endReplayCalls++; },
    resetReplayState: () => { box.busReplay = false; resetReplayCalls++; },
    EventSource: FakeEventSource,
    setTimeout: (fn, ms) => { const id = nextTimer++; timers.set(id, { id, fn, ms, at: now + ms, cleared: false }); return id; },
    clearTimeout: (id) => { const t = timers.get(id); if (t) t.cleared = true; },
    setInterval: (fn, ms) => { const id = nextInterval++; intervals.set(id, { id, fn, ms }); return id; },
    clearInterval: (id) => { intervals.delete(id); },
  };

  const code =
    cut(src04, "  let es = null, lastEventId", "  // ── 维护者通知") +
    "\nglobalThis.__h = { connectBus, abortHungBus, syncStateAndReconcile, reconcileRunViews, checkBusLag, clearBusLag, clearResumeTail, getState: () => ({ es, lastEventId, lastBusAt, busOpenAt, busDropped, lastStateSyncAt, busRetryN }) };";
  vm.runInNewContext(code, box);

  const runDueTimers = () => {
    let progressed = true;
    while (progressed) {
      progressed = false;
      for (const t of [...timers.values()]) {
        if (!t.cleared && t.at <= now) {
          t.cleared = true;
          progressed = true;
          t.fn();
        }
      }
    }
  };
  const tickWatchdog = () => {
    for (const iv of intervals.values()) iv.fn();
  };

  return {
    h: box.__h,
    box, srv, view, runViews, listeners, created, applied, busEvents, statuses, timers, intervals,
    endReplayCalls: () => endReplayCalls,
    resetReplayCalls: () => resetReplayCalls,
    ensureCalls: () => ensureCalls,
    advance(ms) { now += ms; runDueTimers(); },
    tickWatchdog,
  };
}

test("前端 checkBusLag：/api/state 发现 busSeq 领先且 1.5s 内游标纹丝不动 → 主动以 why=lag 续传重连", async () => {
  const f = createBusHarness({ api: () => Promise.resolve({ runs: [{ id: "r1", sessionId: "s-1" }], busBoot: "b1", busSeq: 15 }) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });
  assert.equal(f.h.getState().lastEventId, "b1.10");

  f.h.syncStateAndReconcile();
  await flush();
  assert.equal(f.created.length, 1, "确认窗内不应立刻误断 SSE");

  // 期间即使收到无 id 的心跳（m.lastEventId 仍为旧值 b1.10），游标未动仍应被判半开滞后
  f.advance(1000);
  es0.onmessage({ data: '{"type":"hb"}', lastEventId: "b1.10" });
  assert.equal(f.created.length, 1);

  f.advance(600);
  assert.equal(f.created.length, 2);
  assert.equal(f.created[1].url, "/api/events?since=b1.10&why=lag");
  assert.equal(f.h.getState().busDropped, true);
});

test("前端 checkBusLag：高吞吐 / writePaced 慢排空期间游标持续前进，即使 busSeq 不断抬高也绝不误杀健康 SSE", async () => {
  let serverSeq = 100;
  const f = createBusHarness({ api: () => Promise.resolve({ runs: [{ id: "r-other" }], busBoot: "b1", busSeq: serverSeq }) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.98" });

  // t=0: state 说 busSeq=100 > 98，开 1.5s 确认窗（起点 98）
  f.h.syncStateAndReconcile();
  await flush();
  assert.equal(f.created.length, 1);

  // t=1400ms: 健康 SSE 已推进到 118（早已超过起点 98），此时 state 又返回 120
  f.advance(1400);
  es0.onmessage({ data: '{"type":"text_delta","text":"a"}', lastEventId: "b1.118" });
  serverSeq = 120;
  f.h.syncStateAndReconcile();
  await flush();

  // t=1600ms（原窗口 1500ms 已过，但新窗口仅过 200ms）：不得误断！
  f.advance(200);
  assert.equal(f.created.length, 1, "游标持续前进时新目标必须重起完整确认窗，不得 100ms 后误杀");

  // t=2000ms: 游标继续从 118 推进到 119（哪怕尚未到 120，仍在健康流式消费）
  f.advance(400);
  es0.onmessage({ data: '{"type":"text_delta","text":"b"}', lastEventId: "b1.119" });
  f.advance(1200);   // 新窗口到期，但 nowCur.seq(119) > startSeq(118)
  assert.equal(f.created.length, 1, "确认窗内游标有推进即证明流健康，绝不误断");
});

test("前端 checkBusLag：busBoot 变化（网关重启但 SSE 假活）立即以 why=boot 重连", async () => {
  const f = createBusHarness({ api: () => Promise.resolve({ runs: [], busBoot: "b2", busSeq: 1 }) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });

  f.h.syncStateAndReconcile();
  await flush();
  assert.equal(f.created.length, 2, "boot 不一致应立刻重连，不必等确认窗");
  assert.equal(f.created[1].url, "/api/events?since=b1.10&why=boot");
});

test("前端 syncStateAndReconcile 并发乱序守卫：慢看门狗旧快照晚于回前台新请求到达时必须丢弃", async () => {
  const resolvers = [];
  const f = createBusHarness({ api: () => new Promise((r) => resolvers.push(r)) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });

  // 1) 看门狗发旧请求 A（未传 read）
  f.h.syncStateAndReconcile();
  // 2) 回前台触发 visibilitychange 发新请求 B（带 read，递增 stateSyncSeq）
  f.listeners.visibilitychange();
  assert.equal(resolvers.length, 2);

  // 3) 旧请求 A 先返回旧快照（runs=[]，busSeq=15）——必须被 stateSyncSeq 拦截，不得覆写 srv 或挂 lag 定时器
  resolvers[0]({ runs: [], busBoot: "b1", busSeq: 15 });
  await flush();
  assert.equal(f.applied.length, 0, "过期请求 A 必须被全局序号拦截");

  // 4) 新请求 B 返回最新态（runs=[r2]，busSeq=10）——正常生效
  resolvers[1]({ runs: [{ id: "r2" }], busBoot: "b1", busSeq: 10 });
  await flush();
  assert.equal(f.applied.length, 1);
  assert.equal(f.srv.runs[0].id, "r2");
  f.advance(2000);
  assert.equal(f.created.length, 1, "过期请求 A 不得残留滞后定时器");
});

test("前端 reconcileRunViews(2s) 与 why=lag 续传竞态：补发或建连在途时顺延收口，不误掐增量流降级整轮重放", async () => {
  const f = createBusHarness({ api: () => Promise.resolve({ runs: [], busBoot: "b1", busSeq: 20 }) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });

  let finished = 0;
  const rv = { startedAt: 100, out: 1, av: { finish() { finished++; }, empty: false }, timer: { stop() {} } };
  f.runViews.set("r1", rv);

  // t=0: /api/state 说 r1 已不在 runs 且 busSeq=20 领先 → 排 2000ms resumeTail + 1500ms checkBusLag
  f.h.syncStateAndReconcile();
  await flush();

  // t=1500ms: checkBusLag 触发增量续传 why=lag（此时 busOpenAt > 0，等待 hello/sync）
  f.advance(1500);
  assert.equal(f.created.length, 2);
  assert.equal(f.created[1].url, "/api/events?since=b1.10&why=lag");

  // t=2000ms: 原 resumeTail 到点，但增量重连正在进行中（busOpenAt > 0）→ 必须顺延，不得调 connectBus(false)
  f.advance(600);
  assert.equal(finished, 0, "增量续传在途时 resumeTail 不得强行收尾");
  assert.equal(f.created.length, 2, "不得掐断 why=lag 降级成全量 connectBus(false)");

  // 随后增量续传完成，补发里的 run_end 正常收掉 r1
  f.created[1].readyState = 1;
  f.created[1].onopen();
  f.created[1].onmessage({ data: '{"type":"sync"}', lastEventId: "b1.20" });
  f.runViews.set("r1", { startedAt: 100 });   // 模拟 onRunEnd 已正常落位
  f.advance(4000);
  assert.equal(finished, 0);
  assert.equal(f.created.length, 2, "已由增量 run_end 收口，不再触发整轮重放");
});

test("前端 checkBusLag 反向守卫：busReplay 中、空游标、切视图 view.gen 变化或切后台时均不误重连", async () => {
  const f = createBusHarness({ api: () => Promise.resolve({ runs: [], busBoot: "b1", busSeq: 20 }) });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();

  // 1) 首次重放尚未收到 sync，lastEventId 为空
  f.h.syncStateAndReconcile();
  await flush();
  f.advance(2000);
  assert.equal(f.created.length, 1, "空游标期间不得触发 lag 重连");

  // 2) 有游标但正处于 busReplay 中
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });
  f.box.busReplay = true;
  f.h.syncStateAndReconcile();
  await flush();
  f.advance(2000);
  assert.equal(f.created.length, 1, "busReplay 期间不得打断重放");

  // 3) 离开 busReplay 后触发确认窗，但在窗口内切走会话（view.gen++）
  f.box.busReplay = false;
  f.h.syncStateAndReconcile();
  await flush();
  f.view.gen++;
  f.advance(2000);
  assert.equal(f.created.length, 1, "view.gen 变化后旧确认窗必须作废");

  // 4) 切到后台取消待决确认窗
  f.h.syncStateAndReconcile();
  await flush();
  f.box.document.hidden = true;
  f.listeners.visibilitychange();
  f.advance(2000);
  assert.equal(f.created.length, 1, "进入后台后不得触发重连");
});

test("前端看门狗与断线对称自愈：CONNECTING/无首帧(>15s) 走统一退避与探测自愈，OPEN 静默先探活(>35s)再判卡死，8s 对账生效", async () => {
  let stateCalls = 0, statusProbes = 0;
  const f = createBusHarness({
    withEnsure: true,
    api: (p) => {
      if (p === "/api/status") { statusProbes++; return Promise.reject(new Error("down")); }
      stateCalls++;
      return Promise.resolve({ runs: [{ id: "r1" }], busBoot: "b1", busSeq: 10 });
    },
  });

  // 1) CONNECTING 卡死超过 15s：走 handleBusDrop → setConn(false)、probeGateway、FIND-037 退避(1.5s)再拨 why=connecting
  f.h.connectBus(true);
  assert.equal(f.created[0].readyState, 0);
  f.advance(14000);
  f.tickWatchdog();
  assert.equal(f.created.length, 1);
  f.advance(2000);
  f.tickWatchdog();
  await flush();
  assert.equal(f.srv.connected, false, "握手卡死必须切为断开态，状态栏不得假活");
  assert.equal(statusProbes, 1, "应调用 probeGateway 检测网关是否离线");
  assert.equal(f.h.getState().busRetryN, 1, "应纳入 FIND-037 指数退避计数");
  assert.equal(f.created.length, 1, "走 1.5s 退避重拨");
  f.advance(1500);
  assert.equal(f.created.length, 2);
  assert.equal(f.created[1].url, "/api/events?focus=s-1&why=connecting");

  // 2) 第二次又在 onopen 后（readyState=1）15s 没收到任何首帧（hello 缺失）：同样 15s 触发自愈并拉起 ensureGateway（断线已超 4s）
  const es1 = f.created[1];
  es1.readyState = 1;
  es1.onopen();   // onopen 清零 busRetryN/busDownAt，但保留 busOpenAt 等首帧
  assert.ok(f.h.getState().busOpenAt > 0, "未收到首帧前 busOpenAt 不得清零");
  f.advance(16000);
  f.tickWatchdog();
  await flush();
  assert.equal(f.srv.connected, false, "onopen 后无首帧卡死超 15s 必须断开自愈");
  f.advance(1500);
  assert.equal(f.created.length, 3);
  assert.equal(f.created[2].url, "/api/events?focus=s-1&why=nohello", "握手后无首帧单独记 why=nohello，不和流卡死混在一起");

  // 再次卡死 >4s 后触发 ensureGateway
  f.advance(16000);
  f.tickWatchdog();
  assert.equal(f.ensureCalls(), 1, "持续卡死超 4s 应触发宿主 ensureGateway 拉起服务");
  f.advance(3000);   // 第 2 档退避 3000ms
  assert.equal(f.created.length, 4);

  // 3) 正常连上并收到首帧后，活跃轮次每 8s 拉一次 /api/state；看得见的状态下静默超 35s 先探活，3s 内无一帧才 why=stall
  const es3 = f.created[3];
  es3.readyState = 1;
  es3.onopen();
  es3.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });
  assert.equal(f.h.getState().busOpenAt, 0, "收到首帧后清零 busOpenAt");
  f.runViews.set("r1", { av: { finish() {} }, startedAt: 1 });
  const beforeSync = stateCalls;
  f.advance(9000);
  f.tickWatchdog();
  await flush();
  assert.equal(stateCalls, beforeSync + 1, "活跃轮次超 8s 应触发周期 /api/state 对账");

  f.advance(17000);   // 距上次 onmessage 共 26s：旧版此处就砍连接，现在不动
  f.tickWatchdog();
  assert.equal(f.created.length, 4, "静默 26s（网关 10s 一次 hb，只丢了 2 次）不得砍连接");
  f.advance(10000);   // 共 36s：发起探活（老网关没有 cid，只能按到点判定）
  f.tickWatchdog();
  assert.equal(f.created.length, 4, "探针在途，先不重连");
  f.advance(3000);
  assert.equal(f.created.length, 5, "探活 3s 内一帧未到才判卡死");
  assert.equal(f.created[4].url, "/api/events?since=b1.10&why=stall&idle=36000");
});

test("前端 connectBus / onerror / visibilitychange 对称收尾：主动换连与断线均不残留 busReplay 与 busDropped", () => {
  const f = createBusHarness();
  f.h.connectBus(true);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();

  // 1) 补发中途 onerror → 立刻调用 endReplay()
  f.box.busReplay = true;
  es0.onerror();
  assert.equal(f.box.busReplay, false, "onerror 必须对称退出 busReplay");
  assert.equal(f.endReplayCalls(), 1);
  assert.equal(f.h.getState().busDropped, true);

  // 2) 切会话调 connectBus(false) → 清 busDropped 并调用 resetReplayState()
  f.box.busReplay = true;
  f.h.connectBus(false);
  assert.equal(f.box.busReplay, false, "connectBus(false) 必须对称清理重放态");
  assert.equal(f.resetReplayCalls(), 1);
  assert.equal(f.h.getState().busDropped, false, "主动切会话重连不应继承旧 busDropped");

  // 3) 活跃续连中主动 connectBus(true, 'stall') 替掉旧连接 → 对称 endReplay()
  const es1 = f.created[1];
  es1.readyState = 1;
  es1.onopen();
  es1.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.5" });
  f.box.busReplay = true;
  f.h.connectBus(true, "stall");
  assert.equal(f.box.busReplay, false);
  assert.equal(f.endReplayCalls(), 2);

  // 4) visibilitychange 切回前台：哪怕挂钟已过 26s，也不得按时间直接判死（后台冻住的时长不算）
  const es2 = f.created[2];
  es2.readyState = 1;
  es2.onopen();
  es2.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.6" });
  f.advance(26000);
  f.box.document.hidden = false;
  f.listeners.visibilitychange();
  f.advance(5000);
  assert.equal(f.created.length, 3, "回前台不按挂钟砍掉健康连接（v0.2.1 两天 94 次 why=stall 的根因）");
  // 5) 连接确实不在了（readyState 非 OPEN）：回前台立即 why=vis 续传
  es2.readyState = 2;
  f.listeners.visibilitychange();
  assert.equal(f.created.length, 4);
  assert.equal(f.created[3].url, "/api/events?since=b1.6&why=vis");
});

// ── 2b. v0.2.2 主动探活：回前台 / 久无消息时问网关 + 等 pong，不再按挂钟误杀 ─────────────

function probeHarness(pingReply = () => Promise.resolve({ attached: true })) {
  const pings = [];
  const f = createBusHarness({
    api: (p) => {
      if (p.startsWith("/api/bus/ping")) { pings.push(p); return pingReply(p); }
      return Promise.resolve({ runs: [], busBoot: "b1", busSeq: 10 });
    },
  });
  f.h.connectBus(false);
  const es0 = f.created[0];
  es0.readyState = 1;
  es0.onopen();
  es0.onmessage({ data: '{"type":"hello","cid":"c-1","resume":false}' });
  es0.onmessage({ data: '{"type":"sync"}', lastEventId: "b1.10" });
  return { f, es0, pings };
}
const hideFor = (f, ms) => {
  f.box.document.hidden = true;
  f.listeners.visibilitychange();
  f.advance(ms);
  f.box.document.hidden = false;
  f.listeners.visibilitychange();
};

test("探活：后台 60s 回前台，缓冲事件在 3s 内派发 → 健康连接不重连", async () => {
  const { f, es0, pings } = probeHarness();
  hideFor(f, 60000);
  await flush();
  assert.equal(pings.length, 1, "回前台应发一次探针");
  assert.match(pings[0], /^\/api\/bus\/ping\?cid=c-1&n=\d+$/);
  f.advance(800);
  es0.onmessage({ data: '{"type":"text_delta","text":"后台攒着的"}', lastEventId: "b1.11" });
  f.advance(5000);
  assert.equal(f.created.length, 1, "收到任何一帧即证明存活，不得重连");
  assert.equal(f.h.getState().busDropped, false);
});

test("探活：回前台收到 pong（空闲无新事件）→ 不重连；pong 不进 onBus", async () => {
  const { f, es0 } = probeHarness();
  const before = f.busEvents.length;
  hideFor(f, 120000);
  await flush();
  es0.onmessage({ data: '{"type":"pong","n":1}' });
  f.advance(5000);
  assert.equal(f.created.length, 1, "空闲连接 pong 回来即健康（旧版 catchup=0 也照砍）");
  assert.equal(f.busEvents.length, before, "pong 是探活内部帧，不派发给业务");
});

test("探活：网关说 attached=false → 立刻 why=gone 续传；3s 无一帧 → why=stall", async () => {
  const g = probeHarness(() => Promise.resolve({ attached: false }));
  hideFor(g.f, 30000);
  await flush();
  assert.equal(g.f.created.length, 2, "网关那头已丢连接，不等 3s");
  assert.match(g.f.created[1].url, /^\/api\/events\?since=b1\.10&why=gone&idle=\d+$/);
  assert.equal(g.f.h.getState().busDropped, true);

  const s = probeHarness(() => new Promise(() => {}));
  hideFor(s.f, 30000);
  await flush();
  s.f.advance(2900);
  assert.equal(s.f.created.length, 1);
  s.f.advance(200);
  assert.equal(s.f.created.length, 2, "3s 内无 pong 也无任何帧 → 判卡死");
  assert.match(s.f.created[1].url, /why=stall&idle=\d+$/);
});

test("探活：探针在途时切回后台 → 作废，不在后台重连；同一时刻只有一个探针", async () => {
  const { f, pings } = probeHarness(() => new Promise(() => {}));
  hideFor(f, 30000);
  f.listeners.visibilitychange();          // 重复的 visible 事件不叠探针
  await flush();
  assert.equal(pings.length, 1);
  f.box.document.hidden = true;
  f.listeners.visibilitychange();
  f.advance(10000);
  assert.equal(f.created.length, 1, "后台不得因旧探针到点而重连");
});

test("探活：看得见的时间才计入空闲——回前台后 30s 无消息不探，超过 35s 才探", async () => {
  const { f, pings } = probeHarness(() => new Promise(() => {}));
  f.srv.connected = true;
  hideFor(f, 600000);                       // 后台 10 分钟
  await flush();
  f.box.onBus = () => {};
  f.created[0].onmessage({ data: '{"type":"pong","n":1}' });   // 回前台那次探活通过
  const n0 = pings.length;
  f.advance(30000);
  f.tickWatchdog();
  assert.equal(pings.length, n0, "回前台后只过了 30s，不得探活");
  f.advance(6000);
  f.tickWatchdog();
  await flush();
  assert.equal(pings.length, n0 + 1, "看得见的空闲超过 35s 才探活");
});

// ── 3. 前端：resume:true 无遮罩静默追赶 + TextBlock + ToolBlock + onRunEnd + calmStatus ─

test("前端 onHello resume:true 追赶：无遮罩 busReplay、TextBlock 批量落位、onRunEnd 不覆写忙碌态、calmStatus 不盖具体状态", () => {
  let maskAdds = 0, scrollCalls = 0, syncPermsCalls = 0, ctxUpdates = 0, loadSessCalls = 0, srCalls = 0;
  let timerId = 1, rafId = 1;
  const timers = new Map();
  const liveClasses = new Set();
  const statusLog = [];

  const makeEl = () => ({
    className: "",
    innerHTML: "",
    textContent: "",
    isConnected: true,
    children: [],
    dataset: {},
    style: {},
    classList: {
      add(c) { if (c === "replaying") maskAdds++; liveClasses.add(c); },
      remove(c) { liveClasses.delete(c); },
      contains(c) { return liveClasses.has(c); },
    },
    append(...kids) { this.children.push(...kids); },
    appendChild(child) { this.children.push(child); return child; },
    remove() {},
    querySelectorAll() { return []; },
  });

  const liveEl = makeEl();
  const chatEl = { scrollHeight: 1000, clientHeight: 500, scrollTop: 0, querySelectorAll() { return []; } };

  const code = `
    let busReplay = false, busCatchup = false, stick = true, touching = false, scrollRaf = 0, progTop = -1;
    let helloCount = 0, uiTag = "t1", busDropped = false;
    let statRun = null;
    const statLast = {};
    const statEl = { textContent: "" };
    const REPLAY_FLUSH = new Set();
    const CHAT_BLOCKS = new Set();
    const PERMS = new Map();
    const runViews = new Map();
    const runSid = new Map();
    const STREAM_TICK = 33, STREAM_STEPS = 8;
    const view = { sessionId: "s1", gen: 1, gwBoot: "b1", runIds: new Set(["r1", "r2"]), cids: new Set(), cidRuns: new Map() };
    const state = { serverStatus: { ok: true }, ctxUsed: 0, ctxTotal: 100000, caps: { slashCommands: ["x"] } };
    const srv = { connected: true, run: null, runs: [] };
    const isBusy = () => !!srv.run && !srv.run.idle;
    const idleStatus = (n) => "idle:" + n;
    const trackChatBlock = (b) => { CHAT_BLOCKS.add(b); return b; };
    const applyState = (s) => {
      srv.runs = s.runs || [];
      srv.run = srv.runs.find((x) => x.sessionId === view.sessionId) || null;
      if (!busReplay) syncLivePerms();
    };
    const updateCtx = (u, tot) => { ctxUpdates++; state.ctxUsed = u; if (tot) state.ctxTotal = tot; };
    const syncCtxPhase = () => {};
    const syncLivePerms = () => { if (busReplay) return; syncPermsCalls++; };
    const resetView = () => { throw new Error("resume:true 不应触发 resetView"); };
    const safeSplit = () => -1;
    const renderMd = (s) => s;
    const enhanceMd = () => {};
    const setHtml = (el, h) => { el.innerHTML = h; };
    const streamTail = (el, s) => { el.innerHTML = renderMd(s); };
    const t = (s, v) => v ? s.replace("{n}", v.n) : s;
    const esc = (s) => String(s);
    const CSS = { escape: (s) => String(s) };
    const permDone = () => {};
    const statStop = () => {};
    const statBits = () => "";
    const statSave = () => {};
    const agStopAll = () => {};
    const srSay = () => { srCalls++; };
    const trimLive = () => {};
    const loadSessions = () => { loadSessCalls++; };
    const loadCaps = () => {};
    const belongs = () => true;
    ${cut(src02, "  function TextBlock(", "  function ThinkBlock(")}
    ${cut(src04, "  let replayCtx = null", "  function updateCtx(")}
    ${cut(src04, "  function onHello(", "  // 这一轮画出来的消息记下 run 号")}
    ${cut(src04, "  function onRunEnd(", "  // ── 忙闲与排队")}
    globalThis.__r = {
      onHello, endReplay, liveCtx, TextBlock, onRunEnd, calmStatus, srv, runViews, PERMS,
      state: () => ({ busReplay, busCatchup, replayCtx, mask: liveClasses.has("replaying"), flushSize: REPLAY_FLUSH.size }),
    };
  `;

  const box = {
    Set, Map, Math, Number, String, Array, Object, Date, Error,
    // 先按「页面在后台」跑：后台 / 积压很大时增量续传仍按批一次落位（v0.2.2 前的行为），第 6 步再切到前台验证平滑追赶
    document: { hidden: true, createElement: () => makeEl() },
    liveEl, chatEl,
    scrollDown: () => { scrollCalls++; },
    setTimeout: (fn, ms) => { const id = timerId++; timers.set(id, { fn, ms }); return id; },
    clearTimeout: (id) => { timers.delete(id); },
    requestAnimationFrame: () => rafId++,
    cancelAnimationFrame: () => {},
    statusLog,
    setStatus: (txt, kind) => statusLog.push([txt, kind]),
    liveClasses,
    get ctxUpdates() { return ctxUpdates; }, set ctxUpdates(v) { ctxUpdates = v; },
    get syncPermsCalls() { return syncPermsCalls; }, set syncPermsCalls(v) { syncPermsCalls = v; },
    get scrollCalls() { return scrollCalls; }, set scrollCalls(v) { scrollCalls = v; },
    get loadSessCalls() { return loadSessCalls; }, set loadSessCalls(v) { loadSessCalls = v; },
    get srCalls() { return srCalls; }, set srCalls(v) { srCalls = v; },
  };
  vm.runInNewContext(code, box);
  const r = box.__r;

  // 1) 假设之前遗留了 .replaying 遮罩，收到 resume:true + catchup:5 时应清除遮罩并开启无遮罩 busReplay
  liveClasses.add("replaying");
  r.onHello({ type: "hello", boot: "b1", resume: true, catchup: 5, uiTag: "t1", runs: [{ id: "r2", sessionId: "s1", idle: false }] });
  assert.equal(r.state().busReplay, true, "有积压事件时应开启 busReplay 静默追赶");
  assert.equal(maskAdds, 0, "resume 追赶不得加 .replaying 遮罩造成闪屏");
  assert.equal(r.state().mask, false, "应清除可能残留的 .replaying 遮罩");
  assert.equal(syncPermsCalls, 0, "追赶期间 syncLivePerms 应延迟到 sync 落位");
  assert.deepEqual(statusLog[statusLog.length - 1], ["生成中…", "live"]);

  // 2) 追赶期间：TextBlock 直追全长进 REPLAY_FLUSH；上下文攒批；旧轮 r1 的 run_end 到达时，
  //    因下一轮 r2 已在跑（isBusy()），状态栏不得被盖回「就绪」，且 loadSessions/srSay 延后合并
  const tb = r.TextBlock(makeEl(), true);
  tb.append("第一段");
  tb.append("第二段");
  r.liveCtx(12000, 100000);
  r.liveCtx(18000, 100000);
  r.runViews.set("r1", { startedAt: 1, out: 10, av: { finish() {} }, timer: { stop() {} } });
  r.onRunEnd({ runId: "r1", sessionId: "s1", at: 200 });
  assert.deepEqual(statusLog[statusLog.length - 1], ["生成中…", "live"], "追赶期旧轮 run_end 不得把忙碌态盖成「就绪」");
  assert.equal(srCalls, 0, "追赶期不播报历史轮次读屏");
  assert.equal(loadSessCalls, 0, "追赶期不逐条 loadSessions，等 endReplay 合并一次");
  assert.equal(ctxUpdates, 0);
  assert.equal(r.state().flushSize, 1);

  // 3) 收到尾帧 sync → endReplay 一次刷出正文、用量落定、补齐权限卡、合并调用一次 loadSessions
  r.endReplay();
  assert.equal(r.state().busReplay, false);
  assert.equal(r.state().flushSize, 0);
  assert.equal(tb.el.children[1].innerHTML, "第一段第二段");
  assert.equal(ctxUpdates, 1, "多次 liveCtx 合并为 1 次 updateCtx");
  assert.equal(syncPermsCalls, 1, "endReplay 后统一补齐待确认卡");
  assert.equal(loadSessCalls, 1, "追赶期收尾事件在 endReplay 合并刷新一次会话列表");

  // 4) calmStatus 在有待确认权限 / 后台任务 / 别会话在跑时不得用「已连接」盖掉具体状态
  statusLog.length = 0;
  r.srv.runs = [{ id: "r3", sessionId: "s1", idle: true, bg: 2, perms: [] }];
  r.srv.run = r.srv.runs[0];
  r.calmStatus("已连接");
  assert.deepEqual(statusLog[statusLog.length - 1], ["idle:2", "ok"], "后台任务态不得被「已连接」覆盖");

  statusLog.length = 0;
  r.srv.runs = [{ id: "r4", sessionId: "s-other", idle: false, perms: [{ id: "p1" }] }];
  r.srv.run = null;
  r.calmStatus("已连接");
  assert.equal(statusLog.length, 0, "存在待确认项时 calmStatus 不得覆盖状态栏");

  // 5) 若之前残留了 busReplay=true，收到 resume:true + catchup:0 应主动收口
  r.onHello({ type: "hello", boot: "b1", resume: true, catchup: 2, uiTag: "t1", runs: [] });
  assert.equal(r.state().busReplay, true);
  r.onHello({ type: "hello", boot: "b1", resume: true, catchup: 0, uiTag: "t1", runs: [] });
  assert.equal(r.state().busReplay, false, "catchup=0 时应清理残留 busReplay");

  // 6) v0.2.2：页面看得见、积压不多的增量续传 → busCatchup：其余仍按重放规矩，正文不攒批、照常吐字追平
  box.document.hidden = false;
  r.onHello({ type: "hello", boot: "b1", resume: true, catchup: 20, uiTag: "t1", runs: [] });
  assert.equal(r.state().busReplay, true, "仍处于重放态：动效、权限卡、状态栏照旧压住");
  assert.equal(r.state().busCatchup, true, "前台小积压走平滑追赶");
  assert.equal(maskAdds, 0, "平滑追赶同样无遮罩");
  const tb2 = r.TextBlock(makeEl(), true);
  tb2.append("断线期间漏掉的一大段正文");
  assert.equal(r.state().flushSize, 0, "平滑追赶时正文不进 REPLAY_FLUSH（不等 sync 一次砸出）");
  assert.ok([...timers.values()].some((x) => x.ms === 33), "正文按 STREAM_TICK 匀速吐字");
  r.endReplay();
  assert.equal(r.state().busReplay, false);
  assert.equal(r.state().busCatchup, false, "sync 收尾时 busCatchup 对称清零");

  // 7) 积压超过上限（长时间断开）：即使在前台也按批一次落位
  r.onHello({ type: "hello", boot: "b1", resume: true, catchup: 401, uiTag: "t1", runs: [] });
  assert.equal(r.state().busCatchup, false, "大积压不逐字追");
  const tb3 = r.TextBlock(makeEl(), true);
  tb3.append("很长的补发");
  assert.equal(r.state().flushSize, 1, "大积压正文仍攒到 sync 一次画");
  r.endReplay();
});
