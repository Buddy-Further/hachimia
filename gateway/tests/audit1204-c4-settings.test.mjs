// 12-04 审计 Component 4：Updater.java 渠道版本回落契约锚点
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

test("P1-10：agy 卸载后（missing）宿主无 latest 时按渠道回落，不再回「先检查更新」", () => {
  const up = fs.readFileSync(new URL("../../android/java/ha/chi/mia/Updater.java", import.meta.url), "utf8");
  assert.ok(up.includes("ver = claudeApplyVer(ver, claude.latest, env.claudeOff(), channel(), pinVer());"), "宿主 apply 里统一走回落逻辑");
  assert.ok(up.includes("static String claudeApplyVer(String ver, String latest, boolean off, String channel, String pin)"), "回落逻辑是可单测的静态函数（Java 单测见 UpdaterDevkitStagedTest）");
});
