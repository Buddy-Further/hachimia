// v0.2.7：流式尾巴不再每 33ms 整块 innerHTML 重写 + 300ms 限频上色（代码/公式素颜↔上色来回闪）
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const web = process.env.CCAPP_TEST_WEB || fileURLToPath(new URL("../web/", import.meta.url));
const src = fs.readFileSync(path.join(web, "app/02a-md-stream.js"), "utf8");
const cut = (a, b) => { const i = src.indexOf(a), j = src.indexOf(b, i); assert.ok(i > 0 && j > i, a); return src.slice(i, j); };

test("流式 paint 走 streamTail，不再整块重写 tail、不再限频上色", () => {
  const block = cut("  function TextBlock(", "  function ThinkBlock(");
  const paint = block.slice(block.indexOf("    function paint("), block.indexOf("    function keepX("));
  const live = paint.slice(0, paint.indexOf("} else {"));
  assert.match(live, /streamTail\(tail, vis\.slice\(fz\)\)/);
  assert.doesNotMatch(live, /tail\.innerHTML\s*=/);
  assert.doesNotMatch(block, /hlAt/);
});

test("streamTail：比对原始 HTML 只换变了的节点，并同步套用缓存的高亮/公式", () => {
  const helpers = cut("  const SYNC_IN", "  // 匀速吐字");
  assert.match(helpers, /o\._raw === raw/);
  assert.match(helpers, /n\._raw = raw/);
  assert.match(helpers, /HL_CACHE\.get/);
  assert.match(helpers, /renderToString/);
  assert.match(helpers, /codeHighlightable\(text, true\)/, "流式预算仍然生效");
});

test("fenceOpen 与 safeSplit 的围栏判据一致", () => {
  const ctx = {};
  vm.runInNewContext(cut("  function fenceOpen(", "  function hlText(") + "\nglobalThis.f = fenceOpen;", ctx);
  const f = ctx.f;
  assert.equal(f("文字\n\n```js\nconst a = 1;"), true);
  assert.equal(f("```js\nconst a = 1;\n```\n后文"), false);
  assert.equal(f("```md\n```js\n里面的围栏是内容"), true, "块里带 info 的 ``` 不算收尾");
  assert.equal(f("$$\n```\n$$\n"), false, "公式块里的 ``` 是内容");
  assert.equal(f("```\n$$\n"), true);
  assert.equal(f("没有代码"), false);
});
