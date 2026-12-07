package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.IsolatedTextView;

/**
 * 原生聊天页外框 Chrome 视图（≤ 450 行）：
 * - 无框顶栏（ic_menu / ic_plus / ic_more_horiz）、1 行可读副标题与 #ctxbar；
 * - 悬浮顶部胶囊 bannerView、底部浮动胶囊 jumpBottomBtn 与 selectionBar。
 */
public final class NativeChatChrome {
    private final Activity act;
    private NativeTheme theme;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final BannerDebounce bannerDebounce = new BannerDebounce();

    private final LinearLayout topBar;
    private final FrameLayout topDivider;
    private final View topLine;
    private final View topAccentBar;
    private final NativeContextBarView contextBarView;
    private final ImageView menuBtn;
    private final IsolatedTextView titleView;
    private final IsolatedTextView subtitleView;
    private final ImageView newChatBtn;
    private final ImageView moreBtn;
    private final TextView bannerView;
    private final LinearLayout jumpBottomBtn;
    private final ImageView jumpIcon;
    private final TextView jumpLabel;
    private final LinearLayout selectionBar;
    private final ImageView selCopyBtn;
    private final ImageView selClearBtn;

    private final GradientDrawable bannerBg = new GradientDrawable();
    private final GradientDrawable jumpBg = new GradientDrawable();
    private final GradientDrawable selBg = new GradientDrawable();

    private Runnable onRetry;
    private ChatState lastChromeState;
    private long lastViewGen = -1L;
    private boolean destroyed;
    private boolean hasPendingPerm;
    private final Runnable bannerTick = () -> {
        if (!destroyed && lastChromeState != null) applyBannerMode(lastChromeState);
    };
    private String lastTitle, lastSub;
    private int lastSubColor;
    private int lastBannerMode = -1;
    private String lastBannerText = "";
    private boolean lastBannerClickable;
    private boolean lastJumpLatest;
    private int lastTopInset;

