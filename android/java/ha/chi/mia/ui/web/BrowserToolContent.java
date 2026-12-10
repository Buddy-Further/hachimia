package ha.chi.mia.ui.web;

import android.webkit.WebResourceResponse;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.BrowserStyleUrls;
import ha.chi.mia.ui.model.BrowserVirtualPage;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.net.BrowserResourceClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Maps the fetched snapshot onto a private virtual origin without handing out the preview capability. */
public final class BrowserToolContent {
    private static final Pattern ATTR = Pattern.compile("([a-zA-Z_:][a-zA-Z0-9_:.-]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?");
    private static final Pattern META_CHARSET = Pattern.compile("(?is)<meta\\b[^>]{0,256}\\bcharset\\s*=\\s*[\"']?([a-zA-Z0-9_-]{1,40})");
    private static final int MAX_BODY = 16 << 20;
    private static final int MAX_CSS = 1 << 20;
    private final BrowserVirtualPage virtual;
    private final BrowserResourceClient client;
    private final BrowserResourceClient.Preview preview;
    private final byte[] html;

    BrowserToolContent(BrowserResourceClient client, BrowserResourceClient.Page raw, BrowserResourceClient.Preview preview) throws IOException {
        this.client = client;
        this.preview = preview;
        virtual = new BrowserVirtualPage(raw.url(), preview == null ? null : preview.page());
        var mime = raw.mime();
        var text = BrowserResourceClient.image(mime)
            ? "<img src=\"" + escape(virtual.resource(raw.url().toASCIIString())) + "\">"
            : mime.equals("text/plain") ? "<pre>" + escape(decode(raw.content(), raw.charset(), false)) + "</pre>"
            : rewrite(decode(raw.content(), raw.charset(), true), virtual);
        if (preview != null) text = text.replace(preview.token(), "[preview]");
        html = text.getBytes(StandardCharsets.UTF_8);
        if (html.length > MAX_BODY) throw new IOException("Browser snapshot too large");
    }

    URI navigation(String raw) { return virtual.navigation(raw, NativeHostBridge.gatewayPort()); }
    URI url() { return virtual.source(); }

    WebResourceResponse read(String path, String range) {
        if (path.equals("/api/page")) return response("text/plain", html);
        URI target = virtual.resourceTarget(path, NativeHostBridge.gatewayPort());
        if (target == null) return ToolWebPane.response(403, "Forbidden");
        try {
            var r = client.resource(target, preview, range, virtual.source());
            if (r.mime().equals("text/css")) {
                byte[] css;
                try (var data = r.data()) {
                    var out = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    for (int n; (n = data.read(chunk)) != -1;) {
                        if (out.size() + n > MAX_CSS) return ToolWebPane.response(413, "Stylesheet unavailable");
                        out.write(chunk, 0, n);
                    }
                    css = out.toByteArray();
                }
                if (r.status() != 200) return ToolWebPane.response(416, "Stylesheet unavailable");
                var base = new BrowserVirtualPage(r.url(), virtual.preview());
                return response("text/css", BrowserStyleUrls.rewrite(decode(css, r.charset(), false), base::resource).getBytes(StandardCharsets.UTF_8));
            }
            if (!BrowserResourceClient.image(r.mime()) && !r.mime().startsWith("font/")
                    && !r.mime().startsWith("audio/") && !r.mime().startsWith("video/")) {
                r.data().close();
                return ToolWebPane.response(415, "Resource unavailable");
            }
            Map<String, String> headers = new LinkedHashMap<>(headers());
            if (r.length() >= 0) headers.put("Content-Length", Long.toString(r.length()));
            if (r.range() != null && r.status() == 206) headers.put("Content-Range", r.range());
            return new WebResourceResponse(r.mime(), null, r.status(), r.status() == 206 ? "Partial Content" : "OK", headers, r.data());
        } catch (IOException | IllegalArgumentException failed) { return ToolWebPane.response(404, "Resource unavailable"); }
    }

