package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsOpsModels;
import ha.chi.mia.ui.net.SettingsOpsClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 原生设置「排障」分类页（catId = "trouble"）：诊断包、GitHub 反馈、恢复初始设置、本机自检、核对记录与修补、修复账本、运行状态与 cli doctor。 */
public final class TroubleSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final String CAT_ID = "trouble";
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT, MAX_POLL_FAILS = 6;
    private static final int B_SHARE = 0, B_ISSUE = 1, B_RESET = 2, B_ENV = 3, B_CHECK = 4, B_FIX = 5, B_STAT = 6, B_DOC = 7;
    private static final long ENV_POLL_MS = 5000L, FIX_POLL_MS = 1500L, FIX_INIT_MS = 1000L, FIX_RETRY_MS = 2000L;
    private static final Map<String, String> FIX_WHAT = Map.of("comp", "重新安装这个组件（会重新下载）", "mod", "重新安装这个工具包模块（会重新下载）", "devkit", "修复开发工具包：重新下载当前这一版并重装，装的时候暂停服务 1–2 分钟", "agy", "重新安装 Antigravity CLI (agy)", "claude", "重新安装 Antigravity CLI (agy)");
    private static final Map<String, String> STEP_KIND = Map.of("ok", "ok", "fail", "err", "run", "warn", "handed", "acc"), STEP_LABEL = Map.of("wait", "等待", "run", "进行中…", "ok", "完成", "fail", "失败", "handed", "已交给应用");
    private static final Map<String, String> LEDGER_KIND = Map.of("verify", "校验", "repair", "修复", "install", "安装", "uninstall", "卸载", "recover", "恢复", "safe-mode", "安全模式", "logs", "日志");
    private static final Map<String, String> RT_KEY = Map.of("gateway", "网关", "runtime", "运行时", "provider", "厂商", "upstream", "上游", "credentials", "凭据", "model", "模型", "generation", "生成", "workspace", "工作区");
    private static final Map<String, String> CRED_KEY = Map.of("key_configured", "已配置密钥", "key_missing", "未配置", "login_verify_required", "官方登录态 · 待完成安全验证", "login_unknown", "官方登录态 · 问不出登录状态", "login_stale_in", "官方登录态 · 上次问到时已登录", "login_stale_out", "官方登录态 · 上次问到时未登录", "login_in", "官方登录态 · 已登录", "login_out", "官方登录态 · 未登录");

    private final Context appCtx; private final SettingsHost host; private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = daemonPool("hachimia-set-trouble-io", 2), actionIo = daemonPool("hachimia-set-trouble-act", 2);
    private final AtomicInteger envPollGen = new AtomicInteger(0), fixPollGen = new AtomicInteger(0), statusSeq = new AtomicInteger(0), reconcileSeq = new AtomicInteger(0), ledgerSeq = new AtomicInteger(0);
    private final boolean[] busy = new boolean[8];
    private final ScrollView scrollView; private final PageShellKit.PageWrap pageWrap; private final PageShellKit.SectionHeader header;
    private final PageShellKit.CardList actionsCard, envCard, reconcileCard, ledgerCard, statusCard;
    private final FormControlsKit.SettingRow shareLogsRow, issueRow, factoryResetRow;
    private final FormControlsKit.SettingBlock envBlock, reconcileBlock, ledgerBlock, statusBlock;
    private final TextView shareLogsBtn, issueBtn, factoryResetBtn, envRerunBtn, reconcileCheckBtn, reconcileFixAllBtn, ledgerToggleBtn, statusRefreshBtn, doctorBtn, doctorToggleBtn, doctorCopyBtn;
    private final TextView envSummaryTv, envErrTv, envFailToggleTv, reconcileSummaryTv, statusErrTv, doctorOutTv;
    private final PageShellKit.StatusPill envRunningPill;
    private final LinearLayout envFailListBox, reconcileListBox, ledgerListBox, statusKvBox, doctorPanel;
    private final MaxHeightScrollView ledgerScrollWrap, doctorScrollWrap;
    private final GradientDrawable statusKvBg = new GradientDrawable(), doctorBg = new GradientDrawable();
    private NativeTheme theme; private FormControlsKit.GoldenDialog activeDialog;
    private SettingsOpsModels.EnvFacts envFacts; private SettingsOpsModels.ReconcileStatus reconcileStatus;
    private SettingsOpsModels.ReconcileFixProgress fixProgress; private SettingsOpsModels.RuntimeStatusBox runtimeStatus;
    private List<SettingsOpsModels.LedgerEntry> ledgerItems = List.of();
    private String ledgerErr = "", statusErr = "", doctorOutput = "";
    private boolean actionsIsApp = true, ledgerSupported = true, ledgerLoaded, ledgerExpanded, envRunning, envFailExpanded, reconcileAlwaysShow, doctorVisible, doctorExpanded = true, visible, paused, windowVisible = true;
    private volatile boolean destroyed; private int activeVisit, envPollFails, fixPollFails;
    private final Runnable envPollTask = () -> { if (isPollLive(activeVisit)) loadEnvFacts(activeVisit); }, fixPollTask = this::pollReconcileFixTick, fixRefreshTask = () -> { if (isPollLive(activeVisit)) { fixProgress = null; loadReconcile(activeVisit, false, true); } };

    public TroubleSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setFillViewport(true); scrollView.setClipChildren(false); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, theme, SkinPageMetrics.PAGE_MAX_W_NARROW_DP); LinearLayout root = pageWrap.content();
        header = new PageShellKit.SectionHeader(ctx, theme, "ic_wrench", theme.accent, "", null); ((LinearLayout.LayoutParams) header.getLayoutParams()).topMargin = theme.dp(4); root.addView(header);

        actionsCard = makeCard(ctx); shareLogsBtn = makeBtn(ctx, "", "primary", true, this::confirmShareLogs); shareLogsRow = makeRow(ctx, shareLogsBtn, false);
        issueBtn = makeBtn(ctx, "", "ghost", true, () -> launchIssueDraft(activeVisit)); issueRow = makeRow(ctx, issueBtn, false);
        factoryResetBtn = makeBtn(ctx, "", "danger", true, this::confirmFactoryReset); factoryResetRow = makeRow(ctx, factoryResetBtn, false);
        rebuildActionRows(true); root.addView(actionsCard, lp(MP, WC, 0, 0, 0, theme.dp(12)));

        envCard = makeCard(ctx); envBlock = makeBlock(ctx, true); envRerunBtn = makeBtn(ctx, "", "ghost", true, this::onRerunEnvFacts);
        envBlock.headerRow().setControl(envRerunBtn); envBlock.headerRow().setCompactControl(false);
        envRunningPill = new PageShellKit.StatusPill(ctx, theme, "warn", "", true); envRunningPill.setVisibility(GONE); addBody(envBlock, envRunningPill, WC, 4, 4);
        envSummaryTv = makeTv(ctx, theme, 13f, false, theme.fgMuted); envSummaryTv.setLineSpacing(theme.dpF(2f), 1f); addBody(envBlock, envSummaryTv, MP, 2, 0);
        envErrTv = makeHiddenTv(ctx, 12.5f, false, theme.warnColor); addBody(envBlock, envErrTv, MP, 4, 0);
        envFailToggleTv = makeHiddenTv(ctx, 12.5f, true, theme.fgSub); envFailToggleTv.setClickable(true); envFailToggleTv.setFocusable(true); envFailToggleTv.setPadding(0, theme.dp(6), 0, theme.dp(4));
        envFailToggleTv.setOnClickListener(v -> { envFailExpanded = !envFailExpanded; renderEnvFacts(); }); envBlock.addBodyView(envFailToggleTv);
        envFailListBox = vBox(ctx); envFailListBox.setVisibility(GONE); envBlock.addBodyView(envFailListBox); mountCard(root, envCard, envBlock, 12);

        reconcileCard = makeCard(ctx); reconcileBlock = makeBlock(ctx, true); reconcileCheckBtn = makeBtn(ctx, "", "ghost", true, this::onCheckReconcile);
        reconcileFixAllBtn = makeBtn(ctx, "", "primary", true, () -> confirmReconcileFix(true, null)); reconcileFixAllBtn.setVisibility(GONE);
        reconcileBlock.addBodyView(btnBar(ctx, theme.dp(4), theme.dp(8), reconcileCheckBtn, reconcileFixAllBtn));
        reconcileSummaryTv = makeHiddenTv(ctx, 12.5f, false, theme.fgMuted); addBody(reconcileBlock, reconcileSummaryTv, MP, 8, 0);
        reconcileListBox = vBox(ctx); reconcileListBox.setVisibility(GONE); addBody(reconcileBlock, reconcileListBox, MP, 6, 0); mountCard(root, reconcileCard, reconcileBlock, 12);

        ledgerCard = makeCard(ctx); ledgerBlock = makeBlock(ctx, false); ledgerToggleBtn = makeBtn(ctx, "", "ghost", true, this::onToggleLedger);
        ledgerBlock.headerRow().setControl(ledgerToggleBtn); ledgerBlock.headerRow().setCompactControl(true);
        ledgerScrollWrap = new MaxHeightScrollView(ctx, theme.dp(300)); ledgerScrollWrap.setVisibility(GONE); ledgerListBox = vBox(ctx);
        ledgerScrollWrap.addView(ledgerListBox, new ViewGroup.LayoutParams(MP, WC)); addBody(ledgerBlock, ledgerScrollWrap, MP, 6, 0); mountCard(root, ledgerCard, ledgerBlock, 12);

        statusCard = makeCard(ctx); statusBlock = makeBlock(ctx, false); statusRefreshBtn = makeBtn(ctx, "", "ghost", true, () -> loadRuntimeStatus(activeVisit, true));
        doctorBtn = makeBtn(ctx, "", "ghost", true, this::onRunCliDoctor); statusBlock.addBodyView(btnBar(ctx, theme.dp(2), theme.dp(8), statusRefreshBtn, doctorBtn));
        statusErrTv = makeHiddenTv(ctx, 12.5f, false, theme.fgMuted); addBody(statusBlock, statusErrTv, MP, 8, 0);
        statusKvBox = vBox(ctx); statusKvBox.setBackground(statusKvBg); addBody(statusBlock, statusKvBox, MP, 8, 0);
        doctorPanel = vBox(ctx); doctorPanel.setBackground(doctorBg); doctorPanel.setVisibility(GONE);
        doctorToggleBtn = makeBtn(ctx, "", "subtle", true, () -> { doctorExpanded = !doctorExpanded; renderDoctorPanel(); });
        doctorCopyBtn = makeBtn(ctx, "", "subtle", true, () -> { if (!busy[B_DOC] && !doctorOutput.isEmpty()) host.copyText(NativeTheme.t("跑一次 doctor"), doctorOutput); });
        doctorPanel.addView(btnBar(ctx, 0, theme.dp(8), doctorToggleBtn, doctorCopyBtn));
        doctorScrollWrap = new MaxHeightScrollView(ctx, theme.dp(260)); doctorOutTv = makeTv(ctx, theme, 11.5f, false, theme.fgSub);
        doctorOutTv.setTypeface(theme.monoTypeface); doctorOutTv.setLineSpacing(theme.dpF(2f), 1f);
        doctorScrollWrap.addView(doctorOutTv, new ViewGroup.LayoutParams(MP, WC)); doctorPanel.addView(doctorScrollWrap, lp(MP, WC, 0, theme.dp(8), 0, 0));
        addBody(statusBlock, doctorPanel, MP, 10, 0); mountCard(root, statusCard, statusBlock, 0);
        scrollView.addView(pageWrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        refreshTexts(); applyTheme(theme);
    }

    @Override public String catId() { return CAT_ID; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) { if (destroyed) return; scrollView.scrollTo(0, 0); activateAndReload(visitToken, true); if (triggerAction) launchIssueDraft(visitToken); }
    @Override public void onLeave() { visible = false; stopAllPolling(); dismissActiveDialog(); }
    @Override public void onPause() { paused = true; stopAllPolling(); }
    @Override public void onResume(int visitToken) { if (!destroyed) activateAndReload(visitToken, ledgerExpanded); }
    @Override public boolean onBackPressed() { FormControlsKit.GoldenDialog d = activeDialog; if (d != null && d.isShowing()) { dismissActiveDialog(); return true; } return false; }
    @Override public void onLanguageChanged() { refreshTexts(); renderAllDynamic(); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); windowVisible = visibility == VISIBLE; if (!windowVisible) stopAllPolling(); }
    @Override protected void onDetachedFromWindow() { windowVisible = false; stopAllPolling(); super.onDetachedFromWindow(); }
    @Override public void destroy() { destroyed = true; visible = false; paused = true; windowVisible = false; stopAllPolling(); dismissActiveDialog(); mainHandler.removeCallbacksAndMessages(null); io.shutdownNow(); actionIo.shutdownNow(); }
    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; pageWrap.applyTheme(next); header.setIcon("ic_wrench", next.accent); header.applyTheme(next);
        for (PageShellKit.CardList c : new PageShellKit.CardList[] { actionsCard, envCard, reconcileCard, ledgerCard, statusCard }) c.applyTheme(next);
        for (FormControlsKit.SettingRow r : new FormControlsKit.SettingRow[] { shareLogsRow, issueRow, factoryResetRow }) r.applyTheme(next);
        for (FormControlsKit.SettingBlock b : new FormControlsKit.SettingBlock[] { envBlock, reconcileBlock, ledgerBlock, statusBlock }) b.applyTheme(next);
        envRunningPill.applyTheme(next); styleBtns(next, "primary", shareLogsBtn, reconcileFixAllBtn); styleBtns(next, "danger", factoryResetBtn);
        styleBtns(next, "ghost", issueBtn, envRerunBtn, reconcileCheckBtn, ledgerToggleBtn, statusRefreshBtn, doctorBtn); styleBtns(next, "subtle", doctorToggleBtn, doctorCopyBtn);
        styleCodeBox(statusKvBox, statusKvBg, next, false); styleCodeBox(doctorPanel, doctorBg, next, true);
        styleTv(envErrTv, next, 12.5f, false, next.warnColor); styleTv(envFailToggleTv, next, 12.5f, true, next.fgSub);
        styleTv(doctorOutTv, next, 11.5f, false, next.fgSub); doctorOutTv.setTypeface(next.monoTypeface);
        ledgerScrollWrap.setMaxHeightPx(next.dp(300)); doctorScrollWrap.setMaxHeightPx(next.dp(260)); renderAllDynamic();
    }
    private void activateAndReload(int visitToken, boolean fetchLedgerNow) {
        activeVisit = visitToken; visible = true; paused = false; if (!isAttachedToWindow() || getWindowVisibility() == VISIBLE) windowVisible = true;
        stopAllPolling(); loadRuntimeStatus(visitToken, false); loadEnvFacts(visitToken); loadReconcile(visitToken, false, false); if (fetchLedgerNow) loadLedger(visitToken);
    }
    private void refreshTexts() {
        header.setTitle(NativeTheme.t("排障"));
        setCopy(shareLogsRow, "打包诊断", "导出脱敏日志与环境状态（不含密钥、邮箱与对话内容），便于排查或附入 Issue。"); shareLogsBtn.setText(NativeTheme.t("导出诊断包"));
        setCopy(issueRow, "到 GitHub 反馈", "打开新建 Issue 页面并预填机型、系统版本与自检结果（不含日志与对话）。"); issueBtn.setText(NativeTheme.t(busy[B_ISSUE] ? "加载中…" : "到 GitHub 反馈"));
        setCopy(factoryResetRow, "恢复初始设置", "重置用户级配置、应用设置与 shell 启动文件，原文件备份至 ~/.ccapp-reset；会话、工作区与工具包保留（密钥默认保留）。"); factoryResetBtn.setText(NativeTheme.t("恢复初始设置"));
        setCopy(envBlock.headerRow(), "本机自检", "检测编译器、Python、Node、git 等可用状态并同步给 Antigravity（更新后自动重测）。"); envRerunBtn.setText(NativeTheme.t("重新自检")); envRunningPill.setStatus("warn", NativeTheme.t("自检进行中"));
        setCopy(reconcileBlock.headerRow(), "核对记录", "组件、模块、包清单与磁盘是否一致"); reconcileCheckBtn.setText(NativeTheme.t("核对记录")); reconcileFixAllBtn.setText(NativeTheme.t("全部修补"));
        setCopy(ledgerBlock.headerRow(), "修复账本", "安装、校验、修复做过什么"); ledgerToggleBtn.setText(NativeTheme.t(ledgerExpanded ? "收起" : "展开"));
        statusBlock.headerRow().setTitle(NativeTheme.t("运行状态")); statusRefreshBtn.setText(NativeTheme.t("刷新")); doctorBtn.setText(NativeTheme.t("跑一次 doctor")); doctorCopyBtn.setText(NativeTheme.t("复制"));
    }
    private void renderAllDynamic() { renderEnvFacts(); renderReconcile(); renderLedger(); renderRuntimeStatus(); renderDoctorPanel(); }

    // ── 快捷操作：导出诊断包 / GitHub 反馈 / 恢复初始设置 ──────────────────
    private void confirmShareLogs() {
        if (destroyed || busy[B_SHARE]) return;
        showConfirmDialog(NativeTheme.t("打包诊断"), NativeTheme.t("导出诊断包并调用系统分享？\n\n包含：版本与机型、工具包与自检状态、近期脱敏日志、修复账本、网络连通结果。\n不含：密钥、凭据、邮箱、消息正文与会话记录。"),
            NativeTheme.t("继续"), "primary", () -> { int v = activeVisit; if (runGuarded(B_SHARE, shareLogsBtn, actionIo, () -> SettingsOpsClient.shareLogs(appCtx), res -> { if (!res.ok()) toastIfVisible(v, NativeTheme.f("没分享成：{0}", !res.message().isEmpty() ? res.message() : res.error())); })) toastIfVisible(v, NativeTheme.t("正在打包日志…")); });
    }
    private void launchIssueDraft(int visit) {
        if (!runGuarded(B_ISSUE, issueBtn, actionIo, () -> SettingsOpsClient.fetchIssueDraft(appCtx), res -> {
            issueBtn.setText(NativeTheme.t("到 GitHub 反馈"));
            if (host.isCatVisible(CAT_ID, visit)) { if (!res.ok() || res.draft() == null) toastIfVisible(visit, res.error().isEmpty() ? NativeTheme.t("操作失败") : res.error()); else showIssueDraftDialog(res.draft()); }
        })) return;
        issueBtn.setText(NativeTheme.t("加载中…"));
    }
    private void showIssueDraftDialog(SettingsOpsModels.IssueDraft draft) {
        showTrackedDialog(NativeTheme.t("到 GitHub 反馈"), dlg -> {
            Context ctx = getContext(); addText(dlg.body(), NativeTheme.t("将打开 GitHub 的新建 Issue 页面，下面这些会预先填好，提交前还能改："), 13f, false, theme.fgMuted, false, 0, 10);
            if (!draft.title().isEmpty()) addText(dlg.body(), draft.title(), 13.5f, true, theme.fg, false, 0, 8);
            GradientDrawable bg = new GradientDrawable(); LinearLayout box = vBox(ctx); box.setBackground(bg); styleCodeBox(box, bg, theme, true);
            addText(box, draft.previewDeviceSection(1500) + (draft.truncated() ? ("\n" + NativeTheme.t("…（已截断）")) : ""), 12f, false, theme.fgSub, true, 0, 0);
            dlg.body().addView(box, lp(MP, WC, 0, 0, 0, theme.dp(12)));
            dlg.body().addView(btnBar(ctx, theme.dp(4), theme.dp(8), makeBtn(ctx, NativeTheme.t("取消"), "ghost", false, dlg::dismiss),
                makeBtn(ctx, NativeTheme.t("复制全文"), "ghost", false, () -> host.copyText(NativeTheme.t("到 GitHub 反馈"), draft.body())),
                makeBtn(ctx, NativeTheme.t("在浏览器打开"), "primary", false, () -> { dlg.dismiss(); if (!draft.url().isEmpty()) host.openExternalUrl(draft.url()); })));
        });
    }
    private void confirmFactoryReset() {
        if (destroyed || busy[B_RESET]) return;
        String msg = NativeTheme.t("重置为初始配置（网关会短暂重启并中断当前运行任务）。") + "\n\n" + NativeTheme.t("重置范围：Antigravity CLI 用户级配置（CLAUDE.md、rules、技能、插件、命令、子代理、钩子、settings、MCP、记忆）、应用与端侧设置、shell 启动文件；应用自带文件按安装包重铺，并退出安全模式。") + "\n\n" + NativeTheme.t("保留内容：原配置备份至 ~/.ccapp-reset/<时间>；会话、工作区、工具包、组件及 ssh/git 配置不受影响。");
        showConfirmDialog(NativeTheme.t("恢复初始设置？"), msg, NativeTheme.t("恢复初始设置"), "danger", () -> { int v = activeVisit; runGuarded(B_RESET, factoryResetBtn, actionIo, () -> SettingsOpsClient.factoryReset(appCtx), res -> { if (!res.ok()) toastIfVisible(v, !res.message().isEmpty() ? res.message() : (!res.error().isEmpty() ? res.error() : NativeTheme.t("没弹出确认框"))); }); });
    }

    // ── 本机自检（/api/env-facts，运行中 5s 轮询） ─────────────────────────
    private void loadEnvFacts(int visit) {
        runPolled(envPollGen, envPollTask, visit, () -> SettingsOpsClient.fetchEnvFacts(appCtx), (res, myGen) -> {
            if (res.ok() && res.facts() != null) { applyEnvFacts(res.facts(), visit, myGen); return; }
            if (envRunning) { if (++envPollFails <= MAX_POLL_FAILS) mainHandler.postDelayed(envPollTask, ENV_POLL_MS); else { envRunning = false; renderEnvFacts(); } }
        });
    }
    private void onRerunEnvFacts() {
        if (destroyed || busy[B_ENV] || envRunning) return;
        int visit = activeVisit, myGen = envPollGen.incrementAndGet(); mainHandler.removeCallbacks(envPollTask);
        if (runGuarded(B_ENV, envRerunBtn, io, () -> SettingsOpsClient.rerunEnvFacts(appCtx), res -> {
            boolean own = envPollGen.get() == myGen || !isPollLive(visit);
            if (res.ok() && res.facts() != null) { if (envPollGen.get() == myGen && isPollLive(visit)) applyEnvFacts(res.facts(), visit, myGen); else if (own) { envFacts = res.facts(); envRunning = res.facts().running(); renderEnvFacts(); } }
            else { if (own) { envRunning = false; renderEnvFacts(); } toastIfVisible(visit, res.error().isEmpty() ? NativeTheme.t("操作失败") : res.error()); }
        })) { envRunning = true; renderEnvFacts(); }
    }
    private void applyEnvFacts(SettingsOpsModels.EnvFacts facts, int visit, int gen) { envFacts = facts; envRunning = facts.running(); envPollFails = 0; renderEnvFacts(); mainHandler.removeCallbacks(envPollTask); if (envRunning && envPollGen.get() == gen && isPollLive(visit)) mainHandler.postDelayed(envPollTask, ENV_POLL_MS); }
    private void renderEnvFacts() {
        if (envFacts == null) { envCard.setVisibility(VISIBLE); envRunningPill.setVisibility(GONE); envErrTv.setVisibility(GONE); envFailToggleTv.setVisibility(GONE); envFailListBox.setVisibility(GONE); envSummaryTv.setText(NativeTheme.t("读取中…")); styleTv(envSummaryTv, theme, 13f, false, theme.fgMuted); envRerunBtn.setEnabled(!busy[B_ENV] && !envRunning); return; }
        envCard.setVisibility(envFacts.supported() ? VISIBLE : GONE); if (!envFacts.supported()) return;
        envRerunBtn.setEnabled(!busy[B_ENV] && !envRunning); envRunningPill.setVisibility(envRunning ? VISIBLE : GONE); envRunningPill.setStatus("warn", NativeTheme.t("自检进行中"));
        StringBuilder sb = new StringBuilder(); if (envRunning) sb.append(NativeTheme.t("正在自检…（要一两分钟）"));
        if (envFacts.hasResult()) { if (sb.length() > 0) sb.append('\n'); sb.append(NativeTheme.f("上次 {0}：通过 {1} 项，失败 {2} 项", formatTime(envFacts.checkedAt()), envFacts.passCount(), envFacts.failCount())); if (envFacts.stale()) sb.append(" · ").append(NativeTheme.t("工具包或应用更新前测的")); }
        else if (!envRunning) sb.append(NativeTheme.t("还没有自检结果"));
        envSummaryTv.setText(sb.toString()); styleTv(envSummaryTv, theme, 13f, false, envFacts.hasResult() || envRunning ? theme.fgSub : theme.fgMuted);
        boolean showErr = !envFacts.error().isEmpty() && !envRunning; envErrTv.setVisibility(showErr ? VISIBLE : GONE);
        if (showErr) envErrTv.setText(NativeTheme.f("上次没跑出结果：{0}", "timeout".equals(envFacts.error()) ? NativeTheme.t("超时了") : ("empty".equals(envFacts.error()) ? NativeTheme.t("没有输出") : envFacts.error())));
        List<String> fails = envFacts.failItems(); envFailToggleTv.setVisibility(fails.isEmpty() ? GONE : VISIBLE); envFailListBox.removeAllViews(); envFailListBox.setVisibility(!fails.isEmpty() && envFailExpanded ? VISIBLE : GONE);
        if (!fails.isEmpty()) { envFailToggleTv.setText(SkinRules.toggleTriGlyph(envFailExpanded) + " " + NativeTheme.t("失败项") + " (" + fails.size() + ")"); if (envFailExpanded) for (String item : fails) addText(envFailListBox, "· " + item, 12f, false, theme.fgSub, true, 2, 2); }
    }

    // ── 状态核对与修补（/api/reconcile & /api/reconcile/fix，修补中 1.5s 轮询） ──
    private void loadReconcile(int visit, boolean run, boolean alwaysShow) {
        int mySeq = reconcileSeq.incrementAndGet();
        Consumer<SettingsOpsClient.ReconcileResult> onRes = res -> {
            if (mySeq != reconcileSeq.get() || !isPollLive(visit)) return;
            if (!res.ok() || res.status() == null) { if (run) toastIfVisible(visit, NativeTheme.t("核对失败")); return; }
            reconcileStatus = res.status(); if (alwaysShow || run) reconcileAlwaysShow = true;
            if (!reconcileStatus.supported()) { fixProgress = null; if (run) toastIfVisible(visit, NativeTheme.t("这里没有工具包，不用核对")); }
            renderReconcile();
            if (reconcileStatus.supported()) runPolled(fixPollGen, fixPollTask, visit, () -> SettingsOpsClient.fetchReconcileFixStatus(appCtx), (fr, myGen) -> {
                if (mySeq != reconcileSeq.get() || !fr.ok() || fr.progress() == null) return;
                SettingsOpsModels.ReconcileFixProgress p = fr.progress(); long fixTs = p.endMs() > 0L ? p.endMs() : p.atMs();
                if (p.running()) { fixPollFails = 0; applyFixProgress(p, visit, myGen); } else if (fixProgress != null) { SettingsOpsModels.ReconcileFixProgress next = (!run && !busy[B_CHECK] && p.hasHanded() && !(fixTs > 0L && reconcileStatus.atMs() >= fixTs)) ? p : null; if (next == null || !next.equals(fixProgress)) { fixProgress = next; renderReconcile(); } }
            });
        };
        if (run) { if (runGuarded(B_CHECK, reconcileCheckBtn, actionIo, () -> SettingsOpsClient.fetchReconcile(appCtx, true), onRes)) toastIfVisible(visit, NativeTheme.t("正在核对…")); }
        else submit(io, () -> { SettingsOpsClient.ReconcileResult r = SettingsOpsClient.fetchReconcile(appCtx, false); if (!destroyed) mainHandler.post(() -> { if (!destroyed) onRes.accept(r); }); });
    }
    private void onCheckReconcile() { if (destroyed || busy[B_CHECK]) return; fixPollGen.incrementAndGet(); mainHandler.removeCallbacks(fixPollTask); mainHandler.removeCallbacks(fixRefreshTask); fixProgress = null; loadReconcile(activeVisit, true, true); }
    private void confirmReconcileFix(boolean all, SettingsOpsModels.ReconcileFinding one) {
        if (destroyed || busy[B_FIX]) return;
        List<SettingsOpsModels.ReconcileFinding> targets = all ? (reconcileStatus != null ? reconcileStatus.fixableFindings() : List.of()) : (one != null ? List.of(one) : List.of());
        if (targets.isEmpty()) return;
        Set<String> lines = new LinkedHashSet<>(); for (SettingsOpsModels.ReconcileFinding f : targets) lines.add("· " + f.msg() + "\n   → " + tMap(FIX_WHAT, f.act(), ""));
        String body = NativeTheme.t(all ? "按下面的顺序修补，做完自动再核对一次：" : "修补这一项：") + "\n\n" + String.join("\n", lines) + "\n\n" + NativeTheme.t("重装要联网下载；你自己的文件、会话和设置不受影响。继续？");
        showConfirmDialog(NativeTheme.t(all ? "全部修补" : "修补"), body, NativeTheme.t("继续"), "primary", () -> startReconcileFix(activeVisit, all, all ? List.of() : List.of(one.key())));
    }
    private void startReconcileFix(int visit, boolean all, List<String> keys) {
        reconcileSeq.incrementAndGet(); int myGen = fixPollGen.incrementAndGet(); mainHandler.removeCallbacks(fixPollTask); mainHandler.removeCallbacks(fixRefreshTask);
        if (!runGuarded(B_FIX, reconcileFixAllBtn, io, () -> SettingsOpsClient.startReconcileFix(appCtx, all, keys), res -> {
            if (!res.ok() || res.progress() == null) { renderReconcile(); toastIfVisible(visit, res.error().isEmpty() ? NativeTheme.t("失败") : res.error()); return; }
            if (fixPollGen.get() != myGen || !isPollLive(visit)) return;
            fixPollFails = 0; fixProgress = res.progress(); renderReconcile();
            if (fixProgress.running()) mainHandler.postDelayed(fixPollTask, FIX_INIT_MS); else applyFixProgress(fixProgress, visit, myGen);
        })) return;
        renderReconcile();
    }
    private void pollReconcileFixTick() {
        int visit = activeVisit; if (!isPollLive(visit)) return;
        runPolled(fixPollGen, fixPollTask, visit, () -> SettingsOpsClient.fetchReconcileFixStatus(appCtx), (res, myGen) -> {
            if (!res.ok() || res.progress() == null) { if (++fixPollFails <= MAX_POLL_FAILS) mainHandler.postDelayed(fixPollTask, FIX_RETRY_MS); return; }
            fixPollFails = 0; applyFixProgress(res.progress(), visit, myGen);
        });
    }
    private void applyFixProgress(SettingsOpsModels.ReconcileFixProgress prog, int visit, int gen) {
        fixProgress = prog; renderReconcile(); mainHandler.removeCallbacks(fixPollTask); mainHandler.removeCallbacks(fixRefreshTask);
        if (prog.running()) { if (fixPollGen.get() == gen && isPollLive(visit)) mainHandler.postDelayed(fixPollTask, FIX_POLL_MS); return; }
        int failed = prog.failedCount(); if (prog.hasHanded()) { toastIfVisible(visit, NativeTheme.t("交给应用的步骤还在进行，做完后再点「核对记录」")); return; }
        toastIfVisible(visit, failed > 0 ? NativeTheme.f("修补结束，有 {0} 步没成", failed) : NativeTheme.t("修补结束"));
        if (fixPollGen.get() == gen && isPollLive(visit)) mainHandler.postDelayed(fixRefreshTask, failed > 0 ? 8000L : 3000L);
    }
    private void renderReconcile() {
        reconcileListBox.removeAllViews(); Context ctx = getContext();
        if (fixProgress != null && !fixProgress.steps().isEmpty()) {
            reconcileFixAllBtn.setVisibility(GONE); reconcileSummaryTv.setVisibility(VISIBLE); reconcileListBox.setVisibility(VISIBLE);
            reconcileSummaryTv.setText(NativeTheme.t(fixProgress.running() ? "正在修补，关掉这一页也不影响，做完会自动再核对：" : (fixProgress.hasHanded() ? "还有步骤在应用里进行：" : "修补结束：")));
            styleTv(reconcileSummaryTv, theme, 12.5f, false, theme.fgMuted);
            for (SettingsOpsModels.ReconcileFixStep s : fixProgress.steps()) {
                LinearLayout card = makeItemBox(ctx, "fail".equals(s.state()));
                addTitleRow(card, s.msg(), true, new PageShellKit.StatusPill(ctx, theme, STEP_KIND.getOrDefault(s.state(), "neutral"), tMap(STEP_LABEL, s.state(), s.state()), true));
                String sub = tMap(FIX_WHAT, s.act(), "") + (s.note().isEmpty() ? "" : " · " + s.note());
                if (!sub.isEmpty()) addText(card, sub, 12f, false, theme.fgMuted, false, 4, 0);
                reconcileListBox.addView(card, lp(MP, WC, 0, 0, 0, theme.dp(8)));
            }
            if (fixProgress.hasHanded()) addText(reconcileListBox, NativeTheme.t("交给应用的那几步在「设置 → 更新」里看进度，做完后再点「核对记录」。"), 12.5f, false, theme.fgMuted, false, 4, 4);
            return;
        }
        if (reconcileStatus == null) { reconcileFixAllBtn.setVisibility(GONE); reconcileSummaryTv.setVisibility(GONE); reconcileListBox.setVisibility(GONE); return; }
        if (!reconcileStatus.supported()) { reconcileFixAllBtn.setVisibility(GONE); reconcileListBox.setVisibility(GONE); reconcileSummaryTv.setVisibility(reconcileAlwaysShow ? VISIBLE : GONE); reconcileSummaryTv.setText(NativeTheme.t("这里没有工具包，不用核对")); styleTv(reconcileSummaryTv, theme, 12.5f, false, theme.fgMuted); return; }
        int bad = reconcileStatus.badCount(); reconcileFixAllBtn.setVisibility(reconcileStatus.fixableFindings().size() > 1 ? VISIBLE : GONE); reconcileFixAllBtn.setEnabled(!busy[B_FIX]);
        reconcileSummaryTv.setVisibility(reconcileStatus.atMs() > 0L ? VISIBLE : GONE);
        if (reconcileStatus.atMs() > 0L) { reconcileSummaryTv.setText((bad > 0 ? NativeTheme.f("记录和磁盘有 {0} 处对不上：", bad) : NativeTheme.t("记录和磁盘一致")) + " · " + formatTime(reconcileStatus.atMs())); styleTv(reconcileSummaryTv, theme, 12.5f, false, bad > 0 ? theme.warnColor : theme.fgMuted); }
        if ((!reconcileAlwaysShow && bad == 0) || reconcileStatus.findings().isEmpty()) { reconcileListBox.setVisibility(GONE); return; }
        reconcileListBox.setVisibility(VISIBLE);
        for (SettingsOpsModels.ReconcileFinding f : reconcileStatus.findings()) {
            LinearLayout card = makeItemBox(ctx, f.isBad());
            TextView fb = f.isFixable() ? makeBtn(ctx, NativeTheme.t("修补"), "ghost", true, () -> confirmReconcileFix(false, f)) : null;
            if (fb != null) fb.setEnabled(!busy[B_FIX]);
            addTitleRow(card, f.msg(), f.isBad(), fb);
            if (!f.fix().isEmpty()) addText(card, NativeTheme.t("怎么办：") + f.fix(), 12f, false, theme.fgMuted, false, 4, 0);
            if (!f.samples().isEmpty()) addText(card, String.join("\n", f.samples().subList(0, Math.min(5, f.samples().size()))), 11.5f, false, theme.fgSub, true, 4, 0);
            reconcileListBox.addView(card, lp(MP, WC, 0, 0, 0, theme.dp(8)));
        }
    }

    // ── 修复账本（/api/ledger，可折叠滚动，items==null 隐藏） ──────────────
    private void onToggleLedger() { ledgerExpanded = !ledgerExpanded; renderLedger(); if (ledgerExpanded) loadLedger(activeVisit); }
    private void loadLedger(int visit) {
        int mySeq = ledgerSeq.incrementAndGet();
        submit(io, () -> { SettingsOpsClient.LedgerResult res = SettingsOpsClient.fetchLedger(appCtx, 60); if (!destroyed) mainHandler.post(() -> {
            if (destroyed || mySeq != ledgerSeq.get() || !host.isCatVisible(CAT_ID, visit)) return;
            ledgerLoaded = true; if (!res.ok()) { ledgerErr = res.error(); ledgerSupported = true; } else { ledgerErr = ""; ledgerSupported = res.supported(); ledgerItems = res.items(); } renderLedger();
        }); });
    }
    private void renderLedger() {
        boolean supported = ledgerSupported && (runtimeStatus == null || runtimeStatus.hasLedger());
        ledgerCard.setVisibility(supported ? VISIBLE : GONE); ledgerToggleBtn.setText(NativeTheme.t(ledgerExpanded ? "收起" : "展开"));
        if (!supported || !ledgerExpanded) { ledgerScrollWrap.setVisibility(GONE); return; }
        ledgerScrollWrap.setVisibility(VISIBLE); ledgerListBox.removeAllViews(); Context ctx = getContext();
        if (!ledgerLoaded || !ledgerErr.isEmpty() || ledgerItems.isEmpty()) {
            addText(ledgerListBox, !ledgerLoaded ? NativeTheme.t("读取中…") : (!ledgerErr.isEmpty() ? NativeTheme.f("修复账本读取失败：{0}", ledgerErr) : NativeTheme.t("还没有记录。安装、校验、修复、启动时的恢复都会记在这里。")), 12.5f, false, theme.fgMuted, false, 4, 4); return;
        }
        for (SettingsOpsModels.LedgerEntry e : ledgerItems) {
            LinearLayout card = makeItemBox(ctx, !e.ok()); TextView atTv = makeTv(ctx, theme, 11.5f, false, theme.fgMuted); atTv.setText(formatTime(e.atMs()));
            card.addView(btnBar(ctx, 0, theme.dp(6), atTv, new PageShellKit.StatusPill(ctx, theme, "neutral", tMap(LEDGER_KIND, e.action(), e.action()), false), new PageShellKit.StatusPill(ctx, theme, e.ok() ? "ok" : "err", NativeTheme.t(e.ok() ? "完成" : "失败"), true)));
            if (!e.msg().isEmpty()) addText(card, e.msg(), 13f, false, theme.fg, false, 5, 0);
            String extra = !e.samples().isEmpty() ? String.join("\n", e.samples().subList(0, Math.min(5, e.samples().size()))) : e.detail();
            if (!extra.isEmpty()) { TextView dTv = addText(card, extra, 11.5f, false, theme.fgMuted, true, 4, 0); dTv.setMaxLines(5); dTv.setEllipsize(TextUtils.TruncateAt.END); }
            ledgerListBox.addView(card, lp(MP, WC, 0, 0, 0, theme.dp(8)));
        }
    }

    // ── 运行状态（8 行 KV）与 cli doctor（30s 超时） ───────────────────────
    private void loadRuntimeStatus(int visit, boolean manual) {
        int mySeq = statusSeq.incrementAndGet();
        Consumer<SettingsOpsClient.RuntimeStatusResult> onRes = res -> {
            if (mySeq != statusSeq.get() || !host.isCatVisible(CAT_ID, visit)) return;
            if (res.ok() && res.status() != null) { runtimeStatus = res.status(); statusErr = ""; if (actionsIsApp != runtimeStatus.isApp()) rebuildActionRows(runtimeStatus.isApp()); renderRuntimeStatus(); renderLedger(); if (manual) toastIfVisible(visit, NativeTheme.t("已刷新")); }
            else { statusErr = res.error(); renderRuntimeStatus(); if (manual) toastIfVisible(visit, NativeTheme.f("刷新失败：{0}", statusErr)); }
        };
        if (manual) runGuarded(B_STAT, statusRefreshBtn, io, () -> SettingsOpsClient.fetchRuntimeStatus(appCtx), onRes);
        else submit(io, () -> { SettingsOpsClient.RuntimeStatusResult r = SettingsOpsClient.fetchRuntimeStatus(appCtx); if (!destroyed) mainHandler.post(() -> { if (!destroyed) onRes.accept(r); }); });
    }
    private void renderRuntimeStatus() {
        statusKvBox.removeAllViews();
        if (runtimeStatus == null) { statusKvBox.setVisibility(GONE); statusErrTv.setVisibility(VISIBLE); statusErrTv.setText(statusErr.isEmpty() ? NativeTheme.t("读取中…") : NativeTheme.f("无法连接网关：{0}", statusErr)); styleTv(statusErrTv, theme, 12.5f, false, statusErr.isEmpty() ? theme.fgMuted : theme.errColor); return; }
        statusErrTv.setVisibility(statusErr.isEmpty() ? GONE : VISIBLE); if (!statusErr.isEmpty()) { statusErrTv.setText(NativeTheme.f("无法连接网关：{0}", statusErr)); styleTv(statusErrTv, theme, 12.5f, false, theme.errColor); }
        statusKvBox.setVisibility(VISIBLE); String lang = NativeHostBridge.lang(); boolean en = (lang != null && !lang.isEmpty()) ? !lang.startsWith("zh") : !"zh".equalsIgnoreCase(appLocale().getLanguage());
        List<SettingsOpsModels.RuntimeRow> rows = runtimeStatus.rows(en); Context ctx = getContext();
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) statusKvBox.addView(GeneralDialogsHelper.div(ctx, theme));
            SettingsOpsModels.RuntimeRow r = rows.get(i); LinearLayout row = hRow(ctx); row.setGravity(Gravity.TOP); row.setPadding(0, theme.dp(6), 0, theme.dp(6));
            TextView kTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted); kTv.setText(tMap(RT_KEY, r.key(), r.key())); kTv.setMinWidth(theme.dp(74));
            TextView vTv = makeTv(ctx, theme, 12.5f, false, theme.fg); if ("gateway".equals(r.key()) || "upstream".equals(r.key()) || "workspace".equals(r.key())) vTv.setTypeface(theme.monoTypeface);
            vTv.setText(runtimeRowValue(r.key(), r.value()));
            row.addView(kTv, lp(WC, WC, 0, 0, theme.dp(10), 0)); row.addView(vTv, new LinearLayout.LayoutParams(0, WC, 1f)); statusKvBox.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
    }
    private void onRunCliDoctor() {
        if (!runGuarded(B_DOC, doctorBtn, actionIo, () -> SettingsOpsClient.runCliDoctor(appCtx), res -> {
            doctorOutput = !res.ok() ? NativeTheme.f("失败：{0}", res.error().isEmpty() ? "?" : res.error()) : (res.combinedOutput().isEmpty() ? NativeTheme.t("(无输出)") : res.combinedOutput()); renderDoctorPanel();
        })) return;
        doctorVisible = true; doctorExpanded = true; doctorOutput = NativeTheme.t("正在运行 Antigravity 诊断…"); renderDoctorPanel();
    }
    private void renderDoctorPanel() {
        doctorPanel.setVisibility(doctorVisible ? VISIBLE : GONE); if (!doctorVisible) return;
        doctorToggleBtn.setText(NativeTheme.t(doctorExpanded ? "收起" : "展开")); doctorCopyBtn.setText(NativeTheme.t("复制"));
        doctorCopyBtn.setEnabled(!busy[B_DOC] && !doctorOutput.isEmpty()); doctorScrollWrap.setVisibility(doctorExpanded ? VISIBLE : GONE); doctorOutTv.setText(doctorOutput);
    }

    // ── 弹窗、轮询、映射与通用视图工具 ────────────────────────────────────
    private void showConfirmDialog(String title, String bodyText, String okLabel, String okVariant, Runnable onConfirm) {
        showTrackedDialog(title, dlg -> { Context ctx = getContext(); addText(dlg.body(), bodyText, 13.5f, false, theme.fgSub, false, 0, 14); dlg.body().addView(btnBar(ctx, theme.dp(2), theme.dp(8), makeBtn(ctx, NativeTheme.t("取消"), "ghost", false, dlg::dismiss), makeBtn(ctx, okLabel, okVariant, false, () -> { dlg.dismiss(); if (onConfirm != null) onConfirm.run(); }))); });
    }
    private void showTrackedDialog(String title, Consumer<FormControlsKit.GoldenDialog> buildBody) {
        if (destroyed) return;
        dismissActiveDialog(); FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(getContext(), theme, title); activeDialog = dlg; buildBody.accept(dlg);
        dlg.setOnDismiss(() -> { if (activeDialog == dlg) activeDialog = null; });
        try { dlg.show(); } catch (RuntimeException ignored) { /* 窗口无效或销毁阶段忽略展示异常 */ if (activeDialog == dlg) activeDialog = null; }
    }
    private void dismissActiveDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) { try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口分离阶段忽略 */ } } }
    private void stopAllPolling() { envPollGen.incrementAndGet(); fixPollGen.incrementAndGet(); mainHandler.removeCallbacks(envPollTask); mainHandler.removeCallbacks(fixPollTask); mainHandler.removeCallbacks(fixRefreshTask); }
    private <T> void runPolled(AtomicInteger gen, Runnable task, int visit, Supplier<T> work, BiConsumer<T, Integer> onLive) {
        int myGen = gen.incrementAndGet(); mainHandler.removeCallbacks(task); submit(io, () -> { T r = work.get(); if (!destroyed && gen.get() == myGen) mainHandler.post(() -> { if (!destroyed && gen.get() == myGen && isPollLive(visit)) onLive.accept(r, myGen); }); });
    }
    private <T> boolean runGuarded(int slot, TextView btn, ExecutorService exec, Supplier<T> work, Consumer<T> onDone) {
        if (destroyed || busy[slot]) return false;
        busy[slot] = true; if (btn != null) btn.setEnabled(false);
        if (!submit(exec, () -> { T r = work.get(); mainHandler.post(() -> { if (destroyed) return; busy[slot] = false; if (btn != null) btn.setEnabled(true); onDone.accept(r); }); })) { busy[slot] = false; if (btn != null) btn.setEnabled(true); return false; }
        return true;
    }
    private void rebuildActionRows(boolean isApp) { actionsIsApp = isApp; actionsCard.clearRows(); if (isApp) { actionsCard.addRow(shareLogsRow); actionsCard.addRow(issueRow); } actionsCard.addRow(factoryResetRow); }
    private boolean isPollLive(int visit) { return !destroyed && visible && !paused && windowVisible && host.isCatVisible(CAT_ID, visit); }
    private void toastIfVisible(int visit, String msg) { if (!destroyed && host.isCatVisible(CAT_ID, visit) && msg != null && !msg.isEmpty()) host.toast(msg); }
    private boolean submit(ExecutorService ex, Runnable task) { if (destroyed) return false; try { ex.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 销毁阶段忽略异步任务 */ return false; } }
    private static ExecutorService daemonPool(String name, int n) { return Executors.newFixedThreadPool(n, r -> { Thread th = new Thread(r, name); th.setDaemon(true); return th; }); }
    private static Locale appLocale() { String code = NativeHostBridge.lang(); Locale loc = (code == null || code.isEmpty()) ? null : Locale.forLanguageTag(code); return (loc == null || loc.getLanguage().isEmpty()) ? Locale.getDefault() : loc; }
    private static String formatTime(long ms) { return ms > 0L ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, appLocale()).format(new Date(ms)) : "—"; }
    private static String tMap(Map<String, String> map, String key, String fallback) { String zh = map.get(key == null ? "" : key); return zh != null ? NativeTheme.t(zh) : (fallback == null ? "" : fallback); }
    private static String runtimeRowValue(String key, String raw) {
        String v = raw == null ? "" : raw;
        return switch (key == null ? "" : key) {
            case "runtime" -> NativeTheme.t("ready".equals(v) ? "就绪" : "缺失"); case "credentials" -> NativeTheme.t(CRED_KEY.getOrDefault(v, "官方登录态"));
            case "model" -> v.isEmpty() ? NativeTheme.t("(由 Antigravity 决定)") : v;
            case "generation" -> { int c = v.indexOf(':'); String b = NativeTheme.t(v.startsWith("busy") ? "进行中" : "空闲"); yield c > 0 ? (b + NativeTheme.f(" · 排队 {0} 条", v.substring(c + 1))) : b; }
            default -> v.isEmpty() ? "—" : v;
        };
    }
    private PageShellKit.CardList makeCard(Context ctx) { PageShellKit.CardList c = new PageShellKit.CardList(ctx, theme); c.setContentPaddingDp(14, 2); return c; }
    private FormControlsKit.SettingBlock makeBlock(Context ctx, boolean clamp) { FormControlsKit.SettingBlock b = new FormControlsKit.SettingBlock(ctx, theme, "", ""); if (clamp) b.headerRow().setClampDescription(true); return b; }
    private FormControlsKit.SettingRow makeRow(Context ctx, View ctrl, boolean compact) { FormControlsKit.SettingRow r = new FormControlsKit.SettingRow(ctx, theme, "", "", ctrl); r.setCompactControl(compact); r.setClampDescription(true); return r; }
    private void mountCard(LinearLayout root, PageShellKit.CardList card, FormControlsKit.SettingBlock block, int mbDp) { card.addRow(block); root.addView(card, lp(MP, WC, 0, 0, 0, theme.dp(mbDp))); }
    private void addBody(FormControlsKit.SettingBlock b, View v, int w, int topDp, int botDp) { v.setLayoutParams(lp(w, WC, 0, theme.dp(topDp), 0, theme.dp(botDp))); b.addBodyView(v); }
    private void addTitleRow(LinearLayout card, String title, boolean bold, View trailing) {
        LinearLayout top = hRow(getContext()); TextView mTv = makeTv(getContext(), theme, 13f, bold, theme.fg); mTv.setText(title); top.addView(mTv, new LinearLayout.LayoutParams(0, WC, 1f));
        if (trailing != null) top.addView(trailing, lp(WC, WC, theme.dp(8), 0, 0, 0)); card.addView(top, new LinearLayout.LayoutParams(MP, WC));
    }
    private static void setCopy(FormControlsKit.SettingRow r, String tKey, String dKey) { r.setTitle(NativeTheme.t(tKey)); r.setDescription(NativeTheme.t(dKey)); }
    private TextView makeBtn(Context ctx, String label, String var, boolean sm, Runnable cb) { return PageShellKit.StyledButton.makeButton(ctx, theme, label, var, sm, cb); }
    private TextView makeHiddenTv(Context ctx, float sp, boolean bold, int col) { TextView tv = makeTv(ctx, theme, sp, bold, col); tv.setVisibility(GONE); return tv; }
    private TextView addText(LinearLayout box, String text, float sp, boolean bold, int col, boolean mono, int topDp, int botDp) {
        TextView tv = makeTv(getContext(), theme, sp, bold, col); if (mono) tv.setTypeface(theme.monoTypeface); tv.setLineSpacing(theme.dpF(2f), 1f); tv.setText(text); box.addView(tv, lp(MP, WC, 0, theme.dp(topDp), 0, theme.dp(botDp))); return tv;
    }
    private static void styleBtns(NativeTheme t, String var, TextView... btns) { for (TextView b : btns) PageShellKit.StyledButton.styleButton(b, t, var, true); }
    private LinearLayout makeItemBox(Context ctx, boolean bad) {
        LinearLayout box = vBox(ctx); GradientDrawable bg = new GradientDrawable(); SkinRules r = theme.tokens.rules; bg.setColor(bad ? r.errBgColor(theme.tokens, theme.dark) : theme.tokens.bg2); bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(10f)));
        bg.setStroke(theme.borderPx(r.isHardEdge() ? 1.5f : 1f), bad ? (r.isHardEdge() ? theme.errColor : r.errLineColor(theme.tokens, theme.dark)) : r.strokeColor(theme.border, theme.tokens)); box.setBackground(bg); box.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8)); return box;
    }
    private static void styleCodeBox(LinearLayout box, GradientDrawable bg, NativeTheme t, boolean codeTone) {
        SkinRules r = t.tokens.rules; bg.setColor(codeTone ? t.codeBg : t.tokens.bg2); bg.setCornerRadius(t.dpF(r.codeBlockCornerDp())); bg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.strokeColor(codeTone ? t.codeBorder : t.border, t.tokens)); box.setPadding(t.dp(10), t.dp(8), t.dp(10), t.dp(8));
    }
    private static LinearLayout vBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private static LinearLayout hRow(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private static View btnBar(Context ctx, int topPx, int gapPx, View... btns) { GeneralDialogsHelper.WrapRow bar = new GeneralDialogsHelper.WrapRow(ctx, gapPx, gapPx); bar.setClipChildren(false); bar.setClipToPadding(false); bar.setLayoutParams(lp(MP, WC, 0, topPx, 0, 0)); for (View b : btns) bar.addView(b, new ViewGroup.LayoutParams(WC, WC)); return bar; }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) { return GeneralDialogsHelper.llp(w, h, ms, mt, me, mb); }
    private static final class MaxHeightScrollView extends ScrollView {
        private int maxHeightPx; MaxHeightScrollView(Context ctx, int maxH) { super(ctx); maxHeightPx = Math.max(1, maxH); setOverScrollMode(OVER_SCROLL_NEVER); }
        void setMaxHeightPx(int maxH) { maxHeightPx = Math.max(1, maxH); requestLayout(); }
        @Override protected void onMeasure(int ws, int hs) { super.onMeasure(ws, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)); }
        @Override public boolean onTouchEvent(MotionEvent ev) { if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1)) && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true); return super.onTouchEvent(ev); }
    }
}
