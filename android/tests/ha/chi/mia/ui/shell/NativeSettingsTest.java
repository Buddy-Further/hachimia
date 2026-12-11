package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.settings.NativeSettingsOverlay;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Run against the Java runner's output plus android.jar; no Android runtime calls. */
public final class NativeSettingsTest {
    public static void main(String[] args) throws IOException {
        hostOwnedWrites();
        initialCategoryResolution();
        drawerSettingsEntryContracts();
        System.out.println("PASS NativeSettingsTest (save lifecycle + settings root & contracts)");
    }

    private static void initialCategoryResolution() {
        // Narrow phone: empty/null/unknown opens top-level settings list (null), ignoring lastWideCat
        check(NativeSettingsOverlay.resolveInitialCategory("", false, "general") == null,
            "narrow phone empty cat opens root list (null)");
        check(NativeSettingsOverlay.resolveInitialCategory(null, false, "provider") == null,
            "narrow phone null cat opens root list (null)");
        check(NativeSettingsOverlay.resolveInitialCategory("unknown", false, "storage") == null,
            "narrow phone unknown cat opens root list (null)");

        // Wide tablet: empty/null/unknown opens lastWideCat when valid, else falls back to "general"
        check("storage".equals(NativeSettingsOverlay.resolveInitialCategory("", true, "storage")),
            "wide tablet empty cat restores valid lastWideCat");
        check("general".equals(NativeSettingsOverlay.resolveInitialCategory("", true, null)),
            "wide tablet empty cat with null lastWideCat falls back to general");
        check("general".equals(NativeSettingsOverlay.resolveInitialCategory(null, true, "")),
            "wide tablet null cat with empty lastWideCat falls back to general");
        check("general".equals(NativeSettingsOverlay.resolveInitialCategory("bogus", true, "bogus")),
            "wide tablet unknown cat and unknown lastWideCat falls back to general");

        // Explicit deep links keep exact category on both narrow phone and wide tablet
        for (String cat : List.of("general", "provider", "update", "trouble")) {
            check(cat.equals(NativeSettingsOverlay.resolveInitialCategory(cat, false, "storage")),
                "narrow phone deep link keeps exact category: " + cat);
            check(cat.equals(NativeSettingsOverlay.resolveInitialCategory(cat, true, "storage")),
                "wide tablet deep link keeps exact category: " + cat);
        }
    }

    private static void drawerSettingsEntryContracts() throws IOException {
        String entrySrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSettingsEntry.java");
        check(entrySrc.contains("new Action(\"设置\", \"ic_settings\", false, false, \"\",\n"
                + "            () -> surfaces.openSettings(\"\", false, false))"),
            "NativeSettingsEntry 设置 drawer action opens top-level empty category");
        check(entrySrc.contains("new Action(\"头像与昵称\", \"ic_tool_edit\", false, false, \"\",\n"
                + "            () -> surfaces.openSettings(\"general\", false, true))"),
            "NativeSettingsEntry 头像与昵称 preserves general focusProfile deep link");
        check(entrySrc.contains("new Action(\"切换接口 / 账户\", \"ic_swap\", false, false, \"\",\n"
                + "            () -> surfaces.openSettings(\"provider\", false, false))"),
            "NativeSettingsEntry 切换接口 / 账户 preserves provider deep link");
        check(entrySrc.contains("new Action(\"更新\", \"ic_refresh\", false, false, updSmall,\n"
                + "            () -> surfaces.openSettings(\"update\", false, false))"),
            "NativeSettingsEntry 更新 preserves update deep link");
        check(entrySrc.contains("new Action(\"到 GitHub 反馈\", \"ic_tool_msg\", false, false, \"\",\n"
                + "            () -> surfaces.openSettings(\"trouble\", true, false))"),
            "NativeSettingsEntry 到 GitHub 反馈 preserves trouble triggerIssue deep link");
        check(entrySrc.contains("new Action(\"登录账户\", \"ic_swap\", true, false, \"\",\n"
                + "                () -> surfaces.openSettings(\"provider\", false, false))"),
            "NativeSettingsEntry 登录账户 preserves provider deep link");

        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        check(shellSrc.contains("drawerView.setChromeActions(this::toggleDrawer, () -> surfaces.openSettings(\"\", false, false));"),
            "NativeWorkspaceShell drawer chrome settings action opens top-level empty category");
        check(shellSrc.contains("composerView.clearIdleFocus();"),
            "NativeWorkspaceShell hideKeyboard clears composer idle focus");

        String overlaySrc = readRepoFile("android/java/ha/chi/mia/ui/settings/NativeSettingsOverlay.java");
        check(overlaySrc.contains("resolveInitialCategory(cat, wideMode, lastWideCat)")
                && overlaySrc.contains("if (target == null) navScroll.scrollTo(0, 0);")
                && overlaySrc.contains("for (ViewParent p = getParent(); p instanceof View pv; p = pv.getParent())"),
            "NativeSettingsOverlay uses resolveInitialCategory, resets root scroll, and walks ViewParent for width");
    }

    private static String readRepoFile(String relPath) throws IOException {
        String repoProp = System.getProperty("repo.root", "").trim();
        if (!repoProp.isEmpty()) {
            Path p = Paths.get(repoProp).resolve(relPath);
            if (Files.exists(p)) return Files.readString(p, StandardCharsets.UTF_8);
        }
        Path cur = Paths.get("").toAbsolutePath();
        while (cur != null) {
            Path candidate = cur.resolve(relPath);
            if (Files.exists(candidate)) return Files.readString(candidate, StandardCharsets.UTF_8);
            cur = cur.getParent();
        }
        throw new IOException("Cannot locate repo file: " + relPath);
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
