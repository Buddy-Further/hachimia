package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.AdminReply;
import ha.chi.mia.ui.model.AdminRequest.Call;
import ha.chi.mia.ui.model.AdminRequest.Op;
import ha.chi.mia.ui.model.AdminUsage;
import ha.chi.mia.ui.model.AdminValues;
import ha.chi.mia.ui.model.MiniJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-panel worker state, fixed follow-up requests, secrets and trust proofs never sent to the page. */
public final class ToolAdminClient implements AutoCloseable {
    public record Result(Map<String, Object> data, String error, Trust trust) {
        static Result ok(Map<String, Object> data) { return new Result(data, "", null); }
        static Result error(String error) { return new Result(Map.of(), error, null); }
        @Override public String toString() { return "AdminResult"; }
    }
    public static final class Trust {
        private final String fingerprint;
        private final List<String> risks;
        private Trust(String fingerprint, List<String> risks) { this.fingerprint = fingerprint; this.risks = risks; }
        public List<String> risks() { return risks; }
    }
    private record Edit(String path, double mtime, boolean bom) {}
    private record ProjectInstructions(String route, String text, boolean exists) {}
    private record Archive(String path, boolean encrypted) {}
    private final ToolGatewayClient gateway;
    private Edit edit;
    private ProjectInstructions instructions;
    private Archive archive;
    private String archiveJob = "";
    private String oauth = "";
    private boolean ownsLogin, waitingCode;
    private Call pendingTrust;
    private Trust pendingProof;
    private AdminUsage.Snapshot usage;
    private String gitRoot = "", gitDirectory = "";
    private Set<String> gitPaths = Set.of(), gitCommits = Set.of();
    private String shownCommit = "";
    private Set<String> shownPaths = Set.of();

    public ToolAdminClient(Context context) { gateway = new ToolGatewayClient(context); }

