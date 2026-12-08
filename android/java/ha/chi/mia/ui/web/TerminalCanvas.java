package ha.chi.mia.ui.web;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.webkit.WebResourceResponse;
import android.widget.Toast;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.TerminalGatewayClient;
import ha.chi.mia.ui.net.TerminalGatewayClient.Session;
import ha.chi.mia.ui.net.TerminalGatewayClient.StreamScope;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The terminal renderer has exactly one active binding. It cannot select a gateway route. */
final class TerminalCanvas {
    private static final String ENTRY = "/terminal.html";
    private static final Map<String, ToolWebPane.BundledAsset> BUNDLED = Map.of(
        ENTRY, asset("terminal.html", "text/html"),
        "/terminal.css", asset("terminal.css", "text/css"),
        "/terminal.js", asset("terminal.js", "text/javascript"));
    private static final Set<String> XTERM = Set.of("/xterm.js", "/xterm.css", "/xterm-addon-fit.js");

    record Binding(String id, long generation, StreamScope scope, boolean writable) {
        String path() { return "/api/term/" + id + "/stream?v=" + generation; }
    }
    interface Listener {
        void ready();
        void failed();
        void inputLost();
        void missing(Binding binding);
        void message(Binding binding, String type, Map<String, Object> data);
    }

    private final TerminalGatewayClient gateway;
    private final Handler ui;
    private final Listener listener;
    private final ToolWebPane web;
    private volatile Binding binding;
    private long sequence;
    private boolean ready;

    TerminalCanvas(Context context, TerminalGatewayClient gateway, Handler ui, Listener listener) {
        this.gateway = gateway;
        this.ui = ui;
        this.listener = listener;
        web = new ToolWebPane(context, ENTRY, BUNDLED, XTERM, this::readApi, this::receive, listener::failed);
    }

    ToolWebPane view() { return web; }
    boolean isReady() { return ready; }
    void start(int background) { web.start(background); }

    void setActive(boolean active) {
        if (!active) show(null, false);
        web.setActive(active);
    }

    void show(Session session, boolean writable) {
        release();
        if (session == null) post(Map.of("type", "hidden"));
        else {
            Binding next = new Binding(session.id(), ++sequence, new StreamScope(), writable && session.alive());
            binding = next;
            post(Map.of("type", "show", "id", next.id(), "generation", next.generation(), "alive", session.alive(), "writable", next.writable()));
        }
    }

    void dismiss(String id) { post(Map.of("type", "drop", "id", id)); }

    private void release() {
        Binding previous = binding;
        binding = null;
        if (previous != null) previous.scope().close();
    }

    void destroy() {
        release();
        ready = false;
        web.destroy();
    }

    private WebResourceResponse readApi(String path) {
        Binding current = binding;
        if (current == null || !current.path().equals(path)) return ToolWebPane.response(403, "Forbidden");
        try {
            InputStream stream = gateway.stream(current.id(), current.scope());
            return new WebResourceResponse("text/event-stream", "UTF-8", 200, "OK", Map.of("Cache-Control", "no-store"), stream);
        } catch (TerminalGatewayClient.Failure error) {
            if (error.status == 404) {
                ui.post(() -> unavailable(current));
                return ToolWebPane.response(404, "Terminal stream unavailable");
            }
        } catch (IOException error) { /* EventSource gets an error and backs off; never forwards upstream headers. */ }
        return ToolWebPane.response(503, "Terminal stream unavailable");
    }

    void unavailable(Binding current) {
        if (binding != current) return;
        current.scope().close();
        post(Map.of("type", "unavailable", "generation", current.generation()));
        listener.missing(current);
    }

    private void receive(String message) {
        Map<String, Object> data;
        try { data = MiniJson.asObj(MiniJson.parse(message)); }
        catch (IllegalArgumentException invalid) { return; }
        String type = MiniJson.str(data, "type", "");
        if (!ready) {
            if ("ready".equals(type)) { ready = true; listener.ready(); }
            else if ("loadFailed".equals(type)) listener.failed();
            return;
        }
        Binding current = binding;
        if (current == null || MiniJson.numLong(data, "generation", -1) != current.generation()) {
            if ("inputLost".equals(type) || "input".equals(type)) listener.inputLost();
            return;
        }
        if ("exit".equals(type)) current.scope().close();
        listener.message(current, type, data);
    }

    void theme(NativeTheme theme) {
        web.setToolBackground(theme.codeBg);
        if (!ready) return;
        post(Map.of("type", "theme", "bg", hex(theme.codeBg), "fg", hex(theme.fg), "accent", hex(theme.accent),
            "muted", hex(theme.fgSub), "dark", theme.dark, "copy", NativeTheme.t("复制"),
            "paste", NativeTheme.t("粘贴"), "cut", NativeTheme.t("…（已截断）"),
            "exited", NativeTheme.t("终端进程已退出")));
    }

    void copy(String text) {
        if (text.isEmpty() || text.length() > 12000) return;
        ClipboardManager clipboard = web.getContext().getSystemService(ClipboardManager.class);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(NativeTheme.t("终端"), text));
    }

    void paste(Binding current) {
        if (current != binding) return;
        Context context = web.getContext();
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        // Use the actual text only, not a content URI or Intent carried in the clipboard.
        CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
        if (text == null) return;
        if (text.length() <= TerminalGatewayClient.MAX_INPUT) {
            post(Map.of("type", "paste", "text", text.toString(), "generation", current.generation()));
        } else Toast.makeText(context, NativeTheme.t("终端粘贴内容过长"), Toast.LENGTH_SHORT).show();
    }

    private void post(Map<String, ?> message) { web.postMessage(JsonWriter.stringify(message)); }
    private static String hex(int color) { return String.format(Locale.ROOT, "#%06x", color & 0xffffff); }
    private static ToolWebPane.BundledAsset asset(String name, String mime) {
        return new ToolWebPane.BundledAsset("native-terminal/" + name, mime);
    }
}
