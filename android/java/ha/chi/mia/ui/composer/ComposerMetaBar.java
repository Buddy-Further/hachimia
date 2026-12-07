package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;

/** 输入区底部元信息条（模型与思考强度按钮、额度速览胶囊、权限模式切换标签）。 */
final class ComposerMetaBar extends LinearLayout {
    private NativeTheme theme;
    private final TextView modelChip;
    private final TextView quotaChip;
    private final TextView permChip;

    private ComposerModels.SessionModelInfo modelInfo = ComposerModels.SessionModelInfo.EMPTY;
    private ComposerModels.QuotaBrief quotaBrief = ComposerModels.QuotaBrief.EMPTY;
    private String permMode = "default";

    ComposerMetaBar(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        super(ctx);
        this.theme = theme;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(theme.dp(2), theme.dp(7), theme.dp(2), 0);

        modelChip = makeChip(ctx, "默认模型");
        modelChip.setOnClickListener(v -> ComposerPopups.showModelPicker(ctx, this.theme, modelInfo, quotaBrief, callbacks));
        addView(modelChip);

        quotaChip = makeChip(ctx, "");
        quotaChip.setVisibility(GONE);
        quotaChip.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onOpenQuotaHint();
        });
        LayoutParams qlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.leftMargin = theme.dp(6);
        addView(quotaChip, qlp);

        addView(new View(ctx), new LayoutParams(0, 1, 1f));

        permChip = makeChip(ctx, LiveStatusModels.permissionModeLabel(permMode));
        permChip.setOnClickListener(v -> ComposerPopups.showPermModeDialog(ctx, this.theme, permMode, callbacks));
        addView(permChip);

        applyTheme(theme);
    }

    void updateModelAndQuota(ComposerModels.SessionModelInfo info, ComposerModels.QuotaBrief quota) {
        if (info != null) {
            this.modelInfo = info;
            String name = info.effectiveModelName();
            if (name.length() > 26) name = name.substring(0, 26) + "…";
            String eff = info.effortRun().isEmpty() ? "" : (" · " + info.effortRun());
            modelChip.setText(name + eff);
        }
        if (quota != null) {
            this.quotaBrief = quota;
            if (quota.hasData()) {
                quotaChip.setText(quota.shortLabel());
                quotaChip.setVisibility(VISIBLE);
                quotaChip.setTextColor(quota.warn() ? theme.warnColor : theme.fgSub);
            } else {
                quotaChip.setVisibility(GONE);
            }
        }
    }

    void updatePermMode(String mode) {
        if (mode == null || mode.isEmpty()) return;
        this.permMode = mode;
        boolean danger = "bypassPermissions".equals(mode);
        permChip.setText((danger ? "⚠ " : "") + LiveStatusModels.permissionModeLabel(mode));
        styleChip(permChip, danger ? theme.errColor : theme.fgSub,
            theme.surfaceAlt, danger ? theme.errColor : theme.border);
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        styleChip(modelChip, theme.fg, theme.surfaceAlt, theme.border);
        styleChip(quotaChip, quotaBrief.warn() ? theme.warnColor : theme.fgSub, theme.surfaceAlt, theme.border);
        updatePermMode(permMode);
    }

    private TextView makeChip(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(theme.bodyTypeface);
        tv.setPadding(theme.dp(9), theme.dp(5), theme.dp(9), theme.dp(5));
        return tv;
    }

    private void styleChip(TextView tv, int fg, int fill, int stroke) {
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyTypeface);
        GradientDrawable d = tv.getBackground() instanceof GradientDrawable cur ? cur : new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(9));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        tv.setBackground(d);
    }
}
