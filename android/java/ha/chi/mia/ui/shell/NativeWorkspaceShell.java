package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.theme.NativeTheme;

/**
 * P2 响应式双栏纯原生工作台宿主（0 WebView）：
 * - 大平板横屏（宽度 >= 840dp）：左侧常驻可折叠 300dp 原生会话抽屉 + 1dp 分割线 + 右侧聊天与原生输入区；
 * - 窄屏 / 竖屏分屏（< 840dp）：全宽聊天输入区 + 左侧滑出抽屉遮罩；
 * - 接入 NativeKeyboardHelper（API >= 30 SOFT_INPUT_ADJUST_NOTHING + WindowInsetsAnimation 144Hz 顺滑顶起）。
 */
public final class NativeWorkspaceShell extends FrameLayout {
    private static final int WIDE_BREAKPOINT_DP = 840;
    private static final int DRAWER_WIDTH_DP = 304;

    private final Activity act;
    private NativeTheme theme;

    private final LinearLayout mainRow;
    private final FrameLayout dockedDrawerSlot;
    private final View drawerDivider;
    private final LinearLayout chatColumn;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final SessionDrawerView drawerView;
    private final FrameLayout overlayLayer;
    private final View scrimView;
    private final FrameLayout overlayDrawerSlot;
    private final NativeWorkspaceController controller;

    private boolean wideMode;
    private boolean dockedDrawerOpen = true;
    private boolean overlayDrawerOpen;
    private int sysL, sysT, sysR, sysB;

