package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 JVM「设置 → 接口与型号」数据模型、密钥草稿防竞态快照与自动压缩滑块数学（零 android.* / org.json.*）。
 * 对齐 gateway/gw/{providers,login,models}.mjs 与 gateway/web/app/{09-settings,12-model-caps,04-session-flow}.js。
 */
public final class SettingsProviderModels {
    public static final int CTX_WINDOW_MIN = 1024, CTX_WINDOW_MAX = 16_777_216;
    private static final Pattern WIN_SPEC_RE = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*([km]?)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_SEP_RE = Pattern.compile("[,_](?=\\d)"), ZERO_ONLY_RE = Pattern.compile("^0+(?:\\.0+)?$");

    private SettingsProviderModels() {}

    public record ExtraModel(String id, int contextWindow) { public ExtraModel { id = UiBlock.safe(id).trim(); contextWindow = Math.max(0, contextWindow); } }
    public record ProviderEntry(
        String id, String label, String labelEn, String group, boolean custom, boolean login,
        boolean nativeModels, String baseUrl, String modelsUrl, String authStyle, String protocol,
        String defaultModel, String fastModel, boolean inlineImages, int contextWindow,
        int maxConcurrency, boolean allowWorkflow, List<ExtraModel> extraModels, String keyUrl,
        String hint, String hintEn, boolean hasKey, String keyTail, boolean noAcpKeyChannel, boolean plainHttp, boolean active
    ) {
        public ProviderEntry {
            id = UiBlock.safe(id); label = UiBlock.safe(label).isEmpty() ? id : label; labelEn = UiBlock.safe(labelEn);
            group = UiBlock.safe(group).isEmpty() ? "antigravity" : group; baseUrl = UiBlock.safe(baseUrl); modelsUrl = UiBlock.safe(modelsUrl);
            authStyle = UiBlock.safe(authStyle); protocol = UiBlock.safe(protocol); defaultModel = UiBlock.safe(defaultModel);
            fastModel = UiBlock.safe(fastModel); contextWindow = Math.max(0, contextWindow); maxConcurrency = Math.max(0, maxConcurrency);
            extraModels = extraModels == null ? List.of() : List.copyOf(extraModels); keyUrl = safeHttpUrl(keyUrl);
            hint = UiBlock.safe(hint); hintEn = UiBlock.safe(hintEn); keyTail = UiBlock.safe(keyTail);
        }
        public String localizedLabel(boolean en) { return (en && !labelEn.isEmpty()) ? labelEn : label; }
        public String localizedHint(boolean en) { return (en && !hintEn.isEmpty()) ? hintEn : hint; }
        public boolean supportsLogin() { return login; }
        public boolean supportsBilling() { return !login && hasKey; }
        public boolean isOpenAi() { return "openai".equals(protocol); }
        /** 正在用且已配好的那一家默认收起，其余自动展开（对齐 09-settings.js:64）。 */
        public boolean autoExpanded() { return !(active && (login || hasKey)); }
        public String extraModelsText() {
            if (extraModels.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (ExtraModel m : extraModels) { if (sb.length() > 0) sb.append('\n'); sb.append(m.id()); if (m.contextWindow() > 0) sb.append(' ').append(m.contextWindow()); }
            return sb.toString();
        }
    }
    public record ProvidersData(String activeId, String migratedFrom, boolean configFound, List<ProviderEntry> providers) {
        public static final ProvidersData EMPTY = new ProvidersData("", "", false, List.of());
        public ProvidersData { activeId = UiBlock.safe(activeId); migratedFrom = UiBlock.safe(migratedFrom); providers = providers == null ? List.of() : List.copyOf(providers); }
        public ProviderEntry find(String id) { if (id != null && !id.isEmpty()) for (ProviderEntry p : providers) if (p.id().equals(id)) return p; return null; }
        public ProviderEntry activeEntry() {
            ProviderEntry p = find(activeId); if (p != null) return p;
            for (ProviderEntry x : providers) if (x.active()) return x;
            return providers.isEmpty() ? null : providers.get(0);
        }
    }
    public record LoginStatus(
        boolean loggedIn, boolean unknown, boolean stale, String authMethod, String email, String org, String plan,
        boolean pending, boolean waitingCode, boolean codeSent, String authUrl, boolean verificationRequired,
        String verifyUrl, String error, boolean lastFailed, UsageModels.QuotaLimits limits
    ) {
        public static final LoginStatus EMPTY = new LoginStatus(false, false, false, "none", "", "", "", false, false, false, "", false, "", "", false, null);
        public LoginStatus {
            authMethod = UiBlock.safe(authMethod); email = UiBlock.safe(email); org = UiBlock.safe(org); plan = UiBlock.safe(plan);
            authUrl = safeHttpUrl(authUrl); verifyUrl = safeHttpUrl(verifyUrl); error = UiBlock.safe(error);
        }
        public boolean needsCode() { return pending && (waitingCode || (!authUrl.isEmpty() && !codeSent)); }
    }
    public record LoginStartInfo(
        boolean ok, boolean pending, boolean alreadyLoggedIn, boolean waitingCode,
        boolean verificationRequired, String authUrl, String verifyUrl, String method, String hint, String message
    ) {
        public LoginStartInfo { authUrl = safeHttpUrl(authUrl); verifyUrl = safeHttpUrl(verifyUrl); method = UiBlock.safe(method); hint = UiBlock.safe(hint); message = UiBlock.safe(message); }
    }
    public record BillingSummary(
        String providerId, String kind, boolean supported, boolean hasKey, long sinceMs,
        long todayTokens, long totalTokens, double todayCost, double balance, String currency, boolean hasTok, String error
    ) {
        public static final BillingSummary EMPTY = new BillingSummary("", "none", false, false, 0L, 0L, 0L, -1.0, -1.0, "", false, "");
        public BillingSummary { providerId = UiBlock.safe(providerId); kind = UiBlock.safe(kind); currency = sanitizeCurrency(currency); error = UiBlock.safe(error); }
    }
    public record SavePayloadResult(boolean ok, Map<String, Object> body, String errorMessage, int badExtraLine) {
        public SavePayloadResult { body = body == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(body)); errorMessage = UiBlock.safe(errorMessage); }
    }

