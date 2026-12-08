package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 折叠工具组步骤行视图池与绑定辅助类（支持不限步数动态池、同类批量折叠、思考行去卡化与路径跳查）。
 */
public final class ToolStepViewHelper {
    public interface StepExpandState {
        boolean isExpanded(String entryId);
        void setExpanded(String entryId, boolean expanded);
    }

    public static final class RowViews {
        public final LinearLayout box;
        public final LinearLayout headRow;
        public final TextView chev;
        public final ImageView icon;
        public final TextView head;
        public final TextView jumpBtn;
        public final TextView status;
        public final View bodyTopDivider;
        public final LinearLayout bodyBox;
        public final LinearLayout richBox;
        public final View richDivider;
        public final TextView inpLabel;
        public final TextView inp;
        public final View outTopDivider;
        public final TextView outLabel;
        public final TextView out;
        public final LinearLayout subBox;
        public final GradientDrawable bg = new GradientDrawable();
        public final GradientDrawable bodyBg = new GradientDrawable();
        public final ToolGroupHeadHelper.LeftLineDrawable thinkLineBg = new ToolGroupHeadHelper.LeftLineDrawable();
        public NativeTheme theme;
        public String kind;
        public String lastIconName = "";
        public String lastHead = "";
        public String lastStatus = "";
        public String lastOut = "";
        public String lastInp = "";
        public String lastRichKey = "";
        public boolean lastError;
        public boolean richVisible;
        public boolean outVisible;
        public boolean inpVisible;
        public boolean stepExpanded;

        public RowViews(Context ctx, NativeTheme theme) {
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setMinimumHeight(0);
            box.setBackground(bg);

            headRow = new LinearLayout(ctx);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            headRow.setMinimumHeight(0);
            headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            box.addView(headRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            chev = new TextView(ctx);
            chev.setText(SkinRules.toggleTriGlyph(false));
            chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(8.5f));
            chev.setTypeface(theme.uiTypeface);
            chev.setIncludeFontPadding(false);
            chev.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMarginEnd(theme.dp(8));
            headRow.addView(chev, clp);

            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(14), theme.dp(14));
            ilp.setMarginEnd(theme.dp(8));
            headRow.addView(icon, ilp);

            head = new TextView(ctx);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            head.setTypeface(theme.uiTypeface);
            head.setIncludeFontPadding(false);
            head.setMaxLines(1);
            head.setEllipsize(TextUtils.TruncateAt.END);
            headRow.addView(head, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            jumpBtn = new TextView(ctx);
            jumpBtn.setText("↗");
            jumpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            jumpBtn.setTypeface(theme.uiTypeface);
            jumpBtn.setIncludeFontPadding(false);
            jumpBtn.setPadding(theme.dp(6), theme.dp(2), theme.dp(4), theme.dp(2));
            jumpBtn.setVisibility(View.GONE);
            headRow.addView(jumpBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            status = new TextView(ctx);
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            status.setTypeface(theme.uiTypeface);
            status.setIncludeFontPadding(false);
            status.setVisibility(View.GONE);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.setMarginStart(theme.dp(6));
            headRow.addView(status, slp);

            bodyTopDivider = new View(ctx);
            bodyTopDivider.setVisibility(View.GONE);
            box.addView(bodyTopDivider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, theme.borderPx(1f)));

            bodyBox = new LinearLayout(ctx);
            bodyBox.setOrientation(LinearLayout.VERTICAL);
            bodyBox.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
            bodyBox.setVisibility(View.GONE);
            box.addView(bodyBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            richBox = new LinearLayout(ctx);
            richBox.setOrientation(LinearLayout.VERTICAL);
            richBox.setVisibility(View.GONE);
            bodyBox.addView(richBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            richDivider = new View(ctx);
            richDivider.setVisibility(View.GONE);
            LinearLayout.LayoutParams rtdLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, theme.borderPx(1f));
            rtdLp.topMargin = theme.dp(10);
            rtdLp.bottomMargin = theme.dp(9);
            bodyBox.addView(richDivider, rtdLp);

            inpLabel = new TextView(ctx);
            inpLabel.setText(NativeTheme.t("参数"));
            inpLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10.5f));
            inpLabel.setTypeface(theme.uiTypeface);
            inpLabel.setIncludeFontPadding(false);
            inpLabel.setPadding(0, 0, 0, theme.dp(4));
            inpLabel.setVisibility(View.GONE);
            bodyBox.addView(inpLabel);

