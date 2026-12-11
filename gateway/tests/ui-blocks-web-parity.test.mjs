// 双端一致门禁：同一批全要素工具载荷同时喂给 Web (02b-tool-render.js) 与网关 (ui-blocks.js)，
// 断言 summarizeTool / displayToolName / replay 摘要 100% 对齐，杜绝 update_steps (steps vs Steps) 等漏网分歧。
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const uiBlocks = require(path.join(ROOT, "gateway/gw/ui-blocks.js"));

function loadWebToolRender() {
  const src = fs.readFileSync(path.join(ROOT, "gateway/web/app/02b-tool-render.js"), "utf8");
  const wrapped = `(function() {\n  const t = (s) => s;\n  const esc = (s) => String(s ?? "");\n  const state = { cwd: "" };\n  const view = { cwd: "" };\n  const hljs = null;\n${src}\n  return { summarizeTool, displayToolName, baseToolName, stepsCard, editPairs };\n})()`;
  return vm.runInNewContext(wrapped, { URL, RegExp, JSON, Math, String, Array, Object, Number, Set, Map });
}

const web = loadWebToolRender();

const CASES = [
  {
    label: "update_steps 小写 steps",
    name: "update_steps",
    input: {
      steps: [
        { status: "done", title: "定位阴影与剩余细节源码位置" },
        { status: "done", title: "移除柔影皮肤脏阴影改干净细边" },
        { status: "in_progress", title: "修复左栏浮卡模型弹窗与工具卡细节" },
        { status: "pending", title: "同步单测并跑通全量 6 项门禁" },
        { status: "skipped", title: "跳过无关实验项" },
      ],
    },
    expectSummary: "2/5",
  },
  {
    label: "update_steps 全部完成",
    name: "update_steps",
    input: {
      steps: [
        { status: "done", title: "一" },
        { status: "completed", title: "二" },
      ],
    },
    expectSummary: "2/2",
  },
  {
    label: "send_message 收件人箭头与消息",
    name: "send_message",
    input: { Recipient: "288adccc-960f-47ab-8a18-7df3b1623015", Message: "请开始第一阶段扫描" },
    expectSummary: "→ 288adccc-960 · 请开始第一阶段扫描",
  },
  {
    label: "invoke_subagent 角色与任务",
    name: "invoke_subagent",
    input: { TypeName: "research", Role: "UI Auditor", Prompt: "检查全部组件边界" },
    expectSummary: "UI Auditor · 检查全部组件边界",
  },
  {
    label: "ask_question 首个问题",
    name: "ask_question",
    input: { questions: [{ question: "倾向方案 A 还是方案 B？", options: ["A", "B"] }] },
    expectSummary: "倾向方案 A 还是方案 B？",
  },
  {
    label: "schedule 定时任务",
    name: "schedule",
    input: { DurationSeconds: 60, Prompt: "检查构建状态" },
    expectSummary: "60s · 检查构建状态",
  },
  {
    label: "run_command 带 toolSummary",
    name: "run_command",
    input: { CommandLine: "node scripts/test.mjs", toolSummary: "运行全量单元测试" },
    expectSummary: "运行全量单元测试",
  },
  {
    label: "Bash 带 description",
    name: "Bash",
    input: { command: "git status", description: "检查 git 工作区状态" },
    expectSummary: "检查 git 工作区状态",
  },
  {
    label: "read_file 带行号区间",
    name: "read_file",
    input: { Path: "/tmp/demo.java", StartLine: 10, EndLine: 40 },
    expectSummary: "/tmp/demo.java:10-40",
  },
  {
    label: "manage_task 列表",
    name: "manage_task",
    input: { Action: "status", TaskId: "task-7" },
    expectSummary: "status task-7",
  },
];

test("ui-blocks summarizeToolInput 与 Web 02b-tool-render summarizeTool 逐项一致", () => {
  for (const c of CASES) {
    const webSum = web.summarizeTool(c.name, c.input);
    const gwSum = uiBlocks.summarizeToolInput(c.name, c.input, "");
    assert.equal(gwSum, c.expectSummary, `${c.label}: gateway 期望 ${c.expectSummary} 实得 ${gwSum}`);
    assert.equal(webSum, gwSum, `${c.label}: web(${webSum}) !== gateway(${gwSum})`);
  }
});

