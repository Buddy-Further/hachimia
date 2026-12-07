package ha.chi.mia.ui.shell;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.NativeSessionPage;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeChatClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.net.NativeSseClient;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 原生聊天会话数据、LRU 首屏秒开缓存、SSE 增量流帧合批、子代理联络簿懒拉取、书签与搜索精准跳转控制器。
 */
final class NativeChatController {
    private static final int PAGE_BLOCK_BUDGET = 120;
    private static final int MAX_JUMP_PAGES = 30;

    interface GlobalListener {
        void onGlobalStreamEvent(NativeStreamEvent ev);
        void onSessionAdopted(String newSessionId);
        void onAgentsUpdated();
        void onBookmarksUpdated();
        void onJumpLanded(int blockIndex, String toastMsg);
    }

    private final Context appCtx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-chat-io");
        t.setDaemon(true);
        return t;
    });
    private final Store<ChatState> store;
    private final SessionAuxCache aux = new SessionAuxCache();
    private final SessionPageCache pageCache = new SessionPageCache();
    private final ChatLivenessTracker liveness = new ChatLivenessTracker();
    private final ChatFrameBatcher batcher;
    private final Object sseLock = new Object();

    private GlobalListener globalListener;
    private NativeSseClient sseClient;
    private volatile long viewGenCounter;
    private volatile NativeTheme theme;
    private volatile boolean destroyed;

    NativeChatController(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.store = new Store<>(ChatState.initial(0L, "", "新对话"), ui::post);
        this.batcher = new ChatFrameBatcher(this.store, this.ui, (gen, next, adoptedSid, needsRefresh, needsAgents) -> {
            if (destroyed || gen != viewGenCounter) return;
            if (adoptedSid != null && !adoptedSid.isEmpty() && globalListener != null) {
                globalListener.onSessionAdopted(adoptedSid);
            }
            if (needsRefresh && !next.sessionId().isEmpty()) {
                fetchInitialPage(gen, next.sessionId(), false, null, null, true);
            }
            if (needsAgents && !next.sessionId().isEmpty()) {
                fetchSessionAgentsAsync(gen, next.sessionId());
            }
        });
    }

    public void setTheme(NativeTheme theme) { this.theme = theme; }

    void setGlobalListener(GlobalListener listener) { this.globalListener = listener; }
    Store<ChatState> store() { return store; }
    String trackedRunId() { return liveness.trackedRunId(); }
    ChatLivenessTracker liveness() { return liveness; }

    void beginPendingNewSend() { liveness.beginPendingNewSend(); }

    void cancelPendingNewSend() { liveness.cancelPendingNewSend(); }

    void setTrackedRunId(String runId) {
        List<NativeStreamEvent> replay = liveness.setTrackedRunId(runId);
        if (!replay.isEmpty()) {
            final long gen = viewGenCounter;
            for (NativeStreamEvent ev : replay) handleStreamEvent(gen, ev);
        }
    }

    void adoptSessionFromSnapshot(String sid) {
        if (sid == null || sid.isEmpty()) return;
        adoptSessionIfBlank(viewGenCounter, sid);
    }

    void openNewConversation() {
        saveCurrentToCache();
        closeSseOnly();
        liveness.reset();
        aux.clear();
        long gen = ++viewGenCounter;
        batcher.reset(gen);
        store.setState(ChatState.initial(gen, "", "新对话").withInitialPage(
            new NativeSessionPage("", "新对话", "", 1, List.of(), "0:0", false, 0L, "", Map.of())));
        startSse(gen, "", "", "");
    }

    void openSession(SessionSummary summary) { openSessionInternal(summary, null, null); }
    void openSessionWithSearch(SessionSummary summary, String query) { openSessionInternal(summary, query, null); }
    void openSessionAtBookmark(SessionSummary summary, DrawerModels.BookmarkItem bm) { openSessionInternal(summary, null, bm); }

    private void openSessionInternal(SessionSummary summary, String searchQuery, DrawerModels.BookmarkItem bm) {
        if (summary == null) return;
        saveCurrentToCache();
        closeSseOnly();
        liveness.reset();
        aux.clear();
        long gen = ++viewGenCounter;
        batcher.reset(gen);
        boolean exactJump = bm != null || (searchQuery != null && !searchQuery.trim().isEmpty());
        NativeSessionPage cached = exactJump ? null : pageCache.get(summary.id());
        if (cached != null) {
            ChatState next = ChatState.initial(gen, summary.id(), summary.title()).withInitialPage(cached);
            liveness.syncFromState(next);
            store.setState(next);
            fetchInitialPage(gen, summary.id(), false, null, null, true);
        } else {
            store.setState(ChatState.initial(gen, summary.id(), summary.title()));
            fetchInitialPage(gen, summary.id(), false, searchQuery, bm, false);
        }
        fetchSessionAuxAsync(gen, summary.id());
    }

    void reloadCurrent(boolean triggerHotReload) {
        ChatState cur = store.getState();
        if (cur.sessionId().isEmpty()) { openNewConversation(); return; }
        pageCache.invalidate(cur.sessionId());
        closeSseOnly();
        long gen = ++viewGenCounter;
        batcher.reset(gen);
        ContextUsageState preservedLimits = ContextUsageState.EMPTY.withModelLimits(
            cur.contextUsage().contextWindow(), cur.contextUsage().compactLine());
        store.setState(ChatState.initial(gen, cur.sessionId(), cur.title()).withContextUsage(preservedLimits));
        fetchInitialPage(gen, cur.sessionId(), triggerHotReload, null, null, false);
        fetchSessionAuxAsync(gen, cur.sessionId());
    }

    void reloadLatestKeepingView(Runnable onBeforeResetUi) {
        ChatState cur = store.getState();
        if (cur.sessionId().isEmpty()) return;
        pageCache.invalidate(cur.sessionId());
        closeSseOnly();
        long gen = ++viewGenCounter;
        batcher.reset(gen);
        if (onBeforeResetUi != null) onBeforeResetUi.run();
        ContextUsageState preservedLimits = ContextUsageState.EMPTY.withModelLimits(
            cur.contextUsage().contextWindow(), cur.contextUsage().compactLine());
        store.setState(ChatState.initial(gen, cur.sessionId(), cur.title()).withContextUsage(preservedLimits));
        fetchInitialPage(gen, cur.sessionId(), false, null, null, false);
    }

    void loadOlderPage(Runnable onDoneUi, Runnable onFailUi) {
        ChatState cur = store.getState();
        if (cur.loadingInitial() || cur.loadingOlder() || !cur.hasMoreOlder() || cur.sessionId().isEmpty()) {
            if (onDoneUi != null) onDoneUi.run();
            return;
        }
        final long gen = cur.viewGen();
        final String sid = cur.sessionId();
        final String cursor = cur.oldestCursor();
        store.dispatch(s -> s.viewGen() == gen ? s.withLoadingOlder(true) : s);

        io.execute(() -> {
            NativeChatClient.PageResult res = NativeChatClient.fetchSessionPage(appCtx, sid, cursor, PAGE_BLOCK_BUDGET);
            if (destroyed || gen != viewGenCounter) return;
            if (!res.ok() || res.page() == null) {
                store.dispatch(s -> s.viewGen() == gen ? s.withLoadingOlder(false) : s);
                if (onFailUi != null) ui.post(onFailUi);
            } else {
                NativeTheme t = this.theme;
                if (t != null) RichTextFormatter.prewarmBlocks(res.page().blocks(), t);
                store.dispatch(s -> s.viewGen() == gen ? s.withOlderPage(res.page()) : s);
            }
        });
    }

    void toggleToolExpanded(String blockId) { store.dispatch(s -> s.toggleToolExpanded(blockId)); }
    boolean isToolExpanded(String blockId) { return store.getState().expandedToolIds().contains(blockId); }
    List<DrawerModels.AgentRecord> agentsForToolIds(List<String> tids) { return aux.agentsForToolIds(tids); }
    boolean isMessageBookmarked(String msgId) { return aux.isMessageBookmarked(msgId); }
    List<String> bookmarkIdsForMsg(String msgId) { return aux.bookmarkIdsForMsg(msgId); }

    void refreshSessionBookmarks() {
        ChatState cur = store.getState();
        if (!cur.sessionId().isEmpty()) fetchSessionBookmarksAsync(cur.viewGen(), cur.sessionId());
    }

    public ChatState closeSession() {
        saveCurrentToCache();
        closeSseOnly();
        liveness.reset();
        aux.clear();
        long gen = ++viewGenCounter;
        batcher.reset(gen);
        ChatState cleared = new ChatState(
            gen, "", "", "", 1,
            List.of(), List.of(), Collections.emptyMap(),
            "0:0", false, false, false, false, false, "", Collections.emptySet(),
            0L, 0L, 0, ContextUsageState.EMPTY
        );
        return store.setState(cleared);
    }

    void destroy() {
        destroyed = true;
        batcher.reset(-1L);
        closeSseOnly();
        store.clearListeners();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    private void saveCurrentToCache() {
        ChatState cur = store.getState();
        if (cur.sessionId().isEmpty() || cur.loadingInitial() || cur.droppedFromBottom() > 0 || cur.blocks().isEmpty()) return;
        List<BlockReducer.PageSlice> pages = cur.pages();
        if (pages.isEmpty()) return;
        int prefix = 0;
        for (int i = 0; i < pages.size() - 1; i++) prefix += Math.max(0, pages.get(i).blockCount());
        List<UiBlock> tailBlocks = cur.blocks().subList(Math.min(prefix, cur.blocks().size()), cur.blocks().size());
        if (tailBlocks.isEmpty()) return;
        BlockReducer.PageSlice tail = pages.get(pages.size() - 1);
        pageCache.put(cur.sessionId(), new NativeSessionPage(
            cur.sessionId(), cur.title(), cur.cwd(), cur.schemaEpoch(), tailBlocks, tail.pageCursor(),
            pages.size() > 1 || cur.hasMoreOlder(), 0L, cur.liveStreaming() ? liveness.trackedRunId() : "",
            cur.toolResults(), "", 0L, cur.contextUsage().contextTokens()));
    }

    private void fetchInitialPage(long gen, String sid, boolean hotReload, String searchQuery,
                                  DrawerModels.BookmarkItem bm, boolean silentRefresh) {
        io.execute(() -> {
            if (destroyed || gen != viewGenCounter) return;
            if (hotReload) NativeChatClient.triggerDevReload(appCtx);
            NativeChatClient.PageResult res = bm != null
                ? NativeChatClient.fetchSessionPageAnchored(appCtx, sid, bm.uuid(), bm.off(), PAGE_BLOCK_BUDGET)
                : NativeChatClient.fetchSessionPage(appCtx, sid, null, PAGE_BLOCK_BUDGET);
            if (destroyed || gen != viewGenCounter) return;
            if (!res.ok() || res.page() == null) {
                if (!silentRefresh) store.dispatch(s -> s.viewGen() == gen ? s.withError(res.error()) : s);
                startSse(gen, sid, "", "");
                return;
            }
            NativeSessionPage page = res.page();
            if (bm == null) pageCache.put(sid, page);
            NativeTheme t = this.theme;
            if (t != null) RichTextFormatter.prewarmBlocks(page.blocks(), t);
            ChatState next = store.dispatch(s -> s.viewGen() != gen ? s
                : (silentRefresh ? s.withRefreshedInitialPage(page) : s.withInitialPage(page)));
            if (next.viewGen() == gen) liveness.syncFromState(next);
            String since = (!page.busBoot().isEmpty() && page.busSeq() > 0L) ? (page.busBoot() + "." + page.busSeq()) : "";
            startSse(gen, sid, since, page.liveRunId());
            if (bm != null) locateAndJumpAsync(gen, sid, next, null, bm);
            else if (searchQuery != null && !searchQuery.trim().isEmpty()) locateAndJumpAsync(gen, sid, next, searchQuery.trim(), null);
        });
    }

    private void locateAndJumpAsync(long gen, String sid, ChatState cur, String query, DrawerModels.BookmarkItem bm) {
        ChatState st = cur;
        for (int step = 0; step < MAX_JUMP_PAGES; step++) {
            if (destroyed || gen != viewGenCounter) return;
            int idx = bm != null
                ? DrawerLogic.findBookmarkBlockIndex(st.blocks(), bm.uuid(), bm.para(), bm.excerpt())
                : DrawerLogic.findSearchHitBlockIndex(st.blocks(), query);
            if (idx >= 0) {
                final int hitIdx = idx;
                String msg = bm != null ? "已定位到书签位置" : ("已定位到「" + query + "」");
                ui.post(() -> {
                    if (!destroyed && gen == viewGenCounter && globalListener != null) globalListener.onJumpLanded(hitIdx, msg);
                });
                return;
            }
            if (!st.hasMoreOlder()) break;
            NativeChatClient.PageResult older = NativeChatClient.fetchSessionPage(appCtx, sid, st.oldestCursor(), PAGE_BLOCK_BUDGET);
            if (destroyed || gen != viewGenCounter || !older.ok() || older.page() == null) break;
            NativeTheme t = this.theme;
            if (t != null) RichTextFormatter.prewarmBlocks(older.page().blocks(), t);
            st = store.dispatch(s -> s.viewGen() == gen ? s.withOlderPage(older.page()) : s);
        }
        String miss = bm != null ? "未在当前历史中找到书签位置" : ("未在最近历史中找到「" + query + "」");
        ui.post(() -> {
            if (!destroyed && gen == viewGenCounter && globalListener != null) globalListener.onJumpLanded(-1, miss);
        });
    }

    private void fetchSessionAuxAsync(long gen, String sid) {
        fetchSessionAgentsAsync(gen, sid);
        fetchSessionBookmarksAsync(gen, sid);
    }

    private void fetchSessionAgentsAsync(long gen, String sid) {
        io.execute(() -> {
            NativeActionClient.AgentsResult r = NativeActionClient.fetchAgentsLedger(appCtx, sid);
            if (destroyed || gen != viewGenCounter || !r.ok()) return;
            ui.post(() -> {
                if (destroyed || gen != viewGenCounter) return;
                aux.replaceAgents(r.agents());
                if (globalListener != null) globalListener.onAgentsUpdated();
            });
        });
    }

    private void fetchSessionBookmarksAsync(long gen, String sid) {
        io.execute(() -> {
            NativeDrawerClient.BookmarksResult r = NativeDrawerClient.fetchBookmarks(appCtx, sid);
            if (destroyed || gen != viewGenCounter || !r.ok()) return;
            ui.post(() -> {
                if (destroyed || gen != viewGenCounter) return;
                aux.replaceBookmarks(r.items());
                if (globalListener != null) globalListener.onBookmarksUpdated();
            });
        });
    }

    private void startSse(long gen, String sid, String initialSince, String skipRunId) {
        NativeSseClient toClose;
        NativeSseClient client;
        synchronized (sseLock) {
            if (destroyed || gen != viewGenCounter) return;
            toClose = sseClient;
            client = new NativeSseClient(appCtx, sid, initialSince, skipRunId, new NativeSseClient.Listener() {
                @Override public void onConnected(boolean resumed) {
                    store.dispatch(s -> s.viewGen() == gen ? s.withConnection(true) : s);
                }
                @Override public void onDisconnected(String reason) {
                    store.dispatch(s -> s.viewGen() == gen ? s.withConnection(false) : s);
                }
                @Override public void onEvent(NativeStreamEvent ev) { handleStreamEvent(gen, ev); }
            });
            sseClient = client;
        }
        if (toClose != null) toClose.close();
        client.start();
    }

    private void handleStreamEvent(long gen, NativeStreamEvent ev) {
        if (destroyed || gen != viewGenCounter || ev == null) return;
        if (globalListener != null) {
            ui.post(() -> {
                if (!destroyed && gen == viewGenCounter && globalListener != null) globalListener.onGlobalStreamEvent(ev);
            });
        }
        String sid = store.getState().sessionId();
        if (liveness.bufferIfAwaitingRun(sid, ev)) return;

        if (ev instanceof NativeStreamEvent.ResetLive) {
            batcher.enqueue(gen, ev);
        } else if (ev instanceof NativeStreamEvent.PatchBlocks pb && liveness.matchesCurrentView(sid, pb.sessionId(), pb.runId())) {
            liveness.onAcceptedEvent(pb);
            batcher.enqueue(gen, pb);
        } else if (ev instanceof NativeStreamEvent.UpdateBlock ub && liveness.matchesCurrentView(sid, ub.sessionId(), ub.runId())) {
            liveness.onAcceptedEvent(ub);
            batcher.enqueue(gen, ub);
        } else if (ev instanceof NativeStreamEvent.ResetMsg rm && liveness.matchesCurrentView(sid, rm.sessionId(), rm.runId())) {
            liveness.onAcceptedEvent(rm);
            batcher.enqueue(gen, rm);
        } else if (ev instanceof NativeStreamEvent.RunLifecycle rl && liveness.matchesCurrentView(sid, rl.sessionId(), rl.runId())) {
            liveness.onAcceptedEvent(rl);
            batcher.enqueue(gen, rl);
        } else if (ev instanceof NativeStreamEvent.Usage u && liveness.matchesCurrentView(sid, u.sessionId(), u.runId())) {
            liveness.onAcceptedEvent(u);
            batcher.enqueue(gen, u);
        } else if (ev instanceof NativeStreamEvent.Compacted c && liveness.matchesCurrentView(sid, c.sessionId(), c.runId())) {
            liveness.onAcceptedEvent(c);
            batcher.enqueue(gen, c);
        } else if (ev instanceof NativeStreamEvent.Compacting cp && liveness.matchesCurrentView(sid, cp.sessionId(), cp.runId())) {
            liveness.onAcceptedEvent(cp);
            batcher.enqueue(gen, cp);
        } else if (ev instanceof NativeStreamEvent.SessionMeta sm && !sid.isEmpty() && sid.equals(sm.sessionId()) && !sm.title().isEmpty()) {
            batcher.enqueue(gen, sm);
        } else if (ev instanceof NativeStreamEvent.BookmarksChanged bc && !sid.isEmpty() && (bc.sessionId().isEmpty() || sid.equals(bc.sessionId()))) {
            fetchSessionBookmarksAsync(gen, sid);
        } else if (ev instanceof NativeStreamEvent.SessionGone sg && !sid.isEmpty() && sid.equals(sg.sessionId())) {
            pageCache.invalidate(sg.sessionId());
            batcher.enqueue(gen, sg);
        }
    }

    private void adoptSessionIfBlank(long gen, String evSid) {
        if (evSid == null || evSid.isEmpty() || !store.getState().sessionId().isEmpty()) return;
        store.dispatch(s -> s.viewGen() == gen && s.sessionId().isEmpty() ? ChatFrameBatcher.adoptSessionId(s, evSid) : s);
        ui.post(() -> {
            if (!destroyed && gen == viewGenCounter && globalListener != null) globalListener.onSessionAdopted(evSid);
        });
    }

    private void closeSseOnly() {
        NativeSseClient c;
        synchronized (sseLock) {
            c = sseClient;
            sseClient = null;
        }
        if (c != null) c.close();
    }
}
