package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.ParagraphBindHelper;
import ha.chi.mia.ui.widgets.ParagraphGeometryCache;
import ha.chi.mia.ui.widgets.ParagraphTextView;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包第一刀（跨 holder 几何缓存）同包三态（OFF / VERIFY / ON）验证与交错 A/B 调度器：
 * - geo_verify_suite：先在真实 Android ParagraphTextView 上逐项影子校验 8 组边界场景（自动路径链接、首末行钳位、
 *   宽切、字体切换、滚动偏移、BiDi 混排、拖选、trimUiCaches 释放），再跑 1 轮完整 60 次 L3 MODE_VERIFY；
 * - geo_l3_*：每臂开跑前显式清空几何缓存，以相同 Seed 与相同探针交错跑 OFF / ON（warmup + r1..r3）；
 * - geo_cold_*：每臂开跑前显式清空几何缓存，无探针交错跑 cold_scroll_dense OFF / ON 核验冷滚零回退。
 */
final class GeoCacheComparison {
    static final String PRESET = "geo_cache_ab";
    static final String LABEL = "L3 几何缓存 A/B（校验+关/开+冷滚）";
    static final String STAGE_VERIFY = "geo_verify_suite";

    static final List<String> STAGES = List.of(
        STAGE_VERIFY,
        "geo_l3_warmup_off", "geo_l3_warmup_on",
        "geo_l3_r1_off", "geo_l3_r1_on",
        "geo_l3_r2_on", "geo_l3_r2_off",
        "geo_l3_r3_off", "geo_l3_r3_on",
        "geo_cold_r1_off", "geo_cold_r1_on",
        "geo_cold_r2_on", "geo_cold_r2_off"
    );

    private Map<String, Object> syntheticVerifyReport;
    private final Map<String, Object> stageCacheStats = new LinkedHashMap<>();
    private final EdgeWidthComparison edgeComp = new EdgeWidthComparison();
    private final CodeDiagComparison codeDiag = new CodeDiagComparison();
    private final CodeWidthComparison codeWidthComp = new CodeWidthComparison();

    EdgeWidthComparison edgeComp() { return edgeComp; }
    CodeDiagComparison codeDiag() { return codeDiag; }
    CodeWidthComparison codeWidthComp() { return codeWidthComp; }

    static boolean isGeoStage(String stageId) { return stageId != null && STAGES.contains(stageId); }
    static boolean isGeoL3Stage(String stageId) { return stageId != null && (STAGE_VERIFY.equals(stageId) || stageId.startsWith("geo_l3_")); }
    static boolean isGeoColdStage(String stageId) { return stageId != null && stageId.startsWith("geo_cold_"); }

    static int cacheModeForStage(String stageId) {
        if (STAGE_VERIFY.equals(stageId)) return ParagraphGeometryCache.MODE_VERIFY;
        if (stageId != null && stageId.endsWith("_off")) return ParagraphGeometryCache.MODE_OFF;
        return ParagraphGeometryCache.MODE_ON;
    }

    /** 每次 L3 交错臂与 VERIFY 轮开启统一细粒度探针，冷滚回归轮与代码块探针关轮保持探针关闭。 */
    static boolean probeEnabledForStage(String stageId) {
        if (isGeoL3Stage(stageId) || EdgeWidthComparison.isEdgeStage(stageId) || CodeWidthComparison.isCodeWidthStage(stageId)) return true;
        if (CodeDiagComparison.isCodeDiagStage(stageId)) return CodeDiagComparison.isProbeOnStage(stageId);
        if (isGeoColdStage(stageId)) return false;
        return L3SwitchDiag.isProbeOn(stageId);
    }

    static List<String> presetStagesOrNull(String preset) {
        if (L4WidthComparison.PRESET.equals(preset)) return L4WidthComparison.STAGES;
        if (L3SwitchDiag.PRESET.equals(preset)) return L3SwitchDiag.STAGES;
        if (PRESET.equals(preset)) return STAGES;
        if (EdgeWidthComparison.PRESET.equals(preset)) return EdgeWidthComparison.STAGES;
        if (CodeDiagComparison.PRESET.equals(preset)) return CodeDiagComparison.STAGES;
        if (CodeWidthComparison.PRESET.equals(preset)) return CodeWidthComparison.STAGES;
        return null;
    }

