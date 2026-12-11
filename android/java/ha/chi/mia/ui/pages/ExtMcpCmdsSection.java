package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ExtManageModels;
import ha.chi.mia.ui.net.NativeExtClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 扩展页「常用指令」双作用域编辑器与「MCP 服务器」增删改查/安全守卫分区（≤ 450 行）。 */
final class ExtMcpCmdsSection {
    private static final int MP = ExtPageView.MP, WC = ExtPageView.WC;
    private static final String PREF_CMD_SCOPE = "cc.cmdScope";

    private final ExtPageView page;
    private final LinearLayout cmdsRoot, mcpRoot;
    private final PageShellKit.SectionHeader cmdsHeader, mcpHeader;
    private final FormControlsKit.SegmentedBar cmdScopeBar;
    private final PageShellKit.CardList cmdsList, mcpList;
    private final FormControlsKit.SearchBox mcpSearchBox;
    private final PageShellKit.FilterChipStrip mcpFilterStrip;
    private final Set<String> mcpBusy = new HashSet<>(), cmdBusy = new HashSet<>();
    private ExtManageModels.CommandsResponse cmdsData = ExtManageModels.CommandsResponse.EMPTY;
    private List<ExtManageModels.McpItem> mcpItems = List.of();
    private List<PageShellKit.FilterChipStrip.ChipSpec> lastMcpChips = List.of();
    private String cmdScope = "user", cmdsErr = "", mcpErr = "", mcpFilter = "", mcpQuery = "";
    private boolean cmdsLoaded, mcpLoaded, mcpSaving, cmdSaving;
    private int cmdsSeq, mcpSeq, mcpEditSeq;
    private FormControlsKit.GoldenDialog subConfirmDialog;

    ExtMcpCmdsSection(Context ctx, NativeTheme t, ExtPageView page) {
        this.page = page;
        this.cmdScope = "project".equals(UiPrefsStore.getString(page.appCtx, PREF_CMD_SCOPE, "user")) ? "project" : "user";
        cmdsRoot = ExtPageView.vBox(ctx);
        cmdsHeader = new PageShellKit.SectionHeader(ctx, t, "ic_slash", t.accent, "", "");
        cmdScopeBar = new FormControlsKit.SegmentedBar(ctx, t);
        cmdScopeBar.setOnSelect(id -> { if (cmdSaving) return; cmdScope = "project".equals(id) ? "project" : "user"; UiPrefsStore.putString(page.appCtx, PREF_CMD_SCOPE, cmdScope); renderCommands(); });
        cmdsList = new PageShellKit.CardList(ctx, t);
        cmdsRoot.addView(cmdsHeader); cmdsRoot.addView(cmdScopeBar, ExtPageView.llp(MP, WC, 0, 0, 0, t.dp(10))); cmdsRoot.addView(cmdsList, new LinearLayout.LayoutParams(MP, WC));

        mcpRoot = ExtPageView.vBox(ctx);
        mcpHeader = new PageShellKit.SectionHeader(ctx, t, "ic_plug", 0xFF7650C0, "", null);
        mcpSearchBox = new FormControlsKit.SearchBox(ctx, t, NativeTheme.t("搜索")); mcpSearchBox.setHeightDp(36);
        mcpSearchBox.setOnTextChanged(q -> { mcpQuery = q == null ? "" : q; renderMcp(); });
        mcpFilterStrip = new PageShellKit.FilterChipStrip(ctx, t); mcpFilterStrip.setVisibility(View.GONE);
        mcpFilterStrip.setOnSelect(id -> { mcpFilter = id; renderMcp(); });
        mcpList = new PageShellKit.CardList(ctx, t);
        mcpRoot.addView(mcpHeader); mcpRoot.addView(mcpSearchBox, ExtPageView.llp(MP, t.dp(36), 0, 0, 0, t.dp(8)));
        mcpRoot.addView(mcpFilterStrip, ExtPageView.llp(MP, WC, 0, 0, 0, t.dp(10))); mcpRoot.addView(mcpList, new LinearLayout.LayoutParams(MP, WC));
        syncStaticCopy();
    }

