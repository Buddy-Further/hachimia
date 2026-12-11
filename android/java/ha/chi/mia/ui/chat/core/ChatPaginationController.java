package ha.chi.mia.ui.chat.core;

import android.os.SystemClock;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.function.Consumer;

/**
 * 144Hz 聊天列表分页与锚点保护控制器（规格 §2.4.3 / R1.2）：
 * - 翻旧页提交瞬间（onBeforeCommitDispatch）即时读取首可见 ViewHolder 的 boundBlockId 与 decoratedTop，
 *   纯前置插入直接复用 RecyclerView 原生 notifyItemRangeInserted(0, count) 锚点保位（不中断 fling 惯性）；
 * - 仅在顶部结构被打断或无 attached child 时才降级用即时重采样偏移执行 scrollToPositionWithOffset；
 * - 预取阈值 LOAD_OLDER_THRESHOLD = 36，同步 hasMoreOlder 防到顶后 144Hz 空转。
 */
public final class ChatPaginationController {
    public enum PrependDecision {
        NONE,
        SCROLL_BOTTOM,
        PRESERVE_NATIVE,
        SCROLL_FALLBACK
    }

    public static final int LOAD_OLDER_THRESHOLD = 36;
    public static final int STICK_BOTTOM_SLACK_DP = 320;
    private static final long OLDER_RETRY_COOLDOWN_MS = 1000L;

    private final RecyclerView recyclerView;
    private final LinearLayoutManager layoutManager;
    private final ChatAdapter adapter;
    private final Runnable onNeedLoadOlder;
    private Runnable onNeedLoadNewer;
    private final Consumer<Boolean> onJumpBottomVisibility;
    private final int stickThresholdPx;
    private final int dragUnstickPx;

    private boolean stickToBottom = true;
    private boolean userDragging;
    private boolean pendingInitialScrollToEnd = true;
    private boolean anchoredInitialMode;
    private boolean pendingPrependCommit;
    private String pendingAnchorBlockId = "";
    private int pendingAnchorTopOffset;
    private int anchorPreCommitPos = -1;
    private boolean olderLoadRequested;
    private long olderCooldownUntilMs;
    private boolean newerLoadRequested;
    private long newerCooldownUntilMs;
    private boolean hasDroppedFromBottom;
    private boolean hasMoreOlder;
    private boolean hasMoreNewer;
    private boolean lastJumpVisible;
    private final ChatExpandAnchorHelper.ToggleAnchorState toggleAnchor = new ChatExpandAnchorHelper.ToggleAnchorState();

