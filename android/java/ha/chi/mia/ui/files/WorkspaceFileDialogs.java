package ha.chi.mia.ui.files;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 原生文件栏右键/长按操作菜单、工具菜单及新建/重命名/删除确认对话框。 */
final class WorkspaceFileDialogs {
    interface RowMenuActions {
        void openFolder(String path);
        void insertPath(String path);
        void openCodeEditor(String path);
        void openTerminal(String dir);
        void rename(String path, String currentName);
        void delete(String path, boolean dir);
    }

    interface ToolsMenuActions {
        void toggleHidden();
        void newFile();
        void newFolder();
        void openGit();
        void openPdfToolbox();
        void openArchives();
    }

    /** 托管当前打开的文件对话框句柄，供控制器隐藏或销毁时统一关闭防泄漏与迟到回调。 */
    static final class DialogHolder {
        private AlertDialog active;

        void track(AlertDialog dlg) {
            dismiss();
            active = dlg;
            if (dlg != null) dlg.setOnDismissListener(d -> { if (active == dlg) active = null; });
        }

        void dismiss() {
            if (active == null) return;
            try { active.dismiss(); } catch (Exception ignored) { /* 窗口已摘除时忽略关闭异常 */ }
            active = null;
        }
    }

    private WorkspaceFileDialogs() {}

    static AlertDialog showRowMenu(Context ctx, NativeTheme theme, WorkspaceFileTree.Row row, RowMenuActions actions) {
        if (ctx == null || row == null) return null;
        boolean dir = row.entry().directory();
        String path = row.path();
        String name = row.entry().name();
        List<String> labels = new ArrayList<>();
        List<Runnable> runs = new ArrayList<>();
        if (dir) {
            labels.add(NativeTheme.t("进入目录"));
            runs.add(() -> actions.openFolder(path));
        }
        labels.add(NativeTheme.t("引用路径到输入框"));
        runs.add(() -> actions.insertPath(path));
        if (dir) {
            labels.add(NativeTheme.t("在此打开终端"));
            runs.add(() -> actions.openTerminal(path));
        } else if (row.entry().textCandidate()) {
            labels.add(NativeTheme.t("编辑代码"));
            runs.add(() -> actions.openCodeEditor(path));
        }
        labels.add(NativeTheme.t("重命名"));
        runs.add(() -> actions.rename(path, name));
        labels.add(NativeTheme.t("删除"));
        runs.add(() -> actions.delete(path, dir));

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

    static AlertDialog showNamePrompt(Context ctx, NativeTheme theme, String title, String initial, Consumer<String> onConfirm) {
        EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(theme.fg);
        input.setHintTextColor(theme.fgMuted);
        input.setTypeface(theme.uiTypeface);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14f));
        if (initial != null && !initial.isEmpty()) {
            input.setText(initial);
            input.setSelection(initial.length());
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(theme.dp(20), theme.dp(10), theme.dp(20), theme.dp(4));
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t(title))
            .setView(box)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("确定"), (d, w) -> {
                String val = input.getText() == null ? "" : input.getText().toString().trim();
                if (val.isEmpty() || ".".equals(val) || "..".equals(val) || val.indexOf('/') >= 0 || val.indexOf('\0') >= 0) {
                    Toast.makeText(ctx, NativeTheme.t("名称无效"), Toast.LENGTH_SHORT).show();
                    return;
                }
                onConfirm.accept(val);
            })
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
        return dlg;
    }

    static AlertDialog showDeleteConfirm(Context ctx, NativeTheme theme, String path, boolean dir, Runnable onConfirm) {
        String name = WorkspaceFiles.name(path);
        String msg = dir
            ? NativeTheme.f("将永久删除文件夹「{0}」及其全部内容，无法恢复。", name)
            : NativeTheme.f("将永久删除文件「{0}」，无法恢复。", name);
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("确认删除"))
            .setMessage(msg)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("删除"), (d, w) -> onConfirm.run())
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
        return dlg;
    }

    static AlertDialog showBatchDeleteConfirm(Context ctx, NativeTheme theme, int count, Runnable onConfirm) {
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("确认删除"))
            .setMessage(NativeTheme.f("将永久删除选中的 {0} 项，无法恢复。", count))
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("删除"), (d, w) -> onConfirm.run())
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
        return dlg;
    }

    static PopupWindow showToolsMenu(
        Context ctx, NativeTheme theme, View anchor, int maxWidthPx, boolean showHidden, ToolsMenuActions actions
    ) {
        if (anchor == null || anchor.getWindowToken() == null || maxWidthPx <= 0) return null;
        LinearLayout menu = new LinearLayout(ctx);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(theme.dp(4), theme.dp(4), theme.dp(4), theme.dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.tokens.bg2);
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(10f)));
        bg.setStroke(theme.borderPx(1f), theme.tokens.border);
        menu.setBackground(bg);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(menu);

        List<String> labels = List.of(
            (showHidden ? "✓ " : "   ") + NativeTheme.t("显示隐藏文件"),
            NativeTheme.t("新建文件"),
            NativeTheme.t("新建文件夹"),
            "Git",
            NativeTheme.t("PDF 工具箱"),
            NativeTheme.t("压缩包")
        );
        List<Runnable> runs = List.of(
            actions::toggleHidden, actions::newFile, actions::newFolder,
            actions::openGit, actions::openPdfToolbox, actions::openArchives
        );

        int width = Math.min(maxWidthPx, theme.dp(220));
        int height = theme.dp(8 + 42 * labels.size());
        PopupWindow pop = new PopupWindow(scroll, width, height, true);
        for (int i = 0; i < labels.size(); i++) {
            final Runnable r = runs.get(i);
            TextView item = new TextView(ctx);
            item.setIncludeFontPadding(false);
            item.setTextColor(theme.fg);
            item.setTypeface(theme.uiTypeface);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
            item.setText(labels.get(i));
            item.setSingleLine(true);
            item.setEllipsize(TextUtils.TruncateAt.END);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(theme.dp(12), 0, theme.dp(12), 0);
            item.setBackground(WorkspaceFilesPane.ripple(theme, 6, 0));
            menu.addView(item, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(42)));
            item.setOnClickListener(v -> { pop.dismiss(); r.run(); });
        }
        ThemeDialogHelper.preparePopupWindow(pop, ctx, null);
        pop.showAsDropDown(anchor, 0, 0, Gravity.END);
        return pop;
    }
}
