package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/** 原生设置「后台与并行」分类页（catId = "run"）：厂商防冻结引导、并行会话、执行方式与重启轮询、cc-mem 内存管家。 */
public final class RunSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final Map<String, String> BG_GUIDE_KEYS = Map.of(
        "nubia", "红魔 / 努比亚：应用信息 → 应用的电池用量 → 电池优化 → <b>后台运行：允许</b>（<b>自启动</b>也选允许，开机激活 Shizuku、更新后自动恢复都靠它）",
        "zte", "中兴：应用信息 → 应用的电池用量 → 电池优化 → <b>后台运行：允许</b>，<b>自启动：允许</b>",
        "xiaomi", "小米 / 红米：应用信息 → <b>省电策略：无限制</b>，<b>自启动</b>打开（常见路径，可能因系统版本不同）",
        "oppo", "OPPO / 一加 / 真我：应用信息 → 耗电管理 → <b>允许后台行为</b>、<b>允许自启动</b>（常见路径）",
        "vivo", "vivo / iQOO：设置 → 电池 → 后台耗电管理 → hachimia <b>允许后台高耗电</b>；i管家里允许<b>自启动</b>（常见路径）",
        "huawei", "华为 / 荣耀：设置 → 应用启动管理 → hachimia 关闭「自动管理」，手动允许<b>自启动</b>和<b>后台活动</b>（常见路径）");

    private final Context appCtx;
    private final SettingsHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = daemonIo("hachimia-set-run"), pollIo = daemonIo("hachimia-set-run-poll"), memIo = daemonIo("hachimia-set-run-mem");
    private final ScrollView scrollView;
    private final PageShellKit.CardList bgCard, mainCard;
    private final PageShellKit.BannerView bgBanner;
    private final FormControlsKit.SettingRow parallelRow;
    private final FormControlsKit.SettingBlock bgBlock, execBlock, memBlock;
    private final FormControlsKit.SegmentedBar parallelSeg, execSeg;
    private final FormControlsKit.ToggleSwitch memSwitch;
    private final LinearLayout parallelCustomRow;
    private final EditText parallelInput, memWlInput;
    private final GradientDrawable parallelInputBg = new GradientDrawable(), memWlBg = new GradientDrawable();
    private final TextView headingView, bgGuideView, bgOpenBtn, bgAckBtn, parallelSaveBtn, execNowView, memSaveBtn, memStatusBtn, memClearBtn, memResultView;
    private final AtomicInteger saveGen = new AtomicInteger(0), pendingSaves = new AtomicInteger(0), parallelGen = new AtomicInteger(0), memSeq = new AtomicInteger(0), pollGen = new AtomicInteger(0), execSeq = new AtomicInteger(0), execInFlight = new AtomicInteger(0);
    private NativeTheme theme;
    private SettingsDeviceModels.CoreSettings settings = SettingsDeviceModels.CoreSettings.DEFAULT;
    private SettingsDeviceModels.ExecModeStatus execStatus = SettingsDeviceModels.ExecModeStatus.EMPTY;
    private SettingsDeviceModels.BgFreezeGuide frozenGuide = SettingsDeviceModels.BgFreezeGuide.NONE;
    private boolean parallelCustomOpen, parallelFocused, memWlFocused, memStatusBusy, memClearing;
    private String memResultKind = "";
    private volatile boolean destroyed;
    private volatile Future<?> restartPollFuture;
    private int activeVisit;
    private FormControlsKit.GoldenDialog confirmDialog;

    public RunSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setFillViewport(true); scrollView.setClipChildren(false); scrollView.setClipToPadding(false);
        LinearLayout wrap = new LinearLayout(ctx); wrap.setOrientation(LinearLayout.VERTICAL); wrap.setClipChildren(false); wrap.setClipToPadding(false); wrap.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(28));
        headingView = makeTv(ctx, theme, 17f, true, theme.fg); wrap.addView(headingView, lp(MP, WC, 0, 0, 0, theme.dp(10)));

        bgCard = new PageShellKit.CardList(ctx, theme); bgCard.setContentPaddingDp(14, 2); bgCard.setVisibility(GONE);
        bgBlock = new FormControlsKit.SettingBlock(ctx, theme, "", ""); bgBanner = new PageShellKit.BannerView(ctx, theme, "warn", ""); bgBlock.addBodyView(bgBanner);
        bgGuideView = makeTv(ctx, theme, 12.5f, false, theme.fgSub); bgGuideView.setLineSpacing(theme.dpF(2f), 1f); bgBlock.addBodyView(withMargins(bgGuideView, 0, theme.dp(8), 0, 0));
        bgOpenBtn = smBtn(ctx, "primary", this::onOpenAppSettings); bgAckBtn = smBtn(ctx, "ghost", this::onAckFreeze);
        bgBlock.addBodyView(btnBar(ctx, theme.dp(10), theme.dp(8), bgOpenBtn, bgAckBtn)); bgCard.addRow(bgBlock); wrap.addView(bgCard, lp(MP, WC, 0, 0, 0, theme.dp(12)));

        mainCard = new PageShellKit.CardList(ctx, theme); mainCard.setContentPaddingDp(14, 2);
        LinearLayout parallelCtrl = new LinearLayout(ctx); parallelCtrl.setOrientation(LinearLayout.VERTICAL);
        parallelSeg = new FormControlsKit.SegmentedBar(ctx, theme); parallelSeg.setOnSelect(this::onParallelSegSelected); parallelCtrl.addView(parallelSeg, new LinearLayout.LayoutParams(WC, WC));
        parallelCustomRow = hRow(ctx); parallelCustomRow.setPadding(0, theme.dp(8), 0, 0); parallelCustomRow.setVisibility(GONE);
        parallelInput = new EditText(ctx); parallelInput.setSingleLine(true); parallelInput.setIncludeFontPadding(false); parallelInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        parallelInput.setImeOptions(EditorInfo.IME_ACTION_DONE); parallelInput.setBackground(parallelInputBg); parallelInput.setMinimumWidth(theme.dp(72));
        parallelInput.setOnFocusChangeListener((v, f) -> { parallelFocused = f; styleInputBg(parallelInputBg, f); });
        parallelInput.setOnEditorActionListener((v, act, ev) -> { if (act != EditorInfo.IME_ACTION_DONE) return false; saveCustomParallel(); return true; });
        parallelSaveBtn = smBtn(ctx, "primary", this::saveCustomParallel);
        parallelCustomRow.addView(parallelInput, lp(theme.dp(80), WC, 0, 0, theme.dp(8), 0)); parallelCustomRow.addView(parallelSaveBtn, new LinearLayout.LayoutParams(WC, WC));
        parallelCtrl.addView(parallelCustomRow, new LinearLayout.LayoutParams(WC, WC));
        parallelRow = new FormControlsKit.SettingRow(ctx, theme, "", "", parallelCtrl); parallelRow.setClampDescription(true); mainCard.addRow(parallelRow);

        execBlock = new FormControlsKit.SettingBlock(ctx, theme, "", ""); execBlock.headerRow().setClampDescription(true);
        execSeg = new FormControlsKit.SegmentedBar(ctx, theme); execSeg.setOnSelect(this::onExecModeSelected); execBlock.headerRow().setControl(execSeg);
        execNowView = makeTv(ctx, theme, 12.5f, false, theme.fgSub); execNowView.setVisibility(GONE); execBlock.addBodyView(withMargins(execNowView, 0, theme.dp(2), 0, 0)); mainCard.addRow(execBlock);

        memBlock = new FormControlsKit.SettingBlock(ctx, theme, "", ""); memBlock.headerRow().setClampDescription(true);
        memSwitch = new FormControlsKit.ToggleSwitch(ctx, theme); memSwitch.setOnCheckedChange(this::onMemToggleChanged); memBlock.headerRow().setControl(memSwitch);
        memWlInput = new EditText(ctx); memWlInput.setIncludeFontPadding(false); memWlInput.setGravity(Gravity.TOP | Gravity.START); memWlInput.setMinLines(3); memWlInput.setMaxLines(6);
        memWlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        memWlInput.setBackground(memWlBg); memWlInput.setOnFocusChangeListener((v, f) -> { memWlFocused = f; styleInputBg(memWlBg, f); }); memBlock.addBodyView(withMargins(memWlInput, 0, theme.dp(4), 0, 0));
        memSaveBtn = smBtn(ctx, "ghost", this::onSaveWhitelist); memStatusBtn = smBtn(ctx, "ghost", this::onQueryMemStatus); memClearBtn = smBtn(ctx, "primary", this::onClearMem);
        memBlock.addBodyView(btnBar(ctx, theme.dp(10), theme.dp(8), memSaveBtn, memStatusBtn, memClearBtn));
        memResultView = makeTv(ctx, theme, 12.5f, false, theme.fgSub); memResultView.setVisibility(GONE); memResultView.setLineSpacing(theme.dpF(2f), 1f);
        memBlock.addBodyView(withMargins(memResultView, 0, theme.dp(8), 0, 0)); mainCard.addRow(memBlock);

        wrap.addView(mainCard, new LinearLayout.LayoutParams(MP, WC)); scrollView.addView(wrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        refreshTexts(); paintParallel(); paintExecMode(); paintMemGuard(); applyTheme(theme);
    }

    @Override public String catId() { return "run"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return;
        activeVisit = visitToken; scrollView.scrollTo(0, 0);
        if ((!memStatusBusy && "stat_busy".equals(memResultKind)) || (!memClearing && "clear_busy".equals(memResultKind))) setMemResult("", "");
        loadAll(visitToken);
    }
    @Override public void onLeave() { cancelRestartPoll(); dismissDialog(); }
    @Override public void onPause() { cancelRestartPoll(); }
    @Override public void onResume(int visitToken) { if (!destroyed) { activeVisit = visitToken; loadAll(visitToken); } }
    @Override public boolean onBackPressed() { if (confirmDialog != null && confirmDialog.isShowing()) { confirmDialog.dismiss(); return true; } return false; }
    @Override public void onLanguageChanged() { refreshTexts(); renderBg(); paintParallel(); paintExecMode(); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); if (visibility != VISIBLE) cancelRestartPoll(); }
    @Override protected void onDetachedFromWindow() { cancelRestartPoll(); super.onDetachedFromWindow(); }
    @Override public void destroy() { destroyed = true; cancelRestartPoll(); dismissDialog(); mainHandler.removeCallbacksAndMessages(null); io.shutdownNow(); pollIo.shutdownNow(); memIo.shutdownNow(); }

    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; styleTv(headingView, next, 17f, true, next.fg); bgCard.applyTheme(next); mainCard.applyTheme(next); bgBlock.applyTheme(next); bgBanner.applyTheme(next);
        styleTv(bgGuideView, next, 12.5f, false, next.fgSub); parallelRow.applyTheme(next); parallelSeg.applyTheme(next); execBlock.applyTheme(next); execSeg.applyTheme(next);
        memBlock.applyTheme(next); memSwitch.applyTheme(next); styleEditText(parallelInput, next, parallelInputBg, parallelFocused); styleEditText(memWlInput, next, memWlBg, memWlFocused);
        PageShellKit.StyledButton.styleButton(bgOpenBtn, next, "primary", true); PageShellKit.StyledButton.styleButton(bgAckBtn, next, "ghost", true);
        PageShellKit.StyledButton.styleButton(parallelSaveBtn, next, "primary", true); PageShellKit.StyledButton.styleButton(memSaveBtn, next, "ghost", true);
        PageShellKit.StyledButton.styleButton(memStatusBtn, next, "ghost", true); PageShellKit.StyledButton.styleButton(memClearBtn, next, "primary", true);
        styleTv(execNowView, next, 12.5f, false, execStatus.ldsoMismatch() ? next.warnColor : next.fgSub);
        styleTv(memResultView, next, 12.5f, false, "ok".equals(memResultKind) ? next.okColor : ("err".equals(memResultKind) ? next.errColor : next.fgMuted));
        memBlock.headerRow().setDescription(memDescriptionSpanned(next));
        if (frozenGuide.isFrozen()) bgGuideView.setText(FormControlsKit.RichInlineText.parse(next, vendorGuideMarkup(resolveVendorKey(frozenGuide))));
    }

    private void refreshTexts() {
        headingView.setText(NativeTheme.t("后台与并行")); bgBlock.headerRow().setTitle(NativeTheme.t("后台运行"));
        bgOpenBtn.setText(NativeTheme.t("去系统设置")); bgAckBtn.setText(NativeTheme.t("已设置好，清除提示"));
        parallelRow.setTitle(NativeTheme.t("最多同时跑几个会话")); parallelRow.setDescription(NativeTheme.t("不同会话可并行运行（每个约占数百 MB 内存；设为 1 则串行）。"));
        parallelSeg.setOptions(new String[] { "1", "2", "3", "4", "__more" }, new String[] { "1", "2", "3", "4", NativeTheme.t("更多") }); parallelSaveBtn.setText(NativeTheme.t("保存"));
        execBlock.headerRow().setTitle(NativeTheme.t("执行方式"));
        execBlock.headerRow().setDescription(NativeTheme.t("自动按安装包选择：targetSdk 28 默认直接执行，targetSdk 36 经系统加载器运行（重启网关生效）。"));
        execSeg.setOptions(new String[] { "auto", "direct", "loader" }, new String[] { NativeTheme.t("自动"), NativeTheme.t("直接执行"), NativeTheme.t("经加载器") });
        memBlock.headerRow().setTitle(NativeTheme.t("内存管家")); memBlock.headerRow().setDescription(memDescriptionSpanned(theme));
        memWlInput.setHint(NativeTheme.t("白名单：每行一个包名，例如 com.tencent.mm"));
        memSaveBtn.setText(NativeTheme.t("保存白名单")); memStatusBtn.setText(NativeTheme.t("查看内存")); memClearBtn.setText(NativeTheme.t("立即清理"));
    }

    private void loadAll(int visit) {
        submitIo(() -> {
            int gen = saveGen.get(), eSeq = execSeq.get();
            SettingsCoreClient.SettingsResult sr = SettingsCoreClient.fetchSettings(appCtx);
            SettingsCoreClient.ExecModeResult er = SettingsCoreClient.fetchExecMode(appCtx);
            SettingsCoreClient.PrivStatusResult pr = SettingsCoreClient.fetchPrivStatus(appCtx);
            if (destroyed) return;
            mainHandler.post(() -> {
                if (destroyed || !host.isCatVisible("run", visit)) return;
                if (sr.ok() && sr.settings() != null && pendingSaves.get() == 0 && gen == saveGen.get()) { settings = sr.settings(); paintParallel(); paintMemGuard(); }
                if (er.ok() && er.status() != null && execInFlight.get() == 0 && eSeq == execSeq.get()) { execStatus = er.status(); paintExecMode(); }
                if (pr.ok() && pr.status() != null) { frozenGuide = pr.status().frozen(); renderBg(); }
            });
        });
    }
    private void renderBg() {
        boolean show = frozenGuide != null && frozenGuide.isFrozen(); bgCard.setVisibility(show ? VISIBLE : GONE);
        if (!show) return;
        String at = frozenGuide.atMs() > 0L ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, appLocale()).format(new Date(frozenGuide.atMs())) : "";
        bgBanner.setBanner("warn", NativeTheme.f("检测到 hachimia 在后台被系统冻结过 {0} 次（最近一次约 {1} 秒，{2}）。", frozenGuide.count(), frozenGuide.durationSec(), at)
            + NativeTheme.t("冻结期间网关和正在跑的任务全部停住，回到前台才继续。前台服务挡不住这类厂商冻结器。"));
        bgGuideView.setText(FormControlsKit.RichInlineText.parse(theme, vendorGuideMarkup(resolveVendorKey(frozenGuide))));
    }
    private void onOpenAppSettings() { int visit = activeVisit; submitIo(() -> { SettingsCoreClient.OpResult r = SettingsCoreClient.openAppSettings(appCtx); if (!r.ok()) mainHandler.post(() -> toastIfVisible(visit, NativeTheme.f("操作失败：{0}", r.message().isEmpty() ? "?" : r.message()))); }); }
    private void onAckFreeze() {
        int visit = activeVisit; bgAckBtn.setEnabled(false);
        submitIo(() -> {
            SettingsCoreClient.PrivStatusResult r = SettingsCoreClient.ackFreeze(appCtx);
            mainHandler.post(() -> {
                if (destroyed) return;
                bgAckBtn.setEnabled(true);
                if (r.ok()) { frozenGuide = r.status() != null ? r.status().frozen() : SettingsDeviceModels.BgFreezeGuide.NONE; renderBg(); }
                else toastIfVisible(visit, NativeTheme.f("操作失败：{0}", r.error().isEmpty() ? "?" : r.error()));
            });
        });
    }
    private void paintParallel() {
        int v = Math.max(1, settings.maxParallel()); boolean preset = v >= 1 && v <= 4;
        parallelSeg.setSelected(preset && !parallelCustomOpen ? String.valueOf(v) : "__more");
        parallelCustomRow.setVisibility(preset && !parallelCustomOpen ? GONE : VISIBLE);
        if (!parallelInput.hasFocus()) parallelInput.setText(String.valueOf(v));
    }
    private void onParallelSegSelected(String id) {
        if ("__more".equals(id)) { parallelCustomOpen = true; parallelCustomRow.setVisibility(VISIBLE); parallelInput.setText(String.valueOf(Math.max(1, settings.maxParallel()))); parallelInput.requestFocus(); return; }
        parallelCustomOpen = false; try { saveMaxParallel(Integer.parseInt(id)); } catch (NumberFormatException ignored) { /* 忽略非法选项 ID */ }
    }
    private void saveCustomParallel() {
        int v; try { v = Integer.parseInt(parallelInput.getText() == null ? "" : parallelInput.getText().toString().trim()); } catch (NumberFormatException ignored) { /* 非数字输入回退当前值 */ paintParallel(); return; }
        if (v < 1) { paintParallel(); return; }
        v = Math.min(Math.max(1, settings.maxParallelCap()), v); parallelCustomOpen = v > 4; parallelInput.clearFocus(); saveMaxParallel(v);
    }
    private void saveMaxParallel(int val) {
        int visit = activeVisit, myGen = parallelGen.incrementAndGet(); saveGen.incrementAndGet(); pendingSaves.incrementAndGet();
        submitIo(() -> {
            SettingsCoreClient.SettingsResult res; try { res = SettingsCoreClient.saveSettings(appCtx, Map.of("maxParallel", val)); } finally { pendingSaves.decrementAndGet(); }
            mainHandler.post(() -> {
                if (destroyed) return;
                if (res.ok() && res.settings() != null) { settings = res.settings(); parallelCustomOpen = settings.maxParallel() > 4; paintParallel(); host.onDataMutated("/api/settings"); toastIfVisible(visit, NativeTheme.t("已保存")); }
                else { if (parallelGen.get() == myGen) { parallelCustomOpen = settings.maxParallel() > 4; paintParallel(); } toastIfVisible(visit, res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error()); }
            });
        });
    }
    private void paintExecMode() {
        execSeg.setSelected(execStatus.pref()); syncDirectOptionState();
        if (!execStatus.supported() && execStatus.pid() <= 0L) { execNowView.setVisibility(GONE); return; }
        String text = NativeTheme.f("现在是：{0}", NativeTheme.t("loader".equals(execStatus.active()) ? "经加载器" : "直接执行"));
        if (execStatus.ldsoMismatch()) text += " · " + NativeTheme.t("安装包里的 glibc 加载器和工具包里的不是同一版，经加载器暂时用不了：先更新工具包");
        execNowView.setText(text); execNowView.setTextColor(execStatus.ldsoMismatch() ? theme.warnColor : theme.fgSub); execNowView.setVisibility(VISIBLE);
    }
    private void syncDirectOptionState() {
        boolean locked = execStatus.directDisabled();
        if (execSeg.getChildCount() > 0 && execSeg.getChildAt(0) instanceof ViewGroup track && track.getChildCount() > 1) {
            View direct = track.getChildAt(1); direct.setEnabled(!locked); direct.setAlpha(locked ? 0.38f : 1f);
        }
    }
    private void onExecModeSelected(String mode) {
        if (mode == null) return;
        if ("direct".equals(mode) && execStatus.directDisabled()) {
            execSeg.setSelected(execStatus.pref()); host.toast(NativeTheme.f("这个版本（targetSdk {0}）只能经加载器运行，不能切到直接执行", execStatus.targetSdk())); return;
        }
        if (mode.equals(execStatus.pref()) && execInFlight.get() == 0) return;
        int mySeq = execSeq.incrementAndGet(), visit = activeVisit; execInFlight.incrementAndGet();
        if (!submit(io, () -> {
            SettingsCoreClient.ExecModeResult res = SettingsCoreClient.setExecMode(appCtx, mode);
            mainHandler.post(() -> {
                if (destroyed) return;
                execInFlight.decrementAndGet();
                if (mySeq != execSeq.get()) return;
                if (!res.ok()) { paintExecMode(); toastIfVisible(visit, res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error()); return; }
                if (res.status() != null) execStatus = new SettingsDeviceModels.ExecModeStatus(res.status().pref(), execStatus.active(),
                    execStatus.must(), execStatus.targetSdk(), execStatus.ldso(), execStatus.pid() > 0L ? execStatus.pid() : res.status().pid(), true, execStatus.modes(), res.status().restarting(), res.status().note());
                paintExecMode(); host.onDataMutated("/api/exec-mode");
                if (host.isCatVisible("run", visit)) showConfirmDialog(NativeTheme.t("执行方式"),
                    NativeTheme.t("执行方式已保存。现在重启网关让它生效吗？打开的终端会断开。"), NativeTheme.t("确定"), () -> startRestartAndPoll(visit, execStatus.pid()), null);
            });
        })) execInFlight.decrementAndGet();
    }
    private void startRestartAndPoll(int visit, long oldPid) {
        cancelRestartPoll(); int myPoll = pollGen.get();
        if (destroyed) return;
        try {
            restartPollFuture = pollIo.submit(() -> {
                long basePid = oldPid;
                if (basePid <= 0L) {
                    SettingsCoreClient.ExecModeResult cur = SettingsCoreClient.fetchExecMode(appCtx);
                    if (destroyed || pollGen.get() != myPoll) return;
                    if (cur.ok() && cur.status() != null && cur.status().pid() > 0L) basePid = cur.status().pid();
                }
                SettingsCoreClient.OpResult rr = SettingsCoreClient.restartExecMode(appCtx);
                if (destroyed || pollGen.get() != myPoll) return;
                if (!rr.ok()) { mainHandler.post(() -> { toastIfVisible(visit, rr.message().isEmpty() ? NativeTheme.t("操作失败") : rr.message()); loadAll(visit); }); return; }
                mainHandler.post(() -> toastIfVisible(visit, NativeTheme.t("网关重启中…")));
                SettingsCoreClient.ExecModeResult polled = SettingsCoreClient.pollExecModeRestart(appCtx, basePid, 40, 750L);
                if (destroyed || pollGen.get() != myPoll) return;
                SettingsCoreClient.ExecModeResult latest = polled.ok() ? polled : SettingsCoreClient.fetchExecMode(appCtx);
                if (destroyed || pollGen.get() != myPoll) return;
                mainHandler.post(() -> { if (!destroyed && pollGen.get() == myPoll && host.isCatVisible("run", visit) && latest.ok() && latest.status() != null) { execStatus = latest.status(); paintExecMode(); } });
            });
        } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略重启轮询 */ }
    }
    private void cancelRestartPoll() { pollGen.incrementAndGet(); Future<?> f = restartPollFuture; restartPollFuture = null; if (f != null) f.cancel(true); }
    private void paintMemGuard() {
        SettingsDeviceModels.MemGuardConfig mg = settings.memGuard(); memSwitch.setChecked(mg.enabled(), false);
        if (!memWlInput.hasFocus()) memWlInput.setText(String.join("\n", mg.whitelist()));
    }
    private void onMemToggleChanged(boolean on) {
        if (on) {
            memSwitch.setChecked(false, false);
            showConfirmDialog(NativeTheme.t("内存管家"), NativeTheme.t("开启内存管家？\n\n开启后，清理时会停掉白名单以外的后台应用：它们要等你再打开、或被系统重新唤起才会恢复，这段时间可能收不到它们的消息。要一直收消息的应用（比如聊天软件）请加进白名单。"),
                NativeTheme.t("确定"), () -> { memSwitch.setChecked(true, false); saveMemGuard(Map.of("enabled", true), () -> setMemResult("ok", NativeTheme.t("✓ 已开启")), () -> memSwitch.setChecked(false, false)); }, () -> memSwitch.setChecked(false, false));
            return;
        }
        saveMemGuard(Map.of("enabled", false), () -> setMemResult("ok", NativeTheme.t("✓ 已关闭")), () -> memSwitch.setChecked(true, false));
    }
    private void onSaveWhitelist() {
        SettingsDeviceModels.WhitelistValidation v = SettingsDeviceModels.parseAndValidateWhitelist(memWlInput.getText() == null ? "" : memWlInput.getText().toString());
        if (!v.ok()) { setMemResult("err", NativeTheme.f("不是合法的包名：{0}", String.join(NativeTheme.t("、"), v.invalid()))); return; }
        memWlInput.clearFocus(); saveMemGuard(Map.of("whitelist", v.valid()), () -> setMemResult("ok", NativeTheme.f("✓ 白名单已保存（{0} 个）", v.valid().size())), null);
    }
    private void saveMemGuard(Map<String, Object> memPatch, Runnable onOk, Runnable onRevert) {
        int mySeq = memSeq.incrementAndGet(), visit = activeVisit; saveGen.incrementAndGet(); pendingSaves.incrementAndGet();
        submitIo(() -> {
            SettingsCoreClient.SettingsResult res; try { res = SettingsCoreClient.saveSettings(appCtx, Map.of("memGuard", memPatch)); } finally { pendingSaves.decrementAndGet(); }
            mainHandler.post(() -> {
                if (destroyed) return;
                boolean stale = mySeq != memSeq.get();
                if (res.ok() && res.settings() != null) { if (!stale) { settings = res.settings(); paintMemGuard(); if (onOk != null) onOk.run(); } host.onDataMutated("/api/settings"); }
                else { if (!stale && onRevert != null) onRevert.run(); if (host.isCatVisible("run", visit)) setMemResult("err", "✗ " + (res.error().isEmpty() ? NativeTheme.t("失败") : res.error())); }
            });
        });
    }
    private void onQueryMemStatus() {
        if (memStatusBusy) return;
        memStatusBusy = true; memStatusBtn.setEnabled(false); setMemResult("stat_busy", NativeTheme.t("正在统计…"));
        if (!submit(memIo, () -> {
            SettingsCoreClient.MemStatusResult res = SettingsCoreClient.fetchMemStatus(appCtx);
            mainHandler.post(() -> {
                if (destroyed) return;
                memStatusBusy = false; memStatusBtn.setEnabled(true);
                if (!res.ok() || res.status() == null) { setMemResult("err", "✗ " + (res.error().isEmpty() ? NativeTheme.t("失败") : res.error())); return; }
                SettingsDeviceModels.MemStatus st = res.status(); List<SettingsDeviceModels.MemAppEntry> stop = st.stoppableApps();
                List<String> names = new ArrayList<>(Math.min(8, stop.size()));
                for (int i = 0; i < Math.min(8, stop.size()); i++) names.add(stop.get(i).pkg());
                setMemResult("ok", NativeTheme.f("可用 {0} / 共 {1}。可停的后台应用 {2} 个，约占 {3}：{4}", SettingsDeviceModels.formatGb(st.availableBytes()),
                    SettingsDeviceModels.formatGb(st.totalBytes()), stop.size(), SettingsDeviceModels.formatGb(st.stoppablePssBytes()), String.join(NativeTheme.t("、"), names) + (stop.size() > 8 ? " …" : "")));
            });
        })) { memStatusBusy = false; memStatusBtn.setEnabled(true); }
    }
    private void onClearMem() {
        if (!memSwitch.isChecked()) { setMemResult("err", NativeTheme.t("先打开上面的开关")); return; }
        if (memClearing) return;
        memClearing = true; memClearBtn.setEnabled(false); int visit = activeVisit; setMemResult("clear_busy", NativeTheme.t("正在清理…"));
        if (!submit(memIo, () -> {
            SettingsCoreClient.MemClearOutcome out = SettingsCoreClient.clearMem(appCtx);
            mainHandler.post(() -> {
                if (destroyed) return;
                memClearing = false; memClearBtn.setEnabled(true);
                if (!out.ok() || out.result() == null) { String err = out.error().isEmpty() ? NativeTheme.t("失败") : out.error(); setMemResult("err", "✗ " + err); toastIfVisible(visit, err); return; }
                SettingsDeviceModels.MemClearResult r = out.result();
                String okMsg = !r.stopped().isEmpty() ? NativeTheme.f("✓ 停了 {0} 个，可用内存 {1} → {2}", r.stopped().size(), SettingsDeviceModels.formatGb(r.availableBefore()), SettingsDeviceModels.formatGb(r.availableAfter())) : (r.failed().isEmpty() ? NativeTheme.t("没有可停的后台应用") : "");
                String failMsg = r.failed().isEmpty() ? "" : NativeTheme.f("{0} 个没停下：{1}", r.failed().size(), firstEight(r.failed()));
                String text = !okMsg.isEmpty() && !failMsg.isEmpty() ? okMsg + "；" + failMsg : (!okMsg.isEmpty() ? okMsg : failMsg);
                setMemResult(r.failed().isEmpty() ? "ok" : "err", text); toastIfVisible(visit, text);
            });
        })) { memClearing = false; memClearBtn.setEnabled(true); }
    }
    private void setMemResult(String kind, String text) {
        memResultKind = kind == null ? "" : kind; memResultView.setText(text == null ? "" : text);
        memResultView.setVisibility(text == null || text.isEmpty() ? GONE : VISIBLE);
        styleTv(memResultView, theme, 12.5f, false, "ok".equals(memResultKind) ? theme.okColor : ("err".equals(memResultKind) ? theme.errColor : theme.fgMuted));
    }
    private void showConfirmDialog(String title, String bodyText, String okLabel, Runnable onOk, Runnable onCancel) {
        if (destroyed) return;
        dismissDialog();
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(getContext(), theme, title);
        confirmDialog = dlg; final boolean[] confirmed = { false };
        TextView tv = makeTv(getContext(), theme, 14f, false, theme.fgSub); tv.setLineSpacing(theme.dpF(3f), 1f); tv.setText(bodyText);
        dlg.body().addView(tv, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(okLabel, "primary", () -> { confirmed[0] = true; dlg.dismiss(); if (onOk != null) onOk.run(); });
        dlg.setOnDismiss(() -> { if (confirmDialog == dlg) confirmDialog = null; if (!confirmed[0] && onCancel != null) onCancel.run(); }); dlg.show();
    }

    private TextView smBtn(Context ctx, String var, Runnable cb) { return PageShellKit.StyledButton.makeButton(ctx, theme, "", var, true, cb); }
    private void dismissDialog() { if (confirmDialog != null && confirmDialog.isShowing()) confirmDialog.dismiss(); confirmDialog = null; }
    private void toastIfVisible(int visit, String msg) { if (!destroyed && host.isCatVisible("run", visit) && msg != null && !msg.isEmpty()) host.toast(msg); }
    private void submitIo(Runnable task) { submit(io, task); }
    private boolean submit(ExecutorService ex, Runnable task) { if (destroyed) return false; try { ex.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略异步任务 */ return false; } }
    private static ExecutorService daemonIo(String name) { return Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, name); th.setDaemon(true); return th; }); }
    private void styleInputBg(GradientDrawable bg, boolean focused) {
        SkinRules r = theme.tokens.rules; bg.setColor(SkinPageMetrics.inputBgColor(theme.tokens, theme.dark));
        bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(r.isSoftTonal() ? 12f : 9f)));
        int sw = theme.borderPx(focused ? 1.5f : (r.isHardEdge() ? 1.5f : (r.isSoftTonal() ? 0f : 1f)));
        bg.setStroke(sw, sw > 0 ? (focused ? theme.accent : (r.isHardEdge() ? theme.fg : theme.border)) : 0);
    }
    private void styleEditText(EditText et, NativeTheme t, GradientDrawable bg, boolean focused) {
        styleInputBg(bg, focused); et.setPadding(t.dp(10), t.dp(7), t.dp(10), t.dp(7)); et.setTextColor(t.fg); et.setHintTextColor(t.fgMuted);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(13.5f)); et.setTypeface(t.uiTypeface); FormControlsKit.applyAccentCursor(et, t);
    }
    private static Locale appLocale() {
        String code = NativeHostBridge.lang(); Locale loc = (code == null || code.isEmpty()) ? null : Locale.forLanguageTag(code);
        return (loc == null || loc.getLanguage().isEmpty()) ? Locale.getDefault() : loc;
    }
    private static String resolveVendorKey(SettingsDeviceModels.BgFreezeGuide fz) {
        if (fz != null && fz.vendorKey() != null && !"default".equals(fz.vendorKey())) return fz.vendorKey();
        String k = SettingsDeviceModels.detectVendorKey(Build.MANUFACTURER); return !"default".equals(k) ? k : SettingsDeviceModels.detectVendorKey(Build.BRAND);
    }
    private static String vendorGuideMarkup(String vk) {
        String k = BG_GUIDE_KEYS.get(vk); if (k != null) return NativeTheme.t(k);
        String lang = NativeHostBridge.lang();
        if (("samsung".equals(vk) || "meizu".equals(vk)) && lang != null && lang.startsWith("zh")) return SettingsDeviceModels.bgFreezeGuideText(vk);
        return NativeTheme.t("在系统设置里给 hachimia 允许后台运行、关闭电池优化、允许自启动（各家叫法不同）。");
    }
    private static CharSequence memDescriptionSpanned(NativeTheme t) {
        return FormControlsKit.RichInlineText.parse(t, NativeTheme.t("允许停止非白名单后台应用（需 Shizuku）") + "<br>"
            + NativeTheme.t("运行重负载命令（<code>cc-mem run -- 命令</code>）前清理后台应用；保留前台、分屏、常驻通知应用（代理/音乐）、桌面、输入法、无障碍、VPN、Shizuku 与白名单。"));
    }
    private static String firstEight(List<String> list) { return String.join(NativeTheme.t("、"), list.subList(0, Math.min(8, list.size()))) + (list.size() > 8 ? " …" : ""); }
    private static LinearLayout hRow(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private static View btnBar(Context ctx, int topPx, int gapPx, View... btns) {
        FlowWrapBar bar = new FlowWrapBar(ctx, gapPx, gapPx); bar.setPadding(0, topPx, 0, 0); bar.setLayoutParams(new LinearLayout.LayoutParams(MP, WC));
        for (View b : btns) bar.addView(b, new ViewGroup.LayoutParams(WC, WC)); return bar;
    }
    private static View withMargins(View v, int l, int t, int r, int b) { v.setLayoutParams(lp(MP, WC, l, t, r, b)); return v; }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p; }
    private static final class FlowWrapBar extends ViewGroup {
        private final int hGap, vGap;
        FlowWrapBar(Context ctx, int hGap, int vGap) { super(ctx); this.hGap = hGap; this.vGap = vGap; setClipChildren(false); setClipToPadding(false); }
        @Override protected void onMeasure(int ws, int hs) {
            int pl = getPaddingLeft(), pr = getPaddingRight(), pt = getPaddingTop(), pb = getPaddingBottom();
            int maxW = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, MeasureSpec.getSize(ws) - pl - pr);
            int cwSpec = maxW == Integer.MAX_VALUE ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) : MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST);
            int chSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), x = 0, y = 0, rowH = 0, usedW = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                c.measure(cwSpec, chSpec); int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + hGap + cw > maxW) { y += rowH + vGap; x = 0; rowH = 0; }
                x = (x > 0 ? x + hGap : 0) + cw; rowH = Math.max(rowH, ch); usedW = Math.max(usedW, x);
            }
            setMeasuredDimension(resolveSize(usedW + pl + pr, ws), resolveSize((rowH > 0 ? y + rowH : 0) + pt + pb, hs));
        }
        @Override protected void onLayout(boolean chg, int l, int t, int r, int b) {
            int pl = getPaddingLeft(), pr = getPaddingRight(), avail = Math.max(0, (r - l) - pl - pr), x = 0, y = getPaddingTop(), rowH = 0;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + hGap + cw > avail) { y += rowH + vGap; x = 0; rowH = 0; }
                int st = x > 0 ? x + hGap : 0, cl = rtl ? ((r - l) - pr - st - cw) : (pl + st);
                c.layout(cl, y, cl + cw, y + ch); x = st + cw; rowH = Math.max(rowH, ch);
            }
        }
    }
}
