package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.PrecomputedText;
import android.text.TextPaint;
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

    private static final class LayoutAdapter implements ParagraphGeometry.LineLayoutAccess {
        Layout layout;
        CharSequence text;
        TextPaint paint;

        void bind(Layout layout, CharSequence text, TextPaint paint) {
            this.layout = layout;
            this.text = text;
            this.paint = paint;
        }

        void clear() {
            this.layout = null;
            this.text = null;
            this.paint = null;
        }

        @Override public int getLineCount() { return layout.getLineCount(); }
        @Override public int getLineForOffset(int offset) { return layout.getLineForOffset(offset); }
        @Override public int getLineStart(int line) { return layout.getLineStart(line); }
        @Override public int getLineEnd(int line) { return layout.getLineEnd(line); }
        @Override public int getLineVisibleEnd(int line) { return layout.getLineVisibleEnd(line); }
        @Override public int getLineTop(int line) { return layout.getLineTop(line); }
        @Override public int getLineBottom(int line) { return layout.getLineBottom(line); }
        @Override public int getLineBaseline(int line) { return layout.getLineBaseline(line); }
        @Override public float getLineLeft(int line) { return layout.getLineLeft(line); }
        @Override public float getLineRight(int line) { return layout.getLineRight(line); }
        @Override public int getParagraphDirection(int line) { return layout.getParagraphDirection(line); }
        @Override public boolean isRtlCharAt(int offset) { return layout.isRtlCharAt(offset); }
        @Override public float getPrimaryHorizontal(int offset) { return layout.getPrimaryHorizontal(offset); }
        @Override public float getSecondaryHorizontal(int offset) { return layout.getSecondaryHorizontal(offset); }
        @Override public boolean isLowSurrogateAt(int offset) { return Character.isLowSurrogate(text.charAt(offset)); }
        @Override public float measureText(int start, int end) {
            return Layout.getDesiredWidth(text, start, end, paint);
        }
    }

    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linkUnderlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // 预分配复用缓冲：仅在 onLayout 中使用，onDraw / rebuildGeometry 绝不 new 对象
    private final Paint.FontMetricsInt tmpFm = new Paint.FontMetricsInt();
    private final LayoutAdapter layoutAdapter = new LayoutAdapter();
    private float curPadL;
    private float curPadT;

    private int[] codeRanges = EMPTY_RANGES;
    private float[] pillRects = new float[32];
    private int pillFloatCount;

    private int selStart = -1;
    private int selEnd = -1;
    private float[] selRects = new float[16];
    private int selFloatCount;

    private float pillRadiusPx;
    private float pillPadHPx;
    private float pillPadVPx;
    private float pillMinGapPx;
    private float linkUnderlineStrokePx;
    private float linkUnderlineOffsetPx;
    private float[] linkUnderlines = new float[16];
    private int linkUnderlineCount;
    private boolean geometryDirty = true;
    private int lastLayoutWidth = -1;
    private int lastLayoutHeight = -1;
    private long bindGen;
    private NativeTheme boundTheme;
    private CharSequence lastBoundSource;

    private List<InlineSpan> linkSpans = List.of();
    private Consumer<String> onLinkClick;
    private Runnable onRenderCrash;

    private final ParagraphGeometry.BoxSink pillSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        int baseline = layout.getLineBaseline(line);
        float lineTop = layout.getLineTop(line);
        float lineBot = layout.getLineBottom(line);
        float t = Math.max(lineTop, baseline + tmpFm.ascent - pillPadVPx);
        float b = Math.min(lineBot, baseline + tmpFm.descent + pillPadVPx);
        appendPill(
            curPadL + left - pillPadHPx,
            curPadT + t,
            curPadL + right + pillPadHPx,
            curPadT + b
        );
    };
    private final ParagraphGeometry.BoxSink selSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        appendSel(
            curPadL + left,
            curPadT + layout.getLineTop(line),
            curPadL + right,
            curPadT + layout.getLineBottom(line)
        );
    };
    private final ParagraphGeometry.BoxSink linkSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        float y = ParagraphGeometry.computeLinkUnderlineY(
            layout.getLineBaseline(line),
            layout.getLineBottom(line),
            tmpFm.descent,
            linkUnderlineOffsetPx,
            linkUnderlineStrokePx
        );
        appendLinkUnderline(curPadL + left, curPadT + y, curPadL + right);
    };

    private float downX, downY;
    private long downAt;
    private boolean trackingTap;
    private final int touchSlop;

    public ParagraphTextView(Context ctx) {
        super(ctx);
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        float density = ctx.getResources().getDisplayMetrics().density;
        this.pillMinGapPx = 1.5f * density;
        this.linkUnderlineStrokePx = Math.max(1f, 1.1f * density);
        this.linkUnderlineOffsetPx = 2.0f * density;
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        selPaint.setStyle(Paint.Style.FILL);
        linkUnderlinePaint.setStyle(Paint.Style.STROKE);
        linkUnderlinePaint.setStrokeCap(Paint.Cap.BUTT);
        linkUnderlinePaint.setStrokeWidth(linkUnderlineStrokePx);
        setIncludeFontPadding(false);
    }

    public long nextBindGen() {
        return ++bindGen;
    }

    public long currentBindGen() {
        return bindGen;
    }

    public void applyTheme(NativeTheme theme) {
        if (theme == null || boundTheme == theme) return;
        boundTheme = theme;
        lastBoundSource = null;
        pillFillPaint.setColor(theme.inlineCodeBg);
        pillStrokePaint.setColor(theme.inlineCodeBorder);
        pillStrokePaint.setStrokeWidth(Math.max(1f, theme.dpF(0.75f)));
        selPaint.setColor(theme.selectionBg);
        pillRadiusPx = theme.dpF(5f);
        pillPadHPx = theme.dpF(2.2f);
        pillPadVPx = theme.dpF(1.2f);
        pillMinGapPx = theme.dpF(1.5f);
        linkUnderlineStrokePx = Math.max(1f, theme.dpF(1.1f));
        linkUnderlineOffsetPx = theme.dpF(2.0f);
        linkUnderlinePaint.setColor(theme.accent);
        linkUnderlinePaint.setStrokeWidth(linkUnderlineStrokePx);
        geometryDirty = true;
    }

    @Override
    public void setTextSize(int unit, float size) {
        float prev = getTextSize();
        super.setTextSize(unit, size);
        if (getTextSize() != prev) {
            geometryDirty = true;
            lastBoundSource = null;
        }
    }

    @Override
    public void setTypeface(Typeface tf) {
        Typeface prev = getTypeface();
        super.setTypeface(tf);
        if (!Objects.equals(getTypeface(), prev)) {
            geometryDirty = true;
            lastBoundSource = null;
        }
    }

    @Override
    public void setTypeface(Typeface tf, int style) {
        Typeface prev = getTypeface();
        super.setTypeface(tf, style);
        if (!Objects.equals(getTypeface(), prev)) {
            geometryDirty = true;
            lastBoundSource = null;
        }
    }

    public void setOnRenderCrash(Runnable r) {
        this.onRenderCrash = r;
    }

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
        geometryDirty = true;
        if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(true);
    }

    /** 严守 SDK>=28 与 TextMetricsParams 一致性后再落 PrecomputedText，避免主线程抛 IllegalArgumentException。 */
    public void setRichContent(CharSequence text, int[] ranges, Object precomputed) {
        int[] nextRanges = ranges == null ? EMPTY_RANGES : ranges;
        boolean samePrecomputed = precomputed != null && lastBoundSource == precomputed
            && getText() != null && Arrays.equals(this.codeRanges, nextRanges);
        boolean samePlain = precomputed == null && text != null && getText() != null
            && (lastBoundSource == text
                || (text instanceof String str && lastBoundSource instanceof String prevStr && str.equals(prevStr)))
            && Arrays.equals(this.codeRanges, nextRanges);
        if (samePrecomputed || samePlain) return;

        this.codeRanges = nextRanges;
        this.geometryDirty = true;
        this.pillFloatCount = 0;
        this.selFloatCount = 0;
        this.linkUnderlineCount = 0;
        if (Build.VERSION.SDK_INT >= 28 && precomputed instanceof PrecomputedText pt
                && pt.getParams().equals(getTextMetricsParams())) {
            setText(pt);
            this.lastBoundSource = pt;
        } else {
            setText(text);
            this.lastBoundSource = text;
        }
        if (getLayout() != null && !isLayoutRequested()) safeRebuildGeometry(false);
    }

    /** 根据屏幕局部坐标换算 UTF-16 字符偏移（供跨块鼠/笔选字控制器使用）。 */
    public int charOffsetAt(float viewX, float viewY) {
        Layout layout = getLayout();
        if (layout == null || getText().length() == 0) return -1;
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
            pillFloatCount = 0;
            selFloatCount = 0;
            linkUnderlineCount = 0;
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
        pillFloatCount = 0;
        selFloatCount = 0;
        linkUnderlineCount = 0;
        if (!needsGeometryPass(codeRanges, selStart, selEnd, linkSpans)) return;
        Layout layout = getLayout();
        CharSequence txt = getText();
        if (layout == null || txt == null || txt.length() == 0) return;

        int textLen = txt.length();
        int lw = layout.getWidth();
        int lh = layout.getHeight();
        if (lw <= 0 || lh <= 0) return;

        curPadL = getTotalPaddingLeft() - getScrollX();
        curPadT = getTotalPaddingTop() - getScrollY();
        getPaint().getFontMetricsInt(tmpFm);
        layoutAdapter.bind(layout, txt, getPaint());
        try {
            // 1. 行内代码圆角底框（纯行几何零 GC 分段）
            for (int i = 0; i + 1 < codeRanges.length; i += 2) {
                ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, codeRanges[i], codeRanges[i + 1], pillSink);
            }
            resolvePillOverlaps(pillRects, pillFloatCount, pillMinGapPx);

            // 2. 鼠/笔跨块选字高亮区间
            if (selEnd > selStart && selStart >= 0) {
                ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, selStart, selEnd, selSink);
            }

            // 3. BiDi 安全 1.1dp 链接下划线
            for (int i = 0, n = linkSpans.size(); i < n; i++) {
                InlineSpan sp = linkSpans.get(i);
                if (sp == null || !"link".equals(sp.kind())) continue;
                ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, sp.start(), sp.end(), linkSink);
            }
        } finally {
            layoutAdapter.clear();
        }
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

    private void appendPill(float l, float t, float r, float b) {
        if (pillFloatCount + 4 > pillRects.length) {
            pillRects = Arrays.copyOf(pillRects, pillRects.length * 2);
        }
        pillRects[pillFloatCount++] = l;
        pillRects[pillFloatCount++] = t;
        pillRects[pillFloatCount++] = r;
        pillRects[pillFloatCount++] = b;
    }

    private void appendSel(float l, float t, float r, float b) {
        if (selFloatCount + 4 > selRects.length) {
            selRects = Arrays.copyOf(selRects, selRects.length * 2);
        }
        selRects[selFloatCount++] = l;
        selRects[selFloatCount++] = t;
        selRects[selFloatCount++] = r;
        selRects[selFloatCount++] = b;
    }

    private void appendLinkUnderline(float x0, float y, float x1) {
        if (linkUnderlineCount + 3 > linkUnderlines.length) {
            linkUnderlines = Arrays.copyOf(linkUnderlines, linkUnderlines.length * 2);
        }
        linkUnderlines[linkUnderlineCount++] = x0;
        linkUnderlines[linkUnderlineCount++] = y;
        linkUnderlines[linkUnderlineCount++] = x1;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        try {
            // 0 GC：纯原始下标循环绘制行内代码圆角底框、选区高亮与链接下划线
            for (int i = 0; i < pillFloatCount; i += 4) {
                float l = pillRects[i], t = pillRects[i + 1], r = pillRects[i + 2], b = pillRects[i + 3];
                canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillFillPaint);
                canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillStrokePaint);
            }
            for (int i = 0; i < selFloatCount; i += 4) {
                canvas.drawRect(selRects[i], selRects[i + 1], selRects[i + 2], selRects[i + 3], selPaint);
            }
            for (int i = 0; i < linkUnderlineCount; i += 3) {
                canvas.drawLine(
                    linkUnderlines[i],
                    linkUnderlines[i + 1],
                    linkUnderlines[i + 2],
                    linkUnderlines[i + 1],
                    linkUnderlinePaint
                );
            }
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
        Layout layout = getLayout();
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
