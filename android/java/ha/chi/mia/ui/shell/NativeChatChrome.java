package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Paint;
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
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.IsolatedTextView;

/**
 * 原生聊天页外框 Chrome 视图（从 NativeChatView 拆分，≤ 450 行）：
 * - 封装 topBar、topDivider、悬浮顶部胶囊 bannerView、底部浮动胶囊 jumpBottomBtn 与 selectionBar；
 * - bannerView 悬浮在 listHost 顶部（Z 轴位于 RecyclerView 之上），切换显隐零 RecyclerView 视口高度跳动；
 * - renderChrome 做字段级去重，避免无关状态变化触发重复 setText / requestLayout。
 */
public final class NativeChatChrome {
    private final Activity act;
    private NativeTheme theme;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final BannerDebounce bannerDebounce = new BannerDebounce();

    private final LinearLayout topBar;
    private final View topDivider;
    private final NativeContextBarView contextBarView;
    private final TextView backBtn;
    private final IsolatedTextView titleView;
    private final IsolatedTextView subtitleView;
    private final TextView themeBtn;
    private final TextView reloadBtn;
    private final TextView bannerView;
    private final TextView jumpBottomBtn;
    private final LinearLayout selectionBar;
    private final TextView selCopyBtn;
    private final TextView selClearBtn;

    private Runnable onRetry;
    private ChatState lastChromeState;
    private long lastViewGen = -1L;
    private boolean destroyed;
    private final Runnable bannerTick = () -> {
        if (!destroyed && lastChromeState != null) applyBannerMode(lastChromeState);
    };
    private String lastTitle;
    private String lastSub;
    private String lastThemeLabel;
    private int lastBannerMode = -1;
    private String lastBannerText = "";
    private boolean lastBannerClickable;
    private String lastJumpLabel = "↓ 回到底部";

    NativeChatChrome(
        Activity act,
        NativeTheme theme,
        LinearLayout root,
        Runnable onBack,
        Runnable onCycleTheme,
        Runnable onReload,
        Runnable onRetry,
        Runnable onJumpBottom,
        Runnable onCopySelection,
        Runnable onClearSelection
    ) {
        this.act = act;
        this.theme = theme;
        this.onRetry = onRetry;

        topBar = new LinearLayout(act);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        backBtn = makePill("← 列表");
        backBtn.setOnClickListener(v -> { if (onBack != null) onBack.run(); });
        topBar.addView(backBtn);

        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcp.leftMargin = theme.dp(10);
        tcp.rightMargin = theme.dp(8);
        topBar.addView(titleCol, tcp);

        titleView = new IsolatedTextView(act);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleView.setTypeface(theme.bodyBoldTypeface);
        titleView.setIncludeFontPadding(false);
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        Paint.FontMetricsInt tfm = titleView.getPaint().getFontMetricsInt();
        int titleH = Math.max(1, tfm.bottom - tfm.top + Math.max(0, tfm.leading) + 2);
        titleCol.addView(titleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, titleH));