    NativeChatChrome(
        Activity act, NativeTheme theme, LinearLayout root,
        Runnable onBack, Runnable onNewChat, Runnable onOpenThemePicker,
        Runnable onOpenContextUsage, Runnable onOpenSessionInfo, Runnable onReload,
        Runnable onRetry, Runnable onJumpBottom, Runnable onCopySelection, Runnable onClearSelection
    ) {
        this.act = act;
        this.theme = theme;
        this.onRetry = onRetry;

        topBar = new LinearLayout(act);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(theme.dp(8), 0, theme.dp(8), 0);
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(52)));

        menuBtn = makeIconBtn("ic_menu", NativeTheme.t("打开菜单"), 44, 10, onBack);
        topBar.addView(menuBtn);

        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcp.leftMargin = theme.dp(6);
        tcp.rightMargin = theme.dp(4);
        topBar.addView(titleCol, tcp);

        titleView = makeHeaderLine(15.5f, theme.bodyBoldTypeface, titleCol);
        subtitleView = makeHeaderLine(11.5f, theme.bodyTypeface, titleCol);

        newChatBtn = makeIconBtn("ic_plus", NativeTheme.t("新建对话"), 44, 10, onNewChat);
        topBar.addView(newChatBtn);
        moreBtn = makeIconBtn("ic_more_horiz", NativeTheme.t("更多操作"), 44, 10, null);
        moreBtn.setOnClickListener(v -> NativeDetailDialogs.showChatMoreMenu(
            this.act, this.theme, v, onOpenThemePicker, onOpenContextUsage, onOpenSessionInfo, onReload));
        topBar.addView(moreBtn);

        topDivider = new FrameLayout(act);
        topLine = new View(act);
        topDivider.addView(topLine, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1)), Gravity.BOTTOM));
        topAccentBar = new View(act);
        topDivider.addView(topAccentBar, new FrameLayout.LayoutParams(
            theme.dp(120), theme.dp(6), Gravity.BOTTOM | Gravity.END));
        root.addView(topDivider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contextBarView = new NativeContextBarView(act, theme);
        root.addView(contextBarView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bannerView = new TextView(act);
        bannerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bannerView.setTypeface(theme.bodyTypeface);
        bannerView.setGravity(Gravity.CENTER);
        bannerView.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        bannerView.setElevation(theme.dpF(3));
        bannerView.setVisibility(View.GONE);
        bannerView.setClickable(false);
        bannerView.setEnabled(false);
        bannerView.setBackground(bannerBg);
        bannerView.setOnClickListener(v -> { if (lastBannerClickable && this.onRetry != null) this.onRetry.run(); });

        jumpBottomBtn = new LinearLayout(act);
        jumpBottomBtn.setOrientation(LinearLayout.HORIZONTAL);
        jumpBottomBtn.setGravity(Gravity.CENTER_VERTICAL);
        jumpBottomBtn.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(8));
        jumpBottomBtn.setElevation(theme.dpF(3));
        jumpBottomBtn.setVisibility(View.GONE);
        jumpBottomBtn.setClickable(true);
        jumpBottomBtn.setFocusable(true);
        jumpBottomBtn.setStateListAnimator(null);
        jumpBottomBtn.setBackground(jumpBg);
        jumpBottomBtn.setOnClickListener(v -> { if (onJumpBottom != null) onJumpBottom.run(); });

        jumpIcon = new ImageView(act);
        jumpIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        jumpBottomBtn.addView(jumpIcon, new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16)));

        jumpLabel = new TextView(act);
        jumpLabel.setText(NativeTheme.t("回到底部"));
        jumpLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        jumpLabel.setIncludeFontPadding(false);
        LinearLayout.LayoutParams jlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jlp.leftMargin = theme.dp(4);
        jumpBottomBtn.addView(jumpLabel, jlp);

        selectionBar = new LinearLayout(act);
        selectionBar.setOrientation(LinearLayout.HORIZONTAL);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
        selectionBar.setElevation(theme.dpF(4));
        selectionBar.setVisibility(View.GONE);
        selectionBar.setBackground(selBg);

        selCopyBtn = makeIconBtn("ic_copy", NativeTheme.t("复制"), 36, 8, onCopySelection);
        selClearBtn = makeIconBtn("ic_close", NativeTheme.t("取消"), 36, 8, onClearSelection);
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(theme.dp(36), theme.dp(36));
        sclp.leftMargin = theme.dp(6);
        selectionBar.addView(selCopyBtn);
        selectionBar.addView(selClearBtn, sclp);
    }

    private IsolatedTextView makeHeaderLine(float sp, Typeface tf, LinearLayout parent) {
        IsolatedTextView tv = new IsolatedTextView(act);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(tf);
        tv.setIncludeFontPadding(false);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        Paint.FontMetricsInt fm = tv.getPaint().getFontMetricsInt();
        int h = Math.max(1, fm.bottom - fm.top + Math.max(0, fm.leading) + 2);
        parent.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        return tv;
    }

    private ImageView makeIconBtn(String icon, String desc, int szDp, int padDp, Runnable onClick) {
        ImageView iv = new ImageView(act);
        int sz = theme.dp(szDp);
        int pad = theme.dp(padDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        iv.setPadding(pad, pad, pad, pad);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(desc);
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setStateListAnimator(null);
        ThemeIcons.applyTo(iv, icon, theme.fgSub);
        iv.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return iv;
    }

    void attachOverlays(FrameLayout listHost) {
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        blp.topMargin = theme.dp(10);
        listHost.addView(bannerView, blp);

        FrameLayout.LayoutParams jlp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        jlp.setMargins(0, 0, theme.dp(16), theme.dp(18));
        listHost.addView(jumpBottomBtn, jlp);

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        slp.bottomMargin = theme.dp(18);
        listHost.addView(selectionBar, slp);
    }

    public static boolean shouldAcceptViewGen(long incomingGen, long lastGen) { return incomingGen >= lastGen; }

    public static int computeReadingSidePad(int usableWidthPx, int maxReadWidthPx) {
        if (usableWidthPx <= 0 || maxReadWidthPx <= 0 || usableWidthPx <= maxReadWidthPx) return 0;
        return (usableWidthPx - maxReadWidthPx) / 2;
    }

    public static int computeJumpBottomRightMarginPx(int insetRightPx, int sidePadPx, int gapPx) {
        return Math.max(0, insetRightPx) + Math.max(0, sidePadPx) + Math.max(0, gapPx);
    }

    void applyLayoutInsets(int sidePad, int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        lastTopInset = nt;
        topBar.setPadding(theme.dp(8) + nl, nt, theme.dp(8) + nr, 0);
        ViewGroup.LayoutParams tlp = topBar.getLayoutParams();
        int targetH = theme.dp(52) + nt;
        if (tlp != null && tlp.height != targetH) { tlp.height = targetH; topBar.setLayoutParams(tlp); }
        contextBarView.applyHorizontalInsets(nl, nr);
        if (jumpBottomBtn.getLayoutParams() instanceof FrameLayout.LayoutParams jlp) {
            int rm = computeJumpBottomRightMarginPx(nr, sidePad, theme.dp(16)), bm = theme.dp(18) + nb;
            if (jlp.rightMargin != rm || jlp.bottomMargin != bm) { jlp.rightMargin = rm; jlp.bottomMargin = bm; jumpBottomBtn.setLayoutParams(jlp); }
        }
        if (selectionBar.getLayoutParams() instanceof FrameLayout.LayoutParams slp) {
            int bm = theme.dp(18) + nb;
            if (slp.bottomMargin != bm) { slp.bottomMargin = bm; selectionBar.setLayoutParams(slp); }
        }
    }

    public static int resolveRawBannerMode(
        boolean hasError, boolean loadingOlder, boolean loadingInitial, boolean blocksEmpty, boolean closedSession
    ) {
        if (hasError) return BannerDebounce.MODE_ERROR;
        if (closedSession) return BannerDebounce.MODE_GONE;
        if (loadingOlder) return BannerDebounce.MODE_LOADING_OLDER;
        if (!loadingInitial && blocksEmpty) return BannerDebounce.MODE_EMPTY;
        return BannerDebounce.MODE_GONE;
    }

    void setHasPendingPerm(boolean pending) {
        if (this.hasPendingPerm == pending) return;
        this.hasPendingPerm = pending;
        if (!destroyed && lastChromeState != null) syncSubtitle(lastChromeState);
    }

    void renderChrome(ChatState s) {
        if (destroyed || s == null) return;
        if (!shouldAcceptViewGen(s.viewGen(), lastViewGen)) return;
        if (s.viewGen() > lastViewGen) {
            lastViewGen = s.viewGen();
            resetBannerDebounce();
        }
        lastChromeState = s;

        boolean closedSession = s.sessionId().isEmpty() && s.title().isEmpty();
        String nextTitle = closedSession ? "" : (s.title().isEmpty() ? NativeTheme.t("(无标题)") : s.title());
        if (!nextTitle.equals(lastTitle)) {
            lastTitle = nextTitle;
            titleView.setText(nextTitle);
        }
        syncSubtitle(s);
        applyBannerMode(s);
        setJumpBottomLatestMode(s.droppedFromBottom() > 0);
        contextBarView.render(s.contextUsage(), theme);
    }

    private void syncSubtitle(ChatState s) {
        boolean closed = s.sessionId().isEmpty() && s.title().isEmpty();
        String nextSub = closed ? ""
            : s.loadingInitial() ? NativeTheme.t("加载中…")
            : hasPendingPerm ? NativeTheme.t("等待确认")
            : s.liveStreaming() ? NativeTheme.t("生成中…")
            : s.sseConnected() ? NativeTheme.t("就绪")
            : NativeTheme.t("连接中…");
        int nextColor = (closed || s.loadingInitial()) ? theme.fgSub
            : hasPendingPerm ? theme.warnColor
            : s.liveStreaming() ? theme.accent
            : (s.sseConnected() ? theme.fgSub : theme.fgMuted);
        if (!nextSub.equals(lastSub)) { lastSub = nextSub; subtitleView.setText(nextSub); }
        if (nextColor != lastSubColor) { lastSubColor = nextColor; subtitleView.setTextColor(nextColor); }
    }

    void resetBannerDebounce() {
        uiHandler.removeCallbacks(bannerTick);
        bannerDebounce.reset();
        lastChromeState = null;
    }

    void destroy() {
        destroyed = true;
        uiHandler.removeCallbacks(bannerTick);
        lastChromeState = null;
    }

    private void applyBannerMode(ChatState s) {
        if (destroyed || s == null) return;
        uiHandler.removeCallbacks(bannerTick);
        boolean hasError = !s.error().isEmpty();
        String errorText = hasError ? ("加载失败：" + s.error() + "（点此重试）") : "";
        boolean closedSession = s.sessionId().isEmpty() && s.title().isEmpty();
        int rawMode = resolveRawBannerMode(
            hasError, s.loadingOlder(), s.loadingInitial(), s.blocks().isEmpty(), closedSession);

        BannerDebounce.Decision decision = bannerDebounce.update(rawMode, SystemClock.uptimeMillis());
        int visibleMode = decision.visibleMode();
        String bannerText = visibleMode == BannerDebounce.MODE_ERROR ? errorText
            : visibleMode == BannerDebounce.MODE_LOADING_OLDER ? "正在加载更早历史…"
            : visibleMode == BannerDebounce.MODE_EMPTY ? "该会话暂无消息记录" : "";
        int bannerColor = visibleMode == BannerDebounce.MODE_ERROR ? theme.errColor
            : visibleMode == BannerDebounce.MODE_EMPTY ? theme.fgMuted : theme.fgSub;
        boolean clickable = visibleMode == BannerDebounce.MODE_ERROR;

        if (visibleMode != lastBannerMode || !bannerText.equals(lastBannerText) || clickable != lastBannerClickable) {
            lastBannerMode = visibleMode;
            lastBannerText = bannerText;
            lastBannerClickable = clickable;
            bannerView.setClickable(clickable);
            bannerView.setEnabled(clickable);
            if (visibleMode == BannerDebounce.MODE_GONE) {
                bannerView.setVisibility(View.GONE);
            } else {
                bannerView.setText(bannerText);
                bannerView.setTextColor(bannerColor);
                bannerView.setVisibility(View.VISIBLE);
            }
        }
        if (decision.nextCheckDelayMs() >= 0L) {
            uiHandler.postDelayed(bannerTick, decision.nextCheckDelayMs());
        }
    }

    void setJumpBottomVisible(boolean visible) {
        int next = visible ? View.VISIBLE : View.GONE;
        if (jumpBottomBtn.getVisibility() != next) jumpBottomBtn.setVisibility(next);
    }

    void setJumpBottomLatestMode(boolean latestMode) {
        if (latestMode != lastJumpLatest) {
            lastJumpLatest = latestMode;
            jumpLabel.setText(NativeTheme.t(latestMode ? "回到最新" : "回到底部"));
        }
    }

    void setSelectionBarVisible(boolean visible) {
        int next = visible ? View.VISIBLE : View.GONE;
        if (selectionBar.getVisibility() != next) selectionBar.setVisibility(next);
    }

    LinearLayout topBar() { return topBar; }
    NativeContextBarView contextBarView() { return contextBarView; }
    View jumpBottomBtn() { return jumpBottomBtn; }
    LinearLayout selectionBar() { return selectionBar; }

    void applyChromeTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        topBar.setBackgroundColor(theme.bg);
        ViewGroup.LayoutParams tlp = topBar.getLayoutParams();
        int targetH = theme.dp(52) + lastTopInset;
        if (tlp != null && tlp.height != targetH) { tlp.height = targetH; topBar.setLayoutParams(tlp); }

        boolean gc = "goucheng".equals(theme.skin);
        if (!theme.tokens.hasHairline) {
            topDivider.setVisibility(View.GONE);
        } else {
            topDivider.setVisibility(View.VISIBLE);
            int lineH = gc ? theme.dp(2) : Math.max(1, Math.round(theme.dpF(0.5f)));
            ViewGroup.LayoutParams llp = topLine.getLayoutParams();
            if (llp != null && llp.height != lineH) { llp.height = lineH; topLine.setLayoutParams(llp); }
            topLine.setBackgroundColor(gc ? theme.fg : theme.tokens.borderSubtle);
            topAccentBar.setVisibility(gc ? View.VISIBLE : View.GONE);
            topAccentBar.setBackgroundColor(theme.accent);
        }

        contextBarView.applyTheme(nextTheme);
        titleView.setTextColor(theme.fg);
        titleView.setTypeface(theme.bodyBoldTypeface);
        subtitleView.setTypeface(theme.bodyTypeface);
        if (lastChromeState != null) syncSubtitle(lastChromeState);
        else subtitleView.setTextColor(theme.fgSub);

        ThemeIcons.applyTo(menuBtn, "ic_menu", theme.fgSub);
        ThemeIcons.applyTo(newChatBtn, "ic_plus", theme.fgSub);
        ThemeIcons.applyTo(moreBtn, "ic_more_horiz", theme.fgSub);

        int cardStroke = theme.tokens.borderCardDp > 0f
            ? Math.max(1, Math.round(theme.dpF(theme.tokens.borderCardDp))) : 0;
        int strokeColor = gc ? theme.fg : theme.tokens.borderSubtle;

        bannerView.setTypeface(theme.bodyTypeface);
        bannerBg.setColor(theme.tokens.bg3);
        bannerBg.setCornerRadius(theme.tokens.cornerCardDp <= 0f ? 0f : theme.dpF(16f));
        bannerBg.setStroke(cardStroke, strokeColor);
        if (lastBannerMode == BannerDebounce.MODE_ERROR) bannerView.setTextColor(theme.errColor);
        else if (lastBannerMode == BannerDebounce.MODE_EMPTY) bannerView.setTextColor(theme.fgMuted);
        else bannerView.setTextColor(theme.fgSub);

        int jumpStroke = theme.tokens.hasHairline
            ? (gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : Math.max(1, Math.round(theme.dpF(0.5f)))) : 0;
        jumpBg.setColor(theme.tokens.bg3);
        jumpBg.setCornerRadius(theme.tokens.cornerChipDp <= 0f ? 0f : theme.dpF(20f));
        jumpBg.setStroke(jumpStroke, strokeColor);
        ThemeIcons.applyTo(jumpIcon, "ic_chev_down", theme.accent);
        jumpLabel.setTextColor(theme.accent);
        jumpLabel.setTypeface(theme.bodyBoldTypeface);

        selBg.setColor(gc ? theme.tokens.bg2 : theme.tokens.bg3);
        selBg.setCornerRadius(theme.tokens.cornerBubbleDp <= 0f ? 0f : theme.dpF(22f));
        selBg.setStroke(cardStroke, strokeColor);
        ThemeIcons.applyTo(selCopyBtn, "ic_copy", theme.accent);
        ThemeIcons.applyTo(selClearBtn, "ic_close", theme.fgSub);
    }
}
