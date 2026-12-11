package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.UsageModels;
import ha.chi.mia.ui.net.NativeUsageClient;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.io.ByteArrayOutputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 1080×H 使用月报海报离屏 Bitmap 渲染器（移植 11-usage.js usDraw）、月报预览/管理弹层及额度消费卡绑定器。 */
public final class UsagePosterRenderer {
    public static final int POSTER_WIDTH = 1080;
    private static final int PAD = 72, MAX_AVATAR_BYTES = 512 * 1024, MAX_AVATAR_PX = 256;
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final ExecutorService POSTER_IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "hachimia-usage-poster"); t.setDaemon(true); return t; });

    public record LocalProfile(String name, String avatarDataUri) {}
    public interface ManageCallbacks {
        void onToggleRecording(boolean enabled, Consumer<Boolean> done);
        void onReimport();
        void onClearMonth(int year, int month0, String monthLabel);
        void onClearAll();
        void onShowDialog(FormControlsKit.GoldenDialog dialog);
    }
    private UsagePosterRenderer() {}

    public static LocalProfile readLocalProfile(Context appCtx, String loginEmail) {
        String raw = UiPrefsStore.getString(appCtx, "cc.profile", "{}"), name = "", av = "";
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(raw == null || raw.isEmpty() ? "{}" : raw));
            name = MiniJson.str(m, "name", "").trim(); av = MiniJson.str(m, "av", "").trim();
        } catch (RuntimeException ignored) { /* 损坏的 cc.profile 回退默认值 */ }
        if (name.isEmpty() && loginEmail != null && !loginEmail.isEmpty()) { int at = loginEmail.indexOf('@'); name = at > 0 ? loginEmail.substring(0, at) : loginEmail; }
        return new LocalProfile(name.isEmpty() ? "hachimia" : name, av);
    }

    /** 离屏线程调用：按当前皮肤与主题生成 1080×H ARGB_8888 月报海报 Bitmap。 */
    public static Bitmap renderPoster(UsageModels.MonthStats st, NativeTheme theme, LocalProfile who) {
        boolean dark = theme.dark;
        int bg0 = dark ? theme.tokens.bg2 : theme.bg, bg1 = dark ? theme.bg : theme.tokens.bg2;
        int acc = theme.accent, fg = theme.fg, fg2 = theme.fgSub, fg3 = theme.tokens.fg3Decor, on = theme.bg;
        int acc2 = dark ? SkinRules.mixColors(0xFFFFFFFF, acc, 0.30f) : SkinRules.mixColors(0xFF000000, acc, 0.15f);
        int tileCol = ThemeTokens.withAlpha(fg, dark ? 14 : 13), calRows = Math.max(1, (st.firstWeekdayMon0() + st.cal().size() + 6) / 7);
        int cell = (POSTER_WIDTH - 2 * PAD - 6 * 14) / 7, calH = 52 + calRows * (cell + 14), mdRows = Math.min(st.models().size(), 4);
        int h = 880 + calH + 70 + 300 + (mdRows > 0 ? 90 + mdRows * 64 : 0) + 110;

        Bitmap bmp = Bitmap.createBitmap(POSTER_WIDTH, h, Bitmap.Config.ARGB_8888); boolean ok = false;
        try {
        Canvas c = new Canvas(bmp); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        Typeface reg = theme.uiTypeface != null ? theme.uiTypeface : Typeface.SANS_SERIF, bold = theme.uiBoldTypeface != null ? theme.uiBoldTypeface : Typeface.DEFAULT_BOLD;
        RectF rf = new RectF();
        p.setShader(new LinearGradient(0f, 0f, 0f, h, bg0, bg1, Shader.TileMode.CLAMP)); c.drawRect(0f, 0f, POSTER_WIDTH, h, p);
        p.setShader(new RadialGradient(POSTER_WIDTH - 120f, 60f, 560f, ThemeTokens.withAlpha(acc, dark ? 77 : 41), ThemeTokens.withAlpha(acc, 0), Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, POSTER_WIDTH, h, p); p.setShader(null);

        float y = PAD + 34f;
        drawTxt(c, tp, "hachimia · " + NativeTheme.t("使用月报"), PAD, y, 30f, reg, fg2, Paint.Align.LEFT);
        if (who != null) drawProfileBadge(c, p, tp, who, y, acc, fg, on, bold);
        y += 92f; drawTxt(c, tp, formatMonthTitle(st.year(), st.month0()), PAD, y, 76f, bold, fg, Paint.Align.LEFT);

        y += 190f; String hero = UsageModels.formatGrouped(st.tot().m());
        tp.setTypeface(bold); tp.setTextSize(168f); tp.setTextAlign(Paint.Align.LEFT); float nw = tp.measureText(hero);
        tp.setShader(new LinearGradient(PAD, y - 150f, PAD + Math.max(1f, nw), y, acc2, acc, Shader.TileMode.CLAMP)); c.drawText(hero, PAD - 6f, y, tp); tp.setShader(null);
        drawTxt(c, tp, NativeTheme.t("次对话"), PAD + nw + 20f, y - 12f, 44f, bold, fg, Paint.Align.LEFT);

        Integer dp = st.deltaPercent(); y += 62f;
        String deltaText = dp == null ? NativeTheme.t("本月使用概览") : (st.partial() ? NativeTheme.f("比上月同期 {0}", (dp >= 0 ? "+" : "") + dp + "%") : NativeTheme.f("比上月 {0}", (dp >= 0 ? "+" : "") + dp + "%"));
        drawTxt(c, tp, deltaText, PAD, y, 32f, reg, dp == null ? fg2 : (dp >= 0 ? theme.okColor : theme.errColor), Paint.Align.LEFT);

        y += 50f;
        String[][] tiles = {
            { NativeTheme.t("活跃天数"), NativeTheme.f("{0} / {1} 天", st.activeDays(), st.daysInMonth()) },
            { NativeTheme.t("会话"), NativeTheme.f("{0} 个", UsageModels.formatGrouped(st.tot().sessions().size())) },
            { NativeTheme.t("最长连续"), NativeTheme.f("{0} 天", st.bestStreak()) },
            { st.topDayOfMonth() > 0 ? NativeTheme.f("最忙的一天 · {0} 次", UsageModels.formatGrouped(st.topMsgs())) : NativeTheme.t("最忙的一天"), st.topDayOfMonth() > 0 ? formatShortDay(st.year(), st.month0(), st.topDayOfMonth()) : "—" },
            { NativeTheme.t("工具调用"), NativeTheme.f("{0} 次", UsageModels.formatCompactCount(st.tot().tl())) },
            { NativeTheme.t("Claude 写了"), UsageModels.formatCompactCount(st.tot().outTok()) + " token" },
        };
        float tw = (POSTER_WIDTH - 2f * PAD - 48f) / 3f;
        for (int i = 0; i < 6; i++) {
            float tx = PAD + (i % 3) * (tw + 24f), ty = y + (i / 3) * 170f;
            p.setStyle(Paint.Style.FILL); p.setColor(tileCol); rf.set(tx, ty, tx + tw, ty + 146f); c.drawRoundRect(rf, 26f, 26f, p);
            drawTxt(c, tp, tiles[i][0], tx + 28f, ty + 52f, 26f, reg, fg3, Paint.Align.LEFT);
            drawTxt(c, tp, fitText(tp, tiles[i][1], 40f, bold, tw - 56f), tx + 28f, ty + 110f, 40f, bold, fg, Paint.Align.LEFT);
        }

        y += 380f; drawTxt(c, tp, NativeTheme.t("每天"), PAD, y + 10f, 30f, bold, fg, Paint.Align.LEFT);
        String[] wk = narrowWeekdaysMonFirst(); for (int i = 0; i < 7; i++) drawTxt(c, tp, wk[i], PAD + i * (cell + 14f) + cell * 0.5f, y + 58f, 22f, reg, fg3, Paint.Align.CENTER);
        long maxDay = 1L; for (UsageModels.CalDay d : st.cal()) if (d.msgs() > maxDay) maxDay = d.msgs();
        int[] lv = { ThemeTokens.withAlpha(fg, 15), ThemeTokens.withAlpha(acc, 71), ThemeTokens.withAlpha(acc, 122), ThemeTokens.withAlpha(acc, 179), ThemeTokens.withAlpha(acc, 230), acc2 };
        int futCol = ThemeTokens.withAlpha(fg, 6);
        for (int i = 0; i < st.cal().size(); i++) {
            UsageModels.CalDay d = st.cal().get(i); int k = i + st.firstWeekdayMon0();
            float cx = PAD + (k % 7) * (cell + 14f), cy = y + 76f + (k / 7) * (cell + 14f);
            int l = d.msgs() > 0L ? Math.min(5, 1 + (int) ((d.msgs() / (double) maxDay) * 4.999)) : 0;
            p.setStyle(Paint.Style.FILL); p.setColor(d.future() ? futCol : lv[l]); rf.set(cx, cy, cx + cell, cy + cell); c.drawRoundRect(rf, 18f, 18f, p);
            if (d.isToday()) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3f); p.setColor(fg); rf.set(cx + 1.5f, cy + 1.5f, cx + cell - 1.5f, cy + cell - 1.5f); c.drawRoundRect(rf, 17f, 17f, p); p.setStyle(Paint.Style.FILL); }
            drawTxt(c, tp, String.valueOf(d.dayOfMonth()), cx + 16f, cy + 34f, 22f, bold, l >= 4 ? on : (d.future() ? fg3 : fg2), Paint.Align.LEFT);
            if (d.msgs() > 0L) drawTxt(c, tp, UsageModels.formatGrouped(d.msgs()), cx + cell - 16f, cy + cell - 18f, 28f, bold, l >= 4 ? on : fg, Paint.Align.RIGHT);
        }

        y += calH + 70f; long hmax = 1L; for (long v : st.tot().hours24()) if (v > hmax) hmax = v;
        drawTxt(c, tp, NativeTheme.t("一天里什么时候聊"), PAD, y, 30f, bold, fg, Paint.Align.LEFT);
        if (st.tot().m() > 0L) drawTxt(c, tp, NativeTheme.f("最常在 {0} 点前后", st.peakHour()), POSTER_WIDTH - PAD, y, 26f, reg, acc, Paint.Align.RIGHT);
        float bw = (POSTER_WIDTH - 2f * PAD) / 24f, by = y + 200f; int hrMid = ThemeTokens.withAlpha(acc, 115), hrOff = ThemeTokens.withAlpha(fg, 18);
        for (int i = 0; i < 24; i++) {
            long v = st.tot().hours24()[i]; float bh = Math.max(4f, (float) ((v / (double) hmax) * 150.0));
            p.setColor(v == hmax && v > 0L ? acc : (v > 0L ? hrMid : hrOff)); rf.set(PAD + i * bw + 4f, by - bh, PAD + (i + 1) * bw - 4f, by); c.drawRoundRect(rf, 6f, 6f, p);
            if (i % 6 == 0) drawTxt(c, tp, String.format(Locale.ROOT, "%02d", i), PAD + i * bw + bw * 0.5f, by + 40f, 22f, reg, fg3, Paint.Align.CENTER);
        }

        y += 300f;
        if (mdRows > 0) {
            drawTxt(c, tp, NativeTheme.t("用得最多的模型"), PAD, y, 30f, bold, fg, Paint.Align.LEFT);
            long sum = 0L; for (UsageModels.NameValue nv : st.models()) sum += nv.value();
            float barX = PAD + 420f, barMaxW = POSTER_WIDTH - 2f * PAD - 420f - 110f; int trackC = ThemeTokens.withAlpha(fg, 18), subBarC = ThemeTokens.withAlpha(acc, 140);
            for (int i = 0; i < mdRows; i++) {
                UsageModels.NameValue nv = st.models().get(i); float ry = y + 50f + i * 64f, pct = sum > 0L ? (float) nv.value() / sum : 0f;
                drawTxt(c, tp, fitText(tp, UsageModels.shortPosterModel(nv.name()), 28f, reg, 400f), PAD, ry + 30f, 28f, reg, fg2, Paint.Align.LEFT);
                p.setColor(trackC); rf.set(barX, ry + 8f, barX + barMaxW, ry + 34f); c.drawRoundRect(rf, 13f, 13f, p);
                p.setColor(i == 0 ? acc : subBarC); rf.set(barX, ry + 8f, barX + Math.max(26f, barMaxW * pct), ry + 34f); c.drawRoundRect(rf, 13f, 13f, p);
                drawTxt(c, tp, pct < 0.01f ? "<1%" : (Math.round(pct * 100f) + "%"), POSTER_WIDTH - PAD, ry + 32f, 28f, bold, fg, Paint.Align.RIGHT);
            }
            y += 90f + mdRows * 64f;
        }
        p.setColor(ThemeTokens.withAlpha(fg, 20)); c.drawRect(PAD, y, POSTER_WIDTH - PAD, y + 2f, p);
        drawTxt(c, tp, NativeTheme.f("{0} 轮回复 · 读了 {1} token", UsageModels.formatGrouped(st.tot().t()), UsageModels.formatCompactCount(st.tot().inTok())), PAD, y + 56f, 24f, reg, fg3, Paint.Align.LEFT);
        drawTxt(c, tp, "hachimia.net", POSTER_WIDTH - PAD, y + 56f, 24f, bold, fg2, Paint.Align.RIGHT);
        ok = true; return bmp;
        } finally { if (!ok) recycleQuiet(bmp); }
    }

    /** 弹出 12 个月切换 + 离屏渲染预览 + 保存 / 分享 GoldenDialog（单线程串行防 OOM + 严格 swap-before-recycle）。 */
    public static FormControlsKit.GoldenDialog showPreviewDialog(Context ctx, NativeTheme theme, CenterPageHost host, UsageModels.UsageData data, String loginEmail, Handler mainHandler, Runnable onDismissed) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, theme, NativeTheme.t("月报"), 540);
        Context appCtx = ctx.getApplicationContext(); TimeZone tz = TimeZone.getDefault(); long nowMs = System.currentTimeMillis();
        Calendar nowCal = UsageModels.localDayStart(nowMs, tz); final int curY = nowCal.get(Calendar.YEAR), curM = nowCal.get(Calendar.MONTH);
        final int[] sel = { curY, curM }; final Bitmap[] activeBmp = { null }; final AtomicBoolean dismissed = new AtomicBoolean(false);
        final AtomicInteger gen = new AtomicInteger(0); final boolean[] exporting = { false }; final TextView[] expBtns = new TextView[2];
        MonthStripView strip = new MonthStripView(ctx, theme); strip.setData(UsageModels.last12Months(data, nowMs, tz), sel[0], sel[1]);
        dlg.body().addView(strip, new LinearLayout.LayoutParams(MP, WC));
        LinearLayout nav = new LinearLayout(ctx); nav.setOrientation(LinearLayout.HORIZONTAL); nav.setGravity(Gravity.CENTER_VERTICAL);
        ImageView prevBtn = makeNavBtn(ctx, theme, "ic_chev_left", NativeTheme.t("上个月")), nextBtn = makeNavBtn(ctx, theme, "ic_chev_right", NativeTheme.t("下个月"));
        TextView monthTv = makeTv(ctx, theme, 15f, true, theme.fg, false, ""); monthTv.setGravity(Gravity.CENTER);
        nav.addView(prevBtn, new LinearLayout.LayoutParams(theme.dp(36), theme.dp(36))); nav.addView(monthTv, new LinearLayout.LayoutParams(0, WC, 1f)); nav.addView(nextBtn, new LinearLayout.LayoutParams(theme.dp(36), theme.dp(36)));
        dlg.body().addView(nav, mlp(MP, WC, 0, theme.dp(8), 0, theme.dp(8)));
        TextView statusTv = makeTv(ctx, theme, 12.5f, false, theme.tokens.fg3Decor, false, NativeTheme.t("加载中…")); statusTv.setGravity(Gravity.CENTER);
        dlg.body().addView(statusTv, new LinearLayout.LayoutParams(MP, WC));
        ImageView previewIv = new ImageView(ctx); previewIv.setAdjustViewBounds(true); previewIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dlg.body().addView(previewIv, mlp(MP, WC, 0, theme.dp(6), 0, 0));
        Runnable renderNow = () -> {
            if (dismissed.get()) return;
            int y = sel[0], m = sel[1]; monthTv.setText(formatMonthTitle(y, m));
            boolean atMax = y > curY || (y == curY && m >= curM); nextBtn.setEnabled(!atMax); nextBtn.setAlpha(atMax ? 0.3f : 1f);
            strip.setSelected(y, m); statusTv.setText(NativeTheme.t("加载中…")); statusTv.setTextColor(theme.tokens.fg3Decor); statusTv.setVisibility(View.VISIBLE);
            int myGen = gen.incrementAndGet();
            try {
                POSTER_IO.execute(() -> {
                    if (dismissed.get() || myGen != gen.get()) return;
                    Bitmap fresh = null;
                    try {
                        fresh = renderPoster(UsageModels.monthStats(data, y, m, System.currentTimeMillis(), tz), theme, readLocalProfile(appCtx, loginEmail));
                        if (dismissed.get() || myGen != gen.get()) { recycleQuiet(fresh); return; }
                        final Bitmap ready = fresh; fresh = null;
                        mainHandler.post(() -> {
                            if (dismissed.get() || myGen != gen.get()) { recycleQuiet(ready); return; }
                            Bitmap old = activeBmp[0]; activeBmp[0] = ready; previewIv.setImageBitmap(ready); if (old != null && old != ready) recycleQuiet(old); statusTv.setVisibility(View.GONE);
                        });
                    } catch (Throwable t) {
                        recycleQuiet(fresh); String err = (t.getMessage() == null || t.getMessage().isEmpty()) ? NativeTheme.t("失败") : t.getMessage();
                        mainHandler.post(() -> { if (!dismissed.get() && myGen == gen.get()) { statusTv.setText("✗ " + err); statusTv.setTextColor(theme.errColor); statusTv.setVisibility(View.VISIBLE); } });
                    }
                });
            } catch (RejectedExecutionException ignored) { /* 渲染队列关闭后跳过渲染 */ }
        };
        Consumer<Boolean> setBusy = busy -> { exporting[0] = busy; for (TextView b : expBtns) if (b != null) { b.setEnabled(!busy); b.setAlpha(busy ? 0.45f : 1f); } };
        strip.setOnPick((y, m) -> { sel[0] = y; sel[1] = m; renderNow.run(); });
        prevBtn.setOnClickListener(v -> { Calendar c = UsageModels.localMonthStart(sel[0], sel[1] - 1, tz); sel[0] = c.get(Calendar.YEAR); sel[1] = c.get(Calendar.MONTH); renderNow.run(); });
        nextBtn.setOnClickListener(v -> { if (sel[0] > curY || (sel[0] == curY && sel[1] >= curM)) return; Calendar c = UsageModels.localMonthStart(sel[0], sel[1] + 1, tz); sel[0] = c.get(Calendar.YEAR); sel[1] = c.get(Calendar.MONTH); renderNow.run(); });
        expBtns[0] = dlg.addFooterButton(NativeTheme.t("分享"), "ghost", () -> { if (exporting[0] || dismissed.get()) return; setBusy.accept(true); exportPoster(appCtx, host, data, theme, loginEmail, sel[0], sel[1], true, dismissed, mainHandler, () -> setBusy.accept(false)); });
        expBtns[1] = dlg.addFooterButton(NativeTheme.t("保存图片"), "primary", () -> { if (exporting[0] || dismissed.get()) return; setBusy.accept(true); exportPoster(appCtx, host, data, theme, loginEmail, sel[0], sel[1], false, dismissed, mainHandler, () -> setBusy.accept(false)); });
        dlg.setOnDismiss(() -> { dismissed.set(true); gen.incrementAndGet(); Bitmap old = activeBmp[0]; activeBmp[0] = null; previewIv.setImageDrawable(null); recycleQuiet(old); if (onDismissed != null) onDismissed.run(); });
        renderNow.run(); return dlg;
    }

    /** 弹出「管理统计数据」GoldenDialog（记录开关 + 重补 + 清除本月 + 清空全部）。 */
    public static FormControlsKit.GoldenDialog showManageDialog(Context ctx, NativeTheme theme, UsageModels.UsageData data, int curY, int curM, ManageCallbacks cb) {
        FormControlsKit.GoldenDialog dlg = new FormControlsKit.GoldenDialog(ctx, theme, NativeTheme.t("管理统计数据"), 460);
        FormControlsKit.ToggleSwitch sw = new FormControlsKit.ToggleSwitch(ctx, theme);
        sw.setChecked(data != null && !data.off()); sw.setEnabled(data != null);
        sw.setOnCheckedChange(want -> { sw.setEnabled(false); cb.onToggleRecording(want, ok -> { if (!ok) sw.setChecked(!want, false); sw.setEnabled(true); }); });
        dlg.body().addView(new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t("记录使用统计"), buildStatsNote(data), sw));
        LinearLayout acts = new LinearLayout(ctx); acts.setOrientation(LinearLayout.VERTICAL); String monthTitle = formatMonthTitle(curY, curM);
        acts.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("从历史会话重新补算"), "ghost", false, () -> {
            dlg.dismiss(); String since = data != null && data.sinceMs() > 0L ? DateFormat.getDateInstance(DateFormat.MEDIUM, appLocale()).format(new Date(data.sinceMs())) : "";
            cb.onShowDialog(buildConfirm(ctx, theme, NativeTheme.t("从历史会话重新补算"), NativeTheme.f("按现存的会话记录重新补算 {0} 之前的统计？删掉的会话补不回来，那部分会变少。", since), NativeTheme.t("确定"), "primary", cb::onReimport));
        }), new LinearLayout.LayoutParams(MP, WC));
        acts.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("清除这个月"), "danger", false, () -> {
            dlg.dismiss(); cb.onShowDialog(buildConfirm(ctx, theme, NativeTheme.t("清除这个月"), NativeTheme.f("清除 {0} 的统计？", monthTitle), NativeTheme.t("清空"), "danger", () -> cb.onClearMonth(curY, curM, monthTitle)));
        }), mlp(MP, WC, 0, theme.dp(8), 0, 0));
        acts.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("清空全部"), "danger", false, () -> {
            dlg.dismiss(); cb.onShowDialog(buildConfirm(ctx, theme, NativeTheme.t("清空全部"), NativeTheme.t("清空全部使用统计？之后从现在重新开始记。"), NativeTheme.t("清空"), "danger", cb::onClearAll));
        }), mlp(MP, WC, 0, theme.dp(8), 0, 0));
        dlg.body().addView(acts, mlp(MP, WC, 0, theme.dp(10), 0, 0)); return dlg;
    }

    /** 绑定「额度与消费」卡片内容（当前接口进度条/账本 + 可折叠其他接口明细）。 */
    public static void bindAccountCard(Context ctx, NativeTheme t, NativeUsageClient.AccountOverview ov, UsageModels.QuotaLimits cachedLimits, TextView acctNameTv, LinearLayout curBox, LinearLayout othersBox, Set<String> expandedOthers) {
        curBox.removeAllViews(); othersBox.removeAllViews();
        if (ov == null || ov.activeProvider() == null) { acctNameTv.setText(""); curBox.addView(makeTv(ctx, t, 12.5f, false, t.tokens.fg3Decor, false, NativeTheme.t("读取中…"))); return; }
        boolean en = !NativeHostBridge.lang().startsWith("zh"); NativeUsageClient.ProviderEntry act = ov.activeProvider();
        acctNameTv.setText(act.localizedLabel(en));
        if (act.login()) {
            if (cachedLimits != null && cachedLimits.hasAnyWindow()) addQuotaViews(ctx, t, curBox, cachedLimits);
            else if (ov.activeBilling() != null) {
                addBillingViews(ctx, t, curBox, ov.activeBilling());
                if ("antigravity".equals(act.id()) || "antigravity-enterprise".equals(act.id())) curBox.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, NativeTheme.t("正在同步 Google Antigravity 订阅额度，此处先显示本机 token 用量（点右上角「刷新」可立即查询）。")));
            } else curBox.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, NativeTheme.t("按 Google Antigravity 账户订阅档位使用，本机 Token 统计见「用量」页")));
        } else if (ov.activeBilling() != null) addBillingViews(ctx, t, curBox, ov.activeBilling());
        else curBox.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, NativeTheme.t("查不到这个接口的额度")));
        if (!ov.others().isEmpty()) {
            othersBox.addView(makeTv(ctx, t, 12f, true, t.fgSub, false, NativeTheme.t("其他接口")), mlp(MP, WC, 0, t.dp(12), 0, t.dp(4)));
            for (NativeUsageClient.OtherProviderState o : ov.others()) addOtherProviderRow(ctx, t, othersBox, o, en, expandedOthers);
        }
    }

    private static void addOtherProviderRow(Context ctx, NativeTheme t, LinearLayout parent, NativeUsageClient.OtherProviderState o, boolean en, Set<String> expanded) {
        String pid = o.provider().id(); boolean open = expanded.contains(pid);
        View div = new View(ctx); div.setBackgroundColor(t.divider); parent.addView(div, new LinearLayout.LayoutParams(MP, t.borderPx(1f)));
        LinearLayout head = new LinearLayout(ctx); head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, t.dp(8), 0, t.dp(8)); head.setClickable(true); head.setFocusable(true);
        String brief = o.provider().login() ? (o.loginStatus() != null && o.loginStatus().limits() != null ? quotaBriefText(o.loginStatus().limits()) : NativeTheme.t("发一条消息后显示"))
            : (o.billing() != null ? NativeTheme.f("今日 {0} tokens", UsageModels.formatCompactCount(o.billing().todayTotal())) : "—");
        ImageView chev = new ImageView(ctx); chev.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ThemeIcons.applyTo(chev, open ? "ic_chev_up" : "ic_chev_down", t.tokens.fg3Decor);
        head.addView(makeTv(ctx, t, 13.5f, false, t.fg, false, o.provider().localizedLabel(en)), new LinearLayout.LayoutParams(0, WC, 1f));
        head.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, brief), mlp(WC, WC, t.dp(6), 0, t.dp(6), 0));
        head.addView(chev, new LinearLayout.LayoutParams(t.dp(16), t.dp(16)));
        LinearLayout det = new LinearLayout(ctx); det.setOrientation(LinearLayout.VERTICAL); det.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) fillOtherDetail(ctx, t, det, o);
        head.setOnClickListener(v -> {
            if (expanded.contains(pid)) expanded.remove(pid); else expanded.add(pid);
            boolean on = expanded.contains(pid); det.setVisibility(on ? View.VISIBLE : View.GONE);
            ThemeIcons.applyTo(chev, on ? "ic_chev_up" : "ic_chev_down", t.tokens.fg3Decor); if (on && det.getChildCount() == 0) fillOtherDetail(ctx, t, det, o);
        });
        parent.addView(head, new LinearLayout.LayoutParams(MP, WC)); parent.addView(det, new LinearLayout.LayoutParams(MP, WC));
    }

    private static void fillOtherDetail(Context ctx, NativeTheme t, LinearLayout det, NativeUsageClient.OtherProviderState o) {
        det.removeAllViews(); det.setPadding(0, 0, 0, t.dp(8));
        if (o.provider().login() && o.loginStatus() != null && o.loginStatus().limits() != null) addQuotaViews(ctx, t, det, o.loginStatus().limits());
        else if (o.billing() != null) addBillingViews(ctx, t, det, o.billing());
    }

    private static void addQuotaViews(Context ctx, NativeTheme t, LinearLayout box, UsageModels.QuotaLimits l) {
        for (UsageModels.LabeledWindow lw : l.windows(System.currentTimeMillis() / 1000L)) {
            UsageModels.QuotaWindow w = lw.window(); int pct = w.usedPercentRounded(), barCol = pct >= 90 ? t.errColor : (pct >= 70 ? t.warnColor : t.okColor);
            LinearLayout row = new LinearLayout(ctx); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            String baseLbl = "5h".equals(lw.windowKind()) ? NativeTheme.t("5 小时") : ("wk-model".equals(lw.windowKind()) ? NativeTheme.f("每周 · {0}", lw.modelSuffix()) : NativeTheme.t("每周"));
            UsageChartsView.ThinBarView bar = new UsageChartsView.ThinBarView(ctx); bar.configure(w.barPercentClamped() / 100f, t.divider, barCol, t.dpF(t.tokens.rules.cornerOrZeroDp(3f)));
            row.addView(makeTv(ctx, t, 12.5f, false, t.fg, false, lw.groupPrefix().isEmpty() ? baseLbl : (lw.groupPrefix() + " · " + baseLbl)), mlp(WC, WC, 0, 0, t.dp(8), 0));
            row.addView(bar, new LinearLayout.LayoutParams(0, t.dp(6), 1f));
            row.addView(makeTv(ctx, t, 12f, false, pct >= 90 ? t.errColor : t.fg, true, NativeTheme.f("已用 {0}%", pct)), mlp(WC, WC, t.dp(8), 0, 0, 0));
            box.addView(row, mlp(MP, WC, 0, t.dp(4), 0, 0));
            if (w.resetsAtSec() > 0L) box.addView(makeTv(ctx, t, 11.5f, false, t.tokens.fg3Decor, false, NativeTheme.f("{0} 重置", formatResetTime(w.resetsAtSec(), false))), mlp(MP, WC, 0, t.dp(1), 0, t.dp(2)));
        }
        if (l.credits() >= 0) box.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, NativeTheme.f("AI Credits 剩余：{0}", l.credits())), mlp(MP, WC, 0, t.dp(4), 0, 0));
        if (l.stale()) box.addView(makeTv(ctx, t, 12f, false, t.warnColor, false, NativeTheme.t("订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）")), mlp(MP, WC, 0, t.dp(4), 0, 0));
        long agoMin = l.atMs() > 0L ? Math.max(0L, Math.round((System.currentTimeMillis() - l.atMs()) / 60_000.0)) : 0L;
        box.addView(makeTv(ctx, t, 11.5f, false, t.tokens.fg3Decor, false, agoMin < 1L ? NativeTheme.t("额度刚刚更新") : NativeTheme.f("额度更新于 {0} 分钟前（每轮对话后刷新）", agoMin)), mlp(MP, WC, 0, t.dp(4), 0, 0));
    }

    private static void addBillingViews(Context ctx, NativeTheme t, LinearLayout box, UsageModels.BillingInfo b) {
        String td = b.hasTok() ? NativeTheme.f("输入 {0} · 输出 {1} · 缓存 {2}", UsageModels.formatCompactCount(b.todayIn()), UsageModels.formatCompactCount(b.todayOut()), UsageModels.formatCompactCount(b.todayCache())) : "—";
        String all = b.hasAnyData() ? NativeTheme.f("输入 {0} · 输出 {1} · 缓存 {2}", UsageModels.formatCompactCount(b.totalIn()), UsageModels.formatCompactCount(b.totalOut()), UsageModels.formatCompactCount(b.totalCache())) : "—";
        box.addView(makeKvRow(ctx, t, NativeTheme.t("今日 token"), td)); box.addView(makeKvRow(ctx, t, NativeTheme.t("累计 token"), all));
        if (!b.hasTok()) box.addView(makeTv(ctx, t, 12f, false, t.tokens.fg3Decor, false, NativeTheme.t("用这个接口跑完一轮后开始记录")), mlp(MP, WC, 0, t.dp(4), 0, 0));
    }

    public static String formatResetTime(long sec, boolean weekly) {
        Date d = new Date(sec * 1000L); Calendar a = Calendar.getInstance(), n = Calendar.getInstance(); a.setTime(d); Locale loc = appLocale();
        if (weekly) return new SimpleDateFormat("EEE HH:mm", loc).format(d);
        return new SimpleDateFormat(a.get(Calendar.YEAR) == n.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR) ? "HH:mm" : "M/d HH:mm", loc).format(d);
    }

    private static String quotaBriefText(UsageModels.QuotaLimits l) {
        List<UsageModels.LabeledWindow> ws = l.windows(System.currentTimeMillis() / 1000L); if (ws.isEmpty()) return "";
        List<String> ps = new ArrayList<>();
        for (int i = 0; i < Math.min(2, ws.size()); i++) ps.add(("5h".equals(ws.get(i).windowKind()) ? NativeTheme.t("5 小时已用") : NativeTheme.t("每周已用")) + " " + ws.get(i).window().usedPercentRounded() + "%");
        if (l.stale()) ps.add(NativeTheme.t("缓存"));
        return String.join(" · ", ps);
    }

    private static FormControlsKit.GoldenDialog buildConfirm(Context ctx, NativeTheme t, String title, String msg, String okLbl, String variant, Runnable onOk) {
        FormControlsKit.GoldenDialog d = new FormControlsKit.GoldenDialog(ctx, t, title, 420);
        TextView tv = makeTv(ctx, t, 14f, false, t.fgSub, false, msg); tv.setLineSpacing(t.dpF(3f), 1f);
        d.body().addView(tv, new LinearLayout.LayoutParams(MP, WC)); d.addFooterButton(NativeTheme.t("取消"), "ghost", d::dismiss);
        d.addFooterButton(okLbl, variant, () -> { d.dismiss(); onOk.run(); }); return d;
    }

    private static void exportPoster(Context appCtx, CenterPageHost host, UsageModels.UsageData data, NativeTheme theme, String loginEmail, int year, int month0, boolean share, AtomicBoolean dismissed, Handler mainHandler, Runnable onDone) {
        if (host == null || data == null || dismissed.get()) { onDone.run(); return; }
        String fileName = String.format(Locale.ROOT, "hachimia-usage-%04d-%02d.png", year, month0 + 1);
        try {
            POSTER_IO.execute(() -> {
                Bitmap bmp = null;
                try {
                    if (dismissed.get()) { mainHandler.post(onDone); return; }
                    bmp = renderPoster(UsageModels.monthStats(data, year, month0, System.currentTimeMillis(), TimeZone.getDefault()), theme, readLocalProfile(appCtx, loginEmail));
                    if (dismissed.get()) { mainHandler.post(onDone); return; }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(128 * 1024);
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)) throw new IllegalStateException(NativeTheme.t(share ? "分享失败" : "保存失败"));
                    recycleQuiet(bmp); bmp = null; byte[] png = bos.toByteArray();
                    if (share) {
                        NativeUsageClient.ExportFileResult up = NativeUsageClient.uploadUsageCardPng(appCtx, fileName, png);
                        mainHandler.post(() -> { onDone.run(); if (dismissed.get()) return; if (up.ok()) host.shareGatewayFile(up.file(), "image/png"); else host.toast(up.error().isEmpty() ? NativeTheme.t("分享失败") : up.error()); });
                    } else {
                        NativeUsageClient.uploadUsageCardPng(appCtx, fileName, png);
                        mainHandler.post(() -> { onDone.run(); if (!dismissed.get()) host.saveAsBytes(png, fileName, "image/png"); });
                    }
                } catch (Throwable t) {
                    String err = (t.getMessage() == null || t.getMessage().isEmpty()) ? NativeTheme.t(share ? "分享失败" : "保存失败") : t.getMessage();
                    mainHandler.post(() -> { onDone.run(); if (!dismissed.get()) host.toast(err); });
                } finally { recycleQuiet(bmp); }
            });
        } catch (RejectedExecutionException ignored) { /* 导出队列关闭时恢复按钮状态 */ onDone.run(); }
    }

    private static String buildStatsNote(UsageModels.UsageData d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder(d.off() ? NativeTheme.t("已暂停记录。") : NativeTheme.f("从 {0} 起实时记录。", DateFormat.getDateInstance(DateFormat.MEDIUM, appLocale()).format(new Date(d.sinceMs()))));
        if (d.hasImported()) sb.append(' ').append(NativeTheme.t("更早的部分是从历史会话补算的（删掉的会话补不回来）。"));
        return sb.append(' ').append(NativeTheme.t("只记次数和用量，不记对话内容；数据只存在本机。")).toString();
    }

    private static void drawProfileBadge(Canvas c, Paint p, Paint tp, LocalProfile who, float y, int acc, int fg, int on, Typeface bold) {
        float r0 = 34f, cx = POSTER_WIDTH - PAD - r0, cy = y - 11f; Bitmap av = decodeLocalAvatar(who.avatarDataUri());
        try {
            c.save(); Path clip = new Path(); clip.addCircle(cx, cy, r0, Path.Direction.CW);
            if (av != null) { c.clipPath(clip); int s = Math.min(av.getWidth(), av.getHeight()), sx = (av.getWidth() - s) / 2, sy = (av.getHeight() - s) / 2; c.drawBitmap(av, new Rect(sx, sy, sx + s, sy + s), new RectF(cx - r0, cy - r0, cx + r0, cy + r0), p); }
            else { p.setStyle(Paint.Style.FILL); p.setColor(acc); c.drawCircle(cx, cy, r0, p); String tr = who.name().trim(); drawTxt(c, tp, (tr.isEmpty() ? "C" : tr.substring(0, 1)).toUpperCase(Locale.ROOT), cx, cy + 12f, 32f, bold, on, Paint.Align.CENTER); }
            c.restore();
        } finally { recycleQuiet(av); }
        drawTxt(c, tp, fitText(tp, who.name(), 30f, bold, 360f), cx - r0 - 18f, y, 30f, bold, fg, Paint.Align.RIGHT);
    }

    private static Bitmap decodeLocalAvatar(String dataUri) {
        if (dataUri == null || !dataUri.startsWith("data:image/")) return null;
        int idx = dataUri.indexOf(";base64,"); if (idx < 0 || dataUri.length() > MAX_AVATAR_BYTES * 2) return null;
        try {
            byte[] raw = Base64.getDecoder().decode(dataUri.substring(idx + 8));
            if (raw.length == 0 || raw.length > MAX_AVATAR_BYTES) return null;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0 || o.outWidth > 8192 || o.outHeight > 8192 || (long) o.outWidth * o.outHeight > 16_000_000L) return null;
            int sample = 1; while ((o.outWidth / sample) > MAX_AVATAR_PX * 2 || (o.outHeight / sample) > MAX_AVATAR_PX * 2) sample <<= 1;
            BitmapFactory.Options dec = new BitmapFactory.Options(); dec.inSampleSize = sample; return BitmapFactory.decodeByteArray(raw, 0, raw.length, dec);
        } catch (Throwable ignored) { /* 非法或超大头像回退首字母徽章 */ return null; }
    }

    static Locale appLocale() { String l = NativeHostBridge.lang(); return (l == null || l.isEmpty()) ? Locale.getDefault() : Locale.forLanguageTag(l); }
    public static String formatMonthTitle(int y, int m) { Calendar c = Calendar.getInstance(); c.clear(); c.set(y, m, 1); Locale loc = appLocale(); return new SimpleDateFormat("zh".equals(loc.getLanguage()) ? "yyyy年M月" : "MMMM yyyy", loc).format(c.getTime()); }
    private static String formatShortDay(int y, int m, int d) { Calendar c = Calendar.getInstance(); c.clear(); c.set(y, m, d); Locale loc = appLocale(); return new SimpleDateFormat("zh".equals(loc.getLanguage()) ? "M月d日" : "MMM d", loc).format(c.getTime()); }
    private static String[] narrowWeekdaysMonFirst() { String[] out = new String[7]; Calendar c = Calendar.getInstance(); c.clear(); c.set(2024, Calendar.JANUARY, 1); SimpleDateFormat f = new SimpleDateFormat("EEEEE", appLocale()); for (int i = 0; i < 7; i++) { out[i] = f.format(c.getTime()); c.add(Calendar.DAY_OF_MONTH, 1); } return out; }
    private static void recycleQuiet(Bitmap b) { if (b != null && !b.isRecycled()) b.recycle(); }
    private static void drawTxt(Canvas c, Paint tp, String s, float x, float y, float px, Typeface tf, int col, Paint.Align align) { tp.setTypeface(tf); tp.setTextSize(px); tp.setColor(col); tp.setTextAlign(align); c.drawText(s, x, y, tp); }
    private static String fitText(Paint tp, String s, float px, Typeface tf, float maxW) { if (s == null) return ""; tp.setTypeface(tf); tp.setTextSize(px); String out = s; while (tp.measureText(out) > maxW && out.length() > 2) out = out.substring(0, out.length() - 2) + "…"; return out; }
    private static ImageView makeNavBtn(Context ctx, NativeTheme t, String icon, String desc) { ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); iv.setContentDescription(desc); iv.setClickable(true); iv.setFocusable(true); iv.setStateListAnimator(null); int pad = t.dp(8); iv.setPadding(pad, pad, pad, pad); ThemeIcons.applyTo(iv, icon, t.fgSub); return iv; }
    private static LinearLayout makeKvRow(Context ctx, NativeTheme t, String k, String v) { LinearLayout r = new LinearLayout(ctx); r.setOrientation(LinearLayout.HORIZONTAL); r.setPadding(0, t.dp(3), 0, t.dp(3)); r.addView(makeTv(ctx, t, 12.5f, false, t.fgSub, false, k), mlp(WC, WC, 0, 0, t.dp(10), 0)); TextView vv = makeTv(ctx, t, 12.5f, false, t.fg, true, v); vv.setGravity(Gravity.END); r.addView(vv, new LinearLayout.LayoutParams(0, WC, 1f)); return r; }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono, String text) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(mono ? t.monoTypeface : (bold ? t.uiBoldTypeface : t.uiTypeface)); if (mono) tv.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); tv.setTextColor(col); tv.setText(text); return tv; }
    private static LinearLayout.LayoutParams mlp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }

    /** 近 12 个月缩略柱条（零 onDraw 分配，点击切月）。 */
    private static final class MonthStripView extends View {
        interface Picker { void onPick(int year, int month0); }
        private final Paint barP = new Paint(Paint.ANTI_ALIAS_FLAG), txtP = new Paint(Paint.ANTI_ALIAS_FLAG); private final RectF rf = new RectF();
        private final int[] years = new int[12], months = new int[12]; private final long[] counts = new long[12]; private final String[] labels = new String[12];
        private NativeTheme theme; private int count, selY, selM; private long maxN = 1L; private Picker picker;
        MonthStripView(Context ctx, NativeTheme t) { super(ctx); theme = t; barP.setStyle(Paint.Style.FILL); txtP.setTextAlign(Paint.Align.CENTER); txtP.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, t.uiSp(10f), getResources().getDisplayMetrics())); }
        void setOnPick(Picker p) { picker = p; } void setSelected(int y, int m) { selY = y; selM = m; invalidate(); }
        void setData(List<UsageModels.MonthBar> bars, int y, int m) { selY = y; selM = m; count = bars == null ? 0 : Math.min(12, bars.size()); maxN = 1L; for (int i = 0; i < count; i++) { UsageModels.MonthBar b = bars.get(i); years[i] = b.year(); months[i] = b.month0(); counts[i] = b.msgs(); labels[i] = String.valueOf(b.month0() + 1); if (b.msgs() > maxN) maxN = b.msgs(); } invalidate(); }
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(resolveSize(getSuggestedMinimumWidth(), ws), resolveSize(theme.dp(68), hs)); }
        @Override public boolean onTouchEvent(MotionEvent ev) { if (count <= 0 || picker == null) return false; if (ev.getActionMasked() == MotionEvent.ACTION_UP) { float w = getWidth(); if (w > 0f) { int idx = Math.max(0, Math.min(count - 1, (int) (ev.getX() / (w / count)))); picker.onPick(years[idx], months[idx]); } performClick(); return true; } return ev.getActionMasked() == MotionEvent.ACTION_DOWN; }
        @Override public boolean performClick() { return super.performClick(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = theme.density; if (w <= 0f || h <= 0f || count <= 0) return;
            float slot = w / count, bw = Math.max(4f * d, slot * 0.65f), barBot = h - 16f * d, maxH = Math.max(8f * d, barBot - 6f * d), cr = theme.dpF(theme.tokens.rules.cornerOrZeroDp(3f));
            int dimAcc = ThemeTokens.withAlpha(theme.accent, 0x59);
            for (int i = 0; i < count; i++) {
                boolean on = years[i] == selY && months[i] == selM; float bh = maxH * Math.max(counts[i] > 0L ? 0.08f : 0.03f, (float) counts[i] / maxN), bx = i * slot + (slot - bw) * 0.5f;
                barP.setColor(on ? theme.accent : dimAcc); rf.set(bx, barBot - bh, bx + bw, barBot); c.drawRoundRect(rf, cr, cr, barP);
                txtP.setTypeface(on ? theme.uiBoldTypeface : theme.uiTypeface); txtP.setColor(on ? theme.fg : theme.tokens.fg3Decor); c.drawText(labels[i], i * slot + slot * 0.5f, h - 3f * d, txtP);
            }
        }
    }
}
