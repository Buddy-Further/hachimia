package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import ha.chi.mia.ui.theme.UiToast;

import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;

/**
 * 封装消息书签、转发、重发与删除确认弹窗操作（抽离自 NativeWorkspaceActions）。
 */
final class NativeWorkspaceSessionOps {
    private static final Map<NativeChatView, WeakReference<NativeWorkspaceSessionOps>> ACTIVE_BANNERS = new WeakHashMap<>();

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Runnable onBookmarksMutated;
    private final Set<String> pendingBookmarkMsgs = new HashSet<>();
    private View undoBanner;
    private Runnable dismissUndoTask;

    NativeWorkspaceSessionOps(Activity act, Handler ui, ExecutorService io,
                              NativeChatView chatView, ComposerView composer, Runnable onBookmarksMutated) {
        this.act = act; this.ui = ui; this.io = io;
        this.chatView = chatView; this.composer = composer; this.onBookmarksMutated = onBookmarksMutated;
    }

    void handleToggleBookmark(String sessionId, String blockId, String payload) {
        handleToggleBookmark(sessionId, blockId, payload, "");
    }

    void handleToggleBookmark(String sessionId, String blockId, String payload, String fallbackRunId) {
        if (sessionId == null || sessionId.isEmpty()) { toast("请等待首轮回复保存后再添加书签"); return; }
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            String msgId = MiniJson.str(m, "msgId", ""), role = MiniJson.str(m, "role", "assistant"), copyText = MiniJson.str(m, "copyText", "");
            if (msgId.isEmpty() || !pendingBookmarkMsgs.add(msgId)) return;
            List<String> existing = chatView.controller().bookmarkIdsForMsg(msgId);
            if (!existing.isEmpty()) {
                io.execute(() -> {
                    NativeDrawerClient.OpResult r = NativeDrawerClient.deleteBookmarks(act, existing);
                    ui.post(() -> {
                        pendingBookmarkMsgs.remove(msgId);
                        if (r.ok()) {
                            for (String bmId : existing) chatView.controller().removeBookmarkLocally(sessionId, bmId, msgId);
                            chatView.refreshFootersForBookmarks();
                            toast("已取消书签");
                            chatView.controller().refreshSessionBookmarks();
                            if (onBookmarksMutated != null) onBookmarksMutated.run();
                        } else toast("取消书签失败：" + r.error());
                    });
                });
                return;
            }
            String uuid = DrawerLogic.extractUuidFromMsgId(msgId);
            String activeRunId = chatView.controller().store().getState().liveStreaming()
                ? ((fallbackRunId != null && !fallbackRunId.isEmpty()) ? fallbackRunId : chatView.controller().trackedRunId())
                : "";
            int nth = uuid.isEmpty()
                ? DrawerLogic.countLaterBookmarkMatches(chatView.controller().store().getState().blocks(), blockId, role, copyText, activeRunId)
                : 0;
            String head = copyText.trim();
            if (head.length() > 200) head = head.substring(0, 200);
            String excerpt = head.replaceAll("\\s+", " ");
            if (excerpt.length() > 120) excerpt = excerpt.substring(0, 120);
            final String fHead = head, fExcerpt = excerpt;
            io.execute(() -> {
                NativeDrawerClient.AddBookmarkResult r = NativeDrawerClient.addBookmark(act, sessionId, uuid, fHead, role, 0, fExcerpt, nth);
                ui.post(() -> {
                    pendingBookmarkMsgs.remove(msgId);
                    if (r.ok()) {
                        if (r.item() != null) chatView.controller().bindBookmarkLocally(sessionId, msgId, r.item());
                        chatView.refreshFootersForBookmarks();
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
        String confirmMsg = deleteConfirmMessage(which);

        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, chatView.currentTheme())
            .setTitle(NativeTheme.t("删除")).setMessage(confirmMsg)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("删除"), (d, w) -> io.execute(() -> {
                NativeActionClient.SimpleResult r = NativeActionClient.deleteMessage(
                    act, sessionId, userText, after, which, uuid, replyUuid, List.of());
                ui.post(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (r.ok()) {
                        String undoToken = "";
                        try {
                            undoToken = MiniJson.str(MiniJson.asObj(MiniJson.parse(r.rawBody())), "undo", "");
                        } catch (Exception ignored) { /* 无 undo 字段时仅刷新列表 */ }
                        boolean sameSession = sessionId.equals(chatView.controller().store().getState().sessionId());
                        if (sameSession) chatView.controller().reloadCurrent(false);
                        if (sameSession && !undoToken.isEmpty()) showUndoBanner(sessionId, undoToken);
                        else toast(NativeTheme.t("已删除"));
                    } else toast(NativeTheme.f("删除失败：{0}", r.message()));
                });
            }))
            .create();
        ThemeDialogHelper.showZeroAnim(dlg);
    }

    static String deleteConfirmMessage(String which) {
        return "user".equals(which)
            ? NativeTheme.t("删掉这条提问？（它的回复保留）")
            : NativeTheme.t("删掉这条回复？（连同工具调用和结果一起删）");
    }

    static void dismissUndoBannerFor(NativeChatView view) {
        if (view == null) return;
        WeakReference<NativeWorkspaceSessionOps> ref = ACTIVE_BANNERS.remove(view);
        NativeWorkspaceSessionOps ops = ref == null ? null : ref.get();
        if (ops != null) ops.dismissUndoBanner();
    }

    void dismissUndoBanner() {
        WeakReference<NativeWorkspaceSessionOps> cur = ACTIVE_BANNERS.get(chatView);
        if (cur != null && cur.get() == this) ACTIVE_BANNERS.remove(chatView);
        if (dismissUndoTask != null) {
            ui.removeCallbacks(dismissUndoTask);
            dismissUndoTask = null;
        }
        if (undoBanner != null) {
            if (undoBanner.getParent() instanceof ViewGroup parent) parent.removeView(undoBanner);
            undoBanner = null;
        }
    }

    private void showUndoBanner(String sessionId, String undoToken) {
        if (act.isFinishing() || act.isDestroyed()) return;
        dismissUndoBanner();
        NativeTheme theme = chatView.currentTheme();
        LinearLayout banner = new LinearLayout(act);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface);
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(12f)));
        bg.setStroke(theme.borderPx(1f), theme.border);
        banner.setBackground(bg);
        banner.setElevation(theme.dpF(4f));

