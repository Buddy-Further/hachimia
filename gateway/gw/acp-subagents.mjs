// ─────────────────────────────────────────────────────────────────────
//  acp-subagents.mjs —— 子代理转录本发现、完工对账与后台任务日志观测
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import { CFG, log } from "./config.mjs";
import { publish } from "./bus.mjs";
import { acpAgentDone } from "./agents.mjs";
import { UUID_EXACT_RE, UUID_IN_STR_RE, fileUriToLocalPath, firstLineOf } from "./acp-proc.mjs";
import { removeBgTaskAndDependents } from "./acp-pool.mjs";
import { registerBrainParent } from "./agy-usage.mjs";

/** 自适应轻量读取 transcript.jsonl 尾部（先 64KB，若大帧被截断自动扩读至 256KB），绝不全量读超大文件 */
function readTranscriptTail(logPath, { initialBytes = 64 * 1024, maxBytes = 256 * 1024 } = {}) {
  let st;
  try { st = fs.statSync(logPath); } catch { return null; }
  if (!st.isFile() || st.size <= 0) return null;
  const readChunk = (cap) => {
    const offset = st.size > cap ? st.size - cap : 0;
    const len = st.size - offset;
    let fd = null;
    try {
      fd = fs.openSync(logPath, "r");
      const buf = Buffer.allocUnsafe(len);
      const n = fs.readSync(fd, buf, 0, len, offset);
      const tail = buf.subarray(0, n).toString("utf8");
      const rawLines = tail.split(/\r?\n/);
      const lines = offset > 0 && rawLines.length > 1 ? rawLines.slice(1) : rawLines;
      const parsed = [];
      for (const raw of lines) {
        const s = raw.trim();
        if (!s) continue;
        try {
          const obj = JSON.parse(s);
          if (obj && typeof obj === "object") parsed.push(obj);
        } catch {}
      }
      return parsed;
    } catch {
      return [];
    } finally {
      if (fd !== null) try { fs.closeSync(fd); } catch {}
    }
  };
  let parsed = readChunk(initialBytes);
  if (!parsed.length && st.size > initialBytes && maxBytes > initialBytes) {
    parsed = readChunk(maxBytes);
  }
  return { st, parsed };
}

/** 从子代理已解析的尾部 transcript 帧提取真实汇报摘要与正文（用于 ag:done why 与 report.md） */
function extractSubagentReport(parsed, parentSessionId = "") {
  if (!Array.isArray(parsed) || !parsed.length) return { why: "已完成", report: "" };
  const wantParent = String(parentSessionId || "").trim().toLowerCase();
  const stripJsonQuotes = (v) => {
    const s = String(v ?? "");
    if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) {
      try { const p = JSON.parse(s); if (typeof p === "string") return p; } catch {}
      return s.slice(1, -1);
    }
    return s;
  };
  let msgReport = "";
  let finalText = "";
  for (let i = parsed.length - 1; i >= 0; i--) {
    const step = parsed[i];
    if (!step || step.type !== "PLANNER_RESPONSE") continue;
    if (!finalText && typeof step.content === "string" && step.content.trim()) {
      finalText = step.content.trim();
    }
    if (!msgReport && Array.isArray(step.tool_calls)) {
      for (let j = step.tool_calls.length - 1; j >= 0; j--) {
        const tc = step.tool_calls[j];
        if (String(tc?.name || "").trim().toLowerCase() !== "send_message") continue;
        const recip = String(tc?.args?.Recipient ?? tc?.arguments?.Recipient ?? "").replace(/^"|"$/g, "").trim().toLowerCase();
        if (wantParent && recip !== wantParent) continue;
        const body = stripJsonQuotes(tc?.args?.Message ?? tc?.arguments?.Message ?? "").trim();
        if (body) { msgReport = body; break; }
      }
    }
    if (msgReport && finalText) break;
  }
  const report = msgReport || finalText || "";
  const why = firstLineOf(finalText || msgReport, 80) || "已完成";
  return { why, report };
}

