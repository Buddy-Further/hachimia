package ha.chi.mia.ui.shell;

import android.os.Looper;

import ha.chi.mia.ui.widgets.CodeEdgeMetricsCache;
import ha.chi.mia.ui.widgets.CodeMeasureDiag;
import ha.chi.mia.ui.widgets.ParagraphGeometryCache;
import ha.chi.mia.ui.widgets.ParagraphTextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/**
 * 仅 dev 包 B0 阶段（->diff 代码块测量诊断）调度器：
 * - 固定几何缓存 ON + 边宽缓存 ON，不改任何产品渲染/布局逻辑；
 * - 交错跑探针关/开对照（warmup + r1..r3）记录每次 ->diff / ->base 的真实显示文本量、setText 与 measure 细项；
 * - 另跑独立 code_diag_stack 阶段，在 CodeTextView.onMeasure() 执行窗口内定向采样主线程系统栈，
 *   以不污染常规计时轮的方式区分固有宽度计算（getDesiredWidth）与 StaticLayout 整形/断行（LineBreaker）。
 */
final class CodeDiagComparison {
    static final String PRESET = "code_measure_diag";
    static final String LABEL = "L3 代码块测量诊断（探针关/开+栈剖析）";
    static final String STAGE_STACK = "code_diag_stack";

    static final List<String> STAGES = List.of(
        "code_diag_warmup_off", "code_diag_warmup_on",
        "code_diag_r1_off", "code_diag_r1_on",
        "code_diag_r2_on", "code_diag_r2_off",
        "code_diag_r3_off", "code_diag_r3_on",
        STAGE_STACK
    );

    private static final String[] DIR_NAMES = { "diff", "alt", "base", "other" };

    private final Map<String, Object> stageDiagReports = new LinkedHashMap<>();
    private final Map<String, Object> stageCacheMeta = new LinkedHashMap<>();
    private Map<String, Object> stackProfileReport;

    private final AtomicBoolean samplerRunning = new AtomicBoolean(false);
    private Thread samplerThread;
    private StackAccumulator stackAcc;

    static boolean isCodeDiagStage(String stageId) { return stageId != null && STAGES.contains(stageId); }
    static boolean isStackStage(String stageId) { return STAGE_STACK.equals(stageId); }
    static boolean isProbeOnStage(String stageId) {
        return isCodeDiagStage(stageId) && (STAGE_STACK.equals(stageId) || stageId.endsWith("_on"));
    }

    boolean hasData() {
        return !stageDiagReports.isEmpty() || !stageCacheMeta.isEmpty() || stackProfileReport != null;
    }

    void prepareStage(String stageId) {
        stopStackSampler();
        CodeMeasureDiag.stop();

        // 固定第一刀（几何缓存）与第二刀 A（非零字距边宽缓存）均为 ON，每臂清缓存保持统一起点
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        ParagraphTextView.clearCache();
        ParagraphGeometryCache.resetStats();

        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_ON);
        CodeEdgeMetricsCache.clearCurrentThreadCache();
        CodeEdgeMetricsCache.setStatsEnabled(true);
        CodeEdgeMetricsCache.resetStats();

