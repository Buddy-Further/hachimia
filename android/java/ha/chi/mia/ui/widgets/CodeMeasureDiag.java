package ha.chi.mia.ui.widgets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包 B0 阶段 CodeBlockView 绑定与测量细粒度诊断探针（默认关闭，热路径零分配）：
 * - 按每次切换记录代码块绑定（holder 身份、前驱块 ID、原文/显示字符与行数、boundKey/HL_CACHE 命中、setText 耗时与 Layout 状态）；
 * - 按每次 CodeTextView.onMeasure 记录 MeasureSpec 模式/尺寸、耗时、测量结果与 Layout 是否重建；
 * - 提供纯 JVM 可测的系统栈分类器，在独立栈剖析阶段把 onMeasure 内样本准确拆分为固有宽度计算与断行/排版。
 */
public final class CodeMeasureDiag {
    public static final int MODE_UNSPECIFIED = 0;
    public static final int MODE_EXACTLY = 1;
    public static final int MODE_AT_MOST = 2;

    public static final String BUCKET_DESIRED_WIDTH = "desired_width";
    public static final String BUCKET_BORING_CHECK = "boring_check";
    public static final String BUCKET_LINE_BREAKER = "static_layout_linebreaker";
    public static final String BUCKET_STATIC_SHAPING = "static_layout_shaping";
    public static final String BUCKET_STATIC_OTHER = "static_layout_other";
    public static final String BUCKET_ONMEASURE_OTHER = "textview_onmeasure_other";
    public static final String BUCKET_OTHER = "other";

    private static final int MAX_EVENTS = 256;
    private static final String[] DIR_NAMES = { "diff", "alt", "base", "other" };

    public static volatile boolean enabled;
    public static volatile boolean stackSampleActive;
    public static volatile boolean inCodeMeasure;
    public static volatile int inCodeMeasureDir = L3DiagCounters.DIR_OTHER;

    private static volatile Thread uiThread;
    private static int activeDir = L3DiagCounters.DIR_OTHER;
    private static int activeSwap = -1;

    private static int bindCount;
    private static int bindOverflow;
    private static final int[] bSwap = new int[MAX_EVENTS];
    private static final int[] bDir = new int[MAX_EVENTS];
    private static final int[] bHolderId = new int[MAX_EVENTS];
    private static final String[] bBlockId = new String[MAX_EVENTS];
    private static final String[] bPrevBlockId = new String[MAX_EVENTS];
    private static final int[] bRawChars = new int[MAX_EVENTS];
    private static final int[] bRawLines = new int[MAX_EVENTS];
    private static final int[] bRawTokens = new int[MAX_EVENTS];
    private static final boolean[] bExpanded = new boolean[MAX_EVENTS];
    private static final boolean[] bBoundKeyHit = new boolean[MAX_EVENTS];
    private static final int[] bDispChars = new int[MAX_EVENTS];
    private static final int[] bDispLines = new int[MAX_EVENTS];
    private static final int[] bDispTokens = new int[MAX_EVENTS];
    private static final boolean[] bTruncated = new boolean[MAX_EVENTS];
    private static final boolean[] bHlHit = new boolean[MAX_EVENTS];
    private static final boolean[] bSetTextCalled = new boolean[MAX_EVENTS];
    private static final boolean[] bTextRefSame = new boolean[MAX_EVENTS];
    private static final boolean[] bLayoutBefore = new boolean[MAX_EVENTS];
    private static final boolean[] bLayoutAfter = new boolean[MAX_EVENTS];
    private static final long[] bSliceNs = new long[MAX_EVENTS];
    private static final long[] bHlNs = new long[MAX_EVENTS];
    private static final long[] bSetTextNs = new long[MAX_EVENTS];

