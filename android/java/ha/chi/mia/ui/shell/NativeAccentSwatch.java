package ha.chi.mia.ui.shell;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;

/** Original default slash / color dot / custom color wheel, separate from the hit bounds. */
final class NativeAccentSwatch extends Drawable {
    private static final int[] WHEEL = {0xffe5484d, 0xfff5a623, 0xfff2d94e, 0xff46a758, 0xff0f8b8d,
        0xff2b6fd6, 0xff7a4fd0, 0xffc2408a, 0xffe5484d};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int color, paper, ink, quiet;
    private final float dp;
    private final boolean selected, reset, custom;
    private SweepGradient wheel;

    NativeAccentSwatch(NativeTheme theme, int color, boolean selected, boolean reset, boolean custom) {
        this.color = color;
        this.selected = selected;
        this.reset = reset;
        this.custom = custom;
        dp = theme.density;
        paper = NativeSettingsViews.panelColor(theme);
        ink = theme.fg;
        quiet = theme.fgSub;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        if (custom) wheel = new SweepGradient(bounds.exactCenterX(), bounds.exactCenterY(), WHEEL, null);
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        float x = b.exactCenterX(), y = b.exactCenterY();
        float r = Math.max(0, Math.min(13f * dp, Math.min(b.width(), b.height()) / 2f - 3f * dp));
        if (r == 0) return;
        if (selected) {
            paint.setColor(ink);
            canvas.drawCircle(x, y, r + 3.5f * dp, paint);
            paint.setColor(paper);
            canvas.drawCircle(x, y, r + 1.8f * dp, paint);
        }
        paint.setColor(color);
        paint.setShader(wheel);
        canvas.drawCircle(x, y, r, paint);
        paint.setShader(null);
        paint.setColor(ThemeTokens.withAlpha(ink, 0x24));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp);
        canvas.drawCircle(x, y, r - dp * .5f, paint);
        if (reset) {
            paint.setColor(quiet);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(x - r * .35f, y + r * .35f, x + r * .35f, y - r * .35f, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
