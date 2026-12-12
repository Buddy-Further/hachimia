package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsOpsModels;
import ha.chi.mia.ui.net.ParallelNet;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.net.SettingsOpsClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 原生设置「更新」分类页（catId = "update"）：应用/工具包/CLI 更新、校验修复、CLI 版本选单、通道与安装包方案、自动更新与网络开关。 */
public final class UpdateSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long POLL_MS = 1500L, ERR_RETRY_MS = 2000L, FOLLOW_MS = 15_000L, STALE_MS = 600_000L;
    private static final Map<String, String> STATE_KEYS = Map.of(
        "uptodate", "已是最新", "available", "有新版本", "downloading", "下载中", "ready", "已下载，待安装", "installing", "安装中",
        "error", "出错", "unknown", "未检查", "verifying", "校验中", "damaged", "已损坏", "missing", "未安装");

    private final Context appCtx;
    private final SettingsHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService statusIo = daemonIo("hachimia-set-upd-poll"), actionIo = daemonIo("hachimia-set-upd-act");
    private final ScrollView scrollView;
    private final PageShellKit.CardList versionsCard, prefsCard;
    private final PageShellKit.BannerView errorBanner;
    private final LinearLayout itemsBox;
    private final TextView headingView, versionsTitleView, lastCheckView, checkBtn, verifyBtn, repairBtn, logBtn, verifySamplesView;
    private final FormControlsKit.SettingRow channelRow, flavorRow, autoRow, noticesRow, ghProxyRow;
    private final FormControlsKit.SettingRow[] prefRows;
    private final View[] prefDividers;
    private final FormControlsKit.SegmentedBar channelSeg, flavorSeg;
    private final FormControlsKit.ToggleSwitch autoSwitch, noticesSwitch, ghProxySwitch;
    private final AtomicInteger loadSeq = new AtomicInteger(0), pollGen = new AtomicInteger(0), prefGen = new AtomicInteger(0), pendingPrefs = new AtomicInteger(0), leaveGen = new AtomicInteger(0);
    private NativeTheme theme;
    private SettingsOpsModels.UpdateStatus status, renderedStatus;
    private boolean hasLoadedStatus, wasBusy, checkingAction, verifyRepairBusy, noticesVal = true, windowVisible = true;
    private volatile boolean destroyed;
    private int activeVisit; private long followUntilMs; private Runnable pendingPoll;
    private FormControlsKit.GoldenDialog activeDialog; private CliVersionsDialog cliDialog;

    public UpdateSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER);
        scrollView.setFillViewport(true); scrollView.setClipChildren(false); scrollView.setClipToPadding(false);
        LinearLayout wrap = new LinearLayout(ctx); wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false); wrap.setClipToPadding(false); wrap.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(28));
        headingView = CliVersionsDialog.makeTv(ctx, theme, 17f, true, theme.fg);
        wrap.addView(headingView, CliVersionsDialog.lp(MP, WC, 0, 0, 0, theme.dp(10)));

        versionsCard = new PageShellKit.CardList(ctx, theme); versionsCard.setContentPaddingDp(14, 2);
        LinearLayout verBox = new LinearLayout(ctx); verBox.setOrientation(LinearLayout.VERTICAL); verBox.setPadding(0, theme.dp(12), 0, theme.dp(12));
        versionsTitleView = CliVersionsDialog.makeTv(ctx, theme, 14.5f, true, theme.fg); verBox.addView(versionsTitleView, new LinearLayout.LayoutParams(MP, WC));
        lastCheckView = CliVersionsDialog.makeTv(ctx, theme, 12f, false, theme.fgMuted); verBox.addView(lastCheckView, CliVersionsDialog.lp(MP, WC, 0, theme.dp(3), 0, 0));
        checkBtn = smBtn(ctx, "primary", this::onCheckUpdates); verifyBtn = smBtn(ctx, "ghost", () -> onVerifyOrRepair(true));
        repairBtn = smBtn(ctx, "ghost", () -> onVerifyOrRepair(false)); logBtn = smBtn(ctx, "ghost", () -> host.openPage("changelog", ""));
        CliVersionsDialog.FlowWrapBar topActs = new CliVersionsDialog.FlowWrapBar(ctx, theme.dp(8), theme.dp(8)); topActs.setPadding(0, theme.dp(10), 0, 0);
        for (View b : new View[] { checkBtn, verifyBtn, repairBtn, logBtn }) topActs.addView(b, new ViewGroup.LayoutParams(WC, WC));
        verBox.addView(topActs, new LinearLayout.LayoutParams(MP, WC));
        errorBanner = new PageShellKit.BannerView(ctx, theme, "err", ""); errorBanner.setVisibility(GONE);
        verBox.addView(errorBanner, CliVersionsDialog.lp(MP, WC, 0, theme.dp(10), 0, 0));
        itemsBox = new LinearLayout(ctx); itemsBox.setOrientation(LinearLayout.VERTICAL);
        verBox.addView(itemsBox, CliVersionsDialog.lp(MP, WC, 0, theme.dp(6), 0, 0));
        verifySamplesView = CliVersionsDialog.makeTv(ctx, theme, 11.5f, false, theme.fgMuted);
        verifySamplesView.setTypeface(theme.monoTypeface); verifySamplesView.setLineSpacing(theme.dpF(2f), 1f); verifySamplesView.setVisibility(GONE);
        verBox.addView(verifySamplesView, CliVersionsDialog.lp(MP, WC, 0, theme.dp(8), 0, 0));
        versionsCard.addRow(verBox); wrap.addView(versionsCard, CliVersionsDialog.lp(MP, WC, 0, 0, 0, theme.dp(12)));

        prefsCard = new PageShellKit.CardList(ctx, theme); prefsCard.setContentPaddingDp(14, 2);
        LinearLayout prefsBox = new LinearLayout(ctx); prefsBox.setOrientation(LinearLayout.VERTICAL);
        channelSeg = makeSeg(ctx, this::onChannelSelected); channelRow = makePrefRow(ctx, channelSeg, false);
        flavorSeg = makeSeg(ctx, this::onFlavorSelected); flavorRow = makePrefRow(ctx, flavorSeg, true); flavorRow.setVisibility(GONE);
        autoSwitch = makeToggle(ctx, this::onAutoToggle); autoRow = makePrefRow(ctx, autoSwitch, true);
        noticesSwitch = makeToggle(ctx, this::onNoticesToggle); noticesRow = makePrefRow(ctx, noticesSwitch, true);
        ghProxySwitch = makeToggle(ctx, this::onGhProxyToggle); ghProxyRow = makePrefRow(ctx, ghProxySwitch, true);
        prefRows = new FormControlsKit.SettingRow[] { channelRow, flavorRow, autoRow, noticesRow, ghProxyRow };
        prefDividers = new View[prefRows.length - 1];
        for (int i = 0; i < prefRows.length; i++) {
            if (i > 0) { View d = new View(ctx); d.setBackgroundColor(theme.divider); prefsBox.addView(d, new LinearLayout.LayoutParams(MP, theme.borderPx(1f))); prefDividers[i - 1] = d; }
            prefsBox.addView(prefRows[i], new LinearLayout.LayoutParams(MP, WC));
        }
        prefsCard.addRow(prefsBox); wrap.addView(prefsCard, new LinearLayout.LayoutParams(MP, WC));
        scrollView.addView(wrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        refreshTexts(); syncPrefsDividers(); applyTheme(theme);
    }

    @Override public String catId() { return "update"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) { if (!destroyed) { activeVisit = visitToken; windowVisible = true; scrollView.scrollTo(0, 0); loadAll(visitToken, true); } }
    @Override public void onLeave() { leaveGen.incrementAndGet(); windowVisible = false; cancelPolling(); dismissDialogs(); }
    @Override public void onPause() { windowVisible = false; cancelPolling(); }
    @Override public void onResume(int visitToken) { if (!destroyed) { activeVisit = visitToken; windowVisible = true; loadAll(visitToken, false); } }
    @Override public boolean onBackPressed() {
        if (cliDialog != null && cliDialog.onBackPressed()) return true;
        if (activeDialog != null && activeDialog.isShowing()) { dismissActiveDialog(); return true; }
        return false;
    }
    @Override public void onLanguageChanged() { refreshTexts(); renderedStatus = null; if (status != null) paintStatus(status, true); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); windowVisible = getWindowVisibility() == VISIBLE; }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); windowVisible = (visibility == VISIBLE); if (!windowVisible) cancelPolling(); }
    @Override protected void onDetachedFromWindow() { windowVisible = false; cancelPolling(); super.onDetachedFromWindow(); }
    @Override public void destroy() { destroyed = true; leaveGen.incrementAndGet(); windowVisible = false; cancelPolling(); dismissDialogs(); mainHandler.removeCallbacksAndMessages(null); statusIo.shutdownNow(); actionIo.shutdownNow(); }

    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next;
        CliVersionsDialog.styleTv(headingView, next, 17f, true, next.fg); CliVersionsDialog.styleTv(versionsTitleView, next, 14.5f, true, next.fg);
        CliVersionsDialog.styleTv(lastCheckView, next, 12f, false, status != null && !status.error().isEmpty() ? next.errColor : next.fgMuted);
        versionsCard.applyTheme(next); prefsCard.applyTheme(next); errorBanner.applyTheme(next);
        PageShellKit.StyledButton.styleButton(checkBtn, next, "primary", true); PageShellKit.StyledButton.styleButton(verifyBtn, next, "ghost", true);
        PageShellKit.StyledButton.styleButton(repairBtn, next, "ghost", true); PageShellKit.StyledButton.styleButton(logBtn, next, "ghost", true);
        CliVersionsDialog.styleTv(verifySamplesView, next, 11.5f, false, next.fgMuted); verifySamplesView.setTypeface(next.monoTypeface);
        for (FormControlsKit.SettingRow r : prefRows) r.applyTheme(next);
        for (View d : prefDividers) { d.setBackgroundColor(next.divider); ViewGroup.LayoutParams p = d.getLayoutParams(); if (p != null) p.height = next.borderPx(1f); }
        channelSeg.applyTheme(next); flavorSeg.applyTheme(next); autoSwitch.applyTheme(next); noticesSwitch.applyTheme(next); ghProxySwitch.applyTheme(next);
        renderedStatus = null; if (status != null) paintStatus(status, true);
    }

    private void refreshTexts() {
        headingView.setText(NativeTheme.t("更新")); versionsTitleView.setText(NativeTheme.t("版本"));
        checkBtn.setText(NativeTheme.t("检查更新")); verifyBtn.setText(NativeTheme.t("完整校验"));
        repairBtn.setText(NativeTheme.t("修复开发工具包")); logBtn.setText(NativeTheme.t("更新日志"));
        errorBanner.setAction(NativeTheme.t("重试"), () -> loadAll(activeVisit, false));
        channelRow.setTitle(NativeTheme.t("Antigravity CLI 通道")); refreshChannelOptions();
        flavorRow.setTitle(NativeTheme.t("安装包方案"));
        flavorSeg.setOptions(new String[] { "auto", "28", "36" }, new String[] { NativeTheme.t("自动"), "targetSdk 28", "targetSdk 36" });
        syncFlavor28State();
        autoRow.setTitle(NativeTheme.t("自动更新")); autoRow.setDescription(NativeTheme.t("Antigravity CLI 静默更新；新版应用下载后提示安装（有 Shizuku 时空闲自动装）；工具包仅在 Wi‑Fi 预下载，下次启动安装。"));
        noticesRow.setTitle(NativeTheme.t("接收维护公告")); noticesRow.setDescription(NativeTheme.t("每 3 小时拉取签名维护提示（纯静态请求，不含本机信息）；关闭后不再请求。"));
        ghProxyRow.setTitle(NativeTheme.t("GitHub 第三方代理兜底（gh-proxy.com）")); ghProxyRow.setDescription(NativeTheme.t("默认关闭：仅当官方源与镜像均不可达时经第三方代理下载（代理可见公网 IP；安装包仍强制校验哈希与签名）。"));
        if (!hasLoadedStatus) lastCheckView.setText(NativeTheme.t("检查中…"));
    }

    private void loadAll(int visit, boolean allowAutoCheck) {
        if (destroyed || !windowVisible || !host.isCatVisible("update", visit)) return;
        int mySeq = loadSeq.incrementAndGet(), myPrefGen = prefGen.get();
        submit(statusIo, () -> {
            var pair = ParallelNet.pair(
                () -> SettingsOpsClient.fetchUpdateStatus(appCtx), () -> new SettingsOpsClient.UpdateStatusResult(false, false, null, "?"),
                () -> SettingsCoreClient.fetchSettings(appCtx), () -> new SettingsCoreClient.SettingsResult(false, null, "?"));
            SettingsOpsClient.UpdateStatusResult ur = pair.first();
            SettingsCoreClient.SettingsResult sr = pair.second();
            if (destroyed) return;
            mainHandler.post(() -> {
                if (destroyed || !windowVisible || mySeq != loadSeq.get() || !host.isCatVisible("update", visit)) return;
                boolean canApply = pendingPrefs.get() == 0 && myPrefGen == prefGen.get(); Boolean sProxy = null;
                if (sr.ok() && sr.settings() != null && canApply) { noticesVal = sr.settings().remoteNotices(); sProxy = sr.settings().ghProxy(); noticesSwitch.setChecked(noticesVal, false); ghProxySwitch.setChecked(sProxy, false); }
                SettingsOpsModels.UpdateStatus raw = ur.status();
                if (!ur.ok() && raw != null && !raw.supported()) {
                    status = raw.withPrefs(noticesVal, sProxy); hasLoadedStatus = true; wasBusy = false; cancelPolling();
                    versionsCard.setVisibility(GONE); channelRow.setVisibility(GONE); flavorRow.setVisibility(GONE); autoRow.setVisibility(GONE); syncPrefsDividers(); return;
                }
                if (!ur.ok() || raw == null || !raw.ok()) {
                    String err = (ur.error() == null || ur.error().isEmpty()) ? "?" : ur.error();
                    versionsCard.setVisibility(VISIBLE); errorBanner.setBanner("err", NativeTheme.f("取不到更新状态：{0}", err));
                    errorBanner.setVisibility(VISIBLE); lastCheckView.setText("✗ " + err); lastCheckView.setTextColor(theme.errColor);
                    if (wasBusy || inFollowWindow()) schedulePoll(ERR_RETRY_MS, visit); return;
                }
                SettingsOpsModels.UpdateStatus merged = raw.withPrefs(noticesVal, sProxy);
                if (canApply) ghProxySwitch.setChecked(merged.proxy(), false);
                status = merged; hasLoadedStatus = true; errorBanner.setVisibility(GONE);
                int avail = merged.availableCount(); host.updateCategoryBadge("update", avail > 0 ? String.valueOf(avail) : "", avail > 0);
                paintStatus(merged, false); boolean busy = merged.isBusy(); wasBusy = busy;
                if (busy || inFollowWindow()) { if (busy) armFollow(); schedulePoll(POLL_MS, visit); }
                else { cancelPolling(); if (allowAutoCheck && (!merged.checkedOnce() || (System.currentTimeMillis() - merged.lastCheck()) >= STALE_MS)) { armFollow(); runAction(() -> SettingsOpsClient.checkUpdates(appCtx), r -> { if (windowVisible && host.isCatVisible("update", visit)) schedulePoll(400L, visit); }); } }
            });
        });
    }

    private void paintStatus(SettingsOpsModels.UpdateStatus st, boolean force) {
        versionsCard.setVisibility(VISIBLE);
        boolean hasDk = st.devkitItem() != null, dkBusy = hasDk && st.devkitItem().isBusy();
        verifyBtn.setVisibility(hasDk ? VISIBLE : GONE); repairBtn.setVisibility(hasDk ? VISIBLE : GONE);
        setBtnEnabled(verifyBtn, !verifyRepairBusy && !dkBusy); setBtnEnabled(repairBtn, !verifyRepairBusy && !dkBusy); setBtnEnabled(checkBtn, !checkingAction && !st.checking());
        if (st.checking()) { lastCheckView.setText(NativeTheme.t("检查中…")); lastCheckView.setTextColor(theme.fgMuted); }
        else if (!st.error().isEmpty()) { lastCheckView.setText("✗ " + st.error()); lastCheckView.setTextColor(theme.errColor); }
        else if (st.lastCheck() > 0L) { lastCheckView.setText(NativeTheme.f("上次检查：{0}", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, appLocale()).format(new Date(st.lastCheck())))); lastCheckView.setTextColor(theme.fgMuted); }
        else { lastCheckView.setText(NativeTheme.t("还没检查过")); lastCheckView.setTextColor(theme.fgMuted); }

        channelRow.setVisibility(VISIBLE); refreshChannelOptions(); channelSeg.setSelected("pinned".equals(st.channel()) ? "pinned" : st.channel());
        flavorRow.setVisibility(st.hasFlavor() ? VISIBLE : GONE);
        if (st.hasFlavor()) {
            flavorSeg.setSelected(st.flavorPref()); flavorRow.setClampDescription(!st.isOnly36());
            StringBuilder desc = new StringBuilder(NativeTheme.f("现在装的是 targetSdk {0}", st.flavor()));
            if (!st.wantFlavor().isEmpty() && !st.wantFlavor().equals(st.flavor())) desc.append(" · ").append(NativeTheme.f("下次更新换成 targetSdk {0}", st.wantFlavor()));
            if (st.isOnly36()) desc.append(" · ").append(NativeTheme.t("系统已不让装 targetSdk 28，只能用 36"));
            desc.append('\n').append(NativeTheme.t("默认 targetSdk 28 兼容性最佳；新机型拒装时自动切换 targetSdk 36，覆盖安装不丢数据。"));
            flavorRow.setDescription(desc.toString()); syncFlavor28State();
        }
        autoRow.setVisibility(VISIBLE); if (pendingPrefs.get() == 0) autoSwitch.setChecked(st.auto(), false);
        syncPrefsDividers();
        if (force || !st.equals(renderedStatus)) { renderedStatus = st; renderItems(st); }
    }

    private void renderItems(SettingsOpsModels.UpdateStatus st) {
        itemsBox.removeAllViews(); List<SettingsOpsModels.UpdateItem> items = st.items();
        for (int i = 0; i < items.size(); i++) {
            View div = new View(getContext()); div.setBackgroundColor(theme.divider);
            itemsBox.addView(div, CliVersionsDialog.lp(MP, theme.borderPx(1f), 0, theme.dp(i == 0 ? 6 : 2), 0, 0));
            itemsBox.addView(buildItemRow(st, items.get(i)), new LinearLayout.LayoutParams(MP, WC));
        }
        SettingsOpsModels.UpdateVerify v = st.verify();
        if (v != null && v.hasProblems() && !v.samples().isEmpty()) {
            verifySamplesView.setText(String.join("\n", v.samples()) + (v.missing() + v.changed() > v.samples().size() ? "\n…" : "")); verifySamplesView.setVisibility(VISIBLE);
        } else verifySamplesView.setVisibility(GONE);
    }

    private View buildItemRow(SettingsOpsModels.UpdateStatus st, SettingsOpsModels.UpdateItem it) {
        Context c = getContext();
        LinearLayout box = new LinearLayout(c), head = new LinearLayout(c), left = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL); box.setPadding(0, theme.dp(10), 0, theme.dp(10));
        head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL); left.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = CliVersionsDialog.makeTv(c, theme, 14.5f, true, theme.fg); nameTv.setText(it.name()); left.addView(nameTv, new LinearLayout.LayoutParams(MP, WC));
        String ver = (it.current().isEmpty() ? "?" : it.current()) + (!it.latest().isEmpty() && !it.latest().equals(it.current()) && !"uptodate".equals(it.state()) ? " → " + it.latest() : "");
        TextView verTv = CliVersionsDialog.makeTv(c, theme, 12f, false, theme.fgMuted); verTv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); verTv.setText(ver);
        left.addView(verTv, CliVersionsDialog.lp(MP, WC, 0, theme.dp(2), 0, 0)); head.addView(left, new LinearLayout.LayoutParams(0, WC, 1f));
        head.addView(new PageShellKit.StatusPill(c, theme, statePillKind(it.state()), stateLabel(it.state()), it.isBusy()), CliVersionsDialog.lp(WC, WC, theme.dp(8), 0, 0, 0));
        box.addView(head, new LinearLayout.LayoutParams(MP, WC));
        if (it.isBusy()) { ProgressStripView bar = new ProgressStripView(c); bar.configure(theme, it.progressPct()); box.addView(bar, CliVersionsDialog.lp(MP, theme.dp(5), 0, theme.dp(7), 0, 0)); }
        String detail = buildStageDetail(it);
        if (!detail.isEmpty()) {
            TextView dTv = CliVersionsDialog.makeTv(c, theme, 12f, false, ("error".equals(it.state()) || "damaged".equals(it.state()) || "missing".equals(it.state())) ? theme.errColor : theme.fgMuted);
            dTv.setLineSpacing(theme.dpF(2f), 1f); dTv.setText(detail); box.addView(dTv, CliVersionsDialog.lp(MP, WC, 0, theme.dp(4), 0, 0));
        }
        CliVersionsDialog.FlowWrapBar acts = new CliVersionsDialog.FlowWrapBar(c, theme.dp(8), theme.dp(6));
        boolean isDk = "devkit".equals(it.id()), isCli = it.isCli(), busy = it.isBusy(), allowHostOps = !NativeHostBridge.bridgeOnly(); String pLbl = primaryActionLabel(it);
        if (!pLbl.isEmpty()) { String insVer = isCli ? st.resolvedCliInstallVersion() : ""; final TextView[] ref = new TextView[1]; ref[0] = addActBtn(acts, c, pLbl, "primary", () -> onPrimaryItemAction(it, insVer, ref[0])); }
        if (isDk && !it.current().isEmpty() && ("uptodate".equals(it.state()) || "unknown".equals(it.state()) || "error".equals(it.state()) || "damaged".equals(it.state()))) addActBtn(acts, c, NativeTheme.t("校验"), "ghost", () -> onVerifyOrRepair(true));
        if (isDk && !busy && allowHostOps) addActBtn(acts, c, NativeTheme.t("本地文件…"), "ghost", this::onPickLocalDevkit);
        if (isCli && !busy) addActBtn(acts, c, NativeTheme.t("版本…"), "ghost", this::openCliVersions);
        if ((isDk || isCli) && !it.current().isEmpty() && !busy && allowHostOps) addActBtn(acts, c, NativeTheme.t("卸载"), "danger", () -> onUninstallItem(it.id()));
        if (acts.getChildCount() > 0) { acts.setPadding(0, theme.dp(8), 0, 0); box.addView(acts, new LinearLayout.LayoutParams(MP, WC)); }
        return box;
    }

    private void onCheckUpdates() {
        if (checkingAction) return;
        checkingAction = true; setBtnEnabled(checkBtn, false); int myLeave = leaveGen.get();
        if (!runAction(() -> SettingsOpsClient.checkUpdates(appCtx), r -> { checkingAction = false; setBtnEnabled(checkBtn, status == null || !status.checking()); if (r.ok()) host.onDataMutated("/api/app/upd_set"); if (myLeave != leaveGen.get()) return; int visit = activeVisit; if (!r.ok()) toastIfVisible(visit, errOr(r.error(), "检查更新失败")); armFollow(); loadAll(visit, false); })) { checkingAction = false; setBtnEnabled(checkBtn, status == null || !status.checking()); }
    }
    private void onVerifyOrRepair(boolean verify) {
        if (verifyRepairBusy || isDkBusy()) return;
        if (!verify) showModal(NativeTheme.t("修复开发工具包"), NativeTheme.t("修复开发工具包？\n\n会重新下载当前这一版你装着的部分（断点续传）并重装，装的时候暂停服务 1–2 分钟。\n你用 pip / npm -g 装进工具包的东西会被保留。"), NativeTheme.t("修复"), false, () -> execVerifyOrRepair(false), null);
        else execVerifyOrRepair(true);
    }
    private void execVerifyOrRepair(boolean verify) {
        verifyRepairBusy = true; setBtnEnabled(verifyBtn, false); setBtnEnabled(repairBtn, false); int myLeave = leaveGen.get();
        if (!runAction(() -> SettingsOpsClient.verifyOrRepairUpdate(appCtx, verify), r -> { verifyRepairBusy = false; boolean en = !isDkBusy(); setBtnEnabled(verifyBtn, en); setBtnEnabled(repairBtn, en); if (r.ok()) host.onDataMutated("/api/app/upd_apply"); if (myLeave != leaveGen.get()) return; int visit = activeVisit; toastIfVisible(visit, opMsg(r)); armFollow(); schedulePoll(500L, visit); })) { verifyRepairBusy = false; boolean en = !isDkBusy(); setBtnEnabled(verifyBtn, en); setBtnEnabled(repairBtn, en); }
    }
    private void onPrimaryItemAction(SettingsOpsModels.UpdateItem it, String insVer, TextView btn) {
        if ("damaged".equals(it.state())) { onVerifyOrRepair(false); return; }
        if ("devkit".equals(it.id())) showModal(NativeTheme.t("开发工具包"), NativeTheme.t("更新开发工具包？\n\n要下多少见这一项旁边标的大小（断点续传），装的时候会暂停服务 1–2 分钟。\n你用 pip / npm -g 装进工具包的东西会被保留。"), NativeTheme.t("确定"), false, () -> execApplyUpdate(it.id(), insVer, btn), null);
        else execApplyUpdate(it.id(), insVer, btn);
    }
    private void execApplyUpdate(String itemId, String version, TextView btn) {
        if (btn != null) setBtnEnabled(btn, false);
        int myLeave = leaveGen.get();
        if (!runAction(() -> SettingsOpsClient.applyUpdate(appCtx, itemId, version), r -> { if (btn != null && btn.isAttachedToWindow()) setBtnEnabled(btn, true); if (r.ok()) host.onDataMutated("/api/app/upd_apply"); if (myLeave != leaveGen.get()) return; int visit = activeVisit; toastIfVisible(visit, opMsg(r)); armFollow(); schedulePoll(500L, visit); })) { if (btn != null && btn.isAttachedToWindow()) setBtnEnabled(btn, true); }
    }
    private void onPickLocalDevkit() {
        if (!NativeHostBridge.bridgeOnly()) showModal(NativeTheme.t("本地文件…"), NativeTheme.t("从本地文件安装开发工具包？\n\n选一个 devkit-ha.chi.mia.tar.gz（或 .tar），可以在 GitHub 发布页或 hachimia.net 下载。装之前会核对它是不是已发布的版本；装的时候暂停服务 1–2 分钟。\n你用 pip / npm -g 装进工具包的东西会被保留。"), NativeTheme.t("确定"), false, host::requestPickDevkit, null);
    }
    private void onUninstallItem(String itemId) {
        if (NativeHostBridge.bridgeOnly()) return;
        showModal(NativeTheme.t("卸载"), NativeTheme.t("devkit".equals(itemId)
            ? "卸载开发工具包？\n\n会删掉整个工具包，连同装在里面的组件、加装的模块、你用 pip / npm -g / pkg 装的东西，然后回到首次安装，重新选下载来源和模块。\n\n会话、工作区、登录和设置都保留。正在跑的终端会被关掉。"
            : "卸载 Antigravity CLI (agy)？\n\n删掉已下载的 agy 程序，之后不会自动装回。要用时在这里点「安装」重新下载。\n\n登录、会话和设置都保留；没装的时候发消息会提示先安装。"),
            NativeTheme.t("卸载"), true, () -> { host.requestUninstall(itemId); armFollow(); schedulePoll(600L, activeVisit); }, null);
    }
    private void openCliVersions() {
        if (destroyed || !CliVersionsDialog.canShowInContext(getContext())) return;
        dismissCliDialog(); SettingsOpsModels.UpdateItem cli = status != null ? status.cliItem() : null;
        CliVersionsDialog dlg = new CliVersionsDialog(getContext(), theme, cli != null ? cli.current() : "", status != null && "pinned".equals(status.channel()) ? status.pin() : "", this::onCliVersionPinned);
        cliDialog = dlg; dlg.setOnDismiss(() -> { if (cliDialog == dlg) cliDialog = null; }); dlg.show();
    }
    private void onCliVersionPinned(String version) {
        if (destroyed || version == null || version.isEmpty()) return;
        SettingsOpsModels.UpdateItem cli = status != null ? status.cliItem() : null; boolean missing = cli != null && "missing".equals(cli.state());
        if (status != null && "pinned".equals(status.channel()) && version.equals(status.pin()) && !missing) { host.toast(NativeTheme.t("已经是这个设置")); return; }
        String cliId = cli != null ? cli.id() : "agy"; int myLeave = leaveGen.get();
        runAction(() -> {
            Map<String, Object> p = new LinkedHashMap<>(); p.put("channel", "pinned"); p.put("version", version);
            SettingsOpsClient.UpdateStatusResult r = SettingsOpsClient.setUpdatePref(appCtx, p);
            return new Object[] { r, (missing && r.ok()) ? SettingsOpsClient.applyUpdate(appCtx, cliId, version) : null };
        }, pair -> {
            SettingsOpsClient.UpdateStatusResult r = (SettingsOpsClient.UpdateStatusResult) pair[0]; SettingsOpsClient.OpResult r2 = (SettingsOpsClient.OpResult) pair[1];
            if (r2 != null) { if (r2.ok()) host.onDataMutated("/api/app/upd_apply"); } else if (r.ok()) host.onDataMutated("/api/app/upd_set");
            if (myLeave != leaveGen.get()) return;
            int visit = activeVisit; toastIfVisible(visit, r2 != null ? opMsg(r2) : (r.ok() ? NativeTheme.f("已固定到 {0}，正在切换", version) : errOr(r.error(), "失败")));
            armFollow(); schedulePoll(500L, visit);
        });
    }
    private void onChannelSelected(String ch) {
        String prev = status != null ? status.channel() : "stable";
        if ("pinned".equals(ch)) { channelSeg.setSelected(prev); openCliVersions(); return; }
        if (ch.equals(prev)) return;
        int myLeave = leaveGen.get();
        runAction(() -> SettingsOpsClient.setUpdatePref(appCtx, Map.of("channel", ch)), r -> {
            if (r.ok()) host.onDataMutated("/api/app/upd_set");
            if (myLeave != leaveGen.get()) return;
            int visit = activeVisit;
            if (!r.ok()) { channelSeg.setSelected(prev); toastIfVisible(visit, errOr(r.error(), "保存失败")); } else toastIfVisible(visit, NativeTheme.f("已改为跟随 {0}", ch));
            armFollow(); loadAll(visit, false);
        });
    }
    private void onFlavorSelected(String val) {
        String prev = status != null ? status.flavorPref() : "auto";
        if ("28".equals(val) && status != null && status.isOnly36()) { flavorSeg.setSelected(prev); host.toast(NativeTheme.t("系统已不让装 targetSdk 28，只能用 36")); return; }
        if (val.equals(prev)) return;
        if (!"auto".equals(val) && status != null && !val.equals(status.flavor())) {
            showModal(NativeTheme.t("安装包方案"), NativeTheme.f("换成 targetSdk {0} 的安装包？\n\n会下载同一版本的另一套安装包（约 14 MB）覆盖安装，对话、设置、工具包都保留。安装时应用会重启一次。", val), NativeTheme.t("确定"), false, () -> commitFlavor(val, prev), () -> flavorSeg.setSelected(prev)); return;
        }
        commitFlavor(val, prev);
    }
    private void commitFlavor(String val, String prev) {
        int myLeave = leaveGen.get();
        runAction(() -> SettingsOpsClient.setUpdatePref(appCtx, Map.of("flavor", val)), r -> {
            if (r.ok()) host.onDataMutated("/api/app/upd_set");
            if (myLeave != leaveGen.get()) return;
            int visit = activeVisit;
            if (!r.ok()) { flavorSeg.setSelected(prev); String err = errOr(r.error(), "保存失败"); if (r.refused() && host.isCatVisible("update", visit)) showModal(NativeTheme.t("安装包方案"), err, null, false, null, null); else toastIfVisible(visit, err); }
            armFollow(); loadAll(visit, false);
        });
    }
    private void onAutoToggle(boolean want) { runPrefToggle(autoSwitch, want, () -> { SettingsOpsClient.UpdateStatusResult r = SettingsOpsClient.setUpdatePref(appCtx, Map.of("auto", want)); return new SettingsOpsClient.OpResult(r.ok(), "", r.error()); }, v -> { host.onDataMutated("/api/app/upd_set"); loadAll(v, false); }, true); }
    private void onNoticesToggle(boolean want) { runPrefToggle(noticesSwitch, want, () -> SettingsOpsClient.setUpdateSettingsPref(appCtx, want, null), v -> { noticesVal = want; host.onDataMutated("/api/settings"); }, false); }
    private void onGhProxyToggle(boolean want) { runPrefToggle(ghProxySwitch, want, () -> SettingsOpsClient.setUpdateSettingsPref(appCtx, null, want), v -> { host.onDataMutated("/api/settings"); host.onDataMutated("/api/app/upd_set"); if (status != null && status.supported()) loadAll(v, false); }, false); }
    private void runPrefToggle(FormControlsKit.ToggleSwitch sw, boolean want, Supplier<SettingsOpsClient.OpResult> work, IntConsumer onOk, boolean reloadOnFail) {
        int visit = activeVisit; prefGen.incrementAndGet(); pendingPrefs.incrementAndGet();
        if (!runAction(work, r -> { pendingPrefs.decrementAndGet(); if (!r.ok()) { sw.setChecked(!want, false); toastIfVisible(visit, errOr(r.error(), "保存失败")); if (reloadOnFail) loadAll(visit, false); } else onOk.accept(visit); })) pendingPrefs.decrementAndGet();
    }

    private boolean isDkBusy() { return status != null && status.devkitItem() != null && status.devkitItem().isBusy(); }
    private <T> boolean runAction(Supplier<T> work, Consumer<T> onUi) { return submit(actionIo, () -> { T res = work.get(); mainHandler.post(() -> { if (!destroyed) onUi.accept(res); }); }); }
    private void armFollow() { followUntilMs = SystemClock.uptimeMillis() + FOLLOW_MS; }
    private boolean inFollowWindow() { return SystemClock.uptimeMillis() < followUntilMs; }
    private void schedulePoll(long delayMs, int visit) {
        if (destroyed || !windowVisible || !host.isCatVisible("update", visit)) return;
        if (pendingPoll != null) mainHandler.removeCallbacks(pendingPoll);
        int myGen = pollGen.get();
        Runnable task = () -> { pendingPoll = null; if (!destroyed && windowVisible && myGen == pollGen.get() && host.isCatVisible("update", visit)) loadAll(visit, false); };
        pendingPoll = task; mainHandler.postDelayed(task, Math.max(200L, delayMs));
    }
    private void cancelPolling() { pollGen.incrementAndGet(); if (pendingPoll != null) { mainHandler.removeCallbacks(pendingPoll); pendingPoll = null; } }
    private void showModal(String title, String body, String okLabel, boolean danger, Runnable onOk, Runnable onCancel) {
        if (destroyed || !CliVersionsDialog.canShowInContext(getContext())) return;
        dismissActiveDialog();
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(getContext(), theme, title, 420);
        activeDialog = dlg; final boolean[] ok = { false };
        TextView tv = CliVersionsDialog.makeTv(getContext(), theme, 14f, false, theme.fgSub); tv.setLineSpacing(theme.dpF(3f), 1f); tv.setText(body);
        dlg.body().addView(tv, new LinearLayout.LayoutParams(MP, WC));
        if (okLabel == null) dlg.addFooterButton(NativeTheme.t("关闭"), "primary", () -> CliVersionsDialog.safeDismiss(dlg));
        else { dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> CliVersionsDialog.safeDismiss(dlg)); dlg.addFooterButton(okLabel, danger ? "danger" : "primary", () -> { ok[0] = true; CliVersionsDialog.safeDismiss(dlg); if (onOk != null) onOk.run(); }); }
        dlg.setOnDismiss(() -> { if (activeDialog == dlg) activeDialog = null; if (!ok[0] && onCancel != null) onCancel.run(); });
        if (!CliVersionsDialog.safeShow(dlg) && activeDialog == dlg) activeDialog = null;
    }
    private void dismissActiveDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; CliVersionsDialog.safeDismiss(d); }
    private void dismissCliDialog() { CliVersionsDialog d = cliDialog; cliDialog = null; if (d != null) d.dismiss(); }
    private void dismissDialogs() { dismissActiveDialog(); dismissCliDialog(); }
    private void refreshChannelOptions() {
        String pinLbl = (status != null && "pinned".equals(status.channel()) && !status.pin().isEmpty()) ? NativeTheme.f("固定 {0}", status.pin()) : NativeTheme.t("固定版本…");
        channelSeg.setOptions(new String[] { "stable", "latest", "pinned" }, new String[] { "stable", "latest", pinLbl });
    }
    private void syncFlavor28State() {
        boolean locked = status != null && status.isOnly36();
        if (flavorSeg.getChildCount() > 0 && flavorSeg.getChildAt(0) instanceof ViewGroup track && track.getChildCount() > 1) { View opt28 = track.getChildAt(1); opt28.setEnabled(!locked); opt28.setAlpha(locked ? 0.38f : 1f); }
    }
    private void syncPrefsDividers() {
        boolean anyPrev = prefRows[0].getVisibility() == VISIBLE;
        for (int i = 1; i < prefRows.length; i++) { boolean cur = prefRows[i].getVisibility() == VISIBLE; prefDividers[i - 1].setVisibility(anyPrev && cur ? VISIBLE : GONE); if (cur) anyPrev = true; }
    }
    private FormControlsKit.SegmentedBar makeSeg(Context ctx, Consumer<String> cb) { FormControlsKit.SegmentedBar s = new FormControlsKit.SegmentedBar(ctx, theme); s.setOnSelect(cb); return s; }
    private FormControlsKit.ToggleSwitch makeToggle(Context ctx, Consumer<Boolean> cb) { FormControlsKit.ToggleSwitch s = new FormControlsKit.ToggleSwitch(ctx, theme); s.setOnCheckedChange(cb); return s; }
    private FormControlsKit.SettingRow makePrefRow(Context ctx, View ctrl, boolean clamp) { FormControlsKit.SettingRow r = new FormControlsKit.SettingRow(ctx, theme, "", "", ctrl); if (clamp) r.setClampDescription(true); return r; }
    private TextView addActBtn(CliVersionsDialog.FlowWrapBar bar, Context ctx, String lbl, String var, Runnable cb) { TextView b = PageShellKit.StyledButton.makeButton(ctx, theme, lbl, var, true, cb); bar.addView(b, new ViewGroup.LayoutParams(WC, WC)); return b; }
    private TextView smBtn(Context ctx, String var, Runnable cb) { return PageShellKit.StyledButton.makeButton(ctx, theme, "", var, true, cb); }
    private void toastIfVisible(int visit, String msg) { if (!destroyed && host.isCatVisible("update", visit) && msg != null && !msg.isEmpty()) host.toast(msg); }
    private boolean submit(ExecutorService ex, Runnable task) { if (destroyed) return false; try { ex.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略异步任务 */ return false; } }
    private static String opMsg(SettingsOpsClient.OpResult r) { return r.ok() ? (r.message().isEmpty() ? NativeTheme.t("开始") : r.message()) : errOr(r.error(), "失败"); }
    private static String errOr(String err, String key) { return (err == null || err.isEmpty()) ? NativeTheme.t(key) : err; }
    private static String primaryActionLabel(SettingsOpsModels.UpdateItem it) {
        return switch (it.state()) { case "missing", "ready" -> NativeTheme.t("安装"); case "available" -> NativeTheme.t(it.isCli() ? "更新" : "下载并安装");
            case "damaged" -> NativeTheme.t("修复"); case "error" -> (!it.latest().isEmpty() || (it.isCli() && it.current().isEmpty())) ? NativeTheme.t("重试") : ""; default -> ""; };
    }
    private static String buildStageDetail(SettingsOpsModels.UpdateItem it) {
        StringBuilder sb = new StringBuilder(); int pct = it.progressPct();
        if ("downloading".equals(it.state()) && it.total() > 0L) sb.append(SettingsOpsModels.formatBytes(it.done())).append(" / ").append(SettingsOpsModels.formatBytes(it.total())).append(" · ").append(pct).append('%');
        else if (("installing".equals(it.state()) || "verifying".equals(it.state())) && pct >= 0) sb.append(pct).append('%');
        if (!it.message().isEmpty()) { if (sb.length() > 0) sb.append(" · "); sb.append(it.message()); }
        return sb.toString();
    }
    private static String stateLabel(String st) { String k = STATE_KEYS.get(st == null ? "" : st); return k != null ? NativeTheme.t(k) : (st == null ? "" : st); }
    private static String statePillKind(String st) { return ("error".equals(st) || "damaged".equals(st) || "missing".equals(st)) ? "err" : ("uptodate".equals(st) ? "ok" : ("unknown".equals(st) ? "neutral" : "warn")); }
    private static void setBtnEnabled(TextView btn, boolean en) { btn.setEnabled(en); btn.setAlpha(en ? 1f : 0.45f); }
    private static ExecutorService daemonIo(String name) { return Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, name); th.setDaemon(true); return th; }); }
    private static Locale appLocale() { String c = NativeHostBridge.lang(); Locale l = (c == null || c.isEmpty()) ? null : Locale.forLanguageTag(c); return (l == null || l.getLanguage().isEmpty()) ? Locale.getDefault() : l; }
    private static final class ProgressStripView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); private int trackColor, fillColor; private float frac, radiusPx;
        ProgressStripView(Context ctx) { super(ctx); paint.setStyle(Paint.Style.FILL); }
        void configure(NativeTheme t, int pct) { trackColor = t.tokens.bg3; fillColor = t.accent; radiusPx = t.dpF(3f); frac = pct >= 0 ? Math.max(0.04f, Math.min(1f, pct / 100f)) : 0.35f; invalidate(); }
        @Override protected void onDraw(Canvas c) { float w = getWidth(), h = getHeight(); if (w <= 0f || h <= 0f) return; paint.setColor(trackColor); c.drawRoundRect(0f, 0f, w, h, radiusPx, radiusPx, paint); paint.setColor(fillColor); c.drawRoundRect(0f, 0f, w * frac, h, radiusPx, radiusPx, paint); }
    }
}
