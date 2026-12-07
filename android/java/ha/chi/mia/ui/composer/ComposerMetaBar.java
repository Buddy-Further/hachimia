package ha.chi.mia.ui.composer;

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

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

/** 输入区底部无框元信息条（#hint-row 风格：工作区胶囊 · 模型与思考强度 · 额度 · 权限模式）。 */
final class ComposerMetaBar extends ViewGroup {
    private static final int MAX_ITEMS = 7;

    private NativeTheme theme;
    private final LinearLayout projectPill;
    private final ImageView projectIcon;
    private final TextView projectLabel;
    private final TextView sep1;
    private final TextView modelLabel;
    private final TextView sep2;
    private final TextView quotaLabel;
    private final TextView sep3;
    private final LinearLayout permBtn;
    private final ImageView permWarnIcon;
    private final TextView permLabel;

    private final GradientDrawable projectBg = new GradientDrawable();
    private final int[] rowStart = new int[MAX_ITEMS];
    private final int[] rowEnd = new int[MAX_ITEMS];
    private final int[] rowWidth = new int[MAX_ITEMS];
    private final int[] rowHeight = new int[MAX_ITEMS];

    private ComposerModels.SessionModelInfo modelInfo = ComposerModels.SessionModelInfo.EMPTY;
    private ComposerModels.QuotaBrief quotaBrief = ComposerModels.QuotaBrief.EMPTY;
    private String permMode = "default";
    private String projectName = "";

    private NativeTheme lastTheme;
    private String lastAppliedPerm = "";
    private boolean lastQuotaWarn;
    private boolean lastQuotaHasData;
    private boolean permStyleInit;

