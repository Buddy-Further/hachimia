package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.WorkspaceDirPolicy;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.store.Store;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.UiPrefsStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** 会话模型、权限模式、额度与上下文上限同步器（≤ 450 行）。 */
public final class NativeSessionMetaSync {
    public record ResendResult(
        boolean restoreProject, String projectId, String projectPath, String projectName,
        boolean restorePin, Map<String, String> pin, boolean showTextCutNotice
    ) {
        static final ResendResult NONE = new ResendResult(false, "", "", "", false, Map.of(), false);
    }
    public static ResendResult planInterruptedResend(String curSid, LiveStatusModels.InterruptedRun run,
            List<NativeDrawerClient.ProjectItem> projects, boolean hasText) {
        return InterruptedResendHelper.plan(curSid, run, projects, hasText);
    }
    interface Host {
        boolean isDestroyed();
        String currentSessionId();
        void applyGlobalPermissionMode(String mode);
        default void onProjectMoved(String movedSid, String nextCwd) {}
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Host host;

    private static final long[] QUOTA_RETRY_DELAYS_MS = { 4500L, 10000L };
    private static final long RESUME_QUOTA_THROTTLE_MS = 5000L;
    private static final long SSE_QUOTA_DEBOUNCE_MS = 800L;
    private static final int QUOTA_REFRESH_TIMEOUT_MS = 25_000;

    private ComposerModels.SessionModelInfo modelInfo = ComposerModels.SessionModelInfo.EMPTY;
    private ComposerModels.QuotaBrief quotaBrief = ComposerModels.QuotaBrief.EMPTY;
    private Map<String, Object> pendingNewPin;
    private String lastModelSyncSid;
    private long lastModelSyncGen = -1L, modelRead, quotaRead;
    private String lastModel = "";
    private String serverModel = "";
    private String serverProvider = "";
    private String lastLoginBody = "";
    private String qbWarnPref = "", qbWarnedPref = "";
    private String draftProjectId = "", draftProjectName = "", draftProjectPath = "", defaultWorkspace = "";
    private String activeSessionOverrideSid = "", activeSessionOverrideCwd = "";
    private List<NativeDrawerClient.ProjectItem> cachedProjects = List.of();
    private int quotaRetryAttempt;
    private long lastQuotaFetchAtMs;
    private final Runnable quotaRetryTask;
    private final Runnable quotaDebounceTask;

    NativeSessionMetaSync(Activity act, Handler ui, ExecutorService io, NativeChatView chatView, ComposerView composer, Host host) {
        this.act = act; this.ui = ui; this.io = io; this.chatView = chatView; this.composer = composer; this.host = host;
        this.quotaRetryTask = () -> { if (!this.host.isDestroyed()) fetchQuotaAsync(false, false); };
        this.quotaDebounceTask = () -> { if (!this.host.isDestroyed()) fetchQuotaAsync(false, false); };
    }

    ComposerModels.SessionModelInfo modelInfo() { return modelInfo; }
    ComposerModels.QuotaBrief quotaBrief() { return quotaBrief; }

    void setLastModel(String model) {
        String next = model == null ? "" : model;
        if (next.equals(lastModel)) return;
        lastModel = next;
        reparseQuotaForCurrentModel();
    }

    void setServerModel(String model, String provider) {
        String nextM = model == null ? "" : model.trim();
        String nextP = provider == null ? "" : provider.trim();
        if (nextM.equals(serverModel) && nextP.equals(serverProvider)) return;
        serverModel = nextM;
        serverProvider = nextP;
        lastModel = resolvedActiveModel(modelInfo);
        composer.updateModelAndQuota(modelInfo, quotaBrief, applicableServerModel(modelInfo));
        reparseQuotaForCurrentModel();
    }

    private String applicableServerModel(ComposerModels.SessionModelInfo info) {
        if (serverModel.isEmpty()) return "";
        if (info == null || info.provider().isEmpty() || serverProvider.isEmpty()
            || info.provider().equals(serverProvider)) {
            return serverModel;
        }
        return "";
    }

    private String resolvedActiveModel(ComposerModels.SessionModelInfo info) {
        if (info == null) return serverModel;
        String eff = info.effectiveModelName(applicableServerModel(info));
        return "默认".equals(eff) ? "" : eff;
    }

