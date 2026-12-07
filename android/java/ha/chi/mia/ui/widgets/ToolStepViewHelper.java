package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 折叠工具组步骤行视图池与绑定辅助类（抽离自 ToolGroupBinder 以满足单文件行数与无同级引用约束）。
 */
public final class ToolStepViewHelper {
    public static final int MAX_RENDERED_STEPS = 12;

    public static final class RowViews {
        public final LinearLayout box;
        public final TextView head;
        public final TextView out;
        public final TextView inp;
        public final GradientDrawable bg = new GradientDrawable();
        public NativeTheme theme;
        public String kind;
        public String lastHead = "";
        public String lastOut = "";
        public String lastInp = "";
        public boolean outVisible;
        public boolean inpVisible;

        public RowViews(Context ctx, NativeTheme theme) {
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            box.setBackground(bg);

            head = new TextView(ctx);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            head.setTypeface(theme.bodyBoldTypeface);
            box.addView(head);

            out = new TextView(ctx);
            out.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            out.setMaxLines(10);
            out.setEllipsize(TextUtils.TruncateAt.END);
            out.setPadding(0, theme.dp(4), 0, 0);
            out.setVisibility(View.GONE);
            box.addView(out);

            inp = new TextView(ctx);
            inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            inp.setMaxLines(6);
            inp.setEllipsize(TextUtils.TruncateAt.END);
            inp.setPadding(0, theme.dp(4), 0, 0);
            inp.setVisibility(View.GONE);
            box.addView(inp);
        }
    }

    public static final class StepPoolState {
        public final RowViews[] rows = new RowViews[MAX_RENDERED_STEPS];
        public int poolSize;
        public TextView moreView;
        public boolean moreVisible;
        public String lastMoreText = "";
        public int moreColor;
    }

    private ToolStepViewHelper() {}

