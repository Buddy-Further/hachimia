package ha.chi.mia.ui.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;


/** The only API routing table for the trusted tool page. Incoming JSON contains no method, headers or URL. */
public final class AdminRequest {
    public static final int MAX_WIRE = 256 * 1024;
    public enum Op {
        PROJECTS, PROJECT_DETAIL, PROJECT_INSTRUCTIONS, PROJECT_CREATE, PROJECT_REGISTER, PROJECT_UPDATE, PROJECT_REMOVE, PROJECT_SAVE_INSTRUCTIONS,
        TASKS, TASK_DETAIL, TASK_PREVIEW, TASK_CREATE, TASK_EDIT, TASK_TOGGLE, TASK_REMOVE, TASK_RUN, TASK_PAUSE, TASK_MISSED, TASK_BUDGET, TASK_SUBSCRIPTION,
        MCP_LIST, MCP_GET, MCP_ADD, MCP_EDIT, MCP_ENABLE, MCP_DISABLE, MCP_REMOVE, MCP_FORGET,
        PLUGINS, PLUGIN_INSTALL, PLUGIN_ENABLE, PLUGIN_DISABLE, PLUGIN_REMOVE, SKILLS, SKILL_MODE, SKILL_REMOVE,
        GIT_STATUS, GIT_DIFF, GIT_LOG, GIT_SHOW, GIT_BRANCHES, GIT_INIT, GIT_SWITCH, GIT_CREATE_BRANCH,
        GIT_COMMIT, GIT_DISCARD, GIT_IDENTITY, GIT_FETCH, GIT_PULL, GIT_PUSH,
        USAGE, USAGE_SET, USAGE_IMPORT, USAGE_CLEAR, USAGE_POSTER, USAGE_CSV,
        PROVIDERS, KEY_SET, KEY_CLEAR, LOGIN_STATUS, LOGIN_QUOTA_REFRESH, LOGIN_START, LOGIN_OPEN, LOGIN_CODE, LOGIN_CANCEL, LOGIN_LOGOUT,
        ARCHIVE_INFO, ARCHIVE_LIST, ARCHIVE_UNLOCK, ARCHIVE_EXTRACT, ARCHIVE_JOB, ARCHIVE_CANCEL,
        CODE_OPEN, CODE_SAVE, DIAGNOSTICS, DIAGNOSTICS_RUN, SHARE_LOGS
    }

    public static final class Call {
        private final Op op;
        private final String method, path;
        private final Map<String, ?> body;
        private Call(Op op, String method, String path, Map<String, ?> body) {
            this.op = op;
            this.method = method;
            this.path = path;
            this.body = body;
        }
        public Op op() { return op; }
        public String method() { return method; }
        public String path() { return path; }
        public Map<String, ?> body() { return body; }
        public boolean requiresConfirmation() {
            if ("GET".equals(method)) return false;
            return switch (op) {
                case TASK_PREVIEW, ARCHIVE_LIST, CODE_OPEN -> false;
                default -> true;
            };
        }
        public boolean gitTrust() {
            return switch (op) {
                case GIT_COMMIT, GIT_DISCARD, GIT_SWITCH, GIT_CREATE_BRANCH, GIT_FETCH, GIT_PULL, GIT_PUSH -> true;
                default -> false;
            };
        }
        // Do not let a future logger stringify body, route parameters, or credentials.
        @Override public String toString() { return "AdminCall(" + op.name() + ")"; }
    }

    private AdminRequest() {}

    public record TargetScope(String pinnedWorkspace, String relativePath) {
        public String workspace() { return pinnedWorkspace; }
    }

    /** Derive pinned workspace + relative path for archive/code panel targets; uses parent dir when outside cwd. */
    public static TargetScope resolveTargetScope(String targetPath, String currentWorkspace) {
        if (targetPath == null || targetPath.isEmpty() || !targetPath.startsWith("/")) return new TargetScope("", "");
        String cleanTarget = stripTrailingSlashes(targetPath);
        if (cleanTarget.length() <= 1) return new TargetScope("", "");
        String cleanCwd = currentWorkspace == null ? "" : stripTrailingSlashes(currentWorkspace);
        if (cleanCwd.length() > 1) {
            String rel = relativeIfUnder(cleanTarget, cleanCwd);
            if (!rel.isEmpty()) return new TargetScope(cleanCwd, rel);
            String aliasTarget = aliasPath(cleanTarget);
            String aliasCwd = aliasPath(cleanCwd);
            String aliasRel = relativeIfUnder(aliasTarget, aliasCwd);
            if (!aliasRel.isEmpty()) return new TargetScope(aliasCwd, aliasRel);
        }
        String parent = WorkspaceFiles.parent(cleanTarget);
        String name = WorkspaceFiles.name(cleanTarget);
        if (parent.length() <= 1 || name.isEmpty()) return new TargetScope("", "");
        return new TargetScope(parent, name);
    }

