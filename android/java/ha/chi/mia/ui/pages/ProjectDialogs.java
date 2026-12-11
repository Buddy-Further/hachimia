package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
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

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.ProjectModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.NativeMarkdownListHelper;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.text.DateFormatSymbols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 项目整页弹窗、选择器与共用视图助手（新建 3 模式 + 防抖路径预览、重命名、换色、双确认删除、只读记忆 Markdown 查看器）。 */
public final class ProjectDialogs {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long WHERE_DEBOUNCE_MS = 200L;

    record DialogHandle(FormControlsKit.GoldenDialog dialog, Runnable cleanup) {}
    record MenuSpec(String icon, String label, boolean danger, Runnable action) {}
    record PickOption(String value, String label) {}
    interface WhereLoader { void load(String name, Consumer<String> onPath); }
    interface CreateHandler { void submit(String name, String mode, String dir, String url, String instr, String color, Runnable onOk, Runnable onFail); }
    interface DeleteHandler { void submit(boolean withDir, Runnable onOk, Runnable onFail); }
    interface MemoryLoader {
        void loadList(Consumer<List<ProjectModels.MemoryEntry>> onOk, Consumer<String> onErr);
        void loadFile(String file, Consumer<ProjectModels.MemoryContent> onOk, Consumer<String> onErr);
    }

    private ProjectDialogs() {}

    static DialogHandle buildNewProjectDialog(
        Context ctx, NativeTheme t, String workspace, List<String> colors, int existingCount,
        Handler ui, WhereLoader whereLoader, CreateHandler onCreate, Consumer<String> onToast
    ) {
        String ws = workspace == null ? "" : workspace, defName = NativeTheme.t("新项目");
        List<String> palette = colors == null || colors.isEmpty() ? ProjectModels.DEFAULT_COLORS : colors;
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("新建项目"), SkinPageMetrics.SHEET_MAX_W_DP);
        LinearLayout body = dlg.body();

        body.addView(fieldLabel(ctx, t, NativeTheme.t("名称"), false));
        EditText nameEt = styledEditText(ctx, t, defName, false, false);
        nameEt.setText(defName); nameEt.setSelection(0, defName.length()); body.addView(nameEt, new LinearLayout.LayoutParams(MP, WC));

        body.addView(fieldLabel(ctx, t, NativeTheme.t("目录"), true));
        String[] mode = { "new" };
        TextView whereTv = tv(ctx, t, 12f, false, t.fgMuted); whereTv.setTypeface(t.monoTypeface);
        whereTv.setText(ProjectModels.joinPath(ws, ProjectModels.slugName(defName)));
        List<RadioCardRef> radios = List.of(
            addRadioCard(ctx, t, body, "new", NativeTheme.t("在工作区新建"), whereTv, true),
            addRadioCard(ctx, t, body, "dir", NativeTheme.t("用已有的目录"), subTv(ctx, t, NativeTheme.t("以前在这个目录里开的对话自动归进来")), false),
            addRadioCard(ctx, t, body, "git", NativeTheme.t("从 git 克隆"), subTv(ctx, t, NativeTheme.t("填仓库地址，克隆到工作区")), false));

        EditText dirEt = styledEditText(ctx, t, ws.isEmpty() ? "/sdcard/…" : (ws + "/…"), true, false);
        if (!ws.isEmpty()) dirEt.setText(ws.endsWith("/") ? ws : (ws + "/"));
        dirEt.setVisibility(View.GONE); body.addView(dirEt, llp(MP, WC, 0, t.dp(8), 0, 0));
        EditText urlEt = styledEditText(ctx, t, "https://github.com/…", true, false);
        urlEt.setVisibility(View.GONE); body.addView(urlEt, llp(MP, WC, 0, t.dp(8), 0, 0));

        body.addView(fieldLabel(ctx, t, NativeTheme.t("换颜色"), true));
        String[] chosenColor = { palette.get(Math.max(0, existingCount) % palette.size()) };
        body.addView(buildColorChipsRow(ctx, t, palette, chosenColor), new LinearLayout.LayoutParams(MP, WC));

        body.addView(fieldLabel(ctx, t, NativeTheme.t("指令（写进 CLAUDE.md，可留空）"), true));
        EditText instrEt = styledEditText(ctx, t, NativeTheme.t("这个项目是什么、怎么构建、有什么规矩…"), true, true);
        instrEt.setMinLines(4); body.addView(instrEt, new LinearLayout.LayoutParams(MP, WC));

