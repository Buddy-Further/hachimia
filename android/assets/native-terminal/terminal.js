/* global Terminal, FitAddon */
(() => {
  'use strict';
  const screen = document.getElementById('screen');
  const keys = document.getElementById('keys');
  const state = {
    port: null, current: null, surfaces: new Map(), fontSize: 14,
    ctrl: false, alt: false, online: false,
    text: {}, theme: {}, fitTimer: 0, retryTimer: 0,
  };
  const RETAINED = 8;
  const INPUT_LIMIT = 64 * 1024;
  const encoder = new TextEncoder();

  function post(type, fields = {}) {
    if (state.port) state.port.postMessage(JSON.stringify({ type, generation: state.current?.generation, ...fields }));
  }

  function current(binding) { return state.current === binding && !document.hidden; }

  function activate({ id, generation, alive, writable }) {
    detach();
    if (typeof id !== 'string' || !/^[0-9a-z]{1,40}$/.test(id) || !Number.isSafeInteger(generation)) return;
    const surface = surfaceFor(id);
    surface.node.hidden = false;
    keys.hidden = false;
    state.current = { surface, generation, writable: alive && writable === true, source: null, delay: 500, sentSize: '', fitted: false, connected: false };
    setWritable(state.current.writable);
    scheduleFit();
    if (!surface.ended) attach(state.current);
    else post('exit');
  }

  function surfaceFor(id) {
    let surface = state.surfaces.get(id);
    if (surface) {
      state.surfaces.delete(id);
      state.surfaces.set(id, surface);
      return surface;
    }
    if (state.surfaces.size >= RETAINED) drop(state.surfaces.keys().next().value);
    const node = document.createElement('div');
    node.className = 'term';
    screen.append(node);
    const xt = new Terminal({
      fontSize: state.fontSize,
      fontFamily: 'ui-monospace, "Droid Sans Mono", "Noto Sans Mono", monospace',
      theme: state.theme, scrollback: 5000, cursorBlink: false, allowProposedApi: false, disableStdin: true,
      linkHandler: { activate: () => {}, allowNonHttpProtocols: false },
    });
    const fit = new FitAddon.FitAddon();
    xt.loadAddon(fit);
    xt.open(node);
    surface = { id, node, xt, fit, seen: undefined, ended: false, pending: '', timer: 0 };
    state.surfaces.set(id, surface);
    xt.onData(data => {
      const binding = state.current;
      if (binding?.surface === surface) input(binding, modifiers(data));
    });
    node.addEventListener('paste', e => {
      e.preventDefault();
      e.stopImmediatePropagation();
      const binding = state.current;
      if (binding?.surface === surface) paste(binding, e.clipboardData?.getData('text/plain') || '');
    }, true);
    return surface;
  }

  function drop(id) {
    const surface = state.surfaces.get(id);
    if (!surface) return;
    if (state.current?.surface === surface) detach();
    clearTimeout(surface.timer);
    surface.xt.dispose();
    surface.node.remove();
    state.surfaces.delete(id);
  }

  function detach() {
    const binding = state.current;
    if (binding) cancelInput(binding);
    state.current = null;
    state.online = false;
    clearTimeout(state.retryTimer);
    clearTimeout(state.fitTimer);
    state.fitTimer = 0;
    keys.hidden = true;
    resetModifiers();
    if (!binding) return;
    binding.source?.close();
    binding.surface.xt.blur();
    binding.surface.node.hidden = true;
  }

  function cancelInput(binding) {
    const surface = binding.surface;
    clearTimeout(surface.timer);
    surface.timer = 0;
    if (surface.pending) {
      surface.pending = '';
      post('inputLost', { generation: binding.generation });
    }
  }

  function attach(binding) {
    if (!current(binding) || binding.source || binding.surface.ended) return;
    const { surface, generation } = binding;
    // The WebView intercepts this virtual, same-origin GET, signs the real request and strips response headers.
    const source = new EventSource(`/api/term/${surface.id}/stream?v=${generation}`);
    binding.source = source;
    const valid = () => current(binding) && source === binding.source;
    source.addEventListener('replay', event => {
      if (!valid()) return;
      const replay = decode(event.data);
      if (!replay || typeof replay.data !== 'string' || !Number.isSafeInteger(replay.total) || replay.total < 0) return;
      replayOutput(surface, replay);
      binding.connected = true;
      binding.delay = 500;
      binding.sentSize = '';
      state.online = true;
      post('state', { state: 'connected' });
      scheduleFit();
    });
    source.addEventListener('o', event => {
      if (!valid()) return;
      const data = decode(event.data);
      if (typeof data !== 'string') return;
      surface.xt.write(data);
      if (typeof surface.seen === 'number') surface.seen += data.length;
    });
    source.addEventListener('exit', event => {
      if (!valid()) return;
      const result = decode(event.data);
      const code = Number.isInteger(result?.code) ? result.code : null;
      end(binding, code);
    });
    source.onerror = () => {
      if (!valid()) return;
      source.close();
      binding.source = null;
      binding.connected = false;
      state.online = false;
      cancelInput(binding);
      post('state', { state: 'waiting' });
      // The native interceptor handles a definitive 404; transient failures back off without discarding the canvas.
      state.retryTimer = setTimeout(() => attach(binding), binding.delay);
      binding.delay = Math.min(5000, binding.delay * 2);
    };
  }

  function replayOutput(surface, { data, total }) {
    const seen = surface.seen;
    if (typeof seen === 'number' && total >= seen && total - seen <= data.length) {
      if (total > seen) surface.xt.write(data.slice(-(total - seen)));
    } else {
      const lost = typeof seen === 'number' ? total > seen : total > data.length;
      // After a gap leave alt screen, reset modes and attributes, and scroll past the stale display.
      // RIS would also erase scrollback already read by the user.
      const reset = seen === undefined ? '\x18\x1bc' : `\x18\x1b[?1049l\x1b[?1047l\x1b[?47l\x1b[!p\x1b[0m\x1b[r\x1b[${surface.xt.rows};1H`;
      surface.xt.write(reset + (seen === undefined ? '' : '\r\n'.repeat(surface.xt.rows))
        + (lost ? `\x1b[2m${state.text.cut || ''}\x1b[0m\r\n` : '') + data);
    }
    surface.seen = total;
  }

  function end(binding, code = null) {
    if (state.current !== binding || binding.surface.ended) return;
    const { surface } = binding;
    cancelInput(binding);
    binding.source?.close();
    binding.source = null;
    surface.ended = true;
    binding.writable = false;
    setWritable(false);
    state.online = false;
    clearTimeout(state.retryTimer);
    if (state.text.exited) surface.xt.write(`\r\n\x1b[2m[${state.text.exited}${code === null ? '' : ` (${code})`}]\x1b[0m\r\n`);
    post('exit');
  }

  function decode(data) {
    try { return JSON.parse(data); }
    catch { return null; }
  }

  function input(binding, text) {
    if (!text || !current(binding) || !binding.writable || binding.surface.ended) return;
    if (!state.online) { post('inputLost'); return; }
    const surface = binding.surface;
    if (surface.pending.length + text.length > INPUT_LIMIT) { post('inputLost'); return; }
    surface.pending += text;
    if (!surface.timer) surface.timer = setTimeout(() => {
      surface.timer = 0;
      const pending = surface.pending;
      surface.pending = '';
      if (!pending || !current(binding) || !state.online) return;
      if (encoder.encode(pending).length <= INPUT_LIMIT) post('input', { text: pending });
      else post('inputLost');
    }, 12);
  }

  function cleanPaste(text) {
    // One linear stack pass removes nested bracketed paste delimiters, including C1 CSI.
    const out = [];
    for (const ch of text) {
      out.push(ch);
      const n = out.length;
      if (ch !== '~' || n < 5 || !['0', '1'].includes(out[n - 2]) || out[n - 3] !== '0' || out[n - 4] !== '2') continue;
      if (out[n - 5] === '\x9b') out.length -= 5;
      else if (n >= 6 && out[n - 5] === '[' && out[n - 6] === '\x1b') out.length -= 6;
    }
    return out.join('');
  }

  function paste(binding, text) {
    if (!text || !current(binding)) return;
    if (text.length > INPUT_LIMIT || encoder.encode(text).length > INPUT_LIMIT - 12) { post('pasteTooLong'); return; }
    const clean = cleanPaste(text);
    if (clean) binding.surface.xt.paste(clean);
  }

  function scheduleFit() {
    if (state.fitTimer) return;
    state.fitTimer = setTimeout(() => {
      state.fitTimer = 0;
      const binding = state.current;
      if (!binding || !current(binding) || !screen.clientWidth || !screen.clientHeight) return;
      const { xt, fit } = binding.surface;
      const size = fit.proposeDimensions();
      if (!size || !Number.isFinite(size.cols) || !Number.isFinite(size.rows)) return;
      const cols = Math.min(500, size.cols), rows = Math.min(300, size.rows);
      // Do not repeatedly resize in response to the native warning taking up the very rows we need.
      if (cols < 20 || rows < 5) return;
      if (!binding.fitted || cols !== xt.cols || rows !== xt.rows) {
        binding.fitted = true;
        xt.resize(cols, rows);
      }
      const key = `${cols}x${rows}`;
      if (!binding.connected || !binding.writable || binding.sentSize === key) return;
      binding.sentSize = key;
      post('resize', { cols, rows });
    }, 100);
  }

  const buttons = [
    ['Esc', '\x1b'], ['Tab', '\t'], ['Ctrl', 'ctrl'], ['Alt', 'alt'],
    ['←', '\x1b[D'], ['↑', '\x1b[A'], ['↓', '\x1b[B'], ['→', '\x1b[C'],
    ['↵', '\r'], ['⌫', '\x7f'], ['Del', '\x1b[3~'], ['Home', '\x1b[H'], ['End', '\x1b[F'],
    ['PgUp', '\x1b[5~'], ['PgDn', '\x1b[6~'], ['|', '|'], ['~', '~'], ['/', '/'], ['-', '-'],
    ['', 'paste'], ['', 'copy'], ['A−', 'smaller'], ['A+', 'larger'],
  ];
  const controlButtons = new Map();
  for (const [label, key] of buttons) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('pointerdown', e => { if (e.pointerType === 'mouse') e.preventDefault(); });
    button.addEventListener('mousedown', e => e.preventDefault());
    button.addEventListener('click', e => { if (e.isTrusted) press(key); });
    keys.append(button);
    controlButtons.set(key, button);
  }

  function setWritable(writable) {
    state.current.surface.xt.options.disableStdin = !writable;
    for (const [key, button] of controlButtons) {
      button.hidden = !writable && key !== 'copy' && key !== 'smaller' && key !== 'larger';
    }
  }

  function resetModifiers() {
    state.ctrl = state.alt = false;
    syncModifiers();
  }

  function syncModifiers() {
    for (const key of ['ctrl', 'alt']) controlButtons.get(key)?.setAttribute('aria-pressed', String(state[key]));
  }

  function modifiers(text) {
    if ((!state.ctrl && !state.alt) || (text.length > 1 && (!text.startsWith('\x1b') || text.startsWith('\x1b[200~')))) return text;
    const chord = Number(state.alt) * 2 + Number(state.ctrl) * 4 + 1;
    if (text.length === 1) {
      if (state.ctrl) {
        const code = text.toUpperCase().charCodeAt(0);
        if (code >= 64 && code <= 95) text = String.fromCharCode(code - 64);
        else if (text === ' ') text = '\x00';
        else if (text === '?') text = '\x7f';
        else if (text === '\x7f') text = '\b';
      }
      if (state.alt) text = '\x1b' + text;
    } else {
      const cursor = /^\x1b(?:\[|O)([ABCDHF])$/.exec(text);
      const fixed = /^\x1b\[([0-9]+)~$/.exec(text);
      if (cursor) text = `\x1b[1;${chord}${cursor[1]}`;
      else if (fixed) text = `\x1b[${fixed[1]};${chord}~`;
      else if (state.alt) text = '\x1b' + text;
    }
    resetModifiers();
    return text;
  }

  function press(key) {
    const binding = state.current;
    if (!binding || !current(binding)) return;
    const { xt } = binding.surface;
    if (key === 'ctrl' || key === 'alt') { state[key] = !state[key]; syncModifiers(); return; }
    if (key === 'smaller' || key === 'larger') {
      state.fontSize = Math.max(8, Math.min(28, state.fontSize + (key === 'larger' ? 1 : -1)));
      for (const surface of state.surfaces.values()) surface.xt.options.fontSize = state.fontSize;
      scheduleFit();
      return;
    }
    if (key === 'copy') {
      const selection = xt.getSelection();
      const text = selection || recentText(xt);
      if (text) post('copy', { text: text.slice(-12000) });
      return;
    }
    if (key === 'paste') { post('paste'); xt.focus(); return; }
    if (xt.modes.applicationCursorKeysMode && /^\x1b\[[ABCDHF]$/.test(key)) key = '\x1bO' + key[2];
    input(binding, modifiers(key));
    xt.focus();
  }

  function recentText(xt) {
    const buffer = xt.buffer.active;
    const lines = [];
    for (let i = Math.max(0, buffer.length - 250); i < buffer.length; ++i) {
      const line = buffer.getLine(i);
      if (!line) continue;
      const text = line.translateToString(!buffer.getLine(i + 1)?.isWrapped);
      if (line.isWrapped && lines.length) lines[lines.length - 1] += text;
      else lines.push(text);
    }
    return lines.join('\n').trimEnd();
  }

  function applyTheme(message) {
    const root = document.documentElement.style;
    root.setProperty('--panel', message.bg);
    root.setProperty('--foreground', message.fg);
    root.setProperty('--accent', message.accent);
    root.setProperty('--muted', message.muted);
    root.colorScheme = message.dark ? 'dark' : 'light';
    state.text = message;
    state.theme = { background: message.bg, foreground: message.fg, cursor: message.accent };
    if (!message.dark) Object.assign(state.theme, {
      black: '#24292f', red: '#cf222e', green: '#116329', yellow: '#7d4e00', blue: '#0550ae', magenta: '#8250df', cyan: '#1b7c83', white: '#6e7781',
      brightBlack: '#57606a', brightRed: '#a40e26', brightGreen: '#1a7f37', brightYellow: '#633c01',
      brightBlue: '#0969da', brightMagenta: '#8250df', brightCyan: '#1b7c83', brightWhite: '#6e7781',
    });
    for (const surface of state.surfaces.values()) surface.xt.options.theme = state.theme;
    for (const key of ['copy', 'paste']) controlButtons.get(key).textContent = message[key];
  }

  function message(event) {
    const data = decode(event.data);
    if (!data) return;
    switch (data.type) {
      case 'theme': applyTheme(data); break;
      case 'show': activate(data); break;
      case 'hidden': detach(); break;
      case 'drop': drop(data.id); break;
      case 'unavailable': if (state.current?.generation === data.generation) end(state.current); break;
      case 'paste': if (state.current?.generation === data.generation) paste(state.current, data.text); break;
    }
  }

  window.addEventListener('message', event => {
    if (state.port || event.data !== 'hachimia-tool' || event.ports.length !== 1) return;
    state.port = event.ports[0];
    state.port.onmessage = message;
    post(typeof globalThis.Terminal === 'function' && typeof globalThis.FitAddon?.FitAddon === 'function' ? 'ready' : 'loadFailed');
  });
  new ResizeObserver(scheduleFit).observe(screen);
  document.addEventListener('visibilitychange', () => {
    const binding = state.current;
    if (!binding) return;
    if (document.hidden) {
      binding.source?.close();
      binding.source = null;
      binding.connected = false;
      state.online = false;
      clearTimeout(state.retryTimer);
      cancelInput(binding);
    } else { attach(binding); scheduleFit(); }
  });
  syncModifiers();
})();
