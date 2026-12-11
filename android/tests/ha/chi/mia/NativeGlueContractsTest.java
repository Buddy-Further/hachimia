package ha.chi.mia;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.composer.ComposerPermStripView;
import ha.chi.mia.ui.composer.ComposerPillBar;
import ha.chi.mia.ui.model.AdminRequest;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.LiveStatusCodec;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PathTarget;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.net.ToolAdminClient;
import ha.chi.mia.ui.net.WorkspaceFileClient;
import ha.chi.mia.ui.shell.NativeChatChrome;
import ha.chi.mia.ui.shell.NativeChatView;
import ha.chi.mia.ui.shell.NativeImageLoader;
import ha.chi.mia.ui.shell.NativePathRouteHelper;
import ha.chi.mia.ui.shell.NativeSessionMetaSync;
import ha.chi.mia.ui.shell.NativeSettingsEntry;
import ha.chi.mia.ui.shell.NativeSurfaceCoordinator;
import ha.chi.mia.ui.shell.NativeWorkspaceTools;
import ha.chi.mia.ui.shell.PathSaveAsStore;
import ha.chi.mia.ui.shell.QuotaPopoverHelper;
import ha.chi.mia.ui.shell.WorkspaceColumns;
import ha.chi.mia.ui.shell.WorkspaceGeometry;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.web.BrowserToolContent;
import ha.chi.mia.ui.web.DocumentToolPanel;
import ha.chi.mia.ui.web.NativeWebSurfacePane;
import ha.chi.mia.ui.web.SurfaceAssetLoader;
import ha.chi.mia.ui.web.SurfaceBridgeRouter;
import ha.chi.mia.ui.web.SurfaceLocalAssets;
import ha.chi.mia.ui.web.SurfaceSaveAsHelper;
import ha.chi.mia.ui.web.SurfaceViewerToolPanel;
import ha.chi.mia.ui.web.TerminalPane;
import ha.chi.mia.ui.web.ToolAdminPanel;
import ha.chi.mia.ui.widgets.PermCardActionsHelper;
import ha.chi.mia.ui.widgets.PermCardStateHelper;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tier-2 胶水设置开关与安全守卫契约测试（依赖 android.jar + AppConfig 桩，零 View 实例构造）。
 * 覆盖：UiMotion 开关、ui.msgActs 掩码、ui.extImg 与 NativeImageLoader SSRF 防御、
 * cc.qbWarn/cc.qbWarned 阈值与去重、cc.enterKey 与 cc_lay_fold。
 */
public final class NativeGlueContractsTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) throws IOException {
        testUiMotionSwitch();
        testMsgActsHideMaskParsing();
        testExtImgProtectionAndSsrfGuard();
        testQuotaWarnSwitchThresholdsAndDedup();
        testEnterKeyAndFoldLayoutPrefs();
        testSurfacePrefAllowlistAndQbWarnedContract();
        testAdversarialTerminalFontSizePersistence();
        testAdversarialArchiveJobPolling();
        testAdversarialSaveAsFileName();
        testToolStepJumpPathAndSurfaceViewerContracts();
        testAdversarialShellAndSecurityContracts();
        testBatch04SurfaceBridgeBehaviors();
        testBatch02InterruptAndPermContracts();
        testBatch03ChatStreamTasksAndBookmarksContracts();
        testBatch05ProjectPathPreviewOfficeContracts();
        testRedTeamBetaContracts();
        testRealDeviceRt3Regressions();
        testBatch06Contracts();
        testSurfaceWarmStandbyAndLocalFontContracts();

