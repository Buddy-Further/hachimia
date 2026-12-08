/* global Terminal, FitAddon */
(() => {
  'use strict';
  const screen = document.getElementById('screen');
  const keys = document.getElementById('keys');
  const state = {
    port: null, current: null, surfaces: new Map(), fontSize: 14,
    ctrl: false, alt: false,
    text: {}, theme: {}, fitTimer: 0,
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
    state.current = { surface, generation, writable: alive && writable === true, sentSize: '', fitted: false,
      connected: false, frame: null };
    setWritable(state.current.writable);
    scheduleFit();
    post(surface.ended ? 'exit' : 'subscribe');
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
    clearTimeout(state.fitTimer);
    state.fitTimer = 0;
    keys.hidden = true;
    resetModifiers();
    if (!binding) return;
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

  function waiting(binding) {
    binding.connected = false;
    cancelInput(binding);
    binding.frame = null;
  }

  function receiveFrame(binding, message) {
    const { serial, event, json, more } = message;
    const ack = accepted => post('frameAck', { generation: binding.generation, serial, accepted });
    // Native visibility owns this subscription. Chromium can still report hidden on the first frame after resume.
    if (state.current !== binding || binding.surface.ended || !Number.isSafeInteger(serial)
        || !['replay', 'o', 'exit'].includes(event) || typeof json !== 'string') { ack(false); return; }
    const frame = binding.frame ||= { event, size: 0, chunks: [] };
    frame.size += json.length;
    if (frame.event !== event || frame.size > 6 * 256 * 1024 + 1024) {
      binding.frame = null;
      ack(false);
      return;
    }
    frame.chunks.push(json);
    if (more) { ack(true); return; }
    binding.frame = null;
    const value = decode(frame.chunks.join(''));
    const { surface } = binding;
    if (event === 'replay') {
      const data = typeof value === 'string' ? value : value?.data;
      const total = value?.total;
      if (typeof data !== 'string' || (total !== undefined && (!Number.isSafeInteger(total) || total < data.length))) {
        ack(false);
        return;
      }
      replayOutput(surface, { data, total }, () => {
        if (state.current !== binding) { ack(false); return; }
        binding.connected = true;
        binding.sentSize = '';
        ack(true);
        scheduleFit();
      });
    } else if (event === 'o' && binding.connected && typeof value === 'string') {
      if (typeof surface.seen === 'number') surface.seen += value.length;
      surface.xt.write(value, () => ack(true));
    } else if (event === 'exit' && binding.connected) {
      ack(true);
      end(binding, Number.isInteger(value?.code) ? value.code : null);
    } else ack(false);
  }

  function replayOutput(surface, { data, total }, done) {
    const seen = surface.seen;
    surface.seen = total;
    if (typeof seen === 'number' && total >= seen && total - seen <= data.length) {
      if (total > seen) surface.xt.write(data.slice(-(total - seen)), done);
      else done();
    } else {
      const lost = typeof seen === 'number' ? total > seen : total > data.length;
      // An old gateway without offsets needs a full replay rather than appending a guessed suffix.
      // With offsets on both sides, keep the scrollback while resetting stale screen modes after a gap.
      const fresh = seen === undefined || total === undefined;
      const reset = fresh ? '\x18\x1bc' : `\x18\x1b[?1049l\x1b[?1047l\x1b[?47l\x1b[!p\x1b[0m\x1b[r\x1b[${surface.xt.rows};1H`;
      surface.xt.write(reset + (fresh ? '' : '\r\n'.repeat(surface.xt.rows))
        + (lost ? `\x1b[2m${state.text.cut || ''}\x1b[0m\r\n` : '') + data, done);
    }
  }

  function end(binding, code = null) {
    if (state.current !== binding || binding.surface.ended) return;
    const { surface } = binding;
    cancelInput(binding);
    binding.connected = false;
    binding.frame = null;
    surface.ended = true;
    binding.writable = false;
    setWritable(false);
    if (state.text.exited) surface.xt.write(`\r\n\x1b[2m[${state.text.exited}${code === null ? '' : ` (${code})`}]\x1b[0m\r\n`);
    post('exit');
  }

  function decode(data) {
    try { return JSON.parse(data); }
    catch { return null; }
  }

  function input(binding, text) {
    if (!text || !current(binding) || !binding.writable || binding.surface.ended) return;
    if (!binding.connected) { post('inputLost'); return; }
    const surface = binding.surface;
    if (surface.pending.length + text.length > INPUT_LIMIT) { post('inputLost'); return; }
    surface.pending += text;
    if (!surface.timer) surface.timer = setTimeout(() => {
      surface.timer = 0;
      const pending = surface.pending;
      surface.pending = '';
      if (!pending || !current(binding) || !binding.connected) return;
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
    const binding = state.current?.generation === data.generation ? state.current : null;
    switch (data.type) {
      case 'theme': applyTheme(data); break;
      case 'show': activate(data); break;
      case 'hidden': detach(); break;
      case 'drop': drop(data.id); break;
      case 'frame': if (binding) receiveFrame(binding, data); break;
      case 'waiting': if (binding) waiting(binding); break;
      case 'unavailable': if (binding) end(binding); break;
      case 'paste': if (binding?.writable) paste(binding, data.text); break;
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
    if (document.hidden) cancelInput(binding);
    else scheduleFit();
  });
  syncModifiers();
})();
