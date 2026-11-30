// v0.2.5 步骤行增强（app/02d-tool-extras.js）：信封解析 / 折叠行指标 / 读文件行号代码表 / update_steps 喂清单条，
// 以及挂钩点、开关和滚动红线（代码表不新增滚动层、不横滑、不加 touch-action / contain / sticky）
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const WEB = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../web");
const read = (rel) => fs.readFileSync(path.join(WEB, rel), "utf8");
const SRC = read("app/02b-tool-render.js") + read("app/02d-tool-extras.js");

function load({ off = false } = {}) {
  const ui = new Map(off ? [["toolExtras", "off"]] : []);
  let renders = 0;
  const ctx = {
    t: (s, v) => (v ? s.replace(/\{(\w+)\}/g, (_, k) => v[k]) : s),
    esc: (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;"),
    uiGet: (k) => ui.get(k),
    fmtDur: (ms) => Math.floor(ms / 1000) + "s",
    view: { tasks: null, tasksSrc: "", _planSig: "" },
    renderRunStrip: () => { renders++; },
  };
  const api = vm.runInNewContext(SRC + "\n;({ parseToolEnvelope, countTextLines, editLineCounts, toolMetaHtml, toolCodeHtml, planFeed, planFeedReset })", ctx);
  return { ...api, ctx, ui, renders: () => renders };
}

const SHELL_OK = "Created At: 2026-12-01T06:44:47+08:00\nCompleted At: 2026-12-01T06:44:52+08:00\nCommand exited with code 0.\n\nCommand output:\nhello\nworld\n";
const READ_OK = "Created At: 2026-12-01T06:45:37+08:00\nCompleted At: 2026-12-01T06:45:39+08:00\nShowing lines 236-239 of 613\n236: const a = 1;\n237: \n238:   if (a < 2) x();\n239: }\n";

test("信封解析：耗时、退出码、行号范围与正文起点；没有信封时原样", () => {
  const m = load();
  const s = m.parseToolEnvelope(SHELL_OK);
  assert.equal(s.hadEnv, true);
  assert.equal(s.durMs, 5000);
  assert.equal(s.exitCode, 0);
  assert.equal(SHELL_OK.slice(s.bodyAt), "hello\nworld\n");
  const r = m.parseToolEnvelope(READ_OK);
  assert.deepEqual([r.lineStart, r.lineEnd, r.lineTotal], [236, 239, 613]);
  assert.ok(READ_OK.slice(r.bodyAt).startsWith("236: const a"));
  const sig = m.parseToolEnvelope("Command was terminated by signal SIGKILL.\nCommand output:\nx");
  assert.equal(sig.signal, "SIGKILL");
  const none = m.parseToolEnvelope("just text\nCreated At: 2026-01-01");
  assert.equal(none.hadEnv, false);
  assert.equal(none.bodyAt, 0);
  assert.equal(m.countTextLines("a\nb\nc\n\n", 0), 3);
  assert.equal(m.countTextLines("", 0), 0);
});

test("折叠行指标：读文件 N 行、改文件 +a −b、命令 3 秒起才标耗时；失败 / 运行中 / 关掉都不显示", () => {
  const m = load();
  const ok = (text) => ({ ok: true, text, cancelled: false });
  assert.equal(m.toolMetaHtml("view_file", { AbsolutePath: "/r/a.js" }, ok(READ_OK), "ok"), "4 行");
  assert.equal(m.toolMetaHtml("view_file", { AbsolutePath: "/r/a.js" }, ok("x\ny\n"), "ok"), "2 行");
  assert.equal(m.toolMetaHtml("view_file", { AbsolutePath: "/r/a.png" }, ok("Showing binary file"), "ok"), "");
  const ed = m.toolMetaHtml("replace_file_content", { TargetFile: "/r/a.js", TargetContent: "a\nb\nc", ReplacementContent: "a\nB\nB2\nc" }, ok("done"), "ok");
  assert.match(ed, /tm-add">\+2</);
  assert.match(ed, /tm-del">−1</);
  assert.match(m.toolMetaHtml("write_to_file", { TargetFile: "/r/n.md", CodeContent: "1\n2\n3" }, ok("ok"), "ok"), /\+3/);
  assert.equal(m.toolMetaHtml("run_command", { CommandLine: "ls" }, ok(SHELL_OK), "ok"), "5s");
  const quick = SHELL_OK.replace("06:44:52", "06:44:48");
  assert.equal(m.toolMetaHtml("run_command", { CommandLine: "ls" }, ok(quick), "ok"), "");
  assert.equal(m.toolMetaHtml("run_command", { CommandLine: "ls" }, ok(SHELL_OK), "run"), "");   // 后台运行中
  assert.equal(m.toolMetaHtml("view_file", {}, { ok: false, text: READ_OK }, "err"), "");
  assert.equal(m.toolMetaHtml("grep_search", { Query: "x" }, ok("a\nb"), "ok"), "");
  const off = load({ off: true });
  assert.equal(off.toolMetaHtml("view_file", { AbsolutePath: "/r/a.js" }, ok(READ_OK), "ok"), "");
});

test("读文件代码表：剥掉 agy 的「N: 」行号进行号列、带范围、转义、400 行封顶；JSON / 读图 / 非读文件 / 关掉时交回 <pre>", () => {
  const m = load();
  const ok = (text) => ({ ok: true, text, cancelled: false });
  const h = m.toolCodeHtml("view_file", { AbsolutePath: "/r/a.js" }, ok(READ_OK));
  assert.match(h, /<div class="code-tbl">/);
  assert.match(h, /<span class="ct-range">236–239 \/ 613<\/span>/);
  assert.match(h, /<span class="ln">236<\/span><span class="lc">const a = 1;<\/span>/);
  assert.match(h, /<span class="ln">238<\/span><span class="lc">  if \(a &lt; 2\) x\(\);<\/span>/);
  assert.doesNotMatch(h, /236: /);
  // 没有行号前缀：从 StartLine 起编号
  const plain = m.toolCodeHtml("read_file", { file_path: "/r/b.txt", StartLine: 10 }, ok("alpha\nbeta\n"));
  assert.match(plain, /<span class="ln">10<\/span><span class="lc">alpha<\/span><span class="ln">11<\/span>/);
  // 400 行封顶 + 截断提示
  const big = Array.from({ length: 1000 }, (_, i) => `${i + 1}: line ${i + 1}`).join("\n");
  const hb = m.toolCodeHtml("view_file", { AbsolutePath: "/r/big.js" }, ok(big));
  assert.equal((hb.match(/class="ln"/g) || []).length, 401);
  assert.match(hb, /共 1000 行/);
  assert.equal(m.toolCodeHtml("view_file", { AbsolutePath: "/r/a.json" }, ok('{"a":1}')), "");
  assert.equal(m.toolCodeHtml("view_file", { AbsolutePath: "/r/a.png" }, ok("Showing binary file")), "");
  assert.equal(m.toolCodeHtml("run_command", { CommandLine: "cat a" }, ok(SHELL_OK)), "");
  assert.equal(m.toolCodeHtml("view_file", { AbsolutePath: "/r/a.js" }, { ok: false, text: READ_OK }), "");
  assert.equal(load({ off: true }).toolCodeHtml("view_file", { AbsolutePath: "/r/a.js" }, ok(READ_OK)), "");
});

test("update_steps / TodoWrite 喂清单条：状态映射、同一份不重画、ACP plan 优先、新一轮清掉、关掉不喂", () => {
  const m = load();
  const steps = { steps: [{ title: "读代码", status: "done" }, { title: "改代码", status: "in_progress" }, { title: "跑测试", status: "pending" }, { title: "跳过", status: "skipped" }, { title: "炸了", status: "failed" }] };
  assert.equal(m.planFeed("update_steps", steps), true);
  const v = m.ctx.view;
  assert.equal(v.tasksSrc, "steps");
  assert.deepEqual(JSON.parse(JSON.stringify(v.tasks.map((x) => [x.subject, x.status]))), [["读代码", "completed"], ["改代码", "in_progress"], ["跑测试", "pending"], ["跳过", "completed"], ["炸了", "pending"]]);
  assert.match(v.tasks[0].id, /^1-[0-9a-z]+$/);
  assert.equal(m.renders(), 1);
  m.planFeed("update_steps", steps);                  // tool + tool_update 重发同一份
  assert.equal(m.renders(), 1);
  const id0 = v.tasks[1].id;
  m.planFeed("update_steps", { steps: [{ title: "读代码", status: "done" }, { title: "改别的", status: "in_progress" }] });
  assert.notEqual(v.tasks[1].id, id0);               // 标题变了编号跟着变：✕ 收起的旧清单不会挡住新计划
  assert.equal(m.planFeed("view_file", { AbsolutePath: "/a" }), false);
  m.planFeed("TodoWrite", { todos: [{ content: "A", status: "completed" }] });
  assert.deepEqual(JSON.parse(JSON.stringify(v.tasks.map((x) => x.status))), ["completed"]);
  m.planFeedReset();
  assert.equal(v.tasks, null);
  assert.equal(v.tasksSrc, "");
  v.tasksSrc = "acp"; v.tasks = [{ id: "1", subject: "x", status: "pending" }];
  assert.equal(m.planFeed("update_steps", steps), false);
  m.planFeedReset();
  assert.equal(v.tasks.length, 1);                   // ACP 来的不归这里收
  const off = load({ off: true });
  assert.equal(off.planFeed("update_steps", steps), false);
  assert.equal(off.ctx.view.tasks, null);
});

test("挂钩点：工具行头留指标位、展开时读文件走代码表、只喂本视图在跑的工具、新一轮与换会话清掉、ACP plan 标来源", () => {
  const tl = read("app/02c-tool-timeline.js");
  assert.match(tl, /<span class="tool-meta"><\/span><span class="tool-state /);
  assert.match(tl, /typeof toolMetaHtml === "function"/);
  assert.match(tl, /paintExit\(\);\s*paintMeta\(\);/);
  assert.match(tl, /typeof toolCodeHtml === "function" \? toolCodeHtml\(dName, input, result\)/);
  assert.match(tl, /if \(c && typeof planFeed === "function"\) planFeed\(n, ev\.input\)/);
  const ps = read("app/03-perm-status.js");
  assert.match(ps, /if \(live && typeof planFeed === "function"\) planFeed\(dName, input\)/);
  const sf = read("app/04-session-flow.js");
  assert.match(sf, /if \(runViews\.has\(ev\.runId\)\) return;\s*if \(typeof planFeedReset === "function"\) planFeedReset\(\);/);
  assert.match(sf, /view\.tasks = ev\.tasks \|\| null; view\.tasksSrc = "acp";/);
  assert.match(sf, /view\.tasks = null;\s*view\.tasksSrc = "";/);
  assert.match(sf, /"tasks" in r && \(r\.tasks \|\| view\.tasksSrc !== "steps"\)/);
});

test("开关与滚动红线：设置项、根类名即时藏指标；新样式块不加 touch-action / overscroll / contain / sticky，代码表不横滑", () => {
  const html = read("index.html");
  assert.match(html, /id="set-toolextras"/);
  const mc = read("app/12-model-caps.js");
  assert.match(mc, /uiSet\("toolExtras", e\.target\.checked \? null : "off"\)/);
  assert.match(mc, /classList\.toggle\("no-tool-extras", !on\)/);
  const css = read("style.css");
  const blk = css.slice(css.indexOf("/* ── 步骤行增强（v0.2.5")).replace(/\/\*[\s\S]*?\*\//g, "");
  assert.ok(blk.length > 100);
  assert.doesNotMatch(blk, /touch-action|overscroll-behavior|contain\s*:|position\s*:\s*sticky|backdrop-filter/);
  assert.match(blk, /\.tool-body \.code-tbl\{[^}]*overflow-x:hidden[^}]*max-height:340px|\.tool-body \.code-tbl\{[^}]*max-height:340px[^}]*overflow-x:hidden/);
  assert.match(blk, /html\.no-tool-extras \.tool-meta\{display:none\}|\.tool-meta:empty,html\.no-tool-extras \.tool-meta\{display:none\}/);
  const ex = read("app/02d-tool-extras.js");
  assert.doesNotMatch(ex, /addEventListener|getBoundingClientRect|offsetHeight|scrollTop|requestAnimationFrame/);
});
