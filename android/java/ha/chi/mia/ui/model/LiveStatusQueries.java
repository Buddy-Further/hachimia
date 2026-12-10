package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 JVM 实时运行态按会话查询与权限模式辅助方法（零 Android 依赖）。
 */
public final class LiveStatusQueries {
    private LiveStatusQueries() {}

    /** 按当前会话提取运行中轮次（最近开始者优先）。 */
    public static LiveStatusModels.ActiveRunInfo runForSession(
        LiveStatusModels.LiveSnapshot snap, String sessionId, String trackedRunId
    ) {
        if (snap == null) return null;
        String sid = UiBlock.safe(sessionId);
        String tid = UiBlock.safe(trackedRunId);
        LiveStatusModels.ActiveRunInfo best = null;
        for (LiveStatusModels.ActiveRunInfo r : snap.runs()) {
            boolean match = (!sid.isEmpty() && sid.equals(r.sessionId()))
                || (!tid.isEmpty() && (tid.equals(r.id()) || tid.equals(r.follow())));
            if (match && (best == null || r.startedAt() >= best.startedAt())) {
                best = r;
            }
        }
        return best;
    }

    public static List<LiveStatusModels.QueueEntry> queueForSession(
        LiveStatusModels.LiveSnapshot snap, String sessionId, String trackedRunId
    ) {
        if (snap == null) return List.of();
        String sid = UiBlock.safe(sessionId);
        String tid = UiBlock.safe(trackedRunId);
        List<LiveStatusModels.QueueEntry> out = new ArrayList<>();
        for (LiveStatusModels.QueueEntry q : snap.queue()) {
            if (q == null) continue;
            String qSid = UiBlock.safe(q.sessionId());
            if (!sid.isEmpty()) {
                if (sid.equals(qSid) || (qSid.isEmpty() && queueBelongsToSession(snap, q, sid, tid))) {
                    out.add(q);
                }
            } else if (qSid.isEmpty() && queueBelongsToBlankView(snap, q, tid)) {
                out.add(q);
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static boolean queueBelongsToSession(
        LiveStatusModels.LiveSnapshot snap, LiveStatusModels.QueueEntry q, String sid, String tid
    ) {
        if (!tid.isEmpty() && followsTarget(snap, q, tid)) return true;
        String root = resolveFollowRoot(snap, q);
        if (root.startsWith("sid:")) return sid.equals(root.substring(4));
        if (!root.startsWith("run:")) return false;
        String rid = root.substring(4);
        for (LiveStatusModels.ActiveRunInfo r : snap.runs()) {
            if (r != null && rid.equals(r.id()) && sid.equals(r.sessionId())) return true;
        }
        return false;
    }

    private static boolean queueBelongsToBlankView(
        LiveStatusModels.LiveSnapshot snap, LiveStatusModels.QueueEntry q, String tid
    ) {
        if (q.intr()) return true;
        if (!tid.isEmpty()) return followsTarget(snap, q, tid);
        return resolveFollowRoot(snap, q).isEmpty();
    }

    private static boolean followsTarget(LiveStatusModels.LiveSnapshot snap, LiveStatusModels.QueueEntry q, String targetId) {
        if (targetId.equals(q.id()) || targetId.equals(q.follow())) return true;
        String cur = UiBlock.safe(q.follow());
        Set<String> seen = new HashSet<>();
        while (!cur.isEmpty() && seen.add(cur)) {
            if (targetId.equals(cur)) return true;
            LiveStatusModels.QueueEntry next = findQueueById(snap, cur);
            cur = next == null ? "" : UiBlock.safe(next.follow());
        }
        return false;
    }

    private static String resolveFollowRoot(LiveStatusModels.LiveSnapshot snap, LiveStatusModels.QueueEntry q) {
        String cur = UiBlock.safe(q.follow());
        Set<String> seen = new HashSet<>();
        while (!cur.isEmpty() && seen.add(cur)) {
            for (LiveStatusModels.ActiveRunInfo r : snap.runs()) if (r != null && cur.equals(r.id())) return "run:" + r.id();
            LiveStatusModels.QueueEntry next = findQueueById(snap, cur);
            if (next == null) break;
            if (!UiBlock.safe(next.sessionId()).isEmpty()) return "sid:" + next.sessionId();
            cur = UiBlock.safe(next.follow());
        }
        return "";
    }

    private static LiveStatusModels.QueueEntry findQueueById(LiveStatusModels.LiveSnapshot snap, String id) {
        for (LiveStatusModels.QueueEntry e : snap.queue()) if (e != null && id.equals(e.id())) return e;
        return null;
    }

    public static List<LiveStatusModels.PendingPermInfo> pendingPermsForSession(
        LiveStatusModels.LiveSnapshot snap, String sessionId, String trackedRunId
    ) {
        LiveStatusModels.ActiveRunInfo r = runForSession(snap, sessionId, trackedRunId);
        return r == null ? List.of() : r.perms();
    }

    public static LiveStatusModels.InterruptedRun interruptedForSession(
        LiveStatusModels.LiveSnapshot snap, String sessionId
    ) {
        if (snap == null) return null;
        String sid = UiBlock.safe(sessionId);
        for (LiveStatusModels.InterruptedRun it : snap.interrupted()) {
            if (sid.isEmpty() ? it.sessionId().isEmpty() : sid.equals(it.sessionId())) {
                return it;
            }
        }
        return null;
    }

    public static List<LiveStatusModels.BgTaskInfo> bgTasksForSession(
        LiveStatusModels.LiveSnapshot snap, String sessionId, String trackedRunId
    ) {
        if (snap == null) return List.of();
        LiveStatusModels.ActiveRunInfo r = runForSession(snap, sessionId, trackedRunId);
        if (r != null && !r.bgList().isEmpty()) return r.bgList();
        String sid = UiBlock.safe(sessionId);
        if (!sid.isEmpty()) {
            List<LiveStatusModels.BgTaskInfo> pool = snap.acpBg().get(sid);
            if (pool != null && !pool.isEmpty()) return pool;
        }
        return List.of();
    }

    public static String permissionModeLabel(String mode) {
        return switch (UiBlock.safe(mode)) {
            case "acceptEdits" -> "自动接受编辑";
            case "plan" -> "只做计划";
            case "auto" -> "自动判断";
            case "dontAsk" -> "不询问";
            case "bypassPermissions" -> "全部放行";
            default -> "逐项确认";
        };
    }

    public static boolean allSimpleBatchAllowable(List<LiveStatusModels.PendingPermInfo> list) {
        if (list == null || list.isEmpty()) return false;
        for (LiveStatusModels.PendingPermInfo p : list) {
            if (p == null || !p.isSimpleBatchAllowable()) return false;
        }
        return true;
    }

    public enum SubtitleKind {
        CLOSED, LOADING, ERROR, WAITING_PERM, GENERATING,
        OTHER_PERM_DRAFT, OTHER_PERM_SESSION, IDLE_BG_TASKS, IDLE_BG_WRAPPING,
        OTHER_RUNNING, READY, CONNECTING
    }

    public record ChatSubtitleStatus(SubtitleKind kind, int count) {}

    /** 按主力 04-session-flow.js:1586-1597 优先级计算顶栏副标题状态。 */
    public static ChatSubtitleStatus resolveChatSubtitle(
        boolean closed,
        boolean loadingInitial,
        boolean hasError,
        boolean hasPendingPerm,
        boolean liveStreaming,
        boolean sseConnected,
        LiveStatusModels.LiveSnapshot snap,
        String sessionId,
        String trackedRunId
    ) {
        if (closed) return new ChatSubtitleStatus(SubtitleKind.CLOSED, 0);
        if (loadingInitial) return new ChatSubtitleStatus(SubtitleKind.LOADING, 0);
        if (hasError) return new ChatSubtitleStatus(SubtitleKind.ERROR, 0);
        if (hasPendingPerm) return new ChatSubtitleStatus(SubtitleKind.WAITING_PERM, 0);
        LiveStatusModels.ActiveRunInfo cur = runForSession(snap, sessionId, trackedRunId);
        if (liveStreaming || (cur != null && !cur.idle())) {
            return new ChatSubtitleStatus(SubtitleKind.GENERATING, 0);
        }
        if (snap != null) {
            int otherPermCount = 0;
            boolean allDraftPerm = true;
            int otherLiveCount = 0;
            for (LiveStatusModels.ActiveRunInfo r : snap.runs()) {
                if (r == null) continue;
                boolean isCur = cur != null && cur.id().equals(r.id());
                if (!isCur && !r.perms().isEmpty()) {
                    otherPermCount++;
                    if (!r.sessionId().isEmpty()) allDraftPerm = false;
                }
                if (!r.idle()) otherLiveCount++;
            }
            if (otherPermCount > 0) {
                return new ChatSubtitleStatus(
                    allDraftPerm ? SubtitleKind.OTHER_PERM_DRAFT : SubtitleKind.OTHER_PERM_SESSION,
                    otherPermCount);
            }
            int acpBgCount = 0;
            String sid = UiBlock.safe(sessionId);
            if (!sid.isEmpty()) {
                List<LiveStatusModels.BgTaskInfo> pool = snap.acpBg().get(sid);
                if (pool != null) acpBgCount = pool.size();
            }
            if ((cur != null && cur.idle()) || acpBgCount > 0) {
                int n = (cur != null && !cur.bgList().isEmpty()) ? cur.bgList().size() : acpBgCount;
                return new ChatSubtitleStatus(
                    n > 0 ? SubtitleKind.IDLE_BG_TASKS : SubtitleKind.IDLE_BG_WRAPPING, n);
            }
            if (otherLiveCount > 0) {
                return new ChatSubtitleStatus(SubtitleKind.OTHER_RUNNING, otherLiveCount);
            }
        }
        return new ChatSubtitleStatus(sseConnected ? SubtitleKind.READY : SubtitleKind.CONNECTING, 0);
    }

    /** 将原生 SSE 权威 LiveSnapshot 编码为隔离 Web Surface 可消费的轻量 srv 状态对象（0 重复 SSE）。 */
    public static Map<String, Object> toSurfaceLiveState(LiveStatusModels.LiveSnapshot snap) {
        LiveStatusModels.LiveSnapshot s = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> runs = new ArrayList<>(s.runs().size());
        for (LiveStatusModels.ActiveRunInfo r : s.runs()) {
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("id", r.id());
            if (!r.cid().isEmpty()) rm.put("cid", r.cid());
            if (!r.sessionId().isEmpty()) rm.put("sessionId", r.sessionId());
            if (!r.text().isEmpty()) rm.put("text", r.text());
            if (!r.cwd().isEmpty()) rm.put("cwd", r.cwd());
            if (!r.follow().isEmpty()) rm.put("follow", r.follow());
            rm.put("startedAt", r.startedAt());
            rm.put("idle", r.idle());
            rm.put("sealed", r.sealed());
            if (!r.permMode().isEmpty()) rm.put("permMode", r.permMode());
            List<Map<String, Object>> perms = new ArrayList<>(r.perms().size());
            for (LiveStatusModels.PendingPermInfo p : r.perms()) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("id", p.id());
                pm.put("runId", r.id());
                perms.add(pm);
            }
            rm.put("perms", perms);
            rm.put("bg", r.bgList().size());
            runs.add(rm);
        }
        out.put("runs", runs);

        List<Map<String, Object>> intr = new ArrayList<>(s.interrupted().size());
        for (LiveStatusModels.InterruptedRun it : s.interrupted()) {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", it.id());
            if (!it.sessionId().isEmpty()) im.put("sessionId", it.sessionId());
            if (!it.text().isEmpty()) im.put("text", it.text());
            if (!it.cause().isEmpty()) im.put("cause", it.cause());
            im.put("at", it.at());
            intr.add(im);
        }
        out.put("interrupted", intr);

        List<Map<String, Object>> queue = new ArrayList<>(s.queue().size());
        for (LiveStatusModels.QueueEntry q : s.queue()) {
            Map<String, Object> qm = new LinkedHashMap<>();
            qm.put("id", q.id());
            if (!q.cid().isEmpty()) qm.put("cid", q.cid());
            if (!q.sessionId().isEmpty()) qm.put("sessionId", q.sessionId());
            if (!q.follow().isEmpty()) qm.put("follow", q.follow());
            qm.put("at", q.at());
            queue.add(qm);
        }
        out.put("queue", queue);

        Map<String, Object> acpBg = new LinkedHashMap<>();
        for (Map.Entry<String, List<LiveStatusModels.BgTaskInfo>> e : s.acpBg().entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) continue;
            List<Map<String, Object>> list = new ArrayList<>(e.getValue().size());
            for (LiveStatusModels.BgTaskInfo b : e.getValue()) {
                Map<String, Object> bm = new LinkedHashMap<>();
                bm.put("id", b.id());
                bm.put("type", b.type());
                bm.put("desc", b.desc());
                list.add(bm);
            }
            acpBg.put(e.getKey(), list);
        }
        out.put("acpBg", acpBg);
        out.put("maxParallel", s.maxParallel());
        return out;
    }
}
