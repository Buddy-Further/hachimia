package ha.chi.mia.ui.chat.core;

import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.MsgProseBlock;
import ha.chi.mia.ui.model.NoteBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.model.TableBlock;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UiBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * ChatAdapter 积木视图类型常量、分派、标签、RecycledViewPool 容量配置与零 HashMap 用户气泡边界变更计算。
 */
public final class ChatViewTypes {
    public static final int VT_UNKNOWN      = 0;
    public static final int VT_MSG_HEADER   = 1;
    public static final int VT_PARAGRAPH    = 2;
    public static final int VT_MSG_PROSE    = 3;
    public static final int VT_CODE         = 4;
    public static final int VT_TABLE        = 5;
    public static final int VT_MATH         = 6;
    public static final int VT_IMAGE        = 7;
    public static final int VT_TOOL_GROUP   = 8;
    public static final int VT_PERM_CARD    = 9;
    public static final int VT_NOTE         = 10;
    public static final int VT_DIVIDER      = 11;
    public static final int VT_MSG_FOOTER   = 12;
    public static final int VT_PARA_USER    = 13;
    public static final int VT_PARA_HEADING = 14;
    public static final int VT_PARA_LIST    = 15;
    public static final int VT_PARA_QUOTE   = 16;
    public static final int VT_LIVE_FOOTER  = 17;

    private ChatViewTypes() {}

    /** 纯 JVM 可测段落子视图类型分流（隔离 user / heading / list / quote / body 复用池）。 */
    public static int paragraphViewType(String role, String variant) {
        if ("quote".equals(variant)) return VT_PARA_QUOTE;
        if ("user".equals(role)) return VT_PARA_USER;
        if ("heading".equals(variant)) return VT_PARA_HEADING;
        if ("list".equals(variant) || "task".equals(variant)) return VT_PARA_LIST;
        return VT_PARAGRAPH;
    }

    public static int viewTypeFor(UiBlock b) {
        if (b instanceof MsgHeaderBlock) return VT_MSG_HEADER;
        if (b instanceof ParagraphBlock pb) return paragraphViewType(pb.role(), pb.variant());
        if (b instanceof MsgProseBlock) return VT_MSG_PROSE;
        if (b instanceof CodeBlock) return VT_CODE;
        if (b instanceof TableBlock) return VT_TABLE;
        if (b instanceof MathBlock) return VT_MATH;
        if (b instanceof ImageBlock) return VT_IMAGE;
        if (b instanceof ToolGroupBlock) return VT_TOOL_GROUP;
        if (b instanceof PermCardBlock) return VT_PERM_CARD;
        if (b instanceof NoteBlock) return VT_NOTE;
        if (b instanceof DividerBlock) return VT_DIVIDER;
        if (b instanceof MsgFooterBlock) return VT_MSG_FOOTER;
        return VT_UNKNOWN;
    }

    public static String typeLabel(int vt) {
        return switch (vt) {
            case VT_MSG_HEADER   -> "msg_header";
            case VT_PARAGRAPH    -> "paragraph";
            case VT_PARA_USER    -> "para_user";
            case VT_PARA_HEADING -> "para_heading";
            case VT_PARA_LIST    -> "para_list";
            case VT_PARA_QUOTE   -> "para_quote";
            case VT_MSG_PROSE    -> "msg_prose";
            case VT_CODE       -> "code";
            case VT_TABLE      -> "table";
            case VT_MATH       -> "math";
            case VT_IMAGE      -> "image";
            case VT_TOOL_GROUP -> "tool_group";
            case VT_PERM_CARD  -> "perm_card";
            case VT_NOTE       -> "note";
            case VT_DIVIDER    -> "divider";
            case VT_MSG_FOOTER -> "msg_footer";
            case VT_LIVE_FOOTER -> "live_footer";
            default            -> "unknown";
        };
    }

    public static void configurePool(RecyclerView.RecycledViewPool pool) {
        if (pool == null) return;
        pool.setMaxRecycledViews(VT_PARAGRAPH, 32);
        pool.setMaxRecycledViews(VT_PARA_LIST, 24);
        pool.setMaxRecycledViews(VT_PARA_USER, 16);
        pool.setMaxRecycledViews(VT_PARA_HEADING, 16);
        pool.setMaxRecycledViews(VT_PARA_QUOTE, 12);
        pool.setMaxRecycledViews(VT_MSG_PROSE, 16);
        pool.setMaxRecycledViews(VT_IMAGE, 12);
        pool.setMaxRecycledViews(VT_TOOL_GROUP, 12);
        pool.setMaxRecycledViews(VT_MSG_HEADER, 12);
        pool.setMaxRecycledViews(VT_MSG_FOOTER, 12);
        pool.setMaxRecycledViews(VT_CODE, 10);
        pool.setMaxRecycledViews(VT_NOTE, 10);
        pool.setMaxRecycledViews(VT_TABLE, 8);
        pool.setMaxRecycledViews(VT_MATH, 8);
        pool.setMaxRecycledViews(VT_DIVIDER, 8);
        pool.setMaxRecycledViews(VT_PERM_CARD, 6);
        pool.setMaxRecycledViews(VT_LIVE_FOOTER, 2);
    }

