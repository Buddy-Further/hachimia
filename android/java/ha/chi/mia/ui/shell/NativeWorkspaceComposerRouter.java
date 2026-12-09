package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;

import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 响应输入栏发送、斜杠命令、附件与文件补全、权限模式与模型目录选择路由（抽离自 NativeWorkspaceController）。
 */
final class NativeWorkspaceComposerRouter {
    interface Host {
        String currentSessionId();
        boolean isDestroyed();
        LiveStatusModels.ActiveRunInfo activeRunForCurrent();
        LiveStatusModels.PendingPermInfo findPendingPerm(String permId);
        void onSwitchToNewChat();
        void tryAdoptFromSnapshot();
        void syncStripsAndDrawer();
        void toast(String msg);
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final NativeDrawerController drawerCtrl;
    private final NativeSessionMetaSync metaSync;
    private final Host host;
    private long newSendTicket;

    NativeWorkspaceComposerRouter(Activity act, Handler ui, ExecutorService io, NativeChatView chatView,
                                  ComposerView composer, NativeDrawerController drawerCtrl,
                                  NativeSessionMetaSync metaSync, Host host) {
        this.act = act; this.ui = ui; this.io = io; this.chatView = chatView;
        this.composer = composer; this.drawerCtrl = drawerCtrl; this.metaSync = metaSync; this.host = host;
    }

    void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode) {
        onSendMessage(typedText, atts, idem, mode, null);
    }

