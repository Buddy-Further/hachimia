// ─────────────────────────────────────────────────────────────────────
//  native.mjs —— 原生客户端旁路路由 /api/native/*
//
//  1. 复用 vendor/hljs/highlight.min.js（36 语言），分档高亮预算：
//     流式活跃尾块 ≤ 40 行 / 2 KB；定稿闭合块 ≤ 600 行 / 48 KB；HL_CACHE 上限 400 KB。
//  2. vm.runInNewContext(50ms) 无权限沙箱加载经典脚本 gateway/gw/ui-blocks.js；
//     工作区热重载受编译期 AppConfig.WITH_DEV_BRIDGE（CCAPP_WITH_DEV_BRIDGE=1）硬门控，
//     封包版下绝不凭 CCAPP_DEV_UIBLOCKS=1 放开，且仅限工作区单个 ui-blocks.js（≥ 500ms 节流）。
//  3. 完整接入 bus.mjs 重放链与独立原生连接配额；绝不改动原 /api/session/* 与 /api/events。
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { CFG, HERE, PATHS, log } from "./config.mjs";
import { sealed } from "./edition.mjs";
import { APP } from "./appfiles.mjs";
import { NEXT, sendJson, writePaced } from "./http.mjs";
import { BOOT, beginNativeReplay, currentSeq, finishNativeReplay, flushAllPending, getBusReplay, onPublish, registerNativeClient, unregisterNativeClient, writeNativeClient } from "./bus.mjs";
import { NAMES, findSessionFile, peekSession } from "./sessions.mjs";
import { inTrash } from "./sessionops.mjs";
import { findLineOffset, latestTailMeta, lineHas, readSessionForward, readSessionPage } from "./transcript.mjs";
import { incompleteItem } from "./incomplete.mjs";
import { runOfSession } from "./runs.mjs";
import { safeFilePath } from "./files.mjs";
import { cachedModels, effectiveCompactLines, withWindows } from "./models.mjs";
import { PROVIDER, providerById } from "./providers.mjs";
import { effectiveModel } from "./sessmodel.mjs";
import { readAgentIndex } from "./agents.mjs";
import { getAcpPoolBg } from "./acp.mjs";
import { tasksOf } from "./tasks.mjs";

const WITH_DEV_BRIDGE = process.env.CCAPP_WITH_DEV_BRIDGE === "1";
const HOT_CHECK_INTERVAL_MS = 500;
const SANDBOX_TIMEOUT_MS = 50;
const MAX_UIBLOCKS_BYTES = 2 * 1024 * 1024;

// ── 1. 复用 vendor/hljs/highlight.min.js（无权限 vm 沙箱 + 400 KB LRU 缓存） ──
const HL_STREAM_MAX_CHARS = 2048;
const HL_STREAM_MAX_LINES = 40;
const HL_FINAL_MAX_CHARS = 48 * 1024;
const HL_FINAL_MAX_LINES = 600;
const HL_CACHE_MAX_BYTES = 400 * 1024;

const HL_CACHE = new Map();
let hlCacheBytes = 0;

function loadHljs() {
  try {
    let code = null;
    if (APP) {
      const buf = APP.code("web/vendor/hljs/highlight.min.js");
      if (buf) code = buf.toString("utf8");
    } else {
      const f = path.join(PATHS.web, "vendor", "hljs", "highlight.min.js");
      if (fs.existsSync(f)) code = fs.readFileSync(f, "utf8");
    }
    if (!code) return null;
    const ctx = Object.create(null);
    ctx.self = ctx;
    ctx.window = ctx;
    ctx.globalThis = ctx;
    vm.runInNewContext(code, ctx, { timeout: 2000, filename: "highlight.min.js" });
    return ctx.hljs && typeof ctx.hljs.highlight === "function" ? ctx.hljs : null;
  } catch (e) {
    log("[native] 加载 vendor/hljs 失败：" + (e?.message || e));
    return null;
  }
}

const HLJS = loadHljs();

function countLinesBounded(str, limit) {
  let lines = 1, at = -1;
  while ((at = str.indexOf("\n", at + 1)) >= 0) {
    if (++lines > limit) return lines;
  }
  return lines;
}

function normalizeHlClass(raw) {
  const s = String(raw || "");
  if (s.includes("comment") || s.includes("quote")) return "comment";
  if (s.includes("string") || s.includes("regexp") || s.includes("template")) return "string";
  if (s.includes("number")) return "number";
  if (s.includes("keyword") || s.includes("selector-tag")) return "keyword";
  if (s.includes("literal")) return "literal";
  if (s.includes("built_in") || s.includes("builtin")) return "built_in";
  if (s.includes("type") || s.includes("class")) return "type";
  if (s.includes("title") || s.includes("function") || s.includes("section")) return "title";
  if (s.includes("attr") || s.includes("property") || s.includes("tag") || s.includes("name")) return "attr";
  if (s.includes("meta") || s.includes("doctag")) return "meta";
  if (s.includes("addition")) return "addition";
  if (s.includes("deletion")) return "deletion";
  if (s.includes("variable") || s.includes("params")) return "variable";
  if (s.includes("operator") || s.includes("symbol")) return "operator";
  if (s.includes("punctuation")) return "punctuation";
  return "";
}

/** 将 hljs 输出的极简 HTML 线性扫描为 UTF-16 span 数组 [{ s, e, c }] */
export function hljsHtmlToTokens(html) {
  const s = String(html || "");
  const out = [];
  const stack = [];
  let i = 0, n = s.length, pos = 0;

  while (i < n) {
    if (s[i] === "<") {
      const gt = s.indexOf(">", i + 1);
      if (gt < 0) break;
      const tag = s.slice(i + 1, gt);
      if (tag.startsWith("/")) {
        if (stack.length) stack.pop();
      } else if (tag.startsWith("span")) {
        const m = /class="([^"]+)"/.exec(tag);
        stack.push(m ? normalizeHlClass(m[1]) : "");
      }
      i = gt + 1;
      continue;
    }
    const startPos = pos;
    while (i < n && s[i] !== "<") {
      if (s[i] === "&") {
        const semi = s.indexOf(";", i + 1);
        if (semi > i && semi - i <= 8) {
          const ent = s.slice(i + 1, semi);
          if (ent === "lt" || ent === "gt" || ent === "amp" || ent === "quot" || ent === "#x27" || ent === "#39") {
            pos += 1;
            i = semi + 1;
            continue;
          }
          if (ent.startsWith("#x")) {
            const cp = parseInt(ent.slice(2), 16);
            if (Number.isFinite(cp) && cp >= 0) {
              pos += cp > 0xffff ? 2 : 1;
              i = semi + 1;
              continue;
            }
          } else if (ent.startsWith("#")) {
            const cp = parseInt(ent.slice(1), 10);
            if (Number.isFinite(cp) && cp >= 0) {
              pos += cp > 0xffff ? 2 : 1;
              i = semi + 1;
              continue;
            }
          }
        }
      }
      pos += 1;
      i += 1;
    }
    const cls = stack.length ? stack[stack.length - 1] : "";
    if (cls && pos > startPos) {
      const prev = out.length ? out[out.length - 1] : null;
      if (prev && prev.c === cls && prev.e === startPos) prev.e = pos;
      else out.push({ s: startPos, e: pos, c: cls });
    }
  }
  return out;
}

function hlCachePut(key, tokens) {
  const bytes = key.length * 2 + tokens.length * 32 + 64;
  if (bytes > HL_CACHE_MAX_BYTES / 4) return tokens;
  if (HL_CACHE.has(key)) {
    hlCacheBytes -= HL_CACHE.get(key).bytes;
    HL_CACHE.delete(key);
  }
  while (hlCacheBytes + bytes > HL_CACHE_MAX_BYTES && HL_CACHE.size) {
    const oldestKey = HL_CACHE.keys().next().value;
    hlCacheBytes -= HL_CACHE.get(oldestKey).bytes;
    HL_CACHE.delete(oldestKey);
  }
  HL_CACHE.set(key, { tokens, bytes });
  hlCacheBytes += bytes;
  return tokens;
}

export function highlightCode(lang, code, streaming = false) {
  if (!HLJS || typeof lang !== "string" || !lang || typeof code !== "string" || !code) return [];
  const normLang = lang.trim().toLowerCase();
  const maxChars = streaming ? HL_STREAM_MAX_CHARS : HL_FINAL_MAX_CHARS;
  const maxLines = streaming ? HL_STREAM_MAX_LINES : HL_FINAL_MAX_LINES;
  if (code.length > maxChars || countLinesBounded(code, maxLines) > maxLines) return [];
  if (!HLJS.getLanguage(normLang)) return [];

  if (!streaming) {
    const key = normLang + "\0" + code;
    const hit = HL_CACHE.get(key);
    if (hit) {
      HL_CACHE.delete(key);
      HL_CACHE.set(key, hit);
      return hit.tokens;
    }
    try {
      const html = HLJS.highlight(code, { language: normLang, ignoreIllegals: true }).value;
      return hlCachePut(key, hljsHtmlToTokens(html));
    } catch { return []; }
  }
  try {
    const html = HLJS.highlight(code, { language: normLang, ignoreIllegals: true }).value;
    return hljsHtmlToTokens(html);
  } catch { return []; }
}

// ── 2. ui-blocks.js 无权限 vm 沙箱加载与热重载门控 ───────────────────
let schemaEpoch = 1;
let uiBlocksMod = null;
let loadedHotMtime = -1;
let lastHotCheckAt = 0;
let activeHighlightCode = highlightCode;
let deferHighlightDepth = 0;

function gatedHighlightCode(lang, code, streaming = false) {
  if (deferHighlightDepth > 0) return [];
  return activeHighlightCode(lang, code, streaming);
}

