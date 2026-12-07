package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

/**
 * 左栏抽屉顶部 chrome 视图群（标题栏、主新建按钮、标签栏、搜索框、筛选条、回收站栏、状态提示行）。
 * 抽离自 SessionDrawerView 以控制单文件行数，保持零 NativeHostBridge 依赖。
 */
final class DrawerChromeViews {
    interface Listener {
        void onNewChat();
        void onRefresh();
        void onCloseDrawer();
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
    private final ImageView refreshBtn;
    private final ImageView closeBtn;
    private final LinearLayout newChatBtn;
    private final ImageView newChatIcon;
    private final TextView newChatLabel;
    private final LinearLayout tabs;
    private final TextView tabSessions;
    private final TextView tabBookmarks;
    private final TextView tabTrash;
    private final LinearLayout searchBox;
    private final ImageView searchIcon;
    private final EditText searchEdit;
    private final ImageView searchClearBtn;
    private final LinearLayout filterBar;
    private final TextView fltAll;
    private final TextView fltLive;
    private final TextView fltPin;
    private final LinearLayout trashBar;
    private final TextView trashHint;
    private final TextView trashEmptyBtn;
    private final TextView statusLine;

    private final GradientDrawable newChatBg = new GradientDrawable();
    private final GradientDrawable searchBoxBg = new GradientDrawable();
    private final GradientDrawable tabSessionsBg = new GradientDrawable();
    private final GradientDrawable tabBookmarksBg = new GradientDrawable();
    private final GradientDrawable tabTrashBg = new GradientDrawable();
    private final GradientDrawable fltAllBg = new GradientDrawable();
    private final GradientDrawable fltLiveBg = new GradientDrawable();
    private final GradientDrawable fltPinBg = new GradientDrawable();
    private final GradientDrawable trashEmptyBg = new GradientDrawable();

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

