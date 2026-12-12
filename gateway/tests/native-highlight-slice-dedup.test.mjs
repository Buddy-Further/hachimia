import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { EventEmitter } from "node:events";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

import { CFG, PATHS } from "../gw/config.mjs";
import { RUNS } from "../gw/runs.mjs";
import { checkSessionAsync, sealSession, sessionAnchorAsync } from "../gw/integrity.mjs";
import { readSessionForward, readSessionPage } from "../gw/transcript.mjs";
import {
  _getHlCacheKeysForTest,
  _resetNativeForTest,
  _setHighlightCodeForTest,
  buildNativeSessionPage,
  highlightCode,
  loadUiBlocksSandbox,
  routeNative,
} from "../gw/native.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const UI_BLOCKS_SRC = fs.readFileSync(path.join(HERE, "..", "gw", "ui-blocks.js"), "utf8");
const plain = (v) => JSON.parse(JSON.stringify(v));

function makeMockRes() {
  const ee = new EventEmitter();
  let status = 200;
  let headers = {};
  const chunks = [];
  return Object.assign(ee, {
    destroyed: false,
    writableEnded: false,
    writableLength: 0,
    socket: { setNoDelay() {} },
    writeHead(code, h = {}) { status = code; headers = h; },
    setHeader(k, v) { headers[k.toLowerCase()] = v; },
    write(chunk) { chunks.push(Buffer.isBuffer(chunk) ? chunk.toString("utf8") : String(chunk)); return true; },
    end(chunk) {
      if (chunk) this.write(chunk);
      this.writableEnded = true;
      ee.emit("close");
    },
    destroy() { this.destroyed = true; ee.emit("close"); },
    get statusCode() { return status; },
    json() { return JSON.parse(chunks.join("")); },
  });
}

function makeMockReq(method, urlPath) {
  const req = Readable.from([]);
  req.method = method;
  req.url = urlPath;
  req.headers = {};
  return req;
}

function withFileOpenCounter(targetFile, fn) {
  const origOpen = fs.promises.open;
  let count = 0;
  fs.promises.open = function wrappedOpen(p, ...rest) {
    if (String(p) === targetFile) count++;
    return origOpen.call(fs.promises, p, ...rest);
  };
  return Promise.resolve()
    .then(() => fn(() => count, () => { count = 0; }))
    .finally(() => { fs.promises.open = origOpen; });
}

