package ha.chi.mia.ui.shell;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.PolicySettingsValues;
import ha.chi.mia.ui.model.PolicySettingsValues.Storage;
import ha.chi.mia.ui.model.PolicySettingsValues.StorageMetric;
import ha.chi.mia.ui.theme.NativeTheme;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** Storage snapshot presentation: no scan, cleanup, path, or per-session actions. */
final class NativeStorageSettings extends LinearLayout {
    private final NativeTheme theme;
    private final TextView scanState;
    private final TextView autoCleanup;
    private final LinearLayout sizes;

    NativeStorageSettings(Context context, NativeTheme theme) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        line(this, NativeTheme.t("占用空间") + " · " + NativeTheme.t("只读"), true, 0);
        line(this, NativeTheme.t("这里只查看上次扫描的汇总；刷新不会启动扫描或清理。"), false, 4);
        scanState = line(this, "", false, 8);
        autoCleanup = line(this, "", false, 4);
        sizes = new LinearLayout(context);
        sizes.setOrientation(VERTICAL);
        addView(sizes, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        clear();
    }

    void bind(Storage storage) {
        setRowsVisible(true);
        sizes.removeAllViews();
        var scan = storage.scan();
        Locale locale = Locale.getDefault();
        String state = scan == null ? NativeTheme.t("还没有已完成的存储扫描。")
            : NativeTheme.f("上次扫描：{0}", DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
                .format(new Date(scan.at())));
        if (storage.scanning()) state += "\n" + NativeTheme.t("网关正在扫描，完成后可刷新查看结果。");
        scanState.setText(state);
        String auto = switch (storage.autoCleanup()) {
            case OFF -> NativePolicySettings.enabledLabel(false);
            case DAILY -> NativeTheme.t("每天");
            case WEEKLY -> NativeTheme.t("每周");
            case MONTHLY -> NativeTheme.t("每月");
            case ON -> NativePolicySettings.enabledLabel(true);
            case UNKNOWN -> NativeTheme.t("状态未知");
        };
        autoCleanup.setText(NativeTheme.f("自动清理（只读）：{0}", auto));
        if (scan == null) return;
        for (StorageMetric metric : StorageMetric.values()) {
            Long bytes = scan.sizes().get(metric);
            boolean summary = metric == StorageMetric.APP || metric == StorageMetric.FREE || metric == StorageMetric.TOTAL;
            if (bytes == null && !summary) continue;
            String value = bytes == null ? NativeTheme.t("未知") : PolicySettingsValues.formatBytes(bytes, locale);
            line(sizes, NativeTheme.f("{0}：{1}", label(metric), value), metric == StorageMetric.APP, 6);
        }
    }

    void clear() {
        setRowsVisible(false);
        sizes.removeAllViews();
    }

    private void setRowsVisible(boolean visible) {
        int visibility = visible ? VISIBLE : GONE;
        scanState.setVisibility(visibility);
        autoCleanup.setVisibility(visibility);
        sizes.setVisibility(visibility);
    }

    private static String label(StorageMetric metric) {
        return switch (metric) {
            case APP -> NativeTheme.t("应用数据占用");
            case FREE -> NativeTheme.t("磁盘可用空间");
            case TOTAL -> NativeTheme.t("磁盘总容量");
            case CACHE_ELIGIBLE -> NativeTheme.t("可清理的缓存");
            case TEMPORARY -> NativeTheme.t("临时文件");
            case CLI_JUNK -> NativeTheme.t("Antigravity CLI 日志与杂项");
            case SESSIONS -> NativeTheme.t("会话数据");
            case TOOLKIT -> NativeTheme.t("工具包");
            case COMPONENTS -> NativeTheme.t("组件");
            case WORKSPACE -> NativeTheme.t("工作区");
            case SHARED -> NativeTheme.t("共享目录");
        };
    }

    private TextView line(LinearLayout parent, String value, boolean heading, int top) {
        TextView text = new TextView(getContext());
        text.setText(value);
        NativeSettingsViews.text(text, theme, heading ? 15f : 14f, heading ? theme.fg : theme.fgSub, heading);
        var row = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        row.topMargin = theme.dp(top);
        parent.addView(text, row);
        return text;
    }
}
