// ─────────────────────────────────────────────────────────────────────
//  acp-idle.mjs —— 回合结束后常驻进程入池、空闲后台唤醒与自动回收
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { log } from "./config.mjs";
import { publish } from "./bus.mjs";
import { acpAgentDone } from "./agents.mjs";
import { checkSession, sealSession, sessionAnchor } from "./integrity.mjs";
import { safeMode } from "./claude.mjs";
import { runOfSession } from "./runs.mjs";
import { judge } from "../guard/cc-guard.mjs";
import {
  ACP_BG_GRACE_MS, ACP_BG_IDLE_TTL_MS, ACP_BG_POLL_MS, ACP_BG_TASKLOG_SETTLE_MS, ACP_IDLE_TTL_MS,
  UUID_EXACT_RE, acpChildActive, emitShellSubDone, firstLineOf, isChildKeyAliveFallback, listAcpChildren, readProcCpuTicks,
} from "./acp-proc.mjs";
import { acpSessionFile, persistAcpAssistantOnly } from "./acp-store.mjs";
import {
  acpTextOf, acpToGuardInput, appendAgMarkSegment, captureSubagentSenders, emitToolResult, isAcpHumanTool, isAcpRejectOpt,
  isAcpToolAllowed, isAcpToolDisallowed, pickAcpAllowOption, resolveAcpToolName, shouldOpenIdleBurst, translateAcpUpdate,
} from "./acp-events.mjs";
import {
  ACP_POOL, armBgExpiryTimer, clearAllBgExpiryTimers, clearBgExpiryTimer, closeAcpSession,
  notifyIdleSettled, pruneExpiredBgTasks, reconcileBgTasksFromList, removeBgTaskAndDependents, settleEntryOnDestroy,
} from "./acp-pool.mjs";
import { discoverSubagentBindings, reconcileFinishedSubagents, statBgTaskLogs } from "./acp-subagents.mjs";
import { PROVIDER, flushBill, noteTokenDelta, providerById } from "./providers.mjs";
import { flushUsage, usageAdd } from "./usage.mjs";
import { flushAgyUsageState, hasBrainTranscript, normAgyModel, recordRpcFallbackUsage, registerBrainParent, resolveUsageModel, scanAgyBrain, scheduleAgyBrainFollowup } from "./agy-usage.mjs";
import { refreshAgyQuotaSoon } from "./login.mjs";

