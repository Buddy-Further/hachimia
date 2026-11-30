// 2026-11-29 界面打磨（清单见 workspace/previews/ui-changes-plan.md）的回归测试：
// 嵌套列表、safeSplit、工具动词/总结/连续折行/单参数/读图缩略图均用真源码运行验证；
// CSS 与 DOM 交互细节同步加上守卫。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import { chatViewSrc } from "./fixtures/chat-view-src.mjs";

const read = (p) => fs.readFileSync(new URL(`../web/${p}`, import.meta.url), "utf8");
const src01 = read("app/01-core.js");
const src02 = chatViewSrc();
const src03 = read("app/03-perm-status.js");
const src10 = read("app/10-settings-device.js");
const src13 = read("app/13-nav-menus.js");
const html = read("index.html");
const css = read("style.css");

function loadRenderer() {
  const a = src01.indexOf("  const fileUrl =");
  const b = src01.indexOf("  // ── 本地图片内联", a);
  assert.ok(a > 0 && b > a, "01-core.js 渲染器代码块找不到");
  const ctx = {};
  vm.runInNewContext(`
const t = (s) => s;
const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
${src01.slice(a, b)}
globalThis.__r = { renderMd };`, ctx);
  return ctx.__r;
}
const R = loadRenderer();

function loadSafeSplit() {
  const a = src02.indexOf("  function safeSplit(");
  const b = src02.indexOf("\n  }\n", a);
  assert.ok(a > 0 && b > a, "02-chat-view.js safeSplit 找不到");
  const ctx = {};
  vm.runInNewContext(`${src02.slice(a, b + 4)}\nglobalThis.__s = safeSplit;`, ctx);
  return ctx.__s;
}
const safeSplit = loadSafeSplit();

