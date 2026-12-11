// ─────────────────────────────────────────────────────────────────────
//  acp-pool.mjs —— 常驻 ACP 进程池、后台任务定时清理与会话关闭管理
// ─────────────────────────────────────────────────────────────────────
import path from "node:path";
import { log } from "./config.mjs";
import { onShutdown } from "./crashguard.mjs";
import { registerAcpIdleBurstForProvider } from "./runs.mjs";
import { publish } from "./bus.mjs";
import { acpAgentDone } from "./agents.mjs";
import { emitShellSubDone, killBgChildTree } from "./acp-proc.mjs";
import { ACP_KILL_GRACE_MS, killAcpChild } from "./acp-client.mjs";
import { mapUiModeToAcp } from "./acp-events.mjs";

// 按 sessionId 保活的常驻 ACP 客户端池：同一会话同配置直接复用进程，避免每轮重启 agy
export const ACP_POOL = new Map();
// 所有未关闭的 ACP 客户端（含尚在首轮握手/执行中的冷启进程），用于 CCAPP_RUN_ID 解耦与 leftover 识别
export const ACP_LIVE_CLIENTS = new Map(); // client -> { client, originRunId, originStart, sessionId }

// 一次性 schedule(DurationSeconds) 的墙钟到期清理定时器（独立存于模块级 Map，避免挂进 bgTasks 引发 JSON 序列化循环引用）
const BG_EXPIRY_TIMERS = new Map(); // `${scopeKey}\0${taskId}` -> Timeout

/** 将已绑定或已结束的后台任务引用（含 fullId / short task-N / .log 路径）记录进拉黑集合，防止同会话或同轮次重进 freshLogs */
export function recordRetiredTaskRef(set, ref) {
  if (!set || !ref) return;
  const s = String(ref).trim();
  if (!s) return;
  set.add(s);
  const mShort = /(?:^|[\\/])(task-\d+)(?:\.log)?$/i.exec(s);
  if (mShort) set.add(mShort[1]);
}

export function clearBgExpiryTimer(scopeKey, taskId) {
  const k = `${scopeKey}\0${taskId}`;
  const t = BG_EXPIRY_TIMERS.get(k);
  if (t) { clearTimeout(t); BG_EXPIRY_TIMERS.delete(k); }
}

export function clearAllBgExpiryTimers(scopeKey) {
  const prefix = `${scopeKey}\0`;
  for (const [k, t] of BG_EXPIRY_TIMERS) {
    if (k.startsWith(prefix)) { clearTimeout(t); BG_EXPIRY_TIMERS.delete(k); }
  }
}

export function armBgExpiryTimer(scopeKey, map, item, onChange) {
  if (!item?.oneShot || !(item.expiresAt > 0)) return;
  clearBgExpiryTimer(scopeKey, item.id);
  const MAX_TIMEOUT_MS = 0x7fffffff;
  const rem = item.expiresAt - Date.now();
  const delay = Math.min(Math.max(10, rem), MAX_TIMEOUT_MS);
  const k = `${scopeKey}\0${item.id}`;
  const timer = setTimeout(() => {
    BG_EXPIRY_TIMERS.delete(k);
    if (map.get(item.id) !== item) return;
    if (item.expiresAt > Date.now()) {
      armBgExpiryTimer(scopeKey, map, item, onChange);
      return;
    }
    map.delete(item.id);
    onChange?.();
  }, delay);
  timer.unref?.();
  BG_EXPIRY_TIMERS.set(k, timer);
}

export function pruneExpiredBgTasks(scopeKey, map, now = Date.now()) {
  if (!map || !map.size) return false;
  let changed = false;
  for (const [k, v] of map) {
    if (v?.oneShot && v.expiresAt > 0 && v.expiresAt <= now) {
      clearBgExpiryTimer(scopeKey, k);
      map.delete(k);
      changed = true;
    }
  }
  return changed;
}

