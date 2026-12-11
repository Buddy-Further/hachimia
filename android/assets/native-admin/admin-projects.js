(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, controls, card, fields, field, select, row, hint, button, back, refresh, heading, render, arr, num } = A;
  const title = () => t('Projects', '项目');
  const follow = () => t('Follow global', '跟随全局');
  let colors = [];
  function projects() { return render(list); }
  async function list() {
    heading(title(), refresh(projects));
    const create = card(page, t('Add a project', '添加项目'));
    const name = field(fields(create), t('Project name', '项目名称'), '', { max: 60 });
    controls(create,
      button(t('Create directory', '新建目录'), async () => { await post('PROJECT_CREATE', { name: name.value }); await projects(); }),
      button(t('Register current workspace', '登记当前工作目录'), async () => { await post('PROJECT_REGISTER', { name: name.value }); await projects(); }, !A.config.workspace));
    hint(create, t('Creation makes a directory in the main workspace. Registration keeps the current directory unchanged.', '新建将在主工作区建立目录。登记不会修改当前目录。'));
    const r = await api('PROJECTS');
    colors = arr(r.colors).filter(c => typeof c === 'string' && /^#[0-9a-f]{6}$/i.test(c));
    const group = card(page, t('Registered projects', '已登记的项目'));
    const p = arr(r.projects);
    if (!p.length) A.empty(group);
    for (const x of p) {
      const item = row(group, x.name, x.exists === false ? t('Directory missing', '目录不存在') : t(`${num(x.sessions)} conversations`, `${num(x.sessions)} 个对话`));
      item.append(el('p', 'mono hint', x.path));
      controls(item, button(t('Manage', '管理'), () => detail(x.id)));
    }
  }
  function detail(id, restoredInstr = null) { return render(() => project(id, restoredInstr), !!restoredInstr); }
  async function project(id, restoredInstr = null) {
    const r = await api('PROJECT_DETAIL', { id });
    const p = r.project;
    heading(p.name || title(), back(projects), refresh(() => detail(id)));
    hint(page, p.path);
    if (p.exists === false) hint(page, t('The directory no longer exists.', '项目目录不存在。'));
    const c = card(page, t('Project settings', '项目设置'));
    const f = fields(c), name = field(f, t('Project name', '项目名称'), p.name, { max: 60 });
    const color = select(f, t('Color', '颜色'), [['', t('Keep existing', '保持原样')], ...colors.map(x => [x, x])], p.color);
    const defaults = await api('PROVIDERS').catch(() => ({ providers: [] }));
    const pList = [['', follow()], ...arr(defaults.providers).map(x => [x.id, t(x.labelEn || x.label || x.id, x.label || x.id)])];
    const currentProvider = p.provider === 'follow' ? '' : p.provider || '';
    if (!pList.some(([v]) => v === currentProvider)) pList.push([currentProvider, currentProvider]);
    const prov = select(f, t('Provider', '接口'), pList, currentProvider);
    const effortLevels = ['', 'low', 'medium', 'high', 'xhigh', 'max'];
    const currentEffort = p.effort || '';
    if (!effortLevels.includes(currentEffort)) effortLevels.push(currentEffort);
    const effort = select(f, t('Effort', '思考强度'), effortLevels.map(x => [x, x || follow()]), currentEffort);
    const model = field(f, t('Model (blank follows global)', '模型（留空跟随全局）'), p.model, { max: 80 });
    const original = [name, color, prov, effort, model].map(x => x.value);
    prov.addEventListener('change', () => { model.disabled = prov.value !== original[2]; });
    hint(c, t('Changing provider clears the saved model. Permission mode is not changed here.', '更换接口时会清除之前的模型。此处不会更改权限模式。'));
    let input, baseline = '', instrRaw = '', instrLoaded = false;
    const save = async () => {
      const patch = {};
      [name, color, prov, effort, model].forEach((node, i) => {
        if (node.value !== original[i] && !(node === color && !node.value) && !(node === model && model.disabled)) patch[['name', 'color', 'provider', 'effort', 'model'][i]] = node.value;
      });
      if (!Object.keys(patch).length) return;
      await post('PROJECT_UPDATE', { id, patch });
      const keepInstr = instrLoaded && input ? { raw: instrRaw, value: input.value, baseline } : null;
      A.guard(null); await detail(id, keepInstr);
    };
    controls(c, button(t('Save settings', '保存设置'), save), button(t('Remove registration', '移除项目登记'), async () => {
      await post('PROJECT_REMOVE', { id }); A.guard(null); await projects();
    }));
    if (p.perm) hint(c, t('Current permission mode: ', '现有权限模式：') + p.perm);
    const overview = card(page, t('Overview', '概览'));
    row(overview, t('Conversations', '对话'), num(r.sessions));
    row(overview, t('Memory entries', '记忆条目'), num(r.memory));
    row(overview, t('Project MCP servers', '项目 MCP 服务'), arr(r.mcp).join(' · ') || '—');
    row(overview, t('Top-level files', '顶层文件'), arr(r.files).map(x => x.name + (x.dir ? '/' : '')).join(' · ') || '—');
    const instr = card(page, t('Project instructions · CLAUDE.md', '项目指令 · CLAUDE.md'));
    const mountInstr = (text, draft) => {
      instrRaw = text;
      instrLoaded = true;
      input = field(fields(instr), 'CLAUDE.md', draft ? draft.value : text, { multiline: true, code: true, max: 49152 });
      baseline = draft ? draft.baseline : input.value;
      if (new TextEncoder().encode(text).length > 49152) {
        input.readOnly = true; hint(instr, t('Too large to edit here. The preview is limited.', '内容太大，无法在此编辑；预览可能已截断。')); return;
      }
      const crlf = text.includes('\r\n');
      if ((crlf ? /[\r\n]/.test(text.replaceAll('\r\n', '')) : text.includes('\r'))) {
        input.readOnly = true; hint(instr, t('Mixed or unsupported line endings; read-only here.', '混合或不支持的换行符，此处只读。')); return;
      }
      controls(instr, button(t('Save instructions', '保存指令'), async () => {
        if (input.value === baseline) return;
        let edited = input.value;
        if (edited.trim() && !edited.endsWith('\n')) edited += '\n';
        await post('PROJECT_SAVE_INSTRUCTIONS', { id, text: crlf ? edited.replaceAll('\n', '\r\n') : edited });
        input.value = edited.trim() ? edited : ''; baseline = input.value; instrRaw = input.value;
      }));
    };
    controls(instr, button(t('Read instructions', '读取指令'), async () => {
      if (input) { input.focus(); return; }
      const result = await api('PROJECT_INSTRUCTIONS', { id });
      mountInstr(result.text || '', null);
    }, p.exists === false));
    if (restoredInstr && p.exists !== false) mountInstr(restoredInstr.raw, restoredInstr);
    A.guard(() => [name, color, prov, effort, model].some((node, i) => node.value !== original[i]) || !!input && !input.readOnly && input.value !== baseline);
  }
  A.register('PROJECTS', list);
})();
