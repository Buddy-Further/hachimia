package ha.chi.mia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 连续用户消息气泡背景 Drawable（抽离自 ParagraphBinder 以满足单文件行数约束并提供纯 JVM 脏检查契约）。
 */
public final class UserBubbleDrawable extends Drawable {
    /** 纯 JVM 气泡配置与脏检查状态（零 android.graphics.* 依赖，供 Host JVM 单测直接验证）。 */
    public static final class BubbleConfig {
        public int fillColor;
        public int borderColor;
        public float strokeWidthPx;
        public float cornerRadiusPx;
        public float tailCornerPx;
        public boolean joinPrev;
        public boolean joinNext;
        public boolean rtl;
        private boolean configured;

        public boolean update(
            int fillColor,
            int borderColor,
            float strokeWidthPx,
            float cornerRadiusPx,
            boolean joinPrev,
            boolean joinNext
        ) {
            return update(
                fillColor, borderColor, strokeWidthPx, cornerRadiusPx,
                cornerRadiusPx, joinPrev, joinNext, false
            );
        }

        public boolean update(
            int fillColor,
            int borderColor,
            float strokeWidthPx,
            float cornerRadiusPx,
            float tailCornerPx,
            boolean joinPrev,
            boolean joinNext,
            boolean rtl
        ) {
            boolean changed = !configured
                || this.fillColor != fillColor
                || this.borderColor != borderColor
                || Float.compare(this.strokeWidthPx, strokeWidthPx) != 0
                || Float.compare(this.cornerRadiusPx, cornerRadiusPx) != 0
                || Float.compare(this.tailCornerPx, tailCornerPx) != 0
                || this.joinPrev != joinPrev
                || this.joinNext != joinNext
                || this.rtl != rtl;
            if (!changed) return false;
            this.configured = true;
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.strokeWidthPx = strokeWidthPx;
            this.cornerRadiusPx = cornerRadiusPx;
            this.tailCornerPx = tailCornerPx;
            this.joinPrev = joinPrev;
            this.joinNext = joinNext;
            this.rtl = rtl;
            return true;
        }
    }

    private final BubbleConfig config = new BubbleConfig();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path fillPath = new Path();
    private final Path strokePath = new Path();
    private final RectF rectF = new RectF();
    private final float[] radii = new float[8];

    public UserBubbleDrawable() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    public boolean configure(
        int fillColor,
        int borderColor,
        float strokeWidthPx,
        float cornerRadiusPx,
        boolean joinPrev,
        boolean joinNext
    ) {
        return configure(
            fillColor, borderColor, strokeWidthPx, cornerRadiusPx,
            cornerRadiusPx, joinPrev, joinNext, false
        );
    }

    public boolean configure(
        int fillColor,
        int borderColor,
        float strokeWidthPx,
        float cornerRadiusPx,
        float tailCornerPx,
        boolean joinPrev,
        boolean joinNext,
        boolean rtl
    ) {
        if (!config.update(
            fillColor, borderColor, strokeWidthPx, cornerRadiusPx,
            tailCornerPx, joinPrev, joinNext, rtl
        )) {
            return false;
        }
        fillPaint.setColor(fillColor);
        strokePaint.setColor(borderColor);
        strokePaint.setStrokeWidth(strokeWidthPx);
        rebuildPaths();
        invalidateSelf();
        return true;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPaths();
    }

    private void rebuildPaths() {
        fillPath.reset();
        strokePath.reset();
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        float halfStroke = config.strokeWidthPx * 0.5f;
        float l = bounds.left + halfStroke;
        float r = bounds.right - halfStroke;
        float t = config.joinPrev ? bounds.top : (bounds.top + halfStroke);
        float b = config.joinNext ? bounds.bottom : (bounds.bottom - halfStroke);
        if (r <= l || b <= t) return;

        float maxVertR = (!config.joinPrev && !config.joinNext) ? (b - t) * 0.5f : (b - t);
        float maxR = Math.min((r - l) * 0.5f, maxVertR);
        float cr = Float.isNaN(config.cornerRadiusPx) ? 0f : Math.max(0f, Math.min(config.cornerRadiusPx, maxR));
        float tr = Float.isNaN(config.tailCornerPx) ? cr : Math.max(0f, Math.min(config.tailCornerPx, maxR));
        float topL = config.joinPrev ? 0f : cr;
        float topR = config.joinPrev ? 0f : cr;
        float botL = config.joinNext ? 0f : (config.rtl ? tr : cr);
        float botR = config.joinNext ? 0f : (config.rtl ? cr : tr);

        radii[0] = topL;
        radii[1] = topL;
        radii[2] = topR;
        radii[3] = topR;
        radii[4] = botR;
        radii[5] = botR;
        radii[6] = botL;
        radii[7] = botL;

        rectF.set(l, t, r, b);
        fillPath.addRoundRect(rectF, radii, Path.Direction.CW);

        if (!config.joinPrev && !config.joinNext) {
            strokePath.addRoundRect(rectF, radii, Path.Direction.CW);
        } else if (config.joinPrev && config.joinNext) {
            strokePath.moveTo(l, t);
            strokePath.lineTo(l, b);
            strokePath.moveTo(r, t);
            strokePath.lineTo(r, b);
        } else if (!config.joinPrev) {
            strokePath.moveTo(l, b);
            if (topL > 0f) {
                strokePath.lineTo(l, t + topL);
                rectF.set(l, t, l + 2f * topL, t + 2f * topL);
                strokePath.arcTo(rectF, 180f, 90f, false);
            } else {
                strokePath.lineTo(l, t);
            }
            if (topR > 0f) {
                strokePath.lineTo(r - topR, t);
                rectF.set(r - 2f * topR, t, r, t + 2f * topR);
                strokePath.arcTo(rectF, 270f, 90f, false);
            } else {
                strokePath.lineTo(r, t);
            }
            strokePath.lineTo(r, b);
        } else {
            strokePath.moveTo(r, t);
            if (botR > 0f) {
                strokePath.lineTo(r, b - botR);
                rectF.set(r - 2f * botR, b - 2f * botR, r, b);
                strokePath.arcTo(rectF, 0f, 90f, false);
            } else {
                strokePath.lineTo(r, b);
            }
            if (botL > 0f) {
                strokePath.lineTo(l + botL, b);
                rectF.set(l, b - 2f * botL, l + 2f * botL, b);
                strokePath.arcTo(rectF, 90f, 90f, false);
            } else {
                strokePath.lineTo(l, b);
            }
            strokePath.lineTo(l, t);
        }
    }

    @Override
    public void draw(Canvas canvas) {
        if (fillPath.isEmpty()) return;
        canvas.drawPath(fillPath, fillPaint);
        if (config.strokeWidthPx > 0f && !strokePath.isEmpty()) {
            canvas.drawPath(strokePath, strokePaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        strokePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        strokePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
