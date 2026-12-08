package ha.chi.mia.ui.web;

import android.content.Context;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.net.DevBridgeClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** An isolated surface for a trusted tool. No navigation, gateway origin, cookies or CCApp. */
final class ToolWebPane extends FrameLayout {
    // A fresh, unresolvable origin cannot inherit a worker or storage from any previous pane.
    private final String host = UUID.randomUUID() + ".tools.hachimia.invalid";
    private final String origin = "https://" + host;
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline';"
        + " worker-src 'none'; frame-src 'none'; frame-ancestors 'none'; form-action 'none'; base-uri 'none';";
    // Allow the full 64 KiB stdin budget even when each control byte is a 6-character JSON escape.
    private static final int MAX_MESSAGE = 6 * 64 * 1024 + 1024;

    record BundledAsset(String name, String mime) {}
    interface ReadApi { WebResourceResponse read(String pathAndQuery); }

    private final String entry;
    private final Map<String, BundledAsset> bundled;
    private final Set<String> verified;
    private final ReadApi api;
    private final Map<String, String> assetHeaders;
    private final Runnable failed;
    private final Consumer<String> inbound;
    private volatile WebView web;
    private volatile boolean active;
    private WebMessagePort port;

    ToolWebPane(Context context, String entry, Map<String, BundledAsset> bundled, Set<String> verified,
                ReadApi api, Consumer<String> inbound, Runnable failed) {
        super(context);
        this.entry = entry;
        this.bundled = Map.copyOf(bundled);
        this.verified = Set.copyOf(verified);
        this.api = api;
        assetHeaders = Map.of("Content-Security-Policy", CSP + (api == null ? " connect-src 'none'" : " connect-src 'self'"),
            "X-Content-Type-Options", "nosniff", "Cache-Control", "no-store", "Referrer-Policy", "no-referrer");
        this.inbound = inbound;
        this.failed = failed;
    }

    void start(int background) {
        if (web != null) return;
        WebView view = new WebView(getContext());
        web = view;
        view.setBackgroundColor(background);
        view.setFocusable(true);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        CookieManager cookies = CookieManager.getInstance();
        // This is the separate native dev process. Never change the main Web UI's Cookie policy.
        if (NativeHostBridge.bridgeOnly()) cookies.setAcceptCookie(false);
        cookies.setAcceptThirdPartyCookies(view, false);
        view.setWebViewClient(new Client());
        addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        view.loadUrl(origin + entry);
    }

    void setActive(boolean value) {
        active = value;
        WebView view = web;
        if (view == null) return;
        if (value) view.onResume();
        else {
            view.clearFocus();
            view.onPause(); // Per-view only; pauseTimers would also affect other tools.
        }
    }

    void setToolBackground(int color) { if (web != null) web.setBackgroundColor(color); }

    void postMessage(String message) {
        if (port != null) port.postMessage(new WebMessage(message));
    }

    void destroy() {
        WebView view = web;
        if (view == null) return;
        web = null;
        active = false;
        closePort();
        if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
        view.destroy();
    }

    private void closePort() {
        if (port != null) {
            port.close();
            port = null;
        }
    }

    private String readPath(WebResourceRequest request) {
        Uri url = request.getUrl();
        if (!"GET".equals(request.getMethod()) || !"https".equals(url.getScheme())
                || !host.equals(url.getEncodedAuthority()) || url.getFragment() != null) return null;
        String path = url.getEncodedPath();
        return path == null || url.getEncodedQuery() == null ? path : path + "?" + url.getEncodedQuery();
    }

    private final class Client extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
        @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String path = readPath(request);
            if (view != web || path == null) return blocked();
            if (request.isForMainFrame() != entry.equals(path)) return blocked();
            BundledAsset asset = bundled.get(path);
            if (asset != null) {
                try {
                    // The thin host belongs to the signed dev APK; older gateways need not serve it.
                    return new WebResourceResponse(asset.mime(), "UTF-8", 200, "OK", assetHeaders,
                        getContext().getAssets().open(asset.name()));
                } catch (IOException missing) {
                    return response(500, "Tool asset unavailable");
                }
            }
            if (verified.contains(path)) {
                WebResourceResponse result = NativeHostBridge.fetchStatic(path);
                if ((result == null || result.getStatusCode() != 200) && NativeHostBridge.bridgeOnly()
                        && DevBridgeClient.refreshAndProve(getContext()) == null) {
                    result = NativeHostBridge.fetchStatic(path);
                }
                return result == null ? response(503, "Tool asset unavailable") : result;
            }
            // WebResourceRequest has no POST body. Terminal writes are typed messages, not a generic HTTP bridge.
            return active && api != null && path.startsWith("/api/") ? api.read(path) : blocked();
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (web != view || port != null || inbound == null || !(origin + entry).equals(url)) return;
            WebMessagePort[] channel = view.createWebMessageChannel();
            port = channel[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort source, WebMessage message) {
                    String text = message.getData();
                    if (source == port && text != null && text.length() <= MAX_MESSAGE) inbound.accept(text);
                }
            });
            view.postWebMessage(new WebMessage("hachimia-tool", new WebMessagePort[]{channel[1]}), Uri.parse(origin));
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (web == view) {
                // Renderer death is not a request to end a gateway process.
                destroy();
                failed.run();
            }
            return true;
        }
    }

    private static WebResourceResponse blocked() { return response(403, "Forbidden"); }

    static WebResourceResponse response(int status, String reason) {
        return new WebResourceResponse("text/plain", "UTF-8", status, reason,
            Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }
}