test("ui-blocks summarizeToolInput 兼容 default_api 前缀与大写 Steps / todos", () => {
  assert.equal(uiBlocks.summarizeToolInput("default_api:update_steps", { steps: [{ status: "done", title: "a" }] }, ""), "1/1");
  assert.equal(uiBlocks.summarizeToolInput("update_steps", { Steps: [{ Status: "done", Title: "a" }, { Status: "pending", Title: "b" }] }, ""), "1/2");
  assert.equal(uiBlocks.summarizeToolInput("TodoWrite", { todos: [{ status: "completed", content: "x" }] }, ""), "1/1");
});

test("update_steps 与 edit_file 在 replay 和流式状态里保留完整可解析 JSON 预览", () => {
  const bigSteps = Array.from({ length: 12 }, (_, i) => ({
    status: i < 8 ? "done" : "pending",
    title: `第 ${i + 1} 项完整步骤说明，用于确认不会在 1200 字符处把 JSON 截断成无法解析的残串`,
  }));
  const res = uiBlocks.itemsToBlocks([
    { role: "user", text: "测试", uuid: "u1" },
    { role: "tool_use", id: "t1", name: "update_steps", input: { steps: bigSteps }, uuid: "a1" },
    { role: "tool_result", id: "t1", ok: true, text: "OK", uuid: "a1" },
  ], { sessionId: "s1", cwd: "" });
  const blocks = Array.isArray(res) ? res : res.blocks;
  const tg = blocks.find((b) => b.type === "tool_group");
  assert.ok(tg, "应生成 tool_group");
  const entry = tg.items[0];
  assert.equal(entry.summary, "8/12");
  const parsed = JSON.parse(entry.inputPreview);
  assert.equal(parsed.steps.length, 12);
});

test("同一工具组内多段交替思考块在 compactToolPatches 流式归约下生成唯一 ID 且不互相覆写", () => {
  const st = uiBlocks.createLiveTurnState("r_think", "s1", 1, { compactToolPatches: true, mergeProse: true });
  let doc = { schemaEpoch: 1, blocks: [], toolResults: {} };
  const feed = (ev) => {
    for (const p of uiBlocks.reduceLiveEvent(st, ev)) {
      doc = uiBlocks.applyNativePatch(doc, p);
    }
  };
  feed({ type: "thinking", text: "第一段思考" });
  feed({ type: "tool_use", id: "t1", name: "read_file", input: { Path: "/a/one.js" } });
  feed({ type: "tool_result", id: "t1", ok: true, text: "ok1" });
  feed({ type: "thinking", text: "第二段思考更长一些" });
  feed({ type: "tool_use", id: "t2", name: "read_file", input: { Path: "/a/two.js" } });
  feed({ type: "tool_result", id: "t2", ok: true, text: "ok2" });
  feed({ type: "thinking", text: "第三段思考" });

  const tg = doc.blocks.find((b) => b.type === "tool_group");
  assert.ok(tg, "应生成 tool_group");
  assert.equal(tg.items.length, 5, "3 段思考 + 2 次工具应完整保留为 5 个条目");
  const thinks = tg.items.filter((e) => e.kind === "thinking");
  assert.equal(thinks.length, 3);
  assert.equal(new Set(thinks.map((e) => e.id)).size, 3, "每段思考必须有唯一 id");
  assert.deepEqual(
    thinks.map((e) => e.outputPreview),
    ["第一段思考", "第二段思考更长一些", "第三段思考"]
  );
  assert.deepEqual(
    tg.items.map((e) => e.kind),
    ["thinking", "tool", "thinking", "tool", "thinking"]
  );
});

test("R1.1(A) ui-blocks 路径链接流式增量归约与 itemsToBlocks WROTE_RE 一致", () => {
  const st = uiBlocks.createLiveTurnState("r_path", "s1", 1, { compactToolPatches: true, mergeProse: true });
  let doc = { schemaEpoch: 1, blocks: [] };
  const feed = (ev) => {
    for (const p of uiBlocks.reduceLiveEvent(st, ev)) doc = uiBlocks.applyNativePatch(doc, p);
  };
  feed({ type: "run_start", runId: "r_path", sessionId: "s1" });
  feed({ type: "tool_use", id: "tw1", name: "Write", input: { file_path: "/sdcard/work/app.kt" } });
  feed({ type: "tool_result", id: "tw1", ok: true, text: "ok" });
  feed({ type: "delta", text: "已写入 app.kt:42 与 " });
  feed({ type: "delta", text: "`file:///sdcard/work/app.kt:7`。" });
  feed({ type: "run_end", aborted: false });

  const prose = doc.blocks.find((b) => b.type === "paragraph" || b.type === "msg_prose");
  assert.ok(prose, "应产出文本块");
  const links = prose.spans.filter((s) => s.k === "link").map((s) => ({
    text: prose.text.slice(s.s, s.e),
    url: s.a,
  }));
  assert.deepEqual(links, [
    { text: "app.kt:42", url: "/sdcard/work/app.kt:42" },
    { text: "file:///sdcard/work/app.kt:7", url: "/sdcard/work/app.kt:7" },
  ]);

  const pLinkRes = uiBlocks.parseInline("[doc (v1)](/sdcard/a(1).md)");
  assert.deepEqual(
    pLinkRes.spans.filter((s) => s.k === "link").map((s) => ({ text: pLinkRes.text.slice(s.s, s.e), url: s.a })),
    [{ text: "doc (v1)", url: "/sdcard/a(1).md" }]
  );

  for (const ticks of [30000, 50 * 1024]) {
    const bt = "`".repeat(ticks);
    const t0 = Date.now();
    const out = uiBlocks.parseInline(bt);
    assert.equal(out.text, bt);
    assert.ok(Date.now() - t0 < 50, `${ticks} backticks must finish in <50ms`);
  }
});

