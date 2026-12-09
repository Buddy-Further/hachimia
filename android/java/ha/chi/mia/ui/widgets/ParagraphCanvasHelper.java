package ha.chi.mia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.TextPaint;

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
    private final Paint fpathDashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fpathDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    private int curLinkStart;
    private int curLinkEnd;
    private int curLinkStyle;
    private boolean edgePadActive;
    private float[] pillRects = new float[32];
    private int pillFloatCount;
    private float[] selRects = new float[16];
    private int selFloatCount;
    private float[] linkUnderlines = new float[16];
    private int linkUnderlineCount;

    private float pillRadiusPx;
    private float pillPadHPx;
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
        int lineVisEnd = layout.getLineVisibleEnd(line);
        int segS = Math.max(curCodeStart, lineStart);
        int segE = Math.min(curCodeEnd, lineVisEnd);
        boolean segRtl = segS < txt.length() && layout.isRtlCharAt(segS);

        float expandL;
        float expandR;
        if (edgePadActive) {
            boolean startPad = !segRtl ? (segS > curCodeStart) : (segE < curCodeEnd);
            boolean endPad = !segRtl ? (segE < curCodeEnd) : (segS > curCodeStart);
            expandL = startPad ? pillPadHPx : 0f;
            expandR = endPad ? pillPadHPx : 0f;
        } else {
            expandL = pillPadHPx;
            expandR = pillPadHPx;
        }
        appendPill(Math.max(0f, curPadL + left - expandL), curPadT + t, curPadL + right + expandR, curPadT + b);
    };
    private final ParagraphGeometry.BoxSink selSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        appendSel(curPadL + left, curPadT + layout.getLineTop(line), curPadL + right, curPadT + layout.getLineBottom(line));
    };
    private final ParagraphGeometry.BoxSink linkSink = (left, right, line) -> {
        Layout layout = layoutAdapter.layout;
        float x0 = left, x1 = right;
        if (curLinkStyle == 2 && edgePadActive) {
            int segS = Math.max(curLinkStart, layout.getLineStart(line));
            int segE = Math.min(curLinkEnd, layout.getLineVisibleEnd(line));
            if (segS == curLinkStart) x0 += pillPadHPx;
            if (segE == curLinkEnd) x1 -= pillPadHPx;
            if (x1 <= x0) return;
        }
        float y = ParagraphGeometry.computeLinkUnderlineY(
            layout.getLineBaseline(line), layout.getLineBottom(line),
            tmpFm.descent, linkUnderlineOffsetPx, linkUnderlineStrokePx
        );
        appendLinkUnderline(curPadL + x0, curPadT + y, curPadL + x1, curLinkStyle);
    };

    ParagraphCanvasHelper(float density) {
        this.pillMinGapPx = 2.0f * density;
        this.linkUnderlineStrokePx = Math.max(1f, 0.9f * density);
        this.linkUnderlineOffsetPx = 2.0f * density;
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        selPaint.setStyle(Paint.Style.FILL);
        fpathDashPaint.setStyle(Paint.Style.STROKE);
        fpathDashPaint.setStrokeCap(Paint.Cap.BUTT);
        fpathDotPaint.setStyle(Paint.Style.STROKE);
        fpathDotPaint.setStrokeCap(Paint.Cap.BUTT);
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
        pillPadVPx = theme.dpF(ParagraphGeometry.inlineCodePadVDp());
        pillMinGapPx = theme.dpF(2.0f);
        linkUnderlineStrokePx = Math.max(1f, theme.dpF(0.9f));
        linkUnderlineOffsetPx = theme.dpF(2.0f);
        int fpathStroke = theme.borderPx(1f);
        fpathDashPaint.setColor(theme.accent);
        fpathDashPaint.setStrokeWidth(fpathStroke);
        fpathDashPaint.setPathEffect(new DashPathEffect(new float[] { theme.dpF(3.0f), theme.dpF(2.0f) }, 0f));
        fpathDotPaint.setColor(theme.accent);
        fpathDotPaint.setStrokeWidth(fpathStroke);
        fpathDotPaint.setPathEffect(new DashPathEffect(new float[] { theme.dpF(1.2f), theme.dpF(1.8f) }, 0f));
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

    void clearCounts() { pillFloatCount = 0; selFloatCount = 0; linkUnderlineCount = 0; }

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
        edgePadActive = boundTheme != null && boundTheme.density > 0f;
        paint.getFontMetricsInt(tmpFm);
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
                    curLinkStart = Math.max(0, Math.min(textLen, sp.start()));
                    curLinkEnd = Math.max(curLinkStart, Math.min(textLen, sp.end()));
                    boolean fpath = RichTextFormatter.isFilePathLink(sp.arg());
                    curLinkStyle = !fpath ? 0 : (isExactCodeRange(codeRanges, curLinkStart, curLinkEnd) ? 2 : 1);
                    ParagraphGeometry.emitRangeBoxes(layoutAdapter, textLen, curLinkStart, curLinkEnd, linkSink);
                }
            }
        } finally {
            layoutAdapter.clear();
        }
    }

    private static boolean isExactCodeRange(int[] codeRanges, int s, int e) {
        if (codeRanges == null) return false;
        for (int i = 0; i + 1 < codeRanges.length; i += 2) {
            if (codeRanges[i] == s && codeRanges[i + 1] == e) return true;
        }
        return false;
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
        for (int i = 0; i < linkUnderlineCount; i += 4) {
            int st = (int) linkUnderlines[i + 3];
            Paint p = st == 2 ? fpathDotPaint : (st == 1 ? fpathDashPaint : linkUnderlinePaint);
            canvas.drawLine(linkUnderlines[i], linkUnderlines[i + 1], linkUnderlines[i + 2], linkUnderlines[i + 1], p);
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

    private void appendLinkUnderline(float x0, float y, float x1, int style) {
        if (linkUnderlineCount + 4 > linkUnderlines.length) linkUnderlines = Arrays.copyOf(linkUnderlines, linkUnderlines.length * 2);
        linkUnderlines[linkUnderlineCount++] = x0; linkUnderlines[linkUnderlineCount++] = y;
        linkUnderlines[linkUnderlineCount++] = x1; linkUnderlines[linkUnderlineCount++] = style;
    }
}