    LinearLayout commandsRoot() { return cmdsRoot; } LinearLayout mcpRoot() { return mcpRoot; }
    int commandsCount() { return cmdsData.totalCount(); } int mcpCount() { return mcpLoaded && mcpErr.isEmpty() ? mcpItems.size() : -1; }
    void loadAllOnEnter() { loadCommands(); loadMcp(); } void onLeave() { cmdsSeq++; mcpSeq++; mcpEditSeq++; dismissSubConfirm(); }
    boolean onBackPressed() { if (subConfirmDialog != null && subConfirmDialog.isShowing()) { dismissSubConfirm(); return true; } return false; }
    void onLanguageChanged() { syncStaticCopy(); renderCommands(); renderMcp(); }
    void applyTheme(NativeTheme t) {
        cmdsHeader.setIcon("ic_slash", t.accent); cmdsHeader.applyTheme(t); cmdScopeBar.applyTheme(t); cmdsList.applyTheme(t);
        mcpHeader.setIcon("ic_plug", 0xFF7650C0); mcpHeader.applyTheme(t); mcpSearchBox.applyTheme(t); mcpFilterStrip.applyTheme(t); mcpList.applyTheme(t);
        renderCommands(); renderMcp();
    }
    private void syncStaticCopy() {
        cmdsHeader.setTitle(NativeTheme.t("常用指令")); cmdsHeader.setAction(NativeTheme.t("新建指令"), () -> openCommandDialog(null));
        cmdsHeader.setSubtitle(NativeTheme.t("常发的长提示存成一条指令，输入框里打 / 就能选。/指令名 后面跟的话会填进正文里的 $ARGUMENTS，发给 Antigravity 时由网关自动展开。"));
        mcpHeader.setTitle(NativeTheme.t("MCP 服务器")); mcpHeader.setAction(NativeTheme.t("添加 MCP 服务器"), () -> openMcpFormDialog(null));
        mcpSearchBox.setHint(NativeTheme.t("搜索"));
    }

    // ── 常用指令 ──────────────────────────────────────────────────────────

    void loadCommands() {
        if (!page.visible || page.destroyed) return;
        final int seq = ++cmdsSeq;
        final String cwd = page.host != null ? page.host.currentCwd() : "";
        page.runIo(() -> { NativeExtClient.CommandsResult r = NativeExtClient.fetchCommands(page.appCtx, cwd); page.postUi(() -> {
            if (seq != cmdsSeq || !page.visible) return;
            if (!r.ok() || r.data() == null) { if (cmdsLoaded) page.toast(r.error()); else { cmdsErr = r.error(); renderCommands(); } return; }
            cmdsLoaded = true; cmdsErr = ""; cmdsData = r.data(); renderCommands(); page.syncSummaryAndChrome();
        }); }, null);
    }

