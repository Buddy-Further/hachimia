package ha.chi.mia.ui.files;

import android.app.AlertDialog;
import android.content.Context;

import ha.chi.mia.ui.model.PathTarget;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * 文件面板单击路由、行操作菜单（下载导出/分享/压缩/解压/安装/音视频）与弹窗助手。
 * 严格遵守 ui/files 包依赖边界：不引用 ui/net 或 ui/web，所有外部操作经 HostActions 回调 ui/shell。
 */
final class WorkspaceFileActionsHelper {
    interface RowOps {
        void openFolder(String path);
        void rename(String path, String currentName);
        void delete(String path, boolean dir);
        void trackDialog(AlertDialog dlg);
    }

    private WorkspaceFileActionsHelper() {}

    static boolean openFileRow(WorkspaceFileTree.Row row,
                               WorkspaceFilesController.HostActions host,
                               Predicate<String> toolOpener) {
        if (row == null) return false;
        String path = row.path();
        if (PathTarget.isApkPath(path)) {
            host.installApk(path);
            return true;
        }
        if (row.entry().isImage() && host.openImage(path)) return true;
        if (row.entry().isArchive() && host.openArchive(path)) return true;
        if (PathTarget.isMediaPath(path)) {
            host.openMedia(path, PathTarget.guessMime(path));
            return true;
        }
        return toolOpener != null && toolOpener.test(path);
    }

    static String selectionOpenLabelKey(WorkspaceFileTree.Row selected) {
        if (selected == null) return "打开";
        if (PathTarget.isApkPath(selected.path())) return "安装应用";
        if (selected.entry().isArchive()) return "打开压缩包";
        if (selected.entry().textCandidate()) return "打开 / 编辑";
        return "打开";
    }

    static AlertDialog showRowMenu(Context ctx, NativeTheme theme, WorkspaceFileTree.Row row,
                                   WorkspaceFilesController.HostActions host, RowOps ops) {
        if (ctx == null || row == null) return null;
        boolean dir = row.entry().directory();
        String path = row.path();
        String name = row.entry().name();
        String mime = PathTarget.guessMime(path);
        List<String> labels = new ArrayList<>();
        List<Runnable> runs = new ArrayList<>();

        if (dir) {
            addItem(labels, runs, NativeTheme.t("进入目录"), () -> ops.openFolder(path));
        } else if (PathTarget.isApkPath(path)) {
            addItem(labels, runs, NativeTheme.t("安装应用"), () -> host.installApk(path));
        } else if (row.entry().isArchive()) {
            addItem(labels, runs, NativeTheme.t("打开压缩包"), () -> host.openArchive(path));
            addItem(labels, runs, NativeTheme.t("解压"), () -> promptExtract(ctx, theme, path, name, host, ops));
        } else if (PathTarget.isMediaPath(path)) {
            addItem(labels, runs, NativeTheme.t("播放音视频"), () -> host.openMedia(path, mime));
        } else if (row.entry().textCandidate()) {
            addItem(labels, runs, NativeTheme.t("编辑代码"), () -> host.openCodeEditor(path));
        }

        addItem(labels, runs, NativeTheme.t("引用路径到输入框"), () -> host.insertPath(path));
        if (dir) {
            addItem(labels, runs, NativeTheme.t("在此打开终端"), () -> host.openTerminal(path));
        } else {
            addItem(labels, runs, NativeTheme.t("保存到…"), () -> host.saveAsFile(path, mime));
            addItem(labels, runs, NativeTheme.t("分享"), () -> host.shareFile(path, mime));
        }
        addItem(labels, runs, NativeTheme.t("压缩"), () -> promptCompress(ctx, theme, path, name, host, ops));
        addItem(labels, runs, NativeTheme.t("重命名"), () -> ops.rename(path, name));
        addItem(labels, runs, NativeTheme.t("删除"), () -> ops.delete(path, dir));

        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(name)
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which >= 0 && which < runs.size()) runs.get(which).run();
            })
            .setNegativeButton(NativeTheme.t("取消"), null)
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
        return dlg;
    }

    private static void promptCompress(Context ctx, NativeTheme theme, String path, String name,
                                       WorkspaceFilesController.HostActions host, RowOps ops) {
        String defName = name + ".zip";
        ops.trackDialog(WorkspaceFileDialogs.showNamePrompt(ctx, theme, "压缩", defName, rawName -> {
            String fileName = rawName.toLowerCase(Locale.ROOT).endsWith(".zip") ? rawName : (rawName + ".zip");
            String dest = joinChild(WorkspaceFiles.parent(path), fileName);
            host.compressItems(List.of(path), dest);
        }));
    }

    private static void promptExtract(Context ctx, NativeTheme theme, String path, String name,
                                      WorkspaceFilesController.HostActions host, RowOps ops) {
        String defFolder = stripArchiveExt(name);
        ops.trackDialog(WorkspaceFileDialogs.showNamePrompt(ctx, theme, "解压", defFolder, folderName -> {
            String destDir = joinChild(WorkspaceFiles.parent(path), folderName);
            host.extractArchive(path, destDir);
        }));
    }

    private static String stripArchiveExt(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : new String[] { ".tar.gz", ".tar.bz2", ".tar.xz" }) {
            if (lower.endsWith(ext) && name.length() > ext.length()) {
                return name.substring(0, name.length() - ext.length());
            }
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) return name.substring(0, dot);
        return name + "_unpacked";
    }

    private static String joinChild(String parent, String name) {
        if (parent == null || parent.isEmpty() || "/".equals(parent)) return "/" + name;
        return parent.endsWith("/") ? (parent + name) : (parent + "/" + name);
    }

    private static void addItem(List<String> labels, List<Runnable> runs, String label, Runnable action) {
        labels.add(label);
        runs.add(action);
    }
}
