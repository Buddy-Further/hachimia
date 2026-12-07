package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

import java.util.function.Consumer;

/**
 * 左栏抽屉顶部 chrome 视图群（标题栏、标签栏、搜索框、筛选条、回收站栏、状态提示行）。
 * 抽离自 SessionDrawerView 以控制单文件行数，保持零 NativeHostBridge 依赖。
 */
final class DrawerChromeViews {
    interface Listener {
        void onNewChat();
        void onRefresh();
        void onSwitchMode(SessionDrawerView.Mode target);
        void onSearchTextChanged(String query);
        void onFilterSelected(String key);
        void onEmptyTrash();
    }

    private final Context ctx;
    private final Listener listener;
    private NativeTheme theme;

    private final LinearLayout header;
    private final TextView titleView;
    private final TextView newChatBtn;
    private final TextView refreshBtn;
    private final LinearLayout tabs;
    private final TextView tabSessions;
    private final TextView tabBookmarks;
    private final TextView tabTrash;
    private final LinearLayout searchBox;
    private final EditText searchEdit;
    private final TextView searchClearBtn;
    private final LinearLayout filterBar;
    private final TextView fltAll;
    private final TextView fltLive;
    private final TextView fltPin;
    private final LinearLayout trashBar;
    private final TextView trashHint;
    private final TextView trashEmptyBtn;
    private final TextView statusLine;

