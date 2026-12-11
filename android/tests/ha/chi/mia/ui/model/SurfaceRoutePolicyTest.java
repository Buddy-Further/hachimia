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

        // 7. LiveSnapshot surface encoding & multi-session chat subtitle parity
        LiveStatusModels.ActiveRunInfo otherRun1 = new LiveStatusModels.ActiveRunInfo(
            "r1", "c1", "s-other-1", "hi", "/w", "", 1000L, false, false, "", List.of(), List.of());
        LiveStatusModels.ActiveRunInfo otherRun2 = new LiveStatusModels.ActiveRunInfo(
            "r2", "c2", "s-other-2", "yo", "/w", "", 2000L, false, false, "", List.of(), List.of());
        LiveStatusModels.LiveSnapshot twoOther = new LiveStatusModels.LiveSnapshot(
            List.of(otherRun1, otherRun2), List.of(), List.of(), java.util.Map.of(), 10, "antigravity", "gemini-4-neon", "s-cur");
        java.util.Map<String, Object> encoded = LiveStatusQueries.toSurfaceLiveState(twoOther);
        check(encoded.get("runs") instanceof List<?> runs && runs.size() == 2, "toSurfaceLiveState preserves active runs");
        check(Integer.valueOf(10).equals(encoded.get("maxParallel")), "toSurfaceLiveState preserves maxParallel");

        LiveStatusQueries.ChatSubtitleStatus subOther = LiveStatusQueries.resolveChatSubtitle(
            false, false, false, false, false, true, twoOther, "s-cur", "");
        check(subOther.kind() == LiveStatusQueries.SubtitleKind.OTHER_RUNNING && subOther.count() == 2,
            "resolveChatSubtitle reports OTHER_RUNNING=2 when 2 other sessions are generating");

        LiveStatusModels.PendingPermInfo p1 = new LiveStatusModels.PendingPermInfo(
            "p1", "r1", "Bash", "Bash", "ls", "", "", "", List.of(), false, "", "", false, false, List.of());
        LiveStatusModels.ActiveRunInfo otherPermRun = new LiveStatusModels.ActiveRunInfo(
            "r1", "c1", "s-other-1", "hi", "/w", "", 1000L, false, false, "", List.of(p1), List.of());
        LiveStatusModels.LiveSnapshot snapPerm = new LiveStatusModels.LiveSnapshot(
            List.of(otherPermRun), List.of(), List.of(), java.util.Map.of(), 3, "antigravity", "gemini-4-neon", "s-cur");
        check(LiveStatusQueries.resolveChatSubtitle(false, false, false, false, false, true, snapPerm, "s-cur", "").kind()
                == LiveStatusQueries.SubtitleKind.OTHER_PERM_SESSION,
            "resolveChatSubtitle warns when another session awaits permission");

        LiveStatusModels.ActiveRunInfo draftPermRun = new LiveStatusModels.ActiveRunInfo(
            "r1", "c1", "", "hi", "/w", "", 1000L, false, false, "", List.of(p1), List.of());
        LiveStatusModels.LiveSnapshot snapDraftPerm = new LiveStatusModels.LiveSnapshot(
            List.of(draftPermRun), List.of(), List.of(), java.util.Map.of(), 3, "antigravity", "gemini-4-neon", "s-cur");
        check(LiveStatusQueries.resolveChatSubtitle(false, false, false, false, false, true, snapDraftPerm, "s-cur", "").kind()
                == LiveStatusQueries.SubtitleKind.OTHER_PERM_DRAFT,
            "resolveChatSubtitle warns unsaved draft when only draft runs await permission");

        // 8. Model label fallback & prettyModelName parity
        ComposerModels.SessionModelInfo emptyPinSameProv = new ComposerModels.SessionModelInfo(
            "antigravity", "", "", "xhigh", "xhigh", true, "antigravity", "gemini-4-neon", "xhigh");
        check("gemini-4-neon".equals(emptyPinSameProv.effectiveModelName("gemini-4-neon")),
            "empty session pin falls back to server model");
        check("gemini-4-neon".equals(emptyPinSameProv.effectiveModelName("")),
            "empty session pin falls back to same-provider inherited model");
        ComposerModels.SessionModelInfo crossProvNoDefault = new ComposerModels.SessionModelInfo(
            "custom", "", "", "", "", true, "antigravity", "gemini-4-neon", "");
        check("默认".equals(crossProvNoDefault.effectiveModelName("")),
            "cross-provider empty pin without default does not leak inherited provider model");
        check("Opus 5.5".equals(ComposerModels.prettyModelName("claude-opus-5-5-20260101")),
            "prettyModelName formats claude-opus-5-5 as Opus 5.5");
        check("gemini-4-neon".equals(ComposerModels.prettyModelName("gemini-4-neon")),
            "prettyModelName preserves non-claude model IDs");

        // 9. WorkspaceFiles crumbs, root display, size formatting & JSON size parsing
        var crumbs = WorkspaceFiles.pathSegments("/data/user/0/workspace");
        check(crumbs.size() == 5 && "/".equals(crumbs.get(0).label()) && "/".equals(crumbs.get(0).path()) && !crumbs.get(0).current(),
            "root crumb is / and non-current");
        check("workspace".equals(crumbs.get(4).label()) && "/data/user/0/workspace".equals(crumbs.get(4).path()) && crumbs.get(4).current(),
            "last crumb is current workspace segment");
        var rootOnly = WorkspaceFiles.pathSegments("/");
        check(rootOnly.size() == 1 && rootOnly.get(0).current(), "single root crumb is current");
        check("~".equals(WorkspaceFiles.displayRoot("/sdcard")), "displayRoot shortens /sdcard");
        check("~/Download".equals(WorkspaceFiles.displayRoot("/sdcard/Download")), "displayRoot shortens /sdcard/ subpaths");
        check("/data/work".equals(WorkspaceFiles.displayRoot("/data/work")), "displayRoot preserves non-sdcard paths");
        check("512 B".equals(WorkspaceFiles.formatSize(512)), "formatSize bytes");
        check("2.5 KB".equals(WorkspaceFiles.formatSize(2560)), "formatSize KB");
        check("1.5 MB".equals(WorkspaceFiles.formatSize(1572864)), "formatSize MB");
        var parsedDir = WorkspaceFiles.parseDirectory("{\"path\":\"/w\",\"parent\":\"/\",\"entries\":[{\"name\":\"a.md\",\"dir\":false,\"kind\":\"text\",\"size\":2048}]}");
        check(parsedDir.entries().get(0).size() == 2048L, "parseDirectory parses entry size");

        // 10. Batch 04 #4 & #5: controlled cc.draft:* allowlist & lossless trailing-space paths
        check(SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:/sdcard/notes.md"), "valid draft key accepted");
        check(SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:/workspace/report.txt "), "draft key with trailing space accepted");
        check(!SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:"), "empty draft path rejected");
        check(!SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:relative.txt"), "relative draft path rejected");
        check(!SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:/bad\npath"), "newline in draft key rejected");
        check(!SurfaceRoutePolicy.isSurfaceDraftKey("cc.draft:/bad\0path"), "NUL in draft key rejected");
        check(SurfaceRoutePolicy.isAllowedSurfacePref("cc.draft:/sdcard/notes.md", "a".repeat(200_000)),
            "draft value >64KB within 1.5MB cap accepted");
        check(!SurfaceRoutePolicy.isAllowedSurfacePref("cc.draft:/sdcard/notes.md", "a".repeat(1536 * 1024 + 1)),
            "oversized draft value >1.5MB rejected");
        check(!SurfaceRoutePolicy.isAllowedSurfacePref("cc.profile", "a".repeat(64 * 1024 + 1)),
            "non-draft pref remains capped at 64KB");

        var spacedDir = WorkspaceFiles.parseDirectory(
            "{\"path\":\"/w\",\"parent\":\"/\",\"entries\":["
            + "{\"name\":\"report.txt\",\"dir\":false,\"kind\":\"text\",\"size\":10},"
            + "{\"name\":\"report.txt \",\"dir\":false,\"kind\":\"text\",\"size\":20}"
            + "]}");
        check(spacedDir.entries().size() == 2, "parseDirectory keeps both report.txt and 'report.txt '");
        String pNoSpace = WorkspaceFiles.child(spacedDir.path(), spacedDir.entries().get(0));
        String pWithSpace = WorkspaceFiles.child(spacedDir.path(), spacedDir.entries().get(1));
        check("/w/report.txt".equals(pNoSpace) && "/w/report.txt ".equals(pWithSpace),
            "WorkspaceFiles.child preserves trailing space without trimming");
        check("report.txt ".equals(WorkspaceFiles.name(pWithSpace)),
            "WorkspaceFiles.name preserves trailing space");
        check("/api/file?path=%2Fw%2Freport.txt%20".equals(WorkspaceFiles.fileRequest(pWithSpace)),
            "WorkspaceFiles.fileRequest encodes trailing space as %20");

        // 11. SurfaceCachePolicy: user font IDs, immutable asset classification, font magic MIME, trim & handshake
        check("0123456789ab".equals(SurfaceCachePolicy.extractUserFontId("/api/fonts/file/0123456789ab")),
            "extractUserFontId parses valid 12-hex id");
        check("abcdef012345".equals(SurfaceCachePolicy.extractUserFontId("/api/fonts/file/abcdef012345?v=1")),
            "extractUserFontId strips query string");
        for (String badFont : List.of(
            "/api/fonts/file/ABCDEF012345", "/api/fonts/file/0123456789a", "/api/fonts/file/0123456789abc",
            "/api/fonts/file/../0123456789ab", "/api/fonts/file/0123456789ab/x", "/api/fonts/file/0123456789ab#frag",
            "/api/file?path=/sdcard/a.ttf", "/fonts/hei-400.woff2", ""
        )) {
            check(SurfaceCachePolicy.extractUserFontId(badFont).isEmpty(), "extractUserFontId rejects: " + badFont);
        }

        for (String imm : List.of(
            "/fonts/hei-400.woff2", "/fonts/ccmono.woff", "/api/fonts/file/0123456789ab",
            "/style.css", "/surface-host.css", "/surface-shim.js", "/theme.js",
            "/langs.js", "/i18n.js", "/i18n-apply.js", "/app.js", "/lang-en.js", "/lang-zh-Hant.js",
            "/vendor/katex/katex.min.css", "/mdedit/mdedit.js", "/office/sheet-model.js", "/pdfjs/pdf.min.mjs"
        )) {
            check(SurfaceCachePolicy.isImmutableSurfaceAsset(imm), "immutable surface asset: " + imm);
        }
        for (String dyn : List.of(
            "/surface.html", "/surface-boot.js", "/__surface_ready",
            "/api/file?path=%2Fsdcard%2Fa.txt", "/api/usage/csv", "/api/usage/card",
            "/help/zh.md", "/changelog/zh.json", "/api/fonts/file/not-hex",
            "/fonts/", "/lang-.js", "/lang-../evil.js", "/fonts/../surface.html", ""
        )) {
            check(!SurfaceCachePolicy.isImmutableSurfaceAsset(dyn), "non-immutable surface asset stays no-store: " + dyn);
        }
        check(!SurfaceCachePolicy.isImmutableSurfaceAsset(null), "null path is non-immutable");

        check("font/ttf".equals(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 0x00, 0x01, 0x00, 0x00 }, 4)),
            "detectFontMimeFromHeader detects TrueType 0x00010000");
        check("font/ttf".equals(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 't', 'r', 'u', 'e' }, 4)),
            "detectFontMimeFromHeader detects Apple TrueType 'true'");
        check("font/otf".equals(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 'O', 'T', 'T', 'O' }, 4)),
            "detectFontMimeFromHeader detects OpenType CFF 'OTTO'");
        check("font/woff".equals(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 'w', 'O', 'F', 'F' }, 4)),
            "detectFontMimeFromHeader detects WOFF1 'wOFF'");
        check("font/woff2".equals(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 'w', 'O', 'F', '2' }, 4)),
            "detectFontMimeFromHeader detects WOFF2 'wOF2'");
        check(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 't', 't', 'c', 'f' }, 4).isEmpty(),
            "detectFontMimeFromHeader rejects TTC collection");
        check(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { '<', '!', 'D', 'O' }, 4).isEmpty(),
            "detectFontMimeFromHeader rejects HTML");
        check(SurfaceCachePolicy.detectFontMimeFromHeader(new byte[] { 'O', 'T', 'T' }, 3).isEmpty(),
            "detectFontMimeFromHeader rejects <4 bytes");
        check(SurfaceCachePolicy.detectFontMimeFromHeader(null, 0).isEmpty(),
            "detectFontMimeFromHeader rejects null");

        check(!SurfaceCachePolicy.shouldEvictStandbyOnTrim(5), "RUNNING_MODERATE keeps standby warm");
        check(SurfaceCachePolicy.shouldEvictStandbyOnTrim(10), "RUNNING_LOW evicts standby");
        check(SurfaceCachePolicy.shouldEvictStandbyOnTrim(15), "RUNNING_CRITICAL evicts standby");
        check(!SurfaceCachePolicy.shouldEvictStandbyOnTrim(20), "UI_HIDDEN keeps standby warm for brief app switch");
        check(SurfaceCachePolicy.shouldEvictStandbyOnTrim(40), "BACKGROUND evicts standby");
        check(SurfaceCachePolicy.shouldEvictStandbyOnTrim(60), "MODERATE evicts standby");
        check(SurfaceCachePolicy.shouldEvictStandbyOnTrim(80), "COMPLETE evicts standby");

        check(SurfaceCachePolicy.canReuseStandbyPane(false, true, true, true), "reusable when alive+ready+port+langMatch");
        check(!SurfaceCachePolicy.canReuseStandbyPane(true, true, true, true), "destroyed pane not reusable");
        check(!SurfaceCachePolicy.canReuseStandbyPane(false, false, true, true), "unready pane not reusable");
        check(!SurfaceCachePolicy.canReuseStandbyPane(false, true, false, true), "detached port pane not reusable");
        check(!SurfaceCachePolicy.canReuseStandbyPane(false, true, true, false), "mismatched language pane not reusable");

        check(!SurfaceCachePolicy.shouldAttachPortNow(0, 0, 0, false, false), "no attach before html load");
        check(!SurfaceCachePolicy.shouldAttachPortNow(1, 1, 0, false, false), "no attach before shim ready");
        check(!SurfaceCachePolicy.shouldAttachPortNow(1, 0, 1, false, false), "no attach if shim raced ahead of onPageStarted");
        check(SurfaceCachePolicy.shouldAttachPortNow(1, 1, 1, false, false), "attach when both started & shim ready for seq=1");
        check(!SurfaceCachePolicy.shouldAttachPortNow(1, 1, 1, true, false), "no duplicate attach if port exists");
        check(!SurfaceCachePolicy.shouldAttachPortNow(2, 2, 1, false, false), "reload seq=2 ignores stale shim seq=1");
        check(SurfaceCachePolicy.shouldAttachPortNow(2, 2, 2, false, false), "reload seq=2 attaches once new shim ready");
        check(!SurfaceCachePolicy.shouldAttachPortNow(2, 2, 2, false, true), "destroyed pane never attaches port");

        check(SurfaceCachePolicy.parseReadyPingSeq("/__surface_ready?seq=1") == 1, "parseReadyPingSeq parses seq=1");
        check(SurfaceCachePolicy.parseReadyPingSeq("/__surface_ready?a=0&seq=42&b=1") == 42, "parseReadyPingSeq parses mid-query seq=42");
        for (String badPing : List.of(
            "/__surface_ready", "/__surface_ready?", "/__surface_ready?seq=", "/__surface_ready?seq=0",
            "/__surface_ready?seq=-1", "/__surface_ready?seq=abc", "/__surface_ready?seq=1234567890",
            "/__surface_ready?seq=1#frag", "/__surface_ready?seq=1\n", "/__surface_ready?other=1", ""
        )) {
            check(SurfaceCachePolicy.parseReadyPingSeq(badPing) == -1, "parseReadyPingSeq rejects: " + badPing);
        }
        check(SurfaceCachePolicy.parseReadyPingSeq(null) == -1, "parseReadyPingSeq rejects null");

        System.out.println("PASS SurfaceRoutePolicyTest (" + passed + " assertions)");
    }
}
