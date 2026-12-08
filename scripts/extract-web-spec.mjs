#!/usr/bin/env node
// extract-web-spec.mjs —— 用本机无头 Chromium 跑「全要素测试会话（Kitchen-Sink）」，
// 直接通过 getComputedStyle + getBoundingClientRect 导出 Web 端最终生效的真值表 web-spec.json 及基准图。
// 用法：node scripts/extract-web-spec.mjs [输出目录] [--skin=qiusuo] [--theme=light] [--width=420]
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { startFrontendPerfServer } from "../gateway/tests/fixtures/frontend-perf-server.mjs";

const args = process.argv.slice(2);
const opt = (prefix, fallback) => {
  const hit = args.find((a) => a.startsWith(prefix));
  return hit ? hit.slice(prefix.length) : fallback;
};
const pos = args.filter((a) => !a.startsWith("--"));
const OUT = path.resolve(pos[0] || "shots/parity");
const SKIN = opt("--skin=", "qiusuo");
const THEME = opt("--theme=", "light");
const WIDTH = Number(opt("--width=", "420")) || 420;
const HEIGHT = Number(opt("--height=", "880")) || 880;
const PREF_PREFIX = { native: "", qiusuo: "qs-", zhuyue: "zy-", goucheng: "gc-", shise: "ss-" }[SKIN] ?? "qs-";
const PREF = PREF_PREFIX + THEME;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function until(fn, label, timeout = 20000) {
  const end = Date.now() + timeout;
  let v;
  while (Date.now() < end) {
    v = await fn();
    if (v) return v;
    await sleep(40);
  }
  throw new Error("Timeout: " + label);
}

class CDP {
  constructor(ws) {
    this.ws = ws;
    this.seq = 0;
    this.pending = new Map();
    this.handlers = new Map();
    ws.addEventListener("message", ({ data }) => {
      const m = JSON.parse(data);
      if (m.id) {
        const p = this.pending.get(m.id);
        if (!p) return;
        this.pending.delete(m.id);
        m.error ? p.reject(new Error(m.method + ": " + m.error.message)) : p.resolve(m.result);
      } else {
        for (const fn of this.handlers.get(m.method) || []) fn(m.params);
      }
    });
  }
  on(t, fn) {
    const l = this.handlers.get(t) || [];
    l.push(fn);
    this.handlers.set(t, l);
  }
  call(method, params = {}) {
    const id = ++this.seq;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject, method });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  async eval(expression) {
    const r = await this.call("Runtime.evaluate", {
      expression,
      awaitPromise: true,
      returnByValue: true,
      userGesture: true,
    });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result?.value;
  }
}

const READ_OUT =
  "Showing lines 1-6 of 42\n1: package ha.chi.mia;\n2: public final class Demo {\n3:   int x = 1;\n4: }\n";
const SHELL_OUT =
  "Command exited with code 0.\n\nCommand output:\nBuilt /data/user/0/ha.chi.mia/files/home/workspace/hachimia/dist/hachimia-dev.apk\n";

