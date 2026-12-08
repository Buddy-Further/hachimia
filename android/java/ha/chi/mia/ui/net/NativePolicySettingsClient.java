package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PolicySettingsValues;
import ha.chi.mia.ui.model.PolicySettingsValues.Behavior;
import ha.chi.mia.ui.model.PolicySettingsValues.Execution;
import ha.chi.mia.ui.model.PolicySettingsValues.RunLimit;
import ha.chi.mia.ui.model.PolicySettingsValues.Storage;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Fixed authenticated routes for the DEV policy panels. Call from a worker thread. */
public final class NativePolicySettingsClient implements AutoCloseable {
    private static final String SETTINGS = "/api/settings";
    private static final String EXECUTION = "/api/exec-mode";
    private static final String STORAGE = "/api/storage";
    private static final int TIMEOUT_MS = 8000;

    public enum Failure { UNAVAILABLE, BAD_REPLY, HTTP, CHANGED, SAVE_UNCONFIRMED }
    public record Result<T>(T value, Failure failure, int status) {
        public boolean ok() { return failure == null; }
        private static <T> Result<T> value(T value) { return new Result<>(value, null, 0); }
        private static <T> Result<T> failure(Failure failure, int status) { return new Result<>(null, failure, status); }
    }

    // Production uses the signed transport, including proof before mutation, bounded replies,
    // no redirects, cancellation and no POST retry. The seam also allows a socket-free contract test.
    interface Transport extends AutoCloseable {
        ToolGatewayClient.Reply request(String method, String route, Map<String, ?> body) throws IOException;
        @Override void close();
    }

    private final Transport transport;
    private final AtomicBoolean closed = new AtomicBoolean();

    public NativePolicySettingsClient(Context ctx) { this(signedTransport(ctx)); }
    NativePolicySettingsClient(Transport transport) { this.transport = transport; }

    private static Transport signedTransport(Context ctx) {
        ToolGatewayClient gateway = new ToolGatewayClient(ctx);
        return new Transport() {
            @Override public ToolGatewayClient.Reply request(String method, String route, Map<String, ?> body)
                    throws IOException {
                return gateway.json(method, route, body, TIMEOUT_MS);
            }
            @Override public void close() { gateway.close(); }
        };
    }

    public Result<Behavior> readBehavior() { return read(SETTINGS, PolicySettingsValues::behavior); }
    public Result<RunLimit> readRunLimit() { return read(SETTINGS, PolicySettingsValues::runLimit); }
    public Result<Execution> readExecution() { return read(EXECUTION, PolicySettingsValues::execution); }
    // GET retrieves the previous scan. The separate scan and cleanup actions are not exposed here.
    public Result<Storage> readStorage() { return read(STORAGE, PolicySettingsValues::storage); }

    public Result<Behavior> saveBehavior(Behavior before, Behavior wanted) {
        var patch = before.patchTo(wanted);
        if (patch.isEmpty()) return Result.value(before);
        var current = readBehavior();
        if (!current.ok()) return current;
        // Best-effort conflict check: no compare-and-swap version is provided by the server.
        // The patch remains the exact confirmed keys even if another client changed an untouched field.
        if (!Collections.disjoint(patch.keySet(), before.patchTo(current.value()).keySet())) {
            return Result.failure(Failure.CHANGED, 0);
        }
        return write(patch, settings -> {
            Behavior saved = PolicySettingsValues.behavior(settings);
            if (!Collections.disjoint(patch.keySet(), saved.patchTo(wanted).keySet())) throw invalidReply();
            return saved;
        });
    }

    public Result<RunLimit> saveRunLimit(RunLimit before, int wanted) {
        var patch = before.patchTo(wanted);
        if (patch.isEmpty()) return Result.value(before);
        var current = readRunLimit();
        if (!current.ok()) return current;
        if (current.value().maximum() != before.maximum() || current.value().cap() < wanted) {
            return Result.failure(Failure.CHANGED, 0);
        }
        return write(patch, settings -> {
            RunLimit saved = PolicySettingsValues.runLimit(settings, current.value().cap());
            if (saved.maximum() != wanted) throw invalidReply();
            return saved;
        });
    }

    private <T> Result<T> read(String route, Function<Map<String, Object>, T> decode) {
        try {
            var reply = request("GET", route, null);
            if (!reply.ok()) return Result.failure(Failure.HTTP, reply.status());
            var data = reply.object();
            if (Boolean.FALSE.equals(data.get("ok")) || data.containsKey("error")) throw invalidReply();
            return Result.value(decode.apply(data));
        } catch (IOException e) {
            return Result.failure(Failure.UNAVAILABLE, 0);
        } catch (RuntimeException malformed) {
            return Result.failure(Failure.BAD_REPLY, 0);
        }
    }

    private <T> Result<T> write(Map<String, ?> patch, Function<Map<String, Object>, T> decode) {
        int status = 0;
        try {
            var reply = request("POST", SETTINGS, patch);
            status = reply.status();
            var receipt = reply.object();
            if (!reply.ok() || !Boolean.TRUE.equals(receipt.get("ok")) || receipt.containsKey("error")) {
                return Result.failure(Failure.SAVE_UNCONFIRMED, status);
            }
            return Result.value(decode.apply(MiniJson.asObj(receipt.get("settings"))));
        } catch (IOException | RuntimeException uncertain) {
            // A lost or malformed reply does not tell us whether the write arrived. Never resend it.
            return Result.failure(Failure.SAVE_UNCONFIRMED, status);
        }
    }

    private ToolGatewayClient.Reply request(String method, String route, Map<String, ?> body) throws IOException {
        checkOpen();
        var reply = transport.request(method, route, body);
        checkOpen();
        return reply;
    }

    private void checkOpen() throws InterruptedIOException {
        if (closed.get() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Policy panel closed");
    }

    private static IllegalArgumentException invalidReply() { return new IllegalArgumentException("Invalid policy reply"); }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) transport.close();
    }
}
