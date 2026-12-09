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
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.List;
import java.util.function.Consumer;

/** 文件栏头部面包屑、过滤控制行、快捷目录 chips、内联选中预览条与底部状态/插入栏（1:1 对齐主力 #files）。 */
final class WorkspaceFilesChromeHelper {
    final HorizontalScrollView crumbsScroll;
    final LinearLayout crumbsRow, toolsWrap, rootsBox, previewCard, footer;
    final ScrollView rootsScroll;
    final LinearLayout searchBox;
    final ImageView searchIcon, searchClear;
    final EditText filterInput;
    final TextView hiddenBox, hiddenLabel, multiBtn, pickBtn, pdfBtn;
    final TextView countLabel, deleteBtn, insertBtn;
    final TextView prevName, prevMeta, prevOpenBtn, prevRenameBtn, prevCloseBtn;

    private final Context ctx;
    private NativeTheme theme;
    private boolean suppressFilter, hiddenChecked, multiActive;

    WorkspaceFilesChromeHelper(Context ctx, NativeTheme theme, WorkspaceFilesPane.Actions actions) {
        this.ctx = ctx;
        this.theme = theme;

        crumbsScroll = new HorizontalScrollView(ctx);
        crumbsScroll.setHorizontalScrollBarEnabled(false);
        crumbsRow = new LinearLayout(ctx);
        crumbsRow.setOrientation(LinearLayout.HORIZONTAL);
        crumbsRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbsScroll.addView(crumbsRow, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        toolsWrap = new LinearLayout(ctx);
        toolsWrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        toolsWrap.addView(row1, matchWrap());

        searchBox = new LinearLayout(ctx);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchIcon = new ImageView(ctx);
        searchIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(theme.dp(15), theme.dp(15));
        silp.setMarginEnd(theme.dp(6));
        searchBox.addView(searchIcon, silp);

        filterInput = new EditText(ctx);
        filterInput.setSingleLine(true);
        filterInput.setBackground(null);
        filterInput.setIncludeFontPadding(false);
        filterInput.setHint(NativeTheme.t("过滤当前目录…"));
        filterInput.setPadding(0, 0, 0, 0);
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                searchClear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (!suppressFilter) actions.filter(q);
            }
        });
        searchBox.addView(filterInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchClear = new ImageView(ctx);
        searchClear.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        searchClear.setContentDescription(NativeTheme.t("清空"));
        searchClear.setVisibility(View.GONE);
        searchClear.setOnClickListener(v -> filterInput.setText(""));
        searchBox.addView(searchClear, new LinearLayout.LayoutParams(theme.dp(24), theme.dp(24)));

        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(0, theme.dp(36), 1f);
        row1.addView(searchBox, sblp);

        LinearLayout hiddenWrap = new LinearLayout(ctx);
        hiddenWrap.setOrientation(LinearLayout.HORIZONTAL);
        hiddenWrap.setGravity(Gravity.CENTER_VERTICAL);
        hiddenWrap.setFocusable(true);
        hiddenBox = label(10.5f);
        hiddenBox.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hblp = new LinearLayout.LayoutParams(theme.dp(15), theme.dp(15));
        hblp.setMarginEnd(theme.dp(5));
        hiddenWrap.addView(hiddenBox, hblp);
        hiddenLabel = label(11.5f);
        hiddenLabel.setText(NativeTheme.t("隐藏项"));
        hiddenWrap.addView(hiddenLabel);
        hiddenWrap.setOnClickListener(v -> actions.toggleHidden());
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(32));
        hlp.setMarginStart(theme.dp(6));
        row1.addView(hiddenWrap, hlp);

        multiBtn = ghostPill("多选", actions::toggleMulti);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(32));
        mlp.setMarginStart(theme.dp(6));
        row1.addView(multiBtn, mlp);

        pickBtn = ghostPill("选文件…", actions::pickSystemFile);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(32));
        plp.setMarginStart(theme.dp(6));
        row1.addView(pickBtn, plp);

        LinearLayout row2 = new LinearLayout(ctx);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2lp = matchWrap();
        r2lp.topMargin = theme.dp(6);
        toolsWrap.addView(row2, r2lp);

        pdfBtn = ghostPill("PDF 工具箱", actions::openPdfToolbox);
        row2.addView(pdfBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(30)));

        rootsScroll = new ScrollView(ctx);
        rootsScroll.setVerticalScrollBarEnabled(false);
        rootsBox = new LinearLayout(ctx);
        rootsBox.setOrientation(LinearLayout.VERTICAL);
        rootsScroll.addView(rootsBox, matchWrap());
        rootsScroll.setVisibility(View.GONE);

        previewCard = new LinearLayout(ctx);
        previewCard.setOrientation(LinearLayout.HORIZONTAL);
        previewCard.setGravity(Gravity.CENTER_VERTICAL);
        previewCard.setVisibility(View.GONE);
        prevName = label(12f);
        prevName.setSingleLine();
        prevName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        previewCard.addView(prevName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        prevMeta = label(10.5f);
        LinearLayout.LayoutParams pmlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pmlp.setMarginStart(theme.dp(6));
        previewCard.addView(prevMeta, pmlp);
        prevOpenBtn = ghostPill("打开 / 编辑", actions::openSelected);
        LinearLayout.LayoutParams polp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(28));
        polp.setMarginStart(theme.dp(6));
        previewCard.addView(prevOpenBtn, polp);
        prevRenameBtn = ghostPill("重命名", actions::renameSelected);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(28));
        prlp.setMarginStart(theme.dp(4));
        previewCard.addView(prevRenameBtn, prlp);
        prevCloseBtn = ghostPill("×", actions::clearSelection);
        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(theme.dp(28), theme.dp(28));
        pclp.setMarginStart(theme.dp(4));
        previewCard.addView(prevCloseBtn, pclp);

        footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        countLabel = label(11.5f);
        countLabel.setSingleLine();
        countLabel.setEllipsize(TextUtils.TruncateAt.END);
        footer.addView(countLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        deleteBtn = ghostPill("删除", actions::deletePicked);
        deleteBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(34));
        dlp.setMarginStart(theme.dp(8));
        footer.addView(deleteBtn, dlp);

        insertBtn = ghostPill("插入到输入框", actions::insertSelected);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(34));
        ilp.setMarginStart(theme.dp(8));
        footer.addView(insertBtn, ilp);
    }

    void applyTheme(NativeTheme next) {
        theme = next;
        float r9 = theme.dpF(theme.tokens.rules.cornerOrZeroDp(9f));
        crumbsScroll.setBackground(borderedBox(theme.tokens.bg2, theme.tokens.border, r9));
        crumbsScroll.setPadding(theme.dp(8), theme.dp(5), theme.dp(8), theme.dp(5));
        toolsWrap.setPadding(theme.dp(10), 0, theme.dp(10), theme.dp(6));
        searchBox.setBackground(borderedBox(theme.tokens.bg2, theme.tokens.border, r9));
        searchBox.setPadding(theme.dp(9), 0, theme.dp(6), 0);
        ThemeIcons.applyTo(searchIcon, "ic_search", theme.fgMuted);
        ThemeIcons.applyTo(searchClear, "ic_close", theme.fgMuted);
        filterInput.setTextColor(theme.fg);
        filterInput.setHintTextColor(theme.fgMuted);
        filterInput.setTypeface(theme.uiTypeface);
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
        hiddenLabel.setTextColor(theme.fgSub);
        hiddenLabel.setTypeface(theme.uiTypeface);
        syncHiddenBox();
        styleGhostPill(pickBtn, false);
        styleGhostPill(pdfBtn, false);
        styleGhostPill(multiBtn, multiActive);
        styleGhostPill(prevRenameBtn, false);
        styleGhostPill(prevCloseBtn, false);
        styleAccentPill(prevOpenBtn, theme.accent, theme.tokens.onAccent, true);
        previewCard.setBackground(borderedBox(theme.tokens.bg2, theme.tokens.border, theme.dpF(theme.tokens.rules.cornerOrZeroDp(10f))));
        previewCard.setPadding(theme.dp(10), theme.dp(7), theme.dp(8), theme.dp(7));
        prevName.setTextColor(theme.fg);
        prevName.setTypeface(theme.monoTypeface);
        prevMeta.setTextColor(theme.fgMuted);
        prevMeta.setTypeface(theme.uiTypeface);
        footer.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
        countLabel.setTextColor(theme.fgMuted);
        countLabel.setTypeface(theme.uiTypeface);
        styleAccentPill(deleteBtn, theme.errColor, theme.tokens.onAccent, deleteBtn.isEnabled());
        styleAccentPill(insertBtn, theme.accent, theme.tokens.onAccent, insertBtn.isEnabled());
    }

    void renderCrumbs(String folder, Consumer<String> onNavigate) {
        crumbsRow.removeAllViews();
        List<WorkspaceFiles.Crumb> list = WorkspaceFiles.pathSegments(folder);
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                TextView sep = label(12f);
                sep.setText("/");
                sep.setTextColor(ThemeTokens.withAlpha(theme.fgMuted, 130));
                sep.setTypeface(theme.monoTypeface);
                sep.setPadding(theme.dp(2), 0, theme.dp(2), 0);
                crumbsRow.addView(sep);
            }
            WorkspaceFiles.Crumb c = list.get(i);
            TextView tv = label(12f);
            tv.setText(c.label());
            tv.setTypeface(c.current() ? theme.uiBoldTypeface : theme.monoTypeface);
            tv.setTextColor(c.current() ? theme.accent : theme.fgSub);
            tv.setPadding(theme.dp(3), theme.dp(1), theme.dp(3), theme.dp(1));
            tv.setOnClickListener(v -> onNavigate.accept(c.path()));
            crumbsRow.addView(tv);
        }
        crumbsScroll.post(() -> crumbsScroll.fullScroll(View.FOCUS_RIGHT));
    }

    void renderRoots(List<String> roots, Consumer<String> onNavigate) {
        rootsBox.removeAllViews();
        if (roots == null || roots.isEmpty()) {
            rootsScroll.setVisibility(View.GONE);
            return;
        }
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(12f));
        for (int i = 0; i < roots.size(); i++) {
            String dir = roots.get(i);
            TextView chip = label(11.5f);
            chip.setText(WorkspaceFiles.displayRoot(dir));
            chip.setSingleLine();
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setTextColor(theme.fgSub);
            chip.setTypeface(theme.uiTypeface);
            chip.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
            chip.setBackground(pillRipple(theme.tokens.bg2, theme.tokens.border, r));
            chip.setOnClickListener(v -> onNavigate.accept(dir));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = theme.dp(5);
            rootsBox.addView(chip, lp);
        }
        rootsScroll.setPadding(theme.dp(10), 0, theme.dp(10), theme.dp(8));
        ViewGroup.LayoutParams rlp = rootsScroll.getLayoutParams();
        if (rlp != null) {
            int wantedH = roots.size() > 2 ? theme.dp(76) : ViewGroup.LayoutParams.WRAP_CONTENT;
            if (rlp.height != wantedH) { rlp.height = wantedH; rootsScroll.setLayoutParams(rlp); }
        }
        rootsScroll.setVisibility(View.VISIBLE);
    }

    void setHiddenChecked(boolean checked) {
        hiddenChecked = checked;
        syncHiddenBox();
    }

    private void syncHiddenBox() {
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(3.5f));
        hiddenBox.setText(hiddenChecked ? "✓" : "");
        hiddenBox.setTypeface(theme.uiBoldTypeface);
        hiddenBox.setTextColor(theme.tokens.onAccent);
        hiddenBox.setBackground(borderedBox(hiddenChecked ? theme.accent : 0, hiddenChecked ? theme.accent : theme.fgMuted, r));
    }

    void clearFilter() {
        suppressFilter = true;
        try { if (filterInput.length() > 0) filterInput.setText(""); } finally { suppressFilter = false; }
    }

    void updateSelectionBar(int visibleCount, String folder, boolean truncated,
                            WorkspaceFileTree.Row selected, boolean multi, int pickedCount) {
        multiActive = multi;
        styleGhostPill(multiBtn, multi);
        String base = NativeTheme.f("{0} 项 · {1}", visibleCount, folder == null ? "" : folder);
        if (truncated) base += " · " + NativeTheme.t("只显示了前 1000 项");
        countLabel.setText(base);

        if (!multi && selected != null && !selected.entry().directory()) {
            previewCard.setVisibility(View.VISIBLE);
            prevName.setText(selected.entry().name());
            prevMeta.setText(WorkspaceFiles.formatSize(selected.entry().size()));
            String openLbl = selected.entry().isArchive() ? "打开压缩包"
                : selected.entry().textCandidate() ? "打开 / 编辑" : "打开";
            prevOpenBtn.setText(NativeTheme.t(openLbl));
        } else {
            previewCard.setVisibility(View.GONE);
        }

        if (multi) {
            deleteBtn.setVisibility(View.VISIBLE);
            deleteBtn.setText(NativeTheme.f("删除（{0}）", pickedCount));
            deleteBtn.setEnabled(pickedCount > 0);
            styleAccentPill(deleteBtn, theme.errColor, theme.tokens.onAccent, pickedCount > 0);
            insertBtn.setText(NativeTheme.f("插入（{0}）", pickedCount));
            insertBtn.setEnabled(pickedCount > 0);
            styleAccentPill(insertBtn, theme.accent, theme.tokens.onAccent, pickedCount > 0);
        } else {
            deleteBtn.setVisibility(View.GONE);
            boolean canInsert = selected != null;
            insertBtn.setText(NativeTheme.t("插入到输入框"));
            insertBtn.setEnabled(canInsert);
            styleAccentPill(insertBtn, theme.accent, theme.tokens.onAccent, canInsert);
        }
    }

    private TextView label(float sp) {
        TextView tv = new TextView(ctx);
        tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        return tv;
    }

    private TextView ghostPill(String key, Runnable action) {
        TextView tv = label(12f);
        tv.setText(NativeTheme.t(key));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine();
        tv.setPadding(theme.dp(8), 0, theme.dp(8), 0);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> action.run());
        return tv;
    }

    private void styleGhostPill(TextView tv, boolean active) {
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(8f));
        tv.setTypeface(theme.uiTypeface);
        tv.setTextColor(active ? theme.tokens.onAccent : theme.fg);
        tv.setBackground(pillRipple(active ? theme.accent : theme.tokens.bg2, active ? theme.accent : theme.tokens.border, r));
        tv.setAlpha(1f);
    }

    private void styleAccentPill(TextView tv, int bgCol, int fgCol, boolean enabled) {
        float r = theme.dpF(theme.tokens.rules.cornerOrZeroDp(9f));
        tv.setTypeface(theme.uiBoldTypeface);
        tv.setTextColor(fgCol);
        tv.setBackground(pillRipple(bgCol, bgCol, r));
        tv.setAlpha(enabled ? 1f : .4f);
    }

    private GradientDrawable borderedBox(int fill, int stroke, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(r);
        d.setStroke(theme.borderPx(1f), stroke);
        return d;
    }

    private RippleDrawable pillRipple(int fill, int stroke, float r) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xffffffff);
        mask.setCornerRadius(r);
        return new RippleDrawable(ColorStateList.valueOf(ThemeTokens.withAlpha(theme.fg, 22)), borderedBox(fill, stroke, r), mask);
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
