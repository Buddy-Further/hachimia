// ─────────────────────────────────────────────────────────────────────
//  inlinemedia.mjs —— 音频 / 视频 / PDF 等多模态附件安全内联解析
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { log } from "./config.mjs";
import { pathBlocked, safeFilePath } from "./files.mjs";

export const MEDIA_MAX_FILES = 5;
export const MEDIA_MAX_BYTES = 15 * 1024 * 1024;

const MEDIA_EXT = /\.(?:pdf|mp3|wav|m4a|ogg|opus|flac|aac|amr|mp4|webm|mkv|mov|3gp)$/i;
const TOKEN_DELIM = /[\s"'<>`),;，。；]/;

/** 按 ComposerTextUtil.formatAtPath / 05-composer.js 口径先提取完整 @绝对路径词元，再校验扩展名，绝不截断多后缀文件名 */
export function extractAtPaths(msg) {
  const s = String(msg || "");
  const out = [];
  const n = s.length;
  for (let i = 0; i < n; i++) {
    if (s[i] !== "@") continue;
    if (s[i + 1] === '"') {
      let j = i + 2;
      let buf = "";
      let closed = false;
      while (j < n) {
        const ch = s[j];
        if (ch === "\r" || ch === "\n") break;
        if (ch === "\\") {
          if (j + 1 >= n) break;
          const nx = s[j + 1];
          if (nx === "\\" || nx === '"') buf += nx;
          else if (nx === "n") buf += "\n";
          else if (nx === "r") buf += "\r";
          else if (nx === "t") buf += "\t";
          else buf += "\\" + nx;
          j += 2;
          continue;
        }
        if (ch === '"') { closed = true; j++; break; }
        buf += ch;
        j++;
      }
      if (closed && buf.startsWith("/")) out.push(buf);
      i = j - 1;
    } else if (s[i + 1] === "/") {
      let j = i + 1;
      while (j < n && !TOKEN_DELIM.test(s[j])) j++;
      let tok = s.slice(i + 1, j);
      if (tok.endsWith(".")) {
        // 仅在末尾句号不是真实文件名时剥离句末标点（如 "看 @/a/b.pdf."），绝不把 .pdf.bak 截断成 .pdf
        let literalExists = false;
        try { literalExists = fs.existsSync(tok); } catch { /* 无法探测时按非存在处理 */ }
        if (!literalExists) tok = tok.replace(/\.+$/, "");
      }
      if (tok.startsWith("/")) out.push(tok);
      i = j - 1;
    }
  }
  return out;
}

function checkMedia(p) {
  if (!MEDIA_EXT.test(String(p || ""))) return null;
  const r = safeFilePath(p, { allowBrainRead: true });
  if (r.error || !r.file) return null;
  if (!MEDIA_EXT.test(r.file)) return null;
  if (!r.readonly && pathBlocked(r.file)) return null;
  return r;
}

/** 提取消息中引用的有效媒体文件路径（去重、真实路径校验，最多 MEDIA_MAX_FILES 个） */
export function mediaRefs(msg) {
  const out = [];
  for (const p of extractAtPaths(msg)) {
    const r = checkMedia(p);
    if (!r || out.includes(r.file)) continue;
    out.push(r.file);
    if (out.length >= MEDIA_MAX_FILES) break;
  }
  return out;
}

/** 根据文件魔数校验真实媒体类型，避免伪装扩展名被注入或被 Agent 拒收 */
export function sniffMedia(buf, extHint = "") {
  if (!Buffer.isBuffer(buf) || buf.length < 3) return null;
  if (buf.length >= 5 && buf.toString("latin1", 0, 5) === "%PDF-") {
    return { kind: "resource", mimeType: "application/pdf" };
  }
  if (buf.length >= 12 && buf.toString("latin1", 0, 4) === "RIFF" && buf.toString("latin1", 8, 12) === "WAVE") {
    return { kind: "audio", mimeType: "audio/wav" };
  }
  if (buf.length >= 4 && buf.toString("latin1", 0, 4) === "OggS") {
    return { kind: "audio", mimeType: "audio/ogg" };
  }
  if (buf.length >= 4 && buf.toString("latin1", 0, 4) === "fLaC") {
    return { kind: "audio", mimeType: "audio/flac" };
  }
  if (buf.toString("latin1", 0, 3) === "ID3") {
    return { kind: "audio", mimeType: "audio/mpeg" };
  }
  if (buf.length >= 5 && buf.toString("latin1", 0, 5) === "#!AMR") {
    return { kind: "audio", mimeType: "audio/amr" };
  }
  if (buf.length >= 12 && buf.toString("latin1", 4, 8) === "ftyp") {
    const brand = buf.toString("latin1", 8, 12);
    const ext = String(extHint || "").toLowerCase();
    if (/^M4[ABP] $/i.test(brand) || ext === ".m4a") return { kind: "audio", mimeType: "audio/mp4" };
    if (/^3g[p2]/i.test(brand)) return { kind: "resource", mimeType: "video/3gpp" };
    return { kind: "resource", mimeType: "video/mp4" };
  }
  if (buf.length >= 4 && buf[0] === 0x1a && buf[1] === 0x45 && buf[2] === 0xdf && buf[3] === 0xa3) {
    const head = buf.subarray(0, Math.min(buf.length, 64)).toString("latin1").toLowerCase();
    if (head.includes("webm") || String(extHint || "").toLowerCase() === ".webm") {
      return { kind: "resource", mimeType: "video/webm" };
    }
    return { kind: "resource", mimeType: "video/x-matroska" };
  }
  if (buf.length >= 4 && buf[0] === 0xff && (buf[1] & 0xe0) === 0xe0 && (buf[1] & 0x06) !== 0) {
    return { kind: "audio", mimeType: "audio/mpeg" };
  }
  if (buf.length >= 4 && buf[0] === 0xff && (buf[1] & 0xf6) === 0xf0) {
    return { kind: "audio", mimeType: "audio/aac" };
  }
  return null;
}

function safeReadMedia(f) {
  let fd = -1;
  try {
    const r = checkMedia(f);
    if (!r) return null;
    const c = fs.constants;
    fd = fs.openSync(r.file, c.O_RDONLY | c.O_NOFOLLOW | (c.O_NONBLOCK || 0));
    const st = fs.fstatSync(fd);
    if (!st.isFile() || st.dev !== r.dev || st.ino !== r.ino || st.size <= 0 || st.size > MEDIA_MAX_BYTES) {
      return null;
    }
    if (r.readonly && st.nlink !== 1) return null;
    const buf = Buffer.alloc(st.size);
    let off = 0;
    while (off < buf.length) {
      const n = fs.readSync(fd, buf, off, buf.length - off, off);
      if (!n) break;
      off += n;
    }
    if (off <= 0) return null;
    return { file: r.file, buf: buf.subarray(0, off) };
  } catch (e) {
    log(`[媒体随消息] 读取 ${path.basename(String(f || ""))} 失败: ${e?.message || e}`);
    return null;
  } finally {
    if (fd >= 0) {
      try { fs.closeSync(fd); } catch { /* 关闭文件描述符失败可忽略 */ }
    }
  }
}

function buildMediaEntry(f) {
  const res = safeReadMedia(f);
  if (!res) {
    log(`[媒体随消息] ${path.basename(f)} 跳过（空文件、超 ${Math.round(MEDIA_MAX_BYTES / (1024 * 1024))}MB 上限或无权限），保留 @路径`);
    return null;
  }
  const info = sniffMedia(res.buf, path.extname(res.file));
  if (!info) {
    log(`[媒体随消息] ${path.basename(res.file)} 魔数校验未通过，保留 @路径`);
    return null;
  }
  return {
    kind: info.kind,
    mimeType: info.mimeType,
    data: res.buf.toString("base64"),
    uri: pathToFileURL(res.file).href,
    file: res.file,
  };
}

/** 同步提取消息中的多媒体块（供 mid-turn inject 使用） */
export function inlineMediaSync(msg) {
  const out = [];
  for (const f of mediaRefs(msg)) {
    const item = buildMediaEntry(f);
    if (item) out.push(item);
  }
  return out;
}

/** 异步提取消息中的多媒体块（供新回合启动使用） */
export async function inlineMedia(msg) {
  return inlineMediaSync(msg);
}
