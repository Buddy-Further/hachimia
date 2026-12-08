package ha.chi.mia.ui.net;

import ha.chi.mia.ui.model.ToolBrowserPolicy;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/** Cookie-less GETs outside the gateway. No browser headers or automatic redirects enter this transport. */
public final class BrowserResourceClient implements AutoCloseable {
    private static final Executor DISCONNECT = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-browser-disconnect"); t.setDaemon(true); return t;
    });
    private static final long MAX_DOWNLOAD = 64L << 20;
    private static final int MAX_PAGE = 8 << 20;
    public record Page(URI url, String mime, String charset, byte[] content) {}
    public record Resource(URI url, String mime, String charset, int status, long length, String range, InputStream data) {}
    public record Preview(URI page, String token) {
        public Preview(URI page) { this(page, page.getRawPath().substring(1, 25)); }
    }
    private record Open(URI uri, HttpURLConnection connection, int code) {}
    private final Predicate<URI> allowed;
    private final Set<HttpURLConnection> active = new HashSet<>();
    private boolean closed;

    public BrowserResourceClient(Predicate<URI> allowed) { this.allowed = allowed; }

    public Page page(URI target, Preview preview) throws IOException {
        Open opened = open(target, preview, null, null);
        var connection = opened.connection();
        try {
            if (opened.code() != 200) throw new IOException("Page unavailable");
            var type = contentType(connection);
            String mime = type[0];
            boolean html = mime.equals("text/html") || mime.equals("application/xhtml+xml");
            if (!html && !mime.equals("text/plain") && !image(mime)) throw new IOException("Unsupported page type");
            if (connection.getContentLengthLong() > MAX_PAGE) throw new IOException("Page too large");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (out.size() + n > MAX_PAGE || Thread.currentThread().isInterrupted()) throw new IOException("Page limit");
                    out.write(buffer, 0, n);
                }
                return new Page(opened.uri(), mime, type[1], out.toByteArray());
            }
        } finally { release(connection); }
    }

    public Resource resource(URI target, Preview preview, String range, URI requiredOrigin) throws IOException {
        if (range != null && !range.matches("bytes=[0-9]{1,12}-[0-9]{0,12}")) throw new IOException("Invalid range");
        Open opened = open(target, preview, range, requiredOrigin);
        var connection = opened.connection();
        boolean retain = false;
        try {
            if (opened.code() != 200 && opened.code() != 206) throw new IOException("Resource unavailable");
            var type = contentType(connection);
            if (!safeResourceMime(type[0])) throw new IOException("Unsupported resource");
            long length = connection.getContentLengthLong();
            String contentRange = connection.getHeaderField("Content-Range");
            if (length > MAX_DOWNLOAD || opened.code() == 206 && !ToolGatewayClient.withinRange(contentRange, length, MAX_DOWNLOAD)) {
                throw new IOException("Resource too large");
            }
            InputStream input = connection.getInputStream();
            retain = true;
            return new Resource(opened.uri(), type[0], type[1], opened.code(), length, contentRange, new FilterInputStream(input) {
                private long count;
                private void limit(int read) throws IOException {
                    if (read > 0 && (count += read) > MAX_DOWNLOAD) { close(); throw new IOException("Resource limit"); }
                }
                @Override public int read(byte[] b, int start, int n) throws IOException {
                    int got = in.read(b, start, n); limit(got); return got;
                }
                @Override public int read() throws IOException { int b = in.read(); limit(b < 0 ? 0 : 1); return b; }
                @Override public void close() {
                    release(connection);
                    try { super.close(); } catch (IOException ignored) { /* Disconnected streams have no remaining consumer. */ }
                }
            });
        } finally { if (!retain) release(connection); }
    }

    private Open open(URI target, Preview preview, String range, URI requiredOrigin) throws IOException {
        URI uri = target;
        for (int hop = 0; hop <= 6; hop++) {
            if (!allowed.test(uri) || requiredOrigin != null && !ToolBrowserPolicy.sameOrigin(requiredOrigin, uri)) {
                throw new UnknownHostException("Blocked destination");
            }
            URI connect = uri;
            if (preview != null) {
                if (!ToolBrowserPolicy.sameOrigin(uri, preview.page())) throw new UnknownHostException("Outside preview");
                // Pin the preview socket to loopback, never resolve a page-supplied or redirected host.
                connect = URI.create("http://127.0.0.1:" + uri.getPort() + ToolBrowserPolicy.resourcePath(uri)
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
            }
            HttpURLConnection c = (HttpURLConnection) connect.toURL().openConnection(Proxy.NO_PROXY);
            synchronized (this) {
                if (closed || active.size() >= 12) { c.disconnect(); throw new IOException("Page closed or busy"); }
                active.add(c);
            }
            boolean retain = false;
            try {
                c.setConnectTimeout(2500);
                c.setReadTimeout(10000);
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setRequestProperty("Accept-Encoding", "identity");
                // Do not pass the WebView's Cookie, Origin, Authorization, Referer, or arbitrary request headers.
                if (range != null) c.setRequestProperty("Range", range);
                if (preview != null) c.setRequestProperty("Referer", preview.page().toASCIIString());
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (preview != null) throw new IOException("Preview redirected");
                    var location = c.getHeaderField("Location");
                    try { uri = location == null ? null : ToolBrowserPolicy.webUrl(uri.resolve(location).toASCIIString()); }
                    catch (IllegalArgumentException invalid) { throw new IOException("Invalid redirect", invalid); }
                } else {
                    retain = true;
                    return new Open(uri, c, code);
                }
            } finally { if (!retain) release(c); }
        }
        throw new IOException("Too many redirects");
    }

    private static String[] contentType(HttpURLConnection c) {
        String header = c.getContentType();
        if (header == null) return new String[]{"application/octet-stream", ""};
        String[] values = header.split(";", 4);
        String charset = "";
        for (int i = 1; i < values.length; i++) {
            String arg = values[i].trim();
            if (arg.regionMatches(true, 0, "charset=", 0, 8)) {
                var value = arg.substring(8).trim().replace("\"", "");
                if (value.matches("[a-zA-Z0-9_-]{1,40}")) charset = value;
            }
        }
        return new String[]{values[0].trim().toLowerCase(Locale.ROOT), charset};
    }

    public static boolean image(String mime) {
        return mime.matches("image/(?:png|jpeg|gif|webp|avif|bmp|x-icon|vnd\\.microsoft\\.icon)");
    }

    private static boolean safeResourceMime(String mime) {
        return image(mime) || mime.equals("image/svg+xml") || mime.equals("text/css")
            || mime.matches("(?:text|application)/(?:javascript|ecmascript|json|xml)")
            || mime.matches("(?:audio|video)/[a-z0-9.+-]{1,24}")
            || mime.matches("font/(?:woff2?|ttf|otf)") || mime.equals("application/wasm")
            || mime.equals("application/octet-stream");
    }

    private void release(HttpURLConnection connection) {
        synchronized (this) { active.remove(connection); }
        connection.disconnect();
    }

    @Override public void close() {
        ArrayList<HttpURLConnection> copy;
        synchronized (this) {
            if (closed) return;
            closed = true;
            copy = new ArrayList<>(active); active.clear();
        }
        if (!copy.isEmpty()) DISCONNECT.execute(() -> copy.forEach(HttpURLConnection::disconnect));
    }
}