// 复用真实的工具组件代码 + 轻量模拟 DOM，验证工具动词、摘要、单参数、读图缩略图与连续同类折行
function loadToolHarness() {
  const begin = src02.indexOf("  function summarizeTool(");
  const result = src02.indexOf("  function toolResult(", begin);
  const end = src02.indexOf("\n  }", result);
  const code = src02.slice(begin, end + 4);
  const decode = (s) => s.replace(/&(amp|lt|gt|quot|#39);/g, (_, k) => ({ amp: "&", lt: "<", gt: ">", quot: '"', "#39": "'" }[k]));
  const escape = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  class Node {
    constructor(tag = "div", type = 1) {
      this.tagName = tag.toUpperCase(); this.nodeType = type; this.childNodes = []; this.parentNode = null;
      this.data = ""; this.dataset = {}; this.events = []; this.attributes = new Map(); this.classes = new Set();
      this.classList = {
        add: (...xs) => xs.forEach((x) => this.classes.add(x)),
        remove: (...xs) => xs.forEach((x) => this.classes.delete(x)),
        contains: (x) => this.classes.has(x),
        toggle: (x, force = !this.classes.has(x)) => { if (force) this.classes.add(x); else this.classes.delete(x); return force; },
      };
    }
    set className(v) { this.classes.clear(); String(v).split(/\s+/).filter(Boolean).forEach((x) => this.classes.add(x)); }
    get className() { return [...this.classes].join(" "); }
    setAttribute(k, v) { this.attributes.set(k, String(v)); }
    getAttribute(k) { return this.attributes.get(k) ?? null; }
    get firstChild() { return this.childNodes[0] || null; }
    get lastChild() { return this.childNodes.at(-1) || null; }
    get nextSibling() { return this.parentNode?.childNodes[this.parentNode.childNodes.indexOf(this) + 1] || null; }
    get isConnected() { return this.connectedRoot === true || !!this.parentNode?.isConnected; }
    appendChild(n) {
      if (n.nodeType === 11) { for (const c of [...n.childNodes]) this.appendChild(c); return n; }
      n.remove(); this.childNodes.push(n); n.parentNode = this; return n;
    }
    append(...ns) { ns.forEach((n) => this.appendChild(n)); }
    prepend(n) { this.insertBefore(n, this.firstChild); }
    insertBefore(n, ref) {
      if (n === ref) return n;
      n.remove(); const i = ref === null ? this.childNodes.length : this.childNodes.indexOf(ref);
      this.childNodes.splice(i < 0 ? this.childNodes.length : i, 0, n); n.parentNode = this; return n;
    }
    after(n) { this.parentNode.insertBefore(n, this.nextSibling); }
    remove() { if (!this.parentNode) return; const a = this.parentNode.childNodes; a.splice(a.indexOf(this), 1); this.parentNode = null; }
    replaceChildren(...ns) { for (const n of [...this.childNodes]) n.remove(); this.append(...ns); }
    get textContent() { return this.nodeType === 3 ? this.data : this.childNodes.map((x) => x.textContent).join(""); }
    set textContent(v) {
      if (this.nodeType === 3) { this.data = String(v); return; }
      this.replaceChildren(); if (v !== "") { const n = new Node("#text", 3); n.data = String(v); this.appendChild(n); }
    }
    set innerHTML(h) {
      this.replaceChildren(); const stack = [this];
      for (const tok of String(h).match(/<[^>]*>|[^<]+/g) || []) {
        if (tok.startsWith("</")) { stack.pop(); continue; }
        if (tok.startsWith("<")) {
          const tag = /^<([\w-]+)/.exec(tok)?.[1]; if (!tag) continue;
          const n = new Node(tag), attrs = tok.slice(tag.length + 1, -1);
          for (const m of attrs.matchAll(/([\w-]+)(?:="([^"]*)")?/g)) {
            const k = m[1], val = decode(m[2] || ""); n.attributes.set(k, val);
            if (k === "class") n.className = val;
            else if (k === "hidden") n.hidden = true;
            else if (k === "open") n.open = true;
            else if (k.startsWith("data-")) n.dataset[k.slice(5).replace(/-([a-z])/g, (_, c) => c.toUpperCase())] = val;
          }
          stack.at(-1).appendChild(n);
          if (!["img", "br", "input", "hr"].includes(tag) && !tok.endsWith("/>")) stack.push(n);
        } else { const n = new Node("#text", 3); n.data = decode(tok); stack.at(-1).appendChild(n); }
      }
    }
    matches(sel) {
      if (this.nodeType !== 1) return false;
      if (sel === "*") return true;
      const not = [...sel.matchAll(/:not\(([^)]+)\)/g)];
      if (not.some((m) => this.matches(m[1]))) return false;
      sel = sel.replace(/:not\([^)]+\)/g, "");
      const attrs = [...sel.matchAll(/\[([\w-]+)\]/g)];
      if (attrs.some((m) => (m[1] === "open" ? !this.open : !this.attributes.has(m[1])))) return false;
      sel = sel.replace(/\[[^\]]+\]/g, "");
      const tag = /^[\w-]+/.exec(sel)?.[0];
      if (tag && this.tagName !== tag.toUpperCase()) return false;
      const cls = [...sel.matchAll(/\.([\w-]+)/g)].map((m) => m[1]);
      return !!(tag || cls.length || attrs.length) && cls.every((x) => this.classes.has(x));
    }
    querySelectorAll(sel) {
      const out = [], choices = sel.split(",").map((x) => x.trim());
      const visit = (p, d) => {
        for (const c of p.childNodes) {
          if (choices.some((s) => (s.startsWith(":scope > ") ? d === 0 && c.matches(s.slice(9)) : c.matches(s)))) out.push(c);
          visit(c, d + 1);
        }
      };
      visit(this, 0); return out;
    }
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
    closest(sel) { return this.matches(sel) ? this : this.parentNode?.closest(sel) || null; }
    addEventListener(type, fn) { this.events.push({ type, fn }); }
    click() {
      const ev = { type: "click", target: this, stopPropagation() {} };
      for (let n = this; n; n = n.parentNode) for (const l of n.events) if (l.type === "click") l.fn(ev);
    }
    getClientRects() {
      if (!this.isConnected) return [];
      for (let n = this; n; n = n.parentNode) {
        if (n.hidden || n.classList.contains("hidden") || n.classList.contains("tg-folded")) return [];
        if (n.classList.contains("tg-body")) {
          const g = n.parentNode, single = g.classList.contains("single"), pending = g.querySelector(".perm:not(.done)");
          if (!single && g.classList.contains("shut") && !pending) return [];
          if (!single && !g.classList.contains("open") && !g.querySelector(".perm:not(.done), .tool.open, .tool-peek")) return [];
        }
      }
      return [{}];
    }
  }
  const document = { createElement: (tag) => new Node(tag), createDocumentFragment: () => new Node("#fragment", 11) };
  const root = document.createElement("main"); root.connectedRoot = true;
  const inlineImgs = [];
  const ctx = {
    document, view: { gen: 1 }, TOOL_CARDS: new Map(), TOOL_RESULTS: new Map(), CHAT_BLOCKS: new WeakMap(),
    AG: { byTool: new Map() }, busReplay: true, MO: { play() {} }, clearTimeout,
    t: (s, args = {}) => String(s).replace(/\{([^}]+)\}/g, (m, k) => args[k] ?? m), esc: escape,
    foldGet: () => undefined, foldSet: () => {},
    trackChatBlock: (b) => b, renderMd: escape, enhanceMd() {}, setHtml: (el, h) => { el.innerHTML = h; },
    rememberResult: () => {}, embedLocalImages() {},
    fileUrl: (p) => "/api/file?p=" + encodeURIComponent(p),
    openLightbox: () => {},
    makeInlineImg: (p) => { inlineImgs.push(p); const w = document.createElement("span"); w.className = "inline-img"; const i = document.createElement("img"); i.src = "/api/file?p=" + encodeURIComponent(p); w.appendChild(i); return w; },
  };
  const api = new Function(...Object.keys(ctx), code + "\nreturn { ToolGroup, ToolBlock, toolHead, paintArg, isNlArg, stepSummary };")(...Object.values(ctx));
  return { ...api, root, document, inlineImgs, cards: ctx.TOOL_CARDS };
}

