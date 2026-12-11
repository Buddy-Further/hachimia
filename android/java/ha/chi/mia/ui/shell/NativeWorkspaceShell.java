package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.MotionEvent;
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
import ha.chi.mia.ui.web.SurfaceAssetLoader;
import ha.chi.mia.ui.web.TerminalPane;
import ha.chi.mia.ui.widgets.CodeBlockView;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.TableBlockView;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

/** P3 原生工作台总装配：管理左栏、中栏（聊天 / 九整页）、右栏（文件树 / 终端 / 工具）及全窗设置覆盖层。 */
public final class NativeWorkspaceShell extends FrameLayout {

    public static void trimUiCaches() {
        RichTextFormatter.clearCacheForTest();
        CodeBlockView.clearCache();
        TableBlockView.clearCache();
        ToolStepContentFormatter.clearCache();
        ThemeIcons.clearCache();
        SurfaceAssetLoader.clearCache();
    }

    private final Activity act;
    private NativeTheme theme;

    private final WorkspaceColumns columns;
    private final NativeWorkspaceDrawerHost drawerHost;
    private final OverlayDrawerSwipeHelper drawerSwipe;
    private final FrameLayout centerPageSlot;
    private final FrameLayout settingsOverlaySlot;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final SessionDrawerView drawerView;
    private final WorkspaceFilesController files;
    private final NativeWorkspaceTools tools;
    private final NativeUiSyncHelper uiSync;
    private final NativeSurfaceCoordinator surfaces;
    private final NativeSettingsEntry settings;
    private final NativeWorkspaceController controller;
    private final NativeBridgeEventsHelper bridgeEvents;
    private final Runnable unsubscribeFolder;

    private TerminalPane terminal;
    private boolean dockedDrawerOpen = true;
    private boolean overlayDrawerOpen, inMeasure, destroyed;
    private int sysL, sysT, sysR, sysB;
    private WorkspaceGeometry.Plan observedPlan;
    private final Runnable deferredOverlayBlur = this::applyDeferredOverlayBlur;

