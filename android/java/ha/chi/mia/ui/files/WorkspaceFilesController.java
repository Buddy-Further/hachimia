package ha.chi.mia.ui.files;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Owns navigation and request lifetimes; the shell supplies the authenticated read-only API. */
public final class WorkspaceFilesController {
    public interface Source {
        WorkspaceFiles.Directory list(String path) throws IOException;
        WorkspaceFiles.Document file(String path) throws IOException;
        WorkspaceFiles.Document diff(String path) throws IOException;
    }

    private record Result<T>(T value, String error) {}
    private final Context context;
    private final Source source;
    private final Runnable onClose;
    private Predicate<String> tool = path -> false;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
        new LinkedBlockingDeque<>(), r -> new Thread(r, "hachimia-files"));
    private final WorkspaceFileTree tree = new WorkspaceFileTree();
    private WorkspaceFilesPane pane;
    private NativeTheme theme;
    private Future<?> directoryWork, documentWork;
    private final Map<String, Future<?>> branchRequests = new HashMap<>();
    private long directoryGen, documentGen;
    private String currentFolder = "", workingDir = "", requestedFolder = "", directoryError = "";
    private String file = "";
    private boolean followWorkingDir = true, visible, destroyed, rootLoading, showingDiff, textCandidate;
    private int left, top, right, bottom;
    private List<String> roots = List.of();
    private WorkspaceFiles.Document code, diff;

    public WorkspaceFilesController(Context context, NativeTheme theme, Source source, Runnable onClose) {
        this.context = context;
        this.theme = theme;
        this.source = source;
        this.onClose = onClose;
        io.allowCoreThreadTimeOut(true);
    }

    public void setToolOpener(Predicate<String> opener) { tool = opener; }

    public String folder() { return currentFolder.isEmpty() ? workingDir : currentFolder; }

    public void browseFolder(String path) {
        if (!visible || destroyed) return;
        followWorkingDir = false;
        navigate(path);
    }

    public void showSource(String path) {
        if (!visible || destroyed) return;
        showTree();
        file = path;
        textCandidate = true;
        selectMode(false, true);
    }

    public View view() {
        if (pane == null) {
            pane = new WorkspaceFilesPane(context, theme, new WorkspaceFilesPane.Actions() {
                @Override public void browse() { showTree(); }
                @Override public void reload() { reloadVisible(); }
                @Override public void close() { onClose.run(); }
                @Override public void up() { goUp(); }
                @Override public void code() { selectMode(false, false); }
                @Override public void diff() { selectMode(true, false); }
                @Override public void root(String path) {
                    followWorkingDir = path.equals(workingDir);
                    navigate(path);
                }
            }, this::activateRow, row -> {
                if (visible && file.isEmpty() && tree.hasVisiblePath(row.path()) && row.entry().directory()) {
                    followWorkingDir = false;
                    navigate(row.path());
                }
            });
            pane.setInsets(left, top, right, bottom);
        }
        return pane;
    }

    public void applyTheme(NativeTheme next) {
        theme = next;
        if (pane != null) pane.applyTheme(next);
    }

    public void onGeometryChanged() {
        if (pane != null) pane.dismissLocations();
    }

    public void setInsets(int left, int top, int right, int bottom) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        if (pane != null) pane.setInsets(left, top, right, bottom);
    }

    public void setWorkingDirectory(String path) {
        String next = path != null && path.startsWith("/") ? path : "";
        if (workingDir.equals(next)) return;
        workingDir = next;
        if (visible && followWorkingDir && !requestedFolder.equals(workingDir)) navigate(workingDir);
        else if (visible) renderTree();
    }

    public void setVisible(boolean next) {
        if (destroyed || visible == next) return;
        visible = next;
        if (next) {
            view();
            if (tree.root() == null || (followWorkingDir && !requestedFolder.equals(workingDir))) {
                navigate(followWorkingDir ? workingDir : requestedFolder);
            } else {
                pane.showTree(currentFolder);
                renderTree();
            }
        } else {
            cancelFolderRequests();
            rootLoading = false;
            tree.cancelLoads();
            pane.dismissLocations();
            showTree();
        }
    }

    public boolean back() {
        if (!visible) return false;
        if (pane.dismissLocations()) return true;
        if (file.isEmpty()) return false;
        showTree();
        return true;
    }

    private void navigate(String path) {
        if (!visible || destroyed) return;
        cancelFolderRequests();
        showTree();
        rootLoading = true;
        requestedFolder = path;
        currentFolder = path;
        directoryError = "";
        tree.reset(null);
        pane.scrollTreeToTop();
        renderTree();
        long gen = directoryGen;
        directoryWork = request(() -> source.list(path), result -> {
            if (!visible || gen != directoryGen) return;
            directoryWork = null;
            rootLoading = false;
            directoryError = result.error();
            WorkspaceFiles.Directory data = result.value();
            if (data != null) {
                currentFolder = data.path();
                roots = data.roots();
                tree.reset(data);
            }
            renderTree();
        });
    }

    private void cancelFolderRequests() {
        directoryGen++;
        cancel(directoryWork);
        directoryWork = null;
        for (Future<?> request : branchRequests.values()) cancel(request);
        branchRequests.clear();
    }

    private void goUp() {
        if (!visible || rootLoading || currentFolder.isEmpty() || "/".equals(currentFolder)) return;
        var root = tree.root();
        String parent = root != null ? root.parent() : WorkspaceFiles.parent(currentFolder);
        if (!parent.equals(currentFolder)) {
            followWorkingDir = false;
            navigate(parent);
        }
    }

    private void activateRow(WorkspaceFileTree.Row row) {
        if (!visible || !file.isEmpty() || !tree.hasVisiblePath(row.path())) return;
        if (!row.entry().directory()) {
            if (tool.test(row.path())) return;
            file = row.path();
            textCandidate = row.entry().textCandidate();
            selectMode(false, true);
            return;
        }
        boolean retry = !row.error().isEmpty();
        if (!retry && tree.isOpen(row.path())) {
            tree.close(row.path());
            renderTree();
            return;
        }
        if (tree.open(row.path())) {
            long gen = directoryGen;
            branchRequests.put(row.path(), request(() -> source.list(row.path()), result -> {
                if (!visible || gen != directoryGen) return;
                branchRequests.remove(row.path());
                tree.completed(row.path(), result.value(), result.error());
                renderTree();
            }));
        }
        renderTree();
    }

    private void renderTree() {
        var root = tree.root();
        List<WorkspaceFileTree.Row> rows = tree.rows();
        String status = rootLoading ? NativeTheme.t("加载中…")
            : !directoryError.isEmpty() ? NativeTheme.f("加载失败：{0}", directoryError)
            : tree.partial() ? NativeTheme.t("仅显示部分文件")
            : rows.isEmpty() ? NativeTheme.t("空目录") : "";
        boolean canUp = !rootLoading && !currentFolder.isEmpty() && !"/".equals(currentFolder)
            && (root == null || !root.path().equals(root.parent()));
        pane.setTree(currentFolder, canUp, workingDir, roots, rows, status);
    }

    private void showTree() {
        documentGen++;
        cancel(documentWork);
        documentWork = null;
        file = "";
        code = null;
        diff = null;
        if (pane != null) pane.showTree(currentFolder);
    }

    private void reloadVisible() {
        if (!visible) return;
        if (file.isEmpty()) navigate(requestedFolder);
        else selectMode(showingDiff, true);
    }

    private void selectMode(boolean nextDiff, boolean force) {
        if (!visible || file.isEmpty()) return;
        if (!force && showingDiff == nextDiff && documentWork != null && !documentWork.isDone()) return;
        showingDiff = nextDiff;
        long gen = ++documentGen;
        cancel(documentWork);
        documentWork = null;
        String path = file;
        if (!nextDiff && !textCandidate) {
            pane.showPreview(path, false, null, NativeTheme.t("此文件类型暂不支持预览"));
            return;
        }
        WorkspaceFiles.Document cached = nextDiff ? diff : code;
        if (!force && cached != null) { renderDocument(path, nextDiff, cached, ""); return; }
        if (nextDiff) diff = null; else code = null;
        pane.showPreview(path, nextDiff, null, NativeTheme.t("加载中…"));
        documentWork = request(() -> nextDiff ? source.diff(path) : source.file(path), result -> {
            if (!visible || gen != documentGen) return;
            documentWork = null;
            if (nextDiff) diff = result.value(); else code = result.value();
            renderDocument(path, nextDiff, result.value(), result.error());
        });
    }

    private void renderDocument(String path, boolean diffMode, WorkspaceFiles.Document data, String error) {
        String status;
        if (!error.isEmpty()) status = NativeTheme.f("加载失败：{0}", error);
        else if (data.partial()) status = NativeTheme.t("只显示开头的一部分");
        else if (data.block().code().isEmpty()) status = NativeTheme.t(diffMode ? "没有未提交的改动" : "文件是空的");
        else status = "";
        pane.showPreview(path, diffMode, data, status);
    }

    private <T> Future<?> request(Callable<T> body, Consumer<Result<T>> receive) {
        return io.submit(() -> {
            Result<T> result;
            try {
                result = new Result<>(body.call(), "");
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) return;
                String detail = e.getMessage();
                if (detail == null || detail.trim().isEmpty()) detail = NativeTheme.t("读取失败");
                result = new Result<>(null, detail.length() > 220 ? detail.substring(0, 220) + "…" : detail);
            }
            Result<T> done = result;
            if (!Thread.currentThread().isInterrupted()) main.post(() -> { if (!destroyed) receive.accept(done); });
        });
    }

    private void cancel(Future<?> work) {
        if (work == null) return;
        work.cancel(true);
        if (work instanceof Runnable task) io.remove(task);
    }

    public void destroy() {
        destroyed = true;
        if (pane != null) pane.dismissLocations();
        cancelFolderRequests();
        showTree();
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
