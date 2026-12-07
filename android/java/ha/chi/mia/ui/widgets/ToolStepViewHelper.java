package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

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
        public final LinearLayout headRow;
        public final ImageView icon;
        public final TextView head;
        public final TextView out;
        public final TextView inp;
        public final GradientDrawable bg = new GradientDrawable();
        public NativeTheme theme;
        public String kind;
        public String lastIconName = "";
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

            headRow = new LinearLayout(ctx);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            box.addView(headRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
            ilp.rightMargin = theme.dp(8);
            headRow.addView(icon, ilp);

            head = new TextView(ctx);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
            head.setTypeface(theme.bodyBoldTypeface);
            headRow.addView(head, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            out = new TextView(ctx);
            out.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
            out.setMaxLines(10);
            out.setEllipsize(TextUtils.TruncateAt.END);
            out.setPadding(0, theme.dp(4), 0, 0);
            out.setVisibility(View.GONE);
            box.addView(out);

            inp = new TextView(ctx);
            inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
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
        public NativeTheme moreTheme;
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
                more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
                more.setPadding(0, theme.dp(6), 0, 0);
                detailBox.addView(more);
                pool.moreView = more;
            }
            if (!pool.moreVisible) {
                pool.moreVisible = true;
                pool.moreView.setVisibility(View.VISIBLE);
            }
            String moreText = NativeTheme.f("… 还有 {0} 个步骤（点此查看全部）", total - MAX_RENDERED_STEPS);
            if (!moreText.equals(pool.lastMoreText)) {
                pool.lastMoreText = moreText;
                pool.moreView.setText(moreText);
            }
            pool.moreView.setOnClickListener(v -> {
                if (onMoreClick != null) onMoreClick.run();
            });
            if (pool.moreTheme != theme) {
                pool.moreTheme = theme;
                pool.moreView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
                pool.moreView.setTypeface(theme.bodyTypeface);
            }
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
            boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
            rv.bg.setColor(theme.tokens.bg3);
            rv.bg.setCornerRadius(goucheng ? 0f : theme.dpF(Math.min(10f, theme.tokens.cornerChipDp)));
            rv.bg.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);
            rv.head.setTextColor(theme.fg);
            rv.head.setTypeface(theme.bodyBoldTypeface);
            rv.head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
            rv.out.setTextColor(theme.fgSub);
            rv.out.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
            rv.inp.setTextColor(theme.fgMuted);
            rv.inp.setTypeface(theme.monoTypeface);
            rv.inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
        }

        String iconName = toolIconName(entry.name(), entry.inputPreview());
        if (themeChanged || !iconName.equals(rv.lastIconName)) {
            rv.lastIconName = iconName;
            ThemeIcons.applyTo(rv.icon, iconName, theme.fgSub);
        }

        String stBadge = "running".equals(entry.status()) ? (" · " + NativeTheme.t("运行中"))
            : "error".equals(entry.status()) ? (" · " + NativeTheme.t("失败"))
            : "cancelled".equals(entry.status()) ? (" · " + NativeTheme.t("已取消")) : "";
        String verb = toolVerb(entry.name());
        String nextHead = verb + stBadge + (entry.summary().isEmpty() ? "" : (" — " + entry.summary()));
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

    private static String normalizeToolKey(String name) {
        if (name == null) return "";
        String s = name.trim();
        if (s.regionMatches(true, 0, "run ", 0, 4)) s = s.substring(4).trim();
        int paren = s.lastIndexOf(" (");
        if (paren > 0 && s.endsWith(")")) s = s.substring(0, paren).trim();
        return s.toLowerCase(Locale.ROOT);
    }

    private static boolean hasImageExtension(String inputPreview) {
        if (inputPreview == null || inputPreview.isEmpty()) return false;
        String s = inputPreview.toLowerCase(Locale.ROOT);
        return s.contains(".png") || s.contains(".jpg") || s.contains(".jpeg")
            || s.contains(".gif") || s.contains(".webp") || s.contains(".bmp")
            || s.contains(".avif") || s.contains(".heic");
    }

    /** 工具动作动词本地化映射（对齐 Web TOOL_VERB，经 NativeTheme.t 本地化）。 */
    public static String toolVerb(String name) {
        if (name == null || name.isEmpty()) return NativeTheme.t("执行");
        String n = normalizeToolKey(name);
        switch (n) {
            case "read_file": case "view_file": case "read": case "notebookread":
                return NativeTheme.t("读取");
            case "write_file": case "write_to_file": case "write":
                return NativeTheme.t("写入");
            case "edit_file": case "replace_file_content": case "multi_replace_file_content":
            case "edit": case "multiedit": case "notebookedit":
                return NativeTheme.t("修改");
            case "run_command": case "bash": case "run_shell": case "powershell":
                return NativeTheme.t("运行");
            case "grep_search": case "grep":
                return NativeTheme.t("搜索");
            case "find_by_name": case "glob":
                return NativeTheme.t("查找");
            case "list_dir": case "ls":
                return NativeTheme.t("列目录");
            case "search_web": case "websearch":
                return NativeTheme.t("搜网页");
            case "read_url_content": case "webfetch":
                return NativeTheme.t("读网页");
            case "invoke_subagent": case "agent": case "task":
                return NativeTheme.t("委派");
            case "run_workflow":
                return NativeTheme.t("工作流");
            case "send_message":
                return NativeTheme.t("发消息");
            case "ask_question": case "askuserquestion":
                return NativeTheme.t("询问");
            case "update_steps":
                return NativeTheme.t("更新步骤");
            case "todowrite": case "todoread":
                return NativeTheme.t("更新待办");
            case "manage_task":
                return NativeTheme.t("管理任务");
            case "schedule":
                return NativeTheme.t("定时");
            default:
                break;
        }
        if (n.contains("read") || n.contains("view")) return NativeTheme.t("读取");
        if (n.contains("write")) return NativeTheme.t("写入");
        if (n.contains("edit") || n.contains("replace")) return NativeTheme.t("修改");
        if (n.contains("bash") || n.contains("command") || n.contains("shell")) return NativeTheme.t("运行");
        if (n.contains("grep") || n.contains("find") || n.contains("list")) return NativeTheme.t("查找");
        if (n.contains("web") || n.contains("url")) return NativeTheme.t("搜网页");
        if (n.contains("agent") || n.contains("workflow")) return NativeTheme.t("委派");
        if (n.contains("message")) return NativeTheme.t("发消息");
        if (n.contains("todo") || n.contains("step")) return NativeTheme.t("清单");
        if (n.contains("schedule")) return NativeTheme.t("定时");
        if (n.contains("ask")) return NativeTheme.t("询问");
        return name;
    }

    /** 工具矢量图标名映射（覆盖全部 11 个 ic_tool_* 资源）。 */
    public static String toolIconName(String name) {
        return toolIconName(name, "");
    }

    public static String toolIconName(String name, String inputPreview) {
        if (name == null || name.isEmpty()) return "ic_tool_shell";
        String n = normalizeToolKey(name);
        if (n.contains("image") || n.contains("img")) return "ic_tool_img";
        if (n.contains("read") || n.contains("view")) {
            return hasImageExtension(inputPreview) ? "ic_tool_img" : "ic_tool_read";
        }
        if (n.contains("edit") || n.contains("write") || n.contains("replace")) return "ic_tool_edit";
        if (n.equals("ls") || n.contains("grep") || n.contains("find") || n.contains("glob") || n.contains("list_dir")) {
            return "ic_tool_search";
        }
        if (n.contains("web") || n.contains("url") || n.contains("fetch")) return "ic_tool_web";
        if (n.contains("todo") || n.contains("step") || n.equals("manage_task")
            || n.equals("taskcreate") || n.equals("taskupdate") || n.equals("tasklist") || n.equals("taskget")) {
            return "ic_tool_list";
        }
        if (n.contains("agent") || n.contains("workflow") || n.equals("task")) return "ic_tool_agent";
        if (n.contains("message") || n.contains("msg")) return "ic_tool_msg";
        if (n.contains("schedule") || n.contains("cron") || n.contains("timer")) return "ic_tool_clock";
        if (n.contains("ask")) return "ic_tool_ask";
        return "ic_tool_shell";
    }
}
