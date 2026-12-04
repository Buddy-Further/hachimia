// 审计 12-04 · Component 2：侧栏手势状态机、冻屏日志与冷启动白屏自检回归
//  P1-4 关闭拖动第二指不冻住 · P1-5 跟手前停掉弹簧 · P1-6 落定期触屏不留透明遮罩 · P1-7 白屏自愈清 mo-in-rise
//  P2-6 让位期横滑照常拉抽屉 · P2-7 中途变常驻左栏不收起 · P2-8 白屏自检漏检/误报 · P2-9 侧栏可见时不重播滑入 · P3-3 零星防护
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import vm from "node:vm";
import { execFileSync } from "node:child_process";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const WEB = path.join(HERE, "..", "web", "app");
const src19 = fs.readFileSync(path.join(WEB, "19-boot.js"), "utf8");
const src13 = fs.readFileSync(path.join(WEB, "13-nav-menus.js"), "utf8");
const srcUi = fs.readFileSync(path.join(HERE, "..", "gw", "uistore.mjs"), "utf8");

const cut = (src, from, to) => {
  const a = src.indexOf(from);
  const b = src.indexOf(to, a);
  assert.ok(a >= 0 && b > a, `切片边界不存在：${from} -> ${to}`);
  return src.slice(a, b);
};

// ── 抽屉手势沙箱（与 scroll-gesture-v022 同构，补上 MO.stopJs / CCLayout）──
function createDrawerHarness({ motion = false, layout = null } = {}) {
  let now = 1000;
  let nextTid = 1;
  const timers = new Map();
  const setTimeoutFn = (fn, ms = 0) => {
    const id = nextTid++;
    timers.set(id, { id, fn, at: now + Math.max(0, Number(ms) || 0) });
    return id;
  };
  const clearTimeoutFn = (id) => { timers.delete(id); };
  const advance = (ms) => {
    const target = now + ms;
    while (true) {
      let next = null;
      for (const t of timers.values()) {
        if (t.at <= target && (!next || t.at < next.at || (t.at === next.at && t.id < next.id))) next = t;
      }
      if (!next) break;
      timers.delete(next.id);
      now = next.at;
      next.fn();
    }
    now = target;
  };
  const makeClassList = (initial = [], onChange) => {
    const set = new Set(initial);
    return {
      contains: (c) => set.has(c),
      add: (...cs) => { let ch = false; for (const c of cs) if (!set.has(c)) { set.add(c); ch = true; } if (ch && onChange) onChange(); },
      remove: (...cs) => { let ch = false; for (const c of cs) if (set.delete(c)) ch = true; if (ch && onChange) onChange(); },
    };
  };
  const moQueue = [];
  class MockMutationObserver {
    constructor(cb) { this.cb = cb; }
    observe(target) { target._moCallbacks.push(this.cb); }
  }
  const flushMO = () => { while (moQueue.length) moQueue.shift()(); };
  const makeEl = (id, initialClasses = []) => {
    const listeners = new Map();
    const el = {
      id,
      style: { animation: "", transition: "", transform: "", background: "", backdropFilter: "" },
      _moCallbacks: [],
      scrollLeft: 0, scrollWidth: 100, clientWidth: 100, parentElement: null,
      closest: () => null,
      querySelector: (sel) => (sel === ".drawer-panel" ? panel : null),
      getBoundingClientRect: () => ({ width: 300 }),
      addEventListener: (type, fn) => { if (!listeners.has(type)) listeners.set(type, []); listeners.get(type).push(fn); },
      dispatch: (ev) => { for (const fn of listeners.get(ev.type) || []) fn(ev); },
    };
    el.classList = makeClassList(initialClasses, () => { for (const cb of el._moCallbacks) moQueue.push(cb); });
    return el;
  };
  const panel = makeEl("panel");
  const drawerEl = makeEl("drawer", ["hidden"]);
  const chatEl = makeEl("chat");
  const composerEl = makeEl("composer");
  const belowEl = makeEl("wl-below");
  const pagesEl = makeEl("pages", ["hidden"]);
  const body = { tag: "body" };
  const makeTouchTarget = () => ({ scrollLeft: 0, scrollWidth: 100, clientWidth: 100, parentElement: body, closest: () => null });
  const makeTouchEvent = (type, { x = 0, y = 0, cancelable = true, target = makeTouchTarget(), touches } = {}) => {
    const pts = touches ?? (type === "touchend" || type === "touchcancel" ? [] : [{ clientX: x, clientY: y }]);
    const ev = {
      type, cancelable, defaultPrevented: false, preventDefaultCalls: 0, target, touches: pts,
      changedTouches: [{ clientX: x, clientY: y }],
      preventDefault() { ev.preventDefaultCalls++; if (ev.cancelable) ev.defaultPrevented = true; },
    };
    return ev;
  };
  const openDrawerCalls = [], closeDrawerCalls = [], stopJsCalls = [];
  let refreshCalls = 0;
  const refreshDrawerData = () => { refreshCalls++; };
  const openDrawer = (tab = null, sub = null, opts = null) => {
    openDrawerCalls.push({ tab, sub, opts });
    drawerEl._gestureReset?.();
    drawerEl.classList.remove("hidden", "mo-shut");
    flushMO();
    if (!opts?.deferRefresh) refreshDrawerData();
  };
  const closeDrawer = (force = false, fling = false) => {
    closeDrawerCalls.push({ force, fling });
    drawerEl.classList.add("hidden");
    flushMO();
  };
  const elements = { composer: composerEl, "wl-below": belowEl, pages: pagesEl };
  const win = {};
  const box = {
    drawerEl, chatEl,
    $: (id) => elements[id] || null,
    document: { documentElement: { dir: "ltr" }, body, querySelector: () => null },
    window: win,
    MutationObserver: MockMutationObserver,
    OV: { top: () => null },
    MO: { on: () => motion, spring: () => {}, stopJs: (el) => stopJsCalls.push(el.id) },
    openDrawer, closeDrawer, refreshDrawerData,
    getSelection: () => "",
    getComputedStyle: () => ({ overflowX: "visible" }),
    performance: { now: () => now },
    setTimeout: setTimeoutFn, clearTimeout: clearTimeoutFn,
    Math,
  };
  if (layout) { win.CCLayout = layout; box.CCLayout = layout; }
  vm.runInNewContext(cut(src19, "  // ── 竖屏横滑拉出侧栏", "  // 返回键 / 侧滑返回："), box);
  const showDrawer = () => { drawerEl.classList.remove("hidden"); flushMO(); panel.style.transform = ""; };
  return { drawerEl, panel, chatEl, makeTouchEvent, advance, flushMO, showDrawer, openDrawerCalls, closeDrawerCalls, stopJsCalls, refreshCalls: () => refreshCalls };
}
const two = (x, y) => [{ clientX: x, clientY: y }, { clientX: x + 20, clientY: y + 20 }];

