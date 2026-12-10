import fs from "node:fs";
import path from "node:path";
import { execFile } from "node:child_process";
import { CFG, PATHS, log } from "./config.mjs";
import { isObj, loadState, saveState, writeAtomic } from "./statefile.mjs";
import { SETTINGS } from "./settings-store.mjs";
import { MODEL_ID_RE, PROVIDER, extraModelsOf, fetchKeyed, keyOf, modelsUrlOk, providerBrief, providerById, usesAcp } from "./providers.mjs";
export { MODEL_ID_RE, extraModelsOf };
import { NEXT, fetchJsonCapped, sendJson } from "./http.mjs";
import { effectiveModel } from "./sessmodel.mjs";
import { hasAgySessionFiles } from "./agy-creds.mjs";

// ── 模型清单（按厂商拉，10 分钟缓存，失败用该厂商的 fallback）─────────
// MODELS 是全局生效那家的清单（老代码直接读它）；每家各自的缓存在 CACHE（0.3.16 起各会话可以用不同的家）
export let MODELS = null, MODELS_AT = 0, MODELS_FOR = null;
const CACHE = new Map();   // 厂商 id → { list, at, sig }
// 清单按「这家此刻的配置」存取：保存前拿到的旧接口对象晚些才去拉，拉回来也只记在旧指纹名下，新配置读不到（#77 复核 M1）。
// MODELS_FOR 存的也是指纹：切了全局接口，上一家的 MODELS 不会被当成新家的
// 前提：接口对象的字段不原地改（改配置都走 upsertProvider / applyProvider 整体换新对象），否则 WeakMap 里的指纹会过时
const SIGS = new WeakMap();
function sigOf(p) {
  let s = SIGS.get(p);
  if (s === undefined) { s = JSON.stringify([p.id, p.baseUrl, p.modelsUrl, p.modelsAuth, p.defaultModel, p.fastModel, p.contextWindow, p.fallbackModels, p.extraModels]); SIGS.set(p, s); }
  return s;
}

/** 模型清单按什么协议猜地址、带什么认证头（MIG-12）：protocol:"gemini" 是“端点讲 Gemini 协议”
 *  的唯一声明（rem-C2），优先于 authStyle/modelsAuth 的旧猜测；旧条件保留作回退。 */
export function isGeminiProvider(p) {
  return !!p && (p.protocol === "gemini" || p.authStyle === "gemini-api-key" || p.modelsAuth === "x-goog-api-key");
}

/** 把不同厂商的 /models 响应归一成同一种形状。
 *  两家形状不同：DeepSeek 用 context_window/max_output_tokens/effort.supported_levels，
 *  官方 /v1/models 用 max_input_tokens/max_tokens/capabilities.*（能力位里带 supported 标记）。 */
