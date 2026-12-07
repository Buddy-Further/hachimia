package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.CodeToken;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 144Hz 高亮代码块控件（同时供 P1 聊天流与 P3 右栏只读代码/Diff 查看器复用）：
 * - 按 blockId 回调保存与恢复 HorizontalScrollView.scrollX，流式追加与复用零归零；
 * - 复用网关 vendor/hljs 预计算 CodeToken span 着色，绑定零正则解析；
 * - 超 120 行默认首屏截断并提供本地展开/收起胶囊按钮，复制始终传完整原文；
 * - 严禁 setTextIsSelectable。
 */
public final class CodeBlockView extends LinearLayout {
    private final LinearLayout headerBar;
    private final TextView langText;
    private final TextView metaText;
    private final TextView wrapBtn;
    private final ImageView copyBtn;
    private final TrackScrollView hScroll;
    private final LinearLayout codeRow;
    private final CodeGutterView gutterView;
    private final CodeTextView codeView;
    private final TextView expandBtn;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final GradientDrawable cardBg = new GradientDrawable();
    private final GradientDrawable headBg = new GradientDrawable();
    private final GradientDrawable wrapBtnBg = new GradientDrawable();
    private final GradientDrawable expandBtnBg = new GradientDrawable();
    private final float[] headRadii = new float[8];

    private String boundBlockId = "";
    private String boundKey = "";
    private CodeBlock boundBlock;
    private NativeTheme boundTheme;
    private IntConsumer onScrollXChanged;
    private Consumer<Boolean> onExpandedCallback;
    private boolean restoringScroll;
    private boolean wrapped;
    private boolean boundExpanded;
    private boolean localExpanded;
    private boolean copyShowingCheck;
    private int lastSavedScrollX;
    private long bindGen;
    private int pendingRestoreX = -1;
    private long pendingRestoreGen;

    private final Runnable resetCopyIcon = () -> {
        copyShowingCheck = false;
        applyCopyIcon();
    };

    /** 纯 JVM 可测逻辑行起始 UTF-16 偏移表（每遇到 '\n' 新增一行起点）。 */
    public static int[] computeLogicalLineStarts(String code) {
        if (code == null || code.isEmpty()) return new int[] { 0 };
        int len = code.length(), count = 1;
        for (int i = 0; i < len; i++) if (code.charAt(i) == '\n') count++;
        int[] starts = new int[count];
        for (int i = 0, idx = 1; i < len; i++) if (code.charAt(i) == '\n') starts[idx++] = i + 1;
        return starts;
    }

