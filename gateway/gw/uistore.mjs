// ── 界面定制的统一存储（0.4.20 起）：home/ccapp-ui.json ─────────────────────
// 用户自己摆的界面选择（顶栏按钮、侧栏常驻项……）放网关这边：换 WebView、清缓存都不丢。
// 前端本地留一份镜像（localStorage cc.ui）好让启动时直接摆好不闪，启动后再和这里对一次，以这里为准。
// 只收白名单里的键，值整个替换（不做深合并）；null 表示删掉这一项、回到默认。
import path from "node:path";
import { CFG, log } from "./config.mjs";
import { NEXT, readJsonObj, sendJson } from "./http.mjs";
import { readSmallFile } from "./saferead.mjs";
import { writeAtomic } from "./statefile.mjs";

const FILE = path.join(CFG.home, "ccapp-ui.json");
export const FREEZE_FILE = path.join(CFG.home, "ccapp-freeze-log.json");
export const UI_KEYS = ["topbar", "navPins", "accent", "msgActs", "extImg", "gcPaper"];
const MAX = 16 * 1024;
const FREEZE_MAX = 10;
const FREEZE_BYTES = 32 * 1024;
const FREEZE_WHYS = new Set(["auto", "manual", "cold_blank", "cold_blank_healed", "cold_blank_prompt"]);
const FREEZE_WHY_LABEL = {
  auto: "自动",
  manual: "手动",
  cold_blank: "冷启动空白自动恢复",
  cold_blank_healed: "冷启动空白本地自愈",
  cold_blank_prompt: "冷启动空白提示",
};
const DIAG_REASONS = new Set([
  "empty_dom", "stuck_loading", "chat_collapsed", "hist_collapsed",
  "invisible_layer", "scroll_oob", "no_visible_msg",
]);
const DIAG_INT_KEYS = [
  "vw", "vh", "chatH", "chatScrollH", "chatTop",
  "histH", "histScrollH", "liveScrollH", "msgCount", "visCount", "expectedMsgs", "bootMs",
];
const VIS_VALUES = new Set(["visible", "hidden", "collapse"]);
const ISO_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,6})?Z$/;
const UA_VER_RE = /^(?:Chrome|Chromium|EdgA|AppleWebKit)\/[0-9.]{1,24}$/;