/** 轻量读取子代理 transcript.jsonl 尾部（64KB→256KB 自适应），确定性判断该子代理是否已交卷闲置（C-09 + W1-F1 + 全链路审计重构）：
 *  1) 兼容 send_message resume 空窗保护（resumedAt / resumedSize / resumedMtimeMs）：重派后未见新进展绝不认旧尾帧；
 *  2) 自动跳过尾部 SYSTEM/CHECKPOINT 自动压缩帧，找到最后一条实质帧；
 *  3) 严格校验 hasAsyncPending（仅认非 PLANNER_RESPONSE 的锚定后台信封头或本轮异步工具调用，彻底消除读代码/报告的误判），
 *     且 hasAsyncPending 门禁排在 reportedConvs / sentToParent 之前；
 *  4) 末帧超 256KB 无法解析但已收 reportedConvs 且静默超 quietMs 时安全兜底，防永久死锁。 */
export function isSubagentTranscriptIdle(logPath, parentSessionId = "", reportedConvs = null, {
  convId = "",
  now = Date.now(),
  quietMs = 3000,
  resumedAt = 0,
  resumedSize = -1,
  resumedMtimeMs = 0,
} = {}) {
  // 兼容旧单测传参形式 isSubagentTranscriptIdle(subId, { brainDir, parentSessionId, now })
  if (parentSessionId && typeof parentSessionId === "object") {
    const o = parentSessionId;
    const resolved = o.brainDir && logPath && !path.isAbsolute(String(logPath))
      ? path.join(o.brainDir, String(logPath), ".system_generated", "logs", "transcript.jsonl")
      : logPath;
    return isSubagentTranscriptIdle(resolved, o.parentSessionId || "", o.reportedConvs || null, {
      convId: o.convId || "",
      now: o.now ?? Date.now(),
      quietMs: o.quietMs ?? 3000,
      resumedAt: o.resumedAt || 0,
      resumedSize: o.resumedSize ?? -1,
      resumedMtimeMs: o.resumedMtimeMs || 0,
    });
  }
  if (!logPath || typeof logPath !== "string") return false;
  const tailRes = readTranscriptTail(logPath);
  if (!tailRes) return false;
  const { st, parsed } = tailRes;

  // send_message 重派空窗保护：若文件体积与 mtime 尚未越过重派时刻的基线，说明新一轮还没落盘，绝不认上一轮尾帧
  if (resumedAt > 0 && resumedSize >= 0 && st.size <= resumedSize && st.mtimeMs <= resumedMtimeMs + 50) {
    return false;
  }

  const effConv = String(convId || (UUID_IN_STR_RE.exec(logPath)?.[1] || "")).toLowerCase();
  let hasReported = false;
  if (effConv && reportedConvs && reportedConvs.size > 0) {
    hasReported = reportedConvs.has(effConv) || [...reportedConvs].some((c) => String(c).toLowerCase() === effConv);
  }

  // 跳过尾部自动压缩 CHECKPOINT 帧，定位最后一条实质帧
  let lastIdx = parsed.length - 1;
  while (lastIdx >= 0 && parsed[lastIdx]?.type === "CHECKPOINT" && parsed[lastIdx]?.source === "SYSTEM") {
    lastIdx--;
  }
  const last = lastIdx >= 0 ? parsed[lastIdx] : null;
  if (!last) {
    // 单帧极端超 256KB 无法解析：仅在已明确收到父会话 reportedConvs 且文件静默超 quietMs（且越过 resumedAt）时兜底防永久死锁
    if (hasReported && now - st.mtimeMs >= quietMs && (!resumedAt || st.mtimeMs > resumedAt)) return true;
    return false;
  }
  if (last.source !== "MODEL" || last.type !== "PLANNER_RESPONSE" || last.status !== "DONE") return false;
  if (Array.isArray(last.tool_calls) && last.tool_calls.length > 0) return false;

  const tsRaw = last.timestamp || last.created_at || last.updated_at || "";
  const parsedTs = tsRaw ? Date.parse(tsRaw) : NaN;
  const refTs = Number.isFinite(parsedTs) ? parsedTs : st.mtimeMs;
  if (resumedAt > 0 && refTs < resumedAt - 500) return false;

  const isInboundMsg = (ev) => {
    if (!ev || typeof ev !== "object") return false;
    if (ev.source === "USER_EXPLICIT" || ev.type === "USER_INPUT") return true;
    const isSys = ev.source === "SYSTEM" || ev.type === "SYSTEM_MESSAGE" || ev.source === "SYSTEM_MESSAGE";
    if (isSys) {
      const txt = typeof ev.content === "string" ? ev.content : JSON.stringify(ev);
      if (txt.includes("[Message]")) return true;
    }
    return false;
  };
  let turnStart = 0;
  for (let i = lastIdx; i >= 0; i--) {
    if (isInboundMsg(parsed[i])) {
      turnStart = i + 1;
      break;
    }
  }
  const turnSteps = parsed.slice(turnStart, lastIdx + 1);
  const wantParent = String(parentSessionId || "").trim();
  const ASYNC_TOOLS = new Set(["invoke_subagent", "run_workflow", "schedule"]);
  // 严格锚定真实工具后台启动信封（跳过 agy 重复打印的最多两组 Created At / Completed At 头），
  // 绝不对 PLANNER_RESPONSE 或 read_file / grep / 已退出命令的正文做全文匹配，彻底消除假阳性。
  const BG_ENV_RE = /^(?:(?:Created At|Completed At):[^\r\n]*\r?\n){0,4}(?:Tool is running (?:as a background task|in the background)|Command running in (?:the )?background)\b/i;
  let hasAsyncPending = false;
  let sentToParent = false;
  for (const step of turnSteps) {
    if (step?.type === "PLANNER_RESPONSE" && Array.isArray(step.tool_calls)) {
      for (const tc of step.tool_calls) {
        const name = String(tc?.name || "").trim().toLowerCase();
        if (name === "send_message") {
          const recip = String(tc?.args?.Recipient ?? tc?.arguments?.Recipient ?? "").replace(/^"|"$/g, "").trim();
          if (wantParent ? recip === wantParent : recip.length > 0) sentToParent = true;
        }
        if (ASYNC_TOOLS.has(name)) hasAsyncPending = true;
      }
      continue;
    }
    if (step?.type === "CHECKPOINT" || step?.type === "SYSTEM_MESSAGE") continue;
    const rawContent = typeof step?.content === "string"
      ? step.content
      : (typeof step?.output === "string" ? step.output : "");
    if (rawContent && BG_ENV_RE.test(rawContent)) {
      hasAsyncPending = true;
    }
  }

  // hasAsyncPending 门禁必须排在 reportedConvs 和 sentToParent 之前，防发完中间进度后继续派孙代理/后台命令被误结
  if (hasAsyncPending) return false;
  if (hasReported) return true;
  if (sentToParent) return true;
  if (typeof last.content !== "string" || last.content.trim().length === 0) return false;
  return now - refTs >= quietMs;
}

