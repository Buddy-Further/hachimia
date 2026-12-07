package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.ParagraphTextView;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.UserBubbleDrawable;
import ha.chi.mia.ui.widgets.UserBubbleHelper;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** 富文本段落 / 标题 / 引用 / 列表 / 任务清单绑定器（独立积木）。 */
public final class ParagraphBinder implements BlockBinder<ParagraphBlock, LinearLayout> {
    private static final class StyleState {
        final GradientDrawable quoteBg = new GradientDrawable();
        final UserBubbleDrawable userBg = new UserBubbleDrawable();
        NativeTheme theme;
        NativeTheme markerTheme;
        float fontScale;
        boolean useSerif;
        String skin = "";
        boolean rtl;
        String variant;
        boolean isUser;
        boolean joinPrev;
        boolean joinNext;
        int indent;
        int level;
        int bgMode; // 0=none, 1=quote, 2=user
        boolean quoteBarVisible;
        int quoteBarColor;
        int padL, padT, padR, padB;
        int bPadL, bPadT, bPadR, bPadB;
        int lastBoxGravity = Gravity.START;
        boolean bubbleBgUser;
        boolean userBubbleMode;
        int lastMaxWidthPx = Integer.MAX_VALUE;
        int tvTextColor;
        float tvTextSizeSp = 14.5f;
        int tvStyle; // 0=body, 1=bold
        int lastMarginL, lastMarginT, lastMarginR, lastMarginB;
        boolean quoteBgStyled;
        Object cachedMetricsParams;
        boolean markerVisible;
        String lastMarkerText = "";
        int lastMarkerColor;
        boolean markerStyled;
        Runnable onRenderCrash;
        BlockHostCallbacks callbacks;
        String msgId = "";
        final Consumer<String> linkHandler = url -> {
            if (callbacks != null) callbacks.onLinkClick(url);
        };
    }

    private NativeTheme theme;

    public ParagraphBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    /** 纯 JVM 可测用户气泡最大宽（Web 同步：容器宽 85%，封顶 maxCapPx / 680dp）。 */
    public static int computeUserBubbleMaxWidthPx(int containerWidthPx, int maxCapPx) {
        return UserBubbleHelper.computeUserBubbleMaxWidthPx(containerWidthPx, maxCapPx);
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.START);
        int padH = theme.dp(16);
        int padT = theme.dp(3);
        int padB = theme.dp(6);
        box.setPadding(padH, padT, padH, padB);
        box.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View quoteBar = new View(ctx);
        quoteBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(theme.dp(3), LinearLayout.LayoutParams.MATCH_PARENT);
        qlp.setMarginEnd(theme.dp(10));
        box.addView(quoteBar, qlp);

