package ha.chi.mia;

import android.view.View;

import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.NativeSessionPage;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.ToolResultPatch;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.shell.ChatFrameBatcher;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.theme.UiToast;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.ToolStepBatchHelper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 原生 P2 144Hz 流畅度、零空转重绘与防闪屏回归测试（纯 JVM + 源码结构护栏）。
 */
public final class SmoothnessPerfRegressionTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        testChatStateFastEqualsAndReverseBlockCompare();
        testBlockReducerNoOpZeroCopyAndMapCopyOf();
        testChatFrameBatcherSingleDispatchCoalescing();
        testRichTextFormatterFastPathAndUserMetricsIsolation();
        testSmoothnessSourceInvariants();

        if (failed > 0) {
            System.err.println("FAIL SmoothnessPerfRegressionTest (" + failed + " failed, " + passed + " passed)");
            System.exit(1);
        }
        System.out.println("PASS SmoothnessPerfRegressionTest (" + passed + " assertions)");
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("  FAIL: " + msg);
        }
    }

    private static ParagraphBlock para(String id, String msgId, String text) {
        return new ParagraphBlock(id, msgId, "assistant", "body", 0, 0, "", false, text, List.of());
    }

    private static void testChatStateFastEqualsAndReverseBlockCompare() {
        List<UiBlock> blocksA = new ArrayList<>();
        List<UiBlock> blocksB = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            ParagraphBlock b = para("b" + i, "m" + i, "paragraph-" + i);
            blocksA.add(b);
            blocksB.add(para("b" + i, "m" + i, "paragraph-" + i));
        }

        ChatState s1 = new ChatState(
            1L, "sid-1", "Title", "/tmp", 1,
            blocksA, List.of(new BlockReducer.PageSlice("c0", 64)), Collections.emptyMap(),
            "0:0", false, false, false, false, true, "", Collections.emptySet(),
            10L, 0L, 0, ContextUsageState.EMPTY
        );
        ChatState s2 = new ChatState(
            1L, "sid-1", "Title", "/tmp", 1,
            blocksB, List.of(new BlockReducer.PageSlice("c0", 64)), Collections.emptyMap(),
            "0:0", false, false, false, false, true, "", Collections.emptySet(),
            10L, 0L, 0, ContextUsageState.EMPTY
        );
        check(s1.equals(s2), "ChatState equal across equivalent block lists");
        check(s1.hashCode() == s2.hashCode(), "ChatState hashCode consistent when equal");

        // Different blocksSeq -> fast scalar short-circuit
        ChatState sSeq = new ChatState(
            1L, "sid-1", "Title", "/tmp", 1,
            blocksA, List.of(new BlockReducer.PageSlice("c0", 64)), Collections.emptyMap(),
            "0:0", false, false, false, false, true, "", Collections.emptySet(),
            11L, 0L, 0, ContextUsageState.EMPTY
        );
        check(!s1.equals(sSeq), "ChatState detects blocksSeq change");

        // Same blocksSeq, tail diff -> reverse scan detects immediately
        List<UiBlock> blocksTailDiff = new ArrayList<>(blocksA);
        blocksTailDiff.set(63, para("b63", "m63", "paragraph-63-updated"));
        ChatState sTail = new ChatState(
            1L, "sid-1", "Title", "/tmp", 1,
            blocksTailDiff, List.of(new BlockReducer.PageSlice("c0", 64)), Collections.emptyMap(),
            "0:0", false, false, false, false, true, "", Collections.emptySet(),
            10L, 0L, 0, ContextUsageState.EMPTY
        );
        check(!s1.equals(sTail), "ChatState detects tail block diff with same blocksSeq");

        // Same blocksSeq, head diff -> reverse scan still verifies all items
        List<UiBlock> blocksHeadDiff = new ArrayList<>(blocksA);
        blocksHeadDiff.set(0, para("b0", "m0", "paragraph-0-updated"));
        ChatState sHead = new ChatState(
            1L, "sid-1", "Title", "/tmp", 1,
            blocksHeadDiff, List.of(new BlockReducer.PageSlice("c0", 64)), Collections.emptyMap(),
            "0:0", false, false, false, false, true, "", Collections.emptySet(),
            10L, 0L, 0, ContextUsageState.EMPTY
        );
        check(!s1.equals(sHead), "ChatState detects head block diff with same blocksSeq");
    }

    private static void testBlockReducerNoOpZeroCopyAndMapCopyOf() {
        ParagraphBlock b0 = para("b0", "m0", "hello");
        Map<String, ToolResultPatch> tr = Map.of("t1", new ToolResultPatch("t1", true, false, "ok"));
        BlockReducer.Document doc = new BlockReducer.Document(1, List.of(b0), tr);
        // No-op UpdateBlock on missing blockId returns identical Document reference
        BlockReducer.Document afterMissing = BlockReducer.applyEvent(
            doc, new NativeStreamEvent.UpdateBlock("sid", "r1", "m1", 1, "missing-id", Map.of("text", "x"))
        );
        check(afterMissing == doc, "UpdateBlock on missing id returns identical Document (zero-copy)");

        // No-op UpdateBlock with identical block content returns identical Document reference
        BlockReducer.Document afterSame = BlockReducer.applyEvent(
            doc, new NativeStreamEvent.UpdateBlock("sid", "r1", "m0", 1, "b0", Map.of("text", "hello"))
        );
        check(afterSame == doc, "UpdateBlock with equal block returns identical Document (zero-copy)");

        // Real UpdateBlock updates target cleanly and keeps toolResults intact
        BlockReducer.Document afterReal = BlockReducer.applyEvent(
            doc, new NativeStreamEvent.UpdateBlock("sid", "r1", "m0", 1, "b0", Map.of("text", "world"))
        );
        check(afterReal != doc && "world".equals(((ParagraphBlock) afterReal.blocks().get(0)).text()),
            "UpdateBlock with changed content produces updated Document");
        check(afterReal.toolResults().equals(tr), "Document preserves toolResults via Map.copyOf");
    }

    private static void testChatFrameBatcherSingleDispatchCoalescing() {
        NativeSessionPage page = new NativeSessionPage(
            "sess-perf", "Perf", "/tmp", 1,
            List.of(para("b0", "m0", "init")), "0:0", false, 1L, "", Collections.emptyMap()
        );
        Store<ChatState> store = new Store<>(ChatState.initial(1L, "sess-perf", "Perf").withInitialPage(page));
        int[] notifyCount = { 0 };
        store.subscribe(st -> notifyCount[0]++);
        int baselineNotifies = notifyCount[0];

        Runnable[] pending = { null };
        ChatFrameBatcher.FrameScheduler sched = new ChatFrameBatcher.FrameScheduler() {
            @Override public void schedule(Runnable frameTask) { pending[0] = frameTask; }
            @Override public void cancel() { pending[0] = null; }
        };
        int[] batchCallbacks = { 0 };
        ChatFrameBatcher batcher = new ChatFrameBatcher(store, sched,
            (gen, next, adopted, refresh, agents) -> batchCallbacks[0]++);
        batcher.reset(1L);

        // Enqueue 20 streaming deltas in a single frame
        batcher.enqueue(1L, new NativeStreamEvent.PatchBlocks(
            "sess-perf", "run-1", "live:1", 1, 0, 0,
            List.of(para("live:1:p0", "live:1", "tok-0"))
        ));
        for (int i = 1; i <= 19; i++) {
            batcher.enqueue(1L, new NativeStreamEvent.UpdateBlock(
                "sess-perf", "run-1", "live:1", 1, "live:1:p0", Map.of("text", "tok-" + i)
            ));
        }
        check(pending[0] != null, "ChatFrameBatcher scheduled 1 frame callback");
        Runnable task = pending[0];
        pending[0] = null;
        task.run();

        check(batchCallbacks[0] == 1, "20 streaming patches coalesced into 1 batch callback");
        check(notifyCount[0] == baselineNotifies + 1, "20 streaming patches produced exactly 1 Store notification");
        List<UiBlock> out = store.getState().blocks();
        check(out.size() == 2 && "tok-19".equals(((ParagraphBlock) out.get(1)).text()),
            "coalesced final block matches last streaming token");
        check(store.getState().blocksSeq() == 2L,
            "coalesced single-frame document commit bumps blocksSeq once");
    }

    private static void testRichTextFormatterFastPathAndUserMetricsIsolation() {
        // 1. User bubble metrics key is isolated from assistant STYLE_BODY
        check(RichTextFormatter.STYLE_USER_BODY != RichTextFormatter.STYLE_BODY,
            "STYLE_USER_BODY distinct from STYLE_BODY");
        check(RichTextFormatter.metricsStyleKeyForParagraph("user", "body", 0) == RichTextFormatter.STYLE_USER_BODY,
            "metricsStyleKeyForParagraph user body -> STYLE_USER_BODY");
        check(RichTextFormatter.metricsStyleKeyForParagraph("user", "quote", 0) == RichTextFormatter.STYLE_QUOTE,
            "metricsStyleKeyForParagraph user quote -> STYLE_QUOTE");
        check(RichTextFormatter.metricsStyleKeyForParagraph("assistant", "body", 0) == RichTextFormatter.STYLE_BODY,
            "metricsStyleKeyForParagraph assistant body -> STYLE_BODY");
        check(RichTextFormatter.metricsStyleKeyForParagraph("assistant", "heading", 2) == RichTextFormatter.STYLE_H2,
            "metricsStyleKeyForParagraph assistant h2 -> STYLE_H2");
        // Backward-compat styleKeyForParagraph preserved
        check(RichTextFormatter.styleKeyForParagraph("user", "body", 0) == RichTextFormatter.STYLE_BODY,
            "legacy styleKeyForParagraph user body preserved");

        // 2. Zero-alloc plain text fast path when lineHeightPx == 0 & no spans/para-break
        String raw = "plain paragraph without spans or breaks";
        RichTextFormatter.Built built = RichTextFormatter.format(raw, List.of(), null, 0, false);
        check(built.text() == raw, "plain format with lineHeightPx=0 returns exact raw String (zero-alloc)");
        check(built.codeRanges().length == 0 && built.linkSpans().isEmpty(),
            "plain format returns empty ranges and links");
        check(!RichTextFormatter.shouldCache(raw, List.of()), "shouldCache remains false for empty spans");
        check(RichTextFormatter.shouldCache(raw, List.of(new InlineSpan(0, 5, "bold", ""))),
            "shouldCache true for non-empty spans");
    }

    private static String readSrc(String relPath) throws Exception {
        String rootProp = System.getProperty("repo.root", ".");
        Path p = Paths.get(rootProp, relPath);
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    private static String stripJavaCommentsAndStrings(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                i += 2;
                while (i < n && src.charAt(i) != '\n') i++;
                out.append(' ');
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') out.append('\n');
                    i++;
                }
                i = Math.min(n, i + 2);
                out.append(' ');
            } else if (c == '"' && next == '"' && i + 2 < n && src.charAt(i + 2) == '"') {
                out.append("\"\"");
                i += 3;
                while (i < n) {
                    if (src.charAt(i) == '\\') {
                        i += 2;
                    } else if (i + 2 < n && src.charAt(i) == '"' && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                        i += 3;
                        break;
                    } else {
                        i++;
                    }
                }
            } else if (c == '"') {
                out.append("\"\"");
                i++;
                while (i < n) {
                    char ch = src.charAt(i++);
                    if (ch == '\\' && i < n) {
                        i++;
                    } else if (ch == '"') {
                        break;
                    }
                }
            } else if (c == '\'') {
                out.append("''");
                i++;
                while (i < n) {
                    char ch = src.charAt(i++);
                    if (ch == '\\' && i < n) {
                        i++;
                    } else if (ch == '\'') {
                        break;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean hasMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            cls.getMethod(name, params);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static void testSmoothnessSourceInvariants() throws Exception {
        // 1. Zero infinite idle animators & visibility-aware pulse/spinner
        String uiMotion = readSrc("android/java/ha/chi/mia/ui/theme/UiMotion.java");
        String uiMotionCode = stripJavaCommentsAndStrings(uiMotion);
        check(!uiMotion.contains("ValueAnimator.INFINITE") && !uiMotion.contains("ObjectAnimator.INFINITE"),
            "UiMotion has no infinite 120Hz ObjectAnimator/ValueAnimator");
        check(!uiMotionCode.contains("popIn(") && !uiMotionCode.contains("sheetSlideIn(")
                && !uiMotionCode.contains("dialogFadeScaleIn(") && !uiMotionCode.contains("rotateTo(")
                && !uiMotionCode.contains("fadeScaleVisible(") && !uiMotionCode.contains("bounceTick(")
                && !uiMotionCode.contains("staggerRevealRow("),
            "UiMotion removed Tier 1 popup/sheet/stagger/rotate/fade/bounce animations");
        check(uiMotion.contains("isShown()"), "UiMotion PulseRunner gates on View.isShown()");

        String spin = readSrc("android/java/ha/chi/mia/ui/theme/SpinRingDrawable.java");
        check(spin.contains("isShown()"), "SpinRingDrawable stops ticking when owner view is hidden");

        // 2. Drawer uses inline VT_HEADER instead of NestedScrollView wrapping RecyclerView
        String drawerView = readSrc("android/java/ha/chi/mia/ui/drawer/SessionDrawerView.java");
        String drawerAdapter = readSrc("android/java/ha/chi/mia/ui/drawer/DrawerListAdapter.java");
        check(!drawerView.contains("NestedScrollView"), "SessionDrawerView does not wrap RecyclerView in NestedScrollView");
        check(drawerAdapter.contains("VT_HEADER") && drawerAdapter.contains("onViewRecycled"),
            "DrawerListAdapter hosts inline VT_HEADER and stops pulse in onViewRecycled");

        // 3. Hardware-accelerated CodeBlockView & culled TableBlockView
        String codeView = readSrc("android/java/ha/chi/mia/ui/widgets/CodeBlockView.java");
        check(!codeView.contains("setLayerType("), "CodeBlockView never calls setLayerType(LAYER_TYPE_SOFTWARE)");
        check(codeView.contains("hScroll.configureCodeViewport()") && codeView.contains("setHorizontalFadingEdgeEnabled(false)")
                && codeView.contains("HL_CACHE"),
            "CodeBlockView disables saveLayer FadingEdge and caches syntax highlight spans");

        String tableView = readSrc("android/java/ha/chi/mia/ui/widgets/TableBlockView.java");
        check(tableView.contains("getClipBounds("), "TableBlockView culls offscreen rows/cols with getClipBounds");

        // 4. Lazy expanded body & spinner cleanup in ToolStep + ToolStepBatch + ToolGroupBinder
        String stepHelper = readSrc("android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java");
        String batchHelper = readSrc("android/java/ha/chi/mia/ui/widgets/ToolStepBatchHelper.java");
        String groupBinder = readSrc("android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java");
        check(stepHelper.contains("rv.bodyBound") && stepHelper.contains("stopSpinners("),
            "ToolStepViewHelper lazily binds expanded body and exposes stopSpinners");
        check(batchHelper.contains("crv.bodyBound") && batchHelper.contains("rv.lastIsThinkInit = false")
                && batchHelper.contains("stopBatchSpinners("),
            "ToolStepBatchHelper lazily binds child expanded body, resets mode flag, and stops child spinners");
        check(groupBinder.contains("ToolStepViewHelper.stopSpinners("),
            "ToolGroupBinder stops step pool spinners when collapsed or think-only");

        // 5. ImageBlockView chrome memoization without duplicate applyCardChrome
        String imgView = readSrc("android/java/ha/chi/mia/ui/widgets/ImageBlockView.java");
        check(imgView.contains("onlyLoadedChanged") && imgView.contains("lastChromeTheme"),
            "ImageBlockView memoizes card chrome and swaps loaded fill without relayout");

        // 6. GPU translationY IME animation + shared NativeTheme startup
        String kbHelper = readSrc("android/java/ha/chi/mia/ui/shell/NativeKeyboardHelper.java");
        String shell = readSrc("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        String chatView = readSrc("android/java/ha/chi/mia/ui/shell/NativeChatView.java");
        check(kbHelper.contains("ImeAnimationDelegate") && kbHelper.contains("onImeTranslation"),
            "NativeKeyboardHelper drives API 30+ GPU translationY IME animation");
        check(shell.contains("new NativeChatView(act, theme,") && chatView.contains("NativeTheme initialTheme"),
            "NativeWorkspaceShell shares initial NativeTheme with NativeChatView");

        // 7. Pagination drag unstick + Composer lifecycle + DraftStore write guard + LIFO image queue + no RenderEffect blur
        String pagination = readSrc("android/java/ha/chi/mia/ui/chat/core/ChatPaginationController.java");
        check(pagination.contains("userDragging"), "ChatPaginationController tracks userDragging to avoid fighting upward scroll");

        String composer = readSrc("android/java/ha/chi/mia/ui/composer/ComposerView.java");
        String draftStore = readSrc("android/java/ha/chi/mia/ui/composer/DraftStore.java");
        check(composer.contains("stripsView.destroy()"), "ComposerView.destroy() stops stripsView background timer");
        check(draftStore.contains("if (old == null) return;"), "DraftStore.saveDraft skips no-op empty writes");

        String imgLoader = readSrc("android/java/ha/chi/mia/ui/shell/NativeImageLoader.java");
        check(imgLoader.contains("LinkedBlockingDeque") && imgLoader.contains("offerFirst"),
            "NativeImageLoader uses LIFO deque so visible images decode first");

        String shellHelper = readSrc("android/java/ha/chi/mia/ui/shell/ShellLayoutHelper.java");
        check(!shellHelper.contains("RenderEffect") && !shellHelper.contains("TAG_BLUR_KEY")
                && !shellHelper.contains("applyDrawerBlur"),
            "ShellLayoutHelper avoids RenderEffect drawer blur");

        String chrome = readSrc("android/java/ha/chi/mia/ui/shell/NativeChatChrome.java");
        check(chrome.contains("getFontMetricsInt()"), "NativeChatChrome locks header line height with FontMetricsInt");

        // 8. Round 2 real-device bottlenecks & crash regression tests
        String truncJson = "{\"Path\":\"/ws/android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java\",\"Replacement\":\"unterminated string...";
        ToolStepBatchHelper.FoldedStep truncBatch = new ToolStepBatchHelper.FoldedStep(
            true, "edit", false, "batch:edit:0", List.of(
                new ToolEntry("e1", "tool", "edit_file", "edit", truncJson, "ok", "done"),
                new ToolEntry("e2", "tool", "edit_file", "edit", truncJson, "ok", "done"),
                new ToolEntry("e3", "tool", "edit_file", "edit", truncJson, "ok", "done")
            ), 0);
        String peek = ToolStepBatchHelper.extractBatchPeek(truncBatch, "/ws");
        check("ToolStepViewHelper.java".equals(peek),
            "ToolStepBatchHelper.extractBatchPeek survives truncated JSON without fallback crash: " + peek);

        check(stepHelper.contains("ensureBodyViews(") && stepHelper.contains("ensureSubBox(") && stepHelper.contains("trimPool("),
            "ToolStepViewHelper lazily inflates body/subBox views and trims excess pool rows");
        check(groupBinder.contains("ensureAgentsStrip(") && groupBinder.contains("ToolStepViewHelper.trimPool("),
            "ToolGroupBinder lazily creates AgentsMiniStripView and trims collapsed step pools");
        String shellFrame = readSrc("android/java/ha/chi/mia/ui/widgets/BlockShellFrame.java");
        check(shellFrame.contains("ensureFallbackViews()"),
            "BlockShellFrame lazily creates fallback views only when tripped");
        String paraTv = readSrc("android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java");
        check(paraTv.contains("BREAK_STRATEGY_SIMPLE") && paraTv.contains("HYPHENATION_FREQUENCY_NONE"),
            "ParagraphTextView uses fast simple break strategy without hyphenation");
        String richFmt = readSrc("android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java");
        check(richFmt.contains("warmMetricsFromTheme(") && richFmt.contains("CodeBlockView.prewarmBlock("),
            "RichTextFormatter proactively warms all 7 TextMetricsParams and prewarms CodeBlock highlights");
        String edgeFade = readSrc("android/java/ha/chi/mia/ui/widgets/EdgeFadeOverlay.java");
        check(!edgeFade.contains("View.GONE") && edgeFade.contains("View.INVISIBLE"),
            "EdgeFadeOverlay toggles INVISIBLE instead of GONE to avoid RecyclerView relayout on scroll");
        String layoutHelper = readSrc("android/java/ha/chi/mia/ui/shell/NativeChatLayoutHelper.java");
        check(layoutHelper.contains("stickUpdatePending"),
            "NativeChatLayoutHelper coalesces postUpdateStickState runnables");
        check(!shell.contains("deferredOverlayBlur") && !shell.contains("RenderEffect")
                && shell.contains("setOverlayCovered(") && chrome.contains("setOverlayCovered("),
            "NativeWorkspaceShell omits RenderEffect overlay blur and pauses covered pulse redraws");
        String permBinder = readSrc("android/java/ha/chi/mia/ui/chat/blocks/PermCardBinder.java");
        check(permBinder.contains("MiniJson.parse(rawDetail)") && permBinder.contains("catch (RuntimeException"),
            "PermCardBinder guards MiniJson.parse on truncated rawDetail previews");
        String perfBench = readSrc("android/java/ha/chi/mia/ui/shell/NativePerfBench.java");
        check(perfBench.contains("OnFrameMetricsAvailableListener") && perfBench.contains("perf-report.json"),
            "NativePerfBench provides dev-only hardware FrameMetrics benchmark suite");

        // 9. Round 3 true virtualization, streaming/cold-scroll speedups & Chaos Stress Suite contracts
        check(ToolStepBatchHelper.isLineRangeSuffix("a.java:10-25", 7), "isLineRangeSuffix accepts :10-25");
        check(ToolStepBatchHelper.isLineRangeSuffix("a.java:42", 7), "isLineRangeSuffix accepts :42");
        check(!ToolStepBatchHelper.isLineRangeSuffix("a.java:abc", 7), "isLineRangeSuffix rejects non-digits");
        check(!ToolStepBatchHelper.isLineRangeSuffix("a.java:10-20-30", 7), "isLineRangeSuffix rejects double-dash");

        ha.chi.mia.ui.model.ToolStepRowBlock rowBlock = new ha.chi.mia.ui.model.ToolStepRowBlock(
            "tg1#step:s0", "m1", "assistant", "tg1", "s0", false, "", false,
            List.of(new ToolEntry("s0", "tool", "read_file", "read a.java", "", "ok", "done")), 0, true, true, List.of());
        check(ha.chi.mia.ui.chat.core.ChatViewTypes.viewTypeFor(rowBlock) == ha.chi.mia.ui.chat.core.ChatViewTypes.VT_TOOL_STEP_ROW,
            "ToolStepRowBlock maps to VT_TOOL_STEP_ROW for viewport-level RecyclerView virtualization");
        check(groupBinder.contains("setVirtualizeExpandedSteps") && stepHelper.contains("removeViews("),
            "ToolGroupBinder supports virtualized step rows and ToolStepViewHelper uses batch removeViews");
        String codeViewSrc = readSrc("android/java/ha/chi/mia/ui/widgets/CodeBlockView.java");
        String tableViewSrc = readSrc("android/java/ha/chi/mia/ui/widgets/TableBlockView.java");
        check(codeViewSrc.contains("BREAK_STRATEGY_SIMPLE") && codeViewSrc.contains("lastLang"),
            "CodeBlockView enables BREAK_STRATEGY_SIMPLE and guards streaming langText relayout");
        check(tableViewSrc.contains("LAYOUT_CACHE") && tableViewSrc.contains("BREAK_STRATEGY_SIMPLE"),
            "TableBlockView caches StaticLayout measurements and uses BREAK_STRATEGY_SIMPLE");
        String spinSrc = readSrc("android/java/ha/chi/mia/ui/theme/SpinRingDrawable.java");
        String liveDotsSrc = readSrc("android/java/ha/chi/mia/ui/widgets/LivenessDotsView.java");
        check(spinSrc.contains("setOverlayPaused(") && liveDotsSrc.contains("setOverlayPaused(")
                && chrome.contains("SpinRingDrawable.setOverlayPaused("),
            "SpinRingDrawable and LivenessDotsView pause under overlay drawer");
        String blackboxSrc = readSrc("android/java/ha/chi/mia/ui/shell/ChaosBlackbox.java");
        String metricsSrc = readSrc("android/java/ha/chi/mia/ui/shell/ChaosMetrics.java");
        String stagesSrc = readSrc("android/java/ha/chi/mia/ui/shell/ChaosStressStages.java");
        String destructSrc = readSrc("android/java/ha/chi/mia/ui/shell/ChaosDestructionStages.java");
        check(blackboxSrc.contains("MappedByteBuffer") && blackboxSrc.contains("MAX_PSS_MB") && blackboxSrc.contains("ANR_HALT_MS"),
            "ChaosBlackbox implements mmap WAL crash log and 250ms circuit breaker");
        check(metricsSrc.contains("formatAiTicket") && metricsSrc.contains("GPU_DURATION"),
            "ChaosMetrics captures full 10-stage FrameMetrics and generates AI scalpel ticket");
        check(stagesSrc.contains("l1_stream_chaos") && destructSrc.contains("l7_byte_split_poison")
                && destructSrc.contains("l8_multitouch_2mb_binder") && destructSrc.contains("l10_freeze_avalanche"),
            "ChaosStressStages & ChaosDestructionStages cover L1-L4 and L7-L10 chaos scenarios");

        // 10. Round 4 L7 300k single-line ANR guard + O(1) EdgeFade + color-only theme fast-path
        String normalCode = "int a = 1;\nint b = 2;";
        check(normalCode.equals(ha.chi.mia.ui.widgets.CodeBlockView.clampForDisplay(normalCode)),
            "CodeBlockView.clampForDisplay preserves normal code verbatim");
        String single300k = "x".repeat(300_000);
        String clamped = ha.chi.mia.ui.widgets.CodeBlockView.clampForDisplay(single300k);
        check(clamped.length() < 9000 && clamped.contains("300000"),
            "CodeBlockView.clampForDisplay safely clamps 300k single-line poison against ANR");
        check(edgeFade.contains("LinearLayoutManager") && richFmt.contains("lastWarmedMetricsKey"),
            "EdgeFadeOverlay uses O(1) LinearLayoutManager check and RichTextFormatter caches warmMetricsFromTheme");

        // 11. Round 5 huge code folding, single-buffer avalanche batching, single-line table fast-path & trimUiCaches
        StringBuilder hugeDiff = new StringBuilder(660_000);
        List<ha.chi.mia.ui.model.CodeToken> diffToks = new ArrayList<>(1500);
        for (int i = 0; i < 12_000; i++) {
            int st = hugeDiff.length();
            hugeDiff.append("+ final int row_").append(i).append(" = ").append(i * 7).append("; // diff line ").append(i).append('\n');
            if (diffToks.size() < 1500) diffToks.add(new ha.chi.mia.ui.model.CodeToken(st, st + 2, "str"));
        }
        ha.chi.mia.ui.widgets.CodeBlockSlicer.DisplaySlice collapsedDiff =
            ha.chi.mia.ui.widgets.CodeBlockSlicer.sliceForDisplay(hugeDiff.toString(), diffToks, 12_000, false);
        check(collapsedDiff.truncated() && collapsedDiff.collapsible()
                && collapsedDiff.displayCode().length() <= ha.chi.mia.ui.widgets.CodeBlockSlicer.MAX_COLLAPSED_CHARS
                && collapsedDiff.totalLines() == 12_000 && !collapsedDiff.displayTokens().isEmpty(),
            "CodeBlockSlicer collapses 12,000-line diff into O(output) <=5KB preview with clipped tokens");
        ha.chi.mia.ui.widgets.CodeBlockSlicer.DisplaySlice expandedDiff =
            ha.chi.mia.ui.widgets.CodeBlockSlicer.sliceForDisplay(hugeDiff.toString(), diffToks, 12_000, true);
        check(expandedDiff.collapsible()
                && expandedDiff.displayCode().length() > collapsedDiff.displayCode().length()
                && expandedDiff.displayCode().length() <= ha.chi.mia.ui.widgets.CodeBlockSlicer.MAX_EXPANDED_CHARS,
            "CodeBlockSlicer expanded mode expands safely under MAX_EXPANDED_CHARS");
        ha.chi.mia.ui.widgets.CodeBlockSlicer.DisplaySlice shortSlice =
            ha.chi.mia.ui.widgets.CodeBlockSlicer.sliceForDisplay(normalCode, List.of(), 2, false);
        check(!shortSlice.truncated() && !shortSlice.collapsible() && shortSlice.displayCode() == normalCode,
            "CodeBlockSlicer keeps normal short code zero-copy and non-collapsible");

        // L10 5,000-event avalanche batching parity & speed check
        List<ha.chi.mia.ui.model.UiBlock> base140 = new ArrayList<>(140);
        for (int i = 0; i < 140; i++) {
            base140.add(new ha.chi.mia.ui.model.DividerBlock("d-" + i, "m-" + (i / 5), "assistant"));
        }
        ha.chi.mia.ui.model.BlockReducer.Document initDoc =
            new ha.chi.mia.ui.model.BlockReducer.Document(1, base140, java.util.Map.of());
        List<ha.chi.mia.ui.model.NativeStreamEvent> avalanche = new ArrayList<>(5000);
        for (int i = 0; i < 5000; i++) {
            ha.chi.mia.ui.model.ParagraphBlock tail = new ha.chi.mia.ui.model.ParagraphBlock(
                "l10-t", "m-l10", "assistant", "body", 0, 0, "", false, "seq=" + i, List.of());
            avalanche.add(new ha.chi.mia.ui.model.NativeStreamEvent.PatchBlocks("s", "r", "m-l10", 1, 0, 1, List.of(tail)));
        }
        long batchT0 = System.nanoTime();
        ha.chi.mia.ui.model.BlockReducer.Document batchRes = ha.chi.mia.ui.model.BlockReducer.applyBatch(initDoc, avalanche, 0);
        double batchMs = (System.nanoTime() - batchT0) / 1_000_000.0;
        check(batchRes.blocks().size() == 141
                && batchRes.blocks().get(140) instanceof ha.chi.mia.ui.model.ParagraphBlock pb5k
                && "seq=4999".equals(pb5k.text()) && batchMs < 100.0,
            "BlockReducer.applyBatch reduces 5,000 patches in single buffer (<100ms, exact 141 blocks, actual=" + String.format(java.util.Locale.ROOT, "%.2fms", batchMs) + ")");

        // Mixed batch parity vs sequential applyEvent
        List<ha.chi.mia.ui.model.NativeStreamEvent> mixed = List.of(
            new ha.chi.mia.ui.model.NativeStreamEvent.PatchBlocks("s", "r", "m-x", 1, 0, 0,
                List.of(new ha.chi.mia.ui.model.ParagraphBlock("x0", "m-x", "assistant", "body", 0, 0, "", false, "a", List.of()))),
            new ha.chi.mia.ui.model.NativeStreamEvent.PatchBlocks("s", "r", "m-x", 1, 1, 0,
                List.of(new ha.chi.mia.ui.model.ParagraphBlock("x1", "m-x", "assistant", "body", 0, 0, "", false, "b", List.of()))),
            new ha.chi.mia.ui.model.NativeStreamEvent.PatchBlocks("s", "r", "m-x", 1, 0, 1,
                List.of(new ha.chi.mia.ui.model.ParagraphBlock("x0", "m-x", "assistant", "body", 0, 0, "", false, "a2", List.of()))),
            new ha.chi.mia.ui.model.NativeStreamEvent.ResetMsg("s", "r", "m-x", 2,
                List.of(new ha.chi.mia.ui.model.ParagraphBlock("x9", "m-x", "assistant", "body", 0, 0, "", false, "final", List.of())))
        );
        ha.chi.mia.ui.model.BlockReducer.Document seqDoc = initDoc;
        for (ha.chi.mia.ui.model.NativeStreamEvent ev : mixed) seqDoc = ha.chi.mia.ui.model.BlockReducer.applyEvent(seqDoc, ev, 0);
        ha.chi.mia.ui.model.BlockReducer.Document fastDoc = ha.chi.mia.ui.model.BlockReducer.applyBatch(initDoc, mixed, 0);
        check(seqDoc.equals(fastDoc), "BlockReducer.applyBatch matches sequential applyEvent 100%");

        String mainActSrc = readSrc("android/java/ha/chi/mia/MainActivity.java");
        String shellSrc = readSrc("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        check(mainActSrc.contains("onTrimMemory(") && shellSrc.contains("trimUiCaches()"),
            "MainActivity.onTrimMemory triggers NativeWorkspaceShell.trimUiCaches");
        check(tableViewSrc.contains("fastTexts") && tableViewSrc.contains("clearCache()") && codeViewSrc.contains("clearCache()"),
            "TableBlockView uses single-line fast-path drawing and CodeBlockView/TableBlockView expose clearCache");
        check(stepHelper.contains("ensureJumpBtn(") && stepHelper.contains("ensureStatus("),
            "ToolStepViewHelper.RowViews lazily instantiates jumpBtn and status");
        check(blackboxSrc.contains("lastUiBeatMs.get() < 14L"),
            "ChaosBlackbox flameLoop only samples main thread stack on >=14ms real stalls");

        // 12. Round 6 ParagraphRenderCache, Zalgo DoS guard, InlineCodeSpan, enqueue coalescing & VSYNC dedup
        String normalZalgo = "正常中文 + English + Việt Nam + café";
        check(ha.chi.mia.ui.widgets.ParagraphGeometry.sanitizeCombiningFlood(normalZalgo) == normalZalgo,
            "ParagraphGeometry.sanitizeCombiningFlood is zero-copy on normal multilingual text");
        StringBuilder zalgo50 = new StringBuilder("A");
        for (int i = 0; i < 50; i++) zalgo50.append((char) (0x0300 + (i % 48)));
        String cleanZalgo = ha.chi.mia.ui.widgets.ParagraphGeometry.sanitizeCombiningFlood(zalgo50.toString());
        check(cleanZalgo.length() == 7, "ParagraphGeometry.sanitizeCombiningFlood clamps 50-layer Zalgo to 6 combining marks");

        ha.chi.mia.ui.store.Store<ha.chi.mia.ui.model.ChatState> enqStore = new ha.chi.mia.ui.store.Store<>(
            new ha.chi.mia.ui.model.ChatState(1L, "s1", "t", "", 1, base140, List.of(), java.util.Map.of(),
                "0:0", false, false, false, true, true, "", java.util.Set.of(), 1L, 0L, 0),
            Runnable::run);
        ha.chi.mia.ui.shell.ChatFrameBatcher enqBatcher = new ha.chi.mia.ui.shell.ChatFrameBatcher(enqStore,
            new ha.chi.mia.ui.shell.ChatFrameBatcher.FrameScheduler() {
                @Override public void schedule(Runnable r) {}
                @Override public void cancel() {}
            });
        enqBatcher.reset(1L);
        for (int i = 0; i < 5000; i++) {
            ha.chi.mia.ui.model.ParagraphBlock tail = new ha.chi.mia.ui.model.ParagraphBlock(
                "t", "m-l10", "assistant", "body", 0, 0, "", false, "seq=" + i, List.of());
            enqBatcher.enqueue(1L, new ha.chi.mia.ui.model.NativeStreamEvent.PatchBlocks("s1", "r", "m-l10", 1, 0, 1, List.of(tail)));
        }
        check(enqBatcher.pendingCount() == 1, "ChatFrameBatcher.enqueue coalesces 5,000 same-slot patches to pendingCount == 1");
        enqBatcher.flushFrame();
        check(enqStore.getState().blocks().size() == 141
                && enqStore.getState().blocks().get(140) instanceof ha.chi.mia.ui.model.ParagraphBlock pLast
                && "seq=4999".equals(pLast.text()),
            "ChatFrameBatcher enqueue-coalesced flush delivers exact final seq=4999 block");

        String paraGeoSrc = readSrc("android/java/ha/chi/mia/ui/widgets/ParagraphGeometry.java");
        check(!Files.exists(Paths.get(System.getProperty("repo.root", "."), "android/java/ha/chi/mia/ui/widgets/ParagraphRenderCache.java"))
                && !paraTv.contains("ParagraphRenderCache") && !paraTv.contains("fastDisplayMode")
                && !paraTv.contains("RenderNode") && paraTv.contains("setText("),
            "ParagraphTextView renders through native TextView layout (no shared StaticLayout/RenderNode self-draw cache)");
        check(paraGeoSrc.contains("isLineUniformLtr") && richFmt.contains("InlineCodeSpan"),
            "ParagraphGeometry uses O(1) uniform LTR fast-path and RichTextFormatter consolidates InlineCodeSpan");
        check(!stepHelper.contains("rv.chev.animate().cancel()") && metricsSrc.contains("VSYNC_TIMESTAMP"),
            "ToolStepViewHelper avoids ViewPropertyAnimator allocation and ChaosMetrics deduplicates FrameMetrics by VSYNC_TIMESTAMP");

        // 13. Round 7 LinearLayout baselineAligned double-measure fix, UNSPECIFIED fastDisplayMode retention & idle scrollbar suppression
        String paraBinderSrc = readSrc("android/java/ha/chi/mia/ui/chat/blocks/ParagraphBinder.java");
        String msgHeaderSrc = readSrc("android/java/ha/chi/mia/ui/chat/blocks/MsgHeaderBinder.java");
        String drawerStyleSrc = readSrc("android/java/ha/chi/mia/ui/drawer/DrawerRowStyleHelper.java");
        check(paraBinderSrc.contains("box.setBaselineAligned(false)")
                && codeViewSrc.contains("bodyRow.setBaselineAligned(false)")
                && stepHelper.contains("headRow.setBaselineAligned(false)")
                && groupBinder.contains("headCard.setBaselineAligned(false)")
                && msgHeaderSrc.contains("row.setBaselineAligned(false)")
                && drawerStyleSrc.contains("box.setBaselineAligned(false)"),
            "Weighted horizontal LinearLayouts disable baselineAligned to prevent Pass-1 UNSPECIFIED double measurement");
        check(!paraTv.contains("getDesiredWidth(") && !paraTv.contains("getBaseline()")
                && !paraTv.contains("public CharSequence getText()"),
            "ParagraphTextView keeps TextView measure/baseline/getText semantics intact (no self-draw state desync)");
        check(codeViewSrc.contains("suppressInitialAwaken") && codeViewSrc.contains("awakenScrollBars()")
                && codeViewSrc.contains("awakenScrollBars(int d, boolean inv)")
                && tableViewSrc.contains("suppressInitialAwaken") && tableViewSrc.contains("awakenScrollBars(int startDelay, boolean invalidate)"),
            "CodeBlockView.TrackScrollView and TableBlockView suppress unsolicited attach-time scrollbar fade wakeups via 2-arg awakenScrollBars");

        // 14. Tier 1 caller cleanup + Tier 2/3 motion preservation
        String drawerNavCode = stripJavaCommentsAndStrings(readSrc("android/java/ha/chi/mia/ui/drawer/DrawerNavViews.java"));
        check(!drawerNavCode.contains(".animate()"),
            "DrawerNavViews removed Tier 1 navSubRow .animate() slide-in");

        String[] removedCalls = {
            "popIn(", "sheetSlideIn(", "dialogFadeScaleIn(",
            "rotateTo(", "fadeScaleVisible(", "bounceTick(", "staggerRevealRow("
        };
        for (String rel : new String[] {
            "android/java/ha/chi/mia/ui/drawer/DrawerNavViews.java",
            "android/java/ha/chi/mia/ui/composer/ComposerPopups.java",
            "android/java/ha/chi/mia/ui/drawer/DrawerDialogs.java",
            "android/java/ha/chi/mia/ui/shell/QuotaPopoverHelper.java",
            "android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java",
            "android/java/ha/chi/mia/ui/shell/ChatTopbarMenu.java",
            "android/java/ha/chi/mia/ui/chat/blocks/MsgFooterBinder.java",
            "android/java/ha/chi/mia/ui/drawer/DrawerRowBinder.java"
        }) {
            String code = stripJavaCommentsAndStrings(readSrc(rel));
            for (String fn : removedCalls) {
                check(!code.contains(fn), rel + " does not call removed UiMotion." + fn);
            }
        }

        // Tier 2 & Tier 3 UiMotion reflection checks
        check(hasMethod(UiMotion.class, "enabled"), "UiMotion.enabled() preserved");
        check(hasMethod(UiMotion.class, "drawerSlideIn", View.class, View.class, boolean.class),
            "UiMotion.drawerSlideIn(View, View, boolean) preserved");
        check(hasMethod(UiMotion.class, "drawerSlideOut", View.class, View.class, boolean.class, Runnable.class),
            "UiMotion.drawerSlideOut(View, View, boolean, Runnable) preserved");
        check(hasMethod(UiMotion.class, "setPulseRunning", View.class, boolean.class),
            "UiMotion.setPulseRunning(View, boolean) preserved");

        // Tier 2 & Tier 3 non-UiMotion source preservation checks
        String ctxBarSrc = readSrc("android/java/ha/chi/mia/ui/shell/NativeContextBarView.java");
        check(ctxBarSrc.contains("pctAnimator") && ctxBarSrc.contains("ValueAnimator"),
            "NativeContextBarView preserves pctAnimator (ValueAnimator)");

        String markSrc = readSrc("android/java/ha/chi/mia/Mark.java");
        check(markSrc.contains("postInvalidateOnAnimation") && markSrc.contains("drawArc"),
            "Mark.java preserves cold-start three-arc logo animation");

        check(kbHelper.contains("ImeAnimationDelegate") && kbHelper.contains("WindowInsetsAnimation"),
            "NativeKeyboardHelper preserves ImeAnimationDelegate and WindowInsetsAnimation");
        check(liveDotsSrc.contains("TICK_INTERVAL_MS") && liveDotsSrc.contains("Mode.DOTS") && liveDotsSrc.contains("invalidate()"),
            "LivenessDotsView remains intact");
        check(spinSrc.contains("drawArc(") && spinSrc.contains("start()") && spinSrc.contains("isShown()"),
            "SpinRingDrawable remains intact");

        // 15. HEIF/AVIF pre-upload transcoding, ImageDecoder, UiToast, ComposerTextUtil & drawer gesture contracts
        byte[] heicHdr = new byte[] { 0, 0, 0, 24, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c', 0, 0, 0, 0, 'm', 'i', 'f', '1', 'h', 'e', 'i', 'c' };
        byte[] miafHeic = new byte[] { 0, 0, 0, 24, 'f', 't', 'y', 'p', 'm', 'i', 'a', 'f', 0, 0, 0, 0, 'm', 'i', 'f', '1', 'h', 'e', 'i', 'c' };
        byte[] avifHdr = new byte[] { 0, 0, 0, 20, 'f', 't', 'y', 'p', 'a', 'v', 'i', 'f', 0, 0, 0, 0, 'm', 'i', 'f', '1' };
        byte[] mp4Hdr = new byte[] { 0, 0, 0, 24, 'f', 't', 'y', 'p', 'm', 'p', '4', '2', 0, 0, 0, 0, 'i', 's', 'o', 'm', 'h', 'e', 'v', 'c' };
        check("heif".equals(ha.chi.mia.ImageTranscode.sniffFtypFormat(heicHdr, heicHdr.length)), "ImageTranscode detects heic major brand");
        check("heif".equals(ha.chi.mia.ImageTranscode.sniffFtypFormat(miafHeic, miafHeic.length)), "ImageTranscode detects miaf+heic compatible brand");
        check("avif".equals(ha.chi.mia.ImageTranscode.sniffFtypFormat(avifHdr, avifHdr.length)), "ImageTranscode detects avif major brand");
        check(ha.chi.mia.ImageTranscode.sniffFtypFormat(mp4Hdr, mp4Hdr.length) == null, "ImageTranscode ignores mp42 video container");
        check("comment_1.jpg".equals(ha.chi.mia.ImageTranscode.replaceExtensionWithJpg("comment_1.heic")), "replaceExtensionWithJpg rewrites .heic -> .jpg");
        check("photo.jpg".equals(ha.chi.mia.ImageTranscode.replaceExtensionWithJpg("photo")), "replaceExtensionWithJpg appends .jpg when extensionless");
        check(ha.chi.mia.ImageTranscode.isImageCandidate("a.heic", null) && !ha.chi.mia.ImageTranscode.isImageCandidate("a.mp4", "video/mp4"),
            "isImageCandidate accepts images and rejects videos");
        int[] fit = ha.chi.mia.ImageTranscode.fitWithin(8000, 4000, 4096, 4096);
        check(fit[0] == 4096 && fit[1] == 2048, "fitWithin preserves aspect ratio within bounds");
        check("巨婴模型完整解释.docx".equals(ha.chi.mia.ui.chat.blocks.NoteBinder.formatUserFilePillLabel(
                "📎 /data/user/0/ha.chi.mia/files/home/workspace/uploads/20261211092356-巨婴模型完整解释.docx")),
            "NoteBinder hides upload timestamp stamp on user file pill");

        // UiToast pure-JVM geometry & overlay API contracts
        check(UiToast.computeTopOffsetPx(90, 3f, 3f) == 276,
            "UiToast.computeTopOffsetPx uses 62dp baseline offset on standard font scale");
        check(UiToast.computeTopOffsetPx(90, 3f, 4.5f) == 324,
            "UiToast.computeTopOffsetPx scales above 62dp for large font scale (36sp + 24dp)");
        check(UiToast.computeTopOffsetPx(-12, 0f, 0f) == 62,
            "UiToast.computeTopOffsetPx clamps negative inset and invalid density safely");
        check(UiToast.computeMaxWidthPx(1440, 3f) == 1140,
            "UiToast.computeMaxWidthPx relaxes cap to 380dp on wide screens");
        check(UiToast.computeMaxWidthPx(1080, 3f) == 960,
            "UiToast.computeMaxWidthPx keeps 40dp side margins on 360dp phone");
        check(UiToast.computeMaxWidthPx(0, 2f) == 640 && UiToast.computeMaxWidthPx(160, 1f) == 160,
            "UiToast.computeMaxWidthPx handles unmeasured and narrow roots");
        check(hasMethod(UiToast.class, "bindDialog", android.app.Dialog.class)
                && hasMethod(UiToast.class, "registerOverlayHost", android.view.ViewGroup.class)
                && hasMethod(UiToast.class, "unregisterOverlayHost", android.view.ViewGroup.class),
            "UiToast exposes Dialog & overlay host stack APIs");
        check(hasMethod(UiMotion.class, "drawerSlideIn", View.class, View.class, boolean.class, float.class),
            "UiMotion exposes drawerSlideIn overload with explicit widthPx");

        // ComposerTextUtil timestamp & uploads direct-parent boundary contracts
        check("report.pdf".equals(ComposerTextUtil.stripUploadStamp("20261211092356-report.pdf"))
                && "a.txt".equals(ComposerTextUtil.stripUploadStamp("20260101000000-a.txt"))
                && "z.png".equals(ComposerTextUtil.stripUploadStamp("20261231235959-z.png")),
            "stripUploadStamp strips valid calendar timestamps");
        for (String badStamp : new String[] {
            "20260011092356-a.pdf", "20261311092356-a.pdf",
            "20261200092356-a.pdf", "20261232092356-a.pdf",
            "20261211242356-a.pdf", "20261211096056-a.pdf", "20261211092360-a.pdf",
            "20261211092356-   ", "20261211092356-.", "20261211092356-..", "20261211092356-.docx"
        }) {
            check(badStamp.equals(ComposerTextUtil.stripUploadStamp(badStamp)),
                "stripUploadStamp preserves invalid/unsafe name: " + badStamp);
        }
        check("doc.pdf".equals(ComposerTextUtil.displayAttachmentName("/ws/uploads/20261211092356-doc.pdf", ""))
                && "doc.pdf".equals(ComposerTextUtil.displayAttachmentName("C:\\ws\\uploads\\20261211092356-doc.pdf", ""))
                && "doc.pdf".equals(ComposerTextUtil.displayAttachmentName("/ws/uploads/20261211092356-doc.pdf/", "")),
            "displayAttachmentName strips direct uploads children across slash, backslash and trailing slash");
        check("20261211092356-doc.pdf".equals(ComposerTextUtil.displayAttachmentName("/project/uploads/sub/20261211092356-doc.pdf", ""))
                && "20261211092356-doc.pdf".equals(ComposerTextUtil.displayAttachmentName("/project/my-uploads/20261211092356-doc.pdf", "")),
            "displayAttachmentName does not strip nested subdirs under uploads or unrelated dirs");
        check(ComposerTextUtil.isImagePath("favicon.ico"), "ComposerTextUtil.isImagePath recognizes .ico");

        // UiToast / overlay / Toast migration / drawer gesture structural regressions
        String uiToastSrc = readSrc("android/java/ha/chi/mia/ui/theme/UiToast.java");
        check(uiToastSrc.contains("class Api30") && uiToastSrc.contains("class Api28")
                && uiToastSrc.contains("WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()")
                && uiToastSrc.contains("setMaxLines(4)") && uiToastSrc.contains("announceForAccessibility")
                && uiToastSrc.contains("private boolean showing;")
                && uiToastSrc.contains("ThemeDialogHelper.applyLowElevation("),
            "UiToast isolates Api30/Api28 insets, allows 4 lines, announces for TalkBack, tracks showing and uses low elevation");
        String formKitSrc = readSrc("android/java/ha/chi/mia/ui/widgets/FormControlsKit.java");
        check(formKitSrc.contains("UiToast.bindDialog(dialog)"),
            "GoldenDialog binds itself to UiToast overlay stack");
        String quotaPopSrc = readSrc("android/java/ha/chi/mia/ui/shell/QuotaPopoverHelper.java");
        check(quotaPopSrc.contains("UiToast.registerOverlayHost(") && quotaPopSrc.contains("UiToast.unregisterOverlayHost("),
            "QuotaPopoverHelper registers and unregisters its popup overlay host with UiToast");

        String actionsSrc = readSrc("android/java/ha/chi/mia/ui/shell/NativeWorkspaceActions.java");
        check(actionsSrc.contains("UiToast.show(") && !actionsSrc.contains("Toast.makeText("),
            "NativeWorkspaceActions uses top-anchored UiToast instead of bottom system Toast");
        check(composer.contains("UiToast.show(") && !composer.contains("Toast.makeText("),
            "ComposerView uses top-anchored UiToast instead of bottom system Toast");
        for (String rel : new String[] {
            "android/java/ha/chi/mia/MainBridgeShareHelper.java",
            "android/java/ha/chi/mia/ui/shell/NativeBridgeEventsHelper.java",
            "android/java/ha/chi/mia/ui/widgets/PermCardActionsHelper.java",
            "android/java/ha/chi/mia/ui/shell/NativeUiSyncHelper.java",
            "android/java/ha/chi/mia/ui/shell/PathSaveAsStore.java",
            "android/java/ha/chi/mia/ui/files/WorkspaceFilesController.java",
            "android/java/ha/chi/mia/ui/files/WorkspaceGitPanel.java",
            "android/java/ha/chi/mia/ui/files/WorkspaceArchivePanel.java",
            "android/java/ha/chi/mia/ui/web/TerminalCanvas.java",
            "android/java/ha/chi/mia/ui/web/TerminalPaneChrome.java"
        }) {
            String src = readSrc(rel);
            check(!src.contains("Toast.makeText(") && (src.contains("UiToast.show(") || src.contains("UiToast.showLong(")),
                rel + " migrated all Toast.makeText calls to UiToast");
        }

        String drawerHostSrc = readSrc("android/java/ha/chi/mia/ui/shell/NativeWorkspaceDrawerHost.java");
        int syncPos = drawerHostSrc.indexOf("void syncDrawerPlacement(");
        int dockedCleanupPos = drawerHostSrc.indexOf("if (docked) {", syncPos);
        int overlayGuardPos = drawerHostSrc.indexOf("if (overlayShown == overlay) return;", syncPos);
        check(syncPos > 0 && dockedCleanupPos > syncPos && overlayGuardPos > dockedCleanupPos
                && drawerHostSrc.contains("UiMotion.drawerSlideIn(overlayPanel, scrimView, rtl, overlayWidthPx)")
                && drawerHostSrc.contains("applySwipeVisuals()"),
            "NativeWorkspaceDrawerHost unconditionally cleans overlay when docked before overlayShown guard and refreshes swipe visuals");

        String swipeHelperSrc = readSrc("android/java/ha/chi/mia/ui/shell/OverlayDrawerSwipeHelper.java");
        int beginCandPos = swipeHelperSrc.indexOf("private void beginCandidate(");
        int revertPos = swipeHelperSrc.indexOf("if (isDragging()) cancelDragRevert();", beginCandPos);
        int pointerChkPos = swipeHelperSrc.indexOf("ev.getPointerCount()", beginCandPos);
        check(beginCandPos > 0 && revertPos > beginCandPos && pointerChkPos > revertPos,
            "OverlayDrawerSwipeHelper.beginCandidate reverts any lingering drag before starting a new candidate");
    }
}