    static boolean isUserBubbleParagraph(UiBlock block) {
        return block instanceof ParagraphBlock pb
            && "user".equals(pb.role())
            && !"quote".equals(pb.variant())
            && !pb.msgId().isEmpty();
    }

    /** 纯 JVM 可测便捷重载：返回用户气泡合并标记发生变化的当前列表索引列表。 */
    public static List<Integer> collectChangedUserBubbleIndices(
        List<UiBlock> prevList,
        List<UiBlock> cur,
        boolean isSinglePureInsert,
        int insertPos,
        int insertCount
    ) {
        List<Integer> changed = new ArrayList<>();
        collectChangedUserBubbleIndices(prevList, cur, isSinglePureInsert, insertPos, insertCount, changed::add);
        return changed;
    }

    /**
     * 零 HashMap 收集用户气泡合并标记变化索引：
     * - Case 0（任一为空）：O(1) 返回；
     * - Case 1（单次纯插入，覆盖 100% Prepend 与 Tail Append）：O(1) 最多检查 insert 两侧 2 个边界项，0 分配；
     * - Case 2（多操作/删除/移动/修改回退）：公共前缀/后缀窄窗扫描（无 HashMap）。
     */
    public static void collectChangedUserBubbleIndices(
        List<UiBlock> prevList,
        List<UiBlock> cur,
        boolean isSinglePureInsert,
        int insertPos,
        int insertCount,
        IntConsumer onChanged
    ) {
        if (prevList == null || cur == null || prevList.isEmpty() || cur.isEmpty() || onChanged == null) return;
        int oldSize = prevList.size();
        int newSize = cur.size();

        if (isSinglePureInsert) {
            int leftIdx = insertPos - 1;
            if (leftIdx >= 0 && leftIdx < oldSize && leftIdx < newSize && isUserBubbleParagraph(cur.get(leftIdx))) {
                int oldFlags = ChatAdapter.computeUserBubbleGroupFlags(prevList, leftIdx);
                int newFlags = ChatAdapter.computeUserBubbleGroupFlags(cur, leftIdx);
                if (oldFlags != newFlags) onChanged.accept(leftIdx);
            }
            int rightIdx = insertPos + insertCount;
            int oldRightIdx = insertPos;
            if (rightIdx >= 0 && rightIdx < newSize && oldRightIdx >= 0 && oldRightIdx < oldSize
                    && isUserBubbleParagraph(cur.get(rightIdx))) {
                int oldFlags = ChatAdapter.computeUserBubbleGroupFlags(prevList, oldRightIdx);
                int newFlags = ChatAdapter.computeUserBubbleGroupFlags(cur, rightIdx);
                if (oldFlags != newFlags) onChanged.accept(rightIdx);
            }
            return;
        }

        int prefix = 0;
        while (prefix < oldSize && prefix < newSize && prevList.get(prefix).equals(cur.get(prefix))) {
            prefix++;
        }
        if (prefix == oldSize && prefix == newSize) return;

        int oldTail = oldSize - 1;
        int newTail = newSize - 1;
        while (oldTail >= prefix && newTail >= prefix && prevList.get(oldTail).equals(cur.get(newTail))) {
            oldTail--;
            newTail--;
        }

        int newStart = Math.max(0, prefix - 1);
        int newEnd = Math.min(newSize - 1, newTail + 1);
        int oldStart = Math.max(0, prefix - 1);
        int oldEnd = Math.min(oldSize - 1, oldTail + 1);

        for (int i = newStart; i <= newEnd; i++) {
            UiBlock curBlock = cur.get(i);
            if (!isUserBubbleParagraph(curBlock)) continue;
            String bid = curBlock.blockId();
            if (bid.isEmpty()) continue;
            int oldIdx = -1;
            for (int j = oldStart; j <= oldEnd; j++) {
                if (bid.equals(prevList.get(j).blockId())) {
                    oldIdx = j;
                    break;
                }
            }
            if (oldIdx >= 0 && isUserBubbleParagraph(prevList.get(oldIdx))) {
                int oldFlags = ChatAdapter.computeUserBubbleGroupFlags(prevList, oldIdx);
                int newFlags = ChatAdapter.computeUserBubbleGroupFlags(cur, i);
                if (oldFlags != newFlags) onChanged.accept(i);
            }
        }
    }
}