test("P1-4：收起拖动中第二指落下（touchstart 先到）按当前位置收口，面板不冻在半路", () => {
  // 慢拖（v 小、没过五分之一）→ 弹回并清行内样式
  const h = createDrawerHarness();
  h.showDrawer();
  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  h.advance(300);
  h.drawerEl.dispatch(h.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  assert.equal(h.panel.style.transform, "translateX(-52px)");
  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { touches: two(200, 300) }));
  h.drawerEl.dispatch(h.makeTouchEvent("touchmove", { touches: two(150, 300) }));
  assert.equal(h.panel.style.transform, "translateX(0)", "第二指后的移动不再跟手，已在回弹");
  h.drawerEl.dispatch(h.makeTouchEvent("touchend", { touches: [{ clientX: 150, clientY: 300 }] }));
  h.drawerEl.dispatch(h.makeTouchEvent("touchend"));
  h.advance(200);
  assert.equal(h.panel.style.transform, "");
  assert.equal(h.panel.style.transition, "");
  assert.equal(h.drawerEl.style.background, "");
  assert.equal(h.closeDrawerCalls.length, 0);

  // 快甩 → 收起
  const f = createDrawerHarness();
  f.showDrawer();
  f.drawerEl.dispatch(f.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  f.drawerEl.dispatch(f.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  f.drawerEl.dispatch(f.makeTouchEvent("touchstart", { touches: two(200, 300) }));
  f.advance(200);
  assert.equal(f.closeDrawerCalls.length, 1);
  assert.equal(f.drawerEl.classList.contains("hidden"), true);
});

test("P1-4：展开拖动中第二指落在侧栏上同样收口（不丢 touchend 也能落定）", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 260, y: 300 }));
  assert.equal(h.openDrawerCalls.length, 1);
  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { touches: two(260, 300) }));
  h.advance(200);
  assert.equal(h.panel.style.transform, "");
  assert.equal(h.drawerEl.style.background, "");
  assert.equal(h.refreshCalls(), 1);
});

