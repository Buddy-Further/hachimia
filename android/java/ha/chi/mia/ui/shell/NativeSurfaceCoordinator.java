package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.widget.FrameLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.files.WorkspaceFilesController;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.web.NativeWebSurfacePane;
import ha.chi.mia.ui.web.ToolAdminPanel;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Coordinates the isolated native-surface WebViews:
 * - Center pane slot (9 full-bleed center pages below native topbar, leaving left drawer & right files/tools intact)
 * - Full-window settings overlay (9-category settings dialog, destroyed immediately on close)
 * - Bi-directional sync with native chat, drawer, topbar, composer, files, terminal & Activity file chooser.
 */
public final class NativeSurfaceCoordinator {
    static final int REQ_SURFACE_FILE = 23;
    static final int REQ_PATH_SAVE_AS = 1802;
    private static final int REQ_SURFACE_FILE_SLOTS = 64;

    private record PendingFileReq(NativeWebSurfacePane.Mode ownerMode, long ownerGen, ValueCallback<Uri[]> cb) {}

    private static final Map<String, String> PAGE_TITLES = Map.of(
        "sessions", "对话", "projects", "项目", "sched", "定时任务",
        "bookmarks", "书签", "usage", "用量", "caps", "能力",
        "ext", "扩展", "help", "帮助", "changelog", "更新日志"
    );

    interface ShellHooks {
        void onCenterPageVisibilityChanged(boolean open);
        void onOpenFilesAt(String path);
        void onOpenFileSource(String path);
        void onOpenTerminalAt(String cwd);
        default void onOpenTerminalAt(String cwd, String login) { onOpenTerminalAt(cwd); }
        void onOpenDrawerForPinEdit();
        void onCloseOverlayDrawer();
        void onHideKeyboard();
    }

    private final Activity act;
    private final FrameLayout centerSlot;
    private final FrameLayout settingsSlot;
    private final SessionDrawerView drawerView;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final WorkspaceFilesController files;
    private final NativeWorkspaceTools tools;
    private final NativeWorkspaceController controller;
    private final NativeUiSyncHelper uiSync;
    private final ShellHooks shellHooks;

    private NativeTheme theme;
    private NativeWebSurfacePane centerPane;
    private NativeWebSurfacePane settingsPane;
    private long centerPaneGen, settingsPaneGen;
    private int fileReqSeq;
    private LiveStatusModels.LiveSnapshot latestSnapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private final Map<Integer, PendingFileReq> pendingFiles = new LinkedHashMap<>();
    private String restoredSaveAsPath = "";
    private int pageL, pageT, pageR, pageB, winL, winT, winR, winB;
    private boolean destroyed;

    NativeSurfaceCoordinator(
        Activity act, NativeTheme theme, FrameLayout centerSlot, FrameLayout settingsSlot,
        SessionDrawerView drawerView, NativeChatView chatView, ComposerView composerView,
        WorkspaceFilesController files, NativeWorkspaceTools tools,
        NativeWorkspaceController controller, NativeUiSyncHelper uiSync, ShellHooks shellHooks
    ) {
        this.act = act; this.theme = theme; this.centerSlot = centerSlot; this.settingsSlot = settingsSlot;
        this.drawerView = drawerView; this.chatView = chatView; this.composerView = composerView;
        this.files = files; this.tools = tools; this.controller = controller;
        this.uiSync = uiSync; this.shellHooks = shellHooks;
        if (tools != null) tools.setSaveAsHandler(this::startPathSaveAs);
    }

    public static boolean shouldRefreshAccountState(String apiPath) {
        return apiPath != null && (apiPath.startsWith("/api/providers")
            || apiPath.startsWith("/api/login/")
            || apiPath.startsWith("/api/settings")
            || apiPath.startsWith("/api/app/upd_"));
    }

    boolean isSettingsOpen() { return settingsPane != null; }
    boolean isCenterPageOpen() { return centerPane != null; }
    String activeCenterPage() { return centerPane == null ? "" : centerPane.currentPage(); }

    void updateLiveSnapshot(LiveStatusModels.LiveSnapshot snap) {
        latestSnapshot = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        if (!destroyed && centerPane != null) centerPane.updateLiveState(latestSnapshot);
    }

    void notifyQuotaUpdated() {
        if (destroyed) return;
        if (centerPane != null && "usage".equals(centerPane.currentPage())) centerPane.notifyQuotaUpdated();
        if (settingsPane != null) settingsPane.notifyQuotaUpdated();
    }

    void notifyResume() {
        if (destroyed) return;
        if (centerPane != null) centerPane.notifyRefresh();
        if (settingsPane != null) settingsPane.notifyRefresh();
    }