export function normalizeModels(j) {
  const raw = Array.isArray(j && j.data) ? j.data
            : Array.isArray(j && j.models) ? j.models : [];
  return raw.filter((m) => m && (m.id || m.name)).map((m) => {
    const normId = String(m.id || String(m.name || '').replace(/^models\//, ''));
    const caps = m.capabilities || {};
    // 官方形状：effort 档位散在 capabilities.effort 底下，键名就是档位名
    // 只收形状对的：档位进命令行，supported_levels 不是数组的话 includes 直接抛错（v0514 复核）
    const LV = ["low", "medium", "high", "xhigh", "max"];
    let effort = m.effort && typeof m.effort === "object" && Array.isArray(m.effort.supported_levels)
      ? { supported_levels: m.effort.supported_levels.filter((x) => LV.includes(x)), default_level: LV.includes(m.effort.default_level) ? m.effort.default_level : null }
      : null;
    if (!effort && caps.effort && typeof caps.effort === "object") {
      const lv = ["low", "medium", "high", "xhigh", "max"]
        .filter((k) => caps.effort[k] && caps.effort[k].supported);
      if (lv.length) effort = { supported_levels: lv, default_level: "high" };
    }
    // 只认已知的输入类型：这串会显示在界面上，厂商 / 第三方接口返回什么都不能原样透传（审查 v0.5.5 Web-M1）
    let mods = Array.isArray(m.input_modalities) ? m.input_modalities.filter((x) => ["text", "image", "audio", "video", "pdf", "document", "file"].includes(x)) : null;
    if (!mods || !mods.length) {
      const img = caps.image_input && caps.image_input.supported;
      mods = img ? ["text", "image"] : ["text"];
    }
    // id / 名字限长：清单可以是导入配置里的内嵌 data:，选中的 id 会进 claude 的命令行（v0514 复核）
    return {
      id: normId.slice(0, 200),
      name: String(m.displayName || m.display_name || (m.id ? m.name : normId) || normId).slice(0, 200),
      context_window: Number(m.context_window || m.contextWindow || m.max_input_tokens || m.inputTokenLimit) || 0,
      max_output_tokens: Number(m.max_output_tokens || m.maxOutputTokens || m.max_tokens || m.outputTokenLimit) || 0,
      input_modalities: mods,
      effort,
    };
  });
}

/** 走官方账户登录（且没填密钥）时：凭据只归 claude 自己管。
 *  Anthropic 条款：第三方不得收集、保存或中转 claude.ai 凭据/会话令牌，登录须走官方流程。
 *  所以这种情况下网关既不读 .credentials.json，也不让请求经过本地桥 —— claude 直连官方。 */
// ── 输入栏模型选单列哪几家 ──
// 以前「走登录」「本机」一律算能用：没登录的官方账户、没下过模型的端侧也挂在选单里，点了用不了（群友 10-31）。
// 官方账户：login.mjs 每次问过 claude auth status 都报到这里；网关刚起还没问过，就看凭据文件在不在。
// 端侧：下过模型（或用自己配的 local-mode.json）才算。用户还能在设置里把某家从选单里藏起来（hidden），配置照留
let LOGGED_IN = null;
export function noteLoggedIn(v) { LOGGED_IN = v == null ? null : !!v; }   // null = 当没问过（测试复位用）
// 上一次探到的登录态（null = 还没问过）：供 login.mjs 判断 false→true 跃变（reg-models F-1）。
export function loggedInKnown() { return LOGGED_IN; }
// A15：agy 登录凭据只认 agy 自己的目录，与 login.mjs 的 hasAgySessionFiles 同口径：
// ~/.gemini/antigravity-cli、~/.config/antigravity、~/.antigravity 里非空的
// cred/token/auth/oauth/session/profile 文件（.json 的还须是合法非空对象）。
// ~/.claude/.credentials.json 是 Claude Code 的凭据，agy 从不读它，不能算 agy 已登录；
// 空目录（A2/A3 同类）也不算。
// reg-models F-3：口径只有一份实现（./agy-creds.mjs），这里直接复用——以前这里是
// 只扫顶层的副本，凭据在子目录时登录页认登录、选单却标“还没就绪”（MIG-14）。
const agySessionFilesReady = () => hasAgySessionFiles();
const loginReady = () => (LOGGED_IN != null ? LOGGED_IN : agySessionFilesReady());
export function providerList() {
  const hide = new Set(Array.isArray(SETTINGS.hiddenProviders) ? SETTINGS.hiddenProviders : []);
  return providerBrief().map((p) => ({
    ...p,
    usable: p.keyMode === "key" ? p.usable : p.login ? loginReady() : p.usable,
    hidden: hide.has(p.id),
  }));
}

export function isLoginMode(p = PROVIDER) {
  // 登录类厂商（订阅登录）上有杂 key 也不得出登录态：key 字段对这类厂商本无意义，
  // 存下它只是误操作；登录态只看 login 标志（C13）。杂 key 的拦截与清理见 providers.mjs 的 upsertProvider。
  return !!(p && p.login);
}

// 登录态拉不了清单（那要用令牌，我们不碰），给一份静态的；厂商配置里写了 fallbackModels 就用那份。
// 别名排前面：claude 自己把它解析成该系列的最新版，最不容易过时。
// 窗口一开始不知道（官方清单要令牌才能拉），跑过一轮后从 result.modelUsage 学到，见 learnWindow。
const LOGIN_MODELS = [
  ["gemini-4-neon", "Gemini 4 Neon"], ["gemini-4-carbon", "Gemini 4 Carbon"],
  ["gemini-4-argon", "Gemini 4 Argon"], ["gemini-4-hydrogen", "Gemini 4 Hydrogen"],
  ["gemini-3.8-flash", "Gemini 3.8 Flash"], ["gemini-3.1-pro", "Gemini 3.1 Pro"],
].map(([id, name]) => ({ id, name, context_window: 0, max_output_tokens: 0, input_modalities: ["text", "image"] }));

// claude --effort 认的全部档位（claude --help 原文：low, medium, high, xhigh, max）；
// agy acp thought_level 认 low / medium / high / xhigh。
const CLAUDE_EFFORT = ["low", "medium", "high", "xhigh", "max"];
const AGY_EFFORT = ["low", "medium", "high", "xhigh"];
export function effortLevelsOf(model, p = PROVIDER) {
  if (p && p.protocol === "openai") return [];
  // 清单可能来自用户可改的 ccapp-providers.json：supported_levels 不是数组时不能原样返回，
  // 否则调用方的 .includes/.join 会抛 TypeError（审查 11-05）
  const lv = model && model.effort && model.effort.supported_levels;
  if (Array.isArray(lv)) return lv;
  // 固定档位模型（effort 信息缺失时也按名字认，见 fixedEffortOf）：档位是写死的，
  // 不得回落到厂商全量档位，否则用户会调一个根本不存在的档位（C17）
  const fixed = model ? fixedEffortOf(model.id, model.name) : null;
  if (fixed) return fixed.supported_levels;
  if (p && (p.group === "antigravity" || p.authStyle === "gemini-api-key")) return AGY_EFFORT;
  return p.nativeModels ? CLAUDE_EFFORT : ["low", "high", "max"];
}

/** 固定档位模型：名字里带档位、id 里没有可归并的 -档位 后缀时，档位是写死的，不是可调的。
 *  (Thinking) 不是 effort 档位：返回空档位表；gpt-oss-120b-medium 这类单档固定名只报自己的档位。
 *  id 或名字缺失时返回 null（不知道，别猜）。 */
function fixedEffortOf(rawId, rawName) {
  const id = String(rawId || ""), name = String(rawName || "");
  if (/\(thinking\)\s*$/i.test(name) || /-thinking$/i.test(id)) return { supported_levels: [], default_level: null };
  const nm = /^(.+?)\s*\((Low|Medium|High|XHigh)\)$/i.exec(name);
  const lm = /^(.+)-(low|medium|high|xhigh)$/i.exec(id);
  if (nm && lm && nm[2].toLowerCase() === lm[2].toLowerCase()) {
    const lv = lm[2].toLowerCase();
    return { supported_levels: [lv], default_level: lv };
  }
  return null;
}

/** 解析 `agy models` 输出为归一化模型家族列表（将 -low/-medium/-high/-xhigh 归并到 effort.supported_levels）。
 *  只收模型行：标题、警告/错误行、旧格式的纯显示名行（没有可用 id）一律丢掉（C11）。
 *  `agy models` 输出里没有窗口信息：context_window / max_output_tokens 记 0 = 未知，不写死 1M/64k，
 *  否则 learnWindow 学到的真实窗口永远纠正不了它（C5）。 */
const AGY_NOISE_LINE = /^(warning|error|info|debug|trace|failed|available models?|models?:|note:)/i;
const AGY_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]*$/;
// 没有连字符/数字的单词不可能是 agy 的模型 slug（标题与旧格式显示名的首词都长这样）；
// 例外是登录态别名（opus/sonnet/haiku/fable），见 LOGIN_MODELS
const AGY_ALIAS_IDS = new Set(["opus", "sonnet", "haiku", "fable"]);
export function parseAgyModelsOutput(raw) {
  const clean = String(raw || "")
    .replace(/\r/g, "\n")
    .split("\n")
    .map((l) => l.trim())
    .filter((l) => l && !/Fetching available models|logging before google\.Init|please sign in/i.test(l));
  const map = new Map();
  const LV_ORDER = ["low", "medium", "high", "xhigh"];
  for (const line of clean) {
    if (AGY_NOISE_LINE.test(line)) continue;
    const m = /^([A-Za-z0-9._:-]+)\s+(.+)$/.exec(line);
    if (!m) continue;
    const rawId = m[1], rawName = m[2].trim();
    // id 里不能有冒号（"WARNING:"、"ERROR:" 之类），且得是带连字符/数字的 slug 或已知别名
    if (!AGY_ID_RE.test(rawId)) continue;
    if (!/[-0-9]/.test(rawId) && !AGY_ALIAS_IDS.has(rawId.toLowerCase())) continue;
    // 识别尾部思考档位后缀（仅当显示名也带 (Low|Medium|High|XHigh) 且非单档固定名如 gpt-oss-120b-medium 时归并）
    const lm = /^(.+)-(low|medium|high|xhigh)$/.exec(rawId);
    const nm = /^(.+?)\s*\((Low|Medium|High|XHigh)\)$/i.exec(rawName);
    if (lm && nm && !/^gpt-oss-/i.test(rawId)) {
      const baseId = lm[1], lv = lm[2].toLowerCase(), baseName = nm[1].trim();
      let rec = map.get(baseId);
      if (!rec) {
        rec = {
          id: baseId,
          name: baseName,
          context_window: 0,
          max_output_tokens: 0,
          input_modalities: ["text", "image"],
          effort: { supported_levels: [], default_level: "high" },
        };
        map.set(baseId, rec);
      }
      if (!rec.effort.supported_levels.includes(lv)) rec.effort.supported_levels.push(lv);
    } else if (!map.has(rawId)) {
      // 未归并的行：固定档位模型（(Thinking)、gpt-oss-120b-medium 这类单档固定名）记下写死的档位（C17）
      map.set(rawId, {
        id: rawId,
        name: rawName,
        context_window: 0,
        max_output_tokens: 0,
        input_modalities: ["text", "image"],
        effort: fixedEffortOf(rawId, rawName),
      });
    }
  }
  const out = [];
  for (const rec of map.values()) {
    if (rec.effort) {
      rec.effort.supported_levels.sort((a, b) => LV_ORDER.indexOf(a) - LV_ORDER.indexOf(b));
      rec.effort.default_level = rec.effort.supported_levels.includes("high")
        ? "high"
        : rec.effort.supported_levels[rec.effort.supported_levels.length - 1] || null;
    }
    out.push(rec);
  }
  return out;
}

const AGY_MODELS_FILE = path.join(CFG.home, ".cache", "hachimia-agy-models.json");
let AGY_RAW_INFLIGHT = null;
const FETCH_INFLIGHT = new Map();

function readAgyModelsDisk() {
  try {
    const j = JSON.parse(fs.readFileSync(AGY_MODELS_FILE, "utf8"));
    if (j && Array.isArray(j.list) && j.list.length && j.list.every((m) => m && typeof m.id === "string")) {
      return { at: Number(j.at) || 0, list: j.list };
    }
  } catch {}
  return null;
}

function writeAgyModelsDisk(list) {
  if (!Array.isArray(list) || !list.length) return;
  try {
    fs.mkdirSync(path.dirname(AGY_MODELS_FILE), { recursive: true });
    writeAtomic(AGY_MODELS_FILE, JSON.stringify({ at: Date.now(), list }));
  } catch {}
}

function clearAgyModelsDisk() {
  try { fs.unlinkSync(AGY_MODELS_FILE); } catch {}
}

export function defaultAgyModelsEnv() {
  const env = {
    ...process.env,
    HOME: CFG.home,
    NO_COLOR: "1",
    // 防止后台 `agy models` 探测触发 auto_updater.go 原地覆写二进制或拉起孤儿 dbus-daemon
    AGY_CLI_DISABLE_AUTO_UPDATE: "true",
    DBUS_SESSION_BUS_ADDRESS: process.env.DBUS_SESSION_BUS_ADDRESS || "unix:path=/nonexistent",
  };
  delete env.GEMINI_API_KEY;
  delete env.GOOGLE_GEMINI_BASE_URL;
  return env;
}

/** 共享单飞执行 `agy models`：models.mjs 与 login.mjs 共用，冷启动时避免并发拉起多个 agy 子进程 */
export function execAgyModelsShared(bin = PATHS.agy, env = null, { timeoutMs = 12000, shared = true } = {}) {
  if (!bin || !fs.existsSync(bin)) {
    return Promise.resolve({ status: 1, stdout: "", stderr: "agy not found" });
  }
  const canShare = shared && bin === PATHS.agy;
  if (canShare && AGY_RAW_INFLIGHT) return AGY_RAW_INFLIGHT;
  const baseEnv = env || defaultAgyModelsEnv();
  const runEnv = {
    ...baseEnv,
    AGY_CLI_DISABLE_AUTO_UPDATE: "true",
    DBUS_SESSION_BUS_ADDRESS: baseEnv.DBUS_SESSION_BUS_ADDRESS || "unix:path=/nonexistent",
  };
  const run = new Promise((resolve) => {
    execFile(bin, ["models"], { cwd: CFG.home, env: runEnv, encoding: "utf8", timeout: timeoutMs, maxBuffer: 2 << 20 }, (err, stdout, stderr) => {
      const status = err ? (typeof err.code === "number" ? err.code : 1) : 0;
      const errMsg = err && !stdout && !stderr ? (err.killed ? "timeout" : err.message || String(err.code || "")) : "";
      resolve({ status, stdout: String(stdout || ""), stderr: String(stderr || errMsg) });
    });
  }).finally(() => {
    if (canShare && AGY_RAW_INFLIGHT === run) AGY_RAW_INFLIGHT = null;
  });
  if (canShare) AGY_RAW_INFLIGHT = run;
  return run;
}

function fetchAgyCliModels() {
  const bin = PATHS.agy;
  if (!bin || !fs.existsSync(bin)) return Promise.resolve([]);
  return execAgyModelsShared(bin, null, { timeoutMs: 12000, shared: true }).then((r) => {
    // 非零退出也保留已打印的清单：部分失败/警告后 exit 1 时 stdout 里往往是完整清单，
    // 丢掉它就只能回落到写死的 fallbackModels（C12；与 login.mjs 的 execAgyModels 同口径）。
    // 没打印出任何模型行时 parse 出空列表，调用方再走 fallback。
    const list = parseAgyModelsOutput(`${r.stdout || ""}\n${r.stderr || ""}`);
    if (list.length) writeAgyModelsDisk(list);
    return list;
  });
}

// 从 result.modelUsage 学到的真实窗口（按模型 id 记，落盘）—— 官方账户拿不到 /models，只能这样补
// 文件是合法原语（null / 数字）时以前 learnWindow 往它身上写属性直接 TypeError，在 child close 回调里把网关带走（P1-16 / 195-Z.9）
const windowsShape = (j) => {
  if (!isObj(j)) return undefined;
  const out = {};
  for (const [k, v] of Object.entries(j)) {
    if (!isObj(v)) continue;
    const cw = Number(v.context_window);
    if (!Number.isFinite(cw) || cw <= 0) continue;
    out[k] = { context_window: cw, max_output_tokens: Number(v.max_output_tokens) || 0 };
  }
  return out;
};
let WINDOWS = loadState(PATHS.windows, { shape: windowsShape, fallback: () => ({}) }).data;
/** 从 result.modelUsage 学窗口并落盘。返回是否真的学到（写入或此前已存有同一值）：
 *  MIG-2：守卫从 nativeModels 改为“ACP 路径可学”——原生厂商、antigravity 组、
 *  gemini-api-key 认证、protocol:"gemini" 声明的厂商都可学；纯 bearer 的第三方厂商
 *  （Claude 路径的旧守卫）仍不学。返回 false 时调用方（feedAcpWindow）不得谎报已写入。 */
export function learnWindow(result, p = PROVIDER) {
  if (!p || p.protocol === "openai") return false;
  const acpLearnable = p.nativeModels || p.group === "antigravity" || p.authStyle === "gemini-api-key"
    || p.authType === "gemini-api-key" || p.protocol === "gemini";
  if (!acpLearnable) return false;
  let learned = false;
  let changed = false;
  for (const [id, u] of Object.entries((result && result.modelUsage) || {})) {
    const w = { context_window: Number(u && u.contextWindow) || 0, max_output_tokens: Number(u && u.maxOutputTokens) || 0 };
    if (!w.context_window) continue;
    learned = true;
    // 别名也记一份（opus → claude-opus-5-5 是 init 里看到的），下次列表里别名那项也有窗口
    for (const k of [id, ...Object.keys(ALIAS_SEEN).filter((a) => ALIAS_SEEN[a] === id)]) {
      if (JSON.stringify(WINDOWS[k]) !== JSON.stringify(w)) { WINDOWS[k] = w; changed = true; }
    }
  }
  if (changed) saveState(PATHS.windows, WINDOWS);
  return learned;
}
/** 别名（opus）学不到窗口 —— modelUsage 里记的是全名；别名就借 init 报过的那个全名 */
export const ALIAS_SEEN = {};
export function withWindows(list, p = null) {
  if (p?.protocol === "openai") return list;
  return list.map((m) => {
    const w = WINDOWS[m.id];
    return w && !m.context_window ? { ...m, ...w } : m;
  });
}

// ── 自定义模型 / 声明窗口（无外部目录拉取）───────────────────────────
const okWindow = (n) => Number.isInteger(n) && n >= 1024 && n <= 16777216;
export function withConfigured(list, p) {
  if (!p || !p.custom || p.login) return list;
  const n = Number(p.contextWindow), cw = okWindow(n) ? n : 0;
  const ids = [...new Set([p.defaultModel, p.fastModel].filter((x) => typeof x === "string" && x))];
  const one = (id, w) => ({ id, context_window: w, max_output_tokens: 0, input_modalities: p.inlineImages ? ["text", "image"] : ["text"], effort: null, configured: true });
  let out = !list.length ? ids.map((id) => one(id, cw))
    : cw ? list.map((m) => (ids.includes(m.id) && !m.context_window ? { ...m, context_window: cw, configured: true } : m)) : list;
  const more = extraModelsOf(p).filter((e) => !out.some((m) => m.id === e.id));
  if (more.length) out = [...out, ...more.map((e) => one(e.id, e.contextWindow || cw))];
  const miss = ids.filter((id) => !out.some((m) => m.id === id));
  if (miss.length) out = [...out, ...miss.map((id) => one(id, cw))];
  return out;
}

// 清空 / 让它过期：别的模块改不了这几个变量（ES 模块的导入是只读的），走这两个函数
// 代次：接口配置一改就加一。改之前发出去、改之后才回来的清单请求只交给当时的调用方，不再写回缓存（#77）
let CACHE_GEN = 0, REQ_SEQ = 0;
export function dropModelCache() {
  CACHE_GEN++; MODELS = null; MODELS_AT = 0; MODELS_FOR = null; CACHE.clear();
  FETCH_INFLIGHT.clear(); AGY_RAW_INFLIGHT = null; clearAgyModelsDisk();
}
export function expireModelCache() { CACHE_GEN++; MODELS_AT = 0; for (const c of CACHE.values()) c.at = 0; FETCH_INFLIGHT.clear(); }   // 在途的旧结果别把过期的又续上（复核 L1）

/** p：哪家（缺省 = 全局生效的）。按家各缓存 10 分钟；全局那家的结果同时放进 MODELS。
 *  guess：自定义 Gemini 端点没填清单地址时去猜 /v1beta/models。 */
export async function fetchModels(force, p = PROVIDER, { guess = false } = {}) {
  const gen = CACHE_GEN, list = await fetchModelsOf(p, force, guess);
  if (gen === CACHE_GEN && p.id === PROVIDER.id) { const c = CACHE.get(p.id); MODELS = c && c.sig === sigOf(p) ? c.list : list; MODELS_AT = Date.now(); MODELS_FOR = sigOf(p); }
  return list;
}
async function fetchModelsOf(p, force, guess) {
  const sig = sigOf(p), c0 = CACHE.get(p.id), c = c0 && c0.sig === sig ? c0 : null, gen = CACHE_GEN, seq = ++REQ_SEQ;
  const keep = (list, ttl = true) => {
    const cur = CACHE.get(p.id);
    if (gen === CACHE_GEN && !(cur && cur.sig === sig && cur.seq > seq)) CACHE.set(p.id, { list, at: ttl ? Date.now() : 0, sig, seq });
    return list;
  };
  if (!force && c && c.at && Date.now() - c.at < 600000) return c.list;
  const flightKey = !force ? `${p.id}|${sig}|${guess ? 1 : 0}|${gen}` : null;
  if (flightKey && FETCH_INFLIGHT.has(flightKey)) return FETCH_INFLIGHT.get(flightKey);

  const work = (async () => {
    if (isLoginMode(p)) {
      if (p.group === "antigravity" && PATHS.agy && fs.existsSync(PATHS.agy)) {
        if (!force && hasAgySessionFiles()) {
          const disk = readAgyModelsDisk();
          if (disk && disk.list.length) {
            keep(disk.list);
            const t = setTimeout(() => {
              fetchAgyCliModels().then((live) => {
                if (live.length && gen === CACHE_GEN) {
                  CACHE.set(p.id, { list: live, at: Date.now(), sig, seq: ++REQ_SEQ });
                  if (p.id === PROVIDER.id && sigOf(PROVIDER) === sig) { MODELS = live; MODELS_AT = Date.now(); MODELS_FOR = sig; }
                }
              }).catch(() => {});
            }, 1500);
            t.unref?.();
            return disk.list;
          }
        }
        const liveList = await fetchAgyCliModels();
        if (liveList.length) return keep(liveList);
      }
      return keep((p.fallbackModels && p.fallbackModels.length) ? p.fallbackModels : LOGIN_MODELS);
    }

    // OpenAI 兼容接口从自身 /models 获取清单；返回 ID 会原样经本机 Gemini 桥路由到上游。
    if (p.protocol === "openai") {
      const key = keyOf(p);
      if (key && p.baseUrl) {
        try {
          const base = String(p.baseUrl).replace(/\/+$/, "");
          const url = /\/chat\/completions$/i.test(base) ? base.replace(/\/chat\/completions$/i, "/models") : base + "/models";
          const headers = { authorization: `Bearer ${key}` };
          const r = await fetchKeyed(url, { headers, signal: AbortSignal.timeout(15000) });
          if (r.ok) {
            const list = normalizeModels(await fetchJsonCapped(r)).filter((m) => /^[A-Za-z0-9_][A-Za-z0-9_.:/@+-]{0,199}$/.test(m.id)).slice(0, 500);
            if (list.length) {
              log(`[${p.id}] OpenAI 模型清单：${list.map((m) => m.id).join(", ")}`);
              return keep(list);
            }
          } else log(`[${p.id}] 拉 OpenAI 模型清单失败 HTTP ${r.status}`);
        } catch (e) { log(`[${p.id}] 拉 OpenAI 模型清单出错：${e.message}`); }
      }
      return keep(withConfigured(p.fallbackModels || [], p));
    }

    const inline = inlineModels(p.modelsUrl);
    if (inline) {
      const list = withConfigured(mergeKnown(inline, p.fallbackModels, true), p);
      if (list.length) return keep(list);
    }

    const key = keyOf(p);
    const pull = async (url) => {
      try {
        const headers = {};
        if (key) {
          if (isGeminiProvider(p)) {
            headers["x-goog-api-key"] = key;
          } else if (p.modelsAuth === "x-api-key") {
            headers["x-api-key"] = key;
            headers["anthropic-version"] = "2023-06-01";
          } else if (p.modelsAuth !== "none") {
            headers.Authorization = `Bearer ${key}`;
          }
        }
        const r = await fetchKeyed(url, { headers, signal: AbortSignal.timeout(15000) });
        if (r.ok) {
          const list = withConfigured(mergeKnown(normalizeModels(await morePages(url, headers, await fetchJsonCapped(r))), p.fallbackModels), p);
          if (list.length) {
            log(`[${p.id}] 模型清单：${list.map((m) => m.id).join(", ")}`);
            return list;
          }
        }
        log(`[${p.id}] 拉模型清单失败 HTTP ${r.status}${url !== p.modelsUrl ? `（试 ${url}）` : ""}`);
      } catch (e) {
        log(`[${p.id}] 拉模型清单出错: ${e.message}${url !== p.modelsUrl ? `（试 ${url}）` : ""}`);
      }
      return null;
    };
    if (p.modelsUrl && (key || p.modelsAuth === "none") && modelsUrlOk(p)) {
      const list = await pull(p.modelsUrl);
      if (list) return keep(list);
    } else if (!p.modelsUrl && p.custom && key && (guess || GUESSED.has(sig))) {
      const hit = GUESSED.get(sig);
      for (const url of hit ? [hit] : guessModelsUrls(p.baseUrl)) {
        if (!modelsUrlOk({ baseUrl: p.baseUrl, modelsUrl: url })) continue;
        const list = await pull(url);
        if (list) { GUESSED.set(sig, url); return keep(list); }
      }
      if (hit) GUESSED.delete(sig);
    }
    const skipped = !p.modelsUrl && p.custom && key && !guess && !GUESSED.has(sig);
    return keep(c && c.list ? c.list
      : withConfigured((p.fallbackModels || []).map((m) => ({ context_window: 0, max_output_tokens: 0, input_modalities: ["text"], effort: null, ...m })), p), !skipped);
  })().finally(() => {
    if (flightKey && FETCH_INFLIGHT.get(flightKey) === work) FETCH_INFLIGHT.delete(flightKey);
  });
  if (flightKey) FETCH_INFLIGHT.set(flightKey, work);
  return work;
}
const GUESSED = new Map();
/** 由接口地址猜 Gemini 清单地址：去掉末尾 /v1beta(/models) 拼 /v1beta/models，再试根路径 /v1beta/models */
export function guessModelsUrls(baseUrl) {
  let u; try { u = new URL(String(baseUrl || "")); } catch { return []; }
  const root = u.origin;
  let p = u.pathname.replace(/\/+$/, "");
  for (let i = 0; i < 3; i++) {
    const m = /\/(v1beta|v1|models)$/i.exec(p);
    if (!m) break;
    p = p.slice(0, -m[0].length);
  }
  const out = [];
  const add = (x) => { if (!out.includes(x)) out.push(x); };
  add(root + p + "/v1beta/models");
  add(root + "/v1beta/models");
  return out;
}
/** 分页的清单：顺着翻页标记接着拉，最多 10 页。
 *  Anthropic 官方 /v1/models：data + has_more / last_id（after_id）。
 *  Google Gemini /v1beta/models：models + nextPageToken（pageToken），未指定 pageSize 时每页 50 条（C8）。
 *  不分页的厂商第一页里没有翻页标记，原样返回；后面哪页出错就用已经拿到的（0.6.9 审计 195-U.7） */
async function morePages(url, headers, j) {
  if (j && Array.isArray(j.models) && typeof j.nextPageToken === "string" && j.nextPageToken) {
    const models = [...j.models];
    let token = j.nextPageToken;
    for (let i = 0; i < 9 && token; i++) {
      try {
        const u = new URL(url);
        u.searchParams.set("pageToken", token);
        const r = await fetchKeyed(u.href, { headers, signal: AbortSignal.timeout(15000) });
        if (!r.ok) { try { await r.body?.cancel(); } catch {} break; }
        const cur = await fetchJsonCapped(r);
        if (!cur || !Array.isArray(cur.models)) break;
        models.push(...cur.models);
        token = typeof cur.nextPageToken === "string" ? cur.nextPageToken : "";
      } catch (e) { log(`拉模型清单第 ${i + 2} 页出错: ${e.message}`); break; }
    }
    const out = { ...j, models };
    if (!token) delete out.nextPageToken;
    return out;
  }
  if (!j || !Array.isArray(j.data)) return j;
  const data = [...j.data];
  let cur = j;
  for (let i = 0; i < 9 && cur && cur.has_more === true && typeof cur.last_id === "string" && cur.last_id; i++) {
    try {
      const u = new URL(url);
      u.searchParams.set("after_id", cur.last_id);
      if (!u.searchParams.has("limit")) u.searchParams.set("limit", "1000");
      const r = await fetchKeyed(u.href, { headers, signal: AbortSignal.timeout(15000) });
      if (!r.ok) { try { await r.body?.cancel(); } catch {} break; }
      cur = await fetchJsonCapped(r);
      if (!cur || !Array.isArray(cur.data) || !cur.data.length) break;
      data.push(...cur.data);
    } catch (e) { log(`拉模型清单第 ${i + 2} 页出错: ${e.message}`); break; }
  }
  return { ...j, data };
}
/** data: 形式的内嵌清单 → 归一后的列表；不是 data: 或解不开就 null。只认 JSON，限 256 KB */
export function inlineModels(url) {
  if (typeof url !== "string" || !/^data:/i.test(url) || url.length > 512 << 10) return null;
  const m = /^data:application\/json(;charset=[\w-]+)?(;base64)?,(.*)$/is.exec(url);
  if (!m) return null;
  try {
    const text = m[2] ? Buffer.from(m[3], "base64").toString("utf8") : decodeURIComponent(m[3]);
    if (text.length > 256 << 10) return null;
    const list = normalizeModels(JSON.parse(text));
    return list.length ? list : null;
  } catch { return null; }
}

function cacheOf(p) { const c = CACHE.get(p.id); return c && c.sig === sigOf(p) ? c : null; }
/** 已缓存的那家清单（不发请求）；没拉过就是目录里写的（配了内嵌清单就用它，冷启动也拿得到窗口） */
export function cachedModels(p = PROVIDER) {
  const c = cacheOf(p);
  const list = (c && c.list) || (MODELS_FOR === sigOf(p) && MODELS);
  if (list) return withWindows(list, p);
  const inline = inlineModels(p.modelsUrl);
  return withWindows(withConfigured(inline ? mergeKnown(inline, p.fallbackModels, true) : p.fallbackModels || [], p), p);
}
/** 这家的清单拉过没有（过期的也算）：拉过就不必让这一轮干等网络 */
export function modelsCached(p = PROVIDER) {
  const c = cacheOf(p);
  return !!((c && c.list) || (MODELS_FOR === sigOf(p) && MODELS));
}

/** 厂商的 /models 多是 OpenAI 形状：不报窗口，还混着向量、语音、画图模型。
 *  自动发现去掉明显不能对话的；用户显式内嵌的清单不凭名字过滤。窗口按同名补，不知道就留 0。 */
function mergeKnown(list, known, configured = false) {
  const byId = new Map((known || []).filter((m) => m && typeof m.id === "string").map((m) => [m.id, m]));
  return list
    .filter((m) => m && typeof m.id === "string" && (configured || !/embed|rerank|tts|asr|whisper|speech|audio|wanx|cogview|cogvideo|image-|moderation/i.test(m.id)))
    .map((m) => {
      const k = byId.get(m.id);
      if (!k) return m;
      return { ...m, name: m.name && m.name !== m.id ? m.name : (k.name || m.id),
        context_window: m.context_window || k.context_window || 0,
        max_output_tokens: m.max_output_tokens || k.max_output_tokens || 0,
        effort: m.effort || k.effort || null };
    });
}

/** claude 的 --effort 档位比 DeepSeek 多，收敛到该模型真正支持的档位。
 *  没设过（want 为空）就保持不设 —— 由模型自己决定，别替用户做主。 */
export function normEffort(model, want, p = PROVIDER) {
  if (!want) return null;
  const ok = effortLevelsOf(model, p);
  if (ok.includes(want)) return want;
  return (model && model.effort && model.effort.default_level) || null;
}

/** 压缩线 = min(设置的自动压缩窗口, 模型窗口)；第三方型号不知道窗口时 claude 按 200k 算 */
/** 第三方型号没设压缩线时网关给的默认线（11-07 群友：deepseek-flash 涨到 1M 也不压缩）。
 *  网关原先对第三方带着 CLAUDE_CODE_DISABLE_UNKNOWN_MODEL_WINDOW_ENFORCEMENT（已去掉，见 claudeEnv），claude 这时不按阈值压，
 *  只等接口报「prompt is too long」；DeepSeek 报的是「maximum context length」，claude 认不出，于是一路涨到撞窗口，
 *  撞上之后连手动 /compact 都发不出去（全文 + 32k 输出超窗口）。所以窗口已知时总给一条线：
 *  窗口的八成，且至少给总结请求留 40k；claude 只认 100k–1M（大了按 1M、2.1.311 实测），够不着 100k 的窗口不给。
 *  原生厂商（claude 认得模型）和端侧小模型不给，见 claudeEnv */
export function defaultCompactLine(win, p) {
  if (!p || p.nativeModels || !(win > 0)) return null;
  const n = Math.floor(Math.min(win * 0.8, win - 40000, 1000000) / 1000) * 1000;
  return n >= 100000 ? n : null;
}
/** 自动压缩线边界（100k～1M）与生效值 */
export const AC_BOUNDS = [1e5, 1e6];
export const clampAutoCompact = (n) => Math.min(AC_BOUNDS[1], Math.max(AC_BOUNDS[0], Math.round(n)));
export function effectiveAutoCompact() {
  if (SETTINGS.autoCompactWindow) return clampAutoCompact(SETTINGS.autoCompactWindow);
  try {
    const j = JSON.parse(fs.readFileSync(path.join(CFG.home, ".claude", "settings.json"), "utf8"));
    const n = Number(j.autoCompactWindow);
    if (Number.isFinite(n) && n > 0) return clampAutoCompact(n);
  } catch {}
  return null;
}

/** ACP（agy）路径没设压缩线时的默认线：与 defaultCompactLine 同一套八成规则，
 *  但原生厂商也适用 —— agy 不读 CLAUDE_CODE_AUTO_COMPACT_WINDOW，defaultCompactLine 对原生恒返回 null，
 *  ACP 模式在默认配置下就没有任何阈值压缩保护（C9）。
 *  ACP 由网关自己按线发 /compact，没有 claude 的 100k 下限；只要求给总结留 40k。
 *  注意：触发回退（run.mjs 的 ACP 轮后比较）还不在本函数里，那一步在 B 片跟进；这里只提供默认值本身。 */
export function defaultAcpCompactLine(win, p) {
  if (!p || !(win > 0)) return null;
  const n = Math.floor(Math.min(win * 0.8, win - 40000, 1000000) / 1000) * 1000;
  return n >= 40000 ? n : null;
}
export function compactLineOf(set, win, p, acp = false) {
  if (!set) return null;
  // MIG-3：ACP 下触发侧（run.mjs 的 acpAutoCompactLine）直接用用户设的值，不按窗口兜底；
  // 显示侧也一样：窗口未知时不再按 Claude 的 200k 截断，否则界面写的线与实际触发的线脱节。
  if (acp && !(win > 0)) return set;
  const w = win > 0 ? win : (p && !p.nativeModels ? 200000 : 0);
  return w ? Math.min(set, w) : set;
}

/** MIG-3：显示侧真正生效的压缩线（/api/models 与 /autocompact 共用，与 run.mjs 的
 *  acpAutoCompactLine 同口径）：ACP 模式下默认线走 defaultAcpCompactLine（原生厂商也适用），
 *  Claude 模式下走 defaultCompactLine。返回 { compactLine, compactDefault, acpMode }。 */
export function effectiveCompactLines(win, p) {
  const acp = usesAcp(p);
  const set = effectiveAutoCompact();
  const dflt = acp ? defaultAcpCompactLine(win, p) : defaultCompactLine(win, p);
  return {
    compactLine: compactLineOf(set, win, p, acp) ?? dflt,
    compactDefault: set ? null : dflt,
    acpMode: acp,
  };
}

// ── 路由：/api/models ──
export async function routeModels(req, res, u, p) {
  // ── DeepSeek 模型清单 ──
  if (req.method === "GET" && p === "/api/models") {
    // ?sid=：按这个会话记下的接口 / 模型 / 档位回（0.3.16 起每个会话各用各的）；不给就是全局默认
    // ?model= / ?effort= / ?provider=：还没会话号的新会话在面板里先选了（前端暂存，随第一条消息带走），按选的回
    // ?browse=接口：面板里点开别的接口看它的模型（只换清单，current 仍是这个会话的）
    const sid = u.searchParams.get("sid") || "", q = (k) => (u.searchParams.has(k) ? u.searchParams.get(k) : null);
    const now = effectiveModel(sid, q("project"), { provider: q("provider"), model: q("model"), effort: q("effort") });
    const pp = providerById(now.provider) || PROVIDER;
    const bp = (u.searchParams.get("browse") && providerById(u.searchParams.get("browse"))) || pp;
    const ms = withWindows(await fetchModels(u.searchParams.get("refresh") === "1", bp, { guess: true }), bp);
    const own = withWindows(bp === pp ? ms : cachedModels(pp), pp);
    // 只认同名：指定了（或那家有默认型号）却不在清单里，能力和窗口就是不知道，别借第一项的（#82，和 currentModelInfo 一致）
    const want = now.model || pp.defaultModel;
    const cur = (want ? own.find((m) => m.id === want) : own[0]) || {};
    const lines = effectiveCompactLines(Number(cur.context_window) || 0, pp);
    return sendJson(res, 200, {
      models: ms,
      current: now.model || null,
      // 给前端判"这家用不用得着挑模型"：官方账户不挑就是用它的默认
      provider: pp.id,                       // 这个会话用的那家
      listProvider: bp.id,                   // models 是哪家的
      globalProvider: PROVIDER.id,
      providers: providerList(),
      nativeModels: !!bp.nativeModels,
      defaultModel: bp.defaultModel || null,
      effort: now.effortRun || null,          // 真跑时的档位（跟来的档位那家不支持时已换过）
      effortLevels: effortLevelsOf(cur, pp),
      // 原生厂商的默认档位由 claude 按模型定，我们不知道就别瞎报
      effortDefault: (cur.effort && cur.effort.default_level) || (pp.nativeModels || pp.protocol === "openai" ? null : "high"),
      // 真实窗口 —— 前端用量条和门限都按它算，不写死
      contextWindow: Number(cur.context_window) || 0,
      maxOutputTokens: Number(cur.max_output_tokens) || 0,
      autoCompactWindow: effectiveAutoCompact(),
      // 真正生效的压缩线：设得比模型窗口还大时，claude 按窗口来（不知道窗口的第三方型号按 200k 算），
      // 界面别把 528k 当成压缩线报（#67）。设置页的输入框仍显示 autoCompactWindow。
      // MIG-3：ACP 模式下按 ACP 默认线（原生厂商也给八成线），与触发侧一致；acpMode 供前端滑块区分口径。
      compactLine: lines.compactLine,
      // 没设、由网关给了默认线（第三方型号）：设置页的滑块按它画，别再说「交给 claude」
      compactDefault: lines.compactDefault,
      acpMode: lines.acpMode,
    });
  }
  return NEXT;
}
