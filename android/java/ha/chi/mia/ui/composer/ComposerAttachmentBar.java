package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.ArrayList;
import java.util.List;

/**
 * 附件横向预览条与 20 秒草稿/lost 找回胶囊（矢量图标 + 无框 tonal 胶囊 + StyleState 复用）。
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
    private NativeTheme lastTheme;

    private final LinearLayout recoveryChip;
    private final ImageView recoveryIcon;
    private final TextView recoveryLabel;
    private final GradientDrawable recoveryBg = new GradientDrawable();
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

        recoveryChip = new LinearLayout(ctx);
        recoveryChip.setOrientation(HORIZONTAL);
        recoveryChip.setGravity(Gravity.CENTER_VERTICAL);
        recoveryChip.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        recoveryChip.setClickable(true);
        recoveryChip.setFocusable(true);
        recoveryChip.setStateListAnimator(null);
        recoveryChip.setBackground(recoveryBg);
        recoveryChip.setVisibility(GONE);
        recoveryChip.setOnClickListener(v -> {
            if (recoveryText.isEmpty()) return;
            String t = recoveryText;
            List<ComposerModels.AttachmentItem> a = recoveryAtts;
            hideRecovery();
            if (this.listener != null) this.listener.onRestoreRecovery(t, a);
        });

        recoveryIcon = new ImageView(ctx);
        recoveryIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LayoutParams rilp = new LayoutParams(theme.dp(14), theme.dp(14));
        rilp.rightMargin = theme.dp(6);
        recoveryChip.addView(recoveryIcon, rilp);

        recoveryLabel = new TextView(ctx);
        recoveryLabel.setText(NativeTheme.t("恢复刚才的内容"));
        recoveryLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        recoveryLabel.setSingleLine(true);
        recoveryChip.addView(recoveryLabel);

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
        int next = Math.max(0, count);
        if (next == uploadingCount) return;
        uploadingCount = next;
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
        if (items.isEmpty()) return;
        items.clear();
        rebuild();
    }

    void offerRecovery(String label, String text, List<ComposerModels.AttachmentItem> atts) {
        if (text == null || text.trim().isEmpty()) return;
        recoveryText = text;
        recoveryAtts = atts == null ? List.of() : List.copyOf(atts);
        String clean = label == null ? "" : label;
        if (clean.startsWith("↺ ")) clean = clean.substring(2);
        recoveryLabel.setText(clean);
        recoveryChip.setVisibility(VISIBLE);
        ui.removeCallbacks(hideRecoveryTask);
        ui.postDelayed(hideRecoveryTask, 20000L);
    }

    void hideRecovery() {
        ui.removeCallbacks(hideRecoveryTask);
        if (recoveryChip.getVisibility() != GONE) recoveryChip.setVisibility(GONE);
        recoveryText = "";
        recoveryAtts = List.of();
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == lastTheme) return;
        this.theme = nextTheme;
        this.lastTheme = nextTheme;

        styleAccentPill(recoveryBg);
        ThemeIcons.applyTo(recoveryIcon, "ic_refresh", theme.accent);
        recoveryLabel.setTextColor(theme.accent);
        recoveryLabel.setTypeface(theme.bodyTypeface);

        restyleAttachChildren();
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
            attachRow.addView(buildUploadingChip(), chipMargin());
        }
        for (ComposerModels.AttachmentItem a : items) {
            attachRow.addView(buildItemChip(a), chipMargin());
        }
    }

    private LinearLayout buildUploadingChip() {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        GradientDrawable bg = new GradientDrawable();
        chip.setBackground(bg);

        ImageView icon = new ImageView(ctx);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LayoutParams ilp = new LayoutParams(theme.dp(14), theme.dp(14));
        ilp.rightMargin = theme.dp(6);
        chip.addView(icon, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(NativeTheme.f("正在上传 {0} 个文件…", uploadingCount));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setSingleLine(true);
        chip.addView(tv);

        chip.setTag(new ChipTag(true, false, bg, icon, tv, null));
        styleChipTag((ChipTag) chip.getTag());
        return chip;
    }

    private LinearLayout buildItemChip(ComposerModels.AttachmentItem a) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(theme.dp(9), theme.dp(3), theme.dp(4), theme.dp(3));
        GradientDrawable bg = new GradientDrawable();
        chip.setBackground(bg);

        ImageView leadIcon = new ImageView(ctx);
        leadIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LayoutParams lilp = new LayoutParams(theme.dp(14), theme.dp(14));
        lilp.rightMargin = theme.dp(5);
        chip.addView(leadIcon, lilp);

        TextView nameView = new TextView(ctx);
        String prefix = a.isBig() ? (NativeTheme.t("[大文件]") + " ") : "";
        nameView.setText(prefix + a.name());
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        nameView.setMaxLines(1);
        nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        nameView.setMaxWidth(theme.dp(180));
        chip.addView(nameView);

        ImageView closeBtn = new ImageView(ctx);
        closeBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = theme.dp(6);
        closeBtn.setPadding(pad, pad, pad, pad);
        closeBtn.setContentDescription(NativeTheme.t("移除附件"));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setStateListAnimator(null);
        closeBtn.setOnClickListener(v -> {
            items.remove(a);
            rebuild();
            if (listener != null) listener.onAttachmentsChanged();
        });
        LayoutParams clp = new LayoutParams(theme.dp(26), theme.dp(26));
        clp.leftMargin = theme.dp(2);
        chip.addView(closeBtn, clp);

        ChipTag tag = new ChipTag(false, a.isImage(), bg, leadIcon, nameView, closeBtn);
        chip.setTag(tag);
        styleChipTag(tag);
        return chip;
    }

    private void restyleAttachChildren() {
        int count = attachRow.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = attachRow.getChildAt(i);
            if (child.getTag() instanceof ChipTag tag) {
                styleChipTag(tag);
            }
        }
    }

    private void styleChipTag(ChipTag tag) {
        if (tag.uploading) {
            styleAccentPill(tag.bg);
            ThemeIcons.applyTo(tag.leadIcon, "ic_refresh", theme.accent);
            tag.label.setTextColor(theme.accent);
            tag.label.setTypeface(theme.bodyTypeface);
            return;
        }
        boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        tag.bg.setColor(theme.tokens.bg3);
        tag.bg.setCornerRadius(gc ? 0f : theme.dpF(theme.tokens.cornerChipDp));
        tag.bg.setStroke(gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : 0, theme.fg);
        ThemeIcons.applyTo(tag.leadIcon, tag.isImage ? "ic_tool_img" : "ic_paperclip", theme.fgSub);
        tag.label.setTextColor(theme.fg);
        tag.label.setTypeface(theme.bodyTypeface);
        if (tag.closeBtn != null) {
            ThemeIcons.applyTo(tag.closeBtn, "ic_close", theme.fgMuted);
        }
    }

    private void styleAccentPill(GradientDrawable d) {
        boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        d.setColor(theme.tokens.accentSoft);
        d.setCornerRadius(gc ? 0f : theme.dpF(theme.tokens.cornerChipDp));
        d.setStroke(gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : 0, theme.accent);
    }

    private LayoutParams chipMargin() {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = theme.dp(6);
        return lp;
    }

    private static final class ChipTag {
        final boolean uploading;
        final boolean isImage;
        final GradientDrawable bg;
        final ImageView leadIcon;
        final TextView label;
        final ImageView closeBtn;

        ChipTag(boolean uploading, boolean isImage, GradientDrawable bg,
                ImageView leadIcon, TextView label, ImageView closeBtn) {
            this.uploading = uploading;
            this.isImage = isImage;
            this.bg = bg;
            this.leadIcon = leadIcon;
            this.label = label;
            this.closeBtn = closeBtn;
        }
    }
}
