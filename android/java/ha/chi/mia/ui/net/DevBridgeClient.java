package ha.chi.mia.ui.net;

import android.content.Context;
import android.util.Log;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SessionSummary;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 本机网关签名与凭证校验客户端：
 * - 通过 NativeHostBridge.proveGateway(true) 完成 /__proof 校验，每次请求携带 X-CC-Lang
 * - GET/HEAD 遇 /__proof 失效、连接中断（非读超时）或 401/403 时自动本地重证一次；写请求（POST/PUT/PATCH/DELETE）绝不自动重发
 */
public final class DevBridgeClient {
    private static final String TAG = "hachimia-dev-net";
    private static final String JSON_CT = "application/json; charset=utf-8";
    private static final String OCTET_CT = "application/octet-stream";
    private static final int STREAM_BUF_BYTES = 64 * 1024;
    private static final byte[] EMPTY_BYTES = new byte[0];
    public static final int MAX_LARGE_RESPONSE_BYTES = 16 << 20;
    public static final int MAX_DEFAULT_RESPONSE_BYTES = 8 << 20;
    public static final int MAX_ERROR_RESPONSE_BYTES = 256 << 10;

    public static final class ResponseTooLargeException extends IOException {
        public ResponseTooLargeException(String msg) { super(msg); }
    }

    public interface StreamOpener {
        InputStream open() throws IOException;
    }

    public record FetchResult(boolean ok, int statusCode, String body, String endpoint, String error) {}

    public record ResponseWithHeaders(
        boolean ok, int statusCode, String body, Map<String, String> headers, String endpoint, String error
    ) {}

    public record BytesResult(
        boolean ok, int statusCode, byte[] bytes, String contentType, Map<String, String> headers, String endpoint, String error
    ) {}

    public record SessionsResult(boolean ok, SessionSummary.Page page, String endpoint, String error) {}

    private record RawAttempt(
        boolean ok, int statusCode, byte[] bytes, String contentType, Map<String, String> headers,
        String endpoint, String error, boolean readTimeout, boolean uncertainOutcome, boolean nonRetryable
    ) {
        static RawAttempt fail(int statusCode, String error, boolean readTimeout, boolean uncertainOutcome, boolean nonRetryable) {
            return new RawAttempt(false, statusCode, EMPTY_BYTES, "", Map.of(), DevBridgeClient.endpoint(), error, readTimeout, uncertainOutcome, nonRetryable);
        }
        FetchResult toFetchResult() { return new FetchResult(ok, statusCode, utf8Body(), endpoint, error); }
        ResponseWithHeaders toResponseWithHeaders() { return new ResponseWithHeaders(ok, statusCode, utf8Body(), headers, endpoint, error); }
        BytesResult toBytesResult() { return new BytesResult(ok, statusCode, bytes, contentType, headers, endpoint, error); }
        private String utf8Body() { return bytes.length == 0 ? "" : new String(bytes, StandardCharsets.UTF_8); }
    }

    private DevBridgeClient() {}

    /** 本地执行 /__proof 校验；成功返回 null，失败返回可读错误说明 */
    public static synchronized String refreshAndProve(Context ctx) {
        return NativeHostBridge.proveGateway(true) ? null : "本地网关未就绪";
    }

    public static int maxResponseBytesForPath(String path) {
        if (path != null && (path.startsWith("/api/native/session/")
                || path.startsWith("/api/session/")
                || path.startsWith("/api/file")
                || path.startsWith("/api/git/")
                || path.startsWith("/api/usage/card")
                || path.startsWith("/api/arc/preview"))) {
            return MAX_LARGE_RESPONSE_BYTES;
        }
        return MAX_DEFAULT_RESPONSE_BYTES;
    }

    /** 纯 JVM 可测只读 HTTP 方法判定：仅 GET/HEAD 允许断连/401/403 自动重发。 */
    public static boolean isReadOnlyMethod(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
    }

    /** 纯 JVM 可测自动重试策略：写操作（POST/PUT/PATCH/DELETE 等）与读超时绝不自动重发。 */
    public static boolean shouldAutoRetry(boolean bridgeOnly, String method, int statusCode, boolean readTimeout) {
        return isReadOnlyMethod(method) && !readTimeout
            && (statusCode == 0 || statusCode == 401 || statusCode == 403);
    }

    public static FetchResult getJsonWithAutoRefresh(Context ctx, String path) {
        return getJsonWithAutoRefresh(ctx, path, 8000);
    }

    public static FetchResult getJsonWithAutoRefresh(Context ctx, String path, int readTimeoutMs) {
        return requestWithAutoRefresh(ctx, "GET", path, null, null, readTimeoutMs);
    }

    public static BytesResult getBytesWithAutoRefresh(Context ctx, String path, int readTimeoutMs) {
        return executeWithAutoRefresh(ctx, "GET", path, null, null, null, readTimeoutMs).toBytesResult();
    }