    public static void bindStepRows(
        Context ctx,
        LinearLayout detailBox,
        StepPoolState pool,
        List<ToolEntry> items,
        NativeTheme theme,
        Consumer<ToolEntry> onStepClick,
        Runnable onMoreClick
    ) {
        int total = items.size();
        int count = Math.min(total, MAX_RENDERED_STEPS);
        for (int i = 0; i < count; i++) {
            RowViews rv;
            if (i < pool.poolSize) {
                rv = pool.rows[i];
            } else {
                rv = new RowViews(ctx, theme);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                ilp.topMargin = theme.dp(6);
                int insertIdx = pool.moreView != null ? detailBox.getChildCount() - 1 : detailBox.getChildCount();
                detailBox.addView(rv.box, insertIdx, ilp);
                pool.rows[i] = rv;
                pool.poolSize = i + 1;
            }
            rv.box.setVisibility(View.VISIBLE);
            ToolEntry step = items.get(i);
            bindRow(rv, step, theme);
            rv.box.setOnClickListener(v -> {
                if (onStepClick != null) onStepClick.accept(step);
            });
        }
        for (int i = count; i < pool.poolSize; i++) {
            pool.rows[i].box.setVisibility(View.GONE);
        }

        if (total > MAX_RENDERED_STEPS) {
            if (pool.moreView == null) {
                TextView more = new TextView(ctx);
                more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                more.setPadding(0, theme.dp(6), 0, 0);
                detailBox.addView(more);
                pool.moreView = more;
            }
            if (!pool.moreVisible) {
                pool.moreVisible = true;
                pool.moreView.setVisibility(View.VISIBLE);
            }
            String moreText = "… 还有 " + (total - MAX_RENDERED_STEPS) + " 个步骤（点此查看全部）";
            if (!moreText.equals(pool.lastMoreText)) {
                pool.lastMoreText = moreText;
                pool.moreView.setText(moreText);
            }
            pool.moreView.setOnClickListener(v -> {
                if (onMoreClick != null) onMoreClick.run();
            });
            if (pool.moreColor != theme.fgMuted) {
                pool.moreColor = theme.fgMuted;
                pool.moreView.setTextColor(theme.fgMuted);
            }
        } else if (pool.moreView != null && pool.moreVisible) {
            pool.moreVisible = false;
            pool.moreView.setVisibility(View.GONE);
        }
    }

    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme) {
        boolean themeChanged = rv.theme != theme;
        if (themeChanged) {
            rv.bg.setColor(theme.surfaceAlt);
            rv.bg.setCornerRadius(theme.dpF(7));
            rv.head.setTextColor(theme.fg);
            rv.head.setTypeface(theme.bodyBoldTypeface);
            rv.out.setTextColor(theme.fgSub);
            rv.inp.setTextColor(theme.fgMuted);
            rv.inp.setTypeface(theme.monoTypeface);
        }

        String stBadge = "running".equals(entry.status()) ? " · 运行中"
            : "error".equals(entry.status()) ? " · 失败"
            : "cancelled".equals(entry.status()) ? " · 已取消" : "";
        String nextHead = entry.name() + stBadge + (entry.summary().isEmpty() ? "" : (" — " + entry.summary()));
        if (!nextHead.equals(rv.lastHead)) {
            rv.lastHead = nextHead;
            rv.head.setText(nextHead);
        }

        if (!entry.outputPreview().isEmpty()) {
            if (!rv.outVisible) {
                rv.outVisible = true;
                rv.out.setVisibility(View.VISIBLE);
            }
            String outStr = entry.outputPreview();
            if (!outStr.equals(rv.lastOut)) {
                rv.lastOut = outStr;
                rv.out.setText(outStr);
            }
            if (themeChanged || !entry.kind().equals(rv.kind)) {
                rv.out.setTypeface("thinking".equals(entry.kind()) ? theme.bodyTypeface : theme.monoTypeface);
                rv.kind = entry.kind();
            }
            clearInput(rv);
        } else if (!entry.inputPreview().isEmpty()) {
            clearOutput(rv);
            if (!rv.inpVisible) {
                rv.inpVisible = true;
                rv.inp.setVisibility(View.VISIBLE);
            }
            String inpStr = entry.inputPreview();
            if (!inpStr.equals(rv.lastInp)) {
                rv.lastInp = inpStr;
                rv.inp.setText(inpStr);
            }
        } else {
            clearOutput(rv);
            clearInput(rv);
        }
        rv.theme = theme;
    }

    private static void clearOutput(RowViews rv) {
        if (rv.outVisible) {
            rv.outVisible = false;
            rv.out.setVisibility(View.GONE);
        }
        if (!rv.lastOut.isEmpty()) {
            rv.lastOut = "";
            rv.out.setText("");
        }
    }

    private static void clearInput(RowViews rv) {
        if (rv.inpVisible) {
            rv.inpVisible = false;
            rv.inp.setVisibility(View.GONE);
        }
        if (!rv.lastInp.isEmpty()) {
            rv.lastInp = "";
            rv.inp.setText("");
        }
    }

    /** 工具动作动词骨架映射（供后续图标与动词统一对齐）。 */
    public static String toolVerb(String name) {
        if (name == null || name.isEmpty()) return "执行";
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("read") || n.contains("view")) return "读取";
        if (n.contains("edit") || n.contains("write")) return "修改";
        if (n.contains("bash") || n.contains("command") || n.contains("shell")) return "运行";
        if (n.contains("grep") || n.contains("find") || n.contains("list")) return "查找";
        if (n.contains("web") || n.contains("url")) return "检索";
        if (n.contains("agent")) return "子代理";
        if (n.contains("message")) return "发送";
        if (n.contains("todo") || n.contains("step")) return "清单";
        if (n.contains("schedule")) return "定时";
        if (n.contains("ask")) return "询问";
        return name;
    }

    /** 工具矢量图标名骨架映射。 */
    public static String toolIconName(String name) {
        if (name == null || name.isEmpty()) return "ic_tool_shell";
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("image") || n.contains("img")) return "ic_tool_img";
        if (n.contains("read") || n.contains("view")) return "ic_tool_read";
        if (n.contains("edit") || n.contains("write")) return "ic_tool_edit";
        if (n.contains("grep") || n.contains("find") || n.contains("list_dir")) return "ic_tool_search";
        if (n.contains("web") || n.contains("url")) return "ic_tool_web";
        if (n.contains("agent")) return "ic_tool_agent";
        if (n.contains("message")) return "ic_tool_msg";
        if (n.contains("todo") || n.contains("step")) return "ic_tool_list";
        if (n.contains("schedule")) return "ic_tool_clock";
        if (n.contains("ask")) return "ic_tool_ask";
        return "ic_tool_shell";
    }
}
