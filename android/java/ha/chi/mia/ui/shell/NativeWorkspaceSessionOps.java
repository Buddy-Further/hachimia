package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * 封装消息书签、转发、重发与删除确认弹窗操作（抽离自 NativeWorkspaceActions）。
 */
final class NativeWorkspaceSessionOps {
    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Runnable onBookmarksMutated;

    NativeWorkspaceSessionOps(Activity act, Handler ui, ExecutorService io,
                              NativeChatView chatView, ComposerView composer, Runnable onBookmarksMutated) {
        this.act = act; this.ui = ui; this.io = io;
        this.chatView = chatView; this.composer = composer; this.onBookmarksMutated = onBookmarksMutated;
    }

    void handleToggleBookmark(String sessionId, String payload) {
        if (sessionId == null || sessionId.isEmpty()) { toast("请等待首轮回复保存后再添加书签"); return; }
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            String msgId = MiniJson.str(m, "msgId", ""), role = MiniJson.str(m, "role", "assistant"), copyText = MiniJson.str(m, "copyText", "");
            List<String> existing = chatView.controller().bookmarkIdsForMsg(msgId);
            if (!existing.isEmpty()) {
                io.execute(() -> {
                    NativeDrawerClient.OpResult r = NativeDrawerClient.deleteBookmarks(act, existing);
                    ui.post(() -> {
                        if (r.ok()) {
                            toast("已取消书签");
                            chatView.controller().refreshSessionBookmarks();
                            if (onBookmarksMutated != null) onBookmarksMutated.run();
                        } else toast("取消书签失败：" + r.error());
                    });
                });
                return;
            }
            String uuid = DrawerLogic.extractUuidFromMsgId(msgId);
            String head = copyText.trim();
            if (head.length() > 200) head = head.substring(0, 200);
            String excerpt = head.replaceAll("\\s+", " ");
            if (excerpt.length() > 120) excerpt = excerpt.substring(0, 120);
            final String fHead = head, fExcerpt = excerpt;
            io.execute(() -> {
                NativeDrawerClient.AddBookmarkResult r = NativeDrawerClient.addBookmark(act, sessionId, uuid, fHead, role, 0, fExcerpt);
                ui.post(() -> {
                    if (r.ok()) {
                        toast("已添加书签");
                        chatView.controller().refreshSessionBookmarks();
                        if (onBookmarksMutated != null) onBookmarksMutated.run();
                    } else toast(r.statusCode() == 409 ? "该会话书签数量已达上限" : ("添加书签失败：" + r.error()));
                });
            });
        } catch (Exception e) { toast("书签操作失败：" + e.getMessage()); }
    }

    void handleShareMsg(String payload) {
        try {
            String copyText = MiniJson.str(MiniJson.asObj(MiniJson.parse(payload)), "copyText", "");
            if (copyText.isEmpty()) return;
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, copyText);
            act.startActivity(Intent.createChooser(send, NativeTheme.t("转发")));
        } catch (Exception e) { toast(e.getMessage() == null ? "分享失败" : e.getMessage()); }
    }

    void handleResendMsg(String payload) {
        try {
            String copyText = MiniJson.str(MiniJson.asObj(MiniJson.parse(payload)), "copyText", "");
            if (!copyText.isEmpty()) composer.setInputText(copyText, true);
        } catch (Exception ignored) { /* 忽略格式异常的重发负载 */ }
    }

    void handleDeleteMsg(String sessionId, String blockId, String payload) {
        if (sessionId == null || sessionId.isEmpty()) { toast("请等待首轮回复保存后再删除"); return; }
        if (chatView.controller().store().getState().liveStreaming()) { toast(NativeTheme.t("正在生成，等它答完再删")); return; }
        String msgId = "", role = "";
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            msgId = MiniJson.str(m, "msgId", "");
            role = MiniJson.str(m, "role", "");
        } catch (Exception ignored) { /* 降级按 blockId 定位 */ }

        List<UiBlock> blocks = chatView.controller().store().getState().blocks();
        int targetIdx = -1;
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof MsgFooterBlock fb
                    && ((blockId != null && !blockId.isEmpty() && blockId.equals(fb.blockId()))
                        || (!msgId.isEmpty() && msgId.equals(fb.msgId())))) {
                targetIdx = i;
                break;
            }
        }
        if (targetIdx < 0) return;
        MsgFooterBlock targetFooter = (MsgFooterBlock) blocks.get(targetIdx);
        String which = ("user".equals(targetFooter.role()) || "user".equals(role)) ? "user" : "bot";

        int turnUserIdx = "user".equals(which) ? targetIdx : -1;
        MsgFooterBlock turnUserFooter = "user".equals(which) ? targetFooter : null;
        if (!"user".equals(which)) {
            for (int i = targetIdx - 1; i >= 0; i--) {
                if (blocks.get(i) instanceof MsgFooterBlock fb && "user".equals(fb.role())) {
                    turnUserIdx = i; turnUserFooter = fb; break;
                }
            }
        }
        if (turnUserFooter == null) { toast(NativeTheme.f("删除失败：{0}", "找不到对应提问")); return; }
        int afterCount = 0;
        for (int i = turnUserIdx + 1; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof MsgFooterBlock fb && "user".equals(fb.role())) afterCount++;
        }
        final int after = afterCount;
        final String userText = turnUserFooter.copyText(), uuid = DrawerLogic.extractUuidFromMsgId(turnUserFooter.msgId());
        final String replyUuid = "user".equals(which) ? "" : DrawerLogic.extractUuidFromMsgId(targetFooter.msgId());
        String confirmMsg = "user".equals(which) ? NativeTheme.t("确认删除这一轮对话？") : NativeTheme.t("确认删除这条消息？");

        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, chatView.currentTheme())
            .setTitle(NativeTheme.t("删除")).setMessage(confirmMsg)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("删除"), (d, w) -> io.execute(() -> {
                NativeActionClient.SimpleResult r = NativeActionClient.deleteMessage(
                    act, sessionId, userText, after, which, uuid, replyUuid, List.of());
                ui.post(() -> {
                    if (r.ok()) { toast(NativeTheme.t("已删除")); chatView.controller().reloadCurrent(false); }
                    else toast(NativeTheme.f("删除失败：{0}", r.message()));
                });
            }))
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
    }

    private void toast(String msg) { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show(); }
}