        subtitleView = new IsolatedTextView(act);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        subtitleView.setTypeface(theme.bodyTypeface);
        subtitleView.setIncludeFontPadding(false);
        subtitleView.setMaxLines(1);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        Paint.FontMetricsInt sfm = subtitleView.getPaint().getFontMetricsInt();
        int subH = Math.max(1, sfm.bottom - sfm.top + Math.max(0, sfm.leading) + 2);
        titleCol.addView(subtitleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, subH));

        lastThemeLabel = theme.presetLabel();
        themeBtn = makePill(lastThemeLabel);
        themeBtn.setOnClickListener(v -> { if (onCycleTheme != null) onCycleTheme.run(); });
        topBar.addView(themeBtn);

        reloadBtn = makePill("刷新");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = theme.dp(6);
        reloadBtn.setOnClickListener(v -> { if (onReload != null) onReload.run(); });
        topBar.addView(reloadBtn, rlp);

        topDivider = new View(act);
        root.addView(topDivider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1))));

        contextBarView = new NativeContextBarView(act, theme);
        root.addView(contextBarView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // RC-1：悬浮顶部提示胶囊（将在 attachOverlays 中挂载到 listHost 顶层，零 RecyclerView 视口高度跳动）
        bannerView = new TextView(act);
        bannerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bannerView.setTypeface(theme.bodyTypeface);
        bannerView.setGravity(Gravity.CENTER);
        bannerView.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        bannerView.setElevation(theme.dpF(3));
        bannerView.setVisibility(View.GONE);
        bannerView.setClickable(false);
        bannerView.setEnabled(false);
        bannerView.setOnClickListener(v -> { if (lastBannerClickable && this.onRetry != null) this.onRetry.run(); });

        jumpBottomBtn = makePill(lastJumpLabel);
        jumpBottomBtn.setVisibility(View.GONE);
        jumpBottomBtn.setElevation(theme.dpF(3));
        jumpBottomBtn.setOnClickListener(v -> { if (onJumpBottom != null) onJumpBottom.run(); });

        selectionBar = new LinearLayout(act);
        selectionBar.setOrientation(LinearLayout.HORIZONTAL);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(8));
        selectionBar.setElevation(theme.dpF(4));
        selectionBar.setVisibility(View.GONE);

        selCopyBtn = makePill("复制所选");
        selClearBtn = makePill("取消");
        selCopyBtn.setOnClickListener(v -> { if (onCopySelection != null) onCopySelection.run(); });
        selClearBtn.setOnClickListener(v -> { if (onClearSelection != null) onClearSelection.run(); });
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sclp.leftMargin = theme.dp(8);
        selectionBar.addView(selCopyBtn);
        selectionBar.addView(selClearBtn, sclp);
    }

    /** 将悬浮胶囊与底部浮动条挂入 listHost（必须在 recyclerView 添加之后调用以保证 Z 轴在最上方）。 */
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

    /** 纯 JVM 可测 viewGen 单调接收守卫（拒绝旧世代回写）。 */
    public static boolean shouldAcceptViewGen(long incomingGen, long lastGen) {
        return incomingGen >= lastGen;
    }

    /** 纯 JVM 可测阅读栏水平居中侧边距计算（与 860dp 阅读栏对齐）。 */
    public static int computeReadingSidePad(int usableWidthPx, int maxReadWidthPx) {
        if (usableWidthPx <= 0 || maxReadWidthPx <= 0 || usableWidthPx <= maxReadWidthPx) return 0;
        return (usableWidthPx - maxReadWidthPx) / 2;
    }

    /** 纯 JVM 可测回底悬浮按钮右边距（锚定 860dp 阅读栏右下角，不重复叠加 right inset）。 */
    public static int computeJumpBottomRightMarginPx(int insetRightPx, int sidePadPx, int gapPx) {
        return Math.max(0, insetRightPx) + Math.max(0, sidePadPx) + Math.max(0, gapPx);
    }

    void applyLayoutInsets(int sidePad, int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        topBar.setPadding(theme.dp(12) + nl, theme.dp(10) + nt, theme.dp(12) + nr, theme.dp(10));
        contextBarView.applyHorizontalInsets(nl, nr);
        if (jumpBottomBtn.getLayoutParams() instanceof FrameLayout.LayoutParams jlp) {
            int rm = computeJumpBottomRightMarginPx(nr, sidePad, theme.dp(16));
            int bm = theme.dp(18) + nb;
            if (jlp.rightMargin != rm || jlp.bottomMargin != bm) {
                jlp.rightMargin = rm;
                jlp.bottomMargin = bm;
                jumpBottomBtn.setLayoutParams(jlp);
            }
        }
        if (selectionBar.getLayoutParams() instanceof FrameLayout.LayoutParams slp) {
            int bm = theme.dp(18) + nb;
            if (slp.bottomMargin != bm) {
                slp.bottomMargin = bm;
                selectionBar.setLayoutParams(slp);
            }
        }
    }

    /** 纯 JVM 可测顶部提示胶囊原始状态解析（关会话空态抑制 MODE_EMPTY）。 */
    public static int resolveRawBannerMode(
        boolean hasError,
        boolean loadingOlder,
        boolean loadingInitial,
        boolean blocksEmpty,
        boolean closedSession
    ) {
        if (hasError) return BannerDebounce.MODE_ERROR;
        if (closedSession) return BannerDebounce.MODE_GONE;
        if (loadingOlder) return BannerDebounce.MODE_LOADING_OLDER;
        if (!loadingInitial && blocksEmpty) return BannerDebounce.MODE_EMPTY;
        return BannerDebounce.MODE_GONE;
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
        String nextTitle = closedSession ? "" : (s.title().isEmpty() ? "(无标题)" : s.title());
        if (!nextTitle.equals(lastTitle)) {
            lastTitle = nextTitle;
            titleView.setText(nextTitle);
        }

        String nextSub;
        if (closedSession) {
            nextSub = "";
        } else if (s.loadingInitial()) {
            nextSub = "正在加载原生聊天块…";
        } else if (s.liveStreaming()) {
            nextSub = "实时吐字中 · " + s.blocks().size() + " 块 · epoch " + s.schemaEpoch();
        } else {
            nextSub = (s.sseConnected() ? "已直连实时流" : "重连中…")
                + " · " + s.blocks().size() + " 块"
                + (s.hasMoreOlder() ? " · 上滑可翻更早历史" : " · 已到开头");
        }
        if (!nextSub.equals(lastSub)) {
            lastSub = nextSub;
            subtitleView.setText(nextSub);
        }

        applyBannerMode(s);
        setJumpBottomLatestMode(s.droppedFromBottom() > 0);
        contextBarView.render(s.contextUsage(), theme);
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
            hasError, s.loadingOlder(), s.loadingInitial(), s.blocks().isEmpty(), closedSession
        );

        BannerDebounce.Decision decision = bannerDebounce.update(rawMode, SystemClock.uptimeMillis());
        int visibleMode = decision.visibleMode();
        String bannerText = "";
        int bannerColor = theme.fgSub;
        boolean clickable = false;
        if (visibleMode == BannerDebounce.MODE_ERROR) {
            bannerText = errorText;
            bannerColor = theme.errColor;
            clickable = true;
        } else if (visibleMode == BannerDebounce.MODE_LOADING_OLDER) {
            bannerText = "正在加载更早历史…";
            bannerColor = theme.fgSub;
        } else if (visibleMode == BannerDebounce.MODE_EMPTY) {
            bannerText = "该会话暂无消息记录";
            bannerColor = theme.fgMuted;
        }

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
        String label = latestMode ? "↓ 回到最新" : "↓ 回到底部";
        if (!label.equals(lastJumpLabel)) { lastJumpLabel = label; jumpBottomBtn.setText(label); }
    }

    void setSelectionBarVisible(boolean visible) {
        int next = visible ? View.VISIBLE : View.GONE;
        if (selectionBar.getVisibility() != next) selectionBar.setVisibility(next);
    }

    void setThemeLabel(String label) {
        if (label != null && !label.equals(lastThemeLabel)) { lastThemeLabel = label; themeBtn.setText(label); }
    }

    void setBackLabel(String label) { if (label != null && !label.isEmpty()) backBtn.setText(label); }
    LinearLayout topBar() { return topBar; }
    NativeContextBarView contextBarView() { return contextBarView; }
    TextView jumpBottomBtn() { return jumpBottomBtn; }
    LinearLayout selectionBar() { return selectionBar; }

    void applyChromeTheme(NativeTheme nextTheme) {
        this.theme = nextTheme;
        topBar.setBackgroundColor(theme.surface);
        topDivider.setBackgroundColor(theme.divider);
        contextBarView.applyTheme(nextTheme);
        titleView.setTextColor(theme.fg);
        titleView.setTypeface(theme.bodyBoldTypeface);
        subtitleView.setTextColor(theme.fgSub);
        subtitleView.setTypeface(theme.bodyTypeface);
        bannerView.setTypeface(theme.bodyTypeface);

        GradientDrawable bbg = bannerView.getBackground() instanceof GradientDrawable cur
            ? cur : new GradientDrawable();
        bbg.setColor(theme.surfaceAlt);
        bbg.setCornerRadius(theme.dpF(16));
        bbg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        bannerView.setBackground(bbg);
        if (lastBannerMode == BannerDebounce.MODE_ERROR) bannerView.setTextColor(theme.errColor);
        else if (lastBannerMode == BannerDebounce.MODE_EMPTY) bannerView.setTextColor(theme.fgMuted);
        else bannerView.setTextColor(theme.fgSub);

        stylePill(backBtn, theme.accent);
        stylePill(themeBtn, theme.fgSub);
        stylePill(reloadBtn, theme.accent);
        stylePill(jumpBottomBtn, theme.accent);

        GradientDrawable sbg = selectionBar.getBackground() instanceof GradientDrawable cur
            ? cur : new GradientDrawable();
        sbg.setColor(theme.surface);
        sbg.setCornerRadius(theme.dpF(12));
        sbg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        selectionBar.setBackground(sbg);
        stylePill(selCopyBtn, theme.accent);
        stylePill(selClearBtn, theme.fgSub);
    }

    private TextView makePill(String label) {
        TextView tv = new TextView(act);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
        return tv;
    }

    private void stylePill(TextView tv, int fg) {
        tv.setTextColor(fg);
        tv.setTypeface(theme.bodyBoldTypeface);
        GradientDrawable bg = tv.getBackground() instanceof GradientDrawable cur
            ? cur : new GradientDrawable();
        bg.setColor(theme.surfaceAlt);
        bg.setCornerRadius(theme.dpF(9));
        bg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        tv.setBackground(bg);
    }
}
