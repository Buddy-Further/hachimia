// The terminal asset runs whole against a simulated native port, DOM and PTY stream.
import "../gw/config.mjs";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import { once } from "node:events";
import { test } from "node:test";
import vm from "node:vm";
import { BOOT, TOKEN, denyReason } from "../gw/access.mjs";
import { routeTerminal, TERMS } from "../gw/terminal.mjs";

const script = fs.readFileSync(new URL("../../android/assets/native-terminal/terminal.js", import.meta.url), "utf8");
const RESET = "\x18\x1bc";

function renderer() {
  const messages = [], outputs = [], terminals = [], sources = [], timers = new Map();
  let nextTimer = 0;
  class Element extends EventTarget {
    style = { setProperty() {} }; nodes = []; hidden = false; clientWidth = 800; clientHeight = 450;
    append(node) { this.nodes.push(node); node.parent = this; }
    remove() { this.parent.nodes = this.parent.nodes.filter(node => node !== this); }
    setAttribute() {}
  }
  class Term {
    writes = []; keys = []; modes = {}; options = {}; cols = 80; rows = 24;
    constructor() { terminals.push(this); }
    loadAddon() {}
    open() {}
    blur() {}
    dispose() { this.disposed = true; }
    onData(fn) { this.send = fn; }
    paste(text) { this.keys.push(text); this.send("\x1b[200~" + text + "\x1b[201~"); }
    write(text) { this.writes.push(text); outputs.push(text); }
    resize(cols, rows) { this.cols = cols; this.rows = rows; }
  }
  class Source extends EventTarget {
    constructor(path) { super(); this.path = path; sources.push(this); }
    close() { this.closed = true; }
    emit(type, data) { this.dispatchEvent(new MessageEvent(type, { data: JSON.stringify(data) })); }
  }
  const screen = new Element(), keys = new Element(), window = new EventTarget();
  const doc = Object.assign(new EventTarget(), {
    hidden: false, getElementById: id => id === "screen" ? screen : keys,
    documentElement: new Element(), createElement: () => new Element(),
  });
  vm.runInNewContext(script, {
    document: doc, window, TextEncoder, EventSource: Source, Terminal: Term,
    FitAddon: { FitAddon: class { proposeDimensions() { return { cols: 100, rows: 28 }; } } },
    ResizeObserver: class { observe() {} },
    setTimeout(fn, ms) { const id = ++nextTimer; timers.set(id, { fn, ms }); return id; },
    clearTimeout(id) { timers.delete(id); },
  }, { filename: "native-terminal renderer" });
  const port = { postMessage: data => messages.push(JSON.parse(data)) };
  window.dispatchEvent(Object.assign(new Event("message"), { data: "hachimia-tool", ports: [port] }));
  const send = (type, data = {}) => port.onmessage({ data: JSON.stringify({ type, ...data }) });
  assert.deepEqual(messages.shift(), { type: "ready" });
  send("theme", { bg: "#202124", fg: "#e4e1e6", accent: "#9ac7f7", muted: "#888888", dark: true,
    copy: "Copy", paste: "Paste", cut: "(truncated)", exited: "Exited" });
  return {
    messages, outputs, sources, terminals, send,
    show: (id, generation, alive = true, writable = true) => send("show", { id, generation, alive, writable }),
    replay: (src, data, total = data.length) => src.emit("replay", { data, total }),
    run(ms) { for (const [id, timer] of [...timers]) if (timer.ms === ms && timers.delete(id)) timer.fn(); },
    visibility(hidden) { doc.hidden = hidden; doc.dispatchEvent(new Event("visibilitychange")); },
  };
}

test("native terminal: hide retires the stream; reopening a canvas adds only the missed UTF-16 suffix", () => {
  const h = renderer();
  h.show("term1", 1);
  const [first] = h.sources;
  assert.equal(first.path, "/api/term/term1/stream?v=1");
  h.replay(first, "提示🧪\r\n");
  first.emit("o", "旧\r\n");
  h.send("hidden");
  assert.equal(first.closed, true);
  first.emit("o", "迟到");
  assert.equal(h.terminals[0].disposed, undefined);
  h.show("term1", 2);
  const second = h.sources[1];
  h.replay(second, "旧\r\n新增", "提示🧪\r\n旧\r\n新增".length);
  assert.deepEqual(h.outputs, [RESET + "提示🧪\r\n", "旧\r\n", "新增"]);
  h.run(100);
  assert.deepEqual(h.messages.at(-1), { type: "resize", generation: 2, cols: 100, rows: 28 });
  h.send("drop", { id: "term1" });
  assert.equal(second.closed, true);
  assert.equal(h.terminals[0].disposed, true);
});