    void openCenterPage(String page, String sub) {
        if (destroyed || !SurfaceRoutePolicy.isCenterPage(page)) return;
        closeSettings();
        shellHooks.onCloseOverlayDrawer();
        composerView.dismissOverlaysIfOpen();
        NativeDetailDialogs.dismissQuotaPopover();
        shellHooks.onHideKeyboard();

        if (centerPane != null) {
            centerPane.navigate(page, sub == null ? "" : sub, "");
            drawerView.setActivePage(page);
            chatView.setPageHeader(page, NativeTheme.t(PAGE_TITLES.getOrDefault(page, page)), "", this::closeCenterPage);
            return;
        }
        String sid = controller.currentSessionId();
        String cwd = chatView.controller().store().getState().cwd();
        long paneGen = ++centerPaneGen;
        centerPane = new NativeWebSurfacePane(act, theme, NativeWebSurfacePane.Mode.PAGE, page, sub == null ? "" : sub, "",
            false, false, sid, cwd, latestSnapshot, createHost(NativeWebSurfacePane.Mode.PAGE, paneGen));
        centerPane.setSystemInsets(pageL, 0, pageR, pageB);
        centerSlot.removeAllViews();
        centerSlot.addView(centerPane, new FrameLayout.LayoutParams(-1, -1));
        centerSlot.setVisibility(View.VISIBLE);
        drawerView.setActivePage(page);
        chatView.setPageHeader(page, NativeTheme.t(PAGE_TITLES.getOrDefault(page, page)), "", this::closeCenterPage);
        shellHooks.onCenterPageVisibilityChanged(true);
    }

    void closeCenterPage() {
        if (centerPane == null) return;
        NativeWebSurfacePane old = centerPane;
        long oldGen = centerPaneGen;
        centerPane = null;
        cancelPendingFilesFor(NativeWebSurfacePane.Mode.PAGE, oldGen);
        centerSlot.removeAllViews();
        centerSlot.setVisibility(View.GONE);
        old.destroy();
        drawerView.setActivePage("");
        chatView.setPageHeader("", "", "", null);
        shellHooks.onCenterPageVisibilityChanged(false);
    }

    void openSettings(String cat, boolean triggerIssue, boolean focusProfile) {
        if (destroyed) return;
        String safeCat = SurfaceRoutePolicy.isSettingsCat(cat) ? cat : "";
        shellHooks.onCloseOverlayDrawer();
        composerView.dismissOverlaysIfOpen();
        NativeDetailDialogs.dismissQuotaPopover();
        shellHooks.onHideKeyboard();

        if (settingsPane != null && !triggerIssue && !focusProfile) {
            settingsPane.navigate("", "", safeCat);
            return;
        }
        closeSettings();
        String sid = controller.currentSessionId();
        String cwd = chatView.controller().store().getState().cwd();
        long paneGen = ++settingsPaneGen;
        settingsPane = new NativeWebSurfacePane(act, theme, NativeWebSurfacePane.Mode.SETTINGS, "", "", safeCat,
            triggerIssue, focusProfile, sid, cwd, latestSnapshot, createHost(NativeWebSurfacePane.Mode.SETTINGS, paneGen));
        settingsPane.setSystemInsets(winL, winT, winR, winB);
        settingsSlot.removeAllViews();
        settingsSlot.addView(settingsPane, new FrameLayout.LayoutParams(-1, -1));
        settingsSlot.setVisibility(View.VISIBLE);
        drawerView.setSettingsOpen(true);
    }

    void closeSettings() {
        if (settingsPane == null) return;
        NativeWebSurfacePane old = settingsPane;
        long oldGen = settingsPaneGen;
        settingsPane = null;
        cancelPendingFilesFor(NativeWebSurfacePane.Mode.SETTINGS, oldGen);
        settingsSlot.removeAllViews();
        settingsSlot.setVisibility(View.GONE);
        old.destroy();
        drawerView.setSettingsOpen(false);
    }

    boolean onBackPressed() {
        if (settingsPane != null) { settingsPane.requestBack(); return true; }
        if (centerPane != null) { centerPane.requestBack(); return true; }
        return false;
    }

