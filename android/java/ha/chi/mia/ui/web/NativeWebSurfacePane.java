package ha.chi.mia.ui.web;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.LiveStatusQueries;
import ha.chi.mia.ui.model.SurfaceCachePolicy;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * Isolated, cookie-free WebView surface hosting original web pages (9 center pages, settings, or file viewer).
 * Random unresolvable origin, 0 gateway cookies, strict CSP, no MainActivity CCApp bridge; supports warm standby.
 */
public final class NativeWebSurfacePane extends FrameLayout {
    public enum Mode { PAGE, SETTINGS, VIEWER }

    public interface Host {
        void onTitleChanged(String page, String title, String sub);
        void onPageChanged(String page);
        void onCloseRequested();
        void onOpenPage(String page, String sub);
        void onOpenSettings(String cat, boolean triggerIssue, boolean focusProfile);
        void onOpenSession(String sid, String query, String bookmarkUuid, int bookmarkPara);
        void onNewChat(String projectId, String projectPath, String projectName);
        void onOpenFiles(String path);
        void onOpenPath(String path, int line);
        void onOpenTerm(String cwd);
        default void onOpenTerm(String cwd, String login) { onOpenTerm(cwd); }
        default void onSurfacePrefChanged(String key, String value) {}
        default void onShareFile(String path) {}
        default void onInstallApk(String path) {}
        default void onOpenHtmlPreview(String path) {}
        default void onViewerDirtyChanged(boolean dirty, String path) {}
        void onOpenGit(String cwd);
        void onOpenBrowser(String url);
        void onInsertDraft(String text);
        void onOpenCmdPalette();
        void onEditNavPins();
        void onThemePreferenceChanged();
        void onUiPrefChanged(String key, Object val);
        void onProfileChanged(String profileJson);
        void onLanguageChanged(String lang);
        void onDataMutated(String apiPath);
        boolean onLaunchFileChooser(Intent intent, ValueCallback<Uri[]> callback);
    }

    private static final String ENTRY_PATH = "/surface.html";
    private static final String READY_PING_PATH = "/__surface_ready";
    private static final int MAX_PORT_MESSAGE = 16 * 1024 * 1024;

