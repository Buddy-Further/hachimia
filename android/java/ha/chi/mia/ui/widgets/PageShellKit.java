package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UiMotion;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 5 皮肤共享整页外壳组件库（对齐 gateway/web/style.css 黄金比例与 SkinPageMetrics 令牌）。 */
public final class PageShellKit {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private PageShellKit() {}

    static TextView uiTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) {
        TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv;
    }
    static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col);
    }
    static ImageView iconView(Context ctx) { ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return iv; }
    static LinearLayout.LayoutParams llp(int w, int h, int startPx, int topPx, int endPx, int botPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMarginStart(startPx); lp.topMargin = topPx; lp.setMarginEnd(endPx); lp.bottomMargin = botPx; return lp;
    }
    static void scrollCenter(HorizontalScrollView hsv, View child) {
        if (hsv.getWidth() <= 0 || child == null) return;
        int x = Math.max(0, child.getLeft() - (hsv.getWidth() - child.getWidth()) / 2);
        if (UiMotion.enabled()) hsv.smoothScrollTo(x, 0); else hsv.scrollTo(x, 0);
    }
    private static TextView swapAction(LinearLayout host, TextView prev, NativeTheme t, String label, String var, boolean sm, int msDp, int mtDp, Runnable cb) {
        if (prev != null) host.removeView(prev);
        if (label == null || label.isEmpty() || t == null) return null;
        TextView btn = StyledButton.makeButton(host.getContext(), t, label, var, sm, cb);
        host.addView(btn, llp(WC, WC, t.dp(msDp), t.dp(mtDp), 0, 0)); return btn;
    }

    /** 统一应用 5 皮肤卡片底板（构成 4dp 硬阴影 + 粗框，拾色无边 tonal，其余 1dp 描边）。 */
    public static void applyCardChrome(View view, NativeTheme t, GradientDrawable gd, HardShadowDrawable hsd, int padHDp, int padVDp) {
        SkinRules r = t.tokens.rules;
        int fill = SkinPageMetrics.panelBgColor(t.tokens, t.dark), ph = t.dp(padHDp), pv = t.dp(padVDp);
        if (r.isHardEdge()) {
            float sh = t.dpF(SkinPageMetrics.cardHardShadowDp(r));
            hsd.configure(fill, t.fg, t.borderPx(SkinPageMetrics.cardStrokeDp(r)), 0f, SkinPageMetrics.gcHardShadowColor(t.dark), sh, sh);
            view.setBackground(hsd); view.setClipToOutline(false); hsd.applyPaddingTo(view, ph, pv, ph, pv);
        } else {
            gd.setColor(fill); gd.setCornerRadius(t.dpF(SkinPageMetrics.cardCornerDp(r)));
            int sw = t.borderPx(SkinPageMetrics.cardStrokeDp(r));
            gd.setStroke(sw, sw > 0 ? SkinPageMetrics.cardStrokeColor(t.tokens) : 0);
            view.setBackground(gd); view.setPadding(ph, pv, ph, pv);
        }
    }

    /** 整页居中容器（16dp 左右、13dp 顶、34dp + insetB 底，支持 760/900/920 宽上限）。 */
    public static final class PageWrap extends FrameLayout {
        private final LinearLayout content;
        private NativeTheme theme;
        private int maxContentWidthDp, bottomInsetPx;

        public PageWrap(Context ctx, NativeTheme t) { this(ctx, t, SkinPageMetrics.PAGE_MAX_W_NARROW_DP); }
        public PageWrap(Context ctx, NativeTheme t, int maxContentWidthDp) {
            super(ctx); this.maxContentWidthDp = Math.max(0, maxContentWidthDp);
            setClipChildren(false); setClipToPadding(false);
            content = new LinearLayout(ctx); content.setOrientation(LinearLayout.VERTICAL);
            content.setClipChildren(false); content.setClipToPadding(false);
            addView(content, new LayoutParams(MP, WC, Gravity.CENTER_HORIZONTAL)); applyTheme(t);
        }
        public LinearLayout content() { return content; }
        public void setMaxContentWidthDp(int dp) { int n = Math.max(0, dp); if (maxContentWidthDp != n) { maxContentWidthDp = n; requestLayout(); } }
        public void setBottomInset(int px) { int n = Math.max(0, px); if (bottomInsetPx != n) { bottomInsetPx = n; syncPad(); } }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; setBackgroundColor(SkinPageMetrics.pageBgColor(t.tokens, t.dark)); syncPad(); requestLayout(); }
        private void syncPad() { if (theme != null) { int h = theme.dp(16); setPadding(h, theme.dp(SkinPageMetrics.G3_DP), h, theme.dp(SkinPageMetrics.G5_DP) + bottomInsetPx); } }
        @Override protected void onMeasure(int ws, int hs) {
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (lp != null) lp.width = (maxContentWidthDp > 0 && theme != null && MeasureSpec.getMode(ws) != MeasureSpec.UNSPECIFIED)
                ? Math.min(Math.max(0, MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight()), theme.dp(maxContentWidthDp)) : MP;
            super.onMeasure(ws, hs);
        }
    }

    /** 节头（上 21dp / 下 13dp；可选 34×34dp 图标块 + 15.5sp 标题 + 12.5sp 副标题 + 右侧幽灵按钮）。 */
    public static final class SectionHeader extends LinearLayout {
        private final FrameLayout iconBox;
        private final ImageView iconIv;
        private final GradientDrawable iconBg = new GradientDrawable();
        private final TextView titleView, subtitleView;
        private TextView actionBtn;
        private NativeTheme theme;
        private String iconName = "";
        private int toneColor;

        public SectionHeader(Context ctx, NativeTheme t, String title) { this(ctx, t, null, 0, title, null); }
        public SectionHeader(Context ctx, NativeTheme t, String iconName, int toneColor, String title, String subtitle) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setBaselineAligned(false);
            setClipChildren(false); setClipToPadding(false);
            iconBox = new FrameLayout(ctx); iconBox.setBackground(iconBg);
            iconIv = iconView(ctx); iconBox.addView(iconIv, new FrameLayout.LayoutParams(t.dp(18), t.dp(18), Gravity.CENTER));
            addView(iconBox, llp(t.dp(34), t.dp(34), 0, 0, t.dp(12), 0));
            LinearLayout col = new LinearLayout(ctx); col.setOrientation(VERTICAL);
            titleView = uiTv(ctx, t, 15.5f, true, t.fg); titleView.setLetterSpacing(0.01f); col.addView(titleView, new LayoutParams(MP, WC));
            subtitleView = uiTv(ctx, t, 12.5f, false, t.tokens.fg3Decor); col.addView(subtitleView, llp(MP, WC, 0, t.dp(2), 0, 0));
            addView(col, new LayoutParams(0, WC, 1f));
            setLayoutParams(llp(MP, WC, 0, t.dp(SkinPageMetrics.G4_DP), 0, t.dp(SkinPageMetrics.G3_DP)));
            this.iconName = iconName == null ? "" : iconName; this.toneColor = toneColor;
            setTitle(title); setSubtitle(subtitle); applyTheme(t);
        }
        public void setIcon(String name, int tone) { iconName = name == null ? "" : name; toneColor = tone; if (theme != null) syncIcon(); }
        public void setTitle(String title) { titleView.setText(title == null ? "" : title); }
        public void setSubtitle(String sub) { String s = sub == null ? "" : sub; subtitleView.setText(s); subtitleView.setVisibility(s.isEmpty() ? GONE : VISIBLE); }
        public TextView setAction(String label, Runnable onClick) { return actionBtn = swapAction(this, actionBtn, theme, label, "ghost", true, 8, 0, onClick); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; styleTv(titleView, t, 15.5f, true, t.fg); styleTv(subtitleView, t, 12.5f, false, t.tokens.fg3Decor);
            syncIcon(); if (actionBtn != null) StyledButton.styleButton(actionBtn, t, "ghost", true);
        }
        private void syncIcon() {
            if (iconName.isEmpty()) { iconBox.setVisibility(GONE); return; }
            iconBox.setVisibility(VISIBLE); int tint = toneColor != 0 ? toneColor : theme.accent;
            iconBg.setColor(SkinPageMetrics.sectionIconBgColor(theme.tokens, tint));
            iconBg.setCornerRadius(theme.dpF(SkinPageMetrics.sectionIconCornerDp(theme.tokens.rules)));
            ThemeIcons.applyTo(iconIv, iconName, tint);
        }
    }

    /** 面板卡片列表（5 皮肤卡片底板 + 构成 4dp 硬阴影；行间自动插 1dp 发丝线，首尾不加线）。 */
    public static final class CardList extends LinearLayout {
        private final GradientDrawable cardBg = new GradientDrawable();
        private final HardShadowDrawable hardBg = new HardShadowDrawable();
        private final List<View> rows = new ArrayList<>(), dividers = new ArrayList<>();
        private NativeTheme theme;
        private int padHDp = SkinPageMetrics.G3_DP, padVDp = 2;

        public CardList(Context ctx, NativeTheme t) { super(ctx); setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false); applyTheme(t); }
        public void setContentPaddingDp(int hDp, int vDp) { padHDp = Math.max(0, hDp); padVDp = Math.max(0, vDp); if (theme != null) applyCardChrome(this, theme, cardBg, hardBg, padHDp, padVDp); }
        public void addRow(View row) {
            if (row == null) return;
            if (!rows.isEmpty() && theme != null) {
                View d = new View(getContext()); d.setBackgroundColor(theme.divider);
                addView(d, new LayoutParams(MP, theme.borderPx(1f))); dividers.add(d);
            }
            rows.add(row); addView(row);
        }
        public void clearRows() { removeAllViews(); rows.clear(); dividers.clear(); }
        public int rowCount() { return rows.size(); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; applyCardChrome(this, t, cardBg, hardBg, padHDp, padVDp);
            for (View d : dividers) { d.setBackgroundColor(t.divider); ViewGroup.LayoutParams lp = d.getLayoutParams(); if (lp != null) lp.height = t.borderPx(1f); }
        }
    }

    /** KPI 指标瓦片（12sp 标签 + 22sp 等宽粗数字 + 可选 11.5sp 副说明 + 可选零分配进度指示条）。 */
    public static final class KpiTile extends LinearLayout {
        private final GradientDrawable cardBg = new GradientDrawable();
        private final HardShadowDrawable hardBg = new HardShadowDrawable();
        private final TextView labelView, valueView, subView;
        private final MiniBar barView;
        private NativeTheme theme;
        private int valueColor, barColor;
        private float progress = -1f;

        public KpiTile(Context ctx, NativeTheme t, String label, String value, String sub) {
            super(ctx); setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false);
            labelView = uiTv(ctx, t, 12f, false, t.fgMuted); addView(labelView, new LayoutParams(MP, WC));
            valueView = uiTv(ctx, t, 22f, true, t.fg); valueView.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
            addView(valueView, llp(MP, WC, 0, t.dp(4), 0, 0));
            subView = uiTv(ctx, t, 11.5f, false, t.tokens.fg3Decor); addView(subView, llp(MP, WC, 0, t.dp(3), 0, 0));
            barView = new MiniBar(ctx); barView.setVisibility(GONE); addView(barView, llp(MP, t.dp(6), 0, t.dp(8), 0, 0));
            setLabel(label); setValue(value); setSub(sub); applyTheme(t);
        }
        public void setLabel(String s) { labelView.setText(s == null ? "" : s); }
        public void setValue(String s) { valueView.setText(s == null ? "" : s); }
        public void setValueColor(int col) { valueColor = col; if (theme != null) valueView.setTextColor(col != 0 ? col : theme.fg); }
        public void setSub(String s) { String v = s == null ? "" : s; subView.setText(v); subView.setVisibility(v.isEmpty() ? GONE : VISIBLE); }
        public void setProgress(float fraction, int color) { progress = fraction; barColor = color; barView.setVisibility(fraction < 0f ? GONE : VISIBLE); if (theme != null) syncBar(); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; applyCardChrome(this, t, cardBg, hardBg, 14, 12);
            styleTv(labelView, t, 12f, false, t.fgMuted); styleTv(valueView, t, 22f, true, valueColor != 0 ? valueColor : t.fg);
            styleTv(subView, t, 11.5f, false, t.tokens.fg3Decor); syncBar();
        }
        private void syncBar() { barView.cfg(progress, theme.tokens.bg3, barColor != 0 ? barColor : theme.accent, theme.dpF(theme.tokens.rules.cornerOrZeroDp(3f))); }
        private static final class MiniBar extends View {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private float f, r; private int tr, fl;
            MiniBar(Context c) { super(c); p.setStyle(Paint.Style.FILL); }
            void cfg(float f, int tr, int fl, float r) { this.f = Math.max(0f, Math.min(1f, f)); this.tr = tr; this.fl = fl; this.r = r; invalidate(); }
            @Override protected void onDraw(Canvas c) {
                float w = getWidth(), h = getHeight(); if (w <= 0f || h <= 0f) return;
                p.setColor(tr); c.drawRoundRect(0f, 0f, w, h, r, r, p);
                if (f > 0f) { p.setColor(fl); c.drawRoundRect(0f, 0f, w * f, h, r, r, p); }
            }
        }
    }

    private abstract static class BaseStrip<T> extends HorizontalScrollView {
        final LinearLayout row; final List<T> items = new ArrayList<>();
        NativeTheme theme; String activeId = ""; Consumer<String> onSelect;

        BaseStrip(Context ctx) {
            super(ctx); setHorizontalScrollBarEnabled(false); setOverScrollMode(OVER_SCROLL_NEVER);
            row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            addView(row, new LayoutParams(WC, WC));
        }
        public void setOnSelect(Consumer<String> cb) { onSelect = cb; }
        public String getActiveId() { return activeId; }
        public void setActive(String id) {
            activeId = id == null ? "" : id; syncAll();
            for (T it : items) if (itemId(it).equals(activeId)) { post(() -> scrollCenter(this, itemView(it))); break; }
        }
        void selectClick(String id) { setActive(id); if (onSelect != null) onSelect.accept(id); }
        void syncAll() { for (T it : items) syncOne(it); }
        abstract String itemId(T item);
        abstract View itemView(T item);
        abstract void syncOne(T item);
    }

    /** 页内分区横滚导航条（反色高亮激活项 + 可选等宽计数胶囊 + 平滑滚入视野）。 */
    public static final class SubnavStrip extends BaseStrip<SubnavStrip.Item> {
        public record TabSpec(String id, String label, int count) {}
        static final class Item {
            final String id; final LinearLayout pill; final TextView label, cnt;
            final GradientDrawable pillBg = new GradientDrawable(), cntBg = new GradientDrawable();
            Item(String id, LinearLayout p, TextView l, TextView c) { this.id = id; this.pill = p; this.label = l; this.cnt = c; }
        }
        public SubnavStrip(Context ctx, NativeTheme t) { super(ctx); applyTheme(t); }
        public void setTabs(List<TabSpec> tabs) { row.removeAllViews(); items.clear(); if (tabs != null) for (TabSpec ts : tabs) addTab(ts.id(), ts.label(), ts.count()); syncAll(); }
        public void addTab(String id, String label, int count) {
            if (theme == null) return;
            Context ctx = getContext();
            LinearLayout pill = new LinearLayout(ctx); pill.setOrientation(LinearLayout.HORIZONTAL); pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setPadding(theme.dp(11), theme.dp(6), theme.dp(11), theme.dp(6));
            pill.setClickable(true); pill.setFocusable(true); pill.setStateListAnimator(null);
            TextView tv = uiTv(ctx, theme, 13.5f, false, theme.fgSub); tv.setText(label == null ? "" : label); tv.setSingleLine(true); pill.addView(tv);
            TextView cnt = uiTv(ctx, theme, 11f, false, theme.tokens.fg3Decor);
            cnt.setSingleLine(true); cnt.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
            cnt.setPadding(theme.dp(5), theme.dp(2), theme.dp(5), theme.dp(2));
            if (count >= 0) { cnt.setText(String.valueOf(count)); cnt.setVisibility(VISIBLE); } else cnt.setVisibility(GONE);
            pill.addView(cnt, llp(WC, WC, theme.dp(6), 0, 0, 0));
            Item it = new Item(id == null ? "" : id, pill, tv, cnt); pill.setBackground(it.pillBg); cnt.setBackground(it.cntBg);
            pill.setOnClickListener(v -> selectClick(it.id));
            row.addView(pill, llp(WC, WC, items.isEmpty() ? 0 : theme.dp(4), 0, 0, 0)); items.add(it); syncOne(it);
        }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; setBackgroundColor(SkinPageMetrics.pageBgColor(t.tokens, t.dark));
            row.setPadding(t.dp(16), t.dp(8), t.dp(16), t.dp(8)); syncAll();
        }
        @Override String itemId(Item it) { return it.id; }
        @Override View itemView(Item it) { return it.pill; }
        @Override void syncOne(Item it) {
            if (theme == null) return;
            SkinRules r = theme.tokens.rules; boolean on = it.id.equals(activeId);
            int bg = on ? SkinPageMetrics.subnavActiveBg(theme.tokens) : 0, fg = on ? SkinPageMetrics.subnavActiveFg(theme.tokens) : theme.fgSub;
            it.pillBg.setColor(bg); it.pillBg.setCornerRadius(theme.dpF(r.isHardEdge() ? 0f : (r.isSoftTonal() ? 999f : 8f)));
            it.pillBg.setStroke(on && r.isHardEdge() ? theme.borderPx(1.5f) : 0, theme.fg);
            styleTv(it.label, theme, 13.5f, on, fg);
            it.cnt.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f)); it.cnt.setTypeface(theme.monoTypeface);
            it.cnt.setTextColor(on ? fg : theme.tokens.fg3Decor);
            it.cntBg.setColor(on ? ThemeTokens.withAlpha(fg, 0x36) : theme.tokens.bg3); it.cntBg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(5f)));
        }
    }

    /** 横滚筛选标签条（使用 chipCornerDp / chipStrokeDp / chipActiveBg / chipActiveFg）。 */
    public static final class FilterChipStrip extends BaseStrip<FilterChipStrip.Item> {
        public record ChipSpec(String id, String label, int count) {}
        static final class Item {
            final String id; final TextView view; final GradientDrawable bg = new GradientDrawable();
            Item(String id, TextView v) { this.id = id; this.view = v; }
        }
        public FilterChipStrip(Context ctx, NativeTheme t) { super(ctx); applyTheme(t); }
        public void setChips(List<ChipSpec> chips) { row.removeAllViews(); items.clear(); if (chips != null) for (ChipSpec cs : chips) addChip(cs.id(), cs.label(), cs.count()); syncAll(); }
        public void addChip(String id, String label, int count) {
            if (theme == null) return;
            TextView tv = uiTv(getContext(), theme, 13f, false, theme.fgSub);
            tv.setText((label == null ? "" : label) + (count >= 0 ? " " + count : ""));
            tv.setSingleLine(true); tv.setClickable(true); tv.setFocusable(true); tv.setStateListAnimator(null);
            tv.setPadding(theme.dp(11), theme.dp(5), theme.dp(11), theme.dp(5));
            Item ci = new Item(id == null ? "" : id, tv); tv.setBackground(ci.bg);
            tv.setOnClickListener(v -> selectClick(ci.id));
            row.addView(tv, llp(WC, WC, items.isEmpty() ? 0 : theme.dp(6), 0, 0, 0)); items.add(ci); syncOne(ci);
        }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; syncAll(); }
        @Override String itemId(Item ci) { return ci.id; }
        @Override View itemView(Item ci) { return ci.view; }
        @Override void syncOne(Item ci) {
            if (theme == null) return;
            SkinRules r = theme.tokens.rules; boolean on = ci.id.equals(activeId);
            int bg = on ? SkinPageMetrics.chipActiveBg(theme.tokens) : SkinPageMetrics.panelBgColor(theme.tokens, theme.dark);
            int fg = on ? SkinPageMetrics.chipActiveFg(theme.tokens) : theme.fgSub;
            int sw = theme.borderPx(SkinPageMetrics.chipStrokeDp(r, on));
            int sc = r.isHardEdge() ? theme.fg : (on ? bg : (r.isSoftTonal() ? theme.tokens.borderSubtle : theme.border));
            ci.bg.setColor(bg); ci.bg.setCornerRadius(theme.dpF(SkinPageMetrics.chipCornerDp(r)));
            ci.bg.setStroke(sw, sw > 0 ? sc : 0); styleTv(ci.view, theme, 13f, on, fg);
        }
    }

    /** 紧凑状态胶囊（neutral/ok/warn/err/acc + 可选双环 sdot 指示灯 + 11.5sp 文案）。 */
    public static final class StatusPill extends LinearLayout {
        private final DotRing dot;
        private final TextView label;
        private final GradientDrawable bg = new GradientDrawable();
        private NativeTheme theme;
        private String kind;
        private boolean showDot;

        public StatusPill(Context ctx, NativeTheme t, String kind, String text, boolean showDot) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setBackground(bg); setPadding(t.dp(8), t.dp(3), t.dp(8), t.dp(3));
            dot = new DotRing(ctx); addView(dot, llp(t.dp(11), t.dp(11), 0, 0, t.dp(5), 0));
            label = uiTv(ctx, t, 11.5f, false, t.fgSub); label.setSingleLine(true); addView(label);
            this.kind = kind == null ? "neutral" : kind; this.showDot = showDot;
            label.setText(text == null ? "" : text); applyTheme(t);
        }
        public void setStatus(String kind, String text) { this.kind = kind == null ? "neutral" : kind; label.setText(text == null ? "" : text); if (theme != null) sync(); }
        public void setShowDot(boolean show) { showDot = show; dot.setVisibility(show ? VISIBLE : GONE); }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; sync(); }
        private void sync() {
            SkinRules r = theme.tokens.rules; boolean neu = "neutral".equals(kind);
            int fill = SkinPageMetrics.statusPillBg(theme.tokens, kind, theme.dark), fg = SkinPageMetrics.statusPillFg(theme.tokens, kind, theme.dark);
            bg.setColor(fill); bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(999f)));
            bg.setStroke(r.isHardEdge() ? theme.borderPx(1f) : 0, neu ? theme.fg : fg);
            styleTv(label, theme, 11.5f, false, fg); dot.setVisibility(showDot ? VISIBLE : GONE);
            dot.cfg(neu ? theme.tokens.bg4 : fg, SkinPageMetrics.panelBgColor(theme.tokens, theme.dark), neu ? theme.border : ThemeTokens.withAlpha(fg, 0x4D), theme.density);
        }
        private static final class DotRing extends View {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private int d, g, r; private float den = 1f;
            DotRing(Context c) { super(c); p.setStyle(Paint.Style.FILL); }
            void cfg(int d, int g, int r, float den) { this.d = d; this.g = g; this.r = r; this.den = den; invalidate(); }
            @Override protected void onDraw(Canvas c) {
                float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f, ro = Math.min(cx, cy);
                p.setColor(r); c.drawCircle(cx, cy, ro, p); p.setColor(g); c.drawCircle(cx, cy, Math.max(0f, ro - den), p);
                p.setColor(d); c.drawCircle(cx, cy, Math.max(1f, ro - 2.2f * den), p);
            }
        }
    }

    /** 空态占位视图（居中图标 + 标题 + 说明 + 可选主操作按钮）。 */
    public static final class EmptyState extends LinearLayout {
        private final ImageView iconIv;
        private final TextView titleView, subView;
        private TextView actionBtn;
        private NativeTheme theme;
        private String iconName = "";

        public EmptyState(Context ctx, NativeTheme t, String iconName, String title, String subtitle) {
            super(ctx); setOrientation(VERTICAL); setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(t.dp(24), t.dp(32), t.dp(24), t.dp(32));
            iconIv = iconView(ctx); addView(iconIv, llp(t.dp(32), t.dp(32), 0, 0, 0, t.dp(10)));
            titleView = uiTv(ctx, t, 15f, true, t.fg); titleView.setGravity(Gravity.CENTER); addView(titleView, new LayoutParams(WC, WC));
            subView = uiTv(ctx, t, 13f, false, t.tokens.fg3Decor); subView.setGravity(Gravity.CENTER); addView(subView, llp(WC, WC, 0, t.dp(6), 0, 0));
            setContent(iconName, title, subtitle); applyTheme(t);
        }
        public void setContent(String icon, String title, String sub) {
            iconName = icon == null ? "" : icon; iconIv.setVisibility(iconName.isEmpty() ? GONE : VISIBLE);
            titleView.setText(title == null ? "" : title);
            String s = sub == null ? "" : sub; subView.setText(s); subView.setVisibility(s.isEmpty() ? GONE : VISIBLE);
            if (theme != null && !iconName.isEmpty()) ThemeIcons.applyTo(iconIv, iconName, theme.tokens.fg3Decor);
        }
        public TextView setAction(String label, Runnable onClick) { return actionBtn = swapAction(this, actionBtn, theme, label, "primary", false, 0, 14, onClick); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; if (!iconName.isEmpty()) ThemeIcons.applyTo(iconIv, iconName, t.tokens.fg3Decor);
            styleTv(titleView, t, 15f, true, t.fg); styleTv(subView, t, 13f, false, t.tokens.fg3Decor);
            if (actionBtn != null) StyledButton.styleButton(actionBtn, t, "primary", false);
        }
    }

    /** 语义提示条（info / warn / err 底色框 + 图标 + 文案 + 可选右侧操作键）。 */
    public static final class BannerView extends LinearLayout {
        private final ImageView iconIv;
        private final TextView msgView;
        private final GradientDrawable bg = new GradientDrawable();
        private TextView actionBtn;
        private NativeTheme theme;
        private String kind = "info";

        public BannerView(Context ctx, NativeTheme t, String kind, String message) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setBaselineAligned(false);
            setBackground(bg); setPadding(t.dp(SkinPageMetrics.G3_DP), t.dp(10), t.dp(SkinPageMetrics.G3_DP), t.dp(10));
            iconIv = iconView(ctx); addView(iconIv, llp(t.dp(18), t.dp(18), 0, 0, t.dp(10), 0));
            msgView = uiTv(ctx, t, 13f, false, t.fgSub); addView(msgView, new LayoutParams(0, WC, 1f));
            setBanner(kind, message); applyTheme(t);
        }
        public void setBanner(String kind, String msg) { this.kind = kind == null ? "info" : kind; msgView.setText(msg == null ? "" : msg); if (theme != null) sync(); }
        public TextView setAction(String label, Runnable onClick) { return actionBtn = swapAction(this, actionBtn, theme, label, "ghost", true, 8, 0, onClick); }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; sync(); if (actionBtn != null) StyledButton.styleButton(actionBtn, t, "ghost", true); }
        private void sync() {
            SkinRules r = theme.tokens.rules; int fill, stroke, fg, icTint; String icName;
            if ("err".equals(kind)) {
                fill = r.errBgColor(theme.tokens, theme.dark); stroke = r.isHardEdge() ? theme.errColor : r.errLineColor(theme.tokens, theme.dark);
                fg = r.errFgColor(theme.tokens, theme.dark); icTint = theme.errColor; icName = "ic_warn";
            } else if ("warn".equals(kind)) {
                fill = ThemeTokens.withAlpha(theme.warnColor, theme.dark ? 0x26 : 0x1A);
                stroke = r.isHardEdge() ? theme.warnColor : ThemeTokens.withAlpha(theme.warnColor, 0x5A);
                fg = theme.fg; icTint = theme.warnColor; icName = "ic_warn";
            } else {
                fill = theme.tokens.bg2; stroke = r.isHardEdge() ? theme.fg : theme.border; fg = theme.fgSub; icTint = theme.accent; icName = "ic_help";
            }
            bg.setColor(fill); bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(12f)));
            bg.setStroke(theme.borderPx(r.isHardEdge() ? 1.5f : 1f), stroke);
            ThemeIcons.applyTo(iconIv, icName, icTint); styleTv(msgView, theme, 13f, false, fg);
        }
    }

    /** 5 皮肤统一按钮工厂（primary / ghost / danger / subtle + small；构成 2dp 硬阴影与拾色胶囊圆角）。 */
    public static final class StyledButton {
        private StyledButton() {}
        public static TextView makeButton(Context ctx, NativeTheme t, String label, String variant, boolean small, Runnable onClick) {
            TextView btn = new TextView(ctx); btn.setText(label == null ? "" : label);
            btn.setSingleLine(true); btn.setEllipsize(TextUtils.TruncateAt.END); btn.setIncludeFontPadding(false);
            btn.setGravity(Gravity.CENTER); btn.setClickable(true); btn.setFocusable(true); btn.setStateListAnimator(null);
            styleButton(btn, t, variant, small); if (onClick != null) btn.setOnClickListener(v -> onClick.run());
            return btn;
        }
        public static void styleButton(TextView btn, NativeTheme t, String variant, boolean small) {
            if (btn == null || t == null) return;
            SkinRules r = t.tokens.rules; String v = variant == null ? "ghost" : variant;
            int bg, fg, stroke = 0; boolean bold = false;
            switch (v) {
                case "primary" -> { bg = t.tokens.accentBtn; fg = t.tokens.onAccent; stroke = r.isHardEdge() ? t.fg : 0; bold = true; }
                case "danger" -> { bg = SkinPageMetrics.errBtnBgColor(t.tokens, t.dark); fg = SkinPageMetrics.onErrBtnColor(t.tokens, t.dark); stroke = r.isHardEdge() ? t.errColor : 0; bold = true; }
                case "subtle" -> { bg = t.tokens.bg3; fg = t.fgSub; stroke = r.isHardEdge() ? t.fg : 0; }
                default -> {
                    if (r.isSoftTonal()) { bg = t.tokens.sc; fg = t.tokens.onSc; }
                    else if (r.isHardEdge()) { bg = SkinPageMetrics.panelBgColor(t.tokens, t.dark); fg = t.fg; stroke = t.fg; }
                    else { bg = t.bg; fg = t.fg; stroke = t.border; }
                }
            }
            int ph = t.dp(small ? 10 : 14), pv = t.dp(small ? 5 : 8);
            if (r.isHardEdge()) {
                HardShadowDrawable hsd = btn.getBackground() instanceof HardShadowDrawable cur ? cur : new HardShadowDrawable();
                float sh = t.dpF(SkinPageMetrics.buttonHardShadowDp(r));
                hsd.configure(bg, stroke != 0 ? stroke : t.fg, t.borderPx(1.5f), 0f, SkinPageMetrics.gcHardShadowColor(t.dark), sh, sh);
                btn.setBackground(hsd); hsd.applyPaddingTo(btn, ph, pv, ph, pv);
            } else {
                GradientDrawable gd = btn.getBackground() instanceof GradientDrawable cur ? cur : new GradientDrawable();
                gd.setColor(bg); gd.setCornerRadius(t.dpF(SkinPageMetrics.buttonCornerDp(r, small)));
                gd.setStroke(stroke != 0 ? t.borderPx(1f) : 0, stroke); btn.setBackground(gd); btn.setPadding(ph, pv, ph, pv);
            }
            styleTv(btn, t, small ? 12.5f : 14f, bold, fg);
        }
    }
}
