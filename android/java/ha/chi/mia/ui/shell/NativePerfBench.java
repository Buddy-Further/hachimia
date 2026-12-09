package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SpinRingDrawable;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.widgets.EdgeFadeOverlay;
import ha.chi.mia.ui.widgets.LivenessDotsView;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 仅 dev 包真机全链路流畅度与混沌压测引擎：
 * - 集成 ChaosBlackbox（mmap 遗言 + 250ms 熔断器 + 主线程火焰采样）与 10 阶段 FrameMetrics；
 * - 支持单关处决、标准基线、削峰档 (L1-L4)、毁灭档 (L7-L10)、全开炼狱模式 + 固定 Seed 100% 复现；
 * - 落盘 perf-report.json 与 chaos-ticket.md，结束后弹出可视化战报与一键复制 AI 手术刀工单。
 */
final class NativePerfBench {
    static final String PRESET_STANDARD = "standard";
    static final String PRESET_PEAK = "peak_l1_l4";
    static final String PRESET_CHAOS = "chaos_l7_l10";
    static final String PRESET_HELL = "hell_all";

    private static volatile boolean running;

    private NativePerfBench() {}

    static void runBenchmark(Activity act, NativeTheme initTheme) {
        runPreset(act, initTheme, PRESET_STANDARD, System.currentTimeMillis() & 0x7FFFFFFFL);
    }

    static void runPreset(Activity act, NativeTheme initTheme, String preset, long seed) {
        List<String> stages = stagesForPreset(preset);
        runStages(act, initTheme, presetLabel(preset), stages, seed);
    }

    static void runSingle(Activity act, NativeTheme initTheme, String stageId, long seed) {
        runStages(act, initTheme, "单关处决: " + stageId, List.of(stageId), seed);
    }

    static List<String> stagesForPreset(String preset) {
        List<String> special = GeoCacheComparison.presetStagesOrNull(preset);
        if (special != null) return special;
        return switch (preset) {
            case PRESET_PEAK -> List.of("l1_stream_chaos", "l2_ansi_code_waterfall", "l3_huge_diff_switch", "l4_layout_theme_shred");
            case PRESET_CHAOS -> List.of("l7_byte_split_poison", "l8_multitouch_2mb_binder", "l9_trim_memory_recovery", "l10_freeze_avalanche");
            case PRESET_HELL -> List.of(
                "cold_scroll_dense", "dense_pills_scroll", "tool_group_expand_50", "tool_group_expand_200", "tool_group_collapse",
                "l1_stream_chaos", "l2_ansi_code_waterfall", "l3_huge_diff_switch", "l4_layout_theme_shred",
                "l7_byte_split_poison", "l8_multitouch_2mb_binder", "l9_trim_memory_recovery", "l10_freeze_avalanche", "idle_zero_redraw"
            );
            default -> List.of(
                "cold_scroll_dense", "dense_pills_scroll", "tool_group_expand_50", "tool_group_expand_200",
                "tool_group_collapse", "l1_stream_chaos", "l4_layout_theme_shred", "idle_zero_redraw"
            );
        };
    }

    private static String presetLabel(String preset) {
        String special = GeoCacheComparison.presetLabelOrNull(preset);
        if (special != null) return special;
        return switch (preset) {
            case PRESET_PEAK -> "削峰档 (L1-L4)";
            case PRESET_CHAOS -> "毁灭档 (L7-L10)";
            case PRESET_HELL -> "全开炼狱模式 (14 关)";
            default -> "标准全套流畅度压测 (8 关)";
        };
    }

    private static void runStages(Activity act, NativeTheme initTheme, String presetName, List<String> stages, long seed) {
        if (act == null || initTheme == null || !NativeTheme.isDevBuild()) return;
        if (running) {
            Toast.makeText(act, "压测正在运行中，请等待本轮结束…", Toast.LENGTH_SHORT).show();
            return;
        }
        running = true;
        new BenchSession(act, initTheme, presetName, stages, seed).start();
    }

    private static final class BenchSession implements ChaosStressStages.Host {
        private final Activity act;
        private final NativeTheme initTheme;
        private final String presetName;
        private final List<String> stages;
        private final long seed;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final Set<String> expandedGroups = new HashSet<>();
        private final List<ChaosMetrics.Bucket> results = new ArrayList<>();

        private Dialog dialog;
        private FrameLayout root;
        private RecyclerView rv;
        private LinearLayoutManager lm;
        private ChatAdapter adapter;
        private EdgeFadeOverlay edgeFade;
        private Store<ChatState> store;
        private TextView banner;
        private List<UiBlock> baseBlocks;
        private ChaosBlackbox blackbox;
        private Window.OnFrameMetricsAvailableListener metricsListener;
        private volatile ChaosMetrics.Bucket activeBucket;
        private final IdleFrameProbe idleProbe = new IdleFrameProbe();
        private final L3SwitchDiag l3Diag = new L3SwitchDiag();
        private final GeoCacheComparison geoComp = new GeoCacheComparison();

