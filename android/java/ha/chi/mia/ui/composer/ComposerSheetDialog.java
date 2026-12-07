package ha.chi.mia.ui.composer;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 输入区扩展弹窗面板（＋ 附件网格面板与 #model-pick 模型/思考强度选择面板，零动画）。
 */
final class ComposerSheetDialog {
    private ComposerSheetDialog() {}

    static void showAttachMenu(Context ctx, NativeTheme theme, ComposerCallbacks cb) {
        showAttachSheet(ctx, theme, cb, null, null, null);
    }

    static void showAttachSheet(
        Context ctx,
        NativeTheme theme,
        ComposerCallbacks cb,
        ComposerModels.SessionModelInfo curInfo,
        ComposerModels.QuotaBrief quota,
        Runnable onInsertAt
    ) {
        if (ctx == null || theme == null) return;
        Dialog dlg = new Dialog(ctx, NativeTheme.resolveAlertDialogTheme(theme.dark));
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(theme.dp(16), theme.dp(14), theme.dp(16), theme.dp(16));
        float cardR = Math.max(12f, theme.tokens.cornerCardDp);
        sheet.setBackground(ComposerPopups.surfaceDrawable(theme, theme.tokens.bg2, cardR, true));

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = theme.dp(12);
        sheet.addView(header, hlp);

        TextView title = new TextView(ctx);
        title.setText(NativeTheme.t("添加附件"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        title.setTextColor(theme.fg);
        title.setTypeface(theme.bodyBoldTypeface);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView closeBtn = new ImageView(ctx);
        closeBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        closeBtn.setContentDescription(NativeTheme.t("关闭"));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setStateListAnimator(null);
        int cPad = theme.dp(6);
        closeBtn.setPadding(cPad, cPad, cPad, cPad);
        ThemeIcons.applyTo(closeBtn, "ic_close", theme.fgSub);
        closeBtn.setOnClickListener(v -> dlg.dismiss());
        header.addView(closeBtn, new LinearLayout.LayoutParams(theme.dp(30), theme.dp(30)));

        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.bottomMargin = theme.dp(10);
        sheet.addView(row1, r1lp);

        row1.addView(ComposerPopups.makeAttachTile(ctx, theme, "ic_camera", NativeTheme.t("拍照"), () -> {
            dlg.dismiss();
            if (cb != null) cb.onTakePhoto();
        }), tileLp(theme, true));
        row1.addView(ComposerPopups.makeAttachTile(ctx, theme, "ic_shot", NativeTheme.t("截屏"), () -> {
            dlg.dismiss();
            if (cb != null) cb.onTakeScreenshot();
        }), tileLp(theme, true));
        row1.addView(ComposerPopups.makeAttachTile(ctx, theme, "ic_paperclip", NativeTheme.t("文件 / 图片"), () -> {
            dlg.dismiss();
            if (cb != null) cb.onPickFiles();
        }), tileLp(theme, false));

        LinearLayout row2 = new LinearLayout(ctx);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        sheet.addView(row2, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row2.addView(ComposerPopups.makeAttachTile(ctx, theme, "ic_folder", NativeTheme.t("引用文件 @"), () -> {
            dlg.dismiss();
            if (onInsertAt != null) onInsertAt.run();
        }), tileLp(theme, true));
        row2.addView(ComposerPopups.makeAttachTile(ctx, theme, "ic_sliders", NativeTheme.t("模型与强度"), () -> {
            dlg.dismiss();
            ComposerPopups.showModelPicker(ctx, theme, curInfo, quota, cb);
        }), tileLp(theme, true));
        View spacer = new View(ctx);
        row2.addView(spacer, tileLp(theme, false));

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(12));
        wrap.addView(sheet, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);

        Window w = dlg.getWindow();
        if (w != null) {
            w.setWindowAnimations(0);
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min(screenW, theme.dp(560)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private static LinearLayout.LayoutParams tileLp(NativeTheme theme, boolean gapRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gapRight) lp.rightMargin = theme.dp(10);
        return lp;
    }

    static void showModelPicker(
        Context ctx,
        NativeTheme theme,
        ComposerModels.SessionModelInfo curInfo,
        ComposerModels.QuotaBrief quota,
        ComposerCallbacks cb
    ) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(theme.dp(16), theme.dp(10), theme.dp(16), theme.dp(10));

        if (quota != null && quota.hasData()) {
            TextView qBar = new TextView(ctx);
            qBar.setText(NativeTheme.t("额度速览") + "：" + (quota.detail().isEmpty() ? quota.shortLabel() : quota.detail()));
            qBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            qBar.setTextColor(quota.warn() ? theme.warnColor : theme.fgSub);
            qBar.setTypeface(theme.bodyTypeface);
            qBar.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            qBar.setBackground(ComposerPopups.surfaceDrawable(theme, theme.tokens.bg3, theme.tokens.cornerChipDp, false));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.bottomMargin = theme.dp(10);
            root.addView(qBar, qlp);
        }

        LinearLayout followBox = new LinearLayout(ctx);
        followBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(followBox);

        root.addView(sectionLabel(ctx, theme, NativeTheme.t("思考强度")));
        HorizontalScrollView effScroll = new HorizontalScrollView(ctx);
        effScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout effRow = new LinearLayout(ctx);
        effRow.setOrientation(LinearLayout.HORIZONTAL);
        effScroll.addView(effRow);
        root.addView(effScroll);

        TextView provLbl = sectionLabel(ctx, theme, NativeTheme.t("接口"));
        provLbl.setVisibility(View.GONE);
        root.addView(provLbl);
        HorizontalScrollView provScroll = new HorizontalScrollView(ctx);
        provScroll.setHorizontalScrollBarEnabled(false);
        provScroll.setVisibility(View.GONE);
        LinearLayout provRow = new LinearLayout(ctx);
        provRow.setOrientation(LinearLayout.HORIZONTAL);
        provScroll.addView(provRow);
        root.addView(provScroll);

        root.addView(sectionLabel(ctx, theme, NativeTheme.t("模型（仅对当前会话生效）")));

        LinearLayout searchBox = new LinearLayout(ctx);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(theme.dp(10), theme.dp(2), theme.dp(10), theme.dp(2));
        searchBox.setBackground(ComposerPopups.surfaceDrawable(theme, theme.tokens.bg3, theme.tokens.cornerChipDp, false));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = theme.dp(8);
        root.addView(searchBox, slp);

        ImageView searchIv = new ImageView(ctx);
        searchIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ThemeIcons.applyTo(searchIv, "ic_search", theme.fgMuted);
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        silp.rightMargin = theme.dp(6);
        searchBox.addView(searchIv, silp);

        EditText search = new EditText(ctx);
        search.setBackground(null);
        search.setHint(NativeTheme.t("搜索模型名称…"));
        search.setHintTextColor(theme.fgMuted);
        search.setTextColor(theme.fg);
        search.setTypeface(theme.bodyTypeface);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        search.setSingleLine(true);
        search.setPadding(0, theme.dp(6), 0, theme.dp(6));
        searchBox.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ScrollView listScroll = new ScrollView(ctx);
        listScroll.setClipToPadding(false);
        LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, theme.dp(4), 0, theme.dp(4));
        listScroll.addView(listBox);
        root.addView(listScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(280)));

        TextView loading = new TextView(ctx);
        loading.setText(NativeTheme.t("正在读取模型清单…"));
        loading.setTextColor(theme.fgMuted);
        loading.setTypeface(theme.bodyTypeface);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        listBox.addView(loading);

        AlertDialog dialog = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme.dark))
            .setCustomTitle(ComposerPopups.makeDialogTitle(ctx, theme, NativeTheme.t("模型与思考强度")))
            .setView(root)
            .setNegativeButton(NativeTheme.t("关闭"), null)
            .create();
        ComposerPopups.showStyledAlert(dialog, theme);

