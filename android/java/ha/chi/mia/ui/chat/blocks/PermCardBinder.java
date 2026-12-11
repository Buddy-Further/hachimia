package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.TypefaceSpan;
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
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.PermAskFormView;
import ha.chi.mia.ui.widgets.PermCardActionsHelper;
import ha.chi.mia.ui.widgets.PermCardStateHelper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** P2 交互式权限确认卡独立绑定器（对齐 Web .perm / .perm.guard / .perm.done）。 */
public final class PermCardBinder implements BlockBinder<PermCardBlock, LinearLayout> {
    private static final class CardState {
        final GradientDrawable cardBg = new GradientDrawable();
        final GradientDrawable guardBg = new GradientDrawable();
        NativeTheme theme;
        boolean initialized, lastResolved, lastGuard, denyOpen, lastIsAsk, lastIsPlan;
        String lastIcon = "", lastRenderKey = "", lastPreviewKey = "", blockId = "", permId = "", runId = "", denyDraft = "";
        int lastIconAccent;
        BlockActionSink sink;
        LiveStatusModels.PendingPermInfo lastLive;
        List<LiveStatusModels.PermQuestion> lastAskQuestions = List.of();
    }

    private NativeTheme theme;

    public PermCardBinder(NativeTheme theme) { this.theme = theme; }
    public void setTheme(NativeTheme theme) { this.theme = theme; }

    private TextView makeTv(Context ctx, float sp, Typeface tf, int maxLines, boolean singleLine) {
        TextView tv = new TextView(ctx);
        tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        tv.setTypeface(tf);
        if (singleLine) { tv.setSingleLine(true); tv.setEllipsize(TextUtils.TruncateAt.END); }
        else if (maxLines > 0) { tv.setMaxLines(maxLines); tv.setEllipsize(TextUtils.TruncateAt.END); }
        return tv;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(4), theme.dp(14), theme.dp(8));
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        card.addView(head, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView warnIcon = new ImageView(ctx);
        warnIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(14), theme.dp(14));
        ilp.setMarginEnd(theme.dp(6));
        head.addView(warnIcon, ilp);

