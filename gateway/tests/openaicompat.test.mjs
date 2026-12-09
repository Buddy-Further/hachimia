import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import zlib from "node:zlib";
import { test, after } from "node:test";
import assert from "node:assert/strict";

const tmpHome = fs.mkdtempSync(path.join(os.tmpdir(), "openaicompat-test-"));
process.env.CCAPP_TEST = "1";
process.env.CCAPP_HOME = tmpHome;

const {
  OPENAI_MODEL_RE,
  chatUrl,
  closeOpenAiIngress,
  ensureOpenAiIngress,
  modelsUrlOf,
  normalizeBase,
  openAiIngressFor,
} = await import("../gw/openaicompat.mjs");
const { RUNS } = await import("../gw/runs.mjs");
const {
  isProviderUsable,
  providerById,
  testProvider,
  upsertProvider,
} = await import("../gw/providers.mjs");
const { agyEnv, isGeminiApiKey } = await import("../gw/claude.mjs");
const { learnWindow, withConfigured } = await import("../gw/models.mjs");
const { extractAcpUsage } = await import("../gw/acp-events.mjs");

after(() => {
  closeOpenAiIngress();
  try { fs.rmSync(tmpHome, { recursive: true, force: true }); } catch { /* 清理临时目录失败可忽略 */ }
});

async function startUpstream(handler) {
  const srv = http.createServer(handler);
  await new Promise((ok) => srv.listen(0, "127.0.0.1", ok));
  const { port } = srv.address();
  return {
    baseUrl: `http://127.0.0.1:${port}/v1`,
    close: () => new Promise((ok) => {
      try { srv.closeAllConnections?.(); } catch { /* 忽略清理异常 */ }
      srv.close(() => ok());
    }),
  };
}

function readReqBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

