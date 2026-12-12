package ha.chi.mia.ui.shell;

import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.chat.core.ChatExpandAnchorHelper;
import ha.chi.mia.ui.chat.core.ChatPaginationController;
import ha.chi.mia.ui.chat.core.ChatSelectionOverlay;
import ha.chi.mia.ui.chat.core.ChatStreamRevealer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.EdgeFadeOverlay;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 聊天列表分页滚动、实时贴底、选中浮条与 Chrome 浮层装配辅助（抽离自 NativeChatView）。
 */
final class NativeChatLayoutHelper {
    private final NativeChatController controller;
    private final NativeChatChrome chrome;
    private final ChatAdapter adapter;
    private final RecyclerView recyclerView;
    private final LinearLayoutManager layoutManager;
    private final EdgeFadeOverlay edgeFade;
    private ChatPaginationController pagination;
    private final ChatLivenessSync liveSync;
    private final ChatSelectionOverlay selectionOverlay;

    private long lastChromeViewGen = -1L;
    private volatile boolean destroyed;
    private boolean stickUpdatePending;
    private boolean tailFollowPending;
    private boolean tailFollowPreDrawRetried;
    private ViewTreeObserver tailFollowVto;
    private final Runnable stickUpdateTask = () -> {
        stickUpdatePending = false;
        if (!destroyed) pagination.updateStickState();
    };
    private final Runnable fallbackScrollBottomTask = () -> {
        if (!destroyed) pagination.scrollToBottomImmediate();
    };
    private final ViewTreeObserver.OnPreDrawListener tailFollowPreDraw = new ViewTreeObserver.OnPreDrawListener() {
        @Override public boolean onPreDraw() {
            removeTailFollowPreDraw();
            if (destroyed || !pagination.isStickingToBottom()) return true;
            boolean scrolled = ChatStreamRevealer.followStreamingTail(
                recyclerView, layoutManager, adapter.getItemCount(),
                true, () -> recyclerView.post(fallbackScrollBottomTask)
            );
            if (scrolled && recyclerView.isLayoutRequested() && !tailFollowPreDrawRetried) {
                tailFollowPreDrawRetried = true;
                return false;
            }
            tailFollowPreDrawRetried = false;
            return true;
        }
    };
    private final View.OnAttachStateChangeListener detachSnapListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            removeTailFollowPreDraw();
            if (!destroyed) adapter.snapStreamingReveal();
        }
    };

    NativeChatLayoutHelper(NativeChatController controller, NativeChatChrome chrome, ChatAdapter adapter,
                           RecyclerView recyclerView, LinearLayoutManager layoutManager, FrameLayout listHost,
                           NativeTheme theme, BiConsumer<String, String> onCopyText) {
        this.controller = controller; this.chrome = chrome; this.adapter = adapter;
        this.recyclerView = recyclerView; this.layoutManager = layoutManager;

        this.edgeFade = EdgeFadeOverlay.installOn(listHost, recyclerView, theme);
        chrome.attachOverlays(listHost);

        this.pagination = new ChatPaginationController(recyclerView, layoutManager, adapter,
            () -> controller.loadOlderPage(this::markOlderDone, this::markOlderFailed),
            chrome::setJumpBottomVisible);
        this.pagination.setOnNeedLoadNewer(() -> controller.loadNewerPage(this::markNewerDone, this::markNewerFailed));
        this.liveSync = new ChatLivenessSync(controller, chrome, adapter, pagination);
        controller.setOnLivenessChanged(() -> liveSync.onStateOrLivenessChanged(controller.store().getState()));
        adapter.setOnBeforePrependCommit(pagination::preparePrependAnchor);
        adapter.setOnBeforeCommitDispatch(pagination::samplePrependAnchorAtCommit);
        adapter.setOnTailRevealed(this::postFollowStreamingTail);
        adapter.setOnListCommitted(pureTopPrepend -> {
            ChatState st = controller.store().getState();
            if (st.hasMoreNewer()) pagination.setHasMoreNewer(true);
            boolean liveNow = isLiveNow();
            pagination.syncLiveHint(liveNow);
            pagination.onListCommitted(st.liveStreaming() || adapter.isStreamRevealActive(), pureTopPrepend);
        });
        recyclerView.addOnAttachStateChangeListener(detachSnapListener);
        adapter.attachStore(controller.store());

        this.selectionOverlay = new ChatSelectionOverlay(recyclerView, adapter, theme, onCopyText);
        this.selectionOverlay.setOnSelectionStateChanged(() -> chrome.setSelectionBarVisible(selectionOverlay.hasPointerSelection()));
        recyclerView.addOnItemTouchListener(selectionOverlay);
        recyclerView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int newH = b - t, oldH = ob - ot;
            if (NativeChatView.shouldReStickOnHeightShrink(newH, oldH, pagination.isStickingToBottom(), adapter.getItemCount())) {
                pagination.compensateHeightShrink(oldH - newH);
            } else {
                pagination.updateStickState();
            }
        });
    }

    void scrollToBlockPosition(int index) {
        if (index < 0 || index >= adapter.getBlockCount()) return;
        int pos = adapter.adapterPositionForBlock(index);
        if (pos < 0 || pos >= adapter.getItemCount()) return;
        recyclerView.stopScroll();
        pagination.clearPendingToggleAnchor();
        if (controller.store().getState().hasMoreNewer()) {
            pagination.setAnchoredInitialMode(true);
        }
        layoutManager.scrollToPositionWithOffset(pos, Math.max(0, recyclerView.getHeight() / 4));
        pagination.updateStickState();
    }

    boolean scrollToPermId(String permId) {
        if (permId == null || permId.isEmpty()) return false;
        List<UiBlock> list = adapter.currentBlocks();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) instanceof PermCardBlock pc && permId.equals(pc.permId())) { scrollToBlockPosition(i); return true; }
        }
        return false;
    }

    void resetViewCaches(ShellLayoutHelper.FoldState foldState) {
        foldState.clear();
        selectionOverlay.clearPointerSelection();
        chrome.resetBannerDebounce();
        liveSync.reset();
        pagination.resetForNewSession();
    }

    void prepareAnchoredOpen() { pagination.setAnchoredInitialMode(true); }

    void renderChrome(ChatState s) {
        if (destroyed || s == null || s.viewGen() < lastChromeViewGen) return;
        lastChromeViewGen = s.viewGen();
        chrome.renderChrome(s);
        liveSync.onStateOrLivenessChanged(s);
        pagination.syncLiveHint(isLiveNow());
        pagination.setHasMoreOlder(s.hasMoreOlder());
        pagination.setHasMoreNewer(s.hasMoreNewer());
        pagination.setHasDroppedFromBottom(s.droppedFromBottom() > 0);
    }

    void onJumpBottomClicked(ShellLayoutHelper.FoldState foldState, Runnable syncImmediate) {
        if (controller.store().getState().canLoadNewerOrJumpLatest()) {
            controller.reloadLatestKeepingView(() -> { recyclerView.stopScroll(); resetViewCaches(foldState); });
            syncImmediate.run();
        } else {
            pagination.scrollToBottomImmediate();
        }
    }

    void onCopySelectionClicked() { selectionOverlay.copyPointerSelection(); }
    void onClearSelectionClicked() { selectionOverlay.clearPointerSelection(); }
    boolean hasActiveSelection() { return selectionOverlay.hasPointerSelection(); }
    boolean isStickingToBottom() { return pagination.isStickingToBottom(); }
    private void markOlderDone() { pagination.markOlderLoadFinished(); }
    private void markOlderFailed() { pagination.markOlderLoadFailed(); }
    private void markNewerDone() { pagination.markNewerLoadFinished(); }
    private void markNewerFailed() { pagination.markNewerLoadFailed(); }

    void postUpdateStickState() {
        if (destroyed || stickUpdatePending) return;
        stickUpdatePending = true;
        recyclerView.post(stickUpdateTask);
    }

    private void postFollowStreamingTail() {
        if (tailFollowPending && (tailFollowVto == null || !tailFollowVto.isAlive())) {
            removeTailFollowPreDraw();
        }
        if (destroyed || tailFollowPending || !pagination.isStickingToBottom() || !recyclerView.isAttachedToWindow()) return;
        ViewTreeObserver vto = recyclerView.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) return;
        tailFollowPending = true;
        tailFollowPreDrawRetried = false;
        tailFollowVto = vto;
        vto.addOnPreDrawListener(tailFollowPreDraw);
    }

    private void removeTailFollowPreDraw() {
        tailFollowPending = false;
        ViewTreeObserver vto = tailFollowVto;
        tailFollowVto = null;
        if (vto != null && vto.isAlive()) {
            vto.removeOnPreDrawListener(tailFollowPreDraw);
        } else {
            ViewTreeObserver cur = recyclerView.getViewTreeObserver();
            if (cur != null && cur.isAlive()) cur.removeOnPreDrawListener(tailFollowPreDraw);
        }
    }

    /** 展开/收起虚拟化工具组时锁定组头顶边并暂停流式贴底，防止组头被向上推走。 */
    void onToggleToolGroup(String blockId) {
        if (destroyed || blockId == null || blockId.isEmpty()) return;
        boolean willExpand = !controller.isToolExpanded(blockId);
        boolean live = isLiveNow();
        recyclerView.stopScroll();
        ChatExpandAnchorHelper.AnchorSample sample =
            ChatExpandAnchorHelper.captureAttachedBlockAnchor(recyclerView, layoutManager, blockId);
        pagination.prepareToggleAnchor(blockId, sample.valid(), sample.topOffset(), willExpand, live);
        controller.toggleToolExpanded(blockId);
        if (!adapter.notifyBlockUpdatedAsync(blockId)) {
            pagination.clearPendingToggleAnchor();
            if (sample.valid() && sample.position() >= 0) {
                layoutManager.scrollToPositionWithOffset(sample.position(), sample.topOffset());
                if (recyclerView.isInLayout()) recyclerView.post(recyclerView::requestLayout);
            }
        }
        postUpdateStickState();
    }

    void onToolPage(ha.chi.mia.ui.model.ToolPageBlock button) {
        if (destroyed) return;
        adapter.turnToolPage(button, groupId -> {
            recyclerView.stopScroll();
            pagination.prepareToolPageAnchor(groupId, isLiveNow());
        });
    }

    void onInPlaceToolStepToggled(String entryId, boolean expanded) {
        if (destroyed || entryId == null || entryId.isEmpty()) return;
        ChatExpandAnchorHelper.AnchorSample sample =
            ChatExpandAnchorHelper.captureToolStepAnchor(recyclerView, layoutManager, adapter, entryId);
        anchorInPlaceToggle(sample, expanded, false);
    }

    void onInPlaceAgentsStripToggled(String groupBlockId, boolean expanded) {
        if (destroyed || groupBlockId == null || groupBlockId.isEmpty()) return;
        ChatExpandAnchorHelper.AnchorSample sample =
            ChatExpandAnchorHelper.captureAgentsStripAnchor(recyclerView, layoutManager, adapter, groupBlockId);
        anchorInPlaceToggle(sample, expanded, false);
    }

    void onInPlaceCodeToggled(String blockId, boolean expanded) {
        if (destroyed || blockId == null || blockId.isEmpty()) return;
        ChatExpandAnchorHelper.AnchorSample sample =
            ChatExpandAnchorHelper.captureAttachedBlockAnchor(recyclerView, layoutManager, blockId);
        anchorInPlaceToggle(sample, expanded, true);
    }

    private void anchorInPlaceToggle(ChatExpandAnchorHelper.AnchorSample sample, boolean expanded, boolean clampCollapse) {
        recyclerView.stopScroll();
        boolean live = isLiveNow();
        if (sample.valid() && sample.position() >= 0) {
            int offset = ChatExpandAnchorHelper.adjustAnchorOffsetPx(sample.topOffset(), clampCollapse, expanded);
            if (adapter.hasPendingCommit()) {
                pagination.prepareToggleAnchor(sample.blockId(), true, offset, expanded, live, clampCollapse);
            } else {
                pagination.markInPlaceExpand(expanded, live);
            }
            layoutManager.scrollToPositionWithOffset(sample.position(), offset);
            if (recyclerView.isInLayout()) recyclerView.post(recyclerView::requestLayout);
        } else {
            pagination.markInPlaceExpand(expanded, live);
        }
        if (!destroyed) {
            ChatExpandAnchorHelper.postAfterLayout(recyclerView, layoutManager, stickUpdateTask);
        }
    }

    private boolean isLiveNow() {
        ChatState st = controller.store().getState();
        return (st != null && st.liveStreaming()) || adapter.isStreamRevealActive() || controller.liveness().isLive();
    }

    void applyTheme(NativeTheme theme, Consumer<NativeTheme> onAdapterUpdated) {
        chrome.applyChromeTheme(theme);
        if (edgeFade != null) edgeFade.applyTheme(theme);
        if (onAdapterUpdated != null) onAdapterUpdated.accept(theme);
        selectionOverlay.setTheme(theme);
        postUpdateStickState();
    }

    void destroy() {
        destroyed = true;
        stickUpdatePending = false;
        removeTailFollowPreDraw();
        recyclerView.removeCallbacks(stickUpdateTask);
        recyclerView.removeCallbacks(fallbackScrollBottomTask);
        recyclerView.removeOnAttachStateChangeListener(detachSnapListener);
        liveSync.destroy();
        chrome.destroy();
        adapter.detachStore();
    }
}