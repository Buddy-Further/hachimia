package ha.chi.mia.ui.theme;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 顶部轻量浮层提示胶囊（替代系统底部白色大 Toast）：
 * - 锚定于状态栏 + 顶栏下方，永不遮挡底部输入栏、附件预览条、选区条或软键盘；
 * - 自动跟随应用内 NativeTheme / SkinRules（深浅色与皮肤圆角/描边一致）；
 * - 单实例复用：连续提示就地刷新并顺延计时，不再把多条系统 Toast 排成长队；
 * - 非 Activity 宿主或销毁中自动回退系统 Toast。
 */
public final class UiToast {
    public static final long DURATION_SHORT_MS = 2100L;
    public static final long DURATION_LONG_MS = 3400L;
    private static final int TAG_TOAST_HOLDER = 0x7F0A1931;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private UiToast() {}

    public static void show(Context ctx, CharSequence msg) {
        show(ctx, null, msg, DURATION_SHORT_MS);
    }

    public static void showLong(Context ctx, CharSequence msg) {
        show(ctx, null, msg, DURATION_LONG_MS);
    }

    public static void show(Context ctx, NativeTheme theme, CharSequence msg) {
        show(ctx, theme, msg, DURATION_SHORT_MS);
    }

    public static void showLong(Context ctx, NativeTheme theme, CharSequence msg) {
        show(ctx, theme, msg, DURATION_LONG_MS);
    }

    public static void show(Context ctx, NativeTheme theme, CharSequence msg, long durationMs) {
        if (ctx == null || msg == null) return;
        String text = msg.toString().trim();
        if (text.isEmpty()) return;
        long dur = Math.max(800L, durationMs);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showOnMain(ctx, theme, text, dur);
        } else {
            MAIN.post(() -> showOnMain(ctx, theme, text, dur));
        }
    }

    private static void showOnMain(Context ctx, NativeTheme providedTheme, String text, long durationMs) {
        Activity act = findActivity(ctx);
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            Toast.makeText(ctx, text, durationMs >= DURATION_LONG_MS ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            return;
        }
        View content = act.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout root)) {
            Toast.makeText(act, text, durationMs >= DURATION_LONG_MS ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            return;
        }
        NativeTheme theme = providedTheme != null ? providedTheme : NativeTheme.defaultTheme(act);
        Holder holder = getOrCreate(act, root, theme);
        holder.show(root, theme, text, durationMs);
    }

    private static Holder getOrCreate(Activity act, FrameLayout root, NativeTheme theme) {
        Object tag = root.getTag(TAG_TOAST_HOLDER);
        if (tag instanceof Holder h && h.view.getParent() == root) return h;
        Holder h = new Holder(act, theme);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.addView(h.view, lp);
        root.setTag(TAG_TOAST_HOLDER, h);
        return h;
    }

    private static Activity findActivity(Context ctx) {
        Context cur = ctx;
        for (int depth = 0; cur != null && depth < 12; depth++) {
            if (cur instanceof Activity a) return a;
            if (cur instanceof ContextWrapper cw) cur = cw.getBaseContext();
            else break;
        }
        return null;
    }

    private static int topSystemInsetPx(View root) {
        WindowInsets wi = root.getRootWindowInsets();
        if (wi == null) return 0;
        if (Build.VERSION.SDK_INT >= 30) {
            int status = wi.getInsets(WindowInsets.Type.statusBars()).top;
            int cutout = wi.getInsets(WindowInsets.Type.displayCutout()).top;
            return Math.max(status, cutout);
        }
        return wi.getSystemWindowInsetTop();
    }

    private static final class Holder {
        final TextView view;
        private final GradientDrawable bg = new GradientDrawable();
        private Runnable pendingHide;
        private int gen;

        Holder(Activity act, NativeTheme theme) {
            view = new TextView(act);
            view.setBackground(bg);
            view.setGravity(Gravity.CENTER);
            view.setMaxLines(2);
            view.setEllipsize(TextUtils.TruncateAt.END);
            view.setIncludeFontPadding(false);
            view.setClickable(false);
            view.setFocusable(false);
            view.setVisibility(View.GONE);
            view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { /* 无额外订阅 */ }
                @Override public void onViewDetachedFromWindow(View v) {
                    gen++;
                    cancelPendingHide();
                    view.animate().cancel();
                }
            });
            applyTheme(theme);
        }

        private void cancelPendingHide() {
            if (pendingHide != null) {
                MAIN.removeCallbacks(pendingHide);
                pendingHide = null;
            }
        }

        private void applyTheme(NativeTheme theme) {
            SkinRules rules = theme.tokens.rules;
            bg.setColor(theme.tokens.bg2);
            bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(18f)));
            bg.setStroke(theme.borderPx(rules.cardStrokeDp(1f)), rules.strokeColor(theme.tokens.border, theme.tokens));
            view.setTextColor(theme.fg);
            view.setTypeface(theme.uiTypeface);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            view.setPadding(theme.dp(14), theme.dp(8), theme.dp(14), theme.dp(8));
            view.setElevation(theme.dpF(4f));
        }

        void show(FrameLayout root, NativeTheme theme, String text, long durationMs) {
            final int myGen = ++gen;
            cancelPendingHide();
            view.animate().cancel();
            applyTheme(theme);
            int availW = root.getWidth() > 0 ? Math.max(theme.dp(180), root.getWidth() - theme.dp(40)) : theme.dp(320);
            view.setMaxWidth(Math.min(availW, theme.dp(340)));
            if (view.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
                int top = topSystemInsetPx(root) + theme.dp(56);
                int side = theme.dp(20);
                if (lp.topMargin != top || lp.leftMargin != side || lp.rightMargin != side) {
                    lp.topMargin = top;
                    lp.leftMargin = side;
                    lp.rightMargin = side;
                    view.setLayoutParams(lp);
                }
            }
            view.setText(text);
            view.bringToFront();
            boolean wasVisible = view.getVisibility() == View.VISIBLE && view.getAlpha() > 0.5f;
            view.setVisibility(View.VISIBLE);
            if (!UiMotion.enabled() || wasVisible) {
                view.setAlpha(1f);
                view.setTranslationY(0f);
            } else {
                view.setAlpha(0f);
                view.setTranslationY(-theme.dpF(6f));
                view.animate().alpha(1f).translationY(0f).setDuration(130L).setListener(null).start();
            }
            pendingHide = () -> {
                pendingHide = null;
                if (gen == myGen) hide();
            };
            MAIN.postDelayed(pendingHide, durationMs);
        }

        private void hide() {
            if (view.getVisibility() != View.VISIBLE) return;
            if (!UiMotion.enabled()) {
                view.setVisibility(View.GONE);
                return;
            }
            final int myGen = gen;
            view.animate().alpha(0f).translationY(-view.getResources().getDisplayMetrics().density * 4f)
                .setDuration(160L)
                .withEndAction(() -> {
                    if (gen == myGen) {
                        view.setVisibility(View.GONE);
                        view.setTranslationY(0f);
                        view.setAlpha(1f);
                    }
                }).start();
        }
    }
}
