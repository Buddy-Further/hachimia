// 199-1-05：别的应用分享文件进来，先问再拷；拷进来的记清单，附件栏移除 / 草稿丢弃时删，发出去就划掉（源码断言，壳侧要真机验）
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "..");
const rd = (p) => fs.readFileSync(path.join(ROOT, p), "utf8");
const MA = rd("android/java/ha/chi/mia/MainActivity.java");
const SH = rd("android/java/ha/chi/mia/MainBridgeShareHelper.java");
const NHB = rd("android/java/ha/chi/mia/NativeHostBridge.java");
const body = (src, head) => { const i = src.indexOf(head); assert.ok(i >= 0, head); return src.slice(i, src.indexOf("\n    }\n", i)); };

test("有文件时先弹过 guard 的确认框，点「收下」才上传；只有文字不问", () => {
  const handle = body(MA, "private void handle(Intent i)");
  assert.match(handle, /Intent\.ACTION_SEND\.equals\(a\)[\s\S]*?bridgeShare\.onNewIntent\(i\)/);
  const rs = body(SH, "private void receiveShare(Intent i)");
  const ask = rs.indexOf("收下分享的文件？"), accept = rs.lastIndexOf("acceptSharedUris(uris, text)");
  assert.ok(ask > 0 && accept > ask, "确认框要在后台接收之前");
  assert.match(rs, /setPositiveButton\(Tr\.t\("收下"\), \(x, w\) -> acceptSharedUris\(uris, text\)\)/);
  assert.match(rs, /dialogGuard\.guard\(d, DialogInterface\.BUTTON_POSITIVE\)/);
  assert.match(rs, /if \(uris\.isEmpty\(\)\) \{[\s\S]*?shareSink\.insertDraft\([\s\S]*?return;/);
  assert.doesNotMatch(rs, /new Thread\(/, "接收分享问询前不能起线程");
});

test("上传成功才附到输入栏；限制只收工作区/非私有目录且 MainActivity 零 Web 桥接残留", () => {
  const up = body(SH, "private Thread uploadAndAttachShares(");
  assert.match(up, /if \(res\.ok\(\) && res\.item\(\) != null\) \{[\s\S]*?uploaded\.add\(/);
  assert.match(up, /if \(!uploaded\.isEmpty\(\)\) \{[\s\S]*?shareSink\.attachItems\(safeOwner, uploaded\);/);
  assert.match(NHB, /checkNotOwnPrivateUri\(ctx, uri\)/);
  assert.doesNotMatch(MA, /\bCCApp\b|addJavascriptInterface|writeGatewayCookie|showWeb\(/);
  assert.match(rd("gateway/web/theme.js"), /const KEYED = \[[^\]]*"shareDone"[^\]]*"inputFocus"[^\]]*\]/);
});

test("界面：移除附件、/clear、草稿被挤掉时删；正常发出只划掉", () => {
  const c = rd("gateway/web/app/05-composer.js");
  assert.match(body(c, "function removeAttachment(a)"), /shareDone\(\[a\], true\)/);
  assert.match(c, /typed === "\/new"\) \{\s*if \(fromInput\) \{[^}]*clearAttachments\(true\)/);
  assert.match(c, /keys\.slice\(30\)\) \{ shareDone\(all\[k\]\.att, true\);/);
  assert.match(c, /const mine = [^\n]*\n\s*if \(fromInput\) \{ inputEl\.value = ""; autoGrow\(\); clearAttachments\(\); \}/);
  assert.match(body(c, "function clearAttachments(drop)"), /shareDone\(state\.attachments, drop\)/);
});

test("新文案都有 9 种译文", () => {
  for (const l of ["ar", "en", "es", "fr", "id", "ja", "ko", "ru", "zh-Hant"]) {
    const o = JSON.parse(rd(`android/assets/i18n/java-${l}.json`));
    for (const k of ["来源不明的应用", "收下分享的文件？", "收下", "不收"]) assert.ok(o[k], `${l} 缺 ${k}`);
    assert.ok(Object.keys(o).some((k) => k.startsWith("「{0}」要放 {1} 个文件进工作区的 uploads/")), l);
  }
});
