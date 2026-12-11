package ha.chi.mia.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.model.SettingsGeneralModels;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UserFontCacheHelper;
import ha.chi.mia.ui.theme.UserFontStore;
import ha.chi.mia.ui.widgets.FormControlsKit;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 「设置 → 通用」子弹窗与视图辅助（HSV/RGB/Hex 取色器、字体选择与导入管理、160×160 JPEG 方形头像裁剪器、消息按钮与字体清单渲染）。 */
public final class GeneralDialogsHelper {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int AVATAR_MAX_DIM = 8192, AVATAR_SAMPLE_TARGET = 1024, AVATAR_THUMB_TARGET = 256, AVATAR_OUT_PX = 160, AVATAR_MAX_JPEG_BYTES = 35_000;
    private static final long AVATAR_MAX_PIXELS = 16_000_000L;
    private static final int[] HUE_COLORS = { 0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000 };

    public static final SettingsCoreClient.FontCacheSink FONT_CACHE_SINK = new SettingsCoreClient.FontCacheSink() {
        @Override public boolean onFontUploaded(Context ctx, String id, byte[] rawBytes) { return UserFontCacheHelper.cacheUploadedFontBytes(ctx, id, rawBytes); }
        @Override public void onFontDeleted(Context ctx, String id) { UserFontStore.deleteCached(ctx, id); }
    };

    public record ChoiceItem(String value, String label, String sub) {}
    public interface FontPickerCallback { void onSelect(String prefValue); void onRequestImport(String slotKey); void onRequestDelete(SettingsDeviceModels.UserFontItem item); }

    private GeneralDialogsHelper() {}

