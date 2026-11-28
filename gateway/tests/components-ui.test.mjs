// Execute the real extension UI in a small DOM stub; no gateway, process or network access.
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";

const WEB = new URL("../web/", import.meta.url);
const source = fs.readFileSync(new URL("app/08-extensions.js", WEB), "utf8");
const removingHint = "正在卸载，这一步不能取消，请等待完成";
const english = {};
vm.runInNewContext(fs.readFileSync(new URL("lang-en.js", WEB), "utf8"), { window: english });
const dict = english.I18N_DICT.en;
const escape = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
const item = (state = "ok", extra = {}) => ({
  id: "python", name: { en: "Python" }, desc: "", state,
  installedVersion: "1.0", version: "1.0", available: true, verified: true,
  category: "dev", bytes: 1048576, installed: 1048576, bin: [], ...extra,
});

function ui(initial = item()) {
  const nodes = new Map(), timers = new Map(), calls = [], toasts = [], confirms = [], sessionActions = [];
  let listing = { supported: true, items: [initial] }, onPage = true, timer = 0;
  const node = (id) => {
    if (["gh-auth", "llm-dl", "ext-storage"].includes(id)) return null;
    if (!nodes.has(id)) nodes.set(id, {
      innerHTML: "", textContent: "", dataset: {}, listeners: {},
      classList: { toggle() {}, contains() { return false; }, add() {}, remove() {} },
      querySelectorAll() { return []; },
      addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); },
    });
    return nodes.get(id);
  };
  const t = (key, vars = {}) => String(dict[key] ?? key).replace(/\{(\w+)\}/g, (m, k) => k in vars ? String(vars[k]) : m);
  const box = {
    window: { I18N: { lang: "en" } }, I18N: { lang: "en" },
    $: node, t, tk: (s) => s, esc: escape, isZh: () => false,
    document: { querySelectorAll: () => [] }, localStorage: { getItem: () => null },
    pageOn: () => onPage, setPageSub() {}, webUrl: () => false,
    newConversation: () => sessionActions.push({ action: "newConversation" }),
    closeDrawer: () => sessionActions.push({ action: "closeDrawer" }),
    pickSessModel: async (patch) => sessionActions.push({ action: "pickSessModel", patch: structuredClone(patch) }),
    confirm: (message) => { confirms.push(message); return true; },
    toast: (message, error = false) => toasts.push({ message, error }),
    api: async (url) => {
      assert.equal(url, "/api/components", "UI must only use the stub component list");
      const value = typeof listing === "function" ? await listing() : listing;
      return structuredClone(value);
    },
    post: async (url, body) => { calls.push({ url, id: body.id }); return uiState.post(url, body); },
    setTimeout: (fn, delay) => { timers.set(++timer, { fn, delay }); return timer; },
    clearTimeout: (id) => timers.delete(id),
  };
  vm.runInNewContext(source + "\nglobalThis.uiTest = { loadComponents, compRemoving };", box, { filename: "08-extensions.js" });
  const handler = node("tab-ext").listeners.click.find((fn) => fn.toString().includes('closest("button[data-c]")'));
  assert.ok(handler, "component click handler is registered");
  const uiState = {
    calls, toasts, timers, confirms, sessionActions, node, t,
    post: async () => ({ ok: true }),
    list(value) { listing = value; },
    page(on) { onPage = on; },
    load: box.uiTest.loadComponents,
    get removing() { return [...box.uiTest.compRemoving]; },
    get html() { return node("comp-list").innerHTML; },
    click(action, id = "python") {
      const foot = { innerHTML: "" };
      const card = { querySelector: (selector) => selector === ".cc-foot" ? foot : null };
      const button = {
        dataset: { c: action, id }, disabled: false,
        closest: (selector) => selector === ".ccard" ? card : null,
      };
      const target = { classList: { contains: () => false }, closest: (selector) => selector === "button[data-c]" ? button : null };
      return { done: handler({ target }), button, foot };
    },
  };
  return uiState;
}

function assertRemoving(html, u) {
  assert.ok(html.includes(u.t("正在卸载…")), "removing is translated instead of displayed as a raw state");
  assert.ok(html.includes(u.t(removingHint)), "wait / non-cancellable hint is visible");
  assert.match(html, /role="status"/);
  assert.doesNotMatch(html, /data-c="(?:install|remove|cancel)"/, "no component mutation button is available");
}

