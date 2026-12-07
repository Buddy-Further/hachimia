package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.AgentsMiniStripView;
import ha.chi.mia.ui.widgets.ToolStepViewHelper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 折叠工具/思考步骤组独立绑定器（默认折叠零大文本负担，点开展示受控步长摘要）。 */
public final class ToolGroupBinder implements BlockBinder<ToolGroupBlock, LinearLayout> {
    private static final class StyleState {
        final GradientDrawable cardBg = new GradientDrawable();
        final GradientDrawable dotBg = new GradientDrawable();
        final ToolStepViewHelper.StepPoolState stepPool = new ToolStepViewHelper.StepPoolState();
        NativeTheme headerTheme;
        String lastStatus;
        NativeTheme lastTheme;
        List<ToolEntry> lastItems;
        BlockHostCallbacks callbacks;
        BlockActionSink actionSink;
        String blockId = "";
        String msgId = "";
        ToolGroupBlock currentBlock;
        AgentsMiniStripView agentsStrip;
        String lastTitle = "";
        String lastSummary = "";
        boolean expandedInit;
        boolean lastExpanded;

        StyleState() {
            dotBg.setShape(GradientDrawable.OVAL);
        }
    }

    private NativeTheme theme;

    public ToolGroupBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(5), theme.dp(14), theme.dp(5));
        card.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(theme.dp(12), theme.dp(9), theme.dp(12), theme.dp(9));
        card.addView(header, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        View statusDot = new View(ctx);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(theme.dp(7), theme.dp(7));
        dlp.rightMargin = theme.dp(8);
        header.addView(statusDot, dlp);

        TextView title = new TextView(ctx);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * theme.fontScale);
        title.setTypeface(theme.bodyBoldTypeface);
        header.addView(title);

        TextView summary = new TextView(ctx);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        summary.setMaxLines(1);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        summary.setPadding(theme.dp(8), 0, theme.dp(8), 0);
        header.addView(summary, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chevron = new ImageView(ctx);
        chevron.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        chevron.setContentDescription(NativeTheme.t("展开"));
        header.addView(chevron, new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16)));

        LinearLayout detailBox = new LinearLayout(ctx);
        detailBox.setOrientation(LinearLayout.VERTICAL);
        detailBox.setPadding(theme.dp(12), 0, theme.dp(12), theme.dp(10));
        detailBox.setVisibility(View.GONE);
        card.addView(detailBox, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AgentsMiniStripView agentsStrip = new AgentsMiniStripView(ctx, theme);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.setMargins(theme.dp(10), 0, theme.dp(10), theme.dp(8));
        card.addView(agentsStrip, alp);

        StyleState st = getOrInitState(card, header, statusDot);
        st.agentsStrip = agentsStrip;
        return card;
    }

    @Override
    public void bind(LinearLayout card, ToolGroupBlock block, BlockBindContext ctx) {
        LinearLayout header = (LinearLayout) card.getChildAt(0);
        View statusDot = header.getChildAt(0);
        TextView title = (TextView) header.getChildAt(1);
        TextView summary = (TextView) header.getChildAt(2);
        ImageView chevron = (ImageView) header.getChildAt(3);
        LinearLayout detailBox = (LinearLayout) card.getChildAt(1);
        StyleState state = getOrInitState(card, header, statusDot);

        state.callbacks = ctx.callbacks();
        state.actionSink = ctx.actionSink();
        state.blockId = block.blockId();
        state.msgId = block.msgId();
        state.currentBlock = block;

        boolean headerThemeChanged = state.headerTheme != theme;
        if (headerThemeChanged) {
            boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
            state.cardBg.setColor(theme.tokens.bg2);
            state.cardBg.setCornerRadius(theme.dpF(theme.tokens.cornerCardDp));
            float borderDp = theme.tokens.borderCardDp;
            if (borderDp <= 0f) {
                state.cardBg.setStroke(0, 0);
            } else {
                int strokeColor = goucheng ? theme.fg : theme.tokens.borderSubtle;
                state.cardBg.setStroke(Math.max(1, theme.dp(borderDp)), strokeColor);
            }
            title.setTextColor(theme.fg);
            title.setTypeface(theme.bodyBoldTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * theme.fontScale);
            summary.setTextColor(theme.fgSub);
            summary.setTypeface(theme.bodyTypeface);
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
            ThemeIcons.applyTo(chevron, "ic_chev_down", theme.fgMuted);
        }

        String status = block.status();
        if (headerThemeChanged || !status.equals(state.lastStatus)) {
            int dotColor = switch (status) {
                case "running" -> theme.warnColor;
                case "error" -> theme.errColor;
                case "cancelled" -> theme.fgMuted;
                default -> theme.okColor;
            };
            state.dotBg.setColor(dotColor);
            state.lastStatus = status;
        }
        state.headerTheme = theme;

        String nextTitle = block.title().isEmpty() ? NativeTheme.t("执行步骤") : block.title();
        if (!nextTitle.equals(state.lastTitle)) {
            state.lastTitle = nextTitle;
            title.setText(nextTitle);
        }
        String nextSummary = block.summary();
        if (!nextSummary.equals(state.lastSummary)) {
            state.lastSummary = nextSummary;
            summary.setText(nextSummary);
        }

        boolean expanded = ctx.callbacks() != null
            ? ctx.callbacks().isToolGroupExpanded(block.blockId())
            : block.expanded();
        if (!state.expandedInit || state.lastExpanded != expanded) {
            state.expandedInit = true;
            state.lastExpanded = expanded;
            chevron.setRotation(expanded ? 180f : 0f);
            chevron.setContentDescription(expanded ? NativeTheme.t("收起") : NativeTheme.t("展开"));
            detailBox.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }
        if (state.agentsStrip != null) {
            List<DrawerModels.AgentRecord> matchedAgents = List.of();
            if (ctx.callbacks() != null && !block.items().isEmpty()) {
                List<String> tids = new ArrayList<>(block.items().size());
                for (ToolEntry te : block.items()) if (!te.id().isEmpty()) tids.add(te.id());
                matchedAgents = ctx.callbacks().getAgentsForToolIds(tids);
            }
            state.agentsStrip.bind(matchedAgents, theme, (toolId, agentName) -> {
                if (state.actionSink != null) {
                    state.actionSink.onBlockAction("agent_open", state.blockId, toolId + "|" + agentName);
                }
            });
        }

        if (!expanded) {
            return;
        }
        List<ToolEntry> items = block.items();
        if (state.lastTheme == theme && items.equals(state.lastItems)) {
            return;
        }

        Context c = card.getContext();
        ToolStepViewHelper.bindStepRows(
            c, detailBox, state.stepPool, items, theme,
            step -> {
                if (state.actionSink != null) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", step.name());
                    m.put("status", step.status());
                    m.put("summary", step.summary());
                    m.put("input", step.inputPreview());
                    m.put("output", step.outputPreview());
                    state.actionSink.onBlockAction("tool_step_detail", state.blockId, JsonWriter.stringify(m));
                }
            },
            () -> {
                if (state.actionSink != null) {
                    state.actionSink.onBlockAction("tool_group_all", state.blockId, state.blockId);
                }
            }
        );

        state.lastTheme = theme;
        state.lastItems = items;
    }

    @Override
    public void bindPayload(LinearLayout card, ToolGroupBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(card, block, ctx);
    }

    private static StyleState getOrInitState(LinearLayout card, LinearLayout header, View statusDot) {
        Object tag = card.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        card.setBackground(s.cardBg);
        statusDot.setBackground(s.dotBg);
        header.setOnClickListener(v -> {
            if (s.callbacks != null) s.callbacks.onToggleToolGroup(s.blockId);
        });
        card.setOnLongClickListener(v -> {
            if (s.callbacks != null) s.callbacks.onLongPressMessage(s.msgId);
            return true;
        });
        card.setTag(s);
        return s;
    }
}
