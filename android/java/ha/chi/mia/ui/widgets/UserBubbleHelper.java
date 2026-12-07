package ha.chi.mia.ui.widgets;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import ha.chi.mia.ui.theme.NativeTheme;

/**
 * 用户气泡宽度、边距、内边距、圆角与布局更新辅助类（抽离自 ParagraphBinder，零 ui/chat/* 依赖）。
 */
public final class UserBubbleHelper {
    private UserBubbleHelper() {}

    /** 纯 JVM 可测用户气泡最大宽（Web 同步：容器宽 85%，封顶 maxCapPx / 680dp）。 */
    public static int computeUserBubbleMaxWidthPx(int containerWidthPx, int maxCapPx) {
        return Math.max(1, Math.min(maxCapPx, Math.round(containerWidthPx * 0.85f)));
    }

    /** 纯 JVM 可测边距变更重排守卫：仅当已布局且已挂载的视图真正发生边距变化时才触发 requestLayout。 */
    public static boolean shouldRequestLayoutOnMarginChange(boolean changed, boolean isLaidOut, boolean isAttached) {
        return changed && isLaidOut && isAttached;
    }

    public static boolean isRtl(View v) {
        return v != null && v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
    }

    public static void applyBackground(
        UserBubbleDrawable drawable,
        NativeTheme theme,
        boolean joinPrev,
        boolean joinNext
    ) {
        applyBackground(drawable, theme, joinPrev, joinNext, false);
    }

    public static void applyBackground(
        UserBubbleDrawable drawable,
        NativeTheme theme,
        boolean joinPrev,
        boolean joinNext,
        boolean rtl
    ) {
        float strokeWidthPx = theme.tokens.borderBubbleDp > 0f ? theme.dpF(theme.tokens.borderBubbleDp) : 0f;
        float cornerRadiusPx = theme.tokens.cornerBubbleDp > 0f ? theme.dpF(theme.tokens.cornerBubbleDp) : 0f;
        float tailCornerPx = theme.tokens.cornerBubbleDp > 0f ? theme.dpF(6f) : 0f;
        drawable.configure(
            theme.userBubble,
            theme.userBorder,
            strokeWidthPx,
            cornerRadiusPx,
            tailCornerPx,
            joinPrev,
            joinNext,
            rtl
        );
    }

    public static int userTextColor(NativeTheme theme) {
        return "shise".equals(theme.skin) ? theme.tokens.onPc : theme.fg;
    }

    public static float textSizeSpForParagraph(NativeTheme theme, String variant, int level) {
        if ("quote".equals(variant)) {
            return 14.0f * theme.fontScale;
        }
        if ("heading".equals(variant)) {
            float base = switch (level) {
                case 1 -> 19.0f;
                case 2 -> 17.5f;
                case 3 -> 16.0f;
                default -> 15.0f;
            };
            return base * theme.fontScale;
        }
        return theme.bodySp;
    }

    public static int markerColor(NativeTheme theme, String variant, String marker, boolean checked) {
        boolean isOrdered = marker != null && !marker.isEmpty()
            && marker.charAt(0) >= '0' && marker.charAt(0) <= '9';
        if ("zhuyue".equals(theme.skin) && ("task".equals(variant) || isOrdered)) {
            return theme.tokens.zyBlue;
        }
        return "task".equals(variant) && checked ? theme.tokens.okColor : theme.accent;
    }

    public static float quoteCornerPx(NativeTheme theme) {
        return theme.tokens.cornerCardDp <= 0f ? 0f : theme.dpF(8);
    }

    public static int resolveContainerWidthPx(View box, NativeTheme theme) {
        if (box.getParent() instanceof View pv && pv.getWidth() > 0) {
            return Math.max(1, pv.getWidth() - pv.getPaddingLeft() - pv.getPaddingRight());
        }
        return Math.min(box.getResources().getDisplayMetrics().widthPixels, theme.dp(860));
    }

    public static int computeMaxWidthPx(View box, NativeTheme theme) {
        return computeUserBubbleMaxWidthPx(resolveContainerWidthPx(box, theme), theme.dp(680));
    }

    public static int boxPadH(NativeTheme theme) {
        return theme.dp(14);
    }

    public static int innerPadH(NativeTheme theme) {
        return theme.dp(14);
    }

    public static int innerPadTop(NativeTheme theme, boolean joinPrev) {
        return !joinPrev ? theme.dp(10) : theme.dp(3);
    }

    public static int innerPadBottom(NativeTheme theme, boolean joinNext) {
        return !joinNext ? theme.dp(10) : theme.dp(3);
    }

    public static int marginTop(NativeTheme theme, boolean joinPrev) {
        return !joinPrev ? theme.dp(3) : 0;
    }

    public static int marginBottom(NativeTheme theme, boolean joinNext) {
        return !joinNext ? theme.dp(4) : 0;
    }

    public static void updateBubbleModeLayoutParams(LinearLayout bubble, View tv, boolean nextUserBubble) {
        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) bubble.getLayoutParams();
        ViewGroup.LayoutParams tlp = tv.getLayoutParams();
        if (nextUserBubble) {
            blp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
            blp.weight = 0f;
            tlp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        } else {
            blp.width = 0;
            blp.weight = 1f;
            tlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        }
        blp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
        tlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        bubble.setLayoutParams(blp);
        tv.setLayoutParams(tlp);
    }
}