    public NativeWorkspaceShell(Activity act) {
        super(act);
        this.act = act;
        this.theme = NativeTheme.defaultTheme(act);

        mainRow = new LinearLayout(act);
        mainRow.setOrientation(LinearLayout.HORIZONTAL);
        addView(mainRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        dockedDrawerSlot = new FrameLayout(act);
        mainRow.addView(dockedDrawerSlot, new LinearLayout.LayoutParams(
            theme.dp(DRAWER_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));

        drawerDivider = new View(act);
        mainRow.addView(drawerDivider, new LinearLayout.LayoutParams(
            Math.max(1, theme.dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));

        chatColumn = new LinearLayout(act);
        chatColumn.setOrientation(LinearLayout.VERTICAL);
        mainRow.addView(chatColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // 延迟持有 controller 回调（先装配视图树，再挂 controller）
        final NativeWorkspaceController[] ctrlRef = new NativeWorkspaceController[1];

        chatView = new NativeChatView(act, this::toggleDrawer);
        chatColumn.addView(chatView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        composerView = new ComposerView(act, theme, new ComposerDelegateProxy(ctrlRef));
        chatColumn.addView(composerView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        drawerView = new SessionDrawerView(act, theme, NativeHostBridge.appLabel(), new DrawerDelegateProxy(ctrlRef));
        drawerView.setChromeActions(this::toggleDrawer, chatView::openThemeDialog);

        overlayLayer = new FrameLayout(act);
        overlayLayer.setVisibility(GONE);
        addView(overlayLayer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        scrimView = new View(act);
        scrimView.setBackgroundColor(Color.argb(120, 0, 0, 0));
        scrimView.setOnClickListener(v -> closeOverlayDrawer());
        overlayLayer.addView(scrimView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        overlayDrawerSlot = new FrameLayout(act);
        overlayDrawerSlot.setElevation(theme.dpF(8));
        LayoutParams olp = new LayoutParams(theme.dp(DRAWER_WIDTH_DP), LayoutParams.MATCH_PARENT, Gravity.START);
        overlayLayer.addView(overlayDrawerSlot, olp);

        controller = new NativeWorkspaceController(act, drawerView, chatView, composerView, this::closeOverlayDrawer);
        ctrlRef[0] = controller;

        applyShellTheme(theme);
        chatView.setHostDelegate(new NativeChatView.HostDelegate() {
            @Override public void onThemeChanged(NativeTheme nextTheme) {
                applyShellTheme(nextTheme);
                drawerView.applyTheme(nextTheme);
                composerView.applyTheme(nextTheme);
            }
            @Override public void onBlockAction(String action, String blockId, String payload) {
                handleBlockActionViaController(action, blockId, payload);
            }
            @Override public ha.chi.mia.ui.model.LiveStatusModels.PendingPermInfo getPendingPerm(String permId) {
                return findPermViaController(permId);
            }
            @Override public void onNewChat() {
                controller.onSwitchToNewChat();
            }
            @Override public ha.chi.mia.ui.model.ComposerModels.QuotaBrief getQuotaBrief() {
                return controller.quotaBrief();
            }
        });

        updateLayoutForWidth(act.getResources().getDisplayMetrics().widthPixels);
        NativeKeyboardHelper.attach(act, this, this::onSystemInsets);
        controller.boot();
    }

    private void onSystemInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == sysL && nt == sysT && nr == sysR && nb == sysB) return;
        sysL = nl;
        sysT = nt;
        sysR = nr;
        sysB = nb;
        dispatchSplitInsets();
    }

    private void dispatchSplitInsets() {
        boolean dockedVisible = wideMode && dockedDrawerOpen;
        int chatLeft = dockedVisible ? 0 : sysL;
        drawerView.applySystemInsets(sysL, sysT, 0, sysB);
        chatView.applySystemInsets(chatLeft, sysT, sysR, 0);
        composerView.applySystemInsets(chatLeft, sysR, sysB);
    }

    private void handleBlockActionViaController(String action, String blockId, String payload) {
        controller.onBlockActionFromShell(action, blockId, payload);
    }

    private ha.chi.mia.ui.model.LiveStatusModels.PendingPermInfo findPermViaController(String permId) {
        return controller.findPendingPermPublic(permId);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw) updateLayoutForWidth(w);
    }

    public void onHostResume() {
        controller.onHostResume();
    }

    public void onHostConfigChanged() {
        updateLayoutForWidth(getWidth() > 0 ? getWidth() : act.getResources().getDisplayMetrics().widthPixels);
    }

    public boolean onActivityResult(int req, int res, Intent data) {
        return controller.onActivityResult(req, res, data);
    }

    public boolean onBackPressed() {
        if (composerView.dismissOverlaysIfOpen()) return true;
        if (!wideMode && overlayDrawerOpen) {
            closeOverlayDrawer();
            return true;
        }
        return false;
    }

    public void destroy() {
        controller.destroy();
        composerView.destroy();
        drawerView.destroy();
        chatView.destroy();
    }

    private void toggleDrawer() {
        if (wideMode) {
            dockedDrawerOpen = !dockedDrawerOpen;
            syncDrawerPlacement();
        } else {
            if (overlayDrawerOpen) closeOverlayDrawer();
            else openOverlayDrawer();
        }
    }

    private void openOverlayDrawer() {
        if (wideMode) return;
        overlayDrawerOpen = true;
        syncDrawerPlacement();
    }

    private void closeOverlayDrawer() {
        if (!overlayDrawerOpen) return;
        overlayDrawerOpen = false;
        syncDrawerPlacement();
    }

    private void updateLayoutForWidth(int widthPx) {
        float dpWidth = widthPx / Math.max(1f, theme.density);
        boolean nextWide = dpWidth >= WIDE_BREAKPOINT_DP;
        if (nextWide != wideMode || drawerView.getParent() == null) {
            wideMode = nextWide;
            if (wideMode) overlayDrawerOpen = false;
            syncDrawerPlacement();
        }
    }

    private void syncDrawerPlacement() {
        detachDrawerFromParent();
        if (wideMode) {
            overlayLayer.setVisibility(GONE);
            if (dockedDrawerOpen) {
                dockedDrawerSlot.addView(drawerView, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                dockedDrawerSlot.setVisibility(VISIBLE);
                drawerDivider.setVisibility(theme.tokens.hasHairline ? VISIBLE : GONE);
            } else {
                dockedDrawerSlot.setVisibility(GONE);
                drawerDivider.setVisibility(GONE);
            }
        } else {
            dockedDrawerSlot.setVisibility(GONE);
            drawerDivider.setVisibility(GONE);
            if (overlayDrawerOpen) {
                overlayDrawerSlot.addView(drawerView, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                overlayLayer.setVisibility(VISIBLE);
            } else {
                overlayLayer.setVisibility(GONE);
            }
        }
        dispatchSplitInsets();
    }

    private void detachDrawerFromParent() {
        if (drawerView.getParent() instanceof ViewGroup vg) {
            vg.removeView(drawerView);
        }
    }

    private void applyShellTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        setBackgroundColor(theme.bg);
        if (!theme.tokens.hasHairline) {
            drawerDivider.setVisibility(GONE);
        } else {
            boolean gc = "goucheng".equals(theme.skin);
            int divW = gc ? theme.dp(2) : Math.max(1, Math.round(theme.dpF(0.5f)));
            ViewGroup.LayoutParams dlp = drawerDivider.getLayoutParams();
            if (dlp != null && dlp.width != divW) {
                dlp.width = divW;
                drawerDivider.setLayoutParams(dlp);
            }
            drawerDivider.setBackgroundColor(gc ? theme.fg : theme.tokens.borderSubtle);
            drawerDivider.setVisibility(wideMode && dockedDrawerOpen ? VISIBLE : GONE);
        }
    }

    /** 轻量代理：避免构造顺序循环，零额外状态。 */
    private static final class ComposerDelegateProxy implements ha.chi.mia.ui.composer.ComposerCallbacks {
        private final NativeWorkspaceController[] ref;
        ComposerDelegateProxy(NativeWorkspaceController[] ref) { this.ref = ref; }
        private NativeWorkspaceController c() { return ref[0]; }
        @Override public void onSendMessage(String t, java.util.List<ha.chi.mia.ui.model.ComposerModels.AttachmentItem> a, String i, String m) { if (c() != null) c().onSendMessage(t, a, i, m); }
        @Override public void onAbortRun() { if (c() != null) c().onAbortRun(); }
        @Override public void onPickFiles() { if (c() != null) c().onPickFiles(); }
        @Override public void onTakePhoto() { if (c() != null) c().onTakePhoto(); }
        @Override public void onTakeScreenshot() { if (c() != null) c().onTakeScreenshot(); }
        @Override public void onQuickAllowPerm(String p) { if (c() != null) c().onQuickAllowPerm(p); }
        @Override public void onBatchAllowPerms(java.util.List<String> ps) { if (c() != null) c().onBatchAllowPerms(ps); }
        @Override public void onJumpToPerm(String p) { if (c() != null) c().onJumpToPerm(p); }
        @Override public void onStopBgTask(String t) { if (c() != null) c().onStopBgTask(t); }
        @Override public void onQueuePromote(String q) { if (c() != null) c().onQueuePromote(q); }
        @Override public void onQueueRemove(String q) { if (c() != null) c().onQueueRemove(q); }
        @Override public void onQueueClear(java.util.List<String> qs) { if (c() != null) c().onQueueClear(qs); }
        @Override public void onInterruptedContinue(ha.chi.mia.ui.model.LiveStatusModels.InterruptedRun r) { if (c() != null) c().onInterruptedContinue(r); }
        @Override public void onInterruptedResend(ha.chi.mia.ui.model.LiveStatusModels.InterruptedRun r) { if (c() != null) c().onInterruptedResend(r); }
        @Override public void onInterruptedDismiss(String id) { if (c() != null) c().onInterruptedDismiss(id); }
        @Override public void onChangePermMode(String m) { if (c() != null) c().onChangePermMode(m); }
        @Override public void onLoadModelsCatalog(String b, java.util.function.Consumer<ha.chi.mia.ui.model.ComposerModels.ModelsCatalog> cb) { if (c() != null) c().onLoadModelsCatalog(b, cb); }
        @Override public void onSelectSessionModel(String p, String m, String e, boolean r) { if (c() != null) c().onSelectSessionModel(p, m, e, r); }
        @Override public void onQuerySlashCommands(java.util.function.Consumer<java.util.List<ha.chi.mia.ui.model.ComposerModels.SlashCommandItem>> cb) { if (c() != null) c().onQuerySlashCommands(cb); }
        @Override public void onQueryFiles(String d, String q, java.util.function.Consumer<ha.chi.mia.ui.model.ComposerCodec.FilesPage> cb) { if (c() != null) c().onQueryFiles(d, q, cb); }
        @Override public void onOpenQuotaHint() { if (c() != null) c().onOpenQuotaHint(); }
    }

    private static final class DrawerDelegateProxy implements ha.chi.mia.ui.drawer.DrawerCallbacks {
        private final NativeWorkspaceController[] ref;
        DrawerDelegateProxy(NativeWorkspaceController[] ref) { this.ref = ref; }
        private ha.chi.mia.ui.drawer.DrawerCallbacks d() { return ref[0] == null ? null : ref[0].drawerCallbacks(); }
        @Override public void onNewChat() { if (d() != null) d().onNewChat(); }
        @Override public void onSelectSession(ha.chi.mia.ui.model.SessionSummary s, String q) { if (d() != null) d().onSelectSession(s, q); }
        @Override public void onRefreshSessions() { if (d() != null) d().onRefreshSessions(); }
        @Override public void onLoadMoreSessions() { if (d() != null) d().onLoadMoreSessions(); }
        @Override public void onSearchSessions(String q) { if (d() != null) d().onSearchSessions(q); }
        @Override public void onPinSession(ha.chi.mia.ui.model.SessionSummary s, boolean p) { if (d() != null) d().onPinSession(s, p); }
        @Override public void onRenameSession(ha.chi.mia.ui.model.SessionSummary s, String n) { if (d() != null) d().onRenameSession(s, n); }
        @Override public void onSetMiscSession(ha.chi.mia.ui.model.SessionSummary s, boolean m) { if (d() != null) d().onSetMiscSession(s, m); }
        @Override public void onTrashSession(ha.chi.mia.ui.model.SessionSummary s) { if (d() != null) d().onTrashSession(s); }
        @Override public void onClearMiscSessions(java.util.List<String> ids) { if (d() != null) d().onClearMiscSessions(ids); }
        @Override public void onLoadTrash() { if (d() != null) d().onLoadTrash(); }
        @Override public void onRestoreTrash(String id) { if (d() != null) d().onRestoreTrash(id); }
        @Override public void onPurgeTrash(String id) { if (d() != null) d().onPurgeTrash(id); }
        @Override public void onEmptyTrash() { if (d() != null) d().onEmptyTrash(); }
        @Override public void onLoadBookmarks() { if (d() != null) d().onLoadBookmarks(); }
        @Override public void onOpenBookmark(ha.chi.mia.ui.model.DrawerModels.BookmarkItem b) { if (d() != null) d().onOpenBookmark(b); }
        @Override public void onDeleteBookmark(String id) { if (d() != null) d().onDeleteBookmark(id); }
    }
}
