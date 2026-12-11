package ha.chi.mia.ui.files;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.TextWatcher;
import android.text.method.KeyListener;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import ha.chi.mia.ui.model.ViewerModels;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;
import java.text.DateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** 原生等宽代码/文本编辑器（144Hz 视口裁剪行号与 Git Hunk 槽 + 异步草稿/编码/Diff + X-Mtime/409 冲突弹窗 + 无焦点 goLine）。 */
public final class WorkspaceEditorPane extends LinearLayout {
    public interface StateListener { void onEditorStateChanged(boolean dirty, boolean saving, boolean readOnly, boolean wrap); }
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT, MAX_POPUP_DEL_LINES = 40;
    private static final String PREF_WRAP = "cc.vw.wrap";
    private static final long DRAFT_DEBOUNCE_MS = 800L, GUTTER_DEBOUNCE_MS = 60L, HI_CLEAR_MS = 1800L;

    private final Context appCtx; private final WorkspaceViewerBackend backend; private final WorkspaceViewerBackend.Callbacks callbacks;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService draftIo = newDaemon("hachimia-editor-draft"), saveIo = newDaemon("hachimia-editor-save"), diffIo = newDaemon("hachimia-editor-diff");
    private final LinearLayout draftRow; private final PageShellKit.BannerView draftBanner; private final TextView draftRestoreBtn, draftDismissBtn;
    private final EditorVScroll vScroll; private final EditorGutterView gutter; private final EditorHScroll hScroll;
    private final HighlightEditText editText; private final KeyListener editableKeyListener;
    private NativeTheme theme; private StateListener stateListener; private Runnable reloadRequestHandler; private Dialog activeDialog;
    private ViewerModels.DraftPayload pendingDraft; private String currentPath = "", encodingLabel = "UTF-8";
    private boolean hasUtf8Bom, pureCrlf, readOnly, dirty, saving, ready, wrap, suppressText;
    private volatile boolean destroyed; private volatile long docGen, diffSeq;
    private long baseMtime, fileSize, textGen; private int pendingGoLine;
    private final Runnable draftSaveTask = this::flushDraftNow, gutterRebuildTask = this::rebuildGutterNow, clearHiTask;