function withDeferredHighlight(fn) {
  deferHighlightDepth++;
  try {
    return fn();
  } finally {
    deferHighlightDepth--;
  }
}

function highlightCodeBlocksInPlace(blocks) {
  if (!Array.isArray(blocks) || typeof activeHighlightCode !== "function") return;
  for (const b of blocks) {
    if (!b || b.type !== "code" || !b.lang || !b.code) continue;
    if (Array.isArray(b.tokens) && b.tokens.length > 0) continue;
    try {
      const res = activeHighlightCode(b.lang, b.code, false);
      if (Array.isArray(res)) b.tokens = res;
    } catch { /* 沙箱高亮失败退回素颜 */ }
  }
}

/** 仅允许在非封包版或编译期开启 AppConfig.WITH_DEV_BRIDGE 时热读工作区单个 ui-blocks.js */
export function canHotReloadWorkspace(opts = {}) {
  if (opts && opts.withDevBridge !== undefined) {
    return !sealed() || !!opts.withDevBridge;
  }
  return !sealed() || WITH_DEV_BRIDGE;
}

/** 纯沙箱执行经典脚本源码：50ms 超时、无 Node 全局、禁 eval/new Function */
export function loadUiBlocksSandbox(source, { hl = highlightCode, timeout = SANDBOX_TIMEOUT_MS } = {}) {
  const exportsObj = Object.create(null);
  const sandbox = Object.create(null);
  sandbox.exports = exportsObj;
  sandbox.highlightCode = typeof hl === "function" ? hl : null;
  vm.runInNewContext(String(source || ""), sandbox, {
    timeout,
    filename: "ui-blocks.js",
    contextCodeGeneration: { strings: false, wasm: false },
  });
  if (typeof exportsObj.parseMarkdownBlocks !== "function" || typeof exportsObj.itemsToBlocks !== "function") {
    throw new Error("ui-blocks.js 缺少必需导出函数");
  }
  return exportsObj;
}

function readBundledUiBlocksSource() {
  if (APP) {
    const txt = APP.text("gw/ui-blocks.js");
    if (txt) return txt;
    const buf = APP.code("gw/ui-blocks.js");
    if (buf) return buf.toString("utf8");
  }
  return fs.readFileSync(path.join(HERE, "gw", "ui-blocks.js"), "utf8");
}

function ensureUiBlocksLoaded() {
  if (!uiBlocksMod) {
    uiBlocksMod = loadUiBlocksSandbox(readBundledUiBlocksSource(), { hl: gatedHighlightCode });
  }
  return uiBlocksMod;
}

/** 原子捕获 { mod, epoch } 对，确保跨 await 后返回与构造块使用同一代版本号（B5-08） */
function captureUiBlocks() {
  return { mod: ensureUiBlocksLoaded(), epoch: schemaEpoch };
}

function readRegularFileBounded(filePath, maxBytes) {
  const flags = fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0);
  const fd = fs.openSync(filePath, flags);
  try {
    const st = fs.fstatSync(fd);
    if (!st.isFile()) return null;
    if (st.size > maxBytes) throw new Error(`ui-blocks.js exceeds ${maxBytes} bytes`);
    const buf = Buffer.allocUnsafe(st.size);
    let off = 0;
    while (off < st.size) {
      const n = fs.readSync(fd, buf, off, st.size - off, off);
      if (n <= 0) break;
      off += n;
    }
    return { st, src: buf.subarray(0, off).toString("utf8") };
  } finally {
    try { fs.closeSync(fd); } catch { /* 忽略关闭异常 */ }
  }
}

const nativeStreams = new Set(); // 已连接的 /api/native/events 订阅上下文

function broadcastResetLive(epoch) {
  const line = `data: ${JSON.stringify({ type: "reset_live", schemaEpoch: epoch })}\n\n`;
  for (const ctx of nativeStreams) {
    if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
    ctx.pendDelta = null;
    ctx.liveRuns.clear();
    ctx.liveBytes = 0;
    if (ctx.replaying) {
      ctx.resetDuringReplayEpoch = epoch;
      // 丢弃热重载前的活块事件，仅保留全局透传与 ACP 换号 init，避免旧代残片越过 reset_live
      ctx.replayLiveBuffer = ctx.replayLiveBuffer.filter(
        (it) => it && it.ev && (PASSTHROUGH_TYPES.has(it.ev.type) || (it.ev.type === "init" && it.ev.switchedFrom))
      );
      let bytes = 0;
      for (const it of ctx.replayLiveBuffer) bytes += approxEventBytes(it.ev);
      ctx.replayLiveBytes = bytes;
      continue;
    }
    writeNativeClient(ctx.res, line);
  }
}

/** 按 mtimeMs ≥ 500ms 节流检查工作区唯一文件 <workspace>/ui-blocks.js */
export function maybeHotReload(opts = {}) {
  const force = !!opts.force;
  if (!canHotReloadWorkspace(opts)) return { reloaded: false, allowed: false, schemaEpoch };
  const now = Date.now();
  if (!force && now - lastHotCheckAt < HOT_CHECK_INTERVAL_MS) {
    return { reloaded: false, allowed: true, throttled: true, schemaEpoch };
  }
  lastHotCheckAt = now;
  const wsFile = path.join(opts.workspace || CFG.workspace, "ui-blocks.js");
  try {
    const st0 = fs.lstatSync(wsFile);
    if (!st0.isFile() || st0.isSymbolicLink()) return { reloaded: false, allowed: true, schemaEpoch };
    if (st0.mtimeMs === loadedHotMtime && uiBlocksMod) return { reloaded: false, allowed: true, schemaEpoch };
    const opened = readRegularFileBounded(wsFile, MAX_UIBLOCKS_BYTES);
    if (!opened) return { reloaded: false, allowed: true, schemaEpoch };
    const nextMod = loadUiBlocksSandbox(opened.src, { hl: gatedHighlightCode });
    uiBlocksMod = nextMod;
    loadedHotMtime = opened.st.mtimeMs;
    schemaEpoch++;
    log(`[native] 已热重载工作区 ui-blocks.js（schemaEpoch=${schemaEpoch}）`);
    broadcastResetLive(schemaEpoch);
    return { reloaded: true, allowed: true, schemaEpoch };
  } catch (e) {
    if (e && e.code === "ENOENT") return { reloaded: false, allowed: true, schemaEpoch };
    log(`[native] 工作区 ui-blocks.js 热重载失败，保留旧版：${e?.message || e}`);
    return { reloaded: false, allowed: true, error: String(e?.message || e), schemaEpoch };
  }
}

export function getSchemaEpoch() { return schemaEpoch; }

// ── 3. 本地图片头尺寸窥探（锁宽高比防加载跳动） ──────────────────────
function readIsoBox(buf, off, limit) {
  if (off + 8 > limit) return null;
  const size32 = buf.readUInt32BE(off);
  const type = buf.toString("latin1", off + 4, off + 8);
  let hdr = 8;
  let end = limit;
  if (size32 === 1) {
    if (off + 16 > limit) return null;
    const big = buf.readBigUInt64BE(off + 8);
    if (big < 16n) return null;
    hdr = 16;
    const rem = BigInt(limit - off);
    end = big < rem ? off + Number(big) : limit;
  } else if (size32 === 0) {
    end = limit;
  } else if (size32 < 8) {
    return null;
  } else {
    end = off + size32 < limit ? off + size32 : limit;
  }
  const dataStart = off + hdr;
  if (dataStart > end) return null;
  return { type, dataStart, end, next: end };
}