    void destroy() {
        ui.removeCallbacks(quotaRetryTask);
        ui.removeCallbacks(quotaDebounceTask);
    }

    private void reparseQuotaForCurrentModel() {
        if (lastLoginBody.isEmpty()) return;
        try {
            ComposerModels.QuotaBrief qb = ComposerCodec.parseLoginQuota(lastLoginBody, lastModel);
            if (qb.hasData()) {
                quotaBrief = qb;
                composer.updateModelAndQuota(modelInfo, quotaBrief, applicableServerModel(modelInfo));
                chatView.refreshContextBar();
            }
        } catch (Exception ignored) { /* 保留已有额度 */ }
    }

    void setQbWarnPref(String v) { qbWarnPref = v == null ? "" : v; }
    void setQbWarnedPref(String v) { qbWarnedPref = v == null ? "" : v; }
    void clearPendingNewPin() { pendingNewPin = null; }

    void setDraftProject(String id, String path, String name) {
        draftProjectId = id == null ? "" : id.trim();
        draftProjectPath = path == null ? "" : path.trim();
        draftProjectName = name == null ? "" : name.trim();
        syncProjectPill();
    }

    void clearDraftProject() {
        draftProjectId = ""; draftProjectName = ""; draftProjectPath = "";
        syncProjectPill();
    }

    void setActiveSessionCwdOverride(String sid, String cwd) {
        activeSessionOverrideSid = sid == null ? "" : sid;
        activeSessionOverrideCwd = cwd == null ? "" : cwd;
    }

    void clearActiveSessionCwdOverride() {
        activeSessionOverrideSid = "";
        activeSessionOverrideCwd = "";
    }

    String effectiveSessionCwd(String sid) {
        if (sid != null && !sid.isEmpty() && sid.equals(activeSessionOverrideSid)) return activeSessionOverrideCwd;
        return chatView.controller().store().getState().cwd();
    }

    void reconcileStoreCwd(String sid, String prevStoreCwd, String nextStoreCwd) {
        if (WorkspaceDirPolicy.shouldClearCwdOverrideOnStoreUpdate(sid, prevStoreCwd, nextStoreCwd, activeSessionOverrideSid, activeSessionOverrideCwd)) {
            clearActiveSessionCwdOverride();
        }
    }

    String applyMovedProject(String sid, String nextCwd) {
        String safe = nextCwd == null ? "" : nextCwd;
        setActiveSessionCwdOverride(sid, safe);
        String compCwd = !safe.isEmpty() ? safe : defaultWorkspace;
        if (!compCwd.isEmpty()) composer.setWorkspaceDir(compCwd);
        syncProjectPill();
        return compCwd;
    }

    String pendingProjectIdForSend(String ownerSid) {
        return (ownerSid == null || ownerSid.isEmpty()) && !draftProjectId.isEmpty() ? draftProjectId : null;
    }

    Map<String, Object> pendingNewPinForSend(String ownerSid) {
        if (ownerSid != null && !ownerSid.isEmpty()) return null;
        return pendingNewPin == null ? null : new LinkedHashMap<>(pendingNewPin);
    }

    void refreshSessionModel() {
        refreshSessionModel(false);
    }

    void refreshSessionModel(boolean force) {
        Store<ChatState> store = chatView.controller().store();
        ChatState snap = store.getState();
        final String sid = snap.sessionId();
        final long capturedGen = snap.viewGen();
        if (!force && capturedGen == lastModelSyncGen && sid.equals(lastModelSyncSid)) {
            return;
        }
        lastModelSyncSid = sid;
        lastModelSyncGen = capturedGen;
        final long ticket = ++modelRead;
        final Map<String, Object> pin = pendingNewPinForSend(sid);
        final String pProj = pendingProjectIdForSend(sid);
        final String pProv = pin != null && pin.get("provider") instanceof String s ? s : null;
        final String pMod = pin != null && pin.get("model") instanceof String s ? s : null;
        final String pEff = pin != null && pin.get("effort") instanceof String s ? s : null;
        io.execute(() -> {
            ComposerModels.SessionModelInfo info = NativeActionClient.fetchSessionModel(act, sid, pProv, pMod, pEff);
            ComposerModels.ModelsCatalog cat = NativeActionClient.fetchModelsCatalog(act, sid, null, pin, pProj);
            ui.post(() -> {
                ChatState current = store.getState();
                if (host.isDestroyed() || ticket != modelRead || current.viewGen() != capturedGen
                        || !sid.equals(current.sessionId())) return;
                if (info.provider().isEmpty()) {
                    lastModelSyncGen = -1L; // Keep the last result; a failed read is not a model change.
                    return;
                }
                acceptModel(info);
                if (cat != null && cat.provider().equals(info.provider())) {
                    store.dispatch(s -> s.viewGen() == capturedGen && sid.equals(s.sessionId())
                        ? s.withContextUsage(s.contextUsage().withModelLimits(cat.contextWindow(), cat.compactLine()))
                        : s);
                }
            });
        });
    }

