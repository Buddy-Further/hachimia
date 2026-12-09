import fs from "node:fs";
import crypto from "node:crypto";
import path from "node:path";
import { spawn } from "node:child_process";
import { CFG, PREFIX, log, tz } from "./config.mjs";
import { agyCmd, agyEnv, claudeBlocked, killTree, stripAgyGlog } from "./claude.mjs";
import { SID_RE, skillDirOk, zipReadAsync } from "./sessionops.mjs";
import { NEXT, readBodyBuf, readJsonObj, sendJson } from "./http.mjs";
import { COMP_DIR, compIndex, compIndexCache, compRecord } from "./components.mjs";
import { ucAppBegin, ucAppWrote } from "./userconf.mjs";
import { sealed } from "./edition.mjs";
import { readHeadFile, readSmallFile } from "./saferead.mjs";
import { extIdOk, extOff, saveExtOff } from "./extoff.mjs";
import { modulesInfo } from "./modules.mjs";
import { writeAtomic } from "./statefile.mjs";

// ── 扩展：插件 / 技能 / MCP ───────────────────────────────────────────
// 全部转给 claude 自己的命令行（claude plugin … / claude mcp …），网关不自己改它的配置文件 ——
// 格式随 claude 版本变，自己写迟早写坏。技能目录（~/.claude/skills）例外：它就是一堆文件夹，没有命令。
// 同一时刻只跑一个改配置的命令，免得两个安装同时写 settings.json。
let EXT_LOCK = Promise.resolve();
function withExtLock(fn) {
  const job = EXT_LOCK.then(fn);
  EXT_LOCK = job.catch(() => {});
  return job;
}
/** 纯 agy 模式下把 Claude CLI 参数映射为 `agy` 原生子命令参数；不支持的子命令返回 { error } */
function agyExtCmd(args) {
  const [group, sub, ...rest] = args;
  if (group === "plugin") {
    if (sub === "marketplace") return { error: tz("当前引擎 (Antigravity CLI) 暂不支持插件市场管理") };
    if (sub === "list") return { args: ["plugin", "list", ...rest.filter((a) => a !== "--available")] };
    if (sub === "install") {
      const id = rest[0];
      return { args: ["plugin", "install", ...(id ? [id] : [])] };
    }
    if (sub === "uninstall") {
      const id = rest[0];
      return { args: ["plugin", "uninstall", ...(id ? [id] : [])] };
    }
    return { args };
  }
  if (group === "mcp") {
    if (sub === "get") return { error: tz("当前引擎 (Antigravity CLI) 暂不支持该 MCP 子命令") };
    if (sub === "remove") {
      const out = ["mcp", "remove"];
      for (let i = 0; i < rest.length; i++) {
        if (rest[i] === "-s" || rest[i] === "--scope") { i++; continue; }
        out.push(rest[i]);
      }
      return { args: out };
    }
    if (sub === "add-json") {
      let i = 0;
      while (i < rest.length && (rest[i] === "-s" || rest[i] === "--scope")) i += 2;
      const name = rest[i], rawJson = rest[i + 1];
      let def;
      try { def = JSON.parse(rawJson || "{}"); } catch { return { error: tz("MCP 配置不是合法的 JSON") }; }
      const flags = [];
      const remoteUrl = def.url || def.serverUrl;
      if (remoteUrl || def.type === "http" || def.type === "sse") {
        flags.push("--type", def.type === "sse" ? "http" : (def.type || "http"));
        for (const [k, v] of Object.entries(def.headers || {})) flags.push("--header", `${k}: ${v}`);
        return { args: ["mcp", "add", ...flags, name, String(remoteUrl || "")] };
      }
      flags.push("--type", "stdio");
      for (const [k, v] of Object.entries(def.env || {})) flags.push("-e", `${k}=${v}`);
      const cmdParts = [def.command, ...(Array.isArray(def.args) ? def.args : [])].filter((x) => x != null).map(String);
      return { args: ["mcp", "add", ...flags, name, "--", ...cmdParts] };
    }
    if (sub === "add") {
      // agy mcp add 要求所有旗标都在 <name> 之前：把 -s user 去掉，--transport 改为 --type，并将 -e / --header 挪到 name 前
      let transport = "stdio", name = "", target = "";
      const flags = [], cmdParts = [];
      let afterDash = false;
      for (let i = 0; i < rest.length; i++) {
        const a = rest[i];
        if (afterDash) { cmdParts.push(a); continue; }
        if (a === "--") { afterDash = true; continue; }
        if (a === "-s" || a === "--scope") { i++; continue; }
        if (a === "--transport" || a === "-t") { transport = rest[++i] || "stdio"; continue; }
        if (a === "-e" || a === "--env") { flags.push("-e", rest[++i] || ""); continue; }
        if (a === "--header" || a === "-H") { flags.push("--header", rest[++i] || ""); continue; }
        if (!name) name = a;
        else if (!target) target = a;
        else cmdParts.push(a);
      }
      const agyType = transport === "stdio" ? "stdio" : "http";
      const stdioCmd = target ? [target, ...cmdParts] : cmdParts;
      const pos = transport === "stdio"
        ? [name, ...(stdioCmd.length ? ["--", ...stdioCmd] : [])]
        : [name, target, ...cmdParts];
      return { args: ["mcp", "add", "--type", agyType, ...flags, ...pos] };
    }
    return { args };
  }
  return { args };
}
function extExecRaw(args, timeoutMs = 180000) {
  const mapped = agyExtCmd(args);
  if (mapped.error) return Promise.resolve({ code: -1, out: "", err: mapped.error });
  const writes = ["plugin", "mcp"].includes(args[0]) && !args.includes("list") && !args.includes("get");
  const appWrote = (ucb) => {
    if (!writes) return;
    ucAppWrote([".gemini/config/mcp_config.json", ".gemini/antigravity-cli/settings.json", ".gemini/antigravity-cli/plugins/", ".claude.json", ".claude/settings.json", ".claude/plugins/"], ucb,
      { ".claude/settings.json": ["enabledPlugins", "extraKnownMarketplaces"] });
  };
  return Promise.resolve().then(() => claudeBlocked()).then((blocked) => blocked ? { code: -1, out: "", err: blocked } : new Promise((resolve) => {
    const [cmd0, args0] = agyCmd(mapped.args);
    const ucb = writes ? ucAppBegin() : null;
    const child = spawn(cmd0, args0, {
      cwd: fs.existsSync(CFG.workspace) ? CFG.workspace : CFG.home,
      env: agyEnv(), stdio: ["ignore", "pipe", "pipe"], detached: true,
    });
    let out = "", err = "";
    child.stdout.setEncoding("utf8"); child.stderr.setEncoding("utf8");   // 按流解码：多字节字符跨块不会被拆坏
    child.stdout.on("data", (d) => (out += d)); child.stderr.on("data", (d) => (err += d));
    const t = setTimeout(() => killTree(child), timeoutMs);
    child.on("close", (code) => {
      clearTimeout(t);
      appWrote(code === 0 ? ucb : null);
      resolve({ code, out: stripAgyGlog(out), err: stripAgyGlog(err) });
    });
    child.on("error", (e) => {
      clearTimeout(t);
      resolve({ code: -1, out: stripAgyGlog(out), err: stripAgyGlog(err) + e.message });
    });
  }));
}
function extRun(args, timeoutMs = 180000) {
  return withExtLock(() => extExecRaw(args, timeoutMs));
}
const lastJson = (s) => {
  const lines = String(s).trim().split("\n").reverse();
  for (const l of lines) { try { return JSON.parse(l); } catch {} }
  try { return JSON.parse(String(s).slice(String(s).indexOf("{"))); } catch {}
  try { return JSON.parse(String(s).slice(String(s).indexOf("["))); } catch {}
  return null;
};
const cliMsg = (r) => (r.err || r.out || "").replace(/\x1b\[[0-9;]*m/g, "").trim().slice(-600);

let PLUGIN_STATE_FLIGHT = null;
async function pluginState() {
  if (PLUGIN_STATE_FLIGHT) return PLUGIN_STATE_FLIGHT;
  const p = withExtLock(async () => {
    const r = await extExecRaw(["plugin", "list", "--json"], 120000);
    const j = lastJson(r.out);
    if (!j) {
      if (r.code === 0) return [];
      throw new Error(cliMsg(r) || tz("agy plugin list 没有输出"));
    }
    return Array.isArray(j) ? j : j.installed || j.plugins || [];
  }).finally(() => { if (PLUGIN_STATE_FLIGHT === p) PLUGIN_STATE_FLIGHT = null; });
  PLUGIN_STATE_FLIGHT = p;
  return p;
}

async function listPlugins() {
  const installed = await pluginState();
  return {
    installed: installed.map((p) => ({ id: p.id || p.name, version: p.version, scope: p.scope, enabled: p.enabled !== false, installedAt: p.installedAt })),
  };
}

// 界面传来的名字、地址原样进 claude 的命令行：横线开头会被当成 claude 自己的选项（11-01 独立审查低-2）
function badArg(...xs) {
  return xs.some((x) => x != null && (!x || x.length > 1024 || x.startsWith("-") || /[\x00-\x1f\x7f]/.test(x)));
}

async function pluginOp(op, id) {
  if (badArg(id)) return { ok: false, message: tz("名字格式不对") };
  const args = op === "uninstall" ? ["plugin", "uninstall", id, "--json"] : ["plugin", op, id];
  const r = await extRun(args, 120000);
  const j = lastJson(r.out) || {};
  return r.code === 0 ? { ok: true } : { ok: false, message: j.error || j.message || cliMsg(r) };
}

/** 解析 agy mcp list 表格输出（NAME TYPE STATUS COMMAND/URL），同时兼容「名字: 目标 - ✓ Connected」格式 */
async function listMcp() {
  const r = await extRun(["mcp", "list"], 90000);
  const out = [];
  for (const rawLine of r.out.replace(/\x1b\[[0-9;]*m/g, "").split("\n")) {
    const line = rawLine.trim();
    if (!line || /^NAME\s+TYPE\s+STATUS\b/i.test(line) || /^[-─=\s]+$/.test(line)) continue;
    const tbl = line.match(/^(\S+)\s+(stdio|http|sse)\s+(enabled|disabled)\s+(.+)$/i);
    if (tbl) {
      const name = tbl[1].trim(), st = tbl[3].toLowerCase(), target = tbl[4].trim();
      const def = userMcpDef(name);
      out.push({ name, target, ok: st === "enabled", status: st, cloud: false, user: !!def, hdr: headerNames(def) });
      continue;
    }
    const m = line.match(/^(.+?): (.+) - ([✔✓✗⚠!]|[^\s]+)\s*(.*)$/u);
    if (!m) continue;
    const name = m[1].trim();
    const def = userMcpDef(name);
    out.push({ name, target: m[2].trim(), ok: m[3] === "✔" || m[3] === "✓", status: (m[3] + " " + m[4]).trim().slice(0, 200), cloud: name.startsWith("claude.ai "), user: !!def, hdr: headerNames(def) });
  }
  for (const [name, d] of Object.entries(extOff().mcp)) if (!out.some((x) => x.name === name)) out.push({ name, target: mcpTarget(d), ok: false, status: "", disabled: true });
  return out;
}

/** mcp add 的参数拼装（addMcp 与 editMcp 共用；parts 给 stdio 用，还原存量定义时按字段精确传，别再按空白重切） */
const mcpAddArgs = (transport, name, target, env, headers, parts) => {
  // -e / --header 是可变参数，会把后面的名字吞掉：名字放前面，选项跟在后面、用 -- 收尾
  const args = ["mcp", "add", "-s", "user", "--transport", transport, name];
  if (transport !== "stdio") args.push(target);
  for (const kv of [].concat(env || [])) if (/^[A-Za-z_][A-Za-z0-9_]*=/.test(kv)) args.push("-e", kv);
  for (const h of [].concat(headers || [])) if (String(h).includes(":")) args.push("--header", String(h));
  if (transport === "stdio") {
    // 命令行按 shell 引号规则切开（与 editMcp 共用 parseStdioTarget，支持双引号内转义 \" / \\ 与单引号）
    args.push("--", ...(parts || parseStdioTarget(target)));
  }
  return args;
};
export async function addMcp(b) {
  const name = String(b.name || "").trim();
  // 横线开头的名字会被当成 claude 的选项（11-03 审查 L-19，同 badArg）
  if (!/^[A-Za-z0-9._-]{1,64}$/.test(name) || badArg(name)) return { ok: false, message: tz("名字只能用字母、数字、点、下划线、横线") };
  const transport = ["stdio", "http", "sse"].includes(b.transport) ? b.transport : "stdio";
  const target = String(b.target || "").trim();
  if (!target) return { ok: false, message: tz("缺少命令或地址") };
  // http / sse 的地址是位置参数：只收 http(s) 网址，别的（横线开头、控制字符）不进命令行
  if (transport !== "stdio" && (badArg(target) || !/^https?:\/\/[^\s]+$/i.test(target))) return { ok: false, message: tz("地址要以 http:// 或 https:// 开头") };
  const envs = [].concat(b.env || []);
  // http / sse 没有子进程，-e 无处注入。前端已拦，这里再挡一次（API 直调 / 旧版页面），
  // 免得把 Authorization=Bearer … 当成环境变量，生成一条不带令牌、注定 401 的配置。
  if (transport !== "stdio" && envs.length) return { ok: false, message: tz("远程 MCP 不支持环境变量：请求头要写成 Header: 值，例如 Authorization: Bearer 你的令牌") };
  const r = await extRun(mcpAddArgs(transport, name, target, envs, [].concat(b.headers || [])), 60000);
  return r.code === 0 ? { ok: true } : { ok: false, message: cliMsg(r) };
}

export async function removeMcp(name) {
  if (badArg(String(name ?? ""))) return { ok: false, message: tz("名字格式不对") };
  const r = await extRun(["mcp", "remove", String(name)], 60000);
  return r.code === 0 ? { ok: true } : { ok: false, message: cliMsg(r) };
}

/** stdio MCP 参数拼回单行命令行时按需加引号，避免含空格 / 引号的参数在编辑保存时被切碎 */
export function quoteStdioArg(v) {
  const s = String(v);
  if (s === "") return '""';
  if (!/[\s"'\\]/.test(s)) return s;
  return '"' + s.replace(/([\\"])/g, "\\$1") + '"';
}
/** 拆单行 stdio MCP 命令行：支持双引号内转义（\"、\\）与单引号，与 quoteStdioArg 互逆 */
export function parseStdioTarget(target) {
  const out = [];
  const re = /"((?:\\.|[^"\\])*)"|'([^']*)'|(\S+)/g;
  for (let m; (m = re.exec(String(target || ""))); ) {
    if (m[1] != null) out.push(m[1].replace(/\\([\\"])/g, "$1"));
    else if (m[2] != null) out.push(m[2]);
    else out.push(m[3]);
  }
  return out;
}

/** 编辑表单预填：命令/地址 + 现有环境变量、请求头的名字。值可能是令牌，不发到前端（留空 = 保留原值）。
 *  停用名单里的也能编辑（改名单里的定义，启用时按新定义加回）。 */
export async function getMcp(b) {
  const name = String(b.name || "").trim();
  const off = extOff();
  const def = (extIdOk(name) && off.mcp[name]) || userMcpDef(name);
  if (!def) return { ok: false, message: tz("找不到这条 MCP 配置（账户连接器不能编辑）") };
  const stdio = def.type !== "http" && def.type !== "sse";
  return { ok: true, name, transport: stdio ? "stdio" : def.type,
    target: stdio ? [def.command, ...(Array.isArray(def.args) ? def.args : [])].filter((x) => x != null).map(quoteStdioArg).join(" ") : String(def.url || ""),
    envNames: Object.keys(def.env || {}), headerNames: Object.keys(def.headers || {}) };
}

/** 编辑 = remove + add-json（claude 的 mcp add / add-json 对同名条目都直接报错，没有 update）。
 *  写回用 add-json：定义整体作为单个 JSON 参数，值里的逗号、等号、引号、换行都不会被切坏，
 *  也不走命令行选项解析（停用/启用已在用这个写法）。add 失败就把旧定义原样加回。 */
export function editMcp(b) {
  return withExtLock(async () => {
    const name = String(b.name || "").trim();
    const off = extOff();
    const disabled = !!(extIdOk(name) && off.mcp[name]);
    const def = disabled ? off.mcp[name] : userMcpDef(name);
    if (!def) return { ok: false, message: tz("找不到这条 MCP 配置（账户连接器不能编辑）") };
    const newName = String(b.newName || name).trim();
    if (!/^[A-Za-z0-9._-]{1,64}$/.test(newName) || badArg(newName)) return { ok: false, message: tz("名字只能用字母、数字、点、下划线、横线") };
    // 两边名单都要查：停用条目改名成活跃条目（或反过来）会留下同名幽灵，列表只显示一条、另一条会「复活」
    if (newName !== name && (!!off.mcp[newName] || !!userMcpDef(newName))) return { ok: false, message: tz("已经有叫这个名字的 MCP 服务器了") };
    const transport = ["stdio", "http", "sse"].includes(b.transport) ? b.transport : (def.type === "http" || def.type === "sse" ? def.type : "stdio");
    const target = String(b.target || "").trim();
    if (!target) return { ok: false, message: tz("缺少命令或地址") };
    if (transport !== "stdio" && (badArg(target) || !/^https?:\/\/[^\s]+$/i.test(target))) return { ok: false, message: tz("地址要以 http:// 或 https:// 开头") };
    const envs = [].concat(b.env || []).filter((kv) => /^[A-Za-z_][A-Za-z0-9_]*=/.test(kv));
    if (transport !== "stdio" && envs.length) return { ok: false, message: tz("远程 MCP 不支持环境变量：请求头要写成 Header: 值，例如 Authorization: Bearer 你的令牌") };
    const hdrs = [].concat(b.headers || []).filter((h) => String(h).includes(":") && !/^[A-Za-z_][A-Za-z0-9_]*=/.test(h));
    // 合并语义：留空 = 保留原值；同名的以这次提交的为准；点掉的（dropEnv / dropHeaders）从配置里删
    const merged = (oldObj, drops, news, splitAt) => {
      const out = {};
      for (const [k, v] of Object.entries(oldObj || {})) if (!drops.has(k)) out[k] = v;
      for (const s of news) { const i = s.indexOf(splitAt); if (i > 0) out[s.slice(0, i).trim()] = s.slice(i + 1).trim(); }
      return out;
    };
    const dropEnv = new Set([].concat(b.dropEnv || []).map(String).filter((x) => /^[A-Za-z_][A-Za-z0-9_]*$/.test(x)));
    const dropHdr = new Set([].concat(b.dropHeaders || []).map((x) => String(x).trim()).filter(Boolean));
    let nd;
    if (transport !== "stdio") {
      // 前端已拦 KEY=值，这里不再赘述；重建后 env 键不该存在（claude 对远程条目不写 env）
      nd = { ...def, type: transport, url: target, headers: merged(def.headers, dropHdr, hdrs, ":") };
      delete nd.serverUrl; delete nd.command; delete nd.args; delete nd.env;
      if (!Object.keys(nd.headers).length) delete nd.headers;
    } else {
      const parts = parseStdioTarget(target);
      if (!parts.length) return { ok: false, message: tz("缺少命令或地址") };
      // claude 对 stdio 条目不存 headers（实测 add-json 静默剥掉）：这里显式删，
      // 别让「保存成功」之后令牌悄悄没了（前端在切 transport 时会先弹确认）
      nd = { ...def, type: "stdio", command: parts[0], args: parts.slice(1), env: merged(def.env, dropEnv, envs, "=") };
      delete nd.url; delete nd.serverUrl; delete nd.headers;
      if (!Object.keys(nd.env).length) delete nd.env;
    }
    // 停用中的条目没连 claude：只改停用名单，启用时按新定义加回，不碰 .claude.json
    if (disabled) {
      if (newName !== name) delete off.mcp[name];
      off.mcp[newName] = nd;
      return saveExtOff(off) ? { ok: true } : { ok: false, message: tz("停用名单写不进去") };
    }
    return execEdit(name, newName, nd, def);
  });
}

/** remove → add-json（在 editMcp 持有的单把 EXT_LOCK 内原子执行）；add 失败就把旧定义原样加回，不丢用户原本的配置 */
async function execEdit(name, newName, nd, oldDef) {
  const rm = await extExecRaw(["mcp", "remove", name], 60000);
  if (rm.code !== 0) return { ok: false, message: cliMsg(rm) };
  const r = await extExecRaw(["mcp", "add-json", "-s", "user", newName, JSON.stringify(nd)], 60000);
  if (r.code === 0) return { ok: true };
  const back = await extExecRaw(["mcp", "add-json", "-s", "user", name, JSON.stringify(oldDef)], 60000);
  return { ok: false, message: back.code === 0
    ? tz("保存失败：{msg}，旧配置已原样恢复", { msg: cliMsg(r) })
    : tz("保存失败：{msg}，而且旧配置没能恢复，请手动检查", { msg: cliMsg(r) }) };
}

const USER_SETTINGS = () => path.join(CFG.home, ".claude", "settings.json");
function readSettingsFile(file) {
  // FIFO/设备/软链不能裸读：会同步阻塞或无限读（审查 11-05）
  const txt = readSmallFile(file, 1 << 20);
  if (txt == null) { try { fs.lstatSync(file); return { error: "unreadable or not a regular file", exists: true }; } catch { return { j: {}, exists: false }; } }
  if (!txt.trim()) return { j: {}, exists: true };
  try {
    const j = JSON.parse(txt);
    if (!j || typeof j !== "object" || Array.isArray(j)) throw new Error("not an object");
    return { j, exists: true };
  } catch (e) { return { error: e.message, badJson: true, exists: true }; }
}

export const SKILLS_DIR = path.join(CFG.home, ".claude", "skills");
// SKILL.md 开头的 YAML：只取顶层的单个键；支持 description: > / | 这类多行块
function fmField(md, k) {
  const fm = String(md).replace(/\r\n/g, "\n").match(/^---\n([\s\S]*?)\n---/);
  if (!fm) return "";
  const lines = fm[1].split("\n"), i = lines.findIndex((l) => l.startsWith(k + ":"));
  if (i < 0) return "";
  const v = lines[i].slice(k.length + 1).trim();
  if (!/^[>|][+-]?$/.test(v)) {
    // 双引号标量按转义解开（自定义组件的说明用 JSON.stringify 写，里面的 \" 不该显示成反斜杠）；单引号里 '' 是一个 '
    if (v.length >= 2 && v[0] === '"' && v.endsWith('"')) try { return String(JSON.parse(v)).trim(); } catch {}
    if (v.length >= 2 && v[0] === "'" && v.endsWith("'")) return v.slice(1, -1).replace(/''/g, "'").trim();
    return v.replace(/^["']|["']$/g, "").trim();
  }
  const body = [];
  for (const l of lines.slice(i + 1)) { if (l.trim() && !/^\s/.test(l)) break; body.push(l.trim()); }
  return (v[0] === ">" ? body.join(" ") : body.join("\n")).replace(/\s+$/, "").trim();
}
export function skillMeta(dir) {
  try {
    const s = readHeadFile(path.join(dir, "SKILL.md"), 4000); if (s == null) return null;
    return { name: fmField(s, "name"), description: fmField(s, "description").slice(0, 300) };
  } catch { return null; }
}
function listEditableSkillDirs() {
  let ents = [];
  try {
    ents = fs.readdirSync(SKILLS_DIR, { withFileTypes: true });
  } catch {
    /* ~/.claude/skills 不存在或不可读时返回空列表 */
    return [];
  }
  return ents.filter((d) => d.isDirectory() || d.isSymbolicLink()).map((d) => d.name);
}
function listSkillsFromDir(baseDir, source, seen) {
  let ents = [];
  try {
    ents = fs.readdirSync(baseDir, { withFileTypes: true });
  } catch {
    /* 外部技能目录不存在或不可读时跳过 */
    return [];
  }
  const items = [];
  for (const d of ents) {
    if (d.name.startsWith(".") || seen.has(d.name)) continue;
    if (!d.isDirectory()) {
      if (!d.isSymbolicLink()) continue;
      try {
        if (!fs.statSync(path.join(baseDir, d.name)).isDirectory()) continue;
      } catch {
        /* 忽略失效符号链接 */
        continue;
      }
    }
    seen.add(d.name);
    const m = skillMeta(path.join(baseDir, d.name));
    items.push({
      dir: d.name,
      name: m?.name || d.name,
      description: m?.description || "",
      descEn: "",
      component: "",
      official: false,
      ...(m ? {} : { orphan: true }),
      source,
      readonly: true,
      mode: "on",
    });
  }
  return items;
}
function listSkills() {
  let ents = [];
  try {
    ents = fs.readdirSync(SKILLS_DIR, { withFileTypes: true });
  } catch {
    /* ~/.claude/skills 不存在或不可读时继续扫描外部技能目录 */
  }
  // 哪些是组件带来的：组件的安装记录里有 skill 名（分类索引条分「组件自带 / 自己装的」）
  const fromComp = new Map(), ov = skillOverrides();
  try {
    for (const f of fs.readdirSync(COMP_DIR)) {
      if (f.endsWith(".json")) { const r = compRecord(f.slice(0, -5)); if (r && r.skill) fromComp.set(r.skill, f.slice(0, -5)); }
    }
  } catch {
    /* 组件目录不可读时忽略 */
  }
  const seen = new Set();
  const items = [];
  for (const d of ents) {
    if (!d.isDirectory() && !d.isSymbolicLink()) continue;
    seen.add(d.name);
    const m = skillMeta(path.join(SKILLS_DIR, d.name));
    // 组件技能的 SKILL.md 是中文写的（给模型看的触发说明）：非中文界面显示组件索引里的英文简介
    const cid = fromComp.get(d.name) || "", ce = cid && compIndexCache.data && compIndexCache.data.components[cid];
    // 没有 SKILL.md 的目录也列出来（orphan）：官方目录里同名安装会提示「已有同名技能」，这里不列就删不掉，
    // 用户在「显示未安装 / 安装说同名」之间打转（195-J.10）
    const mode = SKILL_MODES.includes(ov[d.name]) ? ov[d.name] : "on";
    if (!m) items.push({ dir: d.name, name: d.name, description: "", descEn: "", component: cid, official: false, orphan: true, source: "claude", readonly: false, mode });
    else items.push({ dir: d.name, name: m.name || d.name, description: m.description, descEn: (ce && ce.desc && ce.desc.en) || "", component: cid, official: false, source: "claude", readonly: false, mode });
  }
  const agySkillsDir = path.join(CFG.home, ".gemini", "antigravity-cli", "skills");
  const agentsSkillsDir = path.join(CFG.home, ".agents", "skills");
  items.push(...listSkillsFromDir(agySkillsDir, "antigravity", seen));
  items.push(...listSkillsFromDir(agentsSkillsDir, "agents", seen));
  return items;
}
// ── 停用 / 启用（F5）：技能走 claude 自己认的 skillOverrides（键是技能目录名）；
// 发行版的技能由网关打包成 user 插件交给 claude（seal.mjs），那条路只认开 / 关：关的打包时跳过 ──
const SKILL_MODES = ["on", "name-only", "user-invocable-only", "off"];
export function skillOverrides() {
  const r = readSettingsFile(USER_SETTINGS());
  const o = r.j && r.j.skillOverrides;
  return o && typeof o === "object" && !Array.isArray(o) ? o : {};
}
/** 改用户级 settings.json 里的一个键（和存钩子同一把锁、同一套写法：先留 .bak，换名写入，userconf 只认这一个键）。
 *  edit(j) 就地改整份设置；返回 false 表示不用写 */
function writeUserSetting(key, edit) {
  const job = EXT_LOCK.then(() => {
    const file = USER_SETTINGS(), r = readSettingsFile(file);
    if (r.error) throw new Error(r.badJson ? tz("~/.claude/settings.json 不是合法的 JSON，先修好它") : r.error);
    const j = r.j;
    if (edit(j) === false) return { ok: true, changed: false };
    const ucb = ucAppBegin();
    fs.mkdirSync(path.dirname(file), { recursive: true });
    if (r.exists) { try { writeAtomic(file + ".bak", fs.readFileSync(file)); } catch {} }
    if (!writeAtomic(file, JSON.stringify(j, null, 2) + "\n")) throw new Error(tz("写入 ~/.claude/settings.json 失败"));
    ucAppWrote([".claude/settings.json"], ucb, { ".claude/settings.json": [key] });
    return { ok: true, changed: true };
  });
  EXT_LOCK = job.catch(() => {});
  return job;
}
function writeSkillOverrides(edit) {
  return writeUserSetting("skillOverrides", (j) => {
    const cur = j.skillOverrides && typeof j.skillOverrides === "object" && !Array.isArray(j.skillOverrides) ? { ...j.skillOverrides } : {};
    edit(cur);
    if (Object.keys(cur).length) j.skillOverrides = cur; else delete j.skillOverrides;
  });
}
async function setSkillMode(dir, mode) {
  if (!skillDirOk(dir, listEditableSkillDirs())) return { ok: false, message: "bad name" };
  const allowed = SKILL_MODES;
  if (!allowed.includes(mode)) return { ok: false, message: "bad mode" };
  await writeSkillOverrides((o) => { if (mode === "on") delete o[dir]; else o[dir] = mode; });
  log(`技能 ${dir} → ${mode}`);
  return { ok: true };
}

/** 用户级 MCP 定义（优先读 agy 原生 ~/.gemini/config/mcp_config.json，兼容 settings.json 与 ~/.claude.json，只读） */
function userMcpDef(name) {
  for (const fp of [
    path.join(CFG.home, ".gemini", "config", "mcp_config.json"),
    path.join(CFG.home, ".gemini", "antigravity-cli", "settings.json"),
    path.join(CFG.home, ".claude.json"),
  ]) {
    try {
      const j = JSON.parse(readSmallFile(fp, 32 << 20) || "{}");
      const d = j && j.mcpServers && j.mcpServers[name];
      if (d && typeof d === "object" && !Array.isArray(d)) {
        if (d.serverUrl && !d.url) return { ...d, type: d.type || "http", url: d.serverUrl };
        return d;
      }
    } catch {}
  }
  return null;
}
/** 列表里只显示请求头的名字（值可能是令牌，不显示）：一眼能看出令牌到底配上没有，
 *  不用等 claude 报 "Dynamic Client Registration rejected (HTTP 404)" 再猜。 */
const headerNames = (d) => {
  const h = d && d.headers;
  return h && typeof h === "object" && !Array.isArray(h) ? Object.keys(h).slice(0, 12).join(", ") : "";
};
// 启用前的确认框要看得出加回去的是什么：命令 / 地址之外，环境变量和请求头的名字也带上（值可能是密钥，不显示）
const mcpTarget = (d) => {
  const keys = (o) => (o && typeof o === "object" && !Array.isArray(o) ? Object.keys(o).slice(0, 12).join(", ") : "");
  const env = keys(d.env), hdr = keys(d.headers);
  return (String(d.url || [d.command, ...(Array.isArray(d.args) ? d.args : [])].filter((x) => x != null).join(" ")).slice(0, 300)
    + (env ? ` [env: ${env}]` : "") + (hdr ? ` [headers: ${hdr}]` : "")).slice(0, 500);
};
/** 停用 = 先把定义存进停用名单，再用 claude mcp remove 拿掉；remove 失败就把名单退回去（整段在单把锁内原子化） */
function disableMcp(name) {
  if (!extIdOk(name) || badArg(name)) return Promise.resolve({ ok: false, message: tz("名字格式不对") });
  return withExtLock(async () => {
    const def = userMcpDef(name);
    if (!def) return { ok: false, message: tz("只能停用你自己加的（用户级）MCP 服务器") };
    const off = extOff();
    off.mcp[name] = def;
    if (!saveExtOff(off)) return { ok: false, message: tz("停用名单写不进去") };
    const r = await extExecRaw(["mcp", "remove", "-s", "user", name], 60000);
    if (r.code !== 0) { const o2 = extOff(); delete o2.mcp[name]; saveExtOff(o2); return { ok: false, message: cliMsg(r) }; }
    log(`MCP ${name} 已停用`);
    return { ok: true };
  });
}
/** 启用 = claude mcp add-json 把存着的定义加回去，成功了才从名单里删（整段在单把锁内原子化） */
function enableMcp(name) {
  return withExtLock(async () => {
    const off = extOff(), def = extIdOk(name) ? off.mcp[name] : null;
    if (!def) return { ok: false, message: tz("停用名单里没有它") };
    const r = await extExecRaw(["mcp", "add-json", "-s", "user", name, JSON.stringify(def)], 60000);
    if (r.code !== 0) return { ok: false, message: cliMsg(r) };
    const o2 = extOff(); delete o2.mcp[name]; saveExtOff(o2);
    log(`MCP ${name} 已启用`);
    return { ok: true };
  });
}
/** 停用着的 MCP 直接删掉（不再加回） */
function forgetMcp(name) {
  const off = extOff();
  if (!extIdOk(name) || !off.mcp[name]) return { ok: false, message: tz("停用名单里没有它") };
  delete off.mcp[name];
  return saveExtOff(off) ? { ok: true } : { ok: false, message: tz("停用名单写不进去") };
}
/** 组件 / 工具包模块：只记名单（命令文件不动）；组件自带的技能跟着关 / 开 */
async function setOff(kind, id, on) {
  if (!extIdOk(id)) return { ok: false, message: "bad id" };
  let skill = "";
  if (kind === "comp") {
    const rec = compRecord(id);
    if (!rec) return { ok: false, message: tz("没装这个组件") };
    skill = typeof rec.skill === "string" && extIdOk(rec.skill) ? rec.skill : "";
  } else if (kind === "mod") {
    const mj = modulesInfo();
    const m = mj && (mj.modules || []).find((x) => x && x.id === id);
    if (!m || m.required || m.kind === "shared") return { ok: false, message: tz("这个模块不能停用") };
  } else return { ok: false, message: "bad kind" };
  const off = extOff(), prevKind = [...off[kind]], set = new Set(off[kind]);
  if (on) set.delete(id); else set.add(id);
  off[kind] = [...set];
  if (!saveExtOff(off)) return { ok: false, message: tz("停用名单写不进去") };
  if (skill && fs.existsSync(path.join(SKILLS_DIR, skill))) {
    try {
      await writeSkillOverrides((o) => { if (on) { if (o[skill] === "off") delete o[skill]; } else o[skill] = "off"; });
    } catch (e) {
      off[kind] = prevKind;
      saveExtOff(off);
      return { ok: false, message: e.message || tz("技能开关没写进去") };
    }
  }
  log(`${kind === "comp" ? "组件" : "模块"} ${id} ${on ? "已启用" : "已停用"}`);
  return { ok: true };
}

function deleteSkill(dir) {
  // 只认 ~/.claude/skills 可编辑目录里真有的目录名（中文 / 空格名字的技能也能删；195-J.5）；外部只读技能拒绝删除
  if (!skillDirOk(dir, listEditableSkillDirs())) return { ok: false, message: "bad name" };
  const p = path.join(SKILLS_DIR, dir);
  let st; try { st = fs.lstatSync(p); } catch { return { ok: false, message: "not found" }; }
  // 没有 SKILL.md 的目录（导入到一半失败留下的）也要能删：列表里现在会把它列出来并说明（195-J.10）。
  // 只删 skills 目录下这一级的目录 / 软链本身，不跟链接
  if (!st.isDirectory() && !st.isSymbolicLink()) return { ok: false, message: "not found" };
  const ucb = ucAppBegin();
  fs.rmSync(p, { recursive: true, force: true });
  ucAppWrote([".claude/skills/" + dir], ucb);
  return { ok: true };
}

/** 从 zip 装技能：包里找 SKILL.md，它所在的目录就是技能根（兼容「包一层文件夹」和「直接打包」两种） */
function skillDirName(text, fallback) {
  const fm = /^\uFEFF?---\r?\n([\s\S]*?)\r?\n---/.exec(text);
  const nm = fm && (/^name:\s*(.+?)\s*$/m.exec(fm[1]) || [])[1];
  return String(nm || fallback || "skill").trim().replace(/^["']|["']$/g, "").replace(/[^A-Za-z0-9._-]/g, "-").replace(/^-+|-+$/g, "").slice(0, 64);
}
/** 压缩包目录尾记录（EOCD）里写的条目总数；不是 zip / 找不到目录尾返回 -1。
 *  目录尾只可能在最后 22+65535 字节里，扫法和 zipcore.mjs 的 zipReadCore 相同 */
function zipEntryCount(buf) {
  const floor = Math.max(0, buf.length - 22 - 65535);
  for (let e = buf.length - 22; e >= floor; e--) if (buf.readUInt32LE(e) === 0x06054b50) return buf.readUInt16LE(e + 10);
  return -1;
}
const SKILL_ZIP_MAX_ENTRIES = 4096;   // 技能包正常几十个文件；到几千个多半是整包，解压前就拒（196-供应链.5）
/** 导入技能：zip（含 .skill）里每个 SKILL.md 各算一个技能，一次全装；也接受单独一个 SKILL.md。
 *  同名已存在的跳过并说明，不覆盖。解出的文件逐条异步写，长包不整段卡住事件循环 */
async function importSkill(buf) {
  const isZip = buf.length >= 4 && buf.readUInt32LE(0) === 0x04034b50;
  if (!isZip) {
    const text = buf.toString("utf8");
    if (!/^\uFEFF?---\r?\n[\s\S]*?\r?\n---/.test(text)) throw new Error(tz("不是 zip，也不是带 name 的 SKILL.md"));
    const dir = skillDirName(text, "");
    if (!dir || !SID_RE.test(dir)) throw new Error(tz("技能名不合法"));
    const dst = path.join(SKILLS_DIR, dir);
    if (fs.existsSync(dst)) throw new Error(tz("已有同名技能「{name}」，先删掉旧的", { name: dir }));
    const tmp = path.join(path.dirname(SKILLS_DIR), ".ccapp-skill-import-" + crypto.randomBytes(4).toString("hex"));
    const ucb = ucAppBegin();
    try {
      fs.mkdirSync(tmp, { recursive: true });
      fs.writeFileSync(path.join(tmp, "SKILL.md"), buf);
      fs.mkdirSync(SKILLS_DIR, { recursive: true });
      fs.renameSync(tmp, dst);
      ucAppWrote([`.claude/skills/${dir}/`], ucb);
    } catch (e) {
      try { fs.rmSync(tmp, { recursive: true, force: true }); } catch {}
      throw e;
    }
    return { ok: true, dir, dirs: [dir], skipped: [] };
  }
  // 先按目录尾记录核对条目数再解压：几万个小条目的包光解出来就能占满内存/时间，别等解开才后悔
  const nEntries = zipEntryCount(buf);
  if (nEntries > SKILL_ZIP_MAX_ENTRIES)
    throw new Error(tz("压缩包里的文件太多（{n} 个，最多 {max} 个），没有导入", { n: nEntries, max: SKILL_ZIP_MAX_ENTRIES }));
  const files = (await zipReadAsync(buf, 200 * 1024 * 1024)).filter((f) => !/(^|\/)(__MACOSX|\.git)\//.test(f.name) && !/(^|\/)\._/.test(f.name));
  // 浅的先占：一个技能目录里面再出现的 SKILL.md（示例、模板）归它自己，不另算
  const mds = files.filter((f) => /(^|\/)skill\.md$/i.test(f.name)).sort((a, b) => a.name.split("/").length - b.name.split("/").length);
  if (!mds.length) throw new Error(tz("压缩包里没有 SKILL.md"));
  const roots = [];
  for (const md of mds) {
    const root = md.name.slice(0, md.name.length - "SKILL.md".length);
    if (roots.some((r) => root.startsWith(r.root))) continue;
    roots.push({ root, md });
  }
  const dirs = [], skipped = [];
  for (const { root, md } of roots) {
    const dir = skillDirName(md.data.toString("utf8"), root.replace(/\/$/, "").split("/").pop());
    if (!dir || !SID_RE.test(dir)) { skipped.push({ name: root || md.name, why: tz("技能名不合法") }); continue; }
    const dst = path.join(SKILLS_DIR, dir);
    if (fs.existsSync(dst) && !fs.existsSync(path.join(dst, "SKILL.md"))) { skipped.push({ name: dir, why: tz("已有同名目录，但里面没有 SKILL.md（多半是以前导入到一半失败留下的）。到文件里删掉 ~/.claude/skills/{d} 再导入", { d: dir }) }); continue; }
    if (fs.existsSync(dst) || dirs.includes(dir)) { skipped.push({ name: dir, why: tz("已有同名技能") }); continue; }
    // 先写进临时目录，整个写完再改名过去：写到一半失败（满盘）不留下没有 SKILL.md 的半截目录占着名字（#151-2）。
    // 临时目录在 .claude 下、不在用户配置的监控范围里，和技能目录同一个文件系统，改名是原子的
    const tmp = path.join(path.dirname(SKILLS_DIR), ".ccapp-skill-import-" + crypto.randomBytes(4).toString("hex"));
    const ucb = ucAppBegin();
    try {
      for (const f of files) {
        if (!f.name.startsWith(root)) continue;
        let rel = f.name.slice(root.length);
        if (f === md) rel = "SKILL.md";       // 统一成 Claude 认的大写文件名
        if (!rel || rel.split("/").some((x) => !x || x === "." || x === "..")) continue;
        if (rel === ".cc-source.json") continue;   // 来源记录只由官方目录安装时写：导入的包自带一份就能冒充「官方」（11-03 审查 I-13）
        const out = path.join(tmp, rel);
        await fs.promises.mkdir(path.dirname(out), { recursive: true });
        await fs.promises.writeFile(out, f.data);
      }
      fs.mkdirSync(SKILLS_DIR, { recursive: true });
      fs.renameSync(tmp, dst);
      ucAppWrote([`.claude/skills/${dir}/`], ucb);
    } catch (e) {
      try { fs.rmSync(tmp, { recursive: true, force: true }); } catch {}
      throw e;
    }
    dirs.push(dir);
  }
  if (!dirs.length) throw new Error(skipped.map((x) => `${x.name}：${x.why}`).join("；"));
  return { ok: true, dir: dirs.join("、"), dirs, skipped };
}
export const _extForTest = { importSkill, zipEntryCount, setSkillMode, disableMcp, enableMcp, forgetMcp, setOff, listSkills, listMcp, mcpAddArgs };   // 只给测试用

// ── 路由：/api/ext/ ──
export async function routeExtensions(req, res, u, p) {
  // ── 扩展：插件 / 市场 / MCP / 技能 ──
  if (p.startsWith("/api/ext/")) {
    let body = {};
    if (req.method === "POST" && p !== "/api/ext/skills/import") {
      body = await readJsonObj(req, res);
      if (!body) return;
    }
    try {
      if (req.method === "GET" && p === "/api/ext/plugins") {
        return sendJson(res, 200, await listPlugins());
      }
      if (req.method === "POST" && p === "/api/ext/plugins/install") {
        const r = await pluginOp("install", String(body.id || ""));
        if (r.ok) log(`装了插件 ${body.id}`);
        return sendJson(res, 200, r);
      }
      const op = p.match(/^\/api\/ext\/plugins\/(uninstall|enable|disable)$/);
      if (req.method === "POST" && op) {
        const r = await pluginOp(op[1], String(body.id || ""));
        if (r.ok) log(`插件 ${op[1]} ${body.id}`);
        return sendJson(res, 200, r);
      }
      if (req.method === "GET" && p === "/api/ext/marketplaces") return sendJson(res, 200, { items: [], supported: false });
      if (req.method === "POST" && (p === "/api/ext/marketplaces/add" || p === "/api/ext/marketplaces/remove")) {
        return sendJson(res, 200, { ok: false, message: tz("当前引擎 (Antigravity CLI) 暂不支持插件市场管理") });
      }
      if (req.method === "GET" && p === "/api/ext/mcp") return sendJson(res, 200, { items: await listMcp() });
      if (req.method === "GET" && p === "/api/ext/mcp/get") return sendJson(res, 200, await getMcp({ name: u.searchParams.get("name") }));
      if (req.method === "POST" && p === "/api/ext/mcp/edit") return sendJson(res, 200, await editMcp(body));
      if (req.method === "POST" && p === "/api/ext/mcp/add") return sendJson(res, 200, await addMcp(body));
      if (req.method === "POST" && p === "/api/ext/mcp/remove") return sendJson(res, 200, await removeMcp(body.name));
      if (req.method === "POST" && p === "/api/ext/mcp/disable") return sendJson(res, 200, await disableMcp(String(body.name || "")));
      if (req.method === "POST" && p === "/api/ext/mcp/enable") return sendJson(res, 200, await enableMcp(String(body.name || "")));
      if (req.method === "POST" && p === "/api/ext/mcp/forget") return sendJson(res, 200, forgetMcp(String(body.name || "")));
      if (req.method === "POST" && p === "/api/ext/skills/mode") return sendJson(res, 200, await setSkillMode(String(body.dir || ""), String(body.mode || "")));
      if (req.method === "GET" && p === "/api/ext/off") { const o = extOff(); return sendJson(res, 200, { comp: o.comp, mod: o.mod }); }
      if (req.method === "POST" && p === "/api/ext/off") return sendJson(res, 200, await setOff(String(body.kind || ""), String(body.id || ""), !!body.on));
      if (req.method === "GET" && p === "/api/ext/skills") {
        if (PREFIX) await compIndex(false).catch(() => {});   // 组件技能的英文简介来自索引（有缓存，一般不联网）
        return sendJson(res, 200, { items: listSkills(), dir: SKILLS_DIR, sealed: false });
      }
      if (req.method === "POST" && p === "/api/ext/skills/delete") return sendJson(res, 200, deleteSkill(String(body.dir || "")));
      if (req.method === "POST" && p === "/api/ext/skills/import") return sendJson(res, 200, await importSkill(await readBodyBuf(req, 64 * 1024 * 1024)));
    } catch (e) { return sendJson(res, 200, { ok: false, message: e.message }); }
    return sendJson(res, 404, { error: "not found" });
  }
  return NEXT;
}
