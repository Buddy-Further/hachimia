package ha.chi.mia.ui.web;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.AdminRequest;
import ha.chi.mia.ui.model.AdminRequest.Call;
import ha.chi.mia.ui.model.AdminRequest.Op;
import ha.chi.mia.ui.model.AdminValues;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.ToolAdminClient;
import ha.chi.mia.ui.net.ToolAdminClient.Trust;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** On-demand administration panel. Only the bundled entry gets a port; all API access remains in Java. */
public final class ToolAdminPanel extends ToolPanel {
    public enum Section { PROJECTS, SCHEDULE, EXTENSIONS, GIT, USAGE, ACCOUNTS, ARCHIVES, CODE, HELP }
    private static final String ENTRY = "/tool-admin.html";
    private static final Map<String, ToolWebPane.BundledAsset> ASSETS = Map.of(
        ENTRY, asset("tool-admin.html", "text/html"),
        "/admin.css", asset("admin.css", "text/css"),
        "/admin-host.js", asset("admin-host.js", "text/javascript"),
        "/admin-projects.js", asset("admin-projects.js", "text/javascript"),
        "/admin-schedule.js", asset("admin-schedule.js", "text/javascript"),
        "/admin-extensions.js", asset("admin-extensions.js", "text/javascript"),
        "/admin-git.js", asset("admin-git.js", "text/javascript"),
        "/admin-usage.js", asset("admin-usage.js", "text/javascript"),
        "/admin-extras.js", asset("admin-extras.js", "text/javascript"));
    private Section section;
    private final String workspace;
    private String targetPath;
    private int targetLine;
    private final CCNativeAdmin composer;
    private final ToolAdminDialog dialog;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::fail;
    private final TextView retry;
    private ToolWebPane page;
    private ToolAdminClient client;
    private ExecutorService worker;
    private boolean disposed, ready, inFlight;
    private int generation;
    private int lastId;
    private int confirmation;

    public ToolAdminPanel(Context context, NativeTheme theme, Section section, String workspace,
                          Consumer<String> insertComposer, Runnable onClose) {
        this(context, theme, section, workspace, "", 0, insertComposer, onClose);
    }

    public ToolAdminPanel(Context context, NativeTheme theme, Section section, String workspace,
                          String targetPath, int targetLine, Consumer<String> insertComposer, Runnable onClose) {
        super(context, theme, NativeTheme.t("工具管理"), onClose);
        this.section = section == null ? Section.PROJECTS : section;
        String pinned = "";
        try { pinned = AdminValues.workspace(workspace); }
        catch (IllegalArgumentException invalid) { /* Disable workspace-scoped tools instead of guessing a directory. */ }
        this.workspace = pinned;
        this.targetPath = targetPath == null ? "" : targetPath.trim();
        this.targetLine = Math.max(0, targetLine);
        composer = new CCNativeAdmin(insertComposer);
        dialog = new ToolAdminDialog(context);
        retry = action(NativeTheme.t("重试"), NativeTheme.t("重试"), this::open);
        if (NativeHostBridge.bridgeOnly()) open();
        else { retry.setVisibility(GONE); status(NativeTheme.t("工具页面不可用")); }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (page != null) page.setActive(getWindowVisibility() == VISIBLE);
    }

