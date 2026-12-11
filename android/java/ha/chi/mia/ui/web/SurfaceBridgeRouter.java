package ha.chi.mia.ui.web;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.util.Base64;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Handles WebMessagePort traffic between the isolated surface JS shim and native host callbacks. */
public final class SurfaceBridgeRouter {
    private static final int INITIAL_UPLOAD_BUF = 64 * 1024;

    private static final class ExactBuffer extends ByteArrayOutputStream {
        ExactBuffer(int initialCap) { super(initialCap); }
        byte[] detachBytes() { return count == buf.length ? buf : toByteArray(); }
    }

    private static final class PendingUpload {
        final int id;
        final String method, path, ct, lang;
        final ExactBuffer buf;
        PendingUpload(int id, String method, String path, String ct, String lang, int initialCap) {
            this.id = id; this.method = method; this.path = path; this.ct = ct; this.lang = lang;
            this.buf = new ExactBuffer(initialCap);
        }
    }

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final SurfaceGatewayClient gateway;
    private final NativeWebSurfacePane.Host host;
    private final BooleanSupplier isDestroyed;
    private final Consumer<Map<String, Object>> postJson;
    private final Runnable markReady;
    private final Consumer<String> updateCurrentPage;
    private final Supplier<String> savedLangPref;
    private final SharedPreferences testPrefs;
    private final boolean allowHostMaintenance;
    private final Map<Integer, PendingUpload> pendingUploads = new HashMap<>();
    private final SurfaceUploadBudget budget = new SurfaceUploadBudget();
    private NativeTheme theme;
    private String lastSyncedSkin = "", lastSyncedMode = "", lastSyncedAccent = "";
    private String lastSyncedAccentPair = "", lastSyncedSkinPal = "", lastSyncedGcPal = "";
    private String lastSyncedUiFont = "", lastSyncedReadFont = "", lastSyncedFs = "", lastSyncedLang = "";
    private Runnable onThemePrefStored;

    SurfaceBridgeRouter(
        Activity act, NativeTheme theme, Handler ui, ExecutorService io, SurfaceGatewayClient gateway,
        NativeWebSurfacePane.Host host, BooleanSupplier isDestroyed,
        Consumer<Map<String, Object>> postJson, Runnable markReady, Consumer<String> updateCurrentPage, boolean allowHostMaintenance
    ) {
        this.act = act; this.theme = theme; this.ui = ui; this.io = io; this.gateway = gateway;
        this.host = host; this.isDestroyed = isDestroyed; this.postJson = postJson;
        this.markReady = markReady; this.updateCurrentPage = updateCurrentPage;
        this.savedLangPref = () -> SurfaceAssetLoader.surfacePrefs(act).getString("ccapp.lang", "");
        this.testPrefs = null; this.allowHostMaintenance = allowHostMaintenance;
        syncLastSyncedPrefs();
        String saved = savedLangPref.get();
        lastSyncedLang = (saved != null && !saved.isEmpty()) ? saved : NativeHostBridge.lang();
    }

    private SurfaceBridgeRouter(String initialLang, Supplier<String> savedLangPref, NativeWebSurfacePane.Host host) {
        this.act = null; this.theme = null; this.ui = null; this.io = null; this.gateway = null;
        this.host = host; this.isDestroyed = () -> false; this.postJson = m -> {};
        this.markReady = () -> {}; this.updateCurrentPage = p -> {};
        this.savedLangPref = savedLangPref; this.testPrefs = null; this.allowHostMaintenance = false;
        this.lastSyncedLang = initialLang == null ? "" : initialLang;
    }

    SurfaceBridgeRouter(NativeWebSurfacePane.Host host, SharedPreferences uiPrefs, Consumer<Map<String, Object>> postJson) {
        this.act = null; this.theme = null; this.ui = null; this.io = null; this.gateway = null;
        this.host = host; this.isDestroyed = () -> false; this.postJson = postJson == null ? m -> {} : postJson;
        this.markReady = () -> {}; this.updateCurrentPage = p -> {};
        this.testPrefs = uiPrefs; this.allowHostMaintenance = false;
        this.savedLangPref = () -> uiPrefs == null ? "" : uiPrefs.getString("ccapp.lang", "");
        String saved = savedLangPref.get();
        this.lastSyncedLang = saved != null ? saved : "";
    }

