package ha.chi.mia.ui.model;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

import ha.chi.mia.ui.model.AdminRequest.Call;
import ha.chi.mia.ui.model.AdminRequest.Op;

/** Offline contract tests: typed routes, bounded arguments, sensitive response projection and usage exports. */
public final class ToolAdminContractTest {
    private static final String WS = "/workspace/active repo";
    private static int checks;

    public static void main(String[] ignored) {
        projectsAndSchedules();
        gitAndFileScope();
        privateData();
        usage();
        System.out.println("PASS ToolAdminContractTest (" + checks + " assertions)");
    }

    private static void projectsAndSchedules() {
        var list = route("PROJECTS", Map.of());
        eq("GET", list.method()); eq("/api/projects", list.path()); need(!list.requiresConfirmation());
        rejects(() -> route("/api/chat", Map.of()));
        rejects(() -> route("PROJECTS", Map.of("method", "POST", "path", "/api/chat")));
        rejects(() -> route("PROJECTS", null));
        rejects(() -> route("PROJECT_DETAIL", Map.of("id", "../providers")));
        rejects(() -> route("PROJECT_DETAIL", Map.of("id", "a%2fb")));
        eq(WS, route("PROJECT_REGISTER", Map.of("name", "example")).body().get("path"));
        rejects(() -> route("PROJECT_REGISTER", Map.of("name", "example", "path", "/outside")));
        eq("/api/projects/abc", route("PROJECT_REMOVE", Map.of("id", "abc")).path());
        rejects(() -> route("PROJECT_REMOVE", Map.of("id", "abc", "withDir", true)));
        eq(Map.of("provider", "gemini-key", "model", ""), route("PROJECT_UPDATE", Map.of("id", "p1", "patch", Map.of("provider", "gemini-key"))).body());
        eq(Map.of("provider", "openai", "model", ""), route("PROJECT_UPDATE", Map.of("id", "p1", "patch", Map.of("provider", "openai"))).body());
        String model200 = "openai/" + "m".repeat(193);
        eq(Map.of("model", model200), route("PROJECT_UPDATE", Map.of("id", "p1", "patch", Map.of("model", model200))).body());
        rejects(() -> route("PROJECT_UPDATE", Map.of("id", "p1", "patch", Map.of("model", "m".repeat(201)))));
        rejects(() -> route("PROJECT_UPDATE", Map.of("id", "p1", "patch", Map.of("perm", "bypassPermissions"))));
        var f = Map.of("kind", "weekly", "time", "09:30", "days", List.of(1, 3, 7));
        var preview = route("TASK_PREVIEW", Map.of("freq", f));
        eq("/api/sched/preview", preview.path()); need(!preview.requiresConfirmation());
        var draft = Map.of("name", "Notes", "prompt", "Summarize", "projectId", "p1", "freq", f, "limitMin", 15,
            "limitCost", 1.5, "missed", "ask");
        var create = route("TASK_CREATE", draft);
        need(create.requiresConfirmation()); eq(false, create.body().get("on")); eq("ro", create.body().get("perm"));
        need(!route("TASK_EDIT", Map.of("id", "t1", "task", draft)).body().containsKey("perm"));
        rejects(() -> route("TASK_PREVIEW", Map.of("freq", Map.of("kind", "weekly", "time", "09:30", "days", List.of(1, 1)))));
        rejects(() -> route("TASK_PREVIEW", Map.of("freq", Map.of("kind", "once", "time", "09:30", "date", "2026-02-30"))));
        rejects(() -> route("TASK_PREVIEW", Map.of("freq", Map.of("kind", "every", "hours", 3, "from", "23:59", "to", "01:00"))));
        rejects(() -> route("TASK_PREVIEW", Map.of("freq", Map.of("kind", "cron", "cron", "@reboot"))));
        rejects(() -> route("TASK_RUN", Map.of("id", "t1", "trial", 1)));
        rejects(() -> route("TASK_BUDGET", Map.of("daily", Double.NaN)));
        need(route("TASK_SUBSCRIPTION", Map.of("on", true)).requiresConfirmation());
        eq(Map.of("id", "plugin@market"), route("PLUGIN_INSTALL", Map.of("id", "plugin@market")).body());
        rejects(() -> route("PLUGIN_INSTALL", Map.of("id", "--source")));
    }

