// ─────────────────────────────────────────────────────────────────────
//  teamwork-guard.mjs —— 防双环套娃全局 PreToolUse 钩子 + 非 OAuth 团队兼容插件
//
//  1. ~/.gemini/config/plugins/hachimia-recursion-guard/guard.mjs
//     并以非破坏式原子写合并进全局 ~/.gemini/config/hooks.json（覆盖全部代理含 /swarm worker）：
//     - 全模式底线（含 Google OAuth）：R1 子节点禁 run_workflow、R2a workflow 子节点禁 invoke_subagent、
//       R3 子节点禁 swarm(action="add") 与 define_subagent（OAuth 下绝不误伤原生 /teamwork 与 /boost）
//     - OpenAI / Gemini API Key（非 OAuth）额外规则：R2b 子节点全禁 invoke_subagent、
//       R3 根会话禁 define_subagent(EnableSubagentTools: true)、R4 策略 A 根会话默认禁 run_workflow
//       （保留环境变量/配置放行开关）、单会话派生总预算 ≤ 16、单次 swarm.add 批量 ≤ 4
//  2. ~/.gemini/config/plugins/hachimia-teamwork-compat/
//     - 3 个工具白名单硬沙箱叶角色：hachimia-team-researcher / hachimia-team-implementer / hachimia-team-reviewer
//     - 极简 rules/AGENTS.md（< 120 token）
//  3. 非 OAuth 模式 /teamwork 与 /boost 受控兼容展开（Google OAuth 100% 原样透传）
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import { CFG, log, tz } from "./config.mjs";
import { writeAtomic } from "./statefile.mjs";

export const MANAGED_PLUGINS_VER = "1";
export const RECURSION_GUARD_PLUGIN = "hachimia-recursion-guard";
export const TEAMWORK_COMPAT_PLUGIN = "hachimia-teamwork-compat";
export const RECURSION_GUARD_MATCHER = "run_workflow|invoke_subagent|define_subagent|swarm";

const BAD_HOOKS_KEEP = 3;

/** 精准识别厂商协议类别："openai" | "gemini" | "antigravity"（Google OAuth） */
export function providerProtocolOf(p) {
  if (!p || typeof p !== "object") return "antigravity";
  const raw = String(p.protocol || "").trim().toLowerCase();
  if (raw === "openai") return "openai";
  if (!p.login && (raw === "gemini" || p.authStyle === "gemini-api-key" || p.authType === "gemini-api-key")) {
    return "gemini";
  }
  return "antigravity";
}

function isSymlink(p) {
  try { return fs.lstatSync(p).isSymbolicLink(); } catch { return false; }
}

function isPlainObj(v) {
  return !!v && typeof v === "object" && !Array.isArray(v);
}

