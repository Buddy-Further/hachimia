package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 原生外观弹窗分段控件与标题行辅助（从 NativeThemeDialog 拆分，保持单文件 <= 450 行）。
 */
final class NativeThemeSegHelper {
    record SegmentGroup(
        LinearLayout track,
        GradientDrawable trackBg,
        List<SegmentItem> items,
        Function<ThemePrefs, String> selector
    ) {}

    record SegmentItem(
        String key,
        TextView btn,
        GradientDrawable btnBg,
        boolean fontPreview
    ) {}

    private NativeThemeSegHelper() {}

    static TextView addSectionTitle(Activity act, NativeTheme t, LinearLayout parent, String text, boolean topSpace) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12.5f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = t.dp(topSpace ? 12 : 4);
        lp.bottomMargin = t.dp(6);
        parent.addView(tv, lp);
        return tv;
    }

    static SegmentGroup buildSegmentGroup(
        Activity act,
        NativeTheme t,
        LinearLayout parent,
        String[][] options,
        boolean fontPreview,
        Function<ThemePrefs, String> selector,
        Consumer<String> onPick
    ) {
        HorizontalScrollView scroll = new HorizontalScrollView(act);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout track = new LinearLayout(act);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setGravity(Gravity.CENTER_VERTICAL);
        track.setClipChildren(false);
        track.setClipToPadding(false);
        int pad = t.dp(2);
        track.setPadding(pad, pad, pad, pad);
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
            btn.setIncludeFontPadding(false);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(13f));
            btn.setPadding(t.dp(12), t.dp(6), t.dp(12), t.dp(6));
            btn.setClickable(true);
            btn.setFocusable(true);
            btn.setStateListAnimator(null);

            GradientDrawable btnBg = new GradientDrawable();
            btn.setBackground(btnBg);
            btn.setOnClickListener(v -> onPick.accept(key));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(t.dp(2));
            track.addView(btn, lp);
            items.add(new SegmentItem(key, btn, btnBg, fontPreview));
        }

        scroll.addView(track, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new SegmentGroup(track, trackBg, items, selector);
    }

    static void styleSegmentGroups(Activity act, NativeTheme t, ThemePrefs p, List<SegmentGroup> groups) {
        SkinRules rules = t.tokens.rules;
        int hairlinePx = t.tokens.borderCardDp > 0f ? t.borderPx(t.tokens.borderCardDp) : 0;
        int activeStrokePx = t.borderPx(1.5f);
        float trackRadius = rules.isHardEdge() ? 0f : t.dpF(rules.isSoftTonal() ? 18f : 10f);
        float pillRadius = rules.isHardEdge() ? 0f : t.dpF(rules.isSoftTonal() ? 16f : 8f);
        int trackPad = rules.isHardEdge() ? t.dp(1) : (rules.isSoftTonal() ? 0 : t.dp(2));
        int trackBgColor = (rules.isHardEdge() || rules.isSoftTonal()) ? Color.TRANSPARENT : t.tokens.bg3;
        int trackStrokePx = rules.isHardEdge() ? activeStrokePx : (rules.isSoftTonal() ? Math.max(1, hairlinePx) : 0);
        int trackStrokeCol = rules.isHardEdge() ? t.fg : t.tokens.borderSubtle;
        int panelBg = rules.panelBgColor(t.tokens, t.dark);
        int shadowCol = SkinVisuals.cardShadowColor(rules, t.dark);
        float activeElev = (rules.isHardEdge() || rules.isSoftTonal()) ? 0f : t.dpF(1.5f);

        for (SegmentGroup group : groups) {
            group.track().setPadding(trackPad, trackPad, trackPad, trackPad);
            group.trackBg().setCornerRadius(trackRadius);
            group.trackBg().setColor(trackBgColor);
            group.trackBg().setStroke(trackStrokePx, trackStrokeCol);
            String selected = group.selector().apply(p);
            for (SegmentItem item : group.items()) {
                boolean active = item.key().equals(selected);
                item.btnBg().setCornerRadius(pillRadius);
                if (active) {
                    int fill = rules.isHardEdge() ? t.tokens.accentBtn : (rules.isSoftTonal() ? t.tokens.sc : panelBg);
                    int ink = rules.isHardEdge() ? t.tokens.onAccent : (rules.isSoftTonal() ? t.tokens.onSc : t.fg);
                    item.btnBg().setColor(fill);
                    item.btn().setTextColor(ink);
                    ThemeDialogHelper.applyLightShadow(item.btn(), activeElev, shadowCol);
                } else {
                    item.btnBg().setColor(Color.TRANSPARENT);
                    item.btn().setTextColor(t.fgSub);
                    ThemeDialogHelper.applyLightShadow(item.btn(), 0f, 0);
                }
                Typeface base = item.fontPreview()
                    ? ("serif".equals(item.key()) ? NativeFontLoader.serifTypeface(act) : t.uiTypeface)
                    : t.uiTypeface;
                item.btn().setTypeface(active ? mediumOrBold(base, rules.isHardEdge()) : base);
            }
        }
    }

    private static Typeface mediumOrBold(Typeface base, boolean hardEdge) {
        if (base == null) return Typeface.DEFAULT;
        if (hardEdge) return Typeface.create(base, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) {
            return Typeface.create(base, 500, false);
        }
        return base;
    }
}
