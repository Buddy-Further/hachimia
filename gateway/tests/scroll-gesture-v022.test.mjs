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

test("抽屉遮罩：模糊半径量化，同一档内不重复写 backdrop-filter", () => {
  const writes = [];
  const style = { background: "", _bf: "" };
  Object.defineProperty(style, "backdropFilter", { get() { return this._bf; }, set(v) { this._bf = v; writes.push(v); } });
  const box = { drawerEl: { style }, Math };
  vm.runInNewContext(cut(src19, "    let scrimBlur = \"\";", "    const reset = () =>") + "\nglobalThis.scrim = scrim;", box);
  for (let k = 0; k <= 0.99; k += 0.01) box.scrim(k);   // 模拟一次拖动的 100 帧
  box.scrim(1);
  assert.ok(writes.length <= 6, `一次拖动只换几档模糊，实际写了 ${writes.length} 次`);
  assert.equal(writes[writes.length - 1], "", "完全展开交回样式表的 blur(2px)");
});

test("抽屉遮罩：浏览器把 blur(1.0px) 读回成 blur(1px) 时缓存仍命中（0.2.6 审计第二节 #4）", () => {
  const writes = [];
  const style = { background: "", _bf: "" };
  // 模拟浏览器规范化：写入的数字去掉多余的 .0 再读回
  Object.defineProperty(style, "backdropFilter", { get() { return this._bf; }, set(v) { this._bf = String(v).replace(/(\d+)\.0px/g, "$1px"); writes.push(v); } });
  const box = { drawerEl: { style }, Math };
  vm.runInNewContext(cut(src19, "    let scrimBlur = \"\";", "    const reset = () =>") + "\nglobalThis.scrim = scrim;", box);
  for (let k = 0; k <= 0.99; k += 0.01) box.scrim(k);
  assert.ok(writes.length <= 5, `5 档（0/0.5/1/1.5/2px）各写一次，实际写了 ${writes.length} 次`);
});

test("冻结检测：对话区内层滚动区不参与判定，30 秒内连续 3 次才重载", () => {
  const det = cut(src19, "    const scroller = (el) => {", "  // ── 竖屏横滑拉出侧栏");
  assert.match(det, /if \(el && el !== chatEl && chatEl\.contains\(el\)\) return;/);
  assert.match(det, /sus = now - susAt < 30000 \? sus \+ 1 : 1;/);
  assert.match(det, /if \(sus < 3\) return;/);
});
