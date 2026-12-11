package ha.chi.mia;

import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.net.TerminalSseReader;
import ha.chi.mia.ui.shell.NativeContextBarView;
import ha.chi.mia.ui.shell.OverlayDrawerSwipeHelper;
import ha.chi.mia.ui.shell.ShellLayoutHelper;
import ha.chi.mia.ui.shell.WorkspaceGeometry;
import ha.chi.mia.ui.shell.WorkspaceGeometry.Span;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M2 黑盒验收单测（纯 JVM + android.jar 存根安全，零 View 实例构造）：
 * 覆盖 ShellLayoutHelper 响应式尺寸与 FoldState、A3 小窗白屏源码契约、
 * ComposerCodec.parseLoginQuota（used 百分比非百倍缩放 + groups 解析）与 NativeContextBarView 联合文案。
 */
public final class A3LayoutAndContextQuotaTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testShellLayoutHelperSizing();
        testWorkspaceColumns();
        testWorkspaceTerminal();
        testTerminalStreamFrames();
        testFoldStatePersistence();
        testA3SourceContracts();
        testB1B4C6A1SourceContracts();
        testLoginQuotaUsedNo100xScalingAndGroups();
        testContextBarCombinedText();

        System.out.println("PASS A3LayoutAndContextQuotaTest (" + passed + " assertions)");
    }

    private static void testShellLayoutHelperSizing() {
        float density = 2.5f;
        int minWidePx = Math.round(840f * density); // 2100px
        int w1200 = Math.round(1200f * density);    // 3000px
        int w419 = Math.round(419.2f * density);    // 1048px

        // Sequence: 1200dp -> 0px -> 419dp
        check(ShellLayoutHelper.isWideWindowPx(w1200, minWidePx), "1200dp is wide");
        check(!ShellLayoutHelper.isWideWindowPx(0, minWidePx), "0px is not wide");
        check(!ShellLayoutHelper.isWideWindowPx(w419, minWidePx), "419dp is not wide");
        check(ShellLayoutHelper.isWideWindowPx(minWidePx, minWidePx), "exact 840dp breakpoint is wide");

        int cap286 = Math.round(286f * density); // 715px
        check(ShellLayoutHelper.drawerWidthPx(w1200, density, cap286) == cap286, "1200dp drawer uses 286dp cap");
        check(ShellLayoutHelper.drawerWidthPx(w419, density, cap286) == cap286, "419dp overlay drawer fits with 56dp margin");
        check(ShellLayoutHelper.drawerWidthPx(700, density, cap286) == 600, "280dp container clamps overlay to 240dp floor");
        check(ShellLayoutHelper.drawerWidthPx(500, density, cap286) == 500, "200dp container never overflows containerW");

        // Draggable phone / narrow overlay drawer sizing & persistence helpers
        check(ShellLayoutHelper.parseOverlayDrawerDp(null) == 286, "null overlay pref falls back to 286dp");
        check(ShellLayoutHelper.parseOverlayDrawerDp("  ") == 286, "blank overlay pref falls back to 286dp");
        check(ShellLayoutHelper.parseOverlayDrawerDp("bad") == 286, "corrupt overlay pref falls back to 286dp");
        check(ShellLayoutHelper.parseOverlayDrawerDp("120") == 200, "overlay pref clamps below 200dp floor");
        check(ShellLayoutHelper.parseOverlayDrawerDp("640") == 560, "overlay pref clamps above 560dp cap");
        check(ShellLayoutHelper.parseOverlayDrawerDp("315") == 315, "valid overlay pref is preserved");

        float phoneDensity = 3.5f;
        int w361 = Math.round(361f * phoneDensity); // 1264px (narrow portrait phone)
        int dp286Phone = Math.round(286f * phoneDensity);
        int dp200Phone = Math.round(200f * phoneDensity);
        int dp315Phone = Math.round(315f * phoneDensity);
        int dp321Phone = w361 - Math.round(40f * phoneDensity);
        check(ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, dp286Phone) == dp286Phone,
            "361dp phone overlay drawer keeps 286dp default");
        check(ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, dp200Phone) == dp200Phone,
            "361dp phone overlay drawer can shrink to 200dp");
        check(ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, -50) == dp200Phone
                && ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, 0) == dp200Phone,
            "dragging past zero clamps cleanly to 200dp floor without jumping back to default");
        check(ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, dp315Phone) == dp315Phone,
            "361dp phone overlay drawer can widen smoothly to 315dp");
        check(ShellLayoutHelper.overlayDrawerWidthPx(w361, phoneDensity, Math.round(400f * phoneDensity)) == dp321Phone,
            "361dp phone overlay drawer reserves 40dp scrim margin on max widen");
        check(ShellLayoutHelper.overlayDrawerWidthPx(Math.round(768f * density), density, Math.round(620f * density))
                == Math.round(560f * density),
            "768dp portrait tablet overlay drawer caps at 560dp");
        check(ShellLayoutHelper.overlayDrawerWidthPx(Math.round(280f * density), density, cap286)
                == Math.round(240f * density),
            "280dp split window leaves 40dp scrim margin");
        check(ShellLayoutHelper.overlayDrawerWidthPx(Math.round(220f * density), density, cap286)
                == Math.round(200f * density),
            "220dp tiny window holds 200dp floor");
        check(ShellLayoutHelper.overlayDrawerWidthPx(Math.round(180f * density), density, cap286)
                == Math.round(180f * density)
                && ShellLayoutHelper.overlayDrawerWidthPx(Math.round(180f * density), density, -10)
                == Math.round(180f * density),
            "180dp ultra-tiny window never overflows containerW");
        check(ShellLayoutHelper.overlayDrawerWidthPx(0, density, Math.round(150f * density))
                == Math.round(200f * density),
            "zero-width phase still clamps to [200dp, 560dp]");
        int hit56 = Math.round(16f * phoneDensity);
        check(ShellLayoutHelper.overlayPanelWidthPx(w361, dp286Phone, hit56) == dp286Phone + hit56 / 2,
            "overlay panel adds half splitter hit width so drag handle centers on drawer edge");
        check(ShellLayoutHelper.overlayPanelWidthPx(450, 450, 40) == 450,
            "overlay panel width never overflows containerW");
        check(ShellLayoutHelper.canResizeOverlayDrawer(w361, phoneDensity)
                && !ShellLayoutHelper.canResizeOverlayDrawer(Math.round(240f * density), density)
                && !ShellLayoutHelper.canResizeOverlayDrawer(Math.round(180f * density), density)
                && !ShellLayoutHelper.canResizeOverlayDrawer(0, density),
            "overlay resize handle only activates when container exceeds 200dp + 40dp scrim margin");

        // Horizontal swipe-to-open/close gesture math (pure JVM parity with legacy Web 19-boot.js)
        check(OverlayDrawerSwipeHelper.isSupportedPointerTool(android.view.MotionEvent.TOOL_TYPE_FINGER)
                && OverlayDrawerSwipeHelper.isSupportedPointerTool(android.view.MotionEvent.TOOL_TYPE_UNKNOWN)
                && !OverlayDrawerSwipeHelper.isSupportedPointerTool(android.view.MotionEvent.TOOL_TYPE_MOUSE)
                && !OverlayDrawerSwipeHelper.isSupportedPointerTool(android.view.MotionEvent.TOOL_TYPE_STYLUS),
            "drawer swipe excludes mouse and stylus so drag text selection stays intact");
        check(OverlayDrawerSwipeHelper.inSystemHorizontalEdge(12f, 1080, 64, 64, true, true)
                && OverlayDrawerSwipeHelper.inSystemHorizontalEdge(1050f, 1080, 64, 64, true, true)
                && !OverlayDrawerSwipeHelper.inSystemHorizontalEdge(300f, 1080, 64, 64, true, true)
                && !OverlayDrawerSwipeHelper.inSystemHorizontalEdge(12f, 1080, 64, 64, false, true)
                && !OverlayDrawerSwipeHelper.inSystemHorizontalEdge(12f, 1080, 0, 0, true, true),
            "drawer swipe yields Android 10+ horizontal system back edge zones");
        check(OverlayDrawerSwipeHelper.decideSwipeLock(7f, 6f, 8f) == 0, "inside 8px slop stays undecided");
        check(OverlayDrawerSwipeHelper.decideSwipeLock(8f, 0f, 8f) == 1, "horizontal swipe locks at 8px slop");
        check(OverlayDrawerSwipeHelper.decideSwipeLock(12f, 10f, 8f) == 1, "45-deg diagonal thumb swipe locks");
        check(OverlayDrawerSwipeHelper.decideSwipeLock(6f, 9f, 8f) == -1, "vertical scroll rejects drawer swipe");
        check(OverlayDrawerSwipeHelper.decideSwipeLock(-10f, 2f, 8f) == -1, "opposite horizontal swipe rejects");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeProgressPx(108f, 8f, 1000) - 100f) < 0.01f,
            "swipe progress deducts slop cleanly");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeProgressPx(58f, 8f, 250f, 1000) - 300f) < 0.01f,
            "mid-animation swipe continues seamlessly from baseProgressPx");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeProgressPx(2000f, 8f, 1000) - 1000f) < 0.01f,
            "swipe progress clamps at drawerWidthPx");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeTranslationX(true, 0f, 1000, false) + 1000f) < 0.01f
                && Math.abs(OverlayDrawerSwipeHelper.swipeTranslationX(true, 1000f, 1000, false)) < 0.01f,
            "LTR swipe-open tracks from -w to 0");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeTranslationX(true, 0f, 1000, true) - 1000f) < 0.01f
                && Math.abs(OverlayDrawerSwipeHelper.swipeTranslationX(false, 250f, 1000, true) - 250f) < 0.01f,
            "RTL swipe mirrors translation cleanly");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeTranslationX(false, 300f, 1000, false) + 300f) < 0.01f,
            "LTR swipe-close pushes drawer left by progress");
        check(Math.abs(OverlayDrawerSwipeHelper.swipeScrimAlpha(true, 250f, 1000) - 0.25f) < 0.01f
                && Math.abs(OverlayDrawerSwipeHelper.swipeScrimAlpha(false, 250f, 1000) - 0.75f) < 0.01f,
            "swipe scrim alpha tracks open 0->1 and close 1->0");
        check(!OverlayDrawerSwipeHelper.shouldSettleOpen(true, 150f, 1000, 0.1f, phoneDensity),
            "short slow open drag snaps back shut");
        check(OverlayDrawerSwipeHelper.shouldSettleOpen(true, 220f, 1000, 0f, phoneDensity),
            "open drag past 1/5 width opens drawer");
        check(OverlayDrawerSwipeHelper.shouldSettleOpen(true, 40f, 1000, 1.2f, phoneDensity),
            "gentle open flick (>0.30 dp/ms) opens drawer");
        check(!OverlayDrawerSwipeHelper.shouldSettleOpen(true, 450f, 1000, -1.2f, phoneDensity),
            "reverse flick shuts drawer even after crossing 1/5 open distance");
        check(OverlayDrawerSwipeHelper.shouldSettleOpen(false, 150f, 1000, 0.1f, phoneDensity),
            "short slow close drag snaps back open");
        check(!OverlayDrawerSwipeHelper.shouldSettleOpen(false, 220f, 1000, 0f, phoneDensity),
            "close drag past 1/5 width shuts drawer");
        check(!OverlayDrawerSwipeHelper.shouldSettleOpen(false, 40f, 1000, 1.2f, phoneDensity),
            "gentle close flick shuts drawer");
        check(OverlayDrawerSwipeHelper.shouldSettleOpen(false, 450f, 1000, -1.2f, phoneDensity),
            "reverse flick keeps drawer open even after crossing 1/5 close distance");

        int colCap = Math.round(860f * density); // 2150px
        int basePad = Math.round(12f * density); // 30px
        int pad1200 = ShellLayoutHelper.horizontalReadingPadPx(w1200, colCap, basePad);
        int padZero = ShellLayoutHelper.horizontalReadingPadPx(0, colCap, basePad);
        int pad419 = ShellLayoutHelper.horizontalReadingPadPx(w419, colCap, basePad);
        check(pad1200 == basePad + (w1200 - colCap) / 2 && pad1200 > basePad,
            "1200dp reading pad centers 860dp column");
        check(padZero == basePad && padZero >= basePad, "0px reading pad preserves >= basePad");
        check(pad419 == basePad && pad419 >= basePad, "419dp reading pad preserves >= basePad");

        int minEdit = Math.round(48f * density); // 120px
        check(ShellLayoutHelper.clampInputMinWidthPx(0, minEdit) == minEdit, "0px pill clamps input minWidth to non-zero");
        check(ShellLayoutHelper.clampInputMinWidthPx(-10, minEdit) == minEdit, "negative pill clamps input minWidth to non-zero");
        check(ShellLayoutHelper.clampInputMinWidthPx(80, minEdit) == 80, "narrow 80px pill clamps safely to 80px");
        check(ShellLayoutHelper.clampInputMinWidthPx(w419, minEdit) == minEdit, "419dp pill uses 48dp minEdit");
    }

    private static void testWorkspaceColumns() {
        var limits = new WorkspaceGeometry.Limits(840, 1000, 1, 240, 560, 340, 280, 680);
        var wide = WorkspaceGeometry.plan(1363, List.of(), limits, true, null, 286, 340, false);
        check(wide.drawer().width() == 286 && wide.files().width() == 340
            && wide.chat().width() == 735 && wide.dragDrawer() && wide.dragFiles(), "wide tablet starts in three draggable columns");
        var left = WorkspaceGeometry.plan(1100, List.of(), limits, true, null, 560, 500, false);
        var right = WorkspaceGeometry.plan(1100, List.of(), limits, true, null, 400, 680, true);
        check(left.drawer().width() == 478 && left.files().width() == 280 && left.chat().width() == 340,
            "start splitter reserves both other pane minima");
        check(right.files().width() == 518 && right.drawer().width() == 240 && right.chat().width() == 340,
            "end splitter can take width back from the start pane, without crushing chat");
        var portrait = WorkspaceGeometry.plan(908, List.of(), limits, true, null, 286, 340, false);
        check(portrait.drawerDocked() && !portrait.filesDocked(), "portrait returns to the ordinary two columns by default");
        var narrow = WorkspaceGeometry.plan(390, List.of(), limits, true, true, 286, 340, false);
        check(!narrow.canDockDrawer() && narrow.filesOverlay() && narrow.files().equals(narrow.chat()),
            "narrow files cover exactly the chat without reducing its measured width");
        var empty = WorkspaceGeometry.plan(0, List.of(), limits, true, null, 286, 340, false);
        check(empty.chat().width() == 0 && !empty.drawerDocked() && !empty.filesDocked(), "zero-width phase cannot produce visible panes");
        var mid = WorkspaceGeometry.plan(900, List.of(), limits, true, true, 286, 340, false);
        check(!mid.canDockDrawer() && mid.filesDocked() && mid.dragFiles() && mid.chat().width() >= 340,
            "mid-sized window keeps chat usable and temporarily undocks the drawer");
        Span crease = WorkspaceGeometry.crease(485, 505, 990, 4, false);
        var book = WorkspaceGeometry.plan(990, List.of(crease), limits, true, true, 286, 340, false);
        check(book.chat().equals(new Span(0, 485)) && book.files().equals(new Span(505, 990))
            && !book.drawerDocked() && !book.dragFiles(), "single hinge is kept out of content and touch targets");
        var before = WorkspaceGeometry.plan(990, List.of(crease), limits, true, null, 286, 340, false);
        check(before.drawer().end() == 485 && before.chat().start() == 505 && !before.filesDocked(),
            "closing files restores the drawer on the other leaf");
        List<Span> hinges = List.of(new Span(430, 445), new Span(930, 951));
        var triFold = WorkspaceGeometry.plan(1400, hinges, limits, true, null, 286, 340, true);
        check(triFold.drawer().end() == 430 && triFold.chat().equals(new Span(445, 930)) && triFold.files().start() == 951
            && !triFold.dragDrawer() && !triFold.dragFiles(), "tri-fold leaves place all panes without floating splitters on hinges");
        var closedFiles = WorkspaceGeometry.plan(1400, hinges, limits, true, false, 286, 340, true);
        check(!closedFiles.filesDocked() && closedFiles.chat().equals(triFold.chat()),
            "closing files on a tri-fold keeps the chat on the middle leaf");
        Span reverse = WorkspaceGeometry.crease(400, 412, 940, 4, true);
        check(reverse.equals(new Span(528, 540)) && reverse.physicalStart(940, true) == 400,
            "RTL maps real fold coordinates without double-mirroring");
        check(WorkspaceGeometry.crease(450, 450, 900, 4, false).equals(new Span(448, 452)),
            "zero-width crease still receives an inert gap");
        check(WorkspaceGeometry.crease(-8, 10, 900, 4, false).equals(new Span(0, 10)),
            "window crossing only the edge of a hinge still reserves it");
        check(WorkspaceGeometry.tallestSegment(700, List.of(new Span(400, 420))).equals(new Span(0, 400)),
            "horizontal fold leaves controls on one usable segment");
        check(WorkspaceGeometry.tallestSegment(700, List.of(new Span(320, 340))).equals(new Span(340, 700)),
            "larger lower segment can host the workspace");
    }

    private static void testWorkspaceTerminal() {
        var limits = new WorkspaceGeometry.Limits(840, 1000, 1, 240, 560, 340, 280, 680);
        var wide = WorkspaceGeometry.withTerminal(1363, List.of(), limits, true, null, 286, 340, true, 0);
        check(wide.drawer().equals(new Span(0, 286)) && wide.chat().equals(new Span(287, 825))
                && wide.terminal().equals(new Span(826, 1363)) && wide.dragDrawer() && wide.dragTerminal(),
            "a tablet shows all three panes and shares the space after the drawer nearly equally");
        check(wide.terminalDocked() && !wide.terminalOverlay() && wide.files().width() == 0 && wide.filesOpen(),
            "terminal takes the end slot without closing the automatically opened files pane");
        var dragged = WorkspaceGeometry.withTerminal(1100, List.of(), limits, true, false, 286, 680, true, 900);
        check(dragged.terminal().width() == 472 && dragged.chat().width() == 340 && dragged.drawer().width() == 286
                && !dragged.filesOpen(), "a terminal drag preserves the other pane minima and an explicitly closed files pane");
        var smaller = WorkspaceGeometry.withTerminal(900, List.of(), limits, true, null, 286, 340, false, 0);
        check(!smaller.drawerDocked() && !smaller.canDockDrawer() && smaller.terminalDocked() && smaller.dragEnd()
                && smaller.chat().width() >= 340 && !smaller.filesOpen(), "a two-column window keeps chat interactive and the drawer available as an overlay");
        var narrow = WorkspaceGeometry.withTerminal(620, List.of(), limits, true, true, 286, 340, false, 0);
        check(narrow.chat().equals(new Span(0, 620)) && narrow.terminal().equals(narrow.chat())
                && narrow.terminalOverlay() && !narrow.terminalDocked() && !narrow.dragEnd() && narrow.filesOpen(),
            "a narrow terminal is deliberately modal and still preserves the requested files pane");
        Span bookHinge = new Span(485, 505);
        var book = WorkspaceGeometry.withTerminal(990, List.of(bookHinge), limits, true, true, 286, 340, true, 0);
        check(book.chat().equals(new Span(0, 485)) && book.terminal().equals(new Span(505, 990))
                && !book.dragEnd() && !book.terminalOverlay() && !book.drawerDocked(),
            "book mode docks the terminal on the second leaf without a draggable hinge");
        var rtlBook = WorkspaceGeometry.withTerminal(990, List.of(WorkspaceGeometry.crease(485, 505, 990, 4, true)),
            limits, true, true, 286, 340, true, 0);
        check(rtlBook.terminal().physicalStart(990, true) == 0 && rtlBook.chat().physicalStart(990, true) == 505,
            "book mode mirrors panes without crossing the hinge in RTL");
        List<Span> hinges = List.of(new Span(430, 445), new Span(930, 951));
        var three = WorkspaceGeometry.withTerminal(1400, hinges, limits, true, null, 286, 340, false, 0);
        var restored = WorkspaceGeometry.plan(1400, hinges, limits, true, null, 286, 340, false);
        check(three.drawer().equals(restored.drawer()) && three.chat().equals(restored.chat())
                && three.terminal().equals(restored.files()) && three.filesOpen() && !three.dragEnd(),
            "closing the terminal on a tri-fold restores the same file leaf");
        var shortLeaf = WorkspaceGeometry.withTerminal(710, List.of(new Span(200, 220)), limits, true, true, 286, 340, false, 0);
        check(shortLeaf.terminalOverlay() && shortLeaf.terminal().equals(new Span(220, 710))
                && !shortLeaf.dragDrawer() && !shortLeaf.dragEnd(), "an insufficient fold uses one unbroken leaf for the modal terminal");
    }

    private static void testTerminalStreamFrames() throws IOException {
        String replay = "{\"data\":\"提示🧪\",\"total\":4}";
        byte[] prompt = ("\ufeff: keepalive\r\n\r\nevent: replay\r\ndata: " + replay + "\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8);
        InputStream heldOpen = new InputStream() {
            int i;
            @Override public int read() {
                if (i == prompt.length) throw new AssertionError("SSE tried to read past a complete replay");
                return prompt[i++] & 0xff;
            }
            @Override public int read(byte[] b, int off, int len) {
                // Give the reader one byte at a time, including the middle of CJK and emoji.
                if (len == 0) return 0;
                b[off] = (byte) read();
                return 1;
            }
            @Override public int available() { return i < prompt.length ? 1 : 0; }
        };
        TerminalSseReader.read(heldOpen, (event, json) -> {
            check(event.equals("replay") && replay.equals(json), "first replay is delivered in UTF-8 while the connection stays open");
            return false;
        });

        String tail = "event: unknown\ndata: ignore\n\nevent: o\ndata: \"live\"\n\n"
            + "event: exit\rdata: {\rdata: \"code\":0}\r\revent: o\ndata: \"unterminated\"\n";
        var frames = new java.util.ArrayList<String>();
        TerminalSseReader.read(new ByteArrayInputStream(tail.getBytes(StandardCharsets.UTF_8)), (event, json) -> {
            frames.add(event + ":" + json);
            return true;
        });
        check(frames.equals(List.of("o:\"live\"", "exit:{\n\"code\":0}")),
            "terminal parser recognizes CR/LF and joined data, ignoring unknown and partial frames");
        String maximum = "event: replay\ndata: {\"data\":\"" + "\\u001b".repeat(256 * 1024)
            + "\",\"total\":262144}\n\n";
        TerminalSseReader.read(new ByteArrayInputStream(maximum.getBytes(StandardCharsets.UTF_8)), (event, json) -> {
            check(event.equals("replay") && json.length() > 6 * 256 * 1024,
                "the full replay ring fits even with every character escaped");
            return false;
        });
        try {
            TerminalSseReader.read(new ByteArrayInputStream(("event: o\ndata: " + "x".repeat(2 * 1024 * 1024))
                .getBytes(StandardCharsets.UTF_8)), (event, json) -> { throw new AssertionError("oversize frame was forwarded"); });
            throw new AssertionError("oversize terminal data did not fail");
        } catch (IOException expected) {
            check(expected.getMessage().contains("limit"), "even an unterminated line has a bounded allocation");
        }
    }

    private static void testFoldStatePersistence() {
        ShellLayoutHelper.FoldState fs = new ShellLayoutHelper.FoldState();
        check(!fs.isToolStepExpanded("step1"), "tool step initially collapsed");
        fs.setToolStepExpanded("step1", true);
        check(fs.isToolStepExpanded("step1"), "tool step remembers expanded state");
        fs.setToolStepExpanded("step1", false);
        check(!fs.isToolStepExpanded("step1"), "tool step remembers collapsed state");

        fs.setToolStepExpanded("step2", true);
        check(fs.isAgentsStripExpanded("tg1"), "agents strip defaults to expanded (true)");
        check(!fs.isAgentsStripExpanded("tg1", false), "qiusuo light can default to collapsed");
        fs.setAgentsStripExpanded("tg1", true);
        check(fs.isAgentsStripExpanded("tg1", false), "the explicit toggle overrides the skin default");
        fs.setAgentsStripExpanded("tg1", false);
        fs.setCodeExpanded("code1", true);
        fs.saveCodeScrollX("code1", 240);
        check(!fs.isAgentsStripExpanded("tg1"), "agents strip remembers opt-out collapsed state");
        check(fs.isCodeExpanded("code1") && fs.getCodeScrollX("code1") == 240, "code fold & scrollX remembered");

        fs.clear();
        check(!fs.isToolStepExpanded("step2") && fs.isAgentsStripExpanded("tg1")
            && !fs.isCodeExpanded("code1") && fs.getCodeScrollX("code1") == 0,
            "FoldState.clear() resets all per-session fold & scroll state (agents strip back to true)");
    }

    private static void testA3SourceContracts() throws IOException {
        String shellSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java");
        String columnsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/WorkspaceColumns.java");
        check(shellSrc.contains("protected void onMeasure(") && columnsSrc.contains("protected void onMeasure(")
                && columnsSrc.contains("MeasureSpec.UNSPECIFIED"),
            "NativeWorkspaceShell delegates exact pane sizing to WorkspaceColumns, which handles unspecified size");
        check(shellSrc.contains("onConfigurationChanged(")
                && shellSrc.contains("onHostResume()")
                && shellSrc.contains("onHostConfigChanged()"),
            "NativeWorkspaceShell handles config changes and resume");
        check(shellSrc.contains("ShellLayoutHelper.applyDrawerBlur("),
            "NativeWorkspaceShell applies API 31+ drawer blur via ShellLayoutHelper");
        String helperSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/ShellLayoutHelper.java");
        check(helperSrc.contains("onNewSession()") && helperSrc.contains("onOpenCapabilities()")
                && helperSrc.contains("onOpenUsagePage()") && helperSrc.contains("onBrowseFiles()"),
            "ShellLayoutHelper.ComposerDelegateProxy forwards onNewSession, onOpenCapabilities, onOpenUsagePage and onBrowseFiles");

        // Verify onSizeChanged does NOT synchronously call syncDrawerPlacement() or removeView/addView
        Matcher sizeChangedM = Pattern.compile("onSizeChanged\\s*\\([^)]*\\)\\s*\\{([^}]*)\\}").matcher(shellSrc);
        check(sizeChangedM.find(), "NativeWorkspaceShell defines onSizeChanged");
        String sizeBody = sizeChangedM.group(1);
        check(!sizeBody.contains("syncDrawerPlacement") && !sizeBody.contains("removeView") && !sizeBody.contains("addView"),
            "NativeWorkspaceShell.onSizeChanged never reparents synchronously");

        // Verify onMeasure does NOT synchronously call syncDrawerPlacement(), uses 2.5dp blur & drawerWidthDp cap
        int omIdx = shellSrc.indexOf("protected void onMeasure(");
        int psIdx = shellSrc.indexOf("protected void onSizeChanged(");
        check(omIdx > 0 && psIdx > omIdx, "NativeWorkspaceShell defines onMeasure before onSizeChanged");
        String omSection = shellSrc.substring(omIdx, psIdx);
        check(!omSection.contains("syncDrawerPlacement") && !omSection.contains("dispatchSplitInsets(")
                && !omSection.contains(".setVisible(") && !omSection.contains(".addView(") && !omSection.contains(".removeView("),
            "pane measurement does not reparent the drawer or start file loads synchronously");
        check(shellSrc.contains("theme.dpF(2.5f)") && !shellSrc.contains("theme.dpF(8f)"),
            "NativeWorkspaceShell drawer blur uses subtle 2.5dp radius");
        check(shellSrc.contains("drawerHost.syncOverlayWidth(plan.chat().width())")
                && shellSrc.contains("drawerHost.destroy()")
                && shellSrc.contains("OverlayDrawerSwipeHelper.attach(")
                && shellSrc.contains("onInterceptTouchEvent(MotionEvent ev)"),
            "NativeWorkspaceShell delegates overlay drawer sizing, swipe open/close & cleanup");
        String drawerHostSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceDrawerHost.java");
        check(drawerHostSrc.contains("new WorkspaceSplitter(")
                && drawerHostSrc.contains("NativeTheme.t(\"调整会话栏宽度\")")
                && drawerHostSrc.contains("KEY_OVERLAY_DRAWER_W")
                && drawerHostSrc.contains("ShellLayoutHelper.overlayDrawerWidthPx(")
                && drawerHostSrc.contains("ShellLayoutHelper.overlayPanelWidthPx(")
                && drawerHostSrc.contains("ShellLayoutHelper.canResizeOverlayDrawer(")
                && drawerHostSrc.contains("ThemePrefs.DEFAULT_DRAWER_W_DP")
                && drawerHostSrc.contains("overlayDrawerRightRoundingDp()")
                && drawerHostSrc.contains("setClipToOutline(")
                && drawerHostSrc.contains("setVerticalInsetPx(")
                && drawerHostSrc.contains("beginSwipeOpen(")
                && drawerHostSrc.contains("beginSwipeClose(")
                && drawerHostSrc.contains("hitOverlaySplitter(")
                && drawerHostSrc.contains("stopAnimationsAndReset()")
                && drawerHostSrc.contains("cancelDrag()"),
            "NativeWorkspaceDrawerHost exposes rounded overlay frame, edge splitter, swipe hooks and drag cancellation");
        String swipeSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/OverlayDrawerSwipeHelper.java");
        check(swipeSrc.contains("VelocityTracker.obtain()")
                && swipeSrc.contains("velocityTracker.recycle()")
                && swipeSrc.contains("mapPointToDescendant(shellRoot, overlayTarget,")
                && swipeSrc.contains("hasEditOrWebAt(overlayTarget,")
                && swipeSrc.contains("canDescendantScrollHorizontally(activeRoot,")
                && swipeSrc.contains("cancelDragRevert()")
                && swipeSrc.contains("isSupportedPointerTool(")
                && swipeSrc.contains("inSystemHorizontalEdge("),
            "OverlayDrawerSwipeHelper scopes hit-testing to active layer, uses VelocityTracker, reverts on cancel and guards tool/edge gestures");

        String chatSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatView.java");
        check(chatSrc.contains("protected void onMeasure(")
                && chatSrc.contains("ShellLayoutHelper.horizontalReadingPadPx(")
                && chatSrc.contains("theme.dp(860)"),
            "NativeChatView computes reading padding pre-measure with theme.dp(860)");
        check(chatSrc.contains("if (fromMeasure || inMeasure || getWidth() <= 0) return;"),
            "NativeChatView.applySystemInsets skips width-0 / inMeasure setLayoutParams");
        check(!chatSrc.contains("onSizeChanged("),
            "NativeChatView removes synchronous onSizeChanged setPadding");
        check(chatSrc.contains("ShellLayoutHelper.FoldState")
                && chatSrc.contains("isToolStepExpanded(")
                && chatSrc.contains("isAgentsStripExpanded("),
            "NativeChatView wires FoldState into BlockHostCallbacks");

        String mainSrc = readRepoFile("android/java/ha/chi/mia/MainActivity.java");
        Matcher mwM = Pattern.compile("onMultiWindowModeChanged\\s*\\([^)]*\\)\\s*\\{([^}]*)\\}").matcher(mainSrc);
        check(mwM.find() && mwM.group(1).contains("p0Shell.onHostConfigChanged()"),
            "MainActivity.onMultiWindowModeChanged notifies p0Shell.onHostConfigChanged()");
    }

    private static void testB1B4C6A1SourceContracts() throws IOException {
        String chromeSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatChrome.java");
        check(chromeSrc.contains("theme.tokens.rules.usePlainTopbarBg()"),
            "NativeChatChrome delegates plain topbar border handling to SkinRules.usePlainTopbarBg()");
        check(chromeSrc.contains("Math.max(0, lastTopInset - theme.dp(6))")
                && chromeSrc.contains("topBar.setMinimumHeight(0)"),
            "NativeChatChrome uses --safe-tt (lastTopInset - 6dp) and removes minHeight bloat");
        check(chromeSrc.contains("theme.okColor"), "NativeChatChrome uses theme.okColor for running dot");
        check(chromeSrc.contains("theme.uiTypeface") && chromeSrc.contains("theme.uiBoldTypeface"),
            "NativeChatChrome uses uiTypeface/uiBoldTypeface");
        check(!chromeSrc.contains("bodyTypeface") && !chromeSrc.contains("bodyBoldTypeface"),
            "NativeChatChrome does not use reading bodyTypeface");

        String menuSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/ChatTopbarMenu.java");
        check(!menuSrc.contains("PopupWindow") && !menuSrc.contains("AlertDialog"),
            "ChatTopbarMenu renders inline topbar tool strip without modal/PopupWindow");
        check(menuSrc.contains("浏览文件") && menuSrc.contains("终端")
                && menuSrc.contains("浏览器") && menuSrc.contains("命令面板") && menuSrc.contains("新建会话")
                && menuSrc.contains("applyConfig("),
            "ChatTopbarMenu exposes the 5 production configurable topbar tool actions (files/term/web/palette/new)");
        check(menuSrc.contains("ThemeDialogHelper.applyLightShadow(")
                && menuSrc.contains("SkinVisuals.jumpBottomShadowColor(theme.dark)"),
            "JumpBottomHelper applies light shadow via SkinVisuals.jumpBottomShadowColor");

        String quotaPopSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/QuotaPopoverHelper.java");
        check(quotaPopSrc.contains("ThemeDialogHelper.preparePopupWindow(pop, ctx, bg, elevPx)")
                && quotaPopSrc.contains("ThemeDialogHelper.applyLightShadow(card, elevPx, SkinVisuals.cardShadowColor(rules, theme.dark))"),
            "QuotaPopoverHelper applies window elevation via preparePopupWindow and light card shadow");
        check(quotaPopSrc.contains("st.quota.stale()")
                && quotaPopSrc.contains("NativeTheme.f(\"已用 {0}%\", pct)")
                && quotaPopSrc.contains("订阅额度同步失败，当前显示旧缓存")
                && quotaPopSrc.contains("26_000L")
                && quotaPopSrc.contains("刷新中…"),
            "QuotaPopoverHelper displays stale warning, 已用 {0}%, 刷新中…, and 26s refresh guard");

        String syncSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSessionMetaSync.java");
        check(syncSrc.contains("chatView.refreshContextBar()"),
            "NativeSessionMetaSync triggers chatView.refreshContextBar() on async quota completion");
        check(syncSrc.contains("QUOTA_RETRY_DELAYS_MS") && syncSrc.contains("ComposerCodec.parseLoginQuota("),
            "NativeSessionMetaSync passes active model to parseLoginQuota and retries cold-start empty quota");
        check(syncSrc.contains("QUOTA_REFRESH_TIMEOUT_MS = 25_000")
                && syncSrc.contains("/api/login/status?refresh=quota")
                && syncSrc.contains("loginRes.ok() || !hadSubQuota"),
            "NativeSessionMetaSync uses 25s timeout, ?refresh=quota fast path, and refuses billing overwrite on failed login fetch");

        String devClientSrc = readRepoFile("android/java/ha/chi/mia/ui/net/DevBridgeClient.java");
        check(devClientSrc.contains("getJsonWithAutoRefresh(Context ctx, String path, int readTimeoutMs)")
                && devClientSrc.contains("SocketTimeoutException")
                && devClientSrc.contains("!firstAttempt.readTimeout()"),
            "DevBridgeClient exposes timeout overload and skips blind retry on SocketTimeoutException");

        check(SurfaceGatewayClient.shouldRetryOnIoFailure(true, new IOException("reset")),
            "SurfaceGatewayClient allows read-only retry on normal IOException disconnect");
        check(!SurfaceGatewayClient.shouldRetryOnIoFailure(true, new SocketTimeoutException("read timed out")),
            "SurfaceGatewayClient skips blind retry on SocketTimeoutException");
        check(!SurfaceGatewayClient.shouldRetryOnIoFailure(true, new InterruptedIOException("Surface closed")),
            "SurfaceGatewayClient skips retry on InterruptedIOException");
        check(!SurfaceGatewayClient.shouldRetryOnIoFailure(false, new IOException("reset")),
            "SurfaceGatewayClient never retries non-read-only writes");
        String surfClientSrc = readRepoFile("android/java/ha/chi/mia/ui/net/SurfaceGatewayClient.java");
        check(surfClientSrc.contains("shouldRetryOnIoFailure(readOnly, ioe)"),
            "SurfaceGatewayClient.connect guards retry paths via shouldRetryOnIoFailure");

        String coordSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeSurfaceCoordinator.java");
        String tailSrc = readRepoFile("android/assets/native-surface/surface-bridge-tail.js");
        check(coordSrc.contains("notifyQuotaUpdated()") && coordSrc.contains("notifyResume()")
                && tailSrc.contains("\"quota_updated\"") && tailSrc.contains("refreshQuota()"),
            "NativeSurfaceCoordinator forwards quota_updated & resume refresh signals into isolated surface WebView");

        String detailSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeDetailDialogs.java");
        check(!detailSrc.contains("bodyTypeface") && !detailSrc.contains("bodyBoldTypeface"),
            "NativeDetailDialogs uses uiTypeface/uiBoldTypeface instead of bodyTypeface");

        String themeDlgSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java");
        check(!themeDlgSrc.contains("bodyTypeface") && !themeDlgSrc.contains("bodyBoldTypeface"),
            "NativeThemeDialog uses uiTypeface/uiBoldTypeface instead of bodyTypeface");
    }

    private static void testLoginQuotaUsedNo100xScalingAndGroups() {
        // 1. CRITICAL UNIT RULE: Antigravity limits.fiveHour.used = 0.8 means 0.8%, NEVER 80%!
        ComposerModels.QuotaBrief agy = ComposerCodec.parseLoginQuota(
            "{\"loggedIn\":true,\"limits\":{\"source\":\"agy\","
                + "\"fiveHour\":{\"used\":0.8,\"remaining\":99.2},"
                + "\"sevenDay\":{\"used\":40.0,\"remaining\":60.0},"
                + "\"groups\":["
                + "  {\"key\":\"gemini\",\"shortName\":\"Gemini\",\"fiveHour\":{\"used\":28.0},\"sevenDay\":{\"used\":40.0}},"
                + "  {\"key\":\"3p\",\"shortName\":\"Claude/GPT\",\"fiveHour\":{\"used\":0.8},\"sevenDay\":{\"used\":5.0}}"
                + "]}}");
        check(agy.hasData(), "Antigravity quota hasData");
        check(Math.abs(agy.fiveHourPct() - 0.8) < 0.001, "fiveHour.used=0.8 stays 0.8% (not 80%)");
        check(Math.abs(agy.sevenDayPct() - 40.0) < 0.001, "sevenDay.used=40.0 stays 40.0%");
        check(!agy.warn(), "0.8% / 40% must not trigger >=80% warn");
        check(agy.detail().contains("Gemini") && agy.detail().contains("Claude/GPT"),
            "groups array details preserved for quota dialog");

        // 2. Groups-only payload (no top-level fiveHour/sevenDay) selects gemini primary, and 3p for claude/gpt models
        String multiGroupJson = "{\"loggedIn\":true,\"limits\":{\"groups\":["
            + "{\"key\":\"3p\",\"shortName\":\"Claude/GPT\",\"fiveHour\":{\"used\":0.8},\"sevenDay\":{\"used\":5.0}},"
            + "{\"key\":\"gemini\",\"shortName\":\"Gemini\",\"fiveHour\":{\"used\":28.0},\"sevenDay\":{\"used\":40.0}}"
            + "]}}";
        ComposerModels.QuotaBrief groupsOnly = ComposerCodec.parseLoginQuota(multiGroupJson);
        check(Math.abs(groupsOnly.fiveHourPct() - 28.0) < 0.001
                && Math.abs(groupsOnly.sevenDayPct() - 40.0) < 0.001,
            "groups-only selects gemini primary fiveHour=28%, sevenDay=40%");

        ComposerModels.QuotaBrief claude3p = ComposerCodec.parseLoginQuota(multiGroupJson, "claude-sonnet-4-6");
        check(Math.abs(claude3p.fiveHourPct() - 0.8) < 0.001
                && Math.abs(claude3p.sevenDayPct() - 5.0) < 0.001,
            "claude model selects 3p quota group (0.8% / 5%)");

        ComposerModels.QuotaBrief gpt3p = ComposerCodec.parseLoginQuota(multiGroupJson, "GPT-5.4");
        check(Math.abs(gpt3p.fiveHourPct() - 0.8) < 0.001
                && Math.abs(gpt3p.sevenDayPct() - 5.0) < 0.001,
            "gpt model selects 3p quota group case-insensitively");

        // 3. Legacy utilization <= 1.0 still scales to 0..100 and keeps "额度 84%"
        ComposerModels.QuotaBrief legacy = ComposerCodec.parseLoginQuota(
            "{\"loggedIn\":true,\"limits\":{\"5h\":{\"utilization\":0.84},\"7d\":{\"utilization\":0.32}}}");
        check(legacy.hasData() && legacy.warn() && "额度 84%".equals(legacy.shortLabel()),
            "legacy utilization=0.84 scales to 84% and keeps 额度 84%");
        check(Math.abs(legacy.fiveHourPct() - 84.0) < 0.001
                && Math.abs(legacy.sevenDayPct() - 32.0) < 0.001,
            "legacy 5h/7d mapped to fiveHourPct/sevenDayPct");

        // 4. 4-arg and 10-arg QuotaBrief constructor compatibility
        ComposerModels.QuotaBrief compat = new ComposerModels.QuotaBrief("额度 10%", "detail", 10.0, false);
        check(compat.hasData() && compat.fiveHourPct() < 0 && compat.sevenDayPct() < 0 && !compat.stale(),
            "4-arg QuotaBrief constructor preserves backward compatibility");
        ComposerModels.QuotaBrief compat10 = new ComposerModels.QuotaBrief(
            "额度 10%", "detail", 10.0, false, 5.0, 10.0, "acct", 123L, 7, List.of());
        check(compat10.hasData() && !compat10.stale() && compat10.staleReason().isEmpty(),
            "10-arg QuotaBrief constructor preserves backward compatibility");

        // 5. Full QuotaBrief metadata: accountLabel, updatedAtMs, credits, buckets with resetsAt
        ComposerModels.QuotaBrief rich = ComposerCodec.parseLoginQuota(
            "{\"loggedIn\":true,\"accountLabel\":\"Google Antigravity 订阅登录\","
                + "\"limits\":{\"at\":1700000123456,\"credits\":42,"
                + "\"groups\":["
                + "  {\"key\":\"gemini\",\"shortName\":\"Gemini\",\"fiveHour\":{\"used\":58.0,\"resetAt\":\"14:15\"},\"sevenDay\":{\"used\":49.0,\"resetAt\":\"12/10 08:00\"}},"
                + "  {\"key\":\"3p\",\"shortName\":\"Claude\",\"fiveHour\":{\"used\":12.0,\"resetsAt\":\"16:30\"},\"sevenDay\":{\"used\":5.0}}"
                + "]}}");
        check("Google Antigravity 订阅登录".equals(rich.accountLabel()), "QuotaBrief parses accountLabel");
        check(rich.updatedAtMs() == 1700000123456L, "QuotaBrief parses limits.at -> updatedAtMs");
        check(rich.credits() == 42, "QuotaBrief parses credits");
        check(rich.buckets().size() == 4, "QuotaBrief parses 4 QuotaBuckets: " + rich.buckets().size());
        check("14:15".equals(rich.buckets().get(0).resetAt()) && "16:30".equals(rich.buckets().get(2).resetAt()),
            "QuotaBrief preserves resetAt/resetsAt on buckets");
    }

    private static void testContextBarCombinedText() {
        ContextUsageState ctx = new ContextUsageState(31_000, 1_000_000, 400_000, false);
        ComposerModels.QuotaBrief quota = new ComposerModels.QuotaBrief("额度 40%", "d", 40.0, false, 28.0, 40.0);
        String combined = NativeContextBarView.formatCombinedBarText(ctx, quota);
        check("上下文 31k / 压缩线 400k · 8% · 5 小时已用 28% · 每周已用 40%".equals(combined),
            "combined #ctxbar text matches Web parity: " + combined);

        String quotaOnly = NativeContextBarView.formatCombinedBarText(ContextUsageState.EMPTY, quota);
        check("5 小时已用 28% · 每周已用 40%".equals(quotaOnly),
            "quota-only #ctxbar text renders 5h/7d: " + quotaOnly);

        ComposerModels.QuotaBrief staleQuota = new ComposerModels.QuotaBrief(
            "额度 10%", "d", 10.0, false, 5.0, 10.0, "acct", 100L, 0, List.of(), true, "eligibility");
        String staleBar = NativeContextBarView.formatCombinedBarText(ContextUsageState.EMPTY, staleQuota);
        check("5 小时已用 5% · 每周已用 10% · 缓存".equals(staleBar),
            "stale quota appends · 缓存 suffix: " + staleBar);
        check(NativeContextBarView.resolveQuotaWarnLevel(staleQuota) == 1,
            "stale quota elevates warn level to >= 1");
        ComposerModels.QuotaBrief hotStale = new ComposerModels.QuotaBrief(
            "额度 95%", "d", 95.0, true, 95.0, 10.0, "acct", 100L, 0, List.of(), true, "error");
        check(NativeContextBarView.resolveQuotaWarnLevel(hotStale) == 2,
            "hot stale quota keeps level 2");

        ContextUsageState unknownWin = new ContextUsageState(12_000, 0, 0, false);
        String ctxUnknown = NativeContextBarView.formatCombinedBarText(unknownWin, ComposerModels.QuotaBrief.EMPTY);
        check("上下文 12k · 容量未知".equals(ctxUnknown),
            "unknown-window #ctxbar text: " + ctxUnknown);

        // ContextUsageState compactLine-only & zeroZero invariants
        ContextUsageState compactOnly = new ContextUsageState(-1, 0, 400_000, false);
        check(compactOnly.hasDisplayData(), "compactLine > 0 returns hasDisplayData() == true even when contextTokens == -1");
        check(!compactOnly.hasBarData(), "compactLine-only keeps hasBarData() == false");
        String compactOnlyTxt = NativeContextBarView.formatCombinedBarText(compactOnly, quota);
        check("上下文 0 / 压缩线 400k · 0% · 5 小时已用 28% · 每周已用 40%".equals(compactOnlyTxt),
            "compactLine-only combined #ctxbar text matches Web 0 / 压缩线 400k · 0% + quota: " + compactOnlyTxt);
        ContextUsageState zeroZero = new ContextUsageState(0, 0, 0, false);
        check(!zeroZero.hasDisplayData() && !ContextUsageState.EMPTY.hasDisplayData(),
            "zeroZero and EMPTY stay hasDisplayData() == false");

        // Token rounding parity with Web fmtTok (>= 9950 -> integer k, < 9950 -> %.1fk)
        check("上下文 94k / 压缩线 168k · 56%".equals(
                NativeContextBarView.formatCombinedBarText(
                    new ContextUsageState(94_100, 200_000, 168_100, false), ComposerModels.QuotaBrief.EMPTY)),
            "formatCombinedBarText rounds 94_100 -> 94k and 168_100 -> 168k");
        check("上下文 9.9k · 容量未知".equals(
                NativeContextBarView.formatCombinedBarText(
                    new ContextUsageState(9_949, 0, 0, false), ComposerModels.QuotaBrief.EMPTY)),
            "formatCombinedBarText formats 9_949 -> 9.9k");
        check("上下文 10k · 容量未知".equals(
                NativeContextBarView.formatCombinedBarText(
                    new ContextUsageState(9_950, 0, 0, false), ComposerModels.QuotaBrief.EMPTY)),
            "formatCombinedBarText rounds 9_950 -> 10k");

        // Live streaming at/above compact line displays 轮末压缩 (matching Web 04-session-flow.js)
        ContextUsageState overLine = new ContextUsageState(502_000, 1_000_000, 400_000, false);
        String liveEol = NativeContextBarView.formatCombinedBarText(overLine, quota, true);
        check("上下文 502k / 压缩线 400k · 轮末压缩 · 5 小时已用 28% · 每周已用 40%".equals(liveEol),
            "liveStreaming >= compactLine renders 轮末压缩: " + liveEol);
        String idleOverLine = NativeContextBarView.formatCombinedBarText(overLine, quota, false);
        check("上下文 502k / 压缩线 400k · 100% · 5 小时已用 28% · 每周已用 40%".equals(idleOverLine),
            "idle >= compactLine renders 100%: " + idleOverLine);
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
