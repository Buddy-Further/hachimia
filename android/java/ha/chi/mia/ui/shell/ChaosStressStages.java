package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.EdgeFadeOverlay;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 仅 dev 包地狱压测各关卡执行器（标准流畅度基线 + L1/L2/L3/L4/L7/L8/L9/L10 真实原生链路施压）。
 */
final class ChaosStressStages {
    interface Host {
        Activity act();
        Handler ui();
        NativeTheme theme();
        FrameLayout root();
        RecyclerView rv();
        LinearLayoutManager lm();
        ChatAdapter adapter();
        EdgeFadeOverlay edgeFade();
        Store<ChatState> store();
        Set<String> expandedGroups();
        List<UiBlock> baseBlocks();
        long seed();
        boolean isStopped();
        long nextSeq();
        long nextViewGen();
        long currentViewGen();
        ChaosBlackbox blackbox();
        void setBannerVisible(boolean visible);
        IdleFrameProbe idleProbe();
        L3SwitchDiag l3Diag();
        GeoCacheComparison geoComp();
        ChaosMetrics.Bucket begin(String id, String label);
        void end(ChaosMetrics.Bucket bucket, Runnable next);
        void endWithGc(ChaosMetrics.Bucket bucket, Runnable next);
        void applyTheme(NativeTheme next);
    }

    private static final String[] SKINS = NativeThemeDialog.skinKeys();

    private ChaosStressStages() {}

    static void runStage(Host h, String stageId, Runnable onDone) {
        if (h.isStopped()) { onDone.run(); return; }
        if (L4WidthComparison.STAGES.contains(stageId)) { runL4LayoutThemeShred(h, stageId, onDone); return; }
        if (L3SwitchDiag.isDiagStage(stageId) || GeoCacheComparison.isGeoL3Stage(stageId)
                || EdgeWidthComparison.isEdgeStage(stageId) || CodeDiagComparison.isCodeDiagStage(stageId)
                || CodeWidthComparison.isCodeWidthStage(stageId)) {
            runL3HugeDiffSwitch(h, stageId, onDone);
            return;
        }
        if (GeoCacheComparison.isGeoColdStage(stageId)) { runScroll(h, stageId, "高密度长对话冷滚对照 (" + stageId + ")", h.baseBlocks(), 120, onDone); return; }
        switch (stageId) {
            case "cold_scroll_dense" -> runScroll(h, stageId, "高密度长对话 144Hz 连续滚动", h.baseBlocks(), 120, onDone);
            case "dense_pills_scroll" -> runScroll(h, stageId, "行内代码胶囊 + 衬线中文滚动", ChaosFixtures.buildDensePillsConversation(), 100, onDone);
            case "tool_group_expand_50" -> runToolGroupExpand(h, stageId, "虚拟化展开 50 步工具组 + 滚动", ChaosFixtures.TG_50_ID, onDone);
            case "tool_group_expand_200" -> runToolGroupExpand(h, stageId, "极限虚拟化展开 200 步工具组 + 狂滑", ChaosFixtures.TG_200_ID, onDone);
            case "tool_group_collapse" -> runToolGroupCollapse(h, onDone);
            case "l1_stream_chaos" -> runL1StreamChaos(h, onDone);
            case "l2_ansi_code_waterfall" -> runL2AnsiWaterfall(h, onDone);
            case L3SwitchDiag.ORIGINAL -> runL3HugeDiffSwitch(h, stageId, onDone);
            case L4WidthComparison.ORIGINAL -> runL4LayoutThemeShred(h, stageId, onDone);
            case "l7_byte_split_poison" -> ChaosDestructionStages.runL7Poison(h, onDone);
            case "l8_multitouch_2mb_binder" -> ChaosDestructionStages.runL8MultiTouchAndBinder(h, onDone);
            case "l9_trim_memory_recovery" -> ChaosDestructionStages.runL9TrimMemory(h, onDone);
            case "l10_freeze_avalanche" -> ChaosDestructionStages.runL10FreezeAvalanche(h, onDone);
            case "idle_zero_redraw" -> ChaosDestructionStages.runIdleZeroRedraw(h, onDone);
            default -> onDone.run();
        }
    }

    static void setBlocks(Host h, List<UiBlock> blocks, boolean streaming) {
        long t0 = System.nanoTime();
        h.store().setState(stateWithGen(h.currentViewGen(), h.nextSeq(), blocks, streaming, h.expandedGroups()));
        long dt = System.nanoTime() - t0;
        if (dt > 50_000_000L) h.blackbox().recordPoison("setBlocks slow " + (dt / 1_000_000L) + "ms size=" + blocks.size());
    }

