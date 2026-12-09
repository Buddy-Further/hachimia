package ha.chi.mia.ui.files;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.CodeBlockView;

import java.util.ArrayList;
import java.util.List;

/** 原生文件栏。只有文件名/只读文本，主视图不会创建浏览器或执行文件内容。 */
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
        default void toggleHidden() {}
        default void newFile() {}
        default void newFolder() {}
        default void openGit() {}
        default void openPdfToolbox() {}
        default void openArchives() {}
    }

    private final LinearLayout toolbar, info, docBox, tabs;
    private final TextView title, path, treeStatus, docStatus, codeTab, diffTab, refBtn, editBtn;
    private final EditText filterInput;
    private final ImageView back, refresh, close, locations, up, more;
    private final WorkspaceFileListView tree;
    private final View divider;
    private final ScrollView preview;
    private CodeBlockView code;
    private NativeTheme theme;
    private PopupWindow locationsPopup, toolsPopup;
    private WorkspaceFiles.Document document;
    private boolean previewMode, expanded, showHidden, suppressFilter;
    private int scrollX;
    private String cwd = "";
    private List<String> roots = List.of();

    WorkspaceFilesPane(Context context, NativeTheme theme, Actions actions,
                       java.util.function.Consumer<WorkspaceFileTree.Row> onRow,
                       java.util.function.Consumer<WorkspaceFileTree.Row> onFolder) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setClickable(true);
        setFocusableInTouchMode(true);
        toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(theme.dp(10), 0, theme.dp(6), 0);
        toolbar.setMinimumHeight(theme.dp(44));
        addView(toolbar, matchWrap());
        back = icon("ic_chev_down", "返回文件树", actions::browse);
        title = text(15, theme.fg);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        toolbar.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        locations = icon("ic_folder", "工作目录", () -> showLocations(actions));
        up = icon("ic_chev_up", "上一级目录", actions::up);
        refresh = icon("ic_refresh", "重新加载", actions::reload);
        more = icon("ic_more_horiz", "更多操作", () -> showTools(actions));
        close = icon("ic_close", "关闭", actions::close);
        divider = new View(context);
        addView(divider, new LayoutParams(LayoutParams.MATCH_PARENT, theme.borderPx(1f)));

        info = new LinearLayout(context);
        info.setOrientation(VERTICAL);
        info.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(5));
        addView(info, matchWrap());
        path = text(11.5f, theme.fgSub);
        path.setSingleLine();
        path.setEllipsize(TextUtils.TruncateAt.START);
        info.addView(path, matchWrap());
        filterInput = new EditText(context);
        filterInput.setSingleLine(true);
        filterInput.setIncludeFontPadding(false);
        filterInput.setHint(NativeTheme.t("过滤当前目录…"));
        filterInput.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (!suppressFilter) actions.filter(s == null ? "" : s.toString());
            }
        });
        LayoutParams flp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        flp.topMargin = theme.dp(6);
        info.addView(filterInput, flp);
        treeStatus = text(12f, theme.fgSub);
        treeStatus.setVisibility(GONE);
        treeStatus.setPadding(0, theme.dp(6), 0, theme.dp(4));
        info.addView(treeStatus, matchWrap());

        tree = new WorkspaceFileListView(context, theme, onRow, onFolder);
        addView(tree, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        tabs = new LinearLayout(context);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(theme.dp(12), theme.dp(5), theme.dp(12), theme.dp(5));
        codeTab = tab("代码", actions::code);
        diffTab = tab("改动", actions::diff);
        View tabSpacer = new View(context);
        tabs.addView(tabSpacer, new LayoutParams(0, 1, 1f));
        refBtn = tab("@引用", actions::insertCurrentPath);
        editBtn = tab("编辑", actions::editCurrentFile);
        addView(tabs, matchWrap());

        preview = new ScrollView(context);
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
        view.setPadding(theme.dp(10), theme.dp(10), theme.dp(10), theme.dp(10));
        view.setContentDescription(NativeTheme.t(description));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        view.setTag(glyph);
        toolbar.addView(view, new LayoutParams(theme.dp(38), theme.dp(40)));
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
        view.setPadding(theme.dp(14), 0, theme.dp(14), 0);
        view.setMinimumHeight(theme.dp(40));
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
        divider.setBackgroundColor(theme.divider);
        for (ImageView icon : new ImageView[] { back, refresh, close, locations, up, more }) {
            ThemeIcons.applyTo(icon, (String) icon.getTag(), theme.fgSub);
            icon.setBackground(ripple(theme, 9, 0));
        }
        back.setRotation(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -90f : 90f);
        title.setTextColor(theme.fg);
        title.setTypeface(theme.uiBoldTypeface);
        for (TextView view : new TextView[] { path, treeStatus, docStatus }) {
            view.setTextColor(theme.fgSub);
            view.setTypeface(theme.uiTypeface);
        }
        filterInput.setTextColor(theme.fg);
        filterInput.setHintTextColor(theme.fgMuted);
        filterInput.setTypeface(theme.uiTypeface);
        GradientDrawable filterBg = new GradientDrawable();
        filterBg.setColor(theme.tokens.bg2);
        filterBg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(8f)));
        filterBg.setStroke(theme.borderPx(1f), theme.tokens.border);
        filterInput.setBackground(filterBg);
        for (TextView b : new TextView[] { refBtn, editBtn }) {
            b.setTextColor(theme.fgSub);
            b.setTypeface(theme.uiTypeface);
            b.setBackground(ripple(theme, 9, 0));
        }
        syncTabStyle();
        tree.applyTheme(theme);
        if (code != null && document != null) bindCode();
    }

    private void syncTabStyle() {
        for (TextView tab : new TextView[] { codeTab, diffTab }) {
            boolean selected = tab.isSelected();
            tab.setTextColor(selected ? theme.accent : theme.fgSub);
            tab.setTypeface(selected ? theme.uiBoldTypeface : theme.uiTypeface);
            tab.setBackground(ripple(theme, 9, selected ? theme.tokens.navActiveBg : 0));
        }
    }

    void setTree(String folder, boolean canUp, String workingDir, List<String> shortcuts,
                 List<WorkspaceFileTree.Row> rows, String status) {
        cwd = workingDir;
        roots = shortcuts;
        if (!previewMode) {
            path.setText(folder);
            path.setVisibility(folder.isEmpty() ? GONE : VISIBLE);
        }
        up.setEnabled(canUp);
        up.setAlpha(canUp ? 1f : 0.36f);
        treeStatus.setText(status);
        treeStatus.setVisibility(status.isEmpty() ? GONE : VISIBLE);
        tree.submit(rows);
    }

    void scrollTreeToTop() { tree.toTop(); }

    void showTree(String folder) {
        setPreviewMode(false);
        title.setText(NativeTheme.t("文件"));
        path.setText(folder);
        path.setVisibility(folder.isEmpty() ? GONE : VISIBLE);
        clearDocument();
    }

    void showPreview(String file, boolean diff, WorkspaceFiles.Document next, String status) {
        setPreviewMode(true);
        title.setText(WorkspaceFiles.name(file));
        path.setText(file);
        path.setVisibility(VISIBLE);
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
        // The reused widget supplies line numbers, horizontal scroll, copy, and safe layout caps.
        code.bind(document.block(), theme, scrollX, expanded, x -> scrollX = x,
            next -> expanded = next, null, null);
    }

    private void clearDocument() {
        if (code != null) docBox.removeView(code);
        code = null;
        document = null;
    }

    void setShowHidden(boolean value) { showHidden = value; }

    void clearFilter() {
        suppressFilter = true;
        try {
            if (filterInput.length() > 0) filterInput.setText("");
        } finally {
            suppressFilter = false;
        }
    }

    private void setPreviewMode(boolean value) {
        previewMode = value;
        back.setVisibility(value ? VISIBLE : GONE);
        up.setVisibility(value ? GONE : VISIBLE);
        locations.setVisibility(value ? GONE : VISIBLE);
        more.setVisibility(value ? GONE : VISIBLE);
        filterInput.setVisibility(value ? GONE : VISIBLE);
        treeStatus.setVisibility(!value && treeStatus.length() > 0 ? VISIBLE : GONE);
        tree.setVisibility(value ? GONE : VISIBLE);
        tabs.setVisibility(value ? VISIBLE : GONE);
        preview.setVisibility(value ? VISIBLE : GONE);
    }

    boolean dismissLocations() {
        boolean closed = false;
        if (locationsPopup != null) { locationsPopup.dismiss(); closed = true; }
        if (toolsPopup != null) { toolsPopup.dismiss(); closed = true; }
        return closed;
    }

    private void showTools(Actions actions) {
        dismissLocations();
        int maxW = getWidth() - getPaddingLeft() - getPaddingRight();
        PopupWindow pop = WorkspaceFileDialogs.showToolsMenu(getContext(), theme, toolbar, maxW, showHidden,
            new WorkspaceFileDialogs.ToolsMenuActions() {
                @Override public void toggleHidden() { actions.toggleHidden(); }
                @Override public void newFile() { actions.newFile(); }
                @Override public void newFolder() { actions.newFolder(); }
                @Override public void openGit() { actions.openGit(); }
                @Override public void openPdfToolbox() { actions.openPdfToolbox(); }
                @Override public void openArchives() { actions.openArchives(); }
            });
        if (pop != null) {
            toolsPopup = pop;
            pop.setOnDismissListener(() -> { if (toolsPopup == pop) toolsPopup = null; });
        }
    }

    private void showLocations(Actions actions) {
        if (locations.getWindowToken() == null) return;
        dismissLocations();
        LinearLayout menu = new LinearLayout(getContext());
        menu.setOrientation(VERTICAL);
        menu.setPadding(theme.dp(4), theme.dp(4), theme.dp(4), theme.dp(4));
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(theme.tokens.bg2);
        menuBg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(10f)));
        menuBg.setStroke(theme.borderPx(1f), theme.tokens.border);
        menu.setBackground(menuBg);
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(menu);
        List<String> entries = new ArrayList<>();
        entries.add(cwd);
        for (String root : roots) if (!entries.contains(root)) entries.add(root);
        int width = Math.min(getWidth() - getPaddingLeft() - getPaddingRight(), theme.dp(320));
        if (width <= 0) return;
        int height = Math.max(theme.dp(52), Math.min(getHeight() / 2, theme.dp(8 + 44 * entries.size())));
        PopupWindow pop = new PopupWindow(scroll, width, height, true);
        for (int i = 0; i < entries.size(); i++) {
            String dir = entries.get(i);
            TextView item = text(12.5f, theme.fg);
            item.setText(i == 0 ? NativeTheme.t("工作目录") : dir);
            item.setMaxLines(2);
            item.setEllipsize(TextUtils.TruncateAt.START);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(theme.dp(10), 0, theme.dp(10), 0);
            item.setBackground(ripple(theme, 6, 0));
            menu.addView(item, new LayoutParams(LayoutParams.MATCH_PARENT, theme.dp(44)));
            item.setOnClickListener(v -> { pop.dismiss(); actions.root(dir); });
        }
        locationsPopup = pop;
        pop.setOnDismissListener(() -> { if (locationsPopup == pop) locationsPopup = null; });
        ThemeDialogHelper.preparePopupWindow(pop, getContext(), null);
        // Align the popup to the entire pane's trailing edge, not the small shortcut button.
        pop.showAsDropDown(toolbar, 0, 0, Gravity.END);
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
