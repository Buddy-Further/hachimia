package ha.chi.mia.ui.chat.core;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AsyncDifferConfig;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;

import ha.chi.mia.ui.chat.blocks.AgMarkBinder;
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
import ha.chi.mia.ui.chat.blocks.ToolStepRowBinder;
import ha.chi.mia.ui.chat.blocks.UserBubbleClusterBinder;
import ha.chi.mia.ui.chat.blocks.UserClusterHelper;
import ha.chi.mia.ui.chat.blocks.UserImageGridBinder;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.ToolStepRowBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.ToolGroupHeadHelper;
import ha.chi.mia.ui.widgets.ToolStepBatchHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * ChatAdapter 差分比较、ListUpdateCallback 封装、绑定器路由与选区变更派发辅助类。
 */
final class ChatAdapterDiffHelper {
    static final String PAYLOAD_UPDATE = "update";
    static final String PAYLOAD_THEME = "theme";
    static final String PAYLOAD_SEL = "sel";

    static final class BinderSet {
        final MsgHeaderBinder msgHeader;
        final ParagraphBinder paragraph;
        final MsgProseBinder msgProse;
        final CodeBinder code;
        final TableBinder table;
        final MathBinder math;
        final ImageBinder image;
        final ToolGroupBinder toolGroup;
        final ToolStepRowBinder toolStepRow;
        final PermCardBinder permCard;
        final NoteBinder note;
        final DividerBinder divider;
        final MsgFooterBinder msgFooter;
        final UserBubbleClusterBinder userBubbleCluster;
        final UserImageGridBinder userImageGrid;
        final AgMarkBinder agMark;

        BinderSet(NativeTheme theme) {
            this.msgHeader = new MsgHeaderBinder(theme);
            this.paragraph = new ParagraphBinder(theme);
            this.msgProse = new MsgProseBinder(theme);
            this.code = new CodeBinder(theme);
            this.table = new TableBinder(theme);
            this.math = new MathBinder(theme);
            this.image = new ImageBinder(theme);
            this.toolGroup = new ToolGroupBinder(theme);
            this.toolGroup.setVirtualizeExpandedSteps(true);
            this.toolStepRow = new ToolStepRowBinder(theme);
            this.permCard = new PermCardBinder(theme);
            this.note = new NoteBinder(theme);
            this.divider = new DividerBinder(theme);
            this.msgFooter = new MsgFooterBinder(theme);
            this.userBubbleCluster = new UserBubbleClusterBinder(theme);
            this.userImageGrid = new UserImageGridBinder(theme);
            this.agMark = new AgMarkBinder(theme);
        }

        void setTheme(NativeTheme t) {
            msgHeader.setTheme(t); paragraph.setTheme(t); msgProse.setTheme(t);
            code.setTheme(t); table.setTheme(t); math.setTheme(t);
            image.setTheme(t); toolGroup.setTheme(t); toolStepRow.setTheme(t); permCard.setTheme(t);
            note.setTheme(t); divider.setTheme(t); msgFooter.setTheme(t);
            userBubbleCluster.setTheme(t); userImageGrid.setTheme(t);
            agMark.setTheme(t);
        }

        BlockBinder<?, ?> forType(int viewType) {
            return switch (viewType) {
                case ChatViewTypes.VT_MSG_HEADER -> msgHeader;
                case ChatViewTypes.VT_PARAGRAPH, ChatViewTypes.VT_PARA_USER,
                     ChatViewTypes.VT_PARA_HEADING, ChatViewTypes.VT_PARA_LIST,
                     ChatViewTypes.VT_PARA_QUOTE -> paragraph;
                case ChatViewTypes.VT_MSG_PROSE -> msgProse;
                case ChatViewTypes.VT_CODE -> code;
                case ChatViewTypes.VT_TABLE -> table;
                case ChatViewTypes.VT_MATH -> math;
                case ChatViewTypes.VT_IMAGE -> image;
                case ChatViewTypes.VT_TOOL_GROUP -> toolGroup;
                case ChatViewTypes.VT_TOOL_STEP_ROW -> toolStepRow;
                case ChatViewTypes.VT_PERM_CARD -> permCard;
                case ChatViewTypes.VT_NOTE -> note;
                case ChatViewTypes.VT_DIVIDER -> divider;
                case ChatViewTypes.VT_MSG_FOOTER -> msgFooter;
                case ChatViewTypes.VT_USER_BUBBLE_CLUSTER -> userBubbleCluster;
                case ChatViewTypes.VT_USER_IMAGE_GRID -> userImageGrid;
                case ChatViewTypes.VT_AG_MARK -> agMark;
                default -> null;
            };
        }
    }

