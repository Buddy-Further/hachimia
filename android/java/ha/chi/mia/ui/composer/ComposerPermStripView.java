package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 权限快捷条（permBar）与中断恢复卡（intrCard）视图控制器，并向同包状态条提供统一样式辅助。
 */
final class ComposerPermStripView {
    private final Context ctx;
    private final ComposerCallbacks callbacks;
    private NativeTheme theme;

    private final LinearLayout permBar;
    private final LinearLayout intrCard;

    private List<LiveStatusModels.PendingPermInfo> lastPerms = List.of();
    private LiveStatusModels.InterruptedRun lastIntr;

    ComposerPermStripView(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        this.ctx = ctx;
        this.theme = theme;
        this.callbacks = callbacks;
        this.permBar = makeStripContainer(ctx, theme);
        this.intrCard = makeStripContainer(ctx, theme);
    }

    LinearLayout permBar() { return permBar; }
    LinearLayout intrCard() { return intrCard; }

    void setTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == theme) return;
        this.theme = nextTheme;
        rebuildPermBar();
        rebuildIntrCard();
    }

    void updatePerms(List<LiveStatusModels.PendingPermInfo> perms) {
        List<LiveStatusModels.PendingPermInfo> np = perms == null ? List.of() : perms;
        if (!Objects.equals(np, lastPerms)) {
            lastPerms = np;
            rebuildPermBar();
        }
    }

    void updateInterrupted(LiveStatusModels.InterruptedRun intr) {
        if (!Objects.equals(intr, lastIntr)) {
            lastIntr = intr;
            rebuildIntrCard();
        }
    }

    private void rebuildPermBar() {
        permBar.removeAllViews();
        if (lastPerms.isEmpty()) {
            permBar.setVisibility(View.GONE);
            return;
        }
        permBar.setVisibility(View.VISIBLE);
        styleCard(permBar, theme, theme.tokens.warnColor);

        LiveStatusModels.PendingPermInfo first = lastPerms.get(0);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView warnIv = makeIconView(ctx, theme, "ic_warn", theme.tokens.warnColor, 16);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        wlp.rightMargin = theme.dp(8);
        row.addView(warnIv, wlp);

        String prefix = lastPerms.size() > 1 ? ("[" + lastPerms.size() + "] ") : "";
        String what = first.isAsk() ? NativeTheme.t("AI 想问你一个问题")
            : first.isPlan() ? NativeTheme.t("计划待批准")
            : first.hasGuard() ? (NativeTheme.t("敏感操作") + " · " + first.tool())
            : (NativeTheme.t("等待确认") + " · " + first.tool()
                + (first.summary().isEmpty() ? "" : (" " + first.summary())));
        TextView msg = makeLabel(ctx, theme, prefix + what, 12.5f, theme.fg, true);
        msg.setMaxLines(2);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (first.isQuickAllowable()) {
            View allowBtn = makePrimaryBtn(ctx, theme, NativeTheme.t("允许"), "ic_check");
            allowBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQuickAllowPerm(first.id());
            });
            row.addView(allowBtn, marginLeftLp(theme, 6));
        }

        View viewBtn = makeSecondaryBtn(ctx, theme, NativeTheme.t("查看"), theme.fg, null);
        viewBtn.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onJumpToPerm(first.id());
        });
        row.addView(viewBtn, marginLeftLp(theme, 6));

        permBar.addView(row);

        if (lastPerms.size() > 1 && LiveStatusModels.allSimpleBatchAllowable(lastPerms)) {
            LinearLayout sub = new LinearLayout(ctx);
            sub.setOrientation(LinearLayout.HORIZONTAL);
            sub.setGravity(Gravity.CENTER_VERTICAL);
            sub.setPadding(0, theme.dp(6), 0, 0);

            TextView hint = makeLabel(ctx, theme,
                NativeTheme.f("另有 {0} 项普通权限待确认", lastPerms.size() - 1),
                11.5f, theme.fgSub, false);
            sub.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            List<String> snapIds = new ArrayList<>(lastPerms.size());
            for (LiveStatusModels.PendingPermInfo p : lastPerms) snapIds.add(p.id());
            View allBtn = makeSecondaryBtn(ctx, theme,
                NativeTheme.f("全部允许 ({0})", snapIds.size()), theme.okColor, "ic_check");
            allBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onBatchAllowPerms(snapIds);
            });
            sub.addView(allBtn, marginLeftLp(theme, 6));
            permBar.addView(sub);
        }
    }

    private void rebuildIntrCard() {
        intrCard.removeAllViews();
        if (lastIntr == null) {
            intrCard.setVisibility(View.GONE);
            return;
        }
        intrCard.setVisibility(View.VISIBLE);
        styleCard(intrCard, theme, theme.tokens.warnColor);

        String why = lastIntr.card() ? NativeTheme.t("上次确认超时，本轮未启动")
            : lastIntr.unstarted() ? NativeTheme.t("上次消息尚未开始执行就被中断")
            : "update".equals(lastIntr.cause()) ? NativeTheme.t("上次对话因应用更新被中断")
            : "stop".equals(lastIntr.cause()) ? NativeTheme.t("上次对话因网关重启被中断")
            : NativeTheme.t("上次对话在后台被系统中断");

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView warnIv = makeIconView(ctx, theme, "ic_warn", theme.tokens.warnColor, 16);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        wlp.rightMargin = theme.dp(6);
        head.addView(warnIv, wlp);
        head.addView(makeLabel(ctx, theme, why, 12.5f, theme.tokens.warnColor, true),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        intrCard.addView(head);

        if (!lastIntr.text().isEmpty()) {
            String clip = lastIntr.text().length() > 140 ? lastIntr.text().substring(0, 140) + "…" : lastIntr.text();
            TextView quote = makeLabel(ctx, theme, clip, 12f, theme.fgSub, false);
            quote.setPadding(0, theme.dp(4), 0, 0);
            intrCard.addView(quote);
        }

        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        acts.setPadding(0, theme.dp(8), 0, 0);

        LiveStatusModels.InterruptedRun snap = lastIntr;
        boolean cont = snap.canContinue();
        View goBtn = makePrimaryBtn(ctx, theme,
            cont ? NativeTheme.t("继续执行") : NativeTheme.t("放回输入框重发"), "ic_bolt");
        goBtn.setOnClickListener(v -> {
            if (callbacks == null) return;
            if (cont) callbacks.onInterruptedContinue(snap);
            else callbacks.onInterruptedResend(snap);
        });
        acts.addView(goBtn);

        View ignBtn = makeSecondaryBtn(ctx, theme, NativeTheme.t("忽略"), theme.fgSub, null);
        ignBtn.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onInterruptedDismiss(snap.id());
        });
        acts.addView(ignBtn, marginLeftLp(theme, 8));
        intrCard.addView(acts);
    }

    static LinearLayout makeStripContainer(Context ctx, NativeTheme theme) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = theme.dp(6);
        box.setLayoutParams(lp);
        return box;
    }

    static boolean isGoucheng(NativeTheme theme) {
        return theme != null && ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
    }

    static void styleCard(LinearLayout box, NativeTheme theme, int stripeColor) {
        boolean goucheng = isGoucheng(theme);
        float radius = goucheng ? 0f : theme.dpF(theme.tokens.cornerCardDp);
        int stripePx = Math.max(1, theme.dp(3));

        GradientDrawable stripeLayer = new GradientDrawable();
        stripeLayer.setColor(stripeColor);
        stripeLayer.setCornerRadius(radius);

        GradientDrawable bodyLayer = new GradientDrawable();
        bodyLayer.setColor(theme.tokens.bg2);
        bodyLayer.setCornerRadius(radius);

        if (goucheng) {
            GradientDrawable borderLayer = new GradientDrawable();
            borderLayer.setColor(Color.TRANSPARENT);
            borderLayer.setCornerRadius(0f);
            borderLayer.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
            LayerDrawable ld = new LayerDrawable(new Drawable[] { stripeLayer, bodyLayer, borderLayer });
            ld.setLayerInset(1, stripePx, 0, 0, 0);
            box.setBackground(ld);
        } else {
            LayerDrawable ld = new LayerDrawable(new Drawable[] { stripeLayer, bodyLayer });
            ld.setLayerInset(1, stripePx, 0, 0, 0);
            box.setBackground(ld);
        }
        box.setPadding(theme.dp(12) + stripePx, theme.dp(9), theme.dp(12), theme.dp(9));
    }

    static TextView makeLabel(Context ctx, NativeTheme theme, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? theme.bodyBoldTypeface : theme.bodyTypeface);
        return tv;
    }

    static ImageView makeIconView(Context ctx, NativeTheme theme, String iconName, int tint, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ThemeIcons.applyTo(iv, iconName, tint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(theme.dp(sizeDp), theme.dp(sizeDp)));
        return iv;
    }

    static View makePrimaryBtn(Context ctx, NativeTheme theme, String text, String iconName) {
        return makePillBtn(ctx, theme, text, theme.tokens.onAccent, theme.tokens.accentBtn, iconName);
    }

    static View makeSecondaryBtn(Context ctx, NativeTheme theme, String text, int fg, String iconName) {
        return makePillBtn(ctx, theme, text, fg, theme.tokens.bg3, iconName);
    }

    private static View makePillBtn(Context ctx, NativeTheme theme, String text, int fg, int bg, String iconName) {
        boolean goucheng = isGoucheng(theme);
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setStateListAnimator(null);
        btn.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));

        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(goucheng ? 0f : theme.dpF(999f));
        if (goucheng) d.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
        btn.setBackground(d);

        if (iconName != null && !iconName.isEmpty()) {
            ImageView iv = makeIconView(ctx, theme, iconName, fg, 13);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(13), theme.dp(13));
            ilp.rightMargin = theme.dp(4);
            btn.addView(iv, ilp);
        }

        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setSingleLine(true);
        btn.addView(tv);
        return btn;
    }

    static ImageView makeIconBtn(Context ctx, NativeTheme theme, String iconName, int tint, String desc) {
        boolean goucheng = isGoucheng(theme);
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(desc);
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setStateListAnimator(null);
        int pad = theme.dp(6);
        iv.setPadding(pad, pad, pad, pad);
        ThemeIcons.applyTo(iv, iconName, tint);
        GradientDrawable d = new GradientDrawable();
        d.setColor(theme.tokens.bg3);
        d.setCornerRadius(goucheng ? 0f : theme.dpF(999f));
        if (goucheng) d.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
        iv.setBackground(d);
        iv.setLayoutParams(new LinearLayout.LayoutParams(theme.dp(26), theme.dp(26)));
        return iv;
    }

    static LinearLayout.LayoutParams marginLeftLp(NativeTheme theme, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dpVal);
        return lp;
    }
}
