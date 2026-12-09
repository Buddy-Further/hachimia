package ha.chi.mia.ui.model;

import java.util.Map;

/**
 * 纯 JVM /api/native/events 流事件解码器（从 BlockCodec 拆分，防单文件超 300 行）。
 */
public final class StreamEventCodec {
    private StreamEventCodec() {}

    public static NativeStreamEvent decodeStreamEvent(String json) {
        return decodeStreamEventObj(MiniJson.asObj(MiniJson.parse(json)));
    }

    public static NativeStreamEvent decodeStreamEventObj(Map<String, Object> m) {
        String type = MiniJson.str(m, "type", "");
        return switch (type) {
            case "hello" -> new NativeStreamEvent.Hello(
                MiniJson.str(m, "boot", ""),
                MiniJson.str(m, "cid", ""),
                MiniJson.numLong(m, "busSeq", 0L),
                MiniJson.numInt(m, "schemaEpoch", 1),
                MiniJson.bool(m, "resume", false),
                LiveStatusCodec.decodeSnapshotObj(m)
            );
            case "sync" -> new NativeStreamEvent.Sync(MiniJson.numInt(m, "schemaEpoch", 1));
            case "patch_blocks" -> new NativeStreamEvent.PatchBlocks(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.str(m, "msgId", ""),
                MiniJson.numInt(m, "schemaEpoch", 1),
                MiniJson.numInt(m, "fromIndex", 0),
                MiniJson.numInt(m, "deleteCount", 0),
                BlockCodec.decodeBlockList(MiniJson.asArr(m.get("blocks")))
            );
            case "update_block" -> new NativeStreamEvent.UpdateBlock(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.str(m, "msgId", ""),
                MiniJson.numInt(m, "schemaEpoch", 1),
                MiniJson.str(m, "blockId", ""),
                MiniJson.asObj(m.get("patch"))
            );
            case "reset_msg" -> new NativeStreamEvent.ResetMsg(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.str(m, "msgId", ""),
                MiniJson.numInt(m, "schemaEpoch", 1),
                BlockCodec.decodeBlockList(MiniJson.asArr(m.get("blocks")))
            );
            case "reset_live" -> new NativeStreamEvent.ResetLive(MiniJson.numInt(m, "schemaEpoch", 1));
            case "session_meta" -> new NativeStreamEvent.SessionMeta(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "op", ""),
                MiniJson.str(m, "title", ""),
                MiniJson.numLong(m, "pinned", 0L),
                MiniJson.bool(m, "misc", false)
            );
            case "sessions_changed" -> new NativeStreamEvent.SessionsChanged(
                MiniJson.str(m, "op", ""),
                BlockCodec.decodeStrList(MiniJson.asArr(m.get("ids")))
            );
            case "session_gone" -> new NativeStreamEvent.SessionGone(MiniJson.str(m, "id", ""));
            case "run_start", "run_end" -> {
                Map<String, Object> u = MiniJson.asObj(m.get("usage"));
                int ctxTok = MiniJson.numInt(m, "contextTokens",
                    MiniJson.numInt(u, "context_tokens", MiniJson.numInt(u, "contextTokens", -1)));
                int ctxWin = Math.max(0, MiniJson.numInt(m, "contextWindow",
                    MiniJson.numInt(m, "context_window",
                        MiniJson.numInt(u, "contextWindow", MiniJson.numInt(u, "context_window", 0)))));
                int outTok = Math.max(0, MiniJson.numInt(m, "outputTokens",
                    MiniJson.numInt(u, "output_tokens", MiniJson.numInt(u, "outputTokens", 0))));
                long durMs = Math.max(0L, MiniJson.numLong(m, "durationMs", 0L));
                yield new NativeStreamEvent.RunLifecycle(
                    type,
                    MiniJson.str(m, "sessionId", ""),
                    MiniJson.str(m, "runId", ""),
                    MiniJson.bool(m, "aborted", false),
                    durMs, ctxTok, ctxWin, outTok
                );
            }
            case "state" -> new NativeStreamEvent.StateSnapshot(LiveStatusCodec.decodeSnapshotObj(m));
            case "tasks" -> new NativeStreamEvent.TasksUpdate(
                MiniJson.str(m, "sessionId", ""),
                LiveStatusCodec.decodeTaskItems(MiniJson.asArr(m.get("tasks")))
            );
            case "perm_mode" -> new NativeStreamEvent.PermModeChanged(MiniJson.str(m, "mode", ""));
            case "session_model" -> new NativeStreamEvent.SessionModelChanged(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "model", ""),
                MiniJson.str(m, "effort", ""),
                MiniJson.str(m, "provider", "")
            );
            case "bookmarks_changed" -> new NativeStreamEvent.BookmarksChanged(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "op", "")
            );
            case "usage" -> new NativeStreamEvent.Usage(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.numInt(m, "contextTokens", MiniJson.numInt(m, "used", MiniJson.numInt(m, "context_tokens", -1))),
                Math.max(0, MiniJson.numInt(m, "contextWindow", MiniJson.numInt(m, "context_window", 0)))
            );
            case "compacted" -> new NativeStreamEvent.Compacted(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.numInt(m, "post", MiniJson.numInt(m, "postTokens", -1))
            );
            case "compacting" -> new NativeStreamEvent.Compacting(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", "")
            );
            case "quota" -> new NativeStreamEvent.QuotaSignal();
            case "billing" -> new NativeStreamEvent.BillingSignal();
            case "run_tokens" -> new NativeStreamEvent.RunTokens(
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "runId", ""),
                MiniJson.numInt(m, "out", MiniJson.numInt(m, "outputTokens", 0))
            );
            case "ag" -> new NativeStreamEvent.AgEvent(
                MiniJson.str(m, "k", ""),
                MiniJson.str(m, "sessionId", ""),
                MiniJson.str(m, "id", ""),
                MiniJson.str(m, "name", ""),
                MiniJson.str(m, "by", ""),
                MiniJson.str(m, "status", ""),
                MiniJson.str(m, "why", ""),
                MiniJson.str(m, "file", ""),
                MiniJson.numLong(m, "at", 0L)
            );
            case "sub_done", "bg_done" -> {
                String rawSt = MiniJson.str(m, "status", "");
                boolean ok = m.containsKey("ok")
                    ? MiniJson.bool(m, "ok", true)
                    : !("error".equals(rawSt) || "failed".equals(rawSt)
                        || "stopped".equals(rawSt) || "cancelled".equals(rawSt) || "canceled".equals(rawSt));
                String normSt = switch (rawSt) {
                    case "completed", "done" -> "done";
                    case "cancelled", "canceled" -> "cancelled";
                    case "stopped" -> "stopped";
                    case "error", "failed" -> "error";
                    case "" -> ok ? "done" : "error";
                    default -> rawSt;
                };
                yield new NativeStreamEvent.SubDoneEvent(
                    MiniJson.str(m, "sessionId", ""),
                    MiniJson.str(m, "id", ""),
                    MiniJson.str(m, "toolId", MiniJson.str(m, "parent", "")),
                    normSt,
                    ok,
                    MiniJson.str(m, "summary", ""),
                    MiniJson.str(m, "error", "")
                );
            }
            default -> new NativeStreamEvent.Heartbeat(type);
        };
    }
}
