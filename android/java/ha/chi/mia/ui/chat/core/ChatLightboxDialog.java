package ha.chi.mia.ui.chat.core;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.ImageFetcher;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.theme.NativeTheme;

/** 原生全屏图片灯箱（支持双指缩放、双击复位与路径展示，零 WebView）。 */
public final class ChatLightboxDialog {
    private ChatLightboxDialog() {}

    /** 纯 JVM 可测灯箱顶栏安全内边距计算：[left, top, right, bottom]。 */
    public static int[] computeLightboxTopBarPadding(
        int baseH, int baseTop, int baseBot, int insetLeft, int insetTop, int insetRight
    ) {
        return new int[] {
            baseH + Math.max(0, insetLeft),
            baseTop + Math.max(0, insetTop),
            baseH + Math.max(0, insetRight),
            baseBot
        };
    }

    public static void show(Context ctx, ImageBlock block, ImageFetcher fetcher, NativeTheme theme) {
        if (ctx == null || block == null || fetcher == null) return;
        Dialog dialog = new Dialog(ctx, android.R.style.Theme_NoTitleBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(Color.parseColor("#E60D0F12"));

        ZoomImageView img = new ZoomImageView(ctx);
        root.addView(img, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int baseH = theme.dp(16);
        final int baseTop = theme.dp(16);
        final int baseBot = theme.dp(12);
        LinearLayout topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(baseH, baseTop, baseH, baseBot);
        topBar.setBackgroundColor(Color.parseColor("#88000000"));
        root.addView(topBar, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        TextView caption = new TextView(ctx);
        String label = !block.path().isEmpty() ? block.path() : (!block.alt().isEmpty() ? block.alt() : block.url());
        caption.setText(label);
        caption.setTextColor(Color.WHITE);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        caption.setTypeface(theme.bodyTypeface);
        caption.setMaxLines(1);
        caption.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        topBar.addView(caption, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(ctx);
        close.setText("关闭");
        close.setTextColor(Color.WHITE);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        close.setTypeface(theme.bodyBoldTypeface);
        close.setPadding(theme.dp(12), theme.dp(6), theme.dp(4), theme.dp(6));
        close.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(close);

        TextView loading = new TextView(ctx);
        loading.setText("加载原图中…");
        loading.setTextColor(Color.LTGRAY);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        loading.setTypeface(theme.bodyTypeface);
        loading.setGravity(Gravity.CENTER);
        root.addView(loading, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l;
            int t;
            int r;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets ins = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                l = ins.left;
                t = ins.top;
                r = ins.right;
            } else {
                l = insets.getSystemWindowInsetLeft();
                t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight();
                if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                    DisplayCutout dc = insets.getDisplayCutout();
                    l = Math.max(l, dc.getSafeInsetLeft());
                    t = Math.max(t, dc.getSafeInsetTop());
                    r = Math.max(r, dc.getSafeInsetRight());
                }
            }
            int[] pad = computeLightboxTopBarPadding(baseH, baseTop, baseBot, l, t, r);
            topBar.setPadding(pad[0], pad[1], pad[2], pad[3]);
            return insets;
        });

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.getDecorView().setPadding(0, 0, 0, 0);
            win.setStatusBarColor(Color.TRANSPARENT);
            win.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 30) {
                win.setDecorFitsSystemWindows(false);
            } else {
                win.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                );
            }
            WindowManager.LayoutParams wlp = win.getAttributes();
            if (Build.VERSION.SDK_INT >= 30) {
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                win.setAttributes(wlp);
            } else if (Build.VERSION.SDK_INT >= 28) {
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                win.setAttributes(wlp);
            }
        }
        dialog.show();
        root.requestApplyInsets();

        int maxW = ctx.getResources().getDisplayMetrics().widthPixels;
        int maxH = ctx.getResources().getDisplayMetrics().heightPixels;
        fetcher.loadImage(block.path(), block.url(), maxW, maxH, new ImageFetcher.Callback() {
            @Override
            public void onLoaded(Bitmap bitmap) {
                if (!dialog.isShowing()) return;
                loading.setVisibility(TextView.GONE);
                img.setImageBitmap(bitmap);
            }

            @Override
            public void onError(String reason) {
                if (!dialog.isShowing()) return;
                loading.setText("加载失败：" + (reason == null ? "未知错误" : reason));
            }
        });
    }

    private static final class ZoomImageView extends ImageView {
        private final Matrix matrix = new Matrix();
        private final ScaleGestureDetector scaleDetector;
        private float scale = 1f;
        private float lastX, lastY;
        private boolean dragging;
        private long lastTapAt;

        ZoomImageView(Context ctx) {
            super(ctx);
            setScaleType(ScaleType.FIT_CENTER);
            scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    float next = Math.max(1f, Math.min(4f, scale * d.getScaleFactor()));
                    float factor = next / scale;
                    scale = next;
                    if (scale <= 1.01f) {
                        resetZoom();
                    } else {
                        setScaleType(ScaleType.MATRIX);
                        matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                        setImageMatrix(matrix);
                    }
                    return true;
                }
            });
        }

        private void resetZoom() {
            scale = 1f;
            matrix.reset();
            setScaleType(ScaleType.FIT_CENTER);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            scaleDetector.onTouchEvent(e);
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                long now = e.getEventTime();
                if (now - lastTapAt < 280L) {
                    resetZoom();
                    lastTapAt = 0;
                    return true;
                }
                lastTapAt = now;
                lastX = e.getX();
                lastY = e.getY();
                dragging = scale > 1.01f;
            } else if (act == MotionEvent.ACTION_MOVE && dragging && !scaleDetector.isInProgress()) {
                matrix.postTranslate(e.getX() - lastX, e.getY() - lastY);
                setImageMatrix(matrix);
                lastX = e.getX();
                lastY = e.getY();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                dragging = false;
            }
            return true;
        }
    }
}
