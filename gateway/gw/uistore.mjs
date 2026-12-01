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
// reviewBar（0.2.4 改动审阅栏）、toolExtras（0.2.5 步骤行增强）、flow（0.2.6 统一步骤行）：前端早就在 uiSet，
// 这里漏收会被静默丢掉——重启回默认，且每次启动 uiSync 都把它们重推一遍、空写一次盘（0.2.6 审计第二节 #1）
export const UI_KEYS = ["topbar", "navPins", "accent", "msgActs", "extImg", "gcPaper", "reviewBar", "toolExtras", "flow"];
const MAX = 16 * 1024;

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
    // 去掉换行：不能借它在日志里伪造一行（v0514 审查低-8）
    const touch = Array.isArray(j.touch) ? j.touch.slice(-40).map((x) => String(x).replace(/[\x00-\x1f\x7f]/g, " ").slice(0, 80)).join(" | ") : "";
    log(`滚动冻结脱困（${j.why === "auto" ? "自动" : "手动"}）${touch ? "，触摸：" + touch : ""}`);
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