        int[] whereSeq = { 0 }; Runnable[] pendingWhere = { null }; boolean[] dismissed = { false };
        Runnable syncMode = () -> {
            dirEt.setVisibility("dir".equals(mode[0]) ? View.VISIBLE : View.GONE);
            urlEt.setVisibility("git".equals(mode[0]) ? View.VISIBLE : View.GONE);
            for (RadioCardRef rc : radios) rc.setChecked(rc.key.equals(mode[0]), t);
            String curName = textOf(nameEt); whereTv.setText(ProjectModels.joinPath(ws, ProjectModels.slugName(curName)));
            if (pendingWhere[0] != null) { ui.removeCallbacks(pendingWhere[0]); pendingWhere[0] = null; }
            final int q = ++whereSeq[0];
            if (!"new".equals(mode[0]) || whereLoader == null) return;
            pendingWhere[0] = () -> whereLoader.load(curName, p -> { if (!dismissed[0] && q == whereSeq[0] && p != null && !p.isEmpty()) whereTv.setText(p); });
            ui.postDelayed(pendingWhere[0], WHERE_DEBOUNCE_MS);
        };
        for (RadioCardRef rc : radios) rc.box.setOnClickListener(v -> { mode[0] = rc.key; syncMode.run(); });
        watchText(nameEt, ignored -> syncMode.run()); syncMode.run();