/** 统一结算已完工的子代理（C-09）：
 *  结合 user_message 唤醒信封（reportedConvs）与子代理 transcript.jsonl 尾帧确定性对账，
 *  结算后同步更新 rec.status、从 bgTasks 摘除（并联动清理以 convId / any 为条件的定时器）、
 *  提取真实摘要写 report.md、发 ag done 事件（含 why 与 file）。返回 true 表示至少结算了 1 个子代理或改动了 bgTasks。 */
export function reconcileFinishedSubagents({
  agents,
  bgTasks,
  poolScope,
  sessionId,
  cwd,
  agentDirs,
  reportedConvs,
  runId = null,
  onBgChanged = null,
  emitAg = null,
  brainDir = path.join(CFG.home, ".gemini", "antigravity-cli", "brain"),
  now = Date.now(),
  quietMs = 3000,
}) {
  if (!agents || !agents.size) return false;
  if (sessionId && reportedConvs) {
    for (const c of reportedConvs) {
      if (c) registerBrainParent(c, sessionId);
    }
  }
  let settledAny = false;
  let bgChanged = false;
  for (const rec of agents.values()) {
    if (sessionId && rec?.convId) registerBrainParent(rec.convId, sessionId);
    if (!rec || rec.status !== "running") continue;
    const convLower = rec.convId ? String(rec.convId).toLowerCase() : "";
    const hasReported = !!(convLower && reportedConvs && (reportedConvs.has(convLower) || [...reportedConvs].some((x) => String(x).toLowerCase() === convLower)));
    const lp = rec.logPath || (rec.convId && UUID_EXACT_RE.test(rec.convId) && brainDir
      ? path.join(brainDir, rec.convId, ".system_generated", "logs", "transcript.jsonl")
      : null);
    let lpExists = false;
    if (lp) {
      try { lpExists = fs.statSync(lp).isFile(); } catch {}
    }
    const doneByTranscript = lpExists && isSubagentTranscriptIdle(lp, sessionId || "", reportedConvs, {
      convId: convLower,
      now,
      quietMs,
      resumedAt: rec.resumedAt || 0,
      resumedSize: rec.resumedSize ?? -1,
      resumedMtimeMs: rec.resumedMtimeMs || 0,
    });
    // 有 transcript 文件时以尾帧状态为准（防止子代理发中间消息仍在跑时被误结）；无 transcript 文件时可由 reportedConvs 确认交卷
    const finished = doneByTranscript || (!lpExists && hasReported);
    if (!finished) continue;
    settledAny = true;
    rec.status = "done";
    if (convLower && reportedConvs) {
      for (const c of [...reportedConvs]) if (String(c).toLowerCase() === convLower) reportedConvs.delete(c);
    }
    if (bgTasks && removeBgTaskAndDependents(poolScope, bgTasks, rec.id, null, [rec.convId])) bgChanged = true;
    let why = "已完成";
    let report = "";
    if (lpExists) {
      const tailRes = readTranscriptTail(lp);
      if (tailRes?.parsed?.length) {
        const ex = extractSubagentReport(tailRes.parsed, sessionId || "");
        why = ex.why || "已完成";
        report = ex.report || "";
      }
    }
    let reportFile = null;
    if (cwd && sessionId) {
      try {
        reportFile = acpAgentDone(cwd, sessionId, {
          id: rec.id,
          dir: agentDirs?.get(rec.id) || null,
          name: rec.name || "agent",
          status: "done",
          why,
          report,
        });
      } catch {}
    }
    const agEv = {
      type: "ag",
      ...(runId ? { runId } : {}),
      sessionId,
      k: "done",
      id: rec.id,
      name: rec.name || "agent",
      by: rec.by || "main",
      status: "done",
      why,
      ...(reportFile ? { file: reportFile } : {}),
      at: now,
    };
    if (emitAg) emitAg(agEv);
    else publish(agEv);
  }
  if (bgChanged) onBgChanged?.();
  return settledAny || bgChanged;
}

