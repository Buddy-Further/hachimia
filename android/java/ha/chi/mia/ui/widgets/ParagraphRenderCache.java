package ha.chi.mia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ha.chi.mia.ui.model.InlineSpan;

/**
 * 144Hz 段落 StaticLayout + 胶囊/链接几何 + RenderNode 显示列表有界 LRU 缓存：
 * - 彻底避免 RecyclerView 复用与秒切会话时重复执行 StaticLayout 断行、getPrimaryHorizontal 几何计算与 TextLine.draw 文本塑形；
 * - 每个缓存条目独立快照 TextPaint 副本，跨 ViewHolder 复用与换肤零状态污染；
 * - 淘汰与 onTrimMemory 时主动调用 RenderNode.discardDisplayList()，内存严格有界。
 */
final class ParagraphRenderCache {
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_CACHEABLE_LEN = 4096;

    static final class RenderKey {
        final CharSequence text;
        final boolean isString;
        final int availW;
        final int widthMode;
        final int textSizeBits;
        final int letterSpacingBits;
        final Typeface typeface;
        final int fgColor;
        final int pillFillColor;
        final int pillStrokeColor;
        final int pillRadiusBits;
        final int linkColor;
        final int padL, padT, padR, padB;
        final int codeRangesHash;
        final int linkCount;
        final int hash;

