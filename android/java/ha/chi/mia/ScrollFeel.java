package ha.chi.mia;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * 原生竖向滚动轻快手感适配（仅作用于主界面 WebView）。
 *
 * Android 系统 WebView 内部使用 Chromium 的 MobileScroller（沿用早期 AOSP OverScroller 曲线，
 * 摩擦系数 0.015、滑行距离按 v^1.736 衰减），在轻度/中度拇指轻拨（400–1350 dp/s）下惯性明显短于
 * 现代安卓原生阻尼，用户往往需要拉长手指滑动距离才能翻过一屏。
 *
 * 这里在 WebView.dispatchTouchEvent 入口对已锁定为单指竖向滚动的手势做速度自适应平滑增益：
 *   · 慢速精读 / 拖选字 / 细调（≤ 100 dp/s）：严格 1.00×，像素级 1:1 跟手；
 *   · 日常轻拨与中速翻页（480–1350 dp/s）：平滑升至 1.50×，Chromium 原生惯性距离约提升至 2×，
 *     手指只需更短、更轻的一划即可顺滑翻过半屏到一屏；
 *   · 高速甩屏（> 1350 dp/s）：平滑回落至 1.00×，抵消 v^1.736 高速放大并给 WebView 瓦片预光栅化留足余量；
 *   · 全部滚动与惯性仍在 Chromium 120Hz 合成器线程执行，原生越界弹性与滑行轻点即停零损失；
 *   · 点击、长按、横滑抽屉/代码块、双指缩放、非手指输入、以及网页端正在拖滚动条/排序/选字时完全透传。
 */
final class ScrollFeel {
    static final float V_LOW = 100f;
    static final float V_PEAK_START = 480f;
    static final float V_PEAK_END = 1350f;
    static final float V_HIGH = 3200f;
    static final float PEAK_GAIN = 1.50f;
    static final float HIGH_GAIN = 1.00f;
    static final float VERTICAL_RATIO = 1.15f;
    static final long LONG_PRESS_MS = 320L;
    static final float EMA_TAU_MS = 24f;
    static final float MAX_SPEED_DP_S = 12000f;

    /** 纯数学与状态机核心，不依赖 android.view.MotionEvent，便于 JVM 单元测试直接覆盖 */
    static final class Core {
        static final int IDLE = 0;
        static final int MAYBE = 1;
        static final int ACTIVE = 2;
        static final int BYPASS = 3;

        private final float density;
        private final float lockSlop;

        private int state = IDLE;
        private boolean frozen;
        private float downX, downY;
        private long downTime;
        private float lastRawY, virtualY;
        private long lastTime;
        private float smoothSpeed;
        private int lastStepSign;

        Core(float density, float touchSlop) {
            this.density = density > 0f ? density : 1f;
            this.lockSlop = Math.max(touchSlop, 8f * this.density);
        }

        int state() { return state; }
        boolean isIdle() { return state == IDLE; }
        boolean isActive() { return state == ACTIVE; }
        boolean isBypass() { return state == BYPASS; }
        boolean isFrozen() { return frozen; }
        float offsetY() { return state == ACTIVE ? (virtualY - lastRawY) : 0f; }

        void reset() {
            state = IDLE;
            frozen = false;
            smoothSpeed = 0f;
            lastStepSign = 0;
        }

        void bypass() {
            state = BYPASS;
            frozen = false;
        }

        /** 多指介入或网页端请求暂挂增益：保持当前偏移连续不跳变，后续按 1:1 推进 */
        void freeze() {
            if (state == ACTIVE) frozen = true;
            else if (state == MAYBE) state = BYPASS;
        }

        void down(float x, float y, long timeMs) {
            state = MAYBE;
            frozen = false;
            downX = x;
            downY = y;
            downTime = timeMs;
            lastRawY = y;
            virtualY = y;
            lastTime = timeMs;
            smoothSpeed = 0f;
            lastStepSign = 0;
        }

