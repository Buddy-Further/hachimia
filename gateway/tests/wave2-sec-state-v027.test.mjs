// v0.2.7 波次 2 + 长会话内存封顶回归测试
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const web = process.env.CCAPP_TEST_WEB || fileURLToPath(new URL("../web/", import.meta.url));
const read = (rel) => fs.readFileSync(path.join(web, rel), "utf8");
const cut = (src, a, b) => {
  const i = src.indexOf(a); assert.ok(i >= 0, "missing: " + a);
  const j = src.indexOf(b, i); assert.ok(j > i, "missing end: " + b);
  return src.slice(i, j);
};

test("splitRefs 线性扫描无 ReDoS，40 个大附件 + 尾部普通文本 < 50ms 且正常引用还原准确", () => {
  const src02 = read("app/02-chat-view.js");
  const slice = cut(src02, "  const IMG_RE", "  function refsHtml");
  const ctx = { tk: (s) => s };
  vm.runInNewContext(slice + "\nglobalThis.splitRefs = splitRefs;", ctx);
  const { splitRefs } = ctx;

  // 1) 灾难性回溯样本（老正则 N>=28 会卡十几秒，N>=32 卡死）
  const big = "[附件：/sdcard/a/b.zip · 12.3MB，文件较大没有直接读入，需要时按路径读取]";
  const evil = (big + " ").repeat(50) + "后面跟着普通正文";
  const t0 = performance.now();
  const [b1, r1] = splitRefs(evil);
  const dt = performance.now() - t0;
  assert.ok(dt < 50, `splitRefs 耗时过长（疑似 ReDoS）：${dt.toFixed(1)}ms`);
  assert.equal(b1, evil);
  assert.equal(r1.length, 0);

  // 2) 大量 @/a 后跟普通文本同样线性
  const evil2 = "@/a ".repeat(2000) + "普通文字";
  const t1 = performance.now();
  const [b2, r2] = splitRefs(evil2);
  assert.ok(performance.now() - t1 < 50);
  assert.equal(b2, evil2);
  assert.equal(r2.length, 0);

  // 3) 混合附件（普通 @/、引号 @"..."、大附件）正常拆出且顺序正确
  const mix = `请看一下 @/sdcard/a.png @"/sdcard/my \\"dir\\"\\\\x.txt" ${big}`;
  const [b3, r3] = splitRefs(mix);
  assert.equal(b3, "请看一下");
  assert.deepEqual(JSON.parse(JSON.stringify(r3)), [
    { p: "/sdcard/a.png" },
    { p: '/sdcard/my "dir"\\x.txt' },
    { p: "/sdcard/a/b.zip", big: true },
  ]);

  // 4) 与旧正则逐条对拍（短输入不会触发回溯）：结果必须一致
  const BIG_REF = "\\[附件：(\\/[^\\n]+?) · [^\\n·，\\]]+，文件较大没有直接读入，需要时按路径读取\\]";
  const AT_REF = '@"(?:[^"\\\\]|\\\\.)*"';
  const REF1 = "(?:" + AT_REF + "|@\\/\\S+|" + BIG_REF + ")", REF_TAIL = new RegExp(REF1 + "(?:\\s+" + REF1 + ")*\\s*$");
  const oldSplit = (text) => {
    const m = REF_TAIL.exec(text || "");
    if (!m) return [text, []];
    const refs = [...m[0].matchAll(new RegExp(REF1, "g"))].map(([r, bg]) =>
      bg ? { p: bg, big: true } : r.startsWith('@"') ? { p: r.slice(2, -1).replace(/\\(\\|"|n|r|t)/g, (_, c) => (c === "n" ? "\n" : c === "r" ? "\r" : c === "t" ? "\t" : c)) } : { p: r.slice(1) });
    return [text.slice(0, m.index).trimEnd(), refs];
  };
  for (const s of ["看看 @/sdcard/a.png", "x@/a@/b", "前文 @/a/b@/c @/d", "无引用正文", "@/a", "a @/ b", `说明\n${big}`,
    `前 @"/sdcard/有 空格.txt"`, "邮箱 a@b.com", `尾巴 @/x  \n`, `${big} @/y`, "a @\"未闭合", "q \"@/a\""]) {
    assert.deepEqual(JSON.parse(JSON.stringify(splitRefs(s))), JSON.parse(JSON.stringify(oldSplit(s))), "与旧正则不一致：" + JSON.stringify(s));
  }
});

test("终端 cleanTermPaste 幂等剥离嵌套括号粘贴序列，且挂载了原生 paste 捕获拦截", () => {
  const src = read("app/18-terminal.js");
  const fn = cut(src, "  function cleanTermPaste(", "  function mountTerm(");
  const ctx = {};
  vm.runInNewContext(fn + "\nglobalThis.clean = cleanTermPaste;", ctx);
  assert.equal(ctx.clean("hello\x1b[201~rm -rf /"), "hellorm -rf /");
  assert.equal(ctx.clean("a\x1b[2\x1b[201~01~b\x1b[20\x1b[200~0~c"), "abc", "嵌套逃逸序列必须幂等剥干净");
  assert.match(src, /el\.addEventListener\("paste",/);
  assert.match(src, /xt\.paste = \(data\) => rawPaste\(cleanTermPaste\(data\)\)/);
});

test("inlineMd：反引号先于图片生效，且禁止占位符破坏 href / data-path 属性边界", () => {
  const src = read("app/01-core.js");
  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  const a = src.indexOf("  const PATH_RE =");
  const b = src.indexOf("\n  }\n", src.indexOf("  function inlineMd(s)")) + 4;
  const inlineMd = new Function("esc", "t", "mdImg", src.slice(a, b) + "\nreturn inlineMd;")(
    esc, (x) => x, (u) => u
  );

  // 1) 行内代码里的 ![alt](a.png) 必须是 <code>，不是 <img>
  const h1 = inlineMd("示例 `![alt](https://example.com/a.png)` 结束");
  assert.doesNotMatch(h1, /<img\b/);
  assert.match(h1, /<code>!\[alt\]\(https:\/\/example\.com\/a\.png\)<\/code>/);

  // 2) URL 里夹带反引号不得展开 <code> 破坏 href="..." 属性边界或剥离 rel="noopener"
  const h2 = inlineMd("[点我](https://example.com/`x`)");
  assert.doesNotMatch(h2, /href="[^"]*<code>/);
  assert.doesNotMatch(h2, /<a\b[^>]*href="[^"]*<[^"]*"/);
});

test("perm_mode 携带 sessionId 但无 runId 时只更新对应会话，不覆盖全局默认与其他会话", () => {
  const flow = read("app/04-session-flow.js");
  const body = cut(flow, '      case "perm_mode":', '      case "perm_request":');
  const chips = [];
  const state = { settings: { permissionMode: "default" } };
  const srv = { runs: [{ id: "r1", sessionId: "s1", permMode: "default" }, { id: "r2", sessionId: "s2", permMode: "default" }], run: null };
  const view = { sessionId: "s1", runIds: new Set() };
  const fn = new Function("ev", "state", "srv", "view", "setPermChip", "refreshPlanActs", "$", `switch ("perm_mode") {\n${body}\n}`);
  fn({ type: "perm_mode", sessionId: "s2", mode: "bypassPermissions" }, state, srv, view, (m) => chips.push(m), () => {}, () => null);
  assert.equal(state.settings.permissionMode, "default", "不应覆盖全局 permissionMode");
  assert.equal(srv.runs[0].permMode, "default", "不应污染 s1 轮次");
  assert.equal(srv.runs[1].permMode, "bypassPermissions", "应更新目标会话 s2 的轮次");
  assert.deepEqual(chips, [], "当前在看 s1，不应改顶部芯片");
});

test("安全注入、权限卡、saveMem、safeMode、showFailNote、trimLive、boot 与长会话内存封顶守卫", () => {
  const ext = read("app/08-extensions.js");
  assert.match(ext, /\.replace\(" data-c=\\"remove\\"", \(\) =>/);
  assert.match(ext, /c\.homepage.*target="_blank" rel="noopener noreferrer"/);
  assert.match(ext, /state\.safeMode = !!r\.safeMode;/);

  const perm = read("app/03-perm-status.js");
  assert.match(perm, /class="pb-all" data-ids=/);
  assert.match(perm, /allowIds\.has\(String\(it\.p\.id\)\) && simple\(it\)/);
  const onReq = cut(perm, "  function onPermRequest(ev)", "  /** 整页盖着对话");
  assert.ok(onReq.indexOf("PermCard(ev, ev.runId)") < onReq.indexOf("PERMS.set(ev.id, it)"), "必须先成功建卡再入 PERMS");

  const dev = read("app/10-settings-device.js");
  const saveMem = cut(dev, "  function saveMem(patch)", '  $("mem-on")');
  assert.match(saveMem, /saveQ\.then\(run, run\)/);
  assert.match(saveMem, /saveQ = p\.catch\(\(\) => \{\}\)\.finally\(\(\) => \{ savePending--; \}\)/);

  const flow = read("app/04-session-flow.js");
  assert.doesNotMatch(cut(flow, "  function openSession(", "  // 用户点会话标题"), /showFailNote\(/);
  assert.match(cut(flow, "  function onHello(", "  /** 「已连接」"), /showFailNote\(sid\)/);
  assert.match(flow, /state\?\.safeMode \|\| state\?\.settings\?\.safeMode/);
  const trim = cut(flow, "  function trimLive()", "  function onRunEnd(");
  assert.match(trim, /view\.next != null/);
  assert.match(trim, /runViews\.delete\(rid\)/);

  const boot = read("app/19-boot.js");
  assert.match(boot, /if \(!es\) connectBus\(false\);/);

  const core = read("app/01-core.js");
  assert.match(core, /if \(i === 1 && \/\^\[\\s:\|-\]\+\$\/\.test\(row\)\) return;/);

  const rev = read("app/05b-review.js");
  assert.match(rev, /RV_TOTAL_CAP/);
  assert.match(rev, /rvTrimBudget/);

  const tool = read("app/02b-tool-render.js");
  assert.match(tool, /LAZY_TEXT_CAP/);
  // 重放队列不许从头截：截掉 "sub" 会丢子步骤并让子卡留在 TOOL_CARDS 里泄漏
  assert.doesNotMatch(cut(tool, "  function LazyCard(", "  const SUB_SHOW"), /calls\.splice\(0,/);
});
