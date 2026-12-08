package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 左栏竖排导航（#side-nav：项目 / 定时任务 / 扩展 / ⋯ 更多 ^ 内联手风琴）与底部账户栏（.side-acct）。
 * 严格遵循 MATRIX 依赖（仅 ui/model, ui/store, ui/theme）。
 */
final class DrawerNavViews {
    interface NavActionListener {
        default void onOpenSessions() {}
        void onOpenProjects();
        void onOpenScheduledTasks();
        void onOpenExtensions();
        void onOpenCapabilities();
        void onOpenUsage();
        void onOpenHelp();
        void onOpenChangelog();
        void onCustomizePins();
        void onToggleBookmarks();
        void onToggleTrash();
        void onToggleSearchFilter();
    }

    private static final class NavItemHolder {
        final String id;
        final String iconName;
        final LinearLayout row;
        final ImageView icon;
        final TextView label;
        final ImageView caret;
        final DrawerChromeDrawable bg = new DrawerChromeDrawable();

        NavItemHolder(String id, String iconName, LinearLayout row,
                      ImageView icon, TextView label, ImageView caret) {
            this.id = id;
            this.iconName = iconName;
            this.row = row;
            this.icon = icon;
            this.label = label;
            this.caret = caret;
        }
    }

    private final Context ctx;
    private NativeTheme theme;
    private final NavActionListener navListener;
    private final BooleanSupplier isSearchExpanded;

    private final LinearLayout navSection;
    private final LinearLayout navList;
    private final LinearLayout navSubRow;
    private final View navSubGuide;
    private final DrawerChromeDrawable navSubGuideBg = new DrawerChromeDrawable();
    private final LinearLayout navSubBox;
    private final View navDivider;
    private final NavItemHolder[] navItems;
    private final NavItemHolder[] subItems;
    private final NavItemHolder moreItem;
    private boolean moreExpanded;

    private final LinearLayout acctSection;
    private final View acctDivider;
    private final LinearLayout acctBar;
    private final DrawerMorePopover.AvatarBadge avatarBadge;
    private final TextView acctTitle;
    private final TextView acctSub;
    private final ImageView acctChev;
    private final DrawerAccountPopover accountPopover = new DrawerAccountPopover();
    private List<DrawerAccountPopover.Action> accountActions = List.of();
    private String accountSubtitle = "";