export function parkAcpEntryInPool({
  poolEntry, client, activeSessionId, pKey, originRunId, originStart, onBgChange, onBgWake, cwd,
  sessModels, sessModes, sessConfig, model, modelApplied, reused, effort, effortApplied,
  permMode, effectivePermMode, useSkipPermsFlag, disallowedTools, allowedTools, restrictedRun,
  promptCapabilities = null, canClose = false, canLogout = false, authType = "", providerId = "", providerLogin, systemPromptAppend = "",
  run, state, bgTasks, subagentScanCursor, turnNudgedBgTasks, retiredTaskIds, brainDir,
  knownChildKeys, daemonChildKeys, bgPollMs, bgGraceMs, activeBgPollMs, probeBgShell, isPidAlive,
  attributeBgTaskChild, isBenignStderr, prevBeforePool,
  ignoreAgentWindow = false, provider = null,
}) {
  const entry = poolEntry || { client, sessionId: activeSessionId, key: pKey, knownToolIds: new Set(), originRunId, originStart };
  const poolScope = `pool:${activeSessionId}`;
  entry._destroyedSettled = false;
  entry.onBgChange = onBgChange;
  pruneExpiredBgTasks(poolScope, bgTasks);
  entry.originRunId ||= originRunId;
  if (entry.originStart == null) entry.originStart = originStart;
  entry.sessionId = activeSessionId;
  entry.cwd = cwd;
  entry.models = sessModels;
  entry.modes = sessModes;
  entry.configOptions = sessConfig;
  entry.promptCapabilities = promptCapabilities ?? entry.promptCapabilities ?? null;
  entry.canClose = !!canClose;
  entry.canLogout = !!canLogout;
  entry.authType = authType || "";
  if (providerId) entry.providerId = providerId;
  if (providerLogin !== undefined) entry.providerLogin = !!providerLogin;
  else if (entry.providerLogin === undefined) entry.providerLogin = false;
  entry.systemPromptAppend = typeof systemPromptAppend === "string" ? systemPromptAppend : (entry.systemPromptAppend || "");
  entry.model = model
    ? (modelApplied ?? (reused ? entry.model : (sessModels?.currentModelId && sessModels.currentModelId !== model ? sessModels.currentModelId : null)))
    : (sessModels?.currentModelId || entry.model || "antigravity");
  // MIG-6：池里只记 agent 确认生效的 effort。没要 effort 的轮次不碰旧值；
  // 要了但没生效（不支持/被拒）的记 null，下轮重发而不是永久静默失效。
  entry.effort = effort ? effortApplied : entry.effort;
  entry.permMode = permMode;
  entry.appliedPermMode = effectivePermMode;
  entry.spawnedSkipPerms = reused ? !!poolEntry?.spawnedSkipPerms : useSkipPermsFlag;
  entry.disallowedTools = Array.isArray(disallowedTools) ? [...disallowedTools] : [];
  entry.allowedTools = Array.isArray(allowedTools) ? [...allowedTools] : [];
  entry.restrictedRun = !!restrictedRun;
  entry.unattended = !!run?.unattended;
  entry.sched = !!run?.sched;
  entry.ignoreAgentWindow = !!ignoreAgentWindow;
  entry.provider = provider || run?.provider || poolEntry?.provider || entry.provider || null;
  entry.forceCloseOnRelease = false;
  entry.knownToolIds = state.knownToolIds;
  entry.replayMessageIds = state.replayMessageIds || entry.replayMessageIds || null;
  entry.lastUsage = state.usage || entry.lastUsage || null;
  if (entry.ignoreAgentWindow && entry.lastUsage?.context_window) {
    const { context_window: _drop, ...restUsage } = entry.lastUsage;
    entry.lastUsage = restUsage;
  }
  entry.lastContextTokens = Number(state.usage?.context_tokens) || entry.lastContextTokens || 0;
  entry.bgTasks = bgTasks;
  entry.subagentScanCursor = subagentScanCursor;
  const emitPoolBg = () => {
    pruneExpiredBgTasks(poolScope, entry.bgTasks);
    const list = [...entry.bgTasks.values()];
    if (run && !run.ended) {
      run.bgList = list;
      run.bgTasks = list.length;
    }
    if (entry.idleRun) {
      entry.idleRun.bgList = list;
      entry.idleRun.bg = list.length;
    }
    onBgChange?.(list);
  };
  clearAllBgExpiryTimers(poolScope);
  for (const item of entry.bgTasks.values()) {
    armBgExpiryTimer(poolScope, entry.bgTasks, item, emitPoolBg);
  }
  entry.acpAgents = state.acpAgents || entry.acpAgents || new Map();
  entry.acpAgentsByConv = state.acpAgentsByConv || entry.acpAgentsByConv || new Map();
  entry.acpAgentDirs = state.acpAgentDirs || entry.acpAgentDirs || new Map();
  entry.reportedAgentConvs = state.reportedAgentConvs || entry.reportedAgentConvs || new Set();
  entry.nudgedBgTasks = entry.nudgedBgTasks || turnNudgedBgTasks;
  if (entry.nudgedBgTasks !== turnNudgedBgTasks) {
    for (const k of turnNudgedBgTasks) entry.nudgedBgTasks.add(k);
  }
  entry.retiredTaskIds = entry.retiredTaskIds || retiredTaskIds;
  if (entry.retiredTaskIds !== retiredTaskIds) {
    for (const k of retiredTaskIds) entry.retiredTaskIds.add(k);
  }
  // 同步轮次（含 /compact）结束入池前先补绑一次子代理日志并统一对账已完工子代理，杜绝幽灵后台条残留（C-09）
  discoverSubagentBindings({
    sessionId: activeSessionId,
    brainDir,
    agents: entry.acpAgents,
    byConv: entry.acpAgentsByConv,
    bgTasks: entry.bgTasks,
    cursor: entry.subagentScanCursor,
  });
  if (statBgTaskLogs({ bgTasks: entry.bgTasks, acpAgents: entry.acpAgents, activeSessionId, brainDir }).changed) {
    emitPoolBg();
  }
  reconcileFinishedSubagents({
    agents: entry.acpAgents,
    bgTasks: entry.bgTasks,
    poolScope,
    sessionId: activeSessionId,
    cwd: entry.cwd,
    agentDirs: entry.acpAgentDirs,
    reportedConvs: entry.reportedAgentConvs,
    runId: run?.id || null,
    onBgChanged: emitPoolBg,
    brainDir,
  });
  {
    const liveKids = listAcpChildren(entry.client.child?.pid);
    if (liveKids) {
      const liveKeys = new Set(liveKids.map((c) => c.key));
      for (const k of [...knownChildKeys]) if (!liveKeys.has(k)) knownChildKeys.delete(k);
      for (const k of [...daemonChildKeys]) if (!liveKeys.has(k)) daemonChildKeys.delete(k);
    }
  }
  entry.knownChildKeys = knownChildKeys;
  entry.daemonChildKeys = daemonChildKeys;
  entry.idleRun = null;
  entry.idleBurstActive = false;
  entry.busy = false;
  entry.lastUsed = Date.now();

  // 空闲期间非常驻后台 shell 任务（type==="shell"）的补唤醒监听：
  // 仅针对 agy acp 1.5.13 偶尔丢失 run_command 后台任务完成唤醒的缺陷；
  // 严格排除 daemon / monitor / agent / workflow 及无归属 shell（childKey === null，fail-closed），
  // 支持并发多 shell 按各自 childKey 独立收割（不被长跑兄弟卡死，P1-9）；
  // 用户显式停止主轮次时仅静默收割不补唤醒，其余情况确认退出并过宽限窗后补唤醒一次。
  let bgWatchTimer = null;
  let shellGoneSince = 0;
  const shellGoneMap = new Map(); // taskId -> goneSinceMs
  const clearBgWatch = () => {
    if (bgWatchTimer) { clearInterval(bgWatchTimer); bgWatchTimer = null; }
    shellGoneSince = 0;
    shellGoneMap.clear();
  };
  entry.clearBgWatch = clearBgWatch;
  const pendingWatchShells = () => [...(entry.bgTasks?.values() || [])].filter(
    (t) => t && t.type === "shell" && typeof t.childKey === "string" && t.childKey.length > 0 && !entry.nudgedBgTasks.has(t.id)
  );
  const allowBgWake = !run?.userStopped && typeof onBgWake === "function";
  const armBgShellWatch = () => {
    if (!pendingWatchShells().length) { clearBgWatch(); return; }
    if (bgWatchTimer) return;
    const pollMs = Math.max(20, Number(bgPollMs) || ACP_BG_POLL_MS);
    const graceMs = Math.max(0, Number(bgGraceMs) >= 0 ? Number(bgGraceMs) : ACP_BG_GRACE_MS);
    const reapShells = (doneShells) => {
      for (const t of doneShells) {
        shellGoneMap.delete(t.id);
        entry.nudgedBgTasks.add(t.id);
        removeBgTaskAndDependents(poolScope, entry.bgTasks, t.id, (rm) => {
          emitShellSubDone(rm, "completed", (ev) => publish({ ...ev, sessionId: activeSessionId }));
        });
      }
      while (entry.nudgedBgTasks.size > 500) entry.nudgedBgTasks.delete(entry.nudgedBgTasks.values().next().value);
      emitPoolBg();
      if (allowBgWake) {
        const ids = doneShells.map((t) => String(t.id || "").split("/").pop()).filter(Boolean).join(", ");
        log(`[agy-acp idle] 后台 shell 任务已结束且静默超过 ${Math.round(graceMs / 100) / 10}s，自动补唤醒一次（${activeSessionId.slice(0, 8)}，${ids}）`);
        try { onBgWake({ sessionId: activeSessionId, tasks: doneShells }); } catch (e) { log(`[agy-acp idle] 补唤醒回调异常: ${e.message}`); }
      }
    };
    bgWatchTimer = setInterval(() => {
      if (ACP_POOL.get(activeSessionId) !== entry || entry.busy || entry.client.closed) {
        clearBgWatch();
        return;
      }
      // 前台轮次仍在 sealSessionAsync / endRun 收尾期时延后收割与补唤醒，避免与前台回合重叠（TLA-P1-2）
      if (runOfSession(activeSessionId)) { shellGoneSince = 0; shellGoneMap.clear(); return; }
      if (idleBurst) { shellGoneSince = 0; shellGoneMap.clear(); return; }
      const shells = pendingWatchShells();
      if (!shells.length) { clearBgWatch(); return; }
      const now = Date.now();
      let probe;
      try {
        probe = probeBgShell(entry.client.child?.pid, {
          daemonChildKeys: entry.daemonChildKeys,
          sessionId: activeSessionId,
          tasks: shells,
          brainDir,
          isPidAlive,
        });
      } catch {
        probe = { active: true, reason: "probe-err" };
      }
      if (!probe?.active) {
        if (!shellGoneSince) { shellGoneSince = now; return; }
        if (now - shellGoneSince < graceMs) return;
        if (ACP_POOL.get(activeSessionId) !== entry || entry.busy || entry.client.closed || idleBurst) return;
        clearBgWatch();
        reapShells(shells);
        return;
      }
      shellGoneSince = 0;
      // 多 shell 并发时逐个核对各自 childKey 与日志落稳，已退出的个体单独收割（P1-9）
      if (shells.length > 1) {
        const liveKids = listAcpChildren(entry.client.child?.pid);
        if (!liveKids) return;
        const liveKeys = new Set(liveKids.map((c) => c.key));
        const taskDir = brainDir && activeSessionId ? path.join(brainDir, String(activeSessionId), ".system_generated", "tasks") : "";
        const ready = [];
        for (const t of shells) {
          const alive = liveKeys.has(t.childKey) || isChildKeyAliveFallback(t.childKey, "/proc", isPidAlive);
          let logHot = false;
          if (!alive && taskDir) {
            const shortId = String(t.id || "").split("/").pop();
            if (/^task-\d+$/.test(shortId)) {
              try {
                const st = fs.statSync(path.join(taskDir, `${shortId}.log`));
                if (now - st.mtimeMs < ACP_BG_TASKLOG_SETTLE_MS) logHot = true;
              } catch {}
            }
          }
          if (alive || logHot) {
            shellGoneMap.delete(t.id);
            continue;
          }
          const since = shellGoneMap.get(t.id) || 0;
          if (!since) shellGoneMap.set(t.id, now);
          else if (now - since >= graceMs) ready.push(t);
        }
        if (ready.length && ACP_POOL.get(activeSessionId) === entry && !entry.busy && !entry.client.closed && !idleBurst) {
          reapShells(ready);
          if (!pendingWatchShells().length) clearBgWatch();
        }
      }
    }, pollMs);
    bgWatchTimer.unref?.();
  };

  // 空闲常驻池的轻量后台日志与子代理活性轮询（与活跃轮 pollActiveBg 同口径，修复进池后 bytes/lastActiveAt 冻结误报「静默」）：
  // 仅在存在后台任务或运行中子代理时启动，清零、复用、关闭时自动停掉。
  let poolBgWatchTimer = null;
  let lastPoolBgSyncAt = 0;
  let poolBgDirty = false;
  const clearPoolBgWatch = () => {
    if (poolBgWatchTimer) { clearInterval(poolBgWatchTimer); poolBgWatchTimer = null; }
  };
  entry.clearPoolBgWatch = clearPoolBgWatch;
  const armPoolBgWatch = () => {
    if (poolBgWatchTimer) return;
    const hasRunningAgents = [...(entry.acpAgents?.values() || [])].some((r) => r && r.status === "running");
    if (!entry.bgTasks?.size && !hasRunningAgents) return;
    const pollMs = Math.max(120, Math.min(3500, Number(activeBgPollMs) || 3000));
    poolBgWatchTimer = setInterval(() => {
      if (ACP_POOL.get(activeSessionId) !== entry || entry.busy || entry.client.closed) {
        clearPoolBgWatch();
        return;
      }
      const now = Date.now();
      let changed = pruneExpiredBgTasks(poolScope, entry.bgTasks, now);
      let forceSync = changed;
      const runningAgents = [...(entry.acpAgents?.values() || [])].some((r) => r && r.status === "running");
      if (!entry.bgTasks?.size && !runningAgents) {
        clearPoolBgWatch();
        if (changed || poolBgDirty) { poolBgDirty = false; emitPoolBg(); }
        return;
      }
      if (runningAgents && discoverSubagentBindings({
        sessionId: activeSessionId,
        brainDir,
        agents: entry.acpAgents,
        byConv: entry.acpAgentsByConv,
        bgTasks: entry.bgTasks,
        cursor: entry.subagentScanCursor,
      })) {
        changed = true;
        forceSync = true;
      }
      const stRes = statBgTaskLogs({
        bgTasks: entry.bgTasks,
        acpAgents: entry.acpAgents,
        activeSessionId,
        brainDir,
        now,
      });
      if (stRes.changed) changed = true;
      if (stRes.forceSync) forceSync = true;
      if (stRes.progressed) entry.lastUsed = now;
      if (runningAgents && reconcileFinishedSubagents({
        agents: entry.acpAgents,
        bgTasks: entry.bgTasks,
        poolScope,
        sessionId: activeSessionId,
        cwd: entry.cwd,
        agentDirs: entry.acpAgentDirs,
        reportedConvs: entry.reportedAgentConvs,
        brainDir,
        now,
      })) {
        changed = true;
        forceSync = true;
      }
      if (changed) poolBgDirty = true;
      if (poolBgDirty && (forceSync || now - lastPoolBgSyncAt >= 3500)) {
        poolBgDirty = false;
        lastPoolBgSyncAt = now;
        emitPoolBg();
      }
      const stillRunningAgents = [...(entry.acpAgents?.values() || [])].some((r) => r && r.status === "running");
      if (!entry.bgTasks?.size && !stillRunningAgents) clearPoolBgWatch();
    }, pollMs);
    poolBgWatchTimer.unref?.();
  };

  // 空闲期间后台任务 / 定时提醒 / 子代理完成时，agy 会主动通过 session/update 推送回复：
  // 实时转推给前端并防抖落盘到 .jsonl，避免必须问「好了吗」才能看到结果
  const IDLE_TOOL_MAX_WAIT_MS = 60000;
  let idleBurst = null;
  let idleFlushTimer = null;
  const flushIdle = (noRearm = false, { aborted = false } = {}) => {
    if (idleFlushTimer) { clearTimeout(idleFlushTimer); idleFlushTimer = null; }
    const b = idleBurst;
    if (!b) return;
    idleBurst = null;
    entry.idleRun = null;
    entry.idleBurstActive = false;
    for (const tool of b.state.tools.values()) {
      if (!tool.done) {
        const st = String(tool.status || "").toLowerCase();
        tool.cancelled = aborted || st === "cancelled" || st === "canceled";
        tool.isError = !tool.cancelled && (st === "failed" || st === "error");
        if (tool.cancelled && !tool.output) tool.output = "（已中断）";
        emitToolResult(tool, b.emit, b.state);
      }
      entry.knownToolIds.add(tool.id);
    }
    if (entry.ignoreAgentWindow && b.state.usage?.context_window) {
      delete b.state.usage.context_window;
    }
    const hasIdleData = !!(activeSessionId && (b.state.text || b.state.thinking || b.state.tools.size || b.state.segments?.length));
    const idleFile = hasIdleData ? acpSessionFile(entry.cwd, activeSessionId) : null;
    if (idleFile) {
      try { checkSession(activeSessionId, idleFile); } catch {}
    }
    const idleAnchor = idleFile ? sessionAnchor(idleFile) : null;
    persistAcpAssistantOnly({
      cwd: entry.cwd,
      sessionId: activeSessionId,
      assistantText: b.state.text,
      thinking: b.state.thinking,
      tools: [...b.state.tools.values()],
      segments: b.state.segments,
      model: entry.model,
      usage: b.state.usage,
      durationMs: Date.now() - b.startedAt,
    });
    if (idleFile) {
      try { sealSession(activeSessionId, idleFile, { base: idleAnchor }); } catch (e) { log(`[agy-acp] 空闲落盘封签失败: ${e.message}`); }
    }
    if (b.state.usage) {
      entry.lastUsage = b.state.usage;
      if (Number(b.state.usage.context_tokens) > 0) entry.lastContextTokens = Number(b.state.usage.context_tokens);
    }
    {
      const subagentConvIds = [];
      const seenSub = new Set();
      const parentLower = activeSessionId ? String(activeSessionId).toLowerCase() : "";
      const addFocus = (cid) => {
        if (!cid || typeof cid !== "string") return;
        const s = cid.trim();
        const sl = s.toLowerCase();
        if (!s || sl === parentLower || seenSub.has(sl)) return;
        seenSub.add(sl);
        subagentConvIds.push(s);
        if (activeSessionId) registerBrainParent(s, activeSessionId);
      };
      for (const rec of entry.acpAgents?.values() || []) addFocus(rec?.convId);
      for (const c of entry.reportedAgentConvs || []) addFocus(c);
      const focusConvs = [activeSessionId, ...subagentConvIds].filter(Boolean);
      const provId = entry.providerId || PROVIDER?.id || "antigravity";
      const provObj = providerById(provId);
      const openAiModel = provObj?.protocol === "openai"
        ? String(provObj.defaultModel || entry.model || "").trim()
        : "";
      const activeProviderMap = {};
      const activeModelMap = openAiModel ? {} : null;
      for (const cid of focusConvs) {
        activeProviderMap[cid] = provId;
        if (activeModelMap) activeModelMap[cid] = openAiModel;
      }
      const hasBrain = focusConvs.some((cid) => hasBrainTranscript(cid, brainDir));
      const u = b.state.usage || {};
      const cTok = Number(u.cache_read_input_tokens) || 0;
      const iTok = (Number(u.input_tokens) || 0) + cTok + (Number(u.cache_creation_input_tokens) || 0);
      const oTok = Number(u.output_tokens) || 0;
      if (hasBrain) {
        scanAgyBrain({ focusConvs, activeProviderMap, ...(activeModelMap ? { activeModelMap } : {}), ...(brainDir ? { brainDir } : {}) }).catch(() => {});
        scheduleAgyBrainFollowup(focusConvs, { activeProviderMap, ...(activeModelMap ? { activeModelMap } : {}), ...(brainDir ? { brainDir } : {}) });
      } else if (iTok > 0 || oTok > 0 || cTok > 0) {
        recordRpcFallbackUsage({
          convId: activeSessionId,
          rootSid: activeSessionId,
          turnId: `idle:${activeSessionId || "none"}:${Date.now()}`,
          providerId: provId,
          model: resolveUsageModel(entry.model || "antigravity", provId, openAiModel),
          iTok,
          oTok,
          cTok,
        });
      }
      flushUsage(true);
      flushBill(true);
      flushAgyUsageState(true);
      if (entry.providerLogin || PROVIDER?.login) {
        refreshAgyQuotaSoon();
      }
    }
    // 空闲回报任务结算（C-09 + P0-6）：
    // 1) 优先走确定性对账（pruneExpired + discoverSubagentBindings + reconcileFinishedSubagents）；
    // 2) 中止/强制冲刷（noRearm || aborted）禁止跑猜测性启发式，防半截文本误杀活任务；
    // 3) 有真实 transcript 文件在盘的子代理（已由 reconcileFinishedSubagents 判定仍在跑）、
    //    存活子进程 shell、或本 burst 内刚新派出的任务绝不进启发式误杀名单。
    if (entry.bgTasks?.size || entry.acpAgents?.size) {
      const now = Date.now();
      pruneExpiredBgTasks(poolScope, entry.bgTasks, now);
      discoverSubagentBindings({
        sessionId: activeSessionId,
        brainDir,
        agents: entry.acpAgents,
        byConv: entry.acpAgentsByConv,
        bgTasks: entry.bgTasks,
        cursor: entry.subagentScanCursor,
      });
      const reconciledSubagents = reconcileFinishedSubagents({
        agents: entry.acpAgents,
        bgTasks: entry.bgTasks,
        poolScope,
        sessionId: activeSessionId,
        cwd: entry.cwd,
        agentDirs: entry.acpAgentDirs,
        reportedConvs: entry.reportedAgentConvs,
        runId: b.runId,
        brainDir,
        now,
      });
      let oneShotSettled = false;
      if (!noRearm && !aborted && b.state.text && entry.bgTasks?.size) {
        for (const [k, v] of [...entry.bgTasks]) {
          if (!v?.oneShot || b.spawnedIds?.has(k)) continue;
          const cond = typeof v.timerCondition === "string" ? v.timerCondition : "never";
          const shortK = String(k).includes("/") ? String(k).split("/").pop() : null;
          const shortCond = cond && cond !== "never" && cond !== "any" && cond.includes("/") ? cond.split("/").pop() : null;
          const tokens = [
            k, shortK, v.desc,
            cond !== "never" && cond !== "any" ? cond : null,
            shortCond,
          ].filter((x) => x && String(x).length >= 4);
          const dueSoon = v.expiresAt > 0 && v.expiresAt <= now + 2000;
          if (dueSoon || cond === "any" || tokens.some((tok) => b.state.text.includes(String(tok)))) {
            clearBgExpiryTimer(poolScope, k);
            entry.bgTasks.delete(k);
            oneShotSettled = true;
          }
        }
        const liveKidsNow = listAcpChildren(entry.client.child?.pid);
        const liveKeySet = liveKidsNow ? new Set(liveKidsNow.map((c) => c.key)) : null;
        // 仅周期性 cron（monitor && !oneShot）会主动定期唤醒模型；常驻 daemon（如 dev server）不会主动推汇报，不应阻塞单子代理收口
        const hasCronMonitor = [...entry.bgTasks.values()].some((v) => v && v.type === "monitor" && !v.oneShot);
        const hasDiskTranscript = (rec) => {
          const lp = rec?.logPath || (rec?.convId && UUID_EXACT_RE.test(rec.convId) && brainDir
            ? path.join(brainDir, rec.convId, ".system_generated", "logs", "transcript.jsonl")
            : null);
          if (!lp) return false;
          try { return fs.statSync(lp).isFile(); } catch { return false; }
        };
        const isShellStillAlive = (v) => {
          if (!v || v.type !== "shell" || typeof v.childKey !== "string" || !v.childKey) return false;
          if (liveKeySet && liveKeySet.has(v.childKey)) return true;
          return isChildKeyAliveFallback(v.childKey, "/proc", isPidAlive);
        };
        const nonDaemon = [...entry.bgTasks].filter(([, v]) => v.type !== "daemon" && v.type !== "monitor");
        const heuristicEligible = nonDaemon.filter(([k, v]) => {
          if (b.spawnedIds?.has(k)) return false;
          if (isShellStillAlive(v)) return false;
          if (v.type === "agent" || v.type === "workflow") {
            const rec = entry.acpAgents?.get(k);
            if (hasDiskTranscript(rec)) return false; // 已有真实 transcript 且刚被 isSubagentTranscriptIdle 判为未完工，绝不盲杀
          }
          return true;
        });
        const finishOne = (k, v) => {
          const rec = entry.acpAgents?.get(k);
          removeBgTaskAndDependents(poolScope, entry.bgTasks, k, (rm) => {
            emitShellSubDone(rm, "completed", (ev) => publish({ ...ev, runId: b.runId, sessionId: activeSessionId }));
          }, rec?.convId ? [rec.convId] : null);
          if (v.type === "agent" || v.type === "workflow") {
            if (rec && rec.status === "running") {
              rec.status = "done";
              if (rec.convId && entry.reportedAgentConvs) {
                const cl = rec.convId.toLowerCase();
                for (const c of [...entry.reportedAgentConvs]) if (String(c).toLowerCase() === cl) entry.reportedAgentConvs.delete(c);
              }
              const why = firstLineOf(b.state.text);
              let reportFile = null;
              if (entry.cwd && activeSessionId) {
                try {
                  reportFile = acpAgentDone(entry.cwd, activeSessionId, {
                    id: k,
                    dir: entry.acpAgentDirs?.get(k) || null,
                    name: rec.name || "agent",
                    status: "done",
                    why,
                    report: b.state.text || "",
                  });
                } catch {}
              }
              publish({ type: "ag", runId: b.runId, sessionId: activeSessionId, k: "done", id: k, name: rec.name || "agent", by: rec.by || "main", status: "done", why, ...(reportFile ? { file: reportFile } : {}), at: Date.now() });
            }
          }
        };
        // 若本次 idleBurst 已通过确定性证据结算了子代理/定时器/死亡 shell，或有常驻 daemon/cron，
        // 绝不再用 nonDaemon.length === 1 盲目兜底摘掉唯一在跑的兄弟任务（C-09 + P0-6）
        if (!reconciledSubagents && !oneShotSettled && !b.prunedAny && !hasCronMonitor && nonDaemon.length === 1 && heuristicEligible.length === 1) {
          finishOne(heuristicEligible[0][0], heuristicEligible[0][1]);
        } else if (heuristicEligible.length > 0 && nonDaemon.length > 1) {
          const shortConvCounts = new Map();
          for (const [k] of nonDaemon) {
            const cid = entry.acpAgents?.get(k)?.convId;
            if (cid && cid.length >= 8) {
              const sc = cid.slice(0, 8).toLowerCase();
              shortConvCounts.set(sc, (shortConvCounts.get(sc) || 0) + 1);
            }
          }
          const textLower = b.state.text.toLowerCase();
          const escRe = (s) => String(s).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
          for (const [k, v] of heuristicEligible) {
            const rec = entry.acpAgents?.get(k);
            const shortK = String(k).includes("/") ? String(k).split("/").pop() : null;
            const shortConv = rec?.convId && rec.convId.length >= 8 && shortConvCounts.get(rec.convId.slice(0, 8).toLowerCase()) === 1
              ? rec.convId.slice(0, 8)
              : null;
            const tokens = [k, shortK, rec?.convId, shortConv, rec?.name, v.desc].filter((x) => x && String(x).length >= 4);
            const matched = tokens.some((tok) => {
              const sTok = String(tok);
              const hit = b.state.text.includes(sTok) || (tok === shortConv && textLower.includes(sTok.toLowerCase()));
              if (!hit) return false;
              // 排除「waiting for coder / 等待 coder / coder 还在跑」类反向语境（P0-6）
              const waitBefore = new RegExp(`(?:waiting\\s+for|wait\\s+for|pending|still\\s+running|等待|还在等|仍在跑)[^.\\r\\n。；;]{0,16}${escRe(sTok)}`, "i");
              const waitAfter = new RegExp(`${escRe(sTok)}[^.\\r\\n。；;]{0,12}(?:is\\s+still|still\\s+running|pending|还在|仍在|尚未)`, "i");
              return !waitBefore.test(b.state.text) && !waitAfter.test(b.state.text);
            });
            if (matched) finishOne(k, v);
          }
        }
      }
    }
    publish({
      type: "run_end",
      runId: b.runId,
      sessionId: activeSessionId,
      ok: !aborted,
      ...(aborted ? { aborted: true } : {}),
      resultText: b.state.text,
      durationMs: Date.now() - b.startedAt,
      costUsd: 0,
      ...(b.state.usage ? { usage: b.state.usage } : {}),
    });
    // 无论 bgChanged 与否，idleRun 清空后必推一次权威 state 快照，彻底消除前端 srv.run 卡死红色停止钮（P0-11）
    onBgChange?.([...entry.bgTasks.values()]);
    log(`[agy-acp idle] 后台唤醒回报已${aborted ? "中断" : "推送并落盘"}（${activeSessionId.slice(0, 8)}，${b.state.text.length} 字）`);
    if (!noRearm && ACP_POOL.get(activeSessionId) === entry && !entry.busy && !entry.client.closed) {
      armBgShellWatch();
      armPoolBgWatch();
    }
    // 通知队列泵出因 idleBurst 互斥而等待的新消息（C-02）
    setImmediate(() => notifyIdleSettled(activeSessionId));
  };
  entry.flushIdle = flushIdle;

  const scheduleIdleFlush = () => {
    if (idleFlushTimer) clearTimeout(idleFlushTimer);
    const hasPendingTool = idleBurst && [...idleBurst.state.tools.values()].some((t) => !t.done);
    // 多步工具调用 / 思考收尾后尚无正文（segText 为空）时拉长防抖至 6s，防止 1.5s 提前拆碎唤醒并击穿 hasAcpIdleBurst 互斥（P0-7）
    const midMultiStep = !!(idleBurst && !idleBurst.state.segText && (idleBurst.state.tools.size > 0 || idleBurst.lastWasThought));
    const waitMs = hasPendingTool ? 5000 : (midMultiStep ? 6000 : 1500);
    idleFlushTimer = setTimeout(() => {
      if (!idleBurst) return;
      const stillPending = [...idleBurst.state.tools.values()].some((t) => !t.done);
      if (stillPending && Date.now() - (idleBurst.lastUpdateAt || idleBurst.startedAt) < IDLE_TOOL_MAX_WAIT_MS) {
        scheduleIdleFlush();
        return;
      }
      flushIdle();
    }, waitMs);
    idleFlushTimer.unref?.();
  };

  const IDLE_WAKE_KINDS = new Set([
    "agent_message_chunk", "text_delta", "agent_message",
    "agent_thought_chunk", "thinking_delta", "agent_thought",
    "tool_call", "tool_call_update", "plan", "compaction_update", "notice",
  ]);
  // 空闲期只更新状态、不开 burst 的种类（MIG-16）：后台子代理/任务单独推来的
  // 用量或模式更新，不值得开一次 run_start/run_end，也不落盘空正文回合。
  const IDLE_STATE_KINDS = new Set(["usage", "usage_update", "current_mode_update"]);

  // TLA-P1-2：若前台轮次仍在 settleTurnUsage / sealSessionAsync / endRun 窗口内（runOfSession 仍活跃），
  // 先暂存会开启 idleBurst 的通知，待 endRun 放行后再顺序回放，杜绝与前台封签/结束重叠写盘
  const deferredIdleUpdates = [];
  let deferredDrainTimer = null;
  const clearIdleDeferred = () => {
    deferredIdleUpdates.length = 0;
    if (deferredDrainTimer) { clearTimeout(deferredDrainTimer); deferredDrainTimer = null; }
  };
  entry.clearIdleDeferred = clearIdleDeferred;
  const scheduleDeferredDrain = () => {
    if (deferredDrainTimer || !deferredIdleUpdates.length) return;
    deferredDrainTimer = setTimeout(() => {
      deferredDrainTimer = null;
      drainDeferredIdleUpdates();
    }, 50);
    deferredDrainTimer.unref?.();
  };
  const drainDeferredIdleUpdates = () => {
    if (deferredDrainTimer) { clearTimeout(deferredDrainTimer); deferredDrainTimer = null; }
    if (!deferredIdleUpdates.length) return;
    if (ACP_POOL.get(activeSessionId) !== entry || entry.busy || entry.client.closed) {
      deferredIdleUpdates.length = 0;
      return;
    }
    if (runOfSession(activeSessionId)) {
      scheduleDeferredDrain();
      return;
    }
    const batch = deferredIdleUpdates.splice(0, deferredIdleUpdates.length);
    for (const [m, p] of batch) {
      if (ACP_POOL.get(activeSessionId) !== entry || entry.busy || entry.client.closed) break;
      handleIdleNotification(m, p);
    }
  };
  entry.releaseIdleGate = () => {
    if (!deferredIdleUpdates.length) return;
    setImmediate(drainDeferredIdleUpdates);
  };

  const handleIdleNotification = (method, params) => {
      if (ACP_POOL.get(activeSessionId) !== entry || entry.busy) return;
      if (method !== "session/update") return;
      if (params?.sessionId && activeSessionId && String(params.sessionId) !== String(activeSessionId)) return;
      const upd = params?.update || params || {};
      const kind = upd.sessionUpdate || upd.type || "";
      if (kind === "available_commands_update") {
        const cmds = Array.isArray(upd.availableCommands) ? upd.availableCommands : [];
        if (cmds.length) state.onCommands(cmds);
        return;
      }
      // 空闲期捕获子代理唤醒信封（user_message* 中的 [Message] sender=<uuid>），不回显也不开 burst（C-09 + S-3/P2-5）
      if (kind === "user_message" || kind === "user_message_chunk") {
        entry.lastUsed = Date.now();
        const uText = acpTextOf(upd.content ?? upd.summary ?? upd.text);
        const uOpt = { resetAfter: kind === "user_message", msgId: upd.messageId ? String(upd.messageId) : "" };
        captureSubagentSenders(uText, entry, uOpt);
        if (idleBurst?.state) captureSubagentSenders(uText, idleBurst.state, uOpt);
        if (activeSessionId && entry.reportedAgentConvs?.size) {
          for (const c of entry.reportedAgentConvs) registerBrainParent(c, activeSessionId);
        }
        return;
      }
      // MIG-16：空闲期用量/模式更新只更新 entry 与界面，不开 burst——
      // run_tokens 没有对应的轮次视图，不往外推；模式变化要记回 entry，下一轮复用才认。
      // 若 idleBurst 已处于活跃状态，usage/usage_update 应进入 idleBurst.state 供本轮落盘与记账使用。
      if (IDLE_STATE_KINDS.has(kind) && (!idleBurst || kind === "current_mode_update")) {
        entry.lastUsed = Date.now();
        if (entry.idleRun) entry.idleRun.lastEvAt = entry.lastUsed;
        const st = {
          usage: entry.lastUsage || null,
          ignoreAgentWindow: !!entry.ignoreAgentWindow,
          permMode: entry.permMode,
          promptSent: true,
          sessionId: activeSessionId,
          cwd: entry.cwd,
          knownToolIds: entry.knownToolIds,
          tools: new Map(),
        };
        translateAcpUpdate(params, st, (ev) => {
          if (ev.type === "run_tokens") return;
          if (ev.type === "perm_mode") {
            entry.permMode = ev.mode;
            entry.appliedPermMode = ev.mode;
            if (entry.idleRun) entry.idleRun.permMode = ev.mode;
          }
          publish({ ...ev, sessionId: activeSessionId });
        });
        if (st.usage) {
          entry.lastUsage = st.usage;
          entry.lastContextTokens = Number(st.usage.context_tokens) || entry.lastContextTokens || 0;
        }
        return;
      }
      if (!idleBurst && !shouldOpenIdleBurst(kind, upd, entry, IDLE_WAKE_KINDS)) return;
      if (!idleBurst && runOfSession(activeSessionId)) {
        if (deferredIdleUpdates.length < 2000) deferredIdleUpdates.push([method, params]);
        scheduleDeferredDrain();
        return;
      }
      shellGoneSince = 0;
      shellGoneMap.clear();
      entry.lastUsed = Date.now();
      if (!idleBurst) {
        // C13b + R2-01 (P1-N1 / P2-1)：agy 自主推来 idleBurst 时，若待监视的后台 shell 子进程已退出，
        // 同步记入 nudgedBgTasks 并摘除 bgTasks（一死一活仅摘已死的那个，保留活壳；/proc 缺失时经 isPidAlive 复核）
        let bgPruned = false;
        const watchShells = pendingWatchShells();
        if (watchShells.length) {
          let probe = null;
          try {
            probe = probeBgShell(entry.client.child?.pid, {
              daemonChildKeys: entry.daemonChildKeys,
              sessionId: activeSessionId,
              tasks: watchShells,
              logSettleMs: 0,
              brainDir,
              isPidAlive,
            });
          } catch {
            probe = { active: true, reason: "probe-err" };
          }
          const emitPoolShellDone = (rm) => emitShellSubDone(rm, "completed", (ev) => publish({ ...ev, sessionId: activeSessionId }));
          if (probe && !probe.active) {
            for (const t of watchShells) {
              entry.nudgedBgTasks.add(t.id);
              if (removeBgTaskAndDependents(poolScope, entry.bgTasks, t.id, emitPoolShellDone)) bgPruned = true;
            }
          } else {
            const liveNow = listAcpChildren(entry.client.child?.pid);
            if (liveNow) {
              const liveKeys = new Set(liveNow.map((c) => c.key));
              for (const t of watchShells) {
                if (!t.childKey || liveKeys.has(t.childKey)) continue;
                if (isChildKeyAliveFallback(t.childKey, "/proc", isPidAlive)) continue;
                entry.nudgedBgTasks.add(t.id);
                if (removeBgTaskAndDependents(poolScope, entry.bgTasks, t.id, emitPoolShellDone)) bgPruned = true;
              }
            }
          }
          if (bgPruned) emitPoolBg();
          while (entry.nudgedBgTasks.size > 500) entry.nudgedBgTasks.delete(entry.nudgedBgTasks.values().next().value);
        }
        const runId = "acp-bg-" + crypto.randomBytes(4).toString("hex");
        const startedAt = Date.now();
        const idleLog = [];
        let idleLogBytes = 0;
        const IDLE_LOG_MAX_BYTES = 16 << 20;
        const spawnedIds = new Set();
        const clipIdleEv = (ev) => {
          if (!ev || typeof ev !== "object") return ev;
          if ((ev.type === "tool_use" || ev.type === "tool_update") && ev.input && typeof ev.input === "object") {
            const inp = {};
            let cut = false;
            for (const [k, v] of Object.entries(ev.input)) {
              if (typeof v === "string" && v.length > 16384) { inp[k] = v.slice(0, 16384) + "…"; cut = true; }
              else inp[k] = v;
            }
            return cut ? { ...ev, input: inp, inputCut: true } : ev;
          }
          return ev;
        };
        const pushIdleLog = (ev) => {
          if (!ev) return;
          const prev = idleLog[idleLog.length - 1];
          if (prev && prev.type === ev.type && (ev.type === "text_delta" || ev.type === "thinking_delta" || ev.type === "delta") && typeof prev.text === "string" && typeof ev.text === "string") {
            if (idleLogBytes + ev.text.length <= IDLE_LOG_MAX_BYTES) {
              prev.text += ev.text;
              idleLogBytes += ev.text.length;
            }
            return;
          }
          const c = clipIdleEv(ev);
          if (c.type === "tool_update" && c.id) {
            for (let i = idleLog.length - 1; i >= 0; i--) {
              if (idleLog[i]?.type === "tool_update" && idleLog[i].id === c.id) {
                idleLog[i] = c;
                return;
              }
            }
          }
          const sz = (() => { try { return JSON.stringify(c).length; } catch { return 256; } })();
          if (idleLog.length < 2000 && idleLogBytes + sz <= IDLE_LOG_MAX_BYTES) {
            idleLog.push(c);
            idleLogBytes += sz;
          }
        };
        const bgEmit = (ev) => {
          const fullEv = { ...ev, runId, sessionId: activeSessionId };
          if (entry.idleRun) entry.idleRun.lastEvAt = Date.now();
          pushIdleLog(fullEv);
          publish(fullEv);
        };
        const retireIdleTaskRef = (ref) => {
          if (!ref) return;
          const s = String(ref);
          const m = /(?:^|\/)(task-\d+)(?:\.log)?$/.exec(s);
          if (m) {
            entry.retiredTaskIds.add(m[1]);
            if (activeSessionId) entry.retiredTaskIds.add(`${activeSessionId}/${m[1]}`);
            while (entry.retiredTaskIds.size > 500) entry.retiredTaskIds.delete(entry.retiredTaskIds.values().next().value);
          }
        };
        const bgState = {
          text: "",
          thinking: "",
          tools: new Map(),
          segments: [],
          knownToolIds: entry.knownToolIds,
          usage: null,
          ignoreAgentWindow: !!entry.ignoreAgentWindow,
          promptSent: true,
          permMode: entry.permMode,
          cwd: entry.cwd,
          sessionId: activeSessionId,
          acpAgents: entry.acpAgents,
          acpAgentsByConv: entry.acpAgentsByConv,
          acpAgentDirs: entry.acpAgentDirs,
          reportedAgentConvs: entry.reportedAgentConvs,
          onTaskRetire: retireIdleTaskRef,
          clearEntryUserMsgTail: () => { entry._userMsgTail = ""; entry._userMsgId = ""; },
          onBgAdd: (t) => {
            if (!t || !t.id) return;
            const nowAt = Date.now();
            const prev = entry.bgTasks.get(String(t.id));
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
              if (item.type === "daemon" && typeof item.childKey === "string" && item.childKey) entry.daemonChildKeys?.add(item.childKey);
            } else if (item.type === "shell" || item.type === "daemon") {
              attributeBgTaskChild(item);
            }
            if (!prev) spawnedIds.add(item.id);
            entry.bgTasks.set(item.id, item);
            armBgExpiryTimer(poolScope, entry.bgTasks, item, emitPoolBg);
            armPoolBgWatch();
            emitPoolBg();
          },
          onBgRemove: (id, status = "completed", extraCondIds = null) => {
            if (!id) return;
            const onRm = (rm) => {
              if (status === "stopped" && rm?.toolId) (bgState.stoppedBgToolIds ||= new Set()).add(rm.toolId);
              emitShellSubDone(rm, status, bgEmit);
              if (rm?.type === "workflow") {
                const rec = entry.acpAgents?.get(rm.id);
                if (rec && rec.status === "running") {
                  const agSt = status === "stopped" ? "stopped" : status === "failed" ? "failed" : "done";
                  const why = agSt === "stopped" ? "已停止" : agSt === "failed" ? "执行失败" : "已完成";
                  rec.status = agSt;
                  let rf = null;
                  if (entry.cwd && activeSessionId) {
                    try { rf = acpAgentDone(entry.cwd, activeSessionId, { id: rec.id, dir: entry.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: agSt, why, report: "" }); } catch {}
                  }
                  const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: agSt, why, ...(rf ? { file: rf } : {}), at: Date.now() };
                  appendAgMarkSegment(bgState, agEv);
                  bgEmit(agEv);
                }
              }
            };
            if (removeBgTaskAndDependents(poolScope, entry.bgTasks, id, onRm, extraCondIds)) emitPoolBg();
          },
          onBgClearTasks: () => {
            let changed = false;
            for (const [k, v] of [...entry.bgTasks]) {
              const isTaskWorkflow = v.type === "workflow" && (/(?:^|\/)task-\d+$/.test(String(k)) || /(?:^|\/)task-\d+$/.test(String(v.taskId || "")));
              if ((v.type !== "agent" && v.type !== "workflow") || isTaskWorkflow) {
                clearBgExpiryTimer(poolScope, k);
                entry.bgTasks.delete(k);
                emitShellSubDone(v, "completed", bgEmit);
                if (isTaskWorkflow) {
                  const rec = entry.acpAgents?.get(k);
                  if (rec && rec.status === "running") {
                    rec.status = "done";
                    let rf = null;
                    if (entry.cwd && activeSessionId) {
                      try { rf = acpAgentDone(entry.cwd, activeSessionId, { id: rec.id, dir: entry.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: "done", why: "已完成", report: "" }); } catch {}
                    }
                    const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: "done", why: "已完成", ...(rf ? { file: rf } : {}), at: Date.now() };
                    appendAgMarkSegment(bgState, agEv);
                    bgEmit(agEv);
                  }
                }
                changed = true;
              }
            }
            if (changed) emitPoolBg();
          },
          onBgReconcileTasks: (outText) => {
            const onRm = (rm) => {
              emitShellSubDone(rm, "completed", bgEmit);
              if (rm?.type === "workflow") {
                const rec = entry.acpAgents?.get(rm.id);
                if (rec && rec.status === "running") {
                  rec.status = "done";
                  let rf = null;
                  if (entry.cwd && activeSessionId) {
                    try { rf = acpAgentDone(entry.cwd, activeSessionId, { id: rec.id, dir: entry.acpAgentDirs?.get(rec.id) || null, name: rec.name || "workflow", status: "done", why: "已完成", report: "" }); } catch {}
                  }
                  const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "workflow", by: rec.by || "main", status: "done", why: "已完成", ...(rf ? { file: rf } : {}), at: Date.now() };
                  appendAgMarkSegment(bgState, agEv);
                  bgEmit(agEv);
                }
              }
            };
            if (reconcileBgTasksFromList(poolScope, entry.bgTasks, outText, onRm)) emitPoolBg();
          },
          onCommands: state.onCommands,
        };
        idleBurst = { runId, startedAt, lastUpdateAt: startedAt, state: bgState, emit: bgEmit, prunedAny: bgPruned, spawnedIds, lastWasThought: false };
        entry.idleBurstActive = true;
        const curBgList = [...entry.bgTasks.values()];
        const idleRunObj = {
          id: runId, cid: null, text: "", sessionId: activeSessionId, follow: null, startedAt, lastEvAt: startedAt,
          perms: [], idle: false, sealed: false, bg: curBgList.length, bgList: curBgList, auto: "bg", permMode: entry.permMode || null,
        };
        // 非枚举 log 供 SSE !resume 重连重放（bus.mjs -> queue.mjs replayableRuns），避免污染 snapshot() JSON 体积
        Object.defineProperty(idleRunObj, "log", { value: idleLog, enumerable: false });
        entry.idleRun = idleRunObj;
        const startEv = { type: "run_start", runId, sessionId: activeSessionId, text: "", auto: "bg", startedAt };
        pushIdleLog(startEv);
        publish(startEv);
        // 启动 idleBurst 时同步推一次 state，使前端立即可见停止钮与运行态（P0-11）
        onBgChange?.(curBgList);
      } else {
        const nowAt = Date.now();
        idleBurst.lastUpdateAt = nowAt;
        if (entry.idleRun) entry.idleRun.lastEvAt = nowAt;
      }
      idleBurst.lastWasThought = kind === "agent_thought_chunk" || kind === "thinking_delta" || kind === "agent_thought";
      translateAcpUpdate(params, idleBurst.state, idleBurst.emit);
      scheduleIdleFlush();
  };

  client.setHandlers({
    onStderr: (s) => { const line = s.trim(); if (line && !isBenignStderr(line)) log(`[agy-acp! idle] ${line.slice(0, 200)}`); },
    onClose: () => {
      try { clearIdleDeferred(); } catch {}
      try { clearBgWatch(); } catch {}
      try { clearPoolBgWatch(); } catch {}
      try { flushIdle(true); } catch {}
      try {
        if (ACP_POOL.get(activeSessionId) === entry) {
          if (entry.idleTimer) { clearTimeout(entry.idleTimer); entry.idleTimer = null; }
          clearAllBgExpiryTimers(poolScope);
          ACP_POOL.delete(activeSessionId);
          settleEntryOnDestroy(entry, activeSessionId);
        }
      } catch {}
    },
    onNotification: handleIdleNotification,
    // 空闲期间若有后台任务/子代理发起权限请求：先查 disallowedTools（W3-F1），再在 bypassPermissions 下自动放行，否则优雅取消，不再抛 -32603
    onRequest: async (method, params) => {
      if (method === "session/request_permission") {
        const options = Array.isArray(params?.options) ? params.options : [];
        const allowOpt = pickAcpAllowOption(options);
        const rejectOpt = options.find(isAcpRejectOpt);
        const tcInput = params?.toolCall?.rawInput || params?.toolCall?.input || {};
        const rawTitle = params?.toolCall?.title || params?.toolCall?.name || params?.toolCall?.kind || "";
        const toolTitle = rawTitle || Object.keys(tcInput).length ? resolveAcpToolName(params.toolCall, tcInput) : "Antigravity Tool";
        const toolRaw = params?.toolCall?.name || "";
        const toolKind = params?.toolCall?.kind || "";
        if (isAcpToolDisallowed(toolTitle, toolKind, entry.disallowedTools)
          || (rawTitle && rawTitle !== toolTitle && isAcpToolDisallowed(rawTitle, toolKind, entry.disallowedTools))
          || (toolRaw && isAcpToolDisallowed(toolRaw, toolKind, entry.disallowedTools))) {
          return rejectOpt
            ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }
        const gPair = acpToGuardInput(toolTitle, tcInput, { toolRaw, toolKind });
        if (judge(gPair.tool, gPair.input) || isAcpHumanTool(toolTitle, toolRaw, rawTitle)) {
          return rejectOpt
            ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }
        if (entry.restrictedRun || entry.unattended || entry.sched || (Array.isArray(entry.allowedTools) && entry.allowedTools.length > 0)) {
          if (!safeMode() && entry.unattended && Array.isArray(entry.allowedTools) && entry.allowedTools.length > 0 && allowOpt
            && (isAcpToolAllowed(toolTitle, toolKind, entry.allowedTools)
              || (toolRaw && isAcpToolAllowed(toolRaw, toolKind, entry.allowedTools)))) {
            return { outcome: { outcome: "selected", optionId: allowOpt.optionId } };
          }
          return rejectOpt
            ? { outcome: { outcome: "selected", optionId: rejectOpt.optionId } }
            : { outcome: { outcome: "cancelled" } };
        }
        if (!safeMode() && entry.permMode === "bypassPermissions" && allowOpt) {
          return { outcome: { outcome: "selected", optionId: allowOpt.optionId } };
        }
        return { outcome: { outcome: "cancelled" } };
      }
      throw new Error(`Unsupported idle ACP callback: ${method}`);
    },
  });
  if (entry.idleTimer) clearTimeout(entry.idleTimer);
  entry.lastCpuTicks = readProcCpuTicks(entry.client.child?.pid);
  const armIdleGc = () => {
    entry.idleTimer = setTimeout(() => {
      if (ACP_POOL.get(activeSessionId) === entry && !entry.busy) {
        if (entry.client.closed || (entry.client.child && (entry.client.child.exitCode !== null || entry.client.child.signalCode !== null))) {
          closeAcpSession(activeSessionId);
          return;
        }
        // 空闲唤醒进行中绝不回收常驻进程（P1-7）
        if (entry.idleBurstActive || entry.idleRun) {
          entry.lastUsed = Date.now();
          armIdleGc();
          return;
        }
        // 先对账已完工的子代理，避免幽灵子代理永久拖住空闲回收（C-09）
        let gcBgChanged = false;
        if (entry.bgTasks?.size > 0 && pruneExpiredBgTasks(poolScope, entry.bgTasks)) gcBgChanged = true;
        if (reconcileFinishedSubagents({
          agents: entry.acpAgents,
          bgTasks: entry.bgTasks,
          poolScope,
          sessionId: activeSessionId,
          cwd: entry.cwd,
          agentDirs: entry.acpAgentDirs,
          reportedConvs: entry.reportedAgentConvs,
          brainDir,
        })) gcBgChanged = true;
        if (gcBgChanged) onBgChange?.([...entry.bgTasks.values()]);
        // 先查常驻 agy acp 进程的真实活跃度（CPU 滴答或 acp-server-*-<pid>.log 近期写入）：
        // 子代理在 agy 内部跑时不会向父会话发 session/update，只要进程还在干活就顺延不杀，杜绝误发 SIGTERM 引发 Server restart
        const act = acpChildActive(entry.client.child?.pid, entry.lastCpuTicks, Date.now());
        if (act.cpuTicks >= 0) entry.lastCpuTicks = act.cpuTicks;
        if (act.active) {
          entry.lastUsed = Date.now();
          armIdleGc();
          return;
        }
        if (entry.bgTasks?.size > 0) {
          const now = Date.now();
          const hasPersistent = [...entry.bgTasks.values()].some(
            (t) => t.type === "daemon" || (t.type === "monitor" && !t.finiteCron && (!t.oneShot || (t.expiresAt > now)))
          );
          const bgCap = Math.max(ACP_IDLE_TTL_MS * 3, ACP_BG_IDLE_TTL_MS);
          if (hasPersistent || Date.now() - entry.lastUsed < bgCap) {
            armIdleGc();
            return;
          }
        }
        log(`[agy-acp] 会话 ${activeSessionId.slice(0, 8)} 空闲超时，回收常驻进程`);
        closeAcpSession(activeSessionId);
      }
    }, ACP_IDLE_TTL_MS);
    entry.idleTimer.unref?.();
  };
  // 闲置旧 entry 先关再登记，池里永远只留一个进程
  if (prevBeforePool && prevBeforePool !== entry) closeAcpSession(activeSessionId);
  armIdleGc();
  ACP_POOL.set(activeSessionId, entry);
  if (run) run.acpPooledPid = entry.client?.child?.pid || 0;
  armBgShellWatch();
  armPoolBgWatch();
  // 最多保留 6 个空闲常驻会话，超出先清最久未用且无后台任务/在跑子代理/空闲唤醒的
  if (ACP_POOL.size > 6) {
    const idleEntries = [...ACP_POOL.entries()].filter(([, v]) => !v.busy && !v.idleBurstActive && !v.idleRun);
    const quietEntries = idleEntries.filter(([, v]) => !(v.bgTasks?.size > 0) && ![...(v.acpAgents?.values() || [])].some((r) => r && r.status === "running"));
    const pool = quietEntries.length ? quietEntries : idleEntries;
    const oldest = pool.sort((a, b) => a[1].lastUsed - b[1].lastUsed)[0];
    if (oldest) closeAcpSession(oldest[0]);
  }
}
