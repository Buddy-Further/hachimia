(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, card, fields, field, select, row, hint, controls, button, heading, back, refresh, render, arr, time, num } = A;
  const title = () => t('Scheduled tasks', '定时任务');
  const types = () => [['daily', t('Daily', '每天')], ['weekly', t('Weekly', '每周')], ['monthly', t('Monthly', '每月')],
    ['once', t('Once', '只跑一次')], ['every', t('Every few hours', '每隔几小时')], ['cron', 'Cron']];
  let tasks = new Map();
  function open() { return render(list); }
  async function list() {
    heading(title(), refresh(open), button(t('New disabled task', '新建未启用任务'), () => editor(null)));
    const r = await api('TASKS');
    tasks = new Map(arr(r.tasks).map(x => [x.id, x]));
    const budget = card(page, t('Scheduler settings', '调度设置'));
    hint(budget, t(`Spent today: USD ${num(r.budget?.today)}`, `今日已用：${num(r.budget?.today)} 美元`));
    const daily = field(fields(budget), t('Daily limit in USD (0 = unlimited)', '每日美元上限（0 = 不限）'), r.budget?.daily || 0,
      { type: 'number', min: 0, maxValue: 1000, step: 0.01 });
    controls(budget, button(t('Save daily limit', '保存每日上限'), async () => { await post('TASK_BUDGET', { daily: daily.valueAsNumber }); await open(); }),
      button(r.allowLogin ? t('Disallow subscription use', '不允许使用订阅账户') : t('Allow subscription use', '允许使用订阅账户'), async () => {
        await post('TASK_SUBSCRIPTION', { on: !r.allowLogin }); await open();
      }));
    if (arr(r.missed).length) {
      const missed = card(page, t('Missed occurrences', '错过的计划'));
      for (const m of arr(r.missed)) {
        const node = row(missed, tasks.get(m.taskId)?.name || m.taskId, time(m.at));
        const act = async a => { await post('TASK_MISSED', { id: m.taskId, at: m.at, act: a }); await open(); };
        controls(node, button(t('Run missed task', '补跑'), () => act('run')), button(t('Skip', '跳过'), () => act('skip')));
      }
    }
    const group = card(page, t('Your tasks', '任务清单'));
    if (!tasks.size) A.empty(group);
    for (const x of tasks.values()) {
      const detail = arr(r.running).includes(x.id) ? t('Running', '正在运行') : x.on ? t('Enabled', '已启用') : t('Disabled', '未启用');
      const node = row(group, x.name, detail + ' · ' + time(x.nextAt));
      controls(node, button(t('Details', '详情'), () => openTask(x.id)));
    }
  }
  function openTask(id) { return render(() => detail(id)); }
  async function detail(id) {
    // A heading with recovery actions exists even if the task vanished before the read.
    heading(tasks.get(id)?.name || t('Task', '任务'), back(open), refresh(() => openTask(id)));
    const r = await api('TASK_DETAIL', { id }), x = r.task;
    const c = card(page, x.name);
    const permission = x.perm === 'proj' ? t('Can edit project files', '允许编辑项目文件')
      : x.perm === 'custom' ? t('Custom tools configured in main app', '主应用已配置自定义工具') : t('File edits blocked', '禁止文件编辑');
    hint(c, (x.on ? t('Enabled', '已启用') : t('Disabled', '未启用')) + ' · ' + permission);
    if (x.pausedUntil > Date.now()) row(c, t('Paused until', '暂停到'), time(x.pausedUntil));
    if (x.skipNext) row(c, t('Next occurrence is skipped', '将跳过下次运行'));
    row(c, t('Next time', '下次运行'), time(x.nextAt));
    if (x.prompt) c.append(el('pre', '', x.prompt));
    const act = async (op, args) => { await post(op, { id, ...args }); await openTask(id); };
    const run = async trial => {
      const data = await post('TASK_RUN', { id, trial }, null);
      await openTask(id);
      A.toast(data.queued ? t('Queued. It will run when a slot is available.', '已排队，有空闲时运行。')
        : t('Run requested. Check Recent conversations and refresh the history below.', '已请求运行，可查看最近对话或刷新下方记录。'));
    };
    controls(c, button(t('Edit', '编辑'), () => editor(x)),
      button(x.on ? t('Disable', '停用') : t('Enable', '启用'), () => act('TASK_TOGGLE', { on: !x.on })),
      button(t('Run now', '立即运行'), () => run(false), r.running), button(t('Trial run', '试跑'), () => run(true), r.running),
      button(t('Delete task', '删除任务'), async () => { await post('TASK_REMOVE', { id }); await open(); }, r.running));
    if (x.on) {
      controls(c, button(t('Skip next', '跳过下次'), () => act('TASK_PAUSE', { mode: 'skip' })),
        button(t('Pause a day', '暂停一天'), () => act('TASK_PAUSE', { mode: '1d' })),
        button(t('Pause a week', '暂停一周'), () => act('TASK_PAUSE', { mode: '1w' })),
        button(t('Resume schedule', '恢复计划'), () => act('TASK_PAUSE', { mode: 'resume' })));
    }
    const hist = card(page, t('Recent run history', '近期运行记录'));
    if (!arr(r.runs).length) A.empty(hist);
    for (const rr of arr(r.runs)) {
      const status = { ok: t('Completed', '完成'), err: t('Failed', '失败'), skip: t('Skipped', '跳过') };
      row(hist, time(rr.at), (Object.hasOwn(status, rr.st) ? status[rr.st] : rr.st || '—') + (rr.cost != null ? ' · USD ' + num(rr.cost) : ''));
    }
  }
  function editor(task) { return render(() => taskForm(task)); }
  async function taskForm(task) {
    heading(task ? t('Edit task', '编辑任务') : t('Create disabled task', '新建未启用的任务'), back(task ? () => openTask(task.id) : open));
    const form = card(page), f = fields(form), x = task || {};
    const name = field(f, t('Name', '名称'), x.name, { max: 60 });
    const projects = arr((await api('PROJECTS')).projects);
    const choices = [['', t('Default workspace', '默认工作区')], ...projects.map(p => [p.id, p.name])];
    if (x.projectId && !choices.some(([v]) => v === x.projectId)) choices.push([x.projectId, t('Missing project', '项目不存在')]);
    const project = select(f, t('Project', '项目'), choices, x.projectId || '');
    const prompt = field(f, t('Task prompt', '任务提示词'), x.prompt, { multiline: true, max: 8000 });
    const limitMin = field(f, t('Time limit (minutes)', '时限（分钟）'), x.limitMin || 15, { type: 'number', min: 1, maxValue: 600 });
    const limitCost = field(f, t('Cost limit (USD; 0 = unlimited)', '费用上限（美元；0 = 不限）'), x.limitCost || 0,
      { type: 'number', min: 0, maxValue: 100, step: 0.01 });
    const missed = select(f, t('When missed', '错过时'), [['ask', t('Ask', '询问')], ['skip', t('Skip', '跳过')], ['run', t('Run later', '自动补跑')]], x.missed || 'ask');
    const f0 = x.freq || {}, kind = select(f, t('Frequency', '频率'), types(), f0.kind || 'daily');
    const freq = fields(form);
    let readFrequency;
    function frequency() {
      freq.replaceChildren();
      const k = kind.value;
      const clock = (l, d) => field(freq, l, d, { type: 'time' });
      const at = !['every', 'cron'].includes(k) ? clock(t('Time', '时间'), f0.time || '09:00') : null;
      readFrequency = () => ({ kind: k, ...(at ? { time: at.value } : {}) });
      if (k === 'weekly') {
        const days = field(freq, t('Days: Monday 1 … Sunday 7 (comma separated)', '星期一 1 … 星期日 7（逗号分隔）'), arr(f0.days).join(',') || '1', { max: 20 });
        readFrequency = () => ({ kind: k, time: at.value, days: days.value.split(/[,，]/).map(Number) });
      } else if (k === 'monthly') {
        const day = field(freq, t('Day (1–31 or “last”)', '日期（1–31 或 last）'), f0.day ?? 1, { max: 4 });
        readFrequency = () => ({ kind: k, time: at.value, day: day.value === 'last' ? 'last' : Number(day.value) });
      } else if (k === 'once') {
        const date = field(freq, t('Date', '日期'), f0.date, { type: 'date' });
        readFrequency = () => ({ kind: k, time: at.value, date: date.value });
      } else if (k === 'every') {
        const hours = field(freq, t('Interval in hours', '间隔小时'), f0.hours || 4, { type: 'number', min: 1, maxValue: 24 });
        const from = clock(t('From', '起始'), f0.from || '00:00'), to = clock(t('To', '结束'), f0.to || '23:59');
        readFrequency = () => ({ kind: k, hours: hours.valueAsNumber, from: from.value, to: to.value });
      } else if (k === 'cron') {
        const cron = field(freq, t('Cron (minute hour day month weekday)', 'Cron（分 时 日 月 周）'), f0.cron || '0 9 * * *', { max: 100 });
        readFrequency = () => ({ kind: k, cron: cron.value });
      }
    }
    frequency(); kind.addEventListener('change', frequency);
    const draft = () => ({ name: name.value, prompt: prompt.value, projectId: project.value, freq: readFrequency(),
      limitMin: limitMin.valueAsNumber, limitCost: limitCost.valueAsNumber, missed: missed.value });
    const baseline = JSON.stringify(draft()); A.guard(() => JSON.stringify(draft()) !== baseline);
    const preview = el('p', 'hint'); preview.setAttribute('role', 'status');
    controls(form, button(t('Preview next runs', '预览运行时间'), async () => {
      const data = await api('TASK_PREVIEW', { freq: readFrequency() });
      preview.textContent = arr(data.next).map(time).join(' · ') || t('No upcoming runs.', '没有后续运行。');
    }), button(t('Save', '保存'), async () => {
      if (project.value && !projects.some(p => p.id === project.value)) throw A.failure('invalid');
      await post(task ? 'TASK_EDIT' : 'TASK_CREATE', task ? { id: task.id, task: draft() } : draft());
      A.guard(null); if (task) await openTask(task.id); else await open();
    }));
    form.append(preview);
    hint(form, task ? t('Existing tool permissions and advanced options are not changed here.', '现有工具权限和高级选项不会被更改。')
      : t('New tasks start disabled and cannot edit files. Turn on only after reviewing the prompt and schedule.', '新任务默认停用，禁止编辑文件。请检查提示词与计划后再启用。'));
  }
  A.register('SCHEDULE', list);
})();