test("Defect #6：引号含空格路径、中文括号定界符与反引号 CLI 命令防误判", () => {
  const extractLinks = (src) => {
    const res = uiBlocks.parseInline(src);
    return res.spans.filter((s) => s.k === "link").map((s) => ({
      text: res.text.slice(s.s, s.e),
      url: s.a,
    }));
  };

  assert.deepEqual(extractLinks('打开 "/sdcard/My Folder/a b.pdf" 看看'), [
    { text: "/sdcard/My Folder/a b.pdf", url: "/sdcard/My Folder/a b.pdf" },
  ]);
  assert.deepEqual(extractLinks("打开 '/sdcard/My Folder/a b.pdf:12' 和 \"/data/My Dir/c d.txt\""), [
    { text: "/sdcard/My Folder/a b.pdf:12", url: "/sdcard/My Folder/a b.pdf:12" },
    { text: "/data/My Dir/c d.txt", url: "/data/My Dir/c d.txt" },
  ]);
  assert.deepEqual(extractLinks("打开 /sdcard/a.md 和 /sdcard/My Folder/b c.txt 看看"), [
    { text: "/sdcard/a.md", url: "/sdcard/a.md" },
    { text: "/sdcard/My Folder/b c.txt", url: "/sdcard/My Folder/b c.txt" },
  ]);
  assert.deepEqual(
    extractLinks("见【/sdcard/foo/bar.md】、「/sdcard/foo/baz.kt:9」、《/sdcard/My Folder/a b.pdf》与《file:///sdcard/notes.md#L10-L20》。"),
    [
      { text: "/sdcard/foo/bar.md", url: "/sdcard/foo/bar.md" },
      { text: "/sdcard/foo/baz.kt:9", url: "/sdcard/foo/baz.kt:9" },
      { text: "/sdcard/My Folder/a b.pdf", url: "/sdcard/My Folder/a b.pdf" },
      { text: "file:///sdcard/notes.md#L10-L20", url: "/sdcard/notes.md#L10-L20" },
    ]
  );

  // 反引号 CLI 命令不得被误判为路径链接
  for (const cmd of [
    "`/data/local/tmp/mytool --flag=1 foo`",
    "`/data/local/tmp/mytool -v`",
    "`/data/local/tmp/mytool && echo ok`",
    "`/data/local/tmp/mytool || true`",
    "`/data/local/tmp/mytool | head -n 5`",
    "`/data/local/tmp/mytool; ls`",
    "`/data/local/tmp/mytool > /sdcard/out.log`",
    "`/data/local/tmp/mytool $HOME`",
    "`/data/local/tmp/mytool mode=fast`",
    "`/data/local/tmp/mytool /sdcard/in.txt`",
  ]) {
    assert.deepEqual(extractLinks(cmd), [], `CLI 命令不得误链接: ${cmd}`);
  }

  // 反引号真实路径（含空格、行号、#L 区间）仍须保持可点击
  assert.deepEqual(
    extractLinks("`/sdcard/My Folder/report 2026.pdf` 与 `/data/data/ha.chi.mia/a.java:42` 与 `/sdcard/a.md#L10-L20`"),
    [
      { text: "/sdcard/My Folder/report 2026.pdf", url: "/sdcard/My Folder/report 2026.pdf" },
      { text: "/data/data/ha.chi.mia/a.java:42", url: "/data/data/ha.chi.mia/a.java:42" },
      { text: "/sdcard/a.md#L10-L20", url: "/sdcard/a.md#L10-L20" },
    ]
  );
});