    private void acceptModel(ComposerModels.SessionModelInfo info) {
        boolean providerChanged = !info.provider().equals(modelInfo.provider());
        modelInfo = info;
        lastModel = resolvedActiveModel(info);
        if (providerChanged) {
            lastLoginBody = "";
            quotaBrief = ComposerModels.QuotaBrief.EMPTY;
            refreshQuota(false);
        } else reparseQuotaForCurrentModel();
        composer.updateModelAndQuota(modelInfo, quotaBrief, applicableServerModel(modelInfo));
        if (providerChanged) chatView.refreshContextBar();
    }

    void refreshPermModeAndQuota() {
        io.execute(() -> {
            String mode = NativeActionClient.fetchCurrentPermissionMode(act);
            ui.post(() -> { if (!host.isDestroyed() && !mode.isEmpty()) host.applyGlobalPermissionMode(mode); });
        });
        refreshQuota(false);
    }

    void refreshQuota(boolean forceRefresh) {
        ui.removeCallbacks(quotaRetryTask);
        ui.removeCallbacks(quotaDebounceTask);
        quotaRetryAttempt = 0;
        fetchQuotaAsync(forceRefresh, false);
    }

    void refreshQuotaOnly() {
        ui.removeCallbacks(quotaRetryTask);
        ui.removeCallbacks(quotaDebounceTask);
        quotaRetryAttempt = 0;
        fetchQuotaAsync(true, true);
    }

    void refreshQuotaOnResume() {
        long now = System.currentTimeMillis();
        if (quotaBrief.hasData() && now - lastQuotaFetchAtMs < RESUME_QUOTA_THROTTLE_MS) return;
        refreshQuota(false);
    }

    void scheduleQuotaRefresh() {
        ui.removeCallbacks(quotaDebounceTask);
        ui.postDelayed(quotaDebounceTask, SSE_QUOTA_DEBOUNCE_MS);
    }

    private void fetchQuotaAsync(boolean forceRefresh, boolean quotaOnly) {
        final long ticket = ++quotaRead;
        final String provId = modelInfo.provider();
        final String curModel = !lastModel.isEmpty() ? lastModel : modelInfo.model();
        final boolean hadSubQuota = quotaBrief.hasData() && !quotaBrief.buckets().isEmpty();
        final String loginPath = forceRefresh
            ? (quotaOnly ? "/api/login/status?refresh=quota" : "/api/login/status?refresh=1")
            : "/api/login/status";
        io.execute(() -> {
            String loginBody = "";
            ComposerModels.QuotaBrief qb = ComposerModels.QuotaBrief.EMPTY;
            DevBridgeClient.FetchResult loginRes = forceRefresh
                ? DevBridgeClient.getJsonWithAutoRefresh(act, loginPath, QUOTA_REFRESH_TIMEOUT_MS)
                : DevBridgeClient.getJsonWithAutoRefresh(act, loginPath);
            boolean loginParsed = false;
            if (loginRes.ok()) {
                loginBody = loginRes.body() == null ? "" : loginRes.body();
                try {
                    if (MiniJson.parse(loginBody) instanceof Map<?, ?>) {
                        loginParsed = true;
                        qb = ComposerCodec.parseLoginQuota(loginBody, curModel);
                    }
                } catch (Exception ignored) { /* 解析失败不视为明确未登录 */ }
            }
            // 已有订阅额度时若强刷/探活失败或 200 畸形体，绝不拿 /api/billing 本地账本盖掉订阅额度
            if (shouldFallbackToBilling(loginRes.ok(), loginParsed, qb.hasData(), hadSubQuota)
                && (loginRes.ok() || !hadSubQuota)) {
                qb = NativeActionClient.fetchQuotaBrief(act, provId);
            }
            final String fLogin = loginParsed ? loginBody : "";
            final boolean fOk = loginRes.ok() && loginParsed;
            final ComposerModels.QuotaBrief fQb = qb;
            ui.post(() -> {
                if (host.isDestroyed() || ticket != quotaRead || !provId.equals(modelInfo.provider())) return;
                lastQuotaFetchAtMs = System.currentTimeMillis();
                if (!fOk && quotaBrief.hasData() && (!fQb.hasData() || !quotaBrief.buckets().isEmpty())) {
                    if (forceRefresh) toast(NativeTheme.t("刷新") + " " + NativeTheme.t("失败"));
                    NativeDetailDialogs.updateOpenQuotaPopover(
                        chatView.currentTheme(), chatView.controller().store().getState().contextUsage(), quotaBrief);
                    return;
                }
                if (!fLogin.isEmpty()) lastLoginBody = fLogin;
                quotaBrief = fQb;
                String latestModel = !lastModel.isEmpty() ? lastModel : resolvedActiveModel(modelInfo);
                if (!fLogin.isEmpty() && !latestModel.equals(curModel)) reparseQuotaForCurrentModel();
                composer.updateModelAndQuota(modelInfo, quotaBrief, applicableServerModel(modelInfo));
                chatView.refreshContextBar();
                evaluateQuotaWarnings();
                if (!quotaBrief.hasData() && quotaRetryAttempt < QUOTA_RETRY_DELAYS_MS.length) {
                    long delayMs = QUOTA_RETRY_DELAYS_MS[quotaRetryAttempt++];
                    ui.removeCallbacks(quotaRetryTask);
                    ui.postDelayed(quotaRetryTask, delayMs);
                }
            });
        });
    }

