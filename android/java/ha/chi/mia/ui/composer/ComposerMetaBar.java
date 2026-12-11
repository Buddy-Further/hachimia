package ha.chi.mia.ui.composer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.Locale;

/** 输入区底部无框元信息条（#hint-row 风格：工作区胶囊 · 模型与思考强度 · 额度 · 权限模式 · 运行耗时）。 */
final class ComposerMetaBar extends ViewGroup {
    private static final int MAX_ITEMS = 11;

    private NativeTheme theme;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout projectPill;
    private final ImageView projectIcon;
    private final TextView projectLabel;
    private final TextView sep1;
    private final TextView modelLabel;
    private final TextView sep2;
    private final TextView quotaLabel;
    private final TextView sep3;
    private final LinearLayout permBtn;
    private final ImageView permWarnIcon;
    private final TextView permLabel;
    private final TextView sep4;
    private final TextView runTimerLabel;
    private final TextView sep5;
    private final TextView draftRecoveryLabel;
    private Runnable onDraftRecoveryClick;

    private final int[] rowStart = new int[MAX_ITEMS];
    private final int[] rowEnd = new int[MAX_ITEMS];
    private final int[] rowWidth = new int[MAX_ITEMS];
    private final int[] rowHeight = new int[MAX_ITEMS];

    private ComposerModels.SessionModelInfo modelInfo = ComposerModels.SessionModelInfo.EMPTY;
    private String fallbackModel = "";
    private ComposerModels.QuotaBrief quotaBrief = ComposerModels.QuotaBrief.EMPTY;
    private String permMode = "default";
    private String projectName = "";
    private String boundProjectName = "";
    private boolean hasProjectsAvailable;
    private boolean chatSessionActive;
    private boolean runActive;
    private long runStartedAtMs;
    private long turnDurationMs;
    private int turnOutputTokens;
    private boolean timerRunning;

