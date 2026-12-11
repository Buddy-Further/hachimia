package ha.chi.mia.ui.composer;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.function.Consumer;

/**
 * ComposerPopups 附件菜单委托与通用面板/弹窗样式工厂。
 */
final class ComposerAttachMenuHelper {
    private ComposerAttachMenuHelper() {}

    static void showAttachMenu(
        Context ctx, NativeTheme theme, View anchor, ComposerCallbacks cb,
        ComposerModels.SessionModelInfo curInfo, ComposerModels.QuotaBrief quota,
        Runnable onInsertAt, Consumer<String> onInsertCommand
    ) {
        ComposerPlusSheet.show(ctx, theme, anchor, cb, curInfo, quota, onInsertAt, onInsertCommand);
    }

    static Drawable popoverPanelBg(NativeTheme theme, int fill, float radiusDp) {
        SkinRules rules = theme.tokens.rules;
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(radiusDp)));
        d.setStroke(theme.borderPx(rules.cardStrokeDp(1f)), rules.strokeColor(theme.tokens.border, theme.tokens));
        return d;
    }

    static GradientDrawable sheetTopPanelBg(NativeTheme theme) {
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(18f));
        GradientDrawable d = new GradientDrawable();
        d.setColor(ComposerPopups.panelColor(theme));
        d.setCornerRadii(new float[] { r, r, r, r, 0f, 0f, 0f, 0f });
        return d;
    }

    static Drawable pressableRowBg(NativeTheme theme, int activeBg, boolean active, float radiusDp) {
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(radiusDp));
        if (active) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(activeBg); d.setCornerRadius(r);
            return d;
        }
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(theme.tokens.bg3); pressed.setCornerRadius(r);
        GradientDrawable idle = new GradientDrawable();
        idle.setColor(Color.TRANSPARENT); idle.setCornerRadius(r);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, pressed);
        sld.addState(new int[] { android.R.attr.state_focused }, pressed);
        sld.addState(new int[0], idle);
        return sld;
    }

    static Drawable surfaceWithShadow(NativeTheme theme, int fill, float radiusDp, boolean allowHairline, float shadowDp) {
        SkinRules rules = theme.tokens.rules;
        if (rules.useHardShadow()) {
            ComposerShadowDrawable d = new ComposerShadowDrawable();
            int strokePx = Math.max(1, theme.dp(rules.dialogStrokeDp(2f)));
            float shadowPx = theme.dpF(Math.max(0f, shadowDp));
            d.configure(fill, theme.fg, 0, false, strokePx, 0f,
                AccentAdjuster.gcHardColor(theme.tokens, theme.dark), shadowPx, shadowPx);
            return d;
        }
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(Math.max(0f, radiusDp))));
        if (allowHairline && (theme.tokens.hasHairline || theme.tokens.borderCardDp > 0f)) {
            float dpVal = theme.tokens.borderCardDp > 0f ? theme.tokens.borderCardDp : 1f;
            d.setStroke(theme.borderPx(dpVal), theme.tokens.borderSubtle);
        }
        return d;
    }

    static void showStyledAlert(AlertDialog dlg, NativeTheme theme) {
        Window w = dlg.getWindow();
        if (w != null && theme != null) {
            float r = theme.tokens.rules.cornerOrZeroDp(Math.max(12f, theme.tokens.cornerCardDp));
            w.setBackgroundDrawable(surfaceWithShadow(theme, theme.tokens.bg2, r, true, 5f));
        }
        ThemeDialogHelper.showZeroAnim(dlg, d -> {
            if (theme == null) return;
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
            styleAlertButton(dlg.getButton(AlertDialog.BUTTON_NEUTRAL), theme, false);
        });
    }

    private static void styleAlertButton(Button btn, NativeTheme theme, boolean accent) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(accent ? theme.accent : theme.fgSub);
        btn.setTypeface(theme.uiBoldTypeface);
    }

    static TextView makeUiText(Context ctx, NativeTheme theme, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        tv.setTextColor(color); tv.setTypeface(bold ? theme.uiBoldTypeface : theme.uiTypeface);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    static void applyAccentCursor(EditText edit, NativeTheme theme) {
        if (edit == null || theme == null) return;
        edit.setHighlightColor((theme.accent & 0x00FFFFFF) | 0x38000000);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setShape(GradientDrawable.RECTANGLE);
            cursor.setColor(theme.accent);
            cursor.setSize(Math.max(2, Math.round(2f * theme.density)), -1);
            edit.setTextCursorDrawable(cursor);
        }
    }

    static LinearLayout makeCappedPanel(Context ctx, int capH) {
        LinearLayout panel = new LinearLayout(ctx) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                int hm = MeasureSpec.getMode(hSpec), hs = MeasureSpec.getSize(hSpec);
                super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(hm == MeasureSpec.UNSPECIFIED ? capH : Math.min(hs, capH), MeasureSpec.AT_MOST));
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        return panel;
    }

    static ImageView makeCloseIconBtn(Context ctx, NativeTheme theme, Runnable onClose) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); iv.setContentDescription(NativeTheme.t("关闭"));
        iv.setClickable(true); iv.setFocusable(true); iv.setStateListAnimator(null);
        int pad = theme.dp(6); iv.setPadding(pad, pad, pad, pad);
        ThemeIcons.applyTo(iv, "ic_close", theme.fgSub); iv.setOnClickListener(v -> onClose.run());
        return iv;
    }

    static HorizontalScrollView makeSegRow(Context ctx, NativeTheme theme, LinearLayout[] troughOut) {
        SkinRules rules = theme.tokens.rules;
        LinearLayout trough = new LinearLayout(ctx);
        trough.setOrientation(LinearLayout.HORIZONTAL); trough.setGravity(Gravity.CENTER_VERTICAL);
        trough.setClipChildren(false); trough.setClipToPadding(false);
        int pad = theme.dp(2); trough.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.tokens.bg3);
        bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(10f)));
        if (rules.isHardEdge()) bg.setStroke(Math.max(1, theme.dp(rules.cardStrokeDp(1.5f))), theme.fg);
        trough.setBackground(bg);
        troughOut[0] = trough;
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setFillViewport(true);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        hs.addView(trough, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return hs;
    }
}
