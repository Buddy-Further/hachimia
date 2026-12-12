// ─────────────────────────────────────────────────────────────────────
//  openaicompat.mjs —— 本机 Gemini → OpenAI 兼容转发层
//
//  Antigravity CLI（agy）只会讲 Gemini 协议，也只肯把密钥交给
//  GOOGLE_GEMINI_BASE_URL 指向的端点。用户要用 OpenAI 协议的接口时，
//  网关在本进程里起一个只绑 127.0.0.1 的小 HTTP 服务：
//
//      agy ──Gemini──▶ 本模块（随机一次性本地密钥）──OpenAI Chat Completions──▶ 用户配置的接口
//
//  · 本地密钥每个网关进程随机生成，只在环境变量里交给 agy，不写盘、不进日志。
//  · 上游地址、上游密钥只在本进程内存里，不下发给 agy。
//  · 只接受回环连接、精确 Host、x-goog-api-key；不接受 ?key= 查询串。
//  · 只转发 /v1beta|v1/models/<id>:(stream)generateContent；模型名一律换成用户配置的那个。
// ─────────────────────────────────────────────────────────────────────
import crypto from "node:crypto";
import http from "node:http";
import https from "node:https";
import zlib from "node:zlib";
import { log, tz } from "./config.mjs";
import { onShutdown } from "./crashguard.mjs";

const HOST = "127.0.0.1";
const MAX_BODY = 32 * 1024 * 1024;      // agy 一轮的上下文 + 工具结果
const MAX_RESULT = 8 * 1024 * 1024;     // 非流式上游回复上限
const MAX_FRAME = 2 * 1024 * 1024;      // 单条 SSE 事件上限
const MAX_TOOL_ARGS = 1024 * 1024;
const MAX_ERR_BODY = 4096;
const UPSTREAM_TIMEOUT_MS = 10 * 60 * 1000;
export const DEFAULT_OPENAI_MAX_CONCURRENCY = 6;
export const MIN_OPENAI_MAX_CONCURRENCY = 1;
export const MAX_OPENAI_MAX_CONCURRENCY = 16;
const DEFAULT_MAX_QUEUE = 24;
const DEFAULT_MAX_QUEUE_BYTES = 48 * 1024 * 1024;
const DEFAULT_QUEUE_TIMEOUT_MS = 90_000;
const DEFAULT_COOLDOWN_BASE_MS = 500;
const DEFAULT_COOLDOWN_MAX_JITTER_MS = 2_000;
const DEFAULT_COOLDOWN_CAP_MS = 5_000;
const SWARM_WORKER_PRUNED_TOOLS = new Set(["run_workflow", "invoke_subagent", "define_subagent", "manage_subagents"]);
const CHILD_PRUNED_TOOLS = new Set(["run_workflow", "invoke_subagent", "define_subagent", "manage_subagents", "swarm"]);
const ROOT_WORKFLOW_TOOL = "run_workflow";
export const OPENAI_MODEL_RE = /^(?!.*:\/\/)[A-Za-z0-9_][A-Za-z0-9_.:/@+-]{0,199}$/;
export const OPENAI_EFFORTS = ["low", "medium", "high", "xhigh"];
const EFFORT_SLOTS = ["", ...OPENAI_EFFORTS];
function normalizeEffort(raw) {
  const s = typeof raw === "string" ? raw.trim().toLowerCase() : "";
  return OPENAI_EFFORTS.includes(s) ? s : "";
}
export function parseMaxConcurrency(raw) {
  let n;
  if (typeof raw === "number") {
    n = raw;
  } else if (typeof raw === "string") {
    const t = raw.trim();
    if (!/^\d+$/.test(t)) return null;
    n = Number(t);
  } else {
    return null;
  }
  if (!Number.isInteger(n) || n < MIN_OPENAI_MAX_CONCURRENCY || n > MAX_OPENAI_MAX_CONCURRENCY) {
    return null;
  }
  return n;
}
export function normalizeMaxConcurrency(raw) {
  return parseMaxConcurrency(raw) ?? DEFAULT_OPENAI_MAX_CONCURRENCY;
}
function resolveMaxConcurrency(raw) {
  return parseMaxConcurrency(process.env.CCAPP_OPENAI_MAX_CONCURRENCY) ?? normalizeMaxConcurrency(raw);
}
function envTruthy(v) {
  return /^(?:1|true|yes|on)$/i.test(String(v ?? "").trim());
}
export function providerAllowsWorkflow(p) {
  return p?.allowWorkflow === true || envTruthy(p?.extraEnv?.HACHIMIA_OPENAI_ALLOW_WORKFLOW);
}
function isOpenAiWorkflowAllowed(conn) {
  if (conn?.allowWorkflow === true) return true;
  if (envTruthy(process.env.CCAPP_OPENAI_ALLOW_WORKFLOW) || envTruthy(process.env.HACHIMIA_OPENAI_ALLOW_WORKFLOW)) return true;
  return false;
}
function systemTextOf(request) {
  const system = field(request, "systemInstruction", "system_instruction");
  if (!system || !Array.isArray(system.parts)) return "";
  return system.parts.filter((p) => typeof p?.text === "string").map((p) => p.text).join("\n");
}
function declaredToolNamesOf(request) {
  const names = new Set();
  if (!Array.isArray(request?.tools)) return names;
  for (const group of request.tools) {
    if (!object(group)) continue;
    const fs = field(group, "functionDeclarations", "function_declarations");
    if (!Array.isArray(fs)) continue;
    for (const f of fs) {
      if (typeof f?.name === "string" && f.name) names.add(f.name);
    }
  }
  return names;
}
function usedToolNamesOf(request) {
  const used = new Set();
  if (!Array.isArray(request?.contents)) return used;
  for (const content of request.contents) {
    if (!Array.isArray(content?.parts)) continue;
    for (const p of content.parts) {
      if (!object(p)) continue;
      const call = field(p, "functionCall", "function_call");
      if (typeof call?.name === "string" && call.name) used.add(call.name);
      const res = field(p, "functionResponse", "function_response");
      if (typeof res?.name === "string" && res.name) used.add(res.name);
    }
  }
  return used;
}
function classifyAgentRole(request, declaredNames = null) {
  const names = declaredNames || declaredToolNamesOf(request);
  const sys = systemTextOf(request);
  const isWorkflowChild = names.has("finish");
  const isSubagent = sys.includes("<subagent_reminder>");
  const isSwarmWorker = sys.includes("<swarm_worker>");
  return { isWorkflowChild, isSubagent, isSwarmWorker, isChild: isWorkflowChild || isSubagent || isSwarmWorker };
}
function classifyPriority(request) {
  return classifyAgentRole(request).isChild ? 1 : 0;
}
function isThoughtSignatureOnly(part) {
  const keys = Object.keys(part);
  if (!keys.length) return false;
  let hasSig = false;
  for (const k of keys) {
    if (k === "thoughtSignature" || k === "thought_signature") {
      if (typeof part[k] !== "string") return false;
      hasSig = true;
    } else {
      return false;
    }
  }
  return hasSig;
}
const LOCAL_KEY = /^[0-9a-f]{48}$/;
const ERRORS = {
  400: "INVALID_ARGUMENT", 401: "UNAUTHENTICATED", 402: "RESOURCE_EXHAUSTED", 403: "PERMISSION_DENIED",
  404: "NOT_FOUND", 413: "RESOURCE_EXHAUSTED", 429: "RESOURCE_EXHAUSTED",
  502: "UNAVAILABLE", 503: "UNAVAILABLE", 504: "DEADLINE_EXCEEDED",
};
const FINISH_REASON_MAP = {
  stop: "STOP",
  length: "MAX_TOKENS",
  tool_calls: "STOP",
  function_call: "STOP",
  end_turn: "STOP",
  stop_sequence: "STOP",
  content_filter: "SAFETY",
};
class HttpError extends Error { constructor(status, message) { super(message); this.status = status; } }
class BadRequest extends Error {}
class BadCompletion extends Error {}

const object = (x) => x !== null && typeof x === "object" && !Array.isArray(x);
const field = (o, camel, snake) => o?.[camel] ?? o?.[snake];
const own = (o, k) => Object.hasOwn(o, k);
const need = (ok, message) => { if (!ok) throw new BadRequest(message); };
const upstreamOk = (ok) => { if (!ok) throw new BadCompletion("Invalid Chat Completions response."); };

export function redactKey(text, key) {
  let s = String(text == null ? "" : text);
  const k = key == null ? "" : String(key);
  if (k.length >= 8) {
    s = s.split(k).join("…");
    const enc = encodeURIComponent(k);
    if (enc !== k) s = s.split(enc).join("…");
    const encLower = enc.replace(/%[0-9A-F]{2}/g, (m) => m.toLowerCase());
    if (encLower !== enc && encLower !== k) s = s.split(encLower).join("…");
  }
  s = s.replace(/\bBearer\s+[A-Za-z0-9._~+/=-]+/gi, "Bearer …");
  s = s.replace(/\bsk-[A-Za-z0-9_-]{8,}/g, "…");
  return s;
}

/** 用户填的 OpenAI 接口地址：必须是 http(s)、不带账号口令；只写主机时补 /v1（OpenAI 生态惯例） */
export function normalizeBase(raw) {
  let u;
  try { u = new URL(String(raw || "").trim()); } catch { throw new Error(tz("接口地址要以 http:// 或 https:// 开头")); }
  if (u.protocol !== "https:" && u.protocol !== "http:") throw new Error(tz("接口地址要以 http:// 或 https:// 开头"));
  if (u.username || u.password) throw new Error(tz("接口地址里不能带账号口令"));
  u.search = "";
  u.hash = "";
  let p = u.pathname.replace(/\/+$/, "");
  if (!p) p = "/v1";
  return u.origin + p;
}
export function chatUrl(raw) {
  const b = normalizeBase(raw);
  return /\/chat\/completions$/.test(b) ? b : b + "/chat/completions";
}
export function modelsUrlOf(raw) {
  const b = normalizeBase(raw);
  return /\/chat\/completions$/.test(b) ? b.replace(/\/chat\/completions$/, "/models") : b + "/models";
}