        if (isProbeOnStage(stageId)) {
            CodeMeasureDiag.start(Thread.currentThread());
        }
        if (isStackStage(stageId)) {
            startStackSampler();
        }
    }

    void finishStage(String stageId) {
        stopStackSampler();
        boolean probeOn = isProbeOnStage(stageId);
        if (probeOn) {
            CodeMeasureDiag.stop();
            stageDiagReports.put(stageId, CodeMeasureDiag.snapshotToMap());
        }
        if (isStackStage(stageId) && stackAcc != null) {
            stackProfileReport = stackAcc.toReport();
            stackAcc = null;
        }
        ParagraphGeometryCache.StatsSnapshot geo = ParagraphGeometryCache.statsSnapshot();
        CodeEdgeMetricsCache.StatsSnapshot edge = CodeEdgeMetricsCache.statsSnapshot();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("probeOn", probeOn);
        meta.put("geoMode", geo.mode());
        meta.put("geoHits", geo.hits());
        meta.put("geoMisses", geo.misses());
        meta.put("edgeMode", edge.mode());
        meta.put("edgeCalls", edge.calls());
        meta.put("edgeHits", edge.hits());
        meta.put("edgeNative", edge.nativeMeasures());
        stageCacheMeta.put(stageId, meta);
    }

    void restoreDefaultMode() {
        stopStackSampler();
        CodeMeasureDiag.stop();
        CodeEdgeMetricsCache.setStatsEnabled(false);
        ParagraphGeometryCache.setMode(ParagraphGeometryCache.MODE_ON);
        CodeEdgeMetricsCache.setLetterSpacingMode(CodeEdgeMetricsCache.LETTER_SP_MODE_ON);
    }

    Map<String, Object> exportReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stageCacheMeta", new LinkedHashMap<>(stageCacheMeta));
        out.put("stages", new LinkedHashMap<>(stageDiagReports));
        if (stackProfileReport != null) out.put("stackProfile", stackProfileReport);
        return out;
    }

    private void startStackSampler() {
        Thread mainThread = Looper.getMainLooper().getThread();
        StackAccumulator acc = new StackAccumulator();
        stackAcc = acc;
        CodeMeasureDiag.stackSampleActive = true;
        samplerRunning.set(true);
        samplerThread = new Thread(() -> {
            while (samplerRunning.get()) {
                LockSupport.parkNanos(500_000L);
                if (!samplerRunning.get() || !CodeMeasureDiag.inCodeMeasure) continue;
                int dir = CodeMeasureDiag.inCodeMeasureDir;
                StackTraceElement[] st = mainThread.getStackTrace();
                acc.record(dir, st);
            }
        }, "hachimia-code-stack");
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

    static final class StackAccumulator {
        private final int[] dirTotal = new int[4];
        @SuppressWarnings("unchecked")
        private final Map<String, Integer>[] dirBuckets = new Map[4];
        @SuppressWarnings("unchecked")
        private final Map<String, Integer>[] dirChains = new Map[4];

        StackAccumulator() {
            for (int d = 0; d < 4; d++) {
                dirBuckets[d] = new HashMap<>(16);
                dirChains[d] = new HashMap<>(64);
            }
        }

        synchronized void record(int dir, StackTraceElement[] st) {
            int d = (dir >= 0 && dir < 3) ? dir : 3;
            dirTotal[d]++;
            String bucket = CodeMeasureDiag.classifyStack(st);
            Integer pb = dirBuckets[d].get(bucket);
            dirBuckets[d].put(bucket, pb == null ? 1 : (pb + 1));
            String chain = CodeMeasureDiag.formatStackChain(st);
            Integer pc = dirChains[d].get(chain);
            dirChains[d].put(chain, pc == null ? 1 : (pc + 1));
        }

        synchronized Map<String, Object> toReport() {
            Map<String, Object> out = new LinkedHashMap<>();
            int grandTotal = 0;
            for (int d = 0; d < 4; d++) grandTotal += dirTotal[d];
            out.put("totalSamples", grandTotal);
            Map<String, Object> byDir = new LinkedHashMap<>();
            for (int d = 0; d < 4; d++) {
                if (dirTotal[d] <= 0) continue;
                Map<String, Object> dm = new LinkedHashMap<>();
                dm.put("samples", dirTotal[d]);
                Map<String, Object> bMap = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> e : CodeMeasureDiag.topCounts(dirBuckets[d], 10)) {
                    double pct = (e.getValue() * 100.0) / Math.max(1, dirTotal[d]);
                    bMap.put(e.getKey(), String.format(Locale.ROOT, "%d (%.1f%%)", e.getValue(), pct));
                }
                dm.put("buckets", bMap);
                Map<String, Integer> bRaw = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> e : CodeMeasureDiag.topCounts(dirBuckets[d], 10)) {
                    bRaw.put(e.getKey(), e.getValue());
                }
                dm.put("bucketCounts", bRaw);
                List<String> chains = new ArrayList<>();
                for (Map.Entry<String, Integer> e : CodeMeasureDiag.topCounts(dirChains[d], 15)) {
                    double pct = (e.getValue() * 100.0) / Math.max(1, dirTotal[d]);
                    chains.add(String.format(Locale.ROOT, "%.1f%% (%d) %s", pct, e.getValue(), e.getKey()));
                }
                dm.put("topChains", chains);
                byDir.put(DIR_NAMES[d], dm);
            }
            out.put("byDirection", byDir);
            return out;
        }
    }
}
