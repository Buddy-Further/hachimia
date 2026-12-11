// 稳定性报告 FIND-027 / FIND-034：
// 安卓侧原生附件与分享交接：上传前加计数、收尾减计数并附入输入栏，MainActivity 不残留旧网页附件事件。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

const java = fs.readFileSync(new URL("../../android/java/ha/chi/mia/MainActivity.java", import.meta.url), "utf8");
const shareHelper = fs.readFileSync(new URL("../../android/java/ha/chi/mia/MainBridgeShareHelper.java", import.meta.url), "utf8");
const shellJava = fs.readFileSync(new URL("../../android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java", import.meta.url), "utf8");
const actionClient = fs.readFileSync(new URL("../../android/java/ha/chi/mia/ui/net/NativeActionClient.java", import.meta.url), "utf8");

test("安卓侧 P4 原生附件与分享交接：上传前加计数、收尾减计数并附入输入栏，MainActivity 零旧网页事件", () => {
  assert.ok(java.includes("bridgeShare.onNewIntent(i)") && java.includes("p0Shell.onActivityResult(req, res, data)"),
    "MainActivity 应将分享与文件选择回调交由 MainBridgeShareHelper 与 p0Shell");
  assert.ok(java.includes("SHARE_MAX") && java.includes("BIG_ATTACH"),
    "MainActivity 应保留 SHARE_MAX 与 BIG_ATTACH 常量");
  assert.ok(!java.includes('toPage("ccapp-attach-') && !java.includes("showWeb("),
    "MainActivity 不应残留旧网页附件事件或 showWeb");
  const upAt = shareHelper.indexOf("shareSink.adjustUploading(safeOwner, 1);");
  const thAt = shareHelper.indexOf('new Thread(() -> {', upAt);
  const doneAt = shareHelper.indexOf("shareSink.adjustUploading(safeOwner, -1);", thAt);
  assert.ok(upAt > 0 && thAt > upAt && doneAt > thAt,
    "MainBridgeShareHelper 应在后台上传线程前加上传计数、在 finally 收尾减计数");
  assert.ok(shellJava.includes("onActivityResult(") && actionClient.includes("uploadUriStream("),
    "NativeWorkspaceShell 与 NativeActionClient 承担原生选择回传与流式上传");
});
