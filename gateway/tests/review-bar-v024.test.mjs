// v0.2.4 改动审阅栏（app/05b-review.js）：记录 / 失败剔除 / 路径更正 / 开关 / 合帧去重 / 退回编辑记录的 diff，
// 以及挂钩点和滚动红线（抽屉不拦 touchmove、不设 touch-action）
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const WEB = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../web");
const read = (rel) => fs.readFileSync(path.join(WEB, rel), "utf8");
const SRC = read("app/05b-review.js");

function load({ off = false } = {}) {
  let writes = 0, html = "";
  const bar = { hidden: true, title: "", addEventListener() {}, get innerHTML() { return html; }, set innerHTML(v) { writes++; html = v; } };
  const ui = new Map(off ? [["reviewBar", "off"]] : []);
  const raf = [], uiHandlers = [];
  const ctx = {
    $: (id) => (id === "review-bar" ? bar : null),
    document: { documentElement: { classList: { contains: (c) => c === "wel" && ctx.__wel } }, addEventListener: (ty, fn) => { if (ty === "cc:ui") uiHandlers.push(fn); } },
    requestAnimationFrame: (fn) => raf.push(fn),
    uiGet: (k) => ui.get(k), uiSet: (k, v) => { if (v == null) ui.delete(k); else ui.set(k, v); uiHandlers.forEach((f) => f({ detail: { key: k } })); },
    esc: (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;"),
    t: (s, v) => (v ? s.replace(/\{(\w+)\}/g, (_, k) => v[k]) : s),
    displayToolName: (n) => n,
    TOOL_RESULTS: new Map(),
    OV: { close() {} }, api: async () => ({ diff: "" }), diffHtml: (x) => x, URLSearchParams,
    __wel: false,
  };
  const api = vm.runInNewContext(SRC + "\n;({ RV, reviewNoteEdit, reviewNoteResult, reviewReset, reviewFiles, reviewFallbackDiff, renderReviewBar })", ctx);
  const flush = () => { while (raf.length) raf.shift()(); };
  return { ...api, ctx, bar, flush, writes: () => writes, ui };
}

test("记录改动：多次编辑同一文件只算一个，失败 / 取消的剔除，栏里显示文件数与首个文件名", () => {
  const m = load();
  m.reviewNoteEdit("a1", "edit_file", { TargetFile: "/repo/src/a.js", TargetContent: "x", ReplacementContent: "y" });
  m.reviewNoteEdit("a2", "replace_file_content", { TargetFile: "/repo/src/a.js", TargetContent: "p", ReplacementContent: "q" });
  m.reviewNoteEdit("b1", "write_to_file", { TargetFile: "/repo/b.md", CodeContent: "hello" });
  m.reviewNoteEdit("r1", "view_file", { AbsolutePath: "/repo/c.js" });            // 读文件不算
  m.reviewNoteEdit("x1", "edit_file", { TargetFile: "/repo/\"bad\".js", TargetContent: "", ReplacementContent: "" });   // 可疑路径不登记
  assert.deepEqual([...m.reviewFiles()], ["/repo/src/a.js", "/repo/b.md"]);
  m.flush();
  assert.equal(m.bar.hidden, false);
  assert.match(m.bar.innerHTML, /已修改 2 个文件/);
  assert.match(m.bar.innerHTML, /a\.js 等/);
  m.reviewNoteResult("b1", false, false);
  m.flush();
  assert.match(m.bar.innerHTML, /已修改 1 个文件/);
  m.reviewNoteResult("a1", true, true);   // 取消
  m.reviewNoteResult("a2", false, false);
  m.flush();
  assert.equal(m.bar.hidden, true);
  assert.equal(m.bar.innerHTML, "");
});

test("结果先于调用到达时按已知结果记；同一工具换了路径会撤掉旧登记", () => {
  const m = load();
  m.ctx.TOOL_RESULTS.set("t1", { ok: false });
  m.reviewNoteEdit("t1", "Edit", { file_path: "/w/a.js", old_string: "a", new_string: "b" });
  assert.equal(m.reviewFiles().length, 0);
  m.reviewNoteEdit("t2", "Edit", { file_path: "/w/ab", old_string: "a", new_string: "b" });      // 参数流到一半
  m.reviewNoteEdit("t2", "Edit", { file_path: "/w/abc.js", old_string: "a", new_string: "b" });
  assert.deepEqual([...m.reviewFiles()], ["/w/abc.js"]);
  assert.equal(m.RV.files.has("/w/ab"), false);
});

test("审阅栏一帧最多画一次、内容没变不写 DOM；首屏不显示", () => {
  const m = load();
  for (let i = 0; i < 300; i++) m.reviewNoteEdit("e" + i, "Edit", { file_path: "/w/f" + (i % 3) + ".js", old_string: "a", new_string: "b" + i });
  m.flush();
  assert.equal(m.writes(), 1);
  m.reviewNoteEdit("again", "Edit", { file_path: "/w/f0.js", old_string: "a", new_string: "c" });
  m.flush();
  assert.equal(m.writes(), 1, "文件集合没变不该重写");
  m.ctx.__wel = true; m.renderReviewBar();
  assert.equal(m.bar.hidden, true);
});

test("设置开关：关着不记录；运行中关掉立即清空收起；换会话 reset 清空", () => {
  const off = load({ off: true });
  off.reviewNoteEdit("a", "Edit", { file_path: "/w/a.js", old_string: "a", new_string: "b" });
  assert.equal(off.reviewFiles().length, 0);
  const m = load();
  m.reviewNoteEdit("a", "Edit", { file_path: "/w/a.js", old_string: "a", new_string: "b" });
  m.flush();
  assert.equal(m.bar.hidden, false);
  m.ctx.uiSet("reviewBar", "off");
  assert.equal(m.reviewFiles().length, 0);
  assert.equal(m.bar.hidden, true);
  m.ctx.uiSet("reviewBar", null);
  m.reviewNoteEdit("b", "Edit", { file_path: "/w/b.js", old_string: "a", new_string: "b" });
  m.reviewReset();
  assert.equal(m.reviewFiles().length, 0);
  assert.equal(m.bar.hidden, true);
});

test("没有 git diff 时用编辑记录拼统一 diff：保留 3 行上下文、按 StartLine 起号，写整文件全是新增", () => {
  const m = load();
  m.reviewNoteEdit("a", "replace_file_content", { TargetFile: "/w/a.js", ReplacementChunks: [
    { TargetContent: "l1\nl2\nl3\nl4\nold\nt1", ReplacementContent: "l1\nl2\nl3\nl4\nnew1\nnew2\nt1", StartLine: 10 },
  ] });
  assert.equal(m.reviewFallbackDiff("/w/a.js"), ["@@ -11,5 +11,6 @@", " l2", " l3", " l4", "-old", "+new1", "+new2", " t1"].join("\n"));
  m.reviewNoteEdit("w", "write_to_file", { TargetFile: "/w/n.txt", CodeContent: "x\ny" });
  assert.equal(m.reviewFallbackDiff("/w/n.txt"), "@@ -1,0 +1,2 @@\n+x\n+y");
  m.reviewNoteResult("w", false);
  assert.equal(m.reviewFallbackDiff("/w/n.txt"), "");
});

test("挂钩点与红线：工具调用 / 更新 / 结果、换会话、离开首屏都接上；抽屉不拦 touchmove、不设 touch-action", () => {
  const s02c = read("app/02c-tool-timeline.js"), s03 = read("app/03-perm-status.js"), s04 = read("app/04-session-flow.js");
  assert.match(s03, /noteWrote\(dName, input\);[^\n]*\n\s*if \(typeof reviewNoteEdit === "function"\) reviewNoteEdit\(id, dName, input\);/);
  assert.match(s02c, /reviewNoteEdit\(ev\.id, n, ev\.input\)/);
  assert.match(s02c, /reviewNoteResult\(id, ok, !!cancelled\)/);
  assert.match(s04, /WROTE\.clear\(\);[^\n]*\n\s*if \(typeof reviewReset === "function"\) reviewReset\(\);/);
  assert.match(s04, /queueReviewBar\(\)/);
  const code = SRC.replace(/^\s*\/\/.*$/gm, "");
  assert.doesNotMatch(code, /touchmove|touchstart|touch-action|preventDefault/);
  const css = read("style.css"), blk = css.slice(css.indexOf("/* ── 改动审阅栏 + 审阅抽屉"));
  assert.ok(blk.length > 200 && blk.length < 6000);
  assert.doesNotMatch(blk.replace(/\/\*[\s\S]*?\*\//g, ""), /touch-action|overscroll-behavior|contain:|position:\s*sticky|backdrop-filter/);
  const html = read("index.html");
  assert.match(html, /<button id="review-bar" type="button" hidden><\/button>/);
  assert.match(html, /id="set-reviewbar"/);
});
