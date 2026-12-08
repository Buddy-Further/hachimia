package ha.chi.mia.ui.web;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

/** Native window chrome. A closed non-terminal panel always discards its content view. */
public abstract class ToolPanel extends LinearLayout {
    /** Run after the host's legacy guard, and only in the isolated dev package. */
    public static void initializeDevProcess() { ToolWebPane.initializeDevProcess(); }

    protected final FrameLayout body;
    protected final LinearLayout header;
    protected NativeTheme theme;
    private final TextView title, status, close;

    ToolPanel(Context context, NativeTheme theme, String caption, Runnable onClose) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setClickable(true);
        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(theme.dp(10), 0, theme.dp(2), 0);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        title = label(caption);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setFocusableInTouchMode(true);
        header.addView(title, new LayoutParams(0, theme.dp(44), 1f));
        close = button("×", NativeTheme.t("关闭"), onClose);
        header.addView(close);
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
        view.setMinimumWidth(theme.dp(44));
        view.setMinimumHeight(theme.dp(44));
        view.setPadding(theme.dp(8), 0, theme.dp(8), 0);
        view.setContentDescription(desc);
        view.setTooltipText(desc);
        view.setFocusable(true);
        view.setBackgroundResource(android.R.drawable.list_selector_background);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    public void applyTheme(NativeTheme next) { theme = next; colorChrome(); }
    private void colorChrome() {
        setBackgroundColor(theme.bg);
        header.setBackgroundColor(theme.tokens.bg2);
        for (int i = 0; i < header.getChildCount(); i++) {
            if (header.getChildAt(i) instanceof TextView text) text.setTextColor(theme.fg);
        }
        status.setTextColor(theme.fgSub);
    }

    public void focusHeader() { if (!hasFocus()) title.requestFocus(); }
    public boolean back() { return false; }
    public abstract void destroy();
}
