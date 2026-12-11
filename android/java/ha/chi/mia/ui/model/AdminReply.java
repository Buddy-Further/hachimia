package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import ha.chi.mia.ui.model.AdminRequest.Op;

/** Display projections. In particular: no upstream OAuth URL, key tails, headers, CLI output or raw errors. */
public final class AdminReply {
    private static final Set<String> ERRORS = Set.of("busy", "not_repo", "no_identity", "no_upstream", "no_remote", "conflict",
        "merge_partial", "write_failed", "save_failed", "diverged", "rejected", "forbidden", "no such job");
    private static final Set<String> SKILL_SOURCES = Set.of("claude", "antigravity", "agents");
    private AdminReply() {}

    public static String error(int status, Map<String, Object> m) {
        if ("diverged".equals(m.get("code"))) return "diverged";
        Object raw = m.get("error");
        if (raw instanceof String code && ERRORS.contains(code)) return code;
        if (status == 404) return "unavailable";
        if (status == 401 || status == 403) return "forbidden";
        if (status == 409) return "conflict";
        return "failed";
    }
    public static Map<String, Object> view(Op op, Map<String, Object> m) {
        return switch (op) {
            case PROJECTS -> Map.of("projects", projects(m.get("projects")), "colors", strings(m.get("colors"), 12, 7));
            case PROJECT_DETAIL -> Map.of("project", project(m.get("project")), "mcp", strings(m.get("mcp"), 60, 100),
                "files", rows(m.get("files"), 40, "name", "dir"), "sessions", MiniJson.asArr(m.get("sessions")).size(),
                "memory", MiniJson.asArr(m.get("memory")).size());
            case PROJECT_INSTRUCTIONS -> scalars(m, AdminValues.TEXT_MAX + 1, "text", "exists");
            case TASKS -> schedule(m);
            case TASK_DETAIL -> Map.of("task", task(m.get("task")), "runs", rows(m.get("runs"), 100, "at", "st", "cost", "ms"),
                "running", MiniJson.bool(m, "running", false));
            case TASK_PREVIEW -> Map.of("next", times(m.get("next"), 2));
            case TASK_RUN -> scalars(m, 80, "queued");
            case MCP_LIST -> Map.of("items", rows(m.get("items"), 300, "name", "ok", "user", "cloud", "disabled"));
            case MCP_GET -> mcp(m);
            case PLUGINS -> Map.of("installed", rows(m.get("installed"), 300, "id", "version", "scope", "enabled"));
            case SKILLS -> Map.of("items", skills(m.get("items")));
            case GIT_STATUS -> gitStatus(m);
            case GIT_DIFF -> Map.of("diff", clip(MiniJson.str(m, "diff", ""), 192 * 1024),
                "truncated", MiniJson.bool(m, "truncated", false) || MiniJson.str(m, "diff", "").length() > 192 * 1024);
            case GIT_LOG -> Map.of("commits", rows(m.get("commits"), 40, "hash", "short", "author", "at", "subject", "refs"),
                "more", MiniJson.bool(m, "more", false));
            case GIT_SHOW -> with(m, 4096, "files", gitRows(m.get("files"), 200, "path", "orig", "status", "add", "del"), "hash", "author", "at", "message");
            case GIT_BRANCHES -> Map.of("local", rows(m.get("local"), 200, "name", "current", "ahead", "behind", "upstream", "gone"),
                "remote", rows(m.get("remote"), 200, "name", "upstream"));
            case GIT_COMMIT -> scalars(m, 64, "hash");
            case PROVIDERS -> Map.of("active", clip(MiniJson.str(m, "active", ""), 64),
                "providers", rows(m.get("providers"), 20, "id", "label", "labelEn", "hasKey", "login", "custom", "plainHttp"));
            case LOGIN_STATUS, LOGIN_START -> loginStatus(m);
            case LOGIN_QUOTA_REFRESH -> loginQuota(m);
            case ARCHIVE_INFO -> scalars(m, 80, "have");
            case ARCHIVE_LIST, ARCHIVE_UNLOCK -> with(m, 1024, "entries", rows(m.get("entries"), 500, "name", "dir", "link", "size"),
                "needPassword", "wrongPassword", "encrypted", "count", "total", "truncated");
            case ARCHIVE_EXTRACT, ARCHIVE_JOB -> scalars(m, 80, "state", "pct", "files", "wrongPassword");
            case USAGE_CSV, USAGE_POSTER -> scalars(m, 1024, "file");
            case DIAGNOSTICS, DIAGNOSTICS_RUN -> diagnostics(m);
            default -> Map.of();
        };
    }

