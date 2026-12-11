package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SchedModels;
import ha.chi.mia.ui.net.NativeSchedClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.NativeMarkdownListHelper;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 原生「定时任务」中栏整页（对齐 gateway/web/app/14-projects-sched.js 与 5 皮肤令牌）。 */
public final class SchedPageView extends FrameLayout implements CenterPageView {
    static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long POLL_MS = 5_000L;
    record MenuOpt(String label, String icon, boolean danger, boolean selected, Runnable action) {}

    private final Context appCtx; private final CenterPageHost host;
    private final ScrollView scrollView; private final PageShellKit.PageWrap pageWrap; private final LinearLayout body;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread th = new Thread(r, "hachimia-sched-page"); th.setDaemon(true); return th; });
    private final AtomicInteger listGen = new AtomicInteger(0), detailGen = new AtomicInteger(0), projGen = new AtomicInteger(0);
    private final Set<String> inFlight = new HashSet<>(), expandedRuns = new HashSet<>();
    private NativeTheme theme; private SchedModels.SchedList schedData; private SchedModels.TaskDetail taskDetail;
    private List<SchedModels.ProjectBrief> projects = List.of();
    private boolean projectsLoaded, visible, paused, winVisible = true; private volatile boolean destroyed;
    private String curTaskId = "", listFilter = "all", runFilter = "all", listError = "", lastDetailPauseMode = "", pendingNewProjectId;
    private int openSeq, insetL, insetT, insetR, insetB; private long lastListMinuteBucket = -1L, lastDetailMinuteBucket = -1L;
    private PopupWindow activePopup; private FormControlsKit.GoldenDialog activeDialog; private SchedTaskDialog activeTaskDialog;
    private final Runnable pollTask = () -> { if (!canPoll()) return; loadList(true); if (!curTaskId.isEmpty()) loadDetail(curTaskId, openSeq, true); schedulePoll(); };

    public SchedPageView(Context ctx, NativeTheme theme, CenterPageHost host) {
        super(ctx); Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, theme, SkinPageMetrics.PAGE_MAX_W_NARROW_DP); body = pageWrap.content();
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP)); applyTheme(theme);
    }

    @Override public String pageId() { return "sched"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(String sub) {
        if (destroyed) return;
        visible = true; paused = false; winVisible = !isAttachedToWindow() || getWindowVisibility() == View.VISIBLE;
        pendingNewProjectId = null; String target = sub == null ? "" : sub.trim(), openNewPid = null;
        if (target.isEmpty() || target.startsWith("new:")) {
            dismissOverlays(); if (!curTaskId.isEmpty() || taskDetail != null) resetDetail("");
            if (target.startsWith("new:")) { String pid = target.substring(4).trim(); if (pid.isEmpty() || (projectsLoaded && findProject(pid) != null)) openNewPid = pid; else pendingNewProjectId = pid; }
        } else if (!target.equals(curTaskId)) { dismissOverlays(); resetDetail(target); }
        render(); updateHeader(); loadProjects(); loadList(false); if (!curTaskId.isEmpty()) loadDetail(curTaskId, openSeq, false); schedulePoll();
        if (openNewPid != null) openTaskDialog(null, null, openNewPid);
    }
    @Override public void onLeave() { visible = false; paused = false; pendingNewProjectId = null; stopPoll(); listGen.incrementAndGet(); detailGen.incrementAndGet(); projGen.incrementAndGet(); dismissOverlays(); }
    @Override public void onPause() { paused = true; stopPoll(); listGen.incrementAndGet(); detailGen.incrementAndGet(); }
    @Override public void onResume() { paused = false; if (!visible || destroyed) return; if (!projectsLoaded) loadProjects(); loadList(true); if (!curTaskId.isEmpty()) loadDetail(curTaskId, openSeq, true); schedulePoll(); }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility); winVisible = (visibility == View.VISIBLE);
        if (!winVisible) { stopPoll(); listGen.incrementAndGet(); detailGen.incrementAndGet(); } else if (canPoll()) schedulePoll();
    }
    @Override public boolean onBackPressed() {
        if (activePopup != null && activePopup.isShowing()) { dismissPopup(); return true; }
        if (activeTaskDialog != null && activeTaskDialog.isShowing()) { activeTaskDialog.dismiss(); return true; }
        if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; }
        if (!curTaskId.isEmpty()) { exitDetail(); return true; }
        return false;
    }
    @Override public void applyTheme(NativeTheme next) { if (next == null) return; theme = next; setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark)); pageWrap.applyTheme(next); render(); }
    @Override public void setInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (insetL == nl && insetT == nt && insetR == nr && insetB == nb) return;
        insetL = nl; insetT = nt; insetR = nr; insetB = nb; scrollView.setPadding(insetL, insetT, insetR, 0); pageWrap.setBottomInset(insetB);
    }
    @Override public void onStreamEvent(NativeStreamEvent ev) { if (canPoll() && ev instanceof NativeStreamEvent.SchedSignal) { loadList(true); if (!curTaskId.isEmpty()) loadDetail(curTaskId, openSeq, true); } }
    @Override public void onLanguageChanged() { if (!destroyed) { render(); updateHeader(); } }
    @Override public void destroy() { destroyed = true; visible = false; paused = false; pendingNewProjectId = null; stopPoll(); listGen.incrementAndGet(); detailGen.incrementAndGet(); projGen.incrementAndGet(); dismissOverlays(); ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    private boolean canPoll() { return visible && !paused && winVisible && !destroyed; }
    private void schedulePoll() { stopPoll(); if (canPoll()) ui.postDelayed(pollTask, POLL_MS); }
    private void stopPoll() { ui.removeCallbacks(pollTask); }
    private void resetDetail(String nextId) { curTaskId = nextId; openSeq++; taskDetail = null; expandedRuns.clear(); detailGen.incrementAndGet(); lastDetailMinuteBucket = -1L; lastDetailPauseMode = ""; scrollView.scrollTo(0, 0); }
    private void enterDetail(String id) { pendingNewProjectId = null; resetDetail(id); render(); updateHeader(); loadDetail(id, openSeq, false); }
    private void exitDetail() { resetDetail(""); render(); updateHeader(); }
    private void updateHeader() {
        if (!visible || destroyed || host == null) return;
        if (!curTaskId.isEmpty()) {
            SchedModels.SchedTask t = taskDetail != null ? taskDetail.task() : (schedData != null ? schedData.findTask(curTaskId) : null);
            host.setPageHeader("sched", t != null ? t.name() : NativeTheme.t("定时任务"), t != null ? NativeSchedClient.freqText(t.freq()) : ""); return;
        }
        String sub = "";
        if (schedData != null) {
            int onCnt = 0; long nx = 0L;
            for (SchedModels.SchedTask t : schedData.tasks()) if (t.on()) { onCnt++; if (t.nextAt() > 0L && (nx == 0L || t.nextAt() < nx)) nx = t.nextAt(); }
            sub = NativeTheme.f("{0} 个开着", onCnt) + (nx > 0L ? " · " + NativeTheme.f("下次 {0}", NativeSchedClient.whenText(nx)) : "");
        }
        host.setPageHeader("sched", NativeTheme.t("定时任务"), sub);
    }
    private void loadProjects() {
        final int gen = projGen.incrementAndGet();
        runIo(() -> { NativeSchedClient.ProjectsResult r = NativeSchedClient.fetchProjects(appCtx); postUi(() -> {
            if (gen != projGen.get()) return;
            if (r.ok()) { boolean ch = !projectsLoaded || !r.projects().equals(projects); projects = r.projects(); projectsLoaded = true; if (ch) render(); }
            String pid = pendingNewProjectId; pendingNewProjectId = null; if (pid != null && visible && !destroyed && curTaskId.isEmpty()) openTaskDialog(null, null, pid);
        }); }, null);
    }
    private void loadList(boolean poll) {
        final int gen = listGen.incrementAndGet();
        runIo(() -> { NativeSchedClient.ListResult r = NativeSchedClient.fetchSchedList(appCtx); postUi(() -> {
            if (gen != listGen.get()) return;
            if (!r.ok() || r.data() == null) { listError = r.error().isEmpty() ? "?" : r.error(); if (curTaskId.isEmpty()) render(); return; }
            long mb = System.currentTimeMillis() / 60_000L; boolean same = r.data().equals(schedData) && listError.isEmpty() && mb == lastListMinuteBucket;
            schedData = r.data(); listError = ""; if (curTaskId.isEmpty()) lastListMinuteBucket = mb; updateHeader(); if ((!poll || !same) && curTaskId.isEmpty()) render();
        }); }, null);
    }
    private void loadDetail(String id, int seq, boolean poll) {
        if (id == null || id.isEmpty()) return; final int gen = detailGen.incrementAndGet();
        runIo(() -> { NativeSchedClient.DetailResult r = NativeSchedClient.fetchSchedDetail(appCtx, id); postUi(() -> {
            if (gen != detailGen.get() || !id.equals(curTaskId) || seq != openSeq) return;
            if (!r.ok() || r.detail() == null) { if (!poll) toast(NativeTheme.f("任务详情读取失败：{0}", r.error())); if (taskDetail == null || r.statusCode() == 404) exitDetail(); return; }
            long now = System.currentTimeMillis(), mb = now / 60_000L; String pm = r.detail().task().pauseMode(now);
            boolean same = r.detail().equals(taskDetail) && mb == lastDetailMinuteBucket && pm.equals(lastDetailPauseMode);
            taskDetail = r.detail(); lastDetailMinuteBucket = mb; lastDetailPauseMode = pm; updateHeader(); if (!poll || !same) render();
        }); }, null);
    }
    private void render() { if (destroyed || theme == null) return; body.removeAllViews(); if (!curTaskId.isEmpty()) renderDetail(); else renderList(); }

    private void renderList() {
        Context c = getContext(); LinearLayout top = hBox(c);
        top.addView(tv(c, theme, 13f, false, theme.fgSub, NativeTheme.t("定时任务")), new LinearLayout.LayoutParams(0, WC, 1f));
        top.addView(PageShellKit.StyledButton.makeButton(c, theme, "+ " + NativeTheme.t("新建定时任务"), "primary", true, () -> openTaskDialog(null, null, "")));
        body.addView(top, llp(MP, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G2_DP)));
        if (schedData == null && !listError.isEmpty()) { addBanner(c, "err", NativeTheme.f("定时任务读取失败：{0}", listError)); return; }
        if (schedData == null) { body.addView(tv(c, theme, 13.5f, false, theme.fgMuted, NativeTheme.t("加载中…")), llp(MP, WC, 0, theme.dp(12), 0, 0)); return; }
        if (!listError.isEmpty()) addBanner(c, "warn", NativeTheme.f("刷新失败，显示的是上次读到的：{0}", listError));
        for (SchedModels.MissedItem mi : schedData.missed()) { SchedModels.SchedTask mt = schedData.findTask(mi.taskId()); if (mt != null) body.addView(buildMissedCard(c, mt, mi), llp(MP, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G2_DP))); }
        TextView note = tv(c, theme, 12.5f, false, theme.fgSub, NativeTheme.t("到点在指定目录自动运行，结果存为会话；无人值守期间需确认的操作自动拒绝，错过任务按各任务策略处理。"));
        note.setLineSpacing(theme.dpF(3f), 1f); note.setBackground(roundBg(theme.tokens.bg2, 12f, 0, 0)); note.setPadding(theme.dp(12), theme.dp(9), theme.dp(12), theme.dp(9));
        body.addView(note, llp(MP, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G3_DP)));

        List<SchedModels.SchedTask> all = schedData.tasks(), shown = new ArrayList<>();
        if (!all.isEmpty()) {
            FormControlsKit.SegmentedBar seg = new FormControlsKit.SegmentedBar(c, theme);
            seg.setOptions(new String[]{"all", "on", "off"}, new String[]{NativeTheme.t("全部"), NativeTheme.t("开着的"), NativeTheme.t("关着的")});
            seg.setSelected(listFilter); seg.setOnSelect(id -> { if (!id.equals(listFilter)) { listFilter = id; render(); } });
            body.addView(seg, llp(WC, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G2_DP)));
        }
        for (SchedModels.SchedTask t : all) if ("all".equals(listFilter) || ("on".equals(listFilter) ? t.on() : !t.on())) shown.add(t);
        Set<String> blocked = schedData.allowLogin() ? Set.of() : schedData.loginTasks();
        PageShellKit.CardList card = new PageShellKit.CardList(c, theme);
        if (shown.isEmpty()) card.addRow(emptyTv(c, NativeTheme.t(all.isEmpty() ? "还没有定时任务。比如每天早上让它看一眼 CI。" : "没有")));
        else for (SchedModels.SchedTask t : shown) card.addRow(buildTaskRow(c, t, blocked.contains(t.id())));
        body.addView(card);
        body.addView(new PageShellKit.SectionHeader(c, theme, NativeTheme.t("花费与额度"))); body.addView(buildBudgetCard(c, schedData.budget()));
        body.addView(new PageShellKit.SectionHeader(c, theme, NativeTheme.t("订阅账户"))); body.addView(buildAllowLoginCard(c, schedData.allowLogin(), blocked.size()));
        body.addView(new PageShellKit.SectionHeader(c, theme, NativeTheme.t("叫醒"))); body.addView(buildWakeCard(c));
    }

    private void addBanner(Context c, String k, String m) { PageShellKit.BannerView bv = new PageShellKit.BannerView(c, theme, k, m); bv.setAction(NativeTheme.t("重试"), () -> { listError = ""; render(); loadList(false); }); body.addView(bv, llp(MP, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G3_DP))); }
    private View buildMissedCard(Context c, SchedModels.SchedTask t, SchedModels.MissedItem mi) {
        LinearLayout card = vBox(c), top = hBox(c), acts = hBox(c); card.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
        card.setBackground(roundBg(ThemeTokens.withAlpha(theme.warnColor, theme.dark ? 0x24 : 0x1A), 12f, theme.tokens.rules.isHardEdge() ? 1.5f : 1f, theme.tokens.rules.isHardEdge() ? theme.warnColor : ThemeTokens.withAlpha(theme.warnColor, 0x60)));
        ImageView ic = iv(c); ThemeIcons.applyTo(ic, "ic_tool_clock", theme.warnColor); top.addView(ic, llp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(8), 0));
        top.addView(tv(c, theme, 13.5f, false, theme.fg, NativeTheme.t("错过 1 次：") + NativeTheme.f("「{0}」{1}", t.name(), NativeSchedClient.whenText(mi.at()))), new LinearLayout.LayoutParams(0, WC, 1f));
        acts.setGravity(Gravity.END); boolean busy = inFlight.contains("missed:" + mi.taskId() + ":" + mi.at());
        TextView rb = PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t("立即补跑"), "primary", true, () -> handleMissed(mi, "run")); rb.setEnabled(!busy);
        TextView sb = PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t("忽略"), "ghost", true, () -> handleMissed(mi, "skip")); sb.setEnabled(!busy);
        acts.addView(rb, llp(WC, WC, 0, theme.dp(8), theme.dp(8), 0)); acts.addView(sb, llp(WC, WC, 0, theme.dp(8), 0, 0));
        card.addView(top); card.addView(acts); return card;
    }
    private View buildTaskRow(Context c, SchedModels.SchedTask t, boolean blocked) {
        LinearLayout row = hBox(c), col = vBox(c), sub = hBox(c), pills = hBox(c);
        row.setPadding(0, theme.dp(11), 0, theme.dp(11)); row.setClickable(true); row.setFocusable(true); row.setOnClickListener(v -> enterDetail(t.id()));
        TextView name = tv(c, theme, 14.5f, true, theme.fg, t.name()); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END); col.addView(name);
        SchedModels.ProjectBrief p = findProject(t.projectId());
        String nx = t.on() ? (t.nextAt() > 0L ? NativeTheme.f("下次 {0}", NativeSchedClient.whenText(t.nextAt())) : NativeTheme.t("不会再跑")) : NativeTheme.t("已关");
        int availPx = Math.max(theme.dp(180), Math.min((getWidth() > 0 ? getWidth() : c.getResources().getDisplayMetrics().widthPixels) - insetL - insetR, theme.dp(SkinPageMetrics.PAGE_MAX_W_NARROW_DP)) - theme.dp(112));
        TextView freqTv = tv(c, theme, 12.5f, false, theme.fgMuted, NativeSchedClient.freqText(t.freq())); freqTv.setSingleLine(true); freqTv.setEllipsize(TextUtils.TruncateAt.END); freqTv.setMaxWidth((int) (availPx * (p != null ? 0.36f : 0.52f))); sub.addView(freqTv);
        if (p != null) { sub.addView(tv(c, theme, 12.5f, false, theme.fgMuted, " · ")); sub.addView(makeProjectDot(c, p.color()), llp(theme.dp(7), theme.dp(7), 0, 0, theme.dp(4), 0)); TextView pTv = tv(c, theme, 12.5f, false, theme.fgMuted, p.name()); pTv.setSingleLine(true); pTv.setEllipsize(TextUtils.TruncateAt.END); pTv.setMaxWidth((int) (availPx * 0.24f)); sub.addView(pTv); }
        TextView nxTv = tv(c, theme, 12.5f, false, theme.fgMuted, " · " + nx); nxTv.setSingleLine(true); nxTv.setEllipsize(TextUtils.TruncateAt.END);
        sub.addView(nxTv, new LinearLayout.LayoutParams(0, WC, 1f)); col.addView(sub, llp(MP, WC, 0, theme.dp(3), 0, 0));
        if (blocked) pills.addView(new PageShellKit.StatusPill(c, theme, "err", NativeTheme.t("订阅账户 · 不会跑"), false), llp(WC, WC, 0, 0, theme.dp(6), 0));
        else if (!t.projectId().isEmpty() && p == null && projectsLoaded) pills.addView(new PageShellKit.StatusPill(c, theme, "err", NativeTheme.t("项目已删除 · 不会跑"), false), llp(WC, WC, 0, 0, theme.dp(6), 0));
        if (schedData != null && schedData.running().contains(t.id())) pills.addView(new PageShellKit.StatusPill(c, theme, "acc", NativeTheme.t("在跑"), true));
        else if (t.last() != null) pills.addView(new PageShellKit.StatusPill(c, theme, "ok".equals(t.last().st()) ? "ok" : ("err".equals(t.last().st()) ? "err" : "neutral"), NativeSchedClient.whenText(t.last().at()), false));
        else pills.addView(new PageShellKit.StatusPill(c, theme, "neutral", NativeTheme.t("没跑过"), false));
        pills.setOnClickListener(v -> enterDetail(t.id())); HorizontalScrollView pillsScroll = new HorizontalScrollView(c); pillsScroll.setHorizontalScrollBarEnabled(false); pillsScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        pillsScroll.addView(pills, new HorizontalScrollView.LayoutParams(WC, WC)); col.addView(pillsScroll, llp(MP, WC, 0, theme.dp(6), 0, 0)); row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        FormControlsKit.ToggleSwitch sw = makeToggle(c, t.on(), !inFlight.contains("toggle:" + t.id()), NativeTheme.t("开关"));
        sw.setOnCheckedChange(on -> toggleTask(t.id(), on, sw)); row.addView(sw, llp(WC, WC, theme.dp(12), 0, 0, 0)); return row;
    }
    private View buildBudgetCard(Context c, SchedModels.Budget b) {
        PageShellKit.CardList card = new PageShellKit.CardList(c, theme); double fx = schedData != null ? schedData.fxRate() : 0.0;
        LinearLayout r1 = hBox(c), col = vBox(c); r1.setPadding(0, theme.dp(11), 0, theme.dp(11));
        col.addView(tv(c, theme, 14f, true, theme.fg, b.daily() > 0.0 ? NativeTheme.f("今天 {0} / 每日上限 {1}", NativeSchedClient.costText(b.today(), fx), NativeSchedClient.costText(b.daily(), fx)) : NativeTheme.f("今天 {0} · 不设每日上限", NativeSchedClient.costText(b.today(), fx))));
        if (b.daily() > 0.0) {
            float frac = (float) Math.max(0.0, Math.min(1.0, b.today() / b.daily()));
            LinearLayout bar = hBox(c); bar.setBackground(roundBg(theme.tokens.bg3, 3f, 0, 0));
            View fill = new View(c); fill.setBackground(roundBg(frac >= 1f ? theme.errColor : theme.accent, 3f, 0, 0));
            bar.addView(fill, new LinearLayout.LayoutParams(0, MP, frac)); bar.addView(new View(c), new LinearLayout.LayoutParams(0, MP, 1f - frac));
            col.addView(bar, llp(MP, theme.dp(6), 0, theme.dp(7), 0, 0));
        }
        col.addView(tv(c, theme, 12.5f, false, theme.fgMuted, NativeTheme.t("达上限后跳过当日剩余任务（仅统计官方接口费用，第三方调用不计入）。")), llp(MP, WC, 0, theme.dp(4), 0, 0));
        r1.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        r1.addView(PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t("改上限"), "ghost", true, () -> openBudgetDialog(b.daily())), llp(WC, WC, theme.dp(10), 0, 0, 0));
        card.addRow(r1); SchedModels.MonthStats m = b.month();
        card.addRow(new FormControlsKit.SettingRow(c, theme, NativeTheme.f("本月 {0} · 跑了 {1} 次", NativeSchedClient.costText(m.cost(), fx), m.runs()), NativeTheme.f("成功 {0} · 失败 {1} · 跳过 {2}", m.ok(), m.err(), m.skip()), null));
        return card;
    }
    private View buildAllowLoginCard(Context c, boolean allowLogin, int blockedCount) {
        PageShellKit.CardList card = new PageShellKit.CardList(c, theme);
        FormControlsKit.ToggleSwitch sw = makeToggle(c, allowLogin, !inFlight.contains("allow-login"), NativeTheme.t("允许用订阅账户跑"));
        sw.setOnCheckedChange(on -> handleAllowLogin(on, sw));
        LinearLayout wrap = vBox(c); wrap.addView(new FormControlsKit.SettingRow(c, theme, NativeTheme.t("允许用订阅账户跑"), NativeTheme.t("个人订阅默认禁用定时任务；开启前请确认符合上游服务条款（API Key 不受限）。"), sw));
        if (blockedCount > 0) wrap.addView(tv(c, theme, 12.5f, false, theme.warnColor, NativeTheme.f("{0} 个任务会用订阅账户，现在不会跑", blockedCount)), llp(MP, WC, 0, 0, 0, theme.dp(10)));
        card.addRow(wrap); return card;
    }
    private View buildWakeCard(Context c) {
        PageShellKit.CardList card = new PageShellKit.CardList(c, theme);
        card.addRow(new FormControlsKit.SettingRow(c, theme, NativeTheme.t("App 活着就准点跑"), NativeTheme.t("计时在网关里：App 开着或在后台运行时到点就跑；被系统清掉、关机时会错过，下次打开按任务的「错过了」设置处理。"), null));
        FormControlsKit.SettingRow r2 = new FormControlsKit.SettingRow(c, theme, NativeTheme.t("后台运行"), NativeTheme.t("锁屏后要能接着跑完，得允许后台运行、不被省电策略冻结"),
            PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t("去设置"), "ghost", true, () -> { if (host != null) host.openSettings("run"); }));
        r2.setCompactControl(true); card.addRow(r2); return card;
    }

    private void renderDetail() {
        Context c = getContext(); LinearLayout top = hBox(c);
        top.addView(PageShellKit.StyledButton.makeButton(c, theme, "← " + NativeTheme.t("返回"), "ghost", true, this::exitDetail));
        top.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        if (taskDetail != null) {
            SchedModels.SchedTask x = taskDetail.task();
            top.addView(PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t("编辑"), "ghost", true, () -> openTaskDialog(x, null, "")), llp(WC, WC, 0, 0, theme.dp(6), 0));
            ImageView more = iv(c); more.setContentDescription(NativeTheme.t("更多")); more.setClickable(true); more.setFocusable(true); more.setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));
            ThemeIcons.applyTo(more, "ic_more_horiz", theme.fgSub); more.setOnClickListener(v -> showTaskMenu(v, x)); top.addView(more, new LinearLayout.LayoutParams(theme.dp(36), theme.dp(34)));
        }
        body.addView(top, llp(MP, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G3_DP)));
        if (taskDetail == null) { body.addView(tv(c, theme, 13.5f, false, theme.fgMuted, NativeTheme.t("加载中…")), llp(MP, WC, 0, theme.dp(12), 0, 0)); return; }
        SchedModels.SchedTask x = taskDetail.task(); double fx = schedData != null ? schedData.fxRate() : 0.0;
        PageShellKit.CardList stCard = new PageShellKit.CardList(c, theme);
        FormControlsKit.ToggleSwitch sw = makeToggle(c, x.on(), !inFlight.contains("toggle:" + x.id()), NativeTheme.t("开关")); sw.setOnCheckedChange(on -> toggleTask(x.id(), on, sw));
        stCard.addRow(new FormControlsKit.SettingRow(c, theme, NativeTheme.t(x.on() ? "开着" : "关着"),
            NativeSchedClient.freqText(x.freq()) + " · " + (x.on() ? (x.nextAt() > 0L ? NativeTheme.f("下次 {0}", NativeSchedClient.whenText(x.nextAt())) : NativeTheme.t("不会再跑")) : NativeTheme.t("不会自己跑")), sw));
        String pm = x.pauseMode(System.currentTimeMillis()); TextView pBtn = makePickerBtn(c, theme, NativeSchedClient.pauseLabel(pm), v -> showPauseMenu(v, x, pm)); pBtn.setEnabled(!inFlight.contains("pause:" + x.id()));
        FormControlsKit.SettingRow pr = new FormControlsKit.SettingRow(c, theme, NativeTheme.t("暂停一阵"), "until".equals(pm) ? NativeTheme.f("暂停到 {0}，到时间自动恢复", NativeSchedClient.whenText(x.pausedUntil())) : NativeTheme.t("到时间自动恢复"), pBtn);
        pr.setCompactControl(true); stCard.addRow(pr); body.addView(stCard);
        body.addView(new PageShellKit.SectionHeader(c, theme, NativeTheme.t("要做的事")));
        PageShellKit.CardList pCard = new PageShellKit.CardList(c, theme); pCard.setContentPaddingDp(13, 12);
        TextView pTv = tv(c, theme, 14f, false, theme.fg, x.prompt()); pTv.setLineSpacing(theme.dpF(4f), 1f); pCard.addRow(pTv); body.addView(pCard);
        body.addView(new PageShellKit.SectionHeader(c, theme, NativeTheme.t("怎么跑")));
        PageShellKit.CardList kvCard = new PageShellKit.CardList(c, theme); kvCard.setContentPaddingDp(13, 10);
        SchedModels.ProjectBrief proj = findProject(x.projectId()); boolean warn = proj == null && !x.projectId().isEmpty() && projectsLoaded;
        String[][] pairs = NativeSchedClient.buildKvPairs(x, proj, fx, projectsLoaded); LinearLayout grid = vBox(c);
        for (int i = 0; i < pairs.length; i++) {
            LinearLayout r = hBox(c); r.setGravity(Gravity.TOP); TextView k = tv(c, theme, 13f, false, theme.fgMuted, pairs[i][0]); k.setMinWidth(theme.dp(88));
            r.addView(k, llp(WC, WC, 0, 0, theme.dp(10), 0));
            if (i == 0 && proj != null) r.addView(makeProjectDot(c, proj.color()), llp(theme.dp(8), theme.dp(8), 0, theme.dp(5), theme.dp(5), 0));
            r.addView(tv(c, theme, 13f, false, (i == 0 && warn) ? theme.warnColor : theme.fg, pairs[i][1]), new LinearLayout.LayoutParams(0, WC, 1f));
            grid.addView(r, llp(MP, WC, 0, i == 0 ? 0 : theme.dp(6), 0, 0));
        }
        kvCard.addRow(grid); body.addView(kvCard);
        LinearLayout runHead = hBox(c); LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, WC, 1f); rlp.setMarginEnd(theme.dp(8));
        runHead.addView(tv(c, theme, 15.5f, true, theme.fg, NativeTheme.t("运行记录")), rlp);
        TextView runBtn = PageShellKit.StyledButton.makeButton(c, theme, NativeTheme.t(taskDetail.running() ? "在跑…" : "立刻跑一次"), "primary", true, () -> runTaskNow(x, false));
        runBtn.setEnabled(!(taskDetail.running() || inFlight.contains("run:" + x.id()))); runHead.addView(runBtn); body.addView(runHead, llp(MP, WC, 0, theme.dp(SkinPageMetrics.G4_DP), 0, theme.dp(SkinPageMetrics.G2_DP)));
        FormControlsKit.SegmentedBar rseg = new FormControlsKit.SegmentedBar(c, theme); rseg.setOptions(new String[]{"all", "bad"}, new String[]{NativeTheme.t("全部"), NativeTheme.t("没成的")});
        rseg.setSelected(runFilter); rseg.setOnSelect(id -> { if (!id.equals(runFilter)) { runFilter = id; render(); } }); body.addView(rseg, llp(WC, WC, 0, 0, 0, theme.dp(SkinPageMetrics.G2_DP)));
        PageShellKit.CardList runCard = new PageShellKit.CardList(c, theme); List<SchedModels.RunRecord> filtered = new ArrayList<>();
        for (SchedModels.RunRecord r : taskDetail.runs()) if ("all".equals(runFilter) || !"ok".equals(r.st())) filtered.add(r);
        if (filtered.isEmpty()) runCard.addRow(emptyTv(c, NativeTheme.t("还没跑过"))); else for (SchedModels.RunRecord r : filtered) runCard.addRow(buildRunRow(c, r, fx));
        if (taskDetail.runsTotal() > taskDetail.runs().size()) { TextView foot = tv(c, theme, 12f, false, theme.fgMuted, NativeTheme.f("只列出最近 {0} 次，一共跑过 {1} 次", taskDetail.runs().size(), taskDetail.runsTotal())); foot.setPadding(0, theme.dp(10), 0, theme.dp(10)); runCard.addRow(foot); }
        body.addView(runCard);
    }

    private View buildRunRow(Context c, SchedModels.RunRecord r, double fx) {
        LinearLayout wrap = vBox(c), row = hBox(c), col = vBox(c); wrap.setPadding(0, theme.dp(10), 0, theme.dp(10));
        boolean openSess = !r.sid().isEmpty() && !r.trial(), hasMd = !openSess && !r.full().isEmpty(), exp = hasMd && expandedRuns.contains(r.expandKey());
        FrameLayout badge = new FrameLayout(c); int icCol = "ok".equals(r.st()) ? theme.okColor : ("err".equals(r.st()) ? theme.errColor : theme.fgMuted);
        badge.setBackground(roundBg("ok".equals(r.st()) ? ThemeTokens.withAlpha(theme.okColor, 0x24) : ("err".equals(r.st()) ? theme.tokens.rules.errBgColor(theme.tokens, theme.dark) : theme.tokens.bg3), 999f, 0, 0));
        ImageView stIv = iv(c); ThemeIcons.applyTo(stIv, "ok".equals(r.st()) ? "ic_check" : ("err".equals(r.st()) ? "ic_close" : "ic_skip"), icCol);
        badge.addView(stIv, new FrameLayout.LayoutParams(theme.dp(12), theme.dp(12), Gravity.CENTER)); row.addView(badge, llp(theme.dp(22), theme.dp(22), 0, 0, theme.dp(10), 0));
        col.addView(tv(c, theme, 13.5f, false, theme.fg, r.msg().isEmpty() ? "—" : r.msg()));
        List<String> meta = new ArrayList<>(5); meta.add(NativeSchedClient.whenText(r.at()));
        if (r.dur() > 0L) meta.add(NativeSchedClient.durText(r.dur())); if (!"skip".equals(r.st())) meta.add(NativeSchedClient.costText(r.cost(), fx));
        if (r.trial()) meta.add(NativeTheme.t("试跑")); if (r.attempt() > 0) meta.add(NativeTheme.f("第 {0} 次重试", r.attempt()));
        col.addView(tv(c, theme, 12f, false, theme.fgMuted, String.join(" · ", meta)), llp(MP, WC, 0, theme.dp(2), 0, 0)); row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        if (openSess) { row.addView(tv(c, theme, 12f, true, theme.accent, NativeTheme.t("打开")), llp(WC, WC, theme.dp(6), 0, theme.dp(2), 0)); ImageView ch = iv(c); ThemeIcons.applyTo(ch, "ic_chev_right", theme.fgMuted); row.addView(ch, new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16))); }
        else if (hasMd) { ImageView ch = iv(c); ThemeIcons.applyTo(ch, exp ? "ic_chev_up" : "ic_chev_down", theme.fgMuted); row.addView(ch, llp(theme.dp(16), theme.dp(16), theme.dp(6), 0, 0, 0)); }
        wrap.addView(row);
        if (exp) {
            LinearLayout mdBox = vBox(c); mdBox.setBackground(roundBg(theme.tokens.bg2, 10f, 0, 0)); mdBox.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
            NativeMarkdownListHelper.renderInto(c, theme, mdBox, r.full(), url -> { if (host != null) host.openBrowser(url); }); wrap.addView(mdBox, llp(MP, WC, theme.dp(32), theme.dp(8), 0, 0));
        }
        if (openSess || hasMd) {
            wrap.setClickable(true); wrap.setFocusable(true);
            wrap.setOnClickListener(v -> { if (openSess) { if (host != null) host.openSession(r.sid(), ""); } else { String k = r.expandKey(); if (!expandedRuns.remove(k)) expandedRuns.add(k); render(); } });
        }
        return wrap;
    }

    private void showTaskMenu(View a, SchedModels.SchedTask x) {
        openPopup(a, List.of(new MenuOpt(NativeTheme.t("立刻跑一次"), "ic_play", false, false, () -> runTaskNow(x, false)),
            new MenuOpt(NativeTheme.t("编辑"), "ic_tool_edit", false, false, () -> openTaskDialog(x, null, "")),
            new MenuOpt(NativeTheme.t("复制一份"), "ic_copy", false, false, () -> openTaskDialog(null, x, "")),
            new MenuOpt(NativeTheme.t("导出 JSON（复制到剪贴板）"), "ic_share", false, false, () -> { if (host != null) host.copyText(x.name(), x.exportJson()); }),
            new MenuOpt(NativeTheme.t("删除"), "ic_trash", true, false, () -> confirmDelete(x))));
    }
    private void showPauseMenu(View a, SchedModels.SchedTask x, String cur) {
        openPopup(a, List.of(new MenuOpt(NativeTheme.t("不暂停"), "", false, "none".equals(cur), () -> pauseTask(x.id(), "none")),
            new MenuOpt(NativeTheme.t("跳过下一次"), "", false, "skip".equals(cur), () -> pauseTask(x.id(), "skip")),
            new MenuOpt(NativeTheme.t("暂停 1 天"), "", false, false, () -> pauseTask(x.id(), "1d")),
            new MenuOpt(NativeTheme.t("暂停 1 周"), "", false, false, () -> pauseTask(x.id(), "1w"))));
    }
    private void openTaskDialog(SchedModels.SchedTask editTask, SchedModels.SchedTask copySource, String presetProjectId) {
        if (destroyed) return; pendingNewProjectId = null; dismissTaskDialog();
        activeTaskDialog = new SchedTaskDialog(getContext(), theme, editTask, copySource, presetProjectId, projects, schedData != null ? schedData.fxRate() : 0.0, io, new SchedTaskDialog.Callbacks() {
            @Override public void onSaved(SchedModels.SchedTask s, boolean isEdit) { if (destroyed) return; toast(isEdit ? NativeTheme.t("已保存") : NativeTheme.f("已创建：{0}", NativeSchedClient.freqText(s.freq()))); if (host != null) host.onDataMutated("/api/sched"); enterDetail(s.id()); loadList(false); }
            @Override public void onTrialRun(SchedModels.SchedTask task) { runTaskNow(task, true); }
            @Override public void onToast(String msg) { toast(msg); }
            @Override public void onDismissed() { activeTaskDialog = null; }
        });
        activeTaskDialog.show();
    }
    private void openBudgetDialog(double cur) {
        Context c = getContext(); FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(c, theme, NativeTheme.t("改上限"), 420);
        TextView desc = tv(c, theme, 13f, false, theme.fgSub, NativeTheme.t("每日上限（美元，0 = 不设）。定时任务当天累计花费到这里就跳过其余任务。")); desc.setLineSpacing(theme.dpF(3f), 1f);
        dlg.body().addView(desc, llp(MP, WC, 0, 0, 0, theme.dp(10)));
        EditText et = makeEdit(c, theme, "0", false); et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(cur == Math.floor(cur) ? String.valueOf((long) cur) : String.valueOf(cur)); dlg.body().addView(et);
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(NativeTheme.t("保存"), "primary", () -> {
            double daily = Math.max(0.0, NativeSchedClient.parseDblOr(et.getText() == null ? "" : et.getText().toString().trim(), 0.0)); dlg.dismiss();
            runGuarded("budget", () -> NativeSchedClient.updateBudget(appCtx, daily), r -> { if (!r.ok()) toast(r.error()); else { if (host != null) host.onDataMutated("/api/sched/budget"); loadList(false); } }, null);
        });
        showTrackedDialog(dlg);
    }
    private void handleAllowLogin(boolean on, FormControlsKit.ToggleSwitch sw) {
        if (!on) { sendAllowLogin(false, sw); return; }
        confirmDlg(NativeTheme.t("允许用订阅账户跑"), NativeTheme.t("用订阅账户跑定时任务？\n\n定时任务会在没人看着的时候自动跑。无人值守使用以 Google Antigravity 条款为准，请自己确认你的用法符合条款；条款以后收紧，这一项可能要关掉。"), NativeTheme.t("确定"), "primary", () -> sendAllowLogin(true, sw), () -> { sw.setChecked(false, false); if (!sw.isAttachedToWindow()) render(); });
    }
    private void sendAllowLogin(boolean on, FormControlsKit.ToggleSwitch sw) { runSwitch("allow-login", sw, on, () -> NativeSchedClient.setAllowLogin(appCtx, on), r -> { if (!r.ok()) { sw.setChecked(!on, false); toast(r.error()); render(); } else { toast(NativeTheme.t(on ? "已允许用订阅账户跑定时任务" : "已关闭：订阅账户不跑定时任务")); if (host != null) host.onDataMutated("/api/sched/allow-login"); loadList(false); } }); }
    private void toggleTask(String id, boolean on, FormControlsKit.ToggleSwitch sw) { runSwitch("toggle:" + id, sw, on, () -> NativeSchedClient.toggleTask(appCtx, id, on), r -> { if (!r.ok() || r.task() == null) { sw.setChecked(!on, false); toast(r.error()); render(); } else { toast(on ? NativeTheme.f("已打开：{0}", NativeSchedClient.freqText(r.task().freq())) : NativeTheme.t("已关掉")); if (host != null) host.onDataMutated("/api/sched"); loadList(false); if (id.equals(curTaskId)) loadDetail(id, openSeq, false); } }); }
    private void pauseTask(String id, String mode) { runGuarded("pause:" + id, () -> NativeSchedClient.pauseTask(appCtx, id, mode), r -> { if (!r.ok()) { toast(r.error()); render(); } else { if (host != null) host.onDataMutated("/api/sched"); loadList(false); if (id.equals(curTaskId)) loadDetail(id, openSeq, false); } }, this::render); }
    private void runTaskNow(SchedModels.SchedTask t, boolean trial) {
        runGuarded("run:" + t.id(), () -> NativeSchedClient.runTaskNow(appCtx, t.id(), trial), r -> {
            if (!r.ok()) toast(r.error().isEmpty() ? NativeTheme.t("没能开始（条件不满足或今天的额度用完了，看运行记录）") : r.error());
            else { toast(NativeTheme.t(r.queued() ? "有别的对话在跑：已排队，轮到了就跑" : (trial ? "试跑开始：不计入记录，结果在新对话里" : "已开始：会话出现在「最近」里，跑完按设置通知"))); if (host != null) host.onDataMutated("/api/sched"); }
            render(); ui.postDelayed(() -> { if (canPoll()) { loadList(true); if (!curTaskId.isEmpty()) loadDetail(curTaskId, openSeq, true); } }, 800L);
        }, this::render);
    }
    private void handleMissed(SchedModels.MissedItem mi, String act) { runGuarded("missed:" + mi.taskId() + ":" + mi.at(), () -> NativeSchedClient.handleMissed(appCtx, mi.taskId(), mi.at(), act), r -> { toast(r.ok() ? NativeTheme.t("run".equals(act) ? "已开始补跑" : "已忽略本次") : r.error()); if (r.ok() && host != null) host.onDataMutated("/api/sched/missed"); loadList(false); }, this::render); }
    private void confirmDelete(SchedModels.SchedTask x) { confirmDlg(NativeTheme.t("删除"), NativeTheme.f("删除定时任务「{0}」？它的运行记录在界面上就看不到了，存下的对话不受影响。", x.name()), NativeTheme.t("删除"), "danger", () -> runGuarded("del:" + x.id(), () -> NativeSchedClient.deleteTask(appCtx, x.id()), r -> { if (!r.ok()) toast(r.error()); else { toast(NativeTheme.t("已删除")); if (host != null) host.onDataMutated("/api/sched"); exitDetail(); loadList(false); } }, null), null); }

    private void confirmDlg(String title, String txt, String okLbl, String var, Runnable onOk, Runnable onCancel) {
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(getContext(), theme, title, 430);
        TextView m = tv(getContext(), theme, 13.5f, false, theme.fgSub, txt); m.setLineSpacing(theme.dpF(3f), 1f); d.body().addView(m); boolean[] ok = { false };
        d.addFooterButton(NativeTheme.t("取消"), "ghost", d::dismiss); d.addFooterButton(okLbl, var, () -> { ok[0] = true; d.dismiss(); onOk.run(); });
        d.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; if (!ok[0] && onCancel != null) onCancel.run(); }); dismissDialog(); activeDialog = d; d.show();
    }
    private <T> void runSwitch(String k, FormControlsKit.ToggleSwitch sw, boolean on, Supplier<T> work, Consumer<T> onDone) {
        if (!inFlight.add(k)) { sw.setChecked(!on, false); return; } sw.setEnabled(false);
        runIo(() -> { T r = work.get(); postUi(() -> { inFlight.remove(k); sw.setEnabled(true); onDone.accept(r); }); }, () -> { inFlight.remove(k); sw.setEnabled(true); sw.setChecked(!on, false); render(); });
    }
    private <T> void runGuarded(String k, Supplier<T> work, Consumer<T> onDone, Runnable onStart) {
        if (!inFlight.add(k)) return; if (onStart != null) onStart.run();
        runIo(() -> { T r = work.get(); postUi(() -> { inFlight.remove(k); onDone.accept(r); }); }, () -> { inFlight.remove(k); render(); });
    }
    private FormControlsKit.ToggleSwitch makeToggle(Context c, boolean on, boolean en, String desc) { FormControlsKit.ToggleSwitch s = new FormControlsKit.ToggleSwitch(c, theme); s.setChecked(on); s.setEnabled(en); s.setContentDescription(desc); return s; }
    private SchedModels.ProjectBrief findProject(String id) { if (id != null && !id.isEmpty()) for (SchedModels.ProjectBrief p : projects) if (id.equals(p.id())) return p; return null; }
    private View makeProjectDot(Context c, String hex) { View v = new View(c); int col = theme.accent; if (SchedModels.isHexColor(hex)) try { col = Color.parseColor(hex); } catch (IllegalArgumentException ignored) { /* 非法色值回退 */ } v.setBackground(roundBg(col, 2f, 0, 0)); return v; }
    private TextView emptyTv(Context c, String s) { TextView v = tv(c, theme, 13.5f, false, theme.fgMuted, s); v.setGravity(Gravity.CENTER); v.setPadding(0, theme.dp(16), 0, theme.dp(16)); return v; }
    private GradientDrawable roundBg(int fill, float radDp, float sDp, int sCol) { GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(radDp))); if (sDp > 0f) g.setStroke(theme.borderPx(sDp), sCol); return g; }
    private void toast(String msg) { if (host != null && msg != null && !msg.isEmpty()) host.toast(msg); }
    private void runIo(Runnable task, Runnable onReject) { if (destroyed || io.isShutdown()) { if (onReject != null) onReject.run(); return; } try { io.execute(task); } catch (RejectedExecutionException ignored) { /* 页面销毁后已关闭 */ if (onReject != null) onReject.run(); } }
    private void postUi(Runnable r) { ui.post(() -> { if (!destroyed) r.run(); }); }
    private void openPopup(View a, List<MenuOpt> items) { dismissPopup(); PopupWindow p = showMenuPopup(a, theme, items); if (p != null) { activePopup = p; p.setOnDismissListener(() -> { if (activePopup == p) activePopup = null; }); } }
    private void showTrackedDialog(FormControlsKit.GoldenDialog d) { dismissDialog(); activeDialog = d; d.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); d.show(); }
    private void dismissPopup() { PopupWindow p = activePopup; activePopup = null; if (p != null) try { if (p.isShowing()) p.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    private void dismissTaskDialog() { SchedTaskDialog d = activeTaskDialog; activeTaskDialog = null; if (d != null) d.dismiss(); }
    private void dismissOverlays() { dismissPopup(); dismissDialog(); dismissTaskDialog(); }

    static TextView tv(Context c, NativeTheme t, float sp, boolean bold, int col, String text) { TextView v = new TextView(c); v.setIncludeFontPadding(false); v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); v.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); v.setTextColor(col); if (text != null) v.setText(text); return v; }
    static ImageView iv(Context c) { ImageView v = new ImageView(c); v.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return v; }
    static LinearLayout hBox(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    static LinearLayout vBox(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l; }
    static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    static EditText makeEdit(Context c, NativeTheme t, String hint, boolean mono) { EditText et = new EditText(c); et.setIncludeFontPadding(false); et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(mono ? 13.5f : 14f)); et.setTypeface(mono ? t.monoTypeface : t.uiTypeface); et.setTextColor(t.fg); et.setHintTextColor(t.tokens.fg3Decor); if (hint != null) et.setHint(hint); et.setPadding(t.dp(11), t.dp(8), t.dp(11), t.dp(8)); styleInput(et, t); FormControlsKit.applyAccentCursor(et, t); return et; }
    static TextView makePickerBtn(Context c, NativeTheme t, String label, View.OnClickListener onClick) { TextView v = tv(c, t, 13.5f, false, t.fg, label); v.setSingleLine(true); v.setEllipsize(TextUtils.TruncateAt.END); v.setPadding(t.dp(10), t.dp(7), t.dp(10), t.dp(7)); v.setClickable(true); v.setFocusable(true); v.setStateListAnimator(null); styleInput(v, t); v.setCompoundDrawablesWithIntrinsicBounds(null, null, ThemeIcons.get(c, "ic_chev_down", t.fgMuted), null); v.setCompoundDrawablePadding(t.dp(6)); v.setOnClickListener(onClick); return v; }
    private static void styleInput(View v, NativeTheme t) { GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(t.tokens.rules.cornerOrZeroDp(10f))); bg.setStroke(t.borderPx(t.tokens.rules.isHardEdge() ? 1.5f : 1f), t.tokens.rules.isHardEdge() ? t.fg : t.border); v.setBackground(bg); }
    static PopupWindow showMenuPopup(View anchor, NativeTheme t, List<MenuOpt> items) {
        if (anchor == null || !anchor.isAttachedToWindow()) return null;
        Context c = anchor.getContext(); SkinRules r = t.tokens.rules; ScrollView sv = new ScrollView(c); sv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout card = vBox(c); card.setPadding(t.dp(6), t.dp(6), t.dp(6), t.dp(6)); sv.addView(card, new FrameLayout.LayoutParams(MP, WC));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.panelBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(12f))); bg.setStroke(t.borderPx(r.dialogStrokeDp(1f)), r.strokeColor(t.border, t.tokens)); sv.setBackground(bg);
        DisplayMetrics dm = c.getResources().getDisplayMetrics(); int popW = Math.min(t.dp(260), dm.widthPixels - t.dp(24)); PopupWindow pop = new PopupWindow(sv, popW, WC, true);
        for (MenuOpt mo : items) {
            LinearLayout row = hBox(c); row.setPadding(t.dp(10), t.dp(9), t.dp(10), t.dp(9)); row.setClickable(true); row.setFocusable(true);
            String icName = !mo.icon().isEmpty() ? mo.icon() : (mo.selected() ? "ic_check" : "");
            if (!icName.isEmpty()) { ImageView ic = iv(c); ThemeIcons.applyTo(ic, icName, mo.danger() ? t.errColor : (mo.selected() ? t.accent : t.fgSub)); row.addView(ic, llp(t.dp(16), t.dp(16), 0, 0, t.dp(9), 0)); }
            TextView lbl = tv(c, t, 13.5f, mo.selected(), mo.danger() ? t.errColor : (mo.selected() ? t.accent : t.fg), mo.label()); lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END); row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            row.setOnClickListener(v -> { pop.dismiss(); mo.action().run(); }); card.addView(row);
        }
        ThemeDialogHelper.preparePopupWindow(pop, c, null, 0f); int maxH = Math.min(t.dp(340), dm.heightPixels - t.dp(48));
        sv.measure(MeasureSpec.makeMeasureSpec(popW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)); pop.setHeight(Math.min(maxH, sv.getMeasuredHeight()));
        int[] loc = new int[2]; anchor.getLocationInWindow(loc); int x = Math.max(t.dp(8), Math.min(loc[0] + anchor.getWidth() - popW, dm.widthPixels - popW - t.dp(8))), y = loc[1] + anchor.getHeight() + t.dp(2);
        if (y + pop.getHeight() > dm.heightPixels - t.dp(8)) y = Math.max(t.dp(8), loc[1] - pop.getHeight() - t.dp(2));
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y); return pop;
    }
}
