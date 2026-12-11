package ha.chi.mia.ui.model;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM security policy & asset routing rules for the isolated native-surface WebView
 * hosting original web pages (9 center pages + 9 settings categories).
 */
public final class SurfaceRoutePolicy {
    private SurfaceRoutePolicy() {}

    public static final Set<String> CENTER_PAGES = Set.of(
        "sessions", "projects", "sched", "bookmarks",
        "usage", "caps", "ext", "help", "changelog"
    );

    public static final Set<String> SETTINGS_CATS = Set.of(
        "general", "provider", "claude", "run",
        "storage", "device", "update", "usage", "trouble"
    );

    public static final int MAX_SURFACE_PREF_VALUE_CHARS = 64 * 1024;
    public static final String DRAFT_KEY_PREFIX = "cc.draft:";
    public static final int MAX_SURFACE_DRAFT_VALUE_CHARS = 1536 * 1024;

    /** 原生侧持久化键白名单（与 surface-shim.js SYNC_KEYS 严格一致，B5-12）。 */
    public static final Set<String> ALLOWED_SURFACE_PREF_KEYS = Set.of(
        "ccapp.theme", "cc.ui", "ccapp.lang", "cc.profile", "cc.navPins", "cc.navPinsV2",
        "ccapp.uifont", "ccapp.readfont", "ccapp.ufonts", "ccapp.fs", "cc.font", "cc.fontSize", "cc.uiFont",
        "cc.motion", "cc.enterKey", "cc.tbOpen", "cc.navMore", "cc.sessFold", "cc.sideFold",
        "cc.qbWarn", "cc.qbLast", "cc.qbWarned", "cc.cmdScope", "cc.bootAck", "cc.lastRead",
        "cc_lay_fold", "cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode"
    );

    public static boolean isSurfaceDraftKey(String key) {
        if (key == null || !key.startsWith(DRAFT_KEY_PREFIX)) return false;
        if (key.length() <= DRAFT_KEY_PREFIX.length() || key.length() > 4096) return false;
        if (key.indexOf('\0') >= 0 || key.indexOf('\n') >= 0 || key.indexOf('\r') >= 0) return false;
        return key.charAt(DRAFT_KEY_PREFIX.length()) == '/';
    }

    public static boolean isAllowedSurfacePref(String key, String value) {
        if (key == null) return false;
        if (isSurfaceDraftKey(key)) {
            return value == null || value.length() <= MAX_SURFACE_DRAFT_VALUE_CHARS;
        }
        if (!ALLOWED_SURFACE_PREF_KEYS.contains(key)) return false;
        return value == null || value.length() <= MAX_SURFACE_PREF_VALUE_CHARS;
    }

    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD");

    /** Routes explicitly forbidden to isolated management pages (belong solely to native chat/terminal). */
    private static final List<String> DENIED_API_PREFIXES = List.of(
        "/api/chat", "/api/abort", "/api/events", "/api/native/", "/api/perm/answer",
        "/api/queue", "/api/task/stop", "/api/term", "/api/screenshot"
    );

    /** Exact or prefix allowlist covering all 9 center pages, 9 settings categories & workspace management APIs. */
    private static final List<String> ALLOWED_API_PREFIXES = List.of(
        "/api/status", "/api/state", "/api/settings", "/api/ui", "/api/providers", "/api/models",
        "/api/session-model", "/api/login/", "/api/billing", "/api/sessions", "/api/session/",
        "/api/trash", "/api/bookmarks", "/api/projects", "/api/sched", "/api/usage", "/api/energy",
        "/api/capabilities", "/api/cli", "/api/commands", "/api/devkit/modules", "/api/components",
        "/api/ext/", "/api/gh/", "/api/storage", "/api/fonts", "/api/exec-mode", "/api/mem/",
        "/api/perm/mode", "/api/safe-mode", "/api/priv/", "/api/app/", "/api/claude/versions",
        "/api/env-facts", "/api/reconcile", "/api/ledger", "/api/issue-draft", "/api/freeze",
        "/api/notices", "/api/tamper/", "/api/key", "/api/files", "/api/file", "/api/git/",
        "/api/arc/", "/api/pdf/", "/api/office/", "/api/preview", "/api/upload"
    );

