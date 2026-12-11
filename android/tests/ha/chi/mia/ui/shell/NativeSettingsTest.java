package ha.chi.mia.ui.shell;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Run against the Java runner's output plus android.jar; no Android runtime calls. */
public final class NativeSettingsTest {
    public static void main(String[] args) {
        hostOwnedWrites();
        System.out.println("PASS NativeSettingsTest (save lifecycle)");
    }

    private static void hostOwnedWrites() {
        var worker = new ArrayDeque<Runnable>();
        var ui = new ArrayDeque<Runnable>();
        var readBacks = new ArrayList<NativeSettingsWrites.Scope>();
        var writes = new NativeSettingsWrites(worker::add, ui::add, readBacks::add);
        var scope = NativeSettingsWrites.Scope.PROVIDER;
        var attempts = new AtomicInteger();
        var visibleReceipts = new AtomicInteger();
        var pageAlive = new AtomicBoolean(true);
        check(writes.submit(scope, () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("simulated lost receipt");
        }, value -> false, value -> {
            if (pageAlive.get()) visibleReceipts.incrementAndGet();
        }), "start confirmed save");
        check(!writes.submit(scope, attempts::incrementAndGet, value -> true, value -> {}), "do not queue concurrent edits");
        pageAlive.set(false);
        worker.remove().run();
        check(readBacks.isEmpty(), "no readback before worker completes on the main thread");
        ui.remove().run();
        check(attempts.get() == 1 && worker.isEmpty(), "never retry an uncertain save");
        check(readBacks.equals(List.of(scope)) && visibleReceipts.get() == 0,
            "workspace reads provider after a lost receipt even if settings have closed");
        check(writes.submit(scope, () -> false, result -> result, result -> {}), "a later confirmed edit may start");
        worker.remove().run();
        ui.remove().run();
        check(readBacks.equals(List.of(scope)), "a definitive no-change response skips readback");
        check(writes.submit(NativeSettingsWrites.Scope.NONE, () -> true, value -> true, result -> {}), "accept a policy-only edit");
        worker.remove().run();
        ui.remove().run();
        check(readBacks.equals(List.of(scope)), "unrelated policies cannot trigger workspace model refresh");
        check(writes.submit(scope, attempts::incrementAndGet, value -> true, value -> {}), "accept before host teardown");
        writes.close();
        worker.remove().run();
        check(attempts.get() == 1 && ui.isEmpty(), "a queued action does not start after host teardown");
    }

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