    /** 密钥卡表单快照与竞态保护（精确对齐 09-settings.js:501-560 BUG-UIFS-004）。 */
    public record KeyFormDraft(
        String providerId, String apiKey, String baseUrl, String defaultModel, String fastModel,
        String modelsUrl, String contextWindowText, String extraModelsText, boolean inlineImages
    ) {
        public KeyFormDraft {
            providerId = UiBlock.safe(providerId); apiKey = UiBlock.safe(apiKey); baseUrl = UiBlock.safe(baseUrl);
            defaultModel = UiBlock.safe(defaultModel); fastModel = UiBlock.safe(fastModel); modelsUrl = UiBlock.safe(modelsUrl);
            contextWindowText = UiBlock.safe(contextWindowText); extraModelsText = UiBlock.safe(extraModelsText);
        }
        public static KeyFormDraft fromProvider(ProviderEntry p) {
            return p == null ? new KeyFormDraft("", "", "", "", "", "", "", "", false)
                : new KeyFormDraft(p.id(), "", p.baseUrl(), p.defaultModel(), p.fastModel(), p.modelsUrl(),
                    p.contextWindow() > 0 ? String.valueOf(p.contextWindow()) : "", p.extraModelsText(), p.inlineImages());
        }
        public boolean hasChangedSince(KeyFormDraft s) {
            return s == null || !Objects.equals(providerId, s.providerId) || !Objects.equals(apiKey, s.apiKey)
                || !Objects.equals(baseUrl, s.baseUrl) || !Objects.equals(defaultModel, s.defaultModel)
                || !Objects.equals(fastModel, s.fastModel) || !Objects.equals(modelsUrl, s.modelsUrl)
                || !Objects.equals(contextWindowText, s.contextWindowText)
                || !Objects.equals(extraModelsText, s.extraModelsText) || inlineImages != s.inlineImages;
        }
        public boolean isDirtyCustom(ProviderEntry p) {
            if (p == null || !p.custom()) return false;
            String origCtx = p.contextWindow() > 0 ? String.valueOf(p.contextWindow()) : "";
            return !baseUrl.trim().equals(p.baseUrl().trim()) || !defaultModel.trim().equals(p.defaultModel().trim())
                || !fastModel.trim().equals(p.fastModel().trim()) || !modelsUrl.trim().equals(p.modelsUrl().trim())
                || !contextWindowText.trim().equals(origCtx) || !extraModelsText.trim().equals(p.extraModelsText().trim())
                || inlineImages != p.inlineImages();
        }
        public boolean needsSave(ProviderEntry p, boolean isSaveAction) { return isSaveAction || !apiKey.trim().isEmpty() || isDirtyCustom(p); }
        public SavePayloadResult buildSavePayload(ProviderEntry provider, boolean isSaveAction) { return SettingsProviderModels.buildSavePayload(this, provider, isSaveAction); }
    }

