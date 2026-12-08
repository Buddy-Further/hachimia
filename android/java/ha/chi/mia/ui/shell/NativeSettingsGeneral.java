package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** General settings backed by the same preference keys as the app's appearance picker. */
final class NativeSettingsGeneral extends LinearLayout {
    private static final int MATCH_PARENT = LayoutParams.MATCH_PARENT;
    private static final int WRAP_CONTENT = LayoutParams.WRAP_CONTENT;
    private static final String[][] SKINS = skinOptions();
    private static final String[][] MODES = {{"auto", "跟随系统"}, {"light", "浅色"}, {"dark", "深色"}};
    private static final String[][] FONTS = {{"serif", "衬线"}, {"sans", "无衬线"}};
    private static final String[][] SIZES = {{"s", "小"}, {"m", "中"}, {"l", "大"}, {"xl", "特大"}};
    private static final String CUSTOM = "自定颜色";
    private static final String HEX_ERROR = "请输入六位十六进制颜色（#RRGGBB）";

    private record Choice(Button view, String key, Function<ThemePrefs, String> selected, boolean font) {}
    private record Swatch(Button view, String hex) {}

    private final Activity act;
    private final Consumer<NativeTheme> onChange;
    private final List<TextView> labels = new ArrayList<>();
    private final List<Choice> choices = new ArrayList<>();
    private final List<Swatch> swatches = new ArrayList<>();
    private final List<View> lines = new ArrayList<>();
    private final List<ChoicesLayout> flows = new ArrayList<>();
    private final Button custom, save;
    private final LinearLayout customEditor;
    private final EditText hex;
    private final TextView preview;
    private NativeTheme theme;
    private boolean closed;

    static NativeSettingsDialog.Page create(Context context, Activity act, NativeTheme theme,
                                            Consumer<NativeTheme> onChange) {
        NativeSettingsGeneral general = new NativeSettingsGeneral(context, act, theme, onChange);
        return new NativeSettingsDialog.Page(general, () -> general.closed = true);
    }