        TextView label = new TextView(act);
        label.setText(NativeTheme.t("已删除该消息"));
        label.setTextColor(theme.fg);
        label.setTextSize(13.5f);
        banner.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView undoBtn = new TextView(act);
        undoBtn.setText(NativeTheme.t("撤销"));
        undoBtn.setTextColor(theme.accent);
        undoBtn.setTextSize(13.5f);
        undoBtn.setPaddingRelative(theme.dp(14), theme.dp(4), theme.dp(4), theme.dp(4));
        undoBtn.setOnClickListener(v -> {
            undoBtn.setEnabled(false);
            dismissUndoBanner();
            if (io.isShutdown()) return;
            io.execute(() -> {
                NativeActionClient.SimpleResult ur = NativeActionClient.undoDelete(act, sessionId, undoToken);
                ui.post(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (ur.ok()) {
                        if (sessionId.equals(chatView.controller().store().getState().sessionId())) {
                            chatView.controller().reloadCurrent(false);
                        }
                        toast(NativeTheme.t("已恢复"));
                    } else {
                        toast(NativeTheme.f("撤销失败：{0}", ur.message()));
                    }
                });
            });
        });
        banner.addView(undoBtn);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int margin = theme.dp(14);
        lp.setMargins(margin, 0, margin, margin);
        chatView.addView(banner, lp);
        undoBanner = banner;
        ACTIVE_BANNERS.put(chatView, new WeakReference<>(this));
        dismissUndoTask = this::dismissUndoBanner;
        ui.postDelayed(dismissUndoTask, 5000L);
    }

    private void toast(String msg) { UiToast.show(act, chatView.currentTheme(), msg); }
}