package ha.chi.mia.ui.web;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.ui.net.TerminalGatewayClient.Session;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.function.Consumer;

/** Native header and session actions; only the terminal canvas/keyboard are rendered by xterm. */
final class TerminalPaneChrome extends LinearLayout {
    private final LinearLayout bar, tabRow, statusRow;
    private final HorizontalScrollView tabRail;
    private final FrameLayout body;
    private final TextView title, add, finish, hide, release, status, retry, attach;
    private final Consumer<String> onSelect;
    private NativeTheme theme;
    private List<Session> sessions = List.of();
    private String selected = "";
    private boolean ready;

    TerminalPaneChrome(Context ctx, Runnable onHide, Runnable onRelease, Runnable onRetry,
                       Runnable onAdd, Runnable onFinish, Consumer<String> onSelect, Runnable onAttach) {
        super(ctx);
        this.onSelect = onSelect;
        setOrientation(VERTICAL);
        bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setFocusableInTouchMode(true);
        addView(bar, fill());
        title = new TextView(ctx);
        title.setText(NativeTheme.t("终端"));
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        add = button("＋", NativeTheme.t("新建终端"), onAdd);
        finish = button(NativeTheme.t("结束"), NativeTheme.t("结束终端"), onFinish);
        hide = button(NativeTheme.t("收起"), NativeTheme.t("收起终端并继续运行"), onHide);
        release = button("×", NativeTheme.t("关闭终端界面并继续运行"), onRelease);
        release.setTooltipText(NativeTheme.t("关闭终端界面并继续运行"));
        bar.addView(add);
        bar.addView(finish);
        bar.addView(hide);
        bar.addView(release);
        add.setEnabled(false);
        finish.setEnabled(false);

        tabRail = new HorizontalScrollView(ctx);
        tabRail.setHorizontalScrollBarEnabled(false);
        tabRow = new LinearLayout(ctx);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRail.addView(tabRow);
        addView(tabRail, fill());
        tabRail.setVisibility(GONE);

        statusRow = new LinearLayout(ctx);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        status = new TextView(ctx);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusRow.addView(status, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        retry = button(NativeTheme.t("重试"), NativeTheme.t("重试"), onRetry);
        attach = button(NativeTheme.t("接入终端"), NativeTheme.t("接入终端"), onAttach);
        attach.setVisibility(GONE);
        statusRow.addView(attach);
        statusRow.addView(retry);
        addView(statusRow, fill());
        statusRow.setVisibility(GONE);
        body = new FrameLayout(ctx);
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    }

    FrameLayout body() { return body; }
    void requestBarFocus() { bar.requestFocus(); }

    void applyTheme(NativeTheme next) {
        theme = next;
        bar.setBackgroundColor(theme.surface);
        bar.setPadding(theme.dp(12), theme.dp(2), theme.dp(4), theme.dp(2));
        statusRow.setBackgroundColor(theme.tokens.bg2);
        statusRow.setPadding(theme.dp(12), theme.dp(2), theme.dp(4), theme.dp(2));
        status.setMinHeight(theme.dp(32));
        status.setGravity(Gravity.CENTER_VERTICAL);
        styleLabel(title, theme.fg, 15, true);
        styleLabel(status, theme.fgSub, 12, false);
        styleButton(add, theme.accent);
        styleButton(finish, theme.fgSub);
        styleButton(hide, theme.fg);
        styleButton(release, theme.fgSub);
        styleButton(retry, theme.accent);
        styleButton(attach, theme.accent);
        renderTabs();
    }

    void status(String text, boolean allowRetry) {
        status.setText(text.isEmpty() && attach.getVisibility() == VISIBLE ? NativeTheme.t("正在只读查看现有终端") : text);
        retry.setVisibility(allowRetry ? VISIBLE : GONE);
        statusRow.setVisibility(allowRetry || !text.isEmpty() || attach.getVisibility() == VISIBLE ? VISIBLE : GONE);
    }

    void streamStatus(String text) { if (retry.getVisibility() != VISIBLE) status(text, false); }
    void toast(String text) { Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show(); }

    void sessions(List<Session> next, String selectedId, boolean enabled, boolean canAttach) {
        attach.setVisibility(enabled && canAttach ? VISIBLE : GONE);
        if (sessions.equals(next) && selected.equals(selectedId) && ready == enabled) return;
        sessions = next;
        selected = selectedId;
        ready = enabled;
        add.setEnabled(ready);
        add.setAlpha(ready ? 1f : .45f);
        finish.setEnabled(ready && !selected.isEmpty());
        finish.setAlpha(finish.isEnabled() ? 1f : .45f);
        renderTabs();
    }

    private void renderTabs() {
        if (theme == null) return;
        tabRow.removeAllViews();
        tabRow.setPadding(theme.dp(8), theme.dp(2), theme.dp(8), theme.dp(2));
        tabRail.setBackgroundColor(theme.tokens.bg2);
        tabRail.setVisibility(sessions.isEmpty() ? GONE : VISIBLE);
        TextView active = null;
        for (Session session : sessions) {
            String label = session.title().trim().isEmpty() ? NativeTheme.t("终端") : session.title();
            if (!session.alive()) label += " · " + NativeTheme.t("终端进程已退出");
            TextView tab = button(label, label, () -> onSelect.accept(session.id()));
            boolean current = selected.equals(session.id());
            styleButton(tab, current ? theme.accent : theme.fgSub);
            tab.setMaxWidth(theme.dp(220));
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setSelected(current);
            tab.setEnabled(ready);
            if (current) {
                GradientDrawable background = new GradientDrawable();
                background.setColor(theme.tokens.accentSoft);
                background.setCornerRadius(theme.dpF(6));
                tab.setBackground(background);
                active = tab;
            }
            tabRow.addView(tab);
        }
        if (active != null) {
            View tab = active;
            tabRail.post(() -> {
                if (tab.getParent() != tabRow) return;
                int x = tabRail.getScrollX(), width = tabRail.getWidth();
                if (tab.getLeft() < x) tabRail.scrollTo(tab.getLeft(), 0);
                else if (tab.getRight() > x + width) tabRail.scrollTo(tab.getRight() - width, 0);
            });
        }
    }

    private TextView button(String text, String description, Runnable click) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setContentDescription(description);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine();
        view.setFocusable(true);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private void styleButton(TextView view, int color) {
        view.setMinimumWidth(theme.dp(44));
        view.setMinimumHeight(theme.dp(44));
        view.setPadding(theme.dp(10), 0, theme.dp(10), 0);
        styleLabel(view, color, 13, true);
        TypedValue value = new TypedValue();
        if (getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                && value.resourceId != 0) {
            view.setForeground(getContext().getDrawable(value.resourceId));
        }
    }

    private void styleLabel(TextView view, int color, float sp, boolean bold) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        view.setTextColor(color);
        view.setTypeface(bold ? theme.uiBoldTypeface : theme.uiTypeface);
    }

    private static LayoutParams fill() { return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT); }
}
