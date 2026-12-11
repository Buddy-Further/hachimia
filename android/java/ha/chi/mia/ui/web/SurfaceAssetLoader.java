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
import ha.chi.mia.ui.theme.UserFontStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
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
public final class SurfaceAssetLoader {
    private static final String PREF_SURFACE = "native_surface_ls_v1";
    private static final String PREF_SURFACE_DRAFTS = "native_surface_drafts_v1";
    private static final int MAX_STORED_DRAFTS = 16;
    private static final String WEB_ROOT = "app/web";
    private static final String SURFACE_ROOT = "native-surface";

    private static volatile SoftReference<byte[]> cachedHtml = new SoftReference<>(null);
    private static volatile SoftReference<byte[]> cachedAppJs = new SoftReference<>(null);

    private SurfaceAssetLoader() {}

    public static void prewarmAsync(Context ctx) {
        SurfaceLocalAssets.prewarmAsync(ctx);
    }

    public static void clearCache() {
        cachedHtml = new SoftReference<>(null);
        cachedAppJs = new SoftReference<>(null);
        SurfaceLocalAssets.clearCache();
    }

    public static SharedPreferences surfacePrefs(Context ctx) {
        Context app = ctx.getApplicationContext();
        return (app != null ? app : ctx).getSharedPreferences(PREF_SURFACE, Context.MODE_PRIVATE);
    }

    static SharedPreferences surfaceDraftPrefs(Context ctx) {
        Context app = ctx.getApplicationContext();
        return (app != null ? app : ctx).getSharedPreferences(PREF_SURFACE_DRAFTS, Context.MODE_PRIVATE);
    }

    static void saveSurfaceDraft(Context ctx, String key, String value) {
        if (ctx == null || !SurfaceRoutePolicy.isSurfaceDraftKey(key)) return;
        saveSurfaceDraftToPrefs(surfaceDraftPrefs(ctx), key, value);
    }

