package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;

import ha.chi.mia.ui.theme.NativeTheme;

/**
 * v0.2.13 双模式活跃指示控件：
 * - Mode.DOTS（等待首个内容块）：3 枚 r=2.5dp 圆点（间距 6dp），420ms 离散步进亮暗切换；
 * - Mode.TAIL（已有输出流式态）：2dp×14dp 实心 accent 竖向光标 + 可选耗时标签；
 * - Mode.HIDDEN：完全隐藏并立刻释放回调；onDetachedFromWindow / 非 VISIBLE 时即停唯一 Handler。
 */
public final class LivenessDotsView extends View {
    public enum Mode { HIDDEN, DOTS, TAIL }

    private static final long TICK_INTERVAL_MS = 420L;
    private static final float DOT_RADIUS_DP = 2.5f;
    private static final float DOT_GAP_DP = 6.0f;
    private static final float CURSOR_WIDTH_DP = 2.0f;
    private static final float CURSOR_HEIGHT_DP = 14.0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());

    private NativeTheme theme;
    private Mode mode = Mode.HIDDEN;
    private String label = "";
    private int phase;
    private boolean tickerRunning;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!tickerRunning || mode == Mode.HIDDEN || getVisibility() != VISIBLE || !isAttachedToWindow()) {
                tickerRunning = false;
                return;
            }
            phase = (phase + 1) % 6;
            invalidate();
            handler.postDelayed(this, TICK_INTERVAL_MS);
        }
    };

    public LivenessDotsView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.theme = theme;
        setVisibility(GONE);
        applyPaintDefaults();
    }

    private void applyPaintDefaults() {
        if (theme == null) return;
        paint.setTypeface(theme.bodyTypeface);
        float sp = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale, getResources().getDisplayMetrics()
        );
        paint.setTextSize(sp);
    }

    public void setTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == theme) return;
        this.theme = nextTheme;
        applyPaintDefaults();
        if (mode != Mode.HIDDEN && !label.isEmpty()) requestLayout();
        invalidate();
    }

    public void setMode(Mode nextMode, String nextLabel) {
        Mode m = nextMode == null ? Mode.HIDDEN : nextMode;
        String lbl = nextLabel == null ? "" : nextLabel;
        boolean changed = this.mode != m || !lbl.equals(this.label);
        this.mode = m;
        this.label = lbl;
        if (m == Mode.HIDDEN) {
            stopTicker();
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (changed) {
            phase = 0;
            requestLayout();
            invalidate();
        }
        if (isAttachedToWindow() && getVisibility() == VISIBLE) {
            startTicker();
        }
    }

    public Mode mode() {
        return mode;
    }

    private void startTicker() {
        if (tickerRunning || mode == Mode.HIDDEN || getVisibility() != VISIBLE) return;
        tickerRunning = true;
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, TICK_INTERVAL_MS);
    }

    private void stopTicker() {
        tickerRunning = false;
        handler.removeCallbacks(tick);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mode != Mode.HIDDEN && getVisibility() == VISIBLE) {
            startTicker();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTicker();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE || getVisibility() != VISIBLE) {
            stopTicker();
        } else if (isAttachedToWindow() && mode != Mode.HIDDEN) {
            startTicker();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) {
            stopTicker();
        } else if (isAttachedToWindow() && mode != Mode.HIDDEN && getVisibility() == VISIBLE) {
            startTicker();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (mode == Mode.HIDDEN || theme == null) {
            setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec));
            return;
        }
        int padH = theme.dp(16);
        int padV = theme.dp(8);
        float contentW;
        if (mode == Mode.DOTS) {
            float r = theme.dpF(DOT_RADIUS_DP);
            float gap = theme.dpF(DOT_GAP_DP);
            contentW = 6f * r + 2f * gap;
        } else {
            contentW = theme.dpF(CURSOR_WIDTH_DP);
        }
        if (!label.isEmpty()) {
            contentW += theme.dpF(8) + paint.measureText(label);
        }
        int desiredW = Math.round(padH * 2f + contentW);
        int desiredH = Math.round(padV * 2f + Math.max(theme.dpF(CURSOR_HEIGHT_DP), paint.getFontSpacing()));
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        );
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mode == Mode.HIDDEN || theme == null) return;

        float startX = theme.dpF(16);
        float centerY = getHeight() * 0.5f;

        if (mode == Mode.DOTS) {
            float r = theme.dpF(DOT_RADIUS_DP);
            float step = 2f * r + theme.dpF(DOT_GAP_DP);
            int activeIdx = phase % 3;
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) {
                boolean active = (i == activeIdx);
                paint.setColor(active ? theme.accent : theme.fgMuted);
                paint.setAlpha(active ? 255 : 96);
                canvas.drawCircle(startX + r + i * step, centerY, r, paint);
            }
            if (!label.isEmpty()) {
                drawLabel(canvas, startX + 6f * r + 2f * theme.dpF(DOT_GAP_DP) + theme.dpF(8), centerY);
            }
        } else {
            float cw = theme.dpF(CURSOR_WIDTH_DP);
            float ch = theme.dpF(CURSOR_HEIGHT_DP);
            float top = centerY - ch * 0.5f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(theme.accent);
            paint.setAlpha((phase % 2 == 0) ? 255 : 100);
            canvas.drawRect(startX, top, startX + cw, top + ch, paint);
            if (!label.isEmpty()) {
                drawLabel(canvas, startX + cw + theme.dpF(8), centerY);
            }
        }
    }

    private void drawLabel(Canvas canvas, float x, float centerY) {
        paint.setColor(theme.fgMuted);
        paint.setAlpha(255);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = centerY - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(label, x, baseline, paint);
    }
}
