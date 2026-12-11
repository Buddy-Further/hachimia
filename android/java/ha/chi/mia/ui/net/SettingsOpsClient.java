package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SettingsOpsModels;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 原生设置页运维网络客户端（存储、更新与 CLI 版本、排障；零 View / WebView 依赖）。
 * 严格对齐 gateway/gw/{storage,settings,components,devside,feedback,envfacts,reconcile,usage,caps}.mjs。
 */
public final class SettingsOpsClient {
    private static final int TIMEOUT_STD_MS = 10_000;
    private static final int TIMEOUT_STORAGE_MS = 12_000;
    private static final int TIMEOUT_UPD_STATUS_MS = 12_000;
    private static final int TIMEOUT_UPD_WRITE_MS = 15_000;
    private static final int TIMEOUT_CLI_VERSIONS_MS = 20_000;
    private static final int TIMEOUT_ISSUE_DRAFT_MS = 20_000;
    private static final int TIMEOUT_DOCTOR_MS = 30_000;
    private static final int TIMEOUT_SHARE_LOGS_MS = 30_000;
    private static final int TIMEOUT_VERIFY_REPAIR_MS = 30_000;
    private static final int TIMEOUT_CLEAN_MS = 60_000;
    private static final int TIMEOUT_RECONCILE_RUN_MS = 60_000;
    private static final int TIMEOUT_UPD_APPLY_MS = 65_000;

    private SettingsOpsClient() {}

    public record OpResult(boolean ok, String message, String error) {}
    public record StorageResult(boolean ok, SettingsOpsModels.StorageReport report, String error) {}
    public record StorageCleanOutcome(boolean ok, SettingsOpsModels.StorageCleanResult result, String error) {}
    public record UpdateStatusResult(boolean ok, boolean refused, SettingsOpsModels.UpdateStatus status, String error) {}
    public record CliVersionsResult(boolean ok, SettingsOpsModels.CliVersionsCatalog catalog, String error) {}
    public record IssueDraftResult(boolean ok, SettingsOpsModels.IssueDraft draft, String error) {}
    public record ReconcileResult(boolean ok, SettingsOpsModels.ReconcileStatus status, String error) {}
    public record ReconcileFixResult(boolean ok, SettingsOpsModels.ReconcileFixProgress progress, String error) {}
    public record EnvFactsResult(boolean ok, SettingsOpsModels.EnvFacts facts, String error) {}
    public record LedgerResult(boolean ok, boolean supported, List<SettingsOpsModels.LedgerEntry> items, String error) {}
    public record RuntimeStatusResult(boolean ok, SettingsOpsModels.RuntimeStatusBox status, String error) {}
    public record CliDoctorResult(boolean ok, String out, String err, int code, String signal, boolean timeout, String error) {
        public String combinedOutput() {
            if (out.isEmpty()) return err;
            return err.isEmpty() ? out : (out + "\n" + err);
        }
    }

    // ── 存储（10b-storage.js / storage.mjs / components.mjs / settings.mjs） ──

    public static StorageResult fetchStorage(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/storage", TIMEOUT_STORAGE_MS);
        return res.ok() ? parseStorageBody(res.body()) : new StorageResult(false, SettingsOpsModels.StorageReport.EMPTY, safeErr(res.error()));
    }

    public static OpResult triggerStorageScan(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/storage/scan", Map.of(), TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    public static StorageCleanOutcome cleanStorage(Context ctx, String cat, List<String> picksOrNull) {
        Map<String, Object> payload = buildCleanStoragePayload(cat, picksOrNull);
        if (payload == null) return new StorageCleanOutcome(false, null, "bad cat");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/storage/clean", payload, TIMEOUT_CLEAN_MS);
        return res.ok() ? parseStorageCleanBody(res.body()) : new StorageCleanOutcome(false, null, safeErr(res.error()));
    }

    public static OpResult purgeOrphanComponent(Context ctx, String id) {
        String cid = id == null ? "" : id.trim();
        if (cid.isEmpty()) return new OpResult(false, "", "empty component id");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/components/purge", Map.of("id", cid), TIMEOUT_CLEAN_MS);
        return parseOpResponse(res);
    }

