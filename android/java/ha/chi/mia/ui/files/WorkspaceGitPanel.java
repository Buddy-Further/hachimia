package ha.chi.mia.ui.files;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.model.WorkspaceGitModels;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 原生 Git 面板（改动 / 历史 / 分支三标签 + 同步栏 + 提交区 + 虚拟化 Diff 视图，5 皮肤 × 2 模式）。 */
public final class WorkspaceGitPanel extends LinearLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int ROW_CHANGE = 0, ROW_LOG = 1, ROW_BRANCH = 2, ROW_SECTION = 3, ROW_MORE = 4;
    private record ListRow(int kind, String key, WorkspaceGitModels.FileChange change, boolean checked, WorkspaceGitModels.LogEntry log, WorkspaceGitModels.Branch branch, String label) {}
    @FunctionalInterface private interface OpCall { WorkspaceGitModels.OpResult run(String trustFp) throws IOException; }

    private final WorkspaceGitBackend backend;
    private final WorkspaceGitBackend.Callbacks callbacks;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "hachimia-git"); t.setDaemon(true); return t; });
    private final ImageView hdrIcon, refreshBtn, closeBtn;
    private final TextView hdrTitle, hdrSub, branchPill, upstreamTv, fetchBtn, pullBtn, pushBtn;
    private final TextView selectAllBox, selectAllTv, selectHintTv, filterLabel, filterClearBtn, newBranchBtn, aiBtn, commitBtn;
    private final PageShellKit.StatusPill statePill;
    private final FormControlsKit.SegmentedBar tabs;
    private final PageShellKit.EmptyState emptyState;
    private final LinearLayout syncBar, tabBody, selectBar, filterBar, branchTopBar, commitBox;
    private final View hdrDiv, syncDiv, commitDiv;
    private final EditText commitInput;
    private final RecyclerView listView;
    private final GitListAdapter adapter;
    private final WorkspaceGitDiffView diffView;
    private final GradientDrawable branchBg = new GradientDrawable(), selectBoxBg = new GradientDrawable();
    private final List<WorkspaceGitModels.LogEntry> logEntries = new ArrayList<>();
    private final Set<String> checkedPaths = new LinkedHashSet<>(), knownPaths = new LinkedHashSet<>();
    private NativeTheme theme;
    private String dir = "", activeTab = "changes", historyFile = "", activeCommitHash = "", pendingOpenFile = "", busyOp;
    private WorkspaceGitModels.Status status;
    private WorkspaceGitModels.CommitDetail activeCommit;
    private boolean logHasMore, showingDiff, viewingCommitFileDiff, destroyed;
    private long statusGen, bodyGen;
    private Dialog activeDialog;

    public WorkspaceGitPanel(Context ctx, NativeTheme theme, String initialDir, WorkspaceGitBackend backend, WorkspaceGitBackend.Callbacks callbacks) {
        super(ctx); this.theme = theme; this.backend = backend;
        this.callbacks = callbacks != null ? callbacks : new WorkspaceGitBackend.Callbacks() { @Override public void onClose() {} @Override public void onInsertDraft(String t) {} @Override public void onOpenFile(String p, int l) {} };
        setOrientation(VERTICAL); setClickable(true); setFocusableInTouchMode(true);
        LinearLayout hdr = hRow(ctx); hdr.setMinimumHeight(theme.dp(44)); hdr.setPadding(theme.dp(10), theme.dp(4), theme.dp(6), theme.dp(6));
        hdr.addView(hdrIcon = iconView(ctx), lp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(8), 0, 0f));
        LinearLayout tCol = vCol(ctx); hdrTitle = WorkspaceGitDiffView.tv(ctx, true); hdrTitle.setText(NativeTheme.t("Git")); hdrSub = ellipTv(ctx, true);
        tCol.addView(hdrTitle, mw()); tCol.addView(hdrSub, mw()); hdr.addView(tCol, new LayoutParams(0, WC, 1f));
        hdr.addView(refreshBtn = iconBtn(ctx, theme, "ic_refresh", NativeTheme.t("刷新"), this::refresh), new LayoutParams(theme.dp(34), theme.dp(34)));
        hdr.addView(closeBtn = iconBtn(ctx, theme, "ic_close", NativeTheme.t("关闭"), this.callbacks::onClose), new LayoutParams(theme.dp(34), theme.dp(34)));
        addView(hdr, mw()); addView(hdrDiv = div(ctx, theme));
        syncBar = vCol(ctx); syncBar.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6)); syncBar.setVisibility(GONE);
        LinearLayout brRow = hRow(ctx); branchPill = ellipTv(ctx, true); branchPill.setBackground(branchBg);
        branchPill.setClickable(true); branchPill.setFocusable(true); branchPill.setOnClickListener(v -> switchTab("branches"));
        statePill = new PageShellKit.StatusPill(ctx, theme, "warn", "", false); statePill.setVisibility(GONE); upstreamTv = ellipTv(ctx, true);
        brRow.addView(branchPill, ww()); brRow.addView(statePill, lp(WC, WC, theme.dp(6), 0, 0, 0, 0f)); brRow.addView(upstreamTv, lp(0, WC, theme.dp(6), 0, 0, 0, 1f));
        syncBar.addView(brRow, mw());
        LinearLayout actRow = hRow(ctx); fetchBtn = addBtn(actRow, theme, NativeTheme.t("抓取"), "ghost", 0, this::doFetch);
        pullBtn = addBtn(actRow, theme, NativeTheme.t("拉取"), "ghost", 6, this::doPull); pushBtn = addBtn(actRow, theme, NativeTheme.t("推送"), "primary", 6, this::doPush);
        syncBar.addView(actRow, lp(MP, WC, 0, theme.dp(6), 0, 0, 0f)); addView(syncBar, mw());
        syncDiv = div(ctx, theme); syncDiv.setVisibility(GONE); addView(syncDiv);
        tabs = new FormControlsKit.SegmentedBar(ctx, theme); tabs.setOptions(new String[] { "changes", "history", "branches" }, new String[] { NativeTheme.t("改动"), NativeTheme.t("历史"), NativeTheme.t("分支") });
        tabs.setSelected("changes"); tabs.setOnSelect(this::switchTab); tabs.setVisibility(GONE);
        addView(tabs, lp(MP, WC, theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6), 0f));
        tabBody = vCol(ctx); selectBar = strip(ctx, theme, 12, 4);
        selectAllBox = WorkspaceGitDiffView.tv(ctx, true); selectAllBox.setGravity(Gravity.CENTER); selectAllBox.setBackground(selectBoxBg);
        selectAllTv = WorkspaceGitDiffView.tv(ctx, true); selectHintTv = ellipTv(ctx, true);
        LinearLayout selWrap = hRow(ctx); selWrap.setClickable(true); selWrap.setFocusable(true); selWrap.setOnClickListener(v -> toggleSelectAll());
        selWrap.addView(selectAllBox, lp(theme.dp(16), theme.dp(16), 0, 0, theme.dp(6), 0, 0f)); selWrap.addView(selectAllTv, ww());
        selectBar.addView(selWrap, ww()); selectBar.addView(new View(ctx), new LayoutParams(0, 1, 1f)); selectBar.addView(selectHintTv, lp(WC, WC, theme.dp(8), 0, 0, 0, 0f));
        tabBody.addView(selectBar, mw());
        filterBar = strip(ctx, theme, 12, 4); filterBar.addView(filterLabel = ellipTv(ctx, false), new LayoutParams(0, WC, 1f));
        filterClearBtn = addBtn(filterBar, theme, NativeTheme.t("看全部"), "ghost", 8, () -> { historyFile = ""; loadHistory(false); }); tabBody.addView(filterBar, mw());
        branchTopBar = strip(ctx, theme, 10, 4); newBranchBtn = addBtn(branchTopBar, theme, "+ " + NativeTheme.t("新建并切过去"), "primary", 0, this::promptNewBranch); tabBody.addView(branchTopBar, mw());
        emptyState = new PageShellKit.EmptyState(ctx, theme, "ic_git_branch", "", ""); emptyState.setVisibility(GONE); tabBody.addView(emptyState, new LayoutParams(MP, 0, 1f));
        listView = new RecyclerView(ctx); listView.setLayoutManager(new LinearLayoutManager(ctx)); listView.setAdapter(adapter = new GitListAdapter(theme));
        listView.setItemAnimator(null); listView.setOverScrollMode(OVER_SCROLL_NEVER); listView.setClipToPadding(false); listView.setPadding(theme.dp(10), theme.dp(2), theme.dp(10), theme.dp(8));
        tabBody.addView(listView, new LayoutParams(MP, 0, 1f));
        commitBox = vCol(ctx); commitBox.setVisibility(GONE); commitBox.addView(commitDiv = div(ctx, theme));
        LinearLayout cIn = vCol(ctx); cIn.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
        commitInput = new EditText(ctx); commitInput.setHint(NativeTheme.t("提交说明：这次改了什么（必填）")); commitInput.setMinLines(2); commitInput.setMaxLines(4); commitInput.setGravity(Gravity.TOP | Gravity.START); commitInput.clearFocus();
        cIn.addView(commitInput, mw()); LinearLayout cBtns = hRow(ctx);
        aiBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("让 Antigravity 写说明并提交"), "ghost", true, this::insertAiCommitDraft);
        cBtns.addView(aiBtn, new LayoutParams(0, WC, 1f)); commitBtn = addBtn(cBtns, theme, "", "primary", 8, () -> doCommit(false, ""));
        cIn.addView(cBtns, lp(MP, WC, 0, theme.dp(6), 0, 0, 0f)); commitBox.addView(cIn, mw()); tabBody.addView(commitBox, mw());
        diffView = new WorkspaceGitDiffView(ctx, theme, new WorkspaceGitDiffView.Actions() {
            @Override public void onBack() { back(); }
            @Override public void onOpenFile(String p, int line) { openRepoFile(p, line); }
            @Override public void onDiscardFile(String p) { confirmDiscard(findChange(p), p); }
            @Override public void onFileHistory(String p) { closeDiffView(); historyFile = p; activeTab = "history"; tabs.setSelected("history"); renderTab(); }
            @Override public void onSelectCommitFile(String p) { openCommitDiff(activeCommitHash, p); }
            @Override public void onShowFullCommitDiff() { openCommitDiff(activeCommitHash, ""); }
        });
        diffView.setVisibility(GONE); addView(tabBody, new LayoutParams(MP, 0, 1f)); addView(diffView, new LayoutParams(MP, 0, 1f));
        applyTheme(theme); if (initialDir != null && !initialDir.isEmpty()) open(initialDir, "", "changes");
    }

    public void open(String nextDir) { open(nextDir, "", "changes"); }
    public void open(String nextDir, String filePath, String initialTab) {
        if (destroyed) return;
        String clean = nextDir == null ? "" : nextDir.trim();
        if (!clean.equals(dir)) { commitInput.setText(""); checkedPaths.clear(); knownPaths.clear(); }
        dir = clean; status = null; logEntries.clear(); activeCommit = null; activeCommitHash = "";
        activeTab = ("history".equals(initialTab) || "branches".equals(initialTab)) ? initialTab : "changes";
        historyFile = "history".equals(activeTab) && filePath != null ? filePath : "";
        pendingOpenFile = (filePath != null && !filePath.isEmpty() && !"history".equals(activeTab)) ? filePath : "";
        tabs.setSelected(activeTab); closeDiffView(); hdrSub.setText(WorkspaceFiles.name(dir)); refresh();
    }
    public void setInsets(int l, int t, int r, int b) { if (getPaddingLeft() != l || getPaddingTop() != t || getPaddingRight() != r || getPaddingBottom() != b) setPadding(l, t, r, b); }
    public boolean back() {
        if (!showingDiff) return false;
        if (viewingCommitFileDiff && activeCommit != null) { bodyGen++; viewingCommitFileDiff = false; diffView.showCommit(activeCommit, NativeTheme.t("← 返回历史")); return true; }
        closeDiffView(); return true;
    }
    public void destroy() { destroyed = true; dismissDialog(); io.shutdownNow(); main.removeCallbacksAndMessages(null); }

    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; adapter.theme = next; SkinRules r = next.tokens.rules;
        int pageBg = SkinPageMetrics.pageBgColor(next.tokens, next.dark), panelBg = SkinPageMetrics.panelBgColor(next.tokens, next.dark), sw = next.borderPx(SkinPageMetrics.cardStrokeDp(r));
        setBackgroundColor(pageBg);
        for (View d : new View[] { hdrDiv, syncDiv, commitDiv }) d.setBackgroundColor(next.divider);
        ThemeIcons.applyTo(hdrIcon, "ic_git_branch", next.accent);
        for (ImageView b : new ImageView[] { refreshBtn, closeBtn }) b.setBackground(WorkspaceFilesPane.ripple(next, 8, 0));
        ThemeIcons.applyTo(refreshBtn, "ic_refresh", next.fgSub); ThemeIcons.applyTo(closeBtn, "ic_close", next.fgSub);
        WorkspaceGitDiffView.styleTv(hdrTitle, next, 14.5f, true, false, next.fg); WorkspaceGitDiffView.styleTv(hdrSub, next, 11.5f, false, false, next.fgMuted);
        syncBar.setBackgroundColor(panelBg); branchBg.setColor(pageBg); branchBg.setCornerRadius(next.dpF(r.cornerOrZeroDp(8f)));
        branchBg.setStroke(sw, sw > 0 ? SkinPageMetrics.cardStrokeColor(next.tokens) : 0); branchPill.setPadding(next.dp(8), next.dp(3), next.dp(8), next.dp(3));
        WorkspaceGitDiffView.styleTv(branchPill, next, 12.5f, true, true, next.fg); WorkspaceGitDiffView.styleTv(upstreamTv, next, 11.5f, false, true, next.fgMuted);
        statePill.applyTheme(next); tabs.applyTheme(next); emptyState.applyTheme(next);
        for (TextView b : new TextView[] { fetchBtn, pullBtn, filterClearBtn, aiBtn }) PageShellKit.StyledButton.styleButton(b, next, "ghost", true);
        for (TextView b : new TextView[] { pushBtn, newBranchBtn, commitBtn }) PageShellKit.StyledButton.styleButton(b, next, "primary", true);
        WorkspaceGitDiffView.styleTv(selectAllTv, next, 12f, false, false, next.fgSub); WorkspaceGitDiffView.styleTv(selectHintTv, next, 11.5f, false, false, next.fgMuted);
        WorkspaceGitDiffView.styleTv(filterLabel, next, 12f, false, true, next.fgSub); WorkspaceGitDiffView.styleInputBox(commitInput, next, false);
        android.graphics.drawable.Drawable sp = ThemeIcons.get(getContext(), "ic_spark", aiBtn.getCurrentTextColor());
        if (sp != null) { int sz = next.dp(14); sp.setBounds(0, 0, sz, sz); aiBtn.setCompoundDrawablesRelative(sp, null, null, null); aiBtn.setCompoundDrawablePadding(next.dp(5)); }
        syncSelectAllUi(); diffView.applyTheme(next); if (adapter.getItemCount() > 0) adapter.notifyItemRangeChanged(0, adapter.getItemCount(), "theme");
    }

    public void refresh() {
        if (destroyed || dir.isEmpty()) return;
        if (showingDiff) closeDiffView();
        final String reqDir = dir; final long gen = ++statusGen; bodyGen++;
        showEmpty("ic_git_branch", NativeTheme.t("读取中…"), "", null, null);
        submit(() -> backend.status(reqDir, ""), st -> {
            if (destroyed || gen != statusGen || !reqDir.equals(dir)) return;
            if (!st.isRepo()) {
                status = null; pendingOpenFile = ""; hideChrome(); String t = st.root().isEmpty() ? reqDir : st.root(); hdrSub.setText(WorkspaceFiles.name(t));
                showEmpty("ic_git_branch", NativeTheme.t("这个文件夹还不是 git 仓库。"), t, NativeTheme.t("在这里建一个仓库"), () -> runOp("init", reqDir, fp -> backend.initRepo(reqDir), r -> finishOp(reqDir, r, NativeTheme.t("已建好仓库")), ""));
                return;
            }
            if (!st.rawError().isEmpty()) { status = null; pendingOpenFile = ""; hideChrome(); showEmpty("ic_warn", st.rawError(), "", null, null); return; }
            status = st; Set<String> present = new LinkedHashSet<>(); Map<String, String> relMap = new LinkedHashMap<>();
            for (WorkspaceGitModels.FileChange f : st.changes()) { present.add(f.path()); relMap.put(f.path(), f.status()); if (!knownPaths.contains(f.path())) checkedPaths.add(f.path()); }
            checkedPaths.retainAll(present); knownPaths.clear(); knownPaths.addAll(present);
            callbacks.onGitStatusUpdated(st.root(), Map.copyOf(relMap));
            String name = WorkspaceFiles.name(opDir());
            hdrSub.setText(name + " · " + (st.changes().isEmpty() ? NativeTheme.t("没有改动") : NativeTheme.f("{0} 个文件有改动", st.changes().size())));
            renderSyncBar(); tabs.setVisibility(VISIBLE); renderTab();
            String pf = pendingOpenFile; pendingOpenFile = "";
            if (!pf.isEmpty()) openWorkingDiff(pf);
        }, err -> { if (!destroyed && gen == statusGen && reqDir.equals(dir)) { status = null; pendingOpenFile = ""; hideChrome(); showEmpty("ic_warn", err, "", null, null); } });
    }

    private void hideChrome() { syncBar.setVisibility(GONE); syncDiv.setVisibility(GONE); tabs.setVisibility(GONE); commitBox.setVisibility(GONE); }
    private void renderSyncBar() {
        if (status == null) { syncBar.setVisibility(GONE); syncDiv.setVisibility(GONE); return; }
        syncBar.setVisibility(VISIBLE); syncDiv.setVisibility(VISIBLE);
        branchPill.setText("⎇ " + (status.branch().isEmpty() ? "HEAD" : status.branch()));
        boolean stFlag = status.merging() || status.rebasing() || status.detached(); statePill.setVisibility(stFlag ? VISIBLE : GONE);
        if (stFlag) statePill.setStatus(status.merging() || status.rebasing() ? "err" : "warn", status.merging() ? "MERGE" : (status.rebasing() ? "REBASE" : "HEAD"));
        upstreamTv.setText((status.upstream().isEmpty() ? NativeTheme.t("还没关联远端分支") : ("→ " + status.upstream())) + (status.ahead() > 0 ? " ↑" + status.ahead() : "") + (status.behind() > 0 ? " ↓" + status.behind() : ""));
        boolean busy = busyOp != null;
        fetchBtn.setText(NativeTheme.t("抓取") + ("fetch".equals(busyOp) ? " …" : ""));
        pullBtn.setText(NativeTheme.t("拉取") + (status.behind() > 0 ? " ↓" + status.behind() : "") + ("pull".equals(busyOp) ? " …" : ""));
        pushBtn.setText(NativeTheme.t("推送") + (status.ahead() > 0 ? " ↑" + status.ahead() : "") + ("push".equals(busyOp) ? " …" : ""));
        setEnabledVisual(fetchBtn, !busy); setEnabledVisual(pullBtn, !busy && !status.upstream().isEmpty()); setEnabledVisual(pushBtn, !busy);
    }
    private void switchTab(String next) { if (next != null && !next.isEmpty()) { activeTab = next; historyFile = ""; pendingOpenFile = ""; closeDiffView(); renderTab(); } }
    private void renderTab() {
        if (status == null) return;
        selectBar.setVisibility(GONE); filterBar.setVisibility(GONE); branchTopBar.setVisibility(GONE); commitBox.setVisibility(GONE);
        if ("history".equals(activeTab)) { loadHistory(false); return; }
        if ("branches".equals(activeTab)) { loadBranches(); return; }
        List<WorkspaceGitModels.FileChange> list = status.changes();
        if (list.isEmpty()) { showEmpty("ic_check", NativeTheme.t("工作区是干净的：上次提交之后没有改动。"), "", null, null); return; }
        hideEmpty(); selectBar.setVisibility(VISIBLE); commitBox.setVisibility(VISIBLE); syncSelectAllUi();
        List<ListRow> rows = new ArrayList<>(list.size()); for (WorkspaceGitModels.FileChange f : list) rows.add(new ListRow(ROW_CHANGE, "ch:" + f.path(), f, checkedPaths.contains(f.path()), null, null, ""));
        adapter.submitList(rows);
    }
    private void loadHistory(boolean append) {
        final String reqDir = opDir(), reqFile = historyFile; final long gen = ++bodyGen;
        if (!append) { logEntries.clear(); logHasMore = false; showEmpty("ic_git_branch", NativeTheme.t("读取中…"), "", null, null); }
        submit(() -> backend.log(reqDir, reqFile, 50, append ? logEntries.size() : 0, ""), page -> {
            if (destroyed || gen != bodyGen || !"history".equals(activeTab) || !reqDir.equals(opDir())) return;
            logEntries.addAll(page.entries()); logHasMore = page.hasMore(); filterBar.setVisibility(reqFile.isEmpty() ? GONE : VISIBLE);
            if (!reqFile.isEmpty()) filterLabel.setText(NativeTheme.f("只看 {0} 的历史", reqFile));
            if (logEntries.isEmpty()) { showEmpty("ic_git_branch", NativeTheme.t("还没有提交记录。"), "", null, null); return; }
            hideEmpty(); List<ListRow> rows = new ArrayList<>(logEntries.size() + 1);
            for (WorkspaceGitModels.LogEntry e : logEntries) rows.add(new ListRow(ROW_LOG, "log:" + e.hash(), null, false, e, null, ""));
            if (logHasMore) rows.add(new ListRow(ROW_MORE, "more:" + logEntries.size(), null, false, null, null, NativeTheme.t("加载更多")));
            adapter.submitList(rows);
        }, err -> { if (!destroyed && gen == bodyGen) showEmpty("ic_warn", err, "", null, null); });
    }
    private void loadBranches() {
        final String reqDir = opDir(); final long gen = ++bodyGen; branchTopBar.setVisibility(VISIBLE); showEmpty("ic_git_branch", NativeTheme.t("读取中…"), "", null, null);
        submit(() -> backend.branches(reqDir, ""), bl -> {
            if (destroyed || gen != bodyGen || !"branches".equals(activeTab) || !reqDir.equals(opDir())) return;
            hideEmpty(); List<ListRow> rows = new ArrayList<>(); List<WorkspaceGitModels.Branch> local = new ArrayList<>(), remote = new ArrayList<>();
            for (WorkspaceGitModels.Branch b : bl.branches()) (b.remote() ? remote : local).add(b);
            rows.add(secRow("sec:l", "本地分支"));
            if (local.isEmpty()) rows.add(secRow("sec:nl", "还没有提交，所以也还没有分支。"));
            else for (WorkspaceGitModels.Branch b : local) rows.add(new ListRow(ROW_BRANCH, "br:l:" + b.name(), null, false, null, b, ""));
            if (!remote.isEmpty()) { rows.add(secRow("sec:r", "只在远端的分支")); for (WorkspaceGitModels.Branch b : remote) rows.add(new ListRow(ROW_BRANCH, "br:r:" + b.name(), null, false, null, b, "")); }
            if (bl.remotes().isEmpty()) rows.add(secRow("sec:nr", "这个仓库还没有设置远端（remote），推送和拉取用不了。"));
            adapter.submitList(rows);
        }, err -> { if (!destroyed && gen == bodyGen) showEmpty("ic_warn", err, "", null, null); });
    }

    private <T> void loadDiff(boolean cf, String bl, Callable<T> task, Consumer<T> onOk) {
        final long gen = ++bodyGen; showingDiff = true; viewingCommitFileDiff = cf; diffView.setVisibility(VISIBLE); tabBody.setVisibility(GONE); diffView.showLoading(bl);
        submit(task, val -> { if (!destroyed && gen == bodyGen && showingDiff) onOk.accept(val); }, err -> { if (!destroyed && gen == bodyGen && showingDiff) diffView.showError(bl, err); });
    }
    private void openWorkingDiff(String rel) { String d = opDir(), bl = NativeTheme.t("← 返回改动列表"); loadDiff(false, bl, () -> backend.diff(d, rel, false, ""), dr -> diffView.showDiff(dr.files(), dr.truncated(), bl, rel, true, findChange(rel) != null)); }
    private void openCommitDetail(String h) { String d = opDir(), bl = NativeTheme.t("← 返回历史"); activeCommitHash = h; activeCommit = null; loadDiff(false, bl, () -> backend.show(d, h, ""), dt -> { activeCommit = dt; diffView.showCommit(dt, bl); }); }
    private void openCommitDiff(String h, String rel) { if (h != null && !h.isEmpty()) { String d = opDir(), bl = NativeTheme.t("← 返回这次提交"); loadDiff(true, bl, () -> backend.diffCommit(d, h, rel, ""), dr -> diffView.showDiff(dr.files(), dr.truncated(), bl, rel, false, false)); } }
    private void closeDiffView() { bodyGen++; showingDiff = false; viewingCommitFileDiff = false; diffView.setVisibility(GONE); tabBody.setVisibility(VISIBLE); }

    private void doFetch() { String d = opDir(); runOp("fetch", d, fp -> backend.fetch(d, fp), r -> finishOp(d, r, NativeTheme.t("完成")), ""); }
    private void doPull() {
        String d = opDir(), br = status != null ? status.branch() : "", up = status != null ? status.upstream() : "";
        runOp("pull", d, fp -> backend.pull(d, fp), r -> { if (r.isDiverged()) trackDialog(WorkspaceGitDiffView.showDivergedHelpDialog(act(), theme, d, br, up, p -> { callbacks.onInsertDraft(p); callbacks.onClose(); })); else finishOp(d, r, NativeTheme.t("完成")); }, "");
    }
    private void doPush() {
        if (status == null) return;
        String d = opDir(); boolean noUp = status.upstream().isEmpty();
        Runnable exec = () -> runOp("push", d, fp -> backend.push(d, noUp, fp), r -> finishOp(d, r, NativeTheme.t("完成")), "");
        if (noUp) trackDialog(WorkspaceGitDiffView.showConfirmDialog(act(), theme, NativeTheme.t("推送"), NativeTheme.f("第一次推送 {0}：会在远端建一个同名分支并关联起来。继续？", status.branch()), NativeTheme.t("继续"), false, exec)); else exec.run();
    }
    private void doCommit(boolean retriedId, String trustFp) {
        if (status == null) return;
        List<String> files = selectedFiles(); if (files.isEmpty()) { toast(NativeTheme.t("没选要提交的文件")); return; }
        String msg = commitInput.getText() == null ? "" : commitInput.getText().toString().trim();
        if (msg.isEmpty()) { toast(NativeTheme.t("写一句提交说明")); commitInput.requestFocus(); return; }
        String d = opDir();
        runOp("commit", d, fp -> backend.commit(d, msg, files, fp), r -> {
            if (r.isNoIdentity() && !retriedId) { promptIdentityAndCommit(d); return; }
            if (r.ok() && d.equals(opDir())) { checkedPaths.clear(); knownPaths.clear(); if (msg.equals(commitInput.getText() == null ? "" : commitInput.getText().toString().trim())) commitInput.setText(""); }
            finishOp(d, r, NativeTheme.t("已提交"));
        }, trustFp);
    }
    private void promptIdentityAndCommit(String reqDir) {
        submit(() -> { try { return backend.getIdentity(reqDir, ""); } catch (IOException ignored) { return new WorkspaceGitModels.Identity("", "", true); /* 查询失败允许手填 */ } },
            id -> trackDialog(WorkspaceGitDiffView.showIdentityDialog(act(), theme, id, (n, e) -> runOp("identity", reqDir, fp -> backend.setIdentity(reqDir, n, e, true, fp),
                r -> { if (r.ok() && reqDir.equals(opDir())) doCommit(true, ""); else if (!r.ok()) toast(r.error().isEmpty() ? NativeTheme.t("操作失败") : r.error()); }, ""))), this::toast);
    }
    private void confirmDiscard(WorkspaceGitModels.FileChange ch, String rel) {
        if (rel == null || rel.isEmpty()) return;
        String d = opDir(); Runnable exec = () -> runOp("discard", d, fp -> backend.discard(d, List.of(rel), fp), r -> { if (r.ok() && d.equals(opDir())) closeDiffView(); finishOp(d, r, NativeTheme.t("已撤销")); }, "");
        if (ch != null && (ch.untracked() || "A".equals(ch.status()))) trackDialog(WorkspaceGitDiffView.showConfirmDialog(act(), theme, NativeTheme.t("撤销改动"), NativeTheme.f("{0} 是新文件，撤销就是删掉它。确定？", rel), NativeTheme.t("撤销改动"), true, exec));
        else trackDialog(WorkspaceGitDiffView.showDiscardConfirmDialog(act(), theme, List.of(rel), exec));
    }
    private void execSwitch(String name, boolean create) { String d = opDir(); runOp("switch", d, fp -> backend.switchBranch(d, name, create, fp), r -> { if (r.ok() && d.equals(opDir())) { checkedPaths.clear(); knownPaths.clear(); } finishOp(d, r, NativeTheme.t("已切换")); }, ""); }
    private void promptNewBranch() { trackDialog(WorkspaceGitDiffView.showNewBranchDialog(act(), theme, n -> execSwitch(n, true))); }
    private void onSwitchBranch(WorkspaceGitModels.Branch b) {
        if (b == null || b.current()) return;
        if (status != null && !status.changes().isEmpty()) {
            String lbl = NativeTheme.t(b.remote() ? "检出" : "切换");
            trackDialog(WorkspaceGitDiffView.showConfirmDialog(act(), theme, lbl + " " + b.name(), NativeTheme.f("{0} 个文件有改动", status.changes().size()) + "\n" + NativeTheme.t("新分支从当前提交开始；没提交的改动会跟着带过去。"), lbl, false, () -> execSwitch(b.name(), false)));
        } else execSwitch(b.name(), false);
    }
    private void runOp(String op, String reqDir, OpCall call, Consumer<WorkspaceGitModels.OpResult> onDone, String trustFp) {
        if (destroyed || busyOp != null) return;
        busyOp = op; renderSyncBar(); syncSelectAllUi();
        submit(() -> call.run(trustFp == null ? "" : trustFp), res -> {
            busyOp = null; renderSyncBar(); syncSelectAllUi();
            if (res.isUntrusted()) {
                if (!reqDir.equals(opDir())) return;
                WorkspaceGitModels.UntrustedRepo u = res.untrusted();
                String trustDir = !reqDir.isEmpty() ? reqDir : u.dir();
                WorkspaceGitModels.UntrustedRepo shown = trustDir.equals(u.dir()) ? u : new WorkspaceGitModels.UntrustedRepo(trustDir, u.fp(), u.risks(), u.message());
                trackDialog(WorkspaceGitDiffView.showUntrustedDialog(act(), theme, shown, () -> { backend.trustRepo(trustDir, u.fp()); runOp(op, trustDir, call, onDone, u.fp()); }));
                return;
            }
            onDone.accept(res);
        }, err -> { busyOp = null; renderSyncBar(); syncSelectAllUi(); toast(err); });
    }
    private void finishOp(String reqDir, WorkspaceGitModels.OpResult r, String okFallback) {
        if (!r.ok()) { toast(r.error().isEmpty() ? NativeTheme.t("操作失败") : r.error()); return; }
        toast(r.output().isEmpty() ? okFallback : r.output()); if (reqDir.equals(opDir())) refresh();
    }
    private String opDir() { return (status != null && !status.root().isEmpty()) ? status.root() : dir; }
    private void insertAiCommitDraft() {
        List<String> files = selectedFiles(); if (files.isEmpty()) return;
        callbacks.onInsertDraft(NativeTheme.f("请看一下 {0} 里这些文件的改动，写一句简洁的提交说明，然后只提交它们：{1}", opDir(), String.join("、", files))); callbacks.onClose();
    }
    private void toggleSelectAll() {
        if (status == null || status.changes().isEmpty()) return;
        if (checkedPaths.size() >= status.changes().size()) checkedPaths.clear(); else for (WorkspaceGitModels.FileChange f : status.changes()) checkedPaths.add(f.path());
        renderTab();
    }
    private void syncSelectAllUi() {
        int total = status == null ? 0 : status.changes().size(), n = selectedFiles().size(); styleCheck(selectAllBox, selectBoxBg, total > 0 && n == total, theme);
        selectAllTv.setText(NativeTheme.t("全选") + " (" + n + "/" + total + ")"); selectHintTv.setText(NativeTheme.t("点文件看改了哪几行"));
        commitBtn.setText(NativeTheme.f("提交选中的 {0} 个文件", n)); setEnabledVisual(commitBtn, n > 0 && busyOp == null); setEnabledVisual(aiBtn, n > 0);
    }
    private List<String> selectedFiles() { if (status == null) return List.of(); List<String> o = new ArrayList<>(); for (WorkspaceGitModels.FileChange f : status.changes()) if (checkedPaths.contains(f.path())) o.add(f.path()); return o; }
    private WorkspaceGitModels.FileChange findChange(String p) { if (status != null && p != null) for (WorkspaceGitModels.FileChange f : status.changes()) if (p.equals(f.path())) return f; return null; }
    private void openRepoFile(String rel, int line) { if (rel == null || rel.isEmpty()) return; String base = opDir(); callbacks.onOpenFile(rel.startsWith("/") ? rel : (base.endsWith("/") ? base + rel : base + "/" + rel), Math.max(0, line)); }
    private void showEmpty(String ic, String t, String s, String aLbl, Runnable a) { listView.setVisibility(GONE); emptyState.setVisibility(VISIBLE); emptyState.setContent(ic, t, s); emptyState.setAction(aLbl, a); }
    private void hideEmpty() { emptyState.setVisibility(GONE); listView.setVisibility(VISIBLE); }
    private void trackDialog(Dialog d) { dismissDialog(); activeDialog = d; if (d != null) d.setOnDismissListener(x -> { if (activeDialog == d) activeDialog = null; }); }
    private void dismissDialog() { if (activeDialog == null) return; try { activeDialog.dismiss(); } catch (Exception ignored) { /* 窗口已销毁时忽略 */ } activeDialog = null; }
    private void toast(String msg) { if (!destroyed && msg != null && !msg.isEmpty()) Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show(); }
    private Activity act() { for (Context c = getContext(); c instanceof android.content.ContextWrapper cw; c = cw.getBaseContext()) if (c instanceof Activity a) return a; return getContext() instanceof Activity a ? a : null; }
    private <T> void submit(Callable<T> task, Consumer<T> onOk, Consumer<String> onErr) {
        if (destroyed || io.isShutdown()) return;
        try {
            io.submit(() -> {
                try { T val = task.call(); main.post(() -> { if (!destroyed) onOk.accept(val); }); }
                catch (Exception e) { String m = e.getMessage(), err = (m == null || m.trim().isEmpty()) ? NativeTheme.t("操作失败") : (m.length() > 220 ? m.substring(0, 220) + "…" : m); main.post(() -> { if (!destroyed) onErr.accept(err); }); }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* 销毁并发期间忽略 */ }
    }

    private final class GitListAdapter extends ListAdapter<ListRow, GitListAdapter.VH> {
        private static final DiffUtil.ItemCallback<ListRow> DIFF = new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull ListRow a, @NonNull ListRow b) { return a.kind() == b.kind() && a.key().equals(b.key()); }
            @Override public boolean areContentsTheSame(@NonNull ListRow a, @NonNull ListRow b) { return a.equals(b); }
        };
        NativeTheme theme; GitListAdapter(NativeTheme t) { super(DIFF); this.theme = t; }
        @Override public int getItemViewType(int pos) { return getItem(pos).kind(); }
        @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) { return new VH(parent.getContext()); }
        @Override public void onBindViewHolder(@NonNull VH h, int pos) { h.bind(getItem(pos), theme); }

        final class VH extends RecyclerView.ViewHolder {
            final LinearLayout row, textCol; final TextView box, badge, mainTv, subTv, actBtn;
            final GradientDrawable boxBg = new GradientDrawable(), cardBg = new GradientDrawable();
            ListRow bound;
            VH(Context c) {
                super(hRow(c)); row = (LinearLayout) itemView; row.setLayoutParams(new RecyclerView.LayoutParams(MP, WC));
                box = WorkspaceGitDiffView.tv(c, true); box.setGravity(Gravity.CENTER); box.setBackground(boxBg);
                badge = WorkspaceGitDiffView.tv(c, true); badge.setGravity(Gravity.CENTER);
                textCol = vCol(c); mainTv = WorkspaceGitDiffView.tv(c, false); subTv = ellipTv(c, true);
                textCol.addView(mainTv, mw()); textCol.addView(subTv, mw());
                actBtn = PageShellKit.StyledButton.makeButton(c, theme, "", "ghost", true, () -> { if (bound == null) return; if (bound.kind() == ROW_CHANGE) confirmDiscard(bound.change(), bound.change().path()); else if (bound.kind() == ROW_BRANCH) onSwitchBranch(bound.branch()); else if (bound.kind() == ROW_MORE) loadHistory(true); });
                row.addView(box, ww()); row.addView(badge, ww()); row.addView(textCol, new LayoutParams(0, WC, 1f)); row.addView(actBtn, ww());
                box.setOnClickListener(v -> { if (bound != null && bound.kind() == ROW_CHANGE) { if (!checkedPaths.remove(bound.change().path())) checkedPaths.add(bound.change().path()); renderTab(); } });
                row.setOnClickListener(v -> { if (bound == null) return; if (bound.kind() == ROW_CHANGE) openWorkingDiff(bound.change().path()); else if (bound.kind() == ROW_LOG) openCommitDetail(bound.log().hash()); else if (bound.kind() == ROW_BRANCH) onSwitchBranch(bound.branch()); });
            }
            void bind(ListRow r, NativeTheme t) {
                bound = r; int k = r.kind(); MarginLayoutParams mlp = (MarginLayoutParams) row.getLayoutParams();
                box.setVisibility(GONE); badge.setVisibility(GONE); subTv.setVisibility(GONE); actBtn.setVisibility(GONE); textCol.setVisibility(VISIBLE);
                if (k == ROW_SECTION || k == ROW_MORE) {
                    row.setBackground(null); row.setClickable(false); row.setGravity(k == ROW_MORE ? Gravity.CENTER : Gravity.START);
                    mlp.topMargin = t.dp(k == ROW_MORE ? 6 : 8); mlp.bottomMargin = t.dp(k == ROW_MORE ? 8 : 3); row.setPadding(t.dp(2), 0, t.dp(2), 0);
                    if (k == ROW_SECTION) { mainTv.setSingleLine(false); mainTv.setEllipsize(null); WorkspaceGitDiffView.styleTv(mainTv, t, 11.5f, true, false, t.fgMuted); mainTv.setText(r.label()); }
                    else { textCol.setVisibility(GONE); actBtn.setVisibility(VISIBLE); actBtn.setText(r.label()); PageShellKit.StyledButton.styleButton(actBtn, t, "ghost", true); ms(actBtn, 0); }
                    return;
                }
                row.setClickable(true); row.setGravity(Gravity.CENTER_VERTICAL); mlp.topMargin = 0; mlp.bottomMargin = t.dp(5);
                SkinRules sr = t.tokens.rules; int sw = t.borderPx(SkinPageMetrics.cardStrokeDp(sr));
                cardBg.setColor(SkinPageMetrics.panelBgColor(t.tokens, t.dark)); cardBg.setCornerRadius(t.dpF(sr.cornerOrZeroDp(9f))); cardBg.setStroke(sw, sw > 0 ? SkinPageMetrics.cardStrokeColor(t.tokens) : 0);
                row.setBackground(cardBg); row.setPadding(t.dp(9), t.dp(8), t.dp(9), t.dp(8));
                mainTv.setSingleLine(true); mainTv.setEllipsize(k == ROW_CHANGE ? android.text.TextUtils.TruncateAt.MIDDLE : android.text.TextUtils.TruncateAt.END);
                if (k == ROW_CHANGE) {
                    WorkspaceGitModels.FileChange f = r.change(); box.setVisibility(VISIBLE); styleCheck(box, boxBg, r.checked(), t); box.getLayoutParams().width = t.dp(18); box.getLayoutParams().height = t.dp(18);
                    badge.setVisibility(VISIBLE); WorkspaceGitDiffView.styleTv(badge, t, 12f, true, true, WorkspaceGitDiffView.statusColor(t, f.status())); badge.setText(f.status()); badge.setMinWidth(t.dp(18)); ms(badge, t.dp(7));
                    WorkspaceGitDiffView.styleTv(mainTv, t, 12.5f, false, true, t.fg); mainTv.setText(f.displayPath()); ms(textCol, t.dp(4));
                    actBtn.setVisibility(VISIBLE); actBtn.setText(NativeTheme.t("撤销")); PageShellKit.StyledButton.styleButton(actBtn, t, "ghost", true); ms(actBtn, t.dp(6));
                } else if (k == ROW_LOG) {
                    WorkspaceGitModels.LogEntry e = r.log(); String refs = e.refs().isEmpty() ? "" : ("[" + String.join(", ", e.refs()).replace("HEAD -> ", "") + "] ");
                    ms(textCol, 0); WorkspaceGitDiffView.styleTv(mainTv, t, 13f, false, false, t.fg); mainTv.setText(refs + e.subject());
                    subTv.setVisibility(VISIBLE); WorkspaceGitDiffView.styleTv(subTv, t, 11f, false, true, t.fgMuted); subTv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
                    ((MarginLayoutParams) subTv.getLayoutParams()).topMargin = t.dp(3); String w = !e.relDate().isEmpty() ? e.relDate() : formatRelTime(e.timestampMs());
                    subTv.setText(e.shortHash() + " · " + e.author() + (w.isEmpty() ? "" : " · " + w));
                } else {
                    WorkspaceGitModels.Branch b = r.branch(); badge.setVisibility(VISIBLE); WorkspaceGitDiffView.styleTv(badge, t, 13f, true, false, t.accent); badge.setText(b.current() ? "✓" : ""); badge.setMinWidth(t.dp(18)); ms(badge, 0); ms(textCol, t.dp(4));
                    WorkspaceGitDiffView.styleTv(mainTv, t, 13f, b.current(), true, b.current() ? t.accent : t.fg); mainTv.setText(b.name());
                    String meta = (b.upstream() + (b.ahead() > 0 ? " ↑" + b.ahead() : "") + (b.behind() > 0 ? " ↓" + b.behind() : "")).trim();
                    WorkspaceGitDiffView.styleTv(subTv, t, 11f, false, true, t.fgMuted); subTv.setText(meta); subTv.setVisibility(meta.isEmpty() ? GONE : VISIBLE);
                    actBtn.setVisibility(b.current() ? GONE : VISIBLE);
                    if (!b.current()) { actBtn.setText(NativeTheme.t(b.remote() ? "检出" : "切换")); PageShellKit.StyledButton.styleButton(actBtn, t, "ghost", true); ms(actBtn, t.dp(6)); }
                }
            }
        }
    }

    private static ListRow secRow(String k, String zh) { return new ListRow(ROW_SECTION, k, null, false, null, null, NativeTheme.t(zh)); }
    private static void ms(View v, int px) { ((MarginLayoutParams) v.getLayoutParams()).setMarginStart(px); }
    private static LayoutParams mw() { return new LayoutParams(MP, WC); }
    private static LayoutParams ww() { return new LayoutParams(WC, WC); }
    private static void styleCheck(TextView tv, GradientDrawable bg, boolean ck, NativeTheme t) {
        bg.setCornerRadius(t.dpF(t.tokens.rules.cornerOrZeroDp(4f))); bg.setColor(ck ? t.accent : 0); bg.setStroke(t.borderPx(1.5f), ck ? t.accent : t.fgMuted);
        tv.setText(ck ? "✓" : ""); WorkspaceGitDiffView.styleTv(tv, t, 10.5f, true, false, t.tokens.onAccent);
    }
    private static TextView addBtn(LinearLayout row, NativeTheme t, String l, String v, int msDp, Runnable cb) { TextView b = PageShellKit.StyledButton.makeButton(row.getContext(), t, l, v, true, cb); row.addView(b, lp(WC, WC, t.dp(msDp), 0, 0, 0, 0f)); return b; }
    private static LinearLayout strip(Context c, NativeTheme t, int ph, int pv) { LinearLayout l = hRow(c); l.setPadding(t.dp(ph), t.dp(pv), t.dp(ph), t.dp(pv)); l.setVisibility(GONE); return l; }
    private static void setEnabledVisual(View v, boolean en) { v.setEnabled(en); v.setAlpha(en ? 1f : 0.42f); }
    private static LinearLayout hRow(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private static LinearLayout vCol(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(VERTICAL); return l; }
    private static ImageView iconView(Context c) { ImageView iv = new ImageView(c); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return iv; }
    private static ImageView iconBtn(Context c, NativeTheme t, String ic, String d, Runnable cb) { ImageView iv = iconView(c); int p = t.dp(7); iv.setPadding(p, p, p, p); iv.setContentDescription(d); iv.setTooltipText(d); iv.setFocusable(true); iv.setOnClickListener(v -> cb.run()); ThemeIcons.applyTo(iv, ic, t.fgSub); return iv; }
    private static TextView ellipTv(Context c, boolean end) { TextView v = WorkspaceGitDiffView.tv(c, true); v.setEllipsize(end ? android.text.TextUtils.TruncateAt.END : android.text.TextUtils.TruncateAt.MIDDLE); return v; }
    private static View div(Context c, NativeTheme t) { View d = new View(c); d.setLayoutParams(new LayoutParams(MP, t.borderPx(1f))); return d; }
    private static LayoutParams lp(int w, int h, int ms, int mt, int me, int mb, float wt) { LayoutParams l = wt > 0f ? new LayoutParams(w, h, wt) : new LayoutParams(w, h); l.setMarginStart(ms); l.topMargin = mt; l.setMarginEnd(me); l.bottomMargin = mb; return l; }
    private static String formatRelTime(long tsMs) { if (tsMs <= 0L) return ""; long s = Math.max(0L, (System.currentTimeMillis() - tsMs) / 1000L); return s < 60L ? s + "s" : (s < 3600L ? (s / 60L) + "m" : (s < 86400L ? (s / 3600L) + "h" : (s / 86400L) + "d")); }
}