    DrawerChromeViews(
        Context ctx,
        NativeTheme theme,
        String headerTitle,
        LinearLayout host,
        Listener listener
    ) {
        this.ctx = ctx;
        this.theme = theme;
        this.listener = listener;

        header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        host.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        titleView = new TextView(ctx);
        titleView.setText(headerTitle == null || headerTitle.isEmpty() ? "hachimia" : headerTitle);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        titleView.setTypeface(theme.bodyBoldTypeface);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        newChatBtn = makePill("＋ 新对话");
        newChatBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onNewChat(); });
        header.addView(newChatBtn);

        refreshBtn = makePill("↻");
        refreshBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onRefresh(); });
        header.addView(refreshBtn, leftGap(6));

        tabs = new LinearLayout(ctx);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        host.addView(tabs, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabSessions = makeTab("对话", SessionDrawerView.Mode.SESSIONS);
        tabBookmarks = makeTab("书签", SessionDrawerView.Mode.BOOKMARKS);
        tabTrash = makeTab("回收站", SessionDrawerView.Mode.TRASH);
        tabs.addView(tabSessions, tabLp());
        tabs.addView(tabBookmarks, tabLp());
        tabs.addView(tabTrash, tabLp());

        searchBox = new LinearLayout(ctx);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(theme.dp(10), theme.dp(4), theme.dp(8), theme.dp(4));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMargins(theme.dp(12), 0, theme.dp(12), theme.dp(6));
        host.addView(searchBox, sblp);

        searchEdit = new EditText(ctx);
        searchEdit.setBackground(null);
        searchEdit.setHint("搜索对话标题或正文…");
        searchEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchEdit.setSingleLine(true);
        searchEdit.setPadding(theme.dp(2), theme.dp(4), theme.dp(4), theme.dp(4));
        searchBox.addView(searchEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchClearBtn = new TextView(ctx);
        searchClearBtn.setText("×");
        searchClearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        searchClearBtn.setPadding(theme.dp(6), theme.dp(2), theme.dp(6), theme.dp(2));
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setOnClickListener(v -> searchEdit.setText(""));
        searchBox.addView(searchClearBtn);

        filterBar = new LinearLayout(ctx);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        host.addView(filterBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fltAll = makeFilterChip("全部", "all");
        fltLive = makeFilterChip("在跑", "live");
        fltPin = makeFilterChip("置顶", "pin");
        filterBar.addView(fltAll);
        filterBar.addView(fltLive, leftGap(6));
        filterBar.addView(fltPin, leftGap(6));

        trashBar = new LinearLayout(ctx);
        trashBar.setOrientation(LinearLayout.HORIZONTAL);
        trashBar.setGravity(Gravity.CENTER_VERTICAL);
        trashBar.setVisibility(View.GONE);
        host.addView(trashBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        trashHint = new TextView(ctx);
        trashHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        trashBar.addView(trashHint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        trashEmptyBtn = makePill("清空回收站");
        trashEmptyBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onEmptyTrash(); });
        trashBar.addView(trashEmptyBtn);

        statusLine = new TextView(ctx);
        statusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusLine.setVisibility(View.GONE);
        host.addView(statusLine);

        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                searchClearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (listener != null) listener.onSearchTextChanged(q);
            }
        });
    }

    void applyInsets(int insetL, int insetT, int insetR) {
        header.setPadding(theme.dp(14) + insetL, theme.dp(12) + insetT, theme.dp(12) + insetR, theme.dp(8));
        tabs.setPadding(theme.dp(12) + insetL, 0, theme.dp(12) + insetR, theme.dp(8));
        if (searchBox.getLayoutParams() instanceof LinearLayout.LayoutParams lp) {
            lp.setMargins(theme.dp(12) + insetL, 0, theme.dp(12) + insetR, theme.dp(6));
            searchBox.setLayoutParams(lp);
        }
        filterBar.setPadding(theme.dp(12) + insetL, 0, theme.dp(12) + insetR, theme.dp(6));
        trashBar.setPadding(theme.dp(14) + insetL, 0, theme.dp(12) + insetR, theme.dp(6));
        statusLine.setPadding(theme.dp(14) + insetL, 0, theme.dp(14) + insetR, theme.dp(6));
    }

    void applyTheme(NativeTheme nextTheme, SessionDrawerView.Mode mode, String filter) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        titleView.setTextColor(theme.fg);
        titleView.setTypeface(theme.bodyBoldTypeface);
        stylePill(newChatBtn, theme.bg, theme.accent, theme.accent);
        stylePill(refreshBtn, theme.fgSub, theme.surfaceAlt, theme.border);
        stylePill(trashEmptyBtn, theme.errColor, theme.surfaceAlt, theme.border);
        searchBox.setBackground(pillDrawable(theme.surface, theme.border, 10));
        searchEdit.setTextColor(theme.fg);
        searchEdit.setHintTextColor(theme.fgMuted);
        searchEdit.setTypeface(theme.bodyTypeface);
        searchClearBtn.setTextColor(theme.fgMuted);
        trashHint.setTextColor(theme.fgMuted);
        trashHint.setTypeface(theme.bodyTypeface);
        statusLine.setTextColor(theme.fgSub);
        statusLine.setTypeface(theme.bodyTypeface);
        syncTabStyles(mode);
        syncFilterStyles(filter);
    }

    void syncTabStyles(SessionDrawerView.Mode mode) {
        stylePill(tabSessions, mode == SessionDrawerView.Mode.SESSIONS ? theme.accent : theme.fgSub,
            mode == SessionDrawerView.Mode.SESSIONS ? theme.accentSoft : theme.surface,
            mode == SessionDrawerView.Mode.SESSIONS ? theme.accent : theme.border);
        stylePill(tabBookmarks, mode == SessionDrawerView.Mode.BOOKMARKS ? theme.accent : theme.fgSub,
            mode == SessionDrawerView.Mode.BOOKMARKS ? theme.accentSoft : theme.surface,
            mode == SessionDrawerView.Mode.BOOKMARKS ? theme.accent : theme.border);
        stylePill(tabTrash, mode == SessionDrawerView.Mode.TRASH ? theme.accent : theme.fgSub,
            mode == SessionDrawerView.Mode.TRASH ? theme.accentSoft : theme.surface,
            mode == SessionDrawerView.Mode.TRASH ? theme.accent : theme.border);
    }

    void syncFilterStyles(String filter) {
        stylePill(fltAll, "all".equals(filter) ? theme.bg : theme.fgSub,
            "all".equals(filter) ? theme.accent : theme.surfaceAlt,
            "all".equals(filter) ? theme.accent : theme.border);
        stylePill(fltLive, "live".equals(filter) ? theme.bg : theme.fgSub,
            "live".equals(filter) ? theme.accent : theme.surfaceAlt,
            "live".equals(filter) ? theme.accent : theme.border);
        stylePill(fltPin, "pin".equals(filter) ? theme.bg : theme.fgSub,
            "pin".equals(filter) ? theme.accent : theme.surfaceAlt,
            "pin".equals(filter) ? theme.accent : theme.border);
    }

    void updateModeVisibility(SessionDrawerView.Mode mode, boolean searching) {
        searchBox.setVisibility(mode == SessionDrawerView.Mode.SESSIONS ? View.VISIBLE : View.GONE);
        filterBar.setVisibility(mode == SessionDrawerView.Mode.SESSIONS && !searching ? View.VISIBLE : View.GONE);
        trashBar.setVisibility(mode == SessionDrawerView.Mode.TRASH ? View.VISIBLE : View.GONE);
    }

    void setFilterBarVisible(boolean visible) {
        filterBar.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void updateLiveCount(int liveCount) {
        fltLive.setText(liveCount == 0 ? "在跑" : ("在跑 " + liveCount));
    }

    void updateTrashBar(int keepDays, boolean empty) {
        trashHint.setText("已删除会话保留 " + keepDays + " 天");
        trashEmptyBtn.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    void setStatusText(String txt) {
        if (txt == null || txt.isEmpty()) statusLine.setVisibility(View.GONE);
        else { statusLine.setText(txt); statusLine.setVisibility(View.VISIBLE); }
    }

    private TextView makeTab(String label, SessionDrawerView.Mode target) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));
        tv.setOnClickListener(v -> { if (listener != null) listener.onSwitchMode(target); });
        return tv;
    }

    private TextView makeFilterChip(String label, String key) {
        TextView tv = makePill(label);
        tv.setOnClickListener(v -> { if (listener != null) listener.onFilterSelected(key); });
        return tv;
    }

    private TextView makePill(String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        return tv;
    }

    private void stylePill(TextView tv, int fg, int fill, int stroke) {
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setBackground(pillDrawable(fill, stroke, 8));
    }

    private GradientDrawable pillDrawable(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(radiusDp));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        return d;
    }

    private LinearLayout.LayoutParams tabLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(theme.dp(2), 0, theme.dp(2), 0);
        return lp;
    }

    private LinearLayout.LayoutParams leftGap(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dp);
        return lp;
    }
}
