package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Looper;

import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.CodeEdgeMetricsCache;
import ha.chi.mia.ui.widgets.CodeMeasureDiag;
import ha.chi.mia.ui.widgets.CodeWidthCache;
import ha.chi.mia.ui.widgets.ParagraphGeometryCache;
import ha.chi.mia.ui.widgets.ParagraphTextView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/**
 * 仅 dev 包 B1（CodeWidthCache 有界代码宽度缓存）三态校验与交错 A/B 调度器：
 * - 两臂固定 GeoCache=ON + EdgeWidth=ON，每臂开跑前清空三级缓存（不动 HL_CACHE）；
 * - 正式 A/B 两臂使用完全一致的轻探针（仅 L3SwitchDiag + L3DiagCounters，绝不开启 B0 重事件记录 CodeMeasureDiag）；
 * - codew_verify：先执行双全新 Holder 10 项合成校验，再跑 1 轮 60 切 L3 MODE_VERIFY（不计性能）；
 * - codew_r1..r3：OFF/ON、ON/OFF、OFF/ON 交错对测暖复切；
 * - codew_cold_off/on：60 切（20 次 ->diff + 20 次 ->base），ON 臂每次 ->diff/->base 前清空宽度缓存测冷 miss；
 * - codew_stack_on：隔离栈采样轮（不计性能），验证 ON 臂 desired_width 采样是否回落。
 */
final class CodeWidthComparison {
    static final String PRESET = "code_width_ab";
    static final String LABEL = "L3 代码宽度缓存 A/B（校验+关/开+冷miss+栈）";
    static final String STAGE_VERIFY = "codew_verify";
    static final String STAGE_STACK_ON = "codew_stack_on";

    static final List<String> STAGES = List.of(
        STAGE_VERIFY,
        "codew_warmup_off", "codew_warmup_on",
        "codew_r1_off", "codew_r1_on",
        "codew_r2_on", "codew_r2_off",
        "codew_r3_off", "codew_r3_on",
        "codew_cold_off", "codew_cold_on",
        STAGE_STACK_ON
    );

    private Map<String, Object> syntheticVerifyReport;
    private final Map<String, Object> stageWidthStats = new LinkedHashMap<>();
    private Map<String, Object> stackProfileOnReport;

    private final AtomicBoolean samplerRunning = new AtomicBoolean(false);
    private Thread samplerThread;
    private CodeDiagComparison.StackAccumulator stackAcc;

    static boolean isCodeWidthStage(String stageId) { return stageId != null && STAGES.contains(stageId); }
    static boolean isColdMissStage(String stageId) { return "codew_cold_on".equals(stageId); }
    static boolean isStackOnStage(String stageId) { return STAGE_STACK_ON.equals(stageId); }

    static int widthModeForStage(String stageId) {
        if (STAGE_VERIFY.equals(stageId)) return CodeWidthCache.MODE_VERIFY;
        if (stageId != null && stageId.endsWith("_off")) return CodeWidthCache.MODE_OFF;
        return CodeWidthCache.MODE_ON;
    }

    boolean hasData() {
        return syntheticVerifyReport != null || !stageWidthStats.isEmpty() || stackProfileOnReport != null;
    }

    void runSyntheticVerifySuite(Activity act, NativeTheme initTheme, List<UiBlock> baseBlocks, long seed) {
        syntheticVerifyReport = CodeWidthVerifySuite.run(act, initTheme, baseBlocks, seed);
    }

    void prepareArm(String stageId) {
        stopStackSampler();
        CodeMeasureDiag.stop();

        // 固定第一刀（几何缓存）与第二刀 A（非零字距边宽缓存）均为 ON，每臂统一起点
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        ParagraphTextView.clearCache();
        ParagraphGeometryCache.resetStats();

        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_ON);
        CodeEdgeMetricsCache.clearCurrentThreadCache();
        CodeEdgeMetricsCache.setStatsEnabled(true);
        CodeEdgeMetricsCache.resetStats();

