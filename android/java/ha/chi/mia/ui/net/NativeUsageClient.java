package ha.chi.mia.ui.net;

import android.content.Context;
import android.net.Uri;

import ha.chi.mia.ui.model.EnergyModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.UsageModels;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * 原生「用量」整页网关客户端（零 View / WebView 依赖）。
 * 严格对齐 gateway/gw/{usage,login,providers,caps}.mjs 与 11-usage.js / 09b-quota-brief.js。
 */
public final class NativeUsageClient {
    private static final int TIMEOUT_STATUS_MS = 8_000;
    private static final int TIMEOUT_STD_MS = 12_000;
    private static final int TIMEOUT_USAGE_MS = 15_000;
    private static final int TIMEOUT_QUOTA_REFRESH_MS = 30_000;
    private static final int TIMEOUT_CARD_MS = 20_000;
    private static final int TIMEOUT_ENERGY_SYS_MS = 65_000;
    private static final int TIMEOUT_IMPORT_MS = 120_000;

    private NativeUsageClient() {}

    public record ProviderEntry(String id, String label, String labelEn, boolean login, boolean hasKey, boolean active) {
        public String localizedLabel(boolean english) {
            return (english && !labelEn.isEmpty()) ? labelEn : (!label.isEmpty() ? label : id);
        }
    }

    public record ServerStatusBrief(String providerId, String providerLabel, String providerLabelEn, boolean loginMode, String model) {
        public String localizedLabel(boolean english) {
            return (english && !providerLabelEn.isEmpty()) ? providerLabelEn : (!providerLabel.isEmpty() ? providerLabel : providerId);
        }
    }

    public record OtherProviderState(ProviderEntry provider, UsageModels.LoginStatus loginStatus, UsageModels.BillingInfo billing) {}

    public record AccountOverview(
        ProviderEntry activeProvider, String activeModel,
        UsageModels.LoginStatus loginStatus, UsageModels.BillingInfo activeBilling,
        List<OtherProviderState> others
    ) {}

    public record UsageResult(boolean ok, UsageModels.UsageData data, String error) {}
    public record ImportResult(boolean ok, int files, long prompts, boolean aborted, String error) {}
    public record OpResult(boolean ok, String message, String error) {}
    public record ExportFileResult(boolean ok, String file, String error) {}
    public record LoginStatusResult(boolean ok, UsageModels.LoginStatus status, String error) {}
    public record BillingResult(boolean ok, UsageModels.BillingInfo info, String error) {}
    public record ProvidersResult(boolean ok, String activeId, List<ProviderEntry> providers, String error) {}
    public record StatusResult(boolean ok, ServerStatusBrief status, String error) {}
    public record AccountOverviewResult(boolean ok, AccountOverview overview, String error) {}
    public record EnergyResult(boolean ok, EnergyModels.EnergyReport report, String error) {}
    public record EnergySystemResult(boolean ok, EnergyModels.EnergySystemStats sys, String message, String error) {}
    public record SessionTitlesResult(boolean ok, Map<String, String> titles, String error) {}

    public static UsageResult fetchUsage(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/usage?detail=quarter", TIMEOUT_USAGE_MS);
        return res.ok() ? parseUsageBody(res.body(), TimeZone.getDefault()) : new UsageResult(false, null, errOf(res.error()));
    }