    public static List<String> risks(Map<String, Object> reply) {
        // The gateway's fingerprint covers full config values. Present hook names and key names, not possibly secret values.
        var safe = new ArrayList<String>();
        for (String risk : strings(reply.get("risks"), 20, 300)) {
            String r = risk.split(" = ", 2)[0].replaceAll("[\\p{Cc}\\p{Cf}]", " ");
            r = r.replaceAll("(?i)(token|password|secret|api[_-]?key|authorization)[^ ]*", "$1…");
            safe.add(r);
        }
        return List.copyOf(safe);
    }
    private static Map<String, Object> diagnostics(Map<String, Object> m) {
        var out = with(m, 80, "failCount", MiniJson.asArr(m.get("fail")).size(), "at", "running", "supported", "pass", "stale");
        if (m.get("error") instanceof String s && !s.trim().isEmpty()) out.put("lastError", true);
        return out;
    }
    private static Map<String, Object> schedule(Map<String, Object> m) {
        var budget = MiniJson.asObj(m.get("budget"));
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (Object t : MiniJson.asArr(m.get("tasks"))) {
            if (tasks.size() == 500) break;
            // Fetch prompt only on task detail, not up to 500 × 8 KB when browsing the list.
            tasks.add(task(t, false));
        }
        return Map.of("tasks", tasks, "missed", rows(m.get("missed"), 500, "taskId", "at"),
            "allowLogin", MiniJson.bool(m, "allowLogin", false), "budget", scalars(budget, 80, "daily", "today"),
            "running", strings(m.get("running"), 500, 64));
    }
    private static Map<String, Object> task(Object value) { return task(value, true); }
    private static Map<String, Object> task(Object value, boolean detail) {
        var m = MiniJson.asObj(value);
        var out = new LinkedHashMap<>(scalars(m, 120, "id", "name", "on", "nextAt", "pausedUntil", "skipNext", "limitMin",
            "limitCost", "projectId", "missed", "runs", "perm"));
        var f = MiniJson.asObj(m.get("freq"));
        out.put("freq", with(f, 100, "days", times(f.get("days"), 7), "kind", "time", "day", "hours", "from", "to", "date", "cron"));
        if (detail) out.put("prompt", clip(MiniJson.str(m, "prompt", ""), 8000));
        return out;
    }
    private static List<Map<String, Object>> projects(Object value) {
        var list = new ArrayList<Map<String, Object>>();
        for (Object e : MiniJson.asArr(value)) {
            if (list.size() == 1000) break;
            list.add(project(e));
        }
        return list;
    }
    private static Map<String, Object> loginStatus(Map<String, Object> m) {
        var out = with(m, 120, "canOpen", !AdminValues.oauthUrl(m.get("url")).isEmpty(),
            "loggedIn", "pending", "waitingCode", "codeSent", "alreadyLoggedIn", "plan", "method", "unknown", "stale");
        var limits = quotaLimits(m.get("limits"));
        if (!limits.isEmpty()) out.put("limits", limits);
        return out;
    }
    private static Map<String, Object> loginQuota(Map<String, Object> m) {
        var out = scalars(m, 120, "loggedIn", "plan", "method", "unknown", "stale");
        var limits = quotaLimits(m.get("limits"));
        if (!limits.isEmpty()) out.put("limits", limits);
        return out;
    }
    private static Map<String, Object> quotaLimits(Object value) {
        var src = MiniJson.asObj(value);
        if (src.isEmpty()) return Map.of();
        var out = scalars(src, 64, "at", "stale", "credits");
        var fh = quotaBucket(src.get("fiveHour"));
        if (!fh.isEmpty()) out.put("fiveHour", fh);
        var sd = quotaBucket(src.get("sevenDay"));
        if (!sd.isEmpty()) out.put("sevenDay", sd);
        var groups = new ArrayList<Map<String, Object>>();
        for (Object item : MiniJson.asArr(src.get("groups"))) {
            if (groups.size() == 8) break;
            var gm = MiniJson.asObj(item);
            if (gm.isEmpty()) continue;
            var g = scalars(gm, 64, "key", "shortName", "name");
            var gFh = quotaBucket(gm.get("fiveHour"));
            if (!gFh.isEmpty()) g.put("fiveHour", gFh);
            var gSd = quotaBucket(gm.get("sevenDay"));
            if (!gSd.isEmpty()) g.put("sevenDay", gSd);
            if (g.containsKey("fiveHour") || g.containsKey("sevenDay")) groups.add(g);
        }
        if (!groups.isEmpty()) out.put("groups", groups);
        return out;
    }
    private static Map<String, Object> quotaBucket(Object value) {
        var b = MiniJson.asObj(value);
        return b.isEmpty() ? Map.of() : scalars(b, 64, "used", "resetsAt");
    }
    private static Map<String, Object> project(Object value) {
        return scalars(MiniJson.asObj(value), 4096, "id", "name", "path", "color", "model", "provider", "effort", "perm", "exists", "sessions", "memory");
    }
    private static Map<String, Object> mcp(Map<String, Object> m) {
        var data = new LinkedHashMap<>(scalars(m, 128, "name", "transport"));
        try {
            if (AdminValues.showMcpEndpoint(m)) data.put("endpoint", AdminValues.mcpEndpoint(m.get("target")));
        } catch (IllegalArgumentException e) { /* Never show stdio argv or credential-bearing URL components. */ }
        return data;
    }
    private static Map<String, Object> gitStatus(Map<String, Object> m) {
        var o = new LinkedHashMap<>(scalars(m, 1024, "root", "dir", "branch", "upstream", "ahead", "behind", "notRepo", "truncated"));
        var files = gitRows(m.get("files"), 1000, "path", "orig", "staged", "kind", "x", "y", "add", "del", "binary");
        o.put("files", files);
        if (MiniJson.asArr(m.get("files")).size() > files.size()) o.put("filtered", true);
        return o;
    }
    private static List<Map<String, Object>> gitRows(Object source, int max, String... keys) {
        var files = new ArrayList<Map<String, Object>>();
        for (Object f : MiniJson.asArr(source)) {
            if (files.size() == max) break;
            var file = MiniJson.asObj(f);
            try {
                AdminValues.relative(file.get("path"), false, false);
                if (file.get("orig") != null) AdminValues.relative(file.get("orig"), false, false);
                files.add(scalars(file, 1024, keys));
            } catch (IllegalArgumentException blocked) { /* Do not expose known credential paths to tool actions. */ }
        }
        return files;
    }
    private static List<Map<String, Object>> skills(Object value) {
        var list = new ArrayList<Map<String, Object>>();
        for (Object row : MiniJson.asArr(value)) {
            if (list.size() == 300) break;
            if (!(row instanceof Map<?, ?>)) continue;
            var rm = MiniJson.asObj(row);
            var out = scalars(rm, 1024, "dir", "name", "description", "descEn", "component", "orphan", "mode");
            if (rm.get("readonly") instanceof Boolean ro) out.put("readonly", ro);
            if (rm.get("source") instanceof String src && SKILL_SOURCES.contains(src)) out.put("source", src);
            list.add(out);
        }
        return list;
    }
    private static List<Map<String, Object>> rows(Object value, int max, String... keys) {
        var list = new ArrayList<Map<String, Object>>();
        for (Object row : MiniJson.asArr(value)) {
            if (list.size() == max) break;
            if (row instanceof Map<?, ?>) list.add(scalars(MiniJson.asObj(row), 1024, keys));
        }
        return list;
    }
    private static List<String> strings(Object value, int max, int len) {
        var list = new ArrayList<String>();
        for (Object row : MiniJson.asArr(value)) {
            if (list.size() == max) break;
            if (row instanceof String s) list.add(clip(s, len));
        }
        return list;
    }
    private static List<Number> times(Object value, int max) {
        var list = new ArrayList<Number>();
        for (Object row : MiniJson.asArr(value)) {
            if (list.size() == max) break;
            if (row instanceof Number n && Double.isFinite(n.doubleValue())) list.add(n);
        }
        return list;
    }
    private static Map<String, Object> with(Map<String, Object> m, int cap, String key, Object value, String... keys) {
        var out = scalars(m, cap, keys);
        out.put(key, value);
        return out;
    }
    private static Map<String, Object> scalars(Map<String, Object> m, int cap, String... keys) {
        var out = new LinkedHashMap<String, Object>();
        for (String k : keys) {
            Object v = m.get(k);
            if (v instanceof String s) out.put(k, clip(s, cap));
            else if (v instanceof Boolean || v instanceof Number n && Double.isFinite(n.doubleValue())) out.put(k, v);
        }
        return out;
    }
    public static String clip(String s, int cap) {
        if (s.length() <= cap) return s;
        return s.substring(0, Character.isHighSurrogate(s.charAt(cap - 1)) ? cap - 1 : cap);
    }
}
