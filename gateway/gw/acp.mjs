// ─────────────────────────────────────────────────────────────────────
//  acp.mjs —— Antigravity CLI (`agy acp`) Agent Client Protocol (JSON-RPC 2.0) 引擎
//
//  主回合编排入口（runAcpTurn）与对外统一导出面板；底层职责拆分至：
//    · acp-proc.mjs       /proc 进程树、活性探测与任务日志
//    · acp-store.mjs      JSONL 会话路径编码、已见工具去重与落盘
//    · acp-client.mjs     JSON-RPC 2.0 stdio 客户端、进程组终止与池键
//    · acp-events.mjs     工具分类、事件翻译、副作用追踪与权限映射
//    · acp-pool.mjs       常驻进程池、后台任务定时清理与会话关闭
//    · acp-subagents.mjs  子代理转录本绑定、完工对账与任务日志观测
//    · acp-idle.mjs       回合后入池、空闲后台唤醒与自动回收
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, LIVE, log, tz } from "./config.mjs";
import { buildCapabilities, setLastInit } from "./caps.mjs";
import { publish } from "./bus.mjs";
import { isVerificationRequiredText, noteAuthTier, noteVerificationRequired } from "./login.mjs";
import { acpAgentDone } from "./agents.mjs";
import { nowTicks, procStart } from "./leftover.mjs";
import { checkSession, sealSession, sessionAnchor } from "./integrity.mjs";
import { safeMode } from "./claude.mjs";
import { judge } from "../guard/cc-guard.mjs";

import {
  ACP_BG_GRACE_MS, ACP_BG_POLL_MS, acpBgShellActive, acpChildActive, emitShellSubDone, isChildKeyAliveFallback,
  isPidAliveFallback, killBgChildTree, listAcpChildren, listDescendantPids, readAcpTaskDescriptions,
  readProcCpuTicks, readTaskLogTail, scanAcpTaskLogs,
} from "./acp-proc.mjs";
import {
  acpSessionFile, encodeProjectDir, findExistingAcpSessionFile, persistAcpAssistantOnly, persistAcpTurn,
  persistAcpUserTurn, readKnownToolIds,
} from "./acp-store.mjs";
import {
  ACP_DEFAULT_PROMPT_TIMEOUT_MS, ACP_KILL_GRACE_MS, ACP_MAX_PROMPT_TIMEOUT_MS, ACP_PROTOCOL_VERSION,
  createAcpClient, killAcpChild, poolKey, withAgySettingsLock,
} from "./acp-client.mjs";
import {
  acpTextOf, acpToGuardInput, acpToolGroups, appendAgMarkSegment, captureSubagentSenders, classifyAcpTool, emitToolResult, ensureTurnSegments, extractAcpUsage,
  isAcpAllowAlwaysOpt, isAcpCanceledToolOutput, isAcpHumanTool, isAcpRejectOpt, isAcpToolAllowed, isAcpToolDisallowed,
  mapAcpModeToUi, mapUiModeToAcp, mergeToolOutput, pickAcpAllowOption, resolveAcpToolName,
  shouldOpenIdleBurst, translateAcpUpdate,
} from "./acp-events.mjs";
import {
  ACP_LIVE_CLIENTS, ACP_POOL, abortAcpIdleBurst, acpActiveOriginRuns, acpPoolSessionForPid, acpSessionByRunId,
  armBgExpiryTimer, clearAllBgExpiryTimers, clearBgExpiryTimer, closeAcpSession, closeAllAcpClients,
  getAcpIdleRuns, getAcpPoolBg, getLiveAcpAgentIds, getLiveAcpAgentRecords, hasAcpIdleBurst,
  onAcpIdleSettled, pruneExpiredBgTasks, reconcileBgTasksFromList, recordRetiredTaskRef, releaseAcpIdleGate,
  removeBgTaskAndDependents, setAcpPoolPermMode, settleEntryOnDestroy, stopAcpBgTask,
} from "./acp-pool.mjs";
import {
  discoverSubagentBindings, isSubagentTranscriptIdle, reconcileFinishedSubagents, statBgTaskLogs,
} from "./acp-subagents.mjs";
import { parkAcpEntryInPool } from "./acp-idle.mjs";
import { registerBrainParent } from "./agy-usage.mjs";
import { resolveMediaEntries } from "./inlinemedia.mjs";

export {
  ACP_PROTOCOL_VERSION, ACP_BG_POLL_MS, ACP_BG_GRACE_MS, ACP_DEFAULT_PROMPT_TIMEOUT_MS, ACP_MAX_PROMPT_TIMEOUT_MS, ACP_KILL_GRACE_MS,
  listAcpChildren, isPidAliveFallback, isChildKeyAliveFallback, listDescendantPids, killBgChildTree,
  scanAcpTaskLogs, readTaskLogTail, readAcpTaskDescriptions, shouldOpenIdleBurst, acpBgShellActive, readProcCpuTicks, acpChildActive,
  killAcpChild, closeAcpSession, getLiveAcpAgentIds, getLiveAcpAgentRecords, acpSessionByRunId, acpActiveOriginRuns,
  getAcpPoolBg, getAcpIdleRuns, onAcpIdleSettled, hasAcpIdleBurst, abortAcpIdleBurst, setAcpPoolPermMode, stopAcpBgTask, closeAllAcpClients, releaseAcpIdleGate,
  encodeProjectDir, acpSessionFile, acpTextOf, mergeToolOutput, pickAcpAllowOption,
  isSubagentTranscriptIdle, discoverSubagentBindings, readKnownToolIds, createAcpClient,
  classifyAcpTool, resolveAcpToolName, isAcpCanceledToolOutput, translateAcpUpdate, ensureTurnSegments, appendAgMarkSegment,
  persistAcpAssistantOnly, persistAcpUserTurn, persistAcpTurn,
  withAgySettingsLock, acpPoolSessionForPid, isAcpToolDisallowed, isAcpToolAllowed, acpToGuardInput, poolKey,
};

const SUM_USAGE_KEYS = new Set([
  "inputTokens", "input_tokens",
  "cachedReadTokens", "cacheReadTokens", "cache_read_input_tokens",
  "cacheCreationInputTokens", "cache_creation_input_tokens",
  "outputTokens", "completionTokens", "output_tokens",
  "totalTokens", "total_tokens",
]);
const SNAPSHOT_USAGE_KEYS = new Set([
  "contextTokens", "context_tokens", "used",
  "contextWindow", "context_window", "size",
]);

export function mergePromptUsage(prevU, nextU) {
  if (!nextU || typeof nextU !== "object") return prevU || null;
  if (!prevU || typeof prevU !== "object") return { ...nextU };
  const merged = { ...prevU };
  for (const [k, v] of Object.entries(nextU)) {
    if (typeof v === "number" && Number.isFinite(v)) {
      const pv = typeof merged[k] === "number" && Number.isFinite(merged[k]) ? merged[k] : 0;
      if (SUM_USAGE_KEYS.has(k)) merged[k] = pv + v;
      else if (SNAPSHOT_USAGE_KEYS.has(k)) merged[k] = v > 0 ? v : pv;
      else merged[k] = v > 0 ? v : pv;
    } else if (v !== undefined) {
      merged[k] = v;
    }
  }
  return merged;
}

function buildSessionMeta({ mcpServers, systemPromptAppend, supportsSysPromptAppend, env = null }) {
  const antigravity = {};
  const lazyVal = env?.CCAPP_DEVICE_MCP_LAZY ?? process.env.CCAPP_DEVICE_MCP_LAZY;
  if (Array.isArray(mcpServers) && mcpServers.some((s) => s?.name === "device") && lazyVal !== "1") {
    antigravity.eagerMcpServers = ["device"];
  }
  if (supportsSysPromptAppend && typeof systemPromptAppend === "string" && systemPromptAppend.length > 0) {
    antigravity.systemPrompt = { append: systemPromptAppend };
  }
  return Object.keys(antigravity).length ? { _meta: { antigravity } } : {};
}

function buildPromptBlocks(text, images, media, promptCaps) {
  const blocks = [{ type: "text", text }];
  let hasMediaBlocks = false;
  if (promptCaps?.image !== false && Array.isArray(images)) {
    for (const img of images) {
      if (img?.source?.data && img?.source?.media_type) {
        blocks.push({ type: "image", data: img.source.data, mimeType: img.source.media_type });
      }
    }
  }
  if (Array.isArray(media)) {
    for (const m of media) {
      if (m?.kind === "audio" && m.data && m.mimeType && promptCaps?.audio === true) {
        blocks.push({ type: "audio", data: m.data, mimeType: m.mimeType });
        hasMediaBlocks = true;
      } else if (m?.kind === "resource" && m.data && m.mimeType && m.uri && promptCaps?.embeddedContext === true) {
        blocks.push({ type: "resource", resource: { uri: m.uri, mimeType: m.mimeType, blob: m.data } });
        hasMediaBlocks = true;
      }
    }
  }
  return { blocks, hasMediaBlocks };
}

async function sendPromptWithMediaFallback({
  client, sessionId, text, images, resolveImages = null, media, promptCaps, promptTimeoutCfg,
  beforeSend = null, onDispatched = null, isClosed = null, abortSignal = null,
}) {
  try {
    if (beforeSend) await beforeSend();
    if (isClosed?.() || !client || client.closed) {
      onDispatched?.();
      throw new Error("turn closed before prompt dispatch");
    }
    const resolvedImages = typeof resolveImages === "function"
      ? (promptCaps?.image === false ? [] : await resolveImages({ signal: abortSignal }).catch(() => []))
      : images;
    if (isClosed?.() || !client || client.closed) {
      onDispatched?.();
      throw new Error("turn closed before prompt dispatch");
    }
    const resolvedMedia = Array.isArray(media) && media.some((m) => m?.lazy)
      ? await resolveMediaEntries(media, promptCaps)
      : media;
    if (isClosed?.() || !client || client.closed) {
      onDispatched?.();
      throw new Error("turn closed before prompt dispatch");
    }
    const { blocks, hasMediaBlocks } = buildPromptBlocks(text, resolvedImages, resolvedMedia, promptCaps);
    const reqP = client.request("session/prompt", { sessionId, prompt: blocks }, promptTimeoutCfg);
    onDispatched?.();
    try {
      return await reqP;
    } catch (err) {
      if (err?.code === -32602 && hasMediaBlocks) {
        log(`[agy-acp] session/prompt 媒体块被拒绝 (-32602)，剥离媒体后重试: ${err?.message || err}`);
        const fallback = buildPromptBlocks(text, resolvedImages, [], promptCaps);
        return await client.request("session/prompt", { sessionId, prompt: fallback.blocks }, promptTimeoutCfg);
      }
      throw err;
    }
  } catch (err) {
    onDispatched?.();
    throw err;
  }
}

/**
 * 执行一轮完整的 `agy acp` 对话回合（initialize → authenticate → session/new|resume|load → session/prompt）。
 * 在 LIVE 模式下（或显式 keepAlive: true），按 sessionId 复用常驻 `agy acp` 进程，避免每轮重启。
 */
