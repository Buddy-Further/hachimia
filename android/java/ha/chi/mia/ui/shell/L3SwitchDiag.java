package ha.chi.mia.ui.shell;

import android.os.Build;
import android.view.FrameMetrics;
import android.view.ViewTreeObserver;

import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.widgets.L3DiagCounters;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包 L3 分方向与探针开关对照诊断器（默认关闭，热路径零分配）：
 * - 交错执行探针关/开对照（warmup + r1..r3）以估计探针自身开销；
 * - 探针开启时为每次 L3 切换按 viewGen 记录 submit / commit / 首次真实画出该代内容的帧，
 *   并在 36ms 连切下把未 commit 或未画出即被取代的代明确标为 superseded（未展示），绝不错算给下一帧。
 */
final class L3SwitchDiag {
    static final String PRESET = "l3_diag_comparison";
    static final String LABEL = "L3 分方向诊断（探针关/开）";
    static final String ORIGINAL = "l3_huge_diff_switch";

    static final List<String> STAGES = List.of(
        "l3_diag_warmup_off", "l3_diag_warmup_on",
        "l3_diag_r1_off", "l3_diag_r1_on",
        "l3_diag_r2_on", "l3_diag_r2_off",
        "l3_diag_r3_off", "l3_diag_r3_on"
    );

    static final String[] DIR_NAMES = { "diff", "alt", "base" };

    private final Map<String, Object> stageReports = new LinkedHashMap<>();
    private Tracker activeTracker;
    private String activeStageId;
    private RecyclerView boundRv;
    private ChatAdapter boundAdapter;
    private ViewTreeObserver.OnDrawListener drawListener;
    private boolean hooksArmed;
    private volatile boolean acceptingFm;

    static boolean isDiagStage(String stageId) { return stageId != null && STAGES.contains(stageId); }
    static boolean isProbeOn(String stageId) { return stageId != null && stageId.endsWith("_on"); }

    static int dirForSwap(int swapIndex) {
        int r = swapIndex % 3;
        return r < 0 ? r + 3 : r;
    }

    boolean isAcceptingFrameMetrics() { return acceptingFm; }
    boolean hasReports() { return !stageReports.isEmpty(); }
    Map<String, Object> exportAll() { return new LinkedHashMap<>(stageReports); }

    void beginStage(String stageId, RecyclerView rv, ChatAdapter adapter) {
        abort();
        activeStageId = stageId;
        activeTracker = new Tracker(64);
        boundRv = rv;
        boundAdapter = adapter;
        L3DiagCounters.start(Thread.currentThread());
        adapter.setOnListCommitted(pureTopPrepend -> {
            Tracker t = activeTracker;
            if (t != null && hooksArmed) {
                int dir = t.onCommit(adapter.committedViewGen(), System.nanoTime());
                if (dir >= 0) L3DiagCounters.setActiveContext(dir, t.activeSwapIndex());
            }
        });
        drawListener = () -> {
            Tracker t = activeTracker;
            RecyclerView curRv = boundRv;
            ChatAdapter curAd = boundAdapter;
            if (t != null && hooksArmed && curRv != null && curAd != null) {
                t.onTreeDraw(curAd.committedViewGen(), curRv.hasPendingAdapterUpdates(), System.nanoTime());
            }
        };
        rv.getViewTreeObserver().addOnDrawListener(drawListener);
        hooksArmed = true;
        acceptingFm = true;
    }

    void onSubmit(int swapIndex, long viewGen, int dir, long submitNs) {
        Tracker t = activeTracker;
        if (t != null && hooksArmed) t.onSubmit(swapIndex, viewGen, dir, submitNs);
    }

    /** 60 次切换结束（teardown setBlocks 之前）立刻停用热路径探针，保留短窗口接收末帧 FrameMetrics。 */
    void finishSwaps() {
        if (!hooksArmed) return;
        hooksArmed = false;
        L3DiagCounters.stop();
        detachListeners();
        Tracker t = activeTracker;
        if (t != null) {
            t.finishSwaps();
            t.captureWidgetCounters();
        }
    }

