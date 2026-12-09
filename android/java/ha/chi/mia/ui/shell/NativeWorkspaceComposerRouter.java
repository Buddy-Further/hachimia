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
        final String projectId = metaSync.pendingProjectIdForSend(ownerSid);
        if (ownerSid.isEmpty()) chatView.controller().beginPendingNewSend();

        io.execute(() -> {
            NativeActionClient.SendResult res = NativeActionClient.sendChat(
                act, fullMsg, idem, ownerSid, follow, pinSnap, cid, mode, projectId);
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