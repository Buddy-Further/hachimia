#!/usr/bin/env node
// Offline contract: real Java asset decoder -> real renderer -> a small DOM/port double.
// No Android, browser server, network, npm packages, or shared Java test output.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { after, before, test } from 'node:test';

const root = fileURLToPath(new URL('..', import.meta.url));
const scratch = fs.mkdtempSync(path.join(os.tmpdir(), 'native-reference-dom-'));
const java = 'ha.chi.mia.ui.web.NativeReferenceContentTest';
const src = fs.readFileSync(path.join(root, 'android/assets/native-reference/reference.js'), 'utf8');
const run = (bin, args) => execFileSync(bin, args, { encoding: 'utf8', env: { ...process.env, TMPDIR: scratch } });
const jvm = (...args) => run('java', ['-Drepo.root=' + root, '-cp', scratch, java, ...args]);
const frames = (...args) => jvm('--wire', ...args).trimEnd().split('\n');

after(() => fs.rmSync(scratch, { recursive: true, force: true }));
before(() => {
  const javaRoot = path.join(root, 'android/java/ha/chi/mia/ui');
  run('javac', ['--release', '17', '-d', scratch, path.join(javaRoot, 'model/JsonWriter.java'),
    path.join(javaRoot, 'model/MiniJson.java'), path.join(javaRoot, 'web/NativeReferenceContent.java'),
    path.join(root, 'android/tests/ha/chi/mia/ui/web/NativeReferenceContentTest.java')]);
});

class Events {
  listeners = new Map();
  addEventListener(type, fn, { once } = {}) {
    if (!this.listeners.has(type)) this.listeners.set(type, new Map());
    this.listeners.get(type).set(fn, once);
  }
  removeEventListener(type, fn) { this.listeners.get(type)?.delete(fn); }
  trigger(type, event = {}) {
    for (const [fn, once] of this.listeners.get(type) ?? []) {
      if (once) this.removeEventListener(type, fn);
      fn(event);
    }
  }
}

const allowed = new Set('header input div nav main p h1 section h2 span time button h3 h4 h5 h6 pre code strong ol ul li details summary table thead tbody th tr td'.split(' '));
class Node extends Events {
  constructor(tag, value = '') { super(); this.tag = tag; this.value = value; }
  childNodes = [];
  attributes = new Map();
  css = new Map();
  style = { setProperty: (name, value) => this.css.set(name, value) };
  scrollTop = 0;
  scrollLeft = 0;
  clientHeight = 250;
  scrollHeight = 2000;
  hidden = false;
  className = '';
  classList = { toggle: (name, on) => { this.className = on ? name : ''; } };
  get textContent() { return this.tag === '#text' ? this.value : this.childNodes.map(n => n.textContent).join(''); }
  set textContent(value) { this.childNodes = [new Node('#text', String(value))]; }
  append(...nodes) {
    for (const node of nodes) {
      if (node.tag === '#fragment') this.childNodes.push(...node.childNodes.splice(0));
      else this.childNodes.push(node);
    }
  }
  replaceChildren(...nodes) { this.childNodes = []; this.append(...nodes); }
  setAttribute(name, value) { this.attributes.set(name, value); }
  removeAttribute(name) { this.attributes.delete(name); }
  getAttribute(name) { return this.attributes.get(name); }
  getBoundingClientRect() { return this.bounds ?? { top: 0, bottom: 400, left: 0, right: 400 }; }
  scrollBy(x, y) { this.scrollLeft += x; this.scrollTop += y; }
  focus(options) { this.focused = options; }
  set innerHTML(_) { throw new Error('DOM markup parser must not be used'); }
  set outerHTML(_) { throw new Error('DOM markup parser must not be used'); }
  set href(_) { throw new Error('Content URL must not be used'); }
  set src(_) { throw new Error('Content URL must not be used'); }
}

