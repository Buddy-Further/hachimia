package ha.chi.mia.ui.drawer;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.EditText;

import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;

/** 左栏抽屉操作确认与重命名弹窗（从 SessionDrawerView 拆分）。 */
public final class DrawerDialogs {
    private DrawerDialogs() {}

    public static int resolveThemeId(boolean dark) {
        return NativeTheme.resolveAlertDialogTheme(dark);
    }

    static void showSessionMenu(Context ctx, NativeTheme theme, SessionSummary summary, DrawerCallbacks cb) {
        if (cb == null || summary == null) return;
        String[] items = {
            summary.pinned() > 0L ? "取消置顶" : "置顶对话",
            "重命名",
            summary.misc() ? "移出杂项" : "归入杂项",
            "移入回收站"
        };
        new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(summary.title())
            .setItems(items, (d, which) -> {
                if (which == 0) cb.onPinSession(summary, summary.pinned() == 0L);
                else if (which == 1) showRenameDialog(ctx, theme, summary, cb);
                else if (which == 2) cb.onSetMiscSession(summary, !summary.misc());
                else if (which == 3) cb.onTrashSession(summary);
            })
            .show();
    }

    static void showRenameDialog(Context ctx, NativeTheme theme, SessionSummary summary, DrawerCallbacks cb) {
        EditText input = new EditText(ctx);
        input.setText(summary.title());
        input.setSelection(summary.title().length());
        input.setSingleLine(true);
        if (theme != null) input.setTypeface(theme.bodyTypeface);
        new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle("重命名对话")
            .setView(input)
            .setPositiveButton("保存", (d, w) -> {
                String name = input.getText().toString().trim();
                if (!name.isEmpty() && cb != null) cb.onRenameSession(summary, name);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    static void confirmClearMisc(Context ctx, NativeTheme theme, List<String> ids, int keepDays, DrawerCallbacks cb) {
        if (ids == null || ids.isEmpty() || cb == null) return;
        new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle("清空杂项")
            .setMessage("将杂项里的 " + ids.size() + " 个会话移入回收站？（保留 " + keepDays + " 天内可恢复）")
            .setPositiveButton("移入回收站", (d, w) -> cb.onClearMiscSessions(ids))
            .setNegativeButton("取消", null)
            .show();
    }

    static void confirmPurgeSingle(Context ctx, NativeTheme theme, String id, DrawerCallbacks cb) {
        if (cb == null) return;
        new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle("彻底删除")
            .setMessage("彻底删除这个会话？删除后不可恢复。")
            .setPositiveButton("彻底删除", (d, w) -> cb.onPurgeTrash(id))
            .setNegativeButton("取消", null)
            .show();
    }

    static void confirmEmptyTrash(Context ctx, NativeTheme theme, int count, DrawerCallbacks cb) {
        if (cb == null || count <= 0) return;
        new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle("清空回收站")
            .setMessage("彻底删除回收站里的全部 " + count + " 个会话？不可恢复。")
            .setPositiveButton("全部删除", (d, w) -> cb.onEmptyTrash())
            .setNegativeButton("取消", null)
            .show();
    }
}
