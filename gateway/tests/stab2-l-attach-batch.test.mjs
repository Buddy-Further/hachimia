// 第二份稳定性报告 BUG-A06：安卓原生壳分享上传前锁住发起草稿 ownerToken，
// 迟到结果按原归属落回，不残留旧网页 PICK_SEQ / toPage 附件桥。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

const java = fs.readFileSync(new URL("../../android/java/ha/chi/mia/MainActivity.java", import.meta.url), "utf8");
const shareHelper = fs.readFileSync(new URL("../../android/java/ha/chi/mia/MainBridgeShareHelper.java", import.meta.url), "utf8");
const bridgeEvents = fs.readFileSync(new URL("../../android/java/ha/chi/mia/ui/shell/NativeBridgeEventsHelper.java", import.meta.url), "utf8");

test("安卓原生壳：分享上传前锁住发起草稿 ownerToken，迟到结果按原归属落回且无旧 PICK_SEQ 残留", () => {
  assert.ok(!java.includes("PICK_SEQ") && !java.includes('toPage("ccapp-attach-') && !java.includes("showWeb("),
    "MainActivity 不应残留旧网页 PICK_SEQ 或 toPage 附件桥");
  assert.ok(shareHelper.includes("String ownerToken = shareSink.captureOwner();")
    && shareHelper.includes("uploadAndAttachShares(ownerToken, uris)")
    && shareHelper.includes("shareSink.attachItems(safeOwner, uploaded)"),
    "MainBridgeShareHelper 必须在启动后台上传前捕获 ownerToken 并在收尾按原归属附回");
  assert.ok(bridgeEvents.includes("captureShareOwner()")
    && bridgeEvents.includes("composerView.captureOwnerToken()")
    && bridgeEvents.includes("composerView.addAttachment(targetOwner,"),
    "NativeBridgeEventsHelper 应按发起草稿的 ownerToken 归回迟到附件");
});
