import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { isDeepStrictEqual } from "node:util";
import { CFG, PATHS, PREFIX, log, tz } from "./config.mjs";
import { SETTINGS, SETTINGS_HAD_LEGACY_KEYS, saveSettings } from "./settings-store.mjs";
import { dropModelCache, normalizeModels } from "./models.mjs";
import { RUNS, hasProviderAcpIdleBurst } from "./runs.mjs";
import { NEXT, fetchText, readJsonObj, sendJson } from "./http.mjs";
import { readSmallFile } from "./saferead.mjs";
import { isObj, loadState, saveState, stateUnread, writeAtomic } from "./statefile.mjs";
import { onShutdown } from "./crashguard.mjs";
import {
  DEFAULT_OPENAI_MAX_CONCURRENCY,
  MAX_OPENAI_MAX_CONCURRENCY,
  MIN_OPENAI_MAX_CONCURRENCY,
  OPENAI_MODEL_RE,
  chatUrl,
  closeOpenAiIngress,
  modelsUrlOf,
  normalizeBase,
  normalizeMaxConcurrency,
  parseMaxConcurrency,
  providerAllowsWorkflow,
  redactKey,
  updateOpenAiAllowWorkflow,
  updateOpenAiConcurrency,
  updateOpenAiModels,
} from "./openaicompat.mjs";

// ── 厂商配置（收敛至 Google Antigravity / Gemini）───────────────────────
const PROVIDERS_FILE = path.join(CFG.home, "ccapp-providers.json");
export const SEED_FILE = process.env.CCAPP_SEED || "/sdcard/DeepSeekHarness/claude-apk/config.json";

