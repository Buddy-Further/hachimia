package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** DEV-only native settings chrome. Supplied pages are created on entry, never cached. */
public final class NativeSettingsDialog {
    public enum Section {
        GENERAL("通用", "ic_customize"), PROVIDER("接口与型号", "ic_plug"),
        BEHAVIOR("Antigravity 行为", "ic_bolt"), RUN("后台与并行", "ic_sessions"),
        STORAGE("存储", "ic_folder"), DEVICE("设备与权限", "ic_shot"),
        UPDATE("更新", "ic_refresh"), USAGE("用量与耗电", "ic_usage"),
        TROUBLE("排障", "ic_help");

        private final String label;
        private final String icon;

        Section(String label, String icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    /** Unattached, wrap-content native View; close (if non-null) runs on the UI thread. */
    public record Page(View view, Runnable close) {}

    static Dialog show(Activity act, NativeTheme theme, Consumer<NativeTheme> onThemeSelected,
                       Map<Section, Function<NativeTheme, Page>> pages, Section initial, Consumer<Dialog> onClose) {
        if (!NativeHostBridge.bridgeOnly() || act == null || act.isFinishing() || act.isDestroyed()) return null;
        var settings = new NativeSettingsDialog(act, theme, onThemeSelected, pages);
        settings.dialog.setOnDismissListener(d -> { settings.dispose(); onClose.accept(settings.dialog); });
        settings.open();
        if (!settings.dialog.isShowing()) return null;
        if (initial != Section.GENERAL) settings.select(initial);
        return settings.dialog;
    }

    private static final String SETTINGS = "设置";
    private static final String UNAVAILABLE = "暂不可用";
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;

    private final Activity act;
    private final Dialog dialog;
    private final Consumer<NativeTheme> onThemeSelected;
    private final Map<Section, Function<NativeTheme, Page>> factories = new EnumMap<>(Section.class);
    private final Map<Section, Button> rows = new EnumMap<>(Section.class);
    private final FrameLayout viewport;
    private final LinearLayout panel, header, body, rail, detail;
    private final ScrollView categories, content;
    private final TextView title, heading;
    private final Button back, close;
    private final View headerLine, railLine;
    private NativeTheme theme;
    private Section section;
    private Page page;
    private boolean rtl, wide, closed;

    private NativeSettingsDialog(Activity act, NativeTheme theme, Consumer<NativeTheme> onThemeSelected,
                                 Map<Section, Function<NativeTheme, Page>> pages) {
        this.act = act;
        this.theme = theme;
        this.onThemeSelected = onThemeSelected;
        if (pages != null) for (Section s : Section.values()) {
            Function<NativeTheme, Page> factory = pages.get(s);
            if (s != Section.GENERAL && factory != null) factories.put(s, factory);
        }

        dialog = new Dialog(act, ThemeDialogHelper.resolveNoAnimDialogTheme(act, theme.dark)) {
            @Override public void onBackPressed() {
                if (!wide && section != null) showCategories();
                else super.onBackPressed();
            }

            @Override public void onDetachedFromWindow() {
                dispose();
                super.onDetachedFromWindow();
            }
        };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOwnerActivity(act);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = NativeSettingsViews.rtlContext(dialog.getContext());
        viewport = new FrameLayout(ctx) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                measurePanel(View.MeasureSpec.getSize(widthSpec), View.MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec, heightSpec);
            }

            @Override protected void onConfigurationChanged(Configuration config) {
                super.onConfigurationChanged(config);
                post(NativeSettingsDialog.this::configurationChanged);
            }
        };
        applyDirection();
        viewport.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        panel = NativeSettingsViews.column(ctx);
        panel.setClipToOutline(true);
        viewport.addView(panel, new FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER));

