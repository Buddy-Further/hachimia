package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.Window;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.ui.drawer.DrawerCallbacks;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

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
        default void onProjectMoved(String movedSid, String nextCwd) {}
        boolean isSessionRunning(String sessionId);
        boolean isDestroyed();
        default void onOpenSessionsPage() {}
        default void onOpenBookmarksPage() {}
        default void onNavPinsChanged(List<String> pins) {}
    }

    private static final String PREF_UI = "hachimia_native_ui";
    private static final String KEY_ACTIVE_SID = "active_sid";

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final SessionDrawerView drawer;
    private final NativeChatView chatView;
    private final Host host;

    private int sessionLimit = 150;
    private volatile List<SessionSummary> cachedSessions = List.of();
    private boolean openedInitialSession;
    private boolean userActedBeforeBoot;
    private AlertDialog activeDialog;
    private final AtomicLong refreshTicket = new AtomicLong();
    private final Runnable delayedRefreshTask = this::onRefreshSessions;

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

    List<SessionSummary> cachedSessions() { return cachedSessions; }

    @Override public void onNewChat() { host.onSwitchToNewChat(); }
    @Override public void onOpenSessionsPage() { host.onOpenSessionsPage(); }
    @Override public void onOpenBookmarksPage() { host.onOpenBookmarksPage(); }
    @Override public void onNavPinsChanged(List<String> pins) { host.onNavPinsChanged(pins); }
    @Override public void onSelectSession(SessionSummary summary, String searchQuery) { host.onSwitchToSession(summary, searchQuery); }

    void dismissDialogs() {
        if (activeDialog != null) {
            try { activeDialog.dismiss(); } catch (Exception ignored) { /* 窗口已摘除时忽略关闭异常 */ }
            activeDialog = null;
        }
    }

    private void runIo(Runnable task) {
        if (host.isDestroyed() || io.isShutdown()) return;
        try {
            io.execute(task);
        } catch (RejectedExecutionException ignored) { /* 控制器销毁并发期间忽略迟到提交 */ }
    }

    private void postUi(Runnable task) {
        ui.post(() -> {
            if (!host.isDestroyed()) task.run();
        });
    }

    void markUserActed() {
        userActedBeforeBoot = true;
        openedInitialSession = true;
    }

    void noteActiveSession(String sid) {
        try {
            act.getSharedPreferences(PREF_UI, android.content.Context.MODE_PRIVATE)
                .edit().putString(KEY_ACTIVE_SID, sid == null ? "" : sid).apply();
        } catch (RuntimeException ignored) { /* 测试或无上下文环境忽略持久化 */ }
    }

    void scheduleRefreshSessions(long delayMs) {
        if (host.isDestroyed()) return;
        ui.removeCallbacks(delayedRefreshTask);
        if (delayMs <= 0L) onRefreshSessions();
        else ui.postDelayed(delayedRefreshTask, delayMs);
    }

    @Override
    public void onRefreshSessions() {
        ui.removeCallbacks(delayedRefreshTask);
        final long ticket = refreshTicket.incrementAndGet();
        final int lim = sessionLimit;
        runIo(() -> {
            DevBridgeClient.SessionsResult res = DevBridgeClient.fetchSessions(act, lim);
            postUi(() -> {
                if (ticket != refreshTicket.get()) return;
                if (!res.ok() || res.page() == null) {
                    drawer.setSessions(List.of(), 0, "未连上主力网关：" + res.error());
                    return;
                }
                if (!res.page().workspace().isEmpty()) host.onWorkspaceDirDetected(res.page().workspace());
                List<SessionSummary> list = res.page().sessions();
                cachedSessions = list == null ? List.of() : List.copyOf(list);
                drawer.setSessions(list, res.page().total(), "");
                if (!openedInitialSession) {
                    openedInitialSession = true;
                    boolean hasPref = false;
                    String savedSid = "";
                    try {
                        var sp = act.getSharedPreferences(PREF_UI, android.content.Context.MODE_PRIVATE);
                        hasPref = sp.contains(KEY_ACTIVE_SID);
                        savedSid = sp.getString(KEY_ACTIVE_SID, "");
                    } catch (RuntimeException ignored) { /* 无持久化偏好时按首次启动处理 */ }
                    DrawerLogic.BootSessionDecision dec = DrawerLogic.resolveBootSession(savedSid, hasPref, list, userActedBeforeBoot);
                    if (dec.action() == DrawerLogic.BootAction.OPEN_SESSION && dec.session() != null) {
                        host.onSwitchToSession(dec.session(), "");
                    } else if (dec.action() == DrawerLogic.BootAction.OPEN_NEW_CHAT) {
                        host.onSwitchToNewChat();
                    }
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
        runIo(() -> {
            NativeDrawerClient.SearchResult r = NativeDrawerClient.searchSessions(act, query);
            postUi(() -> {
                if (r.ok() && r.page() != null) drawer.setSearchResult(query, r.page().results(), r.page().total(), "");
                else drawer.setSearchResult(query, null, 0, r.error());
            });
        });
    }

    @Override
    public void onPinSession(SessionSummary summary, boolean pin) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.pinSession(act, summary.id(), pin);
            postUi(() -> { if (r.ok()) onRefreshSessions(); else toast("置顶失败：" + r.error()); });
        });
    }

    @Override
    public void onRenameSession(SessionSummary summary, String newTitle) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.renameSession(act, summary.id(), newTitle);
            postUi(() -> {
                if (r.ok()) { toast("已重命名"); onRefreshSessions(); }
                else toast("重命名失败：" + r.error());
            });
        });
    }

    @Override
    public void onSetMiscSession(SessionSummary summary, boolean misc) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.setMiscSession(act, summary.id(), misc);
            postUi(() -> { if (r.ok()) onRefreshSessions(); else toast("操作失败：" + r.error()); });
        });
    }

    @Override
    public void onTrashSession(SessionSummary summary) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.trashSession(act, summary.id());
            postUi(() -> {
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

    static boolean shouldLeaveCurrentAfterBatchTrash(String currentSessionId, NativeDrawerClient.BatchTrashResult r) {
        return r != null && r.ok() && currentSessionId != null && !currentSessionId.isEmpty()
            && r.done() != null && r.done().contains(currentSessionId);
    }

    static String formatBatchTrashToast(NativeDrawerClient.BatchTrashResult r) {
        if (r == null || !r.ok()) {
            String err = r == null ? "" : r.error();
            return NativeTheme.f("清空杂项失败：{0}", err.isEmpty() ? NativeTheme.t("未知错误") : NativeTheme.t(err));
        }
        if (r.failedCount() == 0) return NativeTheme.t("杂项已移入回收站");
        int done = r.doneCount(), busy = r.busyCount(), gone = r.goneCount();
        if (gone == 0) return NativeTheme.f("{0} 个已删除，{1} 个正在生成没删", done, busy);
        if (busy == 0) return NativeTheme.f("{0} 个已删除，{1} 个已不存在或无法删除", done, gone);
        return NativeTheme.f("{0} 个已删除，{1} 个正在生成没删，{2} 个已不存在", done, busy, gone);
    }

    @Override
    public void onClearMiscSessions(List<String> ids) {
        runIo(() -> {
            NativeDrawerClient.BatchTrashResult r = NativeDrawerClient.trashSessionsBatchDetailed(act, ids);
            postUi(() -> {
                toast(formatBatchTrashToast(r));
                if (r.ok()) {
                    if (shouldLeaveCurrentAfterBatchTrash(host.currentSessionId(), r)) host.onSwitchToNewChat();
                    onRefreshSessions();
                }
            });
        });
    }

    @Override
    public void onLoadTrash() {
        runIo(() -> {
            NativeDrawerClient.TrashResult r = NativeDrawerClient.fetchTrash(act);
            postUi(() -> {
                if (r.ok() && r.page() != null) drawer.setTrash(r.page().items(), r.page().keepDays(), "");
                else drawer.setTrash(List.of(), 30, r.error());
            });
        });
    }

    @Override
    public void onRestoreTrash(String id) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.restoreTrash(act, List.of(id));
            postUi(() -> {
                if (r.ok()) { toast("已恢复"); onLoadTrash(); onRefreshSessions(); }
                else toast("恢复失败：" + r.error());
            });
        });
    }

    @Override
    public void onPurgeTrash(String id) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.purgeTrash(act, List.of(id), false);
            postUi(() -> { if (r.ok()) { toast("已彻底删除"); onLoadTrash(); } else toast(r.error()); });
        });
    }

    @Override
    public void onEmptyTrash() {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.purgeTrash(act, List.of(), true);
            postUi(() -> { if (r.ok()) { toast("回收站已清空"); onLoadTrash(); } else toast(r.error()); });
        });
    }

    @Override
    public void onLoadBookmarks() {
        runIo(() -> {
            NativeDrawerClient.BookmarksResult r = NativeDrawerClient.fetchBookmarks(act, null);
            postUi(() -> {
                if (r.ok()) drawer.setBookmarks(r.items(), "");
                else drawer.setBookmarks(List.of(), r.error());
            });
        });
    }

    @Override public void onOpenBookmark(DrawerModels.BookmarkItem bm) { host.onSwitchToBookmark(bm); }

    @Override
    public void onDeleteBookmark(String bookmarkId) {
        runIo(() -> {
            NativeDrawerClient.OpResult r = NativeDrawerClient.deleteBookmarks(act, List.of(bookmarkId));
            postUi(() -> {
                if (r.ok()) { onLoadBookmarks(); chatView.controller().refreshSessionBookmarks(); }
                else toast("删除书签失败：" + r.error());
            });
        });
    }

    @Override
    public void onMoveSessionToProject(SessionSummary summary) {
        if (host.isDestroyed() || summary == null || summary.id().isEmpty()) return;
        if (host.isSessionRunning(summary.id())) {
            toast(NativeTheme.t("这个会话还在跑，等它停下再挪"));
            return;
        }
        runIo(() -> {
            NativeDrawerClient.ProjectsResult res = NativeDrawerClient.fetchProjects(act);
            postUi(() -> {
                if (!res.ok()) { toast(res.error()); return; }
                showMoveProjectDialog(summary, res.projects(), res.workspace());
            });
        });
    }

    private void showMoveProjectDialog(
        SessionSummary summary, List<NativeDrawerClient.ProjectItem> projects, String defaultWorkspace
    ) {
        if (host.isDestroyed()) return;
        NativeTheme theme = chatView.currentTheme();
        int n = projects == null ? 0 : projects.size();
        String[] labels = new String[n + 1];
        labels[0] = NativeTheme.t("不放进项目");
        for (int i = 0; i < n; i++) labels[i + 1] = projects.get(i).name();
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("移到项目（会话记录跟着挪到项目目录）"))
            .setItems(labels, (d, which) -> {
                if (host.isDestroyed()) return;
                NativeDrawerClient.ProjectItem picked = which > 0 && which <= n ? projects.get(which - 1) : null;
                String pid = picked == null ? null : picked.id();
                runIo(() -> {
                    NativeDrawerClient.MoveResult r = NativeDrawerClient.moveSessionWithCwd(act, summary.id(), pid);
                    postUi(() -> {
                        if (r.ok()) {
                            toast(picked == null
                                ? NativeTheme.t("已移出项目")
                                : NativeTheme.f("已移到「{0}」", picked.name()));
                            String nextCwd = !r.cwd().isEmpty() ? r.cwd() : (picked != null ? picked.path() : defaultWorkspace);
                            host.onProjectMoved(summary.id(), nextCwd == null ? "" : nextCwd);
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
        if (host.isDestroyed() || summary == null || summary.id().isEmpty()) return;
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
        runIo(() -> {
            NativeDrawerClient.ExportResult r = NativeDrawerClient.exportSession(act, summary.id());
            postUi(() -> {
                if (!r.ok()) {
                    toast(NativeTheme.f("导出失败：{0}", r.error()));
                    return;
                }
                toast(NativeTheme.f("已导出 {0} 个会话：{1}", r.count(), r.file()));
                if (r.file() != null && !r.file().isEmpty()) {
                    NativePathRouteHelper.shareFile(act, r.file(), "application/zip");
                }
            });
        });
    }

    private void showStyledDialog(AlertDialog dlg, NativeTheme theme) {
        dismissDialogs();
        activeDialog = dlg;
        dlg.setOnDismissListener(d -> { if (activeDialog == dlg) activeDialog = null; });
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
