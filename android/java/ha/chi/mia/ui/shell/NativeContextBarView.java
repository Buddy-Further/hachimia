package ha.chi.mia.ui.shell;

import android.content.Context;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.IsolatedTextView;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * 原生会话上下文用量条（外层 40dp 触控区 + 16dp 视觉进度条，144Hz StyleState 脏检查复用）。
 */
public final class NativeContextBarView extends FrameLayout {
    private static final int WARN_DANGER_TEXT = 0xFF111111;

    private NativeTheme theme;
    private ContextUsageState lastUsage = ContextUsageState.EMPTY;
    private Supplier<ComposerModels.QuotaBrief> quotaSupplier;

    private final FrameLayout visualBar;
    private final View trackFill;
    private final GradientDrawable fillDrawable;
    private final int[] fillColors = new int[2];
    private final LinearLayout row;
    private final IsolatedTextView labelView;
    private final IsolatedTextView pctView;
    private final View bottomDivider;

    private String lastLabelText = "";
    private String lastPctText = "";
    private ContextUsageState.Level lastLevel = ContextUsageState.Level.NORMAL;
    private String lastSkin = "";
    private int lastBg2, lastFillC0, lastFillC1, lastOnFillColor, lastOffFillColor;
    private int lastFillW = -1, lastPct = -1;
    private int lastLabelW = -1, lastLabelL = -1, lastPctW = -1, lastPctL = -1;
    private boolean lastCompacting;

    public NativeContextBarView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.theme = theme;
        setMinimumHeight(theme.dp(40));
        setClickable(true);
        setFocusable(true);
        setStateListAnimator(null);
        setOnClickListener(v -> NativeDetailDialogs.showContextUsageDialog(
            getContext(), this.theme, lastUsage,
            quotaSupplier != null ? quotaSupplier.get() : ComposerModels.QuotaBrief.EMPTY));

        visualBar = new FrameLayout(ctx);
        addView(visualBar, new LayoutParams(LayoutParams.MATCH_PARENT, theme.dp(16), Gravity.TOP));

