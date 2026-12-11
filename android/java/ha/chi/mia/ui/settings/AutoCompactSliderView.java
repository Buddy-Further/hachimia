package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.SettingsProviderModels.AutoCompactMath;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.function.Consumer;

/**
 * 上下文压缩线双态控件：已知窗口用零 onDraw 分配虚线/实线自绘滑块，未知窗口自动切换数字输入 + 保存/清空。
 * 对齐 gateway/web/app/12-model-caps.js:599-651 与 SettingsProviderModels.AutoCompactMath。
 */
public final class AutoCompactSliderView extends LinearLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final TextView titleTv, valTv, resetBtn, minTv, maxTv, saveManualBtn, clearManualBtn, noteTv;
    private final LinearLayout sliderBox, manualBox;
    private final DashedTrackView trackView;
    private final EditText manualEt;
    private final GradientDrawable inputBg = new GradientDrawable();

    private Consumer<Integer> onCommit;
    private Consumer<String> onToast;
    private int winTok, setTok, defTok;

    public AutoCompactSliderView(Context ctx, NativeTheme t) {
        super(ctx);
        setOrientation(VERTICAL);

        LinearLayout head = hBox(ctx);
        titleTv = makeTv(ctx, t, 14.5f, true, t.fg, false); head.addView(titleTv, new LayoutParams(0, WC, 1f));
        resetBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "ghost", true, this::resetToAuto);
        resetBtn.setVisibility(GONE); head.addView(resetBtn, mlp(WC, WC, t.dp(8), 0, 0, 0));
        addView(head, new LayoutParams(MP, WC));
        valTv = makeTv(ctx, t, 12.5f, false, t.fgSub, true); addView(valTv, mlp(MP, WC, 0, t.dp(4), 0, 0));

        sliderBox = new LinearLayout(ctx); sliderBox.setOrientation(VERTICAL);
        trackView = new DashedTrackView(ctx, t); trackView.setCallbacks(this::onDragPreview, this::onDragCommit, this::onDragCancel);
        sliderBox.addView(trackView, mlp(MP, t.dp(32), 0, t.dp(6), 0, 0));
        LinearLayout scaleRow = hBox(ctx);
        minTv = makeTv(ctx, t, 11f, false, t.fgMuted, true);
        maxTv = makeTv(ctx, t, 11f, false, t.fgMuted, true); maxTv.setGravity(Gravity.END);
        scaleRow.addView(minTv, new LayoutParams(WC, WC)); scaleRow.addView(maxTv, new LayoutParams(0, WC, 1f));
        sliderBox.addView(scaleRow, mlp(MP, WC, 0, t.dp(2), 0, 0)); addView(sliderBox, new LayoutParams(MP, WC));

        manualBox = hBox(ctx); manualBox.setVisibility(GONE);
        manualEt = new EditText(ctx); manualEt.setIncludeFontPadding(false); manualEt.setSingleLine(true);
        manualEt.setInputType(InputType.TYPE_CLASS_NUMBER); manualEt.setImeOptions(EditorInfo.IME_ACTION_DONE);
        manualEt.setBackground(inputBg);
        manualEt.setOnEditorActionListener((v, act, ev) -> {
            if (act != EditorInfo.IME_ACTION_DONE && act != EditorInfo.IME_ACTION_GO) return false;
            commitManualInput(); return true;
        });
        manualBox.addView(manualEt, new LayoutParams(0, WC, 1f));
        saveManualBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "primary", true, this::commitManualInput);
        manualBox.addView(saveManualBtn, mlp(WC, WC, t.dp(6), 0, 0, 0));
        clearManualBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "ghost", true, this::clearManualInput);
        manualBox.addView(clearManualBtn, mlp(WC, WC, t.dp(6), 0, 0, 0));
        addView(manualBox, mlp(MP, WC, 0, t.dp(8), 0, 0));

        noteTv = makeTv(ctx, t, 12f, false, t.fgMuted, false); addView(noteTv, mlp(MP, WC, 0, t.dp(8), 0, 0));

        syncCopy(); applyTheme(t); paintState(true);
    }

    public void setCallbacks(Consumer<Integer> onCommit, Consumer<String> onToast) { this.onCommit = onCommit; this.onToast = onToast; }

    public void bind(int contextWindow, int autoCompactWindow, int compactDefault, boolean acpMode, boolean forceResetInput) {
        this.winTok = Math.max(0, contextWindow);
        this.setTok = Math.max(0, autoCompactWindow);
        this.defTok = Math.max(0, compactDefault);
        paintState(forceResetInput);
    }

    public void syncCopy() {
        titleTv.setText(NativeTheme.t("上下文压缩线"));
        resetBtn.setText(NativeTheme.t("恢复默认"));
        saveManualBtn.setText(NativeTheme.t("保存"));
        clearManualBtn.setText(NativeTheme.t("清空"));
        manualEt.setHint(NativeTheme.t("留空 = 交给 Antigravity 按窗口决定"));
        noteTv.setText(NativeTheme.t("用量逼近这条线时自动摘要历史。线放低更省、记得更少；放高记得多，但每轮更贵、更慢。"));
        paintState(false);
    }

    public void applyTheme(NativeTheme t) {
        if (t == null) return;
        setPadding(0, t.dp(SkinPageMetrics.G3_DP), 0, t.dp(SkinPageMetrics.G3_DP));
        styleTv(titleTv, t, 14.5f, true, t.fg, false); styleTv(valTv, t, 12.5f, false, t.fgSub, true);
        styleTv(minTv, t, 11f, false, t.fgMuted, true); styleTv(maxTv, t, 11f, false, t.fgMuted, true);
        styleTv(noteTv, t, 12f, false, t.fgMuted, false); noteTv.setLineSpacing(t.dpF(2f), 1f);
        PageShellKit.StyledButton.styleButton(resetBtn, t, "ghost", true);
        PageShellKit.StyledButton.styleButton(saveManualBtn, t, "primary", true);
        PageShellKit.StyledButton.styleButton(clearManualBtn, t, "ghost", true);
        SkinRules r = t.tokens.rules;
        inputBg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark));
        inputBg.setCornerRadius(t.dpF(r.cornerOrZeroDp(9f)));
        inputBg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? t.fg : t.border);
        manualEt.setPadding(t.dp(10), t.dp(7), t.dp(10), t.dp(7));
        manualEt.setTextColor(t.fg); manualEt.setHintTextColor(t.fgMuted);
        manualEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(13.5f)); manualEt.setTypeface(t.monoTypeface);
        FormControlsKit.applyAccentCursor(manualEt, t);
        trackView.applyTheme(t);
    }

    private void paintState(boolean forceInput) {
        boolean known = AutoCompactMath.isWindowKnown(winTok);
        sliderBox.setVisibility(known ? VISIBLE : GONE);
        manualBox.setVisibility(known ? GONE : VISIBLE);
        if (!known) {
            if (forceInput || !manualEt.hasFocus()) manualEt.setText(setTok > 0 ? String.valueOf(setTok) : "");
            valTv.setText(setTok > 0
                ? NativeTheme.f("已设 {0}（模型窗口未知，按你设的生效）", AutoCompactMath.formatTokens(setTok))
                : NativeTheme.t("未填（ACP 下无默认压缩线）"));
            resetBtn.setVisibility(setTok > 0 ? VISIBLE : GONE);
            clearManualBtn.setVisibility(setTok > 0 ? VISIBLE : GONE);
            return;
        }
        minTv.setText(AutoCompactMath.formatTokens(AutoCompactMath.MIN_TOKENS));
        maxTv.setText(AutoCompactMath.formatTokens(AutoCompactMath.cap(winTok)));
        if (forceInput || !trackView.isDragging()) showSliderValue(setTok);
    }

    private void showSliderValue(int v) {
        boolean auto = v <= 0;
        double pct = AutoCompactMath.sliderPercent(winTok, v, defTok);
        double defPct = defTok > 0 ? AutoCompactMath.tokensToPercent(winTok, defTok) : -1.0;
        trackView.setState((float) pct, (float) defPct, auto);
        if (v > 0) valTv.setText(NativeTheme.f("{0} · 窗口的 {1}%", AutoCompactMath.formatTokens(v), AutoCompactMath.windowPercent(winTok, v)));
        else if (defTok > 0) valTv.setText(NativeTheme.f("没设：默认 {0} · 窗口的 {1}%", AutoCompactMath.formatTokens(defTok), AutoCompactMath.windowPercent(winTok, defTok)));
        else valTv.setText(NativeTheme.t("没设，由 Antigravity 按模型窗口决定"));
        resetBtn.setVisibility(auto ? GONE : VISIBLE);
    }

    private void onDragPreview(float pct) { showSliderValue(AutoCompactMath.percentToTokens(winTok, pct)); }
    private void onDragCancel() { showSliderValue(setTok); }
    private void onDragCommit(float pct) {
        int tok = AutoCompactMath.percentToTokens(winTok, pct);
        setTok = tok; showSliderValue(tok);
        if (onCommit != null) onCommit.accept(Integer.valueOf(tok));
    }
    private void resetToAuto() { setTok = 0; manualEt.clearFocus(); paintState(true); if (onCommit != null) onCommit.accept(null); }
    private void clearManualInput() { manualEt.setText(""); resetToAuto(); }

    private void commitManualInput() {
        String raw = manualEt.getText() == null ? "" : manualEt.getText().toString();
        AutoCompactMath.ManualParseResult res = AutoCompactMath.parseManualInput(raw);
        if (res.clampedFlag() < 0 && onToast != null) onToast.accept(NativeTheme.t("压缩线最小 100k，已按 100k 存"));
        else if (res.clampedFlag() > 0 && onToast != null) onToast.accept(NativeTheme.t("压缩线最大 1M，已按 1M 存"));
        setTok = res.value() == null ? 0 : res.value();
        manualEt.setText(res.value() == null ? "" : String.valueOf(res.value()));
        manualEt.clearFocus(); paintState(true);
        if (onCommit != null) onCommit.accept(res.value());
    }

    private static LinearLayout hBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col, mono); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col, boolean mono) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface);
        tv.setFontFeatureSettings(mono ? NativeFontLoader.MONO_FONT_FEATURE_SETTINGS : null); tv.setTextColor(col);
    }
    private static LayoutParams mlp(int w, int h, int ms, int mt, int me, int mb) { LayoutParams lp = new LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }

    /** 零 onDraw 分配自绘双态滑块轨道（Paint / Path / RectF / DashPathEffect 全部预分配为字段）。 */
    private static final class DashedTrackView extends View {
        interface FloatCb { void call(float pct); }

        private final Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG), fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dashP = new Paint(Paint.ANTI_ALIAS_FLAG), thumbFillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbStrokeP = new Paint(Paint.ANTI_ALIAS_FLAG), markerP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path dashPath = new Path();
        private final RectF trackRect = new RectF(), fillRect = new RectF(), thumbRect = new RectF();
        private DashPathEffect dashEffect;
        private FloatCb onPreview, onCommit; private Runnable onCancel;
        private float percent = 100f, defaultPercent = -1f, trackH, trackCorner, thumbR, thumbDragR, padH, markerR;
        private int accentCol, autoStrokeCol; private boolean autoMode = true, dragging, hardEdge;

        DashedTrackView(Context ctx, NativeTheme t) {
            super(ctx);
            bgP.setStyle(Paint.Style.FILL); fillP.setStyle(Paint.Style.FILL); markerP.setStyle(Paint.Style.FILL);
            dashP.setStyle(Paint.Style.STROKE); dashP.setStrokeCap(Paint.Cap.BUTT);
            thumbFillP.setStyle(Paint.Style.FILL); thumbStrokeP.setStyle(Paint.Style.STROKE);
            applyTheme(t);
        }

        void setCallbacks(FloatCb preview, FloatCb commit, Runnable cancel) { onPreview = preview; onCommit = commit; onCancel = cancel; }
        boolean isDragging() { return dragging; }
        void setState(float pct, float defPct, boolean auto) {
            percent = Float.isFinite(pct) ? Math.max(0f, Math.min(100f, pct)) : 100f;
            defaultPercent = Float.isFinite(defPct) ? defPct : -1f; autoMode = auto;
            thumbStrokeP.setColor(autoMode ? autoStrokeCol : accentCol); invalidate();
        }
        private void abortDrag() {
            if (!dragging) return; dragging = false;
            ViewParent p = getParent(); if (p != null) p.requestDisallowInterceptTouchEvent(false);
            if (onCancel != null) onCancel.run();
        }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); abortDrag(); }
        void applyTheme(NativeTheme t) {
            if (t == null) return;
            SkinRules r = t.tokens.rules; hardEdge = r.isHardEdge();
            trackH = t.dpF(6f); trackCorner = t.dpF(r.cornerOrZeroDp(3f)); thumbR = t.dpF(10f); thumbDragR = t.dpF(11.5f);
            padH = thumbDragR + t.dpF(2f); markerR = t.dpF(2.5f); accentCol = t.accent; autoStrokeCol = t.tokens.fg3Decor;
            bgP.setColor(t.tokens.bg4); fillP.setColor(t.accent); dashP.setColor(t.tokens.bg4); dashP.setStrokeWidth(trackH);
            dashEffect = new DashPathEffect(new float[] { t.dpF(6f), t.dpF(4f) }, 0f); dashP.setPathEffect(dashEffect);
            thumbFillP.setColor(t.bg); thumbStrokeP.setStrokeWidth(t.dpF(2f));
            thumbStrokeP.setColor(autoMode ? autoStrokeCol : accentCol); markerP.setColor(t.tokens.fg3Decor); invalidate();
        }
        @Override public boolean performClick() { return super.performClick(); }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            float span = getWidth() - padH * 2f;
            if (!isEnabled() || span <= 1f) { abortDrag(); return false; }
            int act = ev.getActionMasked(); float pct = Math.max(0f, Math.min(100f, (ev.getX() - padH) * 100f / span));
            ViewParent p = getParent();
            if (act == MotionEvent.ACTION_DOWN) { dragging = true; if (p != null) p.requestDisallowInterceptTouchEvent(true); if (onPreview != null) onPreview.call(pct); return true; }
            if (act == MotionEvent.ACTION_MOVE && dragging) { if (onPreview != null) onPreview.call(pct); return true; }
            if (act == MotionEvent.ACTION_UP && dragging) { dragging = false; if (p != null) p.requestDisallowInterceptTouchEvent(false); if (onCommit != null) onCommit.call(pct); performClick(); return true; }
            if (act == MotionEvent.ACTION_CANCEL && dragging) { dragging = false; if (p != null) p.requestDisallowInterceptTouchEvent(false); if (onCancel != null) onCancel.run(); return true; }
            return false;
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), x0 = padH, x1 = w - padH, span = x1 - x0;
            if (span <= 1f || h <= 0f) return;
            float cy = h * 0.5f, halfT = trackH * 0.5f, tx = x0 + span * (percent * 0.01f);
            if (autoMode) { dashPath.rewind(); dashPath.moveTo(x0, cy); dashPath.lineTo(x1, cy); c.drawPath(dashPath, dashP); }
            else {
                trackRect.set(x0, cy - halfT, x1, cy + halfT); c.drawRoundRect(trackRect, trackCorner, trackCorner, bgP);
                fillRect.set(x0, cy - halfT, tx, cy + halfT); c.drawRoundRect(fillRect, trackCorner, trackCorner, fillP);
            }
            if (defaultPercent >= 0f && defaultPercent <= 100f) c.drawCircle(x0 + span * (defaultPercent * 0.01f), cy, markerR, markerP);
            float r = dragging ? thumbDragR : thumbR;
            if (hardEdge) { thumbRect.set(tx - r, cy - r, tx + r, cy + r); c.drawRect(thumbRect, thumbFillP); c.drawRect(thumbRect, thumbStrokeP); }
            else { c.drawCircle(tx, cy, r, thumbFillP); c.drawCircle(tx, cy, r, thumbStrokeP); }
        }
    }
}
