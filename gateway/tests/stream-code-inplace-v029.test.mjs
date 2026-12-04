// v0.2.9：正在长的代码块原地更新 —— 没换行时只改最后半行的文本节点，写完一行才重画、才重新高亮
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const web = process.env.CCAPP_TEST_WEB || fileURLToPath(new URL("../web/", import.meta.url));
const src = fs.readFileSync(path.join(web, "app/02a-md-stream.js"), "utf8");
const cut = (a, b) => { const i = src.indexOf(a), j = src.indexOf(b, i); assert.ok(i > 0 && j > i, a); return src.slice(i, j); };

function harness({ hljs = true } = {}) {
  let highlights = 0, writes = 0;
  const code = {
    _html: "", tail: null,
    set innerHTML(v) { writes++; this._html = v; this.tail = null; },
    get innerHTML() { return this._html + (this.tail ? this.tail.data : ""); },
    appendChild(n) { this.tail = n; return n; },
  };
  const ctx = {
    document: { createTextNode: (data) => ({ data }) },
    window: { hljs: hljs ? { getLanguage: () => true, highlight: (s) => { highlights++; return { value: "<b>" + s + "</b>" }; } } : undefined },
    esc: (s) => s.replace(/</g, "&lt;"),
    codeHighlightable: (text) => text.split("\n").length <= 40 && text.length <= 2000,
  };
  vm.runInNewContext(cut("  let openHl", "  function quickEnhance(") + cut("  function paintOpenCode(", "  function liveCode(") + "\nglobalThis.p = paintOpenCode;", ctx);
  const st = { lang: "js", head: "", tail: null, hl: false, text: "" };
  return { code, st, paint: (t) => ctx.p(code, st, t), get highlights() { return highlights; }, get writes() { return writes; } };
}

test("逐字增长：只在写完一行时重画 / 重新高亮，其余每帧只改最后半行", () => {
  const h = harness();
  const full = "const a = 1;\nconst b = 2;\nconst c = 3";
  for (let i = 1; i <= full.length; i++) h.paint(full.slice(0, i));
  assert.equal(h.writes, 3, "首帧一次 + 两次换行各一次");
  assert.equal(h.highlights, 2, "已写完的部分每换一行高亮一次");
  assert.equal(h.code.innerHTML, "<b>const a = 1;\nconst b = 2;</b>\nconst c = 3");
  assert.equal(h.st.tail.data, "const c = 3");
});

test("超出流式预算退回原文；库晚到时下一帧补上颜色", () => {
  const h = harness({ hljs: false });
  h.paint("let x = 1;\nlet y");
  assert.equal(h.code.innerHTML, "let x = 1;\nlet y", "库没到先显示原文");
  const big = harness();
  const long = Array.from({ length: 45 }, (_, i) => "line " + i).join("\n");
  big.paint(long);
  assert.equal(big.highlights, 0, "超过 40 行不高亮");
  assert.ok(!big.code.innerHTML.includes("<b>"));
});

test("syncKids 只在未收尾、位于末尾的代码块上走原地更新；冻结/收尾重画复用高亮缓存", () => {
  const sync = cut("  function syncKids(", "  /** 末尾是不是停在没收尾的代码块里");
  assert.match(sync, /open && !depth && o && o\._live && n\.nodeType === 1 && !n\.nextSibling && syncCode\(o, n\)/);
  const tail = cut("  function streamTail(", "  // 匀速吐字");
  assert.match(tail, /syncKids\(tail, tpl\.content, 0, open\)/);
  const core = fs.readFileSync(path.join(web, "app/01-core.js"), "utf8");
  assert.match(core.slice(core.indexOf("  function enhanceMd("), core.indexOf("  // ── 图片查看器")), /hlText\(window\.hljs, lang, text\)/);
});