    public static SavePayloadResult buildSavePayload(KeyFormDraft d) {
        if (d == null) return new SavePayloadResult(false, Map.of(), "missing draft", 0);
        boolean hasCustom = !d.baseUrl().trim().isEmpty() || !d.defaultModel().trim().isEmpty() || !d.fastModel().trim().isEmpty()
            || !d.modelsUrl().trim().isEmpty() || !d.contextWindowText().trim().isEmpty() || !d.extraModelsText().trim().isEmpty() || d.inlineImages();
        return buildSavePayloadInternal(d, hasCustom, false, hasCustom, true);
    }
    public static SavePayloadResult buildSavePayload(KeyFormDraft d, ProviderEntry p, boolean isSaveAction) {
        return (d == null || p == null) ? new SavePayloadResult(false, Map.of(), "missing provider", 0)
            : buildSavePayloadInternal(d, p.custom(), p.hasKey(), d.isDirtyCustom(p), isSaveAction);
    }
    private static SavePayloadResult buildSavePayloadInternal(KeyFormDraft d, boolean isCustom, boolean hasKey, boolean dirty, boolean isSave) {
        String key = d.apiKey().trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", d.providerId().trim()); body.put("apiKey", key);
        if (isCustom && (isSave || !key.isEmpty() || dirty)) {
            String defModel = d.defaultModel().trim();
            if (defModel.isEmpty()) return new SavePayloadResult(false, Map.of(), "默认模型名必填", 0);
            if (isSave && key.isEmpty() && !hasKey && !dirty) return new SavePayloadResult(false, Map.of(), "先把 API Key 粘进来再保存", 0);
            int cw = parseWindowSpec(d.contextWindowText());
            if (cw < 0) return new SavePayloadResult(false, Map.of(), "上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m", 0);
            List<Map<String, Object>> extra = new ArrayList<>();
            List<String> seen = new ArrayList<>();
            String[] lines = d.extraModelsText().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i].trim();
                if (ln.isEmpty()) continue;
                String[] parts = ln.split("\\s+", 2);
                String mid = parts[0];
                if (mid.isEmpty() || mid.indexOf(',') >= 0) return new SavePayloadResult(false, Map.of(), "extra_line_invalid", i + 1);
                int w = 0;
                if (parts.length == 2) {
                    Matcher wm = WIN_SPEC_RE.matcher(NUM_SEP_RE.matcher(parts[1]).replaceAll(""));
                    if (!wm.matches()) return new SavePayloadResult(false, Map.of(), "extra_line_invalid", i + 1);
                    w = scaleWindow(wm.group(1), wm.group(2));
                    if (w < CTX_WINDOW_MIN || w > CTX_WINDOW_MAX) {
                        return new SavePayloadResult(false, Map.of(), "上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m", i + 1);
                    }
                }
                if (!seen.contains(mid)) {
                    seen.add(mid);
                    Map<String, Object> item = new LinkedHashMap<>(); item.put("id", mid); item.put("contextWindow", w); extra.add(item);
                }
            }
            body.put("baseUrl", d.baseUrl().trim()); body.put("defaultModel", defModel); body.put("fastModel", d.fastModel().trim());
            body.put("modelsUrl", d.modelsUrl().trim()); body.put("inlineImages", d.inlineImages()); body.put("contextWindow", cw); body.put("extraModels", extra);
        } else if (isSave && key.isEmpty() && !hasKey) return new SavePayloadResult(false, Map.of(), "先把 API Key 粘进来再保存", 0);
        return new SavePayloadResult(true, body, "", 0);
    }

    /** 解析上下文窗口写法（如 1m、256k、131072）；空/0 返回 0，非法返回 -1。 */
    public static int parseWindowSpec(String raw) {
        if (raw == null) return 0;
        String cw = ZERO_ONLY_RE.matcher(raw.trim().replace(",", "").replace("_", "")).replaceFirst("");
        if (cw.isEmpty()) return 0;
        Matcher m = WIN_SPEC_RE.matcher(cw);
        if (!m.matches()) return -1;
        int v = scaleWindow(m.group(1), m.group(2));
        return (v >= CTX_WINDOW_MIN && v <= CTX_WINDOW_MAX) ? v : -1;
    }
    private static int scaleWindow(String numStr, String unit) {
        try {
            double v = Double.parseDouble(numStr) * ("k".equalsIgnoreCase(unit) ? 1024.0 : ("m".equalsIgnoreCase(unit) ? 1_048_576.0 : 1.0));
            return (!Double.isFinite(v) || v > CTX_WINDOW_MAX) ? -1 : (int) Math.round(v);
        } catch (NumberFormatException ignored) { /* 非法窗口数字 */ return -1; }
    }

    /** 上下文压缩线滑块纯 JVM 数学（精确对齐 12-model-caps.js:599-643 与 gw/models.mjs:596-617）。 */
    public static final class AutoCompactMath {
        public static final int MIN_TOKENS = 100_000, MAX_TOKENS = 1_000_000;
        public record ManualParseResult(Integer value, int clampedFlag) {}
        private AutoCompactMath() {}
        public static boolean isWindowKnown(int win) { return win > MIN_TOKENS; }
        public static int cap(int win) { return Math.min(Math.max(0, win), MAX_TOKENS); }
        public static int clampTokens(int tok) { return Math.max(MIN_TOKENS, Math.min(MAX_TOKENS, tok)); }
        public static int step(int win) { int span = cap(win) - MIN_TOKENS; return span <= 0 ? 1000 : Math.max(1000, (int) Math.ceil((span / 100.0) / 1000.0) * 1000); }
        public static int percentToTokens(int win, double percent) {
            int c = cap(win); if (c <= MIN_TOKENS) return MIN_TOKENS;
            double p = Math.max(0.0, Math.min(100.0, Double.isFinite(percent) ? percent : 100.0)); int st = step(win);
            return (int) Math.max(MIN_TOKENS, Math.min(c, Math.round((MIN_TOKENS + (c - MIN_TOKENS) * p / 100.0) / st) * (long) st));
        }
        public static double tokensToPercent(int win, int tok) { int c = cap(win); return c <= MIN_TOKENS ? 100.0 : Math.max(0.0, Math.min(100.0, ((Math.min(tok, c) - MIN_TOKENS) / (double) (c - MIN_TOKENS)) * 100.0)); }
        public static double sliderPercent(int win, int setTok, int defTok) { return setTok > 0 ? tokensToPercent(win, setTok) : (defTok > 0 ? tokensToPercent(win, defTok) : 100.0); }
        public static int windowPercent(int win, int tok) { return (win <= 0 || tok <= 0) ? 0 : (int) Math.round(tok * 100.0 / win); }
        public static Integer defaultAcpLine(int win) {
            if (win <= 0) return null;
            int n = (int) (Math.floor(Math.min(Math.min(win * 0.8, win - 40_000.0), MAX_TOKENS) / 1000.0) * 1000.0);
            return n >= 40_000 ? n : null;
        }
        public static ManualParseResult parseManualInput(String raw) {
            if (raw == null || raw.trim().isEmpty()) return new ManualParseResult(null, 0);
            try {
                double d = Double.parseDouble(raw.trim()); if (!Double.isFinite(d) || d <= 0.0) return new ManualParseResult(null, 0);
                long n = Math.round(d);
                return n < MIN_TOKENS ? new ManualParseResult(MIN_TOKENS, -1) : (n > MAX_TOKENS ? new ManualParseResult(MAX_TOKENS, 1) : new ManualParseResult((int) n, 0));
            } catch (NumberFormatException ignored) { /* 非数字输入按清空交回自动处理 */ return new ManualParseResult(null, 0); }
        }
        public static String formatTokens(int tok) {
            int n = Math.max(0, tok); if (n < 1000) return String.valueOf(n);
            return n < 999_500 ? String.format(Locale.US, n < 9950 ? "%.1fk" : "%.0fk", n / 1000.0) : String.format(Locale.US, "%.2fM", n / 1_000_000.0);
        }
    }

    public static ProvidersData parseProviders(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<Object> arr = MiniJson.asArr(root.get("providers"));
        List<ProviderEntry> list = new ArrayList<>(arr.size());
        for (Object o : arr) { ProviderEntry p = parseProviderEntry(MiniJson.asObj(o)); if (p != null) list.add(p); }
        return new ProvidersData(MiniJson.str(root, "active", ""), MiniJson.str(root, "migratedFrom", ""), MiniJson.bool(root, "configFound", false), list);
    }
    public static ProviderEntry parseProviderEntry(Map<String, Object> m) {
        String id = MiniJson.str(m, "id", "");
        if (id.isEmpty()) return null;
        List<ExtraModel> extras = new ArrayList<>();
        for (Object eo : MiniJson.asArr(m.get("extraModels"))) {
            Map<String, Object> em = MiniJson.asObj(eo);
            String eid = MiniJson.str(em, "id", "").trim();
            if (!eid.isEmpty()) extras.add(new ExtraModel(eid, Math.max(0, MiniJson.numInt(em, "contextWindow", 0))));
        }
        return new ProviderEntry(id, MiniJson.str(m, "label", id), MiniJson.str(m, "labelEn", ""), MiniJson.str(m, "group", "antigravity"),
            MiniJson.bool(m, "custom", false), MiniJson.bool(m, "login", false), MiniJson.bool(m, "nativeModels", false),
            MiniJson.str(m, "baseUrl", ""), MiniJson.str(m, "modelsUrl", ""), MiniJson.str(m, "authStyle", ""), MiniJson.str(m, "protocol", ""),
            MiniJson.str(m, "defaultModel", ""), MiniJson.str(m, "fastModel", ""), MiniJson.bool(m, "inlineImages", false),
            Math.max(0, MiniJson.numInt(m, "contextWindow", 0)), Math.max(0, MiniJson.numInt(m, "maxConcurrency", 0)),
            MiniJson.bool(m, "allowWorkflow", false), extras, MiniJson.str(m, "keyUrl", ""), MiniJson.str(m, "hint", ""),
            MiniJson.str(m, "hintEn", ""), MiniJson.bool(m, "hasKey", false), MiniJson.str(m, "keyTail", ""),
            MiniJson.bool(m, "noAcpKeyChannel", false), MiniJson.bool(m, "plainHttp", false), MiniJson.bool(m, "active", false));
    }
    public static LoginStatus parseLoginStatus(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json)), last = MiniJson.asObj(root.get("last"));
        return new LoginStatus(MiniJson.bool(root, "loggedIn", false), MiniJson.bool(root, "unknown", false), MiniJson.bool(root, "stale", false),
            MiniJson.str(root, "authMethod", "none"), MiniJson.str(root, "email", ""), MiniJson.str(root, "org", ""), MiniJson.str(root, "plan", ""),
            MiniJson.bool(root, "pending", false), MiniJson.bool(root, "waitingCode", false), MiniJson.bool(root, "codeSent", false),
            MiniJson.str(root, "url", ""), MiniJson.bool(root, "verificationRequired", false), MiniJson.str(root, "verifyUrl", ""),
            MiniJson.str(root, "error", ""), !last.isEmpty() && !MiniJson.bool(last, "ok", true), UsageModels.parseLoginStatus(json).limits());
    }
    public static LoginStartInfo parseLoginStart(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        String url = safeHttpUrl(MiniJson.str(m, "url", ""));
        if (url.isEmpty()) url = safeHttpUrl(MiniJson.str(m, "manualUrl", ""));
        return new LoginStartInfo(MiniJson.bool(m, "ok", false), MiniJson.bool(m, "pending", false), MiniJson.bool(m, "alreadyLoggedIn", false),
            MiniJson.bool(m, "waitingCode", false), MiniJson.bool(m, "verificationRequired", false), url, MiniJson.str(m, "verifyUrl", ""),
            MiniJson.str(m, "method", "personal"), MiniJson.str(m, "hint", ""), MiniJson.str(m, "message", MiniJson.str(m, "error", "")));
    }
    public static BillingSummary parseBilling(String json) { return parseBilling(json, TimeZone.getDefault()); }
    public static BillingSummary parseBilling(String json, TimeZone tz) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        UsageModels.BillingInfo info = UsageModels.parseBilling(json, tz);
        boolean hasKey = MiniJson.bool(root, "hasKey", false);
        double todayCost = optNonNegDouble(root.get("todayCost")), balance = optNonNegDouble(root.get("balance"));
        long total = info.totalIn() + info.totalOut() + info.totalCache();
        boolean supported = info.error().isEmpty() && (hasKey || info.hasAnyData() || balance >= 0.0 || todayCost >= 0.0);
        return new BillingSummary(info.id(), MiniJson.str(root, "kind", "none"), supported, hasKey, info.sinceMs(),
            info.todayTotal(), total, todayCost, balance, MiniJson.str(root, "currency", ""), info.hasTok(), info.error());
    }
    public static String safeHttpUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim(), low = s.toLowerCase(Locale.ROOT);
        return (s.length() <= 4096 && (low.startsWith("https://") || low.startsWith("http://"))) ? s : "";
    }
    private static double optNonNegDouble(Object v) { return (v instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0.0) ? n.doubleValue() : -1.0; }
    private static String sanitizeCurrency(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < raw.length() && sb.length() < 8; i++) { char c = raw.charAt(i); if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) sb.append(c); }
        return sb.toString();
    }
}
