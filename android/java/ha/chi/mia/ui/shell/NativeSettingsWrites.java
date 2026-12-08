package ha.chi.mia.ui.shell;

import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Owns one confirmed mutation at a time, separately from the visible settings page. */
final class NativeSettingsWrites {
    enum Scope { NONE, MODEL, PROVIDER }

    private final Executor worker, ui;
    private final Consumer<Scope> readBack;
    private boolean busy;
    private volatile boolean closed;

    NativeSettingsWrites(Executor worker, Executor ui, Consumer<Scope> readBack) {
        this.worker = worker;
        this.ui = ui;
        this.readBack = readBack;
    }

    /** UI thread. Never queue a second edit or reissue a write whose receipt was lost. */
    <T> boolean submit(Scope scope, Supplier<T> write, Predicate<T> possibleChange, Consumer<T> receive) {
        if (busy || closed) return false;
        busy = true;
        worker.execute(() -> {
            if (closed) return;
            T result = once(write);
            ui.execute(() -> {
                busy = false;
                if (closed) return;
                // A closed page drops its late receipt, not the workspace's read of effective settings.
                if (scope != Scope.NONE && (result == null || possibleChange.test(result))) readBack.accept(scope);
                receive.accept(result);
            });
        });
        return true;
    }

    void close() { closed = true; }

    private static <T> T once(Supplier<T> write) {
        try { return write.get(); }
        catch (RuntimeException uncertain) { return null; } // Unknown receipt, with no raw exception text.
    }
}