    public static boolean shouldFallbackToBilling(boolean transportOk, boolean parseOk, boolean hasLoginQuota, boolean hadSubQuota) {
        if (hasLoginQuota) return false;
        return !hadSubQuota || (transportOk && parseOk);
    }

    void onLoadModelsCatalog(String browseProvider, Consumer<ComposerModels.ModelsCatalog> onLoaded) {
        String sid = host.currentSessionId();
        Map<String, Object> pin = pendingNewPinForSend(sid);
        String pProj = pendingProjectIdForSend(sid);
        io.execute(() -> {
            ComposerModels.ModelsCatalog cat = NativeActionClient.fetchModelsCatalog(act, sid, browseProvider, pin, pProj);
            ui.post(() -> {
                if (!host.isDestroyed() && onLoaded != null) onLoaded.accept(cat);
            });
        });
    }

    void onSelectSessionModel(String provider, String model, String effort, boolean reset) {
        String sid = host.currentSessionId();
        if (sid.isEmpty()) {
            if (reset) pendingNewPin = null;
            else {
                Map<String, Object> next = pendingNewPin == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(pendingNewPin);
                if (provider != null && !provider.isEmpty()) next.put("provider", provider);
                if (model != null) next.put("model", model);
                if (effort != null) next.put("effort", effort);
                pendingNewPin = next;
            }
            refreshSessionModel(true);
            return;
        }
        long capturedGen = chatView.controller().store().getState().viewGen();
        Map<String, Object> patch = new LinkedHashMap<>();
        if (provider != null && !provider.isEmpty()) patch.put("provider", provider);
        if (model != null) patch.put("model", model);
        if (effort != null) patch.put("effort", effort);
        io.execute(() -> {
            ComposerModels.SessionModelInfo updated = NativeActionClient.setSessionModel(act, sid, patch, reset);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (updated != null) {
                    if (sid.equals(host.currentSessionId()) && capturedGen == chatView.controller().store().getState().viewGen()
                            && !updated.provider().isEmpty()) {
                        acceptModel(updated);
                    }
                    toast("已更新模型配置");
                    refreshSessionModel(true);
                } else {
                    toast("切换模型失败");
                }
            });
        });
    }

    void onOpenQuotaHint() {
        NativeDetailDialogs.showContextUsagePopover(chatView.quotaPopoverAnchor(), chatView.currentTheme(),
            chatView.controller().store().getState().contextUsage(), quotaBrief, this::refreshQuotaOnly, this::onOpenUsageDetail);
    }
    void onOpenUsageDetail() { NativeDetailDialogs.showContextUsageDialog(act, chatView.currentTheme(), chatView.controller().store().getState().contextUsage(), quotaBrief); }
    private void toast(String msg) { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show(); }
    private void evaluateQuotaWarnings() {
        QuotaPopoverHelper.QuotaWarnResult res = QuotaPopoverHelper.evaluateQuotaWarnings(qbWarnPref, qbWarnedPref, quotaBrief);
        if (!res.updatedWarnedJson().equals(qbWarnedPref)) { qbWarnedPref = res.updatedWarnedJson(); UiPrefsStore.putString(act, "cc.qbWarned", qbWarnedPref); }
        if (!res.message().isEmpty()) Toast.makeText(act, res.message(), Toast.LENGTH_LONG).show();
    }
    List<NativeDrawerClient.ProjectItem> cachedProjects() { return cachedProjects; }
    String defaultWorkspace() { return defaultWorkspace; }
    void setDefaultWorkspace(String ws) { if (ws != null && !ws.isEmpty()) defaultWorkspace = ws; }
    String draftProjectId() { return draftProjectId; }
    String draftProjectPath() { return draftProjectPath; }
    void applyProjectsSnapshot(List<NativeDrawerClient.ProjectItem> projects, String workspace) {
        cachedProjects = projects == null ? List.of() : projects;
        if (workspace != null && !workspace.isEmpty()) defaultWorkspace = workspace;
        if (!draftProjectId.isEmpty()) {
            NativeDrawerClient.ProjectItem f = NativeBridgeEventsHelper.findProjectById(cachedProjects, draftProjectId);
            if (f == null) clearDraftProject(); else if (draftProjectPath.isEmpty() || draftProjectName.isEmpty()) { draftProjectPath = f.path(); draftProjectName = f.name(); if (!draftProjectPath.isEmpty()) composer.setWorkspaceDir(draftProjectPath); }
        }
        syncProjectPill();
    }
    void refreshProjectsAsync() {
        if (host.isDestroyed() || io.isShutdown()) return;
        io.execute(() -> {
            NativeDrawerClient.ProjectsResult r = NativeDrawerClient.fetchProjects(act);
            if (r.ok()) ui.post(() -> { if (!host.isDestroyed()) applyProjectsSnapshot(r.projects(), r.workspace()); });
        });
    }
    void syncProjectPill() {
        String sid = host.currentSessionId();
        boolean hasP = !cachedProjects.isEmpty();
        if (sid.isEmpty()) {
            NativeDrawerClient.ProjectItem p = NativeBridgeEventsHelper.findProjectById(cachedProjects, draftProjectId);
            String shown = !draftProjectName.isEmpty() ? draftProjectName
                : (p != null ? p.name() : (!draftProjectPath.isEmpty() ? ComposerTextUtil.basename(draftProjectPath) : draftProjectId));
            composer.setBoundProject(shown, hasP || !draftProjectId.isEmpty());
        } else {
            NativeDrawerClient.ProjectItem matched = NativeBridgeEventsHelper.projectByCwd(cachedProjects, effectiveSessionCwd(sid));
            composer.setBoundProject(matched != null ? matched.name() : "", hasP);
        }
    }
    void applyInterruptedResend(LiveStatusModels.InterruptedRun run, Consumer<String> onWorkspaceDirChanged) {
        if (run == null) return;
        ResendResult res = planInterruptedResend(host.currentSessionId(), run, cachedProjects, !run.text().isEmpty());
        if (res.restoreProject()) {
            setDraftProject(res.projectId(), res.projectPath(), res.projectName());
            if (!res.projectPath().isEmpty()) { composer.setWorkspaceDir(res.projectPath()); if (onWorkspaceDirChanged != null) onWorkspaceDirChanged.accept(res.projectPath()); }
            else refreshProjectsAsync();
        }
        if (res.restorePin()) { pendingNewPin = new LinkedHashMap<>(res.pin()); refreshSessionModel(true); }
        if (res.showTextCutNotice()) toast(NativeTheme.t("原消息太长，只恢复了前 6.5 万字"));
    }
    void onProjectClick(boolean sessionRunning) {
        if (!host.isDestroyed()) NativeBridgeEventsHelper.openProjectPicker(act, ui, io, chatView, composer, this, host.currentSessionId(), sessionRunning, host::onProjectMoved);
    }
}