    /** A trust approval is for this exact validated Call and challenge only, not another page request. */
    public Result execute(Call call, String secret, Trust approval) {
        try {
            var op = call.op();
            if (approval != null && (approval != pendingProof || call != pendingTrust || !call.gitTrust())) return Result.error("invalid");
            pendingTrust = null;
            pendingProof = null;
            if (op == Op.LOGIN_OPEN) return oauth.isEmpty() ? Result.error("oauth_unavailable") : Result.ok(Map.of("oauth", oauth));
            if (op == Op.CODE_OPEN) return openCode(str(call.body(), "path"));
            if (op == Op.CODE_SAVE) return saveCode(call.body());
            if (op == Op.USAGE_CSV) return exportCsv(str(call.body(), "month"));
            if (op == Op.GIT_STATUS) clearGit();
            else if (op.name().startsWith("GIT_") && !gitPermitted(call)) return Result.error("git_reload");
            if (op == Op.LOGIN_CODE && (!ownsLogin || !waitingCode)) return Result.error("oauth_unavailable");
            if (op == Op.LOGIN_CANCEL && !ownsLogin) return Result.error("oauth_unavailable");
            if (op == Op.LOGIN_START || op == Op.LOGIN_CANCEL || op == Op.LOGIN_LOGOUT) { oauth = ""; waitingCode = false; ownsLogin = false; }
            if (op == Op.ARCHIVE_LIST || op == Op.ARCHIVE_UNLOCK) archive = null;
            if (op == Op.PROJECT_INSTRUCTIONS) instructions = null;
            if (op == Op.PROJECT_SAVE_INSTRUCTIONS && !instructionsUnchanged(call.path())) return Result.error("changed");

            Map<String, ?> body = call.body();
            String path = call.path();
            if (op == Op.ARCHIVE_JOB) {
                if (archiveJob.isEmpty()) return Result.error("no such job");
                path += "?id=" + archiveJob;
            } else if (op == Op.ARCHIVE_CANCEL) {
                if (archiveJob.isEmpty()) return Result.error("no such job");
                body = Map.of("id", archiveJob);
            } else if (op == Op.ARCHIVE_EXTRACT) {
                if (!archiveJob.isEmpty()) return Result.error("busy");
                if (archive == null || !archive.path().equals(str(body, "path"))) return Result.error("archive_reload");
                if (archive.encrypted() && secret.isEmpty()) return Result.error("archive_password");
                if (!secret.isEmpty()) body = with(body, "password", AdminValues.secret(secret, 512));
            } else if (op == Op.ARCHIVE_UNLOCK) {
                body = with(body, "password", AdminValues.secret(secret, 512));
            } else if (op == Op.KEY_SET) {
                if (!providerAllowed(str(body, "id"))) return Result.error("key_unavailable");
                body = with(body, "apiKey", AdminValues.secret(secret, 2048).trim());
            } else if (op == Op.KEY_CLEAR) {
                body = with(body, "clearKey", true);
            } else if (op == Op.LOGIN_CODE) {
                body = Map.of("code", AdminValues.secret(secret, 2048).trim());
            } else if (op == Op.MCP_EDIT) {
                var prior = gateway.json("GET", "/api/ext/mcp/get?name=" + AdminValues.encode(str(body, "name")), null, 12000);
                var def = prior.object();
                var projected = AdminReply.view(Op.MCP_GET, def);
                // Do not replace stdio or authenticated MCP definitions; those need the main app's credential-aware flow.
                if (!prior.ok() || !Boolean.TRUE.equals(def.get("ok")) || !projected.containsKey("endpoint")) return Result.error("mcp_endpoint");
            }
            if (op == Op.ARCHIVE_LIST || op == Op.ARCHIVE_UNLOCK || op == Op.ARCHIVE_EXTRACT) {
                if (!ordinaryPath(str(body, "path"), false)) return Result.error("archive_changed");
                if (op == Op.ARCHIVE_EXTRACT && !validDest(str(body, "dest"))) return Result.error("archive_changed");
            }
            if (op.name().startsWith("GIT_") && op != Op.GIT_STATUS && !gitSameTarget(call)) return Result.error("git_reload");
            if (approval != null) body = with(body, "trust", approval.fingerprint);
            var reply = gateway.json(call.method(), path, body, timeout(op));
            var data = reply.object();
            if (op == Op.ARCHIVE_JOB && reply.status() == 404) archiveJob = "";
            if (isReplyFailure(op, reply.ok(), data)) {
                if (call.gitTrust() && approval == null && reply.status() == 409 && "untrusted".equals(data.get("error"))) {
                    String fp = MiniJson.str(data, "fp", "");
                    var risks = AdminReply.risks(data);
                    if (fp.matches("[0-9a-f]{24}") && !risks.isEmpty()) {
                        pendingTrust = call;
                        pendingProof = new Trust(fp, risks);
                        return new Result(Map.of(), "trust", pendingProof);
                    }
                }
                return Result.error(AdminReply.error(reply.status(), data));
            }
            if (op == Op.GIT_STATUS) {
                if (MiniJson.bool(data, "notRepo", false)) {
                    String directory = AdminValues.workspace(MiniJson.str(data, "dir", ""));
                    if (!sameFile(query(call.path(), "dir"), Map.of("path", directory))) return Result.error("git_reload");
                    gitDirectory = directory;
                } else {
                    if (hasErrorField(data)) return Result.error(AdminReply.error(reply.status(), data));
                    gitRoot = AdminValues.workspace(MiniJson.str(data, "root", ""));
                    String requested = alias(query(call.path(), "dir")), root = alias(gitRoot);
                    if (!requested.equals(root) && !requested.startsWith(root + "/")) { clearGit(); return Result.error("git_reload"); }
                    gitPaths = gitKeys(AdminReply.view(op, data).get("files"), "path");
                }
            } else if (op == Op.GIT_LOG) {
                gitCommits = gitKeys(data.get("commits"), "hash");
            } else if (op == Op.GIT_SHOW) {
                shownCommit = query(call.path(), "commit");
                shownPaths = gitKeys(AdminReply.view(op, data).get("files"), "path");
            } else if (op.name().startsWith("GIT_") && call.requiresConfirmation() && op != Op.GIT_IDENTITY) {
                clearGit();
            } else if (op == Op.LOGIN_START || op == Op.LOGIN_STATUS) {
                boolean pending = MiniJson.bool(data, "pending", false) || op == Op.LOGIN_START && MiniJson.bool(data, "waitingCode", false);
                ownsLogin = pending && (op == Op.LOGIN_START || ownsLogin);
                oauth = ownsLogin ? AdminValues.oauthUrl(data.get("url")) : "";
                waitingCode = ownsLogin && MiniJson.bool(data, "waitingCode", false) && !MiniJson.bool(data, "codeSent", false);
                var projected = new LinkedHashMap<>(AdminReply.view(op, data));
                projected.put("ownsLogin", ownsLogin);
                projected.put("canOpen", !oauth.isEmpty());
                projected.put("waitingCode", waitingCode);
                return Result.ok(projected);
            } else if (op == Op.LOGIN_CODE) {
                waitingCode = false;
            } else if (op == Op.ARCHIVE_LIST || op == Op.ARCHIVE_UNLOCK) {
                if (!MiniJson.bool(data, "needPassword", false) && !MiniJson.bool(data, "wrongPassword", false)) {
                    archive = new Archive(str(body, "path"), MiniJson.bool(data, "encrypted", false));
                }
            } else if (op == Op.ARCHIVE_EXTRACT) {
                String id = MiniJson.str(data, "id", "");
                if (!id.matches("[a-z0-9]{6,24}")) return Result.error("failed");
                archiveJob = id;
            } else if (op == Op.ARCHIVE_JOB && !"running".equals(data.get("state"))) {
                archiveJob = "";
            } else if (op == Op.USAGE) {
                usage = AdminUsage.summarize(data, ZoneId.systemDefault(), System.currentTimeMillis());
                return Result.ok(usage.wire());
            } else if (op == Op.USAGE_CLEAR || op == Op.USAGE_IMPORT) {
                usage = null;
            } else if (op == Op.PROJECT_INSTRUCTIONS) {
                String text = str(data, "text");
                if (text.getBytes(StandardCharsets.UTF_8).length <= AdminValues.TEXT_MAX) {
                    instructions = new ProjectInstructions(call.path(), text, MiniJson.bool(data, "exists", false));
                }
            } else if (op == Op.PROJECT_SAVE_INSTRUCTIONS) {
                String text = str(body, "text");
                boolean exists = !text.trim().isEmpty();
                String saved = exists ? (text.endsWith("\n") ? text : text + "\n") : "";
                instructions = new ProjectInstructions(call.path(), saved, exists);
            }
            return Result.ok(AdminReply.view(op, data));
        } catch (IOException e) {
            return Result.error(call.requiresConfirmation() ? "uncertain" : "unavailable");
        } catch (RuntimeException e) {
            // No exception (especially JSON, HTTP or CLI error text) is forwarded or logged.
            return Result.error("invalid");
        }
    }