        System.out.println("PASS NativeGlueContractsTest (" + passed + " assertions)");
    }

    private static void testUiMotionSwitch() {
        try {
            UiMotion.setEnabled(true);
            check(UiMotion.enabled(), "UiMotion.setEnabled(true) -> enabled() == true");

            UiMotion.setEnabled(!"off".equals("off"));
            check(!UiMotion.enabled(), "cc.motion == \"off\" -> enabled() == false");

            UiMotion.setEnabled(!"off".equals("on"));
            check(UiMotion.enabled(), "cc.motion reset to \"on\" -> enabled() == true");

            UiMotion.setEnabled(!"off".equals(null));
            check(UiMotion.enabled(), "cc.motion null/default -> enabled() == true");
        } finally {
            UiMotion.setEnabled(true);
        }
    }

    private static void testMsgActsHideMaskParsing() {
        check(BlockHostCallbacks.HIDE_COPY == 1, "HIDE_COPY == 1");
        check(BlockHostCallbacks.HIDE_RESEND == 2, "HIDE_RESEND == 2");
        check(BlockHostCallbacks.HIDE_SHARE == 4, "HIDE_SHARE == 4");
        check(BlockHostCallbacks.HIDE_MARK == 8, "HIDE_MARK == 8");
        check(BlockHostCallbacks.HIDE_DEL == 16, "HIDE_DEL == 16");

        BlockHostCallbacks defaults = new BlockHostCallbacks() {
            @Override public void onCopyText(String text, String label) {}
            @Override public void onLinkClick(String url) {}
            @Override public void onImageClick(ImageBlock block) {}
            @Override public void onMathCardClick(MathBlock block) {}
            @Override public void onToggleToolGroup(String blockId) {}
            @Override public void onLongPressMessage(String msgId) {}
            @Override public boolean isToolGroupExpanded(String blockId) { return false; }
            @Override public int getCodeScrollX(String blockId) { return 0; }
            @Override public void saveCodeScrollX(String blockId, int scrollX) {}
        };
        check(defaults.getMsgActsHideMask(true) == 0 && defaults.getMsgActsHideMask(false) == 0,
            "BlockHostCallbacks default getMsgActsHideMask returns 0");

        check(NativeChatView.parseMsgActsHideMask("{}", true) == 0
                && NativeChatView.parseMsgActsHideMask("{}", false) == 0,
            "empty {} yields mask 0");
        check(NativeChatView.parseMsgActsHideMask(null, true) == 0
                && NativeChatView.parseMsgActsHideMask("", false) == 0
                && NativeChatView.parseMsgActsHideMask("{bad", true) == 0,
            "null/empty/malformed ui.msgActs yields mask 0");

        String cfg = "{\"user\":[\"copy\",\"mark\"],\"bot\":[\"del\"]}";
        int userMask = NativeChatView.parseMsgActsHideMask(cfg, true);
        int botMask = NativeChatView.parseMsgActsHideMask(cfg, false);
        check(userMask == (BlockHostCallbacks.HIDE_COPY | BlockHostCallbacks.HIDE_MARK),
            "user [copy, mark] -> HIDE_COPY | HIDE_MARK");
        check(botMask == BlockHostCallbacks.HIDE_DEL,
            "bot [del] -> HIDE_DEL");

        String allCfg = "{\"user\":[\"copy\",\"resend\",\"share\",\"mark\",\"del\",\"unknown_key\"]}";
        int allMask = NativeChatView.parseMsgActsHideMask(allCfg, true);
        int expectedAll = BlockHostCallbacks.HIDE_COPY | BlockHostCallbacks.HIDE_RESEND
            | BlockHostCallbacks.HIDE_SHARE | BlockHostCallbacks.HIDE_MARK | BlockHostCallbacks.HIDE_DEL;
        check(allMask == expectedAll, "all 5 valid keys combined and unknown key ignored");
    }

    private static void testExtImgProtectionAndSsrfGuard() {
        check(NativeImageLoader.isExtImgAuto("auto"), "ui.extImg == \"auto\" disables protection");
        check(!NativeImageLoader.isExtImgAuto(null), "ui.extImg == null keeps protection enabled");
        check(!NativeImageLoader.isExtImgAuto(""), "ui.extImg == \"\" keeps protection enabled");
        check(!NativeImageLoader.isExtImgAuto("click"), "ui.extImg == \"click\" keeps protection enabled");

        check(NativeImageLoader.isSafeExternalImageUrl("https://cdn.example.com/images/pic.png"),
            "public https URL allowed");
        check(NativeImageLoader.isSafeExternalImageUrl("http://93.184.216.34/pic.jpg"),
            "public http IP URL allowed");
        check(NativeImageLoader.isSafeExternalImageUrl("https://0x0.st/abc.png"),
            "domain starting with 0x (0x0.st) allowed");
        check(NativeImageLoader.isSafeExternalImageUrl("https://0x.org/logo.png"),
            "domain starting with 0x (0x.org) allowed");
        check(NativeImageLoader.isSafeExternalImageUrl("https://01.sub.example.com/a.png"),
            "domain with numeric subdomain (01.sub.example.com) allowed");
        check(NativeImageLoader.isSafeExternalImageUrl("https://[2606:2800:220:1:248:1893:25c8:1946]/a.png"),
            "public IPv6 URL allowed");

        for (String blocked : List.of(
            "",
            "file:///sdcard/a.png",
            "javascript:alert(1)",
            "data:image/png;base64,AAAA",
            "http://127.0.0.1:" + AppConfig.PORT + "/api/file?path=%2Fetc%2Fhosts",
            "http://127.0.0.1/a.png",
            "https://127.0.0.1:8443/a.png",
            "http://localhost/a.png",
            "http://localhost:9793/a.png",
            "http://sub.localhost/a.png",
            "http://127.0.0.2/a.png",
            "http://[::1]/a.png",
            "http://[::1]:9793/a.png",
            "http://0.0.0.0/a.png",
            "http://10.0.0.1/a.png",
            "http://172.16.0.1/a.png",
            "http://172.31.255.254/a.png",
            "http://192.168.1.1/a.png",
            "http://169.254.169.254/latest/meta-data",
            "http://[fc00::1]/a.png",
            "http://[fe80::1]/a.png",
            "http://printer.local/a.png",
            "http://0177.0.0.1/a.png",
            "http://012.0.0.1/a.png",
            "http://0177.0.0.1:9793/api/status",
            "http://0177.00.00.01/a.png",
            "http://0300.0250.0.1/a.png",
            "http://0x7f000001/a.png",
            "http://0x7f.0.0.1/a.png",
            "http://127.1/a.png",
            "http://2130706433/a.png",
            "https://[64:ff9b::127.0.0.1]/a.png",
            "https://[64:ff9b:1::10.0.0.1]/a.png",
            "https://[::ffff:0:127.0.0.1]/a.png",
            "https://[::127.0.0.1]/a.png",
            "https://[::ffff:127.0.0.1]/a.png"
        )) {
            check(!NativeImageLoader.isSafeExternalImageUrl(blocked),
                "SSRF/loopback/private URL rejected: " + blocked);
        }
        check(!NativeImageLoader.isSafeExternalImageUrl(null), "null URL rejected");
    }

    private static void testQuotaWarnSwitchThresholdsAndDedup() {
        check(QuotaPopoverHelper.isQuotaWarnEnabled(null), "cc.qbWarn null -> default true");
        check(QuotaPopoverHelper.isQuotaWarnEnabled(""), "cc.qbWarn empty -> default true");
        check(QuotaPopoverHelper.isQuotaWarnEnabled("{}"), "cc.qbWarn {} -> default true");
        check(QuotaPopoverHelper.isQuotaWarnEnabled("{\"quota\":true}"), "cc.qbWarn {\"quota\":true} -> true");
        check(!QuotaPopoverHelper.isQuotaWarnEnabled("{\"quota\":false}"), "cc.qbWarn {\"quota\":false} -> false");
        check(QuotaPopoverHelper.isQuotaWarnEnabled("{malformed"), "cc.qbWarn malformed -> default true");

        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(79.9) == 0, "79.9% -> threshold 0");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(80.0) == 80, "80.0% -> threshold 80");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(94.9) == 80, "94.9% -> threshold 80");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(95.0) == 95, "95.0% -> threshold 95");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(100.0) == 95, "100.0% -> threshold 95");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(Double.POSITIVE_INFINITY) == 0,
            "Double.POSITIVE_INFINITY ignored -> threshold 0");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(Double.NEGATIVE_INFINITY) == 0,
            "Double.NEGATIVE_INFINITY ignored -> threshold 0");
        check(QuotaPopoverHelper.resolveQuotaWarnThreshold(Double.NaN) == 0,
            "Double.NaN ignored -> threshold 0");

        ComposerModels.QuotaBrief q75 = new ComposerModels.QuotaBrief(
            "额度 75%", "d", 75.0, false, 75.0, 20.0, "acct", 1000L, 0,
            List.of(new ComposerModels.QuotaBucket("5h", "5 小时", 75.0, "14:15"))
        );
        ComposerModels.QuotaBrief q82 = new ComposerModels.QuotaBrief(
            "额度 82%", "d", 82.0, true, 82.0, 20.0, "acct", 1000L, 0,
            List.of(new ComposerModels.QuotaBucket("5h", "5 小时", 82.0, "14:15"))
        );
        ComposerModels.QuotaBrief q96 = new ComposerModels.QuotaBrief(
            "额度 96%", "d", 96.0, true, 96.0, 20.0, "acct", 1000L, 0,
            List.of(new ComposerModels.QuotaBucket("5h", "5 小时", 96.0, "14:15"))
        );
        ComposerModels.QuotaBrief qNextWin85 = new ComposerModels.QuotaBrief(
            "额度 85%", "d", 85.0, true, 85.0, 20.0, "acct", 2000L, 0,
            List.of(new ComposerModels.QuotaBucket("5h", "5 小时", 85.0, "19:15"))
        );

        QuotaPopoverHelper.QuotaWarnResult disabled = QuotaPopoverHelper.evaluateQuotaWarnings("{\"quota\":false}", "{}", q96);
        check(disabled != null && disabled.message().isEmpty(), "disabled cc.qbWarn suppresses 96% warning");

        QuotaPopoverHelper.QuotaWarnResult under = QuotaPopoverHelper.evaluateQuotaWarnings("{}", "{}", q75);
        check(under != null && under.message().isEmpty(), "75% under 80% threshold emits no warning");

        QuotaPopoverHelper.QuotaWarnResult warn80 = QuotaPopoverHelper.evaluateQuotaWarnings("{}", "{}", q82);
        check(warn80 != null && !warn80.message().isEmpty(), "82% triggers 80% threshold warning");

        QuotaPopoverHelper.QuotaWarnResult dedup80 = QuotaPopoverHelper.evaluateQuotaWarnings("{}", warn80.updatedWarnedJson(), q82);
        check(dedup80 != null && dedup80.message().isEmpty(), "82% in same reset window deduped via cc.qbWarned");

        QuotaPopoverHelper.QuotaWarnResult warn95 = QuotaPopoverHelper.evaluateQuotaWarnings("{}", warn80.updatedWarnedJson(), q96);
        check(warn95 != null && !warn95.message().isEmpty(), "96% escalates past 80% dedup and triggers 95% warning");

        QuotaPopoverHelper.QuotaWarnResult dedup95 = QuotaPopoverHelper.evaluateQuotaWarnings("{}", warn95.updatedWarnedJson(), q96);
        check(dedup95 != null && dedup95.message().isEmpty(), "96% in same reset window deduped via cc.qbWarned");

        QuotaPopoverHelper.QuotaWarnResult nextWin = QuotaPopoverHelper.evaluateQuotaWarnings("{}", warn95.updatedWarnedJson(), qNextWin85);
        check(nextWin != null && !nextWin.message().isEmpty(), "new reset window triggers fresh 80% warning");

        ComposerModels.QuotaBrief qNonFinite = new ComposerModels.QuotaBrief(
            "额度", "d", Double.NaN, false, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, "acct", 3000L, 0,
            List.of(
                new ComposerModels.QuotaBucket("5h", "5 小时", Double.POSITIVE_INFINITY, "14:15"),
                new ComposerModels.QuotaBucket("7d", "每周", Double.NaN, "12/12")
            )
        );
        QuotaPopoverHelper.QuotaWarnResult nonFiniteRes = QuotaPopoverHelper.evaluateQuotaWarnings("{}", "{}", qNonFinite);
        check(nonFiniteRes != null && nonFiniteRes.message().isEmpty(),
            "non-finite pct (NaN/+Infinity/-Infinity) ignored by evaluateQuotaWarnings");
    }

    private static void testEnterKeyAndFoldLayoutPrefs() {
        check(ComposerPillBar.isEnterToSend("send"), "cc.enterKey == \"send\" -> enter sends");
        check(ComposerPillBar.isEnterToSend(null), "cc.enterKey == null -> default enter sends");
        check(ComposerPillBar.isEnterToSend(""), "cc.enterKey == \"\" -> default enter sends");
        check(!ComposerPillBar.isEnterToSend("newline"), "cc.enterKey == \"newline\" -> enter inserts newline");

        check(ComposerPillBar.shouldSendOnEnterKey("send", false, false), "send mode: bare Enter sends");
        check(!ComposerPillBar.shouldSendOnEnterKey("send", false, true), "send mode: Shift+Enter inserts newline");
        check(ComposerPillBar.shouldSendOnEnterKey("send", true, false), "send mode: Ctrl+Enter sends");

        check(!ComposerPillBar.shouldSendOnEnterKey("newline", false, false), "newline mode: bare Enter does not send");
        check(!ComposerPillBar.shouldSendOnEnterKey("newline", false, true), "newline mode: Shift+Enter does not send");
        check(ComposerPillBar.shouldSendOnEnterKey("newline", true, false), "newline mode: Ctrl+Enter sends");

        int sendIme = ComposerPillBar.imeOptionsForEnterKey("send");
        int nlIme = ComposerPillBar.imeOptionsForEnterKey("newline");
        check((sendIme & EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEND
                && (sendIme & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
                && (sendIme & EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0,
            "send mode sets IME_ACTION_SEND without NO_ENTER_ACTION");
        check((nlIme & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                && (nlIme & EditorInfo.IME_MASK_ACTION) == 0,
            "newline mode sets IME_FLAG_NO_ENTER_ACTION");
        check((ComposerPillBar.rawInputTypeForEnterKey("send") & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0,
            "send mode omits TYPE_TEXT_FLAG_MULTI_LINE on rawInputType so IME shows Send key");
        check((ComposerPillBar.rawInputTypeForEnterKey("newline") & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0,
            "newline mode enables TYPE_TEXT_FLAG_MULTI_LINE on rawInputType");
        check(ComposerPillBar.shouldSendOnEditorAction("send", EditorInfo.IME_ACTION_SEND, true, false, false),
            "soft IME_ACTION_SEND triggers send in send mode");
        check(ComposerPillBar.shouldSendOnEditorAction("send", EditorInfo.IME_ACTION_DONE, true, false, false),
            "soft IME_ACTION_DONE triggers send in send mode");
        check(!ComposerPillBar.shouldSendOnEditorAction("newline", EditorInfo.IME_ACTION_SEND, true, false, false),
            "soft IME_ACTION_SEND suppressed in newline mode");
        check(!ComposerPillBar.shouldSendOnEditorAction("send", EditorInfo.IME_NULL, false, false, false),
            "IME_NULL ACTION_UP does not double-send");
        check(!ComposerPillBar.shouldSendOnEditorAction("send", EditorInfo.IME_NULL, true, false, true),
            "IME_NULL Shift+Enter does not send");
        check(ComposerPillBar.shouldSendOnEditorAction("newline", EditorInfo.IME_NULL, true, true, false),
            "IME_NULL Ctrl+Enter sends in newline mode");
        check(ComposerPillBar.RECEIVE_CONTENT_MIME_TYPES != null && ComposerPillBar.RECEIVE_CONTENT_MIME_TYPES.length > 0,
            "RECEIVE_CONTENT_MIME_TYPES non-empty");
        for (String mime : ComposerPillBar.RECEIVE_CONTENT_MIME_TYPES) {
            check(mime != null && !mime.isEmpty() && !mime.startsWith("*") && mime.indexOf('/') > 0,
                "View.setOnReceiveContentListener forbids leading '*' MIME: " + mime);
        }

        check(WorkspaceColumns.isFoldLayoutEnabled("1"), "cc_lay_fold == \"1\" -> fold layout enabled");
        check(WorkspaceColumns.isFoldLayoutEnabled(null), "cc_lay_fold == null -> default enabled");
        check(WorkspaceColumns.isFoldLayoutEnabled(""), "cc_lay_fold == \"\" -> default enabled");
        check(!WorkspaceColumns.isFoldLayoutEnabled("0"), "cc_lay_fold == \"0\" -> fold creases ignored");

        List<WorkspaceGeometry.Span> raw = List.of(new WorkspaceGeometry.Span(485, 505));
        check(WorkspaceColumns.effectiveFolds(raw, "1").size() == 1, "cc_lay_fold == \"1\" keeps hinge creases");
        check(WorkspaceColumns.effectiveFolds(raw, "0").isEmpty(), "cc_lay_fold == \"0\" clears hinge creases");
    }

    private static void testSurfacePrefAllowlistAndQbWarnedContract() throws IOException {
        for (String key : List.of("cc.enterKey", "cc.motion", "cc.qbWarn", "cc.qbWarned", "cc_lay_fold")) {
            check(SurfaceRoutePolicy.isAllowedSurfacePref(key, "1"),
                "SurfaceRoutePolicy allows pref key: " + key);
        }
        check(SurfaceRoutePolicy.isAllowedSurfacePref("cc.qbWarned", "{\"5h:14:15\":80}"),
            "SurfaceRoutePolicy allows JSON cc.qbWarned");

        // Null-Context safety (pure JVM android.jar has no real SharedPreferences runtime)
        check("".equals(NativeWebSurfacePane.readSurfacePref(null, "cc.qbWarned")),
            "readSurfacePref(null, \"cc.qbWarned\") safely returns empty string");
        NativeWebSurfacePane.writeSurfacePref(null, "cc.qbWarned", "{\"5h:14:15\":80}");
        passed++;

        String paneSrc = readRepoFile("android/java/ha/chi/mia/ui/web/NativeWebSurfacePane.java");
        String loaderSrc = readRepoFile("android/java/ha/chi/mia/ui/web/SurfaceAssetLoader.java");
        check(paneSrc.contains("public static String readSurfacePref(")
                && paneSrc.contains("public static void writeSurfacePref(")
                && paneSrc.contains("SurfaceAssetLoader.surfacePrefs(ctx)"),
            "NativeWebSurfacePane readSurfacePref/writeSurfacePref share SurfaceAssetLoader.surfacePrefs");
        check(loaderSrc.contains("SurfaceRoutePolicy.isAllowedSurfacePref("),
            "SurfaceAssetLoader.collectInitialLocalStorage syncs allowlisted prefs including cc.qbWarned");
    }

    private static void testAdversarialTerminalFontSizePersistence() throws IOException {
        check(TerminalPane.clampFontSize(-5) == 8, "terminal fontSize clamps below min to 8");
        check(TerminalPane.clampFontSize(8) == 8, "terminal fontSize keeps min 8");
        check(TerminalPane.clampFontSize(16) == 16, "terminal fontSize keeps 16");
        check(TerminalPane.clampFontSize(28) == 28, "terminal fontSize keeps max 28");
        check(TerminalPane.clampFontSize(99) == 28, "terminal fontSize clamps above max to 28");

        check(TerminalPane.parseFontSize(null) == 13, "parseFontSize(null) -> default 13");
        check(TerminalPane.parseFontSize("") == 13, "parseFontSize(empty) -> default 13");
        check(TerminalPane.parseFontSize("abc") == 13, "parseFontSize(invalid) -> default 13");
        check(TerminalPane.parseFontSize("NaN") == 13, "parseFontSize(NaN) -> default 13");
        check(TerminalPane.parseFontSize("Infinity") == 13, "parseFontSize(Infinity) -> default 13");
        check(TerminalPane.parseFontSize("17") == 17, "parseFontSize(\"17\") -> 17");
        check(TerminalPane.parseFontSize("17.6") == 18, "parseFontSize(\"17.6\") -> rounds to 18");
        check(TerminalPane.parseFontSize("2") == 8, "parseFontSize(\"2\") -> clamps to 8");
        check(TerminalPane.parseFontSize("50") == 28, "parseFontSize(\"50\") -> clamps to 28");

        String toolWebSrc = readRepoFile("android/java/ha/chi/mia/ui/web/ToolWebPane.java");
        String canvasSrc = readRepoFile("android/java/ha/chi/mia/ui/web/TerminalCanvas.java");
        String termJsSrc = readRepoFile("android/assets/native-terminal/terminal.js");
        check(toolWebSrc.contains("setDomStorageEnabled(false)"),
            "ToolWebPane keeps setDomStorageEnabled(false) security boundary");
        check(canvasSrc.contains("\"cc.termFontSize\"")
                && canvasSrc.contains("NativeHostBridge.readUiPrefs")
                && canvasSrc.contains("NativeHostBridge.writeUiPref")
                && canvasSrc.contains("post(Map.of(\"type\", \"fontSize\", \"size\", fontSize))"),
            "TerminalCanvas bridges cc.termFontSize over MessagePort into SharedPreferences");
        check(termJsSrc.contains("post('fontSize', { size: next })")
                && termJsSrc.contains("case 'fontSize': applyFontSize(data.size, false);"),
            "terminal.js sends fontSize changes to host and applies incoming fontSize without echo");
    }

    private static void testAdversarialArchiveJobPolling() throws IOException {
        WorkspaceFileClient.ArchiveJob running = WorkspaceFileClient.parseArchiveJob(
            "{\"id\":\"job-1\",\"state\":\"running\",\"pct\":42,\"dest\":\"/sdcard/a.zip\"}");
        check("job-1".equals(running.id()) && running.isRunning() && !running.isDone() && running.pct() == 42,
            "parseArchiveJob parses running job");

        WorkspaceFileClient.ArchiveJob done = WorkspaceFileClient.parseArchiveJob(
            "{\"id\":\"job-1\",\"state\":\"done\",\"pct\":100,\"dest\":\"/sdcard/a.zip\"}");
        check(WorkspaceFileClient.verifyTerminalArchiveJob(done) == done,
            "verifyTerminalArchiveJob accepts done job");

        WorkspaceFileClient.ArchiveJob failed = WorkspaceFileClient.parseArchiveJob(
            "{\"id\":\"job-2\",\"state\":\"error\",\"error\":\"No space left\"}");
        boolean threwErr = false;
        try { WorkspaceFileClient.verifyTerminalArchiveJob(failed); }
        catch (IOException e) { threwErr = e.getMessage() != null && e.getMessage().contains("No space left"); }
        check(threwErr, "verifyTerminalArchiveJob surfaces server error message");

        WorkspaceFileClient.ArchiveJob wrongPw = WorkspaceFileClient.parseArchiveJob(
            "{\"id\":\"job-3\",\"state\":\"error\",\"wrongPassword\":true}");
        boolean threwPw = false;
        try { WorkspaceFileClient.verifyTerminalArchiveJob(wrongPw); }
        catch (IOException e) { threwPw = e.getMessage() != null && !e.getMessage().isEmpty(); }
        check(threwPw, "verifyTerminalArchiveJob rejects wrongPassword archive job");

        WorkspaceFileClient.ArchiveJob cancelled = WorkspaceFileClient.parseArchiveJob(
            "{\"id\":\"job-4\",\"state\":\"cancelled\"}");
        boolean threwCancel = false;
        try { WorkspaceFileClient.verifyTerminalArchiveJob(cancelled); }
        catch (IOException e) { threwCancel = e.getMessage() != null && !e.getMessage().isEmpty(); }
        check(threwCancel, "verifyTerminalArchiveJob rejects cancelled archive job");

        boolean threwBad = false;
        try { WorkspaceFileClient.parseArchiveJob("{not-json"); }
        catch (IOException e) { threwBad = true; }
        check(threwBad, "parseArchiveJob rejects malformed JSON");
    }

    private static void testAdversarialSaveAsFileName() {
        check("notes#1.md".equals(SurfaceSaveAsHelper.resolveFileName("/sdcard/notes#1.md", null, null)),
            "local path with literal # preserves full filename");
        check("a?b.txt".equals(SurfaceSaveAsHelper.resolveFileName("/sdcard/a?b.txt", null, null)),
            "local path with literal ? preserves full filename");
        check("report.pdf".equals(SurfaceSaveAsHelper.resolveFileName("https://example.com/dl/report.pdf?sig=1#p2", null, null)),
            "https URL strips query and fragment");
        check("notes.md".equals(SurfaceSaveAsHelper.resolveFileName("file:///sdcard/notes.md#L10-L20", null, null)),
            "file:// URL strips fragment");
        check("file".equals(SurfaceSaveAsHelper.resolveFileName("/api/file?path=%2Fsdcard%2Fa.txt&download=1", null, null)),
            "/api/ URL strips query string");
        check("custom.txt".equals(SurfaceSaveAsHelper.resolveFileName("/sdcard/a#b.txt", "custom.txt", null)),
            "explicit name overrides source basename");
        check("export.png".equals(SurfaceSaveAsHelper.resolveFileName("data:image/png;base64,AA", null, "image/png")),
            "data URL resolves extension from mime");
    }

    private static void testToolStepJumpPathAndSurfaceViewerContracts() throws IOException {
        String cwd = "/data/user/0/ha.chi.mia/files/home/workspace";
        String longBrainPath = "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/2f703f4e-1fbf-459c-b832-6565f7a05516/scratch/vidnew/f_0064.png";
        ToolEntry longImg = new ToolEntry(
            "t1", "tool", "read_file",
            longBrainPath.substring(0, 90) + "…",
            "{\n  \"Path\": \"" + longBrainPath + "\"\n}",
            "Showing binary file", "done"
        );
        check(longBrainPath.equals(longImg.inputPath()), "ToolEntry.inputPath extracts >90-char full Path");
        check(longBrainPath.equals(ToolStepContentFormatter.resolveJumpPath(longImg, cwd)),
            "resolveJumpPath preserves >90-char brain path even when summary is truncated with ellipsis");

        String realSvg = "/data/user/0/ha.chi.mia/files/home/workspace/pelican-on-a-bicycle.svg";
        String truncWriteJson = "{\n  \"Content\": \"<svg data-x=\\\"Path\\\": \\\"/fake/inside/content.svg\\\">"
            + "x".repeat(60) + "\",\n  \"Path\": \"" + realSvg + "\",\n  \"Tail\": \"unterminated...";
        ToolEntry truncWrite = new ToolEntry(
            "t2", "tool", "write_file",
            "写入 SVG",
            truncWriteJson,
            "ok", "done"
        );
        check(realSvg.equals(truncWrite.inputPath()),
            "truncated JSON top-level scanner ignores fake Path inside Content string and extracts real Path");
        check(realSvg.equals(ToolStepContentFormatter.resolveJumpPath(truncWrite, cwd)),
            "resolveJumpPath resolves truncated write_file Path even when summary is non-path label");

        ToolEntry withLine = new ToolEntry(
            "t3", "tool", "read_file",
            "hachimia/Foo.java:42-80",
            "{\"Path\": \"/ws/my folder/Foo.java\", \"StartLine\": 42, \"EndLine\": 80}",
            "ok", "done"
        );
        check("/ws/my folder/Foo.java:42".equals(ToolStepContentFormatter.resolveJumpPath(withLine, cwd)),
            "resolveJumpPath preserves spaces and StartLine from inputPreview JSON");

        ToolEntry failedReadMissing = new ToolEntry(
            "t4", "tool", "read_file",
            "hachimia/ui/shell/ChatPaginationController.java",
            "{\"Path\": \"" + cwd + "/hachimia/ui/shell/ChatPaginationController.java\"}",
            "file does not exist", "error"
        );
        check(failedReadMissing.isNotFoundError(), "failed read with file does not exist flagged as not-found");
        check("".equals(ToolStepContentFormatter.resolveJumpPath(failedReadMissing, cwd)),
            "failed read_file with file does not exist suppresses misleading jump button");

        ToolEntry failedEditOther = new ToolEntry(
            "t5", "tool", "edit_file",
            "hachimia/Foo.java",
            "{\"Path\": \"" + cwd + "/hachimia/Foo.java\"}",
            "Target not matched", "error"
        );
        check((cwd + "/hachimia/Foo.java").equals(ToolStepContentFormatter.resolveJumpPath(failedEditOther, cwd)),
            "failed edit_file on existing file still allows jump");

        for (String vk : List.of("cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode")) {
            check(SurfaceRoutePolicy.isAllowedSurfacePref(vk, "1"), "SurfaceRoutePolicy allows viewer pref: " + vk);
        }

        String toolsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceTools.java");
        check(toolsSrc.contains("new SurfaceViewerToolPanel(")
                && toolsSrc.contains("if (current instanceof SurfaceViewerToolPanel vp)")
                && toolsSrc.contains("case TEXT_OR_CODE -> { return openFileViewer(target.path(), target.line()); }"),
            "NativeWorkspaceTools routes TEXT_OR_CODE into docked right-side SurfaceViewerToolPanel");
    }

    private static void testAdversarialShellAndSecurityContracts() throws IOException {
        String toolsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceTools.java");
        check(toolsSrc.contains("if (!local.exists() && target.kind() == PathTarget.Kind.TEXT_OR_CODE)")
                && !toolsSrc.contains("hasDotExt(")
                && toolsSrc.contains("openFileViewer(target.path(), target.line())"),
            "NativeWorkspaceTools always stats missing TEXT_OR_CODE targets and opens docked SurfaceViewerToolPanel");

        String pathRouteSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativePathRouteHelper.java");
        check(!pathRouteSrc.contains("FileInputStream")
                && pathRouteSrc.contains("\"/api/file?path=\"")
                && !pathRouteSrc.contains("已开始解压"),
            "NativePathRouteHelper streams strictly via gateway /api/file and awaits archive completion");

        String ctrlSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceController.java");
        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        String opsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceSessionOps.java");
        check(ctrlSrc.contains("if (movedSid.equals(cur))")
                && ctrlSrc.contains("NativeWorkspaceSessionOps.dismissUndoBannerFor(chatView)"),
            "NativeWorkspaceController guards movedSid against session race and dismisses undo banner on switch/destroy");
        check(shellSrc.contains("controller.setOnWorkingDirChanged(files::setWorkingDirectory)"),
            "NativeWorkspaceShell syncs files working directory on project move");
        check(opsSrc.contains("bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(12f)))"),
            "NativeWorkspaceSessionOps converts undo banner corner radius from dp to px");

        String streamSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatStreamHelper.java");
        check(streamSrc.contains("final Drawable prevFg = target.getForeground()")
                && streamSrc.contains("onViewDetachedFromWindow(View v) { clear.run(); }")
                && streamSrc.contains("if (v.getForeground() == gd) v.setForeground(prevFg)"),
            "NativeChatStreamHelper clears jump highlight on detach and restores prior foreground");
    }

    private static void testBatch04SurfaceBridgeBehaviors() {
        // #4: Bounded draft persistence & LRU eviction by timestamp + dirty tool-switch guard
        Map<String, String> drafts = new LinkedHashMap<>();
        for (int i = 1; i <= 17; i++) {
            drafts = SurfaceAssetLoader.mergeDraftUpdate(
                drafts,
                "cc.draft:/w/f" + i + ".txt",
                "{\"at\":" + (1000L + i) + ",\"text\":\"body-" + i + "\"}",
                16
            );
        }
        check(drafts.size() == 16 && !drafts.containsKey("cc.draft:/w/f1.txt")
                && drafts.containsKey("cc.draft:/w/f17.txt"),
            "#4 mergeDraftUpdate enforces bounded max 16 drafts and evicts oldest");
        drafts = SurfaceAssetLoader.mergeDraftUpdate(drafts, "cc.draft:/w/f17.txt", null, 16);
        check(!drafts.containsKey("cc.draft:/w/f17.txt") && drafts.size() == 15,
            "#4 mergeDraftUpdate removes cleared draft key");

        SurfaceViewerToolPanel.DirtyState ds = new SurfaceViewerToolPanel.DirtyState();
        ds.update(true, "/w/notes.md");
        check(ds.dirty() && "/w/notes.md".equals(ds.path()), "#4 DirtyState records dirty file path");
        check(NativeWorkspaceTools.requiresDirtyConfirm(true, true, ds.dirty()),
            "#4 NativeWorkspaceTools requires dirty confirmation when switching away from dirty viewer");
        check(!NativeWorkspaceTools.requiresDirtyConfirm(true, false, true),
            "#4 non-viewer tool panel does not trigger viewer dirty confirmation");
        ds.clear();
        check(!ds.dirty() && ds.path().isEmpty(), "#4 DirtyState clears cleanly on discard/save");

        // #5: Programmatic trailing-space paths preserved vs user-pasted leading-space trimmed
        PathTarget spaced = NativeWorkspaceTools.preserveProgrammaticPath(
            "/workspace/report.txt ", PathTarget.parse("/workspace/report.txt ", 0));
        check(spaced != null && "/workspace/report.txt ".equals(spaced.path()),
            "#5 preserveProgrammaticPath keeps trailing space in programmatic path");
        PathTarget linePath = NativeWorkspaceTools.preserveProgrammaticPath(
            "/workspace/a.txt:42", PathTarget.parse("/workspace/a.txt:42", 0));
        check(linePath != null && "/workspace/a.txt".equals(linePath.path()) && linePath.line() == 42,
            "#5 preserveProgrammaticPath keeps :line extraction");
        PathTarget userPasted = NativeWorkspaceTools.preserveProgrammaticPath(
            "  /workspace/report.txt  ", PathTarget.parse("  /workspace/report.txt  ", 0));
        check(userPasted != null && "/workspace/report.txt".equals(userPasted.path()),
            "#5 preserveProgrammaticPath trims user-pasted text with leading space");

        // #9: StreamReply exposes X-Mtime for streaming GET /api/file (12-16 MiB+)
        SurfaceGatewayClient.StreamReply streamReply = new SurfaceGatewayClient.StreamReply(
            200, "text/plain", 13L * 1024L * 1024L, null, "1796862000123", null);
        Map<String, String> sh = SurfaceGatewayClient.buildStreamResponseHeaders(
            Map.of("Cache-Control", "no-store"), streamReply);
        check("1796862000123".equals(sh.get("X-Mtime")),
            "#9 StreamReply & buildStreamResponseHeaders expose X-Mtime for streaming viewer reads");

        // #32: POST /api/settings triggers account state refresh & NativeSettingsEntry toggles drawer login/logout items
        check(NativeSurfaceCoordinator.shouldRefreshAccountState("/api/settings"),
            "#32 NativeSurfaceCoordinator refreshes account state after POST /api/settings");
        check(NativeSurfaceCoordinator.shouldRefreshAccountState("/api/providers"),
            "#32 NativeSurfaceCoordinator refreshes account state after /api/providers");
        check(!NativeSurfaceCoordinator.shouldRefreshAccountState("/api/sessions"),
            "#32 unrelated endpoints do not trigger account refresh");

        NativeSettingsEntry entry = new NativeSettingsEntry(null, null, null, null);
        entry.updateAccountState(true, true, 0);
        check(entry.actions().stream().anyMatch(a -> "退出登录".equals(a.label())),
            "#32 logged-in official provider exposes logout drawer action");
        entry.updateAccountState(false, null, 0);
        check(entry.actions().stream().noneMatch(a -> "退出登录".equals(a.label()) || "登录账户".equals(a.label())),
            "#32 switching to API key provider removes login/logout drawer actions");
        entry.updateAccountState(true, false, 0);
        check(entry.actions().stream().anyMatch(a -> "登录账户".equals(a.label())),
            "#32 switching back to logged-out official provider shows login drawer action");
        check(entry.actions().stream().noneMatch(a -> "流畅度压测台".equals(a.label())),
            "NativeSettingsEntry omits chaos bench when callback is null");
        NativeSettingsEntry benchEntry = new NativeSettingsEntry(null, null, null, () -> {});
        check(benchEntry.actions().stream().anyMatch(a -> "流畅度压测台".equals(a.label())),
            "NativeSettingsEntry exposes chaos bench when callback is provided (available in release builds too)");

        // #33: "auto" language preference preserved & follows OS locale en -> ja
        check("auto".equals(Tr.normalizeStoredPref("auto")), "#33 Tr preserves 'auto' preference");
        check("en".equals(Tr.resolveEffectiveLanguage("auto", Locale.ENGLISH)), "#33 'auto' resolves en under Locale.ENGLISH");
        check("ja".equals(Tr.resolveEffectiveLanguage("auto", Locale.JAPANESE)), "#33 'auto' resolves ja under Locale.JAPANESE");
        check("zh".equals(Tr.resolveEffectiveLanguage("zh", Locale.JAPANESE)), "#33 explicit 'zh' stays zh");
        check("auto".equals(SurfaceAssetLoader.resolveBootLanguagePref("auto", "en")),
            "#33 resolveBootLanguagePref keeps surface 'auto' instead of overwriting with resolved 'en'");
        check("auto".equals(SurfaceAssetLoader.resolveBootLanguagePref("", "auto")),
            "#33 resolveBootLanguagePref falls back to ui 'auto'");
        check(!SurfaceBridgeRouter.shouldPersistLanguageSync("auto", "auto")
                && !SurfaceBridgeRouter.shouldPersistLanguageSync("", "auto")
                && !SurfaceBridgeRouter.shouldPersistLanguageSync("auto", "en")
                && SurfaceBridgeRouter.shouldPersistLanguageSync("", "en")
                && SurfaceBridgeRouter.shouldPersistLanguageSync("en", "en"),
            "#33 shouldPersistLanguageSync keeps explicit incomingPref when savedPref is empty and never overwrites auto");

        // End-to-end handleThemeSync("lang") behavior on SurfaceBridgeRouter
        List<String> langEvents = new ArrayList<>();
        NativeWebSurfacePane.Host fakeHost = (NativeWebSurfacePane.Host) Proxy.newProxyInstance(
            NativeWebSurfacePane.Host.class.getClassLoader(),
            new Class<?>[] { NativeWebSurfacePane.Host.class },
            (proxy, method, args) -> {
                if ("onLanguageChanged".equals(method.getName()) && args != null && args.length == 1) {
                    langEvents.add(String.valueOf(args[0]));
                }
                Class<?> rt = method.getReturnType();
                return rt == boolean.class ? Boolean.FALSE : null;
            }
        );
        final String[] savedPrefHolder = { "" };
        SurfaceBridgeRouter routerInheritedEn = SurfaceBridgeRouter.createForTest("en", () -> savedPrefHolder[0], fakeHost);
        routerInheritedEn.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"en\"}");
        check(langEvents.isEmpty(),
            "#33 handleThemeSync(lang) with savedPref='' and incomingPref='en' must not overwrite 'en' with 'auto'");

        savedPrefHolder[0] = "";
        langEvents.clear();
        SurfaceBridgeRouter routerExplicitDiff = SurfaceBridgeRouter.createForTest("zh", () -> savedPrefHolder[0], fakeHost);
        routerExplicitDiff.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"en\"}");
        check(langEvents.equals(List.of("en")),
            "#33 handleThemeSync(lang) with savedPref='' and incomingPref='en' syncs 'en' instead of 'auto'");

        savedPrefHolder[0] = "";
        langEvents.clear();
        SurfaceBridgeRouter routerAuto = SurfaceBridgeRouter.createForTest("en", () -> savedPrefHolder[0], fakeHost);
        routerAuto.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"auto\"}");
        check(langEvents.equals(List.of("auto")),
            "#33 handleThemeSync(lang) with savedPref='' and incomingPref='auto' syncs 'auto'");

        savedPrefHolder[0] = "auto";
        langEvents.clear();
        SurfaceBridgeRouter routerSavedAuto = SurfaceBridgeRouter.createForTest("en", () -> savedPrefHolder[0], fakeHost);
        routerSavedAuto.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"en\"}");
        check(langEvents.equals(List.of("auto")),
            "#33 handleThemeSync(lang) with savedPref='auto' and incomingPref='en' preserves 'auto'");

        savedPrefHolder[0] = "";
        langEvents.clear();
        SurfaceBridgeRouter routerUnknown = SurfaceBridgeRouter.createForTest("en", () -> savedPrefHolder[0], fakeHost);
        routerUnknown.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"\"}");
        check(langEvents.isEmpty(),
            "#33 handleThemeSync(lang) with empty savedPref & empty incomingPref does not clobber with 'auto'");

        // #34: Theme broadcast message carries fs/uifont/readfont to sibling WebViews
        Map<String, Object> themeMsg = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            false, "ss-light", "xl", "cc", "serif", "{}", "");
        check("theme".equals(themeMsg.get("t")) && "xl".equals(themeMsg.get("fs"))
                && "cc".equals(themeMsg.get("uifont")) && "serif".equals(themeMsg.get("readfont")),
            "#34 buildThemeMessageFromPrefs carries fs, uifont, readfont for sibling WebView sync");

        // #31: ToolAdminPanel.Section retires redundant CODE tab
        for (ToolAdminPanel.Section sec : ToolAdminPanel.Section.values()) {
            check(!"CODE".equals(sec.name()), "#31 ToolAdminPanel.Section no longer exposes CODE: " + sec.name());
        }
    }

    private static void testBatch02InterruptAndPermContracts() {
        // #1: 按钮文案与动作边界严格一致（why:"card"、unstarted -> 重发；仅真正运行中断 -> 继续）
        LiveStatusModels.LiveSnapshot snap = LiveStatusCodec.decodeSnapshotObj(MiniJson.asObj(MiniJson.parse(
            "{\"interrupted\":["
            + "{\"id\":\"c1\",\"sessionId\":\"s1\",\"text\":\"原文A\",\"why\":\"card\"},"
            + "{\"id\":\"u1\",\"sessionId\":\"s2\",\"text\":\"原文B\",\"why\":\"unstarted\"},"
            + "{\"id\":\"u2\",\"sessionId\":\"s4\",\"text\":\"原文D\",\"started\":false},"
            + "{\"id\":\"m1\",\"sessionId\":\"s3\",\"text\":\"原文C\",\"cause\":\"stop\"},"
            + "{\"id\":\"n1\",\"sessionId\":null,\"text\":\"超长前缀\",\"textCut\":true,\"why\":\"card\","
            + " \"req\":{\"projectId\":\"p-custom\",\"pin\":{\"provider\":\"gemini-key\",\"model\":\"gemini-2.5-pro\",\"effort\":\"high\"}}}"
            + "]}")));
        LiveStatusModels.InterruptedRun rCard = snap.interruptedForSession("s1");
        LiveStatusModels.InterruptedRun rUnst = snap.interruptedForSession("s2");
        LiveStatusModels.InterruptedRun rUnstBool = snap.interruptedForSession("s4");
        LiveStatusModels.InterruptedRun rMid = snap.interruptedForSession("s3");
        LiveStatusModels.InterruptedRun rNew = snap.interruptedForSession("");
        check(!ComposerPermStripView.shouldContinueInterrupted(rCard)
            && "重发".equals(ComposerPermStripView.interruptedActionLabel(rCard)),
            "#1 why:'card' button label & action both resend");
        check(!ComposerPermStripView.shouldContinueInterrupted(rUnst)
            && "重发".equals(ComposerPermStripView.interruptedActionLabel(rUnst))
            && !ComposerPermStripView.shouldContinueInterrupted(rUnstBool)
            && "重发".equals(ComposerPermStripView.interruptedActionLabel(rUnstBool)),
            "#1 why:'unstarted' & started:false button label & action both resend");
        check(ComposerPermStripView.shouldContinueInterrupted(rMid)
            && "继续".equals(ComposerPermStripView.interruptedActionLabel(rMid)),
            "#1 real mid-run interrupt button label & action both continue");

        // #2: 新会话重发恢复项目、模型与截断提示，且下次 sendChat 请求体携带恢复的 projectId 与 pin
        NativeSessionMetaSync.ResendResult resNew = NativeSessionMetaSync.planInterruptedResend(
            "", rNew,
            List.of(new NativeDrawerClient.ProjectItem("p-custom", "CustomProj", "/ws/custom", "")),
            true);
        check(resNew.restoreProject() && "p-custom".equals(resNew.projectId())
            && "/ws/custom".equals(resNew.projectPath()) && "CustomProj".equals(resNew.projectName()),
            "#2 new session resend resolves project metadata");
        check(resNew.restorePin() && "gemini-2.5-pro".equals(resNew.pin().get("model"))
            && "gemini-key".equals(resNew.pin().get("provider")) && "high".equals(resNew.pin().get("effort")),
            "#2 new session resend preserves pin");
        check(resNew.showTextCutNotice(), "#2 new session resend triggers textCut truncation notice");
        @SuppressWarnings("unchecked")
        Map<String, Object> nextSendBody = NativeActionClient.buildChatBody(
            "超长前缀", "idem-1234", "", "", new LinkedHashMap<String, Object>(resNew.pin()), "cid-1", "auto", resNew.projectId());
        check("p-custom".equals(nextSendBody.get("projectId")), "#2 next sendChat body carries restored projectId");
        check(nextSendBody.get("pin") instanceof Map<?, ?> pm && "gemini-2.5-pro".equals(pm.get("model"))
            && "gemini-key".equals(pm.get("provider")), "#2 next sendChat body carries restored pin");

        // 已有会话（如 why:'card'）重发不得覆盖新会话草稿项目/模型
        NativeSessionMetaSync.ResendResult resExisting = NativeSessionMetaSync.planInterruptedResend(
            "s1", rCard, List.of(), false);
        check(!resExisting.restoreProject() && !resExisting.restorePin(),
            "#2 existing session resend does not overwrite draft project/pin");

        // #14: ACP request_permission 提问卡诚实降级（禁提交伪答案，允许仅放行或拒绝）+ 422 错误透传
        LiveStatusModels.PendingPermInfo acpAsk = LiveStatusCodec.decodeSinglePerm("r1", MiniJson.asObj(MiniJson.parse(
            "{\"id\":\"p-acp\",\"tool\":\"ask_question\",\"answersUnsupported\":true,"
            + "\"input\":{\"questions\":[{\"question\":\"选哪个？\",\"options\":[\"A\",\"B\"]}]}}")));
        LiveStatusModels.PendingPermInfo claudeAsk = LiveStatusCodec.decodeSinglePerm("r2", MiniJson.asObj(MiniJson.parse(
            "{\"id\":\"p-claude\",\"tool\":\"AskUserQuestion\",\"answersUnsupported\":false,"
            + "\"input\":{\"questions\":[{\"question\":\"选哪个？\",\"options\":[\"A\",\"B\"]}]}}")));
        check(!PermCardStateHelper.canSubmitAskAnswers(true, null),
            "#14 live==null ask_question must not flash submit_answers before state arrives");
        check(!PermCardStateHelper.canSubmitAskAnswers(true, acpAsk),
            "#14 ACP request_permission ask_question must not allow fake answer submission");
        check(PermCardStateHelper.canSubmitAskAnswers(true, claudeAsk),
            "#14 standard ask_question with answer transport keeps form submission");
        List<String> acpActions = PermCardActionsHelper.actionKindsFor(acpAsk, true, false);
        List<String> claudeActions = PermCardActionsHelper.actionKindsFor(claudeAsk, true, false);
        check(!acpActions.contains("submit_answers") && acpActions.contains("allow_only") && acpActions.contains("deny_toggle"),
            "#14 degraded ACP ask_question offers explicit allow/deny without fake submit_answers: " + acpActions);
        check(claudeActions.contains("submit_answers") && claudeActions.contains("deny_no_answer"),
            "#14 standard ask_question keeps submit_answers & deny_no_answer: " + claudeActions);
        check(!PermCardStateHelper.askDegradedNotice(acpAsk).isEmpty(),
            "#14 degraded ACP ask_question provides explicit user notice");

        NativeActionClient.SimpleResult err422 = NativeActionClient.toSimpleWithServerMessage(
            new DevBridgeClient.FetchResult(false, 422, "{\"ok\":false,\"error\":\"answers_unsupported\",\"message\":\"当前 ACP 权限通道不支持回传提问答案\"}", "/api/perm/answer", "HTTP 422"));
        check(!err422.ok() && err422.statusCode() == 422 && err422.message().contains("不支持回传提问答案"),
            "#14 NativeActionClient surfaces server 422 message clearly");
    }

    private static void testBatch03ChatStreamTasksAndBookmarksContracts() {
        // #16: Hello(resume=false) while holding prior initialSince triggers silent catch-up refresh
        check(ha.chi.mia.ui.shell.NativeChatStreamHelper.shouldRefreshOnHelloReconnect(false, true),
            "#16 non-resume Hello reconnect with initialSince triggers catch-up refresh");
        check(!ha.chi.mia.ui.shell.NativeChatStreamHelper.shouldRefreshOnHelloReconnect(true, true),
            "#16 resume=true Hello does not trigger redundant full refresh");
        check(!ha.chi.mia.ui.shell.NativeChatStreamHelper.shouldRefreshOnHelloReconnect(false, false),
            "#16 initial cold Hello without initialSince does not trigger redundant refresh");

        // #20: Page tasks vs live SSE tasks race guard
        check(ha.chi.mia.ui.shell.NativeWorkspaceController.shouldApplyPageTasks(200L, 150L),
            "#20 newer HTTP page tasks after last SSE task event apply cleanly");
        check(!ha.chi.mia.ui.shell.NativeWorkspaceController.shouldApplyPageTasks(100L, 150L),
            "#20 stale HTTP page tasks fetched before newer SSE task event are ignored");

        // #8: NativeDrawerClient bookmark payload includes nth + SessionAuxCache live alias bind/unbind
        String bmBody = NativeDrawerClient.buildAddBookmarkJson("s1", "live:r1:u0", 0, "user", "同正文", 1);
        Map<String, Object> parsedBm = MiniJson.asObj(MiniJson.parse(bmBody));
        check(MiniJson.numInt(parsedBm, "nth", -1) == 1,
            "#8 NativeDrawerClient.buildAddBookmarkJson serializes nth");

        ha.chi.mia.ui.shell.SessionAuxCache aux = new ha.chi.mia.ui.shell.SessionAuxCache();
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem bm1 = new ha.chi.mia.ui.model.DrawerModels.BookmarkItem(
            "bm-id-1", "s1", "T", "uuid-1", 10L, 0, "user", "同正文", 0L);
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem bm2 = new ha.chi.mia.ui.model.DrawerModels.BookmarkItem(
            "bm-id-2", "s1", "T", "uuid-2", 20L, 0, "user", "同正文", 0L);
        aux.setBookmarks("s1", List.of(bm1, bm2));
        aux.bindBookmarkForMsg("s1", "live:r1:u0", bm1);
        aux.bindBookmarkForMsg("s1", "live:r2:u0", bm2);

        List<ha.chi.mia.ui.model.UiBlock> dupBlocks = List.of(
            new ha.chi.mia.ui.model.MsgFooterBlock("f1", "live:r1:u0", "user", "", "同正文", false),
            new ha.chi.mia.ui.model.MsgFooterBlock("f2", "live:r2:u0", "user", "", "同正文", false)
        );
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem hit1 = aux.resolveBookmarkForMsg("s1", "live:r1:u0", 0, "user", "同正文", dupBlocks);
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem hit2 = aux.resolveBookmarkForMsg("s1", "live:r2:u0", 0, "user", "同正文", dupBlocks);
        check(hit1 != null && "bm-id-1".equals(hit1.id()), "#8 live:r1:u0 resolves exact bm-id-1");
        check(hit2 != null && "bm-id-2".equals(hit2.id()), "#8 live:r2:u0 resolves exact bm-id-2 without cross-matching");

        aux.removeBookmark("s1", "bm-id-1", "live:r1:u0");
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem afterRemove1 = aux.resolveBookmarkForMsg("s1", "live:r1:u0", 0, "user", "同正文", dupBlocks);
        ha.chi.mia.ui.model.DrawerModels.BookmarkItem afterRemove2 = aux.resolveBookmarkForMsg("s1", "live:r2:u0", 0, "user", "同正文", dupBlocks);
        check(afterRemove1 == null, "#8 removing bm-id-1 clears live:r1:u0 even with identical body on live:r2:u0");
        check(afterRemove2 != null && "bm-id-2".equals(afterRemove2.id()), "#8 live:r2:u0 remains bookmarked");
    }

    private static void testBatch05ProjectPathPreviewOfficeContracts() throws IOException {
        // #21: NativeDrawerClient.parseMoveSessionBody parses moved cwd for active session & tree sync
        NativeDrawerClient.MoveResult mvProj = NativeDrawerClient.parseMoveSessionBody(
            200, "{\"ok\":true,\"cwd\":\"/ws/proj-b\"}", "");
        check(mvProj.ok() && "/ws/proj-b".equals(mvProj.cwd()),
            "#21 parseMoveSessionBody extracts target project cwd");
        NativeDrawerClient.MoveResult mvErr = NativeDrawerClient.parseMoveSessionBody(
            400, "{\"error\":\"项目不存在\"}", "HTTP 400");
        check(!mvErr.ok() && "项目不存在".equals(mvErr.error()),
            "#21 parseMoveSessionBody surfaces gateway error");

        // #22: ComposerCompletionController preserves project P browseDir on same-workspace refresh & resets on switch
        try {
            Class<?> ccCls = Class.forName("ha.chi.mia.ui.composer.ComposerCompletionController");
            var ctor = ccCls.getDeclaredConstructor(
                android.widget.EditText.class,
                Class.forName("ha.chi.mia.ui.composer.ComposerCompletionView"),
                ha.chi.mia.ui.composer.ComposerCallbacks.class,
                Class.forName("ha.chi.mia.ui.composer.ComposerCompletionController$Host")
            );
            ctor.setAccessible(true);
            Object cc = ctor.newInstance(null, null, null, null);
            var setWs = ccCls.getDeclaredMethod("setWorkspaceDir", String.class);
            var enterDir = ccCls.getDeclaredMethod("enterDir", String.class);
            var browseField = ccCls.getDeclaredField("browseDir");
            setWs.setAccessible(true);
            enterDir.setAccessible(true);
            browseField.setAccessible(true);
            setWs.invoke(cc, "/ws/proj-p");
            check("/ws/proj-p".equals(browseField.get(cc)), "#22 setWorkspaceDir initializes browseDir to proj-p");
            browseField.set(cc, "/ws/proj-p/sub");
            setWs.invoke(cc, "/ws/proj-p");
            check("/ws/proj-p/sub".equals(browseField.get(cc)),
                "#22 redundant setWorkspaceDir(proj-p) preserves subdirectory browseDir");
            setWs.invoke(cc, "/ws/proj-b");
            check("/ws/proj-b".equals(browseField.get(cc)),
                "#22 moving to proj-b updates browseDir to proj-b");
            var resetDir = ccCls.getDeclaredMethod("resetBrowseDir");
            resetDir.setAccessible(true);
            resetDir.invoke(cc);
            check("".equals(browseField.get(cc)), "#22 resetBrowseDir clears state on session switch");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("ComposerCompletionController reflection failed: " + e, e);
        }

        // #23: Full click chain ToolOutputPathSpanHelper -> LinkClassifier -> parseClassifiedLocal preserves %23/%3F & #L12C3
        String chatLine = "查看 file:///sdcard/dir%20name/a%23b%3Fc.txt#L12C3 和 file:///sdcard/img%231%3Fv2.png";
        List<ha.chi.mia.ui.widgets.ToolOutputPathSpanHelper.Range> ranges =
            ha.chi.mia.ui.widgets.ToolOutputPathSpanHelper.findRanges(chatLine);
        check(ranges.size() == 2, "#23 ToolOutputPathSpanHelper finds both file:// links");
        NativeChatView.LinkAction fileAct = NativeChatView.classifyLinkTarget(ranges.get(0).target());
        check(fileAct.kind() == NativeChatView.LinkKind.LOCAL_FILE, "#23 file link classified as LOCAL_FILE");
        PathTarget finalFile = PathTarget.parseClassifiedLocal(fileAct.target());
        check(finalFile != null && "/sdcard/dir name/a#b?c.txt".equals(finalFile.path()) && finalFile.line() == 12,
            "#23 full chain preserves # and ? and extracts line 12 from #L12C3 without double-stripping");

        NativeChatView.LinkAction imgAct = NativeChatView.classifyLinkTarget(ranges.get(1).target());
        check(imgAct.kind() == NativeChatView.LinkKind.LOCAL_IMAGE, "#23 image link classified as LOCAL_IMAGE");
        PathTarget finalImg = PathTarget.parseClassifiedLocal(imgAct.target());
        check(finalImg != null && "/sdcard/img#1?v2.png".equals(finalImg.path()) && finalImg.kind() == PathTarget.Kind.IMAGE,
            "#23 full image chain preserves # and ?");

        // Double-encoded %2523 -> literal %23 after single decode
        NativeChatView.LinkAction pctAct = NativeChatView.classifyLinkTarget("file:///sdcard/a%2523b.txt");
        PathTarget finalPct = PathTarget.parseClassifiedLocal(pctAct.target());
        check(finalPct != null && "/sdcard/a%23b.txt".equals(finalPct.path()),
            "#23 %2523 decoded once to literal %23");

        // Wave 1 #5 regression check: trailing space in programmatic path still preserved
        PathTarget progSpace = NativeWorkspaceTools.preserveProgrammaticPath(
            "/workspace/report.txt ", PathTarget.parse("/workspace/report.txt ", 0));
        check(progSpace != null && "/workspace/report.txt ".equals(progSpace.path()),
            "#5 programmatic trailing space remains preserved");

        // #24: PathSaveAsStore survives same-process Activity recreation and flags lost state on process kill
        PathSaveAsStore.Resolution sameProc = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "/ws/export.zip", "", "");
        check(sameProc.outcome() == PathSaveAsStore.Outcome.READY && "/ws/export.zip".equals(sameProc.sourcePath()),
            "#24 static pending slot recovers sourcePath after same-process Activity rebuild");
        PathSaveAsStore.Resolution bundleOnly = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "", "/ws/export-bundle.zip", "");
        check(bundleOnly.outcome() == PathSaveAsStore.Outcome.READY && "/ws/export-bundle.zip".equals(bundleOnly.sourcePath()),
            "#24 Bundle onSaveInstanceState recovers sourcePath");
        PathSaveAsStore.Resolution procKillPrefs = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "", "", "/ws/export-prefs.zip");
        check(procKillPrefs.outcome() == PathSaveAsStore.Outcome.READY && "/ws/export-prefs.zip".equals(procKillPrefs.sourcePath()),
            "#24 persisted prefs recovers sourcePath after process kill");
        PathSaveAsStore.Resolution trailingSpace = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "/ws/report.txt ", "", "");
        check(trailingSpace.outcome() == PathSaveAsStore.Outcome.READY && "/ws/report.txt ".equals(trailingSpace.sourcePath()),
            "#24+#5 PathSaveAsStore preserves trailing space in sourcePath");
        PathSaveAsStore.savePendingForTest("/ws/trail.txt ");
        PathSaveAsStore.Resolution memTrailing = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, PathSaveAsStore.peekMemPendingForTest(), "", "");
        PathSaveAsStore.savePendingForTest("");
        check(memTrailing.outcome() == PathSaveAsStore.Outcome.READY && "/ws/trail.txt ".equals(memTrailing.sourcePath()),
            "#24+#5 savePending preserves trailing space without trimming");
        check("/ws/surf.txt ".equals(SurfaceSaveAsHelper.normalizeSourcePath("/ws/surf.txt ")),
            "#24+#5 SurfaceSaveAsHelper.normalizeSourcePath preserves trailing space");
        PathSaveAsStore.Resolution procKillLost = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "", "", "");
        check(procKillLost.outcome() == PathSaveAsStore.Outcome.STATE_LOST,
            "#24 empty state on RESULT_OK with URI reports STATE_LOST (never silent swallow)");
        PathSaveAsStore.Resolution cancelled = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_CANCELED, false, "", "", "");
        check(cancelled.outcome() == PathSaveAsStore.Outcome.CANCELLED,
            "#24 RESULT_CANCELED resolves CANCELLED");

        // #25: BrowserToolContent rewrites <img src="cover photo.png"> and <img src="cover%20photo.png"> to same resource
        java.net.URI pageUri = java.net.URI.create("http://localhost:18888/0123456789abcdef01234567/index.html");
        String rewritten = BrowserToolContent.rewriteHtmlForTest(
            "<img id=\"a\" src=\"cover photo.png\"><img id=\"b\" src=\"cover%20photo.png\">",
            new ha.chi.mia.ui.model.BrowserVirtualPage(pageUri, pageUri)
        );
        String expectedSrc = new ha.chi.mia.ui.model.BrowserVirtualPage(pageUri, pageUri).resource("cover%20photo.png");
        check(!expectedSrc.isEmpty()
                && rewritten.contains("id=\"a\" src=\"" + expectedSrc + "\"")
                && rewritten.contains("id=\"b\" src=\"" + expectedSrc + "\""),
            "#25 BrowserToolContent maps relative filename with space and %20 to same virtual resource");

        // #26: DocumentToolPanel.LayoutState keeps pdfMode=true on conversion failure so Retry re-POSTs /api/office/pdf
        DocumentToolPanel.LayoutState docState = new DocumentToolPanel.LayoutState(false);
        check(!docState.isPdfMode() && docState.open() == DocumentToolPanel.LayoutAction.OPEN_WEB,
            "#26 DOCX starts in web layout");
        check(docState.toggleLayout() == DocumentToolPanel.LayoutAction.CONVERT_PDF && docState.isPdfMode(),
            "#26 tapping original layout sets pdfMode=true and requests CONVERT_PDF");
        check(docState.onConvertResult(false, "") == null && docState.isPdfMode() && docState.isRetryVisible(),
            "#26 conversion failure keeps pdfMode=true and shows retry");
        check(docState.open() == DocumentToolPanel.LayoutAction.CONVERT_PDF,
            "#26 tapping retry while pdfMode=true dispatches second POST /api/office/pdf (not GET web layout)");
        check(docState.onConvertResult(true, "/api/office/pdf?path=x&k=1") == DocumentToolPanel.LayoutAction.OPEN_PDF
                && docState.isPdfMode() && !docState.isRetryVisible(),
            "#26 second conversion success opens converted PDF");
        check(docState.toggleLayout() == DocumentToolPanel.LayoutAction.OPEN_WEB && !docState.isPdfMode(),
            "#26 toggling back to web layout opens web view");
    }

    private static void testRedTeamBetaContracts() throws IOException {
        // RT-B01: All 15 OFFICE formats start in pdfMode=true with nativePdf=false -> CONVERT_PDF first & on retry
        DocumentToolPanel.LayoutState officeState = new DocumentToolPanel.LayoutState(false, true);
        check(officeState.isPdfMode() && officeState.open() == DocumentToolPanel.LayoutAction.CONVERT_PDF,
            "RT-B01 OFFICE LayoutState(false, true) requests CONVERT_PDF before opening");
        check(officeState.onConvertResult(false, "") == null && officeState.isRetryVisible()
                && officeState.open() == DocumentToolPanel.LayoutAction.CONVERT_PDF,
            "RT-B01 OFFICE failed conversion keeps retrying CONVERT_PDF");
        check(officeState.onConvertResult(true, "/api/office/pdf?path=x&k=0123456789abcdef0123")
                == DocumentToolPanel.LayoutAction.OPEN_PDF,
            "RT-B01 OFFICE conversion success opens converted PDF");
        officeState.onOpenFailed();
        check(officeState.converted().isEmpty() && officeState.open() == DocumentToolPanel.LayoutAction.CONVERT_PDF,
            "RT-B01 OFFICE open failure clears converted path and retries CONVERT_PDF");
        DocumentToolPanel.LayoutState pdfState = new DocumentToolPanel.LayoutState(true, true);
        check(pdfState.open() == DocumentToolPanel.LayoutAction.OPEN_PDF,
            "RT-B01 native PDF opens directly");
        pdfState.onOpenFailed();
        check(pdfState.open() == DocumentToolPanel.LayoutAction.OPEN_PDF,
            "RT-B01 native PDF stays OPEN_PDF on retry");

        // RT-B02: deleteIfEmpty only deletes size==0; >32KB clears stale prefs; tryBegin guard; writeOnSuccess no pre-truncation
        check(!SurfaceSaveAsHelper.deleteIfEmpty(null, null), "RT-B02 null resolver/uri never deletes");
        AtomicInteger deleteCalls = new AtomicInteger();
        check(!SurfaceSaveAsHelper.deleteIfEmptyCore(() -> 1024L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 0,
            "RT-B02 non-empty file (size=1024) never deleted");
        check(!SurfaceSaveAsHelper.deleteIfEmptyCore(() -> -1L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 0,
            "RT-B02 unknown/null size (-1) never deleted");
        check(!SurfaceSaveAsHelper.deleteIfEmptyCore(() -> { throw new LinkageError("stub"); },
                () -> { deleteCalls.incrementAndGet(); return true; }) && deleteCalls.get() == 0,
            "RT-B02 LinkageError/query failure safely returns false without deleting");
        check(SurfaceSaveAsHelper.deleteIfEmptyCore(() -> 0L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 1,
            "RT-B02 verified empty file (size==0) is deleted");

        Map<String, Object> savePrefsMap = new LinkedHashMap<>();
        android.content.SharedPreferences savePrefs = fakeSharedPrefs(savePrefsMap);
        SurfaceSaveAsHelper.persistPendingToPrefs(savePrefs, "/workspace/secret.txt", "secret.txt", "text/plain");
        check("/workspace/secret.txt".equals(savePrefsMap.get("pending_surf_save_src")),
            "RT-B02 small save persists pending source");
        SurfaceSaveAsHelper.persistPendingToPrefs(savePrefs, "data:image/png;base64," + "A".repeat(40_000), "card.png", "image/png");
        check(!savePrefsMap.containsKey("pending_surf_save_src") && !savePrefsMap.containsKey("pending_surf_save_name"),
            "RT-B02 >32KB data: URL immediately clears stale SharedPreferences");

        check(PathSaveAsStore.canBeginPending("", false), "RT-B02 empty memPendingPath can begin");
        check(!PathSaveAsStore.canBeginPending("/ws/first.txt", true), "RT-B02 active live owner blocks concurrent SaveAs");
        check(PathSaveAsStore.canBeginPending("/ws/first.txt", false), "RT-B02 destroyed owner does not deadlock next SaveAs");

        AtomicBoolean openedStream = new AtomicBoolean(false);
        boolean failedGateway = false;
        try {
            NativePathRouteHelper.writeOnSuccess(500, new ByteArrayInputStream(new byte[0]), () -> {
                openedStream.set(true);
                return new ByteArrayOutputStream();
            });
        } catch (IOException expected) {
            failedGateway = true;
        }
        check(failedGateway && !openedStream.get(),
            "RT-B02 NativePathRouteHelper never opens/truncates destination stream when gateway fails");
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        NativePathRouteHelper.writeOnSuccess(200, new ByteArrayInputStream("ok".getBytes(StandardCharsets.UTF_8)), () -> written);
        check("ok".equals(written.toString(StandardCharsets.UTF_8)),
            "RT-B02 NativePathRouteHelper writes stream on HTTP 200");

        // RT-B03: NativeWorkspaceTools.closeThenCore state machine
        List<String> trace = new ArrayList<>();
        NativeWorkspaceTools.closeThenCore(false, false, false, cb -> trace.add("confirm"),
            () -> trace.add("close"), () -> trace.add("after"));
        check(trace.equals(List.of("after")), "RT-B03 clean/no-current runs afterClosed immediately");
        trace.clear();
        NativeWorkspaceTools.closeThenCore(false, true, false, cb -> trace.add("confirm"),
            () -> trace.add("close"), () -> trace.add("after"));
        check(trace.equals(List.of("close", "after")), "RT-B03 clean tool closes then runs afterClosed");
        trace.clear();
        List<Runnable> pendingConfirm = new ArrayList<>();
        NativeWorkspaceTools.closeThenCore(false, true, true, cb -> { trace.add("confirm"); pendingConfirm.add(cb); },
            () -> trace.add("close"), () -> trace.add("after"));
        check(trace.equals(List.of("confirm")) && pendingConfirm.size() == 1,
            "RT-B03 dirty viewer defers close and switch until confirm");
        pendingConfirm.get(0).run();
        check(trace.equals(List.of("confirm", "close", "after")),
            "RT-B03 dirty viewer discard closes then switches");
        trace.clear();
        NativeWorkspaceTools.closeThenCore(true, true, false, cb -> trace.add("confirm"),
            () -> trace.add("close"), () -> trace.add("after"));
        check(trace.isEmpty(), "RT-B03 disposed tools never runs callbacks");

        // RT-B04: LinkClassifier end-to-end preserves #, ?, trailing space, %3A12, existing :12 files & P1VisualFixes URL suffixes
        NativeChatView.LinkAction specialLink = NativeChatView.classifyLinkTarget("/workspace/a #1?b .txt ");
        check(specialLink.kind() == NativeChatView.LinkKind.LOCAL_FILE
                && "/workspace/a #1?b .txt ".equals(specialLink.target()),
            "RT-B04 LinkClassifier preserves #, ? and trailing space in raw local path");
        NativeChatView.LinkAction hashLink = NativeChatView.classifyLinkTarget("/workspace/a#1.txt");
        check(hashLink.kind() == NativeChatView.LinkKind.LOCAL_FILE && "/workspace/a#1.txt".equals(hashLink.target()),
            "RT-B04 LinkClassifier preserves literal # in filename");
        NativeChatView.LinkAction qLink = NativeChatView.classifyLinkTarget("/workspace/a?b.txt");
        check(qLink.kind() == NativeChatView.LinkKind.LOCAL_FILE && "/workspace/a?b.txt".equals(qLink.target()),
            "RT-B04 LinkClassifier preserves literal ? in filename");
        NativeChatView.LinkAction pctColon = NativeChatView.classifyLinkTarget("file:///workspace/time%3A12");
        check(pctColon.kind() == NativeChatView.LinkKind.LOCAL_FILE && "/workspace/time:12".equals(pctColon.target()),
            "RT-B04 LinkClassifier preserves decoded %3A12 without line stripping");
        NativeChatView.LinkAction pngParam = NativeChatView.classifyLinkTarget("/path/a.PNG?t=123#frag");
        check(pngParam.kind() == NativeChatView.LinkKind.LOCAL_IMAGE && "/path/a.PNG".equals(pngParam.target()),
            "RT-B04 LinkClassifier preserves P1VisualFixes image query/fragment stripping");
        NativeChatView.LinkAction pySection = NativeChatView.classifyLinkTarget("/path/bili_upload.py?raw=1#section");
        check(pySection.kind() == NativeChatView.LinkKind.LOCAL_FILE && "/path/bili_upload.py".equals(pySection.target()),
            "RT-B04 LinkClassifier preserves P1VisualFixes script ?raw=1#section");
        NativeChatView.LinkAction pyLine = NativeChatView.classifyLinkTarget("/path/bili_upload.py?raw=1#L10");
        check(pyLine.kind() == NativeChatView.LinkKind.LOCAL_FILE && "/path/bili_upload.py:10".equals(pyLine.target()),
            "RT-B04 LinkClassifier preserves P1VisualFixes script ?raw=1#L10");

        Path tmpDir = Files.createTempDirectory("rt-b04-colon-");
        try {
            Path colonFile = Files.createFile(tmpDir.resolve("log:12"));
            NativeChatView.LinkAction existingColon = NativeChatView.classifyLinkTarget(colonFile.toAbsolutePath().toString());
            check(existingColon.kind() == NativeChatView.LinkKind.LOCAL_FILE
                    && colonFile.toAbsolutePath().toString().equals(existingColon.target()),
                "RT-B04 existing disk file ending with :12 is not stripped by LinkClassifier");
        } finally {
            try (var s = Files.list(tmpDir)) {
                for (Path p : s.toList()) Files.deleteIfExists(p);
            }
            Files.deleteIfExists(tmpDir);
        }

        // RT-B05: resolveBootLanguagePref, SurfaceBridgeRouter theme_sync(lang) & Tr pre-init lock
        check("fr".equals(SurfaceAssetLoader.resolveBootLanguagePref("fr", "auto")),
            "RT-B05 resolveBootLanguagePref prioritizes explicit surfacePref fr over stale auto");
        List<String> b05LangEvents = new ArrayList<>();
        NativeWebSurfacePane.Host b05Host = (NativeWebSurfacePane.Host) Proxy.newProxyInstance(
            NativeWebSurfacePane.Host.class.getClassLoader(),
            new Class<?>[] { NativeWebSurfacePane.Host.class },
            (proxy, method, args) -> {
                if ("onLanguageChanged".equals(method.getName()) && args != null && args.length == 1) {
                    b05LangEvents.add(String.valueOf(args[0]));
                }
                Class<?> rt = method.getReturnType();
                return rt == boolean.class ? Boolean.FALSE : null;
            }
        );
        SurfaceBridgeRouter b05Router = SurfaceBridgeRouter.createForTest("fr", () -> "fr", b05Host);
        b05Router.dispatchForTest("{\"t\":\"theme_sync\",\"kind\":\"lang\",\"value\":\"en\",\"pref\":\"auto\"}");
        check(b05LangEvents.isEmpty(),
            "RT-B05 savedPref=fr refuses late incomingPref=auto overwrite");

        Locale prevLoc = Locale.getDefault();
        try {
            Tr.initUiPrefsForTest(null);
            Locale.setDefault(Locale.JAPANESE);
            String beforeInit = Tr.lang();
            check("ja".equals(beforeInit), "RT-B05 Tr.lang() before init uses OS locale ja");
            Map<String, Object> trBacking = new LinkedHashMap<>();
            trBacking.put("lang", "fr");
            Tr.initUiPrefsForTest(fakeSharedPrefs(trBacking));
            check("fr".equals(Tr.lang()), "RT-B05 Tr.lang() after init reads persisted fr instead of locking empty pref");
        } finally {
            Tr.initUiPrefsForTest(null);
            Locale.setDefault(prevLoc);
        }

        // RT-B06: NativeWebSurfacePane.dispatchThemeOrDefer defers when port==null and sends when port!=null
        AtomicBoolean pendingThemeFlag = new AtomicBoolean(false);
        AtomicInteger sentThemeCount = new AtomicInteger(0);
        boolean sentNow = NativeWebSurfacePane.dispatchThemeOrDefer(
            false, () -> pendingThemeFlag.set(true), sentThemeCount::incrementAndGet);
        check(!sentNow && pendingThemeFlag.get() && sentThemeCount.get() == 0,
            "RT-B06 applyTheme before port marks pendingTheme without dropping");
        boolean sentReady = NativeWebSurfacePane.dispatchThemeOrDefer(
            true, () -> pendingThemeFlag.set(true), sentThemeCount::incrementAndGet);
        check(sentReady && sentThemeCount.get() == 1,
            "RT-B06 applyTheme with active port dispatches theme immediately");

        // RT-B08: viewer boot injects only target draft + attachViewerDraft + oversized draft eviction
        Map<String, Object> draftMap = new LinkedHashMap<>();
        for (int i = 1; i <= 16; i++) {
            draftMap.put("cc.draft:/w/file" + i + ".txt", "{\"at\":" + i + ",\"text\":\"body-" + i + "\"}");
        }
        android.content.SharedPreferences draftSp = fakeSharedPrefs(draftMap);
        Map<String, String> bootViewer = new LinkedHashMap<>();
        SurfaceAssetLoader.injectTargetDraft(bootViewer, draftSp, "viewer", "/w/file7.txt");
        check(bootViewer.size() == 1 && bootViewer.containsKey("cc.draft:/w/file7.txt"),
            "RT-B08 viewer boot injects only target file7 draft, excluding other 15");
        Map<String, String> bootPage = new LinkedHashMap<>();
        SurfaceAssetLoader.injectTargetDraft(bootPage, draftSp, "page", "/w/file7.txt");
        check(bootPage.isEmpty(), "RT-B08 page mode boot injects 0 drafts");

        Map<String, Object> navViewerMsg = new LinkedHashMap<>();
        SurfaceAssetLoader.attachViewerDraft(draftSp, navViewerMsg, true, "/w/file7.txt");
        check("{\"at\":7,\"text\":\"body-7\"}".equals(navViewerMsg.get("draft")),
            "RT-B08 attachViewerDraft populates draft for Mode.VIEWER");
        Map<String, Object> navPageMsg = new LinkedHashMap<>();
        SurfaceAssetLoader.attachViewerDraft(draftSp, navPageMsg, false, "/w/file7.txt");
        check(!navPageMsg.containsKey("draft"),
            "RT-B08 attachViewerDraft omits draft when isViewer=false");

        String overJson = "{\"at\":2,\"text\":\"" + "\\\"".repeat(1024 * 1024) + "\"}";
        Map<String, String> mergedEvict = SurfaceAssetLoader.mergeDraftUpdate(
            Map.of("cc.draft:/w/big.json", "{\"at\":1,\"text\":\"old-v1\"}"),
            "cc.draft:/w/big.json", overJson, 16);
        check(!mergedEvict.containsKey("cc.draft:/w/big.json"),
            "RT-B08 mergeDraftUpdate evicts stale v1 when new draft exceeds 1.5 MiB JSON cap");

        // R2B-01: /sdcard <-> /storage/emulated/0 alias matching in injectTargetDraft & attachViewerDraft
        Map<String, Object> aliasMap = new LinkedHashMap<>();
        String sdDraft = "{\"at\":1700000000000,\"text\":\"unsaved sdcard\"}";
        aliasMap.put("cc.draft:/storage/emulated/0/hachimia/notes.md", sdDraft);
        aliasMap.put("cc.draft:/sdcard/hachimia/rev.md", "{\"at\":1700000000001,\"text\":\"rev\"}");
        android.content.SharedPreferences aliasSp = fakeSharedPrefs(aliasMap);
        Map<String, String> aliasBoot = new LinkedHashMap<>();
        SurfaceAssetLoader.injectTargetDraft(aliasBoot, aliasSp, "viewer", "/sdcard/hachimia/notes.md");
        check(sdDraft.equals(aliasBoot.get("cc.draft:/sdcard/hachimia/notes.md"))
                && sdDraft.equals(aliasBoot.get("cc.draft:/storage/emulated/0/hachimia/notes.md")),
            "R2B-01 injectTargetDraft matches /storage/emulated/0 draft for /sdcard target");
        Map<String, Object> aliasNav = new LinkedHashMap<>();
        SurfaceAssetLoader.attachViewerDraft(aliasSp, aliasNav, true, "/sdcard/hachimia/notes.md");
        check(sdDraft.equals(aliasNav.get("draft"))
                && "cc.draft:/storage/emulated/0/hachimia/notes.md".equals(aliasNav.get("draftKey")),
            "R2B-01 attachViewerDraft matches canonical draft and populates draftKey");
        Map<String, Object> revNav = new LinkedHashMap<>();
        SurfaceAssetLoader.attachViewerDraft(aliasSp, revNav, true, "/storage/emulated/0/hachimia/rev.md");
        check("{\"at\":1700000000001,\"text\":\"rev\"}".equals(revNav.get("draft")),
            "R2B-01 reverse /sdcard draft matches /storage/emulated/0 target");

        // R2B-03: LinkAction exactPath + line preserves %3A12 & #L5 without secondary :line stripping
        NativeChatView.LinkAction pctColonAct = NativeChatView.classifyLinkTarget("file:///workspace/time%3A12");
        check("/workspace/time:12".equals(pctColonAct.target()) && "/workspace/time:12".equals(pctColonAct.exactPath())
                && pctColonAct.line() == 0,
            "R2B-03 LinkAction preserves exactPath=/workspace/time:12 line=0");
        PathTarget toolsColon = NativeWorkspaceTools.resolveClassifiedLocal(pctColonAct);
        PathTarget fallbackColon = NativePathRouteHelper.resolveLocalFallback(pctColonAct);
        check(toolsColon != null && "/workspace/time:12".equals(toolsColon.path()) && toolsColon.line() == 0
                && fallbackColon != null && "/workspace/time:12".equals(fallbackColon.path()) && fallbackColon.line() == 0,
            "R2B-03 resolveClassifiedLocal & resolveLocalFallback do not strip :12 from time:12");

        Path tmpColonDir = Files.createTempDirectory("r2b03-colon-");
        try {
            Path time12File = Files.createFile(tmpColonDir.resolve("time:12"));
            String uriWithLine = "file://" + tmpColonDir.toAbsolutePath() + "/time%3A12#L5";
            NativeChatView.LinkAction pctLineAct = NativeChatView.classifyLinkTarget(uriWithLine);
            check((time12File.toAbsolutePath() + ":5").equals(pctLineAct.target())
                    && time12File.toAbsolutePath().toString().equals(pctLineAct.exactPath()) && pctLineAct.line() == 5,
                "R2B-03 LinkAction keeps compatible target():5 while preserving exactPath and line=5");
            PathTarget toolsColonLine = NativeWorkspaceTools.resolveClassifiedLocal(pctLineAct);
            PathTarget fallbackColonLine = NativePathRouteHelper.resolveLocalFallback(pctLineAct);
            check(toolsColonLine != null && time12File.toAbsolutePath().toString().equals(toolsColonLine.path())
                    && toolsColonLine.line() == 5
                    && fallbackColonLine != null && time12File.toAbsolutePath().toString().equals(fallbackColonLine.path())
                    && fallbackColonLine.line() == 5,
                "R2B-03 existing disk time:12#L5 preserves filename and line=5");
        } finally {
            try (var s = Files.list(tmpColonDir)) { for (Path p : s.toList()) Files.deleteIfExists(p); }
            Files.deleteIfExists(tmpColonDir);
        }
        NativeChatView.LinkAction legacy2Arg = new NativeChatView.LinkAction(
            NativeChatView.LinkKind.LOCAL_FILE, "/path/bili_upload.py:10");
        PathTarget legacyResolved = NativeWorkspaceTools.resolveClassifiedLocal(legacy2Arg);
        check(legacyResolved != null && "/path/bili_upload.py".equals(legacyResolved.path()) && legacyResolved.line() == 10,
            "R2B-03 2-arg LinkAction compatibility still extracts :10");

        // R2B-04: NativeWorkspaceTools.resolveOpenPath uses parseBareLocal when !File.exists()
        for (String raw : List.of("/workspace/a #1?b .txt ", "/workspace/a#1.txt", "/workspace/a?b.txt")) {
            PathTarget pt = NativeWorkspaceTools.resolveOpenPath(raw, 0);
            check(pt != null && raw.equals(pt.path()) && pt.line() == 0,
                "R2B-04 resolveOpenPath preserves bare path without #/? truncation: " + raw);
        }
        PathTarget openUrlQuery = NativeWorkspaceTools.resolveOpenPath("/workspace/a.png?v=1.2", 0);
        check(openUrlQuery != null && "/workspace/a.png".equals(openUrlQuery.path())
                && openUrlQuery.kind() == PathTarget.Kind.IMAGE,
            "R2B-04 resolveOpenPath strips URL ?v=1.2 on non-existent path");
        PathTarget openExplicitLine = NativeWorkspaceTools.resolveOpenPath("/workspace/a#1.txt", 7);
        check(openExplicitLine != null && "/workspace/a#1.txt".equals(openExplicitLine.path()) && openExplicitLine.line() == 7,
            "R2B-04 resolveOpenPath preserves literal # with explicitLine>0");

        // R2B-05: SurfaceBridgeRouter pref_set(ackId) emits pref_ack after commit + R2B-11 oversized draft eviction
        Map<String, Object> routerPrefsMap = new LinkedHashMap<>();
        routerPrefsMap.put("ccapp.lang", "fr");
        routerPrefsMap.put("cc.draft:/sdcard/hachimia/big.json", "{\"at\":1,\"text\":\"old\"}");
        routerPrefsMap.put("cc.draft:/storage/emulated/0/hachimia/big.json", "{\"at\":1,\"text\":\"old\"}");
        android.content.SharedPreferences routerSp = fakeSharedPrefs(routerPrefsMap);
        List<Map<String, Object>> postedMsgs = new ArrayList<>();
        List<String> routerLangEvents = new ArrayList<>();
        List<String> routerPrefEvents = new ArrayList<>();
        NativeWebSurfacePane.Host rHost = (NativeWebSurfacePane.Host) Proxy.newProxyInstance(
            NativeWebSurfacePane.Host.class.getClassLoader(),
            new Class<?>[] { NativeWebSurfacePane.Host.class },
            (proxy, method, args) -> {
                if ("onLanguageChanged".equals(method.getName()) && args != null && args.length == 1) {
                    routerLangEvents.add(String.valueOf(args[0]));
                } else if ("onSurfacePrefChanged".equals(method.getName()) && args != null && args.length == 2) {
                    routerPrefEvents.add(args[0] + "=" + args[1]);
                }
                Class<?> rt = method.getReturnType();
                return rt == boolean.class ? Boolean.FALSE : null;
            }
        );
        SurfaceBridgeRouter ackRouter = SurfaceBridgeRouter.createForTest(rHost, routerSp, postedMsgs::add);
        ackRouter.dispatchForTest("{\"t\":\"pref_set\",\"k\":\"ccapp.lang\",\"v\":\"auto\",\"ackId\":42}");
        check("auto".equals(routerPrefsMap.get("ccapp.lang")) && routerLangEvents.equals(List.of("auto"))
                && postedMsgs.size() == 1 && "pref_ack".equals(postedMsgs.get(0).get("t"))
                && Integer.valueOf(42).equals(postedMsgs.get(0).get("id"))
                && "ccapp.lang".equals(postedMsgs.get(0).get("k")),
            "R2B-05 pref_set for ccapp.lang with ackId=42 commits pref and replies pref_ack");

        String overPayload = "{\"at\":2,\"text\":\"" + "\\\"".repeat(1024 * 1024) + "\"}";
        ackRouter.dispatchForTest("{\"t\":\"pref_set\",\"k\":\"cc.draft:/sdcard/hachimia/big.json\",\"v\":"
            + ha.chi.mia.ui.model.JsonWriter.stringify(overPayload) + "}");
        check(!routerPrefsMap.containsKey("cc.draft:/sdcard/hachimia/big.json")
                && !routerPrefsMap.containsKey("cc.draft:/storage/emulated/0/hachimia/big.json")
                && routerPrefEvents.contains("cc.draft:/sdcard/hachimia/big.json=null"),
            "R2B-11 oversized draft pref_set evicts native draft and alias keys");

        // R2B-06: SurfaceClient.onPageStarted clears ready & port so reload theme defers to pendingTheme
        String paneSrc = readRepoFile("android/java/ha/chi/mia/ui/web/NativeWebSurfacePane.java");
        check(paneSrc.contains("public void onPageStarted(WebView view, String url")
                && paneSrc.contains("ready = false; closePort();"),
            "R2B-06 NativeWebSurfacePane.SurfaceClient resets ready and closes port in onPageStarted");

        // R2B-09: PathSaveAsStore whitespace-only rejection + runGuardedSaveAs finally lock release
        check(PathSaveAsStore.canBeginPending("   ", true),
            "R2B-09 canBeginPending treats whitespace-only memPath as empty/non-blocking");
        PathSaveAsStore.savePendingForTest("   ");
        check(PathSaveAsStore.peekMemPendingForTest().isEmpty(),
            "R2B-09 savePendingForTest rejects whitespace-only path");
        AtomicInteger guardClears = new AtomicInteger();
        check(!NativeSurfaceCoordinator.runGuardedSaveAs(() -> true, () -> false, guardClears::incrementAndGet)
                && guardClears.get() == 1,
            "R2B-09 runGuardedSaveAs clears pending lock when launch returns false");
        guardClears.set(0);
        boolean threwLaunch = false;
        try {
            NativeSurfaceCoordinator.runGuardedSaveAs(() -> true,
                () -> { throw new IllegalArgumentException("bad rom picker"); }, guardClears::incrementAndGet);
        } catch (IllegalArgumentException expected) {
            threwLaunch = true;
        }
        check(threwLaunch && guardClears.get() == 1,
            "R2B-09 runGuardedSaveAs releases pending lock in finally on unexpected RuntimeException");

        // R2B-10: cleanupFailedDestinationCore deletes startedEmpty partial file, preserves pre-existing non-empty file
        AtomicInteger partialDel = new AtomicInteger();
        check(SurfaceSaveAsHelper.cleanupFailedDestinationCore(true, () -> 28L, () -> { partialDel.incrementAndGet(); return true; })
                && partialDel.get() == 1,
            "R2B-10 cleanupFailedDestinationCore deletes brand-new file with partial bytes when startedEmpty=true");
        AtomicInteger existingDel = new AtomicInteger();
        check(!SurfaceSaveAsHelper.cleanupFailedDestinationCore(false, () -> 1024L, () -> { existingDel.incrementAndGet(); return true; })
                && existingDel.get() == 0,
            "R2B-10 cleanupFailedDestinationCore preserves non-empty existing file when startedEmpty=false");
        AtomicInteger emptyExistingDel = new AtomicInteger();
        check(SurfaceSaveAsHelper.cleanupFailedDestinationCore(false, () -> 0L, () -> { emptyExistingDel.incrementAndGet(); return true; })
                && emptyExistingDel.get() == 1,
            "R2B-10 cleanupFailedDestinationCore deletes 0-byte file when startedEmpty=false");
        check(SurfaceSaveAsHelper.querySize(null, null) == -1L,
            "R2B-10 querySize(null, null) returns -1L safely");
    }

    private static void testRealDeviceRt3Regressions() throws IOException {
        // RT3-1: ToolAdminClient accepts null/blank error values and valid DIAGNOSTICS status payloads
        Map<String, Object> diagHealthy = new LinkedHashMap<>();
        diagHealthy.put("supported", true);
        diagHealthy.put("running", false);
        diagHealthy.put("at", 1700000000000L);
        diagHealthy.put("pass", 38);
        diagHealthy.put("fail", List.of());
        diagHealthy.put("stale", false);
        diagHealthy.put("error", null);
        check(!ToolAdminClient.hasErrorField(diagHealthy),
            "RT3-1 hasErrorField ignores JSON error:null");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.DIAGNOSTICS, true, diagHealthy),
            "RT3-1 healthy /api/env-facts with error:null succeeds");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.DIAGNOSTICS_RUN, true, diagHealthy),
            "RT3-1 /api/env-facts/rerun with error:null succeeds");

        Map<String, Object> diagPrevTimeout = new LinkedHashMap<>(diagHealthy);
        diagPrevTimeout.put("error", "timeout");
        check(ToolAdminClient.hasErrorField(diagPrevTimeout),
            "RT3-1 hasErrorField detects non-empty string error");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.DIAGNOSTICS, true, diagPrevTimeout),
            "RT3-1 /api/env-facts with previous selftest timeout still renders so user can rerun");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.DIAGNOSTICS, false, diagPrevTimeout),
            "RT3-1 non-2xx HTTP status on DIAGNOSTICS still fails");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.DIAGNOSTICS, true, Map.of("error", "forbidden")),
            "RT3-1 DIAGNOSTICS error payload without supported boolean fails closed");

        Map<String, Object> blankErr = new LinkedHashMap<>();
        blankErr.put("projects", List.of());
        blankErr.put("error", "   ");
        check(!ToolAdminClient.hasErrorField(blankErr),
            "RT3-1 hasErrorField ignores whitespace-only error string");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.PROJECTS, true, blankErr),
            "RT3-1 PROJECTS with blank error succeeds");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.PROJECTS, true, Map.of("error", "boom")),
            "RT3-1 PROJECTS with real error fails");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.PROJECTS, true, Map.of("error", true)),
            "RT3-1 PROJECTS with boolean true error fails closed");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.ARCHIVE_JOB, true, Map.of("state", "error", "error", "bad pw")),
            "RT3-1 ARCHIVE_JOB state=error still passes through to show extraction failure card");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.GIT_STATUS, true, Map.of("notRepo", true, "error", "not_repo")),
            "RT3-1 GIT_STATUS notRepo still passes through to show init card");

        // RT3-3: NativeChatChrome never overwrites non-chat page header subtitle or unhides context bar
        check(NativeChatChrome.shouldSyncChatSubtitle("", true),
            "RT3-3 chat surface with chromeState syncs chat subtitle on theme update");
        check(NativeChatChrome.shouldSyncChatSubtitle(null, true),
            "RT3-3 null pageOverrideId with chromeState syncs chat subtitle");
        check(!NativeChatChrome.shouldSyncChatSubtitle("sched", true),
            "RT3-3 active pageOverrideId blocks chat subtitle overwrite on theme update");
        check(!NativeChatChrome.shouldSyncChatSubtitle("", false),
            "RT3-3 missing chromeState skips syncSubtitle");
        String chromeSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatChrome.java");
        check(chromeSrc.contains("if (shouldSyncChatSubtitle(pageOverrideId, lastChromeState != null)) syncSubtitle(lastChromeState);"),
            "RT3-3 applyChromeTheme guards syncSubtitle behind shouldSyncChatSubtitle");
        check(chromeSrc.contains("void refreshContextBar(ChatState s)"),
            "RT3-3 NativeChatChrome gates context bar refresh by pageOverrideId");
        String chatViewSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatView.java");
        check(chatViewSrc.contains("chrome.refreshContextBar(st);"),
            "RT3-3 NativeChatView.refreshContextBar delegates through NativeChatChrome guard");
    }

    private static void testBatch06Contracts() {
        // #28: NativeDrawerClient.parseBatchTrashBody preserves done/failed/busy and fails closed on bad payload
        NativeDrawerClient.BatchTrashResult partial = NativeDrawerClient.parseBatchTrashBody(
            200, "{\"ok\":true,\"done\":[\"B\"],\"failed\":[\"A\",\"C\"],\"busy\":[\"A\"]}", "");
        check(partial.ok() && partial.done().equals(List.of("B"))
                && partial.failed().equals(List.of("A", "C"))
                && partial.busy().equals(List.of("A")) && partial.goneCount() == 1,
            "#28 parseBatchTrashBody preserves done/failed/busy and computes goneCount");
        NativeDrawerClient.BatchTrashResult legacyNoBusy = NativeDrawerClient.parseBatchTrashBody(
            200, "{\"ok\":true,\"done\":[\"B\"],\"failed\":[\"A\"]}", "");
        check(legacyNoBusy.ok() && legacyNoBusy.busyCount() == 1 && legacyNoBusy.goneCount() == 0,
            "#28 parseBatchTrashBody falls back to busy=failed when older gateway omits busy");
        NativeDrawerClient.BatchTrashResult badJson = NativeDrawerClient.parseBatchTrashBody(200, "not-json", "");
        check(!badJson.ok() && !badJson.error().isEmpty(),
            "#28 parseBatchTrashBody fails closed on malformed JSON");
        NativeDrawerClient.BatchTrashResult httpErr = NativeDrawerClient.parseBatchTrashBody(
            500, "{\"ok\":false,\"message\":\"disk full\"}", "HTTP 500");
        check(!httpErr.ok() && "disk full".equals(httpErr.error()),
            "#28 parseBatchTrashBody propagates server error message on non-2xx");

        // #35: ToolAdminClient allows LOGIN_STATUS unknown/stale status payloads with error field
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.LOGIN_STATUS, true,
                Map.of("loggedIn", false, "unknown", true, "error", "agy not installed")),
            "#35 LOGIN_STATUS unknown:true with error passes through for three-state UI");
        check(!ToolAdminClient.isReplyFailure(AdminRequest.Op.LOGIN_STATUS, true,
                Map.of("loggedIn", true, "stale", true, "error", "timeout")),
            "#35 LOGIN_STATUS stale:true with error passes through for cached warning");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.LOGIN_STATUS, true,
                Map.of("error", "unauthorized")),
            "#35 LOGIN_STATUS error without loggedIn boolean still fails closed");
        check(ToolAdminClient.isReplyFailure(AdminRequest.Op.LOGIN_STATUS, false,
                Map.of("loggedIn", false, "unknown", true, "error", "500")),
            "#35 non-2xx LOGIN_STATUS still fails closed");

        // #36: TerminalPane copy cap raised to 120k and truncation toasts never falsely say "已复制全部"
        check(TerminalPane.maxCopyChars() >= 120_000,
            "#36 TerminalPane.maxCopyChars allows 12,001+ chars without dropping prefix");
        check("已复制全部".equals(TerminalPane.copyToastMessage(false, false, false)),
            "#36 uncut full copy reports 已复制全部");
        check("已复制最后 3000 行".equals(TerminalPane.copyToastMessage(false, true, false)),
            "#36 line-cut full copy reports 已复制最后 3000 行");
        String fullCharCut = TerminalPane.copyToastMessage(false, false, true);
        check(!fullCharCut.equals("已复制全部") && fullCharCut.contains("末尾"),
            "#36 char-cut full copy explicitly warns trailing truncation: " + fullCharCut);
        check("已复制选中内容".equals(TerminalPane.copyToastMessage(true, false, false)),
            "#36 uncut selection copy reports 已复制选中内容");
        String selCharCut = TerminalPane.copyToastMessage(true, false, true);
        check(!selCharCut.equals("已复制选中内容") && selCharCut.contains("截断"),
            "#36 char-cut selection copy explicitly warns truncation: " + selCharCut);
    }

    private static void testSurfaceWarmStandbyAndLocalFontContracts() throws IOException {
        // 1. Real temp files: SurfaceLocalAssets.openLocalFontFile verifies magic header + lossless stream bytes
        Path tmpDir = Files.createTempDirectory("surface-local-font-");
        try {
            byte[][] headers = {
                { 0x00, 0x01, 0x00, 0x00, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 },
                { 'O', 'T', 'T', 'O', 11, 12, 13, 14, 15, 16, 17, 18 },
                { 'w', 'O', 'F', 'F', 21, 22, 23, 24, 25, 26, 27, 28 },
                { 'w', 'O', 'F', '2', 31, 32, 33, 34, 35, 36, 37, 38 },
            };
            String[] expectedMimes = { "font/ttf", "font/otf", "font/woff", "font/woff2" };
            for (int i = 0; i < headers.length; i++) {
                Path f = tmpDir.resolve("f" + i + ".font");
                Files.write(f, headers[i]);
                SurfaceLocalAssets.LocalFontStream lf = SurfaceLocalAssets.openLocalFontFile(f.toFile());
                check(lf != null && expectedMimes[i].equals(lf.mime()) && lf.length() == headers[i].length,
                    "openLocalFontFile detects " + expectedMimes[i] + " with exact length");
                byte[] readBack;
                try (var in = lf.stream()) {
                    readBack = in.readAllBytes();
                }
                check(java.util.Arrays.equals(headers[i], readBack),
                    "openLocalFontFile PushbackInputStream preserves all bytes losslessly for " + expectedMimes[i]);
            }
            Path badMagic = tmpDir.resolve("bad.font");
            Files.write(badMagic, "<!DOCTYPE html>not a font".getBytes(StandardCharsets.UTF_8));
            check(SurfaceLocalAssets.openLocalFontFile(badMagic.toFile()) == null,
                "openLocalFontFile rejects non-font HTML file");
            Path tiny = tmpDir.resolve("tiny.font");
            Files.write(tiny, new byte[] { 'O', 'T', 'T', 'O', 1, 2 });
            check(SurfaceLocalAssets.openLocalFontFile(tiny.toFile()) == null,
                "openLocalFontFile rejects truncated <12 byte font file");
            check(SurfaceLocalAssets.openLocalFontFile(tmpDir.resolve("missing.font").toFile()) == null,
                "openLocalFontFile returns null for missing file");

            // Uploaded font atomic cache write + round-trip read + invalid rejection
            Path cachedOut = tmpDir.resolve("0123456789ab.font");
            byte[] ttfPayload = { 0x00, 0x01, 0x00, 0x00, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14 };
            check(SurfaceLocalAssets.writeCachedUserFontBytes(cachedOut.toFile(), ttfPayload),
                "writeCachedUserFontBytes atomically writes valid TTF font");
            SurfaceLocalAssets.LocalFontStream cachedStream = SurfaceLocalAssets.openLocalFontFile(cachedOut.toFile());
            check(cachedStream != null && "font/ttf".equals(cachedStream.mime()) && cachedStream.length() == ttfPayload.length,
                "cached uploaded TTF opens cleanly with FD-atomic length");
            if (cachedStream != null) {
                try (var in = cachedStream.stream()) {
                    check(java.util.Arrays.equals(ttfPayload, in.readAllBytes()),
                        "cached uploaded TTF bytes match losslessly");
                }
            }
            check(!SurfaceLocalAssets.writeCachedUserFontBytes(tmpDir.resolve("badout.font").toFile(),
                    "<!DOCTYPE html>evil".getBytes(StandardCharsets.UTF_8)),
                "writeCachedUserFontBytes rejects non-font bytes");
            check(!SurfaceLocalAssets.writeCachedUserFontBytes(tmpDir.resolve("tinyout.font").toFile(),
                    new byte[] { 'O', 'T', 'T', 'O', 1 }),
                "writeCachedUserFontBytes rejects <12 byte payload");
        } finally {
            try (var s = Files.list(tmpDir)) { for (Path p : s.toList()) Files.deleteIfExists(p); }
            Files.deleteIfExists(tmpDir);
        }

        // 2. Deleted & uploaded font ID parsing + hot web asset allowlist (never caches multi-MB fonts in Java heap)
        check("0123456789ab".equals(SurfaceLocalAssets.parseDeletedFontId("{\"id\":\"0123456789ab\"}".getBytes(StandardCharsets.UTF_8))),
            "parseDeletedFontId extracts valid 12-hex id");
        check(SurfaceLocalAssets.parseDeletedFontId("{\"id\":\"../evil\"}".getBytes(StandardCharsets.UTF_8)).isEmpty(),
            "parseDeletedFontId rejects path traversal id");
        check(SurfaceLocalAssets.parseDeletedFontId("not-json".getBytes(StandardCharsets.UTF_8)).isEmpty(),
            "parseDeletedFontId rejects malformed JSON");
        check(SurfaceLocalAssets.parseDeletedFontId(null).isEmpty(), "parseDeletedFontId rejects null");

        check("abcdef012345".equals(SurfaceLocalAssets.parseUploadedFontId("{\"ok\":true,\"font\":{\"id\":\"abcdef012345\",\"name\":\"Test\"}}".getBytes(StandardCharsets.UTF_8))),
            "parseUploadedFontId extracts valid 12-hex font.id");
        check(SurfaceLocalAssets.parseUploadedFontId("{\"ok\":true,\"font\":{\"id\":\"../evil\"}}".getBytes(StandardCharsets.UTF_8)).isEmpty(),
            "parseUploadedFontId rejects traversal id");
        check(SurfaceLocalAssets.parseUploadedFontId("{\"ok\":true}".getBytes(StandardCharsets.UTF_8)).isEmpty(),
            "parseUploadedFontId rejects missing font object");
        check(SurfaceLocalAssets.parseUploadedFontId(null).isEmpty(), "parseUploadedFontId rejects null");

        check(SurfaceLocalAssets.isHotCacheableWebAsset("style.css")
                && SurfaceLocalAssets.isHotCacheableWebAsset("theme.js")
                && SurfaceLocalAssets.isHotCacheableWebAsset("lang-en.js"),
            "hot text assets are eligible for soft-reference cache");
        check(!SurfaceLocalAssets.isHotCacheableWebAsset("fonts/hei-400.woff2")
                && !SurfaceLocalAssets.isHotCacheableWebAsset("pdfjs/pdf.min.mjs")
                && !SurfaceLocalAssets.isHotCacheableWebAsset("help/zh.md")
                && !SurfaceLocalAssets.isHotCacheableWebAsset("sub/lang-en.js"),
            "fonts, pdfjs, docs and nested paths stay streamed rather than cached in Java heap");

        // 3. Theme signature detects any font/theme/accent change while collapsing identical theme messages,
        // and empty ufonts emits "[]" so deleting the last custom font clears Theme.fonts on warm panes.
        Map<String, Object> tm1 = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            true, "ss-dark", "m", "u:0123456789ab", "serif", "{\"accent\":\"#4285f4\"}", "[{\"id\":\"0123456789ab\"}]");
        Map<String, Object> tmSame = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            true, "ss-dark", "m", "u:0123456789ab", "serif", "{\"accent\":\"#4285f4\"}", "[{\"id\":\"0123456789ab\"}]");
        Map<String, Object> tmDiffFont = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            true, "ss-dark", "m", "cc", "serif", "{\"accent\":\"#4285f4\"}", "[{\"id\":\"0123456789ab\"}]");
        Map<String, Object> tmEmptyFonts = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            true, "ss-dark", "m", "cc", "serif", "{\"accent\":\"#4285f4\"}", "");
        check(SurfaceLocalAssets.themeSignature(tm1).equals(SurfaceLocalAssets.themeSignature(tmSame)),
            "themeSignature is stable for identical theme/font prefs");
        check(!SurfaceLocalAssets.themeSignature(tm1).equals(SurfaceLocalAssets.themeSignature(tmDiffFont)),
            "themeSignature changes when uifont changes");
        check("[]".equals(tmEmptyFonts.get("ufonts")),
            "buildThemeMessageFromPrefs emits explicit ufonts=[] when all custom fonts are removed");

        // 3b. Accent reset contract: explicit "" removes stale accent from cc.ui while null leaves saved cc.ui intact
        String savedWithAccent = "{\"accent\":\"#4285f4\",\"gcPaper\":30,\"navPins\":[\"sessions\"]}";
        Map<String, Object> clearedUi = MiniJson.asObj(MiniJson.parse(
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, "")));
        check(!clearedUi.containsKey("accent") && MiniJson.numInt(clearedUi, "gcPaper", 0) == 30,
            "mergeUiJsonWithAccent removes stale accent on explicit empty string while preserving sibling keys");
        Map<String, Object> preservedUi = MiniJson.asObj(MiniJson.parse(
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, null)));
        check("#4285f4".equals(MiniJson.str(preservedUi, "accent", ""))
                && MiniJson.numInt(preservedUi, "gcPaper", 0) == 30,
            "mergeUiJsonWithAccent keeps saved accent unchanged when KEY_ACCENT is null (never set)");
        Map<String, Object> updatedUi = MiniJson.asObj(MiniJson.parse(
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, "#D23A2F")));
        check("#d23a2f".equals(MiniJson.str(updatedUi, "accent", ""))
                && MiniJson.numInt(updatedUi, "gcPaper", 0) == 30,
            "mergeUiJsonWithAccent normalizes valid hex accent to lowercase");
        Map<String, Object> invalidAccentUi = MiniJson.asObj(MiniJson.parse(
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, "not-a-color")));
        check("#4285f4".equals(MiniJson.str(invalidAccentUi, "accent", "")),
            "mergeUiJsonWithAccent ignores non-empty malformed accent without wiping saved accent");
        Map<String, Object> malformedSavedUi = MiniJson.asObj(MiniJson.parse(
            SurfaceAssetLoader.mergeUiJsonWithAccent("not-json", "")));
        check(malformedSavedUi.isEmpty(),
            "mergeUiJsonWithAccent falls back to empty object on malformed saved cc.ui");
        Map<String, Object> tmBeforeReset = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            false, "ss-light", "m", "cc", "serif",
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, "#4285f4"), "[]");
        Map<String, Object> tmAfterReset = SurfaceAssetLoader.buildThemeMessageFromPrefs(
            false, "ss-light", "m", "cc", "serif",
            SurfaceAssetLoader.mergeUiJsonWithAccent(savedWithAccent, ""), "[]");
        check(!SurfaceLocalAssets.themeSignature(tmBeforeReset).equals(SurfaceLocalAssets.themeSignature(tmAfterReset)),
            "themeSignature changes when accent is reset to default so parked/open surfaces re-sync");
        String loaderSrc = readRepoFile("android/java/ha/chi/mia/ui/web/SurfaceAssetLoader.java");
        check(loaderSrc.contains("return mergeUiJsonWithAccent(saved, accent);")
                && loaderSrc.contains("boot.put(\"nativeAccent\", nativeAccent);"),
            "SurfaceAssetLoader.readUiJsonWithAccent delegates to mergeUiJsonWithAccent and buildBootScript exports nativeAccent");

        // 3c. normalizeNativeAccentPref + isThemeSignaturePref + SurfaceBridgeRouter onThemePrefStored invalidation
        check("".equals(SurfaceAssetLoader.normalizeNativeAccentPref("")),
            "normalizeNativeAccentPref preserves explicit empty string for default reset");
        check("#d23a2f".equals(SurfaceAssetLoader.normalizeNativeAccentPref("#D23A2F")),
            "normalizeNativeAccentPref normalizes uppercase hex to lowercase");
        check(SurfaceAssetLoader.normalizeNativeAccentPref(null) == null
                && SurfaceAssetLoader.normalizeNativeAccentPref("bad-hex") == null,
            "normalizeNativeAccentPref returns null for unset or malformed accent");

        check(SurfaceLocalAssets.isThemeSignaturePref("cc.ui")
                && SurfaceLocalAssets.isThemeSignaturePref("ccapp.ufonts")
                && SurfaceLocalAssets.isThemeSignaturePref("ccapp.theme")
                && SurfaceLocalAssets.isThemeSignaturePref("ccapp.uifont")
                && SurfaceLocalAssets.isThemeSignaturePref("ccapp.readfont")
                && SurfaceLocalAssets.isThemeSignaturePref("ccapp.fs"),
            "isThemeSignaturePref matches all theme-signature localStorage keys");
        check(!SurfaceLocalAssets.isThemeSignaturePref("cc.profile")
                && !SurfaceLocalAssets.isThemeSignaturePref("cc.qbWarn")
                && !SurfaceLocalAssets.isThemeSignaturePref("")
                && !SurfaceLocalAssets.isThemeSignaturePref(null),
            "isThemeSignaturePref excludes non-theme prefs");

        Map<String, Object> routerBacking = new LinkedHashMap<>();
        int[] sigInvalidations = { 0 };
        NativeWebSurfacePane.Host noopHost = (NativeWebSurfacePane.Host) Proxy.newProxyInstance(
            NativeWebSurfacePane.Host.class.getClassLoader(),
            new Class<?>[] { NativeWebSurfacePane.Host.class },
            (p, m, a) -> m.getReturnType() == boolean.class ? Boolean.FALSE : null
        );
        SurfaceBridgeRouter sigRouter = SurfaceBridgeRouter.createForTest(noopHost, fakeSharedPrefs(routerBacking), m -> {});
        sigRouter.setOnThemePrefStored(() -> sigInvalidations[0]++);
        sigRouter.dispatchForTest("{\"t\":\"pref_set\",\"k\":\"cc.qbWarn\",\"v\":\"1\"}");
        check(sigInvalidations[0] == 0, "non-theme pref_set does not invalidate lastThemeSig");
        sigRouter.dispatchForTest("{\"t\":\"pref_set\",\"k\":\"cc.ui\",\"v\":\"{\\\"gcPaper\\\":80}\"}");
        check(sigInvalidations[0] == 1, "cc.ui pref_set (e.g. gcPaper change) invalidates lastThemeSig");
        sigRouter.dispatchForTest("{\"t\":\"pref_set\",\"k\":\"ccapp.ufonts\",\"v\":\"[]\"}");
        check(sigInvalidations[0] == 2, "ccapp.ufonts pref_set invalidates lastThemeSig");

        // 4. Wiring contracts for warm standby, early handshake, prewarm, and trimMemory eviction
        String paneSrc = readRepoFile("android/java/ha/chi/mia/ui/web/NativeWebSurfacePane.java");
        String slotSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSurfaceSlot.java");
        String coordSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSurfaceCoordinator.java");
        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        String mainSrc = readRepoFile("android/java/ha/chi/mia/MainActivity.java");
        String routerSrc = readRepoFile("android/java/ha/chi/mia/ui/web/SurfaceBridgeRouter.java");
        String themeDlgSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java");
        String uiSyncSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeUiSyncHelper.java");
        check(paneSrc.contains("enterStandby()") && paneSrc.contains("resumeFromStandby(")
                && paneSrc.contains("READY_PING_PATH") && paneSrc.contains("shouldAttachPortNow(")
                && paneSrc.contains("parseReadyPingSeq(") && paneSrc.contains("needsLanguageReload()")
                && paneSrc.contains("setOnThemePrefStored(() -> lastThemeSig = \"\")"),
            "NativeWebSurfacePane wires warm standby, seq-tagged early port handshake, lang reload, and lastThemeSig invalidation");
        check(themeDlgSrc.contains("NativeUiSyncHelper.syncAccentAsync(act, hex)")
                && uiSyncSrc.contains("SurfaceAssetLoader.mergeUiJsonWithAccent(body, accentPref)"),
            "NativeThemeDialog and NativeUiSyncHelper keep accent synced with surfacePrefs and /api/ui");
        int visIdx = slotSrc.indexOf("container.setVisibility(View.VISIBLE);");
        int resumeIdx = slotSrc.indexOf("pane.resumeFromStandby(");
        check(slotSrc.contains("SurfaceCachePolicy.STANDBY_IDLE_MS") && slotSrc.contains("enterStandby()")
                && visIdx > 0 && resumeIdx > visIdx,
            "NativeSurfaceSlot sets container VISIBLE before resumeFromStandby and manages idle TTL eviction");
        check(coordSrc.contains("shouldEvictStandbyOnTrim(level)") && coordSrc.contains("evictStandbyPanes()")
                && coordSrc.contains("needsLanguageReload()"),
            "NativeSurfaceCoordinator evicts standby panes on memory pressure and handles language change on resume");
        check(shellSrc.contains("SurfaceAssetLoader.prewarmAsync(act)")
                && shellSrc.contains("SurfaceAssetLoader.clearCache()")
                && shellSrc.contains("surfaces.onTrimMemory(level)")
                && mainSrc.contains("p0Shell.onTrimMemory(level)"),
            "NativeWorkspaceShell and MainActivity wire asset prewarm, cache clear, and trimMemory standby eviction");
        check(routerSrc.contains("case \"ctrl_ready\" -> markReady.run();")
                && routerSrc.contains("syncUserFontMutation(act, path, reqBody, r.body())"),
            "SurfaceBridgeRouter marks ready on ctrl_ready and syncs local font cache on /api/fonts upload/delete");
    }

    private static android.content.SharedPreferences fakeSharedPrefs(Map<String, Object> backing) {
        return (android.content.SharedPreferences) Proxy.newProxyInstance(
            android.content.SharedPreferences.class.getClassLoader(),
            new Class<?>[] { android.content.SharedPreferences.class },
            (proxy, method, args) -> {
                String name = method.getName();
                if ("getString".equals(name)) {
                    Object v = backing.get(args[0]);
                    return v instanceof String s ? s : (String) args[1];
                }
                if ("getAll".equals(name)) return new LinkedHashMap<>(backing);
                if ("contains".equals(name)) return backing.containsKey(args[0]);
                if ("edit".equals(name)) return fakeEditor(backing);
                Class<?> rt = method.getReturnType();
                return rt == boolean.class ? Boolean.FALSE : null;
            }
        );
    }

    private static android.content.SharedPreferences.Editor fakeEditor(Map<String, Object> backing) {
        Map<String, Object> staged = new LinkedHashMap<>(backing);
        return (android.content.SharedPreferences.Editor) Proxy.newProxyInstance(
            android.content.SharedPreferences.Editor.class.getClassLoader(),
            new Class<?>[] { android.content.SharedPreferences.Editor.class },
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "putString" -> {
                        if (args[1] == null) staged.remove(args[0]);
                        else staged.put((String) args[0], args[1]);
                        return proxy;
                    }
                    case "remove" -> { staged.remove(args[0]); return proxy; }
                    case "clear" -> { staged.clear(); return proxy; }
                    case "commit", "apply" -> { backing.clear(); backing.putAll(staged); return Boolean.TRUE; }
                    default -> { return proxy; }
                }
            }
        );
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
}
