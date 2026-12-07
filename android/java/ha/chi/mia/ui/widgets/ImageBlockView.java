package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

/**
 * 144Hz 锁宽高比图片块控件（防图片加载把文字顶跳）：
 * - 网关已窥探本地图片宽高时，首帧 onMeasure 即锁死准确高度；
 * - 支持 bindGen 守卫丢弃过期异步回调，缺图时展示清晰提示胶囊。
 */
public final class ImageBlockView extends FrameLayout {
    private final ImageView imageView;
    private final TextView statusLabel;
    private final GradientDrawable cardBg = new GradientDrawable();

    private NativeTheme theme;
    private NativeTheme boundTheme;
    private int aspectW;
    private int aspectH;
    private boolean missingMode;
    private String boundSourceKey = "";
    private long bindGen;
    private Bitmap boundBitmap;
    private String lastStatusText = "";
    private boolean suppressChildRelayout;

    public ImageBlockView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.theme = theme;
        LayoutParams lp = new LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        setLayoutParams(lp);
        setClipToOutline(true);

        imageView = new ImageView(ctx);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setAdjustViewBounds(false);
        addView(imageView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        statusLabel = new TextView(ctx);
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setMaxLines(2);
        statusLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        statusLabel.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        addView(statusLabel, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        setBackground(cardBg);
        applyTheme(theme);
    }

    public void applyTheme(NativeTheme t) {
        if (t == null || boundTheme == t) return;
        boundTheme = t;
        this.theme = t;
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(t.skin);
        cardBg.setColor(t.tokens.bg3);
        cardBg.setCornerRadius(goucheng ? 0f : t.dpF(12));
        if (goucheng) {
            int strokePx = Math.max(1, t.dp(1.5f));
            cardBg.setStroke(strokePx, t.fg);
            setPadding(strokePx, strokePx, strokePx, strokePx);
        } else {
            cardBg.setStroke(0, 0);
            setPadding(0, 0, 0, 0);
        }
        statusLabel.setTextColor(t.fgSub);
        statusLabel.setTypeface(t.bodyTypeface);
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * t.fontScale);
    }

    public long beginBind(ImageBlock block, NativeTheme t) {
        return beginBind(block, t, null);
    }

    public static boolean shouldRelayoutOnDeliver(int aspectW, int aspectH) {
        return aspectW <= 0 || aspectH <= 0;
    }

    public static boolean shouldSwapBitmap(Object curBmp, Object nextBmp) {
        return curBmp != nextBmp;
    }

    public static boolean shouldSuppressBeginBindRelayout(boolean layoutChanged, boolean laidOut, boolean nextStatusVisible) {
        return !layoutChanged && laidOut && !nextStatusVisible;
    }

    @Override
    public void requestLayout() {
        if (suppressChildRelayout) {
            invalidate();
            return;
        }
        super.requestLayout();
    }

    public long beginBind(ImageBlock block, NativeTheme t, Bitmap preloaded) {
        applyTheme(t);
        long gen = ++bindGen;
        boolean wasMissingMode = this.missingMode;
        int prevW = this.aspectW;
        int prevH = this.aspectH;

        boolean nextMissing = block.missing();
        int nextW = block.width();
        int nextH = block.height();
        String nextSourceKey = block.sourceKey();
        boolean hasPreloaded = !nextMissing && preloaded != null && !preloaded.isRecycled();
        if (hasPreloaded && (nextW <= 0 || nextH <= 0)) {
            nextW = preloaded.getWidth();
            nextH = preloaded.getHeight();
        }
        boolean sameSourceKey = !wasMissingMode && !nextMissing
            && !nextSourceKey.isEmpty() && nextSourceKey.equals(boundSourceKey);

        this.aspectW = nextW;
        this.aspectH = nextH;
        this.missingMode = nextMissing;

        boolean nextStatusVisible = nextMissing
            || (!hasPreloaded && (!sameSourceKey || imageView.getDrawable() == null));
        boolean layoutChanged = prevW != nextW || prevH != nextH || wasMissingMode != nextMissing;
        boolean suppress = shouldSuppressBeginBindRelayout(layoutChanged, isLaidOut(), nextStatusVisible);
        if (suppress) suppressChildRelayout = true;
        try {
            if (nextMissing) {
                boundSourceKey = "";
                clearImageDrawable();
                setVisibilityIfChanged(imageView, View.GONE);
                setVisibilityIfChanged(statusLabel, View.VISIBLE);
                String label = block.path().isEmpty() ? block.url() : block.path();
                setStatusTextIfChanged(NativeTheme.f("本机读不到图片：{0}", label.isEmpty() ? block.alt() : label));
            } else if (hasPreloaded) {
                boundSourceKey = nextSourceKey;
                setVisibilityIfChanged(statusLabel, View.GONE);
                setVisibilityIfChanged(imageView, View.VISIBLE);
                setImageBitmapIfChanged(preloaded);
            } else {
                if (!sameSourceKey || imageView.getDrawable() == null) {
                    clearImageDrawable();
                    setVisibilityIfChanged(imageView, View.VISIBLE);
                    setVisibilityIfChanged(statusLabel, View.VISIBLE);
                    setStatusTextIfChanged(NativeTheme.t("加载图片中…"));
                } else {
                    setVisibilityIfChanged(statusLabel, View.GONE);
                    setVisibilityIfChanged(imageView, View.VISIBLE);
                }
                boundSourceKey = nextSourceKey;
            }
        } finally {
            if (suppress) suppressChildRelayout = false;
        }

        if (layoutChanged) {
            super.requestLayout();
        }
        return gen;
    }

