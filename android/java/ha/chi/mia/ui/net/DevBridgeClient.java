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
import java.util.Map;

/**
 * 本机网关签名与凭证校验客户端：
 * - 通过 NativeHostBridge.proveGateway(true) 完成 /__proof 校验
 * - GET/HEAD 遇 /__proof 失效、连接中断（非读超时）或 401/403 时自动本地重证一次；写请求（POST/DELETE/PUT）绝不自动重发
 */
public final class DevBridgeClient {
    private static final String TAG = "hachimia-dev-net";
    private static final String JSON_CT = "application/json; charset=utf-8";
    public static final int MAX_LARGE_RESPONSE_BYTES = 16 << 20;
    public static final int MAX_DEFAULT_RESPONSE_BYTES = 8 << 20;
    public static final int MAX_ERROR_RESPONSE_BYTES = 256 << 10;

    public static final class ResponseTooLargeException extends IOException {
        public ResponseTooLargeException(String msg) { super(msg); }
    }

    public record FetchResult(boolean ok, int statusCode, String body, String endpoint, String error) {}

    public record SessionsResult(boolean ok, SessionSummary.Page page, String endpoint, String error) {}

    private DevBridgeClient() {}

    /** 本地执行 /__proof 校验；成功返回 null，失败返回可读错误说明 */
    public static synchronized String refreshAndProve(Context ctx) {
        return NativeHostBridge.proveGateway(true) ? null : "本地网关未就绪";
    }

    private record Attempt(FetchResult result, boolean readTimeout, boolean uncertainOutcome, boolean nonRetryable) {}

    public static int maxResponseBytesForPath(String path) {
        if (path != null && (path.startsWith("/api/native/session/")
                || path.startsWith("/api/session/")
                || path.startsWith("/api/file")
                || path.startsWith("/api/git/"))) {
            return MAX_LARGE_RESPONSE_BYTES;
        }
        return MAX_DEFAULT_RESPONSE_BYTES;
    }

    /** 纯 JVM 可测只读 HTTP 方法判定：仅 GET/HEAD 允许断连/401/403 自动重发。 */
    public static boolean isReadOnlyMethod(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
    }

    /** 纯 JVM 可测自动重试策略：写操作（POST/DELETE 等）与读超时绝不自动重发。 */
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

    public static FetchResult postJsonWithAutoRefresh(Context ctx, String path, Map<String, Object> payload, int timeoutMs) {
        byte[] bytes = JsonWriter.stringify(payload == null ? Map.of() : payload).getBytes(StandardCharsets.UTF_8);
        return requestWithAutoRefresh(ctx, "POST", path, bytes, JSON_CT, timeoutMs);
    }

    public static FetchResult deleteWithAutoRefresh(Context ctx, String path) {
        return requestWithAutoRefresh(ctx, "DELETE", path, null, null, 10000);
    }

    public static FetchResult postBytesWithAutoRefresh(Context ctx, String path, byte[] body, String contentType, int timeoutMs) {
        return requestWithAutoRefresh(ctx, "POST", path, body == null ? new byte[0] : body,
            contentType == null ? "application/octet-stream" : contentType, timeoutMs);
    }

    public static FetchResult requestWithAutoRefresh(
        Context ctx,
        String method,
        String path,
        byte[] body,
        String contentType,
        int readTimeoutMs
    ) {
        boolean readOnly = isReadOnlyMethod(method);
        if (!NativeHostBridge.hasProvedGatewayCredentials()
                || (!readOnly && !NativeHostBridge.proveGateway(true))) {
            String err = refreshAndProve(ctx);
            if (err != null) return new FetchResult(false, 0, "", endpoint(), err);
        }
        Attempt firstAttempt = doRequest(method, path, body, contentType, readTimeoutMs);
        FetchResult first = firstAttempt.result();
        if (first.ok()) return first;
        // 读超时/超限边界错误不重试；写请求绝不自动重发（B3-01 / B3-04）
        boolean shouldRetry = !firstAttempt.nonRetryable()
            && shouldAutoRetry(NativeHostBridge.bridgeOnly(), method, first.statusCode(), firstAttempt.readTimeout())
            && !firstAttempt.readTimeout();
        if (!shouldRetry) {
            if (!readOnly && firstAttempt.uncertainOutcome()) {
                return new FetchResult(false, 0, "", endpoint(), "请求可能已执行但读取回执失败，请刷新确认");
            }
            return first;
        }

        Log.i(TAG, "网关凭据失效或重启（code=" + first.statusCode() + "），自动重证本地网关");
        String refreshErr = refreshAndProve(ctx);
        if (refreshErr != null) {
            return new FetchResult(false, first.statusCode(), "", endpoint(), refreshErr);
        }
        return doRequest(method, path, body, contentType, readTimeoutMs).result();
    }

    public static SessionsResult fetchSessions(Context ctx, int limit) {
        int clamped = Math.max(50, Math.min(5000, limit));
        FetchResult res = getJsonWithAutoRefresh(ctx, "/api/sessions?limit=" + clamped);
        if (!res.ok()) {
            return new SessionsResult(false, null, res.endpoint(), res.error());
        }
        try {
            SessionSummary.Page page = SessionSummary.parsePage(res.body());
            return new SessionsResult(true, page, res.endpoint(), null);
        } catch (Exception e) {
            Log.w(TAG, "解析 /api/sessions 失败", e);
            return new SessionsResult(false, null, res.endpoint(), "解析会话列表失败：" + e.getMessage());
        }
    }

    private static Attempt doRequest(String method, String path, byte[] body, String contentType, int readTimeoutMs) {
        HttpURLConnection conn = null;
        boolean dispatched = false;
        try {
            conn = NativeHostBridge.openGateway(method, path, body);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(Math.max(3000, readTimeoutMs));
            if (body != null) {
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
            int code = conn.getResponseCode();
            boolean okCode = code >= 200 && code < 300;
            InputStream stream = okCode ? conn.getInputStream() : conn.getErrorStream();
            int limit = okCode ? maxResponseBytesForPath(path) : MAX_ERROR_RESPONSE_BYTES;
            String resp = readUtf8Bounded(stream, limit);
            if (okCode) {
                return new Attempt(new FetchResult(true, code, resp, endpoint(), null), false, false, false);
            }
            String errMsg = extractErrorMessage(resp, code);
            return new Attempt(new FetchResult(false, code, resp, endpoint(), errMsg), false, false, false);
        } catch (ResponseTooLargeException e) {
            return new Attempt(new FetchResult(false, 0, "", endpoint(), e.getMessage()), false, false, true);
        } catch (SocketTimeoutException e) {
            return new Attempt(new FetchResult(false, 0, "", endpoint(), e.getMessage() == null ? "连接网关超时" : e.getMessage()), true, false, false);
        } catch (IOException e) {
            return new Attempt(new FetchResult(false, 0, "", endpoint(), e.getMessage() == null ? "连接网关失败" : e.getMessage()), false, dispatched, false);
        } finally {
            if (conn != null) conn.disconnect();
        }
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
        if (in == null) return "";
        int cap = maxBytes > 0 ? maxBytes : MAX_DEFAULT_RESPONSE_BYTES;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        try (InputStream s = in) {
            for (int n; (n = s.read(buf)) > 0; ) {
                total += n;
                if (total > cap) {
                    throw new ResponseTooLargeException("网关响应体超过大小上限（" + cap + " 字节）");
                }
                out.write(buf, 0, n);
            }
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static String endpoint() {
        return NativeHostBridge.gatewayHost() + ":" + NativeHostBridge.gatewayPort();
    }
}
