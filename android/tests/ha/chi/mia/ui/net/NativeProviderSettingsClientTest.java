package ha.chi.mia.ui.net;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.NativeProviderSettingsValues;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Change;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Field;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.OAuthReadiness;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Snapshot;
import ha.chi.mia.ui.net.NativeProviderSettingsClient.SaveResult;
import ha.chi.mia.ui.net.ToolGatewayClient.Reply;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Regression fixtures for the scoped routes and one-field mutations. No sockets or Android runtime. */
public final class NativeProviderSettingsClientTest {
    private static final String MODELS = "/api/models", SETTINGS = "/api/settings";
    private static final String PROVIDERS = "/api/providers", LOGIN = "/api/login/status";
    private static final String PERSONAL = "antigravity", ENTERPRISE = "antigravity-enterprise", GEMINI = "gemini-key";
    private static final String PRIVATE = "fixture-private-not-for-ui";
    private static final String PROVIDER_ROWS = """
        [{"id":"antigravity","label":"Personal","labelEn":"Personal","login":true,"plainHttp":false,"noAcpKeyChannel":false},
         {"id":"antigravity-enterprise","label":"Enterprise","login":true,"plainHttp":false,"noAcpKeyChannel":false},
         {"id":"gemini-key","label":"Gemini","login":false,"hasKey":false,"keyTail":"fixture-private-not-for-ui","plainHttp":false,"noAcpKeyChannel":false},
         {"id":"gemini-custom","label":"Custom","login":false,"hasKey":true,"baseUrl":"fixture-private-not-for-ui","plainHttp":true,"noAcpKeyChannel":false}]
        """;
    private static final String MODEL_ROWS = """
        [{"id":"gemini-fast","name":"fixture-private-not-for-ui"},{"id":"gemini-pro"},{"id":"gemini-pro"},
         {"id":"other-model"},{"id":"-flag"},{"id":"https://example.invalid"},{"id":"one\\u202etwo"},{"id":"bad space"},{"id":null}]
        """;
    private static int passed;

    private static class Wire implements NativeProviderSettingsClient.Wire {
        final List<String> calls = new ArrayList<>();
        final List<String> posts = new ArrayList<>();
        String active = PERSONAL, configuredProvider = null, model = "gemini-fast", effort = null, title = null;
        String modelRows = MODEL_ROWS, providerRows = PROVIDER_ROWS, defaultModel = null;
        Integer compact = null;
        Reply modelsOverride;
        Reply loginReply = reply(200, """
            {"loggedIn":true,"authMethod":"oauth-business","url":"fixture-private-not-for-ui",
             "email":"fixture-private-not-for-ui","last":{"output":"fixture-private-not-for-ui"}}
            """);
        Reply postReply = reply(409, "{\"error\":\"busy\",\"message\":\"" + PRIVATE + "\"}");
        boolean postFails, providersFail, modelsFail;
        int closes;

        @Override public Reply json(String method, String path, Map<String, ?> body, int timeout) throws IOException {
            calls.add(method + " " + path);
            if (method.equals("POST")) {
                if (!path.equals(SETTINGS)) throw new AssertionError("write escaped settings scope");
                posts.add(JsonWriter.stringify(body));
                if (postFails) throw new IOException(PRIVATE);
                return postReply;
            }
            if (!method.equals("GET") || body != null) throw new AssertionError("read unexpectedly had a body");
            return switch (path) {
                case MODELS -> {
                    if (modelsFail) throw new IOException(PRIVATE);
                    yield modelsOverride != null ? modelsOverride : catalog(active, model, defaultModel, modelRows);
                }
                case SETTINGS -> reply(200, settings(configuredProvider, model, effort, title, compact));
                case PROVIDERS -> {
                    if (providersFail) throw new IOException(PRIVATE);
                    yield reply(200, "{\"active\":\"" + active + "\",\"providers\":" + providerRows + "}");
                }
                case LOGIN -> loginReply;
                default -> throw new AssertionError("request escaped settings scope");
            };
        }
        @Override public void close() { closes++; }
    }

