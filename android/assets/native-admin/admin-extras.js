(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, card, fields, field, row, hint, controls, button, heading, refresh, render, arr, num, time } = A;
  function accountsReload() { return render(accounts); }
  async function accounts() {
    heading(t('Accounts & keys', '账户与密钥'), refresh(accountsReload));
    const login = card(page, 'Google Antigravity'), status = await api('LOGIN_STATUS');
    hint(login, status.loggedIn || status.alreadyLoggedIn ? t('Signed in', '已登录') : t('Not signed in', '未登录'));
    if (status.plan) hint(login, status.plan);
    if (status.codeSent) hint(login, t('Code submitted. Use Refresh to check whether sign-in completed.', '已提交授权码，点刷新查看是否登录成功。'));
    else if (status.pending && !status.ownsLogin) hint(login, t('Another sign-in is in progress. Finish it where you started, or explicitly replace it here.', '已有登录正在进行。请在发起处完成，或在这里明确重新开始。'));
    else if (status.pending || status.waitingCode) hint(login, t('Sign-in in progress. Refresh if the authorization page is not ready yet.', '正在登录。授权页尚未就绪时请刷新。'));
    else hint(login, t('Sign-in opens in your browser. The one-time code is entered in Android, not here.', '授权会在浏览器中打开。一次性授权码只在原生对话框中输入。'));
    const start = async method => { await post('LOGIN_START', { method }, null); await accountsReload(); };
    controls(login,
      button(t('Sign in with a personal account', '登录个人账户'), () => start('personal'), !!status.ownsLogin),
      button(t('Sign in with a work account', '登录企业账户'), () => start('enterprise'), !!status.ownsLogin),
      button(t('Open authorization page', '打开授权页'), () => post('LOGIN_OPEN', {}, null), !status.canOpen),
      button(t('Enter one-time code', '输入一次性授权码'), async () => { await post('LOGIN_CODE'); await accountsReload(); }, !status.waitingCode),
      button(t('Cancel sign-in', '取消登录'), async () => { await post('LOGIN_CANCEL'); await accountsReload(); }, !status.ownsLogin),
      button(t('Sign out', '退出登录'), async () => { await post('LOGIN_LOGOUT'); await accountsReload(); }, !status.loggedIn));
    const keys = card(page, t('API keys', 'API 密钥')), p = await api('PROVIDERS');
    if (!arr(p.providers).some(x => !x.login)) A.empty(keys);
    for (const x of arr(p.providers).filter(x => !x.login)) {
      const node = row(keys, t(x.labelEn || x.label || x.id, x.label || x.id), x.hasKey ? t('Key configured', '已配置密钥') : t('No key', '未配置密钥'));
      if (x.custom) hint(node, t('Manage keys for custom endpoints in the main app.', '请在主应用管理自定义端点的密钥。'));
      controls(node, button(x.hasKey ? t('Replace key', '更换密钥') : t('Set key', '设置密钥'), async () => {
        await post('KEY_SET', { id: x.id }); await accountsReload();
      }, !!x.custom || !!x.plainHttp), button(t('Clear key', '清除密钥'), async () => {
        await post('KEY_CLEAR', { id: x.id }); await accountsReload();
      }, !x.hasKey));
    }
  }

  let archiveFile = '', archivePath = '', directory = '', dest = '', currentJob;
  function archiveHome() { return render(archives); }
  async function archives() {
    heading(t('Archive explorer', '压缩包浏览'), refresh(archiveHome));
    if (!A.available()) return;
    const tgt = A.consumeTarget('ARCHIVES');
    if (tgt && tgt.path) { archiveFile = tgt.path; directory = ''; }
    const c = card(page, t('Open from this workspace', '从当前工作目录打开'));
    const file = field(fields(c), t('Relative archive path', '压缩包相对路径'), archiveFile, { max: 1024, placeholder: 'build/output.zip' });
    const toolInfo = await api('ARCHIVE_INFO');
    if (!toolInfo.have) hint(c, t('7-Zip is not installed in the main gateway. Some archives cannot be opened.', '主网关未安装 7-Zip，部分压缩包无法打开。'));
    const browse = el('div'), progress = el('div');
    const showJob = data => {
      currentJob = data;
      progress.replaceChildren();
      if (!data) return;
      const j = card(progress, t('Extraction status', '解压状态'));
      const state = { running: t('Running', '解压中'), done: t('Completed', '已完成'), cancelled: t('Cancelled', '已取消'), error: t('Failed', '失败') };
      row(j, Object.hasOwn(state, data.state) ? state[data.state] : '—', `${num(data.pct)}%`);
      if (data.wrongPassword) hint(j, t('Wrong password. Retry extraction and enter it again.', '密码不正确。请重新解压并输入密码。'));
      if (data.state === 'running') controls(j, button(t('Refresh progress', '刷新进度'), async () => showJob(await api('ARCHIVE_JOB'))),
        button(t('Cancel extraction', '取消解压'), async () => { await post('ARCHIVE_CANCEL'); showJob(await api('ARCHIVE_JOB')); }));
    };
    if (currentJob) showJob(currentJob);
    async function list(path, dir, unlock = false) {
      const data = await api(unlock ? 'ARCHIVE_UNLOCK' : 'ARCHIVE_LIST', { file: path, dir });
      archivePath = path; archiveFile = path; directory = dir;
      browse.replaceChildren();
      const k = card(browse, path + (dir ? ' / ' + dir : ''));
      if (dir) controls(k, button(t('Parent folder', '上级目录'), () => list(path, dir.split('/').slice(0, -1).join('/'), unlock)));
      if (data.needPassword || data.wrongPassword) {
        hint(k, data.wrongPassword ? t('Wrong password.', '密码不正确。') : t('Password required to list this archive.', '浏览此压缩包需要密码。'));
        controls(k, button(t('Enter password', '输入密码'), () => list(path, dir, true)));
        return;
      }
      if (!arr(data.entries).length) A.empty(k);
      if (data.truncated || data.count > arr(data.entries).length) hint(k, t('Only the first 500 entries are displayed.', '最多显示前 500 个条目。'));
      for (const x of arr(data.entries)) {
        const node = row(k, x.name, x.link ? t('Link', '链接') : x.dir ? t('Folder', '目录') : num(x.size) + ' B');
        if (x.dir && !x.link) controls(node, button(t('Browse', '浏览'), () => list(path, (dir ? dir + '/' : '') + x.name, unlock)));
      }
      const out = card(browse, t('Extract archive', '解压压缩包'));
      const output = field(fields(out), t('Destination folder relative to this workspace', '目标目录（相对于当前工作目录）'), dest, { max: 1024, placeholder: 'unpacked' });
      hint(out, t('The gateway writes the extracted files. Closing this panel stops waiting, but a job already accepted may continue.',
        '文件由网关解压。关闭面板会停止等待，但网关已接受的任务可能继续运行。'));
      controls(out, button(t('Extract all', '全部解压'), async () => {
        const result = await post('ARCHIVE_EXTRACT', { file: path, dest: output.value }, null);
        dest = output.value; showJob(result);
      }));
    }
    controls(c, button(t('List archive', '浏览压缩包'), () => list(file.value, file.value === archivePath ? directory : '')));
    page.append(browse, progress);
    if (tgt && tgt.path) await list(tgt.path, '');
  }

  let codePath = '';
  function codeReload() { return render(code); }
  function code() {
    heading(t('Workspace code editor', '工作目录代码编辑器'));
    if (!A.available()) return;
    const tgt = A.consumeTarget('CODE');
    if (tgt && tgt.path) { codePath = tgt.path; return codeOpen(tgt.path, tgt.line || 0); }
    const c = card(page, t('Open a text file', '打开文本文件'));
    const path = field(fields(c), t('Relative path', '相对路径'), codePath, { max: 1024, placeholder: 'src/example.js' });
    controls(c, button(t('Open for editing', '打开编辑'), () => codeOpen(path.value)));
    hint(c, t('Only small, regular UTF-8 files in the pinned workspace are supported. Hidden and credential paths are blocked. No force overwrite.',
      '只支持当前工作目录中的小型普通 UTF-8 文件；隐藏路径和凭据路径不可用，不提供强制覆盖。'));
  }
  function scrollCodeToLine(edit, text, line) {
    if (!(line > 0)) return;
    const lines = text.split('\n');
    const targetIdx = Math.min(Math.max(1, Math.trunc(line)), Math.max(1, lines.length)) - 1;
    let offset = 0;
    for (let i = 0; i < targetIdx; i++) offset += lines[i].length + 1;
    requestAnimationFrame(() => {
      const cs = getComputedStyle(edit);
      const lh = parseFloat(cs.lineHeight) || (parseFloat(cs.fontSize) * 1.45) || 20;
      try { edit.focus({ preventScroll: true }); } catch (_) {}
      try { edit.setSelectionRange(offset, offset); } catch (_) {}
      edit.scrollTop = Math.max(0, Math.round((targetIdx - 2) * lh));
    });
  }
  function codeOpen(file, targetLine = 0) {
    return render(async () => {
      heading(t('Workspace code editor', '工作目录代码编辑器'), A.back(codeReload), refresh(() => codeOpen(file, targetLine)));
      const result = await api('CODE_OPEN', { file });
      codePath = file;
      const c = card(page, file), originalText = result.text || '';
      const edit = field(fields(c), t('File contents', '文件内容'), originalText, { multiline: true, code: true, max: 49152 });
      scrollCodeToLine(edit, edit.value, targetLine);
      let saved = edit.value;
      // HTML textareas normalize line endings. Preserve CRLF-only files; mixed endings are read-only.
      const crlf = originalText.includes('\r\n'), mixed = crlf ? /[\r\n]/.test(originalText.replaceAll('\r\n', '')) : originalText.includes('\r');
      if (mixed) { edit.readOnly = true; hint(c, t('Mixed or unsupported line endings. This preview is read-only.', '混合或不支持的换行符，此处仅供预览。')); }
      controls(c, button(t('Save', '保存'), async () => {
        if (saved === edit.value) return;
        const text = crlf ? edit.value.replaceAll('\n', '\r\n') : edit.value;
        await post('CODE_SAVE', { file, text }); saved = edit.value;
      }, mixed));
      A.guard(() => !edit.readOnly && saved !== edit.value);
    });
  }

  function helpReload() { return render(help); }
  async function help() {
    heading(t('Help & diagnostics', '帮助与诊断'), refresh(helpReload));
    const c = card(page, t('Using this panel', '使用工具管理'));
    hint(c, t('Choose a section above and close the panel when finished. Management actions use the main gateway and have a separate Android confirmation.',
      '在上方选择功能，用完后关掉面板。管理操作走主网关，会另外弹出安卓原生确认。'));
    hint(c, t('Use Git to inspect changes and append a commit-message request to your draft. The panel never sends a chat message.',
      '在 Git 中查看改动，也可以把草拟提交说明的请求追加到聊天草稿。工具页面不会发送聊天消息。'));
    const d = card(page, t('Diagnostics', '诊断'));
    controls(d, button(t('Bundle and share diagnostics', '打包与分享诊断'), () => post('SHARE_LOGS', {}, null)));
    hint(d, t('The main app opens its own share chooser. No logs are loaded into this tool page.', '主应用将打开自己的分享面板，工具页面不会载入日志。'));
    const data = await api('DIAGNOSTICS');
    if (!data.supported) { hint(d, t('Self-check is unavailable on this gateway.', '当前网关不支持自检。')); return; }
    row(d, t('Last self-check', '上次自检'), time(data.at));
    row(d, t('Passed / failed', '通过 / 失败'), `${num(data.pass)} / ${num(data.failCount)}`);
    if (data.stale) hint(d, t('The results predate the current configuration.', '结果来自之前的配置。'));
    if (data.running) hint(d, t('Self-check is running; refresh to see the result.', '自检正在运行，完成后可刷新查看。'));
    controls(d, button(t('Run self-check', '运行自检'), async () => { await post('DIAGNOSTICS_RUN'); await helpReload(); }, !!data.running));
  }
  A.register('ACCOUNTS', accounts);
  A.register('ARCHIVES', archives);
  A.register('CODE', code);
  A.register('HELP', help);
})();
