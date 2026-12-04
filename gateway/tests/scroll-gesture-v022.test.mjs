// v0.2.2：抽屉手势按下时不再逐级算样式；拖动遮罩模糊量化；冻结检测排除对话区内层滚动区、提高门槛
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const src19 = fs.readFileSync(path.join(HERE, "..", "web", "app", "19-boot.js"), "utf8");
const cut = (src, from, to) => {
  const a = src.indexOf(from);
  const b = src.indexOf(to, a);
  assert.ok(a >= 0 && b > a, `切片边界不存在：${from} -> ${to}`);
  return src.slice(a, b);
};

function loadHScrollable(isRtl = false) {
  let styleCalls = 0;
  const body = { tag: "body" };
  const box = {
    document: { body },
    rtl: () => isRtl,
    getComputedStyle: (el) => { styleCalls++; return { overflowX: el.ox || "visible" }; },
  };
  vm.runInNewContext(cut(src19, "    const hScrollable = (el) => {", "    let g = null;") + "\nglobalThis.hs = hScrollable;", box);
  const chain = (nodes) => { for (let i = 0; i < nodes.length; i++) nodes[i].parentElement = nodes[i + 1] || body; return nodes[0]; };
  return { hs: box.hs, chain, styleCalls: () => styleCalls };
}
const node = (o = {}) => ({ scrollLeft: 0, scrollWidth: 100, clientWidth: 100, ...o });

test("抽屉 hScrollable：普通起手（祖先都没横向滚过）一次 getComputedStyle 都不调", () => {
  const { hs, chain, styleCalls } = loadHScrollable();
  const leaf = chain([node(), node({ scrollWidth: 800, clientWidth: 300, ox: "auto" }), node(), node(), node()]);
  assert.equal(hs(leaf), false, "代码块还在最左边：横滑照常拉侧栏");
  assert.equal(styleCalls(), 0, "按下时不得逐级强制样式重算");
});

test("抽屉 hScrollable：起手处的代码块已往里滚过 → 横滑归它；RTL 方向相反", () => {
  const ltr = loadHScrollable(false);
  assert.equal(ltr.hs(ltr.chain([node(), node({ scrollLeft: 40, scrollWidth: 800, clientWidth: 300, ox: "auto" }), node()])), true);
  assert.equal(ltr.styleCalls(), 1, "只对滚过的那一层算一次样式");
  // overflow:hidden 的程序滚动不算
  assert.equal(ltr.hs(ltr.chain([node({ scrollLeft: 40, scrollWidth: 800, clientWidth: 300, ox: "hidden" })])), false);

  const rtl = loadHScrollable(true);
  assert.equal(rtl.hs(rtl.chain([node({ scrollLeft: -40, scrollWidth: 800, clientWidth: 300, ox: "auto" })])), true);
  assert.equal(rtl.hs(rtl.chain([node({ scrollLeft: 40, scrollWidth: 800, clientWidth: 300, ox: "auto" })])), false);
});

test("抽屉遮罩：拖动按 4 档量化 backdrop-filter，同档不重复写 DOM，完全展开交回样式表", () => {
  const writes = [];
  const style = { background: "", _bf: "" };
  Object.defineProperty(style, "backdropFilter", { get() { return this._bf; }, set(v) { this._bf = v; writes.push(v); } });
  const box = { drawerEl: { style }, Math };
  vm.runInNewContext(cut(src19, "    let scrimBlur = \"\";", "    let settleTimer = 0;") + "\nglobalThis.scrim = scrim;", box);
  for (let i = 0; i <= 20; i++) box.scrim(i / 20);
  assert.deepEqual(writes, ["blur(0px)", "blur(0.5px)", "blur(1px)", "blur(1.5px)", "blur(2px)", ""]);
});

test("抽屉手势：系统已启动滚动 (!cancelable) 或竖向主导滑动时绝不接管侧栏，同步上游 8px/45° 阈值并延迟首帧数据刷新", () => {
  const block = cut(src19, "    const onMove = (e) => {", "    const end = () => {");
  assert.match(block, /if \(!e\.cancelable\) \{ g = null; return; \}/);
  assert.match(block, /if \(Math\.abs\(dx\) < 8 && Math\.abs\(dy\) < 8\) return;/);
  assert.match(block, /dx >= Math\.abs\(dy\)/);
  assert.match(block, /openDrawer\(null, null, \{ deferRefresh: true \}\)/);
  const closeBlock = cut(src19, '    drawerEl.addEventListener("touchmove", (e) => {', "    const endClose = () => {");
  assert.match(closeBlock, /if \(!e\.cancelable\) \{ c = null; return; \}/);
  assert.match(closeBlock, /if \(Math\.abs\(dx\) < 8 && Math\.abs\(dy\) < 8\) return;/);
  assert.match(closeBlock, /dx >= Math\.abs\(dy\)/);
});

