package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.FrameMetrics;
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
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.widgets.EdgeFadeOverlay;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 仅 dev 包真机硬件逐帧流畅度压测器（基于 Android Window.OnFrameMetricsAvailableListener）：
 * - 在真机真实 120Hz/144Hz 窗口上自动执行 5 项日常高频压测场景并记录每帧分阶段纳秒耗时；
 * - 导出 perf-report.json 到 /sdcard/hachimia/parity/ 或 /sdcard/Download/hachimia-parity/，
 *   配合 scripts/native-perf-probe.mjs compare 量化对比每次优化前后的真实帧率收益。
 */
final class NativePerfBench {
    private static boolean running;

    private NativePerfBench() {}

    static void runBenchmark(Activity act, NativeTheme initTheme) {
        if (act == null || initTheme == null || !NativeTheme.isDevBuild()) return;
        if (running) {
            Toast.makeText(act, "流畅度压测正在运行中…", Toast.LENGTH_SHORT).show();
            return;
        }
        running = true;
        new BenchSession(act, initTheme).start();
    }

    private static final class FrameBucket {
        final List<Double> totals = new ArrayList<>(180);
        double peakMeasure, peakDraw, peakSync, peakIssue, peakAnim;
        int over8ms, over16ms;
        int viewsBefore, viewsAfter, fallbacks;

        void record(FrameMetrics fm) {
            double tot = fm.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0;
            if (tot <= 0.0 || tot > 5000.0) return;
            totals.add(tot);
            if (tot > 8.33) over8ms++;
            if (tot > 16.67) over16ms++;
            peakMeasure = Math.max(peakMeasure, fm.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000.0);
            peakDraw = Math.max(peakDraw, fm.getMetric(FrameMetrics.DRAW_DURATION) / 1_000_000.0);
            peakSync = Math.max(peakSync, fm.getMetric(FrameMetrics.SYNC_DURATION) / 1_000_000.0);
            peakIssue = Math.max(peakIssue, fm.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) / 1_000_000.0);
            peakAnim = Math.max(peakAnim, fm.getMetric(FrameMetrics.ANIMATION_DURATION) / 1_000_000.0);
        }

        Map<String, Object> toMap() {
            List<Double> sorted = new ArrayList<>(totals);
            Collections.sort(sorted);
            int n = sorted.size();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("frames", n);
            m.put("p50Ms", round2(pct(sorted, 0.50)));
            m.put("p90Ms", round2(pct(sorted, 0.90)));
            m.put("p95Ms", round2(pct(sorted, 0.95)));
            m.put("p99Ms", round2(pct(sorted, 0.99)));
            m.put("maxMs", round2(n == 0 ? 0.0 : sorted.get(n - 1)));
            m.put("over8ms", over8ms);
            m.put("over16ms", over16ms);
            m.put("peakMeasureMs", round2(peakMeasure));
            m.put("peakDrawMs", round2(peakDraw));
            m.put("peakSyncMs", round2(peakSync));
            m.put("peakIssueMs", round2(peakIssue));
            m.put("peakAnimMs", round2(peakAnim));
            m.put("viewsBefore", viewsBefore);
            m.put("viewsAfter", viewsAfter);
            m.put("fallbacks", fallbacks);
            return m;
        }

        private static double pct(List<Double> sorted, double p) {
            if (sorted.isEmpty()) return 0.0;
            int idx = Math.min(sorted.size() - 1, (int) Math.floor(sorted.size() * p));
            return sorted.get(idx);
        }

