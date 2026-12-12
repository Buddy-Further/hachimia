package ha.chi.mia.ui.net;

import android.content.Context;
import android.net.Uri;

import ha.chi.mia.ui.model.CapsModels;
import ha.chi.mia.ui.model.DrawerCodec;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ProjectModels;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * 原生中栏整页网络客户端（Wave 2A：能力清单 / 权限设置 / MCP 状态 / 书签整页；Wave 3A：项目管理接口）。
 * 零 View / WebView 依赖。
 */
public final class NativePagesClient {
    private static final int TIMEOUT_CAPS_MS = 10_000;
    private static final int TIMEOUT_SETTINGS_MS = 8_000;
    private static final int TIMEOUT_MCP_CLI_MS = 28_000;
    private static final int TIMEOUT_PROJECTS_MS = 12_000;
    private static final int TIMEOUT_PROJECT_GIT_MS = 310_000;
    private static final int TIMEOUT_PROJECT_DEL_DIR_MS = 60_000;
    private static final int TIMEOUT_MODELS_MS = 15_000;

    public record CapsResult(boolean ok, CapsModels.CapsData data, String error) {}

    public record PermStateResult(boolean ok, CapsModels.PermState permState, String error) {}

    public record CapsPermBundle(CapsResult caps, PermStateResult perm) {}

    public record ProjectDetailBundle(ProjectDetailResult detail, ProjectInstrResult instr) {}

    public record McpStatusResult(boolean ok, List<CapsModels.McpServer> servers, String rawOut, String error) {}

    public record BookmarksPageResult(boolean ok, List<DrawerModels.BookmarkItem> items, boolean unreadable, String error) {}

    public record ProjectsListResult(boolean ok, ProjectModels.ProjectsListData data, String error) {}

    public record ProjectDetailResult(boolean ok, ProjectModels.ProjectDetail detail, String error) {}

    public record ProjectInstrResult(boolean ok, ProjectModels.ProjectInstr instr, String error) {}

    public record ProjectOpResult(boolean ok, String error) {}

    public record ProjectPatchResult(boolean ok, ProjectModels.ProjectSummary project, String error) {}

    public record ProjectCreateResult(boolean ok, ProjectModels.ProjectSummary project, boolean instrSkipped, String error) {}

    public record ProjectWhereResult(boolean ok, String path, String error) {}

    public record ProjectMemoryListResult(boolean ok, List<ProjectModels.MemoryEntry> files, String error) {}

    public record ProjectMemoryFileResult(boolean ok, ProjectModels.MemoryContent content, String error) {}

    public record BrowseModelsResult(boolean ok, ProjectModels.ProviderModelsOption option, String error) {}

    public record ProjectSchedResult(boolean ok, ProjectModels.SchedBriefData data, String error) {}

    private NativePagesClient() {}

    public static CapsResult fetchCapabilities(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/capabilities", TIMEOUT_CAPS_MS);
        return res.ok() ? parseCapabilitiesBody(res.body()) : new CapsResult(false, null, res.error());
    }

    public static PermStateResult fetchSettingsPermState(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/settings", TIMEOUT_SETTINGS_MS);
        return res.ok() ? parseSettingsPermBody(res.body()) : new PermStateResult(false, null, res.error());
    }

    /** 并行拉取能力清单与权限设置，避免能力页首开串行等待两个独立 GET。 */
    public static CapsPermBundle fetchCapabilitiesAndPerm(Context ctx) {
        return fetchCapabilitiesAndPermWith(() -> fetchCapabilities(ctx), () -> fetchSettingsPermState(ctx), null);
    }

    static CapsPermBundle fetchCapabilitiesAndPermWith(
        Supplier<CapsResult> capsCall, Supplier<PermStateResult> permCall, ExecutorService exec
    ) {
        var pair = ParallelNet.pair(exec,
            capsCall, () -> new CapsResult(false, null, "?"),
            permCall, () -> new PermStateResult(false, null, "?"));
        return new CapsPermBundle(pair.first(), pair.second());
    }