test("P1-5：开始跟手（展开 / 收起）前先停掉面板与遮罩上的脚本动画", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 120, y: 300 }));
  assert.deepEqual(h.stopJsCalls, ["panel", "drawer"]);
  const c = createDrawerHarness();
  c.showDrawer();
  c.drawerEl.dispatch(c.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 255, y: 300 }));
  assert.deepEqual(c.stopJsCalls, [], "没过死区不接管、不动动画");
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  assert.deepEqual(c.stopJsCalls, ["panel", "drawer"]);
});

test("P1-6：没拉够缩回（动效关）190ms 落定期内触屏立即收起，不留透明 #drawer 挡触摸", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.advance(300);
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 116, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 116, y: 300 }));
  assert.equal(h.closeDrawerCalls.length, 0);
  h.advance(50);
  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { x: 150, y: 300 }));
  assert.equal(h.closeDrawerCalls.length, 1, "触屏当场收口");
  assert.equal(h.drawerEl.classList.contains("hidden"), true);
  assert.equal(h.drawerEl.style.background, "");
  h.advance(300);
  assert.equal(h.closeDrawerCalls.length, 1, "不重复收起");
  assert.equal(h.refreshCalls(), 0);
});

test("P1-6：推动收起后的落定期（收起 / 弹回）触屏分别立即收起 / 清行内样式", () => {
  // 推过五分之一（动效关）→ 落定期触屏立即 closeDrawer
  const s = createDrawerHarness();
  s.showDrawer();
  s.drawerEl.dispatch(s.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  s.advance(300);
  s.drawerEl.dispatch(s.makeTouchEvent("touchmove", { x: 150, y: 300 }));
  s.drawerEl.dispatch(s.makeTouchEvent("touchend", { x: 150, y: 300 }));
  s.advance(60);
  s.drawerEl.dispatch(s.makeTouchEvent("touchstart", { x: 150, y: 300 }));
  assert.equal(s.closeDrawerCalls.length, 1);
  assert.equal(s.drawerEl.classList.contains("hidden"), true);

  // 没推够 → 弹回期触屏立即 reset
  const b = createDrawerHarness();
  b.showDrawer();
  b.drawerEl.dispatch(b.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  b.advance(300);
  b.drawerEl.dispatch(b.makeTouchEvent("touchmove", { x: 230, y: 300 }));
  b.drawerEl.dispatch(b.makeTouchEvent("touchend", { x: 230, y: 300 }));
  assert.notEqual(b.panel.style.transition, "");
  b.advance(60);
  b.drawerEl.dispatch(b.makeTouchEvent("touchstart", { x: 230, y: 300 }));
  assert.equal(b.panel.style.transition, "");
  assert.equal(b.panel.style.transform, "");
  assert.equal(b.drawerEl.style.background, "");
  assert.equal(b.drawerEl.style.transition, "");
  b.advance(300);
  assert.equal(b.closeDrawerCalls.length, 0);
});

test("P2-6：三栏让位期（expand 不接手）横滑照常拉出抽屉；expand 接手时不开抽屉", () => {
  const rot = createDrawerHarness({ layout: { tier: () => 3, docked: () => false, expand: () => false } });
  rot.chatEl.dispatch(rot.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  rot.chatEl.dispatch(rot.makeTouchEvent("touchmove", { x: 120, y: 300 }));
  assert.equal(rot.openDrawerCalls.length, 1);

  let expanded = 0;
  const wide = createDrawerHarness({ layout: { tier: () => 3, docked: () => false, expand: () => { expanded++; return true; } } });
  wide.chatEl.dispatch(wide.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  const mv = wide.makeTouchEvent("touchmove", { x: 120, y: 300 });
  wide.chatEl.dispatch(mv);
  wide.chatEl.dispatch(wide.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  assert.equal(expanded, 1);
  assert.equal(wide.openDrawerCalls.length, 0);
  assert.equal(mv.preventDefaultCalls, 0);
});

test("P2-7：拖动途中变成常驻左栏：清跟手样式并中止，绝不对常驻栏调收起", () => {
  let docked = false;
  const layout = { tier: () => 1, docked: () => docked, expand: () => false };
  const h = createDrawerHarness({ layout });
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.advance(300);
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 116, y: 300 }));
  assert.notEqual(h.panel.style.transform, "");
  docked = true;
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 118, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 118, y: 300 }));
  h.advance(300);
  assert.equal(h.panel.style.transform, "");
  assert.equal(h.drawerEl.style.background, "");
  assert.equal(h.closeDrawerCalls.length, 0);
  assert.equal(h.refreshCalls(), 1, "常驻栏补一次数据刷新");

  // 收起拖动中途变常驻 / 松手落定期变常驻
  docked = false;
  const c = createDrawerHarness({ layout });
  c.showDrawer();
  c.drawerEl.dispatch(c.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 150, y: 300 }));
  docked = true;
  c.drawerEl.dispatch(c.makeTouchEvent("touchend", { x: 150, y: 300 }));
  c.advance(300);
  assert.equal(c.closeDrawerCalls.length, 0);
  assert.equal(c.panel.style.transform, "");

  docked = false;
  const d = createDrawerHarness({ layout });
  d.showDrawer();
  d.drawerEl.dispatch(d.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  d.advance(300);
  d.drawerEl.dispatch(d.makeTouchEvent("touchmove", { x: 150, y: 300 }));
  d.drawerEl.dispatch(d.makeTouchEvent("touchend", { x: 150, y: 300 }));
  docked = true;
  d.advance(300);
  assert.equal(d.closeDrawerCalls.length, 0, "落定时已常驻：清样式不收起");
  assert.equal(d.panel.style.transform, "");
});

