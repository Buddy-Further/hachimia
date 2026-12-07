package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * P2 左栏纯原生会话抽屉（替换 P0 临时列表）：
 * - 对话列表（时间分组 + 折叠记忆 + 置顶/杂项 + 实时状态徽章 + 长按/⋯菜单）
 * - 全文搜索（本地标题即时过滤 + 300ms 防抖服务端全文搜索 + 点击精准跳回命中消息）
 * - 回收站（恢复 / 彻底删除 / 清空回收站）与书签页（按会话分组 + 精准回跳 + 删除）
 */
public final class SessionDrawerView extends LinearLayout implements DrawerListAdapter.RowListener {
    public enum Mode { SESSIONS, BOOKMARKS, TRASH }

    private static final String PREF_FOLD = "native_drawer_fold_v1";

    private final Context ctx;
    private final DrawerCallbacks callbacks;
    private final SharedPreferences foldPref;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private NativeTheme theme;

    private final DrawerChromeViews chrome;
    private final RecyclerView rv;
    private final DrawerListAdapter adapter;

    private Mode mode = Mode.SESSIONS;
    private String filter = "all";
    private String activeSessionId = "";
    private String searchQuery = "";
    private List<SessionSummary> sessions = List.of();
    private int totalSessions;
    private List<DrawerModels.SearchHit> searchHits;
    private int searchTotal;
    private String searchError = "";
    private List<DrawerModels.TrashItem> trashItems = List.of();
    private int trashKeepDays = 30;
    private List<DrawerModels.BookmarkItem> bookmarks = List.of();
    private LiveStatusModels.LiveSnapshot liveSnapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private List<String> visibleMiscIds = List.of();
    private final Map<String, Boolean> foldState = new HashMap<>();
    private int insetL, insetT, insetR, insetB;

    private final Runnable fireSearchTask = this::triggerDeferredSearch;

    private void triggerDeferredSearch() {
        String q = searchQuery.trim();
        if (!q.isEmpty() && callbacks != null) callbacks.onSearchSessions(q);
    }

    public SessionDrawerView(Context ctx, NativeTheme theme, String headerTitle, DrawerCallbacks callbacks) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        this.callbacks = callbacks;
        this.foldPref = ctx.getApplicationContext().getSharedPreferences(PREF_FOLD, Context.MODE_PRIVATE);
        setOrientation(VERTICAL);

        chrome = new DrawerChromeViews(ctx, theme, headerTitle, this, new DrawerChromeViews.Listener() {
            @Override public void onNewChat() { if (callbacks != null) callbacks.onNewChat(); }
            @Override public void onRefresh() { refreshCurrentTab(); }
            @Override public void onSwitchMode(Mode target) { switchMode(target); }
            @Override public void onSearchTextChanged(String q) { handleSearchChanged(q); }
            @Override public void onFilterSelected(String key) {
                if (!filter.equals(key)) {
                    filter = key;
                    chrome.syncFilterStyles(filter);
                    rebuildRows();
                }
            }
            @Override public void onEmptyTrash() {
                DrawerDialogs.confirmEmptyTrash(ctx, SessionDrawerView.this.theme, trashItems.size(), callbacks);
            }
        });

        rv = new RecyclerView(ctx);
        rv.setLayoutManager(new LinearLayoutManager(ctx));
        rv.setItemAnimator(null);
        rv.setClipToPadding(false);
        adapter = new DrawerListAdapter(theme, this);
        rv.setAdapter(adapter);
        addView(rv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        applyInsetsPadding();
        applyTheme(theme);
    }

    private void handleSearchChanged(String q) {
        searchQuery = q;
        searchHits = null;
        searchError = "";
        ui.removeCallbacks(fireSearchTask);
        if (!searchQuery.trim().isEmpty()) ui.postDelayed(fireSearchTask, 300L);
        rebuildRows();
    }

    public void applySystemInsets(int left, int top, int right, int bottom) {
        int nl = Math.max(0, left), nt = Math.max(0, top), nr = Math.max(0, right), nb = Math.max(0, bottom);
        if (nl == insetL && nt == insetT && nr == insetR && nb == insetB) return;
        insetL = nl;
        insetT = nt;
        insetR = nr;
        insetB = nb;
        applyInsetsPadding();
    }

    private void applyInsetsPadding() {
        chrome.applyInsets(insetL, insetT, insetR);
        rv.setPadding(theme.dp(10) + insetL, theme.dp(2), theme.dp(10) + insetR, theme.dp(16) + insetB);
    }

    public void setActiveSessionId(String sid) {
        String next = sid == null ? "" : sid;
        if (!next.equals(activeSessionId)) {
            activeSessionId = next;
            adapter.setActiveSessionIdImmediate(next);
            rebuildRows();
        }
    }

    public void setSessions(List<SessionSummary> list, int total, String statusMsg) {
        this.sessions = list == null ? List.of() : List.copyOf(list);
        this.totalSessions = Math.max(total, this.sessions.size());
        chrome.setStatusText(statusMsg);
        if (mode == Mode.SESSIONS) rebuildRows();
    }