function parseIsoBmffDims(buf) {
  if (!buf || buf.length < 16 || buf.toString("latin1", 4, 8) !== "ftyp") return null;
  const limit = buf.length;
  let off = 0, topGuard = 0;
  let metaBox = null;
  while (off + 8 <= limit && topGuard++ < 256) {
    const box = readIsoBox(buf, off, limit);
    if (!box || box.next <= off) break;
    if (box.type === "meta") { metaBox = box; break; }
    off = box.next;
  }
  if (!metaBox) return null;
  // meta 是 FullBox（4 字节 version + flags）
  let mOff = metaBox.dataStart + 4;
  if (mOff + 8 > metaBox.end) return null;
  let primaryItemId = null;
  let iprpBox = null;
  let mGuard = 0;
  while (mOff + 8 <= metaBox.end && mGuard++ < 256) {
    const child = readIsoBox(buf, mOff, metaBox.end);
    if (!child || child.next <= mOff) break;
    if (child.type === "pitm" && child.dataStart + 6 <= child.end) {
      const ver = buf[child.dataStart];
      if (ver === 0 && child.dataStart + 6 <= child.end) primaryItemId = buf.readUInt16BE(child.dataStart + 4);
      else if (ver >= 1 && child.dataStart + 8 <= child.end) primaryItemId = buf.readUInt32BE(child.dataStart + 4);
    } else if (child.type === "iprp") {
      iprpBox = child;
    }
    mOff = child.next;
  }
  if (!iprpBox) return null;
  const ipcoProps = [null]; // ISO/IEC 23008-12 1-based property indices
  const ipmaMap = new Map();
  let rOff = iprpBox.dataStart, rGuard = 0;
  while (rOff + 8 <= iprpBox.end && rGuard++ < 64) {
    const box = readIsoBox(buf, rOff, iprpBox.end);
    if (!box || box.next <= rOff) break;
    if (box.type === "ipco") {
      let pOff = box.dataStart, pGuard = 0;
      while (pOff + 8 <= box.end && pGuard++ < 512) {
        const prop = readIsoBox(buf, pOff, box.end);
        if (!prop || prop.next <= pOff) break;
        if (prop.type === "ispe" && prop.dataStart + 12 <= prop.end) {
          const w = buf.readUInt32BE(prop.dataStart + 4);
          const h = buf.readUInt32BE(prop.dataStart + 8);
          ipcoProps.push(w > 0 && h > 0 ? { type: "ispe", width: w, height: h } : null);
        } else if (prop.type === "irot" && prop.dataStart + 1 <= prop.end) {
          const angle = buf[prop.dataStart] & 0x03;
          ipcoProps.push({ type: "irot", swap: angle === 1 || angle === 3 });
        } else {
          ipcoProps.push(null);
        }
        pOff = prop.next;
      }
    } else if (box.type === "ipma" && box.dataStart + 8 <= box.end) {
      const ver = buf[box.dataStart];
      const flags = (buf[box.dataStart + 1] << 16) | (buf[box.dataStart + 2] << 8) | buf[box.dataStart + 3];
      const entryCount = Math.min(buf.readUInt32BE(box.dataStart + 4), 1024);
      const idBytes = ver < 1 ? 2 : 4;
      const idxBytes = (flags & 1) ? 2 : 1;
      let pos = box.dataStart + 8;
      for (let e = 0; e < entryCount; e++) {
        if (pos + idBytes + 1 > box.end) break;
        const itemId = idBytes === 2 ? buf.readUInt16BE(pos) : buf.readUInt32BE(pos);
        pos += idBytes;
        const assocCount = buf[pos++];
        if (pos + assocCount * idxBytes > box.end) break;
        let list = ipmaMap.get(itemId);
        if (!list) { list = []; ipmaMap.set(itemId, list); }
        for (let a = 0; a < assocCount; a++) {
          const raw = idxBytes === 2 ? buf.readUInt16BE(pos) : buf[pos];
          pos += idxBytes;
          list.push(idxBytes === 2 ? (raw & 0x7fff) : (raw & 0x7f));
        }
      }
    }
    rOff = box.next;
  }
  let chosen = null;
  let swap = false;
  const primaryIndices = primaryItemId != null ? ipmaMap.get(primaryItemId) : null;
  if (primaryIndices && primaryIndices.length) {
    for (const idx of primaryIndices) {
      const p = ipcoProps[idx];
      if (!p) continue;
      if (p.type === "ispe") chosen = p;
      else if (p.type === "irot" && p.swap) swap = true;
    }
  }
  if (!chosen) {
    let bestArea = 0;
    for (let i = 1; i < ipcoProps.length; i++) {
      const p = ipcoProps[i];
      if (!p) continue;
      if (p.type === "ispe") {
        const area = p.width * p.height;
        if (area > bestArea) { bestArea = area; chosen = p; }
      } else if (p.type === "irot" && p.swap) {
        swap = true;
      }
    }
  }
  if (!chosen) return null;
  return swap ? { width: chosen.height, height: chosen.width } : { width: chosen.width, height: chosen.height };
}

function parseJpegExifOrientation(buf, segDataStart, segEnd) {
  if (segDataStart + 14 > segEnd) return 0;
  if (buf.toString("latin1", segDataStart, segDataStart + 6) !== "Exif\0\0") return 0;
  const tiff = segDataStart + 6;
  const bo0 = buf[tiff], bo1 = buf[tiff + 1];
  const le = bo0 === 0x49 && bo1 === 0x49;
  const be = bo0 === 0x4d && bo1 === 0x4d;
  if (!le && !be) return 0;
  const u16 = (o) => (le ? buf.readUInt16LE(o) : buf.readUInt16BE(o));
  const u32 = (o) => (le ? buf.readUInt32LE(o) : buf.readUInt32BE(o));
  if (u16(tiff + 2) !== 0x002a) return 0;
  const ifd0Off = u32(tiff + 4);
  const ifd0 = tiff + ifd0Off;
  if (ifd0 < tiff || ifd0 + 2 > segEnd) return 0;
  const entries = Math.min(u16(ifd0), 256);
  for (let e = 0; e < entries; e++) {
    const ent = ifd0 + 2 + e * 12;
    if (ent + 12 > segEnd) break;
    if (u16(ent) === 0x0112) {
      const type = u16(ent + 2);
      const count = u32(ent + 4);
      if (type === 3 && count >= 1) return u16(ent + 8);
      break;
    }
  }
  return 0;
}

export function parseImageDimsFromBuf(buf) {
  if (!buf || buf.length < 16) return null;
  // PNG: 89 50 4E 47 0D 0A 1A 0A, IHDR width/height at 16..24
  if (buf.length >= 24 && buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47) {
    const w = buf.readUInt32BE(16), h = buf.readUInt32BE(20);
    return w > 0 && h > 0 ? { width: w, height: h } : null;
  }
  // GIF87a / GIF89a
  if (buf[0] === 0x47 && buf[1] === 0x49 && buf[2] === 0x46) {
    const w = buf.readUInt16LE(6), h = buf.readUInt16LE(8);
    return w > 0 && h > 0 ? { width: w, height: h } : null;
  }
  // BMP
  if (buf.length >= 26 && buf[0] === 0x42 && buf[1] === 0x4d) {
    const w = buf.readInt32LE(18), h = Math.abs(buf.readInt32LE(22));
    return w > 0 && h > 0 ? { width: w, height: h } : null;
  }
  // WebP: RIFF....WEBP
  if (buf.length >= 30 && buf.toString("ascii", 0, 4) === "RIFF" && buf.toString("ascii", 8, 12) === "WEBP") {
    const chunk = buf.toString("ascii", 12, 16);
    if (chunk === "VP8 " && buf.length >= 30) {
      const w = buf.readUInt16LE(26) & 0x3fff, h = buf.readUInt16LE(28) & 0x3fff;
      return w > 0 && h > 0 ? { width: w, height: h } : null;
    }
    if (chunk === "VP8L" && buf.length >= 25) {
      const b0 = buf[21], b1 = buf[22], b2 = buf[23], b3 = buf[24];
      const w = 1 + (((b1 & 0x3f) << 8) | b0);
      const h = 1 + (((b3 & 0x0f) << 10) | (b2 << 2) | ((b1 & 0xc0) >> 6));
      return w > 0 && h > 0 ? { width: w, height: h } : null;
    }
    if (chunk === "VP8X" && buf.length >= 30) {
      const w = 1 + (buf[24] | (buf[25] << 8) | (buf[26] << 16));
      const h = 1 + (buf[27] | (buf[28] << 8) | (buf[29] << 16));
      return w > 0 && h > 0 ? { width: w, height: h } : null;
    }
  }
  // ISO BMFF (HEIC / HEIF / AVIF): meta -> iprp -> ipco -> ispe + irot
  if (buf.toString("latin1", 4, 8) === "ftyp") {
    return parseIsoBmffDims(buf);
  }
  // JPEG: FF D8 ... APP1(EXIF Orientation) + SOF
  if (buf[0] === 0xff && buf[1] === 0xd8) {
    let i = 2;
    let orientation = 0;
    let dims = null;
    while (i + 2 <= buf.length) {
      if (buf[i] !== 0xff) { i++; continue; }
      while (i < buf.length && buf[i] === 0xff) i++;
      if (i >= buf.length) break;
      const marker = buf[i++];
      if (marker === 0xd9 || marker === 0xda) break;
      if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd8)) continue;
      if (i + 2 > buf.length) break;
      const segLen = buf.readUInt16BE(i);
      if (segLen < 2 || i + segLen > buf.length) break;
      if (marker === 0xe1 && !orientation) {
        orientation = parseJpegExifOrientation(buf, i + 2, i + segLen);
      } else if (!dims && marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc && i + 7 <= buf.length) {
        const h = buf.readUInt16BE(i + 3), w = buf.readUInt16BE(i + 5);
        if (w > 0 && h > 0) dims = { width: w, height: h };
      }
      if (dims && orientation) break;
      i += segLen;
    }
    if (!dims) return null;
    return orientation >= 5 && orientation <= 8 ? { width: dims.height, height: dims.width } : dims;
  }
  return null;
}

export async function peekImageDims(filePath) {
  const r = safeFilePath(filePath, { allowBrainRead: true });
  if (r.error) return { missing: true, width: 0, height: 0 };
  let fh = null;
  try {
    fh = await fs.promises.open(r.file, "r");
    const buf = Buffer.alloc(Math.min(65536, Math.max(32, r.size || 65536)));
    const { bytesRead } = await fh.read(buf, 0, buf.length, 0);
    const dims = parseImageDimsFromBuf(buf.subarray(0, bytesRead));
    return { missing: false, width: dims ? dims.width : 0, height: dims ? dims.height : 0 };
  } catch {
    return { missing: true, width: 0, height: 0 };
  } finally {
    if (fh) { try { await fh.close(); } catch {} }
  }
}

async function enrichImageBlocks(blocks) {
  const seen = new Map();
  for (const b of blocks) {
    if (!b || b.type !== "image" || !b.path) continue;
    let info = seen.get(b.path);
    if (!info) {
      info = await peekImageDims(b.path);
      seen.set(b.path, info);
    }
    b.missing = !!info.missing;
    b.width = info.width || 0;
    b.height = info.height || 0;
  }
}

// ── 4. 块预算分页 + 200 KB 复合游标 (byteOffset:blockIndex) + 跨页 tool_result ──
function parseCompoundCursor(raw) {
  if (raw == null || raw === "") return null;
  const s = String(raw).trim();
  const parts = s.split(":");
  const byteOffset = Number(parts[0]);
  const blockIndex = parts.length > 1 ? Number(parts[1]) : 0;
  if (!Number.isFinite(byteOffset) || byteOffset < 0) return null;
  return {
    byteOffset: Math.floor(byteOffset),
    blockIndex: Number.isFinite(blockIndex) && blockIndex >= 0 ? Math.floor(blockIndex) : 0,
  };
}

