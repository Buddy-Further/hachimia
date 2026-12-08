package ha.chi.mia.ui.shell;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.UiMotion;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * 原生会话上下文用量条（16dp 单行居中 Canvas split-clip 精确对齐 Web #ctxbar，支持额度联合展示）。
 */
public final class NativeContextBarView extends View {
    private static final int WARN_DANGER_TEXT = 0xFF111111;

    private NativeTheme theme;
    private ContextUsageState lastUsage = ContextUsageState.EMPTY;
    private ComposerModels.QuotaBrief lastQuota = ComposerModels.QuotaBrief.EMPTY;
    private Supplier<ComposerModels.QuotaBrief> quotaSupplier;
    private Runnable onRefreshQuota;
    private Runnable onOpenUsage;

    private final Paint fillPaint = new Paint();
    private final Paint divPaint = new Paint();
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics textFm = new Paint.FontMetrics();

    private String combinedText = "";
    private String cachedEllipSrc = "";
    private float cachedEllipAvailW = -1f;
    private String cachedDrawStr = "";
    private float cachedDrawFullW;
    private float cachedDrawPrefixW;
    private int cachedQuotaStart = -1;
    private String quotaSuffixText = "";
    private int quotaWarnLevel;
    private ContextUsageState.Level lastLevel = ContextUsageState.Level.NORMAL;
    private boolean lastLiveStreaming;
    private String lastSkin = "";
    private int fillC0, fillC1, onFillColor, offFillColor;
    private int insetLeft, insetRight;
    private int lastFillW = -1, lastFillH = -1;
    private LinearGradient fillGradient;
    private float animatedPct = -1f;
    private ValueAnimator pctAnimator;

