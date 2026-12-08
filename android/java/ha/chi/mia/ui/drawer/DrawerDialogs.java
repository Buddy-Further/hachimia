package ha.chi.mia.ui.drawer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;

import java.util.List;

/** 左栏抽屉操作确认与重命名弹窗（R3 零动画：统一经 ThemeDialogHelper 构建与展示）。 */
public final class DrawerDialogs {
    private DrawerDialogs() {}

    public static int resolveThemeId(boolean dark) {
        return NativeTheme.resolveAlertDialogTheme(dark);
    }

    static void showSessionMenu(Context ctx, NativeTheme theme, SessionSummary summary, DrawerCallbacks cb) {
        showSessionMenu(ctx, theme, null, summary, cb);
    }

    static void showSessionMenu(
        Context ctx, NativeTheme theme, View anchor, SessionSummary summary, DrawerCallbacks cb
    ) {
        if (ctx == null || theme == null || cb == null || summary == null) return;
        SkinRules rules = theme.tokens.rules;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        int popW = Math.max(theme.dp(220), Math.min(theme.dp(236), screenW - theme.dp(16)));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(theme.dp(6), theme.dp(6), theme.dp(6), theme.dp(6));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(rules.panelBgColor(theme.tokens, theme.dark));
        cardBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(12f)));
        cardBg.setStroke(theme.borderPx(rules.dialogStrokeDp(1f)),
            rules.strokeColor(theme.tokens.border, theme.tokens));
        card.setBackground(cardBg);

        float elevPx = rules.useHardShadow() ? 0f : theme.dpF(6f);
        ThemeDialogHelper.applyLightShadow(card, elevPx, rules.cardShadowColor(theme.dark));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        PopupWindow pop = new PopupWindow(card, popW, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        list.addView(makeMenuRow(ctx, theme, "ic_pin",
            summary.pinned() > 0L ? NativeTheme.t("取消置顶") : NativeTheme.t("置顶"),
            false, () -> { pop.dismiss(); cb.onPinSession(summary, summary.pinned() == 0L); }));
        list.addView(makeMenuRow(ctx, theme, "ic_folder", NativeTheme.t("移到项目…"),
            false, () -> { pop.dismiss(); cb.onMoveSessionToProject(summary); }));
        list.addView(makeMenuRow(ctx, theme, "ic_tool_edit", NativeTheme.t("重命名"),
            false, () -> { pop.dismiss(); showRenameDialog(ctx, theme, summary, cb); }));
        list.addView(makeMenuRow(ctx, theme, "ic_tool_list",
            summary.misc() ? NativeTheme.t("移出杂项") : NativeTheme.t("归入杂项"),
            false, () -> { pop.dismiss(); cb.onSetMiscSession(summary, !summary.misc()); }));
        list.addView(makeMenuRow(ctx, theme, "ic_share", NativeTheme.t("导出"),
            false, () -> { pop.dismiss(); cb.onExportSession(summary); }));

        View div = new View(ctx);
        div.setBackgroundColor(theme.tokens.border);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, theme.borderPx(1f));
        dlp.setMargins(theme.dp(4), theme.dp(5), theme.dp(4), theme.dp(5));
        list.addView(div, dlp);

        list.addView(makeMenuRow(ctx, theme, "ic_trash", NativeTheme.t("删除（进回收站）"),
            true, () -> { pop.dismiss(); cb.onTrashSession(summary); }));

        ThemeDialogHelper.preparePopupWindow(pop, ctx, cardBg, elevPx);
        int maxH = Math.max(theme.dp(120), screenH - theme.dp(24));
        card.measure(
            View.MeasureSpec.makeMeasureSpec(popW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST)
        );
        int popH = Math.min(maxH, Math.max(1, card.getMeasuredHeight()));

        if (anchor != null && anchor.isAttachedToWindow()) {
            int[] loc = new int[2];
            anchor.getLocationInWindow(loc);
            int x = Math.max(theme.dp(8), Math.min(loc[0] + theme.dp(24), screenW - popW - theme.dp(8)));
            int y = loc[1] + anchor.getHeight() + theme.dp(2);
            if (y + popH > screenH - theme.dp(8)) {
                y = Math.max(theme.dp(8), loc[1] - popH - theme.dp(2));
            }
            pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
            UiMotion.popIn(card, 0.15f, y < loc[1] ? 1f : 0f);
        } else if (ctx instanceof Activity act && act.getWindow() != null) {
            pop.showAtLocation(act.getWindow().getDecorView(), Gravity.CENTER, 0, 0);
            UiMotion.popIn(card, 0.5f, 0.5f);
        }
    }

    private static View makeMenuRow(
        Context ctx, NativeTheme theme, String iconName, String label, boolean danger, Runnable onClick
    ) {
        SkinRules rules = theme.tokens.rules;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setStateListAnimator(null);
        row.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));

        float r = theme.dpF(rules.cornerOrZeroDp(9f));
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(theme.tokens.bg2);
        pressed.setCornerRadius(r);
        GradientDrawable idle = new GradientDrawable();
        idle.setColor(Color.TRANSPARENT);
        idle.setCornerRadius(r);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, pressed);
        sld.addState(new int[] { android.R.attr.state_focused }, pressed);
        sld.addState(new int[0], idle);
        row.setBackground(sld);
        row.setOnClickListener(v -> onClick.run());

        int fgCol = danger ? theme.errColor : theme.fg;
        int iconCol = danger ? theme.errColor : theme.fgSub;
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ThemeIcons.applyTo(iv, iconName, iconCol);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(17), theme.dp(17));
        ilp.rightMargin = theme.dp(10);
        row.addView(iv, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14f));
        tv.setTextColor(fgCol);
        tv.setTypeface(theme.uiTypeface);
        tv.setIncludeFontPadding(false);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    static void showRenameDialog(Context ctx, NativeTheme theme, SessionSummary summary, DrawerCallbacks cb) {
        EditText input = new EditText(ctx);
        input.setText(summary.title());
        input.setSelection(summary.title().length());
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme != null ? theme.uiSp(14.5f) : 14.5f);
        FrameLayout wrap = new FrameLayout(ctx);
        if (theme != null) {
            SkinRules rules = theme.tokens.rules;
            input.setTextColor(theme.fg);
            input.setTypeface(theme.uiTypeface);
            input.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
            input.setHighlightColor((theme.accent & 0x00FFFFFF) | 0x38000000);
            if (Build.VERSION.SDK_INT >= 29) {
                GradientDrawable cursor = new GradientDrawable();
                cursor.setShape(GradientDrawable.RECTANGLE);
                cursor.setColor(theme.accent);
                cursor.setSize(Math.max(2, Math.round(2f * theme.density)), -1);
                input.setTextCursorDrawable(cursor);
            }
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(rules.panelBgColor(theme.tokens, theme.dark));
            bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(8f)));
            bg.setStroke(theme.borderPx(rules.cardStrokeDp(1f)),
                rules.strokeColor(theme.tokens.border, theme.tokens));
            input.setBackground(bg);
            wrap.setPadding(theme.dp(20), theme.dp(10), theme.dp(20), theme.dp(4));
        }
        wrap.addView(input);
        showNoAnim(ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("新的会话名称"))
            .setView(wrap)
            .setPositiveButton(NativeTheme.t("保存"), (d, w) -> {
                String name = input.getText().toString().trim();
                if (!name.isEmpty() && cb != null) cb.onRenameSession(summary, name);
            })
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmClearMisc(Context ctx, NativeTheme theme, List<String> ids, int keepDays, DrawerCallbacks cb) {
        if (ids == null || ids.isEmpty() || cb == null) return;
        showNoAnim(ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("清空杂项"))
            .setMessage(NativeTheme.f("将杂项里的 {0} 个会话移入回收站？（保留 {1} 天内可恢复）", ids.size(), keepDays))
            .setPositiveButton(NativeTheme.t("移入回收站"), (d, w) -> cb.onClearMiscSessions(ids))
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmPurgeSingle(Context ctx, NativeTheme theme, String id, DrawerCallbacks cb) {
        if (cb == null) return;
        showNoAnim(ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("彻底删除"))
            .setMessage(NativeTheme.t("彻底删除这个会话？删除后不可恢复。"))
            .setPositiveButton(NativeTheme.t("彻底删除"), (d, w) -> cb.onPurgeTrash(id))
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    static void confirmEmptyTrash(Context ctx, NativeTheme theme, int count, DrawerCallbacks cb) {
        if (cb == null || count <= 0) return;
        showNoAnim(ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("清空回收站"))
            .setMessage(NativeTheme.f("彻底删除回收站里的全部 {0} 个会话？不可恢复。", count))
            .setPositiveButton(NativeTheme.t("全部删除"), (d, w) -> cb.onEmptyTrash())
            .setNegativeButton(NativeTheme.t("取消"), null), theme);
    }

    private static void showNoAnim(AlertDialog.Builder b, NativeTheme theme) {
        AlertDialog dlg = b.create();
        Window w = dlg.getWindow();
        if (w != null && theme != null) {
            SkinRules rules = theme.tokens.rules;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.tokens.bg2);
            bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(theme.tokens.cornerCardDp)));
            if (theme.tokens.borderCardDp > 0f) {
                float swDp = rules.dialogStrokeDp(theme.tokens.borderCardDp);
                bg.setStroke(theme.borderPx(swDp), rules.strokeColor(theme.tokens.borderSubtle, theme.tokens));
            }
            w.setBackgroundDrawable(bg);
        }
        ThemeDialogHelper.showZeroAnim(dlg, d -> {
            if (theme != null) {
                styleBtn(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
                styleBtn(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
            }
        });
    }

    private static void styleBtn(Button btn, NativeTheme theme, boolean primary) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(primary ? theme.accent : theme.fgSub);
        btn.setTypeface(primary ? theme.uiBoldTypeface : theme.uiTypeface);
        btn.setIncludeFontPadding(false);
        btn.setBackgroundColor(Color.TRANSPARENT);
    }
}