test("冻结检测：对话区内层滚动区不参与判定，20 秒内连续 2 次即自动脱困", () => {
  const det = cut(src19, "    const scroller = (el) => {", "  // ── 竖屏横滑拉出侧栏");
  assert.match(det, /if \(el && el !== chatEl && chatEl\.contains\(el\)\) return;/);
  assert.match(det, /sus = now - susAt < 20000 \? sus \+ 1 : 1;/);
  assert.match(det, /if \(sus < 2\) return;/);
});

function createDrawerHarness() {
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
      add: (...cs) => {
        let changed = false;
        for (const c of cs) if (!set.has(c)) { set.add(c); changed = true; }
        if (changed && onChange) onChange();
      },
      remove: (...cs) => {
        let changed = false;
        for (const c of cs) if (set.delete(c)) changed = true;
        if (changed && onChange) onChange();
      },
    };
  };

  const moQueue = [];
  class MockMutationObserver {
    constructor(cb) { this.cb = cb; }
    observe(target) { target._moCallbacks.push(this.cb); }
  }
  const flushMO = () => {
    while (moQueue.length) { const fn = moQueue.shift(); fn(); }
  };

  const makeEl = (id, initialClasses = []) => {
    const listeners = new Map();
    const el = {
      id,
      style: { animation: "", transition: "", transform: "", background: "", backdropFilter: "" },
      _moCallbacks: [],
      scrollLeft: 0,
      scrollWidth: 100,
      clientWidth: 100,
      parentElement: null,
      closest: () => null,
      querySelector: (sel) => (sel === ".drawer-panel" ? panel : null),
      getBoundingClientRect: () => ({ width: 300 }),
      addEventListener: (type, fn) => {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch: (ev) => {
        for (const fn of listeners.get(ev.type) || []) fn(ev);
      },
    };
    el.classList = makeClassList(initialClasses, () => {
      for (const cb of el._moCallbacks) moQueue.push(cb);
    });
    return el;
  };

  const panel = makeEl("panel");
  const drawerEl = makeEl("drawer", ["hidden"]);
  const chatEl = makeEl("chat");
  const composerEl = makeEl("composer");
  const belowEl = makeEl("wl-below");
  const pagesEl = makeEl("pages", ["hidden"]);
  const body = { tag: "body" };

  const makeTouchTarget = () => ({
    scrollLeft: 0,
    scrollWidth: 100,
    clientWidth: 100,
    parentElement: body,
    closest: () => null,
  });

  const makeTouchEvent = (type, { x = 0, y = 0, cancelable = true, target = makeTouchTarget(), touches } = {}) => {
    const pts = touches ?? (type === "touchend" || type === "touchcancel" ? [] : [{ clientX: x, clientY: y }]);
    const ev = {
      type,
      cancelable,
      defaultPrevented: false,
      preventDefaultCalls: 0,
      target,
      touches: pts,
      changedTouches: [{ clientX: x, clientY: y }],
      preventDefault() {
        ev.preventDefaultCalls++;
        if (ev.cancelable) ev.defaultPrevented = true;
      },
    };
    return ev;
  };

  const openDrawerCalls = [];
  const closeDrawerCalls = [];
  let refreshCalls = 0;

  const refreshDrawerData = () => { refreshCalls++; };
  const openDrawer = (tab = null, sub = null, opts = null) => {
    openDrawerCalls.push({ tab, sub, opts });
    drawerEl._gestureReset?.();
    drawerEl.classList.remove("hidden", "mo-shut");
    flushMO();
    if (!opts?.deferRefresh) refreshDrawerData();
  };
  const closeDrawer = (silent = false, fromDrag = false) => {
    closeDrawerCalls.push({ silent, fromDrag });
    drawerEl.classList.add("hidden");
    flushMO();
  };

  const elements = { composer: composerEl, "wl-below": belowEl, pages: pagesEl };
  const box = {
    drawerEl,
    chatEl,
    $: (id) => elements[id] || null,
    document: { documentElement: { dir: "ltr" }, body, querySelector: () => null },
    window: {},
    MutationObserver: MockMutationObserver,
    OV: { top: () => null },
    MO: { on: () => false, spring: () => {} },
    openDrawer,
    closeDrawer,
    refreshDrawerData,
    getSelection: () => "",
    getComputedStyle: () => ({ overflowX: "visible" }),
    performance: { now: () => now },
    setTimeout: setTimeoutFn,
    clearTimeout: clearTimeoutFn,
    Math,
  };

  const gestureIife = cut(src19, "  // ── 竖屏横滑拉出侧栏", "  // 返回键 / 侧滑返回：");
  vm.runInNewContext(gestureIife, box);

  return {
    drawerEl,
    panel,
    chatEl,
    makeTouchEvent,
    advance,
    flushMO,
    openDrawerCalls,
    closeDrawerCalls,
    refreshCalls: () => refreshCalls,
  };
}

