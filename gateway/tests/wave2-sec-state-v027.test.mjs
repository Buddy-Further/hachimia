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

  const tool = read("app/02b-tool-render.js");
  assert.match(tool, /LAZY_TEXT_CAP/);
  // 重放队列不许从头截：截掉 "sub" 会丢子步骤并让子卡留在 TOOL_CARDS 里泄漏
  assert.doesNotMatch(cut(tool, "  function LazyCard(", "  const SUB_SHOW"), /calls\.splice\(0,/);
});

test("终端 cleanTermPaste 幂等剥离 8-bit C1 与混合嵌套 7-bit/8-bit 序列", () => {
  const src = read("app/18-terminal.js");
  const fn = cut(src, "  function cleanTermPaste(", "  function mountTerm(");
  const ctx = {};
  vm.runInNewContext(fn + "\nglobalThis.clean = cleanTermPaste;", ctx);

  const cases = [
    ["\x9b201~rm -rf /", "rm -rf /"],
    ["\x9b200~echo hi\x9b201~", "echo hi"],
    ["\x9b20\x1b[201~1~", ""],
    ["a\x1b[2\x9b201~01~b\x9b20\x1b[200~0~c", "abc"],
    ["x\x1b[20\x9b200~1~y\x9b2\x1b[200~01~z", "xyz"],
  ];
  for (const [raw, expected] of cases) {
    const once = ctx.clean(raw);
    assert.equal(once, expected, `初次剥离不符: ${JSON.stringify(raw)}`);
    assert.equal(ctx.clean(once), once, `幂等性不满足: ${JSON.stringify(raw)}`);
  }
});

test("draftFallbackNew：清理死会话草稿并递增 draftEpoch，非空不覆盖、空时接回 '' 草稿与活 lost 槽", () => {
  const src = read("app/05-composer.js");
  const normSlice = cut(src, "  function normAtt(a) {", "  try { const a = JSON.parse");
  const draftSlice = cut(src, '  const DRAFTS_KEY = "cc.drafts";', "  // 新会话（还没有会话号）的草稿");

  const makeHarness = (initialDrafts, initialInput = "", initialAtt = []) => {
    const store = new Map([["cc.drafts", JSON.stringify(initialDrafts)]]);
    const inputEl = { value: initialInput };
    const state = { attachments: initialAtt.slice() };
    const calls = { render: 0, grow: 0, offers: [] };
    const ctx = {
      localStorage: {
        getItem: (k) => (store.has(k) ? store.get(k) : null),
        setItem: (k, v) => store.set(k, String(v)),
      },
      inputEl,
      state,
      renderAttachments: () => { calls.render++; },
      autoGrow: () => { calls.grow++; },
      draftOffer: (text, opt) => { calls.offers.push({ text, opt }); },
      shareDone: () => {},
      toast: () => {},
      t: (s) => s,
    };
    vm.runInNewContext(
      "let draftLast = \"\", draftStash = \"\", draftStashOpt = null;\n" +
        normSlice + "\n" + draftSlice +
        "\nglobalThis.draftFallbackNew = draftFallbackNew;" +
        "\nglobalThis.getEpoch = () => draftEpoch;" +
        "\nglobalThis.getDraftLast = () => draftLast;",
      ctx
    );
    return {
      ctx,
      inputEl,
      state,
      calls,
      readDrafts: () => JSON.parse(store.get("cc.drafts") || "{}"),
    };
  };

  // 1) 输入框已有草稿文本：不覆盖，仅清死键并递增 draftEpoch
  const h1 = makeHarness(
    { dead1: { text: "old dead", att: [], at: 1 }, "": { text: "new blank", att: [], at: 2 }, keep: { text: "k", att: [], at: 3 } },
    "unsaved typing"
  );
  const ep1 = h1.ctx.getEpoch();
  h1.ctx.draftFallbackNew("dead1");
  assert.equal(h1.ctx.getEpoch(), ep1 + 1);
  assert.equal(h1.inputEl.value, "unsaved typing");
  assert.equal(h1.calls.render, 0);
  const d1 = h1.readDrafts();
  assert.equal(d1.dead1, undefined);
  assert.equal(d1[""].text, "unsaved typing");
  assert.equal(d1.keep.text, "k");

  // 2) 输入框为空但已有附件：同样不覆盖
  const h2 = makeHarness(
    { dead2: { text: "dead", att: [], at: 1 }, "": { text: "should not overwrite", att: [], at: 2 } },
    "   ",
    [{ path: "/tmp/keep.png", name: "keep.png", kind: "image", size: 42 }]
  );
  h2.ctx.draftFallbackNew("dead2");
  assert.equal(h2.inputEl.value, "   ");
  assert.equal(h2.state.attachments.length, 1);
  assert.equal(h2.state.attachments[0].path, "/tmp/keep.png");
  assert.equal(h2.readDrafts().dead2, undefined);

  // 3) 输入框与附件都空、且 all[""] 有草稿：接回输入框、清空 all[""]、更新 draftLast
  const h3 = makeHarness(
    {
      dead3: { text: "dead", att: [], at: 1 },
      "": { text: "blank draft", att: [{ path: "/tmp/a.txt", size: 7 }], at: 10 },
    },
    ""
  );
  h3.ctx.draftFallbackNew("dead3");
  assert.equal(h3.inputEl.value, "blank draft");
  assert.equal(h3.ctx.getDraftLast(), "blank draft");
  assert.equal(h3.state.attachments.length, 1);
  assert.equal(h3.state.attachments[0].path, "/tmp/a.txt");
  assert.equal(h3.calls.render, 1);
  assert.equal(h3.calls.grow, 1);
  assert.equal(h3.calls.offers.length, 0);
  const d3 = h3.readDrafts();
  assert.equal(d3.dead3, undefined);
  assert.equal(d3[""], undefined);

  // 4) 输入框空、all[""] 含未过期 lost 槽：仅保留 lost 槽并触发 draftOfferLost
  const now = Date.now();
  const h4 = makeHarness(
    {
      dead4: { text: "dead", att: [], at: 1 },
      "": {
        text: "",
        att: [],
        at: now,
        lost: { text: "lost msg", att: [{ path: "/tmp/l.txt", size: 3 }], at: now, idem: "idem-1" },
      },
    },
    ""
  );
  h4.ctx.draftFallbackNew("dead4");
  const d4 = h4.readDrafts();
  assert.equal(d4.dead4, undefined);
  assert.equal(d4[""].text, "");
  assert.deepEqual(d4[""].att, []);
  assert.equal(d4[""].lost.text, "lost msg");
  assert.equal(h4.calls.offers.length, 1);
  assert.equal(h4.calls.offers[0].text, "lost msg");
  assert.equal(h4.calls.offers[0].opt.idem, "idem-1");
});

