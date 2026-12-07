package ha.chi.mia.ui.composer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.UUID;

/**
 * P2 纯安卓原生打字输入区（0 WebView，讯飞/搜狗/外接键盘全原生零断触）：
 * - 集成权限快捷条 / #run-strip / #queue-strip / #intr-card；
 * - 集成 @ 文件与 / 斜杠命令补全浮层、附件栏、草稿 & lost 7 天留底恢复；
 * - 集成模型与思考强度选择入口、额度条、权限模式快捷标签与忙碌态「停止 / 插话⚡」。
 */
public final class ComposerView extends LinearLayout {
    private static final long DOUBLE_TAP_ABORT_GUARD_MS = 600L;

    private final Context ctx;
    private final ComposerCallbacks callbacks;
    private final DraftStore draftStore;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private NativeTheme theme;

    private final View topDivider;
    private final LinearLayout innerColumn;
    private final ComposerStripsView stripsView;
    private final ComposerCompletionView completionView;
    private final ComposerAttachmentBar attachmentBar;
    private final ComposerCompletionController completionCtrl;
    private final ComposerPillBar pillBar;
    private final ComposerMetaBar metaBar;

    private String currentSessionId = "";
    private boolean busy;
    private long lastSendAt;
    private String lastNonEmptyTyped = "";
    private int insetL, insetR, insetB;

    private final Runnable debouncedSave = this::persistDraftNow;

