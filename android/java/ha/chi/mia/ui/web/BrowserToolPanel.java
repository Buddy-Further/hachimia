package ha.chi.mia.ui.web;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageButton;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ToolDocument;
import ha.chi.mia.ui.net.BrowserResourceClient;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Dev browser and live local HTML snapshots. Only the signed thin shell and picker run script. */
public final class BrowserToolPanel extends ToolPanel {
    private static final String ENTRY = "/browser.html";
    private static final Map<String, ToolWebPane.BundledAsset> ASSETS = Map.of(
        ENTRY, asset("browser.html", "text/html"), "/browser.css", asset("browser.css", "text/css"),
        "/browser.js", asset("browser.js", "text/javascript"));
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "native-browser"));
    private final Runnable poll = this::pollFile;
    private final Runnable timeout = this::failed;
    private final ToolDocument file;
    private final Consumer<String> picked;
    private final BrowserPaneChrome chrome;
    private final ImageButton picker, previous, next, externalBtn;
    private final ArrayList<URI> history = new ArrayList<>();
    private ToolGatewayClient gateway;
    private BrowserResourceClient client;
    private BrowserToolContent content;
    private ToolWebPane view;
    private URI current;
    private int index = -1;
    private long generation;
    private double mtime;
    private boolean disposed, loading, ready, selecting, visible = true;

    public BrowserToolPanel(Context context, NativeTheme theme, ToolDocument file, Runnable close,
                            Runnable code, Consumer<String> picked) {
        this(context, theme, file, close, code, picked, "", null);
    }

    public BrowserToolPanel(Context context, NativeTheme theme, ToolDocument file, Runnable close,
                            Runnable code, Consumer<String> picked, String initialUrl) {
        this(context, theme, file, close, code, picked, initialUrl, null);
    }

    public BrowserToolPanel(Context context, NativeTheme theme, ToolDocument file, Runnable close,
                            Runnable code, Consumer<String> picked, String initialUrl, Runnable onShare) {
        super(context, theme, file == null ? NativeTheme.t("浏览器") : file.name(), close);
        this.file = file;
        this.picked = picked;
        previous = file != null ? null : iconAction("ic_chev_left", NativeTheme.t("后退"), this::back);
        next = file != null ? null : iconAction("ic_chev_right", NativeTheme.t("前进"), () -> history(index + 1));
        iconAction("ic_refresh", NativeTheme.t("刷新"), this::reload);
        picker = iconAction("ic_crosshair", NativeTheme.t("选取元素"), this::pick);
        picker.setEnabled(false);
        refreshIconAction(picker);
        externalBtn = file != null ? null : iconAction("ic_open_in_new", NativeTheme.t("用系统浏览器打开"), this::systemBrowser);
        if (code != null) action("</>", NativeTheme.t("代码"), code);
        if (file != null && onShare != null) iconAction("ic_share", NativeTheme.t("分享"), onShare);
        if (file == null) {
            chrome = new BrowserPaneChrome(context, theme, this::openAddress, this::updateExternalState);
            addBelowHeader(chrome.barWrap);
            chrome.attachEmptyTo(body);
            body.setId(View.generateViewId());
        } else {
            chrome = null;
        }
        applyTheme(theme);
        updateHistory();
        updateExternalState(false);
        status("");
        if (file != null) load(null, -1);
        else if (!initialUrl.isEmpty()) {
            chrome.address.setText(initialUrl);
            openAddress();
        }
    }

    private void openAddress() {
        if (chrome == null) return;
        String raw = chrome.trimmedAddress();
        if (raw.isEmpty()) { chrome.focusAddress(); return; }
        URI u = ToolBrowserPolicy.address(raw);
        if (!allowed(u)) { status(NativeTheme.t("这个地址不能在内置浏览器里打开"), true); return; }
        chrome.hideKeyboard();
        load(u, -1);
    }

    private void systemBrowser() {
        String typed = chrome == null ? "" : chrome.trimmedAddress();
        URI url = !typed.isEmpty() ? ToolBrowserPolicy.address(typed) : current;
        if (!allowed(url) || file != null) return;
        ThemeDialogHelper.showZeroAnim(ThemeDialogHelper.alertBuilder(getContext(), theme)
            .setTitle(NativeTheme.t("用系统浏览器打开"))
            .setMessage(NativeTheme.t("确认后会用系统浏览器打开这个地址。不认识就拒绝。") + "\n\n" + url.getHost())
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("打开"), (d, w) -> {
                if (disposed || !allowed(url)) return;
                var intent = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url.toASCIIString()));
                try { getContext().startActivity(intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)); }
                catch (android.content.ActivityNotFoundException e) { status(NativeTheme.t("网页未能打开"), true); }
            }).create());
    }

    private void reload() {
        if (file != null || current != null) load(current, index);
        else if (chrome != null) openAddress();
    }

    private void load(URI target, int historyIndex) {
        if (disposed || file == null && !allowed(target)) return;
        retire();
        loading = true;
        status(NativeTheme.t("加载中…"));
        updateHistory();
        var network = new BrowserResourceClient(BrowserToolPanel::allowed);
        client = network;
        var binding = file == null ? null : new ToolGatewayClient(getContext());
        gateway = binding;
        long ticket = generation;
        io.execute(() -> {
            try {
                URI url = target;
                double updated = 0.0;
                BrowserResourceClient.Preview scope = null;
                if (binding != null) {
                    // The dev renderer is always offline. Do not reset an existing main-pane network preference.
                    var reply = binding.json("POST", "/api/preview", file.pathBody(), 15000);
                    url = reply.ok() ? ToolBrowserPolicy.previewGrant(MiniJson.str(reply.object(), "url", ""), NativeHostBridge.gatewayPort()) : null;
                    if (url == null) throw new IOException("Preview unavailable");
                    scope = new BrowserResourceClient.Preview(url);
                    updated = parseMtime(reply.object());
                }
                var loaded = new BrowserToolContent(network, network.page(url, scope), scope);
                double stamp = updated;
                ui.post(() -> { if (ticket == generation && !disposed) show(loaded, historyIndex, stamp, ticket); });
            } catch (IOException | IllegalArgumentException error) {
                ui.post(() -> { if (ticket == generation && !disposed) failed(); });
            }
        });
    }

    private void show(BrowserToolContent loaded, int historyIndex, double stamp, long ticket) {
        content = loaded;
        mtime = stamp;
        if (file == null) {
            current = loaded.url();
            if (chrome != null) chrome.address.setText(current.toASCIIString());
            if (historyIndex < 0) {
                while (history.size() > index + 1) history.remove(history.size() - 1);
                history.add(current);
                if (history.size() > 60) history.remove(0);
                index = history.size() - 1;
            } else { index = historyIndex; history.set(index, current); }
        }
        if (chrome != null) chrome.setEmptyVisible(false);
        view = new ToolWebPane(getContext(), ENTRY, ASSETS, Set.of("/vendor/cc-pick.js"), loaded::read,
            raw -> received(raw, ticket), () -> { if (ticket == generation) failed(); }, ToolWebPane.Policy.READER);
        body.addView(view);
        view.setActive(true);
        view.start(theme.bg);
        updateExternalState(true);
        ui.postDelayed(timeout, 20000);
    }

    private void received(String raw, long ticket) {
        if (disposed || ticket != generation || raw.length() > 10000) return;
        Map<String, Object> message;
        try { message = MiniJson.asObj(MiniJson.parse(raw)); }
        catch (IllegalArgumentException e) { return; }
        switch (MiniJson.str(message, "type", "")) {
            case "ready" -> {
                if (ready) return;
                ready = true;
                sendTheme();
                view.postMessage("{\"type\":\"open\"}");
            }
            case "shown" -> {
                if (!ready) return;
                loading = false;
                picker.setEnabled(true);
                refreshIconAction(picker);
                ui.removeCallbacks(timeout);
                updateHistory();
                status(selecting ? NativeTheme.t("点一下网页里的某一块，它就会放进输入框") : "");
                schedulePoll();
            }
            case "failed" -> failed();
            case "navigate" -> {
                if (loading || selecting || content == null) return;
                var url = content.navigation(MiniJson.str(message, "target", ""));
                if (allowed(url)) load(url, -1);
                else status(NativeTheme.t("这个地址不能在内置浏览器里打开"), true);
            }
            case "pickoff" -> { if (selecting) stopPick(); }
            case "picked" -> {
                if (!selecting || content == null) return;
                stopPick();
                // Never return the virtual source, preview capability or the external query/fragment.
                String origin = file != null ? file.name() : current.getHost() + ToolBrowserPolicy.resourcePath(current);
                String snippet = ToolBrowserPolicy.selection(origin, MiniJson.str(message, "selector", ""),
                    MiniJson.str(message, "text", ""), MiniJson.str(message, "html", ""));
                if (!snippet.isEmpty()) {
                    try { picked.accept(snippet); }
                    catch (IllegalStateException rejected) { /* The workspace already reports stale or oversized drafts. */ }
                }
            }
            default -> { /* Browser pages cannot call a gateway action. */ }
        }
    }

    private void pick() {
        if (!ready || loading) return;
        if (selecting) { stopPick(); return; }
        selecting = true;
        picker.setSelected(true);
        refreshIconAction(picker);
        status(NativeTheme.t("点一下网页里的某一块，它就会放进输入框"));
        view.postMessage("{\"type\":\"pick\",\"on\":true}");
    }

    private void stopPick() {
        selecting = false;
        picker.setSelected(false);
        refreshIconAction(picker);
        if (ready && view != null) view.postMessage("{\"type\":\"pick\",\"on\":false}");
        status("");
    }

    private void pollFile() {
        if (disposed || !visible || loading || gateway == null) return;
        if (selecting) { schedulePoll(); return; }
        var binding = gateway;
        long ticket = generation;
        io.execute(() -> {
            double stamp = 0.0;
            try {
                var reply = binding.json("GET", file.statRequest(), null, 5000);
                if (reply.ok()) stamp = parseMtime(reply.object());
            } catch (IOException ignored) { /* Keep the current snapshot when the gateway is asleep. */ }
            double changed = stamp;
            ui.post(() -> {
                if (ticket != generation || disposed) return;
                if (visible && !selecting && changed > 0.0 && changed != mtime) reload();
                else schedulePoll();
            });
        });
    }

    private void schedulePoll() {
        ui.removeCallbacks(poll);
        if (file != null && visible && !disposed) ui.postDelayed(poll, 1500);
    }

    private void history(int target) {
        if (!loading && target >= 0 && target < history.size()) load(history.get(target), target);
    }

    private void updateHistory() {
        if (previous == null) return;
        previous.setEnabled(!loading && index > 0);
        next.setEnabled(!loading && index + 1 < history.size());
        refreshIconAction(previous);
        refreshIconAction(next);
    }

    private void updateExternalState(boolean hasAddress) {
        if (externalBtn == null) return;
        externalBtn.setEnabled(hasAddress || current != null);
        refreshIconAction(externalBtn);
    }

    @Override public boolean back() {
        if (selecting) { stopPick(); return true; }
        if (loading || index < 1) return false;
        history(index - 1); return true;
    }

    @Override public void applyTheme(NativeTheme next) {
        super.applyTheme(next);
        if (chrome != null) chrome.applyTheme(theme);
        sendTheme();
    }
    private void sendTheme() {
        if (!ready || view == null) return;
        view.setToolBackground(theme.bg);
        view.postMessage(JsonWriter.stringify(Map.of("type", "theme", "bg", ThemeTokens.toLowerHex(theme.bg), "fg", ThemeTokens.toLowerHex(theme.fg))));
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        visible = visibility == VISIBLE;
        if (ui != null) schedulePoll();
    }

    private void failed() {
        retire();
        status(NativeTheme.t("网页未能打开"), true);
        updateHistory();
    }

    private void retire() {
        generation++;
        ui.removeCallbacks(poll); ui.removeCallbacks(timeout);
        ready = loading = selecting = false;
        picker.setSelected(false); picker.setEnabled(false);
        refreshIconAction(picker);
        if (client != null) { client.close(); client = null; }
        if (gateway != null) { gateway.close(); gateway = null; }
        if (view != null) { view.destroy(); body.removeView(view); view = null; }
        if (chrome != null) chrome.setEmptyVisible(true);
        content = null;
    }

    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        retire();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    public static double parseMtime(Map<String, Object> m) {
        Object v = m == null ? null : m.get("mtime");
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isFinite(d) && d > 0.0) return d;
        }
        return 0.0;
    }

    private static boolean allowed(URI u) {
        return ToolBrowserPolicy.allowed(u, NativeHostBridge.gatewayPort()) && !NativeHostBridge.isGatewayUrl(u.toString());
    }

    private static ToolWebPane.BundledAsset asset(String name, String mime) {
        return new ToolWebPane.BundledAsset("native-browser/" + name, mime);
    }
}
