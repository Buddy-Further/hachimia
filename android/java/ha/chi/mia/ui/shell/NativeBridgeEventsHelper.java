package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerCallbacks;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.theme.UiToast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 宿主事件、WebView 偏好订阅与 BRIDGE_ONLY 通知/分享接收器（抽离自 NativeWorkspaceShell）。
 */
public final class NativeBridgeEventsHelper implements NativeHostBridge.BridgeShellReceiver {
    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final WorkspaceColumns columns;
    private final NativeChatView chatView;
    private final ComposerView composerView;
    private final NativeWorkspaceController controller;
    private final NativeUiSyncHelper uiSync;
    private final UiPrefsStore.Listener prefsListener = this::onSurfacePrefChanged;
    private volatile boolean destroyed;

    NativeBridgeEventsHelper(
        Activity act,
        WorkspaceColumns columns,
        NativeChatView chatView,
        ComposerView composerView,
        NativeWorkspaceController controller,
        NativeUiSyncHelper uiSync
    ) {
        this.act = act;
        this.columns = columns;
        this.chatView = chatView;
        this.composerView = composerView;
        this.controller = controller;
        this.uiSync = uiSync;
        applyColdStartPrefs();
        UiPrefsStore.addListener(prefsListener);
        NativeHostBridge.registerBridgeShellReceiver(this);
    }

    void applyColdStartPrefs() {
        composerView.setEnterKeyMode(UiPrefsStore.getString(act, "cc.enterKey", ""));
        UiMotion.setMode(UiPrefsStore.getString(act, "cc.motion", "auto"));
        columns.setFoldPref(UiPrefsStore.getString(act, "cc_lay_fold", ""));
        NativeSessionMetaSync meta = controller.metaSync();
        meta.setQbWarnPref(UiPrefsStore.getString(act, "cc.qbWarn", ""));
        meta.setQbWarnedPref(UiPrefsStore.getString(act, "cc.qbWarned", ""));
    }

