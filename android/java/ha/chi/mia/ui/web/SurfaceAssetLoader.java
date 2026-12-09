package ha.chi.mia.ui.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.LiveStatusQueries;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads original read-only web assets bundled inside APK assets/app/web/ and assembles
 * the isolated surface HTML, app.js (with disabled chat boot + bridge tail) and boot config script.
 */
final class SurfaceAssetLoader {
    private static final String PREF_SURFACE = "native_surface_ls_v1";
    private static final String WEB_ROOT = "app/web";
    private static final String SURFACE_ROOT = "native-surface";

    private static volatile SoftReference<byte[]> cachedHtml = new SoftReference<>(null);
    private static volatile SoftReference<byte[]> cachedAppJs = new SoftReference<>(null);

    private SurfaceAssetLoader() {}

    static SharedPreferences surfacePrefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_SURFACE, Context.MODE_PRIVATE);
    }

    static byte[] loadSurfaceHtml(Context ctx) throws IOException {
        byte[] hit = cachedHtml.get();
        if (hit != null) return hit;
        String orig = readAssetText(ctx.getAssets(), WEB_ROOT + "/index.html");
        byte[] patched = SurfaceRoutePolicy.patchIndexHtml(orig).getBytes(StandardCharsets.UTF_8);
        cachedHtml = new SoftReference<>(patched);
        return patched;
    }

    static byte[] loadAssembledAppJs(Context ctx) throws IOException {
        byte[] hit = cachedAppJs.get();
        if (hit != null) return hit;
        AssetManager am = ctx.getAssets();
        String[] entries = am.list(WEB_ROOT + "/app");
        if (entries == null || entries.length == 0) {
            throw new IOException("Bundled web/app assets missing");
        }
        Arrays.sort(entries);
        List<String> chunks = new ArrayList<>(entries.length);
        for (String name : entries) {
            if (name != null && name.endsWith(".js")) {
                chunks.add(readAssetText(am, WEB_ROOT + "/app/" + name));
            }
        }
        String tail = readAssetText(am, SURFACE_ROOT + "/surface-bridge-tail.js");
        byte[] bytes = SurfaceRoutePolicy.assembleAppJs(chunks, tail).getBytes(StandardCharsets.UTF_8);
        cachedAppJs = new SoftReference<>(bytes);
        return bytes;
    }

    static byte[] loadSurfaceAsset(Context ctx, String name) throws IOException {
        return readAssetBytes(ctx.getAssets(), SURFACE_ROOT + "/" + name);
    }

    static InputStream openWebAsset(Context ctx, String relativePath) throws IOException {
        return ctx.getAssets().open(WEB_ROOT + "/" + relativePath);
    }

    /** Generates synchronous /surface-boot.js so theme.js, i18n.js & app.js get exact native state before first paint. */
    static byte[] buildBootScript(
        Context ctx,
        NativeTheme theme,
        String mode,
        String page,
        String sub,
        String settingsCat,
        boolean triggerIssue,
        boolean focusProfile,
        String sessionId,
        String cwd,
        LiveStatusModels.LiveSnapshot liveSnapshot,
        int insetL,
        int insetT,
        int insetR,
        int insetB
    ) {
        Map<String, String> prefs = collectInitialLocalStorage(ctx, theme);
        Map<String, Object> boot = new LinkedHashMap<>();
        boot.put("mode", mode);
        boot.put("page", page == null ? "" : page);
        boot.put("sub", sub == null ? "" : sub);
        boot.put("cat", settingsCat == null ? "" : settingsCat);
        boot.put("triggerIssue", triggerIssue);
        boot.put("focusProfile", focusProfile);
        boot.put("sessionId", sessionId == null ? "" : sessionId);
        boot.put("cwd", cwd == null ? "" : cwd);
        boot.put("liveState", LiveStatusQueries.toSurfaceLiveState(liveSnapshot));
        boot.put("sysDark", NativeHostBridge.isUiDark(ctx));
        boot.put("wallColor", NativeHostBridge.wallColor(ctx));
        boot.put("prefs", prefs);
        Map<String, Object> insets = new LinkedHashMap<>();
        float d = theme != null && theme.density > 0f ? theme.density : 1f;
        insets.put("left", Math.round(insetL / d));
        insets.put("top", Math.round(insetT / d));
        insets.put("right", Math.round(insetR / d));
        insets.put("bottom", Math.round(insetB / d));
        boot.put("insets", insets);

        String js = "window.__CC_SURFACE_BOOT=" + JsonWriter.stringify(boot) + ";\n";
        return js.getBytes(StandardCharsets.UTF_8);
    }

    static String encodeThemePref(ThemePrefs tp) {
        return tp == null ? "auto" : tp.encodeWebThemePref();
    }

    static String readUiJsonWithAccent(Context ctx) {
        String saved = surfacePrefs(ctx).getString("cc.ui", "{}");
        Map<String, Object> map = new LinkedHashMap<>();
        try {
            Object parsed = MiniJson.parse(saved);
            if (parsed instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() != null) map.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
        } catch (RuntimeException ignored) { /* fallback to empty ui object */ }
        String accent = NativeHostBridge.readUiPrefs(ctx).get(ThemePrefs.KEY_ACCENT);
        if (accent != null && accent.matches("#[0-9a-fA-F]{6}")) {
            map.put("accent", accent.toLowerCase(java.util.Locale.ROOT));
        }
        return JsonWriter.stringify(map);
    }

    private static Map<String, String> collectInitialLocalStorage(Context ctx, NativeTheme theme) {
        Map<String, String> out = new LinkedHashMap<>();
        SharedPreferences sp = surfacePrefs(ctx);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getKey() != null && e.getValue() instanceof String s) {
                out.put(e.getKey(), s);
            }
        }
        ThemePrefs tp = ThemePrefs.read(ctx);
        out.put("ccapp.theme", encodeThemePref(tp));
        out.put("ccapp.uifont", tp.uifont);
        out.put("ccapp.readfont", tp.readfont);
        out.put("ccapp.fs", tp.fs);
        out.put("cc.ui", readUiJsonWithAccent(ctx));
        String langPref = NativeHostBridge.readUiPrefs(ctx).get("lang");
        if (langPref != null && !langPref.isEmpty()) {
            out.put("ccapp.lang", langPref);
        }
        return out;
    }

    static String readAssetText(AssetManager am, String path) throws IOException {
        return new String(readAssetBytes(am, path), StandardCharsets.UTF_8);
    }

    private static byte[] readAssetBytes(AssetManager am, String path) throws IOException {
        try (InputStream in = am.open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
