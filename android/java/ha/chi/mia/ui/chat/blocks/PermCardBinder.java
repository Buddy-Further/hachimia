package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.PermAskFormView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P2 交互式权限确认卡独立绑定器：
 * - 普通工具：允许 / 始终允许 / 允许后续编辑不问 / 拒绝（可填原因）/ 拒绝并停止；
 * - 计划审批（ExitPlanMode）：批准执行 / 批准·自动编辑 / 再改改；
 * - 提问卡（ask_question / AskUserQuestion）：复用 PermAskFormView 单选/多选 + 自定义补充输入；
 * - 敏感操作（guard）：显著风险提示框 + 对应按钮。
 */
public final class PermCardBinder implements BlockBinder<PermCardBlock, LinearLayout> {
    private static final class CardState {
        final GradientDrawable stripeLayer = new GradientDrawable();
        final GradientDrawable bodyLayer = new GradientDrawable();
        final GradientDrawable borderLayer = new GradientDrawable();
        final LayerDrawable cardBg = new LayerDrawable(new Drawable[] { stripeLayer, bodyLayer, borderLayer });
        final GradientDrawable statusBg = new GradientDrawable();
        final GradientDrawable guardBg = new GradientDrawable();
        NativeTheme theme;
        int accent;
        boolean initialized;
        String lastIcon = "";
        String lastRenderKey = "";
        boolean submitting;
        boolean denyOpen;
        BlockActionSink sink;
        String blockId = "";
        String permId = "";
        String runId = "";

        CardState() {
            borderLayer.setColor(Color.TRANSPARENT);
        }
    }

    private NativeTheme theme;

    public PermCardBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(theme.dp(17), theme.dp(10), theme.dp(14), theme.dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView warnIcon = new ImageView(ctx);
        warnIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        ilp.rightMargin = theme.dp(7);
        head.addView(warnIcon, ilp);

        TextView title = new TextView(ctx);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * theme.fontScale);
        title.setTypeface(theme.bodyBoldTypeface);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView status = new TextView(ctx);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
        status.setTypeface(theme.bodyBoldTypeface);
        status.setPadding(theme.dp(8), theme.dp(2), theme.dp(8), theme.dp(2));
        head.addView(status);

        TextView guardBox = new TextView(ctx);
        guardBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        guardBox.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        guardBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = theme.dp(6);
        card.addView(guardBox, glp);

        TextView detail = new TextView(ctx);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        detail.setTypeface(theme.monoTypeface);
        detail.setMaxLines(8);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        detail.setPadding(0, theme.dp(6), 0, 0);
        card.addView(detail);

        PermAskFormView askForm = new PermAskFormView(ctx);
        card.addView(askForm, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actionsBox = new LinearLayout(ctx);
        actionsBox.setOrientation(LinearLayout.VERTICAL);
        actionsBox.setVisibility(View.GONE);
        card.addView(actionsBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        getOrInitState(card, status, guardBox);
        return card;
    }

    @Override
    public void bind(LinearLayout card, PermCardBlock block, BlockBindContext ctx) {
        LinearLayout head = (LinearLayout) card.getChildAt(0);
        ImageView warnIcon = (ImageView) head.getChildAt(0);
        TextView title = (TextView) head.getChildAt(1);
        TextView status = (TextView) head.getChildAt(2);
        TextView guardBox = (TextView) card.getChildAt(1);
        TextView detail = (TextView) card.getChildAt(2);
        PermAskFormView askForm = (PermAskFormView) card.getChildAt(3);
        LinearLayout actionsBox = (LinearLayout) card.getChildAt(4);

        CardState state = getOrInitState(card, status, guardBox);
        LiveStatusModels.PendingPermInfo live = (!block.resolved() && ctx.callbacks() != null)
            ? ctx.callbacks().getPendingPerm(block.permId()) : null;

        if (!block.permId().equals(state.permId)) {
            state.submitting = false;
            state.denyOpen = false;
            state.lastRenderKey = "";
        }
        state.sink = ctx.actionSink();
        state.blockId = block.blockId();
        state.permId = block.permId();
        state.runId = live != null ? live.runId() : "";
        if (block.resolved()) state.submitting = false;

        int accent = block.resolved()
            ? ("allow".equals(block.decision()) ? theme.okColor : theme.errColor)
            : (live != null && live.hasGuard() ? theme.errColor : theme.warnColor);

        boolean themeChanged = !state.initialized || state.theme != theme;
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        if (themeChanged) {
            float radius = goucheng ? 0f : theme.dpF(theme.tokens.cornerCardDp);
            float chipRadius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);
            int stripePx = Math.max(1, theme.dp(3));
            state.stripeLayer.setCornerRadius(radius);
            state.bodyLayer.setColor(theme.tokens.bg2);
            state.bodyLayer.setCornerRadii(new float[] { 0f, 0f, radius, radius, radius, radius, 0f, 0f });
            state.cardBg.setLayerInset(1, stripePx, 0, 0, 0);
            state.borderLayer.setCornerRadius(radius);
            state.borderLayer.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);
            card.setPadding(theme.dp(14) + stripePx, theme.dp(10), theme.dp(14), theme.dp(10));

            state.statusBg.setColor(theme.tokens.bg3);
            state.statusBg.setCornerRadius(chipRadius);
            state.statusBg.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);