test("抽屉手势行为：竖向主导斜上滑 (dx=8, dy=-12, cancelable) 不触发 openDrawer 也不调用 preventDefault", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  const move = h.makeTouchEvent("touchmove", { x: 108, y: 288, cancelable: true });
  h.chatEl.dispatch(move);
  const follow = h.makeTouchEvent("touchmove", { x: 180, y: 288, cancelable: true });
  h.chatEl.dispatch(follow);
  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 180, y: 288 }));

  assert.equal(h.openDrawerCalls.length, 0);
  assert.equal(move.preventDefaultCalls, 0);
  assert.equal(follow.preventDefaultCalls, 0);
  assert.equal(h.refreshCalls(), 0);
});

test("抽屉手势行为：系统已启动滚动 (!cancelable, dx=20, dy=0) 拒绝接管且不调用 openDrawer / preventDefault", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  const move = h.makeTouchEvent("touchmove", { x: 120, y: 300, cancelable: false });
  h.chatEl.dispatch(move);
  const later = h.makeTouchEvent("touchmove", { x: 200, y: 300, cancelable: true });
  h.chatEl.dispatch(later);
  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 200, y: 300 }));

  assert.equal(h.openDrawerCalls.length, 0);
  assert.equal(move.preventDefaultCalls, 0);
  assert.equal(later.preventDefaultCalls, 0);
  assert.equal(h.refreshCalls(), 0);
});

test("抽屉手势行为：正常横滑 (dx=16, dy=-2) 以 deferRefresh 打开，190ms 落定后刷新 1 次并清空遮罩样式", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  const move1 = h.makeTouchEvent("touchmove", { x: 116, y: 298, cancelable: true });
  h.chatEl.dispatch(move1);

  assert.equal(h.openDrawerCalls.length, 1);
  assert.equal(h.openDrawerCalls[0].tab, null);
  assert.equal(h.openDrawerCalls[0].sub, null);
  assert.equal(h.openDrawerCalls[0].opts?.deferRefresh, true);
  assert.equal(move1.preventDefaultCalls, 1);
  assert.equal(h.refreshCalls(), 0, "拖动起步阶段不得刷新列表");

  const move2 = h.makeTouchEvent("touchmove", { x: 200, y: 298, cancelable: true });
  h.chatEl.dispatch(move2);
  assert.equal(h.refreshCalls(), 0, "拖动过程中仍不得刷新列表");

  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 200, y: 298 }));
  assert.equal(h.refreshCalls(), 0, "松手后 190ms 落定前不提前刷新");
  assert.notEqual(h.drawerEl.style.background, "");
  assert.notEqual(h.drawerEl.style.transition, "");

  h.advance(189);
  assert.equal(h.refreshCalls(), 0);
  h.advance(1);
  assert.equal(h.refreshCalls(), 1, "190ms 落定后恰好触发 1 次刷新");
  assert.equal(h.drawerEl.style.background, "");
  assert.equal(h.drawerEl.style.backdropFilter, "");
  assert.equal(h.drawerEl.style.transition, "");
});

test("抽屉手势行为：松手后 190ms 内触碰侧栏（点按或竖滑）立即清掉遮罩内联样式并只刷新 1 次", () => {
  const h = createDrawerHarness();
  h.chatEl.dispatch(h.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 116, y: 298, cancelable: true }));
  h.chatEl.dispatch(h.makeTouchEvent("touchmove", { x: 200, y: 298, cancelable: true }));
  h.chatEl.dispatch(h.makeTouchEvent("touchend", { x: 200, y: 298 }));

  assert.equal(h.refreshCalls(), 0);
  assert.notEqual(h.drawerEl.style.background, "");
  assert.notEqual(h.drawerEl.style.backdropFilter, "");
  assert.notEqual(h.drawerEl.style.transition, "");

  h.advance(50);
  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { x: 150, y: 300 }));
  assert.equal(h.drawerEl.style.background, "");
  assert.equal(h.drawerEl.style.backdropFilter, "");
  assert.equal(h.drawerEl.style.transition, "");
  assert.equal(h.refreshCalls(), 1, "打断开屏 settle 时立即补刷 1 次");

  // 竖滑（不触发 c.on）并在超过 190ms 后也不能重复刷新
  h.drawerEl.dispatch(h.makeTouchEvent("touchmove", { x: 150, y: 340, cancelable: true }));
  h.drawerEl.dispatch(h.makeTouchEvent("touchend", { x: 150, y: 340 }));
  h.advance(300);
  assert.equal(h.refreshCalls(), 1, "超过 190ms 后不得重复触发刷新");
});

