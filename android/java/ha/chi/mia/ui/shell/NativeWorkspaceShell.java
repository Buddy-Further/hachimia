package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.widgets.CodeBlockView;
import ha.chi.mia.ui.widgets.ParagraphTextView;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.TableBlockView;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

/**
 * P2 响应式双栏纯原生工作台宿主（0 WebView，≤ 330 行；容器/分隔条/遮罩接线拆入 NativeWorkspaceDrawerHost）：
 * - 大平板横屏（>= 840dp）：左侧常驻可拖拽调宽抽屉 + 唯一边线分割条；
 * - 窄屏 / 自由浮窗（< 840dp）：onMeasure 前置尺寸同步 + 延后 reparent，杜绝小窗白屏；
 * - 浮层抽屉开启时在 API 31+ 对 mainRow 启用零动画柔和模糊。
 */
public final class NativeWorkspaceShell extends FrameLayout {
    private static final int WIDE_BREAKPOINT_DP = 840;
    private static final int MIN_CHAT_DP = 340;

    /** 系统 TRIM_MEMORY_RUNNING_CRITICAL / COMPLETE 时主动释放静态富文本、高亮、表格与图标缓存。 */
    public static void trimUiCaches() {
        RichTextFormatter.clearCacheForTest();
        ParagraphTextView.clearRenderCache();
        CodeBlockView.clearCache();
        TableBlockView.clearCache();
        ToolStepContentFormatter.clearCache();
        ThemeIcons.clearCache();
    }

    private final Activity act;
    private NativeTheme theme;

    private final LinearLayout mainRow;
    private final NativeWorkspaceDrawerHost drawerHost;
    private final LinearLayout chatColumn;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final SessionDrawerView drawerView;
    private final NativeWorkspaceController controller;

    private boolean wideMode;
    private boolean dockedDrawerOpen = true;
    private boolean overlayDrawerOpen;
    private boolean lastSyncedDockedVisible;
    private boolean placementInit;
    private boolean inMeasure;
    private boolean destroyed;
    private int drawerWidthDp;
    private int sysL, sysT, sysR, sysB;
    private final Runnable deferredOverlayBlur = this::applyDeferredOverlayBlur;

    private void applyDeferredOverlayBlur() {
        if (!destroyed && !wideMode && overlayDrawerOpen) {
            ShellLayoutHelper.applyDrawerBlur(mainRow, true, theme.dpF(2.5f));
        }
    }

