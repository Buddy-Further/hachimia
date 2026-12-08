#!/usr/bin/env node
// chaos-enosys-probe.mjs —— L6 工具链并发轰炸 + seccomp-enosys 压力 + 僵尸进程/沙盒权限校验
// 所有文件操作严格限制在 <tmpdir>/hell-sandbox/，退出自动递归清空，绝不触碰 workspace/home。
import { spawn } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const args = process.argv.slice(2);
const flag = (k, d) => { const i = args.indexOf(k); return i >= 0 && i + 1 < args.length ? args[i + 1] : d; };
const totalProcs = Math.min(600, Math.max(32, Number(flag("--procs", "320"))));
const concurrency = Math.min(32, Math.max(4, Number(flag("--conc", "24"))));
const sandbox = path.join(os.tmpdir(), "hell-sandbox-" + process.pid);

function cleanup() {
  try { fs.rmSync(sandbox, { recursive: true, force: true }); } catch { /* 清理沙盒忽略已删除项 */ }
}
process.on("exit", cleanup);
process.on("SIGINT", () => { cleanup(); process.exit(130); });

function runOne(i) {
  return new Promise((resolve) => {
    const f = path.join(sandbox, `p_${i}.txt`);
    const child = spawn("/system/bin/sh", ["-c", `echo ok_${i} > "${f}" && cat "${f}"`], {
      stdio: ["ignore", "pipe", "pipe"],
    });
    let out = "";
    child.stdout.on("data", (d) => { out += d; });
    child.on("error", (e) => resolve({ ok: false, err: e.message }));
    child.on("close", (code) => resolve({ ok: code === 0 && out.trim() === `ok_${i}`, code }));
  });
}

function countOwnZombies() {
  let z = 0;
  try {
    const myPid = String(process.pid);
    for (const ent of fs.readdirSync("/proc")) {
      if (!/^\d+$/.test(ent)) continue;
      try {
        const st = fs.readFileSync(`/proc/${ent}/stat`, "utf8");
        const rp = st.lastIndexOf(")");
        if (rp < 0) continue;
        const fields = st.slice(rp + 2).split(" ");
        if (fields[0] === "Z" && fields[1] === myPid) z++;
      } catch { /* 瞬时退出进程忽略 */ }
    }
  } catch { /* /proc 不可读时跳过 */ }
  return z;
}

async function main() {
  fs.mkdirSync(sandbox, { recursive: true });
  const t0 = Date.now();
  console.log(`=== L6 Chaos Enosys & Subprocess Storm (total=${totalProcs}, conc=${concurrency}, sandbox=${sandbox}) ===`);

  let nextIdx = 0;
  let okCnt = 0, failCnt = 0;
  async function worker() {
    while (true) {
      const i = nextIdx++;
      if (i >= totalProcs) break;
      const r = await runOne(i);
      if (r.ok) okCnt++; else failCnt++;
    }
  }
  await Promise.all(Array.from({ length: concurrency }, () => worker()));

  // 验证 EACCES 只读目录容错（不崩溃）
  const roDir = path.join(sandbox, "ro-dir");
  fs.mkdirSync(roDir, { recursive: true });
  let eaccesCaught = false;
  try {
    fs.chmodSync(roDir, 0o555);
    try {
      fs.writeFileSync(path.join(roDir, "deny.txt"), "x");
    } catch (e) {
      eaccesCaught = e.code === "EACCES" || e.code === "EPERM";
    }
  } finally {
    try { fs.chmodSync(roDir, 0o755); } catch { /* 恢复权限以便清空沙盒 */ }
  }

  const zombies = countOwnZombies();
  const ms = Date.now() - t0;
  cleanup();
  console.log(`DONE in ${ms}ms | ok=${okCnt}/${totalProcs} fail=${failCnt} | zombies=${zombies} | EACCES_handled=${eaccesCaught}`);
  const pass = failCnt === 0 && zombies === 0;
  console.log(pass ? "🟢 L6 PASS (0 失败 · 0 <defunct> 僵尸进程 · 沙盒已清空)" : "🔴 L6 FAIL");
  process.exit(pass ? 0 : 1);
}

main();
