package ha.chi.mia.ui.shell;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;

/**
 * 顶栏（#topbar）定制背景 Drawable：
 * - shise / zhuyue：0dp 无底边；
 * - native / qiusuo：1dp line 底边；
 * - goucheng：2dp gcInk 底边 + 右下角斜切强调色楔形（min(22% 宽, 150dp) × 6dp）。
 */
final class TopbarChromeDrawable extends Drawable {
    private final Paint bgPaint = new Paint();
    private final Paint borderPaint = new Paint();
    private final Paint wedgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wedgePath = new Path();

    private SkinRules rules = SkinRules.forSkin(null);
    private int bgColor;
    private int borderColor;
    private int accentColor;
    private float borderHeightPx;
    private float maxWedgeWidthPx;
    private float wedgeHeightPx;

    TopbarChromeDrawable(NativeTheme theme) {
        bgPaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.FILL);
        wedgePaint.setStyle(Paint.Style.FILL);
        applyTheme(theme);
    }

    void applyTheme(NativeTheme theme) {
        if (theme == null) return;
        this.rules = theme.tokens.rules;
        this.bgColor = theme.bg;
        this.accentColor = theme.accent;
        int borderDp = rules.topbarBorderDp();
        this.borderColor = rules.strokeColor(theme.tokens.border, theme.tokens);
        this.borderHeightPx = borderDp <= 0 ? 0f : Math.max((float) borderDp, theme.dpF(borderDp));
        this.maxWedgeWidthPx = theme.dpF(150f);
        this.wedgeHeightPx = theme.dpF(6f);

        bgPaint.setColor(bgColor);
        borderPaint.setColor(borderColor);
        wedgePaint.setColor(accentColor);
        invalidateSelf();
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        canvas.drawRect(b, bgPaint);

        if (borderHeightPx > 0f && ((borderColor >>> 24) != 0)) {
            canvas.drawRect(b.left, b.bottom - borderHeightPx, b.right, b.bottom, borderPaint);
        }

        if (rules.showTopbarAccentWedge() && ((accentColor >>> 24) != 0)) {
            float w = Math.min(b.width() * 0.22f, maxWedgeWidthPx);
            float h = Math.min(b.height(), wedgeHeightPx);
            if (w <= 0f || h <= 0f) return;
            float top = b.bottom - h;
            float bot = b.bottom;
            wedgePath.reset();
            boolean rtl = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            if (rtl) {
                float left = b.left;
                float right = b.left + w;
                wedgePath.moveTo(left, top);
                wedgePath.lineTo(right - w * 0.12f, top);
                wedgePath.lineTo(right, bot);
                wedgePath.lineTo(left, bot);
            } else {
                float left = b.right - w;
                float right = b.right;
                wedgePath.moveTo(left + w * 0.12f, top);
                wedgePath.lineTo(right, top);
                wedgePath.lineTo(right, bot);
                wedgePath.lineTo(left, bot);
            }
            wedgePath.close();
            canvas.drawPath(wedgePath, wedgePaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        bgPaint.setAlpha(alpha);
        borderPaint.setAlpha(alpha);
        wedgePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        bgPaint.setColorFilter(colorFilter);
        borderPaint.setColorFilter(colorFilter);
        wedgePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
