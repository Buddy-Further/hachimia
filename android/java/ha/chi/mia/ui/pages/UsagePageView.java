package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.EnergyModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.UsageModels;
import ha.chi.mia.ui.net.NativeUsageClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 原生「用量」整页（对齐 11-usage.js / 09b-quota-brief.js / 10-settings-device.js）。 */
public final class UsagePageView extends FrameLayout implements CenterPageView {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long POLL_MS = 20_000L, QUOTA_DEBOUNCE_MS = 800L, QUOTA_STALE_MS = 15_000L, QUOTA_AUTO_MS = 60_000L, SESS_SYNC_MS = 15_000L;

    private final CenterPageHost host;
    private final ScrollView scrollView;
    private final PageShellKit.PageWrap pageWrap;
    private final PageShellKit.BannerView errBanner;
    private final LinearLayout acctCard, acctCurBox, acctOthersBox, dailyCard, dailyTableBox, modelsCard, topCard;
    private final UsageChartsView.EnergySectionView energyCard;
    private final GradientDrawable[] cardGds = new GradientDrawable[5];
    private final HardShadowDrawable[] cardHsds = new HardShadowDrawable[5];
    private final TextView acctTitleTv, acctNameTv, acctRefBtn, warnLblTv, dailyTitleTv, dailySubTv, modelsTitleTv, modelsSubTv;
    private final TextView topTitleTv, topSubTv, posterBtn, csvBtn, manageBtn, importTv;
    private final FormControlsKit.ToggleSwitch warnSwitch;
    private final FormControlsKit.SegmentedBar quotaGroupSeg, dailyViewSeg;
    private final UsageChartsView.KpiGrid kpiGrid;
    private final PageShellKit.KpiTile quotaTile, todayTile, monthTile, cacheTile;
    private final UsageChartsView.DailyBarChartView dailyChart;
    private final UsageChartsView.ModelStackedBarView modelBar;
    private final LinearLayout topList;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> { Thread th = new Thread(r, "hachimia-usage-page"); th.setDaemon(true); return th; });
    private final AtomicInteger usageGen = new AtomicInteger(0), acctGen = new AtomicInteger(0), enGen = new AtomicInteger(0), sysGen = new AtomicInteger(0);
    private final Map<String, String> sessionTitles = new HashMap<>();
    private final Set<String> expandedOthers = new HashSet<>();

    private NativeTheme theme;
    private UsageModels.UsageData usageData;
    private NativeUsageClient.AccountOverview accountOv;
    private UsageModels.QuotaLimits cachedLimits;
    private EnergyModels.EnergyReport todayEnergy, detailEnergy;
    private EnergyModels.EnergySystemStats sysStats;
    private FormControlsKit.GoldenDialog activeDialog;
    private String usageErr = "", quotaGroupKey = "", dailyView = "chart", seenDayTz = "", todayEnErr = "", detailEnErr = "", sysErr = "";
    private int insetL, insetT, insetR, insetB;
    private long lastQuotaPollAt, lastAutoAcctAt, lastSessSyncAt;
    private boolean visible, paused, needEnterRefresh, acctBusy, importing, sysBusy;
    private volatile boolean destroyed;
    private final Runnable pollTask = this::onPollTick, quotaTask = () -> { if (visible && !paused && !destroyed) loadAccount(false); };

    public UsagePageView(Context ctx, NativeTheme theme, CenterPageHost host) {
        super(ctx);
        this.theme = theme; this.host = host; this.seenDayTz = curDayTz();
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, theme, SkinPageMetrics.PAGE_MAX_W_WIDE_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC));
        addView(scrollView, new LayoutParams(MP, MP));
        LinearLayout body = pageWrap.content();
        for (int i = 0; i < cardGds.length; i++) { cardGds[i] = new GradientDrawable(); cardHsds[i] = new HardShadowDrawable(); }

        errBanner = new PageShellKit.BannerView(ctx, theme, "warn", ""); errBanner.setVisibility(GONE);
        body.addView(errBanner, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 1. 额度与消费卡
        acctCard = makeCard(ctx);
        acctTitleTv = makeTv(ctx, theme, 15f, true, theme.fg, false, ""); acctNameTv = makeTv(ctx, theme, 13f, false, theme.fgMuted, false, "");
        acctRefBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", true, () -> loadAccount(true));
        acctCard.addView(makeCardHead(ctx, theme, acctTitleTv, acctNameTv, acctRefBtn));
        acctCurBox = makeCol(ctx); acctCard.addView(acctCurBox, new LinearLayout.LayoutParams(MP, WC));
        acctOthersBox = makeCol(ctx); acctCard.addView(acctOthersBox, new LinearLayout.LayoutParams(MP, WC));
        LinearLayout warnRow = new LinearLayout(ctx); warnRow.setOrientation(LinearLayout.HORIZONTAL); warnRow.setGravity(Gravity.CENTER_VERTICAL);
        warnSwitch = new FormControlsKit.ToggleSwitch(ctx, theme); warnSwitch.setChecked(readWarnEnabled(ctx));
        warnSwitch.setOnCheckedChange(on -> UiPrefsStore.putString(getContext().getApplicationContext(), "cc.qbWarn", "{\"quota\":" + on + "}"));
        warnLblTv = makeTv(ctx, theme, 13f, false, theme.fgSub, false, "");
        warnRow.addView(warnSwitch, mlp(WC, WC, 0, 0, theme.dp(10), 0)); warnRow.addView(warnLblTv, new LinearLayout.LayoutParams(0, WC, 1f));
        acctCard.addView(warnRow, mlp(MP, WC, 0, theme.dp(12), 0, 0));
        body.addView(acctCard, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 2. 4 KPI 指标格
        kpiGrid = new UsageChartsView.KpiGrid(ctx, theme.dp(10));
        quotaTile = new PageShellKit.KpiTile(ctx, theme, "", "—", ""); quotaTile.setVisibility(GONE);
        quotaGroupSeg = new FormControlsKit.SegmentedBar(ctx, theme); quotaGroupSeg.setVisibility(GONE);
        quotaGroupSeg.setOnSelect(k -> { quotaGroupKey = k; renderKpis(); });
        quotaTile.addView(quotaGroupSeg, 1, mlp(WC, WC, 0, theme.dp(6), 0, 0));
        todayTile = new PageShellKit.KpiTile(ctx, theme, "", "0", ""); monthTile = new PageShellKit.KpiTile(ctx, theme, "", "0", ""); cacheTile = new PageShellKit.KpiTile(ctx, theme, "", "—", "");
        kpiGrid.addView(quotaTile); kpiGrid.addView(todayTile); kpiGrid.addView(monthTile); kpiGrid.addView(cacheTile);
        body.addView(kpiGrid, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 3. 每天用量（14 天柱图 + 表格切换）
        dailyCard = makeCard(ctx);
        dailyTitleTv = makeTv(ctx, theme, 15f, true, theme.fg, false, ""); dailySubTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted, false, "");
        dailyViewSeg = new FormControlsKit.SegmentedBar(ctx, theme); dailyViewSeg.setOnSelect(v -> { dailyView = "table".equals(v) ? "table" : "chart"; renderDaily(); });
        dailyCard.addView(makeCardHead(ctx, theme, dailyTitleTv, dailySubTv, dailyViewSeg));
        dailyChart = new UsageChartsView.DailyBarChartView(ctx, theme); dailyTableBox = makeCol(ctx); dailyTableBox.setVisibility(GONE);
        dailyCard.addView(dailyChart, new LinearLayout.LayoutParams(MP, WC)); dailyCard.addView(dailyTableBox, new LinearLayout.LayoutParams(MP, WC));
        body.addView(dailyCard, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 4. 按型号占比
        modelsCard = makeCard(ctx); modelsCard.setVisibility(GONE);
        modelsTitleTv = makeTv(ctx, theme, 15f, true, theme.fg, false, ""); modelsSubTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted, false, "");
        modelsCard.addView(makeCardHead(ctx, theme, modelsTitleTv, modelsSubTv, null));
        modelBar = new UsageChartsView.ModelStackedBarView(ctx, theme); modelsCard.addView(modelBar, new LinearLayout.LayoutParams(MP, WC));
        body.addView(modelsCard, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 5. 最费的对话（Top 5）
        topCard = makeCard(ctx);
        topTitleTv = makeTv(ctx, theme, 15f, true, theme.fg, false, ""); topSubTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted, false, "");
        topCard.addView(makeCardHead(ctx, theme, topTitleTv, topSubTv, null));
        topList = makeCol(ctx);
        topCard.addView(topList, new LinearLayout.LayoutParams(MP, WC));
        body.addView(topCard, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 6. 今天耗电 + 明细 + Shizuku 系统估算
        energyCard = new UsageChartsView.EnergySectionView(ctx, theme);
        energyCard.setCallbacks(v -> loadEnergy(false), () -> loadEnergy(false), this::querySystemEnergy, () -> { if (host != null) host.openSettings("device"); });
        body.addView(energyCard, mlp(MP, WC, 0, 0, 0, theme.dp(12)));

        // 7. 底部操作条（月报图 / 导出 CSV / 管理统计数据）
        HorizontalScrollView actsScroll = new HorizontalScrollView(ctx); actsScroll.setHorizontalScrollBarEnabled(false); actsScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout acts = new LinearLayout(ctx); acts.setOrientation(LinearLayout.HORIZONTAL); acts.setGravity(Gravity.CENTER_VERTICAL);
        posterBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "primary", false, this::openPosterDialog);
        csvBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", false, this::exportCsv);
        manageBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", false, this::openManageDialog);
        acts.addView(posterBtn, mlp(WC, WC, 0, 0, theme.dp(8), 0)); acts.addView(csvBtn, mlp(WC, WC, 0, 0, theme.dp(8), 0)); acts.addView(manageBtn, new LinearLayout.LayoutParams(WC, WC));
        actsScroll.addView(acts, new FrameLayout.LayoutParams(WC, WC));
        body.addView(actsScroll, new LinearLayout.LayoutParams(MP, WC));
        importTv = makeTv(ctx, theme, 12.5f, false, theme.tokens.fg3Decor, false, ""); importTv.setVisibility(GONE);
        body.addView(importTv, mlp(MP, WC, 0, theme.dp(8), 0, 0));

        syncStaticCopy(); applyTheme(theme);
    }

    @Override public String pageId() { return "usage"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(String sub) { if (destroyed) return; visible = true; paused = false; needEnterRefresh = true; warnSwitch.setChecked(readWarnEnabled(getContext())); updateHeader(); loadUsage(false); loadAccount(false); loadEnergy(true); syncSessions(); armPoll(); }
    @Override public void onLeave() { visible = false; paused = false; needEnterRefresh = false; dismissDialog(); disarmPoll(); mainHandler.removeCallbacks(quotaTask); usageGen.incrementAndGet(); acctGen.incrementAndGet(); enGen.incrementAndGet(); if (acctBusy) { acctBusy = false; acctRefBtn.setEnabled(true); acctRefBtn.setText(NativeTheme.t("刷新")); } }
    @Override public void onPause() { paused = true; disarmPoll(); mainHandler.removeCallbacks(quotaTask); }
    @Override public void onResume() { paused = false; if (!visible || destroyed) return; if (dayMoved() && usageData != null) renderUsageSections(); loadUsage(false); loadAccount(false); armPoll(); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); if (visibility != VISIBLE) { disarmPoll(); mainHandler.removeCallbacks(quotaTask); } else if (visible && !paused && !destroyed) armPoll(); }
    @Override public boolean onBackPressed() { if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; } return false; }
    @Override public void onQuotaSignal() { scheduleQuotaRefresh(); }
    @Override public void onStreamEvent(NativeStreamEvent ev) { if (ev instanceof NativeStreamEvent.QuotaSignal || ev instanceof NativeStreamEvent.BillingSignal) scheduleQuotaRefresh(); }
    @Override public void onLanguageChanged() { if (!destroyed) { syncStaticCopy(); if (visible) updateHeader(); renderAll(); } }
    @Override public void setInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (insetL == nl && insetT == nt && insetR == nr && insetB == nb) return;
        insetL = nl; insetT = nt; insetR = nr; insetB = nb; scrollView.setPadding(insetL, insetT, insetR, 0); pageWrap.setBottomInset(insetB);
    }
    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return; theme = next;
        setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark)); pageWrap.applyTheme(next);
        View[] cards = { acctCard, dailyCard, modelsCard, topCard, energyCard };
        for (int i = 0; i < cards.length; i++) PageShellKit.applyCardChrome(cards[i], next, cardGds[i], cardHsds[i], 14, 12);
        errBanner.applyTheme(next); warnSwitch.applyTheme(next); quotaGroupSeg.applyTheme(next); dailyViewSeg.applyTheme(next);
        kpiGrid.setGapPx(next.dp(10)); quotaTile.applyTheme(next); todayTile.applyTheme(next); monthTile.applyTheme(next); cacheTile.applyTheme(next);
        dailyChart.applyTheme(next); modelBar.applyTheme(next); energyCard.applyTheme(next);
        PageShellKit.StyledButton.styleButton(acctRefBtn, next, "ghost", true);
        PageShellKit.StyledButton.styleButton(posterBtn, next, "primary", false);
        PageShellKit.StyledButton.styleButton(csvBtn, next, "ghost", false);
        PageShellKit.StyledButton.styleButton(manageBtn, next, "ghost", false);
        for (TextView tv : new TextView[] { acctTitleTv, dailyTitleTv, modelsTitleTv, topTitleTv }) styleTv(tv, next, 15f, true, next.fg);
        for (TextView tv : new TextView[] { acctNameTv, dailySubTv, modelsSubTv, topSubTv }) styleTv(tv, next, 12.5f, false, next.fgMuted);
        styleTv(warnLblTv, next, 13f, false, next.fgSub); styleTv(importTv, next, 12.5f, false, next.tokens.fg3Decor);
        renderAll();
    }
    @Override public void destroy() { destroyed = true; visible = false; disarmPoll(); mainHandler.removeCallbacksAndMessages(null); dismissDialog(); io.shutdownNow(); }

    private void syncStaticCopy() {
        acctTitleTv.setText(NativeTheme.t("额度与消费")); acctRefBtn.setText(NativeTheme.t(acctBusy ? "刷新中…" : "刷新"));
        warnLblTv.setText(NativeTheme.t("额度用到 80% 和 95% 时提醒"));
        dailyTitleTv.setText(NativeTheme.t("每天用量")); dailySubTv.setText(NativeTheme.t("最近 14 天 · tokens"));
        dailyViewSeg.setOptions(new String[] { "chart", "table" }, new String[] { NativeTheme.t("图"), NativeTheme.t("表格") }); dailyViewSeg.setSelected(dailyView);
        modelsTitleTv.setText(NativeTheme.t("按型号")); modelsSubTv.setText(NativeTheme.t("本月 tokens 占比"));
        topTitleTv.setText(NativeTheme.t("最费的对话")); topSubTv.setText(NativeTheme.t("本月"));
        energyCard.syncCopy(); posterBtn.setText(NativeTheme.t("生成月报图")); csvBtn.setText(NativeTheme.t("导出 CSV")); manageBtn.setText(NativeTheme.t("管理统计数据"));
    }

    private void scheduleQuotaRefresh() { if (!visible || paused || destroyed) return; mainHandler.removeCallbacks(quotaTask); mainHandler.postDelayed(quotaTask, QUOTA_DEBOUNCE_MS); }
    private void armPoll() { disarmPoll(); if (visible && !paused && !destroyed) mainHandler.postDelayed(pollTask, POLL_MS); }
    private void disarmPoll() { mainHandler.removeCallbacks(pollTask); }
    private void onPollTick() {
        if (!visible || paused || destroyed) return;
        if (!importing && usageData != null) loadUsage(true);
        long now = System.currentTimeMillis();
        if (now - lastQuotaPollAt >= QUOTA_AUTO_MS && (cachedLimits == null || cachedLimits.atMs() <= 0L || now - cachedLimits.atMs() >= QUOTA_AUTO_MS)) { lastQuotaPollAt = now; loadAccount(false); }
        armPoll();
    }

    private void loadUsage(boolean silentPoll) {
        if (destroyed) return; final int gen = usageGen.incrementAndGet(); final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            NativeUsageClient.UsageResult res = NativeUsageClient.fetchUsage(appCtx);
            mainHandler.post(() -> {
                if (destroyed || gen != usageGen.get()) return;
                if (!res.ok() || res.data() == null) { if (!silentPoll) { usageErr = res.error().isEmpty() ? "?" : res.error(); renderBanner(); renderKpis(); syncButtons(); updateHeader(); } return; }
                boolean moved = dayMoved();
                if (silentPoll && !moved && usageData != null && res.data().signature().equals(usageData.signature())) return;
                usageData = res.data(); usageErr = "";
                if (!importing && importTv.getText() != null && importTv.getText().toString().startsWith("✗")) { importTv.setText(""); importTv.setVisibility(GONE); }
                renderBanner(); renderUsageSections(); updateHeader();
                if (!usageData.hasImported() && !usageData.importing() && !importing) runImport(true);
            });
        });
    }

    private void loadAccount(boolean force) { loadAccount(force, false); }
    private void loadAccount(boolean force, boolean quiet) {
        if (destroyed || acctBusy) return;
        if (force) { acctBusy = true; acctRefBtn.setEnabled(false); acctRefBtn.setText(NativeTheme.t("刷新中…")); }
        final int gen = acctGen.incrementAndGet(); final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            NativeUsageClient.AccountOverviewResult res = NativeUsageClient.fetchAccountOverview(appCtx, force);
            mainHandler.post(() -> {
                if (destroyed || gen != acctGen.get()) return;
                if (force) { acctBusy = false; acctRefBtn.setEnabled(true); acctRefBtn.setText(NativeTheme.t("刷新")); }
                if (!res.ok() || res.overview() == null) { if (force && !quiet && host != null) host.toast(NativeTheme.f("刷新失败：{0}", res.error().isEmpty() ? "?" : res.error())); return; }
                if (force && !quiet && !res.error().isEmpty() && host != null) host.toast(NativeTheme.f("刷新失败：{0}", res.error()));
                accountOv = res.overview(); UsageModels.LoginStatus ls = accountOv.loginStatus();
                if (ls != null && ((!ls.unknown() && !ls.stale()) || ls.limits() != null)) cachedLimits = ls.loggedIn() ? ls.limits() : null;
                else if (accountOv.activeProvider() != null && !accountOv.activeProvider().login()) cachedLimits = null;
                renderAccountCard(); renderKpis(); updateHeader();
                if (needEnterRefresh && !force && visible && !paused && !destroyed) {
                    needEnterRefresh = false; long now = System.currentTimeMillis();
                    boolean stale = cachedLimits == null || cachedLimits.atMs() <= 0L || cachedLimits.stale() || now - cachedLimits.atMs() >= QUOTA_STALE_MS;
                    if (accountOv.activeProvider() != null && accountOv.activeProvider().login() && stale && now - lastAutoAcctAt >= QUOTA_AUTO_MS) { lastAutoAcctAt = now; loadAccount(true, true); }
                }
            });
        });
    }

    private void loadEnergy(boolean alsoToday) {
        if (destroyed) return;
        final String view = energyCard.currentView(); final boolean needDetail = energyCard.isDetailOpen(), fetchToday = alsoToday || todayEnergy == null;
        if (fetchToday) todayEnErr = "";
        if (needDetail) { detailEnErr = ""; if (detailEnergy != null && !view.equals(detailEnergy.view())) detailEnergy = null; }
        energyCard.bind(todayEnergy, todayEnErr, detailEnergy, detailEnErr, sysStats, sysBusy, sysErr);
        final int gen = enGen.incrementAndGet(); final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            NativeUsageClient.EnergyResult tdR = fetchToday ? NativeUsageClient.fetchEnergy(appCtx, EnergyModels.VIEW_DAY) : null;
            NativeUsageClient.EnergyResult detR = needDetail ? (fetchToday && EnergyModels.VIEW_DAY.equals(view) ? tdR : NativeUsageClient.fetchEnergy(appCtx, view)) : null;
            mainHandler.post(() -> {
                if (destroyed || gen != enGen.get()) return;
                if (tdR != null) { if (tdR.ok() && tdR.report() != null) { todayEnergy = tdR.report(); todayEnErr = ""; if (todayEnergy.sys() != null && sysStats == null) sysStats = todayEnergy.sys(); } else todayEnErr = tdR.error().isEmpty() ? "?" : tdR.error(); }
                if (detR != null && view.equals(energyCard.currentView())) { if (detR.ok() && detR.report() != null) { detailEnergy = detR.report(); detailEnErr = ""; if (EnergyModels.VIEW_DAY.equals(detailEnergy.view())) { todayEnergy = detailEnergy; todayEnErr = ""; } if (detailEnergy.sys() != null) sysStats = detailEnergy.sys(); } else detailEnErr = detR.error().isEmpty() ? "?" : detR.error(); }
                energyCard.bind(todayEnergy, todayEnErr, detailEnergy, detailEnErr, sysStats, sysBusy, sysErr);
            });
        });
    }

    private void syncSessions() {
        if (host != null) for (SessionSummary s : host.cachedSessions()) if (s != null && !s.id().isEmpty() && !s.title().isEmpty()) sessionTitles.put(s.id(), s.title());
        long now = System.currentTimeMillis(); if (!sessionTitles.isEmpty() && now - lastSessSyncAt < SESS_SYNC_MS) return; lastSessSyncAt = now;
        final Context appCtx = getContext().getApplicationContext();
        execIo(() -> { NativeUsageClient.SessionTitlesResult res = NativeUsageClient.fetchSessionTitles(appCtx); mainHandler.post(() -> { if (destroyed || !res.ok()) return; sessionTitles.putAll(res.titles()); if (visible && usageData != null) renderTopSessions(); }); });
    }

    private void querySystemEnergy() {
        if (destroyed || sysBusy) return; sysBusy = true; sysErr = ""; energyCard.bind(todayEnergy, todayEnErr, detailEnergy, detailEnErr, sysStats, true, "");
        final int gen = sysGen.incrementAndGet(); final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            NativeUsageClient.EnergySystemResult res = NativeUsageClient.queryEnergySystem(appCtx);
            mainHandler.post(() -> {
                if (destroyed || gen != sysGen.get()) return; sysBusy = false;
                if (res.ok() && res.sys() != null) { sysStats = res.sys(); sysErr = ""; } else sysErr = res.message().isEmpty() ? NativeTheme.t("失败") : res.message();
                energyCard.bind(todayEnergy, todayEnErr, detailEnergy, detailEnErr, sysStats, false, sysErr);
            });
        });
    }

    private void runImport(boolean auto) {
        if (destroyed || importing) return; importing = true; importTv.setText(NativeTheme.t("正在从历史会话补算…")); importTv.setVisibility(VISIBLE);
        final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            NativeUsageClient.ImportResult res = NativeUsageClient.importUsage(appCtx);
            mainHandler.post(() -> {
                importing = false; if (destroyed) return;
                if (!res.ok()) { importTv.setText("✗ " + res.error()); return; }
                importTv.setText(res.aborted() ? NativeTheme.t("补算期间使用统计被清空了，这次补算的结果已丢弃。") : NativeTheme.f("补算完成：{0} 个会话记录、{1} 条消息。", res.files(), UsageModels.formatGrouped(res.prompts())));
                if (!auto || res.prompts() > 0L) loadUsage(false);
            });
        });
    }

    private void renderAll() { renderBanner(); renderAccountCard(); renderUsageSections(); energyCard.bind(todayEnergy, todayEnErr, detailEnergy, detailEnErr, sysStats, sysBusy, sysErr); }
    private void renderUsageSections() { renderKpis(); renderDaily(); renderModels(); renderTopSessions(); syncButtons(); }
    private void syncButtons() { boolean has = usageData != null; for (TextView b : new TextView[] { csvBtn, posterBtn, manageBtn }) { b.setEnabled(has); b.setAlpha(has ? 1f : 0.45f); } }
    private void renderAccountCard() { UsagePosterRenderer.bindAccountCard(getContext(), theme, accountOv, cachedLimits, acctNameTv, acctCurBox, acctOthersBox, expandedOthers); }

    private void renderBanner() {
        if (usageErr.isEmpty()) { errBanner.setVisibility(GONE); return; }
        boolean first = usageData == null; errBanner.setVisibility(VISIBLE);
        errBanner.setBanner(first ? "err" : "warn", first ? NativeTheme.f("用量读取失败：{0}", usageErr) : NativeTheme.f("刷新失败，显示的是上次读到的数：{0}", usageErr));
        errBanner.setAction(NativeTheme.t("重试"), () -> loadUsage(false));
    }

    private void renderKpis() {
        long now = System.currentTimeMillis(); TimeZone tz = TimeZone.getDefault();
        UsageModels.DayTotals td = UsageModels.todayTotals(usageData, now, tz), mo = UsageModels.currentMonthTotals(usageData, now, tz);
        UsageModels.QuotaLimits l = cachedLimits; List<UsageModels.QuotaGroup> gs = l != null ? l.activeGroups() : List.of();
        UsageModels.QuotaGroup selG = l != null ? l.selectGroup(quotaGroupKey, accountOv != null ? accountOv.activeModel() : "") : null;
        boolean weekly = selG != null ? selG.sevenDay() != null : (l != null && l.sevenDay() != null);
        UsageModels.QuotaWindow q = selG != null ? (selG.sevenDay() != null ? selG.sevenDay() : selG.fiveHour()) : (l != null ? (l.sevenDay() != null ? l.sevenDay() : l.fiveHour()) : null);
        UsageModels.QuotaWindow q5 = selG != null ? selG.fiveHour() : (l != null ? l.fiveHour() : null);
        if (q != null) {
            quotaTile.setVisibility(VISIBLE); int pct = q.usedPercentRounded(), col = pct >= 90 ? theme.errColor : (pct >= 70 ? theme.warnColor : theme.accent);
            String title = weekly ? (gs.size() > 1 && selG != null ? NativeTheme.f("本周已用 · {0}", selG.displayName()) : NativeTheme.t("本周已用 · 官方账户"))
                : (gs.size() > 1 && selG != null ? NativeTheme.f("5 小时已用 · {0}", selG.displayName()) : NativeTheme.t("5 小时已用 · 官方账户"));
            quotaTile.setLabel(title); quotaTile.setValue(pct + "%"); quotaTile.setValueColor(pct >= 70 ? col : 0); quotaTile.setProgress(q.barPercentClamped() / 100f, col);
            if (gs.size() > 1 && selG != null) {
                quotaGroupSeg.setVisibility(VISIBLE); String[] ids = new String[gs.size()], lbls = new String[gs.size()];
                for (int i = 0; i < gs.size(); i++) { ids[i] = gs.get(i).key(); lbls[i] = gs.get(i).displayName(); }
                quotaGroupSeg.setOptions(ids, lbls); quotaGroupSeg.setSelected(selG.key());
            } else quotaGroupSeg.setVisibility(GONE);
            List<String> sub = new ArrayList<>();
            if (q.resetsAtSec() > 0L) sub.add(NativeTheme.f("{0} 重置", UsagePosterRenderer.formatResetTime(q.resetsAtSec(), weekly)));
            if (weekly && q.resetsAtSec() > 0L) {
                long left = q.resetsAtSec() * 1000L - now; double gone = 1.0 - Math.max(0.0, Math.min(1.0, left / (7.0 * 86_400_000.0)));
                sub.add(left <= 0L ? NativeTheme.t("已过重置时间，下一轮对话后刷新") : (pct <= gone * 100.0 + 5.0 ? NativeTheme.t("按现在的速度够用") : NativeTheme.t("照这个速度会提前用完")));
            }
            if (q5 != null && q5 != q) sub.add(NativeTheme.t("5 小时已用") + " " + q5.usedPercentRounded() + "%");
            if (l.stale()) sub.add(NativeTheme.t("订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）"));
            quotaTile.setSub(String.join(" · ", sub));
        } else quotaTile.setVisibility(GONE);
        boolean errEmpty = usageData == null && !usageErr.isEmpty();
        todayTile.setLabel(NativeTheme.t("今天")); todayTile.setValue(errEmpty ? "—" : UsageModels.formatCompactTokens(td.totalTokens())); todayTile.setSub(errEmpty ? NativeTheme.t("读取失败") : NativeTheme.f("tokens · {0} 轮对话", UsageModels.formatGrouped(td.t())));
        monthTile.setLabel(NativeTheme.t("本月")); monthTile.setValue(errEmpty ? "—" : UsageModels.formatCompactTokens(mo.totalTokens())); monthTile.setSub(errEmpty ? NativeTheme.t("读取失败") : NativeTheme.f("tokens · {0} 个会话", UsageModels.formatGrouped(mo.sessions().size())));
        cacheTile.setLabel(NativeTheme.t("缓存命中")); int ch = mo.cacheHitPercent(); cacheTile.setValue(!errEmpty && ch >= 0 ? (ch + "%") : "—"); cacheTile.setSub(NativeTheme.t("本月 · 越高越省"));
    }

    private void renderDaily() {
        List<UsageModels.DailyPoint> days = UsageModels.last14Days(usageData, System.currentTimeMillis(), TimeZone.getDefault());
        boolean table = "table".equals(dailyView); dailyChart.setVisibility(table ? GONE : VISIBLE); dailyTableBox.setVisibility(table ? VISIBLE : GONE);
        if (table) { dailyTableBox.removeAllViews(); dailyTableBox.addView(UsageChartsView.buildDailyTableView(getContext(), theme, days)); } else dailyChart.setData(days);
    }
    private void renderModels() { modelsCard.setVisibility(modelBar.setData(UsageModels.sortedTop(UsageModels.currentMonthTotals(usageData, System.currentTimeMillis(), TimeZone.getDefault()).modelTokens(), 20)) ? VISIBLE : GONE); }

    private void renderTopSessions() {
        topList.removeAllViews(); Context ctx = getContext();
        List<UsageModels.NameValue> top = UsageModels.sortedTop(UsageModels.currentMonthTotals(usageData, System.currentTimeMillis(), TimeZone.getDefault()).sessionTokens(), 5);
        if (top.isEmpty()) { topList.addView(makeTv(ctx, theme, 12.5f, false, theme.tokens.fg3Decor, false, NativeTheme.t(usageData != null && !usageData.hasImported() ? "正在从历史会话补算…" : "这个月还没有记录"))); return; }
        for (int i = 0; i < top.size(); i++) {
            if (i > 0) { View d = new View(ctx); d.setBackgroundColor(theme.divider); topList.addView(d, new LinearLayout.LayoutParams(MP, theme.borderPx(1f))); }
            UsageModels.NameValue nv = top.get(i); String title = sessionTitles.getOrDefault(nv.name(), NativeTheme.t("（较早或已删除的会话）"));
            LinearLayout row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, theme.dp(9), 0, theme.dp(9)); row.setClickable(true); row.setFocusable(true);
            TextView ti = makeTv(ctx, theme, 13.5f, false, theme.fg, false, title); ti.setSingleLine(true); ti.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(makeTv(ctx, theme, 12f, false, theme.tokens.fg3Decor, true, String.valueOf(i + 1)), mlp(theme.dp(22), WC, 0, 0, theme.dp(6), 0));
            row.addView(ti, new LinearLayout.LayoutParams(0, WC, 1f));
            row.addView(makeTv(ctx, theme, 12.5f, false, theme.fgMuted, true, UsageModels.formatCompactTokens(nv.value())), mlp(WC, WC, theme.dp(8), 0, 0, 0));
            row.setOnClickListener(v -> { if (host != null) host.openSession(nv.name(), ""); }); topList.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
    }

    private void openPosterDialog() {
        if (destroyed || usageData == null) return; String email = accountOv != null && accountOv.loginStatus() != null ? accountOv.loginStatus().email() : "";
        dismissDialog(); final FormControlsKit.GoldenDialog[] holder = { null };
        holder[0] = UsagePosterRenderer.showPreviewDialog(getContext(), theme, host, usageData, email, mainHandler, () -> { if (activeDialog == holder[0]) activeDialog = null; });
        activeDialog = holder[0]; activeDialog.show();
    }

    private void exportCsv() {
        if (usageData == null || host == null) return;
        String[] hdr = { NativeTheme.t("日期"), NativeTheme.t("消息"), NativeTheme.t("回复轮数"), NativeTheme.t("工具调用"), NativeTheme.t("输入 tokens"), NativeTheme.t("输出 tokens"), NativeTheme.t("读缓存 tokens") };
        Calendar c = UsageModels.localDayStart(System.currentTimeMillis(), TimeZone.getDefault());
        host.saveAsBytes(UsageModels.buildUsageCsvBytes(usageData, hdr), "hachimia-usage-" + UsageModels.dayKey(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)) + ".csv", "text/csv");
    }

    private void openManageDialog() {
        if (destroyed || usageData == null) return; Calendar c = UsageModels.localDayStart(System.currentTimeMillis(), TimeZone.getDefault());
        showTrackedDialog(UsagePosterRenderer.showManageDialog(getContext(), theme, usageData, c.get(Calendar.YEAR), c.get(Calendar.MONTH), new UsagePosterRenderer.ManageCallbacks() {
            @Override public void onToggleRecording(boolean on, Consumer<Boolean> done) { Context a = getContext().getApplicationContext(); execIo(() -> { NativeUsageClient.OpResult r = NativeUsageClient.setUsageRecording(a, on); mainHandler.post(() -> { if (destroyed) return; done.accept(r.ok()); if (r.ok()) loadUsage(false); else if (host != null) host.toast(r.error()); }); }); }
            @Override public void onReimport() { runImport(false); }
            @Override public void onClearMonth(int y, int m, String lbl) { TimeZone tz = TimeZone.getDefault(); long f = UsageModels.localMonthStart(y, m, tz).getTimeInMillis(), to = UsageModels.localMonthStart(y, m + 1, tz).getTimeInMillis(); Context a = getContext().getApplicationContext(); execIo(() -> { NativeUsageClient.OpResult r = NativeUsageClient.clearUsageMonth(a, f, to); mainHandler.post(() -> { if (destroyed) return; if (r.ok()) loadUsage(false); else if (host != null) host.toast(r.error()); }); }); }
            @Override public void onClearAll() { Context a = getContext().getApplicationContext(); execIo(() -> { NativeUsageClient.OpResult r = NativeUsageClient.clearUsageAll(a); mainHandler.post(() -> { if (destroyed) return; if (r.ok()) loadUsage(false); else if (host != null) host.toast(r.error()); }); }); }
            @Override public void onShowDialog(FormControlsKit.GoldenDialog d) { showTrackedDialog(d); }
        }));
    }

    private void updateHeader() {
        if (!visible || destroyed || host == null) return;
        UsageModels.QuotaLimits l = cachedLimits; UsageModels.QuotaGroup g = l != null ? l.selectGroup(quotaGroupKey, accountOv != null ? accountOv.activeModel() : "") : null;
        UsageModels.QuotaWindow q = g != null ? (g.sevenDay() != null ? g.sevenDay() : g.fiveHour()) : (l != null ? (l.sevenDay() != null ? l.sevenDay() : l.fiveHour()) : null);
        boolean wk = g != null ? g.sevenDay() != null : (l != null && l.sevenDay() != null);
        String sub = q != null ? (wk ? NativeTheme.f("本周已用 {0}%", q.usedPercentRounded()) : NativeTheme.f("5 小时已用 {0}%", q.usedPercentRounded()))
            : (usageData == null && !usageErr.isEmpty() ? NativeTheme.t("读取失败") : NativeTheme.f("今天 {0} tokens", UsageModels.formatCompactTokens(UsageModels.todayTotals(usageData, System.currentTimeMillis(), TimeZone.getDefault()).totalTokens())));
        host.setPageHeader("usage", NativeTheme.t("用量"), sub);
    }

    private void showTrackedDialog(FormControlsKit.GoldenDialog d) { dismissDialog(); activeDialog = d; d.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); d.show(); }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口已销毁 */ } }
    private void execIo(Runnable r) { try { io.execute(r); } catch (RejectedExecutionException ignored) { /* 页面销毁后 executor 已关闭 */ } }
    private boolean dayMoved() { String s = curDayTz(); if (s.equals(seenDayTz)) return false; seenDayTz = s; return true; }
    private static String curDayTz() { TimeZone tz = TimeZone.getDefault(); Calendar c = UsageModels.localDayStart(System.currentTimeMillis(), tz); return UsageModels.dayKey(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)) + "|" + tz.getID(); }
    private static boolean readWarnEnabled(Context ctx) { try { return MiniJson.bool(MiniJson.asObj(MiniJson.parse(UiPrefsStore.getString(ctx, "cc.qbWarn", "{}"))), "quota", true); } catch (RuntimeException ignored) { /* 默认开启提醒 */ return true; } }
    private static LinearLayout makeCard(Context ctx) { LinearLayout l = makeCol(ctx); l.setClipChildren(false); l.setClipToPadding(false); return l; }
    private static LinearLayout makeCol(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private static LinearLayout makeCardHead(Context ctx, NativeTheme t, TextView title, TextView sub, View trailing) {
        LinearLayout h = new LinearLayout(ctx); h.setOrientation(LinearLayout.HORIZONTAL); h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(title, mlp(WC, WC, 0, 0, t.dp(8), 0)); h.addView(sub, new LinearLayout.LayoutParams(0, WC, 1f));
        if (trailing != null) h.addView(trailing, mlp(WC, WC, t.dp(8), 0, 0, 0)); h.setLayoutParams(mlp(MP, WC, 0, 0, 0, t.dp(10))); return h;
    }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono, String text) {
        TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col);
        if (mono) { tv.setTypeface(t.monoTypeface); tv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); } tv.setText(text); return tv;
    }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams mlp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
}