        TextView markerView = new TextView(ctx);
        markerView.setVisibility(View.GONE);
        markerView.setIncludeFontPadding(false);
        markerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.bodySp);
        markerView.setLineSpacing(0f, theme.lineSpacingMultiplier);
        markerView.setTypeface(theme.bodyTypeface, Typeface.NORMAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMarginEnd(theme.dp(7));
        box.addView(markerView, mlp);

        LinearLayout bubble = new LinearLayout(ctx);
        bubble.setOrientation(LinearLayout.VERTICAL);
        box.addView(bubble, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ParagraphTextView tv = new ParagraphTextView(ctx);
        tv.applyTheme(theme);
        tv.setTextColor(theme.fg);
        tv.setTypeface(theme.bodyTypeface, Typeface.NORMAL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.bodySp);
        tv.setLineSpacing(0f, theme.lineSpacingMultiplier);
        tv.setMaxWidth(Integer.MAX_VALUE);
        bubble.addView(tv, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        StyleState s = getOrInitState(box, bubble, tv);
        s.theme = theme;
        s.fontScale = theme.fontScale;
        s.useSerif = theme.useSerif;
        s.skin = theme.skin;
        s.variant = "body";
        s.isUser = false;
        s.bgMode = 0;
        s.padL = padH;
        s.padT = padT;
        s.padR = padH;
        s.padB = padB;
        s.tvTextColor = theme.fg;
        s.tvTextSizeSp = theme.bodySp;
        s.tvStyle = 0;
        s.lastMarginL = 0;
        s.lastMarginT = 0;
        s.lastMarginR = 0;
        s.lastMarginB = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            s.cachedMetricsParams = tv.getTextMetricsParams();
            RichTextFormatter.registerMetricsParams(RichTextFormatter.STYLE_BODY, s.cachedMetricsParams);
        }
        return box;
    }

    @Override
    public void bind(LinearLayout box, ParagraphBlock block, BlockBindContext ctx) {
        View quoteBar = box.getChildAt(0);
        TextView markerView = (TextView) box.getChildAt(1);
        LinearLayout bubble = (LinearLayout) box.getChildAt(2);
        ParagraphTextView tv = (ParagraphTextView) bubble.getChildAt(0);
        StyleState state = getOrInitState(box, bubble, tv);

        state.callbacks = ctx.callbacks();
        state.msgId = block.msgId();

        boolean rtl = UserBubbleHelper.isRtl(box);
        boolean themeChanged = state.theme != theme
            || Float.compare(state.fontScale, theme.fontScale) != 0
            || state.useSerif != theme.useSerif
            || !Objects.equals(state.skin, theme.skin);
        if (themeChanged) {
            tv.applyTheme(theme);
            state.quoteBgStyled = false;
            state.markerStyled = false;
        }
        if (state.onRenderCrash != ctx.onRenderCrash()) {
            state.onRenderCrash = ctx.onRenderCrash();
            tv.setOnRenderCrash(state.onRenderCrash);
        }

        boolean isUser = "user".equals(block.role());
        String variant = block.variant();
        boolean joinPrev = isUser && !"quote".equals(variant) && ctx.joinPrev();
        boolean joinNext = isUser && !"quote".equals(variant) && ctx.joinNext();
        int indent = block.indent();
        int level = block.level();

        boolean styleChanged = themeChanged
            || state.rtl != rtl
            || state.isUser != isUser
            || state.joinPrev != joinPrev
            || state.joinNext != joinNext
            || state.indent != indent
            || state.level != level
            || !Objects.equals(state.variant, variant);

        if (styleChanged) {
            boolean nextUserBubble = isUser && !"quote".equals(variant);
            int nextBoxGravity = nextUserBubble ? Gravity.END : Gravity.START;
            int nextBgMode;
            int nPadL, nPadT, nPadR, nPadB;
            int nbPadL = 0, nbPadT = 0, nbPadR = 0, nbPadB = 0;
            int nTextColor;
            float nTextSizeSp;
            int nStyle;

            if ("quote".equals(variant)) {
                setVisibilityIfChanged(quoteBar, true, state);
                if (state.quoteBarColor != theme.quoteBar) {
                    state.quoteBarColor = theme.quoteBar;
                    quoteBar.setBackgroundColor(theme.quoteBar);
                }
                if (themeChanged || !state.quoteBgStyled) {
                    state.quoteBg.setColor(theme.quoteBg);
                    state.quoteBg.setCornerRadius(UserBubbleHelper.quoteCornerPx(theme));
                    state.quoteBgStyled = true;
                }
                nextBgMode = 1;
                nPadL = theme.dp(12); nPadT = theme.dp(8); nPadR = theme.dp(14); nPadB = theme.dp(8);
                setMargins(box, state, theme.dp(16), theme.dp(4), theme.dp(16), theme.dp(6));
                nTextColor = theme.fgSub; nStyle = 0;
                nTextSizeSp = UserBubbleHelper.textSizeSpForParagraph(theme, variant, level);
            } else if (isUser) {
                setVisibilityIfChanged(quoteBar, false, state);
                UserBubbleHelper.applyBackground(state.userBg, theme, joinPrev, joinNext, rtl);
                nextBgMode = 0;
                nPadL = UserBubbleHelper.boxPadH(theme); nPadT = 0; nPadR = UserBubbleHelper.boxPadH(theme); nPadB = 0;
                nbPadL = UserBubbleHelper.innerPadH(theme); nbPadT = UserBubbleHelper.innerPadTop(theme, joinPrev);
                nbPadR = UserBubbleHelper.innerPadH(theme); nbPadB = UserBubbleHelper.innerPadBottom(theme, joinNext);
                setMargins(box, state, 0, UserBubbleHelper.marginTop(theme, joinPrev),
                    0, UserBubbleHelper.marginBottom(theme, joinNext));
                nTextColor = UserBubbleHelper.userTextColor(theme); nStyle = 0; nTextSizeSp = theme.bodySp;
            } else {
                setVisibilityIfChanged(quoteBar, false, state);
                nextBgMode = 0;
                setMargins(box, state, 0, 0, 0, 0);
                int padH = theme.dp(16);
                boolean isList = "list".equals(variant) || "task".equals(variant);
                int padTop = isList ? theme.dp(2) : theme.dp(3);
                int padBot = isList ? theme.dp(4) : theme.dp(6);
                int extraLeft = isList ? theme.dp(indent * 16 + 4) : 0;

                nTextSizeSp = UserBubbleHelper.textSizeSpForParagraph(theme, variant, level);
                if ("heading".equals(variant)) {
                    nStyle = 1;
                    nTextColor = theme.fg;
                    padTop = theme.dp(level <= 2 ? 13 : 11);
                    padBot = theme.dp(5);
                } else {
                    nStyle = 0;
                    nTextColor = theme.fg;
                }
                nPadL = padH + extraLeft;
                nPadT = padTop;
                nPadR = padH;
                nPadB = padBot;
            }

            if (state.lastBoxGravity != nextBoxGravity) {
                state.lastBoxGravity = nextBoxGravity;
                box.setGravity(nextBoxGravity);
            }
            if (state.bgMode != nextBgMode) {
                state.bgMode = nextBgMode;
                box.setBackground(nextBgMode == 1 ? state.quoteBg : null);
            }
            if (state.bubbleBgUser != nextUserBubble) {
                state.bubbleBgUser = nextUserBubble;
                bubble.setBackground(nextUserBubble ? state.userBg : null);
            } else if (nextUserBubble) {
                bubble.invalidate();
            }
            if (state.userBubbleMode != nextUserBubble) {
                state.userBubbleMode = nextUserBubble;
                UserBubbleHelper.updateBubbleModeLayoutParams(bubble, tv, nextUserBubble);
            }
            if (state.padL != nPadL || state.padT != nPadT || state.padR != nPadR || state.padB != nPadB) {
                state.padL = nPadL; state.padT = nPadT; state.padR = nPadR; state.padB = nPadB;
                box.setPadding(nPadL, nPadT, nPadR, nPadB);
            }
            if (state.bPadL != nbPadL || state.bPadT != nbPadT || state.bPadR != nbPadR || state.bPadB != nbPadB) {
                state.bPadL = nbPadL; state.bPadT = nbPadT; state.bPadR = nbPadR; state.bPadB = nbPadB;
                bubble.setPadding(nbPadL, nbPadT, nbPadR, nbPadB);
            }
            if (state.tvTextColor != nTextColor) {
                state.tvTextColor = nTextColor;
                tv.setTextColor(nTextColor);
            }
            boolean tvFontChanged = themeChanged || state.tvTextSizeSp != nTextSizeSp || state.tvStyle != nStyle;
            if (state.tvTextSizeSp != nTextSizeSp) {
                state.tvTextSizeSp = nTextSizeSp;
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, nTextSizeSp);
            }
            if (state.tvStyle != nStyle || themeChanged) {
                state.tvStyle = nStyle;
                if (nStyle == 1) tv.setTypeface(theme.bodyBoldTypeface);
                else tv.setTypeface(theme.bodyTypeface, Typeface.NORMAL);
            }
            if (themeChanged) {
                tv.setLineSpacing(0f, theme.lineSpacingMultiplier);
            }
            if (Build.VERSION.SDK_INT >= 28 && (tvFontChanged || state.cachedMetricsParams == null)) {
                state.cachedMetricsParams = tv.getTextMetricsParams();
                int sk = RichTextFormatter.styleKeyForParagraph(block.role(), variant, level);
                RichTextFormatter.registerMetricsParams(sk, state.cachedMetricsParams);
            }

            state.theme = theme;
            state.fontScale = theme.fontScale;
            state.useSerif = theme.useSerif;
            state.skin = theme.skin;
            state.rtl = rtl;
            state.variant = variant;
            state.isUser = isUser;
            state.joinPrev = joinPrev;
            state.joinNext = joinNext;
            state.indent = indent;
            state.level = level;
        }
        int nextMaxW = Integer.MAX_VALUE;
        if (isUser && !"quote".equals(variant)) {
            nextMaxW = UserBubbleHelper.computeMaxWidthPx(box, theme);
        }
        if (state.lastMaxWidthPx != nextMaxW) {
            state.lastMaxWidthPx = nextMaxW;
            tv.setMaxWidth(nextMaxW);
        }

        boolean showMarker = !"quote".equals(variant) && !isUser && !"heading".equals(variant) && !block.marker().isEmpty();
        if (showMarker) {
            if (!state.markerVisible) {
                state.markerVisible = true;
                markerView.setVisibility(View.VISIBLE);
            }
            if (!state.markerStyled || state.markerTheme != theme) {
                markerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.bodySp);
                markerView.setTypeface(theme.bodyTypeface, Typeface.NORMAL);
                markerView.setLineSpacing(0f, theme.lineSpacingMultiplier);
                state.markerStyled = true;
                state.markerTheme = theme;
            }
            String mText = block.marker();
            if (!mText.equals(state.lastMarkerText)) {
                state.lastMarkerText = mText;
                markerView.setText(mText);
            }
            int mColor = UserBubbleHelper.markerColor(theme, variant, mText, block.checked());
            if (state.lastMarkerColor != mColor) {
                state.lastMarkerColor = mColor;
                markerView.setTextColor(mColor);
            }
        } else if (state.markerVisible) {
            state.markerVisible = false;
            markerView.setVisibility(View.GONE);
        }

        RichTextFormatter.Built built = RichTextFormatter.format(block.text(), block.spans(), theme);
        RichTextFormatter.bindToView(tv, built, state.cachedMetricsParams, ctx.onRenderCrash());
        tv.setSelectionRange(ctx.selectionStart(), ctx.selectionEnd());
        tv.setLinkHandler(built.linkSpans(), state.linkHandler);
    }

    @Override
    public void bindPayload(LinearLayout box, ParagraphBlock block, List<Object> payloads, BlockBindContext ctx) {
        boolean selOnly = payloads != null && !payloads.isEmpty();
        if (selOnly) {
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
        }
        if (selOnly) {
            LinearLayout bubble = (LinearLayout) box.getChildAt(2);
            ParagraphTextView tv = (ParagraphTextView) bubble.getChildAt(0);
            tv.setSelectionRange(ctx.selectionStart(), ctx.selectionEnd());
            return;
        }
        bind(box, block, ctx);
    }

    private static void setVisibilityIfChanged(View quoteBar, boolean visible, StyleState state) {
        if (state.quoteBarVisible != visible) {
            state.quoteBarVisible = visible;
            quoteBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private static StyleState getOrInitState(LinearLayout box, LinearLayout bubble, ParagraphTextView tv) {
        Object tag = box.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        View.OnLongClickListener longPress = v -> {
            if (s.callbacks != null) s.callbacks.onLongPressMessage(s.msgId);
            return true;
        };
        box.setOnLongClickListener(longPress);
        bubble.setOnLongClickListener(longPress);
        tv.setOnLongClickListener(longPress);
        box.setTag(s);
        return s;
    }

    /** 纯 JVM 可测边距变更重排守卫：仅当已布局且已挂载的视图真正发生边距变化时才触发 requestLayout。 */
    public static boolean shouldRequestLayoutOnMarginChange(boolean changed, boolean isLaidOut, boolean isAttached) {
        return UserBubbleHelper.shouldRequestLayoutOnMarginChange(changed, isLaidOut, isAttached);
    }

    private static void setMargins(View v, StyleState state, int l, int t, int r, int b) {
        if (state.lastMarginL == l && state.lastMarginT == t && state.lastMarginR == r && state.lastMarginB == b) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
            state.lastMarginL = l;
            state.lastMarginT = t;
            state.lastMarginR = r;
            state.lastMarginB = b;
            boolean changed = mlp.leftMargin != l || mlp.topMargin != t || mlp.rightMargin != r || mlp.bottomMargin != b;
            if (changed) {
                mlp.setMargins(l, t, r, b);
                if (shouldRequestLayoutOnMarginChange(true, v.isLaidOut(), v.isAttachedToWindow())) {
                    v.requestLayout();
                }
            }
        }
    }
}
