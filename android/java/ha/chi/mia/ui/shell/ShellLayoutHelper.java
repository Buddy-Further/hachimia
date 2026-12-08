package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.View;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 纯 JVM 响应式布局计算、API 31+ 抽屉毛玻璃与折叠状态缓存辅助（零动画，≤ 450 行）。
 */
public final class ShellLayoutHelper {
    private ShellLayoutHelper() {}

    public static boolean isWideWindowPx(int widthPx, int minWidePx) {
        return widthPx > 0 && minWidePx > 0 && widthPx >= minWidePx;
    }

    public static int drawerWidthPx(int containerW, float density, int maxCapPx) {
        float d = Math.max(1f, density);
        int minPx = Math.round(240f * d);
        int cap = maxCapPx > 0 ? maxCapPx : Math.round(560f * d);
        if (containerW <= 0) return cap;
        int marginPx = Math.round(56f * d);
        int avail = Math.max(0, containerW - marginPx);
        int target = Math.min(cap, Math.max(minPx, avail));
        return Math.min(containerW, Math.max(0, target));
    }

    public static int dockedDrawerWidthPx(int containerW, int minDrawerPx, int minChatPx, int maxDrawerPx, int wantedPx) {
        int floor = Math.max(0, minDrawerPx);
        int maxAllowed = containerW > 0
            ? Math.min(maxDrawerPx, Math.max(floor, containerW - Math.max(0, minChatPx)))
            : maxDrawerPx;
        return Math.max(floor, Math.min(maxAllowed, wantedPx));
    }

    public static int horizontalReadingPadPx(int widthPx, int colCapPx, int basePadPx) {
        int safeBase = Math.max(0, basePadPx);
        if (widthPx <= 0 || colCapPx <= 0 || widthPx <= colCapPx) return safeBase;
        return safeBase + (widthPx - colCapPx) / 2;
    }

    public static int clampInputMinWidthPx(int pillWidthPx, int minEditPx) {
        int safeMin = Math.max(1, minEditPx);
        if (pillWidthPx <= 0) return safeMin;
        return Math.max(1, Math.min(pillWidthPx, safeMin));
    }

    private static final int TAG_BLUR_KEY = 0x7F0A1911;

    public static void applyDrawerBlur(View target, boolean blur, float radiusPx) {
        if (target == null || Build.VERSION.SDK_INT < 31) return;
        float key = (blur && radiusPx > 0f) ? radiusPx : 0f;
        Object prev = target.getTag(TAG_BLUR_KEY);
        if (prev instanceof Float f && Float.compare(f, key) == 0) return;
        target.setTag(TAG_BLUR_KEY, key);
        if (key > 0f) {
            target.setRenderEffect(RenderEffect.createBlurEffect(key, key, Shader.TileMode.CLAMP));
        } else {
            target.setRenderEffect(null);
        }
    }

    public static final class FoldState {
        private final Set<String> expandedToolSteps = new HashSet<>();
        private final Map<String, Boolean> agentStripExpansion = new HashMap<>();
        private final Set<String> expandedCodeIds = new HashSet<>();
        private final Map<String, Integer> codeScrollX = new HashMap<>();

        public boolean isToolStepExpanded(String entryId) {
            return entryId != null && !entryId.isEmpty() && expandedToolSteps.contains(entryId);
        }

        public void setToolStepExpanded(String entryId, boolean expanded) {
            if (entryId == null || entryId.isEmpty()) return;
            if (expanded) expandedToolSteps.add(entryId);
            else expandedToolSteps.remove(entryId);
        }

        public boolean isAgentsStripExpanded(String blockId) {
            return isAgentsStripExpanded(blockId, true);
        }

        public boolean isAgentsStripExpanded(String blockId, boolean defaultExpanded) {
            return blockId != null && !blockId.isEmpty() && agentStripExpansion.getOrDefault(blockId, defaultExpanded);
        }

        public void setAgentsStripExpanded(String blockId, boolean expanded) {
            if (blockId != null && !blockId.isEmpty()) agentStripExpansion.put(blockId, expanded);
        }

        public boolean isCodeExpanded(String blockId) {
            return blockId != null && !blockId.isEmpty() && expandedCodeIds.contains(blockId);
        }

        public void setCodeExpanded(String blockId, boolean expanded) {
            if (blockId == null || blockId.isEmpty()) return;
            if (expanded) expandedCodeIds.add(blockId);
            else expandedCodeIds.remove(blockId);
        }

        public int getCodeScrollX(String blockId) {
            Integer v = codeScrollX.get(blockId);
            return v == null ? 0 : v;
        }

        public void saveCodeScrollX(String blockId, int scrollX) {
            if (blockId != null && !blockId.isEmpty()) codeScrollX.put(blockId, scrollX);
        }

        public void clear() {
            expandedToolSteps.clear();
            agentStripExpansion.clear();
            expandedCodeIds.clear();
            codeScrollX.clear();
        }
    }

