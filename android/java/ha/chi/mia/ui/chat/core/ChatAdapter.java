package ha.chi.mia.ui.chat.core;

import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AdapterListUpdateCallback;
import androidx.recyclerview.widget.AsyncDifferConfig;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.chat.blocks.CodeBinder;
import ha.chi.mia.ui.chat.blocks.DividerBinder;
import ha.chi.mia.ui.chat.blocks.ImageBinder;
import ha.chi.mia.ui.chat.blocks.MathBinder;
import ha.chi.mia.ui.chat.blocks.MsgFooterBinder;
import ha.chi.mia.ui.chat.blocks.MsgHeaderBinder;
import ha.chi.mia.ui.chat.blocks.MsgProseBinder;
import ha.chi.mia.ui.chat.blocks.NoteBinder;
import ha.chi.mia.ui.chat.blocks.ParagraphBinder;
import ha.chi.mia.ui.chat.blocks.PermCardBinder;
import ha.chi.mia.ui.chat.blocks.TableBinder;
import ha.chi.mia.ui.chat.blocks.ToolGroupBinder;
import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.chat.contract.ImageFetcher;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * 144Hz 原生聊天流核心 Adapter：
 * - AsyncListDiffer（带 viewGen 守卫防切会话旧 Diff 回写）；
 * - 全部 12 类积木统一外套 BlockShellFrame + SafeBlockBinder；
 * - Store<ChatState> 挂在 Adapter / Controller 层（严禁挂 ViewHolder 退订）；
 * - 严禁 notifyDataSetChanged，主题/选字/尾块全部走局部 payload 通知。
 */
