package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 左栏抽屉各行 ViewHolder 创建与绑定器（抽离自 DrawerListAdapter，零 NativeHostBridge 依赖）。
 */
final class DrawerRowBinder {
    static final class GroupVH extends RecyclerView.ViewHolder {
        final TextView label, clearBtn;
        GroupVH(View r, TextView label, TextView clearBtn) { super(r); this.label = label; this.clearBtn = clearBtn; }
    }

    static final class SessionVH extends RecyclerView.ViewHolder {
        final TextView title, snippet, meta, badge, moreBtn;
        SessionVH(View r, TextView title, TextView snippet, TextView meta, TextView badge, TextView moreBtn) {
            super(r); this.title = title; this.snippet = snippet; this.meta = meta; this.badge = badge; this.moreBtn = moreBtn;
        }
    }

    static final class TrashVH extends RecyclerView.ViewHolder {
        final TextView title, meta, restoreBtn, purgeBtn;
        TrashVH(View r, TextView title, TextView meta, TextView restoreBtn, TextView purgeBtn) {
            super(r); this.title = title; this.meta = meta; this.restoreBtn = restoreBtn; this.purgeBtn = purgeBtn;
        }
    }

    static final class BookmarkVH extends RecyclerView.ViewHolder {
        final TextView excerpt, sub, delBtn;
        BookmarkVH(View r, TextView excerpt, TextView sub, TextView delBtn) {
            super(r); this.excerpt = excerpt; this.sub = sub; this.delBtn = delBtn;
        }
    }

    static final class TextVH extends RecyclerView.ViewHolder {
        final TextView tv;
        TextVH(TextView tv) { super(tv); this.tv = tv; }
    }

