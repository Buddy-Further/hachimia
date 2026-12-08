package ha.chi.mia.ui.shell;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 原生只读详情弹窗集合（统一经 ThemeDialogHelper 实现 R3 零动画）。
 */
final class NativeDetailDialogs {
    private NativeDetailDialogs() {}

    static void showContextUsagePopover(
        View anchor,
        NativeTheme theme,
        ContextUsageState usage,
        ComposerModels.QuotaBrief quota,
        Runnable onRefreshQuota,
        Runnable onOpenUsage
    ) {
        if (anchor == null || anchor.getWindowToken() == null) {
            if (anchor != null) showContextUsageDialog(anchor.getContext(), theme, usage, quota);
            return;
        }
        QuotaPopoverHelper.show(anchor, theme, usage, quota, onRefreshQuota, onOpenUsage);
    }

    static void updateOpenQuotaPopover(
        NativeTheme theme,
        ContextUsageState usage,
        ComposerModels.QuotaBrief quota
    ) {
        QuotaPopoverHelper.updateIfShowing(theme, usage, quota);
    }

    static void dismissQuotaPopover() {
        QuotaPopoverHelper.dismiss();
    }

    static void showContextUsageDialog(
        Context ctx,
        NativeTheme theme,
        ContextUsageState usage,
        ComposerModels.QuotaBrief quota
    ) {
        ContextUsageState u = usage == null ? ContextUsageState.EMPTY : usage;
        StringBuilder sb = new StringBuilder();
        if (!u.hasDisplayData()) {
            sb.append(NativeTheme.t("当前暂无上下文用量数据。"));
        } else {
            sb.append(NativeTheme.t("压缩状态")).append("：")
                .append(u.compacting() ? NativeTheme.t("正在压缩") : NativeTheme.t("正常")).append('\n');
            sb.append(NativeTheme.t("当前上下文")).append("：")
                .append(u.contextTokens() >= 0
                    ? formatTokens(u.contextTokens()) + " (" + u.contextTokens() + " tokens)"
                    : "—").append('\n');
            sb.append(NativeTheme.t("窗口上限")).append("：")
                .append(u.contextWindow() > 0
                    ? formatTokens(u.contextWindow()) + " (" + u.contextWindow() + ")"
                    : "—").append('\n');
            sb.append(NativeTheme.t("自动压缩线")).append("：")
                .append(u.effectiveCompactLine() > 0
                    ? formatTokens(u.effectiveCompactLine()) + " (" + u.effectiveCompactLine() + ")"
                    : "—").append('\n');
            if (u.percent() >= 0) {
                sb.append(NativeTheme.t("上下文用量")).append("：").append(u.percent()).append('%');
            }
        }
        if (quota != null && quota.hasData()) {
            sb.append("\n\n").append(NativeTheme.t("额度与用量")).append("：\n");
            if (!quota.accountLabel().isEmpty()) {
                sb.append(quota.accountLabel()).append('\n');
            }
            if (!quota.buckets().isEmpty()) {
                for (ComposerModels.QuotaBucket b : quota.buckets()) {
                    sb.append(b.label()).append(' ').append(Math.round(Math.max(0.0, b.usedPct()))).append('%');
                    if (!b.resetAt().isEmpty()) {
                        sb.append(" · ").append(NativeTheme.f("{0} 重置", b.resetAt()));
                    }
                    sb.append('\n');
                }
            } else {
                sb.append(quota.detail().isEmpty() ? quota.shortLabel() : quota.detail()).append('\n');
            }
            if (quota.credits() >= 0) {
                sb.append(NativeTheme.f("AI Credits 剩余：{0}", quota.credits()));
            }
        }
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("用量"))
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
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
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
        if (summary != null && !summary.isEmpty()) sb.append(NativeTheme.t("摘要：")).append(summary).append("\n\n");
        if (input != null && !input.isEmpty()) sb.append(NativeTheme.t("【输入参数】")).append('\n').append(input).append("\n\n");
        if (output != null && !output.isEmpty()) sb.append(NativeTheme.t("【执行输出】")).append('\n').append(output);
        if (sb.length() == 0) sb.append(NativeTheme.t("（无详细内容）"));

