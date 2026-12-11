package ha.chi.mia.ui.files;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import ha.chi.mia.ui.model.ToolBrowserPolicy;
import ha.chi.mia.ui.model.ViewerModels;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.NativeMarkdownListHelper;
import ha.chi.mia.ui.widgets.PageShellKit;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** 原生文件查看器/编辑器面板（Markdown 双标签分块 144Hz 预览 + 代码编辑 + HTML/APK/兜底卡片 + 5 皮肤适配）。 */
public final class WorkspaceViewerPanel extends FrameLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String PREF_MD_MODE = "cc.vw.mdmode", PAYLOAD_THEME = "theme";
    private record MdChunkItem(int index, String raw, List<NativeMarkdownListHelper.MdBlock> blocks) {}
    private static final DiffUtil.ItemCallback<MdChunkItem> MD_DIFF = new DiffUtil.ItemCallback<>() {
        @Override public boolean areItemsTheSame(@NonNull MdChunkItem a, @NonNull MdChunkItem b) { return a.index() == b.index(); }
        @Override public boolean areContentsTheSame(@NonNull MdChunkItem a, @NonNull MdChunkItem b) { return a.raw().equals(b.raw()); }
    };

    private final Context appCtx; private final WorkspaceViewerBackend backend; private final WorkspaceViewerBackend.Callbacks callbacks;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = newDaemon("hachimia-viewer"), apkIo = newDaemon("hachimia-viewer-apk");
    private final ImageView hdrIcon, moreBtn, closeBtn, infoIcon;
    private final TextView titleTv, dirtyDotTv, metaTv, saveBtn, archiveBackBtn, archiveNameTv, htmlPreviewBtn, infoTitleTv, infoMetaTv, infoDescTv;
    private final PageShellKit.StatusPill statusPill; private final PageShellKit.EmptyState emptyState; private final FormControlsKit.SegmentedBar mdTabs;
    private final LinearLayout archiveBar, modeStrip, editorWrap, mdFormatRow, infoCard;
    private final HorizontalScrollView mdFormatScroll; private final ScrollView infoScroll; private final WorkspaceFilesChromeHelper.FlowWrapLayout infoActions;
    private final View hdrDiv, archiveDiv, modeDiv, mdFormatDiv;
    private final RecyclerView mdPreviewList; private final MdChunkAdapter mdAdapter; private final WorkspaceEditorPane editorPane;
    private final GradientDrawable infoCardBg = new GradientDrawable(), infoIconBg = new GradientDrawable();
    private final HardShadowDrawable infoCardHardBg = new HardShadowDrawable();
    private final List<TextView> mdFmtButtons = new ArrayList<>(8);
    private TextView apkInstallBtn; private NativeTheme theme;
    private String currentPath = "", archiveBackPath = "", archiveEntryName = "", currentMime = "";
    private ViewerModels.FileKind currentKind = ViewerModels.FileKind.TEXT;
    private long fileSize, fileMtime; private volatile long loadGen, mdRenderSeq; private int themeEpoch;
    private boolean hostReadOnly, hasTextDoc, binarySniffed, mdPreviewActive, installingApk, compactHeader;
    private volatile boolean destroyed; private Dialog activeDialog; private PopupWindow overflowPopup;

    public WorkspaceViewerPanel(Context ctx, NativeTheme theme, WorkspaceViewerBackend backend, WorkspaceViewerBackend.Callbacks callbacks) {
        super(ctx);
        this.appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        this.theme = theme; this.backend = backend; this.callbacks = callbacks;
        setClickable(true); setFocusableInTouchMode(true);
        editorPane = new WorkspaceEditorPane(ctx, theme, backend, callbacks); editorPane.setReloadRequestHandler(this::reloadCurrentFile);
        LinearLayout root = vCol(ctx), hdr = hRow(ctx), titleCol = vCol(ctx), metaRow = hRow(ctx);
        hdr.setMinimumHeight(theme.dp(44)); hdr.setPadding(theme.dp(10), theme.dp(4), theme.dp(6), theme.dp(6));
        hdr.addView(hdrIcon = iconView(ctx), llp(theme.dp(18), theme.dp(18), 0, 0, theme.dp(8), 0, 0f));
        titleTv = makeTv(ctx, true, TextUtils.TruncateAt.MIDDLE); dirtyDotTv = makeTv(ctx, true, null); dirtyDotTv.setText(" •"); dirtyDotTv.setVisibility(GONE);
        statusPill = new PageShellKit.StatusPill(ctx, theme, "neutral", "", false); statusPill.setVisibility(GONE); metaTv = makeTv(ctx, true, TextUtils.TruncateAt.END);
        metaRow.addView(statusPill, llp(WC, WC, 0, 0, theme.dp(6), 0, 0f)); metaRow.addView(metaTv, llp(0, WC, 0, 0, 0, 0, 1f));
        titleCol.addView(new TitleDotRow(ctx, titleTv, dirtyDotTv), mw()); titleCol.addView(metaRow, llp(MP, WC, 0, theme.dp(2), 0, 0, 0f));
        hdr.addView(titleCol, llp(0, WC, 0, 0, theme.dp(4), 0, 1f));
        saveBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("保存"), "primary", true, () -> editorPane.saveNow(false, null));
        saveBtn.setVisibility(GONE); hdr.addView(saveBtn, llp(WC, WC, theme.dp(4), 0, theme.dp(2), 0, 0f));
        hdr.addView(moreBtn = iconBtn(ctx, theme, "ic_more_horiz", NativeTheme.t("更多"), this::showOverflowMenu), new LinearLayout.LayoutParams(theme.dp(34), theme.dp(34)));
        hdr.addView(closeBtn = iconBtn(ctx, theme, "ic_close", NativeTheme.t("关闭"), () -> confirmClose(() -> { if (this.callbacks != null) this.callbacks.onClose(); })), new LinearLayout.LayoutParams(theme.dp(34), theme.dp(34)));
        root.addView(hdr, mw()); root.addView(hdrDiv = div(ctx, theme));

        archiveBar = hRow(ctx); archiveBar.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5)); archiveBar.setVisibility(GONE);
        archiveBackBtn = makeTv(ctx, true, null); archiveBackBtn.setText("← " + NativeTheme.t("返回压缩包")); archiveBackBtn.setPadding(theme.dp(4), theme.dp(3), theme.dp(4), theme.dp(3));
        archiveBackBtn.setClickable(true); archiveBackBtn.setFocusable(true);
        archiveBackBtn.setOnClickListener(v -> confirmDiscardIfDirty(() -> { if (this.callbacks != null && !archiveBackPath.isEmpty()) this.callbacks.openArchive(archiveBackPath); }));
        archiveBar.addView(archiveBackBtn, ww()); archiveBar.addView(archiveNameTv = makeTv(ctx, true, TextUtils.TruncateAt.MIDDLE), llp(0, WC, theme.dp(8), 0, 0, 0, 1f));
        root.addView(archiveBar, mw()); archiveDiv = div(ctx, theme); archiveDiv.setVisibility(GONE); root.addView(archiveDiv);
        modeStrip = hRow(ctx); modeStrip.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6)); modeStrip.setVisibility(GONE);
        mdTabs = new FormControlsKit.SegmentedBar(ctx, theme); mdTabs.setOnSelect(id -> switchMdMode(id, true));
        mdTabs.setOptions(new String[] { "preview", "edit" }, new String[] { NativeTheme.t("预览"), NativeTheme.t("编辑") });
        htmlPreviewBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("预览") + " HTML", "primary", true, this::openHtmlInBrowser);
        htmlPreviewBtn.setVisibility(GONE); modeStrip.addView(mdTabs, ww()); modeStrip.addView(htmlPreviewBtn, ww());
        root.addView(modeStrip, mw()); modeDiv = div(ctx, theme); modeDiv.setVisibility(GONE); root.addView(modeDiv);
        FrameLayout bodyStack = new FrameLayout(ctx);
        emptyState = new PageShellKit.EmptyState(ctx, theme, "ic_file", "", ""); emptyState.setVisibility(GONE); bodyStack.addView(emptyState, new LayoutParams(MP, WC, Gravity.CENTER));
        mdPreviewList = new RecyclerView(ctx); mdPreviewList.setLayoutManager(new LinearLayoutManager(ctx)); mdPreviewList.setItemAnimator(null);
        mdPreviewList.setOverScrollMode(OVER_SCROLL_NEVER); mdPreviewList.setClipToPadding(false); mdPreviewList.setAdapter(mdAdapter = new MdChunkAdapter()); mdPreviewList.setVisibility(GONE);
        bodyStack.addView(mdPreviewList, new LayoutParams(MP, MP));
        editorWrap = vCol(ctx); editorWrap.setVisibility(GONE); editorWrap.addView(editorPane, llp(MP, 0, 0, 0, 0, 0, 1f));
        mdFormatDiv = div(ctx, theme); mdFormatDiv.setVisibility(GONE); editorWrap.addView(mdFormatDiv);
        mdFormatScroll = new HorizontalScrollView(ctx); mdFormatScroll.setHorizontalScrollBarEnabled(false); mdFormatScroll.setOverScrollMode(OVER_SCROLL_NEVER); mdFormatScroll.setVisibility(GONE);
        mdFormatRow = hRow(ctx); buildMdFormatBar(ctx); mdFormatScroll.addView(mdFormatRow, new LayoutParams(WC, WC));
        editorWrap.addView(mdFormatScroll, mw()); bodyStack.addView(editorWrap, new LayoutParams(MP, MP));
        infoScroll = new ScrollView(ctx); infoScroll.setOverScrollMode(OVER_SCROLL_NEVER); infoScroll.setVisibility(GONE);
        LinearLayout infoWrap = vCol(ctx), infoHead = hRow(ctx), infoMetaCol = vCol(ctx);
        infoWrap.setPadding(theme.dp(14), theme.dp(18), theme.dp(14), theme.dp(24)); infoWrap.setClipChildren(false); infoWrap.setClipToPadding(false);
        infoCard = vCol(ctx); infoCard.setClipChildren(false); infoCard.setClipToPadding(false);
        FrameLayout infoIconBox = new FrameLayout(ctx); infoIconBox.setBackground(infoIconBg);
        infoIconBox.addView(infoIcon = iconView(ctx), new LayoutParams(theme.dp(22), theme.dp(22), Gravity.CENTER));
        infoHead.addView(infoIconBox, llp(theme.dp(40), theme.dp(40), 0, 0, theme.dp(12), 0, 0f));
        infoTitleTv = makeTv(ctx, false, TextUtils.TruncateAt.MIDDLE); infoTitleTv.setMaxLines(2); infoMetaTv = makeTv(ctx, false, null);
        infoMetaCol.addView(infoTitleTv, mw()); infoMetaCol.addView(infoMetaTv, llp(MP, WC, 0, theme.dp(3), 0, 0, 0f));
        infoHead.addView(infoMetaCol, llp(0, WC, 0, 0, 0, 0, 1f)); infoCard.addView(infoHead, mw());
        infoCard.addView(infoDescTv = makeTv(ctx, false, null), llp(MP, WC, 0, theme.dp(12), 0, 0, 0f));
        infoCard.addView(infoActions = new WorkspaceFilesChromeHelper.FlowWrapLayout(ctx), llp(MP, WC, 0, theme.dp(14), 0, 0, 0f));
        infoWrap.addView(infoCard, mw()); infoScroll.addView(infoWrap, new LayoutParams(MP, WC)); bodyStack.addView(infoScroll, new LayoutParams(MP, MP));
        root.addView(bodyStack, llp(MP, 0, 0, 0, 0, 0, 1f)); addView(root, new LayoutParams(MP, MP));
        editorPane.setStateListener((d, s, ro, w) -> syncHeaderState()); applyTheme(theme);
    }

    public void openFile(String path, int line) {
        if (destroyed || path == null || path.isEmpty()) return;
        if (path.equals(currentPath) && archiveBackPath.isEmpty() && hasTextDoc && line > 0) { if (currentKind == ViewerModels.FileKind.MARKDOWN && mdPreviewActive) switchMdMode("edit", false); editorPane.goLine(line); return; }
        confirmDiscardIfDirty(() -> startLoad(path, Math.max(0, line), "", "", false, false));
    }
    public void openArchivePreview(String tempPath, String archivePath, String entryName) { if (!destroyed && tempPath != null && !tempPath.isEmpty()) { final String arc = archivePath == null ? "" : archivePath, entry = entryName == null ? "" : entryName; confirmDiscardIfDirty(() -> startLoad(tempPath, 0, arc, entry, false, false)); } }
    public void reloadCurrentFile() { if (!destroyed && !currentPath.isEmpty()) startLoad(currentPath, 0, archiveBackPath, archiveEntryName, true, mdPreviewActive); }
    public String currentPath() { return currentPath; }
    public boolean isDirty() { return !destroyed && hasTextDoc && editorPane.isDirty(); }
    public void setInsets(int l, int t, int r, int b) { if (getPaddingLeft() != l || getPaddingTop() != t || getPaddingRight() != r || getPaddingBottom() != b) setPadding(l, t, r, b); }
    public boolean onBackPressed() {
        if (destroyed) return false; if (overflowPopup != null && overflowPopup.isShowing()) { dismissPopup(); return true; }
        if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; }
        if (isDirty()) { confirmDiscardIfDirty(() -> { if (callbacks != null) callbacks.onClose(); }); return true; } return false;
    }
    public boolean confirmClose(Runnable onConfirmed) { if (destroyed || !isDirty()) { if (!destroyed && onConfirmed != null) onConfirmed.run(); return true; } confirmDiscardIfDirty(onConfirmed); return false; }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); boolean n = w > 0 && w < theme.dp(360); if (n != compactHeader) { compactHeader = n; syncHeaderState(); } }

    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; themeEpoch++; dismissPopup(); compactHeader = getWidth() > 0 && getWidth() < next.dp(360);
        SkinRules r = next.tokens.rules; int panelBg = SkinPageMetrics.panelBgColor(next.tokens, next.dark), divCol = r.isHardEdge() ? next.fg : next.divider;
        setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark));
        for (View d : new View[] { hdrDiv, archiveDiv, modeDiv, mdFormatDiv }) { d.setBackgroundColor(divCol); ViewGroup.LayoutParams lp = d.getLayoutParams(); if (lp != null) lp.height = next.borderPx(1f); }
        ThemeIcons.applyTo(hdrIcon, iconForKind(currentKind), next.accent);
        styleTv(titleTv, next, 14f, true, false, next.fg); styleTv(dirtyDotTv, next, 14f, true, false, next.accent); styleTv(metaTv, next, 11.5f, false, false, next.fgMuted);
        statusPill.applyTheme(next); PageShellKit.StyledButton.styleButton(saveBtn, next, "primary", true);
        for (ImageView b : new ImageView[] { moreBtn, closeBtn }) b.setBackground(WorkspaceFilesPane.ripple(next, 8, 0));
        ThemeIcons.applyTo(moreBtn, "ic_more_horiz", next.fgSub); ThemeIcons.applyTo(closeBtn, "ic_close", next.fgSub);
        archiveBar.setBackgroundColor(panelBg); archiveBackBtn.setBackground(WorkspaceFilesPane.ripple(next, 6, 0));
        styleTv(archiveBackBtn, next, 12.5f, true, false, next.accent); styleTv(archiveNameTv, next, 11.5f, false, true, next.fgMuted);
        modeStrip.setBackgroundColor(panelBg); mdTabs.applyTheme(next); PageShellKit.StyledButton.styleButton(htmlPreviewBtn, next, "primary", true);
        emptyState.applyTheme(next); mdPreviewList.setPadding(next.dp(14), next.dp(10), next.dp(14), next.dp(24)); mdAdapter.refreshTheme();
        editorPane.applyTheme(next); mdFormatScroll.setBackgroundColor(panelBg); mdFormatRow.setPadding(next.dp(8), next.dp(6), next.dp(8), next.dp(6));
        for (TextView b : mdFmtButtons) PageShellKit.StyledButton.styleButton(b, next, "subtle", true);
        PageShellKit.applyCardChrome(infoCard, next, infoCardBg, infoCardHardBg, 16, 16);
        infoIconBg.setColor(SkinPageMetrics.sectionIconBgColor(next.tokens, next.accent)); infoIconBg.setCornerRadius(next.dpF(SkinPageMetrics.sectionIconCornerDp(r)));
        ThemeIcons.applyTo(infoIcon, iconForKind(currentKind), next.accent);
        styleTv(infoTitleTv, next, 15f, true, false, next.fg); styleTv(infoMetaTv, next, 12f, false, true, next.fgMuted); styleTv(infoDescTv, next, 13f, false, false, next.fgSub);
        infoActions.setGap(next.dp(8)); if (infoScroll.getVisibility() == VISIBLE) renderInfoCard(); syncHeaderState();
    }
    public void destroy() { destroyed = true; loadGen++; mdRenderSeq++; main.removeCallbacksAndMessages(null); dismissPopup(); dismissDialog(); editorPane.destroy(); io.shutdownNow(); apkIo.shutdownNow(); }

    private void startLoad(String path, int line, String arcPath, String entryName, boolean clearDraftOnSuccess, boolean keepMdPreview) {
        if (destroyed) return;
        dismissPopup(); dismissDialog(); final long gen = ++loadGen; mdRenderSeq++;
        editorPane.clearDocument(); mdAdapter.submit(List.of()); mdPreviewList.scrollToPosition(0);
        currentPath = path; archiveBackPath = arcPath; archiveEntryName = entryName; currentMime = ""; fileSize = 0L; fileMtime = 0L;
        hostReadOnly = !arcPath.isEmpty(); hasTextDoc = false; binarySniffed = false; mdPreviewActive = false;
        final String nameHint = !entryName.isEmpty() && ViewerModels.extensionOf(path).isEmpty() ? entryName : path;
        currentKind = ViewerModels.classify(nameHint, "", "", 0L); syncArchiveBar(); hideModeStrip(); syncHeaderState();
        showEmpty("ic_file", NativeTheme.t("读取中…"), displayTitle(), null, null);
        if (backend == null) { showEmpty("ic_warn", NativeTheme.t("读取失败"), "", null, null); return; }
        Runnable retry = () -> startLoad(path, line, arcPath, entryName, clearDraftOnSuccess, keepMdPreview);
        if (!submit(io, () -> {
            try {
                WorkspaceViewerBackend.StatResult st = backend.stat(path); if (destroyed || gen != loadGen) return;
                if (st == null || !st.ok()) { postError(gen, (st != null && !st.error().isEmpty()) ? st.error() : NativeTheme.t("读取失败"), retry); return; }
                if (st.dir()) { main.post(() -> { if (!destroyed && gen == loadGen) showEmpty("ic_file", NativeTheme.t("目录"), path, null, null); }); return; }
                long sz = Math.max(0L, st.size()), mt = Math.max(0L, st.mtime()); boolean ro = st.readonly() || !arcPath.isEmpty();
                ViewerModels.FileKind kind = ViewerModels.classify(nameHint, "", st.kind(), sz);
                if (kind == ViewerModels.FileKind.TEXT || kind == ViewerModels.FileKind.MARKDOWN || kind == ViewerModels.FileKind.HTML) loadTextPayload(gen, path, kind, sz, mt, ro, line, clearDraftOnSuccess, keepMdPreview, retry);
                else main.post(() -> { if (!destroyed && gen == loadGen) showInfoCard(kind, sz, "", ro, false); });
            } catch (Exception e) { postError(gen, safeErr(e), retry); }
        })) showEmpty("ic_warn", NativeTheme.t("读取失败"), "", null, null);
    }
    private void loadAsTextFallback() {
        if (destroyed || currentPath.isEmpty() || backend == null) return;
        final long gen = ++loadGen; mdRenderSeq++; final String path = currentPath; final long sz = fileSize, mt = fileMtime; final boolean ro = hostReadOnly;
        showEmpty("ic_file", NativeTheme.t("读取中…"), displayTitle(), null, null);
        submit(io, () -> { try { loadTextPayload(gen, path, ViewerModels.FileKind.TEXT, sz, mt, ro, 0, false, false, this::loadAsTextFallback); } catch (Exception e) { postError(gen, safeErr(e), this::loadAsTextFallback); } });
    }
    private void loadTextPayload(long gen, String path, ViewerModels.FileKind kind, long statSize, long statMtime, boolean ro, int line, boolean clearDraftOnSuccess, boolean keepMdPreview, Runnable retry) throws Exception {
        WorkspaceViewerBackend.RawFileResult raw = backend.readRaw(path); if (destroyed || gen != loadGen) return;
        if (raw == null) { postError(gen, NativeTheme.t("读取失败"), retry); return; }
        if (raw.tooLarge()) { long bigSz = Math.max(statSize, raw.size()); main.post(() -> { if (!destroyed && gen == loadGen) showInfoCard(ViewerModels.FileKind.TOO_LARGE, bigSz, raw.contentType(), ro, false); }); return; }
        if (!raw.ok()) { postError(gen, raw.error().isEmpty() ? NativeTheme.t("读取失败") : raw.error(), retry); return; }
        ViewerModels.DecodedText decoded = ViewerModels.decodeBytes(raw.bytes()); if (destroyed || gen != loadGen) return;
        if (decoded.binary()) { main.post(() -> { if (!destroyed && gen == loadGen) showInfoCard(ViewerModels.FileKind.BINARY, raw.bytes().length, raw.contentType(), ro, true); }); return; }
        long effSize = raw.bytes().length, effMtime = raw.mtime() > 0L ? raw.mtime() : statMtime; boolean effRo = ro || decoded.readonly();
        ViewerModels.DraftPayload dp = (!clearDraftOnSuccess && !effRo && !path.isEmpty()) ? ViewerModels.DraftPayload.fromJson(UiPrefsStore.getDraft(appCtx, path)) : null;
        boolean startPreview = kind == ViewerModels.FileKind.MARKDOWN && line <= 0 && (keepMdPreview || (!(dp != null && !dp.text().equals(decoded.text())) && (effRo || !"edit".equals(UiPrefsStore.getString(appCtx, PREF_MD_MODE, "preview")))));
        List<MdChunkItem> initialChunks = startPreview ? parseMarkdownChunks(decoded.text()) : null;
        main.post(() -> {
            if (destroyed || gen != loadGen) return;
            currentKind = kind; fileSize = effSize; fileMtime = effMtime; currentMime = raw.contentType(); hostReadOnly = ro; hasTextDoc = true; binarySniffed = false;
            editorPane.bindDocument(path, decoded, effMtime, effSize, ro, clearDraftOnSuccess ? null : dp);
            if (clearDraftOnSuccess) editorPane.discardDraft();
            syncModeStrip(kind, effRo, startPreview);
            if (kind == ViewerModels.FileKind.MARKDOWN && startPreview) { mdPreviewActive = true; mdAdapter.submit(initialChunks); mdPreviewList.scrollToPosition(0); showMdPreviewPane(initialChunks == null || initialChunks.isEmpty()); }
            else { mdPreviewActive = false; showEditorPane(); }
            if (line > 0) editorPane.goLine(line); syncHeaderState();
        });
    }

    private void switchMdMode(String mode, boolean persist) {
        if (destroyed || !hasTextDoc || currentKind != ViewerModels.FileKind.MARKDOWN) return;
        boolean preview = !"edit".equals(mode); if (persist && !editorPane.isReadOnly()) UiPrefsStore.putString(appCtx, PREF_MD_MODE, preview ? "preview" : "edit");
        mdTabs.setSelected(preview ? "preview" : "edit"); mdPreviewActive = preview;
        if (preview) renderMarkdownPreview(editorPane.getText()); else showEditorPane();
    }
    private void renderMarkdownPreview(String liveText) {
        final long gen = loadGen, seq = ++mdRenderSeq; final String text = liveText == null ? "" : liveText;
        editorWrap.setVisibility(GONE); infoScroll.setVisibility(GONE);
        if (text.isEmpty()) { mdAdapter.submit(List.of()); showMdPreviewPane(true); return; }
        if (mdAdapter.getItemCount() == 0) showEmpty("ic_tool_read", NativeTheme.t("读取中…"), displayTitle(), null, null);
        else { emptyState.setVisibility(GONE); mdPreviewList.setVisibility(VISIBLE); }
        submit(io, () -> { List<MdChunkItem> items = parseMarkdownChunks(text); main.post(() -> { if (!destroyed && gen == loadGen && seq == mdRenderSeq && mdPreviewActive) { mdAdapter.submit(items); showMdPreviewPane(items.isEmpty()); } }); });
    }
    private static List<MdChunkItem> parseMarkdownChunks(String text) {
        if (text == null || text.isEmpty()) return List.of();
        List<String> parts = NativeMarkdownListHelper.splitChunks(text); List<MdChunkItem> out = new ArrayList<>(parts.size());
        for (int i = 0; i < parts.size(); i++) out.add(new MdChunkItem(i, parts.get(i), NativeMarkdownListHelper.parseBlocks(parts.get(i))));
        return List.copyOf(out);
    }
    private void postError(long gen, String err, Runnable retry) { main.post(() -> { if (!destroyed && gen == loadGen) showEmpty("ic_warn", err, displayTitle(), NativeTheme.t("重试"), retry); }); }
    private void showEmpty(String icon, String title, String sub, String actionLabel, Runnable action) { mdPreviewList.setVisibility(GONE); editorWrap.setVisibility(GONE); infoScroll.setVisibility(GONE); emptyState.setVisibility(VISIBLE); emptyState.setContent(icon, title, sub); emptyState.setAction(actionLabel, action); }
    private void showMdPreviewPane(boolean emptyDoc) { editorWrap.setVisibility(GONE); infoScroll.setVisibility(GONE); if (emptyDoc) { mdPreviewList.setVisibility(GONE); emptyState.setVisibility(VISIBLE); emptyState.setContent("ic_tool_read", NativeTheme.t("（文档是空的）"), ""); emptyState.setAction(null, null); } else { emptyState.setVisibility(GONE); mdPreviewList.setVisibility(VISIBLE); } }
    private void showEditorPane() { emptyState.setVisibility(GONE); mdPreviewList.setVisibility(GONE); infoScroll.setVisibility(GONE); editorWrap.setVisibility(VISIBLE); boolean showBar = currentKind == ViewerModels.FileKind.MARKDOWN && !editorPane.isReadOnly(); mdFormatDiv.setVisibility(showBar ? VISIBLE : GONE); mdFormatScroll.setVisibility(showBar ? VISIBLE : GONE); }
    private void showInfoCard(ViewerModels.FileKind kind, long size, String mime, boolean ro, boolean sniffedBin) { currentKind = kind; fileSize = Math.max(0L, size); currentMime = mime == null ? "" : mime; hostReadOnly = ro; hasTextDoc = false; binarySniffed = sniffedBin; hideModeStrip(); emptyState.setVisibility(GONE); mdPreviewList.setVisibility(GONE); editorWrap.setVisibility(GONE); infoScroll.setVisibility(VISIBLE); renderInfoCard(); syncHeaderState(); }

    private void renderInfoCard() {
        ThemeIcons.applyTo(infoIcon, iconForKind(currentKind), theme.accent); infoTitleTv.setText(displayTitle());
        StringBuilder meta = new StringBuilder(WorkspaceFiles.formatSize(fileSize)); String kLbl = kindLabel(currentKind);
        if (!kLbl.isEmpty()) meta.append(" · ").append(kLbl); if (!currentMime.isEmpty()) meta.append(" · ").append(currentMime);
        if (hostReadOnly) meta.append(" · ").append(NativeTheme.t("只读")); infoMetaTv.setText(meta.toString());
        infoDescTv.setText(currentKind == ViewerModels.FileKind.TOO_LARGE ? NativeTheme.f("文件太大（{0}），只能下载查看。", WorkspaceFiles.formatSize(fileSize)) : (binarySniffed ? NativeTheme.t("二进制文件，不支持按文本打开。") : NativeTheme.t("这种文件没有内置预览。")));
        infoActions.removeAllViews(); apkInstallBtn = null;
        if (currentKind == ViewerModels.FileKind.APK && !hostReadOnly) { apkInstallBtn = addInfoAction("", "primary", this::confirmInstallApk); syncApkBtn(!installingApk); }
        if (currentKind == ViewerModels.FileKind.ARCHIVE && !hostReadOnly && callbacks != null) addInfoAction(NativeTheme.t("打开压缩包"), "primary", () -> callbacks.openArchive(currentPath));
        if (currentKind != ViewerModels.FileKind.TOO_LARGE && !binarySniffed && ViewerModels.canOpenAsTextFallback(currentPath, fileSize)) addInfoAction(NativeTheme.t("当作文本打开"), "subtle", this::loadAsTextFallback);
        if (callbacks != null && !currentPath.isEmpty()) { addInfoAction(NativeTheme.t("分享"), "ghost", () -> callbacks.shareFile(currentPath, currentMime)); addInfoAction(NativeTheme.t("保存到…"), "ghost", () -> callbacks.saveAsFile(currentPath, currentMime)); addInfoAction(NativeTheme.t("插入 @路径"), "ghost", () -> callbacks.insertPathRef(currentPath)); }
    }
    private TextView addInfoAction(String label, String variant, Runnable onClick) { TextView btn = PageShellKit.StyledButton.makeButton(getContext(), theme, label, variant, true, onClick); infoActions.addView(btn, new ViewGroup.LayoutParams(WC, WC)); return btn; }

    private void openHtmlInBrowser() {
        if (destroyed || callbacks == null || currentPath.isEmpty()) return; final String htmlPath = currentPath;
        if (!isDirty()) { callbacks.openHtmlPreview(htmlPath); return; }
        FormControlsKit.GoldenDialog gd = newDialog(NativeTheme.t("预览") + " HTML", 440, NativeTheme.t("预览显示的是磁盘上的文件。先保存你的修改再预览？")); if (gd == null) return;
        gd.addFooterButton(NativeTheme.t("取消"), "ghost", gd::dismiss);
        gd.addFooterButton(NativeTheme.t("继续"), "subtle", () -> { gd.dismiss(); if (!destroyed && callbacks != null) callbacks.openHtmlPreview(htmlPath); });
        gd.addFooterButton(NativeTheme.t("保存"), "primary", () -> { gd.dismiss(); editorPane.saveNow(false, () -> { if (!destroyed && !isDirty() && callbacks != null && htmlPath.equals(currentPath)) callbacks.openHtmlPreview(htmlPath); }); });
        trackDialog(gd);
    }
    private void confirmInstallApk() {
        if (destroyed || installingApk || currentPath.isEmpty()) return; final String targetPath = currentPath;
        FormControlsKit.GoldenDialog gd = newDialog(NativeTheme.t("安装") + " APK", 440, displayTitle() + " · " + WorkspaceFiles.formatSize(fileSize)); if (gd == null) return;
        TextView pathTv = makeTv(gd.dialog().getContext(), false, null); styleTv(pathTv, theme, 12f, false, true, theme.fgMuted); pathTv.setText(targetPath);
        gd.body().addView(pathTv, llp(MP, WC, 0, theme.dp(6), 0, 0, 0f));
        gd.addFooterButton(NativeTheme.t("取消"), "ghost", gd::dismiss); gd.addFooterButton(NativeTheme.t("安装"), "primary", () -> { gd.dismiss(); runInstallApk(targetPath); }); trackDialog(gd);
    }
    private void runInstallApk(String apkPath) {
        if (destroyed || installingApk || backend == null || apkPath.isEmpty()) return;
        installingApk = true; syncApkBtn(false);
        if (!submit(apkIo, () -> {
            WorkspaceViewerBackend.SimpleResult res; try { res = backend.installApk(apkPath); } catch (Exception e) { res = new WorkspaceViewerBackend.SimpleResult(false, safeErr(e), 0); }
            final WorkspaceViewerBackend.SimpleResult out = res != null ? res : new WorkspaceViewerBackend.SimpleResult(false, NativeTheme.t("安装失败"), 0);
            main.post(() -> { installingApk = false; if (destroyed) return; syncApkBtn(true); if (!out.ok()) toast(out.message().isEmpty() ? NativeTheme.t("安装失败") : out.message()); else if (!out.message().isEmpty()) toast(out.message()); });
        })) { installingApk = false; syncApkBtn(true); }
    }
    private void syncApkBtn(boolean enabled) { if (apkInstallBtn != null) { apkInstallBtn.setEnabled(enabled); apkInstallBtn.setAlpha(enabled ? 1f : 0.5f); apkInstallBtn.setText(enabled ? (NativeTheme.t("安装") + " APK") : (NativeTheme.t("安装中") + "…")); } }
    private void confirmDiscardIfDirty(Runnable onConfirmed) {
        if (destroyed) return; if (!isDirty()) { if (onConfirmed != null) onConfirmed.run(); return; }
        FormControlsKit.GoldenDialog gd = newDialog(displayTitle(), 420, NativeTheme.t("有未保存的修改，丢弃？")); if (gd == null) return;
        gd.addFooterButton(NativeTheme.t("取消"), "ghost", gd::dismiss);
        if (!editorPane.isReadOnly() && !editorPane.isSaving()) gd.addFooterButton(NativeTheme.t("保存"), "subtle", () -> { gd.dismiss(); editorPane.saveNow(false, () -> { if (!destroyed && !isDirty() && onConfirmed != null) onConfirmed.run(); }); });
        gd.addFooterButton(NativeTheme.t("确定"), "danger", () -> { editorPane.discardChanges(); gd.dismiss(); syncHeaderState(); if (!destroyed && onConfirmed != null) onConfirmed.run(); }); trackDialog(gd);
    }
    private FormControlsKit.GoldenDialog newDialog(String title, int maxW, String bodyMsg) {
        Activity act = findActivity(getContext()); if (act == null || act.isFinishing() || act.isDestroyed()) return null;
        dismissDialog(); FormControlsKit.GoldenDialog gd = new FormControlsKit.GoldenDialog(act, theme, title, maxW);
        TextView msg = makeTv(act, false, null); styleTv(msg, theme, 13.5f, false, false, theme.fgSub); msg.setText(bodyMsg); gd.body().addView(msg, mw()); return gd;
    }

    private void showOverflowMenu() {
        if (destroyed || currentPath.isEmpty() || !moreBtn.isAttachedToWindow()) return;
        Activity act = findActivity(getContext()); if (act == null || act.isFinishing() || act.isDestroyed()) return;
        dismissPopup(); Context ctx = getContext(); LinearLayout menu = vCol(ctx); menu.setMinimumWidth(theme.dp(176));
        PageShellKit.applyCardChrome(menu, theme, new GradientDrawable(), new HardShadowDrawable(), 6, 6);
        if (hasTextDoc) {
            addMenuRow(menu, "ic_tool_read", NativeTheme.t("换行") + (editorPane.isWrap() ? " ✓" : ""), editorPane::toggleWrap);
            if (!editorPane.isReadOnly() && callbacks != null) addMenuRow(menu, "ic_git_branch", NativeTheme.t("对比"), () -> callbacks.openFullDiff(currentPath));
            addMenuRow(menu, "ic_refresh", NativeTheme.t("重新载入"), () -> confirmDiscardIfDirty(this::reloadCurrentFile));
        }
        if (callbacks != null) { addMenuRow(menu, "ic_share", NativeTheme.t("分享"), () -> callbacks.shareFile(currentPath, currentMime)); addMenuRow(menu, "ic_download", NativeTheme.t("保存到…"), () -> callbacks.saveAsFile(currentPath, currentMime)); addMenuRow(menu, "ic_open_in_new", NativeTheme.t("插入 @路径"), () -> callbacks.insertPathRef(currentPath)); }
        PopupWindow pop = new PopupWindow(menu, WC, WC, true); ThemeDialogHelper.preparePopupWindow(pop, ctx, new ColorDrawable(Color.TRANSPARENT));
        menu.measure(MeasureSpec.makeMeasureSpec(theme.dp(240), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        pop.setOnDismissListener(() -> { if (overflowPopup == pop) overflowPopup = null; }); overflowPopup = pop;
        pop.showAsDropDown(moreBtn, -Math.max(0, menu.getMeasuredWidth() - moreBtn.getWidth()), theme.dp(4));
    }
    private void addMenuRow(LinearLayout menu, String icon, String label, Runnable action) {
        LinearLayout row = hRow(getContext()); row.setMinimumHeight(theme.dp(38)); row.setPadding(theme.dp(10), theme.dp(6), theme.dp(12), theme.dp(6));
        row.setBackground(WorkspaceFilesPane.ripple(theme, 8, 0)); row.setClickable(true); row.setFocusable(true);
        ImageView iv = iconView(getContext()); ThemeIcons.applyTo(iv, icon, theme.fgSub); row.addView(iv, llp(theme.dp(16), theme.dp(16), 0, 0, theme.dp(10), 0, 0f));
        TextView tv = makeTv(getContext(), true, TextUtils.TruncateAt.END); styleTv(tv, theme, 13.5f, false, false, theme.fg); tv.setText(label);
        row.addView(tv, ww()); row.setOnClickListener(v -> { dismissPopup(); action.run(); }); menu.addView(row, mw());
    }
    private void buildMdFormatBar(Context ctx) {
        addMdFmtBtn(ctx, "H", "标题", () -> editorPane.insertLinePrefix("## ")); addMdFmtBtn(ctx, "B", "粗体", () -> editorPane.insertSnippet("**", "**"));
        addMdFmtBtn(ctx, "I", "斜体", () -> editorPane.insertSnippet("*", "*")); addMdFmtBtn(ctx, "`", "代码", () -> editorPane.insertSnippet("`", "`"));
        addMdFmtBtn(ctx, "Code", "代码", () -> editorPane.insertSnippet("```\n", "\n```")); addMdFmtBtn(ctx, "-", "无序列表", () -> editorPane.insertLinePrefix("- "));
        addMdFmtBtn(ctx, "Link", "链接", () -> editorPane.insertSnippet("[", "](https://)")); addMdFmtBtn(ctx, "Quote", "引用", () -> editorPane.insertLinePrefix("> "));
    }
    private void addMdFmtBtn(Context ctx, String label, String descKey, Runnable action) { TextView b = PageShellKit.StyledButton.makeButton(ctx, theme, label, "subtle", true, action); String d = NativeTheme.t(descKey); b.setContentDescription(d); b.setTooltipText(d); mdFmtButtons.add(b); mdFormatRow.addView(b, llp(WC, WC, mdFmtButtons.size() == 1 ? 0 : theme.dp(6), 0, 0, 0, 0f)); }
    private void syncArchiveBar() { boolean show = !archiveBackPath.isEmpty(); archiveBar.setVisibility(show ? VISIBLE : GONE); archiveDiv.setVisibility(show ? VISIBLE : GONE); if (show) archiveNameTv.setText(ViewerModels.basenameOf(archiveBackPath)); }
    private void syncModeStrip(ViewerModels.FileKind kind, boolean ro, boolean startPreview) {
        if (kind == ViewerModels.FileKind.MARKDOWN) { mdTabs.setOptions(new String[] { "preview", "edit" }, new String[] { NativeTheme.t("预览"), NativeTheme.t(ro ? "源码" : "编辑") }); mdTabs.setSelected(startPreview ? "preview" : "edit"); mdTabs.setVisibility(VISIBLE); htmlPreviewBtn.setVisibility(GONE); modeStrip.setVisibility(VISIBLE); modeDiv.setVisibility(VISIBLE); }
        else if (kind == ViewerModels.FileKind.HTML && !ro) { mdTabs.setVisibility(GONE); htmlPreviewBtn.setVisibility(VISIBLE); modeStrip.setVisibility(VISIBLE); modeDiv.setVisibility(VISIBLE); } else hideModeStrip();
    }
    private void hideModeStrip() { modeStrip.setVisibility(GONE); modeDiv.setVisibility(GONE); mdTabs.setVisibility(GONE); htmlPreviewBtn.setVisibility(GONE); }
    private void syncHeaderState() {
        ThemeIcons.applyTo(hdrIcon, iconForKind(currentKind), theme.accent); titleTv.setText(displayTitle());
        boolean dirty = isDirty(), saving = hasTextDoc && editorPane.isSaving(), ro = hasTextDoc ? editorPane.isReadOnly() : hostReadOnly;
        dirtyDotTv.setVisibility(dirty ? VISIBLE : GONE); saveBtn.setVisibility(hasTextDoc && !ro && (dirty || saving) ? VISIBLE : GONE);
        saveBtn.setEnabled(!saving); saveBtn.setAlpha(saving ? 0.5f : 1f); saveBtn.setText(saving ? (NativeTheme.t("保存") + "…") : NativeTheme.t("保存"));
        long sz = hasTextDoc ? editorPane.currentFileSize() : fileSize; if (hasTextDoc) fileSize = sz;
        String baseMeta = sz > 0L ? WorkspaceFiles.formatSize(sz) : kindLabel(currentKind), pillKind = null, pillText = "";
        if (hasTextDoc) { String enc = editorPane.encodingLabel().isEmpty() ? "UTF-8" : editorPane.encodingLabel(); pillKind = (ro || !"UTF-8".equals(enc)) ? "warn" : "neutral"; pillText = ro ? (enc + " · " + NativeTheme.t("只读")) : enc; }
        else if (hostReadOnly) { pillKind = "warn"; pillText = NativeTheme.t("只读"); }
        if (pillKind != null && !compactHeader) { statusPill.setStatus(pillKind, pillText); statusPill.setVisibility(VISIBLE); metaTv.setText(baseMeta); }
        else { statusPill.setVisibility(GONE); metaTv.setText(pillText.isEmpty() ? baseMeta : (baseMeta + " · " + pillText)); }
        if (editorWrap.getVisibility() == VISIBLE) { boolean showBar = currentKind == ViewerModels.FileKind.MARKDOWN && !ro; mdFormatDiv.setVisibility(showBar ? VISIBLE : GONE); mdFormatScroll.setVisibility(showBar ? VISIBLE : GONE); }
    }

    /** 安全分流 Markdown 链接：仅放行校验后的 http(s) 外链或安全规范化的本地/相对路径。 */
    private void onMarkdownLink(String rawUrl) {
        if (destroyed || callbacks == null || rawUrl == null) return;
        StringBuilder clean = new StringBuilder(rawUrl.length()); for (int i = 0; i < rawUrl.length(); i++) { char c = rawUrl.charAt(i); if (c > 0x1F && c != 0x7F) clean.append(c); }
        String s = clean.toString().trim(); if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) return;
        String low = s.toLowerCase(Locale.ROOT);
        if (low.startsWith("http://") || low.startsWith("https://")) { URI u = ToolBrowserPolicy.webUrl(s); if (u != null) callbacks.openExternalUrl(u.toASCIIString()); return; }
        if (low.startsWith("file://")) { s = s.substring(7); if (s.regionMatches(true, 0, "localhost/", 0, 10)) s = s.substring(9); else if (!s.startsWith("/")) return; } else if (hasUriScheme(s)) return;
        if (s.indexOf('\\') >= 0) return;
        int line = 0, hash = s.indexOf('#'); if (hash >= 0) { line = parseLineFragment(s.substring(hash + 1)); s = s.substring(0, hash); }
        int q = s.indexOf('?'); if (q >= 0) s = s.substring(0, q); if (s.isEmpty()) return;
        List<String> stack = new ArrayList<>();
        if (!s.startsWith("/")) { if (currentPath.isEmpty()) return; int sl = currentPath.lastIndexOf('/'); if (sl > 0) for (String base : currentPath.substring(0, sl).split("/")) if (!base.isEmpty()) stack.add(base); }
        for (String rawSeg : s.split("/", -1)) {
            if (rawSeg.isEmpty()) continue; String dec = decodePercentSegment(rawSeg); if (dec == null || dec.isEmpty()) return;
            if (".".equals(dec)) continue; if ("..".equals(dec)) { if (!stack.isEmpty()) stack.remove(stack.size() - 1); } else stack.add(dec);
        }
        if (!stack.isEmpty()) openFile("/" + String.join("/", stack), line);
    }
    private static boolean hasUriScheme(String s) { for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c == ':') return i > 0; if (c == '/' || c == '?' || c == '#') return false; if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (i > 0 && ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.')))) return false; } return false; }
    private static int parseLineFragment(String f) {
        if (f == null || f.length() < 2 || (f.charAt(0) != 'L' && f.charAt(0) != 'l')) return 0; int e = 1; while (e < f.length() && f.charAt(e) >= '0' && f.charAt(e) <= '9') e++;
        if (e == 1 || (e < f.length() && f.charAt(e) != '-')) return 0; try { return Math.max(0, Integer.parseInt(f.substring(1, e))); } catch (NumberFormatException ignored) { /* 忽略溢出 */ return 0; }
    }
    private static String decodePercentSegment(String seg) {
        int n = seg.length(); byte[] buf = null; StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; ) {
            if (seg.charAt(i) == '%') { if (buf == null) buf = new byte[n]; int bi = 0; while (i < n && seg.charAt(i) == '%') { if (i + 2 >= n) return null; int hi = Character.digit(seg.charAt(i + 1), 16), lo = Character.digit(seg.charAt(i + 2), 16); if (hi < 0 || lo < 0) return null; buf[bi++] = (byte) ((hi << 4) | lo); i += 3; } sb.append(new String(buf, 0, bi, StandardCharsets.UTF_8)); }
            else sb.append(seg.charAt(i++));
        }
        String dec = sb.toString(); for (int i = 0; i < dec.length(); i++) { char ch = dec.charAt(i); if (ch <= 0x1F || ch == 0x7F || ch == '/' || ch == '\\') return null; } return dec;
    }
    private String displayTitle() { return !archiveEntryName.isEmpty() ? archiveEntryName : ViewerModels.basenameOf(currentPath); }
    private void toast(String msg) { if (!destroyed && callbacks != null && msg != null && !msg.isEmpty()) callbacks.toast(msg); }
    private void trackDialog(FormControlsKit.GoldenDialog gd) { dismissDialog(); Dialog d = gd.dialog(); activeDialog = d; gd.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); gd.show(); }
    private void dismissDialog() { if (activeDialog != null) { try { if (activeDialog.isShowing()) activeDialog.dismiss(); } catch (Exception ignored) { /* 窗口已销毁 */ } activeDialog = null; } }
    private void dismissPopup() { if (overflowPopup != null) { try { if (overflowPopup.isShowing()) overflowPopup.dismiss(); } catch (Exception ignored) { /* 浮层已销毁 */ } overflowPopup = null; } }
    private static ExecutorService newDaemon(String name) { return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, name); t.setDaemon(true); return t; }); }
    private static boolean submit(ExecutorService exec, Runnable task) { if (exec.isShutdown()) return false; try { exec.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 执行器已关闭 */ return false; } }
    private static String safeErr(Exception e) { String m = e == null ? "" : e.getMessage(); return (m == null || m.isEmpty()) ? NativeTheme.t("操作失败") : m; }
    private static Activity findActivity(Context ctx) { for (Context c = ctx; c instanceof android.content.ContextWrapper cw; c = cw.getBaseContext()) if (c instanceof Activity a) return a; return ctx instanceof Activity a ? a : null; }

    private static final class TitleDotRow extends ViewGroup {
        private final View title, dot; TitleDotRow(Context c, View title, View dot) { super(c); this.title = title; this.dot = dot; addView(title); addView(dot); }
        @Override protected void onMeasure(int ws, int hs) {
            int avail = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, MeasureSpec.getSize(ws)), dw = 0, dh = 0, u = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            if (dot.getVisibility() == VISIBLE) { dot.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), u); dw = dot.getMeasuredWidth(); dh = dot.getMeasuredHeight(); }
            title.measure(MeasureSpec.makeMeasureSpec(Math.max(0, avail - dw), avail == Integer.MAX_VALUE ? MeasureSpec.UNSPECIFIED : MeasureSpec.AT_MOST), u);
            setMeasuredDimension(resolveSize(title.getMeasuredWidth() + dw, ws), resolveSize(Math.max(title.getMeasuredHeight(), dh), hs));
        }
        @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
            int h = b - t, tw = title.getMeasuredWidth(), th = title.getMeasuredHeight(), ty = (h - th) / 2; boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL; int tx = rtl ? (r - l - tw) : 0; title.layout(tx, ty, tx + tw, ty + th);
            if (dot.getVisibility() == VISIBLE) { int dw = dot.getMeasuredWidth(), dh = dot.getMeasuredHeight(), dy = (h - dh) / 2, dx = rtl ? (tx - dw) : (tx + tw); dot.layout(dx, dy, dx + dw, dy + dh); }
        }
    }
    private final class MdChunkAdapter extends RecyclerView.Adapter<MdChunkHolder> {
        private final AsyncListDiffer<MdChunkItem> differ = new AsyncListDiffer<>(this, MD_DIFF);
        void submit(List<MdChunkItem> next) { differ.submitList(next == null || next.isEmpty() ? null : List.copyOf(next)); }
        void refreshTheme() { int n = differ.getCurrentList().size(); if (n > 0) notifyItemRangeChanged(0, n, PAYLOAD_THEME); }
        @Override public int getItemCount() { return differ.getCurrentList().size(); }
        @NonNull @Override public MdChunkHolder onCreateViewHolder(@NonNull ViewGroup p, int vt) { return new MdChunkHolder(p.getContext()); }
        @Override public void onBindViewHolder(@NonNull MdChunkHolder h, int pos) { h.bind(differ.getCurrentList().get(pos)); }
        @Override public void onBindViewHolder(@NonNull MdChunkHolder h, int pos, @NonNull List<Object> payloads) { h.bind(differ.getCurrentList().get(pos)); }
    }
    private final class MdChunkHolder extends RecyclerView.ViewHolder {
        private final LinearLayout box; private String boundRaw = ""; private int boundEpoch = -1;
        MdChunkHolder(Context ctx) { super(vCol(ctx)); box = (LinearLayout) itemView; box.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); }
        void bind(MdChunkItem item) { if (boundEpoch == themeEpoch && item.raw().equals(boundRaw)) return; box.removeAllViews(); NativeMarkdownListHelper.renderBlocks(itemView.getContext(), theme, box, item.blocks(), WorkspaceViewerPanel.this::onMarkdownLink, null); boundRaw = item.raw(); boundEpoch = themeEpoch; }
    }
    private static String iconForKind(ViewerModels.FileKind k) { return switch (k) { case MARKDOWN, TEXT -> "ic_tool_read"; case HTML -> "ic_tool_web"; case APK -> "ic_cube"; case ARCHIVE -> "ic_archive"; case IMAGE -> "ic_tool_img"; case AUDIO -> "ic_media_audio"; case VIDEO -> "ic_media_video"; default -> "ic_file"; }; }
    private static String kindLabel(ViewerModels.FileKind k) { return switch (k) { case MARKDOWN -> "Markdown"; case HTML -> "HTML"; case APK -> "APK"; case PDF -> "PDF"; case OFFICE -> "Office"; case ARCHIVE -> NativeTheme.t("压缩包"); case IMAGE -> NativeTheme.t("图片"); case AUDIO -> "Audio"; case VIDEO -> "Video"; case BINARY -> NativeTheme.t("二进制"); default -> NativeTheme.t("文件"); }; }
    private static LinearLayout hRow(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    private static LinearLayout vCol(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private static ImageView iconView(Context c) { ImageView iv = new ImageView(c); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return iv; }
    private static ImageView iconBtn(Context c, NativeTheme t, String ic, String desc, Runnable cb) { ImageView iv = iconView(c); int p = t.dp(7); iv.setPadding(p, p, p, p); iv.setContentDescription(desc); iv.setTooltipText(desc); iv.setFocusable(true); iv.setOnClickListener(v -> cb.run()); ThemeIcons.applyTo(iv, ic, t.fgSub); return iv; }
    private static TextView makeTv(Context c, boolean single, TextUtils.TruncateAt ellip) { TextView tv = new TextView(c); tv.setIncludeFontPadding(false); tv.setSingleLine(single); if (ellip != null) tv.setEllipsize(ellip); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, boolean mono, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(mono ? t.monoTypeface : (bold ? t.uiBoldTypeface : t.uiTypeface)); tv.setTextColor(col); }
    private static View div(Context c, NativeTheme t) { View d = new View(c); d.setLayoutParams(new LinearLayout.LayoutParams(MP, t.borderPx(1f))); return d; }
    private static LinearLayout.LayoutParams mw() { return new LinearLayout.LayoutParams(MP, WC); }
    private static LinearLayout.LayoutParams ww() { return new LinearLayout.LayoutParams(WC, WC); }
    private static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb, float wt) { LinearLayout.LayoutParams l = wt > 0f ? new LinearLayout.LayoutParams(w, h, wt) : new LinearLayout.LayoutParams(w, h); l.setMarginStart(ms); l.topMargin = mt; l.setMarginEnd(me); l.bottomMargin = mb; return l; }
}
