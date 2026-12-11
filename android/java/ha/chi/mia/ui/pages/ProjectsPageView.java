package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ProjectModels;
import ha.chi.mia.ui.net.NativePagesClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 原生中栏「项目」整页（列表双列响应式卡片 + 详情 CLAUDE.md 错锁/未保存保护 + 默认设置 + MCP/文件/记忆/会话/定时任务）。 */
public final class ProjectsPageView extends FrameLayout implements CenterPageView {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int WIDE_GRID_BP_DP = 640, MAX_FILES = 12, MAX_SESSIONS = 30;

    private final Context appCtx; private final CenterPageHost host; private final ScrollView scrollView; private final PageShellKit.PageWrap pageWrap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread th = new Thread(r, "hachimia-projects-page"); th.setDaemon(true); return th; });
    private final AtomicInteger listGen = new AtomicInteger(), detailGen = new AtomicInteger(), globalModelsGen = new AtomicInteger(), browseModelsGen = new AtomicInteger(), schedGen = new AtomicInteger();
    private final Map<String, ProjectModels.ProviderModelsOption> browseCache = new HashMap<>();
    private NativeTheme theme; private boolean visible, listLoaded, savingInstr, patchingDefault, creatingProject, deletingProject, wideGrid;
    private volatile boolean destroyed; private int insetL, insetT, insetR, insetB;
    private String listErr = "", currentProjectId = "", detailErr = "", instrDraftText = "", pendingDraftId = "", pendingDraftText = "", loadingBrowseProv = "";
    private ProjectModels.ProjectsListData listData = ProjectModels.ProjectsListData.EMPTY;
    private ProjectModels.ProjectDetail detail; private ProjectModels.ProjectInstr detailInstr;
    private ProjectModels.SchedBriefData schedData = ProjectModels.SchedBriefData.EMPTY; private ProjectModels.ProviderModelsOption globalModels;
    private View instrActionsRow; private PageShellKit.StatusPill instrDirtyPill; private TextView instrSaveBtn;
    private PopupWindow activePopup; private FormControlsKit.GoldenDialog activeDialog, nestedDialog; private Runnable activeDialogCleanup;

    public ProjectsPageView(Context ctx, NativeTheme theme, CenterPageHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.host = host;
        this.theme = theme != null ? theme : NativeTheme.defaultTheme(ctx);
        this.wideGrid = ctx.getResources().getDisplayMetrics().widthPixels >= this.theme.dp(WIDE_GRID_BP_DP);
        setClipChildren(false); setClipToPadding(false);
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, this.theme, SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        applyTheme(this.theme);
    }

    @Override public String pageId() { return "projects"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(String sub) {
        if (destroyed) return;
        visible = true; String target = sub == null ? "" : sub.trim();
        if (!currentProjectId.isEmpty() && !target.equals(currentProjectId)) { updateHeader(); if (confirmLeave(() -> applyEnterTarget(target))) return; }
        applyEnterTarget(target);
    }
    @Override public void onLeave() { visible = false; bumpAllSeq(); dismissOverlays(); }
    @Override public void onResume() {
        if (!visible || destroyed) return;
        globalModels = null; browseCache.clear(); loadingBrowseProv = ""; globalModelsGen.incrementAndGet(); browseModelsGen.incrementAndGet();
        loadProjects(); loadSchedBrief(); if (!currentProjectId.isEmpty()) { ensureGlobalModels(); if (detail != null && detail.project() != null) ensureProviderModels(detail.project().provider()); loadProjectDetail(currentProjectId); }
    }
    @Override public boolean confirmLeave(Runnable proceed) {
        if (destroyed || currentProjectId.isEmpty() || !isInstrDirty()) return false;
        showTrackedDialog(ProjectDialogs.buildConfirmDiscardDialog(getContext(), theme, () -> { instrDraftText = (detailInstr != null && !detailInstr.hasError()) ? detailInstr.text() : ""; syncInstrButtons(); if (proceed != null) proceed.run(); }), null);
        return true;
    }
    @Override public boolean onBackPressed() {
        if (activePopup != null && activePopup.isShowing()) { dismissPopup(); return true; }
        if (nestedDialog != null && nestedDialog.isShowing()) { dismissNestedDialog(); return true; }
        if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; }
        if (!currentProjectId.isEmpty()) { requestLeaveDetail(); return true; }
        return false;
    }
    @Override public void onStreamEvent(NativeStreamEvent ev) {
        if (!visible || destroyed || ev == null) return;
        if (ev instanceof NativeStreamEvent.SchedSignal) loadSchedBrief();
        else if (ev instanceof NativeStreamEvent.SessionsChanged || ev instanceof NativeStreamEvent.SessionCreated || ev instanceof NativeStreamEvent.SessionMeta || ev instanceof NativeStreamEvent.SessionGone) { loadProjects(); if (!currentProjectId.isEmpty()) loadProjectDetail(currentProjectId); }
    }
    @Override public void applyTheme(NativeTheme next) { if (next != null) { theme = next; setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark)); pageWrap.applyTheme(next); render(); } }
    @Override public void setInsets(int left, int top, int right, int bottom) {
        int l = Math.max(0, left), t = Math.max(0, top), r = Math.max(0, right), b = Math.max(0, bottom);
        if (insetL != l || insetT != t || insetR != r || insetB != b) { insetL = l; insetT = t; insetR = r; insetB = b; scrollView.setPadding(l, t, r, 0); pageWrap.setBottomInset(b); }
    }
    @Override public void onLanguageChanged() { if (!destroyed) { if (visible) updateHeader(); render(); } }
    @Override public void destroy() { destroyed = true; visible = false; bumpAllSeq(); dismissOverlays(); ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { super.onSizeChanged(w, h, oldw, oldh); if (w > 0 && theme != null) { boolean nw = w >= theme.dp(WIDE_GRID_BP_DP); if (nw != wideGrid) { wideGrid = nw; if (currentProjectId.isEmpty() && listLoaded) post(this::render); } } }

    private void bumpAllSeq() { listGen.incrementAndGet(); detailGen.incrementAndGet(); globalModelsGen.incrementAndGet(); browseModelsGen.incrementAndGet(); schedGen.incrementAndGet(); loadingBrowseProv = ""; }
    private void resetDetailState() { detail = null; detailInstr = null; detailErr = ""; instrDraftText = ""; browseModelsGen.incrementAndGet(); loadingBrowseProv = ""; }
    private void guardLeave(Runnable action) { if (!confirmLeave(action)) action.run(); }
    private void applyEnterTarget(String target) {
        if (destroyed) return;
        if (!target.equals(currentProjectId)) { detailGen.incrementAndGet(); currentProjectId = target; resetDetailState(); scrollView.scrollTo(0, 0); }
        updateHeader(); render(); loadProjects(); loadSchedBrief(); if (!currentProjectId.isEmpty()) { ensureGlobalModels(); loadProjectDetail(currentProjectId); }
    }
    private boolean isInstrDirty() { return detailInstr != null && !detailInstr.hasError() && !instrDraftText.equals(detailInstr.text()); }
    private void updateHeader() {
        if (!visible || destroyed || host == null) return;
        if (currentProjectId.isEmpty()) host.setPageHeader("projects", NativeTheme.t("项目"), listLoaded ? NativeTheme.f("{0} 个", listData.projects().size()) : "");
        else { ProjectModels.ProjectSummary p = currentProjectSummary(); host.setPageHeader("projects", p != null ? p.name() : NativeTheme.t("项目"), p != null ? p.path() : ""); }
    }
    private ProjectModels.ProjectSummary currentProjectSummary() {
        if (detail != null && detail.project() != null && currentProjectId.equals(detail.project().id())) return detail.project();
        for (ProjectModels.ProjectSummary p : listData.projects()) if (currentProjectId.equals(p.id())) return p; return null;
    }
    private void openProject(String id) { if (id != null && !id.isEmpty()) { currentProjectId = id; resetDetailState(); updateHeader(); render(); scrollView.scrollTo(0, 0); ensureGlobalModels(); loadProjectDetail(id); } }
    private void requestLeaveDetail() { guardLeave(this::leaveDetailNow); }
    private void leaveDetailNow() { detailGen.incrementAndGet(); currentProjectId = ""; resetDetailState(); updateHeader(); render(); scrollView.scrollTo(0, 0); }

    private void loadProjects() {
        final int gen = listGen.incrementAndGet();
        runAsync(() -> NativePagesClient.fetchProjectsList(appCtx), r -> {
            if (gen != listGen.get()) return;
            if (r.ok() && r.data() != null) { listData = r.data(); listLoaded = true; listErr = ""; } else listErr = r.error();
            updateHeader(); if (currentProjectId.isEmpty()) render();
        }, null);
    }
    private void loadSchedBrief() {
        final int gen = schedGen.incrementAndGet();
        runAsync(() -> NativePagesClient.fetchProjectSchedTasks(appCtx), r -> {
            if (gen != schedGen.get() || !r.ok() || r.data() == null || r.data().equals(schedData)) return;
            schedData = r.data(); if (detail != null && detail.project() != null) detail = detail.withSchedTasks(schedData.tasksForProject(detail.project().id())); render();
        }, null);
    }
    private void loadProjectDetail(String id) {
        final int gen = detailGen.incrementAndGet();
        runAsync(() -> { NativePagesClient.ProjectDetailResult dr = NativePagesClient.fetchProjectDetail(appCtx, id); return new Object[] { dr, (dr.ok() && dr.detail() != null) ? NativePagesClient.fetchProjectInstr(appCtx, id) : null }; }, pair -> {
            if (gen != detailGen.get() || !id.equals(currentProjectId)) return;
            NativePagesClient.ProjectDetailResult dr = (NativePagesClient.ProjectDetailResult) pair[0]; NativePagesClient.ProjectInstrResult ir = (NativePagesClient.ProjectInstrResult) pair[1];
            if (!dr.ok() || dr.detail() == null) { detailErr = dr.error(); render(); return; }
            boolean keepDraft = detail != null && detail.project() != null && id.equals(detail.project().id()) && isInstrDirty();
            detail = dr.detail().withSchedTasks(schedData.tasksForProject(id)); detailErr = "";
            String md = ProjectModels.joinPath(detail.project().path(), "CLAUDE.md");
            ProjectModels.ProjectInstr nextInstr = (ir != null && ir.ok() && ir.instr() != null) ? new ProjectModels.ProjectInstr(ir.instr().text(), md, ir.instr().exists(), "") : new ProjectModels.ProjectInstr("", md, false, ir == null ? "?" : ir.error()); detailInstr = nextInstr;
            if (nextInstr.hasError()) instrDraftText = "";
            else if (keepDraft) { /* 保留实时编辑中的 CLAUDE.md 草稿 */ }
            else if (id.equals(pendingDraftId) && !pendingDraftText.isEmpty()) { String b = nextInstr.text().replaceFirst("\\n+$", ""); instrDraftText = (b.isEmpty() ? "" : b + "\n\n") + pendingDraftText; pendingDraftId = ""; pendingDraftText = ""; }
            else instrDraftText = nextInstr.text();
            if (!detail.project().provider().isEmpty()) ensureProviderModels(detail.project().provider());
            updateHeader(); render();
        }, null);
    }
    private void ensureGlobalModels() {
        if (globalModels != null) return; final int gen = globalModelsGen.incrementAndGet();
        runAsync(() -> NativePagesClient.fetchBrowseModels(appCtx, ""), r -> { if (gen == globalModelsGen.get() && r.ok() && r.option() != null) { globalModels = r.option(); if (globalModels.globalProvider().equals(loadingBrowseProv)) loadingBrowseProv = ""; if (!currentProjectId.isEmpty() && detail != null) render(); } }, null);
    }
    private void ensureProviderModels(String prov) {
        if (prov == null || prov.isEmpty() || browseCache.containsKey(prov) || (globalModels != null && prov.equals(globalModels.globalProvider()))) { if (prov != null && prov.equals(loadingBrowseProv)) loadingBrowseProv = ""; return; }
        if (prov.equals(loadingBrowseProv)) return;
        loadingBrowseProv = prov; final int gen = browseModelsGen.incrementAndGet();
        runAsync(() -> NativePagesClient.fetchBrowseModels(appCtx, prov), r -> {
            if (gen != browseModelsGen.get()) return;
            if (prov.equals(loadingBrowseProv)) loadingBrowseProv = "";
            if (r.ok() && r.option() != null) browseCache.put(prov, r.option());
            if (!currentProjectId.isEmpty() && detail != null) render();
        }, () -> { if (gen == browseModelsGen.get() && prov.equals(loadingBrowseProv)) loadingBrowseProv = ""; });
    }
    private void saveInstr() {
        if (savingInstr || detail == null || detail.project() == null || detailInstr == null || detailInstr.hasError()) return;
        final String pid = detail.project().id(), text = instrDraftText; savingInstr = true; syncInstrButtons();
        runAsync(() -> NativePagesClient.saveProjectInstr(appCtx, pid, text), r -> {
            savingInstr = false; if (!r.ok()) { syncInstrButtons(); toast(NativeTheme.f("保存失败：{0}", r.error())); return; }
            if (detail != null && detail.project() != null && pid.equals(detail.project().id()) && detailInstr != null) { detailInstr = new ProjectModels.ProjectInstr(text, detailInstr.path(), !text.trim().isEmpty(), ""); syncInstrButtons(); }
            if (host != null) host.onDataMutated("/api/projects/" + pid + "/instr");
            toast(NativeTheme.t("已保存"));
        }, () -> { savingInstr = false; syncInstrButtons(); });
    }
    private void patchProjectFields(String pid, Map<String, Object> patch, boolean refreshProv, String nextProv) {
        if (patchingDefault || pid == null || pid.isEmpty()) return;
        patchingDefault = true;
        runAsync(() -> NativePagesClient.patchProject(appCtx, pid, patch), r -> {
            patchingDefault = false; if (!r.ok() || r.project() == null) { toast(NativeTheme.f("操作失败：{0}", r.error())); render(); return; }
            if (detail != null && detail.project() != null && pid.equals(detail.project().id())) detail = detail.withProject(detail.project().mergePatched(r.project()));
            if (host != null) host.onDataMutated("/api/projects/" + pid);
            toast(NativeTheme.t("已保存"));
            if (refreshProv) { if (nextProv != null && !nextProv.isEmpty()) { browseCache.remove(nextProv); if (nextProv.equals(loadingBrowseProv)) loadingBrowseProv = ""; ensureProviderModels(nextProv); } else { browseModelsGen.incrementAndGet(); loadingBrowseProv = ""; ensureGlobalModels(); } }
            updateHeader(); render(); loadProjects();
        }, () -> patchingDefault = false);
    }

    private void openNewProjectDialog() {
        ProjectDialogs.DialogHandle h = ProjectDialogs.buildNewProjectDialog(getContext(), theme, listData.workspace(), listData.colors(), listData.projects().size(), ui,
            (name, onPath) -> runAsync(() -> NativePagesClient.previewProjectWhere(appCtx, name), r -> { if (r.ok() && !r.path().isEmpty()) onPath.accept(r.path()); }, null),
            (name, mode, dir, url, instr, color, onOk, onFail) -> {
                if (creatingProject) { onFail.run(); return; }
                creatingProject = true; Map<String, Object> body = ProjectModels.buildCreateBody(name, mode, dir, url, instr);
                runAsync(() -> {
                    NativePagesClient.ProjectCreateResult cr = NativePagesClient.createProject(appCtx, body);
                    if (cr.ok() && cr.project() != null && color != null && !color.isEmpty() && !color.equalsIgnoreCase(cr.project().color())) NativePagesClient.patchProject(appCtx, cr.project().id(), Map.of("color", color));
                    return cr;
                }, cr -> {
                    creatingProject = false; if (!cr.ok() || cr.project() == null) { onFail.run(); toast(cr.error()); return; }
                    onOk.run(); if (cr.instrSkipped() && !instr.trim().isEmpty()) { pendingDraftId = cr.project().id(); pendingDraftText = instr.trim(); }
                    toast(NativeTheme.t(cr.instrSkipped() ? "项目已创建；目录里已有 CLAUDE.md，填的指令没写进去" : "已创建项目"));
                    if (host != null) host.onDataMutated("/api/projects");
                    if (visible && !destroyed) { loadProjects(); openProject(cr.project().id()); }
                }, () -> { creatingProject = false; onFail.run(); });
            }, this::toast);
        showTrackedDialog(h.dialog(), h.cleanup());
    }
    private void openProjectMenu(View anchor, ProjectModels.ProjectSummary p) {
        if (p == null) return;
        openPopup(ProjectDialogs.showPopupMenu(anchor, theme, List.of(
            new ProjectDialogs.MenuSpec("ic_tool_edit", NativeTheme.t("重命名"), false, () -> showTrackedDialog(ProjectDialogs.buildRenameDialog(getContext(), theme, p, n -> patchProjectFields(p.id(), Map.of("name", n), false, null)), null)),
            new ProjectDialogs.MenuSpec("ic_color_palette", NativeTheme.t("换颜色"), false, () -> showTrackedDialog(ProjectDialogs.buildColorPickerDialog(getContext(), theme, p, listData.colors(), c -> patchProjectFields(p.id(), Map.of("color", c), false, null)), null)),
            new ProjectDialogs.MenuSpec("ic_folder", NativeTheme.t("在文件浏览器打开目录"), false, () -> { if (host != null) host.openFiles(p.path()); }),
            new ProjectDialogs.MenuSpec("ic_term", NativeTheme.t("在终端打开这个目录"), false, () -> { if (host != null) host.openTerminal(p.path()); }),
            new ProjectDialogs.MenuSpec("ic_git_branch", NativeTheme.t("git 面板"), false, () -> { if (host != null) host.openGit(p.path()); }),
            new ProjectDialogs.MenuSpec("ic_trash", NativeTheme.t("删除项目…"), true, () -> openDeleteDialog(p)))));
    }
    private void openDeleteDialog(ProjectModels.ProjectSummary p) {
        showTrackedDialog(ProjectDialogs.buildDeleteProjectDialog(getContext(), theme, p, this::trackNestedDialog, (withDir, onOk, onFail) -> {
            if (deletingProject) { onFail.run(); return; }
            deletingProject = true;
            runAsync(() -> NativePagesClient.deleteProject(appCtx, p.id(), withDir), r -> {
                deletingProject = false; if (!r.ok()) { onFail.run(); toast(NativeTheme.f("删除失败：{0}", r.error())); return; }
                onOk.run(); if (p.id().equals(currentProjectId)) leaveDetailNow();
                if (host != null) host.onDataMutated("/api/projects/" + p.id() + (withDir ? "?withDir=1&path=" + Uri.encode(p.path()) : ""));
                toast(NativeTheme.t("已删除项目")); loadProjects();
            }, () -> { deletingProject = false; onFail.run(); });
        }), null);
    }
    private void openMemoryDialog(ProjectModels.ProjectSummary p) {
        if (p == null) return;
        ProjectDialogs.DialogHandle h = ProjectDialogs.buildMemoryViewerDialog(getContext(), theme, new ProjectDialogs.MemoryLoader() {
            @Override public void loadList(Consumer<List<ProjectModels.MemoryEntry>> ok, Consumer<String> err) { runAsync(() -> NativePagesClient.fetchProjectMemoryList(appCtx, p.id()), r -> { if (r.ok()) ok.accept(r.files()); else err.accept(r.error()); }, null); }
            @Override public void loadFile(String f, Consumer<ProjectModels.MemoryContent> ok, Consumer<String> err) { runAsync(() -> NativePagesClient.fetchProjectMemoryFile(appCtx, p.id(), f), r -> { if (r.ok() && r.content() != null) ok.accept(r.content()); else err.accept(r.error()); }, null); }
        }, txt -> { if (host != null) host.copyText(p.name(), txt); });
        showTrackedDialog(h.dialog(), h.cleanup());
    }

    private void render() { if (destroyed) return; instrActionsRow = null; instrDirtyPill = null; instrSaveBtn = null; LinearLayout r = pageWrap.content(); r.removeAllViews(); if (currentProjectId.isEmpty()) renderList(r); else renderDetail(r); }
    private void renderList(LinearLayout root) {
        Context ctx = getContext(); int g3 = theme.dp(SkinPageMetrics.G3_DP);
        LinearLayout top = ProjectDialogs.hBox(ctx);
        TextView lead = ProjectDialogs.tv(ctx, theme, 13f, false, theme.fgMuted); lead.setText(NativeTheme.t("一个项目 = 一个工作目录，带自己的指令（CLAUDE.md）、默认型号与权限。项目里开的对话都在这个目录里跑。")); lead.setLineSpacing(theme.dpF(3f), 1f);
        top.addView(lead, new LinearLayout.LayoutParams(0, WC, 1f));
        top.addView(PageShellKit.StyledButton.makeButton(ctx, theme, "+ " + NativeTheme.t("新建项目"), "primary", true, this::openNewProjectDialog), ProjectDialogs.llp(WC, WC, theme.dp(10), 0, 0, 0));
        root.addView(top, ProjectDialogs.llp(MP, WC, 0, 0, 0, g3));
        if (!listLoaded && !listErr.isEmpty()) { root.addView(banner(ctx, "err", NativeTheme.f("项目列表读取失败：{0}", listErr), this::loadProjects)); return; }
        if (!listLoaded) { root.addView(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.t("加载中…"))); return; }
        if (!listErr.isEmpty()) root.addView(banner(ctx, "warn", NativeTheme.f("刷新失败，显示的是上次读到的：{0}", listErr), this::loadProjects), ProjectDialogs.llp(MP, WC, 0, 0, 0, g3));
        List<ProjectModels.ProjectSummary> ps = listData.projects();
        if (ps.isEmpty()) { PageShellKit.CardList c = new PageShellKit.CardList(ctx, theme); PageShellKit.EmptyState es = new PageShellKit.EmptyState(ctx, theme, "ic_folder", NativeTheme.t("还没有项目。新建一个，或者把已有的目录收进来。"), ""); es.setAction(NativeTheme.t("新建项目"), this::openNewProjectDialog); c.addRow(es); root.addView(c); return; }
        if (!wideGrid) { for (int i = 0; i < ps.size(); i++) root.addView(buildProjectCard(ctx, ps.get(i)), ProjectDialogs.llp(MP, WC, 0, i > 0 ? g3 : 0, 0, 0)); return; }
        for (int i = 0; i < ps.size(); i += 2) {
            LinearLayout row = ProjectDialogs.hBox(ctx); row.setGravity(Gravity.TOP); row.setClipChildren(false); row.setClipToPadding(false);
            row.addView(buildProjectCard(ctx, ps.get(i)), new LinearLayout.LayoutParams(0, MP, 1f));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, MP, 1f); rlp.setMarginStart(g3);
            row.addView(i + 1 < ps.size() ? buildProjectCard(ctx, ps.get(i + 1)) : new View(ctx), rlp);
            root.addView(row, ProjectDialogs.llp(MP, WC, 0, i > 0 ? g3 : 0, 0, 0));
        }
    }
    private View buildProjectCard(Context ctx, ProjectModels.ProjectSummary p) {
        LinearLayout card = ProjectDialogs.clickable(new LinearLayout(ctx)); card.setOrientation(LinearLayout.VERTICAL); card.setClipChildren(false); card.setClipToPadding(false);
        PageShellKit.applyCardChrome(card, theme, new GradientDrawable(), new HardShadowDrawable(), SkinPageMetrics.G3_DP, 12);
        LinearLayout head = ProjectDialogs.hBox(ctx); ImageView fold = ProjectDialogs.iv(ctx); ThemeIcons.applyTo(fold, "ic_folder", ProjectModels.parseHexColor(p.color(), theme.accent));
        head.addView(fold, ProjectDialogs.llp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(8), 0));
        TextView nt = ProjectDialogs.tv(ctx, theme, 15.5f, true, theme.fg); nt.setText(p.name()); nt.setSingleLine(true); nt.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(nt, new LinearLayout.LayoutParams(0, WC, 1f));
        head.addView(ProjectDialogs.iconBtn(ctx, theme, "ic_more_horiz", NativeTheme.t("更多"), theme.tokens.fg3Decor, 30, 6, v -> openProjectMenu(v, p)));
        card.addView(head, new LinearLayout.LayoutParams(MP, WC));
        TextView pt = ProjectDialogs.tv(ctx, theme, 12f, false, theme.fgMuted); pt.setTypeface(theme.monoTypeface); pt.setSingleLine(true); pt.setEllipsize(TextUtils.TruncateAt.START); pt.setText(p.path());
        card.addView(pt, ProjectDialogs.llp(MP, WC, 0, theme.dp(4), 0, 0));
        int sc = schedData.tasksForProject(p.id()).size();
        String meta = ProjectModels.formatProjectSummary(p, NativeTheme.f("{0} 个对话", p.sessions()), ProjectDialogs.formatRelTime(p.activityTime()), NativeTheme.t("目录不在了"))
            + (p.memory() > 0 ? (" · " + NativeTheme.t("记忆") + " " + p.memory()) : "") + (sc > 0 ? (" · " + NativeTheme.t("定时任务") + " " + sc) : "");
        TextView mt = ProjectDialogs.tv(ctx, theme, 12f, false, p.exists() ? theme.fgSub : theme.warnColor); mt.setText(meta); mt.setMaxLines(2); mt.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(mt, ProjectDialogs.llp(MP, WC, 0, theme.dp(5), 0, theme.dp(8)));
        card.addView(buildQuickStrip(ctx, p, true, 0), new LinearLayout.LayoutParams(MP, WC));
        card.setOnClickListener(v -> openProject(p.id())); card.setOnLongClickListener(v -> { openProjectMenu(v, p); return true; }); return card;
    }

    private void renderDetail(LinearLayout root) {
        Context ctx = getContext(); ProjectModels.ProjectSummary p = currentProjectSummary(); LinearLayout bar = ProjectDialogs.hBox(ctx);
        bar.addView(ProjectDialogs.iconBtn(ctx, theme, "ic_chev_left", NativeTheme.t("返回"), theme.fg, 34, 7, v -> requestLeaveDetail()), ProjectDialogs.llp(theme.dp(34), theme.dp(34), 0, 0, theme.dp(4), 0));
        if (p != null) { ImageView f = ProjectDialogs.iv(ctx); ThemeIcons.applyTo(f, "ic_folder", ProjectModels.parseHexColor(p.color(), theme.accent)); bar.addView(f, ProjectDialogs.llp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(6), 0)); }
        TextView tt = ProjectDialogs.tv(ctx, theme, 17f, true, theme.fg); tt.setText(p != null ? p.name() : NativeTheme.t("项目")); tt.setSingleLine(true); tt.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(tt, new LinearLayout.LayoutParams(0, WC, 1f));
        if (p != null) {
            bar.addView(PageShellKit.StyledButton.makeButton(ctx, theme, "+ " + NativeTheme.t("新对话"), "primary", true, () -> guardLeave(() -> { if (host != null) host.newChat(p.id(), p.path(), p.name()); })), ProjectDialogs.llp(WC, WC, theme.dp(8), 0, 0, 0));
            bar.addView(ProjectDialogs.iconBtn(ctx, theme, "ic_more_horiz", NativeTheme.t("更多"), theme.fgSub, 34, 7, v -> openProjectMenu(v, p)), ProjectDialogs.llp(theme.dp(34), theme.dp(34), theme.dp(4), 0, 0, 0));
        }
        root.addView(bar, new LinearLayout.LayoutParams(MP, WC));
        if (detail == null) { root.addView(!detailErr.isEmpty() ? banner(ctx, "err", detailErr, () -> loadProjectDetail(currentProjectId)) : ProjectDialogs.noticeTv(ctx, theme, NativeTheme.t("加载中…")), ProjectDialogs.llp(MP, WC, 0, theme.dp(12), 0, 0)); return; }
        ProjectModels.ProjectSummary proj = detail.project();
        TextView dp = ProjectDialogs.tv(ctx, theme, 12f, false, proj.exists() ? theme.fgMuted : theme.warnColor); dp.setTypeface(theme.monoTypeface);
        dp.setText(proj.exists() ? proj.path() : (proj.path() + " · " + NativeTheme.t("目录不在了")));
        root.addView(dp, ProjectDialogs.llp(MP, WC, 0, theme.dp(4), 0, theme.dp(10)));
        root.addView(buildQuickStrip(ctx, proj, false, detail.memoryCount()), new LinearLayout.LayoutParams(MP, WC));
        buildInstrSection(ctx, root); buildDefaultsAndMcpSection(ctx, root, proj); buildFilesSection(ctx, root, proj); buildMemoryAndSessionsAndSched(ctx, root, proj);
    }

    private void buildInstrSection(Context ctx, LinearLayout root) {
        PageShellKit.SectionHeader hdr = new PageShellKit.SectionHeader(ctx, theme, "ic_file", theme.accent, NativeTheme.t("指令 · CLAUDE.md"), NativeTheme.t("每次对话自动带上"));
        instrDirtyPill = new PageShellKit.StatusPill(ctx, theme, "warn", NativeTheme.t("保存修改"), false); hdr.addView(instrDirtyPill, ProjectDialogs.llp(WC, WC, theme.dp(8), 0, 0, 0)); root.addView(hdr);
        boolean readErr = detailInstr != null && detailInstr.hasError();
        if (readErr) root.addView(new PageShellKit.BannerView(ctx, theme, "err", NativeTheme.f("指令读取失败：{0}。为免盖掉原文，这里先不让改。", detailInstr.error())), ProjectDialogs.llp(MP, WC, 0, 0, 0, theme.dp(8)));
        EditText et = ProjectDialogs.styledEditText(ctx, theme, NativeTheme.t("这个项目是什么、怎么构建、有什么规矩…"), true, true);
        et.setMinLines(5); et.setText(readErr ? "" : instrDraftText);
        if (readErr) { et.setFocusable(false); et.setFocusableInTouchMode(false); et.setKeyListener(null); et.setCursorVisible(false); et.setEnabled(false); et.setAlpha(0.65f); }
        else ProjectDialogs.watchText(et, s -> { instrDraftText = s; syncInstrButtons(); });
        root.addView(et, new LinearLayout.LayoutParams(MP, WC));
        LinearLayout act = ProjectDialogs.hBox(ctx); act.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        act.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("还原"), "ghost", true, () -> { if (detailInstr != null && !detailInstr.hasError()) { instrDraftText = detailInstr.text(); et.setText(instrDraftText); syncInstrButtons(); } }));
        instrSaveBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("保存"), "primary", true, this::saveInstr);
        act.addView(instrSaveBtn, ProjectDialogs.llp(WC, WC, theme.dp(8), 0, 0, 0)); instrActionsRow = act; root.addView(act, ProjectDialogs.llp(MP, WC, 0, theme.dp(8), 0, 0)); syncInstrButtons();
    }
    private void syncInstrButtons() {
        boolean dirty = isInstrDirty();
        if (instrDirtyPill != null) instrDirtyPill.setVisibility(dirty ? VISIBLE : GONE);
        if (instrActionsRow != null) instrActionsRow.setVisibility(dirty || savingInstr ? VISIBLE : GONE);
        if (instrSaveBtn != null) { instrSaveBtn.setEnabled(!savingInstr); instrSaveBtn.setAlpha(savingInstr ? 0.5f : 1f); instrSaveBtn.setText(NativeTheme.t(savingInstr ? "正在保存…" : "保存")); }
    }

    private void buildDefaultsAndMcpSection(Context ctx, LinearLayout root, ProjectModels.ProjectSummary proj) {
        PageShellKit.CardList card = addSecCard(ctx, root, "ic_sliders", NativeTheme.t("默认设置"), NativeTheme.t("（只管这个项目里新开的对话）"), null, null);
        ProjectModels.ProviderModelsOption gm = globalModels != null ? globalModels : ProjectModels.ProviderModelsOption.EMPTY;
        boolean en = !"zh".equals(ProjectDialogs.appLocale().getLanguage()); String follow = NativeTheme.t("跟随全局");
        List<ProjectModels.ProviderChoice> usable = gm.usableProviders();
        if (usable.size() > 1 || !proj.provider().isEmpty()) {
            List<ProjectDialogs.PickOption> po = new ArrayList<>(); po.add(new ProjectDialogs.PickOption("", follow)); boolean has = proj.provider().isEmpty();
            for (ProjectModels.ProviderChoice pc : usable) { po.add(new ProjectDialogs.PickOption(pc.id(), pc.displayLabel(en))); if (pc.id().equals(proj.provider())) has = true; }
            if (!has) po.add(new ProjectDialogs.PickOption(proj.provider(), gm.providerLabel(proj.provider(), en)));
            addPickRow(ctx, card, proj.id(), NativeTheme.t("接口"), proj.provider(), proj.provider().isEmpty() ? follow : gm.providerLabel(proj.provider(), en), po, "provider", true);
        }
        boolean provCustom = !proj.provider().isEmpty() && (globalModels == null || !proj.provider().equals(globalModels.globalProvider()));
        boolean modelsLoading = !proj.provider().isEmpty() && loadingBrowseProv.equals(proj.provider());
        ProjectModels.ProviderModelsOption am = provCustom ? browseCache.getOrDefault(proj.provider(), ProjectModels.ProviderModelsOption.EMPTY) : gm;
        List<ProjectDialogs.PickOption> mo = new ArrayList<>(); mo.add(new ProjectDialogs.PickOption("", follow)); boolean hasM = proj.model().isEmpty();
        for (ProjectModels.ModelChoice mc : am.models()) { mo.add(new ProjectDialogs.PickOption(mc.id(), mc.displayName())); if (mc.id().equals(proj.model())) hasM = true; }
        if (!hasM) mo.add(new ProjectDialogs.PickOption(proj.model(), ProjectModels.prettyModel(proj.model())));
        String mLbl = modelsLoading ? NativeTheme.t("加载中…") : (proj.model().isEmpty() ? follow : ProjectModels.prettyModel(proj.model()));
        if (modelsLoading) card.addRow(ProjectDialogs.makeDropdownRow(ctx, theme, NativeTheme.t("型号"), mLbl, null)); else addPickRow(ctx, card, proj.id(), NativeTheme.t("型号"), proj.model(), mLbl, mo, "model", false);
        List<ProjectDialogs.PickOption> eo = new ArrayList<>(); eo.add(new ProjectDialogs.PickOption("", follow)); for (String lv : (!am.effortLevels().isEmpty() ? am : gm).effectiveEffortLevels()) eo.add(new ProjectDialogs.PickOption(lv, lv));
        addPickRow(ctx, card, proj.id(), NativeTheme.t("思考强度"), proj.effort(), proj.effort().isEmpty() ? follow : proj.effort(), eo, "effort", false);
        List<ProjectDialogs.PickOption> pmo = new ArrayList<>(); pmo.add(new ProjectDialogs.PickOption("", follow)); for (String k : ProjectModels.PERM_MODES) pmo.add(new ProjectDialogs.PickOption(k, NativeTheme.t(ProjectModels.permShortKey(k))));
        addPickRow(ctx, card, proj.id(), NativeTheme.t("权限模式"), proj.perm(), proj.perm().isEmpty() ? follow : NativeTheme.t(ProjectModels.permShortKey(proj.perm())), pmo, "perm", false);
        String mcpDesc = detail.mcpServers().isEmpty() ? NativeTheme.t("没有 .mcp.json；用的是全局的") : NativeTheme.f("项目自己的 .mcp.json：{0}", String.join(NativeTheme.t("、"), detail.mcpServers()));
        ImageView ch = null; if (detail.hasMcpFile()) { ch = ProjectDialogs.iv(ctx); ThemeIcons.applyTo(ch, "ic_chev_right", theme.tokens.fg3Decor); ch.setLayoutParams(new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16))); }
        LinearLayout mcpRow = ProjectDialogs.twoLineRow(ctx, theme, null, 0, NativeTheme.t("MCP 服务器"), true, mcpDesc, ch);
        if (detail.hasMcpFile()) ProjectDialogs.clickable(mcpRow).setOnClickListener(v -> { if (host != null) host.openPath(detail.mcpFile()); });
        card.addRow(mcpRow);
    }
    private void addPickRow(Context ctx, PageShellKit.CardList card, String pid, String label, String curVal, String curLbl, List<ProjectDialogs.PickOption> opts, String key, boolean refreshProv) {
        card.addRow(ProjectDialogs.makeDropdownRow(ctx, theme, label, curLbl, v -> openPopup(ProjectDialogs.showPickerPopup(v, theme, opts, curVal, sel -> { if (!sel.equals(curVal)) patchProjectFields(pid, ProjectModels.buildFieldPatch(key, sel), refreshProv, refreshProv ? sel : null); }))));
    }

    private void buildFilesSection(Context ctx, LinearLayout root, ProjectModels.ProjectSummary proj) {
        PageShellKit.CardList card = addSecCard(ctx, root, "ic_folder", NativeTheme.t("文件"), null, NativeTheme.t("在文件浏览器打开"), () -> { if (host != null) host.openFiles(proj.path()); });
        List<ProjectModels.ProjectFile> files = detail.files(); if (files.isEmpty()) { card.addRow(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.t("（空目录）"))); return; }
        for (int i = 0, lim = Math.min(MAX_FILES, files.size()); i < lim; i++) {
            ProjectModels.ProjectFile f = files.get(i); LinearLayout row = ProjectDialogs.clickable(ProjectDialogs.hBox(ctx)); row.setPadding(0, theme.dp(9), 0, theme.dp(9));
            ImageView ic = ProjectDialogs.iv(ctx); ThemeIcons.applyTo(ic, f.dir() ? "ic_folder" : "ic_file", f.dir() ? theme.accent : theme.tokens.fg3Decor);
            row.addView(ic, ProjectDialogs.llp(theme.dp(15), theme.dp(15), 0, 0, theme.dp(8), 0));
            TextView nt = ProjectDialogs.tv(ctx, theme, 13f, false, theme.fg); nt.setTypeface(theme.monoTypeface); nt.setText(f.dir() ? (f.name() + "/") : f.name()); nt.setSingleLine(true); nt.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(nt, new LinearLayout.LayoutParams(0, WC, 1f));
            String sz = f.dir() ? "" : ProjectModels.formatSize(f.size());
            if (!sz.isEmpty()) { TextView st = ProjectDialogs.tv(ctx, theme, 11.5f, false, theme.fgMuted); st.setText(sz); row.addView(st, ProjectDialogs.llp(WC, WC, theme.dp(8), 0, 0, 0)); }
            String full = ProjectModels.joinPath(proj.path(), f.name()); row.setOnClickListener(v -> { if (host != null) { if (f.dir()) host.openFiles(full); else host.openPath(full); } }); card.addRow(row);
        }
        if (files.size() > MAX_FILES) { TextView m = ProjectDialogs.clickable(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.f("还有 {0} 项", files.size() - MAX_FILES))); m.setOnClickListener(v -> { if (host != null) host.openFiles(proj.path()); }); card.addRow(m); }
    }
    private void buildMemoryAndSessionsAndSched(Context ctx, LinearLayout root, ProjectModels.ProjectSummary proj) {
        PageShellKit.CardList mem = addSecCard(ctx, root, "ic_bookmark", NativeTheme.t("记忆"), null, null, null);
        mem.addRow(ProjectDialogs.twoLineRow(ctx, theme, null, 0, NativeTheme.f("{0} 条", detail.memoryCount()), true, NativeTheme.t("Claude 在这个项目里记下的事"),
            detail.memoryCount() > 0 ? PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("查看"), "ghost", true, () -> openMemoryDialog(proj)) : null));
        List<ProjectModels.ProjectSession> ss = detail.sessions();
        PageShellKit.CardList sc = addSecCard(ctx, root, "ic_sessions", NativeTheme.t("对话"), NativeTheme.f("{0} 个", ss.size()), null, null);
        if (ss.isEmpty()) sc.addRow(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.t("还没有对话")));
        else {
            for (int i = 0, lim = Math.min(MAX_SESSIONS, ss.size()); i < lim; i++) {
                ProjectModels.ProjectSession s = ss.get(i);
                LinearLayout row = ProjectDialogs.clickable(ProjectDialogs.twoLineRow(ctx, theme, schedData.sids().contains(s.id()) ? "ic_tool_clock" : null, theme.tokens.fg3Decor, s.title().isEmpty() ? NativeTheme.t("(无标题)") : s.title(), false, ProjectDialogs.formatRelTime(s.mtime()), null));
                row.setOnClickListener(v -> guardLeave(() -> { if (host != null) host.openSession(s.id(), ""); })); sc.addRow(row);
            }
            if (ss.size() > MAX_SESSIONS) sc.addRow(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.f("还有 {0} 个", ss.size() - MAX_SESSIONS)));
        }
        PageShellKit.CardList tc = addSecCard(ctx, root, "ic_tool_clock", NativeTheme.t("定时任务"), null, NativeTheme.t("新建"), () -> guardLeave(() -> { if (host != null) host.openPage("sched", "new:" + proj.id()); }));
        List<ProjectModels.SchedTaskBrief> tasks = detail.schedTasks();
        if (tasks.isEmpty()) tc.addRow(ProjectDialogs.noticeTv(ctx, theme, NativeTheme.t("没有")));
        else for (ProjectModels.SchedTaskBrief tk : tasks) {
            LinearLayout row = ProjectDialogs.clickable(ProjectDialogs.twoLineRow(ctx, theme, "ic_tool_clock", theme.tokens.fg3Decor, tk.name(), true, ProjectDialogs.formatFreqText(tk.freq()),
                new PageShellKit.StatusPill(ctx, theme, tk.on() ? "acc" : "neutral", NativeTheme.t(tk.on() ? "开" : "关"), false)));
            row.setOnClickListener(v -> guardLeave(() -> { if (host != null) host.openPage("sched", tk.id()); })); tc.addRow(row);
        }
    }

    private PageShellKit.CardList addSecCard(Context ctx, LinearLayout root, String ic, String title, String sub, String act, Runnable onAct) {
        PageShellKit.SectionHeader hdr = new PageShellKit.SectionHeader(ctx, theme, ic, theme.accent, title, sub);
        if (act != null && onAct != null) hdr.setAction(act, onAct);
        root.addView(hdr); PageShellKit.CardList card = new PageShellKit.CardList(ctx, theme); root.addView(card, new LinearLayout.LayoutParams(MP, WC)); return card;
    }
    private HorizontalScrollView buildQuickStrip(Context ctx, ProjectModels.ProjectSummary p, boolean withNewChat, int memCount) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx); hsv.setHorizontalScrollBarEnabled(false); hsv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = ProjectDialogs.hBox(ctx); hsv.addView(row, new ViewGroup.LayoutParams(WC, WC)); int g6 = theme.dp(6);
        if (withNewChat) row.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("新对话"), "subtle", true, () -> { if (host != null) host.newChat(p.id(), p.path(), p.name()); }));
        row.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("文件"), "ghost", true, () -> { if (host != null) host.openFiles(p.path()); }), ProjectDialogs.llp(WC, WC, withNewChat ? g6 : 0, 0, 0, 0));
        row.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("终端"), "ghost", true, () -> { if (host != null) host.openTerminal(p.path()); }), ProjectDialogs.llp(WC, WC, g6, 0, 0, 0));
        row.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("Git"), "ghost", true, () -> { if (host != null) host.openGit(p.path()); }), ProjectDialogs.llp(WC, WC, g6, 0, 0, 0));
        if (!withNewChat) row.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("记忆") + (memCount > 0 ? (" (" + memCount + ")") : ""), "ghost", true, () -> openMemoryDialog(p)), ProjectDialogs.llp(WC, WC, g6, 0, 0, 0));
        return hsv;
    }
    private PageShellKit.BannerView banner(Context ctx, String kind, String msg, Runnable retry) { PageShellKit.BannerView b = new PageShellKit.BannerView(ctx, theme, kind, msg); b.setAction(NativeTheme.t("重试"), retry); return b; }
    private void openPopup(PopupWindow pop) { dismissPopup(); if (pop != null) { activePopup = pop; pop.setOnDismissListener(() -> { if (activePopup == pop) activePopup = null; }); } }
    private void showTrackedDialog(FormControlsKit.GoldenDialog d, Runnable cleanup) {
        dismissDialog(); activeDialog = d; activeDialogCleanup = cleanup;
        d.setOnDismiss(() -> { if (activeDialog == d) { activeDialog = null; Runnable c = activeDialogCleanup; activeDialogCleanup = null; if (c != null) c.run(); } }); d.show();
    }
    private void trackNestedDialog(FormControlsKit.GoldenDialog d) { dismissNestedDialog(); nestedDialog = d; d.setOnDismiss(() -> { if (nestedDialog == d) nestedDialog = null; }); }
    private void dismissPopup() { PopupWindow p = activePopup; activePopup = null; if (p != null) try { if (p.isShowing()) p.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    private void dismissNestedDialog() { FormControlsKit.GoldenDialog d = nestedDialog; nestedDialog = null; safeDismiss(d); }
    private void dismissDialog() { Runnable c = activeDialogCleanup; activeDialogCleanup = null; FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (c != null) c.run(); safeDismiss(d); }
    private static void safeDismiss(FormControlsKit.GoldenDialog d) { if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } }
    private void dismissOverlays() { dismissPopup(); dismissNestedDialog(); dismissDialog(); }
    private void toast(String msg) { if (host != null && msg != null && !msg.isEmpty()) host.toast(msg); }
    private <T> void runAsync(Supplier<T> bg, Consumer<T> onUi, Runnable onReject) {
        if (destroyed || io.isShutdown()) { if (onReject != null) onReject.run(); return; }
        try { io.execute(() -> { T r = bg.get(); ui.post(() -> { if (!destroyed) onUi.accept(r); }); }); }
        catch (RejectedExecutionException ignored) { /* teardown */ if (onReject != null) onReject.run(); }
    }
}