test("normalizeBase / chatUrl / modelsUrlOf 与模型名校验", () => {
  assert.equal(normalizeBase("https://api.openai.com"), "https://api.openai.com/v1");
  assert.equal(normalizeBase("https://api.openai.com/"), "https://api.openai.com/v1");
  assert.equal(normalizeBase("http://127.0.0.1:8787/v1/"), "http://127.0.0.1:8787/v1");
  assert.equal(chatUrl("https://api.openai.com"), "https://api.openai.com/v1/chat/completions");
  assert.equal(chatUrl("https://x.example/custom/chat/completions"), "https://x.example/custom/chat/completions");
  assert.equal(modelsUrlOf("https://x.example/custom/chat/completions"), "https://x.example/custom/models");
  assert.throws(() => normalizeBase("ftp://example.com/v1"), /http:\/\/ 或 https:\/\//);
  assert.throws(() => normalizeBase("https://user:pass@api.openai.com/v1"), /账号口令/);
  assert.equal(OPENAI_MODEL_RE.test("gpt-4o"), true);
  assert.equal(OPENAI_MODEL_RE.test("openai/gpt-4.1@latest+fast"), true);
  assert.equal(OPENAI_MODEL_RE.test("bad model name"), false);
});

test("安全边界：认证头、Origin、Host、以及上游 Key 不进 agy 环境", async () => {
  const up = await startUpstream((req, res) => {
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({ choices: [{ index: 0, message: { role: "assistant", content: "ok" }, finish_reason: "stop" }] }));
  });
  try {
    const p = { id: "openai", protocol: "openai", baseUrl: up.baseUrl, apiKey: "sk-upstream-secret-9999", defaultModel: "gpt-4o" };
    assert.equal(isGeminiApiKey(p, p.apiKey), false, "上游 OpenAI Key 绝不能被判定为 Gemini API Key");
    const ing = await ensureOpenAiIngress(p);
    assert.ok(ing && ing.url.startsWith("http://127.0.0.1:"));
    const env = agyEnv({ provider: p, sync: false });
    assert.equal(env.GEMINI_API_KEY, ing.key);
    assert.equal(env.GOOGLE_GEMINI_BASE_URL, ing.url);
    assert.notEqual(env.GEMINI_API_KEY, p.apiKey);

    // 拒绝 ?key= 查询串与无效头
    const rQuery = await fetch(`${ing.url}/v1beta/models?key=${ing.key}`, { headers: { "x-goog-api-key": ing.key } });
    assert.equal(rQuery.status, 401);
    const rOrigin = await fetch(`${ing.url}/v1beta/models`, { headers: { "x-goog-api-key": ing.key, origin: "http://evil.example" } });
    assert.equal(rOrigin.status, 403);
    const rModels = await fetch(`${ing.url}/v1beta/models`, { headers: { "x-goog-api-key": ing.key } });
    assert.equal(rModels.status, 200);
    const mj = await rModels.json();
    assert.equal(mj.models[0].name, "models/gpt-4o");
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});

test("请求转译：剥离非标准字段、兼容并行工具附图与内置工具跳过", async () => {
  let captured = null;
  const up = await startUpstream(async (req, res) => {
    captured = JSON.parse(await readReqBody(req));
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({
      choices: [{ index: 0, message: { role: "assistant", content: [{ type: "text", text: "done" }] }, finish_reason: "stop" }],
      usage: { prompt_tokens: 100, completion_tokens: 30, total_tokens: 130, completion_tokens_details: { reasoning_tokens: 10 }, prompt_tokens_details: { cached_tokens: 20 } },
    }));
  });
  try {
    const p = { id: "openai", protocol: "openai", baseUrl: up.baseUrl, apiKey: "sk-test-translate-1234", defaultModel: "gpt-4o" };
    const ing = await ensureOpenAiIngress(p);
    const resp = await fetch(`${ing.url}/v1beta/models/gemini-3.8-flash:generateContent`, {
      method: "POST",
      headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: "be helpful" }] },
        generationConfig: { maxOutputTokens: 256, thinkingConfig: { thinkingLevel: "HIGH" } },
        tools: [
          { googleSearch: {} },
          { functionDeclarations: [{ name: "tool_a", parameters: { type: "OBJECT", properties: {} } }, { name: "tool_b", parameters: { type: "OBJECT", properties: {} } }] },
        ],
        contents: [
          { role: "user", parts: [{ text: "run both" }] },
          {
            role: "model",
            parts: [
              { functionCall: { id: "c1", name: "tool_a", args: {} }, thoughtSignature: "opaque-gemini-sig" },
              { functionCall: { id: "c2", name: "tool_b", args: {} } },
            ],
          },
          // 并行工具结果分条回传，且第一条自带 text + image 附件
          {
            role: "model",
            parts: [{
              functionResponse: {
                id: "c1", name: "tool_a", response: { ok: true },
                parts: [{ text: "caption" }, { inlineData: { mimeType: "image/png", data: "iVBORw0KGgo=" } }],
              },
            }],
          },
          { role: "model", parts: [{ functionResponse: { id: "c2", name: "tool_b", response: { ok: true } } }] },
        ],
      }),
    });
    assert.equal(resp.status, 200);
    const out = await resp.json();
    assert.equal(out.candidates[0].content.parts[0].text, "done");
    assert.equal(out.usageMetadata.candidatesTokenCount, 20);
    assert.equal(out.usageMetadata.thoughtsTokenCount, 10);
    assert.equal(out.usageMetadata.cachedContentTokenCount, 20);
    assert.equal(captured.model, "gpt-4o");
    assert.equal("reasoning_effort" in captured, false, "不应透传 agy 默认的 Gemini thinkingConfig");
    assert.equal("extra_content" in captured.messages[2].tool_calls[0], false, "不应向标准 OpenAI 接口发 Gemini 专有 extra_content");
    assert.equal(captured.messages[3].role, "tool");
    assert.equal(captured.messages[4].role, "tool");
    assert.equal(captured.messages[5].role, "user", "并行工具结果里的附加文本/图片应在全部 tool 消息之后合并发出");
    assert.equal(Array.isArray(captured.messages[5].content), true);
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});

