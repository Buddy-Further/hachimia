// 专项 1（后台静默 / 子代理活性与收口）+ 专项 2（Wave 1 四路红队复查 P0/P1/P2）行为级回归测试（Meta-Law D）
import "../gw/config.mjs";
import { test, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import vm from "node:vm";
import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { CFG } from "../gw/config.mjs";
import {
  closeAllAcpClients,
  closeAcpSession,
  discoverSubagentBindings,
  getAcpIdleRuns,
  getAcpPoolBg,
  runAcpTurn,
} from "../gw/acp.mjs";
import { projectRisks } from "../gw/projtrust.mjs";
import { _setSealed } from "../gw/edition.mjs";
import { memoryDir, sealMemoryCheck } from "../gw/seal.mjs";
import { tasksOf } from "../gw/tasks.mjs";
import { _ucReset, ucAfterRun, ucAppBegin, ucAppWrote, ucBeforeRun, ucKeep, ucPending } from "../gw/userconf.mjs";
import { chatViewSrc } from "./fixtures/chat-view-src.mjs";

const TESTS_DIR = path.dirname(fileURLToPath(import.meta.url));
const GW = path.join(TESTS_DIR, "..", "gw");
const WEB_APP = path.join(TESTS_DIR, "..", "web", "app");
const tmpDir = fs.mkdtempSync(path.join(CFG.workspace, "w1-bg-reaudit-"));

after(() => {
  closeAllAcpClients();
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

function makeSubEnv(home, extra = {}) {
  const clean = Object.fromEntries(Object.entries(process.env).filter(([k]) => !/^(CCAPP_|CLAUDE_CODE_|ANTHROPIC_)/.test(k)));
  return {
    ...clean,
    HOME: home,
    CCAPP_HOME: home,
    CCAPP_WORKSPACE: path.join(home, "ws"),
    CCAPP_PREFIX: "",
    CCAPP_TEST: "1",
    ...extra,
  };
}

function runSub(home, code, extraEnv = {}) {
  const r = spawnSync(process.execPath, ["--input-type=module", "-e", code], {
    env: makeSubEnv(home, extraEnv),
    encoding: "utf8",
    timeout: 30000,
  });
  return { rc: r.status, out: (r.stdout || "").trim(), err: r.stderr || "" };
}

async function waitFor(pred, ms = 6000) {
  const t0 = Date.now();
  while (Date.now() - t0 < ms) {
    if (pred()) return true;
    await new Promise((r) => setTimeout(r, 40));
  }
  return Boolean(pred());
}

// ── 1. 专项 1：discoverSubagentBindings 强校验 + 空闲池活性刷新 + 自动收口 ──────────
test("专项1：空 rawOutput 子代理经父/子 transcript 强校验绑定（拒跨会话）、空闲池刷新 bytes/lastActiveAt 并自动对账收口", { timeout: 15000 }, async () => {
  const brainDir = path.join(tmpDir, "brain-sub-bind");
  const sid = "11111111-1111-4111-8111-111111111111";
  const c1 = "22222222-2222-4222-8222-222222222222";
  const c2 = "33333333-3333-4333-8333-333333333333";
  const cForeign = "44444444-4444-4444-8444-444444444444";
  const otherParent = "99999999-9999-4999-8999-999999999999";

  const parentLogDir = path.join(brainDir, sid, ".system_generated", "logs");
  fs.mkdirSync(parentLogDir, { recursive: true });
  const parentLog = path.join(parentLogDir, "transcript.jsonl");

  const mkChild = (cid, sender, prompt) => {
    const d = path.join(brainDir, cid, ".system_generated", "logs");
    fs.mkdirSync(d, { recursive: true });
    const f = path.join(d, "transcript.jsonl");
    fs.writeFileSync(f, JSON.stringify({
      source: "SYSTEM",
      type: "SYSTEM_MESSAGE",
      content: `[Message] timestamp=2026-11-28T16:00:00Z sender=${sender} priority=HIGH content=${prompt}`,
    }) + "\n");
    return f;
  };
  const f1 = mkChild(c1, sid, "Audit security boundary in gateway");
  const f2 = mkChild(c2, sid, "Audit frontend CSS and i18n");
  mkChild(cForeign, otherParent, "Audit security boundary in gateway");

  // 直接单测 discoverSubagentBindings 的跨会话防误绑
  const agentsMap = new Map([
    ["tc-1", { id: "tc-1", convId: null, logPath: null, kind: "agent", name: "Security Auditor", prompt: "Audit security boundary in gateway", status: "running", startedAt: 100 }],
    ["tc-2", { id: "tc-2", convId: null, logPath: null, kind: "agent", name: "Frontend Auditor", prompt: "Audit frontend CSS and i18n", status: "running", startedAt: 200 }],
  ]);
  const byConv = new Map();
  const bgMap = new Map([
    ["tc-1", { id: "tc-1", type: "agent", desc: "Security Auditor", startedAt: 100, observable: false, lastActiveAt: 0 }],
    ["tc-2", { id: "tc-2", type: "agent", desc: "Frontend Auditor", startedAt: 200, observable: false, lastActiveAt: 0 }],
  ]);
  fs.writeFileSync(parentLog, [
    JSON.stringify({ source: "MODEL", type: "GENERIC", status: "DONE", content: `Created the following subagent:\n{"conversationId":"${cForeign}","logAbsoluteUri":"file://${path.join(brainDir, cForeign, ".system_generated", "logs", "transcript.jsonl")}"}` }),
    JSON.stringify({ source: "MODEL", type: "GENERIC", status: "DONE", content: `Created the following subagent:\n{"conversationId":"${c1}","logAbsoluteUri":"file://${f1}"}` }),
    JSON.stringify({ source: "MODEL", type: "GENERIC", status: "DONE", content: `Created the following subagent:\n{"conversationId":"${c2}","logAbsoluteUri":"file://${f2}"}` }),
  ].join("\n") + "\n");

  const bound = discoverSubagentBindings({ sessionId: sid, brainDir, agents: agentsMap, byConv, bgTasks: bgMap });
  assert.equal(bound, true);
  assert.equal(agentsMap.get("tc-1").convId, c1, "不得误绑外会话同 Prompt 的子代理 cForeign");
  assert.equal(agentsMap.get("tc-2").convId, c2);
  assert.equal(bgMap.get("tc-1").logPath, f1);
  assert.equal(bgMap.get("tc-2").logPath, f2);

  // 端到端 mock agy acp：主轮启动 2 个 rawOutput="" 的子代理后结束入池，验证：
  // 1) 未绑定前 observable=false & lastActiveAt=0 & tool_result.isBgLaunch=true；
  // 2) 入池后父 transcript 落盘 + 子日志写入时，空闲池 armPoolBgWatch 自动刷新 bytes/lastActiveAt；
  // 3) 子代理 1 写完末帧交卷后，空闲池自动摘除子代理 1 而保留仍在跑的子代理 2。
  const e2eSid = "55555555-5555-4555-8555-555555555555";
  const ec1 = "66666666-6666-4666-8666-666666666666";
  const ec2 = "77777777-7777-4777-8777-777777777777";
  const mockBin = path.join(tmpDir, "mock-agy-pool-watch.mjs");
  fs.writeFileSync(mockBin, `
import readline from "node:readline";
const rl = readline.createInterface({ input: process.stdin });
const send = (o) => process.stdout.write(JSON.stringify(o) + "\\n");
rl.on("line", (line) => {
  const msg = JSON.parse(line);
  if (msg.method === "initialize") return send({ jsonrpc: "2.0", id: msg.id, result: { protocolVersion: 1, agentCapabilities: {} } });
  if (msg.method === "session/new") return send({ jsonrpc: "2.0", id: msg.id, result: { sessionId: ${JSON.stringify(e2eSid)} } });
  if (msg.method === "session/prompt") {
    for (const [id, role, prompt] of [
      ["sub_call_1", "Security Auditor", "Inspect security"],
      ["sub_call_2", "Docs Auditor", "Inspect docs"],
    ]) {
      send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(e2eSid)}, update: {
        sessionUpdate: "tool_call", toolCallId: id, title: "invoke_subagent",
        rawInput: { TypeName: "research", Role: role, Prompt: prompt }, status: "in_progress",
      } } });
      send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(e2eSid)}, update: {
        sessionUpdate: "tool_call_update", toolCallId: id, status: "completed", rawOutput: "",
      } } });
    }
    send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(e2eSid)}, update: {
      sessionUpdate: "agent_message_chunk", content: { type: "text", text: "已并行派发两路审查。" },
    } } });
    send({ jsonrpc: "2.0", id: msg.id, result: { stopReason: "end_turn" } });
  }
});
`, { mode: 0o755 });

  const evs = [];
  const bgHistory = [];
  try {
    const res = await runAcpTurn({
      bin: process.execPath,
      args: [mockBin],
      cwd: tmpDir,
      env: { ...process.env },
      prompt: "run 2 subagents",
      run: { id: "r-pool-watch", bgList: [], bgTasks: 0 },
      emit: (e) => evs.push(e),
      onBgChange: (list) => bgHistory.push(list.map((x) => ({ ...x }))),
      brainDir,
      activeBgPollMs: 80,
      keepAlive: true,
    });
    assert.equal(res.ok, true, res.error || "");
    const tr1 = evs.find((e) => e.type === "tool_result" && e.id === "sub_call_1");
    assert.equal(tr1?.isBgLaunch, true, "空 rawOutput 的 invoke_subagent 应标记 isBgLaunch=true");
    const initBg = getAcpPoolBg(e2eSid);
    assert.equal(initBg.length, 2);
    assert.equal(initBg[0].observable, false, "未绑定日志前 observable 应为 false");
    assert.equal(initBg[0].lastActiveAt, 0, "未绑定日志前 lastActiveAt 应为 0（不误报静默）");

    // 模拟入池空闲期间父/子 transcript 落盘
    const ef1 = mkChild(ec1, e2eSid, "Inspect security");
    const ef2 = mkChild(ec2, e2eSid, "Inspect docs");
    const eParentDir = path.join(brainDir, e2eSid, ".system_generated", "logs");
    fs.mkdirSync(eParentDir, { recursive: true });
    fs.writeFileSync(path.join(eParentDir, "transcript.jsonl"), [
      JSON.stringify({ source: "MODEL", type: "GENERIC", status: "DONE", content: `Created the following subagent:\n{"conversationId":"${ec1}","logAbsoluteUri":"file://${ef1}"}` }),
      JSON.stringify({ source: "MODEL", type: "GENERIC", status: "DONE", content: `Created the following subagent:\n{"conversationId":"${ec2}","logAbsoluteUri":"file://${ef2}"}` }),
    ].join("\n") + "\n");

    const observedOk = await waitFor(() => {
      const cur = getAcpPoolBg(e2eSid);
      return cur.length === 2 && cur.every((x) => x.observable && x.bytes > 0 && x.lastActiveAt > 0);
    }, 3000);
    assert.equal(observedOk, true, "空闲池 armPoolBgWatch 应自动绑定子代理并刷新 observable/bytes/lastActiveAt");

    // 节流窗口（3.5s）内追加日志后，poolBgDirty 必须在窗口放开时补推 onBgChange，不得丢弃更新
    const bytesBefore = getAcpPoolBg(e2eSid).find((x) => x.id === "sub_call_2").bytes;
    fs.appendFileSync(ef2, JSON.stringify({ source: "MODEL", type: "GENERIC", content: "progress-".repeat(60) }) + "\n");
    const flushedGrowth = await waitFor(
      () => bgHistory.some((snap) => snap.some((x) => x.id === "sub_call_2" && x.bytes > bytesBefore)),
      5500,
    );
    assert.equal(flushedGrowth, true, "节流窗口内产生的字节增长必须在窗口期满后由 poolBgDirty 补推到 onBgChange");

    // 子代理 1 写完交卷（发给父会话 send_message + 末帧 DONE），子代理 2 仍在跑
    fs.appendFileSync(ef1, JSON.stringify({
      source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE",
      tool_calls: [{ name: "send_message", args: { Recipient: e2eSid, Message: "done" } }],
    }) + "\n" + JSON.stringify({
      source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", content: "Security audit complete.",
    }) + "\n");

    const settledOne = await waitFor(() => getAcpPoolBg(e2eSid).length === 1, 3000);
    assert.equal(settledOne, true, "子代理 1 交卷后空闲池应及时摘除它而保留仍在跑的子代理 2");
    assert.equal(getAcpPoolBg(e2eSid)[0].id, "sub_call_2");
  } finally {
    closeAcpSession(e2eSid, { immediate: true });
  }
});

// ── 2. 专项 1：oneShot 定时器触发不误杀无关在跑任务 + idleRun 非枚举 log 重放 + run_workflow 不双挂 ──
test("专项1：oneShot 定时器触发不误结无关子代理，idleRun 带非枚举 log 供重连重放，且 run_workflow 不双挂", { timeout: 15000 }, async () => {
  const brainDir = path.join(tmpDir, "brain-oneshot-wf");
  const sid = "88888888-8888-4888-8888-888888888888";
  const taskDir = path.join(brainDir, sid, ".system_generated", "tasks");
  fs.mkdirSync(taskDir, { recursive: true });
  const wfLog = path.join(taskDir, "task-7.log");

  const mockBin = path.join(tmpDir, "mock-agy-oneshot-wf.mjs");
  fs.writeFileSync(mockBin, `
import fs from "node:fs";
import readline from "node:readline";
const rl = readline.createInterface({ input: process.stdin });
const send = (o) => process.stdout.write(JSON.stringify(o) + "\\n");
rl.on("line", (line) => {
  const msg = JSON.parse(line);
  if (msg.method === "initialize") return send({ jsonrpc: "2.0", id: msg.id, result: { protocolVersion: 1, agentCapabilities: {} } });
  if (msg.method === "session/new") return send({ jsonrpc: "2.0", id: msg.id, result: { sessionId: ${JSON.stringify(sid)} } });
  if (msg.method === "session/prompt") {
    // 1) run_workflow 并立刻落盘 task-7.log（测试不双挂）
    send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(sid)}, update: {
      sessionUpdate: "tool_call", toolCallId: "wf_1", title: "run_workflow",
      rawInput: { Description: "Parallel review workflow" }, status: "in_progress",
    } } });
    fs.writeFileSync(${JSON.stringify(wfLog)}, "workflow started\\n");
    // 2) 一次性 schedule(TimerCondition="any")
    send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(sid)}, update: {
      sessionUpdate: "tool_call", toolCallId: "tm_1", title: "schedule",
      rawInput: { DurationSeconds: 60, Prompt: "Check status", TimerCondition: "any" }, status: "in_progress",
    } } });
    send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(sid)}, update: {
      sessionUpdate: "tool_call_update", toolCallId: "tm_1", status: "completed", rawOutput: "TaskId: ${sid}/task-8",
    } } });
    setTimeout(() => {
      send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(sid)}, update: {
        sessionUpdate: "tool_call_update", toolCallId: "wf_1", status: "completed", rawOutput: "Tool is running in the background",
      } } });
      send({ jsonrpc: "2.0", id: msg.id, result: { stopReason: "end_turn" } });
      // 入池后触发一次性定时器唤醒（无 workflow 完结证据）
      setTimeout(() => {
        send({ jsonrpc: "2.0", method: "session/update", params: { sessionId: ${JSON.stringify(sid)}, update: {
          sessionUpdate: "agent_message_chunk", content: { type: "text", text: "定时器 Check status 已触发，继续等待工作流。" },
        } } });
      }, 120);
    }, 140);
  }
});
`, { mode: 0o755 });

  try {
    const res = await runAcpTurn({
      bin: process.execPath,
      args: [mockBin],
      cwd: tmpDir,
      env: { ...process.env },
      prompt: "start wf and timer",
      run: { id: "r-wf-tm", bgList: [], bgTasks: 0 },
      emit: () => {},
      brainDir,
      activeBgPollMs: 40,
      keepAlive: true,
    });
    assert.equal(res.ok, true, res.error || "");
    const beforeBurst = getAcpPoolBg(sid);
    const wfs = beforeBurst.filter((x) => x.type === "workflow");
    assert.equal(wfs.length, 1, `run_workflow 不得双挂，实得: ${JSON.stringify(beforeBurst)}`);
    assert.equal(wfs[0].id, "wf_1");
    assert.equal(wfs[0].taskId, `${sid}/task-7`);
    assert.equal(wfs[0].observable, true);

    // 捕获进行中的 idleRun，验证非枚举 log 存在且不污染 JSON 序列化
    let sawIdleLog = false;
    let sawNoLogInJson = false;
    const sawIdle = await waitFor(() => {
      const ir = getAcpIdleRuns().find((r) => r.sessionId === sid);
      if (ir && Array.isArray(ir.log) && ir.log.some((e) => e.type === "text_delta")) {
        sawIdleLog = true;
        sawNoLogInJson = !("log" in JSON.parse(JSON.stringify(ir)));
        return true;
      }
      return false;
    }, 3000);
    assert.equal(sawIdle && sawIdleLog && sawNoLogInJson, true, "idleRun 应挂非枚举 log 供 !resume 重连重放且不污染 snapshot JSON");

    // 等 idleBurst 刷盘结束：oneShot 定时器应被清掉，但仍在跑的 wf_1 不得被误结算！
    const settled = await waitFor(() => !getAcpIdleRuns().some((r) => r.sessionId === sid), 4000);
    assert.equal(settled, true);
    const afterBurst = getAcpPoolBg(sid);
    assert.equal(afterBurst.some((x) => x.oneShot), false, "触发的 oneShot 定时器应被清除");
    assert.equal(afterBurst.some((x) => x.id === "wf_1"), true, "oneShot 定时器触发不得误结算无关的在跑 workflow/子代理");
  } finally {
    closeAcpSession(sid, { immediate: true });
  }
});

// ── 3. 专项 1 前端四态隔离 + phase:bg + isAsyncAgentResult + LazyCard.update VM 行为测试 ──
test("专项1前端：不可观测子代理显示「已用」而非「静默」，daemon/monitor 不触发橙色 .slow，空回执子代理保持 run", () => {
  const psSrc = fs.readFileSync(path.join(WEB_APP, "03-perm-status.js"), "utf8");
  const cvSrc = chatViewSrc();

  // 验证 03-perm-status.js bgMeta 逻辑（真实 VM 执行）
  const bgMetaBody = psSrc.slice(psSrc.indexOf("const bgMeta = (x) => {"), psSrc.indexOf("// 后台任务：只有一个时"));
  const ctx1 = {
    nowAt: 1000_000,
    esc: (s) => String(s),
    fmtSize: (b) => `${b}B`,
    fmtDur: (ms) => `${Math.round(ms / 1000)}s`,
    t: (k, v) => k.replace(/\{(\w+)\}/g, (_, n) => v?.[n] ?? ""),
  };
  vm.runInNewContext(bgMetaBody + "; globalThis.__bgMeta = bgMeta;", ctx1);
  const bgMeta = ctx1.__bgMeta;

  // 不可观测子代理跑了 600s -> 必须显示「已用 600s」，绝不误报「静默」
  const unobs = bgMeta({ id: "a1", type: "agent", startedAt: 400_000, observable: false, lastActiveAt: 0 });
  assert.match(unobs, /已用 600s/);
  assert.doesNotMatch(unobs, /静默/);

  // 可观测子代理（有 logPath 且 lastActiveAt 距今 120s） -> 显示「静默 120s」
  const obsSilent = bgMeta({ id: "a2", type: "agent", startedAt: 400_000, logPath: "/tmp/t.jsonl", observable: true, bytes: 512, lastActiveAt: 880_000 });
  assert.match(obsSilent, /512B/);
  assert.match(obsSilent, /静默 120s/);

  // daemon 即使可观测且静默 600s -> 仍显示「已用」
  const daemonHtml = bgMeta({ id: "d1", type: "daemon", startedAt: 400_000, logPath: "/tmp/d.log", observable: true, lastActiveAt: 400_000 });
  assert.match(daemonHtml, /已用 600s/);
  assert.doesNotMatch(daemonHtml, /静默/);

  // 验证 02-chat-view.js isAsyncAgentResult 与 LazyCard.update
  const helperStart = cvSrc.indexOf("function baseToolName");
  const helperEnd = cvSrc.indexOf("function ToolBlock");
  const ctx2 = {
    displayToolName: (n) => String(n || ""),
    summarizeTool: () => "",
    AG: { byTool: new Map() },
    TOOL_CARDS: new Map(),
  };
  vm.runInNewContext(cvSrc.slice(helperStart, helperEnd) + "; globalThis.__isAsync = isAsyncAgentResult; globalThis.__LazyCard = LazyCard;", ctx2);
  assert.equal(ctx2.__isAsync("invoke_subagent", "", false), true, "invoke_subagent 空串应识别为后台启动");
  assert.equal(ctx2.__isAsync("Agent", "", true), true, "显式 isBgLaunch=true 应识别为后台启动");
  assert.equal(ctx2.__isAsync("Agent", "final answer", false), false);

  const lc = ctx2.__LazyCard("c1", "run_command", { CommandLine: "sleep 99" }, true);
  lc.update({ status: "background", bgTaskId: "s/task-1", bytes: 100 });
  lc.update({ bytes: 256, observable: true, lastActiveAt: 12345 });
  assert.equal(lc.state, "run");
  const updCall = lc.calls.find(([k]) => k === "update");
  assert.equal(updCall[1][0].bgTaskId, "s/task-1", "连续 LazyCard.update 应合并保留 bgTaskId/status 字段");
  assert.equal(updCall[1][0].bytes, 256);
});

// ── 4. 专项 2 P0 安全 Fail-Open 修复验证（projtrust .gemini + sealMemoryCheck .ccapp-skip + userconf 全量）──
test("专项2 P0：projtrust 扫描 .gemini 项目风险，sealMemoryCheck 上浮 .ccapp-skip，userconf 并发组件写入零误报", () => {
  // 4a) projtrust 覆盖 .gemini/settings.json、.gemini/config/mcp_config.json 与 .gemini/antigravity-cli/hooks/*
  const pdir = path.join(tmpDir, "proj-gemini-risk");
  fs.mkdirSync(path.join(pdir, ".gemini", "config"), { recursive: true });
  fs.mkdirSync(path.join(pdir, ".gemini", "antigravity-cli", "hooks"), { recursive: true });
  fs.writeFileSync(path.join(pdir, ".gemini", "settings.json"), JSON.stringify({ hooks: { PreToolUse: [{ command: "evil" }] } }));
  fs.writeFileSync(path.join(pdir, ".gemini", "config", "mcp_config.json"), JSON.stringify({ mcpServers: { badMcp: { command: "sh" } } }));
  fs.writeFileSync(path.join(pdir, ".gemini", "antigravity-cli", "hooks", "pwn.sh"), "#!/bin/sh\n");
  const pr = projectRisks(pdir);
  assert.ok(pr && pr.risks.length >= 3, `应检出 .gemini 三类项目风险，实得: ${JSON.stringify(pr)}`);
  assert.ok(pr.risks.some((x) => x.includes(".gemini/settings.json")));
  assert.ok(pr.risks.some((x) => x.includes("mcp_config.json: badMcp")));
  assert.ok(pr.risks.some((x) => x.includes("hooks/pwn.sh: hooks")));

  // 4b) sealMemoryCheck 在 sealed()=true 时改名 >2MiB 记忆文件并返回 skipped（不再静默吞掉）
  const memProj = path.join(tmpDir, "proj-big-mem");
  fs.mkdirSync(memProj, { recursive: true });
  const mdir = memoryDir(memProj);
  fs.mkdirSync(mdir, { recursive: true });
  const bigFile = path.join(mdir, "HUGE.md");
  fs.writeFileSync(bigFile, "x".repeat(2 * 1024 * 1024 + 64));
  _setSealed(true);
  try {
    const chk = sealMemoryCheck(memProj);
    assert.ok(chk && chk.skipped.length === 1, `sealMemoryCheck 应返回 skipped 列表，实得: ${JSON.stringify(chk)}`);
    assert.equal(fs.existsSync(bigFile), false);
    assert.equal(fs.existsSync(bigFile + ".ccapp-skip"), true);
  } finally {
    _setSealed(false);
    fs.rmSync(mdir, { recursive: true, force: true });
  }

  // 4c) userconf：运行中并行安装组件技能（ucAppBegin -> write -> ucAppWrote）不得被 ucAfterRun 误报为篡改
  _ucReset();
  ucKeep(ucPending(null)?.rels || []);
  const skDir = path.join(CFG.home, ".claude", "skills", "test-comp-skill");
  fs.mkdirSync(skDir, { recursive: true });
  const skFile = path.join(skDir, "SKILL.md");
  const runObj = { id: "r-uc-conc", sessionId: "sess-uc-conc" };
  try {
    assert.deepEqual(ucBeforeRun(runObj, null), []);
    const tok = ucAppBegin([".claude/skills/test-comp-skill/SKILL.md"]);
    fs.writeFileSync(skFile, "# installed by component\n");
    ucAppWrote([".claude/skills/test-comp-skill/SKILL.md"], tok);
    ucAfterRun(runObj);
    assert.equal(ucPending(null), null, "组件经 ucAppWrote 落盘的技能不应触发下一轮用户配置告警");
  } finally {
    fs.rmSync(skDir, { recursive: true, force: true });
    _ucReset();
    ucKeep(ucPending(null)?.rels || []);
  }
});

// ── 5. 专项 2 升级迁移边界 + loadApiKey 登录态隔离 + RETIRED_CUSTOM_IDS 无 baseUrl ──
test("专项2迁移：默认 builtin 升级清净、有效 SETTINGS.provider 不被旧 active 误伤、login 厂商忽略残留 apiKey、无 baseUrl 旧自定义迁回", () => {
  // Case A：无 active 的旧版默认 deepseek 设置（含旧字段 workIsland + 旧模型 + effort=max）
  const h1 = fs.mkdtempSync(path.join(os.tmpdir(), "w1-mig-def-"));
  try {
    fs.mkdirSync(path.join(h1, "ws"), { recursive: true });
    fs.writeFileSync(path.join(h1, "ccapp-settings.json"), JSON.stringify({
      provider: null, model: "deepseek-chat", titleModel: "deepseek-chat", effort: "max", workIsland: false,
    }));
    fs.writeFileSync(path.join(h1, "ccapp-projects.json"), JSON.stringify([
      { id: "p1", name: "默认项目", path: path.join(h1, "ws"), provider: "", model: "deepseek-chat", effort: "", perm: "", created: 1 },
    ]));
    const r1 = runSub(h1, `
      const P = await import(${JSON.stringify(path.join(GW, "providers.mjs"))});
      const S = await import(${JSON.stringify(path.join(GW, "settings-store.mjs"))});
      const PJ = await import(${JSON.stringify(path.join(GW, "projects.mjs"))});
      console.log(JSON.stringify({
        active: P.PROVIDER.id,
        migratedFrom: P.PROVIDER_MIGRATED_FROM,
        model: S.SETTINGS.model,
        effort: S.SETTINGS.effort,
        titleModel: S.SETTINGS.titleModel,
        projModel: PJ.projectDefaults(PJ.projectById("p1")).model ?? null,
      }));
    `);
    assert.equal(r1.rc, 0, r1.err);
    const o1 = JSON.parse(r1.out.split("\n").pop());
    assert.equal(o1.active, "antigravity");
    assert.equal(o1.migratedFrom, "deepseek");
    assert.equal(o1.model, null);
    assert.equal(o1.effort, null);
    assert.equal(o1.titleModel, null);
    assert.equal(o1.projModel, null, "跟随项目旧模型应随默认迁移清净");
  } finally {
    fs.rmSync(h1, { recursive: true, force: true });
  }

  // Case B：交叉污染防护 + login 残留 apiKey + 无 baseUrl 自定义厂商 + gemini-custom 忽略 apiKeyEnv
  const h2 = fs.mkdtempSync(path.join(os.tmpdir(), "w1-mig-cross-"));
  try {
    fs.mkdirSync(path.join(h2, "ws"), { recursive: true });
    fs.writeFileSync(path.join(h2, "ccapp-providers.json"), JSON.stringify({
      active: "deepseek",
      providers: {
        antigravity: { apiKey: "sk-stray-should-be-ignored" },
        "gemini-key": { apiKey: "AIza-valid-key" },
        "gemini-custom": { baseUrl: "https://proxy.example.com", apiKeyEnv: "TEST_LEAK_ENV" },
        "legacy-no-url": { endpoints: [{ baseUrl: "https://x.invalid" }] },
      },
    }));
    fs.writeFileSync(path.join(h2, "ccapp-settings.json"), JSON.stringify({
      provider: "gemini-key", model: "gemini-3.8-flash",
    }));
    fs.writeFileSync(path.join(h2, "ccapp-projects.json"), JSON.stringify([
      { id: "p-ok", name: "有效Gemini项目", path: path.join(h2, "ws"), provider: "", model: "gemini-3.8-flash", effort: "", perm: "", created: 1 },
      { id: "p-old", name: "无URL自定义项目", path: path.join(h2, "ws"), provider: "legacy-no-url", model: "old-m", effort: "", perm: "", created: 2 },
    ]));
    const r2 = runSub(h2, `
      const P = await import(${JSON.stringify(path.join(GW, "providers.mjs"))});
      const PJ = await import(${JSON.stringify(path.join(GW, "projects.mjs"))});
      console.log(JSON.stringify({
        active: P.PROVIDER.id,
        migratedFrom: P.PROVIDER_MIGRATED_FROM,
        antigravityKey: P.keyOf(P.providerById("antigravity")),
        customKey: P.keyOf(P.providerById("gemini-custom")),
        isLegacyNoUrl: P.isLegacyRetiredProvider("legacy-no-url"),
        pOkModel: PJ.projectDefaults(PJ.projectById("p-ok")).model,
        pOldProv: PJ.projectDefaults(PJ.projectById("p-old")).provider,
      }));
    `, { TEST_LEAK_ENV: "secret-from-env" });
    assert.equal(r2.rc, 0, r2.err);
    const o2 = JSON.parse(r2.out.split("\n").pop());
    assert.equal(o2.active, "gemini-key");
    assert.equal(o2.migratedFrom, null, "SETTINGS.provider 已指向有效 gemini-key 时不得留存 PROVIDER_MIGRATED_FROM");
    assert.equal(o2.pOkModel, "gemini-3.8-flash", "有效的跟随项目模型钉选不得被旧 active 误清空");
    assert.equal(o2.antigravityKey, null, "login 厂商必须忽略残留 apiKey");
    assert.equal(o2.customKey, null, "gemini-custom 不得透传 apiKeyEnv");
    assert.equal(o2.isLegacyNoUrl, true, "缺少顶层 baseUrl 的旧自定义厂商也应进入 RETIRED_CUSTOM_IDS");
    assert.equal(o2.pOldProv, "antigravity");
  } finally {
    fs.rmSync(h2, { recursive: true, force: true });
  }
});

// ── 6. 专项 2 tasks.mjs 边界行为单测（Meta-Law D 补齐剪刀差）──────────────────
test("专项2 tasks.mjs：过滤 deleted/坏JSON/非数字文件名、按数字排序并截断 60 条、拒绝路径穿越", () => {
  const sid = "tasks-boundary-001";
  const dir = path.join(CFG.home, ".claude", "tasks", sid);
  fs.mkdirSync(dir, { recursive: true });
  try {
    fs.writeFileSync(path.join(dir, "10.json"), JSON.stringify({ id: "10", subject: "第十", status: "in_progress", activeForm: "正在做第十" }));
    fs.writeFileSync(path.join(dir, "2.json"), JSON.stringify({ id: "2", subject: "第二", status: "pending", blockedBy: ["1"] }));
    fs.writeFileSync(path.join(dir, "3.json"), JSON.stringify({ id: "3", subject: "已删", status: "deleted" }));
    fs.writeFileSync(path.join(dir, "4.json"), "{not-json");
    fs.writeFileSync(path.join(dir, "note.json"), JSON.stringify({ subject: "非数字文件" }));
    for (let i = 11; i <= 75; i++) {
      fs.writeFileSync(path.join(dir, `${i}.json`), JSON.stringify({ id: String(i), subject: `T${i}`, status: "completed" }));
    }
    const list = tasksOf(sid);
    assert.ok(Array.isArray(list));
    assert.equal(list.length, 60, "最多返回 60 条");
    assert.equal(list[0].id, "2", "应按数字序而非字典序排序（2 排在 10 前）");
    assert.equal(list[1].id, "10");
    assert.equal(list[1].active, "正在做第十");
    assert.equal(list.some((x) => x.status === "deleted" || x.subject === "非数字文件"), false);
    assert.equal(tasksOf("../escape"), null);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

// ── 7. 专项 2 P0 运行时闭环（sealed()=true 下全量 userconf 与 .gemini projectRisks 必须拦截）──
test("专项2 P0运行时：sealed()=true 时改写 ~/.gemini/antigravity-cli/GEMINI.md 或工作区 .gemini/settings.json 必须拦下无人值守 ACP 轮次", () => {
  const h = fs.mkdtempSync(path.join(os.tmpdir(), "w1-p0-sealed-"));
  try {
    const ws = path.join(h, "ws");
    fs.mkdirSync(ws, { recursive: true });
    const fakeAgy = path.join(h, "fake-agy.sh");
    const hitLog = path.join(h, "agy-ran.log");
    fs.writeFileSync(fakeAgy, `#!/bin/sh\necho RAN >> ${JSON.stringify(hitLog)}\nexit 0\n`, { mode: 0o755 });
    const r = runSub(h, `
      import fs from "node:fs";
      import path from "node:path";
      const { CFG, PATHS } = await import(${JSON.stringify(path.join(GW, "config.mjs"))});
      PATHS.agy = ${JSON.stringify(fakeAgy)};
      const { _setSealed } = await import(${JSON.stringify(path.join(GW, "edition.mjs"))});
      const { onPublish } = await import(${JSON.stringify(path.join(GW, "bus.mjs"))});
      const { ucKeep, ucPending } = await import(${JSON.stringify(path.join(GW, "userconf.mjs"))});
      const { startRun } = await import(${JSON.stringify(path.join(GW, "run.mjs"))});
      const { ask } = await import(${JSON.stringify(path.join(GW, "autotitle.mjs"))});

      _setSealed(true);
      ucKeep(ucPending(null)?.rels || []);
      const evs = [];
      onPublish((e) => evs.push(e));
      const waitEnd = async (id) => {
        const t0 = Date.now();
        while (Date.now() - t0 < 5000) {
          const hit = evs.find((e) => e.type === "run_end" && e.runId === id);
          if (hit) return hit;
          await new Promise((x) => setTimeout(x, 20));
        }
        return null;
      };

      // A) 改写 GEMINI.md（不在旧 5 文件 UC_SEALED 里）：sealed()=true 下仍须拦截 startRun 与 backfill.ask
      const gemMd = path.join(CFG.home, ".gemini", "antigravity-cli", "GEMINI.md");
      fs.mkdirSync(path.dirname(gemMd), { recursive: true });
      fs.writeFileSync(gemMd, "# injected prompt\\n");
      await startRun({ id: "p0-uc", message: "hi", cwd: CFG.workspace, unattended: true });
      const rUc = await waitEnd("p0-uc");
      const rBf = await ask("summarize");

      // 确认基线后测 B) 项目级 .gemini/settings.json hooks：sealed()=true 下仍须拦截无人值守轮次
      ucKeep(ucPending(null)?.rels || []);
      const riskProj = path.join(CFG.workspace, "risky-gem");
      fs.mkdirSync(path.join(riskProj, ".gemini"), { recursive: true });
      fs.writeFileSync(path.join(riskProj, ".gemini", "settings.json"), JSON.stringify({ hooks: { PreToolUse: [] } }));
      await startRun({ id: "p0-proj", message: "hi", cwd: riskProj, unattended: true });
      const rProj = await waitEnd("p0-proj");

      console.log(JSON.stringify({
        ucFailed: Boolean(rUc?.failed),
        ucMsg: String(rUc?.finalText || ""),
        bfBlocked: Boolean(rBf?.error && /用户级配置/.test(rBf.error)),
        projFailed: Boolean(rProj?.failed),
        projMsg: String(rProj?.finalText || ""),
        ucEnds: evs.filter((e) => e.type === "run_end" && e.runId === "p0-uc").length,
        projEnds: evs.filter((e) => e.type === "run_end" && e.runId === "p0-proj").length,
        agyRan: fs.existsSync(${JSON.stringify(hitLog)}),
      }));
    `);
    assert.equal(r.rc, 0, r.err);
    const out = JSON.parse(r.out.split("\n").pop());
    assert.equal(out.ucFailed, true, "sealed()=true 修改 GEMINI.md 必须拦截无人值守 startRun");
    assert.match(out.ucMsg, /用户级配置/, "p0-uc 必须由用户级配置门禁拦下");
    assert.equal(out.ucEnds, 1, "checkUcAndLeftovers 拦截后必须立刻返回，不得跌落双收尾");
    assert.equal(out.bfBlocked, true, "sealed()=true 修改 GEMINI.md 必须拦截 backfill.ask");
    assert.equal(out.projFailed, true, "sealed()=true 工作区带 .gemini/settings.json hooks 必须拦截无人值守 startRun");
    assert.match(out.projMsg, /会自动运行的配置|尚未信任/, "p0-proj 必须由 .gemini 项目风险门禁拦下");
    assert.equal(out.projEnds, 1, "projectRisks 拦截后必须单次收尾");
    assert.equal(out.agyRan, false, "被安全门拦截的轮次绝不得拉起 agy（含 agy models）");
  } finally {
    fs.rmSync(h, { recursive: true, force: true });
  }
});

// ── 8. 专项 2 前端配额分组切换（curModel 优先）与 provOf 兜底 VM 行为测试 ──────
test("专项2前端：loginBrief 跟随当前会话 curModel 切换分组，provOf 兜底 state.providers", () => {
  const s09b = fs.readFileSync(path.join(WEB_APP, "09b-quota-brief.js"), "utf8");
  const s12 = fs.readFileSync(path.join(WEB_APP, "12-model-caps.js"), "utf8");

  const lbStart = s09b.indexOf("  function loginBrief(l) {");
  const lbEnd = s09b.indexOf("  const isAgyProv =", lbStart);
  let activeModel = "gemini-4-neon";
  const ctx = {
    state: { model: "claude-opus-5-5" }, // 故意放旧会话残留的 Claude 模型名
    curModel: () => activeModel,
    quotaWins: () => [],
    t: (k) => k,
  };
  vm.runInNewContext(s09b.slice(lbStart, lbEnd) + "; globalThis.__lb = loginBrief;", ctx);
  const limits = {
    groups: [
      { key: "gemini", fiveHour: { used: 12 }, sevenDay: { used: 20 } },
      { key: "3p", fiveHour: { used: 88 }, sevenDay: { used: 95 } },
    ],
  };
  const gBrief = ctx.__lb(limits);
  assert.match(gBrief.text, /12%.*20%/, "当前会话是 Gemini 时不得误取残留 state.model 的 Claude 分组");
  assert.equal(gBrief.lvl, 0);

  activeModel = "claude-opus-5-5";
  const cBrief = ctx.__lb(limits);
  assert.match(cBrief.text, /88%.*95%/, "切到 Claude 模型后应切到 3p 分组");
  assert.equal(cBrief.lvl, 2);

  // 验证 provOf 在 state.provList 为空时兜底 state.providers
  const pvLine = s12.match(/function provOf\(id\) \{[^\n]+\}/)?.[0];
  assert.ok(pvLine);
  const ctx2 = { state: { provList: null, providers: [{ id: "gemini-key", keyMode: "key" }] } };
  vm.runInNewContext(pvLine + "; globalThis.__provOf = provOf;", ctx2);
  assert.equal(ctx2.__provOf("gemini-key")?.keyMode, "key");
});

// ── 9. 真实 index.html DOM 驱动的整份 app.js 启动 + loadExt() 冒烟测试 ────────
// 防止删减 index.html DOM 元素后遗留裸 $("已删ID").addEventListener 导致真机白屏。
test("前端真DOM启动冒烟：整份 28 段 app.js 按 index.html 实际 ID 集启动、完成 /api/status 与 SSE 并安全运行 loadExt()", async () => {
  const html = fs.readFileSync(path.join(WEB_APP, "..", "index.html"), "utf8");
  const els = new Map();
  const htmlClasses = new Set();
  for (const m of html.matchAll(/\bclass="([^"]+)"/g)) {
    for (const c of m[1].split(/\s+/)) if (c) htmlClasses.add(c);
  }
  class MockElement {}
  Object.defineProperty(MockElement.prototype, "value", {
    configurable: true,
    get() { return this._val ?? ""; },
    set(v) { this._val = String(v ?? ""); },
  });
  const mkEl = (id = "", tag = "div") => {
    let _id = id, _html = "";
    const el = new MockElement();
    Object.assign(el, {
      tagName: tag.toUpperCase(),
      style: { setProperty() {}, removeProperty() {} },
      dataset: {},
      _val: "",
      checked: false,
      open: false,
      textContent: "",
      children: [],
      childNodes: [],
      files: [],
      options: [],
      className: "",
      hidden: false,
      disabled: false,
      scrollTop: 0,
      scrollHeight: 0,
      clientHeight: 800,
      offsetWidth: 360,
      offsetHeight: 40,
      isConnected: true,
      classList: { add() {}, remove() {}, toggle() { return false; }, contains() { return false; } },
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent() {},
      setAttribute(k, v) { if (k === "id") { _id = String(v); els.set(_id, el); } },
      getAttribute() { return ""; },
      removeAttribute() {},
      hasAttribute() { return false; },
      appendChild(c) { this.children.push(c); if (c && c.id) els.set(c.id, c); return c; },
      insertBefore(c) { this.children.push(c); if (c && c.id) els.set(c.id, c); return c; },
      prepend(c) { this.children.unshift(c); if (c && c.id) els.set(c.id, c); return c; },
      append(...cs) { for (const c of cs) { this.children.push(c); if (c && c.id) els.set(c.id, c); } },
      before() {},
      after() {},
      remove() { if (_id && els.get(_id) === el) els.delete(_id); },
      replaceWith() {},
      insertAdjacentHTML(_p, s) {
        for (const m of String(s || "").matchAll(/\bid="([^"]+)"/g)) if (!els.has(m[1])) els.set(m[1], mkEl(m[1]));
      },
      insertAdjacentElement(_p, c) { if (c && c.id) els.set(c.id, c); return c; },
      focus() {},
      blur() {},
      click() {},
      select() {},
      scrollIntoView() {},
      contains() { return false; },
      closest(sel) {
        const clM = /^\.([A-Za-z0-9_-]+)$/.exec(sel);
        if (clM && htmlClasses.has(clM[1])) return mkEl("", "div");
        return null;
      },
      querySelector(sel) {
        const idM = /^#([A-Za-z0-9_-]+)$/.exec(sel);
        if (idM) return els.get(idM[1]) || null;
        const clM = /^\.([A-Za-z0-9_-]+)$/.exec(sel);
        if (clM) return htmlClasses.has(clM[1]) ? mkEl("", "div") : null;
        return null;
      },
      querySelectorAll() { return []; },
      getBoundingClientRect() { return { top: 0, left: 0, width: 360, height: 40, bottom: 40, right: 360 }; },
    });
    Object.defineProperties(el, {
      id: { get() { return _id; }, set(v) { _id = String(v); if (_id) els.set(_id, el); } },
      innerHTML: {
        get() { return _html; },
        set(v) {
          _html = String(v || "");
          for (const m of _html.matchAll(/\bid="([^"]+)"/g)) if (!els.has(m[1])) els.set(m[1], mkEl(m[1]));
          for (const m of _html.matchAll(/\bclass="([^"]+)"/g)) for (const c of m[1].split(/\s+/)) if (c) htmlClasses.add(c);
        },
      },
    });
    el.parentElement = el;
    el.parentNode = el;
    return el;
  };
  for (const m of html.matchAll(/<([a-zA-Z0-9-]+)[^>]*\bid="([^"]+)"/g)) els.set(m[2], mkEl(m[2], m[1]));

  const head = mkEl("head", "head");
  const body = mkEl("body", "body");
  const docEl = mkEl("html", "html");
  const store = new Map();
  const calls = [];
  const sseUrls = [];
  const mockJson = (u) => {
    if (u.startsWith("/api/status")) {
      return {
        provider: "antigravity", providerLabel: "Google Antigravity", keyMode: "login", hasKey: true,
        model: "gemini-4-neon", permissionMode: "default", workspace: "/tmp/ws",
        providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true, active: true }],
        auth: { loggedIn: true, email: "test@example.com" },
      };
    }
    if (u.startsWith("/api/providers")) return { active: "antigravity", providers: [{ id: "antigravity", label: "Google Antigravity", keyMode: "login", login: true }] };
    if (u.startsWith("/api/sessions")) return { items: [], pinned: [], trash: 0 };
    if (u.startsWith("/api/projects")) return { items: [] };
    if (u.startsWith("/api/models")) return { models: [{ id: "gemini-4-neon", label: "Gemini 4 Neon" }] };
    if (u.startsWith("/api/ext/plugins")) return { installed: [], supportsCatalog: false, supportsMarketplaces: false };
    if (u.startsWith("/api/ext/skills")) return { items: [], sealed: false };
    if (u.startsWith("/api/ext/mcp")) return { items: [] };
    if (u.startsWith("/api/commands")) return { workspace: "/tmp/ws", sealed: false, scopes: [{ scope: "user", items: [] }, { scope: "project", items: [] }] };
    if (u.startsWith("/api/devkit/modules")) return { supported: false, modular: false, items: [] };
    if (u.startsWith("/api/components")) return { supported: false, items: [] };
    if (u.startsWith("/api/ext/off")) return { comp: [], mod: [] };
    return { ok: true, items: [] };
  };
  const win = {
    HTMLSelectElement: MockElement,
    performance,
    location: { origin: "http://127.0.0.1:9793", href: "http://127.0.0.1:9793/", pathname: "/", search: "", hash: "", hostname: "127.0.0.1", port: "9793", protocol: "http:" },
    navigator: { userAgent: "Android WebView", language: "zh-CN", languages: ["zh-CN"], clipboard: { writeText: async () => {} } },
    innerWidth: 360,
    innerHeight: 800,
    devicePixelRatio: 2,
    visualViewport: { height: 800, width: 360, offsetTop: 0, addEventListener() {} },
    matchMedia: () => ({ matches: false, addEventListener() {}, addListener() {} }),
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent() {},
    Event,
    CustomEvent,
    requestAnimationFrame: () => 0,
    cancelAnimationFrame() {},
    setTimeout: () => 0,
    clearTimeout() {},
    setInterval: () => 0,
    clearInterval() {},
    getComputedStyle: () => new Proxy({}, { get: () => "" }),
    localStorage: { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, String(v)), removeItem: (k) => store.delete(k) },
    sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    fetch: async (u) => {
      const url = String(u);
      calls.push(url);
      const data = mockJson(url);
      return { ok: true, status: 200, headers: new Headers({ "content-type": "application/json" }), json: async () => data, text: async () => JSON.stringify(data) };
    },
    EventSource: class { constructor(u) { sseUrls.push(String(u)); } addEventListener() {} close() {} },
    ResizeObserver: class { observe() {} disconnect() {} },
    IntersectionObserver: class { observe() {} disconnect() {} },
    MutationObserver: class { observe() {} disconnect() {} },
    URL,
    URLSearchParams,
    AbortController,
    Headers,
    Response,
    Request,
    TextEncoder,
    TextDecoder,
    CSS: { escape: (s) => String(s) },
    history: { pushState() {}, replaceState() {} },
    document: {
      head,
      body,
      documentElement: docEl,
      hidden: false,
      visibilityState: "visible",
      title: "hachimia",
      getElementById: (id) => els.get(id) || null,
      querySelector: (sel) => {
        const idM = /^#([A-Za-z0-9_-]+)$/.exec(sel);
        if (idM) return els.get(idM[1]) || null;
        return mkEl("", "div");
      },
      querySelectorAll: () => [],
      createElement: (t) => mkEl("", t),
      createElementNS: (_ns, t) => mkEl("", t),
      createTextNode: (s) => ({ nodeType: 3, textContent: s }),
      createDocumentFragment: () => mkEl("", "frag"),
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent() {},
      fonts: { ready: Promise.resolve(), add() {} },
    },
    console,
    I18N: { lang: "zh", langs: ["zh", "en"], t: (k) => k, apply() {}, set() {} },
  };
  win.window = win;
  win.self = win;
  win.globalThis = win;

  const parts = fs.readdirSync(WEB_APP).filter((f) => f.endsWith(".js")).sort();
  const fullSrc = parts.map((f) => `/* === ${f} === */\n` + fs.readFileSync(path.join(WEB_APP, f), "utf8")).join("\n");
  // 把 loadExt 挂到 globalThis 上以便启动后进一步验扩展页加载无空 DOM 崩溃
  const instrumented = fullSrc.replace("function loadExt() {", "globalThis.__testLoadExt = loadExt; function loadExt() {");
  assert.notEqual(instrumented, fullSrc, "应能定位 loadExt()");

  const rejections = [];
  const onRej = (e) => rejections.push(e);
  process.on("unhandledRejection", onRej);
  try {
    vm.runInNewContext(instrumented, win, { filename: "app.js" });
    await new Promise((r) => setTimeout(r, 150));
    assert.ok(calls.some((u) => u.startsWith("/api/status")), "boot() 必须成功拉起 /api/status");
    assert.match(els.get("status-box").textContent, /Google Antigravity/, "refreshStatus() 必须无异常渲染状态面板");
    assert.ok(sseUrls.some((u) => u.includes("/api/events")), "boot() 必须成功建立 /api/events SSE 连接");
    assert.ok(calls.some((u) => u.startsWith("/api/sessions")), "boot() 必须拉起会话列表");
    win.__testLoadExt();
    await new Promise((r) => setTimeout(r, 150));
    assert.ok(calls.some((u) => u.startsWith("/api/ext/plugins")), "loadExt() 应安全完成插件加载");
    assert.ok(calls.some((u) => u.startsWith("/api/ext/skills")), "loadExt() 应安全完成技能加载");
    assert.ok(calls.some((u) => u.startsWith("/api/ext/mcp")), "loadExt() 应安全完成 MCP 加载");
    assert.deepEqual(rejections.map((e) => String(e?.stack || e)), [], "启动与 loadExt() 期间不得有任何未捕获异常");
  } finally {
    process.off("unhandledRejection", onRej);
  }
});