function injectKitchenSink(READ_OUT, SHELL_OUT) {
  const sid = __cc.view.sessionId;
  const run = "parity-run-1";
  const b = (ev) => __cc.bus({ runId: run, sessionId: sid, ...ev });

  // 1) Normal turn: thinking -> multi-tool group (update_steps, 3x read_file batch, edit_file diff, run_command) -> markdown answer (heading, list, blockquote, code block, table, hr)
  b({ type: "run_start", startedAt: Date.now() - 69000, text: "帮我检查全要素界面排版是否对齐 Web" });
  b({ type: "thinking", text: "先读取三个核心文件，确认样式层叠规则，再做最小改动并验证。" });
  b({
    type: "tool_use",
    id: run + "-steps",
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
  });
  b({ type: "tool_result", id: run + "-steps", ok: true, text: "OK" });
  for (const f of ["01-core.js", "02b-tool-render.js", "13-nav-menus.js"]) {
    b({
      type: "tool_use",
      id: run + "-r-" + f,
      name: "read_file",
      input: { Path: "/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/app/" + f, StartLine: 1, EndLine: 40 },
    });
    b({ type: "tool_result", id: run + "-r-" + f, ok: true, text: READ_OUT });
  }
  b({
    type: "tool_use",
    id: run + "-edit",
    name: "edit_file",
    input: {
      Path: "/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css",
      Target: "width: 38px;\nheight: 38px;",
      Replacement: "width: 34px;\nheight: 34px;",
    },
  });
  b({ type: "tool_result", id: run + "-edit", ok: true, text: "Edited successfully" });
  b({
    type: "tool_use",
    id: run + "-cmd",
    name: "run_command",
    input: { CommandLine: "node scripts/native-lint.mjs", toolSummary: "运行原生 lint 门禁" },
  });
  b({ type: "tool_result", id: run + "-cmd", ok: true, text: SHELL_OUT });
  b({
    type: "assistant_text",
    text:
      "### 排版对齐摘要\n\n" +
      "已完成第一轮检查，详情见 `style.css` 和 [ui-blocks.js](file:///tmp/ui-blocks.js)：\n\n" +
      "- 左栏导航下方无横线，折叠分组隐藏全部条目\n" +
      "- 输入胶囊高度 `48px`、发送键 `34px`\n\n" +
      "> 所有皮肤边框均按 1px 细线对齐，不加多余阴影。\n\n" +
      "```java\nint borderPx = theme.hairlinePx();\n```\n\n" +
      "| 项目 | Web | 原生 |\n| --- | --- | --- |\n| 胶囊高 | 48px | 48dp |\n| 发送键 | 34px | 34dp |\n\n" +
      "---\n\n" +
      "以上为对照基准。",
  });
  b({ type: "run_end", ok: true, endedAt: Date.now() });

  // 2) Single-tool unwrapped turn: update_steps standalone
  const run2 = "parity-run-2";
  const b2 = (ev) => __cc.bus({ runId: run2, sessionId: sid, ...ev });
  b2({ type: "run_start", startedAt: Date.now() - 4200, text: "更新一下进度清单" });
  b2({
    type: "tool_use",
    id: run2 + "-single-steps",
    name: "update_steps",
    input: {
      steps: [
        { status: "done", title: "定位阴影与剩余细节源码位置" },
        { status: "done", title: "移除柔影皮肤脏阴影改干净细边" },
        { status: "done", title: "修复左栏浮卡模型弹窗与工具卡细节" },
        { status: "done", title: "同步单测并跑通全量 6 项门禁" },
        { status: "done", title: "重打双包 APK 并拷入 sdcard/hachimia" },
      ],
    },
  });
  b2({ type: "tool_result", id: run2 + "-single-steps", ok: true, text: "OK" });
  b2({ type: "assistant_text", text: "清单已全部标记完成。" });
  b2({ type: "run_end", ok: true, endedAt: Date.now() });

  return new Promise((res) =>
    requestAnimationFrame(() =>
      requestAnimationFrame(() => {
        // Expand multi-tool group and the update_steps & run_command cards inside it, plus standalone update_steps
        const groups = [...document.querySelectorAll(".tgroup")];
        const multi = groups.find((g) => !g.classList.contains("single"));
        if (multi && !multi.classList.contains("open")) multi.querySelector(".tg-head")?.click();
        if (multi) {
          const cards = [...multi.querySelectorAll(".tool")];
          for (const c of cards) {
            const nm = c.querySelector(".tool-name")?.textContent || "";
            if (nm.includes("更新步骤") || nm.includes("运行") || nm.includes("修改")) {
              if (!c.classList.contains("open")) c.querySelector(".tool-head")?.click();
            }
          }
        }
        const single = groups.find((g) => g.classList.contains("single"));
        const sc = single?.querySelector(".tool");
        if (sc && !sc.classList.contains("open")) sc.querySelector(".tool-head")?.click();
        res(true);
      })
    )
  );
}