// ── Gemini 请求 → OpenAI Chat Completions 请求 ─────────────────────────
function schema(value, depth = 0) {
  need(object(value) && depth < 40, "Invalid or overly nested schema.");
  const out = Object.create(null);
  for (const [k, v] of Object.entries(value)) {
    if (k === "properties" || k === "$defs") {
      need(object(v), "Invalid schema properties.");
      out[k] = Object.fromEntries(Object.entries(v).map(([n, s]) => [n, schema(s, depth + 1)]));
    } else if (k === "items" || (k === "additionalProperties" && object(v))) {
      out[k] = schema(v, depth + 1);
    } else if (["anyOf", "oneOf", "allOf", "prefixItems"].includes(k)) {
      need(Array.isArray(v), "Invalid schema alternatives.");
      out[k] = v.map((s) => schema(s, depth + 1));
    } else if (k === "type") {
      const types = ["object", "array", "string", "boolean", "null", "number", "integer"];
      const converted = (Array.isArray(v) ? v : [v]).map((t) => String(t).toLowerCase());
      need(converted.length > 0 && converted.every((t) => types.includes(t)), "Unsupported schema type.");
      out.type = Array.isArray(v) ? converted : converted[0];
    } else if (k === "$ref") {
      need(typeof v === "string" && v.startsWith("#/"), "Only local schema references are supported.");
      out[k] = v;
    } else if (["title", "description", "required", "format", "pattern", "default", "const", "enum",
      "minItems", "maxItems", "minimum", "maximum", "minLength", "maxLength", "minProperties",
      "maxProperties", "additionalProperties", "examples"].includes(k)) {
      out[k] = v;
    }
  }
  if (value.nullable === true && out.type) out.type = [...new Set([].concat(out.type, "null"))];
  return out;
}

const SAFE_MIME_RE = /^[a-z0-9][a-z0-9.+_-]{0,63}\/[a-z0-9][a-z0-9.+_-]{0,63}$/;

function formatMediaSize(bytes) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function cleanBase64(data, { allowUrlSafe = false, allowEmpty = false } = {}) {
  if (typeof data !== "string") return null;
  const s = data.replace(/[\r\n\t ]+/g, "");
  if (!s) return allowEmpty ? "" : null;
  const re = allowUrlSafe ? /^(?:[A-Za-z0-9+/_-]+={0,2})$/ : /^(?:[A-Za-z0-9+/]+={0,2})$/;
  if (s.length % 4 === 1 || !re.test(s) || (s.includes("=") && s.length % 4 !== 0)) return null;
  return s;
}

function media(part, { allowImage = true } = {}) {
  const inline = field(part, "inlineData", "inline_data");
  const rawMime = inline ? field(inline, "mimeType", "mime_type") : null;
  const baseMime = typeof rawMime === "string" ? rawMime.split(";")[0].trim().toLowerCase() : "";
  need(object(inline) && baseMime.length > 0 && typeof inline.data === "string", "Invalid inline media part.");
  if (allowImage && /^image\/(png|jpeg|webp|gif)$/.test(baseMime)) {
    const b64 = cleanBase64(inline.data);
    need(b64 !== null, "Invalid inline media part.");
    return { type: "image_url", image_url: { url: `data:${baseMime};base64,${b64}` } };
  }
  const b64 = cleanBase64(inline.data, { allowUrlSafe: true, allowEmpty: true });
  need(b64 !== null, "Invalid inline media part.");
  const pad = b64.endsWith("==") ? 2 : b64.endsWith("=") ? 1 : 0;
  const bytes = b64.length ? Math.max(0, Math.floor((b64.length * 3) / 4) - pad) : 0;
  const safeMime = SAFE_MIME_RE.test(baseMime) ? baseMime : "application/octet-stream";
  return {
    type: "text",
    text: `[Inline media omitted (${safeMime}, ~${formatMediaSize(bytes)}): OpenAI Chat Completions only supports PNG/JPEG/WebP/GIF images; inspect the local file path if needed.]`,
  };
}

function packParts(parts) {
  return parts.every((p) => p.type === "text") ? parts.map((p) => p.text).join("") : parts;
}

function toMessages(request) {
  const messages = [];
  const system = field(request, "systemInstruction", "system_instruction");
  if (system != null) {
    need(Array.isArray(system.parts) && system.parts.every((p) => typeof p?.text === "string"), "Invalid system instruction.");
    const text = system.parts.map((p) => p.text).join("\n");
    if (text) messages.push({ role: "system", content: text });
  }
  need(Array.isArray(request.contents) && request.contents.length > 0, "Missing contents.");
  let pending = [];
  let deferredToolParts = [];
  let seq = 0;
  const ids = new Set();
  for (const content of request.contents) {
    const role = content?.role ?? "user";
    need(["user", "model", "function"].includes(role) && Array.isArray(content?.parts), "Invalid content role or parts.");
    const parts = [], toolExtraParts = [], calls = [], resultMessages = [];
    // agy 真机把工具结果写成 role:"model" + 纯 functionResponse（偶尔附带纯 thoughtSignature 占位块）：
    // 只有这种形状才当工具结果，带正文/调用的一律仍按 assistant 处理（否则会误报“上一轮工具调用缺结果”）。
    const hasFuncResp = content.parts.some((p) => object(p) && field(p, "functionResponse", "function_response") != null);
    const resultOnly = hasFuncResp && content.parts.every((p) => object(p) && (field(p, "functionResponse", "function_response") != null || isThoughtSignatureOnly(p)));
    const assistant = role === "model" && !resultOnly;
    if (assistant) {
      need(!pending.length, "Previous tool calls are missing results.");
      if (deferredToolParts.length) {
        messages.push({ role: "user", content: packParts(deferredToolParts) });
        deferredToolParts = [];
      }
    }
    for (const p of content.parts) {
      need(object(p), "Invalid content part.");
      const call = field(p, "functionCall", "function_call");
      const result = field(p, "functionResponse", "function_response");
      if (call != null) {
        need(role === "model" && typeof call?.name === "string" && call.name && (call.args == null || object(call.args)), "Invalid function call.");
        const id = call.id ?? `gemini_history_${++seq}`;
        need(typeof id === "string" && id.length > 0 && id.length <= 256 && !ids.has(id), "Invalid or duplicate function call ID.");
        ids.add(id);
        // OpenAI Chat Completions 严格校验 schema 时不接受 Gemini 专有 extra_content 字段，此处仅保留标准结构
        calls.push({ id, type: "function", function: { name: call.name, arguments: JSON.stringify(call.args ?? {}) } });
        pending.push({ id, name: call.name });
      } else if (result != null) {
        need(!assistant && typeof result?.name === "string" && own(result, "response"), "Invalid function response.");
        const at = pending.findIndex((c) => c.name === result.name && (result.id == null || c.id === result.id));
        need(at >= 0, "Function result does not match a pending call.");
        const [{ id }] = pending.splice(at, 1);
        resultMessages.push({ role: "tool", tool_call_id: id, content: JSON.stringify(result.response) });
        for (const part of result.parts ?? []) {
          need(object(part), "Invalid function response part.");
          if (typeof part.text === "string") {
            if (part.text) toolExtraParts.push({ type: "text", text: part.text });
          } else {
            toolExtraParts.push(media(part, { allowImage: true }));
          }
        }
      } else if (p.thought === true) {
        // 历史思考内容不是用户正文
      } else if (typeof p.text === "string") {
        if (p.text) parts.push({ type: "text", text: p.text });
      } else if (field(p, "inlineData", "inline_data") != null) {
        parts.push(media(p, { allowImage: role !== "model" }));
      } else if (isThoughtSignatureOnly(p)) {
        // agy 可能下发仅含 thoughtSignature 的空签名占位块：安全跳过（保留 fileData 返回 400 的既有契约）
      } else {
        need(false, "Unsupported Gemini content part.");
      }
    }
    if (assistant) {
      const text = packParts(parts);
      if (text || calls.length) messages.push({ role: "assistant", content: text || null, ...(calls.length && { tool_calls: calls }) });
    } else {
      messages.push(...resultMessages);
      if (toolExtraParts.length) deferredToolParts.push(...toolExtraParts);
      if (parts.length) {
        if (pending.length) {
          // 多代理异步回报（如 <SYSTEM_MESSAGE>）可能与未收齐的并行 functionResponse 交错到达：
          // 顺延至全部 tool 消息发完后再合并输出，满足 OpenAI Chat Completions 协议顺序。
          if (deferredToolParts.length && deferredToolParts[deferredToolParts.length - 1].type === "text" && parts[0].type === "text") {
            deferredToolParts.push({ type: "text", text: "\n" });
          }
          deferredToolParts.push(...parts);
        } else {
          const needNl = deferredToolParts.length && deferredToolParts[deferredToolParts.length - 1].type === "text" && parts[0].type === "text";
          const combined = deferredToolParts.length
            ? (needNl ? [...deferredToolParts, { type: "text", text: "\n" }, ...parts] : [...deferredToolParts, ...parts])
            : parts;
          deferredToolParts = [];
          messages.push({ role: "user", content: packParts(combined) });
        }
      } else if (!pending.length && deferredToolParts.length) {
        messages.push({ role: "user", content: packParts(deferredToolParts) });
        deferredToolParts = [];
      }
    }
  }
  need(!pending.length, "No usable messages or missing tool results.");
  if (deferredToolParts.length) messages.push({ role: "user", content: packParts(deferredToolParts) });
  need(messages.length > 0, "No usable messages or missing tool results.");
  return messages;
}