    public void setSearchResult(String query, List<DrawerModels.SearchHit> hits, int total, String error) {
        if (!searchQuery.trim().equals(query == null ? "" : query.trim())) return;
        this.searchHits = hits;
        this.searchTotal = total;
        this.searchError = error == null ? "" : error;
        if (mode == Mode.SESSIONS) rebuildRows();
    }

    public void setTrash(List<DrawerModels.TrashItem> items, int keepDays, String error) {
        this.trashItems = items == null ? List.of() : List.copyOf(items);
        this.trashKeepDays = keepDays > 0 ? keepDays : 30;
        chrome.setStatusText(error != null && !error.isEmpty() ? ("回收站读取失败：" + error) : "");
        if (mode == Mode.TRASH) rebuildRows();
    }

    public void setBookmarks(List<DrawerModels.BookmarkItem> items, String error) {
        this.bookmarks = items == null ? List.of() : List.copyOf(items);
        chrome.setStatusText(error != null && !error.isEmpty() ? ("书签读取失败：" + error) : "");
        if (mode == Mode.BOOKMARKS) rebuildRows();
    }

    public void setLiveSnapshot(LiveStatusModels.LiveSnapshot snap) {
        this.liveSnapshot = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        if (mode == Mode.SESSIONS) rebuildRows();
    }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        setBackgroundColor(theme.bg);
        chrome.applyTheme(theme, mode, filter);
        adapter.updateTheme(theme);
    }

    public void destroy() { ui.removeCallbacksAndMessages(null); }

    private void switchMode(Mode next) {
        if (mode == next) return;
        mode = next;
        chrome.updateModeVisibility(mode, !searchQuery.trim().isEmpty());
        chrome.syncTabStyles(mode);
        refreshCurrentTab();
        rebuildRows();
    }

    public void refreshCurrentTab() {
        if (callbacks == null) return;
        if (mode == Mode.SESSIONS) {
            if (!searchQuery.trim().isEmpty()) callbacks.onSearchSessions(searchQuery.trim());
            else callbacks.onRefreshSessions();
        } else if (mode == Mode.TRASH) {
            callbacks.onLoadTrash();
        } else {
            callbacks.onLoadBookmarks();
        }
    }

    private void rebuildRows() {
        if (mode == Mode.TRASH) {
            chrome.updateTrashBar(trashKeepDays, trashItems.isEmpty());
            adapter.submitList(DrawerRowBuilder.buildTrashRows(trashItems));
            return;
        }
        if (mode == Mode.BOOKMARKS) {
            adapter.submitList(DrawerRowBuilder.buildBookmarkRows(bookmarks, sessions));
            return;
        }
        boolean searching = !searchQuery.trim().isEmpty();
        chrome.setFilterBarVisible(!searching);
        DrawerRowBuilder.SessionBuildResult res = DrawerRowBuilder.buildSessionRows(
            sessions, totalSessions, activeSessionId, filter, searchQuery,
            searchHits, searchTotal, searchError, liveSnapshot, this::isGroupFolded
        );
        chrome.updateLiveCount(res.liveCount());
        visibleMiscIds = res.clearableMiscIds();
        adapter.submitList(res.rows());
    }

    private boolean isGroupFolded(String key) {
        Boolean cached = foldState.get(key);
        if (cached != null) return cached;
        boolean val = foldPref.getBoolean(key, key.startsWith("m:"));
        foldState.put(key, val);
        return val;
    }

    @Override
    public void onToggleGroup(String groupKey) {
        boolean next = !isGroupFolded(groupKey);
        foldState.put(groupKey, next);
        foldPref.edit().putBoolean(groupKey, next).apply();
        rebuildRows();
    }

    @Override public void onClearMiscClicked() { DrawerDialogs.confirmClearMisc(ctx, theme, visibleMiscIds, trashKeepDays, callbacks); }
    @Override public void onSessionClicked(SessionSummary summary, boolean hasHit) {
        if (callbacks != null) callbacks.onSelectSession(summary, hasHit ? searchQuery.trim() : "");
    }
    @Override public void onSessionMenuClicked(SessionSummary summary) { DrawerDialogs.showSessionMenu(ctx, theme, summary, callbacks); }
    @Override public void onRestoreTrash(String id) { if (callbacks != null) callbacks.onRestoreTrash(id); }
    @Override public void onPurgeTrash(String id) { DrawerDialogs.confirmPurgeSingle(ctx, theme, id, callbacks); }
    @Override public void onBookmarkClicked(DrawerModels.BookmarkItem item) { if (callbacks != null) callbacks.onOpenBookmark(item); }
    @Override public void onDeleteBookmark(String id) { if (callbacks != null) callbacks.onDeleteBookmark(id); }
    @Override public void onLoadMoreClicked() { if (callbacks != null) callbacks.onLoadMoreSessions(); }
}
