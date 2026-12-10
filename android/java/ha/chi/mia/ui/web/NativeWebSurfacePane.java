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
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.LiveStatusQueries;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

/**
 * Isolated, cookie-free WebView surface hosting original web pages (9 center pages or 9-category settings).
 * Random unresolvable origin, 0 gateway cookies, strict CSP, no MainActivity CCApp bridge, destroyed on close.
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
    private static final String CSP = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval';"
        + " style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data: blob:;"
        + " media-src 'self' blob:; worker-src 'self'; connect-src 'self' data: blob:;"
        + " frame-src 'none'; frame-ancestors 'none'; form-action 'self'; object-src 'none'; base-uri 'none';";
    private static final int MAX_PORT_MESSAGE = 16 * 1024 * 1024;

    private final Activity act;
    private final Mode mode;
    private final Host host;
    private final String surfaceHost = UUID.randomUUID() + ".surface.hachimia.invalid";
    private final String origin = "https://" + surfaceHost;
    private final Map<String, String> headers = Map.of(
        "Content-Security-Policy", CSP,
        "X-Content-Type-Options", "nosniff",
        "Cache-Control", "no-store",
        "Referrer-Policy", "no-referrer"
    );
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
    private String currentPage, currentSub, currentCat;
    private final boolean triggerIssue, focusProfile;
    private final String initialSessionId, initialCwd;
    private LiveStatusModels.LiveSnapshot liveSnapshot = LiveStatusModels.LiveSnapshot.EMPTY;
    private int insetL, insetT, insetR, insetB, backSeq;
    private boolean ready, pendingNavigate, pendingTheme;
    private volatile WebView web;
    private WebMessagePort port;
    private volatile boolean destroyed;
    private static volatile BiConsumer<String, String> prefChangeListener;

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
        this.triggerIssue = triggerIssue;
        this.focusProfile = focusProfile;
        this.initialSessionId = sessionId == null ? "" : sessionId;
        this.initialCwd = cwd == null ? "" : cwd;
        this.liveSnapshot = initialSnapshot == null ? LiveStatusModels.LiveSnapshot.EMPTY : initialSnapshot;
        this.host = host;
        this.gateway = new SurfaceGatewayClient(act);
        this.chrome = new SurfaceChromeHelper(act, theme, host::onLaunchFileChooser);
        this.router = new SurfaceBridgeRouter(act, theme, ui, io, gateway, host, () -> destroyed,
            this::postJson, () -> ready = true, pg -> currentPage = pg);
        ToolPanel.initializeDevProcess();
        setBackgroundColor(mode == Mode.SETTINGS ? Color.TRANSPARENT : theme.bg);
        setClickable(true);
        startWebView();
    }

    public Mode mode() { return mode; }
    public String currentPage() { return currentPage; }

    public void updateLiveState(LiveStatusModels.LiveSnapshot snap) {
        if (destroyed) return;
        this.liveSnapshot = snap == null ? LiveStatusModels.LiveSnapshot.EMPTY : snap;
        if (port == null) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "live_state");
        m.put("state", LiveStatusQueries.toSurfaceLiveState(this.liveSnapshot));
        postJson(m);
    }

    public void notifyQuotaUpdated() {
        if (!destroyed && port != null) postJson(Map.of("t", "quota_updated"));
    }

    public void notifyRefresh() {
        if (!destroyed && port != null) postJson(Map.of("t", "refresh"));
    }

    public static boolean dispatchThemeOrDefer(boolean hasPort, Runnable markPending, Runnable sendTheme) {
        if (hasPort) { sendTheme.run(); return true; }
        markPending.run();
        return false;
    }

    public void navigate(String page, String sub, String cat) {
        if (destroyed) return;
        if (page != null) this.currentPage = page;
        if (sub != null) this.currentSub = sub;
        if (cat != null) this.currentCat = cat;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "navigate");
        m.put("page", this.currentPage);
        m.put("sub", this.currentSub);
        m.put("cat", this.currentCat);
        SurfaceAssetLoader.attachViewerDraft(act, m, mode == Mode.VIEWER, this.currentPage);
        if (port == null) pendingNavigate = true;
        else postJson(m);
    }

    public void setSystemInsets(int l, int t, int r, int b) {
        if (l == insetL && t == insetT && r == insetR && b == insetB) return;
        insetL = l; insetT = t; insetR = r; insetB = b;
        float d = theme != null && theme.density > 0f ? theme.density : 1f;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "insets");
        m.put("left", Math.round(l / d));
        m.put("top", Math.round(t / d));
        m.put("right", Math.round(r / d));
        m.put("bottom", Math.round(b / d));
        postJson(m);
    }

    public void applyTheme(NativeTheme next) {
        if (destroyed || next == null) return;
        this.theme = next;
        chrome.updateTheme(next);
        router.updateTheme(next);
        int bg = mode == Mode.SETTINGS ? Color.TRANSPARENT : next.bg;
        setBackgroundColor(bg);
        WebView v = web;
        if (v != null) v.setBackgroundColor(bg);
        dispatchThemeOrDefer(port != null, () -> pendingTheme = true, () -> postJson(SurfaceAssetLoader.buildThemeMessage(act)));
    }

    public void requestBack() {
        if (destroyed) return;
        if (!ready || port == null) {
            host.onCloseRequested();
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "back");
        m.put("id", ++backSeq);
        postJson(m);
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        ready = false;
        ui.removeCallbacksAndMessages(null);
        router.clear();
        chrome.destroy();
        gateway.close();
        io.shutdownNow();
        closePort();
        WebView v = web;
        web = null;
        if (v != null) {
            if (v.getParent() instanceof ViewGroup p) p.removeView(v);
            v.destroy();
        }
    }

    public static String readStoredProfileJson(android.content.Context ctx) {
        return SurfaceAssetLoader.surfacePrefs(ctx).getString("cc.profile", "{}");
    }

    public static String readStoredUiJson(android.content.Context ctx) {
        return SurfaceAssetLoader.surfacePrefs(ctx).getString("cc.ui", "{}");
    }

    public static void writeStoredUiJson(android.content.Context ctx, String json) {
        SurfaceAssetLoader.surfacePrefs(ctx).edit().putString("cc.ui", json == null ? "{}" : json).apply();
    }

    public static String readSurfacePref(android.content.Context ctx, String key) {
        if (ctx == null || key == null || key.isEmpty()) return "";
        return SurfaceAssetLoader.surfacePrefs(ctx).getString(key, "");
    }

    public static void writeSurfacePref(android.content.Context ctx, String key, String value) {
        if (ctx == null || key == null || key.isEmpty()) return;
        android.content.SharedPreferences.Editor ed = SurfaceAssetLoader.surfacePrefs(ctx).edit();
        if (value == null) ed.remove(key);
        else ed.putString(key, value);
        ed.apply();
    }

    public static void setPrefChangeListener(BiConsumer<String, String> listener) {
        prefChangeListener = listener;
    }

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
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setBlockNetworkLoads(true);
        CookieManager cm = CookieManager.getInstance();
        if (NativeHostBridge.bridgeOnly()) cm.setAcceptCookie(false);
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

    private final class SurfaceClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri u = request != null ? request.getUrl() : null;
            if (u != null && ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                && !surfaceHost.equals(u.getEncodedAuthority())) {
                ui.post(() -> router.openExternalUrl(u.toString()));
            }
            return true;
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
            if (url != null && !url.startsWith(origin)) ui.post(() -> router.openExternalUrl(url));
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            if (view != web || destroyed || req == null) return blocked();
            Uri url = req.getUrl();
            if (!"GET".equals(req.getMethod()) || !"https".equals(url.getScheme())
                || !surfaceHost.equals(url.getEncodedAuthority()) || url.getFragment() != null) return blocked();
            String path = url.getEncodedPath();
            if (path == null) return blocked();
            String fullPath = url.getEncodedQuery() == null ? path : path + "?" + url.getEncodedQuery();
            if (req.isForMainFrame() != ENTRY_PATH.equals(path)) return blocked();
            try {
                if (ENTRY_PATH.equals(path)) return ok("text/html; charset=utf-8", SurfaceAssetLoader.loadSurfaceHtml(act));
                if ("/surface-boot.js".equals(path)) {
                    String bootMode = mode == Mode.SETTINGS ? "settings" : mode == Mode.VIEWER ? "viewer" : "page";
                    return ok("text/javascript; charset=utf-8", SurfaceAssetLoader.buildBootScript(
                        act, theme, bootMode, currentPage, currentSub,
                        currentCat, triggerIssue, focusProfile, initialSessionId, initialCwd,
                        liveSnapshot, insetL, insetT, insetR, insetB));
                }
                if ("/surface-shim.js".equals(path)) return ok("text/javascript; charset=utf-8", SurfaceAssetLoader.loadSurfaceAsset(act, "surface-shim.js"));
                if ("/surface-host.css".equals(path)) return ok("text/css; charset=utf-8", SurfaceAssetLoader.loadSurfaceAsset(act, "surface-host.css"));
                if ("/app.js".equals(path)) return ok("text/javascript; charset=utf-8", SurfaceAssetLoader.loadAssembledAppJs(act));
                if (fullPath.startsWith("/api/") && SurfaceRoutePolicy.isAllowedStreamGet(fullPath)) {
                    String range = null;
                    for (Map.Entry<String, String> h : req.getRequestHeaders().entrySet()) {
                        if ("Range".equalsIgnoreCase(h.getKey())) { range = h.getValue(); break; }
                    }
                    SurfaceGatewayClient.StreamReply s = gateway.openStream(fullPath, range);
                    if (s.body() == null) return statusResp(s.status(), "Stream unavailable");
                    Map<String, String> sh = SurfaceGatewayClient.buildStreamResponseHeaders(headers, s);
                    return new WebResourceResponse(stripParams(s.contentType()), "UTF-8",
                        s.status(), s.status() == 206 ? "Partial Content" : "OK", sh, s.body());
                }
                String rel = SurfaceRoutePolicy.resolveWebAsset(fullPath);
                if (rel != null) {
                    return new WebResourceResponse(stripParams(SurfaceRoutePolicy.mimeForPath(rel)), "UTF-8",
                        200, "OK", headers, SurfaceAssetLoader.openWebAsset(act, rel));
                }
            } catch (IOException missing) {
                return statusResp(404, "Asset missing");
            }
            return blocked();
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (view != web || destroyed || !(origin + ENTRY_PATH).equals(url)) return;
            router.clear();
            closePort();
            WebMessagePort[] ch = view.createWebMessageChannel();
            port = ch[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort source, WebMessage message) {
                    String txt = message != null ? message.getData() : null;
                    if (source == port && txt != null && txt.length() <= MAX_PORT_MESSAGE) {
                        ui.post(() -> router.dispatch(txt));
                    }
                }
            });
            view.postWebMessage(new WebMessage("hachimia-surface", new WebMessagePort[] { ch[1] }), Uri.parse(origin));
            float d = theme != null && theme.density > 0f ? theme.density : 1f;
            Map<String, Object> ins = new LinkedHashMap<>();
            ins.put("t", "insets");
            ins.put("left", Math.round(insetL / d));
            ins.put("top", Math.round(insetT / d));
            ins.put("right", Math.round(insetR / d));
            ins.put("bottom", Math.round(insetB / d));
            postJson(ins);
            updateLiveState(liveSnapshot);
            if (pendingTheme) { pendingTheme = false; postJson(SurfaceAssetLoader.buildThemeMessage(act)); }
            if (pendingNavigate) {
                pendingNavigate = false;
                navigate(currentPage, currentSub, currentCat);
            }
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == web) {
                destroy();
                ui.post(host::onCloseRequested);
            }
            return true;
        }
    }

    private WebResourceResponse ok(String mime, byte[] bytes) {
        return new WebResourceResponse(stripParams(mime), "UTF-8", 200, "OK", headers, new ByteArrayInputStream(bytes));
    }

    private static String stripParams(String ct) {
        if (ct == null) return "application/octet-stream";
        int semi = ct.indexOf(';');
        return semi > 0 ? ct.substring(0, semi).trim() : ct.trim();
    }

    private static WebResourceResponse blocked() { return statusResp(403, "Forbidden"); }

    private static WebResourceResponse statusResp(int status, String reason) {
        return new WebResourceResponse("text/plain", "UTF-8", status, reason,
            Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }
}
