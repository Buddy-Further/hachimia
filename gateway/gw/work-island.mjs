// ── 内置工作岛（全厂商通用实时状态通道）─────────────────────────────────────
// 在网关进程里直接订阅事件总线，把 Antigravity 的实时工作状态经 /api/events?notify=1
// 推给 Android 宿主（WorkIsland.java），不占用聊天流带宽、不另起子进程。
//
// 约束：
//  · 默认关闭：SETTINGS.builtinWorkIsland 为 true 才订阅并推帧。
//  · 不另起进程：网关停，订阅和定时器一起释放；SIGTERM 时同步发一次 IDLE 让岛收起。
//  · 环境变量 CCAPP_WORK_ISLAND=0 可强制关闭。
import { SETTINGS } from "./settings-store.mjs";
import { runList } from "./runs.mjs";
import { getAcpIdleRuns } from "./acp-pool.mjs";
import { onPublish, publishNotify, registerNotifyHello } from "./bus.mjs";
import { LAST_LANG, log } from "./config.mjs";
import { NEXT, sendJson } from "./http.mjs";
import { createWorkIsland } from "./work-island-core.mjs";

let started = false;
let unsub = null;
let core = null;

function isBuiltin() {
  return process.env.CCAPP_BUILTIN_ISLAND === "1";
}

function builtinSend(action, title, text, since, state, extra, meta) {
  const frame = {
    action,
    title: title || "",
    text: text || "",
    since: since || 0,
    state: state || "",
    sessionId: (meta && meta.sessionId) || "",
  };
  if (extra && Number.isInteger(extra.todoTotal) && extra.todoTotal > 0) {
    frame.todoDone = extra.todoDone || 0;
    frame.todoTotal = extra.todoTotal;
  }
  publishNotify({ type: "work_island", frame });
}

registerNotifyHello(() => {
  if (!started || !core || !seam.builtin()) return null;
  const frame = core.snapshot ? core.snapshot() : null;
  return frame ? { workIsland: frame } : null;
});

const seam = {
  builtin: () => isBuiltin(),
  runs: () => [...runList(), ...getAcpIdleRuns()],
};
export const _islandForTest = {
  seam,
  state: () => ({ started, core, unsub }),
};

export function startWorkIsland() {
  if (started) return;
  if (!SETTINGS.builtinWorkIsland) return;
  if (process.env.CCAPP_WORK_ISLAND === "0") return;
  if (!seam.builtin()) return;
  started = true;
  core = createWorkIsland({
    send: builtinSend,
    sendSync: builtinSend,
    runs: () => seam.runs(),
    lang: () => LAST_LANG,
  });
  unsub = onPublish((ev) => {
    try { core.handleEvent(ev); } catch {}
  });
  const live = seam.runs().filter((r) => r && !r.ended && r.auto !== "idle");
  if (live.length) core.start(live[0]);
  else core.stop(false, true);
  log("[work-island] 内置工作岛已订阅网关事件");
}

export function stopWorkIsland(sync = false) {
  started = false;
  if (unsub) { try { unsub(); } catch {} unsub = null; }
  if (core) {
    try { core.stop(sync, true); } catch {}
    core = null;
  }
}

/** 网关 SIGTERM：同步发一次 IDLE，让岛收起，再退出。 */
export function stopWorkIslandSync() {
  stopWorkIsland(true);
}

/** 设置页查询状态 */
export function workIslandStatus() {
  const builtin = seam.builtin();
  const disabledByEnv = process.env.CCAPP_WORK_ISLAND === "0";
  return {
    supported: builtin && !disabledByEnv,
    builtin,
    wanted: SETTINGS.builtinWorkIsland === true,
    started,
    error: null,
  };
}

/** 设置页开关变化时调用 */
export function applyWorkIslandSetting() {
  if (SETTINGS.builtinWorkIsland) startWorkIsland();
  else stopWorkIsland();
}

export async function routeWorkIsland(req, res, u, p) {
  if (req.method === "GET" && p === "/api/work-island") {
    return sendJson(res, 200, workIslandStatus());
  }
  return NEXT;
}
