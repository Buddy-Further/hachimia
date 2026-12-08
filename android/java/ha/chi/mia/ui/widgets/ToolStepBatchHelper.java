package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 连续同类已完成工具步骤批量折叠辅助类（对齐 Web foldRuns：读取 N 张图片 / 运行 N 条命令等）。
 */
public final class ToolStepBatchHelper {
    public record FoldedStep(
        boolean isBatch,
        String category,
        boolean allImages,
        String key,
        List<ToolEntry> entries,
        int startIndex
    ) {}

    private ToolStepBatchHelper() {}

    public static List<FoldedStep> foldRuns(List<ToolEntry> items, String groupBlockId) {
        if (items == null || items.isEmpty()) return List.of();
        String gid = groupBlockId == null ? "" : groupBlockId;
        if (countTools(items) < 3) {
            List<FoldedStep> flat = new ArrayList<>(items.size());
            for (int i = 0; i < items.size(); i++) {
                ToolEntry e = items.get(i);
                String key = !e.id().isEmpty() ? e.id() : (gid + ":" + i);
                flat.add(new FoldedStep(false, "", false, key, List.of(e), i));
            }
            return flat;
        }
        List<FoldedStep> out = new ArrayList<>(items.size());
        List<ToolEntry> run = new ArrayList<>();
        String runCat = "";
        int runStart = 0;

        for (int i = 0; i < items.size(); i++) {
            ToolEntry e = items.get(i);
            String cat = foldableCategory(e);
            if (cat.isEmpty()) {
                flushRun(out, run, runCat, runStart, gid);
                out.add(new FoldedStep(false, "", false,
                    !e.id().isEmpty() ? e.id() : (gid + ":" + i), List.of(e), i));
                continue;
            }
            if (!run.isEmpty() && !runCat.equals(cat)) {
                flushRun(out, run, runCat, runStart, gid);
            }
            if (run.isEmpty()) {
                runCat = cat;
                runStart = i;
            }
            run.add(e);
        }
        flushRun(out, run, runCat, runStart, gid);
        return out;
    }

    private static int countTools(List<ToolEntry> items) {
        int n = 0;
        for (ToolEntry e : items) {
            if (e != null && !e.isThinking()) n++;
        }
        return n;
    }

    private static String foldableCategory(ToolEntry e) {
        if (e == null || e.isThinking() || !e.isDone()) return "";
        String cat = e.category();
        return switch (cat) {
            case "read", "edit", "shell", "search" -> cat;
            default -> "";
        };
    }

    private static void flushRun(
        List<FoldedStep> out,
        List<ToolEntry> run,
        String runCat,
        int runStart,
        String gid
    ) {
        if (run.isEmpty()) return;
        if (run.size() >= 2) {
            boolean allImgs = "read".equals(runCat);
            if (allImgs) {
                for (ToolEntry e : run) {
                    if (!ToolStepContentFormatter.isImageToolEntry(e)) {
                        allImgs = false;
                        break;
                    }
                }
            }
            String firstId = run.get(0).id();
            String key = gid + ":run:" + runCat + ":" + (!firstId.isEmpty() ? firstId : String.valueOf(runStart));
            out.add(new FoldedStep(true, runCat, allImgs, key, List.copyOf(run), runStart));
        } else {
            ToolEntry single = run.get(0);
            String key = !single.id().isEmpty() ? single.id() : (gid + ":" + runStart);
            out.add(new FoldedStep(false, "", false, key, List.of(single), runStart));
        }
        run.clear();
    }

    public static String batchSummaryLabel(FoldedStep batch) {
        int n = batch.entries().size();
        return switch (batch.category()) {
            case "read" -> batch.allImages()
                ? NativeTheme.f("读取 {0} 张图片", n)
                : NativeTheme.f("读取 {0} 个文件", n);
            case "edit" -> NativeTheme.f("修改 {0} 个文件", n);
            case "shell" -> NativeTheme.f("运行 {0} 条命令", n);
            case "search" -> NativeTheme.f("搜索 {0} 次", n);
            default -> NativeTheme.f("{0} 个步骤", n);
        };
    }

    public static String batchIconName(FoldedStep batch) {
        if ("read".equals(batch.category()) && batch.allImages()) return "ic_tool_img";
        return switch (batch.category()) {
            case "read" -> "ic_tool_read";
            case "edit" -> "ic_tool_edit";
            case "search" -> "ic_tool_search";
            default -> "ic_tool_shell";
        };
    }

