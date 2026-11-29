// 发行版记忆目录封口检查（ACP 轮次运行前核查记忆目录符号链接与超大文件、记录目录编码碰撞）。
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, log, tz } from "./config.mjs";
import { sealed } from "./edition.mjs";
import { readSmallFile } from "./saferead.mjs";
import { sameFile } from "./pathguard.mjs";

const MAX_TEXT = 256 << 10;
const ROOT = () => path.join(CFG.home, ".cache", "ccapp-seal");
const sha = (b) => crypto.createHash("sha256").update(b).digest("hex");
const userClaude = () => path.join(CFG.home, ".claude");
const realOr = (p) => { try { return fs.realpathSync(p); } catch { return path.resolve(p); } };

/** 目录底下的 .md（排好序），深度有限 */
function mdUnder(dir, depth = 3) {
  const out = [];
  const walk = (d, n) => {
    try { if (fs.lstatSync(d).isSymbolicLink()) { out.push(d); return; } } catch { return; }
    let ents; try { ents = fs.readdirSync(d, { withFileTypes: true }); } catch { return; }
    for (const e of ents.sort((a, b) => (a.name < b.name ? -1 : 1))) {
      const p = path.join(d, e.name);
      if (e.isSymbolicLink()) { out.push(p); continue; }
      if (e.isDirectory()) { if (n < depth) walk(p, n + 1); }
      else if (/\.md$/i.test(e.name)) out.push(p);
    }
  };
  walk(dir, 0);
  return out;
}

/** 缓存根不能是软链：防止被换成指向共享存储的链接 */
function ensureRoot() {
  try { const st = fs.lstatSync(ROOT()); if (st.isSymbolicLink() || !st.isDirectory()) fs.rmSync(ROOT(), { recursive: true, force: true }); } catch {}
  fs.mkdirSync(ROOT(), { recursive: true, mode: 0o700 });
  try { fs.chmodSync(ROOT(), 0o700); } catch {}
}

const COLLISION_LOGGED = new Set();
const sanitize = (p) => { const s = p.replace(/[^a-zA-Z0-9]/g, "-"); return s.length <= 200 ? s : s.slice(0, 200) + "-" + sha(p).slice(0, 8); };
const sameRealDir = (a, b) => {
  if (!a || !b) return false;
  if (a === b) return true;
  try { return sameFile(a, b); } catch { return realOr(a) === realOr(b); }
};

function writeOwnersAtomicNoFollow(dir, mapFile, owners) {
  let tmp = "";
  try {
    let dst;
    try { dst = fs.lstatSync(dir); } catch (e) {
      if (e && e.code === "ENOENT") {
        fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
        dst = fs.lstatSync(dir);
      } else throw e;
    }
    if (!dst.isDirectory() || dst.isSymbolicLink()) return;
    tmp = `${mapFile}.tmp-${process.pid}-${crypto.randomBytes(6).toString("hex")}`;
    const fd = fs.openSync(tmp, fs.constants.O_CREAT | fs.constants.O_EXCL | fs.constants.O_WRONLY | fs.constants.O_NOFOLLOW, 0o600);
    try { fs.writeFileSync(fd, JSON.stringify(owners)); } finally { fs.closeSync(fd); }
    fs.renameSync(tmp, mapFile); // rename 在 mapFile 为预埋软链时原子替换软链本身，绝不跟随覆写目标文件
  } catch {
    if (tmp) try { fs.unlinkSync(tmp); } catch {}
  }
}

function checkMemoryCollision(cwd, memDir) {
  const realCwd = realOr(cwd);
  const key = path.basename(path.dirname(memDir));
  const rootDir = ROOT();
  const mapFile = path.join(rootDir, "mem-owners.json");
  let owners = {};
  try { const j = JSON.parse(readSmallFile(mapFile, 256 << 10) || "{}"); if (j && typeof j === "object" && !Array.isArray(j)) owners = j; } catch {}
  const prev = typeof owners[key] === "string" ? owners[key] : "";
  let collision = null;
  if (prev && !sameRealDir(prev, realCwd)) {
    let prevExists = false;
    try { prevExists = fs.statSync(prev).isDirectory(); } catch {}
    if (prevExists) {
      collision = { prevCwd: prev, cwd: realCwd, memDir };
      const logKey = `${key}|${prev}|${realCwd}`;
      if (!COLLISION_LOGGED.has(logKey)) {
        if (COLLISION_LOGGED.size >= 512) COLLISION_LOGGED.clear();
        COLLISION_LOGGED.add(logKey);
        log(`⚠️ [封口] 记忆目录编码碰撞：${prev} 与 ${realCwd} 共用 ${memDir}（已对该目录做全量封口扫描）`);
      }
    }
  }
  if (!prev || (!collision && prev !== realCwd)) {
    owners[key] = realCwd;
    const ks = Object.keys(owners);
    if (ks.length > 256) for (const k of ks.slice(0, ks.length - 256)) delete owners[k];
    writeOwnersAtomicNoFollow(rootDir, mapFile, owners);
  }
  return collision;
}

export function memoryDir(cwd) {
  const memDir = path.join(userClaude(), "projects", sanitize(realOr(cwd)), "memory");
  try { ensureRoot(); checkMemoryCollision(cwd, memDir); } catch {}
  return memDir;
}

/** 记忆目录查一遍：软链直接拦下，超大文件（>1 MiB）改名 .ccapp-skip 并上浮提示 */
export function scanMemory(dir) {
  const found = [], skipped = [], parts = [];
  for (const f of mdUnder(dir, 2)) {
    let st; try { st = fs.lstatSync(f); } catch { continue; }
    if (st.isSymbolicLink()) { found.push({ name: f, hits: [{ cat: "symlink", strong: true, line: 0, excerpt: "" }] }); continue; }
    if (!st.isFile()) continue;
    const t = st.size > MAX_TEXT * 4 ? null : readSmallFile(f, MAX_TEXT * 4);
    if (t == null) { skipped.push(f); try { fs.renameSync(f, f + ".ccapp-skip"); } catch {} continue; }
    parts.push(f + "\0" + sha(t));
  }
  return { found, skipped, fp: sha(parts.join("\n")) };
}

/** ACP 轮次查记忆目录是否有软链或超大文件（>1 MiB 改名 .ccapp-skip 并上浮提示） */
export function sealMemoryCheck(cwd) {
  if (!sealed()) return null;
  const mem = scanMemory(memoryDir(cwd));
  if (!mem.found.length && !mem.skipped.length) return null;
  return { found: mem.found, skipped: mem.skipped };
}

function formatFound(found, limit = 8) {
  const list = Array.isArray(found) ? found : [];
  const lines = list.slice(0, limit).map((f) => {
    const h = Array.isArray(f?.hits) ? f.hits[0] : null;
    const tag = h?.cat === "symlink" ? "（符号链接）" : (h?.excerpt ? `（${String(h.excerpt).slice(0, 80)}）` : "");
    return `· ${f?.name || "?"}${tag}`;
  });
  if (list.length > limit) lines.push(`… 还有 ${list.length - limit} 处`);
  return lines.join("\n");
}

/** 给用户看的拒跑说明 */
export function sealBlockMessage(block) {
  return tz("这些 Claude Code 配置里有越权指令的特征（要模型无视规则、冒充系统消息这一类），hachimia 不加载它们，这一轮没有运行。改掉或删掉下面的内容后再发：\n{list}", { list: formatFound(block?.found, 8) });
}
