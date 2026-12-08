package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.PrecomputedText;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.LineHeightSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.TextView;

import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 144Hz 零 GC 富文本段控件（严格遵循规格 §2.4.1 / §2.4.2 与护栏 2）：
 * - 行内代码圆角底框、跨块选字高亮与链接下划线均在 onLayout() 经 ParagraphGeometry 纯行几何
 *   拍平为原始 float[]（天然兼容 BiDi 混排与 minSdk 26，零 Region/Path 栅格化与 API 34+ PathIterator）；
 * - onDraw() 仅跑原始下标循环绘制，全程 0 对象分配；
 * - PrecomputedText 严格守卫 SDK_INT >= 28 且 getParams().equals(getTextMetricsParams())；
 * - 严禁调用 setTextIsSelectable，链接点击走轻量坐标命中，不劫持 RecyclerView 快甩手势。
 */
public final class ParagraphTextView extends TextView {
    private static final int[] EMPTY_RANGES = new int[0];

    private final Paint linkUnderlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ParagraphCanvasHelper canvasHelper;

    private int[] codeRanges = EMPTY_RANGES;
    private int selStart = -1;
    private int selEnd = -1;
    private boolean geometryDirty = true;
    private int lastLayoutWidth = -1;
    private int lastLayoutHeight = -1;
    private long bindGen;
    private NativeTheme boundTheme;
    private CharSequence lastBoundSource;
    private CharSequence activeText;
    private boolean fastDisplayMode;
    private ParagraphRenderCache.RenderEntry activeEntry;
    private int lastFastAvailW = -1;
    private int lastFastWidthMode;
    private boolean selectionDirty;

    public static void clearRenderCache() { ParagraphRenderCache.clear(); }

    private List<InlineSpan> linkSpans = List.of();
    private Consumer<String> onLinkClick;
    private Runnable onRenderCrash;

    private float downX, downY;
    private long downAt;
    private boolean trackingTap;
    private final int touchSlop;
    private float pillPadVPx;
    private int extraTopPadPx;
    private int extraBotPadPx;