test("P2-7：死区内（<6px）变成常驻左栏：滑出 6px 死区时清掉 g / c 且不改 panel.style.transform", () => {
  // 展开方向（onMove）：touchstart 后仍在 <6px 死区内变 dockedNow() === true
  let docked = false;
  const layout = { tier: () => 1, docked: () => docked, expand: () => false };
  const h = createDrawerHarness({ layout });
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 103, y: 300 }));   // <6px 死区内
  assert.equal(h.openDrawerCalls.length, 0);
  assert.equal(h.panel.style.transform, "");
  docked = true;
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 130, y: 300 }));   // 滑出 6px
  assert.equal(h.openDrawerCalls.length, 0, "dockedNow() 为真不得打开抽屉");
  assert.equal(h.panel.style.transform, "", "不得设置 panel.style.transform");
  assert.deepEqual(h.stopJsCalls, []);
  // 即使随后 docked 变回 false，因 g 已被清为 null，后续移动也不得再触发
  docked = false;
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  assert.equal(h.openDrawerCalls.length, 0);
  assert.equal(h.panel.style.transform, "");

  // 收起方向（drawerEl touchmove）：touchstart 后仍在 <6px 死区内变 dockedNow() === true
  docked = false;
  const c = createDrawerHarness({ layout });
  c.showDrawer();
  c.drawerEl.dispatch(c.makeTouchEvent("touchstart", { x: 260, y: 300 }));
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 257, y: 300 }));   // <6px 死区内
  assert.equal(c.panel.style.transform, "");
  docked = true;
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 200, y: 300 }));   // 滑出 6px
  assert.equal(c.panel.style.transform, "", "dockedNow() 为真不得设置 panel.style.transform");
  assert.equal(c.closeDrawerCalls.length, 0);
  assert.deepEqual(c.stopJsCalls, []);
  // 即使随后 docked 变回 false，因 c 已被清为 null，后续移动也不得再触发
  docked = false;
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 140, y: 300 }));
  assert.equal(c.panel.style.transform, "");
  assert.equal(c.closeDrawerCalls.length, 0);
});

test("P2-9：侧栏可见时 _gestureReset 保持 animation:none，藏起后才还原", () => {
  const h = createDrawerHarness();
  h.showDrawer();
  h.panel.style.animation = "none";
  h.drawerEl._gestureReset();
  assert.equal(h.panel.style.animation, "none");
  h.drawerEl.classList.add("hidden");
  h.flushMO();
  assert.equal(h.panel.style.animation, "");
  h.panel.style.animation = "none";
  h.drawerEl._gestureReset();
  assert.equal(h.panel.style.animation, "", "藏着时照常还原，下次点菜单键有滑入动画");
});

