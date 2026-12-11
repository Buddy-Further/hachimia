package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;

import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 响应输入栏发送、斜杠命令、附件与文件补全、权限模式与模型目录选择路由（抽离自 NativeWorkspaceController）。
 */
final class NativeWorkspaceComposerRouter {
    private static final Pattern LOGIN_CMD_RE = Pattern.compile("^/login(?:\\s+(.*))?$", Pattern.CASE_INSENSITIVE);

    interface Host {
        String currentSessionId();
        boolean isDestroyed();
        LiveStatusModels.ActiveRunInfo activeRunForCurrent();
        LiveStatusModels.PendingPermInfo findPendingPerm(String permId);
        void onSwitchToNewChat();
        void tryAdoptFromSnapshot();
        void syncStripsAndDrawer();
        void toast(String msg);
        default void onLocalPermModeApplied(String mode) {}
        default void onOpenLoginTerminal(String method) {}
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final NativeDrawerController drawerCtrl;
    private final NativeSessionMetaSync metaSync;
    private final Host host;
    private final NewChatSendSequencer sendSequencer;
    private long newSendTicket;

    NativeWorkspaceComposerRouter(Activity act, Handler ui, ExecutorService io, NativeChatView chatView,
                                  ComposerView composer, NativeDrawerController drawerCtrl,
                                  NativeSessionMetaSync metaSync, Host host) {
        this.act = act; this.ui = ui; this.io = io; this.chatView = chatView;
        this.composer = composer; this.drawerCtrl = drawerCtrl; this.metaSync = metaSync; this.host = host;
        this.sendSequencer = new NewChatSendSequencer(new NewChatSendSequencer.UiRunner() {
            @Override public void post(Runnable r) { ui.post(r); }
            @Override public NewChatSendSequencer.DelayHandle postDelayed(Runnable r, long delayMs) {
                ui.postDelayed(r, delayMs);
                return () -> ui.removeCallbacks(r);
            }
        });
    }

    void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode) {
        onSendMessage(typedText, atts, idem, mode, null, null);
    }

    void onSendMessage(String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode, Runnable onAccepted) {
        onSendMessage(typedText, atts, idem, mode, onAccepted, null);
    }