test("SSE 生态容错：空 choices 首帧、空串 finish_reason、分片工具调用、缺尾空行与缺 finish_reason", async () => {
  const up = await startUpstream((req, res) => {
    res.writeHead(200, { "content-type": "text/event-stream" });
    res.write('data: {"id":"1","choices":[]}\n\n');
    res.write('data: {"id":"1","choices":[{"index":0,"delta":{"reasoning_content":"hmm","content":""},"finish_reason":""}]}\n\n');
    res.write('data: {"id":"1","choices":[{"index":0,"delta":{"content":"hi","tool_calls":[{"index":0,"id":"call_1","type":"function"}]}}]}\n\n');
    res.write('data: {"id":"1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"","function":{"name":"read_file","arguments":"{\\"p\\":"}}]}}]}\n\n');
    res.write('data: {"id":"1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"a\\"}"}}]}}]}\n\n');
    // 故意省略 finish_reason 和 [DONE] 末尾空行
    res.end("data: [DONE]\n");
  });
  try {
    const p = { id: "openai", protocol: "openai", baseUrl: up.baseUrl, apiKey: "sk-sse-compat-1234", defaultModel: "deepseek-chat" };
    const ing = await ensureOpenAiIngress(p);
    const resp = await fetch(`${ing.url}/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse`, {
      method: "POST",
      headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
      body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "hello" }] }] }),
    });
    assert.equal(resp.status, 200);
    const body = await resp.text();
    const frames = body.trim().split("\n\n").map((f) => JSON.parse(f.replace(/^data: /, "")));
    const parts = frames.flatMap((f) => f.candidates?.[0]?.content?.parts || []);
    assert.ok(parts.some((x) => x.thought && x.text === "hmm"));
    assert.ok(parts.some((x) => !x.thought && x.text === "hi"));
    const fn = parts.find((x) => x.functionCall);
    assert.deepEqual(fn.functionCall, { id: "call_1", name: "read_file", args: { p: "a" } });
    assert.equal(frames.at(-1).candidates[0].finishReason, "STOP");
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});

test("400 自适应降级（max_completion_tokens + stream_options）与非 200 脱敏错误透传", async () => {
  const seenBodies = [];
  const secretKey = "sk-very-secret-key-987654321";
  let mode = "fallback";
  const up = await startUpstream(async (req, res) => {
    const body = JSON.parse(await readReqBody(req));
    seenBodies.push(body);
    if (mode === "fallback" && seenBodies.length === 1) {
      res.writeHead(400, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: { message: "Unsupported parameter: 'max_tokens' is not supported; use 'max_completion_tokens', and 'stream_options' is unsupported." } }));
      return;
    }
    if (mode === "error402") {
      res.writeHead(402, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: { message: `Insufficient balance for ${secretKey}` } }));
      return;
    }
    res.writeHead(200, { "content-type": "text/event-stream" });
    res.end('data: {"choices":[{"index":0,"delta":{"content":"ok"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
  });
  try {
    const p = { id: "openai", protocol: "openai", baseUrl: up.baseUrl, apiKey: secretKey, defaultModel: "o3-mini" };
    const ing = await ensureOpenAiIngress(p);
    const r1 = await fetch(`${ing.url}/v1beta/models/gemini:streamGenerateContent?alt=sse`, {
      method: "POST",
      headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
      body: JSON.stringify({ generationConfig: { maxOutputTokens: 128 }, contents: [{ role: "user", parts: [{ text: "hi" }] }] }),
    });
    assert.equal(r1.status, 200);
    assert.equal(seenBodies.length, 2);
    assert.equal(seenBodies[1].max_completion_tokens, 128);
    assert.equal("max_tokens" in seenBodies[1], false);
    assert.equal("stream_options" in seenBodies[1], false);

    mode = "error402";
    const r2 = await fetch(`${ing.url}/v1beta/models/gemini:generateContent`, {
      method: "POST",
      headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
      body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "hi" }] }] }),
    });
    assert.equal(r2.status, 402);
    const errJson = await r2.json();
    assert.ok(errJson.error.message.includes("Insufficient balance"));
    assert.equal(errJson.error.message.includes(secretKey), false, "上游报错中的 API Key 必须脱敏");
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});

