package ha.chi.mia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * 构成风格硬实心错位阴影 + 方角粗框 Drawable（通过内缩主框预留阴影空间，确保父容器不裁切）。
 */
public final class HardShadowDrawable extends Drawable {
    /** 纯 JVM 脏检查配置（零 android.graphics.* 依赖）。 */
    public static final class Config {
        public int fillColor;
        public int borderColor;
        public int focusBorderColor;
        public boolean focused;
        public float borderWidthPx;
        public float cornerRadiusPx;
        public int shadowColor;
        public float shadowDxPx;
        public float shadowDyPx;
        private boolean configured;

        public boolean update(
            int fillColor,
            int borderColor,
            int focusBorderColor,
            boolean focused,
            float borderWidthPx,
            float cornerRadiusPx,
            int shadowColor,
            float shadowDxPx,
            float shadowDyPx
        ) {
            boolean changed = !configured
                || this.fillColor != fillColor
                || this.borderColor != borderColor
                || this.focusBorderColor != focusBorderColor
                || this.focused != focused
                || Float.compare(this.borderWidthPx, borderWidthPx) != 0
                || Float.compare(this.cornerRadiusPx, cornerRadiusPx) != 0
                || this.shadowColor != shadowColor
                || Float.compare(this.shadowDxPx, shadowDxPx) != 0
                || Float.compare(this.shadowDyPx, shadowDyPx) != 0;
            if (!changed) return false;
            this.configured = true;
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.focusBorderColor = focusBorderColor;
            this.focused = focused;
            this.borderWidthPx = Math.max(0f, borderWidthPx);
            this.cornerRadiusPx = Math.max(0f, cornerRadiusPx);
            this.shadowColor = shadowColor;
            this.shadowDxPx = shadowDxPx;
            this.shadowDyPx = shadowDyPx;
            return true;
        }
    }

    private final Config config = new Config();
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boxRect = new RectF();
    private final RectF shadowRect = new RectF();
    private final RectF strokeRect = new RectF();
    private int contentPadL, contentPadT, contentPadR, contentPadB;

    public HardShadowDrawable() {
        shadowPaint.setStyle(Paint.Style.FILL);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.SQUARE);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
    }

    public boolean configure(
        int fillColor,
        int borderColor,
        float borderWidthPx,
        float cornerRadiusPx,
        int shadowColor,
        float shadowDxPx,
        float shadowDyPx
    ) {
        return configure(
            fillColor, borderColor, 0, config.focused,
            borderWidthPx, cornerRadiusPx, shadowColor, shadowDxPx, shadowDyPx
        );
    }

    public boolean configure(
        int fillColor,
        int borderColor,
        int focusBorderColor,
        boolean focused,
        float borderWidthPx,
        float cornerRadiusPx,
        int shadowColor,
        float shadowDxPx,
        float shadowDyPx
    ) {
        if (!config.update(
            fillColor, borderColor, focusBorderColor, focused,
            borderWidthPx, cornerRadiusPx, shadowColor, shadowDxPx, shadowDyPx
        )) {
            return false;
        }
        syncPaints();
        invalidateSelf();
        return true;
    }

    public boolean setFocused(boolean focused) {
        if (!config.update(
            config.fillColor, config.borderColor, config.focusBorderColor, focused,
            config.borderWidthPx, config.cornerRadiusPx,
            config.shadowColor, config.shadowDxPx, config.shadowDyPx
        )) {
            return false;
        }
        syncPaints();
        invalidateSelf();
        return true;
    }

    public void setContentPadding(int left, int top, int right, int bottom) {
        contentPadL = Math.max(0, left);
        contentPadT = Math.max(0, top);
        contentPadR = Math.max(0, right);
        contentPadB = Math.max(0, bottom);
        invalidateSelf();
    }

    public int shadowInsetLeftPx() { return (int) Math.ceil(Math.max(0f, -config.shadowDxPx)); }
    public int shadowInsetTopPx() { return (int) Math.ceil(Math.max(0f, -config.shadowDyPx)); }
    public int shadowInsetRightPx() { return (int) Math.ceil(Math.max(0f, config.shadowDxPx)); }
    public int shadowInsetBottomPx() { return (int) Math.ceil(Math.max(0f, config.shadowDyPx)); }

    public void applyPaddingTo(View view, int contentL, int contentT, int contentR, int contentB) {
        setContentPadding(contentL, contentT, contentR, contentB);
        if (view != null) {
            view.setPadding(
                contentPadL + shadowInsetLeftPx(),
                contentPadT + shadowInsetTopPx(),
                contentPadR + shadowInsetRightPx(),
                contentPadB + shadowInsetBottomPx()
            );
        }
    }

    @Override
    public boolean getPadding(Rect padding) {
        if (padding == null) return false;
        padding.set(
            contentPadL + shadowInsetLeftPx(),
            contentPadT + shadowInsetTopPx(),
            contentPadR + shadowInsetRightPx(),
            contentPadB + shadowInsetBottomPx()
        );
        return true;
    }

    private void syncPaints() {
        shadowPaint.setColor(config.shadowColor);
        fillPaint.setColor(config.fillColor);
        int activeBorder = (config.focused && config.focusBorderColor != 0)
            ? config.focusBorderColor : config.borderColor;
        strokePaint.setColor(activeBorder);
        strokePaint.setStrokeWidth(config.borderWidthPx);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        float sl = Math.max(0f, -config.shadowDxPx);
        float st = Math.max(0f, -config.shadowDyPx);
        float sr = Math.max(0f, config.shadowDxPx);
        float sb = Math.max(0f, config.shadowDyPx);

        float l = bounds.left + sl;
        float t = bounds.top + st;
        float r = bounds.right - sr;
        float b = bounds.bottom - sb;
        if (r <= l || b <= t) return;

        float maxR = Math.min((r - l) * 0.5f, (b - t) * 0.5f);
        float cr = Math.min(config.cornerRadiusPx, maxR);

        if ((config.shadowDxPx != 0f || config.shadowDyPx != 0f) && ((config.shadowColor >>> 24) != 0)) {
            shadowRect.set(l + config.shadowDxPx, t + config.shadowDyPx,
                r + config.shadowDxPx, b + config.shadowDyPx);
            if (cr > 0f) canvas.drawRoundRect(shadowRect, cr, cr, shadowPaint);
            else canvas.drawRect(shadowRect, shadowPaint);
        }

        boxRect.set(l, t, r, b);
        if (cr > 0f) canvas.drawRoundRect(boxRect, cr, cr, fillPaint);
        else canvas.drawRect(boxRect, fillPaint);

        if (config.borderWidthPx > 0f && ((strokePaint.getColor() >>> 24) != 0)) {
            float half = config.borderWidthPx * 0.5f;
            strokeRect.set(l + half, t + half, r - half, b - half);
            float innerR = Math.max(0f, cr - half);
            if (innerR > 0f) canvas.drawRoundRect(strokeRect, innerR, innerR, strokePaint);
            else canvas.drawRect(strokeRect, strokePaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        shadowPaint.setAlpha(alpha);
        fillPaint.setAlpha(alpha);
        strokePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        shadowPaint.setColorFilter(colorFilter);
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
