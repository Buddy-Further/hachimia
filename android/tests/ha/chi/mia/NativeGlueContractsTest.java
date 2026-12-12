package ha.chi.mia;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.composer.ComposerPermStripView;
import ha.chi.mia.ui.composer.ComposerPillBar;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.LiveStatusCodec;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PathTarget;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.UiPrefsCodec;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;
import ha.chi.mia.ui.net.WorkspaceFileClient;
import ha.chi.mia.ui.shell.NativeChatChrome;
import ha.chi.mia.ui.shell.NativeChatView;
import ha.chi.mia.ui.shell.NativeImageLoader;
import ha.chi.mia.ui.shell.NativePathRouteHelper;
import ha.chi.mia.ui.shell.NativeSaveAsHelper;
import ha.chi.mia.ui.shell.NativeSessionMetaSync;
import ha.chi.mia.ui.shell.NativeSettingsEntry;
import ha.chi.mia.ui.shell.NativeSurfaceCoordinator;
import ha.chi.mia.ui.shell.NativeWorkspaceTools;
import ha.chi.mia.ui.shell.PathSaveAsStore;
import ha.chi.mia.ui.shell.QuotaPopoverHelper;
import ha.chi.mia.ui.shell.WorkspaceColumns;
import ha.chi.mia.ui.shell.WorkspaceGeometry;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.theme.UiPrefsStore;
import ha.chi.mia.ui.web.BrowserPreviewController;
import ha.chi.mia.ui.web.BrowserPreviewProxy;
import ha.chi.mia.ui.web.BrowserWebViewHelper;
import ha.chi.mia.ui.web.DocumentToolPanel;
import ha.chi.mia.ui.web.TerminalPane;
import ha.chi.mia.ui.widgets.FormControlsKit;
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
        testUsageSegmentedBarCompactContracts();
        testPopupImeAndSettingsRootContracts();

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

    private static void testSurfacePrefAllowlistAndQbWarnedContract() {
        for (String key : List.of("cc.enterKey", "cc.motion", "cc.qbWarn", "cc.qbWarned", "cc_lay_fold")) {
            check(UiPrefsCodec.isAllowedPrefKey(key),
                "UiPrefsCodec allows pref key: " + key);
        }
        check("".equals(UiPrefsStore.getString(null, "cc.qbWarned", "")),
            "UiPrefsStore.getString(null, \"cc.qbWarned\", \"\") safely returns empty string");
        UiPrefsStore.putString(null, "cc.qbWarned", "{\"5h:14:15\":80}");
        passed++;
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
        check("notes#1.md".equals(NativeSaveAsHelper.resolveFileName("/sdcard/notes#1.md", null, null)),
            "local path with literal # preserves full filename");
        check("a?b.txt".equals(NativeSaveAsHelper.resolveFileName("/sdcard/a?b.txt", null, null)),
            "local path with literal ? preserves full filename");
        check("report.pdf".equals(NativeSaveAsHelper.resolveFileName("https://example.com/dl/report.pdf?sig=1#p2", null, null)),
            "https URL strips query and fragment");
        check("notes.md".equals(NativeSaveAsHelper.resolveFileName("file:///sdcard/notes.md#L10-L20", null, null)),
            "file:// URL strips fragment");
        check("file".equals(NativeSaveAsHelper.resolveFileName("/api/file?path=%2Fsdcard%2Fa.txt&download=1", null, null)),
            "/api/ URL strips query string");
        check("custom.txt".equals(NativeSaveAsHelper.resolveFileName("/sdcard/a#b.txt", "custom.txt", null)),
            "explicit name overrides source basename");
        check("export.png".equals(NativeSaveAsHelper.resolveFileName("data:image/png;base64,AA", null, "image/png")),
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
            check(UiPrefsCodec.isAllowedPrefKey(vk), "UiPrefsCodec allows viewer pref: " + vk);
        }

        String toolsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceTools.java");
        check(toolsSrc.contains("NativeRightToolAdapters.wrapViewerPanel(")
                && toolsSrc.contains("current.openInViewer(path, line)")
                && toolsSrc.contains("case TEXT_OR_CODE -> { return openFileViewer(target.path(), target.line()); }"),
            "NativeWorkspaceTools routes TEXT_OR_CODE into native right-side WorkspaceViewerPanel");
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
        check(opsSrc.contains("bg.setCornerRadius(theme.dpF(12f))"),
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
            drafts = UiPrefsCodec.mergeDraftUpdate(
                drafts,
                "cc.draft:/w/f" + i + ".txt",
                "{\"at\":" + (1000L + i) + ",\"text\":\"body-" + i + "\"}",
                16
            );
        }
        check(drafts.size() == 16 && !drafts.containsKey("cc.draft:/w/f1.txt")
                && drafts.containsKey("cc.draft:/w/f17.txt"),
            "#4 mergeDraftUpdate enforces bounded max 16 drafts and evicts oldest");
        drafts = UiPrefsCodec.mergeDraftUpdate(drafts, "cc.draft:/w/f17.txt", null, 16);
        check(!drafts.containsKey("cc.draft:/w/f17.txt") && drafts.size() == 15,
            "#4 mergeDraftUpdate removes cleared draft key");

        check(NativeWorkspaceTools.requiresDirtyConfirm(true, true, true),
            "#4 NativeWorkspaceTools requires dirty confirmation when switching away from dirty viewer");
        check(!NativeWorkspaceTools.requiresDirtyConfirm(true, false, true),
            "#4 non-viewer tool panel does not trigger viewer dirty confirmation");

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

        // Drawer account label fallback when ProvidersData is null or empty
        check("antigravity".equals(ha.chi.mia.ui.shell.NativeWorkspaceController.resolveDrawerAccountLabel(null, "antigravity", false)),
            "drawer account label falls back to snapshot provider when accountProviders is null");
        check("antigravity".equals(ha.chi.mia.ui.shell.NativeWorkspaceController.resolveDrawerAccountLabel(
                ha.chi.mia.ui.model.SettingsProviderModels.ProvidersData.EMPTY, "antigravity", false)),
            "drawer account label falls back to snapshot provider when accountProviders has empty activeId");
        ha.chi.mia.ui.model.SettingsProviderModels.ProvidersData loadedPv =
            ha.chi.mia.ui.model.SettingsProviderModels.parseProviders(
                "{\"active\":\"antigravity\",\"providers\":[{\"id\":\"antigravity\",\"label\":\"谷歌订阅\",\"labelEn\":\"Google sign-in\"}]}");
        check("谷歌订阅".equals(ha.chi.mia.ui.shell.NativeWorkspaceController.resolveDrawerAccountLabel(loadedPv, "other", false)),
            "drawer account label resolves localized zh provider label");
        check("Google sign-in".equals(ha.chi.mia.ui.shell.NativeWorkspaceController.resolveDrawerAccountLabel(loadedPv, "other", true)),
            "drawer account label resolves localized en provider label");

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
        check("/ws/surf.txt ".equals(NativeSaveAsHelper.normalizeSourcePath("/ws/surf.txt ")),
            "#24+#5 NativeSaveAsHelper.normalizeSourcePath preserves trailing space");
        PathSaveAsStore.Resolution procKillLost = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_OK, true, "", "", "");
        check(procKillLost.outcome() == PathSaveAsStore.Outcome.STATE_LOST,
            "#24 empty state on RESULT_OK with URI reports STATE_LOST (never silent swallow)");
        PathSaveAsStore.Resolution cancelled = PathSaveAsStore.resolveOnActivityResult(
            android.app.Activity.RESULT_CANCELED, false, "", "", "");
        check(cancelled.outcome() == PathSaveAsStore.Outcome.CANCELLED,
            "#24 RESULT_CANCELED resolves CANCELLED");

        // Virtual origin preview sandbox, M-2 approval, proxy rewrite, WebRTC freeze stub & BrowserWebViewHelper security
        testVirtualOriginPreviewSandboxContracts();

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

        // RT-B02: deleteIfEmpty only deletes size==0; tryBegin guard; writeOnSuccess no pre-truncation
        check(!NativeSaveAsHelper.deleteIfEmpty(null, null), "RT-B02 null resolver/uri never deletes");
        AtomicInteger deleteCalls = new AtomicInteger();
        check(!NativeSaveAsHelper.deleteIfEmptyCore(() -> 1024L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 0,
            "RT-B02 non-empty file (size=1024) never deleted");
        check(!NativeSaveAsHelper.deleteIfEmptyCore(() -> -1L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 0,
            "RT-B02 unknown/null size (-1) never deleted");
        check(!NativeSaveAsHelper.deleteIfEmptyCore(() -> { throw new LinkageError("stub"); },
                () -> { deleteCalls.incrementAndGet(); return true; }) && deleteCalls.get() == 0,
            "RT-B02 LinkageError/query failure safely returns false without deleting");
        check(NativeSaveAsHelper.deleteIfEmptyCore(() -> 0L, () -> { deleteCalls.incrementAndGet(); return true; })
                && deleteCalls.get() == 1,
            "RT-B02 verified empty file (size==0) is deleted");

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

        // RT-B05: Tr pre-init lock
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

        // RT-B08: oversized draft eviction via UiPrefsCodec
        String overJson = "{\"at\":2,\"text\":\"" + "\\\"".repeat(1024 * 1024) + "\"}";
        Map<String, String> mergedEvict = UiPrefsCodec.mergeDraftUpdate(
            Map.of("cc.draft:/w/big.json", "{\"at\":1,\"text\":\"old-v1\"}"),
            "cc.draft:/w/big.json", overJson, 16);
        check(!mergedEvict.containsKey("cc.draft:/w/big.json"),
            "RT-B08 mergeDraftUpdate evicts stale v1 when new draft exceeds 1.5 MiB JSON cap");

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
        check(NativeSaveAsHelper.cleanupFailedDestinationCore(true, () -> 28L, () -> { partialDel.incrementAndGet(); return true; })
                && partialDel.get() == 1,
            "R2B-10 cleanupFailedDestinationCore deletes brand-new file with partial bytes when startedEmpty=true");
        AtomicInteger existingDel = new AtomicInteger();
        check(!NativeSaveAsHelper.cleanupFailedDestinationCore(false, () -> 1024L, () -> { existingDel.incrementAndGet(); return true; })
                && existingDel.get() == 0,
            "R2B-10 cleanupFailedDestinationCore preserves non-empty existing file when startedEmpty=false");
        AtomicInteger emptyExistingDel = new AtomicInteger();
        check(NativeSaveAsHelper.cleanupFailedDestinationCore(false, () -> 0L, () -> { emptyExistingDel.incrementAndGet(); return true; })
                && emptyExistingDel.get() == 1,
            "R2B-10 cleanupFailedDestinationCore deletes 0-byte file when startedEmpty=false");
        check(NativeSaveAsHelper.querySize(null, null) == -1L,
            "R2B-10 querySize(null, null) returns -1L safely");
    }

    private static void testRealDeviceRt3Regressions() throws IOException {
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
        // Accent reset contract: explicit "" removes stale accent from cc.ui while null leaves saved cc.ui intact
        String savedWithAccent = "{\"accent\":\"#4285f4\",\"extImg\":true,\"navPins\":[\"sessions\"]}";
        Map<String, Object> clearedUi = MiniJson.asObj(MiniJson.parse(
            UiPrefsCodec.mergeUiJsonWithAccent(savedWithAccent, "")));
        check(!clearedUi.containsKey("accent") && MiniJson.bool(clearedUi, "extImg", false),
            "mergeUiJsonWithAccent removes stale accent on explicit empty string while preserving sibling keys");
        Map<String, Object> preservedUi = MiniJson.asObj(MiniJson.parse(
            UiPrefsCodec.mergeUiJsonWithAccent(savedWithAccent, null)));
        check("#4285f4".equals(MiniJson.str(preservedUi, "accent", ""))
                && MiniJson.bool(preservedUi, "extImg", false),
            "mergeUiJsonWithAccent keeps saved accent unchanged when KEY_ACCENT is null (never set)");
        Map<String, Object> updatedUi = MiniJson.asObj(MiniJson.parse(
            UiPrefsCodec.mergeUiJsonWithAccent(savedWithAccent, "#D23A2F")));
        check("#d23a2f".equals(MiniJson.str(updatedUi, "accent", ""))
                && MiniJson.bool(updatedUi, "extImg", false),
            "mergeUiJsonWithAccent normalizes valid hex accent to lowercase");
        Map<String, Object> invalidAccentUi = MiniJson.asObj(MiniJson.parse(
            UiPrefsCodec.mergeUiJsonWithAccent(savedWithAccent, "not-a-color")));
        check("#4285f4".equals(MiniJson.str(invalidAccentUi, "accent", "")),
            "mergeUiJsonWithAccent ignores non-empty malformed accent without wiping saved accent");
        Map<String, Object> malformedSavedUi = MiniJson.asObj(MiniJson.parse(
            UiPrefsCodec.mergeUiJsonWithAccent("not-json", "")));
        check(malformedSavedUi.isEmpty(),
            "mergeUiJsonWithAccent falls back to empty object on malformed saved cc.ui");

        // Wiring contracts for native accent sync, native coordinator hosts, and trimMemory eviction
        String coordSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSurfaceCoordinator.java");
        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        String mainSrc = readRepoFile("android/java/ha/chi/mia/MainActivity.java");
        String themeDlgSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java");
        String uiSyncSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeUiSyncHelper.java");
        check(themeDlgSrc.contains("NativeUiSyncHelper.syncAccentAsync(act, hex)")
                && uiSyncSrc.contains("UiPrefsCodec.mergeUiJsonWithAccent(body, accentPref)"),
            "NativeThemeDialog and NativeUiSyncHelper keep accent synced with UiPrefsCodec and /api/ui");
        check(coordSrc.contains("shouldEvictStandbyOnTrim(level)") && coordSrc.contains("evictStandbyPanes()")
                && coordSrc.contains("NativeSettingsOverlay") && coordSrc.contains("NativeCenterPageHost"),
            "NativeSurfaceCoordinator evicts standby panes on memory pressure and hosts native center pages + settings overlay");
        check(shellSrc.contains("surfaces.onTrimMemory(level)")
                && mainSrc.contains("p0Shell.onTrimMemory(level)"),
            "NativeWorkspaceShell and MainActivity wire trimMemory standby eviction");
    }

    private static void testUsageSegmentedBarCompactContracts() throws IOException {
        String formSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/FormControlsKit.java");
        int segStart = formSrc.indexOf("public static final class SegmentedBar");
        int segEnd = formSrc.indexOf("public static final class SettingRow", segStart);
        check(segStart > 0 && segEnd > segStart,
            "FormControlsKit defines SegmentedBar before SettingRow");
        String segBody = formSrc.substring(segStart, segEnd);
        check(!segBody.contains("setClipChildren(false)"),
            "FormControlsKit.SegmentedBar does not disable HorizontalScrollView clipChildren");
        check(segBody.contains("public void setCompact(boolean compact)")
                && segBody.contains("compact ?"),
            "FormControlsKit.SegmentedBar supports compact mode via setCompact(boolean)");
        try {
            check(FormControlsKit.SegmentedBar.class.getMethod("setCompact", boolean.class) != null,
                "FormControlsKit.SegmentedBar exposes public setCompact(boolean)");
        } catch (NoSuchMethodException e) {
            throw new AssertionError("FormControlsKit.SegmentedBar missing public setCompact(boolean)", e);
        }

        String usageSrc = readRepoFile("android/java/ha/chi/mia/ui/pages/UsagePageView.java");
        check(usageSrc.contains("quotaGroupSeg.setCompact(true)"),
            "UsagePageView enables compact mode on quotaGroupSeg");
    }

    private static void testPopupImeAndSettingsRootContracts() throws IOException {
        String quotaSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/QuotaPopoverHelper.java");
        check(quotaSrc.contains("pop.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);"),
            "QuotaPopoverHelper sets INPUT_METHOD_NOT_NEEDED to prevent IME bounce while typing");

        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        check(shellSrc.contains("composerView.clearIdleFocus();")
                && shellSrc.contains("drawerView.setChromeActions(this::toggleDrawer, () -> surfaces.openSettings(\"\", false, false));"),
            "NativeWorkspaceShell clears composer idle focus in hideKeyboard and opens top-level settings from drawer chrome");

        String popSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPopups.java");
        String modelSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerModelSheet.java");
        check(popSrc.contains("PopupWindow.INPUT_METHOD_NOT_NEEDED")
                && popSrc.contains("ComposerAttachMenuHelper.dismissImeAndRunWhenSettled("),
            "ComposerPopups uses INPUT_METHOD_NOT_NEEDED and dismissImeAndRunWhenSettled");
        check(modelSrc.contains("PopupWindow.INPUT_METHOD_NEEDED")
                && modelSrc.contains("ComposerAttachMenuHelper.dismissImeAndRunWhenSettled("),
            "ComposerModelSheet preserves INPUT_METHOD_NEEDED while gating open on dismissImeAndRunWhenSettled");

        check(ha.chi.mia.ui.settings.NativeSettingsOverlay.resolveInitialCategory("", false, "general") == null
                && "general".equals(ha.chi.mia.ui.settings.NativeSettingsOverlay.resolveInitialCategory("", true, null))
                && "provider".equals(ha.chi.mia.ui.settings.NativeSettingsOverlay.resolveInitialCategory("provider", false, "general")),
            "NativeSettingsOverlay.resolveInitialCategory resolves phone root, wide default, and deep links");
    }

    private static void testVirtualOriginPreviewSandboxContracts() throws IOException {
        java.net.URI grant = java.net.URI.create("http://localhost:18888/0123456789abcdef01234567/index.html");
        try (BrowserPreviewProxy proxy1 = new BrowserPreviewProxy(grant);
             BrowserPreviewProxy proxy2 = new BrowserPreviewProxy(grant)) {
            check(proxy1.virtualHost().endsWith(BrowserPreviewProxy.PREVIEW_HOST_SUFFIX)
                    && !proxy1.virtualHost().equals(proxy2.virtualHost()),
                "P0-2 each preview instance allocates a unique random *.preview.hachimia.invalid origin");
            check(("https://" + proxy1.virtualHost() + "/index.html").equals(proxy1.virtualPageUrl().toASCIIString()),
                "P0-2 virtualPageUrl strips /<cap> from WebView-visible URL");
            check(proxy1.matchesUrl(proxy1.virtualPageUrl().toASCIIString())
                    && !proxy1.matchesUrl(proxy2.virtualPageUrl().toASCIIString())
                    && !proxy1.matchesUrl("http://" + proxy1.virtualHost() + "/index.html"),
                "P0-2 matchesUrl strictly isolates per-instance HTTPS virtual origin");
            check(proxy1.isRawUpstreamUrl("http://localhost:18888/0123456789abcdef01234567/index.html")
                    && proxy1.isRawUpstreamUrl("http://127.0.0.1:18888/a.js")
                    && !proxy1.isRawUpstreamUrl("http://localhost:19999/a.js"),
                "P0-2 identifies raw loopback preview port so online pages cannot bypass virtual origin");

            String vBase = proxy1.virtualOrigin().toASCIIString();
            check("http://127.0.0.1:18888/0123456789abcdef01234567/index.html"
                    .equals(proxy1.rewriteToUpstream(vBase + "/index.html")),
                "P0-2 rewrites main page to loopback with /<cap> prefix");
            check("http://127.0.0.1:18888/0123456789abcdef01234567/assets/cover%20photo.png?v=2"
                    .equals(proxy1.rewriteToUpstream(vBase + "/assets/cover%20photo.png?v=2#frag")),
                "P0-2 rewrites asset path preserving %20 and query while stripping fragment");
            check(proxy1.rewriteToUpstream("https://evil.example/index.html") == null
                    && proxy1.rewriteToUpstream("https://user@" + proxy1.virtualHost() + "/index.html") == null
                    && proxy1.rewriteToUpstream("https://" + proxy1.virtualHost() + ":8443/index.html") == null,
                "P0-2 rejects foreign host, userinfo, and non-443 port in upstream rewrite");
            check(BrowserPreviewProxy.isCspReportPath(vBase + "/__cc/csp/0123456789abcdef01234567",
                    proxy1.virtualHost(), proxy1.cap())
                    && !BrowserPreviewProxy.isCspReportPath(vBase + "/__cc/csp/wrong", proxy1.virtualHost(), proxy1.cap()),
                "P0-2 recognizes exact /__cc/csp/<cap> report path for 204 short-circuit");

            // Content-Type mime/charset split (null charset preserves GBK & binary)
            String[] ctUtf8 = BrowserPreviewProxy.parseContentType("text/html; charset=utf-8");
            check("text/html".equals(ctUtf8[0]) && "utf-8".equals(ctUtf8[1]),
                "P0-2 parseContentType extracts mime and explicit charset");
            String[] ctNoCharset = BrowserPreviewProxy.parseContentType("text/html");
            check("text/html".equals(ctNoCharset[0]) && ctNoCharset[1] == null,
                "P0-2 parseContentType returns null charset when absent (preserves GBK/binary)");
            String[] ctQuoted = BrowserPreviewProxy.parseContentType("text/javascript; charset=\"UTF-8\"");
            check("text/javascript".equals(ctQuoted[0]) && "UTF-8".equals(ctQuoted[1]),
                "P0-2 parseContentType unquotes charset");
            check("Partial Content".equals(BrowserPreviewProxy.nonEmptyReason(206, ""))
                    && "No Content".equals(BrowserPreviewProxy.nonEmptyReason(204, null))
                    && "Custom".equals(BrowserPreviewProxy.nonEmptyReason(200, " Custom ")),
                "P0-2 nonEmptyReason guarantees non-empty HTTP reason phrase");

            // Cookie/Set-Cookie stripping
            Map<String, List<String>> rawHdrs = new LinkedHashMap<>();
            rawHdrs.put(null, List.of("HTTP/1.1 200 OK"));
            rawHdrs.put("Set-Cookie", List.of("sid=evil; Path=/"));
            rawHdrs.put("Cookie", List.of("a=b"));
            rawHdrs.put("Content-Range", List.of("bytes 0-9/100"));
            rawHdrs.put("Cache-Control", List.of("no-store"));
            Map<String, String> filtered = BrowserPreviewProxy.filterResponseHeaders(rawHdrs);
            check(!filtered.containsKey("Set-Cookie") && !filtered.containsKey("Cookie")
                    && "bytes 0-9/100".equals(filtered.get("Content-Range"))
                    && "no-store".equals(filtered.get("Cache-Control")),
                "P0-2 strips Cookie/Set-Cookie while keeping Range and Cache-Control headers");

            // P0-3 offline WebRTC freeze stub ISO-8859-1 byte-lossless injection (UTF-8 + raw GBK)
            byte[] gbkPrefix = "<!doctype html><html><head><meta charset=\"gbk\"></head><body>".getBytes(StandardCharsets.ISO_8859_1);
            byte[] gbkBody = new byte[] { (byte) 0xC4, (byte) 0xE3, (byte) 0xBA, (byte) 0xC3 }; // GBK "你好"
            byte[] gbkSuffix = "</body></html>".getBytes(StandardCharsets.ISO_8859_1);
            ByteArrayOutputStream gbkStream = new ByteArrayOutputStream();
            gbkStream.write(gbkPrefix); gbkStream.write(gbkBody); gbkStream.write(gbkSuffix);
            byte[] patched = BrowserPreviewProxy.injectOfflineWebRtcStub(gbkStream.toByteArray());
            String patchedLatin1 = new String(patched, StandardCharsets.ISO_8859_1);
            int headIdx = patchedLatin1.indexOf("<head>");
            int metaIdx = patchedLatin1.indexOf("<meta charset=\"gbk\">");
            int stubIdx = patchedLatin1.indexOf("RTCPeerConnection");
            check(stubIdx > headIdx && stubIdx < metaIdx
                    && patchedLatin1.contains("webkitRTCPeerConnection")
                    && patchedLatin1.contains("mozRTCPeerConnection")
                    && patchedLatin1.contains("SecurityError")
                    && patchedLatin1.contains("Object.defineProperty"),
                "P0-3 injects non-writable WebRTC freeze stub at very start of <head>");
            int bodyIdx = patchedLatin1.indexOf("<body>") + "<body>".length();
            check(patched[bodyIdx] == (byte) 0xC4 && patched[bodyIdx + 1] == (byte) 0xE3
                    && patched[bodyIdx + 2] == (byte) 0xBA && patched[bodyIdx + 3] == (byte) 0xC3,
                "P0-3 ISO-8859-1 stub injection preserves raw GBK bytes losslessly");

            // Blink CSP console blocked-host extraction
            check("cdn.jsdelivr.net".equals(BrowserPreviewProxy.extractCspBlockedHost(
                    "Refused to load the script 'https://cdn.jsdelivr.net/npm/x.js' because it violates the following Content Security Policy directive: \"default-src 'self'\"."))
                    && "ws.evil.test".equals(BrowserPreviewProxy.extractCspBlockedHost(
                    "Refused to connect to 'wss://ws.evil.test:8443/sock' because it violates Content Security Policy"))
                    && "".equals(BrowserPreviewProxy.extractCspBlockedHost("normal console log 'https://ok.test'")),
                "P0-2 extracts blocked external host from Blink CSP console warnings");

            // M-2 page approval bound strictly to virtualPageUrl origin + resourcePath
            check(BrowserPreviewController.isApprovedVirtualPage(true, proxy1.virtualPageUrl(), vBase + "/index.html")
                    && BrowserPreviewController.isApprovedVirtualPage(true, proxy1.virtualPageUrl(), vBase + "/index.html?x=1#top")
                    && !BrowserPreviewController.isApprovedVirtualPage(true, proxy1.virtualPageUrl(), vBase + "/sibling.html")
                    && !BrowserPreviewController.isApprovedVirtualPage(false, proxy1.virtualPageUrl(), vBase + "/index.html")
                    && !BrowserPreviewController.isApprovedVirtualPage(true, proxy1.virtualPageUrl(), proxy2.virtualPageUrl().toASCIIString())
                    && !BrowserPreviewController.isApprovedVirtualPage(true, proxy1.virtualPageUrl(), grant.toASCIIString()),
                "M-2 isApprovedVirtualPage grants net strictly to approved virtual origin + page path");

            // BrowserWebViewHelper security interception & helpers
            check(BrowserWebViewHelper.isPreviewOriginUrl(vBase + "/app.js", proxy1.virtualPageUrl())
                    && BrowserWebViewHelper.isPreviewOriginUrl("blob:https://x/1", proxy1.virtualPageUrl())
                    && !BrowserWebViewHelper.isPreviewOriginUrl("http://localhost/index.html", proxy1.virtualPageUrl())
                    && !BrowserWebViewHelper.isPreviewOriginUrl("http://127.0.0.1/index.html", proxy1.virtualPageUrl())
                    && !BrowserWebViewHelper.isPreviewOriginUrl(proxy2.virtualPageUrl().toASCIIString(), proxy1.virtualPageUrl()),
                "BrowserWebViewHelper.isPreviewOriginUrl rejects localhost/127.0.0.1 and foreign virtual origins");
            check(ha.chi.mia.ui.model.ToolBrowserPolicy.isBlockedInternalUrl("https://" + proxy1.virtualHost() + "/x", 9793)
                    && ha.chi.mia.ui.model.ToolBrowserPolicy.isBlockedInternalUrl("http://127.0.0.2:9793/", 9793)
                    && ha.chi.mia.ui.model.ToolBrowserPolicy.isBlockedInternalUrl("http://127.0.0.1:9793/api/sessions", 9793)
                    && ha.chi.mia.ui.model.ToolBrowserPolicy.isBlockedInternalUrl("file:///sdcard/a.html", 9793)
                    && !ha.chi.mia.ui.model.ToolBrowserPolicy.isBlockedInternalUrl("https://example.com/page", 9793),
                "ToolBrowserPolicy blocks *.hachimia.invalid, 127.0.0.2, gateway port, and file://");
            check("example.com:8443/admin/panel".equals(BrowserWebViewHelper.formatExternalWebTarget("https://example.com:8443/admin/panel?tok=1"))
                    && "example.com".equals(BrowserWebViewHelper.formatExternalWebTarget("https://example.com/")),
                "P2-3 formatExternalWebTarget displays host[:port] and truncated path");
            Map<String, Object> pickOff = BrowserWebViewHelper.parsePickedEvalResult("\"{\\\"cc\\\":\\\"pickoff\\\"}\"");
            check(pickOff != null && "pickoff".equals(MiniJson.str(pickOff, "cc", ""))
                    && BrowserWebViewHelper.pickPollScript().contains("__ccPickOff"),
                "P2-4 pickPollScript and parsePickedEvalResult surface Esc pickoff immediately");
        }

        // P2-1 FileChooser extension -> MIME normalization
        Map<String, String> mimeMap = Map.of("png", "image/png", "jpg", "image/jpeg", "pdf", "application/pdf");
        String[] normalized = MainActivity.normalizeAcceptMimeTypes(new String[] { ".png,.JPG", "image/*", ".pdf" }, mimeMap::get);
        check(java.util.Arrays.equals(new String[] { "image/png", "image/jpeg", "image/*", "application/pdf" }, normalized),
            "P2-1 normalizeAcceptMimeTypes maps extensions to valid MIME list");
        check(MainActivity.normalizeAcceptMimeTypes(new String[] { ".png", "*/*" }, mimeMap::get).length == 0
                && MainActivity.normalizeAcceptMimeTypes(new String[] { ".unknownext" }, mimeMap::get).length == 0,
            "P2-1 wildcard or unknown extension falls back cleanly to unfiltered */*");

        // Wiring contracts across ToolWebPane, BrowserToolPanel, BrowserWebViewHelper, BrowserPaneChrome, ToolPanel & Shell
        String workerSrc = readRepoFile("android/java/ha/chi/mia/ui/web/ToolWebPane.java");
        String panelSrc = readRepoFile("android/java/ha/chi/mia/ui/web/BrowserToolPanel.java");
        String helperSrc = readRepoFile("android/java/ha/chi/mia/ui/web/BrowserWebViewHelper.java");
        String chromeSrc = readRepoFile("android/java/ha/chi/mia/ui/web/BrowserPaneChrome.java");
        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        check(workerSrc.contains("registerPreviewWorker(") && workerSrc.contains("unregisterPreviewWorker(")
                && workerSrc.contains("hasActiveOfflinePreview()"),
            "P0-2 ToolWebPane registers preview virtual host workers and blocks external workers when offline preview is active");
        check(panelSrc.contains("setBlockNetworkLoads(!allowNet)") && panelSrc.contains("mainFrameError")
                && panelSrc.contains("public void setHostActive(boolean active)")
                && panelSrc.contains("UiToast.show("),
            "BrowserToolPanel enforces setBlockNetworkLoads, mainFrameError guard, hostActive pause, and preview download toast");
        check(helperSrc.contains("setDomStorageEnabled(!localPreview)") && helperSrc.contains("LOAD_NO_CACHE")
                && helperSrc.contains("setBackgroundColor(Color.WHITE)")
                && helperSrc.contains("onPermissionRequest(") && helperSrc.contains("onGeolocationPermissionsShowPrompt(")
                && helperSrc.contains("onConsoleMessage("),
            "BrowserWebViewHelper isolates local preview storage/cache, keeps white canvas, denies media/geo permissions, and hooks CSP console");
        check(chromeSrc.contains("lastCommittedUrl") && shellSrc.contains("tp.setHostActive("),
            "P2-2/P1-3 BrowserPaneChrome restores committed URL on blur and NativeWorkspaceShell propagates hostActive");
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