    public static McpStatusResult fetchMcpListStatus(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/cli?cmd=" + Uri.encode("mcp list"), TIMEOUT_MCP_CLI_MS);
        return res.ok() ? parseMcpListBody(res.body()) : new McpStatusResult(false, List.of(), "", res.error());
    }

    public static BookmarksPageResult fetchBookmarksPage(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/bookmarks", TIMEOUT_CAPS_MS);
        return res.ok() ? parseBookmarksPageBody(res.body()) : new BookmarksPageResult(false, List.of(), false, res.error());
    }

    /** 纯 JVM 可测：解析 /api/capabilities 响应体。 */
    public static CapsResult parseCapabilitiesBody(String body) {
        try {
            return new CapsResult(true, CapsModels.parseCapabilities(body), "");
        } catch (Exception e) {
            return new CapsResult(false, null, e.getMessage() == null ? "parse error" : e.getMessage());
        }
    }

    /** 纯 JVM 可测：解析 /api/settings 权限字段。 */
    public static PermStateResult parseSettingsPermBody(String body) {
        try {
            return new PermStateResult(true, CapsModels.parseSettingsPermState(body), "");
        } catch (Exception e) {
            return new PermStateResult(false, null, e.getMessage() == null ? "parse error" : e.getMessage());
        }
    }

    /** 纯 JVM 可测：解析 /api/cli?cmd=mcp%20list 响应体。 */
    public static McpStatusResult parseMcpListBody(String body) {
        try {
            CapsModels.CliOutput cli = CapsModels.parseCliOutput(body);
            List<CapsModels.McpServer> servers = CapsModels.parseMcpListOutput(cli.out());
            if ((cli.code() != 0 || cli.timeout()) && servers.isEmpty()) {
                String outTrim = cli.out().trim();
                if (outTrim.length() > 200) outTrim = outTrim.substring(0, 200) + "…";
                String err = !cli.err().isEmpty() ? cli.err()
                    : (cli.timeout() ? "timeout" : (!outTrim.isEmpty() ? outTrim : ("exit " + cli.code())));
                return new McpStatusResult(false, List.of(), cli.out(), err);
            }
            return new McpStatusResult(true, servers, cli.out(), "");
        } catch (Exception e) {
            return new McpStatusResult(false, List.of(), "", e.getMessage() == null ? "parse error" : e.getMessage());
        }
    }