            inp = new TextView(ctx);
            inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            inp.setTypeface(theme.monoTypeface);
            inp.setIncludeFontPadding(false);
            inp.setLineSpacing(0f, 1.35f);
            inp.setPadding(0, 0, 0, 0);
            inp.setVisibility(View.GONE);
            bodyBox.addView(inp);

            outTopDivider = new View(ctx);
            outTopDivider.setVisibility(View.GONE);
            LinearLayout.LayoutParams otdLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, theme.borderPx(1f));
            otdLp.topMargin = theme.dp(10);
            otdLp.bottomMargin = theme.dp(9);
            bodyBox.addView(outTopDivider, otdLp);

            outLabel = new TextView(ctx);
            outLabel.setText(NativeTheme.t("结果"));
            outLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10.5f));
            outLabel.setTypeface(theme.uiTypeface);
            outLabel.setIncludeFontPadding(false);
            outLabel.setPadding(0, 0, 0, theme.dp(4));
            outLabel.setVisibility(View.GONE);
            bodyBox.addView(outLabel);

            out = new TextView(ctx);
            out.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            out.setIncludeFontPadding(false);
            out.setLineSpacing(0f, 1.35f);
            out.setPadding(0, 0, 0, 0);
            out.setVisibility(View.GONE);
            bodyBox.addView(out);

            subBox = new LinearLayout(ctx);
            subBox.setOrientation(LinearLayout.VERTICAL);
            subBox.setPadding(0, 0, 0, 0);
            subBox.setVisibility(View.GONE);
            box.addView(subBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    public static final class StepPoolState {
        public final List<RowViews> rows = new ArrayList<>();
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
        bindStepRows(ctx, detailBox, pool, "", items, theme, null, onStepClick, onMoreClick, "", null);
    }

    public static void bindStepRows(
        Context ctx,
        LinearLayout detailBox,
        StepPoolState pool,
        String groupBlockId,
        List<ToolEntry> items,
        NativeTheme theme,
        StepExpandState expandState,
        Consumer<ToolEntry> onStepLongClick,
        Runnable onMoreClick
    ) {
        bindStepRows(ctx, detailBox, pool, groupBlockId, items, theme, expandState, onStepLongClick, onMoreClick, "", null);
    }

    public static void bindStepRows(
        Context ctx,
        LinearLayout detailBox,
        StepPoolState pool,
        String groupBlockId,
        List<ToolEntry> items,
        NativeTheme theme,
        StepExpandState expandState,
        Consumer<ToolEntry> onStepLongClick,
        Runnable onMoreClick,
        String cwd,
        Consumer<String> onLinkClick
    ) {
        List<ToolStepBatchHelper.FoldedStep> folded = ToolStepBatchHelper.foldRuns(items, groupBlockId);
        int total = folded.size();
        for (int i = 0; i < total; i++) {
            RowViews rv;
            if (i < pool.rows.size()) {
                rv = pool.rows.get(i);
            } else {
                rv = new RowViews(ctx, theme);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                detailBox.addView(rv.box, ilp);
                pool.rows.add(rv);
            }
            if (rv.box.getLayoutParams() instanceof LinearLayout.LayoutParams ilp) {
                int tm = i == 0 ? 0 : theme.dp(6);
                if (ilp.topMargin != tm) {
                    ilp.topMargin = tm;
                    rv.box.setLayoutParams(ilp);
                }
            }
            rv.box.setVisibility(View.VISIBLE);
            ToolStepBatchHelper.FoldedStep fs = folded.get(i);
            if (fs.isBatch()) {
                boolean expanded = expandState != null && expandState.isExpanded(fs.key());
                ToolStepBatchHelper.bindBatchRow(
                    ctx, rv, fs, theme, cwd, expanded, expandState, onStepLongClick, onLinkClick
                );
            } else {
                ToolEntry step = fs.entries().get(0);
                String entryKey = fs.key();
                boolean expanded = expandState != null && expandState.isExpanded(entryKey);
                bindRow(rv, step, theme, expanded, cwd, onLinkClick);
                rv.headRow.setOnClickListener(v -> {
                    boolean next = !rv.stepExpanded;
                    rv.stepExpanded = next;
                    if (expandState != null) expandState.setExpanded(entryKey, next);
                    rv.chev.setRotation(0f);
                    rv.chev.setText(step.isThinking() ? (next ? "\u25BE" : "\u25B8") : SkinRules.toggleTriGlyph(next));
                    boolean hasBody = rv.richVisible || rv.outVisible || rv.inpVisible;
                    rv.bodyBox.setVisibility(next && hasBody ? View.VISIBLE : View.GONE);
                    rv.bodyTopDivider.setVisibility(next && hasBody && !step.isThinking() ? View.VISIBLE : View.GONE);
                });
                View.OnLongClickListener lc = v -> {
                    if (onStepLongClick != null) onStepLongClick.accept(step);
                    return true;
                };
                rv.headRow.setOnLongClickListener(lc);
                rv.box.setOnLongClickListener(lc);
            }
        }
        for (int i = total; i < pool.rows.size(); i++) {
            pool.rows.get(i).box.setVisibility(View.GONE);
        }
    }

    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme) {
        bindRow(rv, entry, theme, false, "", null);
    }

    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme, boolean expanded) {
        bindRow(rv, entry, theme, expanded, "", null);
    }

    public static void bindRow(
        RowViews rv,
        ToolEntry entry,
        NativeTheme theme,
        boolean expanded,
        String cwd,
        Consumer<String> onLinkClick
    ) {
        boolean themeChanged = rv.theme != theme;
        boolean isThink = entry.isThinking();
        boolean isErr = !isThink && entry.isError();
        SkinRules rules = theme.tokens.rules;

        if (themeChanged) {
            rv.chev.setTypeface(theme.uiTypeface);
            rv.head.setTypeface(theme.uiTypeface);
            rv.head.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            rv.jumpBtn.setTypeface(theme.uiTypeface);
            rv.jumpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            rv.status.setTypeface(theme.uiTypeface);
            rv.status.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            rv.inpLabel.setTextColor(theme.fgMuted);
            rv.inpLabel.setTypeface(theme.uiTypeface);
            rv.inpLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            rv.inp.setTextColor(theme.fgSub);
            rv.inp.setTypeface(theme.monoTypeface);
            rv.inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            rv.outLabel.setTextColor(theme.fgMuted);
            rv.outLabel.setTypeface(theme.uiTypeface);
            rv.outLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            rv.out.setTextColor(theme.fgSub);
            rv.out.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            rv.thinkLineBg.configure(theme.tokens.border, theme.borderPx(2f));
            rv.bodyTopDivider.setBackgroundColor(theme.tokens.bg3);
            rv.richDivider.setBackgroundColor(ThemeTokens.withAlpha(theme.fg, 20));
            rv.outTopDivider.setBackgroundColor(ThemeTokens.withAlpha(theme.fg, 20));
            float br = theme.dpF(Math.max(0f, rules.toolCardCornerDp() - 1f));
            rv.bodyBg.setColor(theme.codeBg);
            rv.bodyBg.setCornerRadii(new float[] { 0f, 0f, 0f, 0f, br, br, br, br });
        }

        if (rv.subBox != null && rv.subBox.getVisibility() != View.GONE) {
            rv.subBox.setVisibility(View.GONE);
        }
        if (rv.headRow.getBackground() != null) {
            rv.headRow.setBackground(null);
        }

        if (isThink) {
            rv.chev.setTextColor(rules.standaloneThinkTitleInk(theme.tokens, theme.dark));
            rv.chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            setMarginEndIfChanged(rv.chev, theme.dp(6));
            rv.box.setMinimumHeight(0);
            rv.headRow.setMinimumHeight(0);
            rv.headRow.setPadding(theme.dp(11), theme.dp(6), theme.dp(11), theme.dp(6));
            rv.box.setBackground(rv.thinkLineBg);
            rv.bodyBox.setBackground(null);
            rv.bodyBox.setPadding(theme.dp(11), theme.dp(2), theme.dp(11), theme.dp(8));
            if (rv.icon.getVisibility() != View.GONE) rv.icon.setVisibility(View.GONE);
            if (rv.jumpBtn.getVisibility() != View.GONE) rv.jumpBtn.setVisibility(View.GONE);
            rv.jumpBtn.setOnClickListener(null);
            rv.head.setEllipsize(TextUtils.TruncateAt.END);
            CharSequence headSpan = ToolStepContentFormatter.formatStepHead(entry, theme, cwd);
            rv.lastHead = headSpan.toString();
            rv.head.setText(headSpan);
            if (rv.status.getVisibility() != View.GONE) {
                ToolGroupHeadHelper.applySpinningIcon(rv.status, false, theme.fgMuted, theme);
                rv.status.setVisibility(View.GONE);
            }
            rv.lastStatus = "";
            rv.lastError = false;
        } else {
            rv.chev.setTextColor(theme.tokens.fg3Decor);
            rv.chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(8.5f));
            setMarginEndIfChanged(rv.chev, theme.dp(8));
            rv.box.setMinimumHeight(0);
            rv.headRow.setMinimumHeight(theme.dp(35));
            rv.headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            rv.bodyBox.setBackground(rv.bodyBg);
            rv.bodyBox.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
            boolean errorChanged = rv.lastError != isErr;
            if (themeChanged || errorChanged || rv.box.getBackground() != rv.bg) {
                rv.bg.setColor(theme.tokens.bg2);
                rv.bg.setCornerRadius(theme.dpF(rules.toolCardCornerDp()));
                int strokeW = theme.borderPx(1f);
                int strokeCol = isErr
                    ? rules.errLineColor(theme.tokens, theme.dark)
                    : rules.toolCardBorderColor(theme.tokens, theme.dark);
                rv.bg.setStroke(strokeW, strokeCol);
                rv.box.setBackground(rv.bg);
                rv.lastError = isErr;
            }
            if (rv.icon.getVisibility() != View.VISIBLE) rv.icon.setVisibility(View.VISIBLE);
            String iconName = toolIconName(entry.name(), entry.inputPreview());
            int iconTint = theme.tokens.fg3Decor;
            if (themeChanged || !iconName.equals(rv.lastIconName) || errorChanged) {
                rv.lastIconName = iconName;
                ThemeIcons.applyTo(rv.icon, iconName, iconTint);
            }
            rv.head.setEllipsize(ToolStepContentFormatter.isPathLikeArg(entry)
                ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
            CharSequence headSpan = ToolStepContentFormatter.formatStepHead(entry, theme, cwd);
            rv.lastHead = headSpan.toString();
            rv.head.setText(headSpan);

            String jumpPath = ToolStepContentFormatter.resolveJumpPath(entry, cwd);
            if (!jumpPath.isEmpty() && onLinkClick != null) {
                rv.jumpBtn.setVisibility(View.VISIBLE);
                rv.jumpBtn.setTextColor(theme.tokens.toolColor);
                rv.jumpBtn.setOnClickListener(v -> onLinkClick.accept(jumpPath));
            } else {
                rv.jumpBtn.setVisibility(View.GONE);
                rv.jumpBtn.setOnClickListener(null);
            }

            String stRaw = ToolStepContentFormatter.statusLabel(entry.status());
            boolean stSpin = "running".equals(entry.status()) || "background".equals(entry.status());
            String stStr = stSpin && stRaw.startsWith("○ ") ? stRaw.substring(2) : stRaw;
            String exitNote = entry.isDone()
                ? ToolStepRichBodyHelper.shellExitNote(entry.name(), entry.inputPreview(), entry.outputPreview()) : "";
            String stKey = exitNote.isEmpty() ? stStr : (exitNote + "|" + stStr);
            int stColor = ToolStepContentFormatter.statusColor(entry.status(), theme);
            if (!stKey.equals(rv.lastStatus) || themeChanged || rv.status.getVisibility() == View.GONE || stSpin) {
                rv.lastStatus = stKey;
                if (stStr.isEmpty() && exitNote.isEmpty()) {
                    ToolGroupHeadHelper.applySpinningIcon(rv.status, false, stColor, theme);
                    rv.status.setVisibility(View.GONE);
                } else {
                    rv.status.setVisibility(View.VISIBLE);
                    ToolGroupHeadHelper.applySpinningIcon(rv.status, stSpin, stColor, theme);
                    if (!exitNote.isEmpty() && !stStr.isEmpty()) {
                        SpannableStringBuilder sb = new SpannableStringBuilder();
                        String bad = "• " + exitNote;
                        sb.append(bad);
                        sb.setSpan(new ForegroundColorSpan(theme.errColor), 0, bad.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        int okStart = sb.length() + 2;
                        sb.append("  ").append(stStr);
                        sb.setSpan(new ForegroundColorSpan(stColor), okStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        rv.status.setText(sb);
                    } else {
                        rv.status.setText(stStr);
                        rv.status.setTextColor(stColor);
                    }
                }
            }
        }

        ToolStepContentFormatter.bindExpandedBody(rv, entry, theme, isThink, themeChanged);

        rv.stepExpanded = expanded;
        rv.chev.animate().cancel();
        rv.chev.setRotation(0f);
        rv.chev.setText(isThink ? (expanded ? "\u25BE" : "\u25B8") : SkinRules.toggleTriGlyph(expanded));
        boolean showBody = expanded && (rv.richVisible || rv.outVisible || rv.inpVisible);
        rv.bodyBox.setVisibility(showBody ? View.VISIBLE : View.GONE);
        rv.bodyTopDivider.setVisibility(showBody && !isThink ? View.VISIBLE : View.GONE);
        rv.theme = theme;
    }

    static void setMarginEndIfChanged(View v, int me) {
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams lp && lp.getMarginEnd() != me) {
            lp.setMarginEnd(me);
            v.setLayoutParams(lp);
        }
    }

    /** 工具动作动词本地化映射（对齐 Web TOOL_VERB，经 NativeTheme.t 本地化）。 */
    public static String toolVerb(String name) {
        return ToolStepContentFormatter.toolVerb(name);
    }

    /** 工具矢量图标名映射（覆盖全部 11 个 ic_tool_* 资源）。 */
    public static String toolIconName(String name) {
        return ToolStepContentFormatter.toolIconName(name, "");
    }

    public static String toolIconName(String name, String inputPreview) {
        return ToolStepContentFormatter.toolIconName(name, inputPreview);
    }

    /** 构造带矢量图标的紧凑动作胶囊（供 PermCardBinder 消除 Unicode 符号与控制行数）。 */
    public static LinearLayout makeIconTextPill(
        Context ctx,
        NativeTheme theme,
        String trailingIcon,
        String label,
        int fg,
        int fill,
        boolean enabled,
        Runnable onClick
    ) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setStateListAnimator(null);
        pill.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        boolean goucheng = theme.tokens.rules.isHardEdge();
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(theme.tokens.cornerChipDp)));
        d.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);
        pill.setBackground(d);
        pill.setAlpha(enabled ? 1f : 0.5f);
        pill.setEnabled(enabled);
        pill.setClickable(enabled);
        pill.setOnClickListener(v -> { if (onClick != null) onClick.run(); });

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        tv.setTextColor(fg);
        tv.setTypeface(theme.uiBoldTypeface);
        tv.setIncludeFontPadding(false);
        pill.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (trailingIcon != null && !trailingIcon.isEmpty()) {
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            ThemeIcons.applyTo(iv, trailingIcon, fg);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(13), theme.dp(13));
            ilp.leftMargin = theme.dp(4);
            pill.addView(iv, ilp);
        }
        return pill;
    }
}
