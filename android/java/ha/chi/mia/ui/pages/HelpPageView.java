package ha.chi.mia.ui.pages;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.HelpDocModel;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.NativeMarkdownListHelper;
import ha.chi.mia.ui.widgets.PageShellKit;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/** 原生「帮助」中栏整页（CenterPageView，对齐 15-pages.js：响应式 TOC、scroll-spy、步骤卡、图例、已知问题、交流群）。 */
public final class HelpPageView extends FrameLayout implements CenterPageView {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private record SectionSlot(String id, String slug, String title, String searchText, View view, View divider) {}
    private record WideTocRow(String id, View row, View bar, TextView label) {}

    private final CenterPageHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, "hachimia-help-io"); th.setDaemon(true); return th; });
    private final AtomicInteger loadGen = new AtomicInteger();

    private final LinearLayout topBar, bodyRow, wideTocCol, contentCol, statusBox, leadBox;
    private final FormControlsKit.SearchBox searchBox;
    private final PageShellKit.SubnavStrip narrowToc;
    private final View topDivider;
    private final ScrollView wideTocScroll, contentScroll;
    private final PageShellKit.EmptyState emptyState;
    private final List<SectionSlot> sectionSlots = new ArrayList<>(), spyVisibleBuf = new ArrayList<>(16);
    private final List<WideTocRow> wideTocRows = new ArrayList<>();
    private int[] spyTopsBuf = new int[0];

    private NativeTheme theme;
    private HelpDocModel.HelpDoc currentDoc;
    private String loadedDocLang = "", loadedUiLang = "", activeSectionId = "", tocPinId = "", query = "", pendingAnchor = "", pendingJumpId = "";
    private int insetL, insetT, insetR, insetB, pendingRestoreY = -1;
    private boolean visible, wideMode, qrVisible, qrLoading, pendingJumpSmooth, layoutHooked;
    private volatile boolean destroyed;
    private ImageView qqQrImage; private TextView qqQrBtn; private Bitmap qqQrBitmap;

    private final OnLayoutChangeListener postLayoutHook = new OnLayoutChangeListener() {
        @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            contentCol.removeOnLayoutChangeListener(this); layoutHooked = false; if (destroyed) return;
            if (!pendingJumpId.isEmpty()) { String id = pendingJumpId; boolean sm = pendingJumpSmooth; pendingJumpId = ""; pendingRestoreY = -1; performScrollToSlot(id, sm); }
            else if (pendingRestoreY >= 0) { int y = pendingRestoreY; pendingRestoreY = -1; contentScroll.scrollTo(0, y); }
            updateScrollSpy();
        }
    };

    private final class SpyScrollView extends ScrollView {
        SpyScrollView(Context ctx) { super(ctx); }
        private void clearPinIfTouch(MotionEvent ev) { int a = ev.getActionMasked(); if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) tocPinId = ""; }
        @Override public boolean onInterceptTouchEvent(MotionEvent ev) { clearPinIfTouch(ev); return super.onInterceptTouchEvent(ev); }
        @Override public boolean onTouchEvent(MotionEvent ev) { clearPinIfTouch(ev); return super.onTouchEvent(ev); }
    }

    public HelpPageView(Context ctx, NativeTheme initialTheme, CenterPageHost host) {
        super(ctx);
        this.host = host; this.theme = initialTheme != null ? initialTheme : NativeTheme.defaultTheme(ctx);
        setClipChildren(false); setClipToPadding(false);
        LinearLayout rootCol = box(ctx, LinearLayout.VERTICAL); addView(rootCol, new LayoutParams(MP, MP));
        topBar = box(ctx, LinearLayout.VERTICAL);
        searchBox = new FormControlsKit.SearchBox(ctx, theme, NativeTheme.t("搜帮助…"));
        searchBox.setOnTextChanged(q -> { query = q == null ? "" : q.trim(); applyFilter(); });
        topBar.addView(searchBox, lp(MP, theme.dp(40)));
        narrowToc = new PageShellKit.SubnavStrip(ctx, theme); narrowToc.setVisibility(GONE); narrowToc.setOnSelect(id -> scrollToSection(id, true));
        topBar.addView(narrowToc, lp(MP, WC)); rootCol.addView(topBar, lp(MP, WC));
        topDivider = new View(ctx); rootCol.addView(topDivider, lp(MP, theme.borderPx(1f)));
        bodyRow = box(ctx, LinearLayout.HORIZONTAL); rootCol.addView(bodyRow, new LinearLayout.LayoutParams(MP, 0, 1f));
        wideTocScroll = new ScrollView(ctx); wideTocScroll.setOverScrollMode(OVER_SCROLL_NEVER); wideTocScroll.setVerticalScrollBarEnabled(false); wideTocScroll.setVisibility(GONE);
        wideTocCol = box(ctx, LinearLayout.VERTICAL); wideTocScroll.addView(wideTocCol, new LayoutParams(MP, WC));
        bodyRow.addView(wideTocScroll, lp(theme.dp(184), MP));
        contentScroll = new SpyScrollView(ctx); contentScroll.setOverScrollMode(OVER_SCROLL_NEVER); contentScroll.setClipToPadding(false);
        contentScroll.setOnScrollChangeListener((v, sx, sy, osx, osy) -> updateScrollSpy());
        contentCol = box(ctx, LinearLayout.VERTICAL); contentScroll.addView(contentCol, new LayoutParams(MP, WC));
        bodyRow.addView(contentScroll, new LinearLayout.LayoutParams(0, MP, 1f));
        statusBox = box(ctx, LinearLayout.VERTICAL); statusBox.setVisibility(GONE); contentCol.addView(statusBox, lp(MP, WC));
        emptyState = new PageShellKit.EmptyState(ctx, theme, "ic_search", NativeTheme.t("没有匹配项"), "");
        emptyState.setVisibility(GONE); contentCol.addView(emptyState, lp(MP, WC));
        leadBox = box(ctx, LinearLayout.VERTICAL); leadBox.setVisibility(GONE); contentCol.addView(leadBox, lp(MP, WC));
        applyTheme(theme);
    }

    @Override public String pageId() { return "help"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(String sub) {
        if (destroyed) return;
        visible = true; if (host != null && visible) host.setPageHeader("help", NativeTheme.t("帮助"), "");
        if (sub != null && !sub.isBlank()) pendingAnchor = sub.trim();
        ensureLoaded(false);
        if (currentDoc != null && !pendingAnchor.isEmpty()) { String a = pendingAnchor; pendingAnchor = ""; scrollToSection(a, false); }
    }
    @Override public void onLeave() { visible = false; loadGen.incrementAndGet(); }
    @Override public void onLanguageChanged() {
        if (destroyed) return;
        searchBox.setHint(NativeTheme.t("搜帮助…")); emptyState.setContent("ic_search", NativeTheme.t("没有匹配项"), "");
        if (host != null && visible) host.setPageHeader("help", NativeTheme.t("帮助"), "");
        if (visible) ensureLoaded(true); else { loadedDocLang = ""; loadedUiLang = ""; }
    }
    @Override public void setInsets(int left, int top, int right, int bottom) {
        insetL = Math.max(0, left); insetT = Math.max(0, top); insetR = Math.max(0, right); insetB = Math.max(0, bottom);
        if (!destroyed) updateWideAndMetrics(getWidth());
    }
    @Override public void applyTheme(NativeTheme t) {
        if (destroyed || t == null) return;
        theme = t; int pageBg = SkinPageMetrics.pageBgColor(t.tokens, t.dark);
        setBackgroundColor(pageBg); topBar.setBackgroundColor(pageBg); topDivider.setBackgroundColor(t.divider);
        ViewGroup.LayoutParams dlp = topDivider.getLayoutParams(); if (dlp != null) dlp.height = t.borderPx(1f);
        searchBox.applyTheme(t); narrowToc.applyTheme(t); emptyState.applyTheme(t); syncLayoutMetrics(); rerenderPreservingScroll();
    }
    @Override public void destroy() {
        destroyed = true; visible = false; loadGen.incrementAndGet(); mainHandler.removeCallbacksAndMessages(null);
        if (layoutHooked) { contentCol.removeOnLayoutChangeListener(postLayoutHook); layoutHooked = false; }
        ioExec.shutdownNow(); if (qqQrImage != null) { qqQrImage.setImageDrawable(null); qqQrImage = null; }
        qqQrBtn = null; Bitmap prev = qqQrBitmap; qqQrBitmap = null; if (prev != null && !prev.isRecycled()) prev.recycle();
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { super.onSizeChanged(w, h, oldw, oldh); if (!destroyed && w > 0) updateWideAndMetrics(w); }
    private void updateWideAndMetrics(int w) {
        boolean changed = false;
        if (w > 0) { boolean nextWide = (w - insetL - insetR) >= theme.dp(SkinPageMetrics.PAGE_MAX_W_NARROW_DP); changed = nextWide != wideMode; wideMode = nextWide; }
        syncLayoutMetrics(); syncTocVisibility(); if (changed) rerenderPreservingScroll();
    }
    private void rerenderPreservingScroll() { if (!destroyed && currentDoc != null) { pendingRestoreY = contentScroll.getScrollY(); renderDocument(currentDoc); } }
    private void syncLayoutMetrics() {
        int usableW = Math.max(0, getWidth() - insetL - insetR), maxW = theme.dp(SkinPageMetrics.PAGE_MAX_W_WIDE_DP), baseH = theme.dp(16);
        int side = usableW > maxW + baseH * 2 ? (usableW - maxW) / 2 : baseH;
        LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) searchBox.getLayoutParams();
        slp.setMargins(insetL + side, insetT + theme.dp(10), insetR + side, theme.dp(wideMode ? 10 : 4)); searchBox.setLayoutParams(slp);
        bodyRow.setPadding(insetL + (wideMode ? side : 0), 0, insetR + (wideMode ? side : 0), 0);
        wideTocCol.setPadding(0, theme.dp(SkinPageMetrics.G3_DP), theme.dp(16), theme.dp(SkinPageMetrics.G5_DP) + insetB);
        int cPadH = wideMode ? theme.dp(8) : side; contentCol.setPadding(cPadH, theme.dp(SkinPageMetrics.G3_DP), cPadH, theme.dp(SkinPageMetrics.G5_DP) + insetB);
    }
    private void ensureLoaded(boolean force) {
        if (destroyed) return;
        String uiLang = NativeHostBridge.lang(), docLang = HelpDocModel.pickDocLang(uiLang);
        if (!force && currentDoc != null && docLang.equals(loadedDocLang) && uiLang.equals(loadedUiLang)) return;
        if (currentDoc != null && docLang.equals(loadedDocLang)) { loadedUiLang = uiLang; renderDocument(currentDoc); return; }
        int gen = loadGen.incrementAndGet(); if (currentDoc == null) showStatus(null);
        final Context appCtx = getContext().getApplicationContext(); String assetPath = HelpDocModel.helpAssetPath(uiLang);
        try {
            ioExec.execute(() -> {
                try {
                    HelpDocModel.HelpDoc doc = HelpDocModel.parse(readAssetUtf8(appCtx, assetPath), docLang);
                    mainHandler.post(() -> {
                        if (destroyed || gen != loadGen.get()) return;
                        currentDoc = doc; loadedDocLang = docLang; loadedUiLang = uiLang; renderDocument(doc);
                        if (!pendingAnchor.isEmpty()) { String a = pendingAnchor; pendingAnchor = ""; scrollToSection(a, false); }
                    });
                } catch (Exception e) {
                    String msg = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
                    mainHandler.post(() -> { if (!destroyed && gen == loadGen.get()) showStatus(msg); });
                }
            });
        } catch (RejectedExecutionException ignored) { /* 视图已销毁或线程池已关闭 */ }
    }
    private void showStatus(String errMsg) {
        statusBox.removeAllViews();
        if (errMsg == null) { TextView tv = makeTv(14f, false, theme.fgMuted, NativeTheme.t("加载中…")); tv.setPadding(0, theme.dp(16), 0, theme.dp(16)); statusBox.addView(tv, lp(MP, WC)); }
        else { PageShellKit.BannerView b = new PageShellKit.BannerView(getContext(), theme, "err", NativeTheme.f("帮助加载失败：{0}", errMsg)); b.setAction(NativeTheme.t("重试"), () -> ensureLoaded(true)); statusBox.addView(b, llp(MP, WC, 0, theme.dp(8), 0, theme.dp(8))); }
        statusBox.setVisibility(VISIBLE);
    }

    private void renderDocument(HelpDocModel.HelpDoc doc) {
        statusBox.setVisibility(GONE); if (qqQrImage != null) { qqQrImage.setImageDrawable(null); qqQrImage = null; } qqQrBtn = null;
        for (SectionSlot s : sectionSlots) { if (s.divider() != null) contentCol.removeView(s.divider()); contentCol.removeView(s.view()); }
        sectionSlots.clear(); leadBox.removeAllViews(); Context ctx = getContext();
        if (!doc.introMarkdown().isEmpty()) { NativeMarkdownListHelper.renderInto(ctx, theme, leadBox, doc.introMarkdown(), this::handleLink); leadBox.setVisibility(VISIBLE); }
        else leadBox.setVisibility(GONE);
        for (int i = 0; i < doc.sections().size(); i++) {
            HelpDocModel.HelpSection sec = doc.sections().get(i); View div = i > 0 ? makeDivider(ctx) : null;
            LinearLayout secBox = box(ctx, LinearLayout.VERTICAL); secBox.addView(makeTv(17f, true, theme.fg, sec.title()), llp(MP, WC, 0, theme.dp(i == 0 ? 6 : 16), 0, theme.dp(10)));
            for (HelpDocModel.SectionPart p : sec.parts()) switch (p.kind()) {
                case MARKDOWN -> NativeMarkdownListHelper.renderInto(ctx, theme, secBox, p.markdown(), this::handleLink);
                case STEPS -> addStepsView(ctx, secBox, p.steps());
                case LEGEND -> addLegendView(ctx, secBox, p.legend());
                case ISSUES -> addIssuesView(ctx, secBox, p.issues());
            }
            if (div != null) contentCol.addView(div);
            contentCol.addView(secBox, llp(MP, WC, 0, 0, 0, theme.dp(8))); sectionSlots.add(new SectionSlot(sec.id(), sec.slug(), sec.title(), sec.searchText(), secBox, div));
        }
        addCommunitySection(ctx); applyFilter();
    }
    private void addStepsView(Context ctx, LinearLayout parent, List<HelpDocModel.StepItem> steps) {
        LinearLayout list = box(ctx, LinearLayout.VERTICAL);
        for (int i = 0; i < steps.size(); i++) {
            HelpDocModel.StepItem st = steps.get(i); boolean last = i == steps.size() - 1;
            LinearLayout row = box(ctx, LinearLayout.HORIZONTAL); row.setBaselineAligned(false);
            LinearLayout rail = box(ctx, LinearLayout.VERTICAL); rail.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView num = makeTv(12.5f, true, theme.accent, String.valueOf(st.number()));
            num.setTypeface(theme.monoTypeface); num.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS); num.setGravity(Gravity.CENTER);
            GradientDrawable ring = new GradientDrawable(); ring.setColor(SkinPageMetrics.pageBgColor(theme.tokens, theme.dark));
            ring.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(999f))); ring.setStroke(theme.borderPx(1.5f), theme.accent);
            num.setBackground(ring); rail.addView(num, lp(theme.dp(26), theme.dp(26)));
            if (!last) { View ln = new View(ctx); ln.setBackgroundColor(theme.divider); rail.addView(ln, llp(theme.borderPx(1.5f), 0, 0, theme.dp(4), 0, 0, 1f)); }
            row.addView(rail, llp(theme.dp(28), MP, 0, theme.dp(2), theme.dp(12), 0));
            LinearLayout col = box(ctx, LinearLayout.VERTICAL); col.addView(makeTv(14.5f, true, theme.fg, st.title()), lp(MP, WC));
            if (!st.description().isEmpty()) NativeMarkdownListHelper.renderInto(ctx, theme, col, st.description(), this::handleLink);
            row.addView(col, llp(0, WC, 0, 0, 0, theme.dp(last ? 4 : 12), 1f)); list.addView(row, lp(MP, WC));
        }
        parent.addView(list, llp(MP, WC, 0, theme.dp(4), 0, theme.dp(8)));
    }
    private void addLegendView(Context ctx, LinearLayout parent, List<HelpDocModel.LegendItem> items) {
        int cols = wideMode ? 2 : 1; LinearLayout grid = box(ctx, LinearLayout.VERTICAL);
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = box(ctx, LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                if (i + c >= items.size()) { row.addView(new View(ctx), llp(0, 1, c > 0 ? theme.dp(8) : 0, 0, 0, 0, 1f)); continue; }
                HelpDocModel.LegendItem it = items.get(i + c);
                LinearLayout card = box(ctx, LinearLayout.HORIZONTAL); card.setGravity(Gravity.CENTER_VERTICAL); card.setBaselineAligned(false);
                PageShellKit.applyCardChrome(card, theme, new GradientDrawable(), new HardShadowDrawable(), 11, 9);
                FrameLayout icoBox = new FrameLayout(ctx); GradientDrawable icoBg = new GradientDrawable();
                icoBg.setColor(SkinPageMetrics.sectionIconBgColor(theme.tokens, theme.accent)); icoBg.setCornerRadius(theme.dpF(SkinPageMetrics.sectionIconCornerDp(theme.tokens.rules))); icoBox.setBackground(icoBg);
                ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ThemeIcons.applyTo(iv, it.iconName(), theme.accent);
                icoBox.addView(iv, new FrameLayout.LayoutParams(theme.dp(18), theme.dp(18), Gravity.CENTER)); card.addView(icoBox, llp(theme.dp(34), theme.dp(34), 0, 0, theme.dp(10), 0));
                LinearLayout txt = box(ctx, LinearLayout.VERTICAL); txt.addView(makeTv(14f, true, theme.fg, it.title()), lp(MP, WC));
                if (!it.description().isEmpty()) txt.addView(makeTv(12f, false, theme.tokens.fg3Decor, it.description()), llp(MP, WC, 0, theme.dp(2), 0, 0));
                card.addView(txt, new LinearLayout.LayoutParams(0, WC, 1f)); row.addView(card, llp(0, WC, c > 0 ? theme.dp(8) : 0, 0, 0, 0, 1f));
            }
            grid.addView(row, llp(MP, WC, 0, 0, 0, theme.dp(8)));
        }
        parent.addView(grid, llp(MP, WC, 0, theme.dp(6), 0, theme.dp(6)));
    }
    private void addIssuesView(Context ctx, LinearLayout parent, List<HelpDocModel.IssueItem> issues) {
        for (HelpDocModel.IssueItem it : issues) {
            LinearLayout card = box(ctx, LinearLayout.VERTICAL); PageShellKit.applyCardChrome(card, theme, new GradientDrawable(), new HardShadowDrawable(), 12, 8);
            LinearLayout head = box(ctx, LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL); head.setBaselineAligned(false);
            head.setClickable(true); head.setFocusable(true); head.setPadding(0, theme.dp(2), 0, theme.dp(2));
            head.addView(new PageShellKit.StatusPill(ctx, theme, it.statusKind(), it.status(), false), llp(WC, WC, 0, 0, theme.dp(8), 0));
            head.addView(makeTv(14f, true, theme.fg, it.title()), new LinearLayout.LayoutParams(0, WC, 1f));
            head.addView(makeTv(11.5f, false, theme.tokens.fg3Decor, it.vendor()), llp(WC, WC, theme.dp(8), 0, theme.dp(6), 0));
            ImageView chev = new ImageView(ctx); chev.setScaleType(ImageView.ScaleType.CENTER_INSIDE); ThemeIcons.applyTo(chev, "ic_chev_right", theme.fgSub);
            head.addView(chev, lp(theme.dp(16), theme.dp(16))); card.addView(head, lp(MP, WC));
            LinearLayout detail = box(ctx, LinearLayout.VERTICAL); detail.setPadding(0, theme.dp(8), 0, theme.dp(2)); detail.setVisibility(GONE); card.addView(detail, lp(MP, WC));
            boolean[] st = { false, false };
            head.setOnClickListener(v -> {
                st[0] = !st[0]; if (st[0] && !st[1]) { st[1] = true; NativeMarkdownListHelper.renderInto(ctx, theme, detail, it.bodyMarkdown(), this::handleLink); }
                detail.setVisibility(st[0] ? VISIBLE : GONE); ThemeIcons.applyTo(chev, st[0] ? "ic_chev_down" : "ic_chev_right", theme.fgSub);
            });
            parent.addView(card, llp(MP, WC, 0, 0, 0, theme.dp(7)));
        }
    }
    private void addCommunitySection(Context ctx) {
        String title = NativeTheme.t("交流群与参与"); View div = !sectionSlots.isEmpty() ? makeDivider(ctx) : null;
        LinearLayout sec = box(ctx, LinearLayout.VERTICAL); sec.addView(makeTv(17f, true, theme.fg, title), llp(MP, WC, 0, theme.dp(16), 0, theme.dp(10)));
        LinearLayout card = box(ctx, LinearLayout.VERTICAL); PageShellKit.applyCardChrome(card, theme, new GradientDrawable(), new HardShadowDrawable(), 14, 12);
        TextView qqLabel = makeTv(14f, false, theme.fgSub, NativeTheme.t("QQ 交流群")); qqLabel.setSingleLine(true);
        TextView qqNum = makeTv(16f, true, theme.fg, HelpDocModel.COMMUNITY_QQ); qqNum.setSingleLine(true);
        qqNum.setTypeface(theme.monoTypeface); qqNum.setFontFeatureSettings(NativeFontLoader.MONO_FONT_FEATURE_SETTINGS);
        qqNum.setContentDescription(NativeTheme.t("点一下复制群号")); qqNum.setPadding(theme.dp(10), theme.dp(4), theme.dp(10), theme.dp(4)); qqNum.setClickable(true); qqNum.setFocusable(true);
        SkinRules r = theme.tokens.rules; GradientDrawable numBg = new GradientDrawable(); numBg.setColor(theme.tokens.bg3);
        numBg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(9f))); numBg.setStroke(theme.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? theme.fg : theme.border);
        qqNum.setBackground(numBg); qqNum.setOnClickListener(v -> { if (host != null) host.copyText(NativeTheme.t("QQ 交流群"), HelpDocModel.COMMUNITY_QQ); });
        qqQrBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t(qrVisible ? "收起二维码" : "二维码"), "ghost", true, this::toggleQr);
        LinearLayout qqRow = box(ctx, LinearLayout.HORIZONTAL); qqRow.setGravity(Gravity.CENTER_VERTICAL);
        if (wideMode) qqRow.addView(qqLabel, llp(WC, WC, 0, 0, theme.dp(10), 0)); else card.addView(qqLabel, llp(MP, WC, 0, 0, 0, theme.dp(6)));
        qqRow.addView(qqNum, llp(WC, WC, 0, 0, theme.dp(8), 0)); qqRow.addView(qqQrBtn, lp(WC, WC)); card.addView(wrapHScroll(ctx, qqRow), lp(MP, WC));
        qqQrImage = new ImageView(ctx); qqQrImage.setAdjustViewBounds(true); qqQrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qqQrImage.setMaxWidth(theme.dp(240)); qqQrImage.setMaxHeight(theme.dp(240)); qqQrImage.setContentDescription(NativeTheme.t("QQ 交流群二维码")); qqQrImage.setVisibility(qrVisible ? VISIBLE : GONE);
        if (qqQrBitmap != null && !qqQrBitmap.isRecycled()) qqQrImage.setImageBitmap(qqQrBitmap);
        card.addView(qqQrImage, llp(theme.dp(220), WC, 0, theme.dp(10), 0, theme.dp(4)));
        String p1 = NativeTheme.t("日常交流欢迎进群；提交 Bug 建议走「设置 → 到 GitHub 反馈」（自动附带机型与自检信息）。"), p2 = NativeTheme.t("欢迎参与翻译、测试、文档与开发，详见仓库贡献指南。");
        card.addView(makeTv(13.5f, false, theme.fgSub, p1), llp(MP, WC, 0, theme.dp(10), 0, theme.dp(6)));
        card.addView(makeTv(13.5f, false, theme.fgSub, p2), llp(MP, WC, 0, 0, 0, theme.dp(10)));
        card.addView(PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("到 GitHub 反馈"), "primary", true, () -> { if (host != null) host.openSettings("trouble", true, false); }), llp(WC, WC, 0, 0, 0, theme.dp(8)));
        LinearLayout links = box(ctx, LinearLayout.HORIZONTAL); links.setGravity(Gravity.CENTER_VERTICAL);
        links.addView(makeLinkTv(NativeTheme.t("讨论区"), HelpDocModel.COMMUNITY_DISCUSSIONS)); links.addView(makeTv(13f, false, theme.tokens.fg3Decor, " · "));
        links.addView(makeLinkTv(NativeTheme.t("反馈问题"), HelpDocModel.COMMUNITY_ISSUES)); links.addView(makeTv(13f, false, theme.tokens.fg3Decor, " · "));
        links.addView(makeLinkTv(NativeTheme.t("参与开发"), HelpDocModel.contributingUrl(NativeHostBridge.lang())));
        card.addView(wrapHScroll(ctx, links), lp(MP, WC)); sec.addView(card, lp(MP, WC));
        if (div != null) contentCol.addView(div);
        contentCol.addView(sec, llp(MP, WC, 0, 0, 0, theme.dp(8)));
        sectionSlots.add(new SectionSlot(HelpDocModel.COMMUNITY_SECTION_ID, HelpDocModel.COMMUNITY_SECTION_ID, title, (title + " qq " + HelpDocModel.COMMUNITY_QQ + " github " + p1 + " " + p2).toLowerCase(Locale.ROOT), sec, div));
    }

    private void resetQrFailed(boolean toast) {
        qrVisible = false; if (qqQrImage != null) qqQrImage.setVisibility(GONE);
        if (qqQrBtn != null) qqQrBtn.setText(NativeTheme.t("二维码"));
        if (toast && host != null) host.toast(NativeTheme.f("图片加载失败：{0}", NativeTheme.t("QQ 交流群二维码")));
    }
    private void toggleQr() {
        if (destroyed) return;
        qrVisible = !qrVisible;
        if (qqQrBtn != null) qqQrBtn.setText(NativeTheme.t(qrVisible ? "收起二维码" : "二维码"));
        if (qqQrImage != null) qqQrImage.setVisibility(qrVisible ? VISIBLE : GONE);
        if (!qrVisible || (qqQrBitmap != null && !qqQrBitmap.isRecycled()) || qrLoading) return;
        qrLoading = true; final Context appCtx = getContext().getApplicationContext();
        try {
            ioExec.execute(() -> {
                Bitmap bmp = null;
                try (InputStream in = appCtx.getAssets().open(HelpDocModel.QQ_QR_ASSET)) { bmp = BitmapFactory.decodeStream(in); }
                catch (Exception ignored) { /* 二维码资产缺失或解码失败时由主线程回退状态并提示 */ }
                Bitmap decoded = bmp;
                mainHandler.post(() -> {
                    qrLoading = false;
                    if (destroyed) { if (decoded != null && !decoded.isRecycled()) decoded.recycle(); return; }
                    if (decoded != null) {
                        Bitmap prev = qqQrBitmap; qqQrBitmap = decoded;
                        if (qqQrImage != null) { qqQrImage.setImageBitmap(decoded); qqQrImage.setVisibility(qrVisible ? VISIBLE : GONE); }
                        if (prev != null && prev != decoded && !prev.isRecycled()) prev.recycle();
                    } else resetQrFailed(true);
                });
            });
        } catch (RejectedExecutionException ignored) { qrLoading = false; resetQrFailed(false); /* 视图已销毁或线程池已关闭 */ }
    }
    private void applyFilter() {
        String q = query.toLowerCase(Locale.ROOT); boolean filtering = !q.isEmpty();
        leadBox.setVisibility(!filtering && leadBox.getChildCount() > 0 ? VISIBLE : GONE);
        List<PageShellKit.SubnavStrip.TabSpec> tabs = new ArrayList<>(); wideTocCol.removeAllViews(); wideTocRows.clear();
        int visibleCount = 0; Context ctx = getContext();
        for (SectionSlot slot : sectionSlots) {
            boolean show = !filtering || slot.searchText().contains(q); slot.view().setVisibility(show ? VISIBLE : GONE);
            if (slot.divider() != null) slot.divider().setVisibility(show && visibleCount > 0 ? VISIBLE : GONE);
            if (!show) continue;
            visibleCount++; tabs.add(new PageShellKit.SubnavStrip.TabSpec(slot.id(), slot.title(), -1));
            LinearLayout row = box(ctx, LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true); row.setFocusable(true); row.setPadding(0, theme.dp(6), theme.dp(8), theme.dp(6));
            View bar = new View(ctx); row.addView(bar, llp(theme.dp(2), theme.dp(18), 0, 0, theme.dp(10), 0));
            TextView tv = makeTv(13f, false, theme.tokens.fg3Decor, slot.title()); tv.setSingleLine(true); tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, WC, 1f)); row.setOnClickListener(v -> scrollToSection(slot.id(), true));
            wideTocCol.addView(row, lp(MP, WC)); wideTocRows.add(new WideTocRow(slot.id(), row, bar, tv));
        }
        narrowToc.setTabs(tabs); emptyState.setVisibility(currentDoc != null && visibleCount == 0 ? VISIBLE : GONE);
        syncTocVisibility(); activeSectionId = "";
        if (contentCol.isLaidOut() && !contentCol.isLayoutRequested() && pendingJumpId.isEmpty() && pendingRestoreY < 0) updateScrollSpy();
        else schedulePostLayout();
    }
    private void schedulePostLayout() { if (!layoutHooked) { layoutHooked = true; contentCol.addOnLayoutChangeListener(postLayoutHook); } }
    private void syncTocVisibility() { boolean hasToc = !wideTocRows.isEmpty(); wideTocScroll.setVisibility(wideMode && hasToc ? VISIBLE : GONE); narrowToc.setVisibility(!wideMode && hasToc ? VISIBLE : GONE); }
    private void updateScrollSpy() {
        if (destroyed || !contentCol.isLaidOut()) return;
        spyVisibleBuf.clear();
        for (int i = 0, n = sectionSlots.size(); i < n; i++) { SectionSlot s = sectionSlots.get(i); if (s.view().getVisibility() == VISIBLE) spyVisibleBuf.add(s); }
        int visCount = spyVisibleBuf.size(); if (visCount == 0) return;
        if (spyTopsBuf.length != visCount) spyTopsBuf = new int[visCount];
        for (int i = 0; i < visCount; i++) spyTopsBuf[i] = spyVisibleBuf.get(i).view().getTop();
        int sy = contentScroll.getScrollY();
        boolean atBottom = contentScroll.getHeight() > 0 && sy + contentScroll.getHeight() >= contentCol.getHeight() - theme.dp(6);
        int idx = HelpDocModel.activeSectionIndex(sy, spyTopsBuf, theme.dp(40), atBottom);
        String nextId = idx >= 0 && idx < visCount ? spyVisibleBuf.get(idx).id() : spyVisibleBuf.get(0).id();
        if (!tocPinId.isEmpty()) for (int i = 0; i < visCount; i++) if (spyVisibleBuf.get(i).id().equals(tocPinId)) { nextId = tocPinId; break; }
        if (nextId.equals(activeSectionId)) return;
        activeSectionId = nextId; narrowToc.setActive(nextId);
        for (int i = 0, n = wideTocRows.size(); i < n; i++) {
            WideTocRow r = wideTocRows.get(i); boolean on = r.id().equals(nextId);
            r.bar().setBackgroundColor(on ? theme.accent : 0); r.label().setTextColor(on ? theme.fg : theme.tokens.fg3Decor);
            r.label().setTypeface(on ? theme.uiBoldTypeface : theme.uiTypeface);
            if (on && wideTocScroll.getHeight() > 0) wideTocScroll.smoothScrollTo(0, Math.max(0, r.row().getTop() - wideTocScroll.getHeight() / 2));
        }
    }
    private void scrollToSection(String anchor, boolean smooth) {
        if (destroyed || anchor == null || anchor.isBlank()) return;
        String q = anchor.trim().toLowerCase(Locale.ROOT); if (q.startsWith("#")) q = q.substring(1).trim();
        SectionSlot target = null;
        for (int i = 0, n = sectionSlots.size(); i < n; i++) { SectionSlot s = sectionSlots.get(i); if (s.id().equalsIgnoreCase(q) || s.slug().equalsIgnoreCase(q) || s.title().equalsIgnoreCase(q)) { target = s; break; } }
        if (target == null) return;
        if (target.view().getVisibility() != VISIBLE) {
            if (!query.isEmpty() || !searchBox.getText().isEmpty()) { pendingJumpId = target.id(); pendingJumpSmooth = smooth; schedulePostLayout(); searchBox.setText(""); }
            return;
        }
        if (!contentCol.isLaidOut() || contentCol.isLayoutRequested()) { pendingJumpId = target.id(); pendingJumpSmooth = smooth; schedulePostLayout(); return; }
        performScrollToSlot(target.id(), smooth);
    }
    private void performScrollToSlot(String id, boolean smooth) {
        SectionSlot hit = null;
        for (int i = 0, n = sectionSlots.size(); i < n; i++) { SectionSlot s = sectionSlots.get(i); if (s.id().equals(id) && s.view().getVisibility() == VISIBLE) { hit = s; break; } }
        if (hit == null) return;
        tocPinId = hit.id(); activeSectionId = ""; updateScrollSpy();
        int y = Math.max(0, hit.view().getTop() - theme.dp(8));
        if (smooth && UiMotion.enabled()) contentScroll.smoothScrollTo(0, y); else contentScroll.scrollTo(0, y);
    }
    private void handleLink(String url) {
        if (url == null || url.isBlank()) return;
        String u = url.trim(); if (u.startsWith("#")) { scrollToSection(u.substring(1), true); return; }
        if (host != null) { if (u.startsWith("http://") || u.startsWith("https://")) host.openExternalUrl(u); else host.openPath(u, 0); }
    }
    private TextView makeLinkTv(String label, String url) {
        TextView tv = makeTv(13f, false, theme.accent, label); tv.setSingleLine(true); tv.setClickable(true); tv.setFocusable(true);
        tv.setPadding(theme.dp(3), theme.dp(4), theme.dp(3), theme.dp(4)); tv.setOnClickListener(v -> { if (host != null) host.openExternalUrl(url); }); return tv;
    }
    private TextView makeTv(float sp, boolean bold, int col, String text) {
        TextView tv = new TextView(getContext()); tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp)); tv.setTypeface(bold ? theme.uiBoldTypeface : theme.uiTypeface);
        tv.setTextColor(col); tv.setText(text == null ? "" : text); return tv;
    }
    private View makeDivider(Context ctx) { View d = new View(ctx); d.setBackgroundColor(theme.divider); d.setLayoutParams(llp(MP, theme.borderPx(1f), 0, theme.dp(8), 0, 0)); return d; }
    private static HorizontalScrollView wrapHScroll(Context ctx, View child) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx); hsv.setHorizontalScrollBarEnabled(false); hsv.setOverScrollMode(OVER_SCROLL_NEVER);
        hsv.setClipChildren(false); hsv.setClipToPadding(false); hsv.addView(child, new FrameLayout.LayoutParams(WC, WC)); return hsv;
    }
    private static LinearLayout box(Context ctx, int orient) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(orient); l.setClipChildren(false); l.setClipToPadding(false); return l; }
    private static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    private static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    private static LinearLayout.LayoutParams llp(int w, int h, int ms, int mt, int me, int mb, float wt) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h, wt); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
    private static String readAssetUtf8(Context ctx, String path) throws IOException {
        try (InputStream in = ctx.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384); byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
