#!/usr/bin/env node
// diff-ui-parity.mjs —— 自动对比 Chromium web-spec.json 与真机 native-spec.json，
// 输出精确到 0.5dp / 1px 的红绿差异表，彻底取代肉眼截屏找茬。
// 用法：node scripts/diff-ui-parity.mjs <web-spec.json> [native-spec.json]
import fs from "node:fs";

const webPath = process.argv[2];
const candidates = [
  process.argv[3],
  "/sdcard/Download/hachimia-parity/native-spec.json",
  "/sdcard/hachimia/parity/native-spec.json",
].filter(Boolean);
const nativePath = candidates.find((p) => fs.existsSync(p));

if (!webPath || !fs.existsSync(webPath)) {
  console.error("用法: node scripts/diff-ui-parity.mjs <web-spec.json> [native-spec.json]");
  process.exit(2);
}
if (!nativePath) {
  console.error("找不到原生快照（已查 /sdcard/Download/hachimia-parity/ 与 /sdcard/hachimia/parity/）。");
  console.error("请先在 dev 包「外观与排版」底部点一次「Dev · 导出 UI 自检快照」。");
  process.exit(1);
}

const web = JSON.parse(fs.readFileSync(webPath, "utf8"));
const nat = JSON.parse(fs.readFileSync(nativePath, "utf8"));

const rows = [];
const cmpNum = (label, wv, nv, tol = 1.5, unit = "dp") => {
  if (wv == null || nv == null) {
    rows.push({ status: "WARN", label, web: String(wv), native: String(nv), delta: "missing" });
    return;
  }
  const d = Math.round((nv - wv) * 100) / 100;
  const ok = Math.abs(d) <= tol;
  rows.push({ status: ok ? "PASS" : "FAIL", label, web: `${wv}${unit}`, native: `${nv}${unit}`, delta: `${d >= 0 ? "+" : ""}${d}${unit}` });
};
const cmpEq = (label, wv, nv) => {
  const ok = String(wv).toLowerCase() === String(nv).toLowerCase();
  rows.push({ status: ok ? "PASS" : "FAIL", label, web: String(wv), native: String(nv), delta: ok ? "=" : "DIFF" });
};

const wc = web.scenes.chat || {};
const wg = web.scenes.geometry || {};
const wdo = web.scenes.drawerOpen || {};
const wdf = web.scenes.drawerFoldedAndMore || {};
const nc = nat.scenes.composer || {};
const nt = nat.scenes.tgroup || {};
const ns = nat.scenes.singleSteps || {};
const nb = nat.scenes.chatBlocks || {};
const nd = nat.scenes.drawer || {};
const ndo = nd.open || {};
const ndf = nd.foldedAndMore || {};

// 1. Composer
cmpNum("composerInner.h", wc.composerInner?.h, nc.composerInner?.h, 1.5);
cmpNum("btnPlus.w", wc.btnPlus?.w, nc.btnPlus?.w, 1.0);
cmpNum("btnPlus.h", wc.btnPlus?.h, nc.btnPlus?.h, 1.0);
cmpNum("btnPlus.cyDelta", wc.btnPlus?.cyDeltaFromParent, nc.btnPlus?.cyDeltaFromParent, 1.0);
cmpNum("input.h", wc.input?.h, nc.input?.h, 1.5);
cmpNum("input.cyDelta", wc.input?.cyDeltaFromParent, nc.input?.cyDeltaFromParent, 1.0);
cmpNum("btnSend.w", wc.btnSend?.w, nc.btnSend?.w, 1.0);
cmpNum("btnSend.h", wc.btnSend?.h, nc.btnSend?.h, 1.0);
cmpNum("btnSend.cyDelta", wc.btnSend?.cyDeltaFromParent, nc.btnSend?.cyDeltaFromParent, 1.0);
cmpNum("btnSend.iconW", wc.btnSendSvg?.w, nc.btnSend?.iconW, 1.5);