    /** 设置存储自动清理（对齐 10b-storage.js：POST /api/settings { autoClean: { enabled|every } }）。 */
    public static OpResult setStorageAutoClean(Context ctx, String value) {
        Map<String, Object> payload = buildAutoCleanPayload(value);
        if (payload == null) return new OpResult(false, "", "bad autoClean value");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/settings", payload, TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    public static OpResult setStorageAutoClean(Context ctx, Boolean enabled, String every) {
        Map<String, Object> payload = buildAutoCleanPayload(enabled, every);
        if (payload == null) return new OpResult(false, "", "bad autoClean value");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/settings", payload, TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    // ── 更新与 CLI 版本（10-settings-device.js / devside.mjs / Updater.java） ──

    public static UpdateStatusResult fetchUpdateStatus(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/app/upd_status", TIMEOUT_UPD_STATUS_MS);
        return res.ok() ? parseUpdateStatusBody(res.body()) : new UpdateStatusResult(false, false, null, safeErr(res.error()));
    }

    public static UpdateStatusResult checkUpdates(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/app/upd_check", Map.of(), TIMEOUT_UPD_WRITE_MS);
        return res.ok() ? parseUpdateStatusBody(res.body()) : new UpdateStatusResult(false, false, null, safeErr(res.error()));
    }

    public static UpdateStatusResult setUpdatePref(Context ctx, Map<String, Object> patchMap) {
        Map<String, Object> payload = buildUpdatePrefPayload(patchMap);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/app/upd_set", payload, TIMEOUT_UPD_WRITE_MS);
        return res.ok() ? parseUpdateStatusBody(res.body()) : new UpdateStatusResult(false, false, null, safeErr(res.error()));
    }

    /** 远程通知与 GitHub 加速代理开关持久化（对齐 10-settings-device.js saveSettings）。 */
    public static OpResult setUpdateSettingsPref(Context ctx, Boolean remoteNotices, Boolean ghProxy) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (remoteNotices != null) payload.put("remoteNotices", remoteNotices);
        if (ghProxy != null) payload.put("ghProxy", ghProxy);
        if (payload.isEmpty()) return new OpResult(false, "", "empty update settings patch");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/settings", payload, TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    public static OpResult applyUpdate(Context ctx, String item, String versionOrEmpty) {
        Map<String, Object> payload = buildApplyUpdatePayload(item, versionOrEmpty);
        if (payload == null) return new OpResult(false, "", "empty update item");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/app/upd_apply", payload, TIMEOUT_UPD_APPLY_MS);
        return parseOpResponse(res);
    }