        String fullText = sb.toString();
        ScrollView sv = buildMonoScroll(ctx, theme, fullText);
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle((name == null || name.isEmpty() ? NativeTheme.t("步骤清单") : name)
                + (status == null || status.isEmpty() ? "" : (" · " + status)))
            .setView(sv)
            .setPositiveButton(NativeTheme.t("复制全部"), (d, w) -> {
                if (onCopy != null) onCopy.accept(fullText, NativeTheme.t("步骤清单"));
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
            String st = "running".equals(e.status()) ? (" [" + NativeTheme.t("运行中") + "]")
                : ("error".equals(e.status()) ? (" [" + NativeTheme.t("失败") + "]") : "");
            String sum = e.summary().isEmpty() ? "" : (" — " + e.summary());
            labels[i] = (i + 1) + ". " + e.name() + st + sum;
        }
        String modalTitle = items.isEmpty()
            ? NativeTheme.t("步骤清单")
            : NativeTheme.f("全部步骤（{0}）", items.size());
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(modalTitle)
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
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("子代理") + " · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setMessage(NativeTheme.t("加载中…"))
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
            sb.append(NativeTheme.f("加载失败：{0}", error));
        } else if (steps == null || steps.isEmpty()) {
            sb.append(NativeTheme.t("该子代理暂无详细工具执行记录（或尚未落盘）。"));
        } else {
            if (more) sb.append(NativeTheme.f("（仅展示最近 {0} 条过程记录）", steps.size())).append("\n\n");
            for (int i = 0; i < steps.size(); i++) {
                DrawerModels.AgentStepItem s = steps.get(i);
                if ("tool_use".equals(s.role())) {
                    sb.append(NativeTheme.t("▸ [调用] ")).append(s.name());
                    if (!s.summary().isEmpty()) sb.append(" — ").append(s.summary());
                    sb.append('\n');
                    if (!s.text().isEmpty()) sb.append(trimClip(s.text(), 600)).append("\n\n");
                } else if ("tool_result".equals(s.role())) {
                    sb.append(s.ok() ? NativeTheme.t("  ✓ [结果] ") : NativeTheme.t("  ✗ [失败] "));
                    sb.append(trimClip(s.text(), 800)).append("\n\n");
                } else {
                    sb.append(NativeTheme.t("◆ [汇报]")).append('\n').append(trimClip(s.text(), 1200)).append("\n\n");
                }
            }
        }
        String text = sb.toString().trim();
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("子代理") + " · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setView(buildMonoScroll(ctx, theme, text))
            .setPositiveButton(NativeTheme.t("复制全部"), (d, w) -> {
                if (onCopy != null) onCopy.accept(text, NativeTheme.t("子代理"));
            })
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    static void showQuotaDialog(Context ctx, NativeTheme theme, ComposerModels.QuotaBrief quota) {
        String msg = quota != null && quota.hasData()
            ? (quota.detail().isEmpty() ? quota.shortLabel() : quota.detail())
            : NativeTheme.t("当前暂无额度或账本统计数据。");
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("额度速览"))
            .setMessage(msg)
            .setPositiveButton(NativeTheme.t("好"), null)
            .create();
        showNoAnim(dlg, theme);
    }

    private static void showNoAnim(AlertDialog dlg, NativeTheme theme) {
        Window w = dlg.getWindow();
        if (w != null && theme != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.tokens.bg2);
            bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(16f)));
            int strokePx = borderStrokePx(theme);
            if (strokePx > 0) bg.setStroke(strokePx, borderStrokeColor(theme));
            w.setBackgroundDrawable(bg);
        }
        ThemeDialogHelper.softenDetailDialog(dlg, theme);
        ThemeDialogHelper.showZeroAnim(dlg, d -> {
            if (theme != null) {
                TextView msgTv = dlg.findViewById(android.R.id.message);
                if (msgTv != null) {
                    msgTv.setTypeface(theme.uiTypeface);
                    msgTv.setIncludeFontPadding(false);
                }
                styleButton(dlg.getButton(AlertDialog.BUTTON_POSITIVE), theme, true);
                styleButton(dlg.getButton(AlertDialog.BUTTON_NEGATIVE), theme, false);
            }
        });
    }

    private static void styleButton(Button btn, NativeTheme theme, boolean accent) {
        if (btn == null) return;
        btn.setStateListAnimator(null);
        btn.setTextColor(accent ? theme.accent : theme.fgSub);
        btn.setTypeface(theme.uiBoldTypeface);
        btn.setIncludeFontPadding(false);
    }

    private static int borderStrokePx(NativeTheme theme) {
        if (theme == null || theme.tokens.borderCardDp <= 0f) return 0;
        return Math.max(1, Math.round(theme.dpF(theme.tokens.rules.dialogStrokeDp(theme.tokens.borderCardDp))));
    }

    private static int borderStrokeColor(NativeTheme theme) {
        return theme.tokens.rules.strokeColor(theme.tokens.borderSubtle, theme.tokens);
    }

    private static ScrollView buildMonoScroll(Context ctx, NativeTheme theme, String content) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(12));
        TextView tv = new TextView(ctx);
        tv.setText(content);
        tv.setTextColor(theme.fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        tv.setTypeface(theme.monoTypeface);
        tv.setIncludeFontPadding(false);
        tv.setLineSpacing(theme.dpF(3), 1f);
        box.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(box);
        return sv;
    }

    private static String formatTokens(int tokens) {
        if (tokens < 1000) return String.valueOf(Math.max(0, tokens));
        if (tokens < 9950) return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        if (tokens < 999_500) return Math.round(tokens / 1000.0) + "k";
        return String.format(Locale.ROOT, "%.2fM", tokens / 1_000_000.0);
    }

    private static String trimClip(String s, int cap) {
        if (s == null) return "";
        return s.length() > cap ? s.substring(0, cap) + "…" : s;
    }
}
