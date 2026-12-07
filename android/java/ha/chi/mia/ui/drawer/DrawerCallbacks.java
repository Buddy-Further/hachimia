package ha.chi.mia.ui.drawer;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;

import java.util.List;

/**
 * 左栏原生抽屉向宿主 ui/shell 派发的业务动作回调（严格遵守 ui/drawer 禁依赖 ui/net 红线）。
 */
public interface DrawerCallbacks {
    void onNewChat();
    void onSelectSession(SessionSummary summary, String searchQuery);
    void onRefreshSessions();
    void onLoadMoreSessions();
    void onSearchSessions(String query);
    void onPinSession(SessionSummary summary, boolean pin);
    void onRenameSession(SessionSummary summary, String newTitle);
    void onSetMiscSession(SessionSummary summary, boolean misc);
    void onTrashSession(SessionSummary summary);
    void onClearMiscSessions(List<String> ids);
    void onLoadTrash();
    void onRestoreTrash(String id);
    void onPurgeTrash(String id);
    void onEmptyTrash();
    void onLoadBookmarks();
    void onOpenBookmark(DrawerModels.BookmarkItem bm);
    void onDeleteBookmark(String bookmarkId);
}
