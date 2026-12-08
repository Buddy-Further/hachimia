package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.WindowManager;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * P2 144Hz 软键盘与全面屏 WindowInsets 协调器：
 * - 统一配置透明状态栏与导航栏（edge-to-edge 无双色接缝）；
 * - API >= 30：运行期动态设 SOFT_INPUT_ADJUST_NOTHING，仅把纯软键盘净顶起高度作为 root paddingBottom，
 *   系统安全区 Insets 通过 InsetsListener 拆分路由到顶栏/抽屉/输入区；
 * - API 26~29：沿用 adjustResize 由 root 吸收全部 Insets，并向 InsetsListener 传零防止重复撑高输入区。
 */
public final class NativeKeyboardHelper {
    public interface InsetsListener {
        void onSystemInsets(int left, int top, int right, int bottom);
    }

    /** API 30+ 软键盘 120/144Hz GPU 平移委托：动画帧仅改 translationY（0 measure/layout），结束一次性落 padding。 */
    public interface ImeAnimationDelegate {
        int computeListLiftPx(int startLift, int endLift);
        void onImeTranslation(float composerTy, float listTy);
    }

    private NativeKeyboardHelper() {}

    /** 纯 JVM 可测软键盘净顶起高度计算（剥离底部系统手势条高度，避免二重抬升）。 */
    public static int computeImeLiftBottom(int sysBottom, int imeBottom) {
        return Math.max(0, imeBottom - Math.max(0, sysBottom));
    }

    public static void attach(Activity act, View root) {
        attach(act, root, null, null);
    }

    public static void attach(Activity act, View root, InsetsListener listener) {
        attach(act, root, listener, null);
    }

    public static void attach(Activity act, View root, InsetsListener listener, ImeAnimationDelegate imeDelegate) {
        if (act == null || root == null) return;
        root.setFitsSystemWindows(false);
        configureSystemBars(act.getWindow());

        if (Build.VERSION.SDK_INT >= 30) {
            act.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            attachApi30(act, root, listener, imeDelegate);
        } else {
            attachLegacy(root, listener);
        }
        root.requestApplyInsets();
    }

    private static void configureSystemBars(Window w) {
        if (w == null) return;
        w.setStatusBarColor(Color.TRANSPARENT);
        View decor = w.getDecorView();
        int vis = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (Build.VERSION.SDK_INT >= 30) {
            vis |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            w.setNavigationBarColor(Color.TRANSPARENT);
            w.setNavigationBarContrastEnforced(false);
        }
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() | vis);
    }

    private static void attachApi30(Activity act, View root, InsetsListener listener, ImeAnimationDelegate imeDelegate) {
        if (Build.VERSION.SDK_INT < 30) return;
        act.getWindow().setDecorFitsSystemWindows(false);

        final boolean[] imeAnimating = { false };
        final boolean[] opening = { false };
        final int[] startLift = { 0 };
        final int[] endLift = { 0 };
        final float[] listRatio = { 0f };

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsets.Type.ime());
            int lift = computeImeLiftBottom(sys.bottom, ime.bottom);
            if (listener != null) listener.onSystemInsets(sys.left, sys.top, sys.right, sys.bottom);
            if (imeDelegate == null || !imeAnimating[0]) {
                applyPaddingIfChanged(v, 0, 0, 0, lift);
                if (imeDelegate != null) imeDelegate.onImeTranslation(0f, 0f);
            } else {
                endLift[0] = lift;
                opening[0] = lift > startLift[0];
                int span = Math.abs(lift - startLift[0]);
                if (opening[0]) {
                    int listLift = imeDelegate.computeListLiftPx(startLift[0], lift);
                    listRatio[0] = span > 0 ? Math.max(0f, Math.min(1f, listLift / (float) span)) : 0f;
                } else {
                    int listLift = imeDelegate.computeListLiftPx(lift, startLift[0]);
                    listRatio[0] = span > 0 ? Math.max(0f, Math.min(1f, listLift / (float) span)) : 0f;
                    applyPaddingIfChanged(v, 0, 0, 0, lift);
                    imeDelegate.onImeTranslation(-span, -span * listRatio[0]);
                }
            }
            return WindowInsets.CONSUMED;
        });

        root.setWindowInsetsAnimationCallback(new WindowInsetsAnimation.Callback(
            WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
            @Override
            public void onPrepare(@NonNull WindowInsetsAnimation animation) {
                if ((animation.getTypeMask() & WindowInsets.Type.ime()) != 0) {
                    imeAnimating[0] = true;
                    startLift[0] = root.getPaddingBottom();
                    endLift[0] = startLift[0];
                }
            }

            @NonNull
            @Override
            public WindowInsets onProgress(
                @NonNull WindowInsets insets,
                @NonNull List<WindowInsetsAnimation> runningAnimations
            ) {
                boolean hasIme = false;
                for (int i = 0; i < runningAnimations.size(); i++) {
                    if ((runningAnimations.get(i).getTypeMask() & WindowInsets.Type.ime()) != 0) {
                        hasIme = true;
                        break;
                    }
                }
                Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                int curLift = computeImeLiftBottom(sys.bottom, ime.bottom);
                if (imeDelegate != null && imeAnimating[0] && hasIme) {
                    float base = opening[0] ? startLift[0] : endLift[0];
                    float delta = Math.max(0f, curLift - base);
                    imeDelegate.onImeTranslation(-delta, -delta * listRatio[0]);
                } else {
                    applyPaddingIfChanged(root, 0, 0, 0, curLift);
                    if (listener != null) listener.onSystemInsets(sys.left, sys.top, sys.right, sys.bottom);
                }
                return insets;
            }

            @Override
            public void onEnd(@NonNull WindowInsetsAnimation animation) {
                if ((animation.getTypeMask() & WindowInsets.Type.ime()) == 0) return;
                imeAnimating[0] = false;
                int finalLift = endLift[0];
                WindowInsets latest = root.getRootWindowInsets();
                if (latest != null) {
                    Insets sys = latest.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    Insets ime = latest.getInsets(WindowInsets.Type.ime());
                    finalLift = computeImeLiftBottom(sys.bottom, ime.bottom);
                }
                if (imeDelegate != null) imeDelegate.onImeTranslation(0f, 0f);
                applyPaddingIfChanged(root, 0, 0, 0, finalLift);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static void attachLegacy(View root, InsetsListener listener) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l = insets.getSystemWindowInsetLeft();
            int t = insets.getSystemWindowInsetTop();
            int r = insets.getSystemWindowInsetRight();
            int b = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout cut = insets.getDisplayCutout();
                if (cut != null) {
                    l = Math.max(l, cut.getSafeInsetLeft());
                    t = Math.max(t, cut.getSafeInsetTop());
                    r = Math.max(r, cut.getSafeInsetRight());
                    b = Math.max(b, cut.getSafeInsetBottom());
                }
            }
            applyPaddingIfChanged(v, l, t, r, b);
            if (listener != null) listener.onSystemInsets(0, 0, 0, 0);
            return insets.consumeSystemWindowInsets();
        });
    }

    private static void applyPaddingIfChanged(View v, int l, int t, int r, int b) {
        if (v.getPaddingLeft() != l || v.getPaddingTop() != t
            || v.getPaddingRight() != r || v.getPaddingBottom() != b) {
            v.setPadding(l, t, r, b);
        }
    }
}
