package ha.chi.mia.ui.model;

import java.util.Locale;
import java.util.Set;

/**
 * Pure-JVM policy for isolated native-surface warm standby, immutable asset caching,
 * direct local user-font serving, and zero-race early WebMessagePort handshake.
 */
public final class SurfaceCachePolicy {
    private SurfaceCachePolicy() {}

    /** Standby idle TTL before a parked center/settings WebView is automatically destroyed. */
    public static final long STANDBY_IDLE_MS = 3L * 60_000L;

    /** Delay between posting "standby" to JS and calling WebView.onPause() so JS stops timers cleanly. */
    public static final long STANDBY_PAUSE_DELAY_MS = 120L;

    private static final String USER_FONT_PREFIX = "/api/fonts/file/";

    // Mirrors android.content.ComponentCallbacks2 constants for pure-JVM testability.
    public static final int TRIM_RUNNING_LOW = 10;
    public static final int TRIM_UI_HIDDEN = 20;
    public static final int TRIM_BACKGROUND = 40;

    private static final Set<String> IMMUTABLE_EXACT_PATHS = Set.of(
        "/style.css", "/surface-host.css", "/surface-shim.js", "/theme.js",
        "/langs.js", "/i18n.js", "/i18n-apply.js", "/app.js",
        "/compat-old.js", "/icon.png", "/qq-group.jpg"
    );

    /** Extracts a validated 12-char lowercase hex user-font ID from /api/fonts/file/<id>, or "". */
    public static String extractUserFontId(String pathAndQuery) {
        if (pathAndQuery == null || hasUnsafe(pathAndQuery)) return "";
        String path = SurfaceRoutePolicy.stripQuery(pathAndQuery);
        if (!path.startsWith(USER_FONT_PREFIX)) return "";
        String id = path.substring(USER_FONT_PREFIX.length());
        return isHex12(id) ? id : "";
    }

    /** Returns true only for read-only APK-bundled or content-addressed immutable surface assets. */
    public static boolean isImmutableSurfaceAsset(String pathAndQuery) {
        if (pathAndQuery == null || pathAndQuery.isEmpty() || hasUnsafe(pathAndQuery)) return false;
        String path = SurfaceRoutePolicy.stripQuery(pathAndQuery);
        if (hasTraversal(path) || path.contains("//") || path.contains("/.")) return false;
        if (IMMUTABLE_EXACT_PATHS.contains(path)) return true;
        if (path.startsWith("/fonts/") && path.length() > "/fonts/".length()) return true;
        if (!extractUserFontId(path).isEmpty()) return true;
        if ((path.startsWith("/vendor/") && path.length() > "/vendor/".length())
            || (path.startsWith("/mdedit/") && path.length() > "/mdedit/".length())
            || (path.startsWith("/office/") && path.length() > "/office/".length())
            || (path.startsWith("/pdfjs/") && path.length() > "/pdfjs/".length())) {
            return true;
        }
        return isLangDictPath(path);
    }

    /** Detects font MIME type from the first 4 magic bytes; returns "" for unrecognized/corrupt files. */
    public static String detectFontMimeFromHeader(byte[] head, int len) {
        if (head == null || len < 4 || head.length < 4) return "";
        int b0 = head[0] & 0xFF, b1 = head[1] & 0xFF, b2 = head[2] & 0xFF, b3 = head[3] & 0xFF;
        int magic = (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        if (magic == 0x00010000 || magic == 0x74727565) return "font/ttf";   // TrueType / 'true'
        if (magic == 0x4F54544F) return "font/otf";                           // 'OTTO'
        if (magic == 0x774F4646) return "font/woff";                          // 'wOFF'
        if (magic == 0x774F4632) return "font/woff2";                         // 'wOF2'
        return "";
    }

    /** Evict parked standby surfaces on actual memory pressure, not brief UI_HIDDEN app switches. */
    public static boolean shouldEvictStandbyOnTrim(int trimLevel) {
        return (trimLevel >= TRIM_RUNNING_LOW && trimLevel < TRIM_UI_HIDDEN)
            || trimLevel >= TRIM_BACKGROUND;
    }

    /** A standby pane is reusable only if alive, initialized, connected, and booted in the current language. */
    public static boolean canReuseStandbyPane(boolean destroyed, boolean ready, boolean hasPort, boolean langMatches) {
        return !destroyed && ready && hasPort && langMatches;
    }

    /** Zero-race early WebMessagePort attach guard: requires both onPageStarted and shim ready for same htmlSeq. */
    public static boolean shouldAttachPortNow(
        int htmlSeq, int startedSeq, int shimReadySeq, boolean hasPort, boolean destroyed
    ) {
        return !destroyed && !hasPort && htmlSeq > 0 && startedSeq == htmlSeq && shimReadySeq == htmlSeq;
    }

    /** Parses a positive integer ?seq=<N> token from /__surface_ready?seq=<N>, or -1 if missing/invalid. */
    public static int parseReadyPingSeq(String pathAndQuery) {
        if (pathAndQuery == null || hasUnsafe(pathAndQuery)) return -1;
        if (!"/__surface_ready".equals(SurfaceRoutePolicy.stripQuery(pathAndQuery))) return -1;
        int q = pathAndQuery.indexOf('?');
        if (q < 0 || q + 1 >= pathAndQuery.length()) return -1;
        String query = pathAndQuery.substring(q + 1);
        int found = -1;
        int start = 0;
        while (start <= query.length()) {
            int amp = query.indexOf('&', start);
            String pair = amp < 0 ? query.substring(start) : query.substring(start, amp);
            if (pair.startsWith("seq=")) {
                if (found > 0) return -1;
                String val = pair.substring(4);
                if (val.isEmpty() || val.length() > 9) return -1;
                int out = 0;
                for (int i = 0; i < val.length(); i++) {
                    char c = val.charAt(i);
                    if (c < '0' || c > '9') return -1;
                    out = out * 10 + (c - '0');
                }
                if (out <= 0) return -1;
                found = out;
            }
            if (amp < 0) break;
            start = amp + 1;
        }
        return found;
    }

    private static boolean isLangDictPath(String path) {
        if (!path.startsWith("/lang-") || !path.endsWith(".js")) return false;
        int start = "/lang-".length(), end = path.length() - ".js".length();
        if (end <= start) return false;
        for (int i = start; i < end; i++) {
            char c = path.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    private static boolean isHex12(String s) {
        if (s == null || s.length() != 12) return false;
        for (int i = 0; i < 12; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    private static boolean hasUnsafe(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\\' || c == '#') return true;
        }
        return false;
    }

    private static boolean hasTraversal(String path) {
        String lower = SurfaceRoutePolicy.asciiLower(path);
        return path.contains("..") || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c");
    }
}
