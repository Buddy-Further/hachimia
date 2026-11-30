package ha.chi.mia;

/**
 * ScrollFeel 纯逻辑与状态机回归测试（不依赖安卓运行时）。
 * 覆盖：速度-增益曲线、慢速 1:1 跟手、中速轻拨增益、高速回落防飞屏、
 * 点击/长按/横滑/多指/暂挂透传、单手斜滑锁定、中途反向平滑、零时间步防 NaN。
 */
public class ScrollFeelTest {
    private static int passed = 0;

    private static void ok(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void approx(float actual, float expect, float eps, String msg) {
        if (!Float.isFinite(actual) || Math.abs(actual - expect) > eps) {
            throw new AssertionError("FAIL: " + msg + " (got " + actual + ", want " + expect + " ±" + eps + ")");
        }
        passed++;
    }

    public static void main(String[] args) {
        // 1. 速度-增益曲线：慢速严格 1.00×，中速平滑升至 PEAK_GAIN，高速平滑回落至 HIGH_GAIN
        approx(ScrollFeel.gainForSpeed(0f), 1.0f, 1e-5f, "0 dp/s 保持 1.00x");
        approx(ScrollFeel.gainForSpeed(-50f), 1.0f, 1e-5f, "负值钳制回 1.00x");
        approx(ScrollFeel.gainForSpeed(Float.NaN), 1.0f, 1e-5f, "NaN 钳制回 1.00x");
        approx(ScrollFeel.gainForSpeed(ScrollFeel.V_LOW), 1.0f, 1e-5f, "慢速上限保持 1.00x");
        float gMidRise = ScrollFeel.gainForSpeed(0.5f * (ScrollFeel.V_LOW + ScrollFeel.V_PEAK_START));
        approx(gMidRise, 1.0f + 0.5f * (ScrollFeel.PEAK_GAIN - 1.0f), 1e-4f, "上升段中点应落在 smoothstep 中值");
        approx(ScrollFeel.gainForSpeed(ScrollFeel.V_PEAK_START), ScrollFeel.PEAK_GAIN, 1e-5f, "轻拨起峰达到 PEAK_GAIN");
        approx(ScrollFeel.gainForSpeed(900f), ScrollFeel.PEAK_GAIN, 1e-5f, "日常轻拨平台保持 PEAK_GAIN");
        approx(ScrollFeel.gainForSpeed(ScrollFeel.V_PEAK_END), ScrollFeel.PEAK_GAIN, 1e-5f, "平台末段保持 PEAK_GAIN");
        float gMidFall = ScrollFeel.gainForSpeed(0.5f * (ScrollFeel.V_PEAK_END + ScrollFeel.V_HIGH));
        approx(gMidFall, 0.5f * (ScrollFeel.PEAK_GAIN + ScrollFeel.HIGH_GAIN), 1e-4f, "高速回落中点平滑过渡");
        approx(ScrollFeel.gainForSpeed(ScrollFeel.V_HIGH), ScrollFeel.HIGH_GAIN, 1e-5f, "高速回落至 HIGH_GAIN");
        approx(ScrollFeel.gainForSpeed(20000f), ScrollFeel.HIGH_GAIN, 1e-5f, "超高速不越界");
        // 单调性检查：上升段单调增，高速段单调降
        float prev = 1.0f;
        for (float v = ScrollFeel.V_LOW; v <= ScrollFeel.V_PEAK_START; v += 20f) {
            float g = ScrollFeel.gainForSpeed(v);
            ok(g >= prev - 1e-6f, "上升段单调不减 v=" + v);
            prev = g;
        }
        prev = ScrollFeel.PEAK_GAIN;
        for (float v = ScrollFeel.V_PEAK_END; v <= ScrollFeel.V_HIGH; v += 50f) {
            float g = ScrollFeel.gainForSpeed(v);
            ok(g <= prev + 1e-6f, "回落段单调不增 v=" + v);
            prev = g;
        }
        // 输出有效速度 v * g(v) 全程严格递增，绝不出现越用力甩反而变慢的倒挂
        float prevOut = -1f;
        for (float v = 0f; v <= 4000f; v += 10f) {
            float out = v * ScrollFeel.gainForSpeed(v);
            ok(out > prevOut, "有效速度严格单调递增 v=" + v);
            prevOut = out;
        }

        // 2. 点击 / 微抖动（未过 touchSlop）：完全原样透传
        float density = 3.0f, slop = 24f;
        ScrollFeel.Core core = new ScrollFeel.Core(density, slop);
        core.down(500f, 1000f, 100L);
        approx(core.move(502f, 990f, 110L), 990f, 1e-5f, "未过 slop 原样透传");
        ok(core.state() == ScrollFeel.Core.MAYBE, "未过 slop 保持 MAYBE");

        // 3. 长按（静止超 320ms 后再拖动）：直接进 BYPASS，完全 1:1 不干扰选字/菜单
        core.down(500f, 1000f, 100L);
        approx(core.move(501f, 996f, 450L), 996f, 1e-5f, "长按停留不改写");
        ok(core.isBypass(), "超过 LONG_PRESS_MS 转 BYPASS");
        approx(core.move(501f, 800f, 520L), 800f, 1e-5f, "BYPASS 后大位移仍 1:1 透传");

        // 4. 横向滑动（拉侧栏 / 滚代码块）：转 BYPASS，完全透传
        core.down(200f, 1000f, 100L);
        approx(core.move(230f, 992f, 116L), 992f, 1e-5f, "横滑不改写 Y");
        ok(core.isBypass(), "横滑主导转 BYPASS");
        approx(core.move(320f, 960f, 140L), 960f, 1e-5f, "横滑后续保持透传");

        // 5. 慢速竖向精读拖动（~80 dp/s ≤ V_LOW）：锁定 ACTIVE 但严格 1:1 跟手
        core.down(500f, 1000f, 0L);
        float slowY = 1000f;
        for (int i = 1; i <= 10; i++) {
            // 每 50ms 移 12px = 4dp → 80 dp/s
            slowY -= 12f;
            float mapped = core.move(500f, slowY, i * 50L);
            approx(mapped, slowY, 1e-4f, "慢速精读第 " + i + " 步严格 1:1");
        }
        ok(core.isActive(), "慢速竖滑锁定 ACTIVE");

        // 6. 日常轻快竖向轻拨（~900 dp/s，约 90dp / 100ms）：平滑放大约 1.45-1.50×，且末段速度稳定放大
        core.down(500f, 1200f, 0L);
        float prevRaw = 1200f, prevMap = 1200f;
        float lastStepRatio = 1f;
        for (int i = 1; i <= 12; i++) {
            // 每 8ms 移 21.6px = 7.2dp → 900 dp/s
            float raw = 1200f - i * 21.6f;
            float mapped = core.move(500f, raw, i * 8L);
            if (i >= 4) {
                lastStepRatio = (mapped - prevMap) / (raw - prevRaw);
            }
            prevRaw = raw;
            prevMap = mapped;
        }
        ok(core.isActive(), "日常轻拨锁定 ACTIVE");
        approx(lastStepRatio, ScrollFeel.PEAK_GAIN, 0.03f, "日常 900 dp/s 轻拨末段速度倍率接近 PEAK_GAIN");
        ok(Math.abs(prevMap - 1200f) > Math.abs(prevRaw - 1200f) * 1.38f, "总竖向行程显著轻快");

        // 7. 单手自然斜滑（拇指弧线 dy/dx = 1.5 > 1.15）：照常锁定 ACTIVE 并提供轻快增益
        core.down(500f, 1200f, 0L);
        float diagMap = core.move(520f, 1170f, 20L); // dx=20, dy=30 >= 24 && 30 >= 23
        ok(core.isActive(), "单手斜滑应锁定 ACTIVE");
        ok(diagMap < 1170f, "单手斜滑应获得竖向增益");

        // 8. 同时间戳重复采样（dt=0）与时间倒流：绝不出 NaN/Infinity 且保持连续
        float beforeZeroDt = core.move(520f, 1140f, 28L);
        float atZeroDt = core.move(520f, 1140f, 28L);
        approx(atZeroDt, beforeZeroDt, 1e-5f, "零位移零时间步不漂移");
        float afterBackTime = core.move(520f, 1120f, 25L);
        ok(Float.isFinite(afterBackTime) && afterBackTime < atZeroDt, "时间戳倒流不抛错、不产生 NaN");

        // 9. 中途反向慢拖：平滑折返、无跳变且速度迅速回落至 1:1
        core.down(500f, 1200f, 0L);
        float upY = 1200f;
        for (int i = 1; i <= 6; i++) upY = core.move(500f, 1200f - i * 24f, i * 8L);
        // 反向每 60ms 慢移 12px（67 dp/s）
        float revStart = upY;
        float rev1 = core.move(500f, 1200f - 6 * 24f + 12f, 48L + 60L);
        float rev2 = core.move(500f, 1200f - 6 * 24f + 24f, 48L + 120L);
        ok(rev1 > revStart, "反向拖动立即正向响应无跳变");
        approx(rev2 - rev1, 12f, 0.2f, "反向慢拖迅速回到 1:1");

        // 10. 多指介入 / freeze：保持已累计偏移连续不跳回，后续按 1:1 推进
        float offBeforeFreeze = core.offsetY();
        core.freeze();
        ok(core.isFrozen(), "freeze 后标记冻结");
        float f1 = core.move(500f, 1080f + 30f, 200L);
        float f2 = core.move(500f, 1080f + 90f, 210L);
        approx(f2 - f1, 60f, 1e-4f, "freeze 后无论多快都严格 1:1");
        approx(core.offsetY(), offBeforeFreeze, 1e-3f, "freeze 后累计偏移恒定无跳变");

        System.out.println("ScrollFeelTest OK (" + passed + " assertions)");
    }
}
