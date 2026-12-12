package ha.chi.mia.ui.model;

import ha.chi.mia.ui.model.WorkIslandModels.GatewayIslandStatus;
import ha.chi.mia.ui.model.WorkIslandModels.HostIslandStatus;
import ha.chi.mia.ui.model.WorkIslandModels.StatusSummary;

/** Tier-1 Pure-JVM regression tests for WorkIslandModels. */
public final class WorkIslandModelsTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) {
        // 1. Gateway status parsing
        GatewayIslandStatus gw = WorkIslandModels.parseGatewayStatus(
            "{\"supported\":true,\"builtin\":true,\"wanted\":true,\"started\":true,\"error\":null}");
        check(gw.supported() && gw.builtin() && gw.wanted() && gw.started() && gw.error().isEmpty(), "gateway ok status");

        GatewayIslandStatus gwErr = WorkIslandModels.parseGatewayStatus(
            "{\"supported\":false,\"builtin\":false,\"wanted\":false,\"started\":false,\"error\":{\"code\":\"blocked\",\"detail\":\"denied\"}}");
        check(!gwErr.supported() && "denied".equals(gwErr.error()), "gateway nested error parsing");

        // 2. Host status parsing
        HostIslandStatus host = WorkIslandModels.parseHostStatus(
            "{\"ok\":true,\"builtin\":true,\"sdk\":36,\"systemSupported\":true,\"canPostPromoted\":true,"
            + "\"lastPromotable\":true,\"notifEnabled\":true,\"chEnabled\":true,\"systemIsland\":true,\"iconMode\":\"ring\"}");
        check(host.ok() && host.sdk() == 36 && host.systemSupported() && host.canPostPromoted(), "host API 36 ok");
        check("ring".equals(host.iconMode()), "iconMode parsed as ring");

        HostIslandStatus unsup = WorkIslandModels.parseHostStatus("{\"ok\":true,\"state\":\"unsupported\"}");
        check(unsup.isUnsupported(), "unsupported state recognized");
        HostIslandStatus emptyErr = WorkIslandModels.parseHostStatus("{\"ok\":false,\"message\":\"\"}");
        check(!emptyErr.isUnsupported() && !emptyErr.ok(), "empty priv error must NOT be misclassified as unsupported");

        // 3. Status classification across all UI states
        StatusSummary s1 = WorkIslandModels.classify(host);
        check("ok".equals(s1.pillKind()) && "系统实时通知已就绪".equals(s1.detailKey())
            && !s1.showNotifBtn() && !s1.showPromoBtn(), "API 36 promoted ready");

        HostIslandStatus noPromo = WorkIslandModels.parseHostStatus(
            "{\"ok\":true,\"sdk\":36,\"systemSupported\":true,\"canPostPromoted\":false,\"notifEnabled\":true,\"chEnabled\":true,\"systemIsland\":true}");
        StatusSummary s2 = WorkIslandModels.classify(noPromo);
        check("warn".equals(s2.pillKind()) && s2.showPromoBtn() && !s2.showNotifBtn(), "API 36 promo missing");

        HostIslandStatus noNotif = WorkIslandModels.parseHostStatus(
            "{\"ok\":true,\"sdk\":36,\"systemSupported\":true,\"canPostPromoted\":false,\"notifEnabled\":false,\"chEnabled\":true,\"systemIsland\":true}");
        StatusSummary s3 = WorkIslandModels.classify(noNotif);
        check("warn".equals(s3.pillKind()) && s3.showNotifBtn() && !s3.showPromoBtn(), "notif disabled warning");

        HostIslandStatus api36SysOff = WorkIslandModels.parseHostStatus(
            "{\"ok\":true,\"sdk\":36,\"systemSupported\":true,\"notifEnabled\":true,\"chEnabled\":true,\"systemIsland\":false}");
        StatusSummary s4 = WorkIslandModels.classify(api36SysOff);
        check("neutral".equals(s4.pillKind()) && "已关闭系统实时通知，当前以同卡进度通知显示。".equals(s4.detailKey()),
            "API 36 systemIsland=false message accurate");

        HostIslandStatus progressOnly = WorkIslandModels.parseHostStatus(
            "{\"ok\":true,\"sdk\":34,\"systemSupported\":false,\"notifEnabled\":true,\"chEnabled\":true,\"systemIsland\":true}");
        StatusSummary s5 = WorkIslandModels.classify(progressOnly);
        check("neutral".equals(s5.pillKind()) && "进度通知".equals(s5.pillLabelKey())
            && "当前系统低于 Android 16，将以同卡进度通知显示。".equals(s5.detailKey()), "API < 36 progress fallback");

        // 4. Icon mode normalization
        check("action".equals(WorkIslandModels.normalizeIconMode(null)), "iconMode null -> action");
        check("action".equals(WorkIslandModels.normalizeIconMode("bogus")), "iconMode invalid -> action");
        check("ring".equals(WorkIslandModels.normalizeIconMode("ring")), "iconMode ring");
        check("classic".equals(WorkIslandModels.normalizeIconMode("classic")), "iconMode classic");
        check("action".equals(WorkIslandModels.parseHostStatus("{\"ok\":true}").iconMode()), "missing iconMode defaults action");

        System.out.println("PASS WorkIslandModelsTest (" + passed + " checks)");
    }
}
