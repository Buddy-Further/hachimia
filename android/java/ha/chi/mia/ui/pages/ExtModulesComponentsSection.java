package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ExtCoreModels;
import ha.chi.mia.ui.net.NativeExtClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 扩展页「工具包模块」「可选组件」与「GitHub CLI 设备码认证」分区（≤ 450 行）。 */
final class ExtModulesComponentsSection {
    private static final int MP = ExtPageView.MP, WC = ExtPageView.WC;

    private final ExtPageView page;
    private final LinearLayout modRoot, compRoot, compListBox, ghStandaloneRoot, ghStandaloneBox;
    private final PageShellKit.SectionHeader modHeader, compHeader, ghHeader;
    private final PageShellKit.CardList modList, ghStandaloneCard;
    private final PageShellKit.FilterChipStrip compFilterStrip; private final PageShellKit.BannerView compWarnBanner;
    private final Set<String> modExpanded = new HashSet<>(), compExpanded = new HashSet<>(), modBusy = new HashSet<>(), compBusy = new HashSet<>(), compRemoving = new HashSet<>();
    private ExtCoreModels.ModulesResponse modData = ExtCoreModels.ModulesResponse.UNSUPPORTED;
    private ExtCoreModels.ComponentsResponse compData = ExtCoreModels.ComponentsResponse.UNSUPPORTED;
    private ExtCoreModels.GhAuthState ghState = ExtCoreModels.GhAuthState.NOT_INSTALLED;
    private Set<String> modOff = Set.of(), compOff = Set.of();
    private List<PageShellKit.FilterChipStrip.ChipSpec> lastCompChips = List.of();
    private String compFilter = ""; private int modSeq, compSeq, ghSeq, renderEpoch; private long ghLastAt;
    private boolean modHasItems, modMoving, modTouched, compHasItems, compMoving, ghPolling, ghBusy;
    private LinearLayout inlineGhBox; private List<Object> lastModKey, lastCompKey;

    ExtModulesComponentsSection(Context ctx, NativeTheme t, ExtPageView page) {
        this.page = page;
        modRoot = ExtPageView.vBox(ctx); modRoot.setVisibility(View.GONE);
        modHeader = new PageShellKit.SectionHeader(ctx, t, "ic_layers", t.accent, "", ""); modList = new PageShellKit.CardList(ctx, t);
        modRoot.addView(modHeader); modRoot.addView(modList, new LinearLayout.LayoutParams(MP, WC));
        compRoot = ExtPageView.vBox(ctx); compRoot.setVisibility(View.GONE);
        compHeader = new PageShellKit.SectionHeader(ctx, t, "ic_cube", 0xFF2F6AA8, "", "");
        compWarnBanner = new PageShellKit.BannerView(ctx, t, "err", ""); compWarnBanner.setVisibility(View.GONE);
        compFilterStrip = new PageShellKit.FilterChipStrip(ctx, t); compFilterStrip.setVisibility(View.GONE); compFilterStrip.setOnSelect(id -> { compFilter = id == null ? "" : id; renderComponents(); });
        compListBox = ExtPageView.vBox(ctx);
        compRoot.addView(compHeader); compRoot.addView(compWarnBanner, ExtPageView.llp(MP, WC, 0, 0, 0, t.dp(8)));
        compRoot.addView(compFilterStrip, ExtPageView.llp(MP, WC, 0, 0, 0, t.dp(10))); compRoot.addView(compListBox, new LinearLayout.LayoutParams(MP, WC));
        ghStandaloneRoot = ExtPageView.vBox(ctx); ghStandaloneRoot.setVisibility(View.GONE);
        ghHeader = new PageShellKit.SectionHeader(ctx, t, "ic_github", t.fg, "GitHub", null);
        ghStandaloneCard = new PageShellKit.CardList(ctx, t); ghStandaloneBox = ExtPageView.vBox(ctx); ghStandaloneCard.addRow(ghStandaloneBox);
        ghStandaloneRoot.addView(ghHeader); ghStandaloneRoot.addView(ghStandaloneCard, new LinearLayout.LayoutParams(MP, WC));
        syncStaticCopy();
    }

    LinearLayout modulesRoot() { return modRoot; } LinearLayout componentsRoot() { return compRoot; } LinearLayout ghStandaloneRoot() { return ghStandaloneRoot; }
    boolean modulesVisible() { return modRoot.getVisibility() == View.VISIBLE; } boolean componentsVisible() { return compRoot.getVisibility() == View.VISIBLE; }
    int modulesCount() { return modData.active() ? modData.items().size() : -1; } int componentsCount() { return compData.supported() ? compData.items().size() : -1; }
    ExtCoreModels.StorageSummary storageSummary() { return ExtCoreModels.StorageSummary.compute(modData, compData); }
    void loadAllOnEnter() { loadModules(); loadComponents(60, false); } void onLeave() { modSeq++; compSeq++; ghSeq++; }
    void resumeActivePolls() {
        if (!page.visible || page.destroyed) return;
        if (modMoving) page.schedulePoll("mod", ExtCoreModels.MOD_POLL_MS, this::loadModules);
        long cd = ExtCoreModels.nextComponentPollDelayMs(compMoving, false, compData.refreshing()); if (cd > 0L) page.schedulePoll("comp", cd, () -> loadComponents(0, false));
        if (ghPolling && activeGhBox() != null) page.schedulePoll("gh", ExtCoreModels.GH_POLL_MS, () -> loadGhAuth(false));
    }
    void onLanguageChanged() { renderEpoch++; syncStaticCopy(); renderModules(); renderComponents(); renderGhCard(); }
    void applyTheme(NativeTheme t) {
        renderEpoch++; modHeader.setIcon("ic_layers", t.accent); modHeader.applyTheme(t); modList.applyTheme(t);
        compHeader.setIcon("ic_cube", 0xFF2F6AA8); compHeader.applyTheme(t); compWarnBanner.applyTheme(t); compFilterStrip.applyTheme(t);
        ghHeader.setIcon("ic_github", t.fg); ghHeader.applyTheme(t); ghStandaloneCard.applyTheme(t);
        renderModules(); renderComponents(); renderGhCard();
    }
    private void syncStaticCopy() {
        modHeader.setTitle(NativeTheme.t("工具包模块")); modHeader.setSubtitle(NativeTheme.t("开发工具包按用途拆成模块，用得上的才装。基础模块必装；共享运行库跟着用它的模块自动装卸。"));
        compHeader.setTitle(NativeTheme.t("可选组件")); compHeader.setSubtitle(NativeTheme.t("体积大的工具不随应用安装；卸载只删组件自己的文件。带盾牌的是在真机上验证过这一版工具包的。"));
        compHeader.setAction(NativeTheme.t("检查更新"), () -> loadComponents(1, true));
    }