test("嵌套列表：子项缩进到父项的 <li> 里面，不再和 1. 2. 平级", () => {
  const h = R.renderMd("1. **直接发截图**：最好包括：\n   - 空对话页\n   - 侧边栏\n2. **自己跑**：用模拟服务器");
  assert.equal(h, "<ol><li><strong>直接发截图</strong>：最好包括：<ul><li>空对话页</li><li>侧边栏</li></ul></li><li><strong>自己跑</strong>：用模拟服务器</li></ol>");
});

test("嵌套列表：空行隔开的松散列表照样嵌套、编号连续", () => {
  const h = R.renderMd("1. 第一项\n\n   - 子项 a\n   - 子项 b\n\n2. 第二项\n\n收尾段落");
  assert.equal(h, "<ol><li>第一项<ul><li>子项 a</li><li>子项 b</li></ul></li><li>第二项</li></ol><p>收尾段落</p>");
});

test("嵌套列表：三层、回退到外层、同层换类型", () => {
  const h = R.renderMd("- a\n  - b\n    - c\n- d\n1. e");
  assert.equal(h, "<ul><li>a<ul><li>b<ul><li>c</li></ul></li></ul></li><li>d</li></ul><ol><li>e</li></ol>");
});

test("列表项下面缩进的续行仍属于这一项", () => {
  assert.equal(R.renderMd("- 标题\n  续一行"), "<ul><li>标题<br>续一行</li></ul>");
  assert.equal(R.renderMd("- 标题\n\n  另起一段"), "<ul><li>标题<p>另起一段</p></li></ul>");
});

test("平铺列表和任务清单的输出不变", () => {
  assert.equal(R.renderMd("- a\n- b"), "<ul><li>a</li><li>b</li></ul>");
  assert.equal(R.renderMd("3. c\n4. d"), '<ol start="3"><li>c</li><li>d</li></ol>');
  assert.match(R.renderMd("- [x] 做完\n- [ ] 没做"), /^<ul><li class="task"><input type="checkbox" disabled checked>做完<\/li><li class="task"><input type="checkbox" disabled>没做<\/li><\/ul>$/);
  assert.equal(R.renderMd("- a\n\n正文"), "<ul><li>a</li></ul><p>正文</p>");
});