// 2. ToolGroup & ToolStep
cmpNum("tgroupHead.h", wc.tgroupHead?.h, nt.tgroupHead?.h, 2.5);
cmpNum("tgHeadToBodyGap", wg.tgHeadToBodyGap, nt.tgHeadToBodyGap, 1.0);
cmpNum("tgHeadLeftToBodyLeft", wg.tgHeadLeftToBodyLeft, nt.tgHeadLeftToBodyLeft, 1.0);
const chevRotated = nt.tgroupHeadChev?.text === "▶" && Math.abs((nt.tgroupHeadChev?.rotation ?? 0) - 90) < 1;
cmpEq("tgroupHead.chev", "▼", chevRotated ? "▼" : nt.tgroupHeadChev?.text);
cmpNum("tgroupHeadChev.fs", wc.tgroupHeadChev?.fontSize, nt.tgroupHeadChev?.textSizeDp, 1.0, "sp");
cmpNum("tgroupHeadCount.fs", wc.tgroupHeadCount?.fontSize, nt.tgroupHeadCount?.textSizeDp, 1.0, "sp");
cmpEq("tgroupHeadSum.color", wc.tgroupHeadSum?.color, nt.tgroupHeadSum?.color);
cmpNum("stepsToolHead.h", wc.toolHead?.h, nt.stepsToolHead?.h, 2.5);
cmpNum("singleStepsHead.h", wc.singleStepsHead?.h, ns.singleStepsHead?.h, 2.5);
cmpEq("singleStepsDivider.visible", true, ns.singleStepsDivider?.visible);

// 3. Chat Blocks
cmpNum("userBubble.h", wc.userBubble?.h, nb.userBubble?.h, 4.0);
cmpNum("asstWho.fs", wc.asstWho?.fontSize, nb.asstWhoLabel?.textSizeDp, 1.0, "sp");
cmpEq("asstWho.color", wc.asstWho?.color, nb.asstWhoLabel?.color);
cmpNum("msgActBtn.w", wc.msgActBtn?.w, nb.msgActBtn?.w, 1.0);
cmpNum("msgActBtn.h", wc.msgActBtn?.h, nb.msgActBtn?.h, 1.0);
cmpNum("asstHr.h", wc.asstHr?.h, nb.asstHr?.h, 1.0);

// 4. Drawer (open + folded + more)
cmpNum("drawer.sideHead.h", wdo.sideHead?.h, ndo.sideHead?.h, 2.0);
cmpNum("drawer.sideNew.h", wdo.sideNew?.h, ndo.sideNew?.h, 2.5);
cmpNum("drawer.navItem.h", wdo.navItem?.h, ndo.navItem?.h, 2.0);
cmpNum("drawer.srItem.h", wdo.srItem?.h, ndo.srItem?.h, 2.0);
cmpNum("drawer.srItemActive.h", wdo.srItemActive?.h, ndo.srItemActive?.h, 2.0);
cmpNum("drawer.sideAcct.h", wdo.sideAcct?.h, ndo.sideAcct?.h, 3.0);
cmpNum("drawer.foldedBadge.h", wdf.srGroupFoldedBadge?.h, ndf.srGroupFoldedBadge?.h, 1.5);
cmpNum("drawer.navSubItem.h", wdf.navSubItem?.h, ndf.navSubItem?.h, 2.0);
cmpNum("drawer.navCustomize.h", wdf.navCustomize?.h, ndf.navCustomize?.h, 2.0);
cmpEq("drawer.activeLeakedWhenFolded", false, nd.activeLeakedWhenFolded);

// 5. Border snapping check
const density = nat.meta?.density || 1;
const expectedBorder1 = Math.max(1, Math.floor(1 * density));
cmpEq("borderPx(1f) == floor(density)", expectedBorder1, nat.meta?.borderPx1);

const fails = rows.filter((r) => r.status === "FAIL");
const warns = rows.filter((r) => r.status === "WARN");
console.log(`\nUI Parity Diff (${nativePath})`);
console.log(`Web ${web.meta?.skin}/${web.meta?.theme} vs Native ${nat.meta?.skin}/${nat.meta?.dark ? "dark" : "light"} @ density=${density}`);
console.log("─".repeat(88));
for (const r of rows) {
  const icon = r.status === "PASS" ? "✓" : (r.status === "WARN" ? "!" : "✗");
  console.log(`${icon} ${r.label.padEnd(32)} web=${r.web.padEnd(12)} native=${r.native.padEnd(12)} Δ=${r.delta}`);
}
console.log("─".repeat(88));
console.log(`PASS=${rows.length - fails.length - warns.length}  FAIL=${fails.length}  WARN=${warns.length}`);
process.exit(fails.length > 0 ? 1 : 0);