    void loadModules() {
        page.cancelPoll("mod"); if (!page.visible || page.destroyed) return;
        final int seq = ++modSeq;
        page.runIo(() -> { NativeExtClient.ModulesResult r = NativeExtClient.fetchModules(page.appCtx); page.postUi(() -> {
            if (seq != modSeq || !page.visible) return;
            if (!r.ok() || r.data() == null) { if (modHasItems && modMoving) page.schedulePoll("mod", ExtCoreModels.MOD_POLL_MS, this::loadModules); return; }
            modOff = r.off().mod(); modData = r.data();
            if (!modData.active()) { modHasItems = false; modMoving = false; lastModKey = null; modRoot.setVisibility(View.GONE); page.syncSummaryAndChrome(); return; }
            modHasItems = true; modRoot.setVisibility(View.VISIBLE); renderModules(); page.syncSummaryAndChrome();
            if (modMoving) page.schedulePoll("mod", ExtCoreModels.MOD_POLL_MS, this::loadModules); else if (modTouched) { modTouched = false; loadComponents(0, false); }
        }); }, null);
    }
    private List<Object> modKey() { return List.of(modData.active(), modData.snapshot(), modData.items(), modOff, Set.copyOf(modBusy), Set.copyOf(modExpanded), renderEpoch); }
    private void renderModules() {
        if (!modData.active()) { modList.clearRows(); lastModKey = null; modMoving = false; return; }
        List<ExtCoreModels.ModuleItem> all = modData.items();
        modMoving = false; for (ExtCoreModels.ModuleItem m : all) if (m.isBusy()) { modMoving = true; break; }
        List<Object> key = modKey(); if (key.equals(lastModKey)) return;
        lastModKey = key; modList.clearRows(); NativeTheme t = page.theme; Context ctx = page.getContext(); boolean zh = page.isZh();
        Map<String, ExtCoreModels.ModuleItem> byId = new LinkedHashMap<>(all.size()); for (ExtCoreModels.ModuleItem m : all) byId.put(m.id(), m);
        for (ExtCoreModels.ModuleItem m : all) modList.addRow(buildModRow(ctx, t, m, all, byId, zh));
    }

