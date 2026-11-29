#!/usr/bin/env node
// cc-seal.mjs —— 应用内终端包装（bin/agy）在发行版下的 Antigravity CLI 二进制完整性校验（fail-closed）。
// 用法：node cc-seal.mjs --verify-only [agy 二进制路径]
//       node cc-seal.mjs <工作目录> -- <包装给的参数…> -- <用户的参数…>（兼容旧调用形态，校验通过后原样回显参数）
// 退出码：0 校验通过；2 参数错误；4 agy 程序路径越界或 sha256 核验未通过。
import fs from "node:fs";
import path from "node:path";
// stdout 只放结果：网关模块的日志改走 stderr（先改再加载模块）
console.log = (...a) => process.stderr.write(a.join(" ") + "\n");
const { sealed } = await import("../gw/edition.mjs");
const { tr, tz, HERE } = await import("../gw/config.mjs");

const q = (s) => "'" + String(s).replace(/'/g, "'\\''") + "'";
const argv = process.argv.slice(2);
const verifyOnly = argv[0] === "--verify-only";
let ours = [], user = [];
if (!verifyOnly) {
  const i1 = argv.indexOf("--", 1), i2 = argv.indexOf("--", i1 + 1);
  if (i1 < 0 || i2 < 0) { process.stderr.write("cc-seal: bad arguments\n"); process.exit(2); }
  ours = argv.slice(i1 + 1, i2);
  user = argv.slice(i2 + 1);
}

// 开发版：跳过封口校验
if (!sealed()) {
  if (!verifyOnly) process.stdout.write([...ours, ...user].map(q).join(" ") + "\n");
  process.exit(0);
}

// agy 程序本身：和网关起的一样（gw/claudeseal.mjs），没有本地清单或和清单对不上就不起（fail-closed）
const { claudeSeal } = await import("../gw/claudeseal.mjs");
const { PATHS } = await import("../gw/config.mjs");
// 和 bin/agy 最后 exec 的是同一条路径：发行部署布局下以随包目录推算出的应用私有 home 为不可变锚点，
// 防止终端里改 HOME / CCAPP_HOME / CCAPP_AGY 伪造镜像路径与 manifest 绕过核验；非部署/测试环境回退 process.env.HOME
const siblingHome = path.basename(HERE) === "app" ? path.resolve(HERE, "..", "home") : "";
const home = (process.env.CCAPP_TEST !== "1" && siblingHome && fs.existsSync(siblingHome))
  ? siblingHome
  : (process.env.HOME || "/nonexistent");
const agyDef = path.join(home, ".local", "share", "hachimia", "agy", "current", "agy");
const BIN = (process.env.CCAPP_TEST !== "1" && siblingHome && fs.existsSync(siblingHome))
  ? agyDef
  : (fs.existsSync(agyDef) ? agyDef : (PATHS.agy && fs.existsSync(PATHS.agy) ? PATHS.agy : agyDef));
const reqBin = verifyOnly && argv[1] ? argv[1] : "";
if (reqBin) {
  let realReq = "", realDef = "";
  try { realReq = fs.realpathSync(reqBin); } catch {}
  try { realDef = fs.realpathSync(BIN); } catch {}
  if (!realReq || !realDef || realReq !== realDef) {
    const m = tz("Antigravity CLI 程序核验没过，这次没有运行：{why}", { why: "untrusted binary path override" });
    process.stderr.write("hachimia: " + m + "\nhachimia: " + tr("en", m) + "\n");
    process.exit(4);
  }
}
const cs = await claudeSeal(BIN, { home }).catch((e) => ({ ok: false, why: e.message }));
if (cs.ok === false) {
  const m = tz("Antigravity CLI 程序核验没过，这次没有运行：{why}", { why: String(cs.why || "") });
  process.stderr.write("hachimia: " + m + "\nhachimia: " + tr("en", m) + "\n");
  process.exit(4);
}
if (!verifyOnly) process.stdout.write([...ours, ...user].map(q).join(" ") + "\n");
process.exit(0);