    DrawerNavViews(
        Context ctx,
        NativeTheme theme,
        String brandTitle,
        NavActionListener navListener,
        BooleanSupplier isSearchExpanded,
        Runnable onOpenAppearance
    ) {
        this.ctx = ctx;
        this.theme = theme;
        this.navListener = navListener;
        this.isSearchExpanded = isSearchExpanded;

        navSection = new LinearLayout(ctx);
        navSection.setOrientation(LinearLayout.VERTICAL);

        navList = new LinearLayout(ctx);
        navList.setOrientation(LinearLayout.VERTICAL);
        navSection.addView(navList, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        NavItemHolder sessItem = makeNavItem("sessions", "ic_sessions", NativeTheme.t("对话"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenSessions(); });
        NavItemHolder projItem = makeNavItem("projects", "ic_folder", NativeTheme.t("项目"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenProjects(); });
        NavItemHolder schedItem = makeNavItem("sched", "ic_stopwatch", NativeTheme.t("定时任务"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenScheduledTasks(); });
        NavItemHolder extItem = makeNavItem("ext", "ic_puzzle", NativeTheme.t("扩展"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenExtensions(); });
        moreItem = makeNavItem("more", "ic_more_horiz", NativeTheme.t("更多"), true, this::toggleMoreAccordion);
        navItems = new NavItemHolder[] { sessItem, projItem, schedItem, extItem, moreItem };
        for (NavItemHolder item : navItems) {
            navList.addView(item.row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        navSubRow = new LinearLayout(ctx);
        navSubRow.setOrientation(LinearLayout.HORIZONTAL);
        navSubRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.setMarginStart(theme.dp(20));
        srlp.topMargin = theme.dp(2);
        srlp.bottomMargin = theme.dp(2);
        navList.addView(navSubRow, srlp);

        navSubGuide = new View(ctx);
        navSubGuide.setVisibility(View.GONE);
        navSubRow.addView(navSubGuide, new LinearLayout.LayoutParams(0, 0));

        navSubBox = new LinearLayout(ctx);
        navSubBox.setOrientation(LinearLayout.VERTICAL);
        navSubBox.setBackground(navSubGuideBg);
        navSubBox.setPaddingRelative(theme.dp(10), 0, 0, 0);
        navSubRow.addView(navSubBox, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        NavItemHolder bmSub = makeNavItem("bookmarks", "ic_bookmark", NativeTheme.t("书签"), false,
            () -> { if (this.navListener != null) this.navListener.onToggleBookmarks(); });
        NavItemHolder capSub = makeNavItem("caps", "ic_bolt", NativeTheme.t("能力"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenCapabilities(); });
        NavItemHolder usageSub = makeNavItem("usage", "ic_usage", NativeTheme.t("用量"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenUsage(); });
        NavItemHolder helpSub = makeNavItem("help", "ic_help", NativeTheme.t("帮助"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenHelp(); });
        NavItemHolder logSub = makeNavItem("changelog", "ic_changelog", NativeTheme.t("更新日志"), false,
            () -> { if (this.navListener != null) this.navListener.onOpenChangelog(); });
        NavItemHolder trashSub = makeNavItem("trash", "ic_trash", NativeTheme.t("回收站"), false,
            () -> { if (this.navListener != null) this.navListener.onToggleTrash(); });
        NavItemHolder custSub = makeNavItem("customize", "", NativeTheme.t("自定常驻项…"), false,
            () -> { if (this.navListener != null) this.navListener.onCustomizePins(); });
        subItems = new NavItemHolder[] { bmSub, capSub, usageSub, helpSub, logSub, trashSub, custSub };
        for (NavItemHolder sub : subItems) {
            boolean plain = sub.iconName == null || sub.iconName.isEmpty();
            sub.row.setMinimumHeight(theme.dp(plain ? 30 : 40));
            sub.row.setPadding(theme.dp(12), theme.dp(plain ? 5 : 8), theme.dp(12), theme.dp(plain ? 5 : 8));
            navSubBox.addView(sub.row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Web style.css .side-nav { border-bottom: 0; margin-bottom: 0 }：导航下方绝不画横线
        navDivider = new View(ctx);
        navDivider.setVisibility(View.GONE);
        navSection.addView(navDivider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0));

        acctSection = new LinearLayout(ctx);
        acctSection.setOrientation(LinearLayout.VERTICAL);
        acctDivider = new View(ctx);
        acctSection.addView(acctDivider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, theme.borderPx(1f)));

        acctBar = new LinearLayout(ctx);
        acctBar.setOrientation(LinearLayout.HORIZONTAL);
        acctBar.setGravity(Gravity.CENTER_VERTICAL);
        acctBar.setMinimumHeight(theme.dp(68));
        acctBar.setClickable(true);
        acctBar.setFocusable(true);
        acctBar.setStateListAnimator(null);
        acctBar.setOnClickListener(v -> {
            if (!accountActions.isEmpty()) accountPopover.show(acctBar, this.theme, accountActions);
            else if (onOpenAppearance != null) onOpenAppearance.run();
        });
        acctSection.addView(acctBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String cleanTitle = (brandTitle == null || brandTitle.trim().isEmpty()) ? "hachimia" : brandTitle.trim();
        avatarBadge = new DrawerMorePopover.AvatarBadge(ctx, theme, cleanTitle);
        acctBar.addView(avatarBadge.box, new LinearLayout.LayoutParams(theme.dp(32), theme.dp(32)));

        LinearLayout acctTxt = new LinearLayout(ctx);
        acctTxt.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = theme.dp(10);
        acctBar.addView(acctTxt, tlp);

        acctTitle = new TextView(ctx);
        acctTitle.setText(cleanTitle);
        acctTitle.setSingleLine(true);
        acctTitle.setEllipsize(TextUtils.TruncateAt.END);
        acctTitle.setIncludeFontPadding(false);
        acctTxt.addView(acctTitle, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        acctSub = new TextView(ctx);
        acctSub.setSingleLine(true);
        acctSub.setEllipsize(TextUtils.TruncateAt.END);
        acctSub.setIncludeFontPadding(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = theme.dp(2);
        acctTxt.addView(acctSub, slp);

        acctChev = new ImageView(ctx);
        acctChev.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(theme.dp(18), theme.dp(18));
        clp.leftMargin = theme.dp(8);
        acctBar.addView(acctChev, clp);
    }

    View navView() { return navSection; }
    View accountView() { return acctSection; }
    void dismissAccountActions() { accountPopover.dismiss(); }
    void setAccountActions(List<DrawerAccountPopover.Action> actions) {
        accountActions = List.copyOf(actions);
        acctBar.setContentDescription(accountActions.isEmpty() ? null : NativeTheme.t("账户菜单"));
    }

    void toggleSearchFilter() {
        if (navListener != null) navListener.onToggleSearchFilter();
    }

    boolean searchExpanded() { return isSearchExpanded.getAsBoolean(); }

    void setAccountInfo(String subtitle) {
        accountSubtitle = subtitle == null ? "" : subtitle.trim();
        acctSub.setText(accountSubtitle.isEmpty() ? theme.presetLabel() : accountSubtitle);
    }

    void applyNavInsets(int insetL, int insetR) {
        int hPad = theme.dp(8);
        navList.setPadding(hPad + insetL, 0, hPad + insetR, 0);
    }

    void applyAccountInsets(int insetL, int insetR, int insetB) {
        int pad = theme.dp(16);
        acctBar.setPadding(pad + insetL, pad, pad + insetR, pad + insetB);
    }

    void applyTheme(NativeTheme nextTheme, SessionDrawerView.Mode activeMode) {
        if (nextTheme == null) return;
        accountPopover.dismiss();
        this.theme = nextTheme;
        int divCol = theme.tokens.rules.navDividerColor(theme.tokens);
        navDivider.setVisibility(View.GONE);
        navSubGuideBg.setStyle(Color.TRANSPARENT, 0f, 0, Color.TRANSPARENT, theme.borderPx(1f), divCol);
        acctDivider.setBackgroundColor(theme.tokens.border);
        if (acctDivider.getLayoutParams() instanceof LinearLayout.LayoutParams adlp) {
            int ah = theme.borderPx(1f);
            if (adlp.height != ah) {
                adlp.height = ah;
                acctDivider.setLayoutParams(adlp);
            }
        }
        acctBar.setBackgroundColor(Color.TRANSPARENT);
        acctBar.setMinimumHeight(theme.dp(68));
        avatarBadge.applyTheme(theme);

        acctTitle.setTextColor(theme.fg);
        acctTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(15f));
        acctTitle.setTypeface(theme.uiBoldTypeface);
        acctSub.setText(accountSubtitle.isEmpty() ? theme.presetLabel() : accountSubtitle);
        acctSub.setTextColor(theme.fgMuted);
        acctSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
        acctSub.setTypeface(theme.uiTypeface);
        ThemeIcons.applyTo(acctChev, "ic_chev_up", theme.fgSub);
        syncActiveMode(activeMode);
    }

    void syncActiveMode(SessionDrawerView.Mode activeMode) {
        SkinRules rules = theme.tokens.rules;
        SkinRules.DrawerStyle ds = rules.drawerStyle();
        float radius = theme.dpF(ds.navActiveCornerDp());

        for (NavItemHolder item : navItems) {
            styleNavHolder(item, false, rules, ds, radius);
        }
        for (NavItemHolder sub : subItems) {
            boolean active = ("bookmarks".equals(sub.id) && activeMode == SessionDrawerView.Mode.BOOKMARKS)
                || ("trash".equals(sub.id) && activeMode == SessionDrawerView.Mode.TRASH);
            styleNavHolder(sub, active, rules, ds, radius);
        }
    }

    private void styleNavHolder(NavItemHolder item, boolean active, SkinRules rules,
                                SkinRules.DrawerStyle ds, float radius) {
        int fill = rules.navActiveFill(theme.tokens, active);
        int fgCol = rules.navItemTextColor(theme.tokens, active);
        int stripe = (active && ds.activeStripeDp() > 0) ? theme.dp(ds.activeStripeDp()) : 0;
        boolean plainLink = item.iconName == null || item.iconName.isEmpty();
        item.bg.setStyle(fill, radius, 0, Color.TRANSPARENT, stripe, theme.accent);
        item.label.setTextColor(plainLink ? theme.tokens.fg3Decor : fgCol);
        item.label.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(plainLink ? 12.5f : 15f));
        item.label.setTypeface(active ? theme.uiBoldTypeface : theme.uiTypeface);
        if (plainLink) {
            item.icon.setVisibility(View.GONE);
        } else {
            item.icon.setVisibility(View.VISIBLE);
            ThemeIcons.applyTo(item.icon, item.iconName, fgCol);
        }
        if (item.caret != null) {
            ThemeIcons.applyTo(item.caret, "ic_chev_down", theme.fgMuted);
            item.caret.setRotation(moreExpanded ? 180f : 0f);
        }
    }

    private NavItemHolder makeNavItem(String id, String iconName, String labelText, boolean showCaret, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(40));
        row.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(8));
        row.setClickable(true);
        row.setFocusable(true);
        row.setStateListAnimator(null);
        row.setOnClickListener(v -> { if (onClick != null) onClick.run(); });

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(18), theme.dp(18));
        ilp.rightMargin = theme.dp(12);
        row.addView(iv, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(labelText);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setIncludeFontPadding(false);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView caret = null;
        if (showCaret) {
            caret = new ImageView(ctx);
            caret.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(theme.dp(15), theme.dp(15));
            clp.leftMargin = theme.dp(6);
            row.addView(caret, clp);
        }
        NavItemHolder holder = new NavItemHolder(id, iconName, row, iv, tv, caret);
        row.setBackground(holder.bg);
        return holder;
    }

    private void toggleMoreAccordion() {
        moreExpanded = !moreExpanded;
        navSubRow.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
        if (moreExpanded && UiMotion.enabled()) {
            navSubRow.animate().cancel();
            navSubRow.setAlpha(0f);
            navSubRow.setTranslationY(-theme.dpF(6f));
            navSubRow.animate().alpha(1f).translationY(0f).setDuration(160L).start();
        } else {
            navSubRow.setAlpha(1f);
            navSubRow.setTranslationY(0f);
        }
        if (moreItem.caret != null) {
            ThemeIcons.applyTo(moreItem.caret, "ic_chev_down", theme.fgMuted);
            UiMotion.rotateTo(moreItem.caret, moreExpanded ? 180f : 0f, 160L);
        }
    }
}