    private boolean instructionsUnchanged(String path) throws IOException {
        var saved = instructions;
        if (saved == null || !path.equals(saved.route())) return false;
        var r = gateway.json("GET", path, null, 10000);
        return r.ok() && saved.text().equals(r.object().get("text")) && saved.exists() == MiniJson.bool(r.object(), "exists", false);
    }

    private boolean providerAllowed(String id) throws IOException {
        var reply = gateway.json("GET", "/api/providers", null, 10000);
        for (Object p : MiniJson.asArr(reply.object().get("providers"))) {
            var data = MiniJson.asObj(p);
            if (id.equals(data.get("id"))) {
                return reply.ok() && Boolean.FALSE.equals(data.get("login")) && Boolean.FALSE.equals(data.get("custom"))
                    && Boolean.FALSE.equals(data.get("plainHttp"));
            }
        }
        return false;
    }

    private boolean ordinaryPath(String path, boolean directory) throws IOException {
        var r = gateway.json("GET", "/api/file/stat?path=" + AdminValues.encode(path), null, 10000);
        var data = r.object();
        return r.ok() && sameFile(path, data) && Boolean.valueOf(directory).equals(data.get("dir"))
            && !MiniJson.bool(data, "readonly", false);
    }
    private boolean validDest(String path) throws IOException {
        return ordinaryPath(path.substring(0, path.lastIndexOf('/')), true);
    }

