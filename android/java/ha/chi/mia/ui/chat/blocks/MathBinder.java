package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.widgets.ParagraphTextView;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.util.List;

/** 数学公式块独立绑定器（常用公式原生 Unicode + 上下标；复杂公式卡片点击按需打开离线 KaTeX 预览）。 */
public final class MathBinder implements BlockBinder<MathBlock, LinearLayout> {
    private static final int[] EMPTY_RANGES = new int[0];

    private static final class StyleState {
        final GradientDrawable cardBg = new GradientDrawable();
        final GradientDrawable actionBg = new GradientDrawable();
        NativeTheme theme;
        boolean complex;
        boolean modeStyled;
        BlockHostCallbacks callbacks;
        MathBlock boundBlock;
        final View.OnClickListener complexClick = v -> {
            if (callbacks != null && boundBlock != null) callbacks.onMathCardClick(boundBlock);
        };
    }

    private NativeTheme theme;

    public MathBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        card.setLayoutParams(lp);

        ParagraphTextView formula = new ParagraphTextView(ctx);
        formula.setGravity(Gravity.CENTER_HORIZONTAL);
        formula.setTypeface(Typeface.SERIF);
        formula.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * theme.fontScale);
        formula.setLineSpacing(theme.dpF(4f), 1.2f);
        card.addView(formula, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView action = new TextView(ctx);
        action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        action.setTypeface(theme.bodyBoldTypeface);
        action.setGravity(Gravity.CENTER);
        action.setPadding(theme.dp(10), theme.dp(4), theme.dp(10), theme.dp(4));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.gravity = Gravity.CENTER_HORIZONTAL;
        alp.topMargin = theme.dp(8);
        card.addView(action, alp);

        getOrInitState(card, action);
        return card;
    }

    @Override
    public void bind(LinearLayout card, MathBlock block, BlockBindContext ctx) {
        ParagraphTextView formula = (ParagraphTextView) card.getChildAt(0);
        TextView action = (TextView) card.getChildAt(1);
        StyleState state = getOrInitState(card, action);

        state.callbacks = ctx.callbacks();
        state.boundBlock = block;

        boolean themeChanged = state.theme != theme;
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        if (themeChanged) {
            state.cardBg.setColor(theme.tokens.bg2);
            state.cardBg.setCornerRadius(theme.dpF(theme.tokens.cornerCardDp));
            float borderDp = theme.tokens.borderCardDp;
            if (borderDp <= 0f) {
                state.cardBg.setStroke(0, 0);
            } else {
                state.cardBg.setStroke(Math.max(1, theme.dp(borderDp)), goucheng ? theme.fg : theme.tokens.borderSubtle);
            }
            formula.applyTheme(theme);
            formula.setTextColor(theme.fg);
            action.setTypeface(theme.bodyBoldTypeface);
            action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        }
        formula.setOnRenderCrash(ctx.onRenderCrash());

        boolean complex = block.complex();
        boolean modeChanged = !state.modeStyled || state.complex != complex || themeChanged;

        if (complex) {
            if (modeChanged) {
                formula.setTypeface(theme.monoTypeface);
                formula.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * theme.fontScale);
                action.setVisibility(View.VISIBLE);
                action.setText(NativeTheme.t("点击查看离线 KaTeX 排版公式"));
                action.setTextColor(theme.accent);
                state.actionBg.setColor(theme.accentSoft);
                state.actionBg.setCornerRadius(goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp));
                state.actionBg.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, goucheng ? theme.fg : 0);
                card.setOnClickListener(state.complexClick);
            }
            formula.setRichContent(block.tex(), EMPTY_RANGES, null);
        } else {
            if (modeChanged) {
                formula.setTypeface(Typeface.SERIF);
                formula.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * theme.fontScale);
                action.setVisibility(View.GONE);
                card.setOnClickListener(null);
            }
            RichTextFormatter.Built built = RichTextFormatter.format(block.unicode(), block.spans(), theme);
            RichTextFormatter.bindToView(formula, built, ctx.onRenderCrash());
        }

        state.theme = theme;
        state.complex = complex;
        state.modeStyled = true;
    }

    @Override
    public void bindPayload(LinearLayout card, MathBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(card, block, ctx);
    }

    private static StyleState getOrInitState(LinearLayout card, TextView action) {
        Object tag = card.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        card.setBackground(s.cardBg);
        action.setBackground(s.actionBg);
        card.setOnLongClickListener(v -> {
            if (s.callbacks != null && s.boundBlock != null) {
                s.callbacks.onLongPressMessage(s.boundBlock.msgId());
            }
            return true;
        });
        card.setTag(s);
        return s;
    }
}