    public NativeWorkspaceShell(Activity act) {
        super(act);
        this.act = act;
        this.theme = NativeTheme.defaultTheme(act);
        this.drawerWidthDp = ShellLayoutHelper.resolveInitialDrawerWidthDp(act, theme);

        mainRow = new LinearLayout(act);
        mainRow.setOrientation(LinearLayout.HORIZONTAL);
        addView(mainRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        drawerHost = new NativeWorkspaceDrawerHost(act, theme, drawerWidthDp);
        drawerHost.attachDockedChrome(mainRow, theme, drawerWidthDp);

        chatColumn = new LinearLayout(act);
        chatColumn.setOrientation(LinearLayout.VERTICAL);
        mainRow.addView(chatColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        final NativeWorkspaceController[] ctrlRef = new NativeWorkspaceController[1];

        chatView = new NativeChatView(act, theme, this::toggleDrawer);
        chatColumn.addView(chatView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        composerView = new ComposerView(act, theme, new ComposerDelegateProxy(ctrlRef));
        chatColumn.addView(composerView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        drawerView = new SessionDrawerView(act, theme, NativeHostBridge.appLabel(), ShellLayoutHelper.drawerProxy(ctrlRef));
        drawerView.setChromeActions(this::toggleDrawer, chatView::openThemeDialog);

        drawerHost.attachOverlays(this, act, theme, this::closeOverlayDrawer, new NativeWorkspaceDrawerHost.SplitterHost() {
            @Override public boolean isWideAndDockedOpen() { return wideMode && dockedDrawerOpen; }
            @Override public NativeTheme theme() { return theme; }
            @Override public int drawerWidthDp() { return drawerWidthDp; }
            @Override public void onDoubleTapResetWidth() {
                drawerWidthDp = ThemePrefs.DEFAULT_DRAWER_W_DP;
                ThemePrefs.saveDrawerWidthDp(act, drawerWidthDp);
                applyDrawerWidthLayout(true);
            }
            @Override public void onDragDrawerWidth(int candidateDp) {
                drawerWidthDp = clampDrawerDpForContainer(candidateDp);
                applyDrawerWidthLayout(true);
            }
            @Override public void onCommitDrawerWidth() { ThemePrefs.saveDrawerWidthDp(act, drawerWidthDp); }
        });

        controller = new NativeWorkspaceController(act, drawerView, chatView, composerView, this::closeOverlayDrawer);
        ctrlRef[0] = controller;

        applyShellTheme(theme);
        chatView.setHostDelegate(new NativeChatView.HostDelegate() {
            @Override public void onThemeChanged(NativeTheme nextTheme) {
                applyShellTheme(nextTheme);
                composerView.applyTheme(nextTheme);
                if (wideMode || overlayDrawerOpen) {
                    drawerView.applyTheme(nextTheme);
                } else {
                    post(() -> { if (!destroyed) drawerView.applyTheme(theme); });
                }
            }
            @Override public void onBlockAction(String action, String blockId, String payload) {
                controller.onBlockActionFromShell(action, blockId, payload);
            }
            @Override public ha.chi.mia.ui.model.LiveStatusModels.PendingPermInfo getPendingPerm(String permId) {
                return controller.findPendingPermPublic(permId);
            }
            @Override public void onNewChat() { controller.onSwitchToNewChat(); }
            @Override public ha.chi.mia.ui.model.ComposerModels.QuotaBrief getQuotaBrief() {
                return controller.quotaBrief();
            }
        });

        int initW = act.getResources().getDisplayMetrics().widthPixels;
        wideMode = ShellLayoutHelper.isWideWindowPx(initW, theme.dp(WIDE_BREAKPOINT_DP));
        syncDrawerPlacement();
        NativeKeyboardHelper.attach(act, this, this::onSystemInsets, new NativeKeyboardHelper.ImeAnimationDelegate() {
            @Override public int computeListLiftPx(int startLift, int endLift) {
                return chatView.computeImeListLiftPx(startLift, endLift);
            }
            @Override public void onImeTranslation(float composerTy, float listTy) {
                if (composerView.getTranslationY() != composerTy) composerView.setTranslationY(composerTy);
                chatView.setImeTranslationY(composerTy, listTy);
            }
        });
        controller.boot();
        if (NativeTheme.isDevBuild()) {
            postDelayed(() -> { if (!destroyed) ChaosConsoleUi.checkCrashWalOnStart(act, theme); }, 600L);
        }
    }

    private int clampDrawerDpForContainer(int candidateDp) {
        int totalPx = getWidth() > 0 ? getWidth() : act.getResources().getDisplayMetrics().widthPixels;
        return ShellLayoutHelper.clampDrawerDp(totalPx, theme.density, MIN_CHAT_DP, candidateDp);
    }

    private void applyDrawerWidthLayout(boolean requestLayoutOnChange) {
        int totalPx = getWidth() > 0 ? getWidth() : act.getResources().getDisplayMetrics().widthPixels;
        applyDrawerWidthsForWidth(totalPx, requestLayoutOnChange);
    }

    private void applyDrawerWidthsForWidth(int totalPx, boolean requestLayoutOnChange) {
        int dockedW = ShellLayoutHelper.dockedDrawerWidthPx(
            totalPx, theme.dp(ThemePrefs.MIN_DRAWER_W_DP), theme.dp(MIN_CHAT_DP),
            theme.dp(ThemePrefs.MAX_DRAWER_W_DP), theme.dp(drawerWidthDp));
        if (drawerHost.dockedDrawerSlot.getLayoutParams() instanceof LinearLayout.LayoutParams dlp && dlp.width != dockedW) {
            dlp.width = dockedW;
            if (requestLayoutOnChange) drawerHost.dockedDrawerSlot.setLayoutParams(dlp);
        }
        int overlayW = ShellLayoutHelper.drawerWidthPx(totalPx, theme.density, theme.dp(drawerWidthDp));
        if (drawerHost.overlayDrawerSlot.getLayoutParams() instanceof LayoutParams olp && olp.width != overlayW) {
            olp.width = overlayW;
            if (requestLayoutOnChange) drawerHost.overlayDrawerSlot.setLayoutParams(olp);
        }
        if (drawerHost.splitterHandle.getLayoutParams() instanceof LayoutParams slp) {
            int startMargin = Math.max(0, dockedW - theme.dp(NativeWorkspaceDrawerHost.SPLIT_HIT_DP / 2f));
            if (slp.getMarginStart() != startMargin) {
                slp.setMarginStart(startMargin);
                if (requestLayoutOnChange) drawerHost.splitterHandle.setLayoutParams(slp);
            }
        }
    }

    private void onSystemInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == sysL && nt == sysT && nr == sysR && nb == sysB) return;
        sysL = nl; sysT = nt; sysR = nr; sysB = nb;
        dispatchSplitInsets();
    }

    private void dispatchSplitInsets() {
        boolean dockedVisible = wideMode && dockedDrawerOpen;
        int chatLeft = dockedVisible ? 0 : sysL;
        drawerView.applySystemInsets(sysL, sysT, 0, sysB);
        chatView.applySystemInsets(chatLeft, sysT, sysR, 0, inMeasure);
        composerView.applySystemInsets(chatLeft, sysR, sysB);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        inMeasure = true;
        try {
            int mode = MeasureSpec.getMode(widthMeasureSpec);
            int size = MeasureSpec.getSize(widthMeasureSpec);
            if (mode != MeasureSpec.UNSPECIFIED && size > 0) {
                preMeasureForWidth(size);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        } finally {
            inMeasure = false;
        }
    }

    private void preMeasureForWidth(int widthPx) {
        boolean nextWide = ShellLayoutHelper.isWideWindowPx(widthPx, theme.dp(WIDE_BREAKPOINT_DP));
        boolean wideChanged = nextWide != wideMode;
        wideMode = nextWide;
        if (wideMode && overlayDrawerOpen) {
            overlayDrawerOpen = false;
            removeCallbacks(deferredOverlayBlur);
            chatView.setOverlayCovered(false);
            ShellLayoutHelper.applyDrawerBlur(mainRow, false, 0f);
        }
        boolean dockedVisible = wideMode && dockedDrawerOpen;
        drawerHost.updateVisibility(dockedVisible, !wideMode && overlayDrawerOpen, theme);
        applyDrawerWidthsForWidth(widthPx, false);
        NativeChatChrome.setDockedForHost(chatView, dockedVisible);
        int chatLeft = dockedVisible ? 0 : sysL;
        chatView.applySystemInsets(chatLeft, sysT, sysR, 0, true);
        if (wideChanged || drawerHost.needsDrawerReparent(drawerView, wideMode, dockedDrawerOpen, overlayDrawerOpen)) {
            schedulePlacementSync();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw) schedulePlacementSync();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        onHostConfigChanged();
    }

    public void onHostResume() {
        onHostConfigChanged();
        controller.onHostResume();
    }

    public void onHostConfigChanged() {
        int w = getWidth() > 0 ? getWidth() : act.getResources().getDisplayMetrics().widthPixels;
        if (w > 0) {
            wideMode = ShellLayoutHelper.isWideWindowPx(w, theme.dp(WIDE_BREAKPOINT_DP));
            if (wideMode && overlayDrawerOpen) {
                overlayDrawerOpen = false;
                removeCallbacks(deferredOverlayBlur);
                chatView.setOverlayCovered(false);
                ShellLayoutHelper.applyDrawerBlur(mainRow, false, 0f);
            }
            applyDrawerWidthsForWidth(w, true);
            schedulePlacementSync();
        }
        requestApplyInsets();
        requestLayout();
    }

    public boolean onActivityResult(int req, int res, Intent data) { return controller.onActivityResult(req, res, data); }

    public boolean onBackPressed() {
        if (composerView.dismissOverlaysIfOpen()) return true;
        if (!wideMode && overlayDrawerOpen) { closeOverlayDrawer(); return true; }
        return false;
    }

    public void destroy() {
        destroyed = true;
        removeCallbacks(deferredOverlayBlur);
        chatView.setOverlayCovered(false);
        ShellLayoutHelper.applyDrawerBlur(mainRow, false, 0f);
        controller.destroy();
        composerView.destroy();
        drawerView.destroy();
        chatView.destroy();
    }

    private void toggleDrawer() {
        if (wideMode) {
            dockedDrawerOpen = !dockedDrawerOpen;
            syncDrawerPlacement();
        } else if (overlayDrawerOpen) {
            closeOverlayDrawer();
        } else {
            openOverlayDrawer();
        }
    }

    private void openOverlayDrawer() {
        if (wideMode) return;
        overlayDrawerOpen = true;
        chatView.setOverlayCovered(true);
        syncDrawerPlacement();
        removeCallbacks(deferredOverlayBlur);
        if (UiMotion.enabled()) {
            // 抽屉 220ms 滑入期间不与全屏 RenderEffect 争抢 GPU，落位后再施柔和 2.5dp 毛玻璃
            postDelayed(deferredOverlayBlur, 225L);
        } else {
            ShellLayoutHelper.applyDrawerBlur(mainRow, true, theme.dpF(2.5f));
        }
    }

    private void closeOverlayDrawer() {
        if (!overlayDrawerOpen && drawerView.getParent() != drawerHost.overlayDrawerSlot) return;
        overlayDrawerOpen = false;
        removeCallbacks(deferredOverlayBlur);
        chatView.setOverlayCovered(false);
        ShellLayoutHelper.applyDrawerBlur(mainRow, false, 0f);
        syncDrawerPlacement();
    }

    private void schedulePlacementSync() {
        drawerHost.schedulePlacementSync(this, destroyed, () -> {
            if (!destroyed) syncDrawerPlacement();
        });
    }

    private void syncDrawerPlacement() {
        boolean dockedVisible = wideMode && dockedDrawerOpen;
        drawerHost.syncDrawerPlacement(drawerView, wideMode, dockedDrawerOpen, overlayDrawerOpen, theme);
        if (!(!wideMode && overlayDrawerOpen)) {
            removeCallbacks(deferredOverlayBlur);
            chatView.setOverlayCovered(false);
            ShellLayoutHelper.applyDrawerBlur(mainRow, false, 0f);
        }
        applyDrawerWidthLayout(true);
        NativeChatChrome.setDockedForHost(chatView, dockedVisible);
        if (!placementInit || dockedVisible != lastSyncedDockedVisible) {
            placementInit = true;
            lastSyncedDockedVisible = dockedVisible;
            dispatchSplitInsets();
        }
    }

    private void applyShellTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        setBackgroundColor(theme.bg);
        drawerHost.applyTheme(theme, wideMode, dockedDrawerOpen);
        applyDrawerWidthLayout(true);
    }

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
        @Override public void onNewSession() { if (c() != null) c().onNewSession(); }
        @Override public void onOpenCapabilities() { if (c() != null) c().onOpenCapabilities(); }
        @Override public void onPreviewAttachment(ha.chi.mia.ui.model.ComposerModels.AttachmentItem att) { if (c() != null) c().onPreviewAttachment(att); }
        @Override public void onTakeScreenshotDelayed(int delaySec) { if (c() != null) c().onTakeScreenshotDelayed(delaySec); }
    }
}
