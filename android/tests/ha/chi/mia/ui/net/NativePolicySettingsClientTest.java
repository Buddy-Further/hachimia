package ha.chi.mia.ui.net;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PolicySettingsValues;
import ha.chi.mia.ui.model.PolicySettingsValues.Behavior;
import ha.chi.mia.ui.model.PolicySettingsValues.ExecutionMode;
import ha.chi.mia.ui.model.PolicySettingsValues.StorageMetric;
import ha.chi.mia.ui.net.NativePolicySettingsClient.Failure;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Socket-free gateway contract tests; no Android runtime objects or credentials. */
public final class NativePolicySettingsClientTest {
    private static final String SETTINGS = "/api/settings";
    private static final String BEHAVIOR = "{\"idleCompaction\":true,\"autoCompactWindow\":400000,\"guard\":true}";
    private static final String RUN = "{\"maxParallel\":3,\"maxParallelCap\":16,\"memGuard\":{\"enabled\":false}}";
    private static int assertions;

    public static void main(String[] args) throws Exception {
        validateInputs();
        exactPatchAndReceipt();
        parallelUsesCap();
        conflictAndFailuresDoNotRetry();
        readOnlyExecutionAndStorage();
        closeStopsFurtherRequests();
        closeWhileSavePreflightIsInFlight();
        System.out.println("PASS NativePolicySettingsClientTest (" + assertions + " assertions)");
    }

    private static void validateInputs() {
        eq(null, PolicySettingsValues.compactInput(" "));
        eq(null, PolicySettingsValues.compactInput("0"));
        eq(100000, PolicySettingsValues.compactInput("100000"));
        eq(1000000, PolicySettingsValues.compactInput("1000000"));
        eq(150000, PolicySettingsValues.compactInput("١٥٠٠٠٠"));
        for (String bad : new String[] {"1e6", "-1", "+100000", "99999", "1000001", "1.2", "9999999999"}) {
            rejects(() -> PolicySettingsValues.compactInput(bad));
        }
        eq(5, PolicySettingsValues.parallelInput(" 5 ", 5));
        for (String bad : new String[] {"", "5.5", "0", "6", "99999999999"}) {
            rejects(() -> PolicySettingsValues.parallelInput(bad, 5));
        }
    }

    private static void exactPatchAndReceipt() {
        var mock = new Script().step("GET", SETTINGS, null, 200, BEHAVIOR)
            // A separate provider editor changed the threshold; saving only idle must not reset it.
            .step("GET", SETTINGS, null, 200, "{\"idleCompaction\":true,\"autoCompactWindow\":600000}")
            .step("POST", SETTINGS, "{\"idleCompaction\":false}", 200,
                "{\"ok\":true,\"settings\":{\"idleCompaction\":false,\"autoCompactWindow\":600000}}")
            .step("GET", SETTINGS, null, 200, "{\"idleCompaction\":false,\"autoCompactWindow\":600000}")
            .step("POST", SETTINGS, "{\"autoCompactWindow\":null}", 200,
                "{\"ok\":true,\"settings\":{\"idleCompaction\":false,\"autoCompactWindow\":null}}")
            .step("GET", SETTINGS, null, 200, "{\"idleCompaction\":false,\"autoCompactWindow\":null}")
            .step("POST", SETTINGS, "{\"idleCompaction\":true,\"autoCompactWindow\":150000}", 200,
                "{\"ok\":true,\"settings\":{\"idleCompaction\":true,\"autoCompactWindow\":150000}}")
            .step("GET", SETTINGS, null, 200, "{\"idleCompaction\":true}");
        try (var client = new NativePolicySettingsClient(mock)) {
            Behavior before = client.readBehavior().value();
            eq(new Behavior(true, 400000), before);
            eq(before, client.saveBehavior(before, before).value()); // no-op sends nothing
            Behavior idleSaved = client.saveBehavior(before, new Behavior(false, 400000)).value();
            eq(new Behavior(false, 600000), idleSaved);
            Behavior cleared = client.saveBehavior(idleSaved, new Behavior(false, null)).value();
            eq(new Behavior(false, null), cleared);
            Behavior both = new Behavior(true, 150000);
            eq(both, client.saveBehavior(cleared, both).value());
            eq(Failure.BAD_REPLY, client.readBehavior().failure()); // missing key is not a clear override
        }
        mock.done();
    }