    private static void gitAndFileScope() {
        var diff = route("GIT_DIFF", Map.of("file", "src/a &?#.java", "commit", ""));
        eq("/api/git/diff?dir=%2Fworkspace%2Factive%20repo&file=src%2Fa%20%26%3F%23.java&commit=", diff.path());
        var commit = route("GIT_COMMIT", Map.of("files", List.of("src/a.java"), "message", "Document change"));
        need(commit.requiresConfirmation() && commit.gitTrust()); eq(WS, commit.body().get("dir"));
        need(!commit.toString().contains("Document change"));
        rejects(() -> route("GIT_COMMIT", Map.of("message", "commit everything")));
        rejects(() -> route("GIT_COMMIT", Map.of("message", "m", "files", List.of())));
        rejects(() -> route("GIT_COMMIT", Map.of("message", "m", "files", List.of("src/a", "src/a"))));
        rejects(() -> route("GIT_COMMIT", Map.of("message", "m", "files", List.of("src/a"), "trust", "abcd")));
        rejects(() -> route("GIT_DISCARD", Map.of("file", ".env.production")));
        rejects(() -> route("GIT_DIFF", Map.of("file", "../secret", "commit", "")));
        rejects(() -> route("GIT_STATUS", Map.of("dir", "/other")));
        rejects(() -> AdminRequest.route("GIT_STATUS", Map.of(), ""));
        rejects(() -> route("GIT_SWITCH", Map.of("branch", "--help")));
        for (String b : List.of("../escape", "a//b", "a/.hidden", "a/.lock", "a\\b", "a@{1}", "a:b", "a b"))
            rejects(() -> route("GIT_SWITCH", Map.of("branch", b)));
        eq("feat/中文", route("GIT_SWITCH", Map.of("branch", "feat/中文")).body().get("branch"));
        eq(WS + "/README.md", route("CODE_OPEN", Map.of("file", "README.md")).body().get("path"));
        rejects(() -> route("CODE_SAVE", Map.of("file", "c.js", "text", "x", "force", true)));
        rejects(() -> route("CODE_OPEN", Map.of("file", "//foreign/a.js")));
        rejects(() -> route("CODE_OPEN", Map.of("file", ".git/config.json")));
        rejects(() -> route("CODE_OPEN", Map.of("file", "a/credentials.json")));
        rejects(() -> route("CODE_OPEN", Map.of("file", "a/secret.pem")));
        rejects(() -> route("CODE_SAVE", Map.of("file", "a.txt", "text", "你".repeat(17000))));
        var archive = route("ARCHIVE_LIST", Map.of("file", "out/project.tar.gz", "dir", "src"));
        eq(Map.of("path", WS + "/out/project.tar.gz", "dir", "src"), archive.body());
        need(!archive.requiresConfirmation());
        rejects(() -> route("ARCHIVE_EXTRACT", Map.of("file", "a.zip", "dest", "x", "password", "dummy")));
        rejects(() -> route("ARCHIVE_EXTRACT", Map.of("file", "a.zip", "dest", "../outside")));
        rejects(() -> route("ARCHIVE_JOB", Map.of("id", "foreign")));
        eq("new lines\n你好", AdminValues.composer("new lines\n你好"));
        rejects(() -> AdminValues.composer("x".repeat(4097)));
        rejects(() -> AdminValues.composer("\u0000"));
        rejects(() -> AdminValues.composer("\ud800"));
    }