    static final DiffUtil.ItemCallback<UiBlock> DIFF = new DiffUtil.ItemCallback<>() {
        @Override public boolean areItemsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) {
            if (a == b) return true;
            if (a == null || b == null) return false;
            return Objects.equals(a.blockId(), b.blockId());
        }
        @Override public boolean areContentsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) { return Objects.equals(a, b); }
        @Override public Object getChangePayload(@NonNull UiBlock oldItem, @NonNull UiBlock newItem) { return PAYLOAD_UPDATE; }
    };

    private ChatAdapterDiffHelper() {}

    static AsyncListDiffer<UiBlock> createDiffer(ListUpdateCallback updateCallback) {
        return new AsyncListDiffer<>(updateCallback, new AsyncDifferConfig.Builder<>(DIFF).build());
    }

    static List<UiBlock> normalizeForDiffer(List<UiBlock> blocks) {
        return (blocks == null || blocks.isEmpty()) ? null : blocks;
    }

    static boolean shouldDeferInitialClear(boolean loadingInitial, boolean blocksEmpty, boolean hasExistingItems) {
        return loadingInitial && blocksEmpty && hasExistingItems;
    }

    static List<UiBlock> prepareListForSubmit(List<UiBlock> blocks) {
        return UserClusterHelper.clusterUserBlocks(
            ChatViewTypes.reorderUserAttachmentsBeforeText(normalizeForDiffer(blocks))
        );
    }

    record CachedGroupRows(ToolGroupBlock source, List<ToolStepRowBlock> rows) {}

    /**
     * 将展开态多步工具组投影为「组头 + N 条独立 ToolStepRowBlock」，交由 RecyclerView 视口级虚拟化回收。
     * 组头展开态与虚拟行一同提交，未发生投影变化时零分配返回原列表；未变化的展开组按不可变源块复用投影行。
     */
    static List<UiBlock> expandVirtualizedToolGroups(List<UiBlock> clustered, BlockHostCallbacks callbacks) {
        return expandVirtualizedToolGroups(clustered, callbacks, null, null);
    }

    static List<UiBlock> expandVirtualizedToolGroups(
        List<UiBlock> clustered,
        BlockHostCallbacks callbacks,
        Map<String, CachedGroupRows> prevCache,
        Map<String, CachedGroupRows> nextCache
    ) {
        if (clustered == null || clustered.isEmpty()) return clustered;
        List<UiBlock> out = null;
        for (int i = 0, n = clustered.size(); i < n; i++) {
            UiBlock b = clustered.get(i);
            if (!(b instanceof ToolGroupBlock tg)) {
                if (out != null) out.add(b);
                continue;
            }
            boolean expanded = isVirtualizableExpandedGroup(tg, callbacks);
            if (out == null && (expanded || tg.expanded())) {
                out = new ArrayList<>(n + 16);
                for (int j = 0; j < i; j++) out.add(clustered.get(j));
            }
            if (out != null) out.add(tg.withExpanded(expanded));
            if (expanded) {
                CachedGroupRows hit = prevCache != null ? prevCache.get(tg.blockId()) : null;
                List<ToolStepRowBlock> rows;
                if (hit != null && (hit.source() == tg || hit.source().equals(tg))) {
                    rows = hit.rows();
                } else {
                    List<ToolStepBatchHelper.FoldedStep> folded = ToolStepBatchHelper.foldRuns(tg.items(), tg.blockId());
                    int total = folded.size();
                    List<ToolStepRowBlock> built = new ArrayList<>(total);
                    for (int s = 0; s < total; s++) {
                        ToolStepBatchHelper.FoldedStep fs = folded.get(s);
                        built.add(new ToolStepRowBlock(
                            tg.blockId() + "#step:" + fs.key(),
                            tg.msgId(),
                            tg.role(),
                            tg.blockId(),
                            fs.key(),
                            fs.isBatch(),
                            fs.category(),
                            fs.allImages(),
                            fs.entries(),
                            fs.startIndex(),
                            s == 0,
                            s == total - 1,
                            s == total - 1 ? tg.toolIds() : List.of()
                        ));
                    }
                    rows = Collections.unmodifiableList(built);
                }
                if (nextCache != null) nextCache.put(tg.blockId(), new CachedGroupRows(tg, rows));
                out.addAll(rows);
            }
        }
        return out == null ? clustered : Collections.unmodifiableList(out);
    }

    static boolean isVirtualizableExpandedGroup(ToolGroupBlock tg, BlockHostCallbacks callbacks) {
        if (tg == null || tg.items().isEmpty()) return false;
        if (ToolGroupHeadHelper.isStandaloneThinking(tg) || ToolGroupHeadHelper.isSingleToolUnwrap(tg)) return false;
        return callbacks != null ? callbacks.isToolGroupExpanded(tg.blockId()) : tg.expanded();
    }

    static boolean containsToolGroup(List<UiBlock> list, String blockId) {
        if (list == null || blockId == null || blockId.isEmpty()) return false;
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i) instanceof ToolGroupBlock tg && blockId.equals(tg.blockId())) return true;
        }
        return false;
    }

    static List<UiBlock> commitUserBubbleChanges(
        List<UiBlock> prevCommitted, List<UiBlock> currentList,
        PrependAwareUpdateCallback.BatchSnapshot snap, IntConsumer userBubbleChangedNotifier
    ) {
        ChatViewTypes.collectChangedUserBubbleIndices(
            prevCommitted, currentList, snap.singlePureInsert(),
            snap.insertPos(), snap.insertCount(), userBubbleChangedNotifier
        );
        return currentList.isEmpty() ? List.of() : currentList;
    }

    static int findBlockPosition(List<UiBlock> list, String blockId) {
        if (list == null || blockId == null || blockId.isEmpty()) return -1;
        for (int i = 0; i < list.size(); i++) {
            UiBlock b = list.get(i);
            if (b != null && blockId.equals(b.blockId())) return i;
        }
        return -1;
    }

    static void dispatchSelectionDiff(
        List<UiBlock> cur, Map<String, int[]> prev, Map<String, int[]> next, IntConsumer notifySelChanged
    ) {
        if (cur == null || prev == null || next == null || notifySelChanged == null) return;
        for (int i = 0; i < cur.size(); i++) {
            UiBlock b = cur.get(i);
            if (b == null) continue;
            String bid = b.blockId();
            if (!sameRange(prev.get(bid), next.get(bid))) notifySelChanged.accept(i);
        }
    }

    static boolean sameRange(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length < 2 || b.length < 2) return false;
        return a[0] == b[0] && a[1] == b[1];
    }
}
