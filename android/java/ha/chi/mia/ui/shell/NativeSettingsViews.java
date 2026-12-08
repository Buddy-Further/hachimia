package ha.chi.mia.ui.shell;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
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

    static GradientDrawable shape(NativeTheme theme, float radius, int fill, int stroke, int strokePx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(radius)));
        bg.setColor(fill);
        if (strokePx > 0) bg.setStroke(strokePx, stroke);
        return bg;
    }

    static void divider(View view, NativeTheme theme) {
        view.setBackgroundColor(ThemeTokens.withAlpha(theme.fg, theme.dark ? 0x26 : 0x1a));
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

    static int panelColor(NativeTheme theme) {
        return theme.tokens.rules.panelBgColor(theme.tokens, theme.dark);
    }
}