function toOpenAI(request, model, stream, effort = "", opts = {}) {
  need(object(request), "Expected a Gemini request object.");
  const body = { model, messages: toMessages(request), stream };
  const g = field(request, "generationConfig", "generation_config") ?? {};
  need(object(g), "Invalid generation configuration.");
  const count = field(g, "candidateCount", "candidate_count");
  need(count == null || count === 1 || count === 0, "Only one candidate is supported.");
  const max = field(g, "maxOutputTokens", "max_output_tokens");
  if (Number.isInteger(max) && max > 0) body.max_tokens = max;
  if (Number.isFinite(g.temperature)) body.temperature = g.temperature;
  const topP = field(g, "topP", "top_p");
  if (Number.isFinite(topP)) body.top_p = topP;
  const stop = field(g, "stopSequences", "stop_sequences");
  if (Array.isArray(stop) && stop.length) {
    need(stop.length <= 4 && stop.every((s) => typeof s === "string" && s), "Chat Completions supports at most four nonempty stop sequences.");
    body.stop = stop;
  }
  const mime = field(g, "responseMimeType", "response_mime_type");
  if (mime === "application/json") {
    const spec = field(g, "responseJsonSchema", "response_json_schema") ?? field(g, "responseSchema", "response_schema");
    body.response_format = spec == null ? { type: "json_object" } :
      { type: "json_schema", json_schema: { name: "gemini_response", schema: schema(spec) } };
  }
  // 不把 agy 默认给自带 Gemini 模型塞的 thinkingConfig 转发成 reasoning_effort：
  // gpt-4o / deepseek-chat / Ollama 等非推理模型及常见兼容代理收到该字段会直接 HTTP 400。
  // 仅当用户在界面显式选了思考强度（经本机转发层对应的 per-effort 一次性密钥识别）时才透传 reasoning_effort。
  const eff = normalizeEffort(effort);
  if (eff) body.reasoning_effort = eff;

  const declarations = [];
  need(request.tools == null || Array.isArray(request.tools), "Invalid tools.");
  for (const group of request.tools ?? []) {
    need(object(group), "Invalid tools.");
    const fs = field(group, "functionDeclarations", "function_declarations");
    if (fs == null) {
      // 忽略 Gemini 内置工具（如 googleSearch / urlContext），避免把整轮普通对话直接 400 拦死
      continue;
    }
    need(Array.isArray(fs), "Invalid function declarations.");
    declarations.push(...fs);
  }
  if (declarations.length) {
    const names = new Set();
    body.tools = declarations.map((f) => {
      need(typeof f?.name === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(f.name) && !names.has(f.name), "Invalid or duplicate tool name.");
      names.add(f.name);
      const p = field(f, "parametersJsonSchema", "parameters_json_schema") ?? f.parameters;
      return { type: "function", function: { name: f.name, ...(typeof f.description === "string" && { description: f.description }),
        parameters: p == null ? { type: "object", properties: {} } : schema(p) } };
    });
    const tc = field(request, "toolConfig", "tool_config");
    const fc = field(tc, "functionCallingConfig", "function_calling_config") ?? {};
    const mode = fc.mode ?? "AUTO";
    need(["AUTO", "ANY", "NONE", "MODE_UNSPECIFIED"].includes(mode), "Unsupported function calling mode.");
    const allow = field(fc, "allowedFunctionNames", "allowed_function_names");
    // 不变量 ①：先基于完整声明集合校验 allowedFunctionNames，再做策略裁剪
    if (allow != null) {
      need(Array.isArray(allow) && allow.every((n) => names.has(n)), "Invalid allowed function names.");
      if (allow.length && mode !== "NONE") body.tools = body.tools.filter((t) => allow.includes(t.function.name));
    }
    // 第二层防套娃零往返裁剪：swarm worker 保留 swarm（由 Layer-1 hooks 精准拦截 swarm.add）并剥离其余派生工具；
    // 其他子节点（workflow / subagent）移除全部派生工具；根会话按策略 A 默认移除 run_workflow（可由开关放行）。
    // 不变量 ②：历史 contents 中已出现过的工具名一律保留，避免上游因历史消息引用未知工具而报 HTTP 400。
    if (opts.pruneTools !== false) {
      const roleInfo = classifyAgentRole(request, names);
      const allowWorkflow = opts.allowWorkflow === true;
      const toPrune = roleInfo.isSwarmWorker
        ? SWARM_WORKER_PRUNED_TOOLS
        : (roleInfo.isChild
          ? CHILD_PRUNED_TOOLS
          : (!allowWorkflow ? new Set([ROOT_WORKFLOW_TOOL]) : null));
      if (toPrune) {
        const usedInHistory = usedToolNamesOf(request);
        body.tools = body.tools.filter((t) => {
          const name = t.function.name;
          return !toPrune.has(name) || usedInHistory.has(name);
        });
      }
    }
    if (!body.tools.length) {
      delete body.tools;
    } else {
      if (mode === "NONE") body.tool_choice = "none";
      if (mode === "ANY") body.tool_choice = body.tools.length === 1 ?
        { type: "function", function: { name: body.tools[0].function.name } } : "required";
    }
  }
  if (stream) body.stream_options = { include_usage: true };
  return body;
}

// ── OpenAI 回复 → Gemini 回复 ─────────────────────────────────────────
function usageOf(u) {
  if (!object(u)) return undefined;
  const out = {};
  for (const [key, n] of Object.entries({ promptTokenCount: u.prompt_tokens, candidatesTokenCount: u.completion_tokens,
    totalTokenCount: u.total_tokens, cachedContentTokenCount: u.prompt_tokens_details?.cached_tokens,
    thoughtsTokenCount: u.completion_tokens_details?.reasoning_tokens })) {
    if (Number.isSafeInteger(n) && n >= 0) out[key] = n;
  }
  if (out.thoughtsTokenCount && out.candidatesTokenCount >= out.thoughtsTokenCount) out.candidatesTokenCount -= out.thoughtsTokenCount;
  if (out.totalTokenCount == null && out.promptTokenCount != null && out.candidatesTokenCount != null) {
    out.totalTokenCount = out.promptTokenCount + out.candidatesTokenCount + (out.thoughtsTokenCount ?? 0);
  }
  return Object.keys(out).length ? out : undefined;
}

function candidate(parts, finishReason, usage) {
  return {
    candidates: [{ index: 0, ...(parts.length ? { content: { role: "model", parts } } : {}), ...(finishReason && { finishReason }) }],
    ...(usage && { usageMetadata: usage }),
  };
}

function extractDeltaContent(raw) {
  if (raw == null) return "";
  if (typeof raw === "string") return raw;
  if (Array.isArray(raw)) {
    let text = "";
    for (const item of raw) {
      if (typeof item === "string") text += item;
      else if (object(item) && typeof item.text === "string") text += item.text;
    }
    return text;
  }
  throw new BadCompletion("Invalid Chat Completions response.");
}

function collect(apiKey = "") {
  const tools = new Map();
  let reason, usage, sawContent = false;
  return {
    push(value, streaming) {
      upstreamOk(object(value));
      if (value.error != null) {
        const rawMsg = typeof value.error === "string"
          ? value.error
          : (value.error?.message || value.error?.code || "Upstream returned an error.");
        const clean = redactKey(rawMsg, apiKey).replace(/\s+/g, " ").trim().slice(0, 240) || "Upstream returned an error.";
        throw new BadCompletion(`Upstream error: ${clean}`);
      }
      upstreamOk(Array.isArray(value.choices) && value.choices.length <= 1);
      usage = usageOf(value.usage) ?? usage;
      const c = value.choices[0];
      if (c == null && !value.choices.length) {
        // Azure OpenAI / OpenRouter / NewAPI 会在 SSE 开头或末尾发空 choices 帧（可能不带 usage）
        upstreamOk(streaming);
        return [];
      }
      upstreamOk(object(c) && (c.index == null || c.index === 0));
      const d = streaming ? c.delta : c.message;
      upstreamOk(object(d));
      const parts = [];
      const thought = d.reasoning_content ?? d.reasoning ?? d.thinking?.content;
      if (typeof thought === "string" && thought) { sawContent = true; parts.push({ text: thought, thought: true }); }
      const content = extractDeltaContent(d.content);
      if (content) { sawContent = true; parts.push({ text: content }); }
      if (d.tool_calls != null) {
        upstreamOk(Array.isArray(d.tool_calls));
        for (const [i, t] of d.tool_calls.entries()) {
          const slot = t?.index ?? i;
          upstreamOk(object(t) && Number.isInteger(slot) && slot >= 0 && slot < 256);
          const f = t.function ?? {};
          upstreamOk(object(f));
          const tool = tools.get(slot) ?? { args: "" };
          if (t.id != null) {
            upstreamOk(typeof t.id === "string" && t.id.length <= 256);
            if (t.id) {
              upstreamOk(!tool.id || t.id === tool.id);
              tool.id = t.id;
            }
          }
          upstreamOk(f.name == null || typeof f.name === "string");
          upstreamOk(f.arguments == null || typeof f.arguments === "string");
          if (f.name) tool.name = (tool.name ?? "") + f.name;
          if (f.arguments) tool.args += f.arguments;
          upstreamOk((tool.name?.length ?? 0) <= 64 && tool.args.length <= MAX_TOOL_ARGS);
          tools.set(slot, tool);
        }
      }
      if (c.finish_reason != null && c.finish_reason !== "") {
        upstreamOk(typeof c.finish_reason === "string");
        reason = own(FINISH_REASON_MAP, c.finish_reason) ? FINISH_REASON_MAP[c.finish_reason] : "OTHER";
      }
      return parts;
    },
    finish(seenChunk = false) {
      if (!reason) {
        // 少数代理/本地模型流末尾只发 [DONE] 漏发 finish_reason：只要已收到有效数据就回落 STOP
        upstreamOk(seenChunk || sawContent || tools.size > 0 || usage != null);
        reason = "STOP";
      }
      const entries = [...tools.entries()].sort(([a], [b]) => a - b);
      const seen = new Set();
      for (const [, f] of entries) {
        if (f.id) {
          upstreamOk(!seen.has(f.id));
          seen.add(f.id);
        }
      }
      let synthSeq = 0;
      const parts = entries.map(([slot, f]) => {
        let args;
        try { args = JSON.parse(f.args || "{}"); } catch { throw new BadCompletion("Invalid tool arguments JSON."); }
        let id = f.id;
        if (!id) {
          do { id = `call_${slot}_${++synthSeq}`; } while (seen.has(id));
          seen.add(id);
        }
        upstreamOk(f.name && object(args) && /^[A-Za-z0-9_-]{1,64}$/.test(f.name));
        return { functionCall: { id, name: f.name, args } };
      });
      return { parts, reason, usage };
    },
  };
}

