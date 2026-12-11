(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, card, fields, select, row, hint, controls, button, heading, refresh, render, arr, num } = A;
  const dimensions = () => [['messages', t('Messages', '消息')], ['turns', t('Turns', '回复轮次')], ['tools', t('Tool calls', '工具调用')],
    ['input', t('Input tokens', '输入 token')], ['output', t('Output tokens', '输出 token')], ['cache', t('Cached input', '缓存输入')]];
  let month;
  function reload() { return render(usage); }
  function currentMonth() {
    const now = new Date(); return now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0');
  }
  function fmtReset(sec) {
    if (!sec) return '';
    const d = new Date(sec * 1000), now = new Date();
    const hm = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    return d.toDateString() === now.toDateString() ? hm : d.toLocaleDateString([], { month: 'numeric', day: 'numeric' }) + ' ' + hm;
  }
  function paintQuotaCard(box, st) {
    box.replaceChildren();
    const l = st && st.loggedIn ? st.limits : null;
    if (!l) {
      hint(box, t('No cached subscription quota yet. Tap Refresh quota to query now.', '尚未拉取到订阅额度，点「刷新额度」可立即查询。'));
      return;
    }
    const groups = arr(l.groups);
    const items = [];
    if (groups.length) {
      const multi = groups.length > 1;
      for (const g of groups) {
        const pre = multi ? (g.shortName || g.name || g.key || '') + ' · ' : '';
        if (g.fiveHour) items.push([pre + t('5h', '5 小时'), g.fiveHour]);
        if (g.sevenDay) items.push([pre + t('Weekly', '每周'), g.sevenDay]);
      }
    } else {
      if (l.fiveHour) items.push([t('5h', '5 小时'), l.fiveHour]);
      if (l.sevenDay) items.push([t('Weekly', '每周'), l.sevenDay]);
    }
    for (const [label, w] of items) {
      const pct = Math.round(Math.max(0, Number(w.used) || 0));
      const rst = fmtReset(w.resetsAt);
      const val = t('{n}% used', '已用 {n}%').replace('{n}', String(pct)) + (rst ? ' · ' + t('resets {t}', '{t} 重置').replace('{t}', rst) : '');
      row(box, label, val);
    }
    if (Number.isFinite(Number(l.credits))) row(box, t('AI Credits remaining', 'AI Credits 剩余'), num(Number(l.credits)));
    if (l.stale) hint(box, t('Subscription quota sync failed; showing cached data.', '订阅额度同步失败，当前显示旧缓存。'));
    if (l.at) {
      const ago = Math.max(0, Math.round((Date.now() - Number(l.at)) / 60000));
      hint(box, ago < 1 ? t('Quota just updated.', '额度刚刚更新。') : t('Quota updated {n} min ago.', '额度更新于 {n} 分钟前。').replace('{n}', String(ago)));
    }
  }
  async function usage() {
    heading(t('Usage statistics', '使用统计'), refresh(reload));
    // admin-host.js 的 call() 为单飞通道，须串行读取
    const data = await api('USAGE');
    const loginStatus = await api('LOGIN_STATUS').catch(() => null);
    const days = arr(data.days);
    if (loginStatus && loginStatus.loggedIn) {
      const qc = card(page, t('Subscription quota', '订阅额度'));
      const qBody = el('div'); qc.append(qBody);
      paintQuotaCard(qBody, loginStatus);
      const qBtn = button(t('Refresh quota', '刷新额度'), async () => {
        qBtn.textContent = t('Refreshing…', '刷新中…');
        try {
          const fresh = await api('LOGIN_QUOTA_REFRESH');
          if (qBody.isConnected) paintQuotaCard(qBody, fresh);
        } finally {
          if (qBtn.isConnected) qBtn.textContent = t('Refresh quota', '刷新额度');
        }
      });
      controls(qc, qBtn);
    }
    const c = card(page, t('Recording', '统计记录'));
    hint(c, data.off ? t('Usage recording is paused.', '使用统计已暂停。') : t('Usage recording is on.', '正在记录使用统计。'));
    if (data.importing) hint(c, t('Importing historical usage…', '正在补算历史使用统计…'));
    if (data.truncated) hint(c, t('This panel shows up to the last three years.', '此面板最多显示最近三年的记录。'));
    controls(c, button(data.off ? t('Resume recording', '恢复记录') : t('Pause recording', '暂停记录'), async () => {
      await post('USAGE_SET', { off: !data.off }); await reload();
    }), button(t('Import from history', '从历史记录补算'), async () => { await post('USAGE_IMPORT'); await reload(); }, data.importing),
    button(t('Clear statistics', '清除统计'), async () => { await post('USAGE_CLEAR'); await reload(); }));
    const body = card(page, t('Monthly report', '月报'));
    const choices = [...new Set([currentMonth(), ...days.map(d => d.date.slice(0, 7))])].sort().reverse();
    if (!choices.includes(month)) month = choices[0];
    const menu = select(fields(body), t('Month', '月份'), choices.map(m => [m, m]), month);
    const report = el('div'); body.append(report);
    const paint = () => {
      month = menu.value;
      report.replaceChildren();
      const rows = days.filter(d => d.date.startsWith(month + '-'));
      if (!rows.length) A.empty(report);
      const dims = dimensions(), totals = Object.fromEntries(dims.map(([key]) => [key, rows.reduce((n, x) => n + (x[key] || 0), 0)]));
      for (const [key, label] of dims) row(report, label, num(totals[key]));
      const canvas = el('canvas'); canvas.setAttribute('role', 'img');
      canvas.setAttribute('aria-label', t('Monthly usage poster with daily message counts', '按天统计消息的使用月报海报')); report.append(canvas);
      draw(canvas, month, dims, totals, rows);
      const exportReport = async (op, args) => {
        const out = await post(op, args, null);
        A.toast(t('Saved in the main app’s exports folder: ', '已保存到主应用的导出目录：') + (out.file?.split('/').pop() || ''));
      };
      controls(report, button(t('Save PNG poster', '保存 PNG 海报'), () => {
        const png = canvas.toDataURL('image/png').split(',')[1];
        if (!png || png.length > 176 * 1024) throw A.failure('invalid');
        return exportReport('USAGE_POSTER', { month, png });
      }), button(t('Save CSV', '保存 CSV'), () => exportReport('USAGE_CSV', { month })));
      if (!rows.length) return;
      const scroll = el('div', 'scroll'), table = el('table'), head = el('thead'), names = el('tr'), body = el('tbody');
      report.append(scroll); scroll.append(table); table.append(head, body); head.append(names);
      for (const label of [t('Date', '日期'), ...dims.map(([, label]) => label)]) { const h = el('th', '', label); h.scope = 'col'; names.append(h); }
      for (const day of rows) {
        const tr = el('tr'); body.append(tr);
        const first = el('th', '', day.date); first.scope = 'row'; tr.append(first);
        for (const [key] of dims) tr.append(el('td', '', num(day[key])));
      }
    };
    menu.addEventListener('change', paint); paint();
  }
  function draw(canvas, month, dims, totals, rows) {
    const ctx = canvas.getContext('2d'), style = getComputedStyle(document.documentElement);
    const color = name => style.getPropertyValue('--' + name).trim();
    const width = canvas.width = 760, height = canvas.height = 420;
    ctx.fillStyle = color('surface'); ctx.fillRect(0, 0, width, height);
    ctx.fillStyle = color('fg'); ctx.font = 'bold 29px sans-serif'; ctx.fillText('hachimia · ' + month, 30, 52);
    ctx.font = '17px sans-serif';
    dims.forEach(([key, label], i) => {
      const x = 30 + i % 3 * 235, y = 95 + Math.floor(i / 3) * 70;
      ctx.fillStyle = color('muted'); ctx.fillText(label, x, y);
      ctx.fillStyle = color('fg'); ctx.font = 'bold 22px sans-serif'; ctx.fillText(num(totals[key]), x, y + 28); ctx.font = '17px sans-serif';
    });
    ctx.fillStyle = color('muted'); ctx.fillText(t('Messages by day', '每日消息数'), 30, 250);
    const byDay = new Map(rows.map(d => [Number(d.date.slice(-2)), d.messages || 0]));
    const max = Math.max(1, ...byDay.values());
    const days = new Date(Number(month.slice(0, 4)), Number(month.slice(-2)), 0).getDate();
    const space = 700 / days;
    for (let day = 1; day <= days; day++) {
      const n = byDay.get(day) || 0, h = n ? Math.max(2, 110 * n / max) : 1;
      ctx.fillStyle = n ? color('accent') : color('border'); ctx.fillRect(30 + space * (day - 1), 380 - h, space - 4, h);
      if (day === 1 || day % 5 === 0 || day === days) {
        ctx.fillStyle = color('muted'); ctx.font = '13px sans-serif'; ctx.fillText(String(day), 30 + space * (day - 1), 403);
      }
    }
  }
  A.register('USAGE', usage);
})();