        final ComposerModels.ModelsCatalog[] stateCat = new ComposerModels.ModelsCatalog[1];
        final String[] browseProv = { curInfo != null ? curInfo.provider() : "" };

        Runnable[] renderHolder = new Runnable[1];
        renderHolder[0] = () -> {
            ComposerModels.ModelsCatalog cat = stateCat[0];
            if (cat == null) return;

            followBox.removeAllViews();
            if (curInfo != null && curInfo.own()) {
                TextView resetBtn = ComposerPopups.makePill(ctx, theme, NativeTheme.t("改回跟随全局默认"), false, theme.accent);
                resetBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (cb != null) cb.onSelectSessionModel("", "", "", true);
                });
                followBox.addView(resetBtn);
            }

            effRow.removeAllViews();
            List<String> levels = new ArrayList<>();
            levels.add("");
            levels.addAll(cat.effortLevels());
            String curEff = cat.effort();
            for (String lv : levels) {
                boolean active = lv.equals(curEff);
                String lbl = lv.isEmpty() ? NativeTheme.t("默认") : lv;
                TextView btn = ComposerPopups.makePill(ctx, theme, lbl, active, 0);
                btn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (cb != null) cb.onSelectSessionModel("", null, lv, false);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = theme.dp(6);
                effRow.addView(btn, lp);
            }

            List<ComposerModels.ProviderBrief> usable = new ArrayList<>();
            for (ComposerModels.ProviderBrief p : cat.providers()) {
                if ((p.usable() && !p.hidden()) || p.id().equals(browseProv[0])) usable.add(p);
            }
            if (usable.size() >= 2) {
                provLbl.setVisibility(View.VISIBLE);
                provScroll.setVisibility(View.VISIBLE);
                provRow.removeAllViews();
                for (ComposerModels.ProviderBrief p : usable) {
                    boolean active = p.id().equals(browseProv[0]);
                    TextView pb = ComposerPopups.makePill(ctx, theme, p.label(), active, 0);
                    pb.setOnClickListener(v -> {
                        if (p.id().equals(browseProv[0])) return;
                        browseProv[0] = p.id();
                        listBox.removeAllViews();
                        TextView ld = new TextView(ctx);
                        ld.setText(NativeTheme.t("切换接口清单中…"));
                        ld.setTextColor(theme.fgMuted);
                        ld.setTypeface(theme.bodyTypeface);
                        listBox.addView(ld);
                        if (cb != null) {
                            cb.onLoadModelsCatalog(p.id(), next -> {
                                stateCat[0] = next;
                                renderHolder[0].run();
                            });
                        }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.rightMargin = theme.dp(6);
                    provRow.addView(pb, lp);
                }
            } else {
                provLbl.setVisibility(View.GONE);
                provScroll.setVisibility(View.GONE);
            }

            renderModelRows(ctx, theme, listBox, cat, browseProv[0], search.getText().toString(), dialog, cb);
        };

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (stateCat[0] != null) {
                    renderModelRows(ctx, theme, listBox, stateCat[0], browseProv[0], s.toString(), dialog, cb);
                }
            }
        });

        if (cb != null) {
            cb.onLoadModelsCatalog("", cat -> {
                if (!dialog.isShowing()) return;
                if (cat == null) {
                    listBox.removeAllViews();
                    TextView err = new TextView(ctx);
                    err.setText(NativeTheme.t("未能拉取模型清单，请检查网关连接。"));
                    err.setTextColor(theme.errColor);
                    err.setTypeface(theme.bodyTypeface);
                    listBox.addView(err);
                    return;
                }
                stateCat[0] = cat;
                if (browseProv[0].isEmpty()) browseProv[0] = cat.provider();
                renderHolder[0].run();
            });
        }
    }

    private static void renderModelRows(
        Context ctx,
        NativeTheme theme,
        LinearLayout listBox,
        ComposerModels.ModelsCatalog cat,
        String browseProv,
        String kwRaw,
        AlertDialog dialog,
        ComposerCallbacks cb
    ) {
        listBox.removeAllViews();
        String kw = kwRaw == null ? "" : kwRaw.trim().toLowerCase(Locale.ROOT);
        if (kw.isEmpty() && cat.nativeModels()) {
            String defMeta = cat.defaultModel().isEmpty()
                ? NativeTheme.t("由服务自动选择")
                : (NativeTheme.t("默认") + "：" + cat.defaultModel());
            boolean isCur = cat.current().isEmpty() && browseProv.equals(cat.provider());
            listBox.addView(ComposerPopups.makeOptionRow(ctx, theme, NativeTheme.t("默认"), defMeta, isCur, 0, () -> {
                dialog.dismiss();
                if (cb != null) cb.onSelectSessionModel(browseProv, "", null, false);
            }));
        }
        int shown = 0;
        for (ComposerModels.ModelItem m : cat.models()) {
            if (!kw.isEmpty()
                && !m.id().toLowerCase(Locale.ROOT).contains(kw)
                && !m.name().toLowerCase(Locale.ROOT).contains(kw)) {
                continue;
            }
            if (++shown > 120) break;
            StringBuilder sub = new StringBuilder();
            if (!m.name().isEmpty() && !m.name().equals(m.id())) sub.append(m.name());
            if (m.contextWindow() > 0) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(Math.round(m.contextWindow() / 1024.0)).append("k");
            }
            if (m.supportsImage()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(NativeTheme.t("支持识图"));
            }
            boolean isCur = m.id().equals(cat.current()) && browseProv.equals(cat.provider());
            listBox.addView(ComposerPopups.makeOptionRow(ctx, theme, m.id(), sub.toString(), isCur, 0, () -> {
                dialog.dismiss();
                if (cb != null) cb.onSelectSessionModel(browseProv, m.id(), null, false);
            }));
        }
        if (shown == 0 && !cat.nativeModels()) {
            TextView empty = new TextView(ctx);
            empty.setText(NativeTheme.t("没有匹配的模型"));
            empty.setTextColor(theme.fgMuted);
            empty.setTypeface(theme.bodyTypeface);
            empty.setPadding(theme.dp(4), theme.dp(12), theme.dp(4), theme.dp(12));
            listBox.addView(empty);
        }
    }

    private static TextView sectionLabel(Context ctx, NativeTheme theme, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(theme.fgMuted);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setPadding(0, theme.dp(8), 0, theme.dp(4));
        return tv;
    }
}
