package ha.chi.mia.ui.shell;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Wrap-content controls with logical direction and no horizontal scrolling or clipped translations. */
final class NativeSettingsFlow extends ViewGroup {
    private final boolean endAligned;
    private int gap;

    NativeSettingsFlow(Context context, boolean endAligned) {
        super(context);
        this.endAligned = endAligned;
        setClipChildren(false);
        setClipToPadding(false);
    }

    void setGap(int gap) { this.gap = gap; requestLayout(); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int limit = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE / 4
            : Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
        int used = 0, rowHeight = 0, maxUsed = 0, height = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            var lp = child.getLayoutParams();
            int width = lp.width >= 0 ? MeasureSpec.makeMeasureSpec(Math.min(lp.width, limit), MeasureSpec.EXACTLY)
                : MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
            int childHeight = lp.height >= 0 ? MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            child.measure(width, childHeight);
            int w = child.getMeasuredWidth();
            if (used != 0 && used + gap + w > limit) {
                maxUsed = Math.max(maxUsed, used);
                height += rowHeight + gap;
                used = rowHeight = 0;
            }
            used += (used == 0 ? 0 : gap) + w;
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
        }
        setMeasuredDimension(resolveSize(Math.max(used, maxUsed) + getPaddingLeft() + getPaddingRight(), widthSpec),
            resolveSize(height + rowHeight + getPaddingTop() + getPaddingBottom(), heightSpec));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int limit = Math.max(0, r - l - getPaddingLeft() - getPaddingRight());
        int y = getPaddingTop(), first = 0, used = 0, rowHeight = 0;
        for (int i = 0; i <= getChildCount(); i++) {
            View child = i == getChildCount() ? null : getChildAt(i);
            if (child != null && child.getVisibility() == GONE) continue;
            int w = child == null ? 0 : child.getMeasuredWidth();
            if (child == null || (used != 0 && used + gap + w > limit)) {
                place(first, i, endAligned ? limit - used : 0, y, rowHeight, limit);
                first = i;
                y += rowHeight + gap;
                used = rowHeight = 0;
            }
            if (child != null) {
                used += (used == 0 ? 0 : gap) + w;
                rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
            }
        }
    }

    private void place(int from, int until, int start, int y, int height, int width) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        for (int i = from; i < until; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int w = child.getMeasuredWidth(), h = child.getMeasuredHeight();
            int x = getPaddingLeft() + (rtl ? width - start - w : start);
            int top = y + (height - h) / 2;
            child.layout(x, top, x + w, top + h);
            start += w + gap;
        }
    }
}
