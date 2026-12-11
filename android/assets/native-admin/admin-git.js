(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, card, fields, field, row, hint, controls, button, heading, back, refresh, render, arr, time, num } = A;
  const selection = new Set();
  let message = '', status, offset = 0;
  function open(view = 'changes') { return render(() => git(view)); }
  async function git(view = 'changes') {
    heading('Git', refresh(() => open(view)));
    if (!A.available()) return;
    status = await api('GIT_STATUS');
    if (status.notRepo) {
      const c = card(page, t('Not a Git repository', '不是 Git 仓库'));
      hint(c, status.dir);
      controls(c, button(t('Initialize repository', '初始化仓库'), async () => { await post('GIT_INIT'); await open(); }));
      return;
    }
    hint(page, [status.root, status.branch, status.upstream ? '→ ' + status.upstream : '', '↑ ' + num(status.ahead), '↓ ' + num(status.behind)].filter(Boolean).join(' · '));
    const sync = async op => { await post(op); await open(view); };
    controls(page, button(t('Changes', '改动'), () => open(), view === 'changes'),
      button(t('Branches', '分支'), () => open('branches'), view === 'branches'),
      button(t('History', '历史'), () => { offset = 0; return open('history'); }, view === 'history'),
      button(t('Fetch', '抓取'), () => sync('GIT_FETCH')), button(t('Pull (fast-forward)', '拉取（快进）'), () => sync('GIT_PULL'), !status.upstream),
      button(t('Push', '推送'), () => sync('GIT_PUSH')));
    if (view === 'branches') return branches();
    if (view === 'history') return history();
    return changes();
  }
  function changes() {
    const files = arr(status.files), s = new Set(files.map(f => f.path));
    for (const f of selection) if (!s.has(f)) selection.delete(f);
    const c = card(page, t('Working tree and index', '工作区与暂存区'));
    hint(c, t('Tick files for the next commit. This does not change the Git index. The gateway stages only your selection when committing.',
      '勾选本次提交的文件不会修改暂存区。提交时网关只会暂存已勾选的路径。'));
    if (status.truncated || status.filtered) hint(c, t('Some paths are omitted because of the response limit or path restrictions.', '部分路径因上限或路径限制未显示。'));
    if (!files.length) A.empty(c);
    const count = el('p', 'hint');
    const checks = new Map();
    function update() { count.textContent = t(`${selection.size} selected (up to 200)`, `已选 ${selection.size} 项（最多 200 项）`); }
    c.append(count);
    controls(c, button(t('Clear selection', '清除勾选'), () => { selection.clear(); for (const check of checks.values()) check.checked = false; update(); }),
      button(t('Select first 200', '勾选前 200 项'), () => {
        selection.clear(); for (const [path, check] of checks) { check.checked = selection.size < 200; if (check.checked) selection.add(path); }
        update();
      }, files.length < 1));
    const commit = card(page, t('Commit selected paths', '提交所选路径'));
    const log = field(fields(commit), t('Commit message', '提交说明'), message, { multiline: true, max: 4096 });
    log.addEventListener('input', () => { message = log.value; });
    controls(commit, button(t('Commit', '提交'), async () => {
      await post('GIT_COMMIT', { message: log.value, files: [...selection] }); message = ''; selection.clear(); await open();
    }, !files.length), button(t('Set Git name and email', '设置 Git 姓名和邮箱'), identity),
    button(t('Ask for a commit message in chat', '在聊天中请助手草拟提交说明'), async () => {
      if (!selection.size) throw A.failure('invalid');
      const names = [...selection].join('\n');
      const header = t('Review the Git changes for these paths and suggest a short commit message. Do not stage, commit, or push.\n\n',
        '请查看以下路径的 Git 改动，给我拟一句简洁的提交说明。不要暂存、提交或推送。\n\n');
      const prefix = header + (status.root || '') + '\n\n';
      const enc = new TextEncoder();
      let clipped = names;
      while (enc.encode(prefix + clipped).length > 3900 && clipped.length) clipped = clipped.slice(0, -256);
      if (clipped !== names) clipped = clipped.replace(/\n?[^\n]*$/, '') + '\n…';
      await window.CCNativeAdmin.insertComposer(prefix + clipped);
      A.toast(t('Added to your draft. Nothing was sent.', '已添加到草稿，未发送。'));
    }, !A.config.composer || !files.length));
    for (const f of files) {
      const node = row(c, '', ''), ck = el('input'); ck.type = 'checkbox'; ck.checked = selection.has(f.path);
      const label = el('label', 'mono'); label.append(ck, document.createTextNode(f.orig ? `${f.orig} → ${f.path}` : f.path)); node.append(label);
      checks.set(f.path, ck);
      ck.addEventListener('change', () => {
        if (ck.checked && selection.size < 200) selection.add(f.path);
        else { selection.delete(f.path); ck.checked = false; }
        update();
      });
      hint(node, `${f.x || ' '} ${f.y || ' '} · ` + (f.staged ? t('Indexed', '已暂存') : t('Not indexed', '未暂存')) +
        (f.kind === 'conflict' ? ' · ' + t('Conflict', '冲突') : '') + (f.add == null ? '' : ` · +${f.add} −${f.del || 0}`));
      controls(node, button(t('Diff', '差异'), () => diff(f.path, '', open)),
        button(t('Discard edits', '撤销改动'), async () => { await post('GIT_DISCARD', { file: f.path }); await open(); }));
    }
    update();
  }
  function identity() {
    return render(() => {
      heading(t('Git identity', 'Git 署名'), back(open));
      const c = card(page), f = fields(c);
      hint(c, t('These values are stored in global Git configuration. Saving does not commit.', '这些值写入 Git 全局配置。保存不会提交。'));
      const name = field(f, t('Name', '姓名'), '', { max: 100 }), email = field(f, t('Email', '邮箱'), '', { type: 'email', max: 200 });
      controls(c, button(t('Save identity', '保存署名'), async () => { await post('GIT_IDENTITY', { name: name.value, email: email.value }); A.guard(null); await open(); }));
      A.guard(() => !!(name.value || email.value));
    });
  }
  async function branches() {
    const d = await api('GIT_BRANCHES');
    const newBranch = card(page, t('New branch', '新分支'));
    const name = field(fields(newBranch), t('Branch name', '分支名'), '', { max: 240 });
    controls(newBranch, button(t('Create and switch', '新建并切换'), async () => {
      await post('GIT_CREATE_BRANCH', { branch: name.value }); selection.clear(); message = ''; await open('branches');
    }));
    for (const [key, label] of [['local', t('Local branches', '本地分支')], ['remote', t('Remote-only branches', '仅远端分支')]]) {
      const c = card(page, label), branches = arr(d[key]);
      if (!branches.length) A.empty(c);
      for (const item of branches) {
        const current = item.current ? t('Current', '当前分支') : '';
        const detail = [current, item.upstream ? '→ ' + item.upstream : '', item.gone ? t('Upstream gone', '上游已删除') : ''].filter(Boolean).join(' · ');
        const r = row(c, item.name, detail);
        if (!item.current) controls(r, button(t('Switch', '切换'), async () => {
          await post('GIT_SWITCH', { branch: item.name }); selection.clear(); message = ''; await open('branches');
        }));
      }
    }
  }
  async function history() {
    const h = await api('GIT_LOG', { skip: offset });
    const c = card(page, t('Commit history', '提交历史'));
    if (!arr(h.commits).length) A.empty(c);
    for (const item of arr(h.commits)) {
      const r = row(c, item.subject || item.short, `${item.short || ''} · ${time(item.at)} · ${item.author || ''}`);
      if (item.refs) hint(r, item.refs);
      controls(r, button(t('Commit details', '提交详情'), () => show(item.hash)));
    }
    controls(c, button(t('Newer', '较新'), () => { offset = Math.max(0, offset - 40); return open('history'); }, offset === 0),
      button(t('Older', '较旧'), () => { offset += 40; return open('history'); }, !h.more));
  }
  function show(commit) {
    return render(async () => {
      heading(t('Commit details', '提交详情'), back(() => open('history')));
      const d = await api('GIT_SHOW', { commit });
      const c = card(page, d.hash); hint(c, [d.author, time(d.at)].join(' · ')); c.append(el('pre', '', d.message));
      for (const f of arr(d.files)) {
        const r = row(c, f.orig ? `${f.orig} → ${f.path}` : f.path, f.status);
        controls(r, button(t('Diff', '差异'), () => diff(f.path, commit, () => show(commit))));
      }
    });
  }
  function diff(path, commit, previous) {
    return render(async () => {
      heading(t('Git diff', 'Git 差异'), back(previous)); hint(page, path);
      const d = await api('GIT_DIFF', { file: path, commit });
      if (d.truncated) hint(page, t('Diff truncated at the preview limit.', '差异超过预览上限，已截断。'));
      if (!d.diff) { A.empty(page); return; }
      const pre = el('pre', 'diff'), lines = d.diff.split('\n'); let at = 0; page.append(pre);
      const more = button(t('Show 400 more lines', '再显示 400 行'), append); controls(page, more);
      function append() {
        for (const end = Math.min(at + 400, lines.length); at < end; ++at) {
          const line = lines[at];
          const css = line.startsWith('@@') ? 'hunk' : line.startsWith('+') ? 'add' : line.startsWith('-') ? 'del' : '';
          pre.append(el('span', css, line.length > 4000 ? line.slice(0, 4000) + '…' : line));
        }
        more.hidden = at >= lines.length;
      }
      append();
    });
  }
  A.register('GIT', () => git());
})();