    public WorkspaceEditorPane(Context ctx, NativeTheme theme, WorkspaceViewerBackend backend, WorkspaceViewerBackend.Callbacks callbacks) {
        super(ctx);
        this.appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        this.theme = theme; this.backend = backend; this.callbacks = callbacks;
        this.wrap = !"0".equals(UiPrefsStore.getString(appCtx, PREF_WRAP, "1"));
        setOrientation(VERTICAL); setFocusable(true); setFocusableInTouchMode(true);

        draftRow = new LinearLayout(ctx); draftRow.setOrientation(VERTICAL); draftRow.setVisibility(GONE);
        draftBanner = new PageShellKit.BannerView(ctx, theme, "warn", ""); draftRow.addView(draftBanner, new LayoutParams(MP, WC));
        LinearLayout draftBtns = new LinearLayout(ctx); draftBtns.setOrientation(HORIZONTAL); draftBtns.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        draftRestoreBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("找回"), "primary", true, this::restorePendingDraft);
        draftDismissBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("忽略"), "ghost", true, this::dismissPendingDraft);
        draftBtns.addView(draftRestoreBtn, new LayoutParams(WC, WC));
        LayoutParams dlp = new LayoutParams(WC, WC); dlp.setMarginStart(theme.dp(8)); draftBtns.addView(draftDismissBtn, dlp);
        LayoutParams blp = new LayoutParams(MP, WC); blp.topMargin = theme.dp(6);
        draftRow.addView(draftBtns, blp); addView(draftRow, new LayoutParams(MP, WC));

        LinearLayout editorRow = new LinearLayout(ctx); editorRow.setOrientation(HORIZONTAL); editorRow.setGravity(Gravity.TOP);
        editText = new HighlightEditText(ctx); editText.setBackground(null); editText.setGravity(Gravity.TOP | Gravity.START);
        editText.setIncludeFontPadding(false); editText.setLineSpacing(0f, 1.38f);
        editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editableKeyListener = editText.getKeyListener();
        gutter = new EditorGutterView(ctx, editText, theme); editorRow.addView(gutter, new LayoutParams(WC, MP));
        clearHiTask = () -> { editText.clearHighlight(); gutter.setHiLine(0); };
        vScroll = new EditorVScroll(ctx); hScroll = new EditorHScroll(ctx);
        hScroll.addView(editText, new ViewGroup.LayoutParams(MP, WC)); vScroll.addView(hScroll, new ViewGroup.LayoutParams(MP, WC));
        vScroll.setOnScrollChangeListener((v, sx, sy, osx, osy) -> gutter.setScrollYOffset(sy));
        editorRow.addView(vScroll, new LayoutParams(0, MP, 1f)); addView(editorRow, new LayoutParams(MP, 0, 1f));
        editText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { onEditorTextChanged(s); }
        });
        editText.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (gutter.getVisibility() == VISIBLE) { gutter.invalidate(); gutter.postWidthSyncIfNeeded(); }
            if (pendingGoLine > 0) applyGoLineIfReady();
        });
        applyTheme(theme); syncWrapLayout();
    }

    public void setStateListener(StateListener l) { this.stateListener = l; }
    public void setReloadRequestHandler(Runnable onReloadRequested) { this.reloadRequestHandler = onReloadRequested; }
    public EditText editText() { return editText; }
    public String getText() { Editable e = editText.getText(); return e == null ? "" : e.toString(); }
    public String currentPath() { return currentPath; } public String encodingLabel() { return encodingLabel; }
    public long currentMtime() { return baseMtime; } public long currentFileSize() { return fileSize; }
    public boolean isDirty() { return dirty; } public boolean isSaving() { return saving; } public boolean isReadOnly() { return readOnly; } public boolean isWrap() { return wrap; }
    public void toggleWrap() { setWrap(!wrap); }
    public void setGitHunks(List<ViewerModels.GitHunkMark> marks) { gutter.setHunks(marks == null ? List.of() : marks); }
    public void discardDraft() { if (!currentPath.isEmpty()) clearDraftAsync(currentPath); pendingDraft = null; draftRow.setVisibility(GONE); }
    public void discardChanges() { dirty = false; main.removeCallbacks(draftSaveTask); pendingDraft = null; draftRow.setVisibility(GONE); if (!currentPath.isEmpty()) clearDraftAsync(currentPath); notifyStateChanged(); }
    public void clearDocument() {
        main.removeCallbacks(draftSaveTask); main.removeCallbacks(gutterRebuildTask); main.removeCallbacks(clearHiTask);
        dismissDialog(); docGen++; diffSeq++; textGen = 0L; currentPath = ""; encodingLabel = "UTF-8"; hasUtf8Bom = false; pureCrlf = false; baseMtime = 0L; fileSize = 0L;
        dirty = false; saving = false; ready = false; pendingGoLine = 0; pendingDraft = null; draftRow.setVisibility(GONE);
        setTextProgrammatic(""); gutter.clear(); editText.setLineStarts(new int[0]); editText.clearHighlight();
        vScroll.scrollTo(0, 0); hScroll.scrollTo(0, 0); gutter.setScrollYOffset(0); notifyStateChanged();
    }

    /** 绑定已解码文本（保留路径末尾空格，绝不 trim）；可选传入预加载草稿避免 UI 线程重复同步读盘。 */
    public void bindDocument(String path, ViewerModels.DecodedText decoded, long mtime, long size, boolean hostReadOnly) { bindDocumentInternal(path, decoded, mtime, size, hostReadOnly, null, false); }
    public void bindDocument(String path, ViewerModels.DecodedText decoded, long mtime, long size, boolean hostReadOnly, ViewerModels.DraftPayload preloadedDraft) { bindDocumentInternal(path, decoded, mtime, size, hostReadOnly, preloadedDraft, true); }
    private void bindDocumentInternal(String path, ViewerModels.DecodedText decoded, long mtime, long size, boolean hostReadOnly, ViewerModels.DraftPayload preloadedDraft, boolean hasPreloaded) {
        if (destroyed) return;
        main.removeCallbacks(draftSaveTask); main.removeCallbacks(gutterRebuildTask); main.removeCallbacks(clearHiTask);
        dismissDialog(); final long gen = ++docGen; diffSeq++; textGen = 0L; currentPath = path == null ? "" : path;
        ViewerModels.DecodedText d = decoded != null ? decoded : new ViewerModels.DecodedText("", "UTF-8", false, false, hostReadOnly, "", false);
        encodingLabel = d.encodingLabel().isEmpty() ? "UTF-8" : d.encodingLabel(); hasUtf8Bom = d.hasUtf8Bom(); pureCrlf = d.pureCrlf();
        baseMtime = Math.max(0L, mtime); fileSize = Math.max(0L, size);
        dirty = false; saving = false; ready = true; pendingGoLine = 0; pendingDraft = null; draftRow.setVisibility(GONE);
        setReadOnly(hostReadOnly || d.readonly()); setTextProgrammatic(d.text());
        gutter.setHunks(List.of()); gutter.setHiLine(0); editText.clearHighlight(); vScroll.scrollTo(0, 0); hScroll.scrollTo(0, 0); gutter.setScrollYOffset(0);
        rebuildGutterNow();
        if (!readOnly && !currentPath.isEmpty()) { if (hasPreloaded) applyLoadedDraft(currentPath, d.text(), preloadedDraft); else loadDraftAsync(currentPath, d.text(), gen); }
        notifyStateChanged();
        if (!readOnly && !currentPath.isEmpty()) refreshGitHunks();
    }

    public void setTextProgrammatic(String text) { suppressText = true; try { editText.setText(text == null ? "" : text); editText.clearFocus(); } finally { suppressText = false; } }
    public void setReadOnly(boolean ro) { this.readOnly = ro; editText.setKeyListener(ro ? null : editableKeyListener); editText.setFocusable(!ro); editText.setFocusableInTouchMode(!ro); editText.setCursorVisible(!ro); notifyStateChanged(); }
    public void setWrap(boolean next) { if (wrap == next) return; wrap = next; UiPrefsStore.putString(appCtx, PREF_WRAP, wrap ? "1" : "0"); syncWrapLayout(); notifyStateChanged(); }
    public void refreshGitHunks() {
        if (destroyed || backend == null || currentPath.isEmpty()) return;
        final String p = currentPath; final long gen = docGen, seq = ++diffSeq;
        submit(diffIo, () -> {
            if (destroyed || docGen != gen || diffSeq != seq) return;
            String diff = ""; try { diff = backend.gitDiff(p); } catch (Exception ignored) { /* 非 Git 仓库静默忽略 */ }
            if (destroyed || docGen != gen || diffSeq != seq) return;
            List<ViewerModels.GitHunkMark> marks = ViewerModels.parseGitDiffHunks(diff);
            main.post(() -> { if (!destroyed && docGen == gen && diffSeq == seq && p.equals(currentPath)) gutter.setHunks(marks); });
        });
    }
    public void goLine(int line1Based) { if (line1Based <= 0) return; pendingGoLine = line1Based; editText.clearFocus(); applyGoLineIfReady(); post(this::applyGoLineIfReady); }
    public void insertSnippet(String prefix, String suffix) {
        Editable ed = readOnly ? null : editText.getText(); if (ed == null) return;
        String pre = prefix == null ? "" : prefix, suf = suffix == null ? "" : suffix;
        int len = ed.length(), a = Math.max(0, Math.min(editText.getSelectionStart(), len)), b = Math.max(0, Math.min(editText.getSelectionEnd(), len)), st = Math.min(a, b), en = Math.max(a, b);
        if (st == en) { ed.insert(st, pre + suf); editText.setSelection(Math.min(ed.length(), st + pre.length())); }
        else { CharSequence sel = ed.subSequence(st, en); ed.replace(st, en, pre + sel + suf); editText.setSelection(st + pre.length(), Math.min(ed.length(), st + pre.length() + sel.length())); }
        editText.requestFocus();
    }
    public void insertLinePrefix(String prefix) {
        Editable ed = (readOnly || prefix == null || prefix.isEmpty()) ? null : editText.getText(); if (ed == null) return;
        int pos = Math.max(0, Math.min(editText.getSelectionStart(), ed.length())), ls = pos;
        while (ls > 0 && ed.charAt(ls - 1) != '\n') ls--;
        ed.insert(ls, prefix); editText.setSelection(Math.min(ed.length(), pos + prefix.length())); editText.requestFocus();
    }

    /** 立即保存（后台编码 + X-Mtime 乐观锁 + 409 gone/changed 确认框 + 保存中续写保护）。 */
    public void saveNow(boolean force, Runnable onSaved) {
        if (destroyed || backend == null || currentPath.isEmpty()) return;
        if (readOnly) { toast((!encodingLabel.isEmpty() && !"UTF-8".equals(encodingLabel)) ? NativeTheme.f("这个文件是 {0} 编码，存回去会损坏原文，只能查看", encodingLabel) : NativeTheme.t("只读")); return; }
        if (!ready || (baseMtime == 0L && fileSize > 0L)) { toast(NativeTheme.t("文件还没读完，等一下再保存")); return; }
        if (saving || (!dirty && !force)) { if (!saving) toast(NativeTheme.t("没有改动")); return; }
        final String savePath = currentPath, snapText = getText(); final long saveDocGen = docGen, saveTextGen = textGen, saveMtime = baseMtime;
        final boolean bom = hasUtf8Bom, crlf = pureCrlf;
        saving = true; notifyStateChanged();
        if (!submit(saveIo, () -> {
            byte[] payload = ViewerModels.encodeForSave(snapText, bom, crlf);
            ViewerModels.SaveOutcome out;
            try { out = backend.save(savePath, payload, saveMtime, force); }
            catch (Exception e) { out = new ViewerModels.SaveOutcome(false, 0L, "", e.getMessage() == null ? e.toString() : e.getMessage()); }
            ViewerModels.SaveOutcome res = out != null ? out : new ViewerModels.SaveOutcome(false, 0L, "", NativeTheme.t("操作失败"));
            main.post(() -> handleSaveOutcome(res, savePath, saveDocGen, saveTextGen, payload.length, onSaved));
        })) { saving = false; notifyStateChanged(); }
    }
    public void reloadFromDisk() {
        if (destroyed) return;
        if (reloadRequestHandler != null) { reloadRequestHandler.run(); return; }
        if (backend == null || currentPath.isEmpty()) return;
        final String p = currentPath; final long gen = docGen;
        submit(saveIo, () -> {
            try {
                WorkspaceViewerBackend.RawFileResult raw = backend.readRaw(p);
                if (raw == null || !raw.ok() || raw.tooLarge()) { String err = (raw != null && !raw.error().isEmpty()) ? raw.error() : NativeTheme.t("读取失败"); main.post(() -> { if (!destroyed && docGen == gen) toast(err); }); return; }
                ViewerModels.DecodedText dec = ViewerModels.decodeBytes(raw.bytes());
                main.post(() -> { if (!destroyed && docGen == gen && p.equals(currentPath)) { clearDraftAsync(p); bindDocument(p, dec, raw.mtime(), raw.bytes().length, false, null); } });
            } catch (Exception e) { String msg = e.getMessage() == null ? NativeTheme.t("读取失败") : e.getMessage(); main.post(() -> { if (!destroyed && docGen == gen) toast(msg); }); }
        });
    }
    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        this.theme = next; setBackgroundColor(next.codeBg);
        draftRow.setPadding(next.dp(10), next.dp(8), next.dp(10), next.dp(6)); draftBanner.applyTheme(next);
        PageShellKit.StyledButton.styleButton(draftRestoreBtn, next, "primary", true); PageShellKit.StyledButton.styleButton(draftDismissBtn, next, "ghost", true);
        editText.setTypeface(next.monoTypeface); editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, next.uiSp(13.5f));
        editText.setTextColor(next.fg); editText.setHintTextColor(next.fgMuted); editText.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        editText.setPadding(next.dp(10), next.dp(10), next.dp(12), next.dp(24));
        editText.setHighlightBandColor(ThemeTokens.withAlpha(next.accent, next.dark ? 0x33 : 0x24));
        FormControlsKit.applyAccentCursor(editText, next); gutter.applyTheme(next, editText.getTextSize());
    }
    public void destroy() { destroyed = true; docGen++; diffSeq++; main.removeCallbacksAndMessages(null); dismissDialog(); draftIo.shutdown(); saveIo.shutdownNow(); diffIo.shutdownNow(); }

    private void onEditorTextChanged(Editable s) {
        if (destroyed || suppressText) return;
        textGen++; if (pendingDraft != null) { pendingDraft = null; draftRow.setVisibility(GONE); }
        if (!readOnly) { boolean was = dirty; dirty = true; if (!was) notifyStateChanged(); scheduleDraftSave(); }
        int len = s == null ? 0 : s.length(); main.removeCallbacks(gutterRebuildTask);
        if (len > ViewerModels.GUTTER_MAX_BYTES) disableGutter(); else if (len < 32_768) rebuildGutterNow(); else main.postDelayed(gutterRebuildTask, GUTTER_DEBOUNCE_MS);
    }
    private void scheduleDraftSave() { main.removeCallbacks(draftSaveTask); if (!destroyed && dirty && !readOnly && !currentPath.isEmpty()) main.postDelayed(draftSaveTask, DRAFT_DEBOUNCE_MS); }
    private void flushDraftNow() {
        if (destroyed || !dirty || readOnly || currentPath.isEmpty()) return;
        final String p = currentPath, snapText = getText(); final long mt = baseMtime, now = System.currentTimeMillis();
        submit(draftIo, () -> { if (!destroyed) UiPrefsStore.saveDraft(appCtx, p, new ViewerModels.DraftPayload(snapText, mt, now).toJson()); });
    }
    private void clearDraftAsync(String path) { if (path == null || path.isEmpty()) return; if (path.equals(currentPath)) main.removeCallbacks(draftSaveTask); submit(draftIo, () -> UiPrefsStore.saveDraft(appCtx, path, null)); }
    private void loadDraftAsync(String path, String diskText, long gen) {
        submit(draftIo, () -> {
            if (destroyed || docGen != gen) return;
            ViewerModels.DraftPayload dp = ViewerModels.DraftPayload.fromJson(UiPrefsStore.getDraft(appCtx, path));
            if (dp != null) main.post(() -> { if (!destroyed && docGen == gen && path.equals(currentPath)) applyLoadedDraft(path, diskText, dp); });
        });
    }
    private void applyLoadedDraft(String path, String diskText, ViewerModels.DraftPayload dp) {
        if (dp == null || readOnly) return;
        if (dp.text().equals(diskText)) { clearDraftAsync(path); return; }
        pendingDraft = dp; String when = dp.savedAt() > 0L ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(dp.savedAt())) : "";
        draftBanner.setBanner("warn", firstLine(NativeTheme.f("上次有没保存的修改（{0}），要恢复吗？\n确定：恢复\n取消：丢掉草稿", when))); draftRow.setVisibility(VISIBLE);
    }
    private void restorePendingDraft() { ViewerModels.DraftPayload dp = pendingDraft; pendingDraft = null; draftRow.setVisibility(GONE); if (dp == null || readOnly) return; setTextProgrammatic(dp.text()); textGen++; dirty = true; rebuildGutterNow(); notifyStateChanged(); toast(NativeTheme.t("已恢复")); }
    private void dismissPendingDraft() { pendingDraft = null; draftRow.setVisibility(GONE); if (!currentPath.isEmpty()) clearDraftAsync(currentPath); }

    private void handleSaveOutcome(ViewerModels.SaveOutcome out, String savePath, long saveDocGen, long saveTextGen, int savedBytes, Runnable onSaved) {
        if (destroyed) return;
        if (saveDocGen != docGen || !savePath.equals(currentPath)) { if (out.ok()) { clearDraftAsync(savePath); if (callbacks != null) callbacks.onFileSaved(savePath); toast(NativeTheme.t("已保存")); } return; }
        saving = false;
        if (out.isConflict()) { notifyStateChanged(); showConflictDialog(out.isGone(), onSaved); return; }
        if (!out.ok()) { notifyStateChanged(); toast(NativeTheme.f("保存失败：{0}", out.error().isEmpty() ? NativeTheme.t("操作失败") : out.error())); return; }
        baseMtime = out.newMtime(); fileSize = savedBytes; boolean clean = (textGen == saveTextGen);
        if (clean) { dirty = false; clearDraftAsync(savePath); } else { dirty = true; scheduleDraftSave(); }
        notifyStateChanged(); if (callbacks != null) callbacks.onFileSaved(savePath); toast(NativeTheme.t("已保存")); refreshGitHunks();
        if (onSaved != null && clean) onSaved.run();
    }
    private void showConflictDialog(boolean gone, Runnable onSaved) {
        Activity act = findActivity(getContext()); if (act == null || act.isFinishing() || act.isDestroyed()) return;
        FormControlsKit.GoldenDialog gd = new FormControlsKit.GoldenDialog(act, theme, NativeTheme.t("有冲突"), 460);
        gd.body().addView(makeDialogTv(act, 13.5f, false, theme.fgSub, conflictDialogBody(gone)), new LayoutParams(MP, WC));
        gd.addFooterButton(NativeTheme.t("取消"), "ghost", gd::dismiss);
        if (!gone) gd.addFooterButton(NativeTheme.t("重新载入"), "subtle", () -> { gd.dismiss(); reloadFromDisk(); });
        gd.addFooterButton(NativeTheme.t("确定"), "danger", () -> { gd.dismiss(); saveNow(true, onSaved); }); trackDialog(gd);
    }
    private void showHunkDialog(ViewerModels.GitHunkMark mark) {
        Activity act = findActivity(getContext()); if (act == null || act.isFinishing() || act.isDestroyed() || mark == null) return;
        FormControlsKit.GoldenDialog gd = new FormControlsKit.GoldenDialog(act, theme, NativeTheme.t("对比"), 500);
        List<String> dels = mark.deletedLines();
        String title = mark.kind() == ViewerModels.GitHunkMark.Kind.ADDED ? NativeTheme.f("第 {0} 行是新加的（上次提交里没有）", mark.startLine())
            : (mark.kind() == ViewerModels.GitHunkMark.Kind.DELETED ? NativeTheme.f("这里删掉了 {0} 行：", dels.size()) : NativeTheme.t("改过；上次提交时是："));
        gd.body().addView(makeDialogTv(act, 13f, false, theme.fgSub, title), new LayoutParams(MP, WC));
        if (!dels.isEmpty()) {
            StringBuilder sb = new StringBuilder(); int lim = Math.min(dels.size(), MAX_POPUP_DEL_LINES);
            for (int i = 0; i < lim; i++) { if (i > 0) sb.append('\n'); sb.append(dels.get(i)); }
            if (dels.size() > lim) sb.append("\n…");
            TextView pre = makeDialogTv(act, 12f, true, theme.fg, sb.toString()); pre.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
            GradientDrawable bg = new GradientDrawable(); bg.setColor(ThemeTokens.withAlpha(theme.errColor, theme.dark ? 0x26 : 0x1A));
            bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(8f))); bg.setStroke(theme.borderPx(1f), ThemeTokens.withAlpha(theme.errColor, 0x55));
            pre.setBackground(bg); LayoutParams lp = new LayoutParams(MP, WC); lp.topMargin = theme.dp(8); gd.body().addView(pre, lp);
        }
        if (!currentPath.isEmpty() && callbacks != null) gd.addFooterButton(NativeTheme.t("看整个文件的对比"), "ghost", () -> { gd.dismiss(); callbacks.openFullDiff(currentPath); });
        gd.addFooterButton(NativeTheme.t("关闭"), "primary", gd::dismiss); trackDialog(gd);
    }

    private void disableGutter() { gutter.disable(); editText.setLineStarts(new int[0]); }
    private void rebuildGutterNow() {
        CharSequence cs = editText.getText(); int len = cs == null ? 0 : cs.length();
        if (fileSize > ViewerModels.GUTTER_MAX_BYTES || len > ViewerModels.GUTTER_MAX_BYTES) { disableGutter(); return; }
        int lines = 1; for (int i = 0; i < len; i++) if (cs.charAt(i) == '\n' && ++lines > ViewerModels.GUTTER_MAX_LINES) { disableGutter(); return; }
        int[] starts = new int[lines]; for (int i = 0, idx = 1; i < len; i++) if (cs.charAt(i) == '\n') starts[idx++] = i + 1;
        gutter.setLines(starts); editText.setLineStarts(starts);
    }
    private void applyGoLineIfReady() {
        int line = pendingGoLine; Layout layout = editText.getLayout(); if (line <= 0 || layout == null || vScroll.getHeight() <= 0) return;
        pendingGoLine = 0; CharSequence s = editText.getText(); int n = s == null ? 0 : s.length(), curLine = 1, lineStart = 0;
        for (int i = 0; i < n && curLine < line; i++) if (s.charAt(i) == '\n') { curLine++; lineStart = i + 1; }
        int actualLine = curLine, lineEnd = lineStart; while (lineEnd < n && s.charAt(lineEnd) != '\n') lineEnd++;
        vScroll.scrollTo(0, Math.max(0, editText.getTotalPaddingTop() + layout.getLineTop(layout.getLineForOffset(Math.min(lineStart, n))) - vScroll.getHeight() / 3));
        gutter.setHiLine(actualLine); editText.setHighlightRange(lineStart, lineEnd); main.removeCallbacks(clearHiTask); main.postDelayed(clearHiTask, HI_CLEAR_MS);
    }
    private void syncWrapLayout() {
        hScroll.wrapMode = wrap; editText.setHorizontallyScrolling(!wrap); int vpW = hScroll.viewportW; ViewGroup.LayoutParams lp = editText.getLayoutParams();
        if (lp != null) { int nw = wrap ? (vpW > 0 ? vpW : MP) : WC; if (lp.width != nw) { lp.width = nw; editText.setLayoutParams(lp); } }
        if (vpW > 0) editText.setMinWidth(vpW); if (wrap) hScroll.scrollTo(0, 0); gutter.post(gutter::invalidate);
    }
    private TextView makeDialogTv(Context c, float sp, boolean mono, int col, String text) { TextView tv = new TextView(c); tv.setIncludeFontPadding(false); tv.setTypeface(mono ? theme.monoTypeface : theme.uiTypeface); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp)); tv.setTextColor(col); tv.setText(text); return tv; }
    private void trackDialog(FormControlsKit.GoldenDialog gd) { dismissDialog(); Dialog d = gd.dialog(); activeDialog = d; gd.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); gd.show(); }
    private void dismissDialog() { if (activeDialog != null) { try { if (activeDialog.isShowing()) activeDialog.dismiss(); } catch (Exception ignored) { /* 窗口已销毁 */ } activeDialog = null; } }
    private void toast(String msg) { if (callbacks != null) callbacks.toast(msg); }
    private void notifyStateChanged() { if (stateListener != null) stateListener.onEditorStateChanged(dirty, saving, readOnly, wrap); }
    private static String firstLine(String s) { int nl = s == null ? -1 : s.indexOf('\n'); return nl >= 0 ? s.substring(0, nl) : (s == null ? "" : s); }
    private static String conflictDialogBody(boolean gone) {
        String goneMsg = NativeTheme.t("原文件已经不在了（被改名、移动或删除）。\n确定：按原来的名字另存一份\n取消：先不存，修改留在编辑器里");
        if (gone) return goneMsg;
        String[] ch = NativeTheme.t("文件在你打开之后被改过了（可能是 Antigravity 改的）。\n确定：用你的版本覆盖\n取消：放弃你的修改，重新载入").split("\n", -1), gn = goneMsg.split("\n", -1);
        if (ch.length < 3 || gn.length < 3) return ch[0];
        int colon = ch[2].indexOf('：'); if (colon < 0) colon = ch[2].indexOf(':');
        return ch[0] + "\n" + ch[1] + "\n" + (colon >= 0 ? (NativeTheme.t("重新载入") + ch[2].substring(colon)) : (NativeTheme.t("重新载入") + "：" + ch[2])) + "\n" + gn[2];
    }
    private static ExecutorService newDaemon(String name) { return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, name); t.setDaemon(true); return t; }); }
    private static boolean submit(ExecutorService exec, Runnable task) { if (exec.isShutdown()) return false; try { exec.execute(task); return true; } catch (RejectedExecutionException ignored) { /* 执行器已关闭 */ return false; } }
    private static Activity findActivity(Context ctx) { for (Context c = ctx; c instanceof ContextWrapper cw; c = cw.getBaseContext()) if (c instanceof Activity a) return a; return ctx instanceof Activity a ? a : null; }

    private final class EditorVScroll extends ScrollView {
        EditorVScroll(Context c) { super(c); setFillViewport(true); setOverScrollMode(OVER_SCROLL_NEVER); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); if (h > 0) { hScroll.setMinimumHeight(h); editText.setMinHeight(h); } if (pendingGoLine > 0) post(WorkspaceEditorPane.this::applyGoLineIfReady); }
    }
    private final class EditorHScroll extends HorizontalScrollView {
        int viewportW; boolean wrapMode = true;
        EditorHScroll(Context c) { super(c); setFillViewport(true); setOverScrollMode(OVER_SCROLL_NEVER); setHorizontalScrollBarEnabled(true); }
        @Override public boolean onInterceptTouchEvent(MotionEvent ev) { return !wrapMode && super.onInterceptTouchEvent(ev); }
        @Override public boolean onTouchEvent(MotionEvent ev) { return !wrapMode && super.onTouchEvent(ev); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); if (w > 0 && w != viewportW) { viewportW = w; post(WorkspaceEditorPane.this::syncWrapLayout); } }
    }
    private static final class HighlightEditText extends EditText {
        private final Paint hiPaint = new Paint(); private int[] lineStarts = new int[0]; private int hiStartOff = -1, hiEndOff = -1;
        HighlightEditText(Context c) { super(c); hiPaint.setStyle(Paint.Style.FILL); }
        void setLineStarts(int[] s) { lineStarts = s == null ? new int[0] : s; }
        void setHighlightBandColor(int col) { hiPaint.setColor(col); invalidate(); }
        void setHighlightRange(int st, int en) { if (hiStartOff != st || hiEndOff != en) { hiStartOff = st; hiEndOff = en; invalidate(); } }
        void clearHighlight() { setHighlightRange(-1, -1); }
        @Override protected void onDraw(Canvas canvas) {
            Layout l = getLayout();
            if (hiStartOff >= 0 && l != null) { int len = l.getText() == null ? 0 : l.getText().length(), st = Math.max(0, Math.min(hiStartOff, len)), en = Math.max(st, Math.min(hiEndOff, len)), y = getTotalPaddingTop(); canvas.drawRect(0f, y + l.getLineTop(l.getLineForOffset(st)), getWidth(), y + l.getLineBottom(l.getLineForOffset(en)), hiPaint); }
            super.onDraw(canvas);
        }
    }

    /** 视口高度零 GC 行号与 Git Hunk 槽（仅绘制 [scrollY, scrollY+h] 可见行）。 */
    private final class EditorGutterView extends View {
        private final EditText edit; private final Paint numP = new Paint(Paint.ANTI_ALIAS_FLAG), hiP = new Paint(Paint.ANTI_ALIAS_FLAG), bgP = new Paint(), borderP = new Paint(), markP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path triPath = new Path(); private final int touchSlop;
        private int[] lineStarts = new int[0], lineMarkIdx = new int[0]; private String[] labels = new String[0]; private List<ViewerModels.GitHunkMark> hunks = List.of();
        private int lineCount, hiLine, scrollYOffset, trailingDelIdx = -1, cachedDigits, desiredW, padL, padR, borderPx, addCol, modCol, delCol;
        private float markLeft, barW, triW, triHalf, hitTol, downX, downY; private boolean widthSyncPosted;

        EditorGutterView(Context c, EditText edit, NativeTheme t) {
            super(c); this.edit = edit; this.touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
            numP.setTextAlign(Paint.Align.RIGHT); hiP.setTextAlign(Paint.Align.RIGHT); hiP.setFakeBoldText(true);
            bgP.setStyle(Paint.Style.FILL); borderP.setStyle(Paint.Style.FILL); markP.setStyle(Paint.Style.FILL); applyTheme(t, edit.getTextSize());
        }
        void applyTheme(NativeTheme t, float textPx) {
            float gPx = Math.max(10f, textPx * 0.80f);
            numP.setTypeface(t.monoTypeface); numP.setTextSize(gPx); numP.setColor(t.codeLineNo); hiP.setTypeface(t.monoTypeface); hiP.setTextSize(gPx); hiP.setColor(t.accent);
            bgP.setColor(t.tokens.bg2); borderP.setColor(t.divider); addCol = t.okColor; modCol = t.tokens.zyBlue; delCol = t.errColor;
            padL = t.dp(10); padR = t.dp(7); borderPx = t.borderPx(1f); markLeft = t.dpF(1.5f); barW = t.dpF(3.5f); triW = t.dpF(6f); triHalf = t.dpF(4f); hitTol = t.dpF(12f);
            cachedDigits = 0; if (recomputeWidth(true)) requestLayout(); invalidate();
        }
        void clear() { lineStarts = new int[0]; lineMarkIdx = new int[0]; lineCount = 0; hunks = List.of(); trailingDelIdx = -1; hiLine = 0; scrollYOffset = 0; setVisibility(GONE); invalidate(); }
        void disable() { lineStarts = new int[0]; lineMarkIdx = new int[0]; lineCount = 0; setVisibility(GONE); }
        void setHiLine(int ln) { if (hiLine != ln) { hiLine = ln; invalidate(); } }
        void setScrollYOffset(int sy) { int next = Math.max(0, sy); if (scrollYOffset != next) { scrollYOffset = next; if (getVisibility() == VISIBLE) invalidate(); } }
        void setHunks(List<ViewerModels.GitHunkMark> list) { hunks = list == null ? List.of() : list; rebuildMarkIndex(); invalidate(); }
        void setLines(int[] starts) {
            lineStarts = starts; lineCount = starts.length; if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            if (labels.length < lineCount) { int o = labels.length; labels = Arrays.copyOf(labels, lineCount); for (int i = o; i < lineCount; i++) labels[i] = Integer.toString(i + 1); }
            rebuildMarkIndex(); if (recomputeWidth(false)) requestLayout(); invalidate();
        }
        void postWidthSyncIfNeeded() { if (desiredW != getWidth() && !widthSyncPosted) { widthSyncPosted = true; post(() -> { widthSyncPosted = false; if (desiredW != getWidth()) requestLayout(); }); } }
        private void rebuildMarkIndex() {
            trailingDelIdx = -1; if (lineCount <= 0 || hunks.isEmpty()) { lineMarkIdx = new int[0]; return; }
            if (lineMarkIdx.length < lineCount) lineMarkIdx = new int[lineCount]; Arrays.fill(lineMarkIdx, 0, lineCount, -1);
            for (int h = 0; h < hunks.size(); h++) {
                ViewerModels.GitHunkMark mk = hunks.get(h);
                if (mk.kind() == ViewerModels.GitHunkMark.Kind.DELETED) { if (mk.startLine() > lineCount) trailingDelIdx = h; else if (mk.startLine() >= 1) lineMarkIdx[mk.startLine() - 1] = h; }
                else for (int ln = Math.max(1, mk.startLine()), e = Math.min(lineCount, mk.endLine()); ln <= e; ln++) lineMarkIdx[ln - 1] = h;
            }
        }
        private boolean recomputeWidth(boolean force) {
            int d = lineCount < 10 ? 1 : lineCount < 100 ? 2 : lineCount < 1000 ? 3 : lineCount < 10000 ? 4 : 5;
            if (!force && d == cachedDigits && desiredW > 0) return false;
            cachedDigits = d; int nw = padL + (lineCount > 0 ? (int) Math.ceil(numP.measureText(labels[lineCount - 1])) : 0) + padR + borderPx;
            if (nw != desiredW) { desiredW = nw; return true; } return false;
        }
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(resolveSize(desiredW, ws), resolveSize(getSuggestedMinimumHeight(), hs)); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(); if (w <= 0 || h <= 0) return;
            c.drawRect(0f, 0f, w, h, bgP); Layout l = edit.getLayout();
            if (l != null && lineCount > 0) {
                int visTop = scrollYOffset, visBot = scrollYOffset + h, y = edit.getTotalPaddingTop(), lc = l.getLineCount(), tl = l.getText() == null ? 0 : l.getText().length(), lo = 0, hi = lineCount;
                while (lo < hi) { int m = (lo + hi) >>> 1; if (y + l.getLineTop(l.getLineForOffset(Math.min(lineStarts[m], tl))) < visTop) lo = m + 1; else hi = m; }
                float x = w - padR - borderPx;
                for (int i = Math.max(0, lo - 1); i < lineCount; i++) {
                    int st = Math.min(lineStarts[i], tl), v0 = l.getLineForOffset(st); if (v0 < 0 || v0 >= lc) continue;
                    int docTop = y + l.getLineTop(v0); if (docTop > visBot) break;
                    int v1 = i + 1 < lineCount ? l.getLineForOffset(Math.max(st, Math.min(lineStarts[i + 1] - 1, tl))) : lc - 1;
                    int docBot = y + l.getLineBottom(Math.min(lc - 1, Math.max(v0, v1))); if (docBot < visTop) continue;
                    float drawTop = docTop - scrollYOffset, drawBot = docBot - scrollYOffset;
                    c.drawText(labels[i], x, y + l.getLineBaseline(v0) - scrollYOffset, hiLine == i + 1 ? hiP : numP);
                    int mi = i < lineMarkIdx.length ? lineMarkIdx[i] : -1;
                    if (mi >= 0 && mi < hunks.size()) {
                        ViewerModels.GitHunkMark mk = hunks.get(mi);
                        if (mk.kind() == ViewerModels.GitHunkMark.Kind.DELETED) drawDelTri(c, drawTop);
                        else { markP.setColor(mk.kind() == ViewerModels.GitHunkMark.Kind.ADDED ? addCol : modCol); c.drawRect(markLeft, drawTop, markLeft + barW, Math.max(drawTop + 2f, drawBot), markP); }
                    }
                }
                if (trailingDelIdx >= 0 && trailingDelIdx < hunks.size() && lc > 0) { int docEy = y + l.getLineBottom(lc - 1); if (docEy + triHalf >= visTop && docEy - triHalf <= visBot) drawDelTri(c, docEy - scrollYOffset); }
            }
            if (w > borderPx) c.drawRect(w - borderPx, 0f, w, h, borderP);
        }
        private void drawDelTri(Canvas c, float cy) { markP.setColor(delCol); triPath.rewind(); triPath.moveTo(markLeft, cy - triHalf); triPath.lineTo(markLeft + triW, cy); triPath.lineTo(markLeft, cy + triHalf); triPath.close(); c.drawPath(triPath, markP); }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (hunks.isEmpty() || lineCount <= 0) return false; int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) { downX = ev.getX(); downY = ev.getY(); return true; }
            if (act == MotionEvent.ACTION_UP && Math.hypot(ev.getX() - downX, ev.getY() - downY) <= touchSlop) { ViewerModels.GitHunkMark hit = hitTestHunk(ev.getY() + scrollYOffset); if (hit != null) { showHunkDialog(hit); return true; } }
            return act == MotionEvent.ACTION_MOVE;
        }
        private ViewerModels.GitHunkMark hitTestHunk(float py) {
            Layout l = edit.getLayout(); if (l == null || lineCount <= 0) return null; int y = edit.getTotalPaddingTop(), lc = l.getLineCount();
            if (trailingDelIdx >= 0 && trailingDelIdx < hunks.size() && lc > 0 && Math.abs(py - (y + l.getLineBottom(lc - 1))) <= hitTol) return hunks.get(trailingDelIdx);
            int off = l.getLineStart(Math.max(0, Math.min(l.getLineForVertical(Math.max(0, Math.round(py) - y)), lc - 1))), lo = 0, hi = lineCount - 1;
            while (lo <= hi) { int m = (lo + hi) >>> 1; if (lineStarts[m] <= off) lo = m + 1; else hi = m - 1; }
            int idx = Math.max(0, hi); if (idx < lineMarkIdx.length && lineMarkIdx[idx] >= 0) return hunks.get(lineMarkIdx[idx]);
            if (idx + 1 < lineMarkIdx.length && lineMarkIdx[idx + 1] >= 0 && hunks.get(lineMarkIdx[idx + 1]).kind() == ViewerModels.GitHunkMark.Kind.DELETED) {
                int tl = l.getText() == null ? 0 : l.getText().length();
                if (Math.abs(py - (y + l.getLineTop(l.getLineForOffset(Math.min(lineStarts[idx + 1], tl))))) <= hitTol) return hunks.get(lineMarkIdx[idx + 1]);
            }
            return null;
        }
    }
}
