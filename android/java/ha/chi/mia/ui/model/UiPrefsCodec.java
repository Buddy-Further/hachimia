package ha.chi.mia.ui.model;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM preference & UI customization codec (zero android.* / org.json.* dependencies).
 * Ports gcTone / buildGcPalLight (theme.js:221-250), draft alias/LRU rules, cc.ui helpers, and pref allowlist.
 */
public final class UiPrefsCodec {
    public static final int MAX_PREF_VALUE_CHARS = 64 * 1024;
    public static final int MAX_DRAFT_VALUE_CHARS = 1536 * 1024;
    public static final int MAX_STORED_DRAFTS = 16;
    public static final int DEFAULT_GC_PAPER = 50;

    public static final String DRAFT_KEY_PREFIX = "cc.draft:";
    public static final String VW_DRAFT_KEY_PREFIX = "cc.vw.draft.";
    public static final List<String> DEFAULT_TOPBAR_ORDER = List.of("files", "term", "web", "palette", "new");

    public static final Set<String> ALLOWED_PREF_KEYS = Set.of(
        "ccapp.theme", "cc.ui", "ccapp.lang", "cc.profile", "cc.navPins", "cc.navPinsV2",
        "ccapp.uifont", "ccapp.readfont", "ccapp.ufonts", "ccapp.fs", "cc.font", "cc.fontSize", "cc.uiFont",
        "cc.motion", "cc.enterKey", "cc.tbOpen", "cc.navMore", "cc.sessFold", "cc.sideFold",
        "cc.qbWarn", "cc.qbLast", "cc.qbWarned", "cc.cmdScope", "cc.bootAck", "cc.lastRead",
        "cc_lay_fold", "cc_lay_fold_seen", "cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode",
        "cc.ext.gh", "cc.us.warn", "ccapp.navPins", "ccapp.wall", "cc.wall",
        "cc.arc.fmt", "cc.term.font", "cc.pvDevtools"
    );

    private UiPrefsCodec() {}

    /** Ports gateway/web/theme.js:229-235 gcTone(hex, v). */
    public static String gcTone(String hex, int v) {
        if (hex == null || hex.length() != 7 || hex.charAt(0) != '#') return hex == null ? "" : hex;
        int clamped = Math.max(0, Math.min(100, v));
        double r, g, b;
        try {
            r = Integer.parseInt(hex.substring(1, 3), 16) / 255.0;
            g = Integer.parseInt(hex.substring(3, 5), 16) / 255.0;
            b = Integer.parseInt(hex.substring(5, 7), 16) / 255.0;
        } catch (NumberFormatException ignored) {
            /* Invalid hex string returned unchanged */
            return hex;
        }
        double y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        double w = y + (1.0 - y) * 0.6 * Math.max(0.0, Math.min(1.0, (y - 0.6) / 0.3));
        double t = clamped / 50.0;
        return String.format(Locale.ROOT, "#%02x%02x%02x",
            gcChannel(r, w, t), gcChannel(g, w, t), gcChannel(b, w, t));
    }

    private static int gcChannel(double x, double w, double t) {
        double k = Math.max(0.0, Math.min(1.0, 2.0 * x - w));
        double out = t <= 1.0 ? w + (x - w) * t : x + (k - x) * (t - 1.0);
        return (int) Math.max(0L, Math.min(255L, Math.round(out * 255.0)));
    }

    /** Builds 8-key comma-separated light paper palette string (theme.js:249), or "" when paperVal == 50. */
    public static String buildGcPalLight(int paperVal) {
        int v = Math.max(0, Math.min(100, paperVal));
        if (v == DEFAULT_GC_PAPER) return "";
        return String.join(",",
            gcTone("#f3eee3", v), gcTone("#faf7ef", v), gcTone("#e9e2d2", v), gcTone("#cdc2aa", v),
            "#1a1a1a", gcTone("#4f483d", v), gcTone("#6b6255", v), "#c8211b");
    }

    public static boolean isDraftKey(String key) {
        if (key == null) return false;
        int prefixLen;
        if (key.startsWith(DRAFT_KEY_PREFIX)) prefixLen = DRAFT_KEY_PREFIX.length();
        else if (key.startsWith(VW_DRAFT_KEY_PREFIX)) prefixLen = VW_DRAFT_KEY_PREFIX.length();
        else return false;
        if (key.length() <= prefixLen || key.length() > 4096) return false;
        if (key.indexOf('\0') >= 0 || key.indexOf('\n') >= 0 || key.indexOf('\r') >= 0) return false;
        return key.charAt(prefixLen) == '/';
    }

    public static String extractDraftPath(String key) {
        if (!isDraftKey(key)) return "";
        return key.startsWith(DRAFT_KEY_PREFIX)
            ? key.substring(DRAFT_KEY_PREFIX.length()) : key.substring(VW_DRAFT_KEY_PREFIX.length());
    }

    public static String draftKeyForPath(String path) {
        if (path == null || path.isEmpty() || path.charAt(0) != '/') return "";
        String k = DRAFT_KEY_PREFIX + path;
        return isDraftKey(k) ? k : "";
    }

    public static boolean isAllowedPrefKey(String key) {
        return key != null && !key.isEmpty() && (ALLOWED_PREF_KEYS.contains(key) || isDraftKey(key));
    }

    public static boolean isAllowedPref(String key, String value) {
        if (key == null || key.isEmpty()) return false;
        if (isDraftKey(key)) return value == null || value.length() <= MAX_DRAFT_VALUE_CHARS;
        return ALLOWED_PREF_KEYS.contains(key) && (value == null || value.length() <= MAX_PREF_VALUE_CHARS);
    }

