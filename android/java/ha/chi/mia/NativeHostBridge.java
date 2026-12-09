package ha.chi.mia;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebResourceResponse;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 根包薄门面（护栏 1）：向 ha.chi.mia.ui.* 子包暴露最小、稳定的宿主能力，
 * 避免将遗留 package-private 底层类（Env / Fold / Tr / Share / Notify / Camera / BrowserPane）大面积改成 public。
 */
public final class NativeHostBridge {
    private NativeHostBridge() {}

    public interface FoldHandle {
        void start();
        void stop();
    }

    public interface FoldListener {
        void onFoldChanged(List<Rect> bounds);
    }

    // ── 编译期配置（AppConfig） ──

    public static String appPkg() { return AppConfig.APP_PKG; }
    public static String mainPkg() { return AppConfig.MAIN_PKG; }
    public static boolean bridgeOnly() { return AppConfig.BRIDGE_ONLY; }
    public static boolean withDevBridge() { return AppConfig.WITH_DEV_BRIDGE; }
    public static String appLabel() { return AppConfig.APP_LABEL; }

    // ── 网关与桥接（Env） ──

    private static final Object BRIDGE_PROOF_LOCK = new Object();
    private static volatile long bridgeCredGen = 0L;
    private static volatile long bridgeProvedGen = -1L;
    public static final int MAX_GATEWAY_UPLOAD_BYTES = 32 << 20;
    public static final int MAX_UPLOAD_RESPONSE_BYTES = 256 << 10;

    public static String gatewayHost() { return Env.host(); }
    public static int gatewayPort() { return Env.port(); }
    public static boolean hasGatewayCredentials() { return !Env.token().isEmpty() && !Env.spawnKey().isEmpty(); }
    public static boolean hasProvedGatewayCredentials() {
        if (!AppConfig.BRIDGE_ONLY) return hasGatewayCredentials();
        synchronized (BRIDGE_PROOF_LOCK) {
            return hasGatewayCredentials() && bridgeCredGen > 0L && bridgeProvedGen == bridgeCredGen;
        }
    }
    public static String bridgeWorkspaceDir() { return Env.bridgeWorkspaceDir(); }

    public static void applyBridge(String host, int port, String token, String spawnKey, String workspaceDir) {
        synchronized (BRIDGE_PROOF_LOCK) {
            bridgeProvedGen = -1L;
            bridgeCredGen++;
            Env.applyBridge(host, port, token, spawnKey, workspaceDir);
        }
    }

    public static void clearBridge() {
        synchronized (BRIDGE_PROOF_LOCK) {
            bridgeProvedGen = -1L;
            bridgeCredGen++;
            Env.clearBridge();
        }
    }

    public static void resetGatewayBoot() {
        synchronized (BRIDGE_PROOF_LOCK) {
            bridgeProvedGen = -1L;
        }
        Env.resetBoot();
    }

    public static boolean proveGateway(boolean force) {
        final long gen;
        synchronized (BRIDGE_PROOF_LOCK) {
            gen = bridgeCredGen;
        }
        boolean ok = Env.proveGateway(force);
        synchronized (BRIDGE_PROOF_LOCK) {
            if (gen == bridgeCredGen) {
                bridgeProvedGen = ok ? gen : -1L;
            }
        }
        return ok;
    }

    public static HttpURLConnection openGateway(String method, String path, byte[] body) throws IOException {
        return Env.gateway(method, path, body);
    }

    public static WebResourceResponse fetchStatic(String pathAndQuery) {
        return Env.fetchStatic(pathAndQuery);
    }

    public static String workspacePath(Context ctx) {
        if (AppConfig.BRIDGE_ONLY) return Env.bridgeWorkspaceDir();
        return new Env(ctx).workspace().getPath();
    }

    public static Bundle callDevBridge(Context ctx, String method) {
        Uri uri = Uri.parse("content://" + AppConfig.MAIN_PKG + ".devbridge");
        return ctx.getContentResolver().call(uri, method, null, null);
    }

    // ── 多语言（Tr） ──

    public static void initTr(Context ctx) { Tr.init(ctx); }
    public static void setLang(String code) { Tr.set(code); }
    public static String t(String zh) { return Tr.t(zh); }
    public static String f(String zh, Object... args) { return Tr.f(zh, args); }
    public static String lang() { return Tr.lang(); }