    private static void privateData() {
        var mcp = route("MCP_ADD", Map.of("name", "notes", "transport", "http", "endpoint", "https://mcp.example.test/service"));
        eq("/api/ext/mcp/add", mcp.path()); need(mcp.requiresConfirmation());
        for (String url : List.of("http://example.test/", "https://127.0.0.1/", "https://[::1]/", "https://user@mcp.example.test/", "https://mcp.example.test/?key=dummy"))
            rejects(() -> route("MCP_ADD", Map.of("name", "notes", "transport", "http", "endpoint", url)));
        rejects(() -> route("MCP_ADD", Map.of("name", "notes", "transport", "stdio", "endpoint", "https://app.example.test/")));
        eq(Map.of("name", "mcp", "transport", "http"), AdminReply.view(Op.MCP_GET, Map.of("name", "mcp", "transport", "http",
            "target", "https://mcp.example.test/path", "headerNames", List.of("Authorization"), "envNames", List.of())));
        eq("https://mcp.example.test/path", AdminReply.view(Op.MCP_GET, Map.of("transport", "http", "target", "https://mcp.example.test/path",
            "headerNames", List.of(), "envNames", List.of())).get("endpoint"));
        String valid = "https://accounts.google.com/o/oauth2/v2/auth?test=1";
        eq(valid, AdminValues.oauthUrl(valid));
        for (String url : List.of("https://accounts.google.com.evil.test/o/oauth2/auth", "https://accounts.google.com@evil.test/o/oauth2/auth",
            "https://accounts.google.com:9020/o/oauth2/auth", "https://antigravity.google/docs", "javascript:fake()")) eq("", AdminValues.oauthUrl(url));
        var status = AdminReply.view(Op.LOGIN_STATUS, Map.of("loggedIn", false, "waitingCode", true, "url", valid,
            "email", "test@example.test", "last", Map.of("output", "private")));
        eq(Map.of("loggedIn", false, "waitingCode", true, "canOpen", true), status);
        var unknownStatus = AdminReply.view(Op.LOGIN_STATUS, Map.of("loggedIn", false, "unknown", true,
            "error", "spawn EACCES secret", "email", "secret@example.test"));
        eq(true, unknownStatus.get("unknown")); eq(false, unknownStatus.get("loggedIn"));
        need(!JsonWriter.stringify(unknownStatus).contains("EACCES"));
        var staleStatus = AdminReply.view(Op.LOGIN_STATUS, Map.of("loggedIn", true, "stale", true, "error", "timeout"));
        eq(true, staleStatus.get("stale")); eq(true, staleStatus.get("loggedIn"));
        need(!JsonWriter.stringify(staleStatus).contains("timeout"));
        var qRef = route("LOGIN_QUOTA_REFRESH", Map.of());
        eq("GET", qRef.method()); eq("/api/login/status?refresh=quota", qRef.path()); need(!qRef.requiresConfirmation());
        rejects(() -> route("LOGIN_QUOTA_REFRESH", Map.of("force", true)));
        var quotaView = AdminReply.view(Op.LOGIN_QUOTA_REFRESH, Map.of("loggedIn", true, "email", "secret@example.test",
            "limits", Map.of("at", 1700000000000L, "stale", true, "staleReason", "raw-error", "email", "secret@example.test",
                "credits", 0, "groups", List.of(Map.of("key", "gemini", "shortName", "Gemini",
                    "fiveHour", Map.of("used", 43.8, "resetsAt", 1700003600L),
                    "sevenDay", Map.of("used", 11.0, "resetsAt", 1700500000L))))));
        need(!JsonWriter.stringify(quotaView).contains("secret@example.test"));
        need(!JsonWriter.stringify(quotaView).contains("raw-error"));
        eq(true, MiniJson.asObj(quotaView.get("limits")).get("stale"));
        eq(1, MiniJson.asArr(MiniJson.asObj(quotaView.get("limits")).get("groups")).size());
        eq(Map.of("providers", List.of(Map.of("id", "gemini-key", "hasKey", true)), "active", ""), AdminReply.view(Op.PROVIDERS, Map.of("providers",
            List.of(Map.of("id", "gemini-key", "hasKey", true, "keyTail", "abcd", "baseUrl", "secret", "apiKey", "dummy")))));
        rejects(() -> route("KEY_SET", Map.of("id", "gemini-key", "apiKey", "dummy")));
        rejects(() -> route("KEY_SET", Map.of("id", "gemini-custom")));
        rejects(() -> route("KEY_SET", Map.of("id", "openai")));
        rejects(() -> route("KEY_SET", Map.of("id", "openai", "apiKey", "dummy")));
        eq(Map.of("id", "openai"), route("KEY_CLEAR", Map.of("id", "openai")).body());
        eq("", route("PROJECT_SAVE_INSTRUCTIONS", Map.of("id", "p1", "text", " \n ")).body().get("text"));
        rejects(() -> route("LOGIN_CODE", Map.of("code", "dummy")));
        rejects(() -> route("LOGIN_OPEN", Map.of("url", valid)));
        eq(List.of("core.sshCommand", "hook: pre-commit"), AdminReply.risks(Map.of("risks", List.of("core.sshCommand = token=dummy", "hook: pre-commit"))));
        eq("failed", AdminReply.error(500, Map.of("message", "do not display", "error", "key=secret")));
        var diagOk = new java.util.LinkedHashMap<String, Object>();
        diagOk.put("supported", true); diagOk.put("running", false); diagOk.put("pass", 38);
        diagOk.put("fail", List.of()); diagOk.put("stale", false); diagOk.put("error", null);
        var diagOkView = AdminReply.view(Op.DIAGNOSTICS, diagOk);
        eq(true, diagOkView.get("supported")); eq(38, diagOkView.get("pass")); eq(0, diagOkView.get("failCount"));
        need(!diagOkView.containsKey("lastError"));
        var diagErrView = AdminReply.view(Op.DIAGNOSTICS, Map.of("supported", true, "running", false, "pass", 0, "fail", List.of("a"), "error", "spawn: EACCES"));
        eq(true, diagErrView.get("lastError")); eq(1, diagErrView.get("failCount"));
        need(!JsonWriter.stringify(diagErrView).contains("EACCES"));
    }

