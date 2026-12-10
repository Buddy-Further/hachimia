package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.chat.core.ChatLightboxDialog;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.files.WorkspaceFilesController;
import ha.chi.mia.ui.model.AdminRequest;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.PathTarget;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ToolDocument;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.net.WorkspaceFileClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.web.BrowserToolPanel;
import ha.chi.mia.ui.web.DocumentToolPanel;
import ha.chi.mia.ui.web.NativeReferencePane;
import ha.chi.mia.ui.web.PdfToolboxPanel;
import ha.chi.mia.ui.web.SurfaceViewerToolPanel;
import ha.chi.mia.ui.web.ToolAdminPanel;
import ha.chi.mia.ui.web.ToolPanel;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Dev-only non-terminal tool router. Owns one right-side pane and its choice dialogs. */
public final class NativeWorkspaceTools {
    private final Activity act;
    private final WorkspaceColumns columns;
    private final WorkspaceFilesController files;
    private final ComposerView composer;
    private final NativeChatView chatView;
    private final Supplier<ChatState> state;
    private final Runnable beforeOpen, showFiles;
    private final PdfFileChooser pdfFiles;
    private final ExecutorService statIo = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "tools-path-stat"); t.setDaemon(true); return t; });
    private final PdfToolboxPanel.Jobs pdfJobs = new PdfToolboxPanel.Jobs() {
        private volatile String id = "";
        @Override public String latest() { return id; }
        @Override public void remember(String next) { id = next; }
    };
    private ToolPanel current;
    private NativeTheme theme;
    private Runnable pickSystemFileAction;
    private BiPredicate<String, String> saveAsHandler;
    private boolean disposed;

    NativeWorkspaceTools(Activity act, NativeTheme theme, WorkspaceColumns columns, WorkspaceFilesController files,
                         ComposerView composer, NativeChatView chatView, Supplier<ChatState> state,
                         Runnable beforeOpen, Runnable showFiles, Consumer<String> openTerminal) {
        ToolPanel.initializeDevProcess();
        this.act = act;
        this.theme = theme;
        this.columns = columns;
        this.files = files;
        this.composer = composer;
        this.chatView = chatView;
        this.state = state;
        this.beforeOpen = beforeOpen;
        this.showFiles = showFiles;
        pdfFiles = new PdfFileChooser(act);
        files.setToolOpener(this::openFileFromTree);
        files.setHostActions(new WorkspaceFilesController.HostActions() {
            @Override public boolean openImage(String path) {
                if (disposed || path == null || path.isEmpty()) return false;
                ImageBlock blk = new ImageBlock("fs:" + path, "", "assistant", path, "", WorkspaceFiles.name(path), 0, 0, false);
                ChatLightboxDialog.show(act, blk, chatView.imageLoader(), NativeWorkspaceTools.this.theme);
                return true;
            }
            @Override public boolean openArchive(String path) { return !disposed && NativeWorkspaceTools.this.openArchive(path); }
            @Override public void openGit() { openGitForFiles(); }
            @Override public void openPdfToolbox() { openPdfTools(""); }
            @Override public void openArchives() { admin(ToolAdminPanel.Section.ARCHIVES, files.folder(), "", 0); }
            @Override public void openCodeEditor(String path) { NativeWorkspaceTools.this.openCodeEditor(path, 0); }
            @Override public void insertPath(String path) {
                if (disposed || path == null || path.isEmpty()) return;
                try { draft().accept("@" + path); } catch (IllegalStateException ignored) { /* draft() already toasted */ }
            }
            @Override public void openTerminal(String dir) { if (!disposed && openTerminal != null) openTerminal.accept(dir); }
            @Override public void pickSystemFile() { if (!disposed && pickSystemFileAction != null) pickSystemFileAction.run(); }
            @Override public void saveAsFile(String path, String mime) { if (!disposed && saveAsHandler != null) saveAsHandler.test(path, mime); }
            @Override public void shareFile(String path, String mime) { if (!disposed) NativePathRouteHelper.shareFile(act, path, mime); }
            @Override public void compressItems(List<String> items, String destPath) {
                if (!disposed) NativePathRouteHelper.compressItems(act, items, destPath, files::reloadVisible);
            }
            @Override public void extractArchive(String path, String destDir) {
                if (!disposed) NativePathRouteHelper.extractArchive(act, path, destDir, files::reloadVisible);
            }
            @Override public void installApk(String path) { if (!disposed) NativePathRouteHelper.installApk(act, path); }
            @Override public void openMedia(String path, String mime) { if (!disposed) NativePathRouteHelper.openMedia(act, path, mime); }
        });
    }

    void setPickSystemFileAction(Runnable action) { pickSystemFileAction = action; }
    void setSaveAsHandler(BiPredicate<String, String> handler) { saveAsHandler = handler; }
    ToolPanel current() { return current; }
    void applyTheme(NativeTheme next) { theme = next; if (current != null) current.applyTheme(next); }

    public static boolean requiresDirtyConfirm(boolean hasPanel, boolean isSurfaceViewer, boolean isDirty) {
        return hasPanel && isSurfaceViewer && isDirty;
    }

    public static PathTarget preserveProgrammaticPath(String rawPath, PathTarget parsed) {
        if (rawPath != null && rawPath.startsWith("/") && !rawPath.equals(rawPath.trim())
                && parsed != null && rawPath.trim().equals(parsed.path())) {
            return new PathTarget(rawPath, parsed.line(), parsed.kind());
        }
        return parsed;
    }

    private void runAfterDirtyCheck(Runnable nextAction) {
        if (disposed) return;
        if (current instanceof SurfaceViewerToolPanel vp && requiresDirtyConfirm(true, true, vp.isDirty())) {
            vp.confirmDiscard(() -> { if (!disposed) nextAction.run(); });
            return;
        }
        nextAction.run();
    }

    private void show(Supplier<ToolPanel> panel) {
        runAfterDirtyCheck(() -> {
            closeImmediate();
            beforeOpen.run();
            current = panel.get();
            columns.setTool(current);
        });
    }

    private boolean openFileFromTree(String path) {
        if (disposed || path == null || path.isEmpty()) return false;
        if (ToolDocument.of(path) != null) return openFile(path);
        return openFileViewer(path, 0);
    }

    boolean openFile(String path) {
        var file = ToolDocument.of(path);
        if (file == null || disposed) return false;
        if (file.kind() == ToolDocument.Kind.HTML) {
            var append = draft();
            show(() -> new BrowserToolPanel(act, theme, file, this::close, () -> {
                openFileViewer(file.path(), 0);
            }, append));
        } else {
            Runnable toolbox = file.kind() == ToolDocument.Kind.PDF ? () -> openPdfTools(file.path()) : null;
            show(() -> new DocumentToolPanel(act, theme, file, this::close, toolbox));
        }
        return true;
    }

    public static PathTarget resolveClassifiedLocal(NativeChatView.LinkAction link) {
        if (link == null) return null;
        if (!link.exactPath().isEmpty()) return PathTarget.ofExactPath(link.exactPath(), link.line());
        String t = link.target();
        if (t == null || t.isEmpty()) return null;
        return (t.startsWith("/") && new File(t).exists())
            ? PathTarget.ofExactPath(t, 0) : PathTarget.parseClassifiedLocal(t, 0);
    }

    public static PathTarget resolveOpenPath(String rawPath, int explicitLine) {
        if (rawPath == null || rawPath.isEmpty()) return null;
        if (rawPath.startsWith("/")) {
            return (new File(rawPath).exists() || explicitLine > 0)
                ? PathTarget.ofExactPath(rawPath, explicitLine)
                : preserveProgrammaticPath(rawPath, PathTarget.parseBareLocal(rawPath));
        }
        return PathTarget.parse(rawPath, explicitLine);
    }

    boolean openLink(NativeChatView.LinkAction link) {
        if (link == null) return false;
        if (link.kind() == NativeChatView.LinkKind.LOCAL_IMAGE || link.kind() == NativeChatView.LinkKind.LOCAL_FILE) {
            return !disposed && openResolvedTarget(resolveClassifiedLocal(link));
        }
        if (link.kind() != NativeChatView.LinkKind.EXTERNAL) return false;
        var url = ToolBrowserPolicy.webUrl(link.target());
        if (url == null) return false; // Keep the existing handler for non-HTTP intents.
        browser(url.toASCIIString());
        return true;
    }

    boolean openPath(String rawPath, int explicitLine) {
        return !disposed && openResolvedTarget(resolveOpenPath(rawPath, explicitLine));
    }

    private boolean openResolvedTarget(PathTarget target) {
        if (target == null || target.path().isEmpty()) return false;
        if (target.kind() == PathTarget.Kind.DIRECTORY) {
            openDirectory(target.path());
            return true;
        }
        File local = new File(target.path());
        if (local.isDirectory()) {
            openDirectory(target.path());
            return true;
        }
        if (!local.exists() && target.kind() == PathTarget.Kind.TEXT_OR_CODE) {
            statAndRoute(target);
            return true;
        }
        return routeFileTarget(target, local.isFile() ? local.length() : -1L, false);
    }

    void openDirectory(String path) {
        if (disposed || path == null || path.isEmpty()) return;
        runAfterDirtyCheck(() -> {
            closeImmediate();
            showFiles.run();
            files.browseFolder(path);
        });
    }

    private void statAndRoute(PathTarget target) {
        statIo.execute(() -> {
            try {
                WorkspaceFileClient.Stat st = new WorkspaceFileClient(act).stat(target.path());
                act.runOnUiThread(() -> {
                    if (disposed) return;
                    if (st.dir()) openDirectory(st.path());
                    else {
                        PathTarget resolved = PathTarget.ofExactPath(st.path(), target.line());
                        routeFileTarget(resolved != null ? resolved : target, st.size(), st.readonly());
                    }
                });
            } catch (Exception e) {
                act.runOnUiThread(() -> {
                    if (disposed) return;
                    String msg = e.getMessage();
                    String trimmed = msg == null ? "" : msg.trim();
                    String notice = "not found".equalsIgnoreCase(trimmed)
                        ? (NativeTheme.t("文件不存在：") + WorkspaceFiles.name(target.path()))
                        : NativeTheme.f("加载失败：{0}", trimmed.isEmpty() ? NativeTheme.t("读取失败") : trimmed);
                    Toast.makeText(act, notice, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private boolean routeFileTarget(PathTarget target, long knownSize, boolean readonly) {
        switch (target.kind()) {
            case DIRECTORY -> { openDirectory(target.path()); return true; }
            case IMAGE -> {
                ChatLightboxDialog.show(act, new ImageBlock("path:" + target.path().hashCode(), "",
                    "assistant", target.path(), "", WorkspaceFiles.name(target.path()), 0, 0, false),
                    chatView.imageLoader(), theme);
                return true;
            }
            case APK -> { NativePathRouteHelper.installApk(act, target.path()); return true; }
            case ARCHIVE -> { return openArchive(target.path()); }
            case DOCUMENT -> {
                ToolDocument doc = ToolDocument.of(target.path());
                if (target.line() > 0 && doc != null && doc.kind() == ToolDocument.Kind.HTML) {
                    return openFileViewer(target.path(), target.line());
                }
                return openFile(target.path());
            }
            case MEDIA -> { NativePathRouteHelper.openMedia(act, target.path(), target.mimeHint()); return true; }
            case TEXT_OR_CODE -> { return openFileViewer(target.path(), target.line()); }
        }
        return false;
    }

    boolean openArchive(String path) {
        if (disposed || path == null || path.isEmpty()) return false;
        if (PathTarget.isApkPath(path)) {
            NativePathRouteHelper.installApk(act, path);
            return true;
        }
        if (NativeHostBridge.bridgeOnly()) return openFileViewer(path, 0);
        AdminRequest.TargetScope scope = AdminRequest.resolveTargetScope(path, currentWorkspace());
        try {
            AdminRequest.route(AdminRequest.Op.ARCHIVE_LIST,
                Map.of("file", scope.relativePath(), "dir", ""), scope.workspace());
            admin(ToolAdminPanel.Section.ARCHIVES, scope.workspace(), scope.relativePath(), 0);
            return true;
        } catch (IllegalArgumentException unsupported) {
            NativePathRouteHelper.openMedia(act, path, PathTarget.guessMime(path));
            return true;
        }
    }

    boolean openFileViewer(String path, int line) {
        if (disposed || path == null || path.isEmpty()) return false;
        if (!NativeHostBridge.bridgeOnly()) {
            NativePathRouteHelper.openNativeTextPreview(act, theme, path, line, null);
            return true;
        }
        if (current instanceof SurfaceViewerToolPanel vp) {
            vp.openFile(path, line);
            return true;
        }
        ChatState snap = state.get();
        String sid = snap == null ? "" : snap.sessionId();
        String cwd = currentWorkspace();
        show(() -> new SurfaceViewerToolPanel(act, theme, path, line, sid, cwd, new SurfaceViewerToolPanel.Callbacks() {
            @Override public void onClose() { close(); }
            @Override public void onOpenFiles(String dir) { openDirectory(dir); }
            @Override public void onOpenPath(String nextPath, int nextLine) { openPath(nextPath, nextLine); }
            @Override public void onOpenHtmlPreview(String htmlPath) { openFile(htmlPath); }
            @Override public void onOpenGit(String dir) {
                String gitDir = (dir != null && dir.startsWith("/")) ? WorkspaceFiles.parent(dir) : currentWorkspace();
                admin(ToolAdminPanel.Section.GIT, gitDir, "", 0);
            }
            @Override public void onOpenBrowser(String url) { browser(url); }
            @Override public void onInsertDraft(String text) {
                try { draft().accept(text); } catch (IllegalStateException ignored) { /* draft() already toasted */ }
            }
            @Override public void onShareFile(String p) { NativePathRouteHelper.shareFile(act, p, ""); }
            @Override public void onInstallApk(String p) { NativePathRouteHelper.installApk(act, p); }
            @Override public void onFileSaved(String apiPath) { files.reloadVisible(); }
        }));
        return true;
    }

    void openCodeEditor(String path, int line) {
        if (disposed || path == null || path.isEmpty()) return;
        openFileViewer(path, line);
    }

    void browser() { browser(""); }
    void browser(String url) {
        var append = draft();
        show(() -> new BrowserToolPanel(act, theme, null, this::close, null, append, url));
    }

    void reference(boolean changelog) { show(() -> new NativeReferencePane(act, theme, changelog, this::close)); }

    private String currentWorkspace() {
        String workspace = state.get().cwd();
        return workspace.isEmpty() ? files.folder() : workspace;
    }

    void openGitForFiles() { String cwd = files.folder(); admin(ToolAdminPanel.Section.GIT, cwd.isEmpty() ? state.get().cwd() : cwd, "", 0); }
    void admin(ToolAdminPanel.Section section) { admin(section, currentWorkspace(), "", 0); }

    void admin(ToolAdminPanel.Section section, String workspaceOverride, String targetPath, int targetLine) {
        var append = draft();
        String pinned = workspaceOverride == null || workspaceOverride.isEmpty() ? currentWorkspace() : workspaceOverride;
        show(() -> new ToolAdminPanel(act, theme, section, pinned, targetPath, targetLine, append, this::close));
    }

    void openPdfTools(String file) {
        show(() -> new PdfToolboxPanel(act, theme, file, files.folder(), pdfJobs, this::close, pdfFiles::show, target -> {
            if (target.endsWith("/")) {
                close(); showFiles.run(); files.browseFolder(target.substring(0, target.length() - 1));
            } else openFile(target);
        }));
    }

    void menu() {
        if (disposed) return;
        var options = new ArrayList<String>();
        var actions = new ArrayList<Runnable>();
        option(options, actions, "浏览器", this::browser); option(options, actions, "PDF 工具箱", () -> openPdfTools(""));
        option(options, actions, "Git", () -> admin(ToolAdminPanel.Section.GIT)); option(options, actions, "项目", () -> admin(ToolAdminPanel.Section.PROJECTS));
        option(options, actions, "定时任务", () -> admin(ToolAdminPanel.Section.SCHEDULE)); option(options, actions, "扩展", () -> admin(ToolAdminPanel.Section.EXTENSIONS));
        option(options, actions, "用量统计", () -> admin(ToolAdminPanel.Section.USAGE)); option(options, actions, "登录与密钥", () -> admin(ToolAdminPanel.Section.ACCOUNTS));
        option(options, actions, "压缩包", () -> admin(ToolAdminPanel.Section.ARCHIVES)); option(options, actions, "帮助", () -> reference(false));
        option(options, actions, "更新日志", () -> reference(true)); option(options, actions, "帮助与诊断", () -> admin(ToolAdminPanel.Section.HELP));
        ThemeDialogHelper.showZeroAnim(new android.app.AlertDialog.Builder(act).setTitle(NativeTheme.t("工具"))
            .setItems(options.toArray(new String[0]), (dialog, which) -> actions.get(which).run()).create());
    }

    private static void option(ArrayList<String> labels, ArrayList<Runnable> actions, String key, Runnable action) { labels.add(NativeTheme.t(key)); actions.add(action); }

    private Consumer<String> draft() {
        var owner = state.get();
        return text -> {
            var active = state.get();
            if (disposed) return;
            if (owner.viewGen() != active.viewGen() || !owner.sessionId().equals(active.sessionId())) {
                toast("会话已切换，未插入草稿");
                throw new IllegalStateException("Draft owner changed");
            }
            if (!composer.appendToolDraft(owner.sessionId(), text)) {
                toast("未能插入草稿");
                throw new IllegalStateException("Draft rejected");
            }
            toast("已插入草稿，尚未发送");
        };
    }

    private void toast(String message) { Toast.makeText(act, NativeTheme.t(message), Toast.LENGTH_SHORT).show(); }

    boolean back() {
        if (current == null) return false;
        if (!current.back()) close();
        return true;
    }

    public static void closeThenCore(boolean disposed, boolean hasCurrent, boolean needsConfirm,
                                     Consumer<Runnable> confirmDiscard, Runnable closeImmediate, Runnable afterClosed) {
        if (disposed) return;
        if (!hasCurrent) { afterClosed.run(); return; }
        if (needsConfirm) { confirmDiscard.accept(() -> { closeImmediate.run(); afterClosed.run(); }); return; }
        closeImmediate.run();
        afterClosed.run();
    }

    void closeThen(Runnable afterClosed) {
        Runnable next = afterClosed == null ? () -> {} : afterClosed;
        boolean needsConfirm = current instanceof SurfaceViewerToolPanel vp && requiresDirtyConfirm(true, true, vp.isDirty());
        closeThenCore(disposed, current != null, needsConfirm,
            cb -> ((SurfaceViewerToolPanel) current).confirmDiscard(() -> { if (!disposed) cb.run(); }),
            this::closeImmediate, next);
    }

    boolean close() {
        if (current == null) return false;
        if (current instanceof SurfaceViewerToolPanel vp && requiresDirtyConfirm(true, true, vp.isDirty())) {
            vp.confirmDiscard(this::closeImmediate);
            return false;
        }
        return closeImmediate();
    }

    private boolean closeImmediate() {
        if (current == null) return false;
        pdfFiles.close();
        var panel = current;
        current = null;
        panel.destroy();
        columns.setTool(null);
        return true;
    }

    void destroy() { disposed = true; closeImmediate(); pdfFiles.close(); statIo.shutdownNow(); }
}