    private View buildModRow(Context ctx, NativeTheme t, ExtCoreModels.ModuleItem m, List<ExtCoreModels.ModuleItem> all, Map<String, ExtCoreModels.ModuleItem> byId, boolean zh) {
        LinearLayout row = ExtPageView.vBox(ctx); row.setPadding(0, t.dp(11), 0, t.dp(11));
        LinearLayout top = ExtPageView.hBox(ctx); top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = ExtPageView.vBox(ctx);
        ExtPageView.WrapRow titleRow = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(4));
        titleRow.addView(ExtPageView.tv(ctx, t, 14.5f, true, t.fg, m.displayLabel(zh)));
        if (m.required()) titleRow.addView(new PageShellKit.StatusPill(ctx, t, "neutral", NativeTheme.t("必装"), false));
        else if ("shared".equals(m.kind())) titleRow.addView(new PageShellKit.StatusPill(ctx, t, "neutral", NativeTheme.t("共享运行库"), false));
        else if ("ok".equals(m.state()) && modOff.contains(m.id())) titleRow.addView(new PageShellKit.StatusPill(ctx, t, "warn", NativeTheme.t("已停用"), false));
        left.addView(titleRow, new LinearLayout.LayoutParams(MP, WC));
        if (!m.keyCmds().isEmpty()) {
            TextView sub = ExtPageView.addLine(left, t, 12f, t.tokens.fg3Decor, String.join(" ", m.keyCmds()), 2);
            sub.setTypeface(t.monoTypeface); sub.setMaxLines(1); sub.setEllipsize(TextUtils.TruncateAt.END);
        }
        top.addView(left, new LinearLayout.LayoutParams(0, WC, 1f));
        List<ExtCoreModels.ModuleItem> chain = ("absent".equals(m.state()) || "error".equals(m.state())) ? ExtCoreModels.resolveInstallChain(all, m.id()) : List.of();
        long showBytes = "ok".equals(m.state()) ? m.installed() : (chain.isEmpty() ? m.download() : ExtCoreModels.chainDownloadBytes(chain));
        TextView sz = ExtPageView.tv(ctx, t, 12f, false, t.tokens.fg3Decor, ExtCoreModels.formatMb(showBytes));
        sz.setTypeface(t.monoTypeface); sz.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        top.addView(sz, ExtPageView.llp(WC, WC, t.dp(8), 0, 0, 0)); row.addView(top, new LinearLayout.LayoutParams(MP, WC));

        ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6)); boolean dis = modBusy.contains(m.id()); String st = modStateLabel(m.state());
        if (m.required() || "shared".equals(m.kind())) acts.addView(new PageShellKit.StatusPill(ctx, t, "ok".equals(m.state()) ? "ok" : "neutral", "ok".equals(m.state()) ? NativeTheme.t("已装") : st, true));
        else if ("absent".equals(m.state()) || "error".equals(m.state())) {
            if ("error".equals(m.state())) acts.addView(new PageShellKit.StatusPill(ctx, t, "err", st, true));
            ExtPageView.addActBtn(acts, ctx, t, "error".equals(m.state()) ? NativeTheme.t("重试") : NativeTheme.t("安装"), "primary", !dis, () -> onModInstall(m, chain, zh));
        } else if (m.isBusy()) {
            acts.addView(new PageShellKit.StatusPill(ctx, t, "warn", st, true));
            if ("downloading".equals(m.state()) || "verifying".equals(m.state())) ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("取消"), "ghost", !dis, () -> runModAction(m.id(), "cancel"));
        } else if ("ok".equals(m.state())) {
            boolean isOff = modOff.contains(m.id());
            ExtPageView.addActBtn(acts, ctx, t, isOff ? NativeTheme.t("启用") : NativeTheme.t("停用"), "ghost", !dis, () -> toggleOff("mod", m.id(), isOff));
            ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("卸载"), "ghost", !dis, () -> onModRemove(m, all, zh));
        }
        row.addView(acts, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));
        if (m.progress() != null && m.progress().total() > 0L) {
            ExtCoreModels.ModProgress pr = m.progress();
            ExtPageView.BarStrip bar = new ExtPageView.BarStrip(ctx); bar.cfg((float) pr.done() / Math.max(1L, pr.total()), 0f, t.divider, t.accent, 0, t.dpF(t.tokens.rules.cornerOrZeroDp(2f)));
            row.addView(bar, ExtPageView.llp(MP, t.dp(4), 0, t.dp(6), 0, 0));
            String cur = (!pr.current().isEmpty() && !pr.current().equals(m.id())) ? ((byId.containsKey(pr.current()) ? byId.get(pr.current()).displayLabel(zh) : pr.current()) + " · ") : "";
            String via = pr.via().isEmpty() ? "" : (" · " + NativeTheme.f("来自 {0}", pr.via()));
            ExtPageView.addLine(row, t, 11.5f, t.tokens.fg3Decor, cur + ExtCoreModels.formatMb(pr.done()) + " / " + ExtCoreModels.formatMb(pr.total()) + via, 3);
        }
        if (!m.error().isEmpty()) ExtPageView.addLine(row, t, 12f, t.errColor, m.error(), 4);

        LinearLayout more = buildModDetail(ctx, t, m, all, byId, zh);
        more.setVisibility(modExpanded.contains(m.id()) ? View.VISIBLE : View.GONE);
        row.addView(more, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));
        row.setClickable(true); row.setOnClickListener(v -> { boolean op = !modExpanded.remove(m.id()); if (op) modExpanded.add(m.id()); more.setVisibility(op ? View.VISIBLE : View.GONE); if (lastModKey != null) lastModKey = modKey(); });
        return row;
    }

    private LinearLayout buildModDetail(Context ctx, NativeTheme t, ExtCoreModels.ModuleItem m, List<ExtCoreModels.ModuleItem> all, Map<String, ExtCoreModels.ModuleItem> byId, boolean zh) {
        LinearLayout d = ExtPageView.vBox(ctx);
        String desc = m.desc().pick(zh); if (!desc.isEmpty()) ExtPageView.addLine(d, t, 12.5f, t.fgSub, desc, 0);
        if (!m.uses().isEmpty()) { List<String> ul = new ArrayList<>(); for (String u : m.uses()) ul.add(modUseLabel(u)); ExtPageView.addLine(d, t, 12f, t.tokens.fg3Decor, NativeTheme.f("App 里用到它的：{0}", ExtPageView.joinList(ul)), 3); }
        List<String> deps = new ArrayList<>(); for (String id : m.deps()) { ExtCoreModels.ModuleItem dm = byId.get(id); if (dm != null && !dm.required()) deps.add(dm.displayLabel(zh)); }
        if (!deps.isEmpty()) ExtPageView.addLine(d, t, 12f, t.tokens.fg3Decor, NativeTheme.f("依赖：{0}", ExtPageView.joinList(deps)), 3);
        if ("shared".equals(m.kind()) && !m.users().isEmpty()) { List<String> us = new ArrayList<>(); for (String uid : m.users()) us.add(byId.containsKey(uid) ? byId.get(uid).displayLabel(zh) : uid); ExtPageView.addLine(d, t, 12f, t.tokens.fg3Decor, NativeTheme.f("给这些模块用：{0}", ExtPageView.joinList(us)), 3); }
        List<String> used = ExtCoreModels.resolveModUsedByLabels(m, all, zh);
        if (!used.isEmpty()) ExtPageView.addLine(d, t, 12f, t.tokens.fg3Decor, NativeTheme.f("正在用它的：{0}", ExtPageView.joinList(used)), 3);
        String meta = "ok".equals(m.state()) ? NativeTheme.f("占用 {0}", ExtCoreModels.formatMb(m.installed())) : NativeTheme.f("下载约 {0}，装好后约 {1}", ExtCoreModels.formatMb(m.download()), ExtCoreModels.formatMb(m.installed()));
        ExtPageView.addLine(d, t, 12f, t.tokens.fg3Decor, meta + " · " + NativeTheme.f("{0} 个命令、{1} 个包", m.commands().size(), m.packages().size()), 3);
        if (!m.commands().isEmpty()) ExtPageView.addLine(d, t, 11.5f, t.tokens.fg3Decor, NativeTheme.t("主要命令：") + " " + String.join(" ", m.commands()), 3).setTypeface(t.monoTypeface);
        if (!modData.snapshot().isEmpty()) ExtPageView.addLine(d, t, 11.5f, t.tokens.fg3Decor, NativeTheme.f("来源：Termux 官方仓库 · 快照 {0}", modData.snapshot()), 3);
        return d;
    }

    private void onModInstall(ExtCoreModels.ModuleItem m, List<ExtCoreModels.ModuleItem> chain, boolean zh) {
        if (chain.size() > 1) {
            List<String> names = new ArrayList<>(chain.size()); for (ExtCoreModels.ModuleItem it : chain) names.add(it.displayLabel(zh));
            page.showConfirm(NativeTheme.t("安装"), NativeTheme.f("会一起装上：{0}。继续？", ExtPageView.joinList(names)), NativeTheme.t("安装"), "primary", () -> runModAction(m.id(), "install"));
        } else runModAction(m.id(), "install");
    }
    private void onModRemove(ExtCoreModels.ModuleItem m, List<ExtCoreModels.ModuleItem> all, boolean zh) {
        List<String> used = ExtCoreModels.resolveModUsedByLabels(m, all, zh);
        if (!used.isEmpty()) { page.toast(NativeTheme.f("{0} 要用它，先卸载那些", ExtPageView.joinList(used))); return; }
        page.showConfirm(NativeTheme.t("卸载"), NativeTheme.t("卸载这个模块？它的命令会从工具包里删掉，别的模块和组件还在用的文件会留下。以后可以随时再装。"), NativeTheme.t("卸载"), "danger", () -> runModAction(m.id(), "remove"));
    }
    private void runModAction(String id, String action) {
        if (!modBusy.add(id)) return;
        renderModules();
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.moduleAction(page.appCtx, action, id); page.postUi(() -> {
            modBusy.remove(id); if (!r.ok()) page.toast(r.message()); else { modTouched = true; page.onMutated("/api/devkit/modules/" + action); }
            page.schedulePoll("mod", 300L, this::loadModules);
        }); }, () -> { modBusy.remove(id); renderModules(); });
    }
    void loadComponents(int refreshParam, boolean showToast) {
        page.cancelPoll("comp"); if (!page.visible || page.destroyed) return;
        final int seq = ++compSeq;
        page.runIo(() -> { NativeExtClient.ComponentsResult r = NativeExtClient.fetchComponents(page.appCtx, refreshParam); page.postUi(() -> {
            if (seq != compSeq || !page.visible) return;
            boolean netErr = !r.ok() || r.data() == null;
            if (netErr && compHasItems) { if (refreshParam != 1 || compMoving) page.schedulePoll("comp", 1500L, () -> loadComponents(0, false)); if (showToast) page.toast(NativeTheme.f("组件清单取不到：{0}", r.error())); return; }
            compData = netErr ? new ExtCoreModels.ComponentsResponse(true, "", r.error(), false, false, List.of()) : r.data(); compOff = r.off().comp();
            if (!compData.supported()) { compHasItems = false; compMoving = false; inlineGhBox = null; lastCompKey = null; compRoot.setVisibility(View.GONE); page.syncSummaryAndChrome(); loadGhStandalone(); return; }
            ghStandaloneRoot.setVisibility(View.GONE); compRoot.setVisibility(View.VISIBLE);
            if (!compData.items().isEmpty()) compHasItems = true; else if (compData.indexError().isEmpty()) compHasItems = false;
            boolean hadGh = inlineGhBox != null; renderComponents(); page.syncSummaryAndChrome();
            if (inlineGhBox != null && (refreshParam == 1 || (hadGh && !ghPolling))) loadGhAuth(refreshParam == 1);
            if (showToast) page.toast(compData.indexError().isEmpty() ? NativeTheme.t("已检查组件更新") : NativeTheme.f("组件清单取不到：{0}", compData.indexError()));
            long delay = ExtCoreModels.nextComponentPollDelayMs(compMoving, netErr, compData.refreshing());
            if (delay > 0L) page.schedulePoll("comp", delay, () -> loadComponents(0, false));
        }); }, null);
    }

    private List<Object> compKey() { return List.of(compData.supported(), compData.allowUnsigned(), compData.indexError(), compData.items(), compOff, Set.copyOf(compBusy), Set.copyOf(compRemoving), compFilter, Set.copyOf(compExpanded), renderEpoch); }
    private void ensureGhPoll(boolean hadGh) { if (inlineGhBox == null) return; if (!hadGh) loadGhAuth(ghPolling); else if (ghPolling && !page.hasPoll("gh")) page.schedulePoll("gh", ExtCoreModels.GH_POLL_MS, () -> loadGhAuth(false)); }
    private void renderComponents() {
        if (!compData.supported()) { compListBox.removeAllViews(); inlineGhBox = null; lastCompKey = null; compMoving = false; return; }
        List<ExtCoreModels.ComponentItem> all = compData.items();
        compMoving = !compRemoving.isEmpty(); for (ExtCoreModels.ComponentItem c : all) if (c.isBusy()) { compMoving = true; break; }
        if (compKey().equals(lastCompKey)) { ensureGhPoll(true); return; }
        boolean hadGh = inlineGhBox != null; compListBox.removeAllViews(); inlineGhBox = null;
        NativeTheme t = page.theme; Context ctx = page.getContext(); boolean zh = page.isZh();
        if (compData.allowUnsigned() || !compData.indexError().isEmpty()) {
            String msg = compData.allowUnsigned() ? NativeTheme.t("组件签名检查已关闭（网关带了测试开关启动）")
                : (all.isEmpty() ? NativeTheme.f("组件清单取不到：{0}", compData.indexError()) : NativeTheme.f("部分组件清单取不到：{0}", compData.indexError()));
            compWarnBanner.setBanner("err", msg); compWarnBanner.setVisibility(View.VISIBLE);
            compWarnBanner.setAction(compData.indexError().isEmpty() ? null : NativeTheme.t("重试"), compData.indexError().isEmpty() ? null : () -> loadComponents(1, false));
        } else compWarnBanner.setVisibility(View.GONE);
        Map<String, Integer> cats = new LinkedHashMap<>(); int inst = 0, upd = 0;
        for (ExtCoreModels.ComponentItem c : all) {
            String st = compRemoving.contains(c.id()) ? "removing" : c.state();
            if ("ok".equals(st) || "removing".equals(st)) inst++;
            if ("update".equals(st) || "outdated".equals(st) || "damaged".equals(st) || "error".equals(st)) upd++;
            cats.put("cat:" + c.effectiveCategory(), cats.getOrDefault("cat:" + c.effectiveCategory(), 0) + 1);
        }
        List<PageShellKit.FilterChipStrip.ChipSpec> specs = new ArrayList<>(); specs.add(new PageShellKit.FilterChipStrip.ChipSpec("", NativeTheme.t("全部"), all.size()));
        if (inst > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("inst", NativeTheme.t("已装"), inst));
        if (upd > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("upd", NativeTheme.t("要更新"), upd));
        for (String cat : ExtCoreModels.KNOWN_CATEGORIES) { Integer n = cats.get("cat:" + cat); if (n != null && n > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("cat:" + cat, catLabel(cat), n)); }
        compFilter = ExtPageView.applyFilterChips(compFilterStrip, specs, lastCompChips, compFilter);
        if (specs.size() > 2 || !compFilter.isEmpty()) lastCompChips = List.copyOf(specs);
        int shown = 0;
        for (ExtCoreModels.ComponentItem c : all) {
            String st = compRemoving.contains(c.id()) ? "removing" : c.state();
            if (!compFilter.isEmpty() && !("inst".equals(compFilter) ? ("ok".equals(st) || "removing".equals(st)) : ("upd".equals(compFilter) ? ("update".equals(st) || "outdated".equals(st) || "damaged".equals(st) || "error".equals(st)) : compFilter.equals("cat:" + c.effectiveCategory())))) continue;
            compListBox.addView(buildCompCard(ctx, t, c, st, zh), ExtPageView.llp(MP, WC, 0, shown++ == 0 ? 0 : t.dp(10), 0, 0));
        }
        if (shown == 0 && compData.indexError().isEmpty()) ExtPageView.addLine(compListBox, t, 12.5f, t.tokens.fg3Decor, NativeTheme.t("暂时没有可装的组件。"), 4);
        lastCompKey = compKey(); ensureGhPoll(hadGh);
    }

    private View buildCompCard(Context ctx, NativeTheme t, ExtCoreModels.ComponentItem c, String st, boolean zh) {
        boolean unsup = !c.unsupported().isEmpty(); String name = c.name().pick(zh); if (name.isEmpty()) name = c.id();
        LinearLayout card = ExtPageView.vBox(ctx); PageShellKit.applyCardChrome(card, t, new GradientDrawable(), new HardShadowDrawable(), 12, 12);
        card.setAlpha(unsup && !"ok".equals(st) && !"removing".equals(st) ? 0.55f : 1f);

        LinearLayout top = ExtPageView.hBox(ctx); top.setGravity(Gravity.TOP);
        FrameLayout icoBox = new FrameLayout(ctx); GradientDrawable icoBg = new GradientDrawable(); int tone = catColor(c.effectiveCategory());
        icoBg.setColor(SkinPageMetrics.sectionIconBgColor(t.tokens, tone)); icoBg.setCornerRadius(t.dpF(SkinPageMetrics.sectionIconCornerDp(t.tokens.rules))); icoBox.setBackground(icoBg);
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ThemeIcons.applyTo(iv, catIcon(c.effectiveCategory()), tone);
        icoBox.addView(iv, new FrameLayout.LayoutParams(t.dp(18), t.dp(18), Gravity.CENTER));
        top.addView(icoBox, ExtPageView.llp(t.dp(34), t.dp(34), 0, 0, t.dp(10), 0));
        LinearLayout mid = ExtPageView.vBox(ctx); mid.addView(ExtPageView.tv(ctx, t, 14.5f, true, t.fg, name));
        String ver = c.versionDisplay(), sz = ExtCoreModels.formatMb("ok".equals(st) ? c.installed() : c.bytes());
        ExtPageView.addLine(mid, t, 11.5f, t.tokens.fg3Decor, ver.isEmpty() ? sz : (ver + " · " + sz), 2).setTypeface(t.monoTypeface);
        top.addView(mid, new LinearLayout.LayoutParams(0, WC, 1f));
        if (c.verified()) { ImageView sh = new ImageView(ctx); sh.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ThemeIcons.applyTo(sh, "ic_shield_check", t.okColor); top.addView(sh, ExtPageView.llp(t.dp(18), t.dp(18), t.dp(6), 0, 0, 0)); }
        card.addView(top, new LinearLayout.LayoutParams(MP, WC));

        if (!c.error().isEmpty()) ExtPageView.addLine(card, t, 12f, t.errColor, c.error(), 6);
        List<ExtCoreModels.CompDep> miss = c.missingRequires();
        if (!miss.isEmpty() && !"ok".equals(st)) {
            List<String> mn = new ArrayList<>(miss.size()); for (ExtCoreModels.CompDep d : miss) { String dn = d.name().pick(zh); mn.add(dn.isEmpty() ? d.id() : dn); }
            ExtPageView.addLine(card, t, 12f, t.warnColor, NativeTheme.f("要先装：{0}", ExtPageView.joinList(mn)), 4);
        }
        if (c.progress() != null && c.progress().total() > 0L && !"removing".equals(st)) {
            ExtCoreModels.CompProgress pr = c.progress();
            ExtPageView.BarStrip bar = new ExtPageView.BarStrip(ctx); bar.cfg((float) pr.done() / Math.max(1L, pr.total()), 0f, t.divider, t.accent, 0, t.dpF(t.tokens.rules.cornerOrZeroDp(2f)));
            card.addView(bar, ExtPageView.llp(MP, t.dp(4), 0, t.dp(6), 0, 0));
            String amt = (pr.files() ? (pr.done() + " / " + pr.total() + " " + NativeTheme.t("个文件")) : (ExtCoreModels.formatMb(pr.done()) + " / " + ExtCoreModels.formatMb(pr.total()))) + (pr.via().isEmpty() ? "" : (" · " + NativeTheme.f("来自 {0}", pr.via())));
            ExtPageView.addLine(card, t, 11.5f, t.tokens.fg3Decor, amt, 3);
        }
        if ("gh".equals(c.id()) && "ok".equals(st)) { inlineGhBox = ExtPageView.vBox(ctx); inlineGhBox.setPadding(0, t.dp(8), 0, 0); card.addView(inlineGhBox, new LinearLayout.LayoutParams(MP, WC)); renderGhInto(inlineGhBox); }

        LinearLayout more = ExtPageView.vBox(ctx);
        String desc = c.desc().pick(zh); if (!desc.isEmpty()) ExtPageView.addLine(more, t, 12.5f, t.fgSub, desc, 0);
        if ("outdated".equals(st) && !c.available()) ExtPageView.addLine(more, t, 12f, t.warnColor, NativeTheme.t("工具包更新过，组件库里暂时没有适配当前工具包的版本；先更新工具包，或点「检查更新」重新拉一次清单。"), 3);
        if ("ok".equals(st) && !c.bin().isEmpty()) ExtPageView.addLine(more, t, 11.5f, t.tokens.fg3Decor, NativeTheme.t("命令：") + " " + String.join(" ", c.bin()), 3).setTypeface(t.monoTypeface);
        List<String> meta = new ArrayList<>();
        if (c.available() && !"ok".equals(st)) meta.add(NativeTheme.f("下载约 {0}，装好后约 {1}", ExtCoreModels.formatMb(c.bytes()), ExtCoreModels.formatMb(c.installed())));
        if ("community".equals(c.source())) meta.add(NativeTheme.t("社区")); if (!c.verified()) meta.add(NativeTheme.t("未经真机验证"));
        if (!c.license().isEmpty() && !"ok".equals(st)) meta.add(c.license());
        if (!meta.isEmpty()) ExtPageView.addLine(more, t, 11.5f, t.tokens.fg3Decor, String.join(" · ", meta), 3);
        if ((c.homepage().startsWith("https://") || c.homepage().startsWith("http://")) && !"ok".equals(st)) {
            TextView lk = ExtPageView.addLine(more, t, 12f, t.accent, c.homepage(), 3); lk.setClickable(true); lk.setOnClickListener(v -> { if (page.host != null) page.host.openExternalUrl(c.homepage()); });
        }
        more.setVisibility(compExpanded.contains(c.id()) ? View.VISIBLE : View.GONE); card.addView(more, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0));

        View div = new View(ctx); div.setBackgroundColor(t.divider); card.addView(div, ExtPageView.llp(MP, t.borderPx(1f), 0, t.dp(10), 0, t.dp(8)));
        ExtPageView.WrapRow foot = new ExtPageView.WrapRow(ctx, t.dp(8), t.dp(6));
        String dk = "ok".equals(st) ? "ok" : (("outdated".equals(st) || "damaged".equals(st) || "error".equals(st)) ? "err" : ("absent".equals(st) ? "neutral" : "warn"));
        foot.addView(new PageShellKit.StatusPill(ctx, t, dk, unsup && !"removing".equals(st) ? NativeTheme.t("mali".equals(c.gpuNeed()) ? "需要 Mali GPU" : "需要骁龙") : compShortStatus(c, st), true));
        addCompBtns(foot, ctx, t, c, st, name, miss.isEmpty(), zh);
        card.addView(foot, new LinearLayout.LayoutParams(MP, WC));
        card.setClickable(true); card.setOnClickListener(v -> { boolean op = !compExpanded.remove(c.id()); if (op) compExpanded.add(c.id()); more.setVisibility(op ? View.VISIBLE : View.GONE); if (lastCompKey != null) lastCompKey = compKey(); });
        return card;
    }

    private void addCompBtns(ExtPageView.WrapRow row, Context ctx, NativeTheme t, ExtCoreModels.ComponentItem c, String st, String name, boolean depsOk, boolean zh) {
        boolean busy = compBusy.contains(c.id()) || compRemoving.contains(c.id());
        if ("removing".equals(st)) row.addView(ExtPageView.tv(ctx, t, 11.5f, false, t.tokens.fg3Decor, NativeTheme.t("正在卸载，这一步不能取消，请等待完成")));
        else if (!c.unsupported().isEmpty() && !"ok".equals(st)) row.addView(ExtPageView.tv(ctx, t, 12f, false, t.tokens.fg3Decor, NativeTheme.t("本机用不了")));
        else if ("absent".equals(st) && c.available()) ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("安装") + " " + ExtCoreModels.formatMb(c.bytes()), "ghost", !busy && depsOk, () -> onCompInstall(c, name));
        else if ("downloading".equals(st) || "verifying".equals(st)) ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("取消"), "ghost", !busy, () -> runCompAction(c.id(), "cancel"));
        else if ("ok".equals(st)) {
            boolean isOff = compOff.contains(c.id());
            ExtPageView.addActBtn(row, ctx, t, isOff ? NativeTheme.t("启用") : NativeTheme.t("停用"), "ghost", !busy, () -> toggleOff("comp", c.id(), isOff));
            ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("卸载"), "ghost", !busy, () -> onCompRemove(c, name, zh));
        } else if ("update".equals(st) || "outdated".equals(st) || "damaged".equals(st) || "error".equals(st)) {
            if (c.available()) ExtPageView.addActBtn(row, ctx, t, "update".equals(st) ? NativeTheme.t("更新") : NativeTheme.t("重新安装"), "primary", !busy && depsOk, () -> onCompInstall(c, name));
            if (!c.installedVersion().isEmpty()) ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("卸载"), "ghost", !busy, () -> onCompRemove(c, name, zh));
            if ("outdated".equals(st) && !c.available()) ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("检查更新"), "ghost", !busy, () -> loadComponents(1, false));
        }
    }

    private void onCompInstall(ExtCoreModels.ComponentItem c, String name) {
        if (!c.verified()) page.showConfirm(NativeTheme.t("安装"), NativeTheme.f("{0} 还没人在真机上验证过，可能装不上或用不了。仍然安装？", name), NativeTheme.t("仍然安装"), "primary", () -> runCompAction(c.id(), "install"));
        else runCompAction(c.id(), "install");
    }
    private void runCompAction(String id, String action) {
        if (!compBusy.add(id)) return;
        renderComponents();
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.componentAction(page.appCtx, action, id); page.postUi(() -> { compBusy.remove(id); if (!r.ok()) page.toast(NativeTheme.f("失败：{0}", r.message())); else page.onMutated("/api/components/" + action); loadComponents(0, false); }); }, () -> { compBusy.remove(id); renderComponents(); });
    }
    private void onCompRemove(ExtCoreModels.ComponentItem c, String name, boolean zh) {
        if (compRemoving.contains(c.id())) return;
        if (!c.usedBy().isEmpty()) { List<String> us = new ArrayList<>(); for (ExtCoreModels.CompDep d : c.usedBy()) { String dn = d.name().pick(zh); us.add(dn.isEmpty() ? d.id() : dn); } page.toast(NativeTheme.f("{0} 要用它，先卸载那些组件", ExtPageView.joinList(us))); return; }
        page.showConfirm(NativeTheme.t("卸载"), NativeTheme.f("卸载组件 {0}？（你自己的文件不受影响）", name), NativeTheme.t("卸载"), "danger", () -> execCompRemove(c.id(), name));
    }
    private void execCompRemove(String id, String name) {
        if (!compRemoving.add(id)) return;
        renderComponents();
        page.runIo(() -> { NativeExtClient.CompRemoveResult r = NativeExtClient.removeComponent(page.appCtx, id); page.postUi(() -> {
            compRemoving.remove(id);
            if (!r.ok()) page.toast(NativeTheme.f("失败：{0}", r.error()));
            else {
                page.toast(NativeTheme.t("已卸载")); page.onMutated("/api/components/remove"); ExtCoreModels.PurgeInfo pi = r.purgeInfo();
                if (page.visible && !page.destroyed && !page.paused && pi != null && pi.bytes() > 0L) page.showConfirm(NativeTheme.t("立即清理"), NativeTheme.f("同时清理 {0} 残留的 {1} 运行缓存（{2}）？", name, ExtCoreModels.formatSize(pi.bytes()), pi.path()), NativeTheme.t("立即清理"), "danger", () ->
                    page.runIo(() -> { NativeExtClient.OpResult p = NativeExtClient.purgeComponent(page.appCtx, id); page.postUi(() -> { page.toast(p.ok() ? NativeTheme.t("运行数据已删除") : NativeTheme.f("失败：{0}", p.message())); if (p.ok()) { page.syncSummaryAndChrome(); loadModules(); } }); }, null));
            }
            loadComponents(0, false);
        }); }, () -> { compRemoving.remove(id); renderComponents(); });
    }
    private void toggleOff(String kind, String id, boolean on) {
        Set<String> busySet = "mod".equals(kind) ? modBusy : compBusy; if (!busySet.add(id)) return;
        if ("mod".equals(kind)) renderModules(); else renderComponents();
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.toggleExtOff(page.appCtx, kind, id, on); page.postUi(() -> {
            busySet.remove(id); page.toast(r.ok() ? (on ? NativeTheme.t("已启用") : (NativeTheme.t("已停用") + " · " + ExtPageView.offTip())) : NativeTheme.f("失败：{0}", r.message()));
            if (r.ok()) page.onMutated("/api/ext/off"); if ("comp".equals(kind)) { page.loadSkills(); loadComponents(0, false); } else loadModules();
        }); }, () -> { busySet.remove(id); if ("mod".equals(kind)) renderModules(); else renderComponents(); });
    }

    private void loadGhStandalone() {
        final int seq = ++ghSeq;
        page.runIo(() -> { NativeExtClient.GhAuthResult r = NativeExtClient.fetchGhAuth(page.appCtx); page.postUi(() -> {
            if (seq != ghSeq || !page.visible) return;
            if (!r.ok() || r.state() == null || !r.state().installed()) { ghStandaloneRoot.setVisibility(View.GONE); return; }
            ghState = r.state(); ghLastAt = System.currentTimeMillis(); ghStandaloneRoot.setVisibility(View.VISIBLE); renderGhInto(ghStandaloneBox); page.syncSummaryAndChrome();
            if (ghState.job() != null && ghState.job().isPolling()) { ghPolling = true; page.schedulePoll("gh", ExtCoreModels.GH_POLL_MS, () -> loadGhAuth(false)); }
        }); }, null);
    }
    void loadGhAuth(boolean force) {
        if (!page.visible || page.destroyed) return;
        page.cancelPoll("gh"); long now = System.currentTimeMillis();
        if (!force && !ghPolling && now - ghLastAt < ExtCoreModels.GH_THROTTLE_MS) return;
        final int seq = ++ghSeq; ghLastAt = now;
        page.runIo(() -> { NativeExtClient.GhAuthResult r = NativeExtClient.fetchGhAuth(page.appCtx); page.postUi(() -> {
            if (seq != ghSeq || !page.visible) return;
            boolean was = ghPolling;
            if (!r.ok() || r.state() == null) { if (was && activeGhBox() != null) page.schedulePoll("gh", ExtCoreModels.GH_POLL_MS, () -> loadGhAuth(false)); return; }
            ghState = r.state(); ExtCoreModels.GhJob job = ghState.job(); ghPolling = job != null && job.isPolling();
            if (was && job != null && "done".equals(job.state())) page.toast(Boolean.TRUE.equals(job.gitOk()) ? NativeTheme.t("GitHub 已登录，git 推送已配好") : NativeTheme.t("GitHub 已登录，但 git 凭据没配上，可在终端运行 gh auth setup-git"));
            renderGhCard(); if (ghPolling && activeGhBox() != null) page.schedulePoll("gh", ExtCoreModels.GH_POLL_MS, () -> loadGhAuth(false));
        }); }, null);
    }
    private LinearLayout activeGhBox() { return inlineGhBox != null ? inlineGhBox : (ghStandaloneRoot.getVisibility() == View.VISIBLE ? ghStandaloneBox : null); }
    private void renderGhCard() { LinearLayout box = activeGhBox(); if (box != null) renderGhInto(box); }
    private void renderGhInto(LinearLayout box) {
        box.removeAllViews(); NativeTheme t = page.theme; Context ctx = page.getContext();
        View sep = new View(ctx); sep.setBackgroundColor(t.divider); box.addView(sep, ExtPageView.llp(MP, t.borderPx(1f), 0, 0, 0, t.dp(8)));
        ExtCoreModels.GhJob j = ghState.job();
        if (j != null && "starting".equals(j.state())) {
            ExtPageView.addLine(box, t, 12.5f, t.fgSub, NativeTheme.t("正在向 GitHub 申请一次性码…"), 0);
            ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6)); ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("取消"), "ghost", !ghBusy, () -> runGhAction("cancel", ""));
            box.addView(acts, ExtPageView.llp(MP, WC, 0, t.dp(6), 0, 0)); return;
        }
        if (j != null && "waiting".equals(j.state())) {
            ExtPageView.addLine(box, t, 12.5f, t.fgSub, NativeTheme.t("在浏览器里输入这个一次性码，授权后这里会自动完成："), 0);
            TextView codeTv = ExtPageView.tv(ctx, t, 20f, true, t.fg, j.userCode()); codeTv.setTypeface(t.monoTypeface); codeTv.setLetterSpacing(0.12f); codeTv.setClickable(true);
            codeTv.setOnClickListener(v -> { if (page.host != null) page.host.copyText("GitHub", j.userCode()); });
            box.addView(codeTv, ExtPageView.llp(WC, WC, 0, t.dp(6), 0, t.dp(6)));
            ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6));
            ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("复制并打开浏览器"), "primary", !ghBusy, () -> { if (page.host != null) { page.host.copyText("GitHub", j.userCode()); String u = j.effectiveUrl(); if (!u.isEmpty()) page.host.openExternalUrl(u); } });
            ExtPageView.addActBtn(acts, ctx, t, NativeTheme.t("取消"), "ghost", !ghBusy, () -> runGhAction("cancel", ""));
            box.addView(acts, new LinearLayout.LayoutParams(MP, WC)); return;
        }
        List<ExtCoreModels.GhAccount> accs = ghState.accounts();
        if (accs.isEmpty()) ExtPageView.addLine(box, t, 12.5f, t.tokens.fg3Decor, NativeTheme.t("还没登录 GitHub。登录后 gh 和 git 推送都能用。"), 0);
        else for (ExtCoreModels.GhAccount a : accs) {
            ExtPageView.WrapRow row = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(4)); row.addView(ExtPageView.tv(ctx, t, 13f, true, t.fg, "@" + a.login()));
            if (a.active() && accs.size() > 1) row.addView(new PageShellKit.StatusPill(ctx, t, "acc", NativeTheme.t("当前"), false));
            if (!a.ok()) row.addView(new PageShellKit.StatusPill(ctx, t, "warn", NativeTheme.t("登录已失效"), false));
            if (!a.active()) ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("切换到这个"), "ghost", !ghBusy, () -> runGhAction("switch", a.login()));
            ExtPageView.addActBtn(row, ctx, t, NativeTheme.t("退出"), "ghost", !ghBusy, () -> page.showConfirm(NativeTheme.t("退出"), NativeTheme.f("退出 GitHub 账号 {0}？gh 会删掉它保存的令牌。", a.login()), NativeTheme.t("退出"), "danger", () -> runGhAction("logout", a.login())));
            box.addView(row, ExtPageView.llp(MP, WC, 0, t.dp(4), 0, 0));
        }
        if (j != null && "error".equals(j.state())) ExtPageView.addLine(box, t, 12f, t.errColor, "timeout".equals(j.error()) ? NativeTheme.t("一次性码过期了，重新登录吧") : NativeTheme.f("登录失败：{0}", j.error()), 4);
        if (!ghState.error().isEmpty()) ExtPageView.addLine(box, t, 12f, t.errColor, ghState.error(), 4);
        ExtPageView.WrapRow acts = new ExtPageView.WrapRow(ctx, t.dp(6), t.dp(6));
        ExtPageView.addActBtn(acts, ctx, t, accs.isEmpty() ? NativeTheme.t("登录 GitHub") : NativeTheme.t("再登录一个账号"), "primary", !ghBusy, () -> runGhAction("login", ""));
        box.addView(acts, ExtPageView.llp(MP, WC, 0, t.dp(8), 0, 0));
    }
    private void runGhAction(String action, String user) {
        if (ghBusy) return;
        ghBusy = true; renderGhCard();
        page.runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.ghAction(page.appCtx, action, user); page.postUi(() -> {
            ghBusy = false; if (!r.ok()) page.toast(NativeTheme.f("失败：{0}", r.message()));
            if ("login".equals(action) && r.ok()) ghPolling = true; loadGhAuth(true);
        }); }, () -> { ghBusy = false; renderGhCard(); });
    }

    private static String modStateLabel(String s) { return switch (s) { case "absent" -> NativeTheme.t("未安装"); case "downloading" -> NativeTheme.t("下载中"); case "verifying" -> NativeTheme.t("校验中"); case "installing" -> NativeTheme.t("正在装进工具包…"); case "removing" -> NativeTheme.t("正在卸载…"); case "ok" -> NativeTheme.t("已安装"); case "error" -> NativeTheme.t("安装失败"); default -> s; }; }
    private static String compShortStatus(ExtCoreModels.ComponentItem c, String st) {
        if ("outdated".equals(st) && !c.available()) return NativeTheme.t("工具包更新过，暂无适配版本");
        return switch (st) { case "ok" -> NativeTheme.t("已装"); case "update" -> NativeTheme.t("可更新"); case "absent" -> NativeTheme.t(c.available() ? "未装" : "暂无适配版本"); case "downloading" -> NativeTheme.t("下载中"); case "verifying" -> NativeTheme.t("校验中"); case "installing" -> NativeTheme.t("正在装进工具包…"); case "removing" -> NativeTheme.t("正在卸载…"); case "outdated" -> NativeTheme.t("工具包已更新，需要重新安装"); case "damaged" -> NativeTheme.t("安装不完整，需要重新安装"); case "error" -> NativeTheme.t("安装失败"); default -> st; };
    }
    private static String modUseLabel(String u) { return switch (u) { case "claude" -> NativeTheme.t("Antigravity CLI (agy) 本身"); case "git" -> NativeTheme.t("git 面板"); case "terminal" -> NativeTheme.t("终端"); case "shizuku" -> NativeTheme.t("Shizuku 一键启动（无线调试）"); case "search" -> NativeTheme.t("Claude 搜代码、看差异"); case "native-build" -> NativeTheme.t("编译原生程序"); case "apk" -> NativeTheme.t("打 APK"); case "usb-adb" -> NativeTheme.t("USB 调试"); case "gpu-components" -> NativeTheme.t("GPU 组件（Blender、浏览器等）"); case "media" -> NativeTheme.t("音视频处理"); case "docs" -> NativeTheme.t("排版、表格分析、图片处理"); default -> u; }; }
    private static String catLabel(String cat) { return switch (cat) { case "dev" -> NativeTheme.t("开发工具"); case "office" -> NativeTheme.t("文档办公"); case "media" -> NativeTheme.t("图像影音"); case "science" -> NativeTheme.t("科学计算"); case "eda" -> NativeTheme.t("电子设计"); case "cad" -> NativeTheme.t("3D 与建模"); case "ai" -> NativeTheme.t("AI 推理"); case "gpu" -> NativeTheme.t("GPU 与驱动"); case "net" -> NativeTheme.t("网络"); case "mcp" -> "MCP"; default -> NativeTheme.t("其他"); }; }
    private static int catColor(String cat) { return switch (cat) { case "gpu", "cad" -> 0xFFC96442; case "media" -> 0xFFB5532F; case "office", "net" -> 0xFF2F6AA8; case "science", "mcp" -> 0xFF7650C0; case "eda" -> 0xFF9A6A00; case "ai" -> 0xFF3D7A2A; default -> 0xFF5D594F; }; }
    private static String catIcon(String cat) { return switch (cat) { case "gpu", "cad" -> "ic_cube"; case "media" -> "ic_play"; case "office" -> "ic_file"; case "science" -> "ic_gauge"; case "eda" -> "ic_bolt"; case "ai" -> "ic_spark"; case "dev" -> "ic_wrench"; case "net" -> "ic_tool_web"; case "mcp" -> "ic_plug"; default -> "ic_puzzle"; }; }
}