// ── 本机 HTTP 入口 ────────────────────────────────────────────────────
function json(res, status, body) {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" });
  res.end(JSON.stringify(body));
}
function authenticate(req, url, routesByKey) {
  const token = req.headers["x-goog-api-key"];
  if (url.searchParams.has("key") || typeof token !== "string" || !LOCAL_KEY.test(token)) return null;
  const buf = Buffer.from(token, "ascii");
  let matched = null;
  for (const [key, route] of routesByKey.entries()) {
    const keyBuf = Buffer.from(key, "ascii");
    if (keyBuf.length === buf.length && crypto.timingSafeEqual(buf, keyBuf)) matched = route;
  }
  return matched;
}
function readJson(req, signal) {
  const declared = Number(req.headers["content-length"]);
  if (Number.isFinite(declared) && declared > MAX_BODY) throw new HttpError(413, "Request is too large.");
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0, settled = false;
    const cleanup = () => {
      if (signal) signal.removeEventListener("abort", onAbort);
      req.off("data", onData);
      req.off("end", onEnd);
      req.off("error", onErr);
      req.off("aborted", onAbort);
    };
    const fail = (err) => {
      if (settled) return;
      settled = true;
      chunks.length = 0;
      cleanup();
      reject(err);
    };
    const onAbort = () => fail(new Error("aborted"));
    const onErr = (err) => fail(err);
    const onData = (chunk) => {
      if (settled) return;
      size += chunk.length;
      if (size > MAX_BODY) { fail(new HttpError(413, "Request is too large.")); return; }
      chunks.push(chunk);
    };
    const onEnd = () => {
      if (settled) return;
      settled = true;
      cleanup();
      try {
        resolve(JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(Buffer.concat(chunks, size))));
      } catch { reject(new BadRequest("Invalid JSON.")); }
    };
    if (signal?.aborted) { onAbort(); return; }
    if (signal) signal.addEventListener("abort", onAbort, { once: true });
    req.on("data", onData);
    req.on("end", onEnd);
    req.on("error", onErr);
    req.on("aborted", onAbort);
  });
}

function makeDecompressor(headers) {
  const raw = String(headers?.["content-encoding"] || "");
  const tokens = raw.split(",").map((s) => s.trim().toLowerCase()).filter((s) => s && s !== "identity");
  if (!tokens.length) return null;
  const decs = [];
  for (let i = tokens.length - 1; i >= 0; i--) {
    const enc = tokens[i];
    if (enc === "gzip" || enc === "x-gzip") decs.push(zlib.createGunzip());
    else if (enc === "deflate") decs.push(zlib.createInflate());
    else if (enc === "br") decs.push(zlib.createBrotliDecompress());
    else {
      for (const d of decs) if (!d.destroyed) d.destroy();
      throw new BadCompletion("Unsupported Content-Encoding.");
    }
  }
  return decs;
}

/** 包装上游响应流，确保 abort / 上游 RST / 提前退出时解压流同步销毁，不挂死 for-await 也不泄露 ACTIVE */
function wrapUpstreamBody(result, signal) {
  let decs;
  try {
    decs = makeDecompressor(result.headers);
  } catch (err) {
    if (!result.destroyed) result.destroy();
    throw err;
  }
  const onAbort = () => {
    if (!result.destroyed) result.destroy();
    if (decs) for (const d of decs) if (!d.destroyed) d.destroy(new Error("aborted"));
  };
  signal.addEventListener("abort", onAbort, { once: true });
  result.on("error", (err) => {
    if (decs) for (const d of decs) if (!d.destroyed) d.destroy(err);
  });
  let body = result;
  if (decs) {
    result.on("close", () => {
      if (!result.complete) {
        for (const d of decs) if (!d.destroyed) d.destroy(new Error("Upstream connection closed prematurely."));
      }
    });
    let prev = result;
    for (const d of decs) {
      d.on("error", (err) => {
        if (!result.destroyed) result.destroy();
        for (const other of decs) if (other !== d && !other.destroyed) other.destroy(err);
      });
      prev = prev.pipe(d);
    }
    body = decs[decs.length - 1];
  }
  if (signal.aborted) onAbort();
  else if (decs && (result.errored || (result.destroyed && !result.complete))) {
    const err = result.errored || new Error("Upstream connection closed prematurely.");
    for (const d of decs) if (!d.destroyed) d.destroy(err);
  }
  const cleanup = () => {
    signal.removeEventListener("abort", onAbort);
    if (decs) for (const d of decs) if (!d.destroyed) d.destroy();
    if (!result.readableEnded && !result.destroyed) result.destroy();
  };
  return { body, cleanup };
}

/** 正常收尾后短排空残留尾字节（如 chunked `0\r\n\r\n`），确保 keep-alive 套接字完整归还连接池而不被过早销毁 */
function drainUpstreamForReuse(result, body, signal, timeoutMs = UPSTREAM_DRAIN_REUSE_MS) {
  if (!result || result.readableEnded || result.destroyed || signal?.aborted) return Promise.resolve();
  return new Promise((resolve) => {
    let bytes = 0;
    let finished = false;
    const finish = (destroy) => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      signal?.removeEventListener("abort", onAbort);
      result.off("data", onData);
      result.off("end", onEnd);
      result.off("close", onEnd);
      result.off("error", onEnd);
      if (destroy && !result.destroyed) result.destroy();
      resolve();
    };
    const onAbort = () => finish(true);
    const onData = (chunk) => {
      bytes += chunk.length;
      if (bytes > UPSTREAM_DRAIN_REUSE_MAX_BYTES) finish(true);
    };
    const onEnd = () => finish(false);
    const timer = setTimeout(() => finish(true), timeoutMs);
    timer.unref?.();
    signal?.addEventListener("abort", onAbort, { once: true });
    result.on("data", onData);
    result.once("end", onEnd);
    result.once("close", onEnd);
    result.once("error", onEnd);
    if (body && body !== result && !body.destroyed) body.resume();
    result.resume();
  });
}

/** 读取一小段上游非 200 错误体并脱敏（用于日志、提示与 400 参数降级识别） */
async function readErrorSnippet(result, apiKey, signal) {
  const chunks = [];
  let size = 0;
  let cleanup = () => { if (!result.readableEnded && !result.destroyed) result.destroy(); };
  try {
    const wrapped = wrapUpstreamBody(result, signal);
    cleanup = wrapped.cleanup;
    const iter = typeof wrapped.body.iterator === "function"
      ? wrapped.body.iterator({ destroyOnReturn: false })
      : wrapped.body;
    for await (const chunk of iter) {
      const needBytes = MAX_ERR_BODY - size;
      if (needBytes <= 0) break;
      chunks.push(chunk.length > needBytes ? chunk.subarray(0, needBytes) : chunk);
      size += Math.min(chunk.length, needBytes);
      if (size >= MAX_ERR_BODY) break;
    }
  } catch { /* 读取上游错误体失败时按空处理，不覆盖原状态码 */ }
  finally { cleanup(); }
  const raw = Buffer.concat(chunks, size).toString("utf8").trim();
  let msg = raw;
  try {
    const parsed = JSON.parse(raw);
    msg = parsed?.error?.message || parsed?.message || parsed?.msg || (typeof parsed?.error === "string" ? parsed.error : raw);
  } catch { /* 非 JSON 错误体直接取纯文本 */ }
  const detail = redactKey(String(msg || ""), apiKey).replace(/\s+/g, " ").trim();
  return { detail, snippet: detail.slice(0, 240) };
}