        refreshBtn = makeIconBtn(NativeTheme.t("刷新"), 38, 10);
        refreshBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onRefresh(); });
        header.addView(refreshBtn);

        closeBtn = makeIconBtn(NativeTheme.t("关闭"), 38, 10);
        closeBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onCloseDrawer(); });
        header.addView(closeBtn, leftGap(2));

        newChatBtn = new LinearLayout(ctx);
        newChatBtn.setOrientation(LinearLayout.HORIZONTAL);
        newChatBtn.setGravity(Gravity.CENTER);
        newChatBtn.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        newChatBtn.setClickable(true);
        newChatBtn.setFocusable(true);
        newChatBtn.setStateListAnimator(null);
        newChatBtn.setBackground(newChatBg);
        newChatBtn.setOnClickListener(v -> { if (this.listener != null) this.listener.onNewChat(); });
        LinearLayout.LayoutParams nclp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nclp.setMargins(theme.dp(12), 0, theme.dp(12), theme.dp(8));
        host.addView(newChatBtn, nclp);

        newChatIcon = new ImageView(ctx);
        newChatIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        newChatBtn.addView(newChatIcon, new LinearLayout.LayoutParams(theme.dp(18), theme.dp(18)));

        newChatLabel = new TextView(ctx);
        newChatLabel.setText(NativeTheme.t("新建对话"));
        newChatLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        newChatLabel.setSingleLine(true);
        newChatBtn.addView(newChatLabel, leftGap(8));

        tabs = new LinearLayout(ctx);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        host.addView(tabs, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabSessions = makeTab(NativeTheme.t("对话"), SessionDrawerView.Mode.SESSIONS, tabSessionsBg);
        tabBookmarks = makeTab(NativeTheme.t("书签"), SessionDrawerView.Mode.BOOKMARKS, tabBookmarksBg);
        tabTrash = makeTab(NativeTheme.t("回收站"), SessionDrawerView.Mode.TRASH, tabTrashBg);
        tabs.addView(tabSessions, tabLp());
        tabs.addView(tabBookmarks, tabLp());
        tabs.addView(tabTrash, tabLp());

        searchBox = new LinearLayout(ctx);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(theme.dp(10), theme.dp(4), theme.dp(4), theme.dp(4));
        searchBox.setBackground(searchBoxBg);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMargins(theme.dp(12), 0, theme.dp(12), theme.dp(6));
        host.addView(searchBox, sblp);

        searchIcon = new ImageView(ctx);
        searchIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        silp.rightMargin = theme.dp(6);
        searchBox.addView(searchIcon, silp);

        searchEdit = new EditText(ctx);
        searchEdit.setBackground(null);
        searchEdit.setHint(NativeTheme.t("搜索对话标题或正文…"));
        searchEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchEdit.setSingleLine(true);
        searchEdit.setPadding(theme.dp(2), theme.dp(4), theme.dp(4), theme.dp(4));
        searchBox.addView(searchEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchClearBtn = makeIconBtn(NativeTheme.t("清空"), 32, 8);
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setOnClickListener(v -> searchEdit.setText(""));
        searchBox.addView(searchClearBtn);

        filterBar = new LinearLayout(ctx);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        host.addView(filterBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fltAll = makeFilterChip(NativeTheme.t("全部"), "all", fltAllBg);
        fltLive = makeFilterChip(NativeTheme.t("在跑"), "live", fltLiveBg);
        fltPin = makeFilterChip(NativeTheme.t("置顶"), "pin", fltPinBg);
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

        trashEmptyBtn = makePill(NativeTheme.t("清空回收站"), trashEmptyBg);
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
        header.setPadding(theme.dp(14) + insetL, theme.dp(10) + insetT, theme.dp(8) + insetR, theme.dp(6));
        if (newChatBtn.getLayoutParams() instanceof LinearLayout.LayoutParams nlp) {
            nlp.setMargins(theme.dp(12) + insetL, 0, theme.dp(12) + insetR, theme.dp(8));
            newChatBtn.setLayoutParams(nlp);
        }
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
        boolean goucheng = isGoucheng();
        float chipRadius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);
        int gcStroke = goucheng ? Math.max(1, theme.dp(1.5f)) : 0;

        titleView.setTextColor(theme.fg);
        titleView.setTypeface(theme.bodyBoldTypeface);
        ThemeIcons.applyTo(refreshBtn, "ic_refresh", theme.fgSub);
        ThemeIcons.applyTo(closeBtn, "ic_sidebar_close", theme.fgSub);

        newChatBg.setColor(theme.tokens.pc);
        newChatBg.setCornerRadius(chipRadius);
        newChatBg.setStroke(gcStroke, theme.fg);
        ThemeIcons.applyTo(newChatIcon, "ic_plus", theme.tokens.onPc);
        newChatLabel.setTextColor(theme.tokens.onPc);
        newChatLabel.setTypeface(theme.bodyBoldTypeface);

        searchBoxBg.setColor(theme.tokens.bg3);
        searchBoxBg.setCornerRadius(chipRadius);
        searchBoxBg.setStroke(gcStroke, theme.fg);
        ThemeIcons.applyTo(searchIcon, "ic_search", theme.fgMuted);
        searchEdit.setTextColor(theme.fg);
        searchEdit.setHintTextColor(theme.fgMuted);
        searchEdit.setTypeface(theme.bodyTypeface);
        ThemeIcons.applyTo(searchClearBtn, "ic_close", theme.fgMuted);

        stylePill(trashEmptyBtn, trashEmptyBg, theme.errColor, theme.tokens.bg3,
            goucheng ? theme.border : Color.TRANSPARENT, gcStroke, chipRadius, true);
        trashHint.setTextColor(theme.fgMuted);
        trashHint.setTypeface(theme.bodyTypeface);
        statusLine.setTextColor(theme.fgSub);
        statusLine.setTypeface(theme.bodyTypeface);
        syncTabStyles(mode);
        syncFilterStyles(filter);
    }

    void syncTabStyles(SessionDrawerView.Mode mode) {
        boolean goucheng = isGoucheng();
        float radius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);
        int activeStroke = goucheng ? Math.max(1, theme.dp(1.5f)) : 0;
        int inactiveStroke = goucheng ? Math.max(1, theme.dp(1)) : 0;
        styleTab(tabSessions, tabSessionsBg, mode == SessionDrawerView.Mode.SESSIONS, radius, activeStroke, inactiveStroke);
        styleTab(tabBookmarks, tabBookmarksBg, mode == SessionDrawerView.Mode.BOOKMARKS, radius, activeStroke, inactiveStroke);
        styleTab(tabTrash, tabTrashBg, mode == SessionDrawerView.Mode.TRASH, radius, activeStroke, inactiveStroke);
    }

    private void styleTab(TextView tv, GradientDrawable bg, boolean active,
                          float radius, int activeStroke, int inactiveStroke) {
        stylePill(tv, bg,
            active ? theme.tokens.navActiveFg : theme.fgSub,
            active ? theme.tokens.navActiveBg : Color.TRANSPARENT,
            active ? theme.fg : theme.tokens.border,
            active ? activeStroke : inactiveStroke,
            radius, active);
    }

    void syncFilterStyles(String filter) {
        boolean goucheng = isGoucheng();
        float radius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);
        int activeStroke = goucheng ? Math.max(1, theme.dp(1.5f)) : 0;
        int inactiveStroke = goucheng ? Math.max(1, theme.dp(1)) : 0;
        styleChip(fltAll, fltAllBg, "all".equals(filter), radius, activeStroke, inactiveStroke);
        styleChip(fltLive, fltLiveBg, "live".equals(filter), radius, activeStroke, inactiveStroke);
        styleChip(fltPin, fltPinBg, "pin".equals(filter), radius, activeStroke, inactiveStroke);
    }

    private void styleChip(TextView tv, GradientDrawable bg, boolean active,
                           float radius, int activeStroke, int inactiveStroke) {
        stylePill(tv, bg,
            active ? theme.tokens.onSc : theme.fgSub,
            active ? theme.tokens.sc : theme.tokens.bg3,
            active ? theme.fg : theme.tokens.border,
            active ? activeStroke : inactiveStroke,
            radius, active);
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
        fltLive.setText(liveCount == 0 ? NativeTheme.t("在跑") : (NativeTheme.t("在跑") + " " + liveCount));
    }

    void updateTrashBar(int keepDays, boolean empty) {
        trashHint.setText(NativeTheme.f("已删除会话保留 {0} 天", keepDays));
        trashEmptyBtn.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    void setStatusText(String txt) {
        if (txt == null || txt.isEmpty()) statusLine.setVisibility(View.GONE);
        else { statusLine.setText(txt); statusLine.setVisibility(View.VISIBLE); }
    }

    private boolean isGoucheng() {
        return ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
    }

    private ImageView makeIconBtn(String desc, int sizeDp, int padDp) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(desc);
        int p = theme.dp(padDp);
        iv.setPadding(p, p, p, p);
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setStateListAnimator(null);
        int s = theme.dp(sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return iv;
    }

    private TextView makeTab(String label, SessionDrawerView.Mode target, GradientDrawable bg) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(theme.dp(8), theme.dp(7), theme.dp(8), theme.dp(7));
        tv.setStateListAnimator(null);
        tv.setBackground(bg);
        tv.setOnClickListener(v -> { if (listener != null) listener.onSwitchMode(target); });
        return tv;
    }

    private TextView makeFilterChip(String label, String key, GradientDrawable bg) {
        TextView tv = makePill(label, bg);
        tv.setOnClickListener(v -> { if (listener != null) listener.onFilterSelected(key); });
        return tv;
    }

    private TextView makePill(String label, GradientDrawable bg) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(theme.bodyTypeface);
        tv.setPadding(theme.dp(11), theme.dp(5), theme.dp(11), theme.dp(5));
        tv.setStateListAnimator(null);
        tv.setBackground(bg);
        return tv;
    }

    private void stylePill(TextView tv, GradientDrawable bg, int fg, int fill,
                           int stroke, int strokeW, float radius, boolean bold) {
        tv.setTextColor(fg);
        tv.setTypeface(bold ? theme.bodyBoldTypeface : theme.bodyTypeface);
        bg.setColor(fill);
        bg.setCornerRadius(radius);
        bg.setStroke(strokeW, stroke);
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
