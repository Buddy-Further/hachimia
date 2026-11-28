// 第二份稳定性报告 k 组 BUG-UIFS-004：接口 A 迟到的保存回执清空接口 B 未提交的密钥输入、
// 并把视图/当前卡重画回 A。前端逻辑，VM 抽取实际源码跑（harness 见 fixtures/card-vm.mjs）。
import { test } from "node:test";
import assert from "node:assert/strict";
import { loadKeyCard, pKeyA, pCustomA, customEls } from "./fixtures/card-vm.mjs";

function deferred() {
  let resolve, reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

// ── 密钥卡（09-settings.js）─────────────────────────────────
test("UIFS-004：A 卡保存还没回来就切到 B，A 的回执不许清掉 B 刚粘的 Key、不许重画 B", async () => {
  const h = loadKeyCard();
  const keyA = { value: "sk-A" };
  h.setCard({ "pc-key": keyA, "pc-result": {} });
  h.render(pKeyA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("save");
  const keyB = { value: "sk-B-未提交" };
  h.setCard({ "pc-key": keyB, "pc-result": {} });
  h.setView("B");
  d.resolve({ ok: true });
  await running;
  assert.equal(h.state.provView, "B", "旧回执不许把视图切走");
  assert.equal(keyB.value, "sk-B-未提交", "B 未提交的密钥输入被 A 的旧回执清掉了");
  assert.equal(h.reloadLog.length, 0, "旧回执不许刷新/重画当前卡");
  assert.equal(h.testLog.length, 0, "旧回执不许在当前卡上跑测试");
});

test("UIFS-004：同卡提交后又敲了新内容，回执回来也不许清掉", async () => {
  const h = loadKeyCard();
  const keyA = { value: "sk-A" };
  h.setCard({ "pc-key": keyA, "pc-result": {} });
  h.render(pKeyA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("save");
  keyA.value = "sk-A2-新输入";
  d.resolve({ ok: true });
  await running;
  assert.equal(keyA.value, "sk-A2-新输入", "提交后新敲的内容被旧回执清掉了");
  assert.equal(h.reloadLog.length, 0, "有未提交的新输入时不许重画卡片");
  assert.equal(h.toastLog.length, 1);
  assert.equal(h.toastLog[0].m, "已保存");
});

test("UIFS-004：正常保存（没切卡、没新输入）仍然清空输入并刷新", async () => {
  const h = loadKeyCard();
  const keyA = { value: "sk-A" };
  h.setCard({ "pc-key": keyA, "pc-result": {} });
  h.render(pKeyA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("save");
  d.resolve({ ok: true });
  await running;
  assert.equal(keyA.value, "", "正常保存后应清空输入框");
  assert.equal(h.reloadLog.length, 1, "正常保存后应刷新接口卡");
  assert.equal(h.reloadLog[0][0], "已保存");
  assert.equal(h.reloadLog[0][1], true);
});

test("UIFS-004：清除 Key 的迟到回执也不许重画已切走的卡", async () => {
  const h = loadKeyCard();
  const keyA = { value: "" };
  h.setCard({ "pc-key": keyA, "pc-result": {} });
  h.render(pKeyA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("clear");
  const keyB = { value: "sk-B" };
  h.setCard({ "pc-key": keyB, "pc-result": {} });
  h.setView("B");
  d.resolve({ ok: true });
  await running;
  assert.equal(h.reloadLog.length, 0, "A 的清除回执重画了 B");
  assert.equal(keyB.value, "sk-B");
});

// ── gemini-custom（经 09-settings.js renderKeyCard）────────────────────
test("BUG-UIFS-004：自定义 Gemini 卡保存还没回来就切走，旧回执不许重画当前卡", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");
  h.setCard(customEls());
  h.render(pCustomA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("save");
  h.setCard({ "pc-key": { value: "sk-other" }, "pc-result": {} });
  h.setView("gemini-key");
  d.resolve({ ok: true, id: "gemini-custom" });
  await running;
  assert.equal(h.state.provView, "gemini-key", "旧回执不许切回视图");
  assert.equal(h.reloadLog.length, 0, "旧回执重画了当前卡");
});

test("BUG-UIFS-004：自定义 Gemini 卡提交后又敲了新 Key，旧回执不许重画掉", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");
  const keyEl = { value: "" };
  h.setCard(customEls({ "pc-key": keyEl }));
  h.render(pCustomA());
  const d = deferred();
  h.postImpl = () => d.promise;
  const running = h.run("save");
  keyEl.value = "sk-新敲的还没提交";
  d.resolve({ ok: true, id: "gemini-custom" });
  await running;
  assert.equal(keyEl.value, "sk-新敲的还没提交", "提交后新敲的 Key 被旧回执重画掉了");
  assert.equal(h.reloadLog.length, 0, "有未提交的新 Key 时不许重画卡片");
  assert.equal(h.toastLog.length, 1);
});

test("自定义 Gemini 卡正常保存（没切卡）仍提交并刷新（回归保护）", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");
  h.setCard(customEls());
  h.render(pCustomA());
  h.postImpl = () => Promise.resolve({ ok: true, id: "gemini-custom" });
  await h.run("save");
  assert.equal(h.postCalls.length, 1);
  assert.equal(h.postCalls[0].p, "/api/providers/save");
  assert.equal(h.postCalls[0].body.id, "gemini-custom");
  assert.equal(h.postCalls[0].body.baseUrl, "https://a.example");
  assert.equal(h.state.provView, "gemini-custom");
  assert.equal(h.reloadLog.length, 1);
});

test("Meta-Rule A/D：无 Key 时粘 Key 直接点测试会先保存并刷新卡（允许随后直接点使用），且 HTTP warning 经 t() 翻译", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");
  h.setCard(customEls({ "pc-key": { value: "AIzaNewKey123" } }));
  h.render({ ...pCustomA(), hasKey: false, keyTail: "" });
  h.postImpl = () => Promise.resolve({ ok: true, id: "gemini-custom", warning: "RAW_WARN_KEY" });
  await h.run("test");
  assert.equal(h.postCalls.length, 1);
  assert.equal(h.reloadLog.length, 1, "首次填 Key 点测试保存后必须 reloadProv 刷新 hasKey 状态");
  assert.equal(h.reloadLog[0][1], true, "reloadProv 应接着触发 testAndShow");
  assert.equal(h.reloadLog[0][0], "已保存 · RAW_WARN_KEY");
});

test("Meta-Rule A/D：自定义卡有 Key 时改了 cc-base 点测试会先保存新地址；提交后改 cc-base 不会丢草稿", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");
  const els = customEls({ "cc-base": { value: "https://new.example" } });
  h.setCard(els);
  h.render(pCustomA());
  h.postImpl = () => Promise.resolve({ ok: true, id: "gemini-custom" });
  await h.run("test");
  assert.equal(h.postCalls.length, 1);
  assert.equal(h.postCalls[0].body.baseUrl, "https://new.example");
  assert.equal(h.reloadLog.length, 1);

  h.reset();
  const d = deferred();
  const els2 = customEls();
  h.setCard(els2);
  h.render(pCustomA());
  h.postImpl = () => d.promise;
  const p = h.run("save");
  els2["cc-base"].value = "https://typing-in-flight.example";
  d.resolve({ ok: true, id: "gemini-custom" });
  await p;
  assert.equal(h.reloadLog.length, 0, "提交期间用户继续改 cc-base 时，旧回执不得重画冲掉草稿");
});

test("Meta-Rule D：自定义 Gemini 卡前端校验反向分支（缺默认模型、坏窗口、坏更多模型、空保存无修改）", async () => {
  const h = loadKeyCard();
  h.setView("gemini-custom");

  h.setCard(customEls({ "cc-model": { value: "" } }));
  h.render({ ...pCustomA(), hasKey: false });
  await h.run("save");
  assert.equal(h.postCalls.length, 0);
  assert.match(h.toastLog.at(-1).m, /默认模型名必填/);

  h.reset();
  h.setCard(customEls());
  h.render({ ...pCustomA(), hasKey: false });
  await h.run("save");
  assert.equal(h.postCalls.length, 0);
  assert.match(h.toastLog.at(-1).m, /先把 API Key 粘进来/);

  h.reset();
  h.setCard(customEls({ "cc-ctx": { value: "512" } }));
  h.render(pCustomA());
  await h.run("save");
  assert.equal(h.postCalls.length, 0);
  assert.match(h.toastLog.at(-1).m, /上下文窗口/);

  h.reset();
  h.setCard(customEls({ "cc-more": { value: "bad model with space 100k" } }));
  h.render(pCustomA());
  await h.run("save");
  assert.equal(h.postCalls.length, 0);
  assert.match(h.toastLog.at(-1).m, /更多模型第 1 行/);
});