        fillDrawable = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { 0, 0 });
        trackFill = new View(ctx);
        trackFill.setBackground(fillDrawable);
        visualBar.addView(trackFill, new LayoutParams(0, LayoutParams.MATCH_PARENT));

        row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(14), 0, theme.dp(14), 0);
        visualBar.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        labelView = new IsolatedTextView(ctx);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        labelView.setIncludeFontPadding(false);
        labelView.setMaxLines(1);
        labelView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(labelView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pctView = new IsolatedTextView(ctx);
        pctView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        pctView.setIncludeFontPadding(false);
        pctView.setMaxLines(1);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = theme.dp(8);
        row.addView(pctView, plp);

        bottomDivider = new View(ctx);
        visualBar.addView(bottomDivider, new LayoutParams(
            LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1)), Gravity.BOTTOM));

        visualBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) > 0) syncFillAndTextShaders(false);
        });

        applyTheme(theme);
        setVisibility(View.GONE);
    }

    public void setQuotaSupplier(Supplier<ComposerModels.QuotaBrief> supplier) {
        this.quotaSupplier = supplier;
    }

    public void render(ContextUsageState usage, NativeTheme nextTheme) {
        ContextUsageState safe = usage == null ? ContextUsageState.EMPTY : usage;
        if (nextTheme != null && nextTheme != this.theme) {
            applyTheme(nextTheme);
        }
        boolean show = safe.hasBarData() || safe.compacting();
        int nextVis = show ? View.VISIBLE : View.GONE;
        if (getVisibility() != nextVis) setVisibility(nextVis);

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
            if (nextLevel != lastLevel || safe.compacting() != lastCompacting) {
                lastLevel = nextLevel;
                lastCompacting = safe.compacting();
                applyLevelColors(nextLevel);
            }
            syncFillAndTextShaders(true);
        }
    }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        setMinimumHeight(theme.dp(40));
        ViewGroup.LayoutParams vlp = visualBar.getLayoutParams();
        int barH = theme.dp(16);
        if (vlp != null && vlp.height != barH) {
            vlp.height = barH;
            visualBar.setLayoutParams(vlp);
        }
        if (lastBg2 != theme.tokens.bg2) {
            lastBg2 = theme.tokens.bg2;
            visualBar.setBackgroundColor(lastBg2);
        }
        if (theme.tokens.hasHairline) {
            bottomDivider.setVisibility(View.VISIBLE);
            boolean gc = "goucheng".equals(theme.skin);
            int divH = gc ? theme.dp(1) : Math.max(1, Math.round(theme.dpF(0.5f)));
            ViewGroup.LayoutParams dlp = bottomDivider.getLayoutParams();
            if (dlp != null && dlp.height != divH) {
                dlp.height = divH;
                bottomDivider.setLayoutParams(dlp);
            }
            bottomDivider.setBackgroundColor(gc ? theme.fg : theme.tokens.borderSubtle);
        } else {
            bottomDivider.setVisibility(View.GONE);
        }
        labelView.setTypeface(theme.bodyTypeface);
        pctView.setTypeface(theme.bodyBoldTypeface);
        applyLevelColors(lastLevel);
        syncFillAndTextShaders(true);
    }

    public void applyHorizontalInsets(int leftPx, int rightPx) {
        int nl = Math.max(0, leftPx);
        int nr = Math.max(0, rightPx);
        row.setPadding(theme.dp(14) + nl, 0, theme.dp(14) + nr, 0);
    }

    public ContextUsageState lastUsage() {
        return lastUsage;
    }

    private void applyLevelColors(ContextUsageState.Level level) {
        int c0, c1, onFill, offFill;
        if (level == ContextUsageState.Level.DANGER) {
            c0 = theme.tokens.ctxWarn;
            c1 = theme.tokens.ctxErr;
            onFill = WARN_DANGER_TEXT;
            offFill = theme.fg;
        } else if (level == ContextUsageState.Level.WARN) {
            c0 = theme.tokens.ctxWarn;
            c1 = theme.tokens.ctxWarn;
            onFill = WARN_DANGER_TEXT;
            offFill = theme.fg;
        } else if ("zhuyue".equals(theme.skin)) {
            c0 = theme.tokens.bg4;
            c1 = mixColors(theme.accent, theme.tokens.bg4, 0.30f);
            onFill = theme.fg;
            offFill = theme.fgSub;
        } else {
            c0 = theme.tokens.accentBtn;
            c1 = theme.tokens.accentBtn;
            onFill = theme.tokens.onAccent;
            offFill = theme.fgSub;
        }
        if (c0 != lastFillC0 || c1 != lastFillC1 || !theme.skin.equals(lastSkin)) {
            lastFillC0 = c0;
            lastFillC1 = c1;
            lastSkin = theme.skin;
            fillColors[0] = c0;
            fillColors[1] = c1;
            fillDrawable.setColors(fillColors);
            trackFill.invalidate();
        }
        if (onFill != lastOnFillColor || offFill != lastOffFillColor) {
            lastOnFillColor = onFill;
            lastOffFillColor = offFill;
            lastLabelW = -1;
            lastPctW = -1;
        }
    }

    private void syncFillAndTextShaders(boolean forceColorSync) {
        int barW = visualBar.getWidth();
        int pct = (lastUsage.compacting() && !lastUsage.hasBarData())
            ? 100 : Math.max(0, Math.min(100, lastUsage.percent()));
        int fillW = barW <= 0 ? 0 : Math.round(barW * (pct / 100f));
        if (fillW != lastFillW || pct != lastPct) {
            lastFillW = fillW;
            lastPct = pct;
            ViewGroup.LayoutParams flp = trackFill.getLayoutParams();
            if (flp != null && flp.width != fillW) {
                flp.width = fillW;
                if (visualBar.isInLayout()) trackFill.post(() -> trackFill.setLayoutParams(flp));
                else trackFill.setLayoutParams(flp);
            }
            forceColorSync = true;
        }
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int fillEdge = rtl ? (barW - fillW) : fillW;
        applySplitColor(labelView, true, fillEdge, rtl, forceColorSync);
        applySplitColor(pctView, false, fillEdge, rtl, forceColorSync);
    }

    private void applySplitColor(
        IsolatedTextView tv,
        boolean isLabel,
        int fillEdgeInBar,
        boolean rtl,
        boolean force
    ) {
        int w = tv.getWidth();
        int l = tv.getLeft() + row.getLeft();
        boolean changed = force || (isLabel ? (w != lastLabelW || l != lastLabelL) : (w != lastPctW || l != lastPctL));
        if (!changed) return;
        if (isLabel) { lastLabelW = w; lastLabelL = l; }
        else { lastPctW = w; lastPctL = l; }

        if (lastOnFillColor == lastOffFillColor || w <= 0) {
            tv.getPaint().setShader(null);
            tv.setTextColor(lastOffFillColor);
            return;
        }
        int localSplit = fillEdgeInBar - l;
        if (localSplit <= 0) {
            tv.getPaint().setShader(null);
            tv.setTextColor(rtl ? lastOnFillColor : lastOffFillColor);
        } else if (localSplit >= w) {
            tv.getPaint().setShader(null);
            tv.setTextColor(rtl ? lastOffFillColor : lastOnFillColor);
        } else {
            float frac = localSplit / (float) w;
            int leftC = rtl ? lastOffFillColor : lastOnFillColor;
            int rightC = rtl ? lastOnFillColor : lastOffFillColor;
            tv.getPaint().setShader(new LinearGradient(
                0f, 0f, w, 0f,
                new int[] { leftC, leftC, rightC, rightC },
                new float[] { 0f, frac, frac, 1f },
                Shader.TileMode.CLAMP
            ));
            tv.setTextColor(lastOffFillColor);
            tv.invalidate();
        }
    }

    public static int mixColors(int c1, int c2, float w1) {
        float w2 = 1f - w1;
        int a = Math.round(((c1 >>> 24) & 0xFF) * w1 + ((c2 >>> 24) & 0xFF) * w2);
        int r = Math.round(((c1 >>> 16) & 0xFF) * w1 + ((c2 >>> 16) & 0xFF) * w2);
        int g = Math.round(((c1 >>> 8) & 0xFF) * w1 + ((c2 >>> 8) & 0xFF) * w2);
        int b = Math.round((c1 & 0xFF) * w1 + (c2 & 0xFF) * w2);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static String formatUsageLabel(ContextUsageState u) {
        if (u == null) return "";
        if (u.compacting()) return NativeTheme.t("正在压缩上下文…");
        if (!u.hasBarData()) return "";
        return formatTokens(u.contextTokens()) + " / " + formatTokens(u.effectiveScale());
    }

    public static String formatPercentText(ContextUsageState u) {
        if (u == null || !u.hasBarData()) return "";
        return u.percent() + "%";
    }

    private static String formatTokens(int tokens) {
        if (tokens < 1000) return String.valueOf(Math.max(0, tokens));
        if (tokens < 1_000_000) return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        return String.format(Locale.ROOT, "%.2fM", tokens / 1_000_000.0);
    }
}
