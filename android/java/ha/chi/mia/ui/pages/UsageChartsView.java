package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.EnergyModels;
import ha.chi.mia.ui.model.UsageModels;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** 原生「用量」零 onDraw 分配自绘 Canvas 图表集合（14 日柱图 / 模型占比条 / 耗电卡与曲线 / KPI 网格 / 额度细条）。 */
public final class UsageChartsView {
    public static final int[] MODEL_COLORS = { 0xFFC96442, 0xFF2F6AA8, 0xFFD6A84A, 0xFF8B867A };
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private UsageChartsView() {}

    /** 零分配水平进度细条（额度卡 5h / 7d 条使用）。 */
    public static final class ThinBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); private final RectF rect = new RectF();
        private float fraction, cornerPx; private int trackCol, fillCol;
        public ThinBarView(Context ctx) { super(ctx); paint.setStyle(Paint.Style.FILL); }
        public void configure(float f, int track, int fill, float cr) { fraction = Math.max(0f, Math.min(1f, f)); trackCol = track; fillCol = fill; cornerPx = cr; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(); if (w <= 0f || h <= 0f) return;
            rect.set(0f, 0f, w, h); paint.setColor(trackCol); c.drawRoundRect(rect, cornerPx, cornerPx, paint);
            if (fraction > 0f) { rect.set(0f, 0f, Math.max(h * 0.5f, w * fraction), h); paint.setColor(fillCol); c.drawRoundRect(rect, cornerPx, cornerPx, paint); }
        }
    }

    /** 响应式 KPI 网格（窄屏 2×2、宽屏 4×1 或 3×1）。 */
    public static final class KpiGrid extends ViewGroup {
        private int gapPx, cols = 2; private final int[] rowH = new int[4];
        public KpiGrid(Context ctx, int gapPx) { super(ctx); this.gapPx = gapPx; setClipChildren(false); setClipToPadding(false); }
        public void setGapPx(int px) { gapPx = Math.max(0, px); requestLayout(); }
        @Override protected void onMeasure(int ws, int hs) {
            int avail = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? getResources().getDisplayMetrics().widthPixels : MeasureSpec.getSize(ws), vis = 0;
            for (int i = 0; i < getChildCount(); i++) if (getChildAt(i).getVisibility() != GONE) vis++;
            cols = vis <= 1 ? 1 : (avail / Math.max(1f, getResources().getDisplayMetrics().density) >= 620f ? Math.min(4, vis) : 2);
            int cw = Math.max(1, (avail - gapPx * (cols - 1)) / cols), rows = (vis + cols - 1) / cols, idx = 0, cwS = MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), chS = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (int r = 0; r < rows; r++) rowH[r] = 0;
            for (int i = 0; i < getChildCount(); i++) { View c = getChildAt(i); if (c.getVisibility() == GONE) continue; c.measure(cwS, chS); int r = idx++ / cols; if (c.getMeasuredHeight() > rowH[r]) rowH[r] = c.getMeasuredHeight(); }
            idx = 0; for (int i = 0; i < getChildCount(); i++) { View c = getChildAt(i); if (c.getVisibility() == GONE) continue; int rh = rowH[idx++ / cols]; if (c.getMeasuredHeight() != rh) c.measure(cwS, MeasureSpec.makeMeasureSpec(rh, MeasureSpec.EXACTLY)); }
            int totH = 0; for (int r = 0; r < rows; r++) totH += rowH[r] + (r > 0 ? gapPx : 0);
            setMeasuredDimension(resolveSize(avail, ws), resolveSize(totH, hs));
        }
        @Override protected void onLayout(boolean chg, int l, int t, int r, int b) {
            int avail = Math.max(0, r - l), cw = Math.max(1, (avail - gapPx * (cols - 1)) / cols), y = 0, idx = 0;
            for (int i = 0; i < getChildCount(); i++) { View c = getChildAt(i); if (c.getVisibility() == GONE) continue; int row = idx / cols, col = idx++ % cols; if (col == 0 && row > 0) y += rowH[row - 1] + gapPx; c.layout(col * (cw + gapPx), y, col * (cw + gapPx) + cw, y + rowH[row]); }
        }
    }

    /** 最近 14 天每日 token 柱状图（零 onDraw 分配，今天用 t.accent，支持触控/拖动浮泡提示）。 */
    public static final class DailyBarChartView extends View {
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG), axisP = new Paint(Paint.ANTI_ALIAS_FLAG), barP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hitP = new Paint(Paint.ANTI_ALIAS_FLAG), tipBgP = new Paint(Paint.ANTI_ALIAS_FLAG), tipTxtP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path barPath = new Path(); private final RectF barRect = new RectF(), tipRect = new RectF();
        private final float[] barRadii = new float[8]; private final long[] values = new long[14];
        private final String[] xLabels = new String[14], tips = new String[14], yLabels = new String[8]; private final double[] yTicks = new double[8];
        private final float touchSlop; private NativeTheme theme; private int count, yTickCount, selIdx = -1, accentCol, dimCol;
        private double yMax = 1.0; private float downX, downY, chartL, chartT, chartR, chartB, barCornerPx; private boolean movedHoriz;

        public DailyBarChartView(Context ctx, NativeTheme t) {
            super(ctx); touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
            gridP.setStyle(Paint.Style.STROKE); barP.setStyle(Paint.Style.FILL); hitP.setStyle(Paint.Style.FILL); tipBgP.setStyle(Paint.Style.FILL); applyTheme(t);
        }
        public void applyTheme(NativeTheme t) {
            if (t == null) return; theme = t; accentCol = t.accent; dimCol = SkinPageMetrics.accentDimColor(t.tokens, t.dark);
            barCornerPx = t.dpF(t.tokens.rules.cornerOrZeroDp(4f)); gridP.setColor(t.divider); gridP.setStrokeWidth(t.borderPx(1f));
            gridP.setPathEffect(new DashPathEffect(new float[] { t.dpF(2f), t.dpF(3f) }, 0f));
            axisP.setColor(t.tokens.fg3Decor); axisP.setTypeface(t.monoTypeface); axisP.setTextSize(spPx(this, t, 10.5f));
            hitP.setColor(ThemeTokens.withAlpha(t.fg, 0x0D)); tipBgP.setColor(t.fg); tipTxtP.setColor(t.bg); tipTxtP.setTypeface(t.uiTypeface); tipTxtP.setTextSize(spPx(this, t, 11.5f)); invalidate();
        }
        public void setData(List<UsageModels.DailyPoint> days) {
            count = days == null ? 0 : Math.min(14, days.size()); selIdx = -1; long maxV = 1L; String unused = NativeTheme.t("没用");
            for (int i = 0; i < count; i++) {
                UsageModels.DailyPoint p = days.get(i); values[i] = p.tokens(); if (p.tokens() > maxV) maxV = p.tokens(); xLabels[i] = String.valueOf(p.dayOfMonth());
                String dt = (p.month0() + 1) + "/" + p.dayOfMonth();
                tips[i] = p.tokens() > 0L ? (dt + "：" + UsageModels.formatCompactTokens(p.tokens()) + " tokens · " + NativeTheme.f("{0} 轮", p.turns())) : (dt + "：" + unused);
            }
            double step = UsageModels.niceYStep(maxV); yMax = step * Math.ceil(maxV / step); yTickCount = 0;
            for (double v = 0.0; v <= yMax + 1e-6 && yTickCount < yTicks.length; v += step) { yTicks[yTickCount] = v; yLabels[yTickCount++] = UsageModels.formatCompactTokens(Math.round(v)); }
            invalidate();
        }
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(resolveSize(getSuggestedMinimumWidth(), ws), resolveSize(theme != null ? theme.dp(186) : 360, hs)); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); float d = theme != null ? theme.density : 1f; chartL = 42f * d; chartT = 26f * d; chartR = Math.max(chartL + 1f, w - 4f * d); chartB = Math.max(chartT + 1f, h - 22f * d); }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (count <= 0) return false; int act = ev.getActionMasked(); float x = ev.getX(), y = ev.getY();
            if (act == MotionEvent.ACTION_DOWN) { downX = x; downY = y; movedHoriz = false; int hit = indexForX(x); if (hit >= 0) { selIdx = (selIdx == hit) ? -1 : hit; invalidate(); return true; } return false; }
            if (act == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
                if (!movedHoriz && dy > touchSlop && dy > dx) { selIdx = -1; invalidate(); return false; }
                if (dx > touchSlop) { movedHoriz = true; if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true); }
                if (movedHoriz) { int hit = indexForX(x); if (hit >= 0 && hit != selIdx) { selIdx = hit; invalidate(); } } return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) { if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false); if (act == MotionEvent.ACTION_CANCEL && selIdx >= 0) { selIdx = -1; invalidate(); } else if (act == MotionEvent.ACTION_UP) performClick(); }
            return true;
        }
        @Override public boolean performClick() { return super.performClick(); }
        private int indexForX(float x) { return (count <= 0 || x < chartL || x > chartR) ? -1 : Math.max(0, Math.min(count - 1, (int) ((x - chartL) / ((chartR - chartL) / count)))); }
        @Override protected void onDraw(Canvas c) {
            if (theme == null || count <= 0) return; float cw = chartR - chartL, ch = chartB - chartT; if (cw <= 1f || ch <= 1f) return;
            float d = theme.density, slot = cw / count, pad = Math.min(3f * d, slot * 0.2f), bw = Math.max(2f, slot - 2f * pad);
            axisP.setTextAlign(Paint.Align.RIGHT);
            for (int i = 0; i < yTickCount; i++) { float py = (float) (chartT + ch * (1.0 - yTicks[i] / yMax)); c.drawLine(chartL, py, chartR, py, gridP); c.drawText(yLabels[i], chartL - 6f * d, py + 3.5f * d, axisP); }
            axisP.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < count; i++) {
                float sx = chartL + i * slot; if (i == selIdx) c.drawRect(sx, chartT, sx + slot, chartB, hitP);
                float h = (float) ((values[i] / yMax) * ch);
                if (h > 0.5f) {
                    float bx = sx + pad, top = chartB - h, r = Math.min(barCornerPx, Math.min(h, bw * 0.5f)); barP.setColor(i == count - 1 ? accentCol : dimCol); barRect.set(bx, top, bx + bw, chartB);
                    if (r > 0.5f) { setRadii(barRadii, r, r, 0f, 0f); barPath.rewind(); barPath.addRoundRect(barRect, barRadii, Path.Direction.CW); c.drawPath(barPath, barP); } else c.drawRect(barRect, barP);
                }
                if ((i & 1) == 1) c.drawText(xLabels[i], sx + slot * 0.5f, chartB + 14f * d, axisP);
            }
            if (selIdx >= 0 && selIdx < count && tips[selIdx] != null) drawTip(c, theme, tipBgP, tipTxtP, tipRect, tips[selIdx], chartL + (selIdx + 0.5f) * slot, Math.max(2f * d, (float) (chartB - (values[selIdx] / yMax) * ch) - 28f * d), getWidth(), 22f * d);
        }
    }

    /** 14 日表格视图构造器（对齐 11-usage.js:317 倒序日期 / 轮 / tokens）。 */
    public static LinearLayout buildDailyTableView(Context ctx, NativeTheme t, List<UsageModels.DailyPoint> days) {
        LinearLayout table = new LinearLayout(ctx); table.setOrientation(LinearLayout.VERTICAL);
        table.addView(makeTableRow(ctx, t, NativeTheme.t("日期"), NativeTheme.t("轮"), "tokens", true));
        if (days != null) for (int i = days.size() - 1; i >= 0; i--) { UsageModels.DailyPoint p = days.get(i); table.addView(makeTableRow(ctx, t, String.format(Locale.ROOT, "%02d/%02d", p.month0() + 1, p.dayOfMonth()), p.turns() > 0L ? String.valueOf(p.turns()) : "—", p.tokens() > 0L ? UsageModels.formatCompactTokens(p.tokens()) : "—", false)); }
        return table;
    }
    private static View makeTableRow(Context ctx, NativeTheme t, String c1, String c2, String c3, boolean hdr) {
        LinearLayout wrap = new LinearLayout(ctx), row = new LinearLayout(ctx); wrap.setOrientation(LinearLayout.VERTICAL); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(t.dp(4), t.dp(6), t.dp(4), t.dp(6));
        int col = hdr ? t.tokens.fg3Decor : t.fg;
        row.addView(makeTv(ctx, t, 13f, hdr, col, false, Gravity.START, c1), new LinearLayout.LayoutParams(0, WC, 1.2f));
        row.addView(makeTv(ctx, t, 13f, hdr, col, !hdr, Gravity.END, c2), new LinearLayout.LayoutParams(0, WC, 0.8f));
        row.addView(makeTv(ctx, t, 13f, hdr, col, !hdr, Gravity.END, c3), new LinearLayout.LayoutParams(0, WC, 1f));
        wrap.addView(row, new LinearLayout.LayoutParams(MP, WC)); View div = new View(ctx); div.setBackgroundColor(t.divider); wrap.addView(div, new LinearLayout.LayoutParams(MP, t.borderPx(1f))); return wrap;
    }

    /** 按型号水平堆叠占比条 + 图例（前 3 型号 + 其他，零 onDraw 分配）。 */
    public static final class ModelStackedBarView extends LinearLayout {
        private final BarStrip strip; private final LinearLayout legendBox; private NativeTheme theme; private List<UsageModels.NameValue> lastItems = List.of();
        public ModelStackedBarView(Context ctx, NativeTheme t) {
            super(ctx); setOrientation(VERTICAL);
            strip = new BarStrip(ctx, t); addView(strip, new LayoutParams(MP, WC));
            legendBox = new LinearLayout(ctx); legendBox.setOrientation(VERTICAL); addView(legendBox, new LayoutParams(MP, WC)); applyTheme(t);
        }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; strip.applyTheme(t); setData(lastItems); }
        public boolean setData(List<UsageModels.NameValue> sorted) {
            lastItems = sorted == null ? List.of() : sorted; legendBox.removeAllViews();
            long sum = 0L; for (UsageModels.NameValue nv : lastItems) sum += nv.value();
            if (sum <= 0L) { strip.clear(); return false; }
            int n = Math.min(3, lastItems.size()), parts = n + (lastItems.size() > 3 ? 1 : 0);
            String[] names = new String[parts]; float[] fracs = new float[parts]; int[] pcts = new int[parts], cols = new int[parts];
            for (int i = 0; i < n; i++) { UsageModels.NameValue nv = lastItems.get(i); names[i] = UsageModels.prettyModel(nv.name()); fracs[i] = (float) nv.value() / sum; pcts[i] = Math.max(1, Math.round(fracs[i] * 100f)); cols[i] = MODEL_COLORS[i]; }
            if (lastItems.size() > 3) { long oth = 0L; for (int i = 3; i < lastItems.size(); i++) oth += lastItems.get(i).value(); names[n] = NativeTheme.t("其他"); fracs[n] = (float) oth / sum; pcts[n] = Math.max(1, Math.round(fracs[n] * 100f)); cols[n] = MODEL_COLORS[3]; }
            strip.setSegments(names, fracs, pcts, cols);
            Context ctx = getContext(); LinearLayout curRow = null;
            for (int i = 0; i < parts; i++) {
                if ((i & 1) == 0) { curRow = new LinearLayout(ctx); curRow.setOrientation(HORIZONTAL); curRow.setGravity(Gravity.CENTER_VERTICAL); legendBox.addView(curRow, mlp(MP, WC, 0, theme.dp(i == 0 ? 8 : 4), 0, 0)); }
                LinearLayout item = new LinearLayout(ctx); item.setOrientation(HORIZONTAL); item.setGravity(Gravity.CENTER_VERTICAL);
                View sw = new View(ctx); GradientDrawable gd = new GradientDrawable(); gd.setColor(cols[i]); gd.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(2f))); sw.setBackground(gd);
                item.addView(sw, mlp(theme.dp(8), theme.dp(8), 0, 0, theme.dp(6), 0));
                TextView tv = makeTv(ctx, theme, 12.5f, false, theme.fgSub, false, Gravity.START, names[i] + " " + pcts[i] + "%"); tv.setSingleLine(true); tv.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(tv, new LayoutParams(0, WC, 1f));
                LayoutParams ilp = mlp(0, WC, 0, 0, (i & 1) == 0 ? theme.dp(10) : 0, 0); ilp.weight = 1f; curRow.addView(item, ilp);
            }
            return true;
        }
        private static final class BarStrip extends View {
            private final Paint segP = new Paint(Paint.ANTI_ALIAS_FLAG), tipBgP = new Paint(Paint.ANTI_ALIAS_FLAG), tipTxtP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path segPath = new Path(); private final RectF segRect = new RectF(), tipRect = new RectF();
            private final float[] radii = new float[8], fracs = new float[4], segL = new float[4], segR = new float[4];
            private final int[] cols = new int[4]; private final String[] tips = new String[4];
            private NativeTheme theme; private int segCount, selIdx = -1;
            BarStrip(Context ctx, NativeTheme t) { super(ctx); segP.setStyle(Paint.Style.FILL); tipBgP.setStyle(Paint.Style.FILL); applyTheme(t); }
            void applyTheme(NativeTheme t) { if (t == null) return; theme = t; tipBgP.setColor(t.fg); tipTxtP.setColor(t.bg); tipTxtP.setTypeface(t.uiTypeface); tipTxtP.setTextSize(spPx(this, t, 11.5f)); invalidate(); }
            void clear() { segCount = 0; selIdx = -1; invalidate(); }
            void setSegments(String[] names, float[] f, int[] pcts, int[] c) { segCount = Math.min(4, names.length); selIdx = -1; for (int i = 0; i < segCount; i++) { fracs[i] = f[i]; cols[i] = c[i]; tips[i] = names[i] + "：" + pcts[i] + "%"; } invalidate(); }
            @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(resolveSize(getSuggestedMinimumWidth(), ws), resolveSize(theme != null ? theme.dp(selIdx >= 0 ? 40 : 16) : 32, hs)); }
            @Override public boolean onTouchEvent(MotionEvent ev) {
                if (segCount <= 0) return false;
                if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    float x = ev.getX(); int hit = -1; for (int i = 0; i < segCount; i++) if (x >= segL[i] && x <= segR[i]) { hit = i; break; }
                    int next = (hit == selIdx) ? -1 : hit; if (next != selIdx) { selIdx = next; requestLayout(); invalidate(); } performClick(); return true;
                }
                return ev.getActionMasked() == MotionEvent.ACTION_DOWN;
            }
            @Override public boolean performClick() { return super.performClick(); }
            @Override protected void onDraw(Canvas c) {
                if (theme == null || segCount <= 0) return; float w = getWidth(), h = getHeight(), d = theme.density; if (w <= 0f || h <= 0f) return;
                float gap = 2f * d, barH = 14f * d, barT = h - barH, cr = theme.dpF(theme.tokens.rules.cornerOrZeroDp(4f)), avail = Math.max(1f, w - gap * (segCount - 1)), x = 0f;
                for (int i = 0; i < segCount; i++) {
                    float sw = (i == segCount - 1) ? Math.max(3f * d, w - x) : Math.max(3f * d, avail * fracs[i]);
                    segL[i] = Math.min(w, x); segR[i] = Math.max(segL[i], Math.min(w, segL[i] + sw));
                    if (segR[i] > segL[i]) {
                        segP.setColor(cols[i]); segRect.set(segL[i], barT, segR[i], barT + barH); float rl = i == 0 ? cr : 0f, rr = i == segCount - 1 ? cr : 0f;
                        if (rl > 0f || rr > 0f) { setRadii(radii, rl, rr, rr, rl); segPath.rewind(); segPath.addRoundRect(segRect, radii, Path.Direction.CW); c.drawPath(segPath, segP); } else c.drawRect(segRect, segP);
                    }
                    x = segR[i] + gap;
                }
                if (selIdx >= 0 && selIdx < segCount && tips[selIdx] != null) drawTip(c, theme, tipBgP, tipTxtP, tipRect, tips[selIdx], (segL[selIdx] + segR[selIdx]) * 0.5f, 0f, w, 20f * d);
            }
        }
    }

    /** 耗电图表视图（零 onDraw 分配，支持 24h 电量曲线+充电带 / 单序列柱图 / 亮屏+前台叠柱）。 */
    public static final class EnergyChartView extends View {
        public static final int MODE_BATTERY_LINE = 0, MODE_SINGLE_BAR = 1, MODE_STACKED_SCREEN_FG = 2;
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG), axisP = new Paint(Paint.ANTI_ALIAS_FLAG), fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG), bandP = new Paint(Paint.ANTI_ALIAS_FLAG), areaP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path linePath = new Path(), areaPath = new Path(); private final RectF rect = new RectF();
        private final float[] bandX0 = new float[64], bandX1 = new float[64], hourFracs = new float[5], pVals = new float[32], sVals = new float[32];
        private final String[] hourLabels = new String[5], xLabels = new String[32];
        private NativeTheme theme; private int mode, bandCount, hourTickCount, barCount, labelEvery = 6, selIdx = -1;
        private float maxVal, barCornerPx; private String maxLabel = ""; private long winStartMs, winSpanMs = EnergyModels.WINDOW_24H_MS;
        private List<List<EnergyModels.BatterySample>> levelSegs = List.of(); private List<EnergyModels.TimeBand> chargeBands = List.of(); private IntConsumer onBarTap;

        public EnergyChartView(Context ctx, NativeTheme t, int mode) {
            super(ctx); this.mode = mode; gridP.setStyle(Paint.Style.STROKE); fillP.setStyle(Paint.Style.FILL);
            lineP.setStyle(Paint.Style.STROKE); lineP.setStrokeJoin(Paint.Join.ROUND); lineP.setStrokeCap(Paint.Cap.ROUND);
            bandP.setStyle(Paint.Style.FILL); areaP.setStyle(Paint.Style.FILL); applyTheme(t);
        }
        public void setOnBarTap(IntConsumer cb) { onBarTap = cb; }
        public void setSelectedIndex(int idx) { if (selIdx != idx) { selIdx = idx; invalidate(); } }
        public void applyTheme(NativeTheme t) {
            if (t == null) return; theme = t; barCornerPx = t.dpF(t.tokens.rules.cornerOrZeroDp(2f));
            gridP.setColor(t.divider); gridP.setStrokeWidth(t.borderPx(0.8f));
            axisP.setColor(t.tokens.fg3Decor); axisP.setTypeface(t.monoTypeface); axisP.setTextSize(spPx(this, t, 9.5f));
            lineP.setColor(t.okColor); lineP.setStrokeWidth(t.dpF(1.6f)); areaP.setColor(ThemeTokens.withAlpha(t.okColor, 0x24)); bandP.setColor(ThemeTokens.withAlpha(t.okColor, 0x38)); invalidate();
        }
        public boolean setBatteryData(List<EnergyModels.BatterySample> levels, long nowMs) {
            mode = MODE_BATTERY_LINE; winSpanMs = EnergyModels.WINDOW_24H_MS; winStartMs = nowMs - winSpanMs;
            levelSegs = EnergyModels.splitLevelSegments(levels, EnergyModels.LEVEL_GAP_BREAK_MS); chargeBands = EnergyModels.extractChargingBands(levels, EnergyModels.LEVEL_GAP_BREAK_MS);
            hourTickCount = 0; Calendar cal = Calendar.getInstance(TimeZone.getDefault());
            for (int h = 0; h < 24 && hourTickCount < hourLabels.length; h += 6) {
                cal.setTimeInMillis(nowMs - (24L - h) * 3_600_000L); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
                long ts = cal.getTimeInMillis() + 3_600_000L; cal.setTimeInMillis(ts);
                hourFracs[hourTickCount] = (float) (ts - winStartMs) / winSpanMs; hourLabels[hourTickCount++] = String.format(Locale.ROOT, "%02d", cal.get(Calendar.HOUR_OF_DAY));
            }
            rebuildBatteryGeometry(getWidth(), getHeight()); invalidate(); return !levelSegs.isEmpty();
        }
        public boolean setBarData(List<EnergyModels.EnergyBar> bars, String view, boolean stackedScreenFg, boolean isDropPct) {
            mode = stackedScreenFg ? MODE_STACKED_SCREEN_FG : MODE_SINGLE_BAR; labelEvery = EnergyModels.labelIntervalForView(view);
            barCount = bars == null ? 0 : Math.min(32, bars.size()); maxVal = 0f; TimeZone tz = TimeZone.getDefault();
            for (int i = 0; i < barCount; i++) {
                EnergyModels.EnergyBar b = bars.get(i); float p = stackedScreenFg ? (float) b.screenSec() : (float) (isDropPct ? b.dropPct() : b.cpuSec()), s = stackedScreenFg ? (float) b.fgSec() : 0f;
                pVals[i] = p; sVals[i] = s; if (p > maxVal) maxVal = p; if (s > maxVal) maxVal = s; xLabels[i] = EnergyModels.labelForBar(b, view, false, tz);
            }
            maxLabel = maxVal > 0f ? (isDropPct ? EnergyModels.formatPct1(maxVal) : EnergyModels.formatDuration(Math.round(maxVal * 1000.0))) : ""; invalidate(); return maxVal > 0f;
        }
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(resolveSize(getSuggestedMinimumWidth(), ws), resolveSize(theme != null ? theme.dp(106) : 210, hs)); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); if (mode == MODE_BATTERY_LINE) rebuildBatteryGeometry(w, h); }
        private void rebuildBatteryGeometry(int w, int h) {
            linePath.rewind(); areaPath.rewind(); bandCount = 0; if (w <= 0 || h <= 0 || theme == null) return;
            float d = theme.density, top = 12f * d, bot = Math.max(top + 1f, h - 18f * d), ch = bot - top;
            for (EnergyModels.TimeBand tb : chargeBands) {
                if (bandCount >= bandX0.length) break;
                bandX0[bandCount] = Math.max(0f, ((float) (tb.startMs() - winStartMs) / winSpanMs) * w); bandX1[bandCount] = Math.min(w, ((float) (tb.endMs() - winStartMs) / winSpanMs) * w);
                if (bandX1[bandCount] > bandX0[bandCount]) bandCount++;
            }
            for (List<EnergyModels.BatterySample> seg : levelSegs) {
                if (seg.size() < 2) continue; float lastX = 0f;
                for (int i = 0; i < seg.size(); i++) {
                    EnergyModels.BatterySample s = seg.get(i); float px = ((float) (s.tsMs() - winStartMs) / winSpanMs) * w, py = bot - (s.levelPct() / 100f) * ch;
                    if (i == 0) { linePath.moveTo(px, py); areaPath.moveTo(px, bot); areaPath.lineTo(px, py); } else { linePath.lineTo(px, py); areaPath.lineTo(px, py); }
                    lastX = px;
                }
                areaPath.lineTo(lastX, bot); areaPath.close();
            }
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (mode == MODE_BATTERY_LINE || barCount <= 0 || onBarTap == null) return false;
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) { float w = getWidth(); if (w > 0f) onBarTap.accept(Math.max(0, Math.min(barCount - 1, (int) (ev.getX() / (w / barCount))))); performClick(); return true; }
            return ev.getActionMasked() == MotionEvent.ACTION_DOWN;
        }
        @Override public boolean performClick() { return super.performClick(); }
        @Override protected void onDraw(Canvas c) {
            if (theme == null) return; float w = getWidth(), h = getHeight(), d = theme.density; if (w <= 0f || h <= 0f) return;
            float top = 12f * d, bot = Math.max(top + 1f, h - 18f * d), ch = bot - top;
            if (mode == MODE_BATTERY_LINE) {
                axisP.setTextAlign(Paint.Align.RIGHT); float y50 = bot - ch * 0.5f;
                c.drawLine(0f, top, w, top, gridP); c.drawText("100%", w, top - 2f * d, axisP); c.drawLine(0f, y50, w, y50, gridP); c.drawText("50%", w, y50 - 2f * d, axisP);
                c.drawLine(0f, bot, w, bot, gridP); c.drawText("0%", w, bot - 2f * d, axisP);
                for (int i = 0; i < bandCount; i++) c.drawRect(bandX0[i], top, bandX1[i], bot, bandP);
                c.drawPath(areaPath, areaP); c.drawPath(linePath, lineP); axisP.setTextAlign(Paint.Align.CENTER);
                for (int i = 0; i < hourTickCount; i++) { float px = hourFracs[i] * w; if (px >= 10f * d && px <= w - 10f * d) c.drawText(hourLabels[i], px, h - 3f * d, axisP); }
                return;
            }
            if (barCount <= 0 || maxVal <= 0f) return;
            c.drawLine(0f, top, w, top, gridP); c.drawLine(0f, bot, w, bot, gridP); axisP.setTextAlign(Paint.Align.RIGHT); c.drawText(maxLabel, w, top - 2f * d, axisP);
            float slot = w / barCount, bw = Math.max(2f * d, slot * 0.68f); int pCol = mode == MODE_STACKED_SCREEN_FG ? ThemeTokens.withAlpha(theme.tokens.fg3Decor, 0x73) : theme.accent, sCol = theme.tokens.toolColor;
            axisP.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < barCount; i++) {
                float x = i * slot + (slot - bw) * 0.5f; boolean dim = selIdx >= 0 && selIdx != i; float hp = (pVals[i] / maxVal) * ch;
                if (hp > 0f) { fillP.setColor(dim ? ThemeTokens.withAlpha(pCol, ((pCol >>> 24) * 3) / 10) : pCol); rect.set(x, bot - Math.max(hp, 1f * d), x + bw, bot); c.drawRoundRect(rect, barCornerPx, barCornerPx, fillP); }
                if (mode == MODE_STACKED_SCREEN_FG) { float hs = (sVals[i] / maxVal) * ch; if (hs > 0f) { fillP.setColor(dim ? ThemeTokens.withAlpha(sCol, 0x4D) : sCol); rect.set(x, bot - Math.max(hs, 1f * d), x + bw, bot); c.drawRoundRect(rect, barCornerPx, barCornerPx, fillP); } }
                if (i % labelEvery == 0 && xLabels[i] != null) c.drawText(xLabels[i], i * slot + slot * 0.5f, h - 3f * d, axisP);
            }
        }
    }

    /** 今天耗电卡片与可展开明细面板（小时/日/周 3 图 + Shizuku 系统估算板 + 跳转设备设置）。 */
    public static final class EnergySectionView extends LinearLayout {
        private final ImageView iconIv; private final TextView titleTv, subTv, moreBtn, noteTv, batTv, capTv, sysBtn;
        private final LinearLayout kpiRow, detailBox, chartsBox, sysBox; private final FormControlsKit.SegmentedBar viewSeg;
        private final EnergyChartView batChart, dropChart, cpuChart, screenChart;
        private NativeTheme theme; private boolean detailOpen, sysBusy; private int selIdx = -1;
        private String curView = EnergyModels.VIEW_HOUR, todayErr = "", detailErr = "", sysErr = "";
        private EnergyModels.EnergyReport todayRep, detailRep; private EnergyModels.EnergySystemStats sysStats;
        private Consumer<String> onViewChange; private Runnable onToggleDetail, onQuerySys, onOpenDeviceSet;

        public EnergySectionView(Context ctx, NativeTheme t) {
            super(ctx); setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false); theme = t;
            detailBox = new LinearLayout(ctx); detailBox.setOrientation(VERTICAL); detailBox.setVisibility(GONE);
            LinearLayout head = new LinearLayout(ctx); head.setOrientation(HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
            iconIv = new ImageView(ctx); iconIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); titleTv = makeTv(ctx, t, 15f, true, t.fg, false, Gravity.START, ""); subTv = makeTv(ctx, t, 12.5f, false, t.fgMuted, false, Gravity.START, "");
            moreBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "ghost", true, () -> { detailOpen = !detailOpen; render(); if (detailOpen && onToggleDetail != null) onToggleDetail.run(); });
            head.addView(iconIv, mlp(t.dp(18), t.dp(18), 0, 0, t.dp(6), 0)); head.addView(titleTv, mlp(WC, WC, 0, 0, t.dp(8), 0)); head.addView(subTv, new LayoutParams(0, WC, 1f)); head.addView(moreBtn, new LayoutParams(WC, WC));
            addView(head, mlp(MP, WC, 0, 0, 0, t.dp(10))); kpiRow = new LinearLayout(ctx); kpiRow.setOrientation(HORIZONTAL); addView(kpiRow, new LayoutParams(MP, WC));
            noteTv = makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, Gravity.START, ""); addView(noteTv, mlp(MP, WC, 0, t.dp(6), 0, 0));
            LinearLayout dh = new LinearLayout(ctx); dh.setOrientation(HORIZONTAL); dh.setGravity(Gravity.CENTER_VERTICAL);
            viewSeg = new FormControlsKit.SegmentedBar(ctx, t);
            batTv = makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, Gravity.END, ""); dh.addView(viewSeg, new LayoutParams(WC, WC)); dh.addView(batTv, new LayoutParams(0, WC, 1f)); detailBox.addView(dh, mlp(MP, WC, 0, t.dp(12), 0, t.dp(6)));
            chartsBox = new LinearLayout(ctx); chartsBox.setOrientation(VERTICAL); detailBox.addView(chartsBox, new LayoutParams(MP, WC));
            batChart = new EnergyChartView(ctx, t, EnergyChartView.MODE_BATTERY_LINE); dropChart = new EnergyChartView(ctx, t, EnergyChartView.MODE_SINGLE_BAR); cpuChart = new EnergyChartView(ctx, t, EnergyChartView.MODE_SINGLE_BAR); screenChart = new EnergyChartView(ctx, t, EnergyChartView.MODE_STACKED_SCREEN_FG);
            IntConsumer tap = idx -> { selIdx = (selIdx == idx) ? -1 : idx; dropChart.setSelectedIndex(selIdx); cpuChart.setSelectedIndex(selIdx); screenChart.setSelectedIndex(selIdx); updateCaption(); };
            dropChart.setOnBarTap(tap); cpuChart.setOnBarTap(tap); screenChart.setOnBarTap(tap);
            viewSeg.setOnSelect(v -> { String nv = EnergyModels.normalizeView(v); if (!nv.equals(curView)) { curView = nv; selIdx = -1; dropChart.setSelectedIndex(-1); cpuChart.setSelectedIndex(-1); screenChart.setSelectedIndex(-1); if (onViewChange != null) onViewChange.accept(nv); } });
            capTv = makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, Gravity.START, ""); detailBox.addView(capTv, mlp(MP, WC, 0, t.dp(6), 0, 0));
            sysBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "ghost", true, () -> { if (onQuerySys != null) onQuerySys.run(); }); detailBox.addView(sysBtn, mlp(WC, WC, 0, t.dp(10), 0, 0));
            sysBox = new LinearLayout(ctx); sysBox.setOrientation(VERTICAL); detailBox.addView(sysBox, mlp(MP, WC, 0, t.dp(6), 0, 0));
            addView(detailBox, new LayoutParams(MP, WC)); syncCopy(); applyTheme(t);
        }
        public boolean isDetailOpen() { return detailOpen; } public String currentView() { return curView; }
        public void setCallbacks(Consumer<String> onView, Runnable onToggle, Runnable onSys, Runnable onDevSet) { onViewChange = onView; onToggleDetail = onToggle; onQuerySys = onSys; onOpenDeviceSet = onDevSet; }
        public void syncCopy() {
            titleTv.setText(NativeTheme.t("耗电")); subTv.setText(NativeTheme.t("今天")); moreBtn.setText(NativeTheme.t("明细"));
            viewSeg.setOptions(new String[] { EnergyModels.VIEW_HOUR, EnergyModels.VIEW_DAY, EnergyModels.VIEW_WEEK }, new String[] { NativeTheme.t("小时"), NativeTheme.t("日"), NativeTheme.t("周") });
            viewSeg.setSelected(curView); sysBtn.setText(NativeTheme.t("系统估算（需要 Shizuku）"));
        }
        public void applyTheme(NativeTheme t) {
            if (t == null) return; theme = t; ThemeIcons.applyTo(iconIv, "ic_battery", t.fgSub);
            PageShellKit.StyledButton.styleButton(moreBtn, t, "ghost", true); PageShellKit.StyledButton.styleButton(sysBtn, t, "ghost", true);
            viewSeg.applyTheme(t); batChart.applyTheme(t); dropChart.applyTheme(t); cpuChart.applyTheme(t); screenChart.applyTheme(t);
            titleTv.setTextColor(t.fg); subTv.setTextColor(t.fgMuted); noteTv.setTextColor(t.tokens.fg3Decor); batTv.setTextColor(t.tokens.fg3Decor); capTv.setTextColor(t.tokens.fg3Decor); render();
        }
        public void bind(EnergyModels.EnergyReport today, String errToday, EnergyModels.EnergyReport detail, String errDetail, EnergyModels.EnergySystemStats sys, boolean queryingSys, String errSys) {
            if (detail == null || detailRep == null || !detail.view().equals(detailRep.view())) selIdx = -1;
            todayRep = today; todayErr = errToday == null ? "" : errToday; detailRep = detail; detailErr = errDetail == null ? "" : errDetail; sysStats = sys; sysBusy = queryingSys; sysErr = errSys == null ? "" : errSys; render();
        }
        private void render() {
            Context ctx = getContext(); kpiRow.removeAllViews(); EnergyModels.EnergyBar b = todayRep != null ? todayRep.latestBar() : null;
            if (todayRep != null) {
                if (todayRep.nativeLayer()) { addKpi(ctx, b != null && b.dropPct() > 0.0 ? EnergyModels.formatPct1(b.dropPct()) : "—", NativeTheme.t("电量")); addKpi(ctx, b != null && b.screenSec() > 0.0 ? EnergyModels.formatDuration(Math.round(b.screenSec() * 1000.0)) : "—", NativeTheme.t("亮屏")); }
                addKpi(ctx, b != null && b.cpuSec() > 0.0 ? EnergyModels.formatDuration(Math.round(b.cpuSec() * 1000.0)) : "—", NativeTheme.t("本应用 CPU"));
                noteTv.setTextColor(theme.tokens.fg3Decor); noteTv.setText(NativeTheme.t(todayRep.nativeLayer() ? "电量是整机今天掉了多少；CPU 是本应用（含 Claude 和它跑的命令）实际干活的时间。" : "这个版本没有原生层，只记 CPU 时间（电量、亮屏要 hachimia）。"));
            } else { noteTv.setTextColor(todayErr.isEmpty() ? theme.tokens.fg3Decor : theme.errColor); noteTv.setText(todayErr.isEmpty() ? NativeTheme.t("读取中…") : ("✗ " + todayErr)); }
            detailBox.setVisibility(detailOpen ? VISIBLE : GONE); if (!detailOpen) return;
            chartsBox.removeAllViews(); if (detailRep == null || !curView.equals(detailRep.view())) { batTv.setText(""); capTv.setTextColor(detailErr.isEmpty() ? theme.tokens.fg3Decor : theme.errColor); capTv.setText(detailErr.isEmpty() ? NativeTheme.t("读取中…") : ("✗ " + detailErr)); renderSys(); return; }
            EnergyModels.BatteryNow bn = detailRep.battery();
            if (bn != null) { List<String> bs = new ArrayList<>(); bs.add(NativeTheme.f("电池 {0}", Math.round(bn.levelPct()) + "%")); bs.add(NativeTheme.t(bn.charging() ? "充电中" : "放电中")); String ma = bn.formattedMa(); if (!ma.isEmpty()) bs.add(ma); batTv.setText(String.join(" · ", bs)); } else batTv.setText("");
            if (EnergyModels.VIEW_HOUR.equals(detailRep.view()) && batChart.setBatteryData(detailRep.levels(), detailRep.nowMs())) addChart(NativeTheme.t("电量"), NativeTheme.t("充电"), batChart);
            else if (!EnergyModels.VIEW_HOUR.equals(detailRep.view()) && detailRep.nativeLayer() && dropChart.setBarData(detailRep.bars(), detailRep.view(), false, true)) addChart(NativeTheme.t("整机掉电"), "", dropChart);
            if (cpuChart.setBarData(detailRep.bars(), detailRep.view(), false, false)) addChart(NativeTheme.t("本应用 CPU 时间"), "", cpuChart);
            if (detailRep.nativeLayer() && screenChart.setBarData(detailRep.bars(), detailRep.view(), true, false)) addChart(NativeTheme.t("亮屏时间"), NativeTheme.t("亮屏") + " / " + NativeTheme.t("本应用在前台"), screenChart);
            if (!detailRep.hasAnyData()) chartsBox.addView(makeTv(ctx, theme, 12f, false, theme.tokens.fg3Decor, false, Gravity.START, NativeTheme.t("刚开始记录，每 5 分钟采一次，过一会儿再来看。")));
            if (!detailRep.nativeLayer()) chartsBox.addView(makeTv(ctx, theme, 12f, false, theme.tokens.fg3Decor, false, Gravity.START, NativeTheme.t("这个版本没有原生层，只记 CPU 时间（电量、亮屏、前台时长要 hachimia）。")));
            dropChart.setSelectedIndex(selIdx); cpuChart.setSelectedIndex(selIdx); screenChart.setSelectedIndex(selIdx); updateCaption(); renderSys();
        }
        private void addKpi(Context ctx, String v, String l) { LinearLayout col = new LinearLayout(ctx); col.setOrientation(VERTICAL); col.setPadding(0, theme.dp(4), theme.dp(10), theme.dp(4)); col.addView(makeTv(ctx, theme, 19f, true, theme.fg, true, Gravity.START, v)); col.addView(makeTv(ctx, theme, 12f, false, theme.tokens.fg3Decor, false, Gravity.START, l)); kpiRow.addView(col, new LayoutParams(0, WC, 1f)); }
        private void addChart(String title, String leg, View ch) {
            LinearLayout h = new LinearLayout(getContext()); h.setOrientation(HORIZONTAL); h.setGravity(Gravity.CENTER_VERTICAL);
            h.addView(makeTv(getContext(), theme, 12f, false, theme.fgSub, false, Gravity.START, title), new LayoutParams(0, WC, 1f));
            if (!leg.isEmpty()) h.addView(makeTv(getContext(), theme, 11.5f, false, theme.tokens.fg3Decor, false, Gravity.END, leg), new LayoutParams(WC, WC));
            chartsBox.addView(h, mlp(MP, WC, 0, theme.dp(8), 0, theme.dp(2))); chartsBox.addView(ch, new LayoutParams(MP, WC));
        }
        private void updateCaption() {
            if (detailRep == null) return; if (!detailErr.isEmpty()) { capTv.setTextColor(theme.errColor); capTv.setText("✗ " + detailErr); return; }
            EnergyModels.EnergyBar tot = detailRep.sumSelected(selIdx);
            String hd = selIdx >= 0 && selIdx < detailRep.bars().size() ? EnergyModels.labelForBar(detailRep.bars().get(selIdx), detailRep.view(), true, TimeZone.getDefault())
                : NativeTheme.t(EnergyModels.VIEW_DAY.equals(detailRep.view()) ? "近 14 天" : (EnergyModels.VIEW_WEEK.equals(detailRep.view()) ? "近 12 周" : "近 24 小时"));
            List<String> ps = new ArrayList<>(); ps.add(NativeTheme.f("本应用 CPU {0}", EnergyModels.formatDuration(Math.round(tot.cpuSec() * 1000.0))));
            if (detailRep.nativeLayer()) { ps.add(NativeTheme.f("前台 {0}", EnergyModels.formatDuration(Math.round(tot.fgSec() * 1000.0)))); ps.add(NativeTheme.f("亮屏 {0}", EnergyModels.formatDuration(Math.round(tot.screenSec() * 1000.0)))); ps.add(NativeTheme.f("整机掉电 {0}", tot.dropPct() > 0.0 ? EnergyModels.formatPct1(tot.dropPct()) : "—")); }
            capTv.setTextColor(theme.tokens.fg3Decor); capTv.setText(hd + " · " + String.join(" · ", ps));
        }
        private void renderSys() {
            sysBtn.setEnabled(!sysBusy); sysBtn.setAlpha(sysBusy ? 0.45f : 1f); sysBox.removeAllViews(); Context ctx = getContext();
            if (sysBusy) { sysBox.addView(makeTv(ctx, theme, 12f, false, theme.tokens.fg3Decor, false, Gravity.START, NativeTheme.t("正在向系统查询…"))); return; }
            if (!sysErr.isEmpty()) {
                sysBox.addView(makeTv(ctx, theme, 12.5f, false, theme.errColor, false, Gravity.START, NativeTheme.f("查不到：{0}（要先到 设置 → 设备与权限 开好 Shizuku）", sysErr)));
                sysBox.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("去设置"), "ghost", true, () -> { if (onOpenDeviceSet != null) onOpenDeviceSet.run(); }), mlp(WC, WC, 0, theme.dp(6), 0, 0)); return;
            }
            if (sysStats == null) return; EnergyModels.SysMe me = sysStats.me(); String ago = EnergyModels.formatDuration(sysStats.sinceMs());
            String sum = me != null ? NativeTheme.f("系统估算（自上次充满，{0}）：本应用约 {1} mAh，占整机已用 {2} mAh 的 {3}；其中屏幕 {4} mAh。在 {5} 个应用里排第 {6}。", ago, Math.round(me.mah()), Math.round(sysStats.usedMah()), sysStats.mySharePercent(), Math.round(me.screenMah()), sysStats.appCount(), me.rank())
                : NativeTheme.f("系统估算（自上次充满，{0}）：整机已用 {1} mAh，本应用没有记录。", ago, Math.round(sysStats.usedMah()));
            sysBox.addView(makeTv(ctx, theme, 12f, false, theme.fgSub, false, Gravity.START, sum));
            for (EnergyModels.SysAppEntry a : sysStats.top()) {
                LinearLayout r = new LinearLayout(ctx); r.setOrientation(HORIZONTAL); r.setPadding(0, theme.dp(3), 0, theme.dp(3));
                r.addView(makeTv(ctx, theme, 12.5f, a.me(), a.me() ? theme.accent : theme.fgSub, false, Gravity.START, a.name()), new LayoutParams(0, WC, 1f));
                r.addView(makeTv(ctx, theme, 12.5f, false, theme.fg, true, Gravity.END, EnergyModels.formatMah1(a.mah())), new LayoutParams(WC, WC)); sysBox.addView(r);
            }
            String at = new SimpleDateFormat("M/d HH:mm", UsagePosterRenderer.appLocale()).format(new Date(sysStats.atMs()));
            sysBox.addView(makeTv(ctx, theme, 11.5f, false, theme.tokens.fg3Decor, false, Gravity.START, NativeTheme.f("安卓把亮屏时的屏幕耗电记在前台应用头上，开着看得越久排名越靠前；CPU 那部分才是应用自己干活用掉的。{0} 查询。", at)), mlp(MP, WC, 0, theme.dp(4), 0, 0));
        }
    }

    private static LinearLayout.LayoutParams mlp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    private static float spPx(View v, NativeTheme t, float sp) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp), v.getResources().getDisplayMetrics()); }
    private static void setRadii(float[] r, float tl, float tr, float br, float bl) { r[0] = tl; r[1] = tl; r[2] = tr; r[3] = tr; r[4] = br; r[5] = br; r[6] = bl; r[7] = bl; }
    private static void drawTip(Canvas c, NativeTheme t, Paint bgP, Paint txtP, RectF rect, String tip, float cx, float top, float viewW, float boxH) {
        float d = t.density, tw = txtP.measureText(tip), boxW = Math.min(viewW - 8f * d, tw + 16f * d);
        float lx = Math.max(4f * d, Math.min(viewW - 4f * d - boxW, cx - boxW * 0.5f)), cr = t.dpF(t.tokens.rules.cornerOrZeroDp(6f));
        rect.set(lx, top, lx + boxW, top + boxH); c.drawRoundRect(rect, cr, cr, bgP);
        c.save(); c.clipRect(rect); txtP.setTextAlign(Paint.Align.CENTER);
        c.drawText(tip, lx + boxW * 0.5f, top + boxH * 0.5f - (txtP.descent() + txtP.ascent()) * 0.5f, txtP); c.restore();
    }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono, int grav, String text) {
        TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); tv.setGravity(grav); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp));
        tv.setTypeface(mono ? t.monoTypeface : (bold ? t.uiBoldTypeface : t.uiTypeface)); if (mono) tv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        tv.setTextColor(col); tv.setText(text); return tv;
    }
}