        float move(float sx, float sy, long st) {
            if (state == IDLE || state == BYPASS) return sy;
            if (state == MAYBE) {
                float dx = Math.abs(sx - downX);
                float dy = Math.abs(sy - downY);
                if (dx < lockSlop && dy < lockSlop) {
                    if (st - downTime > LONG_PRESS_MS) state = BYPASS;
                    lastRawY = sy;
                    virtualY = sy;
                    if (st > lastTime) lastTime = st;
                    return sy;
                }
                if (dy >= lockSlop && dy >= dx * VERTICAL_RATIO) {
                    state = ACTIVE;
                    float initDt = Math.max(8f, (float) (st - downTime));
                    smoothSpeed = clampSpeed((dy / density) * (1000f / initDt));
                    lastStepSign = sy > downY ? 1 : (sy < downY ? -1 : 0);
                    float stepDy = sy - lastRawY;
                    float g = frozen ? 1f : gainForSpeed(smoothSpeed);
                    virtualY = lastRawY + stepDy * g;
                    lastRawY = sy;
                    if (st > lastTime) lastTime = st;
                    return virtualY;
                }
                state = BYPASS;
                lastRawY = sy;
                virtualY = sy;
                if (st > lastTime) lastTime = st;
                return sy;
            }
            // state == ACTIVE
            float stepDy = sy - lastRawY;
            if (frozen) {
                virtualY += stepDy;
                lastRawY = sy;
                if (st > lastTime) lastTime = st;
                return virtualY;
            }
            long dt = st - lastTime;
            if (dt > 0L) {
                float instSpeed = clampSpeed((Math.abs(stepDy) / density) * (1000f / dt));
                if (Math.abs(stepDy) > 0.5f) {
                    int sign = stepDy > 0f ? 1 : -1;
                    if (lastStepSign != 0 && sign != lastStepSign) {
                        smoothSpeed = Math.min(smoothSpeed * 0.35f, instSpeed);
                    }
                    lastStepSign = sign;
                }
                float alpha = Math.min(1f, dt / EMA_TAU_MS);
                smoothSpeed += (instSpeed - smoothSpeed) * alpha;
            }
            float g = gainForSpeed(smoothSpeed);
            virtualY += stepDy * g;
            lastRawY = sy;
            if (st > lastTime) lastTime = st;
            return virtualY;
        }
    }

    static float clampSpeed(float v) {
        if (!Float.isFinite(v) || v <= 0f) return 0f;
        return Math.min(MAX_SPEED_DP_S, v);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    /** C1 连续的速度自适应竖向增益（单位：dp/s → 倍率） */
    static float gainForSpeed(float speedDpPerSec) {
        float v = clampSpeed(speedDpPerSec);
        if (v <= V_LOW) return 1f;
        if (v < V_PEAK_START) return 1f + (PEAK_GAIN - 1f) * smoothstep(V_LOW, V_PEAK_START, v);
        if (v <= V_PEAK_END) return PEAK_GAIN;
        if (v < V_HIGH) return PEAK_GAIN - (PEAK_GAIN - HIGH_GAIN) * smoothstep(V_PEAK_END, V_HIGH, v);
        return HIGH_GAIN;
    }

    private final Core core;
    private volatile boolean hold;
    private int trackedId = MotionEvent.INVALID_POINTER_ID;
    private boolean lastGestureActive;

    private float[] mappedYs = new float[16];
    private MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
    private MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];

    ScrollFeel(Context c) {
        float density = c.getResources().getDisplayMetrics().density;
        float slop = ViewConfiguration.get(c).getScaledTouchSlop();
        this.core = new Core(density, slop);
        props[0] = new MotionEvent.PointerProperties();
        coords[0] = new MotionEvent.PointerCoords();
    }

    /** 网页端正在选字或拖动垂直控件（滚动条/排序把手）时置 true，结束后复位 */
    void setHold(boolean on) { hold = on; }

    /** 最近一次 ACTION_UP 是否属于活跃竖向滚动手势（供 MainActivity 延后非关键 JS 探测） */
    boolean wasActive() { return lastGestureActive; }