test("P0 回归：gzip 压缩流中断/上游 RST 不挂死、不泄露 ACTIVE 并发槽位", async () => {
  let reqIdx = 0;
  const up = await startUpstream((req, res) => {
    reqIdx++;
    if (reqIdx <= 10) {
      res.writeHead(200, { "content-type": "text/event-stream", "content-encoding": "gzip" });
      const gz = zlib.createGzip();
      gz.pipe(res);
      gz.write('data: {"choices":[{"index":0,"delta":{"content":"partial"}}]}\n\n');
      gz.flush();
      if (reqIdx % 2 === 0) {
        setTimeout(() => { try { res.socket.resetAndDestroy(); } catch { /* 忽略已断连接 */ } }, 30);
      }
      return;
    }
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({ choices: [{ index: 0, message: { role: "assistant", content: "alive" }, finish_reason: "stop" }] }));
  });
  try {
    const p = { id: "openai", protocol: "openai", baseUrl: up.baseUrl, apiKey: "sk-gzip-abort-1234", defaultModel: "gpt-4o" };
    const ing = await ensureOpenAiIngress(p);
    // 连续触发 10 次压缩流中止/RST（超过 ACTIVE=8 上限）
    for (let i = 1; i <= 10; i++) {
      const ac = new AbortController();
      const t = setTimeout(() => ac.abort(), 50);
      try {
        const r = await fetch(`${ing.url}/v1beta/models/gemini:streamGenerateContent?alt=sse`, {
          method: "POST",
          signal: ac.signal,
          headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
          body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "x" }] }] }),
        });
        await r.text();
      } catch { /* 预期的中止或重置 */ }
      finally { clearTimeout(t); }
    }
    // 等事件循环完成连接清理，验证第 11 次不会卡死在 429
    await new Promise((r) => setTimeout(r, 120));
    const ok = await fetch(`${ing.url}/v1beta/models/gemini:generateContent`, {
      method: "POST",
      headers: { "x-goog-api-key": ing.key, "content-type": "application/json" },
      body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "final" }] }] }),
    });
    assert.equal(ok.status, 200, "ACTIVE 槽位不得在 gzip 中断后泄露");
    const j = await ok.json();
    assert.equal(j.candidates[0].content.parts[0].text, "alive");
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});

test("P0 回归：并发 ensureOpenAiIngress、配置保存/清 Key/忙时改模型与窗口隔离", async () => {
  const up = await startUpstream(async (req, res) => {
    if (req.url === "/v1/models") {
      res.writeHead(404);
      res.end("not found");
      return;
    }
    const body = JSON.parse(await readReqBody(req));
    if ("max_tokens" in body) {
      res.writeHead(400, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: { message: "use max_completion_tokens instead" } }));
      return;
    }
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({ choices: [{ index: 0, message: { role: "assistant", content: "hi" }, finish_reason: "stop" }] }));
  });
  try {
    // 无效模型名保存阶段即拦截
    const bad = upsertProvider("openai", { baseUrl: up.baseUrl, defaultModel: "bad model", apiKey: "sk-12345678" });
    assert.equal(bad.error, "bad_model");

    // 正常保存 + testProvider 自动降级 max_completion_tokens
    const saved = upsertProvider("openai", { baseUrl: up.baseUrl, defaultModel: "o3-mini", apiKey: "sk-12345678", contextWindow: 131072 });
    assert.equal(saved.ok, true);
    const p = providerById("openai");
    assert.equal(isProviderUsable(p), true);
    const tr = await testProvider("openai");
    assert.equal(tr.ok, true, JSON.stringify(tr));

    // 并发启动不会分裂出不同实例
    const [a, b, c] = await Promise.all([ensureOpenAiIngress(p), ensureOpenAiIngress(p), ensureOpenAiIngress(p)]);
    assert.equal(a.port, b.port);
    assert.equal(b.port, c.port);
    assert.equal(openAiIngressFor(p)?.port, a.port);

    // 运行中改 defaultModel 必须 409 busy，避免掐断在途连接
    RUNS.set("fake-openai-run", { id: "fake-openai-run", provider: "openai", ended: false });
    try {
      const busy = upsertProvider("openai", { defaultModel: "gpt-4o" });
      assert.equal(busy.status, 409);
    } finally {
      RUNS.delete("fake-openai-run");
    }

    // 清除 Key 后必须立即关闭本地监听端口
    const cleared = upsertProvider("openai", { clearKey: true });
    assert.equal(cleared.ok, true);
    assert.equal(openAiIngressFor(p), null);
    await assert.rejects(() => fetch(`${a.url}/v1beta/models`), "旧端口应在清 Key 后立刻关闭");

    // 上下文窗口隔离：不学 agy 报出的默认 Gemini 1M 窗口，且支持图片模态
    assert.equal(learnWindow({ modelUsage: { "o3-mini": { contextWindow: 1048576 } } }, p), false);
    const usage = extractAcpUsage({ used: 4200, size: 1048576, outputTokens: 120 }, null, { ignoreWindow: true });
    assert.equal(usage.context_tokens, 4200);
    assert.equal(usage.context_window, undefined);
    const configured = withConfigured([], providerById("openai"));
    assert.equal(configured[0].context_window, 131072);
    assert.deepEqual(configured[0].input_modalities, ["text", "image"]);
  } finally {
    closeOpenAiIngress();
    await up.close();
  }
});