    public static SurfaceBridgeRouter createForTest(String initialLang, Supplier<String> savedLangPref, NativeWebSurfacePane.Host host) {
        return new SurfaceBridgeRouter(initialLang, savedLangPref, host);
    }
    public static SurfaceBridgeRouter createForTest(NativeWebSurfacePane.Host host, SharedPreferences uiPrefs, Consumer<Map<String, Object>> postJson) {
        return new SurfaceBridgeRouter(host, uiPrefs, postJson);
    }
    public void setOnThemePrefStored(Runnable listener) { this.onThemePrefStored = listener; }
    public void dispatchForTest(String raw) { dispatch(raw); }

    private void syncLastSyncedPrefs() {
        Map<String, String> up = NativeHostBridge.readUiPrefs(act);
        ThemePrefs tp = ThemePrefs.read(act);
        lastSyncedSkin = tp.skin; lastSyncedMode = tp.mode;
        lastSyncedUiFont = tp.uifont; lastSyncedReadFont = tp.readfont; lastSyncedFs = tp.fs;
        lastSyncedAccent = up.getOrDefault(ThemePrefs.KEY_ACCENT, "");
        lastSyncedAccentPair = up.getOrDefault(ThemePrefs.KEY_ACCENT_LIGHT, "") + "|" + up.getOrDefault(ThemePrefs.KEY_ACCENT_DARK, "");
        lastSyncedSkinPal = up.getOrDefault(ThemePrefs.KEY_PAL_LIGHT, "") + "|" + up.getOrDefault(ThemePrefs.KEY_PAL_DARK, "");
        lastSyncedGcPal = up.getOrDefault(ThemePrefs.KEY_GC_PAL_LIGHT, "");
    }

    void updateTheme(NativeTheme next) {
        if (next != null) { this.theme = next; syncLastSyncedPrefs(); }
    }

    /** 销毁或更换 WebMessagePort 时清空在途上传缓冲与配额（B5-03）。 */
    void clear() { pendingUploads.clear(); budget.clearAll(); }

    void dispatch(String raw) {
        if (isDestroyed.getAsBoolean() || raw == null || raw.isEmpty()) return;
        Object parsed;
        try { parsed = MiniJson.parse(raw); }
        catch (RuntimeException invalid) { return; }
        Map<String, Object> msg = MiniJson.asObj(parsed);
        switch (MiniJson.str(msg, "t", "")) {
            case "ready" -> { /* shim connected; ctrl_ready marks app.js controller ready */ }
            case "ctrl_ready" -> markReady.run();
            case "api" -> handleApiCall(msg);
            case "api_start" -> handleApiStart(msg);
            case "api_chunk" -> handleApiChunk(msg);
            case "api_end" -> handleApiEnd(msg);
            case "api_abort" -> { int abortId = MiniJson.numInt(msg, "id", 0); pendingUploads.remove(abortId); budget.abort(abortId); }
            case "pref_set" -> handlePrefChange(
                MiniJson.str(msg, "k", ""), MiniJson.str(msg, "v", ""), false, MiniJson.numInt(msg, "ackId", 0));
            case "pref_del" -> handlePrefChange(MiniJson.str(msg, "k", ""), null, true, 0);
            case "theme_sync" -> handleThemeSync(msg);
            case "ui_changed" -> { String uk = MiniJson.str(msg, "key", ""); Object uv = msg.get("val"); host.onUiPrefChanged(uk, uv); NativeWebSurfacePane.notifyUiPrefChanged(host, uk, uv); }
            case "title" -> {
                String pg = MiniJson.str(msg, "page", "");
                if (!pg.isEmpty()) updateCurrentPage.accept(pg);
                host.onTitleChanged(pg, MiniJson.str(msg, "title", ""), MiniJson.str(msg, "sub", ""));
            }
            case "page_changed" -> {
                String pg = MiniJson.str(msg, "page", "");
                if (!pg.isEmpty()) { updateCurrentPage.accept(pg); host.onPageChanged(pg); }
            }
            case "action" -> handleAction(msg);
            case "viewer_dirty" -> host.onViewerDirtyChanged(MiniJson.bool(msg, "dirty", false), MiniJson.str(msg, "path", ""));
            case "back_res" -> { if (!MiniJson.bool(msg, "handled", false)) host.onCloseRequested(); }
            default -> { /* ignore unknown message */ }
        }
    }

