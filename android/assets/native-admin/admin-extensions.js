(() => {
  'use strict';
  const A = window.Admin;
  const { page, t, api, post, el, card, fields, field, select, row, hint, controls, button, heading, back, refresh, render, arr } = A;
  const title = () => t('Extensions', '扩展');
  function extensions(kind = 'mcp') { return render(() => open(kind)); }
  async function open(kind) {
    heading(title(), ...[['mcp', 'MCP'], ['plugins', t('Plugins', '插件')], ['skills', t('Skills', '技能')], ['hooks', t('Hooks', '钩子')]]
      .map(([key, label]) => button(label, () => extensions(key), key === kind)), refresh(() => extensions(kind)));
    if (kind === 'mcp') return mcp();
    if (kind === 'plugins') return plugins();
    if (kind === 'skills') return skills();
    const c = card(page, t('Hooks', '钩子'));
    hint(c, t('Hooks can execute commands. This gateway has no dedicated hook administration API. Review hook changes through the existing configuration and trust prompts in the main app.',
      '钩子可以执行命令。当前网关没有独立的钩子管理接口。请通过主应用的配置流程和已有信任提示检查钩子变动。'));
    hint(c, t('Git repository hook warnings are shown before operations that may run them.', '可能执行 Git 仓库钩子的操作会先显示信任提示。'));
  }
  async function mcp() {
    const c = card(page, t('MCP servers', 'MCP 服务'));
    controls(c, button(t('Add HTTPS server', '添加 HTTPS 服务'), () => editMcp(null)));
    hint(c, t('Targets and stored credentials are not displayed here. Use the main app for local command setup or custom headers.', '此处不显示目标或已保存的凭据。配置本地命令或自定义请求头请使用主应用。'));
    const result = await api('MCP_LIST');
    if (!arr(result.items).length) A.empty(c);
    for (const m of arr(result.items)) {
      const x = row(c, m.name, m.cloud ? t('Account connector', '账户连接器') : m.disabled ? t('Disabled', '已停用') : m.ok ? t('Available', '可用') : t('Unavailable or disabled', '不可用或已停用'));
      const actions = [];
      const run = async op => { await post(op, { name: m.name }); await extensions(); };
      if (m.disabled) {
        actions.push(button(t('Enable', '启用'), () => run('MCP_ENABLE')), button(t('Forget', '忘记配置'), () => run('MCP_FORGET')));
      } else if (!m.cloud) {
        if (m.user) actions.push(button(t('Disable', '停用'), () => run('MCP_DISABLE')));
        actions.push(button(t('Remove', '移除'), () => run('MCP_REMOVE')));
      }
      if (m.user || m.disabled) actions.push(button(t('Edit HTTPS server', '编辑 HTTPS 服务'), async () => {
        const r = await api('MCP_GET', { name: m.name });
        if (!r.endpoint) throw A.failure('mcp_endpoint');
        await editMcp(r);
      }));
      controls(x, ...actions);
    }
  }
  function editMcp(existing) {
    return render(() => {
      heading(existing ? t('Edit MCP server', '编辑 MCP 服务') : t('Add MCP server', '添加 MCP 服务'), back(() => extensions()));
      const c = card(page), f = fields(c);
      const name = field(f, t('Server name', '服务名称'), existing?.name, { max: 64 }); name.readOnly = !!existing;
      const target = field(f, t('HTTPS endpoint without credentials or query', 'HTTPS 端点（不含凭据或查询参数）'), existing?.endpoint, { max: 1024, type: 'url' });
      const transport = select(f, t('Transport', '传输方式'), [['http', 'HTTP'], ['sse', 'SSE']], existing?.transport || 'http');
      hint(c, t('Only unauthenticated HTTPS definitions are editable here.', '这里只能编辑不带凭据的 HTTPS 配置。'));
      controls(c, button(t('Save', '保存'), async () => {
        await post(existing ? 'MCP_EDIT' : 'MCP_ADD', { name: name.value, endpoint: target.value, transport: transport.value });
        A.guard(null); await extensions();
      }));
      const initial = [name.value, target.value, transport.value];
      A.guard(() => [name.value, target.value, transport.value].some((x, i) => x !== initial[i]));
    });
  }
  async function plugins() {
    const c = card(page, t('Plugins', '插件'));
    const id = field(fields(c), t('Plugin ID (name or name@marketplace)', '插件 ID（名称或 名称@市场）'), '', { max: 180 });
    controls(c, button(t('Install', '安装'), async () => { await post('PLUGIN_INSTALL', { id: id.value }); await extensions('plugins'); }));
    hint(c, t('Installation uses the main gateway’s supported plugin sources. Review the source before confirming.', '安装走主网关支持的插件源。请核对来源后再确认。'));
    const r = await api('PLUGINS');
    if (!arr(r.installed).length) A.empty(c);
    for (const p of arr(r.installed)) {
      const node = row(c, p.id, [p.version, p.scope, p.enabled ? t('Enabled', '已启用') : t('Disabled', '未启用')].filter(Boolean).join(' · '));
      const op = async type => { await post(type, { id: p.id }); await extensions('plugins'); };
      controls(node, button(p.enabled ? t('Disable', '停用') : t('Enable', '启用'), () => op(p.enabled ? 'PLUGIN_DISABLE' : 'PLUGIN_ENABLE')),
        button(t('Uninstall', '卸载'), () => op('PLUGIN_REMOVE')));
    }
  }
  async function skills() {
    const c = card(page, t('Installed skills', '已安装技能'));
    hint(c, t('Configure installed skills here. ZIP import remains in the main app.', '此处可管理已安装技能，ZIP 导入请使用主应用。'));
    const r = await api('SKILLS');
    if (!arr(r.items).length) A.empty(c);
    for (const s of arr(r.items)) {
      const node = row(c, s.name || s.dir, s.orphan ? t('Missing SKILL.md', '缺少 SKILL.md') : s.component);
      if (s.description || s.descEn) node.append(el('p', 'hint', t(s.descEn || s.description, s.description || s.descEn)));
      const mode = select(fields(node), t('Mode', '模式'), [['on', t('On', '启用')], ['name-only', t('Name only', '仅名称')],
        ['user-invocable-only', t('User only', '仅用户主动调用')], ['off', t('Off', '停用')]], s.mode);
      controls(node, button(t('Apply', '应用'), async () => {
        if (mode.value === s.mode) return;
        await post('SKILL_MODE', { dir: s.dir, mode: mode.value }); await extensions('skills');
      }), button(t('Delete skill', '删除技能'), async () => { await post('SKILL_REMOVE', { dir: s.dir }); await extensions('skills'); }, !!s.component));
    }
  }
  A.register('EXTENSIONS', () => open('mcp'));
})();