test("P2-9：closeDrawer 收到一半又打开（_moShut）时保持 none，播完藏起后才清空", async () => {
  const makeCl = (init = []) => { const s = new Set(init); return { contains: (c) => s.has(c), add: (...c) => c.forEach((x) => s.add(x)), remove: (...c) => c.forEach((x) => s.delete(x)) }; };
  const anims = [];
  const panel = {
    style: {}, getBoundingClientRect: () => ({ width: 300 }),
    animate() { let res; const a = { finished: new Promise((r) => { res = r; }), cancel() {}, done: () => res() }; anims.push(a); return a; },
  };
  const drawerEl = { style: {}, classList: makeCl(), querySelector: () => panel, animate: () => ({ finished: new Promise(() => {}), cancel() {} }) };
  const box = {
    drawerEl, navEdit: false, renderSideNav() {}, window: {},
    MO: { cancel() {}, on: () => true, stopJs() {}, rtl: () => false },
    document: { documentElement: { classList: { contains: () => false } } },
    getComputedStyle: () => ({ transform: "none", backgroundColor: "rgba(0,0,0,.4)", backdropFilter: "blur(2px)" }),
    Math,
  };
  vm.runInNewContext(cut(src13, "  function closeDrawer(force, fling) {", "  const PAGES = {") + "\nglobalThis.closeDrawer = closeDrawer;", box);
  box.closeDrawer(true);
  assert.equal(panel.style.animation, "none");
  drawerEl._moShut();
  assert.equal(panel.style.animation, "none", "侧栏仍可见：清成空串会重播 mo-drawer");
  assert.equal(panel.style.transform, "");
  box.closeDrawer(true);
  anims.at(-1).done();
  await new Promise((r) => setImmediate(r));
  assert.equal(drawerEl.classList.contains("hidden"), true);
  assert.equal(panel.style.animation, "");
});

// ── 冷启动白屏自检 ──
function coldBox({ metrics, canInspectSeq = null }) {
  const timers = [], cleared = [], rafs = [], stopped = [], logs = [];
  let scrolled = 0, idx = 0, inspectIdx = 0;
  const box = {
    FZ_AT_KEY: "cc.unfrozeAt", FZ_BLANK_TRIED_KEY: "cc.coldBlankTried",
    view: { gen: 3, sessionId: "s1", histOk: true, loading: false },
    curPage: null,
    document: { hidden: false, documentElement: { classList: { contains: () => false } } },
    $: () => ({ classList: { contains: () => true } }),
    histEl: {
      style: { opacity: "0", transform: "translateY(8px)" },
      "_mo_mo-in-rise": 77,
      _cls: new Set(["mo-in-rise"]),
      classList: { remove(c) { box.histEl._cls.delete(c); } },
    },
    chatEl: { scrollTop: 500 },
    MO: { cancel() {}, stopJs: (el) => stopped.push(el) },
    clearTimeout: (id) => cleared.push(id),
    requestAnimationFrame: (fn) => { rafs.push(fn); return rafs.length; },
    scrollDown: () => { scrolled++; },
    measureChatBlank: () => metrics[Math.min(idx++, metrics.length - 1)],
    recordFreezeLog: (why, diag) => logs.push({ why, diag }),
    toastAct() {}, t: (s) => s, Date,
    sessionStorage: { getItem: () => null, setItem() {} },
    window: { CCApp: null, __ccUnfreeze() {} },
    setTimeout: (fn, ms) => { timers.push({ fn, ms }); return timers.length; },
  };
  if (canInspectSeq) box.document = { get hidden() { return !canInspectSeq[Math.min(inspectIdx++, canInspectSeq.length - 1)]; }, documentElement: { classList: { contains: () => false } } };
  vm.runInNewContext(
    cut(src19, "  function inspectChatBlank(m) {", "  function measureChatBlank(") + "\n" +
    cut(src19, "  let coldBlankArmed = true;", "  // ── 滚动冻结脱困") + "\nglobalThis.scheduleColdBlankCheck = scheduleColdBlankCheck;",
    box,
  );
  return { box, timers, cleared, rafs, stopped, logs, scrolled: () => scrolled };
}
const ok = {
  expectedMsgs: 8, msgCount: 8, hasLoading: false, vw: 412, vh: 860, chatH: 680, chatScrollH: 4000, chatTop: 3320,
  histH: 4000, histScrollH: 4000, liveScrollH: 0, chatVis: "visible", histVis: "visible", chatOp: 1, histOp: 1, visCount: 1,
};