    private static int measCount;
    private static int measOverflow;
    private static final int[] mSwap = new int[MAX_EVENTS];
    private static final int[] mDir = new int[MAX_EVENTS];
    private static final int[] mHolderId = new int[MAX_EVENTS];
    private static final String[] mBlockId = new String[MAX_EVENTS];
    private static final int[] mWMode = new int[MAX_EVENTS];
    private static final int[] mWSize = new int[MAX_EVENTS];
    private static final int[] mHMode = new int[MAX_EVENTS];
    private static final int[] mHSize = new int[MAX_EVENTS];
    private static final int[] mLayoutBeforeId = new int[MAX_EVENTS];
    private static final int[] mLayoutAfterId = new int[MAX_EVENTS];
    private static final boolean[] mLayoutRebuilt = new boolean[MAX_EVENTS];
    private static final String[] mLayoutClass = new String[MAX_EVENTS];
    private static final int[] mLayoutWidth = new int[MAX_EVENTS];
    private static final int[] mLayoutLines = new int[MAX_EVENTS];
    private static final int[] mMeasW = new int[MAX_EVENTS];
    private static final int[] mMeasH = new int[MAX_EVENTS];
    private static final int[] mTextChars = new int[MAX_EVENTS];
    private static final long[] mDurNs = new long[MAX_EVENTS];

    private static final int[] hostMeasureByDir = new int[4];
    private static final int[] scrollMeasureByDir = new int[4];

    private CodeMeasureDiag() {}

    public static void start(Thread ui) {
        uiThread = ui;
        activeDir = L3DiagCounters.DIR_OTHER;
        activeSwap = -1;
        bindCount = 0;
        bindOverflow = 0;
        measCount = 0;
        measOverflow = 0;
        Arrays.fill(bBlockId, null);
        Arrays.fill(bPrevBlockId, null);
        Arrays.fill(mBlockId, null);
        Arrays.fill(mLayoutClass, null);
        Arrays.fill(hostMeasureByDir, 0);
        Arrays.fill(scrollMeasureByDir, 0);
        inCodeMeasure = false;
        inCodeMeasureDir = L3DiagCounters.DIR_OTHER;
        enabled = true;
    }

    public static void stop() {
        enabled = false;
        stackSampleActive = false;
        inCodeMeasure = false;
        inCodeMeasureDir = L3DiagCounters.DIR_OTHER;
        activeDir = L3DiagCounters.DIR_OTHER;
        activeSwap = -1;
    }

    public static void setActiveContext(int dir, int swapIndex) {
        activeDir = (dir >= 0 && dir < 3) ? dir : L3DiagCounters.DIR_OTHER;
        activeSwap = swapIndex;
    }

    private static boolean onUi() {
        return enabled && Thread.currentThread() == uiThread;
    }

    public static void onHostMeasure() {
        if (!onUi()) return;
        hostMeasureByDir[activeDir]++;
    }

    public static void onScrollMeasure() {
        if (!onUi()) return;
        scrollMeasureByDir[activeDir]++;
    }

    public static void enterCodeMeasure() {
        if (stackSampleActive && Thread.currentThread() == uiThread) {
            inCodeMeasureDir = activeDir;
            inCodeMeasure = true;
        }
    }

    public static void exitCodeMeasure() {
        if (inCodeMeasure && Thread.currentThread() == uiThread) {
            inCodeMeasure = false;
        }
    }

    public static void recordBind(
        int holderId, String blockId, String prevBlockId,
        int rawChars, int rawLines, int rawTokens, boolean expanded, boolean boundKeyHit,
        int dispChars, int dispLines, int dispTokens, boolean truncated,
        boolean hlHit, boolean setTextCalled, boolean textRefSame,
        boolean layoutBefore, boolean layoutAfter,
        long sliceNs, long hlNs, long setTextNs
    ) {
        if (!onUi()) return;
        int i = bindCount;
        if (i >= MAX_EVENTS) { bindOverflow++; return; }
        bindCount = i + 1;
        bSwap[i] = activeSwap;
        bDir[i] = activeDir;
        bHolderId[i] = holderId;
        bBlockId[i] = blockId;
        bPrevBlockId[i] = prevBlockId;
        bRawChars[i] = rawChars;
        bRawLines[i] = rawLines;
        bRawTokens[i] = rawTokens;
        bExpanded[i] = expanded;
        bBoundKeyHit[i] = boundKeyHit;
        bDispChars[i] = dispChars;
        bDispLines[i] = dispLines;
        bDispTokens[i] = dispTokens;
        bTruncated[i] = truncated;
        bHlHit[i] = hlHit;
        bSetTextCalled[i] = setTextCalled;
        bTextRefSame[i] = textRefSame;
        bLayoutBefore[i] = layoutBefore;
        bLayoutAfter[i] = layoutAfter;
        bSliceNs[i] = sliceNs;
        bHlNs[i] = hlNs;
        bSetTextNs[i] = setTextNs;
    }

