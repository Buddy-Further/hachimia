package ha.chi.mia.ui.model;

import java.util.function.Function;

/** Rewrites CSS URL tokens before passing CSS into the offline snapshot. Imports are never executed. */
public final class BrowserStyleUrls {
    private BrowserStyleUrls() {}

    public static String rewrite(String text, Function<String, String> url) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            if (c == '/' && text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) break;
                // Keep a boundary so comment removal cannot turn two identifiers into a URL token.
                out.append(' '); i = end + 2;
            } else if (c == '"' || c == '\'') {
                int end = stringEnd(text, i);
                if (end < 0) break;
                out.append(text, i, end + 1); i = end + 1;
            } else if (c == '@' && text.regionMatches(true, i + 1, "import", 0, 6)) {
                int end = i + 7;
                while (end < text.length() && text.charAt(end) != ';' && text.charAt(end) != '{') {
                    char q = text.charAt(end);
                    if (q == '"' || q == '\'') {
                        end = stringEnd(text, end);
                        if (end < 0) return out.toString();
                    }
                    end++;
                }
                i = Math.min(text.length(), end + 1); out.append(' ');
            } else if (text.regionMatches(true, i, "url(", 0, 4)) {
                int start = i + 4;
                while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
                if (start == text.length()) break;
                char q = text.charAt(start);
                int close, stop;
                if (q == '"' || q == '\'') {
                    stop = stringEnd(text, start++);
                    if (stop < 0) break;
                    close = stop + 1;
                    while (close < text.length() && Character.isWhitespace(text.charAt(close))) close++;
                    if (close == text.length() || text.charAt(close) != ')') { i = close; out.append("url(\"\")"); continue; }
                } else {
                    close = stop = text.indexOf(')', start);
                    if (stop < 0) break;
                }
                String replacement = url.apply(text.substring(start, stop).trim());
                out.append("url(\"").append(replacement).append("\")"); i = close + 1;
            } else { out.append(c); i++; }
        }
        return out.toString();
    }

    private static int stringEnd(String text, int start) {
        char q = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') i++;
            else if (c == q) return i;
        }
        return -1;
    }
}