test("P1-7：白屏本地自愈清掉 MO.play 挂的 mo-in-rise（定时器 + 类 + 脚本动画），再隔帧轻推 1px 贴底", () => {
  const c = coldBox({ metrics: [{ ...ok, histOp: 0 }, ok] });
  c.box.scheduleColdBlankCheck(3, 8);
  c.timers[0].fn();
  assert.deepEqual(c.cleared, [77]);
  assert.equal(c.box.histEl._cls.has("mo-in-rise"), false);
  assert.equal(c.stopped[0], c.box.histEl);
  assert.equal(c.box.histEl.style.opacity, "");
  assert.equal(c.scrolled(), 1);
  assert.equal(c.rafs.length, 1);
  c.rafs[0]();
  assert.equal(c.box.chatEl.scrollTop, 499, "往上轻推 1px");
  c.rafs[1]();
  assert.equal(c.scrolled(), 2, "下一帧贴回底部");
  c.timers[1].fn();
  assert.equal(c.logs[0].why, "cold_blank_healed");
});

test("P2-8：1.5s 到点时看不了（切后台等）不消耗自检机会，下一次首屏渲染照常再排；同一代不重复排", () => {
  const c = coldBox({ metrics: [ok], canInspectSeq: [false, true] });
  c.box.scheduleColdBlankCheck(3, 8);
  c.box.scheduleColdBlankCheck(3, 8);
  assert.equal(c.timers.length, 1, "同一代在等的不重复排");
  c.timers[0].fn();               // 到点 canInspect 失败
  c.box.scheduleColdBlankCheck(3, 8);
  assert.equal(c.timers.length, 2, "没真查过：仍可再排");
  c.timers[1].fn();               // 这次真查了（正常）
  c.box.scheduleColdBlankCheck(3, 8);
  c.box.view.gen = 4;
  c.box.scheduleColdBlankCheck(4, 8);
  assert.equal(c.timers.length, 2, "真查过一次后不再排");
});

test("P2-8：换代后旧计时器失效不会抢走新一代的自检", () => {
  const c = coldBox({ metrics: [ok] });
  c.box.scheduleColdBlankCheck(3, 8);
  c.box.view.gen = 4;
  c.box.scheduleColdBlankCheck(4, 8);
  assert.equal(c.timers.length, 2);
  c.timers[0].fn();               // gen 3 已过期
  c.box.scheduleColdBlankCheck(4, 8);
  assert.equal(c.timers.length, 2, "gen 4 还在等，不重复排");
  c.timers[1].fn();
  c.box.view.gen = 5;
  c.box.scheduleColdBlankCheck(5, 8);
  assert.equal(c.timers.length, 2);
});

test("P2-8：输入法聚焦或可视高 < 320 时对话区被压扁不报 chat_collapsed", () => {
  const box = {};
  vm.runInNewContext(cut(src19, "  function inspectChatBlank(m) {", "  function measureChatBlank(") + "\nglobalThis.f = inspectChatBlank;", box);
  assert.equal(box.f({ ...ok, chatH: 12 }).reason, "chat_collapsed");
  assert.equal(box.f({ ...ok, chatH: 12, ime: true }).abnormal, false);
  assert.equal(box.f({ ...ok, chatH: 12, vh: 300 }).abnormal, false);
  assert.equal(box.f({ ...ok, ime: true, histOp: 0 }).reason, "invisible_layer", "输入法只豁免压扁，其它异常照报");
});

