package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 权限模式作用域隔离追踪器（#3）：
 * 严格区分全局默认、按 sessionId 生效与按 runId 生效的权限模式，
 * 避免后台会话或非当前运行轮次的 perm_mode 事件污染当前输入框权限显示与全局默认。
 */
public final class PermModeScopeTracker {
    private static final int MAX_SCOPED_ENTRIES = 128;

    private String globalMode = "default";
    private String lastMatchedBlankRunId = "";
    private final Map<String, String> sessionModes = new BoundedScopeMap();
    private final Map<String, String> runModes = new BoundedScopeMap();
    private final Map<String, String> lastSnapshotRunModes = new BoundedScopeMap();
    private final Map<String, String> runIdToSid = new BoundedScopeMap();
    private final Map<String, String> suppressedRunSnapshot = new BoundedScopeMap();

    public String globalMode() {
        return globalMode;
    }

    public void applyGlobal(String mode) {
        if (mode != null && !mode.isEmpty()) {
            globalMode = mode;
        }
    }

    /** 本地全局权限切换成功或收到全局 perm_mode 广播时，同步 globalMode 并清理过期会话/轮次缓存。 */
    public void onLocalGlobalModeChanged(String mode) {
        if (mode != null && !mode.isEmpty()) {
            globalMode = mode;
        }
        suppressedRunSnapshot.putAll(lastSnapshotRunModes);
        sessionModes.clear();
        runModes.clear();
        lastMatchedBlankRunId = "";
    }

    public void onSnapshotHello(boolean fullReset, String snapshotPermMode) {
        if (fullReset) {
            suppressedRunSnapshot.putAll(lastSnapshotRunModes);
            lastSnapshotRunModes.clear();
            sessionModes.clear();
            runModes.clear();
            lastMatchedBlankRunId = "";
        }
        if (snapshotPermMode != null && !snapshotPermMode.isEmpty()) {
            globalMode = snapshotPermMode;
        }
    }

    public void onSnapshotState(String snapshotPermMode) {
        if (snapshotPermMode != null && !snapshotPermMode.isEmpty()) {
            globalMode = snapshotPermMode;
        }
    }

    public void onSessionGone(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return;
        sessionModes.remove(sessionId);
        List<String> goneRuns = new ArrayList<>();
        for (Map.Entry<String, String> e : new ArrayList<>(runIdToSid.entrySet())) {
            if (sessionId.equals(e.getValue())) goneRuns.add(e.getKey());
        }
        for (String rid : goneRuns) {
            runIdToSid.remove(rid);
            runModes.remove(rid);
            lastSnapshotRunModes.remove(rid);
            suppressedRunSnapshot.remove(rid);
        }
    }

    public boolean onPermModeEvent(
        NativeStreamEvent.PermModeChanged pm,
        String curSid,
        String trackedRunId,
        String activeRunId
    ) {
        if (pm == null || pm.mode().isEmpty()) return false;
        String mode = pm.mode();
        String evSid = pm.sessionId();
        String evRunId = pm.runId();

        if (evSid.isEmpty() && evRunId.isEmpty()) {
            onLocalGlobalModeChanged(mode);
            return true;
        }

        if (!evSid.isEmpty()) {
            sessionModes.put(evSid, mode);
        }
        if (!evRunId.isEmpty()) {
            runModes.put(evRunId, mode);
            suppressedRunSnapshot.remove(evRunId);
            if (!evSid.isEmpty()) runIdToSid.put(evRunId, evSid);
        } else if (!evSid.isEmpty()) {
            for (Map.Entry<String, String> e : new ArrayList<>(runIdToSid.entrySet())) {
                if (evSid.equals(e.getValue())) {
                    runModes.put(e.getKey(), mode);
                    suppressedRunSnapshot.remove(e.getKey());
                }
            }
            if (evSid.equals(curSid) && activeRunId != null && !activeRunId.isEmpty()) {
                runModes.put(activeRunId, mode);
                suppressedRunSnapshot.remove(activeRunId);
            }
        }

        if ((curSid == null || curSid.isEmpty()) && !evRunId.isEmpty() && evRunId.equals(trackedRunId)) {
            lastMatchedBlankRunId = evRunId;
        }
        boolean matchRun = !evRunId.isEmpty()
            && (evRunId.equals(trackedRunId) || evRunId.equals(activeRunId));
        boolean matchSid = !evSid.isEmpty() && evSid.equals(curSid);
        return matchRun || matchSid;
    }

    public void syncFromRuns(List<LiveStatusModels.ActiveRunInfo> runs) {
        if (runs == null) return;
        for (LiveStatusModels.ActiveRunInfo r : runs) {
            if (r == null || r.id().isEmpty()) continue;
            if (!r.sessionId().isEmpty()) {
                runIdToSid.put(r.id(), r.sessionId());
            }
            String mode = r.permMode();
            if (mode.isEmpty()) continue;
            String prevSnap = lastSnapshotRunModes.get(r.id());
            if (!mode.equals(prevSnap)) {
                lastSnapshotRunModes.put(r.id(), mode);
                runModes.put(r.id(), mode);
                suppressedRunSnapshot.remove(r.id());
            }
        }
    }

    public String effectiveModeForRun(String curSid, LiveStatusModels.ActiveRunInfo activeRun) {
        return effectiveModeForRun(curSid, activeRun, null);
    }

    public String effectiveModeForRun(String curSid, LiveStatusModels.ActiveRunInfo activeRun, String trackedRunId) {
        if (activeRun != null && !activeRun.id().isEmpty()) {
            String rm = runModes.get(activeRun.id());
            if (rm != null && !rm.isEmpty()) return rm;
        }
        String effTracked = (trackedRunId != null && !trackedRunId.isEmpty())
            ? trackedRunId
            : ((curSid == null || curSid.isEmpty()) && trackedRunId == null ? lastMatchedBlankRunId : "");
        if (!effTracked.isEmpty()) {
            String rm = runModes.get(effTracked);
            if (rm != null && !rm.isEmpty()) return rm;
        }
        if (curSid != null && !curSid.isEmpty()) {
            String sm = sessionModes.get(curSid);
            if (sm != null && !sm.isEmpty()) return sm;
        }
        if (activeRun != null && !activeRun.permMode().isEmpty()
            && !activeRun.permMode().equals(suppressedRunSnapshot.get(activeRun.id()))) {
            return activeRun.permMode();
        }
        return globalMode;
    }

    public String effectiveMode(String curSid, String activeRunId) {
        if (activeRunId != null && !activeRunId.isEmpty()) {
            String rm = runModes.get(activeRunId);
            if (rm != null && !rm.isEmpty()) return rm;
        }
        if (curSid != null && !curSid.isEmpty()) {
            String sm = sessionModes.get(curSid);
            if (sm != null && !sm.isEmpty()) return sm;
        }
        return globalMode;
    }

    private static final class BoundedScopeMap extends LinkedHashMap<String, String> {
        BoundedScopeMap() {
            super(16, 0.75f, true);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_SCOPED_ENTRIES;
        }
    }
}
