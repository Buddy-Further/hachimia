package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Layout;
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
import ha.chi.mia.ui.theme.ToggleTriangleDrawable;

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
        public final View chev;
        public final ToggleTriangleDrawable chevBg = new ToggleTriangleDrawable();
        public final ImageView icon;
        public final TextView head;
        public TextView jumpBtn;
        public TextView status;
        public View bodyTopDivider;
        public LinearLayout bodyBox;
        public LinearLayout richBox;
        public View richDivider;
        public TextView inpLabel;
        public TextView inp;
        public View outTopDivider;
        public TextView outLabel;
        public TextView out;
        public LinearLayout subBox;
        public final GradientDrawable bg = new GradientDrawable();
        public final GradientDrawable bodyBg = new GradientDrawable();
        public NativeTheme theme;
        public NativeTheme bodyTheme;
        public String kind;
        public String lastIconName = "";
        public String lastHead = "";
        public String lastStatus = "";
        public String lastOut = "";
        public String lastInp = "";
        public String lastRichKey = "", lastRichRestJson = "";
        public Consumer<String> onLinkClick;
        public boolean lastError, lastRichHasSteps;
        public boolean richVisible, outVisible, inpVisible, stepExpanded, bodyBound, lastIsThink, lastIsThinkInit, bodyThinkMode;

        public RowViews(Context ctx, NativeTheme theme) {
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setMinimumHeight(0);
            box.setBackground(bg);

            headRow = new LinearLayout(ctx);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setBaselineAligned(false);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            headRow.setMinimumHeight(0);
            headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            box.addView(headRow, matchWrapLp());

            chev = new View(ctx);
            chev.setBackground(chevBg);
            int chevSz = theme.dp(ToggleTriangleDrawable.BOX_DP);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(chevSz, chevSz);
            clp.setMarginEnd(theme.dp(8));
            headRow.addView(chev, clp);

            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(14), theme.dp(14));
            ilp.setMarginEnd(theme.dp(8));
            headRow.addView(icon, ilp);

            head = makeTv(ctx, theme, 12.5f, false);
            head.setMaxLines(1);
            head.setEllipsize(TextUtils.TruncateAt.END);
            if (Build.VERSION.SDK_INT >= 23) {
                head.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
                head.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            }
            headRow.addView(head, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }

        public TextView ensureJumpBtn(NativeTheme t) {
            if (jumpBtn == null) {
                jumpBtn = makeTv(box.getContext(), t, 12f, false);
                jumpBtn.setText("↗");
                jumpBtn.setPadding(t.dp(6), t.dp(2), t.dp(4), t.dp(2));
                int idx = status != null ? headRow.indexOfChild(status) : headRow.getChildCount();
                headRow.addView(jumpBtn, idx, wrapLp());
            }
            return jumpBtn;
        }

        public TextView ensureStatus(NativeTheme t) {
            if (status == null) {
                status = makeTv(box.getContext(), t, 11f, false);
                LinearLayout.LayoutParams slp = wrapLp();
                slp.setMarginStart(t.dp(6));
                headRow.addView(status, slp);
            }
            return status;
        }

        public void ensureBodyViews(NativeTheme t, boolean isThink) {
            if (bodyBox == null) {
                Context ctx = box.getContext();
                int insertAt = subBox != null ? box.indexOfChild(subBox) : box.getChildCount();
                bodyTopDivider = new View(ctx);
                bodyTopDivider.setVisibility(View.GONE);
                box.addView(bodyTopDivider, insertAt, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, t.borderPx(1f)));

                bodyBox = new LinearLayout(ctx);
                bodyBox.setOrientation(LinearLayout.VERTICAL);
                bodyBox.setPadding(t.dp(10), t.dp(8), t.dp(10), t.dp(8));
                bodyBox.setVisibility(View.GONE);
                box.addView(bodyBox, insertAt + 1, matchWrapLp());

                richBox = new LinearLayout(ctx);
                richBox.setOrientation(LinearLayout.VERTICAL);
                richBox.setVisibility(View.GONE);
                bodyBox.addView(richBox, matchWrapLp());

                richDivider = makeBodyDivider(ctx, t);
                bodyBox.addView(richDivider, bodyDivLp(t));
                inpLabel = makeBodyLabel(ctx, t, NativeTheme.t("参数"));
                bodyBox.addView(inpLabel);
                inp = makeBodyText(ctx, t, true);
                bodyBox.addView(inp);

                outTopDivider = makeBodyDivider(ctx, t);
                bodyBox.addView(outTopDivider, bodyDivLp(t));
                outLabel = makeBodyLabel(ctx, t, NativeTheme.t("结果"));
                bodyBox.addView(outLabel);
                out = makeBodyText(ctx, t, false);
                bodyBox.addView(out);
                bodyTheme = null;
                bodyThinkMode = !isThink;
            }
            if (bodyTheme != t) {
                bodyTheme = t;
                inpLabel.setTextColor(t.fgMuted); inpLabel.setTypeface(t.uiTypeface); inpLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(11f));
                inp.setTextColor(t.fgSub); inp.setTypeface(t.monoTypeface); inp.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12f));
                outLabel.setTextColor(t.fgMuted); outLabel.setTypeface(t.uiTypeface); outLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(11f));
                out.setTextColor(t.fgSub); out.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12f));
                bodyTopDivider.setBackgroundColor(t.tokens.bg3);
                richDivider.setBackgroundColor(ThemeTokens.withAlpha(t.fg, 20));
                outTopDivider.setBackgroundColor(ThemeTokens.withAlpha(t.fg, 20));
                float br = t.dpF(Math.max(0f, t.tokens.rules.toolCardCornerDp() - 1f));
                bodyBg.setColor(t.codeBg);
                bodyBg.setCornerRadii(new float[] { 0f, 0f, 0f, 0f, br, br, br, br });
                bodyThinkMode = !isThink;
            }
            if (bodyThinkMode != isThink) {
                bodyThinkMode = isThink;
                bodyBox.setBackground(isThink ? null : bodyBg);
                bodyBox.setPadding(t.dp(10), t.dp(isThink ? 2 : 8), t.dp(10), t.dp(8));
            }
        }

        public LinearLayout ensureSubBox() {
            if (subBox == null) {
                subBox = new LinearLayout(box.getContext());
                subBox.setOrientation(LinearLayout.VERTICAL);
                subBox.setVisibility(View.GONE);
                box.addView(subBox, matchWrapLp());
            }
            return subBox;
        }

        private static View makeBodyDivider(Context ctx, NativeTheme t) {
            View v = new View(ctx); v.setVisibility(View.GONE); return v;
        }
        private static LinearLayout.LayoutParams bodyDivLp(NativeTheme t) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, t.borderPx(1f));
            lp.topMargin = t.dp(10); lp.bottomMargin = t.dp(9); return lp;
        }
        private static TextView makeBodyLabel(Context ctx, NativeTheme t, String txt) {
            TextView tv = makeTv(ctx, t, 10.5f, false); tv.setText(txt);
            tv.setPadding(0, 0, 0, t.dp(4)); tv.setVisibility(View.GONE); return tv;
        }
        private static TextView makeBodyText(Context ctx, NativeTheme t, boolean mono) {
            TextView tv = makeTv(ctx, t, 12f, mono); tv.setLineSpacing(0f, 1.35f); tv.setVisibility(View.GONE); return tv;
        }

        private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean mono) {
            TextView tv = new TextView(ctx);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp));
            tv.setTypeface(mono ? t.monoTypeface : t.uiTypeface);
            tv.setIncludeFontPadding(false);
            return tv;
        }
        private static LinearLayout.LayoutParams wrapLp() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); }
        private static LinearLayout.LayoutParams matchWrapLp() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); }
    }

    public static final class StepPoolState {
        public final List<RowViews> rows = new ArrayList<>();
    }

    private ToolStepViewHelper() {}

    public static void bindStepRows(Context ctx, LinearLayout detailBox, StepPoolState pool, List<ToolEntry> items,
            NativeTheme theme, Consumer<ToolEntry> onStepClick, Runnable onMoreClick) {
        bindStepRows(ctx, detailBox, pool, "", items, theme, null, onStepClick, onMoreClick, "", null);
    }

    public static void bindStepRows(Context ctx, LinearLayout detailBox, StepPoolState pool, String groupBlockId,
            List<ToolEntry> items, NativeTheme theme, StepExpandState expandState, Consumer<ToolEntry> onStepLongClick,
            Runnable onMoreClick) {
        bindStepRows(ctx, detailBox, pool, groupBlockId, items, theme, expandState, onStepLongClick, onMoreClick, "", null);
    }

    public static void bindStepRows(
        Context ctx, LinearLayout detailBox, StepPoolState pool, String groupBlockId, List<ToolEntry> items,
        NativeTheme theme, StepExpandState expandState, Consumer<ToolEntry> onStepLongClick,
        Runnable onMoreClick, String cwd, Consumer<String> onLinkClick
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
            if (ilp.topMargin != tm) { ilp.topMargin = tm; rv.box.setLayoutParams(ilp); }
        }
            rv.box.setVisibility(View.VISIBLE);
            ToolStepBatchHelper.FoldedStep fs = folded.get(i);
            if (fs.isBatch()) {
                boolean expanded = expandState != null && expandState.isExpanded(fs.key());
                ToolStepBatchHelper.bindBatchRow(
                    ctx, rv, fs, groupBlockId, theme, cwd, expanded, expandState, onStepLongClick, onLinkClick
                );
            } else {
                ToolEntry step = fs.entries().get(0);
                String entryKey = fs.key();
                boolean expanded = expandState != null && expandState.isExpanded(entryKey);
                bindSingleRowInteractive(rv, step, entryKey, theme, expanded, cwd, expandState, onStepLongClick, onLinkClick);
            }
        }
        int keepCap = Math.max(total, 6);
        if (pool.rows.size() > keepCap) trimPool(detailBox, pool, keepCap);
        for (int i = total; i < pool.rows.size(); i++) {
            RowViews extra = pool.rows.get(i);
            ToolGroupHeadHelper.applySpinningIcon(extra.status, false, theme.fgMuted, theme);
            ToolStepBatchHelper.stopBatchSpinners(extra);
            if (extra.richVisible || !extra.lastRichKey.isEmpty()) ToolStepRichBodyHelper.clearRichSection(extra);
            if (extra.box.getVisibility() != View.GONE) extra.box.setVisibility(View.GONE);
        }
    }

    /** 绑定单条可交互步骤行（供 ToolStepViewHelper 池与虚拟化 ToolStepRowBinder 共享）。 */
    public static void bindSingleRowInteractive(
        RowViews rv, ToolEntry step, String entryKey, NativeTheme theme, boolean expanded, String cwd,
        StepExpandState expandState, Consumer<ToolEntry> onStepLongClick, Consumer<String> onLinkClick
    ) {
        bindRow(rv, step, theme, expanded, cwd, onLinkClick);
        rv.headRow.setOnClickListener(v -> {
            boolean next = !rv.stepExpanded;
            rv.stepExpanded = next;
            if (expandState != null) expandState.setExpanded(entryKey, next);
            if (next && !rv.bodyBound) {
                ToolStepContentFormatter.bindExpandedBody(rv, step, theme, step.isThinking(), false);
                rv.bodyBound = true;
            }
            rv.chevBg.setExpanded(next);
            boolean hasBody = rv.richVisible || rv.outVisible || rv.inpVisible;
            if (rv.bodyBox != null) rv.bodyBox.setVisibility(next && hasBody ? View.VISIBLE : View.GONE);
            if (rv.bodyTopDivider != null) rv.bodyTopDivider.setVisibility(next && hasBody && !step.isThinking() ? View.VISIBLE : View.GONE);
        });
        rv.headRow.setOnLongClickListener(null); rv.headRow.setLongClickable(false);
        rv.box.setOnLongClickListener(null); rv.box.setLongClickable(false);
    }

    public static boolean trimPool(LinearLayout detailBox, StepPoolState pool, int keepMax) {
        if (detailBox == null || pool == null || pool.rows.size() <= keepMax) return false;
        for (int i = pool.rows.size() - 1; i >= keepMax; i--) {
            RowViews removed = pool.rows.remove(i);
            if (removed.status != null) ToolGroupHeadHelper.applySpinningIcon(removed.status, false, 0, null);
            ToolStepBatchHelper.stopBatchSpinners(removed);
            if (removed.richVisible || !removed.lastRichKey.isEmpty()) ToolStepRichBodyHelper.clearRichSection(removed);
        }
        int childCount = detailBox.getChildCount();
        if (childCount > keepMax) detailBox.removeViews(keepMax, childCount - keepMax);
        return true;
    }

    /** 虚拟化单行回池清理：停转状态环、剪空批次子池并释放点击闭包。 */
    public static void releaseRowForRecycle(RowViews rv) {
        if (rv == null) return;
        if (rv.status != null) ToolGroupHeadHelper.applySpinningIcon(rv.status, false, 0, null);
        ToolStepBatchHelper.stopBatchSpinners(rv);
        if (rv.subBox != null) { if (rv.subBox.getVisibility() != View.GONE) rv.subBox.setVisibility(View.GONE); ToolStepBatchHelper.trimBatchChildPool(rv.subBox, 0); }
        if (rv.richVisible || !rv.lastRichKey.isEmpty()) ToolStepRichBodyHelper.clearRichSection(rv);
        rv.headRow.setOnClickListener(null);
        if (rv.jumpBtn != null) rv.jumpBtn.setOnClickListener(null);
        rv.onLinkClick = null;
        ToolOutputPathSpanHelper.clear(rv.out);
    }

    public static void stopSpinners(StepPoolState pool) {
        if (pool == null) return;
        for (int i = 0; i < pool.rows.size(); i++) {
            RowViews rv = pool.rows.get(i);
            if (rv.status != null) ToolGroupHeadHelper.applySpinningIcon(rv.status, false, 0, null);
            ToolStepBatchHelper.stopBatchSpinners(rv);
        }
    }

    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme) { bindRow(rv, entry, theme, false, "", null); }
    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme, boolean expanded) { bindRow(rv, entry, theme, expanded, "", null); }

    public static void bindRow(RowViews rv, ToolEntry entry, NativeTheme theme, boolean expanded, String cwd, Consumer<String> onLinkClick) {
        rv.onLinkClick = onLinkClick;
        boolean themeChanged = rv.theme != theme;
        boolean isThink = entry.isThinking();
        boolean isErr = !isThink && entry.isError();
        SkinRules rules = theme.tokens.rules;

        if (themeChanged) {
            rv.head.setTypeface(theme.uiTypeface);
            rv.head.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            if (rv.jumpBtn != null) { rv.jumpBtn.setTypeface(theme.uiTypeface); rv.jumpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f)); }
            if (rv.status != null) { rv.status.setTypeface(theme.uiTypeface); rv.status.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f)); }
        }

        if (rv.subBox != null) {
            ToolStepBatchHelper.stopBatchSpinners(rv);
            if (rv.subBox.getVisibility() != View.GONE) rv.subBox.setVisibility(View.GONE);
            ToolStepBatchHelper.trimBatchChildPool(rv.subBox, 0);
        }
        if (rv.headRow.getBackground() != null) rv.headRow.setBackground(null);

        boolean modeChanged = themeChanged || !rv.lastIsThinkInit || rv.lastIsThink != isThink;
        if (isThink) {
            if (modeChanged || rv.box.getBackground() != null) {
                rv.chevBg.configure(rules.standaloneThinkTitleInk(theme.tokens, theme.dark),
                    theme.dpF(ToggleTriangleDrawable.sideDp(true)));
                setMarginEndIfChanged(rv.chev, theme.dp(6));
                rv.box.setMinimumHeight(0);
                rv.headRow.setMinimumHeight(0);
                rv.headRow.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
                rv.box.setBackground(null);
                rv.head.setEllipsize(TextUtils.TruncateAt.END);
            }
            if (rv.icon.getVisibility() != View.GONE) rv.icon.setVisibility(View.GONE);
            if (rv.jumpBtn != null) {
                if (rv.jumpBtn.getVisibility() != View.GONE) rv.jumpBtn.setVisibility(View.GONE);
                rv.jumpBtn.setOnClickListener(null);
            }
            CharSequence headSpan = ToolStepContentFormatter.formatStepHead(entry, theme, cwd);
            String headStr = headSpan.toString();
            if (modeChanged || !headStr.equals(rv.lastHead)) { rv.lastHead = headStr; rv.head.setText(headSpan); }
            if (rv.status != null && (rv.status.getVisibility() != View.GONE || rv.status.getTag() != null)) {
                ToolGroupHeadHelper.applySpinningIcon(rv.status, false, theme.fgMuted, theme);
                rv.status.setVisibility(View.GONE);
            }
            rv.lastStatus = "";
            rv.lastError = false;
        } else {
            if (modeChanged) {
                rv.chevBg.configure(theme.tokens.fg3Decor, theme.dpF(ToggleTriangleDrawable.sideDp(false)));
                setMarginEndIfChanged(rv.chev, theme.dp(8));
                rv.box.setMinimumHeight(0);
                rv.headRow.setMinimumHeight(theme.dp(35));
                rv.headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            }
            boolean errorChanged = rv.lastError != isErr;
            if (modeChanged || errorChanged || rv.box.getBackground() != rv.bg) {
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
            TextUtils.TruncateAt wantEll = ToolStepContentFormatter.isPathLikeArg(entry)
                ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END;
            if (rv.head.getEllipsize() != wantEll) rv.head.setEllipsize(wantEll);
            CharSequence headSpan = ToolStepContentFormatter.formatStepHead(entry, theme, cwd);
            String headStr = headSpan.toString();
            if (modeChanged || !headStr.equals(rv.lastHead)) { rv.lastHead = headStr; rv.head.setText(headSpan); }

            String jumpPath = ToolStepContentFormatter.resolveJumpPath(entry, cwd);
            if (!jumpPath.isEmpty() && onLinkClick != null) {
                TextView jb = rv.ensureJumpBtn(theme);
                if (jb.getVisibility() != View.VISIBLE) jb.setVisibility(View.VISIBLE);
                jb.setTextColor(theme.tokens.toolColor);
                jb.setOnClickListener(v -> onLinkClick.accept(jumpPath));
            } else if (rv.jumpBtn != null) {
                if (rv.jumpBtn.getVisibility() != View.GONE) rv.jumpBtn.setVisibility(View.GONE);
                rv.jumpBtn.setOnClickListener(null);
            }

            String stRaw = ToolStepContentFormatter.statusLabel(entry.status());
            boolean stSpin = "running".equals(entry.status()) || "background".equals(entry.status());
            String stStr = stSpin && stRaw.startsWith("○ ") ? stRaw.substring(2) : stRaw;
            String exitNote = entry.isDone()
                ? ToolStepRichBodyHelper.shellExitNote(entry.name(), entry.inputPreview(), entry.outputPreview()) : "";
            String stKey = (stSpin ? "1|" : "0|") + (exitNote.isEmpty() ? stStr : (exitNote + "|" + stStr));
            int stColor = ToolStepContentFormatter.statusColor(entry.status(), theme);
            boolean hasStatus = !stStr.isEmpty() || !exitNote.isEmpty();
            if (!hasStatus) {
                rv.lastStatus = stKey;
                if (rv.status != null && (rv.status.getVisibility() != View.GONE || rv.status.getTag() != null)) {
                    ToolGroupHeadHelper.applySpinningIcon(rv.status, false, stColor, theme);
                    rv.status.setVisibility(View.GONE);
                }
            } else if (!stKey.equals(rv.lastStatus) || themeChanged || rv.status == null || rv.status.getVisibility() == View.GONE) {
                rv.lastStatus = stKey;
                TextView stv = rv.ensureStatus(theme);
                if (stv.getVisibility() != View.VISIBLE) stv.setVisibility(View.VISIBLE);
                ToolGroupHeadHelper.applySpinningIcon(stv, stSpin, stColor, theme);
                if (!exitNote.isEmpty() && !stStr.isEmpty()) {
                    SpannableStringBuilder sb = new SpannableStringBuilder();
                    String bad = "• " + exitNote;
                    sb.append(bad);
                    sb.setSpan(new ForegroundColorSpan(theme.errColor), 0, bad.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    int okStart = sb.length() + 2;
                    sb.append("  ").append(stStr);
                    sb.setSpan(new ForegroundColorSpan(stColor), okStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    stv.setText(sb);
                } else {
                    stv.setText(stStr);
                    stv.setTextColor(stColor);
                }
            }
        }
        rv.lastIsThink = isThink;
        rv.lastIsThinkInit = true;

        if (expanded) {
            ToolStepContentFormatter.bindExpandedBody(rv, entry, theme, isThink, themeChanged);
            rv.bodyBound = true;
        } else {
            rv.bodyBound = false;
            if (rv.richVisible || !rv.lastRichKey.isEmpty()) ToolStepRichBodyHelper.clearRichSection(rv);
        }

        rv.stepExpanded = expanded;
        rv.chevBg.setExpanded(expanded);
        boolean showBody = expanded && (rv.richVisible || rv.outVisible || rv.inpVisible);
        if (rv.bodyBox != null && rv.bodyBox.getVisibility() != (showBody ? View.VISIBLE : View.GONE)) {
            rv.bodyBox.setVisibility(showBody ? View.VISIBLE : View.GONE);
        }
        int divVis = (showBody && !isThink) ? View.VISIBLE : View.GONE;
        if (rv.bodyTopDivider != null && rv.bodyTopDivider.getVisibility() != divVis) rv.bodyTopDivider.setVisibility(divVis);
        rv.theme = theme;
    }

    static void setMarginEndIfChanged(View v, int me) {
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams lp && lp.getMarginEnd() != me) {
            lp.setMarginEnd(me);
            v.setLayoutParams(lp);
        }
    }

    public static String toolVerb(String name) { return ToolStepContentFormatter.toolVerb(name); }
    public static String toolIconName(String name) { return ToolStepContentFormatter.toolIconName(name, ""); }
    public static String toolIconName(String name, String inputPreview) { return ToolStepContentFormatter.toolIconName(name, inputPreview); }

    /** 构造带矢量图标的紧凑动作胶囊（供 PermCardBinder 消除 Unicode 符号与控制行数）。 */
    public static LinearLayout makeIconTextPill(Context ctx, NativeTheme theme, String trailingIcon,
            String label, int fg, int fill, boolean enabled, Runnable onClick) {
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
