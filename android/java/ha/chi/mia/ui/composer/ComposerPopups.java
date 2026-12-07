package ha.chi.mia.ui.composer;

import android.app.AlertDialog;
import android.content.Context;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;

/**
 * 输入区原生弹窗入口门面（0 WebView）：
 * - ＋ 附件菜单（委托 ComposerSheetDialog）
 * - 权限模式切换弹窗（切到「全部放行」前强制二次确认）
 * - #model-pick 模型与思考强度选择面板（委托 ComposerSheetDialog）
 */
final class ComposerPopups {
    private static final String[] PERM_MODES = {
        "default", "acceptEdits", "plan", "auto", "bypassPermissions"
    };

    private ComposerPopups() {}

    static void showAttachMenu(Context ctx, NativeTheme theme, ComposerCallbacks cb) {
        ComposerSheetDialog.showAttachMenu(ctx, theme, cb);
    }

    static void showPermModeDialog(Context ctx, NativeTheme theme, String currentMode, ComposerCallbacks cb) {
        int dlgTheme = NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark);
        String[] labels = new String[PERM_MODES.length];
        for (int i = 0; i < PERM_MODES.length; i++) {
            String m = PERM_MODES[i];
            String mark = m.equals(currentMode) ? "✓ " : "   ";
            labels[i] = mark + LiveStatusModels.permissionModeLabel(m) + " — " + modeDesc(m);
        }
        new AlertDialog.Builder(ctx, dlgTheme)
            .setTitle("权限确认模式")
            .setItems(labels, (d, which) -> {
                if (cb == null || which < 0 || which >= PERM_MODES.length) return;
                String chosen = PERM_MODES[which];
                if ("bypassPermissions".equals(chosen) && !"bypassPermissions".equals(currentMode)) {
                    new AlertDialog.Builder(ctx, dlgTheme)
                        .setTitle("切到「全部放行」？")
                        .setMessage("开启后 AI 将不再逐项询问，可直接修改/删除文件、执行命令与联网。仅在信任当前任务时使用。")
                        .setPositiveButton("确认开启", (dd, ww) -> cb.onChangePermMode(chosen))
                        .setNegativeButton("取消", null)
                        .show();
                } else {
                    cb.onChangePermMode(chosen);
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    static void showModelPicker(
        Context ctx,
        NativeTheme theme,
        ComposerModels.SessionModelInfo curInfo,
        ComposerModels.QuotaBrief quota,
        ComposerCallbacks cb
    ) {
        ComposerSheetDialog.showModelPicker(ctx, theme, curInfo, quota, cb);
    }

    private static String modeDesc(String m) {
        return switch (m) {
            case "acceptEdits" -> "改文件不问，跑命令仍询问";
            case "plan" -> "只读分析与出计划，批准后执行";
            case "auto" -> "由 AI 自动判断风险操作";
            case "bypassPermissions" -> "不经询问直接执行（慎用）";
            default -> "改文件、跑命令、联网前先问你";
        };
    }
}
