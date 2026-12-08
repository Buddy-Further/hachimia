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
import ha.chi.mia.ui.chat.blocks.UserBubbleClusterBinder;
import ha.chi.mia.ui.chat.blocks.UserClusterHelper;
import ha.chi.mia.ui.chat.blocks.UserImageGridBinder;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.Map;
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
            image.setTheme(t); toolGroup.setTheme(t); permCard.setTheme(t);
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
        @Override public boolean areItemsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) { return a.blockId().equals(b.blockId()); }
        @Override public boolean areContentsTheSame(@NonNull UiBlock a, @NonNull UiBlock b) { return a.equals(b); }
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

    static List<UiBlock> commitUserBubbleChanges(
        List<UiBlock> prevCommitted, List<UiBlock> currentList,
        PrependAwareUpdateCallback updateCallback, IntConsumer userBubbleChangedNotifier
    ) {
        ChatViewTypes.collectChangedUserBubbleIndices(
            prevCommitted, currentList, updateCallback.isSinglePureInsert(),
            updateCallback.lastInsertPos(), updateCallback.lastInsertCount(), userBubbleChangedNotifier
        );
        return currentList.isEmpty() ? List.of() : currentList;
    }

    static int findBlockPosition(List<UiBlock> list, String blockId) {
        if (list == null || blockId == null || blockId.isEmpty()) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (blockId.equals(list.get(i).blockId())) return i;
        }
        return -1;
    }

    static void dispatchSelectionDiff(
        List<UiBlock> cur, Map<String, int[]> prev, Map<String, int[]> next, IntConsumer notifySelChanged
    ) {
        for (int i = 0; i < cur.size(); i++) {
            String bid = cur.get(i).blockId();
            if (!sameRange(prev.get(bid), next.get(bid))) notifySelChanged.accept(i);
        }
    }

    static boolean sameRange(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length < 2 || b.length < 2) return false;
        return a[0] == b[0] && a[1] == b[1];
    }
}
