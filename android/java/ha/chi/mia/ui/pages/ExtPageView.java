package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.ExtCoreModels;
import ha.chi.mia.ui.net.NativeExtClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** 原生「扩展」整页（模块 / 组件 + GitHub 设备码 / 插件 / 指令 / 技能 / MCP；统一协调轮询暂停与销毁）。 */
public final class ExtPageView extends FrameLayout implements CenterPageView {
    static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String[] SEC_IDS = { "mod", "comp", "gh", "plugin", "ucmd", "skill", "mcp" };

    final Context appCtx; final CenterPageHost host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> { Thread th = new Thread(r, "hachimia-ext-page"); th.setDaemon(true); return th; });
    private final Map<String, Runnable> polls = new HashMap<>();
    private final PageShellKit.SubnavStrip subnav; private final View topDivider;
    private final SpyScrollView scrollView; private final PageShellKit.PageWrap pageWrap;
    private final LinearLayout storageBox, pluginRoot, skillRoot;
    private final GradientDrawable storageBg = new GradientDrawable(); private final HardShadowDrawable storageHard = new HardShadowDrawable();
    private final BarStrip storageBar; private final WrapRow storageLegend; private final TextView nextTurnTip;
    private final PageShellKit.SectionHeader pluginHeader, skillHeader;
    private final PageShellKit.FilterChipStrip pluginFilterStrip, skillFilterStrip;
    private final PageShellKit.CardList pluginList, skillList;
    private final ExtModulesComponentsSection modCompSec; private final ExtMcpCmdsSection mcpCmdsSec;
    private final View[] secViews = new View[7]; private final int[] secTops = new int[7];
    private final Set<String> pluginBusy = new HashSet<>(), skillBusy = new HashSet<>();
    NativeTheme theme; boolean visible, destroyed, paused; private boolean layoutHooked, skillImporting, winVisible = true;
    private int insetL, insetT, insetR, insetB, pluginSeq, skillSeq;
    private String activeSubId = "", pinSubId = "", pendingSub = "", pluginFilter = "", skillFilter = "", pluginErr = "", skillErr = "";
    private List<ExtCoreModels.PluginItem> plugins = List.of(); private List<ExtCoreModels.SkillItem> skills = List.of();
    private List<PageShellKit.SubnavStrip.TabSpec> lastTabs = List.of();
    private List<PageShellKit.FilterChipStrip.ChipSpec> lastPluginChips = List.of(), lastSkillChips = List.of();
    private FormControlsKit.GoldenDialog activeDialog;

    private final View.OnLayoutChangeListener postLayoutHook = (v, l, t, r, b, ol, ot, or, ob) -> onPostLayout(v);
    private void onPostLayout(View v) {
        if (destroyed || !layoutHooked) return;
        v.removeOnLayoutChangeListener(postLayoutHook); layoutHooked = false;
        if (visible && !pendingSub.isEmpty() && isAnchorVisible(pendingSub)) { String target = pendingSub; pendingSub = ""; scrollToAnchor(target, false); }
        else updateScrollSpy();
    }

    private final class SpyScrollView extends ScrollView {
        SpyScrollView(Context ctx) { super(ctx); }
        private void clearPin(MotionEvent ev) { int a = ev.getActionMasked(); if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) { pinSubId = ""; pendingSub = ""; } }
        @Override public boolean onInterceptTouchEvent(MotionEvent ev) { clearPin(ev); return super.onInterceptTouchEvent(ev); }
        @Override public boolean onTouchEvent(MotionEvent ev) { clearPin(ev); return super.onTouchEvent(ev); }
    }

    public ExtPageView(Context ctx, NativeTheme initialTheme, CenterPageHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx;
        this.host = host; this.theme = initialTheme != null ? initialTheme : NativeTheme.defaultTheme(ctx);
        setClipChildren(false); setClipToPadding(false);

        LinearLayout rootCol = vBox(ctx); addView(rootCol, new LayoutParams(MP, MP));
        subnav = new PageShellKit.SubnavStrip(ctx, theme); subnav.setOnSelect(id -> { pendingSub = ""; scrollToAnchor(id, true); });
        rootCol.addView(subnav, new LinearLayout.LayoutParams(MP, WC));
        topDivider = new View(ctx); rootCol.addView(topDivider, new LinearLayout.LayoutParams(MP, theme.borderPx(1f)));
        scrollView = new SpyScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        scrollView.setOnScrollChangeListener((v, sx, sy, osx, osy) -> updateScrollSpy());
        pageWrap = new PageShellKit.PageWrap(ctx, theme, SkinPageMetrics.PAGE_MAX_W_WIDE_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC));
        rootCol.addView(scrollView, new LinearLayout.LayoutParams(MP, 0, 1f));

        LinearLayout body = pageWrap.content();
        storageBox = vBox(ctx); storageBox.setVisibility(GONE);
        storageBar = new BarStrip(ctx); storageBox.addView(storageBar, new LinearLayout.LayoutParams(MP, theme.dp(8)));
        storageLegend = new WrapRow(ctx, theme.dp(14), theme.dp(4)); storageBox.addView(storageLegend, llp(MP, WC, 0, theme.dp(8), 0, 0));
        body.addView(storageBox, llp(MP, WC, 0, 0, 0, theme.dp(8)));
        modCompSec = new ExtModulesComponentsSection(ctx, theme, this);
        body.addView(modCompSec.modulesRoot(), new LinearLayout.LayoutParams(MP, WC));
        body.addView(modCompSec.componentsRoot(), new LinearLayout.LayoutParams(MP, WC));
        body.addView(modCompSec.ghStandaloneRoot(), new LinearLayout.LayoutParams(MP, WC));
        nextTurnTip = tv(ctx, theme, 12.5f, false, theme.tokens.fg3Decor, ""); body.addView(nextTurnTip, llp(MP, WC, theme.dp(2), theme.dp(14), 0, 0));
        pluginRoot = vBox(ctx); pluginHeader = new PageShellKit.SectionHeader(ctx, theme, "ic_puzzle", theme.accent, "", null);
        pluginFilterStrip = new PageShellKit.FilterChipStrip(ctx, theme); pluginFilterStrip.setVisibility(GONE); pluginFilterStrip.setOnSelect(id -> { pluginFilter = id; renderPlugins(); });
        pluginList = new PageShellKit.CardList(ctx, theme);
        pluginRoot.addView(pluginHeader); pluginRoot.addView(pluginFilterStrip, llp(MP, WC, 0, 0, 0, theme.dp(10))); pluginRoot.addView(pluginList, new LinearLayout.LayoutParams(MP, WC));
        body.addView(pluginRoot, new LinearLayout.LayoutParams(MP, WC));
        mcpCmdsSec = new ExtMcpCmdsSection(ctx, theme, this); body.addView(mcpCmdsSec.commandsRoot(), new LinearLayout.LayoutParams(MP, WC));
        skillRoot = vBox(ctx); skillHeader = new PageShellKit.SectionHeader(ctx, theme, "ic_spark", 0xFF3D7A2A, "", null);
        skillFilterStrip = new PageShellKit.FilterChipStrip(ctx, theme); skillFilterStrip.setVisibility(GONE); skillFilterStrip.setOnSelect(id -> { skillFilter = id; renderSkills(); });
        skillList = new PageShellKit.CardList(ctx, theme);
        skillRoot.addView(skillHeader); skillRoot.addView(skillFilterStrip, llp(MP, WC, 0, 0, 0, theme.dp(10))); skillRoot.addView(skillList, new LinearLayout.LayoutParams(MP, WC));
        body.addView(skillRoot, new LinearLayout.LayoutParams(MP, WC)); body.addView(mcpCmdsSec.mcpRoot(), new LinearLayout.LayoutParams(MP, WC));
        secViews[0] = modCompSec.modulesRoot(); secViews[1] = modCompSec.componentsRoot(); secViews[2] = modCompSec.ghStandaloneRoot();
        secViews[3] = pluginRoot; secViews[4] = mcpCmdsSec.commandsRoot(); secViews[5] = skillRoot; secViews[6] = mcpCmdsSec.mcpRoot();
        syncStaticCopy(); applyTheme(theme);
    }

    @Override public String pageId() { return "ext"; }
    @Override public View asView() { return this; }
    @Override public boolean onBackPressed() { if (mcpCmdsSec.onBackPressed()) return true; if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; } return false; }
    @Override public void onPause() { paused = true; cancelAllPolls(); }
    @Override public void onResume() { paused = false; if (visible && !destroyed) loadAll(); }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility); winVisible = (visibility == VISIBLE);
        if (!winVisible) cancelAllPolls(); else if (visible && !destroyed && !paused) modCompSec.resumeActivePolls();
    }
    @Override public void onEnter(String sub) {
        if (destroyed) return;
        visible = true; paused = false; pendingSub = normalizeAnchor(sub); syncSummaryAndChrome(); loadAll();
    }
    @Override public void onLeave() { visible = false; paused = false; pendingSub = ""; cancelAllPolls(); pluginSeq++; skillSeq++; modCompSec.onLeave(); mcpCmdsSec.onLeave(); dismissDialog(); }
    @Override public void applyTheme(NativeTheme next) {
        if (destroyed || next == null) return;
        theme = next; setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark));
        subnav.applyTheme(next); topDivider.setBackgroundColor(next.divider);
        ViewGroup.LayoutParams dlp = topDivider.getLayoutParams(); if (dlp != null) dlp.height = next.borderPx(1f);
        pageWrap.applyTheme(next); PageShellKit.applyCardChrome(storageBox, next, storageBg, storageHard, 14, 12);
        styleTv(nextTurnTip, next, 12.5f, false, next.tokens.fg3Decor);
        pluginHeader.setIcon("ic_puzzle", next.accent); pluginHeader.applyTheme(next); pluginFilterStrip.applyTheme(next); pluginList.applyTheme(next);
        skillHeader.setIcon("ic_spark", 0xFF3D7A2A); skillHeader.applyTheme(next); skillFilterStrip.applyTheme(next); skillList.applyTheme(next);
        modCompSec.applyTheme(next); mcpCmdsSec.applyTheme(next); renderPlugins(); renderSkills(); syncSummaryAndChrome();
    }
    @Override public void setInsets(int l, int t, int r, int b) {
        l = Math.max(0, l); t = Math.max(0, t); r = Math.max(0, r); b = Math.max(0, b);
        if (insetL == l && insetT == t && insetR == r && insetB == b) return;
        insetL = l; insetT = t; insetR = r; insetB = b;
        subnav.setPadding(insetL, insetT, insetR, 0); scrollView.setPadding(insetL, 0, insetR, 0); pageWrap.setBottomInset(insetB);
    }
    @Override public void onLanguageChanged() { if (!destroyed) { syncStaticCopy(); modCompSec.onLanguageChanged(); mcpCmdsSec.onLanguageChanged(); renderPlugins(); renderSkills(); syncSummaryAndChrome(); } }
    @Override public void destroy() {
        destroyed = true; visible = false; cancelAllPolls(); pluginSeq++; skillSeq++; modCompSec.onLeave(); mcpCmdsSec.onLeave();
        if (layoutHooked) { pageWrap.content().removeOnLayoutChangeListener(postLayoutHook); layoutHooked = false; }
        dismissDialog(); ui.removeCallbacksAndMessages(null); io.shutdownNow();
    }

    private void loadAll() { modCompSec.loadAllOnEnter(); loadPlugins(); loadSkills(); mcpCmdsSec.loadAllOnEnter(); }
    private void syncStaticCopy() {
        nextTurnTip.setText(NativeTheme.t("修改自下条消息生效。")); pluginHeader.setTitle(NativeTheme.t("插件"));
        skillHeader.setTitle(NativeTheme.t("技能")); skillHeader.setAction(NativeTheme.t("从 zip 安装技能"), this::startImportSkills);
    }

    private void loadPlugins() {
        if (!visible || destroyed) return;
        final int seq = ++pluginSeq;
        runIo(() -> { NativeExtClient.PluginsResult r = NativeExtClient.fetchPlugins(appCtx); postUi(() -> {
            if (seq != pluginSeq || !visible) return;
            if (!r.ok()) { if (!plugins.isEmpty()) toast(r.error()); else { pluginErr = r.error(); renderPlugins(); } return; }
            pluginErr = ""; plugins = r.items(); renderPlugins(); syncSummaryAndChrome();
        }); }, null);
    }
    private void renderPlugins() {
        pluginList.clearRows(); Context ctx = getContext();
        if (!pluginErr.isEmpty() && plugins.isEmpty()) { pluginList.addRow(makeErrRow(ctx, pluginErr, this::loadPlugins)); pluginFilterStrip.setVisibility(GONE); return; }
        int on = 0, off = 0; Map<String, Integer> mkts = new LinkedHashMap<>();
        for (ExtCoreModels.PluginItem p : plugins) { if (p.enabled()) on++; else off++; if (!p.marketplace().isEmpty()) mkts.put(p.marketplace(), mkts.getOrDefault(p.marketplace(), 0) + 1); }
        List<PageShellKit.FilterChipStrip.ChipSpec> specs = new ArrayList<>(); specs.add(new PageShellKit.FilterChipStrip.ChipSpec("", NativeTheme.t("全部"), plugins.size()));
        if (on > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("on", NativeTheme.t("已启用"), on));
        if (off > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("off", NativeTheme.t("已停用"), off));
        for (Map.Entry<String, Integer> e : mkts.entrySet()) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("m:" + e.getKey(), e.getKey(), e.getValue()));
        pluginFilter = applyFilterChips(pluginFilterStrip, specs, lastPluginChips, pluginFilter); if (specs.size() > 2 || !pluginFilter.isEmpty()) lastPluginChips = List.copyOf(specs);
        int shown = 0;
        for (ExtCoreModels.PluginItem p : plugins) {
            if (!pluginFilter.isEmpty() && !("on".equals(pluginFilter) ? p.enabled() : ("off".equals(pluginFilter) ? !p.enabled() : pluginFilter.equals("m:" + p.marketplace())))) continue;
            shown++; LinearLayout row = vBox(ctx); row.setPadding(0, theme.dp(10), 0, theme.dp(10));
            WrapRow head = new WrapRow(ctx, theme.dp(6), theme.dp(4)); head.addView(tv(ctx, theme, 14.5f, true, theme.fg, p.name()));
            if (!p.enabled()) head.addView(new PageShellKit.StatusPill(ctx, theme, "warn", NativeTheme.t("已停用"), false));
            row.addView(head, new LinearLayout.LayoutParams(MP, WC));
            List<String> meta = new ArrayList<>(3);
            if (!p.marketplace().isEmpty()) meta.add(p.marketplace()); if (!p.version().isEmpty()) meta.add(p.version()); if (!p.scope().isEmpty()) meta.add(p.scope());
            if (!meta.isEmpty()) addLine(row, theme, 12f, theme.tokens.fg3Decor, String.join(" · ", meta), 2);
            WrapRow acts = new WrapRow(ctx, theme.dp(6), theme.dp(6)); boolean dis = pluginBusy.contains(p.id());
            addActBtn(acts, ctx, theme, p.enabled() ? NativeTheme.t("停用") : NativeTheme.t("启用"), "ghost", !dis, () -> runPluginOp(p.enabled() ? "disable" : "enable", p.id()));
            addActBtn(acts, ctx, theme, NativeTheme.t("卸载"), "ghost", !dis, () -> showConfirm(NativeTheme.t("卸载"), NativeTheme.f("卸载插件 {0}？", p.id()), NativeTheme.t("卸载"), "danger", () -> runPluginOp("uninstall", p.id())));
            row.addView(acts, llp(MP, WC, 0, theme.dp(6), 0, 0)); pluginList.addRow(row);
        }
        if (shown == 0) addNoticeRow(pluginList, ctx, theme, NativeTheme.t("还没装插件。"));
    }
    private void runPluginOp(String op, String id) {
        if (!pluginBusy.add(id)) return;
        renderPlugins();
        runIo(() -> { NativeExtClient.OpResult r = NativeExtClient.pluginAction(appCtx, op, id); postUi(() -> {
            pluginBusy.remove(id); toast(r.ok() ? NativeTheme.t("完成") : NativeTheme.f("失败：{0}", r.message()));
            if (r.ok()) onMutated("/api/ext/plugins/" + op); loadPlugins();
        }); }, () -> { pluginBusy.remove(id); renderPlugins(); });
    }
    void loadSkills() {
        if (!visible || destroyed) return;
        final int seq = ++skillSeq;
        runIo(() -> { NativeExtClient.SkillsResult r = NativeExtClient.fetchSkills(appCtx); postUi(() -> {
            if (seq != skillSeq || !visible) return;
            if (!r.ok()) { if (!skills.isEmpty()) toast(NativeTheme.f("技能列表读取失败：{0}", r.error())); else { skillErr = r.error(); renderSkills(); } return; }
            skillErr = ""; skills = r.items(); renderSkills(); syncSummaryAndChrome();
        }); }, null);
    }
    private void renderSkills() {
        skillList.clearRows(); Context ctx = getContext(); boolean zh = isZh();
        if (!skillErr.isEmpty() && skills.isEmpty()) { skillList.addRow(makeErrRow(ctx, NativeTheme.f("技能列表读取失败：{0}", skillErr), this::loadSkills)); skillFilterStrip.setVisibility(GONE); return; }
        int off = 0, comp = 0, user = 0;
        for (ExtCoreModels.SkillItem s : skills) { String tg = s.categoryTag(); if ("official".equals(tg)) off++; else if ("comp".equals(tg)) comp++; else user++; }
        List<PageShellKit.FilterChipStrip.ChipSpec> specs = new ArrayList<>(); specs.add(new PageShellKit.FilterChipStrip.ChipSpec("", NativeTheme.t("全部"), skills.size()));
        if (off > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("official", NativeTheme.t("官方"), off));
        if (comp > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("comp", NativeTheme.t("组件自带"), comp));
        if (user > 0) specs.add(new PageShellKit.FilterChipStrip.ChipSpec("user", NativeTheme.t("自己装的"), user));
        skillFilter = applyFilterChips(skillFilterStrip, specs, lastSkillChips, skillFilter); if (specs.size() > 2 || !skillFilter.isEmpty()) lastSkillChips = List.copyOf(specs);
        int shown = 0;
        for (ExtCoreModels.SkillItem s : skills) {
            if (!skillFilter.isEmpty() && !skillFilter.equals(s.categoryTag())) continue;
            shown++; LinearLayout row = vBox(ctx); row.setPadding(0, theme.dp(10), 0, theme.dp(10));
            WrapRow head = new WrapRow(ctx, theme.dp(6), theme.dp(4)); head.addView(tv(ctx, theme, 14.5f, true, theme.fg, s.name()));
            String mode = s.normalizedMode();
            if (!"on".equals(mode)) head.addView(new PageShellKit.StatusPill(ctx, theme, "off".equals(mode) ? "warn" : "acc", skillModeLabel(mode), false));
            if (s.readonly()) head.addView(new PageShellKit.StatusPill(ctx, theme, "neutral", s.source().isEmpty() ? NativeTheme.t("只读") : s.source(), false));
            row.addView(head, new LinearLayout.LayoutParams(MP, WC));
            String desc = s.orphan() ? NativeTheme.t("这个文件夹里没有 SKILL.md（可能是以前导入到一半失败留下的），可以删掉。") : s.effectiveDesc(zh);
            if (!desc.isEmpty()) { TextView dv = addLine(row, theme, 12.5f, theme.fgSub, desc, 3); dv.setMaxLines(3); dv.setEllipsize(TextUtils.TruncateAt.END); }
            if (!s.readonly()) {
                WrapRow acts = new WrapRow(ctx, theme.dp(6), theme.dp(6)); boolean dis = skillBusy.contains(s.dir());
                if (!s.orphan()) addActBtn(acts, ctx, theme, skillModeLabel(mode) + " ▾", "ghost", !dis, () -> openSkillModeDialog(s));
                addActBtn(acts, ctx, theme, NativeTheme.t("删除"), "ghost", !dis, () -> showConfirm(NativeTheme.t("删除"), NativeTheme.f("删除技能 {0}？文件夹会被整个删掉。", s.dir()), NativeTheme.t("删除"), "danger", () -> runSkillOp(s.dir(), null)));
                row.addView(acts, llp(MP, WC, 0, theme.dp(6), 0, 0));
            }
            skillList.addRow(row);
        }
        if (shown == 0) addNoticeRow(skillList, ctx, theme, NativeTheme.t("~/.claude/skills 里还没有技能。插件也可能自带技能。"));
    }
    private void openSkillModeDialog(ExtCoreModels.SkillItem s) {
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(getContext(), theme, NativeTheme.t("技能模式") + " · " + s.name());
        String cur = s.normalizedMode();
        for (String m : ExtCoreModels.SKILL_MODES) d.body().addView(PageShellKit.StyledButton.makeButton(getContext(), theme, skillModeLabel(m), m.equals(cur) ? "primary" : "ghost", false, () -> { d.dismiss(); if (!m.equals(cur)) runSkillOp(s.dir(), m); }), llp(MP, WC, 0, theme.dp(6), 0, 0));
        showDialog(d);
    }
    private void runSkillOp(String dir, String nextModeOrNull) {
        if (!skillBusy.add(dir)) return;
        renderSkills();
        runIo(() -> {
            NativeExtClient.OpResult r = nextModeOrNull != null ? NativeExtClient.setSkillMode(appCtx, dir, nextModeOrNull) : NativeExtClient.deleteSkill(appCtx, dir);
            postUi(() -> { skillBusy.remove(dir); toast(r.ok() ? NativeTheme.t(nextModeOrNull != null ? "下一轮对话起生效" : "完成") : NativeTheme.f("失败：{0}", r.message())); if (r.ok()) onMutated(nextModeOrNull != null ? "/api/ext/skills/mode" : "/api/ext/skills/delete"); loadSkills(); });
        }, () -> { skillBusy.remove(dir); renderSkills(); });
    }
    private void startImportSkills() {
        if (host == null) return;
        if (skillImporting) { toast(NativeTheme.t("上一个导入还没完，等它结束再导")); return; }
        host.pickFiles("*/*", true, uris -> {
            if (destroyed || skillImporting || uris == null || uris.length == 0) return;
            skillImporting = true; toast(NativeTheme.t("正在导入…"));
            runIo(() -> {
                List<String> okDirs = new ArrayList<>(), badMsgs = new ArrayList<>();
                for (Uri u : uris) {
                    if (u == null) continue;
                    NativeExtClient.SkillImportOutcome res = NativeExtClient.importSkillFile(appCtx, u);
                    if (res.ok()) okDirs.addAll(res.dirs()); else badMsgs.add(res.fileName() + "：" + res.error());
                    for (ExtCoreModels.SkillImportSkip sk : res.skipped()) badMsgs.add(sk.name() + "：" + sk.why());
                }
                postUi(() -> {
                    skillImporting = false;
                    if (!okDirs.isEmpty()) { toast(NativeTheme.f("已安装技能 {0}", joinList(okDirs)) + (badMsgs.isEmpty() ? "" : ("\n" + NativeTheme.f("未装：{0}", String.join("；", badMsgs))))); onMutated("/api/ext/skills/import"); }
                    else if (!badMsgs.isEmpty()) toast(NativeTheme.f("安装失败：{0}", String.join("；", badMsgs)));
                    loadSkills();
                });
            }, () -> skillImporting = false);
        });
    }

    // ── 汇总条、粘性导航、零分配滚动联动与公共调度 ────────────────────────

    void syncSummaryAndChrome() {
        syncStorageBar(modCompSec.storageSummary());
        List<PageShellKit.SubnavStrip.TabSpec> tabs = new ArrayList<>(7);
        if (modCompSec.modulesVisible()) tabs.add(new PageShellKit.SubnavStrip.TabSpec("mod", NativeTheme.t("工具包模块"), modCompSec.modulesCount()));
        if (modCompSec.componentsVisible()) tabs.add(new PageShellKit.SubnavStrip.TabSpec("comp", NativeTheme.t("组件"), modCompSec.componentsCount()));
        if (modCompSec.ghStandaloneRoot().getVisibility() == VISIBLE) tabs.add(new PageShellKit.SubnavStrip.TabSpec("gh", "GitHub", -1));
        tabs.add(new PageShellKit.SubnavStrip.TabSpec("plugin", NativeTheme.t("插件"), plugins.size()));
        tabs.add(new PageShellKit.SubnavStrip.TabSpec("ucmd", NativeTheme.t("指令"), mcpCmdsSec.commandsCount()));
        tabs.add(new PageShellKit.SubnavStrip.TabSpec("skill", NativeTheme.t("技能"), skills.size()));
        tabs.add(new PageShellKit.SubnavStrip.TabSpec("mcp", "MCP", mcpCmdsSec.mcpCount()));
        if (!tabs.equals(lastTabs)) { lastTabs = List.copyOf(tabs); subnav.setTabs(lastTabs); }
        if (visible && host != null) {
            List<String> sub = new ArrayList<>(2);
            if (modCompSec.modulesCount() > 0) sub.add(NativeTheme.f("{0} 个模块", modCompSec.modulesCount()));
            if (modCompSec.componentsCount() > 0) sub.add(NativeTheme.f("{0} 个组件", modCompSec.componentsCount()));
            host.setPageHeader("ext", NativeTheme.t("扩展"), String.join(" · ", sub));
        }
        if (visible && !pendingSub.isEmpty() && isAnchorVisible(pendingSub)) schedulePostLayout();
        else updateScrollSpy();
    }

    private void syncStorageBar(ExtCoreModels.StorageSummary s) {
        storageBox.setVisibility(s.hasData() ? VISIBLE : GONE);
        if (!s.hasData()) return;
        long tot = Math.max(1L, s.totalBytes());
        storageBar.cfg((float) s.modBytes() / tot, (float) s.compBytes() / tot, theme.tokens.bg3, 0xFFC96442, 0xFF2F6AA8, theme.dpF(theme.tokens.rules.cornerOrZeroDp(4f)));
        storageLegend.removeAllViews(); Context ctx = getContext();
        storageLegend.addView(makeSwatch(ctx, 0xFFC96442, NativeTheme.t("工具包") + " " + ExtCoreModels.formatGb(s.modBytes())));
        storageLegend.addView(makeSwatch(ctx, 0xFF2F6AA8, NativeTheme.t("组件") + " " + ExtCoreModels.formatGb(s.compBytes())));
        if (s.freeBytes() >= 0L) storageLegend.addView(tv(ctx, theme, 12f, false, theme.tokens.fg3Decor, NativeTheme.t("剩余") + " " + ExtCoreModels.formatGb(s.freeBytes())));
    }

    private View makeSwatch(Context ctx, int color, String label) {
        LinearLayout r = hBox(ctx); r.setGravity(Gravity.CENTER_VERTICAL);
        View sw = new View(ctx); GradientDrawable gd = new GradientDrawable(); gd.setColor(color); gd.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(3f))); sw.setBackground(gd);
        r.addView(sw, llp(theme.dp(9), theme.dp(9), 0, 0, theme.dp(6), 0));
        TextView v = tv(ctx, theme, 12f, false, theme.fgSub, label); v.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); r.addView(v); return r;
    }

    private void schedulePostLayout() { if (!layoutHooked) { layoutHooked = true; pageWrap.content().addOnLayoutChangeListener(postLayoutHook); } pageWrap.content().requestLayout(); }
    private void updateScrollSpy() {
        if (destroyed || !pageWrap.content().isLaidOut()) return;
        int sy = scrollView.getScrollY(), pad = theme.dp(32), visCount = 0;
        for (int i = 0; i < secViews.length; i++) if (secViews[i].getVisibility() == VISIBLE) secTops[visCount++] = secViews[i].getTop();
        if (visCount == 0) return;
        boolean atBottom = scrollView.getHeight() > 0 && sy + scrollView.getHeight() >= pageWrap.getHeight() - theme.dp(6);
        int chosen = atBottom ? (visCount - 1) : 0;
        if (!atBottom) for (int i = 0; i < visCount; i++) if (secTops[i] <= sy + pad) chosen = i; else break;
        String nextId = ""; int vIdx = 0;
        for (int i = 0; i < secViews.length; i++) if (secViews[i].getVisibility() == VISIBLE && vIdx++ == chosen) { nextId = SEC_IDS[i]; break; }
        if (!pinSubId.isEmpty()) { int pi = anchorIndex(pinSubId); if (pi >= 0 && secViews[pi].getVisibility() == VISIBLE) nextId = pinSubId; }
        if (!nextId.isEmpty() && !nextId.equals(activeSubId)) { activeSubId = nextId; subnav.setActive(nextId); }
    }
    private void scrollToAnchor(String raw, boolean smooth) {
        String id = normalizeAnchor(raw); int idx = anchorIndex(id);
        if (idx < 0 || secViews[idx].getVisibility() != VISIBLE) return;
        pinSubId = id; activeSubId = ""; updateScrollSpy();
        int y = Math.max(0, secViews[idx].getTop() - theme.dp(8));
        if (smooth && UiMotion.enabled()) scrollView.smoothScrollTo(0, y); else scrollView.scrollTo(0, y);
    }
    private static String normalizeAnchor(String raw) {
        if (raw == null || raw.isBlank()) return "";
        return switch (raw.trim().toLowerCase(Locale.ROOT)) { case "mod", "modules", "devkit" -> "mod"; case "comp", "components" -> "comp"; case "gh", "github" -> "gh"; case "plugin", "plugins" -> "plugin"; case "ucmd", "cmd", "cmds", "commands" -> "ucmd"; case "skill", "skills" -> "skill"; case "mcp" -> "mcp"; default -> ""; };
    }
    private static int anchorIndex(String id) { for (int i = 0; i < SEC_IDS.length; i++) if (SEC_IDS[i].equals(id)) return i; return -1; }
    private boolean isAnchorVisible(String id) { int idx = anchorIndex(id); return idx >= 0 && secViews[idx].getVisibility() == VISIBLE; }
    boolean isZh() { return ExtCoreModels.isZhLang(NativeHostBridge.lang()); }
    void toast(String msg) { if (host != null && msg != null && !msg.isEmpty()) host.toast(msg); }
    void onMutated(String p) { if (host != null) host.onDataMutated(p); }
    void postUi(Runnable r) { ui.post(() -> { if (!destroyed) r.run(); }); }
    void runIo(Runnable r, Runnable onReject) { if (destroyed || io.isShutdown()) { if (onReject != null) onReject.run(); return; } try { io.execute(r); } catch (RejectedExecutionException ignored) { /* 页面已销毁 */ if (onReject != null) onReject.run(); } }
    void schedulePoll(String key, long delayMs, Runnable task) { cancelPoll(key); if (!visible || destroyed || paused || !winVisible || delayMs <= 0L) return; Runnable w = () -> { polls.remove(key); if (visible && !destroyed && !paused && winVisible) task.run(); }; polls.put(key, w); ui.postDelayed(w, delayMs); }
    boolean hasPoll(String key) { return polls.containsKey(key); }
    void cancelPoll(String key) { Runnable prev = polls.remove(key); if (prev != null) ui.removeCallbacks(prev); }
    private void cancelAllPolls() { for (Runnable r : polls.values()) ui.removeCallbacks(r); polls.clear(); }
    void showDialog(FormControlsKit.GoldenDialog d) { dismissDialog(); activeDialog = d; d.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); d.show(); }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    void showConfirm(String title, String message, String okLabel, String variant, Runnable onOk) {
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(getContext(), theme, title);
        TextView msg = tv(getContext(), theme, 14f, false, theme.fgSub, message); msg.setLineSpacing(theme.dpF(3f), 1f);
        d.body().addView(msg, new LinearLayout.LayoutParams(MP, WC)); d.addFooterButton(NativeTheme.t("取消"), "ghost", d::dismiss);
        d.addFooterButton(okLabel, variant, () -> { d.dismiss(); if (onOk != null) onOk.run(); }); showDialog(d);
    }
    private View makeErrRow(Context ctx, String msg, Runnable retry) {
        LinearLayout err = vBox(ctx); err.setPadding(0, theme.dp(10), 0, theme.dp(10)); addLine(err, theme, 12.5f, theme.errColor, msg, 0);
        WrapRow acts = new WrapRow(ctx, theme.dp(6), theme.dp(6)); addActBtn(acts, ctx, theme, NativeTheme.t("重试"), "ghost", true, retry);
        err.addView(acts, llp(MP, WC, 0, theme.dp(6), 0, 0)); return err;
    }
    static void addNoticeRow(PageShellKit.CardList list, Context ctx, NativeTheme t, String msg) { TextView v = tv(ctx, t, 12.5f, false, t.tokens.fg3Decor, msg); v.setPadding(0, t.dp(10), 0, t.dp(10)); list.addRow(v); }
    static String applyFilterChips(PageShellKit.FilterChipStrip strip, List<PageShellKit.FilterChipStrip.ChipSpec> specs, List<PageShellKit.FilterChipStrip.ChipSpec> prev, String cur) {
        String next = ""; for (PageShellKit.FilterChipStrip.ChipSpec s : specs) if (s.id().equals(cur)) { next = cur; break; }
        if (specs.size() <= 2 && next.isEmpty()) { strip.setVisibility(GONE); return ""; }
        strip.setVisibility(VISIBLE); if (!specs.equals(prev)) strip.setChips(specs);
        if (!next.equals(strip.getActiveId())) strip.setActive(next); return next;
    }
    static String skillModeLabel(String mode) { return switch (mode == null ? "on" : mode) { case "name-only" -> NativeTheme.t("只露名字"); case "user-invocable-only" -> NativeTheme.t("只能你调用"); case "off" -> NativeTheme.t("关"); default -> NativeTheme.t("开"); }; }
    static String offTip() { return NativeTheme.t("停用后 Claude 看不到它，命令文件还在，随时可以启用。"); }
    static String joinList(List<String> items) { return String.join(NativeTheme.t("、"), items); }
    static LinearLayout vBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.VERTICAL); l.setClipChildren(false); l.setClipToPadding(false); return l; }
    static LinearLayout hBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.HORIZONTAL); l.setBaselineAligned(false); l.setClipChildren(false); l.setClipToPadding(false); return l; }
    static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    static TextView tv(Context ctx, NativeTheme t, float sp, boolean bold, int col, String text) { TextView v = new TextView(ctx); v.setIncludeFontPadding(false); styleTv(v, t, sp, bold, col); v.setText(text == null ? "" : text); return v; }
    static void styleTv(TextView v, NativeTheme t, float sp, boolean bold, int col) { v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); v.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); v.setTextColor(col); }
    static TextView addLine(LinearLayout host, NativeTheme t, float sp, int col, String text, int topDp) { TextView v = tv(host.getContext(), t, sp, false, col, text); host.addView(v, llp(MP, WC, 0, t.dp(topDp), 0, 0)); return v; }
    static void addActBtn(WrapRow row, Context ctx, NativeTheme t, String lbl, String var, boolean en, Runnable fn) { TextView b = PageShellKit.StyledButton.makeButton(ctx, t, lbl, var, true, en ? fn : null); b.setEnabled(en); b.setAlpha(en ? 1f : 0.45f); row.addView(b); }
    static EditText styledEdit(Context ctx, NativeTheme t, String hint, boolean mono, int lines) {
        EditText et = new EditText(ctx); et.setIncludeFontPadding(false); et.setHint(hint == null ? "" : hint);
        et.setTextColor(t.fg); et.setHintTextColor(t.tokens.fg3Decor); et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(13.5f));
        et.setTypeface(mono ? t.monoTypeface : t.uiTypeface); FormControlsKit.applyAccentCursor(et, t);
        if (lines <= 1) et.setSingleLine(true); else { et.setSingleLine(false); et.setMinLines(lines); et.setGravity(Gravity.TOP | Gravity.START); }
        SkinRules r = t.tokens.rules; GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark));
        bg.setCornerRadius(t.dpF(r.isHardEdge() ? 0f : 10f)); bg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? t.fg : t.border);
        et.setBackground(bg); et.setPadding(t.dp(10), t.dp(8), t.dp(10), t.dp(8)); return et;
    }

    static final class BarStrip extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private float f1, f2, rad; private int tr, c1, c2;
        BarStrip(Context c) { super(c); p.setStyle(Paint.Style.FILL); }
        void cfg(float a, float b, int tr, int c1, int c2, float r) { f1 = Math.max(0f, Math.min(1f, a)); f2 = Math.max(0f, Math.min(1f - f1, b)); this.tr = tr; this.c1 = c1; this.c2 = c2; rad = r; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(); if (w <= 0f || h <= 0f) return;
            p.setColor(tr); c.drawRoundRect(0f, 0f, w, h, rad, rad, p);
            float x1 = w * f1; if (x1 > 0f) { p.setColor(c1); c.drawRoundRect(0f, 0f, x1, h, rad, rad, p); }
            float x2 = w * f2; if (x2 > 0f) { p.setColor(c2); c.drawRoundRect(x1, 0f, x1 + x2, h, rad, rad, p); }
        }
    }

    static final class WrapRow extends ViewGroup {
        private final int hGap, vGap;
        WrapRow(Context ctx, int hGap, int vGap) { super(ctx); this.hGap = hGap; this.vGap = vGap; setClipChildren(false); setClipToPadding(false); }
        @Override protected void onMeasure(int ws, int hs) {
            int maxW = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : MeasureSpec.getSize(ws), x = 0, y = 0, rowH = 0, usedW = 0;
            int cwS = MeasureSpec.makeMeasureSpec(Math.max(0, maxW), MeasureSpec.AT_MOST), chS = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i); if (ch.getVisibility() == GONE) continue;
                ch.measure(cwS, chS); int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
                if (x > 0 && x + hGap + w > maxW) { y += rowH + vGap; x = 0; rowH = 0; }
                x += (x > 0 ? hGap : 0) + w; rowH = Math.max(rowH, h); usedW = Math.max(usedW, x);
            }
            setMeasuredDimension(resolveSize(maxW == Integer.MAX_VALUE ? usedW : maxW, ws), resolveSize(y + rowH, hs));
        }
        @Override protected void onLayout(boolean chg, int l, int t, int r, int b) {
            int maxW = r - l, x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i); if (ch.getVisibility() == GONE) continue;
                int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
                if (x > 0 && x + hGap + w > maxW) { y += rowH + vGap; x = 0; rowH = 0; }
                int cx = x > 0 ? x + hGap : 0; ch.layout(cx, y, cx + w, y + h); x = cx + w; rowH = Math.max(rowH, h);
            }
        }
    }
}