    public ComposerView(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        this.callbacks = callbacks;
        this.draftStore = new DraftStore(ctx);
        setOrientation(VERTICAL);

        topDivider = new View(ctx);
        addView(topDivider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1))));

        innerColumn = new LinearLayout(ctx);
        innerColumn.setOrientation(VERTICAL);
        innerColumn.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(10));
        addView(innerColumn, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        stripsView = new ComposerStripsView(ctx, theme, callbacks);
        innerColumn.addView(stripsView);

        completionView = new ComposerCompletionView(ctx, theme);
        innerColumn.addView(completionView);

        attachmentBar = new ComposerAttachmentBar(ctx, theme, new ComposerAttachmentBar.Listener() {
            @Override public void onAttachmentsChanged() { syncSendButtons(); scheduleDraftSave(); }
            @Override public void onRestoreRecovery(String text, List<ComposerModels.AttachmentItem> atts) {
                restoreRecoveryContent(text, atts);
            }
        });
        innerColumn.addView(attachmentBar);

        pillBar = new ComposerPillBar(ctx, theme, new ComposerPillBar.Listener() {
            @Override public void onPlusClicked() { ComposerPopups.showAttachMenu(ctx, ComposerView.this.theme, callbacks); }
            @Override public void onInterjectClicked() { triggerSend("inject"); }
            @Override public void onSendOrStopClicked() { ComposerView.this.onSendOrStopClicked(); }
            @Override public void onCtrlEnterPressed() { triggerSend("auto"); }
            @Override public void onUserTextEdited(String v) { handleUserTextEdited(v); }
        });
        innerColumn.addView(pillBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        completionCtrl = new ComposerCompletionController(pillBar.inputEdit(), completionView, callbacks, (next, caret) -> {
            pillBar.setInputTextAtCaret(next, caret);
            syncSendButtons();
            scheduleDraftSave();
        });

        metaBar = new ComposerMetaBar(ctx, theme, callbacks);
        innerColumn.addView(metaBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyTheme(theme);
        loadDraftForSession("");
    }

    public void applySystemInsets(int left, int right, int bottom) {
        int nl = Math.max(0, left), nr = Math.max(0, right), nb = Math.max(0, bottom);
        if (nl == insetL && nr == insetR && nb == insetB) return;
        insetL = nl;
        insetR = nr;
        insetB = nb;
        updateInnerPadding();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw) updateInnerPadding();
    }

    private void updateInnerPadding() {
        int usableW = Math.max(0, getWidth() - insetL - insetR);
        int maxReadW = theme.dp(860);
        int readPad = usableW > maxReadW ? (usableW - maxReadW) / 2 : 0;
        innerColumn.setPadding(insetL + readPad + theme.dp(12), theme.dp(8), insetR + readPad + theme.dp(12), theme.dp(10) + insetB);
    }

    public DraftStore draftStore() { return draftStore; }

    public void setWorkspaceDir(String dir) { completionCtrl.setWorkspaceDir(dir); }

    public void switchSession(String nextSessionId) {
        String next = nextSessionId == null ? "" : nextSessionId;
        if (next.equals(currentSessionId)) return;
        persistDraftNow();
        currentSessionId = next;
        completionCtrl.hide();
        stripsView.resetForSession();
        loadDraftForSession(next);
    }

    public void adoptNewSessionId(String realSessionId) {
        if (realSessionId == null || realSessionId.isEmpty()) return;
        if (currentSessionId.isEmpty()) {
            draftStore.adoptNewSession(realSessionId);
            currentSessionId = realSessionId;
        }
    }

    public void setInputText(String text, boolean focus) {
        pillBar.setInputText(text, true, focus);
        syncSendButtons();
        persistDraftNow();
    }

    public void addAttachment(String ownerSessionId, ComposerModels.AttachmentItem item) {
        if (item == null || item.path().isEmpty()) return;
        String owner = ownerSessionId == null ? "" : ownerSessionId;
        if (!owner.equals(currentSessionId)) {
            draftStore.putAway(owner, "", List.of(item));
            Toast.makeText(ctx, "附件已放入原会话草稿", Toast.LENGTH_SHORT).show();
            return;
        }
        if (attachmentBar.addItem(item)) {
            syncSendButtons();
            scheduleDraftSave();
        }
    }

    public void setUploadingCount(int count) { attachmentBar.setUploadingCount(count); }

    public void restoreFailedSend(String ownerSessionId, String typed, List<ComposerModels.AttachmentItem> atts, boolean unconfirmed) {
        String owner = ownerSessionId == null ? "" : ownerSessionId;
        if (!owner.equals(currentSessionId)) {
            draftStore.putAway(owner, typed, atts);
            return;
        }
        if (pillBar.getInputText().trim().isEmpty() && attachmentBar.isEmpty()) {
            pillBar.setInputText(typed, true, false);
            if (atts != null) {
                for (ComposerModels.AttachmentItem a : atts) attachmentBar.addItem(a);
            }
            syncSendButtons();
            persistDraftNow();
        } else {
            attachmentBar.offerRecovery(unconfirmed ? "↺ 找回未确认消息" : "↺ 找回刚才的草稿", typed, atts);
        }
    }

    public void updateLiveStatus(
        boolean isBusy,
        boolean sealed,
        List<LiveStatusModels.PendingPermInfo> perms,
        List<LiveStatusModels.TaskItem> tasks,
        List<LiveStatusModels.BgTaskInfo> bgList,
        List<LiveStatusModels.QueueEntry> queue,
        LiveStatusModels.InterruptedRun intr
    ) {
        this.busy = isBusy;
        syncSendButtons();
        stripsView.updateState(perms, tasks, bgList, queue, intr, isBusy, sealed);
    }

    public void updateModelAndQuota(ComposerModels.SessionModelInfo info, ComposerModels.QuotaBrief quota) {
        metaBar.updateModelAndQuota(info, quota);
    }

    public void updatePermMode(String mode) {
        metaBar.updatePermMode(mode);
    }

    public boolean dismissOverlaysIfOpen() { return completionCtrl.dismissIfOpen(); }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        setBackgroundColor(theme.surface);
        topDivider.setBackgroundColor(theme.divider);
        stripsView.setTheme(theme);
        completionView.applyTheme(theme);
        attachmentBar.applyTheme(theme);
        pillBar.applyTheme(theme);
        metaBar.applyTheme(theme);
        syncSendButtons();
    }

    public void destroy() {
        persistDraftNow();
        attachmentBar.destroy();
        ui.removeCallbacksAndMessages(null);
    }

    private void handleUserTextEdited(String v) {
        if (!v.isEmpty()) {
            if (v.length() >= lastNonEmptyTyped.length() || !lastNonEmptyTyped.startsWith(v)) lastNonEmptyTyped = v;
            if (!v.trim().isEmpty()) attachmentBar.hideRecovery();
        } else if (lastNonEmptyTyped.trim().length() >= 8) {
            attachmentBar.offerRecovery("↺ 恢复刚才删掉的内容", lastNonEmptyTyped, List.of());
            lastNonEmptyTyped = "";
        }
        syncSendButtons();
        scheduleDraftSave();
        completionCtrl.evaluate();
    }

    private void onSendOrStopClicked() {
        if (hasDraft() || !busy) { triggerSend("auto"); return; }
        if (System.currentTimeMillis() - lastSendAt < DOUBLE_TAP_ABORT_GUARD_MS) return;
        if (callbacks != null) callbacks.onAbortRun();
    }

    private void triggerSend(String mode) {
        if (attachmentBar.uploadingCount() > 0) {
            Toast.makeText(ctx, "还有 " + attachmentBar.uploadingCount() + " 个附件正在上传，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        String typed = pillBar.getInputText().trim();
        List<ComposerModels.AttachmentItem> sentAtts = attachmentBar.snapshot();
        String full = ComposerTextUtil.composeSendText(typed, sentAtts);
        if (full.isEmpty()) return;

        lastSendAt = System.currentTimeMillis();
        lastNonEmptyTyped = "";
        attachmentBar.hideRecovery();
        completionCtrl.hide();

        String idem = draftStore.reuseIdemIfSame(currentSessionId, full);
        if (idem == null || idem.isEmpty()) idem = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        draftStore.keepSent(currentSessionId, typed, sentAtts, idem);

        pillBar.setInputText("", false, false);
        attachmentBar.clearItems();
        syncSendButtons();

        if (callbacks != null) callbacks.onSendMessage(typed, sentAtts, idem, mode);
    }

    private void loadDraftForSession(String sid) {
        ComposerModels.DraftSlot d = draftStore.get(sid);
        pillBar.setInputText(d == null ? "" : d.text(), true, false);
        attachmentBar.setItems(d == null ? List.of() : d.attachments());
        lastNonEmptyTyped = pillBar.getInputText();
        syncSendButtons();
        attachmentBar.hideRecovery();
        ComposerModels.LostSlot lost = draftStore.getAliveLost(sid);
        if (lost != null && pillBar.getInputText().trim().isEmpty() && attachmentBar.isEmpty()) {
            attachmentBar.offerRecovery("↺ 找回上次未确认消息", lost.text(), lost.attachments());
        }
    }

    private void restoreRecoveryContent(String text, List<ComposerModels.AttachmentItem> atts) {
        String cur = pillBar.getInputText();
        String merged = cur.trim().isEmpty() ? text : (cur + "\n\n" + text);
        pillBar.setInputText(merged, true, false);
        for (ComposerModels.AttachmentItem a : atts) attachmentBar.addItem(a);
        syncSendButtons();
        persistDraftNow();
    }

    private void syncSendButtons() {
        pillBar.syncSendButtons(busy, hasDraft());
    }

    private boolean hasDraft() {
        return pillBar.hasDraft(!attachmentBar.isEmpty());
    }

    private void scheduleDraftSave() {
        ui.removeCallbacks(debouncedSave);
        ui.postDelayed(debouncedSave, 400L);
    }

    private void persistDraftNow() {
        ui.removeCallbacks(debouncedSave);
        draftStore.saveDraft(currentSessionId, pillBar.getInputText(), attachmentBar.snapshot());
    }
}
