package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 新会话中断消息重发恢复规划器（#2）：
 * 仅在当前仍为新会话（sessionId 为空）且中断记录携带 req 时恢复项目绑定与模型 pin，
 * 并统一判断截断提示条件。
 */
final class InterruptedResendHelper {
    private InterruptedResendHelper() {}

    static NativeSessionMetaSync.ResendResult plan(
        String curSid,
        LiveStatusModels.InterruptedRun run,
        List<NativeDrawerClient.ProjectItem> projects,
        boolean hasText
    ) {
        if (run == null) return NativeSessionMetaSync.ResendResult.NONE;
        boolean showCut = hasText && run.textCut();
        boolean isNewCtx = (curSid == null || curSid.isEmpty()) && run.sessionId().isEmpty();
        if (!isNewCtx) {
            return new NativeSessionMetaSync.ResendResult(false, "", "", "", false, Map.of(), showCut);
        }
        String pid = run.projectId();
        boolean restoreProj = !pid.isEmpty();
        String pPath = "", pName = "";
        if (restoreProj) {
            NativeDrawerClient.ProjectItem found = NativeBridgeEventsHelper.findProjectById(projects, pid);
            if (found != null) {
                pPath = found.path();
                pName = found.name();
            }
        }
        Map<String, String> pin = run.pin();
        boolean restorePin = pin != null && !pin.isEmpty();
        return new NativeSessionMetaSync.ResendResult(
            restoreProj, pid, pPath, pName, restorePin,
            restorePin ? new LinkedHashMap<>(pin) : Map.of(), showCut);
    }
}
