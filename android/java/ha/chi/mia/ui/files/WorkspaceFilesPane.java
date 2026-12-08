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
    }

    private final LinearLayout toolbar, info, docBox, tabs;
    private final TextView title, path, treeStatus, docStatus, codeTab, diffTab, readOnly;
    private final ImageView back, refresh, close, locations, up;
    private final WorkspaceFileListView tree;
    private final View divider;
    private final ScrollView preview;
    private CodeBlockView code;
    private NativeTheme theme;
    private PopupWindow locationsPopup;
    private WorkspaceFiles.Document document;
    private boolean previewMode, expanded;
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
        readOnly = text(11f, theme.fgMuted);
        readOnly.setText(NativeTheme.t("只读"));
        readOnly.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        tabs.addView(readOnly, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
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
        for (ImageView icon : new ImageView[] { back, refresh, close, locations, up }) {
            ThemeIcons.applyTo(icon, (String) icon.getTag(), theme.fgSub);
            icon.setBackground(ripple(theme, 9, 0));
        }
        back.setRotation(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -90f : 90f);
        title.setTextColor(theme.fg);
        title.setTypeface(theme.uiBoldTypeface);
        for (TextView view : new TextView[] { path, treeStatus, docStatus, readOnly }) {
            view.setTextColor(view == readOnly ? theme.fgMuted : theme.fgSub);
            view.setTypeface(theme.uiTypeface);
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

    private void setPreviewMode(boolean value) {
        previewMode = value;
        back.setVisibility(value ? VISIBLE : GONE);
        up.setVisibility(value ? GONE : VISIBLE);
        locations.setVisibility(value ? GONE : VISIBLE);
        treeStatus.setVisibility(!value && treeStatus.length() > 0 ? VISIBLE : GONE);
        tree.setVisibility(value ? GONE : VISIBLE);
        tabs.setVisibility(value ? VISIBLE : GONE);
        preview.setVisibility(value ? VISIBLE : GONE);
    }

    boolean dismissLocations() {
        if (locationsPopup == null) return false;
        locationsPopup.dismiss();
        return true;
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
