package ha.chi.mia.ui.shell;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.SystemClock;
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
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;

/**
 * 顶栏右侧轻量内联展开工具条（#tb-tools）与回底按钮（#btn-bottom）封装（零暗罩、零弹窗）。
 */
final class ChatTopbarMenu {
    static final int JUMP_END_GAP_DP = 16;
    static final int JUMP_BOTTOM_MARGIN_DP = 14;

    private final LinearLayout toolsStrip;
    private final ImageView newBtn;
    private final ImageView themeBtn;
    private final ImageView usageBtn;
    private final ImageView infoBtn;
    private final ImageView reloadBtn;
    private final ImageView filesBtn;
    private final ImageView terminalBtn, workbenchBtn;
    private final ImageView moreBtn;
    private Runnable fileAction, terminalAction, workbenchAction;
    private boolean filesOpen;

    private NativeTheme theme;
    private boolean expanded;

    ChatTopbarMenu(
        Context ctx,
        NativeTheme theme,
        LinearLayout topBar,
        Runnable onNewChat,
        Runnable onOpenThemePicker,
        Runnable onOpenContextUsage,
        Runnable onOpenSessionInfo,
        Runnable onReload
    ) {
        this.theme = theme;

        toolsStrip = new LinearLayout(ctx);
        toolsStrip.setOrientation(LinearLayout.HORIZONTAL);
        toolsStrip.setGravity(Gravity.CENTER_VERTICAL);
        toolsStrip.setVisibility(View.GONE);
        topBar.addView(toolsStrip, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        newBtn = makeIconBtn(ctx, theme, "ic_plus", NativeTheme.t("新建会话"), 34, 34, 7, onNewChat);
        themeBtn = makeIconBtn(ctx, theme, "ic_sliders", NativeTheme.t("外观与排版"), 34, 34, 7, onOpenThemePicker);
        usageBtn = makeIconBtn(ctx, theme, "ic_tool_list", NativeTheme.t("上下文用量"), 34, 34, 7, onOpenContextUsage);
        infoBtn = makeIconBtn(ctx, theme, "ic_tool_read", NativeTheme.t("会话详情"), 34, 34, 7, onOpenSessionInfo);
        reloadBtn = makeIconBtn(ctx, theme, "ic_refresh", NativeTheme.t("重新加载"), 34, 34, 7, onReload);

        toolsStrip.addView(newBtn);
        toolsStrip.addView(themeBtn);
        toolsStrip.addView(usageBtn);
        toolsStrip.addView(infoBtn);
        toolsStrip.addView(reloadBtn);
        filesBtn = makeIconBtn(ctx, theme, "ic_folder", NativeTheme.t("浏览文件"), 34, 34, 7, () -> {
            setExpanded(false);
            if (fileAction != null) fileAction.run();
        });
        filesBtn.setVisibility(View.GONE);
        toolsStrip.addView(filesBtn);
        terminalBtn = makeIconBtn(ctx, theme, "ic_tool_shell", NativeTheme.t("终端"), 34, 34, 7, () -> {
            setExpanded(false);
            if (terminalAction != null) terminalAction.run();
        });
        terminalBtn.setVisibility(View.GONE);
        toolsStrip.addView(terminalBtn);
        workbenchBtn = makeIconBtn(ctx, theme, "ic_tool_list", NativeTheme.t("更多工具"), 34, 34, 7, () -> {
            setExpanded(false);
            if (workbenchAction != null) workbenchAction.run();
        });
        workbenchBtn.setTooltipText(NativeTheme.t("更多工具"));
        workbenchBtn.setVisibility(View.GONE);
        toolsStrip.addView(workbenchBtn);

        moreBtn = makeIconBtn(ctx, theme, "ic_more_horiz", NativeTheme.t("展开工具"), 36, 34, 7, () -> setExpanded(!expanded));
        topBar.addView(moreBtn);
        syncGap(ctx.getResources().getDisplayMetrics().widthPixels);
        syncMoreButtonVisual();
    }

    void syncGap(int widthPx) {
        if (theme == null) return;
        boolean compact = widthPx > 0 && widthPx <= theme.dp(420);
        int gapPx = theme.dp(compact ? 2 : 6);
        int moreW = theme.dp(compact ? 34 : 36);
        if (moreBtn.getLayoutParams() instanceof LinearLayout.LayoutParams mlp && mlp.width != moreW) {
            mlp.width = moreW;
            moreBtn.setLayoutParams(mlp);
        }
        setStartMargin(themeBtn, gapPx);
        setStartMargin(usageBtn, gapPx);
        setStartMargin(infoBtn, gapPx);
        setStartMargin(reloadBtn, gapPx);
        setStartMargin(filesBtn, gapPx);
        setStartMargin(terminalBtn, gapPx);
        setStartMargin(workbenchBtn, gapPx);
        setStartMargin(moreBtn, gapPx);
    }

    private static void setStartMargin(View v, int marginPx) {
        if (v != null && v.getLayoutParams() instanceof LinearLayout.LayoutParams lp
                && lp.getMarginStart() != marginPx) {
            lp.setMarginStart(marginPx);
            v.setLayoutParams(lp);
        }
    }

    void setFileAction(Runnable action) {
        fileAction = action;
        filesBtn.setVisibility(action != null ? View.VISIBLE : View.GONE);
    }

    void setTerminalAction(Runnable action) {
        terminalAction = action;
        terminalBtn.setVisibility(action != null ? View.VISIBLE : View.GONE);
    }

    void setToolMenuAction(Runnable action) {
        workbenchAction = action;
        workbenchBtn.setVisibility(action != null ? View.VISIBLE : View.GONE);
    }

    void setFilesOpen(boolean open) {
        if (filesOpen == open) return;
        filesOpen = open;
        filesBtn.setSelected(open);
        ThemeIcons.applyTo(filesBtn, "ic_folder", open ? theme.accent : theme.fgSub);
    }

    boolean isExpanded() { return expanded; }

    void setExpanded(boolean open) {
        if (this.expanded == open) return;
        this.expanded = open;
        toolsStrip.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) {
            boolean rtl = toolsStrip.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            var actions = new java.util.ArrayList<>(java.util.List.of(newBtn, themeBtn, usageBtn, infoBtn, reloadBtn));
            if (fileAction != null) actions.add(filesBtn);
            if (terminalAction != null) actions.add(terminalBtn);
            if (workbenchAction != null) actions.add(workbenchBtn);
            UiMotion.staggerRevealRow(actions.toArray(new View[0]), theme != null ? theme.dpF(12f) : 24f, rtl);
        }
        syncMoreButtonVisual();
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        ThemeIcons.applyTo(newBtn, "ic_plus", theme.fgSub);
        ThemeIcons.applyTo(themeBtn, "ic_sliders", theme.fgSub);
        ThemeIcons.applyTo(usageBtn, "ic_tool_list", theme.fgSub);
        ThemeIcons.applyTo(infoBtn, "ic_tool_read", theme.fgSub);
        ThemeIcons.applyTo(reloadBtn, "ic_refresh", theme.fgSub);
        ThemeIcons.applyTo(filesBtn, "ic_folder", filesOpen ? theme.accent : theme.fgSub);
        ThemeIcons.applyTo(terminalBtn, "ic_tool_shell", theme.fgSub);
        ThemeIcons.applyTo(workbenchBtn, "ic_tool_list", theme.fgSub);
        syncMoreButtonVisual();
    }

