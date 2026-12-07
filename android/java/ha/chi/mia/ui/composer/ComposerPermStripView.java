package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;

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
        styleCard(permBar, theme, theme.surface, theme.warnColor);

        LiveStatusModels.PendingPermInfo first = lastPerms.get(0);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        String prefix = lastPerms.size() > 1 ? ("[" + lastPerms.size() + "] ") : "";
        String what = first.isAsk() ? "AI 想问你一个问题"
            : first.isPlan() ? "计划待批准"
            : first.hasGuard() ? ("敏感操作 · " + first.tool())
            : ("等待确认 · " + first.tool() + (first.summary().isEmpty() ? "" : (" " + first.summary())));
        TextView msg = makeLabel(ctx, theme, prefix + what, 12.5f, theme.fg, true);
        msg.setMaxLines(2);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (first.isQuickAllowable()) {
            TextView allowBtn = makeActionChip(ctx, theme, "允许", theme.bg, theme.accent, theme.accent);
            allowBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQuickAllowPerm(first.id());
            });
            row.addView(allowBtn, marginLeftLp(theme, 6));
        }

        TextView viewBtn = makeActionChip(ctx, theme, "查看", theme.fg, theme.surfaceAlt, theme.border);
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

            TextView hint = makeLabel(ctx, theme, "另有 " + (lastPerms.size() - 1) + " 项普通权限待确认", 11.5f, theme.fgSub, false);
            sub.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            List<String> snapIds = new ArrayList<>(lastPerms.size());
            for (LiveStatusModels.PendingPermInfo p : lastPerms) snapIds.add(p.id());
            TextView allBtn = makeActionChip(ctx, theme, "全部允许 (" + snapIds.size() + ")", theme.okColor, theme.surfaceAlt, theme.okColor);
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
        styleCard(intrCard, theme, theme.surface, theme.warnColor);

        String why = lastIntr.card() ? "上次确认超时，本轮未启动"
            : lastIntr.unstarted() ? "上次消息尚未开始执行就被中断"
            : "update".equals(lastIntr.cause()) ? "上次对话因应用更新被中断"
            : "stop".equals(lastIntr.cause()) ? "上次对话因网关重启被中断"
            : "上次对话在后台被系统中断";
        intrCard.addView(makeLabel(ctx, theme, "⚠ " + why, 12.5f, theme.warnColor, true));

        if (!lastIntr.text().isEmpty()) {
            String clip = lastIntr.text().length() > 140 ? lastIntr.text().substring(0, 140) + "…" : lastIntr.text();
            TextView quote = makeLabel(ctx, theme, clip, 12f, theme.fgSub, false);
            quote.setPadding(0, theme.dp(4), 0, 0);
            intrCard.addView(quote);
        }

        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setPadding(0, theme.dp(8), 0, 0);

        LiveStatusModels.InterruptedRun snap = lastIntr;
        boolean cont = snap.canContinue();
        TextView goBtn = makeActionChip(ctx, theme, cont ? "继续执行" : "放回输入框重发", theme.bg, theme.accent, theme.accent);
        goBtn.setOnClickListener(v -> {
            if (callbacks == null) return;
            if (cont) callbacks.onInterruptedContinue(snap);
            else callbacks.onInterruptedResend(snap);
        });
        acts.addView(goBtn);

        TextView ignBtn = makeActionChip(ctx, theme, "忽略", theme.fgSub, theme.surfaceAlt, theme.border);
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
        box.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = theme.dp(6);
        box.setLayoutParams(lp);
        return box;
    }

    static void styleCard(LinearLayout box, NativeTheme theme, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(10));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        box.setBackground(d);
    }

    static TextView makeLabel(Context ctx, NativeTheme theme, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? theme.bodyBoldTypeface : theme.bodyTypeface);
        return tv;
    }

    static TextView makeActionChip(Context ctx, NativeTheme theme, String text, int fg, int bg, int stroke) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(theme.dp(9), theme.dp(4), theme.dp(9), theme.dp(4));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(theme.dpF(8));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        tv.setBackground(d);
        return tv;
    }

    static LinearLayout.LayoutParams marginLeftLp(NativeTheme theme, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dpVal);
        return lp;
    }
}
