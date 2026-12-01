// v0.2.7 视觉精修（第二次尝试）的守卫。
// 上次的 v0.2.7 给 .live-tail 容器加了 display:none 的条件规则，生成中 / 重连补传时聊天底部在 0 ↔ 24px 之间跳，
// 和 scrollDown() 跟底打架，真机一进旧会话就上下抽搐（previews/v027-ui-polish-postmortem.md）。无头回归抓不到这种问题，
// 只能在源码层面锁住：.live-tail 容器本身不许被改尺寸 / 显隐；精修块只许改颜色、图标、行内宽度与绝对定位伪元素。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

const RAW = fs.readFileSync(new URL("../web/style.css", import.meta.url), "utf8");
const strip = (s) => s.replace(/\/\*[\s\S]*?\*\//g, "");
const CSS = strip(RAW);
// 精修块：从它的标题注释到下一块（v0.2.4 审阅栏）之前。放在那几块前面，是因为它们的测试都按「标题到文件末尾」切块
const B0 = RAW.indexOf("/* ── v0.2.7 视觉精修"), B1 = RAW.indexOf("/* ── 改动审阅栏 + 审阅抽屉");
const BLOCK = strip(RAW.slice(B0, B1));
const rules = [...CSS.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((m) => ({ sel: m[1].trim(), body: m[2] }));
const BOX = /(^|;)\s*(display\s*:\s*none|height|min-height|max-height|margin(-[\w-]+)?|padding(-[\w-]+)?)\s*:/;

test("v0.2.7 守卫：.live-tail 容器本身只在基础规则里定尺寸，没有任何条件规则去改它的显隐 / 高度 / 边距", () => {
  const hits = [];
  for (const r of rules) for (const s of r.sel.split(",").map((x) => x.trim())) {
    // 选中的是容器本身（.live-tail 后面只跟伪类 / 类，不再有后代、不是伪元素）
    if (!/\.live-tail((:[\w-]+(\([^)]*\))?)|(\.[\w-]+))*$/.test(s)) continue;
    if (s === ".live-tail") continue;                            // 基础规则：min-height:20px; margin-top:4px
    if (s === ".live-tail:first-child" && /^\s*margin-top\s*:\s*0\s*;?\s*$/.test(r.body)) continue;   // 原有：气泡里第一个元素不留上边距
    if (BOX.test(r.body) || /display\s*:/.test(r.body)) hits.push(`${s} { ${r.body.trim()} }`);
  }
  assert.deepEqual(hits, [], "不要在条件规则里改 .live-tail 容器的显隐 / 尺寸——会让聊天底部来回跳，和跟底滚动打架");
});

test("v0.2.7 守卫：精修块只动颜色 / 图标 / 伪元素，不改已有盒子的高度与内外边距", () => {
  assert.ok(B0 > 0 && B1 > B0 && BLOCK.includes(".tool-head > .chev{display:none}"), "找不到 v0.2.7 精修块，或它不在审阅栏块之前");
  const block = BLOCK;
  const bad = [];
  for (const m of block.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const sel = m[1].trim(), body = m[2];
    if (sel.startsWith("@keyframes") || /^(from|to|\d+%)$/.test(sel)) continue;
    // 伪元素是新画的（不占已有盒子的位置，或在固定大小的图标盒里），可以自由定尺寸
    if (sel.split(",").every((s) => /::(before|after)\s*$/.test(s.trim()))) continue;
    if (/(^|;)\s*(height|min-height|max-height|margin(-block[\w-]*|-top|-bottom)?|padding(-block[\w-]*|-top|-bottom)?)\s*:/.test(body)) {
      // 允许的例外：.live-tail .cursor 换成 8×8 圆点（仍不超过原 7×15 方块的高度）、失败标签去掉胶囊内边距（行内元素）
      if (/\.live-tail \.cursor$/.test(sel) && !/margin|padding/.test(body)) continue;
      if (/\.tstep\.failed \.tstep-tag$/.test(sel) && /^\s*background:none;padding:0;/.test(body)) continue;
      bad.push(`${sel} { ${body.trim()} }`);
    }
    if (/display\s*:\s*none/.test(body) && !/(\.chev|\.tstep-tag)$/.test(sel)) bad.push(`${sel} { ${body.trim()} }`);
  }
  assert.deepEqual(bad, []);
});

test("v0.2.7 守卫：统一步骤行结构（data-flow=lite）开着时，时间线精修让位", () => {
  for (const m of BLOCK.matchAll(/([^{}]+)\{/g)) {
    const sel = m[1].trim();
    if (/\.chev|\.think\b[^{]*summary/.test(sel)) assert.match(sel, /html:not\(\[data-flow="lite"\]\)/, sel);
  }
});

test("v0.2.7 守卫：.live-tail 里的光标改成圆点后，高度不超过原来的方块（15px）", () => {
  const r = rules.find((x) => x.sel === ".live-tail .cursor" && /border-radius:50%/.test(x.body));
  assert.ok(r, "找不到圆点光标规则");
  const h = Number((r.body.match(/(?:^|;)\s*height:\s*([\d.]+)px/) || [])[1]);
  assert.ok(h > 0 && h <= 15, "光标高度 " + h);
});
