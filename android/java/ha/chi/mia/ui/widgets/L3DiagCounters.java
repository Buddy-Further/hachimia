package ha.chi.mia.ui.widgets;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 默认关闭的 L3 零分配细粒度计数与按切换子段计时探针（纯 Java，零 Android 依赖）：
 * - 关闭态仅一次 volatile boolean 分支；
 * - 开启态按当前已提交方向桶（0=diff, 1=alt, 2=base, 3=other）与预分配切换槽（0..63, 64=未归因）
 *   在主线程原位累加原始 int[] / long[]，热路径 0 对象分配；
 * - 边缘测宽不逐次打时钟，仅在几何重建 / setText / onDraw 出入口对 edgeCalls 与 edgeNative 取整数差值。
 */
public final class L3DiagCounters {
    public static final int DIR_DIFF = 0;
    public static final int DIR_ALT = 1;
    public static final int DIR_BASE = 2;
    public static final int DIR_OTHER = 3;
    public static final int DIR_COUNT = 4;

    public static final int SRC_BIND = 0;
    public static final int SRC_LAYOUT = 1;
    public static final int SRC_SELECTION = 2;
    public static final int SRC_OTHER = 3;

    public static final int MAX_SWAPS = 64;
    public static final int SLOT_UNATTR = MAX_SWAPS;
    private static final int SLOT_COUNT = MAX_SWAPS + 1;

    public static final int T_SET_TEXT_PRECOMP = 0;
    public static final int T_SET_TEXT_PLAIN = 1;
    public static final int T_REBUILD_GEO = 2;
    public static final int T_CODE_MEASURE = 3;
    public static final int T_TABLE_MEASURE = 4;
    public static final int TIMER_COUNT = 5;

    private static final String[] TIMER_KEYS = {
        "setTextPrecompMs", "setTextPlainMs", "rebuildGeoMs", "codeMeasureMs", "tableMeasureMs"
    };

    private static final int S_SET_PRECOMP_CNT = 0, S_SET_PLAIN_CNT = 1, S_REBUILD_GEO_CNT = 2;
    private static final int S_CODE_MEAS_CNT = 3, S_TABLE_MEAS_CNT = 4, S_EDGE_TOTAL = 5;
    private static final int S_EDGE_IN_REBUILD = 6, S_EDGE_IN_SET_PRECOMP = 7, S_EDGE_IN_SET_PLAIN = 8, S_EDGE_IN_DRAW = 9;
    private static final int S_PRIM_HORIZ = 10, S_GEO_CACHE_HITS = 11, S_GEO_CACHE_MISSES = 12, S_GEO_CACHE_BYPASSED = 13;
    private static final int S_EDGE_ELIGIBLE = 14, S_EDGE_HITS = 15, S_EDGE_NATIVE = 16;
    private static final int S_EDGE_NATIVE_IN_REBUILD = 17, S_EDGE_NATIVE_IN_DRAW = 18;
    private static final int S_CODE_WIDTH_HITS = 19, S_CODE_WIDTH_MISSES = 20, S_CODE_WIDTH_BYPASSED = 21;
    private static final int SWAP_INT_COUNT = 22;

    private static final String[] SWAP_INT_KEYS = {
        "setPrecompCnt", "setPlainCnt", "rebuildGeoCnt", "codeMeasCnt", "tableMeasCnt",
        "edgeTotal", "edgeInRebuild", "edgeInSetPrecomp", "edgeInSetPlain", "edgeInDraw",
        "primHoriz", "geoCacheHits", "geoCacheMisses", "geoCacheBypassed",
        "edgeEligible", "edgeHits", "edgeNative", "edgeNativeInRebuild", "edgeNativeInDraw",
        "codeWidthHits", "codeWidthMisses", "codeWidthBypassed"
    };

    public static volatile boolean enabled;
    private static volatile Thread uiThread;
    private static volatile int activeDir = DIR_OTHER;
    private static volatile int activeSwapSlot = SLOT_UNATTR;
    private static int uiEdgeCallsSeq;
    private static int uiEdgeNativeSeq;

