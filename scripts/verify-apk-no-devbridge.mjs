#!/usr/bin/env node
// verify-apk-no-devbridge.mjs —— 正式包成品 APK 二次验尸（护栏 5 / 安全红线）
// 强断言正式发布 APK 的 AndroidManifest.xml 与 classes*.dex 绝不含 DevBridgeProvider / DEV_BRIDGE / sharedUserId
// 用法：node scripts/verify-apk-no-devbridge.mjs <apkPath> [aapt2Bin] [--allow-dev-client]
import fs from "node:fs";
import zlib from "node:zlib";
import { spawnSync } from "node:child_process";

const args = process.argv.slice(2);
const allowDevClient = args.includes("--allow-dev-client");
const pos = args.filter((a) => !a.startsWith("--"));
const apkPath = pos[0];
const aapt2Bin = pos[1] || "aapt2";

if (!apkPath || !fs.existsSync(apkPath)) {
  console.error("✗ verify-apk-no-devbridge: 找不到 APK：" + (apkPath || "(空)"));
  process.exit(1);
}

/** 读取 ZIP 中央目录并解压指定条目（零外部依赖，兼容 Android APK） */
function readApkEntries(buf) {
  let eocd = buf.length - 22;
  while (eocd >= 0 && buf.readUInt32LE(eocd) !== 0x06054b50) eocd--;
  if (eocd < 0) throw new Error("无效 APK（找不到 ZIP EOCD）");
  const count = buf.readUInt16LE(eocd + 10);
  const cdOff = buf.readUInt32LE(eocd + 16);
  const out = new Map();
  let p = cdOff;
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(p) !== 0x02014b50) throw new Error("ZIP 中央目录损坏");
    const method = buf.readUInt16LE(p + 10);
    const compSize = buf.readUInt32LE(p + 20);
    const nameLen = buf.readUInt16LE(p + 28);
    const extraLen = buf.readUInt16LE(p + 30);
    const commentLen = buf.readUInt16LE(p + 32);
    const localOff = buf.readUInt32LE(p + 42);
    const name = buf.toString("utf8", p + 46, p + 46 + nameLen);
    p += 46 + nameLen + extraLen + commentLen;
    if (name !== "AndroidManifest.xml" && !/^classes\d*\.dex$/.test(name)) continue;
    const lNameLen = buf.readUInt16LE(localOff + 26);
    const lExtraLen = buf.readUInt16LE(localOff + 28);
    const dataStart = localOff + 30 + lNameLen + lExtraLen;
    const raw = buf.subarray(dataStart, dataStart + compSize);
    let data;
    if (method === 0) data = raw;
    else if (method === 8) data = zlib.inflateRawSync(raw);
    else throw new Error(`不支持的 ZIP 压缩方式 ${method}（${name}）`);
    out.set(name, data);
  }
  return out;
}

function containsNeedle(buf, needle) {
  if (buf.includes(Buffer.from(needle, "utf8"))) return true;
  if (buf.includes(Buffer.from(needle, "utf16le"))) return true;
  return false;
}

const apkBuf = fs.readFileSync(apkPath);
const entries = readApkEntries(apkBuf);
const manifest = entries.get("AndroidManifest.xml");
if (!manifest) {
  console.error("✗ APK 缺少 AndroidManifest.xml：" + apkPath);
  process.exit(1);
}
const dexNames = [...entries.keys()].filter((n) => /^classes\d*\.dex$/.test(n)).sort();
if (dexNames.length === 0) {
  console.error("✗ APK 缺少 classes.dex：" + apkPath);
  process.exit(1);
}

const findings = [];

// 1. 二进制 AndroidManifest.xml 扫描（同时扫 UTF-8 与 UTF-16LE 字符串池）
const manifestBanned = allowDevClient
  ? ["DevBridgeProvider", "ha.chi.mia.devbridge", "sharedUserId"]
  : ["DevBridgeProvider", "ha.chi.mia.devbridge", "ha.chi.mia.permission.DEV_BRIDGE", "sharedUserId"];
for (const token of manifestBanned) {
  if (containsNeedle(manifest, token)) {
    findings.push(`AndroidManifest.xml 二进制检出违禁标识: ${token}`);
  }
}

// 2. 若本机或 CI 存在 aapt2，再做一次解码态 xmlstrings/xmltree 复核
const dump = spawnSync(aapt2Bin, ["dump", "xmlstrings", apkPath, "--file", "AndroidManifest.xml"], { encoding: "utf8" });
if (dump.status === 0) {
  for (const token of manifestBanned) {
    if (dump.stdout.includes(token)) {
      findings.push(`aapt2 xmlstrings 检出违禁标识: ${token}`);
    }
  }
} else {
  const tree = spawnSync(aapt2Bin, ["dump", "xmltree", apkPath, "--file", "AndroidManifest.xml"], { encoding: "utf8" });
  if (tree.status === 0) {
    for (const token of manifestBanned) {
      if (tree.stdout.includes(token)) {
        findings.push(`aapt2 xmltree 检出违禁标识: ${token}`);
      }
    }
  }
}

// 3. classes*.dex 二进制字节码验尸
const dexBanned = ["Lha/chi/mia/DevBridgeProvider;", "DevBridgeProvider"];
for (const dexName of dexNames) {
  const dexBuf = entries.get(dexName);
  for (const token of dexBanned) {
    if (dexBuf.includes(Buffer.from(token, "utf8"))) {
      findings.push(`${dexName} 检出违禁类/字符串: ${token}`);
    }
  }
}

if (findings.length) {
  console.error(`✗ APK 产物验尸失败（${apkPath}）：`);
  for (const f of findings) console.error("  - " + f);
  process.exit(1);
}
console.log(`✓ APK 产物验尸通过（${apkPath} · Manifest + ${dexNames.length} 个 dex 均无 DevBridgeProvider）`);
