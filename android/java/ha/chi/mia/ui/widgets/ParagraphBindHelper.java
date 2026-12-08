package ha.chi.mia.ui.widgets;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.function.Consumer;

/**
 * ParagraphBinder 气泡装饰、列表标号、富文本选区与长按接线辅助类（零 ui/chat/* 依赖）。
 */
public final class ParagraphBindHelper {
    public static final class MarkerState {
        public NativeTheme theme;
        public boolean visible;
        public boolean styled;
        public String lastText = "";
        public int lastColor;
    }

    private ParagraphBindHelper() {}

    public static void attachLongPress(
        LinearLayout box, LinearLayout bubble, ParagraphTextView tv, Runnable onLongPress
    ) {
        View.OnLongClickListener longPress = v -> {
            if (onLongPress != null) onLongPress.run();
            return true;
        };
        box.setOnLongClickListener(longPress);
        bubble.setOnLongClickListener(longPress);
        tv.setOnLongClickListener(longPress);
    }

    public static void applyBubbleChrome(
        LinearLayout box,
        LinearLayout bubble,
        ParagraphTextView tv,
        GradientDrawable quoteBg,
        UserBubbleDrawable userBg,
        boolean nextUserBubble,
        int nextBgMode,
        boolean isUser,
        String variant,
        boolean joinPrev,
        boolean joinNext,
        boolean rtl,
        NativeTheme theme
    ) {
        boolean quoteCard = "quote".equals(variant) && theme.tokens.rules.blockquoteHasCard();
        if (quoteCard) {
            quoteBg.setColor(theme.quoteBg);
            quoteBg.setCornerRadius(UserBubbleHelper.quoteCornerPx(theme));
        } else if (isUser) {
            UserBubbleHelper.applyBackground(userBg, theme, joinPrev, joinNext, rtl);
        }
        box.setBackground(nextBgMode == 1 && quoteCard ? quoteBg : null);
        bubble.setBackground(nextUserBubble ? userBg : null);
        tv.setInUserBubble(nextUserBubble);
        if (nextUserBubble) bubble.invalidate();
    }

    public static int listItemPadTop(NativeTheme theme) {
        return theme.dp(1.5f);
    }

    public static int listItemPadBottom(NativeTheme theme) {
        return theme.dp(1.5f);
    }

    public static int blockquotePadV(NativeTheme theme) {
        return theme.tokens.rules.blockquoteHasCard() ? theme.dp(8) : theme.dp(2);
    }

    public static void bindMarker(
        TextView markerView,
        MarkerState state,
        NativeTheme theme,
        String variant,
        boolean isUser,
        String marker,
        boolean checked
    ) {
        boolean showMarker = !"quote".equals(variant) && !isUser && !"heading".equals(variant) && !marker.isEmpty();
        if (showMarker) {
            if (!state.visible) {
                state.visible = true;
                markerView.setVisibility(View.VISIBLE);
            }
            if (!state.styled || state.theme != theme) {
                markerView.setIncludeFontPadding(false);
                markerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(theme.bodySp));
                markerView.setTypeface(theme.readTypeface, Typeface.NORMAL);
                markerView.setLineSpacing(0f, NativeFontLoader.readLineSpacingMultiplier(theme.useSerif));
                markerView.setLetterSpacing(NativeFontLoader.readLetterSpacing(theme.useSerif));
                state.styled = true;
                state.theme = theme;
            }
            if (!marker.equals(state.lastText)) {
                state.lastText = marker;
                markerView.setText(marker);
            }
            int mColor = UserBubbleHelper.markerColor(theme, variant, marker, checked);
            if (state.lastColor != mColor) {
                state.lastColor = mColor;
                markerView.setTextColor(mColor);
            }
        } else if (state.visible) {
            state.visible = false;
            markerView.setVisibility(View.GONE);
        }
    }

    public static void bindUserClusterMarker(
        TextView markerView,
        MarkerState state,
        NativeTheme theme,
        String variant,
        String marker
    ) {
        boolean showMarker = ("list".equals(variant) || "task".equals(variant)) && marker != null && !marker.isEmpty();
        if (showMarker) {
            if (!state.visible) {
                state.visible = true;
                markerView.setVisibility(View.VISIBLE);
            }
            if (!state.styled || state.theme != theme) {
                markerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(theme.bodySp));
                markerView.setTypeface(theme.uiTypeface, Typeface.NORMAL);
                markerView.setLineSpacing(0f, NativeFontLoader.LINE_SPACING_MULTIPLIER);
                markerView.setLetterSpacing(0f);
                state.styled = true;
                state.theme = theme;
            }
            if (!marker.equals(state.lastText)) {
                state.lastText = marker;
                markerView.setText(marker);
            }
            int mColor = UserBubbleHelper.userTextColor(theme);
            if (state.lastColor != mColor) {
                state.lastColor = mColor;
                markerView.setTextColor(mColor);
            }
        } else if (state.visible) {
            state.visible = false;
            markerView.setVisibility(View.GONE);
        }
    }

    public static void bindRichTextAndSelection(
        ParagraphTextView tv,
        String text,
        List<InlineSpan> spans,
        NativeTheme theme,
        Object cachedMetricsParams,
        Runnable onRenderCrash,
        int selStart,
        int selEnd,
        Consumer<String> linkHandler
    ) {
        RichTextFormatter.Built built = RichTextFormatter.format(text, spans, theme);
        RichTextFormatter.bindToView(tv, built, cachedMetricsParams, onRenderCrash);
        tv.setSelectionRange(selStart, selEnd);
        tv.setLinkHandler(built.linkSpans(), linkHandler);
    }

    public static void applyPadding(View v, int[] lastPad, int l, int t, int r, int b) {
        if (lastPad[0] != l || lastPad[1] != t || lastPad[2] != r || lastPad[3] != b) {
            lastPad[0] = l; lastPad[1] = t; lastPad[2] = r; lastPad[3] = b;
            v.setPadding(l, t, r, b);
        }
    }

    public static void applyMargins(View v, int[] lastMargins, int l, int t, int r, int b) {
        if (lastMargins[0] == l && lastMargins[1] == t && lastMargins[2] == r && lastMargins[3] == b) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
            lastMargins[0] = l; lastMargins[1] = t; lastMargins[2] = r; lastMargins[3] = b;
            if (mlp.leftMargin != l || mlp.topMargin != t || mlp.rightMargin != r || mlp.bottomMargin != b) {
                mlp.setMargins(l, t, r, b);
                if (UserBubbleHelper.shouldRequestLayoutOnMarginChange(true, v.isLaidOut(), v.isAttachedToWindow())) {
                    v.requestLayout();
                }
            }
        }
    }
}