    public ParagraphTextView(Context ctx) {
        super(ctx);
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        float density = ctx.getResources().getDisplayMetrics().density;
        this.pillPadVPx = ParagraphGeometry.inlineCodePadVDp() * density;
        this.canvasHelper = new ParagraphCanvasHelper(density);
        linkUnderlinePaint.setStyle(Paint.Style.STROKE);
        linkUnderlinePaint.setStrokeCap(Paint.Cap.BUTT);
        linkUnderlinePaint.setStrokeWidth(canvasHelper.defaultLinkStrokePx());
        setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= 23) {
            setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
            setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        }
    }

    public long nextBindGen() { return ++bindGen; }
    public long currentBindGen() { return bindGen; }

    public void applyTheme(NativeTheme theme) {
        if (theme == null || boundTheme == theme) return;
        NativeTheme prev = boundTheme;
        boundTheme = theme;
        boolean sameGeo = prev != null
            && prev.useSerif == theme.useSerif
            && Float.compare(prev.bodySp, theme.bodySp) == 0
            && Float.compare(prev.fontScale, theme.fontScale) == 0
            && Float.compare(prev.density, theme.density) == 0
            && Float.compare(prev.tokens.rules.inlineCodeCornerDp(), theme.tokens.rules.inlineCodeCornerDp()) == 0;
        pillPadVPx = theme.dpF(ParagraphGeometry.inlineCodePadVDp());
        float linkStrokePx = canvasHelper.applyTheme(theme);
        linkUnderlinePaint.setColor(theme.tokens.toolColor);
        linkUnderlinePaint.setStrokeWidth(linkStrokePx);
        if (!sameGeo) {
            lastBoundSource = null;
            activeEntry = null;
            syncCodeVerticalPadding();
            geometryDirty = true;
        } else {
            activeEntry = null;
            invalidate();
        }
    }

    public void setInUserBubble(boolean inUserBubble) {
        if (canvasHelper.setInUserBubble(inUserBubble)) {
            activeEntry = null;
            invalidate();
        }
    }

    @Override
    public void setTextColor(int color) {
        int prev = getCurrentTextColor();
        super.setTextColor(color);
        if (getCurrentTextColor() != prev) activeEntry = null;
    }

    @Override
    public CharSequence getText() {
        return fastDisplayMode && activeText != null ? activeText : super.getText();
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        int minV = codeRanges.length >= 2 ? (int) Math.ceil(pillPadVPx) : 0;
        extraTopPadPx = Math.max(0, minV - top);
        extraBotPadPx = Math.max(0, minV - bottom);
        super.setPadding(left, top + extraTopPadPx, right, bottom + extraBotPadPx);
    }

    private void syncCodeVerticalPadding() {
        int baseTop = Math.max(0, getPaddingTop() - extraTopPadPx);
        int baseBot = Math.max(0, getPaddingBottom() - extraBotPadPx);
        int minV = codeRanges.length >= 2 ? (int) Math.ceil(pillPadVPx) : 0;
        int needTop = Math.max(0, minV - baseTop);
        int needBot = Math.max(0, minV - baseBot);
        if (needTop != extraTopPadPx || needBot != extraBotPadPx) {
            extraTopPadPx = needTop;
            extraBotPadPx = needBot;
            super.setPadding(getPaddingLeft(), baseTop + needTop, getPaddingRight(), baseBot + needBot);
        }
    }

    @Override
    public void setTextSize(int unit, float size) {
        float prev = getTextSize();
        super.setTextSize(unit, size);
        if (getTextSize() != prev) { geometryDirty = true; lastBoundSource = null; activeEntry = null; }
    }

    @Override
    public void setTypeface(Typeface tf) {
        Typeface prev = getTypeface();
        super.setTypeface(tf);
        if (!Objects.equals(getTypeface(), prev)) { geometryDirty = true; lastBoundSource = null; activeEntry = null; }
    }

    @Override
    public void setTypeface(Typeface tf, int style) {
        Typeface prev = getTypeface();
        if (tf != null && tf == prev && style == Typeface.NORMAL && !getPaint().isFakeBoldText() && getPaint().getTextSkewX() == 0f) {
            return;
        }
        super.setTypeface(tf, style);
        if (!Objects.equals(getTypeface(), prev)) { geometryDirty = true; lastBoundSource = null; activeEntry = null; }
    }

    public void setOnRenderCrash(Runnable r) { this.onRenderCrash = r; }

    public void setLinkHandler(List<InlineSpan> links, Consumer<String> onClick) {
        this.onLinkClick = onClick;
        List<InlineSpan> nextLinks = links == null ? List.of() : links;
        if (!this.linkSpans.equals(nextLinks)) {
            this.linkSpans = nextLinks;
            geometryDirty = true;
            if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(true);
        }
    }

    public void setCodeRanges(int[] ranges) {
        int[] next = ranges == null ? EMPTY_RANGES : ranges;
        if (!Arrays.equals(this.codeRanges, next)) {
            this.codeRanges = next;
            syncCodeVerticalPadding();
            geometryDirty = true;
            if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(true);
        }
    }

    public void setSelectionRange(int start, int end) {
        int ns = start < 0 || end <= start ? -1 : start;
        int ne = ns < 0 ? -1 : end;
        if (ns == selStart && ne == selEnd) return;
        selStart = ns;
        selEnd = ne;
        if (fastDisplayMode) {
            selectionDirty = true;
            invalidate();
            return;
        }
        geometryDirty = true;
        if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(true);
    }

    /** 严守 SDK>=28 与 TextMetricsParams 一致性后再落 PrecomputedText，避免主线程抛 IllegalArgumentException。 */
    public void setRichContent(CharSequence text, int[] ranges, Object precomputed) {
        setRichContent(text, ranges, precomputed, null, null, false);
    }

    /** 合并写入富文本、胶囊区间与链接表，避免同次绑定触发二次 rebuildGeometry。 */
    public void setRichContent(
        CharSequence text, int[] ranges, Object precomputed, List<InlineSpan> links, Consumer<String> onClick
    ) {
        setRichContent(text, ranges, precomputed, links, onClick, true);
    }

    private void setRichContent(
        CharSequence text, int[] ranges, Object precomputed, List<InlineSpan> links, Consumer<String> onClick, boolean updateLinks
    ) {
        if (updateLinks) {
            this.onLinkClick = onClick;
            List<InlineSpan> nextLinks = links == null ? List.of() : links;
            if (!this.linkSpans.equals(nextLinks)) {
                this.linkSpans = nextLinks;
                this.geometryDirty = true;
            }
        }
        int[] nextRanges = ranges == null ? EMPTY_RANGES : ranges;
        boolean samePrecomputed = precomputed != null && lastBoundSource == precomputed
            && getText() != null && Arrays.equals(this.codeRanges, nextRanges);
        boolean samePlain = precomputed == null && text != null && getText() != null
            && (lastBoundSource == text
                || (text instanceof String str && lastBoundSource instanceof String prevStr && str.equals(prevStr))
                || isSameLineHeightOnlySpanned(lastBoundSource, text))
            && Arrays.equals(this.codeRanges, nextRanges);
        if (samePrecomputed || samePlain) {
            if (fastDisplayMode && geometryDirty) {
                activeEntry = null;
                geometryDirty = false;
                invalidate();
            } else if (!fastDisplayMode && geometryDirty && getLayout() != null && !isLayoutRequested()) {
                safeRebuildGeometry(true);
            }
            return;
        }

        this.codeRanges = nextRanges;
        syncCodeVerticalPadding();
        this.geometryDirty = true;
        this.selectionDirty = selStart >= 0 && selEnd > selStart;
        this.canvasHelper.clearCounts();
        CharSequence chosen;
        if (Build.VERSION.SDK_INT >= 28 && precomputed instanceof PrecomputedText pt
                && pt.getParams().equals(getTextMetricsParams())) {
            chosen = pt;
        } else {
            chosen = text == null ? "" : text;
        }
        this.lastBoundSource = chosen;
        if (canUseFastDisplay(chosen)) {
            this.fastDisplayMode = true;
            this.activeText = chosen;
            this.activeEntry = null;
            if (getWidth() > 0 && lastFastAvailW > 0 && lastFastWidthMode != 0) {
                ParagraphRenderCache.RenderKey probeKey = buildRenderKey(chosen, lastFastAvailW, lastFastWidthMode);
                ParagraphRenderCache.RenderEntry hit = ParagraphRenderCache.get(probeKey);
                if (hit != null && hit.measuredW == getWidth() && hit.measuredH == getHeight()) {
                    this.activeEntry = hit;
                    this.geometryDirty = false;
                    invalidate();
                    return;
                }
            }
            requestLayout();
            invalidate();
            return;
        }
        this.fastDisplayMode = false;
        this.activeText = null;
        this.activeEntry = null;
        setText(chosen);
        if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(false);
    }

    private boolean canUseFastDisplay(CharSequence txt) {
        if (txt == null || txt.length() == 0) return false;
        if (getLineSpacingExtra() != 0f || getLineSpacingMultiplier() != 1f) return false;
        int hGrav = getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK;
        return hGrav != Gravity.CENTER_HORIZONTAL && hGrav != Gravity.RIGHT && hGrav != Gravity.END;
    }

    private ParagraphRenderCache.RenderKey buildRenderKey(CharSequence txt, int availW, int widthMode) {
        return new ParagraphRenderCache.RenderKey(
            txt, availW, widthMode, getPaint(), getCurrentTextColor(),
            canvasHelper.pillFillColor(), canvasHelper.pillStrokeColor(), canvasHelper.pillRadiusPx(),
            linkUnderlinePaint.getColor(),
            getTotalPaddingLeft(), getTotalPaddingTop(), getTotalPaddingRight(), getTotalPaddingBottom(),
            codeRanges, linkSpans.size()
        );
    }

    @Override
    public int getBaseline() {
        if (fastDisplayMode && activeEntry != null && activeEntry.layout.getLineCount() > 0) {
            return getTotalPaddingTop() + activeEntry.layout.getLineBaseline(0);
        }
        return super.getBaseline();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (fastDisplayMode && activeText != null) {
            int wMode = MeasureSpec.getMode(widthMeasureSpec);
            try {
                int availW;
                int effMode = wMode;
                if (wMode == MeasureSpec.EXACTLY || wMode == MeasureSpec.AT_MOST) {
                    int specW = MeasureSpec.getSize(widthMeasureSpec);
                    int maxW = getMaxWidth();
                    int boundW = maxW > 0 && maxW < Integer.MAX_VALUE ? Math.min(specW, maxW) : specW;
                    availW = Math.max(1, boundW - getTotalPaddingLeft() - getTotalPaddingRight());
                    lastFastAvailW = availW;
                    lastFastWidthMode = wMode;
                } else {
                    float desired = Layout.getDesiredWidth(activeText, getPaint());
                    int maxW = getMaxWidth();
                    int cap = maxW > 0 && maxW < Integer.MAX_VALUE ? maxW : getResources().getDisplayMetrics().widthPixels;
                    availW = Math.max(1, Math.min(cap, (int) Math.ceil(desired)));
                    effMode = MeasureSpec.AT_MOST;
                }
                ParagraphRenderCache.RenderKey key = buildRenderKey(activeText, availW, effMode);
                activeEntry = ParagraphRenderCache.getOrBuild(
                    key, getPaint(), getCurrentTextColor(), canvasHelper, codeRanges, linkSpans,
                    getSuggestedMinimumWidth(), getSuggestedMinimumHeight());
                geometryDirty = false;
                setMeasuredDimension(
                    resolveSize(activeEntry.measuredW, widthMeasureSpec),
                    resolveSize(activeEntry.measuredH, heightMeasureSpec));
                return;
            } catch (Throwable t) {
                fastDisplayMode = false;
                activeEntry = null;
                setText(activeText);
                if (onRenderCrash != null) onRenderCrash.run();
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private static boolean isSameLineHeightOnlySpanned(CharSequence prev, CharSequence next) {
        if (!(prev instanceof Spanned sp) || !(next instanceof Spanned sn)) return false;
        if (sp.length() != sn.length() || !TextUtils.equals(sp, sn)) return false;
        Object[] pSpans = sp.getSpans(0, sp.length(), Object.class);
        Object[] nSpans = sn.getSpans(0, sn.length(), Object.class);
        return pSpans != null && nSpans != null && pSpans.length == 1 && nSpans.length == 1
            && pSpans[0] instanceof LineHeightSpan && pSpans[0].equals(nSpans[0]);
    }

    /** 根据屏幕局部坐标换算 UTF-16 字符偏移（供跨块鼠/笔选字控制器使用）。 */
    public int charOffsetAt(float viewX, float viewY) {
        Layout layout = activeEntry != null ? activeEntry.layout : getLayout();
        CharSequence txt = getText();
        if (layout == null || txt == null || txt.length() == 0) return -1;
        float x = Math.max(0f, viewX - getTotalPaddingLeft() + getScrollX());
        float y = Math.max(0f, viewY - getTotalPaddingTop() + getScrollY());
        int line = layout.getLineForVertical(Math.round(y));
        return layout.getOffsetForHorizontal(line, x);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int w = right - left;
        int h = bottom - top;
        if (fastDisplayMode) {
            lastLayoutWidth = w;
            lastLayoutHeight = h;
            return;
        }
        if (changed || geometryDirty || w != lastLayoutWidth || h != lastLayoutHeight) {
            lastLayoutWidth = w;
            lastLayoutHeight = h;
            safeRebuildGeometry(false);
        }
    }

    private void safeRebuildGeometry(boolean doInvalidate) {
        try {
            rebuildGeometry();
            if (doInvalidate) invalidate();
        } catch (Throwable t) {
            canvasHelper.clearCounts();
            if (onRenderCrash != null) onRenderCrash.run();
        }
    }

    /** 纯 JVM 可测几何计算守卫：仅当存在行内代码胶囊、选区或有效链接时才执行几何计算。 */
    public static boolean needsGeometryPass(int[] codeRanges, int selStart, int selEnd, List<InlineSpan> linkSpans) {
        if (codeRanges != null && codeRanges.length >= 2) return true;
        if (selEnd > selStart && selStart >= 0) return true;
        if (linkSpans != null) {
            for (int i = 0, n = linkSpans.size(); i < n; i++) {
                InlineSpan sp = linkSpans.get(i);
                if (sp != null && "link".equals(sp.kind()) && sp.end() > sp.start()) return true;
            }
        }
        return false;
    }

    private void rebuildGeometry() {
        geometryDirty = false;
        float padL = getTotalPaddingLeft() - getScrollX();
        float padT = getTotalPaddingTop() - getScrollY();
        canvasHelper.rebuild(getLayout(), getText(), getPaint(), padL, padT, getHeight(), codeRanges, selStart, selEnd, linkSpans);
    }

    /**
     * 纯 JVM 可测链接下划线 Y 坐标计算：基线下方偏移并对末行（includeFontPadding=false）做防裁切钳位。
     */
    public static float computeLinkUnderlineY(int baseline, int lineBottom, int descent, float minOffsetPx, float strokeWidthPx) {
        return ParagraphGeometry.computeLinkUnderlineY(baseline, lineBottom, descent, minOffsetPx, strokeWidthPx);
    }

    /**
     * 纯 JVM 可测行内代码胶囊防重叠裁剪：对同行（垂直重叠 > 1px）相邻胶囊按中点对分保留 minGapPx 间距。
     */
    public static void resolvePillOverlaps(float[] rects, int floatCount, float minGapPx) {
        if (rects == null || floatCount < 8) return;
        int limit = Math.min(floatCount, rects.length) & ~3;
        float gap = Math.max(0f, minGapPx);
        for (int i = 0; i < limit; i += 4) {
            for (int j = i + 4; j < limit; j += 4) {
                float overlapTop = Math.max(rects[i + 1], rects[j + 1]);
                float overlapBot = Math.min(rects[i + 3], rects[j + 3]);
                if (overlapBot <= overlapTop + 1f) continue;

                float midI = (rects[i] + rects[i + 2]) * 0.5f;
                float midJ = (rects[j] + rects[j + 2]) * 0.5f;
                int leftIdx = midI <= midJ ? i : j;
                int rightIdx = midI <= midJ ? j : i;

                if (rects[leftIdx + 2] > rects[rightIdx] - gap) {
                    float splitMid = (rects[leftIdx + 2] + rects[rightIdx]) * 0.5f;
                    float newRight = Math.max(rects[leftIdx] + 2f, splitMid - gap * 0.5f);
                    float newLeft = Math.min(rects[rightIdx + 2] - 2f, splitMid + gap * 0.5f);
                    rects[leftIdx + 2] = Math.min(rects[leftIdx + 2], newRight);
                    rects[rightIdx] = Math.max(rects[rightIdx], newLeft);
                }
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        try {
            if (fastDisplayMode && activeText != null) {
                if (activeEntry == null && lastFastAvailW > 0 && lastFastWidthMode != 0) {
                    ParagraphRenderCache.RenderKey key = buildRenderKey(activeText, lastFastAvailW, lastFastWidthMode);
                    activeEntry = ParagraphRenderCache.getOrBuild(
                        key, getPaint(), getCurrentTextColor(), canvasHelper, codeRanges, linkSpans,
                        getSuggestedMinimumWidth(), getSuggestedMinimumHeight());
                }
                if (activeEntry != null) {
                    if (selStart >= 0 && selEnd > selStart) {
                        if (selectionDirty) {
                            selectionDirty = false;
                            canvasHelper.rebuildSelectionOnly(activeEntry.layout, activeText, getPaint(),
                                getTotalPaddingLeft(), getTotalPaddingTop(), selStart, selEnd);
                        }
                        canvasHelper.drawSelectionOnly(canvas);
                    }
                    activeEntry.draw(canvas, canvasHelper, linkUnderlinePaint);
                    return;
                }
            }
            canvasHelper.draw(canvas, linkUnderlinePaint);
            super.onDraw(canvas);
        } catch (Throwable t) {
            if (onRenderCrash != null) onRenderCrash.run();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (onLinkClick != null && !linkSpans.isEmpty()) {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                downAt = event.getEventTime();
                trackingTap = findLinkAt(downX, downY) != null;
            } else if (act == MotionEvent.ACTION_MOVE && trackingTap) {
                if (Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop) {
                    trackingTap = false;
                }
            } else if (act == MotionEvent.ACTION_UP && trackingTap) {
                trackingTap = false;
                if (event.getEventTime() - downAt < ViewConfiguration.getLongPressTimeout()) {
                    String url = findLinkAt(event.getX(), event.getY());
                    if (url != null) {
                        cancelLongPress();
                        setPressed(false);
                        onLinkClick.accept(url);
                        return true;
                    }
                }
            } else if (act == MotionEvent.ACTION_CANCEL) {
                trackingTap = false;
            }
        }
        return super.onTouchEvent(event);
    }

    private String findLinkAt(float x, float y) {
        Layout layout = activeEntry != null ? activeEntry.layout : getLayout();
        CharSequence txt = getText();
        if (layout == null || txt == null || txt.length() == 0) return null;
        float lx = x - getTotalPaddingLeft() + getScrollX();
        float ly = y - getTotalPaddingTop() + getScrollY();
        if (ly < 0f || ly > layout.getHeight()) return null;
        int line = layout.getLineForVertical(Math.round(ly));
        if (ly < layout.getLineTop(line) || ly > layout.getLineBottom(line)) return null;
        if (lx < layout.getLineLeft(line) || lx > layout.getLineRight(line)) return null;
        int off = layout.getOffsetForHorizontal(line, lx);
        if (off < 0) return null;
        for (InlineSpan sp : linkSpans) {
            if ("link".equals(sp.kind()) && off >= sp.start() && off < sp.end() && !sp.arg().isEmpty()) {
                return sp.arg();
            }
        }
        return null;
    }
}
