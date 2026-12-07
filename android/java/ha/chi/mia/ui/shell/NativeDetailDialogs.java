package ha.chi.mia.ui.shell;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 原生只读详情弹窗与顶栏更多菜单集合（PopupWindow/AlertDialog 均零动画）。
 */
final class NativeDetailDialogs {
    private NativeDetailDialogs() {}

    static void showChatMoreMenu(
        Context ctx,
        NativeTheme theme,
        View anchor,
        Runnable onOpenAppearance,
        Runnable onOpenContextUsage,
        Runnable onOpenSessionInfo,
        Runnable onReload
    ) {
        if (ctx == null || theme == null) return;
        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setMinimumWidth(theme.dp(188));
        panel.setPadding(theme.dp(6), theme.dp(6), theme.dp(6), theme.dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor("goucheng".equals(theme.skin) ? theme.tokens.bg2 : theme.tokens.bg3);
        bg.setCornerRadius(theme.tokens.cornerCardDp <= 0f ? 0f : theme.dpF(12f));
        int strokePx = borderStrokePx(theme);
        if (strokePx > 0) bg.setStroke(strokePx, borderStrokeColor(theme));
        panel.setBackground(bg);
        panel.setElevation(theme.dpF(6));

        PopupWindow pop = new PopupWindow(
            panel, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pop.setAnimationStyle(0);
        pop.setOutsideTouchable(true);
        pop.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pop.setElevation(theme.dpF(6));

        addMenuItem(ctx, theme, panel, "ic_sliders", NativeTheme.t("外观与排版"), () -> {
            pop.dismiss();
            if (onOpenAppearance != null) onOpenAppearance.run();
        });
        addMenuItem(ctx, theme, panel, "ic_tool_list", NativeTheme.t("上下文用量"), () -> {
            pop.dismiss();
            if (onOpenContextUsage != null) onOpenContextUsage.run();
        });
        addMenuItem(ctx, theme, panel, "ic_tool_read", NativeTheme.t("会话详情"), () -> {
            pop.dismiss();
            if (onOpenSessionInfo != null) onOpenSessionInfo.run();
        });
        addMenuItem(ctx, theme, panel, "ic_refresh", NativeTheme.t("重新加载"), () -> {
            pop.dismiss();
            if (onReload != null) onReload.run();
        });

        if (anchor != null && anchor.isAttachedToWindow()) {
            pop.showAsDropDown(anchor, 0, theme.dp(4), Gravity.END);
        }
    }

    private static void addMenuItem(
        Context ctx,
        NativeTheme theme,
        LinearLayout parent,
        String iconName,
        String label,
        Runnable action
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(44));
        row.setPadding(theme.dp(12), theme.dp(8), theme.dp(14), theme.dp(8));
        row.setClickable(true);
        row.setFocusable(true);
        row.setStateListAnimator(null);
        row.setOnClickListener(v -> action.run());

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ThemeIcons.applyTo(iv, iconName, theme.fgSub);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(18), theme.dp(18));
        ilp.rightMargin = theme.dp(10);
        row.addView(iv, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(theme.fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(theme.bodyTypeface);
        tv.setSingleLine(true);
        row.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    static void showContextUsageDialog(
        Context ctx,
        NativeTheme theme,
        ContextUsageState usage,
        ComposerModels.QuotaBrief quota
    ) {
        ContextUsageState u = usage == null ? ContextUsageState.EMPTY : usage;
        StringBuilder sb = new StringBuilder();
        if (!u.hasBarData() && !u.compacting()) {
            sb.append(NativeTheme.t("当前暂无上下文用量数据。"));
        } else {
            sb.append(NativeTheme.t("压缩状态")).append("：")
                .append(u.compacting() ? NativeTheme.t("正在压缩") : NativeTheme.t("正常")).append('\n');
            sb.append(NativeTheme.t("当前上下文")).append("：")
                .append(u.contextTokens() >= 0
                    ? formatTokens(u.contextTokens()) + " (" + u.contextTokens() + " tokens)"
                    : "-").append('\n');
            sb.append(NativeTheme.t("窗口上限")).append("：")
                .append(u.contextWindow() > 0
                    ? formatTokens(u.contextWindow()) + " (" + u.contextWindow() + ")"
                    : "-").append('\n');
            sb.append(NativeTheme.t("自动压缩线")).append("：")
                .append(u.effectiveCompactLine() > 0
                    ? formatTokens(u.effectiveCompactLine()) + " (" + u.effectiveCompactLine() + ")"
                    : "-").append('\n');
            if (u.percent() >= 0) {
                sb.append(NativeTheme.t("上下文用量")).append("：").append(u.percent()).append('%');
            }
        }
        if (quota != null && quota.hasData()) {
            sb.append("\n\n").append(NativeTheme.t("额度与用量")).append("：\n")
                .append(quota.detail().isEmpty() ? quota.shortLabel() : quota.detail());
        }
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle(NativeTheme.t("上下文用量"))
            .setView(buildMonoScroll(ctx, theme, sb.toString().trim()))
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static void showSessionInfoDialog(Context ctx, NativeTheme theme, ChatState state) {
        ChatState s = state;
        StringBuilder sb = new StringBuilder();
        if (s == null || (s.sessionId().isEmpty() && s.title().isEmpty())) {
            sb.append(NativeTheme.t("无会话"));
        } else {
            String status = s.liveStreaming()
                ? NativeTheme.t("生成中…")
                : (s.sseConnected() ? NativeTheme.t("就绪") : NativeTheme.t("连接中…"));
            sb.append(NativeTheme.t("会话 ID")).append("：")
                .append(s.sessionId().isEmpty() ? NativeTheme.t("无会话") : s.sessionId()).append('\n');
            sb.append(NativeTheme.t("工作目录")).append("：")
                .append(s.cwd().isEmpty() ? "-" : s.cwd()).append('\n');
            sb.append(NativeTheme.t("消息块数")).append("：").append(s.blocks().size()).append('\n');
            sb.append(NativeTheme.t("结构代次")).append("：epoch ").append(s.schemaEpoch()).append('\n');
            sb.append(NativeTheme.t("连接状态")).append("：").append(status);
        }
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle(NativeTheme.t("会话详情"))
            .setView(buildMonoScroll(ctx, theme, sb.toString()))
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static void showToolStepDetail(
        Context ctx,
        NativeTheme theme,
        String name,
        String status,
        String summary,
        String input,
        String output,
        BiConsumer<String, String> onCopy
    ) {
        StringBuilder sb = new StringBuilder();
        if (summary != null && !summary.isEmpty()) sb.append("摘要：").append(summary).append("\n\n");
        if (input != null && !input.isEmpty()) sb.append("【输入参数】\n").append(input).append("\n\n");
        if (output != null && !output.isEmpty()) sb.append("【执行输出】\n").append(output);
        if (sb.length() == 0) sb.append("（无详细内容）");

        String fullText = sb.toString();
        ScrollView sv = buildMonoScroll(ctx, theme, fullText);
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle((name == null || name.isEmpty() ? "步骤详情" : name)
                + (status == null || status.isEmpty() ? "" : (" · " + status)))
            .setView(sv)
            .setPositiveButton("复制全部", (d, w) -> {
                if (onCopy != null) onCopy.accept(fullText, "步骤内容");
            })
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static void showAllToolSteps(
        Context ctx,
        NativeTheme theme,
        ToolGroupBlock group,
        Consumer<ToolEntry> onPickStep
    ) {
        if (group == null || group.items().isEmpty()) return;
        List<ToolEntry> items = group.items();
        String[] labels = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            ToolEntry e = items.get(i);
            String st = "running".equals(e.status()) ? " [运行中]" : "error".equals(e.status()) ? " [失败]" : "";
            String sum = e.summary().isEmpty() ? "" : (" — " + e.summary());
            labels[i] = (i + 1) + ". " + e.name() + st + sum;
        }
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle(group.title() + "（共 " + items.size() + " 步）")
            .setItems(labels, (d, which) -> {
                if (onPickStep != null && which >= 0 && which < items.size()) {
                    onPickStep.accept(items.get(which));
                }
            })
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static AlertDialog showAgentLoadingDialog(Context ctx, NativeTheme theme, String agentName) {
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("子代理过程 · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setMessage("正在按需拉取子代理执行记录…")
            .setNegativeButton(NativeTheme.t("取消"), null)
            .create();
        showNoAnim(dlg, theme);
        return dlg;
    }

    static void showAgentStepsDialog(
        Context ctx,
        NativeTheme theme,
        String agentName,
        List<DrawerModels.AgentStepItem> steps,
        boolean more,
        String error,
        BiConsumer<String, String> onCopy
    ) {
        StringBuilder sb = new StringBuilder();
        if (error != null && !error.isEmpty()) {
            sb.append("拉取失败：").append(error);
        } else if (steps == null || steps.isEmpty()) {
            sb.append("该子代理暂无详细工具执行记录（或尚未落盘）。");
        } else {
            if (more) sb.append("（仅展示最近 ").append(steps.size()).append(" 条过程记录）\n\n");
            for (int i = 0; i < steps.size(); i++) {
                DrawerModels.AgentStepItem s = steps.get(i);
                if ("tool_use".equals(s.role())) {
                    sb.append("▸ [调用] ").append(s.name());
                    if (!s.summary().isEmpty()) sb.append(" — ").append(s.summary());
                    sb.append('\n');
                    if (!s.text().isEmpty()) sb.append(trimClip(s.text(), 600)).append("\n\n");
                } else if ("tool_result".equals(s.role())) {
                    sb.append(s.ok() ? "  ✓ [结果] " : "  ✗ [失败] ");
                    sb.append(trimClip(s.text(), 800)).append("\n\n");
                } else {
                    sb.append("◆ [汇报]\n").append(trimClip(s.text(), 1200)).append("\n\n");
                }
            }
        }
        String text = sb.toString().trim();
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("子代理 · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setView(buildMonoScroll(ctx, theme, text))
            .setPositiveButton("复制记录", (d, w) -> {
                if (onCopy != null) onCopy.accept(text, "子代理过程");
            })
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static void showQuotaDialog(Context ctx, NativeTheme theme, ComposerModels.QuotaBrief quota) {
        String msg = quota != null && quota.hasData()
            ? (quota.detail().isEmpty() ? quota.shortLabel() : quota.detail())
            : "当前暂无额度或账本统计数据。";
        AlertDialog dlg = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("额度与用量速览")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .create();
        showNoAnim(dlg, theme);
    }

    private static void showNoAnim(AlertDialog dlg, NativeTheme theme) {
        Window w = dlg.getWindow();
        if (w != null) {
            w.setWindowAnimations(0);
            if (theme != null) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(theme.tokens.bg2);
                bg.setCornerRadius(theme.tokens.cornerCardDp <= 0f ? 0f : theme.dpF(16f));
                int strokePx = borderStrokePx(theme);
                if (strokePx > 0) bg.setStroke(strokePx, borderStrokeColor(theme));
                w.setBackgroundDrawable(bg);
            }
        }
        dlg.show();
        if (theme != null) {
            styleButton(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
            styleButton(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
        }
    }

    private static void styleButton(Button btn, NativeTheme theme, boolean accent) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(accent ? theme.accent : theme.fgSub);
        btn.setTypeface(theme.bodyBoldTypeface);
    }

    private static int borderStrokePx(NativeTheme theme) {
        if (theme == null || theme.tokens.borderCardDp <= 0f) return 0;
        return Math.max(1, Math.round(theme.dpF(theme.tokens.borderCardDp)));
    }

    private static int borderStrokeColor(NativeTheme theme) {
        return "goucheng".equals(theme.skin) ? theme.fg : theme.tokens.borderSubtle;
    }

    private static ScrollView buildMonoScroll(Context ctx, NativeTheme theme, String content) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(12));
        TextView tv = new TextView(ctx);
        tv.setText(content);
        tv.setTextColor(theme.fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(theme.monoTypeface);
        tv.setLineSpacing(theme.dpF(3), 1f);
        box.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(box);
        return sv;
    }

    private static String formatTokens(int tokens) {
        if (tokens < 1000) return String.valueOf(Math.max(0, tokens));
        if (tokens < 1_000_000) return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        return String.format(Locale.ROOT, "%.2fM", tokens / 1_000_000.0);
    }

    private static String trimClip(String s, int cap) {
        if (s == null) return "";
        return s.length() > cap ? s.substring(0, cap) + "…" : s;
    }
}
