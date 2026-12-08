package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.view.View;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import ha.chi.mia.ui.theme.NativeTheme;

/** Run against the Java runner's output plus android.jar; no Android runtime calls. */
public final class NativeSettingsTest {
    public static void main(String[] args) {
        geometry();
        customAccent();
        skinInventory();
        hostContract();
        hostOwnedWrites();
        System.out.println("PASS NativeSettingsTest (geometry, appearance, host API, save lifecycle)");
    }

    private static void geometry() {
        float tabletDensity = 2.5f;
        check(NativeSettingsLayout.wide(3408, tabletDensity), "landscape tablet uses a rail");
        check(NativeSettingsLayout.panelWidth(3408, tabletDensity, true) == 2011, "landscape width is 59%");
        check(NativeSettingsLayout.panelHeight(2272, tabletDensity, true) == 1227, "landscape height is 54%");
        check(NativeSettingsLayout.wide(2100, tabletDensity)
            && !NativeSettingsLayout.wide(2099, tabletDensity), "breakpoint uses density and measured width");
        check(NativeSettingsLayout.panelWidth(1000, tabletDensity, false) == 920, "narrow preserves side margins");
        check(NativeSettingsLayout.panelHeight(500, tabletDensity, true) == 440,
            "short window/IME uses available height, not a minimum taller than the window");
        check(NativeSettingsLayout.panelWidth(3000, 1f, true) == 960, "desktop width cap");
        check(NativeSettingsLayout.panelHeight(2200, 1f, true) == 680, "desktop height cap");
        for (int width : new int[] {1, 120, 320, 599, 600, 839, 840, 1363, 3200}) {
            for (int height : new int[] {1, 160, 360, 480, 760, 1024}) {
                boolean wide = NativeSettingsLayout.wide(width, 1f);
                int panelW = NativeSettingsLayout.panelWidth(width, 1f, wide);
                int panelH = NativeSettingsLayout.panelHeight(height, 1f, wide);
                check(panelW >= 1 && panelW <= width && panelH >= 1 && panelH <= height, "fit window");
            }
        }
    }

    private static void customAccent() {
        check("#12abef".equals(NativeSettingsGeneral.customAccent(" #12AbEf ")), "valid hex is normalized");
        check("#000000".equals(NativeSettingsGeneral.customAccent("#000000")), "black is allowed");
        for (String invalid : new String[] {null, "", "#123", "#11223344", "112233", "#00x011", "red", "#１２３４５６"}) {
            check(NativeSettingsGeneral.customAccent(invalid).isEmpty(), "reject non-#RRGGBB: " + invalid);
        }
    }

    private static void skinInventory() {
        check(Arrays.deepEquals(NativeSettingsGeneral.skinOptions(), new String[][] {
            {"shise", "拾色"}, {"native", "原生"}, {"qiusuo", "求索"}, {"zhuyue", "逐月"}, {"goucheng", "构成"}
        }), "General follows the standalone picker's five keys and labels");
    }

    private static void hostContract() {
        var sections = NativeSettingsDialog.Section.values();
        check(Arrays.equals(Arrays.stream(sections).map(Enum::name).toArray(String[]::new), new String[] {
            "GENERAL", "PROVIDER", "BEHAVIOR", "RUN", "STORAGE", "DEVICE", "UPDATE", "USAGE", "TROUBLE"
        }), "all nine sections in order");
        AtomicInteger calls = new AtomicInteger();
        Consumer<NativeTheme> callback = ignored -> calls.incrementAndGet();
        Map<NativeSettingsDialog.Section, Function<NativeTheme, NativeSettingsDialog.Page>> pages = Map.of(
            NativeSettingsDialog.Section.PROVIDER, ignored -> {
                calls.incrementAndGet();
                return new NativeSettingsDialog.Page(null, null);
            });
        // Unlike an Android activity, a null host plus the runner's non-DEV AppConfig is safe on the JVM.
        check(!NativeTheme.isDevBuild(), "runner uses production AppConfig stub");
        var window = NativeSettingsDialog.show((Activity) null, null, callback, pages,
            NativeSettingsDialog.Section.GENERAL, ignored -> calls.incrementAndGet());
        check(window == null && calls.get() == 0, "no work through the production/null-host gate");
        Runnable close = calls::incrementAndGet;
        NativeSettingsDialog.Page page = new NativeSettingsDialog.Page((View) null, close);
        check(page.view() == null && page.close() == close, "Page carries the host view and cleanup");
    }

    private static void hostOwnedWrites() {
        var worker = new ArrayDeque<Runnable>();
        var ui = new ArrayDeque<Runnable>();
        var readBacks = new ArrayList<NativeSettingsWrites.Scope>();
        var writes = new NativeSettingsWrites(worker::add, ui::add, readBacks::add);
        var scope = NativeSettingsWrites.Scope.PROVIDER;
        var attempts = new AtomicInteger();
        var visibleReceipts = new AtomicInteger();
        var pageAlive = new java.util.concurrent.atomic.AtomicBoolean(true);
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
