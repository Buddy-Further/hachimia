package ha.chi.mia;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.composer.ComposerPillBar;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.net.WorkspaceFileClient;
import ha.chi.mia.ui.shell.NativeChatView;
import ha.chi.mia.ui.shell.NativeImageLoader;
import ha.chi.mia.ui.shell.QuotaPopoverHelper;
import ha.chi.mia.ui.shell.WorkspaceColumns;
import ha.chi.mia.ui.shell.WorkspaceGeometry;
import ha.chi.mia.ui.theme.UiMotion;
import ha.chi.mia.ui.web.NativeWebSurfacePane;
import ha.chi.mia.ui.web.SurfaceSaveAsHelper;
import ha.chi.mia.ui.web.TerminalPane;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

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
