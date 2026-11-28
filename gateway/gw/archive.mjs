// 建档 · 网关这一侧：用户改章节题名、归入杂项、脉络弹层查询；自动起名（autotitle.mjs）也写进这里。
import { LAST_LANG, log, tz } from "./config.mjs";
import { NEXT, readBody, sendJson } from "./http.mjs";
import { NAMES } from "./sessions.mjs";
import { publish } from "./bus.mjs";
import { lineageParent, lineageRecord } from "./lineage.mjs";
import { archiveDb, saveArchive, miscOf } from "./archive-store.mjs";
import { SPEC_VERSION, archiveNo, chapterView, normStatus, pickChapter, validateTitle } from "./archive-core.mjs";

const SID = /^[0-9a-f-]{36}$/i;

/** 交一条档。by：auto / user / ai。返回 { ok, n, no, title } 或 { ok: false, errors } */
export async function fileChapter(sid, { title, same, status, chapter, misc, by = "user" } = {}) {
  const rec = await lineageRecord(sid);
  if (!rec) return { ok: false, errors: ["session not found"] };
  const v = validateTitle(title, LAST_LANG);
  const st = normStatus(status);
  if (st === undefined) v.errors.push(/^zh/i.test(LAST_LANG) ? "状态只能是：进行中 / 已完成 / 搁置" : "status must be one of: ongoing / done / paused");
  if (v.errors.length) return { ok: false, errors: v.errors };
  const db = archiveDb();
  // 改的是共享的内存档案：存不上要整条还原，不然列表/脉络显示没存上的题名
  const before = db.sessions[sid] ? structuredClone(db.sessions[sid]) : undefined;
  const undo = () => { if (before === undefined) delete db.sessions[sid]; else db.sessions[sid] = before; };
  const entry = db.sessions[sid] || (db.sessions[sid] = { title: null, chapters: {} });
  const pick = pickChapter(rec, entry, chapter);
  if (pick.error) { undo(); return { ok: false, errors: [pick.error] }; }
  const n = pick.n, old = entry.chapters[n];
  if (old?.locked && by !== "user") return undo(), { ok: false, errors: [/^zh/i.test(LAST_LANG) ? `第 ${n} 章的题名用户改过并锁定了，不用再建` : `chapter ${n} was titled by the user and is locked; nothing to do`] };
  // 自动起名（autotitle.mjs）是最弱的来源：已经有题名一律不盖（#124-2 并发提交复核）
  if (by === "auto" && old?.title) { undo(); return { ok: false, errors: ["chapter already titled"] }; }
  const hist = old?.hist || [];
  if (old?.title && old.title !== v.title) hist.push({ title: old.title, at: old.at || 0, by: old.by || null });
  entry.chapters[n] = { title: v.title, status: st || old?.status || null, same: !!same && n > 1, by, at: Date.now(), spec: SPEC_VERSION, locked: by === "user" || !!old?.locked, hist: hist.slice(-20) };
  entry.title = chapterView(rec, entry).sessionTitle;
  // 用户定过（归入或移出）的不动
  if (misc && entry.miscBy !== "user") { entry.misc = true; entry.miscBy = by; }
  if (!saveArchive()) return undo(), { ok: false, errors: [/^zh/i.test(LAST_LANG) ? "档案写不进去（存储满了或没权限），这次没存上，稍后再建" : "could not write the archive file (storage full or no permission); nothing was saved, try again later"] };
  log(`建档 ${archiveNo(sid, n)}「${v.title}」${same ? "（同上一章）" : ""}${by === "user" ? "（用户）" : ""}`);
  publish({ type: "archive", sessionId: sid, n, title: v.title, sessionTitle: NAMES[sid] || entry.title });
  return { ok: true, n, no: archiveNo(sid, n), title: v.title, sessionTitle: entry.title };
}

/** 归入 / 移出杂项（用户在菜单里点的）。会话不用建过档 */
export function setMisc(sid, on) {
  const db = archiveDb();
  const before = db.sessions[sid] ? structuredClone(db.sessions[sid]) : undefined;
  const entry = db.sessions[sid] || (db.sessions[sid] = { title: null, chapters: {} });
  entry.misc = !!on; entry.miscBy = "user";
  if (!saveArchive()) { if (before === undefined) delete db.sessions[sid]; else db.sessions[sid] = before; return { ok: false, error: tz("档案写不进去（存储满了或没权限），这次没存上") }; }
  publish({ type: "archive", sessionId: sid, misc: !!on });
  return { ok: true, misc: !!on };
}

/** 章节一览 + 来源（菜单里的「脉络」、档号解析用） */
export async function archiveView(sid) {
  const rec = await lineageRecord(sid);
  if (!rec) return null;
  const entry = archiveDb().sessions[sid];
  const parent = await lineageParent(sid).catch(() => null);
  return { id: sid, renamed: NAMES[sid] || null, misc: miscOf(entry, rec.size, rec.compacts.length), parent, ...chapterView(rec, entry) };
}

export async function routeArchive(req, res, u, p) {
  if (p === "/api/archive/misc" && req.method === "POST") {
    let b; try { b = JSON.parse((await readBody(req)) || "{}"); } catch { return sendJson(res, 400, { error: "bad json" }); }
    if (!SID.test(String(b.session || ""))) return sendJson(res, 400, { error: "bad session" });
    const r = setMisc(String(b.session), !!b.misc);
    return sendJson(res, r.ok ? 200 : 500, r);
  }
  if (p !== "/api/archive") return NEXT;
  if (req.method === "GET") {
    const sid = u.searchParams.get("session") || "";
    const v = sid ? await archiveView(sid) : null;
    return v ? sendJson(res, 200, v) : sendJson(res, 404, { error: "not found" });
  }
  if (req.method !== "POST") return sendJson(res, 405, { error: "method" });
  let b; try { b = JSON.parse((await readBody(req)) || "{}"); } catch { return sendJson(res, 400, { error: "bad json" }); }
  const sid = String(b.session || "");
  if (!SID.test(sid)) return sendJson(res, 400, { ok: false, errors: ["bad session id"] });
  const r = await fileChapter(sid, { title: b.title, same: !!b.same, status: b.status, chapter: b.chapter, misc: !!b.misc, by: "user" });
  return sendJson(res, r.ok ? 200 : 422, r);
}
