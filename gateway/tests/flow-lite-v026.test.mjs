// v0.2.6 统一步骤行结构（html[data-flow="lite"]，默认关）：开关接线、展开折行子项标记、样式块的红线与关键规则
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const WEB = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../web");
const read = (rel) => fs.readFileSync(path.join(WEB, rel), "utf8");
const css = read("style.css");
const blk = css.slice(css.indexOf("/* ── 统一步骤行结构（v0.2.6")).replace(/\/\*[\s\S]*?\*\//g, "");

test("开关：默认关，只切 <html data-flow>，设置项在", () => {
  assert.match(read("index.html"), /id="set-flowlite"/);
  const mc = read("app/12-model-caps.js");
  assert.match(mc, /const on = uiGet\("flow"\) === "lite";/);
  assert.match(mc, /document\.documentElement\.dataset\.flow = "lite"; else delete document\.documentElement\.dataset\.flow;/);
  assert.match(mc, /uiSet\("flow", e\.target\.checked \? "lite" : null\)/);
});

test("展开的同类折行给子项打 tg-in，关着打 tg-folded，不在折行里的清掉（关着开关时这个类不带任何样式）", () => {
  const tl = read("app/02c-tool-timeline.js");
  assert.match(tl, /for \(const r of run\) \{ setCls\(r\.box, "tg-folded", !open\); setCls\(r\.box, "tg-in", open\); \}/);
  assert.match(tl, /if \(!inRun\.has\(box\)\) \{ setCls\(box, "tg-folded", false\); setCls\(box, "tg-in", false\); \}/);
  assert.match(tl, /querySelectorAll\(":scope > \.tg-in"\)\) n\.classList\.remove\("tg-in"\)/);
  const before = css.slice(0, css.indexOf("/* ── 统一步骤行结构（v0.2.6"));
  assert.doesNotMatch(before, /\.tg-in\b/);
});

test("样式块全部挂在 data-flow=lite 下，不碰滚动红线，不改颜色变量", () => {
  assert.ok(blk.trim().length > 200);
  for (const rule of blk.split("}").map((r) => r.trim()).filter(Boolean)) {
    const sel = rule.slice(0, rule.indexOf("{"));
    // 按顶层逗号切选择器（:is(...) 里的逗号不算）
    const parts = []; let depth = 0, cur = "";
    for (const ch of sel) { if (ch === "(") depth++; if (ch === ")") depth--; if (ch === "," && !depth) { parts.push(cur); cur = ""; } else cur += ch; }
    parts.push(cur);
    for (const part of parts) assert.match(part.trim(), /^html\[data-flow="lite"\]/, part);
  }
  assert.doesNotMatch(blk, /touch-action|overscroll-behavior|contain\s*:|position\s*:\s*sticky|backdrop-filter|overflow|max-height|--[\w-]+\s*:/);
});

test("箭头统一放最右、收起朝下展开朝上（覆盖 RTL 的 scaleX 翻转）、不做过渡；行至少 32px；过程与正文间分割线；折行子项缩进引导线", () => {
  assert.match(blk, /:is\(\.tool-head,\.tg-head,\.ts-head\) \.chev\{order:99;transform:none!important;transition:none\}/);
  assert.match(blk, /rotate\(45deg\)/);
  assert.match(blk, /rotate\(225deg\)/);
  assert.match(blk, /\.think summary::before\{order:99;margin-inline-start:auto;[^}]*transition:none\}/);
  assert.match(blk, /min-height:32px/);
  assert.match(blk, /\.bubble > :is\(\.tgroup,\.tool,\.think\) \+ \.txt\{[^}]*border-top:1px solid var\(--line\)/);
  assert.match(blk, /\.tg-entry\.tg-in\{[^}]*border-inline-start:1px solid var\(--line\)/);
});
