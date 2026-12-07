package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 左栏抽屉各行 ViewHolder 创建与绑定器（抽离自 DrawerListAdapter，零 NativeHostBridge 依赖）。
 * 144Hz 复用：所有圆角/圆点 Drawable 原地更新 + StyleState 脏检查短路未变样式。
 */
final class DrawerRowBinder {
    private final SimpleDateFormat fmtStamp = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());

    DrawerListAdapter.GroupVH createGroupHolder(Context c, NativeTheme theme) {
        LinearLayout box = rowBox(c, theme, LinearLayout.HORIZONTAL, 8, 10, 8, 5);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setLayoutParams(matchWrap());
        ImageView chev = iconView(c, theme, 14, 0, 6);
        box.addView(chev);
        TextView label = text(c, theme, 12f, true, 1);
        box.addView(label, weight1Wrap());
        TextView clearBtn = makeRowBtn(c, theme, NativeTheme.t("清空杂项"), 11.5f, false, 8, 3);
        clearBtn.setVisibility(View.GONE);
        box.addView(clearBtn);
        return new DrawerListAdapter.GroupVH(box, chev, label, clearBtn);
    }

    void bindGroup(DrawerListAdapter.GroupVH h, DrawerRow.GroupHeader g,
                   NativeTheme theme, DrawerListAdapter.RowListener listener) {
        boolean isPin = "pin".equals(g.key());
        String grpLabel = g.key().startsWith("m:") ? g.label() : NativeTheme.t(g.label());
        h.label.setText(grpLabel + " · " + g.count());

        if (!h.lastFoldInit || h.lastFolded != g.folded()) {
            h.chevIcon.setRotation(g.folded() ? -90f : 0f);
            h.lastFolded = g.folded();
            h.lastFoldInit = true;
        }
        if (h.lastTheme != theme || h.lastPin != isPin || h.lastShowClear != g.showClearMisc()) {
            int col = isPin ? theme.accent : theme.fgMuted;
            ThemeIcons.applyTo(h.chevIcon, "ic_chev_down", col);
            styleTv(h.label, col, theme.bodyBoldTypeface);
            if (g.showClearMisc()) {
                h.clearBtn.setVisibility(View.VISIBLE);
                styleTv(h.clearBtn, theme.errColor, theme.bodyTypeface);
                applyPill(h.clearBtnBg, theme, theme.tokens.bg3, theme.tokens.border, theme.tokens.cornerChipDp);
            } else {
                h.clearBtn.setVisibility(View.GONE);
            }
            h.lastTheme = theme;
            h.lastPin = isPin;
            h.lastShowClear = g.showClearMisc();
        }
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onToggleGroup(g.key()); });
        h.clearBtn.setOnClickListener(g.showClearMisc()
            ? v -> { if (listener != null) listener.onClearMiscClicked(); }
            : null);
    }

    DrawerListAdapter.SessionVH createSessionHolder(Context c, NativeTheme theme) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardLp(theme, 4));

        View activeBar = new View(c);
        activeBar.setVisibility(View.GONE);
        card.addView(activeBar, new LinearLayout.LayoutParams(theme.dp(2), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout inner = rowBox(c, theme, LinearLayout.HORIZONTAL, 12, 9, 6, 9);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(inner, weight1Wrap());

        LinearLayout main = new LinearLayout(c);
        main.setOrientation(LinearLayout.VERTICAL);
        inner.addView(main, weight1Wrap());

        LinearLayout titleRow = new LinearLayout(c);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        main.addView(titleRow);

        ImageView pinIcon = iconView(c, theme, 14, 0, 5);
        pinIcon.setVisibility(View.GONE);
        titleRow.addView(pinIcon);

        TextView title = text(c, theme, 14f, false, 2);
        titleRow.addView(title, weight1Wrap());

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

        View statusDot = new View(c);
        statusDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(theme.dp(7), theme.dp(7));
        dlp.leftMargin = theme.dp(8);
        metaRow.addView(statusDot, dlp);

        TextView badge = text(c, theme, 10.5f, true, 1);
        badge.setVisibility(View.GONE);
        metaRow.addView(badge, wrapLeft(theme, 5));

        ImageView moreBtn = makeIconTarget(c, theme, NativeTheme.t("更多操作"));
        inner.addView(moreBtn);
        return new DrawerListAdapter.SessionVH(card, activeBar, pinIcon, title, snippet, meta, statusDot, badge, moreBtn);
    }

    void bindSession(
        DrawerListAdapter.SessionVH h,
        DrawerRow.SessionRow r,
        boolean active,
        NativeTheme theme,
        DrawerListAdapter.RowListener listener
    ) {
        SessionSummary s = r.summary();
        boolean pinned = s.pinned() > 0L;
        h.title.setText(s.title());
        applySessionActive(h, active, theme);

        boolean themeChanged = h.lastBindTheme != theme;
        if (themeChanged || h.lastPinned != pinned || h.lastPinActive != active) {
            if (pinned) {
                h.pinIcon.setVisibility(View.VISIBLE);
                ThemeIcons.applyTo(h.pinIcon, "ic_pin", active ? theme.tokens.navActiveFg : theme.accent);
            } else {
                h.pinIcon.setVisibility(View.GONE);
            }
            h.lastPinned = pinned;
            h.lastPinActive = active;
        }

        if (!r.snippet().isEmpty()) {
            h.snippet.setVisibility(View.VISIBLE);
            h.snippet.setText(r.hitCount() > 1 ? (r.snippet() + NativeTheme.f(" · {0} 处", r.hitCount())) : r.snippet());
            if (themeChanged) styleTv(h.snippet, theme.fgSub, theme.bodyTypeface);
        } else {
            h.snippet.setVisibility(View.GONE);
        }

        String when = s.mtime() > 0L ? fmtStamp.format(new Date(s.mtime())) : "";
        String size = s.sizeKb() > 0 ? NativeTheme.f(" · {0} KB", s.sizeKb()) : "";
        h.meta.setText(when + size);
        if (themeChanged) styleTv(h.meta, theme.fgMuted, theme.bodyTypeface);

        boolean hasBadge = !r.statusBadge().isEmpty();
        if (hasBadge) {
            h.statusDot.setVisibility(View.VISIBLE);
            h.badge.setVisibility(View.VISIBLE);
            h.badge.setText(r.statusBadge());
            if (themeChanged || !h.lastHasBadge || h.lastBadgeTone != r.badgeTone()) {
                int dotCol = r.badgeTone() == 2 ? theme.tokens.dotWarn
                    : (r.badgeTone() == 1 ? theme.tokens.dotLive : theme.tokens.dotIdle);
                h.dotBg.setColor(dotCol);
                styleTv(h.badge, dotCol, theme.bodyBoldTypeface);
            }
        } else {
            h.statusDot.setVisibility(View.GONE);
            h.badge.setVisibility(View.GONE);
        }
        h.lastHasBadge = hasBadge;
        h.lastBadgeTone = r.badgeTone();
        h.lastBindTheme = theme;

        h.moreBtn.setOnClickListener(v -> { if (listener != null) listener.onSessionMenuClicked(s); });
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onSessionClicked(s, r.hitCount() > 0); });
        h.itemView.setOnLongClickListener(v -> { if (listener != null) listener.onSessionMenuClicked(s); return true; });
    }

    void applySessionActive(DrawerListAdapter.SessionVH h, boolean active, NativeTheme theme) {
        if (h.lastActiveInit && h.lastActiveTheme == theme && h.lastActive == active) return;
        boolean goucheng = isGoucheng(theme);
        boolean shise = ThemePrefs.SKIN_SHISE.equals(theme.skin);
        float radius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);
        int fill = !active ? Color.TRANSPARENT : (shise || goucheng ? theme.tokens.navActiveBg : theme.tokens.bg4);
        int strokeW = goucheng ? Math.max(1, theme.dp(1.5f)) : 0;
        int strokeCol = goucheng ? (active ? theme.fg : theme.tokens.border) : Color.TRANSPARENT;

        h.cardBg.setColor(fill);
        h.cardBg.setCornerRadius(radius);
        h.cardBg.setStroke(strokeW, strokeCol);
        if (goucheng && active) {
            h.activeBar.setVisibility(View.VISIBLE);
            h.activeBar.setBackgroundColor(theme.accent);
        } else {
            h.activeBar.setVisibility(View.GONE);
        }
        styleTv(h.title, active ? theme.tokens.navActiveFg : theme.fg,
            active ? theme.bodyBoldTypeface : theme.bodyTypeface);
        if (h.pinIcon.getVisibility() == View.VISIBLE) {
            ThemeIcons.applyTo(h.pinIcon, "ic_pin", active ? theme.tokens.navActiveFg : theme.accent);
            h.lastPinActive = active;
        }
        ThemeIcons.applyTo(h.moreBtn, "ic_more_horiz", active ? theme.tokens.navActiveFg : theme.fgMuted);
        h.lastActiveTheme = theme;
        h.lastActive = active;
        h.lastActiveInit = true;
    }

    DrawerListAdapter.TrashVH createTrashHolder(Context c, NativeTheme theme) {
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
        TextView restore = makeRowBtn(c, theme, NativeTheme.t("恢复"), 12f, true, 10, 5);
        TextView purge = makeRowBtn(c, theme, NativeTheme.t("彻底删除"), 12f, true, 10, 5);
        acts.addView(restore);
        acts.addView(purge, wrapLeft(theme, 8));
        return new DrawerListAdapter.TrashVH(card, title, meta, restore, purge);
    }

    void bindTrash(DrawerListAdapter.TrashVH h, DrawerRow.TrashRow row,
                   NativeTheme theme, DrawerListAdapter.RowListener listener) {
        DrawerModels.TrashItem t = row.item();
        h.title.setText(t.title());
        String when = t.deletedAt() > 0L ? fmtStamp.format(new Date(t.deletedAt())) : "";
        h.meta.setText(NativeTheme.f("删除于 {0} · {1} KB", when, Math.max(1L, t.sizeBytes() / 1024L)));
        h.restoreBtn.setVisibility(t.purgePending() ? View.GONE : View.VISIBLE);

        if (h.lastTheme != theme) {
            applyPill(h.cardBg, theme, theme.tokens.bg3, theme.tokens.border, theme.tokens.cornerCardDp);
            styleTv(h.title, theme.fg, theme.bodyTypeface);
            styleTv(h.meta, theme.fgMuted, theme.bodyTypeface);
            styleTv(h.restoreBtn, theme.tokens.onAccent, theme.bodyBoldTypeface);
            applyPill(h.restoreBg, theme, theme.tokens.accentBtn, theme.fg, theme.tokens.cornerChipDp);
            styleTv(h.purgeBtn, theme.errColor, theme.bodyBoldTypeface);
            applyPill(h.purgeBg, theme, theme.tokens.bg4, theme.tokens.border, theme.tokens.cornerChipDp);
            h.lastTheme = theme;
        }
        h.restoreBtn.setOnClickListener(v -> { if (listener != null) listener.onRestoreTrash(t.id()); });
        h.purgeBtn.setOnClickListener(v -> { if (listener != null) listener.onPurgeTrash(t.id()); });
    }

    DrawerListAdapter.TextVH createBmGroupHolder(Context c, NativeTheme theme) {
        TextView tv = text(c, theme, 12f, true, 1);
        tv.setPadding(theme.dp(8), theme.dp(10), theme.dp(8), theme.dp(4));
        tv.setLayoutParams(matchWrap());
        return new DrawerListAdapter.TextVH(tv);
    }

    void bindBmGroup(DrawerListAdapter.TextVH h, DrawerRow.BookmarkGroup g, NativeTheme theme) {
        h.tv.setText(g.title().isEmpty() ? NativeTheme.t("(无标题会话)") : g.title());
        if (h.lastTheme != theme) {
            styleTv(h.tv, theme.accent, theme.bodyBoldTypeface);
            h.lastTheme = theme;
        }
        h.tv.setOnClickListener(null);
    }

    DrawerListAdapter.BookmarkVH createBmRowHolder(Context c, NativeTheme theme) {
        LinearLayout card = rowBox(c, theme, LinearLayout.HORIZONTAL, 12, 9, 6, 9);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardLp(theme, 5));
        LinearLayout main = new LinearLayout(c);
        main.setOrientation(LinearLayout.VERTICAL);
        card.addView(main, weight1Wrap());
        TextView ex = text(c, theme, 13.5f, false, 2);
        main.addView(ex);
        TextView sub = text(c, theme, 11.5f, false, 1);
        sub.setPadding(0, theme.dp(3), 0, 0);
        main.addView(sub);
        ImageView del = makeIconTarget(c, theme, NativeTheme.t("删除书签"));
        card.addView(del);
        return new DrawerListAdapter.BookmarkVH(card, ex, sub, del);
    }

    void bindBookmark(DrawerListAdapter.BookmarkVH h, DrawerRow.BookmarkRow row,
                      NativeTheme theme, DrawerListAdapter.RowListener listener) {
        DrawerModels.BookmarkItem b = row.item();
        h.excerpt.setText(b.excerpt().isEmpty() ? "…" : b.excerpt());
        String who = "user".equals(b.role()) ? NativeTheme.t("提问") : NativeTheme.t("回复");
        String when = b.at() > 0L ? fmtStamp.format(new Date(b.at())) : "";
        h.sub.setText(who + (when.isEmpty() ? "" : (" · " + when)));

        if (h.lastTheme != theme) {
            applyPill(h.cardBg, theme, theme.tokens.bg3, theme.tokens.border, theme.tokens.cornerChipDp);
            styleTv(h.excerpt, theme.fg, theme.bodyTypeface);
            styleTv(h.sub, theme.fgMuted, theme.bodyTypeface);
            ThemeIcons.applyTo(h.delBtn, "ic_close", theme.fgMuted);
            h.lastTheme = theme;
        }
        h.delBtn.setOnClickListener(v -> { if (listener != null) listener.onDeleteBookmark(b.id()); });
        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onBookmarkClicked(b); });
    }

    DrawerListAdapter.TextVH createFooterHolder(Context c, NativeTheme theme) {
        TextView tv = text(c, theme, 12.5f, false, 3);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(12), theme.dp(14), theme.dp(12), theme.dp(14));
        tv.setStateListAnimator(null);
        tv.setLayoutParams(matchWrap());
        return new DrawerListAdapter.TextVH(tv);
    }

    void bindFooter(DrawerListAdapter.TextVH h, DrawerRow.FooterRow f,
                    NativeTheme theme, DrawerListAdapter.RowListener listener) {
        h.tv.setText(f.text());
        boolean click = f.clickableLoadMore();
        if (!h.lastInit || h.lastTheme != theme || h.lastClickable != click) {
            styleTv(h.tv, click ? theme.accent : theme.fgMuted, theme.bodyTypeface);
            if (click) {
                applyPill(h.footerBg, theme, theme.tokens.bg3, theme.tokens.border, theme.tokens.cornerChipDp);
                h.tv.setBackground(h.footerBg);
            } else {
                h.tv.setBackground(null);
            }
            h.lastTheme = theme;
            h.lastClickable = click;
            h.lastInit = true;
        }
        h.tv.setOnClickListener(click ? v -> { if (listener != null) listener.onLoadMoreClicked(); } : null);
    }

    private static boolean isGoucheng(NativeTheme theme) {
        return ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
    }

    private static void styleTv(TextView tv, int color, Typeface tf) {
        tv.setTextColor(color);
        tv.setTypeface(tf);
    }

    private static void applyPill(GradientDrawable bg, NativeTheme theme, int fill, int strokeCol, float cornerDp) {
        boolean goucheng = isGoucheng(theme);
        bg.setColor(fill);
        bg.setCornerRadius(goucheng ? 0f : theme.dpF(cornerDp));
        bg.setStroke(goucheng ? Math.max(1, theme.dp(1.5f)) : 0, strokeCol);
    }

    private LinearLayout rowBox(Context c, NativeTheme theme, int orientation, int l, int t, int r, int b) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(orientation);
        box.setPadding(theme.dp(l), theme.dp(t), theme.dp(r), theme.dp(b));
        return box;
    }

    private ImageView iconView(Context c, NativeTheme theme, int sizeDp, int leftDp, int rightDp) {
        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int s = theme.dp(sizeDp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
        lp.leftMargin = theme.dp(leftDp);
        lp.rightMargin = theme.dp(rightDp);
        iv.setLayoutParams(lp);
        return iv;
    }

    private ImageView makeIconTarget(Context c, NativeTheme theme, String desc) {
        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(desc);
        int pad = theme.dp(9);
        iv.setPadding(pad, pad, pad, pad);
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setStateListAnimator(null);
        int sz = theme.dp(36);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        return iv;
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

    private TextView makeRowBtn(Context c, NativeTheme theme, String label, float sp, boolean bold, int hDp, int vDp) {
        TextView tv = text(c, theme, sp, bold, 1);
        tv.setText(label);
        tv.setPadding(theme.dp(hDp), theme.dp(vDp), theme.dp(hDp), theme.dp(vDp));
        tv.setStateListAnimator(null);
        return tv;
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

    private static LinearLayout.LayoutParams weight1Wrap() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static RecyclerView.LayoutParams matchWrap() {
        return new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