function collectToolResults(items, out = {}) {
  for (const it of items || []) {
    if (it && it.role === "tool_result" && it.id) {
      out[it.id] = {
        ok: it.ok !== false,
        text: String(it.text || ""),
        cancelled: !!it.cancelled,
        ...(it.isBgLaunch ? { isBgLaunch: true } : {}),
      };
    }
  }
  return out;
}

function loadSessionLedgers(sid) {
  let agents = [];
  let bgList = [];
  try {
    const rawAg = sid ? readAgentIndex(sid) : null;
    if (Array.isArray(rawAg)) agents = rawAg;
    else if (rawAg && typeof rawAg === "object") agents = Array.isArray(rawAg.agents) ? rawAg.agents : Object.values(rawAg);
  } catch {}
  try {
    const rawBg = sid ? getAcpPoolBg(sid) : null;
    if (Array.isArray(rawBg)) bgList = rawBg;
    else if (rawBg && typeof rawBg === "object") bgList = Object.values(rawBg);
  } catch {}
  return { agents, bgList };
}

function hasPendingTools(blocks) {
  for (const b of blocks) {
    if (b && b.type === "tool_group" && Array.isArray(b.items)) {
      if (b.items.some((it) => it && it.kind === "tool" && (it.status === "running" || it.status === "background" || it.status === "unknown"))) return true;
    }
  }
  return false;
}

export function applyExtraToolResultsInPlace(blocks, extraRes, mod = null, opts = {}) {
  if (!Array.isArray(blocks) || !extraRes) return;
  const o = opts || {};
  const agents = Array.isArray(o.agents) ? o.agents : [];
  const bgList = Array.isArray(o.bgList) ? o.bgList : [];
  for (const b of blocks) {
    if (!b || b.type !== "tool_group" || !Array.isArray(b.items)) continue;
    let changed = false;
    for (const item of b.items) {
      if (!item || item.kind !== "tool" || !item.id) continue;
      const res = extraRes[item.id];
      if (!res) continue;
      if (item.status === "running" || item.status === "background" || item.status === "unknown" || item.outputPreview === "") {
        const resOk = res.ok !== false;
        const resCancelled = !!res.cancelled;
        const resText = String(res.text || "");
        let nextStatus = resCancelled ? "cancelled" : resOk ? "done" : "error";
        if (!resCancelled && resOk) {
          let parsedInput = null;
          try {
            if (typeof item.inputPreview === "string" && item.inputPreview.trim().startsWith("{")) {
              parsedInput = JSON.parse(item.inputPreview);
            }
          } catch {}
          const isBgLaunch = Boolean(res.isBgLaunch)
            || (mod && typeof mod.isAsyncAgentResult === "function" && mod.isAsyncAgentResult(item.name, parsedInput, resText, resOk))
            || (mod && typeof mod.isBgShellResult === "function" && mod.isBgShellResult(item.name, parsedInput, resText, resOk));
          if (isBgLaunch) {
            let ledgerStatus = null;
            for (const ag of agents) {
              if (!ag || typeof ag !== "object") continue;
              const matched = (ag.toolId && ag.toolId === item.id)
                || (ag.id && resText.includes(String(ag.id)))
                || (ag.conversationId && resText.includes(String(ag.conversationId)));
              if (matched) {
                const ast = String(ag.status || "").toLowerCase();
                ledgerStatus = (ast === "running" || ast === "pending") ? "background"
                  : (ast === "failed" || ast === "error") ? "error"
                  : (ast === "stopped" || ast === "cancelled") ? "cancelled"
                  : "done";
                break;
              }
            }
            if (!ledgerStatus) {
              const cmd = parsedInput && typeof parsedInput === "object" ? String(parsedInput.CommandLine || parsedInput.command || "") : "";
              for (const bg of bgList) {
                if (!bg || typeof bg !== "object") continue;
                const matched = (bg.toolId && bg.toolId === item.id)
                  || (bg.id && resText.includes(String(bg.id)))
                  || (cmd && bg.cmd && String(bg.cmd) === cmd);
                if (matched) {
                  const bst = String(bg.status || "running").toLowerCase();
                  ledgerStatus = (bst === "running" || bst === "pending") ? "background"
                    : (bst === "failed" || bst === "error") ? "error"
                    : (bst === "stopped" || bst === "cancelled") ? "cancelled"
                    : "done";
                  break;
                }
              }
            }
            nextStatus = ledgerStatus || "background";
          }
        }
        item.status = nextStatus;
        item.outputPreview = resText.slice(0, 1600);
        changed = true;
      }
    }
    if (changed) {
      if (mod && typeof mod.summarizeGroupTitle === "function") {
        const meta = mod.summarizeGroupTitle(b.items);
        b.title = meta.title;
        b.summary = meta.summary;
        b.status = meta.status;
      } else {
        let running = 0, bg = 0, errs = 0, interr = 0, unk = 0, cancel = 0, ok = 0;
        for (const item of b.items) {
          if (!item) continue;
          if (item.status === "running") running++;
          else if (item.status === "background") bg++;
          else if (item.kind !== "thinking") {
            if (item.status === "error") errs++;
            else if (item.status === "interrupted") interr++;
            else if (item.status === "unknown") unk++;
            else if (item.status === "cancelled") cancel++;
            else ok++;
          } else if (item.status === "error") errs++;
        }
        b.status = running > 0 ? "running"
          : bg > 0 ? "background"
          : errs > 0 ? "error"
          : interr > 0 ? "interrupted"
          : unk > 0 ? "unknown"
          : (cancel > 0 && ok === 0) ? "cancelled"
          : "done";
      }
    }
  }
}

function parseNonNegInt(raw) {
  const n = (typeof raw === "number" || (typeof raw === "string" && raw.trim() !== "")) ? Number(raw) : NaN;
  return (Number.isFinite(n) && n >= 0) ? n : null;
}

function extractLiveContextTokens(log) {
  if (!Array.isArray(log) || !log.length) return undefined;
  for (let i = log.length - 1; i >= 0; i--) {
    const e = log[i];
    if (!e || typeof e !== "object") continue;
    if (e.type === "compacted") {
      const p = parseNonNegInt(e.post ?? e.postTokens);
      return p !== null ? p : null;
    }
    if (e.type === "usage") {
      const n = parseNonNegInt(e.contextTokens ?? e.used ?? e.context_tokens);
      if (n !== null) return n;
    }
  }
  return undefined;
}

function sessionContextMeta(sid, liveLog = null) {
  let liveWin = 0;
  if (Array.isArray(liveLog)) {
    for (let i = liveLog.length - 1; i >= 0; i--) {
      const e = liveLog[i];
      if (e && e.type === "usage" && Number(e.contextWindow) > 0) {
        liveWin = Number(e.contextWindow);
        break;
      }
    }
  }
  try {
    const now = effectiveModel(sid || "");
    const pp = providerById(now.provider) || PROVIDER;
    const own = withWindows(cachedModels(pp), pp);
    const want = now.model || pp.defaultModel;
    const cur = (want ? own.find((m) => m.id === want) : own[0]) || {};
    const cw = pp.protocol === "openai"
      ? (Number(cur.context_window) || 0)
      : (liveWin > 0 ? liveWin : (Number(cur.context_window) || 0));
    const lines = effectiveCompactLines(cw, pp);
    return {
      contextWindow: cw,
      compactLine: Number(lines.compactLine) || 0,
    };
  } catch {
    return { contextWindow: liveWin, compactLine: 0 };
  }
}

/**
 * 构建一页原生聊天块（支持 ~120 块/页、单条 200 KB 消息复合游标切片与跨页 tool_result 关联）。
 */
