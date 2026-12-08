#!/usr/bin/env node
// chaos-gateway-probe.mjs —— L5 双回环网关安全压测探针（只打独立测试端口或非破坏只读/鉴权拒收边界，绝不 SIGKILL 主力 ha.chi.mia）
// 用法：node scripts/chaos-gateway-probe.mjs [--host 127.0.0.1] [--port 9795] [--conns 40]
import http from "node:http";
import net from "node:net";

const args = process.argv.slice(2);
const flag = (k, d) => { const i = args.indexOf(k); return i >= 0 && i + 1 < args.length ? args[i + 1] : d; };
const host = flag("--host", "127.0.0.1");
const port = Number(flag("--port", "9795"));
const conns = Math.min(120, Math.max(4, Number(flag("--conns", "40"))));

function req(path, { method = "GET", headers = {}, body = null, timeoutMs = 4000 } = {}) {
  return new Promise((resolve) => {
    const r = http.request({ host, port, path, method, headers, timeout: timeoutMs }, (res) => {
      let n = 0;
      res.on("data", (c) => { n += c.length; });
      res.on("end", () => resolve({ ok: true, status: res.statusCode, bytes: n }));
    });
    r.on("timeout", () => { r.destroy(); resolve({ ok: false, err: "timeout" }); });
    r.on("error", (e) => resolve({ ok: false, err: e.code || e.message }));
    if (body) r.write(body);
    r.end();
  });
}

function halfOpenRst() {
  return new Promise((resolve) => {
    const s = net.connect({ host, port });
    s.setNoDelay(true);
    s.on("connect", () => { s.resetAndDestroy ? s.resetAndDestroy() : s.destroy(); resolve(true); });
    s.on("error", () => resolve(false));
  });
}

async function main() {
  console.log(`=== L5 Chaos Gateway Probe (${host}:${port}, conns=${conns}) ===`);
  // 1. 探测目标可达性
  const ping = await req("/api/health");
  if (!ping.ok) {
    console.log(`SKIP: 目标 ${host}:${port} 未监听 (${ping.err})，跳过实时网关注入（绝不启动或终止主力进程）`);
    process.exit(0);
  }
  console.log(`1) 基线存活探测: status=${ping.status}`);

  // 2. 跨回环/缺鉴权越权探测（必须全部拒绝 401/403/404，绝不得 200 放行私密端点）
  const unauthPaths = ["/api/sessions", "/api/settings", "/api/files?dir=/", "/api/native/events"];
  let leaked = 0;
  for (const p of unauthPaths) {
    const r = await req(p, { headers: { "X-Forwarded-For": "127.0.0.2", "Origin": "https://evil.example" } });
    if (r.ok && r.status === 200) leaked++;
    console.log(`2) 越权探测 ${p.padEnd(22)} -> status=${r.status ?? r.err}`);
  }

  // 3. 畸形超大截断 JSON 轰炸（2MB 不闭合 JSON）
  const malformed = '{"chaos":"' + "A".repeat(2 * 1024 * 1024);
  const malRes = await req("/api/sessions", {
    method: "POST",
    headers: { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(malformed) },
    body: malformed,
    timeoutMs: 5000,
  });
  console.log(`3) 2MB 截断 JSON 轰炸 -> status=${malRes.status ?? malRes.err}`);

  // 4. 并发半连接 RST 风暴 + 同步存活确认
  await Promise.all(Array.from({ length: conns }, () => halfOpenRst()));
  const after = await req("/api/health");
  console.log(`4) ${conns} 并发 RST 风暴后存活校验 -> status=${after.status ?? after.err}`);

  const pass = leaked === 0 && after.ok;
  console.log(pass ? "🟢 L5 PASS (0 越权放行 · 畸形包/RST 风暴后服务稳定存活)" : `🔴 L5 FAIL (leaked=${leaked} afterOk=${after.ok})`);
  process.exit(pass ? 0 : 1);
}

main();
