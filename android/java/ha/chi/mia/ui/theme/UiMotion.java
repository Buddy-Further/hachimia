package ha.chi.mia.ui.theme;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * 原生轻量动效辅助（对齐 Web 01-core.js MO + style.css 动效体系）：
 * - 全量遵循系统 ValueAnimator.areAnimatorsEnabled()（关闭动效时自动零延迟落终态）；
 * - 纯 ViewPropertyAnimator / 轻量属性动画，不触碰 WindowManager 窗口动画，0 内存泄漏。
 */
public final class UiMotion {
    private static final int TAG_PULSE = 0x7F0A1901;
    private static final int TAG_DRAWER_GEN = 0x7F0A1902;
    private static final int TAG_FADE_GEN = 0x7F0A1903;
    private static final Interpolator EASE_OUT_SNAP = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final Interpolator EASE_OUT_SHEET = new PathInterpolator(0.2f, 0.8f, 0.2f, 1f);
    private static final Interpolator EASE_OUT_TB = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
    private static final Interpolator EASE_IN_OUT = new DecelerateInterpolator();
    private static final Interpolator EASE_IN_EXIT = new AccelerateInterpolator();

    private UiMotion() {}

    public static boolean enabled() {
        try {
            return ValueAnimator.areAnimatorsEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 锚定浮卡进场（对齐 Web mo-pop：从锚点轻缩放到位 + 淡入，首帧预绘制前落位零闪屏）。 */
    public static void popIn(View panel, float pivotXFrac, float pivotYFrac) {
        if (panel == null) return;
        panel.animate().cancel();
        if (!enabled()) { panel.setAlpha(1f); panel.setScaleX(1f); panel.setScaleY(1f); return; }
        panel.setAlpha(0f); panel.setScaleX(0.94f); panel.setScaleY(0.94f);
        Runnable startAnim = () -> {
            if (panel.getWidth() > 0) panel.setPivotX(panel.getWidth() * pivotXFrac);
            if (panel.getHeight() > 0) panel.setPivotY(panel.getHeight() * pivotYFrac);
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(175L).setInterpolator(EASE_OUT_SNAP).start();
        };
        if (panel.getWidth() > 0 && panel.getHeight() > 0) {
            startAnim.run();
        } else {
            panel.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    ViewTreeObserver cur = panel.getViewTreeObserver();
                    if (cur.isAlive()) cur.removeOnPreDrawListener(this);
                    startAnim.run();
                    return true;
                }
            });
        }
    }

    /** 底部 Sheet 进场（对齐 Web mo-sheet：轻量上浮 + 淡入）。 */
    public static void sheetSlideIn(View panel, float density) {
        if (panel == null) return;
        panel.animate().cancel();
        if (!enabled()) {
            panel.setAlpha(1f);
            panel.setTranslationY(0f);
            return;
        }
        panel.setAlpha(0.5f);
        panel.setTranslationY(42f * Math.max(1f, density));
        panel.animate()
            .alpha(1f).translationY(0f)
            .setDuration(210L)
            .setInterpolator(EASE_OUT_SNAP)
            .start();
    }

    /** 宽屏弹窗进场（对齐 Web mo-sheet-in：0.97→1 轻量放大淡入，不上下漂移）。 */
    public static void dialogFadeScaleIn(View panel) {
        if (panel == null) return;
        panel.animate().cancel();
        if (!enabled()) {
            panel.setAlpha(1f);
            panel.setScaleX(1f);
            panel.setScaleY(1f);
            return;
        }
        panel.setAlpha(0f);
        panel.setScaleX(0.97f);
        panel.setScaleY(0.97f);
        panel.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(185L)
            .setInterpolator(EASE_OUT_SHEET)
            .start();
    }

    private static int nextGen(View v, int tag) {
        int next = (v.getTag(tag) instanceof Integer g ? g : 0) + 1;
        v.setTag(tag, next);
        return next;
    }

    /** 浮层抽屉滑入（对齐 Web mo-drawer + mo-fade-in）。 */
    public static void drawerSlideIn(View panel, View scrim, boolean rtl) {
        if (panel == null) return;
        nextGen(panel, TAG_DRAWER_GEN);
        panel.animate().setListener(null).cancel();
        if (scrim != null) scrim.animate().setListener(null).cancel();
        if (!enabled()) { panel.setTranslationX(0f); if (scrim != null) scrim.setAlpha(1f); return; }
        if (scrim != null) {
            scrim.setAlpha(0f);
            scrim.animate().alpha(1f).setDuration(180L).setInterpolator(EASE_IN_OUT).start();
        }
        float w = panel.getWidth() > 0 ? panel.getWidth() : panel.getResources().getDisplayMetrics().density * 300f;
        panel.setTranslationX(rtl ? w : -w);
        panel.animate().translationX(0f).setDuration(220L).setInterpolator(EASE_OUT_SNAP).start();
    }

    /** 浮层抽屉滑出（对齐 Web mo-slide-out）。 */
    public static void drawerSlideOut(View panel, View scrim, boolean rtl, Runnable onEnd) {
        if (panel == null) { if (onEnd != null) onEnd.run(); return; }
        final int gen = nextGen(panel, TAG_DRAWER_GEN);
        panel.animate().setListener(null).cancel();
        if (scrim != null) scrim.animate().setListener(null).cancel();
        if (!enabled()) { panel.setTranslationX(0f); if (scrim != null) scrim.setAlpha(1f); if (onEnd != null) onEnd.run(); return; }
        if (scrim != null) scrim.animate().alpha(0f).setDuration(160L).setInterpolator(EASE_IN_EXIT).start();
        float w = panel.getWidth() > 0 ? panel.getWidth() : panel.getResources().getDisplayMetrics().density * 300f;
        panel.animate().translationX(rtl ? w : -w).setDuration(170L).setInterpolator(EASE_IN_EXIT)
            .setListener(new AnimatorListenerAdapter() {
                private boolean cancelled;
                @Override public void onAnimationCancel(Animator animation) { cancelled = true; }
                @Override public void onAnimationEnd(Animator animation) {
                    if (cancelled || !Integer.valueOf(gen).equals(panel.getTag(TAG_DRAWER_GEN))) return;
                    panel.animate().setListener(null);
                    panel.setTranslationX(0f);
                    if (scrim != null) scrim.setAlpha(1f);
                    if (onEnd != null) onEnd.run();
                }
            }).start();
    }

    /** 旋转箭头（对齐 Web 0.15s / 0.18s transform 过渡）。 */
    public static void rotateTo(View v, float targetDeg, long durationMs) {
        if (v == null) return;
        v.animate().cancel();
        if (!enabled() || durationMs <= 0L) { v.setRotation(targetDeg); return; }
        v.animate().rotation(targetDeg).setDuration(durationMs).setInterpolator(EASE_OUT_TB).start();
    }

    /** 回底钮等轻量浮钮显隐过渡（对齐 Web 淡入微缩放）。 */
    public static void fadeScaleVisible(View v, boolean show) {
        if (v == null) return;
        final int gen = nextGen(v, TAG_FADE_GEN);
        v.animate().setListener(null).cancel();
        if (!enabled()) {
            v.setAlpha(1f); v.setScaleX(1f); v.setScaleY(1f);
            v.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        if (show) {
            if (v.getVisibility() == View.VISIBLE && v.getAlpha() >= 0.99f) return;
            v.setVisibility(View.VISIBLE); v.setAlpha(0f); v.setScaleX(0.86f); v.setScaleY(0.86f);
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).setInterpolator(EASE_OUT_SNAP).setListener(null).start();
        } else {
            if (v.getVisibility() != View.VISIBLE) return;
            v.animate().alpha(0f).scaleX(0.86f).scaleY(0.86f).setDuration(130L).setInterpolator(EASE_IN_EXIT)
                .setListener(new AnimatorListenerAdapter() {
                    private boolean cancelled;
                    @Override public void onAnimationCancel(Animator animation) { cancelled = true; }
                    @Override public void onAnimationEnd(Animator animation) {
                        if (cancelled || !Integer.valueOf(gen).equals(v.getTag(TAG_FADE_GEN))) return;
                        v.animate().setListener(null);
                        v.setVisibility(View.GONE); v.setAlpha(1f); v.setScaleX(1f); v.setScaleY(1f);
                    }
                }).start();
        }
    }

    /** 书签 / 复制反馈轻弹（对齐 Web mo-tick）。 */
    public static void bounceTick(View v) {
        if (v == null || !enabled()) return;
        v.animate().cancel();
        v.setScaleX(0.84f);
        v.setScaleY(0.84f);
        v.animate().scaleX(1.12f).scaleY(1.12f).setDuration(90L).setInterpolator(EASE_OUT_SNAP)
            .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(110L).setInterpolator(EASE_OUT_SHEET).start())
            .start();
    }

    /** 顶栏展开工具条错开滑入（对齐 Web #tb-tools 38ms 错峰入场）。 */
    public static void staggerRevealRow(View[] items, float slidePx, boolean rtl) {
        if (items == null) return;
        boolean anim = enabled();
        int n = items.length;
        for (int i = 0; i < n; i++) {
            View v = items[i];
            if (v == null) continue;
            v.animate().cancel();
            if (!anim) {
                v.setAlpha(1f);
                v.setTranslationX(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
                continue;
            }
            // 离「⋯」最近的按钮（末尾）最先出现，精确对齐 Web 19-boot.js 倒序 --i 节奏
            long delay = (long) (n - 1 - i) * 32L;
            v.setAlpha(0f);
            v.setTranslationX(rtl ? -slidePx : slidePx);
            v.setScaleX(0.9f);
            v.setScaleY(0.9f);
            v.animate()
                .alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(delay)
                .setDuration(240L)
                .setInterpolator(EASE_OUT_TB)
                .start();
        }
    }

    private static final long PULSE_PERIOD_MS = 1400L;
    private static final long PULSE_FRAME_MS = 48L;
    private static final long PULSE_HIDDEN_POLL_MS = 500L;

    /** 呼吸圆点（对齐 Web sr-pulse：1.4s 1.0 ↔ 0.3；隐藏/离屏 0 帧零空转，可见时 ~20fps 节流）。 */
    public static void setPulseRunning(View v, boolean running) {
        if (v == null) return;
        Object existing = v.getTag(TAG_PULSE);
        if (!running || !enabled()) {
            if (existing instanceof PulseRunner pr) pr.stop();
            v.setTag(TAG_PULSE, null);
            if (v.getAlpha() != 1f) v.setAlpha(1f);
            return;
        }
        if (existing instanceof PulseRunner pr && pr.active) return;
        if (existing instanceof PulseRunner pr) pr.stop();
        PulseRunner runner = new PulseRunner(v);
        v.setTag(TAG_PULSE, runner);
        runner.start();
    }

    private static final class PulseRunner implements Runnable, View.OnAttachStateChangeListener {
        private final View view;
        private final long startMs = SystemClock.uptimeMillis();
        boolean active;
        PulseRunner(View view) { this.view = view; }
        void start() {
            active = true;
            view.addOnAttachStateChangeListener(this);
            if (view.isAttachedToWindow()) schedule(0L);
        }
        void stop() {
            active = false;
            view.removeCallbacks(this);
            view.removeOnAttachStateChangeListener(this);
        }
        private void schedule(long delayMs) {
            if (!active) return;
            view.removeCallbacks(this);
            view.postDelayed(this, delayMs);
        }
        @Override public void run() {
            if (!active || view.getTag(TAG_PULSE) != this) { stop(); return; }
            if (!view.isAttachedToWindow()) return;
            if (!view.isShown() || view.getWindowVisibility() != View.VISIBLE) { schedule(PULSE_HIDDEN_POLL_MS); return; }
            long elapsed = Math.max(0L, SystemClock.uptimeMillis() - startMs);
            float wave = (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * (elapsed / (double) PULSE_PERIOD_MS)));
            float nextAlpha = 0.3f + 0.7f * wave;
            if (Math.abs(view.getAlpha() - nextAlpha) > 0.01f) view.setAlpha(nextAlpha);
            schedule(PULSE_FRAME_MS);
        }
        @Override public void onViewAttachedToWindow(View v) { if (active && v.getTag(TAG_PULSE) == this) schedule(0L); }
        @Override public void onViewDetachedFromWindow(View v) {
            stop();
            v.setAlpha(1f);
            if (v.getTag(TAG_PULSE) == this) v.setTag(TAG_PULSE, null);
        }
    }
}
