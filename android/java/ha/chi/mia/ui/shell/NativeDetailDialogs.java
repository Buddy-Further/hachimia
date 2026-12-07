package ha.chi.mia.ui.shell;

import android.app.AlertDialog;
import android.content.Context;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 原生只读详情弹窗集合（工具步骤全量输入输出、超过 12 步全部步骤列表、子代理过程懒拉取、额度详情）。
 */
final class NativeDetailDialogs {
    private NativeDetailDialogs() {}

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
        new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle((name == null || name.isEmpty() ? "步骤详情" : name)
                + (status == null || status.isEmpty() ? "" : (" · " + status)))
            .setView(sv)
            .setPositiveButton("复制全部", (d, w) -> {
                if (onCopy != null) onCopy.accept(fullText, "步骤内容");
            })
            .setNegativeButton("关闭", null)
            .show();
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
        new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle(group.title() + "（共 " + items.size() + " 步）")
            .setItems(labels, (d, which) -> {
                if (onPickStep != null && which >= 0 && which < items.size()) {
                    onPickStep.accept(items.get(which));
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    static AlertDialog showAgentLoadingDialog(Context ctx, NativeTheme theme, String agentName) {
        return new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("子代理过程 · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setMessage("正在按需拉取子代理执行记录…")
            .setNegativeButton("取消", null)
            .show();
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
        new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("子代理 · " + (agentName == null || agentName.isEmpty() ? "agent" : agentName))
            .setView(buildMonoScroll(ctx, theme, text))
            .setPositiveButton("复制记录", (d, w) -> {
                if (onCopy != null) onCopy.accept(text, "子代理过程");
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    static void showQuotaDialog(Context ctx, NativeTheme theme, ComposerModels.QuotaBrief quota) {
        String msg = quota != null && quota.hasData()
            ? (quota.detail().isEmpty() ? quota.shortLabel() : quota.detail())
            : "当前暂无额度或账本统计数据。";
        new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("额度与用量速览")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .show();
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

    private static String trimClip(String s, int cap) {
        if (s == null) return "";
        return s.length() > cap ? s.substring(0, cap) + "…" : s;
    }
}
