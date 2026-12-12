package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.SettingsDeviceModels;
import ha.chi.mia.ui.model.SettingsOpsModels;
import ha.chi.mia.ui.model.SettingsProviderModels;
import ha.chi.mia.ui.settings.ProviderFetchModelsHelper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * Wave 4/5 Tier-2 contract unit tests for SettingsProviderClient, SettingsCoreClient,
 * and SettingsOpsClient pure payload/path builders & response parsers (zero Android runtime/network).
 */
public final class SettingsClientsWave4Test {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        // 1. SettingsProviderClient
        testProviderUrlBuildersAndModelsCatalogHelpers();
        testProviderClientAll12ResponseParsers();

        // 2. SettingsCoreClient
        testCoreClientAllowlistTimeoutsAndConstants();
        testCoreClientSettingsUiSafeFontsAndUploadIsolation();
        testCoreClientExecMemPrivNotifyDeviceToolsAndOp();

        // 3. SettingsOpsClient
        testOpsClientPayloadAndPathBuilders();
        testOpsClientUpdateStorageReconcileDoctorAndAllParsers();

        System.out.println("PASS SettingsClientsWave4Test (" + passed + " assertions)");
    }

    // ── 1. SettingsProviderClient ─────────────────────────────────────────

    private static void testProviderUrlBuildersAndModelsCatalogHelpers() {
        // 3 URL builders
        check("/api/login/status".equals(SettingsProviderClient.buildLoginStatusPath(false)),
            "buildLoginStatusPath(false)");
        check("/api/login/status?refresh=1".equals(SettingsProviderClient.buildLoginStatusPath(true)),
            "buildLoginStatusPath(true)");

        check("/api/billing?id=deepseek".equals(SettingsProviderClient.buildBillingPath("deepseek", false)),
            "buildBillingPath basic");
        check("/api/billing?id=my%20gw%2F1&refresh=1".equals(SettingsProviderClient.buildBillingPath(" my gw/1 ", true)),
            "buildBillingPath trims, URL-encodes space as %20, appends refresh=1");
        check("/api/billing?id=".equals(SettingsProviderClient.buildBillingPath(null, false)),
            "buildBillingPath null id");

        check("/api/models".equals(SettingsProviderClient.buildModelsPath(null, false)),
            "buildModelsPath empty no refresh");
        check("/api/models?refresh=1".equals(SettingsProviderClient.buildModelsPath("  ", true)),
            "buildModelsPath blank with refresh");
        check("/api/models?browse=my%20prov".equals(SettingsProviderClient.buildModelsPath(" my prov ", false)),
            "buildModelsPath browse only");
        check("/api/models?browse=my%20prov&refresh=1".equals(SettingsProviderClient.buildModelsPath("my prov", true)),
            "buildModelsPath browse + refresh");

        // ModelsCatalog.effectiveCurrentId() & findModel()
        SettingsProviderClient.ModelOption m1 = new SettingsProviderClient.ModelOption(
            "gpt-4o", "GPT-4o", 128000, 16384, List.of("text", "image"), true, List.of("low", "high"), "low");
        SettingsProviderClient.ModelOption m2 = new SettingsProviderClient.ModelOption(
            "gpt-4o-mini", "", -10, -5, List.of("text"), false, List.of(), "");
        check(m1.supportsImage() && !m2.supportsImage() && "gpt-4o-mini".equals(m2.name())
            && m2.contextWindow() == 0 && m2.maxOutputTokens() == 0,
            "ModelOption supportsImage, name fallback, non-negative clamps");

        SettingsProviderClient.ModelsCatalog withCurrent = new SettingsProviderClient.ModelsCatalog(
            "p", "p", "p", "gpt-4o-mini", "gpt-4o", false, "low", "low", List.of("low"),
            128000, 16384, 0, 0, 0, true, List.of(m1, m2), List.of());
        check("gpt-4o-mini".equals(withCurrent.effectiveCurrentId()),
            "effectiveCurrentId prefers explicit current");
        check(m1.equals(withCurrent.findModel("gpt-4o")) && m2.equals(withCurrent.findModel("gpt-4o-mini"))
            && withCurrent.findModel("missing") == null && withCurrent.findModel("") == null
            && withCurrent.findModel(null) == null,
            "ModelsCatalog.findModel found/missing/empty/null");

        SettingsProviderClient.ModelsCatalog nonNativeDefault = new SettingsProviderClient.ModelsCatalog(
            "p", "p", "p", "", "gpt-4o", false, "", "", List.of(),
            0, 0, 0, 0, 0, false, List.of(m1, m2), List.of());
        check("gpt-4o".equals(nonNativeDefault.effectiveCurrentId()),
            "effectiveCurrentId falls back to defaultModel when !nativeModels");

        SettingsProviderClient.ModelsCatalog nonNativeFirst = new SettingsProviderClient.ModelsCatalog(
            "p", "p", "p", "", "", false, "", "", List.of(),
            0, 0, 0, 0, 0, false, List.of(m1, m2), List.of());
        check("gpt-4o".equals(nonNativeFirst.effectiveCurrentId()),
            "effectiveCurrentId falls back to first model when !nativeModels and defaultModel empty");

        SettingsProviderClient.ModelsCatalog nativeEmptyCurrent = new SettingsProviderClient.ModelsCatalog(
            "p", "p", "p", "", "gpt-4o", true, "", "", List.of(),
            0, 0, 0, 0, 0, true, List.of(m1, m2), List.of());
        check("".equals(nativeEmptyCurrent.effectiveCurrentId()),
            "effectiveCurrentId stays empty when nativeModels=true and current empty");
        check("".equals(SettingsProviderClient.ModelsCatalog.EMPTY.effectiveCurrentId()),
            "ModelsCatalog.EMPTY effectiveCurrentId is empty");
    }

    private static void testProviderClientAll12ResponseParsers() {
        // 1. parseProvidersBody
        SettingsProviderClient.ProvidersResult prOk = SettingsProviderClient.parseProvidersBody(
            "{\"active\":\"agy\",\"providers\":[{\"id\":\"agy\",\"label\":\"Antigravity\",\"login\":true,\"active\":true}]}");
        check(prOk.ok() && prOk.error().isEmpty() && "agy".equals(prOk.data().activeId())
            && prOk.data().providers().size() == 1,
            "parseProvidersBody happy path");
        SettingsProviderClient.ProvidersResult prBad = SettingsProviderClient.parseProvidersBody("{bad");
        check(!prBad.ok() && prBad.data().providers().isEmpty() && !prBad.error().isEmpty(),
            "parseProvidersBody malformed JSON");
        SettingsProviderClient.ProvidersResult prErr = SettingsProviderClient.parseProvidersBody(
            "{\"error\":\"gateway unavailable\"}");
        check(!prErr.ok() && prErr.data().activeId().isEmpty() && "gateway unavailable".equals(prErr.error()),
            "parseProvidersBody rejects error envelope");
        SettingsProviderClient.ProvidersResult prEmpty = SettingsProviderClient.parseProvidersBody("{}");
        check(prEmpty.ok() && prEmpty.data().activeId().isEmpty() && prEmpty.data().providers().isEmpty(),
            "parseProvidersBody empty object yields empty ProvidersData");

        // 2. parseSaveProviderBody
        SettingsProviderClient.SaveProviderResult spOk = SettingsProviderClient.parseSaveProviderBody(
            "{\"ok\":true,\"id\":\"c1\",\"keyCleared\":true,\"keyIgnored\":false,\"plainHttp\":true,"
            + "\"warning\":\"http only\",\"provider\":{\"id\":\"c1\",\"label\":\"Custom\",\"custom\":true,\"hasKey\":false}}");
        check(spOk.ok() && spOk.statusCode() == 200 && !spOk.isBusy() && "c1".equals(spOk.id())
            && spOk.provider() != null && spOk.keyCleared() && !spOk.keyIgnored()
            && spOk.plainHttp() && "http only".equals(spOk.warning()) && spOk.error().isEmpty(),
            "parseSaveProviderBody happy path");
        SettingsProviderClient.SaveProviderResult sp409 = SettingsProviderClient.parseSaveProviderBody(
            "{\"error\":\"busy\",\"message\":\"running turn\"}", 409, "HTTP 409");
        check(!sp409.ok() && sp409.isBusy() && sp409.statusCode() == 409
            && "busy".equals(sp409.errorCode()) && "running turn".equals(sp409.error()),
            "parseSaveProviderBody 409 isBusy()");
        SettingsProviderClient.SaveProviderResult spBusyCode = SettingsProviderClient.parseSaveProviderBody(
            "{\"ok\":false,\"error\":\"busy\"}", 200, "");
        check(!spBusyCode.ok() && spBusyCode.isBusy() && "busy".equals(spBusyCode.error()),
            "parseSaveProviderBody errorCode=busy isBusy()");
        SettingsProviderClient.SaveProviderResult spBad = SettingsProviderClient.parseSaveProviderBody("{bad", 500, "gateway 500");
        check(!spBad.ok() && spBad.statusCode() == 500 && "gateway 500".equals(spBad.error()),
            "parseSaveProviderBody malformed JSON preserves fallbackErr");

        // 3. parseTestProviderBody
        SettingsProviderClient.TestProviderResult tpOk = SettingsProviderClient.parseTestProviderBody(
            "{\"ok\":true,\"status\":200,\"message\":\"ok\"}");
        check(tpOk.ok() && tpOk.upstreamStatus() == 200 && "ok".equals(tpOk.message()) && tpOk.error().isEmpty(),
            "parseTestProviderBody happy path");
        SettingsProviderClient.TestProviderResult tpFail = SettingsProviderClient.parseTestProviderBody(
            "{\"ok\":false,\"status\":401,\"error\":\"invalid_api_key\"}");
        check(!tpFail.ok() && tpFail.upstreamStatus() == 401 && "invalid_api_key".equals(tpFail.error()),
            "parseTestProviderBody failure");
        SettingsProviderClient.TestProviderResult tpBad = SettingsProviderClient.parseTestProviderBody("{bad");
        check(!tpBad.ok() && tpBad.upstreamStatus() == 0 && !tpBad.error().isEmpty(),
            "parseTestProviderBody malformed JSON");

        // 4. parseLoginStatusBody
        SettingsProviderClient.LoginStatusResult lsOk = SettingsProviderClient.parseLoginStatusBody(
            "{\"loggedIn\":true,\"email\":\"a@b.c\",\"verificationRequired\":true,\"verifyUrl\":\"https://v.test/1\"}");
        check(lsOk.ok() && lsOk.status() != null && lsOk.status().loggedIn()
            && lsOk.status().verificationRequired() && "https://v.test/1".equals(lsOk.status().verifyUrl()),
            "parseLoginStatusBody happy path");
        SettingsProviderClient.LoginStatusResult lsBad = SettingsProviderClient.parseLoginStatusBody("{bad");
        check(!lsBad.ok() && lsBad.status() == null && !lsBad.error().isEmpty(),
            "parseLoginStatusBody malformed JSON");

        // 5. parseLoginStartBody
        SettingsProviderClient.LoginStartResult startOk = SettingsProviderClient.parseLoginStartBody(
            "{\"ok\":true,\"pending\":true,\"url\":\"https://auth.test/go\"}");
        check(startOk.ok() && startOk.info() != null && "https://auth.test/go".equals(startOk.info().authUrl())
            && startOk.error().isEmpty(),
            "parseLoginStartBody happy path");
        SettingsProviderClient.LoginStartResult startFail = SettingsProviderClient.parseLoginStartBody(
            "{\"ok\":false,\"message\":\"cli missing\"}");
        check(!startFail.ok() && startFail.info() != null && "cli missing".equals(startFail.error()),
            "parseLoginStartBody ok=false");
        SettingsProviderClient.LoginStartResult startBad = SettingsProviderClient.parseLoginStartBody("{bad");
        check(!startBad.ok() && startBad.info() == null && !startBad.error().isEmpty(),
            "parseLoginStartBody malformed JSON");

        // 6. parseLoginCodeBody
        SettingsProviderClient.OpResult codeOk = SettingsProviderClient.parseLoginCodeBody("{\"ok\":true,\"output\":\"accepted\"}");
        check(codeOk.ok() && "accepted".equals(codeOk.message()) && codeOk.error().isEmpty(),
            "parseLoginCodeBody happy path with output fallback");
        SettingsProviderClient.OpResult codeFail = SettingsProviderClient.parseLoginCodeBody("{\"ok\":false,\"error\":\"bad_code\",\"message\":\"expired\"}");
        check(!codeFail.ok() && "bad_code".equals(codeFail.errorCode()) && "expired".equals(codeFail.error()),
            "parseLoginCodeBody failure");
        check(!SettingsProviderClient.parseLoginCodeBody("{bad").ok(), "parseLoginCodeBody malformed JSON");

        // 7. parseCancelLoginBody
        check(SettingsProviderClient.parseCancelLoginBody("{\"ok\":true}").ok(), "parseCancelLoginBody happy path");
        SettingsProviderClient.OpResult cancelErr = SettingsProviderClient.parseCancelLoginBody("{\"error\":\"not_pending\"}");
        check(!cancelErr.ok() && "not_pending".equals(cancelErr.error()), "parseCancelLoginBody error");
        check(!SettingsProviderClient.parseCancelLoginBody("{bad").ok(), "parseCancelLoginBody malformed JSON");

        // 8. parseLogoutBody
        check(SettingsProviderClient.parseLogoutBody("{\"ok\":true,\"message\":\"signed out\"}").ok(),
            "parseLogoutBody happy path");
        SettingsProviderClient.OpResult lo409 = SettingsProviderClient.parseLogoutBody(
            "{\"error\":\"busy\",\"message\":\"turn active\"}", 409, "HTTP 409");
        check(!lo409.ok() && lo409.isBusy() && lo409.statusCode() == 409 && "turn active".equals(lo409.error()),
            "parseLogoutBody 409 isBusy()");
        SettingsProviderClient.OpResult loBad = SettingsProviderClient.parseLogoutBody("{bad", 502, "bad gw");
        check(!loBad.ok() && loBad.statusCode() == 502 && "bad gw".equals(loBad.error()),
            "parseLogoutBody malformed JSON preserves fallbackErr");

        // 9. parseBillingBody
        SettingsProviderClient.BillingResult bilOk = SettingsProviderClient.parseBillingBody(
            "{\"id\":\"deepseek\",\"kind\":\"token\",\"hasKey\":true,\"balance\":12.5,\"currency\":\"USD\"}",
            TimeZone.getTimeZone("UTC"));
        check(bilOk.ok() && bilOk.summary() != null && bilOk.summary().supported()
            && "deepseek".equals(bilOk.summary().providerId()),
            "parseBillingBody happy path");
        SettingsProviderClient.BillingResult bilErr = SettingsProviderClient.parseBillingBody(
            "{\"id\":\"x\",\"error\":\"unsupported\"}");
        check(!bilErr.ok() && bilErr.summary() != null && "unsupported".equals(bilErr.error()),
            "parseBillingBody error");
        SettingsProviderClient.BillingResult bilBad = SettingsProviderClient.parseBillingBody("{bad");
        check(!bilBad.ok() && bilBad.summary() == null && !bilBad.error().isEmpty(),
            "parseBillingBody malformed JSON");

        // 10. parseModelsBody
        String modelsJson = "{"
            + "\"provider\":\"agy\",\"listProvider\":\"agy\",\"globalProvider\":\"agy\","
            + "\"current\":\"claude-opus\",\"defaultModel\":\"claude-sonnet\",\"nativeModels\":true,"
            + "\"effort\":\"high\",\"effortDefault\":\"medium\",\"effortLevels\":[\"low\",\"medium\",\"high\"],"
            + "\"contextWindow\":200000,\"maxOutputTokens\":16384,\"autoCompactWindow\":150000,"
            + "\"compactLine\":140000,\"compactDefault\":160000,\"acpMode\":true,"
            + "\"models\":["
            + "  {\"id\":\"claude-opus\",\"name\":\"Claude Opus\",\"context_window\":200000,\"max_output_tokens\":16384,"
            + "   \"input_modalities\":[\"text\",\"image\"],\"configured\":true,"
            + "   \"effort\":{\"supported_levels\":[\"low\",\"high\"],\"default_level\":\"medium\"}},"
            + "  {\"id\":\"  \"}"
            + "],"
            + "\"providers\":["
            + "  {\"id\":\"agy\",\"label\":\"Antigravity\",\"labelEn\":\"AGY\",\"login\":true,\"nativeModels\":true,"
            + "   \"usable\":true,\"hidden\":false,\"noAcpKeyChannel\":false,\"active\":true,\"keyMode\":\"login\",\"defaultModel\":\"claude-sonnet\"},"
            + "  {\"id\":\"\"}"
            + "]}";
        SettingsProviderClient.ModelsResult mrOk = SettingsProviderClient.parseModelsBody(modelsJson);
        check(mrOk.ok() && mrOk.error().isEmpty() && "agy".equals(mrOk.catalog().provider())
            && "claude-opus".equals(mrOk.catalog().effectiveCurrentId())
            && mrOk.catalog().models().size() == 1 && mrOk.catalog().models().get(0).supportsImage()
            && List.of("low", "high").equals(mrOk.catalog().models().get(0).effortLevels())
            && mrOk.catalog().providers().size() == 1 && mrOk.catalog().providers().get(0).usable()
            && mrOk.catalog().autoCompactWindow() == 150000,
            "parseModelsBody happy path");
        SettingsProviderClient.ModelsResult mrBad = SettingsProviderClient.parseModelsBody("{bad");
        check(!mrBad.ok() && mrBad.catalog().models().isEmpty() && !mrBad.error().isEmpty(),
            "parseModelsBody malformed JSON");

        // 11. parseProviderSettingsBody
        SettingsProviderClient.SettingsResult psOk = SettingsProviderClient.parseProviderSettingsBody(
            "{\"provider\":\"agy\",\"model\":\"m1\",\"effort\":\"high\",\"titleModel\":\"off\","
            + "\"autoCompactWindow\":180000,\"hiddenProviders\":[\"old1\",\"old2\"]}");
        check(psOk.ok() && psOk.statusCode() == 200 && "agy".equals(psOk.activeProvider())
            && "m1".equals(psOk.settings().model()) && psOk.settings().autoCompactWindow() == 180000
            && psOk.settings().isProviderHidden("old1") && !psOk.settings().isProviderHidden("agy"),
            "parseProviderSettingsBody happy path");
        SettingsProviderClient.SettingsResult psBad = SettingsProviderClient.parseProviderSettingsBody("{bad");
        check(!psBad.ok() && psBad.statusCode() == 0 && !psBad.error().isEmpty(),
            "parseProviderSettingsBody malformed JSON");

        // 12. parseSaveSettingsBody
        SettingsProviderClient.SettingsResult ssOk = SettingsProviderClient.parseSaveSettingsBody(
            "{\"ok\":true,\"provider\":\"deepseek\",\"settings\":{\"provider\":\"deepseek\",\"model\":\"ds-chat\","
            + "\"effort\":\"medium\",\"titleModel\":\"\",\"autoCompactWindow\":200000,\"hiddenProviders\":[\"x\"]}}");
        check(ssOk.ok() && !ssOk.isBusy() && "deepseek".equals(ssOk.activeProvider())
            && "ds-chat".equals(ssOk.settings().model()) && ssOk.settings().isProviderHidden("x"),
            "parseSaveSettingsBody happy path");
        SettingsProviderClient.SettingsResult ss409 = SettingsProviderClient.parseSaveSettingsBody(
            "{\"error\":\"busy\",\"message\":\"generating\"}", 409, "HTTP 409");
        check(!ss409.ok() && ss409.isBusy() && ss409.statusCode() == 409
            && "busy".equals(ss409.errorCode()) && "generating".equals(ss409.error()),
            "parseSaveSettingsBody 409 isBusy()");
        SettingsProviderClient.SettingsResult ssBad = SettingsProviderClient.parseSaveSettingsBody("{bad", 500, "srv err");
        check(!ssBad.ok() && ssBad.statusCode() == 500 && "srv err".equals(ssBad.error()),
            "parseSaveSettingsBody malformed JSON preserves fallbackErr");

        // 13. parseFetchModelsBody
        SettingsProviderClient.FetchModelsResult fmOk = SettingsProviderClient.parseFetchModelsBody(
            "{\"ok\":true,\"models\":[{\"id\":\"gpt-4o\",\"contextWindow\":128000},"
            + "{\"id\":\"o3_2025_04_16\",\"contextWindow\":200000},"
            + "{\"id\":\"deepseek-chat\",\"contextWindow\":-10},"
            + "{\"id\":\"   \",\"contextWindow\":4096}]}");
        check(fmOk.ok() && fmOk.error().isEmpty() && fmOk.models().size() == 3
            && "gpt-4o".equals(fmOk.models().get(0).id()) && fmOk.models().get(0).contextWindow() == 128000
            && "o3_2025_04_16".equals(fmOk.models().get(1).id()) && fmOk.models().get(1).contextWindow() == 200000
            && "deepseek-chat".equals(fmOk.models().get(2).id()) && fmOk.models().get(2).contextWindow() == 0,
            "parseFetchModelsBody happy path skips blank id and clamps negative window");

        SettingsProviderClient.FetchModelsResult fmEmpty = SettingsProviderClient.parseFetchModelsBody(
            "{\"ok\":true,\"models\":[]}");
        check(fmEmpty.ok() && fmEmpty.models().isEmpty() && fmEmpty.error().isEmpty(),
            "parseFetchModelsBody empty models list");

        SettingsProviderClient.FetchModelsResult fmFail = SettingsProviderClient.parseFetchModelsBody(
            "{\"ok\":false,\"status\":401,\"message\":\"Invalid API key\",\"error\":\"unauthorized\"}");
        check(!fmFail.ok() && fmFail.models().isEmpty()
            && "Invalid API key".equals(fmFail.message()) && "unauthorized".equals(fmFail.error()),
            "parseFetchModelsBody failure preserves message and error");

        SettingsProviderClient.FetchModelsResult fmErrOnly = SettingsProviderClient.parseFetchModelsBody(
            "{\"ok\":false,\"status\":502,\"error\":\"upstream_unreachable\"}");
        check(!fmErrOnly.ok() && "upstream_unreachable".equals(fmErrOnly.message())
            && "upstream_unreachable".equals(fmErrOnly.error()),
            "parseFetchModelsBody error-only fallback");

        SettingsProviderClient.FetchModelsResult fmBad = SettingsProviderClient.parseFetchModelsBody("{bad");
        check(!fmBad.ok() && fmBad.models().isEmpty() && !fmBad.error().isEmpty(),
            "parseFetchModelsBody malformed JSON");

        // 14. ProviderFetchModelsHelper.mergePickedModels
        String[] mBlank = ProviderFetchModelsHelper.mergePickedModels("", "", List.of(
            new SettingsProviderModels.ExtraModel("gpt-4o", 128000),
            new SettingsProviderModels.ExtraModel("gemini-2.5-pro", 1_048_576),
            new SettingsProviderModels.ExtraModel("qwen_2.5_72b", 131_072),
            new SettingsProviderModels.ExtraModel("deepseek-chat", 0)
        ));
        check("gpt-4o".equals(mBlank[0])
            && "gemini-2.5-pro 1m\nqwen_2.5_72b 128k\ndeepseek-chat".equals(mBlank[1]),
            "mergePickedModels fills blank default with first model and formats remaining extras");

        String[] mDedup = ProviderFetchModelsHelper.mergePickedModels("gpt-4o", "o3-mini 200k\n", List.of(
            new SettingsProviderModels.ExtraModel("gpt-4o", 128000),
            new SettingsProviderModels.ExtraModel("o3-mini", 200000),
            new SettingsProviderModels.ExtraModel("o3_2025_04_16", 200000),
            new SettingsProviderModels.ExtraModel("tiny-win", 512)
        ));
        check("gpt-4o".equals(mDedup[0])
            && "o3-mini 200k\no3_2025_04_16 200000\ntiny-win".equals(mDedup[1]),
            "mergePickedModels deduplicates default/existing extras and omits out-of-range window");
    }

    // ── 2. SettingsCoreClient ─────────────────────────────────────────────

    private static void testCoreClientAllowlistTimeoutsAndConstants() {
        // Font upload limit aligned with gateway/gw/fonts.mjs (40 MB)
        check(SettingsCoreClient.MAX_FONT_UPLOAD_BYTES == (40L << 20),
            "MAX_FONT_UPLOAD_BYTES == 40 MB");

        // isAllowedPrivEndpoint: all 9 allowed endpoints
        List<String> allowed = List.of(
            "/api/priv/open", "/api/priv/request", "/api/priv/keepalive", "/api/priv/noask",
            "/api/app/shz_install", "/api/app/shz_repair", "/api/app/shz_activate",
            "/api/app/shz_pair", "/api/app/shz_autostart"
        );
        for (String ep : allowed) {
            check(SettingsCoreClient.isAllowedPrivEndpoint(ep), "allowed priv endpoint: " + ep);
        }
        for (String bad : Arrays.asList(null, "", "/api/priv/status", "/api/priv/audit",
            "/api/app/factory_reset", "/api/priv/open?x=1", "/api/priv/../settings")) {
            check(!SettingsCoreClient.isAllowedPrivEndpoint(bad), "rejected priv endpoint: " + bad);
        }

        // timeoutForPrivEndpoint
        check(SettingsCoreClient.timeoutForPrivEndpoint("/api/priv/noask") == 95_000, "timeout noask = 95s");
        check(SettingsCoreClient.timeoutForPrivEndpoint("/api/priv/keepalive") == 65_000, "timeout keepalive = 65s");
        check(SettingsCoreClient.timeoutForPrivEndpoint("/api/app/shz_activate") == 70_000, "timeout shz_activate = 70s");
        check(SettingsCoreClient.timeoutForPrivEndpoint("/api/app/shz_autostart") == 70_000, "timeout shz_autostart = 70s");
        check(SettingsCoreClient.timeoutForPrivEndpoint("/api/priv/open") == 25_000, "timeout default priv = 25s");
        check(SettingsCoreClient.timeoutForPrivEndpoint(null) == 25_000, "timeout null fallback = 25s");
    }

    private static void testCoreClientSettingsUiSafeFontsAndUploadIsolation() throws Exception {
        // parseSettingsBody (CoreSettings)
        SettingsCoreClient.SettingsResult srOk = SettingsCoreClient.parseSettingsBody(
            "{\"ok\":true,\"settings\":{\"provider\":\"agy\",\"model\":\"m1\",\"permissionMode\":\"plan\","
            + "\"autoCompactWindow\":200000,\"maxParallel\":4,\"ghProxy\":true}}");
        check(srOk.ok() && srOk.settings() != null && "agy".equals(srOk.settings().provider())
            && "plan".equals(srOk.settings().permissionMode()) && srOk.settings().ghProxy(),
            "parseSettingsBody happy path");
        SettingsCoreClient.SettingsResult srErr = SettingsCoreClient.parseSettingsBody(
            "{\"ok\":false,\"message\":\"write failed\"}");
        check(!srErr.ok() && srErr.settings() == null && "write failed".equals(srErr.error()),
            "parseSettingsBody ok=false");
        SettingsCoreClient.SettingsResult srErrField = SettingsCoreClient.parseSettingsBody(
            "{\"error\":\"unknown provider\"}");
        check(!srErrField.ok() && "unknown provider".equals(srErrField.error()),
            "parseSettingsBody top-level error field");
        check(!SettingsCoreClient.parseSettingsBody("[]").ok(), "parseSettingsBody rejects non-object JSON");
        check(!SettingsCoreClient.parseSettingsBody("{bad").ok(), "parseSettingsBody malformed JSON");

        // parseUiPrefsBody
        SettingsCoreClient.UiPrefsResult uiOk = SettingsCoreClient.parseUiPrefsBody("{\"theme\":\"dark\",\"fontSize\":15}");
        check(uiOk.ok() && "dark".equals(uiOk.prefs().get("theme")), "parseUiPrefsBody happy path");
        check(!SettingsCoreClient.parseUiPrefsBody("{\"error\":\"denied\"}").ok(), "parseUiPrefsBody error");
        check(!SettingsCoreClient.parseUiPrefsBody("[]").ok(), "parseUiPrefsBody rejects array");
        check(!SettingsCoreClient.parseUiPrefsBody("{bad").ok(), "parseUiPrefsBody malformed JSON");

        // parseSafeModeBody
        SettingsCoreClient.SafeModeResult smOk = SettingsCoreClient.parseSafeModeBody("{\"ok\":true,\"safeMode\":true}");
        check(smOk.ok() && smOk.safeMode() && smOk.error().isEmpty(), "parseSafeModeBody ok=true");
        SettingsCoreClient.SafeModeResult smFail = SettingsCoreClient.parseSafeModeBody("{\"ok\":false,\"error\":\"locked\"}");
        check(!smFail.ok() && "locked".equals(smFail.error()), "parseSafeModeBody ok=false");
        check(!SettingsCoreClient.parseSafeModeBody("{bad").ok(), "parseSafeModeBody malformed JSON");

        // parseFontsBody
        SettingsCoreClient.FontsResult frOk = SettingsCoreClient.parseFontsBody(
            "{\"items\":[{\"id\":\"0123456789ab\",\"name\":\"Mono\",\"file\":\"m.ttf\",\"fmt\":\"ttf\",\"size\":1024}],\"max\":41943040,\"count\":10}");
        check(frOk.ok() && frOk.data().items().size() == 1 && frOk.data().maxBytes() == (40L << 20),
            "parseFontsBody happy path");
        check(!SettingsCoreClient.parseFontsBody("{\"ok\":false,\"error\":\"io\"}").ok(), "parseFontsBody ok=false");
        check(!SettingsCoreClient.parseFontsBody("{bad").ok(), "parseFontsBody malformed JSON");

        // parseFontUploadBody
        SettingsCoreClient.FontUploadResult fuOk = SettingsCoreClient.parseFontUploadBody(
            "{\"ok\":true,\"dup\":true,\"font\":{\"id\":\"abcdef012345\",\"name\":\"WenKai\",\"file\":\"wk.ttf\",\"fmt\":\"ttf\",\"size\":4096,\"at\":1700000000000}}");
        check(fuOk.ok() && fuOk.duplicate() && fuOk.font() != null && "abcdef012345".equals(fuOk.font().id())
            && !fuOk.cachedLocally() && fuOk.uploadedBytes().length == 0 && fuOk.error().isEmpty(),
            "parseFontUploadBody happy path with dup=true");
        SettingsCoreClient.FontUploadResult fuBadFont = SettingsCoreClient.parseFontUploadBody(
            "{\"ok\":true,\"font\":{\"id\":\"INVALID\"}}");
        check(!fuBadFont.ok() && fuBadFont.font() == null && !fuBadFont.error().isEmpty(),
            "parseFontUploadBody rejects invalid font id");
        SettingsCoreClient.FontUploadResult fuFail = SettingsCoreClient.parseFontUploadBody(
            "{\"ok\":false,\"error\":\"too large\",\"message\":\"字体文件不能超过 40 MB\"}");
        check(!fuFail.ok() && "字体文件不能超过 40 MB".equals(fuFail.error()),
            "parseFontUploadBody prefers message over error");
        check(!SettingsCoreClient.parseFontUploadBody("{bad").ok(), "parseFontUploadBody malformed JSON");

        // P1-3: finalizeUploadedFont isolates post-commit cache failure & OutOfMemoryError
        File tmpPart = File.createTempFile("hachimia-font-test-", ".part");
        try {
            byte[] payload = "OTTO_TEST_FONT_BYTES".getBytes(StandardCharsets.UTF_8);
            Files.write(tmpPart.toPath(), payload);

            // (a) cacheSink succeeds
            SettingsCoreClient.FontUploadResult cachedOk = SettingsCoreClient.finalizeUploadedFont(
                null, tmpPart, fuOk, new SettingsCoreClient.FontCacheSink() {
                    @Override public boolean onFontUploaded(Context ctx, String id, byte[] rawBytes) {
                        return "abcdef012345".equals(id) && Arrays.equals(payload, rawBytes);
                    }
                    @Override public void onFontDeleted(Context ctx, String id) {}
                });
            check(cachedOk.ok() && cachedOk.cachedLocally() && cachedOk.duplicate()
                && cachedOk.uploadedBytes().length == 0 && cachedOk.error().isEmpty(),
                "P1-3: finalizeUploadedFont caches via sink");

            // (b) null sink returns raw bytes
            SettingsCoreClient.FontUploadResult noSink = SettingsCoreClient.finalizeUploadedFont(null, tmpPart, fuOk, null);
            check(noSink.ok() && !noSink.cachedLocally() && Arrays.equals(payload, noSink.uploadedBytes()),
                "P1-3: finalizeUploadedFont returns rawBytes when sink is null");

            // (c) sink throws RuntimeException -> gateway upload stays ok=true!
            SettingsCoreClient.FontUploadResult sinkThrows = SettingsCoreClient.finalizeUploadedFont(
                null, tmpPart, fuOk, new SettingsCoreClient.FontCacheSink() {
                    @Override public boolean onFontUploaded(Context ctx, String id, byte[] rawBytes) {
                        throw new IllegalStateException("disk full");
                    }
                    @Override public void onFontDeleted(Context ctx, String id) {}
                });
            check(sinkThrows.ok() && !sinkThrows.cachedLocally() && sinkThrows.font() != null
                && sinkThrows.duplicate() && sinkThrows.uploadedBytes().length == 0 && sinkThrows.error().isEmpty(),
                "P1-3: sink RuntimeException never flips succeeded upload to ok=false");

            // (d) sink throws OutOfMemoryError -> caught & upload stays ok=true!
            SettingsCoreClient.FontUploadResult sinkOom = SettingsCoreClient.finalizeUploadedFont(
                null, tmpPart, fuOk, new SettingsCoreClient.FontCacheSink() {
                    @Override public boolean onFontUploaded(Context ctx, String id, byte[] rawBytes) {
                        throw new OutOfMemoryError("simulated 40MB heap OOM");
                    }
                    @Override public void onFontDeleted(Context ctx, String id) {}
                });
            check(sinkOom.ok() && !sinkOom.cachedLocally() && sinkOom.font() != null
                && sinkOom.uploadedBytes().length == 0 && sinkOom.error().isEmpty(),
                "P1-3: OutOfMemoryError caught and upload stays ok=true");

            // (e) missing spool file IOException -> upload stays ok=true!
            File missing = new File(tmpPart.getParentFile(), tmpPart.getName() + ".missing");
            SettingsCoreClient.FontUploadResult missingFile = SettingsCoreClient.finalizeUploadedFont(null, missing, fuOk, null);
            check(missingFile.ok() && !missingFile.cachedLocally() && missingFile.uploadedBytes().length == 0,
                "P1-3: spool read IOException never flips succeeded upload to ok=false");
        } finally {
            if (tmpPart.exists() && !tmpPart.delete()) { /* cleanup best-effort */ }
        }
    }

    private static void testCoreClientExecMemPrivNotifyDeviceToolsAndOp() {
        // parseExecModeBody
        SettingsCoreClient.ExecModeResult emOk = SettingsCoreClient.parseExecModeBody(
            "{\"pref\":\"loader\",\"active\":\"loader\",\"must\":true,\"targetSdk\":36,\"pid\":999}");
        check(emOk.ok() && emOk.status() != null && "loader".equals(emOk.status().pref())
            && emOk.status().directDisabled() && emOk.status().pid() == 999L,
            "parseExecModeBody happy path");
        SettingsCoreClient.ExecModeResult emErr = SettingsCoreClient.parseExecModeBody(
            "{\"error\":\"bad mode\"}");
        check(!emErr.ok() && emErr.status() == null && "bad mode".equals(emErr.error()),
            "parseExecModeBody error field");
        SettingsCoreClient.ExecModeResult emFalse = SettingsCoreClient.parseExecModeBody(
            "{\"ok\":false,\"message\":\"disk err\"}");
        check(!emFalse.ok() && "disk err".equals(emFalse.error()), "parseExecModeBody ok=false");
        check(!SettingsCoreClient.parseExecModeBody("[]").ok(), "parseExecModeBody rejects non-object");
        check(!SettingsCoreClient.parseExecModeBody("{bad").ok(), "parseExecModeBody malformed JSON");

        // parseMemStatusBody & parseMemClearBody
        SettingsCoreClient.MemStatusResult msOk = SettingsCoreClient.parseMemStatusBody(
            "{\"ok\":true,\"enabled\":true,\"mem\":{\"total\":8589934592,\"available\":2147483648},\"apps\":[]}");
        check(msOk.ok() && msOk.status() != null && msOk.status().enabled()
            && msOk.status().totalBytes() == 8589934592L,
            "parseMemStatusBody happy path");
        SettingsCoreClient.MemStatusResult msFail = SettingsCoreClient.parseMemStatusBody(
            "{\"ok\":false,\"error\":\"shizuku needed\"}");
        check(!msFail.ok() && msFail.status() != null && "shizuku needed".equals(msFail.error()),
            "parseMemStatusBody ok=false");
        check(!SettingsCoreClient.parseMemStatusBody("{bad").ok(), "parseMemStatusBody malformed JSON");

        SettingsCoreClient.MemClearOutcome mcOk = SettingsCoreClient.parseMemClearBody(
            "{\"ok\":true,\"stopped\":[\"com.a.b\"],\"availableBefore\":100,\"availableAfter\":300}");
        check(mcOk.ok() && mcOk.result() != null && mcOk.result().stopped().size() == 1,
            "parseMemClearBody happy path");
        check(!SettingsCoreClient.parseMemClearBody("{\"ok\":false,\"message\":\"busy\"}").ok(),
            "parseMemClearBody ok=false");

        // parsePrivStatusBody (including P1-4 explicit ok:false with non-empty state!)
        SettingsCoreClient.PrivStatusResult privOk = SettingsCoreClient.parsePrivStatusBody(
            "{\"state\":\"ok\",\"installed\":true,\"running\":true,\"granted\":true,\"uid\":2000}");
        check(privOk.ok() && privOk.status() != null && privOk.status().isOk() && privOk.error().isEmpty(),
            "parsePrivStatusBody normal state=ok without ok key");

        SettingsCoreClient.PrivStatusResult privExplicitFalseWithState = SettingsCoreClient.parsePrivStatusBody(
            "{\"ok\":false,\"state\":\"ok\",\"installed\":true,\"message\":\"freeze_ack rejected\"}");
        check(!privExplicitFalseWithState.ok() && privExplicitFalseWithState.status() != null
            && "ok".equals(privExplicitFalseWithState.status().state())
            && "freeze_ack rejected".equals(privExplicitFalseWithState.error()),
            "P1-4: parsePrivStatusBody explicit ok:false with non-empty state returns ok=false + message");

        SettingsCoreClient.PrivStatusResult privExplicitFalseEmptyMsg = SettingsCoreClient.parsePrivStatusBody(
            "{\"ok\":false,\"state\":\"not_running\",\"message\":\"\",\"error\":\"daemon offline\"}");
        check(!privExplicitFalseEmptyMsg.ok() && "daemon offline".equals(privExplicitFalseEmptyMsg.error()),
            "P1-4: parsePrivStatusBody explicit ok:false falls back from empty message to error");

        SettingsCoreClient.PrivStatusResult privExplicitFalseBare = SettingsCoreClient.parsePrivStatusBody(
            "{\"ok\":false}");
        check(!privExplicitFalseBare.ok() && !privExplicitFalseBare.error().isEmpty(),
            "P1-4: parsePrivStatusBody bare ok:false returns ok=false with non-empty fallback");

        SettingsCoreClient.PrivStatusResult privUnreachable = SettingsCoreClient.parsePrivStatusBody(
            "{\"state\":\"unreachable\",\"error\":\"socket closed\"}");
        check(!privUnreachable.ok() && "socket closed".equals(privUnreachable.error()),
            "parsePrivStatusBody unreachable with error");

        SettingsCoreClient.PrivStatusResult privUnsupported = SettingsCoreClient.parsePrivStatusBody(
            "{\"state\":\"unsupported\"}");
        check(privUnsupported.ok() && privUnsupported.status() != null && privUnsupported.status().isUnsupported(),
            "parsePrivStatusBody unsupported remains ok=true with status.isUnsupported()");
        check(!SettingsCoreClient.parsePrivStatusBody("{bad").ok(), "parsePrivStatusBody malformed JSON");

        // parsePrivAuditBody
        check(SettingsCoreClient.parsePrivAuditBody("{\"ok\":true,\"supported\":true,\"items\":[]}").ok(),
            "parsePrivAuditBody happy path");
        SettingsCoreClient.PrivAuditResult paErr = SettingsCoreClient.parsePrivAuditBody(
            "{\"ok\":false,\"message\":\"audit unavailable\"}");
        check(!paErr.ok() && "audit unavailable".equals(paErr.error()),
            "parsePrivAuditBody preserves server message");
        SettingsCoreClient.PrivAuditResult paBare = SettingsCoreClient.parsePrivAuditBody("{\"ok\":false}");
        check(!paBare.ok() && "audit failed".equals(paBare.error()),
            "parsePrivAuditBody falls back to audit failed");

        // parsePrivActionBody
        SettingsCoreClient.PrivActionResult actWithState = SettingsCoreClient.parsePrivActionBody(
            "{\"ok\":true,\"message\":\"activated\",\"phantom\":\"warn\",\"state\":\"ok\",\"installed\":true,\"running\":true}");
        check(actWithState.ok() && "activated".equals(actWithState.message())
            && "warn".equals(actWithState.phantom()) && actWithState.hasStatus()
            && actWithState.status() != null && actWithState.status().isOk(),
            "parsePrivActionBody with embedded state");
        SettingsCoreClient.PrivActionResult actNoState = SettingsCoreClient.parsePrivActionBody(
            "{\"ok\":false,\"message\":\"\",\"error\":\"pair refused\"}");
        check(!actNoState.ok() && !actNoState.hasStatus() && actNoState.status() == null
            && "pair refused".equals(actNoState.message()),
            "parsePrivActionBody without state falls back from empty message to error");
        check(!SettingsCoreClient.parsePrivActionBody("{bad").ok(), "parsePrivActionBody malformed JSON");

        // parseNotifyBody
        SettingsCoreClient.NotifyResult nrOk = SettingsCoreClient.parseNotifyBody(
            "{\"ok\":true,\"done\":true,\"ask\":false,\"system\":true,\"chDone\":true,\"chAsk\":true}");
        check(nrOk.ok() && nrOk.status() != null && nrOk.status().done(), "parseNotifyBody happy path");
        SettingsCoreClient.NotifyResult nrFail = SettingsCoreClient.parseNotifyBody(
            "{\"ok\":false,\"error\":\"no perms\"}");
        check(!nrFail.ok() && "no perms".equals(nrFail.error()), "parseNotifyBody failure");

        // parseDeviceToolsBody (requireToolsArray=false vs true)
        String devWithTools = "{\"ok\":true,\"on\":true,\"tools\":[{\"name\":\"screenshot\",\"enabled\":true}],"
            + "\"a11y\":{\"mode\":\"auto\",\"idle\":15,\"connected\":true}}";
        SettingsCoreClient.DeviceToolsResult dtOk = SettingsCoreClient.parseDeviceToolsBody(devWithTools, true);
        check(dtOk.ok() && dtOk.status() != null && dtOk.status().hasTools()
            && dtOk.status().tools().size() == 1 && dtOk.error().isEmpty(),
            "parseDeviceToolsBody(..., true) succeeds when tools array present");

        String devNoTools = "{\"ok\":true,\"on\":true}";
        SettingsCoreClient.DeviceToolsResult dtRelaxed = SettingsCoreClient.parseDeviceToolsBody(devNoTools, false);
        check(dtRelaxed.ok() && dtRelaxed.status() != null && !dtRelaxed.status().hasTools(),
            "parseDeviceToolsBody(..., false) allows missing tools array");
        SettingsCoreClient.DeviceToolsResult dtStrict = SettingsCoreClient.parseDeviceToolsBody(devNoTools, true);
        check(!dtStrict.ok() && dtStrict.status() != null && !dtStrict.error().isEmpty(),
            "parseDeviceToolsBody(..., true) rejects missing tools array with localized save-failed error");

        SettingsCoreClient.DeviceToolsResult dtServerErr = SettingsCoreClient.parseDeviceToolsBody(
            "{\"ok\":false,\"message\":\"a11y blocked\"}", true);
        check(!dtServerErr.ok() && "a11y blocked".equals(dtServerErr.error()),
            "parseDeviceToolsBody(..., true) preserves server error message");
        check(!SettingsCoreClient.parseDeviceToolsBody("{bad", true).ok(),
            "parseDeviceToolsBody malformed JSON");

        // parseOpBody
        check(SettingsCoreClient.parseOpBody("").ok(), "SettingsCoreClient.parseOpBody empty -> ok");
        check(SettingsCoreClient.parseOpBody("{\"ok\":true,\"message\":\"done\"}").ok(), "parseOpBody ok=true");
        SettingsCoreClient.OpResult opImplicitErr = SettingsCoreClient.parseOpBody("{\"error\":\"not found\"}");
        check(!opImplicitErr.ok() && "not found".equals(opImplicitErr.message()),
            "parseOpBody treats error without ok key as failure");
        check(!SettingsCoreClient.parseOpBody("{bad").ok(), "parseOpBody malformed JSON");
    }

    // ── 3. SettingsOpsClient ──────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private static void testOpsClientPayloadAndPathBuilders() {
        // cliVersionsPath
        check("/api/claude/versions?lang=zh".equals(SettingsOpsClient.cliVersionsPath(null, false)),
            "cliVersionsPath null defaults to zh");
        check("/api/claude/versions?lang=zh&refresh=1".equals(SettingsOpsClient.cliVersionsPath("  ", true)),
            "cliVersionsPath blank + refresh");
        check("/api/claude/versions?lang=zh-Hant&refresh=1".equals(SettingsOpsClient.cliVersionsPath(" zh-Hant ", true)),
            "cliVersionsPath trims lang and adds refresh");
        check("/api/claude/versions?lang=en%20US".equals(SettingsOpsClient.cliVersionsPath("en US", false)),
            "cliVersionsPath URL-encodes spaces as %20");

        // buildCleanStoragePayload
        check(SettingsOpsClient.buildCleanStoragePayload("invalid", null) == null
            && SettingsOpsClient.buildCleanStoragePayload(null, null) == null,
            "buildCleanStoragePayload rejects unknown/null cat");
        Map<String, Object> cleanCache = SettingsOpsClient.buildCleanStoragePayload("cache", List.of("ignored"));
        check(cleanCache != null && "cache".equals(cleanCache.get("cat")) && !cleanCache.containsKey("picks"),
            "buildCleanStoragePayload cache omits picks");
        Map<String, Object> cleanJunk = SettingsOpsClient.buildCleanStoragePayload("junk", null);
        check(cleanJunk != null && "junk".equals(cleanJunk.get("cat")) && !cleanJunk.containsKey("picks"),
            "buildCleanStoragePayload junk");
        List<String> rawPicks = new ArrayList<>();
        rawPicks.add(null);
        rawPicks.add("");
        rawPicks.add("x".repeat(4096)); // rejected (>=4096)
        for (int i = 0; i < 210; i++) rawPicks.add("f" + i + ".tmp");
        Map<String, Object> cleanTmp = SettingsOpsClient.buildCleanStoragePayload("tmp", rawPicks);
        List<String> builtPicks = (List<String>) cleanTmp.get("picks");
        check("tmp".equals(cleanTmp.get("cat")) && builtPicks.size() == 200
            && "f0.tmp".equals(builtPicks.get(0)) && "f199.tmp".equals(builtPicks.get(199)),
            "buildCleanStoragePayload tmp filters invalid picks and caps at 200");

        // buildAutoCleanPayload (P1-2!)
        for (String sched : List.of("day", "week", "month", " WEEK ")) {
            Map<String, Object> ac = SettingsOpsClient.buildAutoCleanPayload(sched);
            check(ac != null && ac.get("autoClean") instanceof Map<?, ?>, "buildAutoCleanPayload(" + sched + ") non-null");
            Map<String, Object> inner = (Map<String, Object>) ac.get("autoClean");
            check(Boolean.TRUE.equals(inner.get("enabled"))
                && sched.trim().toLowerCase().equals(inner.get("every")),
                "P1-2: buildAutoCleanPayload(" + sched + ") emits BOTH enabled=true AND every=" + sched.trim().toLowerCase());
        }
        Map<String, Object> acOff = SettingsOpsClient.buildAutoCleanPayload("off");
        Map<String, Object> acOffInner = (Map<String, Object>) acOff.get("autoClean");
        check(Boolean.FALSE.equals(acOffInner.get("enabled")) && !acOffInner.containsKey("every"),
            "P1-2: buildAutoCleanPayload(off) emits enabled=false only");
        Map<String, Object> acFalseInner = (Map<String, Object>) SettingsOpsClient.buildAutoCleanPayload("FALSE").get("autoClean");
        check(Boolean.FALSE.equals(acFalseInner.get("enabled")), "buildAutoCleanPayload(FALSE) emits enabled=false");
        Map<String, Object> acOnInner = (Map<String, Object>) SettingsOpsClient.buildAutoCleanPayload("on").get("autoClean");
        check(Boolean.TRUE.equals(acOnInner.get("enabled")) && !acOnInner.containsKey("every"),
            "buildAutoCleanPayload(on) emits enabled=true only");
        check(SettingsOpsClient.buildAutoCleanPayload("yearly") == null
            && SettingsOpsClient.buildAutoCleanPayload((String) null) == null,
            "buildAutoCleanPayload rejects invalid/null single value");

        // 2-arg buildAutoCleanPayload(Boolean, String) remains intact
        Map<String, Object> ac2OnlyEvery = (Map<String, Object>) SettingsOpsClient.buildAutoCleanPayload(null, "month").get("autoClean");
        check(!ac2OnlyEvery.containsKey("enabled") && "month".equals(ac2OnlyEvery.get("every")),
            "2-arg buildAutoCleanPayload(null, month) preserves every-only semantics");
        Map<String, Object> ac2Both = (Map<String, Object>) SettingsOpsClient.buildAutoCleanPayload(Boolean.TRUE, "day").get("autoClean");
        check(Boolean.TRUE.equals(ac2Both.get("enabled")) && "day".equals(ac2Both.get("every")),
            "2-arg buildAutoCleanPayload(true, day)");
        check(SettingsOpsClient.buildAutoCleanPayload(null, null) == null
            && SettingsOpsClient.buildAutoCleanPayload(Boolean.TRUE, "bad") == null,
            "2-arg buildAutoCleanPayload rejects empty/bad every");

        // buildUpdatePrefPayload
        Map<String, Object> rawPatch = new LinkedHashMap<>();
        rawPatch.put("auto", Boolean.TRUE);
        rawPatch.put("ghProxy", Boolean.FALSE);
        rawPatch.put("channel", "pinned");
        rawPatch.put("version", "2.1.0");
        rawPatch.put("flavor", "36");
        rawPatch.put("unknown", "drop-me");
        Map<String, Object> updPayload = SettingsOpsClient.buildUpdatePrefPayload(rawPatch);
        check(updPayload.size() == 5 && Boolean.TRUE.equals(updPayload.get("auto"))
            && Boolean.FALSE.equals(updPayload.get("ghProxy")) && "pinned".equals(updPayload.get("channel"))
            && "2.1.0".equals(updPayload.get("version")) && "36".equals(updPayload.get("flavor"))
            && !updPayload.containsKey("unknown"),
            "buildUpdatePrefPayload keeps only whitelisted typed keys");
        Map<String, Object> badTypes = Map.of("auto", "yes", "channel", 123, "flavor", "a".repeat(4097));
        check(SettingsOpsClient.buildUpdatePrefPayload(badTypes).isEmpty()
            && SettingsOpsClient.buildUpdatePrefPayload(null).isEmpty(),
            "buildUpdatePrefPayload filters wrong types, overlong strings, null");

        // buildApplyUpdatePayload
        check(SettingsOpsClient.buildApplyUpdatePayload(null, "1.0") == null
            && SettingsOpsClient.buildApplyUpdatePayload("   ", "") == null,
            "buildApplyUpdatePayload rejects null/blank item");
        Map<String, Object> applyNoVer = SettingsOpsClient.buildApplyUpdatePayload(" app ", "  ");
        check("app".equals(applyNoVer.get("item")) && !applyNoVer.containsKey("version"),
            "buildApplyUpdatePayload trims item and omits blank version");
        Map<String, Object> applyWithVer = SettingsOpsClient.buildApplyUpdatePayload("agy", " 2.1.0 ");
        check("agy".equals(applyWithVer.get("item")) && "2.1.0".equals(applyWithVer.get("version")),
            "buildApplyUpdatePayload includes trimmed version");

        // buildReconcileFixPayload
        Map<String, Object> fixAll = SettingsOpsClient.buildReconcileFixPayload(true, List.of("ignored"));
        check("all".equals(fixAll.get("keys")), "buildReconcileFixPayload(true) emits keys=all");
        check(SettingsOpsClient.buildReconcileFixPayload(false, null) == null
            && SettingsOpsClient.buildReconcileFixPayload(false, List.of()) == null
            && SettingsOpsClient.buildReconcileFixPayload(false, Arrays.asList("", null, "k".repeat(201))) == null,
            "buildReconcileFixPayload rejects empty/all-invalid keys");
        List<String> manyKeys = new ArrayList<>();
        for (int i = 0; i < 205; i++) manyKeys.add("k" + i);
        Map<String, Object> fixMany = SettingsOpsClient.buildReconcileFixPayload(false, manyKeys);
        List<String> validKeys = (List<String>) fixMany.get("keys");
        check(validKeys.size() == 200 && "k0".equals(validKeys.get(0)) && "k199".equals(validKeys.get(199)),
            "buildReconcileFixPayload caps keys at 200");
    }

    private static void testOpsClientUpdateStorageReconcileDoctorAndAllParsers() {
        // parseUpdateStatusBody (including P1-1 refused message over stale error!)
        SettingsOpsClient.UpdateStatusResult updRefused = SettingsOpsClient.parseUpdateStatusBody(
            "{\"ok\":false,\"refused\":true,\"message\":\"只能装 targetSdk 36\",\"error\":\"old DNS timeout\",\"items\":[]}");
        check(!updRefused.ok() && updRefused.refused() && updRefused.status() != null
            && "只能装 targetSdk 36".equals(updRefused.error())
            && "只能装 targetSdk 36".equals(updRefused.status().error()),
            "P1-1: parseUpdateStatusBody surfaces refusal message over stale error");

        SettingsOpsClient.UpdateStatusResult updOk = SettingsOpsClient.parseUpdateStatusBody(
            "{\"ok\":true,\"error\":\"last check timed out\",\"items\":[{\"id\":\"app\",\"current\":\"1.0\",\"latest\":\"1.1\",\"state\":\"available\"}]}");
        check(updOk.ok() && !updOk.refused() && updOk.error().isEmpty()
            && "last check timed out".equals(updOk.status().error()),
            "parseUpdateStatusBody ok=true keeps status.error() while outer error is empty");
        check(!SettingsOpsClient.parseUpdateStatusBody("{bad").ok(), "parseUpdateStatusBody malformed JSON");

        // parseStorageBody (P2-4: report.ok()==false surfaces report.error()!)
        SettingsOpsClient.StorageResult stOk = SettingsOpsClient.parseStorageBody(
            "{\"ok\":true,\"scanning\":false,\"auto\":{\"enabled\":true,\"every\":\"week\"}}");
        check(stOk.ok() && stOk.error().isEmpty() && stOk.report().ok(),
            "parseStorageBody happy path");
        SettingsOpsClient.StorageResult stFailMsg = SettingsOpsClient.parseStorageBody(
            "{\"ok\":false,\"message\":\"storage busy\",\"error\":\"e_busy\"}");
        check(!stFailMsg.ok() && !stFailMsg.report().ok() && "storage busy".equals(stFailMsg.error())
            && "storage busy".equals(stFailMsg.report().error()),
            "P2-4: parseStorageBody returns ok=false and surfaces report.error() (message)");
        SettingsOpsClient.StorageResult stFailErr = SettingsOpsClient.parseStorageBody(
            "{\"ok\":false,\"error\":\"scan crashed\"}");
        check(!stFailErr.ok() && "scan crashed".equals(stFailErr.error()),
            "P2-4: parseStorageBody surfaces error when message absent");
        SettingsOpsClient.StorageResult stImplicitErr = SettingsOpsClient.parseStorageBody(
            "{\"error\":\"not allowed\"}");
        check(!stImplicitErr.ok() && "not allowed".equals(stImplicitErr.error()),
            "P2-4: parseStorageBody surfaces top-level error without ok key");
        SettingsOpsClient.StorageResult stBareFalse = SettingsOpsClient.parseStorageBody("{\"ok\":false}");
        check(!stBareFalse.ok() && "?".equals(stBareFalse.error()),
            "P2-4: parseStorageBody bare ok=false uses fallback '?'");
        check(!SettingsOpsClient.parseStorageBody("{bad").ok(), "parseStorageBody malformed JSON");

        // parseReconcileBody (P2-4: preserve server message/error instead of hardcoding!)
        SettingsOpsClient.ReconcileResult recOk = SettingsOpsClient.parseReconcileBody(
            "{\"ok\":true,\"supported\":true,\"at\":1700000000000,\"ms\":12,\"findings\":[]}");
        check(recOk.ok() && recOk.error().isEmpty() && recOk.status() != null && recOk.status().isClean(),
            "parseReconcileBody happy path");
        SettingsOpsClient.ReconcileResult recFailMsg = SettingsOpsClient.parseReconcileBody(
            "{\"ok\":false,\"message\":\"正在修补，请稍候\",\"error\":\"busy\"}");
        check(!recFailMsg.ok() && recFailMsg.status() != null && "正在修补，请稍候".equals(recFailMsg.error()),
            "P2-4: parseReconcileBody preserves server message over error");
        SettingsOpsClient.ReconcileResult recFailErr = SettingsOpsClient.parseReconcileBody(
            "{\"ok\":false,\"message\":\"\",\"error\":\"disk io error\"}");
        check(!recFailErr.ok() && "disk io error".equals(recFailErr.error()),
            "P2-4: parseReconcileBody preserves server error when message is empty");
        SettingsOpsClient.ReconcileResult recBareFalse = SettingsOpsClient.parseReconcileBody("{\"ok\":false}");
        check(!recBareFalse.ok() && "reconcile failed".equals(recBareFalse.error()),
            "P2-4: parseReconcileBody falls back to 'reconcile failed' when no server text");
        check(!SettingsOpsClient.parseReconcileBody("{bad").ok(), "parseReconcileBody malformed JSON");

        // parseCliDoctorBody
        SettingsOpsClient.CliDoctorResult docOk = SettingsOpsClient.parseCliDoctorBody(
            "{\"out\":\"agy 2.1.0\",\"err\":\"warn line\",\"code\":0,\"signal\":null,\"timeout\":false}");
        check(docOk.ok() && docOk.code() == 0 && !docOk.timeout() && docOk.error().isEmpty()
            && "agy 2.1.0\nwarn line".equals(docOk.combinedOutput()),
            "parseCliDoctorBody happy path and combinedOutput");
        SettingsOpsClient.CliDoctorResult docOutOnly = SettingsOpsClient.parseCliDoctorBody("{\"out\":\"only out\",\"code\":0}");
        check("only out".equals(docOutOnly.combinedOutput()), "combinedOutput out only");
        SettingsOpsClient.CliDoctorResult docErrOnly = SettingsOpsClient.parseCliDoctorBody("{\"err\":\"only err\",\"code\":1}");
        check(docErrOnly.ok() && docErrOnly.code() == 1 && "only err".equals(docErrOnly.combinedOutput()),
            "combinedOutput err only");
        SettingsOpsClient.CliDoctorResult docTimeout = SettingsOpsClient.parseCliDoctorBody(
            "{\"out\":\"\",\"err\":\"\",\"timeout\":true}");
        check(docTimeout.ok() && docTimeout.timeout() && docTimeout.code() == -1
            && "timeout".equals(docTimeout.error()),
            "parseCliDoctorBody timeout sets code=-1 and error=timeout");
        SettingsOpsClient.CliDoctorResult docSig = SettingsOpsClient.parseCliDoctorBody(
            "{\"out\":\"\",\"err\":\"\",\"signal\":\"SIGKILL\"}");
        check(docSig.ok() && docSig.code() == -1 && "SIGKILL".equals(docSig.signal()),
            "parseCliDoctorBody signal sets code=-1");
        SettingsOpsClient.CliDoctorResult docTopErr = SettingsOpsClient.parseCliDoctorBody(
            "{\"error\":\"agy missing\"}");
        check(!docTopErr.ok() && "agy missing".equals(docTopErr.error()),
            "parseCliDoctorBody top-level error without payload returns ok=false");
        check(!SettingsOpsClient.parseCliDoctorBody("{bad").ok(), "parseCliDoctorBody malformed JSON");

        // Remaining SettingsOpsClient parsers
        SettingsOpsClient.StorageCleanOutcome cleanOk = SettingsOpsClient.parseStorageCleanBody(
            "{\"ok\":true,\"freed\":1024,\"n\":2,\"skipped\":0}");
        check(cleanOk.ok() && cleanOk.result().freedBytes() == 1024L, "parseStorageCleanBody happy path");
        check(!SettingsOpsClient.parseStorageCleanBody("{\"ok\":false,\"message\":\"bad cat\"}").ok(),
            "parseStorageCleanBody ok=false");

        SettingsOpsClient.CliVersionsResult cvOk = SettingsOpsClient.parseCliVersionsBody(
            "{\"ok\":true,\"stable\":\"2.1.0\",\"latest\":\"2.2.0\",\"versions\":[\"2.2.0\",\"2.1.0\"]}",
            "2.1.0", "2.2.0");
        check(cvOk.ok() && cvOk.catalog().items().size() == 2 && cvOk.catalog().items().get(1).current()
            && cvOk.catalog().items().get(0).pinned(),
            "parseCliVersionsBody happy path with selection");
        check(!SettingsOpsClient.parseCliVersionsBody("{bad").ok(), "parseCliVersionsBody malformed JSON");

        SettingsOpsClient.IssueDraftResult idOk = SettingsOpsClient.parseIssueDraftBody(
            "{\"title\":\"t\",\"body\":\"b\",\"url\":\"https://github.com/org/repo/issues/new\"}");
        check(idOk.ok() && idOk.draft() != null, "parseIssueDraftBody happy path");
        check(!SettingsOpsClient.parseIssueDraftBody("{}").ok(), "parseIssueDraftBody empty fails");

        SettingsOpsClient.ReconcileFixResult rfOk = SettingsOpsClient.parseReconcileFixBody(
            "{\"ok\":true,\"running\":true,\"steps\":[{\"act\":\"mod\",\"msg\":\"repair\",\"state\":\"run\"}]}");
        check(rfOk.ok() && rfOk.progress() != null && rfOk.progress().running(),
            "parseReconcileFixBody happy path");
        check(!SettingsOpsClient.parseReconcileFixBody("{\"ok\":false,\"message\":\"busy\"}").ok(),
            "parseReconcileFixBody ok=false");

        SettingsOpsClient.EnvFactsResult efOk = SettingsOpsClient.parseEnvFactsBody(
            "{\"supported\":true,\"running\":false,\"pass\":5,\"fail\":[]}");
        check(efOk.ok() && efOk.facts() != null && efOk.facts().passCount() == 5, "parseEnvFactsBody happy path");
        check(!SettingsOpsClient.parseEnvFactsBody("{bad").ok(), "parseEnvFactsBody malformed JSON");

        SettingsOpsClient.LedgerResult lgOk = SettingsOpsClient.parseLedgerBody("{\"items\":[]}");
        check(lgOk.ok() && lgOk.supported() && lgOk.items().isEmpty(), "parseLedgerBody happy path");
        check(!SettingsOpsClient.parseLedgerBody("{\"error\":\"no ledger\"}").ok(), "parseLedgerBody missing items");

        SettingsOpsClient.RuntimeStatusResult rtOk = SettingsOpsClient.parseRuntimeStatusBody(
            "{\"product\":\"hachimia\",\"version\":\"v1.0\",\"pid\":42,\"ready\":true}");
        check(rtOk.ok() && rtOk.status() != null && rtOk.status().pid() == 42, "parseRuntimeStatusBody happy path");
        check(!SettingsOpsClient.parseRuntimeStatusBody("{bad").ok(), "parseRuntimeStatusBody malformed JSON");

        SettingsOpsClient.OpResult opFile = SettingsOpsClient.parseOpBody("{\"ok\":true,\"file\":\"diag.zip\"}");
        check(opFile.ok() && "diag.zip".equals(opFile.message()) && opFile.error().isEmpty(),
            "SettingsOpsClient.parseOpBody falls back to file when ok and message empty");
        SettingsOpsClient.OpResult opErr = SettingsOpsClient.parseOpBody("{\"ok\":false,\"message\":\"\",\"error\":\"boom\"}");
        check(!opErr.ok() && "boom".equals(opErr.error()),
            "SettingsOpsClient.parseOpBody falls back from empty message to error");
    }
}