test("流式冻结不在列表中间切：切了子项就接不回父项", () => {
  const s = "开头一段\n\n1. 第一项\n\n   - 子项\n\n2. 第二项";
  assert.equal(safeSplit(s, 0), s.indexOf("\n\n"), "只能在列表开始之前切");
  assert.equal(safeSplit("段落\n\n- a\n\n", 0), "段落".length);
  const t2 = "- a\n- b\n\n正文\n\n更多";
  assert.equal(safeSplit(t2, 0), t2.lastIndexOf("\n\n"));
});

test("工具行：中文动词与图标、自然语言说明、路径中间省略、单参数不摆 JSON、读图给缩略图", () => {
  const H = loadToolHarness();
  const hRead = H.toolHead("read_file", { Path: "/a/b/c.js" });
  assert.equal(hRead.label, "读取");
  assert.equal(hRead.cls, "tool-name verb");
  assert.match(hRead.ic, /class="tool-ic"/);
  const hImg = H.toolHead("read_file", { Path: "/a/b/hero.jpg" });
  assert.match(hImg.ic, /<rect /);
  const hUnk = H.toolHead("mcp_custom_tool", {});
  assert.equal(hUnk.label, "mcp_custom_tool");
  assert.equal(hUnk.cls, "tool-name");

  // 路径拆成前段和尾段，textContent 仍保持完整
  const span = H.document.createElement("span");
  H.paintArg(span, "hachimia/gateway/web/app/02-chat-view.js", false);
  assert.ok(span.classList.contains("split"));
  assert.equal(span.querySelector(".a-t").textContent, "02-chat-view.js");
  assert.equal(span.textContent, "hachimia/gateway/web/app/02-chat-view.js");

  // 自然语言说明打上 .nl，不走路径拆分
  H.paintArg(span, "查找界面截图", true);
  assert.ok(span.classList.contains("nl") && !span.classList.contains("split"));

  // 单字符串参数不摆 JSON；读图片把 Showing binary file 换成缩略图
  const b = H.ToolBlock(H.root, "img1", "read_file", { Path: "/a/b/hero.jpg" }, false);
  b.result(true, "Showing binary file of type image/jpeg");
  b.openBody();
  const pres = b.el.querySelectorAll("pre");
  assert.equal(pres.length, 1, "读图不再渲染 Showing binary file 的 pre");
  assert.equal(pres[0].textContent, "/a/b/hero.jpg", "单参数直接显示路径，不包 JSON");
  assert.deepEqual(H.inlineImgs, ["/a/b/hero.jpg"]);
});

test("步骤组：标题带一句总结、连续同类步骤折成一行、展开读图出缩略图条、reveal 自动解折", () => {
  const H = loadToolHarness();
  const g = H.ToolGroup(H.root);
  const c1 = g.tool("c1", "run_command", { CommandLine: "ls", toolSummary: "查找截图" }, false);
  const r1 = g.tool("r1", "read_file", { Path: "/w/a.jpg" }, false);
  const r2 = g.tool("r2", "read_file", { Path: "/w/b.jpg" }, false);
  const r3 = g.tool("r3", "read_file", { Path: "/w/c.jpg" }, false);
  for (const c of [c1, r1, r2, r3]) c.result(true, "Showing binary file of type image/jpeg");

  // 组标题带总结
  const sum = g.el.querySelector(".tg-sum")?.textContent || "";
  assert.equal(sum, "读取 3 个文件 · 运行 1 条命令");

  // 点开步骤组：连续 3 个读图折成一个 .tg-run「读取 3 张图片」
  g.el.querySelector(".tg-head").click();
  const runs = g.el.querySelectorAll(".tg-run");
  assert.equal(runs.length, 1);
  assert.match(runs[0].textContent, /读取.*3 张图片.*a\.jpg 等/);
  assert.equal(g.el.querySelectorAll(".tg-folded").length, 3);

  // 点折行展开：露出 3 步和 3 张缩略图
  runs[0].click();
  assert.equal(g.el.querySelectorAll(".tg-folded").length, 0);
  assert.equal(g.el.querySelectorAll(".tg-thumb").length, 3);

  // 再点收起后，调用 reveal() 自动解折
  g.el.querySelector(".tg-run").click();
  assert.equal(g.el.querySelectorAll(".tg-folded").length, 3);
  H.cards.get("r2").reveal();
  assert.equal(g.el.querySelectorAll(".tg-folded").length, 0);
});