    private static void parallelUsesCap() {
        var mock = new Script().step("GET", SETTINGS, null, 200, RUN)
            .step("GET", SETTINGS, null, 200, RUN)
            .step("POST", SETTINGS, "{\"maxParallel\":4}", 200,
                "{\"ok\":true,\"settings\":{\"maxParallel\":4,\"memGuard\":{\"enabled\":true}}}")
            .step("GET", SETTINGS, null, 200, "{\"maxParallel\":4,\"maxParallelCap\":6}");
        try (var client = new NativePolicySettingsClient(mock)) {
            var loaded = client.readRunLimit().value();
            eq(3, loaded.maximum());
            eq(16, loaded.cap());
            eq(false, loaded.memoryGuardEnabled());
            eq(loaded, client.saveRunLimit(loaded, 3).value());
            rejects(() -> client.saveRunLimit(loaded, 17));
            var saved = client.saveRunLimit(loaded, 4).value();
            eq(4, saved.maximum());
            eq(16, saved.cap()); // cap is only on GET, not on the receipt
            eq(true, saved.memoryGuardEnabled());
            eq(Failure.CHANGED, client.saveRunLimit(saved, 7).failure()); // server cap lowered while editing
        }
        mock.done();
    }

    private static void conflictAndFailuresDoNotRetry() {
        var mock = new Script()
            .step("GET", SETTINGS, null, 200, "{\"idleCompaction\":true,\"autoCompactWindow\":800000}")
            .step("GET", SETTINGS, null, 403, "{\"error\":\"internal fixture\"}")
            .step("GET", SETTINGS, null, 200, BEHAVIOR)
            .lost("POST", SETTINGS, "{\"autoCompactWindow\":200000}")
            .step("GET", SETTINGS, null, 200, BEHAVIOR)
            .step("POST", SETTINGS, "{\"autoCompactWindow\":200000}", 500, "{\"error\":\"disk failure\"}")
            .step("GET", SETTINGS, null, 200, BEHAVIOR)
            .step("POST", SETTINGS, "{\"autoCompactWindow\":200000}", 200, "{\"ok\":false}")
            .step("GET", SETTINGS, null, 200, BEHAVIOR)
            .step("POST", SETTINGS, "{\"autoCompactWindow\":200000}", 200,
                "{\"ok\":true,\"settings\":{\"idleCompaction\":true,\"autoCompactWindow\":400000}}");
        try (var client = new NativePolicySettingsClient(mock)) {
            Behavior before = new Behavior(true, 400000), wanted = new Behavior(true, 200000);
            eq(Failure.CHANGED, client.saveBehavior(before, wanted).failure());
            var denied = client.saveBehavior(before, wanted);
            eq(Failure.HTTP, denied.failure());
            eq(403, denied.status());
            eq(Failure.SAVE_UNCONFIRMED, client.saveBehavior(before, wanted).failure());
            var rejected = client.saveBehavior(before, wanted);
            eq(Failure.SAVE_UNCONFIRMED, rejected.failure());
            eq(500, rejected.status());
            eq(Failure.SAVE_UNCONFIRMED, client.saveBehavior(before, wanted).failure());
            eq(Failure.SAVE_UNCONFIRMED, client.saveBehavior(before, wanted).failure());
        }
        mock.done();
    }