const ANTIGRAVITY_FALLBACK = [
  { id: "gemini-4-neon", name: "Gemini 4 Neon", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high", "xhigh"], default_level: "high" } },
  { id: "gemini-4-carbon", name: "Gemini 4 Carbon", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
  { id: "gemini-4-argon", name: "Gemini 4 Argon", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
  { id: "gemini-4-hydrogen", name: "Gemini 4 Hydrogen", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high", "xhigh"], default_level: "high" } },
  { id: "gemini-pro-orchestrator-neon", name: "Orchestrator (Neon)", context_window: 0, input_modalities: ["text", "image"] },
  { id: "gemini-3.8-flash", name: "Gemini 3.8 Flash", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
  { id: "claude-opus-5-5", name: "Claude Opus 5.5", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
  { id: "claude-sonnet-5-5", name: "Claude Sonnet 5.5", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
  { id: "gpt-oss-120b-medium", name: "GPT-OSS 120B (Medium)", context_window: 0, input_modalities: ["text", "image"] },
];

// 配置文件缺失时的最小兜底：Google Antigravity 订阅登录
export const BUILTIN_PROVIDER = {
  id: "antigravity",
  label: "Google Antigravity 订阅登录",
  labelEn: "Google Antigravity sign-in",
  group: "antigravity",
  login: true,
  explicit: true,
  nativeModels: true,
  inlineImages: true,
  authType: "oauth-personal",
  baseUrl: "https://antigravity.google",
  authStyle: "oauth",
  defaultModel: null,
  fallbackModels: ANTIGRAVITY_FALLBACK,
};

// 已下线的历史预设 / 自定义端点（升级时自动平滑迁回 antigravity）
export const RETIRED_PRESET_IDS = new Set([
  "local", "antigravity-adc", "anthropic", "anthropic-key",
  "deepseek", "glm", "qwen", "kimi", "minimax", "ark", "mimo", "stepfun", "qianfan", "hunyuan", "longcat", "xai", "meta",
]);
const RETIRED_CUSTOM_IDS = new Set();
export function isLegacyRetiredProvider(id) {
  return typeof id === "string" && (RETIRED_PRESET_IDS.has(id) || RETIRED_CUSTOM_IDS.has(id) || /^custom-(?:\d+|openai-bridge.*)$/.test(id));
}

// ── 官方 Google / Gemini 厂商目录 ───────────────────────────────────────
const PRESETS = {
  antigravity: {
    label: "Google Antigravity 订阅登录", labelEn: "Google Antigravity sign-in", group: "antigravity", login: true, nativeModels: true, inlineImages: true,
    authType: "oauth-personal", baseUrl: "https://antigravity.google", authStyle: "oauth", defaultModel: null,
    hint: "使用个人 Google 账户（Free / Pro / Ultra）登录 Antigravity CLI，通过官方 ACP 协议本地运行，网关不碰凭据。",
    hintEn: "Sign in with a personal Google account (Free / Pro / Ultra) via official Antigravity CLI ACP; the gateway never touches credentials.",
    // 窗口未知记 0：`agy models` 不报窗口，写死 1M 会让 learnWindow 学到的真实窗口永远纠正不了（MIG-1；C5 同款）。
    fallbackModels: ANTIGRAVITY_FALLBACK,
  },
  "antigravity-enterprise": {
    label: "Google Cloud / Gemini Enterprise", labelEn: "Google Cloud / Gemini Enterprise", group: "antigravity", login: true, nativeModels: true, inlineImages: true,
    authType: "oauth-business", baseUrl: "https://aiplatform.googleapis.com", authStyle: "oauth", defaultModel: null,
    hint: "适用于企业 SSO / Google Cloud 项目（Gemini Enterprise 或 Pay As You Go），同样由官方 agy CLI 完成登录。",
    hintEn: "For Gemini Enterprise / Google Cloud SSO authentication through the official agy CLI.",
    fallbackModels: [
      { id: "gemini-4-neon", name: "Gemini 4 Neon", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high", "xhigh"], default_level: "high" } },
      { id: "gemini-4-carbon", name: "Gemini 4 Carbon", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
      { id: "gemini-3.8-flash", name: "Gemini 3.8 Flash", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
      { id: "claude-opus-5-5", name: "Claude Opus 5.5", context_window: 0, input_modalities: ["text", "image"], effort: { supported_levels: ["low", "medium", "high"], default_level: "high" } },
    ],
  },
  "gemini-key": {
    label: "Gemini API Key (AI Studio)", labelEn: "Gemini API Key (AI Studio)", group: "antigravity", nativeModels: true, inlineImages: true,
    authType: "gemini-api-key", authStyle: "gemini-api-key", modelsAuth: "x-goog-api-key",
    baseUrl: "https://generativelanguage.googleapis.com",
    modelsUrl: "https://generativelanguage.googleapis.com/v1beta/models",
    keyUrl: "https://aistudio.google.com/apikey",
    defaultModel: "gemini-3.8-flash", fastModel: "gemini-3.8-flash",
    hint: "使用 Google AI Studio 的 Gemini API Key：自动写入 ~/.gemini/antigravity-cli/settings.json（modelProvider=gemini）并注入 GEMINI_API_KEY。",
    hintEn: "Uses a Google AI Studio Gemini API key: sets modelProvider=gemini in ~/.gemini/antigravity-cli/settings.json and exports GEMINI_API_KEY.",
    fallbackModels: [
      { id: "gemini-4-neon", name: "Gemini 4 Neon", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-4-carbon", name: "Gemini 4 Carbon", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-4-argon", name: "Gemini 4 Argon", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-3.8-flash", name: "Gemini 3.8 Flash", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-3.1-pro", name: "Gemini 3.1 Pro", context_window: 0, input_modalities: ["text", "image"] },
    ],
  },
  "gemini-custom": {
    label: "自定义 Gemini 兼容端点", labelEn: "Custom Gemini-compatible endpoint", group: "antigravity", custom: true, nativeModels: false, inlineImages: true,
    authType: "gemini-api-key", authStyle: "gemini-api-key", modelsAuth: "x-goog-api-key", protocol: "gemini",
    baseUrl: "https://generativelanguage.googleapis.com",
    modelsUrl: "",
    defaultModel: "gemini-3.8-flash", fastModel: "gemini-3.8-flash",
    hint: "通过 GOOGLE_GEMINI_BASE_URL + GEMINI_API_KEY 指向任意 Gemini 兼容代理或自建端点。",
    hintEn: "Points agy to any Gemini-compatible endpoint via GOOGLE_GEMINI_BASE_URL and GEMINI_API_KEY.",
    fallbackModels: [
      { id: "gemini-4-neon", name: "Gemini 4 Neon", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-3.8-flash", name: "Gemini 3.8 Flash", context_window: 0, input_modalities: ["text", "image"] },
      { id: "gemini-3.1-pro", name: "Gemini 3.1 Pro", context_window: 0, input_modalities: ["text", "image"] },
    ],
  },
  openai: {
    label: "OpenAI 兼容接口", labelEn: "OpenAI-compatible endpoint", group: "antigravity", custom: true, nativeModels: false, inlineImages: true,
    // authType 只用于 ACP authenticate（agy 认这个方法）；真正交给 agy 的是一把一个网关现生成的本地一次性密钥，
    // 上游密钥不会进入 agy 的环境。authStyle/modelsAuth 保持 bearer，避免被当成 Gemini 协议去拉 /v1beta/models。
    authType: "gemini-api-key", authStyle: "bearer", modelsAuth: "bearer", protocol: "openai",
    baseUrl: "",
    modelsUrl: "",
    defaultModel: "",
    maxConcurrency: DEFAULT_OPENAI_MAX_CONCURRENCY,
    hint: "通过网关内置的 Gemini→OpenAI 适配层，连接任意 OpenAI Chat Completions 兼容接口（含本机中转桥）。agy 只拿到本机一次性密钥，上游 Key 不出网关。",
    hintEn: "Connects any OpenAI Chat Completions endpoint (including a local relay bridge) through the gateway's built-in Gemini adapter. agy only receives a one-time loopback key; the upstream key never leaves the gateway.",
    fallbackModels: [],
  },
};
// 预置条目只从配置文件里取这些"属于用户"的字段；gemini-custom 额外允许编辑地址、清单地址、窗口和补充模型。
const USER_FIELDS = ["apiKey", "apiKeyEnv", "defaultModel", "fastModel", "extraEnv", "inlineImages"];

const okWindow = (n) => Number.isInteger(n) && n >= 1024 && n <= 16777216;
export const MODEL_ID_RE = /^[^\s,\p{Cc}\p{Cf}]{1,128}$/u;
export function extraModelsOf(p) {
  const seen = new Set(), out = [];
  for (const e of Array.isArray(p && p.extraModels) ? p.extraModels : []) {
    const id = e && typeof e.id === "string" ? e.id.trim() : "";
    if (!MODEL_ID_RE.test(id) || seen.has(id)) continue;
    seen.add(id);
    out.push({ id, contextWindow: okWindow(Number(e.contextWindow)) ? Number(e.contextWindow) : 0 });
    if (out.length >= 64) break;
  }
  return out;
}

/** OpenAI 兼容接口已配置的全部有效模型 ID（去重、defaultModel 排第一，依次为 fastModel 和 extraModels） */
export function openAiConfiguredModels(p) {
  if (!p || p.protocol !== "openai") return [];
  const out = [];
  const seen = new Set();
  const add = (raw) => {
    const id = typeof raw === "string" ? raw.trim() : "";
    if (!id || seen.has(id) || !OPENAI_MODEL_RE.test(id)) return;
    seen.add(id);
    out.push(id);
  };
  add(p.defaultModel);
  add(p.fastModel);
  for (const e of extraModelsOf(p)) add(e.id);
  return out;
}

export function isOpenAiConfiguredModel(p, id) {
  const s = typeof id === "string" ? id.trim() : "";
  return !!s && openAiConfiguredModels(p).includes(s);
}

export function resolveOpenAiModel(p, want) {
  if (!p || p.protocol !== "openai") return typeof want === "string" ? want.trim() : "";
  const w = typeof want === "string" ? want.trim() : "";
  if (w && isOpenAiConfiguredModel(p, w)) return w;
  return String(p.defaultModel || "").trim();
}

/** 配置文件里的模型清单也要过一遍形状：它和自定义厂商一样是用户可以手改/分享进来的。
 *  坏条目（null、缺 id、effort.supported_levels 不是数组）会让 /model、/effort 和每轮启动抛 TypeError（审查 11-05）。 */
const cleanModel = (m) => {
  if (!m || typeof m !== "object") return null;
  const id = typeof m.id === "string" ? m.id.trim().slice(0, 200) : "";
  if (!id) return null;
  const out = { ...m, id, name: typeof m.name === "string" ? m.name.slice(0, 200) : id };
  const lv = out.effort && out.effort.supported_levels;
  if (out.effort && typeof out.effort === "object" && Array.isArray(lv))
    out.effort = { ...out.effort, supported_levels: lv.filter((x) => typeof x === "string").slice(0, 32) };
  else delete out.effort;
  for (const k of ["context_window", "max_output_tokens"]) if (!Number.isFinite(out[k]) || out[k] < 0) delete out[k];
  if (!Array.isArray(out.input_modalities)) delete out.input_modalities;
  return out;
};
const cleanModels = (a) => Array.isArray(a) ? a.slice(0, 500).map(cleanModel).filter(Boolean) : [];

/** 合成一条生效配置：只收预设与白名单用户字段（阻止注入 id/explicit/login 等字段） */
const STR_FIELDS = ["defaultModel", "fastModel", "apiKey", "apiKeyEnv", "baseUrl", "modelsUrl"];
function cleanRaw(id, raw) {
  if (!raw || !STR_FIELDS.some((k) => raw[k] != null && typeof raw[k] !== "string")) return raw;
  const out = { ...raw };
  for (const k of STR_FIELDS) if (out[k] != null && typeof out[k] !== "string") { log(`⚠️ 接口 ${id} 的 ${k} 不是字符串，不用`); delete out[k]; }
  return out;
}
const CUSTOM_APIKEYENV_WARNED = new Set();
function composeProvider(id, raw) {
  const pre = PRESETS[id];
  if (!pre) return null;
  raw = cleanRaw(id, raw);
  const v = { ...pre };
  for (const k of USER_FIELDS) {
    if (pre.login && (k === "apiKey" || k === "apiKeyEnv")) continue;
    if (pre.custom && k === "apiKeyEnv") {
      if (raw && raw.apiKeyEnv && !CUSTOM_APIKEYENV_WARNED.has(id)) {
        CUSTOM_APIKEYENV_WARNED.add(id);
        log(`⚠️ [厂商] 自定义端点 ${id} 的 apiKeyEnv 已停用（安全边界，避免分享配置外泄环境变量），请改用 API Key 字段填写密钥`);
      }
      continue;
    }
    if (raw && raw[k] != null && raw[k] !== "") v[k] = raw[k];
  }
  if (pre.custom && raw) {
    if (typeof raw.baseUrl === "string" && raw.baseUrl.trim()) v.baseUrl = raw.baseUrl.trim().replace(/\/+$/, "");
    if ("modelsUrl" in raw && typeof raw.modelsUrl === "string") v.modelsUrl = raw.modelsUrl.trim();
    const cw = Number(raw.contextWindow);
    if (Number.isInteger(cw) && cw >= 1024 && cw <= 16777216) v.contextWindow = cw;
    if (Array.isArray(raw.extraModels)) {
      const cleanExtra = extraModelsOf(raw);
      if (cleanExtra.length) v.extraModels = cleanExtra;
    }
    if (pre.protocol === "openai") {
      const mc = parseMaxConcurrency(raw.maxConcurrency);
      if (mc != null) v.maxConcurrency = mc;
      if (raw.allowWorkflow === true) v.allowWorkflow = true;
    }
  }
  if (raw && Array.isArray(raw.fallbackModels) && raw.fallbackModels.length) v.fallbackModels = cleanModels(raw.fallbackModels);
  if (Array.isArray(v.fallbackModels)) v.fallbackModels = cleanModels(v.fallbackModels);
  return v;
}

// 两张表都不带原型：id 是外面传进来的，providers["constructor"] / PRESETS["__proto__"] 不能被当成认识的厂商（v0514 审查低-4）
Object.setPrototypeOf(PRESETS, null);
const bare = (o) => Object.assign(Object.create(null), o);
let PROVIDERS_RAW = { active: null, providers: bare({}) };   // 配置文件原样（只含用户字段）
let PROV_DISK_H = null;    // 盘上那份最后读写时的样子（见 providersDiskCheck）
const provHash = (s) => crypto.createHash("sha256").update(s).digest("hex");
/** 配置文件的形状：顶层是对象，providers 是对象、每条也是对象（别的丢掉） */
function provShape(j) {
  if (!isObj(j)) return undefined;
  const providers = bare({});
  if (isObj(j.providers)) for (const [k, v] of Object.entries(j.providers)) if (isObj(v)) providers[k] = v;
  return { ...j, providers };
}
// 升级时把已下线旧预设/自定义接口迁回 antigravity 的记录（给 /api/providers 提示界面用）。
export let PROVIDER_MIGRATED_FROM = null;
let PROVIDERS_RAW_HAD_ACTIVE = false;
let CLEANED_LOCAL = false;
function loadProviders() {
  // 读坏了（语法错、形状不对）：原文件留底成 .bad-*（厂商 Key 都在里面），按空表起。
  const r = loadState(PROVIDERS_FILE, { shape: provShape, fallback: () => null, max: 4 << 20 });
  if (r.data) {
    PROVIDERS_RAW = r.data;
    const raw = readSmallFile(PROVIDERS_FILE, 4 << 20);
    PROV_DISK_H = raw == null ? null : provHash(raw);
  } else if (r.bad) PROV_DISK_H = null;
  PROVIDERS_RAW_HAD_ACTIVE = Boolean(PROVIDERS_RAW.active);
  const providers = bare({});
  for (const id of Object.keys(PRESETS)) providers[id] = composeProvider(id, PROVIDERS_RAW.providers[id]);
  for (const [id, raw] of Object.entries(PROVIDERS_RAW.providers)) {
    if (!PRESETS[id] && raw && typeof raw === "object") RETIRED_CUSTOM_IDS.add(id);
  }
  let active = providers[PROVIDERS_RAW.active] ? PROVIDERS_RAW.active : "antigravity";
  if (PROVIDERS_RAW.active && !providers[PROVIDERS_RAW.active]) {
    if (isLegacyRetiredProvider(PROVIDERS_RAW.active)) {
      PROVIDER_MIGRATED_FROM = PROVIDERS_RAW.active;
      PROVIDERS_RAW.active = active;
      log(`[厂商] 旧接口 "${PROVIDER_MIGRATED_FROM}" 已移除，旧配置 active 已自动切回 ${active}`);
    } else {
      PROVIDERS_RAW.active = active;
    }
  }
  if (PROVIDERS_RAW.providers.local && !PROVIDERS_RAW.providers.local.baseUrl) {
    delete PROVIDERS_RAW.providers.local;
    CLEANED_LOCAL = true;
  }
  return { active, providers };
}

/** 纯 Antigravity CLI 模式（hachimia 已移除旧版 Claude Code CLI 双轨与第三方厂商列表） */
export function isAgyOnlyMode() {
  return true;
}

/** ACP authenticate 用的认证方式 */
export function acpAuthType(p) {
  if (!p) return null;
  if (p.authType) return p.authType;
  if (p.login) return "oauth-personal";
  if (p.protocol === "gemini") return "gemini-api-key";
  return `${p.id}-api-key`;
}

/** 该厂商走 ACP 时 agy 有没有交 key / 凭据的通道 */
export function hasAcpKeyChannel(p) {
  if (!p) return false;
  if (p.login) return true;
  // OpenAI 兼容接口走网关内置的 Gemini→OpenAI 适配层，agy 拿到的是本机一次性密钥
  if (p.protocol === "openai") return true;
  if (p.authType === "gemini-api-key" || p.authStyle === "gemini-api-key" || p.protocol === "gemini") return true;
  if (p.authType && /^(oauth-personal|oauth-business)$/.test(p.authType)) return true;
  return false;
}

/** 该厂商是否走 ACP（纯 agy 模式下所有有效厂商均走 ACP）。 */
export function usesAcp(p) {
  return !!p;
}

/** 该厂商在选单里算不算能用：登录类或已配密钥即可用。
 *  OpenAI 兼容接口还必须填了地址和模型名，否则 agy 那头连不上。 */
export function isProviderUsable(p) {
  if (!p) return false;
  if (p.login) return true;
  if (!keyOf(p)) return false;
  if (p.protocol === "openai") return !!(String(p.baseUrl || "").trim() && String(p.defaultModel || "").trim());
  return true;
}

/** 判断某接口是否应该显示给当前客户端（只展示保留下来的 Google Antigravity / Gemini 接口） */
export function isProviderVisible(id, v) {
  return !!(v && PRESETS[id] && v.group === "antigravity");
}
function saveProvidersRaw() {
  // 若启动加载时因 EIO/权限故障读不到原文件，绝不用内存空表覆写磁盘（防止把用户 API Key 全抹掉，P1-29）
  if (stateUnread(PROVIDERS_FILE)) {
    throw new Error("providers file unreadable on load; refusing to overwrite");
  }
  // 随机、独占且不跟随链接的临时文件；旧固定 .tmp 或碰撞文件都不能接收凭据。
  const temp = PROVIDERS_FILE + "." + crypto.randomBytes(12).toString("hex") + ".tmp";
  let fd, created = false;
  try {
    fd = fs.openSync(temp, fs.constants.O_WRONLY | fs.constants.O_CREAT | fs.constants.O_EXCL | fs.constants.O_NOFOLLOW, 0o600);
    created = true;
    const out = JSON.stringify(PROVIDERS_RAW, null, 2);
    fs.writeFileSync(fd, out);
    fs.fsyncSync(fd);     // 先落盘再换名：掉电时不会换上一个还没写进去的空文件（密钥都在这里）
    fs.closeSync(fd); fd = undefined;
    fs.renameSync(temp, PROVIDERS_FILE);
    PROV_DISK_H = provHash(out);
  } finally {
    if (fd !== undefined) fs.closeSync(fd);
    if (created) { try { fs.unlinkSync(temp); } catch {} }
  }
  PROVIDERS_CFG = loadProviders();
}
/** 网关跑着时厂商配置以内存为准：盘上被别人改了（换接口地址就能把密钥送出去），按内存写回，返回 true（调用方记留痕）。
 *  网关没跑时改的，启动时照常读进来 */
export function providersDiskCheck() {
  if (PROV_DISK_H == null) return false;
  const raw = readSmallFile(PROVIDERS_FILE, 4 << 20);
  if (raw != null && provHash(raw) === PROV_DISK_H) return false;
  try { saveProvidersRaw(); return true; } catch (e) { log(`[厂商配置] 写回失败：${e.message}`); return false; }
}
export let PROVIDERS_CFG = loadProviders();
// MIG-10：落盘放这里做（saveProvidersRaw 内部会再调一次 loadProviders，重入时 active 已是
// antigravity，不会重复迁移）。
if (PROVIDER_MIGRATED_FROM || CLEANED_LOCAL) { try { saveProvidersRaw(); } catch (e) { log(`[厂商] 迁移落盘失败：${e.message}`); } }
// 受控修复会重写整表，必须核对整份原始配置，包括删除的字段、无关接口和 active。
export const providersDiskMatches = (disk) => isDeepStrictEqual(disk, { ...PROVIDERS_RAW, providers: { ...PROVIDERS_RAW.providers } });

/** 给界面看的一家：密钥只露末四位 */
function providerView(id, v) {
  const key = String(v.apiKey || "").trim();
  return {
    id, label: v.label || id, labelEn: v.labelEn || "", group: v.group || "antigravity", custom: !!v.custom,
    login: !!v.login, nativeModels: !!v.nativeModels,
    baseUrl: v.baseUrl || "", modelsUrl: v.modelsUrl || "", authStyle: v.authStyle || "gemini-api-key",
    protocol: v.protocol === "gemini" || v.protocol === "openai" ? v.protocol : "",
    defaultModel: v.defaultModel || null, fastModel: v.fastModel || null, inlineImages: !!v.inlineImages, contextWindow: Number(v.contextWindow) || 0,
    ...(v.protocol === "openai" ? { maxConcurrency: normalizeMaxConcurrency(v.maxConcurrency), ...(v.allowWorkflow === true ? { allowWorkflow: true } : {}) } : {}),
    extraModels: v.custom ? extraModelsOf(v) : [],
    keyUrl: v.keyUrl || null, hint: v.hint || "", hintEn: v.hintEn || "",
    hasKey: !v.login && !!key, keyTail: !v.login && key ? key.slice(-4) : "",
    noAcpKeyChannel: !hasAcpKeyChannel(v),
    plainHttp: plainRemote(v.baseUrl),   // 远程明文 http：Key 明文过网，只警告不拦（0.6.9 审计 199-9-02）
    active: id === PROVIDER.id,
  };
}

export function upsertProvider(id, b) {
  if (!id || !PRESETS[id]) return { error: "unknown_provider", message: tz("只支持内置的 Google / Gemini 接口") };
  const pre = PRESETS[id];
  const prevRaw = PROVIDERS_RAW.providers[id] || {};
  const cur = { ...prevRaw };
  let keyCleared = false;
  const str = (v) => String(v == null ? "" : v).trim();
  const customEditable = pre.custom && (
    ("baseUrl" in b && str(b.baseUrl) !== str(prevRaw.baseUrl || pre.baseUrl)) ||
    ("modelsUrl" in b && str(b.modelsUrl) !== str(prevRaw.modelsUrl || "")) ||
    "contextWindow" in b || "extraModels" in b ||
    (pre.protocol === "openai" && ("maxConcurrency" in b || "allowWorkflow" in b))
  );
  if (!pre.login && "apiKey" in b && !str(b.apiKey) && !cur.apiKey && !b.clearKey && !customEditable
    && !["defaultModel", "fastModel"].some((k) => k in b && str(b[k]) && str(b[k]) !== str(cur[k]))) {
    return { error: "need_key", message: tz("先把 API Key 粘进来再保存") };
  }
  let keyIgnored = false;
  if (pre.login && "apiKey" in b && str(b.apiKey)) keyIgnored = true;
  if ("apiKey" in b && str(b.apiKey) && !keyIgnored) cur.apiKey = str(b.apiKey);
  if (b.clearKey) delete cur.apiKey;
  if ("inlineImages" in b) {
    if (b.inlineImages === true) cur.inlineImages = true;
    else if (pre.inlineImages) cur.inlineImages = false;
    else delete cur.inlineImages;
  }
  for (const k of ["defaultModel", "fastModel"]) if (k in b) { if (str(b[k])) cur[k] = str(b[k]); else delete cur[k]; }
  if (pre.custom) {
    cur.protocol = pre.protocol === "openai" ? "openai" : "gemini";
    if ("baseUrl" in b) {
      const u = str(b.baseUrl);
      if (u && !/^https?:\/\//i.test(u)) return { error: "bad_baseUrl", message: tz("端点地址要以 http:// 或 https:// 开头") };
      if (u) {
        if (pre.protocol === "openai") {
          try { cur.baseUrl = normalizeBase(u); }
          catch (e) { return { error: "bad_baseUrl", message: tz("端点地址不对：{msg}", { msg: e.message }) }; }
        } else cur.baseUrl = u.replace(/\/+$/, "");
      } else delete cur.baseUrl;
    }
    if ("modelsUrl" in b) cur.modelsUrl = str(b.modelsUrl);
    if ("contextWindow" in b) {
      const n = Number(b.contextWindow);
      if (b.contextWindow === null || b.contextWindow === "" || n === 0) delete cur.contextWindow;
      else if (Number.isInteger(n) && n >= 1024 && n <= 16777216) cur.contextWindow = n;
      else return { error: "bad_context_window", message: tz("上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m") };
    }
    if ("extraModels" in b) {
      const list = Array.isArray(b.extraModels) ? b.extraModels : null;
      if (!list || list.length > 64) return { error: "bad_extra_models", message: tz("更多模型最多 64 个") };
      for (const e of list) {
        const eid = e && typeof e.id === "string" ? e.id.trim() : "", n = Number(e && e.contextWindow);
        if (!MODEL_ID_RE.test(eid)) return { error: "bad_extra_models", message: tz("模型名不能有空格、逗号或控制字符，不超过 128 个字符：{id}", { id: String(e && e.id || "").slice(0, 40) }) };
        if (e.contextWindow && !(Number.isInteger(n) && n >= 1024 && n <= 16777216)) return { error: "bad_context_window", message: tz("上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m") };
      }
      const clean = extraModelsOf({ extraModels: list });
      if (clean.length) cur.extraModels = clean; else delete cur.extraModels;
    }
    if (pre.protocol === "openai" && "maxConcurrency" in b) {
      if (b.maxConcurrency === null || (typeof b.maxConcurrency === "string" && b.maxConcurrency.trim() === "")) {
        delete cur.maxConcurrency;
      } else {
        const mc = parseMaxConcurrency(b.maxConcurrency);
        if (mc != null) {
          cur.maxConcurrency = mc;
        } else {
          return {
            error: "bad_max_concurrency",
            message: tz("并发上限需为 {min} 到 {max} 之间的整数", { min: MIN_OPENAI_MAX_CONCURRENCY, max: MAX_OPENAI_MAX_CONCURRENCY }),
          };
        }
      }
    }
    if (pre.protocol === "openai" && "allowWorkflow" in b) {
      if (b.allowWorkflow === true) cur.allowWorkflow = true;
      else delete cur.allowWorkflow;
    }
    // OpenAI 兼容接口三项缺一不可：地址、模型名、Key（清 Key 时不拦）
    if (pre.protocol === "openai" && !b.clearKey) {
      const eff = composeProvider(id, cur);
      const effModel = String(eff.defaultModel || "").trim();
      if (!eff.baseUrl) return { error: "bad_baseUrl", message: tz("先填 OpenAI 兼容接口地址，如 https://api.openai.com/v1") };
      if (!effModel) return { error: "need_model", message: tz("先填模型名，如 gpt-4o") };
      if (!OPENAI_MODEL_RE.test(effModel)) return { error: "bad_model", message: tz("OpenAI 兼容接口还没填有效的模型名") };
      const effFast = String(eff.fastModel || "").trim();
      if (effFast && !OPENAI_MODEL_RE.test(effFast)) return { error: "bad_model", message: tz("OpenAI 兼容接口还没填有效的模型名") };
      if (Array.isArray(eff.extraModels) && eff.extraModels.some((e) => !OPENAI_MODEL_RE.test(String(e?.id || "").trim()))) {
        return { error: "bad_extra_models", message: tz("OpenAI 兼容接口还没填有效的模型名") };
      }
      if (!String(eff.apiKey || "").trim()) return { error: "need_key", message: tz("先把 API Key 粘进来再保存") };
    }
    // 改了端点或模型清单 origin 且没给新 Key：清掉旧 Key（P1-2）
    const origin = (u) => { try { return new URL(u).origin; } catch { return u || ""; } };
    const prevEff = composeProvider(id, prevRaw), nextEff = composeProvider(id, cur);
    const newRecipient = origin(nextEff.baseUrl) !== origin(prevEff.baseUrl) ||
      origin(nextEff.modelsUrl || nextEff.baseUrl) !== origin(prevEff.modelsUrl || prevEff.baseUrl);
    if (cur.apiKey && !("apiKey" in b && str(b.apiKey)) && newRecipient) {
      delete cur.apiKey;
      keyCleared = true;
    }
  }
  const conn = (v) => [
    v.apiKey, v.baseUrl, v.modelsUrl,
    ...(pre.protocol === "openai" ? [v.defaultModel] : []),
  ].map((x) => String(x || "")).join("\0");
  const connChanged = conn(prevRaw) !== conn(cur);
  if (connChanged && ([...RUNS.values()].some((r) => !r.ended && r.provider === id) || hasProviderAcpIdleBurst(id)))
    return { error: "busy", status: 409, message: tz("这一家正在用，等这一轮跑完再改地址或密钥。") };
  if (pre.login && cur.apiKey) { delete cur.apiKey; keyCleared = true; }
  const previous = PROVIDERS_RAW.providers[id];
  PROVIDERS_RAW.providers[id] = cur;
  try { saveProvidersRaw(); }
  catch (error) {
    if (previous === undefined) delete PROVIDERS_RAW.providers[id]; else PROVIDERS_RAW.providers[id] = previous;
    throw error;
  }
  if (pre.protocol === "openai") {
    const effNext = composeProvider(id, cur);
    if (b.clearKey || keyCleared || connChanged) {
      closeOpenAiIngress();
    } else {
      // maxConcurrency / allowWorkflow / extraModels / fastModel 不进入连接指纹：原地热更新运行中桥，零 409、零重建桥、零冷重启 ACP_POOL。
      updateOpenAiConcurrency(effNext.maxConcurrency, effNext);
      updateOpenAiAllowWorkflow(providerAllowsWorkflow(effNext), effNext);
      updateOpenAiModels(effNext);
    }
    if (id === PROVIDER.id) {
      const allowed = openAiConfiguredModels(effNext);
      let settingsDirty = false;
      if (SETTINGS.model && !allowed.includes(String(SETTINGS.model).trim())) {
        SETTINGS.model = null;
        settingsDirty = true;
      }
      if (SETTINGS.titleModel && SETTINGS.titleModel !== "off" && !allowed.includes(String(SETTINGS.titleModel).trim())) {
        SETTINGS.titleModel = null;
        settingsDirty = true;
      }
      if (settingsDirty) {
        try { saveSettings(); } catch (e) { log(`[厂商] 清理失效模型设置失败：${e.message}`); }
      }
    }
  }
  if (id === PROVIDER.id) applyProvider();
  dropModelCache();
  if (b.clearKey || keyCleared) {
    const safe = String(id).replace(/[^\w.-]/g, "_");
    const base = path.join(CFG.home, ".cache", "ccapp-key");
    for (const f of [base + "-" + safe, base + "-term-" + safe, ...(id === PROVIDER.id ? [base] : [])]) {
      try { fs.unlinkSync(f); } catch {}
    }
  }
  log(`[provider] 已保存 ${id}${"apiKey" in b && str(b.apiKey) && !keyIgnored ? "（含密钥）" : ""}`);
  const effBase = composeProvider(id, cur).baseUrl;
  return { ok: true, id, provider: providerView(id, PROVIDERS_CFG.providers[id]), ...(keyCleared ? { keyCleared: true } : {}),
    ...(keyIgnored ? { keyIgnored: true, warning: tz("登录类厂商不用填 API Key，登录走官方流程；这次填的密钥没有保存。") } : {}),
    ...(plainRemote(effBase) ? { plainHttp: true, warning: tz("这个地址是明文 http，密钥和对话内容会不加密地发到对方机器上；能用 https 就换成 https。") } : {}) };
}

/** 模型清单地址能不能带密钥去问：要 https、和接口地址同一个主机（审查 10-30 第九份 存疑4、v0.5.12 中1、v0.5.13 低1）。
 *  厂商配置能分享导入，别人塞个外站的 modelsUrl，一点「测试」或刷新型号就把密钥交出去了。
 *  以前按「同站点」放行，但共享后缀（动态域名、云存储、托管平台）列不全，总有两家无关租户被判成同站；内置厂商的清单都和接口同主机。
 *  不放行时最坏只是型号清单拉不到、改用试发消息验密钥 */
export function modelsUrlOk(p) {
  try {
    const m = new URL(p.modelsUrl), b = new URL(p.baseUrl);
    const h = m.hostname.toLowerCase().replace(/\.$/, "");
    if (h !== b.hostname.toLowerCase().replace(/\.$/, "")) return false;
    // 端口也要一样：同主机的别的端口可能是另一个服务（本机回环上尤其如此），不能把 Key 带过去（0.6.9 审计 196-凭据.2）
    if (m.port !== b.port) return false;
    // 本机跑的 llama-server / LiteLLM 多半是 http：回环地址出不了本机，https 要求没有意义（10-31 三轮复核）
    return m.protocol === "https:" || (loopHost(h) && m.protocol === "http:");
  } catch { return false; }
}
const loopHost = (h) => h === "localhost" || h === "[::1]" || /^127\.\d+\.\d+\.\d+$/.test(h);
/** 接口地址是不是发往别的机器的明文 http（Key 会明文过网）；本机回环不算 */
export function plainRemote(u) {
  try { const x = new URL(u); return x.protocol === "http:" && !loopHost(x.hostname.toLowerCase().replace(/\.$/, "")); } catch { return false; }
}

/** 带密钥的请求：不跟着跳到别的主机（x-api-key 这类自定义头 fetch 跨站跳转时不会替你剥掉）。
 *  同源的跳转最多跟 3 次；非 GET 只跟 307 / 308（方法和请求体原样保留，301/302/303 会被改成 GET）。跳到别处就当失败 */
export async function fetchKeyed(url, opts = {}) {
  let u = new URL(url);
  for (let i = 0; ; i++) {
    const r = await fetch(u, { ...opts, redirect: "manual" });
    if (r.status < 300 || r.status >= 400 || r.status === 304) return r;
    const loc = r.headers.get("location");
    let n = null;
    try { n = loc ? new URL(loc, u) : null; } catch {}
    if (!n || n.origin !== u.origin || i >= 3 || (opts.method && opts.method !== "GET" && r.status !== 307 && r.status !== 308)) {
      try { await r.body?.cancel(); } catch {}
      throw new Error(`HTTP ${r.status} redirect refused`);
    }
    try { await r.body?.cancel(); } catch {}
    u = n;
  }
}

/** 验密钥：有模型清单接口就拉清单（不花钱）；没有就发一条 max_tokens=1 的消息 */
// 上游的报错正文不受本机控制：个别网关会把收到的认证值原样写回 message 里。
// 测试错误要原样给界面看，就得先把本次用到的 Key 抹掉（UIFS-009），统一复用 openaicompat.mjs 的 redactKey。
/** OpenAI 兼容接口的密钥测试：先白拿 /models，不行再发一条 max_tokens=1 的消息。
 *  上游报错正文照旧抹掉本次的 Key；返回的形状和 Gemini 测试一致。 */
async function testOpenAiCompatible(v, key) {
  const model = String(v.defaultModel || "").trim();
  if (!String(v.baseUrl || "").trim()) return { ok: false, message: tz("还没填接口地址") };
  if (!model) return { ok: false, message: tz("还没填模型名") };
  if (!OPENAI_MODEL_RE.test(model)) return { ok: false, message: tz("OpenAI 兼容接口还没填有效的模型名") };
  const headers = { authorization: `Bearer ${key}` };
  const errText = async (r) => {
    let text = "";
    try { text = await fetchText(r); } catch { /* 读错误响应体失败时按空处理 */ }
    let msg = text.trim().slice(0, 200);
    try { const j = JSON.parse(text); msg = j.error?.message || j.message || j.msg || msg; } catch { /* 非 JSON 错误体直接取纯文本 */ }
    return redactKey(String(msg || tz("（空）")), key).slice(0, 200);
  };
  try {
    let r = await fetchKeyed(modelsUrlOf(v.baseUrl), { headers, signal: AbortSignal.timeout(15000) });
    if (r.ok) {
      let j = null;
      try { j = JSON.parse(await fetchText(r)); } catch { /* 非 JSON 模型清单按无效处理并回落试发消息 */ }
      if (j && Array.isArray(j.data)) {
        return { ok: true, message: tz("密钥有效（模型清单，{n} 个模型）", { n: j.data.length }) };
      }
    } else if (r.status !== 404 && r.status !== 405) {
      return { ok: false, status: r.status, message: tz("地址回了 {s}：{msg}", { s: r.status, msg: await errText(r) }) };
    } else {
      try { await r.body?.cancel(); } catch { /* 取消未读响应体失败可忽略 */ }
    }
    // /models 不认或形状不对：发一条最小消息确认
    const probe = async (tokenKey, tokenVal) => {
      const resp = await fetchKeyed(chatUrl(v.baseUrl), {
        method: "POST", headers: { ...headers, "content-type": "application/json" },
        signal: AbortSignal.timeout(30000),
        body: JSON.stringify({ model, messages: [{ role: "user", content: "hi" }], [tokenKey]: tokenVal, stream: false }),
      });
      let text = "";
      try { text = await fetchText(resp); } catch { /* 读响应体失败按空处理 */ }
      let j = null;
      try { j = JSON.parse(text); } catch { /* 非 JSON 响应按原文本处理 */ }
      return { resp, text, j };
    };
    let { resp, text, j } = await probe("max_tokens", 1);
    if (resp.status === 400 && /max_completion_tokens/i.test(String(j?.error?.message || j?.message || text))) {
      ({ resp, text, j } = await probe("max_completion_tokens", 16));
    }
    if (resp.ok && j && Array.isArray(j.choices)) return { ok: true, message: tz("密钥有效（试发一条消息）") };
    let msg = j?.error?.message || j?.message || text.trim().slice(0, 200) || tz("（空）");
    return { ok: false, status: resp.status, message: tz("地址回了 {s}，但没法确认密钥有效：{msg}", { s: resp.status, msg: redactKey(String(msg), key).slice(0, 200) }) };
  } catch (e) {
    return { ok: false, message: tz("连不上：{err}", { err: redactKey(e.message, key) }) };
  }
}

export async function testProvider(id) {
  const v = PROVIDERS_CFG.providers[id];
  if (!v) return { ok: false, message: tz("没有这家厂商") };
  if (v.login) return { ok: false, message: tz("账户登录不用测密钥，看登录状态即可") };
  const key = String(v.apiKey || "").trim();
  if (!key) return { ok: false, message: tz("还没填密钥") };
  if (v.protocol === "openai") return testOpenAiCompatible(v, key);
  const auth = { "x-goog-api-key": key };
  const mAuth = v.modelsAuth === "none" ? null : auth;
  try {
    let r, how, viaModels = false;
    const base = String(v.baseUrl || "").replace(/\/+$/, "");
    const effectiveModelsUrl = v.modelsUrl || (base ? base + "/v1beta/models" : "");
    if (effectiveModelsUrl && mAuth && (v.modelsUrl ? modelsUrlOk(v) : true)) {
      how = "模型清单"; viaModels = true;
      r = await fetchKeyed(effectiveModelsUrl, { headers: mAuth, signal: AbortSignal.timeout(15000) });
      // 自定义 Gemini 代理如果没有 /v1beta/models（404），改用 Gemini generateContent 试发一条
      if (!v.modelsUrl && r.status === 404) {
        try { await r.body?.cancel(); } catch {}
        viaModels = false;
        how = "试发一条消息";
        const mid = encodeURIComponent(v.defaultModel || "gemini-3.8-flash");
        r = await fetchKeyed(`${base}/v1beta/models/${mid}:generateContent`, {
          method: "POST",
          headers: { ...auth, "content-type": "application/json" },
          signal: AbortSignal.timeout(30000),
          body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "hi" }] }], generationConfig: { maxOutputTokens: 1 } }),
        });
      }
    } else {
      how = "试发一条消息";
      const mid = encodeURIComponent(v.defaultModel || "gemini-3.8-flash");
      r = await fetchKeyed(`${base}/v1beta/models/${mid}:generateContent`, {
        method: "POST",
        headers: { ...auth, "content-type": "application/json" },
        signal: AbortSignal.timeout(30000),
        body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "hi" }] }], generationConfig: { maxOutputTokens: 1 } }),
      });
    }
    let text;
    try { text = await fetchText(r); }
    catch (e) {
      if (/response too large/.test(String(e && e.message))) {
        return { ok: false, status: r.status, message: tz("地址回了 {s}，但响应体太大（超过 8 MB），没法确认密钥有效", { s: r.status }) };
      }
      throw e;
    }
    if (r.ok) {
      let j = null; try { j = JSON.parse(text); } catch {}
      const err = j && typeof j === "object" && (j.error || j.type === "error" || j.success === false) ? (j.error?.message || j.message || j.msg || (typeof j.error === "string" ? j.error : "")) : null;
      const shaped = j && typeof j === "object" && !Array.isArray(j) && err === null && (viaModels
        ? Array.isArray(j.data) || Array.isArray(j.models)
        : j.type === "message" || Array.isArray(j.content) || Array.isArray(j.candidates));
      if (shaped) {
        const n = viaModels ? normalizeModels(j).length : 0;
        const okMsg = viaModels
          ? (n ? tz("密钥有效（模型清单，{n} 个模型）", { n }) : tz("密钥有效（模型清单）"))
          : tz("密钥有效（试发一条消息）");
        return { ok: true, message: okMsg };
      }
      const what = err ? redactKey(String(err), key).slice(0, 200) : (text.trim() ? redactKey(text.trim(), key).slice(0, 120) : tz("（空）"));
      return { ok: false, status: r.status, message: tz("地址回了 {s}，但不是预期的格式，没法确认密钥有效：{what}", { s: r.status, what }) };
    }
    let msg = text.slice(0, 200);
    try { const j = JSON.parse(text); msg = j.error?.message || j.message || j.msg || msg; } catch {}
    msg = redactKey(String(msg == null ? "" : msg), key).slice(0, 200);
    return {
      ok: false,
      status: r.status,
      message: r.status === 401
        ? tz("密钥无效或与线路不匹配：{msg}", { msg })
        : r.status === 403
          ? tz("服务器拒绝访问（403）：可能是地区、网络或防火墙限制，不一定是密钥问题：{msg}", { msg })
          : `HTTP ${r.status}：${msg}`,
    };
  } catch (e) {
    return { ok: false, message: tz("连不上：{err}", { err: redactKey(e.message, key) }) };
  }
}