    private NativeTheme lastTheme;
    private String lastAppliedPerm = "";
    private boolean lastQuotaWarn;
    private boolean lastQuotaHasData;
    private boolean permStyleInit;

    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (!timerRunning || !runActive || runStartedAtMs <= 0L) return;
            refreshRunTimerText();
            ui.postDelayed(this, 1000L);
        }
    };

    ComposerMetaBar(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        super(ctx);
        this.theme = theme;
        setPadding(theme.dp(4), 0, theme.dp(4), 0);
        setMinimumHeight(theme.dp(18));

        projectPill = new LinearLayout(ctx);
        projectLabel = ComposerMetaPillHelper.makeText(ctx, theme, "", 12f);
        projectIcon = ComposerMetaPillHelper.initProjectPillViews(ctx, theme, projectPill, projectLabel);
        projectPill.setClickable(true);
        projectPill.setFocusable(true);
        projectPill.setStateListAnimator(null);
        projectPill.setOnClickListener(v -> {
            ComposerAttachMenuHelper.clearFocusAndHideIme(getContext(), projectPill);
            if (callbacks != null) callbacks.onProjectClick();
        });
        addView(projectPill);

        sep1 = ComposerMetaPillHelper.makeSep(ctx, theme);
        sep1.setVisibility(GONE);
        addView(sep1);

        modelLabel = ComposerMetaPillHelper.makeClickableText(ctx, theme, NativeTheme.t("默认模型"), 12f);
        modelLabel.setEllipsize(TextUtils.TruncateAt.END);
        modelLabel.setMaxWidth(theme.dp(220));
        modelLabel.setOnClickListener(v -> ComposerPopups.showModelPicker(ctx, this.theme, modelLabel, modelInfo, quotaBrief, callbacks));
        addView(modelLabel);

        sep2 = ComposerMetaPillHelper.makeSep(ctx, theme);
        sep2.setVisibility(GONE);
        addView(sep2);

        quotaLabel = ComposerMetaPillHelper.makeClickableText(ctx, theme, "", 12f);
        quotaLabel.setVisibility(GONE);
        quotaLabel.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onOpenQuotaHint();
        });
        addView(quotaLabel);

        sep3 = ComposerMetaPillHelper.makeSep(ctx, theme);
        addView(sep3);

        permBtn = new LinearLayout(ctx);
        permBtn.setOnClickListener(v -> ComposerPopups.showPermModeDialog(ctx, this.theme, permBtn, permMode, callbacks));
        permLabel = ComposerMetaPillHelper.makeText(ctx, theme, NativeTheme.t(LiveStatusModels.permissionModeLabel(permMode)), 12f);
        permWarnIcon = ComposerMetaPillHelper.initPermBtnViews(ctx, theme, permBtn, permLabel);
        addView(permBtn);

        sep4 = ComposerMetaPillHelper.makeSep(ctx, theme);
        sep4.setVisibility(GONE);
        addView(sep4);

        runTimerLabel = ComposerMetaPillHelper.makeText(ctx, theme, "", 11f);
        runTimerLabel.setFontFeatureSettings("tnum");
        runTimerLabel.setVisibility(GONE);
        addView(runTimerLabel);

        sep5 = ComposerMetaPillHelper.makeSep(ctx, theme);
        sep5.setVisibility(GONE);
        addView(sep5);

        draftRecoveryLabel = ComposerMetaPillHelper.makeClickableText(ctx, theme, "", 12f);
        draftRecoveryLabel.setVisibility(GONE);
        draftRecoveryLabel.setOnClickListener(v -> {
            if (onDraftRecoveryClick != null) onDraftRecoveryClick.run();
        });
        addView(draftRecoveryLabel);

        applyTheme(theme);
    }

    void setRecoveryLink(String label, boolean visible, Runnable onClick) {
        this.onDraftRecoveryClick = onClick;
        if (visible && label != null && !label.isEmpty()) {
            draftRecoveryLabel.setText(label);
            ComposerMetaPillHelper.setVis(sep5, VISIBLE);
            ComposerMetaPillHelper.setVis(draftRecoveryLabel, VISIBLE);
        } else {
            ComposerMetaPillHelper.setVis(sep5, GONE);
            ComposerMetaPillHelper.setVis(draftRecoveryLabel, GONE);
        }
    }

    public void updateWorkspaceDir(String dir) {
        String next = ComposerMetaPillHelper.extractProjectName(dir);
        if (next.equals(projectName)) return;
        projectName = next;
        syncProjectVisibility();
    }

    void setChatSessionActive(boolean active) {
        if (this.chatSessionActive == active) return;
        this.chatSessionActive = active;
        syncProjectVisibility();
    }

    void setBoundProject(String boundName, boolean hasProjects) {
        String safe = boundName == null ? "" : boundName.trim();
        if (safe.equals(this.boundProjectName) && this.hasProjectsAvailable == hasProjects) return;
        this.boundProjectName = safe;
        this.hasProjectsAvailable = hasProjects;
        syncProjectVisibility();
    }

    private void syncProjectVisibility() {
        boolean show = !chatSessionActive && !projectName.isEmpty();
        String shown = projectName;
        if (!boundProjectName.isEmpty()) {
            shown = boundProjectName;
            show = true;
        } else if (!show && hasProjectsAvailable) {
            shown = NativeTheme.t("+ 项目");
            show = true;
        }
        if (show) projectLabel.setText(shown);
        int vis = show ? VISIBLE : GONE;
        ComposerMetaPillHelper.setVis(projectPill, vis);
        ComposerMetaPillHelper.setVis(sep1, vis);
    }

    void setTurnStats(long durationMs, int outputTokens) {
        this.turnDurationMs = Math.max(0L, durationMs);
        this.turnOutputTokens = Math.max(0, outputTokens);
        if (runActive && runStartedAtMs > 0L) {
            refreshRunTimerText();
        } else {
            syncIdleTurnStats();
        }
    }

    void updateRunTimer(boolean active, long startedAtMs) {
        if (active && startedAtMs > 0L) {
            this.runActive = true;
            this.runStartedAtMs = startedAtMs;
            ComposerMetaPillHelper.setVis(sep4, VISIBLE);
            ComposerMetaPillHelper.setVis(runTimerLabel, VISIBLE);
            refreshRunTimerText();
            if (!timerRunning) { timerRunning = true; ui.postDelayed(timerTick, 1000L); }
        } else {
            this.runActive = false;
            this.runStartedAtMs = 0L;
            stopTimer();
            syncIdleTurnStats();
        }
    }

    private void syncIdleTurnStats() {
        String next = ComposerMetaPillHelper.formatTurnStats(turnDurationMs, turnOutputTokens);
        if (next.isEmpty()) {
            ComposerMetaPillHelper.setVis(sep4, GONE);
            ComposerMetaPillHelper.setVis(runTimerLabel, GONE);
        } else {
            if (!next.contentEquals(runTimerLabel.getText())) runTimerLabel.setText(next);
            ComposerMetaPillHelper.setVis(sep4, VISIBLE);
            ComposerMetaPillHelper.setVis(runTimerLabel, VISIBLE);
        }
    }

    private void refreshRunTimerText() {
        String next = ComposerMetaPillHelper.formatLiveRunStats(
            Math.max(0L, System.currentTimeMillis() - runStartedAtMs), turnOutputTokens);
        if (!next.contentEquals(runTimerLabel.getText())) runTimerLabel.setText(next);
    }

    private void stopTimer() {
        timerRunning = false;
        ui.removeCallbacks(timerTick);
    }

    void destroy() {
        stopTimer();
        ui.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (runActive && runStartedAtMs > 0L && !timerRunning) {
            refreshRunTimerText();
            timerRunning = true;
            ui.postDelayed(timerTick, 1000L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTimer();
        super.onDetachedFromWindow();
    }

    void updateModelAndQuota(ComposerModels.SessionModelInfo info, ComposerModels.QuotaBrief quota) {
        updateModelAndQuota(info, quota, fallbackModel);
    }

    void updateModelAndQuota(ComposerModels.SessionModelInfo info, ComposerModels.QuotaBrief quota, String serverModelFallback) {
        if (serverModelFallback != null) this.fallbackModel = serverModelFallback;
        if (info != null) {
            this.modelInfo = info;
            ComposerMetaPillHelper.updateModelLabel(modelLabel, info, theme, fallbackModel);
        }
        if (quota != null) {
            this.quotaBrief = quota;
            ComposerMetaPillHelper.setVis(quotaLabel, GONE);
            ComposerMetaPillHelper.setVis(sep2, GONE);
            lastQuotaHasData = false; lastQuotaWarn = false;
        }
    }

    void updatePermMode(String mode) {
        if (mode == null || mode.isEmpty()) return;
        boolean textChanged = !mode.equals(this.permMode) || !permStyleInit;
        this.permMode = mode;
        if (textChanged) permLabel.setText(NativeTheme.t(LiveStatusModels.permissionModeLabel(mode)));
        syncPermStyle();
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == lastTheme) return;
        this.theme = nextTheme;
        this.lastTheme = nextTheme;
        ComposerMetaPillHelper.applyBasePillTheme(theme, projectIcon, projectLabel, modelLabel,
            quotaLabel, runTimerLabel, permLabel, quotaBrief.warn(), sep1, sep2, sep3, sep4, sep5);
        ComposerMetaPillHelper.updateModelLabel(modelLabel, modelInfo, theme, fallbackModel);
        draftRecoveryLabel.setTextColor(theme.tokens.accent);
        draftRecoveryLabel.setTypeface(theme.uiTypeface);
        draftRecoveryLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * NativeFontLoader.uiFontSizeAdjust());
        permStyleInit = false;
        syncPermStyle();
        syncProjectVisibility();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int padL = getPaddingLeft(), padR = getPaddingRight();
        int availW = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(1, widthSize - padL - padR);
        int childWSpec = widthMode == MeasureSpec.UNSPECIFIED
            ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            : MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST);
        int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int count = Math.min(getChildCount(), MAX_ITEMS);
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() != GONE) child.measure(childWSpec, childHSpec);
        }
        int rowCount = computeRows(availW);
        int rowGap = theme.dp(2), maxRowW = 0, totalH = 0;
        for (int ri = 0; ri < rowCount; ri++) {
            maxRowW = Math.max(maxRowW, rowWidth[ri]);
            totalH += rowHeight[ri] + (ri + 1 < rowCount ? rowGap : 0);
        }
        setMeasuredDimension(resolveSize(maxRowW + padL + padR, widthMeasureSpec),
            resolveSize(Math.max(getSuggestedMinimumHeight(), totalH + getPaddingTop() + getPaddingBottom()), heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int padL = getPaddingLeft();
        int availW = Math.max(0, (r - l) - padL - getPaddingRight());
        int rowCount = computeRows(availW);
        int rowGap = theme.dp(2);
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;

        int y = getPaddingTop();
        for (int ri = 0; ri < rowCount; ri++) {
            int rw = rowWidth[ri], rh = rowHeight[ri];
            int x = padL + Math.max(0, (availW - rw) / 2) + (rtl ? rw : 0);
            for (int i = rowStart[ri]; i < rowEnd[ri]; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth(), ch = child.getMeasuredHeight();
                int cy = y + (rh - ch) / 2;
                if (rtl) { x -= cw; child.layout(x, cy, x + cw, cy + ch); }
                else { child.layout(x, cy, x + cw, cy + ch); x += cw; }
            }
            y += rh + rowGap;
        }
    }

    private int computeRows(int availW) {
        int count = Math.min(getChildCount(), MAX_ITEMS);
        int rowCount = 0, curW = 0, curH = 0, curStart = 0;
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int cw = child.getMeasuredWidth(), ch = child.getMeasuredHeight();
            if (curW > 0 && curW + cw > availW) {
                rowStart[rowCount] = curStart; rowEnd[rowCount] = i;
                rowWidth[rowCount] = curW; rowHeight[rowCount] = curH;
                rowCount++; curStart = i; curW = cw; curH = ch;
            } else {
                curW += cw; curH = Math.max(curH, ch);
            }
        }
        if (curW > 0 || curH > 0) {
            rowStart[rowCount] = curStart; rowEnd[rowCount] = count;
            rowWidth[rowCount] = curW; rowHeight[rowCount] = curH;
            rowCount++;
        }
        return rowCount;
    }

    private void syncPermStyle() {
        if (permStyleInit && permMode.equals(lastAppliedPerm)) return;
        permStyleInit = true;
        lastAppliedPerm = permMode;
        boolean danger = "bypassPermissions".equals(permMode);
        if (danger) {
            permWarnIcon.setVisibility(VISIBLE);
            ThemeIcons.applyTo(permWarnIcon, "ic_warn", theme.tokens.errColor);
            permLabel.setTextColor(theme.tokens.errColor);
            permLabel.setTypeface(theme.uiBoldTypeface);
        } else {
            permWarnIcon.setVisibility(GONE);
            permLabel.setTextColor(theme.tokens.fg3Decor);
            permLabel.setTypeface(theme.uiTypeface);
        }
    }

    static String formatDuration(long ms) {
        return formatDuration(ms, false);
    }

    static String formatDuration(long ms, boolean fine) {
        if (ms <= 0L) return "0s";
        double s = Math.max(0.0, ms / 1000.0);
        if (s < (fine ? 59.95 : 60.0)) {
            return fine
                ? String.format(Locale.ROOT, "%.1fs", s)
                : ((long) Math.floor(s)) + "s";
        }
        long totalSec = fine ? Math.round(s) : (long) Math.floor(s);
        long m = totalSec / 60L;
        if (m < 60L) return m + "m " + String.format(Locale.ROOT, "%02d", totalSec % 60L) + "s";
        return (m / 60L) + "h " + String.format(Locale.ROOT, "%02d", m % 60L) + "m";
    }
}
