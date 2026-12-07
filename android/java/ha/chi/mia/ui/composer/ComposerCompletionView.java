package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 贴靠输入框上方的轻量 @ 文件 / / 斜杠命令补全浮层（零动画，不抢占 EditText 焦点）。
 */
final class ComposerCompletionView extends LinearLayout {
    private final Context ctx;
    private NativeTheme theme;
    private NativeTheme lastAppliedTheme;
    private final GradientDrawable rootBg = new GradientDrawable();
    private final TextView headView;
    private final LinearLayout rowsBox;
    private final ScrollView scroll;

    ComposerCompletionView(Context ctx, NativeTheme theme) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        setOrientation(VERTICAL);
        setVisibility(GONE);
        setElevation(theme.dpF(4));
        setBackground(rootBg);

        headView = new TextView(ctx);
        headView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        headView.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(4));
        headView.setMaxLines(1);
        headView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        addView(headView);

        scroll = new ScrollView(ctx);
        rowsBox = new LinearLayout(ctx);
        rowsBox.setOrientation(VERTICAL);
        rowsBox.setPadding(theme.dp(6), theme.dp(2), theme.dp(6), theme.dp(6));
        scroll.addView(rowsBox);
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams rootLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootLp.bottomMargin = theme.dp(6);
        setLayoutParams(rootLp);
        applyTheme(theme);
    }

    void applyTheme(NativeTheme next) {
        if (next == null || next == lastAppliedTheme) return;
        this.theme = next;
        this.lastAppliedTheme = next;

        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        rootBg.setColor(theme.tokens.bg2);
        rootBg.setCornerRadius(goucheng ? 0f : theme.dpF(16f));
        if (goucheng) {
            rootBg.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
        } else if (theme.tokens.borderCardDp > 0f) {
            int strokePx = Math.max(1, Math.round(theme.dpF(theme.tokens.borderCardDp)));
            rootBg.setStroke(strokePx, theme.tokens.borderSubtle);
        } else {
            rootBg.setStroke(0, Color.TRANSPARENT);
        }
        setElevation(theme.dpF(4));
        headView.setTextColor(theme.fgMuted);
        headView.setTypeface(theme.bodyBoldTypeface);
    }

    void hide() {
        setVisibility(GONE);
        rowsBox.removeAllViews();
    }

    boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    void showSlashCommands(
        String query,
        List<ComposerModels.SlashCommandItem> all,
        Consumer<ComposerModels.SlashCommandItem> onPick
    ) {
        rowsBox.removeAllViews();
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
        int count = 0;
        for (ComposerModels.SlashCommandItem c : all) {
            if (!q.isEmpty()
                && !c.name().toLowerCase(Locale.ROOT).contains(q)
                && !c.desc().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            if (++count > 24) break;
            String desc = c.desc().isEmpty() ? c.hint() : c.desc();
            addRow("/" + c.name(), c.cat(), desc, true, false, count == 1, () -> onPick.accept(c));
        }
        if (count == 0) {
            hide();
            return;
        }
        headView.setText(q.isEmpty()
            ? NativeTheme.f("斜杠命令 · {0} 项", count)
            : NativeTheme.f("斜杠命令 · 匹配 \"{0}\"", query));
        constrainHeight(count);
        setVisibility(VISIBLE);
    }

    void showFiles(
        ComposerCodec.FilesPage page,
        String query,
        Consumer<String> onEnterDir,
        Consumer<String> onPickFile
    ) {
        rowsBox.removeAllViews();
        if (page == null) {
            hide();
            return;
        }
        int count = 0;
        boolean hasQuery = query != null && !query.isEmpty();
        if (!hasQuery && !page.parent().isEmpty() && !page.parent().equals(page.path())) {
            count++;
            addRow("..", NativeTheme.t("上级目录"), page.parent(), false, true, count == 1,
                () -> onEnterDir.accept(page.parent()));
        }
        String base = page.path().endsWith("/") ? page.path().substring(0, page.path().length() - 1) : page.path();
        for (ComposerModels.FileEntryItem e : page.entries()) {
            if (++count > 30) break;
            String full = base + "/" + e.name();
            if (e.dir()) {
                addRow(e.name() + "/", NativeTheme.t("目录"), "", false, true, count == 1,
                    () -> onEnterDir.accept(full));
            } else {
                addRow(e.name(), NativeTheme.t("文件"), "", false, false, count == 1,
                    () -> onPickFile.accept(full));
            }
        }
        if (count == 0) {
            hide();
            return;
        }
        headView.setText(NativeTheme.f("引用文件 · {0}", page.path()));
        constrainHeight(count);
        setVisibility(VISIBLE);
    }

    private void constrainHeight(int rows) {
        int maxH = theme.dp(Math.min(200, Math.max(44, rows * 40)));
        LayoutParams lp = (LayoutParams) scroll.getLayoutParams();
        lp.height = rows > 5 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT;
        scroll.setLayoutParams(lp);
    }

    private void addRow(
        String primary,
        String tag,
        String desc,
        boolean mono,
        boolean dir,
        boolean active,
        Runnable onClick
    ) {
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        float rowRadius = goucheng ? 0f : theme.dpF(10f);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(8), theme.dp(8), theme.dp(8), theme.dp(8));
        row.setClickable(true);
        row.setFocusable(true);
        row.setStateListAnimator(null);
        row.setOnClickListener(v -> onClick.run());

        if (active) {
            GradientDrawable actBg = new GradientDrawable();
            actBg.setColor(theme.tokens.navActiveBg);
            actBg.setCornerRadius(rowRadius);
            row.setBackground(actBg);
        } else {
            GradientDrawable pressedBg = new GradientDrawable();
            pressedBg.setColor(theme.tokens.navActiveBg);
            pressedBg.setCornerRadius(rowRadius);
            GradientDrawable idleBg = new GradientDrawable();
            idleBg.setColor(Color.TRANSPARENT);
            idleBg.setCornerRadius(rowRadius);
            StateListDrawable sld = new StateListDrawable();
            sld.addState(new int[] { android.R.attr.state_pressed }, pressedBg);
            sld.addState(new int[] { android.R.attr.state_focused }, pressedBg);
            sld.addState(new int[0], idleBg);
            row.setBackground(sld);
        }

        int primaryCol = active ? theme.tokens.navActiveFg : (mono ? theme.accent : theme.fg);
        int secondaryCol = active ? theme.tokens.navActiveFg : theme.fgSub;
        int mutedCol = active ? theme.tokens.navActiveFg : theme.fgMuted;

        if (dir) {
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            ThemeIcons.applyTo(iv, "ic_folder", active ? theme.tokens.navActiveFg : theme.fgSub);
            LayoutParams ilp = new LayoutParams(theme.dp(16), theme.dp(16));
            ilp.rightMargin = theme.dp(8);
            row.addView(iv, ilp);
        }

        TextView p = new TextView(ctx);
        p.setText(primary);
        p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        p.setTextColor(primaryCol);
        p.setTypeface(mono ? theme.monoTypeface : theme.bodyBoldTypeface);
        p.setMaxLines(1);
        p.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(p);

        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(ctx);
            d.setText("  " + desc);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            d.setTextColor(secondaryCol);
            d.setTypeface(theme.bodyTypeface);
            d.setMaxLines(1);
            d.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(d, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            row.addView(new View(ctx), new LayoutParams(0, 1, 1f));
        }

        if (tag != null && !tag.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText(tag);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            t.setTextColor(mutedCol);
            t.setTypeface(theme.bodyTypeface);
            t.setPadding(theme.dp(6), 0, 0, 0);
            row.addView(t);
        }
        rowsBox.addView(row);
    }
}
