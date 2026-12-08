package ha.chi.mia.ui.web;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ToolDocument;
import ha.chi.mia.ui.net.BrowserResourceClient;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;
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
    private final EditText address;
    private final TextView picker, previous, next;
    private final ArrayList<URI> history = new ArrayList<>();
    private ToolGatewayClient gateway;
    private BrowserResourceClient client;
    private BrowserToolContent content;
    private ToolWebPane view;
    private URI current;
    private int index = -1;
    private long generation, mtime;
    private boolean disposed, loading, ready, selecting, visible = true;

    public BrowserToolPanel(Context context, NativeTheme theme, ToolDocument file, Runnable close,
                            Runnable code, Consumer<String> picked) {
        this(context, theme, file, close, code, picked, "");
    }

    public BrowserToolPanel(Context context, NativeTheme theme, ToolDocument file, Runnable close,
                            Runnable code, Consumer<String> picked, String initialUrl) {
        super(context, theme, file == null ? NativeTheme.t("浏览器") : file.name(), close);
        this.file = file;
        this.picked = picked;
        previous = file != null ? null : action("‹", NativeTheme.t("后退"), this::back);
        next = file != null ? null : action("›", NativeTheme.t("前进"), () -> history(index + 1));
        action("⟳", NativeTheme.t("刷新"), this::reload);
        picker = action("⌖", NativeTheme.t("选取元素"), this::pick);
        picker.setEnabled(false);
        if (file == null) action("↗", NativeTheme.t("用系统浏览器打开"), this::systemBrowser);
        if (code != null) action("</>", NativeTheme.t("代码"), code);
        if (file == null) {
            LinearLayout bar = new LinearLayout(context);
            bar.setPadding(theme.dp(8), 0, theme.dp(4), 0);
            address = new EditText(context);
            address.setSingleLine(true);
            address.setHint(NativeTheme.t("网址，或 127.0.0.1:端口"));
            address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8192)});
            address.setOnEditorActionListener((v, id, event) -> { openAddress(); return true; });
            bar.addView(address, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            var go = label(NativeTheme.t("打开"));
            go.setPadding(theme.dp(10), 0, theme.dp(10), 0);
            go.setMinHeight(theme.dp(44)); go.setFocusable(true);
            go.setOnClickListener(v -> openAddress()); bar.addView(go);
            body.setId(android.view.View.generateViewId());
            addView(bar, indexOfChild(body));
        } else address = null;
        applyTheme(theme);
        updateHistory();
        status(idleStatus());
        if (file != null) load(null, -1);
        else if (!initialUrl.isEmpty()) {
            address.setText(initialUrl);
            openAddress();
        }
    }

    private void openAddress() {
        URI u = ToolBrowserPolicy.address(address.getText().toString());
        if (!allowed(u)) { status(NativeTheme.t("这个地址不能在内置浏览器里打开")); return; }
        var keyboard = getContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
        load(u, -1);
    }

    private void systemBrowser() {
        URI url = address == null ? null : ToolBrowserPolicy.address(address.getText().toString());
        if (!allowed(url) || file != null) return;
        new android.app.AlertDialog.Builder(getContext())
            .setTitle(NativeTheme.t("用系统浏览器打开"))
            .setMessage(NativeTheme.t("确认后会用系统浏览器打开这个地址。不认识就拒绝。") + "\n\n" + url.getHost())
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("打开"), (d, w) -> {
                if (disposed || !allowed(url)) return;
                var intent = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url.toASCIIString()));
                try { getContext().startActivity(intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)); }
                catch (android.content.ActivityNotFoundException e) { status(NativeTheme.t("网页未能打开")); }
            }).show();
    }

    private void reload() {
        if (file != null || current != null) load(current, index);
        else if (address != null) openAddress();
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
                long updated = 0L;
                BrowserResourceClient.Preview scope = null;
                if (binding != null) {
                    // The dev renderer is always offline. Do not reset an existing main-pane network preference.
                    var reply = binding.json("POST", "/api/preview", file.pathBody(), 15000);
                    url = reply.ok() ? ToolBrowserPolicy.previewGrant(MiniJson.str(reply.object(), "url", ""), NativeHostBridge.gatewayPort()) : null;
                    if (url == null) throw new IOException("Preview unavailable");
                    scope = new BrowserResourceClient.Preview(url);
                    updated = MiniJson.numLong(reply.object(), "mtime", 0);
                }
                var loaded = new BrowserToolContent(network, network.page(url, scope), scope);
                long stamp = updated;
                ui.post(() -> { if (ticket == generation && !disposed) show(loaded, historyIndex, stamp, ticket); });
            } catch (IOException | IllegalArgumentException error) {
                ui.post(() -> { if (ticket == generation && !disposed) failed(); });
            }
        });
    }

    private void show(BrowserToolContent loaded, int historyIndex, long stamp, long ticket) {
        content = loaded;
        mtime = stamp;
        if (file == null) {
            current = loaded.url(); address.setText(current.toASCIIString());
            if (historyIndex < 0) {
                while (history.size() > index + 1) history.remove(history.size() - 1);
                history.add(current);
                if (history.size() > 60) history.remove(0);
                index = history.size() - 1;
            } else { index = historyIndex; history.set(index, current); }
        }
        view = new ToolWebPane(getContext(), ENTRY, ASSETS, Set.of("/vendor/cc-pick.js"), loaded::read,
            raw -> received(raw, ticket), () -> { if (ticket == generation) failed(); }, ToolWebPane.Policy.READER);
        body.addView(view);
        view.setActive(true);
        view.start(theme.bg);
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
                ui.removeCallbacks(timeout);
                updateHistory();
                status(selecting ? NativeTheme.t("点一下网页里的某一块，它就会放进输入框") : idleStatus());
                schedulePoll();
            }
            case "failed" -> failed();
            case "navigate" -> {
                if (loading || selecting || content == null) return;
                var url = content.navigation(MiniJson.str(message, "target", ""));
                if (allowed(url)) load(url, -1);
                else status(NativeTheme.t("这个地址不能在内置浏览器里打开"));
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
        status(NativeTheme.t("点一下网页里的某一块，它就会放进输入框"));
        view.postMessage("{\"type\":\"pick\",\"on\":true}");
    }

    private void stopPick() {
        selecting = false;
        picker.setSelected(false);
        if (ready && view != null) view.postMessage("{\"type\":\"pick\",\"on\":false}");
        status(idleStatus());
    }

    private static String idleStatus() { return NativeTheme.t("网页以只读方式打开，不运行站点脚本。"); }

    private void pollFile() {
        if (disposed || !visible || loading || gateway == null) return;
        if (selecting) { schedulePoll(); return; }
        var binding = gateway;
        long ticket = generation;
        io.execute(() -> {
            long stamp = 0L;
            try {
                var reply = binding.json("GET", file.statRequest(), null, 5000);
                if (reply.ok()) stamp = MiniJson.numLong(reply.object(), "mtime", 0);
            } catch (IOException ignored) { /* Keep the current snapshot when the gateway is asleep. */ }
            long changed = stamp;
            ui.post(() -> {
                if (ticket != generation || disposed) return;
                if (visible && !selecting && changed > 0 && changed != mtime) reload();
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
    }

    @Override public boolean back() {
        if (selecting) { stopPick(); return true; }
        if (loading || index < 1) return false;
        history(index - 1); return true;
    }

    @Override public void applyTheme(NativeTheme next) {
        super.applyTheme(next);
        if (address != null) { address.setTextColor(theme.fg); address.setHintTextColor(theme.fgSub); }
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
        status(NativeTheme.t("网页未能打开"));
        updateHistory();
    }

    private void retire() {
        generation++;
        ui.removeCallbacks(poll); ui.removeCallbacks(timeout);
        ready = loading = selecting = false;
        picker.setSelected(false); picker.setEnabled(false);
        if (client != null) { client.close(); client = null; }
        if (gateway != null) { gateway.close(); gateway = null; }
        if (view != null) { view.destroy(); body.removeView(view); view = null; }
        content = null;
    }

    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        retire();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    private static boolean allowed(URI u) {
        return ToolBrowserPolicy.allowed(u, NativeHostBridge.gatewayPort()) && !NativeHostBridge.isGatewayUrl(u.toString());
    }

    private static ToolWebPane.BundledAsset asset(String name, String mime) {
        return new ToolWebPane.BundledAsset("native-browser/" + name, mime);
    }
}