    void onSendMessage(
        String typedText, List<ComposerModels.AttachmentItem> atts, String idem, String mode,
        Runnable onAccepted, Runnable onFailed
    ) {
        final AtomicBoolean failedNotified = new AtomicBoolean(false);
        final Runnable notifyFailed = () -> {
            if (onFailed != null && failedNotified.compareAndSet(false, true)) onFailed.run();
        };
        String typed = typedText == null ? "" : typedText.trim();
        if ("/new".equals(typed) || "/clear".equals(typed)) {
            composer.draftStore().dropLost(host.currentSessionId(), idem);
            host.onSwitchToNewChat(); host.toast("已开启新对话"); return;
        }
        Matcher loginMatch = LOGIN_CMD_RE.matcher(typed);
        if (loginMatch.matches()) {
            String sid = host.currentSessionId();
            composer.draftStore().dropLost(sid, idem);
            if (atts != null) {
                for (ComposerModels.AttachmentItem a : atts) composer.addAttachment(sid, a);
            }
            String arg = loginMatch.group(1) == null ? "" : loginMatch.group(1).trim().toLowerCase(Locale.ROOT);
            String loginMethod = ("enterprise".equals(arg) || "console".equals(arg) || "business".equals(arg))
                ? "enterprise" : "personal";
            handleLocalLogin(loginMethod);
            return;
        }
        if (typed.startsWith("/rename ")) {
            String sid = host.currentSessionId(), nextTitle = typed.substring(8).trim();
            composer.draftStore().dropLost(sid, idem);
            if (sid.isEmpty() || nextTitle.isEmpty()) { notifyFailed.run(); host.toast("当前还没有可重命名的会话"); return; }
            if (host.isDestroyed() || io.isShutdown()) { notifyFailed.run(); return; }
            io.execute(() -> {
                NativeDrawerClient.OpResult r = NativeDrawerClient.renameSession(act, sid, nextTitle);
                ui.post(() -> {
                    if (host.isDestroyed()) { notifyFailed.run(); return; }
                    if (r.ok()) { if (onAccepted != null) onAccepted.run(); host.toast("已重命名"); drawerCtrl.onRefreshSessions(); }
                    else { notifyFailed.run(); host.toast(r.error()); }
                });
            });
            return;
        }
        if (host.isDestroyed() || io.isShutdown()) { notifyFailed.run(); return; }
        drawerCtrl.markUserActed();
        final String ownerToken = composer.captureOwnerTokenFor(host.currentSessionId());
        final String fullMsg = ComposerTextUtil.composeSendText(typed, atts);
        final long sendGen = chatView.controller().store().getState().viewGen();
        final String cid = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        if (host.currentSessionId().isEmpty() && chatView.controller().trackedRunId().isEmpty()) {
            chatView.controller().beginPendingNewSend();
        }

        sendSequencer.enqueue(sendGen, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return host.isDestroyed() || io.isShutdown(); }
            @Override public long currentViewGen() { return chatView.controller().store().getState().viewGen(); }
            @Override public String currentSessionId() { return host.currentSessionId(); }
            @Override public String trackedRunId() { return chatView.controller().trackedRunId(); }
            @Override public String followRunId() { return chatView.controller().followRunId(); }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                if (host.isDestroyed() || io.isShutdown()) { notifyFailed.run(); onUiDone.accept(false); return; }
                final long sendTicket = liveSid.isEmpty() ? ++newSendTicket : 0L;
                final Map<String, Object> pinSnap = metaSync.pendingNewPinForSend(liveSid);
                final String projectId = metaSync.pendingProjectIdForSend(liveSid);
                io.execute(() -> {
                    NativeActionClient.SendResult res = NativeActionClient.sendChat(
                        act, fullMsg, idem, liveSid, liveFollow, pinSnap, cid, mode, projectId);
                    ui.post(() -> {
                        if (host.isDestroyed()) { notifyFailed.run(); onUiDone.accept(false); return; }
                        boolean sameGen = chatView.controller().store().getState().viewGen() == sendGen;
                        String effectiveOwnerSid = sameGen && !host.currentSessionId().isEmpty()
                            ? host.currentSessionId()
                            : composer.resolveStorageSessionId(ownerToken);
                        if (res.ok()) {
                            composer.draftStore().dropLost(effectiveOwnerSid, idem);
                            if (onAccepted != null) onAccepted.run();
                            if (sameGen && !res.runId().isEmpty()) {
                                boolean hasActive = host.activeRunForCurrent() != null;
                                if (shouldUpdateTrackedRunId(liveSid, chatView.controller().trackedRunId(), hasActive, res)) {
                                    chatView.controller().setTrackedRunId(res.runId(), true);
                                } else {
                                    chatView.controller().clearAwaitingNewRunId();
                                    if (liveSid.isEmpty() && !res.started() && !res.injected()) {
                                        chatView.controller().setQueuedBlankRunId(res.runId());
                                    }
                                }
                                host.tryAdoptFromSnapshot(); host.syncStripsAndDrawer();
                            } else if (sameGen) {
                                chatView.controller().clearAwaitingNewRunId();
                            }
                            if (res.injected() && !typed.startsWith("/")) host.toast("已插话：当前步骤完成后生效");
                            else if (!res.started() && !res.duplicate()) host.toast("已加入队列，当前轮次结束后发出");
                            onUiDone.accept(true);
                        } else {
                            notifyFailed.run();
                            if (sameGen && liveSid.isEmpty() && sendTicket == newSendTicket
                                    && chatView.controller().trackedRunId().isEmpty()) {
                                chatView.controller().cancelPendingNewSend();
                            }
                            boolean unconfirmed = res.statusCode() == 0;
                            if (decideFailedRestore(sameGen, effectiveOwnerSid, host.currentSessionId()) == FailedRestoreAction.RESTORE_OR_RECOVER) {
                                composer.restoreFailedSend(effectiveOwnerSid, typed, atts, unconfirmed);
                            } else {
                                composer.draftStore().putAway(effectiveOwnerSid, typed, atts);
                            }
                            host.toast((unconfirmed ? "发送结果未确认：" : "发送失败：") + res.error());
                            onUiDone.accept(false);
                        }
                    });
                });
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                notifyFailed.run();
                if (host.isDestroyed()) return;
                String targetSid = composer.resolveStorageSessionId(ownerToken);
                if (switchedAway) {
                    if (decideFailedRestore(false, targetSid, host.currentSessionId()) == FailedRestoreAction.RESTORE_OR_RECOVER) {
                        composer.restoreFailedSend(targetSid, typed, atts, false);
                    } else {
                        composer.draftStore().putAway(targetSid, typed, atts);
                    }
                    host.toast("会话已切换，这条没发");
                    return;
                }
                if (host.currentSessionId().isEmpty() && chatView.controller().trackedRunId().isEmpty()
                        && sendSequencer.isChainIdle()) {
                    chatView.controller().cancelPendingNewSend();
                }
                composer.restoreFailedSend(targetSid, typed, atts, false);
                host.toast(timedOut ? "上一条还没送到网关，这条先没发，稍后再试" : "上一条发送未确认，这条先没发，请重试");
            }
        });
    }

    enum FailedRestoreAction { RESTORE_OR_RECOVER, PUT_AWAY }

    static FailedRestoreAction decideFailedRestore(boolean sameGen, String effectiveOwnerSid, String currentSid) {
        String owner = effectiveOwnerSid == null ? "" : effectiveOwnerSid;
        String cur = currentSid == null ? "" : currentSid;
        return (sameGen || owner.equals(cur)) ? FailedRestoreAction.RESTORE_OR_RECOVER : FailedRestoreAction.PUT_AWAY;
    }

    static boolean shouldUpdateTrackedRunId(String curTrackedRunId, NativeActionClient.SendResult res) {
        return shouldUpdateTrackedRunId("", curTrackedRunId, false, res);
    }

    static boolean shouldUpdateTrackedRunId(
        String curSid, String curTrackedRunId, boolean hasActiveRun, NativeActionClient.SendResult res
    ) {
        return res != null && res.ok() && !res.runId().isEmpty() && !res.injected() && res.started();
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

    record BatchPermOutcome(int okCount, int alreadyHandledCount, int failedCount, String firstError) {}

    static BatchPermOutcome summarizeBatchAllow(List<NativeActionClient.SimpleResult> results) {
        int ok = 0, handled = 0, failed = 0;
        String firstErr = "";
        if (results != null) {
            for (NativeActionClient.SimpleResult r : results) {
                if (r == null) {
                    failed++;
                    if (firstErr.isEmpty()) firstErr = NativeTheme.t("未知错误");
                } else if (r.ok()) {
                    ok++;
                } else if (r.statusCode() == 409) {
                    handled++;
                } else {
                    failed++;
                    if (firstErr.isEmpty() && r.message() != null && !r.message().trim().isEmpty()) {
                        firstErr = r.message().trim();
                    }
                }
            }
        }
        return new BatchPermOutcome(ok, handled, failed, firstErr);
    }

    static String formatBatchAllowFailureToast(BatchPermOutcome outcome) {
        if (outcome == null || outcome.failedCount() <= 0) return "";
        int succeeded = outcome.okCount() + outcome.alreadyHandledCount();
        if (succeeded == 0) {
            return outcome.firstError().isEmpty()
                ? NativeTheme.f("批量允许失败（{0} 项）", outcome.failedCount())
                : NativeTheme.f("批量允许失败（{0} 项）：{1}", outcome.failedCount(), outcome.firstError());
        }
        return outcome.firstError().isEmpty()
            ? NativeTheme.f("已处理 {0} 项，{1} 项允许失败", succeeded, outcome.failedCount())
            : NativeTheme.f("已处理 {0} 项，{1} 项允许失败：{2}", succeeded, outcome.failedCount(), outcome.firstError());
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
            List<NativeActionClient.SimpleResult> results = new ArrayList<>(targets.size());
            for (LiveStatusModels.PendingPermInfo p : targets) {
                results.add(NativeActionClient.answerPerm(act, p.runId(), p.id(), Map.of("behavior", "allow")));
            }
            String errToast = formatBatchAllowFailureToast(summarizeBatchAllow(results));
            if (!errToast.isEmpty()) ui.post(() -> { if (!host.isDestroyed()) host.toast(errToast); });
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
                if (r.ok()) {
                    host.onLocalPermModeApplied(r.mode());
                    host.syncStripsAndDrawer();
                    host.toast("已切换为「" + LiveStatusModels.permissionModeLabel(r.mode()) + "」");
                }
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

    private void handleLocalLogin(String method) {
        if (host.isDestroyed() || io.isShutdown()) return;
        host.toast(NativeTheme.t("正在核对登录状态…"));
        io.execute(() -> {
            NativeActionClient.LoginStartResult r = NativeActionClient.startLogin(act, method);
            ui.post(() -> showLoginResult(method, r));
        });
    }

    private void showLoginResult(String method, NativeActionClient.LoginStartResult r) {
        if (host.isDestroyed() || act.isFinishing() || act.isDestroyed()) return;
        if (r == null || !r.ok()) {
            String err = r != null && !r.message().isEmpty() ? r.message() : NativeTheme.t("启动登录失败");
            host.toast(err);
            return;
        }
        if (r.alreadyLoggedIn()) {
            host.toast(NativeTheme.t("Google 账户已登录"));
            return;
        }
        String url = r.url();
        if (!url.isEmpty() && (url.startsWith("https://") || url.startsWith("http://"))) {
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException ignored) { /* 无可用系统浏览器时仍展示弹窗指引 */ }
        }
        StringBuilder msg = new StringBuilder();
        if (!r.hint().isEmpty()) msg.append(r.hint()).append("\n\n");
        if (!url.isEmpty()) {
            msg.append(NativeTheme.t("在浏览器打开下面的地址完成 Google 授权，拿到授权码后到 设置 → 接口 粘贴提交："))
                .append("\n\n").append(url).append("\n\n");
        } else if (!r.message().isEmpty()) {
            msg.append(r.message()).append("\n\n");
        }
        msg.append(NativeTheme.t("也可以在应用内终端运行 SSH_CONNECTION=1 agy 完成登录。"));
        AlertDialog.Builder b = ThemeDialogHelper.alertBuilder(act, chatView.currentTheme())
            .setTitle(NativeTheme.t("Google Antigravity 订阅登录"))
            .setMessage(msg.toString())
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .setPositiveButton(NativeTheme.t("终端"), (d, w) -> host.onOpenLoginTerminal(method));
        if (!url.isEmpty()) {
            b.setNeutralButton(NativeTheme.t("复制"), (d, w) -> chatView.onCopyText(url, "URL"));
        }
        ThemeDialogHelper.showZeroAnim(b.create(), null);
    }
}