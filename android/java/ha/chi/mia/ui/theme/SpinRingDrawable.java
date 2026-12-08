package ha.chi.mia.ui.theme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/**
 * 零 GC 轻量旋转圆环（对齐 Web style.css:1643-1648 .tool-state.run::before + qs-spin）：
 * Web content-box 9px + 1.6px*2 边框 = 12.2px 外径，原生取 12.5dp 外径、1.65dp 线宽、25% 轨道底圈 + 100% 主色弧线，1.5s/圈线性旋转；
 * 仅在可见且系统动效开启时自调度刷新，离屏或关闭动效时渲染静态环且 0 回调。
 */
public final class SpinRingDrawable extends Drawable implements Animatable, Runnable {
    public static final float RING_OUTER_DP = 12.5f;
    public static final float RING_STROKE_DP = 1.65f;
    private static final long PERIOD_MS = 1500L;
    private static final long FRAME_MS = 33L;
    private static volatile boolean overlayPaused;

    public static void setOverlayPaused(boolean paused) { overlayPaused = paused; }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final int sizePx;
    private final float strokePx;

    private int color;
    private boolean running;
    private long startMs;

    public SpinRingDrawable(NativeTheme theme, int color) {
        float d = theme != null ? Math.max(1f, theme.density) : 1f;
        this.sizePx = Math.max(11, Math.round(RING_OUTER_DP * d));
        this.strokePx = Math.max(1.4f, RING_STROKE_DP * d);
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(strokePx);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(strokePx);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        setBounds(0, 0, sizePx, sizePx);
        setColor(color);
    }

    public void setColor(int nextColor) {
        if (this.color == nextColor) return;
        this.color = nextColor;
        trackPaint.setColor(ThemeTokens.withAlpha(nextColor, 64));
        arcPaint.setColor(nextColor);
        invalidateSelf();
    }

    @Override public int getIntrinsicWidth() { return sizePx; }
    @Override public int getIntrinsicHeight() { return sizePx; }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        float pad = strokePx * 0.5f;
        arcRect.set(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad);
        float cx = arcRect.centerX();
        float cy = arcRect.centerY();
        float r = Math.max(1f, Math.min(arcRect.width(), arcRect.height()) * 0.5f);
        canvas.drawCircle(cx, cy, r, trackPaint);
        float angle = -90f;
        if (running && UiMotion.enabled()) {
            long elapsed = (SystemClock.uptimeMillis() - startMs) % PERIOD_MS;
            angle = -90f + (elapsed * 360f / PERIOD_MS);
        }
        canvas.drawArc(arcRect, angle, 95f, false, arcPaint);
    }

    @Override
    public void start() {
        if (running) return;
        running = true;
        startMs = SystemClock.uptimeMillis();
        if (UiMotion.enabled() && isVisible()) {
            unscheduleSelf(this);
            scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_MS);
        }
        invalidateSelf();
    }

    @Override
    public void stop() {
        if (!running) return;
        running = false;
        unscheduleSelf(this);
    }

    @Override public boolean isRunning() { return running; }

    @Override
    public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (!visible) {
            unscheduleSelf(this);
        } else if (running && UiMotion.enabled()) {
            unscheduleSelf(this);
            scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_MS);
        }
        return changed;
    }

    @Override
    public void run() {
        if (!running || !isVisible() || !UiMotion.enabled()) return;
        Callback cb = getCallback();
        if (overlayPaused || (cb instanceof View v && (!v.isAttachedToWindow() || !v.isShown() || v.getWindowVisibility() != View.VISIBLE))) {
            scheduleSelf(this, SystemClock.uptimeMillis() + 500L);
            return;
        }
        invalidateSelf();
        scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_MS);
    }

    @Override public void setAlpha(int alpha) { trackPaint.setAlpha(alpha / 4); arcPaint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter cf) { trackPaint.setColorFilter(cf); arcPaint.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