            state.guardBg.setColor(theme.tokens.bg3);
            state.guardBg.setCornerRadius(goucheng ? 0f : theme.dpF(Math.min(10f, theme.tokens.cornerChipDp)));
            state.guardBg.setStroke(Math.max(1, theme.dp(1)), theme.errColor);

            title.setTextColor(theme.fg);
            title.setTypeface(theme.bodyBoldTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * theme.fontScale);
            status.setTypeface(theme.bodyBoldTypeface);
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
            detail.setTextColor(theme.fgSub);
            detail.setTypeface(theme.monoTypeface);
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
            guardBox.setTextColor(theme.errColor);
            guardBox.setTypeface(theme.bodyTypeface);
            guardBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        }
        String nextIcon = block.resolved() && "allow".equals(block.decision()) ? "ic_check" : "ic_warn";
        if (themeChanged || state.accent != accent || !nextIcon.equals(state.lastIcon)) {
            state.stripeLayer.setColor(accent);
            status.setTextColor(accent);
            ThemeIcons.applyTo(warnIcon, nextIcon, accent);
            state.accent = accent;
            state.lastIcon = nextIcon;
        }
        state.theme = theme;
        state.initialized = true;

        boolean isAsk = live != null && live.isAsk();
        boolean isPlan = live != null && live.isPlan();
        String prefix = (isAsk ? NativeTheme.t("提问确认")
            : isPlan ? NativeTheme.t("计划审批")
            : (live != null && live.hasGuard()) ? NativeTheme.t("敏感操作")
            : NativeTheme.t("权限确认")) + " · ";
        title.setText(prefix + block.toolName());

        String stText = block.resolved()
            ? ("allow".equals(block.decision()) ? ("✓ " + NativeTheme.t("已允许")) : ("✗ " + NativeTheme.t("已拒绝")))
            : (state.submitting ? NativeTheme.t("提交中…") : NativeTheme.t("等待确认"));
        status.setText(stText);

        if (!block.resolved() && live != null && live.hasGuard()) {
            String what = live.guardWhat().isEmpty() ? live.guardCat() : live.guardWhat();
            guardBox.setText(NativeTheme.f("⚠ 敏感操作提醒：{0}（请核对是否为本人主动发起）", what));
            guardBox.setVisibility(View.VISIBLE);
        } else {
            guardBox.setVisibility(View.GONE);
        }

        String body = !block.summary().isEmpty() ? block.summary() : block.detail();
        if (live != null && !live.detail().isEmpty() && !live.detail().equals(body) && !isAsk) {
            body = body.isEmpty() ? live.detail() : (body + "\n" + live.detail());
        }
        if (body.isEmpty() || isAsk) {
            detail.setVisibility(View.GONE);
        } else {
            detail.setVisibility(View.VISIBLE);
            detail.setText(body);
        }

        if (block.resolved()) {
            askForm.clearForm();
            actionsBox.setVisibility(View.GONE);
            state.lastRenderKey = "resolved";
            return;
        }

        String renderKey = block.permId() + "|"
            + (live == null ? "basic" : (live.runId() + ":" + live.suggestions().size() + ":" + live.questions().size() + ":" + live.hasGuard()))
            + "|" + state.denyOpen + "|" + state.submitting + "|" + System.identityHashCode(theme)
            + "|" + theme.skin + "|" + theme.dark + "|" + theme.fontScale + "|" + theme.useSerif;
        if (renderKey.equals(state.lastRenderKey)) return;
        state.lastRenderKey = renderKey;

        if (isAsk && live != null && !live.questions().isEmpty()) {
            askForm.bindQuestions(live.questions(), theme);
        } else {
            askForm.clearForm();
        }

        actionsBox.setVisibility(View.VISIBLE);
        rebuildActions(card.getContext(), actionsBox, askForm, block, live, state, isAsk, isPlan);
    }

    @Override
    public void bindPayload(LinearLayout card, PermCardBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(card, block, ctx);
    }

    private void rebuildActions(
        Context c,
        LinearLayout actionsBox,
        PermAskFormView askForm,
        PermCardBlock block,
        LiveStatusModels.PendingPermInfo live,
        CardState state,
        boolean isAsk,
        boolean isPlan
    ) {
        actionsBox.removeAllViews();
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, theme.dp(10), 0, 0);
        actionsBox.addView(row);

        if (isAsk) {
            row.addView(makeBtn(c, NativeTheme.t("提交回答"), theme.tokens.onAccent, theme.tokens.accentBtn, !state.submitting, () -> {
                Map<String, String> answers = askForm.collectAnswers();
                if (answers.isEmpty()) {
                    Toast.makeText(c, NativeTheme.t("请先选择选项或填写回答"), Toast.LENGTH_SHORT).show();
                    return;
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("behavior", "allow");
                body.put("answers", answers);
                dispatchPermAction(state, body);
            }));
            row.addView(makeBtn(c, NativeTheme.t("不回答"), theme.errColor, theme.tokens.bg3, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "deny", "message", ""))), leftGap(8));
            return;
        }

        if (isPlan) {
            row.addView(makeBtn(c, NativeTheme.t("批准执行"), theme.tokens.onAccent, theme.tokens.accentBtn, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "default"))));
            row.addView(makeBtn(c, NativeTheme.t("批准·自动编辑"), theme.accent, theme.tokens.bg3, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "acceptEdits"))), leftGap(6));
            row.addView(makeBtn(c, state.denyOpen ? (NativeTheme.t("收起") + " ▴") : (NativeTheme.t("再改改") + " ▾"),
                theme.fgSub, theme.tokens.bg3, !state.submitting,
                () -> { state.denyOpen = !state.denyOpen; state.lastRenderKey = ""; rebuildActions(c, actionsBox, askForm, block, live, state, false, true); }), leftGap(6));
        } else {
            row.addView(makeBtn(c, NativeTheme.t("允许"), theme.tokens.onAccent, theme.tokens.accentBtn, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow"))));

            if (live != null && !live.hasGuard() && !live.suggestions().isEmpty()) {
                row.addView(makeBtn(c, NativeTheme.t("始终允许"), theme.okColor, theme.tokens.bg3, !state.submitting,
                    () -> dispatchPermAction(state, Map.of("behavior", "allow", "always", true))), leftGap(6));
            } else if (live != null && !live.hasGuard() && live.suggestsEdits()) {
                row.addView(makeBtn(c, NativeTheme.t("允许并自动编辑"), theme.okColor, theme.tokens.bg3, !state.submitting,
                    () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "acceptEdits"))), leftGap(6));
            }

            row.addView(makeBtn(c, state.denyOpen ? (NativeTheme.t("收起") + " ▴") : (NativeTheme.t("拒绝") + " ▾"),
                theme.errColor, theme.tokens.bg3, !state.submitting,
                () -> { state.denyOpen = !state.denyOpen; state.lastRenderKey = ""; rebuildActions(c, actionsBox, askForm, block, live, state, false, false); }), leftGap(6));
        }

        if (state.denyOpen) {
            EditText reason = new EditText(c);
            reason.setHint(isPlan ? NativeTheme.t("告诉 AI 需要怎么修改计划…")
                : NativeTheme.t("可选：说明拒绝理由或指示下一步…"));
            reason.setHintTextColor(theme.fgMuted);
            reason.setTextColor(theme.fg);
            reason.setTypeface(theme.bodyTypeface);
            reason.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
            reason.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            reason.setBackground(pillBg(theme.tokens.bg3));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(8);
            actionsBox.addView(reason, rlp);

            LinearLayout dRow = new LinearLayout(c);
            dRow.setOrientation(LinearLayout.HORIZONTAL);
            dRow.setPadding(0, theme.dp(6), 0, 0);
            dRow.addView(makeBtn(c, isPlan ? NativeTheme.t("发回意见") : NativeTheme.t("拒绝"), theme.errColor, theme.tokens.bg3, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "deny", "message", reason.getText().toString().trim()))));
            dRow.addView(makeBtn(c, NativeTheme.t("拒绝并停止"), theme.bg, theme.errColor, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "deny", "message", reason.getText().toString().trim(), "interrupt", true))), leftGap(8));
            actionsBox.addView(dRow);
        }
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

    private TextView makeBtn(Context c, String label, int fg, int fill, boolean enabled, Runnable onClick) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setStateListAnimator(null);
        tv.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        tv.setBackground(pillBg(fill));
        tv.setAlpha(enabled ? 1f : 0.5f);
        tv.setEnabled(enabled);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private GradientDrawable pillBg(int fill) {
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp));
        d.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);
        return d;
    }

    private LinearLayout.LayoutParams leftGap(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dp);
        return lp;
    }

    private static CardState getOrInitState(LinearLayout card, TextView status, TextView guardBox) {
        Object tag = card.getTag();
        if (tag instanceof CardState s) return s;
        CardState s = new CardState();
        card.setBackground(s.cardBg);
        status.setBackground(s.statusBg);
        guardBox.setBackground(s.guardBg);
        card.setTag(s);
        return s;
    }
}