    private static final Map<String, String> MIME_BY_EXT = Map.ofEntries(
        Map.entry(".html", "text/html; charset=utf-8"), Map.entry(".js", "text/javascript; charset=utf-8"),
        Map.entry(".mjs", "text/javascript; charset=utf-8"), Map.entry(".css", "text/css; charset=utf-8"),
        Map.entry(".json", "application/json; charset=utf-8"), Map.entry(".md", "text/markdown; charset=utf-8"),
        Map.entry(".svg", "image/svg+xml"), Map.entry(".png", "image/png"), Map.entry(".jpg", "image/jpeg"),
        Map.entry(".jpeg", "image/jpeg"), Map.entry(".webp", "image/webp"), Map.entry(".gif", "image/gif"),
        Map.entry(".ico", "image/x-icon"), Map.entry(".woff", "font/woff"), Map.entry(".woff2", "font/woff2"),
        Map.entry(".ttf", "font/ttf"), Map.entry(".otf", "font/otf"), Map.entry(".wasm", "application/wasm")
    );

    public static boolean isCenterPage(String name) {
        return name != null && CENTER_PAGES.contains(name);
    }

    public static boolean isSettingsCat(String cat) {
        return cat != null && SETTINGS_CATS.contains(cat);
    }

    /** Validates HTTP method + relative /api/* path against strict prefix allowlist and traversal guards. */
    public static boolean isAllowedApi(String method, String pathAndQuery) {
        if (method == null || pathAndQuery == null) return false;
        String m = asciiUpper(method);
        if (!ALLOWED_METHODS.contains(m)) return false;
        if (!pathAndQuery.startsWith("/api/")) return false;
        if (hasUnsafeChars(pathAndQuery)) return false;
        String path = stripQuery(pathAndQuery);
        if (hasTraversal(path)) return false;
        for (String denied : DENIED_API_PREFIXES) {
            if (matchesRoute(path, denied)) return false;
        }
        for (String allowed : ALLOWED_API_PREFIXES) {
            if (matchesRoute(path, allowed)) return true;
        }
        return false;
    }

    /** Allows only read-only GET streams (images/fonts/exports) via shouldInterceptRequest. */
    public static boolean isAllowedStreamGet(String pathAndQuery) {
        if (pathAndQuery == null || hasUnsafeChars(pathAndQuery)) return false;
        String path = stripQuery(pathAndQuery);
        if (hasTraversal(path)) return false;
        return path.equals("/api/file")
            || path.startsWith("/api/fonts/file/")
            || path.equals("/api/usage/csv")
            || path.equals("/api/usage/card");
    }

    /** Maps a request path to a relative path under assets/app/web/, or null if blocked. */
    public static String resolveWebAsset(String requestPath) {
        if (requestPath == null || requestPath.isEmpty() || !requestPath.startsWith("/")) return null;
        if (hasUnsafeChars(requestPath)) return null;
        String path = stripQuery(requestPath);
        if (path.length() <= 1 || hasTraversal(path) || path.contains("//")) return null;
        String rel = path.substring(1);
        if (rel.startsWith("/")) return null;
        // Never expose raw unpatched app/*.js chunks directly or hidden dotfiles
        if (rel.startsWith("app/") || rel.equals("app") || rel.startsWith(".")) return null;
        if (rel.contains("/.")) return null;
        if (rel.equals("index.html") || rel.equals("layout.js") || rel.equals("boot-guard.js")) return null;
        return rel;
    }

    public static String mimeForPath(String path) {
        if (path == null) return "application/octet-stream";
        String noQ = stripQuery(path);
        int h = noQ.indexOf('#');
        String clean = asciiLower(h >= 0 ? noQ.substring(0, h) : noQ);
        int dot = clean.lastIndexOf('.');
        if (dot < 0) return "application/octet-stream";
        return MIME_BY_EXT.getOrDefault(clean.substring(dot), "application/octet-stream");
    }

