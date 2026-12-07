package ha.chi.mia.ui.chat.core;

import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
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
import android.widget.Toast;

import ha.chi.mia.ui.chat.contract.ImageFetcher;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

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
        caption.setShadowLayer(theme.dpF(2f), 0f, theme.dpF(1f), 0xCC000000);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        capLp.rightMargin = theme.dp(12);
        topBar.addView(caption, capLp);

        ImageView downloadBtn = makeCircleIconBtn(ctx, theme, "ic_download", NativeTheme.t("保存"));
        topBar.addView(downloadBtn);

        ImageView closeBtn = makeCircleIconBtn(ctx, theme, "ic_close", NativeTheme.t("关闭"));
        LinearLayout.LayoutParams closeLp = (LinearLayout.LayoutParams) closeBtn.getLayoutParams();
        closeLp.leftMargin = theme.dp(10);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(closeBtn, closeLp);

        TextView loading = new TextView(ctx);
        loading.setText(NativeTheme.t("加载原图中…"));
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
            win.setWindowAnimations(0);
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

        final int maxW = ctx.getResources().getDisplayMetrics().widthPixels;
        final int maxH = ctx.getResources().getDisplayMetrics().heightPixels;
        final Bitmap[] loadedBmp = new Bitmap[1];
        final AtomicBoolean saving = new AtomicBoolean(false);
        final Context appCtx = ctx.getApplicationContext();

        downloadBtn.setOnClickListener(v -> {
            if (saving.get()) return;
            Bitmap cur = loadedBmp[0];
            if (cur != null && !cur.isRecycled()) {
                saveBitmapAsync(appCtx, cur, block, saving);
                return;
            }
            saving.set(true);
            fetcher.loadImage(block.path(), block.url(), maxW, maxH, new ImageFetcher.Callback() {
                @Override
                public void onLoaded(Bitmap bitmap) {
                    if (bitmap != null && !bitmap.isRecycled()) {
                        loadedBmp[0] = bitmap;
                        saveBitmapAsync(appCtx, bitmap, block, saving);
                    } else {
                        saving.set(false);
                        toastMain(appCtx, NativeTheme.f("保存失败：{0}", NativeTheme.t("未知错误")));
                    }
                }

                @Override
                public void onError(String reason) {
                    saving.set(false);
                    String err = reason == null || reason.isEmpty() ? NativeTheme.t("未知错误") : reason;
                    toastMain(appCtx, NativeTheme.f("保存失败：{0}", err));
                }
            });
        });

        fetcher.loadImage(block.path(), block.url(), maxW, maxH, new ImageFetcher.Callback() {
            @Override
            public void onLoaded(Bitmap bitmap) {
                if (!dialog.isShowing()) return;
                loadedBmp[0] = bitmap;
                loading.setVisibility(TextView.GONE);
                img.setImageBitmap(bitmap);
            }

            @Override
            public void onError(String reason) {
                if (!dialog.isShowing()) return;
                String err = reason == null || reason.isEmpty() ? NativeTheme.t("未知错误") : reason;
                loading.setText(NativeTheme.f("加载失败：{0}", err));
            }
        });
    }

    private static ImageView makeCircleIconBtn(Context ctx, NativeTheme theme, String iconName, String desc) {
        ImageView btn = new ImageView(ctx);
        int sz = theme.dp(40);
        int pad = theme.dp(10);
        btn.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        btn.setPadding(pad, pad, pad, pad);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setContentDescription(desc);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setStateListAnimator(null);
        GradientDrawable scrim = new GradientDrawable();
        scrim.setShape(GradientDrawable.OVAL);
        scrim.setColor(0x88000000);
        btn.setBackground(scrim);
        ThemeIcons.applyTo(btn, iconName, Color.WHITE);
        return btn;
    }

    private static void saveBitmapAsync(Context appCtx, Bitmap bmp, ImageBlock block, AtomicBoolean saving) {
        saving.set(true);
        new Thread(() -> {
            Uri inserted = null;
            ContentResolver cr = appCtx.getContentResolver();
            try {
                String src = (!block.path().isEmpty() ? block.path() : block.url()).toLowerCase(Locale.ROOT);
                boolean isJpeg = src.endsWith(".jpg") || src.endsWith(".jpeg");
                Bitmap.CompressFormat fmt = isJpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
                String mime = isJpeg ? "image/jpeg" : "image/png";
                String ext = isJpeg ? ".jpg" : ".png";
                int quality = isJpeg ? 95 : 100;

                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, "hachimia_" + System.currentTimeMillis() + ext);
                values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                if (Build.VERSION.SDK_INT >= 29) {
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/hachimia");
                    values.put(MediaStore.Images.Media.IS_PENDING, 1);
                }
                inserted = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (inserted == null) throw new IllegalStateException("MediaStore insert returned null");

                try (OutputStream out = cr.openOutputStream(inserted)) {
                    if (out == null || !bmp.compress(fmt, quality, out)) {
                        throw new IllegalStateException("Bitmap compress failed");
                    }
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues ready = new ContentValues();
                    ready.put(MediaStore.Images.Media.IS_PENDING, 0);
                    cr.update(inserted, ready, null, null);
                }
                toastMain(appCtx, NativeTheme.t("已保存到相册"));
            } catch (Exception e) {
                if (inserted != null) {
                    try {
                        cr.delete(inserted, null, null);
                    } catch (Exception ignored) {
                        /* 忽略清理未完成的 MediaStore 记录异常 */
                    }
                }
                String msg = e.getMessage() == null || e.getMessage().isEmpty()
                    ? NativeTheme.t("未知错误") : e.getMessage();
                toastMain(appCtx, NativeTheme.f("保存失败：{0}", msg));
            } finally {
                saving.set(false);
            }
        }, "hachimia-save-img").start();
    }

    private static void toastMain(Context appCtx, String msg) {
        new Handler(Looper.getMainLooper()).post(() ->
            Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
        );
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
