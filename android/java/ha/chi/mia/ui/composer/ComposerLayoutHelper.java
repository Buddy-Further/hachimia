package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.UUID;

/**
 * ComposerView 排版内边距、分割线、草稿同步与输入插槽辅助器。
 */
final class ComposerLayoutHelper {
    private ComposerLayoutHelper() {}

    static void applyReadingPadding(
        LinearLayout innerColumn, NativeTheme theme, int widthPx, int maxReadW, int insetL, int insetR, int insetB
    ) {
        int usableW = Math.max(0, widthPx - insetL - insetR);
        int readPad = usableW > maxReadW ? (usableW - maxReadW) / 2 : 0;
        int padL = insetL + readPad + theme.dp(12), padT = theme.dp(10);
        int padR = insetR + readPad + theme.dp(12), padB = theme.dp(8) + insetB;
        if (innerColumn.getPaddingLeft() != padL || innerColumn.getPaddingTop() != padT
            || innerColumn.getPaddingRight() != padR || innerColumn.getPaddingBottom() != padB) {
            innerColumn.setPadding(padL, padT, padR, padB);
        }
    }

    static void applyTopDivider(View topDivider, NativeTheme theme, boolean showTopBorder) {
        int lineH = Math.max(1, theme.dp(1));
        ViewGroup.LayoutParams dlp = topDivider.getLayoutParams();
        if (dlp != null && dlp.height != lineH) {
            dlp.height = lineH;
            topDivider.setLayoutParams(dlp);
        }
        topDivider.setVisibility(View.VISIBLE);
        topDivider.setBackgroundColor(showTopBorder ? theme.tokens.border : Color.TRANSPARENT);
    }

    static void insertAtTrigger(ComposerPillBar pillBar) {
        EditText edit = pillBar.inputEdit();
        Editable ed = edit.getText();
        String cur = ed == null ? "" : ed.toString();
        int rawStart = edit.getSelectionStart(), rawEnd = edit.getSelectionEnd();
        int start = rawStart < 0 ? cur.length() : Math.min(rawStart, cur.length());
        int end = rawEnd < 0 ? start : Math.min(rawEnd, cur.length());
        if (start > end) { int tmp = start; start = end; end = tmp; }
        String ins = (start > 0 && !Character.isWhitespace(cur.charAt(start - 1))) ? " @" : "@";
        pillBar.setInputTextAtCaret(cur.substring(0, start) + ins + cur.substring(end), start + ins.length());
        edit.requestFocus();
    }

    static String buildSlashCommandText(String cur, String cmd) {
        String trimmed = cur == null ? "" : cur.replaceFirst("^\\s+", "");
        return trimmed.isEmpty() ? (cmd + " ") : (cmd + " " + trimmed);
    }

    static boolean restoreFailedSend(
        DraftStore draftStore, ComposerPillBar pillBar, ComposerAttachmentBar attachmentBar,
        String currentSessionId, String ownerSessionId, String typed,
        List<ComposerModels.AttachmentItem> atts, boolean unconfirmed
    ) {
        String owner = ownerSessionId == null ? "" : ownerSessionId;
        if (!owner.equals(currentSessionId)) {
            draftStore.putAway(owner, typed, atts);
            return false;
        }
        if (pillBar.getInputText().trim().isEmpty() && attachmentBar.isEmpty()) {
            pillBar.setInputText(typed, true, false);
            if (atts != null) for (ComposerModels.AttachmentItem a : atts) attachmentBar.addItem(a);
            return true;
        }
        attachmentBar.offerRecovery(NativeTheme.t(unconfirmed ? "找回未确认消息" : "找回刚才的草稿"), typed, atts);
        return false;
    }

    static String loadDraftForSession(
        DraftStore draftStore, ComposerPillBar pillBar, ComposerAttachmentBar attachmentBar, String sid
    ) {
        ComposerModels.DraftSlot d = draftStore.get(sid);
        pillBar.setInputText(d == null ? "" : d.text(), true, false);
        attachmentBar.setItems(d == null ? List.of() : d.attachments());
        String lastNonEmpty = pillBar.getInputText();
        attachmentBar.hideRecovery();
        ComposerModels.LostSlot lost = draftStore.getAliveLost(sid);
        if (lost != null && pillBar.getInputText().trim().isEmpty() && attachmentBar.isEmpty()) {
            attachmentBar.offerRecovery(NativeTheme.t("找回上次未确认消息"), lost.text(), lost.attachments());
        }
        return lastNonEmpty;
    }

    static void restoreRecoveryContent(
        ComposerPillBar pillBar, ComposerAttachmentBar attachmentBar, String text, List<ComposerModels.AttachmentItem> atts
    ) {
        String add = text == null ? "" : text;
        if (!add.trim().isEmpty()) {
            String cur = pillBar.getInputText();
            pillBar.setInputText(cur.trim().isEmpty() ? add : (cur + "\n\n" + add), true, false);
        }
        if (atts != null) for (ComposerModels.AttachmentItem a : atts) attachmentBar.addItem(a);
    }

    static String trackUserEdit(ComposerAttachmentBar attachmentBar, String v, String lastNonEmptyTyped) {
        if (!v.isEmpty()) {
            String next = (v.length() >= lastNonEmptyTyped.length() || !lastNonEmptyTyped.startsWith(v))
                ? v : lastNonEmptyTyped;
            if (!v.trim().isEmpty()) attachmentBar.hideRecovery();
            return next;
        }
        if (lastNonEmptyTyped.trim().length() >= 8) {
            attachmentBar.offerRecovery(NativeTheme.t("↩ 恢复刚清空的草稿"), lastNonEmptyTyped, List.of());
            return "";
        }
        return lastNonEmptyTyped;
    }

    static String prepareSendIdem(
        Context ctx, DraftStore draftStore, ComposerPillBar pillBar, ComposerAttachmentBar attachmentBar,
        ComposerCompletionController completionCtrl, String currentSessionId
    ) {
        if (attachmentBar.uploadingCount() > 0) {
            Toast.makeText(ctx, NativeTheme.f("还有 {0} 个附件正在上传，请稍候…", attachmentBar.uploadingCount()),
                Toast.LENGTH_SHORT).show();
            return null;
        }
        String typed = pillBar.getInputText().trim();
        List<ComposerModels.AttachmentItem> sentAtts = attachmentBar.snapshot();
        String full = ComposerTextUtil.composeSendText(typed, sentAtts);
        if (full.isEmpty()) return null;

        attachmentBar.hideRecovery();
        completionCtrl.hide();
        String idem = draftStore.reuseIdemIfSame(currentSessionId, typed, sentAtts);
        if (idem == null || idem.isEmpty()) idem = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        draftStore.keepSent(currentSessionId, typed, sentAtts, idem);
        return idem;
    }
}
