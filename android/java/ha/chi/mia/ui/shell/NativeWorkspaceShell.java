package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.files.WorkspaceFilesController;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.net.WorkspaceFileClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.web.TerminalPane;
import ha.chi.mia.ui.widgets.CodeBlockView;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.TableBlockView;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

/** P3 原生工作台总装配：管理面板与输入，实际三栏几何由 WorkspaceColumns 处理。 */
public final class NativeWorkspaceShell extends FrameLayout {

    /** 系统 TRIM_MEMORY_RUNNING_CRITICAL / COMPLETE 时主动释放静态富文本、高亮、表格与图标缓存。 */
    public static void trimUiCaches() {
        RichTextFormatter.clearCacheForTest();
        CodeBlockView.clearCache();
        TableBlockView.clearCache();
        ToolStepContentFormatter.clearCache();
        ThemeIcons.clearCache();
    }

    private final Activity act;
    private NativeTheme theme;

    private final WorkspaceColumns columns;
    private final NativeWorkspaceDrawerHost drawerHost;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final SessionDrawerView drawerView;
    private final WorkspaceFilesController files;
    private final NativeWorkspaceTools tools;
    private final NativeSettingsEntry settings;
    private final NativeWorkspaceController controller;
    private final Runnable unsubscribeFolder;

    private TerminalPane terminal;
    private boolean dockedDrawerOpen = true;
    private boolean overlayDrawerOpen, inMeasure, destroyed;
    private int sysL, sysT, sysR, sysB;
    private WorkspaceGeometry.Plan observedPlan;
    private final Runnable deferredOverlayBlur = this::applyDeferredOverlayBlur;

