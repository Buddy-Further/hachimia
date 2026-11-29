import fs from "node:fs";
import path from "node:path";
import { CFG, LIVE } from "./config.mjs";
import { RUNS } from "./runs.mjs";
import { publish } from "./bus.mjs";

// 任务清单（TaskCreate / TaskUpdate）：存在 ~/.claude/tasks/<会话号>/<编号>.json
const TASKS_DIR = path.join(CFG.home, ".claude", "tasks");
export function tasksOf(sid) {
  // F-3：ACP 会话号不保证是 UUID（agy-sess-…/sess-… 均可），只按会话号形状放行（与 SID_RE 同口径，防目录穿越）
  if (!sid || !/^(?!\.{1,2}$)[A-Za-z0-9._-]{1,200}$/.test(sid)) return null;
  const d = path.join(TASKS_DIR, sid);
  let names; try { names = fs.readdirSync(d).filter((n) => /^\d+\.json$/.test(n)); } catch { return null; }
  const list = [];
  for (const n of names) {
    try {
      const t = JSON.parse(fs.readFileSync(path.join(d, n), "utf8"));
      if (!t || t.status === "deleted") continue;
      list.push({
        id: String(t.id || n.replace(".json", "")),
        subject: String(t.subject || "").slice(0, 200),
        status: t.status || "pending",
        active: t.activeForm ? String(t.activeForm).slice(0, 200) : "",
        blocked: Array.isArray(t.blockedBy) && t.blockedBy.length ? t.blockedBy.map(String) : undefined,
      });
    } catch {}
  }
  if (!list.length) return null;
  list.sort((x, y) => (Number(x.id) || 0) - (Number(y.id) || 0));
  return list.slice(0, 60);
}

const TASKS_SEEN = new Map();
export function forgetTasksSeen(sid) { if (sid) TASKS_SEEN.delete(sid); }
export function tasksCheck(sid) {
  if (!sid) return;
  const t = tasksOf(sid), j = JSON.stringify(t);
  if ((TASKS_SEEN.get(sid) ?? "null") === j) return;
  TASKS_SEEN.set(sid, j);
  if (TASKS_SEEN.size > 200) TASKS_SEEN.delete(TASKS_SEEN.keys().next().value);
  publish({ type: "tasks", sessionId: sid, tasks: t });
}

if (LIVE) setInterval(() => {
  for (const r of [...RUNS.values()]) tasksCheck(r.sessionId);
}, 4000).unref?.();