    private static Reply reply(int status, String json) { return new Reply(status, MiniJson.parse(json)); }

    private static Reply catalog(String provider, String model, String defaultModel, String entries) {
        return catalog(provider, model, defaultModel, entries, true);
    }

    private static Reply catalog(String provider, String model, String defaultModel, String entries, boolean nativeModels) {
        return reply(200, """
            {"globalProvider":%s,"provider":%s,"listProvider":%s,"current":%s,"defaultModel":%s,
             "nativeModels":%s,"effortLevels":["low","low","high","nonsense"],"models":%s,
             "providers":[{"id":"antigravity-enterprise","usable":true,"keyMode":"login","noAcpKeyChannel":false},
                          {"id":"gemini-key","usable":true,"keyMode":"key","noAcpKeyChannel":false},
                          {"id":"gemini-custom","usable":true,"keyMode":"key","noAcpKeyChannel":false}]}
            """.formatted(JsonWriter.stringify(provider), JsonWriter.stringify(provider), JsonWriter.stringify(provider),
                JsonWriter.stringify(model), JsonWriter.stringify(defaultModel), nativeModels, entries));
    }

    private static String settings(String provider, String model, String effort, String title, Integer compact) {
        return """
            {"provider":%s,"model":%s,"effort":%s,"titleModel":%s,"autoCompactWindow":%s,
             "allowedTools":["fixture-private-not-for-ui"],"workspace":"fixture-private-not-for-ui"}
            """.formatted(JsonWriter.stringify(provider), JsonWriter.stringify(model), JsonWriter.stringify(effort),
                JsonWriter.stringify(title), JsonWriter.stringify(compact));
    }

    private static Reply receipt(String provider, String model, String effort, String title, Integer compact) {
        return reply(200, """
            {"ok":true,"provider":%s,"settings":%s,"upstream":"fixture-private-not-for-ui"}
            """.formatted(JsonWriter.stringify(provider), settings(provider, model, effort, title, compact)));
    }

    private static void check(boolean predicate, String what) {
        if (!predicate) throw new AssertionError(what);
        passed++;
    }

