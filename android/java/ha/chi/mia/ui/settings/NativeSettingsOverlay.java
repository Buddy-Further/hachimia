package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.net.SettingsOpsClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 原生全窗 9 分类设置覆盖层（680dp 断点响应式：宽屏居中黄金比例双栏卡片 / 窄屏全屏两级推入）。
 * 单调 visitToken 取消过时异步响应；可插拔 PaneFactory 注册表支持各分类懒加载。
 */
public final class NativeSettingsOverlay extends FrameLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    @FunctionalInterface
    public interface PaneFactory { SettingsCatPane create(Context ctx, NativeTheme theme, SettingsHost host); }

    private record CatSpec(String id, String labelKey, String icon) {}
    private static final List<CatSpec> CATS = List.of(
        new CatSpec("general", "通用", "ic_set_general"), new CatSpec("provider", "接口与型号", "ic_star"), new CatSpec("claude", "Antigravity 行为", "ic_spark"),
        new CatSpec("run", "后台与并行", "ic_set_run"), new CatSpec("storage", "存储", "ic_storage"), new CatSpec("device", "设备与权限", "ic_device"),
        new CatSpec("update", "更新", "ic_refresh"), new CatSpec("usage", "用量与耗电", "ic_gauge"), new CatSpec("trouble", "排障", "ic_wrench")
    );

    private static final class NavRow {
        final CatSpec spec; final LinearLayout root; final View stripe, divider; final ImageView icon, chev; final TextView label, badge;
        final GradientDrawable rowBg = new GradientDrawable(), badgeBg = new GradientDrawable();
        String badgeText = ""; boolean badgeHighlight;
        NavRow(CatSpec s, LinearLayout r, View st, View dv, ImageView ic, TextView lb, TextView bg, ImageView ch) {
            spec = s; root = r; stripe = st; divider = dv; icon = ic; label = lb; badge = bg; chev = ch;
        }
    }

    private final Context appCtx;
    private final SettingsHost outerHost, paneHost;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService probeIo = Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, "hachimia-set-probe"); th.setDaemon(true); return th; });
    private final AtomicInteger visitToken = new AtomicInteger(0), discoverGen = new AtomicInteger(0);
    private final Map<String, PaneFactory> factories = new LinkedHashMap<>();
    private final Map<String, SettingsCatPane> panes = new LinkedHashMap<>();
    private final Map<String, NavRow> navRows = new LinkedHashMap<>();
    private final LinearLayout sheet, headerBar, bodyRow, navList;
    private final ScrollView navScroll;
    private final FrameLayout paneHostView;
    private final View headerDivider, railDivider;
    private final ImageView backBtn, closeBtn;
    private final TextView titleView;
    private final GradientDrawable sheetBg = new GradientDrawable(), navCardBg = new GradientDrawable();
    private final HardShadowDrawable sheetHardBg = new HardShadowDrawable(), navCardHardBg = new HardShadowDrawable();
    private NativeTheme theme;
    private PageShellKit.EmptyState placeholderView;
    private SettingsCatPane activePane;
    private String activeCat, lastWideCat = "general";
    private boolean opened, wideMode;
    private volatile boolean destroyed, paused;
    private int insetL, insetT, insetR, insetB;
    private final Runnable deferredLayoutSync = () -> { if (!destroyed && getWidth() > 0 && getHeight() > 0) syncResponsiveMode(getWidth(), getHeight(), true); };

    public NativeSettingsOverlay(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.outerHost = host; this.paneHost = new HostProxy();
        setVisibility(GONE); setClickable(true); setFocusable(true); setClipChildren(false); setClipToPadding(false);
        setOnClickListener(v -> { if (wideMode && opened) close(); });

        sheet = new LinearLayout(ctx); sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true); sheet.setFocusable(true); sheet.setClipChildren(false); sheet.setClipToPadding(false);
        headerBar = new LinearLayout(ctx); headerBar.setOrientation(LinearLayout.HORIZONTAL); headerBar.setGravity(Gravity.CENTER_VERTICAL);
        backBtn = makeIconBtn(ctx, "返回", () -> { if (!wideMode && activeCat != null) selectCategory(null, false, false); });
        backBtn.setVisibility(GONE);
        titleView = makeTv(ctx, theme, 16.5f, true, theme.fg); titleView.setSingleLine(true); titleView.setEllipsize(TextUtils.TruncateAt.END);
        closeBtn = makeIconBtn(ctx, "关闭", this::close);
        headerBar.addView(backBtn, lp(theme.dp(36), theme.dp(36), 0, 0, theme.dp(4), 0));
        headerBar.addView(titleView, new LinearLayout.LayoutParams(0, WC, 1f));
        headerBar.addView(closeBtn, lp(theme.dp(36), theme.dp(36), theme.dp(4), 0, 0, 0));
        sheet.addView(headerBar, new LinearLayout.LayoutParams(MP, WC));
        headerDivider = new View(ctx); sheet.addView(headerDivider, new LinearLayout.LayoutParams(MP, theme.borderPx(1f)));

        bodyRow = new LinearLayout(ctx); bodyRow.setOrientation(LinearLayout.HORIZONTAL);
        bodyRow.setClipChildren(false); bodyRow.setClipToPadding(false);
        navScroll = new ScrollView(ctx); navScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        navScroll.setClipChildren(false); navScroll.setClipToPadding(false);
        navList = new LinearLayout(ctx); navList.setOrientation(LinearLayout.VERTICAL);
        navList.setClipChildren(false); navList.setClipToPadding(false);
        buildNavRows(ctx);
        navScroll.addView(navList, new ViewGroup.LayoutParams(MP, WC));
        bodyRow.addView(navScroll, new LinearLayout.LayoutParams(theme.dp(SkinPageMetrics.SETTINGS_RAIL_W_DP), MP));
        railDivider = new View(ctx); bodyRow.addView(railDivider, new LinearLayout.LayoutParams(theme.borderPx(1f), MP));
        paneHostView = new FrameLayout(ctx); paneHostView.setClipChildren(false); paneHostView.setClipToPadding(false);
        bodyRow.addView(paneHostView, new LinearLayout.LayoutParams(0, MP, 1f));
        sheet.addView(bodyRow, new LinearLayout.LayoutParams(MP, 0, 1f));
        addView(sheet, new LayoutParams(MP, MP));

        registerPaneFactory("general", GeneralSettingsPane::new);
        registerPaneFactory("provider", ProviderSettingsPane::new);
        registerPaneFactory("claude", BehaviorSettingsPane::new);
        registerPaneFactory("run", RunSettingsPane::new);
        registerPaneFactory("storage", StorageSettingsPane::new);
        registerPaneFactory("device", DeviceSettingsPane::new);
        registerPaneFactory("update", UpdateSettingsPane::new);
        registerPaneFactory("usage", UsageSettingsPane::new);
        registerPaneFactory("trouble", TroubleSettingsPane::new);
        applyTheme(theme);
    }

    private void buildNavRows(Context ctx) {
        for (int i = 0; i < CATS.size(); i++) {
            CatSpec spec = CATS.get(i);
            LinearLayout row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL); row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);
            View stripe = new View(ctx); stripe.setVisibility(GONE);
            row.addView(stripe, lp(theme.dp(3), theme.dp(18), 0, 0, theme.dp(8), 0));
            ImageView ic = new ImageView(ctx); ic.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            row.addView(ic, lp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(10), 0));
            TextView lb = makeTv(ctx, theme, 14f, false, theme.fgSub); lb.setSingleLine(true); lb.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(lb, new LinearLayout.LayoutParams(0, WC, 1f));
            TextView bg = makeTv(ctx, theme, 11f, true, theme.tokens.onAccent); bg.setSingleLine(true); bg.setGravity(Gravity.CENTER); bg.setVisibility(GONE);
            row.addView(bg, lp(WC, WC, theme.dp(6), 0, 0, 0));
            ImageView ch = new ImageView(ctx); ch.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ch.setVisibility(GONE);
            row.addView(ch, lp(theme.dp(16), theme.dp(16), theme.dp(6), 0, 0, 0));
            View div = i + 1 < CATS.size() ? new View(ctx) : null;
            NavRow nr = new NavRow(spec, row, stripe, div, ic, lb, bg, ch);
            row.setBackground(nr.rowBg); bg.setBackground(nr.badgeBg);
            row.setOnClickListener(v -> selectCategory(spec.id(), false, false));
            navList.addView(row, new LinearLayout.LayoutParams(MP, WC));
            if (div != null) navList.addView(div, new LinearLayout.LayoutParams(MP, theme.borderPx(1f)));
            navRows.put(spec.id(), nr);
        }
    }

    public void registerPaneFactory(String catId, PaneFactory factory) {
        if (catId == null || catId.isEmpty() || factory == null) return;
        factories.put(catId, factory);
        SettingsCatPane old = panes.remove(catId);
        if (old != null) { if (old == activePane) { old.onLeave(); paneHostView.removeAllViews(); activePane = null; } old.destroy(); }
    }
    public void registerPaneFactory(String catId, Function<SettingsHost, SettingsCatPane> factory) {
        if (factory != null) registerPaneFactory(catId, (ctx, t, h) -> factory.apply(h));
    }
    public boolean isOpen() { return opened; }
    public String currentCategory() { return activeCat; }

    public void open(String cat, boolean triggerIssue, boolean focusProfile) {
        if (destroyed) return;
        boolean wasOpen = opened; opened = true; paused = false; setVisibility(VISIBLE);
        wideMode = computeWide(getWidth());
        String target = isKnownCat(cat) ? cat : (wideMode ? (lastWideCat != null ? lastWideCat : "general") : null);
        if (!wasOpen) { activeCat = null; activePane = null; }
        syncLayoutChrome(resolveWidth(getWidth()), resolveHeight(getHeight())); selectCategory(target, triggerIssue, focusProfile); probeUpdateBadge();
    }
    public void close() { if (opened) closeInternal(true); }
    private void closeInternal(boolean notifyHost) {
        if (!opened) return;
        opened = false; visitToken.incrementAndGet(); discoverGen.incrementAndGet();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        activeCat = null; paneHostView.removeAllViews(); setVisibility(GONE);
        if (notifyHost && outerHost != null) outerHost.closeSettings();
    }
    public void onPause() {
        if (!opened || destroyed) return;
        paused = true; visitToken.incrementAndGet(); discoverGen.incrementAndGet(); if (activePane != null) activePane.onPause();
    }
    public void onResume() {
        if (!opened || destroyed || !paused) return;
        paused = false; int visit = visitToken.incrementAndGet();
        if (activePane != null && activeCat != null) activePane.onResume(visit);
    }
    public void onQuotaSignal() { if (!destroyed && opened && !paused && activePane != null) activePane.onQuotaSignal(); }
    public boolean onBackPressed() {
        if (!opened || destroyed) return false;
        if (activePane != null && activePane.onBackPressed()) return true;
        if (!wideMode && activeCat != null) { selectCategory(null, false, false); return true; }
        close(); return true;
    }
    public void setInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == insetL && nt == insetT && nr == insetR && nb == insetB) return;
        insetL = nl; insetT = nt; insetR = nr; insetB = nb; syncResponsiveMode(getWidth(), getHeight(), false);
    }
    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; styleTv(titleView, next, 16.5f, true, next.fg);
        ThemeIcons.applyTo(backBtn, "ic_chev_left", next.fgSub); ThemeIcons.applyTo(closeBtn, "ic_close", next.fgSub);
        headerDivider.setBackgroundColor(next.divider); railDivider.setBackgroundColor(next.divider);
        setDividerDim(headerDivider, false); setDividerDim(railDivider, true);
        if (placeholderView != null) placeholderView.applyTheme(next);
        for (SettingsCatPane p : panes.values()) p.applyTheme(next);
        syncResponsiveMode(getWidth(), getHeight(), false); syncNavRows();
    }
    public void onLanguageChanged() {
        backBtn.setContentDescription(NativeTheme.t("返回")); closeBtn.setContentDescription(NativeTheme.t("关闭"));
        for (SettingsCatPane p : panes.values()) p.onLanguageChanged();
        syncHeaderTitle(); syncNavRows();
    }
    public void updateCategoryBadge(String catId, String badgeText, boolean highlight) {
        NavRow nr = navRows.get(catId);
        if (nr != null) { nr.badgeText = badgeText == null ? "" : badgeText.trim(); nr.badgeHighlight = highlight; syncNavRow(nr); }
    }
    public void destroy() {
        destroyed = true; opened = false; visitToken.incrementAndGet(); discoverGen.incrementAndGet();
        removeCallbacks(deferredLayoutSync); mainHandler.removeCallbacksAndMessages(null); probeIo.shutdownNow();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        for (SettingsCatPane p : panes.values()) p.destroy();
        panes.clear(); paneHostView.removeAllViews();
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        if (isInLayout()) { removeCallbacks(deferredLayoutSync); post(deferredLayoutSync); }
        else syncResponsiveMode(w, h, true);
    }

    private void selectCategory(String catId, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return;
        String nextCat = isKnownCat(catId) ? catId : (wideMode ? "general" : null);
        if (nextCat != null) lastWideCat = nextCat;
        boolean sameCat = (nextCat == null && activeCat == null) || (nextCat != null && nextCat.equals(activeCat));
        if (sameCat && !triggerAction && !focusTarget && (nextCat == null || activePane != null || paneHostView.getChildCount() > 0)) {
            syncModeVisibility(); syncHeaderTitle(); syncNavRows(); return;
        }
        int visit = visitToken.incrementAndGet();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        activeCat = nextCat; paneHostView.removeAllViews();
        if (activeCat != null) {
            SettingsCatPane pane = getOrCreatePane(activeCat);
            if (pane != null) {
                activePane = pane; View v = pane.asView();
                if (v.getParent() instanceof ViewGroup vg) vg.removeView(v);
                paneHostView.addView(v, new FrameLayout.LayoutParams(MP, MP));
                pane.onEnter(visit, triggerAction, focusTarget);
            } else {
                CatSpec sp = findSpec(activeCat);
                if (placeholderView == null) placeholderView = new PageShellKit.EmptyState(getContext(), theme, "", "", "");
                placeholderView.setContent(sp != null ? sp.icon() : "ic_settings", sp != null ? NativeTheme.t(sp.labelKey()) : activeCat, NativeTheme.t("暂不可用"));
                placeholderView.applyTheme(theme); paneHostView.addView(placeholderView, new FrameLayout.LayoutParams(MP, MP));
            }
        } else navScroll.scrollTo(0, 0);
        syncModeVisibility(); syncHeaderTitle(); syncNavRows();
    }

    private SettingsCatPane getOrCreatePane(String catId) {
        SettingsCatPane cached = panes.get(catId);
        if (cached != null) return cached;
        PaneFactory fac = factories.get(catId);
        SettingsCatPane created = fac != null ? fac.create(getContext(), theme, paneHost) : null;
        if (created != null) { created.applyTheme(theme); panes.put(catId, created); }
        return created;
    }

    private void probeUpdateBadge() {
        if (destroyed || !opened || paused) return;
        int myGen = discoverGen.incrementAndGet();
        try {
            probeIo.execute(() -> {
                SettingsOpsClient.UpdateStatusResult res = SettingsOpsClient.fetchUpdateStatus(appCtx);
                if (destroyed || paused || discoverGen.get() != myGen || !res.ok() || res.status() == null) return;
                int n = res.status().availableCount();
                mainHandler.post(() -> { if (!destroyed && opened && !paused && discoverGen.get() == myGen) updateCategoryBadge("update", n > 0 ? String.valueOf(n) : "", n > 0); });
            });
        } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略更新徽标探测 */ }
    }

    private void syncResponsiveMode(int totalW, int totalH, boolean fromLayout) {
        if (destroyed) return;
        if (fromLayout && isInLayout()) { removeCallbacks(deferredLayoutSync); post(deferredLayoutSync); return; }
        int w = resolveWidth(totalW), h = resolveHeight(totalH);
        boolean nextWide = computeWide(w), modeChanged = nextWide != wideMode;
        wideMode = nextWide;
        if (!fromLayout || modeChanged || wideMode) syncLayoutChrome(w, h);
        if (opened && wideMode && activeCat == null) selectCategory(lastWideCat != null ? lastWideCat : "general", false, false);
        else if (modeChanged) { syncNavRows(); syncHeaderTitle(); }
    }

    private void syncLayoutChrome(int totalW, int totalH) {
        SkinRules r = theme.tokens.rules;
        if (wideMode) {
            setBackgroundColor(r.isMinimal() && !theme.dark ? 0x2E000000 : (theme.dark ? 0x73000000 : 0x52000000));
            setPadding(insetL, insetT, insetR, insetB);
            int safeW = Math.max(1, totalW - insetL - insetR - theme.dp(48));
            int safeH = Math.max(1, totalH - insetT - insetB - theme.dp(24));
            int cardW = Math.min(safeW, theme.dp(SkinPageMetrics.SETTINGS_MODAL_W_DP));
            int cardH = Math.min(safeH, Math.round(cardW / SkinPageMetrics.GOLDEN_RATIO));
            if (r.isHardEdge()) {
                float sh = theme.dpF(SkinPageMetrics.dialogHardShadowDp(r));
                sheetHardBg.configure(theme.bg, theme.fg, theme.borderPx(SkinPageMetrics.dialogStrokeDp(r)), 0f, SkinPageMetrics.gcHardShadowColor(theme.dark), sh, sh);
                sheet.setBackground(sheetHardBg); sheet.setClipToOutline(false); sheet.setElevation(0f); sheetHardBg.applyPaddingTo(sheet, 0, 0, 0, 0);
            } else {
                sheetBg.setColor(theme.bg); sheetBg.setCornerRadius(theme.dpF(SkinPageMetrics.dialogCornerDp(r)));
                int sw = theme.borderPx(SkinPageMetrics.dialogStrokeDp(r)); sheetBg.setStroke(sw, sw > 0 ? theme.border : 0);
                sheet.setBackground(sheetBg); sheet.setClipToOutline(true); sheet.setPadding(0, 0, 0, 0);
                ThemeDialogHelper.applyLowElevation(sheet, theme.dpF(10f), SkinVisuals.cardShadowColor(r, theme.dark));
            }
            applySheetLp(cardW, cardH, Gravity.CENTER);
            headerBar.setPadding(theme.dp(18), theme.dp(10), theme.dp(10), theme.dp(10));
            applyNavScrollLp(theme.dp(SkinPageMetrics.SETTINGS_RAIL_W_DP)); navScroll.setPadding(0, 0, 0, 0);
            navList.setBackground(null); navList.setPadding(theme.dp(8), theme.dp(8), theme.dp(8), theme.dp(8));
        } else {
            setBackgroundColor(theme.bg); setPadding(0, 0, 0, 0);
            sheet.setBackgroundColor(theme.bg); sheet.setClipToOutline(false); sheet.setElevation(0f);
            sheet.setPadding(insetL, Math.max(0, insetT - theme.dp(6)), insetR, insetB);
            applySheetLp(MP, MP, LayoutParams.UNSPECIFIED_GRAVITY);
            headerBar.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
            applyNavScrollLp(MP);
            navScroll.setPadding(theme.dp(14), theme.dp(12), theme.dp(14), theme.dp(24));
            PageShellKit.applyCardChrome(navList, theme, navCardBg, navCardHardBg, 12, 4);
        }
        syncModeVisibility(); syncHeaderTitle();
    }

    private void syncModeVisibility() {
        navScroll.setVisibility(wideMode || activeCat == null ? VISIBLE : GONE);
        railDivider.setVisibility(wideMode ? VISIBLE : GONE);
        paneHostView.setVisibility(wideMode || activeCat != null ? VISIBLE : GONE);
        backBtn.setVisibility(!wideMode && activeCat != null ? VISIBLE : GONE);
        closeBtn.setVisibility(VISIBLE);
    }

    private void syncHeaderTitle() {
        CatSpec sp = (!wideMode && activeCat != null) ? findSpec(activeCat) : null;
        titleView.setText(sp != null ? NativeTheme.t(sp.labelKey()) : NativeTheme.t("设置"));
    }

    private void syncNavRows() { for (NavRow nr : navRows.values()) syncNavRow(nr); }

    private void syncNavRow(NavRow nr) {
        SkinRules r = theme.tokens.rules; boolean active = wideMode && nr.spec.id().equals(activeCat);
        int fg = wideMode ? r.navItemTextColor(theme.tokens, active) : theme.fg;
        nr.rowBg.setColor(active ? r.navActiveFill(theme.tokens, true) : 0);
        nr.rowBg.setCornerRadius(theme.dpF(wideMode ? r.drawerStyle().navActiveCornerDp() : 0f));
        int pv = theme.dp(wideMode ? 9 : 13), ph = theme.dp(wideMode ? 10 : 4); nr.root.setPadding(ph, pv, ph, pv);
        boolean showStripe = active && r.drawerStyle().activeStripeDp() > 0;
        nr.stripe.setVisibility(showStripe ? VISIBLE : GONE); if (showStripe) nr.stripe.setBackgroundColor(theme.accent);
        ThemeIcons.applyTo(nr.icon, nr.spec.icon(), active ? fg : (wideMode ? theme.fgSub : theme.accent));
        nr.label.setText(NativeTheme.t(nr.spec.labelKey())); styleTv(nr.label, theme, wideMode ? 14f : 15f, active, fg);
        if (nr.badgeText.isEmpty()) nr.badge.setVisibility(GONE);
        else {
            nr.badge.setVisibility(VISIBLE); nr.badge.setText(nr.badgeText);
            nr.badgeBg.setColor(nr.badgeHighlight ? theme.accent : theme.tokens.bg3);
            nr.badgeBg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(999f)));
            nr.badge.setPadding(theme.dp(6), theme.dp(2), theme.dp(6), theme.dp(2));
            styleTv(nr.badge, theme, 11f, nr.badgeHighlight, nr.badgeHighlight ? theme.tokens.onAccent : theme.fgSub);
        }
        nr.chev.setVisibility(wideMode ? GONE : VISIBLE);
        if (!wideMode) ThemeIcons.applyTo(nr.chev, "ic_chev_right", theme.tokens.fg3Decor);
        if (nr.divider != null) { nr.divider.setVisibility(wideMode ? GONE : VISIBLE); nr.divider.setBackgroundColor(theme.divider); setDividerDim(nr.divider, false); }
    }

    private void setDividerDim(View d, boolean vertical) {
        ViewGroup.LayoutParams p = d.getLayoutParams();
        if (p != null) { if (vertical) p.width = theme.borderPx(1f); else p.height = theme.borderPx(1f); }
    }
    private void applySheetLp(int w, int h, int grav) {
        ViewGroup.LayoutParams cur = sheet.getLayoutParams();
        if (!(cur instanceof LayoutParams flp) || flp.width != w || flp.height != h || flp.gravity != grav) {
            sheet.setLayoutParams(grav == LayoutParams.UNSPECIFIED_GRAVITY ? new LayoutParams(w, h) : new LayoutParams(w, h, grav));
        }
    }
    private void applyNavScrollLp(int w) {
        ViewGroup.LayoutParams cur = navScroll.getLayoutParams();
        if (cur == null || cur.width != w || cur.height != MP) navScroll.setLayoutParams(new LinearLayout.LayoutParams(w, MP));
    }
    private int resolveWidth(int wPx) {
        if (wPx > 0) return wPx;
        return getWidth() > 0 ? getWidth() : (getParent() instanceof View pv && pv.getWidth() > 0 ? pv.getWidth() : getResources().getDisplayMetrics().widthPixels);
    }
    private int resolveHeight(int hPx) {
        if (hPx > 0) return hPx;
        return getHeight() > 0 ? getHeight() : (getParent() instanceof View pv && pv.getHeight() > 0 ? pv.getHeight() : getResources().getDisplayMetrics().heightPixels);
    }
    private boolean computeWide(int wPx) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = wPx > 0 ? wPx : (getParent() instanceof View pv && pv.getWidth() > 0 ? pv.getWidth() : dm.widthPixels);
        return w / Math.max(1f, theme.density) >= SkinPageMetrics.SETTINGS_BREAKPOINT_DP;
    }
    public static boolean isKnownCat(String id) { return id != null && findSpec(id) != null; }
    private static CatSpec findSpec(String id) { for (CatSpec s : CATS) if (s.id().equals(id)) return s; return null; }
    private ImageView makeIconBtn(Context ctx, String descKey, Runnable onClick) {
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(NativeTheme.t(descKey)); iv.setClickable(true); iv.setFocusable(true);
        iv.setStateListAnimator(null); int p = theme.dp(8); iv.setPadding(p, p, p, p); iv.setOnClickListener(v -> onClick.run()); return iv;
    }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p;
    }

    private final class HostProxy implements SettingsHost {
        @Override public void closeSettings() { NativeSettingsOverlay.this.close(); }
        @Override public void openPage(String page, String sub) { closeInternal(false); if (outerHost != null) outerHost.openPage(page, sub); }
        @Override public void openSession(String sid, String q) { closeInternal(false); if (outerHost != null) outerHost.openSession(sid, q); }
        @Override public void openTerminal(String cwd, String login) { closeInternal(false); if (outerHost != null) outerHost.openTerminal(cwd, login); }
        @Override public void openBrowser(String url) { closeInternal(false); if (outerHost != null) outerHost.openBrowser(url); }
        @Override public void openExternalUrl(String url) { if (outerHost != null) outerHost.openExternalUrl(url); }
        @Override public void editNavPins() { closeInternal(false); if (outerHost != null) outerHost.editNavPins(); }
        @Override public void onThemePreferenceChanged() { if (outerHost != null) outerHost.onThemePreferenceChanged(); }
        @Override public void onUiPrefChanged(String key, Object value) { if (outerHost != null) outerHost.onUiPrefChanged(key, value); }
        @Override public void onProfileChanged(String profileJson) { if (outerHost != null) outerHost.onProfileChanged(profileJson); }
        @Override public void onLanguageChanged(String lang) { if (outerHost != null) outerHost.onLanguageChanged(lang); }
        @Override public void onDataMutated(String apiPath) { if (outerHost != null) outerHost.onDataMutated(apiPath); }
        @Override public void pickFiles(String mime, boolean mult, Consumer<Uri[]> cb) { if (outerHost != null) outerHost.pickFiles(mime, mult, cb); }
        @Override public void requestPickDevkit() { if (outerHost != null) outerHost.requestPickDevkit(); }
        @Override public void requestUninstall(String item) { if (outerHost != null) outerHost.requestUninstall(item); }
        @Override public void saveAsBytes(byte[] data, String name, String mime) { if (outerHost != null) outerHost.saveAsBytes(data, name, mime); }
        @Override public void toast(String message) { if (outerHost != null) outerHost.toast(message); }
        @Override public void copyText(String label, String text) { if (outerHost != null) outerHost.copyText(label, text); }
        @Override public int currentVisitToken() { return visitToken.get(); }
        @Override public boolean isCatVisible(String catId, int visit) { return !destroyed && opened && !paused && catId != null && catId.equals(activeCat) && visit == visitToken.get(); }
        @Override public void updateCategoryBadge(String catId, String text, boolean hl) { NativeSettingsOverlay.this.updateCategoryBadge(catId, text, hl); if (outerHost != null) outerHost.updateCategoryBadge(catId, text, hl); }
        @Override public void switchCategory(String catId) { selectCategory(catId, false, false); }
    }
}