function normalizeFetchBase(raw, protocol) {
  const s = String(raw || "").trim();
  if (!s) return "";
  if (protocol === "openai") return normalizeBase(s);
  let u;
  try { u = new URL(s); } catch { throw new Error(tz("接口地址要以 http:// 或 https:// 开头")); }
  if (u.protocol !== "https:" && u.protocol !== "http:") throw new Error(tz("接口地址要以 http:// 或 https:// 开头"));
  if (u.username || u.password) throw new Error(tz("接口地址里不能带账号口令"));
  u.search = "";
  u.hash = "";
  return (u.origin + u.pathname).replace(/\/+$/, "");
}

function geminiModelsUrlOf(base) {
  const b = String(base || "").replace(/\/+$/, "");
  if (/\/v1beta\/models$/i.test(b)) return b;
  if (/\/v1beta$/i.test(b)) return b + "/models";
  return b + "/v1beta/models";
}

function parseFetchedContextWindow(m) {
  for (const cand of [m?.context_length, m?.context_window, m?.max_model_len, m?.input_token_limit, m?.inputTokenLimit, m?.contextWindow]) {
    if (cand == null || cand === "" || typeof cand === "boolean") continue;
    const n = Number(cand);
    if (okWindow(n)) return n;
  }
  return 0;
}