    static String presetLabelOrNull(String preset) {
        if (L4WidthComparison.PRESET.equals(preset)) return L4WidthComparison.LABEL;
        if (L3SwitchDiag.PRESET.equals(preset)) return L3SwitchDiag.LABEL;
        if (PRESET.equals(preset)) return LABEL;
        if (EdgeWidthComparison.PRESET.equals(preset)) return EdgeWidthComparison.LABEL;
        if (CodeDiagComparison.PRESET.equals(preset)) return CodeDiagComparison.LABEL;
        if (CodeWidthComparison.PRESET.equals(preset)) return CodeWidthComparison.LABEL;
        return null;
    }

    static void writePresetReports(String presetName, Object tsObj, NativeParityIo io, byte[] data) throws Exception {
        if (L4WidthComparison.LABEL.equals(presetName)) io.writeBytes("l4-width-" + tsObj + ".json", "application/json", data);
        if (L3SwitchDiag.LABEL.equals(presetName)) io.writeBytes("l3-diag-" + tsObj + ".json", "application/json", data);
        if (LABEL.equals(presetName)) io.writeBytes("geo-cache-ab-" + tsObj + ".json", "application/json", data);
        if (EdgeWidthComparison.LABEL.equals(presetName)) io.writeBytes("edge-width-ab-" + tsObj + ".json", "application/json", data);
        if (CodeDiagComparison.LABEL.equals(presetName)) io.writeBytes("code-diag-" + tsObj + ".json", "application/json", data);
        if (CodeWidthComparison.LABEL.equals(presetName)) io.writeBytes("code-width-ab-" + tsObj + ".json", "application/json", data);
    }

    void prepareArm(String stageId) {
        ParagraphTextView.clearCache();
        ParagraphGeometryCache.resetStats();
        ParagraphGeometryCache.setMode(cacheModeForStage(stageId));
    }

    void recordStageSnapshot(String stageId) {
        stageCacheStats.put(stageId, snapshotToMap(ParagraphGeometryCache.statsSnapshot()));
    }

    void restoreDefaultMode() {
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        edgeComp.restoreDefaultMode();
        codeDiag.restoreDefaultMode();
        codeWidthComp.restoreDefaultMode();
    }

    boolean hasData() {
        return syntheticVerifyReport != null || !stageCacheStats.isEmpty();
    }

    void exportInto(Map<String, Object> report) {
        if (hasData()) report.put("geoCacheComparison", exportReport());
        if (edgeComp.hasData()) report.put("edgeWidthComparison", edgeComp.exportReport());
        if (codeDiag.hasData()) report.put("codeMeasureDiag", codeDiag.exportReport());
        if (codeWidthComp.hasData()) report.put("codeWidthComparison", codeWidthComp.exportReport());
    }

