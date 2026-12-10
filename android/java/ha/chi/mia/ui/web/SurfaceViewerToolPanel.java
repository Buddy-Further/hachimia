package ha.chi.mia.ui.web;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.ValueCallback;
import android.widget.FrameLayout;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;

/**
 * Right-side docked file viewer/editor hosting the original web #viewer inside an isolated,
 * cookie-free NativeWebSurfacePane (Mode.VIEWER). Gives 1:1 visual & feature parity with web.
 */
public final class SurfaceViewerToolPanel extends ToolPanel {
    public interface Callbacks {
        void onClose();
        void onOpenFiles(String path);
        void onOpenPath(String path, int line);
        void onOpenHtmlPreview(String path);
        void onOpenGit(String cwd);
        void onOpenBrowser(String url);
        void onInsertDraft(String text);
        void onShareFile(String path);
        void onInstallApk(String path);
        default void onFileSaved(String path) {}
    }

    private final NativeWebSurfacePane surface;
    private boolean disposed;

    public SurfaceViewerToolPanel(
        Activity act,
        NativeTheme theme,
        String filePath,
        int line,
        String sessionId,
        String cwd,
        Callbacks cb
    ) {
        super(act, theme, WorkspaceFiles.name(filePath == null ? "" : filePath), cb::onClose);
        hideHeader();
        surface = new NativeWebSurfacePane(
            act,
            theme,
            NativeWebSurfacePane.Mode.VIEWER,
            filePath == null ? "" : filePath,
            line > 0 ? Integer.toString(line) : "",
            "",
            false,
            false,
            sessionId == null ? "" : sessionId,
            cwd == null ? "" : cwd,
            LiveStatusModels.LiveSnapshot.EMPTY,
            createHost(cb)
        );
        body.addView(surface, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    public void openFile(String filePath, int line) {
        if (disposed || filePath == null || filePath.isEmpty()) return;
        title(WorkspaceFiles.name(filePath));
        surface.navigate(filePath, line > 0 ? Integer.toString(line) : "", "");
    }

    @Override public void applyTheme(NativeTheme next) {
        super.applyTheme(next);
        if (!disposed) surface.applyTheme(next);
    }

    @Override public boolean back() {
        if (disposed) return false;
        surface.requestBack();
        return true;
    }

    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        surface.destroy();
    }

    private NativeWebSurfacePane.Host createHost(Callbacks cb) {
        return new NativeWebSurfacePane.Host() {
            @Override public void onTitleChanged(String page, String title, String sub) {}
            @Override public void onPageChanged(String page) {}
            @Override public void onCloseRequested() { cb.onClose(); }
            @Override public void onOpenPage(String page, String sub) {}
            @Override public void onOpenSettings(String cat, boolean triggerIssue, boolean focusProfile) {}
            @Override public void onOpenSession(String sid, String query, String bookmarkUuid, int bookmarkPara) {}
            @Override public void onNewChat(String projectId, String projectPath, String projectName) {}
            @Override public void onOpenFiles(String path) { cb.onOpenFiles(path); }
            @Override public void onOpenPath(String path, int line) { cb.onOpenPath(path, line); }
            @Override public void onOpenHtmlPreview(String path) { cb.onOpenHtmlPreview(path); }
            @Override public void onOpenTerm(String cwd) {}
            @Override public void onOpenGit(String cwd) { cb.onOpenGit(cwd); }
            @Override public void onOpenBrowser(String url) { cb.onOpenBrowser(url); }
            @Override public void onInsertDraft(String text) { cb.onInsertDraft(text); }
            @Override public void onShareFile(String path) { cb.onShareFile(path); }
            @Override public void onInstallApk(String path) { cb.onInstallApk(path); }
            @Override public void onOpenCmdPalette() {}
            @Override public void onEditNavPins() {}
            @Override public void onThemePreferenceChanged() {}
            @Override public void onUiPrefChanged(String key, Object val) {}
            @Override public void onProfileChanged(String profileJson) {}
            @Override public void onLanguageChanged(String lang) {}
            @Override public void onDataMutated(String apiPath) {
                if (apiPath != null && apiPath.startsWith("/api/file/save")) cb.onFileSaved(apiPath);
            }
            @Override public boolean onLaunchFileChooser(Intent intent, ValueCallback<Uri[]> callback) { return false; }
        };
    }
}