test("P2-8：measureChatBlank 把 #hist 尾部 .note/.hook-ctx 与 #live 的 .perm 计入可见，并记录输入法聚焦", () => {
  const vis = { getBoundingClientRect: () => ({ top: 100, bottom: 200, height: 100 }) };
  const off = { getBoundingClientRect: () => ({ top: -900, bottom: -800, height: 100 }) };
  function run({ hist, live, active }) {
    const box = {
      chatEl: { getBoundingClientRect: () => ({ top: 0, bottom: 600, height: 600 }), clientHeight: 600, scrollHeight: 3000, scrollTop: 2400 },
      histEl: { getBoundingClientRect: () => ({ height: 3000 }), querySelectorAll: (s) => hist[s] || [], querySelector: () => null, scrollHeight: 3000 },
      liveEl: { querySelectorAll: (s) => live[s] || [], scrollHeight: 0 },
      getComputedStyle: () => ({ visibility: "visible", opacity: "1" }),
      document: { activeElement: active },
      window: { visualViewport: { height: 800, width: 400 }, devicePixelRatio: 2 },
      navigator: { userAgent: "" }, performance: { now: () => 1 }, Math, Number, parseFloat,
    };
    vm.runInNewContext(cut(src19, "  function freezeUaVer() {", "  /** 纯逻辑判断") + cut(src19, "  function measureChatBlank(", "  function recordFreezeLog(") + "\nglobalThis.m = measureChatBlank;", box);
    return box.m(3);
  }
  const a = run({ hist: { ".msg": [off], ".msg, .note, .hook-ctx": [off, vis] }, live: {}, active: { tagName: "TEXTAREA" } });
  assert.equal(a.visCount, 1, "尾部 .note 在视口内");
  assert.equal(a.msgCount, 1);
  assert.equal(a.ime, true);
  const b = run({ hist: { ".msg": [off], ".msg, .note, .hook-ctx": [off] }, live: { ".msg, .note, .perm, #intr-card": [vis] }, active: { tagName: "BODY" } });
  assert.equal(b.visCount, 1, "#live 里的权限卡在视口内");
  assert.equal(b.ime, false);
});

test("P3-3：recordFreezeLog 本地存储抛错不吞网关上报", () => {
  const sent = [];
  const box = {
    FZ_LOG_KEY: "cc.freezeLog",
    localStorage: { getItem() { throw new Error("SecurityError"); }, setItem() { throw new Error("quota"); } },
    fetch: (u, o) => { sent.push({ u, o }); return Promise.resolve(); },
    window: { __touchLog: ["1 touchstart chat"] }, Date, JSON,
  };
  vm.runInNewContext(cut(src19, "  function recordFreezeLog(", "  /** 打包诊断前") + "\nglobalThis.r = recordFreezeLog;", box);
  const e = box.r("manual", { reason: "no_visible_msg" });
  assert.equal(e.why, "manual");
  assert.equal(sent.length, 1);
  assert.equal(sent[0].u, "/api/freeze");
  assert.equal(JSON.parse(sent[0].o.body).diag.reason, "no_visible_msg");
});

test("P3-3：自动冻结判定读 sessionStorage 加 try/catch", () => {
  const det = cut(src19, "    const scroller = (el) => {", "  // ── 竖屏横滑拉出侧栏");
  assert.match(det, /try \{ last = Number\(sessionStorage\.getItem\(FZ_AT\)\) \|\| 0; \} catch \{\}/);
  assert.doesNotMatch(det, /const last = Number\(sessionStorage\.getItem/);
});

test("P3-3：抽屉 touchstart 目标是文本节点时归到父元素再 closest，不抛错", () => {
  const h = createDrawerHarness();
  const parent = { scrollLeft: 0, scrollWidth: 100, clientWidth: 100, parentElement: { tag: "body" }, closest: () => null };
  const text = { nodeType: 3, parentElement: parent };
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300, target: text }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 120, y: 300 }));
  assert.equal(h.openDrawerCalls.length, 1);

  const h2 = createDrawerHarness();
  const inInput = { nodeType: 3, parentElement: { ...parent, closest: (s) => (s.includes("textarea") ? {} : null) } };
  h2.chatEl.dispatch(h2.makeTouchEvent("touchstart", { x: 100, y: 300, target: inInput }));
  h2.chatEl.dispatch(h2.makeTouchEvent("touchmove", { x: 120, y: 300 }));
  assert.equal(h2.openDrawerCalls.length, 0, "输入框里的文字起手不拉侧栏");

  const c = createDrawerHarness();
  c.showDrawer();
  c.drawerEl.dispatch(c.makeTouchEvent("touchstart", { x: 260, y: 300, target: text }));
  c.drawerEl.dispatch(c.makeTouchEvent("touchmove", { x: 200, y: 300 }));
  assert.equal(c.panel.style.transform, "translateX(-52px)");
});