    public void deliverBitmap(long gen, Bitmap bmp) {
        if (gen != bindGen) return;
        if (bmp == null || bmp.isRecycled()) {
            deliverError(gen, NativeTheme.t("解码失败"));
            return;
        }
        boolean needRelayout = shouldRelayoutOnDeliver(aspectW, aspectH);
        if (needRelayout) {
            aspectW = bmp.getWidth();
            aspectH = bmp.getHeight();
            super.requestLayout();
        }
        boolean suppress = !needRelayout && isLaidOut();
        if (suppress) suppressChildRelayout = true;
        try {
            setVisibilityIfChanged(statusLabel, View.GONE);
            setVisibilityIfChanged(imageView, View.VISIBLE);
            setImageBitmapIfChanged(bmp);
        } finally {
            if (suppress) suppressChildRelayout = false;
        }
    }

    public void deliverError(long gen, String reason) {
        if (gen != bindGen) return;
        boundSourceKey = "";
        missingMode = true;
        clearImageDrawable();
        setVisibilityIfChanged(imageView, View.GONE);
        setVisibilityIfChanged(statusLabel, View.VISIBLE);
        setStatusTextIfChanged(NativeTheme.f("图片加载失败：{0}",
            (reason == null || reason.isEmpty()) ? NativeTheme.t("未知原因") : reason));
        super.requestLayout();
    }

    private void clearImageDrawable() {
        if (boundBitmap != null || imageView.getDrawable() != null) {
            boundBitmap = null;
            imageView.setImageDrawable(null);
        }
    }

    private void setImageBitmapIfChanged(Bitmap bmp) {
        if (shouldSwapBitmap(boundBitmap, bmp)) {
            boundBitmap = bmp;
            imageView.setImageBitmap(bmp);
        }
    }

    private static void setVisibilityIfChanged(View v, int vis) {
        if (v.getVisibility() != vis) {
            v.setVisibility(vis);
        }
    }

    private void setStatusTextIfChanged(String next) {
        String s = next == null ? "" : next;
        if (!s.equals(lastStatusText)) {
            lastStatusText = s;
            statusLabel.setText(s);
        }
    }

    public int targetWidthPx() {
        int maxW = Math.min(getResources().getDisplayMetrics().widthPixels - theme.dp(28), theme.dp(460));
        return Math.max(theme.dp(180), maxW);
    }

    public int targetHeightPx() {
        return theme.dp(340);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int availW = MeasureSpec.getSize(widthMeasureSpec);
        if (availW <= 0) availW = targetWidthPx();
        int maxW = Math.min(availW, theme.dp(460));
        int maxH = theme.dp(340);
        int outW = maxW;
        int outH;
        if (missingMode) {
            outH = theme.dp(56);
        } else if (aspectW > 0 && aspectH > 0) {
            float ratio = (float) aspectH / (float) aspectW;
            outH = Math.round(maxW * ratio);
            if (outH > maxH) {
                outH = maxH;
                outW = Math.max(theme.dp(120), Math.round(maxH / ratio));
            }
            outH = Math.max(theme.dp(64), outH);
        } else {
            // 未知尺寸先用稳态 16:9 占位，尽量减少高度跳变
            outH = Math.min(maxH, Math.round(maxW * 0.56f));
        }
        int ws = MeasureSpec.makeMeasureSpec(outW, MeasureSpec.EXACTLY);
        int hs = MeasureSpec.makeMeasureSpec(outH, MeasureSpec.EXACTLY);
        super.onMeasure(ws, hs);
    }
}
