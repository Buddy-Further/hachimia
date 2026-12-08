package ha.chi.mia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ScaleXSpan;

import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.Arrays;
import java.util.List;

/**
 * ParagraphTextView 零 GC 行几何缓存与 Canvas 绘制辅助类（行内代码胶囊、选区高亮与链接下划线）。
 */
final class ParagraphCanvasHelper {
    private static final class LayoutAdapter implements ParagraphGeometry.LineLayoutAccess {
        Layout layout;
        CharSequence text;
        TextPaint paint;
        boolean textAllLtr;

        void bind(Layout layout, CharSequence text, TextPaint paint, boolean textAllLtr) {
            this.layout = layout; this.text = text; this.paint = paint; this.textAllLtr = textAllLtr;
        }
        void clear() { this.layout = null; this.text = null; this.paint = null; this.textAllLtr = false; }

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
        @Override public float measureText(int start, int end) { return Layout.getDesiredWidth(text, start, end, paint); }
        @Override public boolean isLineUniformLtr(int line) {
            return textAllLtr && layout.getParagraphDirection(line) == Layout.DIR_LEFT_TO_RIGHT;
        }
    }

    private static boolean scanAllLtr(CharSequence txt) {
        if (txt == null) return true;
        for (int i = 0, n = txt.length(); i < n; i++) {
            char ch = txt.charAt(i);
            if ((ch >= 0x0590 && ch <= 0x08FF) || (ch >= 0x200E && ch <= 0x2069)
                || (ch >= 0xD800 && ch <= 0xDFFF) || (ch >= 0xFB1D && ch <= 0xFEFC)) {
                return false;
            }
        }
        return true;
    }

    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetricsInt tmpFm = new Paint.FontMetricsInt();
    private final TextPaint monoCodePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetricsInt monoFm = new Paint.FontMetricsInt();
    private final LayoutAdapter layoutAdapter = new LayoutAdapter();
    private Typeface monoTypeface;
    private NativeTheme boundTheme;
    private boolean inUserBubble;

    private float curPadL;
    private float curPadT;
    private int curViewHeight;
    private int curCodeStart;
    private int curCodeEnd;
    private float curSpaceWidthPx;
    private float[] pillRects = new float[32];
    private int pillFloatCount;
    private float[] selRects = new float[16];
    private int selFloatCount;
    private float[] linkUnderlines = new float[16];
    private int linkUnderlineCount;

    private float pillRadiusPx;
    private float pillPadHPx;
    private float pillTightPadHPx;
    private float spaceMarginPx;
    private float pillPadVPx;
    private float pillMinGapPx;
    private float linkUnderlineStrokePx;
    private float linkUnderlineOffsetPx;

    private final ParagraphGeometry.BoxSink pillSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        CharSequence txt = layoutAdapter.text;
        int baseline = layout.getLineBaseline(line);
        int lineCount = layout.getLineCount();
        float minT = (line == 0) ? -curPadT : layout.getLineTop(line);
        float maxB = (line == lineCount - 1 && curViewHeight > 0)
            ? (curViewHeight - curPadT)
            : layout.getLineBottom(line);
        float t = Math.max(minT, baseline + monoFm.ascent - pillPadVPx);
        float b = Math.min(maxB, baseline + monoFm.descent + pillPadVPx);
        if (b <= t + 1f) return;

        int lineStart = layout.getLineStart(line);
        int lineEnd = layout.getLineEnd(line);
        int lineVisEnd = layout.getLineVisibleEnd(line);
        int segS = Math.max(curCodeStart, lineStart);
        int segE = Math.min(curCodeEnd, lineVisEnd);
        boolean segRtl = segS < txt.length() && layout.isRtlCharAt(segS);