        private static double round2(double v) {
            return Math.round(v * 100.0) / 100.0;
        }
    }

    private static final class BenchSession {
        private final Activity act;
        private final NativeTheme theme;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final Set<String> expandedGroups = new HashSet<>();
        private final Map<String, Map<String, Object>> scenarioResults = new LinkedHashMap<>();

        private Dialog dialog;
        private FrameLayout root;
        private RecyclerView rv;
        private LinearLayoutManager lm;
        private ChatAdapter adapter;
        private EdgeFadeOverlay edgeFade;
        private Store<ChatState> store;
        private TextView banner;
        private SessionDrawerView drawer;
        private List<UiBlock> baseBlocks;
        private long seq = 1L;
        private int totalFallbacks;

        private volatile FrameBucket activeBucket;
        private Window.OnFrameMetricsAvailableListener metricsListener;
        private boolean finished;

        BenchSession(Activity act, NativeTheme theme) {
            this.act = act;
            this.theme = theme;
        }

        void start() {
            try {
                dialog = new Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar);
                dialog.setCancelable(false);
                root = new FrameLayout(act);
                root.setBackgroundColor(theme.bg);

                rv = new RecyclerView(act);
                lm = new LinearLayoutManager(act);
                lm.setInitialPrefetchItemCount(8);
                rv.setLayoutManager(lm);
                rv.setHasFixedSize(true);
                rv.setItemViewCacheSize(16);
                rv.setItemAnimator(null);
                ChatAdapter.configurePool(rv.getRecycledViewPool());
                root.addView(rv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                edgeFade = EdgeFadeOverlay.installOn(root, rv, theme);
                baseBlocks = NativePerfBenchFixtures.buildDenseConversation();
                RichTextFormatter.prewarmBlocks(baseBlocks, theme);

                store = new Store<>(NativePerfBenchFixtures.stateOf(seq++, baseBlocks, false, expandedGroups), ui::post);
                adapter = new ChatAdapter(theme, NativePerfBenchFixtures.makeCallbacks(expandedGroups),
                    null, null, true);
                rv.setAdapter(adapter);
                adapter.attachStore(store);

                banner = new TextView(act);
                banner.setTextColor(theme.fg);
                banner.setBackgroundColor(theme.tokens.bg2);
                banner.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
                banner.setText("Dev Bench · 准备中…");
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
                ui.postDelayed(this::runScenario1Scroll, 350L);
            } catch (Throwable t) {
                cleanupAndReport("启动失败: " + t.getMessage());
            }
        }

        private void attachFrameMetrics() {
            Window w = dialog != null ? dialog.getWindow() : null;
            if (w == null || Build.VERSION.SDK_INT < 24) return;
            metricsListener = (window, fm, dropCount) -> {
                FrameBucket b = activeBucket;
                if (b != null) b.record(fm);
            };
            w.addOnFrameMetricsAvailableListener(metricsListener, ui);
        }

        private FrameBucket beginScenario(String title) {
            banner.setText("Dev Bench · " + title);
            FrameBucket b = new FrameBucket();
            b.viewsBefore = NativePerfBenchFixtures.countViews(root);
            activeBucket = b;
            return b;
        }

        private void endScenario(String key, FrameBucket b) {
            activeBucket = null;
            b.viewsAfter = NativePerfBenchFixtures.countViews(root);
            b.fallbacks = NativePerfBenchFixtures.countTrippedFallbacks(root);
            totalFallbacks += b.fallbacks;
            scenarioResults.put(key, b.toMap());
        }

        private void runScenario1Scroll() {
            if (finished) return;
            rv.scrollToPosition(Math.max(0, adapter.getItemCount() - 1));
            FrameBucket bucket = beginScenario("1/5 高密度长对话连续滚动");
            final int totalFrames = 96;
            final int stepPx = theme.dp(56);
            final int[] frame = { 0 };
            Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
                @Override public void doFrame(long frameTimeNanos) {
                    if (finished) return;
                    int f = frame[0]++;
                    if (f >= totalFrames) {
                        endScenario("cold_scroll_dense", bucket);
                        ui.postDelayed(BenchSession.this::runScenario2ExpandToolGroup, 160L);
                        return;
                    }
                    int dir = (f < 48) ? -1 : 1;
                    rv.scrollBy(0, dir * stepPx);
                    Choreographer.getInstance().postFrameCallback(this);
                }
            });
        }

        private void runScenario2ExpandToolGroup() {
            if (finished) return;
            int tgPos = -1;
            for (int i = 0; i < baseBlocks.size(); i++) {
                if (NativePerfBenchFixtures.HUGE_TG_ID.equals(baseBlocks.get(i).blockId())) { tgPos = i; break; }
            }
            if (tgPos >= 0) lm.scrollToPositionWithOffset(tgPos, theme.dp(48));
            ui.postDelayed(() -> {
                if (finished) return;
                FrameBucket expandB = beginScenario("2/5 展开 50 步超大工具组");
                expandedGroups.add(NativePerfBenchFixtures.HUGE_TG_ID);
                adapter.notifyBlockUpdated(NativePerfBenchFixtures.HUGE_TG_ID);
                ui.postDelayed(() -> {
                    if (finished) return;
                    rv.scrollBy(0, theme.dp(120));
                    ui.postDelayed(() -> {
                        endScenario("tool_group_expand_50", expandB);
                        FrameBucket collapseB = beginScenario("2b/5 折叠 50 步工具组回收 View");
                        expandedGroups.remove(NativePerfBenchFixtures.HUGE_TG_ID);
                        adapter.notifyBlockUpdated(NativePerfBenchFixtures.HUGE_TG_ID);
                        ui.postDelayed(() -> {
                            endScenario("tool_group_collapse_50", collapseB);
                            runScenario3Streaming();
                        }, 180L);
                    }, 180L);
                }, 140L);
            }, 160L);
        }

        private void runScenario3Streaming() {
            if (finished) return;
            rv.scrollToPosition(Math.max(0, adapter.getItemCount() - 1));
            FrameBucket bucket = beginScenario("3/5 高频流式吐字 60Hz");
            final int totalTicks = 40;
            final int[] tick = { 0 };
            final StringBuilder paraBuf = new StringBuilder("流式实时输出验证：");
            final StringBuilder codeBuf = new StringBuilder("function streamStep() {\n");
            final Runnable step = new Runnable() {
                @Override public void run() {
                    if (finished) return;
                    int t = tick[0]++;
                    if (t >= totalTicks) {
                        endScenario("streaming_60hz", bucket);
                        ui.postDelayed(BenchSession.this::runScenario4ThemeAndDrawer, 160L);
                        return;
                    }
                    paraBuf.append("第").append(t).append("帧增量文本校验流畅度与零重排。");
                    codeBuf.append("  const v").append(t).append(" = ").append(t * 3).append(";\n");
                    List<UiBlock> next = new ArrayList<>(baseBlocks.size() + 2);
                    next.addAll(baseBlocks);
                    next.add(new ParagraphBlock("b-stream-p", "bm-stream", "assistant", "body", 0, 0, "", false,
                        paraBuf.toString(), List.of()));
                    next.add(new CodeBlock("b-stream-c", "bm-stream", "assistant", "js",
                        codeBuf.toString(), List.of(), true, t + 1, true));
                    store.setState(NativePerfBenchFixtures.stateOf(seq++, next, true, expandedGroups));
                    rv.scrollToPosition(Math.max(0, adapter.getItemCount() - 1));
                    ui.postDelayed(this, 24L);
                }
            };
            ui.post(step);
        }

        private void runScenario4ThemeAndDrawer() {
            if (finished) return;
            FrameBucket bucket = beginScenario("4/5 主题切换与 60 会话抽屉滚动");
            NativeTheme alt = NativeTheme.create(act, theme.preset, !theme.dark);
            adapter.updateTheme(alt);
            if (edgeFade != null) edgeFade.applyTheme(alt);
            drawer = new SessionDrawerView(act, alt, "hachimia dev", null);
            drawer.setSessions(NativePerfBenchFixtures.buildDrawerSessions(60), 60, "");
            drawer.setActiveSessionId("bs-0");
            root.addView(drawer, new FrameLayout.LayoutParams(theme.dp(300), ViewGroup.LayoutParams.MATCH_PARENT));
            ui.postDelayed(() -> {
                if (finished) return;
                adapter.updateTheme(theme);
                if (edgeFade != null) edgeFade.applyTheme(theme);
                root.removeView(drawer);
                drawer.destroy();
                drawer = null;
                ui.postDelayed(() -> {
                    endScenario("drawer_and_theme", bucket);
                    runScenario5IdleZeroRedraw();
                }, 160L);
            }, 260L);
        }

        private void runScenario5IdleZeroRedraw() {
            if (finished) return;
            store.setState(NativePerfBenchFixtures.stateOf(seq++, baseBlocks, false, expandedGroups));
            banner.setVisibility(View.GONE);
            ui.postDelayed(() -> {
                if (finished) return;
                FrameBucket bucket = new FrameBucket();
                bucket.viewsBefore = NativePerfBenchFixtures.countViews(root);
                activeBucket = bucket;
                ui.postDelayed(() -> {
                    endScenario("idle_zero_redraw", bucket);
                    exportAndFinish();
                }, 1200L);
            }, 250L);
        }

        private void exportAndFinish() {
            try {
                NativeParityIo io = NativeParityIo.open(act);
                DisplayMetrics dm = act.getResources().getDisplayMetrics();
                float hz = act.getWindowManager().getDefaultDisplay() != null
                    ? act.getWindowManager().getDefaultDisplay().getRefreshRate() : 60f;
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("skin", theme.skin);
                meta.put("dark", theme.dark);
                meta.put("refreshHz", Math.round(hz * 10.0) / 10.0);
                meta.put("windowPx", dm.widthPixels + "x" + dm.heightPixels);
                meta.put("density", NativeParityIo.round2(dm.density));
                meta.put("timestampMs", System.currentTimeMillis());

                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("totalFallbacks", totalFallbacks);
                summary.put("outDir", io.displayLocation());

                Map<String, Object> report = new LinkedHashMap<>();
                report.put("meta", meta);
                report.put("summary", summary);
                report.put("scenarios", scenarioResults);

                byte[] bytes = (JsonWriter.stringify(report) + "\n").getBytes(StandardCharsets.UTF_8);
                io.writeBytes("perf-report.json", "application/json", bytes);

                Map<String, Object> s1 = scenarioResults.get("cold_scroll_dense");
                Map<String, Object> s5 = scenarioResults.get("idle_zero_redraw");
                String msg = String.format(Locale.ROOT,
                    "压测完成 → %s/perf-report.json\n滚动 p95=%sms | 静置=%s帧 | 降级=%d",
                    io.displayLocation(),
                    s1 != null ? s1.get("p95Ms") : "?",
                    s5 != null ? s5.get("frames") : "?",
                    totalFallbacks);
                cleanupAndReport(msg);
            } catch (Throwable t) {
                cleanupAndReport("压测导出失败: " + t.getMessage());
            }
        }

        private void cleanupAndReport(String toastMsg) {
            if (finished) return;
            finished = true;
            activeBucket = null;
            running = false;
            try {
                Window w = dialog != null ? dialog.getWindow() : null;
                if (w != null && metricsListener != null && Build.VERSION.SDK_INT >= 24) {
                    w.removeOnFrameMetricsAvailableListener(metricsListener);
                }
            } catch (Throwable ignored) { /* 窗口销毁清理忽略监听移除异常 */ }
            if (adapter != null) adapter.detachStore();
            if (drawer != null) drawer.destroy();
            try {
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
            } catch (Throwable ignored) { /* 对话框关闭清理忽略窗口分离异常 */ }
            if (toastMsg != null && !toastMsg.isEmpty()) {
                Toast.makeText(act, toastMsg, Toast.LENGTH_LONG).show();
            }
        }
    }
}
