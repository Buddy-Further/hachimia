// e 组 FIND-043：权限超时由网关标记 expired: true，不冒充用户拒绝。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

test("FIND-043：run.mjs 权限超时标记 expired: true", () => {
  const runSrc = fs.readFileSync(path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "gw", "run.mjs"), "utf8");
  assert.match(runSrc, /expired: true/);
});