    private void open() {
        if (disposed || !NativeHostBridge.bridgeOnly()) return;
        stopPage();
        int openGeneration = generation;
        client = new ToolAdminClient(getContext());
        worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "native-admin"));
        retry.setVisibility(GONE);
        status(NativeTheme.t("加载中…"));
        page = new ToolWebPane(getContext(), ENTRY, ASSETS, Set.of(), null,
            text -> { if (generation == openGeneration) received(text); }, this::fail, ToolWebPane.Policy.ADMIN);
        body.addView(page);
        page.start(theme.bg);
        page.setActive(getWindowVisibility() == VISIBLE);
        ui.postDelayed(timeout, 15000);
    }

    private void received(String raw) {
        if (disposed || page == null || raw.length() > AdminRequest.MAX_WIRE) return;
        Map<String, Object> m;
        try { m = MiniJson.asObj(MiniJson.parse(raw)); }
        catch (IllegalArgumentException invalid) { return; }
        String kind = MiniJson.str(m, "type", "");
        if (!ready) {
            if (!m.keySet().equals(Set.of("type")) || !kind.equals("ready")) return;
            ready = true;
            ui.removeCallbacks(timeout);
            status("");
            sendTheme();
            if (!targetPath.isEmpty()) {
                send(Map.of("type", "init", "section", section.name(), "workspace", !workspace.isEmpty(),
                    "composer", composer.available(), "target", Map.of("path", targetPath, "line", targetLine)));
            } else {
                send(Map.of("type", "init", "section", section.name(), "workspace", !workspace.isEmpty(),
                    "composer", composer.available()));
            }
            return;
        }
        Object idValue = m.get("id");
        if (!(idValue instanceof Long n) || n <= lastId || n > Integer.MAX_VALUE) return;
        int id = n.intValue();
        lastId = id;
        if (getWindowVisibility() != VISIBLE || !isAttachedToWindow()) { reply(id, "cancelled", Map.of()); return; }
        if (inFlight) { reply(id, "busy", Map.of()); return; }
        if (kind.equals("composer") && m.keySet().equals(Set.of("type", "id", "text"))) {
            insert(id, m.get("text"));
            return;
        }
        if (!kind.equals("request") || !m.keySet().equals(Set.of("type", "id", "op", "args"))) { reply(id, "invalid", Map.of()); return; }
        Call call;
        try { call = AdminRequest.route(m.get("op"), m.get("args"), workspace); }
        catch (IllegalArgumentException invalid) { reply(id, "invalid", Map.of()); return; }
        inFlight = true;
        int gen = generation;
        if (call.requiresConfirmation()) {
            confirmation = id;
            dialog.ask(call, secret -> {
                if (!active(gen)) return;
                confirmation = 0;
                if (secret == null || getWindowVisibility() != VISIBLE) finish(id, "cancelled", Map.of());
                else execute(gen, id, call, secret, null);
            });
        } else execute(gen, id, call, "", null);
    }

    private void insert(int id, Object value) {
        if (!composer.available()) { reply(id, "unavailable", Map.of()); return; }
        String text;
        try { text = AdminValues.composer(value); }
        catch (IllegalArgumentException invalid) { reply(id, "invalid", Map.of()); return; }
        inFlight = true;
        confirmation = id;
        int gen = generation;
        dialog.insert(text, yes -> {
            if (!active(gen)) return;
            confirmation = 0;
            if (yes == null || getWindowVisibility() != VISIBLE) { finish(id, "cancelled", Map.of()); return; }
            try { composer.insertComposer(text); }
            catch (RuntimeException error) { finish(id, "unavailable", Map.of()); return; }
            finish(id, "", Map.of());
        });
    }

    private void execute(int gen, int id, Call call, String secret, Trust trust) {
        ToolAdminClient bound = client;
        if (bound == null || worker == null) return;
        worker.execute(() -> {
            var r = bound.execute(call, secret, trust);
            if (Thread.currentThread().isInterrupted()) return;
            // Do not serialize native-only data, including the OAuth URL and Git fingerprint.
            if (r.trust() != null || call.op() == Op.LOGIN_OPEN) ui.post(() -> special(gen, id, call, r));
            else {
                String message = response(id, r.error(), r.data());
                ui.post(() -> {
                    if (!active(gen)) return;
                    inFlight = false;
                    page.postMessage(message);
                });
            }
        });
    }

    private void special(int gen, int id, Call call, ToolAdminClient.Result r) {
        if (!active(gen)) return;
        if (getWindowVisibility() != VISIBLE) { finish(id, "cancelled", Map.of()); return; }
        if (r.trust() != null) {
            confirmation = id;
            dialog.trust(r.trust().risks(), yes -> {
                if (!active(gen)) return;
                confirmation = 0;
                if (yes == null || getWindowVisibility() != VISIBLE) finish(id, "cancelled", Map.of());
                else execute(gen, id, call, "", r.trust());
            });
            return;
        }
        String url = AdminValues.oauthUrl(r.data().get("oauth"));
        if (!r.error().isEmpty() || url.isEmpty()) { finish(id, "oauth_unavailable", Map.of()); return; }
        try {
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
            getContext().startActivity(view);
            finish(id, "", Map.of());
        } catch (ActivityNotFoundException | SecurityException e) { finish(id, "oauth_unavailable", Map.of()); }
    }

    private static String response(int id, String error, Map<String, Object> data) {
        return JsonWriter.stringify(Map.of("type", "reply", "id", id, "ok", error.isEmpty(), "error", error, "data", data));
    }
    private void reply(int id, String error, Map<String, Object> data) {
        if (page != null) page.postMessage(response(id, error, data));
    }
    private void finish(int id, String error, Map<String, Object> data) {
        inFlight = false;
        reply(id, error, data);
    }
    private boolean active(int gen) { return !disposed && ready && page != null && generation == gen; }
    private void send(Map<String, ?> value) { if (page != null) page.postMessage(JsonWriter.stringify(value)); }

    @Override public void applyTheme(NativeTheme next) { super.applyTheme(next); sendTheme(); }
    private void sendTheme() {
        if (!ready || page == null) return;
        page.setToolBackground(theme.bg);
        send(Map.of("type", "theme", "bg", ThemeTokens.toLowerHex(theme.bg), "fg", ThemeTokens.toLowerHex(theme.fg),
            "muted", ThemeTokens.toLowerHex(theme.fgSub), "surface", ThemeTokens.toLowerHex(theme.tokens.bg2),
            "border", ThemeTokens.toLowerHex(theme.border), "accent", ThemeTokens.toLowerHex(theme.accent), "lang", NativeHostBridge.lang()));
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (page != null) page.setActive(visibility == VISIBLE);
        if (visibility != VISIBLE && confirmation != 0) dialog.close();
    }
    @Override protected void onDetachedFromWindow() { destroy(); super.onDetachedFromWindow(); }

    private void fail() {
        if (disposed) return;
        stopPage();
        retry.setVisibility(VISIBLE);
        status(NativeTheme.t("工具页面不可用"));
    }
    private void stopPage() {
        generation++;
        ready = false;
        inFlight = false;
        confirmation = 0;
        lastId = 0;
        ui.removeCallbacksAndMessages(null);
        dialog.close();
        if (client != null) { client.close(); client = null; }
        if (worker != null) { worker.shutdownNow(); worker = null; }
        if (page != null) { page.destroy(); body.removeView(page); page = null; }
    }
    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        stopPage();
        composer.close();
    }
    public void openTarget(Section nextSection, String nextTarget, int nextLine) {
        Section targetSection = nextSection == null ? section : nextSection;
        String cleanTarget = nextTarget == null ? "" : nextTarget.trim();
        int cleanLine = Math.max(0, nextLine);
        this.section = targetSection;
        this.targetPath = cleanTarget;
        this.targetLine = cleanLine;
        if (ready && page != null) {
            send(Map.of("type", "target", "section", targetSection.name(), "path", cleanTarget, "line", cleanLine));
        }
    }

    private static ToolWebPane.BundledAsset asset(String name, String mime) {
        return new ToolWebPane.BundledAsset("native-admin/" + name, mime);
    }
}
