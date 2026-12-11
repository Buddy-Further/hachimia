// ─────────────────────────────────────────────────────────────────────
//  acp-events.mjs —— ACP 工具分类、事件流翻译、副作用追踪与权限映射
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, log, tz } from "./config.mjs";
import { acpAgentSpawn, acpAgentDone, acpAgentMsg, acpAgentMsgOk, acpAgentResume } from "./agents.mjs";
import { TOOL_OUT_MAX, UUID_EXACT_RE, fileUriToLocalPath, firstLineOf, readTaskLogTail } from "./acp-proc.mjs";

/** 从 ACP content / rawOutput / diff 块提取可读文本 */
export function acpTextOf(content, depth = 0) {
  if (content == null || depth > 6) return "";
  if (typeof content === "string") return content;
  if (typeof content === "number" || typeof content === "boolean") return String(content);
  if (Array.isArray(content)) return content.map((x) => acpTextOf(x, depth + 1)).filter(Boolean).join("\n");
  if (typeof content === "object") {
    if (content.type === "diff") {
      const head = content.path ? `--- ${content.path}\n` : "";
      const oldS = typeof content.oldText === "string" ? content.oldText : "";
      const newS = typeof content.newText === "string" ? content.newText : "";
      const parts = [];
      if (oldS) parts.push(oldS.split("\n").slice(0, 40).map((l) => "- " + l).join("\n"));
      if (newS) parts.push(newS.split("\n").slice(0, 40).map((l) => "+ " + l).join("\n"));
      return head + parts.join("\n");
    }
    if (content.type === "terminal" && content.terminalId) {
      return `[terminal ${content.terminalId}]`;
    }
    if (typeof content.text === "string") return content.text;
    if (content.content !== undefined) return acpTextOf(content.content, depth + 1);
    if (typeof content.output === "string") return content.output;
    if (typeof content.stdout === "string" || typeof content.stderr === "string") {
      return [content.stdout, content.stderr].filter(Boolean).join("\n");
    }
    if (typeof content.message === "string") return content.message;
    if (typeof content.result === "string") return content.result;
    // 兜底结构化对象（如 rawOutput 是纯 JSON）
    try {
      const s = JSON.stringify(content, null, 2);
      if (s && s !== "{}") return s.length > 8000 ? s.slice(0, 8000) + "\n…" : s;
    } catch {}
  }
  return "";
}

const TOOL_MEM_OUT_MAX = 256 << 10; // 工具单条内存缓冲封顶 256 KB，防无限增长（P1-11）
const MERGE_OVERLAP_MAX = 4096;     // 重叠扫描最大 4 KB，杜绝 O(N²) 卡死事件循环（P1-11）

/** 合并工具输出：兼容增量追加与全量覆盖两种更新方式。
 *  重叠增量（next 的前缀与 prev 的后缀重叠，如 abc + bcd）只补新尾巴，不拼重复（MIG-20 + P1-11）。 */
export function mergeToolOutput(prev, next) {
  if (!next) return prev || "";
  if (!prev) return next.length > TOOL_MEM_OUT_MAX ? next.slice(-TOOL_MEM_OUT_MAX) : next;
  if (next === prev || prev.endsWith(next)) return prev;
  if (next.startsWith(prev)) return next.length > TOOL_MEM_OUT_MAX ? next.slice(-TOOL_MEM_OUT_MAX) : next;
  let merged = null;
  const max = Math.min(prev.length, next.length, MERGE_OVERLAP_MAX);
  for (let n = max; n > 0; n--) {
    if (prev.endsWith(next.slice(0, n))) { merged = prev + next.slice(n); break; }
  }
  if (merged == null) merged = prev + (prev.endsWith("\n") ? "" : "\n") + next;
  return merged.length > TOOL_MEM_OUT_MAX ? merged.slice(-TOOL_MEM_OUT_MAX) : merged;
}

/** 权限选项按 kind/optionId 精确匹配（MIG-21 + C-02）：
 *  disallow/reject/deny 永不被当允许项；
 *  always=true 优先 allow_always/allow_session；always=false 优先 allow_once/allow，
 *  若选项中仅有 allow_always/allow_session（或明确 allow 类且非 reject/disallow）则兜底返回，避免权限卡失配。 */
const acpOptKind = (o) => String(o?.kind || o?.optionId || "").trim().toLowerCase();
const isAcpAllowOpt = (o) => /^(allow_once|allow)$/.test(acpOptKind(o));
export const isAcpAllowAlwaysOpt = (o) => /^(allow_always|allow_session)$/.test(acpOptKind(o));
export const isAcpRejectOpt = (o) => /^(reject_once|reject_always|reject|deny|deny_once|deny_always|disallow|disallow_once|disallow_always)$/.test(acpOptKind(o));
const isAcpDenyishOpt = (o) => isAcpRejectOpt(o) || /(?:^|[^a-z])(?:reject|deny|disallow)(?:$|[^a-z])/.test(acpOptKind(o));
const isAcpAllowishOpt = (o) => !isAcpDenyishOpt(o) && /(?:^|[_-])allow(?:$|[_-])/.test(acpOptKind(o));
export function pickAcpAllowOption(options, always = false, { allowAlwaysFallback = true } = {}) {
  const list = Array.isArray(options) ? options : [];
  if (always) {
    const hitAlways = list.find(isAcpAllowAlwaysOpt);
    if (hitAlways) return hitAlways;
  }
  const allow = list.find(isAcpAllowOpt);
  if (allow) return allow;
  if (always || allowAlwaysFallback) {
    const fallbackAlways = list.find(isAcpAllowAlwaysOpt);
    if (fallbackAlways) return fallbackAlways;
  }
  const allowish = list.find((o) => isAcpAllowishOpt(o) && (always || allowAlwaysFallback || !isAcpAllowAlwaysOpt(o)));
  if (allowish) return allowish;
  const first = list[0];
  if (!first || isAcpDenyishOpt(first)) return undefined;
  if (!always && !allowAlwaysFallback && isAcpAllowAlwaysOpt(first)) return undefined;
  return first;
}


/** 预判空闲期到来的 session/update 是否会产生实质内容（防取消后的迟到旧工具帧或空文本触发 0 字幻影 idleBurst） */
export function shouldOpenIdleBurst(kind, upd, entry, idleWakeKinds) {
  if (!idleWakeKinds?.has(kind)) return false;
  if (kind === "tool_call" || kind === "tool_call_update") {
    const tid = String(upd?.toolCallId || upd?.id || "");
    if (!tid) return false;
    if (entry?.knownToolIds?.has(tid)) return false;
    return true;
  }
  if (kind === "agent_message" || kind === "agent_message_chunk" || kind === "text_delta"
    || kind === "agent_thought" || kind === "agent_thought_chunk" || kind === "thinking_delta") {
    const mid = upd?.messageId ? String(upd.messageId) : "";
    if (mid && entry?.replayMessageIds?.has(mid)) return false;
    const txt = acpTextOf(upd?.content ?? upd?.summary ?? upd?.text);
    return txt.length > 0;
  }
  return true;
}

/** 将 ACP 模式名映射为前端识别的权限模式 */
export function mapAcpModeToUi(mode) {
  const m = String(mode || "").trim();
  if (!m) return "";
  if (/bypass|yolo|auto_approve|always/i.test(m)) return "bypassPermissions";
  if (/accept[-_ ]?edit|auto[-_ ]?edit/i.test(m)) return "acceptEdits";
  if (/plan/i.test(m)) return "plan";
  if (/auto/i.test(m)) return "auto";
  if (/default|ask|review/i.test(m)) return "default";
  return m;
}


export function mapUiModeToAcp(permMode, availableModes) {
  const ids = Array.isArray(availableModes) ? availableModes.map((m) => String(m?.id || m?.value || "")).filter(Boolean) : [];
  const pick = (...candidates) => {
    if (!ids.length) return candidates[0];
    for (const c of candidates) if (ids.includes(c)) return c;
    return "";
  };
  switch (permMode) {
    case "bypassPermissions":
      // agy acp 1.5.13 声明的模式是 default / accept-edits / plan：没有服务端 bypassPermissions 时
      // 优先切到 accept-edits 减少写文件往返，其余命令权限由 onRequest 自动放行
      return pick("bypassPermissions", "yolo", "auto_approve", "accept-edits", "acceptEdits", "default");
    case "acceptEdits":
      return pick("accept-edits", "acceptEdits", "default");
    case "plan":
      return pick("plan", "default");
    case "auto":
      return pick("auto", "accept-edits", "acceptEdits", "default");
    default:
      return pick("default");
  }
}