    public static ImportResult importUsage(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/import", Map.of(), TIMEOUT_IMPORT_MS);
        if (!res.ok()) return new ImportResult(false, 0, 0L, false, errOf(res.error()));
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(res.body()));
            return new ImportResult(MiniJson.bool(m, "ok", true), Math.max(0, MiniJson.numInt(m, "files", 0)),
                Math.max(0L, MiniJson.numLong(m, "prompts", 0L)), MiniJson.bool(m, "aborted", false), MiniJson.str(m, "message", ""));
        } catch (Exception e) {
            return new ImportResult(false, 0, 0L, false, errOf(e.getMessage()));
        }
    }

    public static OpResult setUsageRecording(Context ctx, boolean enabled) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/set", Map.of("off", !enabled), TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    public static OpResult clearUsageMonth(Context ctx, long fromMs, long toMs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", fromMs);
        body.put("to", toMs);
        return parseOpResponse(DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/clear", body, TIMEOUT_USAGE_MS));
    }

    public static OpResult clearUsageAll(Context ctx) {
        return parseOpResponse(DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/clear", Map.of("all", true), TIMEOUT_USAGE_MS));
    }

    public static ExportFileResult uploadUsageCardPng(Context ctx, String fileName, byte[] pngBytes) {
        if (fileName == null || fileName.isEmpty() || pngBytes == null || pngBytes.length < 100) {
            return new ExportFileResult(false, "", "bad image");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", fileName);
        body.put("data", Base64.getEncoder().encodeToString(pngBytes));
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/card", body, TIMEOUT_CARD_MS);
        return parseExportFileResponse(res);
    }

    public static ExportFileResult exportUsageCsv(Context ctx, String fileName, String csvText) {
        if (fileName == null || fileName.isEmpty() || csvText == null || csvText.isEmpty()) {
            return new ExportFileResult(false, "", "bad csv");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", fileName);
        body.put("text", csvText);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/usage/csv", body, TIMEOUT_USAGE_MS);
        return parseExportFileResponse(res);
    }

    public static LoginStatusResult fetchQuota(Context ctx, boolean forceRefresh) {
        String path = forceRefresh ? "/api/login/status?refresh=quota" : "/api/login/status";
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path, forceRefresh ? TIMEOUT_QUOTA_REFRESH_MS : TIMEOUT_STD_MS);
        return res.ok() ? parseLoginStatusBody(res.body()) : new LoginStatusResult(false, null, errOf(res.error()));
    }

    public static BillingResult fetchBilling(Context ctx, String providerId, boolean forceRefresh) {
        String id = providerId == null ? "" : providerId.trim();
        String path = "/api/billing?id=" + Uri.encode(id) + (forceRefresh ? "&refresh=1" : "");
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path, TIMEOUT_STD_MS);
        return res.ok() ? parseBillingBody(res.body(), TimeZone.getDefault()) : new BillingResult(false, null, errOf(res.error()));
    }

    public static ProvidersResult fetchProviders(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/providers", TIMEOUT_STD_MS);
        return res.ok() ? parseProvidersBody(res.body()) : new ProvidersResult(false, "", List.of(), errOf(res.error()));
    }

    public static StatusResult fetchServerStatus(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/status", TIMEOUT_STATUS_MS);
        return res.ok() ? parseServerStatusBody(res.body()) : new StatusResult(false, null, errOf(res.error()));
    }

    /** 对齐 09b-quota-brief.js loadAcctCard：拉当前活跃接口额度/账单 + 其他已配接口明细。 */
    public static AccountOverviewResult fetchAccountOverview(Context ctx, boolean forceRefresh) {
        return fetchAccountOverviewInternal(ctx, forceRefresh, true);
    }

    /** 仅拉取当前活跃接口的额度/账单摘要（/api/status + /api/providers + 当前活跃接口），跳过其他接口顺序轮询。 */
    public static AccountOverviewResult fetchActiveAccountBrief(Context ctx, boolean forceRefresh) {
        return fetchAccountOverviewInternal(ctx, forceRefresh, false);
    }

    private static AccountOverviewResult fetchAccountOverviewInternal(Context ctx, boolean forceRefresh, boolean includeOthers) {
        StatusResult stRes = fetchServerStatus(ctx);
        ProvidersResult pvRes = fetchProviders(ctx);
        if (!stRes.ok() && !pvRes.ok()) {
            return new AccountOverviewResult(false, null, !stRes.error().isEmpty() ? stRes.error() : pvRes.error());
        }
        ServerStatusBrief st = stRes.status();
        List<ProviderEntry> all = pvRes.ok() ? pvRes.providers() : List.of();
        ProviderEntry active = null;
        String activeId = st != null && !st.providerId().isEmpty() ? st.providerId() : pvRes.activeId();
        for (ProviderEntry p : all) {
            if (p.id().equals(activeId) || (active == null && p.active())) active = p;
        }
        if (active == null && st != null && !st.providerId().isEmpty()) {
            active = new ProviderEntry(st.providerId(), st.providerLabel(), st.providerLabelEn(), st.loginMode(), !st.loginMode(), true);
        }
        if (active == null) {
            return new AccountOverviewResult(true, new AccountOverview(null, st == null ? "" : st.model(), null, null, List.of()), "");
        }

        UsageModels.LoginStatus loginStatus = null;
        UsageModels.BillingInfo activeBill = null;
        String activeErr = "";
        if (active.login()) {
            LoginStatusResult lRes = fetchQuota(ctx, forceRefresh);
            if (lRes.ok()) loginStatus = lRes.status();
            else activeErr = lRes.error();
            if (loginStatus == null || loginStatus.limits() == null) {
                BillingResult bRes = fetchBilling(ctx, active.id(), false);
                if (bRes.ok() && bRes.info() != null && bRes.info().error().isEmpty()) activeBill = bRes.info();
            }
        } else {
            BillingResult bRes = fetchBilling(ctx, active.id(), forceRefresh);
            if (bRes.ok() && bRes.info() != null && bRes.info().error().isEmpty()) activeBill = bRes.info();
            else activeErr = bRes.ok() && bRes.info() != null ? bRes.info().error() : bRes.error();
        }
        if (!includeOthers) {
            return new AccountOverviewResult(true, new AccountOverview(active, st == null ? "" : st.model(), loginStatus, activeBill, List.of()), activeErr);
        }

        boolean needOtherLogin = false;
        for (ProviderEntry p : all) {
            if (!p.id().equals(active.id()) && p.login()) { needOtherLogin = true; break; }
        }
        UsageModels.LoginStatus otherLogin = loginStatus;
        if (needOtherLogin && otherLogin == null) {
            LoginStatusResult lRes = fetchQuota(ctx, false);
            if (lRes.ok()) otherLogin = lRes.status();
        }
        List<OtherProviderState> others = new ArrayList<>();
        for (ProviderEntry p : all) {
            if (p.id().equals(active.id())) continue;
            if (p.login()) {
                if (otherLogin != null && otherLogin.loggedIn()) others.add(new OtherProviderState(p, otherLogin, null));
            } else if (p.hasKey()) {
                BillingResult bRes = fetchBilling(ctx, p.id(), forceRefresh);
                UsageModels.BillingInfo bi = (bRes.ok() && bRes.info() != null && bRes.info().error().isEmpty()) ? bRes.info() : null;
                others.add(new OtherProviderState(p, null, bi));
            }
        }
        AccountOverview ov = new AccountOverview(active, st == null ? "" : st.model(), loginStatus, activeBill, Collections.unmodifiableList(others));
        return new AccountOverviewResult(true, ov, activeErr);
    }

    public static EnergyResult fetchEnergy(Context ctx, String view) {
        String v = EnergyModels.normalizeView(view);
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/energy?view=" + v, TIMEOUT_USAGE_MS);
        return res.ok() ? parseEnergyBody(res.body()) : new EnergyResult(false, null, errOf(res.error()));
    }

    public static EnergySystemResult queryEnergySystem(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/energy/system", Map.of(), TIMEOUT_ENERGY_SYS_MS);
        return res.ok() ? parseEnergySystemBody(res.body()) : new EnergySystemResult(false, null, errOf(res.error()), errOf(res.error()));
    }

    public static SessionTitlesResult fetchSessionTitles(Context ctx) {
        DevBridgeClient.SessionsResult res = DevBridgeClient.fetchSessions(ctx, 500);
        if (!res.ok() || res.page() == null) return new SessionTitlesResult(false, Map.of(), errOf(res.error()));
        Map<String, String> out = new LinkedHashMap<>();
        for (SessionSummary s : res.page().sessions()) {
            if (s != null && !s.id().isEmpty() && !s.title().isEmpty()) out.put(s.id(), s.title());
        }
        return new SessionTitlesResult(true, Collections.unmodifiableMap(out), "");
    }

    // ── 纯 JVM 可测响应解析器 ──

    public static UsageResult parseUsageBody(String body, TimeZone tz) {
        try { return new UsageResult(true, UsageModels.parseUsage(body, tz), ""); }
        catch (Exception e) { return new UsageResult(false, null, errOf(e.getMessage())); }
    }

    public static LoginStatusResult parseLoginStatusBody(String body) {
        try { return new LoginStatusResult(true, UsageModels.parseLoginStatus(body), ""); }
        catch (Exception e) { return new LoginStatusResult(false, null, errOf(e.getMessage())); }
    }

    public static BillingResult parseBillingBody(String body, TimeZone tz) {
        try { return new BillingResult(true, UsageModels.parseBilling(body, tz), ""); }
        catch (Exception e) { return new BillingResult(false, null, errOf(e.getMessage())); }
    }

    public static ProvidersResult parseProvidersBody(String body) {
        try {
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(body));
            String active = MiniJson.str(root, "active", "");
            List<Object> arr = MiniJson.asArr(root.get("providers"));
            List<ProviderEntry> list = new ArrayList<>(arr.size());
            for (Object o : arr) {
                Map<String, Object> m = MiniJson.asObj(o);
                String id = MiniJson.str(m, "id", "");
                if (!id.isEmpty()) {
                    list.add(new ProviderEntry(id, MiniJson.str(m, "label", id), MiniJson.str(m, "labelEn", ""),
                        MiniJson.bool(m, "login", false), MiniJson.bool(m, "hasKey", false), MiniJson.bool(m, "active", false)));
                }
            }
            return new ProvidersResult(true, active, Collections.unmodifiableList(list), "");
        } catch (Exception e) {
            return new ProvidersResult(false, "", List.of(), errOf(e.getMessage()));
        }
    }

    public static StatusResult parseServerStatusBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            String pid = MiniJson.str(m, "provider", "");
            ServerStatusBrief s = new ServerStatusBrief(pid, MiniJson.str(m, "providerLabel", pid),
                MiniJson.str(m, "providerLabelEn", ""), "login".equals(MiniJson.str(m, "keyMode", "")), MiniJson.str(m, "model", ""));
            return new StatusResult(true, s, "");
        } catch (Exception e) {
            return new StatusResult(false, null, errOf(e.getMessage()));
        }
    }

    public static EnergyResult parseEnergyBody(String body) {
        try { return new EnergyResult(true, EnergyModels.parseEnergyReport(body), ""); }
        catch (Exception e) { return new EnergyResult(false, null, errOf(e.getMessage())); }
    }

    public static EnergySystemResult parseEnergySystemBody(String body) {
        try {
            EnergyModels.SystemQueryResult r = EnergyModels.parseSystemResult(body);
            return new EnergySystemResult(r.ok(), r.sys(), r.message(), r.ok() ? "" : errOf(r.message()));
        } catch (Exception e) {
            return new EnergySystemResult(false, null, errOf(e.getMessage()), errOf(e.getMessage()));
        }
    }

    private static OpResult parseOpResponse(DevBridgeClient.FetchResult res) {
        if (!res.ok()) return new OpResult(false, "", errOf(res.error()));
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(res.body()));
            boolean ok = MiniJson.bool(m, "ok", true);
            String msg = MiniJson.str(m, "message", MiniJson.str(m, "error", ""));
            return new OpResult(ok, msg, ok ? "" : errOf(msg));
        } catch (Exception e) {
            return new OpResult(false, "", errOf(e.getMessage()));
        }
    }

    private static ExportFileResult parseExportFileResponse(DevBridgeClient.FetchResult res) {
        if (!res.ok()) return new ExportFileResult(false, "", errOf(res.error()));
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(res.body()));
            boolean ok = MiniJson.bool(m, "ok", false);
            String file = MiniJson.str(m, "file", "");
            String err = MiniJson.str(m, "message", MiniJson.str(m, "error", ""));
            return new ExportFileResult(ok && !file.isEmpty(), file, ok && !file.isEmpty() ? "" : errOf(err));
        } catch (Exception e) {
            return new ExportFileResult(false, "", errOf(e.getMessage()));
        }
    }

    private static String errOf(String s) { return s == null || s.isEmpty() ? "?" : s; }
}
