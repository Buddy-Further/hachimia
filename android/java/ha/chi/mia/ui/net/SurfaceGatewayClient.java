package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Signed, cookie-free gateway HTTP client for the isolated native-surface WebView.
 * Enforces SurfaceRoutePolicy allowlist, X-CC-Lang header, non-GET write safety, and AutoCloseable cancellation.
 */
public final class SurfaceGatewayClient implements AutoCloseable {
    public static final int MAX_API_RESPONSE = 12 * 1024 * 1024;
    public static final long MAX_STREAM_FILE = 64L * 1024L * 1024L;
    private static final int DEFAULT_TIMEOUT_MS = 30_000;

    private static final Executor DISCONNECT = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-surface-disconnect");
        t.setDaemon(true);
        return t;
    });

    public record RawReply(int status, String contentType, String contentDisposition, String mtime, byte[] body) {}
    public record StreamReply(int status, String contentType, long length, String contentRange, String mtime, InputStream body) {}

    private final Context context;
    private final Set<HttpURLConnection> active = new HashSet<>();
    private boolean closed;

    public SurfaceGatewayClient(Context context) {
        this.context = context.getApplicationContext();
    }

    public RawReply request(
        String method,
        String pathAndQuery,
        byte[] body,
        String contentType,
        String langOverride,
        int timeoutMs
    ) throws IOException {
        String verb = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (!SurfaceRoutePolicy.isAllowedApi(verb, pathAndQuery)) {
            throw new IOException("Blocked surface API route: " + verb + " " + pathAndQuery);
        }
        int timeout = timeoutMs > 0 ? Math.min(timeoutMs, 120_000) : DEFAULT_TIMEOUT_MS;
        HttpURLConnection conn = connect(verb, pathAndQuery, body, contentType, langOverride, timeout, null);
        try {
            int status = conn.getResponseCode();
            if (status >= 300 && status < 400) throw new IOException("Surface request redirected");
            String respCt = conn.getContentType();
            if (respCt == null || respCt.isEmpty()) respCt = "application/json; charset=utf-8";
            String disp = conn.getHeaderField("Content-Disposition");
            String mtime = conn.getHeaderField("X-Mtime");
            byte[] respBytes = readBounded(status >= 400 ? conn.getErrorStream() : conn.getInputStream(), MAX_API_RESPONSE);
            return new RawReply(status, respCt, disp == null ? "" : disp, mtime == null ? "" : mtime, respBytes);
        } finally {
            release(conn);
        }
    }

    public static Map<String, String> buildStreamResponseHeaders(Map<String, String> baseHeaders, StreamReply reply) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        if (baseHeaders != null) out.putAll(baseHeaders);
        if (reply != null) {
            if (reply.contentRange() != null && !reply.contentRange().isEmpty()) {
                out.put("Content-Range", reply.contentRange());
            }
            if (reply.mtime() != null && !reply.mtime().isEmpty()) {
                out.put("X-Mtime", reply.mtime());
            }
        }
        return out;
    }

    public StreamReply openStream(String pathAndQuery, String range) throws IOException {
        if (!SurfaceRoutePolicy.isAllowedStreamGet(pathAndQuery)) {
            return new StreamReply(403, "text/plain", 0, null, "", null);
        }
        if (range != null && !range.isEmpty() && !range.matches("bytes=[0-9]{1,12}-[0-9]{0,12}")) {
            return new StreamReply(400, "text/plain", 0, null, "", null);
        }
        HttpURLConnection conn = connect("GET", pathAndQuery, null, "", null, 15_000, range);
        boolean retain = false;
        try {
            int status = conn.getResponseCode();
            if (status != 200 && status != 206) {
                return new StreamReply(status, "text/plain", 0, null, "", null);
            }
            String ct = conn.getContentType();
            if (ct == null || ct.isEmpty()) ct = SurfaceRoutePolicy.mimeForPath(pathAndQuery);
            long length = conn.getContentLengthLong();
            if (length > MAX_STREAM_FILE) {
                return new StreamReply(413, "text/plain", 0, null, "", null);
            }
            String cr = conn.getHeaderField("Content-Range");
            String mtime = conn.getHeaderField("X-Mtime");
            InputStream raw = conn.getInputStream();
            retain = true;
            return new StreamReply(status, ct, length, cr, mtime == null ? "" : mtime, new FilterInputStream(raw) {
                private long readCount = 0;

                @Override public int read(byte[] b, int off, int len) throws IOException {
                    if (readCount >= MAX_STREAM_FILE) return -1;
                    int cap = (int) Math.min(len, MAX_STREAM_FILE - readCount);
                    int got = in.read(b, off, cap);
                    if (got > 0) readCount += got;
                    return got;
                }

                @Override public int read() throws IOException {
                    if (readCount >= MAX_STREAM_FILE) return -1;
                    int v = in.read();
                    if (v >= 0) readCount++;
                    return v;
                }

                @Override public void close() {
                    release(conn);
                    try { super.close(); } catch (IOException ignored) { /* socket already disconnected */ }
                }
            });
        } finally {
            if (!retain) release(conn);
        }
    }

    /** Read-only requests may re-prove on disconnect, never on read timeout, cancellation, or writes. */
    public static boolean shouldRetryOnIoFailure(boolean readOnly, IOException failure) {
        return readOnly
            && !(failure instanceof SocketTimeoutException)
            && !(failure instanceof InterruptedIOException);
    }

    private HttpURLConnection connect(
        String method,
        String path,
        byte[] body,
        String contentType,
        String langOverride,
        int timeoutMs,
        String range
    ) throws IOException {
        checkOpen();
        if (!NativeHostBridge.hasGatewayCredentials()) refresh();
        boolean readOnly = "GET".equals(method) || "HEAD".equals(method);
        // Never replay non-idempotent writes; verify the live gateway listener before sending the body.
        if (!readOnly && !NativeHostBridge.proveGateway(true)) refresh();

        HttpURLConnection first;
        try {
            first = connectOnce(method, path, body, contentType, langOverride, timeoutMs, range);
        } catch (IOException ioe) {
            if (!shouldRetryOnIoFailure(readOnly, ioe)) throw ioe;
            refresh();
            return connectOnce(method, path, body, contentType, langOverride, timeoutMs, range);
        }
        try {
            int code = first.getResponseCode();
            if (!readOnly || (code != 401 && code != 403)) return first;
        } catch (IOException ioe) {
            release(first);
            if (!shouldRetryOnIoFailure(readOnly, ioe)) throw ioe;
            refresh();
            return connectOnce(method, path, body, contentType, langOverride, timeoutMs, range);
        }
        release(first);
        refresh();
        return connectOnce(method, path, body, contentType, langOverride, timeoutMs, range);
    }

    private HttpURLConnection connectOnce(
        String method,
        String path,
        byte[] body,
        String contentType,
        String langOverride,
        int timeoutMs,
        String range
    ) throws IOException {
        checkOpen();
        HttpURLConnection conn = NativeHostBridge.openGateway(method, path, body);
        synchronized (this) {
            if (closed) {
                conn.disconnect();
                throw new InterruptedIOException("Surface closed");
            }
            active.add(conn);
        }
        try {
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(timeoutMs);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept-Encoding", "identity");
            String lang = (langOverride != null && !langOverride.isEmpty()) ? langOverride : NativeHostBridge.lang();
            if (lang != null && !lang.isEmpty()) {
                conn.setRequestProperty("X-CC-Lang", lang);
            }
            if (range != null && !range.isEmpty()) {
                conn.setRequestProperty("Range", range);
            }
            if (body != null && !"GET".equals(method) && !"HEAD".equals(method)) {
                conn.setDoOutput(true);
                if (contentType != null && !contentType.isEmpty()) {
                    conn.setRequestProperty("Content-Type", contentType);
                }
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
            }
            return conn;
        } catch (IOException | RuntimeException e) {
            release(conn);
            throw e;
        }
    }

    private byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream s = in) {
            for (int n; (n = s.read(buf)) != -1; ) {
                checkOpen();
                if (out.size() + n > maxBytes) throw new IOException("Surface response too large");
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private void refresh() throws IOException {
        checkOpen();
        if (DevBridgeClient.refreshAndProve(context) != null) {
            throw new IOException("Gateway bridge unavailable");
        }
        checkOpen();
    }

    private synchronized void checkOpen() throws InterruptedIOException {
        if (closed || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Surface closed");
        }
    }

    private void release(HttpURLConnection conn) {
        synchronized (this) {
            active.remove(conn);
        }
        conn.disconnect();
    }

    @Override
    public void close() {
        Set<HttpURLConnection> snapshot;
        synchronized (this) {
            if (closed) return;
            closed = true;
            snapshot = new HashSet<>(active);
            active.clear();
        }
        if (!snapshot.isEmpty()) {
            DISCONNECT.execute(() -> snapshot.forEach(HttpURLConnection::disconnect));
        }
    }
}
