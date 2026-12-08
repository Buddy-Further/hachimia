package ha.chi.mia.ui.model;

import java.net.URI;
import java.util.Locale;
import java.util.Objects;

/** URL gates shared by navigation, resource fetches and redirects; never use WebView as a network fallback. */
public final class ToolBrowserPolicy {
    private ToolBrowserPolicy() {}

    public static URI webUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > 8192 || value.indexOf('\\') >= 0) return null;
        try {
            URI u = URI.create(value);
            if (u.getHost() == null || u.getRawUserInfo() != null || u.getPort() == 0 || u.getPort() > 65535) return null;
            if (!"http".equalsIgnoreCase(u.getScheme()) && !"https".equalsIgnoreCase(u.getScheme())) return null;
            if (!u.getRawAuthority().matches("(?:[A-Za-z0-9.-]+|\\[[a-fA-F0-9:.]+\\])(?::[0-9]{1,5})?")) return null;
            return u;
        } catch (IllegalArgumentException e) { return null; }
    }

    public static URI address(String input) {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) return null;
        if (s.matches("(?i)^https?://.*")) return webUrl(s);
        if (!s.matches("(?i)^(?:localhost|[0-9.]+|\\[[a-f0-9:.]+\\]|[a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?::[0-9]{1,5})?(?:[/?#].*)?$")) return null;
        boolean local = s.matches("(?i)^(?:localhost|[0-9.]+|\\[[a-f0-9:.]+\\])(?:[:/?#].*|$)");
        return webUrl((local ? "http://" : "https://") + s);
    }

    public static int port(URI u) {
        return u.getPort() != -1 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    public static boolean allowed(URI u, int gatewayPort) {
        if (u == null || port(u) == 9793 || port(u) == 9795 || port(u) == gatewayPort) return false;
        String h = u.getHost().toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return !h.equals("127.0.0.2") && !h.equals("katex.local") && !h.equals("tools.hachimia.invalid")
            && !h.endsWith(".tools.hachimia.invalid");
    }

    public static boolean sameOrigin(URI a, URI b) {
        return a != null && b != null && a.getScheme().equalsIgnoreCase(b.getScheme())
            && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b);
    }

    public static String resourcePath(URI u) {
        var path = u.getRawPath();
        return path.isEmpty() ? "/" : path;
    }

    public static boolean exactPage(URI a, URI b) {
        return sameOrigin(a, b) && resourcePath(a).equals(resourcePath(b)) && Objects.equals(a.getRawQuery(), b.getRawQuery());
    }

    /** Legacy preview capability. Only the bound loopback listener and the current capability are used. */
    public static URI previewGrant(String url, int gatewayPort) {
        URI u = webUrl(url);
        if (!allowed(u, gatewayPort) || !"http".equals(u.getScheme()) || !"localhost".equals(u.getHost())
                || u.getPort() < 1024 || u.getRawQuery() != null || u.getRawFragment() != null
                || !u.getRawPath().matches("/[0-9a-f]{24}/[^/]+") || !previewPath(u.getPath().substring(26))) return null;
        return u;
    }

    public static boolean previewPath(String path) {
        if (path.indexOf('\\') >= 0 || path.codePoints().anyMatch(Character::isISOControl)) return false;
        for (String segment : path.split("/")) {
            if (segment.equals(".") || segment.equals("..") || segment.equalsIgnoreCase("__cc")
                    || segment.matches("[0-9a-fA-F]{24}")) return false;
        }
        return true;
    }

    public static String selection(String location, String selector, String text, String snippet) {
        String select = plain(selector, 360).trim();
        if (select.isEmpty()) return "";
        String html = plain(snippet, 800);
        return plain(location, 640) + "\n" + select + (text.trim().isEmpty() ? "" : "\n" + plain(text, 160))
            + (html.trim().isEmpty() ? "" : "\n" + html);
    }

    private static String plain(String value, int max) {
        String s = value.length() > max ? value.substring(0, max) : value;
        return s.replaceAll("[\\p{Cc}&&[^\\n\\t]]|[\\u202a-\\u202e\\u2066-\\u2069]", "");
    }
}