    private static String relativeIfUnder(String target, String root) {
        if (target.length() <= root.length() + 1 || !target.startsWith(root + "/")) return "";
        return target.substring(root.length() + 1);
    }

    private static String stripTrailingSlashes(String p) {
        String s = p.trim();
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String aliasPath(String p) {
        if ("/data/user/0".equals(p)) return "/data/data";
        if (p.startsWith("/data/user/0/")) return "/data/data/" + p.substring(13);
        if ("/storage/emulated/0".equals(p)) return "/sdcard";
        if (p.startsWith("/storage/emulated/0/")) return "/sdcard/" + p.substring(20);
        return p;
    }

    public static Call route(Object operation, Object arguments, String workspace) {
        Op op = operation instanceof Op o ? o : Op.valueOf(AdminValues.text(operation, 40, false, false));
        var a = AdminValues.object(arguments);
        return switch (op) {
            case PROJECTS -> read(op, a, "/api/projects");
            case PROJECT_DETAIL -> get(op, resource(a, "/api/projects/"));
            case PROJECT_INSTRUCTIONS -> get(op, resource(a, "/api/projects/") + "/instr");
            case PROJECT_CREATE, PROJECT_REGISTER -> projectCreate(op, a, workspace);
            case PROJECT_UPDATE -> projectUpdate(op, a);
            case PROJECT_REMOVE -> new Call(op, "DELETE", resource(a, "/api/projects/"), null);
            case PROJECT_SAVE_INSTRUCTIONS -> {
                AdminValues.fields(a, "id", "text");
                String text = AdminValues.bodyText(a.get("text"), AdminValues.TEXT_MAX, true);
                yield new Call(op, "PUT", "/api/projects/" + AdminValues.id(a.get("id")) + "/instr", Map.of("text", text.trim().isEmpty() ? "" : text));
            }
            case TASKS -> read(op, a, "/api/sched");
            case TASK_DETAIL -> get(op, resource(a, "/api/sched/"));
            case TASK_PREVIEW -> {
                AdminValues.fields(a, "freq");
                yield post(op, "/api/sched/preview", Map.of("freq", AdminSchedule.frequency(a.get("freq"))));
            }
            case TASK_CREATE -> {
                var p = new LinkedHashMap<>(AdminSchedule.draft(a));
                p.put("on", false); p.put("perm", "ro");
                yield post(op, "/api/sched", Map.copyOf(p));
            }
            case TASK_EDIT -> {
                AdminValues.fields(a, "id", "task");
                yield new Call(op, "PATCH", "/api/sched/" + AdminValues.id(a.get("id")), AdminSchedule.draft(a.get("task")));
            }
            case TASK_TOGGLE -> {
                AdminValues.fields(a, "id", "on");
                yield new Call(op, "PATCH", "/api/sched/" + AdminValues.id(a.get("id")), Map.of("on", AdminValues.bool(a.get("on"))));
            }
            case TASK_REMOVE -> new Call(op, "DELETE", resource(a, "/api/sched/"), null);
            case TASK_RUN -> {
                AdminValues.fields(a, "id", "trial");
                yield post(op, "/api/sched/" + AdminValues.id(a.get("id")) + "/run", Map.of("trial", AdminValues.bool(a.get("trial"))));
            }
            case TASK_PAUSE -> {
                AdminValues.fields(a, "id", "mode");
                yield post(op, "/api/sched/" + AdminValues.id(a.get("id")) + "/pause", Map.of("mode", AdminValues.oneOf(a.get("mode"), "1d", "1w", "skip", "resume")));
            }
            case TASK_MISSED -> {
                AdminValues.fields(a, "id", "at", "act");
                yield post(op, "/api/sched/missed", Map.of("taskId", AdminValues.id(a.get("id")), "at", AdminValues.integer(a.get("at"), 1, 253402300799999L),
                    "act", AdminValues.oneOf(a.get("act"), "skip", "run")));
            }
            case TASK_BUDGET -> {
                AdminValues.fields(a, "daily");
                yield new Call(op, "PUT", "/api/sched/budget", Map.of("daily", AdminValues.number(a.get("daily"), 0, 1000)));
            }
            case TASK_SUBSCRIPTION -> {
                AdminValues.fields(a, "on");
                yield new Call(op, "PUT", "/api/sched/allow-login", Map.of("on", AdminValues.bool(a.get("on"))));
            }
            case MCP_LIST -> read(op, a, "/api/ext/mcp");
            case MCP_GET -> get(op, "/api/ext/mcp/get?name=" + AdminValues.encode(mcpName(a)));
            case MCP_ADD, MCP_EDIT -> mcpSave(op, a);
            case MCP_ENABLE -> post(op, "/api/ext/mcp/enable", Map.of("name", mcpName(a)));
            case MCP_DISABLE -> post(op, "/api/ext/mcp/disable", Map.of("name", mcpName(a)));
            case MCP_REMOVE -> post(op, "/api/ext/mcp/remove", Map.of("name", mcpName(a)));
            case MCP_FORGET -> post(op, "/api/ext/mcp/forget", Map.of("name", mcpName(a)));
            case PLUGINS -> read(op, a, "/api/ext/plugins");
            case PLUGIN_INSTALL -> plugin(op, a, "/api/ext/plugins/install");
            case PLUGIN_ENABLE -> plugin(op, a, "/api/ext/plugins/enable");
            case PLUGIN_DISABLE -> plugin(op, a, "/api/ext/plugins/disable");
            case PLUGIN_REMOVE -> plugin(op, a, "/api/ext/plugins/uninstall");
            case SKILLS -> read(op, a, "/api/ext/skills");
            case SKILL_MODE -> {
                AdminValues.fields(a, "dir", "mode");
                yield post(op, "/api/ext/skills/mode", Map.of("dir", AdminValues.nameId(a.get("dir")), "mode", AdminValues.oneOf(a.get("mode"), "on", "off", "name-only", "user-invocable-only")));
            }
            case SKILL_REMOVE -> {
                AdminValues.fields(a, "dir");
                yield post(op, "/api/ext/skills/delete", Map.of("dir", AdminValues.nameId(a.get("dir"))));
            }
            case GIT_STATUS, GIT_DIFF, GIT_LOG, GIT_SHOW, GIT_BRANCHES, GIT_INIT, GIT_SWITCH, GIT_CREATE_BRANCH,
                GIT_COMMIT, GIT_DISCARD, GIT_IDENTITY, GIT_FETCH, GIT_PULL, GIT_PUSH -> AdminGit.route(op, a, AdminValues.workspace(workspace));
            case USAGE -> read(op, a, "/api/usage?detail=quarter");
            case USAGE_SET -> {
                AdminValues.fields(a, "off");
                yield post(op, "/api/usage/set", Map.of("off", AdminValues.bool(a.get("off"))));
            }
            case USAGE_IMPORT -> write(op, a, "/api/usage/import");
            case USAGE_CLEAR -> { AdminValues.fields(a); yield post(op, "/api/usage/clear", Map.of("all", true)); }
            case USAGE_POSTER -> {
                AdminValues.fields(a, "month", "png");
                String month = month(a.get("month"));
                yield post(op, "/api/usage/card", Map.of("name", "hachimia-usage-" + month + ".png", "data", AdminUsage.png(a.get("png"))));
            }
            case USAGE_CSV -> {
                AdminValues.fields(a, "month");
                yield post(op, "/api/usage/csv", Map.of("month", month(a.get("month")))); // Native builds CSV from usage snapshot.
            }
            case PROVIDERS -> read(op, a, "/api/providers");
            case KEY_SET, KEY_CLEAR -> {
                AdminValues.fields(a, "id");
                String id = op == Op.KEY_SET ? AdminValues.oneOf(a.get("id"), "gemini-key")
                    : AdminValues.oneOf(a.get("id"), "gemini-key", "gemini-custom", "openai");
                yield post(op, "/api/providers/save", Map.of("id", id));
            }
            case LOGIN_STATUS -> read(op, a, "/api/login/status");
            case LOGIN_QUOTA_REFRESH -> read(op, a, "/api/login/status?refresh=quota");
            case LOGIN_START -> {
                AdminValues.fields(a, "method");
                yield post(op, "/api/login/start", Map.of("method", AdminValues.oneOf(a.get("method"), "personal", "enterprise")));
            }
            case LOGIN_OPEN -> write(op, a, ""); // Native-only external browser action; no URL in the request.
            case LOGIN_CODE -> write(op, a, "/api/login/code");
            case LOGIN_CANCEL -> write(op, a, "/api/login/cancel");
            case LOGIN_LOGOUT -> write(op, a, "/api/login/logout");
            case ARCHIVE_INFO -> read(op, a, "/api/arc/info");
            case ARCHIVE_LIST, ARCHIVE_UNLOCK, ARCHIVE_EXTRACT, ARCHIVE_JOB, ARCHIVE_CANCEL,
                CODE_OPEN, CODE_SAVE -> file(op, a, AdminValues.workspace(workspace));
            case DIAGNOSTICS -> read(op, a, "/api/env-facts");
            case DIAGNOSTICS_RUN -> write(op, a, "/api/env-facts/rerun");
            case SHARE_LOGS -> write(op, a, "/api/app/share_logs");
        };
    }

    private static Call projectCreate(Op op, Map<String, Object> a, String workspace) {
        AdminValues.fields(a, "name");
        String name = AdminValues.trimmed(a.get("name"), 60, false);
        return post(op, "/api/projects", op == Op.PROJECT_REGISTER
            ? Map.of("name", name, "mode", "dir", "path", AdminValues.workspace(workspace)) : Map.of("name", name, "mode", "new"));
    }
    private static Call projectUpdate(Op op, Map<String, Object> a) {
        AdminValues.fields(a, "id", "patch");
        var patch = AdminValues.object(a.get("patch"));
        Set<String> keys = Set.of("name", "color", "provider", "model", "effort");
        AdminValues.need(!patch.isEmpty() && keys.containsAll(patch.keySet()));
        Map<String, Object> safe = new LinkedHashMap<>();
        for (var e : patch.entrySet()) safe.put(e.getKey(), switch (e.getKey()) {
            case "name" -> AdminValues.trimmed(e.getValue(), 60, false);
            case "color" -> AdminValues.match(e.getValue(), 7, "#[0-9a-fA-F]{6}");
            case "provider" -> provider(e.getValue());
            case "model" -> AdminValues.trimmed(e.getValue(), 200, true);
            case "effort" -> AdminValues.oneOf(e.getValue(), "", "low", "medium", "high", "xhigh", "max");
            default -> throw AdminValues.invalid();
        });
        if (safe.containsKey("provider")) safe.put("model", "");
        return new Call(op, "PATCH", "/api/projects/" + AdminValues.id(a.get("id")), Map.copyOf(safe));
    }

    private static Call file(Op op, Map<String, Object> a, String workspace) {
        return switch (op) {
            case ARCHIVE_LIST, ARCHIVE_UNLOCK -> {
                AdminValues.fields(a, "file", "dir");
                yield post(op, "/api/arc/list", Map.of("path", workspace + "/" + AdminValues.archivePath(a.get("file")),
                    "dir", AdminValues.relative(a.get("dir"), true, true)));
            }
            case ARCHIVE_EXTRACT -> {
                AdminValues.fields(a, "file", "dest");
                yield post(op, "/api/arc/extract", Map.of("path", workspace + "/" + AdminValues.archivePath(a.get("file")),
                    "dest", workspace + "/" + AdminValues.relative(a.get("dest"), false, true)));
            }
            case ARCHIVE_JOB -> read(op, a, "/api/arc/job"); // Native appends its own job ID.
            case ARCHIVE_CANCEL -> write(op, a, "/api/arc/cancel");
            case CODE_OPEN -> {
                AdminValues.fields(a, "file");
                yield post(op, "", Map.of("path", workspace + "/" + AdminValues.codePath(a.get("file"))));
            }
            case CODE_SAVE -> {
                AdminValues.fields(a, "file", "text");
                yield post(op, "/api/file/save", Map.of("path", workspace + "/" + AdminValues.codePath(a.get("file")),
                    "text", AdminValues.bodyText(a.get("text"), AdminValues.TEXT_MAX, true)));
            }
            default -> throw AdminValues.invalid();
        };
    }
    private static String provider(Object val) { return AdminValues.oneOf(val, "", "antigravity", "antigravity-enterprise", "gemini-key", "gemini-custom", "openai"); }
    private static String month(Object val) { return AdminValues.match(val, 7, "[0-9]{4}-(?:0[1-9]|1[0-2])"); }
    private static String resource(Map<String, Object> a, String prefix) { AdminValues.fields(a, "id"); return prefix + AdminValues.id(a.get("id")); }
    private static String mcpName(Map<String, Object> a) { AdminValues.fields(a, "name"); return AdminValues.mcpName(a.get("name")); }
    private static Call plugin(Op op, Map<String, Object> a, String path) { AdminValues.fields(a, "id"); return post(op, path, Map.of("id", AdminValues.pluginId(a.get("id")))); }
    private static Call mcpSave(Op op, Map<String, Object> a) {
        AdminValues.fields(a, "name", "transport", "endpoint");
        String name = AdminValues.mcpName(a.get("name")), endpoint = AdminValues.mcpEndpoint(a.get("endpoint"));
        String transport = AdminValues.oneOf(a.get("transport"), "http", "sse");
        return post(op, op == Op.MCP_ADD ? "/api/ext/mcp/add" : "/api/ext/mcp/edit",
            Map.of("name", name, "transport", transport, "target", endpoint));
    }
    static Call read(Op op, Map<String, Object> a, String path) { AdminValues.fields(a); return get(op, path); }
    static Call write(Op op, Map<String, Object> a, String path) { AdminValues.fields(a); return post(op, path, Map.of()); }
    static Call get(Op op, String path) { return new Call(op, "GET", path, null); }
    static Call post(Op op, String path, Map<String, ?> body) { return new Call(op, "POST", path, body); }
}
