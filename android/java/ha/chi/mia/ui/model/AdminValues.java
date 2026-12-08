package ha.chi.mia.ui.model;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Strict wire validators. Never include rejected values in exceptions. */
public final class AdminValues {
    private static final Set<String> RESERVED = Set.of("__proto__", "constructor", "prototype");
    private static final Set<String> SECRET = Set.of("ccapp-providers.json", "ccapp-config.json", "ccapp-seed.json",
        "keystore.json", "debug.keystore", "id_ed25519", "id_rsa", "id_ecdsa", "credentials.json",
        ".credentials.json", ".gateway-token", ".npmrc", ".netrc", ".mcp.json", "mcp_config.json");
    private static final Set<String> PRIVATE_DIRS = Set.of(".ssh", ".gnupg", ".aws", ".git", ".claude", ".gemini", ".config");
    private static final Set<String> EDITABLE = Set.of("txt", "md", "js", "mjs", "cjs", "ts", "tsx", "jsx", "css",
        "html", "xml", "json", "yaml", "yml", "toml", "py", "java", "kt", "c", "cc", "cpp", "h", "hpp", "rs", "go", "sql");
    public static final int TEXT_MAX = 48 * 1024;
    private AdminValues() {}

    public static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid admin request"); }
    static void need(boolean ok) { if (!ok) throw invalid(); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?>)) throw invalid();
        return (Map<String, Object>) value; // Only maps created by MiniJson or Java builders.
    }

    static void fields(Map<String, ?> map, String... keys) {
        need(map.keySet().equals(Set.of(keys)));
    }

    static String text(Object val, int max, boolean multiline, boolean empty) {
        if (!(val instanceof String s)) throw invalid();
        need(s.length() <= max && (empty || !s.trim().isEmpty()));
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // No control characters, bidi overrides, or ill-formed UTF-16 in privileged parameters.
            if ((Character.isISOControl(c) && !(multiline && (c == '\n' || c == '\r' || c == '\t')))
                    || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069)) throw invalid();
            if (Character.isHighSurrogate(c)) {
                if (++i == s.length() || !Character.isLowSurrogate(s.charAt(i))) throw invalid();
            } else if (Character.isLowSurrogate(c)) throw invalid();
        }
        return s;
    }

    static String trimmed(Object val, int max, boolean empty) { return text(val, max, false, empty).trim(); }
    static String bodyText(Object val, int max, boolean empty) {
        String s = text(val, max, true, empty);
        need(s.getBytes(StandardCharsets.UTF_8).length <= max);
        return s;
    }
    public static String composer(Object text) { return bodyText(text, 4096, false); }

    static boolean bool(Object val) {
        if (!(val instanceof Boolean b)) throw invalid();
        return b;
    }
    static long integer(Object val, long min, long max) {
        double d = number(val, min, max);
        need(d == Math.rint(d));
        return (long) d;
    }
    static double number(Object val, double min, double max) {
        if (!(val instanceof Number n)) throw invalid();
        double d = n.doubleValue();
        need(Double.isFinite(d) && d >= min && d <= max);
        return d;
    }
    static String oneOf(Object val, String... opts) {
        if (!(val instanceof String s) || !Set.of(opts).contains(s)) throw invalid();
        return s;
    }
    static String match(Object val, int max, String regex) {
        String s = text(val, max, false, false);
        need(s.matches(regex));
        return s;
    }
    public static String id(Object val) {
        String s = match(val, 64, "[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
        need(!RESERVED.contains(s));
        return s;
    }
    static String nameId(Object val) {
        String s = match(val, 128, "[A-Za-z0-9_][A-Za-z0-9._-]{0,127}");
        need(!RESERVED.contains(s));
        return s;
    }
    static String mcpName(Object val) {
        String s = nameId(val);
        need(s.length() <= 64);
        return s;
    }
    static String pluginId(Object val) {
        String s = match(val, 180, "[A-Za-z0-9_][A-Za-z0-9._-]*(?:@[A-Za-z0-9_][A-Za-z0-9._-]*)?");
        need(!RESERVED.contains(s));
        return s;
    }
    static String branch(Object val) {
        String s = text(val, 240, false, false);
        need(!s.equals("HEAD") && !s.equals("@") && !s.startsWith("-") && !s.endsWith(".")
            && !s.contains("..") && !s.contains("@{") && !s.matches("(?s).*[\\s~^:?*\\[\\\\|].*"));
        for (String part : s.split("/", -1)) need(!part.isEmpty() && !part.startsWith(".") && !part.endsWith(".lock"));
        return s;
    }
    static String date(Object val) {
        String s = match(val, 10, "[0-9]{4}-[0-9]{2}-[0-9]{2}");
        try { LocalDate.parse(s); } catch (DateTimeParseException badDate) { throw invalid(); }
        return s;
    }

    public static String workspace(String path) {
        String s = text(path, 4096, false, false);
        need(s.startsWith("/") && s.length() > 1);
        segments(s.substring(1), false);
        return s;
    }
    public static String relative(Object val, boolean empty, boolean visibleOnly) {
        String s = text(val, 1024, false, empty);
        if (s.isEmpty() && empty) return s;
        segments(s, visibleOnly);
        return s;
    }
    private static void segments(String s, boolean visibleOnly) {
        need(s.indexOf('\\') < 0);
        for (String part : s.split("/", -1)) {
            String lower = part.toLowerCase(Locale.ROOT);
            need(!part.trim().isEmpty() && !part.equals(".") && !part.equals("..") && !PRIVATE_DIRS.contains(lower)
                && !SECRET.contains(lower) && !lower.equals(".env") && !lower.startsWith(".env.")
                && !lower.endsWith(".pem") && !lower.endsWith(".key") && !lower.endsWith(".jks")
                && !lower.endsWith(".keystore") && !lower.endsWith(".p12") && !lower.endsWith(".pfx")
                && (!visibleOnly || !part.startsWith(".")));
        }
    }
    public static String codePath(Object val) {
        String p = relative(val, false, true);
        String base = p.substring(p.lastIndexOf('/') + 1);
        int dot = base.lastIndexOf('.');
        need(dot > 0 && EDITABLE.contains(base.substring(dot + 1).toLowerCase(Locale.ROOT)));
        return p;
    }
    static String archivePath(Object val) {
        String p = relative(val, false, true);
        need(p.toLowerCase(Locale.ROOT).matches(".+\\.(zip|7z|rar|tar|tar\\.(gz|bz2|xz)|tgz|tbz2|txz|gz|bz2|xz)"));
        return p;
    }
    static List<String> gitFiles(Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty() || list.size() > 200) throw invalid();
        Set<String> files = new LinkedHashSet<>();
        int bytes = 0;
        for (Object file : list) {
            String f = relative(file, false, false);
            bytes += f.getBytes(StandardCharsets.UTF_8).length;
            need(bytes <= 24 * 1024 && files.add(f));
        }
        return List.copyOf(files);
    }
    static List<Long> weekdays(Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty() || list.size() > 7) throw invalid();
        List<Long> days = new ArrayList<>();
        for (Object item : list) {
            long day = integer(item, 1, 7);
            need(!days.contains(day));
            days.add(day);
        }
        return List.copyOf(days);
    }

    static String mcpEndpoint(Object val) {
        String s = text(val, 1024, false, false);
        URI uri = https(s);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        need(uri.getRawQuery() == null && (uri.getPort() == -1 || uri.getPort() == 443)
            && host.matches("[a-z0-9.-]+\\.[a-z][a-z0-9-]+") && !host.endsWith(".localhost")
            && !host.endsWith(".local") && !host.endsWith(".internal") && !host.endsWith(".invalid"));
        return s;
    }
    static boolean showMcpEndpoint(Map<String, Object> def) {
        String transport = MiniJson.str(def, "transport", "");
        if (!transport.equals("http") && !transport.equals("sse")) return false;
        if (!(def.get("headerNames") instanceof List<?> headers) || !headers.isEmpty()) return false;
        return def.get("envNames") instanceof List<?> env && env.isEmpty();
    }
    public static String oauthUrl(Object value) {
        if (!(value instanceof String s)) return "";
        try {
            text(s, 8192, false, false);
            URI u = https(s);
            String host = u.getHost().toLowerCase(Locale.ROOT), path = u.getRawPath();
            if (u.getPort() == -1 && ((host.equals("accounts.google.com") && path.matches("/o/oauth2(?:/v2)?/auth"))
                    || (host.equals("antigravity.google") && path.matches("/(?:auth|login|signin|callback)(?:/[a-zA-Z0-9_-]+)*/?")))) return s;
        } catch (IllegalArgumentException reject) { /* The URL never reaches the WebView or logs. */ }
        return "";
    }
    private static URI https(String s) {
        URI uri = URI.create(s);
        need("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null);
        return uri;
    }
    public static String secret(Object val, int max) { return text(val, max, false, false); }
    public static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError("UTF-8 unavailable"); }
    }
}
