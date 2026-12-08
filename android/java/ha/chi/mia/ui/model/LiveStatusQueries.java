package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
            if (!sid.isEmpty()) {
                if (sid.equals(q.sessionId())) out.add(q);
            } else if (q.sessionId().isEmpty()
                && (tid.isEmpty() || tid.equals(q.id()) || tid.equals(q.follow()) || q.intr())) {
                out.add(q);
            }
        }
        return Collections.unmodifiableList(out);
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
}
