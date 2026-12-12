package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import ha.chi.mia.ui.theme.UiToast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.chat.core.ChatLightboxDialog;
import ha.chi.mia.ui.composer.ComposerCallbacks;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.SettingsProviderModels;
import ha.chi.mia.ui.model.WorkspaceDirPolicy;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.SettingsProviderClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * P2 工作台总业务协调器：状态聚合与抽屉/聊天同步，输入回调路由至 NativeWorkspaceComposerRouter。
 */
public final class NativeWorkspaceController implements ComposerCallbacks, NativeChatController.GlobalListener, NativeDrawerController.Host, NativeSessionMetaSync.Host {
    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "native-ws-io"); t.setDaemon(true); return t;
    });

    private final SessionDrawerView drawer;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Runnable onCloseDrawerIfOverlay;
    private final NativeDrawerController drawerCtrl;
    private final NativeWorkspaceActions actions;
    private final NativeSessionMetaSync metaSync;
    private final NativeWorkspaceComposerRouter composerRouter;
    private final boolean enableAccountSync;

    private volatile boolean destroyed;
    private final ha.chi.mia.ui.model.PermModeScopeTracker permModeTracker = new ha.chi.mia.ui.model.PermModeScopeTracker();
    private final ha.chi.mia.ui.model.DrawerRefreshTracker drawerRefreshTracker = new ha.chi.mia.ui.model.DrawerRefreshTracker();
    private LiveStatusModels.LiveSnapshot snapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private List<LiveStatusModels.TaskItem> currentTasks = List.of();
    private String lastSseTasksSid = "";
    private long lastSseTasksAtMs;
    private SettingsProviderModels.ProvidersData accountProviders;
    private long accountRead;
    private long lastObservedGen = -1L, lastObservedDurMs = -1L;
    private int lastObservedOutTok = -1;
    private String lastObservedCwd = "", lastStoreCwd = "";
    private final DrawerCallbacks drawerProxy;
    private java.util.function.BiConsumer<String, String> openCenterPage;
    private Runnable closeCenterPage, openFilesPane, quotaSignalSink;
    private Consumer<List<String>> saveNavPins;
    private Consumer<LiveStatusModels.LiveSnapshot> liveSnapshotSink;
    private Consumer<NativeStreamEvent> streamEventSink;
    private Consumer<String> openPathHandler, openLoginTermHandler, workingDirHandler;

    NativeWorkspaceController(Activity act, SessionDrawerView drawer, NativeChatView chatView, ComposerView composer, Runnable onCloseDrawerIfOverlay, NativeWorkspaceTools tools) {
        this.act = act; this.drawer = drawer; this.chatView = chatView;
        this.composer = composer; this.onCloseDrawerIfOverlay = onCloseDrawerIfOverlay;
        this.drawerCtrl = new NativeDrawerController(act, ui, io, drawer, chatView, this);
        this.metaSync = new NativeSessionMetaSync(act, ui, io, chatView, composer, this);
        this.enableAccountSync = tools != null;
        Runnable openUsage = () -> openPageOrFallback("usage", metaSync::onOpenUsageDetail);
        this.drawerProxy = DrawerCallbacks.withNavHandlers(drawerCtrl,
            () -> openPageOrFallback("projects", null),
            () -> openPageOrFallback("sched", null),
            () -> openPageOrFallback("ext", null),
            this::onOpenCapabilities,
            openUsage,
            () -> openPageOrFallback("help", null),
            () -> openPageOrFallback("changelog", null),
            () -> { /* 原地编辑常驻项已由 DrawerNavViews 接管 */ });
        this.actions = new NativeWorkspaceActions(act, ui, io, chatView, composer, drawerCtrl::onLoadBookmarks);
        chatView.setQuotaCallbacks(metaSync::refreshQuotaOnly, openUsage);
        this.composerRouter = new NativeWorkspaceComposerRouter(
            act, ui, io, chatView, composer, drawerCtrl, metaSync, createRouterHost());
        chatView.controller().setGlobalListener(this);
        chatView.controller().store().subscribe(s -> {
            if (destroyed || s == null) return;
            boolean genChanged = s.viewGen() != lastObservedGen;
            if (genChanged) {
                lastObservedGen = s.viewGen();
                if (s.loadingInitial()) metaSync.refreshSessionModel(false);
            }
            if (genChanged || s.lastRunDurationMs() != lastObservedDurMs || s.lastRunOutputTokens() != lastObservedOutTok) {
                lastObservedDurMs = s.lastRunDurationMs();
                lastObservedOutTok = s.lastRunOutputTokens();
                composer.setTurnStats(lastObservedDurMs, lastObservedOutTok);
            }
            if (!s.sessionId().isEmpty() && !s.cwd().isEmpty()) {
                metaSync.reconcileStoreCwd(s.sessionId(), lastStoreCwd, s.cwd());
                lastStoreCwd = s.cwd();
            } else if (s.sessionId().isEmpty()) lastStoreCwd = "";
            String effCwd = s.sessionId().isEmpty() ? "" : metaSync.effectiveSessionCwd(s.sessionId());
            if (!effCwd.isEmpty() && !effCwd.equals(lastObservedCwd)) {
                lastObservedCwd = effCwd; composer.setWorkspaceDir(effCwd); metaSync.syncProjectPill();
            }
        });
    }

    DrawerCallbacks drawerCallbacks() { return drawerProxy; }
    ComposerModels.QuotaBrief quotaBrief() { return metaSync.quotaBrief(); }
    NativeSessionMetaSync metaSync() { return metaSync; }
    void setOnOpenLoginTerminal(Consumer<String> openLoginTerm) { this.openLoginTermHandler = openLoginTerm; }
    void setOnWorkingDirChanged(Consumer<String> workingDir) { this.workingDirHandler = workingDir; }
    void setStreamEventSink(Consumer<NativeStreamEvent> sink) { this.streamEventSink = sink; }
    List<SessionSummary> cachedSessions() { return drawerCtrl.cachedSessions(); }

    void setSurfaceHooks(java.util.function.BiConsumer<String, String> openPage, Runnable closePage, Runnable openFiles, Consumer<List<String>> savePins, Consumer<LiveStatusModels.LiveSnapshot> liveSink, Runnable quotaSink, Consumer<String> openPath) {
        this.openCenterPage = openPage; this.closeCenterPage = closePage; this.openFilesPane = openFiles;
        this.quotaSignalSink = quotaSink; this.saveNavPins = savePins; this.liveSnapshotSink = liveSink; this.openPathHandler = openPath;
        if (liveSink != null) liveSink.accept(snapshot);
    }

    private void openPageOrFallback(String page, Runnable fallback) {
        if (openCenterPage != null) openCenterPage.accept(page, "");
        else if (fallback != null) fallback.run();
    }

    void onSurfaceDataMutated(String apiPath) {
        if (destroyed || apiPath == null) return;
        if (apiPath.startsWith("/api/session") || apiPath.startsWith("/api/trash")) {
            drawerCtrl.onRefreshSessions();
            NativeBridgeEventsHelper.handleSurfaceMovedApi(this, chatView.controller(), metaSync, apiPath);
        }
        if (apiPath.startsWith("/api/providers") || apiPath.startsWith("/api/login/") || apiPath.startsWith("/api/settings")) {
            refreshAccountProviders(); metaSync.refreshSessionModel(true); metaSync.refreshQuota(true); chatView.refreshWelcomeAndNotices();
        }
        if (apiPath.startsWith("/api/projects")) {
            metaSync.refreshProjectsAsync();
            NativeBridgeEventsHelper.handleProjectDeletedApi(this, drawerCtrl, metaSync, apiPath);
        }
        if (apiPath.startsWith("/api/bookmarks")) { drawerCtrl.onLoadBookmarks(); chatView.refreshFootersForBookmarks(); }
        if (apiPath.startsWith("/api/perm/mode")) metaSync.refreshPermModeAndQuota();
    }

    void onLoggedOutFromMenu() { if (!destroyed) { refreshAccountProviders(); metaSync.refreshSessionModel(true); metaSync.refreshQuota(true); } }
    void boot() { drawerCtrl.onRefreshSessions(); metaSync.refreshPermModeAndQuota(); metaSync.refreshSessionModel(); metaSync.refreshProjectsAsync(); refreshAccountProviders(); }
    void onHostResume() { if (!destroyed) { drawerCtrl.onRefreshSessions(); chatView.controller().onHostResume(); metaSync.refreshQuotaOnResume(); metaSync.refreshProjectsAsync(); refreshAccountProviders(); } }
    boolean onActivityResult(int req, int res, Intent data) { return actions.onActivityResult(req, res, data); }

    void onBlockActionFromShell(String action, String blockId, String payload) {
        LiveStatusModels.ActiveRunInfo run = activeRunForCurrent(); actions.handleBlockAction(action, blockId, payload, currentSessionId(), run == null ? "" : run.id());
    }

    LiveStatusModels.PendingPermInfo findPendingPermPublic(String permId) {
        if (permId == null || permId.isEmpty()) return null;
        for (LiveStatusModels.ActiveRunInfo r : snapshot.runs()) for (LiveStatusModels.PendingPermInfo p : r.perms()) if (permId.equals(p.id())) return p;
        return null;
    }

    void destroy() {
        destroyed = true; actions.destroy(); NativeWorkspaceSessionOps.dismissUndoBannerFor(chatView);
        drawerCtrl.dismissDialogs();
        metaSync.destroy(); NativeDetailDialogs.dismissQuotaPopover(); ui.removeCallbacksAndMessages(null); io.shutdownNow();
    }

    @Override public String currentSessionId() { return chatView.controller().store().getState().sessionId(); }
    @Override public boolean isDestroyed() { return destroyed; }
    @Override public void onOpenSessionsPage() { openPageOrFallback("sessions", null); }
    @Override public void onOpenBookmarksPage() { openPageOrFallback("bookmarks", drawerCtrl::onLoadBookmarks); }
    @Override public void onNavPinsChanged(List<String> pins) { if (saveNavPins != null) saveNavPins.accept(pins); }
    @Override public void applyGlobalPermissionMode(String mode) { permModeTracker.applyGlobal(mode); composer.updatePermMode(permModeTracker.effectiveModeForRun(currentSessionId(), activeRunForCurrent(), chatView.controller().trackedRunId())); }
    @Override public void onWorkspaceDirDetected(String ws) {
        metaSync.setDefaultWorkspace(ws);
        String target = WorkspaceDirPolicy.resolveDetectedGlobalWorkspace(
            currentSessionId(), metaSync.effectiveSessionCwd(currentSessionId()), metaSync.draftProjectPath(), ws);
        if (!target.isEmpty()) composer.setWorkspaceDir(target);
        metaSync.syncProjectPill();
    }
    @Override public void onProjectMoved(String movedSid, String nextCwd) {
        if (destroyed) return;
        String cur = currentSessionId();
        if (movedSid == null || movedSid.isEmpty()) {
            if (cur.isEmpty() && workingDirHandler != null && nextCwd != null) workingDirHandler.accept(nextCwd);
            return;
        }
        if (movedSid.equals(cur)) {
            String eff = metaSync.applyMovedProject(movedSid, nextCwd); lastObservedCwd = eff; lastStoreCwd = eff;
            chatView.controller().updateSessionCwd(movedSid, eff); metaSync.refreshSessionModel(true);
            if (workingDirHandler != null) workingDirHandler.accept(eff);
        } else {
            chatView.controller().invalidateCachedSession(movedSid);
        }
        drawerCtrl.onRefreshSessions(); metaSync.refreshProjectsAsync();
    }
    @Override public boolean isSessionRunning(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return false;
        for (LiveStatusModels.ActiveRunInfo r : snapshot.runs()) if (sessionId.equals(r.sessionId()) && !r.idle()) return true;
        return false;
    }

    private void prepareSessionSwitch() {
        drawerCtrl.markUserActed();
        actions.cancelPendingAgentDialog(); NativeWorkspaceSessionOps.dismissUndoBannerFor(chatView);
        if (closeCenterPage != null) closeCenterPage.run();
        lastObservedCwd = ""; lastStoreCwd = ""; metaSync.clearActiveSessionCwdOverride(); metaSync.clearDraftProject(); currentTasks = List.of();
    }
    private void finishSessionSwitch() {
        syncStripsAndDrawer(); metaSync.refreshSessionModel();
        if (onCloseDrawerIfOverlay != null) onCloseDrawerIfOverlay.run();
    }
    @Override public void onSwitchToNewChat() {
        prepareSessionSwitch(); drawerCtrl.noteActiveSession(""); metaSync.clearPendingNewPin();
        drawer.setActiveSessionId(""); composer.switchSession("");
        if (!metaSync.defaultWorkspace().isEmpty()) composer.setWorkspaceDir(metaSync.defaultWorkspace());
        chatView.openNewConversation(); finishSessionSwitch();
    }
    void onSwitchToNewChat(String projectId, String projectPath, String projectName) {
        onSwitchToNewChat(); metaSync.setDraftProject(projectId, projectPath, projectName);
        if (projectPath != null && !projectPath.isEmpty()) composer.setWorkspaceDir(projectPath);
    }
    @Override public void onSwitchToSession(SessionSummary summary, String searchQuery) {
        if (summary == null) return;
        prepareSessionSwitch(); drawerCtrl.noteActiveSession(summary.id());
        drawer.setActiveSessionId(summary.id()); composer.switchSession(summary.id());
        if (!summary.cwd().isEmpty()) composer.setWorkspaceDir(summary.cwd());
        if (searchQuery != null && !searchQuery.isEmpty()) chatView.openSessionWithSearch(summary, searchQuery);
        else chatView.openSession(summary);
        finishSessionSwitch();
    }
    @Override public void onSwitchToBookmark(DrawerModels.BookmarkItem bm) {
        if (bm == null || bm.sid().isEmpty()) return;
        prepareSessionSwitch(); drawerCtrl.noteActiveSession(bm.sid());
        SessionSummary target = new SessionSummary(bm.sid(), bm.title().isEmpty() ? "(无标题)" : bm.title(), bm.at(), 0L, false, 0, "");
        drawer.setActiveSessionId(bm.sid()); composer.switchSession(bm.sid()); chatView.openSessionAtBookmark(target, bm);
        finishSessionSwitch();
    }

    private LiveStatusModels.ActiveRunInfo activeRunForCurrent() { return snapshot.runForSession(currentSessionId(), chatView.controller().trackedRunId()); }

    private void syncStripsAndDrawer() {
        String sid = currentSessionId();
        String tracked = chatView.controller().trackedRunId();
        LiveStatusModels.ActiveRunInfo run = snapshot.runForSession(sid, tracked);
        boolean busy = run != null && !run.idle();
        boolean sealed = run != null && run.sealed();
        List<LiveStatusModels.PendingPermInfo> perms = snapshot.pendingPermsForSession(sid, tracked);
        List<LiveStatusModels.BgTaskInfo> bgTasks = snapshot.bgTasksForSession(sid, tracked);
        chatView.setLiveStatus(!perms.isEmpty(), snapshot, tracked);
        composer.updateLiveStatus(busy, sealed, perms, currentTasks, bgTasks,
            snapshot.queueForSession(sid, tracked), snapshot.interruptedForSession(sid), busy ? run.startedAt() : 0L);
        chatView.controller().updateLiveRunBg(run, bgTasks);
        drawer.setLiveSnapshot(snapshot);
        if (accountProviders == null) syncDrawerAccountInfo();
        composer.updatePermMode(permModeTracker.effectiveModeForRun(sid, run, tracked));
    }

    @Override public void onGlobalStreamEvent(NativeStreamEvent ev) {
        if (destroyed || ev == null) return;
        if (streamEventSink != null) streamEventSink.accept(ev);
        var refreshAction = drawerRefreshTracker.onEvent(ev);
        if (refreshAction == ha.chi.mia.ui.model.DrawerRefreshTracker.Action.IMMEDIATE) drawerCtrl.onRefreshSessions();
        else if (refreshAction == ha.chi.mia.ui.model.DrawerRefreshTracker.Action.DELAYED) drawerCtrl.scheduleRefreshSessions(500L);
        if (ev instanceof NativeStreamEvent.Hello h) {
            snapshot = h.snapshot(); permModeTracker.onSnapshotHello(!h.resume(), snapshot.permMode()); permModeTracker.syncFromRuns(snapshot.runs());
            metaSync.setServerModel(snapshot.model(), snapshot.provider());
            if (liveSnapshotSink != null) liveSnapshotSink.accept(snapshot);
            chatView.controller().reconcileLiveness(snapshot, currentSessionId());
            refreshAccountProviders(); tryAdoptFromSnapshot(); syncStripsAndDrawer(); chatView.refreshInteractiveBlocks();
        } else if (ev instanceof NativeStreamEvent.StateSnapshot ss) {
            LiveStatusModels.LiveSnapshot prev = snapshot; snapshot = ss.snapshot();
            permModeTracker.onSnapshotState(snapshot.permMode()); permModeTracker.syncFromRuns(snapshot.runs()); metaSync.setServerModel(snapshot.model(), snapshot.provider());
            if (liveSnapshotSink != null) liveSnapshotSink.accept(snapshot);
            if (!prev.provider().equals(snapshot.provider())) refreshAccountProviders();
            chatView.controller().reconcileLiveness(snapshot, currentSessionId());
            tryAdoptFromSnapshot();
            String sid = currentSessionId(), tracked = chatView.controller().trackedRunId();
            boolean permsChanged = !prev.pendingPermsForSession(sid, tracked).equals(snapshot.pendingPermsForSession(sid, tracked));
            boolean runChanged = !Objects.equals(prev.runForSession(sid, tracked), snapshot.runForSession(sid, tracked));
            syncStripsAndDrawer();
            if (permsChanged || runChanged) chatView.refreshInteractiveBlocks(false);
        } else if (ev instanceof NativeStreamEvent.TasksUpdate tu) {
            if (tu.sessionId().isEmpty() || tu.sessionId().equals(currentSessionId())) {
                lastSseTasksAtMs = System.currentTimeMillis(); lastSseTasksSid = currentSessionId();
                currentTasks = tu.tasks(); syncStripsAndDrawer();
            }
        } else if (ev instanceof NativeStreamEvent.PermModeChanged pm) {
            LiveStatusModels.ActiveRunInfo curRun = activeRunForCurrent();
            String tracked = chatView.controller().trackedRunId();
            if (permModeTracker.onPermModeEvent(pm, currentSessionId(), tracked, curRun != null ? curRun.id() : null)) {
                composer.updatePermMode(permModeTracker.effectiveModeForRun(currentSessionId(), curRun, tracked));
            }
        } else if (ev instanceof NativeStreamEvent.SessionModelChanged sm) {
            if (sm.sessionId().equals(currentSessionId())) metaSync.refreshSessionModel(true);
        } else if (ev instanceof NativeStreamEvent.SessionGone sg) {
            permModeTracker.onSessionGone(sg.sessionId());
        } else if (ev instanceof NativeStreamEvent.SessionsChanged sc && "move".equals(sc.op())) {
            NativeBridgeEventsHelper.handleSessionsMoved(this, chatView.controller(), metaSync, sc);
        } else if (ev instanceof NativeStreamEvent.QuotaSignal || ev instanceof NativeStreamEvent.BillingSignal) {
            metaSync.scheduleQuotaRefresh(); if (quotaSignalSink != null) quotaSignalSink.run();
        } else if (ev instanceof NativeStreamEvent.RunLifecycle rl && !"run_start".equals(rl.kind())) {
            permModeTracker.onRunEnded(rl.runId(), rl.sessionId());
            if (rl.sessionId().isEmpty() || rl.sessionId().equals(currentSessionId())) {
                metaSync.scheduleQuotaRefresh(); if (quotaSignalSink != null) quotaSignalSink.run();
                composer.updatePermMode(permModeTracker.effectiveModeForRun(currentSessionId(), activeRunForCurrent(), chatView.controller().trackedRunId()));
            }
        } else if (ev instanceof NativeStreamEvent.RunTokens rt) chatView.controller().applyRunTokens(rt);
        else if (ev instanceof NativeStreamEvent.AgEvent ag) chatView.controller().applyAgEvent(ag);
        else if (ev instanceof NativeStreamEvent.SubDoneEvent sub) {
            if (sub.sessionId().isEmpty() || sub.sessionId().equals(currentSessionId())) chatView.controller().applySubDoneEvent(sub);
        }
    }

    @Override public void onSseReconnectFullSync() { if (!destroyed) drawerCtrl.onRefreshSessions(); }
    @Override public void onSessionAdopted(String newSessionId) { onSessionSwitched("", newSessionId); }
    @Override public void onSessionSwitched(String fromSid, String toSid) {
        boolean realSwitch = fromSid != null && !fromSid.isEmpty() && !fromSid.equals(toSid);
        if (realSwitch) currentTasks = List.of();
        String adoptedCwd = realSwitch ? "" : metaSync.draftProjectPath();
        composer.adoptSwitchedSession(realSwitch ? fromSid : "", toSid); drawer.setActiveSessionId(toSid); drawerCtrl.noteActiveSession(toSid); drawerCtrl.markUserActed();
        if (toSid != null && !toSid.isEmpty() && !adoptedCwd.isEmpty()) {
            metaSync.setActiveSessionCwdOverride(toSid, adoptedCwd); composer.setWorkspaceDir(adoptedCwd);
        }
        metaSync.clearPendingNewPin(); metaSync.clearDraftProject(); drawerCtrl.onRefreshSessions(); metaSync.refreshSessionModel();
        if (realSwitch) syncStripsAndDrawer();
    }
    public static boolean shouldApplyPageTasks(long fetchStartMs, long lastSseTasksAtMs) { return fetchStartMs >= lastSseTasksAtMs; }
    @Override public void onSessionPageTasks(String sid, List<LiveStatusModels.TaskItem> tasks, long fetchStartMs) {
        if (destroyed || sid == null || !sid.equals(currentSessionId())) return;
        long sseAt = sid.equals(lastSseTasksSid) ? lastSseTasksAtMs : 0L;
        if (shouldApplyPageTasks(fetchStartMs, sseAt)) { currentTasks = tasks == null ? List.of() : tasks; syncStripsAndDrawer(); }
    }

    @Override public void onAgentsUpdated() { chatView.refreshInteractiveBlocks(); }
    @Override public void onBookmarksUpdated() { chatView.refreshFootersForBookmarks(); }
    @Override public void onJumpLanded(int blockIndex, String toastMsg) {
        if (blockIndex >= 0) chatView.scrollToBlockAndHighlight(blockIndex);
        if (toastMsg != null && !toastMsg.isEmpty()) toast(toastMsg);
    }

    @Override public void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode) { composerRouter.onSendMessage(typedText, atts, idem, mode); }
    @Override public void onAbortRun() { composerRouter.onAbortRun(); }
    @Override public void onPickFiles() { actions.pickFiles(currentSessionId()); }
    @Override public void onTakePhoto() { actions.takePhoto(currentSessionId()); }
    @Override public void onTakeScreenshot() { actions.takeScreenshot(currentSessionId()); }
    @Override public void onQuickAllowPerm(String permId) { composerRouter.onQuickAllowPerm(permId); }
    @Override public void onBatchAllowPerms(List<String> permIds) { composerRouter.onBatchAllowPerms(permIds); }
    @Override public void onJumpToPerm(String permId) { if (!chatView.scrollToPermId(permId)) toast("正在定位待确认卡片…"); }
    @Override public void onStopBgTask(String taskId) { composerRouter.onStopBgTask(taskId); }
    @Override public void onQueuePromote(String queueId) { io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queuePromote(act, queueId); if (!r.ok()) ui.post(() -> toast("立即发送失败：" + r.message())); }); }
    @Override public void onQueueRemove(String queueId) { io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queueRemove(act, queueId); if (!r.ok()) ui.post(() -> toast("撤销失败：" + r.message())); }); }
    @Override public void onQueueClear(List<String> queueIds) { io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queueClear(act, queueIds); if (!r.ok()) ui.post(() -> toast("清空队列失败：" + r.message())); }); }
    @Override public void onInterruptedContinue(LiveStatusModels.InterruptedRun run) { if (run != null) composerRouter.onSendMessage("上一轮被系统中断了，请从断开的地方接着做完。", List.of(), InterruptedResendHelper.continueIdem(run.id()), "auto", () -> onInterruptedDismiss(run.id()), () -> composer.releaseInterruptedClick(run.id())); }
    @Override public void onInterruptedResend(LiveStatusModels.InterruptedRun run) {
        if (run == null) return;
        if (!run.text().isEmpty()) composer.setInputText(run.text(), true);
        metaSync.applyInterruptedResend(run, dir -> { if (workingDirHandler != null) workingDirHandler.accept(dir); }); onInterruptedDismiss(run.id());
    }
    @Override public void onInterruptedDismiss(String id) {
        if (destroyed || io.isShutdown()) { composer.releaseInterruptedClick(id); return; }
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.dismissInterrupted(act, id);
            if (!r.ok()) ui.post(() -> { if (!destroyed) composer.releaseInterruptedClick(id); });
        });
    }
    @Override public void onChangePermMode(String mode) { composerRouter.onChangePermMode(mode); }
    @Override public void onLoadModelsCatalog(String browseProvider, Consumer<ComposerModels.ModelsCatalog> onLoaded) { composerRouter.onLoadModelsCatalog(browseProvider, onLoaded); }
    @Override public void onSelectSessionModel(String provider, String model, String effort, boolean reset) { metaSync.onSelectSessionModel(provider, model, effort, reset); }
    @Override public void onQuerySlashCommands(Consumer<List<ComposerModels.SlashCommandItem>> onLoaded) { composerRouter.onQuerySlashCommands(onLoaded); }
    @Override public void onQueryFiles(String dir, String query, Consumer<ComposerCodec.FilesPage> onLoaded) { composerRouter.onQueryFiles(dir, query, onLoaded); }
    @Override public void onOpenQuotaHint() { metaSync.onOpenQuotaHint(); }
    @Override public void onOpenUsagePage() { openPageOrFallback("usage", metaSync::onOpenQuotaHint); }
    @Override public boolean onBrowseFiles() { if (openFilesPane == null) return false; openFilesPane.run(); return true; }
    @Override public void onNewSession() { onSwitchToNewChat(); }
    @Override public void onPreviewAttachment(ComposerModels.AttachmentItem att) {
        if (att == null || att.path().isEmpty()) { toast(att != null && !att.name().isEmpty() ? ComposerTextUtil.displayAttachmentName(att.path(), att.name()) : NativeTheme.t("（无详细内容）")); return; }
        String label = ComposerTextUtil.displayAttachmentName(att.path(), att.name());
        if (!att.isImage()) { if (openPathHandler != null) openPathHandler.accept(att.path()); else toast(label.isEmpty() ? att.path() : label); return; }
        ChatLightboxDialog.show(act, new ImageBlock("att:" + att.path(), "", "user", att.path(), "", label, 0, 0, false), chatView.imageLoader(), chatView.currentTheme(), NativePathRouteHelper.LIGHTBOX_SHARE);
    }
    @Override public boolean onLoadAttachmentThumb(String path, int reqPx, Consumer<android.graphics.Bitmap> onLoaded) { return chatView.loadThumb(path, reqPx, onLoaded); }
    @Override public void onTakeScreenshotDelayed(int delaySec) { actions.takeScreenshot(currentSessionId(), delaySec); }
    @Override public void onProjectClick() { metaSync.onProjectClick(isSessionRunning(currentSessionId())); }
    @Override public void onReceiveContentUris(List<android.net.Uri> uris) { if (!destroyed && uris != null && !uris.isEmpty()) actions.uploadUris(uris); }
    @Override public void onOpenCapabilities() {
        if (openCenterPage != null) { openCenterPage.accept("caps", ""); return; }
        String cwd = chatView.controller().store().getState().cwd();
        ThemeDialogHelper.showZeroAnim(ThemeDialogHelper.alertBuilder(act, chatView.currentTheme()).setTitle(NativeTheme.t("能力与工具")).setMessage(NativeTheme.t("工作目录") + "：" + (cwd.isEmpty() ? "-" : cwd) + "\n\n" + NativeTheme.t("输入 / 调用技能和命令")).setPositiveButton(NativeTheme.t("关闭"), null).create(), null);
    }

    private NativeWorkspaceComposerRouter.Host createRouterHost() {
        return new NativeWorkspaceComposerRouter.Host() {
            @Override public String currentSessionId() { return NativeWorkspaceController.this.currentSessionId(); }
            @Override public boolean isDestroyed() { return destroyed; }
            @Override public LiveStatusModels.ActiveRunInfo activeRunForCurrent() { return NativeWorkspaceController.this.activeRunForCurrent(); }
            @Override public LiveStatusModels.PendingPermInfo findPendingPerm(String permId) { return findPendingPermPublic(permId); }
            @Override public void onSwitchToNewChat() { NativeWorkspaceController.this.onSwitchToNewChat(); }
            @Override public void tryAdoptFromSnapshot() { NativeWorkspaceController.this.tryAdoptFromSnapshot(); }
            @Override public void syncStripsAndDrawer() { NativeWorkspaceController.this.syncStripsAndDrawer(); }
            @Override public void toast(String msg) { NativeWorkspaceController.this.toast(msg); }
            @Override public void onLocalPermModeApplied(String mode) { permModeTracker.onLocalGlobalModeChanged(mode); }
            @Override public void onOpenLoginTerminal(String method) { if (openLoginTermHandler != null) openLoginTermHandler.accept(method); }
        };
    }

    private void refreshAccountProviders() {
        if (destroyed || io.isShutdown() || !enableAccountSync) return;
        long ticket = ++accountRead;
        Context appCtx = act.getApplicationContext(), reqCtx = appCtx != null ? appCtx : act;
        io.execute(() -> {
            SettingsProviderClient.ProvidersResult res = SettingsProviderClient.fetchProviders(reqCtx);
            if (!res.ok() || res.data() == null || res.data().activeId().isEmpty()) return;
            SettingsProviderModels.ProvidersData loaded = res.data();
            ui.post(() -> { if (!destroyed && ticket == accountRead) { accountProviders = loaded; syncDrawerAccountInfo(); } });
        });
    }

    public static String resolveDrawerAccountLabel(SettingsProviderModels.ProvidersData accountProviders, String snapshotProvider, boolean en) {
        String id = (accountProviders != null && !accountProviders.activeId().isEmpty())
            ? accountProviders.activeId() : (snapshotProvider == null ? "" : snapshotProvider);
        if (id.isEmpty()) return "";
        var provider = accountProviders == null ? null : accountProviders.find(id);
        return provider == null ? id : provider.localizedLabel(en);
    }

    private void syncDrawerAccountInfo() {
        String label = resolveDrawerAccountLabel(accountProviders, snapshot.provider(), !NativeHostBridge.lang().startsWith("zh"));
        if (!label.isEmpty()) drawer.setAccountInfo(label);
    }

    private void tryAdoptFromSnapshot() {
        String curSid = currentSessionId(), tracked = chatView.controller().trackedRunId();
        LiveStatusModels.ActiveRunInfo run = snapshot.runForSession(curSid, tracked);
        if (run == null || run.sessionId().isEmpty()) return;
        if (curSid.isEmpty()) chatView.controller().adoptSessionFromSnapshot(run.sessionId());
        else if (!curSid.equals(run.sessionId()) && run.id().equals(tracked)) chatView.controller().adoptSwitchedSessionFromSnapshot(curSid, run.sessionId());
    }
    private void toast(String msg) { UiToast.show(act, chatView.currentTheme(), msg); }
}
