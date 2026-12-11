(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const controls = $('controls'), layout = $('layout'), query = $('query'), directory = $('directory');
  const content = $('content'), lead = $('lead'), empty = $('empty');
  const FRAME_LIMIT = 64 * 1024, WIRE_LIMIT = 1024 * 1024, SECTION_LIMIT = 128;
  const labels = { search: 'Search', navigation: 'Contents', empty: 'No matches', installed: 'Installed' };
  let port, phase = 'boot', expected = 0, size = 0, badge, sections = [], visible = [];
  let bodyFragment, directoryFragment, active, pinned, scrollFrame, leadText;
  const el = (tag, text) => {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    return node;
  };
  const check = value => { if (!value) throw new Error('Invalid reference data'); };
  const send = type => port?.postMessage(JSON.stringify({ type }));

  // The input is a closed text tree. No markup parsing, style attributes from documents,
  // links, images or other DOM elements that can resolve a destination.
  function inline(parent, nodes, depth = 0) {
    check(Array.isArray(nodes) && depth < 4);
    for (const node of nodes) {
      if (typeof node === 'string') parent.append(document.createTextNode(node));
      else {
        check(Array.isArray(node) && node.length === 2);
        if (node[0] === 'code' && typeof node[1] === 'string') parent.append(el('code', node[1]));
        else if (node[0] === 'strong') parent.append(inline(el('strong'), node[1], depth + 1));
        else check(false);
      }
    }
    return parent;
  }

  function blocks(parent, values, depth = 0) {
    check(Array.isArray(values) && depth <= 7);
    for (const block of values) {
      check(Array.isArray(block));
      switch (block[0]) {
        case 'p':
          parent.append(inline(el('p'), block[1]));
          break;
        case 'heading': {
          const level = block[1];
          check(Number.isInteger(level) && level >= 1 && level <= 6);
          const headings = ['h3', 'h3', 'h4', 'h5', 'h6', 'h6'];
          parent.append(inline(el(headings[level - 1]), block[2]));
          break;
        }
        case 'pre': {
          check(typeof block[1] === 'string');
          const pre = el('pre');
          pre.tabIndex = 0;
          pre.append(el('code', block[1]));
          parent.append(pre);
          break;
        }
        case 'list': {
          const [, ordered, start, items] = block;
          check(typeof ordered === 'boolean' && Number.isInteger(start) && start >= 0 && Array.isArray(items));
          const list = el(ordered ? 'ol' : 'ul');
          if (ordered) list.start = start;
          for (const item of items) list.append(blocks(el('li'), item, depth + 1));
          parent.append(list);
          break;
        }
        case 'table':
          parent.append(table(block[1], block[2]));
          break;
        case 'issue': {
          const [, status, scope, title, body] = block;
          check(typeof status === 'string' && typeof scope === 'string');
          const issue = el('details'), summary = el('summary'), meta = el('span', `${status} · ${scope}`);
          issue.className = 'issue';
          meta.className = 'issue-meta';
          summary.append(inline(el('strong'), title), meta);
          issue.append(summary, inline(el('p'), body));
          parent.append(issue);
          break;
        }
        default: check(false);
      }
    }
    return parent;
  }

  function table(head, rows) {
    check(Array.isArray(head) && head.length > 0 && head.length <= 24 && Array.isArray(rows));
    const wrap = el('div'), table = el('table'), thead = el('thead'), tbody = el('tbody');
    const top = el('tr');
    for (const cell of head) {
      const th = inline(el('th'), cell);
      th.scope = 'col';
      top.append(th);
    }
    thead.append(top);
    for (const row of rows) {
      check(Array.isArray(row) && row.length === head.length);
      const tr = el('tr');
      for (const cell of row) tr.append(inline(el('td'), cell));
      tbody.append(tr);
    }
    wrap.className = 'table-scroll';
    wrap.tabIndex = 0;
    table.append(thead, tbody);
    wrap.append(table);
    return wrap;
  }

  const normalize = text => text.normalize('NFKC').toLowerCase().replace(/\s+/g, ' ').trim();
  const textOf = node => Array.from(node.childNodes, child => child.textContent).join('\n');

  function begin(message) {
    check(phase === 'boot' && (message.lang === 'zh' || message.lang === 'en')
      && Number.isInteger(message.count) && message.count > 0 && message.count <= SECTION_LIMIT);
    phase = 'reading';
    expected = message.count;
    content.lang = directory.lang = message.lang;
    content.dir = 'ltr'; // The corpus is only English and Simplified Chinese, independently of the UI language.
    const title = inline(el('h1'), message.title);
    if (title.textContent) lead.append(title);
    blocks(lead, message.lead);
    leadText = normalize(textOf(lead));
    bodyFragment = document.createDocumentFragment();
    directoryFragment = document.createDocumentFragment();
  }

  function section(message) {
    check(phase === 'reading' && message.index === sections.length && sections.length < expected);
    check(typeof message.current === 'boolean' && typeof message.date === 'string'
      && (!message.date || /^\d{4}-\d{2}-\d{2}$/.test(message.date)));
    const node = el('section'), header = el('header'), heading = inline(el('h2'), message.title);
    check(heading.textContent.trim());
    node.className = 'doc-section';
    heading.tabIndex = -1;
    header.append(heading);
    if (message.current) {
      check(!badge);
      badge = el('span', labels.installed);
      badge.className = 'badge';
      header.append(badge);
    }
    if (message.date) {
      const time = el('time', message.date);
      time.dateTime = message.date;
      header.append(time);
    }
    const body = blocks(el('div'), message.blocks);
    node.append(header, body);
    const button = el('button', heading.textContent);
    button.type = 'button';
    const item = { node, button, text: normalize(`${heading.textContent}\n${message.date}\n${textOf(body)}`) };
    button.addEventListener('click', () => goTo(item, heading));
    sections.push(item);
    bodyFragment.append(node);
    directoryFragment.append(button);
    if (sections.length !== expected) return;
    content.append(bodyFragment);
    directory.append(directoryFragment);
    bodyFragment = directoryFragment = null;
    phase = 'shown';
    controls.hidden = layout.hidden = false;
    filter();
    send('shown');
  }

  function filter() {
    if (phase !== 'shown') return;
    const text = normalize(query.value.slice(0, 160));
    visible = [];
    for (const item of sections) {
      const match = !text || item.text.includes(text);
      item.node.hidden = item.button.hidden = !match;
      if (match) visible.push(item);
    }
    lead.hidden = !leadText || !leadText.includes(text);
    empty.hidden = !!visible.length || !lead.hidden;
    directory.hidden = !visible.length;
    layout.classList.toggle('no-directory', directory.hidden);
    content.scrollTop = 0;
    directory.scrollLeft = directory.scrollTop = 0;
    pinned = null;
    mark(null);
    syncScroll();
  }

  function mark(item) {
    if (active === item) return;
    active?.button.removeAttribute('aria-current');
    active = item;
    if (!item) return;
    item.button.setAttribute('aria-current', 'location');
    // Move only the directory, not the reading pane or its keyboard focus.
    const b = item.button.getBoundingClientRect(), d = directory.getBoundingClientRect();
    const delta = (start, end, a, z) => start < a ? start - a : end > z ? end - z : 0;
    directory.scrollBy(delta(b.left, b.right, d.left, d.right), delta(b.top, b.bottom, d.top, d.bottom));
  }

  function goTo(item, heading) {
    if (phase !== 'shown' || item.node.hidden) return;
    pinned = item;
    const offset = item.node.getBoundingClientRect().top - content.getBoundingClientRect().top;
    content.scrollTop += offset - 8;
    heading.focus({ preventScroll: true });
    mark(item);
  }

  function syncScroll() {
    if (phase !== 'shown' || !visible.length) return;
    if (pinned) { mark(pinned); return; }
    let item = visible[0];
    if (content.scrollTop > 0 && content.scrollTop + content.clientHeight >= content.scrollHeight - 3) {
      mark(visible[visible.length - 1]);
      return;
    }
    const line = content.getBoundingClientRect().top + 24;
    for (const next of visible) {
      if (next.node.getBoundingClientRect().top > line) break;
      item = next;
    }
    mark(item);
  }

  function onScroll() {
    if (scrollFrame !== undefined) return;
    scrollFrame = requestAnimationFrame(() => { scrollFrame = undefined; syncScroll(); });
  }
  function unpin() { pinned = null; onScroll(); }
  content.addEventListener('scroll', onScroll, { passive: true });
  content.addEventListener('pointerdown', unpin, { passive: true });
  content.addEventListener('wheel', unpin, { passive: true });
  content.addEventListener('keydown', unpin);
  query.addEventListener('input', filter);
  window.addEventListener('resize', onScroll);

  function theme(message) {
    const root = document.documentElement;
    for (const name of ['bg', 'fg', 'surface', 'border', 'muted', 'accent']) {
      const color = message[name];
      if (typeof color === 'string' && /^#[0-9a-f]{6}$/i.test(color)) root.style.setProperty('--' + name, color);
    }
    root.style.colorScheme = message.dark === true ? 'dark' : 'light';
    if (typeof message.fontScale === 'number' && message.fontScale >= .75 && message.fontScale <= 1.5) {
      root.style.fontSize = `${message.fontScale * 100}%`;
    }
    if (typeof message.lang === 'string' && /^[a-z]{2,3}(?:-[A-Za-z]{2,8})?$/.test(message.lang)) {
      root.lang = message.lang;
      root.dir = message.lang === 'ar' ? 'rtl' : 'ltr';
      query.lang = message.lang;
    }
    for (const name of Object.keys(labels)) {
      const value = message[name];
      if (typeof value === 'string' && value && value.length <= 160) labels[name] = value;
    }
    query.placeholder = labels.search;
    query.setAttribute('aria-label', labels.search);
    directory.setAttribute('aria-label', labels.navigation);
    empty.textContent = labels.empty;
    if (badge) badge.textContent = labels.installed;
  }

  function receive(event) {
    if (phase === 'closed') return;
    try {
      check(typeof event.data === 'string' && event.data.length <= FRAME_LIMIT);
      const message = JSON.parse(event.data);
      check(message && typeof message === 'object');
      if (message.type === 'theme') { theme(message); return; }
      if (message.type !== 'document' && message.type !== 'section') return;
      size += event.data.length;
      check(size <= WIRE_LIMIT);
      if (message.type === 'document') begin(message);
      else section(message);
    } catch { fail(); }
  }

  function close() {
    if (phase === 'closed') return;
    phase = 'closed';
    window.removeEventListener('message', bind);
    controls.hidden = layout.hidden = true;
    if (port) { port.onmessage = port.onmessageerror = null; port.close(); port = undefined; }
    if (scrollFrame !== undefined) cancelAnimationFrame(scrollFrame);
    window.removeEventListener('resize', onScroll);
    window.removeEventListener('pagehide', close);
    directory.replaceChildren();
    lead.replaceChildren();
    content.replaceChildren(lead, empty);
    query.value = '';
    bodyFragment = directoryFragment = null;
    sections = visible = [];
    active = pinned = badge = null;
  }
  function fail() { try { send('failed'); } finally { close(); } }
  function bind(event) {
    if (!event.isTrusted || phase !== 'boot' || port || event.data !== 'hachimia-tool' || event.ports.length !== 1) return;
    window.removeEventListener('message', bind);
    port = event.ports[0];
    port.onmessage = receive;
    port.onmessageerror = fail;
    send('ready');
  }
  window.addEventListener('message', bind);
  window.addEventListener('pagehide', close, { once: true });
})();
