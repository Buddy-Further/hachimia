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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** P2 交互式权限确认卡独立绑定器（对齐 Web .perm / .perm.guard / .perm.done）。 */
public final class PermCardBinder implements BlockBinder<PermCardBlock, LinearLayout> {
    private static final class CardState {
        final GradientDrawable cardBg = new GradientDrawable();
        final GradientDrawable guardBg = new GradientDrawable();
        NativeTheme theme;
        boolean initialized, lastResolved, lastGuard, submitting, denyOpen;
        String lastIcon = "", lastRenderKey = "", lastPreviewKey = "", blockId = "", permId = "", runId = "";
        int lastIconAccent;
        BlockActionSink sink;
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
            state.submitting = false; state.denyOpen = false;
            state.lastRenderKey = ""; state.lastPreviewKey = ""; state.lastAskQuestions = List.of();
        }
        state.sink = ctx.actionSink();
        state.blockId = block.blockId();
        state.permId = block.permId();
        state.runId = live != null ? live.runId() : "";
        if (block.resolved()) state.submitting = false;
        if (live != null && live.isAsk() && !live.questions().isEmpty()) state.lastAskQuestions = live.questions();

        String baseTool = normalizeBaseTool(block.toolName());
        boolean isAsk = (live != null && live.isAsk()) || isAskTool(baseTool);
        boolean isPlan = (live != null && live.isPlan()) || isPlanTool(baseTool);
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
        card.setAlpha(!block.resolved() && state.submitting ? 0.6f : 1f);

