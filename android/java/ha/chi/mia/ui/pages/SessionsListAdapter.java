package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AsyncDifferConfig;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.SessionsPageLogic;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 原生会话管理页 144Hz 列表适配器与弹层构建助手（AsyncListDiffer 局部更新、零 notifyDataSetChanged / setTextIsSelectable）。 */
final class SessionsListAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private static final int T_BANNER = 0, T_EMPTY = 1, T_GROUP = 2, T_SESSION = 3, T_TRASH = 4, T_MORE = 5, T_TIP = 6;
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final Object PAYLOAD_THEME = new Object();
    private static final DiffUtil.ItemCallback<SessionsPageLogic.Row> DIFF = new DiffUtil.ItemCallback<>() {
        @Override public boolean areItemsTheSame(@NonNull SessionsPageLogic.Row a, @NonNull SessionsPageLogic.Row b) { return a.stableId().equals(b.stableId()); }
        @Override public boolean areContentsTheSame(@NonNull SessionsPageLogic.Row a, @NonNull SessionsPageLogic.Row b) { return a.equals(b); }
    };

    record MenuSpec(String icon, String label, boolean danger, Runnable action) {}

    interface Listener {
        void onBannerAction(String actionKey);
        void onToggleGroup(String groupKey);
        void onClearMiscClicked();
        void onSessionClicked(SessionsPageLogic.SessionRow row);
        void onMoreClicked(View anchor, SessionSummary summary);
        void onSizeClicked(SessionSummary summary);
        void onRestoreTrash(String id);
        void onPurgeTrash(String id);
        void onLoadMoreClicked();
    }

    private final AsyncListDiffer<SessionsPageLogic.Row> differ;
    private final Listener listener;
    private NativeTheme theme;

    SessionsListAdapter(NativeTheme theme, Listener listener) {
        this.theme = theme; this.listener = listener; setHasStableIds(false);
        ListUpdateCallback cb = new ListUpdateCallback() {
            @Override public void onInserted(int p, int c) { notifyItemRangeInserted(p, c); }
            @Override public void onRemoved(int p, int c) { notifyItemRangeRemoved(p, c); }
            @Override public void onMoved(int f, int t) { notifyItemMoved(f, t); }
            @Override public void onChanged(int p, int c, Object pl) { notifyItemRangeChanged(p, c, pl); }
        };
        this.differ = new AsyncListDiffer<>(cb, new AsyncDifferConfig.Builder<>(DIFF).build());
    }
    void setTheme(NativeTheme next) {
        if (next != null) { theme = next; int n = differ.getCurrentList().size(); if (n > 0) notifyItemRangeChanged(0, n, PAYLOAD_THEME); }
    }
    void refreshLocalizedLabels() { int n = differ.getCurrentList().size(); if (n > 0) notifyItemRangeChanged(0, n, PAYLOAD_THEME); }
    void submitRows(List<SessionsPageLogic.Row> next) { differ.submitList(next == null || next.isEmpty() ? null : List.copyOf(next)); }

    @Override public int getItemCount() { return differ.getCurrentList().size(); }
    @Override public int getItemViewType(int pos) {
        SessionsPageLogic.Row r = differ.getCurrentList().get(pos);
        if (r instanceof SessionsPageLogic.BannerRow) return T_BANNER;
        if (r instanceof SessionsPageLogic.EmptyRow) return T_EMPTY;
        if (r instanceof SessionsPageLogic.GroupHeaderRow) return T_GROUP;
        if (r instanceof SessionsPageLogic.SessionRow) return T_SESSION;
        if (r instanceof SessionsPageLogic.TrashRow) return T_TRASH;
        return r instanceof SessionsPageLogic.LoadMoreRow ? T_MORE : T_TIP;
    }

    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int type) {
        Context c = p.getContext();
        return switch (type) {
            case T_BANNER -> new BannerVH(c, theme);
            case T_EMPTY -> new EmptyVH(c, theme);
            case T_GROUP -> new GroupVH(c, theme);
            case T_SESSION -> new SessionVH(c, theme);
            case T_TRASH -> new TrashVH(c, theme);
            case T_MORE -> new LoadMoreVH(c, theme);
            default -> new TipVH(c, theme);
        };
    }

    @Override public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) { bindHolder(h, differ.getCurrentList().get(pos)); }
    @Override public void onBindViewHolder(RecyclerView.ViewHolder h, int pos, List<Object> payloads) { bindHolder(h, differ.getCurrentList().get(pos)); }

    private void bindHolder(RecyclerView.ViewHolder h, SessionsPageLogic.Row r) {
        if (h instanceof BannerVH vh && r instanceof SessionsPageLogic.BannerRow br) vh.bind(br, theme, listener);
        else if (h instanceof EmptyVH vh && r instanceof SessionsPageLogic.EmptyRow er) vh.bind(er, theme);
        else if (h instanceof GroupVH vh && r instanceof SessionsPageLogic.GroupHeaderRow gr) vh.bind(gr, theme, listener);
        else if (h instanceof SessionVH vh && r instanceof SessionsPageLogic.SessionRow sr) vh.bind(sr, theme, listener);
        else if (h instanceof TrashVH vh && r instanceof SessionsPageLogic.TrashRow tr) vh.bind(tr, theme, listener);
        else if (h instanceof LoadMoreVH vh && r instanceof SessionsPageLogic.LoadMoreRow mr) vh.bind(mr, theme, listener);
        else if (h instanceof TipVH vh && r instanceof SessionsPageLogic.TipRow tr) vh.bind(tr, theme);
    }

    static TextView tv(Context c, NativeTheme t, float sp, boolean bold, int col) { TextView v = new TextView(c); v.setIncludeFontPadding(false); styleTv(v, t, sp, bold, col); return v; }
    static void styleTv(TextView v, NativeTheme t, float sp, boolean bold, int col) { v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); v.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); v.setTextColor(col); }
    static ImageView iv(Context c) { ImageView v = new ImageView(c); v.setScaleType(ImageView.ScaleType.CENTER_INSIDE); return v; }
    static LinearLayout hBox(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp;
    }

    static PopupWindow showPopupMenu(View anchor, NativeTheme t, List<MenuSpec> items) {
        if (anchor == null || !anchor.isAttachedToWindow()) return null;
        Context c = anchor.getContext(); SkinRules r = t.tokens.rules;
        LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(t.dp(6), t.dp(6), t.dp(6), t.dp(6));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.panelBgColor(t.tokens, t.dark));
        bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(12f))); bg.setStroke(t.borderPx(r.dialogStrokeDp(1f)), r.strokeColor(t.border, t.tokens));
        card.setBackground(bg);
        DisplayMetrics dm = c.getResources().getDisplayMetrics(); int popW = Math.min(t.dp(236), dm.widthPixels - t.dp(16));
        PopupWindow pop = new PopupWindow(card, popW, WC, true);
        for (MenuSpec ms : items) {
            LinearLayout row = hBox(c); row.setPadding(t.dp(10), t.dp(9), t.dp(10), t.dp(9)); row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);
            ImageView ic = iv(c); ThemeIcons.applyTo(ic, ms.icon(), ms.danger() ? t.errColor : t.fgSub);
            row.addView(ic, llp(t.dp(17), t.dp(17), 0, 0, t.dp(10), 0));
            TextView lbl = tv(c, t, 13.5f, false, ms.danger() ? t.errColor : t.fg); lbl.setText(ms.label()); lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            row.setOnClickListener(v -> { pop.dismiss(); ms.action().run(); }); card.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
        ThemeDialogHelper.preparePopupWindow(pop, c, null, 0f);
        card.measure(View.MeasureSpec.makeMeasureSpec(popW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels - t.dp(24), View.MeasureSpec.AT_MOST));
        int[] loc = new int[2]; anchor.getLocationInWindow(loc);
        int x = Math.max(t.dp(8), Math.min(loc[0] + anchor.getWidth() - popW, dm.widthPixels - popW - t.dp(8)));
        int y = loc[1] + anchor.getHeight() + t.dp(2);
        if (y + card.getMeasuredHeight() > dm.heightPixels - t.dp(8)) y = Math.max(t.dp(8), loc[1] - card.getMeasuredHeight() - t.dp(2));
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
        return pop;
    }

    static FormControlsKit.GoldenDialog buildConfirmDialog(Context c, NativeTheme t, String title, String msg, String confirm, String variant, Runnable onOk) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(c, t, title, 420);
        TextView body = tv(c, t, 13.5f, false, t.fgSub); body.setText(msg); body.setLineSpacing(t.dpF(2f), 1f);
        dlg.body().addView(body, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(confirm, variant, () -> { dlg.dismiss(); onOk.run(); });
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildSizeDialog(Context c, NativeTheme t) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(c, t, NativeTheme.t("本地记录大小"), 420);
        TextView body = tv(c, t, 13.5f, false, t.fgSub); body.setLineSpacing(t.dpF(2f), 1f);
        body.setText(NativeTheme.t("这条会话存在设备上的记录文件有多大，含聊天内容和工具调用。不是模型当前的上下文长度，也不是 token 用量或费用；压缩上下文后原始记录仍会保留，所以它会一直变大。"));
        dlg.body().addView(body, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("关闭"), "primary", dlg::dismiss);
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildRenameDialog(Context c, NativeTheme t, SessionSummary s, Consumer<String> onSave) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(c, t, NativeTheme.t("新的会话名称"), 420);
        EditText et = new EditText(c); et.setIncludeFontPadding(false); et.setSingleLine(true); et.setText(s.title()); et.setSelection(s.title().length());
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(14.5f)); et.setTypeface(t.uiTypeface); et.setTextColor(t.fg);
        et.setPadding(t.dp(12), t.dp(10), t.dp(12), t.dp(10));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark));
        bg.setCornerRadius(t.dpF(t.tokens.rules.cornerOrZeroDp(10f)));
        bg.setStroke(t.borderPx(t.tokens.rules.isHardEdge() ? 1.5f : 1f), t.tokens.rules.isHardEdge() ? t.fg : t.border);
        et.setBackground(bg); FormControlsKit.applyAccentCursor(et, t);
        dlg.body().addView(et, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        dlg.addFooterButton(NativeTheme.t("保存"), "primary", () -> {
            String next = et.getText() == null ? "" : et.getText().toString().trim();
            if (!next.isEmpty()) { dlg.dismiss(); onSave.accept(next); }
        });
        return dlg;
    }

    static FormControlsKit.GoldenDialog buildMoveProjectDialog(Context c, NativeTheme t, SessionSummary s, List<SessionsPageLogic.ProjectRef> projects, BiConsumer<String, String> onPick) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(c, t, NativeTheme.t("移到项目（会话记录跟着挪到项目目录）"), 440);
        SessionsPageLogic.ProjectRef cur = SessionsPageLogic.findProjectForCwd(projects, s.cwd());
        PageShellKit.CardList list = new PageShellKit.CardList(c, t);
        list.addRow(pickRow(c, t, (cur == null ? "✓ " : "") + NativeTheme.t("不放进项目"), () -> { dlg.dismiss(); onPick.accept(null, null); }));
        for (SessionsPageLogic.ProjectRef p : projects) {
            list.addRow(pickRow(c, t, ((cur != null && cur.id().equals(p.id())) ? "✓ " : "") + p.name(), () -> { dlg.dismiss(); onPick.accept(p.id(), p.name()); }));
        }
        dlg.body().addView(list, new LinearLayout.LayoutParams(MP, WC));
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        return dlg;
    }

    private static View pickRow(Context c, NativeTheme t, String label, Runnable onClick) {
        TextView v = tv(c, t, 14f, false, t.fg); v.setText(label); v.setPadding(0, t.dp(11), 0, t.dp(11));
        v.setClickable(true); v.setFocusable(true); v.setStateListAnimator(null); v.setOnClickListener(x -> onClick.run()); return v;
    }
    private static CharSequence highlightQuery(String text, String query, NativeTheme t) {
        String safe = text == null ? "" : text; List<int[]> ranges = SessionsPageLogic.findMatchRanges(safe, query);
        if (ranges.isEmpty()) return safe;
        SpannableStringBuilder sb = new SpannableStringBuilder(safe); int bg = ThemeTokens.withAlpha(t.accent, t.dark ? 0x42 : 0x26);
        for (int[] r : ranges) { sb.setSpan(new BackgroundColorSpan(bg), r[0], r[1], Spannable.SPAN_EXCLUSIVE_EXCLUSIVE); sb.setSpan(new ForegroundColorSpan(t.accent), r[0], r[1], Spannable.SPAN_EXCLUSIVE_EXCLUSIVE); }
        return sb;
    }
    private static String formatRelTime(long ms, long nowMs) {
        if (ms <= 0L) return "—";
        SessionsPageLogic.RelTimeParts p = SessionsPageLogic.relativeTimeParts(ms, nowMs);
        return switch (p.unit()) {
            case "just" -> NativeTheme.t("刚刚");
            case "min" -> NativeTheme.f("{0} 分钟前", p.value());
            case "hour" -> NativeTheme.f("{0} 小时前", p.value());
            case "day" -> NativeTheme.f("{0} 天前", p.value());
            default -> DateFormat.getDateInstance(DateFormat.SHORT).format(new Date(ms));
        };
    }
    private static String formatMonthGroup(String key, String fallback) {
        if (key == null || !key.startsWith("m:")) return fallback;
        int dash = key.indexOf('-', 2);
        if (dash <= 2 || dash + 1 >= key.length()) return fallback;
        try {
            int y = Integer.parseInt(key.substring(2, dash)), m = Integer.parseInt(key.substring(dash + 1));
            if (m < 1 || m > 12) return fallback;
            Locale def = Locale.getDefault();
            String lang = NativeHostBridge.lang();
            Locale loc = (lang == null || lang.isEmpty() || def.toLanguageTag().toLowerCase(Locale.ROOT).startsWith(lang.toLowerCase(Locale.ROOT)))
                ? def : Locale.forLanguageTag(lang);
            Calendar cal = Calendar.getInstance(); cal.clear(); cal.set(y, m - 1, 15, 12, 0, 0);
            String pat = android.text.format.DateFormat.getBestDateTimePattern(loc, "yMMM");
            return (pat == null || pat.isEmpty()) ? fallback : new SimpleDateFormat(pat, loc).format(cal.getTime());
        } catch (Exception ignored) { /* 非法月份键回退原始文案 */ return fallback; }
    }
    private static int parseColorOr(String hex, int fallback) {
        if (hex == null || hex.isEmpty()) return fallback;
        try { return Color.parseColor(hex); } catch (IllegalArgumentException ignored) { /* 非法十六进制颜色回退强调色 */ return fallback; }
    }

    private static final class BannerVH extends RecyclerView.ViewHolder {
        final PageShellKit.BannerView banner;
        BannerVH(Context c, NativeTheme t) {
            super(new FrameLayout(c)); itemView.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); itemView.setPadding(0, t.dp(4), 0, t.dp(6));
            banner = new PageShellKit.BannerView(c, t, "info", ""); ((FrameLayout) itemView).addView(banner, new FrameLayout.LayoutParams(MP, WC));
        }
        void bind(SessionsPageLogic.BannerRow r, NativeTheme t, Listener l) {
            banner.applyTheme(t); banner.setBanner(r.kind(), r.message());
            if (!r.actionLabel().isEmpty() && !r.actionKey().isEmpty()) banner.setAction(r.actionLabel(), () -> { if (l != null) l.onBannerAction(r.actionKey()); });
            else banner.setAction(null, null);
        }
    }

    private static final class EmptyVH extends RecyclerView.ViewHolder {
        final PageShellKit.EmptyState empty;
        EmptyVH(Context c, NativeTheme t) { super(new PageShellKit.EmptyState(c, t, "ic_sessions", "", "")); empty = (PageShellKit.EmptyState) itemView; empty.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); }
        void bind(SessionsPageLogic.EmptyRow r, NativeTheme t) { empty.applyTheme(t); empty.setContent(r.iconName(), r.title(), r.subtitle()); }
    }

    private static final class GroupVH extends RecyclerView.ViewHolder {
        final ImageView chev; final TextView label, clearBtn;
        GroupVH(Context c, NativeTheme t) {
            super(hBox(c)); LinearLayout row = (LinearLayout) itemView; row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);
            row.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); row.setPadding(t.dp(4), t.dp(14), t.dp(4), t.dp(6));
            chev = iv(c); row.addView(chev, llp(t.dp(14), t.dp(14), 0, 0, t.dp(6), 0));
            label = tv(c, t, 12.5f, true, t.tokens.fg3Decor); label.setSingleLine(true); label.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(label, new LinearLayout.LayoutParams(0, WC, 1f));
            clearBtn = PageShellKit.StyledButton.makeButton(c, t, NativeTheme.t("全部移到回收站"), "danger", true, null);
            clearBtn.setVisibility(View.GONE); row.addView(clearBtn, llp(WC, WC, t.dp(8), 0, 0, 0));
        }
        void bind(SessionsPageLogic.GroupHeaderRow g, NativeTheme t, Listener l) {
            int col = "pin".equals(g.key()) ? t.fgSub : t.tokens.fg3Decor;
            chev.setRotation(g.folded() ? -90f : 0f); ThemeIcons.applyTo(chev, "ic_chev_down", col);
            String title = g.key().startsWith("m:") ? formatMonthGroup(g.key(), g.label()) : NativeTheme.t(g.label());
            label.setText(title + " · " + g.count()); styleTv(label, t, 12.5f, true, col);
            itemView.setOnClickListener(v -> { if (l != null) l.onToggleGroup(g.key()); });
            if (g.showClearMisc()) {
                clearBtn.setVisibility(View.VISIBLE); clearBtn.setText(NativeTheme.t("全部移到回收站"));
                PageShellKit.StyledButton.styleButton(clearBtn, t, "danger", true);
                clearBtn.setOnClickListener(v -> { if (l != null) l.onClearMiscClicked(); });
            } else { clearBtn.setVisibility(View.GONE); clearBtn.setOnClickListener(null); }
        }
    }

    private static final class SessionVH extends RecyclerView.ViewHolder {
        final LinearLayout contentRow, projBox; final View activeStripe, divider, projDot;
        final FrameLayout checkBox; final ImageView checkIv, pinIv, schedIv, moreBtn;
        final TextView titleTv, snipTv, timeTv, sizeTv, projTv; final PageShellKit.StatusPill badgePill;
        final GradientDrawable rowBg = new GradientDrawable(), checkBg = new GradientDrawable(), sizeBg = new GradientDrawable(), dotBg = new GradientDrawable();

        SessionVH(Context c, NativeTheme t) {
            super(new LinearLayout(c)); LinearLayout root = (LinearLayout) itemView; root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); root.setClickable(true); root.setFocusable(true); root.setStateListAnimator(null);
            contentRow = hBox(c); contentRow.setMinimumHeight(t.dp(56)); contentRow.setBackground(rowBg); root.addView(contentRow, new LinearLayout.LayoutParams(MP, WC));
            activeStripe = new View(c); contentRow.addView(activeStripe, new LinearLayout.LayoutParams(t.dp(3), MP));
            checkBox = new FrameLayout(c); checkBox.setBackground(checkBg); checkIv = iv(c);
            checkBox.addView(checkIv, new FrameLayout.LayoutParams(t.dp(13), t.dp(13), Gravity.CENTER));
            contentRow.addView(checkBox, llp(t.dp(19), t.dp(19), t.dp(10), 0, 0, 0));
            LinearLayout main = new LinearLayout(c); main.setOrientation(LinearLayout.VERTICAL); main.setPadding(t.dp(10), t.dp(9), t.dp(6), t.dp(9));
            contentRow.addView(main, new LinearLayout.LayoutParams(0, WC, 1f));
            LinearLayout titleRow = hBox(c);
            pinIv = iv(c); titleRow.addView(pinIv, llp(t.dp(13), t.dp(13), 0, 0, t.dp(4), 0));
            schedIv = iv(c); titleRow.addView(schedIv, llp(t.dp(13), t.dp(13), 0, 0, t.dp(4), 0));
            titleTv = tv(c, t, 14.5f, false, t.fg); titleTv.setSingleLine(true); titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleRow.addView(titleTv, new LinearLayout.LayoutParams(0, WC, 1f)); main.addView(titleRow, new LinearLayout.LayoutParams(MP, WC));
            snipTv = tv(c, t, 12.5f, false, t.fgSub); snipTv.setMaxLines(2); snipTv.setEllipsize(TextUtils.TruncateAt.END);
            main.addView(snipTv, llp(MP, WC, 0, t.dp(3), 0, 0));
            LinearLayout metaRow = hBox(c);
            timeTv = tv(c, t, 12f, false, t.tokens.fg3Decor); timeTv.setSingleLine(true); timeTv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
            metaRow.addView(timeTv, new LinearLayout.LayoutParams(WC, WC));
            sizeTv = tv(c, t, 11.5f, false, t.tokens.fg3Decor); sizeTv.setSingleLine(true); sizeTv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
            sizeTv.setBackground(sizeBg); sizeTv.setClickable(true); sizeTv.setFocusable(true); sizeTv.setStateListAnimator(null); sizeTv.setPadding(t.dp(6), t.dp(1), t.dp(6), t.dp(1));
            metaRow.addView(sizeTv, llp(WC, WC, t.dp(8), 0, 0, 0));
            badgePill = new PageShellKit.StatusPill(c, t, "neutral", "", false); metaRow.addView(badgePill, llp(WC, WC, t.dp(8), 0, 0, 0));
            projBox = hBox(c); projDot = new View(c); projDot.setBackground(dotBg); projBox.addView(projDot, llp(t.dp(7), t.dp(7), 0, 0, t.dp(5), 0));
            projTv = tv(c, t, 12f, false, t.fgSub); projTv.setSingleLine(true); projTv.setEllipsize(TextUtils.TruncateAt.END); projBox.addView(projTv, new LinearLayout.LayoutParams(0, WC, 1f));
            LinearLayout.LayoutParams plp = llp(0, WC, t.dp(8), 0, 0, 0); plp.weight = 1f; metaRow.addView(projBox, plp); main.addView(metaRow, llp(MP, WC, 0, t.dp(4), 0, 0));
            moreBtn = iv(c); moreBtn.setClickable(true); moreBtn.setFocusable(true); moreBtn.setStateListAnimator(null); moreBtn.setPadding(t.dp(8), t.dp(8), t.dp(8), t.dp(8));
            contentRow.addView(moreBtn, llp(t.dp(36), t.dp(36), 0, 0, t.dp(4), 0));
            divider = new View(c); root.addView(divider, new LinearLayout.LayoutParams(MP, t.borderPx(1f)));
        }

        void bind(SessionsPageLogic.SessionRow r, NativeTheme t, Listener l) {
            SessionSummary s = r.summary(); SkinRules rules = t.tokens.rules; boolean picked = r.selecting() && r.selected();
            rowBg.setColor(picked ? ThemeTokens.withAlpha(t.accent, t.dark ? 0x33 : 0x1E) : (r.active() ? rules.sessionActiveFill(t.tokens, true) : Color.TRANSPARENT));
            rowBg.setCornerRadius(t.dpF(rules.cornerOrZeroDp(8f)));
            activeStripe.setBackgroundColor(r.active() ? t.accent : Color.TRANSPARENT); activeStripe.setVisibility(r.active() ? View.VISIBLE : View.INVISIBLE);
            divider.setBackgroundColor(t.divider);
            if (r.selecting()) {
                checkBox.setVisibility(View.VISIBLE); checkBg.setColor(picked ? t.accent : Color.TRANSPARENT); checkBg.setCornerRadius(t.dpF(rules.cornerOrZeroDp(5f)));
                checkBg.setStroke(t.borderPx(rules.isHardEdge() ? 1.5f : 1.25f), picked ? t.accent : (rules.isHardEdge() ? t.fg : t.border));
                checkIv.setVisibility(picked ? View.VISIBLE : View.GONE); if (picked) ThemeIcons.applyTo(checkIv, "ic_check", t.tokens.onAccent);
            } else checkBox.setVisibility(View.GONE);
            boolean pinned = s.pinned() > 0L; pinIv.setVisibility(pinned ? View.VISIBLE : View.GONE);
            if (pinned) ThemeIcons.applyTo(pinIv, "ic_pin", rules.pinActiveColor(t.tokens, r.active()));
            schedIv.setVisibility(r.scheduled() ? View.VISIBLE : View.GONE); if (r.scheduled()) ThemeIcons.applyTo(schedIv, "ic_tool_clock", t.tokens.fg3Decor);
            styleTv(titleTv, t, 14.5f, r.active(), rules.sessionActiveTextColor(t.tokens, r.active()));
            titleTv.setText(highlightQuery(s.title(), r.query(), t));
            if (!r.snippet().isEmpty()) {
                snipTv.setVisibility(View.VISIBLE); styleTv(snipTv, t, 12.5f, false, t.fgSub);
                SpannableStringBuilder sb = new SpannableStringBuilder(highlightQuery(r.snippet(), r.query(), t));
                if (r.hitCount() > 1) sb.append(" · ").append(NativeTheme.f("{0} 处", r.hitCount() >= 99 ? "99+" : String.valueOf(r.hitCount())));
                snipTv.setText(sb);
            } else snipTv.setVisibility(View.GONE);
            styleTv(timeTv, t, 12f, false, t.tokens.fg3Decor); timeTv.setText(SessionsPageLogic.formatStamp(s.mtime(), System.currentTimeMillis()));
            String sz = SessionsPageLogic.formatSize(s.sizeKb() * 1024L);
            if (!sz.isEmpty()) {
                sizeTv.setVisibility(View.VISIBLE); sizeTv.setText(sz); styleTv(sizeTv, t, 11.5f, false, t.tokens.fg3Decor);
                sizeBg.setColor(t.tokens.bg3); sizeBg.setCornerRadius(t.dpF(rules.cornerOrZeroDp(5f)));
                sizeTv.setClickable(!r.selecting()); sizeTv.setOnClickListener(r.selecting() ? null : v -> { if (l != null) l.onSizeClicked(s); });
            } else { sizeTv.setVisibility(View.GONE); sizeTv.setOnClickListener(null); }
            if (r.badge() != SessionsPageLogic.LiveBadge.NONE) {
                badgePill.setVisibility(View.VISIBLE); badgePill.applyTheme(t);
                switch (r.badge()) {
                    case WAITING_PERM -> { badgePill.setStatus("warn", NativeTheme.t("等你确认")); badgePill.setShowDot(true); }
                    case GENERATING -> { badgePill.setStatus("acc", NativeTheme.t("生成中")); badgePill.setShowDot(true); }
                    case BG_TASK -> { badgePill.setStatus("neutral", NativeTheme.t("后台任务在跑")); badgePill.setShowDot(true); }
                    case INTERRUPTED -> { badgePill.setStatus("warn", NativeTheme.t("已中断")); badgePill.setShowDot(false); }
                    default -> badgePill.setVisibility(View.GONE);
                }
            } else badgePill.setVisibility(View.GONE);
            if (!r.projectName().isEmpty()) {
                projBox.setVisibility(View.VISIBLE); dotBg.setShape(GradientDrawable.OVAL); dotBg.setColor(parseColorOr(r.projectColor(), t.accent));
                projTv.setText(r.projectName()); styleTv(projTv, t, 12f, false, t.fgSub);
            } else projBox.setVisibility(View.GONE);
            if (r.selecting()) { moreBtn.setVisibility(View.GONE); moreBtn.setOnClickListener(null); }
            else { moreBtn.setVisibility(View.VISIBLE); moreBtn.setContentDescription(NativeTheme.t("更多")); ThemeIcons.applyTo(moreBtn, "ic_more_horiz", t.tokens.fg3Decor); moreBtn.setOnClickListener(v -> { if (l != null) l.onMoreClicked(v, s); }); }
            itemView.setOnClickListener(v -> { if (l != null) l.onSessionClicked(r); });
            itemView.setOnLongClickListener(r.selecting() ? null : v -> { if (l != null) l.onMoreClicked(v, s); return true; });
        }
    }

    private static final class TrashVH extends RecyclerView.ViewHolder {
        final LinearLayout card; final TextView titleTv, metaTv, restoreBtn, purgeBtn; final PageShellKit.StatusPill pendingPill;
        final GradientDrawable cardBg = new GradientDrawable(); final HardShadowDrawable hardBg = new HardShadowDrawable();
        TrashVH(Context c, NativeTheme t) {
            super(new FrameLayout(c)); FrameLayout wrap = (FrameLayout) itemView;
            wrap.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); wrap.setPadding(0, t.dp(4), 0, t.dp(4)); wrap.setClipChildren(false); wrap.setClipToPadding(false);
            card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL); card.setClipChildren(false); card.setClipToPadding(false);
            wrap.addView(card, new FrameLayout.LayoutParams(MP, WC));
            titleTv = tv(c, t, 14.5f, true, t.fg); titleTv.setMaxLines(2); titleTv.setEllipsize(TextUtils.TruncateAt.END); card.addView(titleTv, new LinearLayout.LayoutParams(MP, WC));
            metaTv = tv(c, t, 12f, false, t.tokens.fg3Decor); metaTv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); card.addView(metaTv, llp(MP, WC, 0, t.dp(4), 0, t.dp(8)));
            LinearLayout acts = hBox(c); pendingPill = new PageShellKit.StatusPill(c, t, "warn", "", false);
            restoreBtn = PageShellKit.StyledButton.makeButton(c, t, NativeTheme.t("恢复"), "primary", true, null);
            purgeBtn = PageShellKit.StyledButton.makeButton(c, t, NativeTheme.t("彻底删除"), "danger", true, null);
            acts.addView(pendingPill, llp(WC, WC, 0, 0, t.dp(8), 0)); acts.addView(restoreBtn, llp(WC, WC, 0, 0, t.dp(8), 0)); acts.addView(purgeBtn, new LinearLayout.LayoutParams(WC, WC));
            card.addView(acts, new LinearLayout.LayoutParams(MP, WC));
        }
        void bind(SessionsPageLogic.TrashRow r, NativeTheme t, Listener l) {
            DrawerModels.TrashItem m = r.item(); PageShellKit.applyCardChrome(card, t, cardBg, hardBg, 14, 12);
            styleTv(titleTv, t, 14.5f, true, t.fg); titleTv.setText(m.title()); styleTv(metaTv, t, 12f, false, t.tokens.fg3Decor);
            metaTv.setText(NativeTheme.f("删除于 {0}", formatRelTime(m.deletedAt(), System.currentTimeMillis())) + " · " + Math.max(0L, Math.round(m.sizeBytes() / 1024.0)) + " KB");
            if (m.purgePending()) {
                pendingPill.setVisibility(View.VISIBLE); pendingPill.applyTheme(t); pendingPill.setStatus("warn", NativeTheme.t("正在彻底删除（等存储恢复）"));
                restoreBtn.setVisibility(View.GONE); restoreBtn.setOnClickListener(null);
            } else {
                pendingPill.setVisibility(View.GONE); restoreBtn.setVisibility(View.VISIBLE); restoreBtn.setText(NativeTheme.t("恢复"));
                PageShellKit.StyledButton.styleButton(restoreBtn, t, "primary", true); restoreBtn.setEnabled(!r.restoring()); restoreBtn.setAlpha(r.restoring() ? 0.5f : 1f);
                restoreBtn.setOnClickListener(v -> { if (l != null && !r.restoring()) l.onRestoreTrash(m.id()); });
            }
            purgeBtn.setText(NativeTheme.t("彻底删除")); PageShellKit.StyledButton.styleButton(purgeBtn, t, "danger", true);
            purgeBtn.setOnClickListener(v -> { if (l != null) l.onPurgeTrash(m.id()); });
        }
    }

    private static final class LoadMoreVH extends RecyclerView.ViewHolder {
        final TextView hint, btn;
        LoadMoreVH(Context c, NativeTheme t) {
            super(new LinearLayout(c)); LinearLayout box = (LinearLayout) itemView; box.setOrientation(LinearLayout.VERTICAL); box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); box.setPadding(t.dp(8), t.dp(14), t.dp(8), t.dp(8));
            hint = tv(c, t, 12.5f, false, t.tokens.fg3Decor); hint.setGravity(Gravity.CENTER); box.addView(hint, new LinearLayout.LayoutParams(WC, WC));
            btn = PageShellKit.StyledButton.makeButton(c, t, "", "ghost", true, null); box.addView(btn, llp(WC, WC, 0, t.dp(8), 0, 0));
        }
        void bind(SessionsPageLogic.LoadMoreRow r, NativeTheme t, Listener l) {
            styleTv(hint, t, 12.5f, false, t.tokens.fg3Decor); hint.setText(NativeTheme.f("更早的 {0} 个没列出来，搜索标题或内容能找到", r.remaining()));
            btn.setText(NativeTheme.f("再显示 {0} 个", r.nextStep())); PageShellKit.StyledButton.styleButton(btn, t, "ghost", true);
            btn.setOnClickListener(v -> { if (l != null) l.onLoadMoreClicked(); });
        }
    }

    private static final class TipVH extends RecyclerView.ViewHolder {
        final TextView tv;
        TipVH(Context c, NativeTheme t) { super(tv(c, t, 12.5f, false, t.tokens.fg3Decor)); tv = (TextView) itemView; tv.setLayoutParams(new RecyclerView.LayoutParams(MP, WC)); tv.setPadding(t.dp(4), t.dp(12), t.dp(4), t.dp(6)); }
        void bind(SessionsPageLogic.TipRow r, NativeTheme t) { styleTv(tv, t, 12.5f, false, t.tokens.fg3Decor); tv.setText(r.text()); }
    }
}
