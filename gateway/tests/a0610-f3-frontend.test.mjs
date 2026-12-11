// 0.6.10 第二轮车道 f3：Office Worker 模型畸形 !ref 守卫回归锚点
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

const read = (p) => fs.readFileSync(new URL(`../web/${p}`, import.meta.url), "utf8");
const sheet = read("office/sheet-model.js");

test("B18 196 注入域：Worker 表格模型中畸形 !ref 有守卫", () => {
  assert.match(sheet, /try \{\s*rg = X\.utils\.decode_range\(ws\["!ref"\]\);[^]*?catch \{ return active = \{ i, badRange: true \}; \}/, "Worker 模型中的畸形 !ref 仍有守卫");
});
