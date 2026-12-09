package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.widget.Toast;

import ha.chi.mia.ui.chat.core.ChatLightboxDialog;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.files.WorkspaceFilesController;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ToolDocument;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.web.BrowserToolPanel;
import ha.chi.mia.ui.web.DocumentToolPanel;
import ha.chi.mia.ui.web.NativeReferencePane;
import ha.chi.mia.ui.web.PdfToolboxPanel;
import ha.chi.mia.ui.web.ToolAdminPanel;
import ha.chi.mia.ui.web.ToolPanel;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Dev-only non-terminal tool router. Owns one right-side pane and its choice dialogs. */
final class NativeWorkspaceTools {
    private final Activity act;
    private final WorkspaceColumns columns;
    private final WorkspaceFilesController files;
    private final ComposerView composer;
    private final Supplier<ChatState> state;
    private final Runnable beforeOpen, showFiles;
    private final PdfFileChooser pdfFiles;
    private final PdfToolboxPanel.Jobs pdfJobs = new PdfToolboxPanel.Jobs() {
        private volatile String id = "";
        @Override public String latest() { return id; }
        @Override public void remember(String next) { id = next; }
    };
    private ToolPanel current;
    private NativeTheme theme;
    private Runnable pickSystemFileAction;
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
        this.state = state;
        this.beforeOpen = beforeOpen;
        this.showFiles = showFiles;
        pdfFiles = new PdfFileChooser(act);
        files.setToolOpener(this::openFile);
        files.setHostActions(new WorkspaceFilesController.HostActions() {
            @Override public boolean openImage(String path) {
                if (disposed || path == null || path.isEmpty()) return false;
                ImageBlock blk = new ImageBlock("fs:" + path, "", "assistant", path, "", WorkspaceFiles.name(path), 0, 0, false);
                ChatLightboxDialog.show(act, blk, chatView.imageLoader(), NativeWorkspaceTools.this.theme);
                return true;
            }
            @Override public boolean openArchive(String path) { if (disposed) return false; admin(ToolAdminPanel.Section.ARCHIVES); return true; }
            @Override public void openGit() { admin(ToolAdminPanel.Section.GIT); }
            @Override public void openPdfToolbox() { openPdfTools(""); }
            @Override public void openArchives() { admin(ToolAdminPanel.Section.ARCHIVES); }
            @Override public void openCodeEditor(String path) { admin(ToolAdminPanel.Section.CODE); }
            @Override public void insertPath(String path) {
                if (disposed || path == null || path.isEmpty()) return;
                try { draft().accept("@" + path); } catch (IllegalStateException ignored) { /* draft() already toasted */ }
            }
            @Override public void openTerminal(String dir) { if (!disposed && openTerminal != null) openTerminal.accept(dir); }
            @Override public void pickSystemFile() { if (!disposed && pickSystemFileAction != null) pickSystemFileAction.run(); }
        });
    }

    void setPickSystemFileAction(Runnable action) { pickSystemFileAction = action; }

    ToolPanel current() { return current; }
    void applyTheme(NativeTheme next) { theme = next; if (current != null) current.applyTheme(next); }

    private void show(Supplier<ToolPanel> panel) {
        if (disposed) return;
        close();
        beforeOpen.run();
        current = panel.get();
        columns.setTool(current);
    }

    boolean openFile(String path) {
        var file = ToolDocument.of(path);
        if (file == null || disposed) return false;
        if (file.kind() == ToolDocument.Kind.HTML) {
            var append = draft();
            show(() -> new BrowserToolPanel(act, theme, file, this::close, () -> {
                close(); showFiles.run(); files.showSource(file.path());
            }, append));
        } else {
            Runnable toolbox = file.kind() == ToolDocument.Kind.PDF ? () -> openPdfTools(file.path()) : null;
            show(() -> new DocumentToolPanel(act, theme, file, this::close, toolbox));
        }
        return true;
    }

    boolean openLink(NativeChatView.LinkAction link) {
        if (link.kind() == NativeChatView.LinkKind.LOCAL_FILE) return openFile(link.target());
        if (link.kind() != NativeChatView.LinkKind.EXTERNAL) return false;
        var url = ToolBrowserPolicy.webUrl(link.target());
        if (url == null) return false; // Keep the existing handler for non-HTTP intents.
        browser(url.toASCIIString());
        return true;
    }

    void browser() { browser(""); }
    void browser(String url) {
        var append = draft();
        show(() -> new BrowserToolPanel(act, theme, null, this::close, null, append, url));
    }

    void reference(boolean changelog) { show(() -> new NativeReferencePane(act, theme, changelog, this::close)); }

    void admin(ToolAdminPanel.Section section) {
        var append = draft();
        String workspace = state.get().cwd();
        if (workspace.isEmpty()) workspace = files.folder();
        String pinned = workspace;
        show(() -> new ToolAdminPanel(act, theme, section, pinned, append, this::close));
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
        option(options, actions, "浏览器", this::browser);
        option(options, actions, "PDF 工具箱", () -> openPdfTools(""));
        option(options, actions, "Git", () -> admin(ToolAdminPanel.Section.GIT));
        option(options, actions, "项目", () -> admin(ToolAdminPanel.Section.PROJECTS));
        option(options, actions, "定时任务", () -> admin(ToolAdminPanel.Section.SCHEDULE));
        option(options, actions, "扩展", () -> admin(ToolAdminPanel.Section.EXTENSIONS));
        option(options, actions, "用量统计", () -> admin(ToolAdminPanel.Section.USAGE));
        option(options, actions, "登录与密钥", () -> admin(ToolAdminPanel.Section.ACCOUNTS));
        option(options, actions, "压缩包", () -> admin(ToolAdminPanel.Section.ARCHIVES));
        option(options, actions, "编辑代码", () -> admin(ToolAdminPanel.Section.CODE));
        option(options, actions, "帮助", () -> reference(false));
        option(options, actions, "更新日志", () -> reference(true));
        option(options, actions, "帮助与诊断", () -> admin(ToolAdminPanel.Section.HELP));
        ThemeDialogHelper.showZeroAnim(new android.app.AlertDialog.Builder(act).setTitle(NativeTheme.t("工具"))
            .setItems(options.toArray(new String[0]), (dialog, which) -> actions.get(which).run()).create());
    }

    private static void option(ArrayList<String> labels, ArrayList<Runnable> actions, String key, Runnable action) {
        labels.add(NativeTheme.t(key)); actions.add(action);
    }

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

    boolean close() {
        if (current == null) return false;
        pdfFiles.close();
        var panel = current;
        current = null;
        panel.destroy();
        columns.setTool(null);
        return true;
    }

    void destroy() { disposed = true; close(); pdfFiles.close(); }
}