    public static String stripQuery(String pathAndQuery) {
        if (pathAndQuery == null) return "";
        int q = pathAndQuery.indexOf('?');
        return q >= 0 ? pathAndQuery.substring(0, q) : pathAndQuery;
    }

    /**
     * Patches the original web index.html in-memory for the isolated surface shell:
     * injects surface-boot.js & surface-shim.js before theme.js/style.css,
     * appends surface-host.css, and drops layout.js + boot-guard.js.
     */
    public static String patchIndexHtml(String originalHtml) {
        if (originalHtml == null || originalHtml.isEmpty()) {
            throw new IllegalArgumentException("Empty index.html");
        }
        String styleTag = "<link rel=\"stylesheet\" href=\"/style.css\">";
        int styleIdx = originalHtml.indexOf(styleTag);
        if (styleIdx < 0) {
            throw new IllegalArgumentException("index.html missing style.css anchor");
        }
        String injectedHead = "<script src=\"/surface-boot.js\"></script>\n"
            + "<script src=\"/surface-shim.js\"></script>\n"
            + styleTag + "\n"
            + "<link rel=\"stylesheet\" href=\"/surface-host.css\">";
        String out = originalHtml.substring(0, styleIdx) + injectedHead
            + originalHtml.substring(styleIdx + styleTag.length());
        out = out.replace("<script src=\"/layout.js\"></script>", "");
        out = out.replace("<script src=\"/boot-guard.js\"></script>", "");
        return out;
    }

    /**
     * Assembles app.js from ordered gateway/web/app/*.js chunks:
     * disables auto boot() IIFE in 19-boot.js and appends surface-bridge-tail.js inside the same closure.
     */
    public static String assembleAppJs(List<String> orderedChunks, String bridgeTailJs) {
        if (orderedChunks == null || orderedChunks.isEmpty()) {
            throw new IllegalArgumentException("No app.js chunks");
        }
        StringBuilder sb = new StringBuilder(1_400_000);
        for (int i = 0; i < orderedChunks.size(); i++) {
            String chunk = orderedChunks.get(i);
            if (i == orderedChunks.size() - 1) {
                chunk = patchBootChunk(chunk, bridgeTailJs);
            }
            sb.append(chunk).append('\n');
        }
        return sb.toString();
    }

    private static String patchBootChunk(String bootJs, String bridgeTailJs) {
        String bootAnchor = "(async function boot() {";
        int bootStart = bootJs.indexOf(bootAnchor);
        if (bootStart < 0) {
            throw new IllegalArgumentException("19-boot.js missing boot() anchor");
        }
        String patched = bootJs.substring(0, bootStart)
            + "(async function __ccSurfaceDisabledBoot() { return; "
            + bootJs.substring(bootStart + bootAnchor.length());

        int closureEnd = patched.lastIndexOf("})();");
        if (closureEnd < 0) {
            throw new IllegalArgumentException("19-boot.js missing outer IIFE terminator");
        }
        return patched.substring(0, closureEnd)
            + "\n/* ── native-surface bridge tail ── */\n"
            + (bridgeTailJs == null ? "" : bridgeTailJs)
            + "\n})();\n";
    }

    private static String asciiUpper(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 'a' && c <= 'z' ? (char) (c - 32) : c);
        }
        return sb.toString();
    }

    static String asciiLower(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        return sb.toString();
    }

    private static boolean hasUnsafeChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\\' || c == '#') return true;
        }
        return false;
    }

    private static boolean hasTraversal(String path) {
        String lower = asciiLower(path);
        return path.contains("..") || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c");
    }

    private static boolean matchesRoute(String path, String rule) {
        if (rule.endsWith("/")) return path.startsWith(rule);
        return path.equals(rule) || path.startsWith(rule + "/");
    }
}