    private static WebResourceResponse response(String mime, byte[] bytes) {
        return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers(), new ByteArrayInputStream(bytes));
    }

    private static Map<String, String> headers() {
        return Map.of("Cache-Control", "no-store", "X-Content-Type-Options", "nosniff", "Referrer-Policy", "no-referrer",
            "X-DNS-Prefetch-Control", "off", "Content-Security-Policy", "sandbox; default-src 'none'");
    }

    private static String decode(byte[] bytes, String encoding, boolean html) {
        if (encoding.isEmpty() && html) {
            var meta = META_CHARSET.matcher(new String(bytes, 0, Math.min(8192, bytes.length), StandardCharsets.ISO_8859_1));
            if (meta.find()) encoding = meta.group(1);
        }
        try { return new String(bytes, encoding.isEmpty() ? StandardCharsets.UTF_8 : Charset.forName(encoding)); }
        catch (IllegalArgumentException invalid) { return new String(bytes, StandardCharsets.UTF_8); }
    }

    public static String rewriteHtmlForTest(String source, BrowserVirtualPage page) throws IOException {
        return rewrite(source == null ? "" : source, page);
    }

    // Rewrite only common resource attributes. The thin host then parses in an inert template and rebuilds an
    // independent HTML allowlist; raw HTML from this mapper is never loaded as a page. CSP is a separate gate.
    private static String rewrite(String source, BrowserVirtualPage page) throws IOException {
        var out = new StringBuilder(source.length());
        for (int i = 0; i < source.length();) {
            char c = source.charAt(i);
            if (c != '<' || i + 1 == source.length() || !Character.isLetter(source.charAt(i + 1))) { out.append(c); i++; continue; }
            int end = tagEnd(source, i);
            if (end < 0) { out.append(source, i, source.length()); break; }
            int nameEnd = i + 1;
            while (nameEnd < end && (Character.isLetterOrDigit(source.charAt(nameEnd)) || source.charAt(nameEnd) == '-')) nameEnd++;
            String tag = source.substring(i + 1, nameEnd).toLowerCase(Locale.ROOT);
            if (tag.equals("style")) {
                int close = closeTag(source, end + 1, "</style");
                if (close < 0) break;
                out.append("<style>").append(BrowserStyleUrls.rewrite(source.substring(end + 1, close), page::resource));
                i = close;
            } else if (tag.equals("script")) {
                int close = closeTag(source, end + 1, "</script");
                if (close < 0) break;
                int stop = source.indexOf('>', close);
                if (stop < 0) break;
                i = stop + 1;
            } else {
                if (end - i > 512 * 1024) throw new IOException("HTML tag limit");
                out.append('<').append(tag);
                var attrs = ATTR.matcher(source).region(nameEnd, end);
                while (attrs.find()) {
                    String name = attrs.group(1).toLowerCase(Locale.ROOT);
                    if (name.equals("data-hachimia-link")) continue;
                    String value = attrs.group(2) != null ? attrs.group(2) : attrs.group(3) != null ? attrs.group(3) : attrs.group(4);
                    if (value == null) { out.append(' ').append(name); continue; }
                    if (name.equals("src") || name.equals("poster") || name.equals("href") && tag.equals("link")) {
                        value = escape(page.resource(decodeAmp(value)));
                    } else if (name.equals("href") && tag.equals("a")) {
                        name = "data-hachimia-link";
                        if (page.preview() != null && !value.startsWith("#")) continue;
                        value = escape(decodeAmp(value));
                    } else if (name.equals("style")) {
                        value = escape(BrowserStyleUrls.rewrite(decodeAmp(value).replace("&quot;", "\""), page::resource));
                    } else value = value.replace("\"", "&quot;");
                    out.append(' ').append(name).append("=\"").append(value).append('"');
                }
                out.append('>'); i = end + 1;
            }
            if (out.length() > MAX_BODY) throw new IOException("HTML output limit");
        }
        return out.toString();
    }

    private static int tagEnd(String src, int start) {
        char quoted = '\0';
        for (int i = start; i < src.length(); i++) {
            char c = src.charAt(i);
            if (quoted != '\0') { if (c == quoted) quoted = '\0'; }
            else if (c == '"' || c == '\'') quoted = c;
            else if (c == '>') return i;
        }
        return -1;
    }

    private static int closeTag(String text, int from, String name) {
        for (int at = text.indexOf('<', from); at >= 0; at = text.indexOf('<', at + 1)) {
            if (text.regionMatches(true, at, name, 0, name.length())) return at;
        }
        return -1;
    }

    private static String escape(String value) { return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;"); }
    private static String decodeAmp(String value) { return value.replace("&amp;", "&").replace("&#38;", "&"); }
}