    Map<String, Object> exportReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (syntheticVerifyReport != null) out.put("syntheticVerify", syntheticVerifyReport);
        out.put("stageCacheStats", new LinkedHashMap<>(stageCacheStats));
        return out;
    }

    /** 在真实 Android TextView/Layout 管线上逐项影子校验 8 类边界场景（运行结束后恢复 baseBlocks 预热并清空几何缓存）。 */
    void runSyntheticVerifySuite(Activity act, NativeTheme initTheme, List<UiBlock> baseBlocks) {
        List<Map<String, Object>> cases = new ArrayList<>(8);
        boolean allOk = true;
        long totalVerifyHits = 0L;
        long totalMismatches = 0L;
        String firstMismatch = "";

        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_VERIFY);
        ThemePrefs origPrefs = null;
        try {
            origPrefs = ThemePrefs.read(act);
            NativeTheme serifTheme = initTheme.useSerif ? initTheme : resolveReadFontTheme(act, initTheme, "serif");
            NativeTheme sansTheme = resolveReadFontTheme(act, initTheme, "sans");
            ParagraphBlock dense = ChaosFixtures.buildDensePillParagraph("v-dense", "m-v", 0);
            RichTextFormatter.Built denseBuilt = formatBody(dense.text(), dense.spans(), serifTheme, true);

            // 1. 自动路径链接（/sdcard/... style=2）+ 跨 holder 命中校验
            resetVerifyCache();
            ParagraphTextView tv1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(tv1, denseBuilt, 900, 0, 0, 0, 0, -1);
            ParagraphTextView tv2 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(tv2, denseBuilt, 900, 0, 0, 0, 0, -1);
            ParagraphGeometryCache.StatsSnapshot s1 = ParagraphGeometryCache.statsSnapshot();
            int[] c1 = tv2.debugGeometryCounts();
            boolean ok1 = s1.hits() >= 1 && s1.verifyHits() >= 1 && s1.verifyMismatches() == 0 && c1[0] >= 7 && c1[1] >= 2;
            cases.add(caseMap("auto_path_link_cross_holder", ok1, s1, "pills=" + c1[0] + " links=" + c1[1]));

            // 2. 首行与末行钳位 + 不同 padding / viewHeight 使用端回填校验
            resetVerifyCache();
            String flText = "首行代码 alpha_head 开头，中间过渡文本用于折行，末行代码 omega_tail 结尾。";
            List<InlineSpan> flSpans = List.of(
                spanOf(flText, "alpha_head", "code", ""),
                spanOf(flText, "omega_tail", "code", "")
            );
            RichTextFormatter.Built flBuilt = formatBody(flText, flSpans, serifTheme, true);
            ParagraphTextView fl1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(fl1, flBuilt, 640, 0, 0, 0, 0, -1);
            ParagraphTextView fl2 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(fl2, flBuilt, 640, 22, 18, 22, 16, -1);
            ParagraphTextView fl3 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(fl3, flBuilt, 640, 8, 6, 8, 6, 48); // 故意压低视图高度触发末行钳位
            ParagraphGeometryCache.StatsSnapshot s2 = ParagraphGeometryCache.statsSnapshot();
            boolean ok2 = s2.hits() >= 2 && s2.verifyHits() >= 2 && s2.verifyMismatches() == 0;
            cases.add(caseMap("first_last_line_clamp_padding", ok2, s2, "lines=" + (fl1.getLayout() != null ? fl1.getLayout().getLineCount() : 0)));

            // 3. 宽度切换（W1 -> W2 必须 miss，再回 W1 / W2 必须命中且 0 错配）
            resetVerifyCache();
            ParagraphTextView w1a = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(w1a, denseBuilt, 920, 0, 0, 0, 0, -1);
            ParagraphTextView w2a = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(w2a, denseBuilt, 520, 0, 0, 0, 0, -1);
            long missesAfter2W = ParagraphGeometryCache.statsSnapshot().misses();
            ParagraphTextView w1b = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(w1b, denseBuilt, 920, 0, 0, 0, 0, -1);
            ParagraphTextView w2b = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(w2b, denseBuilt, 520, 0, 0, 0, 0, -1);
            ParagraphGeometryCache.StatsSnapshot s3 = ParagraphGeometryCache.statsSnapshot();
            boolean ok3 = missesAfter2W == 2 && s3.hits() >= 2 && s3.verifyHits() >= 2 && s3.verifyMismatches() == 0;
            cases.add(caseMap("width_switch", ok3, s3, "missesAfter2W=" + missesAfter2W));

            // 4. 字体 / 衬线切换（serif -> sans 必须隔离 miss，各同字族复绑命中且 0 错配）
            resetVerifyCache();
            RichTextFormatter.Built sansBuilt = formatBody(dense.text(), dense.spans(), sansTheme, false);
            ParagraphTextView f1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(f1, denseBuilt, 860, 0, 0, 0, 0, -1);
            ParagraphTextView f2 = makeConfiguredTv(act, sansTheme, false);
            bindAndLayout(f2, sansBuilt, 860, 0, 0, 0, 0, -1);
            long missesAfter2Fonts = ParagraphGeometryCache.statsSnapshot().misses();
            ParagraphTextView f3 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(f3, denseBuilt, 860, 0, 0, 0, 0, -1);
            ParagraphTextView f4 = makeConfiguredTv(act, sansTheme, false);
            bindAndLayout(f4, sansBuilt, 860, 0, 0, 0, 0, -1);
            ParagraphGeometryCache.StatsSnapshot s4 = ParagraphGeometryCache.statsSnapshot();
            boolean ok4 = missesAfter2Fonts == 2 && s4.hits() >= 2 && s4.verifyHits() >= 2 && s4.verifyMismatches() == 0;
            cases.add(caseMap("font_serif_switch", ok4, s4, "missesAfter2Fonts=" + missesAfter2Fonts));

            // 5. 非零滚动偏移（scrollX/scrollY 改变 padL/padT 仍与原路径逐像素等价）
            resetVerifyCache();
            ParagraphTextView sc1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(sc1, denseBuilt, 900, 12, 10, 12, 10, -1);
            ParagraphTextView sc2 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(sc2, denseBuilt, 900, 12, 10, 12, 10, -1);
            sc2.scrollTo(18, 14);
            sc2.debugForceRebuildGeometry();
            ParagraphGeometryCache.StatsSnapshot s5 = ParagraphGeometryCache.statsSnapshot();
            boolean ok5 = s5.hits() >= 2 && s5.verifyHits() >= 2 && s5.verifyMismatches() == 0;
            cases.add(caseMap("scroll_offset", ok5, s5, "scroll=18,14"));

            // 6. BiDi / RTL 混合文本 + 代码胶囊 + 路径链接
            resetVerifyCache();
            String bidiText = "RTL \u202Eمرحبا بالعالم\u202C 与 /sdcard/hachimia/bidi.log 和 https://example.com/rtl 代码 mix_bidi_42 测试";
            List<InlineSpan> bidiSpans = List.of(
                spanOf(bidiText, "/sdcard/hachimia/bidi.log", "code", ""),
                spanOf(bidiText, "https://example.com/rtl", "link", "https://example.com/rtl"),
                spanOf(bidiText, "mix_bidi_42", "code", "")
            );
            RichTextFormatter.Built bidiBuilt = formatBody(bidiText, bidiSpans, serifTheme, true);
            ParagraphTextView bd1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(bd1, bidiBuilt, 720, 0, 0, 0, 0, -1);
            ParagraphTextView bd2 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(bd2, bidiBuilt, 720, 0, 0, 0, 0, -1);
            ParagraphGeometryCache.StatsSnapshot s6 = ParagraphGeometryCache.statsSnapshot();
            int[] c6 = bd2.debugGeometryCounts();
            boolean ok6 = s6.hits() >= 1 && s6.verifyHits() >= 1 && s6.verifyMismatches() == 0 && c6[0] >= 2 && c6[1] >= 2;
            cases.add(caseMap("bidi_rtl_mixed", ok6, s6, "pills=" + c6[0] + " links=" + c6[1]));

            // 7. 拖选（动态选区现算 + 胶囊/链接仍命中缓存且 0 错配）
            resetVerifyCache();
            ParagraphTextView sel1 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(sel1, denseBuilt, 900, 0, 0, 0, 0, -1);
            ParagraphTextView sel2 = makeConfiguredTv(act, serifTheme, true);
            bindAndLayout(sel2, denseBuilt, 900, 0, 0, 0, 0, -1);
            sel2.setSelectionRange(4, 48);
            sel2.setSelectionRange(10, 110);
            ParagraphGeometryCache.StatsSnapshot s7 = ParagraphGeometryCache.statsSnapshot();
            int[] c7 = sel2.debugGeometryCounts();
            boolean ok7 = s7.hits() >= 3 && s7.verifyHits() >= 3 && s7.verifyMismatches() == 0 && c7[2] >= 1;
            cases.add(caseMap("live_selection_drag", ok7, s7, "selBoxes=" + c7[2]));

            // 8. trimUiCaches 彻底释放验证（entries==0 && bytes==0），随后恢复 baseBlocks 预热避免影响后续 L3 基线
            ParagraphGeometryCache.StatsSnapshot beforeTrim = ParagraphGeometryCache.statsSnapshot();
            NativeWorkspaceShell.trimUiCaches();
            ParagraphGeometryCache.StatsSnapshot afterTrim = ParagraphGeometryCache.statsSnapshot();
            boolean ok8 = beforeTrim.entries() > 0 && beforeTrim.bytes() > 0
                && afterTrim.entries() == 0 && afterTrim.bytes() == 0L;
            cases.add(caseMap("trim_memory_release", ok8, afterTrim,
                "before=" + beforeTrim.entries() + "/" + beforeTrim.bytes() + "B after=" + afterTrim.entries() + "/" + afterTrim.bytes() + "B"));
            if (origPrefs != null) {
                try { NativeTheme.resolve(act, origPrefs); } catch (Throwable ignored) { /* 恢复字体槽失败不阻断预热 */ }
            }
            RichTextFormatter.warmMetricsFromTheme(act, initTheme);
            RichTextFormatter.prewarmBlocks(baseBlocks, initTheme);

            for (Map<String, Object> c : cases) {
                if (!Boolean.TRUE.equals(c.get("pass"))) allOk = false;
                long vh = ((Number) c.get("verifyHits")).longValue();
                long vm = ((Number) c.get("verifyMismatches")).longValue();
                totalVerifyHits += vh;
                totalMismatches += vm;
                String fm = String.valueOf(c.get("firstMismatch"));
                if (firstMismatch.isEmpty() && !fm.isEmpty()) firstMismatch = c.get("name") + ": " + fm;
            }
        } catch (Throwable t) {
            allOk = false;
            firstMismatch = "exception: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            ParagraphTextView.clearCache();
            ParagraphGeometryCache.resetStats();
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

    private static void resetVerifyCache() {
        ParagraphTextView.clearCache();
        ParagraphGeometryCache.resetStats();
    }

    private static NativeTheme resolveReadFontTheme(Activity act, NativeTheme fallback, String readFont) {
        try {
            return NativeTheme.resolve(act, ThemePrefs.read(act).withReadFont(readFont));
        } catch (Throwable ignored) {
            // 测试环境无法解析主题时退回当前主题
            return fallback;
        }
    }

    private static RichTextFormatter.Built formatBody(String text, List<InlineSpan> spans, NativeTheme theme, boolean useSerif) {
        int lhPx = RichTextFormatter.computeLineHeightPx(theme, theme.bodySp, RichTextFormatter.cssLineHeightRatio(useSerif));
        return RichTextFormatter.format(text, spans, theme, lhPx, useSerif);
    }

    private static ParagraphTextView makeConfiguredTv(Activity act, NativeTheme theme, boolean useSerif) {
        ParagraphTextView tv = new ParagraphTextView(act);
        tv.setIncludeFontPadding(false);
        tv.applyTheme(theme);
        tv.setTextColor(theme.fg);
        tv.setTypeface(theme.readTypeface, Typeface.NORMAL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(theme.bodySp));
        ParagraphBindHelper.applyCssLineBase(tv);
        tv.setLetterSpacing(NativeFontLoader.readLetterSpacing(useSerif));
        tv.setMaxWidth(Integer.MAX_VALUE);
        return tv;
    }

    private static void bindAndLayout(
        ParagraphTextView tv, RichTextFormatter.Built built, int widthPx,
        int padL, int padT, int padR, int padB, int overrideHeightPx
    ) {
        tv.setPadding(padL, padT, padR, padB);
        RichTextFormatter.bindToView(tv, built, null, null, url -> {});
        int wSpec = View.MeasureSpec.makeMeasureSpec(widthPx + padL + padR, View.MeasureSpec.EXACTLY);
        int hSpec = overrideHeightPx > 0
            ? View.MeasureSpec.makeMeasureSpec(overrideHeightPx, View.MeasureSpec.EXACTLY)
            : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        tv.measure(wSpec, hSpec);
        int h = overrideHeightPx > 0 ? overrideHeightPx : tv.getMeasuredHeight();
        tv.layout(0, 0, tv.getMeasuredWidth(), h);
    }

    private static InlineSpan spanOf(String text, String needle, String kind, String arg) {
        int s = text.indexOf(needle);
        return new InlineSpan(Math.max(0, s), Math.max(0, s) + needle.length(), kind, arg);
    }

    private static Map<String, Object> caseMap(String name, boolean pass, ParagraphGeometryCache.StatsSnapshot st, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("pass", pass);
        m.put("hits", st.hits());
        m.put("misses", st.misses());
        m.put("bypassed", st.bypassed());
        m.put("verifyHits", st.verifyHits());
        m.put("verifyMismatches", st.verifyMismatches());
        m.put("firstMismatch", st.firstMismatchDetail());
        m.put("entries", st.entries());
        m.put("bytes", st.bytes());
        m.put("note", note);
        return m;
    }

    static Map<String, Object> snapshotToMap(ParagraphGeometryCache.StatsSnapshot st) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", ParagraphGeometryCache.modeName(st.mode()));
        m.put("entries", st.entries());
        m.put("bytes", st.bytes());
        m.put("maxEntries", st.maxEntries());
        m.put("maxBytes", st.maxBytes());
        m.put("hits", st.hits());
        m.put("misses", st.misses());
        m.put("bypassed", st.bypassed());
        m.put("evictions", st.evictions());
        m.put("verifyHits", st.verifyHits());
        m.put("verifyMismatches", st.verifyMismatches());
        m.put("firstMismatch", st.firstMismatchDetail());
        return m;
    }
}