test("界面改动守卫：消息操作栏隐藏与删除直出、思考降档、正文收窄、侧栏、设置页", () => {
  // 1. 消息操作平时隐藏，点消息切 .acts-on，删除按钮画成「⋯」弹菜单
  assert.match(css, /\.msg > \.msg-acts\{[^}]*visibility:hidden[^}]*opacity:0/);
  assert.match(css, /\.msg\.acts-on > \.msg-acts,\.msg:focus-within > \.msg-acts\{[^}]*visibility:visible[^}]*opacity:1/);
  // 删除直接是第一层的垃圾桶按钮（不再收进只有一项的「⋯」菜单），误点靠 deleteMsg 的 confirm 兜底
  assert.match(src02, /const delBtn = \(\) => actBtn\("del", t\("删除"\)\);/);
  assert.doesNotMatch(src02 + src03, /delMenu/);
  assert.match(src03, /if \(!confirm\(which === "user"/);
  assert.match(src03, /msg\.classList\.toggle\("acts-on"\)/);

  // 2. 思考正文降档到 12px / --fg3
  assert.match(css, /\.think \.think-body\{[^}]*font-size:12px;line-height:1\.65;color:var\(--fg3\)/);
  assert.match(css, /#chat \.think \.think-body\{font-size:calc\(var\(--fs-chat\)\*\.828\)\}/);

  // 3. 正文宽度：--chat-w（640px 随字号联动）是下限，大屏按 61.8vw 放宽，最多 +220px
  assert.match(css, /--chat-w:640px/);
  assert.match(css, /:root\{--col:clamp\(var\(--chat-w,640px\),61\.8vw,calc\(var\(--chat-w,640px\) \+ 220px\)\)\}/);

  // 4. 侧边栏：去掉 nav-badge 渲染、绿点放标题右边、长按提示记住 cc.srHintSeen 且全折叠隐藏
  assert.doesNotMatch(src13, /class="nav-badge"/);
  assert.match(src13, /<span>\$\{esc\(x\.title\)\}<\/span>\$\{ask\.has\(x\.id\)/);
  assert.match(src13, /localStorage\.getItem\("cc\.srHintSeen"\)/);
  assert.match(src13, /!hintSeen && anyOpen/);

  // 5. 设置页：说明不再单行截断、下拉去掉 CLI：、#upd-last 挪进自动更新 .sl
  assert.doesNotMatch(css, /#set-ov \.sl p\.clamp:not\(\.open\)\{[^}]*text-overflow:ellipsis/);
  assert.match(css, /\.sl p\.clamp\{max-height:none;overflow:visible/);
  assert.match(html, /<option value="stable">stable<\/option>/);
  assert.match(html, /<option value="pinned" data-i18n>固定版本…<\/option>/);
  assert.match(html, /<b data-i18n>自动更新<\/b><p class="clamp"[^>]*>[^<]*<\/p><div class="tiny" id="upd-last"><\/div>/);
  assert.match(src10, /t\("固定 \{v\}", \{ v: st\.pin \}\) : t\("固定版本…"\)/);
  assert.match(src10, /\$\("upd-last"\)\.classList\.toggle\("checking", !!st\.checking\)/);

  // 6. 工具行：↗ 平时隐藏、单步成功不打 ✓、全局运行中转圈
  assert.match(css, /\.tool:not\(\.open\) > \.tool-head > \.tool-open\{display:none\}/);
  assert.match(css, /\.tool-head > \.tool-state\.ok\{display:none\}/);
  assert.match(css, /\.tool-state\.run::before\{/);
});
