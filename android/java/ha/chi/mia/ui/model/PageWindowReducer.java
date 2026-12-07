package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 纯 JVM 页窗口滑窗裁剪器（从 BlockReducer 拆分，严禁引入 android.* / org.json.*）。
 * 保持 BlockReducer.PageSlice 与 BlockReducer.PagedWindow 公共类型不变。
 */
public final class PageWindowReducer {
    private PageWindowReducer() {}

    /** 按页边界从底部裁剪至最多 maxPages 页（向上翻看旧页时控制窗口上限）。 */
    public static BlockReducer.PagedWindow trimPagesFromBottom(
        List<UiBlock> blocks,
        List<BlockReducer.PageSlice> pages,
        String oldestCursor,
        boolean hasMoreOlder,
        int maxPages
    ) {
        int cap = Math.max(1, maxPages);
        List<UiBlock> safeBlocks = blocks == null ? List.of() : blocks;
        if (pages == null || pages.size() <= cap) {
            return new BlockReducer.PagedWindow(
                safeBlocks,
                pages == null ? List.of() : pages,
                oldestCursor,
                hasMoreOlder,
                0
            );
        }
        List<BlockReducer.PageSlice> keptPages = new ArrayList<>(pages.subList(0, cap));
        int keepBlocks = 0;
        for (BlockReducer.PageSlice p : keptPages) keepBlocks += Math.max(0, p.blockCount());
        keepBlocks = Math.min(keepBlocks, safeBlocks.size());
        int dropped = Math.max(0, safeBlocks.size() - keepBlocks);
        List<UiBlock> keptBlocks = new ArrayList<>(safeBlocks.subList(0, keepBlocks));
        return new BlockReducer.PagedWindow(
            Collections.unmodifiableList(keptBlocks),
            Collections.unmodifiableList(keptPages),
            oldestCursor,
            hasMoreOlder,
            dropped
        );
    }

    /** 按页边界从顶部裁剪至最多 maxPages 页（向最新方向扩展窗口时的对称裁剪辅助）。 */
    public static BlockReducer.PagedWindow trimPagesFromTop(
        List<UiBlock> blocks,
        List<BlockReducer.PageSlice> pages,
        String oldestCursor,
        boolean hasMoreOlder,
        int maxPages
    ) {
        int cap = Math.max(1, maxPages);
        List<UiBlock> safeBlocks = blocks == null ? List.of() : blocks;
        if (pages == null || pages.size() <= cap) {
            return new BlockReducer.PagedWindow(
                safeBlocks,
                pages == null ? List.of() : pages,
                oldestCursor,
                hasMoreOlder,
                0
            );
        }
        int dropPages = pages.size() - cap;
        int dropBlocks = 0;
        for (int i = 0; i < dropPages; i++) dropBlocks += Math.max(0, pages.get(i).blockCount());
        dropBlocks = Math.min(dropBlocks, safeBlocks.size());
        List<BlockReducer.PageSlice> keptPages = new ArrayList<>(pages.subList(dropPages, pages.size()));
        List<UiBlock> keptBlocks = new ArrayList<>(safeBlocks.subList(dropBlocks, safeBlocks.size()));
        String nextCursor = keptPages.isEmpty() ? oldestCursor : keptPages.get(0).pageCursor();
        return new BlockReducer.PagedWindow(
            Collections.unmodifiableList(keptBlocks),
            Collections.unmodifiableList(keptPages),
            nextCursor,
            true,
            0
        );
    }
}