    private void handleApiCall(Map<String, Object> msg) {
        int id = MiniJson.numInt(msg, "id", 0);
        String method = MiniJson.str(msg, "method", "GET");
        String path = MiniJson.str(msg, "path", "");
        String ct = MiniJson.str(msg, "ct", "");
        String lang = MiniJson.str(msg, "lang", "");
        // 普通 API 与分片 API 共享前置门禁，拦截前不做 Base64 解码或分配（B5-12）
        if (!SurfaceRoutePolicy.isAllowedApi(method, path)) {
            postApiError(id, "Blocked surface API route: " + method + " " + path);
            return;
        }
        byte[] body = null;
        if (msg.containsKey("bodyB64") && msg.get("bodyB64") instanceof String b64) {
            try { body = Base64.decode(b64, Base64.DEFAULT); }
            catch (IllegalArgumentException ignored) { body = new byte[0]; }
        } else if (msg.containsKey("body") && msg.get("body") instanceof String s) {
            body = s.getBytes(StandardCharsets.UTF_8);
        }
        String quotaErr = budget.reserveTask(id, body == null ? 0 : body.length);
        if (quotaErr != null) { postApiError(id, quotaErr); return; }
        executeApiRequest(id, method, path, body, ct, lang, 30_000);
    }

    private void handleApiStart(Map<String, Object> msg) {
        int id = MiniJson.numInt(msg, "id", 0), total = MiniJson.numInt(msg, "total", 0);
        String method = MiniJson.str(msg, "method", "POST"), path = MiniJson.str(msg, "path", "");
        String ct = MiniJson.str(msg, "ct", "application/octet-stream"), lang = MiniJson.str(msg, "lang", "");
        if (!SurfaceRoutePolicy.isAllowedApi(method, path)) { postApiError(id, "Blocked surface API route: " + method + " " + path); return; }
        String quotaErr = budget.beginUpload(id, total);
        if (quotaErr != null) { postApiError(id, quotaErr); return; }
        // 按需增长，不在 api_start 时一次性预分配 42 MiB 整块缓冲（B5-03）
        pendingUploads.put(id, new PendingUpload(id, method, path, ct, lang, total > 0 ? Math.min(total, INITIAL_UPLOAD_BUF) : 4096));
    }

    private void handleApiChunk(Map<String, Object> msg) {
        int id = MiniJson.numInt(msg, "id", 0);
        PendingUpload up = pendingUploads.get(id);
        if (up == null || !(msg.get("b64") instanceof String b64) || b64.isEmpty()) return;
        byte[] chunk;
        try { chunk = Base64.decode(b64, Base64.DEFAULT); }
        catch (IllegalArgumentException bad) {
            pendingUploads.remove(id); budget.abort(id); postApiError(id, "Invalid upload chunk");
            return;
        }
        String chunkErr = budget.acceptChunk(id, chunk.length);
        if (chunkErr != null) { pendingUploads.remove(id); postApiError(id, chunkErr); return; }
        up.buf.write(chunk, 0, chunk.length);
    }

    private void handleApiEnd(Map<String, Object> msg) {
        int id = MiniJson.numInt(msg, "id", 0);
        PendingUpload up = pendingUploads.remove(id);
        if (up == null) return;
        String finErr = budget.finishUploadToTask(id);
        if (finErr != null) { postApiError(id, finErr); return; }
        byte[] body = up.buf.detachBytes();
        executeApiRequest(up.id, up.method, up.path, body, up.ct, up.lang, 60_000);
    }