export async function runAcpTurn({
  bin, args = ["acp"], cwd, env, prompt, displayPrompt = null, images = [], media = [], sessionId = null,
  model = "", agentModel = null, agentEffort = null, ignoreAgentWindow = false, effort = "", permMode = "default", authType = "", apiKey = "", providerId = "", providerLogin = false,
  mcpServers = [], addDirs = [], extraEnv = null, extraModels = null, syncSettings = null,
  disallowedTools = [], allowedTools = [], systemPromptAppend = "", prepareInject = null,
  run, emit, askPermission, onBgChange, onBgWake = null,
  bgPollMs = ACP_BG_POLL_MS, bgGraceMs = ACP_BG_GRACE_MS, probeBgShell = acpBgShellActive,
  activeBgPollMs = 2000, inflightStallWarnMs = 15000,
  isPidAlive = isPidAliveFallback,
  brainDir = path.join(CFG.home, ".gemini", "antigravity-cli", "brain"),
  onSessionFileReady = null, timeoutMs = 0, idleTimeoutMs = 0, injectDrainTimeoutMs = 1500,
  modelRetryDelayMs = 1500,
  keepAlive = LIVE && process.env.CCAPP_ACP_KEEPALIVE !== "0",
}) {
  const t0 = Date.now();
  const turnScope = `turn:${run?.id || crypto.randomBytes(4).toString("hex")}`;
  let cancelSent = false;
  const injectOutcomes = new Map();
  let bgTasks = new Map();
  let subagentScanCursor = { offset: 0, discovered: new Map() };
  let turnNudgedBgTasks = new Set();
  let retiredTaskIds = new Set();
  const retireTaskRef = (ref) => recordRetiredTaskRef(retiredTaskIds, ref);
  const retireTaskItem = (item) => {
    if (!item) return;
    retireTaskRef(item.id);
    retireTaskRef(item.taskId);
    retireTaskRef(item.logPath);
  };
  let clientRef = null;
  let knownChildKeys = new Set();
  let daemonChildKeys = new Set();
  // 按增量快照归属后台任务对应的直接子进程（P1-2 / P1-3）：
  // 仅当自上次快照以来恰好新增 1 个子进程时建立唯一归属；新增 0 个（二次 fork 秒退 / 不可见）或 >1 个（并行歧义）一律 fail-closed（childKey = null），
  // 绝不猜测并污染 daemonChildKeys，避免误豁免正在跑的 shell 或误摘后台任务。
  const attributeBgTaskChild = (item) => {
    if (!item || (item.type !== "shell" && item.type !== "daemon")) return;
    const pid = clientRef?.child?.pid;
    const kids = listAcpChildren(pid);
    if (!kids) { item.childKey = null; return; }
    const fresh = kids.filter((c) => !knownChildKeys.has(c.key));
    for (const c of kids) knownChildKeys.add(c.key);
    if (fresh.length === 1) {
      item.childKey = fresh[0].key;
      if (item.type === "daemon") daemonChildKeys.add(fresh[0].key);
    } else {
      item.childKey = null;
    }
  };
  const syncBg = () => {
    pruneExpiredBgTasks(turnScope, bgTasks);
    const list = [...bgTasks.values()];
    if (run) {
      run.bgList = list;
      run.bgTasks = list.length;
    }
    onBgChange?.(list);
  };
  const state = {
    text: "",
    thinking: "",
    segText: "",
    segThinking: "",
    tools: new Map(),
    segments: [],
    knownToolIds: sessionId ? readKnownToolIds(cwd, sessionId) : new Set(),
    usage: null,
    ignoreAgentWindow: !!ignoreAgentWindow,
    promptSent: false,
    replaySeenAt: 0,
    permMode,
    cwd,
    sessionId: sessionId || null,
    onTaskRetire: retireTaskRef,
    onBgAdd: (t) => {
      if (!t || !t.id) return;
      if (t.taskId) retireTaskRef(t.taskId);
      if (t.logPath) retireTaskRef(t.logPath);
      if (/(?:^|\/)task-\d+$/.test(String(t.id))) retireTaskRef(t.id);
      const nowAt = Date.now();
      const prev = bgTasks.get(String(t.id));
      const logPath = t.logPath ? String(t.logPath) : (prev?.logPath ? String(prev.logPath) : "");
      const hasBytes = (Number.isFinite(Number(t.bytes)) && Number(t.bytes) >= 0) || prev?.bytes != null;
      let lpReady = false;
      if (logPath && !t.observable && !prev?.observable && !hasBytes) {
        try { lpReady = fs.statSync(logPath).isFile(); } catch {}
      }
      const observable = Boolean(t.observable === true || prev?.observable || hasBytes || lpReady);
      const lastActiveAt = observable
        ? Math.floor(Number(t.lastActiveAt) || prev?.lastActiveAt || nowAt)
        : 0;
      const item = {
        id: String(t.id),
        type: t.type || prev?.type || "shell",
        desc: String(t.desc || prev?.desc || t.id),
        startedAt: Number(t.startedAt) || prev?.startedAt || nowAt,
        observable,
        lastActiveAt,
        ...(Number.isFinite(Number(t.bytes)) && Number(t.bytes) >= 0 ? { bytes: Number(t.bytes) } : (prev?.bytes != null ? { bytes: prev.bytes } : {})),
        ...(logPath ? { logPath } : {}),
        ...(t.taskId ? { taskId: String(t.taskId) } : (prev?.taskId ? { taskId: prev.taskId } : {})),
        ...(t.toolId ? { toolId: String(t.toolId) } : (prev?.toolId ? { toolId: prev.toolId } : {})),
        ...(t.progress ? { progress: String(t.progress) } : (prev?.progress ? { progress: prev.progress } : {})),
        ...(t.finiteCron || prev?.finiteCron ? { finiteCron: true } : {}),
        ...(t.oneShot ? { oneShot: true, expiresAt: Number(t.expiresAt) || 0, timerCondition: String(t.timerCondition || "never") } : {}),
      };
      if (prev && prev.childKey !== undefined && (prev.type === item.type || (prev.type === "shell" && item.type === "daemon"))) {
        item.childKey = prev.childKey;
        // 晚到 IsDaemon 升级：沿用已归属 childKey 并补进 daemonChildKeys，避免污染 nonDaemon 检查（P1-9）
        if (item.type === "daemon" && typeof item.childKey === "string" && item.childKey) daemonChildKeys.add(item.childKey);
      } else if (item.type === "shell" || item.type === "daemon") {
        attributeBgTaskChild(item);
      }
      bgTasks.set(item.id, item);
      armBgExpiryTimer(turnScope, bgTasks, item, syncBg);
      syncBg();
    },
    onBgRemove: (id, status = "completed", extraCondIds = null) => {
      if (!id) return;
      retireTaskRef(id);
      const onRm = (rm) => {
        retireTaskItem(rm);
        if (status === "stopped" && rm?.toolId) (state.stoppedBgToolIds ||= new Set()).add(rm.toolId);
        emitShellSubDone(rm, status, emit);
        // manage_task 摘除 workflow 时同步收口 acpAgents + 发 ag:done + 写联络簿（P0-8）
        if (rm?.type === "workflow") {
          const rec = state.acpAgents?.get(rm.id);
          if (rec && rec.status === "running") {
            const agSt = status === "stopped" ? "stopped" : status === "failed" ? "failed" : "done";
            const why = agSt === "stopped" ? "已停止" : agSt === "failed" ? "执行失败" : "已完成";
            rec.status = agSt;
            let rf = null;
            if (cwd && (activeSessionId || state.sessionId)) {
              try { rf = acpAgentDone(cwd, activeSessionId || state.sessionId, { id: rec.id, dir: state.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: agSt, why, report: "" }); } catch {}
            }
            const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: agSt, why, ...(rf ? { file: rf } : {}), at: Date.now() };
            appendAgMarkSegment(state, agEv);
            emit(agEv);
          }
        }
      };
      if (removeBgTaskAndDependents(turnScope, bgTasks, id, onRm, extraCondIds)) syncBg();
    },
    onBgClearTasks: () => {
      let changed = false;
      for (const [k, v] of [...bgTasks]) {
        const isTaskWorkflow = v.type === "workflow" && (/(?:^|\/)task-\d+$/.test(String(k)) || /(?:^|\/)task-\d+$/.test(String(v.taskId || "")));
        if ((v.type !== "agent" && v.type !== "workflow") || isTaskWorkflow) {
          retireTaskRef(k);
          retireTaskItem(v);
          clearBgExpiryTimer(turnScope, k);
          bgTasks.delete(k);
          emitShellSubDone(v, "completed", emit);
          if (isTaskWorkflow) {
            const rec = state.acpAgents?.get(k);
            if (rec && rec.status === "running") {
              rec.status = "done";
              let rf = null;
              if (cwd && (activeSessionId || state.sessionId)) {
                try { rf = acpAgentDone(cwd, activeSessionId || state.sessionId, { id: rec.id, dir: state.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: "done", why: "已完成", report: "" }); } catch {}
              }
              const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: "done", why: "已完成", ...(rf ? { file: rf } : {}), at: Date.now() };
              appendAgMarkSegment(state, agEv);
              emit(agEv);
            }
          }
          changed = true;
        }
      }
      if (changed) syncBg();
    },
    onBgReconcileTasks: (outText) => {
      const onRm = (rm) => {
        retireTaskItem(rm);
        emitShellSubDone(rm, "completed", emit);
        if (rm?.type === "workflow") {
          const rec = state.acpAgents?.get(rm.id);
          if (rec && rec.status === "running") {
            rec.status = "done";
            let rf = null;
            if (cwd && (activeSessionId || state.sessionId)) {
              try { rf = acpAgentDone(cwd, activeSessionId || state.sessionId, { id: rec.id, dir: state.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: "done", why: "已完成", report: "" }); } catch {}
            }
            const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: "done", why: "已完成", ...(rf ? { file: rf } : {}), at: Date.now() };
            appendAgMarkSegment(state, agEv);
            emit(agEv);
          }
        }
      };
      if (reconcileBgTasksFromList(turnScope, bgTasks, outText, onRm)) syncBg();
    },
    onCommands: (cmds) => {
      const names = [];
      const meta = {};
      for (const c of cmds) {
        const n = String(c?.name || "").replace(/^\//, "").trim();
        if (!n) continue;
        names.push(n);
        meta[n] = { description: String(c?.description || "").trim(), input: c?.input || null };
      }
      if (names.length) {
        setLastInit({
          slash_commands: names,
          slash_command_meta: meta,
        });
        const caps = buildCapabilities();
        publish({ type: "caps_updated", slashCommands: caps.slashCommands, version: caps.version, tier: caps.tier });
      }
    },
  };
  let activeSessionId = sessionId || null;
  let pendingPermCount = 0;
  // W3-F1 + P0-01：若 disallowedTools 禁止了写文件/命令执行，或本轮是无人值守/定时/带工具白名单的受限轮次，
  // 发往服务端的权限模式一律钳制为 "default"，确保工具确认回到客户端按白/黑名单精细裁决；
  // 绝不篡改非受限轮次的本地 permMode，保证未禁用工具仍按原模式放行且界面徽标不变。
  const isDefaultAgyArgs = Array.isArray(args) && args[0] === "acp";
  const hasDisallowed = Array.isArray(disallowedTools) && disallowedTools.length > 0;
  const hasAllowed = Array.isArray(allowedTools) && allowedTools.length > 0;
  const restrictedRun = !!(run?.unattended || run?.sched || (run?.auto && run.auto !== "bg") || hasAllowed);
  const restrictMode = !!(restrictedRun || (hasDisallowed && disallowedTools.some((t) => {
    const g = acpToolGroups(t, "");
    return g.has("__write_edit__") || g.has("__exec__");
  })));
  const serverModeOf = (m) => (restrictMode && (m === "bypassPermissions" || m === "acceptEdits" || m === "auto")) ? "default" : m;
  const extraDirs = Array.isArray(addDirs) ? addDirs.filter((d) => typeof d === "string" && d.trim()) : [];
  // agy 1.5.13 服务端无 bypassPermissions mode（accept-edits 仅豁免工作区内写文件，非白名单 run_command 仍走 policyguardian 确认甚至静默取消）；
  // 在纯全部放行、非安全模式且无任何受限策略时，向 agy acp 注入 --dangerously-skip-permissions（仅写内存 settingsProvider，不落盘），
  // 同时通过 --add-dir 传入附加目录（与 session/* 的 additionalDirectories 双保险对齐）。
  const buildEffectiveArgs = (skipFlag) => isDefaultAgyArgs
    ? [
        ...args,
        ...(skipFlag && !args.includes("--dangerously-skip-permissions") ? ["--dangerously-skip-permissions"] : []),
        ...extraDirs.filter((d) => !args.some((a) => a === `--add-dir=${d}`)).map((d) => `--add-dir=${d}`),
      ]
    : args;
  let useSkipPermsFlag = isDefaultAgyArgs && !safeMode() && permMode === "bypassPermissions" && !restrictMode && !hasDisallowed && !restrictedRun;
  let effectiveArgs = buildEffectiveArgs(useSkipPermsFlag);
  let skipPermsDowngraded = false;
  let pKey = poolKey({ bin, args: effectiveArgs, cwd, authType, apiKey, env, extraEnv, extraModels, addDirs: extraDirs, mcpServers, safeMode: safeMode() });

  const collectSubagentConvs = () => {
    const out = [];
    const seen = new Set();
    const parentLower = activeSessionId ? String(activeSessionId).toLowerCase() : "";
    const add = (cid) => {
      if (!cid || typeof cid !== "string") return;
      const s = cid.trim();
      const sl = s.toLowerCase();
      if (!s || sl === parentLower || seen.has(sl)) return;
      seen.add(sl);
      out.push(s);
      if (activeSessionId) registerBrainParent(s, activeSessionId);
    };
    for (const rec of state.acpAgents?.values() || []) add(rec?.convId);
    for (const c of state.reportedAgentConvs || []) add(c);
    if (run && out.length) run.acpSubagentConvs = out;
    return out;
  };

  const isBenignStderr = (line) => /logging before google\.Init:.*Initialized Android local timezone/i.test(line);
  const makeHandlers = () => ({
    onStderr: (s) => {
      const line = s.trim();
      if (line && !isBenignStderr(line)) log(`[agy-acp!] ${line.slice(0, 300)}`);
    },
    onNotification: (method, params) => {
      state.lastRpcAt = Date.now();
      if (method === "session/update") {
        translateAcpUpdate(params, state, emit);
        if (activeSessionId && (state.acpAgents?.size || state.reportedAgentConvs?.size)) {
          collectSubagentConvs();
        }
      }
    },
    onRequest: async (method, params) => {
      if (method === "session/request_permission") {
        const options = Array.isArray(params.options) ? params.options : [];
        const allowOpt = pickAcpAllowOption(options);
        const allowAlwaysOpt = options.find(isAcpAllowAlwaysOpt) || null;
        const rejectOpt = options.find(isAcpRejectOpt);
        const tcInput = params.toolCall?.rawInput || params.toolCall?.input || {};
        const rawTitle = params.toolCall?.title || params.toolCall?.name || params.toolCall?.kind || "";
        const toolTitle = rawTitle || Object.keys(tcInput).length ? resolveAcpToolName(params.toolCall, tcInput) : "Antigravity Tool";
        const toolRaw = params.toolCall?.name || "";
        const toolKind = params.toolCall?.kind || "";

        // C-06：命中 disallowedTools 一律拒绝（即使 permMode 为 bypassPermissions 也不得自动放行）
        if (isAcpToolDisallowed(toolTitle, toolKind, disallowedTools)
          || (rawTitle && rawTitle !== toolTitle && isAcpToolDisallowed(rawTitle, toolKind, disallowedTools))
          || (toolRaw && isAcpToolDisallowed(toolRaw, toolKind, disallowedTools))) {
          log(`[agy-acp] disallowedTools 拦截工具: ${toolTitle}`);
          if (run) (run.denied ||= []).push(toolTitle);
          return rejectOpt
            ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }

        // 2.1：复用 cc-guard 审查敏感操作与人工问题（bypassPermissions 下也不得自动放行）
        const guardPair = acpToGuardInput(toolTitle, tcInput, { toolRaw, toolKind });
        const guardHit = judge(guardPair.tool, guardPair.input);
        const isHumanTool = isAcpHumanTool(toolTitle, toolRaw, rawTitle);

        if (!restrictedRun && !safeMode() && (state.permMode === "bypassPermissions" || permMode === "bypassPermissions") && !isHumanTool && !guardHit && allowOpt) {
          log(`[agy-acp] 权限自动放行: ${toolTitle} -> ${allowOpt.optionId}`);
          return { outcome: { outcome: "selected", optionId: allowOpt.optionId } };
        }
        if (!askPermission) {
          return rejectOpt
            ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }
        pendingPermCount++;
        let decision;
        try {
          decision = await askPermission({
            tool: toolTitle,
            rawName: toolRaw,
            rawTitle,
            kind: toolKind,
            toolCallId: params.toolCall?.toolCallId || params.toolCall?.id || "",
            input: params.toolCall?.rawInput || params.toolCall?.input || params.toolCall || {},
            options,
            hasAlways: !!allowAlwaysOpt,
            ...(guardHit ? { guard: guardHit } : {}),
          });
        } finally {
          pendingPermCount = Math.max(0, pendingPermCount - 1);
        }
        if (decision && decision.behavior === "allow") {
          const hasAnswers = !!(decision.answers && typeof decision.answers === "object" && !Array.isArray(decision.answers) && Object.keys(decision.answers).length > 0);
          if (hasAnswers) {
            log(`[agy-acp] ⚠️ session/request_permission 不支持传递提问答案，拒绝静默放行: ${toolTitle}`);
            return { outcome: { outcome: "cancelled" } };
          }
          const chosen = pickAcpAllowOption(options, !!decision.always, { allowAlwaysFallback: !run?.unattended });
          return chosen
            ? { outcome: { outcome: "selected", optionId: chosen.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }
        if (run && run.unattended) (run.denied ||= []).push(toolTitle);
        if (decision?.interrupt && run) {
          const wasAborted = run.aborted;
          run.aborted = true;
          if (!wasAborted) {
            try { run.cancelAcp?.(); } catch {}
          }
        }
        return rejectOpt
          ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
          : { outcome: { outcome: "cancelled" } };
      }
      throw new Error(`Unsupported ACP client callback: ${method}`);
    },
  });

  // 尝试复用池中同会话同配置的常驻进程
  let poolEntry = null;
  let reused = false;
  if (keepAlive && activeSessionId) {
    const hit = ACP_POOL.get(activeSessionId);
    const hitAlive = hit && !hit.busy && !hit.client.closed && (!hit.client.child || (hit.client.child.exitCode === null && hit.client.child.signalCode === null));
    if (hitAlive && hit.key === pKey) {
      // 复用前先停掉空闲期后台命令补唤醒监听器并冲刷已收到的后台唤醒回报（不重挂监听器），确保顺序不交叉；
      // 若恰好处于活跃 idleBurst，先向 agent 发 session/cancel 再中止冲刷（TLA-P1-2）
      try { hit.clearIdleDeferred?.(); } catch {}
      try { hit.clearBgWatch?.(); } catch {}
      try { hit.clearPoolBgWatch?.(); } catch {}
      if (hit.idleBurstActive || hit.idleRun) {
        try { hit.client?.notify("session/cancel", { sessionId: activeSessionId }); } catch {}
        try { hit.flushIdle?.(true, { aborted: true }); } catch {}
      } else {
        try { hit.flushIdle?.(true); } catch {}
      }
      poolEntry = hit;
      reused = true;
      if (poolEntry.idleTimer) { clearTimeout(poolEntry.idleTimer); poolEntry.idleTimer = null; }
      poolEntry.busy = true;
      if (poolEntry.knownChildKeys?.size) knownChildKeys = new Set(poolEntry.knownChildKeys);
      if (poolEntry.daemonChildKeys?.size) daemonChildKeys = new Set(poolEntry.daemonChildKeys);
      if (poolEntry.knownToolIds) for (const tid of poolEntry.knownToolIds) state.knownToolIds.add(tid);
      if (poolEntry.subagentScanCursor) subagentScanCursor = poolEntry.subagentScanCursor;
      if (poolEntry.nudgedBgTasks) turnNudgedBgTasks = poolEntry.nudgedBgTasks;
      if (poolEntry.retiredTaskIds) retiredTaskIds = poolEntry.retiredTaskIds;
      if (poolEntry.bgTasks) {
        // 复用同一份 bgTasks Map 引用，避免轮次内 run.bgList 与 poolEntry.bgTasks 分裂导致停止/状态失步
        bgTasks = poolEntry.bgTasks;
        pruneExpiredBgTasks(`pool:${activeSessionId}`, bgTasks);
        clearAllBgExpiryTimers(`pool:${activeSessionId}`);
        for (const v of bgTasks.values()) {
          armBgExpiryTimer(turnScope, bgTasks, v, syncBg);
        }
      } else {
        poolEntry.bgTasks = bgTasks;
      }
      if (poolEntry.acpAgents) state.acpAgents = poolEntry.acpAgents;
      if (poolEntry.acpAgentsByConv) state.acpAgentsByConv = poolEntry.acpAgentsByConv;
      if (poolEntry.acpAgentDirs) state.acpAgentDirs = poolEntry.acpAgentDirs;
      if (poolEntry.reportedAgentConvs) state.reportedAgentConvs = poolEntry.reportedAgentConvs;
      if (poolEntry.replayMessageIds) state.replayMessageIds = poolEntry.replayMessageIds;
      state.reusedNoReplay = true;
      state.clearEntryUserMsgTail = () => { poolEntry._userMsgTail = ""; poolEntry._userMsgId = ""; };
      syncBg();
      poolEntry.client.setHandlers(makeHandlers());
    } else if (hit && !hit.busy) {
      closeAcpSession(activeSessionId);
    }
  }

  let client = reused ? poolEntry.client : null;
  clientRef = client;
  let originRunId = reused ? String(poolEntry?.originRunId || "") : String(env?.CCAPP_RUN_ID || run?.id || "");
  let originStart = reused ? (poolEntry?.originStart ?? null) : null;
  let liveMeta = null;

  const destroyClient = ({ immediate = false } = {}) => {
    if (!client) return;
    ACP_LIVE_CLIENTS.delete(client);
    if (activeSessionId && ACP_POOL.get(activeSessionId)?.client === client) {
      closeAcpSession(activeSessionId, { immediate });
    } else {
      try { client.close(); } catch {}
      killAcpChild(client.child, immediate ? 0 : ACP_KILL_GRACE_MS);
    }
  };

  let canKeep = false;
  let sessModels = poolEntry?.models || null;
  let sessModes = poolEntry?.modes || null;
  let sessConfig = poolEntry?.configOptions || null;
  let promptCapabilities = poolEntry?.promptCapabilities || null;
  let canClose = Boolean(poolEntry?.canClose);
  let canLogout = Boolean(poolEntry?.canLogout);
  let supportsSysPromptAppend = false;
  let appliedSysAppend = typeof poolEntry?.systemPromptAppend === "string" ? poolEntry.systemPromptAppend : "";

  // MIG-7 + C-02：agent 实际在跑的权限模式（appliedPermMode）。setPermMode 同步更新空闲池 permMode 时
  // 不改 appliedPermMode，从而下次复用若两者不符会自动 applyMode。
  let effectivePermMode = poolEntry?.appliedPermMode || poolEntry?.permMode || "default";
  // 向 agent 申请切模式；被拒时发 error 事件并把三处模式纠回被拒前的实际值（再发 perm_mode 事件）。
  const applyMode = async (mode) => {
    const prev = effectivePermMode;
    const modeId = mapUiModeToAcp(mode, sessModes?.availableModes);
    if (!modeId) return false;
    try {
      await client.request("session/set_mode", { sessionId: activeSessionId, modeId }, 5000);
      effectivePermMode = mode;
      return true;
    } catch (e) {
      permMode = prev;
      state.permMode = prev;
      if (run) run.permMode = prev;
      emit({ type: "error", message: tz("切换权限模式失败（agent 拒绝了 {mode}）：{msg}", { mode, msg: String(e?.message || e) }) });
      emit({ type: "perm_mode", mode: prev });
      return false;
    }
  };

  const dropActiveBg = (tid) => {
    let removed = false;
    const poolScope = activeSessionId ? `pool:${activeSessionId}` : "";
    const parentPid = clientRef?.child?.pid;
    const killShellItem = (item) => {
      if (item && (item.type === "shell" || item.type === "daemon") && typeof item.childKey === "string" && item.childKey.length > 0) {
        try { killBgChildTree(parentPid, item.childKey); } catch {}
      }
    };
    const stopAgentRec = (rec) => {
      if (!rec || rec.status !== "running") return;
      rec.status = "stopped";
      if (rec.convId) state.reportedAgentConvs?.delete(rec.convId.toLowerCase());
      let rf = null;
      if (cwd && (activeSessionId || state.sessionId)) {
        try {
          rf = acpAgentDone(cwd, activeSessionId || state.sessionId, {
            id: rec.id,
            dir: state.acpAgentDirs?.get(rec.id) || null,
            name: rec.name || "agent",
            status: "stopped",
            why: "已停止",
            report: "",
          });
        } catch {}
      }
      const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "agent", by: rec.by || "main", status: "stopped", why: "已停止", ...(rf ? { file: rf } : {}), at: Date.now() };
      appendAgMarkSegment(state, agEv);
      emit(agEv);
    };
    const clearToolBgRef = (rm) => {
      const t = rm?.toolId ? state.tools.get(rm.toolId) : null;
      if (t) t.bgTaskId = null;
    };
    if (tid) {
      const sid = String(tid);
      retireTaskRef(sid);
      const matchItem = (x) => {
        if (!x) return false;
        const a = String(x.id || ""), b = String(x.taskId || "");
        return a === sid || b === sid || (!sid.includes("/") && (a.endsWith("/" + sid) || b.endsWith("/" + sid)));
      };
      const item = bgTasks.get(sid) || poolEntry?.bgTasks?.get(sid)
        || [...bgTasks.values(), ...(poolEntry?.bgTasks?.values() || [])].find(matchItem) || null;
      killShellItem(item);
      if (item) {
        turnNudgedBgTasks.add(item.id);
        if (item.taskId) turnNudgedBgTasks.add(item.taskId);
        retireTaskItem(item);
      }
      const rec = state.acpAgents?.get(item?.id || sid) || state.acpAgents?.get(sid) || null;
      if (rec && rec.status === "running" && (!item || item.type === "agent" || item.type === "workflow")) {
        stopAgentRec(rec);
        removed = true;
      }
      const notified = new Set();
      const onStopShell = (rm) => {
        retireTaskItem(rm);
        clearToolBgRef(rm);
        if (!rm?.toolId || notified.has(rm.toolId)) return;
        notified.add(rm.toolId);
        (state.stoppedBgToolIds ||= new Set()).add(rm.toolId);
        emitShellSubDone(rm, "stopped", emit);
      };
      const extraIds = rec?.convId ? [rec.convId] : null;
      if (removeBgTaskAndDependents(turnScope, bgTasks, sid, onStopShell, extraIds)) removed = true;
      if (poolEntry?.bgTasks && poolEntry.bgTasks !== bgTasks && removeBgTaskAndDependents(poolScope, poolEntry.bgTasks, sid, onStopShell, extraIds)) removed = true;
    } else {
      for (const item of bgTasks.values()) {
        killShellItem(item);
        clearToolBgRef(item);
        turnNudgedBgTasks.add(item.id);
        if (item.taskId) turnNudgedBgTasks.add(item.taskId);
        retireTaskItem(item);
        if (item?.toolId) (state.stoppedBgToolIds ||= new Set()).add(item.toolId);
        emitShellSubDone(item, "stopped", emit);
      }
      if (poolEntry?.bgTasks && poolEntry.bgTasks !== bgTasks) {
        for (const item of poolEntry.bgTasks.values()) retireTaskItem(item);
      }
      for (const rec of state.acpAgents?.values() || []) {
        if (rec && rec.status === "running") {
          stopAgentRec(rec);
          removed = true;
        }
      }
      if (bgTasks.size > 0 || poolEntry?.bgTasks?.size > 0) removed = true;
      clearAllBgExpiryTimers(turnScope);
      if (poolScope) clearAllBgExpiryTimers(poolScope);
      bgTasks.clear();
      if (poolEntry?.bgTasks && poolEntry.bgTasks !== bgTasks) poolEntry.bgTasks.clear();
    }
    if (removed) syncBg();
    return removed;
  };
  if (poolEntry) {
    poolEntry.dropActiveBg = dropActiveBg;
    poolEntry.onForceDowngrade = () => {
      skipPermsDowngraded = true;
      canKeep = false;
      if (run) run.aborted = true;
      try { run?.cancelAcp?.(); } catch {}
      destroyClient({ immediate: true });
    };
  }

  let turnPersisted = false;
  let activeBgTimer = null;
  const clearActiveBgWatch = () => {
    if (activeBgTimer) { clearInterval(activeBgTimer); activeBgTimer = null; }
  };
  const persistInterruptedTurn = (reasonMsg) => {
    if (turnPersisted || !activeSessionId || !state.promptSent) return;
    turnPersisted = true;
    for (const tool of state.tools.values()) {
      if (!tool.done) {
        if (run?.aborted) {
          tool.cancelled = true;
          tool.isError = false;
        } else {
          tool.isError = true;
        }
        if (!tool.output) tool.output = run?.aborted ? "（已中断）" : `（回合异常中断：${reasonMsg}）`;
        emitToolResult(tool, emit, state);
      } else if (run?.aborted && !tool.cancelled && tool.isError && isAcpCanceledToolOutput(tool.output)) {
        // agy 在收到 session/cancel 后会抢先发 status="failed" + "Command was terminated by signal or canceled."，
        // 随后才中断回合：此处将抢先落成红框的被取消工具纠回 cancelled，保留后台真实日志且不误标失败。
        tool.cancelled = true;
        tool.isError = false;
        emitToolResult(tool, emit, state);
      }
      state.knownToolIds.add(tool.id);
    }
    const isCompactCmd = /^\/compact(?:\s|$)/i.test(String(prompt || "").trim());
    const intDurMs = Date.now() - t0;
    const isInterrupted = !run?.retired;
    if (run?.auto === "bg") {
      persistAcpAssistantOnly({
        cwd,
        sessionId: activeSessionId,
        assistantText: state.text,
        thinking: state.thinking,
        tools: [...state.tools.values()],
        segments: state.segments,
        model: model || sessModels?.currentModelId || "antigravity",
        usage: state.usage,
        durationMs: intDurMs,
        interrupted: isInterrupted,
      });
    } else if (!isCompactCmd || state.text || state.tools.size) {
      persistAcpTurn({
        cwd,
        sessionId: activeSessionId,
        userText: displayPrompt != null ? displayPrompt : prompt,
        assistantText: state.text,
        thinking: state.thinking,
        tools: [...state.tools.values()],
        segments: state.segments,
        model: model || sessModels?.currentModelId || "antigravity",
        usage: state.usage,
        durationMs: intDurMs,
        existingUserUuid: state.persistedUserUuid || null,
        interrupted: isInterrupted,
      });
    }
  };

  let activePromptAbortCtrl = null;
  if (run) {
    run.child = client ? client.child : null;
    run.preSpawn = !client;
    if (reused) {
      run.originRunId = originRunId;
      run.childStart = run.turnStartTicks ?? originStart;
    }
    run.dropAcpBg = dropActiveBg;
    // 停止只停当前 prompt，不销毁保活进程：进程留在池里供下轮复用（B10）。
    // W3-F2 + 5.4：未发 prompt 前（冷启握手或复用轮次的 pre-prompt set_config_option/set_mode）尚无可用 prompt 可 cancel，
    // 立刻 destroyClient 让在途 RPC 立即失败收尾，不再等待 10s。
    // 若 prompt 已发但 agent 10s 内不响应 session/cancel，queue.forceEnd 会调用 forceFinish 同步落盘并立即 SIGKILL 销毁卡死客户端，防双进程脑裂与落盘交错（C-02 + S-3/P2-6）。
    run.cancelAcp = () => {
      if (!state.promptSent) {
        canKeep = false;
        destroyClient();
        return;
      }
      try { activePromptAbortCtrl?.abort(); } catch {}
      if (activeSessionId && client) client.notify("session/cancel", { sessionId: activeSessionId });
    };
    run.forceKillAcp = () => {
      try { activePromptAbortCtrl?.abort(); } catch {}
      canKeep = false;
      destroyClient({ immediate: true });
    };
    run.forceFinish = () => {
      try { activePromptAbortCtrl?.abort(); } catch {}
      try { persistInterruptedTurn("forced stop"); } catch {}
      canKeep = false;
      destroyClient({ immediate: true });
    };
    // set_mode 被 agent 拒绝时返回 false 并发 error 事件，不再静默返回 true（B11）。
    // 被拒时 applyMode 会把模式纠回被拒前的实际值并再发 perm_mode 事件（MIG-7）。
    // W3-F1：本地保留用户所选模式，发往服务端时经 serverModeOf 钳制，防止绕过 disallowedTools。
    run.setMode = (mode) => {
      permMode = mode;
      state.permMode = mode;
      run.permMode = mode;
      if ((reused ? !!poolEntry?.spawnedSkipPerms : useSkipPermsFlag) && mode !== "bypassPermissions") {
        skipPermsDowngraded = true;
        if (safeMode()) {
          // TLA-P1-1：开启安全模式降权正在跑的 skip-perms 进程时立即中止销毁，不等整轮结束
          canKeep = false;
          run.aborted = true;
          try { run.cancelAcp?.(); } catch {}
          destroyClient({ immediate: true });
          return Promise.resolve(true);
        }
      }
      if (activeSessionId && client && !client.closed) return applyMode(serverModeOf(mode));
      return Promise.resolve(true);
    };
  }

  let usedLoad = false;
  // 本轮进来时用户指着的旧会话号；agent 不支持 resume/load 时会被静默换成新会话（B8），要明示
  const requestedSessionId = activeSessionId;
  let sessionSwitched = false;
  // MIG-6 + 7.2：agent 确认生效的 effort / model（池里只记确认生效的；不记未生效的请求值，否则下轮以为已生效不再重发）
  // agentEffort：真正发给 agy 的思考强度；OpenAI 兼容接口传空（由本机转发层按 per-effort 密钥直注 reasoning_effort）。
  const switchEffort = agentEffort == null ? effort : agentEffort;
  let effortApplied = null;
  let modelApplied = null;
  let activeModel = model || "antigravity";

  try {
    if (!reused) {
      const coldInit = async () => {
        if (run?.aborted) throw new Error("aborted before spawn");
        if (typeof syncSettings === "function") await syncSettings();
        if (run?.aborted) throw new Error("aborted before spawn");
        // TLA-P1-1：等 withAgySettingsLock / syncSettings 期间安全模式可能已开启，spawn 前一刻重算旗标与 poolKey
        if (safeMode() && (permMode === "bypassPermissions" || permMode === "acceptEdits" || permMode === "auto")) {
          permMode = "default";
          state.permMode = "default";
          if (run) run.permMode = "default";
        }
        useSkipPermsFlag = isDefaultAgyArgs && !safeMode() && permMode === "bypassPermissions" && !restrictMode && !hasDisallowed && !restrictedRun;
        effectiveArgs = buildEffectiveArgs(useSkipPermsFlag);
        pKey = poolKey({ bin, args: effectiveArgs, cwd, authType, apiKey, env, extraEnv, extraModels, addDirs: extraDirs, mcpServers, safeMode: safeMode() });
        client = createAcpClient({
          bin,
          args: effectiveArgs,
          cwd,
          env,
          ...makeHandlers(),
        });
        clientRef = client;
        originStart = procStart(client.child?.pid) ?? nowTicks();
        liveMeta = { client, originRunId, originStart, sessionId: activeSessionId || "", acpAgents: null, acpAgentDirs: null };
        ACP_LIVE_CLIENTS.set(client, liveMeta);
        client.child?.once?.("close", () => ACP_LIVE_CLIENTS.delete(client));
        client.child?.once?.("error", () => ACP_LIVE_CLIENTS.delete(client));
        if (run) {
          run.child = client.child;
          run.preSpawn = false;
          run.originRunId = originRunId;
          run.childStart = originStart;
        }
        // 1. initialize
        const initRes = await client.request("initialize", {
          protocolVersion: ACP_PROTOCOL_VERSION,
          clientCapabilities: { fs: { readTextFile: false, writeTextFile: false }, terminal: false },
          clientInfo: { name: "hachimia", version: process.env.CCAPP_APP_VERSION || "0.1.0" },
        }, 30000);
        if (initRes?.agentInfo?.version) {
          setLastInit({ version: String(initRes.agentInfo.version) });
        }
        if (run?.aborted) throw new Error("aborted");

        // 2. authenticate（若 agent 声明了 authMethods 且我们指定了认证方式）
        const authMethods = Array.isArray(initRes?.authMethods) ? initRes.authMethods : [];
        const isVendorApiKey = typeof authType === "string" && authType !== "gemini-api-key" && /-api-key$/.test(authType);
        if (isVendorApiKey) log(`[agy-acp] ${authType}：非 ACP 官方认证方法，跳过 authenticate（agy 无通用第三方 bearer 通道，见 rem-C2；仅 protocol:"gemini" 的厂商经 agyEnv/settings 交 key）`);
        if (authType && !isVendorApiKey && authMethods.length && !authMethods.some((m) => m.id === authType)) {
          const declared = authMethods.map((m) => m.id).filter(Boolean).join(", ") || "(无)";
          throw new Error(`[agy-acp] agent 未声明认证方式 ${authType}（已声明：${declared}），无法按该方式认证`);
        }
        if (authType && !isVendorApiKey && authMethods.some((m) => m.id === authType)) {
          const authParams = { methodId: authType };
          if (authType === "gemini-api-key" && apiKey) {
            authParams._meta = { "api-key": apiKey };
          }
          try {
            await client.request("authenticate", authParams, 20000);
          } catch (e) {
            if (/already (authenticated|authorized|logged in|signed in)|authentication (not required|not needed)/i.test(e.message || "")) {
              log(`[agy-acp] authenticate(${authType})：已认证过，继续`);
            } else {
              throw new Error(`[agy-acp] authenticate(${authType}) 失败：${e.message}`);
            }
          }
        }

        if (run?.aborted) throw new Error("aborted");
        // 3. 优先 session/resume（无历史重放），其次回落 session/load，最后 session/new
        const caps = initRes?.agentCapabilities || {};
        promptCapabilities = caps.promptCapabilities || null;
        canClose = Boolean(caps.sessionCapabilities?.close || caps.session_capabilities?.close);
        canLogout = Boolean(caps.auth?.logout);
        supportsSysPromptAppend = Boolean(caps._meta?.antigravity?.systemPrompt?.append);
        appliedSysAppend = (supportsSysPromptAppend && typeof systemPromptAppend === "string" && systemPromptAppend.length > 0)
          ? systemPromptAppend
          : "";
        const sessionMetaParam = buildSessionMeta({ mcpServers, systemPromptAppend, supportsSysPromptAppend, env });
        const canResume = !!(caps.sessionCapabilities?.resume || caps.session_capabilities?.resume);
        const canLoad = !!(caps.loadSession || caps.load_session || caps.sessionCapabilities?.load || caps.session_capabilities?.load);
        // agy 1.5.13 的 BuildInitializeResult 未声明 sessionCapabilities.additionalDirectories，
        // 但其 sessionWorkspaceDirs 实际读取 NewSessionParams.AdditionalDirs（否则 /sdcard/hachimia 等附加目录会被当成越界目录拦截）。
        const extraDirParam = extraDirs.length ? { additionalDirectories: extraDirs } : {};
        let sessRes = null;
        let resumeErr = null;
        let loadErr = null;
        if (requestedSessionId && canResume) {
          try {
            sessRes = await client.request("session/resume", {
              sessionId: requestedSessionId,
              cwd,
              mcpServers,
              ...extraDirParam,
              ...sessionMetaParam,
            }, 45000);
          } catch (e) {
            resumeErr = e;
            log(`[agy-acp] session/resume 失败，尝试 session/load: ${e.message}`);
          }
        }
        if (!sessRes && requestedSessionId && canLoad) {
          try {
            sessRes = await client.request("session/load", {
              sessionId: requestedSessionId,
              cwd,
              mcpServers,
              ...extraDirParam,
              ...sessionMetaParam,
            }, 90000);
            usedLoad = true;
          } catch (e) {
            loadErr = e;
            log(`[agy-acp] session/load 失败（保留原会话号不静默新建）: ${e.message}`);
          }
        }
        if (!sessRes && requestedSessionId && (canResume || canLoad)) {
          const why = loadErr?.message || resumeErr?.message || "恢复会话失败";
          throw new Error(tz("无法恢复原会话（{why}），已保留当前会话未新建，请重试或手动开启新对话", { why }));
        }
        if (!sessRes) {
          sessRes = await client.request("session/new", {
            cwd,
            mcpServers,
            ...extraDirParam,
            ...sessionMetaParam,
          }, 30000);
          if (!sessRes?.sessionId) throw new Error(tz("新建会话失败：Agent 没有返回会话号，请重试"));
          activeSessionId = sessRes.sessionId;
          if (liveMeta) liveMeta.sessionId = activeSessionId;
        }
        if (requestedSessionId && activeSessionId && activeSessionId !== requestedSessionId) {
          sessionSwitched = true;
          emit({ type: "note", key: "acp-session-switched", text: tz("旧会话无法恢复（Agent 不支持恢复或恢复失败），已新建会话继续。本轮写进了新会话，旧会话的历史仍保留在本地记录中。") });
        }
        sessModels = sessRes?.models || null;
        sessModes = sessRes?.modes || null;
        sessConfig = Array.isArray(sessRes?.configOptions) ? sessRes.configOptions : null;
        activeModel = model || sessModels?.currentModelId || "antigravity";
        const tier = sessRes?._meta?.antigravity?.tier;
        if (tier?.name) {
          setLastInit({ tier: String(tier.name) });
          noteAuthTier(tier);
        }
      };
      if (typeof syncSettings === "function") await withAgySettingsLock(coldInit);
      else await coldInit();
    }

    state.sessionId = activeSessionId;
    if (run) run.sessionId = activeSessionId;
    const ensureLiveAgentsMeta = (m) => {
      if (!m) return;
      if (activeSessionId) m.sessionId = activeSessionId;
      m.acpAgents = (state.acpAgents ||= new Map());
      m.acpAgentDirs = (state.acpAgentDirs ||= new Map());
    };
    if (liveMeta) ensureLiveAgentsMeta(liveMeta);
    else if (client && ACP_LIVE_CLIENTS.has(client)) ensureLiveAgentsMeta(ACP_LIVE_CLIENTS.get(client));
    if (poolEntry && activeSessionId) poolEntry.sessionId = activeSessionId;
    // C6：agent 明确列出可用模型、所选模型不在其中时，不得静默跳过 set_config_option、
    // 又在下面的 init 里宣称已切到新模型——在 init 发出前就失败，让调用方知道没切过去。
    // agent 没列清单（两处都不是数组）时沿用旧行为：直接发 set_config_option，由 agent 决定。
    // agentModel：真正发给 agy 的模型名。OpenAI 兼容接口传空（模型由本机转发层替换），
    // 其余厂商不传 = 与界面显示的 model 相同。
    const switchModel = agentModel == null ? model : agentModel;
    const cfgModelOpts = sessConfig?.find((c) => c.id === "model")?.options;
    const availModels = sessModels?.availableModels;
    const modelListsDeclared = (Array.isArray(cfgModelOpts) && cfgModelOpts.length > 0)
      || (Array.isArray(availModels) && availModels.length > 0);
    const modelOffered = !modelListsDeclared
      || (Array.isArray(cfgModelOpts) && cfgModelOpts.some((o) => o.value === switchModel || o.id === switchModel))
      || (Array.isArray(availModels) && availModels.some((m) => m.modelId === switchModel || m.id === switchModel));
    const modelSwitchNeeded = !!(switchModel && (!reused || poolEntry?.model !== model));
    if (modelSwitchNeeded && !modelOffered) {
      const offered = [
        ...(Array.isArray(availModels) ? availModels.map((m) => m.modelId || m.id).filter(Boolean) : []),
        ...(Array.isArray(cfgModelOpts) ? cfgModelOpts.map((o) => o.value || o.id).filter(Boolean) : []),
      ];
      throw new Error(`[agy-acp] agent 不提供模型 ${switchModel}（可用：${[...new Set(offered)].join(", ") || "(无)"}），无法切换`);
    }
    activeModel = model || sessModels?.currentModelId || "antigravity";
    const capsNow = buildCapabilities();
    emit({
      type: "init",
      sessionId: activeSessionId,
      ...(sessionSwitched && requestedSessionId ? { switchedFrom: requestedSessionId } : {}),
      model: activeModel,
      permissionMode: permMode,
      tools: capsNow.tools,
      slashCommands: capsNow.slashCommands,
      skills: capsNow.skills,
      agents: capsNow.agents,
      plugins: capsNow.plugins,
      mcpServers: capsNow.mcpServers,
      version: capsNow.version,
      tier: capsNow.tier,
      protocol: "acp",
    });

    // 4. 可选：应用模型、思考强度与权限模式（兼容 models.availableModels 与 configOptions）
    //    模型不在清单里时上面已在 init 前抛错，这里只剩“清单没列 / 在清单里”两种情况，直接发。
    //    7.2：对照 MIG-6，禁止 .catch(()=>{}) 吞掉失败；被拒绝时发 note 并留 modelApplied=null，保留旧 poolEntry.model 以便下轮重试。
    //    冷启动若因网络 / TLS 超时导致 agy 模型表完全未就绪（sessModels 与 sessConfig 均为空，且 set_config_option 失败或返回空/无 model 的 configOptions），
    //    先短等重试 1 次；仍未就绪则直接失败并销毁半初始化进程，绝不继续发必挂的 session/prompt 往会话里写坏气泡。
    const isMissingModelConfigRes = (res) => {
      if (!res || typeof res !== "object" || !Object.hasOwn(res, "configOptions")) return false;
      if (!Array.isArray(res.configOptions) || res.configOptions.length === 0) return true;
      const mCfg = res.configOptions.find((c) => c?.id === "model");
      if (!mCfg) return true;
      if (Array.isArray(mCfg.options) && mCfg.options.length === 0) return true;
      return false;
    };
    const isModelConfigUnavailableErr = (err) => /failed to get model config|no model configuration|loadCodeAssist|fetchAvailableModels|TLS handshake timeout|model infos from API server/i.test(String(err?.message || err || ""));
    const coldNoModels = !reused && !modelListsDeclared && !sessModels?.currentModelId;
    if (modelSwitchNeeded) {
      const trySetModel = async () => {
        const res = await client.request("session/set_config_option", {
          sessionId: activeSessionId,
          configId: "model",
          value: switchModel,
        }, 10000);
        if (isMissingModelConfigRes(res)) {
          return { ok: false, missingConfig: true, err: null, res };
        }
        if (Array.isArray(res?.configOptions) && res.configOptions.length > 0) {
          sessConfig = res.configOptions;
        }
        return { ok: true, missingConfig: false, err: null, res };
      };
      let modelRes;
      try {
        modelRes = await trySetModel();
      } catch (e) {
        modelRes = { ok: false, missingConfig: coldNoModels || isModelConfigUnavailableErr(e), err: e, res: null };
      }
      if (!modelRes.ok && modelRes.missingConfig) {
        if (run?.aborted) throw new Error("aborted");
        const delayMs = Math.max(0, Number(modelRetryDelayMs) || 0);
        if (delayMs > 0) {
          log(`[agy-acp] 模型列表尚未就绪，${delayMs}ms 后重试切换到 ${switchModel}`);
          const waitUntil = Date.now() + delayMs;
          while (Date.now() < waitUntil) {
            if (run?.aborted) throw new Error("aborted");
            await new Promise((r) => setTimeout(r, Math.min(100, Math.max(10, waitUntil - Date.now()))));
          }
        }
        if (run?.aborted) throw new Error("aborted");
        try {
          modelRes = await trySetModel();
        } catch (e) {
          modelRes = { ok: false, missingConfig: coldNoModels || isModelConfigUnavailableErr(e), err: e, res: null };
        }
      }
      if (modelRes.ok) {
        modelApplied = switchModel;
      } else if (modelRes.missingConfig) {
        canKeep = false;
        destroyClient();
        const why = modelRes.err ? String(modelRes.err?.message || modelRes.err) : "agent 返回空模型列表";
        throw new Error(`[agy-acp] 未能拉取可用模型列表，无法切换到 ${switchModel}（可能是冷启动网络或 TLS 超时），请重试：${why}`);
      } else {
        emit({ type: "note", key: "acp-model-rejected", text: tz("模型「{model}」设置被 agent 拒绝（{msg}），已按默认跑。", { model: switchModel, msg: String(modelRes.err?.message || modelRes.err) }) });
      }
    } else if (switchModel && reused && poolEntry?.model === model) {
      modelApplied = switchModel;
    }
    // MIG-6：thought_level 不在 agent 的 options 里时不得静默跳过——发 note 明示
    // “该模型不支持此档位，已按默认跑”，不发 set_config_option；被 agent 拒绝时同样发 note，
    // 绝不 .catch(()=>{}) 吞掉。两种情况 effortApplied 都留 null，池里不记为已生效，下轮重发。
    if (switchEffort && (!reused || poolEntry?.effort !== switchEffort)) {
      const effOpts = sessConfig?.find((c) => c.id === "thought_level")?.options;
      if (Array.isArray(effOpts) && !effOpts.some((o) => o.value === switchEffort)) {
        emit({ type: "note", key: "acp-effort-unsupported", text: tz("该模型不支持思考强度「{effort}」，已按默认跑。", { effort: switchEffort }) });
      } else {
        try {
          const effRes = await client.request("session/set_config_option", {
            sessionId: activeSessionId,
            configId: "thought_level",
            value: switchEffort,
          }, 10000);
          if (Array.isArray(effRes?.configOptions) && effRes.configOptions.length > 0) {
            sessConfig = effRes.configOptions;
          }
          const missingEffCfg = !!(effRes && typeof effRes === "object" && Object.hasOwn(effRes, "configOptions")
            && (!Array.isArray(effRes.configOptions) || !effRes.configOptions.some((c) => c?.id === "thought_level")));
          if (!missingEffCfg) effortApplied = switchEffort;
        } catch (e) {
          emit({ type: "note", key: "acp-effort-rejected", text: tz("思考强度「{effort}」设置被 agent 拒绝（{msg}），已按默认跑。", { effort: switchEffort, msg: String(e?.message || e) }) });
        }
      }
    } else if (switchEffort && reused && poolEntry?.effort === switchEffort) {
      effortApplied = switchEffort;   // 复用且池里记着已生效：本轮没重发，但仍是已生效的状态
    }
    const wantServerMode = serverModeOf(permMode);
    if (wantServerMode && (!reused || effectivePermMode !== wantServerMode)) {
      // MIG-7 + C-02 + W3-F1 + S-2：服务端模式经 serverModeOf 钳制；restrictMode 下收紧失败必须 fail-closed 中止本轮
      const modeOk = await applyMode(wantServerMode);
      if (restrictMode && !modeOk) {
        canKeep = false;
        destroyClient();
        throw new Error("failed to restrict server permission mode for disallowedTools");
      }
    }

    // 若走的是 session/load 回落路径，排空异步重放再开闸（B3）：
    // 以前只在「load 返回时已经见过重放」才等，重放在 load 返回后才开始到时不等直接发 prompt，
    // 重放随后到达即混进本轮。现在 load 后必等：至少等 600ms 让迟到重放落地，
    // 期间有重放就按 200ms 静默期顺延，最多等 1500ms，避免长会话每次续跑都拖太久。
    if (usedLoad) {
      const drainStart = Date.now();
      const waitEnd = drainStart + 1500;
      while (Date.now() < waitEnd) {
        if (run?.aborted) throw new Error("aborted");
        const quietMs = Date.now() - state.replaySeenAt;
        if (Date.now() - drainStart >= 600 && quietMs >= 200) break;
        await new Promise((r) => setTimeout(r, 60));
      }
    }

    if (run?.aborted) throw new Error("aborted");
    // 5. session/prompt
    const isCompactCmd = /^\/compact(?:\s|$)/i.test(String(prompt || "").trim());
    const isBgWake = run?.auto === "bg";
    // P1-17：54 分钟闲置压缩冷启时 poolEntry 为 null，回读传入的 preCompactCtx 或会话尾部 context_tokens
    let preCompactCtx = Number(poolEntry?.lastContextTokens) || Number(run?.preCompactCtx) || 0;
    if (isCompactCmd && !preCompactCtx && activeSessionId) {
      try {
        const sf = findExistingAcpSessionFile(activeSessionId);
        if (sf) {
          const st = fs.statSync(sf);
          const tailCap = Math.min(st.size, 256 << 10);
          if (tailCap > 0) {
            const fd = fs.openSync(sf, "r");
            try {
              const b = Buffer.allocUnsafe(tailCap);
              const n = fs.readSync(fd, b, 0, tailCap, st.size - tailCap);
              const ls = b.subarray(0, n).toString("utf8").split("\n").reverse();
              for (const l of ls) {
                if (!l.includes('"usage"')) continue;
                try {
                  const j = JSON.parse(l);
                  const u = j?.message?.usage || j?.usage;
                  const ct = Number(u?.context_tokens) || ((Number(u?.input_tokens) || 0) + (Number(u?.cache_read_input_tokens) || 0) + (Number(u?.cache_creation_input_tokens) || 0));
                  if (ct > 0) { preCompactCtx = ct; break; }
                } catch {}
              }
            } finally { fs.closeSync(fd); }
          }
        }
      } catch {}
    }
    if (isCompactCmd) emit({ type: "compacting" });
    else emit({ type: "phase", phase: "wait" });
    // 从这里起的事件才算这一轮：之前的都是 agy 重放的历史（见 translateAcpUpdate 的守卫）
    state.isCompact = isCompactCmd;
    state.promptSent = true;
    state.sawCompacted = false;
    state.text = ""; state.thinking = ""; state.segText = ""; state.segThinking = ""; state.tools.clear(); state.segments = [];
    // 首轮 / 普通回合在发出 session/prompt 前就先把用户行落盘，让新会话立刻出现在侧栏与 /api/sessions；
    // timestamp 确保 >= run.startedAt，使进行中重开该会话时 excludeFrom 过滤掉此行、与 live SSE 不重画。
    if (activeSessionId && !isCompactCmd && !isBgWake) {
      const userTs = new Date(Math.max(Date.now(), (run?.startedAt || 0) + 1)).toISOString();
      state.persistedUserUuid = persistAcpUserTurn({
        cwd,
        sessionId: activeSessionId,
        userText: displayPrompt != null ? displayPrompt : prompt,
        timestamp: userTs,
      });
      try { onSessionFileReady?.(activeSessionId); } catch {}
    }
    let lastBgProgressAt = 0;
    let promptCpuTicks = readProcCpuTicks(client?.child?.pid);
    const effIdleMs = idleTimeoutMs > 0 ? idleTimeoutMs : ACP_DEFAULT_PROMPT_TIMEOUT_MS;
    // P1-10：不再把 bgExtendWindowMs 硬截顶在 5 分钟（导致安静跑超 5 分钟的长子代理/构建任务在 30 分钟检测点被误杀）
    const bgExtendWindowMs = Math.max(effIdleMs, 1000);
    const promptTimeoutCfg = timeoutMs > 0
      ? { timeoutMs }
      : {
          idleTimeoutMs: effIdleMs,
          maxTotalMs: ACP_MAX_PROMPT_TIMEOUT_MS,
          shouldExtend: () => {
            if (pendingPermCount > 0 || run?.perms?.size > 0) return true;
            const now = Date.now();
            if (bgTasks.size > 0) {
              for (const t of bgTasks.values()) {
                if (t?.oneShot && t.expiresAt > now) return true;
              }
              if (lastBgProgressAt > 0 && now - lastBgProgressAt < bgExtendWindowMs) return true;
              // 若常驻 agy 进程或非 daemon 后台子进程仍真实活跃（CPU 滴答增长 / 日志写入 / 子进程存活），允许在 maxTotalMs 上限内续期
              const act = acpChildActive(client?.child?.pid, promptCpuTicks, now);
              if (act.cpuTicks >= 0) promptCpuTicks = act.cpuTicks;
              if (act.active) return true;
              const liveKids = listAcpChildren(client?.child?.pid);
              if (liveKids && liveKids.some((c) => !daemonChildKeys.has(c.key))) return true;
            }
            return false;
          },
        };
    // 新建常驻 agy 进程在发首轮 session/prompt 前拍一次基线快照：
    // 将此时已存在的内部/stdio MCP 直接子进程全部记入 knownChildKeys 与 daemonChildKeys，避免后续误归属给后台 shell 任务
    if (!reused) {
      const baseKids = listAcpChildren(client.child?.pid);
      if (baseKids) {
        for (const c of baseKids) {
          knownChildKeys.add(c.key);
          daemonChildKeys.add(c.key);
        }
      }
    }
    // 在途后台任务实时观测器（解决 agy acp 1.5.13 后台化 run_command 不发 completed/content、外层 session/prompt 挂起期间前端无反馈与 30 分钟误杀）：
    // 1) 对比本轮开始前的 tasks/ 快照，发现新落盘的 task-<N>.log 并绑定到未决 run_command/run_workflow 工具卡，立刻挂入 bgTasks；
    // 2) 轻量 stat 跟踪任务日志与子代理 transcript.jsonl 体积/活跃度，仅在字节增长时按尾部 4KB 推给 tool_update 与 phase: "bg"；
    // 3) 有真实日志/子代理进展时刷新 lastBgProgressAt 供 shouldExtend 续期，纯假死不续期；
    // 4) 若已归属的在途非 daemon shell 子进程全部退出且静默超 inflightStallWarnMs，提示用户避免干等 30 分钟。
    const turnStartMs = Date.now();
    // 冷启新进程（非复用且无遗留活跃子代理）先将 subagentScanCursor 对齐到父会话 transcript.jsonl 当前 EOF，
    // 彻底杜绝重启 / 空闲回收后把旧轮次已完工子代理误绑给本轮新派子代理（P0-2）
    if (!reused && activeSessionId && brainDir && subagentScanCursor.offset === 0 && !(state.acpAgents?.size > 0)) {
      try {
        const pLog = path.join(brainDir, String(activeSessionId), ".system_generated", "logs", "transcript.jsonl");
        const pSt = fs.statSync(pLog);
        if (pSt.isFile() && pSt.size > 0) subagentScanCursor.offset = pSt.size;
      } catch {}
    }
    const preTurnLogs = new Map();
    for (const l of scanAcpTaskLogs(activeSessionId, brainDir, 0)) {
      preTurnLogs.set(l.shortId, { size: l.size, mtimeMs: l.mtimeMs });
    }
    let lastBgSyncAt = 0;
    let bgSyncDirty = false;
    let lastBgPhaseKey = "";
    let lastBgPhaseAt = 0;
    let inflightGoneSince = 0;
    let stallWarned = false;
    state.lastRpcAt = turnStartMs;
    const pollActiveBg = () => {
      if (!state.promptSent || !activeSessionId || !client || client.closed) { clearActiveBgWatch(); return; }
      const pendingTools = [...state.tools.values()].filter((t) => !t.done);
      if (!pendingTools.length && !bgTasks.size && !(state.acpAgents?.size > 0) && !lastBgPhaseKey) return;
      const now = Date.now();
      let bgMetaChanged = false;
      let forceSync = false;

      // 1) 探测静默后台化的 run_command / run_workflow（agy 写了 task-<N>.log 却未发 tool_call_update）
      const unboundTools = pendingTools.filter((t) => {
        if (t.bgTaskId) return false;
        const k = classifyAcpTool(t.name, t.input, t.output);
        return k === "run_command" || k === "run_workflow";
      });
      if (unboundTools.length) {
        const logs = scanAcpTaskLogs(activeSessionId, brainDir, turnStartMs);
        const boundIds = new Set([...bgTasks.keys(), ...[...state.tools.values()].map((t) => t.bgTaskId).filter(Boolean)]);
        // agy 的 task-<step_index>.log 按步号单调递增且绝不复写旧文件：本轮前已存在或本轮已绑定/已结束的任务绝不重进候选，杜绝旧死日志劫持新命令
        const freshLogs = logs.filter((l) => {
          if (boundIds.has(l.fullId) || boundIds.has(l.shortId)) return false;
          if (retiredTaskIds.has(l.fullId) || retiredTaskIds.has(l.shortId)) return false;
          return !preTurnLogs.has(l.shortId);
        });
        if (freshLogs.length) {
          const taskDescs = readAcpTaskDescriptions(activeSessionId, brainDir);
          const normWs = (s) => String(s || "").replace(/\s+/g, " ").trim();
          const isTimeEligible = (l, t) => l.mtimeMs >= ((Number(t?.startedAt) || turnStartMs) - 2000);
          const matchesWantDesc = (t, wantNorm) => {
            const inp0 = t.input && typeof t.input === "object" ? t.input : {};
            const title0 = t.rawTitle && !/^(?:run\s+)?(?:run_command|run_workflow|manage_task|schedule)$/i.test(String(t.rawTitle).trim())
              ? t.rawTitle
              : "";
            return [inp0.CommandLine, inp0.Description, inp0.description, inp0.toolSummary, inp0.command, inp0.ScriptPath, title0]
              .some((v) => typeof v === "string" && v.trim() && normWs(v) === wantNorm);
          };
          const pickDue = (list) => list.map((t) => {
            const kTool = classifyAcpTool(t.name, t.input, t.output);
            const waitMs = Number(t.input?.WaitMsBeforeAsync);
            const threshold = Number.isFinite(waitMs) && waitMs > 0 ? Math.min(waitMs, 10000) : (kTool === "run_workflow" ? 200 : 10000);
            const started = t.startedAt || turnStartMs;
            return { t, dueAt: started + threshold, ok: now - started >= threshold };
          }).filter((x) => x.ok).sort((a, b) => a.dueAt - b.dueAt);

          const bindLogToTool = (l, cand) => {
            const k = classifyAcpTool(cand.name, cand.input, cand.output);
            const inp = cand.input && typeof cand.input === "object" ? cand.input : {};
            const titleCmd = String(cand.name || "").replace(/^run\s+/i, "").trim();
            const desc = String(
              inp.toolSummary || inp.description || inp.Description || inp.CommandLine
              || (titleCmd && titleCmd.toLowerCase() !== "run_command" ? titleCmd : "")
              || l.shortId
            ).trim().slice(0, 80);
            cand.bgTaskId = l.fullId;
            cand.logPath = l.logPath;
            cand.status = "background";
            retireTaskRef(l.fullId);
            retireTaskRef(l.shortId);
            // run_workflow 若已在 start 时按 cand.id 登记，原地补充 taskId/logPath/活性，绝不再插入第二条造成双挂
            const isExistingWf = k === "run_workflow" && bgTasks.has(cand.id);
            state.onBgAdd({
              id: isExistingWf ? cand.id : l.fullId,
              ...(isExistingWf ? { taskId: l.fullId } : {}),
              type: isExistingWf ? "workflow" : (inp.IsDaemon ? "daemon" : (k === "run_workflow" ? "workflow" : "shell")),
              desc,
              toolId: cand.id,
              logPath: l.logPath,
              observable: true,
              startedAt: cand.startedAt || now,
              lastActiveAt: Math.floor(l.mtimeMs) || now,
              bytes: l.size,
            });
            lastBgProgressAt = now;
            forceSync = true;
          };

          // 两阶段匹配（避免未具名或旧日志在单轮循环中抢走后面有精确 wantDesc 的新工具卡）：
          // Pass 1：仅处理 transcript 明确写明 Task Description 的日志；
          //         必须同时满足 wantDesc 精确一致与 mtimeMs >= startedAt - 2000，失配直接跳过、严禁落入 pickDue 盲绑！
          const fallbackLogs = [];
          for (const l of freshLogs) {
            const freeTools = unboundTools.filter((t) => !t.bgTaskId && isTimeEligible(l, t));
            const wantDesc = taskDescs?.get(l.shortId) || "";
            if (!wantDesc) {
              fallbackLogs.push(l);
              continue;
            }
            if (!freeTools.length) continue;
            const wantNorm = normWs(wantDesc);
            const cand = freeTools.find((t) => matchesWantDesc(t, wantNorm)) || null;
            if (cand) bindLogToTool(l, cand);
          }

          // Pass 2：仅对无 wantDesc 记录的新日志做时间合格兜底
          for (const l of fallbackLogs) {
            const freeTools = unboundTools.filter((t) => !t.bgTaskId && isTimeEligible(l, t));
            if (!freeTools.length) continue;
            const cand = freeTools.length === 1 ? freeTools[0] : (pickDue(freeTools)[0]?.t || null);
            if (cand) bindLogToTool(l, cand);
          }
        }
      }

      // 1b) 增量从父会话 transcript.jsonl 发现并强校验绑定子代理 convId / logPath（解决 agy acp 空 rawOutput 盲区）
      if (state.acpAgents?.size > 0) {
        if (discoverSubagentBindings({
          sessionId: activeSessionId,
          brainDir,
          agents: state.acpAgents,
          byConv: state.acpAgentsByConv,
          bgTasks,
          cursor: subagentScanCursor,
        })) {
          bgMetaChanged = true;
          forceSync = true;
        }
      }
      if (state.acpAgents?.size > 0 || state.reportedAgentConvs?.size > 0) {
        collectSubagentConvs();
      }

      // 2) 统一 stat 刷新已登记后台任务的日志体积 / 可观测活跃度与关联工具卡尾部输出
      const statRes = statBgTaskLogs({
        bgTasks,
        acpAgents: state.acpAgents,
        activeSessionId,
        brainDir,
        now,
        onObserved: (item, lp, st, grew) => {
          if (!item.toolId) return;
          const tool = state.tools.get(item.toolId);
          if (tool && !tool.done && (grew || tool._lastTailBytes == null)) {
            // 仅对 shell/daemon/workflow 任务日志截尾输出；子代理 transcript.jsonl 是原始 JSONL，不灌进工具卡 output
            const tail = item.type === "agent" ? "" : readTaskLogTail(lp, 4096);
            if (tail) tool._bgTail = tail;
            tool._lastTailBytes = st.size;
            tool.status = "background";
            emit({
              type: "tool_update",
              id: tool.id,
              name: tool.name,
              input: tool.input,
              status: "background",
              bgTaskId: item.id,
              logPath: lp,
              observable: true,
              bytes: st.size,
              lastActiveAt: item.lastActiveAt,
              ...(tail ? { output: tail } : {}),
            });
          }
        },
      });
      if (statRes.changed) bgMetaChanged = true;
      if (statRes.forceSync) forceSync = true;
      if (statRes.progressed) lastBgProgressAt = now;

      // 2b) 在途长轮次对称结算已完工子代理（P0-3：主轮次未结束、子代理中途交卷后 2s 内立即收口，杜绝一边「在跑」一边「静默」）
      if (state.acpAgents?.size > 0 && reconcileFinishedSubagents({
        agents: state.acpAgents,
        bgTasks,
        poolScope: turnScope,
        sessionId: activeSessionId,
        cwd,
        agentDirs: state.acpAgentDirs,
        reportedConvs: state.reportedAgentConvs,
        runId: run?.id || null,
        emitAg: (agEv) => { appendAgMarkSegment(state, agEv); emit(agEv); },
        brainDir,
        now,
      })) {
        bgMetaChanged = true;
        forceSync = true;
      }

      if (bgMetaChanged) bgSyncDirty = true;
      if (bgSyncDirty && (forceSync || now - lastBgSyncAt >= 4000)) {
        bgSyncDirty = false;
        lastBgSyncAt = now;
        syncBg();
      }

      // 3) 推送前端 phase: "bg"（模型已暂停吐字/思考且存在非常驻后台任务；排除纯常驻 daemon/cron 干扰正常轮次；
      //    纳入 newestActive 15s 窗口防细流输出 (<4KB) 误报静默；工具起止/正文思考后重置 key 防卡死「连接中」）
      if ((state.lastPhaseResetAt || 0) > lastBgPhaseAt || (state.lastOutputAt || 0) > lastBgPhaseAt) {
        lastBgPhaseKey = "";
      }
      const list = [...bgTasks.values()];
      const activePhaseTasks = list.filter((x) => x && x.type !== "daemon" && !(x.type === "monitor" && !x.oneShot));
      if (activePhaseTasks.length > 0 && (!state.lastOutputAt || now - state.lastOutputAt >= 1500)) {
        const totalBytes = activePhaseTasks.reduce((acc, x) => acc + (Number(x.bytes) || 0), 0);
        const silentCandidates = activePhaseTasks.filter((x) => x && !x.oneShot && x.type !== "daemon" && x.type !== "monitor" && x.observable && Number(x.lastActiveAt) > 0);
        const newestActive = silentCandidates.reduce((acc, x) => Math.max(acc, Number(x.lastActiveAt) || 0), 0);
        const silentEligible = silentCandidates.length > 0 && newestActive > 0;
        const silentBucket = silentEligible && now - newestActive >= 60000 ? Math.floor((now - newestActive) / 60000) : 0;
        const activeTick = silentEligible ? Math.floor(newestActive / 15000) : 0;
        const pKeyNow = `${activePhaseTasks.length}|${Math.floor(totalBytes / 4096)}|${silentEligible ? 1 : 0}|${silentBucket}|${activeTick}|${activePhaseTasks[0]?.desc || ""}`;
        if (pKeyNow !== lastBgPhaseKey) {
          lastBgPhaseKey = pKeyNow;
          lastBgPhaseAt = now;
          emit({
            type: "phase",
            phase: "bg",
            count: activePhaseTasks.length,
            bytes: totalBytes,
            silentEligible,
            lastActiveAt: silentEligible ? newestActive : 0,
            desc: String(activePhaseTasks[0]?.desc || "").slice(0, 80),
          });
        }
      } else if (activePhaseTasks.length === 0 && lastBgPhaseKey) {
        lastBgPhaseKey = "";
        lastBgPhaseAt = now;
        if (!state.lastOutputAt || now - state.lastOutputAt >= 1500) {
          emit({ type: "phase", phase: "wait" });
        }
      }

      // 4) 在途后台 shell 子进程全退却丢唤醒的早告警（绝不误伤运行中子代理/workflow/未到期定时任务）
      const trackedShells = [...bgTasks.values()].filter((t) => t && t.type === "shell" && typeof t.childKey === "string" && t.childKey.length > 0);
      const hasOtherActiveBg = [...bgTasks.values()].some((t) => t && (t.type === "agent" || t.type === "workflow" || (t.oneShot && t.expiresAt > now)));
      if (trackedShells.length > 0 && !hasOtherActiveBg && inflightStallWarnMs > 0) {
        let probe = null;
        try {
          probe = probeBgShell(client.child?.pid, {
            daemonChildKeys,
            sessionId: activeSessionId,
            tasks: trackedShells,
            brainDir,
            isPidAlive,
          });
        } catch {
          probe = { active: true, reason: "probe-err" };
        }
        if (probe && !probe.active) {
          if (!inflightGoneSince) inflightGoneSince = now;
          const goneMs = now - inflightGoneSince;
          const quietRpc = now - Math.max(state.lastRpcAt || turnStartMs, state.lastOutputAt || 0);
          if (!stallWarned && goneMs >= inflightStallWarnMs && quietRpc >= inflightStallWarnMs) {
            stallWarned = true;
            const dur = goneMs >= 60000 ? `${Math.round(goneMs / 60000)}m` : `${Math.round(goneMs / 1000)}s`;
            log(`[agy-acp] 在途后台 shell 子进程已全部退出但 session/prompt 静默 ${dur}（${activeSessionId.slice(0, 8)}）`);
            emit({
              type: "note",
              key: "acp-bg-stalled",
              text: tz("后台命令已退出，引擎逾 {d} 未响应；可点停止或直接发新消息。", { d: dur }),
            });
          }
        } else {
          inflightGoneSince = 0;
          stallWarned = false;
        }
      } else {
        inflightGoneSince = 0;
      }
    };
    const effActivePollMs = Math.max(50, Number(activeBgPollMs) || 2000);
    activeBgTimer = setInterval(pollActiveBg, effActivePollMs);
    activeBgTimer.unref?.();

    const inFlightPrompts = new Set();
    const pendingInjectCids = new Set();
    const promptAbortCtrl = new AbortController();
    activePromptAbortCtrl = promptAbortCtrl;
    let promptClosing = false;
    const closePrompts = () => {
      promptClosing = true;
      if (!promptAbortCtrl.signal.aborted) {
        try { promptAbortCtrl.abort(); } catch {}
      }
      if (run) run.inject = null;
    };
    let promptSendChain = Promise.resolve();
    let latestPromptRes = null;
    let firstPromptErr = null;
    const sendCancelOnce = () => {
      if (cancelSent || !activeSessionId || !client || client.closed) return;
      cancelSent = true;
      try { client.notify("session/cancel", { sessionId: activeSessionId }); } catch {}
    };
    const recordPromptRes = (r) => {
      if (!r || typeof r !== "object") return r;
      const stopReason = r.stopReason || latestPromptRes?.stopReason;
      const usage = mergePromptUsage(latestPromptRes?.usage, r.usage);
      latestPromptRes = {
        ...(latestPromptRes || {}),
        ...r,
        ...(stopReason ? { stopReason } : {}),
        ...(usage ? { usage } : {}),
      };
      return r;
    };
    const enqueueOrderedPrompt = (params) => {
      const prev = promptSendChain;
      let released = false;
      let releaseFn = null;
      promptSendChain = new Promise((resolve) => { releaseFn = resolve; });
      const release = () => {
        if (released) return;
        released = true;
        releaseFn?.();
      };
      return sendPromptWithMediaFallback({
        ...params,
        beforeSend: () => prev,
        onDispatched: release,
        isClosed: () => promptClosing,
      });
    };
    const trackPrompt = (promise, cid = null) => {
      if (cid) pendingInjectCids.add(cid);
      const p = promise.then((r) => {
        if (cid && !injectOutcomes.has(cid)) injectOutcomes.set(cid, "delivered");
        return recordPromptRes(r);
      }).finally(() => inFlightPrompts.delete(p));
      p.catch((err) => {
        if (!firstPromptErr) firstPromptErr = err;
        if (!promptClosing) {
          closePrompts();
          sendCancelOnce();
        }
        if (cid && !injectOutcomes.has(cid)) injectOutcomes.set(cid, "rejected");
      });
      inFlightPrompts.add(p);
      return p;
    };
    if (run) {
      run.inject = (item) => {
        if (promptClosing || !state.promptSent || !activeSessionId || !client || client.closed || run.aborted || state.isCompact || pendingPermCount > 0 || (run.perms?.size > 0)) {
          return false;
        }
        const prep = typeof prepareInject === "function"
          ? prepareInject(item)
          : { displayText: String(item?.message || ""), promptText: String(item?.message || ""), images: [], media: [] };
        if (!prep || !String(prep.promptText || "").trim() || prep.isSlashCmd || (!prepareInject && String(item?.message || "").trim().startsWith("/"))) {
          return false;
        }
        state.segText = "";
        state.segThinking = "";
        ensureTurnSegments(state).push({
          type: "user_inject",
          text: prep.displayText,
          uuid: crypto.randomUUID(),
          timestamp: new Date().toISOString(),
        });
        emit({ type: "inject", text: prep.displayText, ...(item?.cid ? { cid: item.cid } : {}) });
        trackPrompt(enqueueOrderedPrompt({
          client,
          sessionId: activeSessionId,
          text: prep.promptText,
          images: prep.images,
          resolveImages: prep.resolveImages || null,
          media: prep.media,
          promptCaps: promptCapabilities,
          promptTimeoutCfg,
          abortSignal: promptAbortCtrl.signal,
        }), item?.cid || null);
        return true;
      };
    }

    const sysAppendText = typeof systemPromptAppend === "string" ? systemPromptAppend : "";
    const needSysPrepend = Boolean(sysAppendText && (!reused ? !supportsSysPromptAppend : appliedSysAppend !== sysAppendText));
    const effectivePrompt = needSysPrepend ? `${sysAppendText}\n\n${prompt}` : prompt;
    trackPrompt(enqueueOrderedPrompt({
      client,
      sessionId: activeSessionId,
      text: effectivePrompt,
      images,
      media,
      promptCaps: promptCapabilities,
      promptTimeoutCfg,
      abortSignal: promptAbortCtrl.signal,
    }), null);
    try {
      while (inFlightPrompts.size > 0 && !firstPromptErr) {
        await Promise.all([...inFlightPrompts]);
      }
      if (firstPromptErr) throw firstPromptErr;
    } catch (err) {
      closePrompts();
      sendCancelOnce();
      // 首个 prompt 拒绝后立即停收新插话、取消并有限时排空其余在途请求，确保每个 cid 有唯一终态且不泄漏至下轮（B6-12）
      if (inFlightPrompts.size > 0) {
        const drainMs = Math.max(50, Math.min(5000, Number(injectDrainTimeoutMs) || 1500));
        let drainTimer = null;
        try {
          await Promise.race([
            Promise.allSettled([...inFlightPrompts]),
            new Promise((resolve) => {
              drainTimer = setTimeout(resolve, drainMs);
              drainTimer.unref?.();
            }),
          ]);
        } finally {
          if (drainTimer) clearTimeout(drainTimer);
        }
      }
      for (const cid of pendingInjectCids) {
        if (!injectOutcomes.has(cid)) injectOutcomes.set(cid, "unknown");
      }
      if (inFlightPrompts.size > 0 && poolEntry) poolEntry.forceCloseOnRelease = true;
      throw firstPromptErr || err;
    } finally {
      closePrompts();
      activePromptAbortCtrl = null;
      if (run && injectOutcomes.size) {
        run.injectOutcomes = Object.fromEntries(injectOutcomes);
      }
      for (const p of inFlightPrompts) p.catch(() => { /* 回合已收尾，忽略残留并发 prompt 拒绝 */ });
    }
    const promptRes = latestPromptRes;
    clearActiveBgWatch();

    // 补采 promptRes.usage（整轮累计统计：保留单步 usage_update 的真实 context_tokens，不拿多步累加值冲爆上下文条）
    if (promptRes?.usage) {
      const hadCtx = Number(state.usage?.context_tokens) > 0;
      const mergedUsage = extractAcpUsage(promptRes.usage, state.usage, { isTurnTotal: true, ignoreWindow: !!state.ignoreAgentWindow });
      if (mergedUsage) {
        state.usage = mergedUsage;
        if (!hadCtx && (!isCompactCmd || state.sawCompacted) && state.usage.context_tokens > 0) {
          emit({
            type: "usage",
            contextTokens: state.usage.context_tokens,
            ...(state.usage.context_window > 0 ? { contextWindow: state.usage.context_window } : {}),
            outputTokens: state.usage.output_tokens,
          });
        }
        if (state.usage.output_tokens > 0) emit({ type: "run_tokens", out: state.usage.output_tokens });
      }
    }

    const stopReason = promptRes?.stopReason || "end_turn";

    // agy acp 1.5.13 执行 /compact 时不发 compaction_update 也不吐正文，只回 usage_update + end_turn：
    // 1. 若 agent 直接报出更低的 context_tokens（post < pre），按精确值补发 compacted；
    // 2. 真实 agy 1.5.13 做 CHECKPOINT 摘要时，usage_update.used 报的是「做摘要那次 LLM 调用的输入+缓存+输出总量」
    //    （反而比压缩前多几千 token，如 450,543 → 455,052），而真正生成的新摘要量是 output_tokens（如 3,599）。
    //    在无正文无工具且 end_turn 且产出了摘要（output_tokens > 0）时，说明静默压缩已真实完成：
    //    用 output_tokens 作为压缩后上下文下界修正 state.usage.context_tokens 并发射 compacted(estimated:true)，
    //    避免误报「压缩未确认」诱导用户二次压缩，也避免把 455k 脏值写进 lastContextTokens / .jsonl；
    // 3. C7：若 agent 吐出正文/调工具（把 /compact 当普通消息回复“不支持”），或未产出任何摘要（output_tokens=0）
    //    且上下文未下降，仍不得发 compacted，发 acp-compact-unverified 提示。
    let compactConfirmed = state.sawCompacted;
    let compactEstimated = false;
    if (isCompactCmd && !state.sawCompacted) {
      const hasBody = !!(state.text || state.tools.size);
      const postCtx = Number(state.usage?.context_tokens) || null;
      const outTok = Number(state.usage?.output_tokens) || 0;
      const emitCtxUsage = (ctxVal) => {
        if (!(ctxVal > 0)) return;
        emit({
          type: "usage",
          contextTokens: ctxVal,
          ...(state.usage?.context_window > 0 ? { contextWindow: state.usage.context_window } : {}),
          outputTokens: outTok,
        });
      };
      if (preCompactCtx > 0 && postCtx != null && postCtx < preCompactCtx) {
        compactConfirmed = true;
        emitCtxUsage(postCtx);
        emit({
          type: "compacted",
          trigger: run?.auto ? "auto" : "manual",
          pre: preCompactCtx,
          post: postCtx,
        });
      } else if (!hasBody && stopReason === "end_turn" && outTok > 0 && !(preCompactCtx > 0 && outTok >= preCompactCtx)) {
        compactConfirmed = true;
        compactEstimated = true;
        state.usage = { ...(state.usage || {}), context_tokens: outTok };
        emitCtxUsage(outTok);
        emit({
          type: "compacted",
          trigger: run?.auto ? "auto" : "manual",
          pre: preCompactCtx > 0 ? preCompactCtx : null,
          post: outTok,
          estimated: true,
        });
      } else {
        if (postCtx != null && postCtx > 0) emitCtxUsage(postCtx);
        emit({
          type: "note",
          key: "acp-compact-unverified",
          text: tz("压缩未确认：上下文没有下降（压缩前 {pre}，压缩后 {post}），请重试 /compact 或换新会话。", {
            pre: preCompactCtx > 0 ? String(preCompactCtx) : "未知",
            post: postCtx != null ? String(postCtx) : "未知",
          }),
        });
      }
    }

    // 若有工具在回合结束时还没收到终态 update，补发一次完成结果，避免前端卡片永远卡在「运行中」；
    // 回合因取消结束（stopReason === "cancelled" 或 run.aborted）时标 cancelled 而非红框失败（C-06）。
    const turnCancelled = stopReason === "cancelled" || stopReason === "canceled" || !!run?.aborted;
    for (const tool of state.tools.values()) {
      if (!tool.done) {
        const st = String(tool.status || "").toLowerCase();
        tool.cancelled = turnCancelled || st === "cancelled" || st === "canceled";
        tool.isError = !tool.cancelled && (st === "failed" || st === "error");
        if (tool.cancelled && !tool.output) tool.output = "（已中断）";
        emitToolResult(tool, emit, state);
      } else if (turnCancelled && !tool.cancelled && tool.isError && isAcpCanceledToolOutput(tool.output)) {
        // agy 1.5.13 将 CORTEX_STEP_STATUS_CANCELED 统一映射为 status="failed"，且在 stopReason="cancelled" 返回前数毫秒先发终态通知：
        // 在确认整轮因取消结束时将该工具纠回 cancelled，补齐后台真实输出并消除误报红框。
        tool.cancelled = true;
        tool.isError = false;
        emitToolResult(tool, emit, state);
      }
    }

    const durationMs = Date.now() - t0;

    // 把本轮新工具 ID 记入已见集合，供池内下一轮去重
    for (const tid of state.tools.keys()) state.knownToolIds.add(tid);

    // 持久化到本地 jsonl，供会话列表 / 历史查看 / 搜索 / 导出复用
    // /compact 无正文和工具时不写入空白对话行，仅保留最新上下文用量供重开会话读取；
    // 后台命令补唤醒（auto="bg"）与空闲推送对齐，只落盘助手回复与工具记录、不写合成用户气泡
    if (!turnPersisted) {
      turnPersisted = true;
      const wasInterrupted = turnCancelled && !run?.retired;
      if (isBgWake) {
        persistAcpAssistantOnly({
          cwd,
          sessionId: activeSessionId,
          assistantText: state.text,
          thinking: state.thinking,
          tools: [...state.tools.values()],
          segments: state.segments,
          model: activeModel,
          usage: state.usage,
          durationMs,
          interrupted: wasInterrupted,
        });
      } else if (!isCompactCmd || state.text || state.tools.size) {
        persistAcpTurn({
          cwd,
          sessionId: activeSessionId,
          userText: displayPrompt != null ? displayPrompt : prompt,
          assistantText: state.text,
          thinking: state.thinking,
          tools: [...state.tools.values()],
          segments: state.segments,
          model: activeModel,
          usage: state.usage,
          durationMs,
          existingUserUuid: state.persistedUserUuid || null,
          interrupted: wasInterrupted,
        });
      } else if (compactConfirmed && state.usage?.context_tokens > 0) {
        // C7：只有确认压缩已生效时才记“已压缩”摘要；未确认时不写这条，免得会话历史里留假记录。
        const postStr = (compactEstimated ? "~" : "") + state.usage.context_tokens.toLocaleString();
        persistAcpAssistantOnly({
          cwd,
          sessionId: activeSessionId,
          assistantText: preCompactCtx > 0
            ? `上下文已压缩：${preCompactCtx.toLocaleString()} → ${postStr} tokens`
            : `上下文已压缩（摘要约 ${state.usage.context_tokens.toLocaleString()} tokens）`,
          thinking: "",
          tools: [],
          segments: [],
          model: activeModel,
          usage: state.usage,
          durationMs,
          compactNotice: true,
        });
      }
    }

    emit({
      type: "result",
      sessionId: activeSessionId,
      resultText: state.text,
      stopReason,
      durationMs,
      costUsd: 0,
      ...(state.usage ? { usage: state.usage } : {}),
    });

    const executorModelNotFound = !state.tools.size
      && /failed to construct executor:\s*unknown model key\b[\s\S]*model not found/i.test(String(state.text || "").trim());
    if (executorModelNotFound) {
      log(`[agy-acp] 检测到模型执行器构造失败（${(activeSessionId || "-").slice(0, 8)}），本轮进程不入池`);
    }
    canKeep = keepAlive && !executorModelNotFound && !client.closed && !!activeSessionId && !skipPermsDowngraded && !poolEntry?.forceCloseOnRelease && !poolEntry?.evicted;

    return {
      ok: true,
      sessionId: activeSessionId,
      sessionSwitched,
      model: activeModel,
      toolCount: state.tools.size,
      resultText: state.text,
      stopReason,
      durationMs,
      usage: state.usage,
      reused,
      sawCompacted: !!state.sawCompacted,
      subagentConvIds: collectSubagentConvs(),
      ...(injectOutcomes.size ? { injectOutcomes: Object.fromEntries(injectOutcomes) } : {}),
    };
  } catch (err) {
    const msg = String(err?.message || err);
    const detail = client?.stderr ? `\n${client.stderr.slice(-800)}` : "";
    if (providerLogin && isVerificationRequiredText(`${msg}\n${client?.stderr || ""}`)) {
      noteVerificationRequired(`${msg}\n${client?.stderr || ""}`);
    }
    const timedOut = !!(run?.timedOut || err?.code === "ETIMEDOUT" || (timeoutMs > 0 && /timeout|timed out/i.test(msg)));
    if (timedOut && run) run.timedOut = true;
    if (!cancelSent && activeSessionId && state.promptSent && client && !client.closed && !run?.aborted) {
      cancelSent = true;
      try { client.notify("session/cancel", { sessionId: activeSessionId }); } catch {}
    }
    // 回合中途失败/被取消：提问、已完成工具、思考与已流出的正文都要落盘，别让整轮凭空消失（B5）。
    // 只有 prompt 已发出去才落盘，且与 forceFinish 共享 turnPersisted 互斥防二次写盘（S-3/P2-6）。
    persistInterruptedTurn(msg);
    if (!run?.aborted) {
      log(`[agy-acp] 回合异常中断 (${(activeSessionId || "-").slice(0, 8)}, ${Math.round((Date.now() - t0) / 1000)}s): ${msg}`);
      emit({ type: "error", message: tz("Antigravity CLI 执行出错：{msg}", { msg }) + detail });
    }
    return {
      ok: false,
      failed: !run?.aborted,
      timedOut,
      sessionId: activeSessionId,
      sessionSwitched,
      model: activeModel || model || sessModels?.currentModelId || "antigravity",
      toolCount: state.tools.size,
      resultText: state.text,
      usage: state.usage,
      error: msg,
      durationMs: Date.now() - t0,
      sawCompacted: !!state.sawCompacted,
      subagentConvIds: collectSubagentConvs(),
      ...(injectOutcomes.size ? { injectOutcomes: Object.fromEntries(injectOutcomes) } : {}),
    };
  } finally {
    clearActiveBgWatch();
    clearAllBgExpiryTimers(turnScope);
    if (poolEntry && poolEntry.dropActiveBg === dropActiveBg) poolEntry.dropActiveBg = null;
    if (poolEntry) poolEntry.onForceDowngrade = null;
    if (run) {
      run.inject = null;
      run.child = null;
      run.cancelAcp = null;
      run.dropAcpBg = null;
      run.forceFinish = null;
      run.forceKillAcp = null;
    }
    const prevBeforePool = activeSessionId ? ACP_POOL.get(activeSessionId) : null;
    const clientDead = !client || client.closed || (client.child && (client.child.exitCode !== null || client.child.signalCode !== null));
    const prevOtherBusy = !!(prevBeforePool && prevBeforePool !== poolEntry && prevBeforePool.busy);
    if (canKeep && !clientDead && !prevOtherBusy && !poolEntry?.evicted && !poolEntry?.forceCloseOnRelease) {
      parkAcpEntryInPool({
        poolEntry, client, activeSessionId, pKey, originRunId, originStart, onBgChange, onBgWake, cwd,
        sessModels, sessModes, sessConfig, model, modelApplied, reused, effort: switchEffort, effortApplied,
        permMode, effectivePermMode, useSkipPermsFlag, disallowedTools, allowedTools, restrictedRun,
        promptCapabilities, canClose, canLogout, authType, providerId, providerLogin, systemPromptAppend: appliedSysAppend,
        run, state, bgTasks, subagentScanCursor, turnNudgedBgTasks, retiredTaskIds, brainDir,
        knownChildKeys, daemonChildKeys, bgPollMs, bgGraceMs, activeBgPollMs, probeBgShell, isPidAlive,
        attributeBgTaskChild, isBenignStderr, prevBeforePool,
        ignoreAgentWindow: !!ignoreAgentWindow, provider: run?.provider || null,
      });
    } else {
      if (prevOtherBusy) log(`[agy-acp] 会话 ${activeSessionId.slice(0, 8)} 旧轮仍在跑，本轮进程不进池、直接销毁`);
      // 不进池直接销毁（含 skipPermsDowngraded / 进程崩溃 / 非保活结束）：先对称收口本轮子代理与后台任务，避免留下悬空 running（P1-1）
      settleEntryOnDestroy({
        sessionId: activeSessionId,
        cwd,
        bgTasks,
        acpAgents: state.acpAgents,
        acpAgentDirs: state.acpAgentDirs,
        reportedAgentConvs: state.reportedAgentConvs,
        onBgChange: prevOtherBusy ? null : onBgChange,
      }, activeSessionId);
      destroyClient();
    }
  }
}