    private void renderCommands() {
        cmdsList.clearRows(); NativeTheme t = page.theme; Context ctx = page.getContext();
        if (!cmdsErr.isEmpty() && !cmdsLoaded) { ExtPageView.addNoticeRow(cmdsList, ctx, t, cmdsErr); return; }
        String proj = cmdsData.workspaceBaseName();
        List<FormControlsKit.SegmentedBar.Option> opts = new ArrayList<>(2);
        for (ExtManageModels.CmdScope s : cmdsData.scopes()) {
            String base = "project".equals(s.scope()) ? NativeTheme.f("本项目（{0}）", proj) : NativeTheme.t("所有项目");
            opts.add(new FormControlsKit.SegmentedBar.Option(s.scope(), base + " (" + s.items().size() + ")"));
        }
        if (opts.isEmpty()) {
            opts.add(new FormControlsKit.SegmentedBar.Option("user", NativeTheme.t("所有项目")));
            opts.add(new FormControlsKit.SegmentedBar.Option("project", NativeTheme.f("本项目（{0}）", proj)));
        }
        cmdScopeBar.setOptions(opts); cmdScopeBar.setSelected(cmdScope);

        ExtManageModels.CmdScope sc = cmdsData.scope(cmdScope);
        if (sc == null) { ExtPageView.addNoticeRow(cmdsList, ctx, t, NativeTheme.t("加载中…")); return; }
        if (!sc.error().isEmpty()) { ExtPageView.addLine(cmdsList, t, 12.5f, t.warnColor, sc.error(), 8); return; }
        if (sc.items().isEmpty()) {
            ExtPageView.addNoticeRow(cmdsList, ctx, t, "user".equals(cmdScope) ? NativeTheme.t("还没有常用指令。点「新建指令」存一条。")
                : NativeTheme.t("这个项目还没有自己的指令。存在这里的指令写进项目的 .claude/commands，项目进了 git 会跟着仓库走。"));
            return;
        }
        for (ExtManageModels.CmdItem c : sc.items()) {
            LinearLayout row = ExtPageView.vBox(ctx); row.setPadding(0, t.dp(10), 0, t.dp(10));
            ExtPageView.WrapRow head = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(4));
            TextView nt = ExtPageView.tv(ctx, t, 14.5f, true, t.fg, "/" + c.name()); nt.setTypeface(t.monoTypeface); head.addView(nt);
            if (!c.hint().isEmpty()) { TextView ht = ExtPageView.tv(ctx, t, 12f, false, t.tokens.fg3Decor, c.hint()); ht.setTypeface(t.monoTypeface); head.addView(ht); }
            row.addView(head, new LinearLayout.LayoutParams(MP, WC));
            if (!c.description().isEmpty()) ExtPageView.addLine(row, t, 12.5f, t.fgSub, c.description(), 3);
            String snip = c.snippet(240);
            if (!snip.isEmpty()) { TextView sv = ExtPageView.addLine(row, t, 12f, t.tokens.fg3Decor, snip, 3); sv.setMaxLines(3); sv.setEllipsize(TextUtils.TruncateAt.END); }
            ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6));
            boolean dis = cmdSaving || cmdBusy.contains(c.name());
            ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("插入输入框"), "ghost", true, () -> { if (page.host != null) page.host.insertDraft("/" + c.name()); });
            if (c.editable()) ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("修改"), "ghost", !dis, () -> openCommandDialog(c));
            ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("删除"), "ghost", !dis, () -> page.showConfirm(NativeTheme.t("删除"),
                NativeTheme.f("删除指令 /{0}？", c.name()), NativeTheme.t("删除"), "danger", () -> deleteCommand(c.name())));
            row.addView(acts, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));
            cmdsList.addRow(row);
        }
    }

    private void openCommandDialog(ExtManageModels.CmdItem editing) {
        if (cmdSaving) return;
        NativeTheme t = page.theme; Context ctx = page.getContext();
        String title = editing == null ? NativeTheme.t("新建指令") : (NativeTheme.t("修改") + " /" + editing.name());
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(ctx, t, title);
        LinearLayout b = d.body();

        ExtPageView.addLine(b, t, 12f, t.tokens.fg3Decor, NativeTheme.t("名字（输入框里打 /名字 调用；字母、数字、- 和 _）"), 0);
        LinearLayout nameRow = ExtPageView.hBox(ctx); nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView slash = ExtPageView.tv(ctx, t, 15f, true, t.tokens.fg3Decor, "/"); slash.setTypeface(t.monoTypeface);
        nameRow.addView(slash, ExtPageView.llp(WC, WC, 0, 0, t.dp(4), 0));
        EditText nameEt = ExtPageView.styledEdit(ctx, t, "issue", true, 1);
        nameEt.setFilters(new InputFilter[] { new InputFilter.LengthFilter(40) });
        nameRow.addView(nameEt, new LinearLayout.LayoutParams(0, WC, 1f));
        b.addView(nameRow, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));

        ExtPageView.addLine(b, t, 12f, t.tokens.fg3Decor, NativeTheme.t("说明（显示在 / 列表里，可不填）"), 10);
        EditText descEt = ExtPageView.styledEdit(ctx, t, NativeTheme.t("例如：按议题模板整理问题"), false, 1);
        descEt.setFilters(new InputFilter[] { new InputFilter.LengthFilter(200) });
        b.addView(descEt, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));

        ExtPageView.addLine(b, t, 12f, t.tokens.fg3Decor, NativeTheme.t("参数提示（可不填）"), 10);
        EditText hintEt = ExtPageView.styledEdit(ctx, t, NativeTheme.t("例如：<问题描述>"), false, 1);
        hintEt.setFilters(new InputFilter[] { new InputFilter.LengthFilter(80) });
        b.addView(hintEt, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));

        ExtPageView.addLine(b, t, 12f, t.tokens.fg3Decor, NativeTheme.t("指令内容（发给 Antigravity 的话；$ARGUMENTS 换成 /名字 后面跟的内容）"), 10);
        EditText bodyEt = ExtPageView.styledEdit(ctx, t, NativeTheme.t("例如：把下面的问题整理成 GitHub 议题：标题一句话，正文分「现象」「复现步骤」「期望」三段。\n\n$ARGUMENTS"), false, 6);
        b.addView(bodyEt, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));

        TextView errTv = ExtPageView.addLine(b, t, 12f, t.errColor, "", 6); errTv.setVisibility(View.GONE);
        if (editing != null) { nameEt.setText(editing.name()); descEt.setText(editing.description()); hintEt.setText(editing.hint()); bodyEt.setText(editing.body()); }

        d.addFooterButton(NativeTheme.t("取消"), "ghost", d::dismiss);
        TextView saveBtn = d.addFooterButton(editing != null ? NativeTheme.t("保存修改") : NativeTheme.t("添加"), "primary", null);
        saveBtn.setOnClickListener(v -> {
            if (cmdSaving) return;
            String nm = textOf(nameEt), bd = textOf(bodyEt);
            String valErr = ExtManageModels.validateCommand(nm, bd);
            if (!valErr.isEmpty()) { errTv.setText(NativeTheme.t(valErr)); errTv.setVisibility(View.VISIBLE); return; }
            errTv.setVisibility(View.GONE);
            String dir = !cmdsData.workspace().isEmpty() ? cmdsData.workspace() : (page.host != null ? page.host.currentCwd() : "");
            Map<String, Object> payload = ExtManageModels.buildSaveCommandPayload(cmdScope, dir, nm, editing == null ? "" : editing.name(), textOf(descEt), textOf(hintEt), bd);
            cmdSaving = true; saveBtn.setEnabled(false); saveBtn.setAlpha(0.45f);
            page.runIo(() -> { NativeExtClient.CmdSaveResult r = NativeExtClient.saveCommand(page.appCtx, payload); page.postUi(() -> {
                cmdSaving = false; saveBtn.setEnabled(true); saveBtn.setAlpha(1f);
                if (!r.ok()) { String err = NativeTheme.f("保存失败：{0}", NativeTheme.t(r.error())); if (d.isShowing()) { errTv.setText(err); errTv.setVisibility(View.VISIBLE); } else page.toast(err); return; }
                if (d.isShowing()) d.dismiss(); page.toast(NativeTheme.f("已保存 /{0}，输入框里打 / 就能用", r.name()));
                page.onMutated("/api/commands/save"); loadCommands();
            }); }, () -> { cmdSaving = false; saveBtn.setEnabled(true); saveBtn.setAlpha(1f); });
        });
        page.showDialog(d);
    }

    private void deleteCommand(String name) {
        if (cmdSaving || !cmdBusy.add(name)) return;
        renderCommands();
        String dir = !cmdsData.workspace().isEmpty() ? cmdsData.workspace() : (page.host != null ? page.host.currentCwd() : "");
        Map<String, Object> payload = ExtManageModels.buildDeleteCommandPayload(cmdScope, dir, name);
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.deleteCommand(page.appCtx, payload); page.postUi(() -> {
            cmdBusy.remove(name);
            if (!r.ok()) page.toast(r.message()); else page.onMutated("/api/commands/del");
            loadCommands();
        }); }, () -> { cmdBusy.remove(name); renderCommands(); });
    }

    // ── MCP 服务器 ────────────────────────────────────────────────────────

    void loadMcp() {
        if (!page.visible || page.destroyed) return;
        final int seq = ++mcpSeq;
        if (!mcpLoaded) renderMcp();
        page.runIo(() -> { NativeExtClient.McpListResult r = NativeExtClient.fetchMcpList(page.appCtx); page.postUi(() -> {
            if (seq != mcpSeq || !page.visible) return;
            mcpLoaded = true;
            if (!r.ok()) { if (!mcpItems.isEmpty()) { page.toast(r.error()); return; } mcpErr = r.error(); renderMcp(); page.syncSummaryAndChrome(); return; }
            mcpErr = ""; mcpItems = r.items(); renderMcp(); page.syncSummaryAndChrome();
        }); }, null);
    }

    private void renderMcp() {
        mcpList.clearRows(); NativeTheme t = page.theme; Context ctx = page.getContext();
        if (!mcpLoaded) { ExtPageView.addNoticeRow(mcpList, ctx, t, NativeTheme.t("查询中…（要逐个试连，稍等几秒）")); return; }
        if (!mcpErr.isEmpty() && mcpItems.isEmpty()) { ExtPageView.addNoticeRow(mcpList, ctx, t, mcpErr); mcpFilterStrip.setVisibility(View.GONE); return; }

        int ok = 0, bad = 0, off = 0, cloud = 0, local = 0, remote = 0;
        for (ExtManageModels.McpItem m : mcpItems) {
            for (String tg : m.tags()) switch (tg) {
                case "ok" -> ok++; case "bad" -> bad++; case "off" -> off++; case "cloud" -> cloud++; case "local" -> local++; case "remote" -> remote++;
                default -> { /* 忽略未知标签 */ }
            }
        }
        List<PageShellKit.FilterChipStrip.ChipSpec> specs = new ArrayList<>();
        specs.add(new PageShellKit.FilterChipStrip.ChipSpec("", NativeTheme.t("全部"), mcpItems.size()));
        if (ok > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("ok", NativeTheme.t("已连接"), ok));
        if (bad > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("bad", NativeTheme.t("连不上"), bad));
        if (off > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("off", NativeTheme.t("已停用"), off));
        if (cloud > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("cloud", NativeTheme.t("账户连接器"), cloud));
        if (local > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("local", NativeTheme.t("本地"), local));
        if (remote > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("remote", NativeTheme.t("远程"), remote));
        mcpFilter = ExtPageView.applyFilterChips(mcpFilterStrip, specs, lastMcpChips, mcpFilter);
        if (specs.size() > 2 || !mcpFilter.isEmpty()) lastMcpChips = List.copyOf(specs);

        List<ExtManageModels.McpItem> shown = ExtManageModels.filterMcp(mcpItems, mcpFilter, mcpQuery);
        if (shown.isEmpty()) { ExtPageView.addNoticeRow(mcpList, ctx, t, mcpItems.isEmpty() ? NativeTheme.t("还没有 MCP 服务器。") : NativeTheme.t("没有匹配项")); return; }
        for (ExtManageModels.McpItem m : shown) mcpList.addRow(buildMcpRow(ctx, t, m));
    }

    private View buildMcpRow(Context ctx, NativeTheme t, ExtManageModels.McpItem m) {
        LinearLayout row = ExtPageView.vBox(ctx); row.setPadding(0, t.dp(10), 0, t.dp(10));
        ExtPageView.WrapRow head = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(4));
        head.addView(ExtPageView.tv(ctx, t, 14.5f, true, t.fg, m.name()));
        if (m.cloud()) head.addView(new PageShellKit.StatusPill(ctx, t, "acc", NativeTheme.t("账户连接器"), false));
        else if (m.disabled()) head.addView(new PageShellKit.StatusPill(ctx, t, "warn", NativeTheme.t("已停用"), false));
        else head.addView(new PageShellKit.StatusPill(ctx, t, m.ok() ? "ok" : "warn", NativeTheme.t(m.isRemote() ? "远程" : "本地"), true));
        row.addView(head, new LinearLayout.LayoutParams(MP, WC));

        if (!m.target().isEmpty()) {
            TextView tvT = ExtPageView.addLine(row, t, 12f, t.tokens.fg3Decor, m.target(), 3);
            tvT.setTypeface(t.monoTypeface); tvT.setMaxLines(2); tvT.setEllipsize(TextUtils.TruncateAt.END);
        }
        if (!m.hdr().isEmpty()) ExtPageView.addLine(row, t, 11.5f, t.fgSub, NativeTheme.t("请求头") + ": " + m.hdr(), 2);
        String stText = m.disabled() ? NativeTheme.t("已停用：Antigravity 不会连它，定义存着，点启用就加回来。") : m.status();
        if (!stText.isEmpty()) ExtPageView.addLine(row, t, 12f, m.disabled() ? t.tokens.fg3Decor : (m.ok() ? t.okColor : t.warnColor), stText, 3);

        if (!m.cloud()) {
            ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6));
            boolean dis = mcpBusy.contains(m.name()) || mcpSaving;
            if (m.disabled()) {
                ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("启用"), "primary", !dis, () -> page.showConfirm(NativeTheme.t("启用"), NativeTheme.f("启用 MCP 服务器 {0}？会加回这条：{1}", m.name(), m.target().isEmpty() ? "?" : m.target()), NativeTheme.t("启用"), "primary", () -> runMcpAction("enable", m.name())));
                ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("编辑"), "ghost", !dis, () -> openMcpEdit(m.name()));
                ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("移除"), "ghost", !dis, () -> page.showConfirm(NativeTheme.t("移除"), NativeTheme.f("删掉停用着的 MCP 服务器 {0}？删了就不能一键启用了。", m.name()), NativeTheme.t("移除"), "danger", () -> runMcpAction("forget", m.name())));
            } else {
                if (m.user()) {
                    ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("停用"), "ghost", !dis, () -> page.showConfirm(NativeTheme.t("停用"), NativeTheme.f("停用 MCP 服务器 {0}？它的设置会先存起来，随时能启用。", m.name()), NativeTheme.t("停用"), "primary", () -> runMcpAction("disable", m.name())));
                    ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("编辑"), "ghost", !dis, () -> openMcpEdit(m.name()));
                }
                ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("移除"), "ghost", !dis, () -> page.showConfirm(NativeTheme.t("移除"), NativeTheme.f("移除 MCP 服务器 {0}？", m.name()), NativeTheme.t("移除"), "danger", () -> runMcpAction("remove", m.name())));
            }
            row.addView(acts, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));
            if (m.user() || m.disabled()) row.setOnLongClickListener(v -> { openMcpEdit(m.name()); return true; });
        }
        return row;
    }

    private void runMcpAction(String action, String name) {
        if (!mcpBusy.add(name)) return;
        renderMcp();
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.mcpAction(page.appCtx, action, name); page.postUi(() -> {
            mcpBusy.remove(name); page.toast(r.ok() ? NativeTheme.t("完成") : NativeTheme.f("失败：{0}", r.message()));
            if (r.ok()) page.onMutated("/api/ext/mcp/" + action); loadMcp();
        }); }, () -> { mcpBusy.remove(name); renderMcp(); });
    }

    private void openMcpEdit(String name) {
        if (mcpSaving) return;
        final int seq = ++mcpEditSeq;
        page.runIo(() -> { NativeExtClient.McpDetailResult r = NativeExtClient.fetchMcpDetail(page.appCtx, name); page.postUi(() -> {
            if (seq != mcpEditSeq || !page.visible || mcpSaving) return;
            if (!r.ok() || r.detail() == null) { page.toast(NativeTheme.f("打不开编辑：{0}", r.error())); return; }
            openMcpFormDialog(r.detail());
        }); }, null);
    }

    private void openMcpFormDialog(ExtManageModels.McpDetail editing) {
        NativeTheme t = page.theme; Context ctx = page.getContext(); boolean isEdit = editing != null;
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(ctx, t, isEdit ? (NativeTheme.t("编辑") + " · " + editing.name()) : NativeTheme.t("添加 MCP 服务器"));
        LinearLayout b = d.body();

        final String[] curTr = { isEdit ? editing.transport() : "stdio" };
        final Set<String> dropEnv = new LinkedHashSet<>(), dropHdr = new LinkedHashSet<>();

        if (isEdit) ExtPageView.addLine(b, t, 12f, t.okColor, NativeTheme.f("正在编辑 {0}：留空 = 保留原值，点 × 删掉，填新的替换", editing.name()), 0);
        FormControlsKit.SegmentedBar trBar = new FormControlsKit.SegmentedBar(ctx, t);
        trBar.setOptions(new String[] { "stdio", "http", "sse" }, new String[] { "stdio", "http", "sse" });
        trBar.setSelected(curTr[0]);
        b.addView(trBar, ExtPageView.llp(MP, WC, 0, t.dp(isEdit ? 8 : 0), 0, 0));

        EditText nameEt = ExtPageView.styledEdit(ctx, t, NativeTheme.t("名字（字母、数字、- _ .）"), true, 1);
        EditText targetEt = ExtPageView.styledEdit(ctx, t, NativeTheme.t("命令（stdio）或网址（http / sse）"), true, 1);
        PageShellKit.BannerView ipBanner = new PageShellKit.BannerView(ctx, t, "info", ""); ipBanner.setVisibility(View.GONE);
        EditText envEt = ExtPageView.styledEdit(ctx, t, "", true, 3);
        LinearLayout curSecretsBox = ExtPageView.vBox(ctx); curSecretsBox.setVisibility(View.GONE);
        TextView errTv = ExtPageView.addLine(b, t, 12f, t.errColor, "", 0); errTv.setVisibility(View.GONE); b.removeView(errTv);

        b.addView(nameEt, ExtPageView.llp(MP, WC, 0, t.dp(10), 0, 0));
        b.addView(targetEt, ExtPageView.llp(MP, WC, 0, t.dp(8), 0, 0));
        b.addView(ipBanner, ExtPageView.llp(MP, WC, 0, t.dp(8), 0, 0));
        b.addView(envEt, ExtPageView.llp(MP, WC, 0, t.dp(8), 0, 0));
        b.addView(curSecretsBox, ExtPageView.llp(MP, WC, 0, t.dp(8), 0, 0));
        b.addView(errTv, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));

        if (isEdit) { nameEt.setText(editing.name()); targetEt.setText(editing.target()); }
        Runnable syncHints = () -> {
            boolean stdio = "stdio".equals(curTr[0]);
            envEt.setHint(stdio ? NativeTheme.t("环境变量，可选，用逗号分隔（KEY=值）") : NativeTheme.t("请求头，可选，用逗号分隔（Header: 值），例如 Authorization: Bearer 你的令牌"));
            if (stdio) { ipBanner.setVisibility(View.GONE); return; }
            boolean lan = ExtManageModels.isPrivateOrLanUrl(textOf(targetEt));
            ipBanner.setBanner(lan ? "warn" : "info", lan
                ? NativeTheme.t("这像是一个局域网地址：服务器在本机的话，请改成 http://127.0.0.1:端口，局域网 IP 一变就断连")
                : NativeTheme.t("服务器在本机就填 http://127.0.0.1:端口 最稳；局域网 IP 会随网络切换而变化，导致断连"));
            ipBanner.setVisibility(View.VISIBLE);
        };
        trBar.setOnSelect(id -> { curTr[0] = id; syncHints.run(); });
        targetEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b2, int c) {}
            @Override public void afterTextChanged(Editable s) { syncHints.run(); }
        });
        syncHints.run();

        if (isEdit) renderSecretChips(ctx, t, curSecretsBox, editing, dropEnv, dropHdr);

        d.addFooterButton(NativeTheme.t("取消"), "ghost", d::dismiss);
        TextView submitBtn = d.addFooterButton(isEdit ? NativeTheme.t("保存修改") : NativeTheme.t("添加"), "primary", null);
        submitBtn.setOnClickListener(v -> {
            if (mcpSaving) return;
            String nm = textOf(nameEt).trim(), tg = textOf(targetEt).trim(), tr = curTr[0];
            ExtManageModels.ParsedKv kv = ExtManageModels.parseEnvOrHeaders(textOf(envEt));
            ExtManageModels.McpValidation val = ExtManageModels.validateMcpForm(nm, tr, tg, kv);
            if (!val.ok()) {
                String msg = val.errorArg().isEmpty() ? NativeTheme.t(val.errorKey()) : NativeTheme.f(val.errorKey(), val.errorArg());
                errTv.setText(msg); errTv.setVisibility(View.VISIBLE); return;
            }
            errTv.setVisibility(View.GONE);
            Runnable doSubmit = () -> submitMcpForm(d, submitBtn, errTv, isEdit ? editing.name() : null, nm, tr, tg, kv, dropEnv, dropHdr);
            if (isEdit) {
                List<String> dropped = ExtManageModels.droppedHeadersOnStdioSwitch(tr, editing.headerNames(), dropHdr);
                if (!dropped.isEmpty()) { showSubConfirm(NativeTheme.t("保存修改"), NativeTheme.f("stdio 不保存请求头：{0} 会被丢掉，继续吗？", ExtPageView.joinList(dropped)), NativeTheme.t("继续"), doSubmit); return; }
            }
            doSubmit.run();
        });
        page.showDialog(d);
    }

    private void renderSecretChips(Context ctx, NativeTheme t, LinearLayout box, ExtManageModels.McpDetail ed, Set<String> dropEnv, Set<String> dropHdr) {
        box.removeAllViews();
        List<String> keepHdr = ExtManageModels.remainingKeys(ed.headerNames(), dropHdr);
        List<String> keepEnv = ExtManageModels.remainingKeys(ed.envNames(), dropEnv);
        if (keepHdr.isEmpty() && keepEnv.isEmpty()) { box.setVisibility(View.GONE); return; }
        box.setVisibility(View.VISIBLE);
        if (!keepHdr.isEmpty()) addSecretGroup(ctx, t, box, NativeTheme.t("现有请求头"), keepHdr, k -> { dropHdr.add(k); renderSecretChips(ctx, t, box, ed, dropEnv, dropHdr); });
        if (!keepEnv.isEmpty()) addSecretGroup(ctx, t, box, NativeTheme.t("现有环境变量"), keepEnv, k -> { dropEnv.add(k); renderSecretChips(ctx, t, box, ed, dropEnv, dropHdr); });
    }

    private static void addSecretGroup(Context ctx, NativeTheme t, LinearLayout host, String label, List<String> keys, java.util.function.Consumer<String> onDrop) {
        ExtPageView.addLine(host, t, 11.5f, t.tokens.fg3Decor, label + "：", 4);
        ExtPageView.WrapRow row = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6));
        for (String k : keys) {
            TextView chip = ExtPageView.tv(ctx, t, 12f, false, t.fgSub, k + " ×");
            chip.setTypeface(t.monoTypeface); chip.setClickable(true); chip.setFocusable(true);
            GradientDrawable gd = new GradientDrawable(); gd.setColor(t.tokens.bg3);
            gd.setCornerRadius(t.dpF(SkinPageMetrics.chipCornerDp(t.tokens.rules)));
            gd.setStroke(t.borderPx(1f), t.tokens.rules.isHardEdge() ? t.fg : t.border);
            chip.setBackground(gd); chip.setPadding(t.dp(9), t.dp(4), t.dp(9), t.dp(4));
            chip.setContentDescription(NativeTheme.t("从配置里删掉") + " " + k);
            chip.setOnClickListener(v -> onDrop.accept(k)); row.addView(chip);
        }
        host.addView(row, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));
    }

    private void submitMcpForm(FormControlsKit.GoldenDialog d, TextView btn, TextView errTv, String origName, String newName, String tr, String target, ExtManageModels.ParsedKv kv, Set<String> dropEnv, Set<String> dropHdr) {
        boolean isEdit = origName != null;
        Map<String, Object> payload = isEdit
            ? ExtManageModels.buildEditMcpPayload(origName, newName, tr, target, kv, dropEnv, dropHdr)
            : ExtManageModels.buildAddMcpPayload(newName, tr, target, kv);
        mcpSaving = true; btn.setEnabled(false); btn.setAlpha(0.45f);
        page.runIo(() -> {
            NativeExtClient.OpResult r = isEdit ? NativeExtClient.editMcp(page.appCtx, payload) : NativeExtClient.addMcp(page.appCtx, payload);
            page.postUi(() -> {
                mcpSaving = false; btn.setEnabled(true); btn.setAlpha(1f);
                if (!r.ok()) { String err = NativeTheme.f(isEdit ? "编辑失败：{0}" : "添加失败：{0}", r.message()); if (d.isShowing()) { errTv.setText(err); errTv.setVisibility(View.VISIBLE); } else page.toast(err); return; }
                if (d.isShowing()) d.dismiss(); page.toast(NativeTheme.f(isEdit ? "已保存修改 {0}" : "已添加 {0}", newName));
                page.onMutated(isEdit ? "/api/ext/mcp/edit" : "/api/ext/mcp/add"); loadMcp();
            });
        }, () -> { mcpSaving = false; btn.setEnabled(true); btn.setAlpha(1f); });
    }

    private void showSubConfirm(String title, String message, String okLabel, Runnable onOk) {
        dismissSubConfirm();
        FormControlsKit.GoldenDialog cd = new FormControlsKit.GoldenDialog(page.getContext(), page.theme, title);
        TextView msg = ExtPageView.tv(page.getContext(), page.theme, 14f, false, page.theme.fgSub, message);
        msg.setLineSpacing(page.theme.dpF(3f), 1f); cd.body().addView(msg, new LinearLayout.LayoutParams(MP, WC));
        cd.addFooterButton(NativeTheme.t("取消"), "ghost", cd::dismiss);
        cd.addFooterButton(okLabel, "danger", () -> { cd.dismiss(); onOk.run(); });
        subConfirmDialog = cd; cd.setOnDismiss(() -> { if (subConfirmDialog == cd) subConfirmDialog = null; }); cd.show();
    }
    private void dismissSubConfirm() { FormControlsKit.GoldenDialog cd = subConfirmDialog; subConfirmDialog = null; if (cd != null) try { if (cd.isShowing()) cd.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    private static String textOf(EditText et) { return et.getText() == null ? "" : et.getText().toString(); }
}
