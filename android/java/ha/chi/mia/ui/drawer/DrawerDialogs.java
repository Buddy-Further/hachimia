package ha.chi.mia.ui.drawer;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;

import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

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
            summary.pinned() > 0L ? NativeTheme.t("取消置顶") : NativeTheme.t("置顶对话"),
            NativeTheme.t("重命名"),
            summary.misc() ? NativeTheme.t("移出杂项") : NativeTheme.t("归入杂项"),
            NativeTheme.t("移入回收站")
        };
        showNoAnim(new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(summary.title())
            .setItems(items, (d, which) -> {
                if (which == 0) cb.onPinSession(summary, summary.pinned() == 0L);
                else if (which == 1) showRenameDialog(ctx, theme, summary, cb);
                else if (which == 2) cb.onSetMiscSession(summary, !summary.misc());
                else if (which == 3) cb.onTrashSession(summary);
            }), theme);
    }

    static void showRenameDialog(Context ctx, NativeTheme theme, SessionSummary summary, DrawerCallbacks cb) {
        EditText input = new EditText(ctx);
        input.setText(summary.title());
        input.setSelection(summary.title().length());
        input.setSingleLine(true);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        FrameLayout wrap = new FrameLayout(ctx);
        if (theme != null) {
            boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
            input.setTextColor(theme.fg);
            input.setTypeface(theme.bodyTypeface);
            input.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.tokens.bg3);
            bg.setCornerRadius(goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp));
            bg.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, theme.fg);
            input.setBackground(bg);
            wrap.setPadding(theme.dp(20), theme.dp(10), theme.dp(20), theme.dp(4));
        }
        wrap.addView(input);
        showNoAnim(new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(NativeTheme.t("重命名对话"))
            .setView(wrap)
            .setPositiveButton(NativeTheme.t("保存"), (d, w) -> {
                String name = input.getText().toString().trim();
                if (!name.isEmpty() && cb != null) cb.onRenameSession(summary, name);
            })
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmClearMisc(Context ctx, NativeTheme theme, List<String> ids, int keepDays, DrawerCallbacks cb) {
        if (ids == null || ids.isEmpty() || cb == null) return;
        showNoAnim(new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(NativeTheme.t("清空杂项"))
            .setMessage(NativeTheme.f("将杂项里的 {0} 个会话移入回收站？（保留 {1} 天内可恢复）", ids.size(), keepDays))
            .setPositiveButton(NativeTheme.t("移入回收站"), (d, w) -> cb.onClearMiscSessions(ids))
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmPurgeSingle(Context ctx, NativeTheme theme, String id, DrawerCallbacks cb) {
        if (cb == null) return;
        showNoAnim(new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(NativeTheme.t("彻底删除"))
            .setMessage(NativeTheme.t("彻底删除这个会话？删除后不可恢复。"))
            .setPositiveButton(NativeTheme.t("彻底删除"), (d, w) -> cb.onPurgeTrash(id))
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmEmptyTrash(Context ctx, NativeTheme theme, int count, DrawerCallbacks cb) {
        if (cb == null || count <= 0) return;
        showNoAnim(new AlertDialog.Builder(ctx, resolveThemeId(theme != null && theme.dark))
            .setTitle(NativeTheme.t("清空回收站"))
            .setMessage(NativeTheme.f("彻底删除回收站里的全部 {0} 个会话？不可恢复。", count))
            .setPositiveButton(NativeTheme.t("全部删除"), (d, w) -> cb.onEmptyTrash())
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    private static void showNoAnim(AlertDialog.Builder b, NativeTheme theme) {
        AlertDialog dlg = b.create();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setWindowAnimations(0);
            if (theme != null) {
                w.setBackgroundDrawable(new ColorDrawable(theme.tokens.bg2));
            }
        }
        dlg.show();
        if (theme != null) {
            styleBtn(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
            styleBtn(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
        }
    }

    private static void styleBtn(Button btn, NativeTheme theme, boolean primary) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(primary ? theme.accent : theme.fgSub);
        btn.setTypeface(primary ? theme.bodyBoldTypeface : theme.bodyTypeface);
        btn.setBackgroundColor(Color.TRANSPARENT);
    }
}