    private void postApiError(int id, String err) {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("t", "api_res"); reply.put("id", id);
        reply.put("err", err == null ? "Gateway error" : err);
        postJson.accept(reply);
    }

    private void executeApiRequest(int id, String method, String path, byte[] reqBody, String ct, String lang, int timeoutMs) {
        try {
            io.execute(() -> {
                try {
                    if (isDestroyed.getAsBoolean() || budget.isAborted(id)) return;
                    Map<String, Object> reply = new LinkedHashMap<>();
                    reply.put("t", "api_res");
                    reply.put("id", id);
                    try {
                        SurfaceGatewayClient.RawReply r = gateway.request(method, path, reqBody, ct, lang, timeoutMs);
                        if (isDestroyed.getAsBoolean() || budget.isAborted(id)) return;
                        reply.put("status", r.status());
                        reply.put("ct", r.contentType());
                        reply.put("disp", r.contentDisposition());
                        if (!r.mtime().isEmpty()) reply.put("mtime", r.mtime());
                        reply.put("bodyB64", Base64.encodeToString(r.body(), Base64.NO_WRAP));
                        boolean mutated = !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)
                            && r.status() >= 200 && r.status() < 300;
                        if (mutated) SurfaceLocalAssets.syncUserFontMutation(act, path, reqBody, r.body());
                        ui.post(() -> {
                            if (isDestroyed.getAsBoolean()) return;
                            postJson.accept(reply);
                            if (mutated) host.onDataMutated(path);
                        });
                    } catch (IOException e) {
                        reply.put("err", e.getMessage() == null ? "Gateway error" : e.getMessage());
                        ui.post(() -> { if (!isDestroyed.getAsBoolean()) postJson.accept(reply); });
                    }
                } finally {
                    budget.releaseTask(id);
                }
            });
        } catch (RuntimeException rejected) {
            budget.releaseTask(id);
            if (!isDestroyed.getAsBoolean()) postApiError(id, "Surface executor closed");
        }
    }

    public static boolean shouldPersistLanguageSync(String savedPref, String incomingPref) {
        if ("auto".equals(savedPref) || "auto".equals(incomingPref)) return false;
        return (savedPref != null && !savedPref.isEmpty()) || (incomingPref != null && !incomingPref.isEmpty());
    }

    private void handlePrefChange(String key, String value, boolean remove, int ackId) {
        if (SurfaceRoutePolicy.isSurfaceDraftKey(key)) {
            String next = (remove || !SurfaceRoutePolicy.isAllowedSurfacePref(key, value)) ? null : value;
            if (testPrefs != null) SurfaceAssetLoader.saveSurfaceDraftToPrefs(testPrefs, key, next);
            else SurfaceAssetLoader.saveSurfaceDraft(act, key, next);
            NativeWebSurfacePane.notifyPrefChanged(host, key, next);
            if (ackId > 0) postJson.accept(Map.of("t", "pref_ack", "id", ackId, "k", key));
            return;
        }
        if (!SurfaceRoutePolicy.isAllowedSurfacePref(key, remove ? null : value)) return;
        SharedPreferences sp = testPrefs != null ? testPrefs : SurfaceAssetLoader.surfacePrefs(act);
        SharedPreferences.Editor ed = sp.edit();
        if (remove || value == null) ed.remove(key);
        else ed.putString(key, value);
        if ("ccapp.lang".equals(key)) ed.commit();
        else ed.apply();

        if ("ccapp.uifont".equals(key)) {
            String uf = value == null ? "cc" : value;
            if (!uf.equals(lastSyncedUiFont)) {
                lastSyncedUiFont = uf;
                ThemePrefs.saveUiFont(act, uf);
                host.onThemePreferenceChanged();
            }
        } else if ("ccapp.readfont".equals(key)) {
            String rf = value == null ? "serif" : value;
            if (!rf.equals(lastSyncedReadFont)) {
                lastSyncedReadFont = rf;
                ThemePrefs.saveReadFont(act, rf);
                host.onThemePreferenceChanged();
            }
        } else if ("ccapp.fs".equals(key)) {
            String fs = value == null ? "m" : value;
            if (!fs.equals(lastSyncedFs)) {
                lastSyncedFs = fs;
                ThemePrefs.saveFontSize(act, fs);
                host.onThemePreferenceChanged();
            }
        } else if ("cc.profile".equals(key)) {
            host.onProfileChanged(remove || value == null ? "{}" : value);
        } else if ("ccapp.lang".equals(key)) {
            String nextLang = (remove || value == null || value.isEmpty()) ? "auto" : value;
            if (!nextLang.equals(lastSyncedLang)) {
                lastSyncedLang = nextLang;
                NativeHostBridge.writeUiPref(act, "lang", nextLang);
                host.onLanguageChanged(nextLang);
            }
        } else if ("cc.ui".equals(key) && value != null) {
            try {
                Map<String, Object> uiMap = MiniJson.asObj(MiniJson.parse(value));
                String accent = MiniJson.str(uiMap, "accent", "");
                if (!accent.equals(lastSyncedAccent)) {
                    lastSyncedAccent = accent;
                    ThemePrefs.saveAccent(act, accent);
                    host.onThemePreferenceChanged();
                }
            } catch (RuntimeException ignored) { /* ignore malformed json */ }
        }
        if (SurfaceLocalAssets.isThemeSignaturePref(key) && onThemePrefStored != null) onThemePrefStored.run();
        NativeWebSurfacePane.notifyPrefChanged(host, key, remove ? null : value);
        if (ackId > 0) postJson.accept(Map.of("t", "pref_ack", "id", ackId, "k", key));
    }

    private void handleThemeSync(Map<String, Object> msg) {
        switch (MiniJson.str(msg, "kind", "")) {
            case "skin" -> {
                String v = MiniJson.str(msg, "value", "");
                if (!v.isEmpty() && !v.equals(lastSyncedSkin)) {
                    lastSyncedSkin = v;
                    ThemePrefs.saveSkin(act, v);
                    host.onThemePreferenceChanged();
                }
            }
            case "mode" -> {
                String v = MiniJson.str(msg, "value", "");
                if (!v.isEmpty() && !v.equals(lastSyncedMode)) {
                    lastSyncedMode = v;
                    ThemePrefs.saveMode(act, v);
                    NativeHostBridge.syncThemePrefs(act);
                    host.onThemePreferenceChanged();
                }
            }
            case "accent" -> {
                String l = MiniJson.str(msg, "light", ""), d = MiniJson.str(msg, "dark", "");
                String pair = l + "|" + d;
                if (!pair.equals(lastSyncedAccentPair)) {
                    lastSyncedAccentPair = pair;
                    ThemePrefs.syncAccentPrefs(act, l, d);
                    host.onThemePreferenceChanged();
                }
            }
            case "skinPal" -> {
                String l = MiniJson.str(msg, "light", ""), d = MiniJson.str(msg, "dark", "");
                String pair = l + "|" + d;
                if (!pair.equals(lastSyncedSkinPal)) {
                    lastSyncedSkinPal = pair;
                    ThemePrefs.syncShisePalettes(act, l, d);
                    host.onThemePreferenceChanged();
                }
            }
            case "gcPal" -> {
                String l = MiniJson.str(msg, "light", "");
                if (!l.equals(lastSyncedGcPal)) {
                    lastSyncedGcPal = l;
                    if (ThemePrefs.isPal8(l)) NativeHostBridge.writeUiPref(act, ThemePrefs.KEY_GC_PAL_LIGHT, l);
                    host.onThemePreferenceChanged();
                }
            }
            case "bars" -> NativeHostBridge.applySystemBars(act, MiniJson.bool(msg, "dark", false));
            case "lang" -> {
                String lang = MiniJson.str(msg, "value", "");
                String incomingPref = MiniJson.str(msg, "pref", "");
                String savedPref = savedLangPref.get();
                boolean savedEmpty = savedPref == null || savedPref.isEmpty();
                if ("auto".equals(savedPref) || (savedEmpty && "auto".equals(incomingPref))) {
                    if (!"auto".equals(lastSyncedLang)) { lastSyncedLang = "auto"; host.onLanguageChanged("auto"); }
                } else if (shouldPersistLanguageSync(savedPref, incomingPref)) {
                    if (!lang.isEmpty() && !lang.equals(lastSyncedLang)) { lastSyncedLang = lang; host.onLanguageChanged(lang); }
                }
            }
            default -> { /* ignore */ }
        }
    }

    private void handleAction(Map<String, Object> msg) {
        switch (MiniJson.str(msg, "act", "")) {
            case "close" -> host.onCloseRequested();
            case "open_page" -> host.onOpenPage(MiniJson.str(msg, "page", ""), MiniJson.str(msg, "sub", ""));
            case "open_settings" -> host.onOpenSettings(MiniJson.str(msg, "cat", ""), false, false);
            case "open_session" -> host.onOpenSession(MiniJson.str(msg, "sid", ""), MiniJson.str(msg, "q", ""), MiniJson.str(msg, "uuid", ""), MiniJson.numInt(msg, "para", 0));
            case "new_chat" -> host.onNewChat("", "", "");
            case "new_chat_in_project" -> host.onNewChat(MiniJson.str(msg, "projectId", ""), MiniJson.str(msg, "path", ""), MiniJson.str(msg, "name", ""));
            case "open_files" -> host.onOpenFiles(MiniJson.str(msg, "path", ""));
            case "open_path" -> host.onOpenPath(MiniJson.str(msg, "path", ""), MiniJson.numInt(msg, "line", 0));
            case "open_term" -> host.onOpenTerm(MiniJson.str(msg, "cwd", ""), MiniJson.str(msg, "login", ""));
            case "open_git" -> host.onOpenGit(MiniJson.str(msg, "cwd", ""));
            case "open_browser" -> host.onOpenBrowser(MiniJson.str(msg, "url", ""));
            case "insert_draft" -> host.onInsertDraft(MiniJson.str(msg, "text", ""));
            case "open_cmd_palette" -> host.onOpenCmdPalette();
            case "nav_pins_edit" -> host.onEditNavPins();
            case "copy_text" -> copyTextToClipboard(MiniJson.str(msg, "text", ""));
            case "open_url" -> openExternalUrl(MiniJson.str(msg, "url", ""));
            case "share_text" -> sharePlainText(MiniJson.str(msg, "text", ""));
            case "share_file" -> host.onShareFile(MiniJson.str(msg, "path", ""));
            case "install_apk" -> host.onInstallApk(MiniJson.str(msg, "path", ""));
            case "open_html_preview" -> host.onOpenHtmlPreview(MiniJson.str(msg, "path", ""));
            case "save_as" -> SurfaceSaveAsHelper.startSaveAs(act, MiniJson.str(msg, "path", ""), MiniJson.str(msg, "name", ""), MiniJson.str(msg, "mime", ""));
            case "pick_devkit" -> { if (allowHostMaintenance) NativeHostBridge.requestPickDevkit(act); }
            case "uninstall" -> { if (allowHostMaintenance) { String item = MiniJson.str(msg, "item", ""); if ("devkit".equals(item) || "claude".equals(item) || "agy".equals(item)) NativeHostBridge.requestUninstall(act, item); } }
            default -> { /* ignore */ }
        }
    }

    void openExternalUrl(String url) {
        if (url == null || (!url.startsWith("https://") && !url.startsWith("http://"))) return;
        if (NativeHostBridge.isGatewayUrl(url)) return;
        ThemeDialogHelper.showZeroAnim(ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("打开外部链接")).setMessage(url)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("打开"), (d, w) -> {
                try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (RuntimeException ignored) { /* no browser installed */ }
            }).create(), null);
    }

    private void copyTextToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("hachimia", text));
    }

    private void sharePlainText(String text) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        try { act.startActivity(Intent.createChooser(send, NativeTheme.t("分享"))); }
        catch (RuntimeException ignored) { /* no share target */ }
    }
}