    static FormControlsKit.GoldenDialog showChoiceDialog(Context ctx, NativeTheme t, String title, List<ChoiceItem> items, String selected, Consumer<String> onPick, Consumer<FormControlsKit.GoldenDialog> onDismiss) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, title, 400); LinearLayout body = dlg.body();
        for (int i = 0; i < items.size(); i++) {
            ChoiceItem it = items.get(i); if (i > 0) body.addView(div(ctx, t));
            body.addView(optionRow(ctx, t, it.label(), it.sub(), it.value().equals(selected), () -> { safeDismiss(dlg); if (onPick != null) onPick.accept(it.value()); }), new LinearLayout.LayoutParams(MP, WC));
        }
        dlg.addFooterButton(NativeTheme.t("关闭"), "ghost", () -> safeDismiss(dlg));
        dlg.setOnDismiss(onDismiss == null ? null : () -> onDismiss.accept(dlg)); return safeShow(dlg);
    }
    static FormControlsKit.GoldenDialog showConfirmDialog(Context ctx, NativeTheme t, String title, String msg, String okLabel, boolean danger, Runnable onOk, Consumer<FormControlsKit.GoldenDialog> onDismiss) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, title, 400);
        TextView msgTv = tv(ctx, t, 14f, false, t.fgSub); msgTv.setText(msg); msgTv.setLineSpacing(t.dpF(3f), 1f);
        dlg.body().addView(msgTv, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> safeDismiss(dlg));
        dlg.addFooterButton(okLabel, danger ? "danger" : "primary", () -> { safeDismiss(dlg); if (onOk != null) onOk.run(); });
        dlg.setOnDismiss(onDismiss == null ? null : () -> onDismiss.accept(dlg)); return safeShow(dlg);
    }
    // ── 1. HSV / RGB / Hex 自定义强调色取色器 ─────────────────────────────────
    static FormControlsKit.GoldenDialog showAccentPicker(Context ctx, NativeTheme t, String initialHex, Consumer<String> onApply, Consumer<FormControlsKit.GoldenDialog> onDismiss) {
        String init = SettingsGeneralModels.normalizeHex6(initialHex);
        float[] hsv = SettingsGeneralModels.hexToHsv(init.isEmpty() ? SettingsGeneralModels.DEFAULT_ACCENT_HEX : init);
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("自定颜色"), 420);
        LinearLayout body = dlg.body(); SvCanvasView svView = new SvCanvasView(ctx, t); HueBarView hueView = new HueBarView(ctx, t);
        View swatch = new View(ctx); GradientDrawable swBg = new GradientDrawable(), hexBg = new GradientDrawable();
        float cr = t.dpF(t.tokens.rules.cornerOrZeroDp(8f));
        swBg.setCornerRadius(cr); swBg.setStroke(t.borderPx(1f), t.border); swatch.setBackground(swBg);
        hexBg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); hexBg.setCornerRadius(cr);
        hexBg.setStroke(t.borderPx(t.tokens.rules.isHardEdge() ? 1.5f : 1f), t.tokens.rules.isHardEdge() ? t.fg : t.border);
        EditText hexEdit = new EditText(ctx); hexEdit.setIncludeFontPadding(false); hexEdit.setSingleLine(true);
        hexEdit.setTypeface(t.monoTypeface); hexEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(14.5f));
        hexEdit.setTextColor(t.fg); hexEdit.setHint("#4285f4"); hexEdit.setHintTextColor(t.tokens.fg3Decor);
        hexEdit.setFilters(new InputFilter[] { new InputFilter.LengthFilter(7) });
        hexEdit.setPadding(t.dp(10), t.dp(8), t.dp(10), t.dp(8)); hexEdit.setBackground(hexBg); FormControlsKit.applyAccentCursor(hexEdit, t);
        TextView rgbTv = tv(ctx, t, 12f, false, t.fgMuted); rgbTv.setTypeface(t.monoTypeface);
        final boolean[] syncing = { false };
        final Runnable sync = () -> {
            int argb = SettingsGeneralModels.hsvToRgb(hsv[0], hsv[1], hsv[2]); swBg.setColor(argb);
            rgbTv.setText(String.format(Locale.ROOT, "RGB(%d, %d, %d)", (argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF));
            if (!syncing[0]) { syncing[0] = true; String hx = SettingsGeneralModels.rgbToHex(argb); hexEdit.setText(hx); hexEdit.setSelection(hx.length()); syncing[0] = false; }
        };
        svView.setHsv(hsv[0], hsv[1], hsv[2]); hueView.setHue(hsv[0]);
        svView.onChange = (s, v) -> { hsv[1] = s; hsv[2] = v; sync.run(); };
        hueView.onChange = h -> { hsv[0] = h; svView.setHue(h); sync.run(); };
        hexEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (syncing[0]) return;
                String norm = SettingsGeneralModels.normalizeHex6(s == null ? "" : s.toString()); if (norm.isEmpty()) return;
                float[] p = SettingsGeneralModels.hexToHsv(norm); hsv[0] = p[0]; hsv[1] = p[1]; hsv[2] = p[2];
                svView.setHsv(hsv[0], hsv[1], hsv[2]); hueView.setHue(hsv[0]); syncing[0] = true; sync.run(); syncing[0] = false;
            }
        });
        body.addView(svView, new LinearLayout.LayoutParams(MP, t.dp(176))); body.addView(hueView, llp(MP, t.dp(28), 0, t.dp(12), 0, 0));
        LinearLayout hexRow = new LinearLayout(ctx); hexRow.setOrientation(LinearLayout.HORIZONTAL); hexRow.setGravity(Gravity.CENTER_VERTICAL);
        hexRow.addView(swatch, llp(t.dp(36), t.dp(36), 0, 0, t.dp(10), 0)); hexRow.addView(hexEdit, new LinearLayout.LayoutParams(0, WC, 1f));
        body.addView(hexRow, llp(MP, WC, 0, t.dp(14), 0, 0)); body.addView(rgbTv, llp(MP, WC, 0, t.dp(6), 0, 0)); sync.run();
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> safeDismiss(dlg));
        dlg.addFooterButton(NativeTheme.t("确定"), "primary", () -> {
            String typed = SettingsGeneralModels.normalizeHex6(hexEdit.getText() == null ? "" : hexEdit.getText().toString());
            safeDismiss(dlg); if (onApply != null) onApply.accept(typed.isEmpty() ? SettingsGeneralModels.hsvToHex(hsv[0], hsv[1], hsv[2]) : typed);
        });
        dlg.setOnDismiss(onDismiss == null ? null : () -> onDismiss.accept(dlg)); return safeShow(dlg);
    }
    // ── 2. 字体选择与导入管理弹窗 ─────────────────────────────────────────────
    static FormControlsKit.GoldenDialog showFontPicker(Context ctx, NativeTheme t, String slotKey, String currentPref, List<SettingsDeviceModels.UserFontItem> userFonts, FontPickerCallback cb, Consumer<FormControlsKit.GoldenDialog> onDismiss) {
        boolean isUi = "uifont".equals(slotKey);
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t(isUi ? "界面字体" : "回复字体"), 420);
        LinearLayout body = dlg.body(); List<SettingsGeneralModels.ChoiceOption> builtins = isUi ? SettingsGeneralModels.UI_FONT_OPTIONS : SettingsGeneralModels.READ_FONT_OPTIONS;
        for (int i = 0; i < builtins.size(); i++) {
            SettingsGeneralModels.ChoiceOption o = builtins.get(i); if (i > 0) body.addView(div(ctx, t));
            body.addView(optionRow(ctx, t, NativeTheme.t(o.label()), "", o.value().equals(currentPref), () -> { safeDismiss(dlg); if (cb != null) cb.onSelect(o.value()); }), new LinearLayout.LayoutParams(MP, WC));
        }
        View sep = div(ctx, t); ((LinearLayout.LayoutParams) sep.getLayoutParams()).setMargins(0, t.dp(8), 0, t.dp(8)); body.addView(sep);
        TextView head = tv(ctx, t, 12.5f, true, t.fgMuted); head.setText(NativeTheme.t("导入的字体")); body.addView(head, new LinearLayout.LayoutParams(MP, WC));
        if (userFonts == null || userFonts.isEmpty()) {
            TextView empty = tv(ctx, t, 13f, false, t.fgMuted); empty.setText(NativeTheme.t("支持 ttf / otf / woff / woff2（≤ 40 MB，最多 10 个），导入后在上方「自选…」启用"));
            empty.setPadding(0, t.dp(8), 0, t.dp(4)); body.addView(empty, new LinearLayout.LayoutParams(MP, WC));
        } else {
            for (int i = 0; i < userFonts.size(); i++) {
                SettingsDeviceModels.UserFontItem f = userFonts.get(i); if (i > 0) body.addView(div(ctx, t));
                String pref = "u:" + f.id(), meta = (f.fmt().isEmpty() ? "font" : f.fmt()) + " · " + formatFileSize(f.sizeBytes());
                LinearLayout row = optionRow(ctx, t, f.name(), meta, pref.equals(currentPref), () -> { safeDismiss(dlg); if (cb != null) cb.onSelect(pref); });
                row.addView(iconBtn(ctx, "ic_trash", t.errColor, NativeTheme.t("删除"), t.dp(8), () -> { safeDismiss(dlg); if (cb != null) cb.onRequestDelete(f); }), new LinearLayout.LayoutParams(t.dp(34), t.dp(34)));
                body.addView(row, new LinearLayout.LayoutParams(MP, WC));
            }
        }
        dlg.addFooterButton(NativeTheme.t("导入字体…"), "ghost", () -> { safeDismiss(dlg); if (cb != null) cb.onRequestImport(slotKey); });
        dlg.addFooterButton(NativeTheme.t("关闭"), "primary", () -> safeDismiss(dlg));
        dlg.setOnDismiss(onDismiss == null ? null : () -> onDismiss.accept(dlg)); return safeShow(dlg);
    }
    // ── 3. 160×160 JPEG 方形头像安全解码与交互裁剪器 ──────────────────────────
    private static int computeSafeSample(int w, int h, int target) {
        if (w <= 0 || h <= 0 || w > AVATAR_MAX_DIM || h > AVATAR_MAX_DIM || (long) w * (long) h > AVATAR_MAX_PIXELS) return -1;
        int sample = 1; while ((w / sample) > target || (h / sample) > target) sample <<= 1; return sample;
    }
    static Bitmap decodeAvatarDataUrl(String dataUrl) {
        if (dataUrl == null || dataUrl.length() > SettingsGeneralModels.MAX_AVATAR_DATA_URL_CHARS) return null;
        int comma = dataUrl.indexOf(";base64,"); if (comma <= 0) return null;
        try {
            byte[] bytes = Base64.decode(dataUrl.substring(comma + 8), Base64.DEFAULT);
            if (bytes == null || bytes.length == 0) return null;
            BitmapFactory.Options b = new BitmapFactory.Options(); b.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(bytes, 0, bytes.length, b);
            int sample = computeSafeSample(b.outWidth, b.outHeight, AVATAR_THUMB_TARGET); if (sample < 1) return null;
            BitmapFactory.Options dec = new BitmapFactory.Options(); dec.inSampleSize = sample; dec.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, dec);
        } catch (Throwable ignored) { /* 拦截超大维度炸弹、OOM 或损坏本地头像回退首字母 */ return null; }
    }
    static Bitmap decodeAvatarBitmapSafely(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return null;
        try {
            NativeHostBridge.checkNotOwnPrivateUri(ctx, uri);
            Bitmap dec28 = NativeHostBridge.decodeBitmapUri(ctx, uri, AVATAR_SAMPLE_TARGET);
            if (dec28 != null) return dec28;
            BitmapFactory.Options b = new BitmapFactory.Options(); b.inJustDecodeBounds = true;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) { if (in == null) return null; BitmapFactory.decodeStream(in, null, b); }
            int sample = computeSafeSample(b.outWidth, b.outHeight, AVATAR_SAMPLE_TARGET); if (sample < 1) return null;
            BitmapFactory.Options dec = new BitmapFactory.Options(); dec.inSampleSize = sample; dec.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) { if (in == null) return null; bmp = BitmapFactory.decodeStream(in, null, dec); }
            return bmp == null ? null : applyExifSafely(ctx, uri, bmp);
        } catch (IllegalArgumentException | OutOfMemoryError fatal) {
            /* 维度超限或 OOM 直接终止，不回退 BitmapFactory 重复硬解 */
            return null;
        } catch (Throwable ignored) { /* 拦截权限异常或损坏图像 */ return null; }
    }
    private static Bitmap applyExifSafely(Context ctx, Uri uri, Bitmap src) {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) return src;
            int ori = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            int deg = ori == ExifInterface.ORIENTATION_ROTATE_90 ? 90 : (ori == ExifInterface.ORIENTATION_ROTATE_180 ? 180 : (ori == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0));
            if (deg == 0) return src;
            Matrix m = new Matrix(); m.postRotate(deg); Bitmap rot = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (rot != src) src.recycle(); return rot;
        } catch (Throwable ignored) { /* EXIF 读取或旋转失败时保留原图 */ return src; }
    }
    static FormControlsKit.GoldenDialog showAvatarCropper(Context ctx, NativeTheme t, Bitmap sourceBitmap, Consumer<String> onCroppedDataUrl, Consumer<FormControlsKit.GoldenDialog> onDismiss) {
        AvatarCropView[] ref = new AvatarCropView[1];
        Runnable cleanup = () -> { if (ref[0] != null) ref[0].releaseBitmap(); if (sourceBitmap != null && !sourceBitmap.isRecycled()) sourceBitmap.recycle(); };
        try {
            FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, t, NativeTheme.t("换头像"), 420);
            LinearLayout body = dlg.body(); AvatarCropView cropView = new AvatarCropView(ctx, t, sourceBitmap); ref[0] = cropView;
            body.addView(cropView, new LinearLayout.LayoutParams(MP, t.dp(260)));
            SeekBar zoomBar = new SeekBar(ctx); zoomBar.setMax(300); zoomBar.setProgress(0);
            zoomBar.setProgressTintList(ColorStateList.valueOf(t.accent)); zoomBar.setThumbTintList(ColorStateList.valueOf(t.accent));
            cropView.onZoomFactorChanged = f -> { int p = Math.max(0, Math.min(300, Math.round((f - 1f) * 100f))); if (zoomBar.getProgress() != p) zoomBar.setProgress(p); };
            zoomBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) cropView.setZoomFactor(1f + p / 100f); }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {}
            });
            body.addView(zoomBar, llp(MP, WC, 0, t.dp(12), 0, 0));
            dlg.addFooterButton(NativeTheme.t("取消"), "ghost", () -> safeDismiss(dlg));
            dlg.addFooterButton(NativeTheme.t("保存"), "primary", () -> {
                String dataUrl = cropView.exportCroppedDataUrl(); safeDismiss(dlg);
                if (dataUrl != null && !dataUrl.isEmpty() && onCroppedDataUrl != null) onCroppedDataUrl.accept(dataUrl);
            });
            dlg.setOnDismiss(() -> { cleanup.run(); if (onDismiss != null) onDismiss.accept(dlg); });
            dlg.show(); return dlg;
        } catch (RuntimeException ignored) { /* 窗口无效或展示失败时释放源位图防泄漏 */ cleanup.run(); return null; }
    }
    // ── Shared Section Renderers & Package Helpers ───────────────────────────
    static void renderMsgActsBox(LinearLayout box, NativeTheme t, SettingsGeneralModels.MsgActsConfig cfg, BiConsumer<Boolean, String> onToggle) {
        box.removeAllViews(); Context ctx = box.getContext();
        addMsgActsGroup(ctx, box, t, cfg, true, NativeTheme.t("你的消息"), SettingsGeneralModels.MSG_ACTS_USER, onToggle);
        addMsgActsGroup(ctx, box, t, cfg, false, NativeTheme.t("Antigravity 的回复"), SettingsGeneralModels.MSG_ACTS_BOT, onToggle);
    }

    private static void addMsgActsGroup(Context ctx, LinearLayout box, NativeTheme t, SettingsGeneralModels.MsgActsConfig cfg, boolean isUser, String title, List<String> acts, BiConsumer<Boolean, String> onToggle) {
        TextView who = tv(ctx, t, 12.5f, false, t.fgMuted); who.setText(title);
        box.addView(who, llp(MP, WC, 0, isUser ? 0 : t.dp(8), 0, t.dp(6)));
        WrapRow wrap = new WrapRow(ctx, t.dp(6), t.dp(6));
        SkinRules r = t.tokens.rules; float cr = t.dpF(SkinPageMetrics.chipCornerDp(r));
        for (String act : acts) {
            boolean shown = !cfg.isHidden(isUser, act);
            LinearLayout chip = new LinearLayout(ctx); chip.setOrientation(LinearLayout.HORIZONTAL); chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(t.dp(8), t.dp(5), t.dp(10), t.dp(5)); chip.setClickable(true); chip.setFocusable(true); chip.setStateListAnimator(null);
            GradientDrawable bg = new GradientDrawable(); bg.setCornerRadius(cr);
            bg.setColor(shown ? SkinPageMetrics.panelBgColor(t.tokens, t.dark) : Color.TRANSPARENT);
            bg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? t.fg : (shown ? t.border : t.tokens.borderSubtle));
            chip.setBackground(bg);
            ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            String ic = switch (act) { case "copy" -> "ic_copy"; case "resend" -> "ic_resend"; case "mark" -> "ic_bookmark"; case "del" -> "ic_trash"; case "share" -> "ic_share"; default -> "ic_check"; };
            String lb = switch (act) { case "copy" -> "复制"; case "resend" -> "重发"; case "mark" -> "书签"; case "del" -> "删除"; case "share" -> "转发"; default -> act; };
            ThemeIcons.applyTo(iv, ic, shown ? t.fgSub : t.fgMuted); chip.addView(iv, llp(t.dp(15), t.dp(15), 0, 0, t.dp(5), 0));
            TextView lbl = tv(ctx, t, 12.5f, false, shown ? t.fg : t.fgMuted); lbl.setText(NativeTheme.t(lb));
            lbl.setPaintFlags(shown ? (lbl.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG) : (lbl.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG));
            chip.addView(lbl, new LinearLayout.LayoutParams(WC, WC)); chip.setOnClickListener(v -> onToggle.accept(isUser, act));
            wrap.addView(chip, new ViewGroup.LayoutParams(WC, WC));
        }
        box.addView(wrap, new LinearLayout.LayoutParams(MP, WC));
    }
    static void renderImportedFontsBox(LinearLayout box, NativeTheme t, List<SettingsDeviceModels.UserFontItem> fonts, Consumer<SettingsDeviceModels.UserFontItem> onDel) {
        box.removeAllViews();
        if (fonts == null || fonts.isEmpty()) { box.setVisibility(View.GONE); return; }
        box.setVisibility(View.VISIBLE); Context ctx = box.getContext();
        for (int i = 0; i < fonts.size(); i++) {
            SettingsDeviceModels.UserFontItem f = fonts.get(i); if (i > 0) box.addView(div(ctx, t));
            LinearLayout row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, t.dp(6), 0, t.dp(6));
            TextView nm = tv(ctx, t, 14f, false, t.fg); nm.setText(f.name()); nm.setSingleLine(true); nm.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(nm, new LinearLayout.LayoutParams(0, WC, 1f));
            TextView meta = tv(ctx, t, 12f, false, t.fgMuted); meta.setText((f.fmt().isEmpty() ? "font" : f.fmt()) + " · " + formatFileSize(f.sizeBytes()));
            row.addView(meta, llp(WC, WC, t.dp(8), 0, 0, 0));
            row.addView(iconBtn(ctx, "ic_trash", t.errColor, NativeTheme.t("删除"), t.dp(7), () -> onDel.accept(f)), llp(t.dp(32), t.dp(32), t.dp(4), 0, 0, 0));
            box.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
    }
    static String formatFileSize(long b) { return b >= 1048576L ? String.format(Locale.US, "%.1f MB", b / 1048576.0) : (b >= 1024L ? String.format(Locale.US, "%.0f KB", b / 1024.0) : (b + " B")); }
    static TextView tv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView v = new TextView(ctx); v.setIncludeFontPadding(false); v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); v.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); v.setTextColor(col); return v; }
    static View div(Context ctx, NativeTheme t) { View d = new View(ctx); d.setBackgroundColor(t.divider); d.setLayoutParams(new LinearLayout.LayoutParams(MP, t.borderPx(1f))); return d; }
    static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    static ImageView iconBtn(Context ctx, String icon, int tint, String desc, int pad, Runnable cb) { ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); iv.setContentDescription(desc); iv.setClickable(true); iv.setFocusable(true); iv.setStateListAnimator(null); if (pad > 0) iv.setPadding(pad, pad, pad, pad); ThemeIcons.applyTo(iv, icon, tint); iv.setOnClickListener(v -> cb.run()); return iv; }
    private static FormControlsKit.GoldenDialog safeShow(FormControlsKit.GoldenDialog dlg) { try { dlg.show(); return dlg; } catch (RuntimeException ignored) { /* 窗口无效或销毁阶段忽略展示异常 */ return null; } }
    private static void safeDismiss(FormControlsKit.GoldenDialog dlg) { if (dlg != null) { try { if (dlg.isShowing()) dlg.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口分离阶段忽略 */ } } }
    private static LinearLayout optionRow(Context ctx, NativeTheme t, String label, String sub, boolean active, Runnable cb) {
        LinearLayout row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(t.dp(4), t.dp(10), t.dp(4), t.dp(10)); row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null); row.setOnClickListener(v -> cb.run());
        LinearLayout col = new LinearLayout(ctx); col.setOrientation(LinearLayout.VERTICAL);
        TextView ttl = tv(ctx, t, 14.5f, active, active ? t.accent : t.fg); ttl.setText(label); ttl.setSingleLine(true); ttl.setEllipsize(TextUtils.TruncateAt.END); col.addView(ttl, new LinearLayout.LayoutParams(MP, WC));
        if (sub != null && !sub.isEmpty()) { TextView st = tv(ctx, t, 12f, false, t.fgMuted); st.setText(sub); st.setSingleLine(true); st.setEllipsize(TextUtils.TruncateAt.END); col.addView(st, new LinearLayout.LayoutParams(MP, WC)); }
        row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));
        ImageView chk = new ImageView(ctx); chk.setScaleType(ImageView.ScaleType.CENTER_INSIDE); if (active) ThemeIcons.applyTo(chk, "ic_check", t.accent);
        chk.setVisibility(active ? View.VISIBLE : View.INVISIBLE); row.addView(chk, llp(t.dp(18), t.dp(18), t.dp(8), 0, 0, 0)); return row;
    }
    static final class WrapRow extends ViewGroup {
        private final int hGap, vGap;
        WrapRow(Context ctx, int hGap, int vGap) { super(ctx); this.hGap = hGap; this.vGap = vGap; }
        @Override protected void onMeasure(int ws, int hs) {
            int maxW = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : MeasureSpec.getSize(ws), x = 0, y = 0, lh = 0, usedW = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                measureChild(c, ws, hs); int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > maxW) { y += lh + vGap; x = 0; lh = 0; }
                x += cw; usedW = Math.max(usedW, x); x += hGap; lh = Math.max(lh, ch);
            }
            setMeasuredDimension(resolveSize(usedW, ws), resolveSize(y + lh, hs));
        }
        @Override protected void onLayout(boolean chg, int l, int t, int r, int b) {
            int w = r - l, x = 0, y = 0, lh = 0; boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > w) { y += lh + vGap; x = 0; lh = 0; }
                int cl = rtl ? (w - x - cw) : x; c.layout(cl, y, cl + cw, y + ch); x += cw + hGap; lh = Math.max(lh, ch);
            }
        }
    }

    // ── Zero-Allocation Custom Canvases ──────────────────────────────────────
    private interface SvListener { void onSv(float s, float v); }
    private static final class SvCanvasView extends View {
        private final Paint satP = new Paint(Paint.ANTI_ALIAS_FLAG), valP = new Paint(Paint.ANTI_ALIAS_FLAG), borderP = new Paint(Paint.ANTI_ALIAS_FLAG), ringOut = new Paint(Paint.ANTI_ALIAS_FLAG), ringIn = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF(); private final float strokeW, ringR; private float hue, sat = 1f, val = 1f; private int lastW, lastH; SvListener onChange;
        SvCanvasView(Context ctx, NativeTheme t) {
            super(ctx); strokeW = t.borderPx(1f); ringR = t.dpF(7f);
            borderP.setStyle(Paint.Style.STROKE); borderP.setStrokeWidth(strokeW); borderP.setColor(t.border);
            ringOut.setStyle(Paint.Style.STROKE); ringOut.setStrokeWidth(t.dpF(2.5f)); ringOut.setColor(0xCC000000);
            ringIn.setStyle(Paint.Style.STROKE); ringIn.setStrokeWidth(t.dpF(1.5f)); ringIn.setColor(0xFFFFFFFF);
        }
        void setHsv(float h, float s, float v) { hue = h; sat = clamp01(s); val = clamp01(v); rebuildSatShader(); invalidate(); }
        void setHue(float h) { hue = h; rebuildSatShader(); invalidate(); }
        private void rebuildSatShader() { if (lastW > 0 && lastH > 0) satP.setShader(new LinearGradient(rect.left, 0f, rect.right, 0f, Color.WHITE, SettingsGeneralModels.hsvToRgb(hue, 1f, 1f), Shader.TileMode.CLAMP)); }
        private void rebuildValShader() { if (lastW > 0 && lastH > 0) valP.setShader(new LinearGradient(0f, rect.top, 0f, rect.bottom, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); lastW = w; lastH = h; float hf = strokeW * 0.5f; rect.set(hf, hf, Math.max(hf, w - hf), Math.max(hf, h - hf)); rebuildSatShader(); rebuildValShader(); }
        @Override protected void onDraw(Canvas c) {
            if (rect.width() <= 0f || rect.height() <= 0f) return;
            c.drawRect(rect, satP); c.drawRect(rect, valP); c.drawRect(rect, borderP);
            float cx = rect.left + sat * rect.width(), cy = rect.top + (1f - val) * rect.height(); c.drawCircle(cx, cy, ringR, ringOut); c.drawCircle(cx, cy, ringR - 1f, ringIn);
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) disallowParent(this, true); else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) disallowParent(this, false);
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) { sat = clamp01((ev.getX() - rect.left) / Math.max(1f, rect.width())); val = clamp01(1f - (ev.getY() - rect.top) / Math.max(1f, rect.height())); invalidate(); if (onChange != null) onChange.onSv(sat, val); return true; }
            return super.onTouchEvent(ev);
        }
    }
    private static final class HueBarView extends View {
        private final Paint barP = new Paint(Paint.ANTI_ALIAS_FLAG), borderP = new Paint(Paint.ANTI_ALIAS_FLAG), thumbP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF(); private final float strokeW, thumbHalf; private float hue; Consumer<Float> onChange;
        HueBarView(Context ctx, NativeTheme t) {
            super(ctx); strokeW = t.borderPx(1f); thumbHalf = t.dpF(3.5f);
            borderP.setStyle(Paint.Style.STROKE); borderP.setStrokeWidth(strokeW); borderP.setColor(t.border);
            thumbP.setStyle(Paint.Style.STROKE); thumbP.setStrokeWidth(t.dpF(2.5f)); thumbP.setColor(0xFFFFFFFF);
        }
        void setHue(float h) { hue = ((h % 360f) + 360f) % 360f; invalidate(); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); float hf = strokeW * 0.5f; rect.set(hf, hf, Math.max(hf, w - hf), Math.max(hf, h - hf)); if (rect.width() > 0f) barP.setShader(new LinearGradient(rect.left, 0f, rect.right, 0f, HUE_COLORS, null, Shader.TileMode.CLAMP)); }
        @Override protected void onDraw(Canvas c) { if (rect.width() <= 0f || rect.height() <= 0f) return; c.drawRect(rect, barP); c.drawRect(rect, borderP); float tx = rect.left + (hue / 360f) * rect.width(); c.drawRect(tx - thumbHalf, rect.top, tx + thumbHalf, rect.bottom, thumbP); }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) disallowParent(this, true); else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) disallowParent(this, false);
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) { hue = clamp01((ev.getX() - rect.left) / Math.max(1f, rect.width())) * 359.9f; invalidate(); if (onChange != null) onChange.accept(hue); return true; }
            return super.onTouchEvent(ev);
        }
    }
    private static final class AvatarCropView extends View {
        private final Paint bmpP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), maskP = new Paint(), frameP = new Paint(Paint.ANTI_ALIAS_FLAG), gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix drawM = new Matrix(); private final RectF cropR = new RectF(); private final ScaleGestureDetector scaleDet; private final float marginPx;
        private Bitmap bitmap; private float minScale = 1f, scale = 1f, panX, panY, lastX, lastY;
        private int activePointerId = MotionEvent.INVALID_POINTER_ID; private boolean wasScaling; Consumer<Float> onZoomFactorChanged;
        AvatarCropView(Context ctx, NativeTheme t, Bitmap bmp) {
            super(ctx); bitmap = bmp; marginPx = t.dpF(18f); maskP.setColor(0x99000000);
            frameP.setStyle(Paint.Style.STROKE); frameP.setStrokeWidth(t.dpF(2f)); frameP.setColor(0xFFFFFFFF);
            gridP.setStyle(Paint.Style.STROKE); gridP.setStrokeWidth(t.borderPx(1f)); gridP.setColor(0x66FFFFFF);
            scaleDet = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector d) { wasScaling = true; return true; }
                @Override public boolean onScale(ScaleGestureDetector d) { wasScaling = true; applyScale(scale * d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
                @Override public void onScaleEnd(ScaleGestureDetector d) { wasScaling = true; }
            });
        }
        void releaseBitmap() { bitmap = null; invalidate(); }
        void setZoomFactor(float f) { applyScale(minScale * Math.max(1f, Math.min(4f, f)), cropR.centerX(), cropR.centerY()); }
        private void applyScale(float next, float fx, float fy) {
            float cl = Math.max(minScale, Math.min(minScale * 4f, next)), r = cl / Math.max(1e-4f, scale);
            panX = fx - (fx - panX) * r; panY = fy - (fy - panY) * r; scale = cl; clampPan(); syncM(); invalidate();
            if (onZoomFactorChanged != null) onZoomFactorChanged.accept(scale / Math.max(1e-4f, minScale));
        }
        private void clampPan() { if (bitmap == null) return; panX = Math.min(cropR.left, Math.max(cropR.right - bitmap.getWidth() * scale, panX)); panY = Math.min(cropR.top, Math.max(cropR.bottom - bitmap.getHeight() * scale, panY)); }
        private void syncM() { drawM.reset(); drawM.postScale(scale, scale); drawM.postTranslate(panX, panY); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh); float side = Math.max(32f, Math.min(w, h) - 2f * marginPx);
            cropR.set((w - side) * 0.5f, (h - side) * 0.5f, (w + side) * 0.5f, (h + side) * 0.5f);
            if (bitmap != null && !bitmap.isRecycled()) {
                minScale = Math.max(side / Math.max(1, bitmap.getWidth()), side / Math.max(1, bitmap.getHeight())); scale = minScale;
                panX = cropR.centerX() - bitmap.getWidth() * scale * 0.5f; panY = cropR.centerY() - bitmap.getHeight() * scale * 0.5f; clampPan(); syncM();
            }
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(); if (w <= 0f || h <= 0f) return;
            if (bitmap != null && !bitmap.isRecycled()) c.drawBitmap(bitmap, drawM, bmpP);
            c.drawRect(0f, 0f, w, cropR.top, maskP); c.drawRect(0f, cropR.bottom, w, h, maskP);
            c.drawRect(0f, cropR.top, cropR.left, cropR.bottom, maskP); c.drawRect(cropR.right, cropR.top, w, cropR.bottom, maskP);
            float t3 = cropR.width() / 3f;
            c.drawLine(cropR.left + t3, cropR.top, cropR.left + t3, cropR.bottom, gridP); c.drawLine(cropR.left + 2f * t3, cropR.top, cropR.left + 2f * t3, cropR.bottom, gridP);
            c.drawLine(cropR.left, cropR.top + t3, cropR.right, cropR.top + t3, gridP); c.drawLine(cropR.left, cropR.top + 2f * t3, cropR.right, cropR.top + 2f * t3, gridP);
            c.drawRect(cropR, frameP);
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            scaleDet.onTouchEvent(ev); int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) { disallowParent(this, true); activePointerId = ev.getPointerId(0); lastX = ev.getX(0); lastY = ev.getY(0); wasScaling = false; }
            else if (act == MotionEvent.ACTION_POINTER_DOWN) { wasScaling = true; }
            else if (act == MotionEvent.ACTION_MOVE) {
                if (scaleDet.isInProgress() || ev.getPointerCount() > 1) wasScaling = true;
                else if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    int idx = ev.findPointerIndex(activePointerId);
                    if (idx >= 0) {
                        float x = ev.getX(idx), y = ev.getY(idx);
                        if (wasScaling) { lastX = x; lastY = y; wasScaling = false; }
                        else { panX += x - lastX; panY += y - lastY; lastX = x; lastY = y; clampPan(); syncM(); invalidate(); }
                    }
                }
            } else if (act == MotionEvent.ACTION_POINTER_UP) {
                int pIdx = ev.getActionIndex();
                if (ev.getPointerId(pIdx) == activePointerId) {
                    int nIdx = pIdx == 0 ? 1 : 0;
                    if (nIdx < ev.getPointerCount()) { activePointerId = ev.getPointerId(nIdx); lastX = ev.getX(nIdx); lastY = ev.getY(nIdx); }
                    else activePointerId = MotionEvent.INVALID_POINTER_ID;
                } else if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    int idx = ev.findPointerIndex(activePointerId); if (idx >= 0) { lastX = ev.getX(idx); lastY = ev.getY(idx); }
                }
                wasScaling = true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) { activePointerId = MotionEvent.INVALID_POINTER_ID; wasScaling = false; disallowParent(this, false); }
            return true;
        }
        String exportCroppedDataUrl() {
            if (bitmap == null || bitmap.isRecycled() || cropR.width() <= 0f) return "";
            Bitmap out = Bitmap.createBitmap(AVATAR_OUT_PX, AVATAR_OUT_PX, Bitmap.Config.ARGB_8888);
            try {
                Canvas cv = new Canvas(out); cv.drawColor(Color.WHITE); float k = AVATAR_OUT_PX / cropR.width();
                Matrix m = new Matrix(drawM); m.postTranslate(-cropR.left, -cropR.top); m.postScale(k, k); cv.drawBitmap(bitmap, m, bmpP);
                ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
                for (int q = 82; q >= 36; q -= 12) { baos.reset(); out.compress(Bitmap.CompressFormat.JPEG, q, baos); if (baos.size() <= AVATAR_MAX_JPEG_BYTES) break; }
                String url = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                return url.length() <= SettingsGeneralModels.MAX_AVATAR_DATA_URL_CHARS ? url : "";
            } catch (Throwable ignored) { /* JPEG 编码失败返回空串 */ return ""; } finally { out.recycle(); }
        }
    }
    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static void disallowParent(View v, boolean d) { ViewParent p = v.getParent(); if (p != null) p.requestDisallowInterceptTouchEvent(d); }
}