    static void saveSurfaceDraftToPrefs(SharedPreferences sp, String key, String value) {
        if (sp == null || !SurfaceRoutePolicy.isSurfaceDraftKey(key)) return;
        Map<String, String> cur = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getKey() != null && e.getValue() instanceof String s) cur.put(e.getKey(), s);
        }
        boolean evict = value == null || !SurfaceRoutePolicy.isAllowedSurfacePref(key, value);
        List<String> aliasKeys = new ArrayList<>();
        if (evict) {
            String page = key.substring(SurfaceRoutePolicy.DRAFT_KEY_PREFIX.length());
            for (String alias : draftAliasPaths(page)) {
                String ak = SurfaceRoutePolicy.DRAFT_KEY_PREFIX + alias;
                if (SurfaceRoutePolicy.isSurfaceDraftKey(ak)) { aliasKeys.add(ak); cur.remove(ak); }
            }
        }
        Map<String, String> next = mergeDraftUpdate(cur, key, value, MAX_STORED_DRAFTS);
        SharedPreferences.Editor ed = sp.edit();
        for (String oldKey : cur.keySet()) {
            if (!next.containsKey(oldKey)) ed.remove(oldKey);
        }
        if (evict) {
            ed.remove(key);
            for (String ak : aliasKeys) ed.remove(ak);
        } else if (next.containsKey(key)) {
            ed.putString(key, value);
        }
        ed.apply();
    }

    public static Map<String, String> mergeDraftUpdate(
        Map<String, String> existing, String key, String value, int maxEntries
    ) {
        Map<String, String> out = new LinkedHashMap<>();
        if (existing != null) out.putAll(existing);
        if (!SurfaceRoutePolicy.isSurfaceDraftKey(key)) return out;
        if (value == null) {
            out.remove(key);
            return out;
        }
        if (!SurfaceRoutePolicy.isAllowedSurfacePref(key, value)) {
            out.remove(key);
            return out;
        }
        out.put(key, value);
        int cap = Math.max(1, maxEntries);
        while (out.size() > cap) {
            String oldestKey = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<String, String> e : out.entrySet()) {
                long at = extractDraftAt(e.getValue());
                if (oldestKey == null || at < oldestAt) {
                    oldestKey = e.getKey();
                    oldestAt = at;
                }
            }
            if (oldestKey == null) break;
            out.remove(oldestKey);
        }
        return out;
    }

    private static long extractDraftAt(String json) {
        if (json == null || json.isEmpty()) return 0L;
        try {
            return MiniJson.numLong(MiniJson.asObj(MiniJson.parse(json)), "at", 0L);
        } catch (RuntimeException ignored) { /* malformed draft treated as oldest */ return 0L; }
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

    static byte[] readWebAssetBytes(Context ctx, String relativePath) throws IOException {
        return readAssetBytes(ctx.getAssets(), WEB_ROOT + "/" + relativePath);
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
        int insetB,
        int bootSeq
    ) {
        Map<String, String> prefs = collectInitialLocalStorage(ctx, theme, mode, page);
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
        Map<String, String> uiPrefs = NativeHostBridge.readUiPrefs(ctx);
        boot.put("sysDark", NativeHostBridge.isUiDark(ctx));
        boot.put("wallColor", NativeHostBridge.wallColor(ctx));
        boot.put("foldSeen", "1".equals(uiPrefs.get("cc_lay_fold_seen")));
        String nativeAccent = normalizeNativeAccentPref(uiPrefs.get(ThemePrefs.KEY_ACCENT));
        if (nativeAccent != null) boot.put("nativeAccent", nativeAccent);
        boot.put("earlyHandshake", true);
        if (bootSeq > 0) boot.put("bootSeq", bootSeq);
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
        String accent = NativeHostBridge.readUiPrefs(ctx).get(ThemePrefs.KEY_ACCENT);
        return mergeUiJsonWithAccent(saved, accent);
    }

    public static String normalizeNativeAccentPref(String accentPref) {
        if (accentPref == null) return null;
        if (accentPref.isEmpty()) return "";
        return accentPref.matches("#[0-9a-fA-F]{6}") ? accentPref.toLowerCase(java.util.Locale.ROOT) : null;
    }

    public static String mergeUiJsonWithAccent(String savedUiJson, String accentPref) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (savedUiJson != null && !savedUiJson.isEmpty()) {
            try {
                Object parsed = MiniJson.parse(savedUiJson);
                if (parsed instanceof Map<?, ?> m) {
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        if (e.getKey() != null) map.put(String.valueOf(e.getKey()), e.getValue());
                    }
                }
            } catch (RuntimeException ignored) { /* fallback to empty ui object */ }
        }
        String norm = normalizeNativeAccentPref(accentPref);
        if (norm != null) {
            if (norm.isEmpty()) map.remove("accent");
            else map.put("accent", norm);
        }
        return JsonWriter.stringify(map);
    }

    static Map<String, Object> buildThemeMessage(Context ctx) {
        ThemePrefs tp = ThemePrefs.read(ctx);
        String rawUfonts = surfacePrefs(ctx).getString("ccapp.ufonts", "");
        String mergedUfonts = mergeActiveUserFontsJson(rawUfonts, tp.uifont, tp.readfont);
        return buildThemeMessageFromPrefs(
            NativeHostBridge.isUiDark(ctx),
            encodeThemePref(tp),
            tp.fs,
            tp.uifont,
            tp.readfont,
            readUiJsonWithAccent(ctx),
            mergedUfonts
        );
    }

    public static Map<String, Object> buildThemeMessageFromPrefs(
        boolean sysDark,
        String themePref,
        String fs,
        String uifont,
        String readfont,
        String uiJson,
        String ufontsJson
    ) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", "theme");
        m.put("sysDark", sysDark);
        m.put("themePref", themePref == null ? "ss-auto" : themePref);
        m.put("fs", fs == null || fs.isEmpty() ? "m" : fs);
        m.put("uifont", uifont == null || uifont.isEmpty() ? "cc" : uifont);
        m.put("readfont", readfont == null || readfont.isEmpty() ? "serif" : readfont);
        m.put("uiJson", uiJson == null ? "{}" : uiJson);
        m.put("ufonts", (ufontsJson == null || ufontsJson.isEmpty()) ? "[]" : ufontsJson);
        return m;
    }

    public static String resolveBootLanguagePref(String surfacePref, String uiLang) {
        if (surfacePref != null && !surfacePref.isEmpty()) return surfacePref;
        return uiLang == null ? "" : uiLang;
    }

    private static List<String> draftAliasPaths(String page) {
        List<String> out = new ArrayList<>(3);
        if (page == null || page.isEmpty()) return out;
        out.add(page);
        String sdPrefix = "/sdcard", emuPrefix = "/storage/emulated/0";
        String swapped = null;
        if (page.equals(sdPrefix) || page.startsWith(sdPrefix + "/")) {
            swapped = emuPrefix + page.substring(sdPrefix.length());
        } else if (page.equals(emuPrefix) || page.startsWith(emuPrefix + "/")) {
            swapped = sdPrefix + page.substring(emuPrefix.length());
        }
        if (swapped != null && !out.contains(swapped)) out.add(swapped);
        try {
            String canon = new File(page).getCanonicalPath();
            if (canon != null && !canon.isEmpty() && !out.contains(canon)) out.add(canon);
        } catch (IOException ignored) { /* canonical path unavailable on host; fall back to path aliases */ }
        return out;
    }

    private static Map.Entry<String, String> findDraftEntry(SharedPreferences dp, String page) {
        if (dp == null || page == null || page.isEmpty()) return null;
        for (String alias : draftAliasPaths(page)) {
            String key = SurfaceRoutePolicy.DRAFT_KEY_PREFIX + alias;
            if (!SurfaceRoutePolicy.isSurfaceDraftKey(key)) continue;
            String val = dp.getString(key, null);
            if (val != null && SurfaceRoutePolicy.isAllowedSurfacePref(key, val)) return Map.entry(key, val);
        }
        return null;
    }

    public static void injectTargetDraft(Map<String, String> out, SharedPreferences dp, String mode, String targetPage) {
        if (out == null || dp == null || !"viewer".equals(mode) || targetPage == null || targetPage.isEmpty()) return;
        Map.Entry<String, String> hit = findDraftEntry(dp, targetPage);
        if (hit == null) return;
        out.put(hit.getKey(), hit.getValue());
        String targetKey = SurfaceRoutePolicy.DRAFT_KEY_PREFIX + targetPage;
        if (SurfaceRoutePolicy.isSurfaceDraftKey(targetKey) && SurfaceRoutePolicy.isAllowedSurfacePref(targetKey, hit.getValue())) {
            out.put(targetKey, hit.getValue());
        }
    }

    public static void attachViewerDraft(Context ctx, Map<String, Object> msg, boolean isViewer, String page) {
        if (ctx == null || !isViewer) return;
        attachViewerDraft(surfaceDraftPrefs(ctx), msg, true, page);
    }

    public static void attachViewerDraft(SharedPreferences dp, Map<String, Object> msg, boolean isViewer, String page) {
        if (dp == null || msg == null || !isViewer || page == null || page.isEmpty()) return;
        Map.Entry<String, String> hit = findDraftEntry(dp, page);
        if (hit == null) return;
        msg.put("draft", hit.getValue());
        msg.put("draftKey", hit.getKey());
    }

    static Map<String, String> collectInitialLocalStorage(
        Context ctx, NativeTheme theme, String mode, String targetPage
    ) {
        Map<String, String> out = new LinkedHashMap<>();
        SharedPreferences sp = surfacePrefs(ctx);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getKey() != null && e.getValue() instanceof String s
                && !SurfaceRoutePolicy.isSurfaceDraftKey(e.getKey())
                && SurfaceRoutePolicy.isAllowedSurfacePref(e.getKey(), s)) {
                out.put(e.getKey(), s);
            }
        }
        if ("viewer".equals(mode)) {
            injectTargetDraft(out, surfaceDraftPrefs(ctx), mode, targetPage);
        }
        ThemePrefs tp = ThemePrefs.read(ctx);
        out.put("ccapp.theme", encodeThemePref(tp));
        out.put("ccapp.uifont", tp.uifont);
        out.put("ccapp.readfont", tp.readfont);
        String mergedFonts = mergeActiveUserFontsJson(out.get("ccapp.ufonts"), tp.uifont, tp.readfont);
        if (!mergedFonts.isEmpty()) out.put("ccapp.ufonts", mergedFonts);
        out.put("ccapp.fs", tp.fs);
        out.put("cc.ui", readUiJsonWithAccent(ctx));
        String resolvedLangPref = resolveBootLanguagePref(
            out.get("ccapp.lang"), NativeHostBridge.readUiPrefs(ctx).get("lang"));
        if (!resolvedLangPref.isEmpty()) {
            out.put("ccapp.lang", resolvedLangPref);
        }
        if ("1".equals(NativeHostBridge.readUiPrefs(ctx).get("cc_lay_fold_seen"))) {
            out.put("cc_lay_fold_seen", "1");
        }
        return out;
    }

    /**
     * Ensures ccapp.ufonts contains entries for any active u:<id> font slot before theme.js boots,
     * preventing theme.js:322 from resetting typePref back to "cc"/"serif" before /api/fonts finishes loading.
     */
    static String mergeActiveUserFontsJson(String storedJson, String uiFontPref, String readFontPref) {
        String uiId = UserFontStore.userFontId(uiFontPref);
        String readId = UserFontStore.userFontId(readFontPref);
        List<Map<String, Object>> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (storedJson != null && !storedJson.isEmpty()) {
            try {
                for (Object o : MiniJson.asArr(MiniJson.parse(storedJson))) {
                    Map<String, Object> m = MiniJson.asObj(o);
                    String id = MiniJson.str(m, "id", "");
                    if (!UserFontStore.isValidId(id) || !seen.add(id)) continue;
                    Map<String, Object> clean = new LinkedHashMap<>();
                    clean.put("id", id);
                    String nm = MiniJson.str(m, "name", id);
                    clean.put("name", nm.isEmpty() ? id : nm);
                    String fmt = MiniJson.str(m, "fmt", "ttf");
                    clean.put("fmt", fmt.isEmpty() ? "ttf" : fmt);
                    items.add(clean);
                }
            } catch (RuntimeException ignored) { /* malformed cached list */ }
        }
        for (String activeId : new String[] { uiId, readId }) {
            if (!activeId.isEmpty() && seen.add(activeId)) {
                Map<String, Object> stub = new LinkedHashMap<>();
                stub.put("id", activeId);
                stub.put("name", activeId);
                stub.put("fmt", "ttf");
                items.add(stub);
            }
        }
        return items.isEmpty() ? "" : JsonWriter.stringify(items);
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
