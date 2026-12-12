package ha.chi.mia.ui.settings;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.model.SettingsDeviceModels.A11yStatus;
import ha.chi.mia.ui.model.SettingsDeviceModels.DeviceToolToggle;
import ha.chi.mia.ui.model.SettingsDeviceModels.DeviceToolsStatus;
import ha.chi.mia.ui.model.SettingsDeviceModels.NotifyStatus;
import ha.chi.mia.ui.net.ParallelNet;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 原生设置「设备与权限」分类页（catId = "device"）：Shizuku 提权、通知、工作岛与 13 项设备工具。 */
public final class DeviceSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final String CAT_ID = "device";
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long GRANT_POLL_WINDOW_MS = 60_000L, GRANT_POLL_STEP_MS = 1_500L, RETRY_POLL_MS = 2_000L;

    private record ToolRow(String name, String labelKey, LinearLayout root, TextView labelTv, FormControlsKit.ToggleSwitch toggle) {}

    private final Context appCtx;
    private final SettingsHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService statusIo = ParallelNet.newBoundedDaemonPool("hachimia-set-dev-io", 3), actionIo = daemonIo("hachimia-set-dev-act");
    private final ScrollView scrollView;
    private final TextView headingView, notifyRetryBtn, notifySysBtn, devRetryBtn, a11yIdleSaveBtn, a11yStateTv, a11yHowTv, a11ySysBtn;
    private final DeviceShizukuCard shizukuCard;
    private final DeviceWorkIslandCard islandCard;
    private final PageShellKit.CardList notifyCard, devCard;
    private final FormControlsKit.SettingBlock notifyBlock, devMasterBlock;
    private final PageShellKit.BannerView notifyErrBanner, notifyWarnBanner, devErrBanner;
    private final LinearLayout notifyErrBox, notifyBodyBox, devErrBox, devBodyBox, devToolsBox;
    private final FormControlsKit.SettingRow notifyDoneRow, notifyAskRow, a11yRow, a11yIdleRow;
    private final FormControlsKit.ToggleSwitch notifyDoneSw, notifyAskSw, devMasterSw;
    private final FormControlsKit.SegmentedBar a11ySeg;
    private final PageShellKit.StatusPill a11yPill;
    private final EditText a11yIdleInput;
    private final GradientDrawable a11yIdleBg = new GradientDrawable();
    private final List<View> dividers = new ArrayList<>();
    private final Map<String, ToolRow> toolRows = new LinkedHashMap<>();
    private final AtomicInteger notifySeq = new AtomicInteger(0), notifyPollGen = new AtomicInteger(0), devSeq = new AtomicInteger(0), devSetSeq = new AtomicInteger(0), devPollGen = new AtomicInteger(0);
    private NativeTheme theme;
    private NotifyStatus notifyStatus;
    private DeviceToolsStatus lastDev;
    private boolean notifyDoneBusy, notifyAskBusy, a11yIdleFocused, paneAttached, windowVisible = true, grantWasOn;
    private volatile boolean destroyed;
    private int activeVisit, leaveGen, grantLeaveGen = -1;
    private long grantDeadlineMs;
    private String grantWasMode = "";
    private Runnable pendingNotifyPoll, pendingDevPoll;
    private FormControlsKit.GoldenDialog confirmDialog;

    public DeviceSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;

        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER);
        scrollView.setFillViewport(true); scrollView.setClipChildren(false); scrollView.setClipToPadding(false);
        LinearLayout wrap = DeviceShizukuCard.vBox(ctx); wrap.setClipChildren(false); wrap.setClipToPadding(false);
        wrap.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(28));
        headingView = DeviceShizukuCard.makeTv(ctx, theme, 17f, true, theme.fg);
        wrap.addView(headingView, DeviceShizukuCard.lp(MP, WC, 0, 0, 0, theme.dp(10)));

        shizukuCard = new DeviceShizukuCard(ctx, theme, host, new DeviceShizukuCard.Callbacks() {
            @Override public int activeVisit() { return activeVisit; }
            @Override public boolean isVisible(int visit) { return isPaneVisible(visit); }
            @Override public boolean execStatusIo(Runnable task) { return submit(statusIo, task); }
            @Override public boolean execActionIo(Runnable task) { return submit(actionIo, task); }
            @Override public void showConfirm(String t, String b, String ok, Runnable onOk, Runnable onCan) { showConfirmDialog(t, b, ok, onOk, onCan); }
            @Override public void toast(int visit, String msg) { toastIfVisible(visit, msg); }
        });
        wrap.addView(shizukuCard, DeviceShizukuCard.lp(MP, WC, 0, 0, 0, theme.dp(12)));

        // Section 2: Notifications Card
        notifyCard = new PageShellKit.CardList(ctx, theme); notifyCard.setContentPaddingDp(14, 2); notifyCard.setVisibility(GONE);
        notifyBlock = new FormControlsKit.SettingBlock(ctx, theme, "", "");
        notifyErrBox = DeviceShizukuCard.vBox(ctx); notifyErrBox.setVisibility(GONE);
        notifyErrBanner = new PageShellKit.BannerView(ctx, theme, "warn", "");
        notifyRetryBtn = smBtn(ctx, "ghost", () -> loadNotify(activeVisit));
        notifyErrBox.addView(notifyErrBanner, new LinearLayout.LayoutParams(MP, WC)); notifyErrBox.addView(wrapBtnBar(ctx, theme.dp(8), notifyRetryBtn));
        notifyBlock.addBodyView(notifyErrBox);

        notifyBodyBox = DeviceShizukuCard.vBox(ctx); notifyBodyBox.setVisibility(GONE);
        notifyWarnBanner = new PageShellKit.BannerView(ctx, theme, "warn", ""); notifyWarnBanner.setVisibility(GONE);
        notifyBodyBox.addView(notifyWarnBanner, DeviceShizukuCard.lp(MP, WC, 0, 0, 0, theme.dp(8)));
        notifyDoneSw = new FormControlsKit.ToggleSwitch(ctx, theme); notifyDoneSw.setOnCheckedChange(c -> onNotifyToggle("done", notifyDoneSw, c));
        notifyDoneRow = new FormControlsKit.SettingRow(ctx, theme, "", "", notifyDoneSw);
        notifyAskSw = new FormControlsKit.ToggleSwitch(ctx, theme); notifyAskSw.setOnCheckedChange(c -> onNotifyToggle("ask", notifyAskSw, c));
        notifyAskRow = new FormControlsKit.SettingRow(ctx, theme, "", "", notifyAskSw);
        notifyBodyBox.addView(notifyDoneRow, new LinearLayout.LayoutParams(MP, WC)); addTrackedDivider(ctx, notifyBodyBox);
        notifyBodyBox.addView(notifyAskRow, new LinearLayout.LayoutParams(MP, WC));
        notifySysBtn = smBtn(ctx, "ghost", () -> openSysSettings(() -> SettingsCoreClient.openNotifySettings(appCtx)));
        notifyBodyBox.addView(wrapBtnBar(ctx, theme.dp(8), notifySysBtn));
        notifyBlock.addBodyView(notifyBodyBox); notifyCard.addRow(notifyBlock);
        wrap.addView(notifyCard, DeviceShizukuCard.lp(MP, WC, 0, 0, 0, theme.dp(12)));

        // Section 2.5: Built-in Work Island Card
        islandCard = new DeviceWorkIslandCard(ctx, theme, new DeviceWorkIslandCard.Callbacks() {
            @Override public int activeVisit() { return activeVisit; }
            @Override public boolean isVisible(int visit) { return isPaneVisible(visit); }
            @Override public boolean execStatusIo(Runnable task) { return submit(statusIo, task); }
            @Override public boolean execActionIo(Runnable task) { return submit(actionIo, task); }
            @Override public void toast(int visit, String msg) { toastIfVisible(visit, msg); }
        });
        wrap.addView(islandCard, DeviceShizukuCard.lp(MP, WC, 0, 0, 0, theme.dp(12)));

        // Section 3: 13 Device Tools & Accessibility Card
        devCard = new PageShellKit.CardList(ctx, theme); devCard.setContentPaddingDp(14, 2); devCard.setVisibility(GONE);
        devMasterBlock = new FormControlsKit.SettingBlock(ctx, theme, "", ""); devMasterBlock.headerRow().setClampDescription(true);
        devMasterSw = new FormControlsKit.ToggleSwitch(ctx, theme); devMasterSw.setOnCheckedChange(c -> sendDevSet(Map.of("on", c), c, false));
        devMasterBlock.headerRow().setControl(devMasterSw);
        devErrBox = DeviceShizukuCard.vBox(ctx); devErrBox.setVisibility(GONE);
        devErrBanner = new PageShellKit.BannerView(ctx, theme, "warn", ""); devRetryBtn = smBtn(ctx, "ghost", () -> loadDev(activeVisit));
        devErrBox.addView(devErrBanner, new LinearLayout.LayoutParams(MP, WC)); devErrBox.addView(wrapBtnBar(ctx, theme.dp(8), devRetryBtn));
        devMasterBlock.addBodyView(devErrBox);

        devBodyBox = DeviceShizukuCard.vBox(ctx); devBodyBox.setVisibility(GONE);
        devToolsBox = DeviceShizukuCard.vBox(ctx); buildToolRows(ctx);
        devBodyBox.addView(devToolsBox, DeviceShizukuCard.lp(MP, WC, 0, theme.dp(2), 0, theme.dp(6)));

        a11ySeg = new FormControlsKit.SegmentedBar(ctx, theme); a11ySeg.setOnSelect(this::onA11yModeSelected);
        a11yRow = new FormControlsKit.SettingRow(ctx, theme, "", "", a11ySeg); a11yRow.setClampDescription(true);
        addTrackedDivider(ctx, devBodyBox); devBodyBox.addView(a11yRow, new LinearLayout.LayoutParams(MP, WC));

        LinearLayout idleCtrl = DeviceShizukuCard.hRow(ctx);
        a11yIdleInput = DeviceShizukuCard.makeNumInput(ctx, 3, a11yIdleBg, f -> { a11yIdleFocused = f; DeviceShizukuCard.styleInputBg(this.theme, a11yIdleBg, f); }, this::saveA11yIdle);
        a11yIdleInput.setMinWidth(theme.dp(72)); a11yIdleSaveBtn = smBtn(ctx, "ghost", this::saveA11yIdle);
        idleCtrl.addView(a11yIdleInput, DeviceShizukuCard.lp(theme.dp(76), WC, 0, 0, theme.dp(8), 0)); idleCtrl.addView(a11yIdleSaveBtn, new LinearLayout.LayoutParams(WC, WC));
        a11yIdleRow = new FormControlsKit.SettingRow(ctx, theme, "", "", idleCtrl); a11yIdleRow.setVisibility(GONE);
        devBodyBox.addView(a11yIdleRow, new LinearLayout.LayoutParams(MP, WC));

        LinearLayout statusRow = DeviceShizukuCard.hRow(ctx);
        a11yPill = new PageShellKit.StatusPill(ctx, theme, "neutral", NativeTheme.t("已关闭"), true);
        a11yStateTv = DeviceShizukuCard.makeTv(ctx, theme, 12.5f, false, theme.fgMuted);
        LinearLayout.LayoutParams stLp = DeviceShizukuCard.lp(0, WC, theme.dp(8), 0, 0, 0); stLp.weight = 1f;
        statusRow.addView(a11yPill, new LinearLayout.LayoutParams(WC, WC)); statusRow.addView(a11yStateTv, stLp);
        devBodyBox.addView(statusRow, DeviceShizukuCard.lp(MP, WC, 0, theme.dp(6), 0, 0));

        a11yHowTv = DeviceShizukuCard.makeTv(ctx, theme, 12f, false, theme.fgMuted); a11yHowTv.setLineSpacing(theme.dpF(2f), 1f); a11yHowTv.setVisibility(GONE);
        devBodyBox.addView(a11yHowTv, DeviceShizukuCard.lp(MP, WC, 0, theme.dp(6), 0, 0));
        a11ySysBtn = smBtn(ctx, "ghost", () -> openSysSettings(() -> SettingsCoreClient.openA11ySettings(appCtx)));
        devBodyBox.addView(wrapBtnBar(ctx, theme.dp(10), a11ySysBtn));
        devMasterBlock.addBodyView(devBodyBox); devCard.addRow(devMasterBlock);
        wrap.addView(devCard, new LinearLayout.LayoutParams(MP, WC));
        scrollView.addView(wrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        refreshTexts(); applyTheme(theme);
    }

    private void buildToolRows(Context ctx) {
        int i = 0;
        for (Map.Entry<String, String> entry : SettingsDeviceModels.DEVICE_TOOL_LABELS.entrySet()) {
            String key = entry.getKey(), labelKey = entry.getValue();
            if (i++ > 0) addTrackedDivider(ctx, devToolsBox);
            LinearLayout row = DeviceShizukuCard.hRow(ctx); row.setPadding(0, theme.dp(9), 0, theme.dp(9));
            TextView tv = DeviceShizukuCard.makeTv(ctx, theme, 13.5f, false, theme.fg);
            FormControlsKit.ToggleSwitch sw = new FormControlsKit.ToggleSwitch(ctx, theme);
            sw.setOnCheckedChange(checked -> sendDevSet(Map.of("tool", key, "enabled", checked), false, false));
            row.addView(tv, new LinearLayout.LayoutParams(0, WC, 1f)); row.addView(sw, DeviceShizukuCard.lp(WC, WC, theme.dp(10), 0, 0, 0));
            devToolsBox.addView(row, new LinearLayout.LayoutParams(MP, WC));
            toolRows.put(key, new ToolRow(key, labelKey, row, tv, sw));
        }
    }

    @Override public String catId() { return CAT_ID; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return;
        activeVisit = visitToken; paneAttached = true;
        if (!isAttachedToWindow() || getWindowVisibility() == VISIBLE) windowVisible = true;
        scrollView.scrollTo(0, 0); stopAllPolling(); loadAll(visitToken);
    }
    @Override public void onLeave() { leaveGen++; paneAttached = false; grantDeadlineMs = 0L; shizukuCard.onLeave(); stopAllPolling(); dismissDialog(); }
    @Override public void onPause() { stopAllPolling(); }
    @Override public void onResume(int visitToken) {
        if (destroyed) return;
        activeVisit = visitToken; paneAttached = true;
        if (!isAttachedToWindow() || getWindowVisibility() == VISIBLE) windowVisible = true;
        stopAllPolling(); loadAll(visitToken);
        if (grantDeadlineMs > SystemClock.uptimeMillis() && grantLeaveGen == leaveGen) startA11yGrantPoll(grantLeaveGen, grantWasOn, grantWasMode, grantDeadlineMs);
    }
    @Override public boolean onBackPressed() { if (confirmDialog != null && confirmDialog.isShowing()) { dismissDialog(); return true; } return false; }
    @Override public void onLanguageChanged() { refreshTexts(); shizukuCard.onLanguageChanged(); islandCard.onLanguageChanged(); if (notifyStatus != null) renderNotify(notifyStatus); if (lastDev != null) renderDev(lastDev, devErrBox.getVisibility() == VISIBLE); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); windowVisible = getWindowVisibility() == VISIBLE; }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); windowVisible = (visibility == VISIBLE); if (!windowVisible) stopAllPolling(); }
    @Override protected void onDetachedFromWindow() { windowVisible = false; stopAllPolling(); super.onDetachedFromWindow(); }
    @Override public void destroy() { destroyed = true; leaveGen++; paneAttached = false; windowVisible = false; grantDeadlineMs = 0L; stopAllPolling(); dismissDialog(); shizukuCard.destroy(); islandCard.destroy(); mainHandler.removeCallbacksAndMessages(null); statusIo.shutdownNow(); actionIo.shutdownNow(); }

    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; DeviceShizukuCard.styleTv(headingView, next, 17f, true, next.fg); shizukuCard.applyTheme(next); islandCard.applyTheme(next);
        notifyCard.applyTheme(next); notifyBlock.applyTheme(next); notifyErrBanner.applyTheme(next); notifyWarnBanner.applyTheme(next);
        notifyDoneRow.applyTheme(next); notifyDoneSw.applyTheme(next); notifyAskRow.applyTheme(next); notifyAskSw.applyTheme(next);
        PageShellKit.StyledButton.styleButton(notifyRetryBtn, next, "ghost", true); PageShellKit.StyledButton.styleButton(notifySysBtn, next, "ghost", true);
        devCard.applyTheme(next); devMasterBlock.applyTheme(next); devMasterSw.applyTheme(next); devErrBanner.applyTheme(next);
        PageShellKit.StyledButton.styleButton(devRetryBtn, next, "ghost", true);
        for (View d : dividers) { d.setBackgroundColor(next.divider); ViewGroup.LayoutParams p = d.getLayoutParams(); if (p != null) p.height = next.borderPx(1f); }
        for (ToolRow tr : toolRows.values()) { DeviceShizukuCard.styleTv(tr.labelTv(), next, 13.5f, false, next.fg); tr.toggle().applyTheme(next); }
        a11yRow.applyTheme(next); a11ySeg.applyTheme(next); a11yIdleRow.applyTheme(next);
        DeviceShizukuCard.styleEditText(a11yIdleInput, next, a11yIdleBg, a11yIdleFocused);
        PageShellKit.StyledButton.styleButton(a11yIdleSaveBtn, next, "ghost", true); PageShellKit.StyledButton.styleButton(a11ySysBtn, next, "ghost", true);
        a11yPill.applyTheme(next); DeviceShizukuCard.styleTv(a11yHowTv, next, 12f, false, next.fgMuted);
        if (lastDev != null) renderDev(lastDev, devErrBox.getVisibility() == VISIBLE); else DeviceShizukuCard.styleTv(a11yStateTv, next, 12.5f, false, next.fgMuted);
    }

    private void refreshTexts() {
        headingView.setText(NativeTheme.t("设备与权限"));
        notifyBlock.headerRow().setTitle(NativeTheme.t("通知"));
        notifyDoneRow.setTitle(NativeTheme.t("任务跑完时通知（应用在后台时才发）"));
        notifyAskRow.setTitle(NativeTheme.t("等你确认时通知（命令、计划、选择题；通知里只能拒绝，允许要回到应用里看完整内容再点）"));
        notifyRetryBtn.setText(NativeTheme.t("重试")); notifySysBtn.setText(NativeTheme.t("去系统通知设置"));
        devMasterBlock.headerRow().setTitle(NativeTheme.t("设备工具"));
        devMasterBlock.headerRow().setDescription(
            NativeTheme.t("让 Antigravity 使用设备工具（通知、剪贴板、打开链接 / 日历 / 闹钟、分享文件…）") + "\n"
            + NativeTheme.t("默认关。让 Antigravity 测你自己做的 App、或把它生成的文件发到别的应用时再打开；开着时每轮对话会多带一两千 token 的工具说明。") + "\n"
            + NativeTheme.t("调用时和其他工具一样，按你选的权限模式确认。会打开别的应用的只是预填，保存、发送、拨出都由你在那个应用里点。"));
        devRetryBtn.setText(NativeTheme.t("重试"));
        for (ToolRow tr : toolRows.values()) tr.labelTv().setText(NativeTheme.t(tr.labelKey()));
        a11yRow.setTitle(NativeTheme.t("读屏与点按（无障碍）"));
        a11yRow.setDescription(NativeTheme.t("关（默认）") + " / " + NativeTheme.t("用时自动开，空闲后自动关（要先激活 Shizuku）") + " / " + NativeTheme.t("常开（较耗电）"));
        a11ySeg.setOptions(new String[] { "off", "auto", "on" }, new String[] { NativeTheme.t("关"), NativeTheme.t("自动"), NativeTheme.t("常开") });
        a11yIdleRow.setTitle(NativeTheme.t("空闲多久自动关（分钟）")); a11yIdleSaveBtn.setText(NativeTheme.t("保存")); a11ySysBtn.setText(NativeTheme.t("去系统无障碍设置"));
    }

    private void loadAll(int visit) { shizukuCard.loadStatus(visit); loadNotify(visit); islandCard.loadStatus(visit); loadDev(visit); }
    private void stopAllPolling() {
        shizukuCard.stopPolling(); islandCard.stopPolling(); notifyPollGen.incrementAndGet(); devPollGen.incrementAndGet();
        if (pendingNotifyPoll != null) { mainHandler.removeCallbacks(pendingNotifyPoll); pendingNotifyPoll = null; }
        if (pendingDevPoll != null) { mainHandler.removeCallbacks(pendingDevPoll); pendingDevPoll = null; }
    }

    private void loadNotify(int visit) {
        if (destroyed || !isPaneVisible(visit)) return;
        int mySeq = notifySeq.incrementAndGet();
        submit(statusIo, () -> {
            SettingsCoreClient.NotifyResult res = SettingsCoreClient.fetchNotifyStatus(appCtx);
            mainHandler.post(() -> {
                if (destroyed || mySeq != notifySeq.get() || !isPaneVisible(visit)) return;
                NotifyStatus st = res.status();
                if (st != null && st.isUnsupported()) { notifyStatus = st; notifyCard.setVisibility(GONE); return; }
                if (!res.ok() || st == null) {
                    notifyCard.setVisibility(VISIBLE); notifyErrBox.setVisibility(VISIBLE);
                    if (notifyStatus == null) notifyBodyBox.setVisibility(GONE);
                    notifyErrBanner.setBanner("warn", NativeTheme.t("读取失败") + (res.error().isEmpty() ? "" : "：" + res.error()));
                    if (isTransientErr(res.error())) scheduleNotifyRetry(visit);
                    return;
                }
                notifyPollGen.incrementAndGet(); if (pendingNotifyPoll != null) { mainHandler.removeCallbacks(pendingNotifyPoll); pendingNotifyPoll = null; }
                notifyStatus = st; renderNotify(st);
            });
        });
    }
    private void renderNotify(NotifyStatus st) {
        if (st.isUnsupported()) { notifyCard.setVisibility(GONE); return; }
        notifyCard.setVisibility(VISIBLE); notifyErrBox.setVisibility(GONE); notifyBodyBox.setVisibility(VISIBLE);
        notifyDoneSw.setChecked(st.done(), false); notifyDoneSw.setEnabled(!notifyDoneBusy);
        notifyAskSw.setChecked(st.ask(), false); notifyAskSw.setEnabled(!notifyAskBusy);
        String warn = st.hasSystemDisabledWarning() ? NativeTheme.t("系统设置里关掉了本应用的通知，上面的开关不起作用。")
            : (st.hasChannelWarning() ? NativeTheme.t("系统设置里关掉了其中一类通知（「等你确认」或「任务完成」）。") : "");
        notifyWarnBanner.setVisibility(warn.isEmpty() ? GONE : VISIBLE);
        if (!warn.isEmpty()) notifyWarnBanner.setBanner("warn", warn);
    }
    private void onNotifyToggle(String field, FormControlsKit.ToggleSwitch sw, boolean checked) {
        boolean isDone = "done".equals(field);
        if (isDone ? notifyDoneBusy : notifyAskBusy) return;
        int visit = activeVisit; if (isDone) notifyDoneBusy = true; else notifyAskBusy = true;
        sw.setEnabled(false); notifySeq.incrementAndGet();
        if (!submit(actionIo, () -> {
            SettingsCoreClient.NotifyResult res = SettingsCoreClient.setNotify(appCtx, Map.of(field, checked));
            mainHandler.post(() -> {
                if (destroyed) return;
                if (isDone) notifyDoneBusy = false; else notifyAskBusy = false;
                if (!res.ok()) toastIfVisible(visit, NativeTheme.f("保存失败：{0}", res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error()));
                sw.setEnabled(true); if (isPaneVisible(visit)) loadNotify(visit);
            });
        })) { if (isDone) notifyDoneBusy = false; else notifyAskBusy = false; sw.setEnabled(true); }
    }
    private void scheduleNotifyRetry(int visit) {
        int myGen = notifyPollGen.incrementAndGet();
        if (pendingNotifyPoll != null) mainHandler.removeCallbacks(pendingNotifyPoll);
        pendingNotifyPoll = () -> { pendingNotifyPoll = null; if (!destroyed && notifyPollGen.get() == myGen && isPaneVisible(visit)) loadNotify(visit); };
        mainHandler.postDelayed(pendingNotifyPoll, RETRY_POLL_MS);
    }

    private void loadDev(int visit) { loadDev(visit, null); }
    private void loadDev(int visit, Runnable afterDone) {
        if (destroyed || !isPaneVisible(visit)) return;
        int mySeq = devSeq.incrementAndGet();
        submit(statusIo, () -> {
            SettingsCoreClient.DeviceToolsResult res = SettingsCoreClient.fetchDeviceStatus(appCtx);
            mainHandler.post(() -> {
                if (destroyed || mySeq != devSeq.get() || !isPaneVisible(visit)) return;
                DeviceToolsStatus st = res.status();
                if (st != null && st.isUnsupported()) { lastDev = st; devCard.setVisibility(GONE); return; }
                if (!res.ok() || st == null) {
                    devCard.setVisibility(VISIBLE); devErrBox.setVisibility(VISIBLE);
                    if (lastDev == null) devBodyBox.setVisibility(GONE); else renderDev(lastDev, true);
                    devErrBanner.setBanner("warn", NativeTheme.t("读取失败") + (res.error().isEmpty() ? "" : "：" + res.error()));
                    if (isTransientErr(res.error())) scheduleDevRetry(visit);
                    return;
                }
                lastDev = st; renderDev(st, false);
                if (grantDeadlineMs > 0L && (st.on() != grantWasOn || !grantWasMode.equals(st.a11y().mode()))) grantDeadlineMs = 0L;
                if (!st.message().isEmpty()) toastIfVisible(visit, st.message());
                if (afterDone != null) afterDone.run();
            });
        });
    }
    private void renderDev(DeviceToolsStatus st, boolean keepErr) {
        if (st.isUnsupported()) { devCard.setVisibility(GONE); return; }
        devCard.setVisibility(VISIBLE); if (!keepErr) devErrBox.setVisibility(GONE); devBodyBox.setVisibility(VISIBLE);
        devMasterSw.setChecked(st.on(), false);
        Map<String, Boolean> enabledByName = new LinkedHashMap<>();
        for (DeviceToolToggle tl : st.tools()) enabledByName.put(tl.name(), tl.enabled());
        for (ToolRow tr : toolRows.values()) { tr.toggle().setChecked(enabledByName.getOrDefault(tr.name(), true), false); tr.toggle().setEnabled(st.on()); tr.root().setAlpha(st.on() ? 1f : 0.45f); }
        A11yStatus a = st.a11y();
        a11ySeg.setSelected(a.mode()); DeviceShizukuCard.setSegEnabled(a11ySeg, st.on());
        a11yIdleRow.setVisibility("auto".equals(a.mode()) ? VISIBLE : GONE);
        if (!a11yIdleInput.hasFocus()) a11yIdleInput.setText(String.valueOf(a.idleMinutes()));
        if (a.connected()) { a11yPill.setStatus("ok", NativeTheme.t("已连接")); a11yStateTv.setText(NativeTheme.t("无障碍服务：已连接")); a11yStateTv.setTextColor(theme.okColor); }
        else if ("off".equals(a.mode())) { a11yPill.setStatus("neutral", NativeTheme.t("已关闭")); a11yStateTv.setText(NativeTheme.t("无障碍服务：关")); a11yStateTv.setTextColor(theme.fgMuted); }
        else { a11yPill.setStatus("warn", NativeTheme.t("未运行")); a11yStateTv.setText(NativeTheme.t("无障碍服务：现在没开（用到时再开）")); a11yStateTv.setTextColor(theme.warnColor); }
        boolean showHow = !"off".equals(a.mode()) && !a.canToggle(); a11yHowTv.setVisibility(showHow ? VISIBLE : GONE);
        if (showHow) a11yHowTv.setText(NativeTheme.t("还没激活 Shizuku，应用没法自己开关无障碍：去系统无障碍设置里手动打开 hachimia。安卓 13 起，侧载的应用要先在 应用信息 → 右上角菜单 → 允许受限设置。"));
    }
    private void onA11yModeSelected(String mode) {
        if (lastDev == null || !lastDev.on()) { a11ySeg.setSelected(lastDev != null ? lastDev.a11y().mode() : "off"); return; }
        String norm = SettingsDeviceModels.normalizeA11yMode(mode);
        if (!norm.equals(lastDev.a11y().mode())) sendDevSet(Map.of("a11y", norm), false, true);
    }
    private void saveA11yIdle() {
        String raw = a11yIdleInput.getText() == null ? "" : a11yIdleInput.getText().toString().trim();
        int val = SettingsDeviceModels.A11Y_IDLE_DEFAULT;
        try { if (!raw.isEmpty()) val = Integer.parseInt(raw); } catch (NumberFormatException ignored) { /* 非数字输入回退默认 10 分钟 */ }
        int clamped = Math.max(SettingsDeviceModels.A11Y_IDLE_MIN, Math.min(SettingsDeviceModels.A11Y_IDLE_MAX, val));
        a11yIdleInput.setText(String.valueOf(clamped)); a11yIdleInput.clearFocus(); sendDevSet(Map.of("idle", clamped), false, false);
    }
    private void sendDevSet(Map<String, Object> patch, boolean isMasterOn, boolean isA11yChange) {
        int lGen = leaveGen, mySetSeq = devSetSeq.incrementAndGet(); devSeq.incrementAndGet(); grantDeadlineMs = 0L;
        submit(actionIo, () -> {
            SettingsCoreClient.DeviceToolsResult res = SettingsCoreClient.setDeviceTools(appCtx, patch);
            mainHandler.post(() -> {
                if (destroyed || lGen != leaveGen || !paneAttached || mySetSeq != devSetSeq.get()) return;
                int curVisit = activeVisit;
                if (!res.ok() || res.status() == null) { toastIfVisible(curVisit, res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error()); if (isPaneVisible(curVisit)) loadDev(curVisit); return; }
                DeviceToolsStatus st = res.status(); lastDev = st; renderDev(st, false);
                if (!st.message().isEmpty()) {
                    toastIfVisible(curVisit, st.message());
                    if (isMasterOn || isA11yChange) startA11yGrantPoll(lGen, st.on(), st.a11y().mode(), SystemClock.uptimeMillis() + GRANT_POLL_WINDOW_MS);
                }
            });
        });
    }
    private void startA11yGrantPoll(int lGen, boolean wasOn, String wasMode, long deadlineMs) {
        if (destroyed || lGen != leaveGen || !paneAttached) return;
        grantLeaveGen = lGen; grantWasOn = wasOn; grantWasMode = wasMode == null ? "" : wasMode; grantDeadlineMs = deadlineMs;
        int myGen = devPollGen.incrementAndGet(); if (pendingDevPoll != null) mainHandler.removeCallbacks(pendingDevPoll);
        scheduleA11yGrantTick(myGen, lGen, wasOn, grantWasMode, deadlineMs);
    }
    private void scheduleA11yGrantTick(int myGen, int lGen, boolean wasOn, String wasMode, long deadlineMs) {
        if (destroyed || lGen != leaveGen || !paneAttached || devPollGen.get() != myGen || grantDeadlineMs <= 0L || SystemClock.uptimeMillis() >= deadlineMs) return;
        pendingDevPoll = () -> {
            pendingDevPoll = null; if (destroyed || lGen != leaveGen || !paneAttached || devPollGen.get() != myGen || grantDeadlineMs <= 0L) return;
            int curVisit = activeVisit; if (!isPaneVisible(curVisit)) return;
            loadDev(curVisit, () -> {
                if (!destroyed && lGen == leaveGen && paneAttached && devPollGen.get() == myGen && grantDeadlineMs > 0L && isPaneVisible(activeVisit) && lastDev != null && lastDev.on() == wasOn && wasMode.equals(lastDev.a11y().mode()) && SystemClock.uptimeMillis() < deadlineMs) {
                    scheduleA11yGrantTick(myGen, lGen, wasOn, wasMode, deadlineMs);
                }
            });
        };
        mainHandler.postDelayed(pendingDevPoll, GRANT_POLL_STEP_MS);
    }
    private void scheduleDevRetry(int visit) {
        int myGen = devPollGen.incrementAndGet();
        if (pendingDevPoll != null) mainHandler.removeCallbacks(pendingDevPoll);
        pendingDevPoll = () -> { pendingDevPoll = null; if (!destroyed && devPollGen.get() == myGen && isPaneVisible(visit)) loadDev(visit); };
        mainHandler.postDelayed(pendingDevPoll, RETRY_POLL_MS);
    }
    private void openSysSettings(Supplier<SettingsCoreClient.OpResult> call) {
        int visit = activeVisit;
        submit(actionIo, () -> { SettingsCoreClient.OpResult r = call.get(); if (!r.ok()) mainHandler.post(() -> toastIfVisible(visit, NativeTheme.f("操作失败：{0}", r.message().isEmpty() ? "?" : r.message()))); });
    }
    private void showConfirmDialog(String title, String bodyText, String okLabel, Runnable onOk, Runnable onCancel) {
        if (destroyed || !canShowInContext(getContext())) { if (onCancel != null) onCancel.run(); return; }
        dismissDialog();
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(getContext(), theme, title);
        confirmDialog = dlg; final boolean[] confirmed = { false };
        TextView tv = DeviceShizukuCard.makeTv(getContext(), theme, 14f, false, theme.fgSub); tv.setLineSpacing(theme.dpF(3f), 1f); tv.setText(bodyText);
        dlg.body().addView(tv, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> safeDismiss(dlg));
        dlg.addFooterButton(okLabel, "primary", () -> { confirmed[0] = true; safeDismiss(dlg); if (onOk != null) onOk.run(); });
        dlg.setOnDismiss(() -> { if (confirmDialog == dlg) confirmDialog = null; if (!confirmed[0] && onCancel != null) onCancel.run(); });
        try { dlg.show(); } catch (IllegalArgumentException | WindowManager.BadTokenException ignored) { /* 宿主窗口已销毁时安全忽略弹窗显示异常 */ if (confirmDialog == dlg) confirmDialog = null; if (onCancel != null) onCancel.run(); }
    }

    private void addTrackedDivider(Context ctx, ViewGroup parent) { View d = DeviceShizukuCard.makeDivider(ctx, theme); dividers.add(d); parent.addView(d, new LinearLayout.LayoutParams(MP, theme.borderPx(1f))); }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = confirmDialog; confirmDialog = null; safeDismiss(d); }
    private static boolean canShowInContext(Context c) { while (c instanceof ContextWrapper cw && !(c instanceof Activity)) c = cw.getBaseContext(); return !(c instanceof Activity act) ? c != null : (!act.isFinishing() && !act.isDestroyed()); }
    private static void safeDismiss(FormControlsKit.GoldenDialog d) { if (d == null) return; try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException | WindowManager.BadTokenException ignored) { /* 宿主窗口已销毁时安全忽略弹窗关闭异常 */ } }
    private boolean isPaneVisible(int visit) { return !destroyed && windowVisible && host != null && host.isCatVisible(CAT_ID, visit); }
    private void toastIfVisible(int visit, String msg) { if (isPaneVisible(visit) && msg != null && !msg.isEmpty()) host.toast(msg); }
    private TextView smBtn(Context ctx, String var, Runnable cb) { return PageShellKit.StyledButton.makeButton(ctx, theme, "", var, true, cb); }
    private View wrapBtnBar(Context ctx, int topPx, View... btns) {
        CliVersionsDialog.FlowWrapBar bar = new CliVersionsDialog.FlowWrapBar(ctx, theme.dp(8), theme.dp(8));
        bar.setPadding(0, topPx, 0, 0); bar.setLayoutParams(new LinearLayout.LayoutParams(MP, WC));
        for (View b : btns) bar.addView(b, new ViewGroup.LayoutParams(WC, WC)); return bar;
    }
    private boolean submit(ExecutorService ex, Runnable task) { if (destroyed) return false; try { ex.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略异步任务 */ return false; } }
    private static ExecutorService daemonIo(String name) { return Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, name); th.setDaemon(true); return th; }); }
    private static boolean isTransientErr(String msg) {
        if (msg == null || msg.isEmpty()) return false;
        String lo = msg.toLowerCase(Locale.ROOT);
        return lo.contains("http 502") || lo.contains("http 503") || lo.contains("http 504") || lo.contains("failed to fetch")
            || lo.contains("networkerror") || lo.contains("load failed") || lo.contains("connection refused") || lo.contains("timed out");
    }
}
