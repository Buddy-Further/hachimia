package ha.chi.mia.ui.model;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;

/** Virtual resource paths cannot be used as arbitrary URLs, credentials, or a different preview grant. */
public record BrowserVirtualPage(URI source, URI preview) {
    private static final String PREFIX = "/api/resource/";
    private static final Set<String> FRAG_EXTS = Set.of(
        ".svg", ".html", ".htm", ".xhtml", ".css", ".js", ".mjs",
        ".png", ".jpg", ".jpeg", ".webp", ".gif", ".avif", ".bmp", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".json", ".xml"
    );

    public String resource(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        if (raw.length() <= 256 * 1024 && raw.matches("(?i)data:image/(png|jpe?g|gif|webp|avif|bmp);base64,[a-z0-9+/]++={0,2}")) return raw;
        if (raw.length() > 4096) return "";
        URI resolved = resolve(raw);
        if (!ToolBrowserPolicy.sameOrigin(source, resolved)) return "";
        String path = ToolBrowserPolicy.resourcePath(resolved);
        if (preview != null) {
            String folder = preview.getRawPath().substring(0, 25);
            boolean inFolder = path.startsWith(folder + "/");
            if (!ToolBrowserPolicy.previewPath(inFolder ? resolved.getPath().substring(25) : resolved.getPath())) return "";
            // Relative resources do not expose the capability, even in an element's picked HTML.
            path = inFolder ? "r" + path.substring(25) : "a" + path;
        }
        String value = path + (preview == null && resolved.getRawQuery() != null ? "?" + resolved.getRawQuery() : "");
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    public URI resourceTarget(String virtual, int gatewayPort) {
        if (!virtual.startsWith(PREFIX)) return null;
        String encoded = virtual.substring(PREFIX.length());
        if (encoded.length() > 11000 || !encoded.matches("[A-Za-z0-9_-]+")) return null;
        try {
            String path = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            if (preview != null) {
                if (path.startsWith("r/")) path = preview.getRawPath().substring(0, 25) + path.substring(1);
                else if (path.startsWith("a/")) path = path.substring(1);
                else return null;
            }
            if (!path.startsWith("/") || path.startsWith("//") || path.contains("#")) return null;
            URI u = ToolBrowserPolicy.webUrl(source.getScheme() + "://" + source.getRawAuthority() + path);
            String normalized = !ToolBrowserPolicy.allowed(u, gatewayPort) ? "" : resource(u.toASCIIString());
            return virtual.equals(normalized) ? u : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    public URI navigation(String raw, int gatewayPort) {
        URI u = resolve(raw);
        return preview == null && ToolBrowserPolicy.allowed(u, gatewayPort) ? u : null;
    }

    private URI resolve(String value) {
        if (value == null || value.length() > 4096 || value.indexOf('\\') >= 0) return null;
        String encoded = encodeUriUnsafe(value.trim());
        try { return ToolBrowserPolicy.webUrl(source.resolve(encoded).toASCIIString()); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private String encodeUriUnsafe(String s) {
        boolean relPreview = preview != null && !startsAnyIgnoreCase(s, "http://", "https://", "//", "#", "data:");
        int authEnd = authorityEnd(s);
        StringBuilder sb = null;
        for (int i = 0, n = s.length(); i < n; ) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < n && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2))) {
                if (sb != null) sb.append(s, i, i + 3);
                i += 3;
                continue;
            }
            boolean encodeHash = c == '#' && relPreview && !hasFragmentTargetBeforeHash(s, i)
                && (s.indexOf('/', i + 1) >= 0 || s.indexOf('.', i + 1) >= 0);
            boolean authBracket = (c == '[' || c == ']') && i < authEnd;
            if (encodeHash || (!authBracket && isRfc3986Unsafe(c))) {
                if (sb == null) { sb = new StringBuilder(n + 16); sb.append(s, 0, i); }
                appendPct(sb, c);
            } else if (sb != null) {
                sb.append(c);
            }
            i++;
        }
        return sb == null ? s : sb.toString();
    }

    private static int authorityEnd(String s) {
        int start;
        if (startsAnyIgnoreCase(s, "http://")) start = 7;
        else if (startsAnyIgnoreCase(s, "https://")) start = 8;
        else if (s.startsWith("//")) start = 2;
        else return 0;
        for (int i = start, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#') return i;
        }
        return s.length();
    }

    private static boolean hasFragmentTargetBeforeHash(String s, int hashIdx) {
        if (hashIdx <= 0) return false;
        if (s.lastIndexOf('?', hashIdx - 1) >= 0) return true;
        int slash = s.lastIndexOf('/', hashIdx - 1);
        String seg = s.substring(slash + 1, hashIdx).toLowerCase(Locale.ROOT);
        int dot = seg.lastIndexOf('.');
        return dot > 0 && dot < seg.length() - 1 && FRAG_EXTS.contains(seg.substring(dot));
    }

    private static boolean startsAnyIgnoreCase(String s, String... prefixes) {
        for (String p : prefixes) {
            if (s.length() >= p.length() && s.regionMatches(true, 0, p, 0, p.length())) return true;
        }
        return false;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isRfc3986Unsafe(char c) {
        return c <= 0x20 || c == 0x7F || c == '[' || c == ']' || c == '{' || c == '}'
            || c == '^' || c == '|' || c == '`' || c == '<' || c == '>' || c == '"' || c == '%';
    }

    private static void appendPct(StringBuilder sb, char c) {
        final String hex = "0123456789ABCDEF";
        sb.append('%').append(hex.charAt((c >>> 4) & 0xF)).append(hex.charAt(c & 0xF));
    }
}
