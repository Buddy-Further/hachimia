// 全仓「并发下载 502 / 事件循环阻塞 / 宿主拦截竞态 + 新工具包下中转桥生命周期」回归测试
import "../gw/config.mjs";
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG } from "../gw/config.mjs";

const root = process.cwd();

test("G-P0-6 usage.mjs: 导入 execFile 不再在 ccMem / 内存查询路径抛出 ReferenceError", async () => {
  const src = fs.readFileSync(path.join(root, "gateway", "gw", "usage.mjs"), "utf8");
  assert.match(src, /import\s*\{[^}]*\bexecFile\b[^}]*\}\s*from\s*"node:child_process"/, "usage.mjs 必须导入 execFile");
  const mod = await import("../gw/usage.mjs");
  assert.equal(typeof mod.routeUsage, "function");
});

test("G-P0-1/G-P1-1 components.mjs: recMap 缓存命中与失效、compStart 先占位再删旧暂存", () => {
  const src = fs.readFileSync(path.join(root, "gateway", "gw", "components.mjs"), "utf8");
  assert.ok(src.includes("COMP_REC_CACHE"), "compRecordInfo 应按 stat 键缓存大记录解析结果");
  assert.ok(src.includes("const recMap = new Map()"), "compList 应单趟构建 recMap 传给 compUsers 避免 O(K^2) 读盘");
  assert.ok(!/compList\([^)]*\)\s*\{[\s\S]{0,600}compHealSkills\(/.test(src), "热路径 GET compList 不应同步执行 compHealSkills()");
  const m = /async function compStart\([\s\S]{0,4000}/.exec(src);
  assert.ok(m, "找到 compStart");
  const idxSet = m[0].indexOf("COMP_JOBS.set(");
  const idxRm = m[0].indexOf("rmTreeBatched(");
  assert.ok(idxSet > 0 && idxRm > 0 && idxSet < idxRm, "compStart 必须在 await rmTreeBatched 之前先在 COMP_JOBS 占位");
});

test("G-P0-2 modules.mjs: modStart 与 modRemove 通过 modStarting 锁防并发删装踩踏", () => {
  const src = fs.readFileSync(path.join(root, "gateway", "gw", "modules.mjs"), "utf8");
  assert.ok(src.includes("modStarting"), "modules.mjs 应使用 modStarting 锁覆盖异步 rmTreeBatched 窗口");
});

test("G-P0-3/G-P1-4 archiver.mjs: extractOne 流背压 + previewEntry single-flight + 异步清理", () => {
  const src = fs.readFileSync(path.join(root, "gateway", "gw", "archiver.mjs"), "utf8");
  assert.ok(src.includes("PREV_INFLIGHT"), "previewEntry 应具备 single-flight 去重");
  assert.ok(src.includes('ws.once("drain"') || src.includes("ws.once('drain'"), "extractOne 应处理 ws.write 背压暂停/恢复");
  assert.ok(src.includes("async function sanitizeTree") && src.includes("async function collectSecretExcludes"), "大目录遍历应异步分片让出事件循环");
});

test("G-P0-4 storage.mjs: rmCheckedAsync 异步安全删除目录树且保留同步 rmChecked 导出", async () => {
  const mod = await import("../gw/storage.mjs");
  assert.equal(typeof mod.rmChecked, "function");
  assert.equal(typeof mod.rmCheckedAsync, "function");
  const base = path.join(CFG.workspace, "st-async-" + Date.now());
  const sub = path.join(base, "nested");
  fs.mkdirSync(sub, { recursive: true });
  fs.writeFileSync(path.join(sub, "a.txt"), "hello");
  const r = await mod.rmCheckedAsync(base, [CFG.workspace]);
  assert.equal(r.ok, true);
  assert.equal(fs.existsSync(base), false);
});

test("G-P1-5 integrity.mjs: 异步 anchor/seal/check 与同步语义一致", async () => {
  const integ = await import("../gw/integrity.mjs");
  const dir = path.join(CFG.workspace, "integ-async-" + Date.now());
  const file = path.join(dir, "s.jsonl");
  fs.mkdirSync(dir, { recursive: true });
  const sid = crypto.randomUUID();
  fs.writeFileSync(file, JSON.stringify({ type: "user", uuid: "u1", sessionId: sid, message: { role: "user", content: "hi" } }) + "\n");
  try {
    const syncA = integ.sessionAnchor(file);
    const asyncA = await integ.sessionAnchorAsync(file);
    assert.deepEqual(asyncA, syncA);
    await integ.sealSessionAsync(sid, file);
    const chk = await integ.checkSessionAsync(sid, file);
    assert.deepEqual(chk, integ.checkSession(sid, file));
    assert.equal(chk, null);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("fonts.mjs: 满额时先认重再判断数量，避免并发导入把已有字体的文件删掉", () => {
  const src = fs.readFileSync(path.join(root, "gateway", "gw", "fonts.mjs"), "utf8");
  const dupAt = src.indexOf("const dup = list.find((f) => f.sha === sha);");
  const limitAt = src.indexOf("if (list.length >= FONT_COUNT) { try { fs.unlinkSync(target);");
  assert.ok(dupAt > 0 && limitAt > 0, "找到字体去重与满额清理分支");
  assert.ok(dupAt < limitAt, "重复字体必须先返回 dup，不能落进满额时 unlink(target) 的分支");
});

test("A-P0-1..5 Android 宿主: ProofFlight 纪元/单飞、fetchStatic 限时限流、PAUSE_LOCK 引用计数与异步停网关", () => {
  const envSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "Env.java"), "utf8");
  const gwSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "GatewayService.java"), "utf8");
  const mainSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "MainActivity.java"), "utf8");
  assert.ok(envSrc.includes("class ProofFlight") && envSrc.includes("bootEpoch"), "Env.java 应使用 ProofFlight + bootEpoch 防跨代单飞污染");
  assert.ok(envSrc.includes("setConnectTimeout(1000)") && envSrc.includes("setReadTimeout(5000)"), "fetchStatic 应设短超时避免拖死 WebView 线程");
  assert.ok(gwSrc.includes("PAUSE_LOCK") && gwSrc.includes("pauseCount") && gwSrc.includes("killGatewayAsync"), "GatewayService 应采用 PAUSE_LOCK 引用计数与异步停网关");
  assert.ok(gwSrc.includes("shutdownIfIdle("), "watchFreeze 应快照 startSeq 并调用 shutdownIfIdle");
  assert.ok(/killGatewayAsync\(\(\) -> \{[\s\S]{0,400}?shouldFinishStop\(stopping, mySeq, startSeq\)/.test(gwSrc),
    "异步停机的收尾必须在杀完网关后复核 startSeq，用户重开界面时不能继续停");
  assert.ok(mainSrc.includes("DEVKIT_APPLYING") && mainSrc.includes("IK_LOCK"), "MainActivity 应具备 DEVKIT_APPLYING CAS 与 IK_LOCK");
  // pause 已改成引用计数：暂停窗口内想再踢一次网关，必须用不计数 pauseKick，
  // 否则「pause(true) 两次 + pause(false) 一次」会漏掉一次计数，放行后网关永远起不来
  const frSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "FactoryReset.java"), "utf8");
  assert.ok(gwSrc.includes("static void pauseKick()"), "GatewayService 应提供不改变引用计数的 pauseKick");
  assert.ok(mainSrc.includes("GatewayService.pauseKick();"), "deployAssets 的 finally 应用 pauseKick 补刀");
  assert.ok(frSrc.includes("GatewayService.pauseKick();"), "FactoryReset 的 finally 应用 pauseKick 补刀");
  // onBoot 异常隔离与主线程 Looper 投递：无 Looper 后台线程（ui-prove / WebView IO 线程）直接调 3 参 CookieManager.setCookie
  // 会抛 IllegalStateException；必须投递到主线程 Looper 调用且在 Env.invokeOnBoot 独立捕获，避免打翻 proveBootOnce 触发 61ms 死循环
  assert.ok(envSrc.includes("static void invokeOnBoot(") && /invokeOnBoot\([\s\S]{0,400}?catch \(Throwable /.test(envSrc),
    "Env.java 应通过 invokeOnBoot 独立隔离 onBoot 回调异常");
  assert.ok(envSrc.includes("fetchStatic 失败 ") && envSrc.includes("\" HTTP \" + code"),
    "Env.fetchStatic 应记录非 200 与异常日志而非静默吞错");
  // P4 单包原生切面：MainActivity 零 writeGatewayCookie / CookieManager.setCookie，showNative 接通 notifyGatewayReady()，隔离面统一禁 Cookie
  assert.ok(!mainSrc.includes("writeGatewayCookie") && !mainSrc.includes("CookieManager.setCookie"),
    "P4 MainActivity 不应再写入 WebView Cookie");
  assert.ok(/showNative\([\s\S]{0,1600}?Env\.onBoot\s*=\s*myOnBoot\s*=\s*\([^)]*\)\s*->\s*\{[\s\S]{0,200}?NativeHostBridge\.notifyGatewayReady\(\);\s*ui\.post\(/.test(mainSrc),
    "MainActivity.showNative 应将 Env.onBoot 接到 NativeHostBridge.notifyGatewayReady() 与 ui.post");
  const toolPaneSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "ui", "web", "ToolWebPane.java"), "utf8");
  assert.ok(toolPaneSrc.includes("setAcceptThirdPartyCookies(view, false)"),
    "ToolWebPane 应禁用第三方 Cookie 并保持随机 .invalid 虚拟源隔离（主进程 0 网关 Cookie）");
});

test("Shizuku & 静默自更新 502 防护：Priv 不用标准带参 waitFor/isAlive，Updater 前台静默装不提前杀网关", () => {
  const privSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "Priv.java"), "utf8");
  const updSrc = fs.readFileSync(path.join(root, "android", "java", "ha", "chi", "mia", "Updater.java"), "utf8");
  assert.ok(!privSrc.includes(".waitFor(timeoutMs"), "Priv.java 严禁对 ShizukuRemoteProcess 调用未重写的 Process.waitFor(long, TimeUnit)");
  assert.ok(!privSrc.includes("p.isAlive()"), "Priv.java 严禁对 ShizukuRemoteProcess 调用未重写的 Process.isAlive()");
  assert.ok(privSrc.includes("waitProcess(p, timeoutMs)") && privSrc.includes("processAlive(p)"), "Priv.java 应统一通过 waitProcess / processAlive 处理远端进程");
  assert.ok(privSrc.includes("stageLog = \"/data/local/tmp/upd-\""), "Priv.pipeInstall 应使用每次调用独占的日志路径防跨应用与残留污染");
  assert.ok(!updSrc.includes("Priv.granted() && !gatewayBusy()"), "Updater.java 静默安装前必须以实测 Priv.verified() 为准");
  assert.ok(/boolean fg = MainActivity\.appForeground\(\);\s*if \(!fg\) GatewayService\.pause\(true\);/.test(updSrc),
    "Updater.installApp 在界面处于前台时不应提前 pause(true) 杀掉网关导致全界面连环 502");
});
