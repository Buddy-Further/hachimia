package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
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
import ha.chi.mia.ui.widgets.PermAskFormView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P2 交互式权限确认卡独立绑定器：
 * - 普通工具：允许 / 始终允许（带 suggestions 规则）/ 允许后续编辑不问 / 拒绝（可填原因）/ 拒绝并停止；
 * - 计划审批（ExitPlanMode）：批准按模式执行 / 退回修改；
 * - 提问卡（ask_question / AskUserQuestion）：复用 PermAskFormView 单选/多选 + 自定义补充输入；
 * - 敏感操作（guard）：显著风险提示框 + 对应按钮。
 */
public final class PermCardBinder implements BlockBinder<PermCardBlock, LinearLayout> {
    private static final class CardState {
        final GradientDrawable cardBg = new GradientDrawable();
        final GradientDrawable statusBg = new GradientDrawable();
        final GradientDrawable guardBg = new GradientDrawable();
        NativeTheme theme;
        int accent;
        boolean initialized;
        String lastRenderKey = "";
        boolean submitting;
        boolean denyOpen;
        BlockActionSink sink;
        String blockId = "";
        String permId = "";
        String runId = "";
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
        card.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(ctx);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        title.setTypeface(theme.bodyBoldTypeface);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView status = new TextView(ctx);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        status.setTypeface(theme.bodyBoldTypeface);
        status.setPadding(theme.dp(8), theme.dp(2), theme.dp(8), theme.dp(2));
        head.addView(status);

        TextView guardBox = new TextView(ctx);
        guardBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        guardBox.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        guardBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = theme.dp(6);
        card.addView(guardBox, glp);

        TextView detail = new TextView(ctx);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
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
        TextView title = (TextView) head.getChildAt(0);
        TextView status = (TextView) head.getChildAt(1);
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
        if (themeChanged) {
            state.cardBg.setColor(theme.surface);
            state.cardBg.setCornerRadius(theme.dpF(10));
            state.statusBg.setColor(theme.surfaceAlt);
            state.statusBg.setCornerRadius(theme.dpF(6));
            state.guardBg.setColor(theme.surfaceAlt);
            state.guardBg.setCornerRadius(theme.dpF(8));
            state.guardBg.setStroke(Math.max(1, theme.dp(1)), theme.errColor);
            title.setTextColor(theme.fg);
            title.setTypeface(theme.bodyBoldTypeface);
            status.setTypeface(theme.bodyBoldTypeface);
            detail.setTextColor(theme.fgSub);
            detail.setTypeface(theme.monoTypeface);
            guardBox.setTextColor(theme.errColor);
            guardBox.setTypeface(theme.bodyTypeface);
        }
        if (themeChanged || state.accent != accent) {
            state.cardBg.setStroke(Math.max(1, theme.dp(1)), accent);
            status.setTextColor(accent);
            state.accent = accent;
        }
        state.theme = theme;
        state.initialized = true;

        boolean isAsk = live != null && live.isAsk();
        boolean isPlan = live != null && live.isPlan();
        String prefix = isAsk ? "提问确认 · " : isPlan ? "计划审批 · "
            : (live != null && live.hasGuard()) ? "敏感操作 · " : "权限确认 · ";
        title.setText(prefix + block.toolName());

        String stText = block.resolved()
            ? ("allow".equals(block.decision()) ? "✓ 已允许" : "✗ 已拒绝")
            : (state.submitting ? "提交中…" : "等待确认");
        status.setText(stText);

