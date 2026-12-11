package ha.chi.mia.ui.web;

import android.content.Context;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.LiveStatusQueries;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SurfaceCachePolicy;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.UserFontStore;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Local asset cache, background prewarmer, direct disk user-font streaming, and surface
 * language/theme fingerprinting for isolated NativeWebSurfacePane instances.
 */
public final class SurfaceLocalAssets {
    public record LocalFontStream(String mime, long length, InputStream stream) {}

    private static final String CSP = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval';"
        + " style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data: blob:;"
        + " media-src 'self' blob:; worker-src 'self'; connect-src 'self' data: blob:;"
        + " frame-src 'none'; frame-ancestors 'none'; form-action 'self'; object-src 'none'; base-uri 'none';";

    static final Map<String, String> HEADERS = Map.of(
        "Content-Security-Policy", CSP, "X-Content-Type-Options", "nosniff",
        "Cache-Control", "no-store", "Referrer-Policy", "no-referrer");

    static final Map<String, String> IMMUTABLE_HEADERS = Map.of(
        "Content-Security-Policy", CSP, "X-Content-Type-Options", "nosniff",
        "Cache-Control", "private, max-age=31536000, immutable", "Referrer-Policy", "no-referrer");

    private static final Set<String> HOT_WEB_ASSETS = Set.of(
        "style.css", "theme.js", "langs.js", "i18n.js", "i18n-apply.js", "compat-old.js"
    );

    private static final Map<String, SoftReference<byte[]>> SURFACE_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, SoftReference<byte[]>> WEB_CACHE = new ConcurrentHashMap<>();
    private static final AtomicBoolean PREWARMED = new AtomicBoolean(false);

    private SurfaceLocalAssets() {}

    static byte[] loadCachedSurfaceAsset(Context ctx, String name) throws IOException {
        SoftReference<byte[]> ref = SURFACE_CACHE.get(name);
        byte[] hit = ref != null ? ref.get() : null;
        if (hit != null) return hit;
        byte[] loaded = SurfaceAssetLoader.loadSurfaceAsset(ctx, name);
        SURFACE_CACHE.put(name, new SoftReference<>(loaded));
        return loaded;
    }

    public static boolean isHotCacheableWebAsset(String rel) {
        if (rel == null || rel.isEmpty()) return false;
        if (HOT_WEB_ASSETS.contains(rel)) return true;
        return rel.startsWith("lang-") && rel.endsWith(".js") && rel.indexOf('/') < 0;
    }

    static byte[] tryLoadCachedWebAsset(Context ctx, String rel) throws IOException {
        if (!isHotCacheableWebAsset(rel)) return null;
        SoftReference<byte[]> ref = WEB_CACHE.get(rel);
        byte[] hit = ref != null ? ref.get() : null;
        if (hit != null) return hit;
        byte[] loaded = SurfaceAssetLoader.readWebAssetBytes(ctx, rel);
        WEB_CACHE.put(rel, new SoftReference<>(loaded));
        return loaded;
    }

    static void prewarmAsync(Context ctx) {
        if (ctx == null || !PREWARMED.compareAndSet(false, true)) return;
        Context app = ctx.getApplicationContext();
        if (app == null) return;
        Thread t = new Thread(() -> {
            try {
                SurfaceAssetLoader.loadSurfaceHtml(app);
                loadCachedSurfaceAsset(app, "surface-shim.js");
                loadCachedSurfaceAsset(app, "surface-host.css");
                tryLoadCachedWebAsset(app, "style.css");
                tryLoadCachedWebAsset(app, "theme.js");
                tryLoadCachedWebAsset(app, "langs.js");
                tryLoadCachedWebAsset(app, "i18n.js");
                tryLoadCachedWebAsset(app, "i18n-apply.js");
                String activeLang = NativeHostBridge.lang();
                if (activeLang != null && !activeLang.isEmpty() && !"zh".equals(activeLang)) {
                    String dictRel = "lang-" + activeLang + ".js";
                    if (isHotCacheableWebAsset(dictRel)) {
                        try { tryLoadCachedWebAsset(app, dictRel); }
                        catch (IOException ignored) { /* 无对应语言词典时回落默认中文 */ }
                    }
                }
                SurfaceAssetLoader.loadAssembledAppJs(app);
            } catch (Throwable ignored) {
                /* 预热失败不影响首次按需加载 */
                PREWARMED.set(false);
            }
        }, "native-surface-prewarm");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    static void clearCache() {
        SURFACE_CACHE.clear();
        WEB_CACHE.clear();
        PREWARMED.set(false);
    }

    /** Opens a validated local user-font file directly from disk with FD-atomic length & magic MIME detection. */
    public static LocalFontStream openLocalFontFile(File fontFile) {
        if (fontFile == null || !fontFile.isFile()) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(fontFile);
            long length = fis.getChannel().size();
            if (length < 12 || length > SurfaceGatewayClient.MAX_STREAM_FILE) {
                fis.close();
                return null;
            }
            byte[] head = new byte[4];
            int got = 0;
            while (got < 4) {
                int n = fis.read(head, got, 4 - got);
                if (n < 0) break;
                got += n;
            }
            String mime = SurfaceCachePolicy.detectFontMimeFromHeader(head, got);
            if (mime.isEmpty()) {
                fis.close();
                return null;
            }
            PushbackInputStream pb = new PushbackInputStream(fis, 4);
            pb.unread(head, 0, got);
            return new LocalFontStream(mime, length, pb);
        } catch (IOException ignored) {
            if (fis != null) {
                try { fis.close(); } catch (IOException closeErr) { /* 忽略字体流关闭异常 */ }
            }
            return null;
        }
    }

