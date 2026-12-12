package ha.chi.mia.ui.files;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.UiToast;

import java.util.function.Consumer;

/** 原生文件栏新建/重命名/删除确认对话框。 */
final class WorkspaceFileDialogs {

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
                    UiToast.show(ctx, theme, NativeTheme.t("名称无效"));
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
}