    public CodeBlockView(Context ctx, NativeTheme theme) {
        super(ctx);
        setOrientation(VERTICAL);
        LayoutParams outerLp = new LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        outerLp.setMargins(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        setLayoutParams(outerLp);
        setBackground(cardBg);
        setClipToOutline(true);

        headerBar = new LinearLayout(ctx);
        headerBar.setOrientation(HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.setPadding(theme.dp(12), theme.dp(7), theme.dp(10), theme.dp(7));
        headerBar.setBackground(headBg);
        addView(headerBar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        langText = new TextView(ctx);
        langText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        langText.setTypeface(theme.monoTypeface, Typeface.BOLD);
        headerBar.addView(langText);

        metaText = new TextView(ctx);
        metaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
        metaText.setTypeface(theme.bodyTypeface);
        metaText.setPadding(theme.dp(8), 0, 0, 0);
        headerBar.addView(metaText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        wrapBtn = new TextView(ctx);
        wrapBtn.setText(NativeTheme.t("换行"));
        wrapBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
        wrapBtn.setTypeface(theme.bodyBoldTypeface);
        wrapBtn.setPadding(theme.dp(10), theme.dp(3), theme.dp(10), theme.dp(3));
        wrapBtn.setBackground(wrapBtnBg);
        wrapBtn.setStateListAnimator(null);
        LayoutParams wrapLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        wrapLp.rightMargin = theme.dp(6);
        headerBar.addView(wrapBtn, wrapLp);
        wrapBtn.setOnClickListener(v -> {
            boolean next = !wrapped;
            applyWrapMode(next);
            if (!next && lastSavedScrollX > 0) {
                pendingRestoreX = lastSavedScrollX;
                pendingRestoreGen = bindGen;
            }
        });

        copyBtn = new ImageView(ctx);
        int copySz = theme.dp(32);
        int copyPad = theme.dp(7);
        copyBtn.setLayoutParams(new LayoutParams(copySz, copySz));
        copyBtn.setPadding(copyPad, copyPad, copyPad, copyPad);
        copyBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        copyBtn.setContentDescription(NativeTheme.t("复制"));
        copyBtn.setClickable(true);
        copyBtn.setFocusable(true);
        copyBtn.setStateListAnimator(null);
        headerBar.addView(copyBtn);

        hScroll = new TrackScrollView(ctx);
        hScroll.setHorizontalScrollBarEnabled(true);
        hScroll.setHorizontalFadingEdgeEnabled(true);
        hScroll.setFadingEdgeLength(theme.dp(18));
        hScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        addView(hScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        codeRow = new LinearLayout(ctx);
        codeRow.setOrientation(HORIZONTAL);
        codeRow.setPadding(theme.dp(10), theme.dp(10), theme.dp(14), theme.dp(12));
        hScroll.addView(codeRow, new HorizontalScrollView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        codeView = new CodeTextView(ctx);
        codeView.setTypeface(theme.monoTypeface);
        codeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        codeView.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        codeView.setLineSpacing(theme.dpF(3), 1.15f);
        codeView.setIncludeFontPadding(false);
        codeView.setHorizontallyScrolling(true);

        gutterView = new CodeGutterView(ctx, codeView, theme);
        codeRow.addView(gutterView, new LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        codeRow.addView(codeView, new LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        expandBtn = new TextView(ctx);
        expandBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        expandBtn.setTypeface(theme.bodyBoldTypeface);
        expandBtn.setGravity(Gravity.CENTER);
        expandBtn.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        expandBtn.setBackground(expandBtnBg);
        expandBtn.setStateListAnimator(null);
        expandBtn.setVisibility(View.GONE);
        LayoutParams expLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        expLp.gravity = Gravity.CENTER_HORIZONTAL;
        expLp.topMargin = theme.dp(2);
        expLp.bottomMargin = theme.dp(10);
        addView(expandBtn, expLp);
        expandBtn.setOnClickListener(v -> toggleExpanded());

        applyTheme(theme);
    }

    public void applyTheme(NativeTheme theme) {
        if (theme == null || boundTheme == theme) return;
        boundTheme = theme;

        boolean gc = "goucheng".equals(theme.skin);
        float r = gc ? 0f : theme.dpF(12f);
        int strokeW = gc
            ? Math.max(1, Math.round(theme.dpF(1.5f)))
            : Math.max(1, Math.round(theme.dpF(0.5f)));
        int strokeColor = gc
            ? theme.fg
            : (("shise".equals(theme.skin) || "zhuyue".equals(theme.skin))
                ? theme.tokens.borderSubtle
                : theme.codeBorder);

        setPadding(strokeW, strokeW, strokeW, strokeW);
        cardBg.setColor(theme.codeBg);
        cardBg.setCornerRadius(r);
        cardBg.setStroke(strokeW, strokeColor);

        headBg.setColor(theme.codeHeaderBg);
        float innerR = Math.max(0f, r - strokeW);
        headRadii[0] = headRadii[1] = headRadii[2] = headRadii[3] = innerR;
        headRadii[4] = headRadii[5] = headRadii[6] = headRadii[7] = 0f;
        headBg.setCornerRadii(headRadii);

        langText.setTextColor(theme.fg);
        langText.setTypeface(theme.monoTypeface, Typeface.BOLD);
        langText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        metaText.setTextColor(theme.fgMuted);
        metaText.setTypeface(theme.bodyTypeface);
        metaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);

        styleBtn(wrapBtn, wrapBtnBg, theme, 6f, wrapped);
        wrapBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * theme.fontScale);
        styleBtn(expandBtn, expandBtnBg, theme, 16f, true);
        expandBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        applyCopyIcon();

        hScroll.setFadingEdgeLength(theme.dp(18));
        codeView.setTypeface(theme.monoTypeface);
        codeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * theme.fontScale);
        codeView.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        codeView.setTextColor(theme.fg);
        gutterView.applyTheme(theme, codeView.getTextSize());
        boundKey = ""; // 主题变更时重建高亮色
    }

    private static void styleBtn(TextView b, GradientDrawable bg, NativeTheme t, float radiusDp, boolean accentText) {
        boolean gc = "goucheng".equals(t.skin);
        b.setTextColor(accentText ? t.accent : t.fgSub);
        b.setTypeface(t.bodyBoldTypeface);
        bg.setColor(t.tokens.bg3);
        bg.setCornerRadius(gc ? 0f : t.dpF(radiusDp));
        bg.setStroke(gc ? Math.max(1, Math.round(t.dpF(1.5f))) : 0, t.fg);
    }

    private void applyCopyIcon() {
        if (boundTheme == null) return;
        ThemeIcons.applyTo(
            copyBtn,
            copyShowingCheck ? "ic_check" : "ic_copy",
            copyShowingCheck ? boundTheme.accent : boundTheme.fgSub
        );
    }

    private void showCopiedIcon() {
        copyShowingCheck = true;
        handler.removeCallbacks(resetCopyIcon);
        applyCopyIcon();
        handler.postDelayed(resetCopyIcon, 1400L);
    }

    private void clearCopiedIcon() {
        handler.removeCallbacks(resetCopyIcon);
        if (copyShowingCheck) {
            copyShowingCheck = false;
            applyCopyIcon();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        clearCopiedIcon();
        super.onDetachedFromWindow();
    }

    public void bind(CodeBlock block, NativeTheme theme, int savedScrollX,
            IntConsumer onScrollX, Runnable onCopy, Runnable onLongPress) {
        if (!block.blockId().equals(boundBlockId)) localExpanded = false;
        bindInternal(block, theme, savedScrollX, localExpanded, onScrollX, next -> localExpanded = next, onCopy, onLongPress);
    }

    public void bind(CodeBlock block, NativeTheme theme, int savedScrollX, boolean expanded,
            IntConsumer onScrollX, Consumer<Boolean> onExpandedChanged, Runnable onCopy, Runnable onLongPress) {
        localExpanded = expanded;
        bindInternal(block, theme, savedScrollX, expanded, onScrollX, onExpandedChanged, onCopy, onLongPress);
    }

    private void bindInternal(CodeBlock block, NativeTheme theme, int savedScrollX, boolean expanded,
            IntConsumer onScrollX, Consumer<Boolean> onExpandedChanged, Runnable onCopy, Runnable onLongPress) {
        applyTheme(theme);
        this.onScrollXChanged = onScrollX;
        this.onExpandedCallback = onExpandedChanged;
        this.boundBlock = block;
        this.boundExpanded = expanded;

        String nextBlockId = block.blockId();
        if (!nextBlockId.equals(boundBlockId)) {
            boundBlockId = nextBlockId;
            clearCopiedIcon();
            if (wrapped) applyWrapMode(false);
        }

        langText.setText(block.lang().isEmpty() ? "code" : block.lang());
        int lines = Math.max(1, block.lineCount());
        metaText.setText(block.closed()
            ? NativeTheme.f("{0} 行", lines)
            : NativeTheme.f("{0} 行 · 生成中…", lines));
        copyBtn.setOnClickListener(v -> {
            if (onCopy != null) onCopy.run();
            showCopiedIcon();
        });
        OnLongClickListener longListener = v -> { if (onLongPress != null) onLongPress.run(); return true; };
        setOnLongClickListener(longListener);
        codeView.setOnLongClickListener(longListener);

        long gen = ++bindGen;
        boolean sameContent = renderCodeContent(block, theme, expanded);

        lastSavedScrollX = Math.max(0, savedScrollX);
        if (wrapped || lastSavedScrollX == 0) {
            pendingRestoreX = -1;
            if (hScroll.getScrollX() != 0) scrollImmediate(0);
        } else if (sameContent && !hScroll.isLayoutRequested() && hScroll.getWidth() > 0) {
            pendingRestoreX = -1;
            scrollImmediate(lastSavedScrollX);
        } else {
            pendingRestoreX = lastSavedScrollX;
            pendingRestoreGen = gen;
        }
    }

    private void scrollImmediate(int x) {
        restoringScroll = true;
        hScroll.scrollTo(x, 0);
        restoringScroll = false;
    }

    private boolean renderCodeContent(CodeBlock block, NativeTheme theme, boolean expanded) {
        String nextKey = block.blockId() + ":" + block.code().hashCode()
            + ":" + block.tokens().size() + ":" + block.closed() + ":" + expanded;
        if (nextKey.equals(boundKey)) return true;
        boundKey = nextKey;

        CodeBlockSlicer.SliceResult slice = CodeBlockSlicer.sliceDisplayLines(
            block.code(), block.tokens(), CodeBlockSlicer.DEFAULT_COLLAPSE_LINES);
        String displayCode;
        List<CodeToken> displayTokens;
        if (slice.truncated()) {
            expandBtn.setVisibility(View.VISIBLE);
            displayCode = expanded ? block.code() : slice.displayCode();
            displayTokens = expanded ? block.tokens() : slice.displayTokens();
            expandBtn.setText(expanded
                ? NativeTheme.f("收起代码（仅看前 {0} 行）", CodeBlockSlicer.DEFAULT_COLLAPSE_LINES)
                : NativeTheme.f("展开全部（共 {0} 行）", slice.totalLines()));
        } else {
            expandBtn.setVisibility(View.GONE);
            displayCode = block.code();
            displayTokens = block.tokens();
        }

        int[] starts = computeLogicalLineStarts(displayCode);
        if (starts.length > 1) {
            gutterView.setVisibility(View.VISIBLE);
            gutterView.setLines(starts);
        } else {
            gutterView.setVisibility(View.GONE);
        }
        codeView.setText(buildHighlighted(displayCode, displayTokens, theme));
        return false;
    }

    private void toggleExpanded() {
        if (boundBlock == null || boundTheme == null) return;
        boundExpanded = !boundExpanded;
        renderCodeContent(boundBlock, boundTheme, boundExpanded);
        if (onExpandedCallback != null) onExpandedCallback.accept(boundExpanded);
    }

    private void applyWrapMode(boolean nextWrapped) {
        wrapped = nextWrapped;
        wrapBtn.setText(NativeTheme.t(wrapped ? "横向" : "换行"));
        if (boundTheme != null) styleBtn(wrapBtn, wrapBtnBg, boundTheme, 6f, wrapped);
        codeView.setHorizontallyScrolling(!wrapped);
        LayoutParams clp = (LayoutParams) codeView.getLayoutParams();
        if (wrapped) {
            clp.width = 0;
            clp.weight = 1f;
            pendingRestoreX = -1;
            scrollImmediate(0);
        } else {
            clp.width = LayoutParams.WRAP_CONTENT;
            clp.weight = 0f;
        }
        codeView.setLayoutParams(clp);
        codeRow.requestLayout();
        hScroll.requestLayout();
    }

    private static CharSequence buildHighlighted(String code, List<CodeToken> tokens, NativeTheme theme) {
        if (tokens == null || tokens.isEmpty() || code.isEmpty()) return code;
        SpannableStringBuilder sb = new SpannableStringBuilder(code);
        int len = code.length();
        for (CodeToken tok : tokens) {
            int s = Math.max(0, Math.min(len, tok.start()));
            int e = Math.max(s, Math.min(len, tok.end()));
            if (e <= s) continue;
            int color = theme.colorForToken(tok.cls());
            if (color != theme.fg) {
                sb.setSpan(new ForegroundColorSpan(color), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private final class CodeTextView extends TextView {
        CodeTextView(Context ctx) { super(ctx); }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (gutterView.getVisibility() == View.VISIBLE) gutterView.invalidate();
        }
    }

    private final class TrackScrollView extends HorizontalScrollView {
        private final int touchSlop;
        private float downX;
        private float downY;

        TrackScrollView(Context ctx) {
            super(ctx);
            this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            if (wrapped && getChildCount() > 0) {
                int availW = Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight());
                View child = getChildAt(0);
                int childWSpec = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.EXACTLY);
                int childHSpec = getChildMeasureSpec(
                    heightMeasureSpec, getPaddingTop() + getPaddingBottom(), child.getLayoutParams().height);
                child.measure(childWSpec, childHSpec);
                int desiredW = availW + getPaddingLeft() + getPaddingRight();
                int desiredH = child.getMeasuredHeight() + getPaddingTop() + getPaddingBottom();
                setMeasuredDimension(resolveSize(desiredW, widthMeasureSpec), resolveSize(desiredH, heightMeasureSpec));
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                return super.onInterceptTouchEvent(ev);
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (wrapped) return false;
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                float adx = Math.abs(dx);
                float ady = Math.abs(dy);
                if (adx > touchSlop && adx > ady && canScrollHorizontally(dx < 0 ? 1 : -1)) {
                    return super.onInterceptTouchEvent(ev);
                }
                return false;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (!wrapped && pendingRestoreX >= 0 && pendingRestoreGen == bindGen) {
                int tx = pendingRestoreX;
                pendingRestoreX = -1;
                restoringScroll = true;
                scrollTo(tx, 0);
                restoringScroll = false;
            }
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            if (!restoringScroll && !wrapped && onScrollXChanged != null) {
                lastSavedScrollX = l;
                onScrollXChanged.accept(l);
            }
        }
    }
}