/** 解析 ACP 用量对象（兼容 usage_update 单步快照与 session/prompt 整轮累计 usage） */
export function extractAcpUsage(u, prev = null, { isTurnTotal = false, ignoreWindow = false } = {}) {
  if (!u || typeof u !== "object") return prev;
  const inp = Number(u.inputTokens ?? u.promptTokens ?? u.input_tokens ?? 0) || 0;
  const cached = Number(u.cachedReadTokens ?? u.cacheReadTokens ?? u.cache_read_input_tokens ?? 0) || 0;
  const out = Number(u.outputTokens ?? u.completionTokens ?? u.output_tokens ?? 0) || 0;
  const total = Number(u.totalTokens ?? u.total_tokens ?? 0) || 0;
  const hasUsed = u.used !== undefined || u.contextTokens !== undefined || u.context_tokens !== undefined;
  const used = hasUsed ? (Number(u.used ?? u.contextTokens ?? u.context_tokens ?? 0) || 0) : -1;
  const win = ignoreWindow ? 0 : (Number(u.size ?? u.contextWindow ?? u.context_window ?? 0) || 0);
  const prevWin = ignoreWindow ? 0 : (Number(prev?.context_window || 0) || 0);
  const nextWin = win > 0 ? win : prevWin;

  // promptRes.usage 是整轮所有工具调用的累加和，绝不能覆盖 usage_update 报出的单步真实上下文占用
  let ctx = prev?.context_tokens || 0;
  if (used > 0) {
    ctx = used;
  } else if (!hasUsed && !isTurnTotal && inp + cached > 0) {
    ctx = inp + cached;
  } else if (!hasUsed && !isTurnTotal && total > out) {
    ctx = total - out;
  }
  // C16：全程无 usage_update 时，整轮累计值（inputTokens/totalTokens）只是“这一轮一共用了多少”，
  // 不是“当前上下文占了多少”——不得把它冒充成单步 context_tokens。没有单步依据时就留空，
  // 由调用方按“未知”处理，而不是拿累计值去画上下文条、比自动压缩线。

  if (ctx <= 0 && out <= 0 && inp <= 0 && nextWin <= 0) return prev;
  return {
    input_tokens: inp || prev?.input_tokens || 0,
    ...(cached > 0 ? { cache_read_input_tokens: cached } : (prev?.cache_read_input_tokens ? { cache_read_input_tokens: prev.cache_read_input_tokens } : {})),
    output_tokens: out || prev?.output_tokens || 0,
    ...(ctx > 0 ? { context_tokens: ctx } : {}),
    ...(nextWin > 0 ? { context_window: nextWin } : {}),
  };
}


/** 识别 agy 原生工具规范名：真实 agy acp 的 tool_call.title 常带 "Run " 前缀（如 "Run invoke_subagent"），
 *  且 run_command 的 title 直接是命令行原文；先剥 "run " 前缀，再按 rawInput 字段兜底识别。 */
export function classifyAcpTool(rawName, input, output = "") {
  const norm = String(rawName || "").trim().toLowerCase().replace(/^run\s+/, "");
  const mKnown = /^(invoke_subagent|run_workflow|send_message|manage_subagents|run_command|manage_task|schedule)(?:\s+|$)/.exec(norm);
  if (mKnown) {
    return mKnown[1];
  }
  const inp = input && typeof input === "object" ? input : {};
  if (typeof inp.TypeName === "string" && typeof inp.Prompt === "string") return "invoke_subagent";
  if (typeof inp.Script === "string" || typeof inp.ScriptPath === "string") return "run_workflow";
  if (typeof inp.Recipient === "string" && typeof inp.Message === "string") return "send_message";
  if (typeof inp.Action === "string" && Array.isArray(inp.ConversationIds)) return "manage_subagents";
  if (typeof inp.TaskId === "string" && typeof inp.Action === "string") return "manage_task";
  if (typeof inp.Action === "string" && /^(status|send_input)$/i.test(inp.Action)) return "manage_task";
  const out = String(output || "");
  if (/^No background tasks are currently running\./m.test(out)) return "manage_task";
  if (typeof inp.Action === "string") {
    const la = inp.Action.toLowerCase();
    if (la === "kill_all") return "manage_subagents";
    if (la === "list") {
      if (/\bTaskId\b|\btask-\d+\b/i.test(out)) return "manage_task";
      if (/no active (?:direct )?subagents?|conversationId/i.test(out)) return "manage_subagents";
      return "";
    }
    if (la === "kill") return "manage_subagents";
  }
  if (typeof inp.CommandLine === "string") return "run_command";
  if (typeof inp.CronExpression === "string" || typeof inp.DurationSeconds === "number") return "schedule";
  if (/^Tool is running (?:as a background task|in the background)\b/m.test(out)) return "run_command";
  return "";
}

/** 将 ACP tool_call / tool_call_update 的 title/name/kind/rawInput 归一为简短工具名：
 *  agy acp 常把完整命令行或 "Run <tool>" 放进 upd.title，保留简短阶段标题，其余归一为规范工具名。 */
export function resolveAcpToolName(upd, input) {
  const inp = input && typeof input === "object" ? input : {};
  const rawName = String(upd?.name || "").trim();
  if (rawName && !/[\r\n]/.test(rawName) && rawName !== inp.CommandLine && rawName !== inp.command) {
    return rawName;
  }
  const title = String(upd?.title || "").trim();
  const kind = String(upd?.kind || "").trim();
  const classified = classifyAcpTool(title, inp);
  if (classified) {
    const lower = title.toLowerCase();
    if (title && !/[\r\n]/.test(title) && title.length <= 48
      && (lower === classified || (lower.startsWith(classified) && /^\s+\([^)]+\)$/.test(title.slice(classified.length))))) {
      return title;
    }
    return classified;
  }
  const runTitle = /^run\s+([A-Za-z0-9_.:-]+)$/i.exec(title);
  if (runTitle) return runTitle[1];
  const fileTarget = typeof inp.Path === "string" && inp.Path.trim() ? inp.Path.trim()
    : (typeof inp.TargetFile === "string" && inp.TargetFile.trim() ? inp.TargetFile.trim()
      : (typeof inp.file_path === "string" && inp.file_path.trim() ? inp.file_path.trim() : ""));
  if (fileTarget) {
    if ((Array.isArray(inp.ReplacementChunks) && inp.ReplacementChunks.length) || (Array.isArray(inp.edits) && inp.edits.length)) return "multi_replace_file_content";
    if (Array.isArray(inp.Edits) && inp.Edits.length) return "edit_file";
    if (Array.isArray(inp.ReplacementChunks) || Array.isArray(inp.edits)) return "multi_replace_file_content";
    if (Array.isArray(inp.Edits)) return "edit_file";
    if (inp.Target !== undefined || inp.Replacement !== undefined || inp.TargetContent !== undefined || inp.ReplacementContent !== undefined || inp.old_string !== undefined || inp.new_string !== undefined) return "edit_file";
    if (inp.Content !== undefined || inp.CodeContent !== undefined || inp.content !== undefined || inp.Overwrite !== undefined) return "write_file";
    const lk = kind.toLowerCase();
    if (lk === "write") return "write_file";
    if (lk === "edit") return "edit_file";
    if (lk === "read" || /^read\b/i.test(title) || !title || /[\r\n]/.test(title) || title.length > 40) return "read_file";
  }
  if (typeof inp.query === "string" && !inp.url && (!title || /\s/.test(title) || title.length > 40)) return "search_web";
  if (Array.isArray(inp.questions) && (!title || /\s/.test(title) || title.length > 40)) return "ask_question";
  if (Array.isArray(inp.steps) && (!title || /\s/.test(title) || title.length > 40)) return "update_steps";
  if (title && !/[\r\n]/.test(title) && title.length <= 40 && title !== inp.CommandLine && title !== inp.command) {
    if (!/\s/.test(title) || /^[a-z0-9_.-]+(?:\s+\([^)]+\))$/i.test(title)) return title;
  }
  if (typeof inp.CommandLine === "string") return "run_command";
  if (typeof inp.command === "string") return "Bash";
  if (Array.isArray(inp.Edits)) return "edit_file";
  if (kind) {
    const k = kind.toLowerCase();
    if (k === "execute") return "run_command";
    if (k === "read") return "read_file";
    if (k === "edit") return "edit_file";
    return kind;
  }
  return title || "Tool";
}

export function ensureTurnSegments(state) {
  if (!state) return [];
  if (!Array.isArray(state.segments)) state.segments = [];
  return state.segments;
}

function pushThinkingSegment(state, text) {
  if (!state || !text) return;
  const segs = ensureTurnSegments(state);
  const last = segs[segs.length - 1];
  if (last && last.type === "thinking") last.thinking += text;
  else segs.push({ type: "thinking", thinking: text });
}

function pushTextSegment(state, text) {
  if (!state || !text) return;
  const segs = ensureTurnSegments(state);
  const last = segs[segs.length - 1];
  if (last && last.type === "text") last.text += text;
  else segs.push({ type: "text", text });
}

function findToolSegment(state, id) {
  if (!state || !Array.isArray(state.segments)) return null;
  for (let i = state.segments.length - 1; i >= 0; i--) {
    const s = state.segments[i];
    if (s && s.type === "tool_use" && s.id === id) return s;
  }
  return null;
}

function pushToolSegment(state, rec) {
  if (!state || !rec) return;
  const segs = ensureTurnSegments(state);
  segs.push({
    type: "tool_use",
    id: rec.id,
    name: rec.name,
    input: rec.input && typeof rec.input === "object" ? { ...rec.input } : {},
    status: rec.status || "pending",
    result: null,
    _startedAt: rec.startedAt || Date.now(),
  });
}

function patchToolSegmentMeta(state, rec) {
  if (!state || !rec) return;
  const seg = findToolSegment(state, rec.id);
  if (!seg) return;
  seg.name = rec.name;
  seg.input = rec.input && typeof rec.input === "object" ? { ...rec.input } : {};
  if (rec.status) seg.status = rec.status;
}

function patchToolSegmentResult(state, tool) {
  if (!state || !tool) return;
  const seg = findToolSegment(state, tool.id);
  if (!seg) return;
  const isCancelled = !!tool.cancelled;
  const isErr = !isCancelled && !!tool.isError;
  seg.status = isCancelled ? "cancelled" : isErr ? "error" : "done";
  if (seg._startedAt) seg._elapsedMs = Math.max(0, Date.now() - seg._startedAt);
  seg.result = {
    text: String(tool.output || "").slice(0, TOOL_OUT_MAX),
    is_error: isErr,
    ...(isCancelled ? { cancelled: true } : {}),
  };
}

