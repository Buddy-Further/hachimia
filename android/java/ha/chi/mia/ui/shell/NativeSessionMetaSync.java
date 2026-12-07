package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.store.Store;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 会话模型、权限模式、额度摘要与上下文窗口上限同步器（从 NativeWorkspaceController 拆分，≤ 450 行）：
 * - 持有 modelInfo、quotaBrief 与新会话尚未发送前的 pendingNewPin；
 * - refreshSessionModel() 并发/串行拉取 /api/session-model 与 /api/models?sid=<sid>，
 *   校验 !destroyed && sid.equals(currentSessionId()) && s.viewGen() == capturedGen 后写入 contextWindow / compactLine。
 */
final class NativeSessionMetaSync {
    interface Host {
        boolean isDestroyed();
        String currentSessionId();
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Host host;

    private ComposerModels.SessionModelInfo modelInfo = ComposerModels.SessionModelInfo.EMPTY;
    private ComposerModels.QuotaBrief quotaBrief = ComposerModels.QuotaBrief.EMPTY;
    private Map<String, Object> pendingNewPin;

    NativeSessionMetaSync(
        Activity act,
        Handler ui,
        ExecutorService io,
        NativeChatView chatView,
        ComposerView composer,
        Host host
    ) {
        this.act = act;
        this.ui = ui;
        this.io = io;
        this.chatView = chatView;
        this.composer = composer;
        this.host = host;
    }

    ComposerModels.SessionModelInfo modelInfo() { return modelInfo; }
    ComposerModels.QuotaBrief quotaBrief() { return quotaBrief; }

    void clearPendingNewPin() { pendingNewPin = null; }

    Map<String, Object> pendingNewPinForSend(String ownerSid) {
        if (ownerSid != null && !ownerSid.isEmpty()) return null;
        return pendingNewPin == null ? null : new LinkedHashMap<>(pendingNewPin);
    }

    void refreshSessionModel() {
        Store<ChatState> store = chatView.controller().store();
        ChatState snap = store.getState();
        final String sid = snap.sessionId();
        final long capturedGen = snap.viewGen();
        final Map<String, Object> pin = pendingNewPin;
        final String pProv = pin != null && pin.get("provider") instanceof String s ? s : null;
        final String pMod = pin != null && pin.get("model") instanceof String s ? s : null;
        final String pEff = pin != null && pin.get("effort") instanceof String s ? s : null;
        io.execute(() -> {
            ComposerModels.SessionModelInfo info = NativeActionClient.fetchSessionModel(act, sid, pProv, pMod, pEff);
            ComposerModels.ModelsCatalog cat = NativeActionClient.fetchModelsCatalog(act, sid, null);
            ui.post(() -> {
                if (host.isDestroyed() || !sid.equals(host.currentSessionId())) return;
                modelInfo = info;
                composer.updateModelAndQuota(modelInfo, quotaBrief);
                if (cat != null) {
                    store.dispatch(s -> s.viewGen() == capturedGen && sid.equals(s.sessionId())
                        ? s.withContextUsage(s.contextUsage().withModelLimits(cat.contextWindow(), cat.compactLine()))
                        : s);
                }
            });
        });
    }

    void refreshPermModeAndQuota() {
        final String provId = modelInfo.provider();
        io.execute(() -> {
            String pm = NativeActionClient.fetchCurrentPermissionMode(act);
            ComposerModels.QuotaBrief qb = NativeActionClient.fetchQuotaBrief(act, provId);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (!pm.isEmpty()) composer.updatePermMode(pm);
                quotaBrief = qb;
                composer.updateModelAndQuota(modelInfo, quotaBrief);
            });
        });
    }

    void onLoadModelsCatalog(String browseProvider, Consumer<ComposerModels.ModelsCatalog> onLoaded) {
        String sid = host.currentSessionId();
        io.execute(() -> {
            ComposerModels.ModelsCatalog cat = NativeActionClient.fetchModelsCatalog(act, sid, browseProvider);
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
            refreshSessionModel();
            return;
        }
        Map<String, Object> patch = new LinkedHashMap<>();
        if (provider != null && !provider.isEmpty()) patch.put("provider", provider);
        if (model != null) patch.put("model", model);
        if (effort != null) patch.put("effort", effort);
        io.execute(() -> {
            ComposerModels.SessionModelInfo updated = NativeActionClient.setSessionModel(act, sid, patch, reset);
            ui.post(() -> {
                if (host.isDestroyed()) return;
                if (updated != null) {
                    if (sid.equals(host.currentSessionId())) {
                        modelInfo = updated;
                        composer.updateModelAndQuota(modelInfo, quotaBrief);
                    }
                    toast("已更新模型配置");
                    refreshSessionModel();
                } else {
                    toast("切换模型失败");
                }
            });
        });
    }

    void onOpenQuotaHint() {
        NativeDetailDialogs.showQuotaDialog(act, chatView.currentTheme(), quotaBrief);
    }

    private void toast(String msg) {
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
    }
}
