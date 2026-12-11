package ha.chi.mia.ui.web;

import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ToolDocument;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 本地 HTML 预览控制器：经 preview.mjs 签发随机端口本地能力 URL，
 * 默认离线 CSP 执行本地脚本，1.5s 轮询 mtime 自动热重载与被拦外链主机提示，可按需确认放行「联网」。
 */
final class BrowserPreviewController {
    private static final int MAX_CAP_GONE_RETRIES = 2;
    private final Context ctx;
    private final Handler ui;
    private final ToolDocument file;
    private final TextView netBtn;
    private final BrowserWebViewHelper.DialogHost dialogs;
    private final Consumer<String> onLoadUrl;
    private final Runnable onReload;
    private final Runnable onNetStyleChanged;
    private final BiConsumer<String, Boolean> onStatus;
    private final BooleanSupplier isSelecting;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-browser-preview"); t.setDaemon(true); return t;
    });
    private final Runnable pollTask = this::poll;
    private ToolGatewayClient gateway;
    private volatile URI previewUrl;
    private volatile boolean netOn;
    private String previewCap = "";
    private double mtime;
    private long generation;
    private int blockedCount, capGoneRetries;
    private boolean blockedNotified, visible = true, disposed;

    BrowserPreviewController(
        Context ctx, Handler ui, ToolDocument file, TextView netBtn,
        BrowserWebViewHelper.DialogHost dialogs,
        Consumer<String> onLoadUrl, Runnable onReload, Runnable onNetStyleChanged,
        BiConsumer<String, Boolean> onStatus, BooleanSupplier isSelecting
    ) {
        this.ctx = ctx;
        this.ui = ui;
        this.file = file;
        this.netBtn = netBtn;
        this.dialogs = dialogs;
        this.onLoadUrl = onLoadUrl;
        this.onReload = onReload;
        this.onNetStyleChanged = onNetStyleChanged;
        this.onStatus = onStatus;
        this.isSelecting = isSelecting;
    }

    URI previewUrl() { return previewUrl; }
    boolean isOffline() { return !netOn; }

    /** M-2：联网授权只归当前获批 HTML 页；若导航到了同目录其他兄弟页，按离线页处理。 */
    boolean isApprovedPage(String activeUrl) {
        URI granted = previewUrl;
        if (!netOn || granted == null || activeUrl == null || activeUrl.isEmpty()) return false;
        URI cur = ToolBrowserPolicy.webUrl(activeUrl.trim());
        return cur != null && ToolBrowserPolicy.sameOrigin(cur, granted)
            && ToolBrowserPolicy.resourcePath(cur).equals(ToolBrowserPolicy.resourcePath(granted));
    }

    void setVisible(boolean next) {
        visible = next;
        schedulePoll();
    }

    void load(Boolean netOverride) {
        if (disposed) return;
        ui.removeCallbacks(pollTask);
        long ticket = ++generation;
        if (gateway != null) { gateway.close(); gateway = null; }
        ToolGatewayClient binding = new ToolGatewayClient(ctx);
        gateway = binding;
        onStatus.accept(NativeTheme.t("加载中…"), false);
        Map<String, Object> body = netOverride == null
            ? Map.of("path", file.path())
            : Map.of("path", file.path(), "net", netOverride);
        io.execute(() -> {
            try {
                var reply = binding.json("POST", "/api/preview", body, 15000);
                Map<String, Object> obj = reply.ok() ? reply.object() : null;
                URI granted = obj == null ? null : ToolBrowserPolicy.previewGrant(
                    MiniJson.str(obj, "url", ""), NativeHostBridge.gatewayPort());
                if (granted == null) throw new IOException("Preview unavailable");
                double stamp = BrowserToolPanel.parseMtime(obj);
                boolean net = MiniJson.bool(obj, "net", false);
                ui.post(() -> {
                    if (ticket != generation || disposed) return;
                    previewUrl = granted;
                    previewCap = ToolBrowserPolicy.extractPreviewCap(granted);
                    netOn = net;
                    if (netOn) { blockedCount = 0; blockedNotified = false; }
                    mtime = stamp;
                    syncNetButton();
                    onLoadUrl.accept(granted.toASCIIString());
                    schedulePoll();
                });
            } catch (IOException | IllegalArgumentException err) {
                ui.post(() -> {
                    if (ticket == generation && !disposed) onStatus.accept(NativeTheme.t("网页未能打开"), true);
                });
            }
        });
    }

    void toggleNet(NativeTheme theme) {
        if (disposed || !dialogs.canShow()) return;
        if (netOn) { load(false); return; }
        Dialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("联网"))
            .setMessage(NativeTheme.t("允许此网页联网？\n\n联网后脚本可将上层（最多三层）邻近目录文件外发，仅对可信网页开启。"))
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("允许"), (d, w) -> { if (!disposed) load(true); }).create();
        dialogs.showManaged(dlg, null);
    }

    void syncNetButton() {
        if (netBtn == null) return;
        netBtn.setText(!netOn && blockedCount > 0 ? NativeTheme.t("联网") + " •" : NativeTheme.t("联网"));
        netBtn.setSelected(netOn);
        if (onNetStyleChanged != null) onNetStyleChanged.run();
    }

    private void poll() {
        if (disposed || !visible || gateway == null || previewUrl == null) return;
        if (isSelecting.getAsBoolean()) { schedulePoll(); return; }
        ToolGatewayClient binding = gateway;
        long ticket = generation;
        String cap = previewCap;
        boolean offlineSnapshot = !netOn;
        boolean checkState = !cap.isEmpty();
        io.execute(() -> {
            double stamp = 0.0;
            boolean gone = false;
            boolean stateOk = false;
            List<Object> blocked = null;
            try {
                var stat = binding.json("GET", file.statRequest(), null, 5000);
                if (stat.ok()) stamp = BrowserToolPanel.parseMtime(stat.object());
                if (checkState) {
                    var st = binding.json("GET", "/api/preview/state?cap=" + cap, null, 5000);
                    if (st.ok()) {
                        stateOk = true;
                        gone = MiniJson.bool(st.object(), "gone", false);
                        if (offlineSnapshot && st.object().get("blocked") instanceof List<?> list) {
                            @SuppressWarnings("unchecked")
                            List<Object> cast = (List<Object>) list;
                            blocked = cast;
                        }
                    }
                }
            } catch (IOException ignored) { /* 网关暂休眠时保留当前页面 */ }
            double changed = stamp;
            boolean capGone = gone;
            boolean healthy = stateOk && !gone;
            List<Object> hosts = blocked;
            ui.post(() -> {
                if (ticket != generation || disposed) return;
                if (healthy) capGoneRetries = 0;
                if (capGone) {
                    if (capGoneRetries < MAX_CAP_GONE_RETRIES) {
                        capGoneRetries++;
                        load(netOn ? true : null);
                    } else {
                        schedulePoll();
                    }
                    return;
                }
                if (hosts != null && !hosts.isEmpty()) {
                    blockedCount = hosts.size();
                    syncNetButton();
                    if (!blockedNotified) {
                        blockedNotified = true;
                        onStatus.accept(NativeTheme.f("这个网页想连外网（{0}），已拦下。需要的话点上面的「联网」", formatHosts(hosts)), false);
                    }
                }
                if (visible && !isSelecting.getAsBoolean() && changed > 0.0) {
                    if (mtime == 0.0) mtime = changed;
                    else if (changed != mtime) { mtime = changed; onReload.run(); }
                }
                schedulePoll();
            });
        });
    }

    private static String formatHosts(List<Object> hosts) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(3, hosts.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append("、");
            sb.append(String.valueOf(hosts.get(i)));
        }
        if (hosts.size() > 3) sb.append("…");
        return sb.toString();
    }

    private void schedulePoll() {
        ui.removeCallbacks(pollTask);
        if (visible && !disposed && previewUrl != null) ui.postDelayed(pollTask, 1500);
    }

    void destroy() {
        if (disposed) return;
        disposed = true;
        generation++;
        ui.removeCallbacks(pollTask);
        if (gateway != null) { gateway.close(); gateway = null; }
        io.shutdownNow();
    }
}