test("docx-worker.js DOCX_HTML_MAX (48 MiB)：恰好 48 MiB 成功，48 MiB + 1 拒绝并返回 tooBig", async () => {
  const src = read("office/docx-worker.js");
  const posted = [];
  let nextHtml = "";
  const selfObj = {
    mammoth: {
      convertToHtml: async () => ({ value: nextHtml }),
    },
    postMessage: (msg) => posted.push(msg),
  };
  const ctx = {
    self: selfObj,
    importScripts: () => {},
    ArrayBuffer,
    Uint8Array,
    DataView,
    Number,
    Error,
    String,
  };
  vm.runInNewContext(src, ctx);

  const LIMIT = 48 * 1024 * 1024;
  nextHtml = "a".repeat(LIMIT);
  await ctx.self.onmessage({ data: { id: 1, op: "convert", buffer: new ArrayBuffer(16) } });
  assert.equal(posted.length, 1);
  assert.equal(posted[0].id, 1);
  assert.equal(posted[0].error, undefined);
  assert.equal(posted[0].value.html.length, LIMIT);

  nextHtml = "a".repeat(LIMIT + 1);
  await ctx.self.onmessage({ data: { id: 2, op: "convert", buffer: new ArrayBuffer(16) } });
  assert.equal(posted.length, 2);
  assert.equal(posted[1].id, 2);
  assert.equal(posted[1].value, undefined);
  assert.equal(posted[1].error?.code, "tooBig");
});

