package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.Objects;

/**
 * 纯展示原生子代理 AgentsCard 摘要条（挂载在 ToolGroup 卡底部，点击某一行按需懒拉取子代理执行过程）。
 */
public final class AgentsMiniStripView extends LinearLayout {
    public interface OnAgentClick {
        void onOpenAgent(String toolId, String agentName);
    }

    private final Context ctx;
    private NativeTheme theme;
    private final GradientDrawable bg = new GradientDrawable();
    private final TextView headView;
    private final LinearLayout rowsBox;

    private List<DrawerModels.AgentRecord> lastAgents = List.of();
    private NativeTheme lastTheme;
    private OnAgentClick onAgentClick;

    public AgentsMiniStripView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        setOrientation(VERTICAL);
        setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
        setBackground(bg);
        setVisibility(GONE);

        headView = new TextView(ctx);
        headView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        headView.setTypeface(theme.bodyBoldTypeface);
        addView(headView);

        rowsBox = new LinearLayout(ctx);
        rowsBox.setOrientation(VERTICAL);
        addView(rowsBox, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void bind(List<DrawerModels.AgentRecord> agents, NativeTheme nextTheme, OnAgentClick listener) {
        this.onAgentClick = listener;
        List<DrawerModels.AgentRecord> list = agents == null ? List.of() : agents;
        if (list.isEmpty()) {
            if (getVisibility() != GONE) setVisibility(GONE);
            lastAgents = List.of();
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (nextTheme == lastTheme && Objects.equals(list, lastAgents)) return;

        this.theme = nextTheme;
        this.lastTheme = nextTheme;
        this.lastAgents = list;

        bg.setColor(theme.surfaceAlt);
        bg.setCornerRadius(theme.dpF(8));
        bg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        headView.setTextColor(theme.accent);
        headView.setTypeface(theme.bodyBoldTypeface);

        int running = 0, done = 0;
        for (DrawerModels.AgentRecord a : list) {
            if ("running".equals(a.status())) running++;
            else if ("done".equals(a.status())) done++;
        }
        StringBuilder h = new StringBuilder("子代理 · ").append(list.size());
        if (running > 0) h.append(" · ").append(running).append(" 在跑");
        if (done > 0) h.append(" · ").append(done).append(" 完成");
        headView.setText(h.toString());

        rowsBox.removeAllViews();
        int cap = Math.min(list.size(), 10);
        for (int i = 0; i < cap; i++) {
            DrawerModels.AgentRecord a = list.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int indent = theme.dp(Math.min(3, Math.max(0, a.depth() - 1)) * 12);
            row.setPadding(indent, theme.dp(5), 0, theme.dp(3));

            View dot = new View(ctx);
            GradientDrawable dd = new GradientDrawable();
            dd.setShape(GradientDrawable.OVAL);
            dd.setColor("running".equals(a.status()) ? theme.warnColor
                : "done".equals(a.status()) ? theme.okColor : theme.errColor);
            dot.setBackground(dd);
            LayoutParams dlp = new LayoutParams(theme.dp(6), theme.dp(6));
            dlp.rightMargin = theme.dp(7);
            row.addView(dot, dlp);

            StringBuilder label = new StringBuilder(a.name());
            if (a.steps() > 0) label.append(" · ").append(a.steps()).append(" 步");
            String sub = "running".equals(a.status()) ? a.now() : a.why();
            if (!sub.isEmpty()) label.append(" — ").append(sub);
            TextView tv = new TextView(ctx);
            tv.setText(label.toString());
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tv.setTypeface(theme.bodyTypeface);
            tv.setTextColor(theme.fg);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView open = new TextView(ctx);
            open.setText("过程 ▸");
            open.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            open.setTypeface(theme.bodyTypeface);
            open.setTextColor(theme.accent);
            open.setPadding(theme.dp(8), 0, 0, 0);
            row.addView(open);

            row.setOnClickListener(v -> {
                if (onAgentClick != null) onAgentClick.onOpenAgent(a.tool(), a.name());
            });
            rowsBox.addView(row);
        }
    }
}
