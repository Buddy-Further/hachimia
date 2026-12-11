package ha.chi.mia.ui.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** /api/native/events 增量流事件模型（纯 JVM 不可变 sealed 层级，含 P2 实时状态/任务/权限/模型/书签事件）。 */
public sealed interface NativeStreamEvent permits
    NativeStreamEvent.Hello,
    NativeStreamEvent.Sync,
    NativeStreamEvent.PatchBlocks,
    NativeStreamEvent.UpdateBlock,
    NativeStreamEvent.ResetMsg,
    NativeStreamEvent.ResetLive,
    NativeStreamEvent.SessionCreated,
    NativeStreamEvent.SessionMeta,
    NativeStreamEvent.SessionsChanged,
    NativeStreamEvent.SessionGone,
    NativeStreamEvent.RunLifecycle,
    NativeStreamEvent.StateSnapshot,
    NativeStreamEvent.TasksUpdate,
    NativeStreamEvent.PermModeChanged,
    NativeStreamEvent.SessionModelChanged,
    NativeStreamEvent.BookmarksChanged,
    NativeStreamEvent.Usage,
    NativeStreamEvent.Compacted,
    NativeStreamEvent.Compacting,
    NativeStreamEvent.QuotaSignal,
    NativeStreamEvent.BillingSignal,
    NativeStreamEvent.RunTokens,
    NativeStreamEvent.AgEvent,
    NativeStreamEvent.SubDoneEvent,
    NativeStreamEvent.SessionSwitched,
    NativeStreamEvent.SchedSignal,
    NativeStreamEvent.CapsUpdated,
    NativeStreamEvent.Heartbeat {

    record Hello(
        String boot,
        String cid,
        long busSeq,
        int schemaEpoch,
        boolean resume,
        LiveStatusModels.LiveSnapshot snapshot
    ) implements NativeStreamEvent {
        public Hello {
            boot = UiBlock.safe(boot);
            cid = UiBlock.safe(cid);
            snapshot = snapshot == null ? LiveStatusModels.LiveSnapshot.EMPTY : snapshot;
        }

        public Hello(String boot, String cid, long busSeq, int schemaEpoch, boolean resume) {
            this(boot, cid, busSeq, schemaEpoch, resume, LiveStatusModels.LiveSnapshot.EMPTY);
        }
    }

    record Sync(int schemaEpoch) implements NativeStreamEvent {}

    record PatchBlocks(
        String sessionId,
        String runId,
        String msgId,
        int schemaEpoch,
        int fromIndex,
        int deleteCount,
        List<UiBlock> blocks
    ) implements NativeStreamEvent {
        public PatchBlocks {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            msgId = UiBlock.safe(msgId);
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
        }
    }

    record UpdateBlock(
        String sessionId,
        String runId,
        String msgId,
        int schemaEpoch,
        String blockId,
        Map<String, Object> patch
    ) implements NativeStreamEvent {
        public UpdateBlock {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            msgId = UiBlock.safe(msgId);
            blockId = UiBlock.safe(blockId);
            patch = patch == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(patch));
        }
    }

    record ResetMsg(String sessionId, String runId, String msgId, int schemaEpoch, List<UiBlock> blocks) implements NativeStreamEvent {
        public ResetMsg {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            msgId = UiBlock.safe(msgId);
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
        }
    }

    record ResetLive(int schemaEpoch) implements NativeStreamEvent {}

    record SessionCreated(String sessionId, String runId, String cwd) implements NativeStreamEvent {
        public SessionCreated {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            cwd = UiBlock.safe(cwd);
        }
    }

    record SessionMeta(String sessionId, String op, String title, long pinned, boolean misc) implements NativeStreamEvent {}

    record SessionsChanged(String op, List<String> ids, String cwd) implements NativeStreamEvent {
        public SessionsChanged(String op, List<String> ids) {
            this(op, ids, "");
        }
        public SessionsChanged {
            op = UiBlock.safe(op);
            ids = ids == null ? List.of() : List.copyOf(ids);
            cwd = UiBlock.safe(cwd);
        }
    }

    record SessionGone(String sessionId) implements NativeStreamEvent {}

    record RunLifecycle(
        String kind,
        String sessionId,
        String runId,
        boolean aborted,
        long durationMs,
        int contextTokens,
        int contextWindow,
        int outputTokens
    ) implements NativeStreamEvent {
        public RunLifecycle {
            kind = UiBlock.safe(kind);
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            durationMs = Math.max(0L, durationMs);
            contextTokens = contextTokens < 0 ? -1 : contextTokens;
            contextWindow = Math.max(0, contextWindow);
            outputTokens = Math.max(0, outputTokens);
        }

        public RunLifecycle(String kind, String sessionId, String runId, boolean aborted) {
            this(kind, sessionId, runId, aborted, 0L, -1, 0, 0);
        }
    }

    record StateSnapshot(LiveStatusModels.LiveSnapshot snapshot) implements NativeStreamEvent {
        public StateSnapshot {
            snapshot = snapshot == null ? LiveStatusModels.LiveSnapshot.EMPTY : snapshot;
        }
    }

    record TasksUpdate(String sessionId, List<LiveStatusModels.TaskItem> tasks) implements NativeStreamEvent {
        public TasksUpdate {
            sessionId = UiBlock.safe(sessionId);
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }

    record PermModeChanged(String mode, String sessionId, String runId) implements NativeStreamEvent {
        public PermModeChanged(String mode) {
            this(mode, "", "");
        }

        public PermModeChanged {
            mode = UiBlock.safe(mode);
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
        }
    }

    record SessionModelChanged(String sessionId, String model, String effort, String provider) implements NativeStreamEvent {
        public SessionModelChanged {
            sessionId = UiBlock.safe(sessionId);
            model = UiBlock.safe(model);
            effort = UiBlock.safe(effort);
            provider = UiBlock.safe(provider);
        }
    }

    record BookmarksChanged(String sessionId, String op) implements NativeStreamEvent {
        public BookmarksChanged {
            sessionId = UiBlock.safe(sessionId);
            op = UiBlock.safe(op);
        }
    }

    record Usage(String sessionId, String runId, int contextTokens, int contextWindow) implements NativeStreamEvent {
        public Usage {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            contextTokens = contextTokens < 0 ? -1 : contextTokens;
            contextWindow = Math.max(0, contextWindow);
        }
    }

    record Compacted(String sessionId, String runId, int postTokens) implements NativeStreamEvent {
        public Compacted {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            postTokens = postTokens < 0 ? -1 : postTokens;
        }
    }

    record Compacting(String sessionId, String runId) implements NativeStreamEvent {
        public Compacting {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
        }
    }

    record QuotaSignal() implements NativeStreamEvent {}

    record BillingSignal() implements NativeStreamEvent {}

    record RunTokens(String sessionId, String runId, int out) implements NativeStreamEvent {
        public RunTokens {
            sessionId = UiBlock.safe(sessionId);
            runId = UiBlock.safe(runId);
            out = Math.max(0, out);
        }
    }

    record AgEvent(
        String k,
        String sessionId,
        String id,
        String name,
        String by,
        String status,
        String why,
        String file,
        long at
    ) implements NativeStreamEvent {
        public AgEvent {
            k = UiBlock.safe(k);
            sessionId = UiBlock.safe(sessionId);
            id = UiBlock.safe(id);
            name = UiBlock.safe(name);
            by = UiBlock.safe(by);
            status = UiBlock.safe(status);
            why = UiBlock.safe(why);
            file = UiBlock.safe(file);
            at = Math.max(0L, at);
        }
    }

    record SubDoneEvent(
        String sessionId,
        String id,
        String toolId,
        String status,
        boolean ok,
        String summary,
        String error
    ) implements NativeStreamEvent {
        public SubDoneEvent {
            sessionId = UiBlock.safe(sessionId);
            id = UiBlock.safe(id);
            toolId = UiBlock.safe(toolId);
            status = UiBlock.safe(status);
            summary = UiBlock.safe(summary);
            error = UiBlock.safe(error);
        }
    }

    record SessionSwitched(String runId, String fromSessionId, String sessionId) implements NativeStreamEvent {
        public SessionSwitched {
            runId = UiBlock.safe(runId);
            fromSessionId = UiBlock.safe(fromSessionId);
            sessionId = UiBlock.safe(sessionId);
        }
    }

    record SchedSignal(String kind, String taskId, String runId, String status) implements NativeStreamEvent {
        public SchedSignal {
            kind = UiBlock.safe(kind);
            taskId = UiBlock.safe(taskId);
            runId = UiBlock.safe(runId);
            status = UiBlock.safe(status);
        }
    }

    record CapsUpdated() implements NativeStreamEvent {}

    record Heartbeat(String rawType) implements NativeStreamEvent {}
}
