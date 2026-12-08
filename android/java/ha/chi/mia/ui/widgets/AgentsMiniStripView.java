package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 独立平级可折叠子代理卡片 .agc（支持多状态计数、2 行富卡片、联络轨迹 .agc-feed 与运行中 1s 计时）。
 */
public final class AgentsMiniStripView extends LinearLayout {
    public interface OnAgentClick {
        void onOpenAgent(String toolId, String agentName);
    }

    private final Context ctx;
    private NativeTheme theme;
    private final GradientDrawable bg = new GradientDrawable();
    private final LinearLayout headRow;
    private final TextView chevView;
    private final TextView headView;
    private final LinearLayout statusBox;
    private final View divider;
    private final LinearLayout bodyBox;
    private final LinearLayout rowsBox;
    private final LinearLayout feedBox;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final List<AgentCardHelper.RunningMetaRef> runningRefs = new ArrayList<>();
    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow() || getVisibility() != VISIBLE || runningRefs.isEmpty()) return;
            long now = System.currentTimeMillis();
            for (AgentCardHelper.RunningMetaRef ref : runningRefs) {
                ref.metaView().setText(AgentCardHelper.formatAgentMeta(ref.agent(), now));
            }
            uiHandler.postDelayed(this, 1000L);
        }
    };

    private List<DrawerModels.AgentRecord> lastAgents = List.of();
    private NativeTheme lastTheme;
    private OnAgentClick onAgentClick;
    private Consumer<Boolean> onToggleExpanded;
    private Consumer<String> onLinkClick;
    private boolean expanded;
    private boolean showAllMsgs;
    private boolean bodyDirty;

    public AgentsMiniStripView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        setOrientation(VERTICAL);
        setBackground(bg);
        setVisibility(GONE);

        headRow = new LinearLayout(ctx);
        headRow.setOrientation(HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setMinimumHeight(theme.dp(35));
        headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        addView(headRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        chevView = new TextView(ctx);
        chevView.setText(SkinRules.toggleTriGlyph(false));
        chevView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10f));
        chevView.setTypeface(theme.uiTypeface);
        chevView.setIncludeFontPadding(false);
        chevView.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMarginEnd(theme.dp(8));
        headRow.addView(chevView, clp);

        headView = new TextView(ctx);
        headView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        headView.setTypeface(theme.uiBoldTypeface);
        headView.setIncludeFontPadding(false);
        headView.setMaxLines(1);
        headView.setEllipsize(TextUtils.TruncateAt.END);
        headRow.addView(headView, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusBox = new LinearLayout(ctx);
        statusBox.setOrientation(HORIZONTAL);
        statusBox.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(theme.dp(8));
        headRow.addView(statusBox, slp);

        divider = new View(ctx);
        divider.setVisibility(GONE);
        addView(divider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.borderPx(1f)));

        bodyBox = new LinearLayout(ctx);
        bodyBox.setOrientation(VERTICAL);
        bodyBox.setVisibility(GONE);
        addView(bodyBox, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rowsBox = new LinearLayout(ctx);
        rowsBox.setOrientation(VERTICAL);
        rowsBox.setVisibility(GONE);
        bodyBox.addView(rowsBox, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        feedBox = new LinearLayout(ctx);
        feedBox.setOrientation(VERTICAL);
        feedBox.setVisibility(GONE);
        bodyBox.addView(feedBox, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        headRow.setOnClickListener(v -> {
            setExpanded(!expanded);
            if (onToggleExpanded != null) onToggleExpanded.accept(expanded);
        });
    }

    public static String formatMultiStatusText(List<DrawerModels.AgentRecord> list) {
        if (list == null || list.isEmpty()) return "";
        int running = 0, done = 0, stopped = 0, failed = 0;
        for (DrawerModels.AgentRecord a : list) {
            switch (a.status()) {
                case "running" -> running++;
                case "done" -> done++;
                case "stopped" -> stopped++;
                default -> failed++;
            }
        }
        List<String> parts = new ArrayList<>(4);
        if (running > 0) parts.add(NativeTheme.f("{0} 在跑", running));
        if (done > 0) parts.add(NativeTheme.f("{0} 完成", done));
        if (stopped > 0) parts.add(NativeTheme.f("{0} 已停止", stopped));
        if (failed > 0) parts.add(NativeTheme.f("{0} 失败", failed));
        return String.join("  ", parts);
    }

    public void bind(List<DrawerModels.AgentRecord> agents, NativeTheme nextTheme, OnAgentClick listener) {
        bind(agents, nextTheme, false, null, listener, null);
    }

    public void bind(
        List<DrawerModels.AgentRecord> agents,
        NativeTheme nextTheme,
        boolean nextExpanded,
        Consumer<Boolean> onToggle,
        OnAgentClick listener
    ) {
        bind(agents, nextTheme, nextExpanded, onToggle, listener, null);
    }

    public void bind(
        List<DrawerModels.AgentRecord> agents,
        NativeTheme nextTheme,
        boolean nextExpanded,
        Consumer<Boolean> onToggle,
        OnAgentClick listener,
        Consumer<String> onLinkClick
    ) {
        this.onAgentClick = listener;
        this.onToggleExpanded = onToggle;
        this.onLinkClick = onLinkClick;
        List<DrawerModels.AgentRecord> list = agents == null ? List.of() : agents;
        if (list.isEmpty()) {
            stopTick();
            if (getVisibility() != GONE) setVisibility(GONE);
            lastAgents = List.of();
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        setExpanded(nextExpanded);
        if (nextTheme == lastTheme && Objects.equals(list, lastAgents)) {
            refreshTickState();
            return;
        }

        this.theme = nextTheme;
        this.lastTheme = nextTheme;
        this.lastAgents = list;
        renderContent(list);
    }

    private void renderContent(List<DrawerModels.AgentRecord> list) {
        SkinRules rules = theme.tokens.rules;
        bg.setColor(theme.tokens.bg2);
        bg.setCornerRadius(theme.dpF(rules.toolCardCornerDp()));
        bg.setStroke(theme.borderPx(1f), rules.toolCardBorderColor(theme.tokens, theme.dark));

        headRow.setMinimumHeight(theme.dp(35));
        headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        chevView.setTextColor(theme.tokens.fg3Decor);
        chevView.setTypeface(theme.uiTypeface);
        chevView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10f));
        headView.setTextColor(theme.fg);
        headView.setTypeface(theme.uiBoldTypeface);
        headView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        divider.setBackgroundColor(theme.tokens.bg3);

        headView.setText(NativeTheme.t("子代理") + " · " + list.size());
        bindMultiStatusBadges(list, rules);

        bodyDirty = true;
        if (expanded) {
            renderBody(list);
        } else {
            if (rowsBox.getChildCount() > 0) rowsBox.removeAllViews();
            if (feedBox.getChildCount() > 0) feedBox.removeAllViews();
            runningRefs.clear();
            stopTick();
        }
    }

    private void renderBody(List<DrawerModels.AgentRecord> list) {
        bodyDirty = false;
        rowsBox.removeAllViews();
        runningRefs.clear();
        long nowMs = System.currentTimeMillis();
        int cap = Math.min(list.size(), 16);
        for (int i = 0; i < cap; i++) {
            rowsBox.addView(AgentCardHelper.buildAgentRow(
                ctx, list.get(i), theme, nowMs, runningRefs, onAgentClick, onLinkClick));
        }
        renderTraceFeed(list);
        refreshTickState();
    }

    private void renderTraceFeed(List<DrawerModels.AgentRecord> list) {
        AgentCardHelper.bindTraceFeed(
            ctx, feedBox, list, theme, showAllMsgs,
            () -> {
                showAllMsgs = !showAllMsgs;
                renderTraceFeed(lastAgents);
            },
            onLinkClick
        );
    }

    private void bindMultiStatusBadges(List<DrawerModels.AgentRecord> list, SkinRules rules) {
        int running = 0, done = 0, stopped = 0, failed = 0;
        for (DrawerModels.AgentRecord a : list) {
            switch (a.status()) {
                case "running" -> running++;
                case "done" -> done++;
                case "stopped" -> stopped++;
                default -> failed++;
            }
        }
        int idx = 0;
        if (running > 0) bindBadgeAt(idx++, "○ " + NativeTheme.f("{0} 在跑", running), rules.runningStatusInk(theme.tokens));
        if (done > 0) bindBadgeAt(idx++, NativeTheme.f("{0} 完成", done), theme.okColor);
        if (stopped > 0) bindBadgeAt(idx++, NativeTheme.f("{0} 已停止", stopped), theme.errColor);
        if (failed > 0) bindBadgeAt(idx++, NativeTheme.f("{0} 失败", failed), theme.errColor);
        for (int i = idx; i < statusBox.getChildCount(); i++) {
            View child = statusBox.getChildAt(i);
            if (child.getVisibility() != GONE) child.setVisibility(GONE);
        }
        int vis = idx > 0 ? VISIBLE : GONE;
        if (statusBox.getVisibility() != vis) statusBox.setVisibility(vis);
    }

    private void bindBadgeAt(int idx, String text, int color) {
        TextView tv;
        if (idx < statusBox.getChildCount() && statusBox.getChildAt(idx) instanceof TextView existing) {
            tv = existing;
            if (tv.getVisibility() != VISIBLE) tv.setVisibility(VISIBLE);
        } else {
            tv = new TextView(ctx);
            tv.setIncludeFontPadding(false);
            tv.setMaxLines(1);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (idx > 0) lp.setMarginStart(theme.dp(8));
            statusBox.addView(tv, lp);
        }
        if (!text.contentEquals(tv.getText())) tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
        tv.setTypeface(theme.uiTypeface);
    }

    private void setExpanded(boolean nextExpanded) {
        this.expanded = nextExpanded;
        chevView.setRotation(0f);
        chevView.setText(SkinRules.toggleTriGlyph(nextExpanded));
        int vis = nextExpanded ? VISIBLE : GONE;
        if (divider.getVisibility() != vis) divider.setVisibility(vis);
        if (bodyBox.getVisibility() != vis) bodyBox.setVisibility(vis);
        if (rowsBox.getVisibility() != vis) rowsBox.setVisibility(vis);
        if (nextExpanded && bodyDirty && !lastAgents.isEmpty()) {
            renderBody(lastAgents);
        } else {
            refreshTickState();
        }
    }

    private void refreshTickState() {
        stopTick();
        if (expanded && !runningRefs.isEmpty() && isAttachedToWindow() && getVisibility() == VISIBLE) {
            uiHandler.postDelayed(tickRunnable, 1000L);
        }
    }

    private void stopTick() {
        uiHandler.removeCallbacks(tickRunnable);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshTickState();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTick();
        super.onDetachedFromWindow();
    }
}