        RenderKey(
            CharSequence text, int availW, int widthMode, TextPaint paint, int fgColor,
            int pillFillColor, int pillStrokeColor, float pillRadiusPx, int linkColor,
            int padL, int padT, int padR, int padB, int[] codeRanges, int linkCount
        ) {
            this.text = text;
            this.isString = text instanceof String;
            this.availW = availW;
            this.widthMode = widthMode;
            this.textSizeBits = Float.floatToRawIntBits(paint.getTextSize());
            this.letterSpacingBits = Float.floatToRawIntBits(paint.getLetterSpacing());
            this.typeface = paint.getTypeface();
            this.fgColor = fgColor;
            this.pillFillColor = pillFillColor;
            this.pillStrokeColor = pillStrokeColor;
            this.pillRadiusBits = Float.floatToRawIntBits(pillRadiusPx);
            this.linkColor = linkColor;
            this.padL = padL;
            this.padT = padT;
            this.padR = padR;
            this.padB = padB;
            this.codeRangesHash = codeRanges == null || codeRanges.length == 0 ? 0 : Arrays.hashCode(codeRanges);
            this.linkCount = linkCount;
            int h = isString ? text.hashCode() : System.identityHashCode(text);
            h = 31 * h + availW;
            h = 31 * h + widthMode;
            h = 31 * h + textSizeBits;
            h = 31 * h + letterSpacingBits;
            h = 31 * h + System.identityHashCode(typeface);
            h = 31 * h + fgColor;
            h = 31 * h + pillFillColor;
            h = 31 * h + pillStrokeColor;
            h = 31 * h + pillRadiusBits;
            h = 31 * h + linkColor;
            h = 31 * h + (padL << 16 ^ padT << 8 ^ padR << 4 ^ padB);
            h = 31 * h + codeRangesHash;
            h = 31 * h + linkCount;
            this.hash = h;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof RenderKey k)) return false;
            if (hash != k.hash || availW != k.availW || widthMode != k.widthMode
                || textSizeBits != k.textSizeBits || letterSpacingBits != k.letterSpacingBits
                || typeface != k.typeface || fgColor != k.fgColor
                || pillFillColor != k.pillFillColor || pillStrokeColor != k.pillStrokeColor
                || pillRadiusBits != k.pillRadiusBits || linkColor != k.linkColor
                || padL != k.padL || padT != k.padT || padR != k.padR || padB != k.padB
                || codeRangesHash != k.codeRangesHash || linkCount != k.linkCount) {
                return false;
            }
            if (text == k.text) return true;
            return isString && k.isString && text.equals(k.text);
        }
    }

    static final class RenderEntry {
        final StaticLayout layout;
        final int measuredW;
        final int measuredH;
        final int padL;
        final int padT;
        final float[] pillRects;
        final int pillFloatCount;
        final float[] linkUnderlines;
        final int linkUnderlineCount;
        private Object displayList;

        RenderEntry(
            StaticLayout layout, int measuredW, int measuredH, int padL, int padT,
            float[] pillRects, int pillFloatCount, float[] linkUnderlines, int linkUnderlineCount
        ) {
            this.layout = layout;
            this.measuredW = measuredW;
            this.measuredH = measuredH;
            this.padL = padL;
            this.padT = padT;
            this.pillRects = pillRects;
            this.pillFloatCount = pillFloatCount;
            this.linkUnderlines = linkUnderlines;
            this.linkUnderlineCount = linkUnderlineCount;
        }

        void draw(Canvas canvas, ParagraphCanvasHelper helper, Paint linkUnderlinePaint) {
            if (Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated() && measuredW > 0 && measuredH > 0) {
                RenderNode rn = (RenderNode) displayList;
                if (rn == null || !rn.hasDisplayList()) {
                    if (rn == null) {
                        rn = new RenderNode("ParaCache");
                        displayList = rn;
                    }
                    rn.setPosition(0, 0, measuredW, measuredH);
                    RecordingCanvas rc = rn.beginRecording(measuredW, measuredH);
                    try {
                        helper.drawCachedGeometry(rc, pillRects, pillFloatCount,
                            linkUnderlines, linkUnderlineCount, linkUnderlinePaint);
                        rc.save();
                        rc.translate(padL, padT);
                        layout.draw(rc);
                        rc.restore();
                    } finally {
                        rn.endRecording();
                    }
                }
                canvas.drawRenderNode(rn);
                return;
            }
            helper.drawCachedGeometry(canvas, pillRects, pillFloatCount,
                linkUnderlines, linkUnderlineCount, linkUnderlinePaint);
            canvas.save();
            canvas.translate(padL, padT);
            layout.draw(canvas);
            canvas.restore();
        }

        void release() {
            if (Build.VERSION.SDK_INT >= 29 && displayList instanceof RenderNode rn) {
                rn.discardDisplayList();
            }
            displayList = null;
        }
    }

    private static final Map<RenderKey, RenderEntry> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<RenderKey, RenderEntry> eldest) {
            if (size() > MAX_ENTRIES) {
                if (eldest.getValue() != null) eldest.getValue().release();
                return true;
            }
            return false;
        }
    };

    private ParagraphRenderCache() {}

    static RenderEntry get(RenderKey key) {
        if (key == null || key.text == null || key.text.length() > MAX_CACHEABLE_LEN) return null;
        synchronized (CACHE) { return CACHE.get(key); }
    }

    static RenderEntry getOrBuild(
        RenderKey key, TextPaint srcPaint, int fgColor, ParagraphCanvasHelper helper,
        int[] codeRanges, List<InlineSpan> linkSpans, int minW, int minH
    ) {
        RenderEntry hit = get(key);
        if (hit != null) return hit;

        TextPaint paintSnap = new TextPaint(srcPaint);
        paintSnap.setColor(fgColor);
        StaticLayout layout = buildStaticLayout(key.text, paintSnap, key.availW);
        int innerW = key.availW;
        if (key.widthMode == View.MeasureSpec.AT_MOST) {
            float maxLineW = 0f;
            int lc = layout.getLineCount();
            for (int i = 0; i < lc; i++) {
                float lw = layout.getLineWidth(i);
                if (lw > maxLineW) maxLineW = lw;
            }
            int tightW = Math.max(1, Math.min(key.availW, (int) Math.ceil(maxLineW)));
            if (tightW < innerW && lc > 0 && layout.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT) {
                layout = buildStaticLayout(key.text, paintSnap, tightW);
            }
            innerW = tightW;
        }
        int measuredW = Math.max(minW, innerW + key.padL + key.padR);
        int measuredH = Math.max(minH, layout.getHeight() + key.padT + key.padB);

        float[] pills = null;
        int pillCnt = 0;
        float[] links = null;
        int linkCnt = 0;
        if (ParagraphTextView.needsGeometryPass(codeRanges, -1, -1, linkSpans)) {
            helper.rebuild(layout, key.text, paintSnap, key.padL, key.padT, measuredH, codeRanges, -1, -1, linkSpans);
            pills = helper.copyPills();
            pillCnt = helper.pillFloatCount();
            links = helper.copyLinks();
            linkCnt = helper.linkUnderlineCount();
        }
        RenderEntry entry = new RenderEntry(layout, measuredW, measuredH, key.padL, key.padT,
            pills, pillCnt, links, linkCnt);
        if (key.text.length() <= MAX_CACHEABLE_LEN) {
            synchronized (CACHE) { CACHE.put(key, entry); }
        }
        return entry;
    }

    private static StaticLayout buildStaticLayout(CharSequence text, TextPaint paint, int width) {
        StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, width))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1f)
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        if (Build.VERSION.SDK_INT >= 28) {
            b.setUseLineSpacingFromFallbacks(false);
        }
        return b.build();
    }

    static void clear() {
        synchronized (CACHE) {
            for (RenderEntry e : CACHE.values()) {
                if (e != null) e.release();
            }
            CACHE.clear();
        }
    }
}