        if (block.resolved()) {
            warnIcon.setVisibility(View.GONE);
            title.setTypeface(theme.uiTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            title.setTextColor(allowed ? theme.okColor : theme.errColor);
            title.setText(resolveDecisionLabel(dec, isPlan, isAsk, baseTool));
            toolLabel.setText(block.toolName());
            String arg = compactArg(!block.summary().isEmpty() ? block.summary() : block.detail());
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
            guardText.setText(guardDescription(live.guardCat()));
            guardBox.setVisibility(View.VISIBLE);
        } else {
            guardBox.setVisibility(View.GONE);
        }

        if (block.resolved()) {
            if (isAsk) {
                detail.setVisibility(View.GONE); state.lastPreviewKey = "";
                if (askForm.getChildCount() == 0 && !state.lastAskQuestions.isEmpty()) askForm.bindQuestions(state.lastAskQuestions, theme);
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

        if (isAsk) { detail.setVisibility(View.GONE); state.lastPreviewKey = ""; }
        else bindPreview(state, detail, block, live, isPlan);

        String renderKey = block.permId() + "|"
            + (live == null ? "basic" : (live.runId() + ":" + live.suggestions().size() + ":" + live.questions().size() + ":" + live.hasGuard()))
            + "|" + state.denyOpen + "|" + state.submitting + "|" + System.identityHashCode(theme)
            + "|" + theme.skin + "|" + theme.dark + "|" + theme.fontScale + "|" + theme.useSerif;
        if (renderKey.equals(state.lastRenderKey)) return;
        state.lastRenderKey = renderKey;

        if (isAsk && live != null && !live.questions().isEmpty()) {
            askForm.setFormEnabled(true);
            askForm.bindQuestions(live.questions(), theme);
        } else {
            askForm.clearForm();
        }
        actionsBox.setVisibility(View.VISIBLE);
        PermCardActionsHelper.rebuildActions(card.getContext(), actionsBox, askForm, theme, live, isAsk, isPlan,
            state.denyOpen, state.submitting, fields -> dispatchPermAction(state, fields),
            () -> { state.denyOpen = !state.denyOpen; state.lastRenderKey = ""; bind(card, block, ctx); });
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
            String p = firstStr(m, "Path", "TargetFile", "AbsolutePath", "file_path", "path", "notebook_path", "dir");
            if (!p.isEmpty()) path = p;
            String oldS = firstStr(m, "Target", "TargetContent", "old_string");
            String newS = firstStr(m, "Replacement", "ReplacementContent", "new_string");
            String content = firstStr(m, "Content", "CodeContent", "content");
            String cmd = firstStr(m, "CommandLine", "command");
            if (!oldS.isEmpty() || !newS.isEmpty()) body = buildDiffString(oldS, newS);
            else if (!content.isEmpty()) body = buildDiffString("", content);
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

    private static String buildDiffString(String oldS, String newS) {
        StringBuilder b = new StringBuilder();
        if (!oldS.isEmpty()) for (String l : oldS.split("\n", -1)) b.append("- ").append(l).append('\n');
        if (!newS.isEmpty()) {
            String[] nl = newS.split("\n", -1);
            for (int i = 0; i < Math.min(nl.length, 24); i++) b.append("+ ").append(nl[i]).append('\n');
        }
        return b.toString().trim();
    }

    private static String firstStr(Map<String, Object> m, String... keys) {
        for (String k : keys) { String v = MiniJson.str(m, k, ""); if (!v.isEmpty()) return v; }
        return "";
    }

    private static String resolveDecisionLabel(String dec, boolean isPlan, boolean isAsk, String baseTool) {
        if ("UserConfig".equals(baseTool)) {
            if ("allow".equals(dec) || "allow_always".equals(dec)) return NativeTheme.t("✓ 已保留");
            return "interrupt".equals(dec) ? NativeTheme.t("↩ 已撤销并停止") : NativeTheme.t("↩ 已撤销");
        }
        return switch (dec) {
            case "allow" -> isPlan ? NativeTheme.t("✓ 已批准计划") : isAsk ? NativeTheme.t("✓ 已回答") : NativeTheme.t("✓ 已允许");
            case "allow_always" -> NativeTheme.t("✓ 已允许（始终）");
            case "expired" -> NativeTheme.t("超时");
            case "interrupt" -> NativeTheme.t("✗ 已拒绝并停止");
            case "cancel" -> NativeTheme.t("已撤回");
            case "stopped" -> NativeTheme.t("已停止（这一轮结束了）");
            case "gone" -> NativeTheme.t("已失效");
            default -> isPlan ? NativeTheme.t("↩ 已退回修改") : NativeTheme.t("✗ 已拒绝");
        };
    }

    private static String guardDescription(String cat) {
        if ("userconf".equals(cat)) return NativeTheme.t("非本人改动请选「撤销」（还原配置并结束残留进程，新文件移入隔离目录）；本人改动选「保留」。");
        if ("error".equals(cat)) return NativeTheme.t("安全检查异常，若不确定操作内容建议拒绝。");
        if ("project".equals(cat)) return NativeTheme.t("项目配置将直接运行本地程序；来源不明请选「不加载」（不影响正常对话），允许后变更时再询问。");
        return NativeTheme.t("若非你主动要求，可能是网页或文件中的注入指令，建议拒绝。允许后本轮同类操作不再询问。");
    }

    private static String normalizeBaseTool(String tool) {
        String s = tool == null ? "" : tool.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("run ")) s = s.substring(4).trim();
        int paren = s.lastIndexOf('(');
        return (paren > 0 && s.endsWith(")")) ? s.substring(0, paren).trim() : s;
    }

    private static boolean isPlanTool(String bt) { return "ExitPlanMode".equals(bt) || "exit_plan_mode".equals(bt); }
    private static boolean isAskTool(String bt) { return "AskUserQuestion".equals(bt) || "ask_question".equals(bt); }

    private static String compactArg(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replaceAll("\\s+", " ").trim();
        return s.length() > 90 ? s.substring(0, 90) : s;
    }

    @Override
    public void bindPayload(LinearLayout card, PermCardBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (BlockBindContext.isSelectionOnlyPayload(payloads)) return;
        bind(card, block, ctx);
    }

    @Override
    public void unbind(LinearLayout card) {
        if (card.getTag() instanceof CardState s) { s.sink = null; s.lastAskQuestions = List.of(); s.lastPreviewKey = ""; s.lastRenderKey = ""; }
    }

    private void dispatchPermAction(CardState state, Map<String, Object> fields) {
        if (state.sink == null || state.submitting) return;
        state.submitting = true;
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
