package ha.chi.mia;

import ha.chi.mia.ui.net.WorkIslandClient;

/** Tier-2 Android-jar contract tests for WorkIsland, Priv gate & WorkIslandClient. */
public final class WorkIslandHostTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) {
        // 1. WorkIsland pure helpers (Android 16/17 96dp shortCriticalText budget)
        check("读文件".equals(WorkIsland.shortChip("读文件", 0, 0, false)), "shortChip plain");
        check("读文件 2/5".equals(WorkIsland.shortChip("读文件", 2, 5, false)), "shortChip with todo");
        check("清单 2/5".equals(WorkIsland.shortChip("清单 2/5", 2, 5, false)), "shortChip avoids duplicate progress");
        check("执行命令2/3".equals(WorkIsland.shortChip("执行命令", 2, 3, false)), "shortChip tightens space for 4 CJK + progress");
        String longZh = WorkIsland.shortChip("整理上下文", 2, 3, false);
        check(longZh.endsWith(" 2/3") && longZh.length() <= 8, "shortChip preserves progress for long CJK title: " + longZh);
        check("Done".equals(WorkIsland.shortChip("", 0, 0, true)), "shortChip empty done fallback");
        check("Working".equals(WorkIsland.shortChip(null, 0, 0, false)), "shortChip null working fallback");
        String clipped = WorkIsland.shortChip("0123456789ABCDEFGH", 0, 0, false);
        check(clipped.length() <= 10 && clipped.endsWith("…"), "shortChip clipped within 96dp budget: " + clipped);

        check(WorkIsland.statusColor("waiting") == WorkIsland.COLOR_WAITING, "waiting color");
        check(WorkIsland.statusColor("done") == WorkIsland.COLOR_DONE, "done color");
        check(WorkIsland.statusColor("error") == WorkIsland.COLOR_ERROR, "error color");
        check(WorkIsland.statusColor("thinking") == WorkIsland.COLOR_WORKING, "default working color");

        // 1a. Native capsule exclusive state icons & dynamic progress ring helpers
        check("action".equals(WorkIsland.normalizeIconMode(null)), "normalizeIconMode null -> action");
        check("ring".equals(WorkIsland.normalizeIconMode("ring")), "normalizeIconMode ring");
        check("classic".equals(WorkIsland.normalizeIconMode("classic")), "normalizeIconMode classic");
        check("ic_work_thinking".equals(WorkIsland.stateIconName("thinking", false, "action")), "thinking icon");
        check("ic_work_searching".equals(WorkIsland.stateIconName("searching", false, "action")), "searching icon");
        check("ic_work_reading".equals(WorkIsland.stateIconName("reading", false, "action")), "reading icon");
        check("ic_work_writing".equals(WorkIsland.stateIconName("writing", false, "action")), "writing icon");
        check("ic_work_running".equals(WorkIsland.stateIconName("running", false, "action")), "running icon");
        check("ic_work_planning".equals(WorkIsland.stateIconName("planning", false, "action")), "planning icon");
        check("ic_work_subtask".equals(WorkIsland.stateIconName("subtask", false, "action")), "subtask icon");
        check("ic_work_waiting".equals(WorkIsland.stateIconName("waiting", false, "action")), "waiting icon");
        check("ic_work_error".equals(WorkIsland.stateIconName("error", false, "action")), "error icon");
        check("ic_work_done".equals(WorkIsland.stateIconName("done", true, "action")), "done icon");
        check("ic_work_error".equals(WorkIsland.stateIconName("error", true, "action")), "done+error keeps error icon");
        check("ic_work_island".equals(WorkIsland.stateIconName("searching", false, "classic")), "classic mode uses sparkle");
        check("ic_work_done".equals(WorkIsland.stateIconName("done", true, "classic")), "classic done uses checkmark");
        check(WorkIsland.shouldUseProgressRingIcon("ring", false, "writing", 3), "ring mode uses ring when todoTotal>0");
        check(!WorkIsland.shouldUseProgressRingIcon("ring", false, "waiting", 3), "ring mode keeps urgent bell for waiting");
        check(!WorkIsland.shouldUseProgressRingIcon("ring", false, "error", 3), "ring mode keeps alert for error");
        check(!WorkIsland.shouldUseProgressRingIcon("ring", true, "done", 3), "ring mode uses done icon when finished");
        check(!WorkIsland.shouldUseProgressRingIcon("action", false, "writing", 3), "action mode does not override with ring");
        check(Math.abs(WorkIsland.progressRingSweep(0, 3) - 42f) < 1e-4f, "ring sweep 0/3 keeps visible floor");
        check(Math.abs(WorkIsland.progressRingSweep(1, 3) - 120f) < 1e-4f, "ring sweep 1/3 = 120 deg");
        check(Math.abs(WorkIsland.progressRingSweep(2, 3) - 240f) < 1e-4f, "ring sweep 2/3 = 240 deg");
        check(Math.abs(WorkIsland.progressRingSweep(5, 3) - 360f) < 1e-4f, "ring sweep clamped to 360 deg");

        // Verify empty-message priv failure is NOT treated as unsupported
        check(!WorkIslandClient.parseHostBody("{\"ok\":false,\"message\":\"\"}").ok(), "empty priv error stays ok=false");

        // 2. Priv gateway-peer gate protects all mutating/activity island ops
        for (String op : new String[] { "island_set", "island_preview", "island_promo_settings" }) {
            check(Priv.requiresGatewayPeer(op), "Priv.requiresGatewayPeer(" + op + ")");
            check(Priv.hostOpGateError(op, false, true) != null, "non-gateway peer blocked for " + op);
            check(Priv.hostOpGateError(op, true, true) == null, "gateway peer allowed for " + op);
        }

        // 3. WorkIslandClient body parsers
        WorkIslandClient.GatewayResult gwOk = WorkIslandClient.parseGatewayBody(
            "{\"supported\":true,\"builtin\":true,\"wanted\":true,\"started\":true,\"error\":null}");
        check(gwOk.ok() && gwOk.status() != null && gwOk.status().wanted(), "client parseGatewayBody ok");
        check(!WorkIslandClient.parseGatewayBody("[]").ok(), "client parseGatewayBody rejects array");
        check(!WorkIslandClient.parseGatewayBody("{\"error\":\"forbidden\"}").ok(), "client parseGatewayBody error");

        WorkIslandClient.HostResult hostOk = WorkIslandClient.parseHostBody(
            "{\"ok\":true,\"builtin\":true,\"sdk\":36,\"systemSupported\":true,\"canPostPromoted\":true,\"iconMode\":\"action\"}");
        check(hostOk.ok() && hostOk.status() != null && hostOk.status().systemSupported()
            && "action".equals(hostOk.status().iconMode()), "client parseHostBody ok");
        WorkIslandClient.HostResult hostUnsup = WorkIslandClient.parseHostBody("{\"ok\":true,\"state\":\"unsupported\"}");
        check(hostUnsup.ok() && hostUnsup.status() != null && hostUnsup.status().isUnsupported(), "client parseHostBody unsupported");
        check(!WorkIslandClient.parseHostBody("{\"ok\":false,\"message\":\"boom\"}").ok(), "client parseHostBody error");

        WorkIslandClient.OpResult opOk = WorkIslandClient.parseOpBody("{\"ok\":true}");
        check(opOk.ok(), "client parseOpBody ok");
        check(!WorkIslandClient.parseOpBody("{\"ok\":false,\"error\":\"fail\"}").ok(), "client parseOpBody error");

        System.out.println("PASS WorkIslandHostTest (" + passed + " checks)");
    }
}