/** 从父会话 transcript.jsonl 增量发现子代理 conversationId / logPath，并经子会话首帧 sender=<parentSessionId> 强校验防跨会话误绑。
 *  全链路修复：
 *  1) 仅首次从大文件中间跳转时丢弃首残行，正常增量读绝不再 rawLines.slice(1) 吞掉首条新子代理；
 *  2) cur.offset 严格停在最后一个换行符字节（未换行半行留到下拍），循环读完至 EOF 消除 512KB 截断；
 *  3) 引入时间基线（createdAt vs rec.startedAt）防冷启动 / 池重建时把新子代理劫持绑到历史已完工子代理；
 *  4) 支持已带 convId 但缺 logPath 的回填与 32KB 首帧解析。 */
export function discoverSubagentBindings({
  sessionId,
  brainDir = path.join(CFG.home, ".gemini", "antigravity-cli", "brain"),
  agents,
  byConv = null,
  bgTasks = null,
  cursor = null,
} = {}) {
  if (!sessionId || !brainDir || !agents || !agents.size) return false;
  let changed = false;
  const cur = cursor || { offset: 0, discovered: new Map() };
  if (!cur.discovered) cur.discovered = new Map();
  for (const rec of agents.values()) {
    if (rec && rec.convId) registerBrainParent(rec.convId, sessionId);
    if (rec && rec.status === "running" && rec.convId && !rec.logPath) {
      const fromDisc = cur.discovered.get(String(rec.convId).toLowerCase())?.logPath || null;
      const lp = fromDisc || (UUID_EXACT_RE.test(rec.convId)
        ? path.join(brainDir, rec.convId, ".system_generated", "logs", "transcript.jsonl")
        : null);
      if (lp) {
        try {
          if (fs.statSync(lp).isFile()) {
            rec.logPath = lp;
            const bi = bgTasks?.get(rec.id);
            if (bi && !bi.logPath) bi.logPath = lp;
            changed = true;
          }
        } catch {}
      }
    }
  }
  const unbound = [...agents.values()].filter((r) => r && r.status === "running" && (!r.convId || !r.logPath));
  if (!unbound.length) return changed;
  const parentLog = path.join(brainDir, String(sessionId), ".system_generated", "logs", "transcript.jsonl");
  try {
    const st = fs.statSync(parentLog);
    if (st.isFile() && st.size > cur.offset) {
      const maxChunk = 512 * 1024;
      const jumpedMidFile = cur.offset === 0 && st.size > maxChunk;
      let start = jumpedMidFile ? st.size - maxChunk : cur.offset;
      let dropFirstLine = jumpedMidFile;
      let fd = null;
      const parseLines = (lines) => {
        for (const line of lines) {
          const s = line.trim();
          if (!s) continue;
          let obj = null;
          try { obj = JSON.parse(s); } catch { continue; }
          const text = typeof obj?.content === "string"
            ? obj.content
            : (typeof obj?.output === "string" ? obj.output : "");
          if (!text || !/Created the following subagent|conversationId/i.test(text)) continue;
          const stepTs = Date.parse(obj?.created_at || obj?.timestamp || "") || 0;
          const reConv = /"conversationId"\s*:\s*"([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"/gi;
          let m;
          while ((m = reConv.exec(text)) !== null) {
            const cid = m[1];
            // 将提取窗口限定在当前 JSON 对象大括号内，避免跨数组项串味，并兼容键在 conversationId 之前
            const winStart = Math.max(0, text.lastIndexOf("{", m.index));
            const winEndBrace = text.indexOf("}", m.index);
            const winEnd = winEndBrace > m.index ? Math.min(text.length, winEndBrace + 1) : Math.min(text.length, m.index + 600);
            const objSlice = text.slice(winStart, winEnd);
            const mLog = /"(?:logAbsoluteUri|transcript)"\s*:\s*"([^"]+)"/i.exec(objSlice);
            const lp = mLog ? fileUriToLocalPath(mLog[1]) : null;
            const mRole = /"role"\s*:\s*"([^"]+)"/i.exec(objSlice);
            const key = cid.toLowerCase();
            const prev = cur.discovered.get(key);
            if (!prev) {
              cur.discovered.set(key, { convId: cid, logPath: lp, role: mRole ? mRole[1] : "", createdAt: stepTs, order: cur.discovered.size });
            } else {
              if (lp && !prev.logPath) prev.logPath = lp;
              if (mRole && !prev.role) prev.role = mRole[1];
              if (stepTs > 0 && (!prev.createdAt || stepTs > prev.createdAt)) prev.createdAt = stepTs;
            }
          }
        }
      };
      try {
        fd = fs.openSync(parentLog, "r");
        let reads = 0;
        while (start < st.size && reads < 8) {
          reads++;
          const len = Math.min(st.size - start, maxChunk);
          const buf = Buffer.allocUnsafe(len);
          const n = fs.readSync(fd, buf, 0, len, start);
          if (n <= 0) break;
          const lastNl = buf.lastIndexOf(0x0a, n - 1);
          if (lastNl < 0) {
            // 文件尾部尚未写完换行符（或极小测试文件未带尾部 \n）
            if (start + n >= st.size && n < maxChunk) {
              const maybe = buf.subarray(0, n).toString("utf8").trim();
              if (maybe.endsWith("}")) {
                try {
                  JSON.parse(maybe);
                  start += n;
                  cur.offset = start;
                  parseLines([maybe]);
                } catch {}
              }
              break;
            }
            // 单行超大（>512KB）：跳过该行继续
            start += n;
            cur.offset = start;
            dropFirstLine = true;
            continue;
          }
          const completeBytes = lastNl + 1;
          const chunk = buf.subarray(0, completeBytes).toString("utf8");
          start += completeBytes;
          cur.offset = start;
          const rawLines = chunk.split(/\r?\n/);
          const lines = dropFirstLine && rawLines.length > 1 ? rawLines.slice(1) : rawLines;
          dropFirstLine = false;
          parseLines(lines);
        }
      } finally {
        if (fd !== null) try { fs.closeSync(fd); } catch {}
      }
    }
  } catch {}
  if (!cur.discovered.size) return changed;

  // 先为已有 convId 但缺 logPath 的代理从 cur.discovered 回填 logPath
  for (const rec of agents.values()) {
    if (rec && rec.convId) registerBrainParent(rec.convId, sessionId);
    if (rec && rec.status === "running" && rec.convId && !rec.logPath) {
      const info = cur.discovered.get(String(rec.convId).toLowerCase());
      if (info?.logPath) {
        try {
          if (fs.statSync(info.logPath).isFile()) {
            rec.logPath = info.logPath;
            const bi = bgTasks?.get(rec.id);
            if (bi && !bi.logPath) bi.logPath = info.logPath;
            changed = true;
          }
        } catch {}
      }
    }
  }

  const boundConvs = new Set([...agents.values()].map((r) => (r?.convId ? String(r.convId).toLowerCase() : "")).filter(Boolean));
  const readChildHeader = (lp) => {
    let fd = null;
    try {
      const st = fs.statSync(lp);
      if (!st.isFile() || st.size <= 0) return null;
      const len = Math.min(st.size, 32768);
      fd = fs.openSync(lp, "r");
      const buf = Buffer.allocUnsafe(len);
      const n = fs.readSync(fd, buf, 0, len, 0);
      const head = buf.subarray(0, n).toString("utf8");
      const firstLine = head.split(/\r?\n/).find((x) => x.trim());
      if (!firstLine) return null;
      let content = firstLine;
      let hdrTs = 0;
      try {
        const j = JSON.parse(firstLine);
        if (typeof j?.content === "string") content = j.content;
        hdrTs = Date.parse(j?.created_at || j?.timestamp || "") || 0;
      } catch {}
      const mSender = /\bsender=([0-9a-f-]{8,})\b/i.exec(content);
      const mContent = /\bcontent=([\s\S]+)$/.exec(content);
      const promptRaw = mContent ? mContent[1].replace(/\s*<\/SYSTEM_MESSAGE>\s*$/i, "").trim() : "";
      return {
        sender: mSender ? mSender[1].toLowerCase() : "",
        prompt: promptRaw,
        createdAt: hdrTs || st.birthtimeMs || 0,
      };
    } catch {
      return null;
    } finally {
      if (fd !== null) try { fs.closeSync(fd); } catch {}
    }
  };
  const wantParent = String(sessionId).toLowerCase();
  const candidates = [];
  for (const [cl, info] of cur.discovered) {
    if (boundConvs.has(cl)) continue;
    const lp = info.logPath || (UUID_EXACT_RE.test(info.convId)
      ? path.join(brainDir, info.convId, ".system_generated", "logs", "transcript.jsonl")
      : null);
    if (!lp) continue;
    const hdr = readChildHeader(lp);
    if (!hdr || hdr.sender !== wantParent) continue;
    registerBrainParent(info.convId, sessionId);
    candidates.push({ ...info, logPath: lp, prompt: hdr.prompt, createdAt: info.createdAt || hdr.createdAt || 0 });
  }
  if (!candidates.length) return changed;
  const bindRec = (rec, cand) => {
    rec.convId = cand.convId;
    rec.logPath = cand.logPath;
    byConv?.set(cand.convId, rec.id);
    registerBrainParent(cand.convId, sessionId);
    boundConvs.add(cand.convId.toLowerCase());
    const bgItem = bgTasks?.get(rec.id);
    if (bgItem && !bgItem.logPath) bgItem.logPath = cand.logPath;
    changed = true;
  };
  // 时间防劫持守卫：候选子代理创建时间若明显早于 rec.startedAt（超过 30s），说明是历史轮次遗留的子代理，严禁绑给当前新派子代理
  const timeCompatible = (rec, cand) => !(rec?.startedAt > 0 && cand?.createdAt > 0 && cand.createdAt < rec.startedAt - 30000);
  const remainingAgents = () => [...agents.values()]
    .filter((r) => r && r.status === "running" && !r.convId)
    .sort((a, b) => (a.startedAt || 0) - (b.startedAt || 0));
  const remainingCands = [...candidates].sort((a, b) => a.order - b.order);
  const usedCands = new Set();
  const normP = (s) => String(s || "").replace(/\s+/g, " ").trim().slice(0, 512);
  for (const cand of remainingCands) {
    const cp = normP(cand.prompt);
    if (!cp) continue;
    const hits = remainingAgents().filter((r) => {
      if (!timeCompatible(r, cand)) return false;
      const rp = normP(r.prompt);
      return rp && (cp === rp || cp.startsWith(rp) || rp.startsWith(cp));
    });
    if (hits.length === 1) {
      bindRec(hits[0], cand);
      usedCands.add(cand.convId.toLowerCase());
    }
  }
  for (const cand of remainingCands) {
    if (usedCands.has(cand.convId.toLowerCase()) || !cand.role) continue;
    const hits = remainingAgents().filter((r) => timeCompatible(r, cand) && r.name === cand.role);
    if (hits.length === 1) {
      bindRec(hits[0], cand);
      usedCands.add(cand.convId.toLowerCase());
    }
  }
  const leftAgents = remainingAgents();
  const minStart = leftAgents.reduce((m, r) => (r.startedAt > 0 ? Math.min(m, r.startedAt) : m), Infinity);
  const leftCands = remainingCands.filter((c) => !usedCands.has(c.convId.toLowerCase()) && (minStart === Infinity || !c.createdAt || c.createdAt >= minStart - 30000));
  if (leftAgents.length > 0 && leftAgents.length === leftCands.length) {
    for (let i = 0; i < leftAgents.length; i++) {
      if (timeCompatible(leftAgents[i], leftCands[i])) bindRec(leftAgents[i], leftCands[i]);
    }
  }
  return changed;
}