function measureSelectorsScript(selectorMap) {
  const num = (v) => {
    const n = parseFloat(v);
    return Number.isFinite(n) ? Math.round(n * 100) / 100 : v;
  };
  const round = (n) => Math.round(n * 100) / 100;
  const rgbToHex = (s) => {
    if (!s) return "";
    const m = /^rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)$/.exec(s.trim());
    if (!m) return s;
    const h = (x) => Number(x).toString(16).padStart(2, "0");
    const hex = "#" + h(m[1]) + h(m[2]) + h(m[3]);
    if (m[4] !== undefined && Number(m[4]) < 1) {
      return hex + "/" + Math.round(Number(m[4]) * 100) + "%";
    }
    return hex;
  };
  const inspect = (el, parentEl) => {
    if (!el) return null;
    const cs = getComputedStyle(el);
    const r = el.getBoundingClientRect();
    const pr = parentEl ? parentEl.getBoundingClientRect() : null;
    const cy = r.top + r.height / 2;
    const pcy = pr ? pr.top + pr.height / 2 : null;
    return {
      tag: el.tagName.toLowerCase(),
      cls: typeof el.className === "string" ? el.className : "",
      visible: cs.display !== "none" && cs.visibility !== "hidden" && r.width > 0 && r.height > 0,
      w: round(r.width),
      h: round(r.height),
      x: round(r.left),
      y: round(r.top),
      cyDeltaFromParent: pcy !== null ? round(cy - pcy) : null,
      pad: [num(cs.paddingTop), num(cs.paddingRight), num(cs.paddingBottom), num(cs.paddingLeft)],
      margin: [num(cs.marginTop), num(cs.marginRight), num(cs.marginBottom), num(cs.marginLeft)],
      borderW: [num(cs.borderTopWidth), num(cs.borderRightWidth), num(cs.borderBottomWidth), num(cs.borderLeftWidth)],
      borderColor: rgbToHex(cs.borderTopColor || cs.borderLeftColor),
      borderLeftColor: rgbToHex(cs.borderLeftColor),
      radius: cs.borderRadius,
      bg: rgbToHex(cs.backgroundColor),
      color: rgbToHex(cs.color),
      fontSize: num(cs.fontSize),
      lineHeight: cs.lineHeight === "normal" ? "normal" : num(cs.lineHeight),
      fontWeight: cs.fontWeight,
      fontFamily: cs.fontFamily.split(",")[0].replace(/['"]/g, "").trim(),
      boxShadow: cs.boxShadow,
      gap: cs.gap,
      text: (el.textContent || "").replace(/\s+/g, " ").trim().slice(0, 80),
    };
  };
  const out = {};
  for (const [key, cfg] of Object.entries(selectorMap)) {
    const sel = typeof cfg === "string" ? cfg : cfg.sel;
    const parentSel = typeof cfg === "string" ? null : cfg.parent;
    const idx = typeof cfg === "string" ? 0 : (cfg.index ?? 0);
    const list = [...document.querySelectorAll(sel)];
    const el = idx < 0 ? list[list.length + idx] : list[idx];
    const pel = parentSel ? document.querySelector(parentSel) : el?.parentElement;
    out[key] = inspect(el, pel);
  }
  return out;
}

await fs.mkdir(OUT, { recursive: true });
const base = process.env.TMPDIR || path.join(os.homedir(), ".cache");
const tmp = await fs.mkdtemp(path.join(base, "web-spec-"));
let fixture, browser, cdp, loads = 0;
const errors = [];

try {
  fixture = await startFrontendPerfServer();
  const profile = path.join(tmp, "p");
  const bin = process.env.CHROMIUM_BIN || "chromium-browser";
  browser = spawn(
    bin,
    [
      "--headless=new", "--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage", "--no-zygote",
      "--remote-debugging-port=0", "--remote-debugging-address=127.0.0.1", "--user-data-dir=" + profile,
      "--no-first-run", "--disable-background-networking", "--disable-component-update", "--disable-sync",
      "--disable-extensions", "--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1",
      "--hide-scrollbars", `--window-size=${WIDTH},${HEIGHT}`, "about:blank",
    ],
    { env: { ...process.env, HOME: tmp, TMPDIR: tmp }, stdio: ["ignore", "ignore", "ignore"], detached: true }
  );

  const port = await until(async () => {
    try {
      return Number((await fs.readFile(path.join(profile, "DevToolsActivePort"), "utf8")).split("\n")[0]);
    } catch {
      return false;
    }
  }, "Chromium startup");

  const targets = await (await fetch("http://127.0.0.1:" + port + "/json/list")).json();
  const ws = new WebSocket(targets.find((t) => t.type === "page").webSocketDebuggerUrl);
  await once(ws, "open");
  cdp = new CDP(ws);
  cdp.on("Runtime.exceptionThrown", ({ exceptionDetails: d }) => errors.push(d.exception?.description || d.text));
  cdp.on("Page.loadEventFired", () => { loads++; });
  cdp.on("Fetch.requestPaused", ({ requestId, request }) => {
    const u = new URL(request.url);
    if (u.origin === fixture.origin || ["data:", "blob:"].includes(u.protocol)) {
      cdp.call("Fetch.continueRequest", { requestId }).catch(() => {});
    } else {
      cdp.call("Fetch.failRequest", { requestId, errorReason: "BlockedByClient" }).catch(() => {});
    }
  });

  await cdp.call("Runtime.enable");
  await cdp.call("Page.enable");
  await cdp.call("Fetch.enable", { patterns: [{ urlPattern: "*", requestStage: "Request" }] });
  await cdp.call("Emulation.setDeviceMetricsOverride", {
    width: WIDTH,
    height: HEIGHT,
    deviceScaleFactor: 2,
    mobile: true,
  });
  await cdp.call("Page.addScriptToEvaluateOnNewDocument", {
    source: `localStorage.setItem("ccapp.lang", "zh"); localStorage.setItem("cc.motion", "off");`,
  });

  const before = loads;
  await cdp.call("Page.navigate", { url: fixture.origin + "/" });
  await until(() => loads > before, "page load");
  await until(() => cdp.eval("!!(window.__cc?.srv.connected && __cc.state.sessions.length)"), "app boot");
  await cdp.eval(`Theme.set(${JSON.stringify(PREF)}); __cc.openSession("synthetic-session-1");`);
  await sleep(500);
  await cdp.eval(`(${injectKitchenSink.toString()})(${JSON.stringify(READ_OUT)}, ${JSON.stringify(SHELL_OUT)})`);
  await sleep(1600);

  // Also inject realistic ctxbar + hint stats so measurements reflect active chat
  await cdp.eval(`
    document.getElementById("stat-chip").textContent = "1m 09s · ↓5.9k tok";
    const m = document.getElementById("chat");
    m.scrollTop = 0;
  `);
  await sleep(150);

  const measure = (map) => cdp.eval(`(${measureSelectorsScript.toString()})(${JSON.stringify(map)})`);
  const spec = {
    meta: { skin: SKIN, theme: THEME, pref: PREF, width: WIDTH, height: HEIGHT, generatedAt: new Date().toISOString() },
    cssVars: await cdp.eval(`(() => {
      const cs = getComputedStyle(document.documentElement);
      const ks = ["--bg","--bg2","--bg3","--bg4","--line","--fg","--fg2","--fg3","--accent","--accent-btn","--on-accent","--tool","--tool-bg","--tool-line","--tool-sep","--code-bg","--input-bg","--panel","--ok","--warn","--err","--fs-chat","--radius"];
      const out = {};
      for (const k of ks) out[k] = cs.getPropertyValue(k).trim();
      return out;
    })()`),
    scenes: {},
  };

  // Scene 1: Main chat chrome + blocks
  spec.scenes.chat = await measure({
    topbar: "#topbar",
    btnMenu: { sel: "#btn-menu", parent: "#topbar" },
    titleBlock: { sel: "#title-block", parent: "#topbar" },
    title: "#title",
    subTitle: "#sub-title",
    btnMore: { sel: "#btn-more", parent: "#topbar" },
    ctxbar: "#ctxbar",
    composer: "#composer",
    composerInner: "#composer-inner",
    btnPlus: { sel: "#btn-plus", parent: "#composer-inner" },
    btnPlusSvg: { sel: "#btn-plus svg", parent: "#btn-plus" },
    input: { sel: "#input", parent: "#composer-inner" },
    btnSend: { sel: "#btn-send", parent: "#composer-inner" },
    btnSendSvg: { sel: "#btn-send svg", parent: "#btn-send" },
    hintRow: "#hint-row",
    modelChipFirst: { sel: "#model-chip .chip", parent: "#hint-row" },
    permChip: { sel: "#perm-chip", parent: "#hint-row" },
    statChip: { sel: "#stat-chip", parent: "#hint-row" },
    userBubble: ".msg.user .bubble",
    asstWho: ".msg.bot .who",
    asstPara: ".msg.bot .txt p",
    asstListLi: ".msg.bot .txt li",
    asstQuote: ".msg.bot .txt blockquote",
    asstCodeCard: ".msg.bot .txt .codebox, .msg.bot .txt pre",
    asstTable: ".msg.bot .txt table",
    asstHr: ".msg.bot .txt hr",
    tgroupMulti: { sel: ".tgroup:not(.single)", index: 0 },
    tgroupHead: { sel: ".tgroup:not(.single) > .tg-head", index: 0 },
    tgroupHeadChev: { sel: ".tgroup:not(.single) > .tg-head .chev", parent: ".tgroup:not(.single) > .tg-head" },
    tgroupHeadCount: { sel: ".tgroup:not(.single) > .tg-head .tg-count", parent: ".tgroup:not(.single) > .tg-head" },
    tgroupHeadSum: { sel: ".tgroup:not(.single) > .tg-head .tg-sum", parent: ".tgroup:not(.single) > .tg-head" },
    tgroupHeadState: { sel: ".tgroup:not(.single) > .tg-head .tool-state", parent: ".tgroup:not(.single) > .tg-head" },
    tgroupBody: { sel: ".tgroup:not(.single) > .tg-body", parent: ".tgroup:not(.single)" },
    tgroupBatchRow: { sel: ".tgroup:not(.single) .tg-run", index: 0 },
    toolCard: { sel: ".tgroup:not(.single) .tool", index: 0 },
    toolHead: { sel: ".tgroup:not(.single) .tool > .tool-head", index: 0 },
    toolHeadChev: { sel: ".tgroup:not(.single) .tool > .tool-head .chev", index: 0 },
    toolHeadIc: { sel: ".tgroup:not(.single) .tool > .tool-head .tool-ic", index: 0 },
    toolHeadName: { sel: ".tgroup:not(.single) .tool > .tool-head .tool-name", index: 0 },
    toolHeadArg: { sel: ".tgroup:not(.single) .tool > .tool-head .tool-arg", index: 0 },
    toolBody: { sel: ".tgroup:not(.single) .tool > .tool-body", index: 0 },
    tstepsBox: ".tool-body .tsteps",
    tstepDone: ".tool-body .tstep.done",
    tstepDoneIc: ".tool-body .tstep.done .tstep-ic",
    tstepInProgress: ".tool-body .tstep.in_progress",
    tstepPending: ".tool-body .tstep.pending",
    tstepSkipped: ".tool-body .tstep.skipped",
    tdiffBox: ".tool-body .tdiff",
    tdiffDel: ".tool-body .tdiff .del",
    tdiffAdd: ".tool-body .tdiff .add",
    singleStepsTool: { sel: ".tgroup.single .tool", index: 0 },
    singleStepsHead: { sel: ".tgroup.single .tool > .tool-head", index: 0 },
    singleStepsBody: { sel: ".tgroup.single .tool > .tool-body", index: 0 },
    msgActs: ".msg-acts",
    msgActBtn: ".msg-acts button",
  });

  // Extra exact geometry checks (gaps between tg-head bottom and tg-body / first child top)
  spec.scenes.geometry = await cdp.eval(`(() => {
    const r = (el) => el ? el.getBoundingClientRect() : null;
    const rnd = (n) => Math.round(n * 100) / 100;
    const head = document.querySelector(".tgroup:not(.single) > .tg-head");
    const body = document.querySelector(".tgroup:not(.single) > .tg-body");
    const firstChild = body?.firstElementChild;
    const secondChild = body?.children?.[1];
    const chev = head?.querySelector(".chev");
    const hr = r(head), br = r(body), fcr = r(firstChild), scr = r(secondChild), cr = r(chev);
    return {
      tgHeadToBodyGap: (hr && br) ? rnd(br.top - hr.bottom) : null,
      tgHeadToFirstChildGap: (hr && fcr) ? rnd(fcr.top - hr.bottom) : null,
      tgBodyLeftToFirstChildLeft: (br && fcr) ? rnd(fcr.left - br.left) : null,
      tgHeadLeftToBodyLeft: (hr && br) ? rnd(br.left - hr.left) : null,
      tgChevCenterXFromHeadLeft: (hr && cr) ? rnd((cr.left + cr.width / 2) - hr.left) : null,
      tgFirstToSecondGap: (fcr && scr) ? rnd(scr.top - fcr.bottom) : null,
      tgChevText: chev?.textContent || "",
      toolChevText: document.querySelector(".tool-head .chev")?.textContent || "",
    };
  })()`);

  const chatShot = await cdp.call("Page.captureScreenshot", { format: "png" });
  await fs.writeFile(path.join(OUT, "web-chat-top.png"), Buffer.from(chatShot.data, "base64"));

  await cdp.eval(`document.getElementById("chat").scrollTop = 1e9;`);
  await sleep(150);
  const chatBotShot = await cdp.call("Page.captureScreenshot", { format: "png" });
  await fs.writeFile(path.join(OUT, "web-chat-bottom.png"), Buffer.from(chatBotShot.data, "base64"));

  // Scene 2: Open left drawer + test folding groups & expanding "更多"
  await cdp.eval(`
    document.getElementById("btn-menu")?.click();
  `);
  await sleep(250);
  spec.scenes.drawerOpen = await measure({
    drawerPanel: ".drawer-panel",
    sideHead: ".side-head",
    sideBrand: ".side-brand",
    sideNew: ".side-new",
    sideNav: ".side-nav",
    navItem: { sel: ".side-nav .nav-item", index: 0 },
    sideRecent: ".side-recent",
    srGroupHeader: { sel: ".sr-g", index: 0 },
    srItem: { sel: ".sr-item", index: 0 },
    srItemActive: ".sr-item.on",
    sideAcct: ".side-acct",
    acctAv: ".acct-av",
    acctTitle: ".acct-txt b",
    acctSub: ".acct-txt small",
  });
  const drawerShot = await cdp.call("Page.captureScreenshot", { format: "png" });
  await fs.writeFile(path.join(OUT, "web-drawer-open.png"), Buffer.from(drawerShot.data, "base64"));

  // Fold first group + expand "更多" and verify active session hides when its group folds
  await cdp.eval(`
    document.querySelector(".sr-g")?.click();
    const moreBtn = [...document.querySelectorAll(".side-nav .nav-item")].find((b) => b.textContent.includes("更多"));
    moreBtn?.click();
  `);
  await sleep(200);
  spec.scenes.drawerFoldedAndMore = await measure({
    sideNav: ".side-nav",
    srGroupFolded: ".sr-g.shut",
    srGroupFoldedBadge: ".sr-g.shut em",
    srItemsRemainingCountProbe: ".sr-item.on",
    navSubItem: { sel: ".nav-sub .nav-item, .side-nav .nav-sub button", index: 0 },
    navCustomize: { sel: ".nav-sub .nav-item, .side-nav .nav-sub button", index: -1 },
  });
  spec.scenes.drawerFoldCheck = await cdp.eval(`(() => ({
    foldedGroups: [...document.querySelectorAll(".sr-g.shut")].map((x) => x.textContent.trim()),
    visibleActiveRows: document.querySelectorAll(".sr-item.on").length,
    moreSubLabels: [...document.querySelectorAll(".nav-sub button, .nav-sub .nav-item")].map((x) => x.textContent.trim()),
  }))()`);
  const drawerFoldShot = await cdp.call("Page.captureScreenshot", { format: "png" });
  await fs.writeFile(path.join(OUT, "web-drawer-folded.png"), Buffer.from(drawerFoldShot.data, "base64"));

  // Close drawer, open model picker
  await cdp.eval(`
    document.querySelector(".drawer-bg")?.click();
  `);
  await sleep(200);
  await cdp.eval(`document.querySelector("#model-chip .chip, #model-chip")?.click();`);
  await sleep(250);
  spec.scenes.modelPopup = await measure({
    popup: "#model-pick .mp-panel",
  });

  await fs.writeFile(path.join(OUT, "web-spec.json"), JSON.stringify(spec, null, 2));
  console.log(JSON.stringify({ ok: true, out: OUT, errors, scenes: Object.keys(spec.scenes) }));
} finally {
  try { if (browser && browser.exitCode === null) process.kill(-browser.pid, "SIGKILL"); } catch {}
  await fixture?.close?.();
  await fs.rm(tmp, { recursive: true, force: true }).catch(() => {});
}
