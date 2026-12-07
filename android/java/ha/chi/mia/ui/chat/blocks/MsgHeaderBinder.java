package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;

/** 消息头绑定器（独立积木，严禁引用同级 Block）。 */
public final class MsgHeaderBinder implements BlockBinder<MsgHeaderBlock, LinearLayout> {
    private static final class StyleState {
        final GradientDrawable dotBg = new GradientDrawable();
        final GradientDrawable badgeBg = new GradientDrawable();
        NativeTheme theme;
        int dotColor;
        boolean badgeStreaming;
        boolean badgeStyled;
        boolean badgeVisible;
        String lastLabel = "";
        String lastBadge = "";

        StyleState() {
            dotBg.setShape(GradientDrawable.OVAL);
        }
    }

    private NativeTheme theme;

    public MsgHeaderBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(16), theme.dp(14), theme.dp(16), theme.dp(4));
        row.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View dot = new View(ctx);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(theme.dp(8), theme.dp(8));
        dlp.rightMargin = theme.dp(8);
        row.addView(dot, dlp);

        TextView label = new TextView(ctx);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        label.setTypeface(theme.bodyBoldTypeface);
        row.addView(label);

        TextView badge = new TextView(ctx);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setTypeface(theme.bodyTypeface);
        badge.setPadding(theme.dp(7), theme.dp(1), theme.dp(7), theme.dp(1));
        badge.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = theme.dp(8);
        row.addView(badge, blp);

        getOrInitState(row, dot, badge);
        return row;
    }

    @Override
    public void bind(LinearLayout row, MsgHeaderBlock block, BlockBindContext ctx) {
        View dot = row.getChildAt(0);
        TextView label = (TextView) row.getChildAt(1);
        TextView badge = (TextView) row.getChildAt(2);
        StyleState state = getOrInitState(row, dot, badge);

        boolean themeChanged = state.theme != theme;
        boolean isUser = "user".equals(block.role());
        boolean streaming = block.streaming();
        int dotColor = isUser ? theme.okColor : (streaming ? theme.warnColor : theme.accent);

        if (themeChanged || state.dotColor != dotColor) {
            state.dotBg.setColor(dotColor);
            state.dotColor = dotColor;
        }
        if (themeChanged) {
            label.setTextColor(theme.fgSub);
            label.setTypeface(theme.bodyBoldTypeface);
            badge.setTypeface(theme.bodyTypeface);
        }

        String text = block.label().isEmpty() ? (isUser ? "你" : "Antigravity") : block.label();
        if (!text.equals(state.lastLabel)) {
            state.lastLabel = text;
            label.setText(text);
        }

        if (themeChanged) {
            state.badgeStyled = false;
        }
        String badgeStr = streaming ? "生成中…" : block.badge();
        if (badgeStr.isEmpty()) {
            if (state.badgeVisible) {
                state.badgeVisible = false;
                badge.setVisibility(View.GONE);
            }
        } else {
            if (!state.badgeVisible) {
                state.badgeVisible = true;
                badge.setVisibility(View.VISIBLE);
            }
            if (!badgeStr.equals(state.lastBadge)) {
                state.lastBadge = badgeStr;
                badge.setText(badgeStr);
            }
            if (themeChanged || !state.badgeStyled || state.badgeStreaming != streaming) {
                badge.setTextColor(streaming ? theme.accent : theme.fgMuted);
                state.badgeBg.setColor(streaming ? theme.accentSoft : theme.surfaceAlt);
                state.badgeBg.setCornerRadius(theme.dpF(6));
                state.badgeStreaming = streaming;
                state.badgeStyled = true;
            }
        }
        state.theme = theme;
    }

    @Override
    public void bindPayload(LinearLayout row, MsgHeaderBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(row, block, ctx);
    }

    private static StyleState getOrInitState(LinearLayout row, View dot, TextView badge) {
        Object tag = row.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        dot.setBackground(s.dotBg);
        badge.setBackground(s.badgeBg);
        row.setTag(s);
        return s;
    }
}
