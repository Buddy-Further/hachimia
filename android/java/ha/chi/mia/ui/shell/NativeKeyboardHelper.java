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

    private NativeKeyboardHelper() {}

    /** 纯 JVM 可测软键盘净顶起高度计算（剥离底部系统手势条高度，避免二重抬升）。 */
    public static int computeImeLiftBottom(int sysBottom, int imeBottom) {
        return Math.max(0, imeBottom - Math.max(0, sysBottom));
    }

    public static void attach(Activity act, View root) {
        attach(act, root, null);
    }

    public static void attach(Activity act, View root, InsetsListener listener) {
        if (act == null || root == null) return;
        root.setFitsSystemWindows(false);
        configureSystemBars(act.getWindow());

        if (Build.VERSION.SDK_INT >= 30) {
            act.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            attachApi30(act, root, listener);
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

    private static void attachApi30(Activity act, View root, InsetsListener listener) {
        if (Build.VERSION.SDK_INT < 30) return;
        act.getWindow().setDecorFitsSystemWindows(false);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsets.Type.ime());
            applyPaddingIfChanged(v, 0, 0, 0, computeImeLiftBottom(sys.bottom, ime.bottom));
            if (listener != null) listener.onSystemInsets(sys.left, sys.top, sys.right, sys.bottom);
            return WindowInsets.CONSUMED;
        });

        root.setWindowInsetsAnimationCallback(new WindowInsetsAnimation.Callback(
            WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
            @NonNull
            @Override
            public WindowInsets onProgress(
                @NonNull WindowInsets insets,
                @NonNull List<WindowInsetsAnimation> runningAnimations
            ) {
                Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                applyPaddingIfChanged(root, 0, 0, 0, computeImeLiftBottom(sys.bottom, ime.bottom));
                if (listener != null) listener.onSystemInsets(sys.left, sys.top, sys.right, sys.bottom);
                return insets;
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