    // 段落格式化 & PrecomputedText
    private static final int M_PARA_FORMAT_CALLS = 0, M_BUILT_CACHE_HITS = 1, M_BUILT_CACHE_MISSES = 2;
    private static final int M_PRECOMPUTED_LOOKUPS = 3, M_PRECOMPUTED_HITS = 4, M_PRECOMPUTED_MISSES = 5;
    // ParagraphTextView setText 路径
    private static final int M_SET_RICH_CALLS = 6, M_SET_TEXT_SKIP_PRECOMP = 7, M_SET_TEXT_SKIP_PLAIN = 8;
    private static final int M_SET_TEXT_PRECOMP = 9, M_SET_TEXT_PARAMS_MISMATCH = 10, M_SET_TEXT_PLAIN = 11;
    // ParagraphTextView 几何重建来源与白算
    private static final int M_REBUILD_BIND = 12, M_REBUILD_LAYOUT = 13, M_REBUILD_LAYOUT_POS_ONLY = 14;
    private static final int M_REBUILD_SELECTION = 15, M_REBUILD_OTHER = 16, M_REBUILD_REAL_GEO = 17;
    private static final int M_REBUILD_WASTED_BEFORE_DRAW = 18, M_REBUILD_WASTED_AFTER_BIND = 19, M_REBUILD_WASTED_AFTER_LAYOUT = 20;
    private static final int M_PARA_DRAWS = 21, M_PRIMARY_HORIZ_CALLS = 22, M_PRIMARY_HORIZ_DUP_OFFSETS = 23, M_SECONDARY_HORIZ_CALLS = 24;
    // CodeBlockView & TableBlockView
    private static final int M_CODE_BIND_CALLS = 25, M_CODE_BOUND_KEY_HITS = 26, M_CODE_SET_TEXT_CALLS = 27;
    private static final int M_CODE_HL_HITS = 28, M_CODE_HL_MISSES = 29, M_CODE_MEASURE_CALLS = 30, M_CODE_LAYOUT_CALLS = 31;
    // CodeEdgeMetricsCache & 子段边宽拆账
    private static final int M_EDGE_CALLS = 32, M_EDGE_ELIGIBLE = 33, M_EDGE_HITS = 34, M_EDGE_MISSES = 35;
    private static final int M_EDGE_BLOCKED_LETTER_SP = 36, M_EDGE_INELIGIBLE_OTHER = 37, M_EDGE_SIG_SWITCHES = 38;
    private static final int M_TABLE_MEASURE_CALLS = 39, M_EDGE_IN_REBUILD = 40, M_EDGE_IN_SET_PRECOMP = 41;
    private static final int M_EDGE_IN_SET_PLAIN = 42, M_EDGE_IN_DRAW = 43;
    // 跨 holder 几何缓存 & 底层测宽 & 代码宽度缓存
    private static final int M_GEO_CACHE_HITS = 44, M_GEO_CACHE_MISSES = 45, M_GEO_CACHE_BYPASSED = 46, M_GEO_CACHE_EVICTIONS = 47;
    private static final int M_EDGE_NATIVE = 48, M_EDGE_NATIVE_IN_REBUILD = 49, M_EDGE_NATIVE_IN_DRAW = 50;
    private static final int M_CODE_WIDTH_HITS = 51, M_CODE_WIDTH_MISSES = 52, M_CODE_WIDTH_BYPASSED = 53;

    private static final int METRIC_COUNT = 54;
    private static final int[][] COUNTS = new int[DIR_COUNT][METRIC_COUNT];
    private static final long[][] SWAP_TIMERS_NS = new long[SLOT_COUNT][TIMER_COUNT];
    private static final int[][] SWAP_INTS = new int[SLOT_COUNT][SWAP_INT_COUNT];

