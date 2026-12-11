package ha.chi.mia.ui.shell;

import android.os.Handler;
import android.view.View;
import android.widget.FrameLayout;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.SurfaceCachePolicy;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.web.NativeWebSurfacePane;

import java.util.function.LongFunction;

/**
 * Manages one warm-standby NativeWebSurfacePane slot (center pages or settings overlay):
 * parks ready panes on close with idle auto-eviction and cleans up dead/stale instances.
 */
final class NativeSurfaceSlot {
    private final FrameLayout container;
    private final Handler idleHandler;
    private final Runnable idleEvict = this::evictIfStandby;
    private NativeWebSurfacePane pane;
    private boolean open;
    private long openGen, instanceId;

    NativeSurfaceSlot(FrameLayout container, Handler idleHandler) {
        this.container = container;
        this.idleHandler = idleHandler;
    }

    boolean isOpen() { return open && pane != null && !pane.isDestroyed(); }
    NativeWebSurfacePane pane() { return pane; }
    String currentPage() { return isOpen() ? pane.currentPage() : ""; }
    long currentOpenGen() { return openGen; }
    boolean isAliveOpen(long gen) { return isOpen() && openGen == gen; }
    boolean isCurrentInstance(long instId) { return pane != null && instanceId == instId; }
    boolean isActiveInstance(long instId) { return isCurrentInstance(instId) && open; }

    void evictIfStandby() {
        if (!open && pane != null) destroyNow();
    }

    void destroyNow() {
        idleHandler.removeCallbacks(idleEvict);
        NativeWebSurfacePane old = pane;
        pane = null;
        instanceId = 0;
        open = false;
        container.removeAllViews();
        container.setVisibility(View.GONE);
        if (old != null) old.destroy();
    }

    void openOrResume(
        NativeTheme theme, String page, String sub, String cat,
        boolean triggerIssue, boolean focusProfile, String sid, String cwd,
        LiveStatusModels.LiveSnapshot snap, int l, int t, int r, int b,
        LongFunction<NativeWebSurfacePane> factory, long nextInstanceId
    ) {
        idleHandler.removeCallbacks(idleEvict);
        if (isOpen()) {
            pane.navigate(page, sub, cat, triggerIssue, focusProfile, sid, cwd);
            return;
        }
        if (pane != null && pane.isReusableForCurrentLang()) {
            open = true;
            ++openGen;
            if (pane.getParent() != container) {
                container.removeAllViews();
                container.addView(pane, new FrameLayout.LayoutParams(-1, -1));
            }
            container.setVisibility(View.VISIBLE);
            pane.setSystemInsets(l, t, r, b);
            pane.resumeFromStandby(theme, page, sub, cat, triggerIssue, focusProfile, sid, cwd, snap);
        } else {
            destroyNow();
            open = true;
            ++openGen;
            instanceId = nextInstanceId;
            pane = factory.apply(nextInstanceId);
            pane.setSystemInsets(l, t, r, b);
            container.removeAllViews();
            container.addView(pane, new FrameLayout.LayoutParams(-1, -1));
            container.setVisibility(View.VISIBLE);
        }
    }

    /** Closes if open and returns the closed openGen (>=0), or -1 if already closed (cleaning any dead standby). */
    long closeOrPark(boolean hostDestroyed) {
        if (!open) {
            if (pane != null && pane.isDestroyed()) destroyNow();
            return -1L;
        }
        open = false;
        long closedGen = openGen++;
        container.setVisibility(View.GONE);
        if (!hostDestroyed && pane != null && pane.isReusableForCurrentLang()) {
            pane.enterStandby();
            idleHandler.removeCallbacks(idleEvict);
            idleHandler.postDelayed(idleEvict, SurfaceCachePolicy.STANDBY_IDLE_MS);
        } else {
            destroyNow();
        }
        return closedGen;
    }

    void applyTheme(NativeTheme next) {
        if (pane != null && !pane.isDestroyed()) pane.applyTheme(next);
    }

    void setInsets(int l, int t, int r, int b) {
        if (pane != null && !pane.isDestroyed()) pane.setSystemInsets(l, t, r, b);
    }
}