    /** 纯 JVM 可测：解析 /api/bookmarks 响应体（保留 unreadable 标记）。 */
    public static BookmarksPageResult parseBookmarksPageBody(String body) {
        try {
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(body));
            boolean unreadable = MiniJson.bool(root, "unreadable", false);
            return new BookmarksPageResult(true, DrawerCodec.parseBookmarks(body), unreadable, "");
        } catch (Exception e) {
            return new BookmarksPageResult(false, List.of(), false, e.getMessage() == null ? "parse error" : e.getMessage());
        }
    }

    // ── Wave 3A：项目管理接口（对齐 gateway/gw/projects.mjs、models.mjs、sched.mjs） ──

    public static ProjectsListResult fetchProjectsList(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects", TIMEOUT_PROJECTS_MS);
        return res.ok() ? parseProjectsListBody(res.body()) : new ProjectsListResult(false, ProjectModels.ProjectsListData.EMPTY, safeErr(res.error()));
    }

    public static ProjectDetailResult fetchProjectDetail(Context ctx, String id) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id), TIMEOUT_PROJECTS_MS);
        return res.ok() ? parseProjectDetailBody(res.body()) : new ProjectDetailResult(false, null, safeErr(res.error()));
    }

    public static ProjectInstrResult fetchProjectInstr(Context ctx, String id) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id) + "/instr", TIMEOUT_PROJECTS_MS);
        if (!res.ok()) {
            String err = safeErr(res.error());
            return new ProjectInstrResult(false, new ProjectModels.ProjectInstr("", "", false, err), err);
        }
        return parseProjectInstrBody(res.body(), "");
    }

    /** 并行拉取项目详情与 CLAUDE.md 指令（详情失败时丢弃指令响应，保持原语义）。 */
    public static ProjectDetailBundle fetchProjectDetailBundle(Context ctx, String id) {
        return fetchProjectDetailBundleWith(() -> fetchProjectDetail(ctx, id), () -> fetchProjectInstr(ctx, id), null);
    }

    static ProjectDetailBundle fetchProjectDetailBundleWith(
        Supplier<ProjectDetailResult> detailCall, Supplier<ProjectInstrResult> instrCall, ExecutorService exec
    ) {
        var pair = ParallelNet.pair(exec,
            detailCall, () -> new ProjectDetailResult(false, null, "?"),
            instrCall, () -> new ProjectInstrResult(false, new ProjectModels.ProjectInstr("", "", false, "?"), "?"));
        ProjectDetailResult dr = pair.first();
        ProjectInstrResult ir = (dr != null && dr.ok() && dr.detail() != null) ? pair.second() : null;
        return new ProjectDetailBundle(dr, ir);
    }

    public static ProjectOpResult saveProjectInstr(Context ctx, String id, String text) {
        DevBridgeClient.FetchResult res = DevBridgeClient.putJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id) + "/instr", Map.of("text", text == null ? "" : text), TIMEOUT_PROJECTS_MS);
        return res.ok() ? new ProjectOpResult(true, "") : new ProjectOpResult(false, safeErr(res.error()));
    }

    public static ProjectPatchResult patchProject(Context ctx, String id, Map<String, Object> patchMap) {
        DevBridgeClient.FetchResult res = DevBridgeClient.patchJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id), patchMap == null ? Map.of() : patchMap, TIMEOUT_PROJECTS_MS);
        return res.ok() ? parsePatchProjectBody(res.body()) : new ProjectPatchResult(false, null, safeErr(res.error()));
    }

    public static ProjectCreateResult createProject(Context ctx, Map<String, Object> bodyMap) {
        Map<String, Object> payload = bodyMap == null ? Map.of() : bodyMap;
        int timeoutMs = "git".equals(payload.get("mode")) ? TIMEOUT_PROJECT_GIT_MS : TIMEOUT_PROJECTS_MS;
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/projects", payload, timeoutMs);
        return res.ok() ? parseCreateProjectBody(res.body()) : new ProjectCreateResult(false, null, false, safeErr(res.error()));
    }

    public static ProjectWhereResult previewProjectWhere(Context ctx, String name) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects/where?name=" + enc(name), TIMEOUT_SETTINGS_MS);
        return res.ok() ? parseProjectWhereBody(res.body()) : new ProjectWhereResult(false, "", safeErr(res.error()));
    }

    public static ProjectOpResult deleteProject(Context ctx, String id, boolean withDir) {
        String path = "/api/projects/" + enc(id) + (withDir ? "?withDir=1" : "");
        int timeoutMs = withDir ? TIMEOUT_PROJECT_DEL_DIR_MS : TIMEOUT_PROJECTS_MS;
        DevBridgeClient.FetchResult res = DevBridgeClient.deleteJsonWithAutoRefresh(ctx, path, null, timeoutMs);
        return res.ok() ? new ProjectOpResult(true, "") : new ProjectOpResult(false, safeErr(res.error()));
    }

    public static ProjectMemoryListResult fetchProjectMemoryList(Context ctx, String id) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id) + "/memory", TIMEOUT_PROJECTS_MS);
        return res.ok() ? parseProjectMemoryListBody(res.body()) : new ProjectMemoryListResult(false, List.of(), safeErr(res.error()));
    }

    public static ProjectMemoryFileResult fetchProjectMemoryFile(Context ctx, String id, String file) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/projects/" + enc(id) + "/memory?file=" + enc(file), TIMEOUT_PROJECTS_MS);
        return res.ok() ? parseProjectMemoryFileBody(res.body()) : new ProjectMemoryFileResult(false, null, safeErr(res.error()));
    }

    public static BrowseModelsResult fetchBrowseModels(Context ctx, String providerOrEmpty) {
        String p = providerOrEmpty == null ? "" : providerOrEmpty.trim();
        String path = p.isEmpty() ? "/api/models" : ("/api/models?browse=" + enc(p));
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path, TIMEOUT_MODELS_MS);
        return res.ok() ? parseBrowseModelsBody(res.body()) : new BrowseModelsResult(false, ProjectModels.ProviderModelsOption.EMPTY, safeErr(res.error()));
    }

    public static ProjectSchedResult fetchProjectSchedTasks(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/sched", TIMEOUT_SETTINGS_MS);
        return res.ok() ? parseProjectSchedBody(res.body()) : new ProjectSchedResult(false, ProjectModels.SchedBriefData.EMPTY, safeErr(res.error()));
    }

    /** 纯 JVM 可测：解析 /api/projects 列表响应。 */
    public static ProjectsListResult parseProjectsListBody(String body) {
        try { return new ProjectsListResult(true, ProjectModels.parseProjectsList(body), ""); }
        catch (Exception e) { return new ProjectsListResult(false, ProjectModels.ProjectsListData.EMPTY, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/projects/:id 详情响应。 */
    public static ProjectDetailResult parseProjectDetailBody(String body) {
        try { return new ProjectDetailResult(true, ProjectModels.parseProjectDetail(body), ""); }
        catch (Exception e) { return new ProjectDetailResult(false, null, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/projects/:id/instr 响应。 */
    public static ProjectInstrResult parseProjectInstrBody(String body, String projectPath) {
        try { return new ProjectInstrResult(true, ProjectModels.parseProjectInstr(body, projectPath), ""); }
        catch (Exception e) {
            String err = parseErr(e);
            return new ProjectInstrResult(false, new ProjectModels.ProjectInstr("", projectPath, false, err), err);
        }
    }

    /** 纯 JVM 可测：解析 PATCH /api/projects/:id 响应。 */
    public static ProjectPatchResult parsePatchProjectBody(String body) {
        try { return new ProjectPatchResult(true, ProjectModels.parsePatchedProject(body), ""); }
        catch (Exception e) { return new ProjectPatchResult(false, null, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 POST /api/projects 响应。 */
    public static ProjectCreateResult parseCreateProjectBody(String body) {
        try {
            ProjectModels.CreateProjectData data = ProjectModels.parseCreateProject(body);
            return new ProjectCreateResult(true, data.project(), data.instrSkipped(), "");
        } catch (Exception e) { return new ProjectCreateResult(false, null, false, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/projects/where 响应。 */
    public static ProjectWhereResult parseProjectWhereBody(String body) {
        try { return new ProjectWhereResult(true, ProjectModels.parseWherePath(body), ""); }
        catch (Exception e) { return new ProjectWhereResult(false, "", parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/projects/:id/memory 列表响应。 */
    public static ProjectMemoryListResult parseProjectMemoryListBody(String body) {
        try { return new ProjectMemoryListResult(true, ProjectModels.parseMemoryList(body), ""); }
        catch (Exception e) { return new ProjectMemoryListResult(false, List.of(), parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/projects/:id/memory?file=... 文件响应。 */
    public static ProjectMemoryFileResult parseProjectMemoryFileBody(String body) {
        try { return new ProjectMemoryFileResult(true, ProjectModels.parseMemoryContent(body), ""); }
        catch (Exception e) { return new ProjectMemoryFileResult(false, null, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/models 与 /api/models?browse=... 响应。 */
    public static BrowseModelsResult parseBrowseModelsBody(String body) {
        try { return new BrowseModelsResult(true, ProjectModels.parseProviderModels(body), ""); }
        catch (Exception e) { return new BrowseModelsResult(false, ProjectModels.ProviderModelsOption.EMPTY, parseErr(e)); }
    }

    /** 纯 JVM 可测：解析 /api/sched 任务摘要响应。 */
    public static ProjectSchedResult parseProjectSchedBody(String body) {
        try { return new ProjectSchedResult(true, ProjectModels.parseSchedBrief(body), ""); }
        catch (Exception e) { return new ProjectSchedResult(false, ProjectModels.SchedBriefData.EMPTY, parseErr(e)); }
    }

    private static String enc(String s) { return Uri.encode(s == null ? "" : s); }
    private static String safeErr(String err) { return err == null || err.isEmpty() ? "?" : err; }
    private static String parseErr(Exception e) { return e.getMessage() == null ? "parse error" : e.getMessage(); }
}
