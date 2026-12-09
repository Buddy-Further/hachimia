package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UserFontStore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** Appearance preferences in the same label/control rows used by the original settings. */
final class NativeSettingsGeneral extends LinearLayout {
    private static final String[][] SKINS = skinOptions();
    private static final String[][] MODES = {{"auto", "跟随系统"}, {"light", "浅"}, {"dark", "深"}};
    private static final String[][] UI_FONTS = {{"cc", "默认"}, {"system", "跟随系统"}};
    private static final String[][] FONTS = {{"serif", "衬线"}, {"sans", "无衬线"}};
    private static final String[][] SIZES = {{"s", "小"}, {"m", "中"}, {"l", "大"}, {"xl", "特大"}};
    private static final String CUSTOM = "自定颜色";
    private static final String HEX_ERROR = "请输入六位十六进制颜色（#RRGGBB）";

    private record Choice(Button view, String key, Function<ThemePrefs, String> selected) {}
    private record Swatch(Button view, String hex) {}

    private final Activity act;
    private final Consumer<NativeTheme> onChange;
    private final List<NativeSettingsRow> rows = new ArrayList<>();
    private final List<Choice> choices = new ArrayList<>();
    private final List<Swatch> swatches = new ArrayList<>();
    private final List<NativeSettingsFlow> segments = new ArrayList<>();
    private final NativeSettingsFlow palette;
    private final Button custom, save, uiFontPick, readFontPick;
    private final LinearLayout customEditor;
    private final EditText hex;
    private List<UserFontSync.FontItem> importedFonts = List.of();
    private NativeTheme theme;
    private boolean closed;

    static NativeSettingsDialog.Page create(Context context, Activity act, NativeTheme theme, Consumer<NativeTheme> onChange) {
        var general = new NativeSettingsGeneral(context, act, theme, onChange);
        return new NativeSettingsDialog.Page(general, () -> general.closed = true);
    }

