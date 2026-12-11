// Isolated native-surface shim loaded BEFORE theme.js, i18n.js and app.js.
// 1) In-memory Storage backed by native SharedPreferences snapshot (zero DOMStorage dependency).
// 2) Blocks all EventSource connections (never opens duplicate /api/events chat SSE).
// 3) Proxies /api/* fetch() through the private WebMessagePort to signed SurfaceGatewayClient.
// 4) Exposes minimal, allowlisted window.CCApp proxy (no real MainActivity JS interface).
(() => {
  "use strict";

  const B = window.__CC_SURFACE_BOOT || {};
  let port = null;
  let seq = 0;
  let ackSeq = 0;
  let lastLangAck = null;
  let suppressThemeEcho = false;
  const outbox = [];
  const inbox = [];
  const pending = new Map();
  const ackWaiters = new Map();

  const MAX_PORT_PAYLOAD = 12 * 1024 * 1024;
  function sendRaw(obj) {
    const payload = JSON.stringify(obj);
    if (payload.length > MAX_PORT_PAYLOAD) {
      throw new Error("Surface bridge message exceeds limit");
    }
    if (port) port.postMessage(payload);
    else outbox.push(payload);
  }

  function flushOutbox() {
    if (!port || !outbox.length) return;
    while (outbox.length) port.postMessage(outbox.shift());
  }

  // ── 1. In-memory localStorage / sessionStorage with native sync ────
  const SYNC_KEYS = new Set([
    "ccapp.theme", "cc.ui", "ccapp.lang", "cc.profile", "cc.navPins", "cc.navPinsV2",
    "ccapp.uifont", "ccapp.readfont", "ccapp.ufonts", "ccapp.fs", "cc.font", "cc.fontSize", "cc.uiFont",
    "cc.motion", "cc.enterKey", "cc.tbOpen", "cc.navMore", "cc.sessFold", "cc.sideFold",
    "cc.qbWarn", "cc.qbLast", "cc.qbWarned", "cc.cmdScope", "cc.bootAck", "cc.lastRead",
    "cc_lay_fold", "cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode"
  ]);

  function isSyncKey(k) {
    return SYNC_KEYS.has(k) || (B.mode === "viewer" && k.startsWith("cc.draft:") && k.length > 9);
  }

  function makeStorage(initial, syncToNative) {
    const store = Object.create(null);
    if (initial && typeof initial === "object") {
      for (const [k, v] of Object.entries(initial)) {
        if (v != null) store[String(k)] = String(v);
      }
    }
    const api = {
      get length() { return Object.keys(store).length; },
      key(i) { const ks = Object.keys(store); return i >= 0 && i < ks.length ? ks[i] : null; },
      getItem(k) { const key = String(k); return Object.prototype.hasOwnProperty.call(store, key) ? store[key] : null; },
      setItem(k, v) {
        const key = String(k), val = String(v);
        store[key] = val;
        if (syncToNative && !suppressThemeEcho && isSyncKey(key)) {
          if (key === "ccapp.lang") {
            const ackId = ++ackSeq;
            const promise = new Promise((resolve) => {
              const timer = setTimeout(() => { ackWaiters.delete(ackId); resolve(); }, 1500);
              if (timer && typeof timer.unref === "function") timer.unref();
              ackWaiters.set(ackId, { resolve, timer });
            });
            lastLangAck = { id: ackId, promise };
            sendRaw({ t: "pref_set", k: key, v: val, ackId });
          } else {
            sendRaw({ t: "pref_set", k: key, v: val });
          }
        }
      },
      removeItem(k) {
        const key = String(k);
        delete store[key];
        if (syncToNative && !suppressThemeEcho && isSyncKey(key)) sendRaw({ t: "pref_del", k: key });
      },
      clear() {
        for (const k of Object.keys(store)) {
          delete store[k];
          if (syncToNative && !suppressThemeEcho && isSyncKey(k)) sendRaw({ t: "pref_del", k });
        }
      },
    };
    if (syncToNative) {
      window.__ccSurfaceSilentDel = (k) => { delete store[String(k)]; };
    }
    return api;
  }

  const ls = makeStorage(B.prefs, true);
  const ss = makeStorage(null, false);
  try { Object.defineProperty(window, "localStorage", { value: ls, configurable: true }); } catch {}
  try { Object.defineProperty(window, "sessionStorage", { value: ss, configurable: true }); } catch {}

  // ── 2. Block EventSource completely in isolated surface ────────────
  class BlockedEventSource extends EventTarget {
    constructor(url) {
      super();
      this.url = String(url || "");
      this.readyState = 2; // CLOSED
      this.withCredentials = false;
      this.onopen = null;
      this.onmessage = null;
      this.onerror = null;
    }
    close() { this.readyState = 2; }
  }
  BlockedEventSource.CONNECTING = 0;
  BlockedEventSource.OPEN = 1;
  BlockedEventSource.CLOSED = 2;
  try { window.EventSource = BlockedEventSource; } catch {}

  // ── 3. Base64 helpers for binary API bodies & responses ────────────
  function bytesToB64(u8) {
    let bin = "";
    const step = 0x8000;
    for (let i = 0; i < u8.length; i += step) {
      bin += String.fromCharCode.apply(null, u8.subarray(i, i + step));
    }
    return btoa(bin);
  }

  function b64ToBytes(b64) {
    if (!b64) return new Uint8Array(0);
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  async function encodeBody(body) {
    if (body == null) return { body: null, bodyB64: null, ct: "" };
    if (typeof body === "string") return { body, bodyB64: null, ct: "" };
    if (body instanceof URLSearchParams) {
      return { body: body.toString(), bodyB64: null, ct: "application/x-www-form-urlencoded;charset=UTF-8" };
    }
    if (body instanceof ArrayBuffer) {
      return { body: null, bodyB64: bytesToB64(new Uint8Array(body)), ct: "application/octet-stream" };
    }
    if (ArrayBuffer.isView(body)) {
      return { body: null, bodyB64: bytesToB64(new Uint8Array(body.buffer, body.byteOffset, body.byteLength)), ct: "application/octet-stream" };
    }
    if (typeof Blob !== "undefined" && body instanceof Blob) {
      const ab = await body.arrayBuffer();
      return { body: null, bodyB64: bytesToB64(new Uint8Array(ab)), ct: body.type || "application/octet-stream" };
    }
    return { body: String(body), bodyB64: null, ct: "" };
  }

  function headerValue(headers, name) {
    if (!headers) return "";
    const needle = name.toLowerCase();
    if (headers instanceof Headers) return headers.get(name) || "";
    if (Array.isArray(headers)) {
      for (const [k, v] of headers) if (String(k).toLowerCase() === needle) return String(v);
      return "";
    }
    for (const [k, v] of Object.entries(headers)) {
      if (k.toLowerCase() === needle) return String(v);
    }
    return "";
  }

  const CHUNK_THRESHOLD = 512 * 1024;
  const CHUNK_RAW_BYTES = 768 * 1024; // multiple of 3 -> clean 1 MB Base64 chunks well below 16 MB port limit

  function binaryUploadInfo(body) {
    if (body == null) return null;
    if (typeof Blob !== "undefined" && body instanceof Blob) {
      return { kind: "blob", body, size: body.size, ct: body.type || "application/octet-stream" };
    }
    if (body instanceof ArrayBuffer) {
      return { kind: "u8", u8: new Uint8Array(body), size: body.byteLength, ct: "application/octet-stream" };
    }
    if (ArrayBuffer.isView(body)) {
      return { kind: "u8", u8: new Uint8Array(body.buffer, body.byteOffset, body.byteLength), size: body.byteLength, ct: "application/octet-stream" };
    }
    return null;
  }

  // ── 4. Intercept fetch() for /api/* over WebMessagePort ────────────
  const nativeFetch = window.fetch.bind(window);
  window.fetch = async function surfaceFetch(input, init) {
    const isReq = typeof Request !== "undefined" && input instanceof Request;
    const method = String((init && init.method) || (isReq ? input.method : "") || "GET").toUpperCase();
    const rawUrl = typeof input === "string" ? input : (input && input.url) || "";
    let pathAndQuery = "", pathname = "";
    try {
      const u = new URL(rawUrl, location.href);
      if (u.origin === location.origin && u.pathname.startsWith("/api/")) {
        pathname = u.pathname;
        pathAndQuery = u.pathname + u.search;
      }
    } catch {}
    // Stream GET /api/file and /api/fonts/file/* directly via WebView shouldInterceptRequest (no 12 MiB Base64 cap)
    if (!pathAndQuery || (method === "GET" && (pathname === "/api/file" || pathname.startsWith("/api/fonts/file/")))) {
      return nativeFetch(input, init);
    }

    const signal = (init && init.signal) || (isReq ? input.signal : null) || null;
    if (signal && signal.aborted) {
      throw new DOMException("Aborted", "AbortError");
    }
    const headers = (init && init.headers) || (isReq ? input.headers : null) || null;
    let ct = headerValue(headers, "content-type");
    const lang = headerValue(headers, "x-cc-lang");
    let rawBody;
    if (init && "body" in init) {
      rawBody = init.body;
    } else if (isReq && method !== "GET" && method !== "HEAD" && input.body != null) {
      rawBody = await input.clone().arrayBuffer();
    } else {
      rawBody = null;
    }
    if (typeof rawBody === "string" && rawBody.length > CHUNK_THRESHOLD && typeof TextEncoder !== "undefined") {
      rawBody = new TextEncoder().encode(rawBody);
      if (!ct) ct = "text/plain;charset=UTF-8";
    }
    const bin = binaryUploadInfo(rawBody);

    if (bin && bin.size > CHUNK_THRESHOLD) {
      if (!ct && bin.ct) ct = bin.ct;
      const id = ++seq;
      return new Promise((resolve, reject) => {
        const onAbort = () => {
          if (pending.delete(id)) {
            sendRaw({ t: "api_abort", id });
            reject(new DOMException("Aborted", "AbortError"));
          }
        };
        if (signal) signal.addEventListener("abort", onAbort, { once: true });
        pending.set(id, { resolve, reject, signal, onAbort });
        (async () => {
          try {
            sendRaw({ t: "api_start", id, method, path: pathAndQuery, ct, lang, total: bin.size });
            for (let off = 0; off < bin.size; off += CHUNK_RAW_BYTES) {
              if (!pending.has(id)) return;
              const end = Math.min(bin.size, off + CHUNK_RAW_BYTES);
              const slice = bin.kind === "blob"
                ? new Uint8Array(await bin.body.slice(off, end).arrayBuffer())
                : bin.u8.subarray(off, end);
              if (!pending.has(id)) return;
              sendRaw({ t: "api_chunk", id, b64: bytesToB64(slice) });
            }
            if (pending.has(id)) sendRaw({ t: "api_end", id });
          } catch (err) {
            const entry = pending.get(id);
            if (entry) {
              pending.delete(id);
              if (signal) signal.removeEventListener("abort", onAbort);
              sendRaw({ t: "api_abort", id });
              reject(err instanceof Error ? err : new Error(String(err || "Upload read failed")));
            }
          }
        })();
      });
    }

    const enc = await encodeBody(rawBody);
    if (!ct && enc.ct) ct = enc.ct;

    const id = ++seq;
    return new Promise((resolve, reject) => {
      const onAbort = () => {
        if (pending.delete(id)) {
          sendRaw({ t: "api_abort", id });
          reject(new DOMException("Aborted", "AbortError"));
        }
      };
      if (signal) signal.addEventListener("abort", onAbort, { once: true });
      pending.set(id, { resolve, reject, signal, onAbort });
      const msg = { t: "api", id, method, path: pathAndQuery, ct, lang };
      if (enc.body != null) msg.body = enc.body;
      else if (enc.bodyB64 != null) msg.bodyB64 = enc.bodyB64;
      try {
        sendRaw(msg);
      } catch (err) {
        if (pending.delete(id)) {
          if (signal) signal.removeEventListener("abort", onAbort);
          reject(err instanceof Error ? err : new Error(String(err || "Request exceeds bridge limit")));
        }
      }
    });
  };

  // ── 5. Minimal allowlisted window.CCApp proxy (zero direct JS bridge) ─
  let sysDark = !!B.sysDark;
  const wallHex = typeof B.wallColor === "string" ? B.wallColor : "";
  window.CCApp = {
    nightMode: () => sysDark,
    wallColor: () => wallHex,
    openBrowser: (url) => { sendRaw({ t: "action", act: "open_browser", url: String(url || "") }); },
    copyText: (text) => { sendRaw({ t: "action", act: "copy_text", text: String(text ?? "") }); return true; },
    openUrl: (url) => { sendRaw({ t: "action", act: "open_url", url: String(url || "") }); },
    shareText: (text) => { sendRaw({ t: "action", act: "share_text", text: String(text ?? "") }); },
    saveAs: (path, name, mime) => {
      sendRaw({ t: "action", act: "save_as", path: String(path || ""), name: String(name || ""), mime: String(mime || "") });
    },
    setBars: (dark) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "bars", dark: !!dark }); },
    skinPref: (skin) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "skin", value: String(skin || "") }); },
    themePref: (mode) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "mode", value: String(mode || "") }); },
    accentPref: (l, d) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "accent", light: String(l || ""), dark: String(d || "") }); },
    langPref: (lang) => {
      if (!suppressThemeEcho) {
        const pref = ls.getItem("ccapp.lang") || "auto";
        sendRaw({ t: "theme_sync", kind: "lang", value: String(lang || ""), pref });
      }
    },
    skinPal: (l, d) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "skinPal", light: String(l || ""), dark: String(d || "") }); },
    gcPal: (l) => { if (!suppressThemeEcho) sendRaw({ t: "theme_sync", kind: "gcPal", light: String(l || "") }); },
    ...(B.mode === "settings" ? {
      pickDevkit: () => { sendRaw({ t: "action", act: "pick_devkit" }); },
      uninstall: (item) => { sendRaw({ t: "action", act: "uninstall", item: String(item || "") }); },
    } : {}),
  };

  // ── 6. Bridge channel registry & native → web dispatch ─────────────
  window.__ccSurfaceSend = sendRaw;
  window.__ccSurfaceBoot = B;
  window.__ccSurfaceAwaitPref = (key) => (key === "ccapp.lang" && lastLangAck) ? lastLangAck.promise : Promise.resolve();
  window.__ccSurfaceCtrlReady = () => {
    while (inbox.length && window.__ccSurfaceCtrl && typeof window.__ccSurfaceCtrl.onMessage === "function") {
      window.__ccSurfaceCtrl.onMessage(inbox.shift());
    }
    sendRaw({ t: "ctrl_ready" });
  };

  function applyInsets(ins) {
    if (!ins) return;
    const r = document.documentElement.style;
    if (typeof ins.top === "number") r.setProperty("--safe-t", ins.top + "px");
    if (typeof ins.bottom === "number") r.setProperty("--safe-b", ins.bottom + "px");
    if (typeof ins.left === "number") r.setProperty("--safe-l", ins.left + "px");
    if (typeof ins.right === "number") r.setProperty("--safe-r", ins.right + "px");
  }
  applyInsets(B.insets);

  function handleNativeMessage(raw) {
    let msg;
    try { msg = JSON.parse(raw); } catch { return; }
    if (!msg || !msg.t) return;
    if (msg.t === "pref_ack") {
      const w = ackWaiters.get(msg.id);
      if (w) {
        ackWaiters.delete(msg.id);
        clearTimeout(w.timer);
        w.resolve();
      }
      if (lastLangAck && lastLangAck.id === msg.id) lastLangAck = null;
      return;
    }
    if (msg.t === "api_res") {
      const entry = pending.get(msg.id);
      if (!entry) return;
      pending.delete(msg.id);
      if (entry.signal) entry.signal.removeEventListener("abort", entry.onAbort);
      if (msg.err) {
        entry.reject(new Error(msg.err));
        return;
      }
      try {
        const bytes = b64ToBytes(msg.bodyB64 || "");
        const hdrs = new Headers();
        if (msg.ct) hdrs.set("content-type", msg.ct);
        if (msg.disp) hdrs.set("content-disposition", msg.disp);
        if (msg.mtime) hdrs.set("x-mtime", msg.mtime);
        const st = Number(msg.status) || 200;
        const bodyInit = (st === 204 || st === 205 || st === 304) ? null : bytes;
        entry.resolve(new Response(bodyInit, { status: st, headers: hdrs }));
      } catch (err) {
        entry.reject(err instanceof Error ? err : new Error(String(err || "Malformed bridge response")));
      }
      return;
    }
    if (msg.t === "insets") {
      applyInsets(msg);
      return;
    }
    if (msg.t === "prefs_sync" && msg.prefs && typeof msg.prefs === "object") {
      suppressThemeEcho = true;
      try {
        for (const k of SYNC_KEYS) {
          if (Object.prototype.hasOwnProperty.call(msg.prefs, k) && msg.prefs[k] != null) {
            ls.setItem(k, String(msg.prefs[k]));
          } else {
            ls.removeItem(k);
          }
        }
      } finally {
        suppressThemeEcho = false;
      }
      if (window.__ccSurfaceCtrl && typeof window.__ccSurfaceCtrl.onPrefsSync === "function") {
        try { window.__ccSurfaceCtrl.onPrefsSync(msg.prefs); } catch { /* 偏好同步回调失败可忽略 */ }
      }
      return;
    }
    if (msg.t === "theme") {
      suppressThemeEcho = true;
      try {
        if (typeof msg.sysDark === "boolean") sysDark = msg.sysDark;
        if (typeof msg.themePref === "string") ls.setItem("ccapp.theme", msg.themePref);
        if (typeof msg.fs === "string") ls.setItem("ccapp.fs", msg.fs);
        if (typeof msg.uifont === "string") ls.setItem("ccapp.uifont", msg.uifont);
        if (typeof msg.readfont === "string") ls.setItem("ccapp.readfont", msg.readfont);
        if (typeof msg.ufonts === "string") ls.setItem("ccapp.ufonts", msg.ufonts);
        if (typeof msg.uiJson === "string") ls.setItem("cc.ui", msg.uiJson);
        if (window.Theme) {
          if (typeof msg.ufonts === "string" && typeof window.Theme.setFonts === "function") {
            try { window.Theme.setFonts(JSON.parse(msg.ufonts)); } catch {}
          }
          if (typeof window.Theme.setType === "function") {
            if (typeof msg.uifont === "string") try { window.Theme.setType("uifont", msg.uifont); } catch {}
            if (typeof msg.readfont === "string") try { window.Theme.setType("readfont", msg.readfont); } catch {}
            if (typeof msg.fs === "string") try { window.Theme.setType("fs", msg.fs); } catch {}
          }
          if (typeof window.Theme.system === "function") {
            try { window.Theme.system(sysDark); } catch {}
          }
          if (typeof window.Theme.set === "function" && typeof msg.themePref === "string") {
            try { window.Theme.set(msg.themePref); } catch {}
          } else if (typeof window.Theme.apply === "function") {
            try { window.Theme.apply(); } catch {}
          }
        }
      } finally {
        suppressThemeEcho = false;
      }
      if (window.__ccSurfaceCtrl && typeof window.__ccSurfaceCtrl.onThemeSync === "function") {
        try { window.__ccSurfaceCtrl.onThemeSync(msg); } catch { /* 主题同步回调失败可忽略 */ }
      }
      return;
    }
    if (window.__ccSurfaceCtrl && typeof window.__ccSurfaceCtrl.onMessage === "function") {
      window.__ccSurfaceCtrl.onMessage(msg);
    } else {
      inbox.push(msg);
    }
  }

  window.addEventListener("message", (ev) => {
    if (ev.data === "hachimia-surface" && ev.ports && ev.ports[0]) {
      port = ev.ports[0];
      port.onmessage = (e) => handleNativeMessage(e.data);
      port.start();
      flushOutbox();
      sendRaw({ t: "ready" });
    }
  });

  if (B.earlyHandshake && !port) {
    const seqQ = typeof B.bootSeq === "number" && B.bootSeq > 0 ? ("?seq=" + B.bootSeq) : "";
    try { Promise.resolve(nativeFetch("/__surface_ready" + seqQ)).catch(() => {}); } catch { /* 早期握手探测失败可忽略 */ }
  }
})();
