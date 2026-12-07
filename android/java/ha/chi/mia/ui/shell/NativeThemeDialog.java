package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 原生外观与排版实时选择器（5 套皮肤 + 明暗 + 字体 + 字号，R3 零动画即点即现，≤ 450 行）。
 */
public final class NativeThemeDialog {
    private static final String[][] SKIN_OPTIONS = {
        { ThemePrefs.SKIN_SHISE, "拾色" },
        { ThemePrefs.SKIN_NATIVE, "原生" },
        { ThemePrefs.SKIN_QIUSUO, "求索" },
        { ThemePrefs.SKIN_ZHUYUE, "逐月" },
        { ThemePrefs.SKIN_GOUCHENG, "构成" }
    };

    private static final String[][] MODE_OPTIONS = {
        { "auto", "跟随系统" },
        { "light", "浅色" },
        { "dark", "深色" }
    };

    private static final String[][] FONT_OPTIONS = {
        { "sans", "黑体" },
        { "serif", "宋体" }
    };

    private static final String[][] SIZE_OPTIONS = {
        { "s", "小" },
        { "m", "中" },
        { "l", "大" },
        { "xl", "特大" }
    };

    private NativeThemeDialog() {}

    public static void show(Activity act, NativeTheme current, Consumer<NativeTheme> onThemeSelected) {
        if (act == null || act.isFinishing() || onThemeSelected == null) return;

        final ThemePrefs[] prefsRef = { ThemePrefs.read(act) };
        final NativeTheme[] themeRef = {
            current != null ? current : NativeTheme.resolve(act, prefsRef[0])
        };
        final String wallHex = NativeHostBridge.wallColor(act);
        final NativeTheme init = themeRef[0];

        LinearLayout header = new LinearLayout(act);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(init.dp(20), init.dp(16), init.dp(20), init.dp(6));
        TextView titleView = new TextView(act);
        titleView.setText(NativeHostBridge.t("外观与排版"));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        header.addView(titleView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(init.dp(20), init.dp(4), init.dp(20), init.dp(12));
        scroll.addView(body, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final List<TextView> sectionTitles = new ArrayList<>();
        final List<SkinRow> skinRows = new ArrayList<>();
        final List<SegmentGroup> segmentGroups = new ArrayList<>();
        final AlertDialog[] dialogRef = new AlertDialog[1];
        final GradientDrawable dialogBg = new GradientDrawable();

        final Runnable restyle = () -> {
            NativeTheme t = themeRef[0];
            ThemePrefs p = prefsRef[0];
            boolean effectiveDark = ThemePrefs.isModeDark(act, p.mode);
            boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(t.skin);

            titleView.setTextColor(t.fg);
            titleView.setTypeface(t.bodyBoldTypeface);

            for (TextView st : sectionTitles) {
                st.setTextColor(t.fgSub);
                st.setTypeface(t.bodyBoldTypeface);
            }

            float cardRadius = t.tokens.cornerCardDp <= 0f ? 0f : t.dpF(10f);
            int hairlinePx = t.tokens.hasHairline ? Math.max(1, t.dp(0.5f)) : 0;
            int activeStrokePx = Math.max(1, t.dp(1.5f));
            int dotStrokeColor = ThemeTokens.withAlpha(t.fg, 0x33);
            int dotStrokePx = Math.max(1, t.dp(0.75f));

            for (SkinRow row : skinRows) {
                boolean active = row.key().equals(p.skin);
                ThemeTokens preview = ThemePalettes.forWebSkin(row.key(), wallHex, effectiveDark, 1.0f, false);
                row.cardBg().setCornerRadius(cardRadius);
                row.cardBg().setColor(active ? t.tokens.navActiveBg : t.tokens.bg3);
                row.cardBg().setStroke(active ? activeStrokePx : hairlinePx,
                    active ? t.accent : t.tokens.borderSubtle);

                row.dotBgDr().setColor(preview.bg);
                row.dotBgDr().setStroke(dotStrokePx, dotStrokeColor);
                row.dotBubbleDr().setColor(preview.userBubble);
                row.dotBubbleDr().setStroke(dotStrokePx, dotStrokeColor);
                row.dotAccentDr().setColor(preview.accent);
                row.dotAccentDr().setStroke(dotStrokePx, dotStrokeColor);

                row.label().setTextColor(active ? t.tokens.navActiveFg : t.fg);
                row.label().setTypeface(active ? t.bodyBoldTypeface : t.bodyTypeface);

                Drawable checkDr = active ? ThemeIcons.get(act, "ic_check", t.accent) : null;
                row.check().setImageDrawable(checkDr);
                row.check().setVisibility(active && checkDr != null ? View.VISIBLE : View.INVISIBLE);
            }

            float trackRadius = t.tokens.cornerChipDp <= 0f ? 0f : t.dpF(10f);
            float pillRadius = t.tokens.cornerChipDp <= 0f ? 0f : t.dpF(8f);
            for (SegmentGroup group : segmentGroups) {
                group.trackBg().setCornerRadius(trackRadius);
                group.trackBg().setColor(t.tokens.bg3);
                group.trackBg().setStroke(gc ? activeStrokePx : 0, gc ? t.fg : 0);
                String selected = group.selector().apply(p);
                for (SegmentItem item : group.items()) {
                    boolean active = item.key().equals(selected);
                    item.btnBg().setCornerRadius(pillRadius);
                    item.btnBg().setColor(active ? t.tokens.accentBtn : Color.TRANSPARENT);
                    item.btn().setTextColor(active ? t.tokens.onAccent : t.fg);
                    if (item.fixedTypeface() != null) {
                        item.btn().setTypeface(Typeface.create(
                            item.fixedTypeface(), active ? Typeface.BOLD : Typeface.NORMAL));
                    } else {
                        item.btn().setTypeface(active ? t.bodyBoldTypeface : t.bodyTypeface);
                    }
                }
            }

            dialogBg.setColor(t.tokens.bg2);
            dialogBg.setCornerRadius(gc ? 0f : t.dpF(t.tokens.cornerCardDp));
            int dlgStrokePx = t.tokens.borderCardDp > 0f
                ? Math.max(1, Math.round(t.dpF(t.tokens.borderCardDp))) : 0;
            dialogBg.setStroke(dlgStrokePx, gc ? t.fg : t.tokens.borderSubtle);

            AlertDialog dlg = dialogRef[0];
            if (dlg != null) {
                Window w = dlg.getWindow();
                if (w != null) {
                    w.setBackgroundDrawable(dialogBg);
                }
                Button neg = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (neg != null) {
                    neg.setTextColor(t.accent);
                    neg.setTypeface(t.bodyBoldTypeface);
                }
            }
        };

        final Consumer<ThemePrefs> applyPrefs = updated -> {
            prefsRef[0] = updated;
            NativeTheme next = NativeTheme.resolve(act, updated);
            themeRef[0] = next;
            onThemeSelected.accept(next);
            restyle.run();
        };

        // ── 第 1 节：皮肤 ──
        sectionTitles.add(addSectionTitle(act, init, body, NativeHostBridge.t("皮肤"), false));
        for (int i = 0; i < SKIN_OPTIONS.length; i++) {
            String key = SKIN_OPTIONS[i][0];
            String labelKey = SKIN_OPTIONS[i][1];
            SkinRow row = buildSkinRow(act, init, key, NativeHostBridge.t(labelKey));
            row.card().setOnClickListener(v -> {
                ThemePrefs.saveSkin(act, key);
                applyPrefs.accept(prefsRef[0].withSkin(key));
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = init.dp(i == SKIN_OPTIONS.length - 1 ? 2 : 6);
            body.addView(row.card(), lp);
            skinRows.add(row);
        }

        // ── 第 2 节：明暗 ──
        sectionTitles.add(addSectionTitle(act, init, body, NativeHostBridge.t("明暗"), true));
        segmentGroups.add(buildSegmentGroup(act, init, body, MODE_OPTIONS, false, p -> p.mode, key -> {
            ThemePrefs.saveMode(act, key);
            applyPrefs.accept(prefsRef[0].withMode(key));
        }));

        // ── 第 3 节：字体 ──
        sectionTitles.add(addSectionTitle(act, init, body, NativeHostBridge.t("字体"), true));
        segmentGroups.add(buildSegmentGroup(act, init, body, FONT_OPTIONS, true, p -> p.readfont, key -> {
            ThemePrefs.saveReadFont(act, key);
            applyPrefs.accept(prefsRef[0].withReadFont(key));
        }));

        // ── 第 4 节：字号 ──
        sectionTitles.add(addSectionTitle(act, init, body, NativeHostBridge.t("字号"), true));
        segmentGroups.add(buildSegmentGroup(act, init, body, SIZE_OPTIONS, false, p -> p.fs, key -> {
            ThemePrefs.saveFontSize(act, key);
            applyPrefs.accept(prefsRef[0].withFs(key));
        }));

        AlertDialog dialog = new AlertDialog.Builder(act, NativeTheme.resolveAlertDialogTheme(init.dark))
            .setCustomTitle(header)
            .setView(scroll)
            .setNegativeButton(NativeHostBridge.t("关闭"), null)
            .create();
        dialogRef[0] = dialog;

        Window window = dialog.getWindow();
        if (window != null) {
            window.setWindowAnimations(0);
            window.setBackgroundDrawable(dialogBg);
        }

        restyle.run();
        dialog.show();

        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (neg != null) {
            neg.setTextColor(init.accent);
            neg.setTypeface(init.bodyBoldTypeface);
            neg.setStateListAnimator(null);
        }
    }

    private static TextView addSectionTitle(Activity act, NativeTheme t, LinearLayout parent,
                                            String text, boolean topSpace) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = t.dp(topSpace ? 12 : 4);
        lp.bottomMargin = t.dp(6);
        parent.addView(tv, lp);
        return tv;
    }

    private static SkinRow buildSkinRow(Activity act, NativeTheme t, String key, String label) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(t.dp(12), t.dp(10), t.dp(12), t.dp(10));
        card.setClickable(true);
        card.setFocusable(true);
        card.setStateListAnimator(null);

        GradientDrawable cardBg = new GradientDrawable();
        card.setBackground(cardBg);

        GradientDrawable dotBgDr = new GradientDrawable();
        dotBgDr.setShape(GradientDrawable.OVAL);
        View dotBg = makeDot(act, t, dotBgDr, 5);
        card.addView(dotBg);

        GradientDrawable dotBubbleDr = new GradientDrawable();
        dotBubbleDr.setShape(GradientDrawable.OVAL);
        View dotBubble = makeDot(act, t, dotBubbleDr, 5);
        card.addView(dotBubble);

        GradientDrawable dotAccentDr = new GradientDrawable();
        dotAccentDr.setShape(GradientDrawable.OVAL);
        View dotAccent = makeDot(act, t, dotAccentDr, 10);
        card.addView(dotAccent);

        TextView tv = new TextView(act);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setSingleLine(true);
        card.addView(tv, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView check = new ImageView(act);
        check.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(t.dp(18), t.dp(18));
        checkLp.leftMargin = t.dp(8);
        card.addView(check, checkLp);

        return new SkinRow(key, card, cardBg, dotBgDr, dotBubbleDr, dotAccentDr, tv, check);
    }

    private static View makeDot(Activity act, NativeTheme t, GradientDrawable bg, int marginEndDp) {
        View v = new View(act);
        v.setBackground(bg);
        int size = t.dp(14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.rightMargin = t.dp(marginEndDp);
        v.setLayoutParams(lp);
        return v;
    }

    private static SegmentGroup buildSegmentGroup(
        Activity act,
        NativeTheme t,
        LinearLayout parent,
        String[][] options,
        boolean fontPreview,
        Function<ThemePrefs, String> selector,
        Consumer<String> onPick
    ) {
        LinearLayout track = new LinearLayout(act);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setPadding(t.dp(3), t.dp(3), t.dp(3), t.dp(3));
        GradientDrawable trackBg = new GradientDrawable();
        track.setBackground(trackBg);

        List<SegmentItem> items = new ArrayList<>(options.length);
        for (int i = 0; i < options.length; i++) {
            String key = options[i][0];
            String label = NativeHostBridge.t(options[i][1]);
            TextView btn = new TextView(act);
            btn.setText(label);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            btn.setPadding(t.dp(6), t.dp(8), t.dp(6), t.dp(8));
            btn.setClickable(true);
            btn.setFocusable(true);
            btn.setStateListAnimator(null);

            GradientDrawable btnBg = new GradientDrawable();
            btn.setBackground(btnBg);
            btn.setOnClickListener(v -> onPick.accept(key));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = t.dp(2);
            track.addView(btn, lp);

            Typeface fixedTf = fontPreview
                ? ("serif".equals(key) ? Typeface.SERIF : Typeface.SANS_SERIF)
                : null;
            items.add(new SegmentItem(key, btn, btnBg, fixedTf));
        }

        parent.addView(track, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new SegmentGroup(trackBg, items, selector);
    }

    private record SkinRow(
        String key, LinearLayout card, GradientDrawable cardBg,
        GradientDrawable dotBgDr, GradientDrawable dotBubbleDr,
        GradientDrawable dotAccentDr, TextView label, ImageView check
    ) {}

    private record SegmentGroup(
        GradientDrawable trackBg, List<SegmentItem> items,
        Function<ThemePrefs, String> selector
    ) {}

    private record SegmentItem(
        String key, TextView btn, GradientDrawable btnBg, Typeface fixedTypeface
    ) {}
}
