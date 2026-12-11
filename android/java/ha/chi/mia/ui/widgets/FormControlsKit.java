package ha.chi.mia.ui.widgets;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.theme.UiToast;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 5 皮肤共享表单与弹层组件库（SearchBox / ToggleSwitch / SegmentedBar / SettingRow / SettingBlock / GoldenDialog / RichInlineText）。 */
public final class FormControlsKit {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private FormControlsKit() {}

    /** 统一为 EditText 绑定强调色光标与选区底色。 */
    public static void applyAccentCursor(EditText edit, NativeTheme t) {
        if (edit == null || t == null) return;
        edit.setHighlightColor(ThemeTokens.withAlpha(t.accent, 0x38));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cur = new GradientDrawable();
            cur.setShape(GradientDrawable.RECTANGLE); cur.setColor(t.accent);
            cur.setSize(Math.max(2, Math.round(2f * t.density)), -1); edit.setTextCursorDrawable(cur);
        }
    }

    private static View makeDivider(Context ctx, NativeTheme t) { View d = new View(ctx); d.setBackgroundColor(t.divider); d.setLayoutParams(new LinearLayout.LayoutParams(MP, t.borderPx(1f))); return d; }
    private static ImageView makeIconButton(Context ctx, String desc, int pad, Runnable cb) {
        ImageView iv = PageShellKit.iconView(ctx); iv.setContentDescription(desc); iv.setClickable(true); iv.setFocusable(true);
        iv.setStateListAnimator(null); iv.setPadding(pad, pad, pad, pad); iv.setOnClickListener(v -> cb.run()); return iv;
    }

    /** 搜索框（高 40/38/36dp，聚焦描 t.accent，17dp 放大镜 + 24dp 圆形清空键，初始 clearFocus）。 */
    public static final class SearchBox extends LinearLayout {
        private final ImageView iconIv, clearBtn;
        private final EditText input;
        private final GradientDrawable boxBg = new GradientDrawable(), clearBg = new GradientDrawable();
        private NativeTheme theme; private int heightDp = 40; private boolean focused;
        private Consumer<String> onTextChanged, onSubmit;

        public SearchBox(Context ctx, NativeTheme t, String hint) {
            super(ctx);
            setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true); setFocusableInTouchMode(true); setBackground(boxBg);
            iconIv = PageShellKit.iconView(ctx); addView(iconIv, PageShellKit.llp(t.dp(17), t.dp(17), 0, 0, t.dp(8), 0));
            input = new EditText(ctx); input.setBackground(null); input.setSingleLine(true);
            input.setIncludeFontPadding(false); input.setGravity(Gravity.CENTER_VERTICAL);
            input.setImeOptions(EditorInfo.IME_ACTION_SEARCH); input.setPadding(0, 0, t.dp(4), 0);
            if (hint != null) input.setHint(hint); addView(input, new LayoutParams(0, MP, 1f));
            clearBtn = makeIconButton(ctx, NativeTheme.t("清空"), t.dp(6), () -> { input.setText(""); input.requestFocus(); });
            clearBtn.setBackground(clearBg); clearBtn.setVisibility(GONE); addView(clearBtn, new LayoutParams(t.dp(24), t.dp(24)));
            input.setOnFocusChangeListener((v, has) -> { focused = has; syncChrome(); });
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
                @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    String q = s == null ? "" : s.toString(); clearBtn.setVisibility(q.isEmpty() ? GONE : VISIBLE);
                    if (onTextChanged != null) onTextChanged.accept(q);
                }
            });
            input.setOnEditorActionListener((v, act, ev) -> {
                if (act != EditorInfo.IME_ACTION_SEARCH && act != EditorInfo.IME_ACTION_DONE) return false;
                if (onSubmit != null) onSubmit.accept(getText()); return true;
            });
            input.clearFocus(); setLayoutParams(new MarginLayoutParams(MP, t.dp(heightDp))); applyTheme(t);
        }
        public EditText editText() { return input; }
        public String getText() { return input.getText() == null ? "" : input.getText().toString(); }
        public void setText(String s) { input.setText(s == null ? "" : s); } public void setHint(String s) { input.setHint(s == null ? "" : s); }
        public void setOnTextChanged(Consumer<String> cb) { onTextChanged = cb; } public void setOnSubmit(Consumer<String> cb) { onSubmit = cb; }
        public void setHeightDp(int dp) { heightDp = Math.max(32, dp); if (theme != null) syncHeight(); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; setPadding(t.dp(SkinPageMetrics.G3_DP), 0, t.dp(9), 0); syncHeight(); syncChrome();
            input.setTextColor(t.fg); input.setHintTextColor(t.tokens.fg3Decor);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(heightDp <= 36 ? 13.5f : 14.5f));
            input.setTypeface(t.uiTypeface); applyAccentCursor(input, t);
            clearBg.setColor(t.tokens.bg3); clearBg.setCornerRadius(t.dpF(t.tokens.rules.cornerOrZeroDp(999f)));
            ThemeIcons.applyTo(clearBtn, "ic_close", t.fgSub);
        }
        private void syncHeight() {
            int h = theme.dp(heightDp); setMinimumHeight(h);
            ViewGroup.LayoutParams lp = getLayoutParams(); if (lp != null && lp.height > 0 && lp.height != h) { lp.height = h; setLayoutParams(lp); }
        }
        private void syncChrome() {
            if (theme == null) return;
            SkinRules r = theme.tokens.rules; boxBg.setColor(SkinPageMetrics.inputBgColor(theme.tokens, theme.dark));
            boxBg.setCornerRadius(theme.dpF(SkinPageMetrics.searchCornerDp(r)));
            int sw = theme.borderPx(focused ? Math.max(1.5f, SkinPageMetrics.searchStrokeDp(r)) : SkinPageMetrics.searchStrokeDp(r));
            boxBg.setStroke(sw, sw > 0 ? (focused ? theme.accent : (r.isHardEdge() ? theme.fg : theme.border)) : 0);
            ThemeIcons.applyTo(iconIv, "ic_search", focused ? theme.accent : theme.tokens.fg3Decor);
        }
    }

    /** 5 皮肤拨动开关（默认 42×24 胶囊 / 拾色 46×28 M3 双径滑块 / 构成 0 圆角方框方滑块；零 onDraw 分配）。 */
    public static final class ToggleSwitch extends View {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG), strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackR = new RectF(), thumbR = new RectF();
        private NativeTheme theme; private boolean checked; private float progress; private ValueAnimator anim;
        private int cachedShiseC5, cachedShiseOutline;
        private Consumer<Boolean> onCheckedChange;

        public ToggleSwitch(Context ctx, NativeTheme t) {
            super(ctx); fillP.setStyle(Paint.Style.FILL); strokeP.setStyle(Paint.Style.STROKE);
            setClickable(true); setFocusable(true); setOnClickListener(v -> toggle()); applyTheme(t);
        }
        public boolean isChecked() { return checked; } public void setOnCheckedChange(Consumer<Boolean> cb) { onCheckedChange = cb; }
        public void setChecked(boolean next) { setChecked(next, false); }
        public void setChecked(boolean next, boolean animate) {
            if (checked == next && Float.compare(progress, next ? 1f : 0f) == 0) return;
            checked = next; float target = next ? 1f : 0f; cancelAnim();
            if (animate && UiMotion.enabled() && isAttachedToWindow()) {
                anim = ValueAnimator.ofFloat(progress, target); anim.setDuration(160L);
                anim.addUpdateListener(a -> { progress = (float) a.getAnimatedValue(); invalidate(); }); anim.start();
            } else { progress = target; invalidate(); }
        }
        public void toggle() { if (!isEnabled()) return; setChecked(!checked, true); if (onCheckedChange != null) onCheckedChange.accept(checked); }
        @Override public void setEnabled(boolean en) { super.setEnabled(en); setAlpha(en ? 1f : 0.45f); }
        public void applyTheme(NativeTheme t) {
            if (t == null) return; theme = t;
            cachedShiseC5 = SkinPageMetrics.shiseC5Color(t.tokens, t.dark);
            cachedShiseOutline = SkinPageMetrics.shiseOutlineColor(t.tokens, t.dark);
            requestLayout(); invalidate();
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info); info.setClassName("android.widget.Switch"); info.setCheckable(true); info.setChecked(checked);
        }
        @Override protected void onDetachedFromWindow() { cancelAnim(); super.onDetachedFromWindow(); }
        private void cancelAnim() { if (anim != null) { anim.cancel(); anim = null; } }
        @Override protected void onMeasure(int ws, int hs) {
            SkinRules r = theme != null ? theme.tokens.rules : SkinRules.forSkin(null);
            float d = theme != null ? theme.density : getResources().getDisplayMetrics().density;
            setMeasuredDimension(resolveSize(Math.round(SkinPageMetrics.switchWidthDp(r) * d) + getPaddingLeft() + getPaddingRight(), ws),
                resolveSize(Math.round(SkinPageMetrics.switchHeightDp(r) * d) + getPaddingTop() + getPaddingBottom(), hs));
        }
        @Override protected void onDraw(Canvas c) {
            if (theme == null) return;
            SkinRules r = theme.tokens.rules;
            float l = getPaddingLeft(), t = getPaddingTop(), ri = getWidth() - getPaddingRight(), b = getHeight() - getPaddingBottom();
            float w = ri - l, h = b - t, cr = theme.dpF(SkinPageMetrics.switchTrackCornerDp(r)), p = progress;
            if (w <= 0f || h <= 0f) return;
            if (r.isSoftTonal()) {
                int c5 = cachedShiseC5, ol = cachedShiseOutline;
                trackR.set(l, t, ri, b); fillP.setColor(SkinRules.mixColors(theme.accent, c5, p)); c.drawRoundRect(trackR, cr, cr, fillP);
                if (p < 0.99f) {
                    float sw = theme.dpF(2f), hf = sw * 0.5f; strokeP.setStrokeWidth(sw); strokeP.setColor(ThemeTokens.withAlpha(ol, Math.round(255f * (1f - p))));
                    trackR.set(l + hf, t + hf, ri - hf, b - hf); c.drawRoundRect(trackR, Math.max(0f, cr - hf), Math.max(0f, cr - hf), strokeP);
                }
                fillP.setColor(SkinRules.mixColors(theme.tokens.onAccent, ol, p)); c.drawCircle(l + theme.dpF(14f + 18f * p), t + h * 0.5f, theme.dpF(6f + 4f * p), fillP);
            } else if (r.isHardEdge()) {
                float sw = theme.borderPx(1.5f), hf = sw * 0.5f; trackR.set(l, t, ri, b);
                fillP.setColor(SkinRules.mixColors(theme.accent, theme.tokens.bg4, p)); c.drawRect(trackR, fillP);
                strokeP.setStrokeWidth(sw); strokeP.setColor(theme.fg); c.drawRect(l + hf, t + hf, ri - hf, b - hf, strokeP);
                float sz = Math.max(2f, h - theme.dpF(8f)), pad = (h - sz) * 0.5f, tx = l + pad + (w - 2f * pad - sz) * p;
                thumbR.set(tx, t + pad, tx + sz, t + pad + sz);
                fillP.setColor(SkinRules.mixColors(theme.tokens.onAccent, 0xFFFFFFFF, p)); c.drawRect(thumbR, fillP);
                if (p < 0.5f) { strokeP.setStrokeWidth(theme.borderPx(1f)); c.drawRect(thumbR, strokeP); }
            } else {
                trackR.set(l, t, ri, b); fillP.setColor(SkinRules.mixColors(theme.accent, theme.tokens.bg4, p)); c.drawRoundRect(trackR, cr, cr, fillP);
                float rad = theme.dpF(9f), pad = theme.dpF(3f), cx = l + pad + rad + (w - 2f * (pad + rad)) * p;
                fillP.setColor(SkinRules.mixColors(theme.tokens.onAccent, 0xFFFFFFFF, p)); c.drawCircle(cx, t + h * 0.5f, rad, fillP);
            }
        }
    }

    /** 5 皮肤横滚分段条（默认浅底槽 + 浮起胶囊 / 拾色 18dp 描边胶囊 + 分隔线 / 构成 0 圆角斜切平行四边形）。 */
    public static final class SegmentedBar extends HorizontalScrollView {
        public record Option(String id, String label) {}
        private final TrackView track; private final List<String> ids = new ArrayList<>(); private final List<TextView> buttons = new ArrayList<>();
        private NativeTheme theme; private String selectedId = ""; private Consumer<String> onSelect;

        public SegmentedBar(Context ctx, NativeTheme t) {
            super(ctx); setHorizontalScrollBarEnabled(false); setOverScrollMode(OVER_SCROLL_NEVER);
            setClipChildren(false); setClipToPadding(false); track = new TrackView(ctx); addView(track, new LayoutParams(WC, WC)); applyTheme(t);
        }
        public void setOnSelect(Consumer<String> cb) { onSelect = cb; }
        public String getSelectedId() { return selectedId; }
        public void setOptions(String[] optIds, String[] labels) {
            List<Option> list = new ArrayList<>();
            int n = optIds == null || labels == null ? 0 : Math.min(optIds.length, labels.length);
            for (int i = 0; i < n; i++) list.add(new Option(optIds[i], labels[i])); setOptions(list);
        }
        public void setOptions(List<Option> options) {
            track.removeAllViews(); ids.clear(); buttons.clear();
            if (options != null) for (Option o : options) {
                if (o == null) continue;
                String id = o.id() == null ? "" : o.id();
                TextView tv = new TextView(getContext()); tv.setText(o.label() == null ? "" : o.label());
                tv.setSingleLine(true); tv.setIncludeFontPadding(false); tv.setGravity(Gravity.CENTER);
                tv.setClickable(true); tv.setFocusable(true); tv.setStateListAnimator(null);
                tv.setOnClickListener(v -> { setSelected(id); if (onSelect != null) onSelect.accept(id); });
                ids.add(id); buttons.add(tv); track.addView(tv, new LinearLayout.LayoutParams(WC, WC));
            }
            syncStyles();
        }
        public void setSelected(String id) {
            selectedId = id == null ? "" : id; syncStyles();
            int idx = ids.indexOf(selectedId); if (idx >= 0 && idx < buttons.size()) post(() -> PageShellKit.scrollCenter(this, buttons.get(idx)));
        }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; syncStyles(); }
        private void syncStyles() {
            if (theme == null) return;
            SkinRules r = theme.tokens.rules; int activeIdx = ids.indexOf(selectedId), padV = theme.dp(5);
            track.cfg(theme, activeIdx);
            for (int i = 0; i < buttons.size(); i++) {
                TextView tv = buttons.get(i); boolean on = i == activeIdx;
                int padH = theme.dp(r.isHardEdge() && on ? 14 : 11); tv.setPadding(padH, padV, padH, padV);
                if (r.isSoftTonal()) { tv.setBackgroundColor(on ? theme.tokens.sc : 0); PageShellKit.styleTv(tv, theme, 13f, on, on ? theme.tokens.onSc : theme.fgSub); }
                else if (r.isHardEdge()) { tv.setBackground(null); PageShellKit.styleTv(tv, theme, 13f, on, on ? theme.tokens.onAccent : theme.fgSub); }
                else if (on) {
                    GradientDrawable pill = tv.getBackground() instanceof GradientDrawable g ? g : new GradientDrawable();
                    pill.setColor(SkinPageMetrics.panelBgColor(theme.tokens, theme.dark)); pill.setCornerRadius(theme.dpF(8f));
                    tv.setBackground(pill); PageShellKit.styleTv(tv, theme, 13f, true, theme.fg);
                } else { tv.setBackground(null); PageShellKit.styleTv(tv, theme, 13f, false, theme.fgSub); }
            }
            track.invalidate();
        }
        private static final class TrackView extends LinearLayout {
            private final GradientDrawable bg = new GradientDrawable();
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); private final Path para = new Path();
            private NativeTheme theme; private int activeIdx = -1, cachedShiseOutline;
            TrackView(Context ctx) { super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setWillNotDraw(false); setBackground(bg); }
            void cfg(NativeTheme t, int idx) {
                theme = t; activeIdx = idx; SkinRules r = t.tokens.rules; float cr = t.dpF(SkinPageMetrics.segCornerDp(r));
                cachedShiseOutline = r.isSoftTonal() ? SkinPageMetrics.shiseOutlineColor(t.tokens, t.dark) : t.border;
                if (r.isSoftTonal()) {
                    bg.setColor(0); bg.setCornerRadius(cr); bg.setStroke(t.borderPx(1f), cachedShiseOutline);
                    setPadding(0, 0, 0, 0); setClipToOutline(true);
                } else if (r.isHardEdge()) {
                    bg.setColor(0); bg.setCornerRadius(0f); bg.setStroke(t.borderPx(1.5f), t.fg); int p = t.dp(2); setPadding(p, p, p, p); setClipToOutline(false);
                } else {
                    bg.setColor(t.tokens.bg3); bg.setCornerRadius(cr); bg.setStroke(0, 0); int p = t.dp(3); setPadding(p, p, p, p); setClipToOutline(false);
                }
            }
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (theme == null || !theme.tokens.rules.isHardEdge() || activeIdx < 0 || activeIdx >= getChildCount()) return;
                View c = getChildAt(activeIdx); if (c == null || c.getWidth() <= 0 || c.getHeight() <= 0) return;
                float l = c.getLeft(), t = c.getTop(), ri = c.getRight(), b = c.getBottom(), skew = Math.min((b - t) * 0.22f, (ri - l) * 0.16f);
                para.rewind(); para.moveTo(l + skew, t); para.lineTo(ri, t); para.lineTo(ri - skew, b); para.lineTo(l, b); para.close();
                paint.setStyle(Paint.Style.FILL); paint.setColor(theme.accent); canvas.drawPath(para, paint);
            }
            @Override protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                if (theme == null || !theme.tokens.rules.isSoftTonal() || getChildCount() < 2) return;
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(theme.borderPx(1f));
                paint.setColor(cachedShiseOutline);
                for (int i = 1; i < getChildCount(); i++) { float x = getChildAt(i).getLeft(); canvas.drawLine(x, 0f, x, getHeight(), paint); }
            }
        }
    }

    /** 响应式设置行（宽屏 ≥480dp 或紧凑控件左右排且右 ≤60%；窄屏宽控件竖排；支持 .clamp 两行点击展开）。 */
    public static final class SettingRow extends LinearLayout {
        private final LinearLayout labelCol; private final TextView titleView, descView; private final MaxWidthBox controlBox;
        private NativeTheme theme; private boolean compactControl, clampDesc, descExpanded, stacked;

        public static boolean shouldStack(float widthDp, boolean compact) { return widthDp < 480f && !compact; }
        public SettingRow(Context ctx, NativeTheme t, String title, String desc, View control) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setBaselineAligned(false);
            setClipChildren(false); setClipToPadding(false);
            labelCol = new LinearLayout(ctx); labelCol.setOrientation(VERTICAL);
            titleView = PageShellKit.uiTv(ctx, t, 14.5f, true, t.fg); labelCol.addView(titleView, new LayoutParams(MP, WC));
            descView = PageShellKit.uiTv(ctx, t, 12.5f, false, t.fgMuted); labelCol.addView(descView, PageShellKit.llp(MP, WC, 0, t.dp(2), 0, 0));
            addView(labelCol, new LayoutParams(0, WC, 1f));
            controlBox = new MaxWidthBox(ctx); addView(controlBox, PageShellKit.llp(WC, WC, t.dp(14), 0, 0, 0));
            setTitle(title); setDescription(desc); setControl(control); applyTheme(t);
        }
        public void setTitle(CharSequence title) { titleView.setText(title == null ? "" : title); }
        public void setDescription(CharSequence desc) { CharSequence s = desc == null ? "" : desc; descView.setText(s); descView.setVisibility(s.length() == 0 ? GONE : VISIBLE); }
        public void setClampDescription(boolean clamp) {
            clampDesc = clamp; descExpanded = false; syncClamp();
            descView.setOnClickListener(clamp ? v -> { descExpanded = !descExpanded; syncClamp(); } : null); descView.setClickable(clamp);
        }
        public void setCompactControl(boolean compact) { compactControl = compact; requestLayout(); }
        public void setControl(View control) {
            controlBox.removeAllViews();
            if (control != null) { compactControl = control instanceof ToggleSwitch; controlBox.addView(control); controlBox.setVisibility(VISIBLE); }
            else controlBox.setVisibility(GONE);
            requestLayout();
        }
        public void applyTheme(NativeTheme t) {
            if (t == null) return;
            theme = t; setPadding(0, t.dp(SkinPageMetrics.G3_DP), 0, t.dp(SkinPageMetrics.G3_DP));
            PageShellKit.styleTv(titleView, t, 14.5f, true, t.fg); PageShellKit.styleTv(descView, t, 12.5f, false, t.fgMuted);
            descView.setLineSpacing(t.dpF(2f), 1f);
        }
        private void syncClamp() {
            boolean c = clampDesc && !descExpanded; descView.setMaxLines(c ? 2 : Integer.MAX_VALUE); descView.setEllipsize(c ? TextUtils.TruncateAt.END : null);
        }
        @Override protected void onMeasure(int ws, int hs) {
            float d = theme != null ? theme.density : getResources().getDisplayMetrics().density;
            int wPx = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? getResources().getDisplayMetrics().widthPixels : MeasureSpec.getSize(ws);
            boolean nextStack = shouldStack(wPx / Math.max(1f, d), compactControl);
            if (nextStack != stacked) {
                stacked = nextStack; setOrientation(stacked ? VERTICAL : HORIZONTAL); setGravity(stacked ? Gravity.START : Gravity.CENTER_VERTICAL);
                LayoutParams llp = (LayoutParams) labelCol.getLayoutParams(), clp = (LayoutParams) controlBox.getLayoutParams();
                if (stacked) { llp.width = MP; llp.weight = 0f; clp.width = MP; clp.topMargin = Math.round(8f * d); clp.setMarginStart(0); }
                else { llp.width = 0; llp.weight = 1f; clp.width = WC; clp.topMargin = 0; clp.setMarginStart(Math.round(14f * d)); }
            }
            controlBox.maxW = stacked ? 0 : Math.round(wPx * 0.60f); super.onMeasure(ws, hs);
        }
        private static final class MaxWidthBox extends FrameLayout {
            int maxW; MaxWidthBox(Context ctx) { super(ctx); setClipChildren(false); setClipToPadding(false); }
            @Override protected void onMeasure(int ws, int hs) {
                if (maxW > 0) { int m = MeasureSpec.getMode(ws), s = MeasureSpec.getSize(ws); ws = MeasureSpec.makeMeasureSpec(m == MeasureSpec.UNSPECIFIED ? maxW : Math.min(s, maxW), MeasureSpec.AT_MOST); }
                super.onMeasure(ws, hs);
            }
        }
    }

    /** 设置区块（标题头行 + 正文/子行区，子行间自动添细分割线）。 */
    public static final class SettingBlock extends LinearLayout {
        private final SettingRow header; private final LinearLayout body; private final List<View> dividers = new ArrayList<>(); private NativeTheme theme;
        public SettingBlock(Context ctx, NativeTheme t, String title, String desc) {
            super(ctx); setOrientation(VERTICAL); setPadding(0, t.dp(4), 0, t.dp(12)); theme = t;
            header = new SettingRow(ctx, t, title, desc, null); addView(header, new LayoutParams(MP, WC));
            body = new LinearLayout(ctx); body.setOrientation(VERTICAL); addView(body, new LayoutParams(MP, WC));
        }
        public SettingRow headerRow() { return header; }
        public void addBodyView(View v) { if (v != null) body.addView(v); }
        public void addSubRow(View v) {
            if (v == null) return;
            View d = makeDivider(getContext(), theme); body.addView(d); dividers.add(d); body.addView(v);
        }
        public void clearBody() { body.removeAllViews(); dividers.clear(); }
        public void applyTheme(NativeTheme t) { if (t == null) return; theme = t; header.applyTheme(t); for (View d : dividers) d.setBackgroundColor(t.divider); }
    }

    /** 黄金比例弹层（宽屏 ≥680dp 居中卡片 maxW×1.618 + 构成 5dp 硬投影；窄屏全屏 0 圆角 + safeTT 顶安全区）。 */
    public static final class GoldenDialog {
        private final Dialog dialog; private final NativeTheme theme; private final TextView titleView;
        private final FrameLayout bodyHost; private final LinearLayout body, footer; private final View footerDivider;

        public static boolean isWideScreen(int widthPx, float density) { return widthPx / Math.max(1f, density) >= SkinPageMetrics.SETTINGS_BREAKPOINT_DP; }
        public static int computeWideMaxHeightPx(int maxW, int screenH, int vMargin) { return Math.min(Math.max(1, screenH - vMargin), Math.round(maxW * SkinPageMetrics.GOLDEN_RATIO)); }
        public GoldenDialog(Context ctx, NativeTheme t, String title) { this(ctx, t, title, SkinPageMetrics.SHEET_MAX_W_DP); }
        public GoldenDialog(Context ctx, NativeTheme t, String title, int maxWidthDp) {
            theme = t; DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            boolean wide = isWideScreen(dm.widthPixels, t.density); SkinRules r = t.tokens.rules;
            dialog = new Dialog(ctx, ThemeDialogHelper.resolveNoAnimDialogTheme(ctx, t.dark));
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE); dialog.setCancelable(true); dialog.setCanceledOnTouchOutside(wide);
            FrameLayout outer = new FrameLayout(ctx); outer.setClipChildren(false); outer.setClipToPadding(false);
            int cardW = wide ? Math.min(dm.widthPixels - t.dp(32), t.dp(Math.max(320, maxWidthDp))) : MP;
            int maxH = wide ? computeWideMaxHeightPx(cardW, dm.heightPixels, t.dp(48)) : 0;
            BoundedCard card = new BoundedCard(ctx, maxH);
            if (wide) {
                if (r.isHardEdge()) {
                    HardShadowDrawable hsd = new HardShadowDrawable(); float sh = t.dpF(SkinPageMetrics.dialogHardShadowDp(r));
                    hsd.configure(t.bg, t.fg, t.borderPx(SkinPageMetrics.dialogStrokeDp(r)), 0f, SkinPageMetrics.gcHardShadowColor(t.dark), sh, sh);
                    card.setBackground(hsd); hsd.applyPaddingTo(card, 0, 0, 0, 0);
                } else {
                    GradientDrawable gd = new GradientDrawable(); gd.setColor(t.bg); gd.setCornerRadius(t.dpF(SkinPageMetrics.dialogCornerDp(r)));
                    int sw = t.borderPx(SkinPageMetrics.dialogStrokeDp(r)); gd.setStroke(sw, sw > 0 ? t.border : 0);
                    card.setBackground(gd); card.setClipToOutline(true); ThemeDialogHelper.applyLowElevation(card, t.dpF(10f), SkinVisuals.cardShadowColor(r, t.dark));
                }
                outer.addView(card, new FrameLayout.LayoutParams(cardW, WC, Gravity.CENTER));
            } else { card.setBackgroundColor(t.bg); outer.addView(card, new FrameLayout.LayoutParams(MP, MP)); }

            LinearLayout header = new LinearLayout(ctx); header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL); header.setPadding(t.dp(wide ? 21 : 14), t.dp(10), t.dp(10), t.dp(10));
            titleView = PageShellKit.uiTv(ctx, t, 17f, true, t.fg); titleView.setText(title == null ? "" : title);
            titleView.setSingleLine(true); titleView.setEllipsize(TextUtils.TruncateAt.END);
            header.addView(titleView, new LinearLayout.LayoutParams(0, WC, 1f));
            ImageView closeBtn = makeIconButton(ctx, NativeTheme.t("关闭"), t.dp(8), dialog::dismiss);
            ThemeIcons.applyTo(closeBtn, "ic_close", t.fgSub); header.addView(closeBtn, new LinearLayout.LayoutParams(t.dp(36), t.dp(36)));
            card.addView(header, new LinearLayout.LayoutParams(MP, WC)); card.addView(makeDivider(ctx, t));

            bodyHost = new FrameLayout(ctx); ScrollView sv = new ScrollView(ctx); sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            body = new LinearLayout(ctx); body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(t.dp(wide ? 21 : 16), t.dp(12), t.dp(wide ? 21 : 16), t.dp(21));
            sv.addView(body, new ViewGroup.LayoutParams(MP, WC)); bodyHost.addView(sv, new FrameLayout.LayoutParams(MP, MP));
            card.bodyHost = bodyHost;
            card.addView(bodyHost, new LinearLayout.LayoutParams(MP, wide ? WC : 0, wide ? 0f : 1f));

            footerDivider = makeDivider(ctx, t); footerDivider.setVisibility(View.GONE); card.addView(footerDivider);
            footer = new LinearLayout(ctx); footer.setOrientation(LinearLayout.HORIZONTAL); footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            footer.setPadding(t.dp(wide ? 21 : 14), t.dp(10), t.dp(wide ? 21 : 14), t.dp(10)); footer.setVisibility(View.GONE);
            card.addView(footer, new LinearLayout.LayoutParams(MP, WC));
            dialog.setContentView(outer); UiToast.bindDialog(dialog);
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                if (wide) { w.setLayout(WC, WC); w.setGravity(Gravity.CENTER); }
                else {
                    w.setLayout(MP, MP); WindowCompat.setDecorFitsSystemWindows(w, false);
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                    w.setStatusBarColor(Color.TRANSPARENT); w.setNavigationBarColor(Color.TRANSPARENT);
                    WindowInsetsControllerCompat ic = WindowCompat.getInsetsController(w, w.getDecorView() != null ? w.getDecorView() : card);
                    ic.setAppearanceLightStatusBars(!t.dark); ic.setAppearanceLightNavigationBars(!t.dark);
                    ViewCompat.setOnApplyWindowInsetsListener(card, (v, insets) -> {
                        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                        Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                        v.setPadding(bars.left, Math.max(0, bars.top - t.dp(6)), bars.right, Math.max(bars.bottom, ime.bottom)); return insets;
                    });
                    ViewCompat.requestApplyInsets(card);
                }
            }
        }
        public Dialog dialog() { return dialog; } public LinearLayout body() { return body; } public LinearLayout footer() { return footer; }
        public void setTitle(String title) { titleView.setText(title == null ? "" : title); }
        public void setBodyView(View v) { bodyHost.removeAllViews(); if (v != null) bodyHost.addView(v, new FrameLayout.LayoutParams(MP, MP)); }
        public TextView addFooterButton(String label, String variant, Runnable onClick) {
            footerDivider.setVisibility(View.VISIBLE); footer.setVisibility(View.VISIBLE);
            TextView btn = PageShellKit.StyledButton.makeButton(dialog.getContext(), theme, label, variant, false, onClick);
            footer.addView(btn, PageShellKit.llp(WC, WC, footer.getChildCount() > 0 ? theme.dp(8) : 0, 0, 0, 0)); return btn;
        }
        public void setOnDismiss(Runnable cb) { dialog.setOnDismissListener(cb == null ? null : d -> cb.run()); }
        public void show() { ThemeDialogHelper.softenDetailDialog(dialog, theme); ThemeDialogHelper.showZeroAnim(dialog); UiToast.bindDialog(dialog); }
        public void dismiss() { dialog.dismiss(); } public boolean isShowing() { return dialog.isShowing(); }

        private static final class BoundedCard extends LinearLayout {
            final int maxH; View bodyHost;
            BoundedCard(Context ctx, int maxH) { super(ctx); this.maxH = maxH; setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false); }
            @Override protected void onMeasure(int ws, int hs) {
                if (maxH <= 0 || bodyHost == null) { super.onMeasure(ws, hs); return; }
                int hm = MeasureSpec.getMode(hs), cap = hm == MeasureSpec.UNSPECIFIED ? maxH : Math.min(MeasureSpec.getSize(hs), maxH);
                int chromeH = getPaddingTop() + getPaddingBottom(), cw = Math.max(0, MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight());
                int cws = MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), chs = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
                for (int i = 0; i < getChildCount(); i++) { View ch = getChildAt(i); if (ch != bodyHost && ch.getVisibility() != GONE) { ch.measure(cws, chs); chromeH += ch.getMeasuredHeight(); } }
                int rem = Math.max(1, cap - chromeH); bodyHost.measure(cws, MeasureSpec.makeMeasureSpec(rem, MeasureSpec.AT_MOST));
                int bh = Math.min(rem, bodyHost.getMeasuredHeight()); ViewGroup.LayoutParams blp = bodyHost.getLayoutParams(); if (blp != null) blp.height = bh;
                super.onMeasure(ws, MeasureSpec.makeMeasureSpec(Math.min(cap, chromeH + bh), MeasureSpec.EXACTLY));
            }
        }
    }

    /** 零 HTML 解析器安全内联富文本（仅支持 <b>、<code>、<br>/<br/> 与 &lt;/&gt;/&amp;；动态参数先转义防注入）。 */
    public static final class RichInlineText {
        public record Segment(String text, boolean bold, boolean code) {}
        private RichInlineText() {}

        public static String escape(String s) {
            if (s == null || s.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(s.length() + 8);
            for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); sb.append(c == '&' ? "&amp;" : (c == '<' ? "&lt;" : (c == '>' ? "&gt;" : c))); }
            return sb.toString();
        }
        public static String substituteSafe(String tpl, String... args) {
            if (tpl == null || tpl.isEmpty()) return ""; if (args == null || args.length == 0) return tpl;
            StringBuilder sb = new StringBuilder(tpl.length() + 16);
            for (int i = 0, n = tpl.length(); i < n; ) {
                if (tpl.charAt(i) == '{') {
                    int cl = tpl.indexOf('}', i + 1);
                    if (cl > i + 1 && cl - i <= 4) { int idx = parseInt(tpl, i + 1, cl); if (idx >= 0 && idx < args.length) { sb.append(escape(args[idx])); i = cl + 1; continue; } }
                }
                sb.append(tpl.charAt(i++));
            }
            return sb.toString();
        }
        public static List<Segment> parseSegments(String markup) {
            if (markup == null || markup.isEmpty()) return List.of();
            List<Segment> out = new ArrayList<>(); StringBuilder cur = new StringBuilder(); boolean bold = false, code = false;
            for (int i = 0, n = markup.length(); i < n; ) {
                char c = markup.charAt(i);
                if (c == '<') {
                    int te = markup.indexOf('>', i + 1);
                    if (te > i + 1 && te - i <= 10) {
                        String tag = markup.substring(i + 1, te).trim().replace(" ", "");
                        if ("b".equalsIgnoreCase(tag)) { flush(out, cur, bold, code); bold = true; i = te + 1; continue; }
                        if ("/b".equalsIgnoreCase(tag)) { flush(out, cur, bold, code); bold = false; i = te + 1; continue; }
                        if ("code".equalsIgnoreCase(tag)) { flush(out, cur, bold, code); code = true; i = te + 1; continue; }
                        if ("/code".equalsIgnoreCase(tag)) { flush(out, cur, bold, code); code = false; i = te + 1; continue; }
                        if ("br".equalsIgnoreCase(tag) || "br/".equalsIgnoreCase(tag)) { cur.append('\n'); i = te + 1; continue; }
                    }
                } else if (c == '&') {
                    if (markup.startsWith("&lt;", i)) { cur.append('<'); i += 4; continue; }
                    if (markup.startsWith("&gt;", i)) { cur.append('>'); i += 4; continue; }
                    if (markup.startsWith("&amp;", i)) { cur.append('&'); i += 5; continue; }
                }
                cur.append(c); i++;
            }
            flush(out, cur, bold, code); return out;
        }
        public static CharSequence parse(NativeTheme t, String markup) {
            SpannableStringBuilder sb = new SpannableStringBuilder();
            for (Segment seg : parseSegments(markup)) {
                int st = sb.length(); sb.append(seg.text()); int en = sb.length();
                if (en <= st) continue;
                if (seg.bold()) sb.setSpan(t != null && t.uiBoldTypeface != null ? RichTextFormatter.typefaceSpan(t.uiBoldTypeface) : new StyleSpan(Typeface.BOLD), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (seg.code()) {
                    if (t != null && t.monoTypeface != null) sb.setSpan(RichTextFormatter.typefaceSpan(t.monoTypeface), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new RelativeSizeSpan(0.88f), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (t != null) { sb.setSpan(new ForegroundColorSpan(t.inlineCodeFg), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE); sb.setSpan(new BackgroundColorSpan(t.inlineCodeBg), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE); }
                }
            }
            return sb;
        }
        public static CharSequence formatSafe(NativeTheme t, String template, String... args) { return parse(t, substituteSafe(template, args)); }
        private static void flush(List<Segment> out, StringBuilder cur, boolean b, boolean c) { if (cur.length() > 0) { out.add(new Segment(cur.toString(), b, c)); cur.setLength(0); } }
        private static int parseInt(String s, int st, int en) { int v = 0; for (int i = st; i < en; i++) { char c = s.charAt(i); if (c < '0' || c > '9') return -1; v = v * 10 + (c - '0'); } return v; }
    }
}
