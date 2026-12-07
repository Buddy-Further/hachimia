package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 贴靠输入框上方的轻量 @ 文件 / / 斜杠命令补全浮层（不抢占 EditText 焦点，保证输入法不断触）。
 */
final class ComposerCompletionView extends LinearLayout {
    private final Context ctx;
    private NativeTheme theme;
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

        headView = new TextView(ctx);
        headView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        headView.setTypeface(theme.bodyBoldTypeface);
        headView.setPadding(theme.dp(12), theme.dp(7), theme.dp(12), theme.dp(6));
        headView.setMaxLines(1);
        headView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        addView(headView);

        scroll = new ScrollView(ctx);
        rowsBox = new LinearLayout(ctx);
        rowsBox.setOrientation(VERTICAL);
        scroll.addView(rowsBox);
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams rootLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootLp.bottomMargin = theme.dp(6);
        setLayoutParams(rootLp);
        applyTheme(theme);
    }

    void applyTheme(NativeTheme next) {
        if (next == null) return;
        this.theme = next;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface);
        bg.setCornerRadius(theme.dpF(10));
        bg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        setBackground(bg);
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
            addRow("/" + c.name(), c.cat(), desc, true, () -> onPick.accept(c));
        }
        if (count == 0) {
            hide();
            return;
        }
        headView.setText(q.isEmpty() ? ("斜杠命令 · " + count + " 项") : ("斜杠命令 · 匹配 \"" + query + "\""));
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
            addRow("..", "上级目录", page.parent(), false, () -> onEnterDir.accept(page.parent()));
        }
        String base = page.path().endsWith("/") ? page.path().substring(0, page.path().length() - 1) : page.path();
        for (ComposerModels.FileEntryItem e : page.entries()) {
            if (++count > 30) break;
            String full = base + "/" + e.name();
            if (e.dir()) {
                addRow(e.name() + "/", "目录", "", false, () -> onEnterDir.accept(full));
            } else {
                addRow(e.name(), "文件", "", false, () -> onPickFile.accept(full));
            }
        }
        if (count == 0) {
            hide();
            return;
        }
        headView.setText("引用文件 · " + page.path());
        constrainHeight(count);
        setVisibility(VISIBLE);
    }

    private void constrainHeight(int rows) {
        int maxH = theme.dp(Math.min(200, Math.max(44, rows * 40)));
        LayoutParams lp = (LayoutParams) scroll.getLayoutParams();
        lp.height = rows > 5 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT;
        scroll.setLayoutParams(lp);
    }

    private void addRow(String primary, String tag, String desc, boolean mono, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(12), theme.dp(8), theme.dp(12), theme.dp(8));
        row.setOnClickListener(v -> onClick.run());

        TextView p = new TextView(ctx);
        p.setText(primary);
        p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        p.setTextColor(mono ? theme.accent : theme.fg);
        p.setTypeface(mono ? theme.monoTypeface : theme.bodyBoldTypeface);
        p.setMaxLines(1);
        p.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(p);

        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(ctx);
            d.setText("  " + desc);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            d.setTextColor(theme.fgSub);
            d.setTypeface(theme.bodyTypeface);
            d.setMaxLines(1);
            d.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(d, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            row.addView(new TextView(ctx), new LayoutParams(0, 1, 1f));
        }

        if (tag != null && !tag.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText(tag);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            t.setTextColor(theme.fgMuted);
            t.setTypeface(theme.bodyTypeface);
            t.setPadding(theme.dp(6), 0, 0, 0);
            row.addView(t);
        }
        rowsBox.addView(row);
    }
}
