package ha.chi.mia.ui.settings;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsOpsModels;
import ha.chi.mia.ui.net.SettingsOpsClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/** 原生设置「存储」分类页（catId = "storage"）：自动扫描与 1.5s 轮询、自动清理周期及 6 类存储卡片。 */
public final class StorageSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT, MAX_POLL_FAILS = 6;
    private static final long POLL_MS = 1_500L, KICK_POLL_MS = 800L, ERR_RETRY_MS = 2_000L;

    private final Context appCtx; private final SettingsHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = daemonIo("hachimia-set-storage"), cleanIo = daemonIo("hachimia-set-storage-clean");
    private final ScrollView scrollView; private final TextView headingView, scanBtn, resultView;
    private final PageShellKit.CardList summaryCard; private final FormControlsKit.SettingRow spaceRow, keepRow, autoRow;
    private final FormControlsKit.SegmentedBar autoCleanSeg; private final LinearLayout cardsBox;
    private final Set<String> tmpPicks = new LinkedHashSet<>(), purgingIds = new TreeSet<>();
    private final AtomicInteger pollGen = new AtomicInteger(0), loadSeq = new AtomicInteger(0), autoSeq = new AtomicInteger(0), autoInFlight = new AtomicInteger(0), cleanSeq = new AtomicInteger(0);
    private NativeTheme theme; private SettingsOpsModels.StorageReport report = SettingsOpsModels.StorageReport.EMPTY;
    private String committedAutoClean = "week", resultKind = "", resultText = "", lastCardsKey = "";
    private boolean scanning, scanTriggering, cleaning, tmpOpen, tmpPicksInit, autoScanKicked, visible, windowVisible = true;
    private int activeVisit, pollFails, themeEpoch; private Runnable pendingPoll; private FormControlsKit.GoldenDialog activeDialog;
    private volatile boolean destroyed;

    public StorageSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setFillViewport(true); scrollView.setClipChildren(false); scrollView.setClipToPadding(false);
        LinearLayout wrap = vCol(ctx); wrap.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(28));
        headingView = makeTv(ctx, theme, 17f, true, theme.fg, false, ""); wrap.addView(headingView, lp(MP, WC, 0, 0, 0, theme.dp(10)));

        summaryCard = makeCard(ctx);
        scanBtn = makeBtn(ctx, "", "primary", () -> triggerScan(activeVisit));
        spaceRow = new FormControlsKit.SettingRow(ctx, theme, "", "", scanBtn); spaceRow.setCompactControl(true);
        keepRow = new FormControlsKit.SettingRow(ctx, theme, "", "", null); keepRow.setClampDescription(true);
        autoCleanSeg = new FormControlsKit.SegmentedBar(ctx, theme); autoCleanSeg.setOnSelect(this::onAutoCleanSelected);
        autoRow = new FormControlsKit.SettingRow(ctx, theme, "", "", autoCleanSeg); autoRow.setClampDescription(true);
        summaryCard.addRow(spaceRow); summaryCard.addRow(keepRow); summaryCard.addRow(autoRow);
        wrap.addView(summaryCard, lp(MP, WC, 0, 0, 0, theme.dp(10)));

        resultView = makeTv(ctx, theme, 12.5f, false, theme.fgMuted, false, ""); resultView.setLineSpacing(theme.dpF(2f), 1f); resultView.setVisibility(GONE);
        wrap.addView(resultView, lp(MP, WC, 0, 0, 0, theme.dp(10)));
        cardsBox = vCol(ctx); wrap.addView(cardsBox, new LinearLayout.LayoutParams(MP, WC));
        scrollView.addView(wrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        refreshStaticCopy(); paintSummary(); applyTheme(theme);
    }

    @Override public String catId() { return "storage"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) { if (!destroyed) { activeVisit = visitToken; visible = true; scrollView.scrollTo(0, 0); syncResultView(); loadStorage(visitToken); } }
    @Override public void onLeave() { visible = false; cancelPoll(); dismissDialog(); }
    @Override public void onPause() { visible = false; cancelPoll(); }
    @Override public void onResume(int visitToken) { if (!destroyed) { activeVisit = visitToken; visible = true; loadStorage(visitToken); } }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility); windowVisible = (visibility == VISIBLE);
        if (!windowVisible) cancelPoll(); else if (visible && !destroyed && scanning && host.isCatVisible("storage", activeVisit)) schedulePoll(POLL_MS, activeVisit);
    }
    @Override protected void onDetachedFromWindow() { visible = false; cancelPoll(); super.onDetachedFromWindow(); }
    @Override public boolean onBackPressed() { if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; } return false; }
    @Override public void onLanguageChanged() { if (!destroyed) { lastCardsKey = ""; refreshStaticCopy(); paintAll(); } }
    @Override public void destroy() { destroyed = true; visible = false; cancelPoll(); dismissDialog(); mainHandler.removeCallbacksAndMessages(null); io.shutdownNow(); cleanIo.shutdownNow(); }
    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; themeEpoch++; styleTv(headingView, next, 17f, true, next.fg, false);
        summaryCard.applyTheme(next); spaceRow.applyTheme(next); keepRow.applyTheme(next); autoRow.applyTheme(next);
        autoCleanSeg.applyTheme(next); PageShellKit.StyledButton.styleButton(scanBtn, next, "primary", true); syncScanButton(); syncResultView(); renderCards();
    }
    private void refreshStaticCopy() {
        headingView.setText(NativeTheme.t("存储")); spaceRow.setTitle(NativeTheme.t("占用空间")); scanBtn.setText(NativeTheme.t("扫描"));
        keepRow.setTitle(NativeTheme.t("会话保留")); keepRow.setDescription(NativeTheme.t("永久保留") + " · " + NativeTheme.t("默认永久保留本地会话，仅手动删除时移入回收站。"));
        autoRow.setTitle(NativeTheme.t("自动清理"));
        autoCleanSeg.setOptions(new String[] { "off", "day", "week", "month" }, new String[] { NativeTheme.t("关"), NativeTheme.t("每天"), NativeTheme.t("每周"), NativeTheme.t("每月") });
        autoCleanSeg.setSelected(committedAutoClean);
    }

    private void loadStorage(int visit) {
        if (destroyed || !isLive(visit)) return;
        cancelPoll(); int mySeq = loadSeq.incrementAndGet();
        submit(io, () -> {
            SettingsOpsClient.StorageResult res = SettingsOpsClient.fetchStorage(appCtx);
            mainHandler.post(() -> {
                if (destroyed || mySeq != loadSeq.get() || !isLive(visit)) return;
                if (!res.ok() || res.report() == null) {
                    if (scanning && pollFails < MAX_POLL_FAILS) { pollFails++; schedulePoll(ERR_RETRY_MS, visit); return; }
                    scanning = false; syncScanButton(); paintSummary(); setResult("err", "✗ " + errMsg(res.error())); return;
                }
                pollFails = 0; SettingsOpsModels.StorageReport next = res.report();
                if (autoInFlight.get() > 0) next = withAutoClean(next, report.autoClean());
                else committedAutoClean = autoCleanValueOf(next.autoClean());
                scanning = next.scanning(); report = next; paintAll();
                if (next.scanning()) schedulePoll(POLL_MS, visit);
                else if (!next.hasScan() && !autoScanKicked) { autoScanKicked = true; triggerScan(visit); }
            });
        });
    }

    private void triggerScan(int visit) {
        if (destroyed || !isLive(visit) || scanTriggering) return;
        cancelPoll(); scanTriggering = true; scanning = true; pollFails = 0; syncScanButton(); paintSummary();
        if (!submit(io, () -> {
            SettingsOpsClient.OpResult res = SettingsOpsClient.triggerStorageScan(appCtx);
            mainHandler.post(() -> {
                scanTriggering = false; if (destroyed) return;
                if (!isLive(visit)) { scanning = false; syncScanButton(); return; }
                if (!res.ok()) setResult("err", "✗ " + errMsg(res.error()));
                schedulePoll(KICK_POLL_MS, visit);
            });
        })) { scanTriggering = false; scanning = false; syncScanButton(); paintSummary(); }
    }

    private void onAutoCleanSelected(String value) {
        if (destroyed || value == null || (value.equals(committedAutoClean) && autoInFlight.get() == 0)) return;
        String prev = committedAutoClean; int mySeq = autoSeq.incrementAndGet(), visit = activeVisit; autoInFlight.incrementAndGet();
        if (!submit(io, () -> {
            SettingsOpsClient.OpResult res = SettingsOpsClient.setStorageAutoClean(appCtx, value);
            mainHandler.post(() -> {
                if (destroyed) return;
                autoInFlight.decrementAndGet(); if (mySeq != autoSeq.get()) return;
                if (res.ok()) {
                    committedAutoClean = value; boolean en = !"off".equals(value); SettingsOpsModels.AutoCleanConfig old = report.autoClean();
                    report = withAutoClean(report, new SettingsOpsModels.AutoCleanConfig(en, en ? value : old.every(), old.lastAtMs(), old.lastFreedBytes()));
                    paintSummary(); host.onDataMutated("/api/settings"); toastIfVisible(visit, NativeTheme.t("已保存"));
                } else {
                    committedAutoClean = prev; autoCleanSeg.setSelected(prev);
                    String err = res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error(); setResult("err", "✗ " + err); toastIfVisible(visit, err);
                }
            });
        })) { autoInFlight.decrementAndGet(); autoCleanSeg.setSelected(prev); }
    }

    private void paintAll() { paintSummary(); renderCards(); }
    private void paintSummary() {
        syncScanButton();
        String when = scanning ? NativeTheme.t("正在扫描…") : (report.hasScan() ? NativeTheme.f("上次扫描：{0}", relTime(report.scannedAt())) : NativeTheme.t("还没扫描过"));
        spaceRow.setDescription(report.hasScan()
            ? NativeTheme.f("本应用共占 {0}，设备还剩 {1}", SettingsOpsModels.formatBytesOrDash(report.totalBytes()), SettingsOpsModels.formatBytesOrDash(report.deviceFreeBytes())) + "\n" + when : when);
        SettingsOpsModels.AutoCleanConfig ac = report.autoClean();
        if (autoInFlight.get() == 0) { committedAutoClean = autoCleanValueOf(ac); autoCleanSeg.setSelected(committedAutoClean); }
        String lastAuto = ac.lastAtMs() > 0L ? NativeTheme.f("上次自动清理：{0}，腾出 {1}", relTime(ac.lastAtMs()), SettingsOpsModels.formatBytes(ac.lastFreedBytes())) : NativeTheme.t("还没自动清理过");
        autoRow.setDescription(NativeTheme.t("只清缓存、7 天没动过的临时文件与过期日志；会话、你的文件、程序永不自动删") + "\n" + lastAuto);
    }

    private void renderCards() {
        String key = buildCardsKey();
        if (key.equals(lastCardsKey)) return;
        lastCardsKey = key;
        cardsBox.removeAllViews();
        if (!report.hasScan()) return;
        if (!tmpPicksInit) { tmpPicks.clear(); tmpPicks.addAll(report.defaultTempPickRels()); tmpPicksInit = true; }
        else tmpPicks.retainAll(report.selectableTempPickRels());
        Context ctx = getContext();
        addCard(buildCacheCard(ctx)); addCard(buildTempCard(ctx)); addCard(buildJunkCard(ctx));
        addCard(buildSessionsCard(ctx)); addCard(buildProgramsCard(ctx));
        PageShellKit.CardList entries = buildEntriesCard(ctx); if (entries != null) addCard(entries);
    }
    private String buildCardsKey() {
        String purging = purgingIds.isEmpty() ? "" : String.join(",", purgingIds);
        return report.hasScan() + "|" + report.scannedAt() + "|" + report.totalBytes() + "|" + tmpOpen + "|" + cleaning + "|" + purging + "|" + themeEpoch + "|" + NativeHostBridge.lang();
    }
    private void addCard(PageShellKit.CardList card) { cardsBox.addView(card, lp(MP, WC, 0, 0, 0, theme.dp(12))); }
    private PageShellKit.CardList buildCacheCard(Context ctx) {
        SettingsOpsModels.StorageCat cat = report.category("cache"); long bytes = cat != null ? cat.bytes() : 0L;
        List<String> parts = new ArrayList<>();
        if (cat != null) for (SettingsOpsModels.StorageDetailRow r : cat.items()) if (r.bytes() > 0L) parts.add(cacheLabel(r.id()) + " " + SettingsOpsModels.formatBytes(r.bytes()));
        String desc = NativeTheme.f("共 {0}，删了会自动重新下载或重建", SettingsOpsModels.formatBytes(bytes)) + (parts.isEmpty() ? "" : "\n" + String.join(" · ", parts));
        TextView cleanBtn = makeBtn(ctx, NativeTheme.t("立即清理"), "ghost", () -> runClean("cache", null)); setBtnEnabled(cleanBtn, bytes > 0L && !cleaning);
        PageShellKit.CardList card = makeCard(ctx); card.addRow(buildCardHead(ctx, NativeTheme.t("可清理的缓存"), desc, cleanBtn)); return card;
    }
    private PageShellKit.CardList buildTempCard(Context ctx) {
        SettingsOpsModels.StorageCat cat = report.category("tmp");
        long bytes = cat != null ? cat.bytes() : 0L, autoBytes = cat != null ? cat.cleanableBytes() : 0L;
        List<SettingsOpsModels.TempPickItem> top = report.tempPicks();
        String desc = NativeTheme.f("共 {0}，其中 7 天没动过的 {1}。包括后台命令的输出、测试和编译留下的临时目录", SettingsOpsModels.formatBytes(bytes), SettingsOpsModels.formatBytes(autoBytes));
        PageShellKit.CardList card = makeCard(ctx);
        if (top.isEmpty()) { card.addRow(buildCardHead(ctx, NativeTheme.t("临时文件"), desc)); return card; }
        TextView toggleBtn = makeBtn(ctx, tmpOpen ? NativeTheme.t("收起") : NativeTheme.f("最大的 {0} 项", top.size()), "ghost", () -> { tmpOpen = !tmpOpen; renderCards(); });
        TextView autoBtn = makeBtn(ctx, NativeTheme.t("清理 7 天前的"), "ghost", () -> runClean("tmp", null)); setBtnEnabled(autoBtn, autoBytes > 0L && !cleaning);
        card.addRow(buildCardHead(ctx, NativeTheme.t("临时文件"), desc, toggleBtn, autoBtn));
        if (tmpOpen) {
            for (SettingsOpsModels.TempPickItem item : top) card.addRow(buildTempPickRow(ctx, item));
            TextView delBtn = makeBtn(ctx, NativeTheme.t("删除勾选的"), "danger", this::onDeleteSelectedTemps); setBtnEnabled(delBtn, !cleaning);
            LinearLayout foot = vCol(ctx); foot.setPadding(0, theme.dp(10), 0, theme.dp(10)); foot.addView(wrapBar(ctx, 0, delBtn)); card.addRow(foot);
        }
        return card;
    }
    private View buildTempPickRow(Context ctx, SettingsOpsModels.TempPickItem item) {
        boolean locked = !item.selectable() || cleaning, checked = !locked && tmpPicks.contains(item.rel());
        LinearLayout row = hRow(ctx, Gravity.TOP); row.setPadding(0, theme.dp(9), 0, theme.dp(9));
        GradientDrawable chkBg = new GradientDrawable();
        TextView chkBox = makeTv(ctx, theme, 11.5f, true, theme.tokens.onAccent, false, ""); chkBox.setGravity(Gravity.CENTER); chkBox.setBackground(chkBg); syncCheckBox(chkBox, chkBg, checked, locked);
        row.addView(chkBox, lp(theme.dp(18), theme.dp(18), 0, theme.dp(2), theme.dp(10), 0));
        LinearLayout col = vCol(ctx); col.addView(makeTv(ctx, theme, 13f, false, locked ? theme.fgMuted : theme.fg, false, item.rel()), new LinearLayout.LayoutParams(MP, WC));
        GeneralDialogsHelper.WrapRow meta = new GeneralDialogsHelper.WrapRow(ctx, theme.dp(6), theme.dp(4)); meta.setClipChildren(false); meta.setClipToPadding(false);
        meta.addView(makeTv(ctx, theme, 12f, false, theme.fgMuted, true, SettingsOpsModels.formatBytes(item.bytes())), new ViewGroup.LayoutParams(WC, WC));
        meta.addView(makeTv(ctx, theme, 12f, false, theme.fgMuted, false, NativeTheme.f("最后改动：{0}", relTime(item.newestMs()))), new ViewGroup.LayoutParams(WC, WC));
        if (item.inUse()) meta.addView(new PageShellKit.StatusPill(ctx, theme, "warn", NativeTheme.t("正在用"), false), new ViewGroup.LayoutParams(WC, WC));
        else if (item.active()) meta.addView(new PageShellKit.StatusPill(ctx, theme, "warn", NativeTheme.t("会话在跑"), false), new ViewGroup.LayoutParams(WC, WC));
        else if (item.auto()) meta.addView(new PageShellKit.StatusPill(ctx, theme, "neutral", NativeTheme.t("7 天没动过"), false), new ViewGroup.LayoutParams(WC, WC));
        col.addView(meta, lp(MP, WC, 0, theme.dp(4), 0, 0)); row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        if (!locked) {
            row.setClickable(true); row.setFocusable(true);
            row.setOnClickListener(v -> { if (cleaning) return; boolean next = !tmpPicks.contains(item.rel()); if (next) tmpPicks.add(item.rel()); else tmpPicks.remove(item.rel()); syncCheckBox(chkBox, chkBg, next, false); });
        }
        return row;
    }
    private PageShellKit.CardList buildJunkCard(Context ctx) {
        SettingsOpsModels.StorageCat jk = report.category("junk");
        long bytes = jk != null ? jk.bytes() : 0L, autoBytes = jk != null ? jk.cleanableBytes() : 0L; int autoCount = jk != null ? jk.cleanableCount() : 0;
        String desc = NativeTheme.f("调试日志、shell 快照、MCP 日志、.claude.json 的备份，共 {0}；可清的 {1} 项 {2}（30 天前的，备份留最新 5 份）", SettingsOpsModels.formatBytes(bytes), autoCount, SettingsOpsModels.formatBytes(autoBytes));
        TextView cleanBtn = makeBtn(ctx, NativeTheme.t("立即清理"), "ghost", () -> showConfirmDialog(NativeTheme.t("Antigravity CLI 杂物"), desc, NativeTheme.t("立即清理"), "danger", () -> runClean("junk", null)));
        setBtnEnabled(cleanBtn, autoBytes > 0L && !cleaning);
        PageShellKit.CardList card = makeCard(ctx); card.addRow(buildCardHead(ctx, NativeTheme.t("Antigravity CLI 杂物"), desc, cleanBtn)); return card;
    }
    private PageShellKit.CardList buildSessionsCard(Context ctx) {
        SettingsOpsModels.StorageCat ss = report.category("sessions");
        long bytes = ss != null ? ss.bytes() : 0L; int count = ss != null ? ss.count() : report.topSessions().size();
        String desc = NativeTheme.f("{0} 个，共 {1}。会话永不自动删除；要删请在会话列表里删，删了先进回收站", count, SettingsOpsModels.formatBytes(bytes));
        PageShellKit.CardList card = makeCard(ctx);
        card.addRow(buildCardHead(ctx, NativeTheme.t("会话"), desc, makeBtn(ctx, NativeTheme.t("打开"), "ghost", () -> host.openPage("sessions", ""))));
        for (SettingsOpsModels.TopSessionItem s : report.topSessions()) {
            View row = buildItemRow(ctx, s.displayTitle(), SettingsOpsModels.formatBytes(s.bytes()), true, makeBtn(ctx, NativeTheme.t("打开"), "ghost", () -> host.openSession(s.id(), "")));
            row.setClickable(true); row.setFocusable(true); row.setOnClickListener(v -> host.openSession(s.id(), "")); card.addRow(row);
        }
        return card;
    }
    private PageShellKit.CardList buildProgramsCard(Context ctx) {
        SettingsOpsModels.StorageCat pg = report.category("programs");
        PageShellKit.CardList card = makeCard(ctx);
        card.addRow(buildCardHead(ctx, NativeTheme.t("程序和你的文件"), NativeTheme.t("只显示大小，这里不删"), makeBtn(ctx, NativeTheme.t("打开可选组件"), "ghost", () -> host.openPage("ext", "comp"))));
        if (pg != null) for (SettingsOpsModels.StorageDetailRow r : pg.items()) {
            boolean isPkg = "pkg".equals(r.kind());
            card.addRow(buildItemRow(ctx, programRowTitle(r), SettingsOpsModels.formatBytesOrDash(r.bytes()) + (isPkg ? (" · pkg uninstall " + r.id()) : ""), !isPkg, null));
        }
        return card;
    }
    private PageShellKit.CardList buildEntriesCard(Context ctx) {
        boolean hasTrash = report.trashBytes() >= 0L, hasUsage = report.usageBytes() >= 0L; List<SettingsOpsModels.OrphanCompItem> orphans = report.orphanComponents();
        if (!hasTrash && !hasUsage && orphans.isEmpty()) return null;
        PageShellKit.CardList card = makeCard(ctx); card.addRow(buildCardHead(ctx, NativeTheme.t("其他清理入口"), ""));
        if (hasTrash) card.addRow(buildItemRow(ctx, NativeTheme.t("会话回收站"),
            NativeTheme.f("{0} 个，{1}；放满 30 天自动清掉", report.trashCount(), SettingsOpsModels.formatBytes(report.trashBytes())), false,
            makeBtn(ctx, NativeTheme.t("打开"), "ghost", () -> host.openPage("sessions", "trash"))));
        for (SettingsOpsModels.OrphanCompItem oc : orphans) {
            TextView delBtn = makeBtn(ctx, NativeTheme.t("删除"), "danger", () -> showConfirmDialog(NativeTheme.f("组件的运行数据（{0}）", oc.id()),
                NativeTheme.f("删掉 {0} 留下的运行数据？以后再装要重新下载。", oc.id()), NativeTheme.t("删除"), "danger", () -> purgeOrphan(oc.id())));
            setBtnEnabled(delBtn, !purgingIds.contains(oc.id()));
            String meta = NativeTheme.f("卸掉的组件 {0} 留下的运行数据", oc.id()) + " · " + SettingsOpsModels.formatBytes(oc.bytes());
            card.addRow(buildItemRow(ctx, NativeTheme.f("组件的运行数据（{0}）", oc.id()), meta, false, delBtn));
        }
        if (hasUsage) card.addRow(buildItemRow(ctx, NativeTheme.t("用量统计"), SettingsOpsModels.formatBytes(report.usageBytes()), true,
            makeBtn(ctx, NativeTheme.t("打开"), "ghost", () -> host.switchCategory("usage"))));
        return card;
    }

    private void onDeleteSelectedTemps() {
        List<String> picks = report.filterSelectablePicks(tmpPicks); tmpPicks.clear(); tmpPicks.addAll(picks);
        if (picks.isEmpty()) { setResult("err", NativeTheme.t("没有勾选")); return; }
        showConfirmDialog(NativeTheme.t("临时文件"), NativeTheme.f("删除勾选的 {0} 项临时文件？删了找不回来。", picks.size()),
            NativeTheme.t("删除勾选的"), "danger", () -> runClean("tmp", picks));
    }

    private void runClean(String cat, List<String> picks) {
        if (destroyed || cleaning) return;
        cleaning = true; int mySeq = cleanSeq.incrementAndGet(), visit = activeVisit;
        setResult("busy", NativeTheme.t("正在清理…")); renderCards();
        if (!submit(cleanIo, () -> {
            SettingsOpsClient.StorageCleanOutcome out = SettingsOpsClient.cleanStorage(appCtx, cat, picks);
            mainHandler.post(() -> {
                if (destroyed) return;
                cleaning = false;
                if (mySeq == cleanSeq.get()) {
                    if (!out.ok() || out.result() == null) setResult("err", "✗ " + errMsg(out.error()));
                    else {
                        SettingsOpsModels.StorageCleanResult r = out.result();
                        String msg = NativeTheme.f("✓ 删了 {0} 项，腾出 {1}", r.deletedCount(), SettingsOpsModels.formatBytes(r.freedBytes()));
                        if (r.skippedCount() > 0) msg += "；" + NativeTheme.f("{0} 项没删（正在用或不在允许的范围里）", r.skippedCount());
                        setResult("ok", msg); tmpPicks.clear(); tmpPicksInit = true; host.onDataMutated("/api/storage/clean");
                        if (isLive(visit)) schedulePoll(KICK_POLL_MS, visit);
                    }
                }
                renderCards();
            });
        })) { cleaning = false; renderCards(); }
    }

    private void purgeOrphan(String id) {
        if (destroyed || id == null || id.isEmpty() || !purgingIds.add(id)) return;
        int visit = activeVisit; renderCards();
        if (!submit(cleanIo, () -> {
            SettingsOpsClient.OpResult res = SettingsOpsClient.purgeOrphanComponent(appCtx, id);
            mainHandler.post(() -> {
                purgingIds.remove(id); if (destroyed) return;
                if (res.ok()) {
                    setResult("ok", NativeTheme.t("✓ 已删除")); host.onDataMutated("/api/components/purge");
                    if (isLive(visit)) triggerScan(visit); else renderCards();
                } else { setResult("err", "✗ " + errMsg(res.error())); renderCards(); }
            });
        })) { purgingIds.remove(id); renderCards(); }
    }

    private void showConfirmDialog(String title, String bodyText, String okLabel, String okVariant, Runnable onOk) {
        if (destroyed || !canShowInContext(getContext())) return;
        dismissDialog();
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(getContext(), theme, title, 420); activeDialog = dlg;
        TextView tv = makeTv(getContext(), theme, 14f, false, theme.fgSub, false, bodyText); tv.setLineSpacing(theme.dpF(3f), 1f);
        dlg.body().addView(tv, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> safeDismiss(dlg));
        dlg.addFooterButton(okLabel, okVariant, () -> { safeDismiss(dlg); if (onOk != null) onOk.run(); });
        dlg.setOnDismiss(() -> { if (activeDialog == dlg) activeDialog = null; });
        try { dlg.show(); } catch (WindowManager.BadTokenException | IllegalArgumentException ignored) { /* 宿主窗口已销毁时安全忽略弹窗显示异常 */ if (activeDialog == dlg) activeDialog = null; }
    }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; safeDismiss(d); }
    private static boolean canShowInContext(Context c) { while (c instanceof ContextWrapper cw && !(c instanceof Activity)) c = cw.getBaseContext(); return !(c instanceof Activity act) ? c != null : (!act.isFinishing() && !act.isDestroyed()); }
    private static void safeDismiss(FormControlsKit.GoldenDialog d) { if (d == null) return; try { if (d.isShowing()) d.dismiss(); } catch (WindowManager.BadTokenException | IllegalArgumentException ignored) { /* 窗口已销毁时安全忽略弹窗关闭异常 */ } }
    private void cancelPoll() { pollGen.incrementAndGet(); if (pendingPoll != null) { mainHandler.removeCallbacks(pendingPoll); pendingPoll = null; } }
    private void schedulePoll(long delayMs, int visit) {
        if (destroyed || !isLive(visit)) return;
        cancelPoll(); int myGen = pollGen.get();
        Runnable task = () -> { pendingPoll = null; if (!destroyed && pollGen.get() == myGen && isLive(visit)) loadStorage(visit); };
        pendingPoll = task; mainHandler.postDelayed(task, delayMs);
    }
    private boolean isLive(int visit) { return visible && windowVisible && host.isCatVisible("storage", visit); }
    private void syncScanButton() { setBtnEnabled(scanBtn, !scanning && !scanTriggering); }
    private void setResult(String kind, String text) { resultKind = kind == null ? "" : kind; resultText = text == null ? "" : text; syncResultView(); }
    private void syncResultView() {
        resultView.setText(resultText); resultView.setVisibility(resultText.isEmpty() ? GONE : VISIBLE);
        styleTv(resultView, theme, 12.5f, false, "ok".equals(resultKind) ? theme.okColor : ("err".equals(resultKind) ? theme.errColor : theme.fgMuted), false);
    }
    private void toastIfVisible(int visit, String msg) { if (!destroyed && isLive(visit) && msg != null && !msg.isEmpty()) host.toast(msg); }
    private boolean submit(ExecutorService ex, Runnable task) {
        if (destroyed) return false;
        try { ex.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 页面销毁过程中忽略异步任务 */ return false; }
    }
    private PageShellKit.CardList makeCard(Context ctx) { PageShellKit.CardList c = new PageShellKit.CardList(ctx, theme); c.setContentPaddingDp(14, 2); return c; }
    private View buildCardHead(Context ctx, String title, String desc, View... actions) {
        LinearLayout box = vCol(ctx); box.setPadding(0, theme.dp(12), 0, theme.dp(12));
        box.addView(makeTv(ctx, theme, 14.5f, true, theme.fg, false, title), new LinearLayout.LayoutParams(MP, WC));
        if (desc != null && !desc.isEmpty()) {
            TextView dv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted, false, desc); dv.setLineSpacing(theme.dpF(2f), 1f);
            box.addView(dv, lp(MP, WC, 0, theme.dp(3), 0, 0));
        }
        if (actions != null && actions.length > 0) box.addView(wrapBar(ctx, theme.dp(8), actions));
        return box;
    }
    private View buildItemRow(Context ctx, String title, String meta, boolean monoMeta, View actionBtn) {
        LinearLayout row = hRow(ctx, Gravity.CENTER_VERTICAL); row.setPadding(0, theme.dp(9), 0, theme.dp(9));
        LinearLayout col = vCol(ctx);
        TextView tv = makeTv(ctx, theme, 13.5f, false, theme.fg, false, title); tv.setMaxLines(2); tv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tv, new LinearLayout.LayoutParams(MP, WC));
        if (meta != null && !meta.isEmpty()) col.addView(makeTv(ctx, theme, 12f, false, theme.fgMuted, monoMeta, meta), lp(MP, WC, 0, theme.dp(2), 0, 0));
        row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        if (actionBtn != null) row.addView(actionBtn, lp(WC, WC, theme.dp(10), 0, 0, 0));
        return row;
    }
    private View wrapBar(Context ctx, int topPx, View... btns) {
        GeneralDialogsHelper.WrapRow bar = new GeneralDialogsHelper.WrapRow(ctx, theme.dp(8), theme.dp(8));
        bar.setClipChildren(false); bar.setClipToPadding(false); bar.setLayoutParams(lp(MP, WC, 0, topPx, 0, 0));
        for (View b : btns) if (b != null) bar.addView(b, new ViewGroup.LayoutParams(WC, WC));
        return bar;
    }
    private void syncCheckBox(TextView tv, GradientDrawable bg, boolean checked, boolean locked) {
        SkinRules r = theme.tokens.rules; bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(5f)));
        bg.setColor(checked ? theme.accent : Color.TRANSPARENT); bg.setStroke(theme.borderPx(1.5f), checked ? theme.accent : theme.fgMuted);
        tv.setText(checked ? "✓" : ""); tv.setAlpha(locked ? 0.4f : 1f);
    }
    private TextView makeBtn(Context ctx, String label, String variant, Runnable cb) { return PageShellKit.StyledButton.makeButton(ctx, theme, label, variant, true, cb); }
    private static void setBtnEnabled(View v, boolean en) { v.setEnabled(en); v.setAlpha(en ? 1f : 0.45f); }
    private static String autoCleanValueOf(SettingsOpsModels.AutoCleanConfig ac) { return ac != null && ac.enabled() ? ac.every() : "off"; }
    private static String errMsg(String s) { return s == null || s.isEmpty() ? NativeTheme.t("失败") : s; }
    private static SettingsOpsModels.StorageReport withAutoClean(SettingsOpsModels.StorageReport r, SettingsOpsModels.AutoCleanConfig ac) {
        return new SettingsOpsModels.StorageReport(r.ok(), r.scanning(), r.hasScan(), r.scannedAt(), r.scanMs(), r.totalBytes(), r.deviceFreeBytes(),
            r.deviceTotalBytes(), ac, r.categories(), r.tempPicks(), r.topSessions(), r.orphanComponents(), r.trashCount(), r.trashBytes(), r.usageBytes(), r.error());
    }
    private static String cacheLabel(String id) {
        return switch (id == null ? "" : id) { case "webview" -> NativeTheme.t("内置浏览器"); case "gh" -> "GitHub CLI"; case "pkg" -> NativeTheme.t("pkg 下载的安装包"); default -> id == null ? "" : id; };
    }
    private static String programRowTitle(SettingsOpsModels.StorageDetailRow r) {
        return switch (r.kind()) {
            case "toolkit" -> NativeTheme.t("工具包"); case "components" -> NativeTheme.t("组件");
            case "compData" -> NativeTheme.f("组件的运行数据（{0}）", "~/.hachimia");
            case "cli" -> ("claude".equals(r.id()) ? "Claude Code " : "Antigravity CLI (agy) ") + r.label() + (r.active() ? " · " + NativeTheme.t("正在用") : "");
            case "pkg" -> NativeTheme.f("pkg 装的 {0}", r.id() + (r.label().isEmpty() ? "" : " " + r.label()));
            case "workspace" -> NativeTheme.t("工作区");
            case "shared" -> r.id().endsWith("/hachimia") ? NativeTheme.t("共享目录 /sdcard/hachimia") : (NativeTheme.t("共享目录") + " " + r.id());
            default -> r.label().isEmpty() ? r.id() : r.label();
        };
    }
    private static String relTime(long tsMs) {
        if (tsMs <= 0L) return "—";
        long d = Math.max(0L, System.currentTimeMillis() - tsMs);
        if (d < 60_000L) return NativeTheme.t("刚刚");
        if (d < 3_600_000L) return NativeTheme.f("{0} 分钟前", d / 60_000L);
        if (d < 86_400_000L) return NativeTheme.f("{0} 小时前", d / 3_600_000L);
        if (d < 30L * 86_400_000L) return NativeTheme.f("{0} 天前", d / 86_400_000L);
        return DateFormat.getDateInstance(DateFormat.MEDIUM, appLocale()).format(new Date(tsMs));
    }
    private static Locale appLocale() { String c = NativeHostBridge.lang(); Locale l = (c == null || c.isEmpty()) ? null : Locale.forLanguageTag(c); return (l == null || l.getLanguage().isEmpty()) ? Locale.getDefault() : l; }
    private static ExecutorService daemonIo(String name) { return Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, name); th.setDaemon(true); return th; }); }
    private static LinearLayout vCol(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.VERTICAL); l.setClipChildren(false); l.setClipToPadding(false); return l; }
    private static LinearLayout hRow(Context ctx, int grav) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(grav); return l; }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono, String text) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col, mono); tv.setText(text); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col, boolean mono) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(mono ? t.monoTypeface : (bold ? t.uiBoldTypeface : t.uiTypeface)); if (mono) tv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p; }
}
