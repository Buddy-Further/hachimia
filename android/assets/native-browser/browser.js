(() => {
  'use strict';
  const host = document.getElementById('content');
  const tags = new Set('a abbr address article aside audio b bdi bdo blockquote br caption cite code col colgroup dd del details dfn div dl dt em fieldset figcaption figure footer h1 h2 h3 h4 h5 h6 header hgroup hr i img ins kbd label legend li main mark menu meter nav ol p picture pre progress q rp rt ruby s samp section small source span strong sub summary sup table tbody td tfoot th thead time tr u ul var video wbr'.split(' '));
  const omit = new Set('base embed frame frameset iframe math meta noscript object script svg template'.split(' '));
  const plain = new Set('id class title lang dir role alt width height loading decoding controls muted loop playsinline open scope colspan rowspan headers datetime start reversed value max for name data-address'.split(' '));
  let port, rendered = false, armed = false;
  const send = (type, fields = {}) => port?.postMessage(JSON.stringify({ type, ...fields }));
  const bounded = (x, max) => typeof x === 'string' ? x.slice(0, max) : '';

  const links = new WeakMap();
  function mount(items) {
    let budget = 50000;
    function children(nodes, parent, depth = 0) {
      if (depth > 96) throw new Error('Nesting limit');
      for (const node of nodes) {
        if (--budget < 0) throw new Error('Page element limit');
        if (node.nodeType === 3) { parent.append(document.createTextNode(node.data)); continue; }
        if (node.nodeType !== 1 || node.namespaceURI !== 'http://www.w3.org/1999/xhtml') continue;
        const tag = node.localName;
        if (omit.has(tag)) continue;
        if (tag === 'style') {
          const style = document.createElement('style'); style.textContent = node.textContent; parent.append(style); continue;
        }
        if (tag === 'link') {
          const url = node.getAttribute('href');
          if (node.getAttribute('rel') === 'stylesheet' && virtual(url)) {
            const style = document.createElement('link'); style.rel = 'stylesheet'; style.href = url;
            parent.append(style);
          }
          continue;
        }
        if (!tags.has(tag)) { children(node.childNodes, parent, depth + 1); continue; }
        const el = document.createElement(tag);
        for (const { name, value } of node.attributes) {
          if ((plain.has(name) || name.startsWith('aria-')) && value.length <= 1024) el.setAttribute(name, value);
          else if (name === 'style' && value.length <= 65536) el.setAttribute(name, value);
          else if ((name === 'src' || name === 'poster') && (tag === 'img' || tag === 'audio' || tag === 'video' || tag === 'source') && virtual(value)) el.setAttribute(name, value);
        }
        const raw = node.getAttribute('data-hachimia-link');
        if (tag === 'a' && raw && raw.length <= 4096) {
          links.set(el, raw);
          el.setAttribute('role', 'link'); el.tabIndex = 0;
        }
        if (tag === 'img') { el.loading = 'lazy'; el.decoding = 'async'; }
        if (tag === 'video' || tag === 'audio') { el.controls = true; el.preload = 'none'; }
        parent.append(el); children(node.childNodes, el, depth + 1);
      }
    }
    const fragment = document.createDocumentFragment();
    children(items, fragment); host.replaceChildren(fragment);
  }

  const virtual = url => typeof url === 'string' && (/^\/api\/resource\/[A-Za-z0-9_-]{1,11000}$/.test(url)
    || /^data:image\/(?:png|jpe?g|gif|webp|avif|bmp);base64,[A-Za-z0-9+/]+={0,2}$/i.test(url));
  function follow(event) {
    if (armed || event.defaultPrevented || (event.type === 'keydown' && event.key !== 'Enter')) return;
    const url = links.get(event.target.closest('a'));
    if (!url) return;
    event.preventDefault();
    if (url.startsWith('#')) {
      let id = url.slice(1);
      try { id = decodeURIComponent(id); } catch { /* Literal anchors remain valid. */ }
      document.getElementById(id)?.scrollIntoView();
    } else send('navigate', { target: url });
  }
  host.addEventListener('click', follow); host.addEventListener('keydown', follow);

  // Only the trusted picker runs. Document insertions contain no scripts or event handlers.
  document.addEventListener('click', () => {
    if (!armed || !window.__ccPicked) return;
    const result = window.__ccPicked; window.__ccPicked = null; armed = false;
    send('picked', { selector: bounded(result.sel, 360), text: bounded(result.text, 160), html: bounded(result.html, 800) });
  }, true);
  document.addEventListener('keydown', event => {
    if (armed && event.key === 'Escape') { armed = false; send('pickoff'); }
  }, true);

  async function receive(event) {
    let data;
    try { data = JSON.parse(event.data); } catch { return; }
    if (data.type === 'open' && !rendered) {
      rendered = true;
      try {
        const response = await fetch('/api/page', { credentials: 'omit', redirect: 'error' });
        if (!response.ok) throw new Error('Page unavailable');
        const template = document.createElement('template');
        template.innerHTML = await response.text();
        mount(template.content.childNodes); send('shown');
      } catch (error) { send('failed'); }
    } else if (data.type === 'pick') {
      if (!window.__ccPick) { send('pickoff'); return; }
      window.__ccPicked = null;
      armed = !!data.on;
      window.postMessage({ cc: armed ? 'pick' : 'pickoff' }, location.origin);
    } else if (data.type === 'theme') {
      for (const p of ['bg', 'fg']) if (/^#[0-9a-f]{6}$/.test(data[p])) document.documentElement.style.setProperty('--' + p, data[p]);
    }
  }
  window.addEventListener('message', event => {
    if (port || event.data !== 'hachimia-tool' || event.ports.length !== 1) return;
    port = event.ports[0]; port.onmessage = receive; send('ready');
  });
})();
