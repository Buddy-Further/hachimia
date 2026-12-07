package ha.chi.mia.ui.composer;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 输入区扩展弹窗面板（＋ 附件菜单与 #model-pick 模型/思考强度选择面板，抽离自 ComposerPopups）。
 */
final class ComposerSheetDialog {
    private ComposerSheetDialog() {}

    static void showAttachMenu(Context ctx, NativeTheme theme, ComposerCallbacks cb) {
        String[] items = { "选择文件 / 图片", "相机拍照", "截屏发给 AI" };
        new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme != null && theme.dark))
            .setTitle("添加附件")
            .setItems(items, (d, which) -> {
                if (cb == null) return;
                if (which == 0) cb.onPickFiles();
                else if (which == 1) cb.onTakePhoto();
                else if (which == 2) cb.onTakeScreenshot();
            })
            .show();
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
        root.setBackgroundColor(theme.surface);
        root.setPadding(theme.dp(16), theme.dp(14), theme.dp(16), theme.dp(14));

        if (quota != null && quota.hasData()) {
            TextView qBar = new TextView(ctx);
            qBar.setText("额度速览：" + (quota.detail().isEmpty() ? quota.shortLabel() : quota.detail()));
            qBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            qBar.setTextColor(quota.warn() ? theme.warnColor : theme.fgSub);
            qBar.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
            qBar.setBackground(pillBg(theme, theme.surfaceAlt, quota.warn() ? theme.warnColor : theme.border, 8));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.bottomMargin = theme.dp(10);
            root.addView(qBar, qlp);
        }

        LinearLayout followBox = new LinearLayout(ctx);
        followBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(followBox);

        root.addView(sectionLabel(ctx, theme, "思考强度"));
        HorizontalScrollView effScroll = new HorizontalScrollView(ctx);
        effScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout effRow = new LinearLayout(ctx);
        effRow.setOrientation(LinearLayout.HORIZONTAL);
        effScroll.addView(effRow);
        root.addView(effScroll);

        TextView provLbl = sectionLabel(ctx, theme, "接口");
        provLbl.setVisibility(View.GONE);
        root.addView(provLbl);
        HorizontalScrollView provScroll = new HorizontalScrollView(ctx);
        provScroll.setHorizontalScrollBarEnabled(false);
        provScroll.setVisibility(View.GONE);
        LinearLayout provRow = new LinearLayout(ctx);
        provRow.setOrientation(LinearLayout.HORIZONTAL);
        provScroll.addView(provRow);
        root.addView(provScroll);

        root.addView(sectionLabel(ctx, theme, "模型（仅对当前会话生效）"));

        EditText search = new EditText(ctx);
        search.setHint("搜索模型名称…");
        search.setHintTextColor(theme.fgMuted);
        search.setTextColor(theme.fg);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        search.setSingleLine(true);
        search.setPadding(theme.dp(10), theme.dp(8), theme.dp(10), theme.dp(8));
        search.setBackground(pillBg(theme, theme.surfaceAlt, theme.border, 8));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = theme.dp(8);
        root.addView(search, slp);

        ScrollView listScroll = new ScrollView(ctx);
        listScroll.setClipToPadding(false);
        LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, theme.dp(4), 0, theme.dp(4));
        listScroll.addView(listBox);
        root.addView(listScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(280)));

        TextView loading = new TextView(ctx);
        loading.setText("正在读取模型清单…");
        loading.setTextColor(theme.fgMuted);
        loading.setTypeface(theme.bodyTypeface);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        listBox.addView(loading);

        AlertDialog dialog = new AlertDialog.Builder(ctx, NativeTheme.resolveAlertDialogTheme(theme.dark))
            .setTitle("模型与思考强度")
            .setView(root)
            .setNegativeButton("关闭", null)
            .create();
        dialog.show();

        final ComposerModels.ModelsCatalog[] stateCat = new ComposerModels.ModelsCatalog[1];
        final String[] browseProv = { curInfo != null ? curInfo.provider() : "" };

        Runnable[] renderHolder = new Runnable[1];
        renderHolder[0] = () -> {
            ComposerModels.ModelsCatalog cat = stateCat[0];
            if (cat == null) return;

            followBox.removeAllViews();
            if (curInfo != null && curInfo.own()) {
                TextView resetBtn = makePill(ctx, theme, "↺ 改回跟随全局默认", false, theme.accent);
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
                String lbl = lv.isEmpty() ? "默认" : lv;
                TextView btn = makePill(ctx, theme, lbl, active, active ? theme.bg : theme.fg);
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
                    TextView pb = makePill(ctx, theme, p.label(), active, active ? theme.bg : theme.fg);
                    pb.setOnClickListener(v -> {
                        if (p.id().equals(browseProv[0])) return;
                        browseProv[0] = p.id();
                        listBox.removeAllViews();
                        TextView ld = new TextView(ctx);
                        ld.setText("切换接口清单中…");
                        ld.setTextColor(theme.fgMuted);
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
                    err.setText("未能拉取模型清单，请检查网关连接。");
                    err.setTextColor(theme.errColor);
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
            String defMeta = cat.defaultModel().isEmpty() ? "由服务自动选择" : ("默认：" + cat.defaultModel());
            boolean isCur = cat.current().isEmpty() && browseProv.equals(cat.provider());
            listBox.addView(modelRow(ctx, theme, "默认", defMeta, isCur, () -> {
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
                sub.append("支持识图");
            }
            boolean isCur = m.id().equals(cat.current()) && browseProv.equals(cat.provider());
            listBox.addView(modelRow(ctx, theme, m.id(), sub.toString(), isCur, () -> {
                dialog.dismiss();
                if (cb != null) cb.onSelectSessionModel(browseProv, m.id(), null, false);
            }));
        }
        if (shown == 0 && !cat.nativeModels()) {
            TextView empty = new TextView(ctx);
            empty.setText("没有匹配的模型");
            empty.setTextColor(theme.fgMuted);
            empty.setPadding(theme.dp(4), theme.dp(12), theme.dp(4), theme.dp(12));
            listBox.addView(empty);
        }
    }

    private static View modelRow(
        Context ctx,
        NativeTheme theme,
        String title,
        String meta,
        boolean current,
        Runnable onClick
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(theme.dp(10), theme.dp(9), theme.dp(10), theme.dp(9));
        row.setBackground(pillBg(theme, current ? theme.accentSoft : theme.surface, current ? theme.accent : theme.border, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = theme.dp(6);
        row.setLayoutParams(lp);
        row.setOnClickListener(v -> onClick.run());

        TextView tv = new TextView(ctx);
        tv.setText((current ? "✓ " : "") + title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTextColor(current ? theme.accent : theme.fg);
        tv.setTypeface(current ? theme.bodyBoldTypeface : theme.bodyTypeface);
        row.addView(tv);

        if (!meta.isEmpty()) {
            TextView mv = new TextView(ctx);
            mv.setText(meta);
            mv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            mv.setTextColor(theme.fgSub);
            mv.setPadding(0, theme.dp(2), 0, 0);
            row.addView(mv);
        }
        return row;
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

    private static TextView makePill(Context ctx, NativeTheme theme, String text, boolean active, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(fg);
        tv.setTypeface(active ? theme.bodyBoldTypeface : theme.bodyTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
        tv.setBackground(pillBg(theme, active ? theme.accent : theme.surfaceAlt, active ? theme.accent : theme.border, 8));
        return tv;
    }

    private static GradientDrawable pillBg(NativeTheme theme, int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(radiusDp));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        return d;
    }
}