    /**
     * 处理单个触摸事件：无需改写时原样返回 e（零分配）；
     * 返回新构造的 MotionEvent 时由调用方在分发后 recycle()。
     */
    MotionEvent onTouch(MotionEvent e) {
        if (e == null) return null;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            lastGestureActive = false;
            core.reset();
            if (hold || e.getPointerCount() != 1 || e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) {
                trackedId = MotionEvent.INVALID_POINTER_ID;
                core.bypass();
                return e;
            }
            trackedId = e.getPointerId(0);
            core.down(e.getX(0), e.getY(0), e.getEventTime());
            return e;
        }
        if (act == MotionEvent.ACTION_POINTER_DOWN) {
            if (core.isActive()) {
                core.freeze();
                int idx = e.findPointerIndex(trackedId);
                if (idx >= 0) {
                    float off = core.offsetY();
                    if (off != 0f) return buildSingle(e, idx, e.getY(idx) + off);
                }
                return e;
            }
            core.bypass();
            return e;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            if (core.isIdle() || core.isBypass()) return e;
            int idx = e.findPointerIndex(trackedId);
            if (idx < 0) { core.bypass(); return e; }
            if (hold) {
                if (core.isActive()) core.freeze();
                else { core.bypass(); return e; }
            }
            int h = e.getHistorySize();
            int n = h + 1;
            if (mappedYs.length < n) mappedYs = new float[Math.max(n, mappedYs.length * 2)];
            boolean changed = false;
            for (int i = 0; i < h; i++) {
                float sx = e.getHistoricalX(idx, i);
                float sy = e.getHistoricalY(idx, i);
                float my = core.move(sx, sy, e.getHistoricalEventTime(i));
                mappedYs[i] = my;
                if (my != sy) changed = true;
            }
            float curX = e.getX(idx), curY = e.getY(idx);
            float curMy = core.move(curX, curY, e.getEventTime());
            mappedYs[h] = curMy;
            if (curMy != curY) changed = true;
            if (!changed) return e;
            return buildBatch(e, idx, mappedYs, h);
        }
        if (act == MotionEvent.ACTION_POINTER_UP) {
            if (!core.isActive()) return e;
            int idx = e.findPointerIndex(trackedId);
            MotionEvent out = e;
            if (idx >= 0) {
                float sy = e.getY(idx);
                float my = core.move(e.getX(idx), sy, e.getEventTime());
                if (my != sy) out = buildSingle(e, idx, my);
            }
            if (e.getPointerId(e.getActionIndex()) == trackedId) {
                trackedId = MotionEvent.INVALID_POINTER_ID;
                core.bypass();
            }
            return out;
        }
        if (act == MotionEvent.ACTION_UP) {
            boolean active = core.isActive();
            lastGestureActive = active;
            if (!active) { core.reset(); return e; }
            int idx = e.findPointerIndex(trackedId);
            MotionEvent out = e;
            if (idx >= 0) {
                float sy = e.getY(idx);
                float my = core.move(e.getX(idx), sy, e.getEventTime());
                if (my != sy) out = buildSingle(e, idx, my);
            }
            trackedId = MotionEvent.INVALID_POINTER_ID;
            core.reset();
            return out;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            lastGestureActive = false;
            boolean active = core.isActive();
            if (!active) { core.reset(); return e; }
            int idx = e.findPointerIndex(trackedId);
            MotionEvent out = e;
            if (idx >= 0) {
                float off = core.offsetY();
                if (off != 0f) out = buildSingle(e, idx, e.getY(idx) + off);
            }
            trackedId = MotionEvent.INVALID_POINTER_ID;
            core.reset();
            return out;
        }
        return e;
    }

    private void ensureBuffers(int pc) {
        if (props.length >= pc) return;
        props = new MotionEvent.PointerProperties[pc];
        coords = new MotionEvent.PointerCoords[pc];
        for (int i = 0; i < pc; i++) {
            props[i] = new MotionEvent.PointerProperties();
            coords[i] = new MotionEvent.PointerCoords();
        }
    }

    private MotionEvent buildSingle(MotionEvent src, int trackedIdx, float mappedY) {
        mappedYs[0] = mappedY;
        return buildBatch(src, trackedIdx, mappedYs, 0);
    }

    private MotionEvent buildBatch(MotionEvent src, int trackedIdx, float[] ys, int histCount) {
        int pc = src.getPointerCount();
        ensureBuffers(pc);
        for (int p = 0; p < pc; p++) src.getPointerProperties(p, props[p]);
        float rawOffX = src.getRawX() - src.getX(0);
        float rawOffY = src.getRawY() - src.getY(0);

        MotionEvent out = null;
        for (int i = 0; i <= histCount; i++) {
            boolean cur = (i == histCount);
            long t = cur ? src.getEventTime() : src.getHistoricalEventTime(i);
            for (int p = 0; p < pc; p++) {
                if (cur) src.getPointerCoords(p, coords[p]);
                else src.getHistoricalPointerCoords(p, i, coords[p]);
                coords[p].x += rawOffX;
                coords[p].y = (p == trackedIdx ? ys[i] : coords[p].y) + rawOffY;
            }
            if (out == null) {
                out = MotionEvent.obtain(
                    src.getDownTime(), t, src.getAction(), pc, props, coords,
                    src.getMetaState(), src.getButtonState(),
                    src.getXPrecision(), src.getYPrecision(),
                    src.getDeviceId(), src.getEdgeFlags(),
                    src.getSource(), src.getFlags()
                );
            } else {
                out.addBatch(t, coords, src.getMetaState());
            }
        }
        if (out != null && (rawOffX != 0f || rawOffY != 0f)) {
            out.offsetLocation(-rawOffX, -rawOffY);
        }
        return out != null ? out : src;
    }
}