    private static final String[] METRIC_NAMES = {
        "paraFormatCalls", "builtCacheHits", "builtCacheMisses",
        "precomputedLookups", "precomputedHits", "precomputedMisses",
        "setRichCalls", "setTextSkipPrecomp", "setTextSkipPlain",
        "setTextPrecomp", "setTextParamsMismatch", "setTextPlain",
        "rebuildFromBind", "rebuildFromLayout", "rebuildFromLayoutPosOnly",
        "rebuildFromSelection", "rebuildFromOther", "rebuildActualGeoPasses",
        "rebuildWastedBeforeDraw", "rebuildWastedAfterBind", "rebuildWastedAfterLayout",
        "paraDraws", "primaryHorizontalCalls", "primaryHorizontalDupOffsets", "secondaryHorizontalCalls",
        "codeBindCalls", "codeBoundKeyHits", "codeSetTextCalls",
        "codeHlCacheHits", "codeHlCacheMisses", "codeMeasureCalls", "codeLayoutCalls",
        "edgeCalls", "edgeEligible", "edgeCacheHits", "edgeCacheMisses",
        "edgeBlockedByLetterSp", "edgeIneligibleOther", "edgeSigSwitches",
        "tableMeasureCalls", "edgeCallsInRebuild", "edgeCallsInSetTextPrecomp",
        "edgeCallsInSetTextPlain", "edgeCallsInParaDraw",
        "geoCacheHits", "geoCacheMisses", "geoCacheBypassed", "geoCacheEvictions",
        "edgeNativeMeasures", "edgeNativeInRebuild", "edgeNativeInParaDraw",
        "codeWidthHits", "codeWidthMisses", "codeWidthBypassed"
    };

    private L3DiagCounters() {}

    public static void start(Thread mainThread) {
        reset();
        uiThread = mainThread;
        activeDir = DIR_OTHER;
        activeSwapSlot = SLOT_UNATTR;
        enabled = true;
    }

    public static void stop() {
        enabled = false;
        activeDir = DIR_OTHER;
        activeSwapSlot = SLOT_UNATTR;
    }

    public static void setActiveDir(int dir) { setActiveContext(dir, SLOT_UNATTR); }

    public static void setActiveContext(int dir, int swapIndex) {
        activeDir = (dir >= 0 && dir < DIR_COUNT) ? dir : DIR_OTHER;
        activeSwapSlot = (swapIndex >= 0 && swapIndex < MAX_SWAPS) ? swapIndex : SLOT_UNATTR;
        if (CodeMeasureDiag.enabled) CodeMeasureDiag.setActiveContext(activeDir, swapIndex);
    }

    public static void reset() {
        for (int d = 0; d < DIR_COUNT; d++) Arrays.fill(COUNTS[d], 0);
        for (int s = 0; s < SLOT_COUNT; s++) {
            Arrays.fill(SWAP_TIMERS_NS[s], 0L);
            Arrays.fill(SWAP_INTS[s], 0);
        }
        uiEdgeCallsSeq = 0;
        uiEdgeNativeSeq = 0;
    }

    private static int[] rowOrNull() {
        if (!enabled) return null;
        Thread t = uiThread;
        if (t != null && Thread.currentThread() != t) return null;
        return COUNTS[activeDir];
    }

    static int edgeCallsSeq() { return uiEdgeCallsSeq; }
    static int edgeNativeSeq() { return uiEdgeNativeSeq; }

