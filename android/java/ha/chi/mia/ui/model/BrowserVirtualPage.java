package ha.chi.mia.ui.model;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Virtual resource paths cannot be used as arbitrary URLs, credentials, or a different preview grant. */
public record BrowserVirtualPage(URI source, URI preview) {
    private static final String PREFIX = "/api/resource/";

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
        String trimmed = value.trim();
        String encoded = trimmed.indexOf(' ') >= 0 ? trimmed.replace(" ", "%20") : trimmed;
        try { return ToolBrowserPolicy.webUrl(source.resolve(encoded).toASCIIString()); }
        catch (IllegalArgumentException invalid) { return null; }
    }
}