    private static void invalid(Runnable action, String what) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { check(!expected.toString().contains(PRIVATE), what); return; }
        throw new AssertionError(what);
    }

    private static Snapshot withOAuth(Snapshot s, OAuthReadiness readiness) {
        return new Snapshot(s.providers(), s.settings(), s.catalog(), readiness);
    }

    private static void testReads() throws IOException {
        var wire = new Wire();
        try (var client = new NativeProviderSettingsClient(wire)) {
            var s = client.load();
            check(wire.calls.equals(List.of("GET " + MODELS, "GET " + SETTINGS, "GET " + PROVIDERS)), "page loads exact GETs only");
            check(s.oauth() == OAuthReadiness.NOT_CHECKED && !s.canSwitch(ENTERPRISE), "login-mode bit and catalog usable do not prove OAuth");
            check(s.canSwitch(GEMINI), "catalog can report a key selected through the environment");
            check(!s.canSwitch("gemini-custom"), "no activation of cleartext remote provider through this page");
            check(s.catalog().models().equals(List.of("gemini-fast", "gemini-pro")), "filter invalid menu entries and duplicates");
            check(s.catalog().effortChoices().equals(List.of("low", "high")), "valid catalog effort levels");
            check(!s.toString().contains(PRIVATE), "drop URLs, key tails, upstream names, paths and extra settings");
            try { s.catalog().models().add("mutated"); throw new AssertionError("mutable model list"); }
            catch (UnsupportedOperationException expected) { passed++; }
            wire.modelRows = "[]";
            check(client.load().catalog().models().isEmpty(), "empty catalog remains a successful empty result");
            wire.modelsOverride = reply(200, "{\"model\":\"" + PRIVATE + "\"}");
            check(client.load().catalog() == null, "malformed catalog is not a clean empty result");
            wire.modelsOverride = catalog(GEMINI, wire.model, null, MODEL_ROWS);
            check(client.load().catalog() == null, "catalog from another provider is discarded");
            wire.modelsOverride = catalog(PERSONAL, "gemini-pro", null, MODEL_ROWS);
            check(client.load().catalog() == null, "catalog from another default model is discarded");
            wire.modelsOverride = catalog(PERSONAL, "gemini-fast", null,
                "[{\"id\":\"_custom/model@v1+fast\"},{\"id\":\"bad://model\"},{\"id\":\"gemini-fast\"}]", false);
            var nonNative = client.load();
            check(nonNative.catalog().models().equals(List.of("_custom/model@v1+fast", "gemini-fast")),
                "non-native catalog accepts _/@/+ model IDs and rejects scheme-like ://");
            check(new Change(nonNative, Field.MODEL, "_custom/model@v1+fast").payload().equals(Map.of("model", "_custom/model@v1+fast")),
                "non-native model change accepts _/@/+ ID");
            invalid(() -> new Change(nonNative, Field.MODEL, "bad://model"), "scheme-like model ID rejected");
            wire.modelsOverride = null;
            wire.providersFail = true;
            try { client.load(); throw new AssertionError("failed providers should fail page load"); }
            catch (IOException expected) { check(!expected.toString().contains(PRIVATE) && expected.getCause() == null, "sanitized read error"); }
        }
    }

    private static void testSwitch() throws IOException {
        var wire = new Wire();
        try (var client = new NativeProviderSettingsClient(wire)) {
            var reviewed = client.load();
            invalid(() -> new Change(reviewed, Field.PROVIDER, PERSONAL), "same active provider rejected");
            invalid(() -> new Change(reviewed, Field.PROVIDER, "gemini-custom"), "unsafe provider rejected");
            invalid(() -> new Change(reviewed, Field.PROVIDER, "no/such"), "unknown provider rejected");
            var change = new Change(reviewed, Field.PROVIDER, GEMINI);
            check(client.save(change) == SaveResult.BUSY, "busy is distinct from generic failure");
            check(wire.posts.equals(List.of("{\"provider\":\"gemini-key\"}")), "busy sends one POST with only the provider and no retry");
            wire.postReply = receipt(GEMINI, null, null, null, null);
            check(client.save(change) == SaveResult.APPLIED, "provider receipt proves the expected provider was saved and selected");
            wire.postReply = receipt(PERSONAL, null, null, null, null);
            check(client.save(change) == SaveResult.UNCONFIRMED, "wrong provider in receipt is not success");
            wire.postReply = reply(200, "{\"ok\":true,\"provider\":\"gemini-key\",\"settings\":{\"provider\":\"antigravity\"}}");
            check(client.save(change) == SaveResult.UNCONFIRMED, "effective provider alone does not prove the settings write");
            wire.postFails = true;
            check(client.save(change) == SaveResult.UNCONFIRMED && wire.posts.size() == 5, "lost response does not retry write");
            wire.effort = "high";
            check(client.save(change) == SaveResult.CHANGED && wire.posts.size() == 5, "switch cannot reset an unseen effort change");
            wire.effort = null;
            wire.active = GEMINI;
            check(client.save(change) == SaveResult.CHANGED && wire.posts.size() == 5, "concurrent provider switch is not overwritten");
        }
    }

    private static void testOAuth() throws IOException {
        var wire = new Wire();
        try (var client = new NativeProviderSettingsClient(wire)) {
            var s = client.load();
            var oauth = client.checkOAuth();
            check(oauth == OAuthReadiness.ENTERPRISE && wire.calls.get(wire.calls.size() - 1).equals("GET " + LOGIN),
                "explicit preview probes only the existing login status route");
            check(wire.posts.isEmpty(), "checking authentication cannot mutate settings");
            var reviewed = withOAuth(s, oauth);
            check(!reviewed.ready(PERSONAL) && reviewed.canSwitch(ENTERPRISE), "only the reported OAuth method is eligible");
            var change = new Change(reviewed, Field.PROVIDER, ENTERPRISE);
            wire.loginReply = reply(200, "{\"loggedIn\":true,\"authMethod\":\"gemini-api-key\"}");
            check(client.save(change) == SaveResult.CHANGED && wire.posts.isEmpty(), "key auth does not prove enterprise OAuth");
            wire.loginReply = reply(200, "{\"loggedIn\":true,\"authMethod\":\"oauth-business\",\"stale\":true}");
            check(client.save(change) == SaveResult.UNAVAILABLE && wire.posts.isEmpty(), "stale proof is not used");
            wire.loginReply = reply(200, "{\"loggedIn\":true,\"authMethod\":\"oauth-business\",\"pending\":true}");
            check(client.save(change) == SaveResult.CHANGED && wire.posts.isEmpty(), "pending auth is not used");
            wire.loginReply = reply(200, "{\"loggedIn\":true,\"authMethod\":\"oauth-business\"}");
            wire.postReply = receipt(ENTERPRISE, null, null, null, null);
            check(client.save(change) == SaveResult.APPLIED && wire.posts.equals(List.of("{\"provider\":\"antigravity-enterprise\"}")),
                "OAuth activation writes only the selected provider after fresh status");
        }
    }

    private static void testDefaultEdits() throws IOException {
        var wire = new Wire();
        try (var client = new NativeProviderSettingsClient(wire)) {
            var s = client.load();
            invalid(() -> new Change(s, Field.MODEL, "not-offered"), "unknown model rejected");
            invalid(() -> new Change(s, Field.EFFORT, "max"), "unsupported effort rejected");
            var model = new Change(s, Field.MODEL, "gemini-pro");
            wire.title = "off";
            wire.postReply = receipt(PERSONAL, "gemini-pro", null, "off", null);
            check(client.save(model) == SaveResult.APPLIED && wire.posts.equals(List.of("{\"model\":\"gemini-pro\"}")),
                "changing a model leaves unrelated naming setting alone");
            wire.postReply = receipt(GEMINI, "gemini-pro", null, "off", null);
            check(client.save(model) == SaveResult.UNCONFIRMED, "model write on a different active provider is not verified");
            var effort = new Change(s, Field.EFFORT, "high");
            wire.postReply = receipt(PERSONAL, "gemini-pro", "high", "off", null);
            check(client.save(effort) == SaveResult.UNCONFIRMED, "effort receipt on a different model is not verified");
            wire.model = "gemini-pro";
            check(client.save(effort) == SaveResult.CHANGED && wire.posts.size() == 3, "effort selection for old model never posted");
            wire.model = "gemini-fast";
            wire.postReply = receipt(PERSONAL, "gemini-fast", "high", "off", null);
            check(client.save(effort) == SaveResult.APPLIED && wire.posts.get(3).equals("{\"effort\":\"high\"}"),
                "effort saves only its explicit setting");
            wire.postReply = receipt(PERSONAL, "gemini-fast", "high", "gemini-pro", null);
            var naming = new Change(client.load(), Field.TITLE_MODEL, "gemini-pro");
            check(client.save(naming) == SaveResult.APPLIED && wire.posts.get(4).equals("{\"titleModel\":\"gemini-pro\"}"),
                "selected catalog model saves only the naming setting");
            wire.model = null;
            check(client.load().catalog().effortChoices().isEmpty(), "do not promise the first model's levels when CLI chooses the model");
            wire.defaultModel = "gemini-pro";
            var implicitModelEffort = new Change(client.load(), Field.EFFORT, "high");
            wire.defaultModel = "gemini-fast";
            check(client.save(implicitModelEffort) == SaveResult.CHANGED && wire.posts.size() == 5, "changed provider default is also guarded");
            wire.modelsFail = true;
            var withoutCatalog = client.load();
            var follow = new Change(withoutCatalog, Field.TITLE_MODEL, null);
            wire.postReply = receipt(PERSONAL, null, null, null, null);
            check(client.save(follow) == SaveResult.APPLIED && wire.posts.get(5).equals("{\"titleModel\":null}"), "naming override can be removed without a catalog");
        }
    }

    private static void testCompactAndClose() throws IOException {
        var wire = new Wire();
        var client = new NativeProviderSettingsClient(wire);
        wire.modelsFail = true;
        var s = client.load();
        check(s.catalog() == null, "model failure does not hide independently loaded settings");
        check(NativeProviderSettingsValues.compactInput("0") == null && NativeProviderSettingsValues.compactInput(" ") == null,
            "blank or zero clears compact override");
        check(NativeProviderSettingsValues.compactInput("100000") == 100_000
            && NativeProviderSettingsValues.compactInput("1000000") == 1_000_000, "accept configured bounds");
        for (String raw : List.of("99999", "1000001", "100000.5", "-100000", "1e6", PRIVATE)) {
            invalid(() -> NativeProviderSettingsValues.compactInput(raw), "reject invalid compaction limits");
        }
        var change = new Change(s, Field.COMPACT, 150_000);
        wire.postReply = receipt(PERSONAL, null, null, null, 150_000);
        check(client.save(change) == SaveResult.APPLIED, "global compact config can be set during catalog failure");
        check(wire.posts.equals(List.of("{\"autoCompactWindow\":150000}")), "native integer sent without model metadata");
        wire.compact = 150_000;
        var clear = new Change(client.load(), Field.COMPACT, null);
        wire.postReply = reply(200, "{\"ok\":true,\"settings\":{}}");
        check(client.save(clear) == SaveResult.UNCONFIRMED, "missing compact field is not an acknowledged reset");
        wire.postReply = receipt(PERSONAL, null, null, null, null);
        check(client.save(clear) == SaveResult.APPLIED && wire.posts.get(2).equals("{\"autoCompactWindow\":null}"), "explicit compact reset to null");
        client.close();
        client.close();
        int calls = wire.calls.size();
        check(wire.closes == 1 && client.save(clear) == SaveResult.UNAVAILABLE && client.checkOAuth() == OAuthReadiness.UNAVAILABLE,
            "close is idempotent and stops future operations");
        check(wire.calls.size() == calls, "no transport calls after close");
    }

    private static void testCloseDuringPreflight() throws IOException {
        var owner = new AtomicReference<NativeProviderSettingsClient>();
        var wire = new Wire() {
            boolean initial = true;
            @Override public Reply json(String method, String path, Map<String, ?> body, int timeout) throws IOException {
                Reply response = super.json(method, path, body, timeout);
                if (path.equals(PROVIDERS)) {
                    if (initial) initial = false;
                    else owner.get().close(); // Screen leaves while the final read is in flight.
                }
                return response;
            }
        };
        try (var client = new NativeProviderSettingsClient(wire)) {
            owner.set(client);
            var change = new Change(client.load(), Field.PROVIDER, GEMINI);
            check(client.save(change) == SaveResult.UNAVAILABLE && wire.posts.isEmpty(), "close during preflight prevents POST");
        }
        check(wire.closes == 1, "cleanup does not close the transport twice");
    }

    public static void main(String[] args) throws IOException {
        testReads();
        testSwitch();
        testOAuth();
        testDefaultEdits();
        testCompactAndClose();
        testCloseDuringPreflight();
        System.out.println("PASS NativeProviderSettingsClientTest (" + passed + " assertions)");
    }
}