        private long seq = 1L;
        private long viewGen = 1L;
        private float refreshHz = 120f;
        private double basePssMb;
        private int stageIdx;
        private boolean finished;

        BenchSession(Activity act, NativeTheme theme, String presetName, List<String> stages, long seed) {
            this.act = act;
            this.initTheme = theme;
            this.presetName = presetName;
            this.stages = stages;
            this.seed = seed;
        }

        void start() {
            try {
                LivenessDotsView.setOverlayPaused(true);
                SpinRingDrawable.setOverlayPaused(true);
                blackbox = new ChaosBlackbox(act, seed, reason -> {
                    if (!finished) {
                        if (activeBucket != null) finishBucket(activeBucket, reason);
                        exportAndFinish();
                    }
                });
                blackbox.start();
                if (act.getWindowManager() != null && act.getWindowManager().getDefaultDisplay() != null) {
                    refreshHz = act.getWindowManager().getDefaultDisplay().getRefreshRate();
                }

                dialog = new Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar);
                dialog.setCancelable(false);
                root = new FrameLayout(act) {
                    @Override protected void onDetachedFromWindow() { idleProbe.stop(false); l3Diag.abort(); geoComp.restoreDefaultMode(); super.onDetachedFromWindow(); }
                    @Override public void requestLayout() { idleProbe.rootLayoutRequest(this); super.requestLayout(); }
                    @Override public void onDescendantInvalidated(View child, View target) {
                        super.onDescendantInvalidated(child, target);
                        idleProbe.descendant(target);
                    }
                };
                root.setBackgroundColor(initTheme.bg);

                rv = new RecyclerView(act);
                rv.setOverScrollMode(RecyclerView.OVER_SCROLL_NEVER);
                lm = new LinearLayoutManager(act);
                lm.setInitialPrefetchItemCount(8);
                rv.setLayoutManager(lm);
                rv.setHasFixedSize(true);
                rv.setItemViewCacheSize(16);
                rv.setItemAnimator(null);
                ChatAdapter.configurePool(rv.getRecycledViewPool());
                root.addView(rv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                edgeFade = EdgeFadeOverlay.installOn(root, rv, initTheme);
                RichTextFormatter.warmMetricsFromTheme(act, initTheme);
                baseBlocks = ChaosFixtures.buildDenseConversation(14, seed);
                RichTextFormatter.prewarmBlocks(baseBlocks, initTheme);

                store = new Store<>(NativePerfBenchFixtures.stateOf(seq++, baseBlocks, false, expandedGroups), ui::post);
                adapter = new ChatAdapter(initTheme, NativePerfBenchFixtures.makeCallbacks(expandedGroups), null, null, true);
                rv.setAdapter(adapter);
                adapter.attachStore(store);

                banner = new TextView(act);
                banner.setTextColor(initTheme.fg);
                banner.setBackgroundColor(initTheme.tokens.bg2);
                banner.setPadding(initTheme.dp(12), initTheme.dp(6), initTheme.dp(12), initTheme.dp(6));
                banner.setText("Chaos Bench · Seed " + seed + " · 预热中…");
                root.addView(banner, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL));

                dialog.setContentView(root);
                Window w = dialog.getWindow();
                if (w != null) {
                    DisplayMetrics dm = act.getResources().getDisplayMetrics();
                    w.setLayout(dm.widthPixels, dm.heightPixels);
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
                }
                ThemeDialogHelper.showZeroAnim(dialog, null);
                attachFrameMetrics();
                ui.postDelayed(() -> {
                    basePssMb = blackbox.latestPssMb();
                    runNextStage();
                }, 420L);
            } catch (Throwable t) {
                cleanupOnly("压测启动失败: " + t.getMessage());
            }
        }

        private void attachFrameMetrics() {
            Window w = dialog != null ? dialog.getWindow() : null;
            if (w == null || Build.VERSION.SDK_INT < 24) return;
            metricsListener = (window, fm, dropCount) -> {
                ChaosMetrics.Bucket b = activeBucket;
                if (b != null) b.recordFrame(fm);
                if (l3Diag.isAcceptingFrameMetrics()) l3Diag.recordFrameMetrics(fm);
            };
            w.addOnFrameMetricsAvailableListener(metricsListener, ui);
        }

        private void runNextStage() {
            if (finished || blackbox.isTripped()) { exportAndFinish(); return; }
            if (stageIdx >= stages.size()) { exportAndFinish(); return; }
            String sid = stages.get(stageIdx++);
            ChaosStressStages.runStage(this, sid, () -> ui.postDelayed(this::runNextStage, 140L));
        }