    private static void usage() {
        long now = Instant.parse("2026-06-03T00:04:00Z").toEpochMilli();
        long hour = now / 3600000, quarter = now / 900000;
        var s = AdminUsage.summarize(Map.of("hours", Map.of("" + hour, Map.of("m", 4, "i", 7, "st", Map.of("private", 1)),
                "1", Map.of("m", 1)), "quarters", Map.of("" + quarter, Map.of("m", 2, "o", 9))), ZoneId.of("America/Los_Angeles"), now);
        eq(List.of(new AdminUsage.Day("2026-06-02", 6, 0, 0, 7, 9, 0)), s.days()); need(s.truncated());
        need(s.csv("2026-06").endsWith("2026-06-02,6,0,0,7,9,0\n"));
        need(!JsonWriter.stringify(s.wire()).contains("private"));
        rejects(() -> route("USAGE_POSTER", Map.of("month", "2026-06", "png", Base64.getEncoder().encodeToString(new byte[100]))));
        var png = poster(false);
        eq("hachimia-usage-2026-06.png", route("USAGE_POSTER", Map.of("month", "2026-06", "png", png)).body().get("name"));
        rejects(() -> route("USAGE_POSTER", Map.of("month", "2026-06", "png", poster(true))));
        rejects(() -> route("USAGE_CSV", Map.of("month", "../../tmp")));
        need(route("USAGE_CLEAR", Map.of()).requiresConfirmation());
    }
    private static String poster(boolean metadata) {
        try {
            var output = new ByteArrayOutputStream();
            var binary = new DataOutputStream(output);
            binary.writeLong(0x89504e470d0a1a0aL);
            chunk(binary, "IHDR", new byte[] {0, 0, 0, 8, 0, 0, 0, 8, 8, 6, 0, 0, 0});
            if (metadata) chunk(binary, "tEXt", new byte[] {65, 0, 66});
            byte[] pixels = new byte[8 * (1 + 8 * 4)];
            new java.util.Random(12).nextBytes(pixels);
            for (int i = 0; i < pixels.length; i += 33) pixels[i] = 0;
            var compressed = new ByteArrayOutputStream();
            try (var deflate = new DeflaterOutputStream(compressed)) { deflate.write(pixels); }
            chunk(binary, "IDAT", compressed.toByteArray());
            chunk(binary, "IEND", new byte[0]);
            return Base64.getEncoder().encodeToString(output.toByteArray());
        } catch (IOException impossible) { throw new AssertionError(impossible); }
    }
    private static void chunk(DataOutputStream out, String type, byte[] data) throws IOException {
        var bytes = type.getBytes(StandardCharsets.US_ASCII);
        out.writeInt(data.length); out.write(bytes); out.write(data);
        var crc = new CRC32(); crc.update(bytes); crc.update(data);
        out.writeInt((int) crc.getValue());
    }

    private static Call route(String op, Object args) { return AdminRequest.route(op, args, WS); }
    private static void need(boolean yes) { checks++; if (!yes) throw new AssertionError(); }
    private static void eq(Object expected, Object found) { checks++; if (!expected.equals(found)) throw new AssertionError(expected + " != " + found); }
    private static void rejects(Runnable r) {
        checks++;
        try { r.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("invalid request accepted");
    }
}