        if (!block.resolved() && live != null && live.hasGuard()) {
            guardBox.setText("⚠ 敏感操作提醒：" + (live.guardWhat().isEmpty() ? live.guardCat() : live.guardWhat())
                + "（请核对是否为本人主动发起）");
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
            + "|" + state.denyOpen + "|" + state.submitting + "|" + theme.dark + "|" + theme.preset;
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
            row.addView(makeBtn(c, "提交回答", theme.bg, theme.accent, theme.accent, !state.submitting, () -> {
                Map<String, String> answers = askForm.collectAnswers();
                if (answers.isEmpty()) {
                    Toast.makeText(c, "请先选择选项或填写回答", Toast.LENGTH_SHORT).show();
                    return;
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("behavior", "allow");
                body.put("answers", answers);
                dispatchPermAction(state, body);
            }));
            row.addView(makeBtn(c, "不回答", theme.errColor, theme.surfaceAlt, theme.border, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "deny", "message", ""))), leftGap(8));
            return;
        }

        if (isPlan) {
            row.addView(makeBtn(c, "批准执行", theme.bg, theme.accent, theme.accent, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "default"))));
            row.addView(makeBtn(c, "批准·自动编辑", theme.accent, theme.accentSoft, theme.accent, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "acceptEdits"))), leftGap(6));
            row.addView(makeBtn(c, state.denyOpen ? "收起 ▴" : "再改改 ▾", theme.fgSub, theme.surfaceAlt, theme.border, !state.submitting,
                () -> { state.denyOpen = !state.denyOpen; state.lastRenderKey = ""; rebuildActions(c, actionsBox, askForm, block, live, state, false, true); }), leftGap(6));
        } else {
            row.addView(makeBtn(c, "允许", theme.bg, theme.accent, theme.accent, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "allow"))));

            if (live != null && !live.hasGuard() && !live.suggestions().isEmpty()) {
                row.addView(makeBtn(c, "始终允许", theme.okColor, theme.surfaceAlt, theme.okColor, !state.submitting,
                    () -> dispatchPermAction(state, Map.of("behavior", "allow", "always", true))), leftGap(6));
            } else if (live != null && !live.hasGuard() && live.suggestsEdits()) {
                row.addView(makeBtn(c, "允许并自动编辑", theme.okColor, theme.surfaceAlt, theme.okColor, !state.submitting,
                    () -> dispatchPermAction(state, Map.of("behavior", "allow", "mode", "acceptEdits"))), leftGap(6));
            }

            row.addView(makeBtn(c, state.denyOpen ? "收起 ▴" : "拒绝 ▾", theme.errColor, theme.surfaceAlt, theme.border, !state.submitting,
                () -> { state.denyOpen = !state.denyOpen; state.lastRenderKey = ""; rebuildActions(c, actionsBox, askForm, block, live, state, false, false); }), leftGap(6));
        }

        if (state.denyOpen) {
            EditText reason = new EditText(c);
            reason.setHint(isPlan ? "告诉 AI 需要怎么修改计划…" : "可选：说明拒绝理由或指示下一步…");
            reason.setHintTextColor(theme.fgMuted);
            reason.setTextColor(theme.fg);
            reason.setTypeface(theme.bodyTypeface);
            reason.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            reason.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            reason.setBackground(pillBg(theme.surfaceAlt, theme.border));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(8);
            actionsBox.addView(reason, rlp);

            LinearLayout dRow = new LinearLayout(c);
            dRow.setOrientation(LinearLayout.HORIZONTAL);
            dRow.setPadding(0, theme.dp(6), 0, 0);
            dRow.addView(makeBtn(c, isPlan ? "发回意见" : "拒绝", theme.errColor, theme.surfaceAlt, theme.errColor, !state.submitting,
                () -> dispatchPermAction(state, Map.of("behavior", "deny", "message", reason.getText().toString().trim()))));
            dRow.addView(makeBtn(c, "拒绝并停止", theme.bg, theme.errColor, theme.errColor, !state.submitting,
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

    private TextView makeBtn(Context c, String label, int fg, int fill, int stroke, boolean enabled, Runnable onClick) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(theme.dp(11), theme.dp(6), theme.dp(11), theme.dp(6));
        tv.setBackground(pillBg(fill, stroke));
        tv.setAlpha(enabled ? 1f : 0.5f);
        tv.setEnabled(enabled);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private GradientDrawable pillBg(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(8));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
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
