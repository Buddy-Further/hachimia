package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.chat.core.ChatLiveFooterHelper;
import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UiBlock;

import java.util.List;
import java.util.Map;

/**
 * 纯 JVM ChatLivenessTracker 阶段映射与流式生命周期回归单测（Tier-2 随 sh scripts/java-tests.sh 执行）。
 */
public final class ChatLivenessTrackerTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static ChatState stateWith(boolean liveStreaming, boolean compacting, List<UiBlock> blocks) {
        return ChatState.initial(1L, "s1", "Test")
            .withDocument(new BlockReducer.Document(1, blocks, Map.of()), liveStreaming)
            .withContextUsage(new ContextUsageState(10_000, 100_000, 80_000, compacting));
    }

    public static void main(String[] args) {
        testToFooterPhaseMapping();
        testTrackerLifecycleEvents();
        testRtA06RunEndAndAcpSwitch();

        System.out.println("PASS ChatLivenessTrackerTest (" + passed + " assertions)");
    }

    private static void testToFooterPhaseMapping() {
        ParagraphBlock user = new ParagraphBlock("u1:0", "u1", "user", "body", 0, 0, "", false, "hello", List.of());
        MsgHeaderBlock head = new MsgHeaderBlock("a1:head", "a1", "assistant", "Claude", "", true);
        MsgFooterBlock foot = new MsgFooterBlock("a1:foot", "a1", "assistant", "", "", true);
        DividerBlock div = new DividerBlock("a1:div", "a1", "assistant");
        ParagraphBlock reply = new ParagraphBlock("a1:0", "a1", "assistant", "body", 0, 0, "", false, "world", List.of());

        // 1. IDLE when neither TurnPhase nor ChatState is live
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.IDLE, null)
                == ChatLiveFooterHelper.Phase.IDLE,
            "IDLE + null -> Phase.IDLE");
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.IDLE,
                stateWith(false, false, List.of(user, reply)))
                == ChatLiveFooterHelper.Phase.IDLE,
            "IDLE + non-live ChatState -> Phase.IDLE");

        // 2. WAITING when live without assistant content blocks
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.WAITING_DOTS, null)
                == ChatLiveFooterHelper.Phase.WAITING,
            "WAITING_DOTS + null -> Phase.WAITING");
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.WAITING_DOTS,
                stateWith(true, false, List.of(user, head, foot, div)))
                == ChatLiveFooterHelper.Phase.WAITING,
            "WAITING_DOTS + user/header/footer/divider only -> Phase.WAITING");

        // 3. THINKING when latest active tool entry is think / thinking and running
        ToolEntry runningThink = new ToolEntry("t1", "think", "Thinking", "思考中", "", "", "running");
        ToolGroupBlock tgThink = new ToolGroupBlock("a1:tg1", "a1", "assistant", "思考", "1", "running", false,
            List.of(runningThink));
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgThink)))
                == ChatLiveFooterHelper.Phase.THINKING,
            "running kind=think -> Phase.THINKING");

        ToolEntry runningThinking = new ToolEntry("t2", "thinking", "Thinking", "深度思考", "", "", "running");
        ToolGroupBlock tgThinking = new ToolGroupBlock("a1:tg2", "a1", "assistant", "思考", "1", "running", false,
            List.of(runningThinking));
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgThinking)))
                == ChatLiveFooterHelper.Phase.THINKING,
            "running kind=thinking -> Phase.THINKING");

        // 4. TOOLING when latest active tool entry is non-think running tool, or group status == running
        ToolEntry runningShell = new ToolEntry("t3", "shell", "Bash", "ls", "", "", "running");
        ToolGroupBlock tgShell = new ToolGroupBlock("a1:tg3", "a1", "assistant", "工具", "1", "running", false,
            List.of(runningThink.withResult(true, false, "done"), runningShell));
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgShell)))
                == ChatLiveFooterHelper.Phase.TOOLING,
            "running kind=shell -> Phase.TOOLING");

        ToolGroupBlock tgGroupRunning = new ToolGroupBlock("a1:tg4", "a1", "assistant", "工具", "1", "running", false,
            List.of());
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgGroupRunning)))
                == ChatLiveFooterHelper.Phase.TOOLING,
            "group status=running with empty items -> Phase.TOOLING");

        // 4b. background subagent ToolEntry / ToolGroupBlock must NOT trigger Phase.TOOLING
        ToolEntry bgEntry = new ToolEntry("t_bg", "tool", "invoke_subagent", "Researcher", "", "", "background");
        ToolGroupBlock tgBg = new ToolGroupBlock("a1:tg_bg", "a1", "assistant", "1 个步骤", "委派 · Researcher", "background", false,
            List.of(bgEntry));
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgBg)))
                == ChatLiveFooterHelper.Phase.STREAMING,
            "background tool entry does NOT trigger Phase.TOOLING while streaming");
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.IDLE,
                stateWith(false, false, List.of(user, tgBg)))
                == ChatLiveFooterHelper.Phase.IDLE,
            "background tool entry after run_end returns Phase.IDLE (not stuck in TOOLING)");

        // 5. STREAMING when assistant prose or completed tools exist in current turn
        ToolGroupBlock tgDone = new ToolGroupBlock("a1:tg5", "a1", "assistant", "工具", "1", "done", false,
            List.of(runningShell.withResult(true, false, "ok")));
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, false, List.of(user, tgDone, reply)))
                == ChatLiveFooterHelper.Phase.STREAMING,
            "completed tool + assistant prose -> Phase.STREAMING");

        // Prior turn running tool does not bleed past a new user turn
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.WAITING_DOTS,
                stateWith(true, false, List.of(tgThink, user)))
                == ChatLiveFooterHelper.Phase.WAITING,
            "prior turn tool before new user turn -> Phase.WAITING");

        // 6. COMPACTING takes priority from either TurnPhase.COMPACTING or ContextUsageState.compacting()
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.COMPACTING,
                stateWith(true, false, List.of(user, reply)))
                == ChatLiveFooterHelper.Phase.COMPACTING,
            "TurnPhase.COMPACTING -> Phase.COMPACTING");
        check(ChatLivenessTracker.toFooterPhase(ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
                stateWith(true, true, List.of(user, tgShell)))
                == ChatLiveFooterHelper.Phase.COMPACTING,
            "state.contextUsage().compacting() overrides active phase -> Phase.COMPACTING");
    }

    private static void testTrackerLifecycleEvents() {
        ChatLivenessTracker tracker = new ChatLivenessTracker();
        ChatState idleState = stateWith(false, false, List.of());
        check(tracker.footerPhase(idleState) == ChatLiveFooterHelper.Phase.IDLE,
            "fresh tracker footerPhase is IDLE");

        tracker.beginPendingNewSend();
        check(tracker.phase() == ChatLivenessTracker.TurnPhase.WAITING_DOTS
                && tracker.footerPhase(idleState) == ChatLiveFooterHelper.Phase.WAITING,
            "beginPendingNewSend sets WAITING_DOTS -> Phase.WAITING");

        tracker.onAcceptedEvent(new NativeStreamEvent.RunLifecycle("run_start", "s1", "r1", false));
        check(tracker.phase() == ChatLivenessTracker.TurnPhase.WAITING_DOTS,
            "run_start keeps WAITING_DOTS");

        tracker.onAcceptedEvent(new NativeStreamEvent.Compacting("s1", "r1"));
        check(tracker.phase() == ChatLivenessTracker.TurnPhase.COMPACTING
                && tracker.footerPhase(idleState) == ChatLiveFooterHelper.Phase.COMPACTING,
            "Compacting sets TurnPhase.COMPACTING -> Phase.COMPACTING");

        tracker.onAcceptedEvent(new NativeStreamEvent.Usage("s1", "r1", 12_000, 100_000));
        check(tracker.phase() == ChatLivenessTracker.TurnPhase.STREAMING_TAIL,
            "Usage after Compacting transitions to STREAMING_TAIL");

        tracker.onAcceptedEvent(new NativeStreamEvent.RunLifecycle("run_end", "s1", "r1", false));
        check(tracker.phase() == ChatLivenessTracker.TurnPhase.IDLE
                && tracker.footerPhase(idleState) == ChatLiveFooterHelper.Phase.IDLE,
            "run_end returns tracker to IDLE");

        // Post-run_end AgEvent(k="done") / SubDoneEvent transitions background -> done in BlockReducer without triggering TOOLING
        ToolEntry bgEntry = new ToolEntry("t_bg", "tool", "invoke_subagent", "Researcher", "", "", "background");
        ToolGroupBlock tgBg = new ToolGroupBlock("a1:tg_bg", "a1", "assistant", "1 个步骤", "委派 · Researcher", "background", false,
            List.of(bgEntry));
        BlockReducer.Document docAfterEnd = new BlockReducer.Document(1, List.of(tgBg), Map.of());
        BlockReducer.Document docAfterSubDone = BlockReducer.applyEvent(docAfterEnd,
            new NativeStreamEvent.SubDoneEvent("s1", "ag1", "t_bg", "done", true, "finished", ""));
        ChatState afterSubState = stateWith(false, false, docAfterSubDone.blocks());
        check("done".equals(((ToolGroupBlock) docAfterSubDone.blocks().get(0)).status())
                && tracker.footerPhase(afterSubState) == ChatLiveFooterHelper.Phase.IDLE,
            "post-run_end SubDoneEvent settles background tool to done and keeps tracker IDLE");

        // resolveFooterState propagates slow() for silent >=90s bg tasks
        long nowMs = 10_000_000L;
        LiveStatusModels.BgTaskInfo silentBg = new LiveStatusModels.BgTaskInfo(
            "bg1", "agent", "Researcher", "", 512L, nowMs - 150_000L, nowMs - 95_000L, 0L, false, true);
        LiveStatusModels.ActiveRunInfo runInfo = new LiveStatusModels.ActiveRunInfo(
            "r1", "c1", "s1", "hi", "/ws", "", nowMs - 150_000L, false, false, "default", List.of(), List.of(silentBg));
        tracker.updateBgTasks(runInfo, List.of(silentBg));
        tracker.beginPendingNewSend();
        ChatLiveFooterHelper.FooterState slowFooter = tracker.resolveFooterState(stateWith(true, false, List.of(tgBg)), nowMs);
        check(slowFooter.slow() && slowFooter.label().contains("静默"),
            "ChatLivenessTracker.resolveFooterState propagates slow=true for >=90s silent bg task: " + slowFooter.label());
    }

    private static void testRtA06RunEndAndAcpSwitch() {
        ChatLivenessTracker tracker = new ChatLivenessTracker();
        // Turn 1: run_start -> run_end must clear trackedRunId
        tracker.setTrackedRunId("r1");
        tracker.onAcceptedEvent(new NativeStreamEvent.RunLifecycle("run_start", "A", "r1", false));
        tracker.onAcceptedEvent(new NativeStreamEvent.RunLifecycle("run_end", "A", "r1", false));
        check(tracker.trackedRunId().isEmpty(),
            "RT-A06: run_end clears trackedRunId (got '" + tracker.trackedRunId() + "')");

        // Turn 2: queued/background run r2 on A triggers ACP switch A -> B
        NativeStreamEvent.SessionSwitched sw = new NativeStreamEvent.SessionSwitched("r2", "A", "B");
        check(tracker.matchesSessionSwitch("A", sw),
            "RT-A06: Turn 2 SessionSwitched(A->B) matches after Turn 1 run_end");
        tracker.adoptTrackedRunIdIfEmpty(sw.runId());
        check("r2".equals(tracker.trackedRunId()), "RT-A06: adopts switched runId r2");
        check(tracker.matchesCurrentView("A", "B", "r2"),
            "RT-A06: r2 delta with sid=B matches while store is transitioning from A");

        // Even if trackedRunId still holds stale r1 on A, fromSessionId==A must allow A->B switch
        tracker.setTrackedRunId("r1");
        check(tracker.matchesSessionSwitch("A", new NativeStreamEvent.SessionSwitched("r2", "A", "B")),
            "RT-A06: curSid==fromSessionId allows SessionSwitched even when trackedRunId is stale");

        // Isolation: user on C (reset) or on B with rB must NOT be hijacked by unrelated runs
        tracker.reset();
        check(!tracker.matchesSessionSwitch("C", new NativeStreamEvent.SessionSwitched("r1", "A", "B")),
            "RT-A06 defense: user on C rejects SessionSwitched(A->B)");
        tracker.setTrackedRunId("rB");
        check(!tracker.matchesSessionSwitch("B", new NativeStreamEvent.SessionSwitched("r-other", "A", "B")),
            "RT-A06 defense: user on B with rB rejects unrelated SessionSwitched(r-other, A->B)");

        // GlobalListener default onSessionSwitched delegates to onSessionAdopted(toSid)
        final String[] adopted = { "" };
        NativeChatController.GlobalListener compatListener = new NativeChatController.GlobalListener() {
            @Override public void onGlobalStreamEvent(NativeStreamEvent ev) {}
            @Override public void onSessionAdopted(String newSessionId) { adopted[0] = newSessionId; }
            @Override public void onAgentsUpdated() {}
            @Override public void onBookmarksUpdated() {}
            @Override public void onJumpLanded(int blockIndex, String toastMsg) {}
        };
        compatListener.onSessionSwitched("A", "B");
        check("B".equals(adopted[0]), "RT-A06: GlobalListener.onSessionSwitched default delegates to onSessionAdopted");
    }
}