        CodeWidthCache.clear();
        CodeWidthCache.resetStats();
        CodeWidthCache.setMode(widthModeForStage(stageId));

        // 仅隔离栈轮开启 CodeMeasureDiag + 栈采样线程，正式 A/B 两臂绝不开重探针
        if (isStackOnStage(stageId)) {
            CodeMeasureDiag.start(Thread.currentThread());
            startStackSampler();
        }
    }

    /** 专用于 codew_cold_on：每次 ->diff 或 ->base 切换提交前清空宽度缓存，测独立冷 miss 路径。 */
    void prepareColdMissSwap() {
        CodeWidthCache.clear();
    }

    void finishArm(String stageId) {
        stopStackSampler();
        if (isStackOnStage(stageId)) {
            CodeMeasureDiag.stop();
            if (stackAcc != null) {
                stackProfileOnReport = stackAcc.toReport();
                stackAcc = null;
            }
        }
        CodeWidthCache.StatsSnapshot ws = CodeWidthCache.statsSnapshot();
        ParagraphGeometryCache.StatsSnapshot gs = ParagraphGeometryCache.statsSnapshot();
        CodeEdgeMetricsCache.StatsSnapshot es = CodeEdgeMetricsCache.statsSnapshot();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("mode", CodeWidthCache.modeName(ws.mode()));
        row.put("calls", ws.calls());
        row.put("eligible", ws.eligible());
        row.put("hits", ws.hits());
        row.put("misses", ws.misses());
        row.put("bypassed", ws.bypassed());
        row.put("evictions", ws.evictions());
        row.put("verifyChecks", ws.verifyChecks());
        row.put("verifyMismatches", ws.verifyMismatches());
        row.put("entries", ws.entries());
        row.put("usedBytes", ws.usedBytes());
        row.put("firstMismatchDetail", ws.firstMismatchDetail());
        row.put("geoMode", ParagraphGeometryCache.modeName(gs.mode()));
        row.put("geoHits", gs.hits());
        row.put("geoMisses", gs.misses());
        row.put("edgeMode", CodeEdgeMetricsCache.modeName(es.mode()));
        row.put("edgeNative", es.nativeMeasures());
        stageWidthStats.put(stageId, row);
    }

    void restoreDefaultMode() {
        stopStackSampler();
        CodeMeasureDiag.stop();
        CodeEdgeMetricsCache.setStatsEnabled(false);
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_ON);
        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
    }

    Map<String, Object> exportReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (syntheticVerifyReport != null) out.put("syntheticVerify", syntheticVerifyReport);
        out.put("stageWidthStats", new LinkedHashMap<>(stageWidthStats));
        if (stackProfileOnReport != null) out.put("stackProfileOn", stackProfileOnReport);
        return out;
    }

    private void startStackSampler() {
        Thread mainThread = Looper.getMainLooper().getThread();
        CodeDiagComparison.StackAccumulator acc = new CodeDiagComparison.StackAccumulator();
        stackAcc = acc;
        CodeMeasureDiag.stackSampleActive = true;
        samplerRunning.set(true);
        samplerThread = new Thread(() -> {
            while (samplerRunning.get()) {
                LockSupport.parkNanos(500_000L);
                if (!samplerRunning.get() || !CodeMeasureDiag.inCodeMeasure) continue;
                int dir = CodeMeasureDiag.inCodeMeasureDir;
                acc.record(dir, mainThread.getStackTrace());
            }
        }, "hachimia-codew-stack");
        samplerThread.setDaemon(true);
        samplerThread.start();
    }

    private void stopStackSampler() {
        CodeMeasureDiag.stackSampleActive = false;
        CodeMeasureDiag.inCodeMeasure = false;
        samplerRunning.set(false);
        Thread t = samplerThread;
        samplerThread = null;
        if (t != null) {
            t.interrupt();
            try { t.join(150L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }
}