    private void applyDeferredOverlayBlur() {
        if (!destroyed && overlayDrawerOpen) {
            ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), true, theme.dpF(2.5f));
        }
    }

    public NativeWorkspaceShell(Activity act) {
        super(act);
        this.act = act;
        this.theme = NativeTheme.defaultTheme(act);
        drawerHost = new NativeWorkspaceDrawerHost(act, this::closeOverlayDrawer);
        LinearLayout chatColumn = new LinearLayout(act);
        chatColumn.setOrientation(LinearLayout.VERTICAL);

        final NativeWorkspaceController[] ctrlRef = new NativeWorkspaceController[1];

        chatView = new NativeChatView(act, theme, this::toggleDrawer);
        chatColumn.addView(chatView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        composerView = new ComposerView(act, theme, new ComposerDelegateProxy(ctrlRef));
        chatColumn.addView(composerView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        drawerView = new SessionDrawerView(act, theme, NativeHostBridge.appLabel(), ShellLayoutHelper.drawerProxy(ctrlRef));
        drawerView.setChromeActions(this::toggleDrawer, chatView::openThemeDialog);

        WorkspaceFileClient fileClient = new WorkspaceFileClient(act);
        files = new WorkspaceFilesController(act, theme, new WorkspaceFilesController.Source() {
            @Override public WorkspaceFiles.Directory list(String path) throws java.io.IOException {
                return fileClient.list(path);
            }
            @Override public WorkspaceFiles.Document file(String path) throws java.io.IOException {
                return fileClient.file(path);
            }
            @Override public WorkspaceFiles.Document diff(String path) throws java.io.IOException {
                return fileClient.diff(path);
            }
        }, () -> setFilesOpen(false));
        columns = new WorkspaceColumns(act, theme, drawerHost.dockedDrawerSlot, chatColumn, files.view(),
            drawerHost.overlayLayer, this::onColumnsMeasured);
        addView(columns, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        unsubscribeFolder = chatView.controller().store().select(ChatState::cwd, files::setWorkingDirectory);
        chatView.setFilesAction(this::toggleFiles);
        if (NativeHostBridge.bridgeOnly()) {
            chatView.setTerminalAction(this::showTerminal);
            tools = new NativeWorkspaceTools(act, theme, columns, files, composerView,
                () -> chatView.controller().store().getState(), this::prepareTool, this::revealFiles);
            chatView.setToolMenuAction(tools::menu);
        } else tools = null;

        controller = new NativeWorkspaceController(act, drawerView, chatView, composerView, this::closeOverlayDrawer, tools);
        settings = tools == null ? null : new NativeSettingsEntry(act, chatView, controller, tools, this::prepareSettings);
        if (settings != null) drawerView.setAccountActions(settings.actions());
        ctrlRef[0] = controller;

        applyShellTheme(theme);
        chatView.setHostDelegate(new NativeChatView.HostDelegate() {
            @Override public void onThemeChanged(NativeTheme nextTheme) {
                applyShellTheme(nextTheme);
                composerView.applyTheme(nextTheme);
                if ((observedPlan != null && observedPlan.drawerDocked()) || overlayDrawerOpen) {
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
            @Override public boolean onOpenToolLink(NativeChatView.LinkAction link) { return tools != null && tools.openLink(link); }
            @Override public ha.chi.mia.ui.model.ComposerModels.QuotaBrief getQuotaBrief() {
                return controller.quotaBrief();
            }
        });

        drawerHost.syncDrawerPlacement(drawerView, true, false);
        NativeKeyboardHelper.attach(act, this, this::onSystemInsets, new NativeKeyboardHelper.ImeAnimationDelegate() {
            private int protectedBelowChat;
            @Override public int computeListLiftPx(int startLift, int endLift) {
                protectedBelowChat = Math.max(0, columns.spaceBelowChat() - Math.min(startLift, endLift));
                return chatView.computeImeListLiftPx(startLift, endLift);
            }
            @Override public void onImeTranslation(float composerTy, float listTy) {
                if (composerTy < 0f && protectedBelowChat > 0) {
                    float delta = Math.max(0f, -composerTy - protectedBelowChat);
                    listTy *= delta / -composerTy;
                    composerTy = -delta;
                }
                if (composerView.getTranslationY() != composerTy) composerView.setTranslationY(composerTy);
                chatView.setImeTranslationY(composerTy, listTy);
            }
        });
        controller.boot();
        if (NativeTheme.isDevBuild()) {
            postDelayed(() -> { if (!destroyed) ChaosConsoleUi.checkCrashWalOnStart(act, theme); }, 600L);
        }
    }

    private void onSystemInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == sysL && nt == sysT && nr == sysR && nb == sysB) return;
        sysL = nl; sysT = nt; sysR = nr; sysB = nb;
        if (observedPlan != null) dispatchSplitInsets();
    }

    private void dispatchSplitInsets() {
        WorkspaceGeometry.Plan plan = observedPlan;
        boolean rtl = columns.getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int total = columns.windowWidth();
        int top = Math.max(0, sysT - columns.readingHeight().start());
        int bottom = Math.max(0, sysB - (columns.windowHeight() - columns.readingHeight().end()));
        int chatLeft = edgeInset(plan.chat(), total, rtl, true);
        int chatRight = edgeInset(plan.chat(), total, rtl, false);
        WorkspaceGeometry.Span side = plan.drawerDocked() ? plan.drawer() : plan.chat();
        drawerView.applySystemInsets(edgeInset(side, total, rtl, true), top,
            edgeInset(side, total, rtl, false), bottom);
        chatView.applySystemInsets(chatLeft, top, chatRight, 0, inMeasure);
        composerView.applySystemInsets(chatLeft, chatRight, bottom);
        files.setInsets(edgeInset(plan.files(), total, rtl, true), top,
            edgeInset(plan.files(), total, rtl, false), bottom);
        View end = toolOpen() ? tools.current() : terminalOpen() ? terminal : null;
        if (end != null) {
            WorkspaceGeometry.Span span = plan.terminal();
            int l = edgeInset(span, total, rtl, true), r = edgeInset(span, total, rtl, false);
            if (end.getPaddingLeft() != l || end.getPaddingTop() != top
                    || end.getPaddingRight() != r || end.getPaddingBottom() != bottom) end.setPadding(l, top, r, bottom);
        }
    }

    private int edgeInset(WorkspaceGeometry.Span span, int total, boolean rtl, boolean left) {
        int x = span.physicalStart(total, rtl);
        int cutout = left ? sysL - x : sysR - (total - x - span.width());
        return Math.max(0, Math.min(cutout, span.width()));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        inMeasure = true;
        try {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        } finally {
            inMeasure = false;
        }
    }

    private void onColumnsMeasured(WorkspaceGeometry.Plan plan, boolean geometryChanged) {
        WorkspaceGeometry.Plan previous = observedPlan;
        observedPlan = plan;
        boolean docked = plan.drawerDocked();
        NativeChatChrome.setDockedForHost(chatView, docked);
        chatView.setFilesOpen(plan.files().width() > 0);
        // Only geometry is updated here. Loading and reparenting happen after measure/layout.
        boolean layoutChanged = previous == null || !samePlacement(previous, plan) || geometryChanged;
        if (layoutChanged && previous != null) post(files::onGeometryChanged);
        if (layoutChanged || previous.filesOpen() != plan.filesOpen()
                || drawerHost.needsDrawerReparent(drawerView, docked, overlayDrawerOpen)) {
            syncTopAndChatInsets();
            schedulePlacementSync();
        }
    }

    private void syncTopAndChatInsets() {
        int total = columns.windowWidth();
        boolean rtl = columns.getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int top = Math.max(0, sysT - columns.readingHeight().start());
        int left = edgeInset(observedPlan.chat(), total, rtl, true);
        int right = edgeInset(observedPlan.chat(), total, rtl, false);
        chatView.applySystemInsets(left, top, right, 0, inMeasure);
    }

    private static boolean samePlacement(WorkspaceGeometry.Plan a, WorkspaceGeometry.Plan b) {
        return a.drawerDocked() == b.drawerDocked() && a.canDockDrawer() == b.canDockDrawer()
            && (a.files().width() > 0) == (b.files().width() > 0) && a.filesOverlay() == b.filesOverlay()
            && a.terminalDocked() == b.terminalDocked() && a.terminalOverlay() == b.terminalOverlay()
            && (a.chat().start() == 0) == (b.chat().start() == 0)
            && (a.files().start() == 0) == (b.files().start() == 0);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && (w != oldw || h != oldh)) schedulePlacementSync();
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
        requestApplyInsets();
        columns.requestLayout();
        schedulePlacementSync();
    }

    public boolean onActivityResult(int req, int res, Intent data) { return controller.onActivityResult(req, res, data); }

    public boolean onBackPressed() {
        if (composerView.dismissOverlaysIfOpen()) return true;
        if (overlayDrawerOpen) { closeOverlayDrawer(); return true; }
        if (tools != null && tools.back()) return true;
        if (terminalOpen()) { terminal.hide(false); return true; }
        if (observedPlan != null && observedPlan.files().width() > 0 && files.back()) return true;
        if (columns.hasFileOverlay()) { setFilesOpen(false); return true; }
        return false;
    }

    public void destroy() {
        destroyed = true;
        if (settings != null) settings.destroy();
        removeCallbacks(deferredOverlayBlur);
        unsubscribeFolder.run();
        if (terminal != null) terminal.destroy();
        if (tools != null) tools.destroy();
        columns.destroy();
        files.destroy();
        chatView.setOverlayCovered(false);
        ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), false, 0f);
        controller.destroy();
        composerView.destroy();
        drawerView.destroy();
        chatView.destroy();
    }

    private boolean terminalOpen() { return terminal != null && terminal.isOpen(); }
    private boolean toolOpen() { return tools != null && tools.current() != null; }

    private void prepareSettings() {
        NativeDetailDialogs.dismissQuotaPopover();
        composerView.dismissOverlaysIfOpen();
        hideKeyboard();
    }

    private void prepareTool() {
        if (terminalOpen()) terminal.hide(false);
        composerView.dismissOverlaysIfOpen();
        closeOverlayDrawer();
        if (columns.willOverlayTool()) hideKeyboard();
    }

    private void showTerminal() {
        if (destroyed || terminalOpen()) return;
        if (tools != null) tools.close();
        composerView.dismissOverlaysIfOpen();
        closeOverlayDrawer();
        boolean modal = columns.willOverlayTerminal();
        if (modal) hideKeyboard();
        if (terminal == null) {
            terminal = new TerminalPane(act, theme, () -> columns.setTerminalOpen(terminalOpen()));
            columns.attachTerminal(terminal);
        }
        terminal.show(modal);
    }

    private void toggleFiles() {
        if (tools != null && tools.close()) { setFilesOpen(true); return; }
        if (terminalOpen()) {
            if (observedPlan == null || !observedPlan.filesOpen()) setFilesOpen(true);
            terminal.hide(false);
        } else setFilesOpen(observedPlan == null || !observedPlan.filesOpen());
    }

    private void revealFiles() { setFilesOpen(true); files.setVisible(true); }

    private void setFilesOpen(boolean open) {
        composerView.dismissOverlaysIfOpen();
        closeOverlayDrawer();
        if (open && columns.willOverlayFiles()) hideKeyboard();
        columns.setFilesOpen(open);
    }

    private void hideKeyboard() {
        InputMethodManager ime = act.getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private void toggleDrawer() {
        if (observedPlan == null) return;
        if (observedPlan.canDockDrawer()) {
            dockedDrawerOpen = !dockedDrawerOpen;
            columns.setDrawerOpen(dockedDrawerOpen);
        } else if (overlayDrawerOpen) closeOverlayDrawer();
        else openOverlayDrawer();
    }

    private void openOverlayDrawer() {
        overlayDrawerOpen = true;
        chatView.setOverlayCovered(true);
        syncDrawerPlacement();
        removeCallbacks(deferredOverlayBlur);
        if (UiMotion.enabled()) {
            // Wait for the drawer slide before spending GPU time on the blur.
            postDelayed(deferredOverlayBlur, 225L);
        } else applyDeferredOverlayBlur();
    }

    private void closeOverlayDrawer() {
        if (!overlayDrawerOpen) return;
        drawerView.dismissAccountActions();
        overlayDrawerOpen = false;
        syncDrawerPlacement();
    }

    private void schedulePlacementSync() {
        if (!destroyed) drawerHost.schedulePlacementSync(this, () -> {
            if (!destroyed) syncDrawerPlacement();
        });
    }

    private void syncDrawerPlacement() {
        WorkspaceGeometry.Plan plan = observedPlan;
        if (plan == null) return;
        boolean docked = plan.drawerDocked();
        boolean terminalModal = (toolOpen() || terminalOpen()) && plan.terminalOverlay();
        if (docked || terminalModal) overlayDrawerOpen = false;
        int totalPx = plan.chat().width(), drawerWidthDp = columns.drawerWidthDp();
        drawerHost.setOverlayWidth(ShellLayoutHelper.drawerWidthPx(totalPx, theme.density, theme.dp(drawerWidthDp)));
        drawerHost.syncDrawerPlacement(drawerView, docked, overlayDrawerOpen);
        if (!overlayDrawerOpen) {
            removeCallbacks(deferredOverlayBlur);
            ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), false, 0f);
        }
        chatView.setOverlayCovered(terminalModal || overlayDrawerOpen || plan.filesOverlay());
        columns.setTerminalModal(terminalModal);
        columns.setChatOccluded(terminalModal || plan.filesOverlay());
        if (terminalModal) {
            if (toolOpen()) tools.current().focusHeader();
            else terminal.focusHeader();
        }
        dispatchSplitInsets();
        files.setVisible(plan.filesOpen());
    }

    private void applyShellTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        setBackgroundColor(theme.bg);
        drawerHost.applyTheme(theme);
        files.applyTheme(theme);
        if (terminal != null) terminal.applyTheme(theme);
        if (tools != null) tools.applyTheme(theme);
        columns.applyTheme(theme);
        schedulePlacementSync();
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
