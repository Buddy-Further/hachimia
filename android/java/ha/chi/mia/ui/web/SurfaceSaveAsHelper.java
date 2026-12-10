package ha.chi.mia.ui.web;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * Handles SAF ACTION_CREATE_DOCUMENT ("Save As") from isolated surface pages (Session ZIP / Usage CSV / Usage PNG / files).
 * Streams directly via NativeHostBridge.openGateway (no 64MB SurfaceGatewayClient cap) or decodes data: URLs.
 */
public final class SurfaceSaveAsHelper {
    public static final int REQ_SURFACE_SAVE_AS = 1801;
    private static final int COPY_BUF_BYTES = 32 * 1024;
    private static volatile Handler uiHandler;

    private static Handler ui() {
        Handler h = uiHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            uiHandler = h;
        }
        return h;
    }

    private record PendingSave(String sourcePath, String displayName, String mime, BiConsumer<Boolean, String> onResult) {}

    private static PendingSave pending;
    private static WeakReference<Activity> pendingOwner;
    private static final String PREF_NAME = "hachimia_native_ui";
    private static final String KEY_SURF_SAVE_SRC = "pending_surf_save_src";
    private static final String KEY_SURF_SAVE_NAME = "pending_surf_save_name";
    private static final String KEY_SURF_SAVE_MIME = "pending_surf_save_mime";

    private SurfaceSaveAsHelper() {}

    public static void startSaveAs(Activity act, String path, String name, String mime) {
        startSaveAs(act, path, name, mime, null);
    }

    public static String normalizeSourcePath(String path) {
        if (path == null || path.trim().isEmpty()) return "";
        return path.startsWith("/") ? path : path.trim();
    }

    public static void startSaveAs(Activity act, String path, String name, String mime, BiConsumer<Boolean, String> onResult) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        String src = normalizeSourcePath(path);
        if (src.isEmpty()) {
            notifySaveResult(act, onResult, false, "missing", NativeTheme.f("保存失败：{0}", "missing"), Toast.LENGTH_LONG);
            return;
        }
        Activity owner = pendingOwner == null ? null : pendingOwner.get();
        if (pending != null && owner != null && !owner.isDestroyed()) {
            notifySaveResult(act, onResult, false, "busy", NativeTheme.t("正在保存，请稍后再试。"), Toast.LENGTH_SHORT);
            return;
        }
        String safeMime = resolveMime(src, mime);
        String safeName = resolveFileName(src, name, safeMime);
        pending = new PendingSave(src, safeName, safeMime, onResult);
        pendingOwner = new WeakReference<>(act);
        persistPending(act, src, safeName, safeMime);
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(safeMime)
            .putExtra(Intent.EXTRA_TITLE, safeName);
        try {
            act.startActivityForResult(intent, REQ_SURFACE_SAVE_AS);
        } catch (RuntimeException e) {
            pending = null;
            pendingOwner = null;
            clearPersisted(act);
            String code = e.getMessage() == null || e.getMessage().isEmpty() ? "nopicker" : e.getMessage();
            notifySaveResult(act, onResult, false, code, NativeTheme.f("保存失败：{0}", code), Toast.LENGTH_LONG);
        }
    }

    public static boolean onActivityResult(Activity act, int req, int res, Intent data) {
        if (req != REQ_SURFACE_SAVE_AS) return false;
        PendingSave task = pending;
        pending = null;
        pendingOwner = null;
        if (task == null && act != null) task = consumePersisted(act);
        else if (act != null) clearPersisted(act);
        if (act == null || res != Activity.RESULT_OK || data == null || data.getData() == null || task == null) {
            if (act != null && res == Activity.RESULT_OK && data != null && data.getData() != null && task == null) {
                deleteIfEmpty(act.getContentResolver(), data.getData());
                Toast.makeText(act, NativeTheme.t("导出状态已丢失，请重新保存"), Toast.LENGTH_LONG).show();
            } else if (task != null && task.onResult() != null) {
                task.onResult().accept(false, "cancel");
            }
            return true;
        }
        final Uri dstUri = data.getData();
        final Context appCtx = act.getApplicationContext();
        final PendingSave finalTask = task;
        Thread worker = new Thread(() -> runSave(appCtx, dstUri, finalTask), "surface-save-as");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private static void runSave(Context appCtx, Uri dstUri, PendingSave task) {
        ContentResolver cr = appCtx.getContentResolver();
        boolean startedEmpty = querySize(cr, dstUri) == 0L;
        try {
            if (task.sourcePath().startsWith("data:")) {
                writeDataUrl(appCtx, dstUri, task.sourcePath());
            } else {
                streamGatewayFile(appCtx, dstUri, task.sourcePath());
            }
            ui().post(() -> notifySaveResult(appCtx, task.onResult(), true, task.displayName(),
                NativeTheme.f("已保存「{0}」", task.displayName()), Toast.LENGTH_LONG));
        } catch (Exception e) {
            cleanupFailedDestination(cr, dstUri, startedEmpty);
            String msg = e.getMessage() == null || e.getMessage().isEmpty() ? "error" : e.getMessage();
            ui().post(() -> notifySaveResult(appCtx, task.onResult(), false, msg,
                NativeTheme.f("保存失败：{0}", msg), Toast.LENGTH_LONG));
        }
    }

    private static void notifySaveResult(
        Context ctx, BiConsumer<Boolean, String> onResult, boolean ok, String detail, String toastMsg, int dur
    ) {
        if (onResult != null) onResult.accept(ok, detail);
        else Toast.makeText(ctx, toastMsg, dur).show();
    }

    private static void writeDataUrl(Context appCtx, Uri dstUri, String dataUrl) throws IOException {
        int comma = dataUrl.indexOf(',');
        if (comma < 5) throw new IOException("invalid data url");
        String meta = dataUrl.substring(5, comma);
        String payload = dataUrl.substring(comma + 1);
        byte[] bytes;
        if (meta.toLowerCase(Locale.ROOT).endsWith(";base64")) {
            try {
                bytes = Base64.decode(payload, Base64.DEFAULT);
            } catch (IllegalArgumentException bad) {
                throw new IOException("invalid base64 data", bad);
            }
        } else {
            bytes = URLDecoder.decode(payload, StandardCharsets.UTF_8.name()).getBytes(StandardCharsets.UTF_8);
        }
        try (OutputStream out = appCtx.getContentResolver().openOutputStream(dstUri, "w")) {
            if (out == null) throw new IOException(NativeTheme.t("openOutputStream 返回 null"));
            out.write(bytes);
            out.flush();
        }
    }

    private static void streamGatewayFile(Context appCtx, Uri dstUri, String sourcePath) throws IOException {
        if (NativeHostBridge.bridgeOnly() && !NativeHostBridge.hasProvedGatewayCredentials()) {
            String err = DevBridgeClient.refreshAndProve(appCtx);
            if (err != null) throw new IOException(err);
        }
        String apiPath = "/api/file?path=" + Uri.encode(sourcePath) + "&download=1";
        HttpURLConnection conn = openDownloadConn(apiPath);
        try {
            int code = conn.getResponseCode();
            if ((code == 401 || code == 403) && NativeHostBridge.bridgeOnly()) {
                conn.disconnect();
                String refreshErr = DevBridgeClient.refreshAndProve(appCtx);
                if (refreshErr != null) throw new IOException(refreshErr);
                conn = openDownloadConn(apiPath);
                code = conn.getResponseCode();
            }
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream();
                 OutputStream out = appCtx.getContentResolver().openOutputStream(dstUri, "w")) {
                if (out == null) throw new IOException(NativeTheme.t("openOutputStream 返回 null"));
                byte[] buf = new byte[COPY_BUF_BYTES];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openDownloadConn(String apiPath) throws IOException {
        HttpURLConnection conn = NativeHostBridge.openGateway("GET", apiPath, null);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(60_000);
        conn.setUseCaches(false);
        return conn;
    }

    private static String resolveMime(String src, String mime) {
        if (mime != null && !mime.trim().isEmpty()) return mime.trim();
        if (src.startsWith("data:")) {
            int comma = src.indexOf(',');
            if (comma > 5) {
                String meta = src.substring(5, comma);
                int semi = meta.indexOf(';');
                String parsed = (semi >= 0 ? meta.substring(0, semi) : meta).trim();
                if (!parsed.isEmpty()) return parsed;
            }
        }
        return "application/octet-stream";
    }

    public static String resolveFileName(String src, String name, String mime) {
        if (name != null && !name.trim().isEmpty()) return name.trim();
        String raw = src == null ? "" : src.trim();
        if (raw.isEmpty()) return "export.bin";
        if (raw.startsWith("data:")) {
            if ("image/png".equalsIgnoreCase(mime)) return "export.png";
            if ("text/csv".equalsIgnoreCase(mime)) return "export.csv";
            if ("application/zip".equalsIgnoreCase(mime)) return "export.zip";
            return "export.bin";
        }
        String clean = raw;
        if (isUrlLike(raw)) {
            int q = clean.indexOf('?');
            if (q >= 0) clean = clean.substring(0, q);
            int h = clean.indexOf('#');
            if (h >= 0) clean = clean.substring(0, h);
        }
        while (clean.length() > 1 && clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        int slash = clean.lastIndexOf('/');
        String base = slash >= 0 && slash + 1 < clean.length() ? clean.substring(slash + 1) : clean;
        return base.isEmpty() ? "export.bin" : base;
    }

    @FunctionalInterface
    public interface SizeQuery { long size() throws Exception; }

    @FunctionalInterface
    public interface DeleteAction { boolean delete() throws Exception; }

    public static long querySize(ContentResolver cr, Uri uri) {
        if (cr == null || uri == null) return -1L;
        try (Cursor c = cr.query(uri, new String[] { OpenableColumns.SIZE }, null, null, null)) {
            if (c == null || !c.moveToFirst()) return -1L;
            int idx = c.getColumnIndex(OpenableColumns.SIZE);
            return (idx < 0 || c.isNull(idx)) ? -1L : c.getLong(idx);
        } catch (Exception | LinkageError ignored) {
            /* 查询目标文档大小失败时返回 -1L，保守不删 */
            return -1L;
        }
    }

    public static boolean deleteIfEmptyCore(SizeQuery query, DeleteAction action) {
        if (query == null || action == null) return false;
        try {
            return query.size() == 0L && action.delete();
        } catch (Exception | LinkageError ignored) {
            /* 仅在明确查得 size==0 时安全删除空占位文档，查询异常或桩环境保守不删 */
            return false;
        }
    }

    public static boolean deleteIfEmpty(ContentResolver cr, Uri uri) {
        if (cr == null || uri == null) return false;
        return deleteIfEmptyCore(() -> querySize(cr, uri), () -> DocumentsContract.deleteDocument(cr, uri));
    }

    public static boolean cleanupFailedDestinationCore(boolean startedEmpty, SizeQuery query, DeleteAction action) {
        if (action == null) return false;
        if (startedEmpty) {
            try { return action.delete(); }
            catch (Exception | LinkageError ignored) { /* 清理新建失败半文件异常时保守忽略 */ return false; }
        }
        return deleteIfEmptyCore(query, action);
    }

    public static boolean cleanupFailedDestination(ContentResolver cr, Uri uri, boolean startedEmpty) {
        if (cr == null || uri == null) return false;
        return cleanupFailedDestinationCore(startedEmpty, () -> querySize(cr, uri), () -> DocumentsContract.deleteDocument(cr, uri));
    }

    public static void persistPendingToPrefs(SharedPreferences sp, String src, String name, String mime) {
        if (sp == null) return;
        if (src == null || src.length() > 32768) {
            clearPersistedPrefs(sp);
            return;
        }
        try {
            sp.edit().putString(KEY_SURF_SAVE_SRC, src)
                .putString(KEY_SURF_SAVE_NAME, name)
                .putString(KEY_SURF_SAVE_MIME, mime)
                .commit();
        } catch (RuntimeException ignored) { /* 忽略测试环境存储异常 */ }
    }

    private static void persistPending(Context ctx, String src, String name, String mime) {
        if (ctx == null) return;
        try {
            persistPendingToPrefs(ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE), src, name, mime);
        } catch (RuntimeException ignored) { /* 忽略测试环境存储异常 */ }
    }

    private static PendingSave consumePersisted(Context ctx) {
        try {
            var sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String src = sp.getString(KEY_SURF_SAVE_SRC, "");
            String name = sp.getString(KEY_SURF_SAVE_NAME, "");
            String mime = sp.getString(KEY_SURF_SAVE_MIME, "");
            clearPersistedPrefs(sp);
            if (src != null && !src.isEmpty()) return new PendingSave(src, name == null ? "" : name, mime == null ? "" : mime, null);
        } catch (RuntimeException ignored) { /* 忽略测试环境存储异常 */ }
        return null;
    }

    private static void clearPersisted(Context ctx) {
        try {
            clearPersistedPrefs(ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE));
        } catch (RuntimeException ignored) { /* 忽略测试环境存储异常 */ }
    }

    private static void clearPersistedPrefs(SharedPreferences sp) {
        try {
            sp.edit().remove(KEY_SURF_SAVE_SRC).remove(KEY_SURF_SAVE_NAME).remove(KEY_SURF_SAVE_MIME).commit();
        } catch (RuntimeException ignored) { /* 忽略测试环境存储异常 */ }
    }

    private static boolean isUrlLike(String raw) {
        if (raw.startsWith("/api/")) return true;
        int sep = raw.indexOf("://");
        if (sep <= 0) return false;
        for (int i = 0; i < sep; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (i > 0 && ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.'));
            if (!ok) return false;
        }
        return true;
    }
}
