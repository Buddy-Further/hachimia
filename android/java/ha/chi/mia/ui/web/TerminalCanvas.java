package ha.chi.mia.ui.web;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.TerminalGatewayClient;
import ha.chi.mia.ui.net.TerminalGatewayClient.Session;
import ha.chi.mia.ui.net.TerminalGatewayClient.StreamScope;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.LinkedHashMap;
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

    record Binding(String id, long generation, StreamScope scope, boolean writable) {}
    interface Listener {
        void ready();
        void failed();
        void inputLost();
        void exited(Binding binding);
        void outputState(TerminalOutput.State state);
        void message(Binding binding, String type, Map<String, Object> data);
    }

    private final Listener listener;
    private final ToolWebPane web;
    private final TerminalOutput output;
    private Binding binding;
    private long sequence;
    private boolean ready;

    TerminalCanvas(Context context, TerminalGatewayClient gateway, Handler ui, Listener listener) {
        this.listener = listener;
        web = new ToolWebPane(context, ENTRY, BUNDLED, XTERM, null, this::receive, listener::failed);
        output = new TerminalOutput(ui, gateway, web::postMessage, this::outputState);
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
            output.bind(next.id(), next.generation(), next.scope());
            post(Map.of("type", "show", "id", next.id(), "generation", next.generation(), "alive", session.alive(), "writable", next.writable()));
        }
    }

    void dismiss(String id) { post(Map.of("type", "drop", "id", id)); }
    void openTextView() { if (ready && binding != null) post(Map.of("type", "openTextView")); }

    private void release() {
        Binding previous = binding;
        binding = null;
        output.clear();
        if (previous != null) previous.scope().close();
    }

    void destroy() {
        release();
        ready = false;
        output.destroy();
        web.destroy();
    }

    private void outputState(long generation, TerminalOutput.State state) {
        Binding current = binding;
        if (current == null || current.generation() != generation) return;
        switch (state) {
            case MISSING -> unavailable(current);
            case WAITING, FAILED -> {
                post(Map.of("type", "waiting", "generation", generation));
                listener.outputState(state);
            }
            case CONNECTED -> listener.outputState(state);
        }
    }

    void unavailable(Binding current) {
        if (binding != current) return;
        output.clear();
        current.scope().close();
        post(Map.of("type", "unavailable", "generation", current.generation()));
        listener.exited(current);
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
        switch (type) {
            case "subscribe" -> output.subscribe(current.generation());
            case "frameAck" -> output.acknowledge(current.generation(), MiniJson.numLong(data, "serial", -1),
                MiniJson.bool(data, "accepted", false));
            case "exit" -> {
                output.clear();
                current.scope().close();
                listener.exited(current);
            }
            default -> listener.message(current, type, data);
        }
    }

    void theme(NativeTheme theme) {
        web.setToolBackground(theme.bg);
        if (!ready) return;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "theme");
        payload.put("bg", hex(theme.bg));
        payload.put("codeBg", hex(theme.codeBg));
        payload.put("bg2", hex(theme.tokens.bg2));
        payload.put("bg4", hex(theme.tokens.bg3));
        payload.put("border", hexAlpha(theme.tokens.border));
        payload.put("fg", hex(theme.fg));
        payload.put("accent", hex(theme.accent));
        payload.put("onAccent", hex(theme.tokens.onAccent));
        payload.put("muted", hex(theme.fgSub));
        payload.put("dark", theme.dark);
        payload.put("radius", Math.round(theme.tokens.rules.cornerOrZeroDp(9f)));
        payload.put("btnRadius", Math.round(theme.tokens.rules.cornerOrZeroDp(7f)));
        payload.put("copy", NativeTheme.t("复制"));
        payload.put("paste", NativeTheme.t("粘贴"));
        payload.put("close", NativeTheme.t("关闭"));
        payload.put("selectHint", NativeTheme.t("长按选择文字"));
        payload.put("cut", NativeTheme.t("…（已截断）"));
        payload.put("exited", NativeTheme.t("终端进程已退出"));
        post(payload);
    }

    void copy(String text, boolean selected, boolean cut) {
        if (text.isEmpty() || text.length() > 12000) return;
        Context context = web.getContext();
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(NativeTheme.t("终端"), text));
            String msg = selected ? NativeTheme.t("已复制选中内容")
                : cut ? NativeTheme.t("已复制最后 3000 行") : NativeTheme.t("已复制全部");
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
        }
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
    private static String hexAlpha(int color) {
        int a = (color >>> 24) & 0xff;
        if (a == 255) return hex(color);
        return String.format(Locale.ROOT, "rgba(%d,%d,%d,%.3f)", (color >> 16) & 0xff, (color >> 8) & 0xff, color & 0xff, a / 255f);
    }
    private static ToolWebPane.BundledAsset asset(String name, String mime) {
        return new ToolWebPane.BundledAsset("native-terminal/" + name, mime);
    }
}