    private NativeSettingsGeneral(Context context, Activity act, NativeTheme theme, Consumer<NativeTheme> onChange) {
        super(context);
        this.act = act;
        this.theme = theme;
        this.onChange = onChange;
        setOrientation(VERTICAL);
        options("外观", "默认拾色（AGY 莫奈取色），可切换原生、「求索」「逐月」「构成」",
            SKINS, p -> p.skin, value -> ThemePrefs.saveSkin(act, value));
        options("深浅", "", MODES, p -> p.mode, value -> ThemePrefs.saveMode(act, value));
        palette = new NativeSettingsFlow(context, true);
        for (String value : NativeThemeSegHelper.ACCENT_PRESETS) {
            Button dot = swatch(value.isEmpty() ? "默认" : value, () -> pickAccent(value));
            swatches.add(new Swatch(dot, value));
        }
        custom = swatch(CUSTOM, this::toggleEditor);
        row("强调色", "按钮、链接与选中项颜色（随深浅色自动适配对比度）", palette, true);

        customEditor = new LinearLayout(context);
        customEditor.setGravity(Gravity.CENTER_VERTICAL);
        customEditor.setVisibility(GONE);
        hex = new EditText(context);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setSingleLine(true);
        hex.setSaveEnabled(false);
        hex.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(24) });
        hex.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        hex.setHint("#RRGGBB");
        hex.setContentDescription(NativeHostBridge.t(CUSTOM));
        hex.setTextDirection(View.TEXT_DIRECTION_LTR);
        hex.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        hex.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            saveCustom();
            return true;
        });
        customEditor.addView(hex, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        save = NativeSettingsViews.button(context, NativeHostBridge.t("保存"));
        save.setOnClickListener(v -> saveCustom());
        customEditor.addView(save, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(customEditor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        uiFontPick = fontOptions("界面字体", "默认用应用自带的 Inter 与思源黑体，不受系统字体主题影响",
            UI_FONTS, p -> p.uifont, value -> ThemePrefs.saveUiFont(act, value), false);
        readFontPick = fontOptions("回复字体", "Antigravity 回复正文的字体",
            FONTS, p -> p.readfont, value -> ThemePrefs.saveReadFont(act, value), true);
        options("正文字号", "对话和输入框里的字", SIZES, p -> p.fs, value -> ThemePrefs.saveFontSize(act, value));
        rows.get(rows.size() - 1).setDivided(false);
        restyle(theme);
        UserFontSync.fetchListAsync(act, list -> {
            if (closed) return;
            importedFonts = list;
            updateFontPickButtons(ThemePrefs.read(act));
        });
    }

    static String[][] skinOptions() {
        String[] keys = NativeThemeDialog.skinKeys();
        String[] labels = {"拾色", "原生", "求索", "逐月", "构成"};
        String[][] options = new String[keys.length][];
        for (int i = 0; i < keys.length; i++) options[i] = new String[] { keys[i], i < labels.length ? labels[i] : keys[i] };
        return options;
    }

    private Button fontOptions(String label, String note, String[][] options, Function<ThemePrefs, String> preference,
                               Consumer<String> saveValue, boolean readSlot) {
        var group = new NativeSettingsFlow(getContext(), true);
        for (String[] option : options) {
            Button choice = NativeSettingsViews.button(getContext(), NativeHostBridge.t(option[1]));
            choice.setOnClickListener(v -> {
                if (closed || option[0].equals(preference.apply(ThemePrefs.read(act)))) return;
                saveValue.accept(option[0]);
                applyPrefs();
            });
            group.addView(choice, new ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            choices.add(new Choice(choice, option[0], preference));
        }
        Button pick = NativeSettingsViews.button(getContext(), NativeHostBridge.t("自选…"));
        pick.setOnClickListener(v -> openUserFontPicker(readSlot));
        group.addView(pick, new ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        segments.add(group);
        row(label, note, group, false);
        return pick;
    }

    private void openUserFontPicker(boolean readSlot) {
        if (closed) return;
        UserFontSync.fetchListAsync(act, list -> {
            if (closed) return;
            importedFonts = list;
            updateFontPickButtons(ThemePrefs.read(act));
            if (list.isEmpty()) {
                Toast.makeText(act, NativeHostBridge.t("还没有导入字体"), Toast.LENGTH_SHORT).show();
                return;
            }
            ThemePrefs cur = ThemePrefs.read(act);
            String curId = UserFontStore.userFontId(readSlot ? cur.readfont : cur.uifont);
            String[] labels = new String[list.size()];
            int checked = -1;
            for (int i = 0; i < list.size(); i++) {
                UserFontSync.FontItem item = list.get(i);
                labels[i] = item.name();
                if (item.id().equals(curId)) checked = i;
            }
            AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
                .setTitle(NativeHostBridge.t(readSlot ? "回复字体" : "界面字体"))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (closed || which < 0 || which >= list.size()) return;
                    String id = list.get(which).id();
                    String pref = "u:" + id;
                    if (readSlot) ThemePrefs.saveReadFont(act, pref);
                    else ThemePrefs.saveUiFont(act, pref);
                    UserFontSync.ensureFontCached(act, id, () -> { if (!closed) applyPrefs(); });
                    applyPrefs();
                })
                .setNegativeButton(NativeHostBridge.t("取消"), null)
                .create();
            ThemeDialogHelper.showZeroAnim(dlg);
        });
    }

    private void updateFontPickButtons(ThemePrefs prefs) {
        styleFontPick(uiFontPick, prefs.uifont);
        styleFontPick(readFontPick, prefs.readfont);
    }

    private void styleFontPick(Button btn, String pref) {
        if (btn == null) return;
        String id = UserFontStore.userFontId(pref);
        boolean active = !id.isEmpty();
        String title = NativeHostBridge.t("自选…");
        if (active) {
            for (UserFontSync.FontItem item : importedFonts) {
                if (item.id().equals(id)) { title = item.name(); break; }
            }
        }
        btn.setText(title);
        NativeSettingsViews.segment(btn, theme, active);
    }

    private void options(String label, String note, String[][] options, Function<ThemePrefs, String> preference,
                         Consumer<String> saveValue) {
        var group = new NativeSettingsFlow(getContext(), true);
        for (String[] option : options) {
            Button choice = NativeSettingsViews.button(getContext(), NativeHostBridge.t(option[1]));
            choice.setOnClickListener(v -> {
                if (closed || option[0].equals(preference.apply(ThemePrefs.read(act)))) return;
                saveValue.accept(option[0]);
                applyPrefs();
            });
            group.addView(choice, new ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            choices.add(new Choice(choice, option[0], preference));
        }
        segments.add(group);
        row(label, note, group, false);
    }

    private void row(String label, String note, View controls, boolean colors) {
        var row = new NativeSettingsRow(getContext(), theme, NativeHostBridge.t(label),
            note.isEmpty() ? "" : NativeHostBridge.t(note), controls, colors);
        rows.add(row);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private Button swatch(String description, Runnable onClick) {
        Button dot = NativeSettingsViews.button(getContext(), "");
        String label = NativeHostBridge.t(description);
        dot.setContentDescription(label);
        dot.setTooltipText(label);
        dot.setOnClickListener(v -> onClick.run());
        palette.addView(dot, new ViewGroup.LayoutParams(theme.dp(33), theme.dp(44)));
        return dot;
    }

    private void pickAccent(String value) {
        if (closed) return;
        if (customEditor.getVisibility() == VISIBLE) closeEditor(false);
        ThemePrefs.saveAccent(act, value);
        applyPrefs();
    }

    private void toggleEditor() {
        if (closed) return;
        if (customEditor.getVisibility() == VISIBLE) { closeEditor(true); return; }
        String current = ThemePrefs.readAccentOverride(act, theme.dark);
        hex.setText(current.isEmpty() ? ThemeTokens.toLowerHex(theme.accent) : current);
        hex.setError(null);
        customEditor.setVisibility(VISIBLE);
        hex.requestFocus();
        hex.selectAll();
        hex.post(() -> {
            InputMethodManager ime = act.getSystemService(InputMethodManager.class);
            if (!closed && ime != null && hex.isShown() && hex.hasFocus()) ime.showSoftInput(hex, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void closeEditor(boolean restoreFocus) {
        InputMethodManager ime = act.getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(hex.getWindowToken(), 0);
        customEditor.setVisibility(GONE);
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
        return input.length() == 7 ? AccentAdjuster.normalizeHex6(input) : "";
    }

    private void applyPrefs() { onChange.accept(NativeTheme.resolve(act, ThemePrefs.read(act))); }

    void restyle(NativeTheme next) {
        theme = next;
        ThemePrefs prefs = ThemePrefs.read(act);
        for (var row : rows) row.restyle(theme);
        for (var segment : segments) {
            segment.setGap(0);
            segment.setBackground(NativeSettingsViews.shape(theme, 10f, theme.tokens.bg3, 0, 0));
            int pad = theme.dp(2);
            segment.setPadding(pad, pad, pad, pad);
        }
        for (Choice choice : choices) {
            NativeSettingsViews.segment(choice.view(), theme, choice.key().equals(choice.selected().apply(prefs)));
        }
        updateFontPickButtons(prefs);
        String current = ThemePrefs.readAccentOverride(act, theme.dark);
        boolean preset = false;
        int paper = NativeSettingsViews.panelColor(theme);
        for (Swatch s : swatches) {
            boolean selected = s.hex().equals(current);
            preset |= selected;
            int color = s.hex().isEmpty() ? theme.tokens.bg3 : AccentAdjuster.readableColor(ThemeTokens.parseHex(s.hex()), paper, 4.5);
            styleSwatch(s.view(), color, selected, s.hex().isEmpty(), false);
        }
        styleSwatch(custom, paper, !preset, false, true);
        custom.setContentDescription(NativeHostBridge.t(CUSTOM) + (preset ? "" : " " + current));
        NativeSettingsViews.control(save, theme, true);
        ((LayoutParams) save.getLayoutParams()).setMarginStart(theme.dp(8));
        save.setMaxWidth(theme.dp(120));
        customEditor.setPaddingRelative(0, theme.dp(4), 0, theme.dp(8));
        NativeSettingsViews.control(hex, theme, false);
        hex.setHintTextColor(theme.fgMuted);
        hex.setHighlightColor(theme.selectionBg);
    }

    private void styleSwatch(Button dot, int color, boolean selected, boolean reset, boolean wheel) {
        dot.getLayoutParams().width = theme.dp(33);
        dot.getLayoutParams().height = theme.dp(44);
        dot.setSelected(selected);
        NativeSettingsViews.action(dot, theme, 999f, 0, 0, 0);
        dot.setForeground(new NativeAccentSwatch(theme, color, selected, reset, wheel));
        dot.setForegroundGravity(Gravity.FILL);
    }
}
