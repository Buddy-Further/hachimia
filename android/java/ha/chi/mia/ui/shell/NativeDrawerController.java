package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.view.Window;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.io.File;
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
        boolean isSessionRunning(String sessionId);
        boolean isDestroyed();
        default void onOpenSessionsPage() {}
        default void onOpenBookmarksPage() {}
        default void onNavPinsChanged(List<String> pins) {}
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
    @Override public void onOpenSessionsPage() { host.onOpenSessionsPage(); }
    @Override public void onOpenBookmarksPage() { host.onOpenBookmarksPage(); }
    @Override public void onNavPinsChanged(List<String> pins) { host.onNavPinsChanged(pins); }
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

    @Override
    public void onMoveSessionToProject(SessionSummary summary) {
        if (summary == null || summary.id().isEmpty()) return;
        if (host.isSessionRunning(summary.id())) {
            toast(NativeTheme.t("这个会话还在跑，等它停下再挪"));
            return;
        }
        io.execute(() -> {
            NativeDrawerClient.ProjectsResult res = NativeDrawerClient.fetchProjects(act);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (!res.ok()) { toast(res.error()); return; }
                showMoveProjectDialog(summary, res.projects());
            });
        });
    }

    private void showMoveProjectDialog(SessionSummary summary, List<NativeDrawerClient.ProjectItem> projects) {
        NativeTheme theme = chatView.currentTheme();
        int n = projects == null ? 0 : projects.size();
        String[] labels = new String[n + 1];
        labels[0] = NativeTheme.t("不放进项目");
        for (int i = 0; i < n; i++) labels[i + 1] = projects.get(i).name();
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("移到项目（会话记录跟着挪到项目目录）"))
            .setItems(labels, (d, which) -> {
                NativeDrawerClient.ProjectItem picked = which > 0 && which <= n ? projects.get(which - 1) : null;
                String pid = picked == null ? null : picked.id();
                io.execute(() -> {
                    NativeDrawerClient.OpResult r = NativeDrawerClient.moveSession(act, summary.id(), pid);
                    ui.post(() -> {
                        if (host.isDestroyed()) return;
                        if (r.ok()) {
                            toast(picked == null
                                ? NativeTheme.t("已移出项目")
                                : NativeTheme.f("已移到「{0}」", picked.name()));
                            onRefreshSessions();
                        } else {
                            toast(r.error());
                        }
                    });
                });
            })
            .setNegativeButton(NativeTheme.t("取消"), null)
            .create();
        showStyledDialog(dlg, theme);
    }

    @Override
    public void onExportSession(SessionSummary summary) {
        if (summary == null || summary.id().isEmpty()) return;
        NativeTheme theme = chatView.currentTheme();
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("导出"))
            .setMessage(NativeTheme.t("会话记录可能含有你贴过的密钥、令牌或文件内容。导出的压缩包请只发给你信任的地方。继续？"))
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("继续"), (d, w) -> performExport(summary))
            .create();
        showStyledDialog(dlg, theme);
    }

    private void performExport(SessionSummary summary) {
        io.execute(() -> {
            NativeDrawerClient.ExportResult r = NativeDrawerClient.exportSession(act, summary.id());
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (!r.ok()) {
                    toast(NativeTheme.f("导出失败：{0}", r.error()));
                    return;
                }
                toast(NativeTheme.f("已导出 {0} 个会话：{1}", r.count(), r.file()));
                if (r.file() != null && !r.file().isEmpty()) {
                    File f = new File(r.file());
                    if (f.isFile()) {
                        try {
                            Uri uri = NativeHostBridge.shareUriFor(act, f);
                            Intent send = new Intent(Intent.ACTION_SEND)
                                .setType("application/zip")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            act.startActivity(Intent.createChooser(send, f.getName()));
                        } catch (Exception ignored) { /* 无法调起分享选择器时保留路径提示 */ }
                    }
                }
            });
        });
    }

    private static void showStyledDialog(AlertDialog dlg, NativeTheme theme) {
        Window w = dlg.getWindow();
        if (w != null && theme != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.tokens.bg2);
            bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(16f)));
            int strokePx = theme.tokens.borderCardDp > 0f
                ? Math.max(1, Math.round(theme.dpF(theme.tokens.rules.dialogStrokeDp(theme.tokens.borderCardDp)))) : 0;
            if (strokePx > 0) bg.setStroke(strokePx, theme.tokens.rules.strokeColor(theme.tokens.borderSubtle, theme.tokens));
            w.setBackgroundDrawable(bg);
        }
        ThemeDialogHelper.showZeroAnim(dlg, d -> {
            if (theme == null) return;
            TextView msgTv = dlg.findViewById(android.R.id.message);
            if (msgTv != null) { msgTv.setTypeface(theme.uiTypeface); msgTv.setIncludeFontPadding(false); }
            for (int btnId : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE }) {
                Button btn = dlg.getButton(btnId);
                if (btn != null) {
                    btn.setStateListAnimator(null);
                    btn.setTypeface(theme.uiBoldTypeface);
                    btn.setIncludeFontPadding(false);
                    btn.setTextColor(btnId == AlertDialog.BUTTON_POSITIVE ? theme.accent : theme.fgSub);
                }
            }
        });
    }

    private void toast(String msg) { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show(); }
}