    private Result openCode(String path) throws IOException {
        edit = null;
        String stat = "/api/file/stat?path=" + AdminValues.encode(path);
        var before = gateway.json("GET", stat, null, 10000);
        var f = before.object();
        if (!before.ok()) return Result.error(AdminReply.error(before.status(), f));
        // Require the requested path itself, not a symlink target elsewhere. Gateway still has final authority.
        if (!sameFile(path, f) || !Boolean.FALSE.equals(f.get("dir")) || MiniJson.bool(f, "readonly", false)) return Result.error("forbidden");
        long size = MiniJson.numLong(f, "size", -1);
        if (size < 0 || size > AdminValues.TEXT_MAX) return Result.error("code_size");
        double mtime = mtime(f);
        if (!(mtime > 0)) return Result.error("failed");
        var read = gateway.stream("/api/file?path=" + AdminValues.encode(path), null, AdminValues.TEXT_MAX);
        if (read.body() == null) return Result.error(AdminReply.error(read.status(), Map.of()));
        byte[] bytes;
        try (InputStream in = read.body()) {
            var out = new ByteArrayOutputStream((int) size);
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1;) {
                if (Thread.currentThread().isInterrupted()) return Result.error("cancelled");
                if (n == 0 || out.size() + n > AdminValues.TEXT_MAX) return Result.error("code_size");
                out.write(buf, 0, n);
            }
            bytes = out.toByteArray();
        }
        if (bytes.length != size || read.length() != size) return Result.error("changed");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException invalid) { return Result.error("code_text"); }
        if (!validLoadedText(text)) return Result.error("code_text");
        var after = gateway.json("GET", stat, null, 10000);
        if (!after.ok() || !sameFile(path, after.object()) || mtime(after.object()) != mtime
                || MiniJson.numLong(after.object(), "size", -1) != size) return Result.error("changed");
        boolean bom = text.startsWith("﻿");
        edit = new Edit(path, mtime, bom);
        return Result.ok(Map.of("text", bom ? text.substring(1) : text));
    }
    private Result saveCode(Map<String, ?> body) throws IOException {
        String path = str(body, "path");
        if (edit == null || !path.equals(edit.path())) return Result.error("changed");
        var current = gateway.json("GET", "/api/file/stat?path=" + AdminValues.encode(path), null, 10000);
        if (!current.ok() || !sameFile(path, current.object()) || mtime(current.object()) != edit.mtime()) return Result.error("changed");
        byte[] bytes = ((edit.bom() ? "﻿" : "") + str(body, "text")).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > AdminValues.TEXT_MAX) return Result.error("code_size");
        var reply = gateway.jsonBytes("POST", "/api/file/save?path=" + AdminValues.encode(path) + "&mtime=" + edit.mtime(),
            bytes, "text/plain; charset=utf-8", 10000);
        if (!reply.ok() || !Boolean.TRUE.equals(reply.object().get("ok"))) {
            return Result.error(reply.status() == 409 ? "changed" : AdminReply.error(reply.status(), reply.object()));
        }
        double modified = mtime(reply.object());
        edit = modified > 0 ? new Edit(path, modified, edit.bom()) : null;
        return Result.ok(Map.of());
    }
    private static boolean validLoadedText(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t') return false;
        }
        return true;
    }
    private static boolean sameFile(String abs, Map<String, ?> f) {
        String canonical = str(f, "path");
        // Android's common workspace and shared-storage aliases; no arbitrary canonical-target substitution.
        return alias(abs).equals(alias(canonical));
    }
    private static String alias(String p) {
        if (p.startsWith("/data/data/")) return "/data/user/0/" + p.substring(11);
        if (p.startsWith("/sdcard/")) return "/storage/emulated/0/" + p.substring(8);
        return p;
    }
    private static double mtime(Map<String, ?> m) {
        Object v = m.get("mtime");
        return v instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : 0;
    }
    private Result exportCsv(String month) throws IOException {
        if (usage == null) return Result.error("unavailable");
        var reply = gateway.json("POST", "/api/usage/csv", Map.of("name", "hachimia-usage-" + month + ".csv", "text", usage.csv(month)), 10000);
        return reply.ok() && Boolean.TRUE.equals(reply.object().get("ok"))
            ? Result.ok(AdminReply.view(Op.USAGE_CSV, reply.object())) : Result.error(AdminReply.error(reply.status(), reply.object()));
    }
    private void clearGit() {
        gitRoot = gitDirectory = shownCommit = "";
        gitPaths = gitCommits = shownPaths = Set.of();
    }
    private boolean gitPermitted(Call call) {
        if (call.op() == Op.GIT_INIT) return !gitDirectory.isEmpty() && gitRoot.isEmpty();
        if (gitRoot.isEmpty()) return false;
        return switch (call.op()) {
            case GIT_COMMIT -> gitPaths.containsAll((List<?>) call.body().get("files"));
            case GIT_DISCARD -> gitPaths.contains(str(call.body(), "file"));
            case GIT_SHOW -> gitCommits.contains(query(call.path(), "commit"));
            case GIT_DIFF -> {
                String file = query(call.path(), "file"), commit = query(call.path(), "commit");
                yield commit.isEmpty() ? gitPaths.contains(file) : shownCommit.equals(commit) && shownPaths.contains(file);
            }
            default -> true;
        };
    }
    private boolean gitSameTarget(Call call) throws IOException {
        // All mutations and filesystem-bearing diffs use the repo the user actually reviewed. The main
        // gateway revalidates it again in the operation and will ask for trust if repo config changed.
        if (!call.requiresConfirmation() && call.op() != Op.GIT_DIFF) return true;
        String cwd = call.body() == null ? query(call.path(), "dir") : str(call.body(), "dir");
        var r = gateway.json("GET", "/api/git/status?dir=" + AdminValues.encode(cwd), null, 65000);
        if (!r.ok()) return false;
        var d = r.object();
        if (call.op() == Op.GIT_INIT) return MiniJson.bool(d, "notRepo", false) && gitDirectory.equals(d.get("dir"));
        if (!gitRoot.equals(d.get("root"))) return false;
        if (call.op() == Op.GIT_COMMIT || call.op() == Op.GIT_DISCARD) {
            var current = gitKeys(AdminReply.view(Op.GIT_STATUS, d).get("files"), "path");
            return call.op() == Op.GIT_COMMIT ? current.containsAll((List<?>) call.body().get("files")) : current.contains(str(call.body(), "file"));
        }
        if (call.op() == Op.GIT_DIFF && query(call.path(), "commit").isEmpty()) {
            return gitKeys(AdminReply.view(Op.GIT_STATUS, d).get("files"), "path").contains(query(call.path(), "file"));
        }
        return true;
    }
    private static Set<String> gitKeys(Object rows, String key) {
        Set<String> out = new HashSet<>();
        for (Object row : MiniJson.asArr(rows)) {
            String v = MiniJson.str(MiniJson.asObj(row), key, "");
            if (!v.isEmpty()) out.add(v);
        }
        return Set.copyOf(out);
    }
    private static String query(String path, String key) {
        String query = path.substring(path.indexOf('?') + 1), prefix = key + "=";
        for (String pair : query.split("&")) if (pair.startsWith(prefix)) {
            try { return java.net.URLDecoder.decode(pair.substring(prefix.length()), "UTF-8"); }
            catch (java.io.UnsupportedEncodingException impossible) { throw new AssertionError("UTF-8 unavailable"); }
        }
        return "";
    }
    public static boolean hasErrorField(Map<String, Object> data) {
        if (data == null) return false;
        Object err = data.get("error");
        if (err == null || Boolean.FALSE.equals(err)) return false;
        return !(err instanceof String s) || !s.trim().isEmpty();
    }
    public static boolean isReplyFailure(Op op, boolean httpOk, Map<String, Object> data) {
        if (!httpOk || data == null || Boolean.FALSE.equals(data.get("ok"))) return true;
        boolean archiveFailureState = op == Op.ARCHIVE_JOB && "error".equals(data.get("state"));
        boolean diagnosticsStatus = (op == Op.DIAGNOSTICS || op == Op.DIAGNOSTICS_RUN)
                && data.get("supported") instanceof Boolean;
        boolean loginStatusPayload = (op == Op.LOGIN_STATUS || op == Op.LOGIN_QUOTA_REFRESH)
                && data.get("loggedIn") instanceof Boolean
                && (Boolean.TRUE.equals(data.get("unknown")) || Boolean.TRUE.equals(data.get("stale")));
        if (hasErrorField(data) && op != Op.GIT_STATUS && !archiveFailureState
                && !diagnosticsStatus && !loginStatusPayload) return true;
        return needsExplicitOk(op) && !Boolean.TRUE.equals(data.get("ok"));
    }
    private static boolean needsExplicitOk(Op op) {
        return switch (op) {
            case PROJECT_CREATE, PROJECT_REGISTER, PROJECT_UPDATE, PROJECT_REMOVE, PROJECT_SAVE_INSTRUCTIONS,
                TASK_CREATE, TASK_EDIT, TASK_TOGGLE, TASK_REMOVE, TASK_RUN, TASK_PAUSE, TASK_MISSED, TASK_BUDGET, TASK_SUBSCRIPTION,
                MCP_ADD, MCP_EDIT, MCP_ENABLE, MCP_DISABLE, MCP_REMOVE, MCP_FORGET, MCP_GET,
                PLUGIN_INSTALL, PLUGIN_ENABLE, PLUGIN_DISABLE, PLUGIN_REMOVE, SKILL_MODE, SKILL_REMOVE,
                GIT_INIT, GIT_SWITCH, GIT_CREATE_BRANCH, GIT_COMMIT, GIT_DISCARD, GIT_IDENTITY, GIT_FETCH, GIT_PULL, GIT_PUSH,
                USAGE_SET, USAGE_IMPORT, USAGE_CLEAR, USAGE_POSTER, KEY_SET, KEY_CLEAR,
                LOGIN_START, LOGIN_CODE, LOGIN_CANCEL, LOGIN_LOGOUT, ARCHIVE_CANCEL, SHARE_LOGS -> true;
            default -> false;
        };
    }
    private static int timeout(Op op) {
        return switch (op) {
            case ARCHIVE_LIST, ARCHIVE_UNLOCK, GIT_DIFF, GIT_LOG, GIT_SHOW, GIT_BRANCHES,
                GIT_STATUS, GIT_COMMIT, GIT_SWITCH, GIT_CREATE_BRANCH, GIT_DISCARD, LOGIN_START, LOGIN_LOGOUT -> 65000;
            case MCP_LIST, MCP_ADD, MCP_EDIT, MCP_ENABLE, MCP_DISABLE, MCP_REMOVE, PLUGINS,
                PLUGIN_INSTALL, PLUGIN_ENABLE, PLUGIN_DISABLE, PLUGIN_REMOVE, USAGE_IMPORT, GIT_FETCH, GIT_PULL, GIT_PUSH -> 185000;
            case SHARE_LOGS -> 80000;
            case LOGIN_QUOTA_REFRESH -> 30000;
            default -> 12000;
        };
    }
    private static Map<String, Object> with(Map<String, ?> m, String key, Object value) {
        var out = new LinkedHashMap<String, Object>(m);
        out.put(key, value);
        return out;
    }
    private static String str(Map<String, ?> m, String key) { return m.get(key) instanceof String s ? s : ""; }
    @Override public void close() { gateway.close(); }
}
