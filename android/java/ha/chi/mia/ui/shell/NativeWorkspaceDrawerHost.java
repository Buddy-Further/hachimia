package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.UiMotion;

/** 左栏的停靠与浮层容器。测量只摆容器，实际搬动抽屉延至下一次 UI 消息。 */
final class NativeWorkspaceDrawerHost {
    final FrameLayout dockedDrawerSlot;
    final FrameLayout overlayLayer;
    private final View scrimView;
    private final FrameLayout overlayDrawerSlot;
    private boolean overlayShown, placementSyncPending;

    NativeWorkspaceDrawerHost(Activity act, Runnable onCloseOverlay) {
        dockedDrawerSlot = new FrameLayout(act);
        overlayLayer = new FrameLayout(act);
        overlayLayer.setVisibility(View.GONE);
        scrimView = new View(act);
        scrimView.setOnClickListener(v -> onCloseOverlay.run());
        overlayLayer.addView(scrimView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayDrawerSlot = new FrameLayout(act);
        // Tapping unused panel space must not reach the scrim or chat behind it.
        overlayDrawerSlot.setClickable(true);
        overlayLayer.addView(overlayDrawerSlot, new FrameLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
    }

    void setOverlayWidth(int width) {
        ViewGroup.LayoutParams lp = overlayDrawerSlot.getLayoutParams();
        if (lp.width != width) { lp.width = width; overlayDrawerSlot.setLayoutParams(lp); }
    }

    boolean needsDrawerReparent(SessionDrawerView drawer, boolean docked, boolean overlay) {
        return docked ? drawer.getParent() != dockedDrawerSlot : overlay && drawer.getParent() != overlayDrawerSlot;
    }

    void schedulePlacementSync(View root, Runnable onSync) {
        if (placementSyncPending) return;
        placementSyncPending = true;
        root.post(() -> { placementSyncPending = false; onSync.run(); });
    }

    void syncDrawerPlacement(SessionDrawerView drawer, boolean docked, boolean overlay) {
        // GONE does not detach the view; a separate popup window would otherwise outlive its anchor.
        if ((!docked && !overlay) || !drawer.isShown()) drawer.dismissAccountActions();
        if (docked) syncParent(drawer, dockedDrawerSlot);
        else if (overlay) syncParent(drawer, overlayDrawerSlot);
        if (overlayShown == overlay) return;
        overlayShown = overlay;
        boolean rtl = overlayLayer.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        if (overlay) {
            overlayLayer.setVisibility(View.VISIBLE);
            UiMotion.drawerSlideIn(overlayDrawerSlot, scrimView, rtl);
        } else if (docked) {
            overlayDrawerSlot.animate().cancel();
            scrimView.animate().cancel();
            overlayLayer.setVisibility(View.GONE);
        } else {
            UiMotion.drawerSlideOut(overlayDrawerSlot, scrimView, rtl, () -> {
                if (!overlayShown) overlayLayer.setVisibility(View.GONE);
            });
        }
    }

    void applyTheme(NativeTheme theme) {
        scrimView.setBackgroundColor(theme.dark ? Color.argb(128, 0, 0, 0) : Color.argb(61, 0, 0, 0));
    }

    private static void syncParent(SessionDrawerView drawer, FrameLayout target) {
        if (drawer.getParent() == target) return;
        if (drawer.getParent() instanceof ViewGroup old) old.removeView(drawer);
        target.addView(drawer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }
}