export async function buildNativeSessionPage(file, {
  id = "",
  title = "",
  cwd = "",
  before = null,
  blockBudget = 120,
  excludeFrom = 0,
  liveRun = null,
  mergeProse = false,
  liveLogSnapshot = null,
} = {}) {
  maybeHotReload();
  const { mod, epoch } = captureUiBlocks();
  const budget = Math.max(20, Math.min(400, Math.floor(Number(blockBudget) || 120)));
  const itemLimit = Math.max(12, Math.min(40, Math.ceil(budget / 3)));
  const cur = parseCompoundCursor(before);
  const isLatest = !cur;
  const ledgers = loadSessionLedgers(id);

  let blocks = [];
  let cursorOut = "0:0";
  let hasMore = false;
  let fileSize = 0;
  let toolResults = {};
  let contextTokens;
  let pageTailMeta = null;

  const snapLog = Array.isArray(liveLogSnapshot) ? liveLogSnapshot : (liveRun && Array.isArray(liveRun.log) ? liveRun.log : null);
  const liveCtx = (isLatest && liveRun && snapLog && snapLog.length) ? extractLiveContextTokens(snapLog) : undefined;

  if (cur && cur.blockIndex > 0) {
    // 复合游标继续向前切同一页（byteOffset 处正向补足至 >= cur.blockIndex 块，切 [sliceStart, cur.blockIndex)）
    const fwd = await readSessionForward(file, { after: cur.byteOffset, limit: itemLimit, excludeFrom });
    fileSize = fwd.size;
    const items = fwd.items.slice();
    let nextOff = fwd.next;
    let conv = withDeferredHighlight(() => mod.itemsToBlocks(items, { pageKey: "o" + cur.byteOffset, mergeProse, cwd, live: !!liveRun, agents: ledgers.agents, bgList: ledgers.bgList }));
    let guard = 0;
    while (conv.blocks.length < cur.blockIndex && nextOff < fileSize && guard++ < 16) {
      const moreFwd = await readSessionForward(file, { after: nextOff, limit: itemLimit, excludeFrom });
      if (moreFwd.next <= nextOff) break;
      nextOff = moreFwd.next;
      if (moreFwd.items.length) {
        items.push(...moreFwd.items);
        conv = withDeferredHighlight(() => mod.itemsToBlocks(items, { pageKey: "o" + cur.byteOffset, mergeProse, cwd, live: !!liveRun, agents: ledgers.agents, bgList: ledgers.bgList }));
      }
    }
    if (nextOff < fileSize && hasPendingTools(conv.blocks)) {
      const lookahead = await readSessionForward(file, { after: nextOff, limit: 16, excludeFrom });
      const extraRes = collectToolResults(lookahead.items);
      if (Object.keys(extraRes).length) {
        applyExtraToolResultsInPlace(conv.blocks, extraRes, mod, { live: !!liveRun, agents: ledgers.agents, bgList: ledgers.bgList });
      }
    }
    const sliceStart = Math.max(0, cur.blockIndex - budget);
    blocks = conv.blocks.slice(sliceStart, cur.blockIndex);
    cursorOut = `${cur.byteOffset}:${sliceStart}`;
    hasMore = sliceStart > 0 || cur.byteOffset > 0;
    toolResults = conv.orphanToolResults || {};
  } else {
    const beforeOff = cur ? cur.byteOffset : null;
    const page = await readSessionPage(file, { before: beforeOff, limit: itemLimit, excludeFrom, includeTailMeta: isLatest });
    fileSize = page.size;
    if (isLatest) {
      pageTailMeta = {
        contextTokens: page.contextTokens,
        contextDone: !!page.contextDone,
        turnStats: page.turnStats || { durationMs: 0, outputTokens: 0 },
        turnStatsDone: !!page.turnStatsDone,
        tailExhausted: !!page.tailExhausted,
      };
    }

    const items = page.items.slice();
    if (isLatest) {
      const inc = incompleteItem(id, { atEnd: true, live: !!liveRun });
      if (inc) items.push(inc);
    }

    const conv = withDeferredHighlight(() => mod.itemsToBlocks(items, { pageKey: "o" + page.cursor, mergeProse, cwd, live: !!liveRun, agents: ledgers.agents, bgList: ledgers.bgList }));
    // 跨页 tool_result 关联：本页存在尚未闭环的 tool_use 且后面还有内容时，向后窥探 1 小页就地回填（避免二次全量 itemsToBlocks）
    if (beforeOff != null && beforeOff < page.size && hasPendingTools(conv.blocks)) {
      const lookahead = await readSessionForward(file, { after: beforeOff, limit: 16, excludeFrom });
      const extraRes = collectToolResults(lookahead.items);
      if (Object.keys(extraRes).length) {
        applyExtraToolResultsInPlace(conv.blocks, extraRes, mod, { live: !!liveRun, agents: ledgers.agents, bgList: ledgers.bgList });
      }
    }

    const allBlocks = conv.blocks;
    toolResults = conv.orphanToolResults || {};
    if (allBlocks.length > budget) {
      const sliceStart = allBlocks.length - budget;
      blocks = allBlocks.slice(sliceStart);
      cursorOut = `${page.cursor}:${sliceStart}`;
      hasMore = true;
    } else {
      blocks = allBlocks;
      cursorOut = `${page.cursor}:0`;
      hasMore = page.cursor > 0;
    }
  }

  // 先切片再高亮：仅对最终返回页内的历史代码块执行 hljs，避免在被裁掉的 200KB 块上浪费 CPU 与污染 HL_CACHE
  highlightCodeBlocksInPlace(blocks);

  // 若最新页对应会话正在运行，直接经同一套 ui-blocks 管道重放当前活轮次，彻底消除 excludeFrom 漏活轮次
  if (isLatest && liveRun && snapLog && snapLog.length) {
    const st = mod.createLiveTurnState(liveRun.id, id, epoch, { mergeProse, compactToolPatches: true, cwd });
    let doc = { schemaEpoch: epoch, blocks: [] };
    for (let i = 0; i < snapLog.length; i++) {
      const patches = mod.reduceLiveEvent(st, snapLog[i]);
      for (const p of patches) doc = mod.applyNativePatch(doc, p);
    }
    if (doc.blocks.length) blocks = blocks.concat(doc.blocks);
  }

  await enrichImageBlocks(blocks);

  let latestMeta = {};
  if (isLatest) {
    const needCtxFromTail = liveCtx === undefined && !(pageTailMeta?.contextDone || pageTailMeta?.tailExhausted);
    const needStatsFromTail = !(pageTailMeta?.turnStatsDone || pageTailMeta?.tailExhausted);
    const fallbackTail = (needCtxFromTail || needStatsFromTail)
      ? await latestTailMeta(file, { needContext: needCtxFromTail, needTurnStats: needStatsFromTail })
      : null;
    const resolvedCtx = liveCtx !== undefined
      ? (liveCtx === null ? undefined : liveCtx)
      : (needCtxFromTail ? fallbackTail.contextTokens : pageTailMeta?.contextTokens);
    if (typeof resolvedCtx === "number" && Number.isFinite(resolvedCtx) && resolvedCtx >= 0) {
      contextTokens = resolvedCtx;
    }
    const turnStats = needStatsFromTail
      ? fallbackTail.turnStats
      : (pageTailMeta?.turnStats || { durationMs: 0, outputTokens: 0 });
    const ctxMeta = sessionContextMeta(id, snapLog);
    latestMeta = {
      contextWindow: ctxMeta.contextWindow,
      compactLine: ctxMeta.compactLine,
      lastRunDurationMs: turnStats.durationMs,
      lastRunOutputTokens: turnStats.outputTokens,
      tasks: tasksOf(id),
    };
  }

  return {
    id,
    title,
    cwd,
    schemaEpoch: epoch,
    blocks,
    cursor: cursorOut,
    hasMore,
    size: fileSize,
    liveRunId: liveRun ? liveRun.id : null,
    toolResults,
    ...(isLatest && typeof contextTokens === "number" && Number.isFinite(contextTokens) && contextTokens >= 0 ? { contextTokens } : {}),
    ...latestMeta,
  };
}

// ── 5. 旁路 /api/native/events（bus 完整重放链 + LRU 活轮次翻译器 + 16ms 前沿/尾沿节流） ──
const MAX_LIVE_RUNS = 32;
const MAX_LIVE_BYTES = 16 << 20;
const MAX_SINGLE_RUN_BYTES = 8 << 20;
const MAX_REPLAY_LIVE_EVENTS = 8192;
const STREAM_FLUSH_MS = 16;
const STREAM_LEADING_GRACE_MS = 2;
const SESSION_SNAP_MAX = 128;
const SESSION_SNAP_MAX_BYTES = 16 << 20;
const sessionSnapLru = new Map();
let sessionSnapBytes = 0;

/** 边深拷贝边计费，超限立刻中止返回 null，避免先整份深拷贝再因超预算丢弃（B5-04） */
function cloneLogEntriesBounded(log, maxBytes = SESSION_SNAP_MAX_BYTES) {
  if (!Array.isArray(log) || !log.length) return { logSnap: [], bytes: 64 };
  const out = [];
  let bytes = 64 + log.length * 48;
  if (bytes > maxBytes) return null;
  for (let i = 0; i < log.length; i++) {
    const e = log[i];
    if (!e || typeof e !== "object") {
      bytes += 16;
      if (bytes > maxBytes) return null;
      out.push(e);
      continue;
    }
    let json = "";
    try { json = JSON.stringify(e); } catch { return null; }
    bytes += json.length * 2;
    if (bytes > maxBytes) return null;
    out.push(JSON.parse(json));
  }
  return { logSnap: out, bytes };
}

function putSessionSnap(liveRunId, busBoot, busSeq, logSnap, sessionId, preBytes) {
  if (!liveRunId || !Array.isArray(logSnap)) return;
  const bytes = typeof preBytes === "number" ? preBytes : (64 + logSnap.length * 64);
  if (bytes > SESSION_SNAP_MAX_BYTES) return;
  const key = `${liveRunId}:${busBoot}.${busSeq}`;
  const existing = sessionSnapLru.get(key);
  if (existing) {
    sessionSnapBytes = Math.max(0, sessionSnapBytes - (existing.bytes || 0));
    sessionSnapLru.delete(key);
  }
  while ((sessionSnapLru.size >= SESSION_SNAP_MAX || sessionSnapBytes + bytes > SESSION_SNAP_MAX_BYTES) && sessionSnapLru.size > 0) {
    const oldestKey = sessionSnapLru.keys().next().value;
    const old = sessionSnapLru.get(oldestKey);
    sessionSnapLru.delete(oldestKey);
    sessionSnapBytes = Math.max(0, sessionSnapBytes - (old?.bytes || 0));
  }
  sessionSnapLru.set(key, { liveRunId, busBoot, busSeq, logSnap, sessionId: sessionId || "", bytes });
  sessionSnapBytes += bytes;
}

function takeSessionSnap(skipRunId, lastId) {
  if (!skipRunId || !lastId) return null;
  const key = `${skipRunId}:${lastId}`;
  const hit = sessionSnapLru.get(key);
  if (!hit) return null;
  sessionSnapLru.delete(key);
  sessionSnapLru.set(key, hit);
  return hit;
}

const PASSTHROUGH_TYPES = new Set([
  "state", "session_created", "session_gone", "session_meta", "sessions_changed",
  "session_msg_deleted", "session_msg_restored", "bookmarks_changed",
  "session_model", "perm_mode", "tasks", "run_start", "run_end",
  "usage", "compacted", "compacting",
  "ag", "sub_done", "sub_progress", "sub_text", "sub_resume", "bg_done",
  "quota", "billing", "run_tokens",
  "sched", "sched_note", "caps_updated",
]);
const GATED_LIVE_TYPES = new Set(["session_created", "ag", "sub_done", "bg_done", "sub_progress", "sub_text", "sub_resume"]);
const BLOCK_BASELINE_TYPES = new Set([
  "delta", "text_delta", "thinking_delta", "thinking", "assistant_text",
  "tool_use", "tool_update", "tool_result", "perm_request", "perm_resolved",
  "inject", "discard_partial", "run_end", "error", "note", "hook_ctx",
  "compacting", "compacted", "run_idle", "run_busy",
]);