    private void applyDeferredOverlayBlur() {
        if (!destroyed && overlayDrawerOpen) ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), true, theme.dpF(2.5f));
    }

    public NativeWorkspaceShell(Activity act) {
        super(act);
        this.act = act;
        this.theme = NativeTheme.defaultTheme(act);
        drawerHost = new NativeWorkspaceDrawerHost(act, theme, this::closeOverlayDrawer);

        FrameLayout centerStack = new FrameLayout(act);
        LinearLayout chatColumn = new LinearLayout(act);
        chatColumn.setOrientation(LinearLayout.VERTICAL);
        centerStack.addView(chatColumn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final NativeWorkspaceController[] ctrlRef = new NativeWorkspaceController[1];
        chatView = new NativeChatView(act, theme, this::toggleDrawer);
        chatColumn.addView(chatView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        composerView = new ComposerView(act, theme, NativeBridgeEventsHelper.composerProxy(ctrlRef, ShellLayoutHelper.composerProxy(ctrlRef)));
        chatColumn.addView(composerView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        centerPageSlot = new FrameLayout(act);
        centerPageSlot.setVisibility(View.GONE);
        centerStack.addView(centerPageSlot, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chatView.topBarView().addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncCenterPageTopMargin());

        drawerView = new SessionDrawerView(act, theme, NativeHostBridge.appLabel(), ShellLayoutHelper.drawerProxy(ctrlRef));

        files = new WorkspaceFilesController(act, theme,
            ShellLayoutHelper.fileSource(new WorkspaceFileClient(act)), () -> setFilesOpen(false));

        columns = new WorkspaceColumns(act, theme, drawerHost.dockedDrawerSlot, centerStack, files.view(),
            drawerHost.overlayLayer, this::onColumnsMeasured);
        addView(columns, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        settingsOverlaySlot = new FrameLayout(act);
        settingsOverlaySlot.setVisibility(View.GONE);
        addView(settingsOverlaySlot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        unsubscribeFolder = chatView.controller().store().select(ChatState::cwd, files::setWorkingDirectory);
        chatView.setFilesAction(this::toggleFiles);
        chatView.setTerminalAction(() -> showTerminal("", ""));
        tools = new NativeWorkspaceTools(act, theme, columns, files, composerView, chatView,
            () -> chatView.controller().store().getState(), this::prepareTool, this::revealFiles, cwd -> showTerminal(cwd, ""));
        chatView.setBrowserAction(tools::browser);
        chatView.setPaletteAction(this::openCommandPaletteFromTopbar);

        controller = new NativeWorkspaceController(act, drawerView, chatView, composerView, this::closeOverlayDrawer, tools);
        controller.setOnWorkingDirChanged(files::setWorkingDirectory);
        final NativeSettingsEntry[] entryRef = new NativeSettingsEntry[1];
        uiSync = new NativeUiSyncHelper(act, drawerView, chatView, new NativeUiSyncHelper.Listener() {
            @Override public void onAccountMenuStateChanged(boolean loginMode, Boolean loggedIn, int updateCount) {
                if (entryRef[0] != null) {
                    entryRef[0].updateAccountState(loginMode, loggedIn, updateCount);
                    drawerView.setAccountActions(entryRef[0].actions());
                }
            }
            @Override public void onLoggedOut() { controller.onLoggedOutFromMenu(); }
        });
        surfaces = new NativeSurfaceCoordinator(
            act, theme, centerPageSlot, settingsOverlaySlot, drawerView, chatView, composerView,
            files, tools, controller, uiSync, createSurfaceHooks());
        settings = new NativeSettingsEntry(surfaces, uiSync, chatView, () -> {
            closeOverlayDrawer(); composerView.dismissOverlaysIfOpen(); NativeDetailDialogs.dismissQuotaPopover(); hideKeyboard();
            ChaosConsoleUi.showConsole(act, chatView.currentTheme());
        });
        entryRef[0] = settings;
        drawerView.setAccountActions(settings.actions());
        controller.setSurfaceHooks(surfaces::openCenterPage, surfaces::closeCenterPage, this::revealFiles, uiSync::saveNavPins, surfaces::updateLiveSnapshot, surfaces::notifyQuotaUpdated, p -> surfaces.onOpenPath(p, 0));
        controller.setOnOpenLoginTerminal(method -> showTerminal("", method));
        tools.setPickSystemFileAction(controller::onPickFiles);
        chatView.configureWelcome(() -> surfaces.openSettings("provider", false, false), tools::browser);
        bridgeEvents = new NativeBridgeEventsHelper(act, columns, chatView, composerView, controller, uiSync);
        drawerView.setChromeActions(this::toggleDrawer, () -> surfaces.openSettings("general", false, false));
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
            @Override public boolean onOpenToolLink(NativeChatView.LinkAction link) { return tools.openLink(link); }
            @Override public ha.chi.mia.ui.model.ComposerModels.QuotaBrief getQuotaBrief() { return controller.quotaBrief(); }
        });

        drawerHost.syncDrawerPlacement(drawerView, true, false);
        drawerSwipe = OverlayDrawerSwipeHelper.attach(this, centerStack, columns, drawerHost, drawerView, chatView,
            composerView, surfaces, () -> destroyed, () -> overlayDrawerOpen, open -> overlayDrawerOpen = open,
            () -> observedPlan, () -> theme, () -> removeCallbacks(deferredOverlayBlur), this::applyDeferredOverlayBlur);
        NativeKeyboardHelper.attach(act, this, this::onSystemInsets, new NativeKeyboardHelper.ImeAnimationDelegate() {
            private int protectedBelowChat;
            @Override public int computeListLiftPx(int startLift, int endLift) {
                int below = columns.spaceBelowChat();
                protectedBelowChat = Math.max(0, below - Math.min(startLift, endLift));
                if (surfaces.isCenterPageOpen()) return 0;
                if (below <= 0) return chatView.computeImeListLiftPx(startLift, endLift);
                int eff = chatView.computeImeListLiftPx(Math.max(0, startLift - below), Math.max(0, endLift - below));
                return NativeKeyboardHelper.scaleListLiftForProtectedSpace(startLift, endLift, below, eff);
            }
            @Override public void onImeTranslation(float composerTy, float listTy) {
                if (composerTy == 0f && listTy == 0f) protectedBelowChat = 0;
                if (composerTy < 0f && protectedBelowChat > 0) {
                    float delta = Math.max(0f, -composerTy - protectedBelowChat);
                    listTy *= delta / -composerTy;
                    composerTy = -delta;
                }
                drawerView.setImeFooterTranslationY(composerTy);
                if ((composerTy != 0f || listTy != 0f) && surfaces.isCenterPageOpen()) return;
                if (composerView.getTranslationY() != composerTy) composerView.setTranslationY(composerTy);
                chatView.setImeTranslationY(composerTy, listTy);
            }
        });
        controller.boot();
        uiSync.refreshAll();
        chatView.refreshWelcomeAndNotices();
        postDelayed(() -> { if (!destroyed) { ChaosConsoleUi.checkCrashWalOnStart(act, theme); SurfaceAssetLoader.prewarmAsync(act); } }, 600L);
    }

    private NativeSurfaceCoordinator.ShellHooks createSurfaceHooks() {
        return new NativeSurfaceCoordinator.ShellHooks() {
            @Override public void onCenterPageVisibilityChanged(boolean open) {
                syncCenterPageTopMargin();
                composerView.setVisibility(open ? View.INVISIBLE : View.VISIBLE);
                if (open) composerView.clearFocus();
            }
            @Override public void onOpenFilesAt(String path) { openFilesFromSurface(path, false); }
            @Override public void onOpenFileSource(String path) { openFilesFromSurface(path, true); }
            @Override public void onOpenTerminalAt(String cwd) { showTerminal(cwd, ""); }
            @Override public void onOpenTerminalAt(String cwd, String login) { showTerminal(cwd, login); }
            @Override public void onOpenDrawerForPinEdit() {
                if (observedPlan != null && observedPlan.canDockDrawer()) {
                    dockedDrawerOpen = true; columns.setDrawerOpen(true);
                } else if (!overlayDrawerOpen) openOverlayDrawer();
                drawerView.enterNavPinEditMode();
            }
            @Override public void onCloseOverlayDrawer() { closeOverlayDrawer(); }
            @Override public void onHideKeyboard() { hideKeyboard(); }
        };
    }

    private void runAfterToolClose(Runnable action) { tools.closeThen(() -> { if (!destroyed) action.run(); }); }

    private void openFilesFromSurface(String path, boolean sourceFile) {
        runAfterToolClose(() -> {
            if (terminalOpen()) terminal.hide(false);
            revealFiles();
            if (path != null && !path.isEmpty()) { if (sourceFile) files.showSource(path); else files.browseFolder(path); }
        });
    }

    private void syncCenterPageTopMargin() {
        int topH = chatView.topBarView().getHeight();
        if (topH > 0 && centerPageSlot.getLayoutParams() instanceof FrameLayout.LayoutParams lp && lp.topMargin != topH) {
            lp.topMargin = topH; centerPageSlot.setLayoutParams(lp);
        }
    }

    private void openCommandPaletteFromTopbar() {
        if (surfaces.isCenterPageOpen()) surfaces.closeCenterPage();
        String cur = composerView.currentInputText();
        composerView.setInputText(cur.startsWith("/") ? cur : ("/" + cur), true);
    }

    private void onSystemInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == sysL && nt == sysT && nr == sysR && nb == sysB) return;
        sysL = nl; sysT = nt; sysR = nr; sysB = nb;
        if (observedPlan != null) dispatchSplitInsets();
    }

    private void dispatchSplitInsets() {
        View end = toolOpen() ? tools.current() : terminalOpen() ? terminal : null;
        ShellLayoutHelper.dispatchSplitInsets(columns, observedPlan, sysL, sysT, sysR, sysB, inMeasure,
            drawerView, chatView, composerView, surfaces, files, end);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        inMeasure = true;
        try { super.onMeasure(widthMeasureSpec, heightMeasureSpec); }
        finally { inMeasure = false; }
    }

    private void onColumnsMeasured(WorkspaceGeometry.Plan plan, boolean geometryChanged) {
        WorkspaceGeometry.Plan previous = observedPlan;
        observedPlan = plan;
        boolean docked = plan.drawerDocked();
        NativeChatChrome.setDockedForHost(chatView, docked);
        chatView.setFilesOpen(plan.files().width() > 0);
        boolean layoutChanged = previous == null || !ShellLayoutHelper.samePlacement(previous, plan) || geometryChanged;
        if (layoutChanged && previous != null) post(files::onGeometryChanged);
        if (layoutChanged || previous.filesOpen() != plan.filesOpen()
                || drawerHost.needsDrawerReparent(drawerView, docked, overlayDrawerOpen)) {
            ShellLayoutHelper.syncTopAndChatInsets(columns, observedPlan, sysL, sysT, sysR, inMeasure, chatView);
            schedulePlacementSync();
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && (w != oldw || h != oldh)) schedulePlacementSync();
    }

    @Override protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        onHostConfigChanged();
    }

    public void onHostResume() {
        onHostConfigChanged();
        controller.onHostResume();
        surfaces.notifyResume();
        uiSync.refreshAll();
        chatView.refreshWelcomeAndNotices();
    }

    public void onHostConfigChanged() {
        NativeTheme next = NativeTheme.defaultTheme(act);
        if (next != null && next != theme) chatView.applySelectedTheme(next);
        requestApplyInsets();
        columns.requestLayout();
        schedulePlacementSync();
    }

    public void onSaveInstanceState(Bundle out) { surfaces.onSaveInstanceState(out); }
    public void onRestoreInstanceState(Bundle in) { surfaces.onRestoreInstanceState(in); }
    public void onTrimMemory(int level) { if (!destroyed) surfaces.onTrimMemory(level); }
    public void showWhatsNew(String rawJson, Runnable onShown) { NativeWhatsNewDialog.show(act, theme, rawJson, () -> surfaces.openCenterPage("changelog", ""), onShown); }
    public boolean onActivityResult(int req, int res, Intent data) {
        if (surfaces.onActivityResult(req, res, data)) return true;
        return controller.onActivityResult(req, res, data);
    }

    public boolean onBackPressed() {
        if (surfaces.isSettingsOpen()) return surfaces.onBackPressed();
        if (composerView.dismissOverlaysIfOpen()) return true;
        if (overlayDrawerOpen || drawerHost.isSwipeActive()) { closeOverlayDrawer(); return true; }
        if (tools.back()) return true;
        if (terminalOpen()) { terminal.hide(false); return true; }
        if (observedPlan != null && observedPlan.files().width() > 0 && files.back()) return true;
        if (columns.hasFileOverlay()) { setFilesOpen(false); return true; }
        if (surfaces.isCenterPageOpen()) return surfaces.onBackPressed();
        return false;
    }

    public void destroy() {
        destroyed = true;
        bridgeEvents.destroy();
        settings.destroy();
        surfaces.destroy();
        uiSync.destroy();
        removeCallbacks(deferredOverlayBlur);
        unsubscribeFolder.run();
        if (terminal != null) terminal.destroy();
        tools.destroy();
        drawerSwipe.cancel(); columns.destroy(); drawerHost.destroy(); files.destroy();
        chatView.setOverlayCovered(false);
        ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), false, 0f);
        controller.destroy(); composerView.destroy(); drawerView.destroy(); chatView.destroy();
    }

    private boolean terminalOpen() { return terminal != null && terminal.isOpen(); }
    private boolean toolOpen() { return tools.current() != null; }

    private void prepareTool() {
        if (terminalOpen()) terminal.hide(false);
        composerView.dismissOverlaysIfOpen();
        closeOverlayDrawer();
        if (columns.willOverlayTool()) hideKeyboard();
    }

    private void showTerminal(String cwd, String login) {
        boolean hasLogin = login != null && !login.isEmpty();
        if (destroyed || (!hasLogin && terminalOpen() && (cwd == null || !cwd.startsWith("/")))) return;
        runAfterToolClose(() -> {
            composerView.dismissOverlaysIfOpen();
            closeOverlayDrawer();
            boolean modal = columns.willOverlayTerminal();
            if (modal) hideKeyboard();
            if (terminal == null) { terminal = new TerminalPane(act, theme, () -> columns.setTerminalOpen(terminalOpen())); columns.attachTerminal(terminal); }
            if (hasLogin) terminal.show(modal, cwd, login); else terminal.show(modal, cwd);
        });
    }

    private void toggleFiles() {
        if (toolOpen()) { tools.closeThen(() -> { if (!destroyed) setFilesOpen(true); }); return; }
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

    @Override public boolean onInterceptTouchEvent(MotionEvent ev) { return drawerSwipe.onInterceptTouchEvent(ev) || super.onInterceptTouchEvent(ev); }
    @Override public boolean onTouchEvent(MotionEvent ev) { return drawerSwipe.onTouchEvent(ev) || super.onTouchEvent(ev); }

    private void toggleDrawer() {
        if (observedPlan == null) return;
        if (observedPlan.canDockDrawer()) {
            dockedDrawerOpen = !dockedDrawerOpen;
            if (!dockedDrawerOpen) drawerView.exitNavPinEditMode();
            columns.setDrawerOpen(dockedDrawerOpen);
        } else if (overlayDrawerOpen) closeOverlayDrawer();
        else openOverlayDrawer();
    }

    private void openOverlayDrawer() {
        drawerSwipe.cancel(); drawerHost.cancelInteractiveSwipe();
        overlayDrawerOpen = true; chatView.setOverlayCovered(true); syncDrawerPlacement();
        removeCallbacks(deferredOverlayBlur);
        if (UiMotion.enabled()) postDelayed(deferredOverlayBlur, 225L); else applyDeferredOverlayBlur();
    }

    private void closeOverlayDrawer() {
        drawerSwipe.cancel();
        if (!overlayDrawerOpen && !drawerHost.isSwipeActive()) return;
        if (drawerHost.isSwipeActive()) drawerHost.finishSwipe(false, null);
        drawerView.dismissAccountActions(); drawerView.exitNavPinEditMode();
        overlayDrawerOpen = false; syncDrawerPlacement();
    }

    private void schedulePlacementSync() { if (!destroyed) drawerHost.schedulePlacementSync(this, () -> { if (!destroyed) syncDrawerPlacement(); }); }

    private void syncDrawerPlacement() {
        WorkspaceGeometry.Plan plan = observedPlan;
        if (plan == null) return;
        boolean docked = plan.drawerDocked();
        boolean terminalModal = (toolOpen() || terminalOpen()) && plan.terminalOverlay();
        if (docked || terminalModal) { drawerSwipe.cancel(); drawerHost.cancelInteractiveSwipe(); overlayDrawerOpen = false; }
        drawerHost.syncOverlayWidth(plan.chat().width());
        drawerHost.syncDrawerPlacement(drawerView, docked, overlayDrawerOpen);
        if (!overlayDrawerOpen && !drawerHost.isSwipeActive()) {
            removeCallbacks(deferredOverlayBlur);
            ShellLayoutHelper.applyDrawerBlur(columns.chatBackdrop(), false, 0f);
        }
        chatView.setOverlayCovered(terminalModal || overlayDrawerOpen || plan.filesOverlay());
        columns.setTerminalModal(terminalModal);
        columns.setChatOccluded(terminalModal || plan.filesOverlay());
        if (terminalModal) { if (toolOpen()) tools.current().focusHeader(); else terminal.focusHeader(); }
        dispatchSplitInsets();
        files.setVisible(plan.filesOpen());
    }

    private void applyShellTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        setBackgroundColor(theme.bg);
        drawerHost.applyTheme(theme);
        files.applyTheme(theme);
        if (terminal != null) terminal.applyTheme(theme);
        tools.applyTheme(theme);
        surfaces.applyTheme(theme);
        columns.applyTheme(theme);
        schedulePlacementSync();
    }
}
