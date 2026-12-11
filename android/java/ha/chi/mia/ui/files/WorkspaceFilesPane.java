package ha.chi.mia.ui.files;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.CodeBlockView;

import java.util.List;
import java.util.function.Consumer;

/** 原生文件浏览器（1:1 对齐主力 #files：× / 面包屑 / ↑新建文件新建目录Git刷新 + 过滤/隐藏项/多选/选文件/PDF + 卡片列表 + 底部插入栏）。 */
final class WorkspaceFilesPane extends LinearLayout {
    interface Actions {
        void browse();
        void reload();
        void close();
        void up();
        void code();
        void diff();
        void root(String path);
        default void filter(String query) {}
        default void insertCurrentPath() {}
        default void editCurrentFile() {}
        default void shareCurrentFile() {}
        default void toggleHidden() {}
        default void toggleMulti() {}
        default void pickSystemFile() {}
        default void newFile() {}
        default void newFolder() {}
        default void openGit() {}
        default void openPdfToolbox() {}
        default void openSelected() {}
        default void shareSelected() {}
        default void openSelectedMenu() {}
        default void renameSelected() {}
        default void clearSelection() {}
        default void insertSelected() {}
        default void deletePicked() {}
    }

    private final LinearLayout toolbar, docBox, tabs;
    private final WorkspaceFilesChromeHelper chrome;
    private final TextView title, previewPath, treeStatus, docStatus, codeTab, diffTab, refBtn, editBtn, shareBtn;
    private final ImageView close, back, up, newFile, mkdir, git, refresh;
    private final WorkspaceFileListView list;
    private final View footDivider;
    private final ScrollView preview;
    private CodeBlockView code;
    private NativeTheme theme;
    private WorkspaceFiles.Document document;
    private boolean previewMode, expanded;
    private int scrollX;
    private final Actions actions;