function shellQuote(s) {
  return "'" + String(s).replace(/'/g, "'\\''") + "'";
}

function isManagedPluginDir(pluginDir, pjPath) {
  if (!fs.existsSync(pluginDir)) return true;
  try {
    const j = JSON.parse(fs.readFileSync(pjPath, "utf8"));
    return !!(j && typeof j === "object" && j.managedBy === "hachimia");
  } catch {
    return false;
  }
}

function backupBadHooksFile(hooksPath, rawText) {
  const dir = path.dirname(hooksPath);
  const base = path.basename(hooksPath) + ".bad-";
  try {
    const existing = fs.readdirSync(dir).filter((n) => n.startsWith(base)).sort();
    for (const name of existing) {
      const full = path.join(dir, name);
      if (isSymlink(full)) continue;
      try {
        if (fs.readFileSync(full, "utf8") === rawText) {
          return full;
        }
      } catch { /* 读取已有备份失败则继续创建新备份 */ }
    }
    const stamp = new Date().toISOString().replace(/[:.]/g, "-");
    const dst = path.join(dir, `${base}${stamp}`);
    if (!writeAtomic(dst, rawText, { mode: 0o600 })) return null;
    const all = fs.readdirSync(dir).filter((n) => n.startsWith(base)).sort();
    for (const old of all.slice(0, Math.max(0, all.length - BAD_HOOKS_KEEP))) {
      try { fs.rmSync(path.join(dir, old), { force: true }); } catch { /* 清理旧备份失败可忽略 */ }
    }
    return dst;
  } catch {
    return null;
  }
}

const GUARD_PLUGIN_JSON = JSON.stringify({
  name: RECURSION_GUARD_PLUGIN,
  version: "1.0.0",
  displayName: "hachimia Recursion Guard",
  description: "Prevents subagent/workflow recursion loops and enforces bounded delegation budgets.",
  managedBy: "hachimia",
}, null, 2) + "\n";

/** 生成自包含的全局 PreToolUse 守卫脚本（只依赖 Node 内置模块，零外部路径耦合） */
export function renderRecursionGuardScript() {
  return `#!/usr/bin/env node
// Managed by hachimia (${RECURSION_GUARD_PLUGIN} v${MANAGED_PLUGINS_VER})
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const WF_MARKER = "When you are done, call the finish tool with your result.";
const GUARDED_TOOLS = new Set(["run_workflow", "invoke_subagent", "define_subagent", "swarm"]);
const DEFAULT_MAX_SPAWNS = 16;
const DEFAULT_SWARM_BATCH_MAX = 4;
const LOCK_STALE_MS = 5000;
const LOCK_WAIT_MS = 1500;
const TRANSCRIPT_LINE1_CAP = 262144;
const STATE_TTL_MS = 7 * 24 * 3600 * 1000;

function allow() {
  process.stdout.write('{"decision":"allow"}\\n');
  process.exit(0);
}

function deny(reason) {
  process.stdout.write(JSON.stringify({ decision: "deny", reason: String(reason || "Denied by hachimia recursion guard.") }) + "\\n");
  process.exit(0);
}

function envTruthy(v) {
  return /^(?:1|true|yes|on)$/i.test(String(v ?? "").trim());
}

function positiveInt(raw, fallback) {
  const n = Number(raw);
  return Number.isInteger(n) && n > 0 ? n : fallback;
}

function detectProtocol(env) {
  const explicit = String(env.CCAPP_PROTOCOL || "").trim().toLowerCase();
  if (explicit === "openai" || explicit === "gemini" || explicit === "antigravity") return explicit;
  const base = String(env.GOOGLE_GEMINI_BASE_URL || "").trim();
  if (/^http:\\/\\/127\\.0\\.0\\.1:\\d+/i.test(base)) return "openai";
  if (String(env.GEMINI_API_KEY || "").trim()) return "gemini";
  return "antigravity";
}

function isTruthyFlag(v) {
  return v === true || v === 1 || /^(?:true|1)$/i.test(String(v ?? "").trim());
}

function calcSwarmBatch(args) {
  const tasksLen = Array.isArray(args?.tasks) ? args.tasks.length : 0;
  const rawN = args?.n;
  let nVal = 0;
  if (rawN != null && String(rawN).trim() !== "") {
    const num = Number(rawN);
    if (num > 0) nVal = Number.isFinite(num) ? Math.ceil(num) : Number.MAX_SAFE_INTEGER;
  }
  return Math.max(1, tasksLen, nVal);
}

function transcriptHasWfMarker(transcriptPath) {
  if (typeof transcriptPath !== "string" || !transcriptPath.trim()) return false;
  try {
    const st = fs.lstatSync(transcriptPath);
    if (!st.isFile() || st.isSymbolicLink()) return false;
    const fd = fs.openSync(transcriptPath, "r");
    try {
      const limit = Math.min(st.size, TRANSCRIPT_LINE1_CAP);
      const chunkBuf = Buffer.alloc(16384);
      let offset = 0;
      let text = "";
      while (offset < limit) {
        const toRead = Math.min(chunkBuf.length, limit - offset);
        const n = fs.readSync(fd, chunkBuf, 0, toRead, offset);
        if (n <= 0) break;
        offset += n;
        const part = chunkBuf.subarray(0, n).toString("utf8");
        const nl = part.indexOf("\\n");
        if (nl >= 0) {
          text += part.slice(0, nl);
          break;
        }
        text += part;
        if (text.includes(WF_MARKER)) return true;
      }
      return text.includes(WF_MARKER);
    } finally {
      fs.closeSync(fd);
    }
  } catch {
    return false;
  }
}

function sleepSync(ms) {
  const sab = new SharedArrayBuffer(4);
  const view = new Int32Array(sab);
  Atomics.wait(view, 0, 0, ms);
}

function writeFileAtomic(file, content) {
  const tmp = file + "." + process.pid + "." + crypto.randomBytes(6).toString("hex") + ".tmp";
  let fd = null;
  try {
    fd = fs.openSync(tmp, fs.constants.O_WRONLY | fs.constants.O_CREAT | fs.constants.O_EXCL | fs.constants.O_NOFOLLOW, 0o600);
    fs.writeFileSync(fd, content);
    fs.closeSync(fd);
    fd = null;
    fs.renameSync(tmp, file);
    return true;
  } catch {
    if (fd != null) { try { fs.closeSync(fd); } catch {} }
    try { fs.rmSync(tmp, { force: true }); } catch {}
    return false;
  }
}

function checkAndCommitBudget(env, rootId, delta, maxSpawns) {
  if (!rootId || delta <= 0) return { ok: true, used: 0 };
  const stateDir = String(env.CCAPP_GUARD_STATE_DIR || "").trim()
    || path.join(env.HOME || os.homedir(), ".cache", "hachimia-recursion-guard");
  try {
    fs.mkdirSync(stateDir, { recursive: true, mode: 0o700 });
  } catch {
    return { ok: true, used: 0 };
  }
  const hash = crypto.createHash("sha256").update(rootId).digest("hex").slice(0, 24);
  const file = path.join(stateDir, hash + ".json");
  const lockDir = path.join(stateDir, hash + ".lock");

  let locked = false;
  const deadline = Date.now() + LOCK_WAIT_MS;
  while (Date.now() <= deadline) {
    try {
      fs.mkdirSync(lockDir, { mode: 0o700 });
      locked = true;
      break;
    } catch (e) {
      if (e && e.code === "EEXIST") {
        try {
          const st = fs.lstatSync(lockDir);
          if (Date.now() - st.mtimeMs > LOCK_STALE_MS) {
            fs.rmSync(lockDir, { recursive: true, force: true });
            continue;
          }
        } catch {}
        sleepSync(4 + Math.floor(Math.random() * 9));
      } else {
        break;
      }
    }
  }
  try {
    let used = 0;
    try {
      const st = fs.lstatSync(file);
      if (st.isFile() && !st.isSymbolicLink() && Date.now() - st.mtimeMs < STATE_TTL_MS) {
        const j = JSON.parse(fs.readFileSync(file, "utf8"));
        if (Number.isInteger(j?.count) && j.count >= 0) used = j.count;
      }
    } catch {}
    if (used + delta > maxSpawns) {
      return { ok: false, used };
    }
    const next = { count: used + delta, updatedAt: Date.now() };
    writeFileAtomic(file, JSON.stringify(next));
    return { ok: true, used: used + delta };
  } finally {
    if (locked) {
      try { fs.rmdirSync(lockDir); } catch { try { fs.rmSync(lockDir, { recursive: true, force: true }); } catch {} }
    }
  }
}

async function main() {
  const env = process.env;
  if (envTruthy(env.CCAPP_RECURSION_GUARD_OFF) || envTruthy(env.HACHIMIA_RECURSION_GUARD_OFF)) {
    return allow();
  }
  let raw = "";
  for await (const chunk of process.stdin) raw += chunk;
  if (!raw.trim()) return allow();
  let payload;
  try { payload = JSON.parse(raw); } catch { return allow(); }
  if (!payload || typeof payload !== "object") return allow();

  const toolName = String(payload?.toolCall?.name || payload?.toolName || "").trim();
  if (!GUARDED_TOOLS.has(toolName)) return allow();
  const args = payload?.toolCall?.args && typeof payload.toolCall.args === "object"
    ? payload.toolCall.args
    : (payload?.toolInput && typeof payload.toolInput === "object" ? payload.toolInput : {});

  const convId = typeof payload.conversationId === "string" ? payload.conversationId.trim() : "";
  const rootConvId = typeof payload.rootConversationId === "string" ? payload.rootConversationId.trim() : "";
  const isChild = Boolean(convId && rootConvId && convId !== rootConvId);
  const lastUserInput = typeof payload.lastUserInput === "string" ? payload.lastUserInput : "";
  const protocol = detectProtocol(env);
  const isNonOAuth = protocol === "openai" || protocol === "gemini";
  const allowWorkflow = envTruthy(env.CCAPP_OPENAI_ALLOW_WORKFLOW) || envTruthy(env.HACHIMIA_OPENAI_ALLOW_WORKFLOW);
  const isWfChild = isChild && (
    lastUserInput.includes(WF_MARKER)
    || (!isNonOAuth && toolName === "invoke_subagent" && transcriptHasWfMarker(payload.transcriptPath))
  );
  const swarmAction = toolName === "swarm" ? String(args.action || "").trim().toLowerCase() : "";

  // R1 (全模式，含 Google OAuth)：子节点严禁调用 run_workflow（封死深度归零双环套娃）
  if (isChild && toolName === "run_workflow") {
    return deny("Blocked by hachimia recursion guard (R1): child agents/subagents cannot call run_workflow (prevents nesting-depth reset loops). Complete your assigned task directly and report back.");
  }

  // R2a (全模式，含 Google OAuth)：workflow 子节点严禁调用 invoke_subagent
  if (isWfChild && toolName === "invoke_subagent") {
    return deny("Blocked by hachimia recursion guard (R2a): workflow child agents cannot invoke subagents. Complete your assigned step directly and call finish.");
  }

  // R2b (OpenAI / 非 OAuth 模式)：子节点全禁 invoke_subagent（OAuth 下不拦，保住原生 /teamwork 与 /boost）
  if (isNonOAuth && isChild && toolName === "invoke_subagent") {
    return deny("Blocked by hachimia recursion guard (R2b): subagents cannot invoke nested subagents in API-key/OpenAI mode (flat 1-level delegation). Complete your assigned slice directly and report via send_message.");
  }

  // R3 (全模式)：子节点严禁 swarm(action="add") 与 define_subagent
  if (isChild && (toolName === "define_subagent" || (toolName === "swarm" && swarmAction === "add"))) {
    return deny("Blocked by hachimia recursion guard (R3): child agents cannot spawn swarm workers (swarm.add) or define new subagents. Complete your assigned work directly.");
  }

  // R3 (OpenAI / 非 OAuth 根会话)：禁止 define_subagent(EnableSubagentTools: true)
  if (isNonOAuth && !isChild && toolName === "define_subagent" && isTruthyFlag(args.EnableSubagentTools ?? args.enableSubagentTools ?? args.enable_subagent_tools)) {
    return deny("Blocked by hachimia recursion guard (R3): define_subagent with EnableSubagentTools=true is disabled in API-key/OpenAI mode. Define leaf subagents (EnableSubagentTools=false) or use hachimia-team-* leaf roles.");
  }

  // R4a (OpenAI / 非 OAuth 根会话策略 A)：默认拒绝 run_workflow，引导使用受控团队叶角色 hachimia-team-*
  if (isNonOAuth && !isChild && toolName === "run_workflow" && !allowWorkflow) {
    return deny("Blocked by hachimia recursion guard (Strategy A): run_workflow is disabled by default on OpenAI/API-key connections. Delegate bounded work via invoke_subagent using sandboxed leaf roles: hachimia-team-researcher, hachimia-team-implementer, or hachimia-team-reviewer (at most 4 concurrent per wave). Set CCAPP_OPENAI_ALLOW_WORKFLOW=1 (or provider allowWorkflow=true) only if you explicitly need run_workflow.");
  }

  // R4b / R4c (OpenAI / 非 OAuth 根会话)：单次 swarm.add 批量上限 ≤ 4，单会话派生总预算 ≤ 16
  if (isNonOAuth && !isChild) {
    const swarmBatchMax = positiveInt(env.HACHIMIA_OPENAI_SWARM_BATCH_MAX || env.CCAPP_OPENAI_SWARM_BATCH_MAX, DEFAULT_SWARM_BATCH_MAX);
    const maxSpawns = positiveInt(env.HACHIMIA_OPENAI_MAX_SPAWNS || env.CCAPP_OPENAI_MAX_SPAWNS, DEFAULT_MAX_SPAWNS);
    let delta = 0;
    if (toolName === "swarm" && swarmAction === "add") {
      const batch = calcSwarmBatch(args);
      if (batch > swarmBatchMax) {
        return deny(\`Blocked by hachimia recursion guard (R4): swarm(action="add") batch size (\${batch}) exceeds the limit (\${swarmBatchMax}) in API-key/OpenAI mode. Spawn at most \${swarmBatchMax} workers per batch.\`);
      }
      delta = batch;
    } else if (toolName === "invoke_subagent") {
      delta = 1;
    } else if (toolName === "run_workflow") {
      delta = 1;
    }
    if (delta > 0) {
      const budgetKey = rootConvId || convId;
      const res = checkAndCommitBudget(env, budgetKey, delta, maxSpawns);
      if (!res.ok) {
        return deny(\`Blocked by hachimia recursion guard (R4): session spawn budget exhausted (\${res.used}+\${delta} > \${maxSpawns}) in API-key/OpenAI mode. Synthesize results from existing subagents instead of spawning more.\`);
      }
    }
  }

  return allow();
}

main().catch(() => allow());
`;
}

function isManagedGuardHookEntry(entry) {
  if (!isPlainObj(entry)) return false;
  if (entry._managedBy === "hachimia" && entry._managedId === RECURSION_GUARD_PLUGIN) return true;
  if (Array.isArray(entry.hooks)) {
    return entry.hooks.some((h) => typeof h?.command === "string" && h.command.includes(`${RECURSION_GUARD_PLUGIN}/guard.mjs`));
  }
  return false;
}

/** 同步防套娃受管插件与全局 ~/.gemini/config/hooks.json（非破坏式原子合并、禁软链、坏 JSON 备份不覆盖） */
export function syncAgyRecursionGuard(home = CFG.home) {
  const gDir = path.join(home, ".gemini");
  const cfgDir = path.join(gDir, "config");
  const pluginsDir = path.join(cfgDir, "plugins");
  const pluginDir = path.join(pluginsDir, RECURSION_GUARD_PLUGIN);
  const pjPath = path.join(pluginDir, "plugin.json");
  const guardPath = path.join(pluginDir, "guard.mjs");
  const hooksPath = path.join(cfgDir, "hooks.json");

  try {
    for (const p of [gDir, cfgDir, pluginsDir, pluginDir, pjPath, guardPath, hooksPath]) {
      if (isSymlink(p)) return { changed: false, skipped: "symlink" };
    }
    if (!isManagedPluginDir(pluginDir, pjPath)) {
      return { changed: false, skipped: "unmanaged" };
    }

    const wantGuard = renderRecursionGuardScript();
    let curPj = "", curGuard = "";
    try { curPj = fs.readFileSync(pjPath, "utf8"); } catch {}
    try { curGuard = fs.readFileSync(guardPath, "utf8"); } catch {}

    let pluginChanged = false;
    if (curPj !== GUARD_PLUGIN_JSON || curGuard !== wantGuard) {
      fs.mkdirSync(pluginDir, { recursive: true });
      if (curPj !== GUARD_PLUGIN_JSON && !writeAtomic(pjPath, GUARD_PLUGIN_JSON)) {
        return { changed: false, error: "write recursion-guard plugin.json failed" };
      }
      if (curGuard !== wantGuard && !writeAtomic(guardPath, wantGuard, { mode: 0o755 })) {
        return { changed: false, error: "write recursion-guard guard.mjs failed" };
      }
      try { fs.chmodSync(guardPath, 0o755); } catch {}
      pluginChanged = true;
    }

    const managedEntry = {
      matcher: RECURSION_GUARD_MATCHER,
      hooks: [
        {
          type: "command",
          command: `node ${shellQuote(guardPath)}`,
          timeout: 10,
        },
      ],
      _managedBy: "hachimia",
      _managedId: RECURSION_GUARD_PLUGIN,
    };

    let doc = {};
    let curHooksRaw = null;
    if (fs.existsSync(hooksPath)) {
      try {
        const st = fs.lstatSync(hooksPath);
        if (!st.isFile() || st.isSymbolicLink()) return { changed: pluginChanged, skipped: st.isSymbolicLink() ? "symlink" : "non-file" };
        curHooksRaw = fs.readFileSync(hooksPath, "utf8");
      } catch (e) {
        return { changed: pluginChanged, error: `read hooks.json failed: ${e.message}` };
      }
      let parsed;
      try {
        parsed = JSON.parse(curHooksRaw);
      } catch {
        const backup = backupBadHooksFile(hooksPath, curHooksRaw);
        log(`⚠️ [agy] ~/.gemini/config/hooks.json 不是合法 JSON，已备份${backup ? `到 ${path.basename(backup)}` : ""}并保留原文件不覆盖`);
        return { changed: pluginChanged, skipped: "bad-json", ...(backup ? { backup } : {}) };
      }
      if (!isPlainObj(parsed)
        || ("hooks" in parsed && !isPlainObj(parsed.hooks))
        || (parsed.hooks && "PreToolUse" in parsed.hooks && !Array.isArray(parsed.hooks.PreToolUse))) {
        const backup = backupBadHooksFile(hooksPath, curHooksRaw);
        log(`⚠️ [agy] ~/.gemini/config/hooks.json 结构不合法，已备份${backup ? `到 ${path.basename(backup)}` : ""}并保留原文件不覆盖`);
        return { changed: pluginChanged, skipped: "bad-json", ...(backup ? { backup } : {}) };
      }
      doc = parsed;
    }

    const prevHooks = isPlainObj(doc.hooks) ? doc.hooks : {};
    const prevPre = Array.isArray(prevHooks.PreToolUse) ? prevHooks.PreToolUse : [];
    const nextPre = [];
    let replaced = false;
    for (const entry of prevPre) {
      if (isManagedGuardHookEntry(entry)) {
        if (!replaced) {
          nextPre.push(managedEntry);
          replaced = true;
        }
      } else {
        nextPre.push(entry);
      }
    }
    if (!replaced) nextPre.push(managedEntry);

    const nextDoc = {
      ...doc,
      hooks: {
        ...prevHooks,
        PreToolUse: nextPre,
      },
    };
    const nextHooksRaw = JSON.stringify(nextDoc, null, 2) + "\n";
    let hooksChanged = false;
    if (curHooksRaw !== nextHooksRaw) {
      fs.mkdirSync(cfgDir, { recursive: true });
      if (!writeAtomic(hooksPath, nextHooksRaw, { mode: 0o600 })) {
        return { changed: pluginChanged, error: "write hooks.json failed" };
      }
      hooksChanged = true;
    }
    return { changed: pluginChanged || hooksChanged, pluginChanged, hooksChanged, guardPath, hooksPath };
  } catch (e) {
    log(`[agy] 同步防套娃守卫插件失败: ${e.message}`);
    return { changed: false, error: e.message };
  }
}

const TEAMWORK_COMPAT_PLUGIN_JSON = JSON.stringify({
  name: TEAMWORK_COMPAT_PLUGIN,
  version: "1.0.0",
  displayName: "hachimia Teamwork Compat",
  description: "Sandboxed leaf team roles (researcher, implementer, reviewer) and flat-delegation rules.",
  managedBy: "hachimia",
}, null, 2) + "\n";

const TEAMWORK_COMPAT_FILES = {
  "agents/hachimia-team-researcher.md": `---
name: hachimia-team-researcher
description: Read-only codebase researcher and auditor. Inspects files, runs read-only checks, and searches the web; cannot edit files or spawn child agents.
subagent: true
mainAgent: false
tools:
  - read_file
  - run_command
  - search_web
  - send_message
---
You are a read-only leaf researcher in a controlled hachimia team.
- Inspect the assigned files, logs, or external references thoroughly without modifying project files.
- Ground every claim in exact file paths, line numbers, symbols, or command outputs.
- Never attempt to spawn subagents, workflows, or swarm workers.
- Deliver exactly one concise, evidence-backed final report to your parent via \`send_message\` when done.
`,
  "agents/hachimia-team-implementer.md": `---
name: hachimia-team-implementer
description: Scoped coding implementer for an assigned non-overlapping file slice. Edits files and runs targeted verification tests; cannot spawn child agents.
subagent: true
mainAgent: false
tools:
  - read_file
  - edit_file
  - write_file
  - run_command
  - manage_task
  - send_message
---
You are a scoped leaf implementer in a controlled hachimia team.
- Edit only the files and scope explicitly assigned to you; keep diffs focused and match surrounding conventions.
- Run real verification tests or checks for your changes and record exact commands and outcomes.
- Never attempt to spawn subagents, workflows, or swarm workers.
- Deliver exactly one concise final report (changed files, verification results, remaining risks) to your parent via \`send_message\` when done.
`,
  "agents/hachimia-team-reviewer.md": `---
name: hachimia-team-reviewer
description: Independent adversarial reviewer and verifier. Audits changes, runs tests and edge-case checks, and challenges assumptions without editing files or spawning child agents.
subagent: true
mainAgent: false
tools:
  - read_file
  - run_command
  - manage_task
  - send_message
---
You are an independent leaf reviewer in a controlled hachimia team.
- Inspect the code, diffs, and evidence directly; do not trust prior summaries without checking.
- Actively hunt for bugs, edge cases, contract regressions, security risks, and missing test coverage; run verification commands directly.
- Never edit production files and never attempt to spawn subagents, workflows, or swarm workers.
- Deliver one prioritized findings report (severity, file/line, concrete evidence, recommended fix) to your parent via \`send_message\` when done.
`,
  "rules/AGENTS.md": `## Delegation & Concurrency Guardrails
- Never call \`run_workflow\` from a child agent, subagent, or workflow step; complete your assigned slice directly to avoid recursion loops.
- Dispatch parallel subagents in bounded waves (at most 4 concurrent per wave).
- Outside native \`/teamwork\` and \`/boost\`, prefer the sandboxed leaf roles (\`hachimia-team-researcher\`, \`hachimia-team-implementer\`, \`hachimia-team-reviewer\`) over cloning \`self\`.
`,
};

/** 同步团队模式兼容插件（~/.gemini/config/plugins/hachimia-teamwork-compat/） */
export function syncAgyTeamworkCompat(home = CFG.home) {
  const gDir = path.join(home, ".gemini");
  const cfgDir = path.join(gDir, "config");
  const pluginsDir = path.join(cfgDir, "plugins");
  const pluginDir = path.join(pluginsDir, TEAMWORK_COMPAT_PLUGIN);
  const agentsDir = path.join(pluginDir, "agents");
  const rulesDir = path.join(pluginDir, "rules");
  const pjPath = path.join(pluginDir, "plugin.json");

  const targets = [
    [pjPath, TEAMWORK_COMPAT_PLUGIN_JSON],
    ...Object.entries(TEAMWORK_COMPAT_FILES).map(([rel, body]) => [path.join(pluginDir, rel), body]),
  ];

  try {
    const checkPaths = [gDir, cfgDir, pluginsDir, pluginDir, agentsDir, rulesDir, ...targets.map(([p]) => p)];
    for (const p of checkPaths) {
      if (isSymlink(p)) return { changed: false, skipped: "symlink" };
    }
    if (!isManagedPluginDir(pluginDir, pjPath)) {
      return { changed: false, skipped: "unmanaged" };
    }

    let needWrite = false;
    for (const [filePath, want] of targets) {
      let cur = "";
      try { cur = fs.readFileSync(filePath, "utf8"); } catch {}
      if (cur !== want) { needWrite = true; break; }
    }
    if (!needWrite) return { changed: false, dir: pluginDir };

    fs.mkdirSync(agentsDir, { recursive: true });
    fs.mkdirSync(rulesDir, { recursive: true });
    for (const [filePath, want] of targets) {
      let cur = "";
      try { cur = fs.readFileSync(filePath, "utf8"); } catch {}
      if (cur !== want && !writeAtomic(filePath, want)) {
        return { changed: false, error: `write ${path.basename(filePath)} failed` };
      }
    }
    return { changed: true, dir: pluginDir };
  } catch (e) {
    log(`[agy] 同步团队兼容插件失败: ${e.message}`);
    return { changed: false, error: e.message };
  }
}

/** 统一同步防套娃全局守卫与团队兼容叶角色插件（幂等） */
export function syncAgyManagedGuards(home = CFG.home) {
  const guard = syncAgyRecursionGuard(home);
  const teamwork = syncAgyTeamworkCompat(home);
  return {
    changed: Boolean(guard.changed || teamwork.changed),
    guard,
    teamwork,
  };
}

/** 非 OAuth（OpenAI / Gemini API Key）模式下对 /teamwork 与 /boost 做受控兼容展开；Google OAuth 返回 null 原样透传 */
export function expandNonOAuthCompatCommand(cleanMsg, P) {
  const proto = providerProtocolOf(P);
  if (proto !== "openai" && proto !== "gemini") return null;
  const trimmed = String(cleanMsg ?? "").trim();
  const match = trimmed.match(/^\/(teamwork|boost)(?:\s+([\s\S]*))?$/i);
  if (!match) return null;

  const cmd = match[1].toLowerCase();
  const task = String(match[2] || "").trim();
  const modeLabel = proto === "openai" ? "OpenAI 兼容接口" : "Gemini API Key";

  if (cmd === "teamwork") {
    const taskBlock = task || "(No explicit task arguments were provided; coordinate on the active conversation request or ask the user to clarify the goal.)";
    const acpPrompt = [
      "[hachimia Compatible Teamwork Mode — Controlled 2-Layer Team Orchestration]",
      "Native Google OAuth `/teamwork` is unavailable on API-key/OpenAI connections, so this turn runs the controlled 2-layer compatible team protocol.",
      "",
      "You are the root Coordinator. Follow these rules strictly:",
      "1. Split the task into 2–4 non-overlapping slices with clear file/module ownership and acceptance criteria.",
      "2. Delegate ONLY via `invoke_subagent` using the sandboxed leaf roles:",
      "   - `hachimia-team-researcher`: read-only codebase/docs research and auditing",
      "   - `hachimia-team-implementer`: scoped implementation and targeted tests on non-overlapping files",
      "   - `hachimia-team-reviewer`: independent adversarial review and verification",
      "3. Dispatch at most 4 subagents concurrently per wave. Never call `run_workflow` or clone `self`. Give each leaf agent a complete, self-contained brief.",
      "4. After implementation/research slices report back, run `hachimia-team-reviewer` to independently audit and verify the results before writing your final consolidated response.",
      "",
      "Task:",
      taskBlock,
    ].join("\n");
    return {
      command: "teamwork",
      acpPrompt,
      note: {
        key: "compat-teamwork",
        command: "teamwork",
        text: tz("当前为 {mode} 模式（非 Google OAuth），已自动切换为受控兼容团队模式（2 层叶角色编排：hachimia-team-*）。", { mode: modeLabel }),
      },
    };
  }

  const taskBlock = task || "(No explicit task arguments were provided; apply the two-stage research and review workflow to the active conversation request or ask the user to clarify.)";
  const acpPrompt = [
    "[hachimia Compatible Boost Mode — Two-Stage Research & Adversarial Review]",
    "Native Google OAuth `/boost` is unavailable on API-key/OpenAI connections, so this turn runs the controlled two-stage compatible boost protocol.",
    "",
    "You are the root Coordinator. Execute these two sequential stages before presenting your final answer:",
    "1. Stage 1 — Deep Research: call `invoke_subagent` with `TypeName: \"hachimia-team-researcher\"` to deeply investigate the task, verify facts from primary sources/code, and produce an evidence-backed analysis or plan.",
    "2. Stage 2 — Independent Adversarial Review: once Stage 1 reports back, call `invoke_subagent` with `TypeName: \"hachimia-team-reviewer\"` to independently challenge Stage 1's conclusions, search for counterexamples, edge cases, regressions, or missing evidence, and verify claims directly.",
    "3. Final Synthesis: reconcile both reports transparently (calling out any disagreements or remaining uncertainties) and present the final verified answer.",
    "4. Never call `run_workflow` or clone `self`; keep delegation flat using only the `hachimia-team-*` leaf roles.",
    "",
    "Task:",
    taskBlock,
  ].join("\n");
  return {
    command: "boost",
    acpPrompt,
    note: {
      key: "compat-boost",
      command: "boost",
      text: tz("当前为 {mode} 模式（非 Google OAuth），已自动启用兼容版 /boost（hachimia-team-researcher 深度调研 → hachimia-team-reviewer 独立反驳复核 → 汇总输出）。", { mode: modeLabel }),
    },
  };
}