public final class ChatAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public interface OnListCommittedListener {
        void onListCommitted(boolean pureTopPrepend);
    }

    public static final int VT_UNKNOWN    = ChatViewTypes.VT_UNKNOWN;
    public static final int VT_MSG_HEADER = ChatViewTypes.VT_MSG_HEADER;
    public static final int VT_PARAGRAPH  = ChatViewTypes.VT_PARAGRAPH;
    public static final int VT_MSG_PROSE  = ChatViewTypes.VT_MSG_PROSE;
    public static final int VT_CODE       = ChatViewTypes.VT_CODE;
    public static final int VT_TABLE      = ChatViewTypes.VT_TABLE;
    public static final int VT_MATH       = ChatViewTypes.VT_MATH;
    public static final int VT_IMAGE      = ChatViewTypes.VT_IMAGE;
    public static final int VT_TOOL_GROUP = ChatViewTypes.VT_TOOL_GROUP;
    public static final int VT_PERM_CARD  = ChatViewTypes.VT_PERM_CARD;
    public static final int VT_NOTE       = ChatViewTypes.VT_NOTE;
    public static final int VT_DIVIDER      = ChatViewTypes.VT_DIVIDER;
    public static final int VT_MSG_FOOTER   = ChatViewTypes.VT_MSG_FOOTER;
    public static final int VT_PARA_USER    = ChatViewTypes.VT_PARA_USER;
    public static final int VT_PARA_HEADING = ChatViewTypes.VT_PARA_HEADING;
    public static final int VT_PARA_LIST    = ChatViewTypes.VT_PARA_LIST;
    public static final int VT_PARA_QUOTE   = ChatViewTypes.VT_PARA_QUOTE;
    public static final int VT_LIVE_FOOTER  = ChatViewTypes.VT_LIVE_FOOTER;

    public static final long CLEAR_GRACE_MS = 64L;

    private static final String PAYLOAD_UPDATE = "update";
    private static final String PAYLOAD_THEME  = "theme";
    private static final String PAYLOAD_SEL    = "sel";

    private static final DiffUtil.ItemCallback<UiBlock> DIFF = new DiffUtil.ItemCallback<>() {
        @Override public boolean areItemsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) { return a.blockId().equals(b.blockId()); }
        @Override public boolean areContentsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) { return a.equals(b); }
        @Override public Object getChangePayload(@NonNull UiBlock oldItem, @NonNull UiBlock newItem) { return PAYLOAD_UPDATE; }
    };

    private final AsyncListDiffer<UiBlock> differ;
    private final BlockHostCallbacks callbacks;
    private final ImageFetcher imageFetcher;
    private final BlockActionSink actionSink;
    private final boolean devMode;

    private NativeTheme theme;
    private final MsgHeaderBinder msgHeaderBinder;
    private final ParagraphBinder paragraphBinder;
    private final MsgProseBinder msgProseBinder;
    private final CodeBinder codeBinder;
    private final TableBinder tableBinder;
    private final MathBinder mathBinder;
    private final ImageBinder imageBinder;
    private final ToolGroupBinder toolGroupBinder;
    private final PermCardBinder permCardBinder;
    private final NoteBinder noteBinder;
    private final DividerBinder dividerBinder;
    private final MsgFooterBinder msgFooterBinder;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long activeViewGen;
    private int activeSchemaEpoch = 1;
    private long lastBlocksSeq = -1L;
    private long lastPrependSeq = -1L;
    private boolean lastLoadingInitial;
    private String lastError = "";
    private Runnable pendingClearTask;
    private Runnable storeUnsubscribe;
    private OnListCommittedListener onListCommitted;
    private Runnable onBeforePrependCommit;
    private IntSupplier onBeforeCommitDispatch;
    private final PrependAwareUpdateCallback updateCallback = new PrependAwareUpdateCallback(
        new AdapterListUpdateCallback(this),
        () -> onBeforeCommitDispatch != null ? onBeforeCommitDispatch.getAsInt() : -1
    );
    private final Map<String, int[]> selectionRanges = new HashMap<>();
    private List<UiBlock> committedList = List.of();
    private final IntConsumer userBubbleChangedNotifier = idx -> notifyItemChanged(idx, PAYLOAD_UPDATE);
    private ChatLiveFooterHelper.FooterState liveFooter = ChatLiveFooterHelper.HIDDEN;

    public static void configurePool(RecyclerView.RecycledViewPool pool) {
        ChatViewTypes.configurePool(pool);
    }

    /** 纯 JVM 可测 Differ 归一化：空/null 列表统一转为 null，恢复 AsyncListDiffer 同步快路径。 */
    public static List<UiBlock> normalizeForDiffer(List<UiBlock> blocks) {
        return (blocks == null || blocks.isEmpty()) ? null : blocks;
    }

    /** 纯 JVM 可测切会话延迟清屏守卫：仅当正在加载新会话首屏、块为空且当前有旧项时启用 64ms 宽限窗。 */
    public static boolean shouldDeferInitialClear(boolean loadingInitial, boolean blocksEmpty, boolean hasExistingItems) {
        return loadingInitial && blocksEmpty && hasExistingItems;
    }

    public static int computeUserBubbleGroupFlags(List<UiBlock> list, int position) {
        if (list == null || position < 0 || position >= list.size()) return BlockBindContext.GROUP_NONE;
        UiBlock cur = list.get(position);
        if (!isUserBubbleParagraph(cur)) return BlockBindContext.GROUP_NONE;
        String msgId = cur.msgId();
        int flags = BlockBindContext.GROUP_NONE;
        if (position > 0 && isUserBubbleParagraph(list.get(position - 1)) && msgId.equals(list.get(position - 1).msgId())) {
            flags |= BlockBindContext.GROUP_JOIN_PREV;
        }
        if (position + 1 < list.size() && isUserBubbleParagraph(list.get(position + 1)) && msgId.equals(list.get(position + 1).msgId())) {
            flags |= BlockBindContext.GROUP_JOIN_NEXT;
        }
        return flags;
    }

    private static boolean isUserBubbleParagraph(UiBlock block) {
        return block instanceof ParagraphBlock pb && "user".equals(pb.role()) && !"quote".equals(pb.variant()) && !pb.msgId().isEmpty();
    }

    public ChatAdapter(NativeTheme theme, BlockHostCallbacks callbacks, ImageFetcher imageFetcher, BlockActionSink actionSink, boolean devMode) {
        this.theme = theme;
        this.callbacks = callbacks;
        this.imageFetcher = imageFetcher;
        this.actionSink = actionSink;
        this.devMode = devMode;

        this.msgHeaderBinder = new MsgHeaderBinder(theme);
        this.paragraphBinder = new ParagraphBinder(theme);
        this.msgProseBinder = new MsgProseBinder(theme);
        this.codeBinder = new CodeBinder(theme);
        this.tableBinder = new TableBinder(theme);
        this.mathBinder = new MathBinder(theme);
        this.imageBinder = new ImageBinder(theme);
        this.toolGroupBinder = new ToolGroupBinder(theme);
        this.permCardBinder = new PermCardBinder(theme);
        this.noteBinder = new NoteBinder(theme);
        this.dividerBinder = new DividerBinder(theme);
        this.msgFooterBinder = new MsgFooterBinder(theme);

        this.differ = new AsyncListDiffer<>(updateCallback, new AsyncDifferConfig.Builder<>(DIFF).build());
    }

    public void setOnListCommitted(OnListCommittedListener cb) { this.onListCommitted = cb; }

    public void setOnBeforePrependCommit(Runnable cb) { this.onBeforePrependCommit = cb; }

    public void setOnBeforeCommitDispatch(IntSupplier cb) { this.onBeforeCommitDispatch = cb; }

    /** 在 Adapter / Controller 生命周期挂载 Store<ChatState> 订阅。 */
    public void attachStore(Store<ChatState> store) {
        detachStore();
        if (store == null) return;
        ChatState init = store.getState();
        if (init != null) {
            lastPrependSeq = init.prependSeq();
            lastLoadingInitial = init.loadingInitial();
            lastError = init.error();
        }
        storeUnsubscribe = store.subscribe(this::onState);
    }

    public void detachStore() {
        cancelPendingClear();
        if (storeUnsubscribe != null) {
            storeUnsubscribe.run();
            storeUnsubscribe = null;
        }
    }

    private void cancelPendingClear() {
        if (pendingClearTask != null) {
            mainHandler.removeCallbacks(pendingClearTask);
            pendingClearTask = null;
        }
    }

    private void recordStateSeqs(ChatState state) {
        activeViewGen = state.viewGen();
        activeSchemaEpoch = state.schemaEpoch();
        lastBlocksSeq = state.blocksSeq();
        lastPrependSeq = state.prependSeq();
        lastLoadingInitial = state.loadingInitial();
        lastError = state.error();
    }

    private void onState(ChatState state) { applyState(state); }

    /** 切会话 / 清理 / 重载时在 UI 线程同步对齐 Adapter 与状态版本，消除 1 帧旧会话残影。 */
    public void syncImmediate(ChatState state) { applyState(state); }

    private void applyState(ChatState state) {
        if (state == null || state.viewGen() < activeViewGen) return;
        boolean genChanged = state.viewGen() > activeViewGen;
        if (!genChanged && state.blocksSeq() == lastBlocksSeq && state.prependSeq() == lastPrependSeq
            && state.loadingInitial() == lastLoadingInitial && Objects.equals(state.error(), lastError)) {
            return;
        }
        if (genChanged && shouldDeferInitialClear(state.loadingInitial(), state.blocks().isEmpty(), getBlockCount() > 0)) {
            cancelPendingClear();
            recordStateSeqs(state);
            final long targetGen = state.viewGen();
            final List<UiBlock> emptyBlocks = state.blocks();
            pendingClearTask = () -> {
                pendingClearTask = null;
                if (targetGen != activeViewGen) return;
                submitBlocks(targetGen, emptyBlocks, onListCommitted);
            };
            mainHandler.postDelayed(pendingClearTask, CLEAR_GRACE_MS);
            return;
        }
        if (!genChanged && pendingClearTask != null && state.loadingInitial() && state.blocks().isEmpty()) {
            lastLoadingInitial = state.loadingInitial();
            lastError = state.error();
            return;
        }
        cancelPendingClear();
        boolean isPrepend = !genChanged && state.prependSeq() > lastPrependSeq;
        recordStateSeqs(state);
        if (isPrepend && onBeforePrependCommit != null) onBeforePrependCommit.run();
        submitBlocks(state.viewGen(), state.blocks(), onListCommitted);
    }

    public void submitBlocks(long viewGen, List<UiBlock> blocks, Runnable afterCommit) {
        submitBlocks(viewGen, blocks, afterCommit == null ? null : pureTopPrepend -> afterCommit.run());
    }

    public void submitBlocks(long viewGen, List<UiBlock> blocks, OnListCommittedListener afterCommit) {
        if (viewGen < activeViewGen) return;
        cancelPendingClear();
        activeViewGen = viewGen;
        List<UiBlock> list = normalizeForDiffer(blocks);
        final long commitGen = viewGen;
        updateCallback.reset();
        differ.submitList(list, () -> {
            boolean singlePureInsert = updateCallback.isSinglePureInsert();
            int insertPos = updateCallback.lastInsertPos();
            int insertCount = updateCallback.lastInsertCount();
            boolean pureTopPrepend = updateCallback.consumePureTopPrepend();
            if (commitGen != activeViewGen) return;
            List<UiBlock> cur = differ.getCurrentList();
            ChatViewTypes.collectChangedUserBubbleIndices(
                committedList, cur, singlePureInsert, insertPos, insertCount, userBubbleChangedNotifier
            );
            committedList = cur.isEmpty() ? List.of() : cur;
            if (afterCommit != null) afterCommit.onListCommitted(pureTopPrepend);
        });
    }

    public void updateTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == this.theme) return;
        this.theme = nextTheme;
        msgHeaderBinder.setTheme(nextTheme);
        paragraphBinder.setTheme(nextTheme);
        msgProseBinder.setTheme(nextTheme);
        codeBinder.setTheme(nextTheme);
        tableBinder.setTheme(nextTheme);
        mathBinder.setTheme(nextTheme);
        imageBinder.setTheme(nextTheme);
        toolGroupBinder.setTheme(nextTheme);
        permCardBinder.setTheme(nextTheme);
        noteBinder.setTheme(nextTheme);
        dividerBinder.setTheme(nextTheme);
        msgFooterBinder.setTheme(nextTheme);
        int count = getItemCount();
        if (count > 0) notifyItemRangeChanged(0, count, PAYLOAD_THEME);
    }

    public void notifyBlockUpdated(String blockId) {
        if (blockId == null || blockId.isEmpty()) return;
        List<UiBlock> cur = differ.getCurrentList();
        for (int i = 0; i < cur.size(); i++) {
            if (blockId.equals(cur.get(i).blockId())) {
                notifyItemChanged(i, PAYLOAD_UPDATE);
                return;
            }
        }
    }

    public void setSelectionRanges(Map<String, int[]> nextRanges) {
        Map<String, int[]> prev = new HashMap<>(selectionRanges);
        selectionRanges.clear();
        if (nextRanges != null) selectionRanges.putAll(nextRanges);
        List<UiBlock> cur = differ.getCurrentList();
        for (int i = 0; i < cur.size(); i++) {
            String bid = cur.get(i).blockId();
            int[] oldR = prev.get(bid);
            int[] newR = selectionRanges.get(bid);
            if (!sameRange(oldR, newR)) {
                notifyItemChanged(i, PAYLOAD_SEL);
            }
        }
    }

    public List<UiBlock> currentBlocks() { return Collections.unmodifiableList(differ.getCurrentList()); }
    public int getBlockCount() { return differ.getCurrentList().size(); }

    public UiBlock getBlock(int position) {
        List<UiBlock> list = differ.getCurrentList();
        return position >= 0 && position < list.size() ? list.get(position) : null;
    }

    public int findBlockPosition(String blockId) {
        if (blockId == null || blockId.isEmpty()) return -1;
        List<UiBlock> list = differ.getCurrentList();
        for (int i = 0; i < list.size(); i++) {
            if (blockId.equals(list.get(i).blockId())) return i;
        }
        return -1;
    }

    public void setLiveFooter(ChatLiveFooterHelper.FooterState next) {
        ChatLiveFooterHelper.FooterState prev = this.liveFooter;
        this.liveFooter = ChatLiveFooterHelper.normalize(next);
        ChatLiveFooterHelper.applyFooterState(this, prev, this.liveFooter, getBlockCount());
    }

    @Override
    public int getItemCount() {
        return ChatLiveFooterHelper.itemCountFor(getBlockCount(), liveFooter.showFooter());
    }

    @Override
    public int getItemViewType(int position) {
        if (ChatLiveFooterHelper.isLiveFooterPosition(position, getBlockCount(), liveFooter.showFooter())) return ChatViewTypes.VT_LIVE_FOOTER;
        return ChatViewTypes.viewTypeFor(getBlock(position));
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == ChatViewTypes.VT_LIVE_FOOTER) {
            return ChatLiveFooterHelper.createHolder(parent.getContext(), theme);
        }
        return SafeBlockBinder.createHolder(parent.getContext(), binderForType(viewType), theme, ChatViewTypes.typeLabel(viewType));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (getItemViewType(position) == ChatViewTypes.VT_LIVE_FOOTER
                || holder instanceof ChatLiveFooterHelper.FooterViewHolder) {
            bindLiveFooter(holder);
            return;
        }
        bindInternal((SafeBlockBinder.BlockViewHolder) holder, position, Collections.emptyList());
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (getItemViewType(position) == ChatViewTypes.VT_LIVE_FOOTER
                || holder instanceof ChatLiveFooterHelper.FooterViewHolder) {
            bindLiveFooter(holder);
            return;
        }
        bindInternal((SafeBlockBinder.BlockViewHolder) holder, position, payloads);
    }

    private void bindLiveFooter(RecyclerView.ViewHolder holder) {
        if (holder instanceof ChatLiveFooterHelper.FooterViewHolder fh) {
            ChatLiveFooterHelper.bindHolder(fh, liveFooter.mode(), liveFooter.label(), theme);
        }
    }

    private void bindInternal(SafeBlockBinder.BlockViewHolder holder, int position, List<Object> payloads) {
        List<UiBlock> currentList = differ.getCurrentList();
        UiBlock block = position >= 0 && position < currentList.size() ? currentList.get(position) : null;
        int groupFlags = computeUserBubbleGroupFlags(currentList, position);
        int[] sel = block == null ? null : selectionRanges.get(block.blockId());
        int selS = sel != null && sel.length >= 2 ? sel[0] : -1;
        int selE = sel != null && sel.length >= 2 ? sel[1] : -1;
        SafeBlockBinder.bindHolder(
            holder, binderForType(holder.getItemViewType()), block, payloads, theme,
            callbacks, imageFetcher, actionSink, devMode, activeSchemaEpoch, selS, selE, groupFlags
        );
    }

    private BlockBinder<?, ?> binderForType(int viewType) {
        return switch (viewType) {
            case VT_MSG_HEADER -> msgHeaderBinder;
            case VT_PARAGRAPH, VT_PARA_USER, VT_PARA_HEADING, VT_PARA_LIST, VT_PARA_QUOTE -> paragraphBinder;
            case VT_MSG_PROSE  -> msgProseBinder;
            case VT_CODE       -> codeBinder;
            case VT_TABLE      -> tableBinder;
            case VT_MATH       -> mathBinder;
            case VT_IMAGE      -> imageBinder;
            case VT_TOOL_GROUP -> toolGroupBinder;
            case VT_PERM_CARD  -> permCardBinder;
            case VT_NOTE       -> noteBinder;
            case VT_DIVIDER    -> dividerBinder;
            case VT_MSG_FOOTER -> msgFooterBinder;
            default            -> null;
        };
    }

    private static boolean sameRange(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length < 2 || b.length < 2) return false;
        return a[0] == b[0] && a[1] == b[1];
    }
}