/** 主动向上游拉取模型清单（支持表单未保存的 baseUrl/apiKey；严禁把已保存 Key 发往不同地址） */
export async function fetchProviderModels(b = {}) {
  const id = typeof b?.id === "string" ? b.id.trim() : "";
  const v = id && PRESETS[id] ? PROVIDERS_CFG.providers[id] : null;
  if (!v) return { ok: false, message: tz("没有这家厂商") };
  if (!v.custom || (v.protocol !== "openai" && v.protocol !== "gemini")) {
    return { ok: false, message: tz("（该厂商不提供模型清单）") };
  }
  if (b.baseUrl != null && typeof b.baseUrl !== "string") {
    return { ok: false, message: tz("端点地址要以 http:// 或 https:// 开头") };
  }
  if (b.apiKey != null && typeof b.apiKey !== "string") {
    return { ok: false, message: tz("还没填密钥") };
  }
  const rawKey = typeof b.apiKey === "string" ? b.apiKey.trim() : "";
  const rawBase = typeof b.baseUrl === "string" ? b.baseUrl.trim() : "";
  let targetBase = "";
  let key = "";
  if (rawKey) {
    key = rawKey;
    const baseSrc = rawBase || String(v.baseUrl || "").trim();
    if (!baseSrc) return { ok: false, message: tz("还没填接口地址") };
    try {
      targetBase = normalizeFetchBase(baseSrc, v.protocol);
    } catch (e) {
      return { ok: false, message: tz("端点地址不对：{msg}", { msg: e.message }) };
    }
  } else {
    key = String(v.apiKey || "").trim();
    if (!key) return { ok: false, message: tz("还没填密钥") };
    const savedSrc = String(v.baseUrl || "").trim();
    if (!savedSrc) return { ok: false, message: tz("还没填接口地址") };
    let savedBase;
    try {
      savedBase = normalizeFetchBase(savedSrc, v.protocol);
    } catch (e) {
      return { ok: false, message: tz("端点地址不对：{msg}", { msg: e.message }) };
    }
    if (rawBase) {
      let reqBase;
      try {
        reqBase = normalizeFetchBase(rawBase, v.protocol);
      } catch (e) {
        return { ok: false, message: tz("端点地址不对：{msg}", { msg: e.message }) };
      }
      // 安全不变量：未提供新 Key 时，绝不能把已保存的 Key 发往与已保存地址不同的 URL
      if (reqBase !== savedBase) {
        return { ok: false, error: "need_key", message: tz("需要配置密钥") };
      }
    }
    targetBase = savedBase;
  }
  if (!targetBase) return { ok: false, message: tz("还没填接口地址") };
  if (!key) return { ok: false, message: tz("还没填密钥") };

  const url = v.protocol === "openai" ? modelsUrlOf(targetBase) : geminiModelsUrlOf(targetBase);
  const headers = v.protocol === "openai"
    ? { authorization: `Bearer ${key}` }
    : { "x-goog-api-key": key };
  try {
    const r = await fetchKeyed(url, { headers, signal: AbortSignal.timeout(15000) });
    let text = "";
    try {
      text = await fetchText(r);
    } catch (e) {
      return { ok: false, status: r.status, message: tz("拉取模型清单失败：{msg}", { msg: redactKey(e?.message || String(e), key).slice(0, 200) }) };
    }
    let j = null;
    try { j = JSON.parse(text); } catch { /* 非 JSON 响应按原文本处理 */ }
    if (!r.ok) {
      const rawErr = j?.error?.message || j?.message || j?.msg || (typeof j?.error === "string" ? j.error : "") || text.trim() || tz("（空）");
      const clean = redactKey(String(rawErr), key).replace(/\s+/g, " ").trim().slice(0, 200) || tz("（空）");
      return { ok: false, status: r.status, message: tz("地址回了 {s}：{msg}", { s: r.status, msg: clean }) };
    }
    const embeddedErr = j && typeof j === "object" && !Array.isArray(j) && (j.error || j.type === "error" || j.success === false)
      ? (j.error?.message || j.message || j.msg || (typeof j.error === "string" ? j.error : ""))
      : null;
    const rawList = j && typeof j === "object" && !Array.isArray(j) && embeddedErr === null
      ? (Array.isArray(j.data) ? j.data : (Array.isArray(j.models) ? j.models : null))
      : null;
    if (!rawList) {
      const what = embeddedErr
        ? redactKey(String(embeddedErr), key).replace(/\s+/g, " ").trim().slice(0, 200)
        : (text.trim() ? redactKey(text.trim(), key).replace(/\s+/g, " ").trim().slice(0, 120) : tz("（空）"));
      return { ok: false, status: r.status, message: tz("拉取模型清单失败：{msg}", { msg: what || tz("（空）") }) };
    }
    const models = [];
    const seen = new Set();
    for (const m of rawList) {
      if (!m || typeof m !== "object") continue;
      let mid = "";
      if (typeof m.id === "string" && m.id.trim()) {
        mid = m.id.trim();
      } else if (typeof m.name === "string" && m.name.trim()) {
        mid = m.name.trim();
        if (v.protocol === "gemini" || /^models\//.test(mid)) mid = mid.replace(/^models\//, "");
      }
      if (!mid || seen.has(mid) || !MODEL_ID_RE.test(mid)) continue;
      if (v.protocol === "openai" && !OPENAI_MODEL_RE.test(mid)) continue;
      seen.add(mid);
      models.push({ id: mid, contextWindow: parseFetchedContextWindow(m) });
      if (models.length >= 500) break;
    }
    return { ok: true, models };
  } catch (e) {
    return { ok: false, message: tz("连不上：{err}", { err: redactKey(e?.message || String(e), key).slice(0, 200) }) };
  }
}
// ── 本机 token 账本（ccapp-billing.json）─────────────────────────────
const BILL_FILE = path.join(CFG.home, "ccapp-billing.json");
// 账本缺字段时 noteTokens 会抛异常，而 server.mjs 不接 uncaughtException（整条 result 会带崩网关）。
// 读进来先补成完整形状；整体不是对象就按空账本处理。
function billShape(j, metaOut = null) {
  if (!j || typeof j !== "object" || Array.isArray(j)) return {};
  if (j.__meta && typeof j.__meta === "object" && !Array.isArray(j.__meta)) {
    if (metaOut && typeof j.__meta.lastBrainBatchId === "string" && j.__meta.lastBrainBatchId) {
      metaOut.lastBrainBatchId = j.__meta.lastBrainBatchId;
    }
    delete j.__meta;
  }
  for (const [id, b] of Object.entries(j)) {
    if (!b || typeof b !== "object" || Array.isArray(b)) { delete j[id]; continue; }
    // 数组元素也要校验：noteTokens/noteBalance 直接按下标读，null/字符串会抛 TypeError 带崩网关
    if (!Array.isArray(b.spends)) b.spends = [];
    else b.spends = b.spends.filter((x) => Array.isArray(x) && x.length >= 2 && Number.isFinite(x[0]) && Number.isFinite(x[1]));
    if (!Array.isArray(b.tok)) b.tok = [];
    else b.tok = b.tok.filter((x) => Array.isArray(x) && x.length >= 4 && Number.isFinite(x[0]) && Number.isFinite(x[1]) && Number.isFinite(x[2]) && Number.isFinite(x[3]));
    if (!b.tokOld || typeof b.tokOld !== "object") b.tokOld = { in: 0, out: 0, cache: 0 };
    else for (const k of ["in", "out", "cache"]) if (typeof b.tokOld[k] !== "number") b.tokOld[k] = 0;
    if (typeof b.spentOld !== "number") b.spentOld = 0;
    if (typeof b.since !== "number") b.since = Date.now();
  }
  return j;
}
// 账本用无原型对象：provider id 为 __proto__ 时不能把 since/spends/tok 写到 Object.prototype
// 语法坏了 / 太大：原文件留底成 .bad-*，不再当空账本、500ms 后整份写回把消费历史清零（0.6.9 审计 195-Z.5）
let billLastBrainBatchId = "";
export const BILL = (() => {
  const out = Object.create(null);
  const meta = { lastBrainBatchId: "" };
  Object.assign(out, loadState(BILL_FILE, { shape: (j) => (isObj(j) ? billShape(j, meta) : undefined) }).data);
  if (meta.lastBrainBatchId) billLastBrainBatchId = meta.lastBrainBatchId;
  return out;
})();
let billSaveT = null;
let billDirty = false;
export function getBillLastBrainBatchId() { return billLastBrainBatchId; }
export function setBillLastBrainBatchId(id) {
  const next = typeof id === "string" ? id : "";
  if (billLastBrainBatchId !== next) {
    billLastBrainBatchId = next;
    billDirty = true;
  }
}
// 直接写目标文件会先截断：写一半被杀/满盘就把整个账本毁了，下次启动只能当空账本。临时文件 + fsync + 换名
export function flushBill(force = false) {
  if (!force && !billSaveT && !billDirty) return true;
  clearTimeout(billSaveT);
  billSaveT = null;
  if (!force && !billDirty) return true;
  const payload = billLastBrainBatchId ? { ...BILL, __meta: { lastBrainBatchId: billLastBrainBatchId } } : BILL;
  const ok = saveState(BILL_FILE, payload, { pretty: false });
  if (ok) billDirty = false;
  return ok;
}
const saveBill = () => { billDirty = true; clearTimeout(billSaveT); billSaveT = setTimeout(() => flushBill(false), 500); };
onShutdown("账本", () => flushBill(false));   // SIGTERM 时防抖还没到点的也写下去（195-W.2）
const billOf = (id) => {
  const b = (BILL[id] ||= {});
  b.since ||= Date.now(); b.spends ||= []; b.spentOld ||= 0; b.tok ||= []; b.tokOld ||= { in: 0, out: 0, cache: 0 };
  return b;
};
const KEEP_MS = 92 * 86400e3;   // 明细留三个月，更早的并进累计

async function fetchJson(url, headers) {
  const r = await fetch(url, { headers, signal: AbortSignal.timeout(15000) });
  const text = await fetchText(r);
  let j = null; try { j = JSON.parse(text); } catch {}
  if (!r.ok) throw new Error(`HTTP ${r.status}：${(j && (j.error?.message || j.message || j.msg)) || text.slice(0, 120)}`);
  return j;
}

/** 一轮结束记 token（按小时合并） */
export function noteTokens(id, u, tsMs = Date.now()) {
  if (!id || !u) return;
  noteAdd(id, [u.input_tokens || 0, u.output_tokens || 0, (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0)], tsMs);
}
/** 运行中的计量（usage.mjs usageMeter）每涨一次记一笔：d.i 是含缓存的输入、d.c 是其中读缓存的、d.o 输出。
 *  以前等 result 才按 result.usage 记：子代理的不在里面、中断的那轮没有 result、跨小时的全算到结束那个小时（0.6.9 审计 195-O.1/O.3/O.4）。
 *  写缓存的那部分并进输入（计量里分不出来） */
export function noteTokenDelta(id, d, tsMs = Date.now()) {
  if (!id || !d) return;
  const add = [Math.max(0, (d.i || 0) - (d.c || 0)), d.o || 0, d.c || 0];
  if (add[0] || add[1] || add[2]) noteAdd(id, add, tsMs);
}
function noteAdd(id, add, tsMs = Date.now()) {
  const b = billOf(id);
  const t = Number.isFinite(Number(tsMs)) && Number(tsMs) > 0 ? Number(tsMs) : Date.now();
  const hour = Math.floor(t / 3600e3) * 3600e3;
  const cut = Date.now() - KEEP_MS;
  if (hour < cut) {
    b.tokOld.in += add[0];
    b.tokOld.out += add[1];
    b.tokOld.cache += add[2];
  } else {
    const last = b.tok[b.tok.length - 1];
    if (last && last[0] === hour) {
      for (let i = 0; i < 3; i++) last[i + 1] += add[i];
    } else if (!last || hour > last[0]) {
      b.tok.push([hour, add[0], add[1], add[2]]);
    } else {
      let idx = -1;
      let insertAt = 0;
      for (let i = b.tok.length - 1; i >= 0; i--) {
        const h = b.tok[i][0];
        if (h === hour) { idx = i; break; }
        if (h < hour) { insertAt = i + 1; break; }
      }
      if (idx >= 0) {
        for (let i = 0; i < 3; i++) b.tok[idx][i + 1] += add[i];
      } else {
        b.tok.splice(insertAt, 0, [hour, add[0], add[1], add[2]]);
      }
    }
    while (b.tok.length && b.tok[0][0] < cut) {
      const x = b.tok.shift();
      b.tokOld.in += x[1];
      b.tokOld.out += x[2];
      b.tokOld.cache += x[3];
    }
  }
  saveBill();
}

// 汇率：界面货币跟语言走（中文显示人民币，其余显示美元），账户币种不同时按汇率换算并标「≈」。半天取一次
// 取不到时退避（0.6.9 审计 195-E.11：以前每次 /api/billing 都重新去等，离线时每次多等十几秒）：
// 失败后 1 分钟内不再试，连续失败翻倍到 1 小时；同时只有一个请求在路上，后来的等它
let FX = null, FX_FAIL = 0, FX_NEXT = 0, FX_FLY = null;
export async function usdCny() {
  if (FX && Date.now() - FX.at < 12 * 3600e3) return FX;
  if (Date.now() < FX_NEXT) return FX;
  if (FX_FLY) return FX_FLY;
  FX_FLY = (async () => {
    try {
      const j = await fetchJson("https://open.er-api.com/v6/latest/USD", {});
      if (j.result === "success" && j.rates && j.rates.CNY) { FX = { rate: +j.rates.CNY, at: Date.now(), src: "open.er-api.com" }; FX_FAIL = 0; return FX; }
      throw new Error("返回不对");
    } catch (e) {
      FX_FAIL++; FX_NEXT = Date.now() + Math.min(3600e3, 60e3 * 2 ** (FX_FAIL - 1));
      log(`汇率获取失败：${e.message}（${Math.round((FX_NEXT - Date.now()) / 60e3)} 分钟内不再试）`);
      return FX;
    } finally { FX_FLY = null; }
  })();
  return FX_FLY;
}

async function billingInfo(id) {
  const v = PROVIDERS_CFG.providers[id];
  if (!v) return { error: tz("没有这家厂商") };
  const out = { id, kind: "none", hasKey: !!String(v.apiKey || "").trim() };
  const b = BILL[id];
  if (b) Object.assign(out, { since: b.since, tok: b.tok, tokOld: b.tokOld });
  return out;
}

export let PROVIDER = BUILTIN_PROVIDER;

/** 逐级回落取密钥：登录类厂商恒为 null，其余按生效厂商自带 → 环境变量 → 历史配置文件 */
function loadApiKey(p) {
  if (!p || p.login) return null;
  if (p.apiKey) return String(p.apiKey).trim();

  // 显式配置过的厂商（ccapp-providers.json 里有它一条），密钥就只认它自己那一条。
  // ⚠️ 这里的"留空"是**故意的**，不是"没配"：官方账户条目留空 = 不注入任何密钥，
  //    让 claude 用 ~/.claude/.credentials.json 里的登录态。
  //    以前没有这道闸，留空会一路回落到 ccapp-config.json —— 那里面躺的是 DeepSeek 的钥匙，
  //    于是切到官方账户时被注成 ANTHROPIC_API_KEY（它优先级高于登录态），
  //    拿 DeepSeek 钥匙打 api.anthropic.com，全网 401。
  if (p && p.explicit) {
    // apiKeyEnv 只认内置厂商的（地址是我们定的）；自定义接口的配置能分享导入，填个别的变量名就把网关环境里的值送去它的地址（v0513b 低-1）
    if (p.apiKeyEnv && !p.custom && /^[A-Z][A-Z0-9_]{0,63}$/.test(p.apiKeyEnv) && process.env[p.apiKeyEnv]) return String(process.env[p.apiKeyEnv]).trim();
    return null;                     // 不注入 = 登录态原样透传
  }

  if (process.env.ANTHROPIC_AUTH_TOKEN) return process.env.ANTHROPIC_AUTH_TOKEN;
  if (process.env.ANTHROPIC_API_KEY) return process.env.ANTHROPIC_API_KEY;

  for (const f of [PATHS.config, path.join(CFG.home, "ccapp-seed.json")]) {
    try {
      const j = JSON.parse(fs.readFileSync(f, "utf8"));
      const k = j.apiKey || j.API_KEY || j.token || j.DEEPSEEK_API_KEY;
      if (k) return k;
    } catch {}
  }
  // 共享区的种子只给开发端（claude-apk）用：cccodroid 从不往那里放密钥，却会在没配密钥时去读 ——
  // 别的应用往那里写一把自己的 key，用户的对话就全走它的账、它在控制台看得到全部提示词（审查 中6）。
  // 显式给了 CCAPP_SEED 的照旧
  if (PREFIX && !process.env.CCAPP_SEED) return null;
  try {
    const j = JSON.parse(fs.readFileSync(SEED_FILE, "utf8"));
    const k = j.apiKey || j.API_KEY || j.token || j.DEEPSEEK_API_KEY;
    if (k) {
      try {
        fs.mkdirSync(path.dirname(PATHS.config), { recursive: true });
        writeAtomic(PATHS.config, JSON.stringify({ apiKey: k }, null, 2), { mode: 0o600 });
        log(`[key] 已从共享位置导入密钥到私有目录`);
        // 导完立刻把共享区那份清空 —— 明文密钥不该在 /sdcard 上多留一秒，
        // 那是任何有存储权限的应用都读得到的地方。密钥已进私有目录，清空不影响使用。
        try {
          writeAtomic(SEED_FILE, "{}");
          log(`[key] 已清空共享区的 seed 文件 ${SEED_FILE}`);
        } catch (e) { log(`[key] 共享区清空失败（不影响使用）: ${e.message}`); }
      } catch (e) { log(`[key] 私有目录写入失败: ${e.message}`); }
      return k;
    }
  } catch {}
  return null;
}

export let API_KEY = null;   // 在 SETTINGS 载入后按「生效厂商」解析
/** 按 id 取一家（0.3.16 起各会话可以用不同的接口）：生效的那家直接给 PROVIDER；配置里没有的给 null */
export function providerById(id) {
  if (!id || id === PROVIDER.id) return PROVIDER;
  if (PROVIDERS_CFG && PROVIDERS_CFG.providers[id]) return pickProvider(id);
  return id === BUILTIN_PROVIDER.id ? BUILTIN_PROVIDER : null;
}
/** 只允许选择保留下来的官方 / Gemini 接口 */
export function isSelectableProvider(id) {
  return !!(id && PRESETS[id] && providerById(id));
}
/** 各家能不能用（有钥匙 / 走登录），给输入栏的模型面板按接口分组用。钥匙本身不出网关 */
export function providerBrief() {
  const ids = PROVIDERS_CFG
    ? Object.entries(PROVIDERS_CFG.providers).filter(([id, v]) => isProviderVisible(id, v)).map(([id]) => id)
    : [BUILTIN_PROVIDER.id];
  // 正在用的那家总会列出来——但 agy-only 下被隐藏的 Claude 预置除外（MIG-10：已迁走，不再列出）
  if (!ids.includes(PROVIDER.id) && isProviderVisible(PROVIDER.id, PROVIDER)) ids.unshift(PROVIDER.id);
  return ids.map((id) => {
    const p = providerById(id);
    return p && { id, label: p.label || id, labelEn: p.labelEn || "", login: !!p.login,
      nativeModels: !!p.nativeModels, usable: isProviderUsable(p), noAcpKeyChannel: !hasAcpKeyChannel(p), active: id === PROVIDER.id,
      keyMode: p.login ? "login" : (keyOf(p) ? "key" : "none"), defaultModel: p.defaultModel || null };
  }).filter(Boolean);
}
/** 这一家的密钥：生效的那家用已解析好的 API_KEY，别家现取（同样的回落规则，见 loadApiKey） */
export function keyOf(p) {
  if (!p || p === PROVIDER) return API_KEY;
  if (p.id === PROVIDER.id && !p.apiKey && !p.apiKeyEnv) return API_KEY;
  return loadApiKey(p);
}

/** 应用当前厂商：更新上游与密钥（升级迁移旧配置里已移除的接口） */
const STALE_BUILTIN_MODEL_RE = /^(?:deepseek|glm-|qwen|kimi|moonshot|minimax|doubao|hunyuan|ernie|step-|yi-)/i;
let MIGRATED_MODEL_CLEARED = false;
export function applyProvider() {
  // 若全局已显式切到有效 Gemini/Antigravity 预设，旧 ccapp-providers.json 残留的 active 不得再误伤有效跟随钉选
  if (SETTINGS.provider && PRESETS[SETTINGS.provider]) {
    PROVIDER_MIGRATED_FROM = null;
  } else if (!SETTINGS.provider && !PROVIDER_MIGRATED_FROM && !PROVIDERS_RAW_HAD_ACTIVE && !MIGRATED_MODEL_CLEARED) {
    // 旧版 BUILTIN_PROVIDER 为 deepseek：无 active 的旧设置里若残留已下线字段、旧第三方模型名或 max 档位，同步走默认迁移清净
    if (SETTINGS_HAD_LEGACY_KEYS
      || STALE_BUILTIN_MODEL_RE.test(String(SETTINGS.model || ""))
      || STALE_BUILTIN_MODEL_RE.test(String(SETTINGS.titleModel || ""))
      || SETTINGS.effort === "max") {
      PROVIDER_MIGRATED_FROM = "deepseek";
    }
  }
  if ((SETTINGS.provider && !PRESETS[SETTINGS.provider])
    || (PROVIDER_MIGRATED_FROM && !MIGRATED_MODEL_CLEARED && !SETTINGS.provider && (SETTINGS.model || SETTINGS.effort || SETTINGS.titleModel))) {
    if (SETTINGS.provider && isLegacyRetiredProvider(SETTINGS.provider)) PROVIDER_MIGRATED_FROM = SETTINGS.provider;
    MIGRATED_MODEL_CLEARED = true;
    log(`[厂商] 旧接口设置已清理（${PROVIDER_MIGRATED_FROM || SETTINGS.provider || "legacy"}），已自动切回 antigravity`);
    SETTINGS.provider = null;
    SETTINGS.model = null;
    SETTINGS.effort = null;
    SETTINGS.titleModel = null;
    try { saveSettings(); } catch (e) { log(`[厂商] 清掉旧 provider 设置失败：${e.message}`); }
  }
  PROVIDER = resolveProvider();
  CFG.upstream = PROVIDER.baseUrl || BUILTIN_PROVIDER.baseUrl;
  API_KEY = loadApiKey(PROVIDER);
}

// PERM_MODES 挪到 config.mjs：settings.mjs 加载时就要用，放这里会因循环依赖在单独导入时撞上暂时性死区（审查 10-30 v0.5.12 低5）
export { PERM_MODES } from "./config.mjs";

// id / explicit 放最后：条目里自带的同名字段不能盖过它们（见 composeProvider）
function pickProvider(id) { return { ...PROVIDERS_CFG.providers[id], id, explicit: !!PROVIDERS_RAW.providers[id] || !!PRESETS[id] }; }
/** 生效厂商：设置里的 provider 优先，其次配置文件 active，最后内置兜底 */
function resolveProvider() {
  const want = SETTINGS.provider;
  if (PROVIDERS_CFG) {
    // explicit=true：这个厂商是配置文件里显式写着的 —— 它的密钥只认自己那一条，
    // 不再往历史配置回落（见 loadApiKey 里那段血泪注释）。
    // explicit：密钥只认这条自己的，不往历史配置回落。唯一例外是老版 DeepSeek ——
    // 它的密钥可能还躺在 ccapp-config.json 里、配置文件里没它这一条。
    // （官方账户条目绝不能回落：那会把 DeepSeek 的钥匙注成 ANTHROPIC_API_KEY，见 loadApiKey）
    const pick = pickProvider;
    if (want && PROVIDERS_CFG.providers[want]) return pick(want);
    const a = PROVIDERS_CFG.active;
    if (a && PROVIDERS_CFG.providers[a]) return pick(a);
  }
  return BUILTIN_PROVIDER;
}

// ── 路由：/api/key /api/providers /api/providers/save /api/providers/delete /api/providers/test /api/billing ──
export async function routeProviders(req, res, u, p) {
  // 老接口：只存密钥。新界面走 /api/providers/save
  if (req.method === "POST" && p === "/api/key") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const k = String(b.apiKey || "").trim();
    if (!k) return sendJson(res, 400, { error: "empty" });
    const r = upsertProvider(b.provider ? String(b.provider) : PROVIDER.id, { apiKey: k });
    return sendJson(res, r.error ? r.status || 400 : 200, r);
  }
  // ── 厂商列表（供界面切换用）──
  if (req.method === "GET" && p === "/api/providers") {
    const list = Object.entries(PROVIDERS_CFG.providers)
      .filter(([id, v]) => isProviderVisible(id, v))
      .map(([id, v]) => providerView(id, v));
    return sendJson(res, 200, {
      active: PROVIDER.id,
      ...(PROVIDER_MIGRATED_FROM ? { migratedFrom: PROVIDER_MIGRATED_FROM } : {}),
      configFile: PROVIDERS_FILE,
      configFound: fs.existsSync(PROVIDERS_FILE),
      providers: list,
    });
  }
  // 存一家：仅接受内置 Google / Gemini 接口
  if (req.method === "POST" && p === "/api/providers/save") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const r = upsertProvider(b.id ? String(b.id) : null, b);
    return sendJson(res, r.error ? r.status || 400 : 200, r);
  }
  if (req.method === "POST" && p === "/api/providers/delete") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const id = String(b.id || "");
    if ([...RUNS.values()].some((r) => !r.ended && r.provider === id) || hasProviderAcpIdleBurst(id)) return sendJson(res, 409, { error: "busy", message: tz("这一家正在用，等这一轮跑完再删。") });
    const previous = PROVIDERS_RAW.providers[id];
    if (!PRESETS[id] && !previous) return sendJson(res, 404, { error: "unknown provider" });
    const wasActive = id === PROVIDER.id;
    // 预置接口只清空用户字段（密钥及 gemini-custom 覆盖项）
    delete PROVIDERS_RAW.providers[id];
    const resetSettings = !PRESETS[id] && SETTINGS.provider === id;
    const settingsOld = resetSettings ? { provider: SETTINGS.provider, model: SETTINGS.model } : null;
    if (resetSettings) { SETTINGS.provider = null; SETTINGS.model = null; }
    try {
      saveProvidersRaw();
    } catch (e) {
      if (previous === undefined) delete PROVIDERS_RAW.providers[id]; else PROVIDERS_RAW.providers[id] = previous;
      if (settingsOld) { SETTINGS.provider = settingsOld.provider; SETTINGS.model = settingsOld.model; }
      throw e;
    }
    if (PRESETS[id]?.protocol === "openai") closeOpenAiIngress();
    if (resetSettings) saveSettings();
    applyProvider();
    dropModelCache();
    try { (await import("./claude.mjs")).clearKeyCache(id, wasActive); }
    catch (e) { log(`[provider] 清理密钥缓存失败：${e.message}`); }
    return sendJson(res, 200, { ok: true });
  }
  if (req.method === "POST" && p === "/api/providers/test") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    return sendJson(res, 200, await testProvider(String(b.id || PROVIDER.id)));
  }
  if (req.method === "POST" && p === "/api/providers/fetch-models") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    return sendJson(res, 200, await fetchProviderModels(b));
  }
  if (req.method === "GET" && p === "/api/billing") {
    return sendJson(res, 200, await billingInfo(String(u.searchParams.get("id") || PROVIDER.id)));
  }
  return NEXT;
}

applyProvider();
export const _billForTest = { billOf, billShape, noteTokens, noteTokenDelta, flushBill, BILL };   // 只给测试用