    private void onSurfacePrefChanged(String key, String value) {
        if (destroyed || key == null) return;
        Runnable apply = () -> {
            if (destroyed) return;
            switch (key) {
                case "cc.enterKey" -> composerView.setEnterKeyMode(value);
                case "cc.motion" -> UiMotion.setMode(value);
                case "cc.qbWarn" -> controller.metaSync().setQbWarnPref(value);
                case "cc.qbWarned" -> controller.metaSync().setQbWarnedPref(value);
                case "cc_lay_fold" -> columns.setFoldPref(value);
                case "cc.ui" -> { if (uiSync != null) uiSync.applyUiJson(value); }
                default -> { /* 其余偏好不需宿主联动 */ }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run();
        else ui.post(apply);
    }

    @Override
    public void openSessionFromNotification(String sessionId) {
        if (destroyed || sessionId == null || sessionId.isEmpty()) return;
        ui.post(() -> {
            if (!destroyed) {
                controller.onSwitchToSession(new SessionSummary(sessionId, "", 0L, 0L, false, 0, ""), "");
            }
        });
    }

    @Override
    public void insertDraftText(String text) {
        if (destroyed || text == null || text.isEmpty()) return;
        ui.post(() -> {
            if (destroyed) return;
            String cur = composerView.currentInputText();
            String merged = cur.isEmpty() ? text : (cur + (cur.endsWith(" ") ? "" : " ") + text);
            composerView.setInputText(merged, true);
        });
    }

    @Override
    public void attachSharedPaths(List<String> paths) {
        if (destroyed || paths == null || paths.isEmpty()) return;
        ui.post(() -> {
            if (destroyed) return;
            String owner = composerView.captureOwnerToken();
            for (String p : paths) {
                if (p != null && !p.isEmpty()) {
                    composerView.addAttachment(owner, new ComposerModels.AttachmentItem(p, "", "", 0L, false));
                }
            }
        });
    }

    public String captureShareOwner() {
        return composerView.captureOwnerToken();
    }

    public void insertShareDraft(String ownerToken, String text) {
        if (destroyed || text == null || text.isEmpty()) return;
        final String owner = ownerToken == null ? "" : ownerToken;
        Runnable apply = () -> {
            if (destroyed) return;
            if (owner.isEmpty()) {
                String cur = composerView.currentInputText();
                String merged = cur.isEmpty() ? text : (cur + (cur.endsWith(" ") ? "" : " ") + text);
                composerView.setInputText(merged, true);
            } else {
                composerView.appendAwayDraftText(owner, text);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run();
        else ui.post(apply);
    }

    public void adjustShareUploadingCount(String ownerToken, int delta) {
        if (destroyed || delta == 0) return;
        Runnable apply = () -> {
            if (!destroyed) composerView.adjustUploadingCount(ownerToken, delta);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run();
        else ui.post(apply);
    }

    public void attachSharedItems(String ownerToken, List<NativeHostBridge.UploadedGatewayFile> items) {
        if (destroyed || items == null || items.isEmpty()) return;
        final String owner = ownerToken == null ? "" : ownerToken;
        Runnable apply = () -> {
            if (destroyed) return;
            String targetOwner = owner.isEmpty() ? composerView.captureOwnerToken() : owner;
            List<ComposerModels.AttachmentItem> valid = new ArrayList<>(items.size());
            for (NativeHostBridge.UploadedGatewayFile it : items) {
                if (it != null && it.path() != null && !it.path().isEmpty()) {
                    valid.add(new ComposerModels.AttachmentItem(
                        it.path(), it.name(), it.kind(), it.size(), it.size() > ComposerModels.BIG_ATTACH_BYTES));
                }
            }
            if (valid.isEmpty()) return;
            if (!composerView.isCurrentOwner(targetOwner)) {
                composerView.draftStore().putAway(composerView.resolveStorageSessionId(targetOwner), "", valid);
                UiToast.show(act, chatView.currentTheme(), valid.size() == 1
                    ? NativeTheme.t("附件已放入原会话草稿")
                    : NativeTheme.f("{0} 个文件已附加到刚才那个会话的草稿", valid.size()));
                return;
            }
            for (ComposerModels.AttachmentItem item : valid) composerView.addAttachment(targetOwner, item);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run();
        else ui.post(apply);
    }

    @Override
    public void attachSharedItems(List<NativeHostBridge.UploadedGatewayFile> items) {
        attachSharedItems("", items);
    }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        UiPrefsStore.removeListener(prefsListener);
        NativeHostBridge.unregisterBridgeShellReceiver(this);
    }

    static NativeDrawerClient.ProjectItem findProjectById(List<NativeDrawerClient.ProjectItem> list, String id) {
        if (list == null || id == null || id.isEmpty()) return null;
        for (NativeDrawerClient.ProjectItem p : list) if (id.equals(p.id())) return p;
        return null;
    }

    static NativeDrawerClient.ProjectItem projectByCwd(List<NativeDrawerClient.ProjectItem> list, String cwd) {
        String c = normPath(cwd);
        if (c.isEmpty() || list == null) return null;
        NativeDrawerClient.ProjectItem best = null;
        int bestLen = -1;
        for (NativeDrawerClient.ProjectItem p : list) {
            String r = normPath(p.path());
            if (!r.isEmpty() && (c.equals(r) || c.startsWith(r + "/")) && r.length() > bestLen) {
                best = p; bestLen = r.length();
            }
        }
        return best;
    }

    private static String normPath(String p) {
        if (p == null) return "";
        String s = p.trim();
        if (s.equals("/sdcard")) s = "/storage/emulated/0";
        else if (s.startsWith("/sdcard/")) s = "/storage/emulated/0" + s.substring(7);
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static void openProjectPicker(
        Activity act, Handler ui, ExecutorService io, NativeChatView chatView, ComposerView composer,
        NativeSessionMetaSync meta, String sid, boolean sessionRunning, BiConsumer<String, String> onMoved
    ) {
        if (!sid.isEmpty() && sessionRunning) {
            UiToast.show(act, chatView.currentTheme(), NativeTheme.t("这个会话还在跑，等它停下再挪"));
            return;
        }
        if (io.isShutdown()) return;
        io.execute(() -> {
            NativeDrawerClient.ProjectsResult r = NativeDrawerClient.fetchProjects(act);
            ui.post(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                if (r.ok()) meta.applyProjectsSnapshot(r.projects(), r.workspace());
                if (!sid.equals(chatView.controller().store().getState().sessionId())) return;
                List<NativeDrawerClient.ProjectItem> list = meta.cachedProjects();
                if (list.isEmpty()) { UiToast.show(act, chatView.currentTheme(), NativeTheme.t("项目") + ": 0"); return; }
                NativeDrawerClient.ProjectItem active = sid.isEmpty()
                    ? findProjectById(list, meta.draftProjectId())
                    : projectByCwd(list, meta.effectiveSessionCwd(sid));
                showProjectPickerDialog(act, chatView.currentTheme(), list, active != null ? active.id() : meta.draftProjectId(),
                    !sid.isEmpty(), pid -> applyProjectSelection(act, ui, io, chatView, composer, meta, sid, pid, onMoved));
            });
        });
    }

    private static void applyProjectSelection(
        Activity act, Handler ui, ExecutorService io, NativeChatView chatView, ComposerView composer,
        NativeSessionMetaSync meta, String expectedSid, String pid, BiConsumer<String, String> onMoved
    ) {
        NativeDrawerClient.ProjectItem chosen = findProjectById(meta.cachedProjects(), pid);
        if (expectedSid.isEmpty()) {
            if (!chatView.controller().store().getState().sessionId().isEmpty()) return;
            String nextCwd = chosen != null ? chosen.path() : meta.defaultWorkspace();
            if (chosen == null) meta.clearDraftProject();
            else meta.setDraftProject(chosen.id(), chosen.path(), chosen.name());
            if (!nextCwd.isEmpty()) composer.setWorkspaceDir(nextCwd);
            meta.refreshSessionModel(true);
            if (onMoved != null) onMoved.accept("", nextCwd);
            return;
        }
        if (io.isShutdown()) return;
        io.execute(() -> {
            NativeDrawerClient.MoveResult r = NativeDrawerClient.moveSessionWithCwd(act, expectedSid, pid);
            ui.post(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                if (!r.ok()) {
                    UiToast.show(act, chatView.currentTheme(), r.error().isEmpty() ? NativeTheme.t("操作失败") : r.error());
                    return;
                }
                String nextCwd = !r.cwd().isEmpty() ? r.cwd() : (chosen != null ? chosen.path() : "");
                UiToast.show(act, chatView.currentTheme(), chosen != null ? NativeTheme.f("已移到「{0}」", chosen.name()) : NativeTheme.t("已移出项目"));
                if (onMoved != null) {
                    onMoved.accept(expectedSid, nextCwd);
                } else if (expectedSid.equals(chatView.controller().store().getState().sessionId())) {
                    meta.applyMovedProject(expectedSid, nextCwd);
                    meta.refreshSessionModel(true);
                }
            });
        });
    }

    static void showProjectPickerDialog(
        Activity act, NativeTheme theme, List<NativeDrawerClient.ProjectItem> projects,
        String activeProjectId, boolean activeSession, Consumer<String> onSelect
    ) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        String[] labels = new String[1 + (projects == null ? 0 : projects.size())];
        String[] ids = new String[labels.length];
        boolean noneActive = activeProjectId == null || activeProjectId.isEmpty();
        labels[0] = (noneActive ? "✓ " : "") + NativeTheme.t("不放进项目");
        ids[0] = "";
        if (projects != null) {
            for (int i = 0; i < projects.size(); i++) {
                NativeDrawerClient.ProjectItem p = projects.get(i);
                boolean sel = p.id().equals(activeProjectId);
                labels[1 + i] = (sel ? "✓ " : "") + p.name();
                ids[1 + i] = p.id();
            }
        }
        String title = NativeTheme.t(activeSession ? "移到项目（会话记录跟着挪到项目目录）" : "项目");
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(title)
            .setItems(labels, (d, which) -> {
                if (which >= 0 && which < ids.length && onSelect != null) onSelect.accept(ids[which]);
            })
            .setNegativeButton(NativeTheme.t("取消"), null)
            .create();
        ThemeDialogHelper.showZeroAnim(dlg, null);
    }

    static ComposerCallbacks composerProxy(NativeWorkspaceController[] ref, ComposerCallbacks base) {
        return new ComposerCallbacks() {
            private NativeWorkspaceController c() { return ref[0]; }
            @Override public void onSendMessage(String t, List<ComposerModels.AttachmentItem> a, String i, String m) { base.onSendMessage(t, a, i, m); }
            @Override public void onAbortRun() { base.onAbortRun(); }
            @Override public void onPickFiles() { base.onPickFiles(); }
            @Override public void onTakePhoto() { base.onTakePhoto(); }
            @Override public void onTakeScreenshot() { base.onTakeScreenshot(); }
            @Override public void onQuickAllowPerm(String p) { base.onQuickAllowPerm(p); }
            @Override public void onBatchAllowPerms(List<String> ps) { base.onBatchAllowPerms(ps); }
            @Override public void onJumpToPerm(String p) { base.onJumpToPerm(p); }
            @Override public void onStopBgTask(String t) { base.onStopBgTask(t); }
            @Override public void onQueuePromote(String q) { base.onQueuePromote(q); }
            @Override public void onQueueRemove(String q) { base.onQueueRemove(q); }
            @Override public void onQueueClear(List<String> qs) { base.onQueueClear(qs); }
            @Override public void onInterruptedContinue(LiveStatusModels.InterruptedRun r) { base.onInterruptedContinue(r); }
            @Override public void onInterruptedResend(LiveStatusModels.InterruptedRun r) { base.onInterruptedResend(r); }
            @Override public void onInterruptedDismiss(String id) { base.onInterruptedDismiss(id); }
            @Override public void onChangePermMode(String m) { base.onChangePermMode(m); }
            @Override public void onLoadModelsCatalog(String b, Consumer<ComposerModels.ModelsCatalog> cb) { base.onLoadModelsCatalog(b, cb); }
            @Override public void onSelectSessionModel(String p, String m, String e, boolean r) { base.onSelectSessionModel(p, m, e, r); }
            @Override public void onQuerySlashCommands(Consumer<List<ComposerModels.SlashCommandItem>> cb) { base.onQuerySlashCommands(cb); }
            @Override public void onQueryFiles(String d, String q, Consumer<ComposerCodec.FilesPage> cb) { base.onQueryFiles(d, q, cb); }
            @Override public void onOpenQuotaHint() { base.onOpenQuotaHint(); }
            @Override public void onNewSession() { base.onNewSession(); }
            @Override public void onOpenCapabilities() { base.onOpenCapabilities(); }
            @Override public void onOpenUsagePage() { base.onOpenUsagePage(); }
            @Override public boolean onBrowseFiles() { return base.onBrowseFiles(); }
            @Override public void onPreviewAttachment(ComposerModels.AttachmentItem att) { base.onPreviewAttachment(att); }
            @Override public boolean onLoadAttachmentThumb(String p, int px, Consumer<Bitmap> cb) { return base.onLoadAttachmentThumb(p, px, cb); }
            @Override public void onTakeScreenshotDelayed(int delaySec) { base.onTakeScreenshotDelayed(delaySec); }
            @Override public void onProjectClick() { if (c() != null) c().onProjectClick(); }
            @Override public void onReceiveContentUris(List<Uri> uris) { if (c() != null) c().onReceiveContentUris(uris); }
        };
    }

    public static String parseMovedSessionIdFromApiPath(String apiPath) {
        if (apiPath == null) return "";
        int q = apiPath.indexOf('?');
        String clean = q >= 0 ? apiPath.substring(0, q) : apiPath;
        final String prefix = "/api/sessions/", suffix = "/move";
        if (!clean.startsWith(prefix) || !clean.endsWith(suffix)) return "";
        String raw = clean.substring(prefix.length(), clean.length() - suffix.length());
        if (raw.isEmpty() || raw.indexOf('/') >= 0) return "";
        try { return java.net.URLDecoder.decode(raw, "UTF-8"); }
        catch (IllegalArgumentException | java.io.UnsupportedEncodingException bad) { return raw; }
    }

    static void handleSessionsMoved(
        NativeWorkspaceController ctrl, NativeChatController chat,
        NativeSessionMetaSync meta, NativeStreamEvent.SessionsChanged sc
    ) {
        if (sc == null || !"move".equals(sc.op())) return;
        String cur = ctrl.currentSessionId();
        for (String sid : sc.ids()) {
            if (sid == null || sid.isEmpty()) continue;
            if (sid.equals(cur)) {
                if (!sc.cwd().isEmpty()) ctrl.onProjectMoved(sid, sc.cwd());
                else { meta.clearActiveSessionCwdOverride(); chat.refreshMovedSession(sid, c -> ctrl.onProjectMoved(sid, c)); }
            } else {
                chat.invalidateCachedSession(sid);
            }
        }
    }

    static void handleSurfaceMovedApi(
        NativeWorkspaceController ctrl, NativeChatController chat,
        NativeSessionMetaSync meta, String apiPath
    ) {
        String sid = parseMovedSessionIdFromApiPath(apiPath);
        if (sid.isEmpty()) return;
        if (sid.equals(ctrl.currentSessionId())) {
            meta.clearActiveSessionCwdOverride();
            chat.refreshMovedSession(sid, c -> ctrl.onProjectMoved(sid, c));
        } else {
            chat.invalidateCachedSession(sid);
        }
    }

    static void handleProjectDeletedApi(
        NativeWorkspaceController ctrl, NativeDrawerController drawerCtrl,
        NativeSessionMetaSync meta, String apiPath
    ) {
        if (apiPath == null || !apiPath.contains("withDir=1")) return;
        drawerCtrl.onRefreshSessions();
        String delPath = "";
        int idx = apiPath.indexOf("path=");
        if (idx >= 0) {
            String raw = apiPath.substring(idx + 5);
            int amp = raw.indexOf('&');
            if (amp >= 0) raw = raw.substring(0, amp);
            try { delPath = java.net.URLDecoder.decode(raw, "UTF-8"); }
            catch (IllegalArgumentException | java.io.UnsupportedEncodingException ignored) { /* 保留原路径 */ delPath = raw; }
        }
        String sid = ctrl.currentSessionId();
        String curCwd = sid.isEmpty() ? meta.draftProjectPath() : meta.effectiveSessionCwd(sid);
        if (!delPath.isEmpty() && !curCwd.isEmpty() && sameOrChildPath(curCwd, delPath)) {
            ctrl.onSwitchToNewChat();
        }
    }

    private static boolean sameOrChildPath(String path, String base) {
        String p = normStoragePath(path), b = normStoragePath(base);
        return !b.isEmpty() && (p.equals(b) || p.startsWith(b + "/"));
    }

    private static String normStoragePath(String s) {
        String t = s == null ? "" : s.trim();
        while (t.length() > 1 && t.endsWith("/")) t = t.substring(0, t.length() - 1);
        if (t.equals("/sdcard")) return "/storage/emulated/0";
        if (t.startsWith("/sdcard/")) return "/storage/emulated/0" + t.substring(7);
        return t;
    }
}
