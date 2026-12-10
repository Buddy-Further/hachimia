(() => {
  'use strict';
  // Thin host: no chat bundle, cookies, fetch/XHR, URLs, dynamic HTML or Android interfaces.
  const page = document.getElementById('page'), nav = document.getElementById('sections');
  const notice = document.getElementById('notice');
  const tabs = new Map(), names = {
    PROJECTS: ['Projects', '项目'], SCHEDULE: ['Scheduled tasks', '定时任务'], EXTENSIONS: ['Extensions', '扩展'],
    GIT: ['Git', 'Git'], USAGE: ['Usage', '用量'], ACCOUNTS: ['Accounts', '账户'], ARCHIVES: ['Archives', '压缩包'],
    HELP: ['Help & logs', '帮助与日志']
  };
  const config = { section: '', workspace: false, composer: false };
  let port, opened = false, closed = false, requestId = 0, pending = null, dirty = null;
  let lang = 'en', noticeTimer;
  const t = (en, zh) => lang.startsWith('zh') ? zh : en;
  const tr = entry => t(...entry);
  const time = value => Number.isFinite(value) && value > 0 ? new Date(value).toLocaleString(lang) : '—';
  const num = value => Number(value || 0).toLocaleString(lang);
  const arr = value => Array.isArray(value) ? value : [];
  const err = {
    unavailable: ['Unavailable. Refresh or check the main gateway.', '无法使用。请刷新或检查主网关。'],
    invalid: ['Invalid or unsupported input. Check the fields and try again.', '输入无效或暂不支持。请检查字段后重试。'],
    uncertain: ['No confirmation from the gateway. Refresh and check what changed before retrying.', '未收到网关确认。请先刷新核对结果，不要直接重试。'],
    forbidden: ['The gateway denied this operation.', '网关拒绝了此操作。'],
    busy: ['Another operation is in progress.', '另一项操作正在进行。'],
    conflict: ['Conflict, changed state, or gateway safety check. Refresh before trying again.', '状态有变动、存在冲突或触发了网关安全检查，请刷新后再试。'],
    write_failed: ['The gateway could not save the change.', '网关未能保存这次更改。'],
    save_failed: ['The gateway could not save the change.', '网关未能保存这次更改。'],
    git_reload: ['The Git target or selection changed. Refresh the Git panel before trying again.', 'Git 仓库或已选路径发生变化，请刷新 Git 面板后再试。'],
    no_identity: ['Set your Git name and email first, then explicitly commit again.', '先设置 Git 姓名与邮箱，再手动提交。'],
    no_upstream: ['This branch has no tracked upstream.', '此分支没有关联上游。'],
    no_remote: ['This repository has no remote.', '此仓库没有远端。'],
    diverged: ['Local and remote branches have diverged. No merge was performed.', '本地和远端分支已分叉，没有执行合并。'],
    merge_partial: ['A merge is in progress; Git does not allow a partial commit.', '合并正在进行，Git 不允许部分提交。'],
    changed: ['The file changed or must be reopened. No overwrite was attempted.', '文件已改变或尚未打开，未覆盖。'],
    code_size: ['This file exceeds the 48 KiB editor limit.', '此文件超过 48 KiB 编辑上限。'],
    code_text: ['Only ordinary UTF-8 text is supported.', '只支持普通 UTF-8 文本。'],
    archive_reload: ['List or unlock this archive before extracting.', '请先浏览或解锁此压缩包。'],
    archive_password: ['Enter the archive password to extract it.', '请输入解压密码。'],
    'no such job': ['There is no active job in this panel.', '此面板没有进行中的任务。'],
    oauth_unavailable: ['No supported Google authorization page or pending code. Refresh status; the main app remains available for sign-in.', '没有受支持的 Google 授权页或待提交授权码。请刷新，也可在主应用中登录。'],
    key_unavailable: ['The provider is unavailable or uses a custom endpoint. Manage that key in the main app.', '接口不可用或使用自定义端点，请在主应用中管理该密钥。'],
    mcp_endpoint: ['Existing MCP credentials are never transferred to another endpoint. Add a new server or use the main app.', '已有 MCP 凭据不会转移到新的端点。请新建服务，或到主应用修改。'],
    archive_changed: ['The archive path is no longer valid in this workspace.', '压缩包路径已改变或不在此工作目录中。'],
    failed: ['The gateway could not complete this operation.', '网关未能完成此操作。']
  };

  function el(tag, css, value) {
    const e = document.createElement(tag);
    if (css) e.className = css;
    if (value != null) e.textContent = String(value);
    return e;
  }
  const controls = (parent, ...kids) => { const node = el('div', 'controls'); parent.append(node); node.append(...kids); return node; };
  const card = (parent, title) => { const node = el('section', 'card'); parent.append(node); if (title) node.append(el('h2', '', title)); return node; };
  const hint = (parent, text) => parent.append(el('p', 'hint', text));
  const fields = parent => { const node = el('div', 'fields'); parent.append(node); return node; };
  const row = (parent, text, detail) => {
    const node = el('div', 'row'); parent.append(node);
    if (text) node.append(el('strong', '', text));
    if (detail) node.append(el('span', 'hint', detail));
    return node;
  };
  const labeled = (parent, label, node) => { const e = el('label', 'field'); e.append(el('span', '', label), node); parent.append(e); return node; };
  function field(parent, label, value, opts = {}) {
    const e = el(opts.multiline ? 'textarea' : 'input', opts.code ? 'code' : '');
    if (!opts.multiline) e.type = opts.type || 'text';
    if (opts.max) e.maxLength = opts.max;
    if (opts.min != null) e.min = opts.min;
    if (opts.maxValue != null) e.max = opts.maxValue;
    if (opts.step != null) e.step = opts.step;
    if (opts.placeholder) e.placeholder = opts.placeholder;
    e.autocomplete = 'off'; e.spellcheck = false; e.setAttribute('autocapitalize', 'off'); e.value = value ?? '';
    return labeled(parent, label, e);
  }
  function select(parent, label, opts, value) {
    const e = el('select');
    for (const [v, text] of opts) { const o = el('option', '', text); o.value = v; e.append(o); }
    if (opts.some(([v]) => v === value)) e.value = value;
    return labeled(parent, label, e);
  }
  const heading = (text, ...actions) => { page.append(el('h1', '', text)); if (actions.length) controls(page, ...actions); };
  const empty = parent => hint(parent, t('Nothing here yet.', '暂无内容。'));
  const refresh = fn => button(t('Refresh', '刷新'), fn);
  const back = fn => button(t('Back', '返回'), fn);

  function showError(e) {
    const code = e.code || 'failed';
    if (code !== 'cancelled') toast(tr(Object.prototype.hasOwnProperty.call(err, code) ? err[code] : err.failed), true);
  }
  function button(label, action, off = false) {
    const b = el('button', '', label); b.type = 'button'; b.disabled = off;
    b.addEventListener('click', async event => {
      if (!event.isTrusted || pending || closed || b.disabled) return;
      b.disabled = true;
      try { await action(); } catch (e) { showError(e); }
      finally { b.disabled = off; }
    });
    return b;
  }
  function clearNotice() {
    clearTimeout(noticeTimer);
    notice.hidden = true; notice.textContent = ''; notice.classList.remove('error');
  }
  function toast(text, error = false) {
    clearTimeout(noticeTimer);
    notice.textContent = text; notice.classList.toggle('error', error); notice.hidden = false;
    if (!error) noticeTimer = setTimeout(() => { notice.hidden = true; }, 4300);
  }
  function busy(value) {
    page.setAttribute('aria-busy', String(value));
    // Prevent both stale navigation and editing a field during its in-flight confirmation/request.
    page.inert = value; nav.inert = value;
  }
  function failure(code) { return Object.assign(new Error(), { code }); }
  function call(type, message) {
    if (!port || !opened || closed) return Promise.reject(failure('unavailable'));
    if (pending) return Promise.reject(failure('busy'));
    return new Promise((resolve, reject) => {
      const id = ++requestId;
      pending = { id, resolve, reject };
      busy(true);
      try { port.postMessage(JSON.stringify({ type, id, ...message })); }
      catch (_) { pending = null; busy(false); reject(failure('unavailable')); }
    });
  }
  const api = (op, args = {}) => call('request', { op, args });
  async function post(op, args = {}, success = t('Done.', '已完成。')) {
    const data = await api(op, args);
    if (success) toast(success);
    return data;
  }
  window.CCNativeAdmin = Object.freeze({ insertComposer: text => call('composer', { text }) });

  function drawTabs() {
    nav.replaceChildren(); nav.setAttribute('aria-label', t('Tool sections', '工具分类'));
    for (const [id, name] of Object.entries(names)) {
      const b = button(tr(name), () => { if (id !== config.section) show(id, false); });
      b.setAttribute('aria-current', id === config.section ? 'page' : 'false'); nav.append(b);
    }
  }
  function render(fn, leave = false) {
    if (!leave && dirty && dirty()) {
      if (page.querySelector('.discard-prompt')) return;
      const box = el('section', 'card discard-prompt'); page.prepend(box);
      hint(box, t('Leave without saving your changes?', '放弃未保存的修改并离开？'));
      controls(box, button(t('Discard changes', '放弃修改'), () => render(fn, true)),
        button(t('Keep editing', '继续编辑'), () => box.remove()));
      box.scrollIntoView();
      return;
    }
    dirty = null; if (notice.classList.contains('error')) clearNotice(); page.replaceChildren(); window.scrollTo(0, 0);
    return Promise.resolve().then(fn).catch(showError);
  }
  function show(id, first) {
    if (!tabs.has(id)) return;
    return render(() => {
      if (config.section !== id) clearNotice();
      config.section = id;
      drawTabs();
      return tabs.get(id)();
    }, first);
  }
  let pendingTarget = null;
  function setTarget(section, path, line) {
    if (typeof section !== 'string' || !tabs.has(section) || typeof path !== 'string' || !path.trim()) return;
    pendingTarget = { section, path: path.trim(), line: Number.isFinite(Number(line)) ? Math.max(0, Math.trunc(Number(line))) : 0 };
  }
  function openTarget(section, path, line = 0) {
    if (!tabs.has(section)) return;
    setTarget(section, path, line);
    if (opened) show(section, false);
  }
  function consumeTarget(section) {
    if (!pendingTarget || pendingTarget.section !== section) return null;
    const hit = pendingTarget; pendingTarget = null;
    return hit;
  }
  window.CCAdminOpenTarget = openTarget;
  function receive(event) {
    let m;
    try { m = JSON.parse(event.data); } catch (_) { return; }
    if (!m || typeof m !== 'object') return;
    if (m.type === 'reply' && pending?.id === m.id) {
      const p = pending; pending = null; busy(false);
      if (m.ok === true) { if (notice.classList.contains('error')) clearNotice(); p.resolve(m.data || {}); }
      else p.reject(failure(m.error));
    } else if (m.type === 'theme') {
      for (const k of ['bg', 'fg', 'muted', 'surface', 'border', 'accent']) {
        if (typeof m[k] === 'string' && /^#[0-9a-f]{6}$/i.test(m[k])) document.documentElement.style.setProperty('--' + k, m[k]);
      }
      if (typeof m.lang === 'string' && /^[a-z0-9-]{2,12}$/i.test(m.lang)) lang = m.lang;
      document.documentElement.lang = lang;
      document.documentElement.dir = lang === 'ar' ? 'rtl' : 'ltr';
    } else if (m.type === 'init' && !opened && tabs.has(m.section)) {
      opened = true; config.workspace = m.workspace === true; config.composer = m.composer === true;
      if (m.target && typeof m.target === 'object') setTarget(m.section, m.target.path, m.target.line);
      busy(false); show(m.section, true);
    } else if (m.type === 'target' && opened && tabs.has(m.section)) {
      openTarget(m.section, m.path, m.line);
    }
  }
  function bind(event) {
    if (!event.isTrusted || port || event.data !== 'hachimia-tool' || event.ports.length !== 1) return;
    window.removeEventListener('message', bind);
    port = event.ports[0]; port.onmessage = receive;
    port.postMessage('{"type":"ready"}');
  }
  window.addEventListener('message', bind);
  window.addEventListener('pagehide', () => {
    closed = true; pending?.reject(failure('cancelled')); pending = null;
    clearTimeout(noticeTimer); port?.close(); port = null;
  }, { once: true });
  window.Admin = Object.freeze({ page, t, time, num, arr, config, api, post, toast, failure,
    el, controls, card, hint, fields, row, field, select, heading, empty, button, refresh, back, render,
    guard(fn) { dirty = fn; }, register(id, fn) { tabs.set(id, fn); }, consumeTarget,
    available() { if (config.workspace) return true; hint(page, t('Open a session with an active workspace to use this tool.', '打开一个有工作目录的会话后才能使用此工具。')); return false; }
  });
})();
