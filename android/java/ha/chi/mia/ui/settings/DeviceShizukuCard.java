package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.model.SettingsDeviceModels.PrivAuditEntry;
import ha.chi.mia.ui.model.SettingsDeviceModels.PrivSetupState;
import ha.chi.mia.ui.model.SettingsDeviceModels.PrivStatus;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.net.SettingsCoreClient.PrivActionResult;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 设备与权限分类的 Shizuku（调试提权）卡片：状态胶囊、安装/激活/配对/授权轮询、保活与免确认开关、特权审计日志。 */
public final class DeviceShizukuCard extends LinearLayout {
    static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String SHIZUKU_DOWNLOAD_URL = "https://shizuku.rikka.app/download/";
    private static final int REQ_POLL_MAX = 10; private static final long REQ_POLL_MS = 1_500L;
    public interface Callbacks {
        int activeVisit(); boolean isVisible(int visit);
        boolean execStatusIo(Runnable task); boolean execActionIo(Runnable task);
        void showConfirm(String title, String body, String okLabel, Runnable onOk, Runnable onCancel); void toast(int visit, String msg);
    }

    private final Context appCtx; private final SettingsHost host; private final Callbacks cb;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final GradientDrawable cardBg = new GradientDrawable(), pairBoxBg = new GradientDrawable(), auditBoxBg = new GradientDrawable(), codeBg = new GradientDrawable(), portBg = new GradientDrawable();
    private final HardShadowDrawable hardBg = new HardShadowDrawable();
    private final TextView titleTv, descTv, stateTv, setupTv, pairTitleTv, pairSubmitBtn, auditSummaryTv, auditRefreshBtn, auditCloseBtn, kaResultTv, naResultTv;
    private final PageShellKit.StatusPill statusPill; private final CliVersionsDialog.FlowWrapBar actionsBar;
    private final LinearLayout pairBox, auditBox, togglesBox; private final RecyclerView auditList; private final AuditAdapter auditAdapter;
    private final View togglesDivider, autoDivider, kaDivider; private final EditText pairCodeEdit, pairPortEdit;
    private final FormControlsKit.SettingRow autoRow, kaRow, naRow; private final FormControlsKit.ToggleSwitch autoSwitch, kaSwitch, naSwitch;
    private final FormControlsKit.SegmentedBar naHoursSeg;
    private final AtomicInteger statusSeq = new AtomicInteger(0), statusPollGen = new AtomicInteger(0), reqPollGen = new AtomicInteger(0), auditSeq = new AtomicInteger(0);
    private NativeTheme theme; private PrivStatus status; private List<PrivAuditEntry> auditItems = List.of();
    private String stateKind = "", setupKind = "", kaResKind = "", naResKind = "", auditErr = "";
    private int noaskHours = 24, leaveGen;
    private boolean descExpanded, pairManualOpen, pairSubmitting, privOpBusy, codeFocused, portFocused, autoBusy, kaBusy, naBusy, naShowingUntil, auditExpanded, auditLoading, auditLoaded;
    private volatile boolean destroyed; private Runnable pendingStatusPoll, pendingReqPoll;