    public static CharSequence formatBatchHead(FoldedStep batch, NativeTheme theme, String cwd) {
        String label = batchSummaryLabel(batch);
        SpannableStringBuilder sb = new SpannableStringBuilder(label);
        int sp = label.indexOf(' ');
        int verbEnd = sp > 0 ? sp : label.length();
        sb.setSpan(new ForegroundColorSpan(theme.tokens.toolColor), 0, verbEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (verbEnd < label.length()) {
            sb.setSpan(new ForegroundColorSpan(theme.fg), verbEnd, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        ToolEntry first = batch.entries().get(0);
        String peek = first.targetPath();
        if (!peek.isEmpty()) {
            if ("read".equals(batch.category()) || "edit".equals(batch.category())) {
                int sl = peek.lastIndexOf('/');
                if (sl >= 0 && sl + 1 < peek.length()) peek = peek.substring(sl + 1);
            } else {
                peek = ToolStepContentFormatter.shortToolArg(peek, cwd);
            }
            int s = sb.length();
            sb.append("  ").append(peek);
            sb.setSpan(new ForegroundColorSpan(theme.tokens.fg3Decor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    static void bindBatchRow(
        Context ctx,
        ToolStepViewHelper.RowViews rv,
        FoldedStep batch,
        NativeTheme theme,
        String cwd,
        boolean expanded,
        ToolStepViewHelper.StepExpandState expandState,
        Consumer<ToolEntry> onStepLongClick,
        Consumer<String> onLinkClick
    ) {
        SkinRules rules = theme.tokens.rules;
        rv.box.setMinimumHeight(0);
        rv.headRow.setMinimumHeight(theme.dp(35));
        rv.bg.setColor(theme.tokens.bg2);
        rv.bg.setCornerRadius(theme.dpF(rules.toolCardCornerDp()));
        rv.bg.setStroke(theme.borderPx(1f), rules.toolCardBorderColor(theme.tokens, theme.dark));
        rv.box.setBackground(rv.bg);

        rv.headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        rv.chev.setTextColor(theme.tokens.fg3Decor);
        rv.chev.setTypeface(theme.uiTypeface);
        rv.chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10f));
        rv.chev.setIncludeFontPadding(false);
        rv.chev.animate().cancel();
        rv.chev.setText(SkinRules.toggleTriGlyph(false));
        rv.chev.setRotation(expanded ? 90f : 0f);

        rv.icon.setVisibility(View.VISIBLE);
        String iconName = batchIconName(batch);
        if (rv.theme != theme || !iconName.equals(rv.lastIconName)) {
            rv.lastIconName = iconName;
            ThemeIcons.applyTo(rv.icon, iconName, theme.fgSub);
        }

        rv.head.setTypeface(theme.uiTypeface);
        rv.head.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        rv.head.setIncludeFontPadding(false);
        rv.head.setEllipsize(TextUtils.TruncateAt.END);
        CharSequence headText = formatBatchHead(batch, theme, cwd);
        rv.lastHead = headText.toString();
        rv.head.setText(headText);

        // 折叠批量摘要行右侧不显示「完成」标签
        ToolGroupHeadHelper.applySpinningIcon(rv.status, false, theme.fgMuted, theme);
        rv.status.setVisibility(View.GONE);
        rv.lastStatus = "";
        rv.lastError = false;
        if (rv.jumpBtn != null) rv.jumpBtn.setVisibility(View.GONE);
        rv.bodyBox.setVisibility(View.GONE);
        rv.outVisible = false;
        rv.inpVisible = false;
        rv.stepExpanded = expanded;
        rv.theme = theme;

        bindBatchChildren(ctx, rv, batch, theme, cwd, expanded, expandState, onStepLongClick, onLinkClick);

        rv.headRow.setOnClickListener(v -> {
            boolean next = !rv.stepExpanded;
            rv.stepExpanded = next;
            if (expandState != null) expandState.setExpanded(batch.key(), next);
            UiMotion.rotateTo(rv.chev, next ? 90f : 0f, 150L);
            bindBatchChildren(ctx, rv, batch, theme, cwd, next, expandState, onStepLongClick, onLinkClick);
        });
        rv.headRow.setOnLongClickListener(null);
        rv.box.setOnLongClickListener(null);
    }

    @SuppressWarnings("unchecked")
    private static void bindBatchChildren(
        Context ctx,
        ToolStepViewHelper.RowViews rv,
        FoldedStep batch,
        NativeTheme theme,
        String cwd,
        boolean expanded,
        ToolStepViewHelper.StepExpandState expandState,
        Consumer<ToolEntry> onStepLongClick,
        Consumer<String> onLinkClick
    ) {
        if (rv.subBox == null) return;
        if (!expanded) {
            rv.subBox.setVisibility(View.GONE);
            return;
        }
        rv.subBox.setVisibility(View.VISIBLE);
        List<ToolEntry> items = batch.entries();
        List<ToolStepViewHelper.RowViews> childPool = rv.subBox.getTag() instanceof List<?> l
            ? (List<ToolStepViewHelper.RowViews>) l
            : new ArrayList<>();
        rv.subBox.setTag(childPool);

        for (int i = 0; i < items.size(); i++) {
            ToolStepViewHelper.RowViews crv;
            if (i < childPool.size()) {
                crv = childPool.get(i);
            } else {
                crv = new ToolStepViewHelper.RowViews(ctx, theme);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = theme.dp(4);
                rv.subBox.addView(crv.box, lp);
                childPool.add(crv);
            }
            crv.box.setVisibility(View.VISIBLE);
            ToolEntry step = items.get(i);
            String stepKey = !step.id().isEmpty() ? step.id() : (batch.key() + ":" + i);
            boolean stepOpen = expandState != null && expandState.isExpanded(stepKey);
            ToolStepViewHelper.bindRow(crv, step, theme, stepOpen, cwd, onLinkClick);
            crv.headRow.setOnClickListener(v -> {
                boolean next = !crv.stepExpanded;
                crv.stepExpanded = next;
                if (expandState != null) expandState.setExpanded(stepKey, next);
                crv.chev.setText(SkinRules.toggleTriGlyph(next));
                crv.bodyBox.setVisibility(next && (crv.outVisible || crv.inpVisible) ? View.VISIBLE : View.GONE);
            });
            View.OnLongClickListener lc = v -> {
                if (onStepLongClick != null) onStepLongClick.accept(step);
                return true;
            };
            crv.headRow.setOnLongClickListener(lc);
            crv.box.setOnLongClickListener(lc);
        }
        for (int i = items.size(); i < childPool.size(); i++) {
            childPool.get(i).box.setVisibility(View.GONE);
        }
    }
}
