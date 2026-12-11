package ha.chi.mia.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.model.SettingsGeneralModels;
import ha.chi.mia.ui.model.UiPrefsCodec;
import ha.chi.mia.ui.net.SettingsCoreClient;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.OklchMonet;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/** 原生「设置 → 通用」分类页（完整覆盖 09c-settings-appearance.js & 09-settings.js 全部 16 项设置）。 */
public final class GeneralSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final String CAT_ID = "general";
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Context appCtx; private final SettingsHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, "hachimia-set-general"); th.setDaemon(true); return th; });
    private final AtomicInteger localUiGen = new AtomicInteger(0);
    private final ScrollView scrollView; private final PageShellKit.PageWrap pageWrap; private final PageShellKit.SectionHeader header;
    private final List<PageShellKit.CardList> cards = new ArrayList<>(5);
    private final List<FormControlsKit.SettingRow> settingRows = new ArrayList<>(12);
    private final List<FormControlsKit.SettingBlock> settingBlocks = new ArrayList<>(4);
    private final List<FormControlsKit.SegmentedBar> segBars = new ArrayList<>(7);
    private final List<TextView> ghostBtns = new ArrayList<>(9);
    private final List<AccentSwatch> accentSwatches = new ArrayList<>(10);
    private final GradientDrawable avatarBg = new GradientDrawable(), profileNameBg = new GradientDrawable();

    private FormControlsKit.SettingRow langRow, skinRow, modeRow, gcPaperRow, accentRow, uiFontRow, readFontRow, fsRow, navPinsRow, motionRow, foldRow, enterRow;
    private FormControlsKit.SettingBlock profileBlock, fontsBlock, msgActsBlock, topbarBlock;
    private FormControlsKit.SegmentedBar skinSeg, modeSeg, uiFontSeg, readFontSeg, fsSeg, motionSeg, foldSeg;
    private TextView langBtn, avatarInitialTv, pickAvatarBtn, resetProfileBtn, gcWhiteTv, gcYellowTv, gcResetBtn, importFontBtn, msgActsResetBtn, topbarResetBtn, navPinsBtn, enterBtn;
    private FrameLayout avatarBox; private ImageView avatarIv; private EditText profileNameEdit; private View gcPaperDivider;
    private SeekBar gcSeekBar; private GeneralDialogsHelper.WrapRow accentWrap; private LinearLayout fontsListBox, msgActsBox; private TopbarReorderWidget topbarWidget;
    private NativeTheme theme; private Bitmap curAvatarBmp, pendingAvatarBmp; private String lastAvatarDataUrl; private FormControlsKit.GoldenDialog activeDialog;
    private SettingsGeneralModels.ProfileData curProfile = SettingsGeneralModels.ProfileData.EMPTY;
    private List<SettingsDeviceModels.UserFontItem> userFonts = List.of();
    private SettingsGeneralModels.MsgActsConfig curMsgActs = SettingsGeneralModels.MsgActsConfig.DEFAULT;
    private int enterGen; private boolean syncingProfileInput, panePaused, gcDragging, pendingThemeRebuild; private volatile boolean destroyed;

    public GeneralSettingsPane(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.theme = theme; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, theme, SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        LinearLayout root = pageWrap.content();
        header = new PageShellKit.SectionHeader(ctx, theme, "ic_set_general", theme.accent, "", null);
        ((LinearLayout.LayoutParams) header.getLayoutParams()).topMargin = theme.dp(4); root.addView(header);
        buildProfileCard(ctx, root); buildAppearanceCard(ctx, root); buildTypographyCard(ctx, root); buildChromeCard(ctx, root); buildInteractionCard(ctx, root);
        scrollView.addView(pageWrap, new ViewGroup.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        syncLabels(); syncFromPrefs(); applyTheme(theme);
    }

    @Override public String catId() { return CAT_ID; }
    @Override public View asView() { return this; }
    @Override public void onPause() { panePaused = true; }
    @Override public void onResume(int visitToken) { if (destroyed) return; panePaused = false; syncFromPrefs(); Bitmap b = pendingAvatarBmp; pendingAvatarBmp = null; if (b != null && !b.isRecycled()) openAvatarCropper(b); }
    @Override public void onLeave() {
        enterGen++; panePaused = false; clearPendingAvatar();
        if (!destroyed && gcDragging) { gcDragging = false; commitGcPaper(gcSeekBar.getProgress()); if (pendingThemeRebuild) { pendingThemeRebuild = false; renderMsgActsAndFonts(); } }
        if (!destroyed && !syncingProfileInput) commitNickname();
        dismissActiveDialog();
    }
    @Override public boolean onBackPressed() { if (activeDialog != null && activeDialog.isShowing()) { dismissActiveDialog(); return true; } return false; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return;
        enterGen++; panePaused = false; clearPendingAvatar(); syncFromPrefs(); refreshRemoteAsync(visitToken);
        if (focusTarget) post(() -> {
            if (destroyed || profileBlock == null || profileNameEdit == null) return;
            int y = Math.max(0, profileBlock.getTop() - theme.dp(12));
            if (UiMotion.enabled()) scrollView.smoothScrollTo(0, y); else scrollView.scrollTo(0, y);
            profileNameEdit.requestFocus(); profileNameEdit.setSelection(profileNameEdit.getText() == null ? 0 : profileNameEdit.getText().length());
        });
    }
    @Override public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || destroyed) return;
        theme = nextTheme; setBackgroundColor(SkinPageMetrics.pageBgColor(theme.tokens, theme.dark));
        pageWrap.applyTheme(theme); header.setIcon("ic_set_general", theme.accent); header.applyTheme(theme);
        for (PageShellKit.CardList c : cards) c.applyTheme(theme); for (FormControlsKit.SettingRow r : settingRows) r.applyTheme(theme);
        for (FormControlsKit.SettingBlock b : settingBlocks) b.applyTheme(theme); for (FormControlsKit.SegmentedBar s : segBars) s.applyTheme(theme);
        for (TextView b : ghostBtns) PageShellKit.StyledButton.styleButton(b, theme, "ghost", true);
        styleProfileAndPaper(); topbarWidget.applyTheme(theme); syncGcPaperVisibility(); renderAccentSwatches();
        if (gcDragging) pendingThemeRebuild = true; else { pendingThemeRebuild = false; renderMsgActsAndFonts(); }
    }
    @Override public void onLanguageChanged() { if (!destroyed) { syncLabels(); topbarWidget.refreshLanguage(); syncFromPrefs(); renderAccentSwatches(); renderMsgActsAndFonts(); } }
    @Override public void destroy() { destroyed = true; enterGen++; panePaused = false; gcDragging = false; pendingThemeRebuild = false; clearPendingAvatar(); dismissActiveDialog(); mainHandler.removeCallbacksAndMessages(null); io.shutdownNow(); lastAvatarDataUrl = null; swapAvatarBitmap(null); }
    // ── Card Builders ────────────────────────────────────────────────────────
    private PageShellKit.CardList newCard(Context ctx, LinearLayout root) { PageShellKit.CardList c = new PageShellKit.CardList(ctx, theme); root.addView(c, GeneralDialogsHelper.llp(MP, WC, 0, cards.isEmpty() ? 0 : theme.dp(SkinPageMetrics.G3_DP), 0, 0)); cards.add(c); return c; }
    private void buildProfileCard(Context ctx, LinearLayout root) {
        PageShellKit.CardList card = newCard(ctx, root);
        langBtn = ghostBtn(ctx, this::openLanguagePicker); langRow = addRow(card, langBtn, true); profileBlock = addBlock(card, null);
        LinearLayout line = new LinearLayout(ctx); line.setOrientation(LinearLayout.HORIZONTAL); line.setGravity(Gravity.CENTER_VERTICAL);
        avatarBox = new FrameLayout(ctx); avatarBox.setBackground(avatarBg); avatarBox.setClickable(true); avatarBox.setFocusable(true); avatarBox.setOnClickListener(v -> startAvatarPick());
        avatarIv = new ImageView(ctx); avatarIv.setScaleType(ImageView.ScaleType.CENTER_CROP); avatarIv.setClipToOutline(true);
        avatarIv.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), theme.tokens.rules.isHardEdge() ? 0f : v.getWidth() * 0.5f); } });
        avatarInitialTv = GeneralDialogsHelper.tv(ctx, theme, 16f, true, theme.tokens.onAccent); avatarInitialTv.setGravity(Gravity.CENTER);
        avatarBox.addView(avatarIv, new LayoutParams(MP, MP)); avatarBox.addView(avatarInitialTv, new LayoutParams(MP, MP));
        line.addView(avatarBox, GeneralDialogsHelper.llp(theme.dp(40), theme.dp(40), 0, 0, theme.dp(10), 0));
        profileNameEdit = new EditText(ctx); profileNameEdit.setIncludeFontPadding(false); profileNameEdit.setSingleLine(true);
        profileNameEdit.setImeOptions(EditorInfo.IME_ACTION_DONE); profileNameEdit.setBackground(profileNameBg);
        profileNameEdit.setFilters(new InputFilter[] { new InputFilter.LengthFilter(SettingsGeneralModels.MAX_PROFILE_NAME_CHARS) });
        profileNameEdit.setOnFocusChangeListener((v, has) -> { if (!has && !syncingProfileInput) commitNickname(); });
        profileNameEdit.setOnEditorActionListener((v, act, ev) -> { if (act == EditorInfo.IME_ACTION_DONE) { commitNickname(); profileNameEdit.clearFocus(); return true; } return false; });
        line.addView(profileNameEdit, new LinearLayout.LayoutParams(0, WC, 1f)); profileBlock.addBodyView(line);
        LinearLayout acts = new LinearLayout(ctx); acts.setOrientation(LinearLayout.HORIZONTAL); acts.setPadding(0, theme.dp(8), 0, 0);
        pickAvatarBtn = ghostBtn(ctx, this::startAvatarPick); resetProfileBtn = ghostBtn(ctx, this::resetProfile);
        acts.addView(pickAvatarBtn, new LinearLayout.LayoutParams(WC, WC)); acts.addView(resetProfileBtn, GeneralDialogsHelper.llp(WC, WC, theme.dp(8), 0, 0, 0));
        profileBlock.addBodyView(acts);
    }
    private void buildAppearanceCard(Context ctx, LinearLayout root) {
        PageShellKit.CardList card = newCard(ctx, root);
        skinSeg = segBar(ctx, k -> { ThemePrefs n = ThemePrefs.read(appCtx).withSkin(k); ThemePrefs.saveSkin(appCtx, k); saveWebTheme(n); }); skinRow = addRow(card, skinSeg, false);
        modeSeg = segBar(ctx, m -> { ThemePrefs n = ThemePrefs.read(appCtx).withMode(m); ThemePrefs.saveMode(appCtx, m); saveWebTheme(n); }); modeRow = addRow(card, modeSeg, false);
        LinearLayout gcBox = new LinearLayout(ctx); gcBox.setOrientation(LinearLayout.HORIZONTAL); gcBox.setGravity(Gravity.CENTER_VERTICAL);
        gcWhiteTv = GeneralDialogsHelper.tv(ctx, theme, 12f, false, theme.fgMuted); gcYellowTv = GeneralDialogsHelper.tv(ctx, theme, 12f, false, theme.fgMuted);
        gcSeekBar = new SeekBar(ctx); gcSeekBar.setMax(100);
        gcSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) { if (gcDragging) { UiPrefsStore.setGcPaper(appCtx, p, false); host.onThemePreferenceChanged(); } else commitGcPaper(p); } }
            @Override public void onStartTrackingTouch(SeekBar sb) { gcDragging = true; localUiGen.incrementAndGet(); }
            @Override public void onStopTrackingTouch(SeekBar sb) { gcDragging = false; commitGcPaper(sb.getProgress()); if (pendingThemeRebuild) { pendingThemeRebuild = false; renderMsgActsAndFonts(); } }
        });
        gcResetBtn = ghostBtn(ctx, () -> { gcSeekBar.setProgress(UiPrefsCodec.DEFAULT_GC_PAPER); commitGcPaper(UiPrefsCodec.DEFAULT_GC_PAPER); });
        gcBox.addView(gcWhiteTv, new LinearLayout.LayoutParams(WC, WC)); LinearLayout.LayoutParams sLp = GeneralDialogsHelper.llp(0, WC, theme.dp(6), 0, theme.dp(6), 0); sLp.weight = 1f;
        gcBox.addView(gcSeekBar, sLp); gcBox.addView(gcYellowTv, new LinearLayout.LayoutParams(WC, WC)); gcBox.addView(gcResetBtn, GeneralDialogsHelper.llp(WC, WC, theme.dp(8), 0, 0, 0));
        gcPaperRow = addRow(card, gcBox, false); int gcIdx = card.indexOfChild(gcPaperRow); gcPaperDivider = gcIdx > 0 ? card.getChildAt(gcIdx - 1) : null;
        accentWrap = new GeneralDialogsHelper.WrapRow(ctx, theme.dp(7), theme.dp(7)); addAccentSwatch(ctx, "", "default");
        for (SettingsGeneralModels.AccentPreset p : SettingsGeneralModels.ACCENT_PRESETS) addAccentSwatch(ctx, p.hex(), p.label());
        addAccentSwatch(ctx, "custom", "自定颜色"); accentRow = addRow(card, accentWrap, false);
    }
    private void buildTypographyCard(Context ctx, LinearLayout root) {
        PageShellKit.CardList card = newCard(ctx, root);
        uiFontSeg = segBar(ctx, v -> { if ("pick".equals(v)) openFontPicker("uifont"); else applyFontSlot("uifont", v); }); uiFontRow = addRow(card, uiFontSeg, false);
        readFontSeg = segBar(ctx, v -> { if ("pick".equals(v)) openFontPicker("readfont"); else applyFontSlot("readfont", v); }); readFontRow = addRow(card, readFontSeg, false);
        importFontBtn = ghostBtn(ctx, () -> startFontImport("")); fontsBlock = addBlock(card, importFontBtn);
        fontsListBox = new LinearLayout(ctx); fontsListBox.setOrientation(LinearLayout.VERTICAL); fontsBlock.addBodyView(fontsListBox);
        fsSeg = segBar(ctx, fs -> { ThemePrefs.saveFontSize(appCtx, fs); UiPrefsStore.putString(appCtx, "ccapp.fs", fs); host.onThemePreferenceChanged(); }); fsRow = addRow(card, fsSeg, false);
    }
    private void buildChromeCard(Context ctx, LinearLayout root) {
        PageShellKit.CardList card = newCard(ctx, root);
        msgActsResetBtn = ghostBtn(ctx, () -> commitMsgActs(SettingsGeneralModels.MsgActsConfig.DEFAULT)); msgActsBlock = addBlock(card, msgActsResetBtn);
        msgActsBox = new LinearLayout(ctx); msgActsBox.setOrientation(LinearLayout.VERTICAL); msgActsBlock.addBodyView(msgActsBox);
        topbarResetBtn = ghostBtn(ctx, () -> commitTopbar(SettingsGeneralModels.TopbarConfig.DEFAULT)); topbarBlock = addBlock(card, topbarResetBtn);
        topbarWidget = new TopbarReorderWidget(ctx, theme, this::commitTopbar); topbarBlock.addBodyView(topbarWidget);
        navPinsBtn = ghostBtn(ctx, host::editNavPins); navPinsRow = addRow(card, navPinsBtn, true);
    }
    private void buildInteractionCard(Context ctx, LinearLayout root) {
        PageShellKit.CardList card = newCard(ctx, root);
        motionSeg = segBar(ctx, m -> { String norm = UiPrefsCodec.normalizeMotionMode(m); UiPrefsStore.putString(appCtx, "cc.motion", norm); UiMotion.setMode(norm); }); motionRow = addRow(card, motionSeg, false);
        foldSeg = segBar(ctx, v -> UiPrefsStore.putString(appCtx, "cc_lay_fold", "0".equals(v) ? "0" : "1")); foldRow = addRow(card, foldSeg, false);
        enterBtn = ghostBtn(ctx, this::openEnterKeyPicker); enterRow = addRow(card, enterBtn, false);
    }

    // ── Labels, Sync & Swatch Rendering ──────────────────────────────────────
    private void syncLabels() {
        header.setTitle(NativeTheme.t("通用")); setRowCopy(langRow, "语言", null);
        setRowCopy(profileBlock.headerRow(), "头像与昵称", "显示在侧栏左下角；导出使用月报时也会印上");
        avatarBox.setContentDescription(NativeTheme.t("换头像")); pickAvatarBtn.setText(NativeTheme.t("换头像")); resetProfileBtn.setText(NativeTheme.t("还原")); profileNameEdit.setHint(NativeTheme.t("昵称"));
        setRowCopy(skinRow, "外观", "默认拾色（AGY 莫奈取色），可切换原生、「求索」「逐月」「构成」"); skinSeg.setOptions(buildSkinOptions());
        setRowCopy(modeRow, "深浅", null); modeSeg.setOptions(toSegOptions(SettingsGeneralModels.MODE_OPTIONS));
        setRowCopy(gcPaperRow, "纸色", "构成浅色的底色：往左偏白，往右偏黄"); gcWhiteTv.setText(NativeTheme.t("白")); gcYellowTv.setText(NativeTheme.t("黄")); gcResetBtn.setText(NativeTheme.t("还原"));
        setRowCopy(accentRow, "强调色", "按钮、链接与选中项颜色（随深浅色自动适配对比度）");
        setRowCopy(uiFontRow, "界面字体", "默认用应用自带的 Inter 与思源黑体，不受系统字体主题影响");
        setRowCopy(readFontRow, "回复字体", "Antigravity 回复正文的字体");
        setRowCopy(fontsBlock.headerRow(), "导入的字体", "支持 ttf / otf / woff / woff2（≤ 40 MB，最多 10 个），导入后在上方「自选…」启用"); importFontBtn.setText(NativeTheme.t("导入字体…"));
        setRowCopy(fsRow, "正文字号", "对话和输入框里的字"); fsSeg.setOptions(toSegOptions(SettingsGeneralModels.FONT_SIZE_OPTIONS));
        setRowCopy(msgActsBlock.headerRow(), "消息下面的按钮", "点一下切换显示或隐藏，用不上的可以藏起来"); msgActsResetBtn.setText(NativeTheme.t("恢复默认"));
        setRowCopy(topbarBlock.headerRow(), "顶栏按钮", "可设为常驻、收进「⋯」或隐藏，拖动左侧把手排序"); topbarResetBtn.setText(NativeTheme.t("恢复默认"));
        setRowCopy(navPinsRow, "侧栏常驻项", "其余收在「更多」里"); navPinsBtn.setText(NativeTheme.t("编辑"));
        setRowCopy(motionRow, "界面动效", "侧栏、菜单、整页的进出和完成提示；跟随系统时，系统开了「减少动态效果」就不放"); motionSeg.setOptions(toSegOptions(SettingsGeneralModels.MOTION_OPTIONS));
        setRowCopy(foldRow, "折叠屏适配（实验）", "展开时按折痕分栏，侧栏、对话、右侧窗格各占一扇；半开时弹窗不压折痕，立在桌上时输入框放到下半屏");
        foldSeg.setOptions(List.of(new FormControlsKit.SegmentedBar.Option("1", NativeTheme.t("开")), new FormControlsKit.SegmentedBar.Option("0", NativeTheme.t("关"))));
        setRowCopy(enterRow, "回车键", "手机键盘没有 Shift，想多行输入就选换行");
    }

    private void syncFromPrefs() {
        SettingsGeneralModels.LangOption lo = SettingsGeneralModels.findLanguage(SettingsGeneralModels.normalizeLangPref(UiPrefsStore.getString(appCtx, "ccapp.lang", "auto")));
        langBtn.setText(lo == null ? NativeTheme.t("跟随系统") : lo.nativeName());
        curProfile = SettingsGeneralModels.ProfileData.parse(UiPrefsStore.getString(appCtx, "cc.profile", ""));
        syncingProfileInput = true; if (!profileNameEdit.hasFocus()) profileNameEdit.setText(curProfile.name()); syncingProfileInput = false; renderProfileAvatar();
        ThemePrefs tp = ThemePrefs.read(appCtx);
        skinSeg.setSelected(tp.skin); modeSeg.setSelected(tp.mode); gcSeekBar.setProgress(UiPrefsStore.getGcPaper(appCtx)); syncGcPaperVisibility(); syncFontBars(tp); fsSeg.setSelected(tp.fs);
        Map<String, Object> uiMap = UiPrefsCodec.parseUiMap(UiPrefsStore.getUiJson(appCtx));
        curMsgActs = SettingsGeneralModels.MsgActsConfig.parse(uiMap.get("msgActs")); topbarWidget.setConfig(SettingsGeneralModels.TopbarConfig.parse(uiMap.get("topbar")));
        motionSeg.setSelected(UiPrefsCodec.normalizeMotionMode(UiPrefsStore.getString(appCtx, "cc.motion", "auto")));
        foldSeg.setSelected("0".equals(UiPrefsStore.getString(appCtx, "cc_lay_fold", "1")) ? "0" : "1");
        enterBtn.setText(NativeTheme.t("newline".equals(UiPrefsStore.getString(appCtx, "cc.enterKey", "send")) ? "换行（Ctrl + 回车或点发送键发出）" : "发送（Shift + 回车换行）"));
        renderAccentSwatches(); renderMsgActsAndFonts();
    }
    private void refreshRemoteAsync(int visit) {
        final int uiSnap = localUiGen.get();
        runIo(() -> {
            SettingsCoreClient.FontsResult fr = SettingsCoreClient.fetchFonts(appCtx);
            SettingsCoreClient.UiPrefsResult ur = SettingsCoreClient.fetchUiPrefs(appCtx);
            mainHandler.post(() -> {
                if (destroyed || !host.isCatVisible(CAT_ID, visit)) return;
                boolean themeChanged = false;
                if (fr.ok() && fr.data() != null) { userFonts = fr.data().items(); themeChanged |= reconcileMissingFonts(); }
                if (ur.ok() && ur.prefs() != null && localUiGen.get() == uiSnap && !gcDragging) { themeChanged |= reconcileRemoteUiPrefs(ur.prefs()); syncFromPrefs(); }
                else if (fr.ok() && fr.data() != null) { syncFontBars(ThemePrefs.read(appCtx)); renderMsgActsAndFonts(); }
                if (themeChanged) host.onThemePreferenceChanged();
            });
        });
    }
    private boolean reconcileMissingFonts() {
        ThemePrefs tp = ThemePrefs.read(appCtx); boolean ch = false;
        if (isMissingUserFont(tp.uifont)) { saveFontSlot("uifont", "cc"); ch = true; }
        if (isMissingUserFont(tp.readfont)) { saveFontSlot("readfont", "serif"); ch = true; }
        return ch;
    }
    private boolean isMissingUserFont(String pref) { if (pref == null || !pref.startsWith("u:")) return false; String id = pref.substring(2); for (SettingsDeviceModels.UserFontItem f : userFonts) if (f.id().equals(id)) return false; return true; }
    private boolean reconcileRemoteUiPrefs(Map<String, Object> remote) {
        Map<String, Object> prevUi = UiPrefsCodec.parseUiMap(UiPrefsStore.getUiJson(appCtx)), nextUi = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : remote.entrySet()) if (e.getKey() != null && e.getValue() != null) nextUi.put(e.getKey(), e.getValue());
        Map<String, String> prev = NativeHostBridge.readUiPrefs(appCtx);
        String prevAcc = AccentAdjuster.normalizeHex6(prev.get(ThemePrefs.KEY_ACCENT)), nextAcc = AccentAdjuster.normalizeHex6(MiniJson.str(nextUi, "accent", ""));
        String prevGc = prev.getOrDefault(ThemePrefs.KEY_GC_PAL_LIGHT, ""), nextGc = UiPrefsCodec.buildGcPalLight(UiPrefsCodec.gcPaperFromUi(nextUi));
        boolean staleScoped = nextAcc.isEmpty() && (!prev.getOrDefault(ThemePrefs.KEY_ACCENT_LIGHT, "").isEmpty() || !prev.getOrDefault(ThemePrefs.KEY_ACCENT_DARK, "").isEmpty());
        if (staleScoped) ThemePrefs.saveAccent(appCtx, "");
        UiPrefsStore.putString(appCtx, "cc.ui", JsonWriter.stringify(nextUi));
        if (!Objects.equals(prevUi.get("topbar"), nextUi.get("topbar"))) host.onUiPrefChanged("topbar", nextUi.get("topbar"));
        return !nextAcc.equals(prevAcc) || staleScoped || !nextGc.equals(prevGc);
    }
    private void addAccentSwatch(Context ctx, String key, String label) {
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = theme.dp(6), sz = theme.dp(28); iv.setPadding(pad, pad, pad, pad); iv.setClickable(true); iv.setFocusable(true); iv.setStateListAnimator(null);
        GradientDrawable bg = new GradientDrawable(); bg.setShape(GradientDrawable.OVAL); iv.setBackground(bg);
        iv.setOnClickListener(v -> { if ("custom".equals(key)) openAccentPicker(); else applyAccentHex(key); });
        accentWrap.addView(iv, new ViewGroup.LayoutParams(sz, sz)); accentSwatches.add(new AccentSwatch(key, label, iv, bg));
    }
    private void renderAccentSwatches() {
        if (theme == null) return;
        ThemePrefs tp = ThemePrefs.read(appCtx); String cur = readRawAccentSeed(), wall = NativeHostBridge.wallColor(appCtx);
        boolean isShise = theme.tokens.rules.isSoftTonal(), customOn = !cur.isEmpty() && !SettingsGeneralModels.isPresetAccent(cur);
        ThemeTokens base = ThemePalettes.forWebSkin(tp.skin, wall, theme.dark, 1f, false);
        int stOff = Math.max(1, theme.dp(1f)), stOn = theme.borderPx(2f), ring = ThemeTokens.withAlpha(theme.fg, 0x33);
        for (AccentSwatch sw : accentSwatches) {
            boolean on; int fill;
            if (sw.key.isEmpty()) {
                on = cur.isEmpty(); fill = isShise ? OklchMonet.shiseScheme(wall, theme.dark, 1f, false).accent : theme.tokens.bg3;
                sw.view.setContentDescription(NativeTheme.t(isShise ? "跟随壁纸" : "默认"));
                if (on) ThemeIcons.applyTo(sw.view, "ic_check", contrastInk(fill)); else if (!isShise) ThemeIcons.applyTo(sw.view, "ic_slash", theme.tokens.fg3Decor); else sw.view.setImageDrawable(null);
            } else if ("custom".equals(sw.key)) {
                on = customOn; fill = on ? previewAccent(cur, isShise, base.bg) : theme.tokens.bg3;
                sw.view.setContentDescription(NativeTheme.t("自定颜色")); ThemeIcons.applyTo(sw.view, "ic_color_palette", on ? contrastInk(fill) : theme.fgSub);
            } else {
                on = sw.key.equals(cur); fill = previewAccent(sw.key, isShise, base.bg); sw.view.setContentDescription(NativeTheme.t(sw.labelKey));
                if (on) ThemeIcons.applyTo(sw.view, "ic_check", contrastInk(fill)); else sw.view.setImageDrawable(null);
            }
            sw.bg.setShape(theme.tokens.rules.isHardEdge() ? GradientDrawable.RECTANGLE : GradientDrawable.OVAL);
            sw.bg.setColor(fill); sw.bg.setStroke(on ? stOn : stOff, on ? theme.fg : ring);
        }
    }
    private String readRawAccentSeed() { String raw = AccentAdjuster.normalizeHex6(NativeHostBridge.readUiPrefs(appCtx).get(ThemePrefs.KEY_ACCENT)); return !raw.isEmpty() ? raw : AccentAdjuster.normalizeHex6(MiniJson.str(UiPrefsCodec.parseUiMap(UiPrefsStore.getUiJson(appCtx)), "accent", "")); }
    private int previewAccent(String hex, boolean isShise, int baseBg) { return isShise ? OklchMonet.shiseScheme(hex, theme.dark, 1f, false).accent : AccentAdjuster.readableColor(ThemeTokens.parseHex(hex), baseBg, 4.5); }
    private void renderMsgActsAndFonts() { GeneralDialogsHelper.renderMsgActsBox(msgActsBox, theme, curMsgActs, (isUser, act) -> commitMsgActs(curMsgActs.toggle(isUser, act))); GeneralDialogsHelper.renderImportedFontsBox(fontsListBox, theme, userFonts, this::confirmDeleteFont); }
    // ── Actions & Persistence ────────────────────────────────────────────────
    private void openLanguagePicker() {
        String cur = SettingsGeneralModels.normalizeLangPref(UiPrefsStore.getString(appCtx, "ccapp.lang", "auto"));
        List<GeneralDialogsHelper.ChoiceItem> items = new ArrayList<>(SettingsGeneralModels.LANGUAGES.size() + 1);
        items.add(new GeneralDialogsHelper.ChoiceItem("auto", NativeTheme.t("跟随系统"), ""));
        for (SettingsGeneralModels.LangOption l : SettingsGeneralModels.LANGUAGES) items.add(new GeneralDialogsHelper.ChoiceItem(l.code(), l.nativeName(), ""));
        showTrackedDialog(onDis -> GeneralDialogsHelper.showChoiceDialog(getContext(), theme, NativeTheme.t("语言"), items, cur, code -> { String norm = SettingsGeneralModels.normalizeLangPref(code); UiPrefsStore.putString(appCtx, "ccapp.lang", norm); NativeHostBridge.setLang(norm); host.onLanguageChanged(norm); }, onDis));
    }
    private void openEnterKeyPicker() {
        String cur = "newline".equals(UiPrefsStore.getString(appCtx, "cc.enterKey", "send")) ? "newline" : "send";
        List<GeneralDialogsHelper.ChoiceItem> items = new ArrayList<>(2);
        for (SettingsGeneralModels.ChoiceOption o : SettingsGeneralModels.ENTER_KEY_OPTIONS) items.add(new GeneralDialogsHelper.ChoiceItem(o.value(), NativeTheme.t(o.label()), ""));
        showTrackedDialog(onDis -> GeneralDialogsHelper.showChoiceDialog(getContext(), theme, NativeTheme.t("回车键"), items, cur, val -> { String norm = "newline".equals(val) ? "newline" : "send"; UiPrefsStore.putString(appCtx, "cc.enterKey", norm); enterBtn.setText(NativeTheme.t("newline".equals(norm) ? "换行（Ctrl + 回车或点发送键发出）" : "发送（Shift + 回车换行）")); }, onDis));
    }
    private void saveWebTheme(ThemePrefs next) { UiPrefsStore.putString(appCtx, "ccapp.theme", next.encodeWebThemePref()); host.onThemePreferenceChanged(); }
    private void commitGcPaper(int rawVal) { int v = Math.max(0, Math.min(100, rawVal)); localUiGen.incrementAndGet(); UiPrefsStore.setGcPaper(appCtx, v, true); saveUiPrefRemote("gcPaper", v == UiPrefsCodec.DEFAULT_GC_PAPER ? null : v); host.onThemePreferenceChanged(); }
    private void openAccentPicker() { showTrackedDialog(onDis -> GeneralDialogsHelper.showAccentPicker(getContext(), theme, readRawAccentSeed(), this::applyAccentHex, onDis)); }
    private void applyAccentHex(String rawHex) { String norm = SettingsGeneralModels.normalizeHex6(rawHex); ThemePrefs.saveAccent(appCtx, norm); persistUiPatch("accent", norm.isEmpty() ? null : norm); host.onThemePreferenceChanged(); renderAccentSwatches(); }
    private void openFontPicker(String slot) {
        ThemePrefs tp = ThemePrefs.read(appCtx);
        GeneralDialogsHelper.FontPickerCallback cb = new GeneralDialogsHelper.FontPickerCallback() {
            @Override public void onSelect(String prefVal) { applyFontSlot(slot, prefVal); }
            @Override public void onRequestImport(String slotKey) { startFontImport(slotKey); }
            @Override public void onRequestDelete(SettingsDeviceModels.UserFontItem item) { confirmDeleteFont(item); }
        };
        showTrackedDialog(onDis -> GeneralDialogsHelper.showFontPicker(getContext(), theme, slot, "uifont".equals(slot) ? tp.uifont : tp.readfont, userFonts, cb, d -> { onDis.accept(d); if (!destroyed) syncFontBars(ThemePrefs.read(appCtx)); }));
    }
    private void saveFontSlot(String slot, String prefVal) { if ("uifont".equals(slot)) { ThemePrefs.saveUiFont(appCtx, prefVal); UiPrefsStore.putString(appCtx, "ccapp.uifont", prefVal); } else { ThemePrefs.saveReadFont(appCtx, prefVal); UiPrefsStore.putString(appCtx, "ccapp.readfont", prefVal); } }
    private void applyFontSlot(String slot, String prefVal) { saveFontSlot(slot, prefVal); syncFontBars(ThemePrefs.read(appCtx)); host.onThemePreferenceChanged(); }
    private void startFontImport(String slotKey) {
        final int eGen = enterGen;
        host.pickFiles("*/*", false, uris -> {
            if (destroyed || eGen != enterGen || uris == null || uris.length == 0 || uris[0] == null) return;
            Uri uri = uris[0]; String name = NativeHostBridge.readContentDisplayName(appCtx, uri); host.toast(NativeTheme.f("正在导入 {0}…", name));
            runIo(() -> {
                SettingsCoreClient.FontUploadResult up = SettingsCoreClient.uploadFont(appCtx, uri, name, GeneralDialogsHelper.FONT_CACHE_SINK);
                SettingsCoreClient.FontsResult list = up.ok() ? SettingsCoreClient.fetchFonts(appCtx) : null;
                mainHandler.post(() -> {
                    if (destroyed) return;
                    if (!up.ok() || up.font() == null) { host.toast(NativeTheme.f("导入失败：{0}", up.error())); return; }
                    boolean same = eGen == enterGen; if (same && list != null && list.ok() && list.data() != null) userFonts = list.data().items();
                    if (!slotKey.isEmpty()) applyFontSlot(slotKey, "u:" + up.font().id());
                    host.toast(up.duplicate() ? NativeTheme.f("这个字体已经导入过了：{0}", up.font().name()) : NativeTheme.f("已导入 {0}", up.font().name()));
                    if (same) { syncFontBars(ThemePrefs.read(appCtx)); renderMsgActsAndFonts(); }
                });
            });
        });
    }
    private void confirmDeleteFont(SettingsDeviceModels.UserFontItem item) {
        ThemePrefs tp = ThemePrefs.read(appCtx); String pref = "u:" + item.id();
        String msg = (pref.equals(tp.uifont) || pref.equals(tp.readfont)) ? NativeTheme.f("删除字体 {0}？正在用它的地方会换回默认字体。", item.name()) : NativeTheme.f("删除字体 {0}？", item.name());
        showTrackedDialog(onDis -> GeneralDialogsHelper.showConfirmDialog(getContext(), theme, NativeTheme.t("删除"), msg, NativeTheme.t("删除"), true, () -> performDeleteFont(item), onDis));
    }
    private void performDeleteFont(SettingsDeviceModels.UserFontItem item) {
        final int eGen = enterGen;
        runIo(() -> {
            SettingsCoreClient.OpResult del = SettingsCoreClient.deleteFont(appCtx, item.id(), GeneralDialogsHelper.FONT_CACHE_SINK);
            SettingsCoreClient.FontsResult list = del.ok() ? SettingsCoreClient.fetchFonts(appCtx) : null;
            mainHandler.post(() -> {
                if (destroyed) return;
                if (!del.ok()) { host.toast(NativeTheme.f("删除失败：{0}", del.message())); return; }
                boolean same = eGen == enterGen; if (same && list != null && list.ok() && list.data() != null) userFonts = list.data().items();
                String pref = "u:" + item.id(); ThemePrefs tp = ThemePrefs.read(appCtx); boolean reset = false;
                if (pref.equals(tp.uifont)) { saveFontSlot("uifont", "cc"); reset = true; }
                if (pref.equals(tp.readfont)) { saveFontSlot("readfont", "serif"); reset = true; }
                if (reset) host.onThemePreferenceChanged();
                host.toast(NativeTheme.t("已删除")); if (same) { syncFontBars(ThemePrefs.read(appCtx)); renderMsgActsAndFonts(); }
            });
        });
    }
    private void startAvatarPick() {
        final int eGen = enterGen;
        host.pickFiles("image/*", false, uris -> {
            if (destroyed || eGen != enterGen || uris == null || uris.length == 0 || uris[0] == null) return;
            Uri uri = uris[0];
            runIo(() -> {
                Bitmap bmp = GeneralDialogsHelper.decodeAvatarBitmapSafely(appCtx, uri);
                if (destroyed) { recycleSafe(bmp); return; }
                mainHandler.post(() -> {
                    if (destroyed || eGen != enterGen) { recycleSafe(bmp); return; }
                    if (bmp == null) { host.toast(NativeTheme.t("读不了这张图片")); return; }
                    if (panePaused) { clearPendingAvatar(); pendingAvatarBmp = bmp; } else openAvatarCropper(bmp);
                });
            });
        });
    }
    private void openAvatarCropper(Bitmap bmp) { showTrackedDialog(onDis -> GeneralDialogsHelper.showAvatarCropper(getContext(), theme, bmp, dataUrl -> saveProfile(curProfile.name(), dataUrl), onDis)); }
    private void clearPendingAvatar() { Bitmap b = pendingAvatarBmp; pendingAvatarBmp = null; recycleSafe(b); }
    private void commitNickname() { String clean = SettingsGeneralModels.sanitizeProfileName(profileNameEdit.getText() == null ? "" : profileNameEdit.getText().toString()); if (!clean.equals(curProfile.name())) saveProfile(clean, curProfile.avatarDataUrl()); }
    private void resetProfile() { curProfile = SettingsGeneralModels.ProfileData.EMPTY; syncingProfileInput = true; profileNameEdit.setText(""); syncingProfileInput = false; UiPrefsStore.remove(appCtx, "cc.profile"); host.onProfileChanged("{}"); renderProfileAvatar(); }
    private void saveProfile(String name, String avDataUrl) { curProfile = new SettingsGeneralModels.ProfileData(name, avDataUrl); String json = curProfile.toJson(); if (curProfile.isEmpty()) UiPrefsStore.remove(appCtx, "cc.profile"); else UiPrefsStore.putString(appCtx, "cc.profile", json); host.onProfileChanged(json); renderProfileAvatar(); }
    private void commitMsgActs(SettingsGeneralModels.MsgActsConfig next) { if (next != null) { curMsgActs = next; persistUiPatch("msgActs", next.toUiPatchValue()); renderMsgActsAndFonts(); } }
    private void commitTopbar(SettingsGeneralModels.TopbarConfig next) { if (next != null) { topbarWidget.setConfig(next); persistUiPatch("topbar", next.toUiPatchValue()); } }
    private void persistUiPatch(String key, Object val) { localUiGen.incrementAndGet(); UiPrefsStore.updateUiField(appCtx, key, val); host.onUiPrefChanged(key, val); saveUiPrefRemote(key, val); }
    private void saveUiPrefRemote(String key, Object val) { Map<String, Object> p = new LinkedHashMap<>(); p.put(key, val); runIo(() -> SettingsCoreClient.saveUiPrefs(appCtx, p)); }
    // ── Small Helpers ────────────────────────────────────────────────────────
    private void renderProfileAvatar() { avatarInitialTv.setText(curProfile.initial("", NativeHostBridge.appLabel())); String url = curProfile.avatarDataUrl(); if (url.equals(lastAvatarDataUrl)) return; lastAvatarDataUrl = url; swapAvatarBitmap(url.isEmpty() ? null : GeneralDialogsHelper.decodeAvatarDataUrl(url)); }
    private void swapAvatarBitmap(Bitmap next) {
        Bitmap old = curAvatarBmp; curAvatarBmp = next;
        if (next != null) { avatarIv.setImageBitmap(next); avatarIv.setVisibility(VISIBLE); avatarInitialTv.setVisibility(GONE); }
        else { avatarIv.setImageDrawable(null); avatarIv.setVisibility(GONE); avatarInitialTv.setVisibility(VISIBLE); }
        if (old != next) recycleSafe(old);
    }
    private void styleProfileAndPaper() {
        SkinRules r = theme.tokens.rules;
        avatarBg.setCornerRadius(theme.dpF(r.isHardEdge() ? 0f : 20f)); avatarBg.setColor(r.isHardEdge() ? theme.accent : theme.tokens.accentBtn);
        avatarBg.setStroke(r.isHardEdge() ? theme.borderPx(1.5f) : 0, theme.fg); avatarIv.invalidateOutline();
        avatarInitialTv.setTextColor(theme.tokens.onAccent); avatarInitialTv.setTypeface(theme.uiBoldTypeface);
        profileNameBg.setColor(SkinPageMetrics.inputBgColor(theme.tokens, theme.dark)); profileNameBg.setCornerRadius(theme.dpF(r.isHardEdge() ? 0f : 10f));
        profileNameBg.setStroke(theme.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? theme.fg : theme.border);
        profileNameEdit.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7)); profileNameEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14f));
        profileNameEdit.setTypeface(theme.uiTypeface); profileNameEdit.setTextColor(theme.fg); profileNameEdit.setHintTextColor(theme.tokens.fg3Decor); FormControlsKit.applyAccentCursor(profileNameEdit, theme);
        gcWhiteTv.setTextColor(theme.fgMuted); gcWhiteTv.setTypeface(theme.uiTypeface); gcYellowTv.setTextColor(theme.fgMuted); gcYellowTv.setTypeface(theme.uiTypeface);
        gcSeekBar.setProgressTintList(ColorStateList.valueOf(theme.accent)); gcSeekBar.setThumbTintList(ColorStateList.valueOf(theme.accent));
    }
    private void syncGcPaperVisibility() { int vis = (theme != null && theme.tokens.rules.isHardEdge() && !theme.dark) ? VISIBLE : GONE; gcPaperRow.setVisibility(vis); if (gcPaperDivider != null) gcPaperDivider.setVisibility(vis); }
    private void syncFontBars(ThemePrefs tp) { syncFontSlotBar("uifont", uiFontSeg, tp.uifont); syncFontSlotBar("readfont", readFontSeg, tp.readfont); }
    private void syncFontSlotBar(String slot, FormControlsKit.SegmentedBar bar, String curPref) {
        List<SettingsGeneralModels.ChoiceOption> base = "uifont".equals(slot) ? SettingsGeneralModels.UI_FONT_OPTIONS : SettingsGeneralModels.READ_FONT_OPTIONS;
        String custom = NativeTheme.t("自选…"); boolean isUser = curPref != null && curPref.startsWith("u:");
        if (isUser) { String id = curPref.substring(2); for (SettingsDeviceModels.UserFontItem f : userFonts) if (f.id().equals(id)) { custom = f.name(); break; } }
        List<FormControlsKit.SegmentedBar.Option> opts = new ArrayList<>(base.size() + 1);
        for (SettingsGeneralModels.ChoiceOption o : base) opts.add(new FormControlsKit.SegmentedBar.Option(o.value(), NativeTheme.t(o.label())));
        opts.add(new FormControlsKit.SegmentedBar.Option("pick", custom)); bar.setOptions(opts); bar.setSelected(isUser ? "pick" : curPref);
    }
    private FormControlsKit.SettingRow addRow(PageShellKit.CardList card, View ctrl, boolean compact) { FormControlsKit.SettingRow r = new FormControlsKit.SettingRow(getContext(), theme, "", null, ctrl); r.setCompactControl(compact); settingRows.add(r); card.addRow(r); return r; }
    private FormControlsKit.SettingBlock addBlock(PageShellKit.CardList card, View headerCtrl) { FormControlsKit.SettingBlock b = new FormControlsKit.SettingBlock(getContext(), theme, "", null); if (headerCtrl != null) { b.headerRow().setControl(headerCtrl); b.headerRow().setCompactControl(true); } settingBlocks.add(b); card.addRow(b); return b; }
    private FormControlsKit.SegmentedBar segBar(Context ctx, Consumer<String> onSelect) { FormControlsKit.SegmentedBar s = new FormControlsKit.SegmentedBar(ctx, theme); s.setOnSelect(onSelect); segBars.add(s); return s; }
    private TextView ghostBtn(Context ctx, Runnable cb) { TextView b = PageShellKit.StyledButton.makeButton(ctx, theme, "", "ghost", true, cb); ghostBtns.add(b); return b; }
    private static void setRowCopy(FormControlsKit.SettingRow r, String tKey, String dKey) { r.setTitle(NativeTheme.t(tKey)); r.setDescription(dKey == null ? null : NativeTheme.t(dKey)); }
    private void showTrackedDialog(Function<Consumer<FormControlsKit.GoldenDialog>, FormControlsKit.GoldenDialog> factory) { dismissActiveDialog(); FormControlsKit.GoldenDialog dlg = factory.apply(this::clearActiveDialog); if (dlg != null) activeDialog = dlg; }
    private void clearActiveDialog(FormControlsKit.GoldenDialog dlg) { if (activeDialog == dlg) activeDialog = null; }
    private void dismissActiveDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) { try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ } } }
    private void runIo(Runnable t) { if (!destroyed) { try { io.execute(t); } catch (RejectedExecutionException ignored) { /* 销毁阶段忽略异步任务 */ } } }
    private static int contrastInk(int bg) { return ThemeTokens.contrastRatio(0xFFFFFFFF, bg) >= ThemeTokens.contrastRatio(0xFF141414, bg) ? 0xFFFFFFFF : 0xFF141414; }
    private static List<FormControlsKit.SegmentedBar.Option> toSegOptions(List<SettingsGeneralModels.ChoiceOption> src) { List<FormControlsKit.SegmentedBar.Option> out = new ArrayList<>(src.size()); for (SettingsGeneralModels.ChoiceOption o : src) out.add(new FormControlsKit.SegmentedBar.Option(o.value(), NativeTheme.t(o.label()))); return out; }
    private static void recycleSafe(Bitmap b) { if (b != null && !b.isRecycled()) b.recycle(); }
    private static List<FormControlsKit.SegmentedBar.Option> buildSkinOptions() { List<FormControlsKit.SegmentedBar.Option> out = new ArrayList<>(ThemePalettes.WEB_SKINS.length); for (String key : ThemePalettes.WEB_SKINS) { SkinRules r = SkinRules.forSkin(key); out.add(new FormControlsKit.SegmentedBar.Option(key, NativeTheme.t(r.isSoftTonal() ? "拾色" : (r.isPaper() ? "原生" : (r.isMinimal() ? "求索" : (r.isCrispMono() ? "逐月" : "构成")))))); } return out; }
    private record AccentSwatch(String key, String labelKey, ImageView view, GradientDrawable bg) {}
}