    // ── 折叠屏折痕（Fold） ──

    public static FoldHandle attachFold(Activity act, FoldListener listener) {
        final Fold fold = new Fold(act, f -> {
            if (listener == null) return;
            List<Rect> rects = new ArrayList<>();
            if (f != null && f.feats != null) {
                for (Fold.Feat feat : f.feats) {
                    if (feat != null && feat.r != null) rects.add(new Rect(feat.r));
                }
            }
            listener.onFoldChanged(Collections.unmodifiableList(rects));
        });
        return new FoldHandle() {
            @Override public void start() { fold.start(); }
            @Override public void stop() { fold.stop(); }
        };
    }

    // ── 分享、拍照、通知、主题与安全守卫（Share / Camera / Notify / BrowserPane / MainActivity） ──

    public static Uri shareUriFor(Context ctx, File file) throws IOException {
        return Share.uriFor(ctx, file);
    }

    public static File newCameraFile(Context ctx) throws Exception {
        return Camera.newFile(ctx);
    }

    public static Intent cameraIntent(Context ctx, File file) throws Exception {
        return Camera.intent(ctx, file);
    }

    public static boolean shrinkCameraFile(File file) {
        return Camera.shrink(file);
    }

    public static void notifyForeground(Context ctx) {
        Notify.get(ctx).onForeground();
    }

    public static void notifyBackground(Context ctx) {
        Notify.get(ctx).onBackground();
    }

    public static boolean isUiDark(Context ctx) {
        return BrowserPane.night(ctx);
    }

