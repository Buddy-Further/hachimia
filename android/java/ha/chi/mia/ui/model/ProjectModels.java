package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 纯 JVM 项目管理数据模型与 MiniJson 解码器（对齐 gateway/gw/projects.mjs 与 14-projects-sched.js，零 Android 依赖）。 */
public final class ProjectModels {
    public static final List<String> DEFAULT_COLORS = List.of("#c96442", "#2f6aa8", "#3d7a2a", "#8a5cb8", "#b08a2e", "#2f8a8a", "#b0506e", "#6b7280");
    public static final List<String> DEFAULT_EFFORT_LEVELS = List.of("low", "medium", "high", "xhigh");
    public static final List<String> PERM_MODES = List.of("default", "acceptEdits", "plan", "auto", "dontAsk");
    private static final Pattern HEX_COLOR_RE = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern SLUG_BAD_RE = Pattern.compile("[^a-z0-9\\u4e00-\\u9fa5._-]+");
    private static final Pattern SLUG_EDGE_RE = Pattern.compile("^-+|-+$");
    private static final Pattern GIT_URL_RE = Pattern.compile("^(https?://|git@|ssh://)");

    private ProjectModels() {}

    public record ProjectSummary(String id, String name, String path, String color, String provider, String model, String effort, String perm,
            long created, boolean exists, int sessions, long lastAt, int memory) {
        public ProjectSummary {
            id = UiBlock.safe(id); name = UiBlock.safe(name); path = UiBlock.safe(path); color = sanitizeColor(color);
            provider = UiBlock.safe(provider); model = UiBlock.safe(model); effort = UiBlock.safe(effort); perm = UiBlock.safe(perm);
            created = Math.max(0L, created); sessions = Math.max(0, sessions); lastAt = Math.max(0L, lastAt); memory = Math.max(0, memory);
        }
        public long activityTime() { return lastAt > 0L ? lastAt : created; }
        public ProjectSummary mergePatched(ProjectSummary p) {
            return p == null ? this : new ProjectSummary(id, p.name().isEmpty() ? name : p.name(), path, p.color().isEmpty() ? color : p.color(),
                p.provider(), p.model(), p.effort(), p.perm(), created, exists, sessions, lastAt, memory);
        }
    }
    public record ProjectsListData(List<ProjectSummary> projects, String workspace, List<String> colors) {
        public static final ProjectsListData EMPTY = new ProjectsListData(List.of(), "", DEFAULT_COLORS);
        public ProjectsListData {
            projects = projects == null ? List.of() : List.copyOf(projects); workspace = UiBlock.safe(workspace);
            colors = (colors == null || colors.isEmpty()) ? DEFAULT_COLORS : List.copyOf(colors);
        }
    }
    public record ProjectSession(String id, String title, long mtime, long pinned) {
        public ProjectSession { id = UiBlock.safe(id); title = UiBlock.safe(title); mtime = Math.max(0L, mtime); pinned = Math.max(0L, pinned); }
    }
    public record ProjectFile(String name, boolean dir, long size, String kind) {
        public ProjectFile { name = UiBlock.safe(name); size = Math.max(0L, size); kind = UiBlock.safe(kind); }
    }
    public record MemoryEntry(String file, String name, boolean isIndex, long size, long mtime) {
        public MemoryEntry { file = UiBlock.safe(file); name = UiBlock.safe(name); size = Math.max(0L, size); mtime = Math.max(0L, mtime); }
    }
    public record MemoryContent(String file, String name, boolean isIndex, long size, long mtime, String text) {
        public MemoryContent { file = UiBlock.safe(file); name = UiBlock.safe(name); size = Math.max(0L, size); mtime = Math.max(0L, mtime); text = UiBlock.safe(text); }
    }
    public record SchedFreq(String kind, String time, List<Integer> days, String day, int hours, String from, String to, String date, String cron) {
        public static final SchedFreq EMPTY = new SchedFreq("", "09:00", List.of(), "", 2, "00:00", "23:59", "", "");
        public SchedFreq {
            kind = UiBlock.safe(kind); time = time == null || time.isEmpty() ? "09:00" : time;
            days = days == null ? List.of() : List.copyOf(days); day = UiBlock.safe(day); hours = hours <= 0 ? 2 : hours;
            from = from == null || from.isEmpty() ? "00:00" : from; to = to == null || to.isEmpty() ? "23:59" : to;
            date = UiBlock.safe(date); cron = UiBlock.safe(cron);
        }
    }
    public record SchedTaskBrief(String id, String name, String projectId, boolean on, SchedFreq freq, long nextAt, int runs) {
        public SchedTaskBrief {
            id = UiBlock.safe(id); name = UiBlock.safe(name); projectId = UiBlock.safe(projectId);
            freq = freq == null ? SchedFreq.EMPTY : freq; nextAt = Math.max(0L, nextAt); runs = Math.max(0, runs);
        }
    }
    public record SchedBriefData(List<SchedTaskBrief> tasks, Set<String> sids) {
        public static final SchedBriefData EMPTY = new SchedBriefData(List.of(), Set.of());
        public SchedBriefData {
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
            sids = sids == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(sids));
        }
        public List<SchedTaskBrief> tasksForProject(String projectId) {
            if (projectId == null || projectId.isEmpty() || tasks.isEmpty()) return List.of();
            List<SchedTaskBrief> out = new ArrayList<>();
            for (SchedTaskBrief t : tasks) if (projectId.equals(t.projectId())) out.add(t);
            return out;
        }
    }
    public record ProjectDetail(ProjectSummary project, List<ProjectSession> sessions, List<ProjectFile> files,
            List<String> mcpServers, String mcpFile, List<MemoryEntry> memory, List<SchedTaskBrief> schedTasks) {
        public ProjectDetail {
            sessions = sessions == null ? List.of() : List.copyOf(sessions); files = files == null ? List.of() : List.copyOf(files);
            mcpServers = mcpServers == null ? List.of() : List.copyOf(mcpServers); mcpFile = UiBlock.safe(mcpFile);
            memory = memory == null ? List.of() : List.copyOf(memory); schedTasks = schedTasks == null ? List.of() : List.copyOf(schedTasks);
        }
        public int memoryCount() { return memory.size(); }
        public boolean hasMcpFile() {
            if (!mcpServers.isEmpty()) return true;
            for (ProjectFile f : files) if (!f.dir() && ".mcp.json".equals(f.name())) return true;
            return false;
        }
        public ProjectDetail withProject(ProjectSummary next) { return new ProjectDetail(next, sessions, files, mcpServers, mcpFile, memory, schedTasks); }
        public ProjectDetail withSchedTasks(List<SchedTaskBrief> next) { return new ProjectDetail(project, sessions, files, mcpServers, mcpFile, memory, next); }
    }
    public record ProjectInstr(String text, String path, boolean exists, String error) {
        public ProjectInstr { text = UiBlock.safe(text); path = UiBlock.safe(path); error = UiBlock.safe(error); }
        public boolean hasError() { return !error.isEmpty(); }
    }
    public record CreateProjectData(ProjectSummary project, boolean instrSkipped) {}
    public record ProviderChoice(String id, String label, String labelEn, boolean usable, boolean hidden, String defaultModel) {
        public ProviderChoice { id = UiBlock.safe(id); label = UiBlock.safe(label); labelEn = UiBlock.safe(labelEn); defaultModel = UiBlock.safe(defaultModel); }
        public String displayLabel(boolean preferEn) { return (preferEn && !labelEn.isEmpty()) ? labelEn : (!label.isEmpty() ? label : id); }
    }
    public record ModelChoice(String id, String name) {
        public ModelChoice { id = UiBlock.safe(id); name = UiBlock.safe(name); }
        public String displayName() { return ComposerModels.prettyModelName(id); }
    }
    public record ProviderModelsOption(String provider, String listProvider, String globalProvider,
            List<ProviderChoice> providers, List<ModelChoice> models, List<String> effortLevels) {
        public static final ProviderModelsOption EMPTY = new ProviderModelsOption("", "", "", List.of(), List.of(), DEFAULT_EFFORT_LEVELS);
        public ProviderModelsOption {
            provider = UiBlock.safe(provider); listProvider = UiBlock.safe(listProvider); globalProvider = UiBlock.safe(globalProvider);
            providers = providers == null ? List.of() : List.copyOf(providers); models = models == null ? List.of() : List.copyOf(models);
            effortLevels = effortLevels == null ? List.of() : List.copyOf(effortLevels);
        }
        public List<ProviderChoice> usableProviders() { List<ProviderChoice> out = new ArrayList<>(); for (ProviderChoice p : providers) if (p.usable() && !p.hidden()) out.add(p); return out; }
        public String providerLabel(String id, boolean preferEn) {
            if (id == null || id.isEmpty()) return "";
            for (ProviderChoice p : providers) if (id.equals(p.id())) return p.displayLabel(preferEn);
            return id;
        }
        public List<String> effectiveEffortLevels() { return effortLevels.isEmpty() ? DEFAULT_EFFORT_LEVELS : effortLevels; }
    }

    public static ProjectsListData parseProjectsList(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<ProjectSummary> projects = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("projects"))) { ProjectSummary p = parseProjectSummary(MiniJson.asObj(o)); if (!p.id().isEmpty()) projects.add(p); }
        List<String> colors = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("colors"))) if (o instanceof String s) { String c = sanitizeColor(s); if (!c.isEmpty()) colors.add(c); }
        return new ProjectsListData(projects, MiniJson.str(root, "workspace", ""), colors);
    }
    public static ProjectSummary parseProjectSummary(Map<String, Object> m) {
        if (m == null || m.isEmpty()) return new ProjectSummary("", "", "", "", "", "", "", "", 0L, true, 0, 0L, 0);
        return new ProjectSummary(MiniJson.str(m, "id", ""), MiniJson.str(m, "name", ""), MiniJson.str(m, "path", ""),
            MiniJson.str(m, "color", ""), MiniJson.str(m, "provider", ""), MiniJson.str(m, "model", ""),
            MiniJson.str(m, "effort", ""), MiniJson.str(m, "perm", ""), MiniJson.numTimestampMs(m, "created", 0L),
            MiniJson.bool(m, "exists", true), MiniJson.numInt(m, "sessions", 0),
            MiniJson.numTimestampMs(m, "lastAt", 0L), MiniJson.numInt(m, "memory", 0));
    }
    public static ProjectDetail parseProjectDetail(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        ProjectSummary proj = parseProjectSummary(MiniJson.asObj(root.get("project")));
        List<ProjectSession> sessions = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("sessions"))) {
            Map<String, Object> sm = MiniJson.asObj(o); String sid = MiniJson.str(sm, "id", "");
            if (sid.isEmpty()) continue;
            Object rawPin = sm.get("pinned");
            long pinned = rawPin instanceof Boolean b ? (b ? 1L : 0L) : MiniJson.numTimestampMs(sm, "pinned", 0L);
            sessions.add(new ProjectSession(sid, MiniJson.str(sm, "title", ""), MiniJson.numTimestampMs(sm, "mtime", 0L), pinned));
        }
        List<ProjectFile> files = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("files"))) {
            Map<String, Object> fm = MiniJson.asObj(o); String name = MiniJson.str(fm, "name", "");
            if (!name.isEmpty()) files.add(new ProjectFile(name, MiniJson.bool(fm, "dir", false), MiniJson.numLong(fm, "size", 0L), MiniJson.str(fm, "kind", "")));
        }
        List<String> mcp = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("mcp"))) if (o instanceof String s && !s.isEmpty()) mcp.add(s);
        return new ProjectDetail(proj, sessions, files, mcp, joinPath(proj.path(), ".mcp.json"), parseMemoryEntries(root.get("memory")), List.of());
    }
    public static ProjectInstr parseProjectInstr(String json, String projectPath) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        String p = MiniJson.str(root, "path", "");
        if (p.isEmpty() && projectPath != null && !projectPath.isEmpty()) p = joinPath(projectPath, "CLAUDE.md");
        return new ProjectInstr(MiniJson.str(root, "text", ""), p, MiniJson.bool(root, "exists", false), "");
    }
    public static List<MemoryEntry> parseMemoryList(String json) { return parseMemoryEntries(MiniJson.asObj(MiniJson.parse(json)).get("files")); }
    public static MemoryContent parseMemoryContent(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        return new MemoryContent(MiniJson.str(m, "file", ""), MiniJson.str(m, "name", ""), MiniJson.bool(m, "isIndex", false),
            MiniJson.numLong(m, "size", 0L), MiniJson.numTimestampMs(m, "mtime", 0L), MiniJson.str(m, "text", ""));
    }
    public static ProviderModelsOption parseProviderModels(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        List<ProviderChoice> provs = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("providers"))) {
            Map<String, Object> pm = MiniJson.asObj(o); String id = MiniJson.str(pm, "id", "");
            if (!id.isEmpty()) provs.add(new ProviderChoice(id, MiniJson.str(pm, "label", id), MiniJson.str(pm, "labelEn", ""),
                MiniJson.bool(pm, "usable", false), MiniJson.bool(pm, "hidden", false), MiniJson.str(pm, "defaultModel", "")));
        }
        List<ModelChoice> models = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("models"))) {
            Map<String, Object> mm = MiniJson.asObj(o); String id = MiniJson.str(mm, "id", "");
            if (!id.isEmpty()) models.add(new ModelChoice(id, MiniJson.str(mm, "name", id)));
        }
        List<String> effs = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("effortLevels"))) if (o instanceof String s && !s.isEmpty()) effs.add(s);
        return new ProviderModelsOption(MiniJson.str(m, "provider", ""), MiniJson.str(m, "listProvider", ""),
            MiniJson.str(m, "globalProvider", ""), provs, models, effs);
    }
    public static SchedBriefData parseSchedBrief(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<SchedTaskBrief> tasks = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("tasks"))) {
            Map<String, Object> tm = MiniJson.asObj(o); String id = MiniJson.str(tm, "id", "");
            if (id.isEmpty()) continue;
            Map<String, Object> fm = MiniJson.asObj(tm.get("freq"));
            List<Integer> days = new ArrayList<>();
            for (Object d : MiniJson.asArr(fm.get("days"))) if (d instanceof Number n) days.add(n.intValue());
            Object rawDay = fm.get("day");
            String day = rawDay instanceof String s ? s : (rawDay instanceof Number n ? String.valueOf(n.intValue()) : "");
            SchedFreq freq = new SchedFreq(MiniJson.str(fm, "kind", ""), MiniJson.str(fm, "time", "09:00"), days, day,
                MiniJson.numInt(fm, "hours", 2), MiniJson.str(fm, "from", "00:00"), MiniJson.str(fm, "to", "23:59"),
                MiniJson.str(fm, "date", ""), MiniJson.str(fm, "cron", ""));
            tasks.add(new SchedTaskBrief(id, MiniJson.str(tm, "name", ""), MiniJson.str(tm, "projectId", ""),
                MiniJson.bool(tm, "on", false), freq, MiniJson.numTimestampMs(tm, "nextAt", 0L), MiniJson.numInt(tm, "runs", 0)));
        }
        Set<String> sids = new LinkedHashSet<>();
        for (Object o : MiniJson.asArr(root.get("sids"))) if (o instanceof String s && !s.isEmpty()) sids.add(s);
        return new SchedBriefData(tasks, sids);
    }
    public static CreateProjectData parseCreateProject(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        return new CreateProjectData(parseProjectSummary(MiniJson.asObj(root.get("project"))), MiniJson.bool(root, "instrSkipped", false));
    }
    public static ProjectSummary parsePatchedProject(String json) { return parseProjectSummary(MiniJson.asObj(MiniJson.asObj(MiniJson.parse(json)).get("project"))); }
    public static String parseWherePath(String json) { return MiniJson.str(MiniJson.asObj(MiniJson.parse(json)), "path", ""); }
    private static List<MemoryEntry> parseMemoryEntries(Object raw) {
        List<Object> arr = MiniJson.asArr(raw);
        if (arr.isEmpty()) return List.of();
        List<MemoryEntry> out = new ArrayList<>(arr.size());
        for (Object o : arr) {
            Map<String, Object> m = MiniJson.asObj(o); String file = MiniJson.str(m, "file", "");
            if (!file.isEmpty()) out.add(new MemoryEntry(file, MiniJson.str(m, "name", ""), MiniJson.bool(m, "isIndex", false),
                MiniJson.numLong(m, "size", 0L), MiniJson.numTimestampMs(m, "mtime", 0L)));
        }
        return out;
    }

    public static String sanitizeColor(String color) { return color != null && HEX_COLOR_RE.matcher(color).matches() ? color : ""; }
    public static int parseHexColor(String hex, int fallbackArgb) {
        String c = sanitizeColor(hex); return c.isEmpty() ? fallbackArgb : (0xFF000000 | Integer.parseInt(c.substring(1), 16));
    }
    public static String slugName(String name) {
        String s = SLUG_EDGE_RE.matcher(SLUG_BAD_RE.matcher(name == null ? "" : name.trim().toLowerCase(Locale.ROOT)).replaceAll("-")).replaceAll("");
        return s.isEmpty() ? "project" : (s.length() > 40 ? s.substring(0, 40) : s);
    }
    public static boolean isValidGitUrl(String url) { return url != null && GIT_URL_RE.matcher(url.trim()).find(); }
    public static String joinPath(String base, String child) {
        String b = UiBlock.safe(base), c = UiBlock.safe(child);
        if (b.isEmpty()) return c; if (c.isEmpty()) return b;
        while (b.length() > 1 && b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return "/".equals(b) ? "/" + c : b + "/" + c;
    }
    public static String formatSize(long bytes) {
        if (bytes <= 0L) return "";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1_048_576L) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        if (bytes < 1_073_741_824L) return String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1_073_741_824.0);
    }
    public static String permShortKey(String perm) {
        return switch (perm == null ? "" : perm) {
            case "default" -> "问我"; case "acceptEdits" -> "接受编辑"; case "plan" -> "计划";
            case "auto" -> "自动"; case "dontAsk" -> "不问就拒"; case "bypassPermissions" -> "全部放行"; default -> UiBlock.safe(perm);
        };
    }
    public static String prettyModel(String id) { return ComposerModels.prettyModelName(id); }
    public static String formatProjectSummary(ProjectSummary p, String sessionsText, String timeText, String missingText) {
        List<String> parts = new ArrayList<>(3);
        if (sessionsText != null && !sessionsText.isEmpty()) parts.add(sessionsText);
        if (timeText != null && !timeText.isEmpty()) parts.add(timeText);
        if (p != null && !p.exists() && missingText != null && !missingText.isEmpty()) parts.add(missingText);
        return String.join(" · ", parts);
    }
    public static Map<String, Object> buildPatchBody(String name, String color, String provider, String model, String effort, String perm) {
        Map<String, Object> b = new LinkedHashMap<>();
        if (name != null) b.put("name", name.trim());
        if (color != null) { String c = sanitizeColor(color); if (!c.isEmpty()) b.put("color", c); }
        if (provider != null) b.put("provider", provider); if (model != null) b.put("model", model);
        if (effort != null) b.put("effort", effort); if (perm != null) b.put("perm", perm);
        return b;
    }
    public static Map<String, Object> buildFieldPatch(String key, String value) {
        Map<String, Object> b = new LinkedHashMap<>(); String v = value == null ? "" : value;
        if ("provider".equals(key)) { b.put("provider", v); b.put("model", ""); } else if (key != null && !key.isEmpty()) b.put(key, v);
        return b;
    }
    public static Map<String, Object> buildCreateBody(String name, String mode, String dirPath, String gitUrl, String instr) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("name", name == null ? "" : name.trim()); b.put("mode", mode == null || mode.isEmpty() ? "new" : mode);
        b.put("path", dirPath == null ? "" : dirPath.trim()); b.put("url", gitUrl == null ? "" : gitUrl.trim()); b.put("instr", instr == null ? "" : instr);
        return b;
    }
}