    /** Returns equivalent storage paths (/sdcard <-> /storage/emulated/0 + canonical path if resolvable). */
    public static List<String> draftAliasPaths(String path) {
        List<String> out = new ArrayList<>(3);
        if (path == null || path.isEmpty()) return out;
        out.add(path);
        String sdPrefix = "/sdcard", emuPrefix = "/storage/emulated/0", swapped = null;
        if (path.equals(sdPrefix) || path.startsWith(sdPrefix + "/")) {
            swapped = emuPrefix + path.substring(sdPrefix.length());
        } else if (path.equals(emuPrefix) || path.startsWith(emuPrefix + "/")) {
            swapped = sdPrefix + path.substring(emuPrefix.length());
        }
        if (swapped != null && !out.contains(swapped)) out.add(swapped);
        try {
            String canon = new File(path).getCanonicalPath();
            if (canon != null && !canon.isEmpty() && !out.contains(canon)) out.add(canon);
        } catch (IOException ignored) { /* Canonical path unavailable on host; keep lexical aliases */ }
        return out;
    }

    /** Applies a draft update/eviction with 1.5 MiB single-entry cap and LRU eviction by "at" timestamp. */
    public static Map<String, String> mergeDraftUpdate(
        Map<String, String> existing, String key, String value, int maxEntries
    ) {
        Map<String, String> out = new LinkedHashMap<>();
        if (existing != null) out.putAll(existing);
        if (!isDraftKey(key)) return out;
        if (value == null || !isAllowedPref(key, value)) { out.remove(key); return out; }
        out.put(key, value);
        int cap = Math.max(1, maxEntries);
        while (out.size() > cap) {
            String oldestKey = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<String, String> e : out.entrySet()) {
                long at = extractDraftAt(e.getValue());
                if (oldestKey == null || at < oldestAt) { oldestKey = e.getKey(); oldestAt = at; }
            }
            if (oldestKey == null) break;
            out.remove(oldestKey);
        }
        return out;
    }

    private static long extractDraftAt(String json) {
        if (json == null || json.isEmpty()) return 0L;
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
            Long exact = MiniJson.exactLong(m, "at");
            return exact != null ? exact : MiniJson.numTimestampMs(m, "at", 0L);
        } catch (RuntimeException ignored) { /* Malformed draft treated as oldest */ return 0L; }
    }

    public static Map<String, Object> parseUiMap(String uiJson) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (uiJson == null || uiJson.isEmpty()) return map;
        try {
            Object parsed = MiniJson.parse(uiJson);
            if (parsed instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() != null) map.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
        } catch (RuntimeException ignored) { /* Malformed cc.ui JSON falls back to empty map */ }
        return map;
    }

    public static String withUiField(String uiJson, String field, Object val) {
        Map<String, Object> map = parseUiMap(uiJson);
        if (field != null && !field.isEmpty()) {
            if (val == null) map.remove(field); else map.put(field, val);
        }
        return JsonWriter.stringify(map);
    }

    public static String normalizeAccentPref(String accentPref) {
        if (accentPref == null) return null;
        if (accentPref.isEmpty()) return "";
        return accentPref.matches("#[0-9a-fA-F]{6}") ? accentPref.toLowerCase(Locale.ROOT) : null;
    }

    public static String mergeUiJsonWithAccent(String savedUiJson, String accentPref) {
        Map<String, Object> map = parseUiMap(savedUiJson);
        String norm = normalizeAccentPref(accentPref);
        if (norm != null) {
            if (norm.isEmpty()) map.remove("accent");
            else map.put("accent", norm);
        }
        return JsonWriter.stringify(map);
    }

    public static int gcPaperFromUi(String uiJson) { return gcPaperFromUi(parseUiMap(uiJson)); }

    public static int gcPaperFromUi(Map<String, Object> uiMap) {
        if (uiMap == null || uiMap.isEmpty()) return DEFAULT_GC_PAPER;
        if (uiMap.get("gcPaper") instanceof Number n && Double.isFinite(n.doubleValue())) {
            return Math.max(0, Math.min(100, (int) Math.round(n.doubleValue())));
        }
        return DEFAULT_GC_PAPER;
    }

    public static String normalizeMotionMode(String raw) {
        if ("on".equals(raw)) return "on";
        if ("off".equals(raw)) return "off";
        return "auto";
    }

    public static String motionModeFromUi(String uiJson) { return motionModeFromUi(parseUiMap(uiJson)); }

    public static String motionModeFromUi(Map<String, Object> uiMap) {
        return (uiMap == null || uiMap.isEmpty()) ? "auto" : normalizeMotionMode(MiniJson.str(uiMap, "motion", "auto"));
    }

    public static List<String> topbarOrderFromUi(String uiJson) { return topbarOrderFromUi(parseUiMap(uiJson)); }

    public static List<String> topbarOrderFromUi(Map<String, Object> uiMap) {
        List<String> out = new ArrayList<>(DEFAULT_TOPBAR_ORDER.size());
        if (uiMap != null) {
            Map<String, Object> tb = MiniJson.asObj(uiMap.get("topbar"));
            for (Object item : MiniJson.asArr(tb.get("order"))) {
                if (item instanceof String k && DEFAULT_TOPBAR_ORDER.contains(k) && !out.contains(k)) out.add(k);
            }
        }
        for (String k : DEFAULT_TOPBAR_ORDER) if (!out.contains(k)) out.add(k);
        return Collections.unmodifiableList(out);
    }
}
