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

    /** 纯 JVM 可测用户气泡最大宽（Wave 0 保持容器宽 78%，封顶 maxCapPx）。 */
    public static int computeUserBubbleMaxWidthPx(int containerWidthPx, int maxCapPx) {
        return Math.max(1, Math.min(maxCapPx, Math.round(containerWidthPx * 0.78f)));
    }

    /** 纯 JVM 可测边距变更重排守卫：仅当已布局且已挂载的视图真正发生边距变化时才触发 requestLayout。 */
    public static boolean shouldRequestLayoutOnMarginChange(boolean changed, boolean isLaidOut, boolean isAttached) {
        return changed && isLaidOut && isAttached;
    }

    public static void applyBackground(
        UserBubbleDrawable drawable,
        NativeTheme theme,
        boolean joinPrev,
        boolean joinNext
    ) {
        drawable.configure(
            theme.userBubble,
            theme.userBorder,
            Math.max(1, theme.dp(1)),
            theme.dpF(12),
            joinPrev,
            joinNext
        );
    }

    public static int resolveContainerWidthPx(View box, NativeTheme theme) {
        if (box.getParent() instanceof View pv && pv.getWidth() > 0) {
            return Math.max(1, pv.getWidth() - pv.getPaddingLeft() - pv.getPaddingRight());
        }
        return Math.min(box.getResources().getDisplayMetrics().widthPixels, theme.dp(860));
    }

    public static int computeMaxWidthPx(View box, NativeTheme theme) {
        return computeUserBubbleMaxWidthPx(resolveContainerWidthPx(box, theme), theme.dp(600));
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