    void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode, Runnable onAccepted) {
        String typed = typedText == null ? "" : typedText.trim();
        if ("/new".equals(typed) || "/clear".equals(typed)) {
            composer.draftStore().dropLost(host.currentSessionId(), idem);
            host.onSwitchToNewChat(); host.toast("已开启新对话"); return;
        }
        if (typed.startsWith("/rename ")) {
            String sid = host.currentSessionId(), nextTitle = typed.substring(8).trim();
            composer.draftStore().dropLost(sid, idem);
            if (sid.isEmpty() || nextTitle.isEmpty()) { host.toast("当前还没有可重命名的会话"); return; }
            if (host.isDestroyed() || io.isShutdown()) return;
            io.execute(() -> {
                NativeDrawerClient.OpResult r = NativeDrawerClient.renameSession(act, sid, nextTitle);
                ui.post(() -> { if (!host.isDestroyed()) { if (r.ok()) { host.toast("已重命名"); drawerCtrl.onRefreshSessions(); } else host.toast(r.error()); } });
            });
            return;
        }
        if (host.isDestroyed() || io.isShutdown()) return;
        final String ownerSid = host.currentSessionId(), fullMsg = ComposerTextUtil.composeSendText(typed, atts);
        final long sendGen = chatView.controller().store().getState().viewGen();
        final long sendTicket = ownerSid.isEmpty() ? ++newSendTicket : 0L;
        final String cid = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String follow = ownerSid.isEmpty() ? chatView.controller().trackedRunId() : "";
        final Map<String, Object> pinSnap = metaSync.pendingNewPinForSend(ownerSid);
        if (ownerSid.isEmpty()) chatView.controller().beginPendingNewSend();

        io.execute(() -> {
            NativeActionClient.SendResult res = NativeActionClient.sendChat(
                act, fullMsg, idem, ownerSid, follow, pinSnap, cid, mode);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                boolean sameGen = chatView.controller().store().getState().viewGen() == sendGen;
                if (res.ok()) {
                    composer.draftStore().dropLost(ownerSid, idem);
                    if (onAccepted != null) onAccepted.run();
                    if (sameGen && !res.runId().isEmpty()) {
                        chatView.controller().setTrackedRunId(res.runId());
                        host.tryAdoptFromSnapshot(); host.syncStripsAndDrawer();
                    }
                    if (res.injected() && !typed.startsWith("/")) host.toast("已插话：当前步骤完成后生效");
                    else if (!res.started() && !res.duplicate()) host.toast("已加入队列，当前轮次结束后发出");
                } else {
                    if (sameGen && ownerSid.isEmpty() && sendTicket == newSendTicket) {
                        chatView.controller().cancelPendingNewSend();
                    }
                    boolean unconfirmed = res.statusCode() == 0;
                    if (sameGen) {
                        composer.restoreFailedSend(ownerSid, typed, atts, unconfirmed);
                    } else if (!ownerSid.isEmpty() && !ownerSid.equals(host.currentSessionId())) {
                        composer.draftStore().putAway(ownerSid, typed, atts);
                    }
                    host.toast((unconfirmed ? "发送结果未确认：" : "发送失败：") + res.error());
                }
            });
        });
    }

    void onAbortRun() {
        LiveStatusModels.ActiveRunInfo run = host.activeRunForCurrent();
        if (run == null) return;
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.abortRun(act, run.id());
            ui.post(() -> host.toast(r.ok() ? "已发送停止指令" : ("停止失败：" + r.message())));
        });
    }

    void onQuickAllowPerm(String permId) {
        LiveStatusModels.PendingPermInfo p = host.findPendingPerm(permId);
        if (p == null) return;
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.answerPerm(act, p.runId(), p.id(), Map.of("behavior", "allow"));
            ui.post(() -> { if (!r.ok() && r.statusCode() != 409) host.toast("允许失败：" + r.message()); });
        });
    }

    void onBatchAllowPerms(List<String> permIds) {
        if (permIds == null || permIds.isEmpty()) return;
        List<LiveStatusModels.PendingPermInfo> targets = new ArrayList<>();
        for (String id : permIds) {
            LiveStatusModels.PendingPermInfo p = host.findPendingPerm(id);
            if (p != null && p.isSimpleBatchAllowable()) targets.add(p);
        }
        if (targets.isEmpty()) return;
        io.execute(() -> {
            for (LiveStatusModels.PendingPermInfo p : targets) NativeActionClient.answerPerm(act, p.runId(), p.id(), Map.of("behavior", "allow"));
        });
    }

    void onStopBgTask(String taskId) {
        LiveStatusModels.ActiveRunInfo run = host.activeRunForCurrent();
        String runId = run == null ? "" : run.id(), sid = host.currentSessionId();
        io.execute(() -> {
            NativeActionClient.SimpleResult r = NativeActionClient.stopBgTask(act, runId, sid, taskId);
            ui.post(() -> { if (!r.ok()) host.toast("停止后台任务失败：" + r.message()); });
        });
    }

    void onChangePermMode(String mode) {
        io.execute(() -> {
            NativeActionClient.PermModeResult r = NativeActionClient.setPermMode(act, mode);
            ui.post(() -> {
                if (r.ok()) { composer.updatePermMode(r.mode()); host.toast("已切换为「" + LiveStatusModels.permissionModeLabel(r.mode()) + "」"); }
                else host.toast("切换权限模式失败：" + r.error());
            });
        });
    }

    void onLoadModelsCatalog(String browseProvider, Consumer<ComposerModels.ModelsCatalog> onLoaded) {
        metaSync.onLoadModelsCatalog(browseProvider, onLoaded);
    }

    void onQuerySlashCommands(Consumer<List<ComposerModels.SlashCommandItem>> onLoaded) {
        io.execute(() -> {
            List<ComposerModels.SlashCommandItem> list = NativeActionClient.fetchSlashCommands(act);
            ui.post(() -> { if (!host.isDestroyed() && onLoaded != null) onLoaded.accept(list); });
        });
    }

    void onQueryFiles(String dir, String query, Consumer<ComposerCodec.FilesPage> onLoaded) {
        io.execute(() -> {
            ComposerCodec.FilesPage page = NativeActionClient.listFiles(act, dir, query);
            ui.post(() -> { if (!host.isDestroyed() && onLoaded != null) onLoaded.accept(page); });
        });
    }
}