    public static FetchResult postJsonWithAutoRefresh(Context ctx, String path, Map<String, Object> payload, int timeoutMs) {
        return requestWithAutoRefresh(ctx, "POST", path, jsonBytes(payload), JSON_CT, timeoutMs);
    }

    public static FetchResult putJsonWithAutoRefresh(Context ctx, String path, Map<String, Object> payload, int timeoutMs) {
        return requestWithAutoRefresh(ctx, "PUT", path, jsonBytes(payload), JSON_CT, timeoutMs);
    }

    public static FetchResult patchJsonWithAutoRefresh(Context ctx, String path, Map<String, Object> payload, int timeoutMs) {
        return requestWithAutoRefresh(ctx, "PATCH", path, jsonBytes(payload), JSON_CT, timeoutMs);
    }

    public static FetchResult deleteWithAutoRefresh(Context ctx, String path) {
        return requestWithAutoRefresh(ctx, "DELETE", path, null, null, 10000);
    }

    public static FetchResult deleteJsonWithAutoRefresh(Context ctx, String path, Map<String, Object> payload, int timeoutMs) {
        byte[] bytes = payload == null ? null : jsonBytes(payload);
        return requestWithAutoRefresh(ctx, "DELETE", path, bytes, bytes == null ? null : JSON_CT, timeoutMs);
    }

    public static FetchResult postBytesWithAutoRefresh(Context ctx, String path, byte[] body, String contentType, int timeoutMs) {
        return requestWithAutoRefresh(ctx, "POST", path, body == null ? EMPTY_BYTES : body,
            contentType == null ? OCTET_CT : contentType, timeoutMs);
    }

    public static FetchResult requestWithAutoRefresh(
        Context ctx, String method, String path, byte[] body, String contentType, int readTimeoutMs
    ) {
        return requestWithHeaders(ctx, method, path, body, contentType, null, readTimeoutMs);
    }

    public static FetchResult requestWithHeaders(
        Context ctx, String method, String path, byte[] body, String contentType,
        Map<String, String> extraHeaders, int readTimeoutMs
    ) {
        return executeWithAutoRefresh(ctx, method, path, body, contentType, extraHeaders, readTimeoutMs).toFetchResult();
    }

    public static ResponseWithHeaders requestWithHeadersDetailed(
        Context ctx, String method, String path, byte[] body, String contentType,
        Map<String, String> extraHeaders, int readTimeoutMs
    ) {
        return executeWithAutoRefresh(ctx, method, path, body, contentType, extraHeaders, readTimeoutMs).toResponseWithHeaders();
    }

