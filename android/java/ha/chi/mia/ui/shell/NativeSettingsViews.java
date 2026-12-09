package ha.chi.mia.ui.shell;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;

final class NativeSettingsViews {
    private NativeSettingsViews() {}

    // This app's manifest doesn't opt in to RTL. Enable normal framework mirroring
    // locally, without mutating the app's ApplicationInfo or changing other screens.
    static Context rtlContext(Context context) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_SUPPORTS_RTL) != 0) return context;
        ApplicationInfo info = new ApplicationInfo(context.getApplicationInfo());
        info.flags |= ApplicationInfo.FLAG_SUPPORTS_RTL;
        return new ContextWrapper(context) {
            @Override public ApplicationInfo getApplicationInfo() { return info; }
        };
    }

    static LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    static TextView label(Context context, CharSequence text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return view;
    }

    static Button button(Context context, CharSequence text) {
        Button view = new Button(context);
        view.setText(text);
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinimumHeight(0);
        view.setPadding(0, 0, 0, 0);
        view.setBackgroundTintList(null);
        view.setStateListAnimator(null);
        return view;
    }

    static void text(TextView view, NativeTheme theme, float size, int ink, boolean bold) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(size));
        view.setTypeface(bold ? theme.uiBoldTypeface : theme.uiTypeface);
        view.setTextColor(ink);
        view.setIncludeFontPadding(false);
    }

    static void medium(TextView view, NativeTheme theme, float size, int ink) {
        text(view, theme, size, ink, false);
        if (Build.VERSION.SDK_INT >= 28) view.setTypeface(Typeface.create(theme.uiTypeface, 500, false));
    }

    static ImageButton iconButton(Context context, String description, Runnable click) {
        ImageButton view = new ImageButton(context);
        view.setContentDescription(description);
        view.setTooltipText(description);
        view.setOnClickListener(v -> click.run());
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setStateListAnimator(null);
        return view;
    }

    static void styleIcon(ImageButton button, NativeTheme theme, String icon, float size, int rotation) {
        int hit = theme.dp(44);
        button.getLayoutParams().width = hit;
        button.getLayoutParams().height = hit;
        int padding = (hit - theme.dp(size)) / 2;
        button.setPadding(padding, padding, padding, padding);
        button.setImageDrawable(rotation == 0 ? ThemeIcons.get(button.getContext(), icon, theme.fgSub)
            : chevron(button.getContext(), theme, rotation, size, theme.fgSub));
        action(button, theme, 9f, Color.TRANSPARENT, 0, 0);
    }

    static Drawable chevron(Context context, NativeTheme theme, int degrees, float size, int tint) {
        Drawable down = ThemeIcons.get(context, "ic_chev_down", tint);
        if (down == null) return null;
        int dimension = theme.dp(size);
        if (degrees != 0) {
            var rotated = new android.graphics.drawable.RotateDrawable();
            rotated.setDrawable(down);
            rotated.setFromDegrees(degrees);
            rotated.setToDegrees(degrees);
            down = rotated;
        }
        down.setBounds(0, 0, dimension, dimension);
        return down;
    }

    static void control(TextView view, NativeTheme theme, boolean primary) {
        text(view, theme, 14f, primary ? theme.tokens.onAccent : theme.fg, false);
        view.setMinHeight(theme.dp(42));
        view.setPaddingRelative(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        var rules = theme.tokens.rules;
        int fill = primary ? theme.tokens.accentBtn : fieldColor(theme);
        int edge = rules.strokeColor(primary ? fill : theme.border, theme.tokens);
        float radius = rules.isSoftTonal() ? 999f : 10f;
        action(view, theme, radius, fill, edge, theme.borderPx(rules.dialogStrokeDp(1f)));
    }

    static GradientDrawable shape(NativeTheme theme, float radius, int fill, int stroke, int strokePx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(radius)));
        bg.setColor(fill);
        if (strokePx > 0) bg.setStroke(strokePx, stroke);
        return bg;
    }

    static void divider(View view, NativeTheme theme) {
        view.setBackgroundColor(theme.border);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static void action(View view, NativeTheme theme, float radius, int fill, int stroke, int strokePx) {
        int focus = AccentAdjuster.readableColor(theme.accent, panelColor(theme), 4.5);
        view.setDefaultFocusHighlightEnabled(false);
        view.setBackground(interactive(theme, radius, fill, stroke, strokePx, focus, 0));
    }

    static Drawable interactive(NativeTheme theme, float radius, int fill, int stroke, int strokePx,
                                int focus, int inset) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] { android.R.attr.state_focused }, new InsetDrawable(
            shape(theme, radius, fill, focus, theme.borderPx(2f)), inset));
        states.addState(new int[0], new InsetDrawable(shape(theme, radius, fill, stroke, strokePx), inset));
        return new RippleDrawable(ColorStateList.valueOf(ThemeTokens.withAlpha(theme.fg, 0x25)), states,
            new InsetDrawable(shape(theme, radius, Color.WHITE, 0, 0), inset));
    }

    static void segment(TextView view, NativeTheme theme, boolean selected) {
        int fill = selected ? fieldColor(theme) : Color.TRANSPARENT;
        if (selected) medium(view, theme, 13f, theme.fg);
        else text(view, theme, 13f, theme.fgSub, false);
        view.setMinHeight(theme.dp(34));
        view.setPaddingRelative(theme.dp(10), theme.dp(3), theme.dp(10), theme.dp(3));
        view.setSelected(selected);
        var rules = theme.tokens.rules;
        int edge = rules.isHardEdge() && selected ? theme.fg : 0;
        action(view, theme, 8f, fill, edge, edge == 0 ? 0 : theme.borderPx(1f));
    }

    static int panelColor(NativeTheme theme) { return theme.bg; }

    static int fieldColor(NativeTheme theme) {
        return theme.tokens.rules.panelBgColor(theme.tokens, theme.dark);
    }
}
