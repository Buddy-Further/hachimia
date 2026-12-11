// Issue #3：Google 登录触发 Verification Required 时不得被本地凭据文件回落误判为已登录，
// 须识别待验证态、提取可信验证链接、透传给 /api/login/status 与 /api/status，并在前端明确提示。
import "../gw/config.mjs";
import { after, test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { CFG, PATHS } from "../gw/config.mjs";
import {
  authStatus,
  fetchAgyQuota,
  isVerificationRequiredText,
  noteVerificationRequired,
  pickVerifyUrl,
  routeLogin,
} from "../gw/login.mjs";
import { routeCaps } from "../gw/caps.mjs";

const CRED_DIR = path.join(CFG.home, ".gemini", "antigravity-cli");
const CRED_FILE = path.join(CRED_DIR, "session.json");
const tmp = fs.mkdtempSync(path.join(CFG.home, "issue3-verify-"));
const fakeAgy = path.join(tmp, "fake-agy");
const shBin = fs.existsSync("/system/bin/sh") ? "/system/bin/sh" : "/bin/sh";

fs.writeFileSync(fakeAgy, `#!${shBin}
if [ "$1" = "models" ]; then
  case "$ISSUE3_MODELS_MODE" in
    verify)
      printf '⚠ Verification Required: please verify your account at https://accounts.google.com/v3/signin/challenge?id=abc).\\n' >&2
      exit 1 ;;
    verify_nourl)
      printf '⚠ Verification Required\\n' >&2
      exit 1 ;;
    fail)
      printf 'transient error\\n' >&2
      exit 1 ;;
    list)
      printf 'gemini-4-neon-high\\tGemini 4 Neon (High)\\n'
      exit 0 ;;
    *)
      printf 'please sign in to view models\\n' >&2
      exit 1 ;;
  esac
fi
if [ "$1" = "usage" ] && [ "$2" = "--json" ]; then
  case "$ISSUE3_USAGE_MODE" in
    verify)
      printf '⚠ Verification Required: visit https://myaccount.google.com/security-checkup to continue\\n' >&2
      exit 1 ;;
    *)
      printf '{"command":{"data":{"groups":[{"name":"Gemini","buckets":[{"window":"5h","remaining_fraction":0.8}]}]}}}\\n'
      exit 0 ;;
  esac
fi
if [ "$1" = "--output-format" ]; then
  printf '{}'
  exit 0
fi
exit 1
`, { mode: 0o755 });

const prevAgy = PATHS.agy;
PATHS.agy = fakeAgy;

function writeCred() {
  fs.mkdirSync(CRED_DIR, { recursive: true });
  fs.writeFileSync(CRED_FILE, JSON.stringify({ access_token: "tok-with-pending-verify" }));
}
function cleanCred() {
  fs.rmSync(CRED_DIR, { recursive: true, force: true });
}
async function callRoute(fn, method, urlPath) {
  let status = 0;
  let body = "";
  const req = { method, url: urlPath, headers: {} };
  const res = {
    writeHead(s) { status = s; },
    end(chunk) { body += String(chunk || ""); },
  };
  await fn(req, res, new URL(urlPath, "http://127.0.0.1"), urlPath.split("?")[0]);
  return { status, json: body ? JSON.parse(body) : null };
}

after(() => {
  PATHS.agy = prevAgy;
  cleanCred();
  delete process.env.ISSUE3_MODELS_MODE;
  delete process.env.ISSUE3_USAGE_MODE;
  fs.rmSync(tmp, { recursive: true, force: true });
});

test("Issue #3 辅助识别：只提取可信 Google/Antigravity 验证链接并剔除尾标点", () => {
  assert.equal(isVerificationRequiredText("⚠ Verification Required"), true);
  assert.equal(isVerificationRequiredText("Additional verification required to continue"), true);
  assert.equal(isVerificationRequiredText("ok"), false);
  assert.equal(
    pickVerifyUrl("See https://evil.example/phish or https://accounts.google.com/v3/signin/challenge?id=1)."),
    "https://accounts.google.com/v3/signin/challenge?id=1",
  );
  assert.equal(pickVerifyUrl("javascript:alert(1) https://evil.example/x"), "");
});

test("Issue #3 authStatus：有本地凭据文件但 agy models 报 Verification Required 时，必须判未登录并标记 verificationRequired", async () => {
  writeCred();
  process.env.ISSUE3_MODELS_MODE = "verify";
  const st = await authStatus(true);
  assert.equal(st.loggedIn, false, JSON.stringify(st));
  assert.equal(st.verificationRequired, true, JSON.stringify(st));
  assert.equal(st.verifyUrl, "https://accounts.google.com/v3/signin/challenge?id=abc");

  // 后续若 agy models 仅返回通用失败，也不得靠 hasAgySessionFiles() 回落洗白成 loggedIn=true
  process.env.ISSUE3_MODELS_MODE = "fail";
  const st2 = await authStatus(true);
  assert.equal(st2.loggedIn, false, JSON.stringify(st2));
  assert.equal(st2.verificationRequired, true, JSON.stringify(st2));
  assert.equal(st2.verifyUrl, "https://accounts.google.com/v3/signin/challenge?id=abc");

  // /api/status 须透传 auth.verificationRequired 与 verifyUrl
  const capRes = await callRoute(routeCaps, "GET", "/api/status");
  assert.equal(capRes.status, 200);
  assert.equal(capRes.json.auth.loggedIn, false);
  assert.equal(capRes.json.auth.verificationRequired, true);
  assert.equal(capRes.json.auth.verifyUrl, "https://accounts.google.com/v3/signin/challenge?id=abc");
});

test("Issue #3 恢复路径：用户完成验证后 agy models 返回模型清单，authStatus 立刻恢复 loggedIn=true", async () => {
  writeCred();
  process.env.ISSUE3_MODELS_MODE = "list";
  const st = await authStatus(true);
  assert.equal(st.loggedIn, true, JSON.stringify(st));
  assert.ok(!st.verificationRequired, JSON.stringify(st));
});

test("Issue #3 额度与 /api/login/status 联动：agy usage 命中 Verification Required 时立刻翻转本次响应为待验证态", async () => {
  writeCred();
  process.env.ISSUE3_MODELS_MODE = "list";
  process.env.ISSUE3_USAGE_MODE = "verify";
  const r = await callRoute(routeLogin, "GET", "/api/login/status?refresh=1");
  assert.equal(r.status, 200);
  assert.equal(r.json.loggedIn, false, JSON.stringify(r.json));
  assert.equal(r.json.verificationRequired, true, JSON.stringify(r.json));
  assert.equal(r.json.verifyUrl, "https://myaccount.google.com/security-checkup");
  assert.equal(r.json.limits, null);
});

test("Issue #3 ACP 运行期兜底：noteVerificationRequired 立刻清理登录态并触发待验证", async () => {
  writeCred();
  process.env.ISSUE3_MODELS_MODE = "list";
  process.env.ISSUE3_USAGE_MODE = "ok";
  assert.equal((await authStatus(true)).loggedIn, true);
  await fetchAgyQuota(true);

  const v = noteVerificationRequired("⚠ Verification Required at https://g.co/verifyaccount");
  assert.equal(v.loggedIn, false);
  assert.equal(v.verificationRequired, true);
  assert.equal(v.verifyUrl, "https://g.co/verifyaccount");

  const capRes = await callRoute(routeCaps, "GET", "/api/status");
  assert.equal(capRes.json.auth.loggedIn, false);
  assert.equal(capRes.json.auth.verificationRequired, true);
});

test("Issue #3 前端 paintLoginState：待验证态渲染提示、只放行 https 验证链接并提供重检与退出按钮", () => {
  const src = fs.readFileSync(new URL("../web/app/09-settings.js", import.meta.url), "utf8");
  const nodes = new Map();
  const makeNode = (id) => ({
    id,
    className: "",
    innerHTML: "",
    textContent: "",
    onclick: null,
    addEventListener() {},
    classList: { contains: () => false, toggle() {}, add() {}, remove() {} },
    querySelector: () => null,
    querySelectorAll: () => [],
  });
  const $ = (id) => {
    if (!nodes.has(id)) nodes.set(id, makeNode(id));
    return nodes.get(id);
  };
  const opened = [];
  const box = {
    window: { I18N: { lang: "zh" }, location: { origin: "http://127.0.0.1" }, CCApp: { openUrl: (u) => opened.push(u) } },
    I18N: { lang: "zh" },
    location: { origin: "http://127.0.0.1" },
    $,
    state: { provView: "antigravity", loginTimer: null },
    setOpen: true,
    setCatOpen: "provider",
    t: (s, vars) => (vars ? s.replace(/\{(\w+)\}/g, (_, k) => vars[k] ?? "") : s),
    tk: (s) => s,
    esc: (s) => String(s ?? "").replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;"),
    toast() {},
    api: async () => ({}),
    post: async () => ({}),
    useBtn: () => "",
    document: { documentElement: {}, addEventListener() {}, querySelectorAll: () => [] },
    localStorage: { getItem: () => null, setItem() {} },
    Intl,
    setTimeout,
    clearTimeout,
  };
  vm.runInNewContext(src + "\nglobalThis.__paint = paintLoginState;", box, { filename: "09-settings.js" });

  box.__paint({
    loggedIn: false,
    verificationRequired: true,
    verifyUrl: "https://accounts.google.com/v3/signin/challenge",
    error: "⚠ Verification Required",
  }, { id: "antigravity" });
  assert.equal($("login-state").className, "prov-state warn");
  assert.match($("login-state").innerHTML, /Verification Required/);
  assert.match($("login-state").innerHTML, /https:\/\/accounts\.google\.com\/v3\/signin\/challenge/);
  assert.match($("login-actions").innerHTML, /data-act="verify"/);
  assert.match($("login-actions").innerHTML, /data-act="recheck"/);
  assert.match($("login-actions").innerHTML, /data-act="logout"/);

  $("login-actions").onclick({ target: { dataset: { act: "verify" } } });
  assert.deepEqual(opened, ["https://accounts.google.com/v3/signin/challenge"]);

  // 恶意 javascript: 链接不得渲染也不得打开
  box.__paint({
    loggedIn: false,
    verificationRequired: true,
    verifyUrl: "javascript:alert(1)",
    error: "⚠ Verification Required",
  }, { id: "antigravity" });
  assert.doesNotMatch($("login-state").innerHTML, /javascript:/);
  assert.doesNotMatch($("login-actions").innerHTML, /data-act="verify"/);
});