    private final SimpleDateFormat fmtStamp = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());

    GroupVH createGroupHolder(Context c, NativeTheme theme) {
        LinearLayout box = rowBox(c, theme, LinearLayout.HORIZONTAL, 8, 10, 8, 5);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setLayoutParams(matchWrap());
        TextView label = text(c, theme, 12f, true, 1);
        box.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clearBtn = text(c, theme, 11.5f, false, 1);
        clearBtn.setText("清空杂项");
        clearBtn.setPadding(theme.dp(8), theme.dp(3), theme.dp(8), theme.dp(3));
        clearBtn.setVisibility(View.GONE);
        box.addView(clearBtn);
        return new GroupVH(box, label, clearBtn);
    }

    void bindGroup(GroupVH h, DrawerRow.GroupHeader g, NativeTheme theme, DrawerListAdapter.RowListener listener) {
        h.label.setText((g.folded() ? "▸ " : "▾ ") + g.label() + " · " + g.count());
        h.label.setTextColor("pin".equals(g.key()) ? theme.accent : theme.fgMuted);
        h.label.setTypeface(theme.bodyBoldTypeface);
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onToggleGroup(g.key()); });
        if (g.showClearMisc()) {
            h.clearBtn.setVisibility(View.VISIBLE);
            h.clearBtn.setTextColor(theme.errColor);
            h.clearBtn.setTypeface(theme.bodyTypeface);
            h.clearBtn.setBackground(pillBg(theme, theme.surfaceAlt, theme.border, 6));
            h.clearBtn.setOnClickListener(v -> { if (listener != null) listener.onClearMiscClicked(); });
        } else {
            h.clearBtn.setVisibility(View.GONE);
        }
    }

    SessionVH createSessionHolder(Context c, NativeTheme theme) {
        LinearLayout card = rowBox(c, theme, LinearLayout.HORIZONTAL, 12, 9, 8, 9);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardLp(theme, 5));

        LinearLayout main = new LinearLayout(c);
        main.setOrientation(LinearLayout.VERTICAL);
        card.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = text(c, theme, 14f, false, 2);
        main.addView(title);
        TextView snippet = text(c, theme, 12f, false, 2);
        snippet.setPadding(0, theme.dp(3), 0, 0);
        snippet.setVisibility(View.GONE);
        main.addView(snippet);

        LinearLayout metaRow = new LinearLayout(c);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(0, theme.dp(4), 0, 0);
        main.addView(metaRow);

        TextView meta = text(c, theme, 11.5f, false, 1);
        metaRow.addView(meta);
        TextView badge = text(c, theme, 10.5f, true, 1);
        badge.setPadding(theme.dp(6), theme.dp(1), theme.dp(6), theme.dp(1));
        badge.setVisibility(View.GONE);
        metaRow.addView(badge, wrapLeft(theme, 6));

        TextView moreBtn = text(c, theme, 16f, false, 1);
        moreBtn.setText("⋯");
        moreBtn.setPadding(theme.dp(8), theme.dp(6), theme.dp(6), theme.dp(6));
        card.addView(moreBtn);
        return new SessionVH(card, title, snippet, meta, badge, moreBtn);
    }

    void bindSession(
        SessionVH h,
        DrawerRow.SessionRow r,
        boolean active,
        NativeTheme theme,
        DrawerListAdapter.RowListener listener
    ) {
        SessionSummary s = r.summary();
        h.title.setText((s.pinned() > 0L ? "📌 " : "") + s.title());
        applySessionActive(h, active, theme);

        if (!r.snippet().isEmpty()) {
            h.snippet.setVisibility(View.VISIBLE);
            h.snippet.setText(r.snippet() + (r.hitCount() > 1 ? (" · " + r.hitCount() + " 处") : ""));
            h.snippet.setTextColor(theme.fgSub);
            h.snippet.setTypeface(theme.bodyTypeface);
        } else {
            h.snippet.setVisibility(View.GONE);
        }

        String when = s.mtime() > 0L ? fmtStamp.format(new Date(s.mtime())) : "";
        String size = s.sizeKb() > 0 ? (" · " + s.sizeKb() + " KB") : "";
        h.meta.setText(when + size);
        h.meta.setTextColor(theme.fgMuted);
        h.meta.setTypeface(theme.bodyTypeface);

        if (!r.statusBadge().isEmpty()) {
            int col = r.badgeTone() == 2 ? theme.warnColor : (r.badgeTone() == 1 ? theme.accent : theme.fgSub);
            h.badge.setVisibility(View.VISIBLE);
            h.badge.setText(r.statusBadge());
            h.badge.setTextColor(col);
            h.badge.setTypeface(theme.bodyBoldTypeface);
            h.badge.setBackground(pillBg(theme, theme.surfaceAlt, col, 6));
        } else {
            h.badge.setVisibility(View.GONE);
        }

        h.moreBtn.setTextColor(theme.fgMuted);
        h.moreBtn.setOnClickListener(v -> { if (listener != null) listener.onSessionMenuClicked(s); });
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onSessionClicked(s, r.hitCount() > 0); });
        h.itemView.setOnLongClickListener(v -> { if (listener != null) listener.onSessionMenuClicked(s); return true; });
    }

    void applySessionActive(SessionVH h, boolean active, NativeTheme theme) {
        h.itemView.setBackground(pillBg(theme, active ? theme.accentSoft : theme.surface,
            active ? theme.accent : theme.border, 10));
        h.title.setTextColor(active ? theme.accent : theme.fg);
        h.title.setTypeface(active ? theme.bodyBoldTypeface : theme.bodyTypeface);
    }

    TrashVH createTrashHolder(Context c, NativeTheme theme) {
        LinearLayout card = rowBox(c, theme, LinearLayout.VERTICAL, 12, 10, 12, 10);
        card.setLayoutParams(cardLp(theme, 6));
        TextView title = text(c, theme, 14f, false, 2);
        card.addView(title);
        TextView meta = text(c, theme, 11.5f, false, 1);
        meta.setPadding(0, theme.dp(3), 0, theme.dp(6));
        card.addView(meta);
        LinearLayout acts = new LinearLayout(c);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        card.addView(acts);
        TextView restore = makeRowBtn(c, theme, "恢复");
        TextView purge = makeRowBtn(c, theme, "彻底删除");
        acts.addView(restore);
        acts.addView(purge, wrapLeft(theme, 8));
        return new TrashVH(card, title, meta, restore, purge);
    }

    void bindTrash(TrashVH h, DrawerRow.TrashRow row, NativeTheme theme, DrawerListAdapter.RowListener listener) {
        DrawerModels.TrashItem t = row.item();
        h.itemView.setBackground(pillBg(theme, theme.surface, theme.border, 10));
        h.title.setText(t.title());
        h.title.setTextColor(theme.fg);
        h.title.setTypeface(theme.bodyTypeface);
        String when = t.deletedAt() > 0L ? fmtStamp.format(new Date(t.deletedAt())) : "";
        h.meta.setText("删除于 " + when + " · " + Math.max(1L, t.sizeBytes() / 1024L) + " KB");
        h.meta.setTextColor(theme.fgMuted);
        h.meta.setTypeface(theme.bodyTypeface);

        h.restoreBtn.setVisibility(t.purgePending() ? View.GONE : View.VISIBLE);
        h.restoreBtn.setTextColor(theme.accent);
        h.restoreBtn.setTypeface(theme.bodyBoldTypeface);
        h.restoreBtn.setBackground(pillBg(theme, theme.accentSoft, theme.accent, 7));
        h.restoreBtn.setOnClickListener(v -> { if (listener != null) listener.onRestoreTrash(t.id()); });

        h.purgeBtn.setTextColor(theme.errColor);
        h.purgeBtn.setTypeface(theme.bodyBoldTypeface);
        h.purgeBtn.setBackground(pillBg(theme, theme.surfaceAlt, theme.border, 7));
        h.purgeBtn.setOnClickListener(v -> { if (listener != null) listener.onPurgeTrash(t.id()); });
    }

    TextVH createBmGroupHolder(Context c, NativeTheme theme) {
        TextView tv = text(c, theme, 12f, true, 1);
        tv.setPadding(theme.dp(8), theme.dp(10), theme.dp(8), theme.dp(4));
        tv.setLayoutParams(matchWrap());
        return new TextVH(tv);
    }

    void bindBmGroup(TextVH h, DrawerRow.BookmarkGroup g, NativeTheme theme) {
        h.tv.setText(g.title().isEmpty() ? "(无标题会话)" : g.title());
        h.tv.setTextColor(theme.accent);
        h.tv.setTypeface(theme.bodyBoldTypeface);
        h.tv.setOnClickListener(null);
    }

    BookmarkVH createBmRowHolder(Context c, NativeTheme theme) {
        LinearLayout card = rowBox(c, theme, LinearLayout.HORIZONTAL, 12, 9, 8, 9);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardLp(theme, 5));
        LinearLayout main = new LinearLayout(c);
        main.setOrientation(LinearLayout.VERTICAL);
        card.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ex = text(c, theme, 13.5f, false, 2);
        main.addView(ex);
        TextView sub = text(c, theme, 11.5f, false, 1);
        sub.setPadding(0, theme.dp(3), 0, 0);
        main.addView(sub);
        TextView del = text(c, theme, 16f, false, 1);
        del.setText("×");
        del.setPadding(theme.dp(10), theme.dp(6), theme.dp(8), theme.dp(6));
        card.addView(del);
        return new BookmarkVH(card, ex, sub, del);
    }

    void bindBookmark(BookmarkVH h, DrawerRow.BookmarkRow row, NativeTheme theme, DrawerListAdapter.RowListener listener) {
        DrawerModels.BookmarkItem b = row.item();
        h.itemView.setBackground(pillBg(theme, theme.surface, theme.border, 10));
        h.excerpt.setText(b.excerpt().isEmpty() ? "…" : b.excerpt());
        h.excerpt.setTextColor(theme.fg);
        h.excerpt.setTypeface(theme.bodyTypeface);
        String who = "user".equals(b.role()) ? "提问" : "回复";
        String when = b.at() > 0L ? fmtStamp.format(new Date(b.at())) : "";
        h.sub.setText(who + (when.isEmpty() ? "" : (" · " + when)));
        h.sub.setTextColor(theme.fgMuted);
        h.sub.setTypeface(theme.bodyTypeface);
        h.delBtn.setTextColor(theme.fgMuted);
        h.delBtn.setOnClickListener(v -> { if (listener != null) listener.onDeleteBookmark(b.id()); });
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onBookmarkClicked(b); });
    }

    TextVH createFooterHolder(Context c, NativeTheme theme) {
        TextView tv = text(c, theme, 12.5f, false, 3);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(12), theme.dp(14), theme.dp(12), theme.dp(14));
        tv.setLayoutParams(matchWrap());
        return new TextVH(tv);
    }

    void bindFooter(TextVH h, DrawerRow.FooterRow f, NativeTheme theme, DrawerListAdapter.RowListener listener) {
        h.tv.setText(f.text());
        h.tv.setTextColor(f.clickableLoadMore() ? theme.accent : theme.fgMuted);
        h.tv.setTypeface(theme.bodyTypeface);
        h.tv.setBackground(f.clickableLoadMore() ? pillBg(theme, theme.surfaceAlt, theme.border, 9) : null);
        h.tv.setOnClickListener(f.clickableLoadMore()
            ? v -> { if (listener != null) listener.onLoadMoreClicked(); }
            : null);
    }

    private LinearLayout rowBox(Context c, NativeTheme theme, int orientation, int l, int t, int r, int b) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(orientation);
        box.setPadding(theme.dp(l), theme.dp(t), theme.dp(r), theme.dp(b));
        return box;
    }

    private TextView text(Context c, NativeTheme theme, float sp, boolean bold, int maxLines) {
        TextView tv = new TextView(c);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(bold ? theme.bodyBoldTypeface : theme.bodyTypeface);
        if (maxLines > 0) {
            tv.setMaxLines(maxLines);
            tv.setEllipsize(TextUtils.TruncateAt.END);
        }
        return tv;
    }

    private TextView makeRowBtn(Context c, NativeTheme theme, String label) {
        TextView tv = text(c, theme, 12f, true, 1);
        tv.setText(label);
        tv.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        return tv;
    }

    static GradientDrawable pillBg(NativeTheme theme, int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(radiusDp));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        return d;
    }

    private static RecyclerView.LayoutParams cardLp(NativeTheme theme, int bottomMarginDp) {
        RecyclerView.LayoutParams lp = matchWrap();
        lp.bottomMargin = theme.dp(bottomMarginDp);
        return lp;
    }

    private static LinearLayout.LayoutParams wrapLeft(NativeTheme theme, int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dp);
        return lp;
    }

    private static RecyclerView.LayoutParams matchWrap() {
        return new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