    private NativeSettingsGeneral(Context context, Activity act, NativeTheme theme, Consumer<NativeTheme> onChange) {
        super(context);
        this.act = act;
        this.onChange = onChange;
        setOrientation(VERTICAL);
        options("皮肤", SKINS, p -> p.skin, value -> ThemePrefs.saveSkin(act, value), false);
        options("明暗", MODES, p -> p.mode, value -> ThemePrefs.saveMode(act, value), false);
        ChoicesLayout accents = group("强调色");
        for (String value : NativeThemeSegHelper.ACCENT_PRESETS) {
            Button dot = NativeSettingsViews.button(context, "");
            dot.setGravity(Gravity.CENTER);
            dot.setForegroundGravity(Gravity.CENTER);
            dot.setDefaultFocusHighlightEnabled(false);
            dot.setContentDescription(value.isEmpty() ? NativeHostBridge.t("默认") : value);
            dot.setOnClickListener(v -> pickAccent(value));
            addOption(accents, dot);
            swatches.add(new Swatch(dot, value));
        }
        custom = NativeSettingsViews.button(context, NativeHostBridge.t(CUSTOM));
        custom.setOnClickListener(v -> toggleEditor());
        addOption(accents, custom);

        customEditor = new LinearLayout(context);
        customEditor.setGravity(Gravity.CENTER_VERTICAL);
        customEditor.setVisibility(View.GONE);
        hex = new EditText(context);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setSingleLine(true);
        hex.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(24) });
        hex.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        hex.setHint("#RRGGBB");
        hex.setContentDescription(NativeHostBridge.t(CUSTOM));
        hex.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        hex.setTextDirection(View.TEXT_DIRECTION_LTR);
        hex.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        hex.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            saveCustom();
            return true;
        });
        customEditor.addView(hex, new LayoutParams(0, WRAP_CONTENT, 1f));
        save = NativeSettingsViews.button(context, NativeHostBridge.t("保存"));
        save.setOnClickListener(v -> saveCustom());
        customEditor.addView(save, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        addView(customEditor, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        options("字体", FONTS, p -> p.readfont, value -> ThemePrefs.saveReadFont(act, value), true);
        options("字号", SIZES, p -> p.fs, value -> ThemePrefs.saveFontSize(act, value), false);
        preview = NativeSettingsViews.label(context, NativeHostBridge.t("Antigravity 回复正文的字体"));
        addView(preview, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        restyle(theme);
    }

    static String[][] skinOptions() {
        // NativeThemeDialog owns the canonical order. Its package API supplies keys, not display labels.
        String[] keys = NativeThemeDialog.skinKeys();
        String[] labels = {"拾色", "原生", "求索", "逐月", "构成"};
        String[][] options = new String[keys.length][];
        for (int i = 0; i < keys.length; i++) {
            options[i] = new String[] { keys[i], i < labels.length ? labels[i] : keys[i] };
        }
        return options;
    }

    private void options(String label, String[][] options, Function<ThemePrefs, String> preference,
                         Consumer<String> saveValue, boolean font) {
        ChoicesLayout group = group(label);
        for (String[] option : options) {
            Button choice = NativeSettingsViews.button(getContext(), NativeHostBridge.t(option[1]));
            choice.setOnClickListener(v -> {
                if (closed || option[0].equals(preference.apply(ThemePrefs.read(act)))) return;
                saveValue.accept(option[0]);
                applyPrefs();
            });
            addOption(group, choice);
            choices.add(new Choice(choice, option[0], preference, font));
        }
    }

    private ChoicesLayout group(String label) {
        if (!labels.isEmpty()) {
            View line = new View(getContext());
            addView(line, new LayoutParams(MATCH_PARENT, 1));
            lines.add(line);
        }
        TextView title = NativeSettingsViews.label(getContext(), NativeHostBridge.t(label));
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        addView(title, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        labels.add(title);
        ChoicesLayout group = new ChoicesLayout(getContext());
        addView(group, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        flows.add(group);
        return group;
    }

    private static void addOption(ChoicesLayout group, View option) {
        group.addView(option, new ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
    }

    private void pickAccent(String value) {
        if (closed) return;
        if (customEditor.getVisibility() == View.VISIBLE) closeEditor(false);
        ThemePrefs.saveAccent(act, value);
        applyPrefs();
    }

    private void toggleEditor() {
        if (closed) return;
        if (customEditor.getVisibility() == View.VISIBLE) {
            closeEditor(true);
            return;
        }
        String current = ThemePrefs.readAccentOverride(act, theme.dark);
        hex.setText(current.isEmpty() ? ThemeTokens.toLowerHex(theme.accent) : current);
        hex.setError(null);
        customEditor.setVisibility(View.VISIBLE);
        hex.requestFocus();
        hex.selectAll();
        hex.post(() -> {
            InputMethodManager ime = act.getSystemService(InputMethodManager.class);
            if (!closed && ime != null && hex.isShown() && hex.hasFocus()) {
                ime.showSoftInput(hex, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void closeEditor(boolean restoreFocus) {
        InputMethodManager ime = act.getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(hex.getWindowToken(), 0);
        customEditor.setVisibility(View.GONE);
        if (restoreFocus) custom.requestFocus();
    }

    private void saveCustom() {
        if (closed) return;
        String value = customAccent(hex.getText().toString());
        if (value.isEmpty()) {
            hex.setError(NativeHostBridge.t(HEX_ERROR));
            hex.requestFocus();
            return;
        }
        closeEditor(true);
        ThemePrefs.saveAccent(act, value);
        applyPrefs();
    }

    static String customAccent(String text) {
        String input = text == null ? "" : text.trim();
        // Unlike the shared normalizer, the editor must reject eight-digit ARGB.
        return input.length() == 7 ? AccentAdjuster.normalizeHex6(input) : "";
    }

    private void applyPrefs() {
        onChange.accept(NativeTheme.resolve(act, ThemePrefs.read(act)));
    }

    void restyle(NativeTheme next) {
        theme = next;
        ThemePrefs prefs = ThemePrefs.read(act);
        int onPanel = NativeSettingsViews.panelColor(theme);
        int accentInk = AccentAdjuster.readableColor(theme.accent, onPanel, 4.5);
        int selectedFill = AccentAdjuster.mixColor(accentInk, onPanel, theme.dark ? .21 : .09);
        for (TextView label : labels) {
            NativeSettingsViews.text(label, theme, 14f, theme.fg, true);
            label.setPaddingRelative(0, theme.dp(10), 0, theme.dp(4));
        }
        for (View line : lines) NativeSettingsViews.divider(line, theme);
        for (ChoicesLayout group : flows) {
            group.gap = theme.dp(4);
            group.setPaddingRelative(0, 0, 0, theme.dp(8));
        }
        for (Choice choice : choices) {
            boolean selected = choice.key().equals(choice.selected().apply(prefs));
            styleChoice(choice.view(), selected, accentInk, selectedFill);
            if (choice.font() && "serif".equals(choice.key())) {
                Typeface serif = NativeFontLoader.serifTypeface(act);
                choice.view().setTypeface(serif, selected ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        String current = ThemePrefs.readAccentOverride(act, theme.dark);
        ThemeTokens base = ThemePalettes.forWebSkin(prefs.skin, NativeHostBridge.wallColor(act),
            theme.dark, theme.fontScale, theme.useSerif);
        if (theme.tokens.rules.isHardEdge() && !theme.dark) {
            base = AccentAdjuster.applyGcPalLight(base, ThemePrefs.readGcPalLight(act), "");
        }
        boolean preset = false;
        for (Swatch swatch : swatches) {
            boolean selected = swatch.hex().equals(current);
            preset |= selected;
            styleSwatch(swatch, selected, base.accent, onPanel, accentInk);
        }
        styleChoice(custom, !preset, accentInk, selectedFill);
        custom.setText(preset ? NativeHostBridge.t(CUSTOM) : NativeHostBridge.t(CUSTOM) + " · " + current);
        styleChoice(save, false, accentInk, selectedFill);
        ((LayoutParams) save.getLayoutParams()).setMarginStart(theme.dp(8));
        save.setMaxWidth(theme.dp(120));
        customEditor.setPaddingRelative(0, 0, 0, theme.dp(8));
        NativeSettingsViews.text(hex, theme, 14f, theme.fg, false);
        hex.setHintTextColor(theme.fgSub);
        hex.setHighlightColor(theme.selectionBg);
        hex.setMinHeight(theme.dp(48));
        hex.setPaddingRelative(theme.dp(10), 0, theme.dp(10), 0);
        NativeSettingsViews.action(hex, theme, 8f, onPanel, theme.tokens.border, theme.borderPx(1f));

        ((LayoutParams) preview.getLayoutParams()).topMargin = theme.dp(6);
        preview.setPaddingRelative(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
        preview.setBackground(NativeSettingsViews.shape(theme, 8f, theme.tokens.bg2,
            theme.tokens.borderSubtle, theme.borderPx(1f)));
        preview.setTextColor(theme.fg);
        preview.setTypeface(theme.readTypeface);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(theme.bodySp));
    }

    private void styleChoice(Button view, boolean selected, int ink, int selectedFill) {
        view.setMinHeight(theme.dp(48));
        view.setMinWidth(theme.dp(48));
        view.setPaddingRelative(theme.dp(12), theme.dp(4), theme.dp(12), theme.dp(4));
        view.setSelected(selected);
        NativeSettingsViews.text(view, theme, 13.5f, selected ? theme.fg : theme.fgSub, selected);
        NativeSettingsViews.action(view, theme, 8f, selected ? selectedFill : Color.TRANSPARENT,
            selected ? ink : theme.tokens.borderSubtle, theme.borderPx(1f));
    }

    private void styleSwatch(Swatch swatch, boolean selected, int defaultAccent, int panel, int focus) {
        Button dot = swatch.view();
        int size = theme.dp(48);
        dot.getLayoutParams().width = size;
        dot.getLayoutParams().height = size;
        dot.setSelected(selected);
        int color = swatch.hex().isEmpty() ? defaultAccent : ThemeTokens.parseHex(swatch.hex());
        int fill = AccentAdjuster.readableColor(color, panel, 4.5);
        dot.setBackground(NativeSettingsViews.interactive(theme, 999f, fill,
            selected ? theme.fg : fill, selected ? theme.borderPx(2f) : 0, focus, theme.dp(8)));
        int checkInk = ThemeTokens.contrastRatio(Color.WHITE, fill) >= ThemeTokens.contrastRatio(Color.BLACK, fill)
            ? Color.WHITE : Color.BLACK;
        Drawable check = selected ? ThemeIcons.get(getContext(), "ic_check", checkInk) : null;
        dot.setForeground(check);
    }

    /** Wrap options without clipping translations, keeping each target at least 48dp tall. */
    private static final class ChoicesLayout extends ViewGroup {
        int gap;

        ChoicesLayout(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            for (int i = 0; i < getChildCount(); i++) {
                measureChild(getChildAt(i), widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            }
            setMeasuredDimension(width, resolveSize(place(width, false), heightSpec));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            place(right - left, true);
        }

        private int place(int width, boolean layOut) {
            boolean rtl = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            int used = 0, y = getPaddingTop(), lineHeight = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int w = child.getMeasuredWidth(), h = child.getMeasuredHeight();
                if (used > 0 && used + w > width) {
                    used = 0;
                    y += lineHeight + gap;
                    lineHeight = 0;
                }
                if (layOut) {
                    int x = rtl ? width - used - w : used;
                    child.layout(x, y, x + w, y + h);
                }
                used += w + gap;
                lineHeight = Math.max(lineHeight, h);
            }
            return y + lineHeight + getPaddingBottom();
        }
    }
}
