package ha.chi.mia.ui.net;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import ha.chi.mia.ui.model.DrawerCodec;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.MiniJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P2 左栏抽屉网络客户端（全文搜索、置顶/改名/杂项/删除、回收站恢复与清空、书签读写）。
 * 零 Android View 依赖。
 */
public final class NativeDrawerClient {
    private static final String TAG = "hachimia-native-drawer";

    public record SearchResult(boolean ok, DrawerModels.SearchResultPage page, String error) {}

    public record TrashResult(boolean ok, DrawerModels.TrashPage page, String error) {}

    public record BookmarksResult(boolean ok, List<DrawerModels.BookmarkItem> items, String error) {}

    public record AddBookmarkResult(boolean ok, DrawerModels.BookmarkItem item, int statusCode, String error) {}

    public record OpResult(boolean ok, String error) {}

    private NativeDrawerClient() {}

    public static SearchResult searchSessions(Context ctx, String query) {
        String q = query == null ? "" : query.trim();
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/sessions/search?q=" + Uri.encode(q));
        if (!res.ok()) return new SearchResult(false, null, res.error());
        try {
            return new SearchResult(true, DrawerCodec.parseSearchResults(res.body()), "");
        } catch (Exception e) {
            Log.w(TAG, "解析搜索结果失败", e);
            return new SearchResult(false, null, "解析搜索结果失败：" + e.getMessage());
        }
    }

    public static OpResult pinSession(Context ctx, String sessionId, boolean pin) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/pin", Map.of("pin", pin), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult renameSession(Context ctx, String sessionId, String title) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/rename", Map.of("title", title == null ? "" : title.trim()), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult setMiscSession(Context ctx, String sessionId, boolean misc) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/misc", Map.of("misc", misc), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult trashSession(Context ctx, String sessionId) {
        DevBridgeClient.FetchResult res = DevBridgeClient.deleteWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId));
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult trashSessionsBatch(Context ctx, List<String> ids) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/sessions/trash", Map.of("ids", ids == null ? List.of() : ids), 12000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static TrashResult fetchTrash(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/trash");
        if (!res.ok()) return new TrashResult(false, null, res.error());
        try {
            return new TrashResult(true, DrawerCodec.parseTrashPage(res.body()), "");
        } catch (Exception e) {
            return new TrashResult(false, null, "解析回收站失败：" + e.getMessage());
        }
    }

    public static OpResult restoreTrash(Context ctx, List<String> ids) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/trash/restore", Map.of("ids", ids == null ? List.of() : ids), 10000);
        if (!res.ok()) return new OpResult(false, res.error());
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(res.body()));
            List<Object> failed = MiniJson.asArr(m.get("failed"));
            if (!failed.isEmpty()) {
                Map<String, Object> f0 = MiniJson.asObj(failed.get(0));
                String code = MiniJson.str(f0, "error", "恢复失败");
                return new OpResult(false, mapRestoreError(code));
            }
            return new OpResult(true, "");
        } catch (Exception e) {
            return new OpResult(true, "");
        }
    }

    public static OpResult purgeTrash(Context ctx, List<String> ids, boolean all) {
        Map<String, Object> body = all ? Map.of("all", true) : Map.of("ids", ids == null ? List.of() : ids);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/trash/purge", body, 15000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static BookmarksResult fetchBookmarks(Context ctx, String sessionIdOrNull) {
        String path = (sessionIdOrNull != null && !sessionIdOrNull.isEmpty())
            ? "/api/bookmarks?session=" + Uri.encode(sessionIdOrNull)
            : "/api/bookmarks";
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path);
        if (!res.ok()) return new BookmarksResult(false, List.of(), res.error());
        try {
            return new BookmarksResult(true, DrawerCodec.parseBookmarks(res.body()), "");
        } catch (Exception e) {
            return new BookmarksResult(false, List.of(), "解析书签失败：" + e.getMessage());
        }
    }

    public static AddBookmarkResult addBookmark(
        Context ctx,
        String sessionId,
        String uuid,
        String head,
        String role,
        int para,
        String excerpt
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("session", sessionId == null ? "" : sessionId);
        if (uuid != null && !uuid.isEmpty()) body.put("uuid", uuid);
        if (head != null && !head.isEmpty()) body.put("head", head);
        body.put("role", "user".equals(role) ? "user" : "assistant");
        body.put("para", Math.max(0, para));
        body.put("excerpt", excerpt == null ? "" : excerpt);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/bookmarks", body, 10000);
        if (!res.ok()) {
            return new AddBookmarkResult(false, null, res.statusCode(), res.error());
        }
        try {
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(res.body()));
            Map<String, Object> it = MiniJson.asObj(root.get("item"));
            DrawerModels.BookmarkItem bm = new DrawerModels.BookmarkItem(
                MiniJson.str(it, "id", ""),
                MiniJson.str(it, "sid", sessionId),
                "",
                MiniJson.str(it, "uuid", uuid),
                MiniJson.numLong(it, "off", -1L),
                MiniJson.numInt(it, "para", para),
                MiniJson.str(it, "role", role),
                MiniJson.str(it, "excerpt", excerpt),
                MiniJson.numLong(it, "at", System.currentTimeMillis())
            );
            return new AddBookmarkResult(true, bm, res.statusCode(), "");
        } catch (Exception e) {
            return new AddBookmarkResult(false, null, res.statusCode(), e.getMessage());
        }
    }

    public static OpResult deleteBookmarks(Context ctx, List<String> ids) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/bookmarks/del", Map.of("ids", ids == null ? List.of() : ids), 10000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    private static String mapRestoreError(String err) {
        return switch (err == null ? "" : err) {
            case "exists" -> "同名会话已存在";
            case "purge_pending" -> "正在彻底删除中，不能恢复";
            case "busy" -> "这个会话正在生成中";
            case "not_found" -> "回收站里没有这个会话";
            default -> err == null ? "恢复失败" : err;
        };
    }
}
