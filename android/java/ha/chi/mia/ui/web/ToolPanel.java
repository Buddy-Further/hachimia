package ha.chi.mia.ui.web;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;

/** Native window chrome. A closed non-terminal panel always discards its content view. */
public abstract class ToolPanel extends LinearLayout {
    /** Run after the host's legacy guard, and only in the isolated dev package. */
    public static void initializeDevProcess() { ToolWebPane.initializeDevProcess(); }

    // Match the web toolbar's compact actions and 20dp icon without shrinking the 44dp close hit area.
    private static final int HEADER_DP = 44;
    private static final int ACTION_DP = 38;
    private static final int ICON_DP = 20;
    protected final FrameLayout body;
    protected final LinearLayout header;
    protected NativeTheme theme;
    private final TextView title, status;
    private final ImageButton close;
    private final View headerLine;

    ToolPanel(Context context, NativeTheme theme, String caption, Runnable onClose) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setClickable(true);
        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBaselineAligned(false);
        header.setPaddingRelative(theme.dp(10), 0, theme.dp(2), 0);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        title = label(caption);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setFocusableInTouchMode(true);
        title.setIncludeFontPadding(false);
        title.setLetterSpacing(.2f / 15f);
        header.addView(title, new LayoutParams(0, theme.dp(HEADER_DP), 1f));
        close = new ImageButton(context);
        int iconPadding = theme.dp((HEADER_DP - ICON_DP) / 2f);
        close.setPadding(iconPadding, iconPadding, iconPadding, iconPadding);
        close.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        clickTarget(close, NativeTheme.t("关闭"), onClose);
        header.addView(close, new LayoutParams(theme.dp(HEADER_DP), theme.dp(HEADER_DP)));
        headerLine = new View(context);
        addView(headerLine, new LayoutParams(LayoutParams.MATCH_PARENT, theme.borderPx(1)));
        status = label("");
        status.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status);
        status.setVisibility(GONE);
        body = new FrameLayout(context);
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        colorChrome();
    }

    protected void title(String text) { title.setText(text); }
    protected void status(String text) {
        status.setText(text);
        status.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    }

    protected TextView action(String text, String desc, Runnable click) {
        TextView view = button(text, desc, click);
        header.addView(view, header.getChildCount() - 1);
        return view;
    }

    protected TextView label(String text) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setTextSize(theme.uiSp(14));
        view.setTypeface(theme.uiTypeface);
        view.setTextColor(theme.fg);
        return view;
    }

    private TextView button(String text, String desc, Runnable click) {
        TextView view = label(text);
        view.setGravity(Gravity.CENTER);
        view.setMinimumWidth(theme.dp(ACTION_DP));
        view.setMinimumHeight(theme.dp(HEADER_DP));
        view.setPadding(theme.dp(6), 0, theme.dp(6), 0);
        clickTarget(view, desc, click);
        styleAction(view);
        view.setBackground(actionBackground());
        return view;
    }

    private static void clickTarget(View view, String desc, Runnable click) {
        view.setContentDescription(desc);
        view.setTooltipText(desc);
        view.setFocusable(true);
        view.setOnClickListener(v -> click.run());
    }

    private void styleAction(TextView view) {
        view.setTextSize(theme.uiSp(13.5f));
        view.setTypeface(theme.uiTypeface);
        view.setTextColor(new ColorStateList(
            new int[][] { { -android.R.attr.state_enabled }, { android.R.attr.state_selected }, {} },
            new int[] { theme.tokens.fg3Decor, theme.accent, theme.fgSub }));
    }

    private RippleDrawable actionBackground() {
        var mask = new GradientDrawable();
        var tokens = theme.tokens;
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(theme.dpF(tokens.rules.isSoftTonal() ? HEADER_DP / 2f : tokens.rules.cornerOrZeroDp(10)));
        var feedback = new ColorStateList(
            new int[][] { { android.R.attr.state_pressed }, { android.R.attr.state_focused }, { android.R.attr.state_hovered }, {} },
            new int[] { ThemeTokens.withAlpha(theme.fg, 26), ThemeTokens.withAlpha(theme.accent, 58),
                        ThemeTokens.withAlpha(theme.fg, 18), Color.TRANSPARENT });
        return new RippleDrawable(feedback, null, mask);
    }

    public void applyTheme(NativeTheme next) { theme = next; colorChrome(); }
    private void colorChrome() {
        setBackgroundColor(theme.bg);
        header.setBackgroundColor(theme.bg);
        headerLine.setBackgroundColor(theme.divider);
        title.setTextColor(theme.fg);
        title.setTypeface(theme.uiBoldTypeface);
        title.setTextSize(theme.uiSp(15));
        for (int i = 1; i < header.getChildCount() - 1; i++) {
            if (header.getChildAt(i) instanceof TextView text) {
                styleAction(text);
                text.setBackground(actionBackground());
            }
        }
        close.setContentDescription(NativeTheme.t("关闭"));
        close.setTooltipText(close.getContentDescription());
        ThemeIcons.applyTo(close, "ic_close", theme.fgSub);
        // Clear the platform ImageButton's default background in favor of the pane's own feedback.
        close.setBackground(actionBackground());
        status.setTextColor(theme.fgSub);
        status.setTypeface(theme.uiTypeface);
        status.setTextSize(theme.uiSp(12.5f));
    }

    public void focusHeader() { if (!hasFocus()) title.requestFocus(); }
    public boolean back() { return false; }
    public abstract void destroy();
}