    private void syncMoreButtonVisual() {
        if (theme == null) return;
        if (expanded) {
            ThemeIcons.applyTo(moreBtn, "ic_chev_down", theme.fgSub);
            boolean rtl = moreBtn.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            UiMotion.rotateTo(moreBtn, rtl ? 90f : -90f, 180L);
            moreBtn.setContentDescription(NativeTheme.t("收起工具"));
        } else {
            ThemeIcons.applyTo(moreBtn, "ic_more_horiz", theme.fgSub);
            UiMotion.rotateTo(moreBtn, 0f, 160L);
            moreBtn.setContentDescription(NativeTheme.t("展开工具"));
        }
    }

    static ImageView makeIconBtn(
        Context ctx, NativeTheme theme, String icon, String desc,
        int wDp, int hDp, int padDp, Runnable onClick
    ) {
        ImageView iv = new ImageView(ctx);
        int pad = theme.dp(padDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(theme.dp(wDp), theme.dp(hDp)));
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

    static final class JumpBottomHelper {
        final FrameLayout button;
        private final ImageView icon;
        private final View badgeDot;
        private final GradientDrawable bg = new GradientDrawable();
        private final GradientDrawable dotBg = new GradientDrawable();
        private boolean lastLatest;

        JumpBottomHelper(Context ctx, NativeTheme theme, Runnable onJumpBottom) {
            button = new FrameLayout(ctx);
            button.setVisibility(View.GONE);
            button.setClickable(true);
            button.setFocusable(true);
            button.setStateListAnimator(null);
            button.setContentDescription(NativeTheme.t("回到底部"));
            button.setBackground(bg);
            button.setOnClickListener(v -> { if (onJumpBottom != null) onJumpBottom.run(); });

            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            button.addView(icon, new FrameLayout.LayoutParams(theme.dp(20), theme.dp(20), Gravity.CENTER));

            dotBg.setShape(GradientDrawable.OVAL);
            badgeDot = new View(ctx);
            badgeDot.setBackground(dotBg);
            badgeDot.setVisibility(View.GONE);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(theme.dp(9), theme.dp(9), Gravity.TOP | Gravity.END);
            dotLp.topMargin = theme.dp(2);
            dotLp.rightMargin = theme.dp(2);
            button.addView(badgeDot, dotLp);
        }

        void attachTo(FrameLayout host, NativeTheme theme) {
            int jSize = theme.dp(40);
            FrameLayout.LayoutParams jlp = new FrameLayout.LayoutParams(jSize, jSize, Gravity.BOTTOM | Gravity.END);
            jlp.setMargins(0, 0, theme.dp(JUMP_END_GAP_DP), theme.dp(JUMP_BOTTOM_MARGIN_DP));
            host.addView(button, jlp);
        }

        void setVisible(boolean visible) {
            UiMotion.fadeScaleVisible(button, visible);
        }

        void setLatestMode(boolean latestMode) {
            if (latestMode != lastLatest) {
                lastLatest = latestMode;
                badgeDot.setVisibility(latestMode ? View.VISIBLE : View.GONE);
                button.setContentDescription(NativeTheme.t(latestMode ? "回到最新" : "回到底部"));
            }
        }

        void applyMargins(int rightMarginPx, int bottomMarginPx, boolean inMeasure) {
            if (!(button.getLayoutParams() instanceof FrameLayout.LayoutParams jlp)) return;
            if (jlp.rightMargin != rightMarginPx || jlp.bottomMargin != bottomMarginPx) {
                jlp.rightMargin = rightMarginPx;
                jlp.bottomMargin = bottomMarginPx;
                if (!inMeasure) button.setLayoutParams(jlp);
            }
        }

        void applyTheme(NativeTheme theme) {
            SkinRules rules = theme.tokens.rules;
            ThemeDialogHelper.applyLightShadow(button, 0f,
                SkinVisuals.jumpBottomShadowColor(theme.dark));
            bg.setColor(theme.tokens.bg2);
            bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(20f)));
            int strokePx = theme.borderPx(rules.cardStrokeDp(1f));
            bg.setStroke(strokePx, rules.strokeColor(theme.tokens.border, theme.tokens));
            ThemeIcons.applyTo(icon, "ic_arrow_down", theme.fg);
            dotBg.setColor(theme.accent);
            dotBg.setStroke(Math.max(1, theme.dp(2)), theme.tokens.bg2);
        }
    }

    static final class BannerHelper {
        final TextView view;
        private final GradientDrawable bg = new GradientDrawable();
        private final BannerDebounce debounce = new BannerDebounce();
        private final Handler uiHandler;
        private final Runnable tick;
        private int lastMode = -1;
        private String lastText = "";
        private boolean lastClickable;

        BannerHelper(Context ctx, NativeTheme theme, Handler uiHandler, Runnable tick, Runnable onRetry) {
            this.uiHandler = uiHandler;
            this.tick = tick;
            view = new TextView(ctx);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            view.setTypeface(theme.uiTypeface);
            view.setIncludeFontPadding(false);
            view.setGravity(Gravity.CENTER);
            view.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
            view.setElevation(0f);
            view.setVisibility(View.GONE);
            view.setClickable(false);
            view.setEnabled(false);
            view.setBackground(bg);
            view.setOnClickListener(v -> { if (lastClickable && onRetry != null) onRetry.run(); });
        }

        void attachTo(FrameLayout host, NativeTheme theme) {
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            blp.topMargin = theme.dp(10);
            host.addView(view, blp);
        }

        void reset() {
            uiHandler.removeCallbacks(tick);
            debounce.reset();
        }

        void update(ChatState s, NativeTheme theme) {
            if (s == null) return;
            uiHandler.removeCallbacks(tick);
            boolean hasError = !s.error().isEmpty();
            String errorText = hasError ? ("加载失败：" + s.error() + "（点此重试）") : "";
            boolean closed = s.sessionId().isEmpty() && s.title().isEmpty();
            boolean welcome = theme.tokens.rules.isMinimal() && !theme.dark && s.isBlankNewConversation();
            int rawMode = NativeChatChrome.resolveRawBannerMode(
                hasError, s.loadingOlder(), s.loadingInitial(), s.blocks().isEmpty(), closed || welcome);

            BannerDebounce.Decision decision = debounce.update(rawMode, SystemClock.uptimeMillis());
            int visibleMode = decision.visibleMode();
            String bannerText = visibleMode == BannerDebounce.MODE_ERROR ? errorText
                : visibleMode == BannerDebounce.MODE_LOADING_OLDER ? "正在加载更早历史…"
                : visibleMode == BannerDebounce.MODE_EMPTY ? "该会话暂无消息记录" : "";
            int bannerColor = visibleMode == BannerDebounce.MODE_ERROR ? theme.errColor
                : visibleMode == BannerDebounce.MODE_EMPTY ? theme.fgMuted : theme.fgSub;
            boolean clickable = visibleMode == BannerDebounce.MODE_ERROR;

            if (visibleMode != lastMode || !bannerText.equals(lastText) || clickable != lastClickable) {
                lastMode = visibleMode;
                lastText = bannerText;
                lastClickable = clickable;
                view.setClickable(clickable);
                view.setEnabled(clickable);
                view.setVisibility(visibleMode == BannerDebounce.MODE_GONE ? View.GONE : View.VISIBLE);
                if (visibleMode != BannerDebounce.MODE_GONE) {
                    view.setText(bannerText);
                    view.setTextColor(bannerColor);
                }
            }
            if (decision.nextCheckDelayMs() >= 0L) uiHandler.postDelayed(tick, decision.nextCheckDelayMs());
        }

        void applyTheme(NativeTheme theme, int cardStroke, int strokeColor) {
            SkinRules rules = theme.tokens.rules;
            view.setElevation(0f);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            view.setTypeface(theme.uiTypeface);
            bg.setColor(theme.tokens.bg3);
            bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(16f)));
            bg.setStroke(cardStroke, strokeColor);
            view.setTextColor(lastMode == BannerDebounce.MODE_ERROR ? theme.errColor
                : lastMode == BannerDebounce.MODE_EMPTY ? theme.fgMuted : theme.fgSub);
        }
    }
}
