package ha.chi.mia.ui.composer;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

/**
 * 输入区原生弹窗入口门面（0 WebView，零动画）：
 * - ＋ 附件菜单（3 参兼容 + 6 参工作区面板，委托 ComposerSheetDialog）
 * - 权限模式切换弹窗（切到「全部放行」前强制二次确认）
 * - #model-pick 模型与思考强度选择面板（委托 ComposerSheetDialog）
 */
public final class ComposerPopups {
    private static final String[] PERM_MODES = {
        "default", "acceptEdits", "plan", "auto", "bypassPermissions"
    };

    private ComposerPopups() {}

    public static void showAttachMenu(Context ctx, NativeTheme theme, ComposerCallbacks cb) {
        showAttachMenu(ctx, theme, cb, null, null, null);
    }

    public static void showAttachMenu(
        Context ctx,
        NativeTheme theme,
        ComposerCallbacks cb,
        ComposerModels.SessionModelInfo curInfo,
        ComposerModels.QuotaBrief quota,
        Runnable onInsertAt
    ) {
        ComposerSheetDialog.showAttachSheet(ctx, theme, cb, curInfo, quota, onInsertAt);
    }

    static void showPermModeDialog(Context ctx, NativeTheme theme, String currentMode, ComposerCallbacks cb) {
        if (ctx == null || theme == null) return;
        int dlgTheme = NativeTheme.resolveAlertDialogTheme(theme.dark);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(theme.dp(16), theme.dp(6), theme.dp(16), theme.dp(8));
        scroll.addView(list, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(ctx, dlgTheme)
            .setCustomTitle(makeDialogTitle(ctx, theme, NativeTheme.t("权限确认模式")))
            .setView(scroll)
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();

        for (int i = 0; i < PERM_MODES.length; i++) {
            String m = PERM_MODES[i];
            boolean active = m.equals(currentMode);
            boolean danger = "bypassPermissions".equals(m);
            int titleCol = danger && !active ? theme.errColor : 0;
            View row = makeOptionRow(ctx, theme,
                NativeTheme.t(LiveStatusModels.permissionModeLabel(m)),
                NativeTheme.t(modeDesc(m)),
                active, titleCol, () -> {
                    dialog.dismiss();
                    if (cb == null) return;
                    if (danger && !"bypassPermissions".equals(currentMode)) {
                        AlertDialog confirm = new AlertDialog.Builder(ctx, dlgTheme)
                            .setCustomTitle(makeDialogTitle(ctx, theme, NativeTheme.t("切到「全部放行」？")))
                            .setMessage(NativeTheme.t("开启后 AI 将不再逐项询问，可直接修改/删除文件、执行命令与联网。仅在信任当前任务时使用。"))
                            .setPositiveButton(NativeTheme.t("确认开启"), (dd, ww) -> cb.onChangePermMode(m))
                            .setNegativeButton(NativeTheme.t("取消"), null)
                            .create();
                        showStyledAlert(confirm, theme);
                    } else {
                        cb.onChangePermMode(m);
                    }
                });
            list.addView(row);
        }

        showStyledAlert(dialog, theme);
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

    static boolean isGoucheng(NativeTheme theme) {
        return theme != null && ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
    }

    static GradientDrawable surfaceDrawable(NativeTheme theme, int fill, float radiusDp, boolean allowHairline) {
        boolean goucheng = isGoucheng(theme);
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(goucheng ? 0f : theme.dpF(Math.max(0f, radiusDp)));
        if (goucheng) {
            d.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
        } else if (allowHairline && theme.tokens.hasHairline && theme.tokens.borderCardDp > 0f) {
            d.setStroke(Math.max(1, Math.round(theme.dpF(theme.tokens.borderCardDp))), theme.tokens.borderSubtle);
        }
        return d;
    }

    static void showStyledAlert(AlertDialog dlg, NativeTheme theme) {
        Window w = dlg.getWindow();
        if (w != null) {
            w.setWindowAnimations(0);
            if (theme != null) {
                float r = isGoucheng(theme) ? 0f : Math.max(12f, theme.tokens.cornerCardDp);
                w.setBackgroundDrawable(surfaceDrawable(theme, theme.tokens.bg2, r, true));
            }
        }
        dlg.show();
        if (theme != null) {
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_NEUTRAL), theme, false);
        }
    }

