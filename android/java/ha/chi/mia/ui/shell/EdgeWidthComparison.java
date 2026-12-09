package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.View;

import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.CodeEdgeMetricsCache;
import ha.chi.mia.ui.widgets.ParagraphBindHelper;
import ha.chi.mia.ui.widgets.ParagraphGeometryCache;
import ha.chi.mia.ui.widgets.ParagraphTextView;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包第二刀 A（CodeEdgeMetricsCache 非零 letterSpacing 查表）三态校验与交错 A/B 调度器：
 * - 两臂固定 ParagraphGeometryCache = MODE_ON 且冷热起点完全一致，仅切换非零字距缓存单开关；
 * - edge_verify_suite：先在真实 Paint + ParagraphTextView 上做 5 组边界 VERIFY 校验（0↔0.01em、字体/粗体、
 *   字号/relSize、完整密 pill 段落绘制、非有限/异构态绕过），再跑 1 轮完整 60 切 L3 MODE_VERIFY；
 * - edge_l3_*：每臂开跑前清空几何缓存与边宽缓存，同 Seed/同探针交错跑 OFF / ON（warmup + r1..r3）；
 * - edge_cold_alt_*：80ms 节奏 30 切（每轮 10 次、两对共 20 次独立冷首显 ->alt），每次 ->alt 前清空两级缓存。
 */
final class EdgeWidthComparison {
    static final String PRESET = "edge_width_ab";
    static final String LABEL = "L3 边缘字宽缓存 A/B（校验+关/开+冷首显）";
    static final String STAGE_VERIFY = "edge_verify_suite";

    static final List<String> STAGES = List.of(
        STAGE_VERIFY,
        "edge_l3_warmup_off", "edge_l3_warmup_on",
        "edge_l3_r1_off", "edge_l3_r1_on",
        "edge_l3_r2_on", "edge_l3_r2_off",
        "edge_l3_r3_off", "edge_l3_r3_on",
        "edge_cold_alt_r1_off", "edge_cold_alt_r1_on",
        "edge_cold_alt_r2_on", "edge_cold_alt_r2_off"
    );

    private Map<String, Object> syntheticVerifyReport;
    private final Map<String, Object> stageEdgeStats = new LinkedHashMap<>();

    static boolean isEdgeStage(String stageId) { return stageId != null && STAGES.contains(stageId); }
    static boolean isEdgeColdAltStage(String stageId) { return stageId != null && stageId.startsWith("edge_cold_alt_"); }

    static int edgeModeForStage(String stageId) {
        if (STAGE_VERIFY.equals(stageId)) return CodeEdgeMetricsCache.LETTER_SP_MODE_VERIFY;
        if (stageId != null && stageId.endsWith("_off")) return CodeEdgeMetricsCache.LETTER_SP_MODE_OFF;
        return CodeEdgeMetricsCache.LETTER_SP_MODE_ON;
    }

    static int totalSwapsForStage(String stageId) {
        return isEdgeColdAltStage(stageId) ? 30 : 60;
    }

    static long swapCadenceMsForStage(String stageId) {
        return isEdgeColdAltStage(stageId) ? 80L : 36L;
    }

    void prepareArm(String stageId) {
        ParagraphTextView.clearCache();
        ParagraphGeometryCache.resetStats();
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        CodeEdgeMetricsCache.clearCurrentThreadCache();
        CodeEdgeMetricsCache.resetStats();
        CodeEdgeMetricsCache.setStatsEnabled(true);
        CodeEdgeMetricsCache.setLetterSpacingMode(edgeModeForStage(stageId));
    }

    /** 专用于 edge_cold_alt_*：每次 ->alt 切换提交前同步清空几何缓存与边宽缓存，构造独立冷首显样本。 */
    void prepareColdAltSwap() {
        ParagraphTextView.clearCache();
        CodeEdgeMetricsCache.clearCurrentThreadCache();
    }

    void recordStageSnapshot(String stageId) {
        Map<String, Object> row = snapshotToMap(CodeEdgeMetricsCache.statsSnapshot());
        ParagraphGeometryCache.StatsSnapshot gs = ParagraphGeometryCache.statsSnapshot();
        row.put("geoMode", ParagraphGeometryCache.modeName(gs.mode()));
        row.put("geoHits", gs.hits());
        row.put("geoMisses", gs.misses());
        row.put("geoEntries", gs.entries());
        stageEdgeStats.put(stageId, row);
    }