test("P3-3：uistore 保留布尔 hasLoading / ime，拒绝数值槽里的布尔/数组，未知 why 记「未知」", async () => {
  const { sanitizeFreezeEntry, routeUi, readFreezeLog, FREEZE_FILE } = await import("../gw/uistore.mjs");
  const e = sanitizeFreezeEntry({ at: "2026-12-04T06:00:00.000Z", why: "cold_blank", diag: { reason: "stuck_loading", hasLoading: true, ime: false } });
  assert.equal(e.diag.hasLoading, true);
  assert.equal(e.diag.ime, false);
  const bad = sanitizeFreezeEntry({
    why: "cold_blank",
    diag: { reason: "stuck_loading", hasLoading: "yes", ime: 1, vw: false, vh: true, dpr: true, chatOp: [], histOp: false },
  });
  assert.equal("hasLoading" in bad.diag, false);
  assert.equal("ime" in bad.diag, false);
  assert.equal("vw" in bad.diag, false, "vw: false 不得被 Number(false) 强转为 0");
  assert.equal("vh" in bad.diag, false, "vh: true 不得被 Number(true) 强转为 1");
  assert.equal("dpr" in bad.diag, false, "dpr: true 不得被 Number(true) 强转为 1");
  assert.equal("chatOp" in bad.diag, false, "chatOp: [] 不得被 Number([]) 强转为 0");
  assert.equal("histOp" in bad.diag, false, "histOp: false 不得被 Number(false) 强转为 0");

  // 进程内调用 routeUi + readFreezeLog 验证落盘 why 为 "unknown"
  fs.rmSync(FREEZE_FILE, { force: true });
  const req = Readable.from([Buffer.from(JSON.stringify({ at: "2026-12-04T07:00:00.000Z", why: "unknown_x", diag: { vw: false, chatOp: [] } }))]);
  req.method = "POST";
  let status = 0;
  await routeUi(req, { writeHead(s) { status = s; }, end() {} }, new URL("http://127.0.0.1/api/freeze"), "/api/freeze");
  assert.equal(status, 200);
  const saved = readFreezeLog();
  assert.equal(saved.length, 1);
  assert.equal(saved[0].why, "unknown");
  assert.equal(saved[0].diag, undefined);

  // 开启 LIVE 日志的子进程中调用 routeUi，核对实际日志写出「（未知）」而不是「（手动）」
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "c2-uistore-log-"));
  const logFile = path.join(tmpDir, "gateway.log");
  try {
    const childEnv = { ...process.env, CCAPP_TEST: "0", CCAPP_HOME: tmpDir, HOME: tmpDir, CCAPP_LOG: logFile };
    delete childEnv.NODE_TEST_CONTEXT;
    const uiUrl = new URL("../gw/uistore.mjs", import.meta.url).href;
    const script = `
      import { Readable } from "node:stream";
      import { routeUi, readFreezeLog } from ${JSON.stringify(uiUrl)};
      const req = Readable.from([Buffer.from(JSON.stringify({ at: "2026-12-04T07:00:00.000Z", why: "unknown_x" }))]);
      req.method = "POST";
      let st = 0;
      await routeUi(req, { writeHead(s) { st = s; }, end() {} }, new URL("http://127.0.0.1/api/freeze"), "/api/freeze");
      if (st !== 200) throw new Error("bad status " + st);
      if (readFreezeLog()[0]?.why !== "unknown") throw new Error("bad freeze log why");
    `;
    execFileSync(process.execPath, ["--input-type=module", "-e", script], { env: childEnv, stdio: "pipe" });
    const logText = fs.readFileSync(logFile, "utf8");
    assert.match(logText, /滚动冻结脱困（未知）/);
    assert.doesNotMatch(logText, /滚动冻结脱困（手动）/);
    assert.match(srcUi, /FREEZE_WHY_LABEL\[entry\?\.why\] \|\| "未知"/);
    assert.doesNotMatch(srcUi, /FREEZE_WHY_LABEL\[entry\?\.why\] \|\| "手动"/);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
    fs.rmSync(FREEZE_FILE, { force: true });
  }
});