    private static void styleAlertButton(Button btn, NativeTheme theme, boolean accent) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(accent ? theme.accent : theme.fgSub);
        btn.setTypeface(theme.bodyBoldTypeface);
    }

    static TextView makeDialogTitle(Context ctx, NativeTheme theme, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        tv.setTextColor(theme.fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(theme.dp(18), theme.dp(16), theme.dp(18), theme.dp(6));
        return tv;
    }

    static TextView makePill(Context ctx, NativeTheme theme, String text, boolean active, int customFg) {
        boolean goucheng = isGoucheng(theme);
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        int fg = customFg != 0 ? customFg : (active ? theme.tokens.onAccent : theme.fg);
        tv.setTextColor(fg);
        tv.setTypeface(active ? theme.bodyBoldTypeface : theme.bodyTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setStateListAnimator(null);
        float radius = goucheng ? 0f : theme.dpF(Math.max(8f, theme.tokens.cornerChipDp));
        GradientDrawable d = new GradientDrawable();
        d.setColor(active ? theme.tokens.accentBtn : theme.tokens.bg3);
        d.setCornerRadius(radius);
        if (goucheng) d.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
        tv.setBackground(d);
        return tv;
    }

    static View makeOptionRow(
        Context ctx,
        NativeTheme theme,
        String title,
        String meta,
        boolean active,
        int titleColorOverride,
        Runnable onClick
    ) {
        boolean goucheng = isGoucheng(theme);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setStateListAnimator(null);
        row.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));

        float r = goucheng ? 0f : Math.min(12f, Math.max(8f, theme.tokens.cornerChipDp));
        int fill = active ? theme.tokens.navActiveBg : theme.tokens.bg3;
        row.setBackground(surfaceDrawable(theme, fill, r, !active));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = theme.dp(6);
        row.setLayoutParams(lp);
        row.setOnClickListener(v -> onClick.run());

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int titleCol = active
            ? theme.tokens.navActiveFg
            : (titleColorOverride != 0 ? titleColorOverride : theme.fg);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTextColor(titleCol);
        tv.setTypeface(active ? theme.bodyBoldTypeface : theme.bodyTypeface);
        textCol.addView(tv);

        if (meta != null && !meta.isEmpty()) {
            TextView mv = new TextView(ctx);
            mv.setText(meta);
            mv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            mv.setTextColor(active ? theme.tokens.navActiveFg : theme.fgSub);
            mv.setTypeface(theme.bodyTypeface);
            mv.setPadding(0, theme.dp(2), 0, 0);
            textCol.addView(mv);
        }

        if (active) {
            ImageView check = new ImageView(ctx);
            check.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            ThemeIcons.applyTo(check, "ic_check", theme.tokens.navActiveFg);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(theme.dp(18), theme.dp(18));
            clp.leftMargin = theme.dp(8);
            row.addView(check, clp);
        }
        return row;
    }

    static LinearLayout makeAttachTile(
        Context ctx,
        NativeTheme theme,
        String iconName,
        String label,
        Runnable onClick
    ) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setStateListAnimator(null);
        tile.setPadding(theme.dp(8), theme.dp(14), theme.dp(8), theme.dp(14));
        float r = Math.max(12f, theme.tokens.cornerChipDp);
        tile.setBackground(surfaceDrawable(theme, theme.tokens.bg3, r, false));
        tile.setOnClickListener(v -> onClick.run());

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ThemeIcons.applyTo(iv, iconName, theme.fg);
        tile.addView(iv, new LinearLayout.LayoutParams(theme.dp(24), theme.dp(24)));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(theme.fg);
        tv.setTypeface(theme.bodyTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setPadding(0, theme.dp(8), 0, 0);
        tile.addView(tv);
        return tile;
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