test("detachRun：在 remove 前对 rv.av.msgEl 与所有 .msg[data-run] 调用 dropCards，且无 dropCards 时安全跳过", () => {
  const flow = read("app/04-session-flow.js");
  const slice = cut(flow, "  function detachRun(runId) {", "  function pickViewRun() {");

  const runScenario = (withDropCards) => {
    const events = [];
    const avMsgEl = { id: "av-msg" };
    const m1 = { id: "m1", remove: () => events.push(["remove", m1]) };
    const m2 = { id: "m2", remove: () => events.push(["remove", m2]) };
    const permEl = { remove: () => events.push(["removePerm"]) };
    let queriedSel = null;

    const view = {
      runIds: new Set(["r1", "r2"]),
      cidRuns: new Map([["c1", "r1"], ["c2", "r2"]]),
      cids: new Set(["c1", "c2"]),
    };
    const runViews = new Map([
      ["r1", {
        timer: { stop: () => events.push(["timerStop"]) },
        av: { msgEl: avMsgEl, remove: () => events.push(["remove", avMsgEl]) },
      }],
    ]);
    const PERMS = new Map([
      ["p1", { runId: "r1", el: permEl }],
      ["p2", { runId: "r2", el: { remove: () => events.push(["removeOtherPerm"]) } }],
    ]);
    const srv = { run: { id: "r1" } };

    const ctx = {
      view,
      runViews,
      PERMS,
      srv,
      CSS: { escape: (s) => String(s) },
      chatEl: {
        querySelectorAll: (sel) => {
          queriedSel = sel;
          return [m1, m2];
        },
      },
      pickViewRun: () => events.push(["pickViewRun"]),
      syncCtxPhase: () => events.push(["syncCtxPhase"]),
      renderPermBar: () => events.push(["renderPermBar"]),
      renderRunStrip: () => events.push(["renderRunStrip"]),
      renderQueue: () => events.push(["renderQueue"]),
      syncInterject: () => events.push(["syncInterject"]),
      loadSessions: () => events.push(["loadSessions"]),
    };
    if (withDropCards) ctx.dropCards = (el) => events.push(["dropCards", el]);

    vm.runInNewContext(slice + "\nglobalThis.detachRun = detachRun;", ctx);
    ctx.detachRun("r1");
    return { events, queriedSel, view, runViews, PERMS, srv, avMsgEl, m1, m2 };
  };

  // 1) 存在 dropCards：必须在每次 remove() 之前按顺序调用 dropCards
  const rWith = runScenario(true);
  assert.equal(rWith.queriedSel, '.msg[data-run="r1"]');
  assert.equal(rWith.view.runIds.has("r1"), false);
  assert.equal(rWith.view.runIds.has("r2"), true);
  assert.equal(rWith.view.cidRuns.has("c1"), false);
  assert.equal(rWith.view.cids.has("c1"), false);
  assert.equal(rWith.view.cids.has("c2"), true);
  assert.equal(rWith.runViews.has("r1"), false);
  assert.equal(rWith.PERMS.has("p1"), false);
  assert.equal(rWith.PERMS.has("p2"), true);

  const idxDropAv = rWith.events.findIndex(([k, el]) => k === "dropCards" && el === rWith.avMsgEl);
  const idxRemAv = rWith.events.findIndex(([k, el]) => k === "remove" && el === rWith.avMsgEl);
  const idxDropM1 = rWith.events.findIndex(([k, el]) => k === "dropCards" && el === rWith.m1);
  const idxRemM1 = rWith.events.findIndex(([k, el]) => k === "remove" && el === rWith.m1);
  const idxDropM2 = rWith.events.findIndex(([k, el]) => k === "dropCards" && el === rWith.m2);
  const idxRemM2 = rWith.events.findIndex(([k, el]) => k === "remove" && el === rWith.m2);

  assert.ok(idxDropAv >= 0 && idxDropAv < idxRemAv, "rv.av.msgEl 必须先 dropCards 再 remove");
  assert.ok(idxDropM1 >= 0 && idxDropM1 < idxRemM1, "m1 必须先 dropCards 再 remove");
  assert.ok(idxDropM2 >= 0 && idxDropM2 < idxRemM2, "m2 必须先 dropCards 再 remove");

  // 2) 未定义 dropCards：typeof dropCards === "function" 守卫保护，正常移除且不抛错
  const rWithout = runScenario(false);
  assert.ok(rWithout.events.some(([k, el]) => k === "remove" && el === rWithout.avMsgEl));
  assert.ok(rWithout.events.some(([k, el]) => k === "remove" && el === rWithout.m1));
  assert.ok(rWithout.events.some(([k, el]) => k === "remove" && el === rWithout.m2));
});