        float expandL;
        float expandR;
        if (!segRtl) {
            expandL = computeExpandBefore(layout, txt, line, lineStart, segS, left, false);
            expandR = computeExpandAfter(layout, txt, line, lineEnd, lineVisEnd, segE, right, false);
        } else {
            expandL = computeExpandAfter(layout, txt, line, lineEnd, lineVisEnd, segE, left, true);
            expandR = computeExpandBefore(layout, txt, line, lineStart, segS, right, true);
        }
        appendPill(Math.max(0f, curPadL + left - expandL), curPadT + t, curPadL + right + expandR, curPadT + b);
    };
    private final ParagraphGeometry.BoxSink selSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        appendSel(curPadL + left, curPadT + layout.getLineTop(line), curPadL + right, curPadT + layout.getLineBottom(line));
    };
    private final ParagraphGeometry.BoxSink linkSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        float y = ParagraphGeometry.computeLinkUnderlineY(
            layout.getLineBaseline(line), layout.getLineBottom(line),
            tmpFm.descent, linkUnderlineOffsetPx, linkUnderlineStrokePx
        );
        appendLinkUnderline(curPadL + left, curPadT + y, curPadL + right);
    };

    ParagraphCanvasHelper(float density) {
        this.pillTightPadHPx = 2.4f * density;
        this.spaceMarginPx = 1.6f * density;
        this.pillMinGapPx = 2.0f * density;
        this.linkUnderlineStrokePx = Math.max(1f, 1.1f * density);
        this.linkUnderlineOffsetPx = 2.0f * density;
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        selPaint.setStyle(Paint.Style.FILL);
    }

    float defaultLinkStrokePx() {
        return linkUnderlineStrokePx;
    }

    float applyTheme(NativeTheme theme) {
        boundTheme = theme;
        monoTypeface = theme.monoTypeface;
        pillFillPaint.setColor(inUserBubble ? theme.tokens.bg4 : theme.inlineCodeBg);
        pillStrokePaint.setColor(theme.inlineCodeBorder);
        float borderDp = theme.tokens.rules.inlineCodeBorderDp();
        pillStrokePaint.setStrokeWidth(borderDp > 0f ? Math.max(1f, theme.dpF(borderDp)) : 0f);
        selPaint.setColor(theme.selectionBg);
        pillRadiusPx = theme.dpF(theme.tokens.rules.inlineCodeCornerDp());
        pillPadHPx = theme.dpF(ParagraphGeometry.inlineCodePadHDp());
        pillTightPadHPx = theme.dpF(2.4f);
        spaceMarginPx = theme.dpF(1.6f);
        pillPadVPx = theme.dpF(ParagraphGeometry.inlineCodePadVDp());
        pillMinGapPx = theme.dpF(2.0f);
        linkUnderlineStrokePx = Math.max(1f, theme.dpF(1.1f));
        linkUnderlineOffsetPx = theme.dpF(2.0f);
        return linkUnderlineStrokePx;
    }

    boolean setInUserBubble(boolean next) {
        if (this.inUserBubble == next) return false;
        this.inUserBubble = next;
        if (boundTheme != null) {
            pillFillPaint.setColor(next ? boundTheme.tokens.bg4 : boundTheme.inlineCodeBg);
        }
        return true;
    }

    int pillFillColor() { return pillFillPaint.getColor(); }
    int pillStrokeColor() { return pillStrokePaint.getStrokeWidth() > 0f ? pillStrokePaint.getColor() : 0; }
    float pillRadiusPx() { return pillRadiusPx; }
    int pillFloatCount() { return pillFloatCount; }
    int linkUnderlineCount() { return linkUnderlineCount; }
    float[] copyPills() { return pillFloatCount > 0 ? Arrays.copyOf(pillRects, pillFloatCount) : null; }
    float[] copyLinks() { return linkUnderlineCount > 0 ? Arrays.copyOf(linkUnderlines, linkUnderlineCount) : null; }

    void clearCounts() { pillFloatCount = 0; selFloatCount = 0; linkUnderlineCount = 0; }

    void rebuildSelectionOnly(Layout layout, CharSequence txt, TextPaint paint, float padL, float padT, int selStart, int selEnd) {
        selFloatCount = 0;
        if (layout == null || txt == null || selStart < 0 || selEnd <= selStart) return;
        curPadL = padL; curPadT = padT;
        layoutAdapter.bind(layout, txt, paint, scanAllLtr(txt));
        try {
            ParagraphGeometry.emitRangeBoxes(layoutAdapter, txt.length(), selStart, selEnd, selSink);
        } finally {
            layoutAdapter.clear();
        }
    }

    void drawSelectionOnly(Canvas canvas) {
        for (int i = 0; i < selFloatCount; i += 4) {
            canvas.drawRect(selRects[i], selRects[i + 1], selRects[i + 2], selRects[i + 3], selPaint);
        }
    }

    void drawCachedGeometry(
        Canvas canvas, float[] pills, int pCount, float[] links, int lCount, Paint linkUnderlinePaint
    ) {
        boolean drawPillStroke = pillStrokePaint.getStrokeWidth() > 0f && (pillStrokePaint.getColor() >>> 24) != 0;
        if (pills != null && pCount >= 4) {
            for (int i = 0; i < pCount; i += 4) {
                float l = pills[i], t = pills[i + 1], r = pills[i + 2], b = pills[i + 3];
                if (pillRadiusPx > 0f) {
                    canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillFillPaint);
                    if (drawPillStroke) canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillStrokePaint);
                } else {
                    canvas.drawRect(l, t, r, b, pillFillPaint);
                    if (drawPillStroke) canvas.drawRect(l, t, r, b, pillStrokePaint);
                }
            }
        }
        if (links != null && lCount >= 3) {
            for (int i = 0; i < lCount; i += 3) {
                canvas.drawLine(links[i], links[i + 1], links[i + 2], links[i + 1], linkUnderlinePaint);
            }
        }
    }

    void rebuild(
        Layout layout, CharSequence txt, TextPaint paint, float padL, float padT, int viewHeight,
        int[] codeRanges, int selStart, int selEnd, List<InlineSpan> linkSpans
    ) {
        clearCounts();
        if (!ParagraphTextView.needsGeometryPass(codeRanges, selStart, selEnd, linkSpans)) return;
        if (layout == null || txt == null || txt.length() == 0) return;
        int textLen = txt.length();
        if (layout.getWidth() <= 0 || layout.getHeight() <= 0) return;

        curPadL = padL;
        curPadT = padT;
        curViewHeight = viewHeight;
        paint.getFontMetricsInt(tmpFm);
        curSpaceWidthPx = paint.measureText(" ");
        monoCodePaint.set(paint);
        if (monoTypeface != null) monoCodePaint.setTypeface(monoTypeface);
        boolean serifCtx = !inUserBubble && boundTheme != null && boundTheme.useSerif;
        monoCodePaint.setTextSize(paint.getTextSize() * RichTextFormatter.inlineCodeRelativeSize(serifCtx));
        monoCodePaint.getFontMetricsInt(monoFm);

        boolean allLtr = scanAllLtr(txt);
        try {
            if (codeRanges != null && codeRanges.length >= 2) {
                layoutAdapter.bind(layout, txt, monoCodePaint, allLtr);
                for (int i = 0; i + 1 < codeRanges.length; i += 2) {
                    curCodeStart = Math.max(0, Math.min(textLen, codeRanges[i]));
                    curCodeEnd = Math.max(curCodeStart, Math.min(textLen, codeRanges[i + 1]));
                    if (curCodeEnd > curCodeStart) {
                        ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, curCodeStart, curCodeEnd, pillSink);
                    }
                }
                ParagraphTextView.resolvePillOverlaps(pillRects, pillFloatCount, pillMinGapPx);
            }
            layoutAdapter.bind(layout, txt, paint, allLtr);
            if (selEnd > selStart && selStart >= 0) {
                ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, selStart, selEnd, selSink);
            }
            for (int i = 0, n = linkSpans.size(); i < n; i++) {
                InlineSpan sp = linkSpans.get(i);
                if (sp != null && "link".equals(sp.kind())) {
                    ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, sp.start(), sp.end(), linkSink);
                }
            }
        } finally {
            layoutAdapter.clear();
        }
    }

    private float computeExpandBefore(
        Layout layout, CharSequence txt, int line, int lineStart, int segS, float edgeX, boolean rtlEdge
    ) {
        if (segS > curCodeStart || segS <= lineStart) return pillPadHPx;
        char prevCh = txt.charAt(segS - 1);
        if (!Character.isWhitespace(prevCh)) return pillTightPadHPx;
        float gapW = measureSpaceWidthAt(txt, segS - 1, prevCh);
        return gapW > 0f ? Math.min(pillPadHPx, Math.max(pillTightPadHPx, gapW - spaceMarginPx)) : pillTightPadHPx;
    }

    private float computeExpandAfter(
        Layout layout, CharSequence txt, int line, int lineEnd, int lineVisEnd, int segE, float edgeX, boolean rtlEdge
    ) {
        if (segE < curCodeEnd || segE >= lineVisEnd) return pillPadHPx;
        char nextCh = txt.charAt(segE);
        if (!Character.isWhitespace(nextCh)) return pillTightPadHPx;
        float gapW = measureSpaceWidthAt(txt, segE, nextCh);
        return gapW > 0f ? Math.min(pillPadHPx, Math.max(pillTightPadHPx, gapW - spaceMarginPx)) : pillTightPadHPx;
    }

    private float measureSpaceWidthAt(CharSequence txt, int idx, char ch) {
        float w = ch == ' ' ? curSpaceWidthPx : layoutAdapter.measureText(idx, idx + 1);
        if (ch == ' ' && txt instanceof Spanned sp) {
            ScaleXSpan[] sx = sp.getSpans(idx, idx + 1, ScaleXSpan.class);
            if (sx != null && sx.length > 0) {
                for (int i = 0; i < sx.length; i++) w *= sx[i].getScaleX();
            }
        }
        return w;
    }

    void draw(Canvas canvas, Paint linkUnderlinePaint) {
        boolean drawPillStroke = pillStrokePaint.getStrokeWidth() > 0f && (pillStrokePaint.getColor() >>> 24) != 0;
        for (int i = 0; i < pillFloatCount; i += 4) {
            float l = pillRects[i], t = pillRects[i + 1], r = pillRects[i + 2], b = pillRects[i + 3];
            if (pillRadiusPx > 0f) {
                canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillFillPaint);
                if (drawPillStroke) canvas.drawRoundRect(l, t, r, b, pillRadiusPx, pillRadiusPx, pillStrokePaint);
            } else {
                canvas.drawRect(l, t, r, b, pillFillPaint);
                if (drawPillStroke) canvas.drawRect(l, t, r, b, pillStrokePaint);
            }
        }
        for (int i = 0; i < selFloatCount; i += 4) {
            canvas.drawRect(selRects[i], selRects[i + 1], selRects[i + 2], selRects[i + 3], selPaint);
        }
        for (int i = 0; i < linkUnderlineCount; i += 3) {
            canvas.drawLine(linkUnderlines[i], linkUnderlines[i + 1], linkUnderlines[i + 2], linkUnderlines[i + 1], linkUnderlinePaint);
        }
    }

    private void appendPill(float l, float t, float r, float b) {
        if (pillFloatCount + 4 > pillRects.length) pillRects = Arrays.copyOf(pillRects, pillRects.length * 2);
        pillRects[pillFloatCount++] = l; pillRects[pillFloatCount++] = t;
        pillRects[pillFloatCount++] = r; pillRects[pillFloatCount++] = b;
    }

    private void appendSel(float l, float t, float r, float b) {
        if (selFloatCount + 4 > selRects.length) selRects = Arrays.copyOf(selRects, selRects.length * 2);
        selRects[selFloatCount++] = l; selRects[selFloatCount++] = t;
        selRects[selFloatCount++] = r; selRects[selFloatCount++] = b;
    }

    private void appendLinkUnderline(float x0, float y, float x1) {
        if (linkUnderlineCount + 3 > linkUnderlines.length) linkUnderlines = Arrays.copyOf(linkUnderlines, linkUnderlines.length * 2);
        linkUnderlines[linkUnderlineCount++] = x0; linkUnderlines[linkUnderlineCount++] = y;
        linkUnderlines[linkUnderlineCount++] = x1;
    }
}