function renderer() {
  const ids = { controls: 'header', layout: 'div', query: 'input', directory: 'nav', content: 'main', lead: 'header', empty: 'p' };
  const dom = Object.fromEntries(Object.entries(ids).map(([id, tag]) => [id, new Node(tag)]));
  dom.controls.hidden = dom.layout.hidden = dom.lead.hidden = dom.empty.hidden = true;
  dom.content.append(dom.lead, dom.empty);
  dom.layout.append(dom.directory, dom.content);
  const made = new Set(), window = new Events(), documentElement = new Node('html');
  const jobs = new Map();
  let frame = 0;
  const document = {
    documentElement,
    getElementById: id => dom[id],
    createTextNode: text => new Node('#text', text),
    createDocumentFragment: () => new Node('#fragment'),
    createElement(tag) { assert.ok(allowed.has(tag), `unexpected active/unknown element: ${tag}`); made.add(tag); return new Node(tag); },
  };
  const messages = [];
  const port = { close() { this.closed = true; }, postMessage(raw) { messages.push(JSON.parse(raw)); } };
  vm.runInNewContext(src, {
    window, document,
    requestAnimationFrame: fn => { jobs.set(++frame, fn); return frame; },
    cancelAnimationFrame: id => jobs.delete(id),
  }, { filename: 'reference.js' });
  const raw = data => port.onmessage?.({ data });
  return { dom, made, port, messages, documentElement, raw,
    bind(isTrusted = true) { window.trigger('message', { data: 'hachimia-tool', ports: [port], isTrusted }); },
    hide() { window.trigger('pagehide'); },
    accept(message) { raw(JSON.stringify(message)); },
    search(value) { dom.query.value = value; dom.query.trigger('input'); },
    tick() { for (const [id, fn] of jobs) { jobs.delete(id); fn(); } },
  };
}

function all(root, tag) {
  return [root, ...root.childNodes.flatMap(node => all(node, tag))].filter(node => node.tag === tag);
}
const enTheme = { type: 'theme', lang: 'en', bg: '#faf9f5', search: 'Search', empty: 'No matches', installed: 'Installed' };
function load(r, wire, theme = enTheme) {
  r.bind();
  r.accept(theme);
  wire.forEach(r.raw);
  assert.deepEqual(r.messages, [{ type: 'ready' }, { type: 'shown' }]);
  assert.equal(r.dom.layout.hidden, false);
}
const shown = (root, tag) => all(root, tag).filter(n => !n.hidden);

test('pure Java decoder verifies exact assets, full corpora, and limits', () => {
  assert.match(jvm(), /PASS NativeReferenceContentTest/);
});

test('English fallback Help keeps sections, tables, ordered and nested lists, code, and known-issue disclosures', () => {
  const r = renderer();
  r.bind(false);
  assert.deepEqual(r.messages, []);
  load(r, frames('help', 'zh-Hant', ''), { ...enTheme, lang: 'zh-Hant', search: '搜尋' });
  const { content, directory, lead, empty, query } = r.dom;
  const sections = all(content, 'section');
  const buttons = all(directory, 'button');
  assert.equal(content.lang, 'en');
  assert.equal(r.documentElement.lang, 'zh-Hant');
  assert.equal(query.placeholder, '搜尋');
  assert.equal(lead.textContent.includes('hachimia help'), true);
  assert.equal(buttons[0].textContent, 'Getting started');
  assert.equal(buttons.at(-1).textContent, 'Troubleshooting');
  assert.equal(sections.length, 14);
  assert.equal(all(content, 'ol')[0].childNodes.length, 4);
  assert.ok(all(content, 'ul').some(list => all(list, 'ul').length > 1));
  assert.equal(all(content, 'table').length, 2);
  assert.match(all(content, 'pre')[0].textContent, /Base URL: https:\/\/proxy\.example\.com\n/);
  const issues = all(content, 'details');
  assert.equal(issues.length, 9);
  assert.match(all(issues[0], 'summary')[0].textContent, /Pinyin input.*Fixed · All/);

  r.search('script error.');
  assert.deepEqual(shown(directory, 'button').map(button => button.textContent), ['Known issues']);
  assert.equal(shown(content, 'section').length, 1);
  assert.equal(empty.hidden, true);
  r.search('hachimia help');
  assert.equal(lead.hidden, false);
  assert.equal(shown(content, 'section').length, 0);
  r.search('unmatchable lorem ipsum');
  assert.equal(empty.hidden, false);
  assert.equal(empty.textContent, 'No matches');
  r.search('');
  assert.equal(shown(directory, 'button').length, 14);
  assert.equal(empty.hidden, true);
  sections.at(-1).bounds = { top: 900, bottom: 1020, left: 20, right: 380 };
  buttons.at(-1).trigger('click');
  r.tick();
  assert.equal(content.scrollTop, 892);
  assert.equal(buttons.at(-1).getAttribute('aria-current'), 'location');
  assert.equal(all(sections.at(-1), 'h2')[0].focused.preventScroll, true);
  assert.deepEqual(r.messages, [{ type: 'ready' }, { type: 'shown' }]);
});