function sanitizeFreezeDiag(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return undefined;
  const out = {};
  if (typeof raw.reason === "string" && DIAG_REASONS.has(raw.reason)) out.reason = raw.reason;
  const numVal = (v) => (typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" ? Number(v) : NaN);
  for (const k of DIAG_INT_KEYS) {
    const n = numVal(raw[k]);
    if (Number.isFinite(n)) out[k] = Math.round(n);
  }
  const dpr = numVal(raw.dpr);
  if (Number.isFinite(dpr) && dpr > 0 && dpr <= 16) out.dpr = Math.round(dpr * 10) / 10;
  for (const k of ["chatOp", "histOp"]) {
    const n = numVal(raw[k]);
    if (Number.isFinite(n) && n >= 0 && n <= 1) out[k] = Math.round(n * 100) / 100;
  }
  for (const k of ["chatVis", "histVis"]) {
    if (typeof raw[k] === "string" && VIS_VALUES.has(raw[k])) out[k] = raw[k];
  }
  if (typeof raw.uaVer === "string" && UA_VER_RE.test(raw.uaVer.trim())) out.uaVer = raw.uaVer.trim();
  // 布尔位只收真布尔：是否卡在加载占位、是否输入法聚焦（区分「软键盘挤压」与真塌陷）
  for (const k of ["hasLoading", "ime"]) if (typeof raw[k] === "boolean") out[k] = raw[k];
  return Object.keys(out).length ? out : undefined;
}

/** 严格白名单清洗单条脱困/空白自检记录：仅留时间戳、原因枚举、元素名触摸尾巴与纯数值几何诊断 */
export function sanitizeFreezeEntry(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const at = typeof raw.at === "string" && ISO_RE.test(raw.at.trim()) ? raw.at.trim() : new Date().toISOString();
  const why = typeof raw.why === "string" && FREEZE_WHYS.has(raw.why) ? raw.why : "unknown";
  // 去掉控制字符与换行：既防伪造日志行（v0514 审查低-8），也避免诊断包 JSON 带入异常控制符
  const touch = Array.isArray(raw.touch)
    ? raw.touch.slice(-40).map((x) => String(x).replace(/[\x00-\x1f\x7f]/g, " ").slice(0, 80))
    : [];
  const diag = sanitizeFreezeDiag(raw.diag);
  return diag ? { at, why, touch, diag } : { at, why, touch };
}

export function readFreezeLog() {
  try {
    const raw = readSmallFile(FREEZE_FILE, 64 << 10);
    if (raw == null) return [];
    const arr = JSON.parse(raw);
    if (!Array.isArray(arr)) return [];
    return arr.map(sanitizeFreezeEntry).filter(Boolean).slice(-FREEZE_MAX);
  } catch {
    return [];
  }
}

export function mergeFreezeLog(incoming) {
  const cur = readFreezeLog();
  const map = new Map();
  for (const e of cur) map.set(`${e.at}|${e.why}`, e);
  for (const raw of Array.isArray(incoming) ? incoming : []) {
    const e = sanitizeFreezeEntry(raw);
    if (!e) continue;
    const key = `${e.at}|${e.why}`;
    const prev = map.get(key);
    // 同时间戳同原因去重：保留含 diag 或触摸尾巴更完整的一份
    if (!prev || (!prev.diag && e.diag) || e.touch.length > prev.touch.length) map.set(key, e);
  }
  const merged = [...map.values()].sort((a, b) => (a.at < b.at ? -1 : a.at > b.at ? 1 : 0)).slice(-FREEZE_MAX);
  let text = JSON.stringify(merged, null, 2);
  while (text.length > FREEZE_BYTES && merged.length > 1) {
    merged.shift();
    text = JSON.stringify(merged, null, 2);
  }
  if (text.length <= FREEZE_BYTES) writeAtomic(FREEZE_FILE, text);
  return merged;
}

export function readUi() {
  try { const raw = readSmallFile(FILE, 64 << 10); if (raw != null) { const j = JSON.parse(raw); if (j && typeof j === "object" && !Array.isArray(j)) return j; } } catch {}
  return {};
}
export function patchUi(patch) {
  const cur = readUi();
  for (const [k, v] of Object.entries(patch || {})) {
    if (!UI_KEYS.includes(k)) continue;
    if (v === null) delete cur[k]; else cur[k] = v;
  }
  const s = JSON.stringify(cur);
  if (s.length > MAX) throw new Error("too large");
  if (!writeAtomic(FILE, s)) throw new Error("write failed");
  return cur;
}

// ── 路由：GET/POST /api/ui 界面定制；POST /api/freeze 滚动冻结脱困日志 ──
export async function routeUi(req, res, u, p) {
  if (req.method === "POST" && p === "/api/freeze") {
    const j = await readJsonObj(req, res);
    if (!j) return;
    // 批量同步（打包诊断前 / 启动补传 localStorage["cc.freezeLog"]）：只落盘去重，不在 gateway.log 重复刷屏
    if (Array.isArray(j.entries)) {
      const merged = mergeFreezeLog(j.entries.slice(-FREEZE_MAX));
      return sendJson(res, 200, { ok: true, count: merged.length });
    }
    const entry = sanitizeFreezeEntry(j);
    if (entry) mergeFreezeLog([entry]);
    const touch = entry ? entry.touch.join(" | ") : "";
    const whyLabel = FREEZE_WHY_LABEL[entry?.why] || "未知";
    const diagNote = entry?.diag?.reason ? `，原因：${entry.diag.reason}` : "";
    log(`滚动冻结脱困（${whyLabel}）${diagNote}${touch ? "，触摸：" + touch : ""}`);
    return sendJson(res, 200, { ok: true });
  }
  if (p !== "/api/ui") return NEXT;
  if (req.method === "GET") return sendJson(res, 200, readUi());
  if (req.method === "POST") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const keys = Object.keys(b).filter((k) => UI_KEYS.includes(k));
    // 一个认得的键都没有：不写盘、不记日志，原样回当前值（老前端推上来不认识的键时别空写一次盘）
    if (!keys.length) return sendJson(res, 200, readUi());
    try { const d = patchUi(b); log(`[ui] 改了 ${keys.join(", ")}`); return sendJson(res, 200, d); }
    catch (e) { return sendJson(res, 400, { error: e.message }); }
  }
  return NEXT;
}