        TextView title = makeTv(ctx, 12.5f, theme.uiBoldTypeface, 1, false);
        head.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView toolLabel = makeTv(ctx, 12f, theme.monoTypeface, 1, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(theme.dp(8));
        head.addView(toolLabel, tlp);

        TextView argLabel = makeTv(ctx, 12f, theme.uiTypeface, 1, true);
        argLabel.setVisibility(View.GONE);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        alp.setMarginStart(theme.dp(8));
        head.addView(argLabel, alp);

        LinearLayout guardBox = new LinearLayout(ctx);
        guardBox.setOrientation(LinearLayout.VERTICAL);
        guardBox.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
        guardBox.setVisibility(View.GONE);
        guardBox.addView(makeTv(ctx, 12.5f, theme.uiBoldTypeface, 0, false), new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView guardText = makeTv(ctx, 12.5f, theme.uiTypeface, 0, false);
        LinearLayout.LayoutParams gtlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gtlp.topMargin = theme.dp(3);
        guardBox.addView(guardText, gtlp);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.setMargins(theme.dp(10), 0, theme.dp(10), theme.dp(6));
        card.addView(guardBox, glp);

        TextView detail = makeTv(ctx, 12f, theme.monoTypeface, 14, false);
        detail.setPadding(theme.dp(10), 0, theme.dp(10), theme.dp(6));
        card.addView(detail);

        PermAskFormView askForm = new PermAskFormView(ctx);
        askForm.setPadding(theme.dp(10), 0, theme.dp(10), theme.dp(4));
        card.addView(askForm, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actionsBox = new LinearLayout(ctx);
        actionsBox.setOrientation(LinearLayout.VERTICAL);
        actionsBox.setPadding(theme.dp(10), 0, theme.dp(10), theme.dp(10));
        actionsBox.setVisibility(View.GONE);
        card.addView(actionsBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        getOrInitState(card, guardBox);
        return card;
    }

    @Override
    public void bind(LinearLayout card, PermCardBlock block, BlockBindContext ctx) {
        LinearLayout head = (LinearLayout) card.getChildAt(0);
        ImageView warnIcon = (ImageView) head.getChildAt(0);
        TextView title = (TextView) head.getChildAt(1);
        TextView toolLabel = (TextView) head.getChildAt(2);
        TextView argLabel = (TextView) head.getChildAt(3);
        LinearLayout guardBox = (LinearLayout) card.getChildAt(1);
        TextView guardTitle = (TextView) guardBox.getChildAt(0);
        TextView guardText = (TextView) guardBox.getChildAt(1);
        TextView detail = (TextView) card.getChildAt(2);
        PermAskFormView askForm = (PermAskFormView) card.getChildAt(3);
        LinearLayout actionsBox = (LinearLayout) card.getChildAt(4);

        CardState state = getOrInitState(card, guardBox);
        LiveStatusModels.PendingPermInfo live = (!block.resolved() && ctx.callbacks() != null)
            ? ctx.callbacks().getPendingPerm(block.permId()) : null;

        if (!block.permId().equals(state.permId)) {
            state.denyOpen = false; state.denyDraft = "";
            state.lastRenderKey = ""; state.lastPreviewKey = ""; state.lastAskQuestions = List.of();
            askForm.clearForm();
        }
        state.sink = ctx.actionSink();
        state.blockId = block.blockId();
        state.permId = block.permId();
        state.runId = live != null ? live.runId() : "";
        state.lastLive = live;
        if (block.resolved()) PermCardStateHelper.clearSubmitting(state.runId, block.permId());
        boolean submitting = !block.resolved() && PermCardStateHelper.isSubmitting(state.runId, block.permId());
        if (live != null && live.isAsk() && !live.questions().isEmpty()) state.lastAskQuestions = live.questions();

        String baseTool = PermCardStateHelper.normalizeBaseTool(block.toolName());
        boolean isAsk = (live != null && live.isAsk()) || PermCardStateHelper.isAskTool(baseTool);
        boolean isPlan = (live != null && live.isPlan()) || PermCardStateHelper.isPlanTool(baseTool);
        state.lastIsAsk = isAsk;
        state.lastIsPlan = isPlan;
        boolean hasGuard = !block.resolved() && live != null && live.hasGuard();
        String dec = block.decision();
        boolean allowed = "allow".equals(dec) || "allow_always".equals(dec);
        int accent = block.resolved() ? (allowed ? theme.okColor : theme.errColor)
            : (hasGuard ? theme.errColor : theme.warnColor);

        boolean themeChanged = !state.initialized || state.theme != theme;
        if (themeChanged || state.lastResolved != block.resolved() || state.lastGuard != hasGuard) {
            SkinRules rules = theme.tokens.rules;
            boolean goucheng = rules.isHardEdge();
            state.cardBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(10f)));
            int strokePx = theme.borderPx(rules.cardStrokeDp(1f));
            if (block.resolved()) {
                state.cardBg.setColor(0);
                state.cardBg.setStroke(strokePx, goucheng ? theme.fg : theme.tokens.border);
            } else {
                state.cardBg.setColor(theme.tokens.bg2);
                int pb = goucheng ? theme.fg
                    : (hasGuard ? SkinVisuals.errLineColor(rules, theme.tokens, theme.dark) : theme.warnColor);
                state.cardBg.setStroke(strokePx, pb);
            }
            if (themeChanged) {
                int errBg = SkinVisuals.errBgColor(rules, theme.tokens, theme.dark);
                int errFg = SkinVisuals.errFgColor(rules, theme.tokens, theme.dark);
                state.guardBg.setColor(errBg);
                state.guardBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(8f)));
                state.guardBg.setStroke(0, 0);
                guardTitle.setTextColor(errFg);
                guardTitle.setTypeface(theme.uiBoldTypeface);
                guardTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
                guardText.setTextColor(ThemeTokens.withAlpha(errFg, 217));
                guardText.setTypeface(theme.uiTypeface);
                guardText.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
                toolLabel.setTextColor(theme.tokens.toolColor);
                toolLabel.setTypeface(theme.monoTypeface);
                toolLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
                argLabel.setTextColor(theme.tokens.fg3Decor);
                argLabel.setTypeface(theme.uiTypeface);
                argLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            }
            state.lastResolved = block.resolved();
            state.lastGuard = hasGuard;
        }
        card.setAlpha(submitting ? 0.6f : 1f);