// ── 1. Highlight-After-Slice：仅高亮切片后保留的代码块，输出 100% 等价且零 HL_CACHE 污染 ──
test("native.mjs 先切片再高亮：最新页与复合游标翻页仅对返回切片内的代码块调 highlightCode 且与全量高亮深度等价", async () => {
  const projDir = path.join(PATHS.projects, "test-native-hl-slice");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-hl-slice-1";
  const file = path.join(projDir, `${sid}.jsonl`);

  // 构造一条 ~180KB 单条回复，含 36 个各不相同的代码块（外加 1 个 620 行超预算定稿块）
  const sections = [];
  for (let i = 0; i < 36; i++) {
    const lang = i % 3 === 0 ? "javascript" : i % 3 === 1 ? "python" : "java";
    const snippet = lang === "javascript"
      ? `export function fn_${i}(x) { return x + ${i}; }`
      : lang === "python"
        ? `def py_fn_${i}(x):\n    return x * ${i + 1}`
        : `public class Cls${i} { int v = ${i}; }`;
    sections.push(`段落 ${i}：${"长文本填充内容".repeat(400)}\n\n\`\`\`${lang}\n${snippet}\n\`\`\``);
  }
  const over600 = Array.from({ length: 620 }, (_, i) => `const line_${i} = ${i};`).join("\n");
  sections.push(`超预算块：\n\n\`\`\`js\n${over600}\n\`\`\``);

  const lines = [
    JSON.stringify({ type: "user", uuid: "u-hl-1", cwd: CFG.workspace, message: { role: "user", content: "生成大量代码块" } }),
    JSON.stringify({
      type: "assistant",
      uuid: "a-hl-1",
      durationMs: 4321,
      message: {
        role: "assistant",
        id: "msg_hl_1",
        content: [{ type: "text", text: sections.join("\n\n") }],
        usage: { context_tokens: 24680, output_tokens: 9876 },
      },
    }),
  ];
  fs.writeFileSync(file, lines.join("\n") + "\n");

  try {
    // 1) 最新页切片（budget=30，远小于总块数 ~76）
    _resetNativeForTest();
    const hlCallsLatest = [];
    _setHighlightCodeForTest((lang, code, streaming) => {
      hlCallsLatest.push({ lang, code, streaming });
      return highlightCode(lang, code, streaming);
    });

    const page1 = await buildNativeSessionPage(file, { id: sid, title: "切片高亮", cwd: CFG.workspace, blockBudget: 30, mergeProse: true });
    assert.equal(page1.blocks.length, 30);
    assert.equal(page1.hasMore, true);
    assert.match(page1.cursor, /^\d+:[1-9]\d*$/, "应返回非零 blockIndex 复合游标");

    const codeBlocksInPage1 = page1.blocks.filter((b) => b.type === "code");
    assert.ok(codeBlocksInPage1.length >= 5 && codeBlocksInPage1.length < 20, `期望切片内有少量代码块，实际 ${codeBlocksInPage1.length}`);
    assert.equal(hlCallsLatest.length, codeBlocksInPage1.length, "highlightCode 调用次数必须严格等于返回切片内的代码块数，绝不对被裁掉的块白算");
    assert.ok(hlCallsLatest.every((c) => c.streaming === false), "历史定稿代码块均应以 streaming=false 高亮");

    // 验证被裁掉的早期代码块（如 fn_0 / py_fn_1）未进入 HL_CACHE
    const cacheKeys1 = _getHlCacheKeysForTest();
    const sliceCodeSet1 = new Set(codeBlocksInPage1.map((b) => b.code));
    for (const k of cacheKeys1) {
      const cachedCode = k.slice(k.indexOf("\0") + 1);
      assert.equal(sliceCodeSet1.has(cachedCode), true, "HL_CACHE 只能包含返回切片内的代码块，不得被丢弃块污染");
    }
    assert.equal(cacheKeys1.some((k) => k.includes("fn_0")), false, "被裁掉的首个代码块绝不能污染 HL_CACHE");

    // 验证 >600 行定稿块遵守 600 行预算（tokens 为空），正常块 tokens 非空
    const bigCodeBlock = codeBlocksInPage1.find((b) => b.lineCount === 620);
    assert.ok(bigCodeBlock, "返回切片末尾应包含 620 行代码块");
    assert.deepEqual(bigCodeBlock.tokens, [], "超过 600 行的定稿代码块必须遵守预算返回空 tokens");
    const smallCodeBlocks = codeBlocksInPage1.filter((b) => b.lineCount < 600);
    assert.ok(smallCodeBlocks.every((b) => Array.isArray(b.tokens) && b.tokens.length > 0), "切片内正常代码块必须全部产出高亮 tokens");

    // 与“全量高亮后再切片”基线逐字段深度比对，证明 100% 契约等价
    const fullMod = loadUiBlocksSandbox(UI_BLOCKS_SRC, { hl: highlightCode });
    const rawPage = await readSessionPage(file, { before: null, limit: 12 });
    const fullConv = fullMod.itemsToBlocks(rawPage.items, { pageKey: "o" + rawPage.cursor, mergeProse: true, cwd: CFG.workspace, live: false });
    const expectedSlice1 = fullConv.blocks.slice(fullConv.blocks.length - 30);
    assert.deepEqual(plain(page1.blocks), plain(expectedSlice1), "先切片再高亮的输出必须与全量高亮后再切片 100% 深度一致");

    // 2) 复合游标翻页（cur.blockIndex > 0 分支）同样仅高亮切片内代码块且 100% 等价
    _resetNativeForTest();
    const hlCallsPage2 = [];
    _setHighlightCodeForTest((lang, code, streaming) => {
      hlCallsPage2.push({ lang, code, streaming });
      return highlightCode(lang, code, streaming);
    });

    const page2 = await buildNativeSessionPage(file, { id: sid, title: "切片高亮", cwd: CFG.workspace, before: page1.cursor, blockBudget: 30, mergeProse: true });
    assert.equal(page2.blocks.length, 30);
    const codeBlocksInPage2 = page2.blocks.filter((b) => b.type === "code");
    assert.ok(codeBlocksInPage2.length >= 5);
    assert.equal(hlCallsPage2.length, codeBlocksInPage2.length, "复合游标翻页同样只能对返回切片内的代码块调 highlightCode");

    const curIdx = Number(page1.cursor.split(":")[1]);
    const fwdRaw = await readSessionForward(file, { after: 0, limit: 12 });
    const fullFwdConv = fullMod.itemsToBlocks(fwdRaw.items, { pageKey: "o0", mergeProse: true, cwd: CFG.workspace, live: false });
    const expectedSlice2 = fullFwdConv.blocks.slice(Math.max(0, curIdx - 30), curIdx);
    assert.deepEqual(plain(page2.blocks), plain(expectedSlice2), "复合游标翻页输出必须与全量高亮基线 100% 深度一致");

    // 3) 活轮次流式追加块仍严格遵守 40 行/2KB 流式预算，不被历史高亮逻辑误改
    _resetNativeForTest();
    const stream50Lines = Array.from({ length: 50 }, (_, i) => `const live_${i} = ${i};`).join("\n");
    const liveRun = {
      id: "run-hl-live-1",
      sessionId: sid,
      cwd: CFG.workspace,
      log: [
        { type: "run_start", runId: "run-hl-live-1", sessionId: sid, text: "继续写代码" },
        { type: "delta", runId: "run-hl-live-1", sessionId: sid, text: "短块：\n\n```js\nconst ok = 1;\n```\n\n未闭合长块：\n\n```js\n" + stream50Lines },
      ],
    };
    const pageWithLive = await buildNativeSessionPage(file, {
      id: sid, title: "切片+流式", cwd: CFG.workspace, blockBudget: 30, mergeProse: true, liveRun,
    });
    const liveCodeBlocks = pageWithLive.blocks.filter((b) => b.type === "code" && String(b.msgId || "").startsWith("live:"));
    assert.equal(liveCodeBlocks.length, 2);
    assert.ok(liveCodeBlocks[0].tokens.length > 0, "活轮次已闭合短代码块应正常高亮");
    assert.equal(liveCodeBlocks[1].closed, false);
    assert.deepEqual(liveCodeBlocks[1].tokens, [], "活轮次未闭合 >40 行代码块必须遵守流式 40 行预算，绝不被误当定稿高亮");
  } finally {
    _resetNativeForTest();
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 2. 去重 latestTurnStats / latestContextTokens 尾部文件读取（覆盖全部 5 种会话读取路径） ──
test("/api/native/session/:id 消除重复尾部读取，并在最新页/回退页/历史翻页/锚点/纯活轮次下保持全部统计字段一致", async () => {
  const projDir = path.join(PATHS.projects, "test-native-tail-dedup");
  fs.mkdirSync(projDir, { recursive: true });
  const sidNormal = "native-tail-dedup-normal";
  const fileNormal = path.join(projDir, `${sidNormal}.jsonl`);
  const sidFallback = "native-tail-dedup-fallback";
  const fileFallback = path.join(projDir, `${sidFallback}.jsonl`);

  // 正常会话：尾部含 usage + durationMs + output_tokens
  const normalLines = [
    JSON.stringify({ type: "user", uuid: "u-n1", cwd: CFG.workspace, message: { role: "user", content: "第一问" } }),
    JSON.stringify({
      type: "assistant", uuid: "a-n1", durationMs: 1200,
      message: { role: "assistant", id: "m_n1", content: [{ type: "text", text: "第一答" }], usage: { context_tokens: 1111, output_tokens: 222 } },
    }),
    JSON.stringify({ type: "user", uuid: "u-n2", cwd: CFG.workspace, message: { role: "user", content: "第二问" } }),
    JSON.stringify({
      type: "assistant", uuid: "a-n2", durationMs: 5678,
      message: { role: "assistant", id: "m_n2", content: [{ type: "text", text: "第二答" }], usage: { context_tokens: 45678, output_tokens: 3456 } },
    }),
  ];
  fs.writeFileSync(fileNormal, normalLines.join("\n") + "\n");

  // 尾部多轮无 usage 会话：需要回退扫出早期 context_tokens，但末轮 turnStats 已在第一页命中
  const fbLines = [
    JSON.stringify({ type: "user", uuid: "u-f0", cwd: CFG.workspace, message: { role: "user", content: "带用量首问" } }),
    JSON.stringify({
      type: "assistant", uuid: "a-f0", durationMs: 900,
      message: { role: "assistant", id: "m_f0", content: [{ type: "text", text: "带用量首答" }], usage: { context_tokens: 27182, output_tokens: 111 } },
    }),
  ];
  for (let i = 0; i < 25; i++) {
    fbLines.push(JSON.stringify({ type: "user", uuid: `u-ft-${i}`, cwd: CFG.workspace, message: { role: "user", content: `尾部问 ${i}` } }));
    fbLines.push(JSON.stringify({
      type: "assistant", uuid: `a-ft-${i}`, durationMs: i === 24 ? 8888 : 100,
      message: { role: "assistant", content: [{ type: "text", text: `尾部答 ${i}` }], ...(i === 24 ? { usage: { output_tokens: 777 } } : {}) },
    }));
  }
  fs.writeFileSync(fileFallback, fbLines.join("\n") + "\n");

  const liveOnlySid = "native-live-only-dedup";
  const liveOnlyRun = {
    id: "run-live-only-1",
    sessionId: liveOnlySid,
    cwd: CFG.workspace,
    text: "全新活会话问题",
    startedAt: Date.now(),
    ended: false,
    log: [
      { type: "run_start", runId: "run-live-only-1", sessionId: liveOnlySid, text: "全新活会话问题" },
      { type: "delta", runId: "run-live-only-1", sessionId: liveOnlySid, text: "实时输出中" },
      { type: "usage", runId: "run-live-only-1", sessionId: liveOnlySid, contextTokens: 12345, outputTokens: 654 },
    ],
  };

  try {
    // 场景 1：正常最新页 -> 仅 open 1 次（readSessionPage 一次拿到正文 + contextTokens + turnStats，零二次尾部读）
    await withFileOpenCounter(fileNormal, async (getCount, reset) => {
      reset();
      const rq = makeMockReq("GET", `/api/native/session/${sidNormal}`);
      const rs = makeMockRes();
      await routeNative(rq, rs, new URL(`http://127.0.0.1/api/native/session/${sidNormal}`), `/api/native/session/${sidNormal}`);
      assert.equal(rs.statusCode, 200);
      const body = rs.json();
      assert.equal(getCount(), 1, "正常最新页只需 1 次 async open（readSessionPage 复用尾部元数据，不再重复调 latestTurnStats/latestContextTokens）");
      assert.equal(body.contextTokens, 45678);
      assert.equal(body.lastRunDurationMs, 5678);
      assert.equal(body.lastRunOutputTokens, 3456);

      // 场景 2：锚点 ?anchor=start -> 仅 open 2 次（1 次 readSessionForward + 1 次合并 latestTailMeta，而非 3 次）
      reset();
      const rqAnc = makeMockReq("GET", `/api/native/session/${sidNormal}?anchor=start`);
      const rsAnc = makeMockRes();
      await routeNative(rqAnc, rsAnc, new URL(`http://127.0.0.1/api/native/session/${sidNormal}?anchor=start`), `/api/native/session/${sidNormal}`);
      assert.equal(rsAnc.statusCode, 200);
      const bodyAnc = rsAnc.json();
      assert.equal(getCount(), 2, "anchor 路径必须合并尾部读取为 1 次 latestTailMeta（总 open=2，而非 3）");
      assert.equal(bodyAnc.anchored, true);
      assert.equal(bodyAnc.contextTokens, 45678);
      assert.equal(bodyAnc.lastRunDurationMs, 5678);
      assert.equal(bodyAnc.lastRunOutputTokens, 3456);

      // 场景 3：正向 ?after=0 -> 同样仅 open 2 次
      reset();
      const rqAft = makeMockReq("GET", `/api/native/session/${sidNormal}?after=0`);
      const rsAft = makeMockRes();
      await routeNative(rqAft, rsAft, new URL(`http://127.0.0.1/api/native/session/${sidNormal}?after=0`), `/api/native/session/${sidNormal}`);
      assert.equal(rsAft.statusCode, 200);
      const bodyAft = rsAft.json();
      assert.equal(getCount(), 2, "after 路径同样总 open=2");
      assert.equal(bodyAft.anchored, false);
      assert.equal(bodyAft.contextTokens, 45678);
      assert.equal(bodyAft.lastRunDurationMs, 5678);
      assert.equal(bodyAft.lastRunOutputTokens, 3456);
    });

    // 场景 4：尾部无 usage 需回退扫描 + 历史翻页 ?before=
    await withFileOpenCounter(fileFallback, async (getCount, reset) => {
      reset();
      const rq = makeMockReq("GET", `/api/native/session/${sidFallback}?limit=20`);
      const rs = makeMockRes();
      await routeNative(rq, rs, new URL(`http://127.0.0.1/api/native/session/${sidFallback}?limit=20`), `/api/native/session/${sidFallback}`);
      assert.equal(rs.statusCode, 200);
      const body = rs.json();
      assert.equal(getCount(), 2, "尾部缺 usage 回退时仅 1 次 readSessionPage + 1 次按需 latestTailMeta（总 open=2，而非 3）");
      assert.equal(body.contextTokens, 27182);
      assert.equal(body.lastRunDurationMs, 8888);
      assert.equal(body.lastRunOutputTokens, 777);

      // 历史翻页 ?before= -> 仅 open 1 次且不带尾部统计字段
      reset();
      const rqOld = makeMockReq("GET", `/api/native/session/${sidFallback}?before=${encodeURIComponent(body.cursor)}&limit=20`);
      const rsOld = makeMockRes();
      await routeNative(rqOld, rsOld, new URL(`http://127.0.0.1/api/native/session/${sidFallback}?before=${encodeURIComponent(body.cursor)}&limit=20`), `/api/native/session/${sidFallback}`);
      assert.equal(rsOld.statusCode, 200);
      const bodyOld = rsOld.json();
      assert.equal(getCount(), 1, "历史翻页不应触发任何尾部元数据读取");
      assert.equal(Object.hasOwn(bodyOld, "contextTokens"), false);
      assert.equal(Object.hasOwn(bodyOld, "lastRunDurationMs"), false);
      assert.equal(Object.hasOwn(bodyOld, "lastRunOutputTokens"), false);
    });

    // 场景 5：纯活轮次（!found && live）
    RUNS.set(liveOnlyRun.id, liveOnlyRun);
    const rqLive = makeMockReq("GET", `/api/native/session/${liveOnlySid}`);
    const rsLive = makeMockRes();
    await routeNative(rqLive, rsLive, new URL(`http://127.0.0.1/api/native/session/${liveOnlySid}`), `/api/native/session/${liveOnlySid}`);
    assert.equal(rsLive.statusCode, 200);
    const bodyLive = rsLive.json();
    assert.equal(bodyLive.contextTokens, 12345);
    assert.equal(bodyLive.lastRunDurationMs, 0);
    assert.equal(bodyLive.lastRunOutputTokens, 654);
    assert.equal(bodyLive.liveRunId, liveOnlyRun.id);
  } finally {
    RUNS.delete(liveOnlyRun.id);
    fs.rmSync(fileNormal, { force: true });
    fs.rmSync(fileFallback, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 3. integrity.mjs checkSessionAsync({ withAnchor: true }) 单次哈希合并 ──
test("integrity.mjs checkSessionAsync({ withAnchor: true }) 单次全文件读取同时完成封签核验与拍底", async () => {
  const projDir = path.join(PATHS.projects, "test-integrity-single-pass");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "integ-single-pass-1";
  const file = path.join(projDir, `${sid}.jsonl`);
  fs.writeFileSync(file, JSON.stringify({ type: "user", message: { role: "user", content: "hello" } }) + "\n");

  try {
    sealSession(sid, file);
    const expectedAnchor = await sessionAnchorAsync(file);

    await withFileOpenCounter(file, async (getCount, reset) => {
      // 1) 干净会话：仅 open 1 次
      reset();
      const clean = await checkSessionAsync(sid, file, { withAnchor: true });
      assert.equal(getCount(), 1, "干净会话核验 + 拍底只需 1 次文件读取");
      assert.equal(clean.flag, null);
      assert.deepEqual(clean.anchor, expectedAnchor);

      // 2) 外部篡改后：仅 open 1 次即同时检出 edited 与返回新锚点
      fs.appendFileSync(file, JSON.stringify({ type: "assistant", message: { role: "assistant", content: [{ type: "text", text: "tampered" }] } }) + "\n");
      const tamperedAnchor = await sessionAnchorAsync(file);
      reset();
      const edited = await checkSessionAsync(sid, file, { withAnchor: true });
      assert.equal(getCount(), 1, "被改会话核验 + 拍底只需 1 次文件读取");
      assert.equal(edited.flag, "edited");
      assert.deepEqual(edited.anchor, tamperedAnchor);

      // 3) 已有 flag 的会话：仍仅 open 1 次拿锚点，且保留 flag
      reset();
      const flagged = await checkSessionAsync(sid, file, { withAnchor: true });
      assert.equal(getCount(), 1, "已有 flag 的会话拍底只需 1 次文件读取");
      assert.equal(flagged.flag, "edited");
      assert.deepEqual(flagged.anchor, tamperedAnchor);

      // 4) 无记录旧会话：仅 open 1 次拿锚点，flag 为 null
      reset();
      const unsealed = await checkSessionAsync("unsealed-sid-xyz", file, { withAnchor: true });
      assert.equal(getCount(), 1);
      assert.equal(unsealed.flag, null);
      assert.deepEqual(unsealed.anchor, tamperedAnchor);

      // 5) 兼容旧调用签名（不传 withAnchor 仍返回 string|null）
      assert.equal(await checkSessionAsync(sid, file), "edited");
      assert.equal(await checkSessionAsync(sid, null, { withAnchor: true }).then((r) => r.flag), "edited");
    });
  } finally {
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});

// ── 4. P1-1 回归：>12 MiB 跨块提前返回时 tailExhausted 绝不误判为 true ──
test("大于 12 MiB 日志在块内提前截页时，tailExhausted 不得误判，仍能回退找回 contextTokens 与 turnStats", async () => {
  const projDir = path.join(PATHS.projects, "test-native-huge-tail-meta");
  fs.mkdirSync(projDir, { recursive: true });
  const sid = "native-huge-tail-meta-1";
  const file = path.join(projDir, `${sid}.jsonl`);

  try {
    const fd = fs.openSync(file, "w");
    try {
      // 前置 ~1 MiB 填充 + 目标带用量/统计的助手记录（位于第 48 个 256 KiB 块前半段、距文件尾 < 12 MiB）
      const padNoise = JSON.stringify({ type: "progress", data: "x".repeat(4000) }) + "\n";
      for (let i = 0; i < 200; i++) fs.writeSync(fd, padNoise);
      fs.writeSync(fd, JSON.stringify({ type: "user", uuid: "u-target", cwd: CFG.workspace, message: { role: "user", content: "目标问题" } }) + "\n");
      fs.writeSync(fd, JSON.stringify({
        type: "assistant", uuid: "a-target", durationMs: 9999,
        message: { role: "assistant", id: "m_target", content: [{ type: "text", text: "目标回答" }], usage: { context_tokens: 77777, output_tokens: 555 } },
      }) + "\n");
      // 紧跟 ~120 KiB 噪音，然后放入触发 limit=2 提前截页的 user（落在第 48 块后半段，距尾 < 12 MiB）
      for (let i = 0; i < 30; i++) fs.writeSync(fd, padNoise);
      fs.writeSync(fd, JSON.stringify({ type: "user", uuid: "u-mid", cwd: CFG.workspace, message: { role: "user", content: "块内截页问" } }) + "\n");
      // 之后写 ~12.35 MiB 无 usage 噪音 + 文件尾 1 条 user 消息（使前 47 块仅 1 条未凑够 limit=2，第 48 块在 u-mid 处块内提前返回）
      const filler = JSON.stringify({ type: "progress", data: "y".repeat(60000) }) + "\n";
      let written = 0;
      while (written < 12_350_000) {
        fs.writeSync(fd, filler);
        written += Buffer.byteLength(filler);
      }
      fs.writeSync(fd, JSON.stringify({ type: "user", uuid: "u-end", cwd: CFG.workspace, message: { role: "user", content: "末尾单条" } }) + "\n");
    } finally {
      fs.closeSync(fd);
    }

    const rq = makeMockReq("GET", `/api/native/session/${sid}?limit=2`);
    const rs = makeMockRes();
    await routeNative(rq, rs, new URL(`http://127.0.0.1/api/native/session/${sid}?limit=2`), `/api/native/session/${sid}`);
    assert.equal(rs.statusCode, 200);
    const body = rs.json();
    assert.equal(body.contextTokens, 77777, "块内提前截页不得误设 tailExhausted=true 而丢失 contextTokens");
    assert.equal(body.lastRunDurationMs, 9999, "块内提前截页不得丢失 lastRunDurationMs");
    assert.equal(body.lastRunOutputTokens, 555, "块内提前截页不得丢失 lastRunOutputTokens");
  } finally {
    fs.rmSync(file, { force: true });
    fs.rmSync(projDir, { recursive: true, force: true });
  }
});
