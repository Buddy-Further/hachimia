package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Color;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.UiMotion;

/**
 * 抽屉停靠/浮层容器、拖拽分隔条手势、遮罩与重排调度宿主（抽离自 NativeWorkspaceShell）。
 */
final class NativeWorkspaceDrawerHost {
    interface SplitterHost {
        boolean isWideAndDockedOpen();
        NativeTheme theme();
        int drawerWidthDp();
        void onDoubleTapResetWidth();
        void onDragDrawerWidth(int candidateDp);
        void onCommitDrawerWidth();
    }

    static final int SPLIT_HIT_DP = 10;

    final FrameLayout dockedDrawerSlot;
    final View drawerDivider;
    final FrameLayout splitterHandle;
    final View splitterHighlight;
    final FrameLayout overlayLayer;
    final View scrimView;
    final FrameLayout overlayDrawerSlot;

    private boolean placementSyncPending, splitterDragging;
    private float dragStartX;
    private int dragStartWidthPx;

    NativeWorkspaceDrawerHost(Activity act, NativeTheme theme, int drawerWidthDp) {
        dockedDrawerSlot = new FrameLayout(act);
        drawerDivider = new View(act);
        splitterHandle = new FrameLayout(act);
        splitterHighlight = new View(act);
        splitterHighlight.setVisibility(View.GONE);
        splitterHandle.addView(splitterHighlight, new FrameLayout.LayoutParams(
            Math.max(2, theme.dp(2)), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL));

        overlayLayer = new FrameLayout(act);
        overlayLayer.setVisibility(View.GONE);
        scrimView = new View(act);
        overlayLayer.addView(scrimView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlayDrawerSlot = new FrameLayout(act);
        overlayDrawerSlot.setElevation(0f);
        overlayLayer.addView(overlayDrawerSlot, new FrameLayout.LayoutParams(
            theme.dp(drawerWidthDp), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
    }

    void attachDockedChrome(LinearLayout mainRow, NativeTheme theme, int drawerWidthDp) {
        mainRow.addView(dockedDrawerSlot, new LinearLayout.LayoutParams(
            theme.dp(drawerWidthDp), ViewGroup.LayoutParams.MATCH_PARENT));
        mainRow.addView(drawerDivider, new LinearLayout.LayoutParams(
            theme.borderPx(1f), ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void attachOverlays(FrameLayout root, Activity act, NativeTheme theme,
                        Runnable onCloseOverlay, SplitterHost splitterHost) {
        root.addView(splitterHandle, new FrameLayout.LayoutParams(
            theme.dp(SPLIT_HIT_DP), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START));
        installSplitterGesture(act, root, splitterHost);
        scrimView.setOnClickListener(v -> onCloseOverlay.run());
        root.addView(overlayLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void installSplitterGesture(Activity act, FrameLayout root, SplitterHost host) {
        GestureDetector detector = new GestureDetector(act, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) { host.onDoubleTapResetWidth(); return true; }
        });
        splitterHandle.setOnTouchListener((v, ev) -> {
            if (!host.isWideAndDockedOpen()) return false;
            detector.onTouchEvent(ev);
            int action = ev.getActionMasked();
            NativeTheme t = host.theme();
            if (action == MotionEvent.ACTION_DOWN) {
                splitterDragging = true;
                dragStartX = ev.getRawX();
                dragStartWidthPx = dockedDrawerSlot.getWidth() > 0 ? dockedDrawerSlot.getWidth() : t.dp(host.drawerWidthDp());
                splitterHighlight.setVisibility(View.VISIBLE);
                if (root.getParent() != null) root.getParent().requestDisallowInterceptTouchEvent(true);
            } else if (action == MotionEvent.ACTION_MOVE && splitterDragging) {
                boolean rtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                float dx = ev.getRawX() - dragStartX;
                host.onDragDrawerWidth(Math.round((dragStartWidthPx + (rtl ? -dx : dx)) / Math.max(1f, t.density)));
            } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && splitterDragging) {
                splitterDragging = false;
                splitterHighlight.setVisibility(View.GONE);
                host.onCommitDrawerWidth();
            }
            return true;
        });
    }

    void updateVisibility(boolean dockedVisible, boolean overlayVisible, NativeTheme theme) {
        boolean hideDiv = theme.tokens.rules.hideDockedDrawerDivider();
        dockedDrawerSlot.setVisibility(dockedVisible ? View.VISIBLE : View.GONE);
        drawerDivider.setVisibility(dockedVisible && !hideDiv ? View.VISIBLE : View.GONE);
        splitterHandle.setVisibility(dockedVisible ? View.VISIBLE : View.GONE);
        boolean wasOverlay = overlayLayer.getVisibility() == View.VISIBLE;
        if (overlayVisible && !wasOverlay) {
            overlayLayer.setVisibility(View.VISIBLE);
            boolean rtl = overlayLayer.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            UiMotion.drawerSlideIn(overlayDrawerSlot, scrimView, rtl);
        } else if (!overlayVisible && wasOverlay) {
            boolean rtl = overlayLayer.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            UiMotion.drawerSlideOut(overlayDrawerSlot, scrimView, rtl, () -> overlayLayer.setVisibility(View.GONE));
        }
    }

    boolean needsDrawerReparent(SessionDrawerView drawerView, boolean wideMode,
                                boolean dockedDrawerOpen, boolean overlayDrawerOpen) {
        if (wideMode && dockedDrawerOpen) return drawerView.getParent() != dockedDrawerSlot;
        return !wideMode && overlayDrawerOpen && drawerView.getParent() != overlayDrawerSlot;
    }

    void schedulePlacementSync(View hostView, boolean destroyed, Runnable onSync) {
        if (placementSyncPending || destroyed) return;
        placementSyncPending = true;
        hostView.post(() -> { placementSyncPending = false; onSync.run(); });
    }

    void syncDrawerPlacement(SessionDrawerView drawerView, boolean wideMode,
                             boolean dockedDrawerOpen, boolean overlayDrawerOpen, NativeTheme theme) {
        boolean dockedVisible = wideMode && dockedDrawerOpen, overlayVisible = !wideMode && overlayDrawerOpen;
        if (dockedVisible) ensureDrawerParent(drawerView, dockedDrawerSlot);
        else if (overlayVisible) ensureDrawerParent(drawerView, overlayDrawerSlot);
        updateVisibility(dockedVisible, overlayVisible, theme);
    }

    private void ensureDrawerParent(SessionDrawerView drawerView, FrameLayout target) {
        if (drawerView.getParent() == target) return;
        if (drawerView.getParent() instanceof ViewGroup vg) vg.removeView(drawerView);
        target.addView(drawerView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void applyTheme(NativeTheme theme, boolean wideMode, boolean dockedDrawerOpen) {
        scrimView.setBackgroundColor(theme.dark ? Color.argb(128, 0, 0, 0) : Color.argb(61, 0, 0, 0));
        SkinRules rules = theme.tokens.rules;
        int divDp = rules.dockedDrawerDividerDp();
        int divW = divDp <= 0 ? 0 : theme.borderPx(divDp);
        ViewGroup.LayoutParams dlp = drawerDivider.getLayoutParams();
        if (dlp != null && dlp.width != divW) { dlp.width = divW; drawerDivider.setLayoutParams(dlp); }
        drawerDivider.setBackgroundColor(rules.strokeColor(theme.tokens.border, theme.tokens));
        drawerDivider.setVisibility(wideMode && dockedDrawerOpen && !rules.hideDockedDrawerDivider()
            ? View.VISIBLE : View.GONE);
        splitterHighlight.setBackgroundColor(theme.accent);
    }
}