    /**
     * 两遍 SHA-256 流式 POST 上传（64 KiB 缓冲，不把大文件读入堆内存；写操作绝不自动重试）：
     * Pass 1 校验长度上限并流式算 SHA-256；Pass 2 实时 /__proof 后固定长度直传。
     */
    public static FetchResult postStreamWithSha256(
        Context ctx, String path, StreamOpener opener, long contentLength,
        String contentType, Map<String, String> extraHeaders, int timeoutMs
    ) {
        String sha256Hex;
        try {
            sha256Hex = computeStreamSha256(opener, contentLength);
        } catch (IOException e) {
            return new FetchResult(false, 0, "", endpoint(), e.getMessage() == null ? "准备上传流失败" : e.getMessage());
        }
        String proveErr = refreshAndProve(ctx);
        if (proveErr != null) return new FetchResult(false, 0, "", endpoint(), proveErr);
        HttpURLConnection conn = null;
        boolean dispatched = false;
        long sent = 0L;
        try {
            conn = NativeHostBridge.openGatewayWithBodySha("POST", path, sha256Hex);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(Math.max(3000, timeoutMs));
            conn.setUseCaches(false);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(contentLength);
            conn.setRequestProperty("Content-Type", OCTET_CT);
            applyRequestHeaders(conn, extraHeaders);
            if (contentType != null && !contentType.isEmpty()) {
                conn.setRequestProperty("Content-Type", contentType);
            }
            byte[] buf = new byte[STREAM_BUF_BYTES];
            try (InputStream in = opener.open()) {
                if (in == null) throw new IOException("无法打开上传流");
                try (OutputStream out = conn.getOutputStream()) {
                    dispatched = true;
                    for (int n; (n = in.read(buf)) != -1; ) {
                        if (n == 0) continue;
                        if (n > contentLength - sent) throw new IOException("上传源在传输过程中发生变化");
                        out.write(buf, 0, n);
                        sent += n;
                    }
                }
            }
            if (sent != contentLength) throw new IOException("上传源在传输过程中被截断");
            return readHttpResponse(conn, path).toFetchResult();
        } catch (ResponseTooLargeException e) {
            return new FetchResult(false, 0, "", endpoint(), e.getMessage());
        } catch (SocketTimeoutException e) {
            return new FetchResult(false, 0, "", endpoint(), e.getMessage() == null ? "连接网关超时" : e.getMessage());
        } catch (IOException e) {
            if (dispatched && sent == contentLength) {
                return new FetchResult(false, 0, "", endpoint(), "请求可能已执行但读取回执失败，请刷新确认");
            }
            return new FetchResult(false, 0, "", endpoint(), e.getMessage() == null ? "连接网关失败" : e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Pass 1 纯流式 SHA-256 计算：64 KiB 缓冲，校验上限与声明长度一致。 */
    public static String computeStreamSha256(StreamOpener opener, long expectedLength) throws IOException {
        if (opener == null) throw new IOException("上传流为空");
        if (expectedLength < 0L) throw new IOException("非法上传长度");
        if (expectedLength > NativeHostBridge.MAX_STREAM_UPLOAD_BYTES) throw new IOException("上传文件超过大小上限");
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
        byte[] buf = new byte[STREAM_BUF_BYTES];
        long total = 0L;
        try (InputStream in = opener.open()) {
            if (in == null) throw new IOException("无法打开上传流");
            for (int n; (n = in.read(buf)) != -1; ) {
                if (n == 0) continue;
                if (n > NativeHostBridge.MAX_STREAM_UPLOAD_BYTES - total) throw new IOException("上传文件超过大小上限");
                if (n > expectedLength - total) throw new IOException("上传流长度超过声明值");
                md.update(buf, 0, n);
                total += n;
            }
        }
        if (total != expectedLength) {
            throw new IOException("上传流长度与声明不一致（" + total + " != " + expectedLength + "）");
        }
        return hexLower(md.digest());
    }

    public static SessionsResult fetchSessions(Context ctx, int limit) {
        int clamped = Math.max(50, Math.min(5000, limit));
        FetchResult res = getJsonWithAutoRefresh(ctx, "/api/sessions?limit=" + clamped);
        if (!res.ok()) return new SessionsResult(false, null, res.endpoint(), res.error());
        try {
            SessionSummary.Page page = SessionSummary.parsePage(res.body());
            return new SessionsResult(true, page, res.endpoint(), null);
        } catch (Exception e) {
            Log.w(TAG, "解析 /api/sessions 失败", e);
            return new SessionsResult(false, null, res.endpoint(), "解析会话列表失败：" + e.getMessage());
        }
    }

    private static RawAttempt executeWithAutoRefresh(
        Context ctx, String method, String path, byte[] body, String contentType,
        Map<String, String> extraHeaders, int readTimeoutMs
    ) {
        boolean readOnly = isReadOnlyMethod(method);
        if (!NativeHostBridge.hasProvedGatewayCredentials()
                || (!readOnly && !NativeHostBridge.proveGateway(true))) {
            String err = refreshAndProve(ctx);
            if (err != null) return RawAttempt.fail(0, err, false, false, false);
        }
        RawAttempt firstAttempt = doRawRequest(method, path, body, contentType, extraHeaders, readTimeoutMs);
        if (firstAttempt.ok()) return firstAttempt;
        // 读超时/超限边界错误不重试；写请求绝不自动重发（B3-01 / B3-04）
        boolean shouldRetry = !firstAttempt.nonRetryable()
            && shouldAutoRetry(NativeHostBridge.bridgeOnly(), method, firstAttempt.statusCode(), firstAttempt.readTimeout())
            && !firstAttempt.readTimeout();
        if (!shouldRetry) {
            if (!readOnly && firstAttempt.uncertainOutcome()) {
                return RawAttempt.fail(0, "请求可能已执行但读取回执失败，请刷新确认", false, true, false);
            }
            return firstAttempt;
        }
        Log.i(TAG, "网关凭据失效或重启（code=" + firstAttempt.statusCode() + "），自动重证本地网关");
        String refreshErr = refreshAndProve(ctx);
        if (refreshErr != null) return RawAttempt.fail(firstAttempt.statusCode(), refreshErr, false, false, false);
        return doRawRequest(method, path, body, contentType, extraHeaders, readTimeoutMs);
    }

    private static RawAttempt doRawRequest(
        String method, String path, byte[] body, String contentType,
        Map<String, String> extraHeaders, int readTimeoutMs
    ) {
        HttpURLConnection conn = null;
        boolean dispatched = false;
        try {
            conn = NativeHostBridge.openGateway(method, path, body);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(Math.max(3000, readTimeoutMs));
            conn.setUseCaches(false);
            applyRequestHeaders(conn, extraHeaders);
            if (body != null && !isReadOnlyMethod(method)) {
                conn.setDoOutput(true);
                if (contentType != null && !contentType.isEmpty()) {
                    conn.setRequestProperty("Content-Type", contentType);
                }
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    dispatched = true;
                    out.write(body);
                }
            }
            dispatched = true;
            return readHttpResponse(conn, path);
        } catch (ResponseTooLargeException e) {
            return RawAttempt.fail(0, e.getMessage(), false, false, true);
        } catch (SocketTimeoutException e) {
            return RawAttempt.fail(0, e.getMessage() == null ? "连接网关超时" : e.getMessage(), true, false, false);
        } catch (IOException e) {
            return RawAttempt.fail(0, e.getMessage() == null ? "连接网关失败" : e.getMessage(), false, dispatched, false);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static RawAttempt readHttpResponse(HttpURLConnection conn, String path) throws IOException {
        int code = conn.getResponseCode();
        boolean okCode = code >= 200 && code < 300;
        String respCt = conn.getContentType();
        Map<String, String> headers = extractResponseHeaders(conn);
        InputStream stream = okCode ? conn.getInputStream() : conn.getErrorStream();
        byte[] respBytes = readBytesBounded(stream, okCode ? maxResponseBytesForPath(path) : MAX_ERROR_RESPONSE_BYTES);
        if (okCode) {
            return new RawAttempt(true, code, respBytes, respCt == null ? "" : respCt, headers, endpoint(), null, false, false, false);
        }
        String errBody = respBytes.length == 0 ? "" : new String(respBytes, StandardCharsets.UTF_8);
        return new RawAttempt(false, code, respBytes, respCt == null ? "" : respCt, headers, endpoint(), extractErrorMessage(errBody, code), false, false, false);
    }

    public static boolean isReservedHeader(String name) {
        if (name == null) return true;
        String k = name.trim();
        return k.isEmpty()
            || "X-CC-Sig".equalsIgnoreCase(k)
            || "X-CC-Body".equalsIgnoreCase(k)
            || "X-CC-Token".equalsIgnoreCase(k)
            || "X-CC-Nonce".equalsIgnoreCase(k)
            || "Cookie".equalsIgnoreCase(k)
            || "Host".equalsIgnoreCase(k);
    }

    private static void applyRequestHeaders(HttpURLConnection conn, Map<String, String> extraHeaders) {
        String lang = NativeHostBridge.lang();
        if (lang != null && !lang.isEmpty()) conn.setRequestProperty("X-CC-Lang", lang);
        if (extraHeaders == null || extraHeaders.isEmpty()) return;
        for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
            String raw = e.getKey(), v = e.getValue();
            if (raw == null || v == null) continue;
            String k = raw.trim();
            if (isReservedHeader(k)) continue;
            conn.setRequestProperty(k, v);
        }
    }

    private static Map<String, String> extractResponseHeaders(HttpURLConnection conn) {
        Map<String, List<String>> raw = conn.getHeaderFields();
        if (raw == null || raw.isEmpty()) return Map.of();
        Map<String, String> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, List<String>> e : raw.entrySet()) {
            String key = e.getKey();
            List<String> vals = e.getValue();
            if (key == null || key.isEmpty() || vals == null || vals.isEmpty()) continue;
            StringBuilder sb = new StringBuilder();
            for (String v : vals) {
                if (v == null) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(v);
            }
            if (sb.length() > 0) out.put(key, sb.toString());
        }
        return Collections.unmodifiableMap(out);
    }

    private static byte[] jsonBytes(Map<String, Object> payload) {
        return JsonWriter.stringify(payload == null ? Map.of() : payload).getBytes(StandardCharsets.UTF_8);
    }

    private static String extractErrorMessage(String body, int code) {
        if (body != null && !body.isEmpty()) {
            try {
                Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
                String msg = MiniJson.str(m, "message", "");
                if (!msg.isEmpty()) return msg;
                String err = MiniJson.str(m, "error", "");
                if (!err.isEmpty()) return err;
            } catch (Exception ignored) { /* 非 JSON 错误体退回状态码 */ }
        }
        return "网关返回 HTTP " + code;
    }

    public static String readUtf8Bounded(InputStream in, int maxBytes) throws IOException {
        return in == null ? "" : new String(readBytesBounded(in, maxBytes), StandardCharsets.UTF_8);
    }

    public static byte[] readBytesBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) return EMPTY_BYTES;
        int cap = maxBytes > 0 ? maxBytes : MAX_DEFAULT_RESPONSE_BYTES;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        try (InputStream s = in) {
            for (int n; (n = s.read(buf)) != -1; ) {
                if (n == 0) continue;
                if (n > cap - total) throw new ResponseTooLargeException("网关响应体超过大小上限（" + cap + " 字节）");
                total += n;
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static String hexLower(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    private static String endpoint() {
        return NativeHostBridge.gatewayHost() + ":" + NativeHostBridge.gatewayPort();
    }
}
