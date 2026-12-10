package ha.chi.mia.ui.shell;

import android.widget.FrameLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.chat.core.ChatPaginationController;
import ha.chi.mia.ui.chat.core.ChatSelectionOverlay;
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
    private final Runnable stickUpdateTask = () -> {
        stickUpdatePending = false;
        if (!destroyed) pagination.updateStickState();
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
        adapter.setOnListCommitted(pureTopPrepend -> {
            ChatState st = controller.store().getState();
            if (st.hasMoreNewer()) pagination.setHasMoreNewer(true);
            pagination.onListCommitted(st.liveStreaming(), pureTopPrepend);
        });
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
        recyclerView.removeCallbacks(stickUpdateTask);
        liveSync.destroy();
        chrome.destroy();
        adapter.detachStore();
    }
}