test('Simplified Chinese content and release date, body, installed version, and in-place theme update', () => {
  const zhTheme = { ...enTheme, lang: 'zh', search: '搜索', installed: '已安装' };
  const help = renderer();
  load(help, frames('help', 'zh', ''), zhTheme);
  assert.equal(help.dom.content.lang, 'zh');
  assert.equal(all(help.dom.directory, 'button')[0].textContent, '快速上手');
  assert.equal(all(help.dom.content, 'details').length, 9);
  const release = renderer();
  load(release, frames('changelog', 'zh', '0.2.6'), zhTheme);
  const source = JSON.parse(fs.readFileSync(path.join(root, 'gateway/web/changelog/zh.json'), 'utf8'));
  const { content, directory } = release.dom;
  const notes = all(content, 'section');
  const index = all(directory, 'button');
  assert.deepEqual(index.map(button => button.textContent), source.map(row => 'v' + row.v));
  assert.deepEqual(all(content, 'time').map(time => time.dateTime), source.map(row => row.date));
  const installed = notes.filter(note => all(note, 'span').some(span => span.className === 'badge'));
  assert.equal(installed.length, 1);
  assert.equal(all(installed[0], 'h2')[0].textContent, 'v0.2.6');
  assert.equal(all(installed[0], 'span')[0].textContent, '已安装');
  release.search('０．１．０');
  assert.ok(shown(content, 'section').includes(notes.at(-1)));
  const idx0214 = source.findIndex(row => row.v === '0.2.14');
  assert.ok(idx0214 >= 0);
  release.search('快捷面板新增三项工作流命令');
  assert.deepEqual(shown(directory, 'button').map(b => b.textContent), ['v0.2.14']);
  assert.deepEqual(shown(content, 'section'), [notes[idx0214]]);
  release.accept({ ...zhTheme, dark: true, bg: '#222222', accent: 'url(https://example.invalid)', installed: '正在使用', fontScale: 1.25 });
  assert.equal(release.documentElement.css.get('--bg'), '#222222');
  assert.equal(release.documentElement.css.has('--accent'), false);
  assert.equal(release.documentElement.style.colorScheme, 'dark');
  assert.equal(release.documentElement.style.fontSize, '125%');
  assert.equal(all(installed[0], 'span')[0].textContent, '正在使用');
  assert.deepEqual(shown(content, 'section'), [notes[idx0214]]);
});

test('literal markup is inert, unknown instructions do not act, and pagehide severs the port', () => {
  const r = renderer();
  const markup = '<svg onload="no()"><script>no()</script><img src="https://example.invalid">';
  load(r, [
    JSON.stringify({ type: 'document', title: [], lead: [], lang: 'en', count: 1 }),
    JSON.stringify({ type: 'section', index: 0, current: false, date: '', title: ['Literal'], blocks: [['p', [markup]]] }),
  ]);
  assert.ok(r.dom.content.textContent.includes(markup));
  assert.equal(r.made.has('script') || r.made.has('img') || r.made.has('a'), false);
  r.accept({ type: 'request', path: '/unexpected' });
  assert.deepEqual(r.messages, [{ type: 'ready' }, { type: 'shown' }]);
  r.dom.content.trigger('scroll');
  r.hide();
  r.tick();
  assert.equal(r.port.closed, true);
  assert.equal(r.port.onmessage, null);
  assert.equal(r.dom.layout.hidden, true);
  assert.equal(r.dom.content.textContent.includes(markup), false);
  r.bind();
  assert.deepEqual(r.messages, [{ type: 'ready' }, { type: 'shown' }]);
});

test('incomplete, out-of-sequence, unknown block or excessive frame never publishes partial content', () => {
  for (const bad of [
    JSON.stringify({ type: 'section', index: 2 }),
    JSON.stringify({ type: 'section', index: 1, current: false, date: '', title: ['Blocked'], blocks: [['iframe', 'https://example.invalid']] }),
    ' '.repeat(64 * 1024 + 1),
  ]) {
    const r = renderer();
    r.bind();
    r.accept({ type: 'document', title: [], lead: [], lang: 'en', count: 2 });
    r.accept({ type: 'section', index: 0, current: false, date: '', title: ['First'], blocks: [['p', ['First body']]] });
    assert.equal(r.dom.layout.hidden, true);
    assert.equal(all(r.dom.content, 'section').length, 0);
    r.raw(bad);
    assert.equal(r.dom.layout.hidden, true);
    assert.equal(r.port.closed, true);
    assert.deepEqual(r.messages, [{ type: 'ready' }, { type: 'failed' }]);
  }
});