    public ChatPaginationController(
        RecyclerView recyclerView,
        LinearLayoutManager layoutManager,
        ChatAdapter adapter,
        Runnable onNeedLoadOlder,
        Consumer<Boolean> onJumpBottomVisibility
    ) {
        this.recyclerView = recyclerView;
        this.layoutManager = layoutManager;
        this.adapter = adapter;
        this.onNeedLoadOlder = onNeedLoadOlder;
        this.onJumpBottomVisibility = onJumpBottomVisibility;
        float density = recyclerView.getResources().getDisplayMetrics().density;
        this.stickThresholdPx = Math.round(STICK_BOTTOM_SLACK_DP * density);
        this.dragUnstickPx = Math.round(24f * density);

        layoutManager.setStackFromEnd(false);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                userDragging = (newState == RecyclerView.SCROLL_STATE_DRAGGING);
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateStickState();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (shouldIgnoreLayoutZeroScroll(dx, dy, rv.isInLayout())) return;
                if (dy < 0 && userDragging) {
                    if (!isCurrentNearBottom(dragUnstickPx)) {
                        if (stickToBottom) {
                            stickToBottom = false;
                            notifyJumpBtn();
                        }
                    }
                } else if (!userDragging || dy > 0) {
                    if (ChatExpandAnchorHelper.shouldReleaseExpandHoldOnScroll(
                        toggleAnchor.isUserExpandHold(), dy, isCurrentNearBottom(dragUnstickPx))) {
                        toggleAnchor.releaseUserExpandHold();
                    }
                    updateStickState();
                }
                if (dy > 0) anchoredInitialMode = false;
                if (hasMoreOlder) {
                    int first = layoutManager.findFirstVisibleItemPosition();
                    if (first != RecyclerView.NO_POSITION && first > LOAD_OLDER_THRESHOLD + 2) {
                        olderCooldownUntilMs = 0L;
                    }
                    if (dy < 0 && first != RecyclerView.NO_POSITION && first <= LOAD_OLDER_THRESHOLD && !olderLoadRequested) {
                        if (SystemClock.uptimeMillis() >= olderCooldownUntilMs) {
                            olderLoadRequested = true;
                            if (onNeedLoadOlder != null) onNeedLoadOlder.run();
                        }
                    }
                }
                if (hasMoreNewer && (dy > 0 || !anchoredInitialMode)) {
                    int count = adapter.getItemCount();
                    int last = layoutManager.findLastVisibleItemPosition();
                    if (last != RecyclerView.NO_POSITION && last < count - LOAD_OLDER_THRESHOLD - 2) {
                        newerCooldownUntilMs = 0L;
                    }
                    if (shouldTriggerLoadNewer(hasMoreNewer, anchoredInitialMode, newerLoadRequested, last, count)) {
                        if (SystemClock.uptimeMillis() >= newerCooldownUntilMs) {
                            newerLoadRequested = true;
                            if (onNeedLoadNewer != null) onNeedLoadNewer.run();
                        }
                    }
                }
            }
        });
    }

    public void setOnNeedLoadNewer(Runnable onNeedLoadNewer) { this.onNeedLoadNewer = onNeedLoadNewer; }

    public static boolean shouldTriggerLoadNewer(
        boolean hasMoreNewer, boolean anchoredInitialMode, boolean loadingNewer, int lastVisible, int itemCount
    ) {
        return hasMoreNewer && !anchoredInitialMode && !loadingNewer
            && itemCount > 0 && lastVisible >= 0 && lastVisible >= itemCount - LOAD_OLDER_THRESHOLD;
    }

    public void resetForNewSession() {
        stickToBottom = true; pendingInitialScrollToEnd = true; anchoredInitialMode = false;
        pendingPrependCommit = false; pendingAnchorBlockId = ""; pendingAnchorTopOffset = 0; anchorPreCommitPos = -1;
        olderLoadRequested = false; olderCooldownUntilMs = 0L;
        newerLoadRequested = false; newerCooldownUntilMs = 0L;
        hasDroppedFromBottom = false; hasMoreOlder = false; hasMoreNewer = false;
        toggleAnchor.resetAll();
        notifyJumpBtn();
    }

    public void setAnchoredInitialMode(boolean anchored) {
        anchoredInitialMode = anchored;
        if (anchored) {
            pendingInitialScrollToEnd = false;
            stickToBottom = false;
        }
        notifyJumpBtn();
    }

    public void setHasMoreOlder(boolean hasMoreOlder) { this.hasMoreOlder = hasMoreOlder; }

    public void setHasMoreNewer(boolean hasMoreNewer) {
        if (hasMoreNewer) {
            stickToBottom = false;
            pendingInitialScrollToEnd = false;
            anchoredInitialMode = true;
        }
        if (this.hasMoreNewer != hasMoreNewer) {
            this.hasMoreNewer = hasMoreNewer;
            notifyJumpBtn();
        }
    }

    public void markOlderLoadFinished() { olderLoadRequested = false; olderCooldownUntilMs = 0L; }

    /** 翻旧页失败时施加 1000ms 冷却，防停在顶部阈值处 144Hz 连续重发请求。 */
    public void markOlderLoadFailed() { olderCooldownUntilMs = SystemClock.uptimeMillis() + OLDER_RETRY_COOLDOWN_MS; olderLoadRequested = false; }

    public void markNewerLoadFinished() { newerLoadRequested = false; newerCooldownUntilMs = 0L; }

    public void markNewerLoadFailed() { newerCooldownUntilMs = SystemClock.uptimeMillis() + OLDER_RETRY_COOLDOWN_MS; newerLoadRequested = false; }

    /** 标记用户主动展开/收起虚拟化工具组的锚点；展开时立即暂停流式自动贴底。 */
    public void prepareToggleAnchor(String blockId, boolean hasOffset, int topOffset, boolean expanding, boolean liveStreaming) {
        prepareToggleAnchor(blockId, hasOffset, topOffset, expanding, liveStreaming, false);
    }

    public void prepareToggleAnchor(
        String blockId, boolean hasOffset, int topOffset, boolean expanding, boolean liveStreaming, boolean clampCollapse
    ) {
        toggleAnchor.prepare(blockId, hasOffset, topOffset, expanding, liveStreaming, clampCollapse);
        if (expanding) { stickToBottom = false; notifyJumpBtn(); }
    }

    public void prepareToolPageAnchor(String groupId, boolean liveStreaming) {
        toggleAnchor.prepareToolPage(groupId, liveStreaming);
        stickToBottom = false;
        notifyJumpBtn();
    }

    public void clearPendingToggleAnchor() { toggleAnchor.clearPending(); }

    public void syncLiveHint(boolean live) { toggleAnchor.setLiveHint(live); }

    /** 就地折叠块（步骤/思考/子代理/代码块）展开时同步暂停流式自动贴底，收起时释放暂停态。 */
    public void markInPlaceExpand(boolean expanding, boolean liveStreaming) {
        toggleAnchor.onInPlaceToggle(expanding, liveStreaming);
        if (expanding) { stickToBottom = false; notifyJumpBtn(); }
    }

    /** 标记即将发生翻旧页提交（不在 diff 前冻结旧像素偏移）。 */
    public void preparePrependAnchor() {
        pendingPrependCommit = true;
        pendingAnchorBlockId = "";
        pendingAnchorTopOffset = 0;
        anchorPreCommitPos = -1;
    }

    public void setHasDroppedFromBottom(boolean dropped) {
        if (this.hasDroppedFromBottom != dropped) {
            this.hasDroppedFromBottom = dropped;
            notifyJumpBtn();
        }
    }

    /**
     * 在 AdapterListUpdateCallback 派发首个更新前（UI 线程 0ms 零延迟）采样实时顶部可见块。
     * 严禁调用 adapter.getBlock(first)，因 AsyncListDiffer.latchList() 已替换底层列表。
     */
    public int samplePrependAnchorAtCommit() {
        toggleAnchor.resampleIfPending(recyclerView, layoutManager);
        if (!pendingPrependCommit) return -1;
        int first = layoutManager.findFirstVisibleItemPosition();
        if (first == RecyclerView.NO_POSITION) return -1;
        View child = layoutManager.findViewByPosition(first);
        if (child == null) return -1;
        RecyclerView.ViewHolder vh = recyclerView.getChildViewHolder(child);
        if (vh instanceof SafeBlockBinder.BlockViewHolder bvh && bvh.boundBlockId != null) {
            pendingAnchorBlockId = bvh.boundBlockId;
        } else {
            pendingAnchorBlockId = "";
        }
        pendingAnchorTopOffset = layoutManager.getDecoratedTop(child) - recyclerView.getPaddingTop();
        anchorPreCommitPos = first;
        return first;
    }

    /** 纯 JVM 可测：存在向后未加载内容或处于锚点跳转初开态时，不得自动滚动到锚点页底。 */
    public static boolean shouldKeepPendingInitialScrollToEnd(boolean pendingInitialScrollToEnd, boolean hasMoreNewerOrAnchored) {
        return pendingInitialScrollToEnd && !hasMoreNewerOrAnchored;
    }

    /** 纯 JVM 可测的提交后锚点决策器。 */
    public static PrependDecision decidePrependCommit(
        int itemCount, boolean pendingInitialScrollToEnd, boolean pendingPrependCommit, boolean pureTopPrepend,
        boolean hasAttachedChildren, boolean hasAnchorBlockId, boolean stickToBottom, boolean liveStreaming
    ) {
        return decidePrependCommit(itemCount, pendingInitialScrollToEnd, pendingPrependCommit, pureTopPrepend,
            hasAttachedChildren, hasAnchorBlockId, stickToBottom, liveStreaming, false);
    }

    public static PrependDecision decidePrependCommit(
        int itemCount, boolean pendingInitialScrollToEnd, boolean pendingPrependCommit, boolean pureTopPrepend,
        boolean hasAttachedChildren, boolean hasAnchorBlockId, boolean stickToBottom, boolean liveStreaming,
        boolean hasMoreNewerOrAnchored
    ) {
        if (itemCount <= 0) return PrependDecision.NONE;
        if (shouldKeepPendingInitialScrollToEnd(pendingInitialScrollToEnd, hasMoreNewerOrAnchored)) {
            return PrependDecision.SCROLL_BOTTOM;
        }
        if (pendingPrependCommit) {
            if (pureTopPrepend && hasAttachedChildren && hasAnchorBlockId) {
                return PrependDecision.PRESERVE_NATIVE;
            }
            return hasAnchorBlockId ? PrependDecision.SCROLL_FALLBACK : PrependDecision.NONE;
        }
        if (stickToBottom && liveStreaming && !hasMoreNewerOrAnchored) return PrependDecision.SCROLL_BOTTOM;
        return PrependDecision.NONE;
    }

    /** AsyncListDiffer 提交完成后按策略保位、降级对齐或贴底跟随。 */
    public void onListCommitted(boolean liveStreaming) { onListCommitted(liveStreaming, false); }

    public void onListCommitted(boolean liveStreaming, boolean pureTopPrepend) {
        toggleAnchor.setLastLiveStreaming(liveStreaming);
        int count = adapter.getItemCount();
        String captured = pendingAnchorBlockId;
        int offset = pendingAnchorTopOffset;
        boolean anchoredOrMoreNewer = hasMoreNewer || anchoredInitialMode;
        if (anchoredOrMoreNewer) pendingInitialScrollToEnd = false;
        PrependDecision decision = decidePrependCommit(
            count, pendingInitialScrollToEnd, pendingPrependCommit, pureTopPrepend,
            layoutManager.getChildCount() > 0, !captured.isEmpty(), stickToBottom, liveStreaming, anchoredOrMoreNewer
        );

        if (count <= 0) {
            clearPrependState();
            toggleAnchor.clearPending();
            return;
        }

        if (decision == PrependDecision.SCROLL_BOTTOM && pendingInitialScrollToEnd) {
            pendingInitialScrollToEnd = false;
            clearPrependState();
            olderCooldownUntilMs = 0L;
            scrollToBottomImmediate();
            return;
        }
        if (anchoredOrMoreNewer) pendingInitialScrollToEnd = false;

        if (pendingPrependCommit) {
            clearPrependState();
            olderCooldownUntilMs = 0L;
            boolean appliedToggle = decision == PrependDecision.SCROLL_FALLBACK
                && toggleAnchor.applyAndClear(recyclerView, layoutManager, adapter);
            toggleAnchor.clearPending();
            if (!appliedToggle && decision == PrependDecision.SCROLL_FALLBACK) {
                int newPos = adapter.findBlockPosition(captured);
                if (newPos >= 0) layoutManager.scrollToPositionWithOffset(newPos, offset);
            }
            if (decision == PrependDecision.SCROLL_FALLBACK) {
                ChatExpandAnchorHelper.postAfterLayout(recyclerView, layoutManager, this::updateStickState);
            } else {
                updateStickState();
            }
            return;
        }

        if (ChatExpandAnchorHelper.decideToggleCommit(
                count, pendingInitialScrollToEnd, anchoredOrMoreNewer, false, toggleAnchor.hasPending())
                == ChatExpandAnchorHelper.ExpandCommitAction.ANCHOR_TOGGLE) {
            toggleAnchor.applyAndClear(recyclerView, layoutManager, adapter);
            notifyJumpBtn();
            ChatExpandAnchorHelper.postAfterLayout(recyclerView, layoutManager, this::updateStickState);
            return;
        }

        if (decision == PrependDecision.SCROLL_BOTTOM) {
            if (!userDragging && recyclerView.getScrollState() != RecyclerView.SCROLL_STATE_DRAGGING) {
                scrollToBottomImmediate();
            }
        } else {
            updateStickState();
        }
    }

    private void clearPrependState() {
        pendingPrependCommit = false;
        pendingAnchorBlockId = "";
        pendingAnchorTopOffset = 0;
        anchorPreCommitPos = -1;
        olderLoadRequested = false;
    }

    /** 纯 JVM 可测像素贴底判定：不可继续下滚、无可滚范围或距底 <= 320dp 阈值即视为贴底。 */
    public static boolean isNearBottomPx(int range, int extent, int offset, int thresholdPx, boolean canScrollDown) {
        if (!canScrollDown || range <= 0) return true;
        return Math.max(0, range - extent - offset) <= Math.max(0, thresholdPx);
    }

    /** 纯 JVM 可测：layout 阶段 dispatchLayoutStep3 派发的 (0,0) 不得先于 onLayoutChange 覆写 stickToBottom。 */
    public static boolean shouldIgnoreLayoutZeroScroll(int dx, int dy, boolean inLayout) {
        return dx == 0 && dy == 0 && inLayout;
    }

    /** 纯 JVM 可测高度收缩补偿滚动量计算：仅贴底且有条目且高度真实收缩时返回正增量。 */
    public static int computeHeightShrinkScrollDy(int newH, int oldH, boolean stickingToBottom, int itemCount) {
        return (stickingToBottom && itemCount > 0 && oldH > 0 && newH >= 0 && newH < oldH) ? (oldH - newH) : 0;
    }

    /** 高度收缩（软键盘落位/输入区增高）时在当前帧同步上滚补偿，避免 onLayoutChange 内 requestLayout 被 View.layout() 吞掉导致回跳或闪烁。 */
    public void compensateHeightShrink(int deltaPx) {
        if (deltaPx <= 0 || adapter.getItemCount() <= 0) {
            updateStickState();
            return;
        }
        if (recyclerView.getScrollState() == RecyclerView.SCROLL_STATE_SETTLING) {
            recyclerView.stopScroll();
        }
        if (recyclerView.getChildCount() > 0) {
            recyclerView.scrollBy(0, deltaPx);
        }
        updateStickState();
    }

    public void scrollToBottomImmediate() {
        anchoredInitialMode = false;
        toggleAnchor.resetAll();
        recyclerView.stopScroll();
        int count = adapter.getItemCount();
        if (count <= 0) return;
        stickToBottom = true;
        pendingAnchorBlockId = "";
        layoutManager.scrollToPositionWithOffset(count - 1, -100000);
        if (recyclerView.isInLayout()) recyclerView.post(recyclerView::requestLayout);
        notifyJumpBtn();
    }

    public boolean isStickingToBottom() { return stickToBottom; }

    private boolean isCurrentNearBottom(int thresholdPx) {
        int range = recyclerView.computeVerticalScrollRange();
        int extent = recyclerView.computeVerticalScrollExtent();
        int offset = recyclerView.computeVerticalScrollOffset();
        boolean canDown = range > extent && (offset + extent) < range;
        return isNearBottomPx(range, extent, offset, thresholdPx, canDown);
    }

    public void updateStickState() {
        int count = adapter.getItemCount();
        if (count <= 0) {
            stickToBottom = true;
            notifyJumpBtn();
            return;
        }
        if (layoutManager.findLastVisibleItemPosition() == RecyclerView.NO_POSITION) return;
        int range = recyclerView.computeVerticalScrollRange();
        int extent = recyclerView.computeVerticalScrollExtent();
        int offset = recyclerView.computeVerticalScrollOffset();
        boolean canDown = range > extent && (offset + extent) < range;
        boolean layoutPending = toggleAnchor.hasPending() || recyclerView.isLayoutRequested();
        if (ChatExpandAnchorHelper.shouldKeepUserExpandHold(
                toggleAnchor.isUserExpandHold(), canDown, toggleAnchor.lastLiveStreaming(), layoutPending)) {
            stickToBottom = false;
            notifyJumpBtn();
            return;
        }
        toggleAnchor.releaseUserExpandHold();
        stickToBottom = !hasMoreNewer && isNearBottomPx(range, extent, offset, stickThresholdPx, canDown);
        notifyJumpBtn();
    }

    private void notifyJumpBtn() {
        boolean nextVisible = hasDroppedFromBottom || hasMoreNewer || (!stickToBottom && adapter.getBlockCount() > 4);
        if (nextVisible != lastJumpVisible) {
            lastJumpVisible = nextVisible;
            if (onJumpBottomVisibility != null) {
                onJumpBottomVisibility.accept(nextVisible);
            }
        }
    }
}