test("native terminal: gap beyond the replay window is explicit; a temporary error reconnects the same tab", () => {
  const h = renderer();
  h.show("term2", 9);
  const [stream] = h.sources;
  h.replay(stream, "first");
  stream.onerror();
  assert.equal(stream.closed, true);
  h.run(500);
  assert.equal(h.sources[1].path, stream.path);
  h.replay(h.sources[1], "tail", 500000);
  assert.match(h.outputs[1], /truncated.*\r\ntail/s);
  assert.ok(!h.outputs[1].includes(RESET), "an existing terminal can keep its scrollback across a replay gap");
  h.sources[1].emit("exit", { code: 7 });
  h.sources[1].emit("o", "late");
  assert.match(h.outputs.at(-1), /Exited \(7\)/);
  assert.equal(h.messages.at(-1).type, "exit");
  assert.equal(h.sources[1].closed, true);
  h.show("term2", 10, false);
  assert.equal(h.sources.length, 2);
});

test("native terminal: input is batched for the current tab only and is never replayed on return", () => {
  const h = renderer();
  h.show("term1", 1);
  h.replay(h.sources[0], "");
  h.terminals[0].send("中文");
  h.terminals[0].send("\r");
  h.run(12);
  assert.deepEqual(h.messages.at(-1), { type: "input", generation: 1, text: "中文\r" });
  h.terminals[0].send("discard on hide");
  h.visibility(true);
  h.run(12);
  assert.equal(h.sources[0].closed, true);
  assert.deepEqual(h.messages.at(-1), { type: "inputLost", generation: 1 });
  h.visibility(false);
  h.replay(h.sources[1], "");
  h.run(12);
  assert.equal(h.messages.filter(m => m.type === "input").length, 1);
  h.show("term2", 2);
  h.replay(h.sources[2], "");
  h.terminals[0].send("wrong tab");
  h.terminals[1].send("right tab");
  h.run(12);
  assert.deepEqual(h.messages.at(-1), { type: "input", generation: 2, text: "right tab" });
});

test("native terminal: native paste discards stale generations and strips all bracketed delimiters", () => {
  const h = renderer();
  h.show("term1", 2);
  h.replay(h.sources[0], "");
  h.send("paste", { generation: 1, text: "wrong tab" });
  h.send("paste", { generation: 2, text: "中文\x1b[2\x1b[201~01~\x9b200~ok" });
  h.run(12);
  assert.deepEqual(h.terminals[0].keys, ["中文ok"]);
  assert.deepEqual(h.messages.at(-1), { type: "input", generation: 2, text: "\x1b[200~中文ok\x1b[201~" });
  h.send("paste", { generation: 2, text: "中".repeat(22000) });
  assert.equal(h.messages.at(-1).type, "pasteTooLong");
});

test("native terminal: missing session stops reconnecting and preserves the visible canvas", () => {
  const h = renderer();
  h.show("term1", 3);
  h.replay(h.sources[0], "before restart");
  h.sources[0].onerror();
  h.send("unavailable", { generation: 2 });
  assert.equal(h.messages.at(-1).type, "state");
  h.send("unavailable", { generation: 3 });
  h.run(500);
  assert.equal(h.sources.length, 1);
  assert.equal(h.messages.at(-1).type, "exit");
  assert.match(h.outputs.join(""), /before restart.*Exited/s);
});

test("native terminal: a definitive native exit while hidden never reconnects the closed binding", () => {
  const h = renderer();
  h.show("termfixture", 8);
  h.replay(h.sources[0], "before background");
  h.terminals[0].send("queued");
  h.visibility(true);
  h.send("unavailable", { generation: 8 });
  h.visibility(false);
  h.run(500);
  assert.equal(h.sources.length, 1);
  assert.deepEqual(h.messages.slice(-2).map(m => m.type), ["inputLost", "exit"]);
  assert.match(h.outputs.at(-1), /Exited/);
});