        @Override public Activity act() { return act; }
        @Override public Handler ui() { return ui; }
        @Override public NativeTheme theme() { return initTheme; }
        @Override public FrameLayout root() { return root; }
        @Override public RecyclerView rv() { return rv; }
        @Override public LinearLayoutManager lm() { return lm; }
        @Override public ChatAdapter adapter() { return adapter; }
        @Override public EdgeFadeOverlay edgeFade() { return edgeFade; }
        @Override public Store<ChatState> store() { return store; }
        @Override public Set<String> expandedGroups() { return expandedGroups; }
        @Override public List<UiBlock> baseBlocks() { return baseBlocks; }
        @Override public long seed() { return seed; }
        @Override public boolean isStopped() { return finished || blackbox.isTripped(); }
        @Override public long nextSeq() { return seq++; }
        @Override public long nextViewGen() { return ++viewGen; }
        @Override public long currentViewGen() { return viewGen; }
        @Override public ChaosBlackbox blackbox() { return blackbox; }

        @Override
        public void applyTheme(NativeTheme next) {
            if (next == null) return;
            RichTextFormatter.warmMetricsFromTheme(act, next);
            root.setBackgroundColor(next.bg);
            adapter.updateTheme(next);
            if (edgeFade != null) edgeFade.applyTheme(next);
        }

        @Override
        public void setBannerVisible(boolean visible) {
            int vis = visible ? View.VISIBLE : View.GONE;
            if (banner != null && banner.getVisibility() != vis) banner.setVisibility(vis);
        }

        @Override public IdleFrameProbe idleProbe() { return idleProbe; }
        @Override public L3SwitchDiag l3Diag() { return l3Diag; }
        @Override public GeoCacheComparison geoComp() { return geoComp; }

        @Override
        public ChaosMetrics.Bucket begin(String id, String label) {
            boolean isIdle = "idle_zero_redraw".equals(id);
            if (!isIdle) {
                setBannerVisible(true);
                banner.setText(String.format(Locale.ROOT, "[%d/%d] %s (Seed %d)", stageIdx, stages.size(), label, seed));
            }
            ChaosMetrics.Bucket b = new ChaosMetrics.Bucket(id, label);
            b.viewsBefore = NativePerfBenchFixtures.countViews(root);
            double curPss = blackbox.latestPssMb();
            b.pssBeforeMb = curPss;
            b.pssPeakMb = curPss;
            b.heapBeforeMb = ChaosBlackbox.readHeapUsedMb();
            blackbox.setStage(id);
            blackbox.setFlameEnabled(!isIdle);
            activeBucket = b;
            return b;
        }

        @Override
        public void end(ChaosMetrics.Bucket b, Runnable next) {
            if (activeBucket == b) finishBucket(b, blackbox.tripReason());
            if (!finished) next.run();
        }

        @Override
        public void endWithGc(ChaosMetrics.Bucket b, Runnable next) {
            if (activeBucket != b) { if (!finished) next.run(); return; }
            activeBucket = null;
            blackbox.setFlameEnabled(false);
            b.viewsAfter = NativePerfBenchFixtures.countViews(root);
            b.fallbacks = NativePerfBenchFixtures.countTrippedFallbacks(root);
            b.topHotspots = blackbox.topHotspots(3);
            System.gc();
            ui.postDelayed(() -> {
                if (finished) return;
                double curPss = blackbox.latestPssMb();
                b.pssAfterMb = curPss;
                b.pssPeakMb = Math.max(b.pssPeakMb, Math.max(curPss, blackbox.peakPssMb()));
                b.heapAfterMb = ChaosBlackbox.readHeapUsedMb();
                b.poisons = blackbox.snapshotPoisons();
                b.evaluate(refreshHz, blackbox.tripReason());
                results.add(b);
                next.run();
            }, 240L);
        }

        private void finishBucket(ChaosMetrics.Bucket b, String trip) {
            activeBucket = null;
            blackbox.setFlameEnabled(false);
            b.viewsAfter = NativePerfBenchFixtures.countViews(root);
            double curPss = blackbox.latestPssMb();
            b.pssAfterMb = curPss;
            b.pssPeakMb = Math.max(b.pssPeakMb, Math.max(curPss, blackbox.peakPssMb()));
            b.heapAfterMb = ChaosBlackbox.readHeapUsedMb();
            b.fallbacks = NativePerfBenchFixtures.countTrippedFallbacks(root);
            b.topHotspots = blackbox.topHotspots(3);
            b.poisons = blackbox.snapshotPoisons();
            b.evaluate(refreshHz, trip);
            results.add(b);
        }