function trimLiveMap(ctx) {
  while ((ctx.liveRuns.size > MAX_LIVE_RUNS || ctx.liveBytes > MAX_LIVE_BYTES) && ctx.liveRuns.size > 1) {
    const oldestKey = ctx.liveRuns.keys().next().value;
    const old = ctx.liveRuns.get(oldestKey);
    ctx.liveRuns.delete(oldestKey);
    ctx.liveBytes = Math.max(0, ctx.liveBytes - (old?.bytes || 0));
  }
}

function getOrCreateRunState(ctx, mod, epoch, runId, sessionId, cwd = "") {
  let entry = ctx.liveRuns.get(runId);
  if (entry) {
    ctx.liveRuns.delete(runId);
    ctx.liveRuns.set(runId, entry);
    return entry;
  }
  entry = { state: mod.createLiveTurnState(runId, sessionId, epoch, { mergeProse: true, compactToolPatches: true, cwd }), bytes: 256 };
  ctx.liveRuns.set(runId, entry);
  ctx.liveBytes += entry.bytes;
  trimLiveMap(ctx);
  return entry;
}

function approxPayloadBytes(v, depth = 0, state = { nodes: 0 }) {
  if (v == null) return 8;
  if (typeof v === "string") return v.length * 2;
  if (typeof v !== "object") return 16;
  if (depth > 3 || state.nodes >= 64) return 64;
  state.nodes++;
  let n = 32;
  if (Array.isArray(v)) {
    for (let i = 0; i < v.length && state.nodes < 64; i++) n += approxPayloadBytes(v[i], depth + 1, state);
    return n;
  }
  for (const k of Object.keys(v)) {
    if (state.nodes >= 64) break;
    n += k.length * 2 + approxPayloadBytes(v[k], depth + 1, state);
  }
  return n;
}

function approxEventBytes(ev) {
  if (!ev || typeof ev !== "object") return 128;
  let bytes = 128;
  if (typeof ev.text === "string") bytes += ev.text.length * 2;
  if (typeof ev.output === "string") bytes += ev.output.length * 2;
  if (typeof ev.delta === "string") bytes += ev.delta.length * 2;
  if (typeof ev.summary === "string") bytes += ev.summary.length * 2;
  if (typeof ev.error === "string") bytes += ev.error.length * 2;
  if (typeof ev.detail === "string") bytes += ev.detail.length * 2;
  if (ev.input && typeof ev.input === "object") bytes += approxPayloadBytes(ev.input);
  return bytes;
}

function translateBusEvent(ctx, mod, ev, epoch = schemaEpoch) {
  if (!ev || typeof ev !== "object") return [];
  const out = [];

  if (ev.type === "session_gone" && ev.id) {
    for (const [rid, entry] of ctx.liveRuns) {
      if (entry.state.sessionId === ev.id) {
        ctx.liveBytes = Math.max(0, ctx.liveBytes - entry.bytes);
        ctx.liveRuns.delete(rid);
      }
    }
    out.push(ev);
    return out;
  }

  // #17: ACP 回落新建会话导致同轮 runId 从旧会话 A 换号到新会话 B，必须先于 focus 过滤更新 ctx.focus 与 liveRuns
  if (ev.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom) {
    const entry = ctx.liveRuns.get(ev.runId);
    if (entry) entry.state.sessionId = ev.sessionId;
    if (!ctx.focus || ctx.focus === ev.switchedFrom || ctx.focus === ev.sessionId) {
      if (ctx.focus === ev.switchedFrom) ctx.focus = ev.sessionId;
      if (ctx.pendingFocus === ev.switchedFrom) ctx.pendingFocus = ev.sessionId;
      out.push({
        type: "session_switched",
        runId: ev.runId,
        fromSessionId: ev.switchedFrom,
        sessionId: ev.sessionId,
      });
    }
    return out;
  }

  // 分离焦点外透传与块翻译：非焦点会话只透传全局状态通知，绝不进入 reduceLiveEvent 或污染 liveRuns（B5-07）
  if (ctx.focus && ev.sessionId && ev.sessionId !== ctx.focus) {
    if (PASSTHROUGH_TYPES.has(ev.type)) out.push(ev);
    return out;
  }

  if (ev.runId && (!GATED_LIVE_TYPES.has(ev.type) || ctx.liveRuns.has(ev.runId))) {
    const runCwd = ev.cwd || (ev.sessionId ? runOfSession(ev.sessionId)?.cwd : "") || "";
    const entry = getOrCreateRunState(ctx, mod, epoch, ev.runId, ev.sessionId || "", runCwd);
    const beforeLen = entry.state.segText ? entry.state.segText.length : 0;
    const patches = mod.reduceLiveEvent(entry.state, ev);
    const afterLen = entry.state.segText ? entry.state.segText.length : 0;
    let deltaBytes = Math.max(0, afterLen - beforeLen) * 2;
    if (ev.type === "thinking_delta" || ev.type === "thinking") {
      deltaBytes += (typeof ev.text === "string" ? ev.text.length * 2 : 0) + 128;
    } else if (ev.type === "tool_use" || ev.type === "tool_update" || ev.type === "tool_result") {
      deltaBytes += 512 + (ev.input && typeof ev.input === "object" ? approxPayloadBytes(ev.input) : 0)
        + (typeof ev.output === "string" ? Math.min(ev.output.length * 2, 4096) : 0);
    } else if (ev.type === "note" || ev.type === "error" || ev.type === "perm_request" || ev.type === "ag") {
      deltaBytes += Math.min(approxEventBytes(ev), MAX_SINGLE_RUN_BYTES + 1);
    }
    entry.bytes += deltaBytes;
    ctx.liveBytes += deltaBytes;
    trimLiveMap(ctx);
    // 单轮或单连接超硬预算：清掉膨胀状态并请求客户端重取一致快照，绝不继续静默增长（B5-04）
    if (entry.bytes > MAX_SINGLE_RUN_BYTES || ctx.liveBytes > MAX_LIVE_BYTES) {
      ctx.liveRuns.clear();
      ctx.liveBytes = 0;
      ctx.budgetExceeded = true;
      return out;
    }
    for (const p of patches) out.push(p);
    if (ev.type === "run_end") {
      ctx.liveBytes = Math.max(0, ctx.liveBytes - entry.bytes);
      ctx.liveRuns.delete(ev.runId);
    }
  }

  if (PASSTHROUGH_TYPES.has(ev.type)) {
    out.push(ev);
  }
  return out;
}

function writeSseEv(res, ev, seq) {
  const idPart = seq != null ? `id: ${BOOT}.${seq}\n` : "";
  writeNativeClient(res, `${idPart}data: ${JSON.stringify(ev)}\n\n`);
}

/** 同一 bus 事件的多帧只在尾帧提交 id: BOOT.seq，防止中段断线越过同组余帧（B5-05） */
function writeSseBatch(res, list, seq) {
  for (let i = 0; i < list.length; i++) {
    writeSseEv(res, list[i], i === list.length - 1 ? seq : null);
  }
}