    public static void recordMeasure(
        int holderId, String blockId,
        int wMode, int wSize, int hMode, int hSize,
        int layoutBeforeId, int layoutAfterId, String layoutClass,
        int layoutWidth, int layoutLines,
        int measW, int measH, int textChars, long durNs
    ) {
        if (!onUi()) return;
        int i = measCount;
        if (i >= MAX_EVENTS) { measOverflow++; return; }
        measCount = i + 1;
        mSwap[i] = activeSwap;
        mDir[i] = activeDir;
        mHolderId[i] = holderId;
        mBlockId[i] = blockId;
        mWMode[i] = wMode;
        mWSize[i] = wSize;
        mHMode[i] = hMode;
        mHSize[i] = hSize;
        mLayoutBeforeId[i] = layoutBeforeId;
        mLayoutAfterId[i] = layoutAfterId;
        mLayoutRebuilt[i] = (layoutAfterId != 0 && layoutAfterId != layoutBeforeId);
        mLayoutClass[i] = layoutClass != null ? layoutClass : "null";
        mLayoutWidth[i] = layoutWidth;
        mLayoutLines[i] = layoutLines;
        mMeasW[i] = measW;
        mMeasH[i] = measH;
        mTextChars[i] = textChars;
        mDurNs[i] = durNs;
    }

    public static String modeName(int mode) {
        return switch (mode) {
            case MODE_EXACTLY -> "EXACTLY";
            case MODE_AT_MOST -> "AT_MOST";
            default -> "UNSPECIFIED";
        };
    }

    /** 纯 JVM 可测系统栈分类器：区分固有宽度计算（getDesiredWidth / isBoring）与 StaticLayout 整形 / 断行。 */
    public static String classifyStack(StackTraceElement[] st) {
        if (st == null || st.length == 0) return BUCKET_OTHER;
        boolean hasBoring = false;
        boolean hasLineBreaker = false;
        boolean hasShaping = false;
        boolean hasStaticOrMake = false;
        boolean hasOnMeasure = false;
        for (StackTraceElement e : st) {
            if (e == null) continue;
            String cn = e.getClassName();
            String mn = e.getMethodName();
            if ("android.text.Layout".equals(cn)
                && (mn.startsWith("getDesiredWidth") || "getDesiredWidthForLine".equals(mn))) {
                return BUCKET_DESIRED_WIDTH;
            }
            if ("android.text.BoringLayout".equals(cn) && "isBoring".equals(mn)) {
                hasBoring = true;
            }
            if (cn.startsWith("android.graphics.text.LineBreaker") || mn.contains("ComputeLineBreaks")) {
                hasLineBreaker = true;
            }
            if (cn.startsWith("android.text.MeasuredParagraph")
                || cn.startsWith("android.graphics.text.MeasuredText")
                || cn.startsWith("android.text.TextLine")
                || "android.graphics.Paint".equals(cn)) {
                hasShaping = true;
            }
            if (cn.startsWith("android.text.StaticLayout")
                || ("android.widget.TextView".equals(cn)
                    && ("makeNewLayout".equals(mn) || "makeSingleLayout".equals(mn) || "assumeLayout".equals(mn)))) {
                hasStaticOrMake = true;
            }
            if ("android.widget.TextView".equals(cn) && "onMeasure".equals(mn)) {
                hasOnMeasure = true;
            }
        }
        if (hasBoring) return BUCKET_BORING_CHECK;
        if (hasLineBreaker) return BUCKET_LINE_BREAKER;
        if (hasShaping && (hasStaticOrMake || hasOnMeasure)) return BUCKET_STATIC_SHAPING;
        if (hasStaticOrMake) return BUCKET_STATIC_OTHER;
        if (hasOnMeasure) return BUCKET_ONMEASURE_OTHER;
        return BUCKET_OTHER;
    }