    private final Activity act;
    private final Mode mode;
    private final Host host;
    private final String surfaceHost = UUID.randomUUID() + ".surface.hachimia.invalid";
    private final String origin = "https://" + surfaceHost;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "native-surface-io");
        t.setDaemon(true);
        return t;
    });
    private final SurfaceGatewayClient gateway;
    private final SurfaceChromeHelper chrome;
    private final SurfaceBridgeRouter router;

    private NativeTheme theme;
    private volatile String currentPage, currentSub, currentCat, currentSessionId, currentCwd;
    private volatile boolean pendingTriggerIssue, pendingFocusProfile;
    private volatile LiveStatusModels.LiveSnapshot liveSnapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private int insetL, insetT, insetR, insetB, backSeq, startedSeq, shimReadySeq;
    private boolean ready, pendingNavigate, pendingTheme, pendingInsets, standby;
    private final AtomicInteger htmlSeq = new AtomicInteger(0);
    private volatile String bootLangKey = "", lastThemeSig = "";
    private volatile WebView web;
    private WebMessagePort port;
    private volatile boolean destroyed;
    private static volatile BiConsumer<String, String> prefChangeListener;
    private final Runnable pauseOnStandby = () -> {
        WebView v = web;
        if (!destroyed && standby && v != null) { v.clearFocus(); v.onPause(); }
    };

    public NativeWebSurfacePane(
        Activity act, NativeTheme theme, Mode mode, String page, String sub, String settingsCat,
        boolean triggerIssue, boolean focusProfile, String sessionId, String cwd,
        LiveStatusModels.LiveSnapshot initialSnapshot, Host host
    ) {
        super(act);
        this.act = act;
        this.theme = theme;
        this.mode = mode;
        this.currentPage = page == null ? "" : page;
        this.currentSub = sub == null ? "" : sub;
        this.currentCat = settingsCat == null ? "" : settingsCat;
        this.pendingTriggerIssue = triggerIssue;
        this.pendingFocusProfile = focusProfile;
        this.currentSessionId = sessionId == null ? "" : sessionId;
        this.currentCwd = cwd == null ? "" : cwd;
        this.liveSnapshot = initialSnapshot == null ? LiveStatusModels.LiveSnapshot.EMPTY : initialSnapshot;
        this.host = host;
        this.gateway = new SurfaceGatewayClient(act);
        this.chrome = new SurfaceChromeHelper(act, theme, host::onLaunchFileChooser);
        this.router = new SurfaceBridgeRouter(act, theme, ui, io, gateway, host, () -> destroyed,
            this::postJson, this::onControllerReady, pg -> currentPage = pg, mode == Mode.SETTINGS);
        this.router.setOnThemePrefStored(() -> lastThemeSig = "");
        this.bootLangKey = SurfaceLocalAssets.currentLangKey(act);
        ToolPanel.initializeDevProcess();
        setBackgroundColor(mode == Mode.SETTINGS ? Color.TRANSPARENT : theme.bg);
        setClickable(true);
        startWebView();
    }

    public Mode mode() { return mode; }
    public String currentPage() { return currentPage; }
    public boolean isDestroyed() { return destroyed; }
    public boolean isStandby() { return standby; }
    public boolean isReusableForCurrentLang() {
        return SurfaceCachePolicy.canReuseStandbyPane(
            destroyed, ready, port != null, SurfaceLocalAssets.currentLangKey(act).equals(bootLangKey));
    }
    public boolean needsLanguageReload() {
        return !destroyed && ready && !SurfaceLocalAssets.currentLangKey(act).equals(bootLangKey);
    }

    public void enterStandby() {
        if (destroyed || standby) return;
        standby = true; pendingNavigate = false;
        chrome.dismissActiveForStandby();
        if (port != null) postJson(Map.of("t", "standby"));
        ui.removeCallbacks(pauseOnStandby);
        ui.postDelayed(pauseOnStandby, SurfaceCachePolicy.STANDBY_PAUSE_DELAY_MS);
    }

    public void resumeFromStandby(
        NativeTheme nextTheme, String page, String sub, String cat,
        boolean nextTriggerIssue, boolean nextFocusProfile,
        String sessionId, String cwd, LiveStatusModels.LiveSnapshot snap
    ) {
        if (destroyed) return;
        ui.removeCallbacks(pauseOnStandby);
        standby = false;
        WebView v = web;
        if (v != null) v.onResume();
        if (nextTheme != null) updateNativeChromeTheme(nextTheme);
        else router.updateTheme(this.theme);
        updateTarget(page, sub, cat, sessionId, cwd);
        this.pendingTriggerIssue = false; this.pendingFocusProfile = false;
        this.liveSnapshot = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        postJson(Map.of("t", "prefs_sync", "prefs",
            SurfaceAssetLoader.collectInitialLocalStorage(act, this.theme, bootMode(), this.currentPage)));
        sendThemeIfChanged(false);
        pendingTheme = false;
        if (pendingInsets) { pendingInsets = false; postInsets(); }
        postJson(SurfaceLocalAssets.buildNavigateMessage(act, mode == Mode.VIEWER,
            this.currentPage, this.currentSub, this.currentCat,
            nextTriggerIssue, nextFocusProfile, this.currentSessionId, this.currentCwd, this.liveSnapshot, true));
    }

    private void updateTarget(String page, String sub, String cat, String sessionId, String cwd) {
        if (page != null) this.currentPage = page;
        if (sub != null) this.currentSub = sub;
        if (cat != null) this.currentCat = cat;
        if (sessionId != null) this.currentSessionId = sessionId;
        if (cwd != null) this.currentCwd = cwd;
    }

    public void reloadForLanguageChange() {
        if (destroyed || web == null) return;
        bootLangKey = SurfaceLocalAssets.currentLangKey(act);
        web.reload();
    }

    public void updateLiveState(LiveStatusModels.LiveSnapshot snap) {
        if (destroyed) return;
        this.liveSnapshot = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        if (!standby && port != null) postJson(Map.of("t", "live_state", "state", LiveStatusQueries.toSurfaceLiveState(this.liveSnapshot)));
    }

    public void notifyQuotaUpdated() { if (!destroyed && !standby && port != null) postJson(Map.of("t", "quota_updated")); }
    public void notifyRefresh() { if (!destroyed && !standby && port != null) postJson(Map.of("t", "refresh")); }

    public static boolean dispatchThemeOrDefer(boolean hasPort, Runnable markPending, Runnable sendTheme) {
        if (hasPort) { sendTheme.run(); return true; }
        markPending.run();
        return false;
    }

    public void navigate(String page, String sub, String cat) { navigate(page, sub, cat, false, false, null, null); }

    public void navigate(
        String page, String sub, String cat, boolean nextTriggerIssue, boolean nextFocusProfile,
        String sessionId, String cwd
    ) {
        if (destroyed) return;
        updateTarget(page, sub, cat, sessionId, cwd);
        if (port == null) { pendingNavigate = true; pendingTriggerIssue |= nextTriggerIssue; pendingFocusProfile |= nextFocusProfile; return; }
        pendingTriggerIssue = false; pendingFocusProfile = false;
        postJson(SurfaceLocalAssets.buildNavigateMessage(act, mode == Mode.VIEWER,
            this.currentPage, this.currentSub, this.currentCat,
            nextTriggerIssue, nextFocusProfile, this.currentSessionId, this.currentCwd, null, false));
    }

    public void setSystemInsets(int l, int t, int r, int b) {
        if (l == insetL && t == insetT && r == insetR && b == insetB) return;
        insetL = l; insetT = t; insetR = r; insetB = b;
        if (standby || port == null) pendingInsets = true;
        else { pendingInsets = false; postInsets(); }
    }

    private void postInsets() { postJson(SurfaceLocalAssets.buildInsetsMessage(theme, insetL, insetT, insetR, insetB)); }

    public void applyTheme(NativeTheme next) {
        if (destroyed || next == null) return;
        updateNativeChromeTheme(next);
        dispatchThemeOrDefer(!standby && port != null, () -> pendingTheme = true, () -> sendThemeIfChanged(false));
    }

    private void updateNativeChromeTheme(NativeTheme next) {
        this.theme = next; chrome.updateTheme(next); router.updateTheme(next);
        int bg = mode == Mode.SETTINGS ? Color.TRANSPARENT : next.bg;
        setBackgroundColor(bg);
        WebView v = web; if (v != null) v.setBackgroundColor(bg);
    }

    private void sendThemeIfChanged(boolean force) {
        Map<String, Object> tm = SurfaceAssetLoader.buildThemeMessage(act);
        String sig = SurfaceLocalAssets.themeSignature(tm);
        if (!force && sig.equals(lastThemeSig)) return;
        lastThemeSig = sig;
        postJson(tm);
    }

    private String bootMode() { return mode == Mode.SETTINGS ? "settings" : mode == Mode.VIEWER ? "viewer" : "page"; }

    public void requestBack() {
        if (destroyed) return;
        if (!ready || port == null) { host.onCloseRequested(); return; }
        postJson(Map.of("t", "back", "id", ++backSeq));
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true; standby = false; ready = false;
        ui.removeCallbacksAndMessages(null);
        router.clear(); chrome.destroy(); gateway.close(); io.shutdownNow(); closePort();
        WebView v = web; web = null;
        if (v != null) { if (v.getParent() instanceof ViewGroup p) p.removeView(v); v.destroy(); }
    }

    public static String readStoredProfileJson(android.content.Context ctx) { return SurfaceAssetLoader.surfacePrefs(ctx).getString("cc.profile", "{}"); }
    public static String readStoredUiJson(android.content.Context ctx) { return SurfaceAssetLoader.surfacePrefs(ctx).getString("cc.ui", "{}"); }
    public static void writeStoredUiJson(android.content.Context ctx, String json) { SurfaceAssetLoader.surfacePrefs(ctx).edit().putString("cc.ui", json == null ? "{}" : json).apply(); }
    public static String readSurfacePref(android.content.Context ctx, String key) {
        return (ctx == null || key == null || key.isEmpty()) ? "" : SurfaceAssetLoader.surfacePrefs(ctx).getString(key, "");
    }
    public static void writeSurfacePref(android.content.Context ctx, String key, String value) {
        if (ctx == null || key == null || key.isEmpty()) return;
        android.content.SharedPreferences.Editor ed = SurfaceAssetLoader.surfacePrefs(ctx).edit();
        if (value == null) ed.remove(key); else ed.putString(key, value);
        ed.apply();
    }
    public static void setPrefChangeListener(BiConsumer<String, String> listener) { prefChangeListener = listener; }

    static void notifyPrefChanged(Host host, String key, String value) {
        if (key == null || key.isEmpty()) return;
        if (host != null) host.onSurfacePrefChanged(key, value);
        BiConsumer<String, String> l = prefChangeListener;
        if (l != null) l.accept(key, value);
    }

    static void notifyUiPrefChanged(Host host, String uiKey, Object val) {
        if (uiKey == null || uiKey.isEmpty()) return;
        String encoded = val == null ? "" : (val instanceof String s ? s : JsonWriter.stringify(val));
        notifyPrefChanged(host, "ui." + uiKey, encoded);
    }

    private void startWebView() {
        WebView view;
        try { view = new WebView(act); }
        catch (RuntimeException unavailable) {
            ui.post(() -> {
                Toast.makeText(act, NativeTheme.t("页面组件不可用"), Toast.LENGTH_SHORT).show();
                host.onCloseRequested();
            });
            return;
        }
        web = view;
        view.setBackgroundColor(mode == Mode.SETTINGS ? Color.TRANSPARENT : theme.bg);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        SurfaceLocalAssets.configureIsolatedSettings(view.getSettings());
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(false);
        cm.setAcceptThirdPartyCookies(view, false);
        view.setWebChromeClient(chrome);
        view.setWebViewClient(new SurfaceClient());
        addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        view.loadUrl(origin + ENTRY_PATH);
    }

    private void postJson(Map<String, Object> payload) {
        WebMessagePort p = port;
        if (p == null || destroyed) return;
        try { p.postMessage(new WebMessage(JsonWriter.stringify(payload))); }
        catch (RuntimeException ignored) { /* port closed during teardown */ }
    }

    private void closePort() {
        WebMessagePort p = port;
        port = null;
        if (p != null) {
            try { p.close(); } catch (RuntimeException ignored) { /* port already closed */ }
        }
    }

    private void onControllerReady() {
        ready = true;
        if (!destroyed && standby) {
            postJson(Map.of("t", "standby"));
            ui.removeCallbacks(pauseOnStandby);
            ui.postDelayed(pauseOnStandby, SurfaceCachePolicy.STANDBY_PAUSE_DELAY_MS);
        }
    }

    private void onShimReady(WebView view, int seq) {
        if (view == web && !destroyed && seq == htmlSeq.get()) { shimReadySeq = seq; maybeAttachPort(view); }
    }

    private void maybeAttachPort(WebView view) {
        if (view == web && SurfaceCachePolicy.shouldAttachPortNow(htmlSeq.get(), startedSeq, shimReadySeq, port != null, destroyed)) attachPort(view);
    }

    private void attachPort(WebView view) {
        if (view != web || destroyed || port != null) return;
        router.clear();
        closePort();
        WebMessagePort[] ch = view.createWebMessageChannel();
        port = ch[0];
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort source, WebMessage message) {
                String txt = message != null ? message.getData() : null;
                if (source == port && txt != null && txt.length() <= MAX_PORT_MESSAGE) ui.post(() -> router.dispatch(txt));
            }
        });
        view.postWebMessage(new WebMessage("hachimia-surface", new WebMessagePort[] { ch[1] }), Uri.parse(origin));
        pendingInsets = false;
        postInsets();
        updateLiveState(liveSnapshot);
        if (standby) { postJson(Map.of("t", "standby")); return; }
        if (pendingTheme) { pendingTheme = false; sendThemeIfChanged(false); }
        if (pendingNavigate) {
            pendingNavigate = false;
            boolean ti = pendingTriggerIssue, fp = pendingFocusProfile;
            pendingTriggerIssue = false; pendingFocusProfile = false;
            navigate(currentPage, currentSub, currentCat, ti, fp, currentSessionId, currentCwd);
        }
    }

    private final class SurfaceClient extends WebViewClient {
        @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            if (view == web && !destroyed) { ready = false; closePort(); startedSeq = htmlSeq.get(); maybeAttachPort(view); }
        }
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri u = request != null ? request.getUrl() : null;
            if (u != null && ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                && !surfaceHost.equals(u.getEncodedAuthority())) ui.post(() -> router.openExternalUrl(u.toString()));
            return true;
        }
        @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
            if (url != null && !url.startsWith(origin)) ui.post(() -> router.openExternalUrl(url));
            return true;
        }
        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            if (view != web || destroyed || req == null) return SurfaceLocalAssets.blocked();
            Uri url = req.getUrl();
            if (!"GET".equals(req.getMethod()) || !"https".equals(url.getScheme())
                || !surfaceHost.equals(url.getEncodedAuthority()) || url.getFragment() != null) return SurfaceLocalAssets.blocked();
            String path = url.getEncodedPath();
            if (path == null) return SurfaceLocalAssets.blocked();
            String fullPath = url.getEncodedQuery() == null ? path : path + "?" + url.getEncodedQuery();
            if (req.isForMainFrame() != ENTRY_PATH.equals(path)) return SurfaceLocalAssets.blocked();
            try {
                if (READY_PING_PATH.equals(path)) {
                    int seq = SurfaceCachePolicy.parseReadyPingSeq(fullPath);
                    if (seq > 0) ui.post(() -> onShimReady(view, seq));
                    return SurfaceLocalAssets.statusResp(204, "No Content");
                }
                if (ENTRY_PATH.equals(path)) {
                    htmlSeq.incrementAndGet();
                    return SurfaceLocalAssets.ok("text/html; charset=utf-8", SurfaceAssetLoader.loadSurfaceHtml(act), SurfaceLocalAssets.HEADERS);
                }
                if ("/surface-boot.js".equals(path)) {
                    bootLangKey = SurfaceLocalAssets.currentLangKey(act);
                    lastThemeSig = SurfaceLocalAssets.themeSignature(SurfaceAssetLoader.buildThemeMessage(act));
                    boolean ti = pendingTriggerIssue, fp = pendingFocusProfile;
                    pendingTriggerIssue = false; pendingFocusProfile = false;
                    return SurfaceLocalAssets.ok("text/javascript; charset=utf-8", SurfaceAssetLoader.buildBootScript(
                        act, theme, bootMode(), currentPage, currentSub,
                        currentCat, ti, fp, currentSessionId, currentCwd,
                        liveSnapshot, insetL, insetT, insetR, insetB, htmlSeq.get()), SurfaceLocalAssets.HEADERS);
                }
                return SurfaceLocalAssets.serveSubresource(act, gateway, req, path, fullPath,
                    SurfaceLocalAssets.HEADERS, SurfaceLocalAssets.IMMUTABLE_HEADERS);
            } catch (IOException missing) { return SurfaceLocalAssets.statusResp(404, "Asset missing"); }
        }
        @Override public void onPageFinished(WebView view, String url) {
            if (view != web || destroyed || !(origin + ENTRY_PATH).equals(url)) return;
            if (port == null) attachPort(view);
        }
        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == web) { destroy(); ui.post(host::onCloseRequested); }
            return true;
        }
    }
}
