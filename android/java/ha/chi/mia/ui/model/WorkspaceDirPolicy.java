package ha.chi.mia.ui.model;

/** 纯 JVM 会话工作目录与项目归属判定策略（无 Android / org.json 依赖）。 */
public final class WorkspaceDirPolicy {
    private WorkspaceDirPolicy() {}

    /** 仅当移动目标是当前正在浏览的会话（或两者均为空白草稿新会话）时，才同步当前活动目录与文件树根。 */
    public static boolean shouldApplyMovedProjectToActive(String movedSid, String currentSid) {
        String moved = movedSid == null ? "" : movedSid;
        String cur = currentSid == null ? "" : currentSid;
        if (moved.isEmpty()) return cur.isEmpty();
        return moved.equals(cur);
    }

    /**
     * 决定 /api/sessions 返回的全局默认 workspace 是否可写入输入框补全目录。
     * 若当前会话自身已有有效工作目录（如项目 P）或新对话已绑定草稿项目，绝不用全局目录覆盖。
     */
    public static String resolveDetectedGlobalWorkspace(
        String currentSid,
        String effectiveSessionCwd,
        String draftProjectPath,
        String detectedGlobalWorkspace
    ) {
        String globalWs = detectedGlobalWorkspace == null ? "" : detectedGlobalWorkspace.trim();
        if (globalWs.isEmpty()) return "";
        String sid = currentSid == null ? "" : currentSid.trim();
        if (!sid.isEmpty()) {
            String eff = effectiveSessionCwd == null ? "" : effectiveSessionCwd.trim();
            return eff.isEmpty() ? globalWs : "";
        }
        String draft = draftProjectPath == null ? "" : draftProjectPath.trim();
        return draft.isEmpty() ? globalWs : "";
    }

    /** 活动会话受外部/WebView 再次移动使 ChatState.cwd 变成新目录时，清掉过期的 activeSessionOverride。 */
    public static boolean shouldClearCwdOverrideOnStoreUpdate(
        String currentSid,
        String prevStoreCwd,
        String nextStoreCwd,
        String overrideSid,
        String overrideCwd
    ) {
        if (currentSid == null || currentSid.isEmpty() || !currentSid.equals(overrideSid)) return false;
        if (nextStoreCwd == null || nextStoreCwd.isEmpty()) return false;
        if (nextStoreCwd.equals(overrideCwd)) return false;
        return prevStoreCwd != null && !prevStoreCwd.isEmpty() && !nextStoreCwd.equals(prevStoreCwd);
    }
}
