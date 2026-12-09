package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels.QuotaBrief;
import ha.chi.mia.ui.model.NativeSettingsStatus.Item;
import ha.chi.mia.ui.net.NativeSettingsStatusClient;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Settings summaries using real gateway data. Management actions stay in their dedicated tools. */
final class NativeSettingsOverview extends LinearLayout {
    enum Kind { DEVICE, UPDATE, USAGE, TROUBLE }

    private final NativeTheme theme;
    private final NativeSettingsStatusClient gateway;
    private final Supplier<List<Item>> source;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-settings-overview");
        t.setDaemon(true);
        return t;
    });
    private final TextView refresh, state;
    private final LinearLayout rows;
    private volatile boolean destroyed;

    NativeSettingsOverview(Activity act, NativeTheme theme, Kind kind, QuotaBrief quota, Runnable openTool) {
        super(act);
        this.theme = theme;
        setOrientation(VERTICAL);
        gateway = new NativeSettingsStatusClient(act);
        source = switch (kind) {
            case DEVICE -> gateway::device;
            case UPDATE -> gateway::updates;
            case USAGE -> gateway::energy;
            case TROUBLE -> gateway::diagnostics;
        };
        String info = switch (kind) {
            case DEVICE -> "显示主力版的设备状态。配对、授权和开关仍在主力版设置。";
            case UPDATE -> "显示主力版已知的更新状态。此页不检查网络更新，也不安装。";
            case USAGE -> "耗电数据来自主力版，只显示今日摘要。";
            case TROUBLE -> "显示主力版最近的自检摘要。";
        };
        addView(text(NativeTheme.t(info), 13f, theme.fgSub, false));
        if (kind == Kind.USAGE) {
            addView(text(NativeTheme.t("上次加载的额度（已用）"), 14f, theme.fg, true));
            if (quota.hasData()) {
                for (var item : quota.buckets()) {
                    if (Double.isFinite(item.usedPct()) && item.usedPct() >= 0) {
                        row(this, item.label(), item.resetAt(), NativeTheme.f("已用 {0}%", Math.round(item.usedPct())));
                    }
                }
                if (quota.buckets().isEmpty() && !quota.shortLabel().isEmpty()) {
                    row(this, NativeTheme.t("额度与用量"), quota.shortLabel(), "");
                }
                if (quota.stale()) {
                    addView(text(NativeTheme.t("订阅额度同步失败，当前显示旧缓存"), 12f, theme.warnColor, false));
                }
                if (quota.credits() >= 0) row(this, NativeTheme.f("AI Credits 剩余：{0}", quota.credits()), "", "");
            } else addView(text(NativeTheme.t("状态未知"), 13f, theme.fgSub, false));
        }
        LinearLayout controls = new LinearLayout(act);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        var actionScroll = new HorizontalScrollView(act);
        actionScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.addView(controls, new HorizontalScrollView.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(actionScroll);
        refresh = button(kind == Kind.USAGE ? "刷新耗电" : "刷新", this::reload);
        controls.addView(refresh);
        if (openTool != null) {
            String label = switch (kind) {
                case UPDATE -> "更新日志";
                case USAGE -> "用量统计";
                case TROUBLE -> "帮助与诊断";
                default -> "打开";
            };
            controls.addView(button(label, openTool));
        }
        state = text("", 13f, theme.fgSub, false);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(state);
        rows = new LinearLayout(act);
        rows.setOrientation(VERTICAL);
        addView(rows);
        reload();
    }

    private void reload() {
        if (destroyed || !refresh.isEnabled()) return;
        refresh.setEnabled(false);
        state.setText(NativeTheme.t("加载中…"));
        state.setVisibility(View.VISIBLE);
        reader.execute(() -> {
            var data = source.get();
            if (destroyed || Thread.currentThread().isInterrupted()) return;
            ui.post(() -> {
                if (destroyed) return;
                rows.removeAllViews();
                for (Item item : data) row(rows, NativeTheme.t(item.title()), NativeTheme.t(item.subtitle()), item.value());
                state.setVisibility(View.GONE);
                refresh.setEnabled(true);
            });
        });
    }

    private void row(LinearLayout target, String title, String subtitle, String value) {
        View divider = new View(getContext());
        divider.setBackgroundColor(theme.tokens.border);
        target.addView(divider, new LayoutParams(LayoutParams.MATCH_PARENT, theme.borderPx(1f)));
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, theme.dp(10), 0, theme.dp(10));
        target.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout labels = new LinearLayout(getContext());
        labels.setOrientation(VERTICAL);
        row.addView(labels, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        labels.addView(text(title, 14f, theme.fg, true));
        if (!subtitle.isEmpty()) labels.addView(text(subtitle, 12f, theme.fgSub, false));
        if (!value.isEmpty()) {
            var detail = text(value, 13f, theme.fg, false);
            detail.setMaxWidth(theme.dp(168));
            detail.setGravity(Gravity.END);
            LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            params.setMarginStart(theme.dp(12));
            row.addView(detail, params);
        }
    }

    private TextView button(String key, Runnable open) {
        var button = text(NativeTheme.t(key), 13f, theme.accent, true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(theme.dp(44));
        button.setPaddingRelative(theme.dp(10), 0, theme.dp(10), 0);
        NativeSettingsViews.action(button, theme, 7f, theme.surfaceAlt, theme.tokens.border, theme.borderPx(1f));
        button.setFocusable(true);
        button.setOnClickListener(v -> { if (!destroyed) open.run(); });
        return button;
    }

    private TextView text(String content, float sp, int color, boolean bold) {
        var view = new TextView(getContext());
        view.setText(content);
        NativeSettingsViews.text(view, theme, sp, color, bold);
        return view;
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        gateway.close();
        reader.shutdownNow();
        ui.removeCallbacksAndMessages(null);
    }
}
