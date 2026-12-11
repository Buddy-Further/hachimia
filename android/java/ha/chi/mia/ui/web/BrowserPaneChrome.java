package ha.chi.mia.ui.web;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 原生浏览器面板地址栏与空态视图装配及主题着色（供 BrowserToolPanel 复用）。 */
final class BrowserPaneChrome {
    final LinearLayout barWrap;
    final EditText address;
    final LinearLayout emptyState;

    private final LinearLayout addressBox;
    private final ImageView urlIcon, clearBtn, emptyIcon;
    private final TextView goBtn, emptyTitle, emptyDesc, emptyHint;
    private final ProgressBar progress;
    private final View barDivider;
    private NativeTheme theme;
    private String lastCommittedUrl = "";

    BrowserPaneChrome(Context ctx, NativeTheme initTheme, Runnable onSubmit, Consumer<Boolean> onHasTextChanged) {
        this.theme = initTheme;

        barWrap = new LinearLayout(ctx);
        barWrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));

        addressBox = new LinearLayout(ctx);
        addressBox.setOrientation(LinearLayout.HORIZONTAL);
        addressBox.setGravity(Gravity.CENTER_VERTICAL);
        addressBox.setPadding(theme.dp(10), 0, theme.dp(6), 0);

        urlIcon = new ImageView(ctx);
        urlIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(theme.dp(15), theme.dp(15));
        ulp.setMarginEnd(theme.dp(7));
        addressBox.addView(urlIcon, ulp);

        address = new EditText(ctx);
        address.setSingleLine(true);
        address.setBackground(null);
        address.setIncludeFontPadding(false);
        address.setPadding(0, 0, 0, 0);
        address.setSelectAllOnFocus(true);
        address.setHint(NativeTheme.t("网址，或 127.0.0.1:端口"));
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8192)});
        address.setOnEditorActionListener((v, id, event) -> {
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            onSubmit.run();
            return true;
        });
        address.setOnFocusChangeListener((v, hasFocus) -> {
            styleAddressBox(hasFocus);
            if (!hasFocus && !lastCommittedUrl.isEmpty() && !lastCommittedUrl.equals(trimmedAddress())) {
                address.setText(lastCommittedUrl);
            }
        });
        addressBox.addView(address, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearBtn = new ImageView(ctx);
        clearBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        clearBtn.setPadding(theme.dp(4), theme.dp(4), theme.dp(4), theme.dp(4));
        clearBtn.setContentDescription(NativeTheme.t("清空"));
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> { address.setText(""); focusAddress(); });
        addressBox.addView(clearBtn, new LinearLayout.LayoutParams(theme.dp(24), theme.dp(24)));

        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                clearBtn.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
                onHasTextChanged.accept(s != null && !s.toString().trim().isEmpty());
            }
        });
        bar.addView(addressBox, new LinearLayout.LayoutParams(0, theme.dp(36), 1f));

        goBtn = makeText(ctx, NativeTheme.t("打开"));
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setSingleLine(true);
        goBtn.setMinWidth(theme.dp(54));
        goBtn.setPadding(theme.dp(12), 0, theme.dp(12), 0);
        goBtn.setFocusable(true);
        goBtn.setOnClickListener(v -> onSubmit.run());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(36));
        glp.setMarginStart(theme.dp(8));
        bar.addView(goBtn, glp);

        barWrap.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        barDivider = new View(ctx);
        barWrap.addView(barDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.borderPx(1)));
        progress = makeProgressBar(ctx, theme);
        barWrap.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(2.5f)));

        emptyState = new LinearLayout(ctx);
        emptyState.setOrientation(LinearLayout.VERTICAL);
        emptyState.setGravity(Gravity.CENTER);
        emptyState.setPadding(theme.dp(24), theme.dp(24), theme.dp(24), theme.dp(36));

        emptyIcon = new ImageView(ctx);
        emptyIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        emptyIcon.setAlpha(0.45f);
        LinearLayout.LayoutParams eilp = new LinearLayout.LayoutParams(theme.dp(34), theme.dp(34));
        eilp.bottomMargin = theme.dp(12);
        emptyState.addView(emptyIcon, eilp);

        emptyTitle = makeText(ctx, NativeTheme.t("浏览器"));
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etlp.bottomMargin = theme.dp(6);
        emptyState.addView(emptyTitle, etlp);

        emptyDesc = makeText(ctx, NativeTheme.t("输入网址、关键词，或 127.0.0.1:端口"));
        LinearLayout.LayoutParams edlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        edlp.bottomMargin = theme.dp(12);
        emptyState.addView(emptyDesc, edlp);

        emptyHint = makeText(ctx, NativeTheme.t("网址，或 127.0.0.1:端口"));
        emptyHint.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        emptyHint.setOnClickListener(v -> focusAddress());
        emptyState.addView(emptyHint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    void attachEmptyTo(FrameLayout body) {
        body.addView(emptyState, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void setEmptyVisible(boolean visible) {
        emptyState.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void setProgress(int value) {
        updateProgressBar(progress, value);
    }

    void setAddressText(String url) {
        lastCommittedUrl = url == null ? "" : url;
        if (!address.hasFocus()) address.setText(lastCommittedUrl);
    }

    static ProgressBar makeProgressBar(Context ctx, NativeTheme t) {
        ProgressBar pb = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setVisibility(View.INVISIBLE);
        styleProgressBar(pb, t);
        return pb;
    }

    static void attachOverlayProgress(FrameLayout body, ProgressBar pb, NativeTheme t) {
        if (body == null || pb == null || t == null) return;
        body.addView(pb, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, t.dp(2.5f), Gravity.TOP));
    }

    static void styleProgressBar(ProgressBar pb, NativeTheme t) {
        if (pb == null || t == null) return;
        pb.setProgressTintList(ColorStateList.valueOf(t.accent));
        pb.setProgressBackgroundTintList(ColorStateList.valueOf(t.bg));
    }

    static void updateProgressBar(ProgressBar pb, int value) {
        if (pb == null) return;
        if (value <= 0 || value >= 100) {
            pb.setProgress(0);
            pb.setVisibility(View.INVISIBLE);
        } else {
            pb.setVisibility(View.VISIBLE);
            pb.setProgress(value);
        }
    }

    /** P2-2：窄屏预览顶栏将次要按钮（调试/代码/分享）收进溢出菜单，保留核心按钮（联网/刷新/拾取/关闭）不溢出。 */
    static void syncPreviewHeaderLayout(
        NativeTheme theme, int widthPx, View devtoolsBtn, View codeBtn, View shareBtn, View moreBtn
    ) {
        if (theme == null || moreBtn == null) return;
        boolean narrow = widthPx > 0 && widthPx < theme.dp(440);
        int secVis = narrow ? View.GONE : View.VISIBLE;
        if (devtoolsBtn != null) devtoolsBtn.setVisibility(secVis);
        if (codeBtn != null) codeBtn.setVisibility(secVis);
        if (shareBtn != null) shareBtn.setVisibility(secVis);
        moreBtn.setVisibility(narrow ? View.VISIBLE : View.GONE);
    }

    static void showPreviewOverflowMenu(
        Context ctx, NativeTheme theme, BrowserWebViewHelper.DialogHost dialogs,
        boolean devtools, Runnable onDevtools, Runnable onCode, Runnable onShare
    ) {
        if (dialogs == null || !dialogs.canShow()) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(NativeTheme.t("开发者工具") + (devtools ? " ✓" : ""));
        actions.add(onDevtools);
        if (onCode != null) { labels.add(NativeTheme.t("代码")); actions.add(onCode); }
        if (onShare != null) { labels.add(NativeTheme.t("分享")); actions.add(onShare); }
        Dialog dlg = ThemeDialogHelper.alertBuilder(ctx, theme)
            .setTitle(NativeTheme.t("更多操作"))
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which >= 0 && which < actions.size() && actions.get(which) != null) actions.get(which).run();
            }).create();
        dialogs.showManaged(dlg, null);
    }

    String trimmedAddress() {
        CharSequence cs = address.getText();
        return cs == null ? "" : cs.toString().trim();
    }

    void focusAddress() {
        address.requestFocus();
        InputMethodManager imm = address.getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT);
    }

    void hideKeyboard() {
        InputMethodManager imm = address.getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
    }

    void applyTheme(NativeTheme next) {
        this.theme = next;
        styleAddressBox(address.hasFocus());
        ThemeIcons.applyTo(urlIcon, "ic_tool_web", theme.fgMuted);
        ThemeIcons.applyTo(clearBtn, "ic_close", theme.fgMuted);
        address.setTextColor(theme.fg);
        address.setHintTextColor(theme.fgMuted);
        address.setTypeface(theme.uiTypeface);
        address.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13.5f));

        float r10 = theme.dpF(theme.tokens.rules.cornerOrZeroDp(10f));
        GradientDrawable goFill = new GradientDrawable();
        goFill.setColor(theme.tokens.accentBtn);
        goFill.setCornerRadius(r10);
        GradientDrawable goMask = new GradientDrawable();
        goMask.setColor(0xFFFFFFFF);
        goMask.setCornerRadius(r10);
        goBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(ThemeTokens.withAlpha(theme.tokens.onAccent, 42)), goFill, goMask));
        goBtn.setTextColor(theme.tokens.onAccent);
        goBtn.setTypeface(theme.uiBoldTypeface);
        goBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
        barDivider.setBackgroundColor(theme.divider);
        styleProgressBar(progress, theme);

        ThemeIcons.applyTo(emptyIcon, "ic_tool_web", theme.fgMuted);
        emptyTitle.setTextColor(theme.fgSub);
        emptyTitle.setTypeface(theme.uiBoldTypeface);
        emptyTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14.5f));
        emptyDesc.setTextColor(theme.fgMuted);
        emptyDesc.setTypeface(theme.uiTypeface);
        emptyDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        emptyHint.setTextColor(theme.fgMuted);
        emptyHint.setTypeface(theme.monoTypeface);
        emptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(theme.tokens.bg2);
        chip.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(8f)));
        chip.setStroke(theme.borderPx(1f), theme.tokens.border);
        emptyHint.setBackground(chip);
    }

    private void styleAddressBox(boolean focused) {
        if (theme == null) return;
        GradientDrawable box = new GradientDrawable();
        box.setColor(theme.tokens.bg2);
        box.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(10f)));
        box.setStroke(theme.borderPx(1f), focused ? theme.accent : theme.tokens.border);
        addressBox.setBackground(box);
    }

    private static TextView makeText(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        return tv;
    }
}
