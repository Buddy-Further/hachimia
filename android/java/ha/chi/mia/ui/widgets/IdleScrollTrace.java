package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.widget.HorizontalScrollView;

/** Optional request-side diagnostics for the code block's horizontal scroll view. */
public final class IdleScrollTrace {
    private IdleScrollTrace() {}

    /**
     * Called on the original stack, on the thread making the call. Events describe API calls,
     * not distinct frames: requests can nest, coalesce, or never draw. Do not mutate or retain
     * the view. The sink can inspect the caller stack here to attribute scheduling requests.
     */
    public interface Sink {
        void onScrollEvent(View view, String event);
    }

    private static volatile Sink sink;

    /** One process-wide observer. The caller filters its window and clears the sink in finally. */
    public static void setSink(Sink observer) { sink = observer; }

    private static void emit(View view, String event) {
        Sink observer = sink;
        if (observer != null) {
            try { observer.onScrollEvent(view, event); }
            catch (RuntimeException ignored) { /* Diagnostics must not interrupt scrolling. */ }
        }
    }

    // Observe requests on their original stack, not in a posted callback or at frame delivery.
    // An invalidate from onDrawScrollBars is evidence of a scrollbar redraw request; a draw
    // or a visible thumb by itself is not. Android exposes no overridable scrollbar draw hook.
    static class TracedHorizontalScrollView extends HorizontalScrollView {
        TracedHorizontalScrollView(Context context) { super(context); }

        // Same code viewport settings, applied once at its original initialization point.
        final void configureCodeViewport() {
            setHorizontalScrollBarEnabled(true);
            setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
            setScrollbarFadingEnabled(true);
            setHorizontalFadingEdgeEnabled(false);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            setClipToPadding(false);
        }

        @Override public void postInvalidateOnAnimation() {
            emit(this, "postInvalidateOnAnimation");
            super.postInvalidateOnAnimation();
        }

        @Override public void postInvalidateOnAnimation(int l, int t, int r, int b) {
            emit(this, "postInvalidateOnAnimationRect");
            super.postInvalidateOnAnimation(l, t, r, b);
        }

        @Override public void postInvalidateDelayed(long delay) {
            emit(this, "postInvalidateDelayed");
            super.postInvalidateDelayed(delay);
        }

        @Override public void postInvalidateDelayed(long delay, int l, int t, int r, int b) {
            emit(this, "postInvalidateDelayedRect");
            super.postInvalidateDelayed(delay, l, t, r, b);
        }

        @Override public void invalidate() {
            emit(this, "invalidate");
            super.invalidate();
        }

        @Override public void invalidate(Rect dirty) {
            emit(this, "invalidateRect");
            super.invalidate(dirty);
        }

        @Override public void invalidate(int l, int t, int r, int b) {
            emit(this, "invalidateRect");
            super.invalidate(l, t, r, b);
        }

        @Override protected boolean awakenScrollBars(int delay, boolean invalidate) {
            boolean awakened = super.awakenScrollBars(delay, invalidate);
            if (awakened) emit(this, "awakenScrollBars");
            return awakened;
        }

        @Override public void fling(int velocityX) {
            emit(this, "fling");
            super.fling(velocityX);
        }

        @Override protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            if (l != oldl) emit(this, "onScrollChangedX");
        }
    }
}