/** 移除某个后台任务时，同步移除以它为 TimerCondition 的一次性 schedule 定时器（兼容全名、短 ID、workflow taskId、子代理 convId 及 "any"，防跨会话误删） */
export function removeBgTaskAndDependents(scopeKey, map, id, onRemoved = null, extraCondIds = null) {
  if (!map || !id) return false;
  const sid = String(id);
  const shortId = sid.includes("/") ? sid.split("/").pop() : sid;
  const matchesKeyOrTaskId = (k, v) => k === sid
    || (!sid.includes("/") && k.endsWith("/" + sid))
    || (typeof v?.taskId === "string" && (v.taskId === sid || (!sid.includes("/") && v.taskId.endsWith("/" + sid))));
  let changed = false;
  const removedItems = [];
  if (map.has(sid)) {
    const item = map.get(sid);
    map.delete(sid);
    clearBgExpiryTimer(scopeKey, sid);
    changed = true;
    removedItems.push(item);
    onRemoved?.(item);
  } else {
    for (const [k, v] of [...map]) {
      if (matchesKeyOrTaskId(k, v)) {
        map.delete(k);
        clearBgExpiryTimer(scopeKey, k);
        changed = true;
        removedItems.push(v);
        onRemoved?.(v);
      }
    }
  }
  const condRefs = new Set([sid, shortId].filter(Boolean));
  const condRefsLower = new Set([sid.toLowerCase(), shortId.toLowerCase()].filter(Boolean));
  for (const rm of removedItems) {
    if (rm?.id) {
      const a = String(rm.id);
      condRefs.add(a); condRefsLower.add(a.toLowerCase());
      if (a.includes("/")) { const sa = a.split("/").pop(); condRefs.add(sa); condRefsLower.add(sa.toLowerCase()); }
    }
    if (rm?.taskId) {
      const b = String(rm.taskId);
      condRefs.add(b); condRefsLower.add(b.toLowerCase());
      if (b.includes("/")) { const sb = b.split("/").pop(); condRefs.add(sb); condRefsLower.add(sb.toLowerCase()); }
    }
  }
  if (extraCondIds) {
    for (const x of extraCondIds) {
      if (!x) continue;
      const sx = String(x).trim();
      if (!sx) continue;
      condRefs.add(sx); condRefsLower.add(sx.toLowerCase());
      if (sx.includes("/")) { const ss = sx.split("/").pop(); condRefs.add(ss); condRefsLower.add(ss.toLowerCase()); }
    }
  }
  const triggeredAny = removedItems.some((rm) => rm && rm.type !== "monitor") || (Array.isArray(extraCondIds) && extraCondIds.some(Boolean));
  for (const [k, v] of [...map]) {
    const cond = v?.oneShot && typeof v.timerCondition === "string" ? v.timerCondition.trim() : "";
    if (!cond || cond === "never") continue;
    const condLower = cond.toLowerCase();
    let matchCond = (triggeredAny && condLower === "any") || condRefs.has(cond) || condRefsLower.has(condLower);
    if (!matchCond && !cond.includes("/")) {
      matchCond = condRefsLower.has(condLower);
    } else if (!matchCond && cond.includes("/")) {
      // 带会话前缀的 TimerCondition 只在同会话前缀匹配，防跨会话误删
      for (const r of condRefs) {
        if (!r.includes("/") && cond.endsWith("/" + r) && !sid.includes("/")) { matchCond = true; break; }
      }
    }
    if (matchCond) {
      clearBgExpiryTimer(scopeKey, k);
      map.delete(k);
      changed = true;
    }
  }
  return changed;
}