    static void onParaFormat(boolean cacheHit) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_PARA_FORMAT_CALLS]++;
        r[cacheHit ? M_BUILT_CACHE_HITS : M_BUILT_CACHE_MISSES]++;
    }

    static void onPrecomputedLookup(boolean hit) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_PRECOMPUTED_LOOKUPS]++;
        r[hit ? M_PRECOMPUTED_HITS : M_PRECOMPUTED_MISSES]++;
    }

    static void onSetRichSkip(boolean precomputed) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_SET_RICH_CALLS]++;
        r[precomputed ? M_SET_TEXT_SKIP_PRECOMP : M_SET_TEXT_SKIP_PLAIN]++;
    }

    static void onSetRichSetText(boolean usedPrecomputed, boolean paramsMismatch) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_SET_RICH_CALLS]++;
        if (usedPrecomputed) {
            r[M_SET_TEXT_PRECOMP]++;
        } else {
            r[M_SET_TEXT_PLAIN]++;
            if (paramsMismatch) r[M_SET_TEXT_PARAMS_MISMATCH]++;
        }
    }

    static void onSetTextDone(boolean precomputed, long elapsedNs, int edgeDelta) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        SWAP_TIMERS_NS[slot][precomputed ? T_SET_TEXT_PRECOMP : T_SET_TEXT_PLAIN] += Math.max(0L, elapsedNs);
        SWAP_INTS[slot][precomputed ? S_SET_PRECOMP_CNT : S_SET_PLAIN_CNT]++;
        if (edgeDelta > 0) {
            r[precomputed ? M_EDGE_IN_SET_PRECOMP : M_EDGE_IN_SET_PLAIN] += edgeDelta;
            SWAP_INTS[slot][precomputed ? S_EDGE_IN_SET_PRECOMP : S_EDGE_IN_SET_PLAIN] += edgeDelta;
        }
    }

    static void onParaRebuild(int src, boolean posOnly, boolean realGeo, boolean prevUndrawn, int prevSrc) {
        int[] r = rowOrNull();
        if (r == null) return;
        if (src == SRC_BIND) r[M_REBUILD_BIND]++;
        else if (src == SRC_LAYOUT) {
            r[M_REBUILD_LAYOUT]++;
            if (posOnly) r[M_REBUILD_LAYOUT_POS_ONLY]++;
        } else if (src == SRC_SELECTION) r[M_REBUILD_SELECTION]++;
        else r[M_REBUILD_OTHER]++;
        if (realGeo) {
            r[M_REBUILD_REAL_GEO]++;
            if (prevUndrawn) {
                r[M_REBUILD_WASTED_BEFORE_DRAW]++;
                if (prevSrc == SRC_BIND) r[M_REBUILD_WASTED_AFTER_BIND]++;
                else if (prevSrc == SRC_LAYOUT) r[M_REBUILD_WASTED_AFTER_LAYOUT]++;
            }
        }
    }

    static void onRebuildGeoDone(long elapsedNs, int edgeDelta, int nativeDelta, boolean realGeo) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        SWAP_TIMERS_NS[slot][T_REBUILD_GEO] += Math.max(0L, elapsedNs);
        if (realGeo) SWAP_INTS[slot][S_REBUILD_GEO_CNT]++;
        if (edgeDelta > 0) {
            r[M_EDGE_IN_REBUILD] += edgeDelta;
            SWAP_INTS[slot][S_EDGE_IN_REBUILD] += edgeDelta;
        }
        if (nativeDelta > 0) {
            r[M_EDGE_NATIVE_IN_REBUILD] += nativeDelta;
            SWAP_INTS[slot][S_EDGE_NATIVE_IN_REBUILD] += nativeDelta;
        }
    }

    static void onParaDraw() {
        int[] r = rowOrNull();
        if (r != null) r[M_PARA_DRAWS]++;
    }

    static void onParaDrawEdgeDelta(int edgeDelta, int nativeDelta) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        if (edgeDelta > 0) {
            r[M_EDGE_IN_DRAW] += edgeDelta;
            SWAP_INTS[slot][S_EDGE_IN_DRAW] += edgeDelta;
        }
        if (nativeDelta > 0) {
            r[M_EDGE_NATIVE_IN_DRAW] += nativeDelta;
            SWAP_INTS[slot][S_EDGE_NATIVE_IN_DRAW] += nativeDelta;
        }
    }

    static void onPrimaryHorizontal(boolean dupOffset) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_PRIMARY_HORIZ_CALLS]++;
        SWAP_INTS[activeSwapSlot][S_PRIM_HORIZ]++;
        if (dupOffset) r[M_PRIMARY_HORIZ_DUP_OFFSETS]++;
    }

    static void onGeoCacheLookup(boolean hit, boolean bypassed) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        if (bypassed) {
            r[M_GEO_CACHE_BYPASSED]++;
            SWAP_INTS[slot][S_GEO_CACHE_BYPASSED]++;
        } else if (hit) {
            r[M_GEO_CACHE_HITS]++;
            SWAP_INTS[slot][S_GEO_CACHE_HITS]++;
        } else {
            r[M_GEO_CACHE_MISSES]++;
            SWAP_INTS[slot][S_GEO_CACHE_MISSES]++;
        }
    }

    static void onGeoCacheEvict(int evicted) {
        int[] r = rowOrNull();
        if (r != null && evicted > 0) r[M_GEO_CACHE_EVICTIONS] += evicted;
    }

    static void onSecondaryHorizontal() {
        int[] r = rowOrNull();
        if (r != null) r[M_SECONDARY_HORIZ_CALLS]++;
    }

    static void onCodeBind(boolean boundKeyHit) {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_CODE_BIND_CALLS]++;
        r[boundKeyHit ? M_CODE_BOUND_KEY_HITS : M_CODE_SET_TEXT_CALLS]++;
    }

    static void onCodeHl(boolean hit) {
        int[] r = rowOrNull();
        if (r != null) r[hit ? M_CODE_HL_HITS : M_CODE_HL_MISSES]++;
    }

    static void onCodeMeasure() { onCodeMeasure(0L); }

    static void onCodeMeasure(long elapsedNs) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        r[M_CODE_MEASURE_CALLS]++;
        SWAP_INTS[slot][S_CODE_MEAS_CNT]++;
        SWAP_TIMERS_NS[slot][T_CODE_MEASURE] += Math.max(0L, elapsedNs);
    }

    static void onCodeLayout() {
        int[] r = rowOrNull();
        if (r != null) r[M_CODE_LAYOUT_CALLS]++;
    }

    static void onCodeWidthHit() {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_CODE_WIDTH_HITS]++;
        SWAP_INTS[activeSwapSlot][S_CODE_WIDTH_HITS]++;
    }

    static void onCodeWidthMiss() {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_CODE_WIDTH_MISSES]++;
        SWAP_INTS[activeSwapSlot][S_CODE_WIDTH_MISSES]++;
    }

    static void onCodeWidthBypass() {
        int[] r = rowOrNull();
        if (r == null) return;
        r[M_CODE_WIDTH_BYPASSED]++;
        SWAP_INTS[activeSwapSlot][S_CODE_WIDTH_BYPASSED]++;
    }

    static void onTableMeasure(long elapsedNs) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        r[M_TABLE_MEASURE_CALLS]++;
        SWAP_INTS[slot][S_TABLE_MEAS_CNT]++;
        SWAP_TIMERS_NS[slot][T_TABLE_MEASURE] += Math.max(0L, elapsedNs);
    }

    static void onEdgeMeasure(
        boolean eligible, boolean hit, boolean blockedByLetterSp,
        boolean otherIneligible, boolean sigSwitch, boolean nativeMeasured
    ) {
        int[] r = rowOrNull();
        if (r == null) return;
        int slot = activeSwapSlot;
        uiEdgeCallsSeq++;
        SWAP_INTS[slot][S_EDGE_TOTAL]++;
        r[M_EDGE_CALLS]++;
        if (eligible) {
            r[M_EDGE_ELIGIBLE]++;
            SWAP_INTS[slot][S_EDGE_ELIGIBLE]++;
            if (hit) {
                r[M_EDGE_HITS]++;
                SWAP_INTS[slot][S_EDGE_HITS]++;
            } else {
                r[M_EDGE_MISSES]++;
            }
            if (sigSwitch) r[M_EDGE_SIG_SWITCHES]++;
        } else if (blockedByLetterSp) {
            r[M_EDGE_BLOCKED_LETTER_SP]++;
        } else if (otherIneligible) {
            r[M_EDGE_INELIGIBLE_OTHER]++;
        }
        if (nativeMeasured) {
            uiEdgeNativeSeq++;
            r[M_EDGE_NATIVE]++;
            SWAP_INTS[slot][S_EDGE_NATIVE]++;
        }
    }

    /** 仅用于纯 JVM 单测校验子段计时与边宽差值记录（不暴露给生产路径）。 */
    public static void recordTimingForTest(int timerId, long elapsedNs, int edgeCallsTotal, int edgeInBucket) {
        int[] r = rowOrNull();
        if (r == null || timerId < 0 || timerId >= TIMER_COUNT) return;
        int slot = activeSwapSlot;
        if (edgeCallsTotal > 0) {
            uiEdgeCallsSeq += edgeCallsTotal;
            r[M_EDGE_CALLS] += edgeCallsTotal;
            SWAP_INTS[slot][S_EDGE_TOTAL] += edgeCallsTotal;
        }
        if (timerId == T_SET_TEXT_PRECOMP) onSetTextDone(true, elapsedNs, edgeInBucket);
        else if (timerId == T_SET_TEXT_PLAIN) onSetTextDone(false, elapsedNs, edgeInBucket);
        else if (timerId == T_REBUILD_GEO) onRebuildGeoDone(elapsedNs, edgeInBucket, edgeInBucket, true);
        else if (timerId == T_CODE_MEASURE) onCodeMeasure(elapsedNs);
        else if (timerId == T_TABLE_MEASURE) onTableMeasure(elapsedNs);
    }

    public static Map<String, Object> snapshotDir(int dir) {
        Map<String, Object> out = new LinkedHashMap<>();
        int d = (dir >= 0 && dir < DIR_COUNT) ? dir : DIR_OTHER;
        int[] row = COUNTS[d];
        for (int m = 0; m < METRIC_COUNT; m++) out.put(METRIC_NAMES[m], row[m]);
        return out;
    }

    public static Map<String, Object> snapshotTotal() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int m = 0; m < METRIC_COUNT; m++) {
            int sum = 0;
            for (int d = 0; d < DIR_COUNT; d++) sum += COUNTS[d][m];
            out.put(METRIC_NAMES[m], sum);
        }
        return out;
    }

    public static StageSnap snapshotStage(int swapCount) {
        int n = Math.max(0, Math.min(MAX_SWAPS, swapCount));
        int[][] dc = new int[DIR_COUNT][];
        for (int d = 0; d < DIR_COUNT; d++) dc[d] = Arrays.copyOf(COUNTS[d], METRIC_COUNT);
        long[][] st = new long[n][];
        int[][] si = new int[n][];
        for (int i = 0; i < n; i++) {
            st[i] = Arrays.copyOf(SWAP_TIMERS_NS[i], TIMER_COUNT);
            si[i] = Arrays.copyOf(SWAP_INTS[i], SWAP_INT_COUNT);
        }
        return new StageSnap(
            dc, st, si,
            Arrays.copyOf(SWAP_TIMERS_NS[SLOT_UNATTR], TIMER_COUNT),
            Arrays.copyOf(SWAP_INTS[SLOT_UNATTR], SWAP_INT_COUNT)
        );
    }

    /** 单阶段冻结快照：供多阶段报告序列化按 swapIndex 与方向导出子段耗时与边宽归因。 */
    public static final class StageSnap {
        private final int[][] dirCounts;
        private final long[][] swapTimersNs;
        private final int[][] swapInts;
        private final long[] unattrTimersNs;
        private final int[] unattrInts;

        StageSnap(int[][] dc, long[][] st, int[][] si, long[] ut, int[] ui) {
            this.dirCounts = dc;
            this.swapTimersNs = st;
            this.swapInts = si;
            this.unattrTimersNs = ut;
            this.unattrInts = ui;
        }

        public Map<String, Object> dirCounters(int dir) {
            Map<String, Object> out = new LinkedHashMap<>();
            int d = (dir >= 0 && dir < DIR_COUNT) ? dir : DIR_OTHER;
            int[] row = dirCounts[d];
            for (int m = 0; m < METRIC_COUNT; m++) out.put(METRIC_NAMES[m], row[m]);
            return out;
        }

        public Map<String, Object> totalCounters() {
            Map<String, Object> out = new LinkedHashMap<>();
            for (int m = 0; m < METRIC_COUNT; m++) {
                int sum = 0;
                for (int d = 0; d < DIR_COUNT; d++) sum += dirCounts[d][m];
                out.put(METRIC_NAMES[m], sum);
            }
            return out;
        }

        public Map<String, Object> unattributedTimings() {
            Map<String, Object> out = new LinkedHashMap<>();
            long sumNs = 0L;
            for (int t = 0; t < TIMER_COUNT; t++) {
                out.put(TIMER_KEYS[t], r3(unattrTimersNs[t] / 1_000_000.0));
                sumNs += unattrTimersNs[t];
            }
            out.put("timedSumMs", r3(sumNs / 1_000_000.0));
            out.put("edgeTotal", unattrInts[S_EDGE_TOTAL]);
            out.put("edgeInRebuild", unattrInts[S_EDGE_IN_REBUILD]);
            out.put("edgeNative", unattrInts[S_EDGE_NATIVE]);
            return out;
        }

        public void appendSwapFields(Map<String, Object> row, int swapIndex) {
            if (swapIndex < 0 || swapIndex >= swapTimersNs.length) return;
            long[] tn = swapTimersNs[swapIndex];
            int[] sc = swapInts[swapIndex];
            long sumNs = 0L;
            for (int t = 0; t < TIMER_COUNT; t++) {
                row.put(TIMER_KEYS[t], r3(tn[t] / 1_000_000.0));
                sumNs += tn[t];
            }
            row.put("timedSumMs", r3(sumNs / 1_000_000.0));
            for (int i = 0; i < SWAP_INT_COUNT; i++) row.put(SWAP_INT_KEYS[i], sc[i]);
        }

        public Map<String, Object> summarizeDirTimings(int[] swapIndices, int n) {
            Map<String, Object> out = new LinkedHashMap<>();
            double[] buf = new double[Math.max(1, n)];
            for (int t = 0; t < TIMER_COUNT; t++) {
                int cnt = 0;
                for (int i = 0; i < n; i++) {
                    int si = swapIndices[i];
                    if (si >= 0 && si < swapTimersNs.length) buf[cnt++] = swapTimersNs[si][t] / 1_000_000.0;
                }
                out.put(TIMER_KEYS[t], stats(buf, cnt));
            }
            int cntSum = 0;
            for (int i = 0; i < n; i++) {
                int si = swapIndices[i];
                if (si >= 0 && si < swapTimersNs.length) {
                    long s = 0L;
                    for (int t = 0; t < TIMER_COUNT; t++) s += swapTimersNs[si][t];
                    buf[cntSum++] = s / 1_000_000.0;
                }
            }
            out.put("timedSumMs", stats(buf, cntSum));
            return out;
        }

        private static Map<String, Object> stats(double[] vals, int n) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", n);
            if (n <= 0) {
                m.put("p50", 0.0); m.put("p95", 0.0); m.put("max", 0.0); m.put("mean", 0.0);
                return m;
            }
            double[] copy = Arrays.copyOf(vals, n);
            double sum = 0.0;
            for (int i = 0; i < n; i++) sum += copy[i];
            Arrays.sort(copy);
            m.put("p50", r3(copy[Math.min(n - 1, (int) Math.floor(n * 0.50))]));
            m.put("p95", r3(copy[Math.min(n - 1, (int) Math.floor(n * 0.95))]));
            m.put("max", r3(copy[n - 1]));
            m.put("mean", r3(sum / n));
            return m;
        }

        private static double r3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    }
}