        boolean[] busy = { false }; TextView[] okBtn = new TextView[1];
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        okBtn[0] = dlg.addFooterButton(NativeTheme.t("创建"), "primary", () -> {
            if (busy[0]) return;
            String name = textOf(nameEt).trim(), dir = textOf(dirEt).trim(), url = textOf(urlEt).trim(), instr = textOf(instrEt);
            if (name.isEmpty()) { onToast.accept(NativeTheme.t("项目名不能为空")); return; }
            if ("dir".equals(mode[0]) && dir.isEmpty()) { onToast.accept(NativeTheme.f("目录不存在：{0}", "")); return; }
            if ("git".equals(mode[0]) && !ProjectModels.isValidGitUrl(url)) { onToast.accept(NativeTheme.t("仓库地址要以 https:// 或 git@ 开头")); return; }
            busy[0] = true; okBtn[0].setEnabled(false); okBtn[0].setAlpha(0.5f); okBtn[0].setText(NativeTheme.t("git".equals(mode[0]) ? "正在克隆…" : "创建中…"));
            onCreate.submit(name, mode[0], dir, url, instr, chosenColor[0], () -> { if (!dismissed[0] && dlg.isShowing()) dlg.dismiss(); }, () -> {
                busy[0] = false; if (!dismissed[0]) { okBtn[0].setEnabled(true); okBtn[0].setAlpha(1f); okBtn[0].setText(NativeTheme.t("创建")); }
            });
        });
        return new DialogHandle(dlg, () -> { dismissed[0] = true; whereSeq[0]++; if (pendingWhere[0] != null) { ui.removeCallbacks(pendingWhere[0]); pendingWhere[0] = null; } });
    }

    static FormControlsKit.GoldenDialog buildRenameDialog(Context ctx, NativeTheme t, ProjectModels.ProjectSummary p, Consumer<String> onSave) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("重命名"), 420);
        EditText et = styledEditText(ctx, t, NativeTheme.t("项目名称"), false, false);
        et.setText(p.name()); et.setSelection(p.name().length()); dlg.body().addView(et, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(NativeTheme.t("保存"), "primary", () -> { String n = textOf(et).trim(); if (!n.isEmpty()) { dlg.dismiss(); onSave.accept(n); } });
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildColorPickerDialog(Context ctx, NativeTheme t, ProjectModels.ProjectSummary p, List<String> colors, Consumer<String> onPick) {
        List<String> palette = colors == null || colors.isEmpty() ? ProjectModels.DEFAULT_COLORS : colors;
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("换颜色"), 420);
        PageShellKit.CardList list = new PageShellKit.CardList(ctx, t);
        for (String hex : palette) {
            LinearLayout row = clickable(hBox(ctx)); row.setPadding(0, t.dp(10), 0, t.dp(10));
            View dot = new View(ctx); GradientDrawable dbg = new GradientDrawable();
            dbg.setShape(t.tokens.rules.isHardEdge() ? GradientDrawable.RECTANGLE : GradientDrawable.OVAL);
            dbg.setColor(ProjectModels.parseHexColor(hex, t.accent)); dot.setBackground(dbg);
            row.addView(dot, llp(t.dp(18), t.dp(18), 0, 0, t.dp(12), 0));
            TextView lbl = tv(ctx, t, 14f, hex.equalsIgnoreCase(p.color()), t.fg); lbl.setTypeface(t.monoTypeface); lbl.setText(hex);
            row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            if (hex.equalsIgnoreCase(p.color())) { ImageView ck = iv(ctx); ThemeIcons.applyTo(ck, "ic_check", t.accent); row.addView(ck, new LinearLayout.LayoutParams(t.dp(16), t.dp(16))); }
            row.setOnClickListener(v -> { dlg.dismiss(); onPick.accept(hex); }); list.addRow(row);
        }
        dlg.body().addView(list, new LinearLayout.LayoutParams(MP, WC)); dlg.addFooterButton(NativeTheme.t("关闭"), "ghost", dlg::dismiss);
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildDeleteProjectDialog(
        Context ctx, NativeTheme t, ProjectModels.ProjectSummary p, Consumer<FormControlsKit.GoldenDialog> onTrackNested, DeleteHandler onDelete
    ) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.f("删除项目「{0}」", p.name()), 480);
        String[] how = { "keep" };
        List<RadioCardRef> radios = List.of(
            addRadioCard(ctx, t, dlg.body(), "keep", NativeTheme.t("只删项目，目录和对话都留着"), subTv(ctx, t, NativeTheme.f("对话回到「不在项目里」，目录还在 {0}", p.path())), true),
            addRadioCard(ctx, t, dlg.body(), "dir", NativeTheme.t("连目录一起删"), subTv(ctx, t, NativeTheme.t("对话进回收站（可恢复），目录直接删掉，不可恢复")), false));
        for (RadioCardRef rc : radios) rc.box.setOnClickListener(v -> { how[0] = rc.key; for (RadioCardRef x : radios) x.setChecked(x.key.equals(how[0]), t); });
        boolean[] busy = { false }; TextView[] delBtn = new TextView[1];
        Runnable exec = () -> {
            if (busy[0]) return;
            busy[0] = true; delBtn[0].setEnabled(false); delBtn[0].setAlpha(0.5f);
            onDelete.submit("dir".equals(how[0]), () -> { if (dlg.isShowing()) dlg.dismiss(); }, () -> { busy[0] = false; if (dlg.isShowing()) { delBtn[0].setEnabled(true); delBtn[0].setAlpha(1f); } });
        };
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        delBtn[0] = dlg.addFooterButton(NativeTheme.t("删除"), "danger", () -> {
            if (busy[0]) return;
            if (!"dir".equals(how[0])) { exec.run(); return; }
            FormControlsKit.GoldenDialog cf = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("确认删除"), 420);
            TextView msg = tv(ctx, t, 13.5f, false, t.fgSub); msg.setText(NativeTheme.f("目录 {0} 会被直接删掉，不能恢复。确定？", p.path())); msg.setLineSpacing(t.dpF(2f), 1f);
            cf.body().addView(msg, new LinearLayout.LayoutParams(MP, WC));
            cf.addFooterButton(NativeTheme.t("取消"), "ghost", cf::dismiss);
            cf.addFooterButton(NativeTheme.t("删除"), "danger", () -> { cf.dismiss(); exec.run(); });
            if (onTrackNested != null) onTrackNested.accept(cf);
            cf.show();
        });
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildConfirmDiscardDialog(Context ctx, NativeTheme t, Runnable onDiscard) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("有未保存的修改，丢弃？"), 420);
        TextView msg = tv(ctx, t, 13.5f, false, t.fgSub); msg.setText(NativeTheme.t("项目指令还没保存，返回会丢掉这次修改。确定返回？")); msg.setLineSpacing(t.dpF(2f), 1f);
        dlg.body().addView(msg, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(NativeTheme.t("确定"), "danger", () -> { dlg.dismiss(); onDiscard.run(); });
        return dlg;
    }

    static DialogHandle buildMemoryViewerDialog(Context ctx, NativeTheme t, MemoryLoader loader, Consumer<String> onCopy) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("记忆"), SkinPageMetrics.SHEET_MAX_W_DP);
        int[] seq = { 0 }; boolean[] dismissed = { false };
        @SuppressWarnings("unchecked") List<ProjectModels.MemoryEntry>[] cached = new List[1];
        @SuppressWarnings("unchecked") Consumer<String>[] openFile = new Consumer[1];
        String[] curText = { "" }; Runnable[] showList = new Runnable[1];

        BiConsumer<Runnable, Runnable> setFoot = (backFn, copyFn) -> {
            dlg.footer().removeAllViews();
            if (backFn != null) dlg.addFooterButton(NativeTheme.t("返回"), "ghost", backFn);
            if (copyFn != null) dlg.addFooterButton(NativeTheme.t("复制"), "ghost", copyFn);
            dlg.addFooterButton(NativeTheme.t("关闭"), copyFn != null ? "primary" : "ghost", dlg::dismiss);
        };
        showList[0] = () -> {
            dlg.setTitle(NativeTheme.t("记忆")); LinearLayout b = dlg.body(); b.removeAllViews(); setFoot.accept(null, null);
            b.addView(subTv(ctx, t, NativeTheme.t("只读") + " · " + NativeTheme.t("Claude 在这个项目里记下的事")), llp(MP, WC, 0, 0, 0, t.dp(10)));
            PageShellKit.CardList card = new PageShellKit.CardList(ctx, t);
            List<ProjectModels.MemoryEntry> list = cached[0];
            if (list == null || list.isEmpty()) card.addRow(noticeTv(ctx, t, NativeTheme.t("没有")));
            else for (ProjectModels.MemoryEntry m : list) {
                LinearLayout row = clickable(hBox(ctx)); row.setPadding(0, t.dp(10), 0, t.dp(10));
                LinearLayout col = new LinearLayout(ctx); col.setOrientation(LinearLayout.VERTICAL); LinearLayout top = hBox(ctx);
                TextView nt = tv(ctx, t, 14f, true, t.fg); nt.setText(m.isIndex() ? m.file() : m.name()); nt.setSingleLine(true); nt.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(nt, new LinearLayout.LayoutParams(WC, WC));
                if (m.isIndex()) top.addView(new PageShellKit.StatusPill(ctx, t, "neutral", NativeTheme.t("索引"), false), llp(WC, WC, t.dp(6), 0, 0, 0));
                col.addView(top, new LinearLayout.LayoutParams(MP, WC));
                col.addView(subTv(ctx, t, joinMeta(m.isIndex() ? "" : m.file(), ProjectModels.formatSize(m.size()), formatRelTime(m.mtime()))), llp(MP, WC, 0, t.dp(2), 0, 0));
                row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
                ImageView ch = iv(ctx); ThemeIcons.applyTo(ch, "ic_chev_right", t.tokens.fg3Decor);
                row.addView(ch, llp(t.dp(16), t.dp(16), t.dp(8), 0, 0, 0));
                row.setOnClickListener(v -> openFile[0].accept(m.file())); card.addRow(row);
            }
            b.addView(card, new LinearLayout.LayoutParams(MP, WC));
            if (b.getParent() instanceof ScrollView sv) sv.scrollTo(0, 0);
        };
        Runnable loadList = () -> {
            final int q = ++seq[0]; dlg.setTitle(NativeTheme.t("记忆")); LinearLayout b = dlg.body(); b.removeAllViews();
            setFoot.accept(null, null); b.addView(noticeTv(ctx, t, NativeTheme.t("加载中…")));
            loader.loadList(files -> { if (!dismissed[0] && q == seq[0]) { cached[0] = files == null ? List.of() : files; showList[0].run(); } },
                err -> { if (!dismissed[0] && q == seq[0]) { b.removeAllViews(); b.addView(new PageShellKit.BannerView(ctx, t, "err", err == null ? "?" : err)); } });
        };
        Runnable goBack = () -> { seq[0]++; if (cached[0] != null) showList[0].run(); else loadList.run(); };
        openFile[0] = file -> {
            final int q = ++seq[0]; curText[0] = ""; dlg.setTitle(file); LinearLayout b = dlg.body(); b.removeAllViews();
            setFoot.accept(goBack, null); b.addView(noticeTv(ctx, t, NativeTheme.t("加载中…")));
            loader.loadFile(file, ct -> {
                if (dismissed[0] || q != seq[0] || ct == null) return;
                curText[0] = ct.text(); dlg.setTitle(ct.isIndex() ? ct.file() : ct.name()); b.removeAllViews();
                b.addView(subTv(ctx, t, joinMeta(NativeTheme.t("只读"), ct.file(), ProjectModels.formatSize(ct.size()), formatRelTime(ct.mtime()))), llp(MP, WC, 0, 0, 0, t.dp(10)));
                if (curText[0].trim().isEmpty()) b.addView(noticeTv(ctx, t, NativeTheme.t("（空）")));
                else { LinearLayout md = new LinearLayout(ctx); md.setOrientation(LinearLayout.VERTICAL); NativeMarkdownListHelper.renderInto(ctx, t, md, curText[0], null, null); b.addView(md, new LinearLayout.LayoutParams(MP, WC)); }
                setFoot.accept(goBack, () -> { if (onCopy != null) onCopy.accept(curText[0]); });
                if (b.getParent() instanceof ScrollView sv) sv.scrollTo(0, 0);
            }, err -> { if (!dismissed[0] && q == seq[0]) { b.removeAllViews(); b.addView(new PageShellKit.BannerView(ctx, t, "err", err == null ? "?" : err)); } });
        };
        loadList.run();
        return new DialogHandle(dlg, () -> { dismissed[0] = true; seq[0]++; });
    }

    static PopupWindow showPopupMenu(View anchor, NativeTheme t, List<MenuSpec> items) {
        if (anchor == null || !anchor.isAttachedToWindow() || items == null || items.isEmpty()) return null;
        Context c = anchor.getContext(); LinearLayout card = makePopupCard(c, t); PopupWindow pop = createPopup(c, t, card, 236);
        for (MenuSpec ms : items) {
            LinearLayout row = clickable(hBox(c)); row.setPadding(t.dp(10), t.dp(9), t.dp(10), t.dp(9));
            ImageView ic = iv(c); ThemeIcons.applyTo(ic, ms.icon(), ms.danger() ? t.errColor : t.fgSub);
            row.addView(ic, llp(t.dp(17), t.dp(17), 0, 0, t.dp(10), 0));
            TextView lbl = tv(c, t, 13.5f, false, ms.danger() ? t.errColor : t.fg); lbl.setText(ms.label()); lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f)); row.setOnClickListener(v -> { pop.dismiss(); ms.action().run(); }); card.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
        positionPopup(anchor, t, pop, card, 236); return pop;
    }

    static PopupWindow showPickerPopup(View anchor, NativeTheme t, List<PickOption> options, String selected, Consumer<String> onPick) {
        if (anchor == null || !anchor.isAttachedToWindow() || options == null || options.isEmpty()) return null;
        Context c = anchor.getContext(); LinearLayout outer = makePopupCard(c, t);
        ScrollView sv = new ScrollView(c); sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(c); list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(MP, WC)); outer.addView(sv, new LinearLayout.LayoutParams(MP, WC));
        PopupWindow pop = createPopup(c, t, outer, 260); String sel = selected == null ? "" : selected;
        for (PickOption opt : options) {
            boolean on = sel.equals(opt.value()); LinearLayout row = clickable(hBox(c)); row.setPadding(t.dp(10), t.dp(9), t.dp(10), t.dp(9));
            TextView lbl = tv(c, t, 13.5f, on, on ? t.accent : t.fg); lbl.setText(opt.label()); lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            if (on) { ImageView ck = iv(c); ThemeIcons.applyTo(ck, "ic_check", t.accent); row.addView(ck, llp(t.dp(15), t.dp(15), t.dp(8), 0, 0, 0)); }
            row.setOnClickListener(v -> { pop.dismiss(); onPick.accept(opt.value()); }); list.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
        positionPopup(anchor, t, pop, outer, 260); return pop;
    }

    static LinearLayout twoLineRow(Context ctx, NativeTheme t, String icon, int iconTint, String title, boolean bold, String sub, View trailing) {
        LinearLayout row = hBox(ctx); row.setPadding(0, t.dp(10), 0, t.dp(10));
        if (icon != null) { ImageView ic = iv(ctx); ThemeIcons.applyTo(ic, icon, iconTint); row.addView(ic, llp(t.dp(15), t.dp(15), 0, 0, t.dp(8), 0)); }
        LinearLayout col = new LinearLayout(ctx); col.setOrientation(LinearLayout.VERTICAL);
        TextView tt = tv(ctx, t, 14f, bold, t.fg); tt.setText(title); tt.setSingleLine(true); tt.setEllipsize(TextUtils.TruncateAt.END); col.addView(tt);
        if (sub != null && !sub.isEmpty()) col.addView(subTv(ctx, t, sub), llp(MP, WC, 0, t.dp(2), 0, 0));
        row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        if (trailing != null) row.addView(trailing, llp(WC, WC, t.dp(8), 0, 0, 0));
        return row;
    }

    static View makeDropdownRow(Context ctx, NativeTheme t, String label, String value, View.OnClickListener onClick) {
        LinearLayout row = hBox(ctx); row.setPadding(0, t.dp(10), 0, t.dp(10));
        TextView lbl = tv(ctx, t, 14f, true, t.fg); lbl.setText(label); row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
        LinearLayout pill = clickable(hBox(ctx)); pill.setPadding(t.dp(10), t.dp(6), t.dp(8), t.dp(6));
        GradientDrawable bg = new GradientDrawable(); SkinRules r = t.tokens.rules;
        bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(8f)));
        bg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? t.fg : t.border); pill.setBackground(bg);
        TextView val = tv(ctx, t, 13f, false, t.fg); val.setText(value); val.setSingleLine(true); val.setEllipsize(TextUtils.TruncateAt.END); val.setMaxWidth(t.dp(180));
        pill.addView(val, new LinearLayout.LayoutParams(WC, WC));
        ImageView ch = iv(ctx); ThemeIcons.applyTo(ch, "ic_chev_down", t.tokens.fg3Decor);
        pill.addView(ch, llp(t.dp(14), t.dp(14), t.dp(6), 0, 0, 0));
        if (onClick == null) { pill.setEnabled(false); pill.setClickable(false); pill.setFocusable(false); pill.setAlpha(0.5f); } else pill.setOnClickListener(onClick);
        row.addView(pill, llp(WC, WC, t.dp(8), 0, 0, 0)); return row;
    }

    static EditText styledEditText(Context ctx, NativeTheme t, String hint, boolean mono, boolean multiLine) {
        EditText et = new EditText(ctx); et.setIncludeFontPadding(false); et.setSingleLine(!multiLine);
        if (multiLine) et.setGravity(Gravity.TOP | Gravity.START);
        et.setHint(hint == null ? "" : hint); et.setTextColor(t.fg); et.setHintTextColor(t.tokens.fg3Decor);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(mono ? 13f : 14.5f)); et.setTypeface(mono ? t.monoTypeface : t.uiTypeface);
        et.setPadding(t.dp(11), t.dp(9), t.dp(11), t.dp(9));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark));
        bg.setCornerRadius(t.dpF(t.tokens.rules.cornerOrZeroDp(10f)));
        bg.setStroke(t.borderPx(t.tokens.rules.isHardEdge() ? 1.5f : 1f), t.tokens.rules.isHardEdge() ? t.fg : t.border);
        et.setBackground(bg); FormControlsKit.applyAccentCursor(et, t); return et;
    }

    static void watchText(EditText et, Consumer<String> onChange) {
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { onChange.accept(s == null ? "" : s.toString()); }
        });
    }

    static String formatRelTime(long ms) {
        if (ms <= 0L) return "";
        long d = Math.max(0L, System.currentTimeMillis() - ms);
        if (d < 60_000L) return NativeTheme.t("刚刚");
        if (d < 3_600_000L) return NativeTheme.f("{0} 分钟前", d / 60_000L);
        if (d < 86_400_000L) return NativeTheme.f("{0} 小时前", d / 3_600_000L);
        if (d < 2_592_000_000L) return NativeTheme.f("{0} 天前", d / 86_400_000L);
        return DateFormat.getDateInstance(DateFormat.SHORT, appLocale()).format(new Date(ms));
    }

    static String formatFreqText(ProjectModels.SchedFreq f) {
        if (f == null) return ""; String tm = f.time();
        return switch (f.kind()) {
            case "daily" -> NativeTheme.f("每天 {0}", tm);
            case "weekly" -> {
                List<Integer> ds = new ArrayList<>(f.days()); Collections.sort(ds);
                if (ds.size() == 7) yield NativeTheme.f("每天 {0}", tm);
                if (ds.equals(List.of(1, 2, 3, 4, 5))) yield NativeTheme.f("工作日 {0}", tm);
                Locale loc = appLocale(); String[] wds = DateFormatSymbols.getInstance(loc).getShortWeekdays();
                List<String> ns = new ArrayList<>(ds.size());
                for (int d : ds) { int i = (d % 7) + 1; String s = i >= 1 && i < wds.length ? wds[i] : String.valueOf(d); ns.add("zh".equals(loc.getLanguage()) ? s.replaceFirst("^(周|週|星期)", "") : s); }
                yield NativeTheme.f("每周{0} {1}", String.join(("zh".equals(loc.getLanguage()) || "ja".equals(loc.getLanguage())) ? "、" : ", ", ns), tm);
            }
            case "monthly" -> "last".equals(f.day()) ? NativeTheme.f("每月最后一天 {0}", tm) : NativeTheme.f("每月 {0} 号 {1}", f.day().isEmpty() ? "1" : f.day(), tm);
            case "every" -> NativeTheme.f("每隔 {0} 小时（{1}–{2}）", f.hours(), f.from(), f.to());
            case "once" -> NativeTheme.f("仅一次 · {0} {1}", f.date(), tm);
            case "cron" -> "cron " + f.cron(); default -> "";
        };
    }

    static TextView tv(Context c, NativeTheme t, float sp, boolean bold, int col) { TextView v = new TextView(c); v.setIncludeFontPadding(false); v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); v.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); v.setTextColor(col); return v; }
    static ImageView iv(Context c) { ImageView v = new ImageView(c); v.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return v; }
    static LinearLayout hBox(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    static <V extends View> V clickable(V v) { v.setClickable(true); v.setFocusable(true); v.setStateListAnimator(null); return v; }
    static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    static Locale appLocale() { String l = NativeHostBridge.lang(); return (l == null || l.trim().isEmpty()) ? Locale.getDefault() : Locale.forLanguageTag(l.trim().replace('_', '-')); }
    static TextView noticeTv(Context ctx, NativeTheme t, String text) { TextView v = tv(ctx, t, 12.5f, false, t.fgMuted); v.setText(text); v.setPadding(0, t.dp(10), 0, t.dp(10)); return v; }
    static ImageView iconBtn(Context ctx, NativeTheme t, String icon, String desc, int tint, int szDp, int padDp, View.OnClickListener fn) {
        ImageView iv = clickable(iv(ctx)); iv.setContentDescription(desc); int p = t.dp(padDp); iv.setPadding(p, p, p, p); ThemeIcons.applyTo(iv, icon, tint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(t.dp(szDp), t.dp(szDp))); iv.setOnClickListener(fn); return iv;
    }

    private static TextView fieldLabel(Context ctx, NativeTheme t, String text, boolean topGap) { TextView l = tv(ctx, t, 13f, true, t.fgSub); l.setText(text); l.setLayoutParams(llp(MP, WC, 0, t.dp(topGap ? 14 : 2), 0, t.dp(5))); return l; }
    private static TextView subTv(Context ctx, NativeTheme t, String text) { TextView v = tv(ctx, t, 12f, false, t.fgMuted); v.setText(text); return v; }
    private static String textOf(EditText et) { return et.getText() == null ? "" : et.getText().toString(); }
    private static String joinMeta(String... parts) { List<String> o = new ArrayList<>(); for (String p : parts) if (p != null && !p.isEmpty()) o.add(p); return String.join(" · ", o); }

    private static HorizontalScrollView buildColorChipsRow(Context ctx, NativeTheme t, List<String> palette, String[] chosen) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx); hsv.setHorizontalScrollBarEnabled(false); hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout row = hBox(ctx); hsv.addView(row, new ViewGroup.LayoutParams(WC, WC));
        List<FrameLayout> chips = new ArrayList<>(palette.size()); List<ImageView> checks = new ArrayList<>(palette.size());
        Runnable sync = () -> { for (int i = 0; i < palette.size(); i++) { boolean on = palette.get(i).equalsIgnoreCase(chosen[0]); checks.get(i).setVisibility(on ? View.VISIBLE : View.GONE); if (chips.get(i).getBackground() instanceof GradientDrawable gd) gd.setStroke(on ? t.borderPx(2f) : 0, t.fg); } };
        for (String hex : palette) {
            FrameLayout chip = clickable(new FrameLayout(ctx)); GradientDrawable bg = new GradientDrawable();
            bg.setShape(t.tokens.rules.isHardEdge() ? GradientDrawable.RECTANGLE : GradientDrawable.OVAL);
            bg.setColor(ProjectModels.parseHexColor(hex, t.accent)); chip.setBackground(bg);
            ImageView ck = iv(ctx); ThemeIcons.applyTo(ck, "ic_check", 0xFFFFFFFF); chip.addView(ck, new FrameLayout.LayoutParams(t.dp(14), t.dp(14), Gravity.CENTER));
            chip.setOnClickListener(v -> { chosen[0] = hex; sync.run(); }); row.addView(chip, llp(t.dp(28), t.dp(28), chips.isEmpty() ? 0 : t.dp(8), 0, 0, 0));
            chips.add(chip); checks.add(ck);
        }
        sync.run(); return hsv;
    }

    private static final class RadioCardRef {
        final String key; final LinearLayout box; final GradientDrawable bg = new GradientDrawable(), dotBg = new GradientDrawable();
        RadioCardRef(String key, LinearLayout box) { this.key = key; this.box = box; }
        void setChecked(boolean on, NativeTheme t) {
            SkinRules r = t.tokens.rules;
            bg.setColor(on ? ThemeTokens.withAlpha(t.accent, t.dark ? 0x26 : 0x16) : SkinPageMetrics.panelBgColor(t.tokens, t.dark));
            bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(12f))); bg.setStroke(t.borderPx(on || r.isHardEdge() ? 1.5f : 1f), on ? t.accent : (r.isHardEdge() ? t.fg : t.border));
            dotBg.setShape(GradientDrawable.OVAL); dotBg.setColor(0); dotBg.setStroke(t.borderPx(on ? 5f : 2f), on ? t.accent : t.tokens.fg3Decor);
        }
    }
    private static RadioCardRef addRadioCard(Context ctx, NativeTheme t, LinearLayout parent, String key, String title, View desc, boolean on) {
        LinearLayout box = clickable(new LinearLayout(ctx)); box.setOrientation(LinearLayout.HORIZONTAL); box.setGravity(Gravity.TOP); box.setPadding(t.dp(10), t.dp(9), t.dp(12), t.dp(9));
        View dot = new View(ctx); RadioCardRef ref = new RadioCardRef(key, box); box.setBackground(ref.bg); dot.setBackground(ref.dotBg);
        box.addView(dot, llp(t.dp(16), t.dp(16), 0, t.dp(2), t.dp(10), 0));
        LinearLayout col = new LinearLayout(ctx); col.setOrientation(LinearLayout.VERTICAL);
        TextView tt = tv(ctx, t, 14f, true, t.fg); tt.setText(title); col.addView(tt, new LinearLayout.LayoutParams(MP, WC));
        if (desc != null) col.addView(desc, llp(MP, WC, 0, t.dp(2), 0, 0));
        box.addView(col, new LinearLayout.LayoutParams(0, WC, 1f)); ref.setChecked(on, t);
        parent.addView(box, llp(MP, WC, 0, parent.getChildCount() > 0 ? t.dp(6) : 0, 0, 0)); return ref;
    }
    private static LinearLayout makePopupCard(Context c, NativeTheme t) {
        SkinRules r = t.tokens.rules; LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(t.dp(6), t.dp(6), t.dp(6), t.dp(6));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.panelBgColor(t.tokens, t.dark));
        bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(12f))); bg.setStroke(t.borderPx(r.dialogStrokeDp(1f)), r.strokeColor(t.border, t.tokens)); card.setBackground(bg); return card;
    }
    private static PopupWindow createPopup(Context c, NativeTheme t, View content, int maxWDp) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        PopupWindow pop = new PopupWindow(content, Math.min(t.dp(maxWDp), dm.widthPixels - t.dp(16)), WC, true);
        ThemeDialogHelper.preparePopupWindow(pop, c, null, 0f); return pop;
    }
    private static void positionPopup(View anchor, NativeTheme t, PopupWindow pop, View content, int maxWDp) {
        DisplayMetrics dm = anchor.getContext().getResources().getDisplayMetrics();
        int popW = Math.min(t.dp(maxWDp), dm.widthPixels - t.dp(16)), maxH = Math.min(t.dp(360), dm.heightPixels - t.dp(32));
        content.measure(View.MeasureSpec.makeMeasureSpec(popW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int h = Math.min(maxH, content.getMeasuredHeight()); pop.setHeight(h);
        int[] loc = new int[2]; anchor.getLocationInWindow(loc);
        int x = Math.max(t.dp(8), Math.min(loc[0] + anchor.getWidth() - popW, dm.widthPixels - popW - t.dp(8)));
        int y = loc[1] + anchor.getHeight() + t.dp(2);
        if (y + h > dm.heightPixels - t.dp(8)) y = Math.max(t.dp(8), loc[1] - h - t.dp(2));
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }
}
