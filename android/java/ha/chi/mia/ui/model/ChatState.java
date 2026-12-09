package ha.chi.mia.ui.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 纯 JVM 聊天视图不可变状态模型（驱动 Adapter / Controller 级 Store<ChatState>）。
 * - blocksSeq / prependSeq 单调版本号避免无关元数据刷新触发重复列表差分；
 * - UI_MAX_CACHED_PAGES = 32 与 droppedFromBottom 累加保护长会话翻页与回底恢复闭环。
 */
public record ChatState(
    long viewGen,
    String sessionId,
    String title,
    String cwd,
    int schemaEpoch,
    List<UiBlock> blocks,
    List<BlockReducer.PageSlice> pages,
    Map<String, ToolResultPatch> toolResults,
    String oldestCursor,
    boolean hasMoreOlder,
    boolean loadingInitial,
    boolean loadingOlder,
    boolean liveStreaming,
    boolean sseConnected,
    String error,
    Set<String> expandedToolIds,
    long blocksSeq,
    long prependSeq,
    int droppedFromBottom,
    ContextUsageState contextUsage,
    long lastRunDurationMs,
    int lastRunOutputTokens
) {
    public static final int UI_MAX_CACHED_PAGES = 32;

    public ChatState(
        long viewGen, String sessionId, String title, String cwd, int schemaEpoch,
        List<UiBlock> blocks, List<BlockReducer.PageSlice> pages, Map<String, ToolResultPatch> toolResults,
        String oldestCursor, boolean hasMoreOlder, boolean loadingInitial, boolean loadingOlder,
        boolean liveStreaming, boolean sseConnected, String error, Set<String> expandedToolIds,
        long blocksSeq, long prependSeq, int droppedFromBottom
    ) {
        this(viewGen, sessionId, title, cwd, schemaEpoch, blocks, pages, toolResults, oldestCursor,
            hasMoreOlder, loadingInitial, loadingOlder, liveStreaming, sseConnected, error,
            expandedToolIds, blocksSeq, prependSeq, droppedFromBottom, ContextUsageState.EMPTY, 0L, 0);
    }

    public ChatState(
        long viewGen, String sessionId, String title, String cwd, int schemaEpoch,
        List<UiBlock> blocks, List<BlockReducer.PageSlice> pages, Map<String, ToolResultPatch> toolResults,
        String oldestCursor, boolean hasMoreOlder, boolean loadingInitial, boolean loadingOlder,
        boolean liveStreaming, boolean sseConnected, String error, Set<String> expandedToolIds,
        long blocksSeq, long prependSeq, int droppedFromBottom, ContextUsageState contextUsage
    ) {
        this(viewGen, sessionId, title, cwd, schemaEpoch, blocks, pages, toolResults, oldestCursor,
            hasMoreOlder, loadingInitial, loadingOlder, liveStreaming, sseConnected, error,
            expandedToolIds, blocksSeq, prependSeq, droppedFromBottom, contextUsage, 0L, 0);
    }

    public ChatState {
        sessionId = UiBlock.safe(sessionId);
        title = UiBlock.safe(title);
        cwd = UiBlock.safe(cwd);
        schemaEpoch = Math.max(1, schemaEpoch);
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        pages = pages == null ? List.of() : List.copyOf(pages);
        toolResults = toolResults == null ? Collections.emptyMap() : Map.copyOf(toolResults);
        oldestCursor = oldestCursor == null || oldestCursor.isEmpty() ? "0:0" : oldestCursor;
        error = UiBlock.safe(error);
        expandedToolIds = expandedToolIds == null
            ? Collections.emptySet()
            : Collections.unmodifiableSet(new LinkedHashSet<>(expandedToolIds));
        blocksSeq = Math.max(0L, blocksSeq);
        prependSeq = Math.max(0L, prependSeq);
        droppedFromBottom = Math.max(0, droppedFromBottom);
        contextUsage = contextUsage == null ? ContextUsageState.EMPTY : contextUsage;
        lastRunDurationMs = Math.max(0L, lastRunDurationMs);
        lastRunOutputTokens = Math.max(0, lastRunOutputTokens);
    }

    public static ChatState initial(long viewGen, String sessionId, String title) {
        return new ChatState(
            viewGen, sessionId, title, "", 1,
            List.of(), List.of(), Collections.emptyMap(),
            "0:0", false, true, false, false, false, "", Collections.emptySet(),
            0L, 0L, 0, ContextUsageState.EMPTY, 0L, 0
        );
    }

    public boolean isBlankNewConversation() {
        return sessionId.isEmpty() && !title.isEmpty() && error.isEmpty() && blocks.isEmpty()
            && !loadingInitial && !loadingOlder && !liveStreaming;
    }

    public BlockReducer.Document toDocument() {
        return new BlockReducer.Document(schemaEpoch, blocks, toolResults);
    }

    public ChatState withTurnStats(long durMs, int outTok) {
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, loadingOlder, liveStreaming, sseConnected,
            error, expandedToolIds, blocksSeq, prependSeq, droppedFromBottom,
            contextUsage, durMs >= 0L ? durMs : lastRunDurationMs, outTok >= 0 ? outTok : lastRunOutputTokens
        );
    }

    public ChatState withContextUsage(ContextUsageState next) {
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, loadingOlder, liveStreaming, sseConnected,
            error, expandedToolIds, blocksSeq, prependSeq, droppedFromBottom, next,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState withInitialPage(NativeSessionPage page) {
        List<BlockReducer.PageSlice> nextPages = List.of(new BlockReducer.PageSlice(page.cursor(), page.blocks().size()));
        boolean streaming = !page.liveRunId().isEmpty();
        return new ChatState(
            viewGen, page.id().isEmpty() ? sessionId : page.id(),
            page.title().isEmpty() ? title : page.title(),
            page.cwd(), page.schemaEpoch(),
            page.blocks(), nextPages, page.toolResults(),
            page.cursor(), page.hasMore(),
            false, false, streaming, sseConnected, "", expandedToolIds,
            blocksSeq + 1L, prependSeq, 0,
            contextUsage.withPageTokens(page.contextTokens()),
            page.lastRunDurationMs(), streaming ? 0 : page.lastRunOutputTokens()
        );
    }

    /** 静默刷新首屏页：若用户已上滑加载更多历史页（pages > 1）则保留现有块与分页，仅同步元数据。 */
    public ChatState withRefreshedInitialPage(NativeSessionPage page) {
        boolean streaming = !page.liveRunId().isEmpty();
        String nextSid = page.id().isEmpty() ? sessionId : page.id();
        String nextTitle = page.title().isEmpty() ? title : page.title();
        ContextUsageState nextCtx = contextUsage.withPageTokens(page.contextTokens());
        long nextDur = page.lastRunDurationMs() > 0L ? page.lastRunDurationMs() : lastRunDurationMs;
        int nextOut = page.lastRunOutputTokens() > 0 ? page.lastRunOutputTokens() : lastRunOutputTokens;
        if (pages.size() > 1) {
            return new ChatState(viewGen, nextSid, nextTitle, page.cwd().isEmpty() ? cwd : page.cwd(),
                Math.max(schemaEpoch, page.schemaEpoch()), blocks, pages, toolResults, oldestCursor, hasMoreOlder,
                false, loadingOlder, streaming, sseConnected, "", expandedToolIds, blocksSeq, prependSeq, droppedFromBottom,
                nextCtx, nextDur, nextOut);
        }
        List<BlockReducer.PageSlice> nextPages = List.of(new BlockReducer.PageSlice(page.cursor(), page.blocks().size()));
        long nextBlocksSeq = !page.blocks().equals(blocks) ? (blocksSeq + 1L) : blocksSeq;
        return new ChatState(viewGen, nextSid, nextTitle, page.cwd(), page.schemaEpoch(),
            page.blocks(), nextPages, page.toolResults(), page.cursor(), page.hasMore(),
            false, false, streaming, sseConnected, "", expandedToolIds, nextBlocksSeq, prependSeq, 0,
            nextCtx, nextDur, nextOut);
    }

    public ChatState withOlderPage(NativeSessionPage older) {
        BlockReducer.Document merged = BlockReducer.prependOlderPage(toDocument(), older);
        int added = Math.max(0, merged.blocks().size() - blocks.size());
        java.util.ArrayList<BlockReducer.PageSlice> nextPages = new java.util.ArrayList<>(pages.size() + 1);
        nextPages.add(new BlockReducer.PageSlice(older.cursor(), added));
        nextPages.addAll(pages);
        BlockReducer.PagedWindow trimmed = BlockReducer.trimPagesFromBottom(
            merged.blocks(), nextPages, older.cursor(), older.hasMore(), UI_MAX_CACHED_PAGES
        );
        Map<String, ToolResultPatch> nextResults = BlockReducer.pruneToolResults(
            merged.blocks(), trimmed.blocks(), merged.toolResults(), BlockReducer.MAX_UNMATCHED_TOOL_RESULTS
        );
        int nextDropped = droppedFromBottom + trimmed.droppedFromBottom();
        return new ChatState(
            viewGen, sessionId, title, cwd, merged.schemaEpoch(),
            trimmed.blocks(), trimmed.pages(), nextResults,
            trimmed.oldestCursor(), trimmed.hasMoreOlder(),
            false, false, liveStreaming, sseConnected, "", expandedToolIds,
            blocksSeq + 1L, prependSeq + 1L, nextDropped, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState withDocument(BlockReducer.Document doc, boolean streaming) {
        boolean unchanged = sameBlockList(doc.blocks(), blocks);
        long nextBlocksSeq = unchanged ? blocksSeq : (blocksSeq + 1L);
        return new ChatState(
            viewGen, sessionId, title, cwd, doc.schemaEpoch(),
            doc.blocks(), pages, doc.toolResults(),
            oldestCursor, hasMoreOlder, loadingInitial, loadingOlder,
            streaming, sseConnected, error, expandedToolIds,
            nextBlocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    /** 倒序判等：流式补丁 99% 落在尾块，O(1) 命中差异避免顺扫数千历史块。 */
    private static boolean sameBlockList(List<UiBlock> a, List<UiBlock> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = a.size() - 1; i >= 0; i--) {
            if (!Objects.equals(a.get(i), b.get(i))) return false;
        }
        return true;
    }

    public ChatState withLoadingOlder(boolean flag) {
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, flag, liveStreaming, sseConnected, error, expandedToolIds,
            blocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState withError(String err) {
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            false, false, liveStreaming, sseConnected, UiBlock.safe(err), expandedToolIds,
            blocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState withConnection(boolean connected) {
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, loadingOlder, liveStreaming, connected, error, expandedToolIds,
            blocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState withTitle(String nextTitle) {
        return new ChatState(
            viewGen, sessionId, nextTitle == null || nextTitle.isEmpty() ? title : nextTitle,
            cwd, schemaEpoch, blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, loadingOlder, liveStreaming, sseConnected, error, expandedToolIds,
            blocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    public ChatState toggleToolExpanded(String blockId) {
        LinkedHashSet<String> next = new LinkedHashSet<>(expandedToolIds);
        if (!next.remove(blockId)) next.add(blockId);
        return new ChatState(
            viewGen, sessionId, title, cwd, schemaEpoch,
            blocks, pages, toolResults, oldestCursor, hasMoreOlder,
            loadingInitial, loadingOlder, liveStreaming, sseConnected, error, next,
            blocksSeq, prependSeq, droppedFromBottom, contextUsage,
            lastRunDurationMs, lastRunOutputTokens
        );
    }

    /** 标量版本号前置 O(1) 判等，避免流式热路径上 Store.dispatch 对数千 UiBlock 做深 equals。 */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ChatState other)) return false;
        return viewGen == other.viewGen
            && blocksSeq == other.blocksSeq
            && prependSeq == other.prependSeq
            && schemaEpoch == other.schemaEpoch
            && hasMoreOlder == other.hasMoreOlder
            && loadingInitial == other.loadingInitial
            && loadingOlder == other.loadingOlder
            && liveStreaming == other.liveStreaming
            && sseConnected == other.sseConnected
            && droppedFromBottom == other.droppedFromBottom
            && lastRunDurationMs == other.lastRunDurationMs
            && lastRunOutputTokens == other.lastRunOutputTokens
            && Objects.equals(sessionId, other.sessionId)
            && Objects.equals(title, other.title)
            && Objects.equals(cwd, other.cwd)
            && Objects.equals(oldestCursor, other.oldestCursor)
            && Objects.equals(error, other.error)
            && Objects.equals(contextUsage, other.contextUsage)
            && Objects.equals(expandedToolIds, other.expandedToolIds)
            && Objects.equals(pages, other.pages)
            && (blocks == other.blocks || Objects.equals(blocks, other.blocks))
            && (toolResults == other.toolResults || Objects.equals(toolResults, other.toolResults));
    }
}