    static int resolveInitialDrawerWidthDp(Activity act, NativeTheme theme) {
        if (NativeHostBridge.readUiPrefs(act).containsKey(ThemePrefs.KEY_DRAWER_W)) {
            return ThemePrefs.readDrawerWidthDp(act);
        }
        DisplayMetrics dm = act.getResources().getDisplayMetrics();
        float d = Math.max(1f, theme.density);
        float wDp = dm.widthPixels / d;
        float hDp = dm.heightPixels / d;
        if (hDp < 500f && wDp > hDp && wDp >= 720f) return ThemePrefs.MIN_DRAWER_W_DP;
        return ThemePrefs.DEFAULT_DRAWER_W_DP;
    }

    static int clampDrawerDp(int totalPx, float density, int minChatDp, int candidateDp) {
        int totalDp = Math.round(totalPx / Math.max(1f, density));
        int containerMaxDp = Math.max(ThemePrefs.MIN_DRAWER_W_DP, totalDp - minChatDp);
        int maxAllowed = Math.min(ThemePrefs.MAX_DRAWER_W_DP, containerMaxDp);
        return Math.max(ThemePrefs.MIN_DRAWER_W_DP, Math.min(maxAllowed, candidateDp));
    }

    static DrawerCallbacks drawerProxy(NativeWorkspaceController[] ref) {
        return new DrawerDelegateProxy(ref);
    }

    private static final class DrawerDelegateProxy implements DrawerCallbacks {
        private final NativeWorkspaceController[] ref;
        DrawerDelegateProxy(NativeWorkspaceController[] ref) { this.ref = ref; }
        private DrawerCallbacks d() { return ref[0] == null ? null : ref[0].drawerCallbacks(); }
        @Override public void onNewChat() { if (d() != null) d().onNewChat(); }
        @Override public void onSelectSession(ha.chi.mia.ui.model.SessionSummary s, String q) { if (d() != null) d().onSelectSession(s, q); }
        @Override public void onRefreshSessions() { if (d() != null) d().onRefreshSessions(); }
        @Override public void onLoadMoreSessions() { if (d() != null) d().onLoadMoreSessions(); }
        @Override public void onSearchSessions(String q) { if (d() != null) d().onSearchSessions(q); }
        @Override public void onPinSession(ha.chi.mia.ui.model.SessionSummary s, boolean p) { if (d() != null) d().onPinSession(s, p); }
        @Override public void onRenameSession(ha.chi.mia.ui.model.SessionSummary s, String n) { if (d() != null) d().onRenameSession(s, n); }
        @Override public void onSetMiscSession(ha.chi.mia.ui.model.SessionSummary s, boolean m) { if (d() != null) d().onSetMiscSession(s, m); }
        @Override public void onTrashSession(ha.chi.mia.ui.model.SessionSummary s) { if (d() != null) d().onTrashSession(s); }
        @Override public void onClearMiscSessions(java.util.List<String> ids) { if (d() != null) d().onClearMiscSessions(ids); }
        @Override public void onLoadTrash() { if (d() != null) d().onLoadTrash(); }
        @Override public void onRestoreTrash(String id) { if (d() != null) d().onRestoreTrash(id); }
        @Override public void onPurgeTrash(String id) { if (d() != null) d().onPurgeTrash(id); }
        @Override public void onEmptyTrash() { if (d() != null) d().onEmptyTrash(); }
        @Override public void onLoadBookmarks() { if (d() != null) d().onLoadBookmarks(); }
        @Override public void onOpenBookmark(ha.chi.mia.ui.model.DrawerModels.BookmarkItem b) { if (d() != null) d().onOpenBookmark(b); }
        @Override public void onDeleteBookmark(String id) { if (d() != null) d().onDeleteBookmark(id); }
        @Override public void onOpenProjects() { if (d() != null) d().onOpenProjects(); }
        @Override public void onOpenScheduledTasks() { if (d() != null) d().onOpenScheduledTasks(); }
        @Override public void onOpenExtensions() { if (d() != null) d().onOpenExtensions(); }
        @Override public void onOpenCapabilities() { if (d() != null) d().onOpenCapabilities(); }
        @Override public void onOpenUsage() { if (d() != null) d().onOpenUsage(); }
        @Override public void onOpenHelp() { if (d() != null) d().onOpenHelp(); }
        @Override public void onOpenChangelog() { if (d() != null) d().onOpenChangelog(); }
        @Override public void onCustomizePins() { if (d() != null) d().onCustomizePins(); }
        @Override public void onToggleBookmarks() { if (d() != null) d().onToggleBookmarks(); }
        @Override public void onToggleTrash() { if (d() != null) d().onToggleTrash(); }
        @Override public void onToggleSearch() { if (d() != null) d().onToggleSearch(); }
        @Override public void onMoveSessionToProject(ha.chi.mia.ui.model.SessionSummary s) { if (d() != null) d().onMoveSessionToProject(s); }
        @Override public void onExportSession(ha.chi.mia.ui.model.SessionSummary s) { if (d() != null) d().onExportSession(s); }
    }
}