    void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next;
        if (centerPane != null) centerPane.applyTheme(next);
        if (settingsPane != null) settingsPane.applyTheme(next);
    }

    void setCenterInsets(int l, int t, int r, int b) { pageL = l; pageT = t; pageR = r; pageB = b; if (centerPane != null) centerPane.setSystemInsets(l, 0, r, b); }
    void setWindowInsets(int l, int t, int r, int b) { winL = l; winT = t; winR = r; winB = b; if (settingsPane != null) settingsPane.setSystemInsets(l, t, r, b); }

    void onSaveInstanceState(Bundle out) { PathSaveAsStore.writeToBundle(out, act, restoredSaveAsPath); }
    void onRestoreInstanceState(Bundle in) { restoredSaveAsPath = PathSaveAsStore.readFromBundle(in); }

    private boolean startPathSaveAs(String path, String mime) {
        if (destroyed || path == null || path.isEmpty()) return false;
        PathSaveAsStore.savePending(act, path);
        boolean ok = NativePathRouteHelper.startSaveAs(act, REQ_PATH_SAVE_AS, path, mime);
        if (!ok) PathSaveAsStore.clearPending(act);
        return ok;
    }

    void onOpenPath(String path, int line) {
        if (destroyed || path == null || path.isEmpty()) return;
        if (tools != null && tools.openPath(path, line)) return;
        shellHooks.onOpenFileSource(path);
    }

    boolean onActivityResult(int req, int res, Intent data) {
        if (req == REQ_PATH_SAVE_AS) {
            String bundlePath = restoredSaveAsPath;
            restoredSaveAsPath = "";
            PathSaveAsStore.Resolution r = PathSaveAsStore.consumeAndResolve(act, res, data, bundlePath);
            if (!destroyed) {
                if (r.outcome() == PathSaveAsStore.Outcome.READY) NativePathRouteHelper.finishSaveAs(act, r.sourcePath(), res, data);
                else if (r.outcome() == PathSaveAsStore.Outcome.STATE_LOST) PathSaveAsStore.handleLostState(act, data);
            }
            return true;
        }
        if (req < REQ_SURFACE_FILE || req >= REQ_SURFACE_FILE + REQ_SURFACE_FILE_SLOTS) return false;
        PendingFileReq entry = pendingFiles.remove(req);
        if (entry != null && entry.cb() != null) {
            boolean aliveOwner = !destroyed && isPaneAlive(entry.ownerMode(), entry.ownerGen());
            Uri[] uris = aliveOwner ? NativeHostBridge.extractPickedUris(act, res, data) : null;
            try { entry.cb().onReceiveValue(uris); }
            catch (RuntimeException ignored) { /* WebView closed before result */ }
        }
        return true;
    }

    void destroy() {
        destroyed = true;
        List<PendingFileReq> all = new ArrayList<>(pendingFiles.values());
        pendingFiles.clear();
        for (PendingFileReq req : all) {
            if (req.cb() != null) {
                try { req.cb().onReceiveValue(null); } catch (RuntimeException ignored) { /* teardown */ }
            }
        }
        closeSettings();
        closeCenterPage();
    }

    private boolean isPaneAlive(NativeWebSurfacePane.Mode mode, long gen) {
        return mode == NativeWebSurfacePane.Mode.SETTINGS
            ? (settingsPane != null && settingsPaneGen == gen)
            : (centerPane != null && centerPaneGen == gen);
    }

    private void cancelPendingFilesFor(NativeWebSurfacePane.Mode mode, long gen) {
        List<ValueCallback<Uri[]>> toCancel = new ArrayList<>();
        Iterator<Map.Entry<Integer, PendingFileReq>> it = pendingFiles.entrySet().iterator();
        while (it.hasNext()) {
            PendingFileReq req = it.next().getValue();
            if (req.ownerMode() == mode && req.ownerGen() == gen) {
                it.remove();
                if (req.cb() != null) toCancel.add(req.cb());
            }
        }
        for (ValueCallback<Uri[]> cb : toCancel) {
            try { cb.onReceiveValue(null); } catch (RuntimeException ignored) { /* pane closed */ }
        }
    }

    private int allocateFileReqCode() {
        for (int i = 0; i < REQ_SURFACE_FILE_SLOTS; i++) {
            int code = REQ_SURFACE_FILE + ((fileReqSeq++) & (REQ_SURFACE_FILE_SLOTS - 1));
            if (!pendingFiles.containsKey(code)) return code;
        }
        int code = REQ_SURFACE_FILE + ((fileReqSeq++) & (REQ_SURFACE_FILE_SLOTS - 1));
        PendingFileReq stale = pendingFiles.remove(code);
        if (stale != null && stale.cb() != null) {
            try { stale.cb().onReceiveValue(null); } catch (RuntimeException ignored) { /* slot recycled */ }
        }
        return code;
    }

    private NativeWebSurfacePane.Host createHost(NativeWebSurfacePane.Mode paneMode, long paneGen) {
        return new NativeWebSurfacePane.Host() {
            @Override public void onTitleChanged(String page, String title, String sub) {
                if (destroyed || paneMode != NativeWebSurfacePane.Mode.PAGE || centerPane == null) return;
                String pg = page.isEmpty() ? centerPane.currentPage() : page;
                String fallback = NativeTheme.t(PAGE_TITLES.getOrDefault(pg, pg));
                chatView.setPageHeader(pg, title.isEmpty() ? fallback : title, sub, NativeSurfaceCoordinator.this::closeCenterPage);
            }

            @Override public void onPageChanged(String page) {
                if (destroyed || paneMode != NativeWebSurfacePane.Mode.PAGE) return;
                drawerView.setActivePage(page);
            }

            @Override public void onCloseRequested() {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                else closeCenterPage();
            }

            @Override public void onOpenPage(String page, String sub) {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                openCenterPage(page, sub);
            }

            @Override public void onOpenSettings(String cat, boolean issue, boolean profile) {
                if (!destroyed) openSettings(cat, issue, profile);
            }

            @Override public void onOpenSession(String sid, String query, String bookmarkUuid, int bookmarkPara) {
                if (destroyed || sid.isEmpty()) return;
                closeSettings();
                closeCenterPage();
                if (!bookmarkUuid.isEmpty()) {
                    DrawerModels.BookmarkItem bm = new DrawerModels.BookmarkItem(
                        "", sid, "", bookmarkUuid, 0L, Math.max(0, bookmarkPara), "assistant", "", 0L);
                    controller.onSwitchToBookmark(bm);
                } else {
                    SessionSummary summary = new SessionSummary(sid, "", 0L, 0L, false, 0, "");
                    controller.onSwitchToSession(summary, query);
                }
            }

            @Override public void onNewChat(String projectId, String projectPath, String projectName) {
                if (destroyed) return;
                closeSettings();
                closeCenterPage();
                controller.onSwitchToNewChat(projectId, projectPath, projectName);
                if (!projectPath.isEmpty()) {
                    composerView.setWorkspaceDir(projectPath);
                    files.setWorkingDirectory(projectPath);
                }
            }

            @Override public void onOpenFiles(String path) {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                shellHooks.onOpenFilesAt(path);
            }

            @Override public void onOpenPath(String path, int line) {
                if (destroyed || path.isEmpty()) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                NativeSurfaceCoordinator.this.onOpenPath(path, line);
            }

            @Override public void onOpenTerm(String cwd) { onOpenTerm(cwd, ""); }

            @Override public void onOpenTerm(String cwd, String login) {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                shellHooks.onOpenTerminalAt(cwd, login);
            }

            @Override public void onOpenGit(String cwd) {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                if (tools != null) tools.admin(ToolAdminPanel.Section.GIT);
            }

            @Override public void onOpenBrowser(String url) {
                if (destroyed) return;
                if (paneMode == NativeWebSurfacePane.Mode.SETTINGS) closeSettings();
                if (tools != null) tools.browser(url);
            }

            @Override public void onInsertDraft(String text) {
                if (destroyed || text.isEmpty()) return;
                closeSettings();
                closeCenterPage();
                String current = composerView.currentInputText();
                String merged = current.isEmpty() ? (text + " ") : (current + (current.endsWith(" ") ? "" : " ") + text + " ");
                composerView.setInputText(merged, true);
            }

            @Override public void onOpenCmdPalette() {
                if (destroyed) return;
                closeSettings();
                closeCenterPage();
                String cur = composerView.currentInputText();
                composerView.setInputText(cur.startsWith("/") ? cur : ("/" + cur), true);
            }

            @Override public void onEditNavPins() {
                if (destroyed) return;
                closeSettings();
                shellHooks.onOpenDrawerForPinEdit();
            }

            @Override public void onThemePreferenceChanged() {
                if (destroyed) return;
                chatView.applySelectedTheme(NativeTheme.defaultTheme(act));
                UserFontSync.ensureActiveCached(act, () -> { if (!destroyed) chatView.applySelectedTheme(NativeTheme.defaultTheme(act)); });
            }
            @Override public void onUiPrefChanged(String key, Object val) { if (!destroyed) uiSync.applyUiChange(key, val); }
            @Override public void onProfileChanged(String profileJson) { if (!destroyed) uiSync.applyStoredProfile(profileJson); }
            @Override public void onLanguageChanged(String lang) {
                if (destroyed) return;
                if (lang != null && !lang.isEmpty()) NativeHostBridge.setLang(lang);
                chatView.applySelectedTheme(NativeTheme.defaultTheme(act));
            }
            @Override public void onDataMutated(String apiPath) {
                if (destroyed) return;
                controller.onSurfaceDataMutated(apiPath);
                if (shouldRefreshAccountState(apiPath)) {
                    uiSync.refreshAccountState();
                }
            }

            @Override public boolean onLaunchFileChooser(Intent intent, ValueCallback<Uri[]> callback) {
                if (destroyed || !isPaneAlive(paneMode, paneGen)) return false;
                cancelPendingFilesFor(paneMode, paneGen);
                int reqCode = allocateFileReqCode();
                pendingFiles.put(reqCode, new PendingFileReq(paneMode, paneGen, callback));
                try {
                    act.startActivityForResult(intent, reqCode);
                    return true;
                } catch (RuntimeException unavailable) {
                    pendingFiles.remove(reqCode);
                    return false;
                }
            }
        };
    }
}
