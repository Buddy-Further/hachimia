package ha.chi.mia;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.provider.Settings;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import java.util.TreeSet;

/**
 * 应用内刷新率（核心逻辑，无界面）。
 *
 * 普通应用想让系统提刷新率，是把窗口的 preferredRefreshRate 投上去。小米 / 红米（HyperOS）
 * 把 hachimia 认成「游戏」之后（云端按包名判定，设置 → 刷新率里显示为「跟随应用内设置」），
 * DisplayModeDirector 会忽略窗口投票（mIgnorePreferredRefreshRate: true）；游戏自己的帧率
 * 走的是 Joyose → PowerKeeper 的 com.xiaomi.joyose.OVERRIDE_GAME_FRESHRATE 广播。
 * 所以这里两条都发：别的系统没有这个接收器，多一条广播无害。
 *
 * 取的都是系统里用户选的刷新率（跟随系统），不提供应用内开关。
 */
final class FrameRate {
    private static final String ACTION_MIUI_GAME_FPS = "com.xiaomi.joyose.OVERRIDE_GAME_FRESHRATE";

    private FrameRate() {}

    /** 回到前台 / 心跳时调：窗口投票 + Android 12–14 LTPO 高刷模式匹配 + （小米上）给 PowerKeeper 报应用自己的帧率 */
    static void apply(Activity a) {
        int rate = target(a);
        // Android 15+ (SDK 35+) 支持原生 ARR（Adaptive Refresh Rate），硬锁 preferredDisplayModeId 会打断系统无缝变频；
        // 仅在 Android 14 及以下且目标刷新率高于 60Hz 时才匹配 modeId，绝不把窗口硬锁到低刷档。
        int modeId = (Build.VERSION.SDK_INT < 35 && rate > 60) ? modeIdFor(a, rate) : 0;
        Window w = a.getWindow();
        WindowManager.LayoutParams lp = w.getAttributes();
        boolean dirty = false;
        if (lp.preferredRefreshRate != rate) {
            lp.preferredRefreshRate = rate;
            dirty = true;
        }
        if (lp.preferredDisplayModeId != modeId) {
            lp.preferredDisplayModeId = modeId;
            dirty = true;
        }
        if (dirty) {
            try { w.setAttributes(lp); } catch (Throwable ignored) {}
        }
        Intent i = new Intent(ACTION_MIUI_GAME_FPS).setPackage("com.miui.powerkeeper");
        i.putExtra("override_pkg_name", a.getPackageName());
        i.putExtra("override_freshrate", rate);
        try { a.sendBroadcast(i); } catch (Throwable ignored) {}
    }

    /** 与当前分辨率一致且刷新率最接近 want 的 Display.Mode ID（部分 Android 12+ LTPO 机型更认 modeId） */
    private static int modeIdFor(Context c, int want) {
        try {
            DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return 0;
            Display.Mode cur = d.getMode();
            int cw = cur == null ? 0 : cur.getPhysicalWidth();
            int ch = cur == null ? 0 : cur.getPhysicalHeight();
            int bestId = 0, bestDiff = Integer.MAX_VALUE, bestRate = 0;
            for (Display.Mode m : d.getSupportedModes()) {
                if (cw > 0 && (m.getPhysicalWidth() != cw || m.getPhysicalHeight() != ch)) continue;
                int r = Math.round(m.getRefreshRate());
                int diff = Math.abs(r - want);
                if (diff < bestDiff || (diff == bestDiff && r > bestRate)) {
                    bestDiff = diff;
                    bestRate = r;
                    bestId = m.getModeId();
                }
            }
            return bestId;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 实际要的刷新率：系统里设的刷新率，按屏幕支持的模式取最接近的 */
    static int target(Context c) {
        return nearest(c, systemRate(c));
    }

    /** 系统设置里的刷新率（小米写 user_refresh_rate；没有就看 peak_refresh_rate；再没有用屏幕最高档） */
    static int systemRate(Context c) {
        int v = readRate(c, "user_refresh_rate");
        if (v <= 0) v = readRate(c, "peak_refresh_rate");
        if (v > 0) return v;
        int[] m = modes(c);
        return m.length > 0 ? m[m.length - 1] : 60;
    }

    private static int readRate(Context c, String key) {
        try {
            String s = Settings.System.getString(c.getContentResolver(), key);
            if (s == null || s.isEmpty()) return 0;
            float f = Float.parseFloat(s);
            if (!Float.isFinite(f)) return 0;
            int v = Math.round(f);
            // 部分 ROM 在智能/自适应刷新率下写入枚举值（0/1/2），不是有效 Hz，过滤后回落到屏幕最高支持刷新率
            return (v >= 30 && v <= 480) ? v : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 屏幕支持的刷新率，升序去重 */
    static int[] modes(Context c) {
        TreeSet<Integer> set = new TreeSet<>();
        try {
            DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                for (Display.Mode m : d.getSupportedModes()) {
                    int r = Math.round(m.getRefreshRate());
                    if (r > 0) set.add(r);
                }
            }
        } catch (Throwable ignored) {}
        int[] out = new int[set.size()];
        int n = 0;
        for (int r : set) out[n++] = r;
        return out;
    }

    static int nearest(Context c, int want) {
        int[] m = modes(c);
        if (m.length == 0) return want > 0 ? want : 60;
        int best = m[0];
        for (int r : m) if (Math.abs(r - want) <= Math.abs(best - want)) best = r;   // 升序遍历，等距时取高档（刷新率宁高勿低）
        return best;
    }
}