    private static void readOnlyExecutionAndStorage() {
        var mock = new Script()
            .step("GET", "/api/exec-mode", null, 200, "{\"active\":\"loader\",\"must\":true,\"pref\":\"direct\"}")
            .step("GET", "/api/exec-mode", null, 200, "{\"active\":\"unknown\",\"must\":false}")
            .step("GET", "/api/storage", null, 200,
                "{\"ok\":true,\"scan\":null,\"scanning\":false,\"auto\":{\"enabled\":false,\"every\":\"day\"}}")
            .step("GET", "/api/storage", null, 200, """
                {"ok":true,"scanning":true,"auto":{"enabled":true,"every":"week"},"history":[{"detail":"unprojected"}],
                  "scan":{"at":1724240300000,"device":{"free":1099511627776,"total":2199023255552},"app":null,
                          "cache":{"bytes":0},"tmp":{"bytes":1536},"junk":{"bytes":-1},
                          "sessions":{"bytes":4294967296,"top":[{"title":"unprojected","id":"fixture"}]},
                          "programs":{"workspace":128,"shared":null,"toolkit":1048576,"components":0,"sharedPath":"unprojected"}}}
                """)
            .step("GET", "/api/storage", null, 200, "{\"ok\":true,\"scanning\":false}");
        try (var client = new NativePolicySettingsClient(mock)) {
            var mode = client.readExecution().value();
            eq(ExecutionMode.LOADER, mode.active()); // actual running mode, not saved preference
            eq(true, mode.requiresLoader());
            eq(Failure.BAD_REPLY, client.readExecution().failure());
            var empty = client.readStorage().value();
            eq(null, empty.scan());
            eq(false, empty.scanning());
            eq(PolicySettingsValues.AutoCleanup.OFF, empty.autoCleanup());
            var last = client.readStorage().value();
            eq(true, last.scanning());
            eq(PolicySettingsValues.AutoCleanup.WEEKLY, last.autoCleanup());
            eq(1724240300000L, last.scan().at());
            eq(Map.of(StorageMetric.FREE, 1099511627776L, StorageMetric.TOTAL, 2199023255552L,
                StorageMetric.CACHE_ELIGIBLE, 0L, StorageMetric.TEMPORARY, 1536L, StorageMetric.SESSIONS, 4294967296L,
                StorageMetric.WORKSPACE, 128L, StorageMetric.TOOLKIT, 1048576L, StorageMetric.COMPONENTS, 0L), last.scan().sizes());
            eq("0 B", PolicySettingsValues.formatBytes(0, Locale.US));
            eq("1.5 KiB", PolicySettingsValues.formatBytes(1536, Locale.US));
            eq("1,5 KiB", PolicySettingsValues.formatBytes(1536, Locale.FRANCE));
            eq("4 GiB", PolicySettingsValues.formatBytes(4294967296L, Locale.US));
            eq("1 TiB", PolicySettingsValues.formatBytes(1099511627776L, Locale.US));
            eq(Failure.BAD_REPLY, client.readStorage().failure());
        }
        mock.done();
    }

    private static void closeStopsFurtherRequests() {
        var mock = new Script();
        var client = new NativePolicySettingsClient(mock);
        client.close();
        client.close();
        eq(Failure.UNAVAILABLE, client.readStorage().failure());
        eq(Failure.UNAVAILABLE, client.saveBehavior(new Behavior(true, null), new Behavior(false, null)).failure());
        mock.done();
    }

    private static void closeWhileSavePreflightIsInFlight() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), released = new CountDownLatch(1);
        var client = new NativePolicySettingsClient(new NativePolicySettingsClient.Transport() {
            @Override public ToolGatewayClient.Reply request(String method, String route, Map<String, ?> body) throws IOException {
                eq("GET", method); // a late read cannot trigger a POST after close
                eq(SETTINGS, route);
                eq(null, body);
                entered.countDown();
                try { if (!released.await(5, TimeUnit.SECONDS)) throw new AssertionError("Transport was not closed"); }
                catch (InterruptedException e) { throw new IOException(e); }
                return new ToolGatewayClient.Reply(200, MiniJson.parse(BEHAVIOR));
            }
            @Override public void close() { released.countDown(); }
        });
        var result = new AtomicReference<NativePolicySettingsClient.Result<Behavior>>();
        Thread worker = new Thread(() -> result.set(client.saveBehavior(new Behavior(true, 400000), new Behavior(false, null))));
        worker.start();
        try { eq(true, entered.await(5, TimeUnit.SECONDS)); }
        finally { client.close(); }
        worker.join(5000);
        eq(false, worker.isAlive());
        eq(Failure.UNAVAILABLE, result.get().failure());
    }

    private record Step(String method, String path, String body, int status, String json) {}

    private static final class Script implements NativePolicySettingsClient.Transport {
        final Queue<Step> steps = new ArrayDeque<>();
        int closeCount;

        Script step(String method, String path, String body, int status, String json) {
            steps.add(new Step(method, path, body, status, json));
            return this;
        }

        Script lost(String method, String path, String body) { return step(method, path, body, 0, ""); }

        @Override public ToolGatewayClient.Reply request(String method, String route, Map<String, ?> body) throws IOException {
            Step expected = steps.poll();
            if (expected == null) throw new AssertionError("Unexpected " + method + " " + route);
            eq(expected.method(), method);
            eq(expected.path(), route);
            eq(expected.body(), body == null ? null : JsonWriter.stringify(body));
            if (expected.status() == 0) throw new IOException("Synthetic lost response");
            return new ToolGatewayClient.Reply(expected.status(), MiniJson.parse(expected.json()));
        }

        @Override public void close() { closeCount++; }

        void done() {
            eq(true, steps.isEmpty());
            eq(1, closeCount);
        }
    }

    private static void rejects(Runnable call) {
        try { call.run(); }
        catch (IllegalArgumentException expected) { assertions++; return; }
        throw new AssertionError("Invalid input accepted");
    }

    private static synchronized void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + " but got " + actual);
        assertions++;
    }
}