        private void exportAndFinish() {
            if (finished) return;
            finished = true;
            idleProbe.stop(false); l3Diag.abort(); geoComp.restoreDefaultMode();
            activeBucket = null;
            double endPssMb = blackbox.latestPssMb();
            if (basePssMb <= 0.0) basePssMb = endPssMb;
            double peakPssMb = Math.max(blackbox.peakPssMb(), endPssMb);
            float peakTempC = blackbox.peakTempC();
            String trip = blackbox.tripReason();
            List<String> poisons = blackbox.snapshotPoisons();
            blackbox.stopClean();
            boolean debuggable = ChaosBlackbox.isAppDebuggable(act);

            String ticket = ChaosMetrics.formatAiTicket(
                presetName, seed, debuggable, refreshHz, basePssMb, peakPssMb, endPssMb, peakTempC, trip, results, poisons);

            String outDir = "";
            try {
                NativeParityIo io = NativeParityIo.open(act);
                outDir = io.displayLocation();
                DisplayMetrics dm = act.getResources().getDisplayMetrics();
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("preset", presetName);
                meta.put("seed", seed);
                meta.put("debuggable", debuggable);
                meta.put("skin", initTheme.skin);
                meta.put("dark", initTheme.dark);
                meta.put("refreshHz", Math.round(refreshHz * 10.0) / 10.0);
                meta.put("windowPx", dm.widthPixels + "x" + dm.heightPixels);
                meta.put("density", NativeParityIo.round2(dm.density));
                meta.put("peakTempC", Math.round(peakTempC * 10.0) / 10.0);
                meta.put("timestampMs", System.currentTimeMillis());

                int redCnt = 0, yellowCnt = 0, totalFb = 0;
                Map<String, Object> scMap = new LinkedHashMap<>();
                for (ChaosMetrics.Bucket b : results) {
                    if (ChaosMetrics.GRADE_RED.equals(b.grade)) redCnt++;
                    else if (ChaosMetrics.GRADE_YELLOW.equals(b.grade)) yellowCnt++;
                    totalFb += b.fallbacks;
                    scMap.put(b.id, b.toMap(refreshHz));
                }
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("totalStages", results.size());
                summary.put("redCount", redCnt);
                summary.put("yellowCount", yellowCnt);
                summary.put("totalFallbacks", totalFb);
                summary.put("pssBaseMb", Math.round(basePssMb * 10.0) / 10.0);
                summary.put("pssPeakMb", Math.round(peakPssMb * 10.0) / 10.0);
                summary.put("pssEndMb", Math.round(endPssMb * 10.0) / 10.0);
                summary.put("circuitTrip", trip);
                summary.put("outDir", outDir);

                Map<String, Object> report = new LinkedHashMap<>();
                report.put("meta", meta);
                report.put("summary", summary);
                report.put("scenarios", scMap);
                if (idleProbe.armedEver()) report.put("idleFrameTrace", idleProbe.report());
                if (l3Diag.hasReports()) report.put("l3SwitchDiag", l3Diag.exportAll());
                geoComp.exportInto(report);

                byte[] data = (JsonWriter.stringify(report) + "\n").getBytes(StandardCharsets.UTF_8);
                io.writeBytes("perf-report.json", "application/json", data);
                if (idleProbe.armedEver()) io.writeBytes("idle-requests-" + meta.get("timestampMs") + ".json", "application/json", data);
                GeoCacheComparison.writePresetReports(presetName, meta.get("timestampMs"), io, data);
                io.writeBytes("chaos-ticket.md", "text/markdown", ticket.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
                /* 导出失败不阻碍界面弹窗展示战报 */
            }

            dismissBenchWindow();
            final String finalOutDir = outDir;
            ChaosConsoleUi.recordLastRun(presetName, seed, refreshHz, results, ticket, finalOutDir);
            ui.post(() -> ChaosConsoleUi.showResultDialog(act, initTheme, presetName, seed, refreshHz, results, ticket, finalOutDir));
        }

        private void cleanupOnly(String toastMsg) {
            finished = true;
            idleProbe.stop(false); l3Diag.abort(); geoComp.restoreDefaultMode();
            activeBucket = null;
            if (blackbox != null) blackbox.stopClean();
            dismissBenchWindow();
            if (toastMsg != null && !toastMsg.isEmpty()) Toast.makeText(act, toastMsg, Toast.LENGTH_LONG).show();
        }

        private void dismissBenchWindow() {
            running = false;
            LivenessDotsView.setOverlayPaused(false);
            SpinRingDrawable.setOverlayPaused(false);
            try {
                Window w = dialog != null ? dialog.getWindow() : null;
                if (w != null && metricsListener != null && Build.VERSION.SDK_INT >= 24) {
                    w.removeOnFrameMetricsAvailableListener(metricsListener);
                }
            } catch (Throwable ignored) {
                /* 窗口销毁忽略监听移除异常 */
            }
            if (adapter != null) adapter.detachStore();
            try {
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
            } catch (Throwable ignored) {
                /* 窗口关闭忽略分离异常 */
            }
        }
    }
}
