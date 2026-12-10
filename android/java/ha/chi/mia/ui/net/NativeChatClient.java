package ha.chi.mia.ui.net;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.BlockCodec;
import ha.chi.mia.ui.model.NativeSessionPage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/**
 * 原生聊天 HTTP 客户端：拉取 /api/native/session/:id 分页块、安全拉取图片字节与开发期热重载触发。
 * 遇 /__proof 失效或 401/403 自动经 DevBridgeClient 重刷凭据并重试一次。
 */
public final class NativeChatClient {
    private static final String TAG = "hachimia-native-net";
    private static final int DEFAULT_IMAGE_CAP = 12 * 1024 * 1024;

    public record PageResult(boolean ok, NativeSessionPage page, int statusCode, String error) {}

    public record BytesResult(boolean ok, byte[] data, int statusCode, String error) {}

    private NativeChatClient() {}

    public static PageResult fetchSessionPage(Context ctx, String sessionId, String beforeCursor, int blockBudget) {
        if (sessionId == null || sessionId.isEmpty()) {
            return new PageResult(false, null, 400, "会话 ID 为空");
        }
        int clamped = Math.max(20, Math.min(400, blockBudget));
        StringBuilder path = new StringBuilder("/api/native/session/");
        path.append(Uri.encode(sessionId)).append("?limit=").append(clamped);
        if (beforeCursor != null && !beforeCursor.isEmpty()) {
            path.append("&before=").append(Uri.encode(beforeCursor));
        }

        return fetchPagePath(ctx, path.toString());
    }

    /** 按书签 uuid + 字节偏移直达对应原生会话页（旧版 P1 网关若忽略 anchor 会返回最新页，调用方自动降级回溯）。 */
    public static PageResult fetchSessionPageAnchored(
        Context ctx,
        String sessionId,
        String anchorUuid,
        long anchorOff,
        int blockBudget
    ) {
        if (sessionId == null || sessionId.isEmpty()) {
            return new PageResult(false, null, 400, "会话 ID 为空");
        }
        int clamped = Math.max(20, Math.min(400, blockBudget));
        StringBuilder path = new StringBuilder("/api/native/session/");
        path.append(Uri.encode(sessionId)).append("?limit=").append(clamped);
        if (anchorUuid != null && !anchorUuid.isEmpty()) {
            path.append("&anchor=").append(Uri.encode(anchorUuid));
            if (anchorOff >= 0L) path.append("&off=").append(anchorOff);
        }
        return fetchPagePath(ctx, path.toString());
    }

    /** #18：按 nextCursor 向最新方向续读一页（?after=）。 */
    public static PageResult fetchSessionPageAfter(
        Context ctx,
        String sessionId,
        String afterCursor,
        int blockBudget
    ) {
        if (sessionId == null || sessionId.isEmpty() || afterCursor == null || afterCursor.isEmpty()) {
            return new PageResult(false, null, 400, "后向游标为空");
        }
        int clamped = Math.max(20, Math.min(400, blockBudget));
        String path = "/api/native/session/" + Uri.encode(sessionId)
            + "?after=" + Uri.encode(afterCursor)
            + "&limit=" + clamped;
        return fetchPagePath(ctx, path);
    }

    private static PageResult fetchPagePath(Context ctx, String path) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path);
        if (!res.ok()) {
            return new PageResult(false, null, res.statusCode(), res.error());
        }
        try {
            NativeSessionPage page = BlockCodec.decodeSessionPage(res.body());
            return new PageResult(true, page, 200, null);
        } catch (Exception e) {
            Log.w(TAG, "解析 /api/native/session 失败", e);
            return new PageResult(false, null, res.statusCode(), "解析原生会话页失败：" + e.getMessage());
        }
    }

    /** 通过 /api/file?path= 拉取本地图片二进制（遇 401/403 自动重刷桥接凭据一次）。 */
    public static BytesResult fetchLocalImage(Context ctx, String filePath, int maxBytes) {
        if (filePath == null || filePath.isEmpty()) {
            return new BytesResult(false, null, 400, "路径为空");
        }
        String path = "/api/file?path=" + Uri.encode(filePath);
        int cap = maxBytes > 0 ? maxBytes : DEFAULT_IMAGE_CAP;
        if (NativeHostBridge.bridgeOnly() && !NativeHostBridge.hasGatewayCredentials()) {
            String err = DevBridgeClient.refreshAndProve(ctx);
            if (err != null) return new BytesResult(false, null, 0, err);
        }
        BytesResult first = doGetBytes(path, cap);
        if (first.ok()) return first;
        boolean shouldRetry = NativeHostBridge.bridgeOnly()
            && (first.statusCode() == 0 || first.statusCode() == 401 || first.statusCode() == 403);
        if (!shouldRetry) return first;
        String refreshErr = DevBridgeClient.refreshAndProve(ctx);
        if (refreshErr != null) return new BytesResult(false, null, first.statusCode(), refreshErr);
        return doGetBytes(path, cap);
    }

    /** 触发开发期工作区 ui-blocks.js 即时热重载检查（正式包自动返回 403）。 */
    public static boolean triggerDevReload(Context ctx) {
        if (NativeHostBridge.bridgeOnly() && !NativeHostBridge.hasGatewayCredentials()) {
            if (DevBridgeClient.refreshAndProve(ctx) != null) return false;
        }
        HttpURLConnection conn = null;
        try {
            conn = NativeHostBridge.openGateway("POST", "/api/native/reload", new byte[0]);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(5000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
            return conn.getResponseCode() == 200;
        } catch (IOException e) {
            Log.w(TAG, "触发热重载失败: " + e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static BytesResult doGetBytes(String path, int maxBytes) {
        HttpURLConnection conn = null;
        try {
            conn = NativeHostBridge.openGateway("GET", path, null);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(12000);
            int code = conn.getResponseCode();
            if (code != 200) {
                return new BytesResult(false, null, code, "HTTP " + code);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0;
            try (InputStream in = conn.getInputStream()) {
                for (int n; (n = in.read(buf)) > 0; ) {
                    total += n;
                    if (total > maxBytes) {
                        return new BytesResult(false, null, 413, "图片体积超过上限");
                    }
                    out.write(buf, 0, n);
                }
            }
            return new BytesResult(true, out.toByteArray(), 200, null);
        } catch (IOException e) {
            return new BytesResult(false, null, 0, e.getMessage() == null ? "读取失败" : e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