    void recordFrameMetrics(FrameMetrics fm) {
        Tracker t = activeTracker;
        if (t == null || !acceptingFm || Build.VERSION.SDK_INT < 26) return;
        long intended = fm.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP);
        long vsync = fm.getMetric(FrameMetrics.VSYNC_TIMESTAMP);
        long total = fm.getMetric(FrameMetrics.TOTAL_DURATION);
        if (total <= 0L || total > 10_000_000_000L) return;
        long anim = fm.getMetric(FrameMetrics.ANIMATION_DURATION);
        long meas = fm.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION);
        long draw = fm.getMetric(FrameMetrics.DRAW_DURATION);
        long issue = fm.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION);
        long gpu = Build.VERSION.SDK_INT >= 31 ? fm.getMetric(FrameMetrics.GPU_DURATION) : -1L;
        t.onFrameMetrics(intended, vsync, total, anim, meas, draw, issue, gpu);
    }

    void finalizeStage() {
        finishSwaps();
        acceptingFm = false;
        if (activeTracker != null && activeStageId != null) {
            stageReports.put(activeStageId, activeTracker.toReport());
        }
        activeTracker = null;
        activeStageId = null;
    }

    void abort() {
        hooksArmed = false;
        acceptingFm = false;
        L3DiagCounters.stop();
        detachListeners();
        activeTracker = null;
        activeStageId = null;
    }

    private void detachListeners() {
        if (boundAdapter != null) {
            boundAdapter.setOnListCommitted(null);
            boundAdapter = null;
        }
        if (boundRv != null && drawListener != null) {
            ViewTreeObserver vto = boundRv.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnDrawListener(drawListener);
        }
        boundRv = null;
        drawListener = null;
    }

    /** 纯 JVM 可测状态机：追踪每代 submit/commit/firstDraw/superseded 与 FrameMetrics 归因。 */
    static final class Tracker {
        static final class Slot {
            int swapIndex;
            long viewGen;
            int dir;
            long submitNs;
            long commitNs;
            long firstDrawNs;
            boolean supersededBeforeCommit;
            boolean supersededBeforeDraw;
            int extraDraws;
            boolean fmExact;
            double fmTotalMs = -1.0;
            double fmAnimMs = -1.0;
            double fmMeasMs = -1.0;
            double fmDrawMs = -1.0;
            double fmIssueMs = -1.0;
            double fmGpuMs = -1.0;
        }

        private final Slot[] slots;
        private int count;
        private int activeCommittedIdx = -1;
        private int skippedPendingUpdateDraws;
        private int fmExactMatched;
        private int fmApproxMatched;
        private int fmUnmatchedFrames;
        private L3DiagCounters.StageSnap stageSnap;

        Tracker(int capacity) {
            this.slots = new Slot[Math.max(8, capacity)];
            for (int i = 0; i < this.slots.length; i++) this.slots[i] = new Slot();
        }

        void onSubmit(int swapIndex, long viewGen, int dir, long submitNs) {
            for (int i = count - 1; i >= 0; i--) {
                Slot prev = slots[i];
                if (prev.commitNs == 0L && !prev.supersededBeforeCommit) {
                    prev.supersededBeforeCommit = true;
                } else {
                    break;
                }
            }
            if (count >= slots.length) return;
            Slot s = slots[count++];
            s.swapIndex = swapIndex;
            s.viewGen = viewGen;
            s.dir = (dir >= 0 && dir < 3) ? dir : 0;
            s.submitNs = submitNs;
            s.commitNs = 0L;
            s.firstDrawNs = 0L;
            s.supersededBeforeCommit = false;
            s.supersededBeforeDraw = false;
            s.extraDraws = 0;
            s.fmExact = false;
            s.fmTotalMs = -1.0;
            s.fmAnimMs = -1.0;
            s.fmMeasMs = -1.0;
            s.fmDrawMs = -1.0;
            s.fmIssueMs = -1.0;
            s.fmGpuMs = -1.0;
        }

        /** 返回已提交代的方向索引（0..2），若未找到返回 -1。 */
        int onCommit(long committedGen, long commitNs) {
            int idx = findByGen(committedGen);
            if (idx < 0) return -1;
            if (activeCommittedIdx >= 0 && activeCommittedIdx != idx) {
                Slot prev = slots[activeCommittedIdx];
                if (prev.firstDrawNs == 0L) prev.supersededBeforeDraw = true;
            }
            for (int i = idx - 1; i >= 0; i--) {
                Slot older = slots[i];
                if (older.commitNs == 0L && !older.supersededBeforeCommit) {
                    older.supersededBeforeCommit = true;
                }
            }
            Slot cur = slots[idx];
            if (cur.commitNs == 0L) cur.commitNs = commitNs;
            activeCommittedIdx = idx;
            return cur.dir;
        }

        void onTreeDraw(long committedGen, boolean hasPendingAdapterUpdates, long drawNs) {
            if (hasPendingAdapterUpdates) {
                skippedPendingUpdateDraws++;
                return;
            }
            if (activeCommittedIdx < 0) return;
            Slot cur = slots[activeCommittedIdx];
            if (cur.viewGen != committedGen) return;
            if (cur.firstDrawNs == 0L) {
                cur.firstDrawNs = drawNs;
            } else {
                cur.extraDraws++;
            }
        }

        void finishSwaps() {
            for (int i = 0; i < count; i++) {
                Slot s = slots[i];
                if (s.commitNs == 0L) s.supersededBeforeCommit = true;
                else if (s.firstDrawNs == 0L) s.supersededBeforeDraw = true;
            }
        }

        int activeSwapIndex() {
            return activeCommittedIdx >= 0 ? slots[activeCommittedIdx].swapIndex : -1;
        }

        void captureWidgetCounters() {
            int maxIdx = -1;
            for (int i = 0; i < count; i++) if (slots[i].swapIndex > maxIdx) maxIdx = slots[i].swapIndex;
            stageSnap = L3DiagCounters.snapshotStage(maxIdx + 1);
        }

        boolean onFrameMetrics(
            long intendedVsyncNs, long vsyncNs, long totalNs,
            long animNs, long measNs, long drawNs, long issueNs, long gpuNs
        ) {
            long startNs = (intendedVsyncNs > 0L && vsyncNs > 0L)
                ? Math.min(intendedVsyncNs, vsyncNs) : Math.max(intendedVsyncNs, vsyncNs);
            long baseNs = intendedVsyncNs > 0L ? intendedVsyncNs : vsyncNs;
            if (startNs <= 0L || baseNs <= 0L || totalNs <= 0L) return false;
            long endNs = baseNs + totalNs;
            Slot matched = null;
            boolean exact = false;
            for (int i = 0; i < count; i++) {
                Slot s = slots[i];
                if (s.firstDrawNs <= 0L || s.fmTotalMs >= 0.0) continue;
                if (s.firstDrawNs >= startNs && s.firstDrawNs <= endNs) {
                    matched = s; exact = true; break;
                }
            }
            if (matched == null) {
                long tol = 2_000_000L;
                for (int i = 0; i < count; i++) {
                    Slot s = slots[i];
                    if (s.firstDrawNs <= 0L || s.fmTotalMs >= 0.0) continue;
                    if (s.firstDrawNs >= startNs - tol && s.firstDrawNs <= endNs + tol) {
                        matched = s; break;
                    }
                }
            }
            if (matched == null) {
                fmUnmatchedFrames++;
                return false;
            }
            matched.fmTotalMs = totalNs / 1_000_000.0;
            matched.fmAnimMs = animNs / 1_000_000.0;
            matched.fmMeasMs = measNs / 1_000_000.0;
            matched.fmDrawMs = drawNs / 1_000_000.0;
            matched.fmIssueMs = issueNs / 1_000_000.0;
            matched.fmGpuMs = gpuNs >= 0L ? (gpuNs / 1_000_000.0) : -1.0;
            matched.fmExact = exact;
            if (exact) fmExactMatched++; else fmApproxMatched++;
            return true;
        }

        private int findByGen(long gen) {
            for (int i = count - 1; i >= 0; i--) {
                if (slots[i].viewGen == gen) return i;
            }
            return -1;
        }

        int count() { return count; }
        Slot slot(int i) { return slots[i]; }

        Map<String, Object> toReport() {
            Map<String, Object> byDir = new LinkedHashMap<>();
            for (int d = 0; d < 3; d++) {
                byDir.put(DIR_NAMES[d], summarizeDir(d));
            }
            int displayedTotal = 0, fmMatchedTotal = 0, supCommitTotal = 0, supDrawTotal = 0;
            List<Map<String, Object>> timeline = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Slot s = slots[i];
                if (s.firstDrawNs > 0L) displayedTotal++;
                if (s.fmTotalMs >= 0.0) fmMatchedTotal++;
                if (s.supersededBeforeCommit) supCommitTotal++;
                if (s.supersededBeforeDraw) supDrawTotal++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("swap", s.swapIndex);
                row.put("gen", s.viewGen);
                row.put("dir", DIR_NAMES[s.dir]);
                String status = s.firstDrawNs > 0L ? "displayed"
                    : (s.supersededBeforeCommit ? "superseded_before_commit" : "superseded_before_draw");
                row.put("status", status);
                if (s.commitNs > 0L) row.put("submitToCommitMs", r2((s.commitNs - s.submitNs) / 1_000_000.0));
                if (s.firstDrawNs > 0L) {
                    row.put("commitToDrawMs", r2((s.firstDrawNs - s.commitNs) / 1_000_000.0));
                    row.put("submitToDrawMs", r2((s.firstDrawNs - s.submitNs) / 1_000_000.0));
                }
                if (s.fmTotalMs >= 0.0) {
                    row.put("fmExact", s.fmExact);
                    row.put("fmTotalMs", r2(s.fmTotalMs));
                    row.put("fmAnimMs", r2(s.fmAnimMs));
                    row.put("fmMeasMs", r2(s.fmMeasMs));
                    row.put("fmDrawMs", r2(s.fmDrawMs));
                    row.put("fmIssueMs", r2(s.fmIssueMs));
                    if (s.fmGpuMs >= 0.0) row.put("fmGpuMs", r2(s.fmGpuMs));
                }
                if (s.extraDraws > 0) row.put("extraDraws", s.extraDraws);
                if (stageSnap != null) stageSnap.appendSwapFields(row, s.swapIndex);
                timeline.add(row);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("submitted", count);
            out.put("displayed", displayedTotal);
            out.put("supersededBeforeCommit", supCommitTotal);
            out.put("supersededBeforeDraw", supDrawTotal);
            out.put("skippedPendingUpdateDraws", skippedPendingUpdateDraws);
            out.put("fmMatchedDisplayed", fmMatchedTotal);
            out.put("fmExactMatched", fmExactMatched);
            out.put("fmApproxMatched", fmApproxMatched);
            out.put("fmUnmatchedDisplayed", displayedTotal - fmMatchedTotal);
            out.put("fmUnmatchedCallbacks", fmUnmatchedFrames);
            out.put("byDirection", byDir);
            if (stageSnap != null) {
                out.put("unattributedCounters", stageSnap.dirCounters(L3DiagCounters.DIR_OTHER));
                out.put("unattributedTimings", stageSnap.unattributedTimings());
                out.put("totalCounters", stageSnap.totalCounters());
            }
            out.put("timeline", timeline);
            return out;
        }

        private Map<String, Object> summarizeDir(int d) {
            int sub = 0, com = 0, disp = 0, supC = 0, supD = 0, fmCnt = 0;
            double[] s2c = new double[count], c2d = new double[count], s2d = new double[count];
            double[] fmT = new double[count], fmA = new double[count], fmM = new double[count];
            double[] fmDr = new double[count], fmI = new double[count], fmG = new double[count];
            int[] comSwaps = new int[count];
            int nS2c = 0, nC2d = 0, nS2d = 0, nFm = 0, nG = 0;
            for (int i = 0; i < count; i++) {
                Slot s = slots[i];
                if (s.dir != d) continue;
                sub++;
                if (s.commitNs > 0L) { comSwaps[com++] = s.swapIndex; s2c[nS2c++] = (s.commitNs - s.submitNs) / 1_000_000.0; }
                if (s.firstDrawNs > 0L) {
                    disp++;
                    c2d[nC2d++] = (s.firstDrawNs - s.commitNs) / 1_000_000.0;
                    s2d[nS2d++] = (s.firstDrawNs - s.submitNs) / 1_000_000.0;
                }
                if (s.supersededBeforeCommit) supC++;
                if (s.supersededBeforeDraw) supD++;
                if (s.fmTotalMs >= 0.0) {
                    fmCnt++;
                    fmT[nFm] = s.fmTotalMs; fmA[nFm] = s.fmAnimMs; fmM[nFm] = s.fmMeasMs;
                    fmDr[nFm] = s.fmDrawMs; fmI[nFm] = s.fmIssueMs; nFm++;
                    if (s.fmGpuMs >= 0.0) fmG[nG++] = s.fmGpuMs;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("submitted", sub);
            m.put("committed", com);
            m.put("displayed", disp);
            m.put("supersededBeforeCommit", supC);
            m.put("supersededBeforeDraw", supD);
            m.put("submitToCommitMs", stats(s2c, nS2c));
            m.put("commitToDrawMs", stats(c2d, nC2d));
            m.put("submitToDrawMs", stats(s2d, nS2d));
            m.put("fmMatched", fmCnt);
            m.put("firstFrameTotalMs", stats(fmT, nFm));
            m.put("firstFrameAnimMs", stats(fmA, nFm));
            m.put("firstFrameMeasMs", stats(fmM, nFm));
            m.put("firstFrameDrawMs", stats(fmDr, nFm));
            m.put("firstFrameIssueMs", stats(fmI, nFm));
            m.put("firstFrameGpuMs", stats(fmG, nG));
            if (stageSnap != null) {
                m.put("timings", stageSnap.summarizeDirTimings(comSwaps, com));
                m.put("counters", stageSnap.dirCounters(d));
            }
            return m;
        }

        private static Map<String, Object> stats(double[] vals, int n) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", n);
            if (n <= 0) {
                m.put("p50", 0.0); m.put("p95", 0.0); m.put("max", 0.0);
                return m;
            }
            double[] copy = Arrays.copyOf(vals, n);
            Arrays.sort(copy);
            m.put("p50", r2(copy[Math.min(n - 1, (int) Math.floor(n * 0.50))]));
            m.put("p95", r2(copy[Math.min(n - 1, (int) Math.floor(n * 0.95))]));
            m.put("max", r2(copy[n - 1]));
            return m;
        }

        private static double r2(double v) { return Math.round(v * 100.0) / 100.0; }
    }
}