    public static OpResult verifyOrRepairUpdate(Context ctx, boolean verify) {
        String path = verify ? "/api/app/upd_verify" : "/api/app/upd_repair";
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, path, Map.of("full", true), TIMEOUT_VERIFY_REPAIR_MS);
        return parseOpResponse(res);
    }

    public static CliVersionsResult fetchCliVersions(Context ctx, String lang) {
        return fetchCliVersions(ctx, lang, false);
    }

    public static CliVersionsResult fetchCliVersions(Context ctx, String lang, boolean refresh) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, cliVersionsPath(lang, refresh), TIMEOUT_CLI_VERSIONS_MS);
        return res.ok() ? parseCliVersionsBody(res.body()) : new CliVersionsResult(false, SettingsOpsModels.CliVersionsCatalog.EMPTY, safeErr(res.error()));
    }

    // ── 排障（08-extensions.js / 19-boot.js / 12-model-caps.js） ───────────

    public static OpResult shareLogs(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/app/share_logs", Map.of(), TIMEOUT_SHARE_LOGS_MS);
        return parseOpResponse(res);
    }

    public static OpResult factoryReset(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/app/factory_reset", Map.of(), TIMEOUT_STD_MS);
        return parseOpResponse(res);
    }

    public static IssueDraftResult fetchIssueDraft(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/issue-draft", TIMEOUT_ISSUE_DRAFT_MS);
        return res.ok() ? parseIssueDraftBody(res.body()) : new IssueDraftResult(false, null, safeErr(res.error()));
    }

    public static ReconcileResult fetchReconcile(Context ctx, boolean run) {
        String path = run ? "/api/reconcile?run=1" : "/api/reconcile";
        int timeout = run ? TIMEOUT_RECONCILE_RUN_MS : TIMEOUT_STORAGE_MS;
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path, timeout);
        return res.ok() ? parseReconcileBody(res.body()) : new ReconcileResult(false, null, safeErr(res.error()));
    }

    public static ReconcileFixResult fetchReconcileFixStatus(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/reconcile/fix", TIMEOUT_STD_MS);
        return res.ok() ? parseReconcileFixBody(res.body()) : new ReconcileFixResult(false, null, safeErr(res.error()));
    }

    public static ReconcileFixResult startReconcileFix(Context ctx, boolean all, List<String> keys) {
        Map<String, Object> payload = buildReconcileFixPayload(all, keys);
        if (payload == null) return new ReconcileFixResult(false, null, "empty reconcile fix keys");
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/reconcile/fix", payload, TIMEOUT_UPD_WRITE_MS);
        return res.ok() ? parseReconcileFixBody(res.body()) : new ReconcileFixResult(false, null, safeErr(res.error()));
    }

    public static EnvFactsResult fetchEnvFacts(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/env-facts", TIMEOUT_STD_MS);
        return res.ok() ? parseEnvFactsBody(res.body()) : new EnvFactsResult(false, null, safeErr(res.error()));
    }

    public static EnvFactsResult rerunEnvFacts(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/env-facts/rerun", Map.of(), TIMEOUT_STORAGE_MS);
        return res.ok() ? parseEnvFactsBody(res.body()) : new EnvFactsResult(false, null, safeErr(res.error()));
    }

    public static LedgerResult fetchLedger(Context ctx) {
        return fetchLedger(ctx, 0);
    }

    public static LedgerResult fetchLedger(Context ctx, int limit) {
        String path = limit > 0 ? ("/api/ledger?n=" + Math.min(limit, 500)) : "/api/ledger";
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, path, TIMEOUT_STD_MS);
        return res.ok() ? parseLedgerBody(res.body()) : new LedgerResult(false, false, List.of(), safeErr(res.error()));
    }

    public static RuntimeStatusResult fetchRuntimeStatus(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/status", TIMEOUT_STD_MS);
        return res.ok() ? parseRuntimeStatusBody(res.body()) : new RuntimeStatusResult(false, null, safeErr(res.error()));
    }

    public static CliDoctorResult runCliDoctor(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/cli?cmd=doctor", TIMEOUT_DOCTOR_MS);
        return res.ok() ? parseCliDoctorBody(res.body()) : new CliDoctorResult(false, "", "", -1, "", false, safeErr(res.error()));
    }

    // ── 纯 JVM 可测请求构造器与路径构造器 ────────────────────────────────

    public static String cliVersionsPath(String lang, boolean refresh) {
        String normalized = (lang == null || lang.trim().isEmpty()) ? "zh" : lang.trim();
        String enc;
        try { enc = URLEncoder.encode(normalized, "UTF-8").replace("+", "%20"); }
        catch (UnsupportedEncodingException e) { throw new IllegalStateException(e); }
        return "/api/claude/versions?lang=" + enc + (refresh ? "&refresh=1" : "");
    }

    public static Map<String, Object> buildCleanStoragePayload(String cat, List<String> picksOrNull) {
        if (!"cache".equals(cat) && !"tmp".equals(cat) && !"junk".equals(cat)) return null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cat", cat);
        if ("tmp".equals(cat) && picksOrNull != null) {
            List<String> clean = new ArrayList<>();
            for (String p : picksOrNull) {
                if (p != null && !p.isEmpty() && p.length() < 4096) {
                    clean.add(p);
                    if (clean.size() >= 200) break;
                }
            }
            body.put("picks", clean);
        }
        return body;
    }

    public static Map<String, Object> buildAutoCleanPayload(String value) {
        if (value == null) return null;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if ("off".equals(v) || "false".equals(v)) return buildAutoCleanPayload(Boolean.FALSE, null);
        if ("on".equals(v) || "true".equals(v)) return buildAutoCleanPayload(Boolean.TRUE, null);
        if ("day".equals(v) || "week".equals(v) || "month".equals(v)) return buildAutoCleanPayload(Boolean.TRUE, v);
        return null;
    }

    public static Map<String, Object> buildAutoCleanPayload(Boolean enabled, String every) {
        Map<String, Object> inner = new LinkedHashMap<>();
        if (enabled != null) inner.put("enabled", enabled);
        if (every != null && !every.isEmpty()) {
            String ev = every.trim().toLowerCase(Locale.ROOT);
            if (!"day".equals(ev) && !"week".equals(ev) && !"month".equals(ev)) return null;
            inner.put("every", ev);
        }
        if (inner.isEmpty()) return null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("autoClean", inner);
        return body;
    }

    public static Map<String, Object> buildUpdatePrefPayload(Map<String, Object> patchMap) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (patchMap == null || patchMap.isEmpty()) return out;
        putIfBool(out, patchMap, "auto");
        putIfBool(out, patchMap, "ghProxy");
        putIfStr(out, patchMap, "channel");
        putIfStr(out, patchMap, "version");
        putIfStr(out, patchMap, "flavor");
        return out;
    }

    public static Map<String, Object> buildApplyUpdatePayload(String item, String versionOrEmpty) {
        String it = item == null ? "" : item.trim();
        if (it.isEmpty()) return null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("item", it);
        String ver = versionOrEmpty == null ? "" : versionOrEmpty.trim();
        if (!ver.isEmpty()) body.put("version", ver);
        return body;
    }

    public static Map<String, Object> buildReconcileFixPayload(boolean all, List<String> keys) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (all) {
            body.put("keys", "all");
            return body;
        }
        if (keys == null || keys.isEmpty()) return null;
        List<String> valid = new ArrayList<>();
        for (String k : keys) {
            if (k != null && !k.isEmpty() && k.length() <= 200) {
                valid.add(k);
                if (valid.size() >= 200) break;
            }
        }
        if (valid.isEmpty()) return null;
        body.put("keys", valid);
        return body;
    }

    // ── 纯 JVM 可测响应解析器（parse*Body） ──────────────────────────────

    public static StorageResult parseStorageBody(String body) {
        try {
            SettingsOpsModels.StorageReport r = SettingsOpsModels.parseStorage(body);
            return new StorageResult(r.ok(), r, r.ok() ? "" : safeErr(r.error()));
        } catch (Exception e) { return new StorageResult(false, SettingsOpsModels.StorageReport.EMPTY, parseErr(e)); }
    }

    public static StorageCleanOutcome parseStorageCleanBody(String body) {
        try {
            SettingsOpsModels.StorageCleanResult r = SettingsOpsModels.parseStorageClean(body);
            return new StorageCleanOutcome(r.ok(), r, r.ok() ? "" : safeErr(r.message()));
        } catch (Exception e) {
            return new StorageCleanOutcome(false, null, parseErr(e));
        }
    }

    public static UpdateStatusResult parseUpdateStatusBody(String body) {
        try {
            SettingsOpsModels.UpdateStatus st = SettingsOpsModels.parseUpdateStatus(body);
            return new UpdateStatusResult(st.ok(), st.refused(), st, st.ok() ? "" : safeErr(st.error()));
        } catch (Exception e) {
            return new UpdateStatusResult(false, false, null, parseErr(e));
        }
    }

    public static CliVersionsResult parseCliVersionsBody(String body) {
        return parseCliVersionsBody(body, "", "");
    }

    public static CliVersionsResult parseCliVersionsBody(String body, String currentVer, String pinnedVer) {
        try {
            SettingsOpsModels.CliVersionsCatalog cat = SettingsOpsModels.parseCliVersions(body, currentVer, pinnedVer);
            return new CliVersionsResult(cat.ok(), cat, cat.ok() ? "" : safeErr(cat.message()));
        } catch (Exception e) {
            return new CliVersionsResult(false, SettingsOpsModels.CliVersionsCatalog.EMPTY, parseErr(e));
        }
    }

    public static IssueDraftResult parseIssueDraftBody(String body) {
        try {
            SettingsOpsModels.IssueDraft d = SettingsOpsModels.parseIssueDraft(body);
            boolean ok = !d.url().isEmpty() || !d.body().isEmpty();
            return new IssueDraftResult(ok, d, ok ? "" : "empty issue draft");
        } catch (Exception e) {
            return new IssueDraftResult(false, null, parseErr(e));
        }
    }

    public static ReconcileResult parseReconcileBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            SettingsOpsModels.ReconcileStatus st = SettingsOpsModels.parseReconcile(body);
            if (st.ok()) return new ReconcileResult(true, st, "");
            String msg = firstMsg(m);
            return new ReconcileResult(false, st, msg.isEmpty() ? "reconcile failed" : msg);
        } catch (Exception e) {
            return new ReconcileResult(false, null, parseErr(e));
        }
    }

    public static ReconcileFixResult parseReconcileFixBody(String body) {
        try {
            SettingsOpsModels.ReconcileFixProgress p = SettingsOpsModels.parseReconcileFix(body);
            return new ReconcileFixResult(p.ok(), p, p.ok() ? "" : safeErr(p.error()));
        } catch (Exception e) {
            return new ReconcileFixResult(false, null, parseErr(e));
        }
    }

    public static EnvFactsResult parseEnvFactsBody(String body) {
        try { return new EnvFactsResult(true, SettingsOpsModels.parseEnvFacts(body), ""); }
        catch (Exception e) { return new EnvFactsResult(false, null, parseErr(e)); }
    }

    public static LedgerResult parseLedgerBody(String body) {
        try {
            SettingsOpsModels.LedgerPage page = SettingsOpsModels.parseLedger(body);
            return new LedgerResult(page.ok(), page.supported(), page.items(), page.ok() ? "" : safeErr(page.error()));
        } catch (Exception e) {
            return new LedgerResult(false, false, List.of(), parseErr(e));
        }
    }

    public static RuntimeStatusResult parseRuntimeStatusBody(String body) {
        try { return new RuntimeStatusResult(true, SettingsOpsModels.parseRuntimeStatus(body), ""); }
        catch (Exception e) { return new RuntimeStatusResult(false, null, parseErr(e)); }
    }

    public static CliDoctorResult parseCliDoctorBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            boolean hasPayload = m.containsKey("out") || m.containsKey("err") || m.containsKey("cmd");
            String topErr = MiniJson.str(m, "error", "");
            if (topErr.isEmpty()) topErr = MiniJson.str(m, "message", "");
            if (!hasPayload && !topErr.isEmpty()) {
                return new CliDoctorResult(false, "", "", -1, "", false, topErr);
            }
            String out = MiniJson.str(m, "out", "");
            String err = MiniJson.str(m, "err", "");
            String sig = MiniJson.str(m, "signal", "");
            boolean timeout = MiniJson.bool(m, "timeout", false);
            Integer codeObj = MiniJson.exactInt(m, "code");
            int code = codeObj != null ? codeObj : (timeout || !sig.isEmpty() ? -1 : 0);
            return new CliDoctorResult(true, out, err, code, sig, timeout, timeout ? "timeout" : "");
        } catch (Exception e) {
            return new CliDoctorResult(false, "", "", -1, "", false, parseErr(e));
        }
    }

    public static OpResult parseOpBody(String body) {
        if (body == null || body.isEmpty()) return new OpResult(true, "", "");
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            boolean hasOk = m.containsKey("ok");
            boolean ok = hasOk ? MiniJson.bool(m, "ok", false) : MiniJson.str(m, "error", "").isEmpty();
            String msg = firstMsg(m);
            if (ok && msg.isEmpty()) msg = MiniJson.str(m, "file", "");
            return new OpResult(ok, msg, ok ? "" : safeErr(msg));
        } catch (Exception e) {
            return new OpResult(false, "", parseErr(e));
        }
    }

    // ── 内部工具 ──────────────────────────────────────────────────────────

    private static OpResult parseOpResponse(DevBridgeClient.FetchResult res) {
        return res.ok() ? parseOpBody(res.body()) : new OpResult(false, "", safeErr(res.error()));
    }

    private static void putIfBool(Map<String, Object> dst, Map<String, Object> src, String key) {
        Object v = src.get(key);
        if (v instanceof Boolean b) dst.put(key, b);
    }

    private static void putIfStr(Map<String, Object> dst, Map<String, Object> src, String key) {
        Object v = src.get(key);
        if (v instanceof String s && s.length() <= 4096) dst.put(key, s);
    }

    private static String firstMsg(Map<String, Object> m) { String s = MiniJson.str(m, "message", ""); return s.isEmpty() ? MiniJson.str(m, "error", "") : s; }
    private static String safeErr(String err) { return err == null || err.isEmpty() ? "?" : err; }
    private static String parseErr(Exception e) { return e.getMessage() == null || e.getMessage().isEmpty() ? "parse error" : e.getMessage(); }
}