export function appendAgMarkSegment(state, ev) {
  if (!state || !state.promptSent || !ev || ev.type !== "ag" || ev.k !== "done") return;
  if (ev.by && ev.by !== "main") return;
  const name = String(ev.name || ev.id || "agent");
  const status = (ev.status === "failed" || ev.status === "error") ? "error" : (ev.status === "stopped" ? "stopped" : "done");
  const label = status === "error" ? "失败" : status === "stopped" ? "已停止" : "完成";
  const text = String(ev.text || `← ${name} ${label}`);
  const segs = ensureTurnSegments(state);
  segs.push({ type: "ag_mark", name, status, text });
}

/** 识别 agy 原生子代理 / 后台任务工具调用并同步发射 `ag` 联络卡与后台任务事件 */
function trackAcpToolSideEffects(phase, tool, state, emit) {
  if (!tool || !state) return;
  const rawName = String(tool.name || "");
  const inp = tool.input && typeof tool.input === "object" ? tool.input : {};
  const kind = classifyAcpTool(rawName, inp, tool.output);
  if (!kind) return;
  const agents = (state.acpAgents ||= new Map());        // toolId -> { id, convId, name }
  const byConv = (state.acpAgentsByConv ||= new Map());  // convId -> toolId
  // F-1：子代理结束记入联络簿（agents.mjs，与 CLI 的 agentBook 同格式），无 cwd/会话号时跳过；返回 report.md 路径供实时 ag 事件携带 file
  const bookDone = (toolId, status, why, report) => {
    if (!state.cwd || !state.sessionId) return null;
    try { return acpAgentDone(state.cwd, state.sessionId, { id: toolId, dir: state.acpAgentDirs?.get(toolId) || null, name: agents.get(toolId)?.name || "agent", status, why, report }); } catch { return null; }
  };

  const isSubagentCall = kind === "invoke_subagent" || kind === "run_workflow";
  if (isSubagentCall) {
    if (phase === "start") {
      const label = String(inp.Role || inp.TypeName || inp.Description || rawName).trim().slice(0, 60) || "subagent";
      const bgType = kind === "run_workflow" ? "workflow" : "agent";
      const nowAt = Date.now();
      agents.set(tool.id, {
        id: tool.id,
        convId: null,
        logPath: null,
        kind: bgType,
        name: label,
        by: "main",
        prompt: String(inp.Prompt || inp.Description || ""),
        status: "running",
        startedAt: nowAt,
      });
      let briefFile = null;
      if (state.cwd && state.sessionId && !state.acpAgentDirs?.has(tool.id)) {
        const d = acpAgentSpawn(state.cwd, state.sessionId, { id: tool.id, name: label, prompt: String(inp.Prompt || inp.Description || "") });
        if (d) {
          (state.acpAgentDirs ||= new Map()).set(tool.id, d);
          briefFile = path.join(d, "brief.md");
        }
      } else if (state.acpAgentDirs?.has(tool.id)) {
        briefFile = path.join(state.acpAgentDirs.get(tool.id), "brief.md");
      }
      emit({ type: "ag", k: "spawn", id: tool.id, tool: tool.id, name: label, parent: null, depth: 1, bg: true, ...(briefFile ? { file: briefFile } : {}), by: "main", at: nowAt });
      state.onBgAdd?.({ id: tool.id, type: bgType, desc: label, toolId: tool.id, startedAt: nowAt, observable: false, lastActiveAt: 0 });
    } else if (phase === "done") {
      const rec = agents.get(tool.id);
      const out = String(tool.output || "");
      const selfSidLower = String(state.sessionId || "").toLowerCase();
      if (kind === "run_workflow") {
        // run_workflow 走 TaskId / Task logs 协议，严禁用裸 UUID 兜底避免误捕 parentSessionId（P0-8）
        const mWfTask = /(?:TaskId|task[_\s-]?id)["':=\s]+([A-Za-z0-9._/-]*task-\d+)/i.exec(out);
        const mWfLog = /Task logs are available at:\s*(file:\/\/\S+|\/\S+)/i.exec(out);
        if (mWfTask) {
          tool.bgTaskId = mWfTask[1];
          state.onTaskRetire?.(mWfTask[1]);
          if (rec) rec.taskId = mWfTask[1];
        }
        if (mWfLog) {
          const lp = fileUriToLocalPath(mWfLog[1]);
          if (lp) {
            tool.logPath = lp;
            state.onTaskRetire?.(lp);
            if (rec) rec.logPath = lp;
          }
        }
        const mWfConv = /conversationId["':=\s]+([a-f0-9-]{8,})/i.exec(out);
        if (rec && mWfConv && mWfConv[1].toLowerCase() !== selfSidLower) {
          rec.convId = mWfConv[1];
          byConv.set(rec.convId, rec.id);
        }
      } else {
        const mConv = /conversationId["':=\s]+([a-f0-9-]{8,})/i.exec(out) || /\b([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\b/i.exec(out);
        if (rec && mConv && mConv[1].toLowerCase() !== selfSidLower) {
          rec.convId = mConv[1];
          byConv.set(rec.convId, rec.id);
        }
        const mLog = /"(?:logAbsoluteUri|transcript)"\s*:\s*"([^"]+)"|(?:logAbsoluteUri|transcript)[=:\s]+(file:\/\/[^\s"',}\]]+|\/[^\s"',}\]]+)/i.exec(out);
        if (rec && mLog) {
          const lp = fileUriToLocalPath(mLog[1] || mLog[2]);
          if (lp) rec.logPath = lp;
        }
      }
      // 真实 agy acp 的 invoke_subagent 始终后台启动，且 tool_result.content 常为空串 "" 或仅含 conversationId/logAbsoluteUri 的 JSON；
      // 只有明确返回了非空正文结论（不含 background/running/async/conversationId/logAbsoluteUri/task id）才按前台完成结算（兼容 F-1）。
      const trimmedOut = out.trim();
      const isBgLaunch = !trimmedOut || /background|running|async|conversationId|logAbsoluteUri|TaskId|task-\d+/i.test(trimmedOut);
      if (tool.cancelled) {
        if (rec) rec.status = "stopped";
        const rf = bookDone(tool.id, "stopped", "已中断", "");
        const agEv = { type: "ag", k: "done", id: tool.id, name: rec?.name || "agent", by: rec?.by || "main", status: "stopped", why: "已中断", ...(rf ? { file: rf } : {}), at: Date.now() };
        appendAgMarkSegment(state, agEv);
        emit(agEv);
        state.onBgRemove?.(tool.id, "stopped", rec?.convId ? [rec.convId] : null);
      } else if (tool.isError) {
        if (rec) rec.status = "failed";
        const why = firstLineOf(out);
        const rf = bookDone(tool.id, "failed", why, out);
        const agEv = { type: "ag", k: "done", id: tool.id, name: rec?.name || "agent", by: rec?.by || "main", status: "failed", why, ...(rf ? { file: rf } : {}), at: Date.now() };
        appendAgMarkSegment(state, agEv);
        emit(agEv);
        state.onBgRemove?.(tool.id, "failed", rec?.convId ? [rec.convId] : null);
      } else if (!isBgLaunch) {
        if (rec) rec.status = "done";
        const why = firstLineOf(out);
        const rf = bookDone(tool.id, "done", why, out);
        const agEv = { type: "ag", k: "done", id: tool.id, name: rec?.name || "agent", by: rec?.by || "main", status: "done", why, ...(rf ? { file: rf } : {}), at: Date.now() };
        appendAgMarkSegment(state, agEv);
        emit(agEv);
        state.onBgRemove?.(tool.id, "completed", rec?.convId ? [rec.convId] : null);
      } else {
        tool.isBgLaunch = true;
        if (rec && (rec.logPath || rec.taskId)) {
          let lpExists = false;
          if (rec.logPath) { try { lpExists = fs.statSync(rec.logPath).isFile(); } catch {} }
          state.onBgAdd?.({
            id: tool.id,
            type: rec.kind,
            desc: rec.name,
            toolId: tool.id,
            ...(rec.taskId ? { taskId: rec.taskId } : {}),
            ...(rec.logPath ? { logPath: rec.logPath } : {}),
            observable: lpExists,
            lastActiveAt: lpExists ? Date.now() : 0,
          });
        }
      }
    }
    return;
  }

  if (kind === "send_message") {
    const rawTo = String(inp.Recipient || "").trim();
    const byConvHit = byConv.get(rawTo) || [...byConv.entries()].find(([k]) => k.toLowerCase() === rawTo.toLowerCase())?.[1];
    const to = byConvHit || rawTo || "subagent";
    const body = String(inp.Message || "");
    if (phase === "start") {
      // 先写联络簿拿长消息 file 路径，再随实时 ag:msg 一起推给前端（P1-7）
      let msgFile = null;
      if (state.cwd && state.sessionId) {
        try { msgFile = acpAgentMsg(state.cwd, state.sessionId, { mid: tool.id, from: "main", to, why: firstLineOf(body, 80), body }); } catch {}
      }
      emit({ type: "ag", k: "msg", mid: tool.id, from: "main", to, why: firstLineOf(body, 80), ...(msgFile ? { file: msgFile } : {}), at: Date.now() });
    } else if (phase === "done") {
      emit({ type: "ag", k: "msg_ok", mid: tool.id, ok: !tool.isError, err: tool.isError ? firstLineOf(tool.output) : null, at: Date.now() });
      if (state.cwd && state.sessionId) {
        try { acpAgentMsgOk(state.cwd, state.sessionId, { mid: tool.id, ok: !tool.isError, err: tool.isError ? firstLineOf(tool.output) : "" }); } catch {}
      }
      // 对称唤醒（C-09 + S-3/P2-5 + P0-5）：主代理给子代理继续派活成功时，清掉残留 reportedAgentConvs 与 _userMsgTail，
      // 记录此刻 transcript 基线（resumedAt/resumedSize/resumedMtimeMs）防空窗期误认上一轮尾帧，并写 k:"resume" 落盘。
      if (!tool.isError && !tool.cancelled) {
        const rec = agents.get(to) || [...agents.values()].find((r) => r?.convId && r.convId.toLowerCase() === rawTo.toLowerCase());
        const dropTargets = new Set([rawTo.toLowerCase(), rec?.convId ? String(rec.convId).toLowerCase() : ""].filter(Boolean));
        if (dropTargets.size) {
          if (state.reportedAgentConvs) {
            for (const c of [...state.reportedAgentConvs]) if (dropTargets.has(String(c).toLowerCase())) state.reportedAgentConvs.delete(c);
          }
          state._userMsgTail = "";
          state.clearEntryUserMsgTail?.();
        }
        if (rec) {
          const nowAt = Date.now();
          rec.resumedAt = nowAt;
          const lp = rec.logPath || (rec.convId && UUID_EXACT_RE.test(rec.convId)
            ? path.join(CFG.home, ".gemini", "antigravity-cli", "brain", rec.convId, ".system_generated", "logs", "transcript.jsonl")
            : null);
          if (lp) {
            try {
              const st = fs.statSync(lp);
              if (st.isFile()) { rec.resumedSize = st.size; rec.resumedMtimeMs = st.mtimeMs; }
            } catch {}
          }
          if (rec.status !== "running") {
            rec.status = "running";
            if (state.cwd && state.sessionId) {
              try { acpAgentResume(state.cwd, state.sessionId, { id: rec.id, at: nowAt }); } catch {}
            }
            emit({ type: "ag", k: "resume", id: rec.id, at: nowAt });
            state.onBgAdd?.({
              id: rec.id,
              type: rec.kind === "workflow" ? "workflow" : "agent",
              desc: rec.name,
              toolId: rec.id,
              startedAt: nowAt,
              ...(rec.logPath ? { logPath: rec.logPath } : {}),
            });
          }
        }
      }
    }
    return;
  }

  if (kind === "manage_subagents" && phase === "done" && !tool.isError && !tool.cancelled) {
    const act = String(inp.Action || "").toLowerCase();
    const dropReported = (cid) => {
      if (!cid || !state.reportedAgentConvs) return;
      const cl = String(cid).toLowerCase();
      for (const c of [...state.reportedAgentConvs]) if (String(c).toLowerCase() === cl) state.reportedAgentConvs.delete(c);
    };
    if (act === "kill_all") {
      for (const rec of agents.values()) {
        if (rec.kind === "workflow") continue; // manage_subagents 不管 run_workflow（P0-8）
        if (rec.status === "running") {
          rec.status = "stopped";
          dropReported(rec.convId);
          const rf = bookDone(rec.id, "stopped", "已终止", "");
          const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "agent", by: rec.by || "main", status: "stopped", why: "已终止", ...(rf ? { file: rf } : {}), at: Date.now() };
          appendAgMarkSegment(state, agEv);
          emit(agEv);
          state.onBgRemove?.(rec.id, "stopped", rec.convId ? [rec.convId] : null);
        }
      }
    } else if (act === "kill" && Array.isArray(inp.ConversationIds)) {
      for (const cid of inp.ConversationIds) {
        const scid = String(cid);
        const aid = byConv.get(scid) || [...byConv.entries()].find(([k]) => k.toLowerCase() === scid.toLowerCase())?.[1] || scid;
        const rec = agents.get(aid);
        if (rec && rec.kind === "workflow") continue;
        if (rec && rec.status === "running") {
          rec.status = "stopped";
          dropReported(rec.convId || scid);
          const rf = bookDone(rec.id, "stopped", "已终止", "");
          const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "agent", by: rec.by || "main", status: "stopped", why: "已终止", ...(rf ? { file: rf } : {}), at: Date.now() };
          appendAgMarkSegment(state, agEv);
          emit(agEv);
        }
        state.onBgRemove?.(aid, "stopped", [rec?.convId, scid].filter(Boolean));
      }
    } else if (act === "list") {
      // manage_subagents(Action: "list") 权威对账（C-09 + P0-8 + P1-10）
      const out = String(tool.output || "");
      if (!/\btruncated\b|已截断/i.test(out)) {
        let listed = null;
        if (/no active (?:direct )?subagents?/i.test(out)) {
          listed = [];
        } else {
          const lb = out.indexOf("["), rb = out.lastIndexOf("]");
          if (lb >= 0 && rb > lb) {
            try {
              const arr = JSON.parse(out.slice(lb, rb + 1));
              if (Array.isArray(arr)) listed = arr;
            } catch {}
          }
        }
        if (listed !== null) {
          const listedByConv = new Map();
          const listedItems = [];
          for (const x of listed) {
            if (!x || typeof x !== "object") continue;
            const cid = String(x.conversationId || x.id || "").trim();
            const lp = fileUriToLocalPath(x.transcript || x.logAbsoluteUri || x.logPath);
            const st = String(x.state || x.status || "").trim().toLowerCase();
            const role = String(x.role || x.name || "").trim();
            const entryObj = { convId: cid, logPath: lp, state: st, role };
            listedItems.push(entryObj);
            if (cid) listedByConv.set(cid.toLowerCase(), entryObj);
          }
          const boundConvs = new Set([...agents.values()].map((r) => r?.convId?.toLowerCase()).filter(Boolean));
          for (const rec of agents.values()) {
            if (!rec || rec.kind === "workflow") continue;
            if (rec.convId) {
              const hit = listedByConv.get(rec.convId.toLowerCase());
              if (hit?.logPath && !rec.logPath) rec.logPath = hit.logPath;
            } else if (rec.name) {
              const cands = listedItems.filter((it) => it.role === rec.name && it.convId && !boundConvs.has(it.convId.toLowerCase()));
              if (cands.length === 1) {
                rec.convId = cands[0].convId;
                byConv.set(rec.convId, rec.id);
                boundConvs.add(rec.convId.toLowerCase());
                if (cands[0].logPath && !rec.logPath) rec.logPath = cands[0].logPath;
              }
            }
          }
          const ACTIVE_STATES = new Set(["running", "pending", "in_progress", "waiting", "active"]);
          for (const rec of agents.values()) {
            if (!rec || rec.kind === "workflow" || rec.status !== "running") continue;
            const hit = rec.convId ? listedByConv.get(rec.convId.toLowerCase()) : null;
            const absentFromList = !hit && (Boolean(rec.convId) || listedItems.length === 0);
            const notRunning = !!(hit && hit.state && !ACTIVE_STATES.has(hit.state));
            if (!absentFromList && !notRunning) continue;
            let status = "done";
            if (hit?.state === "failed" || hit?.state === "error") status = "failed";
            else if (hit?.state === "stopped" || hit?.state === "killed" || hit?.state === "cancelled" || hit?.state === "canceled") status = "stopped";
            rec.status = status;
            dropReported(rec.convId);
            const why = status === "stopped" ? "已停止" : status === "failed" ? "执行失败" : "已完成";
            const rf = bookDone(rec.id, status, why, "");
            const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "agent", by: rec.by || "main", status, why, ...(rf ? { file: rf } : {}), at: Date.now() };
            appendAgMarkSegment(state, agEv);
            emit(agEv);
            state.onBgRemove?.(rec.id, status === "done" ? "completed" : status, rec.convId ? [rec.convId] : null);
          }
        }
      }
    }
    return;
  }

  if (kind === "run_command" && phase === "done") {
    const outDone = String(tool.output || "");
    const sepDone = /\r?\n(?:Command|Log) output:\r?\n/;
    const hdrDone = sepDone.test(outDone) ? outDone.split(sepDone)[0] : outDone.split(/\r?\n/, 6).join("\n");
    const exitedDone = /^Command (?:exited with code \d+|was terminated by signal)/m.test(hdrDone);
    if (tool.isError || tool.cancelled || exitedDone) {
      if (tool.logPath) state.onTaskRetire?.(tool.logPath);
      const mDoneId = /\b(?:TaskId|task[_\s-]?id)["':=\s]+([A-Za-z0-9._/-]*task-\d+)\b/i.exec(hdrDone);
      if (mDoneId) state.onTaskRetire?.(mDoneId[1]);
      const mDoneLog = /Task logs are available at:\s*(?:file:\/\/)?(\S*task-\d+\.log)\b/i.exec(hdrDone);
      if (mDoneLog) state.onTaskRetire?.(mDoneLog[1]);
      if (tool.bgTaskId) {
        const rmId = tool.bgTaskId;
        tool.bgTaskId = null;
        state.onTaskRetire?.(rmId);
        state.onBgRemove?.(rmId, tool.cancelled ? "stopped" : (tool.isError ? "failed" : "completed"));
      }
      return; // 严禁 fall-through 把已取消/已退出/报错的命令或 IsDaemon 重新挂回 bgTasks（P0-9）
    }
  }
  if (kind === "run_command" && (phase === "done" || phase === "update") && !tool.isError && !tool.cancelled) {
    const out = String(tool.output || "");
    // 只检视工具信封头（有 Command/Log output: 分隔符时取其前；无分隔符时仅取前 6 行信封头），
    // 防止同步退出或前台超时的命令输出正文里含 "background task" / "TaskId" 被误挂为幽灵后台任务。
    const sepRe = /\r?\n(?:Command|Log) output:\r?\n/;
    const header = sepRe.test(out) ? out.split(sepRe)[0] : out.split(/\r?\n/, 6).join("\n");
    const syncExited = /^Command (?:exited with code \d+|was terminated by signal)/m.test(header);
    const hasEnvHint = /^(?:Created At:|Tool is running|Command running|Task logs are available at:)/im.test(header);
    const bgMatch = (phase === "done" && !!inp.IsDaemon && !syncExited) || (!syncExited && (
      /^Tool is running (?:as a background task|in the background)\b/m.test(header)
      || /\bCommand running in (?:the )?background\b/i.test(header)
      || (hasEnvHint && /\b(?:TaskId|task[_\s-]?id)["':=\s]+[A-Za-z0-9._/-]*[A-Za-z0-9_/-]/i.test(header))
    ));
    if (bgMatch) {
      const mId = /\b(?:TaskId|task[_\s-]?id)["':=\s]+([A-Za-z0-9._/-]*[A-Za-z0-9_/-])/i.exec(header);
      let tid = mId ? mId[1] : (tool.bgTaskId || tool.id);
      // 若 pollActiveBg 已先按 "<sid>/task-N" 登记，而此处报短 "task-N"，复用原 fullId 杜绝双条目（P1-9）
      if (tool.bgTaskId && !tid.includes("/") && tool.bgTaskId.endsWith("/" + tid)) tid = tool.bgTaskId;
      const mLog = /Task logs are available at:\s*(file:\/\/\S+|\/\S+)/i.exec(header);
      const logPath = mLog ? fileUriToLocalPath(mLog[1]) : (tool.logPath || null);
      const titleCmd = String(tool.rawTitle || rawName || "").replace(/^run\s+/i, "").trim();
      const desc = firstLineOf(
        inp.toolSummary || inp.description || inp.CommandLine
        || (titleCmd && titleCmd.toLowerCase() !== "run_command" ? titleCmd : "")
        || "后台命令",
        80,
      );
      const nowAt = Date.now();
      tool.bgTaskId = tid;
      if (logPath) tool.logPath = logPath;
      if (!tool.done) tool.status = "background";
      let lpExists = false;
      if (logPath) { try { lpExists = fs.statSync(logPath).isFile(); } catch {} }
      state.onBgAdd?.({
        id: tid,
        type: inp.IsDaemon ? "daemon" : "shell",
        desc,
        toolId: tool.id,
        ...(logPath ? { logPath } : {}),
        observable: lpExists,
        startedAt: tool.startedAt || nowAt,
        lastActiveAt: lpExists ? nowAt : 0,
      });
    }
    return;
  }

  if (kind === "manage_task" && phase === "done" && !tool.isError && !tool.cancelled) {
    const act = String(inp.Action || "").toLowerCase();
    const out = String(tool.output || "");
    if (act === "kill" && inp.TaskId) {
      state.onBgRemove?.(String(inp.TaskId), "stopped");
    } else if (act === "status" && inp.TaskId) {
      const sepRe = /\r?\n(?:Command|Log) output:\r?\n/;
      const header = sepRe.test(out) ? out.split(sepRe)[0] : out.split(/\r?\n/, 8).join("\n");
      if (/\bStatus:\s*(?:DONE|COMPLETED|FAILED|ERROR|CANCELL?ED|KILLED|STOPPED)\b|\bTask\b[^\r\n]*\b(?:is not running|not found)\b/i.test(header)) {
        const st = /\bStatus:\s*(?:FAILED|ERROR)\b/i.test(header)
          ? "failed"
          : (/\bStatus:\s*(?:CANCELL?ED|KILLED|STOPPED)\b/i.test(header) ? "stopped" : "completed");
        state.onBgRemove?.(String(inp.TaskId), st);
      }
    } else if (act === "list") {
      if (/No background tasks are currently running/i.test(out)) state.onBgClearTasks?.();
      else if (/\bTaskId\b|\btask-\d+\b/i.test(out)) state.onBgReconcileTasks?.(out);
    }
    return;
  }

  if (kind === "schedule" && phase === "done" && !tool.isError && !tool.cancelled) {
    const out = String(tool.output || "");
    if (/\bWait cancell?ed\b|\balready finished\b/i.test(out)) return;
    // 加 \b 词边界并优先匹配 TaskId / task-\d+，拒绝抓到 "valid timer" 里的 "timer"（P1-4）
    const mTask = /\b(?:TaskId|task_id|timer_id|schedule_id)["':=\s]+([A-Za-z0-9._/-]*[A-Za-z0-9_/-])/i.exec(out)
      || /\b([0-9a-f-]{8,}\/task-\d+|task-\d+)\b/i.exec(out)
      || /\bid\s*[:=]\s*["']?([A-Za-z0-9._/-]*[A-Za-z0-9_/-])/i.exec(out);
    const badWords = /^(?:is|to|for|the|timer|cron|task|schedule|scheduled|in|on|at)$/i;
    const tid = mTask && !badWords.test(mTask[1]) ? mTask[1] : tool.id;
    const desc = String(inp.Prompt || inp.CronExpression || (inp.DurationSeconds ? `${inp.DurationSeconds}s 定时提醒` : "定时任务")).trim().slice(0, 80);
    const isCron = typeof inp.CronExpression === "string" && inp.CronExpression.trim().length > 0;
    if (isCron) {
      const finiteCron = Number(inp.MaxIterations) > 0;
      state.onBgAdd?.({ id: tid, type: "monitor", desc, ...(finiteCron ? { finiteCron: true } : {}) });
    } else {
      const durSec = Number(inp.DurationSeconds);
      const durMs = Number.isFinite(durSec) && durSec >= 0 ? durSec * 1000 : 60000;
      const timerCondition = typeof inp.TimerCondition === "string" && inp.TimerCondition.trim() ? inp.TimerCondition.trim() : "never";
      state.onBgAdd?.({
        id: tid,
        type: "monitor",
        desc,
        oneShot: true,
        expiresAt: Date.now() + durMs + 1500,
        timerCondition,
      });
    }
  }
}

/** 识别 agy 1.5.13 将取消步骤（CORTEX_STEP_STATUS_CANCELED=6）映射为 status="failed" 时的固定文面 */
export function isAcpCanceledToolOutput(text) {
  const s = String(text || "").trim();
  return /^(?:Tool execution was canceled\b|Command was terminated by signal or canceled\.)/m.test(s);
}

/** 后台命令被取消或终止时 agy 常只回一行状态而省去 task-<N>.log 里的真实输出：补齐尾部日志避免整段输出丢失 */
function attachBgTailIfMissing(tool) {
  if (!tool || (!tool.bgTaskId && !tool.logPath)) return;
  if (tool.logPath) {
    const latest = readTaskLogTail(tool.logPath, 4096);
    if (latest) tool._bgTail = latest;
  }
  const tail = typeof tool._bgTail === "string" ? tool._bgTail.trimEnd() : "";
  if (!tail) return;
  const cur = String(tool.output || "");
  if (/(?:^|\n)(?:Command|Log) output:\r?\n/.test(cur) || cur.includes(tail)) return;
  tool.output = cur ? `${cur}\n\nCommand output:\n${tail}` : tail;
}

/** 确保某条 ACP 工具调用在首次识别为有副作用的工具（如延迟补齐 rawInput 后）只发射一次 start 副作用 */
function ensureAcpToolStarted(tool, state, emit) {
  if (!tool || tool.sideEffectStarted) return;
  if (!classifyAcpTool(tool.name, tool.input, tool.output)) return;
  tool.sideEffectStarted = true;
  trackAcpToolSideEffects("start", tool, state, emit);
}

/** 构造发往前端的 tool_result 事件（遵循前端 ok/text 契约，并保留 content/is_error/cancelled 字段） */
export function emitToolResult(tool, emit, state = null) {
  attachBgTailIfMissing(tool);
  const full = String(tool.output || "");
  const clipped = full.length > TOOL_OUT_MAX ? full.slice(0, TOOL_OUT_MAX) + "\n\n…（已截断）" : full;
  const isCancelled = !!tool.cancelled;
  const isErr = !isCancelled && !!tool.isError;
  const alreadyDone = !!tool.done;
  tool.done = true;
  if (state) state.lastPhaseResetAt = Date.now();
  if (state && !alreadyDone) {
    trackAcpToolSideEffects("done", tool, state, emit);
  } else if (state && alreadyDone && isCancelled && !tool._settledCancelled) {
    // 二次改判取消（CORTEX_STEP_STATUS_CANCELED 先报 failed 后在回合取消时纠回 cancelled，P2-8）：同步把 acpAgents 纠回 stopped
    tool._settledCancelled = true;
    const rec = state.acpAgents?.get(tool.id);
    if (rec && rec.status === "failed") {
      rec.status = "stopped";
      let rf = null;
      if (state.cwd && state.sessionId) {
        try { rf = acpAgentDone(state.cwd, state.sessionId, { id: rec.id, dir: state.acpAgentDirs?.get(rec.id) || null, name: rec.name || "agent", status: "stopped", why: "已中断", report: "" }); } catch {}
      }
      const agEv = { type: "ag", k: "done", id: rec.id, name: rec.name || "agent", by: rec.by || "main", status: "stopped", why: "已中断", ...(rf ? { file: rf } : {}), at: Date.now() };
      appendAgMarkSegment(state, agEv);
      emit(agEv);
    }
  }
  patchToolSegmentResult(state, tool);
  emit({
    type: "tool_result",
    id: tool.id,
    ok: !isErr,
    text: clipped,
    content: clipped,
    is_error: isErr,
    ...(tool.isBgLaunch ? { isBgLaunch: true } : {}),
    ...(isCancelled ? { cancelled: true } : {}),
  });
}

/**
 * 将 ACP `session/update` 通知翻译为 hachimia 前端 SSE 事件并累积本轮状态。
 */
export function translateAcpUpdate(params, state, emit) {
  if (params?.sessionId && state?.sessionId && String(params.sessionId) !== String(state.sessionId)) return;
  const upd = params?.update || params || {};
  const kind = upd.sessionUpdate || upd.type || "";

  // 可用斜杠命令列表在会话初始化阶段就会发来，不受 promptSent 限制
  if (kind === "available_commands_update") {
    const cmds = Array.isArray(upd.availableCommands) ? upd.availableCommands : [];
    if (cmds.length) state.onCommands?.(cmds);
    return;
  }

  // 恢复会话时 agy 会把历史消息重放成 update（整条 agent_message 和各类 chunk）：
  // prompt 还没发出去之前到的事件都是历史，不算这一轮，不累积也不转给界面，
  // 同时把重放期间见过的 toolCallId 记入 knownToolIds，防止异步拖尾更新串进下一轮；
  // 重放消息的 messageId 也记下来，prompt 发出后迟到的同 id 重放照样丢弃（B3）
  const isReplayTextKind = kind === "agent_message" || kind === "agent_message_chunk" || kind === "text_delta"
    || kind === "agent_thought" || kind === "agent_thought_chunk" || kind === "thinking_delta";
  if (state.promptSent === false) {
    // 复用常驻进程不存在 session/load 历史重放：前置 set_config_option/set_mode 期间到达的实时 user_message 唤醒信封必须照常捕获（P1-6）
    if (state.reusedNoReplay && (kind === "user_message" || kind === "user_message_chunk")) {
      captureSubagentSenders(acpTextOf(upd.content ?? upd.summary ?? upd.text), state, {
        resetAfter: kind === "user_message",
        msgId: upd.messageId ? String(upd.messageId) : "",
      });
      return;
    }
    state.replaySeenAt = Date.now();
    if (isReplayTextKind && upd.messageId) {
      (state.replayMessageIds ||= new Set()).add(String(upd.messageId));
    }
    if (kind === "tool_call" || kind === "tool_call_update") {
      const tid = String(upd.toolCallId || upd.id || "");
      if (tid) state.knownToolIds?.add(tid);
    }
    return;
  }

  // prompt 发出后才到的、prompt 前已见过的重放：按 messageId 丢弃（B3）
  const replayIds = state.replayMessageIds;
  const updMsgId = upd.messageId ? String(upd.messageId) : "";
  if (updMsgId && replayIds?.has(updMsgId) && isReplayTextKind) {
    return;
  }

  // 同一条消息整条与 chunk 双发时的去重账本（B1/B2）：按 messageId 记
  // 「整条已采用 → 后到的同文 chunk 跳过」「chunk 已累积 → 后到的同文整条跳过/只补差额」
  const fullTextIds = (state.fullTextIds ||= new Set());
  const chunkTextById = (state.chunkTextById ||= new Map());
  const fullThinkingIds = (state.fullThinkingIds ||= new Set());
  const chunkThinkingById = (state.chunkThinkingById ||= new Map());

  if (kind === "agent_message_chunk" || kind === "text_delta") {
    const text = acpTextOf(upd.content ?? upd.summary ?? upd.text);
    if (text) {
      if (updMsgId && fullTextIds.has(updMsgId)) return; // 整条已采用，这条 chunk 是重复投递
      if (updMsgId) chunkTextById.set(updMsgId, (chunkTextById.get(updMsgId) || "") + text);
      state.text += text;
      state.segText = (state.segText || "") + text;
      pushTextSegment(state, text);
      state.lastOutputAt = Date.now();
      emit({ type: "text_delta", text });
    }
    return;
  }
  // 整条消息（v2 风格 upsert，不走 chunk；旧草稿的字段名叫 summary）：
  // 有独立 messageId 且该 id 此前无流式分片（chunkAcc === ""）时，先核对本段 segText 防「无 id chunk + 有 id 整条」重复（S-3/P2-4），
  // 确认未发过则代表新一轮/工具调用后的新一段回复，直接追加（C-04）；仅当无 messageId 时才保留 if (!state.text) 防重复。
  if (kind === "agent_message") {
    const text = acpTextOf(upd.content ?? upd.summary ?? upd.text);
    log(`[agy-acp] agent_message messageId=${upd.messageId || "-"} text=${(text || "").slice(0, 60).replace(/\n/g, " ")}`);
    if (!text) return;
    if (updMsgId) {
      if (fullTextIds.has(updMsgId)) return;
      const chunkAcc = chunkTextById.get(updMsgId) || "";
      if (chunkAcc === text) { fullTextIds.add(updMsgId); return; } // chunk 已把整条送完了
      if (chunkAcc && text.startsWith(chunkAcc)) { // 整条比已收 chunk 多：只补没收到的差额
        const rest = text.slice(chunkAcc.length);
        if (rest) { state.text += rest; state.segText = (state.segText || "") + rest; pushTextSegment(state, rest); state.lastOutputAt = Date.now(); emit({ type: "text_delta", text: rest }); }
        fullTextIds.add(updMsgId);
        return;
      }
      if (chunkAcc && chunkAcc.startsWith(text)) { fullTextIds.add(updMsgId); return; } // 整条是已收 chunk 的前缀
      fullTextIds.add(updMsgId);
      if (!chunkAcc) {
        const seg = state.segText || "";
        if (seg && (seg === text || seg.endsWith(text))) return;
        state.text += text;
        state.segText = seg + text;
        pushTextSegment(state, text);
        state.lastOutputAt = Date.now();
        emit({ type: "text_delta", text });
        return;
      }
    }
    if (!state.segText) {
      state.text += text;
      state.segText = text;
      pushTextSegment(state, text);
      state.lastOutputAt = Date.now();
      emit({ type: "text_delta", text });
    }
    return;
  }

  if (kind === "agent_thought_chunk" || kind === "thinking_delta") {
    const text = acpTextOf(upd.content ?? upd.summary ?? upd.text);
    if (text) {
      if (updMsgId && fullThinkingIds.has(updMsgId)) return;
      if (updMsgId) chunkThinkingById.set(updMsgId, (chunkThinkingById.get(updMsgId) || "") + text);
      state.thinking += text;
      state.segThinking = (state.segThinking || "") + text;
      pushThinkingSegment(state, text);
      state.lastOutputAt = Date.now();
      emit({ type: "thinking_delta", text });
    }
    return;
  }
  if (kind === "agent_thought") {
    const text = acpTextOf(upd.content ?? upd.summary ?? upd.text);
    if (!text) return;
    if (updMsgId) {
      if (fullThinkingIds.has(updMsgId)) return;
      const chunkAcc = chunkThinkingById.get(updMsgId) || "";
      if (chunkAcc === text) { fullThinkingIds.add(updMsgId); return; }
      if (chunkAcc && text.startsWith(chunkAcc)) {
        const rest = text.slice(chunkAcc.length);
        if (rest) { state.thinking += rest; state.segThinking = (state.segThinking || "") + rest; pushThinkingSegment(state, rest); state.lastOutputAt = Date.now(); emit({ type: "thinking_delta", text: rest }); }
        fullThinkingIds.add(updMsgId);
        return;
      }
      if (chunkAcc && chunkAcc.startsWith(text)) { fullThinkingIds.add(updMsgId); return; }
      fullThinkingIds.add(updMsgId);
      if (!chunkAcc) {
        const seg = state.segThinking || "";
        if (seg && (seg === text || seg.endsWith(text))) return;
        state.thinking += text;
        state.segThinking = seg + text;
        pushThinkingSegment(state, text);
        state.lastOutputAt = Date.now();
        emit({ type: "thinking_delta", text });
        return;
      }
    }
    if (!state.segThinking) {
      state.thinking += text;
      state.segThinking = text;
      pushThinkingSegment(state, text);
      state.lastOutputAt = Date.now();
      emit({ type: "thinking_delta", text });
    }
    return;
  }

  if (kind === "tool_call") {
    const id = String(upd.toolCallId || upd.id || crypto.randomBytes(6).toString("hex"));
    // 已在历史 jsonl 或前置重放中见过的旧工具 ID：直接丢弃，杜绝历史工具卡重复弹出
    if (state.knownToolIds?.has(id) && !state.tools.has(id)) return;
    state.lastPhaseResetAt = Date.now();
    const input = upd.rawInput && typeof upd.rawInput === "object"
      ? upd.rawInput
      : (upd.input && typeof upd.input === "object" ? upd.input : {});
    const existing = state.tools.get(id);
    if (existing) {
      let changed = false;
      if (upd.title) existing.rawTitle = String(upd.title);
      if (upd.name) existing.rawName = String(upd.name);
      if (upd.kind) existing.kind = String(upd.kind);
      if (Object.keys(input).length) { existing.input = { ...existing.input, ...input }; changed = true; }
      const nextName = resolveAcpToolName({
        title: upd.title ?? existing.rawTitle,
        name: upd.name ?? existing.rawName,
        kind: upd.kind ?? existing.kind,
      }, existing.input);
      if (nextName && existing.name !== nextName) { existing.name = nextName; changed = true; }
      if (upd.status && existing.status !== upd.status && !existing.done) { existing.status = upd.status; changed = true; }
      if (changed && !existing.done) patchToolSegmentMeta(state, existing);
      if (!existing.done) ensureAcpToolStarted(existing, state, emit);
      if (changed && !existing.done) {
        emit({ type: "tool_update", id, name: existing.name, input: existing.input, status: existing.status });
      }
      return;
    }
    state.segText = "";
    state.segThinking = "";
    const name = resolveAcpToolName(upd, input);
    const rec = { id, name, rawTitle: upd.title ? String(upd.title) : "", rawName: upd.name ? String(upd.name) : "", kind: upd.kind ? String(upd.kind) : "", input, status: upd.status || "pending", output: "", isError: false, cancelled: false, done: false, sideEffectStarted: false, startedAt: Date.now() };
    state.tools.set(id, rec);
    pushToolSegment(state, rec);
    emit({ type: "tool_use", id, name, ...(rec.rawName ? { rawName: rec.rawName } : {}), ...(rec.kind ? { kind: rec.kind } : {}), input });
    ensureAcpToolStarted(rec, state, emit);
    // 部分实现会在 tool_call 上直接带终态
    const st0 = String(upd.status || "").toLowerCase();
    if (st0 === "completed" || st0 === "failed" || st0 === "error" || st0 === "cancelled" || st0 === "canceled") {
      const out0 = acpTextOf(upd.content ?? upd.rawOutput ?? upd.output);
      if (out0) rec.output = mergeToolOutput(rec.output, out0);
      const wasStoppedBg0 = !!(state.stoppedBgToolIds?.has(id) && isAcpCanceledToolOutput(rec.output));
      rec.cancelled = st0 === "cancelled" || st0 === "canceled" || wasStoppedBg0;
      rec.isError = !rec.cancelled && (st0 === "failed" || st0 === "error");
      emitToolResult(rec, emit, state);
    }
    return;
  }

  if (kind === "tool_call_update") {
    const id = String(upd.toolCallId || upd.id || "");
    if (!id) return;
    if (state.knownToolIds?.has(id) && !state.tools.has(id)) return;
    let prev = state.tools.get(id);
    let changed = false;
    if (!prev) {
      state.segText = "";
      state.segThinking = "";
      const input = upd.rawInput && typeof upd.rawInput === "object"
        ? upd.rawInput
        : (upd.input && typeof upd.input === "object" ? upd.input : {});
      const name = resolveAcpToolName(upd, input);
      prev = { id, name, rawTitle: upd.title ? String(upd.title) : "", rawName: upd.name ? String(upd.name) : "", kind: upd.kind ? String(upd.kind) : "", input, status: upd.status || "in_progress", output: "", isError: false, cancelled: false, done: false, sideEffectStarted: false, startedAt: Date.now() };
      state.tools.set(id, prev);
      pushToolSegment(state, prev);
      emit({ type: "tool_use", id, name, ...(prev.rawName ? { rawName: prev.rawName } : {}), ...(prev.kind ? { kind: prev.kind } : {}), input });
      ensureAcpToolStarted(prev, state, emit);
    } else {
      if (upd.title) prev.rawTitle = String(upd.title);
      if (upd.name) prev.rawName = String(upd.name);
      if (upd.kind) prev.kind = String(upd.kind);
      if (upd.rawInput && typeof upd.rawInput === "object" && Object.keys(upd.rawInput).length) {
        prev.input = { ...prev.input, ...upd.rawInput };
        changed = true;
      } else if (upd.input && typeof upd.input === "object" && Object.keys(upd.input).length) {
        prev.input = { ...prev.input, ...upd.input };
        changed = true;
      }
      if (upd.title || upd.name || changed) {
        const nextName = resolveAcpToolName({
          title: upd.title ?? prev.rawTitle,
          name: upd.name ?? prev.rawName,
          kind: upd.kind ?? prev.kind,
        }, prev.input);
        if (nextName && nextName !== prev.name) { prev.name = nextName; changed = true; }
      }
    }
    const st = String(upd.status || "").toLowerCase();
    const terminal = st === "completed" || st === "failed" || st === "error" || st === "cancelled" || st === "canceled";
    const wasDone = !!prev.done;
    if (upd.status && upd.status !== prev.status && (!wasDone || (terminal && (st === "cancelled" || st === "canceled") && prev.isError && !prev.cancelled))) {
      prev.status = upd.status;
      changed = true;
    }
    if (changed && !wasDone) patchToolSegmentMeta(state, prev);
    const out = acpTextOf(upd.content ?? upd.rawOutput ?? upd.output);
    if (out) {
      const merged = mergeToolOutput(prev.output, out);
      if (merged !== prev.output) { prev.output = merged; changed = true; }
    }
    if (!prev.done) ensureAcpToolStarted(prev, state, emit);
    if (terminal) {
      const wasStoppedBg = !!(state.stoppedBgToolIds?.has(id) && isAcpCanceledToolOutput(prev.output));
      const nextCancelled = st === "cancelled" || st === "canceled" || wasStoppedBg;
      const nextIsError = !nextCancelled && (st === "failed" || st === "error");
      // 已终态工具不再重复发射 tool_result；仅保留 failed → cancelled 二次纠回（P2-8）
      if (!wasDone || (nextCancelled && prev.isError && !prev.cancelled)) {
        prev.cancelled = nextCancelled;
        prev.isError = nextIsError;
        emitToolResult(prev, emit, state);
      }
    } else if (changed && !prev.done) {
      if (!prev.bgTaskId && prev.output) trackAcpToolSideEffects("update", prev, state, emit);
      const fullOut = String(prev.output || "");
      const clippedOut = fullOut.length > TOOL_OUT_MAX ? fullOut.slice(-TOOL_OUT_MAX) : fullOut;
      emit({
        type: "tool_update",
        id: prev.id,
        name: prev.name,
        input: prev.input,
        status: prev.bgTaskId ? "background" : prev.status,
        ...(prev.bgTaskId ? { bgTaskId: prev.bgTaskId } : {}),
        ...(clippedOut ? { output: clippedOut } : {}),
      });
    }
    return;
  }

  if (kind === "plan" && Array.isArray(upd.entries)) {
    emit({
      type: "tasks",
      sessionId: state.sessionId || null,
      tasks: upd.entries
        .filter((e) => e && typeof e === "object")
        .map((e, idx) => ({
          id: String(idx + 1),
          subject: String(e.content || e.title || ""),
          status: e.status === "completed" ? "completed" : e.status === "in_progress" ? "in_progress" : "pending",
        })),
    });
    return;
  }

  if (kind === "usage" || kind === "usage_update" || upd.usage) {
    const nextUsage = extractAcpUsage(upd.usage || upd, state.usage, { isTurnTotal: false, ignoreWindow: !!state.ignoreAgentWindow });
    if (nextUsage && (nextUsage.context_tokens > 0 || nextUsage.output_tokens > 0 || nextUsage.context_window > 0)) {
      state.usage = nextUsage;
      // /compact 轮次里 agy 发的 usage_update 往往是「生成压缩摘要那次 LLM 调用」的输入+缓存+输出总量（反而略高于压缩前）；
      // 先暂存到 state.usage，等回合结束后校验/修正再发给前端，避免压缩进行中上下文条瞬间爆红。
      if (!state.isCompact || state.sawCompacted) {
        if (state.usage.context_tokens > 0 || state.usage.context_window > 0) {
          emit({
            type: "usage",
            ...(state.usage.context_tokens > 0 ? { contextTokens: state.usage.context_tokens } : {}),
            ...(state.usage.context_window > 0 ? { contextWindow: state.usage.context_window } : {}),
            outputTokens: state.usage.output_tokens,
          });
        }
      }
      if (state.usage.output_tokens > 0) emit({ type: "run_tokens", out: state.usage.output_tokens });
    }
    return;
  }

  if (kind === "current_mode_update" && upd.currentModeId) {
    const mapped = mapAcpModeToUi(upd.currentModeId);
    // 客户端处于「全部放行」时（由 onRequest 自动批准实现），不要被服务端回传的 default / accept-edits 覆盖掉界面状态
    if (mapped && !(state.permMode === "bypassPermissions" && mapped !== "bypassPermissions")) {
      emit({ type: "perm_mode", mode: mapped });
    }
    return;
  }

  if (kind === "compaction_update") {
    const st = String(upd.status || upd.phase || "").toLowerCase();
    const pre = Number(upd.preTokens ?? upd.pre_tokens ?? upd.beforeTokens ?? 0) || null;
    const post = Number(upd.postTokens ?? upd.post_tokens ?? upd.afterTokens ?? 0) || null;
    if (st === "completed" || st === "done" || st === "finished" || post != null) {
      if (post && post > 0) {
        state.usage = { ...(state.usage || {}), context_tokens: post };
      }
      state.sawCompacted = true;
      emit({ type: "compacted", trigger: upd.trigger || "", pre, post });
    } else {
      emit({ type: "compacting" });
    }
    return;
  }

  if (kind === "notice") {
    const text = acpTextOf(upd.message ?? upd.text ?? upd.content).trim();
    if (text) emit({ type: "note", key: "acp-notice-" + String(upd.id || "0"), text: text.slice(0, 1200) });
    return;
  }

  if (kind === "user_message" || kind === "user_message_chunk") {
    captureSubagentSenders(acpTextOf(upd.content ?? upd.summary ?? upd.text), state, {
      resetAfter: kind === "user_message",
      msgId: updMsgId,
    });
    return;
  }

  // 已知但有意忽略的种类（不回显、不影响本轮正文），之外的记进日志：
  // 真机上 agy 发来新种类时，日志里能直接看到名字，不用再猜
  const IGNORED = new Set(["config_option_update", "session_info_update", "compaction_summary_chunk", "permission_confirmation"]);
  if (!IGNORED.has(kind)) log(`[agy-acp] 未识别的 update 种类：${kind}`);
}

/** 从 user_message / user_message_chunk 文本中提取子代理唤醒信封 [Message] ... sender=<uuid>（S-3 / P2-5 防误匹配与旧尾串味） */
export function captureSubagentSenders(uText, holder, { resetAfter = false, msgId = "" } = {}) {
  if (!holder) return;
  if (msgId && holder._userMsgId && holder._userMsgId !== msgId) holder._userMsgTail = "";
  if (msgId) holder._userMsgId = msgId;
  if (!uText) {
    if (resetAfter) { holder._userMsgTail = ""; holder._userMsgId = ""; }
    return;
  }
  const scan = ((holder._userMsgTail || "") + String(uText)).slice(-512);
  holder._userMsgTail = resetAfter ? "" : scan;
  if (resetAfter) holder._userMsgId = "";
  const reSender = /\[Message\][^\r\n]*?\bsender=([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\b/gi;
  let ms;
  while ((ms = reSender.exec(scan)) !== null) {
    (holder.reportedAgentConvs ||= new Set()).add(ms[1].toLowerCase());
  }
}

const ACP_TOOL_WRITE_EDIT = new Set(["edit", "write", "multiedit", "notebookedit", "write_file", "edit_file", "replace_file_content", "multi_replace_file_content", "write file", "edit file", "replace file"]);
const ACP_TOOL_EXEC = new Set(["bash", "powershell", "run_command", "run_shell", "run command", "run shell"]);
const ACP_TOOL_WEB_FETCH = new Set(["webfetch", "web_fetch", "read_url_content", "fetch_url", "web fetch", "read url content"]);
const ACP_TOOL_WEB_SEARCH = new Set(["websearch", "web_search", "search_web", "web search", "search web"]);

export function acpToolGroups(name, kind) {
  const g = new Set();
  const n = String(name || "").trim().toLowerCase();
  const k = String(kind || "").trim().toLowerCase();
  const base = n.replace(/\(.*\)$/, "").trim();
  if (base) g.add(base);
  if (n) g.add(n);
  if (k) g.add(k);
  if (ACP_TOOL_WRITE_EDIT.has(base) || /^(?:write|edit|replace)\s+file/i.test(base) || k === "edit" || k === "write") g.add("__write_edit__");
  if (ACP_TOOL_EXEC.has(base) || /^run\s+(?:command|shell)/i.test(base) || k === "execute") g.add("__exec__");
  if (ACP_TOOL_WEB_FETCH.has(base) || k === "fetch") g.add("__web_fetch__");
  // 注意：不把 kind==="search" 归入 __web_search__，避免禁用 WebSearch 时误伤本地 grep_search/find_by_name（S-2）
  if (ACP_TOOL_WEB_SEARCH.has(base)) g.add("__web_search__");
  return g;
}

export function isAcpToolDisallowed(toolName, toolKind, disallowedTools) {
  if (!Array.isArray(disallowedTools) || !disallowedTools.length) return false;
  const target = acpToolGroups(toolName, toolKind);
  for (const raw of disallowedTools) {
    const rule = acpToolGroups(raw, "");
    for (const tok of rule) {
      if (target.has(tok)) return true;
    }
  }
  return false;
}

export function isAcpToolAllowed(toolName, toolKind, allowedTools) {
  if (!Array.isArray(allowedTools) || !allowedTools.length) return false;
  const target = acpToolGroups(toolName, toolKind);
  for (const raw of allowedTools) {
    const s = String(raw || "").trim();
    // P1-A：带括号作用域规则（如 Bash(git status:*)、Edit(docs/**)）在 ACP 下无法按参数安全匹配，一律跳过不放宽为整类放行
    if (!s || s.includes("(")) continue;
    const rule = acpToolGroups(s, "");
    for (const tok of rule) {
      if (target.has(tok)) return true;
    }
  }
  return false;
}

const ACP_HUMAN_TOOL_NAMES = new Set(["askuserquestion", "ask_question", "exitplanmode", "exit_plan_mode"]);
export function isAcpHumanTool(...names) {
  for (const raw of names) {
    const n = String(raw || "").trim().toLowerCase().replace(/^run\s+/, "").replace(/\(.*\)$/, "").trim();
    if (ACP_HUMAN_TOOL_NAMES.has(n)) return true;
  }
  return false;
}

/** 将 ACP 工具名与 rawInput 适配为 cc-guard（judge）期望的 Claude 工具形状（2.1） */
export function acpToGuardInput(toolTitle, tcInput, { toolRaw = "", toolKind = "" } = {}) {
  const inp = tcInput && typeof tcInput === "object" ? tcInput : {};
  const rawStr = String(toolRaw || "").trim();
  const titleStr = String(toolTitle || "").trim();
  if (/^mcp__device__/.test(rawStr)) return { tool: rawStr, input: inp };
  if (/^mcp__device__/.test(titleStr)) return { tool: titleStr, input: inp };
  const norm = (s) => String(s || "").trim().toLowerCase().replace(/^run\s+/, "").replace(/\(.*\)$/, "").trim();
  const n = norm(titleStr) || norm(rawStr);
  const k = String(toolKind || "").trim().toLowerCase();

  const filePath = inp.file_path ?? inp.TargetFile ?? inp.Path ?? inp.AbsolutePath ?? inp.path ?? "";
  const searchPath = inp.SearchPath ?? inp.SearchDirectory ?? inp.DirectoryPath ?? inp.path ?? inp.Path ?? inp.file_path ?? "";

  if (ACP_TOOL_EXEC.has(n) || /^run\s+(?:command|shell)/i.test(n) || k === "execute"
    || typeof inp.CommandLine === "string" || typeof inp.command === "string" || typeof inp.cmd === "string") {
    return { tool: "Bash", input: { command: inp.CommandLine ?? inp.command ?? inp.cmd ?? "" } };
  }
  // 优先按真实载荷结构判定写/改工具，避免展示用 toolTitle 丢弃 ReplacementChunks/edits 或把长标题写入降级为 Read
  if (Array.isArray(inp.edits) || Array.isArray(inp.Edits) || Array.isArray(inp.ReplacementChunks) || n === "multi_replace_file_content" || n === "multiedit") {
    const edits = Array.isArray(inp.edits) && inp.edits.length
      ? inp.edits
      : (Array.isArray(inp.Edits) && inp.Edits.length
        ? inp.Edits.map((c) => ({
            old_string: c?.Target ?? c?.TargetContent ?? c?.old_string ?? "",
            new_string: c?.Replacement ?? c?.ReplacementContent ?? c?.new_string ?? "",
          }))
        : (Array.isArray(inp.ReplacementChunks) && inp.ReplacementChunks.length
          ? inp.ReplacementChunks.map((c) => ({
              old_string: c?.TargetContent ?? c?.Target ?? "",
              new_string: c?.ReplacementContent ?? c?.Replacement ?? "",
            }))
          : []));
    return { tool: "MultiEdit", input: { file_path: filePath, edits } };
  }
  if (n === "notebookedit") {
    return {
      tool: "NotebookEdit",
      input: {
        notebook_path: inp.notebook_path ?? filePath,
        new_source: inp.new_source ?? inp.Content ?? inp.content ?? "",
      },
    };
  }
  if (inp.ReplacementContent !== undefined || inp.Replacement !== undefined || inp.new_string !== undefined
    || inp.TargetContent !== undefined || inp.Target !== undefined || inp.old_string !== undefined
    || n === "edit_file" || n === "replace_file_content" || n === "edit file" || n === "replace file" || n === "edit") {
    return {
      tool: "Edit",
      input: {
        file_path: filePath,
        old_string: inp.TargetContent ?? inp.Target ?? inp.old_string ?? "",
        new_string: inp.ReplacementContent ?? inp.Replacement ?? inp.new_string ?? "",
      },
    };
  }
  if (inp.CodeContent !== undefined || inp.Content !== undefined || inp.content !== undefined
    || n === "write_file" || n === "write file" || n === "write" || n === "write_to_file" || k === "write") {
    return { tool: "Write", input: { file_path: filePath, content: inp.CodeContent ?? inp.Content ?? inp.content ?? "" } };
  }
  if (k === "edit") {
    return { tool: "Edit", input: { file_path: filePath, old_string: "", new_string: "" } };
  }
  if (n === "read_file" || n === "read file" || n === "read" || n === "view_file" || n === "view_file_outline" || n === "view_code_item" || /^read\b/i.test(n)) {
    return { tool: "Read", input: { file_path: filePath } };
  }
  if (n === "grep_search" || n === "grep") {
    return { tool: "Grep", input: { path: searchPath, pattern: inp.Query ?? inp.query ?? inp.Pattern ?? inp.pattern ?? "" } };
  }
  if (n === "find_by_name" || n === "list_dir" || n === "glob") {
    return { tool: "Glob", input: { path: searchPath, pattern: inp.Pattern ?? inp.pattern ?? "", glob: inp.glob ?? "" } };
  }
  return {
    tool: "Read",
    input: {
      file_path: filePath,
      path: searchPath,
      pattern: inp.Query ?? inp.query ?? inp.Pattern ?? inp.pattern ?? "",
      glob: inp.glob ?? "",
    },
  };
}