/** 从上游 400 报错文本里提取模型允许的最大输出 token 上限（无法确定时返回 null，由调用方省略字段交上游默认） */
function extractMaxTokenCap(s, currentVal) {
  const patterns = [
    /\[\s*1\s*,\s*(\d{2,7})\s*\]/,
    /(?:<=|less than or equal to|at most|not exceed|cannot exceed|exceeds?(?:\s+the\s+maximum(?:\s+allowed)?)?|(?:cannot|must not)\s+be\s+greater\s+than|up to|maximum(?: allowed)?(?: number of)?(?: output| completion)? tokens?(?: is| of)?|max(?:imum)?(?: value)?(?: is| of)?|limit(?: is| of)?)\s*[:=]?\s*(\d{2,7})\b/,
    /(?:超过|超出|不能超过|最大(?:值|限制)?(?:为|是)?|上限(?:为|是)?)\s*[:：=]?\s*(\d{2,7})\b/,
    /\b\d{2,7}\)?\s*>\s*(\d{2,7})\b/,
    /\bbetween\s+\d+\s+and\s+(\d{2,7})\b/,
  ];
  for (const re of patterns) {
    const m = re.exec(s);
    if (!m) continue;
    const cap = Number(m[1]);
    if (Number.isInteger(cap) && cap >= 64 && cap < currentVal) return cap;
  }
  return null;
}

/** 针对已知 400 参数差异做无损兼容降级（推理模型的 max_completion_tokens / max_tokens 超限 / temperature / top_p、旧代理的 stream_options）；
 *  绝不静默丢弃用户显式请求的 reasoning_effort，免得以为在跑高思考实际已失效。 */