export async function routeNative(req, res, u, p) {
  if (!p.startsWith("/api/native/")) return NEXT;

  // 原生会话块分页：GET /api/native/session/:id
  if (req.method === "GET" && p.startsWith("/api/native/session/")) {
    let sid;
    try { sid = decodeURIComponent(p.slice("/api/native/session/".length)); }
    catch { return sendJson(res, 400, { error: "bad path" }); }
    if (!/^[A-Za-z0-9_-]{1,80}$/.test(sid || "")) return sendJson(res, 400, { error: "bad session id" });

    const beforeTrimmed = (u.searchParams.get("before") || "").trim();
    const needLiveSnap = !beforeTrimmed;
    flushAllPending();
    const busBoot = BOOT;
    const busSeq = currentSeq();
    const found = findSessionFile(sid);
    const live = runOfSession(sid);
    const liveRunId = live ? live.id : null;
    const liveSessionId = live ? (live.sessionId || sid) : sid;
    const clonedLive = (live && needLiveSnap) ? cloneLogEntriesBounded(live.log) : null;
    const liveLogSnap = clonedLive ? clonedLive.logSnap : null;
    if (liveRunId && needLiveSnap && clonedLive) putSessionSnap(liveRunId, busBoot, busSeq, liveLogSnap, liveSessionId, clonedLive.bytes);

    if (!found) {
      if (live && !live.ended) {
        maybeHotReload();
        const { mod, epoch } = captureUiBlocks();
        const liveCwd = live.cwd || CFG.workspace;
        const st = mod.createLiveTurnState(live.id, sid, epoch, { mergeProse: true, compactToolPatches: true, cwd: liveCwd });
        let doc = { schemaEpoch: epoch, blocks: [] };
        for (const ev of liveLogSnap || []) {
          for (const patch of mod.reduceLiveEvent(st, ev)) doc = mod.applyNativePatch(doc, patch);
        }
        await enrichImageBlocks(doc.blocks);
        const liveCtx = extractLiveContextTokens(liveLogSnap);
        const ctxMeta = sessionContextMeta(sid, liveLogSnap);
        let liveOutTok = 0;
        for (let i = (liveLogSnap?.length || 0) - 1; i >= 0; i--) {
          const le = liveLogSnap[i];
          if (le && le.type === "run_tokens" && Number(le.out) > 0) { liveOutTok = Number(le.out); break; }
          if (le && le.type === "usage" && Number(le.outputTokens) > 0) { liveOutTok = Number(le.outputTokens); break; }
        }
        const fallbackTitle = String(live.text || "").replace(/\s+/g, " ").trim().slice(0, 90) || "(无标题)";
        return sendJson(res, 200, {
          id: sid,
          title: NAMES[sid] || fallbackTitle,
          cwd: liveCwd,
          schemaEpoch: epoch,
          blocks: doc.blocks,
          cursor: "0:0",
          hasMore: false,
          size: 0,
          liveRunId: live.id,
          toolResults: {},
          busBoot,
          busSeq,
          ...(typeof liveCtx === "number" && Number.isFinite(liveCtx) && liveCtx >= 0 ? { contextTokens: liveCtx } : {}),
          contextWindow: ctxMeta.contextWindow,
          compactLine: ctxMeta.compactLine,
          lastRunDurationMs: 0,
          lastRunOutputTokens: liveOutTok,
          tasks: tasksOf(sid),
        });
      }
      return sendJson(res, 404, { error: "not found", trashed: inTrash(sid) });
    }

    const meta = peekSession(found.file);
    const title = NAMES[sid] || meta.title || "(无标题)";
    const before = u.searchParams.has("before") ? u.searchParams.get("before") : null;
    const after = u.searchParams.has("after") ? u.searchParams.get("after") : null;
    const anchor = u.searchParams.has("anchor") ? String(u.searchParams.get("anchor") || "").trim() : "";
    const anchorOff = u.searchParams.has("off") ? Number(u.searchParams.get("off")) : NaN;
    const limit = Number(u.searchParams.get("limit")) || 120;
    const excludeFrom = Number(u.searchParams.get("exclude")) || (live ? live.startedAt : 0);

    const buildForwardPayload = async (startByte, isAnchored) => {
      maybeHotReload();
      const { mod, epoch } = captureUiBlocks();
      const budget = Math.max(20, Math.min(400, Math.floor(limit || 120)));
      const itemLimit = Math.max(12, Math.min(40, Math.ceil(budget / 3)));
      const sessCwd = meta.cwd || CFG.workspace;
      const fwdPage = await readSessionForward(found.file, { after: startByte, limit: itemLimit, excludeFrom });
      const anchorLedgers = loadSessionLedgers(sid);
      const conv = mod.itemsToBlocks(fwdPage.items || [], { pageKey: "o" + fwdPage.from, mergeProse: true, cwd: sessCwd, live: !!live, agents: anchorLedgers.agents, bgList: anchorLedgers.bgList });
      let blocks = conv.blocks;
      const hasMoreNewer = fwdPage.next < fwdPage.size;
      const snapLog = Array.isArray(liveLogSnap) ? liveLogSnap : (live && Array.isArray(live.log) ? live.log : null);
      if (!hasMoreNewer && live && snapLog && snapLog.length) {
        const st = mod.createLiveTurnState(live.id, sid, epoch, { mergeProse: true, compactToolPatches: true, cwd: sessCwd });
        let doc = { schemaEpoch: epoch, blocks: [] };
        for (const lev of snapLog) {
          for (const p of mod.reduceLiveEvent(st, lev)) doc = mod.applyNativePatch(doc, p);
        }
        if (doc.blocks.length) blocks = blocks.concat(doc.blocks);
      }
      await enrichImageBlocks(blocks);
      const liveCtx = (live && snapLog && snapLog.length) ? extractLiveContextTokens(snapLog) : undefined;
      const tailMeta = await latestTailMeta(found.file, {
        needContext: liveCtx === undefined,
        needTurnStats: true,
      });
      const anchorCtx = liveCtx !== undefined ? liveCtx : tailMeta.contextTokens;
      const ctxMeta = sessionContextMeta(sid, snapLog);
      const turnStats = tailMeta.turnStats;
      return {
        id: sid,
        title,
        cwd: sessCwd,
        schemaEpoch: epoch,
        blocks,
        cursor: `${fwdPage.from}:0`,
        hasMore: fwdPage.from > 0,
        nextCursor: hasMoreNewer ? `${fwdPage.next}:0` : "",
        hasMoreNewer,
        anchored: isAnchored,
        size: fwdPage.size,
        liveRunId: live ? live.id : null,
        toolResults: conv.orphanToolResults || {},
        busBoot,
        busSeq,
        ...(typeof anchorCtx === "number" && Number.isFinite(anchorCtx) && anchorCtx >= 0 ? { contextTokens: anchorCtx } : {}),
        contextWindow: ctxMeta.contextWindow,
        compactLine: ctxMeta.compactLine,
        lastRunDurationMs: turnStats.durationMs,
        lastRunOutputTokens: turnStats.outputTokens,
        tasks: tasksOf(sid),
      };
    };

    if (anchor) {
      let fwd = -1;
      if (anchor === "start") {
        fwd = 0;
      } else {
        const ok = Number.isFinite(anchorOff) && anchorOff >= 0;
        fwd = ok && await lineHas(found.file, anchorOff, anchor)
          ? anchorOff
          : (ok && anchorOff > 0 ? await findLineOffset(found.file, anchor, anchorOff) : -1);
        if (fwd < 0) fwd = await findLineOffset(found.file, anchor);
      }
      if (fwd >= 0) {
        return sendJson(res, 200, await buildForwardPayload(fwd, true));
      }
    }

    if (after !== null && after !== undefined && String(after).trim() !== "") {
      const parsedAfter = Number(String(after).split(":")[0]);
      if (Number.isFinite(parsedAfter) && parsedAfter >= 0) {
        return sendJson(res, 200, await buildForwardPayload(Math.floor(parsedAfter), false));
      }
    }

    const payload = await buildNativeSessionPage(found.file, {
      id: sid,
      title,
      cwd: meta.cwd || CFG.workspace,
      before,
      blockBudget: limit,
      excludeFrom,
      liveRun: live,
      mergeProse: true,
      liveLogSnapshot: liveLogSnap,
    });
    return sendJson(res, 200, { ...payload, busBoot, busSeq });
  }

  // 原生增量事件流：GET /api/native/events
  if (req.method === "GET" && p === "/api/native/events") {
    maybeHotReload();
    const { mod, epoch } = captureUiBlocks();
    res.writeHead(200, {
      "content-type": "text/event-stream; charset=utf-8",
      "cache-control": "no-cache, no-transform",
      connection: "keep-alive",
      "x-accel-buffering": "no",
    });
    res.socket?.setNoDelay?.(true);

    const lastId = String(req.headers["last-event-id"] || u.searchParams.get("since") || "");
    const focus = String(u.searchParams.get("focus") || "");
    const skipRunId = String(u.searchParams.get("skipRunId") || "");
    let replay = getBusReplay(lastId);
    const cid = registerNativeClient(res);

    const ctx = {
      res,
      cid,
      focus,
      pendingFocus: focus,
      liveRuns: new Map(),
      liveBytes: 0,
      pendDelta: null,
      pendTimer: null,
      lastDeltaFlushAt: 0,
      budgetExceeded: false,
      closed: false,
      replaying: true,
      resetDuringReplayEpoch: 0,
      replayLiveBuffer: [],
      replayLiveBytes: 0,
    };

    let offPub = () => {};
    const cleanup = () => {
      if (ctx.closed) return;
      ctx.closed = true;
      ctx.replaying = false;
      ctx.replayLiveBuffer = [];
      ctx.replayLiveBytes = 0;
      if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
      ctx.pendDelta = null;
      offPub();
      nativeStreams.delete(ctx);
      ctx.liveRuns.clear();
      ctx.liveBytes = 0;
      unregisterNativeClient(res);
    };
    const abortForBudget = () => {
      cleanup();
      try { res.end(); } catch { /* 忽略关闭异常 */ }
    };

    const flushPending = () => {
      if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
      const pEv = ctx.pendDelta;
      ctx.pendDelta = null;
      if (!pEv || ctx.closed) return;
      const snap = captureUiBlocks();
      const translated = translateBusEvent(ctx, snap.mod, pEv.ev, snap.epoch);
      if (ctx.budgetExceeded) { abortForBudget(); return; }
      if (translated.length > 0) {
        ctx.lastDeltaFlushAt = Date.now();
        writeSseBatch(res, translated, pEv.seq);
      }
    };

    const enqueueLive = (ev, seq) => {
      if (ctx.closed || res.destroyed || res.writableEnded) return;
      if (ctx.replaying) {
        if (ev?.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom) {
          if (ctx.pendingFocus && ctx.pendingFocus === ev.switchedFrom) {
            ctx.pendingFocus = ev.sessionId;
          }
        } else if (ctx.pendingFocus && ev?.sessionId && ev.sessionId !== ctx.pendingFocus && !PASSTHROUGH_TYPES.has(ev.type)) {
          return;
        }
        const est = approxEventBytes(ev);
        ctx.replayLiveBytes += est;
        if (ctx.replayLiveBuffer.length >= MAX_REPLAY_LIVE_EVENTS || ctx.replayLiveBytes > MAX_LIVE_BYTES) {
          ctx.budgetExceeded = true;
          abortForBudget();
          return;
        }
        ctx.replayLiveBuffer.push({ ev, seq });
        return;
      }
      if (ev && (ev.type === "delta" || ev.type === "text_delta" || ev.type === "thinking_delta") && ev.runId) {
        if (ctx.focus && ev.sessionId && ev.sessionId !== ctx.focus) return;
        const now = Date.now();
        const sinceFlush = now - ctx.lastDeltaFlushAt;
        if (!ctx.pendDelta && (sinceFlush >= STREAM_FLUSH_MS - STREAM_LEADING_GRACE_MS || sinceFlush < 0)) {
          const snap = captureUiBlocks();
          const translated = translateBusEvent(ctx, snap.mod, ev, snap.epoch);
          if (ctx.budgetExceeded) { abortForBudget(); return; }
          if (translated.length > 0) {
            ctx.lastDeltaFlushAt = now;
            writeSseBatch(res, translated, seq);
          }
          return;
        }
        if (ctx.pendDelta && ctx.pendDelta.ev.type === ev.type && ctx.pendDelta.ev.runId === ev.runId) {
          const nextText = (ctx.pendDelta.ev.text || "") + (ev.text || "");
          ctx.pendDelta.ev = {
            ...ctx.pendDelta.ev,
            ...(ev.sessionId && !ctx.pendDelta.ev.sessionId ? { sessionId: ev.sessionId } : {}),
            text: nextText,
          };
          ctx.pendDelta.seq = seq;
          if (nextText.length * 2 > MAX_SINGLE_RUN_BYTES) { flushPending(); return; }
        } else {
          flushPending();
          if (ctx.closed) return;
          ctx.pendDelta = { ev: { ...ev }, seq };
          if ((ev.text || "").length * 2 > MAX_SINGLE_RUN_BYTES) { flushPending(); return; }
        }
        if (!ctx.pendTimer) {
          const elapsed = Date.now() - ctx.lastDeltaFlushAt;
          const delay = elapsed < 0 ? 1 : Math.max(1, Math.min(STREAM_FLUSH_MS, STREAM_FLUSH_MS - elapsed));
          ctx.pendTimer = setTimeout(flushPending, delay);
          ctx.pendTimer.unref?.();
        }
        return;
      }
      flushPending();
      if (ctx.closed) return;
      const snap = captureUiBlocks();
      const translated = translateBusEvent(ctx, snap.mod, ev, snap.epoch);
      if (ctx.budgetExceeded) { abortForBudget(); return; }
      writeSseBatch(res, translated, seq);
    };

    offPub = onPublish(enqueueLive);
    nativeStreams.add(ctx);
    const onOnce = (t, evName, fn) => (typeof t?.once === "function" ? t.once(evName, fn) : typeof t?.on === "function" ? t.on(evName, fn) : null);
    onOnce(req, "close", cleanup);
    onOnce(res, "close", cleanup);
    onOnce(res, "error", cleanup);

    // 2a) 续传前先核验译码基线：若缺少必需的 run 状态（快照淘汰或中途直连续传），退回完整重放防止覆盖前半段正文（B5-06）
    let effectiveResume = !!replay.resume;
    if (effectiveResume) {
      const focusLive = focus ? runOfSession(focus) : null;
      const snapRunId = skipRunId || (focusLive && !focusLive.ended ? focusLive.id : "");
      const snap = snapRunId ? takeSessionSnap(snapRunId, lastId) : null;
      if (snap && Array.isArray(snap.logSnap) && snap.logSnap.length) {
        const warmSid = snap.sessionId || focus || "";
        for (const rawEv of snap.logSnap) {
          if (!rawEv || typeof rawEv !== "object") continue;
          const ev = (!rawEv.runId || (!rawEv.sessionId && warmSid))
            ? { ...rawEv, runId: rawEv.runId || snapRunId, sessionId: rawEv.sessionId || warmSid }
            : rawEv;
          translateBusEvent(ctx, mod, ev, epoch);
          if (ctx.budgetExceeded) break;
        }
      }
      if (ctx.budgetExceeded) {
        effectiveResume = false;
      }
      const hasBaseline = new Set(ctx.liveRuns.keys());
      for (const item of replay.catchupEvents || []) {
        if (!effectiveResume) break;
        const ev = item && item.ev;
        if (!ev || typeof ev !== "object") continue;
        if (focus && ev.sessionId && ev.sessionId !== focus) continue;
        if (!ev.runId) continue;
        if (ev.type === "run_start") { hasBaseline.add(ev.runId); continue; }
        if (BLOCK_BASELINE_TYPES.has(ev.type) && !hasBaseline.has(ev.runId)) {
          effectiveResume = false;
          break;
        }
      }
      if (effectiveResume) {
        for (const r of replay.runs || []) {
          if (!r || r.ended || !Array.isArray(r.log) || r.log.length === 0) continue;
          if (focus && r.sessionId !== focus) continue;
          if (!hasBaseline.has(r.id)) {
            effectiveResume = false;
            break;
          }
        }
      }
      if (!effectiveResume) {
        ctx.liveRuns.clear();
        ctx.liveBytes = 0;
        ctx.budgetExceeded = false;
        replay = getBusReplay("");
      }
    }

    // 非续传时必须在首个 await writePaced 前同步定格各轮 run.log 快照，
    // 否则背压挂起期间 record() 就地拼接 tail.text 且同时入队 replayLiveBuffer，会导致重放与实时接力双写重字！
    const replayRunLogs = !effectiveResume
      ? replay.runs.slice().sort((a, b) => {
          const am = focus && a.sessionId === focus ? 0 : 1;
          const bm = focus && b.sessionId === focus ? 0 : 1;
          return am - bm || (a.startedAt || 0) - (b.startedAt || 0);
        }).map((run) => {
          if (!Array.isArray(run.log) || !run.log.length) return [];
          const n = run.log.length;
          const last = run.log[n - 1];
          return [...run.log.slice(0, n - 1), last && typeof last === "object" ? { ...last } : last];
        })
      : null;

    // 预扫重放集合中的 ACP 换号 init，避免慢重放背压期间紧随其后的新会话实时 delta 被 pendingFocus 误过滤
    if (ctx.pendingFocus) {
      const scanSwitch = (ev) => {
        if (ev?.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom && ctx.pendingFocus === ev.switchedFrom) {
          ctx.pendingFocus = ev.sessionId;
        }
      };
      if (effectiveResume) {
        for (const item of replay.catchupEvents || []) scanSwitch(item?.ev);
      } else {
        for (const items of replayRunLogs || []) for (const ev of items) scanSwitch(ev);
      }
    }

    // 原生重放进入背压节流模式：享有 REPLAY_MAX(64 MiB) 额度并逐帧 writePaced，避免 >8 MiB 大轮次撞 LIVE_MAX 陷入重连死循环（Bus-CE5）
    beginNativeReplay(res);
    const writeReplayLine = async (line) => {
      if (ctx.closed || res.destroyed || res.writableEnded) return false;
      const w = writePaced(res, line);
      if (w) await w;
      return !ctx.closed && !res.destroyed && !res.writableEnded;
    };
    const writeReplayEv = async (ev, seq) => {
      const idPart = seq != null ? `id: ${BOOT}.${seq}\n` : "";
      return writeReplayLine(`${idPart}data: ${JSON.stringify(ev)}\n\n`);
    };
    const writeReplayBatch = async (list, seq) => {
      for (let i = 0; i < list.length; i++) {
        if (!(await writeReplayEv(list[i], i === list.length - 1 ? seq : null))) return false;
      }
      return true;
    };

    try {
      // 1) hello
      if (!(await writeReplayLine("retry: 1500\n\n"))) return;
      if (!(await writeReplayEv({
        type: "hello",
        boot: replay.boot,
        cid,
        busSeq: replay.seq,
        schemaEpoch: epoch,
        resume: effectiveResume,
        ...replay.snapshot,
      }, null))) return;

      // 2b) 重放（续传走 BUS.ring，断久或缺少译码基线走 replayableRuns()，全部经同一套 ui-blocks.js 产出确定性 blockId）
      if (effectiveResume) {
        for (const item of replay.catchupEvents) {
          if (ctx.resetDuringReplayEpoch) break;
          const translated = translateBusEvent(ctx, mod, item.ev, epoch);
          if (ctx.budgetExceeded) { abortForBudget(); return; }
          if (!(await writeReplayBatch(translated, item.seq))) return;
        }
      } else {
        outerReplay:
        for (const items of replayRunLogs) {
          for (const ev of items) {
            if (ctx.resetDuringReplayEpoch) break outerReplay;
            const translated = translateBusEvent(ctx, mod, ev, epoch);
            if (ctx.budgetExceeded) { abortForBudget(); return; }
            if (!(await writeReplayBatch(translated, null))) return;
          }
        }
      }

      // 3) sync 尾帧；若重放期间发生热重载，在切入实时态前补发最新 reset_live，确保后续全部用新 schemaEpoch 建态
      if (!(await writeReplayEv({ type: "sync", schemaEpoch: epoch }, replay.seq))) return;
      while (ctx.resetDuringReplayEpoch) {
        const resetEp = ctx.resetDuringReplayEpoch;
        ctx.resetDuringReplayEpoch = 0;
        if (!(await writeReplayEv({ type: "reset_live", schemaEpoch: resetEp }, null))) return;
      }

      // 4) 按序译码重放期间缓存的实时事件并排空队列，切回实时直写
      ctx.replaying = false;
      const buffered = ctx.replayLiveBuffer;
      ctx.replayLiveBuffer = [];
      ctx.replayLiveBytes = 0;
      for (const item of buffered) {
        if (ctx.closed || res.destroyed || res.writableEnded) return;
        if (item.seq != null && item.seq <= replay.seq) continue;
        enqueueLive(item.ev, item.seq);
      }
      if (ctx.closed || res.destroyed || res.writableEnded) return;
      await finishNativeReplay(res);
    } catch {
      cleanup();
      try { res.destroy(); } catch {}
    }
    return;
  }

  return NEXT;
}

/** 测试辅助：替换高亮函数 / 观测 HL_CACHE / 复位缓存与热重载节流 */
export function _setHighlightCodeForTest(fn) {
  activeHighlightCode = typeof fn === "function" ? fn : highlightCode;
}
export function _getHlCacheKeysForTest() {
  return [...HL_CACHE.keys()];
}
export function _resetNativeForTest() {
  HL_CACHE.clear();
  hlCacheBytes = 0;
  activeHighlightCode = highlightCode;
  deferHighlightDepth = 0;
  sessionSnapLru.clear();
  sessionSnapBytes = 0;
  uiBlocksMod = null;
  loadedHotMtime = -1;
  lastHotCheckAt = 0;
  schemaEpoch = 1;
}