    public DeviceShizukuCard(Context ctx, NativeTheme theme, SettingsHost host, Callbacks cb) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host; this.cb = cb;
        setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false);

        LinearLayout head = hRow(ctx);
        titleTv = makeTv(ctx, theme, 15f, true, theme.fg); statusPill = new PageShellKit.StatusPill(ctx, theme, "neutral", NativeTheme.t("查询中…"), true);
        head.addView(titleTv, new LayoutParams(0, WC, 1f)); head.addView(statusPill, lp(WC, WC, theme.dp(8), 0, 0, 0)); addView(head, new LayoutParams(MP, WC));

        descTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted); descTv.setLineSpacing(theme.dpF(2f), 1f);
        descTv.setClickable(true); descTv.setOnClickListener(v -> { descExpanded = !descExpanded; syncDescClamp(); }); addView(descTv, lp(MP, WC, 0, theme.dp(6), 0, 0));
        stateTv = makeTv(ctx, theme, 13f, false, theme.fgSub); stateTv.setLineSpacing(theme.dpF(2f), 1f); addView(stateTv, lp(MP, WC, 0, theme.dp(8), 0, 0));
        setupTv = makeTv(ctx, theme, 12.5f, false, theme.warnColor); setupTv.setLineSpacing(theme.dpF(2f), 1f); setupTv.setVisibility(GONE); addView(setupTv, lp(MP, WC, 0, theme.dp(6), 0, 0));

        pairBox = vBox(ctx); pairBox.setVisibility(GONE); pairBox.setBackground(pairBoxBg);
        pairTitleTv = makeTv(ctx, theme, 12.5f, true, theme.fg); pairBox.addView(pairTitleTv, new LayoutParams(MP, WC));
        CliVersionsDialog.FlowWrapBar pairInputs = new CliVersionsDialog.FlowWrapBar(ctx, theme.dp(8), theme.dp(8));
        pairCodeEdit = makeNumInput(ctx, 6, codeBg, f -> { codeFocused = f; styleInputBg(this.theme, codeBg, f); }, this::onPairSubmit); pairCodeEdit.setMinWidth(theme.dp(116));
        pairPortEdit = makeNumInput(ctx, 5, portBg, f -> { portFocused = f; styleInputBg(this.theme, portBg, f); }, this::onPairSubmit); pairPortEdit.setMinWidth(theme.dp(116));
        pairSubmitBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "primary", true, this::onPairSubmit);
        pairInputs.addView(pairCodeEdit, new ViewGroup.LayoutParams(WC, WC)); pairInputs.addView(pairPortEdit, new ViewGroup.LayoutParams(WC, WC)); pairInputs.addView(pairSubmitBtn, new ViewGroup.LayoutParams(WC, WC));
        pairBox.addView(pairInputs, lp(MP, WC, 0, theme.dp(8), 0, 0)); addView(pairBox, lp(MP, WC, 0, theme.dp(8), 0, 0));
        actionsBar = new CliVersionsDialog.FlowWrapBar(ctx, theme.dp(8), theme.dp(8)); addView(actionsBar, lp(MP, WC, 0, theme.dp(10), 0, 0));

        auditBox = vBox(ctx); auditBox.setVisibility(GONE); auditBox.setBackground(auditBoxBg);
        LinearLayout auditHead = hRow(ctx); auditSummaryTv = makeTv(ctx, theme, 12f, false, theme.fgMuted);
        auditRefreshBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", true, this::loadAudit);
        auditCloseBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", true, () -> { auditExpanded = false; auditBox.setVisibility(GONE); });
        auditHead.addView(auditSummaryTv, new LayoutParams(0, WC, 1f)); auditHead.addView(auditRefreshBtn, lp(WC, WC, theme.dp(6), 0, 0, 0)); auditHead.addView(auditCloseBtn, lp(WC, WC, theme.dp(6), 0, 0, 0));
        auditList = new RecyclerView(ctx) { @Override protected void onMeasure(int ws, int hs) { super.onMeasure(ws, MeasureSpec.makeMeasureSpec(DeviceShizukuCard.this.theme.dp(300), MeasureSpec.AT_MOST)); } };
        auditList.setLayoutManager(new LinearLayoutManager(ctx)); auditList.setItemAnimator(null); auditList.setOverScrollMode(OVER_SCROLL_NEVER); auditList.setVisibility(GONE);
        auditAdapter = new AuditAdapter(theme); auditList.setAdapter(auditAdapter); attachNestedScrollGuard(auditList);
        auditBox.addView(auditHead, new LayoutParams(MP, WC)); auditBox.addView(auditList, lp(MP, WC, 0, theme.dp(6), 0, 0)); addView(auditBox, lp(MP, WC, 0, theme.dp(10), 0, 0));

        togglesBox = vBox(ctx); togglesBox.setVisibility(GONE);
        togglesDivider = makeDivider(ctx, theme); togglesBox.addView(togglesDivider, lp(MP, theme.borderPx(1f), 0, theme.dp(12), 0, 0));
        autoSwitch = new FormControlsKit.ToggleSwitch(ctx, theme); autoSwitch.setOnCheckedChange(this::onAutoToggle);
        autoRow = new FormControlsKit.SettingRow(ctx, theme, "", "", autoSwitch); autoDivider = makeDivider(ctx, theme);
        togglesBox.addView(autoRow, new LayoutParams(MP, WC)); togglesBox.addView(autoDivider, new LayoutParams(MP, theme.borderPx(1f)));
        kaSwitch = new FormControlsKit.ToggleSwitch(ctx, theme); kaSwitch.setOnCheckedChange(this::onKeepaliveToggle);
        kaRow = new FormControlsKit.SettingRow(ctx, theme, "", "", kaSwitch); kaRow.setClampDescription(true);
        kaResultTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted); kaResultTv.setVisibility(GONE); kaDivider = makeDivider(ctx, theme);
        togglesBox.addView(kaRow, new LayoutParams(MP, WC)); togglesBox.addView(kaResultTv, lp(MP, WC, 0, 0, 0, theme.dp(8))); togglesBox.addView(kaDivider, new LayoutParams(MP, theme.borderPx(1f)));
        LinearLayout naCtrl = vBox(ctx), naSwWrap = hRow(ctx); naSwWrap.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        naHoursSeg = new FormControlsKit.SegmentedBar(ctx, theme); naHoursSeg.setOnSelect(this::onNoaskHoursSelected);
        naSwitch = new FormControlsKit.ToggleSwitch(ctx, theme); naSwitch.setOnCheckedChange(this::onNoaskToggle);
        naSwWrap.addView(naSwitch, new LayoutParams(WC, WC)); naCtrl.addView(naHoursSeg, new LayoutParams(WC, WC)); naCtrl.addView(naSwWrap, lp(MP, WC, 0, theme.dp(8), 0, 0));
        naRow = new FormControlsKit.SettingRow(ctx, theme, "", "", naCtrl); naRow.setClampDescription(true);
        naResultTv = makeTv(ctx, theme, 12.5f, false, theme.fgMuted); naResultTv.setVisibility(GONE);
        togglesBox.addView(naRow, new LayoutParams(MP, WC)); togglesBox.addView(naResultTv, lp(MP, WC, 0, 0, 0, theme.dp(6))); addView(togglesBox, new LayoutParams(MP, WC));
        refreshTexts(); applyTheme(theme);
    }

    public void loadStatus(int visit) { loadStatus(visit, null); }
    public void loadStatus(int visit, Runnable afterApply) {
        if (destroyed) return;
        int mySeq = statusSeq.incrementAndGet();
        if (!cb.execStatusIo(() -> { SettingsCoreClient.PrivStatusResult res = SettingsCoreClient.fetchPrivStatus(appCtx); mainHandler.post(() -> {
            if (destroyed || mySeq != statusSeq.get() || !cb.isVisible(visit)) return;
            if (!res.ok() || res.status() == null) {
                if (status != null && !status.isUnsupported()) { if (afterApply != null) afterApply.run(); scheduleStatusPoll(2_000L, visit); return; }
                applyStatus(new PrivStatus("unreachable", false, false, false, false, -1, 0, false, false, 0L, "", false, false, -1, false, false, 0L, true, false, res.error(), PrivSetupState.IDLE, SettingsDeviceModels.BgFreezeGuide.NONE), visit);
                if (afterApply != null) afterApply.run(); return;
            }
            applyStatus(res.status(), visit); if (afterApply != null) afterApply.run();
        }); }) && afterApply != null) afterApply.run();
    }
    public void onLeave() { leaveGen++; stopPolling(); }
    public void stopPolling() {
        statusPollGen.incrementAndGet(); reqPollGen.incrementAndGet();
        if (pendingStatusPoll != null) { mainHandler.removeCallbacks(pendingStatusPoll); pendingStatusPoll = null; }
        if (pendingReqPoll != null) { mainHandler.removeCallbacks(pendingReqPoll); pendingReqPoll = null; }
    }
    public void destroy() { destroyed = true; leaveGen++; stopPolling(); mainHandler.removeCallbacksAndMessages(null); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); if (visibility != VISIBLE) stopPolling(); }
    @Override protected void onDetachedFromWindow() { stopPolling(); super.onDetachedFromWindow(); }
    public void onLanguageChanged() { refreshTexts(); if (status != null) renderStatus(status, cb.activeVisit()); auditAdapter.refreshStyle(theme); if (auditExpanded) renderAudit(); }

    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; PageShellKit.applyCardChrome(this, next, cardBg, hardBg, 14, 12);
        styleTv(titleTv, next, 15f, true, next.fg); statusPill.applyTheme(next);
        styleTv(descTv, next, 12.5f, false, next.fgMuted); descTv.setText(buildDescText(next)); syncDescClamp();
        styleTv(stateTv, next, 13f, false, colorForKind(next, stateKind, next.fgSub)); styleTv(setupTv, next, 12.5f, false, colorForKind(next, setupKind, next.warnColor));
        styleSubBox(pairBoxBg, next); pairBox.setPadding(next.dp(10), next.dp(10), next.dp(10), next.dp(10)); styleTv(pairTitleTv, next, 12.5f, true, next.fg);
        styleEditText(pairCodeEdit, next, codeBg, codeFocused); styleEditText(pairPortEdit, next, portBg, portFocused);
        PageShellKit.StyledButton.styleButton(pairSubmitBtn, next, "primary", true);
        styleSubBox(auditBoxBg, next); auditBox.setPadding(next.dp(10), next.dp(10), next.dp(10), next.dp(10)); styleTv(auditSummaryTv, next, 12f, false, next.fgMuted);
        PageShellKit.StyledButton.styleButton(auditRefreshBtn, next, "ghost", true); PageShellKit.StyledButton.styleButton(auditCloseBtn, next, "ghost", true);
        for (View d : new View[] { togglesDivider, autoDivider, kaDivider }) { d.setBackgroundColor(next.divider); ViewGroup.LayoutParams p = d.getLayoutParams(); if (p != null) p.height = next.borderPx(1f); }
        autoRow.applyTheme(next); autoSwitch.applyTheme(next);
        kaRow.applyTheme(next); kaSwitch.applyTheme(next); styleTv(kaResultTv, next, 12.5f, false, colorForKind(next, kaResKind, next.fgMuted));
        naRow.applyTheme(next); naHoursSeg.applyTheme(next); naSwitch.applyTheme(next); styleTv(naResultTv, next, 12.5f, false, colorForKind(next, naResKind, next.fgMuted));
        auditAdapter.refreshStyle(next); if (status != null) renderActions(status);
        if (auditExpanded) renderAudit();
    }

    private void refreshTexts() {
        titleTv.setText(NativeTheme.t("Shizuku（调试提权）")); descTv.setText(buildDescText(theme)); syncDescClamp();
        if (status == null) { statusPill.setStatus("neutral", NativeTheme.t("查询中…")); stateTv.setText(NativeTheme.t("查询中…")); }
        pairTitleTv.setText(NativeTheme.t("Shizuku 无线调试配对")); pairCodeEdit.setHint(NativeTheme.t("6 位配对码")); pairPortEdit.setHint(NativeTheme.t("端口（配对框里）")); pairSubmitBtn.setText(NativeTheme.t("配对"));
        auditRefreshBtn.setText(NativeTheme.t("刷新")); auditCloseBtn.setText(NativeTheme.t("收起"));
        autoRow.setTitle(NativeTheme.t("重启手机后自动重新激活（需连着 Wi‑Fi；会在开机时启动 hachimia 后台服务）"));
        kaRow.setTitle(NativeTheme.t("后台保活增强")); kaRow.setDescription(NativeTheme.t("后台保活增强：放宽安卓的“幽灵进程”上限（防止并行编译时子进程被系统杀掉）、加入电池白名单、允许后台运行"));
        naRow.setTitle(NativeTheme.t("特权命令不再逐条确认")); naRow.setDescription(NativeTheme.t("特权命令不再逐条确认（风险自负）：限期内免弹窗直接执行 Shizuku 命令；涉及本应用与 Shizuku 自身仍尽量拦截，但无法拦住所有绕过写法。单会话放行可在确认框勾选"));
        naHoursSeg.setOptions(new String[] { "1", "4", "24", "72", "168" }, new String[] { NativeTheme.t("1 小时"), NativeTheme.t("4 小时"), NativeTheme.t("1 天"), NativeTheme.t("3 天"), NativeTheme.t("7 天") });
        naHoursSeg.setSelected(String.valueOf(noaskHours));
    }

    private void applyStatus(PrivStatus st, int visit) {
        status = st;
        if (st.isOk()) { if (st.paired()) pairManualOpen = false; reqPollGen.incrementAndGet(); if (pendingReqPoll != null) { mainHandler.removeCallbacks(pendingReqPoll); pendingReqPoll = null; } }
        renderStatus(st, visit); statusPollGen.incrementAndGet();
        if (pendingStatusPoll != null) { mainHandler.removeCallbacks(pendingStatusPoll); pendingStatusPoll = null; }
        if (!st.isUnsupported() && (st.isSetupBusy() || "unreachable".equals(st.state()))) scheduleStatusPoll(st.isSetupBusy() ? 1_500L : 2_000L, visit);
    }

    private void renderStatus(PrivStatus st, int visit) {
        boolean busy = st.isSetupBusy(), warnState = "no_permission".equals(st.state()) || "not_running".equals(st.state()) || "not_installed".equals(st.state());
        statusPill.setStatus(st.isUnsupported() ? "neutral" : (busy ? "warn" : (st.isOk() ? "ok" : (warnState ? "warn" : "err"))),
            NativeTheme.t(st.isUnsupported() ? "不可用" : (busy ? "进行中…" : (st.isOk() ? "已就绪" : switch (st.state()) { case "no_permission" -> "未授权"; case "not_running" -> "未运行"; case "not_installed" -> "未安装"; case "unreachable" -> "连不上"; default -> "状态未知"; }))));
        if (st.isOk()) {
            stateKind = "ok"; String who = st.uid() == 0 ? "root" : (st.uid() == 2000 ? "shell" : "uid " + st.uid());
            stateTv.setText(NativeTheme.f("✓ 已就绪 · 以 {0} 身份执行", who) + (st.sui() ? " · Sui" : (st.version() > 0 ? " · Shizuku v" + st.version() : "")));
        } else if (st.isUnsupported()) { stateKind = ""; stateTv.setText(NativeTheme.t("不可用")); }
        else {
            stateKind = warnState ? "warn" : "err";
            String base = switch (st.state()) {
                case "not_installed" -> NativeTheme.t("没装 Shizuku");
                case "not_running" -> NativeTheme.t("Shizuku 已安装，但服务没在运行（重启手机后需要在 Shizuku 里重新启动）");
                case "no_permission" -> NativeTheme.t("Shizuku 在运行，还没授权给 hachimia");
                case "unreachable" -> NativeTheme.t("连不上应用的后台服务") + (st.message().isEmpty() ? "" : "（" + st.message() + "）");
                default -> st.message().isEmpty() ? NativeTheme.t("状态未知") : st.message();
            };
            stateTv.setText(base + ("denied".equals(st.lastPermission()) ? NativeTheme.t("（上次被拒绝了）") : ""));
        }
        stateTv.setTextColor(colorForKind(theme, stateKind, theme.fgSub));

        PrivSetupState su = st.setup(); String sKind = "", sText = "";
        if (!su.message().isEmpty() && !(st.isOk() && !"done".equals(su.phase()))) {
            sKind = "error".equals(su.phase()) ? "err" : ("done".equals(su.phase()) ? "ok" : "warn");
            sText = su.message() + ("downloading".equals(su.phase()) && su.total() > 0L ? "（" + fmtSize(su.done()) + " / " + fmtSize(su.total()) + "）" : "");
        }
        if (st.needsPairing()) { sKind = "warn"; sText = NativeTheme.t(st.pairOk() == 0 ? "无线调试里 hachimia 的配对已被取消：现在还能用，但重启手机后没法自动激活。" : "Shizuku 不是由 hachimia 激活的：重启手机后 hachimia 没法自动激活它。配对一次即可。"); }
        if (st.bootMissed() && !isBootAcked(st.bootAtMin())) { sKind = "warn"; sText = NativeTheme.t("这次开机系统没通知 hachimia（被系统的「自启动」管理拦了），所以开机没能自动激活；打开 hachimia 时会补上。") + NativeTheme.t("想开机就激活：在应用详情里允许 hachimia 自启动 / 后台启动，下次开机生效。"); }
        if (st.dev() && !st.isOk()) { sKind = "warn"; sText = NativeTheme.t("在 Shizuku 应用里启动服务（建议开「开机启动（无线调试）」），并确认已授权给本应用。") + (st.message().isEmpty() ? "" : "（" + st.message() + "）"); }
        setupKind = sKind; setupTv.setText(sText); setupTv.setTextColor(colorForKind(theme, sKind, theme.warnColor)); setupTv.setVisibility(sText.isEmpty() ? GONE : VISIBLE);
        pairBox.setVisibility(!st.isUnsupported() && !st.dev() && ("pairing".equals(su.phase()) || pairManualOpen) ? VISIBLE : GONE); pairSubmitBtn.setEnabled(!pairSubmitting); renderActions(st);
        boolean supported = !st.isUnsupported() && !st.dev(); togglesBox.setVisibility(supported ? VISIBLE : GONE);
        if (supported) {
            boolean showAuto = st.wireless() && st.paired(), ok = st.isOk();
            autoRow.setVisibility(showAuto ? VISIBLE : GONE); autoDivider.setVisibility(showAuto ? VISIBLE : GONE); autoSwitch.setChecked(st.autostart(), false); autoSwitch.setEnabled(!autoBusy);
            kaRow.setAlpha(ok ? 1f : 0.45f); kaSwitch.setChecked(st.keepalive(), false); kaSwitch.setEnabled(ok && !kaBusy);
            naRow.setAlpha(ok ? 1f : 0.45f); naSwitch.setChecked(st.noask(), false); naSwitch.setEnabled(ok && !naBusy); syncNoaskHoursEnabled();
            if (st.noask() && st.noaskUntilMs() > 0L) { setResTv(naResultTv, "warn", NativeTheme.f("已打开，{0} 自动关闭", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, appLocale()).format(new Date(st.noaskUntilMs()))), false); naShowingUntil = true; }
            else if (naShowingUntil) { setResTv(naResultTv, "", "", false); naShowingUntil = false; }
        }
        if (visit > 0 && st.isUnsupported()) auditBox.setVisibility(GONE);
    }

    private void renderActions(PrivStatus st) {
        actionsBar.removeAllViews(); boolean busy = st.isSetupBusy(), wl = st.wireless();
        if (!st.dev() && !st.isUnsupported()) {
            if (st.needsPairing()) addActBtn(NativeTheme.t(st.pairOk() == 0 ? "重新配对" : "配对"), "primary", true, () -> runPrivOp("/api/app/shz_repair", Map.of(), 500L));
            if ("not_installed".equals(st.state())) {
                addActBtn(NativeTheme.t("一键安装并激活"), "primary", !busy, () -> runPrivOp("/api/app/shz_activate", Map.of(), 500L));
                addActBtn(NativeTheme.t("安装"), "ghost", !busy, () -> runPrivOp("/api/app/shz_install", Map.of(), 500L));
                addActBtn(NativeTheme.t("手动下载") + " ↗", "ghost", true, () -> { if (host != null) host.openExternalUrl(SHIZUKU_DOWNLOAD_URL); });
            } else if ("not_running".equals(st.state())) {
                if (wl) addActBtn(NativeTheme.t("一键激活（无线调试）"), "primary", !busy, () -> runPrivOp("/api/app/shz_activate", Map.of(), 500L));
                addActBtn(NativeTheme.t("打开 Shizuku"), "ghost", true, () -> runPrivOp("/api/priv/open", Map.of(), 0L));
            } else if ("no_permission".equals(st.state())) addActBtn(NativeTheme.t("授权给 hachimia"), "primary", true, this::onRequestPermission);
            if (st.bootMissed() && !isBootAcked(st.bootAtMin())) {
                addActBtn(NativeTheme.t("去允许自启动"), "ghost", true, this::openAppSettings);
                if (st.bootAtMin() > 0L) {
                    TextView ack = addActBtn(NativeTheme.t("已允许，下次开机再看"), "ghost", true, null);
                    ack.setOnClickListener(v -> { UiPrefsStore.putString(appCtx, "cc.bootAck", String.valueOf(st.bootAtMin())); setupKind = ""; setupTv.setText(NativeTheme.t("好的，下次开机后再检查。")); setupTv.setTextColor(theme.fgMuted); setupTv.setVisibility(VISIBLE); ack.setEnabled(false); ack.setAlpha(0.45f); });
                }
            } else addActBtn(NativeTheme.t("去系统设置"), "ghost", true, this::openAppSettings);
            if (wl && !"not_installed".equals(st.state())) addActBtn(NativeTheme.t(pairBox.getVisibility() == VISIBLE ? "收起" : "Shizuku 无线调试配对"), "ghost", true, () -> { pairManualOpen = !pairManualOpen; pairBox.setVisibility(("pairing".equals(st.setup().phase()) || pairManualOpen) ? VISIBLE : GONE); renderActions(st); });
        }
        addActBtn(NativeTheme.t("刷新"), "ghost", true, () -> loadStatus(cb.activeVisit()));
        if (!st.dev() && !st.isUnsupported()) addActBtn(NativeTheme.t("特权命令记录"), "ghost", true, this::toggleAudit);
    }

    private TextView addActBtn(String label, String variant, boolean enabled, Runnable onClick) {
        TextView b = PageShellKit.StyledButton.makeButton(getContext(), theme, label, variant, true, onClick);
        b.setEnabled(enabled); b.setAlpha(enabled ? 1f : 0.45f); actionsBar.addView(b, new ViewGroup.LayoutParams(WC, WC)); return b;
    }
    private boolean postPriv(String ep, Map<String, Object> body, Consumer<PrivActionResult> onDone) {
        return cb.execActionIo(() -> { PrivActionResult r = SettingsCoreClient.privAction(appCtx, ep, body); mainHandler.post(() -> { if (!destroyed) onDone.accept(r); }); });
    }
    private void runPrivOp(String ep, Map<String, Object> body, long pollMs) {
        if (privOpBusy) return;
        int lGen = leaveGen; privOpBusy = true;
        if (!postPriv(ep, body, r -> { privOpBusy = false; if (lGen != leaveGen) return; int v = cb.activeVisit(); if (!r.ok()) cb.toast(v, NativeTheme.f("操作失败：{0}", r.message().isEmpty() ? "?" : r.message())); if (pollMs > 0L) scheduleStatusPoll(pollMs, v); else loadStatus(v); })) privOpBusy = false;
    }
    private void openAppSettings() { int visit = cb.activeVisit(); cb.execActionIo(() -> { SettingsCoreClient.OpResult r = SettingsCoreClient.openAppSettings(appCtx); if (!r.ok()) mainHandler.post(() -> cb.toast(visit, NativeTheme.f("操作失败：{0}", r.message().isEmpty() ? "?" : r.message()))); }); }
    private void onRequestPermission() {
        int visit = cb.activeVisit(), myGen = reqPollGen.incrementAndGet();
        if (pendingReqPoll != null) { mainHandler.removeCallbacks(pendingReqPoll); pendingReqPoll = null; }
        postPriv("/api/priv/request", Map.of(), r -> { if (reqPollGen.get() == myGen && cb.isVisible(visit)) { cb.toast(visit, r.message().isEmpty() ? NativeTheme.t("已请求") : r.message()); scheduleReqPollStep(myGen, visit, 0); } });
    }
    private void scheduleReqPollStep(int myGen, int visit, int attempt) {
        if (destroyed || attempt >= REQ_POLL_MAX || reqPollGen.get() != myGen || !cb.isVisible(visit)) return;
        pendingReqPoll = () -> {
            pendingReqPoll = null; if (destroyed || reqPollGen.get() != myGen || !cb.isVisible(visit)) return;
            cb.execStatusIo(() -> { SettingsCoreClient.PrivStatusResult res = SettingsCoreClient.fetchPrivStatus(appCtx); mainHandler.post(() -> { if (destroyed || reqPollGen.get() != myGen || !cb.isVisible(visit)) return; if (res.ok() && res.status() != null) { applyStatus(res.status(), visit); if (res.status().isOk()) return; } scheduleReqPollStep(myGen, visit, attempt + 1); }); });
        };
        mainHandler.postDelayed(pendingReqPoll, REQ_POLL_MS);
    }
    private void scheduleStatusPoll(long delayMs, int visit) {
        if (destroyed || !cb.isVisible(visit)) return;
        int myGen = statusPollGen.incrementAndGet(); if (pendingStatusPoll != null) mainHandler.removeCallbacks(pendingStatusPoll);
        pendingStatusPoll = () -> { pendingStatusPoll = null; if (!destroyed && statusPollGen.get() == myGen && cb.isVisible(visit)) loadStatus(visit); };
        mainHandler.postDelayed(pendingStatusPoll, delayMs);
    }
    private void onPairSubmit() {
        if (pairSubmitting) return;
        int visit = cb.activeVisit(); String code = digitsOnly(pairCodeEdit.getText()), port = digitsOnly(pairPortEdit.getText());
        if (code.length() != 6) { cb.toast(visit, NativeTheme.t("配对码是 6 位数字")); return; }
        if (port.length() < 4) { cb.toast(visit, NativeTheme.t("把配对框里的端口也填上（冒号后面那串数字）")); return; }
        pairSubmitting = true; pairSubmitBtn.setEnabled(false); pairCodeEdit.setText(""); pairCodeEdit.clearFocus(); pairPortEdit.clearFocus();
        if (!postPriv("/api/app/shz_pair", Map.of("code", code + " " + port), r -> { pairSubmitting = false; pairSubmitBtn.setEnabled(true); if (!r.ok()) cb.toast(visit, r.message().isEmpty() ? NativeTheme.t("失败") : r.message()); scheduleStatusPoll(500L, visit); })) { pairSubmitting = false; pairSubmitBtn.setEnabled(true); }
    }
    private void onAutoToggle(boolean checked) {
        if (autoBusy) return;
        int lGen = leaveGen; autoBusy = true; autoSwitch.setEnabled(false);
        if (!postPriv("/api/app/shz_autostart", Map.of("enable", checked), r -> { autoBusy = false; autoSwitch.setEnabled(true); if (lGen != leaveGen) return; int v = cb.activeVisit(); if (!r.ok()) { autoSwitch.setChecked(!checked, false); if (!r.message().isEmpty()) cb.toast(v, r.message()); } scheduleStatusPoll(300L, v); })) { autoBusy = false; autoSwitch.setEnabled(true); }
    }
    private void onKeepaliveToggle(boolean on) {
        if (kaBusy) return;
        if (on) { kaSwitch.setChecked(false, false); cb.showConfirm(NativeTheme.t("后台保活增强"), NativeTheme.t("开启后台保活增强？\n\n会改几项系统设置：幽灵进程上限（影响所有应用）、本应用的电池白名单与后台运行限制。关掉开关会恢复前两项。"), NativeTheme.t("确定"), () -> { kaSwitch.setChecked(true, false); runKeepalive(true); }, () -> kaSwitch.setChecked(false, false)); return; }
        runKeepalive(false);
    }
    private void runKeepalive(boolean on) {
        int lGen = leaveGen; kaBusy = true; kaSwitch.setEnabled(false); setResTv(kaResultTv, "", NativeTheme.t(on ? "正在应用…" : "正在恢复…"), true);
        if (!postPriv("/api/priv/keepalive", Map.of("enable", on), r -> {
            kaBusy = false; if (lGen != leaveGen) return;
            String msg = r.ok() ? (on ? NativeTheme.t("✓ 已应用") + (r.phantom().isEmpty() ? "" : NativeTheme.f("（幽灵进程上限 {0}）", r.phantom())) : NativeTheme.t("✓ 已恢复")) : "✗ " + (r.message().isEmpty() ? NativeTheme.t("失败") : r.message());
            setResTv(kaResultTv, r.ok() ? "ok" : "err", msg, true); kaSwitch.setEnabled(status != null && status.isOk());
            if (on && !r.ok()) kaSwitch.setChecked(false, false);
            Runnable after = (!on && !r.ok()) ? () -> { if (lGen == leaveGen) kaSwitch.setChecked(true, false); } : null;
            int v = cb.activeVisit(); if (cb.isVisible(v)) loadStatus(v, after); else if (after != null) after.run();
        })) { kaBusy = false; kaSwitch.setEnabled(status != null && status.isOk()); if (on) kaSwitch.setChecked(false, false); }
    }
    private void onNoaskHoursSelected(String id) {
        if (status == null || !status.isOk() || status.noask() || naBusy) { naHoursSeg.setSelected(String.valueOf(noaskHours)); return; }
        try { noaskHours = SettingsDeviceModels.normalizeNoaskHours(Integer.parseInt(id)); } catch (NumberFormatException ignored) { /* 忽略非数字时长选项 */ }
    }
    private void onNoaskToggle(boolean on) {
        if (naBusy) return;
        int lGen = leaveGen, hours = SettingsDeviceModels.normalizeNoaskHours(noaskHours);
        naBusy = true; naSwitch.setEnabled(false); syncNoaskHoursEnabled(); setResTv(naResultTv, "", NativeTheme.t(on ? "请在弹出的说明里确认…" : "正在关闭…"), false);
        if (!postPriv("/api/priv/noask", Map.of("enable", on, "hours", hours), r -> {
            naBusy = false; naShowingUntil = false; if (lGen != leaveGen) return;
            setResTv(naResultTv, r.ok() ? (on ? "warn" : "ok") : "err", r.ok() ? NativeTheme.t(on ? "已打开：特权命令不再逐条确认" : "✓ 已关闭，恢复逐条确认") : "✗ " + (r.message().isEmpty() ? NativeTheme.t("失败") : r.message()), false);
            naSwitch.setEnabled(status != null && status.isOk()); syncNoaskHoursEnabled(); if (!r.ok()) naSwitch.setChecked(!on, false);
            int v = cb.activeVisit(); if (cb.isVisible(v)) loadStatus(v);
        })) { naBusy = false; naSwitch.setEnabled(status != null && status.isOk()); syncNoaskHoursEnabled(); }
    }

    private void toggleAudit() { auditExpanded = !auditExpanded; auditBox.setVisibility(auditExpanded ? VISIBLE : GONE); if (auditExpanded) loadAudit(); }
    private void loadAudit() {
        int visit = cb.activeVisit(), mySeq = auditSeq.incrementAndGet(); auditLoading = true; auditErr = ""; renderAudit();
        cb.execStatusIo(() -> { SettingsCoreClient.PrivAuditResult r = SettingsCoreClient.fetchPrivAudit(appCtx); mainHandler.post(() -> {
            if (destroyed || mySeq != auditSeq.get() || !cb.isVisible(visit)) return;
            auditLoading = false; auditLoaded = true;
            if (!r.ok() || r.data() == null) { auditErr = r.error().isEmpty() ? NativeTheme.t("读取失败") : r.error(); auditItems = List.of(); } else { auditErr = ""; auditItems = r.data().items(); }
            if (auditExpanded) renderAudit();
        }); });
    }
    private void renderAudit() {
        if (auditLoading && !auditLoaded) { auditSummaryTv.setText(NativeTheme.t("加载中…")); auditList.setVisibility(GONE); auditAdapter.submitList(null); return; }
        if (!auditErr.isEmpty()) { auditSummaryTv.setText(auditErr); auditList.setVisibility(GONE); auditAdapter.submitList(null); return; }
        if (auditItems.isEmpty()) { auditSummaryTv.setText(NativeTheme.t("还没有经 priv 执行过命令")); auditList.setVisibility(GONE); auditAdapter.submitList(null); return; }
        int count = Math.min(SettingsDeviceModels.MAX_AUDIT_ENTRIES, auditItems.size());
        auditSummaryTv.setText(NativeTheme.f("最近 {0} 条（最新的在前）。只记在本机，不上传。", count));
        auditList.setVisibility(VISIBLE); auditAdapter.submitList(new ArrayList<>(count == auditItems.size() ? auditItems : auditItems.subList(0, count)));
    }

    private void syncDescClamp() { descTv.setMaxLines(descExpanded ? Integer.MAX_VALUE : 2); descTv.setEllipsize(descExpanded ? null : TextUtils.TruncateAt.END); }
    private void syncNoaskHoursEnabled() { setSegEnabled(naHoursSeg, status != null && status.isOk() && !status.noask() && !naBusy); }
    private void setResTv(TextView tv, String kind, String text, boolean isKa) { if (isKa) kaResKind = kind; else naResKind = kind; tv.setText(text == null ? "" : text); tv.setVisibility(text == null || text.isEmpty() ? GONE : VISIBLE); tv.setTextColor(colorForKind(theme, kind, theme.fgMuted)); }
    private boolean isBootAcked(long bootAt) { if (bootAt <= 0L) return false; try { return Math.abs(bootAt - Long.parseLong(UiPrefsStore.getString(appCtx, "cc.bootAck", "").trim())) <= 1L; } catch (NumberFormatException ignored) { /* 忽略空或格式错误的 bootAck 值 */ return false; } }
    private static CharSequence buildDescText(NativeTheme t) {
        return FormControlsKit.RichInlineText.parse(t,
            NativeTheme.t("开启后，终端里可用 <code>priv '命令'</code> 以 shell 身份执行（pm / am / settings / dumpsys / logcat / screencap…），Antigravity 也会用它。 没有 Shizuku 时基础开发功能照常，只是这些调试能力用不了。")
            + "<br>" + NativeTheme.t("荣耀 / 华为等系统会冻住后台的 Shizuku、拖慢激活：到系统应用管理 → Shizuku 里打开「忽略电池优化」防冻。"));
    }
    private static String fmtSize(long bytes) { return bytes <= 0L ? "0 MB" : (bytes >= (1L << 20) ? String.format(appLocale(), "%.1f MB", bytes / 1048576.0) : String.format(appLocale(), "%.0f KB", bytes / 1024.0)); }
    private static String digitsOnly(CharSequence cs) { StringBuilder sb = new StringBuilder(); if (cs != null) for (int i = 0; i < cs.length(); i++) { char c = cs.charAt(i); if (c >= '0' && c <= '9') sb.append(c); } return sb.toString(); }
    private static int colorForKind(NativeTheme t, String k, int fb) { return "ok".equals(k) ? t.okColor : ("warn".equals(k) ? t.warnColor : ("err".equals(k) ? t.errColor : fb)); }
    private static void styleSubBox(GradientDrawable gd, NativeTheme t) { SkinRules r = t.tokens.rules; gd.setColor(t.tokens.bg2); gd.setCornerRadius(t.dpF(r.cornerOrZeroDp(10f))); int sw = t.borderPx(r.isHardEdge() ? 1.5f : (r.isSoftTonal() ? 0f : 1f)); gd.setStroke(sw, sw > 0 ? (r.isHardEdge() ? t.fg : t.border) : 0); }

    static EditText makeNumInput(Context ctx, int maxLen, GradientDrawable bg, Consumer<Boolean> onFocus, Runnable onDone) {
        EditText et = new EditText(ctx); et.setSingleLine(true); et.setIncludeFontPadding(false); et.setInputType(InputType.TYPE_CLASS_NUMBER); et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        if (maxLen > 0) et.setFilters(new InputFilter[] { new InputFilter.LengthFilter(maxLen) });
        et.setBackground(bg); et.setOnFocusChangeListener((v, f) -> onFocus.accept(f));
        et.setOnEditorActionListener((v, act, ev) -> { if (act != EditorInfo.IME_ACTION_DONE) return false; onDone.run(); return true; }); return et;
    }
    static void styleInputBg(NativeTheme t, GradientDrawable bg, boolean focused) {
        SkinRules r = t.tokens.rules; bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(r.isSoftTonal() ? 12f : 9f)));
        int sw = t.borderPx(focused ? 1.5f : (r.isHardEdge() ? 1.5f : (r.isSoftTonal() ? 0f : 1f))); bg.setStroke(sw, sw > 0 ? (focused ? t.accent : (r.isHardEdge() ? t.fg : t.border)) : 0);
    }
    static void styleEditText(EditText et, NativeTheme t, GradientDrawable bg, boolean focused) {
        styleInputBg(t, bg, focused); et.setPadding(t.dp(10), t.dp(7), t.dp(10), t.dp(7)); et.setTextColor(t.fg); et.setHintTextColor(t.fgMuted);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(13.5f)); et.setTypeface(t.uiTypeface); FormControlsKit.applyAccentCursor(et, t);
    }
    static void setSegEnabled(FormControlsKit.SegmentedBar seg, boolean enabled) {
        seg.setAlpha(enabled ? 1f : 0.45f);
        if (seg.getChildCount() > 0 && seg.getChildAt(0) instanceof ViewGroup tr) for (int i = 0; i < tr.getChildCount(); i++) tr.getChildAt(i).setEnabled(enabled);
    }
    static Locale appLocale() { String c = NativeHostBridge.lang(); Locale l = (c == null || c.isEmpty()) ? null : Locale.forLanguageTag(c); return (l == null || l.getLanguage().isEmpty()) ? Locale.getDefault() : l; }
    static View makeDivider(Context ctx, NativeTheme t) { View d = new View(ctx); d.setBackgroundColor(t.divider); return d; }
    static LinearLayout vBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(VERTICAL); return l; }
    static LinearLayout hRow(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv; }
    static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    static LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) { LayoutParams p = new LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p; }

    private static void attachNestedScrollGuard(RecyclerView rv) {
        rv.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            private float lx, ly;
            @Override public boolean onInterceptTouchEvent(@NonNull RecyclerView v, @NonNull MotionEvent e) {
                ViewParent p = v.getParent(); if (p == null) return false;
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) { lx = e.getX(); ly = e.getY(); if (v.canScrollVertically(-1) || v.canScrollVertically(1)) p.requestDisallowInterceptTouchEvent(true); }
                else if (a == MotionEvent.ACTION_MOVE) { float dx = e.getX() - lx, dy = e.getY() - ly; lx = e.getX(); ly = e.getY(); if (Math.abs(dy) >= Math.abs(dx)) p.requestDisallowInterceptTouchEvent(dy < 0f ? v.canScrollVertically(1) : (dy > 0f ? v.canScrollVertically(-1) : (v.canScrollVertically(-1) || v.canScrollVertically(1)))); }
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) p.requestDisallowInterceptTouchEvent(false);
                return false;
            }
        });
    }
    private static final class AuditAdapter extends RecyclerView.Adapter<AuditVH> {
        private static final DiffUtil.ItemCallback<PrivAuditEntry> DIFF = new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull PrivAuditEntry a, @NonNull PrivAuditEntry b) { return a.timeMs() == b.timeMs() && a.by().equals(b.by()) && a.cmd().equals(b.cmd()); }
            @Override public boolean areContentsTheSame(@NonNull PrivAuditEntry a, @NonNull PrivAuditEntry b) { return a.equals(b); }
        };
        private final AsyncListDiffer<PrivAuditEntry> differ = new AsyncListDiffer<>(this, DIFF);
        private NativeTheme theme; private SimpleDateFormat fmt; private Locale fmtLoc;
        AuditAdapter(NativeTheme t) { this.theme = t; }
        void submitList(List<PrivAuditEntry> items) { differ.submitList(items == null || items.isEmpty() ? null : items); }
        void refreshStyle(NativeTheme t) { if (t != null) theme = t; fmt = null; int n = getItemCount(); if (n > 0) notifyItemRangeChanged(0, n); }
        @Override public int getItemCount() { return differ.getCurrentList().size(); }
        @NonNull @Override public AuditVH onCreateViewHolder(@NonNull ViewGroup parent, int vt) { return new AuditVH(parent.getContext(), theme); }
        @Override public void onBindViewHolder(@NonNull AuditVH h, int pos) { Locale loc = appLocale(); if (fmt == null || !loc.equals(fmtLoc)) { fmtLoc = loc; fmt = new SimpleDateFormat("MM-dd HH:mm:ss", loc); } h.bind(differ.getCurrentList().get(pos), pos, theme, fmt, loc); }
    }
    private static final class AuditVH extends RecyclerView.ViewHolder {
        private final View divider; private final TextView metaTv, cmdTv; private final PageShellKit.StatusPill rcPill;
        AuditVH(Context ctx, NativeTheme t) {
            super(vBox(ctx)); LinearLayout root = (LinearLayout) itemView; root.setLayoutParams(new RecyclerView.LayoutParams(MP, WC));
            divider = makeDivider(ctx, t); root.addView(divider, lp(MP, t.borderPx(1f), 0, t.dp(6), 0, t.dp(6)));
            LinearLayout meta = hRow(ctx); metaTv = makeTv(ctx, t, 11.5f, false, t.fgMuted); rcPill = new PageShellKit.StatusPill(ctx, t, "ok", "", false);
            meta.addView(metaTv, new LayoutParams(0, WC, 1f)); meta.addView(rcPill, lp(WC, WC, t.dp(6), 0, 0, 0));
            cmdTv = makeTv(ctx, t, 12f, false, t.fg); cmdTv.setTypeface(t.monoTypeface);
            root.addView(meta, new LayoutParams(MP, WC)); root.addView(cmdTv, lp(MP, WC, 0, t.dp(2), 0, 0));
        }
        void bind(PrivAuditEntry e, int pos, NativeTheme t, SimpleDateFormat fmt, Locale loc) {
            divider.setVisibility(pos > 0 ? VISIBLE : GONE); divider.setBackgroundColor(t.divider); ViewGroup.LayoutParams dp = divider.getLayoutParams(); if (dp != null) dp.height = t.borderPx(1f);
            styleTv(metaTv, t, 11.5f, false, t.fgMuted); metaTv.setText((e.timeMs() > 0L ? fmt.format(new Date(e.timeMs())) : "--") + " · " + NativeTheme.t(e.callerLabelZh()) + (e.durationMs() >= 1000L ? String.format(loc, " · %.1fs", e.durationMs() / 1000.0) : ""));
            rcPill.applyTheme(t); rcPill.setStatus(e.rc() == 0 ? "ok" : "err", "rc=" + e.rc());
            cmdTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12f)); cmdTv.setTypeface(t.monoTypeface); cmdTv.setTextColor(e.rc() == 0 ? t.fg : t.errColor); cmdTv.setText(e.cmd());
        }
    }
}
