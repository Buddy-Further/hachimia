package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 附件横向预览条与 20 秒草稿/lost 找回胶囊（从 ComposerView 拆分，保持单文件 ≤ 450 行）。
 */
final class ComposerAttachmentBar extends LinearLayout {
    interface Listener {
        void onAttachmentsChanged();
        void onRestoreRecovery(String text, List<ComposerModels.AttachmentItem> atts);
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private NativeTheme theme;

    private final TextView recoveryChip;
    private final HorizontalScrollView attachScroll;
    private final LinearLayout attachRow;

    private final List<ComposerModels.AttachmentItem> items = new ArrayList<>();
    private int uploadingCount;
    private String recoveryText = "";
    private List<ComposerModels.AttachmentItem> recoveryAtts = List.of();
    private final Runnable hideRecoveryTask = this::hideRecovery;

    ComposerAttachmentBar(Context ctx, NativeTheme theme, Listener listener) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        this.listener = listener;
        setOrientation(VERTICAL);

        recoveryChip = makeChip("↺ 恢复刚才的内容");
        recoveryChip.setVisibility(GONE);
        recoveryChip.setOnClickListener(v -> {
            if (recoveryText.isEmpty()) return;
            String t = recoveryText;
            List<ComposerModels.AttachmentItem> a = recoveryAtts;
            hideRecovery();
            if (listener != null) listener.onRestoreRecovery(t, a);
        });
        LayoutParams rclp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rclp.bottomMargin = theme.dp(6);
        addView(recoveryChip, rclp);

        attachScroll = new HorizontalScrollView(ctx);
        attachScroll.setHorizontalScrollBarEnabled(false);
        attachScroll.setVisibility(GONE);
        attachRow = new LinearLayout(ctx);
        attachRow.setOrientation(HORIZONTAL);
        attachRow.setGravity(Gravity.CENTER_VERTICAL);
        attachScroll.addView(attachRow);
        LayoutParams aslp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aslp.bottomMargin = theme.dp(6);
        addView(attachScroll, aslp);

        applyTheme(theme);
    }

    List<ComposerModels.AttachmentItem> snapshot() {
        return List.copyOf(items);
    }

    boolean isEmpty() {
        return items.isEmpty();
    }

    int uploadingCount() {
        return uploadingCount;
    }

    void setUploadingCount(int count) {
        uploadingCount = Math.max(0, count);
        rebuild();
    }

    void setItems(List<ComposerModels.AttachmentItem> next) {
        items.clear();
        if (next != null) items.addAll(next);
        rebuild();
    }

    boolean addItem(ComposerModels.AttachmentItem item) {
        if (item == null || item.path().isEmpty()) return false;
        for (ComposerModels.AttachmentItem existing : items) {
            if (existing.path().equals(item.path())) return false;
        }
        items.add(item);
        rebuild();
        return true;
    }

    void clearItems() {
        items.clear();
        rebuild();
    }

    void offerRecovery(String label, String text, List<ComposerModels.AttachmentItem> atts) {
        if (text == null || text.trim().isEmpty()) return;
        recoveryText = text;
        recoveryAtts = atts == null ? List.of() : List.copyOf(atts);
        recoveryChip.setText(label);
        recoveryChip.setVisibility(VISIBLE);
        ui.removeCallbacks(hideRecoveryTask);
        ui.postDelayed(hideRecoveryTask, 20000L);
    }

    void hideRecovery() {
        ui.removeCallbacks(hideRecoveryTask);
        recoveryChip.setVisibility(GONE);
        recoveryText = "";
        recoveryAtts = List.of();
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        styleChip(recoveryChip, theme.accent, theme.accentSoft, theme.accent);
        rebuild();
    }

    void destroy() {
        ui.removeCallbacksAndMessages(null);
    }

    private void rebuild() {
        attachRow.removeAllViews();
        if (items.isEmpty() && uploadingCount <= 0) {
            attachScroll.setVisibility(GONE);
            return;
        }
        attachScroll.setVisibility(VISIBLE);
        if (uploadingCount > 0) {
            TextView up = makeChip("↑ 正在上传 " + uploadingCount + " 个文件…");
            styleChip(up, theme.accent, theme.accentSoft, theme.accent);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = theme.dp(6);
            attachRow.addView(up, lp);
        }
        for (ComposerModels.AttachmentItem a : items) {
            String badge = a.isBig() ? "[大文件] " : (a.isImage() ? "[图] " : "");
            TextView chip = makeChip(badge + a.name() + "  ×");
            chip.setMaxLines(1);
            chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            styleChip(chip, theme.fg, theme.surfaceAlt, theme.border);
            chip.setOnClickListener(v -> {
                items.remove(a);
                rebuild();
                if (listener != null) listener.onAttachmentsChanged();
            });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = theme.dp(6);
            attachRow.addView(chip, lp);
        }
    }

    private TextView makeChip(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(theme.bodyTypeface);
        tv.setPadding(theme.dp(9), theme.dp(5), theme.dp(9), theme.dp(5));
        return tv;
    }

    private void styleChip(TextView tv, int fg, int fill, int stroke) {
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyTypeface);
        GradientDrawable d = tv.getBackground() instanceof GradientDrawable cur ? cur : new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(9));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        tv.setBackground(d);
    }
}