    ComposerMetaBar(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        super(ctx);
        this.theme = theme;
        setPadding(theme.dp(4), theme.dp(6), theme.dp(4), 0);

        projectPill = new LinearLayout(ctx);
        projectPill.setOrientation(LinearLayout.HORIZONTAL);
        projectPill.setGravity(Gravity.CENTER_VERTICAL);
        projectPill.setPadding(theme.dp(8), theme.dp(3), theme.dp(8), theme.dp(3));
        projectPill.setBackground(projectBg);
        projectPill.setVisibility(GONE);

        projectIcon = new ImageView(ctx);
        projectIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams pilp = new LinearLayout.LayoutParams(theme.dp(13), theme.dp(13));
        pilp.rightMargin = theme.dp(4);
        projectPill.addView(projectIcon, pilp);

        projectLabel = makeText(ctx, "", 11.5f);
        projectLabel.setMaxWidth(theme.dp(140));
        projectLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        projectPill.addView(projectLabel);
        addView(projectPill);

        sep1 = makeSep(ctx);
        sep1.setVisibility(GONE);
        addView(sep1);

        modelLabel = makeClickableText(ctx, NativeTheme.t("默认模型"), 12f);
        modelLabel.setEllipsize(TextUtils.TruncateAt.END);
        modelLabel.setMaxWidth(theme.dp(220));
        modelLabel.setOnClickListener(v -> ComposerPopups.showModelPicker(ctx, this.theme, modelInfo, quotaBrief, callbacks));
        addView(modelLabel);

        sep2 = makeSep(ctx);
        sep2.setVisibility(GONE);
        addView(sep2);

        quotaLabel = makeClickableText(ctx, "", 12f);
        quotaLabel.setVisibility(GONE);
        quotaLabel.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onOpenQuotaHint();
        });
        addView(quotaLabel);

        sep3 = makeSep(ctx);
        addView(sep3);

        permBtn = new LinearLayout(ctx);
        permBtn.setOrientation(LinearLayout.HORIZONTAL);
        permBtn.setGravity(Gravity.CENTER_VERTICAL);
        permBtn.setPadding(theme.dp(4), theme.dp(3), theme.dp(4), theme.dp(3));
        permBtn.setClickable(true);
        permBtn.setFocusable(true);
        permBtn.setStateListAnimator(null);
        permBtn.setOnClickListener(v -> ComposerPopups.showPermModeDialog(ctx, this.theme, permMode, callbacks));

        permWarnIcon = new ImageView(ctx);
        permWarnIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        permWarnIcon.setVisibility(GONE);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(theme.dp(13), theme.dp(13));
        wlp.rightMargin = theme.dp(3);
        permBtn.addView(permWarnIcon, wlp);

        permLabel = makeText(ctx, LiveStatusModels.permissionModeLabel(permMode), 12f);
        permBtn.addView(permLabel);
        addView(permBtn);

        applyTheme(theme);
    }

    public void updateWorkspaceDir(String dir) {
        String next = extractProjectName(dir);
        if (next.equals(projectName)) return;
        projectName = next;
        if (projectName.isEmpty()) {
            projectPill.setVisibility(GONE);
            sep1.setVisibility(GONE);
        } else {
            projectLabel.setText(projectName);
            projectPill.setVisibility(VISIBLE);
            sep1.setVisibility(VISIBLE);
        }
    }

    void updateModelAndQuota(ComposerModels.SessionModelInfo info, ComposerModels.QuotaBrief quota) {
        if (info != null) {
            this.modelInfo = info;
            String name = info.effectiveModelName();
            if (name.length() > 26) name = name.substring(0, 26) + "…";
            String eff = info.effortRun().isEmpty() ? "" : (" · " + info.effortRun());
            modelLabel.setText(name + eff);
        }
        if (quota != null) {
            this.quotaBrief = quota;
            boolean hasData = quota.hasData();
            boolean warn = quota.warn();
            if (hasData) {
                quotaLabel.setText(quota.shortLabel());
                if (quotaLabel.getVisibility() != VISIBLE) quotaLabel.setVisibility(VISIBLE);
                if (sep2.getVisibility() != VISIBLE) sep2.setVisibility(VISIBLE);
                if (!lastQuotaHasData || lastQuotaWarn != warn) {
                    quotaLabel.setTextColor(warn ? theme.tokens.warnColor : theme.tokens.fgMuted);
                }
            } else {
                if (quotaLabel.getVisibility() != GONE) quotaLabel.setVisibility(GONE);
                if (sep2.getVisibility() != GONE) sep2.setVisibility(GONE);
            }
            lastQuotaHasData = hasData;
            lastQuotaWarn = warn;
        }
    }

    void updatePermMode(String mode) {
        if (mode == null || mode.isEmpty()) return;
        boolean textChanged = !mode.equals(this.permMode) || !permStyleInit;
        this.permMode = mode;
        if (textChanged) {
            permLabel.setText(LiveStatusModels.permissionModeLabel(mode));
        }
        syncPermStyle();
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == lastTheme) return;
        this.theme = nextTheme;
        this.lastTheme = nextTheme;

        boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        projectBg.setColor(theme.tokens.bg3);
        projectBg.setCornerRadius(gc ? 0f : theme.dpF(theme.tokens.cornerChipDp));
        projectBg.setStroke(gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : 0, theme.fg);
        ThemeIcons.applyTo(projectIcon, "ic_folder", theme.fgSub);
        projectLabel.setTextColor(theme.fgSub);
        projectLabel.setTypeface(theme.bodyTypeface);

        int muted = theme.tokens.fgMuted;
        sep1.setTextColor(muted);
        sep1.setTypeface(theme.bodyTypeface);
        sep2.setTextColor(muted);
        sep2.setTypeface(theme.bodyTypeface);
        sep3.setTextColor(muted);
        sep3.setTypeface(theme.bodyTypeface);

        modelLabel.setTextColor(theme.accent);
        modelLabel.setTypeface(theme.bodyTypeface);

        quotaLabel.setTextColor(quotaBrief.warn() ? theme.tokens.warnColor : muted);
        quotaLabel.setTypeface(theme.bodyTypeface);

        permStyleInit = false;
        syncPermStyle();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int padL = getPaddingLeft();
        int padR = getPaddingRight();
        int padT = getPaddingTop();
        int padB = getPaddingBottom();
        int availW = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(1, widthSize - padL - padR);

        int childWSpec = widthMode == MeasureSpec.UNSPECIFIED
            ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            : MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST);
        int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);

        int count = Math.min(getChildCount(), MAX_ITEMS);
        int rowCount = 0;
        int curW = 0, curH = 0, curStart = 0;
        int maxRowW = 0, totalH = 0;
        int rowGap = theme.dp(2);

        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            child.measure(childWSpec, childHSpec);
            int cw = child.getMeasuredWidth();
            int ch = child.getMeasuredHeight();
            if (curW > 0 && curW + cw > availW) {
                rowStart[rowCount] = curStart;
                rowEnd[rowCount] = i;
                rowWidth[rowCount] = curW;
                rowHeight[rowCount] = curH;
                rowCount++;
                maxRowW = Math.max(maxRowW, curW);
                totalH += curH + rowGap;
                curStart = i;
                curW = cw;
                curH = ch;
            } else {
                curW += cw;
                curH = Math.max(curH, ch);
            }
        }
        if (curW > 0 || curH > 0) {
            rowStart[rowCount] = curStart;
            rowEnd[rowCount] = count;
            rowWidth[rowCount] = curW;
            rowHeight[rowCount] = curH;
            rowCount++;
            maxRowW = Math.max(maxRowW, curW);
            totalH += curH;
        }
        setMeasuredDimension(
            resolveSize(maxRowW + padL + padR, widthMeasureSpec),
            resolveSize(totalH + padT + padB, heightMeasureSpec)
        );
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int padL = getPaddingLeft();
        int availW = Math.max(0, (r - l) - padL - getPaddingRight());
        int count = Math.min(getChildCount(), MAX_ITEMS);
        int rowGap = theme.dp(2);
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;

        int rowCount = 0;
        int curW = 0, curH = 0, curStart = 0;
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int cw = child.getMeasuredWidth();
            int ch = child.getMeasuredHeight();
            if (curW > 0 && curW + cw > availW) {
                rowStart[rowCount] = curStart;
                rowEnd[rowCount] = i;
                rowWidth[rowCount] = curW;
                rowHeight[rowCount] = curH;
                rowCount++;
                curStart = i;
                curW = cw;
                curH = ch;
            } else {
                curW += cw;
                curH = Math.max(curH, ch);
            }
        }
        if (curW > 0 || curH > 0) {
            rowStart[rowCount] = curStart;
            rowEnd[rowCount] = count;
            rowWidth[rowCount] = curW;
            rowHeight[rowCount] = curH;
            rowCount++;
        }

        int y = getPaddingTop();
        for (int ri = 0; ri < rowCount; ri++) {
            int rw = rowWidth[ri];
            int rh = rowHeight[ri];
            int x = padL + Math.max(0, (availW - rw) / 2);
            if (rtl) x += rw;
            for (int i = rowStart[ri]; i < rowEnd[ri]; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                int cy = y + (rh - ch) / 2;
                if (rtl) {
                    x -= cw;
                    child.layout(x, cy, x + cw, cy + ch);
                } else {
                    child.layout(x, cy, x + cw, cy + ch);
                    x += cw;
                }
            }
            y += rh + rowGap;
        }
    }

    private void syncPermStyle() {
        if (permStyleInit && permMode.equals(lastAppliedPerm)) return;
        permStyleInit = true;
        lastAppliedPerm = permMode;
        boolean danger = "bypassPermissions".equals(permMode);
        if (danger) {
            permWarnIcon.setVisibility(VISIBLE);
            ThemeIcons.applyTo(permWarnIcon, "ic_warn", theme.tokens.errColor);
            permLabel.setTextColor(theme.tokens.errColor);
            permLabel.setTypeface(theme.bodyBoldTypeface);
        } else {
            permWarnIcon.setVisibility(GONE);
            permLabel.setTextColor(theme.tokens.fgMuted);
            permLabel.setTypeface(theme.bodyTypeface);
        }
    }

    private TextView makeSep(Context ctx) {
        TextView tv = makeText(ctx, " · ", 12f);
        tv.setTextColor(theme.tokens.fgMuted);
        return tv;
    }

    private TextView makeClickableText(Context ctx, String text, float sp) {
        TextView tv = makeText(ctx, text, sp);
        tv.setPadding(theme.dp(4), theme.dp(3), theme.dp(4), theme.dp(3));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setStateListAnimator(null);
        return tv;
    }

    private TextView makeText(Context ctx, String text, float sp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(theme.bodyTypeface);
        tv.setSingleLine(true);
        return tv;
    }

    private static String extractProjectName(String dir) {
        if (dir == null) return "";
        String s = dir.trim();
        while (s.length() > 1 && (s.endsWith("/") || s.endsWith("\\"))) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty()) return "";
        int idx = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        return idx >= 0 && idx + 1 < s.length() ? s.substring(idx + 1) : s;
    }
}