    void restoreDefaultMode() {
        CodeEdgeMetricsCache.setStatsEnabled(false);
        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_ON);
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
    }

    boolean hasData() {
        return syntheticVerifyReport != null || !stageEdgeStats.isEmpty();
    }

    Map<String, Object> exportReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (syntheticVerifyReport != null) out.put("syntheticVerify", syntheticVerifyReport);
        out.put("stageEdgeStats", new LinkedHashMap<>(stageEdgeStats));
        return out;
    }

    /** 在真实 Android Paint 与 ParagraphTextView 管线上执行 5 组非零字距边缘测宽影子校验。 */
    void runSyntheticVerifySuite(Activity act, NativeTheme initTheme) {
        List<Map<String, Object>> cases = new ArrayList<>(5);
        boolean allOk = true;
        long totalVerifyHits = 0L;
        long totalMismatches = 0L;
        String firstMismatch = "";

        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        CodeEdgeMetricsCache.setStatsEnabled(true);
        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_VERIFY);
        ThemePrefs origPrefs = null;
        boolean themeMutated = false;
        try {
            Typeface monoTf = initTheme.monoTypeface != null ? initTheme.monoTypeface : Typeface.MONOSPACE;
            float basePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, initTheme.readSp(initTheme.bodySp), act.getResources().getDisplayMetrics());
            float padPx = initTheme.dp(5);
            String sample = "Ta/nMe中_";

            // 1. letterSpacing 0 <-> 0.01em <-> -0.01em <-> 0.05em 切换与反复命中校验
            resetVerifyEdge();
            TextPaint p1 = makeBasePaint(basePx);
            float[] spacings = { 0f, 0.01f, -0.01f, 0.05f, 0f, 0.01f };
            int wZero = 0, wPos = 0;
            for (float ls : spacings) {
                p1.setLetterSpacing(ls);
                for (int pass = 0; pass < 2; pass++) {
                    for (int i = 0; i < sample.length(); i++) {
                        int w = CodeEdgeMetricsCache.measureEdgeWidthForVerify(p1, sample, i, i + 1, monoTf, 0.85f, false, padPx, 0f);
                        if (ls == 0f && i == 0) wZero = w;
                        if (ls == 0.05f && i == 0) wPos = w;
                    }
                }
            }
            CodeEdgeMetricsCache.StatsSnapshot s1 = CodeEdgeMetricsCache.statsSnapshot();
            boolean ok1 = s1.verifyHits() >= sample.length() * spacings.length
                && s1.verifyMismatches() == 0 && s1.sigSwitches() >= spacings.length - 1 && wPos >= wZero;
            cases.add(caseMap("letter_sp_zero_vs_001em", ok1, s1, "w0=" + wZero + " w005=" + wPos));

            // 2. 字体与加粗切换（mono / MONOSPACE / SERIF / SANS_SERIF + bold false/true，在 0.01em 下）
            resetVerifyEdge();
            TextPaint p2 = makeBasePaint(basePx);
            p2.setLetterSpacing(0.01f);
            Typeface[] tfs = { monoTf, Typeface.MONOSPACE, Typeface.SERIF, Typeface.SANS_SERIF };
            boolean[] bolds = { false, true };
            for (Typeface tf : tfs) {
                for (boolean b : bolds) {
                    for (int pass = 0; pass < 2; pass++) {
                        for (int i = 0; i < sample.length(); i++) {
                            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p2, sample, i, i + 1, tf, 0.85f, b, padPx, padPx);
                        }
                    }
                }
            }
            CodeEdgeMetricsCache.StatsSnapshot s2 = CodeEdgeMetricsCache.statsSnapshot();
            boolean ok2 = s2.verifyHits() >= sample.length() * tfs.length * bolds.length
                && s2.verifyMismatches() == 0 && s2.sigSwitches() >= 4;
            cases.add(caseMap("font_and_bold_switch", ok2, s2, "tfs=" + tfs.length + "x2"));

            // 3. 字号与 relSize 切换（覆盖不同有效字号与非整像素 padPx 取整边界，在 0.01em 下）
            resetVerifyEdge();
            TextPaint p3 = makeBasePaint(basePx);
            p3.setLetterSpacing(0.01f);
            float[] sizes = { basePx * 0.8f, basePx, basePx * 1.25f, basePx * 1.5f };
            float[] rels = { 0.85f, 0.90f, 1.0f };
            for (float sz : sizes) {
                p3.setTextSize(sz);
                for (float rel : rels) {
                    for (int pass = 0; pass < 2; pass++) {
                        for (int i = 0; i < 6; i++) {
                            float lp = (i % 2 == 0) ? 12.5f : 0f;
                            float tp = (i % 2 == 0) ? 0f : 12.5f;
                            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p3, sample, i, i + 1, monoTf, rel, false, lp, tp);
                        }
                    }
                }
            }
            CodeEdgeMetricsCache.StatsSnapshot s3 = CodeEdgeMetricsCache.statsSnapshot();
            boolean ok3 = s3.verifyHits() >= 6 * sizes.length * rels.length
                && s3.verifyMismatches() == 0 && s3.sigSwitches() >= sizes.length * rels.length - 1;
            cases.add(caseMap("text_size_and_rel_size_switch", ok3, s3, "combos=" + (sizes.length * rels.length)));

            // 4. 真实密 pill 衬线段落（布局 + 几何重建 + 真实 offscreen Canvas 绘制两遍）
            resetVerifyEdge();
            ParagraphTextView.clearCache();
            NativeTheme serifTheme = initTheme;
            if (!initTheme.useSerif) {
                origPrefs = ThemePrefs.read(act);
                serifTheme = resolveReadFontTheme(act, initTheme, "serif");
                themeMutated = true;
            }
            ParagraphBlock dense = ChaosFixtures.buildDensePillParagraph("ev-dense", "em-v", 0);
            int lhPx = RichTextFormatter.computeLineHeightPx(serifTheme, serifTheme.bodySp, RichTextFormatter.cssLineHeightRatio(true));
            RichTextFormatter.Built built = RichTextFormatter.format(dense.text(), dense.spans(), serifTheme, lhPx, true);
            ParagraphTextView tv = makeConfiguredSerifTv(act, serifTheme);
            RichTextFormatter.bindToView(tv, built, null, null, url -> {});
            int wSpec = View.MeasureSpec.makeMeasureSpec(920, View.MeasureSpec.EXACTLY);
            int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            tv.measure(wSpec, hSpec);
            int th = Math.max(16, tv.getMeasuredHeight());
            tv.layout(0, 0, tv.getMeasuredWidth(), th);
            Bitmap bmp = Bitmap.createBitmap(Math.max(16, tv.getMeasuredWidth()), Math.min(2048, th), Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(bmp);
                tv.draw(canvas);
                tv.draw(canvas);
            } finally {
                bmp.recycle();
            }
            CodeEdgeMetricsCache.StatsSnapshot s4 = CodeEdgeMetricsCache.statsSnapshot();
            boolean ok4 = s4.verifyHits() >= 20 && s4.verifyMismatches() == 0 && s4.blockedByLetterSp() == 0;
            cases.add(caseMap("dense_paragraph_draw_verify", ok4, s4, "ls=" + NativeFontLoader.readLetterSpacing(true)));

            // 5. 异构态与非有限浮点字距安全绕过（scaleX / skewX / NaN / Infinity / 多字符）
            resetVerifyEdge();
            TextPaint p5 = makeBasePaint(basePx);
            p5.setTextScaleX(1.25f);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            p5.setTextScaleX(1f);
            p5.setTextSkewX(-0.25f);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            p5.setTextSkewX(0f);
            p5.setLetterSpacing(Float.NaN);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            p5.setLetterSpacing(Float.POSITIVE_INFINITY);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            p5.setLetterSpacing(0.01f);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 3, monoTf, 0.85f, false, padPx, 0f);
            // 绕过后正常 0.01em 单字仍可命中并 0 错配
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            CodeEdgeMetricsCache.measureEdgeWidthForVerify(p5, sample, 0, 1, monoTf, 0.85f, false, padPx, 0f);
            CodeEdgeMetricsCache.StatsSnapshot s5 = CodeEdgeMetricsCache.statsSnapshot();
            boolean ok5 = s5.ineligibleOther() >= 5 && s5.verifyHits() == 1 && s5.verifyMismatches() == 0;
            cases.add(caseMap("non_finite_and_exotic_bypass", ok5, s5, "inelig=" + s5.ineligibleOther()));

            for (Map<String, Object> c : cases) {
                if (!Boolean.TRUE.equals(c.get("pass"))) allOk = false;
                totalVerifyHits += ((Number) c.get("verifyHits")).longValue();
                totalMismatches += ((Number) c.get("verifyMismatches")).longValue();
                String fm = String.valueOf(c.get("firstMismatch"));
                if (firstMismatch.isEmpty() && !fm.isEmpty()) firstMismatch = c.get("name") + ": " + fm;
            }
        } catch (Throwable t) {
            allOk = false;
            firstMismatch = "exception: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            if (themeMutated && origPrefs != null) {
                try { NativeTheme.resolve(act, origPrefs); } catch (Throwable ignored) { /* 恢复字体槽失败不阻断清理 */ }
            }
            ParagraphTextView.clearCache();
            CodeEdgeMetricsCache.clearCurrentThreadCache();
            CodeEdgeMetricsCache.resetStats();
        }

        Map<String, Object> rep = new LinkedHashMap<>();
        rep.put("allPassed", allOk);
        rep.put("caseCount", cases.size());
        rep.put("totalVerifyHits", totalVerifyHits);
        rep.put("totalVerifyMismatches", totalMismatches);
        rep.put("firstMismatch", firstMismatch);
        rep.put("cases", cases);
        this.syntheticVerifyReport = rep;
    }

    private static void resetVerifyEdge() {
        CodeEdgeMetricsCache.clearCurrentThreadCache();
        CodeEdgeMetricsCache.resetStats();
    }

    private static TextPaint makeBasePaint(float textSizePx) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(textSizePx);
        return p;
    }

    private static NativeTheme resolveReadFontTheme(Activity act, NativeTheme fallback, String readFont) {
        try {
            return NativeTheme.resolve(act, ThemePrefs.read(act).withReadFont(readFont));
        } catch (Throwable ignored) {
            // 无法解析主题时退回当前主题
            return fallback;
        }
    }

    private static ParagraphTextView makeConfiguredSerifTv(Activity act, NativeTheme theme) {
        ParagraphTextView tv = new ParagraphTextView(act);
        tv.setIncludeFontPadding(false);
        tv.applyTheme(theme);
        tv.setTextColor(theme.fg);
        tv.setTypeface(theme.readTypeface, Typeface.NORMAL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(theme.bodySp));
        ParagraphBindHelper.applyCssLineBase(tv);
        tv.setLetterSpacing(NativeFontLoader.readLetterSpacing(true));
        tv.setMaxWidth(Integer.MAX_VALUE);
        return tv;
    }

    private static Map<String, Object> caseMap(String name, boolean pass, CodeEdgeMetricsCache.StatsSnapshot st, String note) {
        Map<String, Object> m = snapshotToMap(st);
        m.put("name", name);
        m.put("pass", pass);
        m.put("note", note);
        return m;
    }

    static Map<String, Object> snapshotToMap(CodeEdgeMetricsCache.StatsSnapshot st) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", CodeEdgeMetricsCache.modeName(st.mode()));
        m.put("calls", st.calls());
        m.put("eligible", st.eligible());
        m.put("hits", st.hits());
        m.put("misses", st.misses());
        m.put("blockedByLetterSp", st.blockedByLetterSp());
        m.put("ineligibleOther", st.ineligibleOther());
        m.put("sigSwitches", st.sigSwitches());
        m.put("nativeMeasures", st.nativeMeasures());
        m.put("verifyHits", st.verifyHits());
        m.put("verifyMismatches", st.verifyMismatches());
        m.put("firstMismatch", st.firstMismatchDetail());
        return m;
    }
}