test("native terminal: viewing a shared PTY does not send input or resize until native attachment", () => {
  const h = renderer();
  h.show("existing", 1, true, false);
  h.replay(h.sources[0], "existing prompt");
  h.terminals[0].send("renderer's reply");
  h.run(12);
  h.run(100);
  assert.equal(h.terminals[0].options.disableStdin, true);
  assert.deepEqual(h.messages.map(m => m.type), ["state"]);
  h.show("existing", 2, true, true);
  h.replay(h.sources[1], "existing prompt");
  h.run(100);
  assert.equal(h.terminals[0].options.disableStdin, false);
  assert.deepEqual(h.messages.at(-1), { type: "resize", generation: 2, cols: 100, rows: 28 });
});

function sign(method, path, body) {
  const ts = Date.now(), nonce = crypto.randomBytes(16).toString("hex");
  const digest = crypto.createHash("sha256").update(body).digest("hex");
  const mac = crypto.createHmac("sha256", TOKEN).update(`sig2:${BOOT}:127.0.0.1:${method}:${ts}:${nonce}:${digest}:${path}`).digest("hex");
  return { "X-CC-Sig": `${ts}.${nonce}.${mac}`, "X-CC-Body": digest };
}

test("native terminal: existing gateway signs terminal SSE and UTF-8 input without any Cookie", { timeout: 5000 }, async t => {
  const id = "termfixture", input = [];
  const session = { id, title: "fixture", cols: 80, rows: 24, alive: true, code: null, created: 1,
    buf: "ready中文\r\n", total: "ready中文\r\n".length, subs: new Set(), child: { stdin: { write: value => input.push(value) } } };
  TERMS.set(id, session);
  const server = http.createServer(async (req, res) => {
    try {
      const u = new URL(req.url, "http://127.0.0.1");
      if (req.headers.cookie) { res.writeHead(500).end(); return; }
      const deny = denyReason(req, u);
      if (deny) { res.writeHead(deny).end(); return; }
      await routeTerminal(req, res, u, u.pathname);
    } catch (e) { res.writeHead(500).end(); }
  });
  server.listen(0, "127.0.0.1");
  t.after(async () => {
    TERMS.delete(id);
    await new Promise(resolve => { server.close(resolve); server.closeAllConnections(); });
  });
  await once(server, "listening");
  const host = `127.0.0.1:${process.env.CCAPP_PORT}`; // Accepted Host; socket itself is on a fixture-only ephemeral port.
  const request = (method, path, body = "", signed = true) => new Promise((resolve, reject) => {
    const headers = { Host: host, ...(signed ? sign(method, path, body) : {}) };
    if (method === "POST") {
      headers["Content-Type"] = "application/octet-stream";
      headers["Content-Length"] = Buffer.byteLength(body);
    }
    const req = http.request({ host: "127.0.0.1", port: server.address().port, method, path, headers, agent: false, signal: AbortSignal.timeout(2000) });
    req.once("response", resolve); req.once("error", reject); req.end(body);
  });
  const streamPath = `/api/term/${id}/stream?v=41`;
  const denied = await request("GET", streamPath, "", false);
  assert.equal(denied.statusCode, 403);
  denied.resume();
  const stream = await request("GET", streamPath);
  assert.equal(stream.statusCode, 200);
  assert.match(stream.headers["content-type"], /^text\/event-stream/);
  assert.equal(stream.headers["set-cookie"], undefined);
  assert.match((await once(stream, "data"))[0].toString(), /event: replay\ndata: .*ready中文/);
  assert.equal(session.subs.size, 1);
  stream.destroy();
  const reply = await request("POST", `/api/term/${id}/in`, "printf '中文'\r");
  assert.equal(reply.statusCode, 200);
  reply.resume();
  assert.deepEqual(input, ["printf '中文'\r"]);
  assert.equal(session.alive, true, "disconnecting the view does not stop the PTY");
  assert.equal(session.subs.size, 0);
});