test("抽屉手势行为：关闭手势遇到 !cancelable 时拒绝接管，不调 preventDefault、不改 transform、不触发 closeDrawer", () => {
  const h = createDrawerHarness();
  h.drawerEl.classList.remove("hidden");
  h.flushMO();
  h.panel.style.transform = "";

  h.drawerEl.dispatch(h.makeTouchEvent("touchstart", { x: 240, y: 300 }));
  const move = h.makeTouchEvent("touchmove", { x: 160, y: 300, cancelable: false });
  h.drawerEl.dispatch(move);
  const later = h.makeTouchEvent("touchmove", { x: 80, y: 300, cancelable: true });
  h.drawerEl.dispatch(later);
  h.drawerEl.dispatch(h.makeTouchEvent("touchend", { x: 80, y: 300 }));

  assert.equal(move.preventDefaultCalls, 0);
  assert.equal(later.preventDefaultCalls, 0);
  assert.equal(h.panel.style.transform, "");
  assert.equal(h.closeDrawerCalls.length, 0);
});

test("抽屉手势行为：拖动途中多指打断 (touches.length === 2) 仍正常落定清理样式与刷新", () => {
  // 1) 开屏拖动 (g.on === true, dx=160, dy=0) 中途出现双指 touchmove
  const h1 = createDrawerHarness();
  h1.chatEl.dispatch(h1.makeTouchEvent("touchstart", { x: 100, y: 300 }));
  h1.chatEl.dispatch(h1.makeTouchEvent("touchmove", { x: 260, y: 300, cancelable: true }));
  assert.equal(h1.openDrawerCalls.length, 1);
  assert.equal(h1.refreshCalls(), 0);
  assert.notEqual(h1.panel.style.transform, "");

  h1.chatEl.dispatch(h1.makeTouchEvent("touchmove", {
    touches: [{ clientX: 260, clientY: 300 }, { clientX: 280, clientY: 320 }],
    cancelable: true,
  }));
  h1.chatEl.dispatch(h1.makeTouchEvent("touchend", { x: 260, y: 300 }));
  h1.advance(200);

  assert.equal(h1.panel.style.transform, "");
  assert.equal(h1.panel.style.transition, "");
  assert.equal(h1.drawerEl.style.background, "");
  assert.equal(h1.drawerEl.style.backdropFilter, "");
  assert.equal(h1.drawerEl.style.transition, "");
  assert.equal(h1.refreshCalls(), 1);

  // 2) 收起拖动 (c.on === true, dx=60, dy=0) 中途出现双指 touchmove（慢拖回弹与快拖收起都应清理内联样式）
  for (const dragMs of [300, 0]) {
    const h2 = createDrawerHarness();
    h2.drawerEl.classList.remove("hidden");
    h2.flushMO();
    h2.panel.style.transform = "";

    h2.drawerEl.dispatch(h2.makeTouchEvent("touchstart", { x: 260, y: 300 }));
    if (dragMs) h2.advance(dragMs);
    h2.drawerEl.dispatch(h2.makeTouchEvent("touchmove", { x: 200, y: 300, cancelable: true }));
    assert.notEqual(h2.panel.style.transform, "");

    h2.drawerEl.dispatch(h2.makeTouchEvent("touchmove", {
      touches: [{ clientX: 200, clientY: 300 }, { clientX: 220, clientY: 320 }],
      cancelable: true,
    }));
    h2.drawerEl.dispatch(h2.makeTouchEvent("touchend", { x: 200, y: 300 }));
    h2.advance(200);

    assert.equal(h2.panel.style.transform, "");
    assert.equal(h2.panel.style.transition, "");
    assert.equal(h2.drawerEl.style.background, "");
    assert.equal(h2.drawerEl.style.backdropFilter, "");
    assert.equal(h2.drawerEl.style.transition, "");
  }
});