    public static String wallColor(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 31) return "";
        try {
            int id = ctx.getResources().getIdentifier("system_accent1_500", "color", "android");
            if (id == 0) return "";
            int color = ctx.getResources().getColor(id, ctx.getTheme()) & 0xffffff;
            return String.format(Locale.ROOT, "#%06x", color);
        } catch (Exception ignored) {
            /* 回退空串，由 OklchMonet 使用默认种子色 */
            return "";
        }
    }

    public static int drawableId(Context ctx, String name) {
        if (name == null || name.isEmpty()) return 0;
        return switch (name) {
            case "ic_menu" -> R.drawable.ic_menu;
            case "ic_sidebar_close" -> R.drawable.ic_sidebar_close;
            case "ic_plus" -> R.drawable.ic_plus;
            case "ic_more_horiz" -> R.drawable.ic_more_horiz;
            case "ic_search" -> R.drawable.ic_search;
            case "ic_chev_down" -> R.drawable.ic_chev_down;
            case "ic_chev_up" -> R.drawable.ic_chev_up;
            case "ic_chev_left" -> R.drawable.ic_chev_left;
            case "ic_chev_right" -> R.drawable.ic_chev_right;
            case "ic_crosshair" -> R.drawable.ic_crosshair;
            case "ic_pin" -> R.drawable.ic_pin;
            case "ic_bolt" -> R.drawable.ic_bolt;
            case "ic_bolt_solid" -> R.drawable.ic_bolt_solid;
            case "ic_puzzle" -> R.drawable.ic_puzzle;
            case "ic_term" -> R.drawable.ic_term;
            case "ic_palette" -> R.drawable.ic_palette;
            case "ic_settings" -> R.drawable.ic_settings;
            case "ic_swap" -> R.drawable.ic_swap;
            case "ic_logout" -> R.drawable.ic_logout;
            case "ic_usage" -> R.drawable.ic_usage;
            case "ic_help" -> R.drawable.ic_help;
            case "ic_changelog" -> R.drawable.ic_changelog;
            case "ic_customize" -> R.drawable.ic_customize;
            case "ic_clip" -> R.drawable.ic_clip;
            case "ic_open_in_new" -> R.drawable.ic_open_in_new;
            case "ic_send" -> R.drawable.ic_send;
            case "ic_stop" -> R.drawable.ic_stop;
            case "ic_stop_solid" -> R.drawable.ic_stop_solid;
            case "ic_file" -> R.drawable.ic_file;
            case "ic_paperclip" -> R.drawable.ic_paperclip;
            case "ic_camera" -> R.drawable.ic_camera;
            case "ic_shot" -> R.drawable.ic_shot;
            case "ic_folder" -> R.drawable.ic_folder;
            case "ic_sliders" -> R.drawable.ic_sliders;
            case "ic_copy" -> R.drawable.ic_copy;
            case "ic_share" -> R.drawable.ic_share;
            case "ic_resend" -> R.drawable.ic_resend;
            case "ic_arrow_down" -> R.drawable.ic_arrow_down;
            case "ic_arrow_up" -> R.drawable.ic_arrow_up;
            case "ic_file_plus" -> R.drawable.ic_file_plus;
            case "ic_folder_plus" -> R.drawable.ic_folder_plus;
            case "ic_git_branch" -> R.drawable.ic_git_branch;
            case "ic_term_text" -> R.drawable.ic_term_text;
            case "ic_archive" -> R.drawable.ic_archive;
            case "ic_media_video" -> R.drawable.ic_media_video;
            case "ic_media_audio" -> R.drawable.ic_media_audio;
            case "ic_bookmark" -> R.drawable.ic_bookmark;
            case "ic_bookmark_filled" -> R.drawable.ic_bookmark_filled;
            case "ic_select" -> R.drawable.ic_select;
            case "ic_trash" -> R.drawable.ic_trash;
            case "ic_refresh" -> R.drawable.ic_refresh;
            case "ic_close" -> R.drawable.ic_close;
            case "ic_download" -> R.drawable.ic_download;
            case "ic_check" -> R.drawable.ic_check;
            case "ic_warn" -> R.drawable.ic_warn;
            case "ic_tool_read" -> R.drawable.ic_tool_read;
            case "ic_tool_img" -> R.drawable.ic_tool_img;
            case "ic_tool_edit" -> R.drawable.ic_tool_edit;
            case "ic_tool_shell" -> R.drawable.ic_tool_shell;
            case "ic_tool_search" -> R.drawable.ic_tool_search;
            case "ic_tool_web" -> R.drawable.ic_tool_web;
            case "ic_tool_agent" -> R.drawable.ic_tool_agent;
            case "ic_tool_msg" -> R.drawable.ic_tool_msg;
            case "ic_tool_list" -> R.drawable.ic_tool_list;
            case "ic_tool_clock" -> R.drawable.ic_tool_clock;
            case "ic_tool_ask" -> R.drawable.ic_tool_ask;
            case "ic_hourglass" -> R.drawable.ic_hourglass;
            case "ic_stopwatch" -> R.drawable.ic_stopwatch;
            case "ic_plug" -> R.drawable.ic_plug;
            case "ic_sessions" -> R.drawable.ic_sessions;
            case "ic_half" -> R.drawable.ic_half;
            case "ic_ring" -> R.drawable.ic_ring;
            case "ic_compact" -> R.drawable.ic_compact;
            case "ic_goal" -> R.drawable.ic_goal;
            case "ic_learn" -> R.drawable.ic_learn;
            case "ic_pause" -> R.drawable.ic_pause;
            default -> 0;
        };
    }

    public static Map<String, String> readUiPrefs(Context ctx) {
        if (ctx == null) return Collections.emptyMap();
        Map<String, ?> raw = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getAll();
        if (raw == null || raw.isEmpty()) return Collections.emptyMap();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : raw.entrySet()) {
            if (e.getKey() != null && e.getValue() instanceof String s) {
                out.put(e.getKey(), s);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public static void writeUiPref(Context ctx, String key, String value) {
        if (ctx == null || key == null || key.isEmpty()) return;
        android.content.SharedPreferences.Editor ed =
            ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit();
        if (value == null) ed.remove(key);
        else ed.putString(key, value);
        ed.apply();
    }

    public static void applySystemBars(Activity act, boolean dark) {
        if (act instanceof MainActivity ma) ma.applyBars(dark);
    }

    public static String armPrivShot(int delaySec) {
        try {
            return Priv.armShot(delaySec);
        } catch (Exception e) {
            return "";
        }
    }

    public static Intent pickFilesIntent(boolean multiple) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        return i;
    }

    public static Uri[] extractPickedUris(Context ctx, int resultCode, Intent data) {
        return MainActivity.chooserResult(ctx, resultCode, data);
    }

    public static String readContentDisplayName(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return "upload.bin";
        try (android.database.Cursor c = ctx.getContentResolver().query(
            uri, new String[] { android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) { /* 退回路径段 */ }
        String seg = uri.getLastPathSegment();
        if (seg != null && !seg.trim().isEmpty()) {
            int slash = seg.lastIndexOf('/');
            return slash >= 0 && slash + 1 < seg.length() ? seg.substring(slash + 1) : seg;
        }
        return "upload.bin";
    }

    public static byte[] readContentBytes(Context ctx, Uri uri, int maxBytes) throws IOException {
        if (ctx == null || uri == null) throw new IOException("empty uri");
        int cap = maxBytes > 0 ? maxBytes : (32 << 20);
        try (java.io.InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取所选文件");
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > cap) throw new IOException("文件超过桥接直传上限（" + (cap >> 20) + " MB）");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** 截获当前应用窗口画面并缩放到长边 <= 1600 的 PNG 字节（供无 priv 桥接模式截屏兜底）。 */
    public static byte[] captureWindowPngBytes(Activity act) {
        if (act == null || act.getWindow() == null) return null;
        android.view.View decor = act.getWindow().getDecorView();
        int w = decor.getWidth(), h = decor.getHeight();
        if (w <= 0 || h <= 0) return null;
        float scale = Math.min(1f, 1600f / Math.max(w, h));
        int bw = Math.max(1, Math.round(w * scale));
        int bh = Math.max(1, Math.round(h * scale));
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
        try {
            android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
            cv.scale(scale, scale);
            decor.draw(cv);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            if (!bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, out)) return null;
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            bmp.recycle();
        }
    }

    public static boolean isGatewayUrl(String url) {
        return MainActivity.isGatewayUrl(url);
    }

    public static void guardServiceWorkers() {
        MainActivity.guardServiceWorkers();
    }

    /** 桥接模式下不直写 0700 workspace，改经 POST /api/upload 上传到主力网关（文件与回执均做硬字节上限防护，B3-06） */
    public static String uploadFileViaGateway(File file) throws IOException {
        if (file == null || !file.isFile()) return null;
        if (file.length() > MAX_GATEWAY_UPLOAD_BYTES) {
            throw new IOException("文件超过桥接直传上限（" + (MAX_GATEWAY_UPLOAD_BYTES >> 20) + " MB）");
        }
        byte[] body = readFileBytesBounded(file, MAX_GATEWAY_UPLOAD_BYTES);
        String encoded = Uri.encode(file.getName());
        HttpURLConnection conn = Env.gateway("POST", "/api/upload?name=" + encoded, body);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(body.length);
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        try {
            try (java.io.OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            if (conn.getResponseCode() != 200) return null;
            byte[] respBytes = readStreamBounded(conn.getInputStream(), MAX_UPLOAD_RESPONSE_BYTES, "上传回执超过大小上限");
            org.json.JSONObject jo = new org.json.JSONObject(new String(respBytes, java.nio.charset.StandardCharsets.UTF_8));
            String p = jo.optString("path", "");
            return p.isEmpty() ? null : p;
        } catch (org.json.JSONException e) {
            throw new IOException("upload response parse failed", e);
        } finally {
            conn.disconnect();
        }
    }

    public static byte[] readFileBytesBounded(File file, int maxBytes) throws IOException {
        int cap = maxBytes > 0 ? maxBytes : MAX_GATEWAY_UPLOAD_BYTES;
        if (file == null || !file.isFile()) throw new IOException("empty file");
        if (file.length() > cap) {
            throw new IOException("文件超过上传上限（" + cap + " 字节）");
        }
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            return readStreamBounded(in, cap, "文件超过上传上限（" + cap + " 字节）");
        }
    }

    private static byte[] readStreamBounded(java.io.InputStream in, int maxBytes, String errMsg) throws IOException {
        if (in == null) return new byte[0];
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int total = 0;
        try (java.io.InputStream s = in) {
            for (int n; (n = s.read(buf)) > 0; ) {
                total += n;
                if (total > maxBytes) throw new IOException(errMsg);
                bo.write(buf, 0, n);
            }
        }
        return bo.toByteArray();
    }
}