    /** 输出叶帧 + 关键 framework/app 调用链（供离线审计栈分类准确度）。 */
    public static String formatStackChain(StackTraceElement[] st) {
        if (st == null || st.length == 0) return "(empty)";
        StringBuilder sb = new StringBuilder(160);
        int added = 0;
        for (int i = 0; i < st.length && added < 6; i++) {
            StackTraceElement e = st[i];
            if (e == null) continue;
            String cn = e.getClassName();
            boolean keep = (i == 0)
                || cn.startsWith("android.text.")
                || cn.startsWith("android.graphics.text.")
                || "android.graphics.Paint".equals(cn)
                || "android.widget.TextView".equals(cn)
                || (cn.startsWith("ha.chi.mia.") && !cn.contains("CodeMeasureDiag"));
            if (!keep) continue;
            if (added > 0) sb.append(" <- ");
            int dot = cn.lastIndexOf('.');
            sb.append(dot >= 0 ? cn.substring(dot + 1) : cn).append('.').append(e.getMethodName());
            added++;
            if (cn.startsWith("ha.chi.mia.")) break;
        }
        return sb.length() == 0 ? "(empty)" : sb.toString();
    }

    public static Map<String, Object> snapshotToMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bindCount", bindCount);
        out.put("bindOverflow", bindOverflow);
        out.put("measureCount", measCount);
        out.put("measureOverflow", measOverflow);

        Map<String, Object> hostM = new LinkedHashMap<>();
        Map<String, Object> scrollM = new LinkedHashMap<>();
        for (int d = 0; d < 4; d++) {
            hostM.put(DIR_NAMES[d], hostMeasureByDir[d]);
            scrollM.put(DIR_NAMES[d], scrollMeasureByDir[d]);
        }
        out.put("hostOnMeasureByDir", hostM);
        out.put("scrollOnMeasureByDir", scrollM);

        Map<String, Object> byDir = new LinkedHashMap<>();
        for (int d = 0; d < 3; d++) {
            byDir.put(DIR_NAMES[d], summarizeDir(d));
        }
        out.put("byDirection", byDir);

        List<Map<String, Object>> binds = new ArrayList<>(bindCount);
        for (int i = 0; i < bindCount; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("swap", bSwap[i]);
            r.put("dir", DIR_NAMES[bDir[i]]);
            r.put("holderId", bHolderId[i]);
            r.put("blockId", bBlockId[i]);
            r.put("prevBlockId", bPrevBlockId[i]);
            r.put("rawChars", bRawChars[i]);
            r.put("rawLines", bRawLines[i]);
            r.put("rawTokens", bRawTokens[i]);
            r.put("expanded", bExpanded[i]);
            r.put("boundKeyHit", bBoundKeyHit[i]);
            r.put("dispChars", bDispChars[i]);
            r.put("dispLines", bDispLines[i]);
            r.put("dispTokens", bDispTokens[i]);
            r.put("truncated", bTruncated[i]);
            r.put("hlHit", bHlHit[i]);
            r.put("setTextCalled", bSetTextCalled[i]);
            r.put("textRefSame", bTextRefSame[i]);
            r.put("layoutBefore", bLayoutBefore[i]);
            r.put("layoutAfter", bLayoutAfter[i]);
            r.put("sliceMs", r3(bSliceNs[i] / 1_000_000.0));
            r.put("hlMs", r3(bHlNs[i] / 1_000_000.0));
            r.put("setTextMs", r3(bSetTextNs[i] / 1_000_000.0));
            binds.add(r);
        }
        out.put("binds", binds);