    static WebResourceResponse tryOpenCachedUserFont(
        Context ctx, String fullPath, String range, Map<String, String> immutableHeaders
    ) {
        if (ctx == null || (range != null && !range.isEmpty())) return null;
        String fontId = SurfaceCachePolicy.extractUserFontId(fullPath);
        if (fontId.isEmpty()) return null;
        File file = UserFontStore.cachedFile(ctx, fontId);
        LocalFontStream lf = openLocalFontFile(file);
        if (lf == null) return null;
        Map<String, String> outHeaders = new LinkedHashMap<>(immutableHeaders);
        outHeaders.put("Content-Length", Long.toString(lf.length()));
        return new WebResourceResponse(lf.mime(), null, 200, "OK", outHeaders, lf.stream());
    }

    /** Extracts a validated 12-hex user-font ID from POST /api/fonts/del JSON payload. */
    public static String parseDeletedFontId(byte[] reqBody) {
        if (reqBody == null || reqBody.length == 0) return "";
        try {
            String json = new String(reqBody, StandardCharsets.UTF_8);
            String id = MiniJson.str(MiniJson.asObj(MiniJson.parse(json)), "id", "");
            return UserFontStore.isValidId(id) ? id : "";
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** Extracts a validated 12-hex user-font ID from POST /api/fonts JSON response payload. */
    public static String parseUploadedFontId(byte[] respBody) {
        if (respBody == null || respBody.length == 0) return "";
        try {
            String json = new String(respBody, StandardCharsets.UTF_8);
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
            String id = MiniJson.str(MiniJson.asObj(root.get("font")), "id", "");
            return UserFontStore.isValidId(id) ? id : "";
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** Atomically writes uploaded font bytes (unpacking WOFF 1.0 to SFNT for native/web reuse) to target file. */
    public static boolean writeCachedUserFontBytes(File target, byte[] rawBytes) {
        if (target == null || rawBytes == null || rawBytes.length < 12) return false;
        byte[] toStore = UserFontStore.unpackWoffIfNeeded(rawBytes);
        if (toStore == null || toStore.length < 12 || toStore.length > SurfaceGatewayClient.MAX_STREAM_FILE) return false;
        if (SurfaceCachePolicy.detectFontMimeFromHeader(toStore, 4).isEmpty()) return false;
        File dir = target.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs() && !dir.isDirectory()) return false;
        File tmp = new File(dir, target.getName() + "." + System.nanoTime() + ".up.tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(toStore); }
            UserFontStore.replaceFileAtomically(tmp, target);
            return true;
        } catch (IOException ignored) {
            return false;
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    static void evictDeletedUserFont(Context ctx, byte[] reqBody) {
        String id = parseDeletedFontId(reqBody);
        if (!id.isEmpty()) UserFontStore.deleteCached(ctx, id);
    }

    static void syncUserFontMutation(Context ctx, String path, byte[] reqBody, byte[] respBody) {
        if (ctx == null || path == null) return;
        String clean = SurfaceRoutePolicy.stripQuery(path);
        if ("/api/fonts/del".equals(clean)) {
            evictDeletedUserFont(ctx, reqBody);
        } else if ("/api/fonts".equals(clean)) {
            String id = parseUploadedFontId(respBody);
            if (!id.isEmpty() && !UserFontStore.isCached(ctx, id)) {
                File target = UserFontStore.cacheFile(ctx, id);
                if (writeCachedUserFontBytes(target, reqBody)) UserFontStore.invalidate(id);
            }
        }
    }

    static String currentLangKey(Context ctx) {
        if (ctx == null) return "";
        String surfLang = SurfaceAssetLoader.surfacePrefs(ctx).getString("ccapp.lang", "");
        String uiLang = NativeHostBridge.readUiPrefs(ctx).get("lang");
        String pref = SurfaceAssetLoader.resolveBootLanguagePref(surfLang, uiLang);
        String active = NativeHostBridge.lang();
        return pref + "|" + (active == null ? "" : active);
    }

    private static final Set<String> THEME_SIGNATURE_PREFS = Set.of(
        "cc.ui", "ccapp.ufonts", "ccapp.theme", "ccapp.fs", "ccapp.uifont", "ccapp.readfont"
    );

    public static boolean isThemeSignaturePref(String key) {
        return key != null && THEME_SIGNATURE_PREFS.contains(key);
    }

    /** Canonical fingerprint for buildThemeMessage so warm resume skips no-op theme broadcasts. */
    public static String themeSignature(Map<String, Object> msg) {
        if (msg == null || msg.isEmpty()) return "";
        return String.valueOf(msg.get("sysDark")) + "|"
            + String.valueOf(msg.get("themePref")) + "|"
            + String.valueOf(msg.get("fs")) + "|"
            + String.valueOf(msg.get("uifont")) + "|"
            + String.valueOf(msg.get("readfont")) + "|"
            + String.valueOf(msg.get("uiJson")) + "|"
            + String.valueOf(msg.get("ufonts"));
    }

    static void configureIsolatedSettings(WebSettings s) {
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
    }

    static Map<String, Object> buildInsetsMessage(NativeTheme theme, int l, int t, int r, int b) {
        float d = theme != null && theme.density > 0f ? theme.density : 1f;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "insets");
        m.put("left", Math.round(l / d));
        m.put("top", Math.round(t / d));
        m.put("right", Math.round(r / d));
        m.put("bottom", Math.round(b / d));
        return m;
    }

    static Map<String, Object> buildNavigateMessage(
        Context ctx, boolean isViewer, String page, String sub, String cat,
        boolean triggerIssue, boolean focusProfile, String sessionId, String cwd,
        LiveStatusModels.LiveSnapshot snap, boolean resumed
    ) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "navigate");
        m.put("page", page);
        m.put("sub", sub);
        m.put("cat", cat);
        if (triggerIssue) m.put("triggerIssue", true);
        if (focusProfile) m.put("focusProfile", true);
        if (sessionId != null) m.put("sessionId", sessionId);
        if (cwd != null) m.put("cwd", cwd);
        if (snap != null) m.put("liveState", LiveStatusQueries.toSurfaceLiveState(snap));
        if (resumed) m.put("resumed", true);
        SurfaceAssetLoader.attachViewerDraft(ctx, m, isViewer, page);
        return m;
    }

    static WebResourceResponse serveSubresource(
        Context ctx, SurfaceGatewayClient gateway, WebResourceRequest req,
        String path, String fullPath, Map<String, String> headers, Map<String, String> immutableHeaders
    ) throws IOException {
        if ("/surface-shim.js".equals(path)) {
            return ok("text/javascript; charset=utf-8", loadCachedSurfaceAsset(ctx, "surface-shim.js"), immutableHeaders);
        }
        if ("/surface-host.css".equals(path)) {
            return ok("text/css; charset=utf-8", loadCachedSurfaceAsset(ctx, "surface-host.css"), immutableHeaders);
        }
        if ("/app.js".equals(path)) {
            return ok("text/javascript; charset=utf-8", SurfaceAssetLoader.loadAssembledAppJs(ctx), immutableHeaders);
        }
        if (fullPath.startsWith("/api/") && SurfaceRoutePolicy.isAllowedStreamGet(fullPath)) {
            String range = null;
            for (Map.Entry<String, String> h : req.getRequestHeaders().entrySet()) {
                if ("Range".equalsIgnoreCase(h.getKey())) { range = h.getValue(); break; }
            }
            WebResourceResponse localFont = tryOpenCachedUserFont(ctx, fullPath, range, immutableHeaders);
            if (localFont != null) return localFont;
            SurfaceGatewayClient.StreamReply s = gateway.openStream(fullPath, range);
            if (s.body() == null) return statusResp(s.status(), "Stream unavailable");
            Map<String, String> base = SurfaceCachePolicy.isImmutableSurfaceAsset(fullPath) ? immutableHeaders : headers;
            String mime = stripParams(s.contentType());
            return new WebResourceResponse(mime, mime.startsWith("font/") ? null : "UTF-8",
                s.status(), s.status() == 206 ? "Partial Content" : "OK",
                SurfaceGatewayClient.buildStreamResponseHeaders(base, s), s.body());
        }
        String rel = SurfaceRoutePolicy.resolveWebAsset(fullPath);
        if (rel != null) {
            Map<String, String> hdr = SurfaceCachePolicy.isImmutableSurfaceAsset(fullPath) ? immutableHeaders : headers;
            String mime = stripParams(SurfaceRoutePolicy.mimeForPath(rel));
            byte[] cached = tryLoadCachedWebAsset(ctx, rel);
            if (cached != null) return ok(mime, cached, hdr);
            return new WebResourceResponse(mime, mime.startsWith("font/") ? null : "UTF-8",
                200, "OK", hdr, SurfaceAssetLoader.openWebAsset(ctx, rel));
        }
        return blocked();
    }

    static WebResourceResponse ok(String mime, byte[] bytes, Map<String, String> respHeaders) {
        return new WebResourceResponse(stripParams(mime), "UTF-8", 200, "OK",
            respHeaders, new ByteArrayInputStream(bytes));
    }

    static String stripParams(String ct) {
        if (ct == null) return "application/octet-stream";
        int semi = ct.indexOf(';');
        return semi > 0 ? ct.substring(0, semi).trim() : ct.trim();
    }

    static WebResourceResponse blocked() { return statusResp(403, "Forbidden"); }

    static WebResourceResponse statusResp(int status, String reason) {
        return new WebResourceResponse("text/plain", "UTF-8", status, reason,
            Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }
}
