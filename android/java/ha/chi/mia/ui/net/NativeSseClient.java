package ha.chi.mia.ui.net;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.BlockCodec;
import ha.chi.mia.ui.model.NativeStreamEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;

/**
 * 原生增量 SSE 客户端（订阅 /api/native/events）：
 * - 携带 Last-Event-ID 走 bus.mjs 完整续传链；
 * - 遇 401/403 或连接中断自动经 DevBridgeClient 刷新凭据并指数退避重连；
 * - 零 Android View 依赖，纯后台单线程可控关闭。
 */
public final class NativeSseClient {
    private static final String TAG = "hachimia-native-sse";

    public interface Listener {
        void onConnected(boolean resumed);
        void onDisconnected(String reason);
        void onEvent(NativeStreamEvent event);
    }

    private final Context appCtx;
    private final String focusSessionId;
    private final Listener listener;
    private volatile boolean stopped;
    private volatile HttpURLConnection activeConn;
    private volatile String initialSince;
    private volatile String skipRunId;
    private volatile String lastEventId = "";
    private Thread worker;

    public NativeSseClient(Context ctx, String focusSessionId, Listener listener) {
        this(ctx, focusSessionId, "", "", listener);
    }

    public NativeSseClient(Context ctx, String focusSessionId, String initialSince, String skipRunId, Listener listener) {
        this.appCtx = ctx.getApplicationContext();
        this.focusSessionId = focusSessionId == null ? "" : focusSessionId;
        this.initialSince = initialSince == null ? "" : initialSince;
        this.skipRunId = skipRunId == null ? "" : skipRunId;
        this.listener = listener;
    }

    public synchronized void start() {
        if (worker != null || stopped) return;
        worker = new Thread(this::runLoop, "native-sse-" + shortId(focusSessionId));
        worker.setDaemon(true);
        worker.start();
    }

    public void close() {
        stopped = true;
        HttpURLConnection conn = activeConn;
        activeConn = null;
        if (conn != null) {
            try { conn.disconnect(); } catch (Exception ignored) { /* 关闭连接清理 */ }
        }
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    private void runLoop() {
        long backoffMs = 500L;
        while (!stopped) {
            if (NativeHostBridge.bridgeOnly() && !NativeHostBridge.hasGatewayCredentials()) {
                String err = DevBridgeClient.refreshAndProve(appCtx);
                if (err != null) {
                    notifyDisconnected(err);
                    sleepQuietly(backoffMs);
                    backoffMs = Math.min(4000L, backoffMs * 2);
                    continue;
                }
            }
            HttpURLConnection conn = null;
            try {
                String sinceToken = !lastEventId.isEmpty() ? lastEventId : initialSince;
                String skipToken = lastEventId.isEmpty() ? skipRunId : "";
                StringBuilder path = new StringBuilder("/api/native/events");
                String sep = "?";
                if (!focusSessionId.isEmpty()) {
                    path.append(sep).append("focus=").append(Uri.encode(focusSessionId));
                    sep = "&";
                }
                if (!sinceToken.isEmpty()) {
                    path.append(sep).append("since=").append(Uri.encode(sinceToken));
                    sep = "&";
                }
                if (!skipToken.isEmpty()) {
                    path.append(sep).append("skipRunId=").append(Uri.encode(skipToken));
                }
                conn = NativeHostBridge.openGateway("GET", path.toString(), null);
                activeConn = conn;
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(35000); // 网关每 10s 发一次 hb
                conn.setRequestProperty("Accept", "text/event-stream");
                if (!sinceToken.isEmpty()) {
                    conn.setRequestProperty("Last-Event-ID", sinceToken);
                }

                int code = conn.getResponseCode();
                if (code == 401 || code == 403) {
                    notifyDisconnected("凭据失效，正在刷新…");
                    DevBridgeClient.refreshAndProve(appCtx);
                    sleepQuietly(backoffMs);
                    backoffMs = Math.min(4000L, backoffMs * 2);
                    continue;
                }
                if (code != 200) {
                    notifyDisconnected("事件流返回 HTTP " + code);
                    sleepQuietly(backoffMs);
                    backoffMs = Math.min(4000L, backoffMs * 2);
                    continue;
                }

                backoffMs = 500L;
                readStream(conn);
                if (!stopped) notifyDisconnected("事件流已断开，重连中…");
            } catch (IOException e) {
                if (!stopped) {
                    Log.i(TAG, "SSE 断线重连: " + e.getMessage());
                    notifyDisconnected(e.getMessage() == null ? "连接中断" : e.getMessage());
                    if (NativeHostBridge.bridgeOnly()) {
                        DevBridgeClient.refreshAndProve(appCtx);
                    }
                    sleepQuietly(backoffMs);
                    backoffMs = Math.min(4000L, backoffMs * 2);
                }
            } finally {
                if (activeConn == conn) activeConn = null;
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) { /* 释放连接 */ }
                }
            }
        }
    }

    private void readStream(HttpURLConnection conn) throws IOException {
        try (BufferedReader br = new BufferedReader(
            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8), 8192)) {
            String curId = null;
            StringBuilder dataBuf = new StringBuilder();
            String line;
            while (!stopped && (line = br.readLine()) != null) {
                if (line.isEmpty()) {
                    if (dataBuf.length() > 0) {
                        dispatchFrame(curId, dataBuf.toString());
                        dataBuf.setLength(0);
                    }
                    curId = null;
                    continue;
                }
                if (line.startsWith("id:")) {
                    curId = line.substring(3).trim();
                } else if (line.startsWith("data:")) {
                    if (dataBuf.length() > 0) dataBuf.append('\n');
                    dataBuf.append(line.substring(5).trim());
                }
            }
        }
    }

    private void dispatchFrame(String id, String json) {
        if (id != null && !id.isEmpty()) lastEventId = id;
        try {
            NativeStreamEvent ev = BlockCodec.decodeStreamEvent(json);
            if (ev instanceof NativeStreamEvent.Hello h) {
                initialSince = "";
                skipRunId = "";
                if (listener != null) listener.onConnected(h.resume());
            }
            if (listener != null) listener.onEvent(ev);
        } catch (Exception e) {
            Log.w(TAG, "忽略损坏的 SSE 帧: " + e.getMessage());
        }
    }

    private void notifyDisconnected(String reason) {
        if (listener != null && !stopped) listener.onDisconnected(reason);
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static String shortId(String s) {
        return s.length() > 8 ? s.substring(0, 8) : (s.isEmpty() ? "all" : s);
    }
}
