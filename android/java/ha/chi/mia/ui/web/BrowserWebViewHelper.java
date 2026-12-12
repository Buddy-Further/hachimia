package ha.chi.mia.ui.web;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 停靠完整 Chromium WebView 的配置、安全拦截、外链确认、受管弹窗（防炸弹/防泄漏）、Eruda 调试与元素拾取辅助。
 * - 不挂任何 JS 桥，封死 127.0.0.2、网关端口、*.hachimia.invalid、file:// 与 content://；
 * - Eruda 与 cc-pick.js 仅从签名 APK 只读 assets/app/web/vendor/ 异步读取，绝不读应用可写目录。
 */
public final class BrowserWebViewHelper {
    private static final int MAX_DIALOG_MSG = 2000;
    private static final int MAX_PROMPT_DEF = 1000;
    private static final int MAX_EXT_URL = 300;
    private static final int MAX_EXT_PATH = 96;
    private static final int MAX_RAPID_JS = 4;
    private static final long RAPID_JS_WINDOW_MS = 2500L;
    private static volatile Handler uiHandler;
    private static Handler ui() {
        Handler h = uiHandler;
        if (h == null) { h = new Handler(Looper.getMainLooper()); uiHandler = h; }
        return h;
    }
    private static final ExecutorService ASSET_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-browser-assets"); t.setDaemon(true); return t;
    });
    private static volatile SoftReference<String> cachedEruda = new SoftReference<>(null);
    private static volatile SoftReference<String> cachedPick = new SoftReference<>(null);

    private BrowserWebViewHelper() {}

    /** 面板级弹窗托管器：防 Activity 销毁后 BadTokenException、防渲染死锁、防 JS alert 炸弹。 */
    static final class DialogHost {
        private final Context ctx;
        private final Set<Dialog> openDialogs = new LinkedHashSet<>();
        private final Set<JsResult> pendingJs = new LinkedHashSet<>();
        private long lastJsClosedAt;
        private int rapidJsCount;
        private boolean closed;

        DialogHost(Context ctx) { this.ctx = ctx; }

        boolean canShow() {
            return !closed && !(ctx instanceof Activity a && (a.isFinishing() || a.isDestroyed()));
        }
        void resetFloodCounter() { rapidJsCount = 0; }
        void reopen() { closed = false; }

        void showManaged(Dialog dlg, Runnable onDismissExtra) {
            if (!canShow() || dlg == null) { if (onDismissExtra != null) onDismissExtra.run(); return; }
            openDialogs.add(dlg);
            dlg.setOnDismissListener(d -> { openDialogs.remove(d); if (onDismissExtra != null) onDismissExtra.run(); });
            try { ThemeDialogHelper.showZeroAnim(dlg); }
            catch (RuntimeException e) { openDialogs.remove(dlg); if (onDismissExtra != null) onDismissExtra.run(); }
        }

        void dismissAll() {
            closed = true;
            for (Dialog d : new ArrayList<>(openDialogs)) {
                try { if (d.isShowing()) d.dismiss(); } catch (RuntimeException ignored) { /* 窗口销毁期忽略 */ }
            }
            openDialogs.clear();
            for (JsResult r : new ArrayList<>(pendingJs)) {
                try { r.cancel(); } catch (RuntimeException ignored) { /* WebView 已销毁忽略 */ }
            }
            pendingJs.clear();
        }

        void showJsDialog(
            NativeTheme theme, String previewName, String url, String msg,
            boolean isAlert, String promptDefault, JsResult res, JsPromptResult promptRes
        ) {
            if (!canShow() || !pendingJs.isEmpty()) { settle(res, isAlert); return; }
            long now = SystemClock.uptimeMillis();
            if (lastJsClosedAt > 0 && now - lastJsClosedAt <= RAPID_JS_WINDOW_MS) {
                if (++rapidJsCount >= MAX_RAPID_JS) { settle(res, isAlert); return; }
            } else rapidJsCount = 0;
            String prefix = previewName != null && !previewName.isEmpty()
                ? NativeTheme.f("下面是预览中的网页（{0}）弹出的，不是 hachimia 在问：", previewName) + "\n\n" : "";
            var b = ThemeDialogHelper.alertBuilder(ctx, theme)
                .setTitle(previewName != null && !previewName.isEmpty() ? previewName : cap(ToolBrowserPolicy.safeDisplayOrigin(url), 120))
                .setMessage(prefix + cap(msg == null ? "" : msg, MAX_DIALOG_MSG));
            EditText input = null;
            if (promptRes != null) {
                input = new EditText(ctx);
                input.setText(cap(promptDefault == null ? "" : promptDefault, MAX_PROMPT_DEF));
                input.setTextColor(theme.fg); input.setSingleLine(false);
                FrameLayout wrap = new FrameLayout(ctx); int p = theme.dp(18);
                wrap.setPadding(p, theme.dp(4), p, 0); wrap.addView(input); b.setView(wrap);
            }
            EditText finalInput = input;
            boolean[] settled = { false };
            pendingJs.add(res);
            Runnable settleCancel = () -> {
                if (settled[0]) return;
                settled[0] = true; pendingJs.remove(res); lastJsClosedAt = SystemClock.uptimeMillis();
                settle(res, isAlert);
            };
            b.setPositiveButton(NativeTheme.t("确定"), (d, w) -> {
                if (settled[0]) return;
                settled[0] = true; pendingJs.remove(res); lastJsClosedAt = SystemClock.uptimeMillis();
                try {
                    if (promptRes != null) promptRes.confirm(finalInput != null ? finalInput.getText().toString() : "");
                    else res.confirm();
                } catch (RuntimeException ignored) { /* WebView 已销毁忽略 */ }
            });
            if (!isAlert) b.setNegativeButton(NativeTheme.t("取消"), (d, w) -> settleCancel.run());
            b.setOnCancelListener(d -> settleCancel.run());
            showManaged(b.create(), settleCancel);
        }

        void confirmOpenExternal(NativeTheme theme, String rawUrl, boolean offlinePreview, Runnable onFailed) {
            Intent intent = sanitizeExternalIntent(rawUrl);
            if (intent == null) { if (onFailed != null) onFailed.run(); return; }
            Uri data = intent.getData();
            String fullUri = String.valueOf(data);
            String scheme = data == null || data.getScheme() == null ? "" : data.getScheme().toLowerCase(Locale.ROOT);
            boolean webScheme = "http".equals(scheme) || "https".equals(scheme);
            String offlineNote = NativeTheme.t("预览中的网页没有开「联网」。跳过去会把上面这个地址交给浏览器，地址里可能夹带它读到的内容。");
            String title = !webScheme ? (NativeTheme.t("打开外部链接") + " (" + scheme + ":)")
                : (offlinePreview ? NativeTheme.t("让这个网页跳到外部浏览器？") : NativeTheme.t("用系统浏览器打开"));
            String msg = !webScheme
                ? (offlinePreview ? (scheme + ":\n" + cap(fullUri, MAX_EXT_URL) + "\n\n" + offlineNote)
                    : (NativeTheme.t("打开外部链接") + " (" + scheme + ":)\n\n" + cap(fullUri, MAX_EXT_URL)))
                : (offlinePreview ? (cap(fullUri, MAX_EXT_URL) + "\n\n" + offlineNote)
                    : (NativeTheme.t("确认后会用系统浏览器打开这个地址。不认识就拒绝。") + "\n\n" + formatExternalWebTarget(fullUri)));
            Dialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme).setTitle(title).setMessage(msg)
                .setNegativeButton(NativeTheme.t("取消"), null)
                .setPositiveButton(NativeTheme.t("打开"), (d, w) -> {
                    if (!canShow()) return;
                    try { ctx.startActivity(intent); } catch (RuntimeException e) { if (onFailed != null) onFailed.run(); }
                }).create();
            showManaged(dlg, null);
        }

        private static void settle(JsResult res, boolean isAlert) {
            try { if (isAlert) res.confirm(); else res.cancel(); } catch (RuntimeException ignored) { /* WebView 已销毁忽略 */ }
        }
    }

    /** 格式化 http/https 外链确认展示：显示 host[:port] 与截断路径，避免只展示裸 host 遗漏端口或敏感路径。 */
    public static String formatExternalWebTarget(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        URI u = ToolBrowserPolicy.webUrl(rawUrl.trim());
        if (u == null) return cap(rawUrl.trim(), MAX_EXT_URL);
        String hostPort = u.getPort() > 0 ? u.getHost() + ":" + u.getPort() : u.getHost();
        String path = u.getRawPath();
        return (path == null || path.isEmpty() || "/".equals(path)) ? hostPort : hostPort + cap(path, MAX_EXT_PATH);
    }

    @SuppressLint("SetJavaScriptEnabled")
    static WebView createWebView(Context ctx, boolean localPreview, NativeTheme theme) {
        ToolWebPane.ensureWebViewHardened();
        WebView web = new WebView(ctx);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        applyWebViewBackground(web, theme);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(!localPreview);
        s.setDatabaseEnabled(!localPreview);
        s.setGeolocationEnabled(false);
        if (localPreview) { s.setCacheMode(WebSettings.LOAD_NO_CACHE); s.setBlockNetworkLoads(true); }
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setMixedContentMode(localPreview
            ? WebSettings.MIXED_CONTENT_NEVER_ALLOW : WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(web, !localPreview);
        } catch (RuntimeException ignored) { /* 无 WebView Provider 环境下忽略 Cookie 初始化 */ }
        return web;
    }

    /** P1-5：保持白色默认内容画布，避免未声明背景色的普通 HTML 在暗色主题下变成黑字黑底。 */
    static void applyWebViewBackground(WebView web, NativeTheme theme) {
        if (web != null) web.setBackgroundColor(Color.WHITE);
    }

    public static boolean isLocalDataScheme(String url) {
        if (url == null) return false;
        String low = url.trim().toLowerCase(Locale.ROOT);
        return low.equals("about:blank") || low.startsWith("data:") || low.startsWith("blob:");
    }

    public static boolean isForbiddenUrl(String url) {
        if (url == null || url.trim().isEmpty()) return true;
        if (isLocalDataScheme(url)) {
            String s = url.trim();
            if (s.regionMatches(true, 0, "blob:", 0, 5)) {
                String inner = s.substring(5);
                if (inner.isEmpty() || "null".equalsIgnoreCase(inner) || inner.regionMatches(true, 0, "null/", 0, 5)) {
                    return false;
                }
                return NativeHostBridge.isForbiddenBrowserUrl(inner);
            }
            return false;
        }
        return NativeHostBridge.isForbiddenBrowserUrl(url)
            || ToolBrowserPolicy.isBlockedInternalUrl(url, NativeHostBridge.gatewayPort());
    }

    public static boolean isPreviewOriginUrl(String url, URI previewOrigin) {
        if (url == null || previewOrigin == null) return false;
        if (isLocalDataScheme(url)) return true;
        URI target = ToolBrowserPolicy.webUrl(url.trim());
        return target != null && ToolBrowserPolicy.sameOrigin(target, previewOrigin);
    }

    static WebResourceResponse blockedResponse() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
            Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }

    static WebChromeClient createChromeClient(
        DialogHost dialogs, Supplier<NativeTheme> themeSup, String previewName,
        IntConsumer onProgress, BiPredicate<Intent, android.webkit.ValueCallback<Uri[]>> onFileChooser,
        Consumer<String> onBlockedHost
    ) {
        return new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int newProgress) { onProgress.accept(newProgress); }
            @Override public boolean onShowFileChooser(
                WebView webView, android.webkit.ValueCallback<Uri[]> cb, FileChooserParams params
            ) {
                return onFileChooser != null && onFileChooser.test(NativeHostBridge.fileChooserIntent(params), cb);
            }
            @Override public void onPermissionRequest(PermissionRequest request) { if (request != null) request.deny(); }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (cb != null) cb.invoke(origin, false, false);
            }
            @Override public boolean onConsoleMessage(ConsoleMessage cm) {
                if (onBlockedHost != null && cm != null) {
                    String host = BrowserPreviewProxy.extractCspBlockedHost(cm.message());
                    if (!host.isEmpty()) onBlockedHost.accept(host);
                }
                return false;
            }
            @Override public boolean onJsAlert(WebView v, String url, String msg, JsResult res) {
                dialogs.showJsDialog(themeSup.get(), previewName, url, msg, true, null, res, null); return true;
            }
            @Override public boolean onJsConfirm(WebView v, String url, String msg, JsResult res) {
                dialogs.showJsDialog(themeSup.get(), previewName, url, msg, false, null, res, null); return true;
            }
            @Override public boolean onJsPrompt(WebView v, String url, String msg, String def, JsPromptResult res) {
                dialogs.showJsDialog(themeSup.get(), previewName, url, msg, false, def, res, res); return true;
            }
        };
    }

    /** 仅提取安全 URI 后重建全新 ACTION_VIEW Intent，彻底丢弃原 intent: 携带的 package/type/extras/categories。 */
    static Intent sanitizeExternalIntent(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String u = rawUrl.trim();
        if (isForbiddenUrl(u)) return null;
        try {
            Uri data = u.regionMatches(true, 0, "intent:", 0, 7)
                ? Intent.parseUri(u, Intent.URI_INTENT_SCHEME).getData() : Uri.parse(u);
            if (data == null) return null;
            String sc = data.getScheme() == null ? "" : data.getScheme().toLowerCase(Locale.ROOT);
            if (sc.isEmpty() || sc.equals("file") || sc.equals("content") || sc.equals("intent")
                    || sc.equals("javascript") || sc.equals("data") || sc.equals("blob")
                    || sc.equals("vbscript") || sc.equals("about") || sc.equals("view-source")
                    || sc.equals("android-app")) return null;
            if (isForbiddenUrl(data.toString())) return null;
            Intent clean = new Intent(Intent.ACTION_VIEW, data);
            clean.addCategory(Intent.CATEGORY_BROWSABLE);
            clean.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return clean;
        } catch (Exception e) { return null; }
    }

    static void injectEruda(WebView web, Context ctx, boolean dark, BooleanSupplier stillActive) {
        if (web == null || ctx == null) return;
        String hit = cachedEruda.get();
        if (hit != null) { evalEruda(web, hit, dark); return; }
        Context appCtx = ctx.getApplicationContext();
        ASSET_IO.execute(() -> {
            String src = loadVendorJs(appCtx, "eruda/eruda.js", true);
            if (src != null && !src.isEmpty()) ui().post(() -> { if (stillActive.getAsBoolean()) evalEruda(web, src, dark); });
        });
    }

    private static void evalEruda(WebView web, String src, boolean dark) {
        String th = dark ? "Dark" : "Light";
        web.evaluateJavascript(
            "if(!window.__ccEruda){window.__ccEruda=1;" + src
                + "\n;try{eruda.init({defaults:{displaySize:48,transparency:0.97,theme:'" + th + "'}})}catch(e){void 0}}"
                + "else{try{eruda._devTools&&eruda._devTools.config.set('theme','" + th + "')}catch(e){void 0}}", null);
    }

    static void updateErudaTheme(WebView web, boolean dark) {
        if (web == null) return;
        String th = dark ? "Dark" : "Light";
        web.evaluateJavascript(
            "try{if(window.eruda&&eruda._devTools){eruda._devTools.config.set('theme','" + th + "')}}catch(e){void 0}", null);
    }

    static void destroyEruda(WebView web) {
        if (web != null) web.evaluateJavascript("try{if(window.eruda)eruda.destroy();window.__ccEruda=0}catch(e){void 0}", null);
    }

    public static String pickPollScript() {
        return "window.__ccPicked?(function(){var r=JSON.stringify(window.__ccPicked);window.__ccPicked=null;return r;})()"
            + ":(window.__ccPickOff?(window.__ccPickOff=0,'{\"cc\":\"pickoff\"}'):'')";
    }

    static void startElementPick(WebView web, Context ctx, BooleanSupplier stillActive, Runnable onFailed) {
        if (web == null || ctx == null) { if (onFailed != null) onFailed.run(); return; }
        String hit = cachedPick.get();
        if (hit != null) { evalStartPick(web, hit); return; }
        Context appCtx = ctx.getApplicationContext();
        ASSET_IO.execute(() -> {
            String src = loadVendorJs(appCtx, "cc-pick.js", false);
            ui().post(() -> {
                if (!stillActive.getAsBoolean()) return;
                if (src == null || src.isEmpty()) { if (onFailed != null) onFailed.run(); return; }
                evalStartPick(web, src);
            });
        });
    }

    private static void evalStartPick(WebView web, String src) {
        web.evaluateJavascript(
            "if(!window.__ccPick){" + src + "\n}"
                + "if(!window.__ccPickHook){window.__ccPickHook=1;window.addEventListener('message',function(e){"
                + "if(e.source===window&&e.data){if(e.data.cc==='pick')window.__ccPickOff=0;"
                + "else if(e.data.cc==='pickoff')window.__ccPickOff=1;}});}"
                + "window.__ccPicked=null;window.__ccPickOff=0;window.postMessage({cc:'pick'},'*')", null);
    }

    static void stopElementPick(WebView web) {
        if (web != null) web.evaluateJavascript("window.__ccPicked=null;window.__ccPickOff=0;window.postMessage({cc:'pickoff'},'*')", null);
    }

    public static Map<String, Object> parsePickedEvalResult(String evalResult) {
        if (evalResult == null || evalResult.isEmpty() || "null".equals(evalResult)) return null;
        try {
            Object outer = MiniJson.parse(evalResult);
            if (!(outer instanceof String json) || json.isEmpty()) return null;
            return MiniJson.asObj(MiniJson.parse(json));
        } catch (IllegalArgumentException e) { return null; }
    }

    static String cap(String text, int max) {
        return text == null ? "" : (text.length() <= max ? text : text.substring(0, max) + "…");
    }

    static boolean isPersistableUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        String low = url.trim().toLowerCase(Locale.ROOT);
        return (low.startsWith("http://") || low.startsWith("https://")) && !isForbiddenUrl(url);
    }

    static void flushCookies() {
        if (!ToolWebPane.isWebViewInitialized()) return;
        try { CookieManager.getInstance().flush(); }
        catch (RuntimeException ignored) { /* 无 WebView Provider 环境下忽略 */ }
    }

    static void safeDeliverFiles(android.webkit.ValueCallback<Uri[]> cb, Uri[] uris) {
        if (cb == null) return;
        try { cb.onReceiveValue(uris); } catch (RuntimeException ignored) { /* WebView 已销毁或回调过期 */ }
    }

    static void destroyWebView(WebView v, android.view.ViewGroup parent) {
        if (v == null) return;
        flushCookies(); v.stopLoading(); v.setWebChromeClient(null);
        v.setWebViewClient(new android.webkit.WebViewClient());
        if (parent != null) parent.removeView(v);
        v.destroy();
    }

    private static String loadVendorJs(Context ctx, String rel, boolean isEruda) {
        String hit = isEruda ? cachedEruda.get() : cachedPick.get();
        if (hit != null) return hit;
        try (InputStream in = ctx.getAssets().open("app/web/vendor/" + rel)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(isEruda ? 512 * 1024 : 8192);
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (isEruda) cachedEruda = new SoftReference<>(text); else cachedPick = new SoftReference<>(text);
            return text;
        } catch (Exception e) { return null; }
    }
}