        List<Map<String, Object>> measures = new ArrayList<>(measCount);
        for (int i = 0; i < measCount; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("swap", mSwap[i]);
            r.put("dir", DIR_NAMES[mDir[i]]);
            r.put("holderId", mHolderId[i]);
            r.put("blockId", mBlockId[i]);
            r.put("wMode", modeName(mWMode[i]));
            r.put("wSize", mWSize[i]);
            r.put("hMode", modeName(mHMode[i]));
            r.put("hSize", mHSize[i]);
            r.put("layoutBeforeId", mLayoutBeforeId[i]);
            r.put("layoutAfterId", mLayoutAfterId[i]);
            r.put("layoutRebuilt", mLayoutRebuilt[i]);
            r.put("layoutClass", mLayoutClass[i]);
            r.put("layoutWidth", mLayoutWidth[i]);
            r.put("layoutLines", mLayoutLines[i]);
            r.put("measW", mMeasW[i]);
            r.put("measH", mMeasH[i]);
            r.put("textChars", mTextChars[i]);
            r.put("durMs", r3(mDurNs[i] / 1_000_000.0));
            measures.add(r);
        }
        out.put("measures", measures);
        return out;
    }

    private static Map<String, Object> summarizeDir(int dir) {
        int bCnt = 0, bKeyHit = 0, bSetText = 0, bHlHitCnt = 0, bRefSame = 0;
        double[] sliceArr = new double[bindCount];
        double[] hlArr = new double[bindCount];
        double[] setArr = new double[bindCount];
        int lastDispChars = 0, lastDispLines = 0, lastDispTokens = 0, lastRawChars = 0, lastRawLines = 0;
        for (int i = 0; i < bindCount; i++) {
            if (bDir[i] != dir) continue;
            sliceArr[bCnt] = bSliceNs[i] / 1_000_000.0;
            hlArr[bCnt] = bHlNs[i] / 1_000_000.0;
            setArr[bCnt] = bSetTextNs[i] / 1_000_000.0;
            bCnt++;
            if (bBoundKeyHit[i]) bKeyHit++;
            if (bSetTextCalled[i]) bSetText++;
            if (bHlHit[i]) bHlHitCnt++;
            if (bTextRefSame[i]) bRefSame++;
            lastDispChars = bDispChars[i];
            lastDispLines = bDispLines[i];
            lastDispTokens = bDispTokens[i];
            lastRawChars = bRawChars[i];
            lastRawLines = bRawLines[i];
        }

        int mCnt = 0, mRebuilt = 0, mLayoutNullBefore = 0;
        double[] durArr = new double[measCount];
        Map<String, Integer> specDist = new LinkedHashMap<>();
        for (int i = 0; i < measCount; i++) {
            if (mDir[i] != dir) continue;
            durArr[mCnt++] = mDurNs[i] / 1_000_000.0;
            if (mLayoutRebuilt[i]) mRebuilt++;
            if (mLayoutBeforeId[i] == 0) mLayoutNullBefore++;
            String sk = modeName(mWMode[i]) + "(" + mWSize[i] + ")x" + modeName(mHMode[i]) + "(" + mHSize[i] + ")";
            Integer prev = specDist.get(sk);
            specDist.put(sk, prev == null ? 1 : (prev + 1));
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("binds", bCnt);
        m.put("boundKeyHits", bKeyHit);
        m.put("setTextCalls", bSetText);
        m.put("hlCacheHits", bHlHitCnt);
        m.put("textRefSame", bRefSame);
        m.put("rawChars", lastRawChars);
        m.put("rawLines", lastRawLines);
        m.put("dispChars", lastDispChars);
        m.put("dispLines", lastDispLines);
        m.put("dispTokens", lastDispTokens);
        m.put("sliceMs", stats(sliceArr, bCnt));
        m.put("hlMs", stats(hlArr, bCnt));
        m.put("setTextMs", stats(setArr, bCnt));
        m.put("measures", mCnt);
        m.put("layoutNullBefore", mLayoutNullBefore);
        m.put("layoutRebuilt", mRebuilt);
        m.put("measureMs", stats(durArr, mCnt));
        m.put("specDistribution", specDist);
        return m;
    }

    public static List<Map.Entry<String, Integer>> topCounts(Map<String, Integer> counts, int limit) {
        if (counts == null || counts.isEmpty()) return List.of();
        List<Map.Entry<String, Integer>> list = new ArrayList<>(counts.entrySet());
        list.sort(Comparator.comparingInt((Map.Entry<String, Integer> e) -> e.getValue()).reversed());
        return list.subList(0, Math.min(limit, list.size()));
    }

    private static Map<String, Object> stats(double[] arr, int n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", n);
        if (n <= 0) {
            m.put("p50", 0.0); m.put("p95", 0.0); m.put("max", 0.0); m.put("mean", 0.0);
            return m;
        }
        double[] copy = Arrays.copyOf(arr, n);
        Arrays.sort(copy);
        double sum = 0.0;
        for (double v : copy) sum += v;
        m.put("p50", r3(copy[Math.min(n - 1, (int) Math.floor((n - 1) * 0.50))]));
        m.put("p95", r3(copy[Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1)]));
        m.put("max", r3(copy[n - 1]));
        m.put("mean", r3(sum / n));
        return m;
    }

    private static double r3(double v) { return Math.round(v * 1000.0) / 1000.0; }
}