function fallbackOpenAiBody(body, errSnippet) {
  const s = String(errSnippet || "").toLowerCase();
  let changed = false;
  const next = { ...body };
  let convertedMaxTokens = false;
  if ("max_tokens" in next && /max_completion_tokens/.test(s)) {
    next.max_completion_tokens = next.max_tokens;
    delete next.max_tokens;
    changed = true;
    convertedMaxTokens = true;
  }
  const tokKey = "max_completion_tokens" in next ? "max_completion_tokens" : ("max_tokens" in next ? "max_tokens" : null);
  const mentionsTokField = /\b(?:max_tokens|max_completion_tokens|max_output_tokens)\b/.test(s)
    || /\b(?:completion|output)\s+tokens?\b/.test(s);
  const mentionsLimit = /(?:too large|exceed(?:s|ed)?|above maximum|maximum|at most|must be\s*(?:<=|less than|at most|between)|between\s+\d+\s+and\s+\d+|valid range|range\s*(?:is|of)?\s*\[|cannot be greater|greater than|out of range|<=|less than or equal|reduce the length of the messages or completion|超过|超出|大于|上限|最大|不能超过|范围)/.test(s);
  if (tokKey && !convertedMaxTokens && mentionsTokField && mentionsLimit) {
    const curVal = Number(next[tokKey]);
    const cap = Number.isInteger(curVal) ? extractMaxTokenCap(s, curVal) : null;
    if (cap != null) next[tokKey] = cap;
    else delete next[tokKey];
    changed = true;
  }
  if ("stream_options" in next && /stream_options/.test(s)) {
    delete next.stream_options;
    changed = true;
  }
  if ("temperature" in next && /\btemperature\b/.test(s) && /(?:unsupported|not supported|does not support|only the default|cannot be|must be 1|disallowed|forbidden)/.test(s)) {
    delete next.temperature;
    changed = true;
  }
  if ("top_p" in next && /\btop_p\b/.test(s) && /(?:unsupported|not supported|does not support|only the default|cannot be|must be 1|disallowed|forbidden)/.test(s)) {
    delete next.top_p;
    changed = true;
  }
  return changed ? next : null;
}

const UPSTREAM_KEEPALIVE_MS = 15_000;
const UPSTREAM_MAX_SOCKETS = Math.max(16, MAX_OPENAI_MAX_CONCURRENCY);
const UPSTREAM_MAX_FREE_SOCKETS = 6;
const UPSTREAM_DRAIN_REUSE_MS = 50;
const UPSTREAM_DRAIN_REUSE_MAX_BYTES = 4096;
const STALE_SOCKET_ERROR_CODES = new Set([
  "ECONNRESET",
  "EPIPE",
  "ETIMEDOUT",
  "ERR_HTTP_SOCKET_EOF",
]);

function makeUpstreamAgent(AgentCtor) {
  const agent = new AgentCtor({
    keepAlive: true,
    keepAliveMsecs: UPSTREAM_KEEPALIVE_MS,
    maxSockets: UPSTREAM_MAX_SOCKETS,
    maxFreeSockets: UPSTREAM_MAX_FREE_SOCKETS,
    scheduling: "lifo",
  });
  agent.on("free", (socket) => {
    try { socket.unref?.(); } catch { /* 忽略已关闭套接字的 unref 异常 */ }
  });
  return agent;
}

let UPSTREAM_AGENTS = null; // 独立隔离的 http/https keep-alive 连接池（绝不复用 globalAgent、忽略代理环境变量）
let upstreamAgentGen = 0;
function getUpstreamAgent(protocol) {
  if (!UPSTREAM_AGENTS) {
    UPSTREAM_AGENTS = {
      http: makeUpstreamAgent(http.Agent),
      https: makeUpstreamAgent(https.Agent),
    };
  }
  return protocol === "https:" ? UPSTREAM_AGENTS.https : UPSTREAM_AGENTS.http;
}
export function destroyUpstreamAgents() {
  upstreamAgentGen++;
  const cur = UPSTREAM_AGENTS;
  UPSTREAM_AGENTS = null;
  if (!cur) return;
  try { cur.http.destroy(); } catch { /* 忽略清理异常 */ }
  try { cur.https.destroy(); } catch { /* 忽略清理异常 */ }
}

function isStaleSocketError(err) {
  if (!err) return false;
  if (typeof err.code === "string" && STALE_SOCKET_ERROR_CODES.has(err.code)) return true;
  const msg = typeof err.message === "string" ? err.message.toLowerCase() : "";
  return msg === "socket hang up" || msg.includes("socket hang up");
}

// 只连用户填的那个地址：忽略代理环境变量、不跟随重定向、不把本地密钥带去别处。
function callUpstreamOnce(url, conn, data, signal, usePool) {
  if (signal?.aborted) {
    const err = new Error("aborted");
    err.code = "ABORT_ERR";
    return Promise.reject({ err, reusedSocket: false });
  }
  const client = url.protocol === "https:" ? https : http;
  const agent = usePool ? getUpstreamAgent(url.protocol) : false;
  return new Promise((resolve, reject) => {
    let settled = false;
    const req = client.request({
      hostname: url.hostname.replace(/^\[|\]$/g, ""),
      port: url.port || (url.protocol === "https:" ? 443 : 80),
      path: url.pathname + url.search,
      method: "POST",
      agent,
      signal,
      headers: {
        authorization: `Bearer ${conn.apiKey}`,
        "content-type": "application/json",
        "content-length": data.length,
        accept: "application/json, text/event-stream",
        "accept-encoding": "identity",
      },
    }, (res) => {
      settled = true;
      res.on("error", () => { /* 防止响应头到达至 wrapUpstreamBody 挂载间隙产生未捕获 error */ });
      resolve(res);
    });
    req.on("error", (err) => {
      if (!settled) {
        settled = true;
        reject({ err, reusedSocket: req.reusedSocket === true });
      }
      // 响应头到达后的网络错误由响应流接管，避免未捕获 error 事件
    });
    req.end(data);
  });
}

async function callUpstream(conn, bodyOrBuf, signal) {
  const url = new URL(chatUrl(conn.baseUrl));
  const data = Buffer.isBuffer(bodyOrBuf) ? bodyOrBuf : Buffer.from(JSON.stringify(bodyOrBuf), "utf8");
  const poolGen = upstreamAgentGen;
  try {
    return await callUpstreamOnce(url, conn, data, signal, true);
  } catch (failure) {
    const err = failure && Object.hasOwn(failure, "err") ? failure.err : failure;
    const reusedSocket = Boolean(failure && failure.reusedSocket === true);
    // 仅当复用了池中空闲连接、响应头尚未到达、未中止、连接池未被主动销毁且属于半关闭/陈旧连接传输错误时，用全新连接重试一次
    if (reusedSocket && poolGen === upstreamAgentGen && !signal?.aborted && isStaleSocketError(err)) {
      const reason = redactKey(err?.code || err?.message || "socket closed", conn.apiKey);
      log(`[openai] 复用的上游 keep-alive 连接已失效（${reason}），使用新连接重试一次`);
      try {
        return await callUpstreamOnce(url, conn, data, signal, false);
      } catch (retryFailure) {
        throw (retryFailure && Object.hasOwn(retryFailure, "err") ? retryFailure.err : retryFailure);
      }
    }
    throw err;
  }
}

async function writeFrame(res, signal, parts, reason, usage) {
  if (signal.aborted || res.destroyed || res.writableEnded) throw new Error("aborted");
  if (!res.headersSent) {
    res.writeHead(200, { "content-type": "text/event-stream; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" });
    res.socket?.setNoDelay?.(true);
  }
  const buf = Buffer.from(`data: ${JSON.stringify(candidate(parts, reason, usage))}\n\n`);
  if (!res.write(buf)) {
    if (signal.aborted || res.destroyed || res.writableEnded) throw new Error("aborted");
    await new Promise((resolve, reject) => {
      let settled = false;
      const cleanup = () => {
        clearInterval(t);
        res.off("drain", done);
        res.off("close", aborted);
        res.off("error", aborted);
        signal.removeEventListener("abort", aborted);
      };
      const done = () => {
        if (settled) return;
        settled = true;
        cleanup();
        resolve();
      };
      const aborted = () => {
        if (settled) return;
        settled = true;
        cleanup();
        reject(new Error("aborted"));
      };
      const t = setInterval(() => {
        if (signal.aborted || res.destroyed || res.writableEnded) aborted();
        else if (res.writableLength === 0) done();
      }, 200);
      t.unref?.();
      res.once("drain", done);
      res.once("close", aborted);
      res.once("error", aborted);
      signal.addEventListener("abort", aborted, { once: true });
    });
  }
}

async function translate(response, res, stream, signal, apiKey) {
  const state = collect(apiKey);
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let buffer = "", kind, done = false, seen = false;
  const all = [];
  const write = async (parts) => {
    if (!parts.length) return;
    if (stream) await writeFrame(res, signal, parts);
    else all.push(...parts);
  };
  async function consumeSse() {
    for (;;) {
      const end = /\r?\n\r?\n/.exec(buffer);
      if (!end) break;
      if (end.index > MAX_FRAME) throw new BadCompletion("Oversized completion event.");
      const frame = buffer.slice(0, end.index);
      buffer = buffer.slice(end.index + end[0].length);
      const data = frame.split(/\r?\n/).filter((l) => l.startsWith("data:")).map((l) => l.slice(5).replace(/^ /, "")).join("\n");
      if (!data) continue;
      if (data.trim() === "[DONE]") { done = true; break; }
      seen = true;
      await write(state.push(parseResult(data), true));
    }
    if (buffer.length > MAX_FRAME) throw new BadCompletion("Oversized completion event.");
  }
  let total = 0;
  const iter = typeof response.iterator === "function"
    ? response.iterator({ destroyOnReturn: false })
    : response;
  for await (const chunk of iter) {
    total += chunk.length;
    if ((!stream || kind === "json") && total > MAX_RESULT) throw new BadCompletion("Oversized completion.");
    buffer += decoder.decode(chunk, { stream: true });
    if (!kind) {
      buffer = buffer.trimStart();
      if (buffer.startsWith("{")) kind = "json";
      else if (/^(?:data:|event:|id:|retry:|:)/.test(buffer)) kind = "sse";
      else if (total > 1024) throw new BadCompletion("Unexpected completion body.");
    }
    if (kind === "sse") await consumeSse();
    if (done) break;
  }
  if (done && response.complete && !response.readableEnded && !response.destroyed) {
    response.resume();
  }
  if (kind === "json") {
    seen = true;
    await write(state.push(parseResult(buffer + decoder.decode()), false));
  } else if (!done) {
    buffer += decoder.decode();
    // 兼容尾帧后缺少空行（如直接 `data: [DONE]\n` 结束连接）的上游
    if (buffer.trim()) {
      buffer += "\n\n";
      await consumeSse();
    }
    if (!seen || buffer.trim()) throw new BadCompletion("Incomplete completion stream.");
  }
  const final = state.finish(seen);
  if (stream) {
    await writeFrame(res, signal, final.parts, final.reason, final.usage);
    res.end();
  } else json(res, 200, candidate([...all, ...final.parts], final.reason, final.usage));
}
function parseResult(text) {
  try { return JSON.parse(text); } catch { throw new BadCompletion("Invalid completion JSON."); }
}

// ── Per-Ingress 异步排队调度器（Pre-Read 闸门 + 主会话优先防饥饿 + 429/503 冷却 + 原地热更新）──
export function createBridgeLimiter(opts = {}) {
  let maxActive = normalizeMaxConcurrency(opts.maxActive);
  const maxQueue = Number.isInteger(opts.maxQueue) && opts.maxQueue >= 0 ? opts.maxQueue : DEFAULT_MAX_QUEUE;
  const maxQueueBytes = Number.isFinite(opts.maxQueueBytes) && opts.maxQueueBytes > 0 ? opts.maxQueueBytes : DEFAULT_MAX_QUEUE_BYTES;
  const queueTimeoutMs = Number.isFinite(opts.queueTimeoutMs) && opts.queueTimeoutMs > 0 ? opts.queueTimeoutMs : DEFAULT_QUEUE_TIMEOUT_MS;
  const cooldownBaseMs = Number.isFinite(opts.cooldownBaseMs) && opts.cooldownBaseMs >= 0 ? opts.cooldownBaseMs : DEFAULT_COOLDOWN_BASE_MS;
  const cooldownMaxJitterMs = Number.isFinite(opts.cooldownMaxJitterMs) && opts.cooldownMaxJitterMs >= cooldownBaseMs
    ? opts.cooldownMaxJitterMs
    : Math.max(cooldownBaseMs, DEFAULT_COOLDOWN_MAX_JITTER_MS);
  const cooldownCapMs = Number.isFinite(opts.cooldownCapMs) && opts.cooldownCapMs >= cooldownBaseMs
    ? opts.cooldownCapMs
    : Math.max(cooldownMaxJitterMs, DEFAULT_COOLDOWN_CAP_MS);
  const now = typeof opts.now === "function" ? opts.now : () => Date.now();
  const rand = typeof opts.rand === "function" ? opts.rand : () => Math.random();

  let active = 0;
  let reading = 0;
  let readingQueuedCount = 0;
  let readingQueuedBytes = 0;
  let queuedBytes = 0;
  let highStreak = 0;
  let consecutiveThrottles = 0;
  let cooldownUntil = 0;
  let cooldownTimer = null;
  let closed = false;

  const highQueue = [];   // priority === 0（主会话交互 / 标题生成）
  const normalQueue = []; // priority === 1（子代理 / workflow / swarm）

  const totalQueued = () => highQueue.length + normalQueue.length;
  const maxReaders = () => maxActive + 4;

  function makeRelease() {
    let done = false;
    return () => {
      if (done) return;
      done = true;
      if (active > 0) active--;
      pump();
    };
  }

  function armCooldownTimer() {
    if (closed || cooldownTimer) return;
    const rem = cooldownUntil - now();
    if (rem <= 0) return;
    cooldownTimer = setTimeout(() => {
      cooldownTimer = null;
      pump();
    }, rem);
    cooldownTimer.unref?.();
  }

  function removeWaiter(w) {
    if (w.settled) return false;
    w.settled = true;
    const q = w.priority === 0 ? highQueue : normalQueue;
    const idx = q.indexOf(w);
    if (idx >= 0) q.splice(idx, 1);
    queuedBytes = Math.max(0, queuedBytes - w.bytes);
    if (w.timer) { clearTimeout(w.timer); w.timer = null; }
    if (w.signal && w.onAbort) w.signal.removeEventListener("abort", w.onAbort);
    return true;
  }

  function pickNextWaiter() {
    if (highQueue.length && normalQueue.length) {
      if (highStreak >= 2) {
        highStreak = 0;
        return normalQueue.shift();
      }
      highStreak++;
      return highQueue.shift();
    }
    if (highQueue.length) {
      highStreak = Math.min(highStreak + 1, 2);
      return highQueue.shift();
    }
    if (normalQueue.length) {
      highStreak = 0;
      return normalQueue.shift();
    }
    return null;
  }

  function pump() {
    if (closed) return;
    if (now() < cooldownUntil) {
      if (totalQueued() > 0) armCooldownTimer();
      return;
    }
    while (active < maxActive && totalQueued() > 0) {
      const w = pickNextWaiter();
      if (!w || w.settled) continue;
      w.settled = true;
      queuedBytes = Math.max(0, queuedBytes - w.bytes);
      if (w.timer) { clearTimeout(w.timer); w.timer = null; }
      if (w.signal && w.onAbort) w.signal.removeEventListener("abort", w.onAbort);
      if (w.signal?.aborted) continue;
      active++;
      w.resolve(makeRelease());
    }
  }

  function enterRead(estBytes = 0) {
    if (closed) throw new HttpError(503, "Local bridge closed.");
    const bytes = Number.isFinite(estBytes) && estBytes > 0 ? estBytes : 0;
    if (reading >= maxReaders()) {
      throw new HttpError(429, "Too many concurrent incoming requests to the local bridge.");
    }
    const willNeedQueue = (active + reading) >= maxActive || totalQueued() > 0 || now() < cooldownUntil;
    if (willNeedQueue) {
      if (totalQueued() + readingQueuedCount >= maxQueue) {
        throw new HttpError(429, "Local bridge queue is full.");
      }
      if (queuedBytes + readingQueuedBytes >= maxQueueBytes || queuedBytes + readingQueuedBytes + bytes > maxQueueBytes) {
        throw new HttpError(429, "Local bridge queue memory budget exceeded.");
      }
    }
    reading++;
    if (willNeedQueue) {
      readingQueuedCount++;
      readingQueuedBytes += bytes;
    }
    let left = false;
    return () => {
      if (left) return;
      left = true;
      if (reading > 0) reading--;
      if (willNeedQueue) {
        if (readingQueuedCount > 0) readingQueuedCount--;
        readingQueuedBytes = Math.max(0, readingQueuedBytes - bytes);
      }
    };
  }

  function acquire({ bytes = 0, priority = 0, signal = null } = {}) {
    if (closed) return Promise.reject(new HttpError(503, "Local bridge closed."));
    if (signal?.aborted) return Promise.reject(new Error("aborted"));
    const byteCost = Number.isFinite(bytes) && bytes > 0 ? bytes : 0;
    const prio = priority === 0 ? 0 : 1;
    if (active < maxActive && totalQueued() === 0 && now() >= cooldownUntil) {
      active++;
      return Promise.resolve(makeRelease());
    }
    if (totalQueued() >= maxQueue) {
      return Promise.reject(new HttpError(429, "Local bridge queue is full."));
    }
    if (queuedBytes + byteCost > maxQueueBytes) {
      return Promise.reject(new HttpError(429, "Local bridge queue memory budget exceeded."));
    }
    return new Promise((resolve, reject) => {
      const waiter = {
        bytes: byteCost,
        priority: prio,
        signal,
        settled: false,
        timer: null,
        onAbort: null,
        resolve,
        reject,
      };
      waiter.onAbort = () => {
        if (removeWaiter(waiter)) reject(new Error("aborted"));
      };
      if (signal) signal.addEventListener("abort", waiter.onAbort, { once: true });
      waiter.timer = setTimeout(() => {
        if (removeWaiter(waiter)) reject(new HttpError(504, "Local bridge queue wait timed out."));
      }, queueTimeoutMs);
      waiter.timer.unref?.();
      queuedBytes += byteCost;
      (prio === 0 ? highQueue : normalQueue).push(waiter);
      if (now() < cooldownUntil) armCooldownTimer();
      else pump();
    });
  }

  function noteUpstreamThrottle() {
    if (closed) return 0;
    consecutiveThrottles++;
    const jitterSpan = Math.max(0, cooldownMaxJitterMs - cooldownBaseMs);
    const expBase = cooldownBaseMs * (2 ** Math.min(consecutiveThrottles - 1, 4));
    const r = Math.max(0, Math.min(1, rand()));
    const jitter = Math.min(jitterSpan, Math.floor(r * (jitterSpan + 1)));
    const delay = Math.min(cooldownCapMs, expBase + jitter);
    cooldownUntil = Math.max(cooldownUntil, now() + delay);
    if (totalQueued() > 0) armCooldownTimer();
    return delay;
  }

  function noteUpstreamSuccess() {
    consecutiveThrottles = 0;
    cooldownUntil = 0;
    if (cooldownTimer) { clearTimeout(cooldownTimer); cooldownTimer = null; }
    pump();
  }

  function setMaxActive(n) {
    const next = normalizeMaxConcurrency(n);
    maxActive = next;
    pump();
    return maxActive;
  }

  function close() {
    if (closed) return;
    closed = true;
    if (cooldownTimer) { clearTimeout(cooldownTimer); cooldownTimer = null; }
    const all = [...highQueue, ...normalQueue];
    highQueue.length = 0;
    normalQueue.length = 0;
    queuedBytes = 0;
    for (const w of all) {
      if (w.settled) continue;
      w.settled = true;
      if (w.timer) { clearTimeout(w.timer); w.timer = null; }
      if (w.signal && w.onAbort) w.signal.removeEventListener("abort", w.onAbort);
      w.reject(new HttpError(503, "Local bridge closed."));
    }
  }

  function stats() {
    return {
      active,
      reading,
      queued: totalQueued(),
      highQueued: highQueue.length,
      normalQueued: normalQueue.length,
      queuedBytes,
      maxActive,
      maxQueue,
      maxQueueBytes,
      queueTimeoutMs,
      consecutiveThrottles,
      cooldownUntil,
      closed,
    };
  }

  return { enterRead, acquire, noteUpstreamThrottle, noteUpstreamSuccess, setMaxActive, close, stats };
}

async function handle(req, res, conn, routesByKey, limiter, activeStops = null) {
  const stop = new AbortController();
  const signal = stop.signal;
  if (activeStops) activeStops.add(stop);
  res.once("close", () => { if (!res.writableFinished) stop.abort(); });
  let upstreamTimer = null;
  let keepStopForDrain = false;
  try {
    const expectedHost = `${HOST}:${req.socket.localPort}`;
    if (req.socket.remoteAddress !== HOST || req.headers.host !== expectedHost || req.headers.origin || !req.url?.startsWith("/") || req.url.startsWith("//")) {
      throw new HttpError(403, "Only local CLI requests are accepted.");
    }
    const url = new URL(req.url, `http://${expectedHost}`);
    const route = authenticate(req, url, routesByKey);
    if (!route) throw new HttpError(401, "Invalid local bridge key.");
    const match = /^\/(?:v1beta|v1)\/models(?:\/(.+))?$/.exec(url.pathname);
    if (!match) throw new HttpError(404, "Unknown Gemini route.");
    let id;
    try { id = match[1] == null ? null : decodeURIComponent(match[1]); } catch { throw new BadRequest("Invalid Gemini model path."); }
    const modelInfo = (m) => ({ name: `models/${m}`, displayName: m, supportedGenerationMethods: ["generateContent", "streamGenerateContent"] });
    if (req.method === "GET") {
      const list = Array.isArray(conn.models) && conn.models.length ? conn.models : [conn.model];
      if (id == null) return json(res, 200, { models: list.map(modelInfo) });
      if (!list.includes(id)) throw new HttpError(404, "This model is not configured in the local bridge.");
      return json(res, 200, modelInfo(id));
    }
    const operation = /^(.*):(generateContent|streamGenerateContent)$/.exec(id ?? "");
    if (req.method !== "POST" || !operation) throw new HttpError(404, "Unknown Gemini route.");
    if (!operation[1] || operation[1].length > 200) throw new BadRequest("Invalid Gemini model path.");
    const stream = operation[2] === "streamGenerateContent";

    // Pre-Read 准入闸门：先判 Content-Length 超限 (413) 与队满 / 字节预算 / 并发读体上限 (429)，
    // 转换完成后只执行一次 Buffer.from(JSON.stringify(reqBody)) 并释放原始 Gemini 对象。
    const declared = Number(req.headers["content-length"]);
    if (Number.isFinite(declared) && declared > MAX_BODY) throw new HttpError(413, "Request is too large.");
    const estBytes = Number.isFinite(declared) && declared > 0 ? declared : 0;
    const leaveRead = limiter.enterRead(estBytes);
    let bodyBuf;
    let priority;
    try {
      const input = await readJson(req, signal);
      priority = classifyPriority(input);
      const reqBody = toOpenAI(input, route.model, stream, route.effort, { allowWorkflow: isOpenAiWorkflowAllowed(conn) });
      bodyBuf = Buffer.from(JSON.stringify(reqBody), "utf8");
    } finally {
      leaveRead();
    }
    if (signal.aborted) return;

    // 排队阶段不提前写响应头、走 queueTimeoutMs；拿到执行槽位后再启动 UPSTREAM_TIMEOUT_MS。
    const release = await limiter.acquire({ bytes: bodyBuf.length, priority, signal });
    try {
      if (signal.aborted) return;
      upstreamTimer = setTimeout(() => stop.abort(), UPSTREAM_TIMEOUT_MS);
      upstreamTimer.unref?.();
      let result = await callUpstream(conn, bodyBuf, signal);
      let parsedBody = null;
      for (let attempt = 0; attempt < 5 && result.statusCode === 400; attempt++) {
        const { detail, snippet } = await readErrorSnippet(result, conn.apiKey, signal);
        if (signal.aborted) return;
        if (parsedBody == null) parsedBody = JSON.parse(bodyBuf.toString("utf8"));
        const retryBody = fallbackOpenAiBody(parsedBody, detail);
        if (!retryBody) {
          log(`[openai] 上游返回 HTTP 400${snippet ? `：${snippet}` : ""}`);
          throw new HttpError(400, snippet
            ? `Chat Completions request failed (HTTP 400): ${snippet}`
            : "Chat Completions request failed (HTTP 400). Check the local bridge and its configured upstream.");
        }
        parsedBody = retryBody;
        bodyBuf = Buffer.from(JSON.stringify(parsedBody), "utf8");
        result = await callUpstream(conn, bodyBuf, signal);
      }
      if (result.statusCode !== 200) {
        const status = result.statusCode;
        if (status === 429 || status === 503) limiter.noteUpstreamThrottle();
        const { snippet } = await readErrorSnippet(result, conn.apiKey, signal);
        log(`[openai] 上游返回 HTTP ${status}${snippet ? `：${snippet}` : ""}`);
        const mapped = [400, 401, 402, 403, 404, 413, 429, 503, 504].includes(status) ? status : 502;
        throw new HttpError(mapped, snippet
          ? `Chat Completions request failed (HTTP ${status}): ${snippet}`
          : `Chat Completions request failed (HTTP ${status}). Check the local bridge and its configured upstream.`);
      }
      limiter.noteUpstreamSuccess();
      // 少数网关/CDN 不认 accept-encoding: identity，照样压缩；用可控包装解开并保证中断/退出不挂死
      const { body, cleanup } = wrapUpstreamBody(result, signal);
      let deferredDrain = false;
      try {
        await translate(body, res, stream, signal, conn.apiKey);
        if (!result.readableEnded && !result.destroyed && !signal.aborted) {
          // 响应已通过 res.end() 交付给客户端：立刻释放并发槽位，残留尾字节（如 gzip 尾帧或 chunked 0\r\n\r\n）
          // 在后台短排空（≤50ms / ≤4KB）后归还连接池或销毁，避免客户端收尾后仍占用 active 槽位
          deferredDrain = true;
          keepStopForDrain = true;
          clearTimeout(upstreamTimer);
          upstreamTimer = null;
          release();
          drainUpstreamForReuse(result, body, signal).finally(() => {
            cleanup();
            if (activeStops) activeStops.delete(stop);
          });
        }
      } finally {
        if (!deferredDrain) cleanup();
      }
    } finally {
      clearTimeout(upstreamTimer);
      upstreamTimer = null;
      release();
    }
  } catch (err) {
    if (res.destroyed || signal.aborted) return;
    if (res.headersSent) { res.destroy(); return; }
    res.setHeader("connection", "close");
    req.resume();
    const status = err instanceof HttpError ? err.status : err instanceof BadRequest ? 400 : err instanceof BadCompletion ? 502 : 502;
    const message = err instanceof HttpError || err instanceof BadRequest || err instanceof BadCompletion ? err.message :
      "The local bridge connection failed.";
    json(res, status, { error: { code: status, status: ERRORS[status], message } });
  } finally {
    if (upstreamTimer) clearTimeout(upstreamTimer);
    if (activeStops && !keepStopForDrain) activeStops.delete(stop);
  }
}

// ── 生命周期：同一时刻只保留一份，配置一变就换新的 ────────────────────
function collectOpenAiModels(p, defaultModel) {
  const models = [];
  const seen = new Set();
  const add = (raw) => {
    const id = typeof raw === "string" ? raw.trim() : "";
    if (!id || seen.has(id) || !OPENAI_MODEL_RE.test(id)) return;
    seen.add(id);
    models.push(id);
  };
  add(defaultModel ?? p?.defaultModel);
  add(p?.fastModel);
  if (Array.isArray(p?.extraModels)) {
    for (const e of p.extraModels) add(typeof e === "string" ? e : e?.id);
  }
  return models;
}

function connectionOf(p) {
  if (!p || p.protocol !== "openai") return null;
  const baseUrl = normalizeBase(p.baseUrl);
  const apiKey = String(p.apiKey || "").trim();
  const model = String(p.defaultModel || "").trim();
  if (!apiKey) throw new Error(tz("OpenAI 兼容接口还没填 API Key"));
  if (!OPENAI_MODEL_RE.test(model)) throw new Error(tz("OpenAI 兼容接口还没填有效的模型名"));
  // maxConcurrency / allowWorkflow / models（fastModel、extraModels）刻意不进入 sig：
  // 改动这些字段只做原地热更新，零 409、零重建桥、零冷重启 ACP_POOL。
  const maxConcurrency = resolveMaxConcurrency(p.maxConcurrency);
  const allowWorkflow = providerAllowsWorkflow(p);
  const models = collectOpenAiModels(p, model);
  return { baseUrl, apiKey, model, models, maxConcurrency, allowWorkflow, sig: JSON.stringify([baseUrl, apiKey, model]) };
}
let CURRENT = null;      // { sig, key, keys, routesBySlot, routesByKey, port, url, server, conn, limiter }
let STARTING = null;
let INGRESS_GEN = 0;

function getOrMintRouteKey(routesBySlot, routesByKey, model, effort) {
  const slot = `${model}\0${effort}`;
  let k = routesBySlot.get(slot);
  if (!k) {
    do {
      k = crypto.randomBytes(24).toString("hex");
    } while (routesByKey.has(k));
    routesBySlot.set(slot, k);
    routesByKey.set(k, { model, effort });
  }
  return k;
}

function viewIngress(cur, effort, wantModel = "") {
  if (!cur) return null;
  const eff = normalizeEffort(effort);
  const want = typeof wantModel === "string" ? wantModel.trim() : "";
  const list = Array.isArray(cur.conn.models) && cur.conn.models.length ? cur.conn.models : [cur.conn.model];
  const targetModel = want && list.includes(want) ? want : cur.conn.model;
  const key = getOrMintRouteKey(cur.routesBySlot, cur.routesByKey, targetModel, eff);
  return { ...cur, key, model: targetModel, effort: eff };
}

function closeCurrent() {
  INGRESS_GEN++;
  const cur = CURRENT;
  CURRENT = null;
  if (cur) {
    if (cur.activeStops) {
      for (const s of cur.activeStops) {
        try { s.abort(); } catch { /* 同步中止在途请求失败可忽略 */ }
      }
      cur.activeStops.clear();
    }
    try { cur.limiter?.close(); } catch { /* 清理排队调度器失败可忽略 */ }
    try { cur.server.close(); } catch { /* 关闭旧监听失败可忽略 */ }
    try { cur.server.closeAllConnections?.(); } catch { /* 清理旧连接失败可忽略 */ }
  }
  destroyUpstreamAgents();
}
export function closeOpenAiIngress() { closeCurrent(); }
onShutdown("openai-ingress", closeOpenAiIngress);

function matchesCurrentIngress(p) {
  if (!CURRENT) return false;
  if (p === undefined) return true;
  let conn;
  try { conn = connectionOf(p); } catch { return false; }
  return Boolean(conn && CURRENT.sig === conn.sig);
}

/** 原地热更新当前运行中 OpenAI 桥的并发上限（不重建端口、不断开在途请求、不重启 ACP_POOL） */
export function updateOpenAiConcurrency(n, p) {
  const next = resolveMaxConcurrency(n);
  if (!matchesCurrentIngress(p)) return { updated: false, maxActive: next };
  CURRENT.conn.maxConcurrency = next;
  const applied = CURRENT.limiter.setMaxActive(next);
  return { updated: true, maxActive: applied };
}

/** 原地热更新当前运行中 OpenAI 桥的根会话 run_workflow 放行策略 */
export function updateOpenAiAllowWorkflow(allow, p) {
  const next = allow === true;
  if (!matchesCurrentIngress(p)) return { updated: false, allowWorkflow: next };
  CURRENT.conn.allowWorkflow = next;
  return { updated: true, allowWorkflow: next };
}

/** 原地热更新当前运行中 OpenAI 桥的已配置模型清单（保留已签发路由密钥供在途请求平滑完成，零端口重启、零 409） */
export function updateOpenAiModels(p) {
  let conn;
  try { conn = connectionOf(p); } catch { return { updated: false, models: [] }; }
  if (!conn || !CURRENT || CURRENT.sig !== conn.sig) {
    return { updated: false, models: conn ? [...conn.models] : [] };
  }
  CURRENT.conn.models = conn.models;
  return { updated: true, models: [...CURRENT.conn.models] };
}

/** 读取当前运行中 OpenAI 桥的排队调度器快照（供测试与诊断观测） */
export function getOpenAiBridgeStats() {
  return CURRENT?.limiter ? CURRENT.limiter.stats() : null;
}

/** 同步取已经起好的入口（agyEnv 用）；配置不匹配或还没起好时返回 null。
 *  按 (model, effort) 取对应的本机一次性密钥，不同会话并行使用不同模型/思考强度互不串台。 */
export function openAiIngressFor(p, effort = "", model = "") {
  let conn;
  try { conn = connectionOf(p); } catch { return null; }
  const wantModel = typeof model === "string" ? model : (model?.model || "");
  return conn && CURRENT && CURRENT.sig === conn.sig ? viewIngress(CURRENT, effort, wantModel) : null;
}

/** 确保本机入口已按这家配置运行；返回 {key, keys, model, effort, url, port} */
export async function ensureOpenAiIngress(p, effort = "", opts = null) {
  const conn = connectionOf(p);
  if (!conn) return null;
  const wantModel = typeof opts === "string" ? opts : (opts?.model || "");
  const syncLive = () => {
    if (!CURRENT || CURRENT.sig !== conn.sig) return;
    if (CURRENT.conn.maxConcurrency !== conn.maxConcurrency) {
      CURRENT.conn.maxConcurrency = conn.maxConcurrency;
      CURRENT.limiter.setMaxActive(conn.maxConcurrency);
    }
    CURRENT.conn.allowWorkflow = conn.allowWorkflow;
    CURRENT.conn.models = conn.models;
  };
  while (STARTING) {
    const waitGen = INGRESS_GEN;
    await STARTING.catch(() => { /* 等待前一次启动收尾 */ });
    if (waitGen !== INGRESS_GEN) return null;
    if (CURRENT && CURRENT.sig === conn.sig) {
      syncLive();
      return viewIngress(CURRENT, effort, wantModel);
    }
  }
  if (CURRENT && CURRENT.sig === conn.sig) {
    syncLive();
    return viewIngress(CURRENT, effort, wantModel);
  }
  STARTING = (async () => {
    closeCurrent();
    const gen = INGRESS_GEN;
    const routesBySlot = new Map();
    const routesByKey = new Map();
    const keys = Object.create(null);
    for (const slot of EFFORT_SLOTS) keys[slot] = getOrMintRouteKey(routesBySlot, routesByKey, conn.model, slot);
    const limiter = createBridgeLimiter({ maxActive: conn.maxConcurrency, ...(opts?.limiterOpts || {}) });
    const activeStops = new Set();
    const server = http.createServer((req, res) => {
      handle(req, res, conn, routesByKey, limiter, activeStops).catch(() => { try { res.destroy(); } catch { /* 销毁异常连接失败可忽略 */ } });
    });
    server.headersTimeout = 15_000;
    server.requestTimeout = 60_000;
    server.keepAliveTimeout = 1_000;
    await new Promise((resolve, reject) => {
      const fail = (e) => { server.off("listening", ok); reject(e); };
      const ok = () => { server.off("error", fail); resolve(); };
      server.once("error", fail);
      server.once("listening", ok);
      server.listen(0, HOST);
    });
    if (gen !== INGRESS_GEN) {
      for (const s of activeStops) { try { s.abort(); } catch { /* 忽略清理异常 */ } }
      activeStops.clear();
      try { limiter.close(); } catch { /* 启动期间已关闭或被取代，清理调度器失败可忽略 */ }
      try { server.close(); } catch { /* 启动期间已关闭或被取代，关闭监听可忽略 */ }
      try { server.closeAllConnections?.(); } catch { /* 启动期间已关闭或被取代，清理连接可忽略 */ }
      return null;
    }
    const port = server.address().port;
    CURRENT = { sig: conn.sig, key: keys[""], keys, routesBySlot, routesByKey, port, url: `http://${HOST}:${port}`, server, conn, limiter, activeStops };
    log(`[openai] 本机 Gemini→OpenAI 转发已就绪：127.0.0.1:${port} → ${new URL(conn.baseUrl).host}（并发上限 ${conn.maxConcurrency}）`);
    return CURRENT;
  })().finally(() => { STARTING = null; });
  return viewIngress(await STARTING, effort, wantModel);
}