    WorkspaceFilesPane(Context context, NativeTheme theme, Actions actions,
                       Consumer<WorkspaceFileListView.RowItem> onRow,
                       Consumer<WorkspaceFileListView.RowItem> onLongPress) {
        super(context);
        this.theme = theme;
        this.actions = actions;
        setOrientation(VERTICAL);
        setClickable(true);
        setFocusableInTouchMode(true);

        toolbar = new LinearLayout(context);
        toolbar.setOrientation(HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(theme.dp(10), theme.dp(4), theme.dp(10), theme.dp(6));
        toolbar.setMinimumHeight(theme.dp(44));
        addView(toolbar, matchWrap());

        chrome = new WorkspaceFilesChromeHelper(context, theme, actions);
        close = icon("ic_close", "关闭", actions::close);
        back = icon("ic_chev_down", "返回文件列表", actions::browse);
        LayoutParams crumbLp = new LayoutParams(0, theme.dp(34), 1f);
        crumbLp.setMarginStart(theme.dp(4));
        crumbLp.setMarginEnd(theme.dp(4));
        toolbar.addView(chrome.crumbsScroll, crumbLp);

        title = text(14.5f, theme.fg);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams titleLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginStart(theme.dp(6));
        titleLp.setMarginEnd(theme.dp(6));
        toolbar.addView(title, titleLp);

        up = icon("ic_arrow_up", "上级目录", actions::up);
        newFile = icon("ic_file_plus", "新建文件", actions::newFile);
        mkdir = icon("ic_folder_plus", "新建文件夹", actions::newFolder);
        git = icon("ic_git_branch", "版本（git）", actions::openGit);
        refresh = icon("ic_refresh", "刷新", actions::reload);

        addView(chrome.toolsWrap, matchWrap());
        addView(chrome.rootsScroll, matchWrap());

        LayoutParams prevCardLp = matchWrap();
        prevCardLp.setMargins(theme.dp(10), 0, theme.dp(10), theme.dp(8));
        addView(chrome.previewCard, prevCardLp);

        treeStatus = text(12f, theme.fgSub);
        treeStatus.setVisibility(GONE);
        treeStatus.setPadding(theme.dp(12), theme.dp(4), theme.dp(12), theme.dp(6));
        addView(treeStatus, matchWrap());

        list = new WorkspaceFileListView(context, theme, onRow, onLongPress);
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        footDivider = new View(context);
        addView(footDivider, new LayoutParams(LayoutParams.MATCH_PARENT, theme.borderPx(1f)));
        addView(chrome.footer, matchWrap());

        previewPath = text(11.5f, theme.fgSub);
        previewPath.setSingleLine();
        previewPath.setEllipsize(TextUtils.TruncateAt.START);
        previewPath.setPadding(theme.dp(12), 0, theme.dp(12), theme.dp(4));
        addView(previewPath, matchWrap());

        tabs = new LinearLayout(context);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(theme.dp(12), theme.dp(4), theme.dp(12), theme.dp(4));
        codeTab = tab("代码", actions::code);
        diffTab = tab("改动", actions::diff);
        tabs.addView(new View(context), new LayoutParams(0, 1, 1f));
        refBtn = tab("@引用", actions::insertCurrentPath);
        editBtn = tab("编辑", actions::editCurrentFile);
        shareBtn = tab("分享", actions::shareCurrentFile);
        int compactPad = theme.dp(9);
        for (TextView b : new TextView[] { refBtn, editBtn, shareBtn }) b.setPadding(compactPad, 0, compactPad, 0);
        addView(tabs, matchWrap());

        preview = new ScrollView(context);
        preview.setOverScrollMode(View.OVER_SCROLL_NEVER);
        preview.setFillViewport(true);
        preview.setVerticalScrollBarEnabled(true);
        docBox = new LinearLayout(context);
        docBox.setOrientation(VERTICAL);
        docBox.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(16));
        preview.addView(docBox, new ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        docStatus = text(12f, theme.fgSub);
        docStatus.setPadding(theme.dp(4), theme.dp(4), theme.dp(4), theme.dp(9));
        docBox.addView(docStatus, matchWrap());
        addView(preview, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        setPreviewMode(false);
        applyTheme(theme);
    }

    private ImageView icon(String glyph, String description, Runnable action) {
        ImageView view = new ImageView(getContext());
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = theme.dp(7);
        view.setPadding(pad, pad, pad, pad);
        view.setContentDescription(NativeTheme.t(description));
        view.setTooltipText(NativeTheme.t(description));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        view.setTag(glyph);
        toolbar.addView(view, new LayoutParams(theme.dp(32), theme.dp(34)));
        return view;
    }

    private TextView text(float sp, int color) {
        TextView view = new TextView(getContext());
        view.setIncludeFontPadding(false);
        view.setTextColor(color);
        view.setTypeface(theme.uiTypeface);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        return view;
    }

    private TextView tab(String key, Runnable action) {
        TextView view = text(13f, theme.fg);
        view.setText(NativeTheme.t(key));
        view.setGravity(Gravity.CENTER);
        view.setPadding(theme.dp(12), 0, theme.dp(12), 0);
        view.setMinimumHeight(theme.dp(36));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(theme.dp(4));
        tabs.addView(view, lp);
        return view;
    }

    void setInsets(int left, int top, int right, int bottom) {
        if (getPaddingLeft() != left || getPaddingTop() != top || getPaddingRight() != right || getPaddingBottom() != bottom) {
            setPadding(left, top, right, bottom);
        }
    }

    void applyTheme(NativeTheme next) {
        theme = next;
        setBackgroundColor(theme.bg);
        footDivider.setBackgroundColor(theme.tokens.border);
        for (ImageView icon : new ImageView[] { close, back, up, newFile, mkdir, git, refresh }) {
            ThemeIcons.applyTo(icon, (String) icon.getTag(), theme.fgSub);
            icon.setBackground(ripple(theme, 8, 0));
        }
        back.setRotation(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -90f : 90f);
        title.setTextColor(theme.fg);
        title.setTypeface(theme.uiBoldTypeface);
        for (TextView view : new TextView[] { previewPath, treeStatus, docStatus }) {
            view.setTextColor(theme.fgSub);
            view.setTypeface(theme.uiTypeface);
        }
        for (TextView b : new TextView[] { refBtn, editBtn, shareBtn }) {
            b.setTextColor(theme.fgSub);
            b.setTypeface(theme.uiTypeface);
            b.setBackground(ripple(theme, 8, 0));
        }
        syncTabStyle();
        chrome.applyTheme(theme);
        list.applyTheme(theme);
        if (code != null && document != null) bindCode();
    }

    private void syncTabStyle() {
        for (TextView tab : new TextView[] { codeTab, diffTab }) {
            boolean selected = tab.isSelected();
            tab.setTextColor(selected ? theme.accent : theme.fgSub);
            tab.setTypeface(selected ? theme.uiBoldTypeface : theme.uiTypeface);
            tab.setBackground(ripple(theme, 8, selected ? theme.tokens.navActiveBg : 0));
        }
    }

    void setDirectoryView(String folder, boolean canUp, boolean truncated, List<String> roots,
                          List<WorkspaceFileListView.RowItem> items, String status,
                          WorkspaceFileTree.Row selected, boolean multi, int pickedCount) {
        if (!previewMode) {
            chrome.renderCrumbs(folder, actions::root);
            chrome.renderRoots(roots, actions::root);
            chrome.updateSelectionBar(items.size(), folder, truncated, selected, multi, pickedCount);
        }
        up.setEnabled(canUp);
        up.setAlpha(canUp ? 1f : 0.36f);
        treeStatus.setText(status);
        treeStatus.setVisibility(!previewMode && !status.isEmpty() ? VISIBLE : GONE);
        list.submit(items);
    }

    void scrollTreeToTop() { list.toTop(); }
    void setShowHidden(boolean value) { chrome.setHiddenChecked(value); }
    void clearFilter() { chrome.clearFilter(); }
    boolean dismissLocations() { return false; }

    void showTree(String folder) {
        setPreviewMode(false);
        chrome.renderCrumbs(folder, actions::root);
        clearDocument();
    }

    void showPreview(String file, boolean diff, WorkspaceFiles.Document next, String status) {
        setPreviewMode(true);
        title.setText(WorkspaceFiles.name(file));
        previewPath.setText(file);
        codeTab.setSelected(!diff);
        diffTab.setSelected(diff);
        syncTabStyle();
        docStatus.setText(status);
        docStatus.setVisibility(status.isEmpty() ? GONE : VISIBLE);
        if (next == null || next.block().code().isEmpty()) {
            clearDocument();
            return;
        }
        if (document == null || !next.block().blockId().equals(document.block().blockId())) {
            scrollX = 0;
            expanded = true;
            preview.scrollTo(0, 0);
        }
        document = next;
        if (code == null) {
            code = new CodeBlockView(getContext(), theme);
            docBox.addView(code, matchWrap());
        }
        bindCode();
    }

    private void bindCode() {
        code.bind(document.block(), theme, scrollX, expanded, x -> scrollX = x,
            next -> expanded = next, null, null);
    }

    private void clearDocument() {
        if (code != null) docBox.removeView(code);
        code = null;
        document = null;
    }

    private void setPreviewMode(boolean value) {
        previewMode = value;
        close.setVisibility(value ? GONE : VISIBLE);
        back.setVisibility(value ? VISIBLE : GONE);
        chrome.crumbsScroll.setVisibility(value ? GONE : VISIBLE);
        title.setVisibility(value ? VISIBLE : GONE);
        up.setVisibility(value ? GONE : VISIBLE);
        newFile.setVisibility(value ? GONE : VISIBLE);
        mkdir.setVisibility(value ? GONE : VISIBLE);
        git.setVisibility(value ? GONE : VISIBLE);
        chrome.toolsWrap.setVisibility(value ? GONE : VISIBLE);
        chrome.rootsScroll.setVisibility(value ? GONE : (chrome.rootsBox.getChildCount() > 0 ? VISIBLE : GONE));
        if (value) chrome.previewCard.setVisibility(GONE);
        treeStatus.setVisibility(!value && treeStatus.length() > 0 ? VISIBLE : GONE);
        list.setVisibility(value ? GONE : VISIBLE);
        footDivider.setVisibility(value ? GONE : VISIBLE);
        chrome.footer.setVisibility(value ? GONE : VISIBLE);
        previewPath.setVisibility(value ? VISIBLE : GONE);
        tabs.setVisibility(value ? VISIBLE : GONE);
        preview.setVisibility(value ? VISIBLE : GONE);
    }

    static LayoutParams matchWrap() { return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT); }

    static RippleDrawable ripple(NativeTheme theme, int radiusDp, int baseColor) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xffffffff);
        mask.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(radiusDp)));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(baseColor);
        fill.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(radiusDp)));
        return new RippleDrawable(ColorStateList.valueOf(ThemeTokens.withAlpha(theme.fg, 22)), fill, mask);
    }
}