test("component UI: backend removing is translated, non-cancellable and polled even without progress", async () => {
  const u = ui(item("removing", { progress: null, unsupported: true, needs: { gpu: "adreno" } }));
  await u.load();
  assertRemoving(u.html, u);
  assert.match(u.html, /data-tags="[^"]*inst/);
  assert.doesNotMatch(u.html, /ccard dim/, "GPU incompatibility must not dim the active removal notice");
  assert.deepEqual([...u.timers.values()].map((v) => v.delay), [1000]);
  u.list({ supported: true, items: [item()] });
  await u.load();
  assert.match(u.html, /data-c="remove"/);
  assert.equal(u.timers.size, 0, "polling stops when removal finishes");
  u.page(false);
  u.list({ supported: true, items: [item("removing")] });
  await u.load();
  assert.equal(u.timers.size, 0, "closed extension page does not keep polling");
});

test("component UI: pending uninstall immediately locks stale install/remove/cancel buttons until completion", async () => {
  const u = ui(), removal = deferred();
  u.post = () => removal.promise;
  await u.load();
  const click = u.click("remove");
  assert.equal(click.button.disabled, true);
  assertRemoving(click.foot.innerHTML, u);
  assert.deepEqual(u.removing, ["python"]);
  await u.load();
  assertRemoving(u.html, u);
  for (const action of ["install", "remove", "cancel"]) await u.click(action).done;
  assert.equal(u.calls.length, 1, "only the original uninstall reaches the backend");
  u.list({ supported: true, items: [item("absent", { installedVersion: null })] });
  removal.resolve({ ok: true });
  await click.done;
  assert.deepEqual(u.removing, []);
  assert.match(u.html, /data-c="install"/);
  assert.equal(u.timers.size, 0);
  assert.deepEqual(u.toasts, [{ message: u.t("已卸载"), error: false }]);
});

test("component UI: rejected or interrupted uninstall clears only the local lock and never claims files were removed", async () => {
  for (const rejectedRequest of [false, true]) {
    const u = ui();
    u.post = async () => {
      if (rejectedRequest) throw new Error("connection lost");
      return { ok: false, message: "uninstall failed" };
    };
    await u.load();
    await u.click("remove").done;
    assert.deepEqual(u.removing, []);
    assert.match(u.html, /data-c="remove"/, "installed component can be retried");
    assert.equal(u.timers.size, 0);
    assert.equal(u.toasts.length, 1);
    assert.equal(u.toasts[0].error, true);
    assert.ok(u.toasts[0].message.includes(rejectedRequest ? "connection lost" : "uninstall failed"));
    assert.equal(u.confirms.length, 1, "failure never offers to purge runtime data");
    assert.equal(u.calls.length, 1);
  }
});

test("component UI: interrupted POST keeps waiting when the backend still reports removing", async () => {
  const u = ui();
  await u.load();
  u.post = async () => {
    u.list({ supported: true, items: [item("removing")] });
    throw new Error("connection lost");
  };
  await u.click("remove").done;
  assert.deepEqual(u.removing, [], "only the optimistic local lock is cleared");
  assertRemoving(u.html, u);
  assert.equal(u.toasts[0].error, true);
  assert.equal(u.calls.length, 1);
  assert.equal(u.timers.size, 1, "backend removal is polled until it settles");
});

test("component UI: stale cancel rejected by backend displays failure and reloads removing, not cancelled", async () => {
  const u = ui(item("downloading"));
  await u.load();
  assert.match(u.html, /data-c="cancel"/);
  u.post = async () => ({ ok: false, message: u.t(removingHint) });
  u.list({ supported: true, items: [item("removing")] });
  await u.click("cancel").done;
  assert.deepEqual(u.calls, [{ url: "/api/components/cancel", id: "python" }]);
  assert.deepEqual(u.toasts, [{ message: u.t("失败：{msg}", { msg: u.t(removingHint) }), error: true }]);
  assertRemoving(u.html, u);
});

test("component UI: late removal poll cannot overwrite a newer completed-state refresh", async () => {
  const u = ui(), old = deferred();
  u.list(() => old.promise);
  const pending = u.load();
  u.list({ supported: true, items: [item("absent", { installedVersion: null })] });
  await u.load();
  old.resolve({ supported: true, items: [item("removing")] });
  await pending;
  assert.match(u.html, /data-c="install"/);
  assert.ok(!u.html.includes(u.t(removingHint)));
  assert.equal(u.timers.size, 0);
});

test("component lifecycle strings have real translations in every shipped dictionary", () => {
  for (const code of ["en", "ar", "es", "fr", "ja", "ko", "ru", "zh-Hant", "id"]) {
    const box = { window: {} };
    vm.runInNewContext(fs.readFileSync(new URL(`lang-${code}.js`, WEB), "utf8"), box);
    for (const key of ["正在卸载…", removingHint]) {
      const translated = box.window.I18N_DICT[code][key];
      assert.equal(typeof translated, "string", `${code}: ${key}`);
      assert.notEqual(translated, key, `${code} does not fall back to Simplified Chinese`);
    }
  }
});