        header = new LinearLayout(ctx);
        header.setGravity(Gravity.CENTER_VERTICAL);
        back = NativeSettingsViews.button(ctx, "");
        back.setContentDescription(NativeHostBridge.t("后退"));
        back.setGravity(Gravity.CENTER);
        back.setTextDirection(View.TEXT_DIRECTION_LTR);
        back.setOnClickListener(v -> showCategories());
        header.addView(back, new LinearLayout.LayoutParams(0, WRAP));
        title = NativeSettingsViews.label(ctx, NativeHostBridge.t(SETTINGS));
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));
        close = NativeSettingsViews.button(ctx, NativeHostBridge.t("关闭"));
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close, new LinearLayout.LayoutParams(WRAP, WRAP));
        panel.addView(header, new LinearLayout.LayoutParams(MATCH, WRAP));
        headerLine = new View(ctx);
        panel.addView(headerLine, new LinearLayout.LayoutParams(MATCH, 1));

        body = new LinearLayout(ctx);
        panel.addView(body, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        categories = new ScrollView(ctx);
        rail = NativeSettingsViews.column(ctx);
        categories.addView(rail, new FrameLayout.LayoutParams(MATCH, WRAP));
        body.addView(categories, new LinearLayout.LayoutParams(0, MATCH, .27f));
        railLine = new View(ctx);
        body.addView(railLine, new LinearLayout.LayoutParams(1, MATCH));
        content = new ScrollView(ctx);
        detail = NativeSettingsViews.column(ctx);
        heading = NativeSettingsViews.label(ctx, "");
        detail.addView(heading, new LinearLayout.LayoutParams(MATCH, WRAP));
        content.addView(detail, new FrameLayout.LayoutParams(MATCH, WRAP));
        body.addView(content, new LinearLayout.LayoutParams(0, MATCH, .73f));
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
            heading.setAccessibilityHeading(true);
            panel.setAccessibilityPaneTitle(NativeHostBridge.t(SETTINGS));
        }

        for (Section s : Section.values()) {
            Button row = NativeSettingsViews.button(ctx, "");
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setOnClickListener(v -> select(s));
            rail.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
            rows.put(s, row);
        }
        restyle();
        renderNavigation();
    }

    private void open() {
        dialog.setContentView(viewport);
        Window w = dialog.getWindow();
        Window owner = act.getWindow();
        if (w == null || owner == null) return;
        w.setBackgroundDrawableResource(android.R.color.transparent);
        w.setLayout(MATCH, MATCH);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (Build.VERSION.SDK_INT >= 30) {
            // Inset the window into the unobstructed task area; measure the panel inside it.
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                | WindowInsets.Type.ime());
            w.setAttributes(attrs);
        }
        w.setTitle(NativeHostBridge.t(SETTINGS));
        if ((owner.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        try {
            ThemeDialogHelper.showZeroAnim(dialog);
        } catch (WindowManager.BadTokenException ignored) {
            // The owner was removed before the window could be shown.
            dispose();
        }
    }

    private void measurePanel(int width, int height) {
        if (closed || width <= 0 || height <= 0) return;
        boolean nextWide = NativeSettingsLayout.wide(width, theme.density);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        lp.width = NativeSettingsLayout.panelWidth(width, theme.density, nextWide);
        lp.height = NativeSettingsLayout.panelHeight(height, theme.density, nextWide);
        if (wide == nextWide) return;
        View previouslyFocused = dialog.getCurrentFocus();
        wide = nextWide;
        renderLayoutState();
        // Don't construct a page or call host-supplied code from onMeasure.
        viewport.post(() -> {
            if (closed || wide != nextWide) return;
            if (wide && section == null) select(Section.GENERAL);
            if (!closed && previouslyFocused != null && !previouslyFocused.isShown()) {
                if (wide && section != null) rows.get(section).requestFocus();
                else if (!content.requestFocus(View.FOCUS_FORWARD)) back.requestFocus();
            }
        });
    }

    private void applyDirection() {
        String lang = NativeHostBridge.readUiPrefs(act).get("lang");
        Locale locale = lang == null ? act.getResources().getConfiguration().getLocales().get(0)
            : Locale.forLanguageTag(lang);
        rtl = TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL;
        viewport.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
    }

    private void configurationChanged() {
        if (closed) return;
        applyDirection();
        float density = act.getResources().getDisplayMetrics().density;
        if (theme.dark != ThemePrefs.isModeDark(act, theme.mode) || theme.density != density) {
            applyTheme(NativeTheme.defaultTheme(act));
        } else {
            restyle();
            renderNavigation();
            if (page != null && page.view() instanceof NativeSettingsGeneral general) general.restyle(theme);
        }
        viewport.requestLayout();
    }

    private void select(Section next) {
        if (closed || next == section || !available(next)) return;
        releasePage(true);
        if (closed) return;
        section = next;
        Page created;
        try {
            created = next == Section.GENERAL
                ? NativeSettingsGeneral.create(detail.getContext(), act, theme, this::applyTheme)
                : factories.get(next).apply(theme);
        } catch (RuntimeException failure) {
            // A failing factory must not strand navigation or expose exception text in settings.
            Log.w("hachimia", "Native settings page failed: " + next.name());
            created = null;
        }
        if (closed) {
            closePage(created);
            return;
        }
        View view = created == null ? null : created.view();
        if (view == null || view.getParent() != null) {
            closePage(created);
            if (closed) return;
            TextView unavailable = NativeSettingsViews.label(detail.getContext(), NativeHostBridge.t(UNAVAILABLE));
            NativeSettingsViews.text(unavailable, theme, 14f, theme.fgSub, false);
            view = unavailable;
        } else {
            page = created;
        }
        detail.addView(view, new LinearLayout.LayoutParams(MATCH, WRAP));
        content.scrollTo(0, 0);
        renderNavigation();
        if (!wide) {
            if (!content.requestFocus(View.FOCUS_FORWARD)) back.requestFocus();
        } else if (dialog.getCurrentFocus() == null || dialog.getCurrentFocus() == categories) {
            rows.get(next).requestFocus();
        }
    }

    private boolean available(Section s) {
        return s == Section.GENERAL || factories.containsKey(s);
    }

    private void showCategories() {
        if (closed || wide || section == null) return;
        Section previous = section;
        releasePage(true);
        if (closed) return;
        section = null;
        renderNavigation();
        rows.get(previous).requestFocus();
    }

    private void dispose() {
        if (closed) return;
        closed = true;
        releasePage(false);
    }

    private void releasePage(boolean hideIme) {
        Page leaving = page;
        page = null; // Clear ownership before any cleanup callback can reenter.
        if (hideIme) {
            View focus = detail.findFocus();
            if (focus != null) {
                InputMethodManager ime = act.getSystemService(InputMethodManager.class);
                if (ime != null) ime.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        }
        try {
            closePage(leaving);
        } finally {
            if (detail.getChildCount() > 1) detail.removeViews(1, detail.getChildCount() - 1);
        }
    }

    private static void closePage(Page leaving) {
        if (leaving == null || leaving.close() == null) return;
        try {
            leaving.close().run();
        } catch (RuntimeException failure) {
            Log.w("hachimia", "Native settings page cleanup failed");
        }
    }

    private void applyTheme(NativeTheme next) {
        if (closed) return;
        theme = next;
        restyle();
        renderNavigation();
        if (page != null && page.view() instanceof NativeSettingsGeneral general) general.restyle(next);
        viewport.requestLayout();
        onThemeSelected.accept(next);
    }

    private void restyle() {
        NativeTheme t = theme;
        SkinRules rules = t.tokens.rules;
        int panelColor = NativeSettingsViews.panelColor(t);
        panel.setBackground(NativeSettingsViews.shape(t, 16f, panelColor,
            rules.strokeColor(t.tokens.borderSubtle, t.tokens), t.borderPx(rules.dialogStrokeDp(1f))));
        ThemeDialogHelper.applyLowElevation(panel, rules.isHardEdge() ? 0f : t.dpF(8),
            rules.cardShadowColor(t.dark));
        dialog.getWindow().setDimAmount(!t.dark && rules.isMinimal() ? .18f : .28f);
        header.setPaddingRelative(t.dp(16), t.dp(5), t.dp(12), t.dp(5));
        NativeSettingsViews.text(title, t, 19f, t.fg, true);
        NativeSettingsViews.text(heading, t, 18f, t.fg, true);
        heading.setPaddingRelative(0, 0, 0, t.dp(8));
        close.setMinHeight(t.dp(48));
        close.setMaxWidth(t.dp(132));
        close.setPaddingRelative(t.dp(12), 0, t.dp(12), 0);
        NativeSettingsViews.text(close, t, 14f, t.fgSub, true);
        NativeSettingsViews.action(close, t, 8f, Color.TRANSPARENT, 0, 0);
        back.setMinHeight(t.dp(48));
        back.getLayoutParams().width = t.dp(48);
        ((LinearLayout.LayoutParams) back.getLayoutParams()).setMarginEnd(t.dp(4));
        NativeSettingsViews.text(back, t, 22f, t.fgSub, false);
        back.setTypeface(Typeface.DEFAULT);
        NativeSettingsViews.action(back, t, 8f, Color.TRANSPARENT, 0, 0);
        NativeSettingsViews.divider(headerLine, t);
        NativeSettingsViews.divider(railLine, t);
        detail.setPaddingRelative(t.dp(20), t.dp(14), t.dp(20), t.dp(20));
        rail.setPaddingRelative(t.dp(8), t.dp(8), t.dp(8), t.dp(8));
    }

    private void renderLayoutState() {
        boolean list = section == null;
        categories.setVisibility(wide || list ? View.VISIBLE : View.GONE);
        railLine.setVisibility(wide ? View.VISIBLE : View.GONE);
        content.setVisibility(wide || !list ? View.VISIBLE : View.GONE);
        back.setVisibility(!wide && !list ? View.VISIBLE : View.GONE);
        back.setText(rtl ? "→" : "←");
        title.setText(NativeHostBridge.t(wide || list ? SETTINGS : section.label));
        heading.setVisibility(wide && !list ? View.VISIBLE : View.GONE);
        if (!list) heading.setText(NativeHostBridge.t(section.label));
        if (Build.VERSION.SDK_INT >= 28) {
            content.setAccessibilityPaneTitle(list ? null : NativeHostBridge.t(section.label));
        }
    }

    private void renderNavigation() {
        renderLayoutState();
        SkinRules rules = theme.tokens.rules;
        int selectedFill = rules.navActiveFill(theme.tokens, true);
        int selectedInk = rules.navItemTextColor(theme.tokens, true);
        int focusInk = AccentAdjuster.readableColor(theme.accent, NativeSettingsViews.panelColor(theme), 4.5);
        for (Section s : Section.values()) {
            boolean enabled = available(s);
            boolean selected = s == section;
            Button row = rows.get(s);
            String label = NativeHostBridge.t(s.label);
            SpannableString unavailable = enabled ? null
                : new SpannableString(label + "\n" + NativeHostBridge.t(UNAVAILABLE));
            if (unavailable != null) unavailable.setSpan(new RelativeSizeSpan(.83f), label.length() + 1,
                unavailable.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.setText(enabled ? label : unavailable);
            row.setEnabled(enabled);
            row.setFocusable(enabled);
            row.setSelected(selected);
            row.setMinHeight(theme.dp(48));
            row.setPaddingRelative(theme.dp(10), theme.dp(4), theme.dp(8), theme.dp(4));
            int ink = selected ? selectedInk : theme.fgSub;
            NativeSettingsViews.text(row, theme, 14f, ink, selected);
            Drawable icon = ThemeIcons.get(rail.getContext(), s.icon, ink);
            if (icon != null) icon.setBounds(0, 0, theme.dp(16), theme.dp(16));
            row.setCompoundDrawablesRelative(icon, null, null, null);
            row.setCompoundDrawablePadding(theme.dp(8));
            int fill = selected ? selectedFill : Color.TRANSPARENT;
            int stroke = selected && theme.tokens.rules.isHardEdge() ? theme.borderPx(1f) : 0;
            row.setDefaultFocusHighlightEnabled(false);
            row.setBackground(NativeSettingsViews.interactive(theme, 8f, fill, ink, stroke, focusInk, 0));
        }
    }
}