export function reconcileBgTasksFromList(scopeKey, map, outText, onRemoved = null) {
  if (!map || !map.size) return false;
  if (/\btruncated\b|已截断|(?:\r?\n|^)\.{3}\s*$/i.test(outText)) return false;
  const liveIds = new Set();
  const re = /\b(?:TaskId|task[_\s-]?id)["':=\s]+([A-Za-z0-9._/-]*[A-Za-z0-9_/-])|\b([0-9a-f-]{8,}\/task-\d+|task-\d+)\b/gi;
  let m;
  while ((m = re.exec(outText)) !== null) {
    const tok = m[1] || m[2];
    if (tok) {
      liveIds.add(tok);
      if (tok.includes("/")) liveIds.add(tok.split("/").pop());
    }
  }
  if (!liveIds.size) return false;
  let changed = false;
  for (const [k, v] of map) {
    const tidRef = typeof v.taskId === "string" ? v.taskId : "";
    const isTaskWorkflow = v.type === "workflow" && (/(?:^|\/)task-\d+$/.test(String(k)) || /(?:^|\/)task-\d+$/.test(tidRef));
    if (v.type !== "shell" && !isTaskWorkflow) continue;
    const shortK = k.includes("/") ? k.split("/").pop() : k;
    const shortTid = tidRef.includes("/") ? tidRef.split("/").pop() : tidRef;
    const alive = liveIds.has(k) || liveIds.has(shortK) || (tidRef && (liveIds.has(tidRef) || liveIds.has(shortTid)));
    if (!alive) {
      if (removeBgTaskAndDependents(scopeKey, map, k, onRemoved)) changed = true;
    }
  }
  return changed;
}

export function settleEntryOnDestroy(entry, sessionId, { reason = "已停止" } = {}) {
  if (!entry || entry._destroyedSettled) return;
  entry._destroyedSettled = true;
  const sid = sessionId || entry.sessionId || "";
  const nowAt = Date.now();
  let hadBg = false;
  if (entry.bgTasks?.size) {
    hadBg = true;
    for (const item of [...entry.bgTasks.values()]) {
      emitShellSubDone(item, "stopped", (ev) => publish({ ...ev, ...(sid ? { sessionId: sid } : {}) }));
    }
    entry.bgTasks.clear();
  }
  if (entry.acpAgents?.size) {
    for (const rec of entry.acpAgents.values()) {
      if (!rec || rec.status !== "running") continue;
      rec.status = "stopped";
      if (rec.convId) entry.reportedAgentConvs?.delete(rec.convId.toLowerCase());
      let file = null;
      if (entry.cwd && sid) {
        try {
          file = acpAgentDone(entry.cwd, sid, {
            id: rec.id,
            dir: entry.acpAgentDirs?.get(rec.id) || null,
            name: rec.name || "agent",
            status: "stopped",
            why: reason,
            report: "",
          });
        } catch {}
      }
      publish({
        type: "ag",
        ...(sid ? { sessionId: sid } : {}),
        k: "done",
        id: rec.id,
        status: "stopped",
        why: reason,
        ...(file ? { file } : {}),
        at: nowAt,
      });
    }
  }
  if (entry.idleRun) {
    entry.idleRun.bgList = [];
    entry.idleRun.bg = 0;
  }
  if (hadBg) {
    try { entry.onBgChange?.([]); } catch {}
  }
}

function finalizeClose(entry, graceMs) {
  try { entry.client.close(); } catch { /* 关闭客户端失败可忽略 */ }
  killAcpChild(entry.client.child, graceMs);
}

/** 同步从池中摘除并清理定时器/子代理状态，供登出等异步 RPC 收尾前防并发复用 */
export function evictAcpSessionForLogout(sessionId) {
  const entry = sessionId && ACP_POOL.get(sessionId);
  if (!entry) return null;
  // 无论当前是否 busy 都先标记驱逐与释放即关，防止活跃轮次收尾时把已登出客户端重新塞回 ACP_POOL
  entry.evicted = true;
  entry.forceCloseOnRelease = true;
  clearAllBgExpiryTimers(`pool:${sessionId}`);
  try { entry.clearIdleDeferred?.(); } catch { /* 清理延迟队列失败可忽略 */ }
  try { entry.clearBgWatch?.(); } catch { /* 清理后台监听失败可忽略 */ }
  try { entry.clearPoolBgWatch?.(); } catch { /* 清理池后台监听失败可忽略 */ }
  try { entry.flushIdle?.(true); } catch { /* 冲刷空闲状态失败可忽略 */ }
  ACP_POOL.delete(sessionId);
  ACP_LIVE_CLIENTS.delete(entry.client);
  settleEntryOnDestroy(entry, sessionId);
  if (entry.idleTimer) clearTimeout(entry.idleTimer);
  return {
    entry,
    finalize: (immediate = false) => finalizeClose(entry, immediate ? 0 : ACP_KILL_GRACE_MS),
  };
}

/** 前台轮次 endRun 完成后放行对应会话的空闲唤醒门闸（TLA-P1-2） */
export function releaseAcpIdleGate(sessionId) {
  const entry = sessionId && ACP_POOL.get(sessionId);
  if (!entry || entry.busy || entry.client?.closed) return;
  try { entry.releaseIdleGate?.(); } catch {}
}

/** 销毁池中某个会话的常驻 ACP 进程 */
export function closeAcpSession(sessionId, { immediate = false } = {}) {
  const evicted = evictAcpSessionForLogout(sessionId);
  if (!evicted) return;
  const { entry, finalize } = evicted;
  if (!immediate && entry.canClose && entry.client && !entry.client.closed) {
    entry.client.request("session/close", { sessionId }, 600)
      .catch(() => { /* session/close 超时或进程已退出，继续收尾 */ })
      .finally(() => finalize(false));
    return;
  }
  finalize(immediate);
}

/** 查询某会话当前存活（在途或常驻池中）的运行中 ACP 子代理 toolId 集合（供 GET /api/session/:id/agents 对账，P0-10） */
export function getLiveAcpAgentIds(sessionId) {
  const out = new Set();
  if (!sessionId) return out;
  const sid = String(sessionId);
  const collect = (map) => {
    if (!map) return;
    for (const rec of map.values()) {
      if (rec && rec.status === "running" && rec.id) out.add(String(rec.id));
    }
  };
  const pooled = ACP_POOL.get(sid);
  if (pooled && !pooled.client?.closed) collect(pooled.acpAgents);
  for (const meta of ACP_LIVE_CLIENTS.values()) {
    if (meta && !meta.client?.closed && String(meta.sessionId || "") === sid) collect(meta.acpAgents);
  }
  return out;
}

/** 查询某会话当前内存中的 ACP 子代理记录（标准 k:"spawn" 形态，供尚未落盘新会话的 /agents 接口返回，P0-10） */
export function getLiveAcpAgentRecords(sessionId) {
  if (!sessionId) return [];
  const sid = String(sessionId);
  const seen = new Map();
  const collect = (map, dirs) => {
    if (!map) return;
    for (const rec of map.values()) {
      if (!rec || !rec.id || seen.has(rec.id)) continue;
      const d = dirs?.get(rec.id) || null;
      const file = d ? path.join(d, "brief.md") : null;
      seen.set(rec.id, {
        at: rec.startedAt || Date.now(),
        k: "spawn",
        id: String(rec.id),
        tool: String(rec.id),
        name: String(rec.name || "agent"),
        parent: null,
        depth: 1,
        bg: true,
        file,
        by: "main",
      });
    }
  };
  const pooled = ACP_POOL.get(sid);
  if (pooled && !pooled.client?.closed) collect(pooled.acpAgents, pooled.acpAgentDirs);
  for (const meta of ACP_LIVE_CLIENTS.values()) {
    if (meta && !meta.client?.closed && String(meta.sessionId || "") === sid) collect(meta.acpAgents, meta.acpAgentDirs);
  }
  return [...seen.values()];
}

/** 按起跑时继承的 CCAPP_RUN_ID 反查当前存活 ACP 客户端对应的 sessionId（池化进程跨轮次建档用，7.3） */
export function acpSessionByRunId(runId) {
  const rid = String(runId || "");
  if (!rid) return "";
  for (const entry of ACP_POOL.values()) {
    if (entry && !entry.client?.closed && entry.originRunId === rid && entry.sessionId) {
      return entry.sessionId;
    }
  }
  for (const meta of ACP_LIVE_CLIENTS.values()) {
    if (meta && !meta.client?.closed && meta.originRunId === rid && meta.sessionId) {
      return meta.sessionId;
    }
  }
  return "";
}

/** 返回所有未关闭的 ACP 进程起跑编号与启动时刻 [originRunId, originStart]，供 leftoverProcs 豁免（7.3） */
export function acpActiveOriginRuns() {
  const out = new Map();
  const record = (rid, t0, client) => {
    if (!rid || !client || client.closed) return;
    if (client.child && (client.child.exitCode !== null || client.child.signalCode !== null)) return;
    if (!out.has(rid) || (t0 != null && out.get(rid) == null)) out.set(rid, t0 ?? null);
  };
  for (const entry of ACP_POOL.values()) record(entry?.originRunId, entry?.originStart, entry?.client);
  for (const meta of ACP_LIVE_CLIENTS.values()) record(meta?.originRunId, meta?.originStart, meta?.client);
  return [...out.entries()];
}

/** 查询常驻 ACP 进程池中正在后台运行的任务列表（供前端顶部后台任务条展示） */
export function getAcpPoolBg(sessionId) {
  if (sessionId) {
    const e = ACP_POOL.get(sessionId);
    if (e?.bgTasks?.size) pruneExpiredBgTasks(`pool:${sessionId}`, e.bgTasks);
    return e && e.bgTasks?.size ? [...e.bgTasks.values()] : [];
  }
  const out = {};
  for (const [sid, e] of ACP_POOL) {
    if (e.bgTasks?.size) {
      pruneExpiredBgTasks(`pool:${sid}`, e.bgTasks);
      if (e.bgTasks.size) out[sid] = [...e.bgTasks.values()];
    }
  }
  return out;
}

/** 查询常驻 ACP 进程池中正在推送空闲后台回报的虚拟轮次（供 /api/state 对账识别，避免前端误掐） */
export function getAcpIdleRuns() {
  const out = [];
  for (const e of ACP_POOL.values()) {
    if (e.idleRun) out.push(e.idleRun);
  }
  return out;
}

var IDLE_SETTLED_HOOKS;
/** 注册 ACP 空闲冲刷（idleBurst）结束后的唤醒钩子（供 queue.mjs 立即泵出等待中的同会话消息，C-02） */
export function onAcpIdleSettled(fn) {
  if (typeof fn !== "function") return;
  if (!IDLE_SETTLED_HOOKS) IDLE_SETTLED_HOOKS = [];
  if (!IDLE_SETTLED_HOOKS.includes(fn)) IDLE_SETTLED_HOOKS.push(fn);
}
export function notifyIdleSettled(sessionId) {
  if (!IDLE_SETTLED_HOOKS) return;
  for (const fn of IDLE_SETTLED_HOOKS) {
    try { fn(sessionId); } catch {}
  }
}

/** 查询某会话当前是否正处于 ACP 空闲冲刷（idleBurst）期，用于队列泳道互斥，防并发 session/prompt 取消工具（C-02） */
export function hasAcpIdleBurst(sessionId) {
  if (!sessionId) return false;
  const e = ACP_POOL.get(sessionId);
  return Boolean(e && (e.idleBurstActive || e.idleRun));
}

registerAcpIdleBurstForProvider((providerId) => {
  if (!providerId) return false;
  for (const e of ACP_POOL.values()) {
    if (!e || (!e.idleBurstActive && !e.idleRun)) continue;
    if (e.provider ? e.provider === providerId : (providerId === "openai" ? !!e.ignoreAgentWindow : true)) {
      return true;
    }
  }
  return false;
});

/** 显式停止正在进行中的 ACP 空闲冲刷（按 idleRun.id 或 sessionId；不传参则停掉全部） */
export function abortAcpIdleBurst(idOrSid = null) {
  let stopped = false;
  for (const [sid, e] of ACP_POOL) {
    if (!e || (!e.idleBurstActive && !e.idleRun)) continue;
    if (idOrSid && e.idleRun?.id !== idOrSid && sid !== idOrSid) continue;
    try { e.client?.notify("session/cancel", { sessionId: sid }); } catch {}
    try { e.flushIdle?.(false, { aborted: true }); } catch {}
    stopped = true;
  }
  return stopped;
}

/** 全局切权限模式或开启安全模式时同步更新 ACP 池中所有项的 permMode：
 *  - 带 --dangerously-skip-permissions 启动的常驻 worker 在 agy 内部锁定为 always-proceed，
 *    降权时无论是否处于 idleBurstActive 都立即回收（busy 时标记释放即关）；
 *  - 受限（unattended / sched / allowedTools）池项绝不提权；
 *  - 不改非 idleBurst 项的 appliedPermMode，从而下次复用若与服务端模式不符会自动 applyMode（C-02 + P0-01）。 */
export function setAcpPoolPermMode(mode, { clampOnly = false } = {}) {
  if (!mode) return 0;
  const isPermissive = (m) => m === "bypassPermissions" || m === "acceptEdits" || m === "auto";
  let n = 0;
  for (const [sid, e] of [...ACP_POOL.entries()]) {
    if (!e) continue;
    const isRestricted = !!(e.restrictedRun || e.unattended || e.sched || (Array.isArray(e.allowedTools) && e.allowedTools.length > 0));
    if (e.spawnedSkipPerms && mode !== "bypassPermissions") {
      if (e.busy) {
        e.forceCloseOnRelease = true;
        if (clampOnly) {
          // TLA-P1-1：开启安全模式时立即中止正在运行的 --dangerously-skip-permissions 进程，不等整轮结束
          try { e.onForceDowngrade?.(); } catch {}
        }
        n++;
        continue;
      }
      // 空闲或正在 idleBurst：立即中断并销毁常驻进程，禁止 --dangerously-skip-permissions 绕过降权
      if (e.idleBurstActive || e.idleRun) {
        try { e.client?.notify("session/cancel", { sessionId: sid }); } catch {}
        try { e.flushIdle?.(true, { aborted: true }); } catch {}
      }
      closeAcpSession(sid, { immediate: true });
      n++;
      continue;
    }
    if (e.busy) continue;
    const syncWarmDowngrade = (targetSrv) => {
      if (!e.client || e.client.closed) return;
      const modeId = mapUiModeToAcp(targetSrv, e.modes?.availableModes);
      if (modeId) {
        e.client.request("session/set_mode", { sessionId: sid, modeId }, 5000)
          .then(() => { e.appliedPermMode = targetSrv; })
          .catch(() => {
            // 降权 RPC 失败时 fail-closed 销毁仍在池中的空闲进程，禁止残留高权模式执行后续 idleBurst
            if (ACP_POOL.get(sid) === e && !e.busy) closeAcpSession(sid, { immediate: true });
          });
      } else {
        // agent 无对应安全 modeId 可切，fail-closed 销毁暖进程
        closeAcpSession(sid, { immediate: true });
      }
    };
    if (clampOnly) {
      if (!isPermissive(e.permMode) && !isPermissive(e.appliedPermMode)) continue;
      e.permMode = "default";
      if (e.idleRun) e.idleRun.permMode = "default";
      // TLA-P1-1：开启安全模式对所有暖进程（含非 idleBurst 静默态）立即下发 session/set_mode 降权或关闭
      syncWarmDowngrade("default");
      n++;
      continue;
    }
    if (isRestricted && isPermissive(mode)) continue;
    const wasPermissive = isPermissive(e.permMode) || isPermissive(e.appliedPermMode);
    e.permMode = mode;
    if (e.idleRun) e.idleRun.permMode = mode;
    if (!isPermissive(mode) && wasPermissive) {
      // 从宽松模式降权到受限/默认模式：对所有暖进程立即同步降权，杜绝后续 idleBurst 沿用旧 accept-edits
      syncWarmDowngrade(mode);
    } else if ((e.idleBurstActive || e.idleRun) && e.client && !e.client.closed) {
      const targetSrv = isRestricted && isPermissive(mode) ? "default" : mode;
      const modeId = mapUiModeToAcp(targetSrv, e.modes?.availableModes);
      if (modeId) e.client.request("session/set_mode", { sessionId: sid, modeId }, 5000).then(() => { e.appliedPermMode = targetSrv; }).catch(() => {});
    }
    n++;
  }
  return n;
}

/** 停止某个 ACP 会话的后台任务：只删本地登记，绝不发全会话 session/cancel。
 *  ACP 没有单任务取消协议，发 session/cancel 会把正在跑的主轮次一并取消（B9）；
 *  当停掉的是子代理/工作流时，同步更新 acpAgents 状态、广播 ag stopped 事件并写入联络簿（C-09）；
 *  传入具体 taskId（单条停用）时不误杀整个空闲常驻进程，仅 !taskId 整会话清场时才回收进程。 */
export function stopAcpBgTask(sessionId, taskId) {
  const entry = sessionId && ACP_POOL.get(sessionId);
  if (!entry) return false;
  // 若当前有复用中的活跃轮次，优先走活跃轮 dropActiveBg（同步清 turnScope、run.bgList、tool.bgTaskId 与 stoppedBgToolIds，P1-2）
  if (entry.busy && typeof entry.dropActiveBg === "function") {
    const activeDropped = entry.dropActiveBg(taskId);
    if (activeDropped) return true;
  }
  const poolScope = `pool:${sessionId}`;
  entry.nudgedBgTasks ||= new Set();
  entry.retiredTaskIds ||= new Set();
  const stoppedAgents = [];
  const stoppedShells = [];
  let found = false;
  if (taskId) {
    const tid = String(taskId);
    const matchTask = (x) => {
      if (!x) return false;
      const a = String(x.id || ""), b = String(x.taskId || "");
      return a === tid || b === tid || (!tid.includes("/") && (a.endsWith("/" + tid) || b.endsWith("/" + tid)));
    };
    const item = entry.bgTasks?.get(tid) || [...(entry.bgTasks?.values() || [])].find(matchTask) || null;
    const rec = entry.acpAgents?.get(item?.id || tid) || entry.acpAgents?.get(tid) || null;
    if (item && (item.type === "shell" || item.type === "daemon") && typeof item.childKey === "string" && item.childKey.length > 0) {
      try { killBgChildTree(entry.client?.child?.pid, item.childKey); } catch {}
    }
    if (rec && rec.status === "running" && (!item || item.type === "agent" || item.type === "workflow")) {
      stoppedAgents.push(rec);
      found = true;
    }
    recordRetiredTaskRef(entry.retiredTaskIds, tid);
    if (item) {
      found = true;
      entry.nudgedBgTasks.add(item.id);
      if (item.taskId) entry.nudgedBgTasks.add(item.taskId);
      recordRetiredTaskRef(entry.retiredTaskIds, item.id);
      recordRetiredTaskRef(entry.retiredTaskIds, item.taskId);
      recordRetiredTaskRef(entry.retiredTaskIds, item.logPath);
    }
    if (removeBgTaskAndDependents(poolScope, entry.bgTasks, tid, (rm) => stoppedShells.push(rm), rec?.convId ? [rec.convId] : null)) {
      found = true;
    }
  } else {
    if (entry.bgTasks?.size) found = true;
    for (const item of entry.bgTasks?.values() || []) {
      if (item && (item.type === "shell" || item.type === "daemon") && typeof item.childKey === "string" && item.childKey.length > 0) {
        try { killBgChildTree(entry.client?.child?.pid, item.childKey); } catch {}
      }
      recordRetiredTaskRef(entry.retiredTaskIds, item?.id);
      recordRetiredTaskRef(entry.retiredTaskIds, item?.taskId);
      recordRetiredTaskRef(entry.retiredTaskIds, item?.logPath);
      stoppedShells.push(item);
    }
    for (const rec of entry.acpAgents?.values() || []) {
      if (rec && rec.status === "running") { stoppedAgents.push(rec); found = true; }
    }
    for (const k of entry.bgTasks?.keys() || []) entry.nudgedBgTasks.add(k);
    clearAllBgExpiryTimers(poolScope);
    entry.bgTasks?.clear();
  }
  if (!found && taskId) return false;
  for (const shItem of stoppedShells) {
    emitShellSubDone(shItem, "stopped", (ev) => publish({ ...ev, sessionId }));
  }
  for (const rec of stoppedAgents) {
    rec.status = "stopped";
    if (rec.convId) entry.reportedAgentConvs?.delete(rec.convId.toLowerCase());
    let reportFile = null;
    if (entry.cwd && sessionId) {
      try {
        reportFile = acpAgentDone(entry.cwd, sessionId, {
          id: rec.id,
          dir: entry.acpAgentDirs?.get(rec.id) || null,
          name: rec.name || "agent",
          status: "stopped",
          why: "已停止",
          report: "",
        });
      } catch {}
    }
    publish({
      type: "ag",
      sessionId,
      k: "done",
      id: rec.id,
      status: "stopped",
      why: "已停止",
      ...(reportFile ? { file: reportFile } : {}),
      at: Date.now(),
    });
  }
  // 同步刷新进行中的 idleRun.bgList，避免前端 runStrip 优先读到旧的 idleRun.bgList 留下幽灵行（P1-1 / P1-2）
  if (entry.idleRun) {
    const curList = [...(entry.bgTasks?.values() || [])];
    entry.idleRun.bgList = curList;
    entry.idleRun.bg = curList.length;
  }
  const hasWatchableShell = [...(entry.bgTasks?.values() || [])].some(
    (t) => t && t.type === "shell" && typeof t.childKey === "string" && t.childKey.length > 0 && !entry.nudgedBgTasks.has(t.id)
  );
  if (!hasWatchableShell) {
    try { entry.clearBgWatch?.(); } catch {}
  }
  const hasRunningAgents = [...(entry.acpAgents?.values() || [])].some((r) => r && r.status === "running");
  if (!entry.bgTasks?.size && !hasRunningAgents) {
    try { entry.clearPoolBgWatch?.(); } catch {}
  }
  if (!taskId && !entry.busy && !entry.idleBurstActive && (!entry.bgTasks || entry.bgTasks.size === 0)) {
    closeAcpSession(sessionId);
  }
  return found || !taskId;
}

/** 网关关闭或测试收尾时清理所有常驻 ACP 进程 */
export function closeAllAcpClients() {
  for (const sid of [...ACP_POOL.keys()]) closeAcpSession(sid, { immediate: true });
  for (const [client] of [...ACP_LIVE_CLIENTS]) {
    ACP_LIVE_CLIENTS.delete(client);
    try { client.close(); } catch { /* 关闭客户端失败可忽略 */ }
    if (client.child) killAcpChild(client.child, 0);
  }
}

onShutdown("ACP 会话池", () => closeAllAcpClients());


/** 查询常驻 ACP_POOL 存活子进程对应的 sessionId（供 run.mjs privWitness 池化兜底，C-01） */
export function acpPoolSessionForPid(anc, top) {
  for (const entry of ACP_POOL.values()) {
    const c = entry?.client?.child;
    if (!c || !c.pid || c.exitCode !== null || c.signalCode !== null) continue;
    if (anc === process.pid ? top === c.pid : anc === c.pid) return entry.sessionId || "";
  }
  return "";
}

