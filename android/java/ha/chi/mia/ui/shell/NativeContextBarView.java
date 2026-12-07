package ha.chi.mia.ui.shell;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.IsolatedTextView;

import java.util.Locale;

/**
 * 原生会话上下文用量条（从 NativeChatChrome 拆分，≤ 450 行）：
 * - Wave 0 默认保持 View.GONE 占位，仅完成主题染色与文本/百分比状态准备；
 * - Wave 1 启用实时进度条与自动压缩态展示。
 */
public final class NativeContextBarView extends FrameLayout {
    private NativeTheme theme;
    private ContextUsageState lastUsage = ContextUsageState.EMPTY;

    private final View trackFill;
    private final LinearLayout row;
    private final IsolatedTextView labelView;
    private final IsolatedTextView pctView;
    private final View bottomDivider;

    private String lastLabelText = "";
    private String lastPctText = "";
    private ContextUsageState.Level lastLevel = ContextUsageState.Level.NORMAL;

    public NativeContextBarView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.theme = theme;

        trackFill = new View(ctx);
        addView(trackFill, new LayoutParams(0, LayoutParams.MATCH_PARENT));

        row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(14), theme.dp(4), theme.dp(14), theme.dp(4));
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        labelView = new IsolatedTextView(ctx);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        labelView.setIncludeFontPadding(false);
        labelView.setMaxLines(1);
        labelView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(labelView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pctView = new IsolatedTextView(ctx);
        pctView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        pctView.setIncludeFontPadding(false);
        pctView.setMaxLines(1);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = theme.dp(8);
        row.addView(pctView, plp);

        bottomDivider = new View(ctx);
        addView(bottomDivider, new LayoutParams(
            LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1)), Gravity.BOTTOM));

        applyTheme(theme);
        // Wave 0 占位：保持 View.GONE，零视觉变更
        setVisibility(View.GONE);
    }

    public void render(ContextUsageState usage, NativeTheme nextTheme) {
        ContextUsageState safe = usage == null ? ContextUsageState.EMPTY : usage;
        if (nextTheme != null && nextTheme != this.theme) {
            applyTheme(nextTheme);
        }
        if (!safe.equals(lastUsage)) {
            lastUsage = safe;
            String nextLabel = formatUsageLabel(safe);
            String nextPct = formatPercentText(safe);
            ContextUsageState.Level nextLevel = safe.level();
            if (!nextLabel.equals(lastLabelText)) {
                lastLabelText = nextLabel;
                labelView.setText(nextLabel);
            }
            if (!nextPct.equals(lastPctText)) {
                lastPctText = nextPct;
                pctView.setText(nextPct);
            }
            if (nextLevel != lastLevel) {
                lastLevel = nextLevel;
                applyLevelColors(nextLevel);
            }
        }
        // Wave 0 占位：始终保持 View.GONE，零视觉变更
        if (getVisibility() != View.GONE) {
            setVisibility(View.GONE);
        }
    }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        setBackgroundColor(theme.tokens.bg2);
        bottomDivider.setBackgroundColor(theme.divider);
        labelView.setTypeface(theme.bodyTypeface);
        pctView.setTypeface(theme.bodyBoldTypeface);
        applyLevelColors(lastLevel);
    }

    public void applyHorizontalInsets(int leftPx, int rightPx) {
        int nl = Math.max(0, leftPx);
        int nr = Math.max(0, rightPx);
        row.setPadding(theme.dp(14) + nl, theme.dp(4), theme.dp(14) + nr, theme.dp(4));
    }

    public ContextUsageState lastUsage() {
        return lastUsage;
    }

    private void applyLevelColors(ContextUsageState.Level level) {
        int accentColor = switch (level) {
            case DANGER -> theme.tokens.ctxErr;
            case WARN -> theme.tokens.ctxWarn;
            case NORMAL -> theme.accent;
        };
        int textColor = switch (level) {
            case DANGER -> theme.tokens.ctxErr;
            case WARN -> theme.tokens.ctxWarn;
            case NORMAL -> theme.fgMuted;
        };
        trackFill.setBackgroundColor(ThemeTokens.withAlpha(accentColor, 36));
        labelView.setTextColor(textColor);
        pctView.setTextColor(textColor);
    }

    static String formatUsageLabel(ContextUsageState u) {
        if (u == null) return "";
        if (u.compacting()) return "正在压缩上下文…";
        if (!u.hasBarData()) return "";
        return formatTokens(u.contextTokens()) + " / " + formatTokens(u.effectiveScale());
    }

    static String formatPercentText(ContextUsageState u) {
        if (u == null || !u.hasBarData()) return "";
        return u.percent() + "%";
    }

    private static String formatTokens(int tokens) {
        if (tokens < 1000) return String.valueOf(Math.max(0, tokens));
        if (tokens < 1_000_000) return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        return String.format(Locale.ROOT, "%.2fM", tokens / 1_000_000.0);
    }
}
