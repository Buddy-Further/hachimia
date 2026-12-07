package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import ha.chi.mia.ui.composer.ComposerCallbacks;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * P2 工作台总业务协调器：处理发送/停止/插话/权限/队列/中断/模型额度与实时事件派发，抽屉操作委托 NativeDrawerController。
 */
final class NativeWorkspaceController implements ComposerCallbacks, NativeChatController.GlobalListener, NativeDrawerController.Host, NativeSessionMetaSync.Host {
    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "native-ws-io");
        t.setDaemon(true);
        return t;
    });

    private final SessionDrawerView drawer;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Runnable onCloseDrawerIfOverlay;
    private final NativeDrawerController drawerCtrl;
    private final NativeWorkspaceActions actions;
    private final NativeSessionMetaSync metaSync;

    private volatile boolean destroyed;
    private LiveStatusModels.LiveSnapshot snapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private List<LiveStatusModels.TaskItem> currentTasks = List.of();

    NativeWorkspaceController(
        Activity act,
        SessionDrawerView drawer,
        NativeChatView chatView,
        ComposerView composer,
        Runnable onCloseDrawerIfOverlay
    ) {
        this.act = act;
        this.drawer = drawer;
        this.chatView = chatView;
        this.composer = composer;
        this.onCloseDrawerIfOverlay = onCloseDrawerIfOverlay;
        this.drawerCtrl = new NativeDrawerController(act, ui, io, drawer, chatView, this);
        this.actions = new NativeWorkspaceActions(act, ui, io, chatView, composer, drawerCtrl::onLoadBookmarks);
        this.metaSync = new NativeSessionMetaSync(act, ui, io, chatView, composer, this);
        chatView.controller().setGlobalListener(this);
    }

    DrawerCallbacks drawerCallbacks() { return drawerCtrl; }
    ComposerModels.QuotaBrief quotaBrief() { return metaSync.quotaBrief(); }
    void boot() { drawerCtrl.onRefreshSessions(); metaSync.refreshPermModeAndQuota(); metaSync.refreshSessionModel(); }
    void onHostResume() { if (!destroyed) drawerCtrl.onRefreshSessions(); }
    boolean onActivityResult(int req, int res, Intent data) { return actions.onActivityResult(req, res, data); }

    void onBlockActionFromShell(String action, String blockId, String payload) {
        LiveStatusModels.ActiveRunInfo run = activeRunForCurrent();
        actions.handleBlockAction(action, blockId, payload, currentSessionId(), run == null ? "" : run.id());
    }

    LiveStatusModels.PendingPermInfo findPendingPermPublic(String permId) {
        if (permId == null || permId.isEmpty()) return null;
        for (LiveStatusModels.ActiveRunInfo r : snapshot.runs()) {
            for (LiveStatusModels.PendingPermInfo p : r.perms()) {
                if (permId.equals(p.id())) return p;
            }
        }
        return null;
    }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    @Override public String currentSessionId() { return chatView.controller().store().getState().sessionId(); }
    @Override public boolean isDestroyed() { return destroyed; }
    @Override public void onWorkspaceDirDetected(String ws) { composer.setWorkspaceDir(ws); }

    @Override
    public void onSwitchToNewChat() {
        metaSync.clearPendingNewPin();
        currentTasks = List.of();
        drawer.setActiveSessionId("");
        composer.switchSession("");
        chatView.openNewConversation();
        syncStripsAndDrawer();
        metaSync.refreshSessionModel();
        if (onCloseDrawerIfOverlay != null) onCloseDrawerIfOverlay.run();
    }

    @Override
    public void onSwitchToSession(SessionSummary summary, String searchQuery) {
        if (summary == null) return;
        currentTasks = List.of();
        drawer.setActiveSessionId(summary.id());
        composer.switchSession(summary.id());
        if (!summary.cwd().isEmpty()) composer.setWorkspaceDir(summary.cwd());
        if (searchQuery != null && !searchQuery.isEmpty()) chatView.openSessionWithSearch(summary, searchQuery);
        else chatView.openSession(summary);
        syncStripsAndDrawer();
        metaSync.refreshSessionModel();
        if (onCloseDrawerIfOverlay != null) onCloseDrawerIfOverlay.run();
    }

    @Override
    public void onSwitchToBookmark(DrawerModels.BookmarkItem bm) {
        if (bm == null || bm.sid().isEmpty()) return;
        currentTasks = List.of();
        SessionSummary target = new SessionSummary(
            bm.sid(), bm.title().isEmpty() ? "(无标题)" : bm.title(), bm.at(), 0L, false, 0, "");
        drawer.setActiveSessionId(bm.sid());
        composer.switchSession(bm.sid());
        chatView.openSessionAtBookmark(target, bm);
        syncStripsAndDrawer();
        metaSync.refreshSessionModel();
        if (onCloseDrawerIfOverlay != null) onCloseDrawerIfOverlay.run();
    }

    private LiveStatusModels.ActiveRunInfo activeRunForCurrent() {
        return snapshot.runForSession(currentSessionId(), chatView.controller().trackedRunId());
    }

    private void syncStripsAndDrawer() {
        String sid = currentSessionId();
        String tracked = chatView.controller().trackedRunId();
        LiveStatusModels.ActiveRunInfo run = snapshot.runForSession(sid, tracked);
        boolean busy = run != null && !run.idle();
        boolean sealed = run != null && run.sealed();
        List<LiveStatusModels.PendingPermInfo> perms = snapshot.pendingPermsForSession(sid, tracked);
        chatView.setHasPendingPerm(!perms.isEmpty());
        composer.updateLiveStatus(
            busy, sealed,
            perms,
            currentTasks,
            snapshot.bgTasksForSession(sid, tracked),
            snapshot.queueForSession(sid, tracked),
            snapshot.interruptedForSession(sid)
        );
        drawer.setLiveSnapshot(snapshot);
        if (run != null && !run.permMode().isEmpty()) composer.updatePermMode(run.permMode());
    }

    @Override
    public void onGlobalStreamEvent(NativeStreamEvent ev) {
        if (destroyed || ev == null) return;
        if (ev instanceof NativeStreamEvent.Hello h) {
            snapshot = h.snapshot();
            tryAdoptFromSnapshot();
            syncStripsAndDrawer();
            chatView.refreshInteractiveBlocks();
        } else if (ev instanceof NativeStreamEvent.StateSnapshot ss) {
            snapshot = ss.snapshot();
            tryAdoptFromSnapshot();
            syncStripsAndDrawer();
            chatView.refreshInteractiveBlocks();
        } else if (ev instanceof NativeStreamEvent.TasksUpdate tu) {
            if (tu.sessionId().isEmpty() || tu.sessionId().equals(currentSessionId())) {
                currentTasks = tu.tasks();
                syncStripsAndDrawer();
            }
        } else if (ev instanceof NativeStreamEvent.PermModeChanged pm) {
            composer.updatePermMode(pm.mode());
        } else if (ev instanceof NativeStreamEvent.SessionModelChanged sm) {
            if (sm.sessionId().equals(currentSessionId())) metaSync.refreshSessionModel();
        } else if (ev instanceof NativeStreamEvent.SessionMeta || ev instanceof NativeStreamEvent.SessionsChanged) {
            drawerCtrl.onRefreshSessions();
        }
    }

    @Override
    public void onSessionAdopted(String newSessionId) {
        composer.adoptNewSessionId(newSessionId);
        drawer.setActiveSessionId(newSessionId);
        metaSync.clearPendingNewPin();
        drawerCtrl.onRefreshSessions();
        metaSync.refreshSessionModel();
    }

    @Override public void onAgentsUpdated() { chatView.refreshInteractiveBlocks(); }
    @Override public void onBookmarksUpdated() { chatView.refreshFootersForBookmarks(); }

    @Override
    public void onJumpLanded(int blockIndex, String toastMsg) {
        if (blockIndex >= 0) chatView.scrollToBlockPosition(blockIndex);
        if (toastMsg != null && !toastMsg.isEmpty()) toast(toastMsg);
    }

    @Override
    public void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode) {
        String typed = typedText == null ? "" : typedText.trim();
        if ("/new".equals(typed) || "/clear".equals(typed)) {
            composer.draftStore().dropLost(currentSessionId(), idem);
            onSwitchToNewChat();
            toast("已开启新对话");
            return;
        }
        if (typed.startsWith("/rename ")) {
            String sid = currentSessionId();
            String nextTitle = typed.substring(8).trim();
            composer.draftStore().dropLost(sid, idem);
            if (sid.isEmpty() || nextTitle.isEmpty()) { toast("当前还没有可重命名的会话"); return; }
            io.execute(() -> {
                NativeDrawerClient.OpResult r = NativeDrawerClient.renameSession(act, sid, nextTitle);
                ui.post(() -> { if (r.ok()) { toast("已重命名"); drawerCtrl.onRefreshSessions(); } else toast(r.error()); });
            });
            return;
        }
        final String ownerSid = currentSessionId();
        final String fullMsg = ComposerTextUtil.composeSendText(typed, atts);
        final String cid = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String follow = ownerSid.isEmpty() ? chatView.controller().trackedRunId() : "";
        final Map<String, Object> pinSnap = metaSync.pendingNewPinForSend(ownerSid);
        if (ownerSid.isEmpty()) chatView.controller().beginPendingNewSend();

        io.execute(() -> {
            NativeActionClient.SendResult res = NativeActionClient.sendChat(
                act, fullMsg, idem, ownerSid, follow, pinSnap, cid, mode);
            ui.post(() -> {
                if (destroyed) return;
                if (res.ok()) {
                    composer.draftStore().dropLost(ownerSid, idem);
                    if (!res.runId().isEmpty()) {
                        chatView.controller().setTrackedRunId(res.runId());
                        tryAdoptFromSnapshot();
                        syncStripsAndDrawer();
                    }
                    if (res.injected() && !typed.startsWith("/")) toast("已插话：当前步骤完成后生效");
                    else if (!res.started() && !res.duplicate()) toast("已加入队列，当前轮次结束后发出");
                } else {
                    chatView.controller().cancelPendingNewSend();
                    boolean unconfirmed = res.statusCode() == 0;
                    composer.restoreFailedSend(ownerSid, typed, atts, unconfirmed);
                    toast((unconfirmed ? "发送结果未确认：" : "发送失败：") + res.error());
                }
            });
        });
    }

    @Override
    public void onAbortRun() {
        LiveStatusModels.ActiveRunInfo run = activeRunForCurrent();
        if (run == null) return;
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.abortRun(act, run.id());
            ui.post(() -> toast(r.ok() ? "已发送停止指令" : ("停止失败：" + r.message())));
        });
    }

    @Override public void onPickFiles() { actions.pickFiles(currentSessionId()); }
    @Override public void onTakePhoto() { actions.takePhoto(currentSessionId()); }
    @Override public void onTakeScreenshot() { actions.takeScreenshot(currentSessionId()); }

    @Override
    public void onQuickAllowPerm(String permId) {
        LiveStatusModels.PendingPermInfo p = findPendingPermPublic(permId);
        if (p == null) return;
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.answerPerm(act, p.runId(), p.id(), Map.of("behavior", "allow"));
            ui.post(() -> { if (!r.ok() && r.statusCode() != 409) toast("允许失败：" + r.message()); });
        });
    }

    @Override
    public void onBatchAllowPerms(List<String> permIds) {
        if (permIds == null || permIds.isEmpty()) return;
        List<LiveStatusModels.PendingPermInfo> targets = new ArrayList<>();
        for (String id : permIds) {
            LiveStatusModels.PendingPermInfo p = findPendingPermPublic(id);
            if (p != null && p.isSimpleBatchAllowable()) targets.add(p);
        }
        if (targets.isEmpty()) return;
        io.execute(() -> {
            for (LiveStatusModels.PendingPermInfo p : targets) {
                NativeActionClient.answerPerm(act, p.runId(), p.id(), Map.of("behavior", "allow"));
            }
        });
    }

    @Override public void onJumpToPerm(String permId) { if (!chatView.scrollToPermId(permId)) toast("正在定位待确认卡片…"); }

    @Override
    public void onStopBgTask(String taskId) {
        LiveStatusModels.ActiveRunInfo run = activeRunForCurrent();
        String runId = run == null ? "" : run.id();
        String sid = currentSessionId();
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.stopBgTask(act, runId, sid, taskId);
            ui.post(() -> { if (!r.ok()) toast("停止后台任务失败：" + r.message()); });
        });
    }

    @Override public void onQueuePromote(String queueId) {
        io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queuePromote(act, queueId); if (!r.ok()) ui.post(() -> toast("立即发送失败：" + r.message())); });
    }
    @Override public void onQueueRemove(String queueId) {
        io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queueRemove(act, queueId); if (!r.ok()) ui.post(() -> toast("撤销失败：" + r.message())); });
    }
    @Override public void onQueueClear(List<String> queueIds) {
        io.execute(() -> { NativeActionClient.SimpleResult r = NativeActionClient.queueClear(act, queueIds); if (!r.ok()) ui.post(() -> toast("清空队列失败：" + r.message())); });
    }
    @Override public void onInterruptedContinue(LiveStatusModels.InterruptedRun run) {
        onSendMessage("上一轮被系统中断了，请从断开的地方接着做完。", List.of(), "", "auto");
        onInterruptedDismiss(run.id());
    }
    @Override public void onInterruptedResend(LiveStatusModels.InterruptedRun run) { composer.setInputText(run.text(), true); onInterruptedDismiss(run.id()); }
    @Override public void onInterruptedDismiss(String id) { io.execute(() -> NativeActionClient.dismissInterrupted(act, id)); }

    @Override
    public void onChangePermMode(String mode) {
        io.execute(() -> {
            NativeActionClient.PermModeResult r = NativeActionClient.setPermMode(act, mode);
            ui.post(() -> {
                if (r.ok()) {
                    composer.updatePermMode(r.mode());
                    toast("已切换为「" + LiveStatusModels.permissionModeLabel(r.mode()) + "」");
                } else toast("切换权限模式失败：" + r.error());
            });
        });
    }

    @Override
    public void onLoadModelsCatalog(String browseProvider, Consumer<ComposerModels.ModelsCatalog> onLoaded) {
        metaSync.onLoadModelsCatalog(browseProvider, onLoaded);
    }

    @Override
    public void onSelectSessionModel(String provider, String model, String effort, boolean reset) {
        metaSync.onSelectSessionModel(provider, model, effort, reset);
    }

    @Override
    public void onQuerySlashCommands(Consumer<List<ComposerModels.SlashCommandItem>> onLoaded) {
        io.execute(() -> {
            List<ComposerModels.SlashCommandItem> list = NativeActionClient.fetchSlashCommands(act);
            ui.post(() -> { if (!destroyed && onLoaded != null) onLoaded.accept(list); });
        });
    }

    @Override
    public void onQueryFiles(String dir, String query, Consumer<ComposerCodec.FilesPage> onLoaded) {
        io.execute(() -> {
            ComposerCodec.FilesPage page = NativeActionClient.listFiles(act, dir, query);
            ui.post(() -> { if (!destroyed && onLoaded != null) onLoaded.accept(page); });
        });
    }

    @Override public void onOpenQuotaHint() { metaSync.onOpenQuotaHint(); }

    private void tryAdoptFromSnapshot() {
        if (!currentSessionId().isEmpty()) return;
        LiveStatusModels.ActiveRunInfo run = snapshot.runForSession("", chatView.controller().trackedRunId());
        if (run != null && !run.sessionId().isEmpty()) chatView.controller().adoptSessionFromSnapshot(run.sessionId());
    }

    private void toast(String msg) { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show(); }
}
