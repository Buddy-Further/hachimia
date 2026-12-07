package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * 左栏抽屉业务控制器（会话列表/分页/搜索/置顶/改名/杂项/回收站/书签），从 NativeWorkspaceController 拆分保持 ≤ 450 行。
 */
final class NativeDrawerController implements DrawerCallbacks {
    interface Host {
        String currentSessionId();
        void onSwitchToNewChat();
        void onSwitchToSession(SessionSummary summary, String searchQuery);
        void onSwitchToBookmark(DrawerModels.BookmarkItem bm);
        void onWorkspaceDirDetected(String workspaceDir);
        boolean isDestroyed();
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final SessionDrawerView drawer;
    private final NativeChatView chatView;
    private final Host host;

    private int sessionLimit = 150;
    private boolean openedInitialSession;

    NativeDrawerController(
        Activity act,
        Handler ui,
        ExecutorService io,
        SessionDrawerView drawer,
        NativeChatView chatView,
        Host host
    ) {
        this.act = act;
        this.ui = ui;
        this.io = io;
        this.drawer = drawer;
        this.chatView = chatView;
        this.host = host;
    }

    @Override public void onNewChat() { host.onSwitchToNewChat(); }
    @Override public void onSelectSession(SessionSummary summary, String searchQuery) { host.onSwitchToSession(summary, searchQuery); }

    @Override
    public void onRefreshSessions() {
        final int lim = sessionLimit;
        io.execute(() -> {
            DevBridgeClient.SessionsResult res = DevBridgeClient.fetchSessions(act, lim);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (!res.ok() || res.page() == null) {
                    drawer.setSessions(List.of(), 0, "未连上主力网关：" + res.error());
                    return;
                }
                if (!res.page().workspace().isEmpty()) host.onWorkspaceDirDetected(res.page().workspace());
                List<SessionSummary> list = res.page().sessions();
                drawer.setSessions(list, res.page().total(), "");
                if (!openedInitialSession) {
                    openedInitialSession = true;
                    if (!list.isEmpty()) host.onSwitchToSession(list.get(0), "");
                    else host.onSwitchToNewChat();
                }
            });
        });
    }

    @Override
    public void onLoadMoreSessions() {
        sessionLimit += 150;
        onRefreshSessions();
    }

    @Override
    public void onSearchSessions(String query) {
        io.execute(() -> {
            NativeDrawerClient.SearchResult r = NativeDrawerClient.searchSessions(act, query);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (r.ok() && r.page() != null) drawer.setSearchResult(query, r.page().results(), r.page().total(), "");
                else drawer.setSearchResult(query, null, 0, r.error());
            });
        });
    }

    @Override
    public void onPinSession(SessionSummary summary, boolean pin) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.pinSession(act, summary.id(), pin);
            ui.post(() -> { if (r.ok()) onRefreshSessions(); else toast("置顶失败：" + r.error()); });
        });
    }

    @Override
    public void onRenameSession(SessionSummary summary, String newTitle) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.renameSession(act, summary.id(), newTitle);
            ui.post(() -> {
                if (r.ok()) { toast("已重命名"); onRefreshSessions(); }
                else toast("重命名失败：" + r.error());
            });
        });
    }

    @Override
    public void onSetMiscSession(SessionSummary summary, boolean misc) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.setMiscSession(act, summary.id(), misc);
            ui.post(() -> { if (r.ok()) onRefreshSessions(); else toast("操作失败：" + r.error()); });
        });
    }

    @Override
    public void onTrashSession(SessionSummary summary) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.trashSession(act, summary.id());
            ui.post(() -> {
                if (r.ok()) {
                    toast("已移入回收站");
                    if (summary.id().equals(host.currentSessionId())) host.onSwitchToNewChat();
                    onRefreshSessions();
                } else {
                    toast("删除失败：" + r.error());
                }
            });
        });
    }

    @Override
    public void onClearMiscSessions(List<String> ids) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.trashSessionsBatch(act, ids);
            ui.post(() -> {
                if (r.ok()) {
                    toast("杂项已移入回收站");
                    if (ids.contains(host.currentSessionId())) host.onSwitchToNewChat();
                    onRefreshSessions();
                } else {
                    toast("清空杂项失败：" + r.error());
                }
            });
        });
    }

    @Override
    public void onLoadTrash() {
        io.execute(() -> {
            NativeDrawerClient.TrashResult r = NativeDrawerClient.fetchTrash(act);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (r.ok() && r.page() != null) drawer.setTrash(r.page().items(), r.page().keepDays(), "");
                else drawer.setTrash(List.of(), 30, r.error());
            });
        });
    }

    @Override
    public void onRestoreTrash(String id) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.restoreTrash(act, List.of(id));
            ui.post(() -> {
                if (r.ok()) { toast("已恢复"); onLoadTrash(); onRefreshSessions(); }
                else toast("恢复失败：" + r.error());
            });
        });
    }

    @Override
    public void onPurgeTrash(String id) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.purgeTrash(act, List.of(id), false);
            ui.post(() -> { if (r.ok()) { toast("已彻底删除"); onLoadTrash(); } else toast(r.error()); });
        });
    }

    @Override
    public void onEmptyTrash() {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.purgeTrash(act, List.of(), true);
            ui.post(() -> { if (r.ok()) { toast("回收站已清空"); onLoadTrash(); } else toast(r.error()); });
        });
    }

    @Override
    public void onLoadBookmarks() {
        io.execute(() -> {
            NativeDrawerClient.BookmarksResult r = NativeDrawerClient.fetchBookmarks(act, null);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (r.ok()) drawer.setBookmarks(r.items(), "");
                else drawer.setBookmarks(List.of(), r.error());
            });
        });
    }

    @Override public void onOpenBookmark(DrawerModels.BookmarkItem bm) { host.onSwitchToBookmark(bm); }

    @Override
    public void onDeleteBookmark(String bookmarkId) {
        io.execute(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.deleteBookmarks(act, List.of(bookmarkId));
            ui.post(() -> {
                if (r.ok()) { onLoadBookmarks(); chatView.controller().refreshSessionBookmarks(); }
                else toast("删除书签失败：" + r.error());
            });
        });
    }

    private void toast(String msg) { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show(); }
}
