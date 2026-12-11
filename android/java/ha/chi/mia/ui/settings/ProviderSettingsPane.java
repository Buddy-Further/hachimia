package ha.chi.mia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.SettingsProviderModels.ProviderEntry;
import ha.chi.mia.ui.model.SettingsProviderModels.ProvidersData;
import ha.chi.mia.ui.net.SettingsProviderClient;
import ha.chi.mia.ui.net.SettingsProviderClient.ModelOption;
import ha.chi.mia.ui.net.SettingsProviderClient.ModelsCatalog;
import ha.chi.mia.ui.net.SettingsProviderClient.ProviderSettingsSnapshot;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** 原生「设置 → 接口与型号」分类面板（catId = "provider"）。 */
public final class ProviderSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private record PickOpt(String value, String label) {}

    private final SettingsHost host; private final ScrollView scrollView; private final PageShellKit.PageWrap pageWrap;
    private final PageShellKit.SectionHeader sectionHeader; private final PageShellKit.CardList providerHeadCard, modelCard;
    private final FormControlsKit.SettingRow providerRow, provShowRow, modelRow, effortRow, titleModelRow;
    private final PickerButton providerBtn, modelBtn, titleModelBtn; private final TextView provMoreBtn;
    private final FrameLayout provCardHost; private final ProviderLoginCard loginCard; private final ProviderKeyCard keyCard;
    private final FormControlsKit.ToggleSwitch provShowSwitch; private final FormControlsKit.SegmentedBar effortBar;
    private final AutoCompactSliderView acSlider; private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> daemon("hachimia-set-prov", r));
    private final ExecutorService saveIo = Executors.newSingleThreadExecutor(r -> daemon("hachimia-set-prov-save", r));
    private final Map<String, Integer> saveGens = new LinkedHashMap<>(); private Set<String> hiddenDraft;
    private NativeTheme theme; private ProvidersData providersData = ProvidersData.EMPTY;
    private ModelsCatalog modelsCatalog = ModelsCatalog.EMPTY; private ProviderSettingsSnapshot settings = ProviderSettingsSnapshot.EMPTY;
    private String provViewId = "", migratedFromShown = "", provErr = "", modelsErr = ""; private Boolean provOpen;
    private PopupWindow activePopup; private FormControlsKit.GoldenDialog activeDialog;
    private int activeVisit, providersSeq, modelsSeq, settingsSeq, saveGen, savePending;
    private boolean visible, paused, settingsLoaded, switchingProvider; private volatile boolean destroyed;

    public ProviderSettingsPane(Context ctx, NativeTheme t, SettingsHost host) {
        super(ctx); this.theme = t; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, t, SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        LinearLayout body = pageWrap.content();
        sectionHeader = new PageShellKit.SectionHeader(ctx, t, "ic_plug", 0, "", null); body.addView(sectionHeader);

        providerHeadCard = new PageShellKit.CardList(ctx, t); LinearLayout provCtrl = ProviderLoginCard.hBox(ctx);
        providerBtn = new PickerButton(ctx, t, v -> openProviderPicker());
        provMoreBtn = PageShellKit.StyledButton.makeButton(ctx, t, "", "ghost", true, this::toggleProvCard);
        provCtrl.addView(providerBtn, new LinearLayout.LayoutParams(WC, WC, 1f)); provCtrl.addView(provMoreBtn, ProviderLoginCard.mlp(WC, WC, t.dp(6), 0, 0, 0));
        providerRow = new FormControlsKit.SettingRow(ctx, t, "", "", provCtrl); providerHeadCard.addRow(providerRow);
        body.addView(providerHeadCard, ProviderLoginCard.mlp(MP, WC, 0, 0, 0, t.dp(10)));

        provCardHost = new FrameLayout(ctx); provCardHost.setClipChildren(false); provCardHost.setClipToPadding(false); provCardHost.setVisibility(GONE);
        CardBridge bridge = new CardBridge();
        loginCard = new ProviderLoginCard(ctx, t, host, bridge); keyCard = new ProviderKeyCard(ctx, t, host, bridge);
        loginCard.setVisibility(GONE); keyCard.setVisibility(GONE);
        provCardHost.addView(loginCard, new FrameLayout.LayoutParams(MP, WC)); provCardHost.addView(keyCard, new FrameLayout.LayoutParams(MP, WC));
        body.addView(provCardHost, ProviderLoginCard.mlp(MP, WC, 0, 0, 0, t.dp(12)));

        modelCard = new PageShellKit.CardList(ctx, t);
        provShowSwitch = new FormControlsKit.ToggleSwitch(ctx, t); provShowSwitch.setOnCheckedChange(this::onProvShowToggled);
        provShowRow = new FormControlsKit.SettingRow(ctx, t, "", "", provShowSwitch); provShowRow.setClampDescription(true); modelCard.addRow(provShowRow);
        modelBtn = new PickerButton(ctx, t, v -> openModelPicker());
        modelRow = new FormControlsKit.SettingRow(ctx, t, "", "", modelBtn); modelRow.setClampDescription(true); modelCard.addRow(modelRow);
        effortBar = new FormControlsKit.SegmentedBar(ctx, t); effortBar.setOnSelect(lv -> saveSettingsPatch("effort", mapOf("effort", lv), this::paintEffort, this::paintEffort));
        effortRow = new FormControlsKit.SettingRow(ctx, t, "", "", effortBar); effortRow.setClampDescription(true); modelCard.addRow(effortRow);
        titleModelBtn = new PickerButton(ctx, t, v -> openTitleModelPicker());
        titleModelRow = new FormControlsKit.SettingRow(ctx, t, "", "", titleModelBtn); titleModelRow.setClampDescription(true); modelCard.addRow(titleModelRow);
        acSlider = new AutoCompactSliderView(ctx, t); acSlider.setCallbacks(this::onAutoCompactCommitted, msg -> { if (host != null) host.toast(msg); });
        modelCard.addRow(acSlider); body.addView(modelCard, new LinearLayout.LayoutParams(MP, WC));
        syncStaticCopy(); applyTheme(t);
    }

    @Override public String catId() { return "provider"; }
    @Override public View asView() { return this; }
    @Override public void onEnter(int visitToken, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return; visible = true; paused = false; activeVisit = visitToken;
        loadAll(false); if (loginCard.getVisibility() == VISIBLE) loginCard.resumePollingIfPending();
    }
    @Override public void onLeave() { visible = false; paused = false; loginCard.pausePolling(); dismissOverlays(); }
    @Override public void onPause() { paused = true; loginCard.pausePolling(); }
    @Override public void onResume(int visitToken) {
        paused = false; activeVisit = visitToken;
        if (visible && !destroyed && isCatVisible(visitToken)) { loadAll(false); if (loginCard.getVisibility() == VISIBLE) loginCard.resumePollingIfPending(); }
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) loginCard.pausePolling();
        else if (visible && !paused && !destroyed && isCatVisible(activeVisit) && loginCard.getVisibility() == VISIBLE) loginCard.resumePollingIfPending();
    }
    @Override public void onQuotaSignal() {
        if (!visible || paused || destroyed) return;
        ProviderEntry p = viewedProvider(); if (p == null) return;
        if (p.supportsLogin()) loginCard.refreshQuota(false); else if (p.supportsBilling()) keyCard.refreshBilling(false);
    }
    @Override public boolean onBackPressed() {
        if (activePopup != null && activePopup.isShowing()) { dismissPopup(); return true; }
        if (activeDialog != null && activeDialog.isShowing()) { dismissDialog(); return true; }
        return false;
    }
    @Override public void applyTheme(NativeTheme next) {
        if (next == null) return; theme = next;
        setBackgroundColor(SkinPageMetrics.pageBgColor(next.tokens, next.dark));
        pageWrap.applyTheme(next); sectionHeader.applyTheme(next); providerHeadCard.applyTheme(next); modelCard.applyTheme(next);
        providerRow.applyTheme(next); provShowRow.applyTheme(next); modelRow.applyTheme(next); effortRow.applyTheme(next); titleModelRow.applyTheme(next);
        providerBtn.applyTheme(next); modelBtn.applyTheme(next); titleModelBtn.applyTheme(next);
        PageShellKit.StyledButton.styleButton(provMoreBtn, next, "ghost", true);
        provShowSwitch.applyTheme(next); effortBar.applyTheme(next); acSlider.applyTheme(next); loginCard.applyTheme(next); keyCard.applyTheme(next);
    }
    @Override public void onLanguageChanged() {
        if (destroyed) return; syncStaticCopy(); paintProviderHeader(); paintProvShow(); paintModels(false); paintEffort(); paintTitleModel();
        acSlider.syncCopy(); loginCard.syncCopy(); keyCard.syncCopy();
    }
    @Override public void destroy() {
        destroyed = true; visible = false; loginCard.destroy(); keyCard.destroy();
        dismissOverlays(); mainHandler.removeCallbacksAndMessages(null); io.shutdownNow(); saveIo.shutdownNow();
    }

    private void syncStaticCopy() {
        sectionHeader.setTitle(NativeTheme.t("接口与型号")); provShowRow.setTitle(NativeTheme.t("在模型选单里显示"));
        provShowRow.setDescription(NativeTheme.t("关闭后从输入栏模型选单隐藏，保留配置与密钥"));
        effortRow.setTitle(NativeTheme.t("思考强度（thought_level）")); effortRow.setDescription(NativeTheme.t("档位越高思考越久。这是默认值；单个会话在输入栏下面另选"));
        titleModelRow.setTitle(NativeTheme.t("自动起名")); titleModelRow.setDescription(NativeTheme.t("首轮回复后自动生成会话标题（消耗少量 token，可指定轻量模型）"));
    }
    private void loadAll(boolean refreshModels) { loadSettings(); loadProviders(false, false, false); loadModels(refreshModels, false); }
    private void loadSettings() {
        if (destroyed) return; final int seq = ++settingsSeq, visit = activeVisit, genAtStart = saveGen;
        final boolean busyAtStart = savePending > 0; final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            SettingsProviderClient.SettingsResult res = SettingsProviderClient.fetchProviderSettings(appCtx);
            mainHandler.post(() -> {
                if (destroyed || seq != settingsSeq || !isCatVisible(visit) || busyAtStart || genAtStart != saveGen || !res.ok() || res.settings() == null) return;
                settings = res.settings(); settingsLoaded = true; paintProvShow(); paintEffort(); paintTitleModel();
                acSlider.bind(modelsCatalog.contextWindow(), effectiveAcWindow(), modelsCatalog.compactDefault(), modelsCatalog.acpMode(), false);
            });
        });
    }

    private void loadProviders(boolean forceResetKeyForm, boolean thenTest, boolean forceTest) {
        if (destroyed) return;
        final int seq = ++providersSeq, visit = activeVisit; final Context appCtx = getContext().getApplicationContext();
        if (providersData.providers().isEmpty()) { providerRow.setTitle(NativeTheme.t("接口")); providerRow.setDescription(NativeTheme.t("正在读取…")); }
        execIo(() -> {
            SettingsProviderClient.ProvidersResult res = SettingsProviderClient.fetchProviders(appCtx);
            mainHandler.post(() -> {
                if (destroyed || seq != providersSeq || !isCatVisible(visit)) return;
                if (!res.ok() || res.data() == null) { provErr = res.error().isEmpty() ? "?" : res.error(); paintProviderHeader(); return; }
                provErr = ""; providersData = res.data();
                ProviderEntry active = providersData.activeEntry(); String mig = providersData.migratedFrom();
                if (!mig.isEmpty() && !mig.equals(migratedFromShown) && host != null) {
                    migratedFromShown = mig;
                    String nm = active != null ? active.localizedLabel(ProviderLoginCard.isEn()) : providersData.activeId();
                    host.toast("local".equals(mig) ? NativeTheme.f("端侧小模型已下线，已自动切回 {0}。", nm)
                        : NativeTheme.f("检测到旧接口（{0}）已下线，已自动切回 {1}。", mig, nm));
                }
                if (provViewId.isEmpty() || providersData.find(provViewId) == null) provViewId = providersData.activeId();
                paintProviderHeader(); paintProvShow(); renderProviderCard(forceResetKeyForm);
                if (thenTest) { ProviderEntry p = viewedProvider(); if (p != null && !p.supportsLogin() && (p.hasKey() || forceTest)) keyCard.runTestConnection(); }
            });
        });
    }

    private void loadModels(boolean refresh, boolean forceAcInput) {
        if (destroyed) return;
        final int seq = ++modelsSeq, visit = activeVisit; final Context appCtx = getContext().getApplicationContext();
        execIo(() -> {
            SettingsProviderClient.ModelsResult res = SettingsProviderClient.fetchModels(appCtx, "", refresh);
            mainHandler.post(() -> {
                if (destroyed || seq != modelsSeq || !isCatVisible(visit)) return;
                if (!res.ok() || res.catalog() == null) { modelsErr = res.error().isEmpty() ? "?" : res.error(); paintModels(forceAcInput); return; }
                modelsErr = ""; modelsCatalog = res.catalog();
                paintModels(forceAcInput); paintEffort(); paintTitleModel();
            });
        });
    }

    private void paintProviderHeader() {
        List<ProviderEntry> list = providersData.providers(); boolean en = ProviderLoginCard.isEn();
        providerRow.setTitle(list.isEmpty() ? NativeTheme.t("接口") : (NativeTheme.t("接口") + " · " + NativeTheme.f("{0} 个", list.size())));
        if (!provErr.isEmpty()) providerRow.setDescription(NativeTheme.f("读取接口清单失败：{0}", provErr));
        else { ProviderEntry act = providersData.activeEntry(); String nm = act != null ? act.localizedLabel(en) : providersData.activeId(); providerRow.setDescription(nm.isEmpty() ? NativeTheme.t("正在读取…") : NativeTheme.f("当前在用：{0}", nm)); }
        ProviderEntry view = viewedProvider(); providerBtn.setLabel(view != null ? providerOptionLabel(view, en) : "—"); providerBtn.setEnabled(!list.isEmpty()); foldProvCard();
    }

    private void toggleProvCard() { provOpen = provCardHost.getVisibility() != VISIBLE; foldProvCard(); }
    private void foldProvCard() {
        ProviderEntry p = viewedProvider(); boolean open = p != null && (provOpen == null ? p.autoExpanded() : provOpen.booleanValue());
        provCardHost.setVisibility(open ? VISIBLE : GONE); provMoreBtn.setVisibility(p != null ? VISIBLE : GONE);
        provMoreBtn.setText(NativeTheme.t(open ? "收起" : "详情"));
    }
    private void renderProviderCard(boolean forceResetKeyForm) {
        ProviderEntry p = viewedProvider(); foldProvCard();
        if (p == null) { loginCard.pausePolling(); loginCard.setVisibility(GONE); keyCard.setVisibility(GONE); return; }
        if (p.supportsLogin()) { keyCard.setVisibility(GONE); loginCard.setVisibility(VISIBLE); loginCard.bind(p, false); }
        else { loginCard.pausePolling(); loginCard.setVisibility(GONE); keyCard.setVisibility(VISIBLE); keyCard.bind(p, forceResetKeyForm); }
    }
    private void paintProvShow() {
        ProviderEntry p = viewedProvider(); provShowRow.setVisibility(p != null ? VISIBLE : GONE); if (p == null) return;
        boolean hidden = hiddenDraft != null ? hiddenDraft.contains(p.id()) : settings.isProviderHidden(p.id());
        provShowSwitch.setChecked(p.active() || !hidden, false); provShowSwitch.setEnabled(!p.active());
        provShowRow.setDescription(p.active() ? NativeTheme.t("正在用的接口总会列在选单里") : NativeTheme.t("关闭后从输入栏模型选单隐藏，保留配置与密钥"));
    }
    private void onProvShowToggled(boolean show) {
        ProviderEntry p = viewedProvider(); if (p == null || p.active()) { paintProvShow(); return; }
        Set<String> next = new LinkedHashSet<>(hiddenDraft != null ? hiddenDraft : settings.hiddenProviders());
        if (show) next.remove(p.id()); else next.add(p.id()); hiddenDraft = next;
        saveSettingsPatch("hiddenProviders", mapOf("hiddenProviders", new ArrayList<>(next)), this::paintProvShow, this::paintProvShow);
    }

    private void paintModels(boolean forceAcInput) {
        ModelsCatalog cat = modelsCatalog; String curId = cat.effectiveCurrentId();
        modelRow.setTitle(NativeTheme.t("模型") + " · " + NativeTheme.f("{0} 个", cat.models().size()));
        modelBtn.setLabel(modelButtonLabel(cat, curId));
        if (!modelsErr.isEmpty()) { modelRow.setDescription(NativeTheme.f("拉取模型清单失败：{0}", modelsErr)); return; }
        ModelOption cur = cat.findModel(curId);
        if (cur != null) {
            String cw = cur.contextWindow() > 0 ? (Math.round(cur.contextWindow() / 1024.0) + "k") : "—";
            String out = cur.maxOutputTokens() > 0 ? (Math.round(cur.maxOutputTokens() / 1024.0) + "k") : "—";
            modelRow.setDescription(NativeTheme.f("上下文 {0} · 输出上限 {1} · 输入 {2}", cw, out, String.join(" / ", cur.inputModalities()))
                + NativeTheme.t("｜这是默认值；单个会话在输入栏下面的模型标签里另选"));
        } else if (cat.nativeModels()) {
            String dm = cat.defaultModel().isEmpty() ? NativeTheme.t("Antigravity 内置默认") : cat.defaultModel();
            modelRow.setDescription(FormControlsKit.RichInlineText.parse(theme,
                FormControlsKit.RichInlineText.substituteSafe(NativeTheme.t("没指定模型 → <b>由 Antigravity 自己决定</b>（官方账户当前默认 <code>{0}</code>）。"), dm)
                    + NativeTheme.t("<br>上面的清单就是账户里能用的全部型号，挑一个即锁定。")));
        } else if ("openai".equals(cat.provider()) && cat.models().isEmpty()) modelRow.setDescription(NativeTheme.t("OpenAI 兼容接口还没配好，到下方配置卡片填上接口地址、模型名和 API Key 即可。"));
        else if (cat.models().isEmpty()) modelRow.setDescription(FormControlsKit.RichInlineText.parse(theme, NativeTheme.t("该厂商由 Antigravity 自己决定模型，没有可切换的清单。要指定就改 <code>ccapp-providers.json</code> 的 <code>defaultModel</code>。")));
        else modelRow.setDescription("");
        acSlider.bind(cat.contextWindow(), effectiveAcWindow(), cat.compactDefault(), cat.acpMode(), forceAcInput);
    }
    private int effectiveAcWindow() { return settingsLoaded ? settings.autoCompactWindow() : modelsCatalog.autoCompactWindow(); }
    private void paintEffort() {
        List<String> levels = modelsCatalog.effortLevels();
        List<FormControlsKit.SegmentedBar.Option> opts = new ArrayList<>(levels.size() + 1);
        opts.add(new FormControlsKit.SegmentedBar.Option("", NativeTheme.t("默认")));
        for (String lv : levels) opts.add(new FormControlsKit.SegmentedBar.Option(lv, lv));
        effortBar.setOptions(opts); String cur = settingsLoaded ? settings.effort() : modelsCatalog.effort();
        effortBar.setSelected(!cur.isEmpty() && levels.contains(cur) ? cur : "");
    }
    private void paintTitleModel() { String tv = settings.titleModel(); titleModelBtn.setLabel(tv.isEmpty() ? NativeTheme.t("跟随对话的模型") : ("off".equals(tv) ? NativeTheme.t("不自动起名") : tv)); }
    private void onAutoCompactCommitted(Integer val) {
        final int prevTok = effectiveAcWindow(); Map<String, Object> patch = mapOf("autoCompactWindow", val);
        saveSettingsPatch("autoCompactWindow", patch,
            () -> { acSlider.bind(modelsCatalog.contextWindow(), effectiveAcWindow(), modelsCatalog.compactDefault(), modelsCatalog.acpMode(), true); loadModels(false, true); },
            () -> acSlider.bind(modelsCatalog.contextWindow(), settingsLoaded ? settings.autoCompactWindow() : prevTok, modelsCatalog.compactDefault(), modelsCatalog.acpMode(), true));
    }
    private void useProvider(ProviderEntry p) {
        if (p == null || destroyed || switchingProvider) return;
        if (!p.supportsLogin() && !p.hasKey()) { if (host != null) host.toast(NativeTheme.t("先填 Key 并保存")); return; }
        switchingProvider = true; loginCard.setUseProviderBusy(true); keyCard.setUseProviderBusy(true);
        saveSettingsPatch("provider", mapOf("provider", p.id()), () -> {
            if (host != null) host.toast(NativeTheme.f("已切到 {0}（下一条消息生效）", p.localizedLabel(ProviderLoginCard.isEn())));
            loadProviders(false, false, false); loadModels(true, false);
        }, null);
    }
    private void onKeyCardChanged(String pid, boolean reset, boolean thenTest, boolean forceTest) {
        if (host != null) host.onDataMutated("/api/providers");
        loadProviders(reset, thenTest, forceTest); if (pid.equals(providersData.activeId())) loadModels(true, false);
    }
    private void onLoginStateMutated(boolean refreshModels) {
        if (host != null) host.onDataMutated("/api/providers");
        loadProviders(false, false, false); if (refreshModels) loadModels(true, false);
    }

    private void saveSettingsPatch(String key, Map<String, Object> patch, Runnable onOk, Runnable onFail) {
        if (destroyed) return;
        final int visit = activeVisit, myGen = ++saveGen; savePending++; saveGens.put(key, myGen);
        final Context appCtx = getContext().getApplicationContext();
        execSaveIo(() -> {
            SettingsProviderClient.SettingsResult res = SettingsProviderClient.saveProviderSettings(appCtx, patch);
            mainHandler.post(() -> {
                savePending = Math.max(0, savePending - 1); if (destroyed) return;
                if ("provider".equals(key)) { switchingProvider = false; loginCard.setUseProviderBusy(false); keyCard.setUseProviderBusy(false); }
                boolean latest = Integer.valueOf(myGen).equals(saveGens.get(key));
                if (latest && "hiddenProviders".equals(key)) hiddenDraft = null;
                if (!res.ok()) {
                    if (host != null) host.toast(res.error().isEmpty() ? NativeTheme.t("保存失败") : res.error());
                    if (latest && isCatVisible(visit) && onFail != null) onFail.run(); return;
                }
                if (res.settings() != null && res.settings() != ProviderSettingsSnapshot.EMPTY) { settings = res.settings(); settingsLoaded = true; }
                else applyFallbackPatch(key, patch);
                if (host != null) { host.onDataMutated("/api/settings"); if ("provider".equals(key)) host.onDataMutated("/api/providers"); else host.toast(NativeTheme.t("已保存")); }
                if (latest && isCatVisible(visit) && onOk != null) onOk.run();
            });
        });
    }
    private void applyFallbackPatch(String key, Map<String, Object> patch) {
        String ef = settings.effort(), tm = settings.titleModel(); int ac = settings.autoCompactWindow(); List<String> hp = settings.hiddenProviders();
        if ("effort".equals(key)) { ef = patch.get("effort") instanceof String s ? s : ""; settingsLoaded = true; }
        else if ("titleModel".equals(key)) tm = patch.get("titleModel") instanceof String s ? s : "";
        else if ("autoCompactWindow".equals(key)) { ac = patch.get("autoCompactWindow") instanceof Number n ? Math.max(0, n.intValue()) : 0; settingsLoaded = true; }
        else if ("hiddenProviders".equals(key) && patch.get("hiddenProviders") instanceof List<?> raw) {
            List<String> ls = new ArrayList<>(raw.size()); for (Object o : raw) if (o instanceof String s) ls.add(s); hp = ls;
        }
        settings = new ProviderSettingsSnapshot(settings.provider(), settings.model(), ef, tm, ac, hp);
    }

    private void openProviderPicker() {
        List<ProviderEntry> list = providersData.providers(); if (list.isEmpty()) return;
        boolean en = ProviderLoginCard.isEn(); List<PickOpt> opts = new ArrayList<>(list.size() + 1);
        opts.add(new PickOpt(null, en ? "Google Antigravity / Gemini" : NativeTheme.t("Google Antigravity / Gemini")));
        for (ProviderEntry p : list) opts.add(new PickOpt(p.id(), providerOptionLabel(p, en)));
        String cur = viewedProvider() != null ? viewedProvider().id() : provViewId;
        showPicker(providerBtn, opts, cur, id -> { if (id.equals(provViewId) || id.equals(cur)) return; provViewId = id; provOpen = null; paintProviderHeader(); paintProvShow(); renderProviderCard(true); });
    }
    private void openModelPicker() {
        ModelsCatalog cat = modelsCatalog; List<PickOpt> opts = new ArrayList<>();
        if (cat.nativeModels()) opts.add(new PickOpt("", nativeDefaultLabel(cat)));
        String sel = cat.current().isEmpty() ? (cat.nativeModels() ? "" : cat.effectiveCurrentId()) : cat.current();
        boolean selInList = sel.isEmpty() && cat.nativeModels();
        for (ModelOption m : cat.models()) {
            if (m.id().equals(sel)) selInList = true;
            String cw = m.contextWindow() > 0 ? (Math.round(m.contextWindow() / 1024.0) + "k") : "—";
            opts.add(new PickOpt(m.id(), m.id() + (!m.name().isEmpty() && !m.name().equals(m.id()) ? (" · " + m.name()) : "") + " · " + cw));
        }
        if (!sel.isEmpty() && !selInList) opts.add(0, new PickOpt(sel, sel + " · " + NativeTheme.t("（当前，不在厂商清单里）")));
        if (opts.isEmpty()) opts.add(new PickOpt(null, NativeTheme.t("（该厂商不提供模型清单）")));
        showPicker(modelBtn, opts, sel, picked -> {
            modelBtn.setLabel(picked.isEmpty() ? nativeDefaultLabel(cat) : picked);
            saveSettingsPatch("model", mapOf("model", picked), () -> loadModels(false, false), () -> paintModels(false));
        });
    }
    private void openTitleModelPicker() {
        List<PickOpt> opts = new ArrayList<>();
        opts.add(new PickOpt("", NativeTheme.t("跟随对话的模型"))); opts.add(new PickOpt("off", NativeTheme.t("不自动起名")));
        String tv = settings.titleModel(); boolean found = tv.isEmpty() || "off".equals(tv);
        for (ModelOption m : modelsCatalog.models()) { if (m.id().equals(tv)) found = true; opts.add(new PickOpt(m.id(), m.id())); }
        if (!found) opts.add(new PickOpt(tv, tv));
        showPicker(titleModelBtn, opts, tv, picked -> saveSettingsPatch("titleModel", mapOf("titleModel", picked), this::paintTitleModel, this::paintTitleModel));
    }

    private void showPicker(View anchor, List<PickOpt> opts, String selected, Consumer<String> onPick) {
        if (anchor == null || !anchor.isAttachedToWindow() || opts.isEmpty()) return;
        dismissPopup(); Context c = anchor.getContext(); SkinRules r = theme.tokens.rules;
        LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(theme.dp(6), theme.dp(6), theme.dp(6), theme.dp(6));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.panelBgColor(theme.tokens, theme.dark));
        bg.setCornerRadius(theme.dpF(r.cornerOrZeroDp(12f))); bg.setStroke(theme.borderPx(r.dialogStrokeDp(1f)), r.strokeColor(theme.border, theme.tokens));
        card.setBackground(bg);
        ScrollView sv = new ScrollView(c); sv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(c); list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(MP, WC)); card.addView(sv, new LinearLayout.LayoutParams(MP, WC));
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int popW = Math.min(theme.dp(290), dm.widthPixels - theme.dp(16)), maxH = Math.min(theme.dp(360), dm.heightPixels - theme.dp(32));
        PopupWindow pop = new PopupWindow(card, popW, WC, true); ThemeDialogHelper.preparePopupWindow(pop, c, null, 0f);
        String sel = selected == null ? "" : selected;
        for (PickOpt opt : opts) {
            if (opt.value() == null) {
                boolean hdr = opts.size() > 1; TextView tv = ProviderLoginCard.makeTv(c, theme, hdr ? 11.5f : 13f, hdr, theme.fgMuted, false, opt.label());
                tv.setPadding(theme.dp(10), theme.dp(hdr ? 6 : 9), theme.dp(10), theme.dp(hdr ? 4 : 9)); list.addView(tv, new LinearLayout.LayoutParams(MP, WC)); continue;
            }
            boolean on = sel.equals(opt.value());
            LinearLayout row = ProviderLoginCard.hBox(c); row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);
            row.setPadding(theme.dp(10), theme.dp(9), theme.dp(10), theme.dp(9));
            TextView lbl = ProviderLoginCard.makeTv(c, theme, 13.5f, on, on ? theme.accent : theme.fg, false, opt.label());
            lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END); row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            if (on) { ImageView ck = new ImageView(c); ThemeIcons.applyTo(ck, "ic_check", theme.accent); row.addView(ck, ProviderLoginCard.mlp(theme.dp(15), theme.dp(15), theme.dp(8), 0, 0, 0)); }
            row.setOnClickListener(v -> { dismissPopup(); onPick.accept(opt.value()); }); list.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
        card.measure(MeasureSpec.makeMeasureSpec(popW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
        int h = Math.min(maxH, card.getMeasuredHeight()); pop.setHeight(h);
        int[] loc = new int[2]; anchor.getLocationInWindow(loc);
        int x = Math.max(theme.dp(8), Math.min(loc[0] + anchor.getWidth() - popW, dm.widthPixels - popW - theme.dp(8)));
        int y = loc[1] + anchor.getHeight() + theme.dp(2);
        if (y + h > dm.heightPixels - theme.dp(8)) y = Math.max(theme.dp(8), loc[1] - h - theme.dp(2));
        activePopup = pop; pop.setOnDismissListener(() -> { if (activePopup == pop) activePopup = null; });
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }

    private void trackDialog(FormControlsKit.GoldenDialog d) { dismissDialog(); activeDialog = d; d.setOnDismiss(() -> { if (activeDialog == d) activeDialog = null; }); }
    private void dismissOverlays() { dismissPopup(); dismissDialog(); }
    private void dismissPopup() { PopupWindow p = activePopup; activePopup = null; if (p != null) try { if (p.isShowing()) p.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口已销毁 */ } }
    private void dismissDialog() { FormControlsKit.GoldenDialog d = activeDialog; activeDialog = null; if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口已销毁 */ } }
    private boolean isCatVisible(int visit) { return !destroyed && (host == null || host.isCatVisible("provider", visit)); }
    private ProviderEntry viewedProvider() { ProviderEntry p = providersData.find(provViewId); return p != null ? p : providersData.activeEntry(); }
    private void execIo(Runnable r) { try { io.execute(r); } catch (RejectedExecutionException ignored) { /* 面板销毁后线程池已关闭 */ } }
    private void execSaveIo(Runnable r) { try { saveIo.execute(r); } catch (RejectedExecutionException ignored) { /* 面板销毁后串行保存队列已关闭 */ } }
    private static Thread daemon(String name, Runnable r) { Thread th = new Thread(r, name); th.setDaemon(true); return th; }
    private static Map<String, Object> mapOf(String k, Object v) { Map<String, Object> m = new LinkedHashMap<>(); m.put(k, v); return m; }
    private static String providerOptionLabel(ProviderEntry p, boolean en) { return (p.active() ? "● " : "") + p.localizedLabel(en) + (p.supportsLogin() || p.hasKey() ? "" : (en ? " · no key yet" : NativeTheme.t(" · 未配 Key"))); }
    private static String nativeDefaultLabel(ModelsCatalog c) { return c.defaultModel().isEmpty() ? NativeTheme.t("（默认，由 Antigravity 决定）") : NativeTheme.f("（默认：{0}）", c.defaultModel()); }
    private static String modelButtonLabel(ModelsCatalog c, String curId) { return !c.current().isEmpty() ? c.current() : (c.nativeModels() ? nativeDefaultLabel(c) : (!curId.isEmpty() ? curId : NativeTheme.t("（该厂商不提供模型清单）"))); }

    private final class CardBridge implements ProviderLoginCard.Callbacks, ProviderKeyCard.Callbacks {
        @Override public void onUseProvider(ProviderEntry p) { useProvider(p); }
        @Override public void onLoginChanged(boolean in, boolean rm) { onLoginStateMutated(rm); }
        @Override public void onProviderSaved(String id, boolean tTest, boolean fTest) { onKeyCardChanged(id, true, tTest, fTest); }
        @Override public void onProviderMutatedBackground(String id) { onKeyCardChanged(id, false, false, false); }
        @Override public boolean isPaneVisible(int v) { return isCatVisible(v); }
        @Override public int currentVisitToken() { return activeVisit; }
        @Override public void execIo(Runnable r) { ProviderSettingsPane.this.execIo(r); }
        @Override public void trackDialog(FormControlsKit.GoldenDialog d) { ProviderSettingsPane.this.trackDialog(d); }
    }

    /** 5 皮肤统一选择下拉胶囊按钮。 */
    private static final class PickerButton extends LinearLayout {
        private final TextView labelTv; private final ImageView chevIv; private final GradientDrawable bg = new GradientDrawable();
        PickerButton(Context ctx, NativeTheme t, OnClickListener onClick) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setBaselineAligned(false);
            setClickable(true); setFocusable(true); setStateListAnimator(null); setBackground(bg); setOnClickListener(onClick);
            labelTv = ProviderLoginCard.makeTv(ctx, t, 13f, false, t.fg, false, "—"); labelTv.setSingleLine(true); labelTv.setEllipsize(TextUtils.TruncateAt.END);
            addView(labelTv, new LayoutParams(WC, WC, 1f));
            chevIv = new ImageView(ctx); chevIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            addView(chevIv, ProviderLoginCard.mlp(t.dp(14), t.dp(14), t.dp(6), 0, 0, 0)); applyTheme(t);
        }
        void setLabel(String s) { labelTv.setText(s == null || s.isEmpty() ? "—" : s); }
        @Override public void setEnabled(boolean en) { super.setEnabled(en); setAlpha(en ? 1f : 0.45f); }
        void applyTheme(NativeTheme t) {
            SkinRules r = t.tokens.rules; setPadding(t.dp(10), t.dp(7), t.dp(8), t.dp(7));
            bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(r.cornerOrZeroDp(8f)));
            bg.setStroke(t.borderPx(r.isHardEdge() ? 1.5f : 1f), r.isHardEdge() ? t.fg : t.border);
            ProviderLoginCard.styleTv(labelTv, t, 13f, false, t.fg, false); ThemeIcons.applyTo(chevIv, "ic_chev_down", t.tokens.fg3Decor);
        }
    }
}