    static ChatState stateWithGen(long gen, long seq, List<UiBlock> blocks, boolean streaming, Set<String> exp) {
        return new ChatState(gen, "chaos-s-" + gen, "Chaos", "/ws", 1, blocks, List.of(), Map.of(),
            "0:0", false, false, false, streaming, true, "", exp, seq, 0L, 0);
    }

    private static void runScroll(Host h, String id, String label, List<UiBlock> blocks, int totalFrames, Runnable next) {
        boolean geoArm = GeoCacheComparison.isGeoColdStage(id);
        if (geoArm) h.geoComp().prepareArm(id);
        setBlocks(h, blocks, false);
        h.ui().postDelayed(() -> {
            if (h.isStopped()) { if (geoArm) h.geoComp().restoreDefaultMode(); next.run(); return; }
            h.rv().scrollToPosition(Math.max(0, h.adapter().getItemCount() - 1));
            if (geoArm) h.geoComp().prepareArm(id);
            ChaosMetrics.Bucket b = h.begin(id, label);
            final int stepPx = h.theme().dp(62);
            final int[] f = { 0 };
            Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
                @Override public void doFrame(long frameTimeNanos) {
                    if (h.isStopped()) {
                        if (geoArm) h.geoComp().restoreDefaultMode();
                        h.end(b, next);
                        return;
                    }
                    int cur = f[0]++;
                    if (cur >= totalFrames) {
                        if (geoArm) { h.geoComp().recordStageSnapshot(id); h.geoComp().restoreDefaultMode(); }
                        h.end(b, next);
                        return;
                    }
                    long t0 = System.nanoTime();
                    int dir = (cur < totalFrames / 2) ? -1 : 1;
                    h.rv().scrollBy(0, dir * stepPx);
                    b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
                    Choreographer.getInstance().postFrameCallback(this);
                }
            });
        }, 160L);
    }

    private static void runToolGroupExpand(Host h, String id, String label, String tgId, Runnable next) {
        h.expandedGroups().clear();
        setBlocks(h, h.baseBlocks(), false);
        h.ui().postDelayed(() -> {
            if (h.isStopped()) { next.run(); return; }
            int pos = h.adapter().findBlockPosition(tgId);
            if (pos >= 0) h.lm().scrollToPositionWithOffset(pos, h.theme().dp(48));
            h.ui().postDelayed(() -> {
                if (h.isStopped()) { next.run(); return; }
                ChaosMetrics.Bucket b = h.begin(id, label);
                long t0 = System.nanoTime();
                h.expandedGroups().add(tgId);
                h.adapter().notifyBlockUpdated(tgId);
                b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
                final int[] step = { 0 };
                final int total = ChaosFixtures.TG_200_ID.equals(tgId) ? 72 : 36;
                h.ui().postDelayed(new Runnable() {
                    @Override public void run() {
                        if (h.isStopped()) { h.end(b, next); return; }
                        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
                            @Override public void doFrame(long ns) {
                                if (h.isStopped() || step[0]++ >= total) { h.end(b, next); return; }
                                h.rv().scrollBy(0, h.theme().dp(58));
                                Choreographer.getInstance().postFrameCallback(this);
                            }
                        });
                    }
                }, 90L);
            }, 140L);
        }, 160L);
    }

    private static void runToolGroupCollapse(Host h, Runnable next) {
        ChaosMetrics.Bucket b = h.begin("tool_group_collapse", "折叠 200 步工具组验证 View 回收");
        long t0 = System.nanoTime();
        List<String> open = new ArrayList<>(h.expandedGroups());
        h.expandedGroups().clear();
        for (String id : open) h.adapter().notifyBlockUpdated(id);
        b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
        h.ui().postDelayed(() -> h.end(b, next), 180L);
    }

    /** L1：2~5ms 极速混合流直轰 ChatFrameBatcher + 高速 fling(±25000) + Abort/viewGen 防幽灵串台。 */
    private static void runL1StreamChaos(Host h, Runnable next) {
        setBlocks(h, h.baseBlocks(), true);
        h.ui().postDelayed(() -> {
            if (h.isStopped()) { next.run(); return; }
            ChaosMetrics.Bucket b = h.begin("l1_stream_chaos", "L1 极速混合流 + Fling ±25000 + Abort 竞态");
            ChatFrameBatcher batcher = new ChatFrameBatcher(h.store(), h.ui(), null);
            long startGen = h.currentViewGen();
            batcher.reset(startGen);
            Random rnd = new Random(h.seed() ^ 0x1111L);
            StringBuilder para = new StringBuilder("L1 极速流式验证：");
            StringBuilder code = new StringBuilder("function chaosL1() {\n");
            int baseCount = h.baseBlocks().size();
            final int totalBursts = 70;
            final int[] tick = { 0 };
            final int[] ghosts = { 0 };
            final long[] activeGen = { startGen };

            h.ui().post(new Runnable() {
                @Override public void run() {
                    if (h.isStopped()) { batcher.reset(activeGen[0] + 1); b.ghostCount = ghosts[0]; h.end(b, next); return; }
                    int t = tick[0]++;
                    if (t >= totalBursts) {
                        batcher.flushFrame();
                        // 检验旧 viewGen 残片不得窜入当前新状态
                        for (UiBlock ub : h.store().getState().blocks()) {
                            if (ub.blockId().startsWith("ghost-stale-")) ghosts[0]++;
                        }
                        b.ghostCount = ghosts[0];
                        h.rv().stopScroll();
                        h.end(b, next);
                        return;
                    }
                    long t0 = System.nanoTime();
                    // 每 tick 模拟 4 帧 2~5ms 连续事件合批涌入
                    for (int k = 0; k < 4; k++) {
                        para.append("片段").append(t).append('-').append(k).append(" `ChatFrameBatcher` ");
                        code.append("  const k").append(t).append('_').append(k).append(" = ").append(t * 7 + k).append(";\n");
                        List<InlineSpan> sp = List.of(new InlineSpan(0, Math.min(8, para.length()), "bold", ""));
                        List<UiBlock> tail = List.of(
                            new ParagraphBlock("l1-p", "m-l1", "assistant", "body", 0, 0, "", false, para.toString(), sp),
                            new CodeBlock("l1-c", "m-l1", "assistant", "js", code.toString(), List.of(), false, t * 4 + k + 2, true)
                        );
                        batcher.enqueue(activeGen[0], new NativeStreamEvent.PatchBlocks(
                            "chaos-s-" + activeGen[0], "run-" + activeGen[0], "m-l1", 1, baseCount, 2, tail));
                    }
                    // 每 14 步触发一次 Abort + 新 viewGen，随后故意向旧 gen 投递延迟毒丸验证 0 串台
                    if (t > 0 && t % 14 == 0) {
                        long staleGen = activeGen[0];
                        activeGen[0] = h.nextViewGen();
                        batcher.reset(activeGen[0]);
                        h.store().setState(stateWithGen(activeGen[0], h.nextSeq(), h.baseBlocks(), true, h.expandedGroups()));
                        ParagraphBlock staleGhost = new ParagraphBlock("ghost-stale-" + t, "m-stale", "assistant",
                            "body", 0, 0, "", false, "STALE_GHOST", List.of());
                        batcher.enqueue(staleGen, new NativeStreamEvent.PatchBlocks(
                            "chaos-s-" + staleGen, "run-stale", "m-stale", 1, baseCount, 0, List.of(staleGhost)));
                        para.setLength(0); para.append("Abort 重发轮 #").append(t).append("：");
                        code.setLength(0); code.append("// after abort #").append(t).append('\n');
                    }
                    if (t % 7 == 0) {
                        int vel = (rnd.nextBoolean() ? 1 : -1) * 25000;
                        h.rv().fling(0, vel);
                    }
                    b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
                    h.ui().postDelayed(this, 18L);
                }
            });
        }, 140L);
    }

    /** L2-P2：50,000 行 ANSI TrueColor + 进度条覆写 + 宽字符输出直轰格式化器与 CodeBlockView。 */
    private static void runL2AnsiWaterfall(Host h, Runnable next) {
        String waterfall = ChaosFixtures.buildAnsiWaterfall(50_000);
        String sample = waterfall.substring(0, Math.min(12_000, waterfall.length()));
        int tailStart = Math.max(0, waterfall.length() - 48_000);
        String ringTail = waterfall.substring(tailStart);
        List<UiBlock> blocks = List.of(
            new ParagraphBlock("l2-h", "m-l2", "assistant", "heading", 2, 0, "", false, "L2-P2 终端 ANSI 瀑布环形缓冲验证", List.of()),
            new CodeBlock("l2-code", "m-l2", "assistant", "bash", ringTail, List.of(), true, 800, false)
        );
        ChaosMetrics.Bucket b = h.begin("l2_ansi_code_waterfall", "L2-P2 5万行 ANSI/宽字符瀑布 + 高速回滚");
        b.checkLeak = true;
        long t0 = System.nanoTime();
        ToolStepContentFormatter.formatToolOutput(sample, h.theme());
        setBlocks(h, blocks, false);
        b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
        final int[] f = { 0 };
        h.ui().postDelayed(() -> Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long ns) {
                if (h.isStopped() || f[0]++ >= 48) {
                    h.endWithGc(b, next);
                    return;
                }
                h.rv().scrollBy(0, (f[0] < 24 ? 1 : -1) * h.theme().dp(72));
                Choreographer.getInstance().postFrameCallback(this);
            }
        }), 120L);
    }

    /** L3-P2：12,000 行 Git Diff + 巨型表格 + 60 次秒切会话 + 双 GC 内存泄漏检测。 */
    private static void runL3HugeDiffSwitch(Host h, String stageId, Runnable next) {
        boolean geoArm = GeoCacheComparison.isGeoL3Stage(stageId);
        boolean edgeArm = EdgeWidthComparison.isEdgeStage(stageId);
        boolean edgeColdAlt = EdgeWidthComparison.isEdgeColdAltStage(stageId);
        boolean codeArm = CodeDiagComparison.isCodeDiagStage(stageId);
        boolean codeWidthArm = CodeWidthComparison.isCodeWidthStage(stageId);
        boolean codeWidthCold = CodeWidthComparison.isColdMissStage(stageId);
        boolean probeOn = GeoCacheComparison.probeEnabledForStage(stageId);
        if (GeoCacheComparison.STAGE_VERIFY.equals(stageId)) {
            h.geoComp().runSyntheticVerifySuite(h.act(), h.theme(), h.baseBlocks());
        } else if (EdgeWidthComparison.STAGE_VERIFY.equals(stageId)) {
            h.geoComp().edgeComp().runSyntheticVerifySuite(h.act(), h.theme());
        } else if (CodeWidthComparison.STAGE_VERIFY.equals(stageId)) {
            h.geoComp().codeWidthComp().runSyntheticVerifySuite(h.act(), h.theme(), h.baseBlocks(), h.seed());
        }
        if (geoArm) h.geoComp().prepareArm(stageId);
        if (edgeArm) h.geoComp().edgeComp().prepareArm(stageId);
        if (codeArm) h.geoComp().codeDiag().prepareStage(stageId);
        if (codeWidthArm) h.geoComp().codeWidthComp().prepareArm(stageId);
        List<UiBlock> diffBlocks = List.of(
            new ParagraphBlock("l3-h", "m-l3", "assistant", "heading", 2, 0, "", false, "L3 12,000 行 Git Diff + 16x6 表格", List.of()),
            ChaosFixtures.buildTokenizedCode("l3-diff", "m-l3", "diff", 12_000, (int) (h.seed() & 0xFFFF)),
            ChaosFixtures.buildDenseTable("l3-tbl", "m-l3", 16, 6)
        );
        List<UiBlock> altBlocks = ChaosFixtures.buildDensePillsConversation();
        ChaosMetrics.Bucket b = h.begin(stageId, "L3-P2 1.2万行 Diff + 60次秒切 + GC 泄漏检");
        b.checkLeak = true;
        if (probeOn) h.l3Diag().beginStage(stageId, h.rv(), h.adapter());
        final int[] swaps = { 0 };
        final int totalSwaps = edgeArm ? EdgeWidthComparison.totalSwapsForStage(stageId) : 60;
        final long cadenceMs = edgeArm ? EdgeWidthComparison.swapCadenceMsForStage(stageId) : 36L;
        h.ui().post(new Runnable() {
            @Override public void run() {
                if (h.isStopped()) {
                    if (geoArm || edgeArm || codeArm || codeWidthArm) h.geoComp().restoreDefaultMode();
                    if (probeOn) h.l3Diag().finalizeStage();
                    h.end(b, next);
                    return;
                }
                int s = swaps[0]++;
                if (s >= totalSwaps) {
                    if (probeOn) h.l3Diag().finishSwaps();
                    if (geoArm) { h.geoComp().recordStageSnapshot(stageId); h.geoComp().restoreDefaultMode(); }
                    if (edgeArm) { h.geoComp().edgeComp().recordStageSnapshot(stageId); h.geoComp().restoreDefaultMode(); }
                    if (codeArm) { h.geoComp().codeDiag().finishStage(stageId); h.geoComp().restoreDefaultMode(); }
                    if (codeWidthArm) { h.geoComp().codeWidthComp().finishArm(stageId); h.geoComp().restoreDefaultMode(); }
                    setBlocks(h, h.baseBlocks(), false);
                    h.ui().postDelayed(() -> h.endWithGc(b, () -> {
                        if (probeOn) h.l3Diag().finalizeStage();
                        next.run();
                    }), 120L);
                    return;
                }
                int dir = L3SwitchDiag.dirForSwap(s);
                if (edgeColdAlt && dir == 1) h.geoComp().edgeComp().prepareColdAltSwap();
                if (codeWidthCold && (dir == 0 || dir == 2)) h.geoComp().codeWidthComp().prepareColdMissSwap();
                long t0 = System.nanoTime();
                long g = h.nextViewGen();
                List<UiBlock> pick = (dir == 0) ? diffBlocks : ((dir == 1) ? altBlocks : h.baseBlocks());
                if (probeOn) h.l3Diag().onSubmit(s, g, dir, t0);
                h.store().setState(stateWithGen(g, h.nextSeq(), pick, false, h.expandedGroups()));
                b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
                h.ui().postDelayed(this, cadenceMs);
            }
        });
    }

    /** L4：单栏↔宽屏抽屉尺寸粉碎 + 5 皮肤/明暗/字体连翻 20 轮 + 40 轮断连幂等补齐。 */
    private static void runL4LayoutThemeShred(Host h, String stageId, Runnable next) {
        boolean fixedWidth = L4WidthComparison.fixed(stageId);
        SessionDrawerView drawer = new SessionDrawerView(h.act(), h.theme(), "hachimia chaos", null);
        drawer.setSessions(ChaosFixtures.buildDrawerSessions(80), 80, "");
        drawer.setActiveSessionId("cs-0");
        h.root().addView(drawer, new FrameLayout.LayoutParams(h.theme().dp(L4WidthComparison.INITIAL_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));

        ThemePrefs initPrefs = ThemePrefs.read(h.act());
        ChaosMetrics.Bucket b = h.begin(stageId, "L4 布局粉碎 + 5皮肤明暗连翻 + 40次重连幂等");
        b.checkLeak = true;
        final int[] round = { 0 };
        final int totalRounds = 20;
        h.ui().post(new Runnable() {
            @Override public void run() {
                if (h.isStopped() || round[0] >= totalRounds) {
                    h.applyTheme(h.theme());
                    h.root().removeView(drawer);
                    drawer.destroy();
                    b.ghostCount = verifyReconnectIdempotency(h);
                    h.endWithGc(b, next);
                    return;
                }
                int r = round[0]++;
                long t0 = System.nanoTime();
                ThemePrefs p = initPrefs
                    .withSkin(SKINS[r % SKINS.length])
                    .withMode(r % 2 == 0 ? "dark" : "light")
                    .withReadFont(r % 3 == 0 ? "sans" : "serif");
                NativeTheme nextT = NativeTheme.resolve(h.act(), p);
                h.applyTheme(nextT);
                drawer.applyTheme(nextT);
                ViewGroup.LayoutParams lp = drawer.getLayoutParams();
                if (lp != null) {
                    // Submit exactly one layout request in either arm; vary only the numeric width.
                    lp.width = h.theme().dp(L4WidthComparison.widthDp(fixedWidth, r));
                    drawer.setLayoutParams(lp);
                }
                drawer.setVisibility(r % 4 == 3 ? View.GONE : View.VISIBLE);
                b.recordWorkMs((System.nanoTime() - t0) / 1_000_000.0);
                h.ui().postDelayed(this, 75L);
            }
        });
    }

    private static int verifyReconnectIdempotency(Host h) {
        long g = h.nextViewGen();
        Store<ChatState> local = new Store<>(stateWithGen(g, 1L, List.of(), true, Set.of()), Runnable::run);
        ChatFrameBatcher fb = new ChatFrameBatcher(local, new ChatFrameBatcher.FrameScheduler() {
            @Override public void schedule(Runnable task) { task.run(); }
            @Override public void cancel() {}
        });
        fb.reset(g);
        for (int i = 0; i < 40; i++) {
            ParagraphBlock pb = new ParagraphBlock("idem-" + i, "m-idem", "assistant", "body", 0, 0, "", false, "msg-" + i, List.of());
            fb.enqueue(g, new NativeStreamEvent.PatchBlocks("s", "r", "m-idem", 1, i, 0, List.of(pb)));
            // 故意重复重放同一块（模拟重连重复推送）
            fb.enqueue(g, new NativeStreamEvent.PatchBlocks("s", "r", "m-idem", 1, i, 1, List.of(pb)));
        }
        int sz = local.getState().blocks().size();
        return sz == 40 ? 0 : Math.abs(sz - 40);
    }
}
