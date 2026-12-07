package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.UiBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * 聊天活跃态与新建会话 Run 绑定追踪器（从 NativeChatController 拆分，≤ 450 行）：
 * - 维护 trackedRunId、awaitingNewRunId 与首轮发送尚未拿到 runId 前的暂存事件队列；
 * - 统一判定 run 级事件（含 Usage / Compacted / Compacting）归属与当前视图匹配；
 * - 追踪活跃轮次阶段（IDLE / WAITING_DOTS / STREAMING_TAIL / COMPACTING）及起始时间戳。
 */
final class ChatLivenessTracker {
    enum TurnPhase { IDLE, WAITING_DOTS, STREAMING_TAIL, COMPACTING }

    private volatile String trackedRunId = "";
    private volatile boolean awaitingNewRunId;
    private volatile TurnPhase phase = TurnPhase.IDLE;
    private volatile long liveTurnStartedAtMs;
    private final List<NativeStreamEvent> pendingNewEvents = new ArrayList<>();

    String trackedRunId() { return trackedRunId; }
    boolean awaitingNewRunId() { return awaitingNewRunId; }
    TurnPhase phase() { return phase; }
    long liveTurnStartedAtMs() { return liveTurnStartedAtMs; }
    boolean isLive() { return phase != TurnPhase.IDLE; }

    void reset() {
        trackedRunId = "";
        synchronized (pendingNewEvents) {
            awaitingNewRunId = false;
            pendingNewEvents.clear();
        }
        phase = TurnPhase.IDLE;
        liveTurnStartedAtMs = 0L;
    }

    void beginPendingNewSend() {
        synchronized (pendingNewEvents) {
            awaitingNewRunId = true;
            pendingNewEvents.clear();
        }
        phase = TurnPhase.WAITING_DOTS;
        if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
    }

    void cancelPendingNewSend() {
        synchronized (pendingNewEvents) {
            awaitingNewRunId = false;
            pendingNewEvents.clear();
        }
        if (trackedRunId.isEmpty()) {
            phase = TurnPhase.IDLE;
            liveTurnStartedAtMs = 0L;
        }
    }

    List<NativeStreamEvent> setTrackedRunId(String runId) {
        this.trackedRunId = runId == null ? "" : runId;
        List<NativeStreamEvent> replay = null;
        synchronized (pendingNewEvents) {
            awaitingNewRunId = false;
            if (!this.trackedRunId.isEmpty() && !pendingNewEvents.isEmpty()) {
                replay = new ArrayList<>(pendingNewEvents);
            }
            pendingNewEvents.clear();
        }
        if (!this.trackedRunId.isEmpty() && phase == TurnPhase.IDLE) {
            phase = TurnPhase.WAITING_DOTS;
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        }
        return replay == null ? List.of() : replay;
    }

    boolean bufferIfAwaitingRun(String curSid, NativeStreamEvent ev) {
        if (ev == null || !curSid.isEmpty() || !trackedRunId.isEmpty() || !awaitingNewRunId || !isRunScopedEvent(ev)) {
            return false;
        }
        synchronized (pendingNewEvents) {
            if (awaitingNewRunId && pendingNewEvents.size() < 128) {
                pendingNewEvents.add(ev);
                return true;
            }
        }
        return false;
    }

    static boolean isRunScopedEvent(NativeStreamEvent ev) {
        return ev instanceof NativeStreamEvent.PatchBlocks
            || ev instanceof NativeStreamEvent.UpdateBlock
            || ev instanceof NativeStreamEvent.ResetMsg
            || ev instanceof NativeStreamEvent.RunLifecycle
            || ev instanceof NativeStreamEvent.Usage
            || ev instanceof NativeStreamEvent.Compacted
            || ev instanceof NativeStreamEvent.Compacting;
    }

    boolean matchesCurrentView(String curSid, String evSid, String evRunId) {
        if (curSid != null && !curSid.isEmpty()) {
            if (evSid != null && !evSid.isEmpty()) return curSid.equals(evSid);
            return !trackedRunId.isEmpty() && trackedRunId.equals(evRunId);
        }
        return !trackedRunId.isEmpty() && trackedRunId.equals(evRunId);
    }

    void onAcceptedEvent(NativeStreamEvent ev) {
        if (ev instanceof NativeStreamEvent.RunLifecycle rl) {
            if ("run_start".equals(rl.kind())) {
                if (phase == TurnPhase.IDLE) phase = TurnPhase.WAITING_DOTS;
                if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
            } else {
                phase = TurnPhase.IDLE;
                liveTurnStartedAtMs = 0L;
            }
        } else if (ev instanceof NativeStreamEvent.Compacting) {
            phase = TurnPhase.COMPACTING;
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        } else if (ev instanceof NativeStreamEvent.Usage || ev instanceof NativeStreamEvent.Compacted) {
            if (phase == TurnPhase.COMPACTING) {
                phase = TurnPhase.STREAMING_TAIL;
            }
        } else if (ev instanceof NativeStreamEvent.PatchBlocks pb) {
            if (hasAssistantContent(pb.blocks())) {
                phase = TurnPhase.STREAMING_TAIL;
            } else if (phase == TurnPhase.IDLE) {
                phase = TurnPhase.WAITING_DOTS;
            }
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        } else if (ev instanceof NativeStreamEvent.UpdateBlock || ev instanceof NativeStreamEvent.ResetMsg) {
            if (phase == TurnPhase.IDLE || phase == TurnPhase.WAITING_DOTS) {
                phase = TurnPhase.STREAMING_TAIL;
            }
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        }
    }

    void syncFromState(ChatState state) {
        if (state == null) return;
        if (state.contextUsage().compacting()) {
            phase = TurnPhase.COMPACTING;
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        } else if (state.liveStreaming()) {
            phase = hasAssistantContentInLiveTurn(state.blocks())
                ? TurnPhase.STREAMING_TAIL
                : TurnPhase.WAITING_DOTS;
            if (liveTurnStartedAtMs == 0L) liveTurnStartedAtMs = System.currentTimeMillis();
        } else {
            phase = TurnPhase.IDLE;
            liveTurnStartedAtMs = 0L;
        }
    }

    private static boolean hasAssistantContentInLiveTurn(List<UiBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) return false;
        for (int i = blocks.size() - 1; i >= 0; i--) {
            UiBlock b = blocks.get(i);
            if (b == null) continue;
            if ("user".equals(b.role())) break;
            if (isAssistantContentBlock(b)) return true;
        }
        return false;
    }

    private static boolean hasAssistantContent(List<UiBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) return false;
        for (UiBlock b : blocks) {
            if (isAssistantContentBlock(b)) return true;
        }
        return false;
    }

    private static boolean isAssistantContentBlock(UiBlock b) {
        return b != null
            && "assistant".equals(b.role())
            && !(b instanceof MsgHeaderBlock)
            && !(b instanceof MsgFooterBlock)
            && !(b instanceof DividerBlock);
    }
}
