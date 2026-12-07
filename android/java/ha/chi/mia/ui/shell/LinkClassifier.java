package ha.chi.mia.ui.shell;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 纯 JVM 链接目标分类器（从 NativeChatView 抽出，供 P1VisualFixesTest 与 NativeChatView 共用）。
 */
final class LinkClassifier {
    private static final Pattern LOCAL_IMG_EXT_RE =
        Pattern.compile("\\.(png|jpe?g|gif|webp|bmp|avif)$", Pattern.CASE_INSENSITIVE);

    private LinkClassifier() {}

    static NativeChatView.LinkAction classify(String url) {
        if (url == null || url.isEmpty()) {
            return new NativeChatView.LinkAction(NativeChatView.LinkKind.UNSUPPORTED, "");
        }
        if (startsWithIgnoreCase(url, "http://")
                || startsWithIgnoreCase(url, "https://")
                || startsWithIgnoreCase(url, "mailto:")) {
            return new NativeChatView.LinkAction(NativeChatView.LinkKind.EXTERNAL, url);
        }
        if (startsWithIgnoreCase(url, "file://")) {
            String rest = stripQueryAndFragment(url.substring(7));
            String rawPath = null;
            if (rest.startsWith("/")) {
                rawPath = rest;
            } else if (startsWithIgnoreCase(rest, "localhost/")) {
                rawPath = rest.substring(9);
            }
            if (rawPath != null) {
                String decoded = decodePercentUtf8(rawPath);
                if (decoded.startsWith("/")) {
                    return classifyLocalPath(decoded);
                }
            }
            return new NativeChatView.LinkAction(NativeChatView.LinkKind.UNSUPPORTED, url);
        }
        if (url.startsWith("/")) {
            return classifyLocalPath(stripQueryAndFragment(url));
        }
        return new NativeChatView.LinkAction(NativeChatView.LinkKind.UNSUPPORTED, url);
    }

    private static NativeChatView.LinkAction classifyLocalPath(String cleanPath) {
        NativeChatView.LinkKind kind = LOCAL_IMG_EXT_RE.matcher(cleanPath).find()
            ? NativeChatView.LinkKind.LOCAL_IMAGE
            : NativeChatView.LinkKind.LOCAL_FILE;
        return new NativeChatView.LinkAction(kind, cleanPath);
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length()
            && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static String stripQueryAndFragment(String s) {
        int q = s.indexOf('?');
        int h = s.indexOf('#');
        int cut = -1;
        if (q >= 0 && h >= 0) cut = Math.min(q, h);
        else if (q >= 0) cut = q;
        else if (h >= 0) cut = h;
        return cut >= 0 ? s.substring(0, cut) : s;
    }

    private static String decodePercentUtf8(String s) {
        if (s.indexOf('%') < 0) return s;
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        int n = s.length();
        for (int i = 0; i < n; ) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < n) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            if (c < 0x80) {
                out.write(c);
                i++;
            } else {
                int cp = s.codePointAt(i);
                byte[] utf8 = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                out.write(utf8, 0, utf8.length);
                i += Character.charCount(cp);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
