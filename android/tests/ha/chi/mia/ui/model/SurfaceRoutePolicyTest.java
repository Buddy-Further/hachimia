package ha.chi.mia.ui.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Pure-JVM contract tests for SurfaceRoutePolicy and extended WorkspaceFiles helpers. */
public final class SurfaceRoutePolicyTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void expectThrows(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    public static void main(String[] args) throws IOException {
        Path root = Path.of(System.getProperty("repo.root", ".")).toAbsolutePath().normalize();

        // 1. Center pages & settings categories
        for (String p : List.of("sessions", "projects", "sched", "bookmarks", "usage", "caps", "ext", "help", "changelog")) {
            check(SurfaceRoutePolicy.isCenterPage(p), "center page allowed: " + p);
        }
        check(!SurfaceRoutePolicy.isCenterPage("settings"), "settings is not a center page");
        check(!SurfaceRoutePolicy.isCenterPage("../etc"), "traversal not a center page");
        for (String c : List.of("general", "provider", "claude", "run", "storage", "device", "update", "usage", "trouble")) {
            check(SurfaceRoutePolicy.isSettingsCat(c), "settings cat allowed: " + c);
        }
        check(!SurfaceRoutePolicy.isSettingsCat("unknown"), "unknown settings cat rejected");

        // 2. API allowlist vs strict denylist
        for (String ok : List.of(
            "/api/status", "/api/sessions?limit=150", "/api/projects", "/api/projects/p1/detail",
            "/api/sched", "/api/bookmarks", "/api/usage?days=7", "/api/capabilities", "/api/ext/mcp",
            "/api/settings", "/api/providers", "/api/login/status", "/api/ui", "/api/app/upd_status",
            "/api/storage/scan", "/api/app/dev_status", "/api/priv/status", "/api/app/notify_status",
            "/api/fonts", "/api/trash", "/api/energy", "/api/billing", "/api/reconcile", "/api/models",
            "/api/devkit/modules", "/api/components", "/api/exec-mode", "/api/env-facts", "/api/issue-draft"
        )) {
            check(SurfaceRoutePolicy.isAllowedApi("GET", ok), "allow GET " + ok);
        }
        check(SurfaceRoutePolicy.isAllowedApi("POST", "/api/projects"), "allow POST /api/projects");
        check(SurfaceRoutePolicy.isAllowedApi("POST", "/api/settings"), "allow POST /api/settings");
        check(SurfaceRoutePolicy.isAllowedApi("POST", "/api/login/logout"), "allow POST /api/login/logout");

        for (String denied : List.of(
            "/api/chat", "/api/abort", "/api/events", "/api/native/events", "/api/native/history?id=1",
            "/api/perm/answer", "/api/queue", "/api/queue/promote", "/api/task/stop",
            "/api/term/list", "/api/term/new", "/api/screenshot",
            "/api/projects/../chat", "/api/projects/%2e%2e/chat", "/etc/passwd", "https://evil.test/api/status"
        )) {
            check(!SurfaceRoutePolicy.isAllowedApi("GET", denied), "deny GET " + denied);
            check(!SurfaceRoutePolicy.isAllowedApi("POST", denied), "deny POST " + denied);
        }

        // 3. Stream GET allowlist
        check(SurfaceRoutePolicy.isAllowedStreamGet("/api/file?path=%2Fsdcard%2Fa.png"), "allow stream /api/file");
        check(SurfaceRoutePolicy.isAllowedStreamGet("/api/fonts/file/foo.ttf"), "allow stream /api/fonts/file/");
        check(SurfaceRoutePolicy.isAllowedStreamGet("/api/usage/csv"), "allow stream /api/usage/csv");
        check(!SurfaceRoutePolicy.isAllowedStreamGet("/api/chat"), "deny stream /api/chat");
        check(!SurfaceRoutePolicy.isAllowedStreamGet("/api/sessions"), "deny stream /api/sessions");

        // 4. Web asset resolver
        check("style.css".equals(SurfaceRoutePolicy.resolveWebAsset("/style.css?v=123")), "resolve style.css");
        check("theme.js".equals(SurfaceRoutePolicy.resolveWebAsset("/theme.js")), "resolve theme.js");
        check("help/zh.md".equals(SurfaceRoutePolicy.resolveWebAsset("/help/zh.md")), "resolve help/zh.md");
        check("changelog/zh.md".equals(SurfaceRoutePolicy.resolveWebAsset("/changelog/zh.md")), "resolve changelog/zh.md");
        check(SurfaceRoutePolicy.resolveWebAsset("/../secret.txt") == null, "reject traversal asset");
        check(SurfaceRoutePolicy.resolveWebAsset("/%2e%2e/secret.txt") == null, "reject encoded traversal asset");
        check(SurfaceRoutePolicy.resolveWebAsset("/app/01-core.js") == null, "reject raw app chunk direct load");
        check(SurfaceRoutePolicy.resolveWebAsset("/index.html") == null, "reject raw index.html direct load");
        check(SurfaceRoutePolicy.resolveWebAsset("/layout.js") == null, "reject layout.js in isolated surface");

        // 5. Real index.html patch & real 26-chunk app.js assembly
        Path webDir = root.resolve("gateway/web");
        String indexHtml = Files.readString(webDir.resolve("index.html"), StandardCharsets.UTF_8);
        String patched = SurfaceRoutePolicy.patchIndexHtml(indexHtml);
        check(patched.contains("/surface-boot.js") && patched.contains("/surface-shim.js")
                && patched.contains("/surface-host.css"),
            "patched index.html injects boot, shim, and host CSS");
        check(patched.indexOf("/surface-shim.js") < patched.indexOf("theme.js"),
            "surface-shim.js loads before theme.js");
        check(patched.contains("id=\"pages\"") && patched.contains("id=\"set-ov\"") && patched.contains("id=\"topbar\""),
            "patched index.html keeps pages, settings overlay, and topbar SVG templates");

        List<String> chunks = new ArrayList<>();
        try (Stream<Path> s = Files.list(webDir.resolve("app"))) {
            List<Path> jsFiles = s.filter(p -> p.getFileName().toString().endsWith(".js"))
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
            check(jsFiles.size() >= 20, "found gateway/web/app chunks (" + jsFiles.size() + ")");
            for (Path p : jsFiles) chunks.add(Files.readString(p, StandardCharsets.UTF_8));
        }
        String tail = Files.readString(root.resolve("android/assets/native-surface/surface-bridge-tail.js"), StandardCharsets.UTF_8);
        String assembled = SurfaceRoutePolicy.assembleAppJs(chunks, tail);
        check(!assembled.contains("(async function boot() {"), "auto boot() disabled in assembled surface app.js");
        check(assembled.contains("function __sfEnterPage(") && assembled.contains("window.__ccSurfaceCtrl"),
            "bridge tail appended inside app.js closure");
        check(assembled.trim().endsWith("})();"), "assembled app.js ends with clean IIFE close");

        // 6. Extended WorkspaceFiles helpers
        check(new WorkspaceFiles.Entry("photo.WEBP", false, "other").isImage(), "isImage recognizes webp");
        check(new WorkspaceFiles.Entry("a.png", false, "image").isImage(), "isImage recognizes kind=image");
        check(!new WorkspaceFiles.Entry("main.java", false, "text").isImage(), "java file is not image");
        check(new WorkspaceFiles.Entry("pack.tar.gz", false, "other").isArchive(), "isArchive recognizes gz");
        check(new WorkspaceFiles.Entry("pack.zip", false, "archive").isArchive(), "isArchive recognizes kind=archive");
        check(WorkspaceFiles.listRequest("/sdcard", true).endsWith("&hidden=1"), "listRequest hidden=1");
        check(!WorkspaceFiles.listRequest("/sdcard", false).contains("hidden="), "listRequest default no hidden");
        check(WorkspaceFiles.newFileRequest("/sdcard/a.txt").startsWith("/api/file/new?path="), "newFileRequest");
        check(WorkspaceFiles.mkdirRequest("/sdcard/dir").startsWith("/api/file/mkdir?path="), "mkdirRequest");
        check(WorkspaceFiles.renameRequest("/sdcard/a.txt", "b.txt").contains("&name=b.txt"), "renameRequest");
        check(WorkspaceFiles.deleteRequest("/sdcard/a.txt").startsWith("/api/file/delete?path="), "deleteRequest");
        expectThrows(() -> WorkspaceFiles.renameRequest("/sdcard/a.txt", "../bad"), "reject traversal rename");
        expectThrows(() -> WorkspaceFiles.deleteRequest("relative/path"), "reject relative delete");

        System.out.println("PASS SurfaceRoutePolicyTest (" + passed + " assertions)");
    }
}