    public NativeContextBarView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.theme = theme;
        fillPaint.setStyle(Paint.Style.FILL);
        divPaint.setStyle(Paint.Style.FILL);
        textPaint.setTextAlign(Paint.Align.CENTER);
        setMinimumHeight(0);
        setClickable(true);
        setFocusable(true);
        setStateListAnimator(null);
        setOnClickListener(v -> NativeDetailDialogs.showContextUsagePopover(
            this, this.theme, lastUsage, currentQuota(), onRefreshQuota, onOpenUsage));
        applyTheme(theme);
        setVisibility(GONE);
    }

    public void setQuotaSupplier(Supplier<ComposerModels.QuotaBrief> supplier) {
        this.quotaSupplier = supplier;
        render(lastUsage, theme);
    }

    public void setQuotaCallbacks(Runnable onRefreshQuota, Runnable onOpenUsage) {
        this.onRefreshQuota = onRefreshQuota;
        this.onOpenUsage = onOpenUsage;
    }

    private ComposerModels.QuotaBrief currentQuota() {
        ComposerModels.QuotaBrief q = quotaSupplier != null ? quotaSupplier.get() : null;
        return q == null ? ComposerModels.QuotaBrief.EMPTY : q;
    }

    public void render(ContextUsageState usage, NativeTheme nextTheme) {
        render(usage, nextTheme, lastLiveStreaming);
    }

    public void render(ContextUsageState usage, NativeTheme nextTheme, boolean liveStreaming) {
        ContextUsageState safe = usage == null ? ContextUsageState.EMPTY : usage;
        ComposerModels.QuotaBrief quota = currentQuota();
        if (nextTheme != null && nextTheme != this.theme) {
            applyTheme(nextTheme);
        }
        boolean show = safe.hasDisplayData() || quota.hasData();
        int nextVis = show ? VISIBLE : GONE;
        if (getVisibility() != nextVis) setVisibility(nextVis);

        if (!safe.equals(lastUsage) || !quota.equals(lastQuota) || liveStreaming != lastLiveStreaming) {
            lastUsage = safe;
            lastQuota = quota;
            lastLiveStreaming = liveStreaming;
            String nextText = formatCombinedBarText(safe, quota, liveStreaming);
            String nextQuotaSuffix = formatQuotaPart(quota);
            boolean textChanged = !nextText.equals(combinedText) || !nextQuotaSuffix.equals(quotaSuffixText);
            combinedText = nextText;
            quotaSuffixText = nextQuotaSuffix;
            if (textChanged) cachedEllipAvailW = -1f;
            quotaWarnLevel = resolveQuotaWarnLevel(quota);
            if (safe.level() != lastLevel) {
                lastLevel = safe.level();
                applyLevelColors(lastLevel);
            }
            updateAnimatedPct(targetPct(safe));
            if (textChanged || show) invalidate();
        }
    }

    private static float targetPct(ContextUsageState u) {
        if (u == null) return 0f;
        if (u.compacting() && !u.hasBarData()) return 100f;
        if (!u.hasBarData()) return 0f;
        return Math.max(0f, Math.min(100f, u.percent()));
    }

    private void updateAnimatedPct(float target) {
        if (pctAnimator != null) {
            pctAnimator.cancel();
            pctAnimator = null;
        }
        if (animatedPct < 0f || !UiMotion.enabled() || !isAttachedToWindow() || Math.abs(target - animatedPct) < 0.5f) {
            animatedPct = target;
            return;
        }
        pctAnimator = ValueAnimator.ofFloat(animatedPct, target);
        pctAnimator.setDuration(320L);
        pctAnimator.setInterpolator(new DecelerateInterpolator());
        pctAnimator.addUpdateListener(a -> {
            animatedPct = (float) a.getAnimatedValue();
            invalidate();
        });
        pctAnimator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (pctAnimator != null) {
            pctAnimator.cancel();
            pctAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        divPaint.setColor(theme.tokens.border);
        textPaint.setTypeface(theme.uiTypeface);
        textPaint.setTextSize(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10f), getResources().getDisplayMetrics()));
        textPaint.getFontMetrics(textFm);
        cachedEllipAvailW = -1f;
        applyLevelColors(lastLevel);
        requestLayout();
        invalidate();
    }

    public void applyHorizontalInsets(int leftPx, int rightPx) {
        int nl = Math.max(0, leftPx), nr = Math.max(0, rightPx);
        if (nl != insetLeft || nr != insetRight) {
            insetLeft = nl;
            insetRight = nr;
            invalidate();
        }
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
        } else {
            c0 = theme.tokens.rules.contextBarFillStart(theme.tokens);
            c1 = theme.tokens.rules.contextBarFillEnd(theme.tokens);
            onFill = theme.tokens.rules.contextBarOnFill(theme.tokens);
            offFill = theme.fgSub;
        }
        if (c0 != fillC0 || c1 != fillC1 || !theme.skin.equals(lastSkin)) {
            fillC0 = c0;
            fillC1 = c1;
            lastSkin = theme.skin;
            fillGradient = null;
        }
        onFillColor = onFill;
        offFillColor = offFill;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = getVisibility() == GONE ? 0 : theme.dp(16);
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        int divH = Math.min(h, theme.borderPx(1f));
        int barH = Math.max(0, h - divH);

        fillPaint.setShader(null);
        fillPaint.setColor(theme.tokens.bg2);
        canvas.drawRect(0f, 0f, w, h, fillPaint);

        float pct = animatedPct >= 0f ? animatedPct : targetPct(lastUsage);
        int fillW = Math.round(w * (pct / 100f));
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int fillLeft = rtl ? (w - fillW) : 0;
        int fillRight = rtl ? w : fillW;

        if (fillW > 0 && barH > 0) {
            if (fillC0 != fillC1) {
                if (fillGradient == null || lastFillW != fillW || lastFillH != barH) {
                    lastFillW = fillW;
                    lastFillH = barH;
                    fillGradient = new LinearGradient(
                        fillLeft, 0f, fillRight, 0f,
                        fillC0, fillC1, Shader.TileMode.CLAMP);
                }
                fillPaint.setShader(fillGradient);
            } else {
                fillPaint.setShader(null);
                fillPaint.setColor(fillC0);
            }
            canvas.drawRect(fillLeft, 0f, fillRight, barH, fillPaint);
        }

        if (divH > 0) {
            canvas.drawRect(0f, barH, w, h, divPaint);
        }

        if (!combinedText.isEmpty() && barH > 0) {
            int padH = theme.dp(12);
            float availW = Math.max(0f, w - insetLeft - insetRight - padH * 2f);
            if (availW != cachedEllipAvailW || !combinedText.equals(cachedEllipSrc)) {
                cachedEllipAvailW = availW;
                cachedEllipSrc = combinedText;
                cachedDrawStr = availW > 0f
                    ? TextUtils.ellipsize(combinedText, textPaint, availW, TextUtils.TruncateAt.END).toString()
                    : "";
                cachedQuotaStart = (!quotaSuffixText.isEmpty() && cachedDrawStr.endsWith(quotaSuffixText))
                    ? (cachedDrawStr.length() - quotaSuffixText.length()) : -1;
                if (cachedQuotaStart >= 0) {
                    cachedDrawFullW = textPaint.measureText(cachedDrawStr);
                    cachedDrawPrefixW = cachedQuotaStart > 0 ? textPaint.measureText(cachedDrawStr, 0, cachedQuotaStart) : 0f;
                }
            }
            if (!cachedDrawStr.isEmpty()) {
                float cx = insetLeft + Math.max(0, w - insetLeft - insetRight) * 0.5f;
                float baselineY = barH * 0.5f - (textFm.ascent + textFm.descent) * 0.5f - theme.dpF(0.6f);

                if (fillW > 0) {
                    canvas.save();
                    canvas.clipRect(fillLeft, 0, fillRight, barH);
                    textPaint.setColor(onFillColor);
                    canvas.drawText(cachedDrawStr, 0, cachedDrawStr.length(), cx, baselineY, textPaint);
                    canvas.restore();
                }
                if (fillW < w) {
                    int offLeft = rtl ? 0 : fillW;
                    int offRight = rtl ? (w - fillW) : w;
                    canvas.save();
                    canvas.clipRect(offLeft, 0, offRight, barH);
                    boolean tintQuota = lastLevel == ContextUsageState.Level.NORMAL
                        && quotaWarnLevel > 0 && cachedQuotaStart >= 0;
                    if (tintQuota) {
                        float leftX = cx - cachedDrawFullW * 0.5f;
                        textPaint.setTextAlign(Paint.Align.LEFT);
                        if (cachedQuotaStart > 0) {
                            textPaint.setColor(offFillColor);
                            canvas.drawText(cachedDrawStr, 0, cachedQuotaStart, leftX, baselineY, textPaint);
                        }
                        float qX = leftX + cachedDrawPrefixW;
                        int qCol = quotaWarnLevel >= 2
                            ? mixColors(theme.tokens.ctxErr, theme.fg, 0.75f)
                            : mixColors(theme.tokens.ctxWarn, theme.fg, 0.70f);
                        textPaint.setColor(qCol);
                        if (quotaWarnLevel >= 2) textPaint.setFakeBoldText(true);
                        canvas.drawText(cachedDrawStr, cachedQuotaStart, cachedDrawStr.length(), qX, baselineY, textPaint);
                        textPaint.setFakeBoldText(false);
                        textPaint.setTextAlign(Paint.Align.CENTER);
                    } else {
                        textPaint.setColor(offFillColor);
                        canvas.drawText(cachedDrawStr, 0, cachedDrawStr.length(), cx, baselineY, textPaint);
                    }
                    canvas.restore();
                }
            }
        }
    }

    public static String formatCombinedBarText(ContextUsageState u, ComposerModels.QuotaBrief quota) {
        return formatCombinedBarText(u, quota, false);
    }

    public static String formatCombinedBarText(ContextUsageState u, ComposerModels.QuotaBrief quota, boolean liveStreaming) {
        String ctxPart = "";
        if (u != null) {
            if (u.compacting() && !u.hasBarData()) {
                ctxPart = NativeTheme.t("正在压缩上下文…");
            } else if (u.hasBarData()) {
                int line = u.effectiveCompactLine();
                String usedStr = formatCompactTokens(u.contextTokens());
                if (line > 0) {
                    String scaleStr = formatCompactTokens(line);
                    ctxPart = u.compacting()
                        ? NativeTheme.t("上下文") + " " + usedStr + " / " + NativeTheme.t("压缩线")
                            + " " + scaleStr + " · " + NativeTheme.t("正在压缩上下文…")
                        : (liveStreaming && u.contextTokens() >= line
                            ? NativeTheme.f("上下文 {0} / 压缩线 {1} · 轮末压缩", usedStr, scaleStr)
                            : NativeTheme.f("上下文 {0} / 压缩线 {1} · {2}%", usedStr, scaleStr, u.percent()));
                } else {
                    String scaleStr = formatCompactTokens(u.effectiveScale());
                    ctxPart = NativeTheme.t("上下文") + " " + usedStr + " / " + scaleStr + " · "
                        + (u.compacting() ? NativeTheme.t("正在压缩上下文…") : (u.percent() + "%"));
                }
            } else if (u.contextTokens() > 0) {
                ctxPart = NativeTheme.f("上下文 {0} · 容量未知", formatCompactTokens(u.contextTokens()));
            } else if (u.hasDisplayData()) {
                int line = u.effectiveCompactLine();
                if (line > 0) {
                    ctxPart = NativeTheme.f("上下文 {0} · 压缩线 {1}", "—", formatCompactTokens(line));
                } else if (u.contextWindow() > 0) {
                    ctxPart = NativeTheme.t("上下文") + " — / " + formatCompactTokens(u.contextWindow());
                }
            }
        }

        String qPart = formatQuotaPart(quota);

        if (!ctxPart.isEmpty() && !qPart.isEmpty()) return ctxPart + " · " + qPart;
        return !ctxPart.isEmpty() ? ctxPart : qPart;
    }

    private static String formatQuotaPart(ComposerModels.QuotaBrief quota) {
        if (quota == null || !quota.hasData()) return "";
        if (quota.fiveHourPct() >= 0.0 || quota.sevenDayPct() >= 0.0) {
            StringBuilder qsb = new StringBuilder();
            if (quota.fiveHourPct() >= 0.0) {
                qsb.append(NativeTheme.t("5 小时")).append(' ').append(Math.round(quota.fiveHourPct())).append('%');
            }
            if (quota.sevenDayPct() >= 0.0) {
                if (qsb.length() > 0) qsb.append(" · ");
                qsb.append(NativeTheme.t("每周")).append(' ').append(Math.round(quota.sevenDayPct())).append('%');
            }
            return qsb.toString();
        }
        return quota.shortLabel();
    }

    public static int resolveQuotaWarnLevel(ComposerModels.QuotaBrief quota) {
        if (quota == null || !quota.hasData()) return 0;
        double mx = Math.max(quota.fiveHourPct(), quota.sevenDayPct());
        if (mx >= 95.0) return 2;
        if (mx >= 80.0) return 1;
        return 0;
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

    public static String formatDisplayLabel(ContextUsageState u) {
        if (u == null) return "";
        if (u.compacting()) return NativeTheme.t("正在压缩上下文…");
        if (u.hasBarData()) return formatTokens(u.contextTokens()) + " / " + formatTokens(u.effectiveScale());
        if (u.contextTokens() > 0) {
            return NativeTheme.f("上下文 {0} · 容量未知", formatTokens(u.contextTokens()));
        }
        return "";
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

    private static String formatCompactTokens(int tokens) {
        if (tokens < 1000) return String.valueOf(Math.max(0, tokens));
        if (tokens < 9950) return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        if (tokens < 999_500) return Math.round(tokens / 1000.0) + "k";
        return String.format(Locale.ROOT, "%.2fM", tokens / 1_000_000.0);
    }
}
