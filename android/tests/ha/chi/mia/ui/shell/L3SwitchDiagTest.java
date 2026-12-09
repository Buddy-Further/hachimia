package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.widgets.CodeEdgeMetricsCache;
import ha.chi.mia.ui.widgets.CodeMeasureDiag;
import ha.chi.mia.ui.widgets.CodeWidthCache;
import ha.chi.mia.ui.widgets.L3DiagCounters;
import ha.chi.mia.ui.widgets.ParagraphGeometryCache;

import java.util.List;
import java.util.Map;

public final class L3SwitchDiagTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        // 1. 默认关闭与三刀默认开启校验
        check(!L3DiagCounters.enabled, "probe must be OFF by default");
        check(!CodeMeasureDiag.enabled && !CodeMeasureDiag.stackSampleActive, "code measure diag & stack sampler must be OFF by default");
        check(ParagraphGeometryCache.mode() == ParagraphGeometryCache.MODE_ON, "geo cache default ON");
        check(CodeEdgeMetricsCache.getLetterSpacingMode() == CodeEdgeMetricsCache.LETTER_SP_MODE_ON, "edge width cache default ON");
        check(CodeWidthCache.mode() == CodeWidthCache.MODE_ON, "code width cache default ON");
        check(!L3SwitchDiag.isProbeOn(L3SwitchDiag.ORIGINAL), "original l3 stage keeps probe OFF");
        check(L3SwitchDiag.STAGES.size() == 8, "expected 2 warmups + 3 paired OFF/ON rounds");
        check(!L3SwitchDiag.isProbeOn("l3_diag_r1_off") && L3SwitchDiag.isProbeOn("l3_diag_r1_on"), "suffix determines probe state");

        // 2. 正常周期 + pendingAdapterUpdates 跳过 + supersededBeforeCommit + supersededBeforeDraw
        L3SwitchDiag.Tracker tr = new L3SwitchDiag.Tracker(16);
        long t0 = 1_000_000_000L;

        // swap 0 (diff, gen=10): 正常提交、commit、pending draw 被忽略、真实 draw + FrameMetrics 精确命中
        tr.onSubmit(0, 10L, L3DiagCounters.DIR_DIFF, t0);
        check(tr.onCommit(10L, t0 + 3_000_000L) == L3DiagCounters.DIR_DIFF, "gen 10 dir diff");
        tr.onTreeDraw(10L, true, t0 + 4_000_000L);  // pending updates -> must NOT attribute
        check(tr.slot(0).firstDrawNs == 0L, "pending adapter updates draw must be ignored");
        tr.onTreeDraw(10L, false, t0 + 18_000_000L);
        check(tr.slot(0).firstDrawNs == t0 + 18_000_000L, "gen 10 firstDraw recorded");
        check(tr.onFrameMetrics(
            t0 + 5_000_000L, t0 + 6_000_000L, 20_000_000L,
            12_000_000L, 1_000_000L, 4_000_000L, 2_000_000L, 1_000_000L
        ), "gen 10 FrameMetrics exact match");

        // swap 1 (alt, gen=11): 提交但未 commit 即被 swap 2 (base, gen=12) 取代 -> supersededBeforeCommit
        tr.onSubmit(1, 11L, L3DiagCounters.DIR_ALT, t0 + 36_000_000L);
        tr.onSubmit(2, 12L, L3DiagCounters.DIR_BASE, t0 + 72_000_000L);
        check(tr.slot(1).supersededBeforeCommit, "gen 11 superseded before commit");
        check(tr.onCommit(12L, t0 + 75_000_000L) == L3DiagCounters.DIR_BASE, "gen 12 committed");

        // swap 2 (base, gen=12): 已 commit 但未画出即被 swap 3 (diff, gen=13) commit 取代 -> supersededBeforeDraw
        tr.onSubmit(3, 13L, L3DiagCounters.DIR_DIFF, t0 + 108_000_000L);
        // 在 gen 13 commit 前如果画了一帧且 committedGen 仍是 12，仍不越界（此处不画，直接 commit 13）
        check(tr.onCommit(13L, t0 + 111_000_000L) == L3DiagCounters.DIR_DIFF, "gen 13 committed");
        check(tr.slot(2).supersededBeforeDraw, "gen 12 superseded before draw");
        check(tr.slot(2).firstDrawNs == 0L, "gen 12 must not get next frame");
        tr.onTreeDraw(13L, false, t0 + 130_000_000L);
        check(tr.slot(3).firstDrawNs == t0 + 130_000_000L, "gen 13 gets its own draw");
        check(tr.slot(2).firstDrawNs == 0L, "gen 12 remains unshown");

        // swap 4 (alt, gen=14): commit 后结束压测未画出 -> finishSwaps 标为 supersededBeforeDraw
        tr.onSubmit(4, 14L, L3DiagCounters.DIR_ALT, t0 + 144_000_000L);
        tr.onCommit(14L, t0 + 146_000_000L);
        tr.finishSwaps();
        check(tr.slot(4).supersededBeforeDraw, "un-drawn tail swap marked superseded before draw");

        // 3. L3DiagCounters 线程过滤、按 swap 槽计时与边宽差值统计
        L3DiagCounters.start(Thread.currentThread());
        L3DiagCounters.setActiveContext(L3DiagCounters.DIR_DIFF, 0);
        L3DiagCounters.recordTimingForTest(L3DiagCounters.T_CODE_MEASURE, 6_500_000L, 0, 0);
        L3DiagCounters.recordTimingForTest(L3DiagCounters.T_TABLE_MEASURE, 2_250_000L, 0, 0);
        L3DiagCounters.setActiveContext(L3DiagCounters.DIR_ALT, 1);
        L3DiagCounters.recordTimingForTest(L3DiagCounters.T_SET_TEXT_PRECOMP, 8_400_000L, 120, 120);
        L3DiagCounters.recordTimingForTest(L3DiagCounters.T_SET_TEXT_PLAIN, 1_100_000L, 14, 14);
        L3DiagCounters.recordTimingForTest(L3DiagCounters.T_REBUILD_GEO, 17_200_000L, 864, 864);
        Thread bg = new Thread(() -> L3DiagCounters.recordTimingForTest(L3DiagCounters.T_REBUILD_GEO, 99_000_000L, 500, 500));
        bg.start();
        bg.join();
        L3DiagCounters.stop();
        check(!L3DiagCounters.enabled, "stopped probe must be OFF");

        tr.captureWidgetCounters();
        Map<String, Object> rep = tr.toReport();
        check((Integer) rep.get("submitted") == 5, "submitted=5");
        check((Integer) rep.get("displayed") == 2, "displayed=2");
        check((Integer) rep.get("supersededBeforeCommit") == 1, "supCommit=1");
        check((Integer) rep.get("supersededBeforeDraw") == 2, "supDraw=2");
        check((Integer) rep.get("skippedPendingUpdateDraws") == 1, "skippedPending=1");
        check((Integer) rep.get("fmExactMatched") == 1, "fmExactMatched=1");
        List<Map<String, Object>> tl = (List<Map<String, Object>>) rep.get("timeline");
        check("displayed".equals(tl.get(0).get("status")), "slot 0 displayed");
        check(Boolean.TRUE.equals(tl.get(0).get("fmExact")), "slot 0 fmExact=true");
        check(Math.abs((Double) tl.get(0).get("codeMeasureMs") - 6.5) < 0.01, "slot 0 codeMeasureMs=6.5");
        check(Math.abs((Double) tl.get(0).get("tableMeasureMs") - 2.25) < 0.01, "slot 0 tableMeasureMs=2.25");
        check("superseded_before_commit".equals(tl.get(1).get("status")), "slot 1 supCommit");
        check(Math.abs((Double) tl.get(1).get("setTextPrecompMs") - 8.4) < 0.01, "slot 1 setTextPrecompMs=8.4");
        check(Math.abs((Double) tl.get(1).get("setTextPlainMs") - 1.1) < 0.01, "slot 1 setTextPlainMs=1.1");
        check(Math.abs((Double) tl.get(1).get("rebuildGeoMs") - 17.2) < 0.01, "slot 1 rebuildGeoMs=17.2 (bg ignored)");
        check((Integer) tl.get(1).get("edgeInRebuild") == 864, "slot 1 edgeInRebuild=864");
        check((Integer) tl.get(1).get("edgeTotal") == 998, "slot 1 edgeTotal=998");
        Map<String, Object> unattrT = (Map<String, Object>) rep.get("unattributedTimings");
        check(Math.abs((Double) unattrT.get("timedSumMs")) < 0.001, "unattributedTimings=0");
        check("superseded_before_draw".equals(tl.get(2).get("status")), "slot 2 supDraw");
        check("displayed".equals(tl.get(3).get("status")), "slot 3 displayed");
        check("superseded_before_draw".equals(tl.get(4).get("status")), "slot 4 supDraw");

        // 4. GeoCacheComparison 三态与阶段映射校验
        check(GeoCacheComparison.STAGES.size() == 13, "expected 1 verify + 2 warmup + 6 l3 + 4 cold stages");
        check(GeoCacheComparison.cacheModeForStage(GeoCacheComparison.STAGE_VERIFY) == ParagraphGeometryCache.MODE_VERIFY, "verify mode");
        check(GeoCacheComparison.cacheModeForStage("geo_l3_r1_off") == ParagraphGeometryCache.MODE_OFF, "off mode");
        check(GeoCacheComparison.cacheModeForStage("geo_l3_r1_on") == ParagraphGeometryCache.MODE_ON, "on mode");
        check(GeoCacheComparison.cacheModeForStage("geo_cold_r2_off") == ParagraphGeometryCache.MODE_OFF, "cold off mode");
        check(GeoCacheComparison.probeEnabledForStage("geo_l3_r1_off") && GeoCacheComparison.probeEnabledForStage("geo_l3_r1_on"), "same probe ON for both OFF/ON L3 arms");
        check(!GeoCacheComparison.probeEnabledForStage("geo_cold_r1_off") && !GeoCacheComparison.probeEnabledForStage("geo_cold_r1_on"), "probe OFF for cold scroll arms");

        // 5. EdgeWidthComparison 三态、冷首显节奏与探针路由校验
        check(EdgeWidthComparison.STAGES.size() == 13, "expected 1 verify + 2 warmup + 6 l3 + 4 cold_alt stages");
        check(EdgeWidthComparison.edgeModeForStage(EdgeWidthComparison.STAGE_VERIFY) == CodeEdgeMetricsCache.LETTER_SP_MODE_VERIFY, "edge verify mode");
        check(EdgeWidthComparison.edgeModeForStage("edge_l3_r1_off") == CodeEdgeMetricsCache.LETTER_SP_MODE_OFF, "edge l3 off mode");
        check(EdgeWidthComparison.edgeModeForStage("edge_l3_r1_on") == CodeEdgeMetricsCache.LETTER_SP_MODE_ON, "edge l3 on mode");
        check(EdgeWidthComparison.edgeModeForStage("edge_cold_alt_r2_off") == CodeEdgeMetricsCache.LETTER_SP_MODE_OFF, "edge cold alt off mode");
        check(EdgeWidthComparison.edgeModeForStage("edge_cold_alt_r2_on") == CodeEdgeMetricsCache.LETTER_SP_MODE_ON, "edge cold alt on mode");
        check(EdgeWidthComparison.totalSwapsForStage("edge_l3_r1_on") == 60 && EdgeWidthComparison.swapCadenceMsForStage("edge_l3_r1_on") == 36L, "edge l3 60x36ms");
        check(EdgeWidthComparison.totalSwapsForStage("edge_cold_alt_r1_on") == 30 && EdgeWidthComparison.swapCadenceMsForStage("edge_cold_alt_r1_on") == 80L, "edge cold alt 30x80ms");
        check(GeoCacheComparison.presetStagesOrNull(EdgeWidthComparison.PRESET) == EdgeWidthComparison.STAGES, "preset stages routed");
        check(GeoCacheComparison.probeEnabledForStage("edge_l3_r1_off") && GeoCacheComparison.probeEnabledForStage("edge_cold_alt_r1_on"), "probe ON for all edge A/B stages");

        // 6. CodeDiagComparison (B0) 阶段路由与探针开关校验
        check(CodeDiagComparison.STAGES.size() == 9, "expected 2 warmups + 6 paired OFF/ON + 1 stack stage");
        check(GeoCacheComparison.presetStagesOrNull(CodeDiagComparison.PRESET) == CodeDiagComparison.STAGES, "code diag preset routed");
        check(!GeoCacheComparison.probeEnabledForStage("code_diag_r1_off"), "code_diag *_off keeps probe OFF");
        check(GeoCacheComparison.probeEnabledForStage("code_diag_r1_on"), "code_diag *_on turns probe ON");
        check(GeoCacheComparison.probeEnabledForStage(CodeDiagComparison.STAGE_STACK), "code_diag_stack turns probe ON");
        check(CodeDiagComparison.isStackStage(CodeDiagComparison.STAGE_STACK) && !CodeDiagComparison.isStackStage("code_diag_r1_on"), "stack sampler isolated to stack stage");

        // 7. CodeWidthComparison (B1) 三态、轻探针一致与冷 miss / 栈隔离校验
        check(CodeWidthComparison.STAGES.size() == 12, "expected 1 verify + 2 warmups + 6 paired + 2 cold + 1 stack_on");
        check(GeoCacheComparison.presetStagesOrNull(CodeWidthComparison.PRESET) == CodeWidthComparison.STAGES, "code width preset routed");
        check(CodeWidthComparison.widthModeForStage(CodeWidthComparison.STAGE_VERIFY) == CodeWidthCache.MODE_VERIFY, "codew verify mode");
        check(CodeWidthComparison.widthModeForStage("codew_r1_off") == CodeWidthCache.MODE_OFF, "codew r1 off mode");
        check(CodeWidthComparison.widthModeForStage("codew_r1_on") == CodeWidthCache.MODE_ON, "codew r1 on mode");
        check(CodeWidthComparison.widthModeForStage("codew_cold_off") == CodeWidthCache.MODE_OFF, "codew cold off mode");
        check(CodeWidthComparison.widthModeForStage("codew_cold_on") == CodeWidthCache.MODE_ON, "codew cold on mode");
        check(GeoCacheComparison.probeEnabledForStage("codew_r1_off") && GeoCacheComparison.probeEnabledForStage("codew_r1_on"), "same light probe ON for both OFF/ON B1 arms");
        check(GeoCacheComparison.probeEnabledForStage("codew_cold_off") && GeoCacheComparison.probeEnabledForStage("codew_cold_on"), "same light probe ON for cold B1 arms");
        check(CodeWidthComparison.isColdMissStage("codew_cold_on") && !CodeWidthComparison.isColdMissStage("codew_cold_off"), "cold clear only on codew_cold_on");
        check(CodeWidthComparison.isStackOnStage(CodeWidthComparison.STAGE_STACK_ON) && !CodeWidthComparison.isStackOnStage("codew_r1_on"), "stack sampler isolated to codew_stack_on");

        System.out.println("PASS L3SwitchDiagTest");
    }
}