/** 统一 stat 后台任务日志与子代理 transcript.jsonl，分离「可观测活性」与「不可观测未绑定」（供活跃轮与常驻池复用） */
export function statBgTaskLogs({ bgTasks, acpAgents, activeSessionId, brainDir, now = Date.now(), onObserved = null }) {
  let changed = false;
  let forceSync = false;
  let progressed = false;
  if (activeSessionId && acpAgents) {
    for (const rec of acpAgents.values()) {
      if (rec?.convId) registerBrainParent(rec.convId, activeSessionId);
    }
  }
  if (!bgTasks || !bgTasks.size) return { changed, forceSync, progressed };
  const statIfFile = (p) => {
    if (!p) return null;
    try { const st = fs.statSync(p); return st.isFile() ? st : null; } catch { return null; }
  };
  for (const item of bgTasks.values()) {
    if (!item) continue;
    let lp = item.logPath || null;
    let st = statIfFile(lp);
    if (!st && (item.type === "shell" || item.type === "daemon" || item.type === "workflow")) {
      const refId = String(item.taskId || item.id || "").split("/").pop();
      if (/^task-\d+$/.test(refId) && brainDir && activeSessionId) {
        const candLp = path.join(brainDir, String(activeSessionId), ".system_generated", "tasks", `${refId}.log`);
        const candSt = statIfFile(candLp);
        if (candSt) { lp = candLp; st = candSt; }
      }
    }
    if (!st && (item.type === "agent" || item.type === "workflow")) {
      const rec = acpAgents?.get(item.id);
      if (rec?.status === "running") {
        const candLp = rec.logPath || (rec.convId && UUID_EXACT_RE.test(rec.convId) && brainDir
          ? path.join(brainDir, rec.convId, ".system_generated", "logs", "transcript.jsonl")
          : null);
        const candSt = statIfFile(candLp);
        if (candSt) { lp = candLp; st = candSt; }
      }
    }
    if (!lp || !st) continue;
    const wasObservable = !!item.observable;
    const prevBytes = item.bytes;
    const prevActive = Number(item.lastActiveAt) || 0;
    item.logPath = lp;
    item.observable = true;
    const grew = st.size > (Number(prevBytes) || 0) || st.mtimeMs > prevActive + 500;
    const realProgress = prevBytes != null ? grew : (st.size > 0 && now - st.mtimeMs < 15000);
    if (grew || !wasObservable) {
      if (!wasObservable || Math.abs(st.size - (Number(prevBytes) || 0)) >= 4096 || prevBytes == null) forceSync = true;
      item.bytes = st.size;
      item.lastActiveAt = Math.max(prevActive, Math.floor(st.mtimeMs));
      changed = true;
      if (realProgress) progressed = true;
    }
    onObserved?.(item, lp, st, grew);
  }
  return { changed, forceSync, progressed };
}