        if (block.resolved()) {
            warnIcon.setVisibility(View.GONE);
            title.setTypeface(theme.uiTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            title.setTextColor(allowed ? theme.okColor : theme.errColor);
            title.setText(PermCardStateHelper.resolveDecisionLabel(dec, isPlan, isAsk, baseTool));
            toolLabel.setText(block.toolName());
            String arg = PermCardStateHelper.compactArg(!block.summary().isEmpty() ? block.summary() : block.detail());
            argLabel.setText(arg);
            argLabel.setVisibility(arg.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            warnIcon.setVisibility(View.VISIBLE);
            String iconKey = hasGuard ? "ic_warn" : "ic_pause";
            if (themeChanged || state.lastIconAccent != accent || !iconKey.equals(state.lastIcon)) {
                if (!ThemeIcons.applyTo(warnIcon, iconKey, accent)) ThemeIcons.applyTo(warnIcon, "ic_warn", accent);
                state.lastIcon = iconKey;
                state.lastIconAccent = accent;
            }
            title.setTypeface(theme.uiBoldTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            title.setTextColor(accent);
            title.setText(isPlan ? NativeTheme.t("计划待批准") : isAsk ? NativeTheme.t("Antigravity 想问你")
                : hasGuard ? NativeTheme.t("敏感操作") : NativeTheme.t("需要确认"));
            toolLabel.setText(block.toolName());
            argLabel.setVisibility(View.GONE);
        }
        state.theme = theme;
        state.initialized = true;

        if (hasGuard) {
            String what = live.guardWhat().isEmpty() ? live.guardCat() : live.guardWhat();
            guardTitle.setText(NativeTheme.f("敏感操作提醒：{0}", what));
            guardText.setText(PermCardStateHelper.guardDescription(live.guardCat()));
            guardBox.setVisibility(View.VISIBLE);
        } else {
            guardBox.setVisibility(View.GONE);
        }

        if (block.resolved()) {
            if (isAsk) {
                detail.setVisibility(View.GONE); state.lastPreviewKey = "";
                if (!state.lastAskQuestions.isEmpty()) askForm.bindQuestions(block.permId(), state.lastAskQuestions, theme);
                else askForm.clearForm();
                askForm.setFormEnabled(false);
            } else if (isPlan) {
                askForm.clearForm();
                bindPreview(state, detail, block, live, true);
            } else {
                askForm.clearForm(); detail.setVisibility(View.GONE); state.lastPreviewKey = "";
            }
            actionsBox.setVisibility(View.GONE);
            state.lastRenderKey = "resolved";
            return;
        }

        boolean canFormAsk = PermCardStateHelper.canSubmitAskAnswers(isAsk, live);
        if (canFormAsk) { detail.setVisibility(View.GONE); state.lastPreviewKey = ""; }
        else if (isAsk) bindDegradedAskPreview(state, detail, live);
        else bindPreview(state, detail, block, live, isPlan);

        String renderKey = PermCardStateHelper.buildRenderKey(block, live, state.denyOpen, submitting, theme);
        if (renderKey.equals(state.lastRenderKey)) return;
        state.lastRenderKey = renderKey;

        if (canFormAsk && live != null && !live.questions().isEmpty()) {
            askForm.setFormEnabled(!submitting);
            askForm.bindQuestions(block.permId(), live.questions(), theme);
        } else {
            askForm.clearForm();
        }
        actionsBox.setVisibility(View.VISIBLE);
        rebuildActionsBox(card, actionsBox, askForm, state, submitting);
    }

    private void rebuildActionsBox(LinearLayout card, LinearLayout actionsBox, PermAskFormView askForm, CardState state, boolean submitting) {
        PermCardActionsHelper.rebuildActions(card.getContext(), actionsBox, askForm, theme, state.lastLive,
            state.lastIsAsk, state.lastIsPlan, state.denyOpen, submitting, state.denyDraft,
            draft -> state.denyDraft = draft,
            fields -> dispatchPermAction(card, actionsBox, askForm, state, fields),
            () -> {
                state.denyOpen = !state.denyOpen;
                state.lastRenderKey = "";
                boolean sub = PermCardStateHelper.isSubmitting(state.runId, state.permId);
                rebuildActionsBox(card, actionsBox, askForm, state, sub);
            });
    }

    private void bindDegradedAskPreview(CardState state, TextView detail, LiveStatusModels.PendingPermInfo live) {
        String notice = PermCardStateHelper.askDegradedNotice(live);
        StringBuilder sb = new StringBuilder(notice);
        if (live != null) {
            for (LiveStatusModels.PermQuestion q : live.questions()) {
                if (!q.question().isEmpty()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append("• ").append(q.question());
                }
            }
        }
        String text = sb.toString();
        String pKey = "ask_degraded|" + text + "|" + System.identityHashCode(theme);
        if (pKey.equals(state.lastPreviewKey)) return;
        state.lastPreviewKey = pKey;
        if (text.isEmpty()) { detail.setVisibility(View.GONE); return; }
        detail.setVisibility(View.VISIBLE);
        detail.setTypeface(theme.uiTypeface);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        detail.setMaxLines(10);
        detail.setTextColor(theme.fgSub);
        detail.setText(text);
    }

    private void bindPreview(CardState state, TextView detail, PermCardBlock block, LiveStatusModels.PendingPermInfo live, boolean isPlan) {
        String sum = block.summary();
        String rawDetail = (live != null && !live.detail().isEmpty()) ? live.detail() : block.detail();
        String pKey = isPlan + "|" + sum + "|" + rawDetail + "|" + (live != null ? live.blockedPath() + "|" + live.reason() : "") + "|" + System.identityHashCode(theme);
        if (pKey.equals(state.lastPreviewKey)) return;
        state.lastPreviewKey = pKey;
        CharSequence preview = formatPreview(sum, rawDetail, live, isPlan);
        if (preview.length() == 0) { detail.setVisibility(View.GONE); return; }
        detail.setVisibility(View.VISIBLE);
        detail.setTypeface(isPlan ? theme.uiTypeface : theme.monoTypeface);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(isPlan ? 13f : 12f));
        detail.setMaxLines(isPlan ? 24 : 16);
        detail.setTextColor(theme.fgSub);
        detail.setText(preview);
    }

    private CharSequence formatPreview(String sum, String rawDetail, LiveStatusModels.PendingPermInfo live, boolean isPlan) {
        if (isPlan) return rawDetail.isEmpty() ? sum : rawDetail;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String path = sum, body = rawDetail;
        if (rawDetail.startsWith("{")) {
            Map<String, Object> m = Map.of();
            try { m = MiniJson.asObj(MiniJson.parse(rawDetail)); } catch (RuntimeException ignored) { /* 截断 JSON 直接退回纯文本展示 */ }
            String p = PermCardStateHelper.firstStr(m, "Path", "TargetFile", "AbsolutePath", "file_path", "path", "notebook_path", "dir");
            if (!p.isEmpty()) path = p;
            String oldS = PermCardStateHelper.firstStr(m, "Target", "TargetContent", "old_string");
            String newS = PermCardStateHelper.firstStr(m, "Replacement", "ReplacementContent", "new_string");
            String content = PermCardStateHelper.firstStr(m, "Content", "CodeContent", "content");
            String cmd = PermCardStateHelper.firstStr(m, "CommandLine", "command");
            if (!oldS.isEmpty() || !newS.isEmpty()) body = PermCardStateHelper.buildDiffString(oldS, newS);
            else if (!content.isEmpty()) body = PermCardStateHelper.buildDiffString("", content);
            else if (!cmd.isEmpty()) body = cmd;
        }
        if (!path.isEmpty() && !path.equals(body)) {
            int s = sb.length(); sb.append(path);
            sb.setSpan(new TypefaceSpan("monospace"), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(theme.fgSub), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (!body.isEmpty()) {
            if (sb.length() > 0) sb.append('\n');
            String[] lines = body.split("\n", -1);
            for (int i = 0; i < Math.min(lines.length, 40); i++) {
                if (i > 0) sb.append('\n');
                String line = lines[i]; int s = sb.length(); sb.append(line);
                if (line.startsWith("+") && !line.startsWith("+++")) sb.setSpan(new ForegroundColorSpan(theme.okColor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                else if (line.startsWith("-") && !line.startsWith("---")) sb.setSpan(new ForegroundColorSpan(theme.errColor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                else if (line.startsWith("+++ ") || line.startsWith("--- ") || ((line.startsWith("/") || line.startsWith("~/")) && !line.contains(" "))) {
                    sb.setSpan(new TypefaceSpan("monospace"), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(theme.fgSub), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        if (live != null && !live.blockedPath().isEmpty() && !sb.toString().contains(live.blockedPath())) {
            appendSub(sb, NativeTheme.f("涉及路径：{0}", live.blockedPath()));
        }
        if (live != null && !live.reason().isEmpty()) appendSub(sb, NativeTheme.f("原因：{0}", live.reason()));
        return sb;
    }

    private void appendSub(SpannableStringBuilder sb, String line) {
        if (sb.length() > 0) sb.append('\n');
        int s = sb.length();
        sb.append(line);
        sb.setSpan(new ForegroundColorSpan(theme.tokens.fg3Decor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    @Override
    public void bindPayload(LinearLayout card, PermCardBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (BlockBindContext.isSelectionOnlyPayload(payloads)) return;
        bind(card, block, ctx);
    }

    @Override
    public void unbind(LinearLayout card) {
        if (card.getTag() instanceof CardState s) {
            s.sink = null; s.lastLive = null; s.lastAskQuestions = List.of();
            s.lastPreviewKey = ""; s.lastRenderKey = ""; s.permId = ""; s.denyDraft = ""; s.denyOpen = false;
        }
        if (card.getChildCount() > 3 && card.getChildAt(3) instanceof PermAskFormView f) f.clearForm();
    }

    private void dispatchPermAction(LinearLayout card, LinearLayout actionsBox, PermAskFormView askForm, CardState state, Map<String, Object> fields) {
        if (state.sink == null || !PermCardStateHelper.markSubmitting(state.runId, state.permId)) return;
        card.setAlpha(0.6f);
        state.lastRenderKey = "";
        rebuildActionsBox(card, actionsBox, askForm, state, true);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("permId", state.permId);
        payload.put("runId", state.runId);
        payload.put("fields", fields);
        state.sink.onBlockAction("perm_answer", state.blockId, JsonWriter.stringify(payload));
    }

    private static CardState getOrInitState(LinearLayout card, View guardBox) {
        Object tag = card.getTag();
        if (tag instanceof CardState s) return s;
        CardState s = new CardState();
        card.setBackground(s.cardBg);
        guardBox.setBackground(s.guardBg);
        card.setTag(s);
        return s;
    }
}
