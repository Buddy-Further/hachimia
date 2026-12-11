package ha.chi.mia;

import ha.chi.mia.ui.chat.blocks.AgMarkBinder;
import ha.chi.mia.ui.chat.blocks.NoteBinder;
import ha.chi.mia.ui.chat.blocks.ToolGroupBinder;
import ha.chi.mia.ui.chat.blocks.UserClusterHelper;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.chat.core.ChatLiveFooterHelper;
import ha.chi.mia.ui.chat.core.ChatViewTypes;
import ha.chi.mia.ui.model.AgMarkBlock;
import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.NativeSessionPage;
import ha.chi.mia.ui.model.NoteBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.ToolStepRowBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.model.UserBubbleClusterBlock;
import ha.chi.mia.ui.model.UserImageGridBlock;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.widgets.ImageBlockView;
import ha.chi.mia.ui.widgets.LivenessDotsView;
import ha.chi.mia.ui.widgets.RichTextFormatter;
import ha.chi.mia.ui.widgets.ToolGroupHeadHelper;
import ha.chi.mia.ui.widgets.ToolStepBatchHelper;
import ha.chi.mia.ui.widgets.ToolStepContentFormatter;
import ha.chi.mia.ui.widgets.ToolStepViewHelper;
import ha.chi.mia.ui.widgets.UserImageGridHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * M3 黑盒验收单测（纯 JVM + android.jar 存根安全，零 View/Canvas/Dialog 构造）：
 * 覆盖 C1–C5、SPEC 1.9/1.10/1.11 与 H1 聊天消息流对齐项。
 */
public final class QiusuoChatBlocksTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static ParagraphBlock userPara(String id, String msgId, String text) {
        return new ParagraphBlock(id, msgId, "user", "body", 0, 0, "", false, text, List.of());
    }

    private static ParagraphBlock asstPara(String id, String msgId, String text) {
        return new ParagraphBlock(id, msgId, "assistant", "body", 0, 0, "", false, text, List.of());
    }

    private static ImageBlock img(String id, String msgId, String role, String path) {
        return new ImageBlock(id, msgId, role, path, "", "alt", 400, 300, false);
    }

    private static NoteBlock note(String id, String msgId, String role, String text) {
        return new NoteBlock(id, msgId, role, "", "info", text);
    }

    private static MsgFooterBlock footer(String id, String msgId, String role) {
        return new MsgFooterBlock(id, msgId, role, "", "", false);
    }

    public static void main(String[] args) throws Exception {
        testReorderUserAttachmentsBeforeText();
        testComputeUserBubbleGroupFlagsCompactImages();
        testChatLiveFooterBgTaskAndDur();
        testRichTextFormatterFiveArgKeyAndToolColor();
        testNoteBinderPureHelpersAndRecycleReset();
        testImageBlockViewThumbSizingAndBinderGuards();
        testToolGroupDecouplingAndFoldPersistence();
        testVirtualizedAgentCardPlacement();
        testWelcomeOnlyForNewConversation();
        testMsgHeaderPermCardLivenessSyncCodeBlockGuards();
        testQiusuoParityBlocksAndToolFolding();

        System.out.println("PASS QiusuoChatBlocksTest (" + passed + " assertions)");
    }

    @SuppressWarnings("unchecked")
    private static void testVirtualizedAgentCardPlacement() throws Exception {
        var projection = Class.forName("ha.chi.mia.ui.chat.core.ChatAdapterDiffHelper")
            .getDeclaredMethod("expandVirtualizedToolGroups", List.class, BlockHostCallbacks.class);
        projection.setAccessible(true);
        ToolEntry agent = new ToolEntry("agent", "tool", "invoke_subagent", "", "", "", "running");
        ToolEntry read = new ToolEntry("read", "tool", "read_file", "", "", "", "done");
        ToolEntry noId = new ToolEntry("", "thinking", "", "", "", "", "done");
        ToolGroupBlock group = new ToolGroupBlock("g", "m", "assistant", "", "", "running", false,
            List.of(agent, noId, read));
        UiBlock next = asstPara("m:p", "m", "Next message content");
        List<UiBlock> collapsed = List.of(group, next);
        check(projection.invoke(null, collapsed, null) == collapsed,
            "collapsed group retains its head and does not allocate any virtual rows");
        List<UiBlock> expanded = (List<UiBlock>) projection.invoke(null, List.of(group.withExpanded(true), next), null);
        check(expanded.size() == 5 && expanded.get(0).equals(group.withExpanded(true)) && expanded.get(4) == next,
            "expanded group commits its head and all step rows before the next block");
        check(expanded.subList(1, 3).stream().map(ToolStepRowBlock.class::cast)
                .allMatch(row -> row.trailingAgentToolIds().isEmpty())
                && expanded.get(3) instanceof ToolStepRowBlock last
                && last.last() && last.trailingAgentToolIds().equals(List.of("agent", "read")),
            "only the tail receives all tool IDs, even when the agent's tool was the first step");
        var single = new ToolGroupBlock("single", "m", "assistant", "", "", "done", true, List.of(agent));
        List<UiBlock> unwrapped = (List<UiBlock>) projection.invoke(null, List.of(single), null);
        check(unwrapped.size() == 1 && unwrapped.get(0).equals(single.withExpanded(false)),
            "single-tool unwrap leaves its agent card on the group instead of adding a virtual row");
        String viewSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeChatView.java");
        check(viewSrc.contains("step && !step.trailingAgentToolIds().isEmpty()"),
            "interactive refresh also invalidates the tail that owns the asynchronously updated agent card");
    }

    private static void testWelcomeOnlyForNewConversation() {
        ChatState blank = ChatState.initial(14, "", "新对话");
        NativeSessionPage empty = new NativeSessionPage("", "新对话", "", 1,
            List.of(), "0:0", false, 0L, "", Map.of());
        check(!blank.isBlankNewConversation(), "welcome waits for a ready, non-loading view");
        check(blank.withInitialPage(empty).isBlankNewConversation(), "ready new conversation shows welcome");
        check(!ChatState.initial(13, "history", "旧记录").withInitialPage(empty).isBlankNewConversation(),
            "an existing empty session keeps its ordinary empty-history message");
        NativeSessionPage first = new NativeSessionPage("", "新对话", "", 1,
            List.of(userPara("first", "m1", "hello")), "0:0", false, 0L, "", Map.of());
        check(!blank.withInitialPage(first).isBlankNewConversation(), "the first message dismisses the welcome view");
    }

    private static void testReorderUserAttachmentsBeforeText() {
        check(ChatViewTypes.reorderUserAttachmentsBeforeText(null) == null,
            "reorder handles null list");
        List<UiBlock> single = List.of(userPara("u1:0", "u1", "hi"));
        check(ChatViewTypes.reorderUserAttachmentsBeforeText(single).size() == 1,
            "reorder keeps single-item list unchanged");

        // User message with trailing ImageBlock + "📎 " NoteBlock + MsgFooterBlock
        MsgHeaderBlock uHead = new MsgHeaderBlock("u1:h", "u1", "user", "", "", false);
        ParagraphBlock uText1 = userPara("u1:0", "u1", "第一段");
        ParagraphBlock uText2 = userPara("u1:1", "u1", "第二段");
        ImageBlock uImg1 = img("u1:img1", "u1", "user", "/tmp/a.png");
        NoteBlock uFile1 = note("u1:file1", "u1", "user", "📎 /data/user/0/ha.chi.mia/files/spec.md");
        ImageBlock uImg2 = img("u1:img2", "u1", "user", "/tmp/b.png");
        MsgFooterBlock uFoot = footer("u1:f", "u1", "user");

        // Assistant message with trailing ImageBlock + NoteBlock must remain untouched
        MsgHeaderBlock aHead = new MsgHeaderBlock("a1:h", "a1", "assistant", "Antigravity", "", false);
        ParagraphBlock aText = asstPara("a1:0", "a1", "回复正文");
        ImageBlock aImg = img("a1:img", "a1", "assistant", "/tmp/out.png");
        NoteBlock aNote = note("a1:n", "a1", "assistant", "📎 /tmp/report.txt");
        MsgFooterBlock aFoot = footer("a1:f", "a1", "assistant");

        List<UiBlock> reordered = ChatViewTypes.reorderUserAttachmentsBeforeText(List.of(
            uHead, uText1, uText2, uImg1, uFile1, uImg2, uFoot,
            aHead, aText, aImg, aNote, aFoot
        ));
        check(reordered.size() == 12, "reordered list preserves total block count");
        check(reordered.get(0) == uHead, "user header stays first");
        check(reordered.get(1) == uImg1, "user img1 moved before user text, preserving attachment order");
        check(reordered.get(2) == uFile1, "user file1 moved before user text, preserving relative order");
        check(reordered.get(3) == uImg2, "user img2 moved before user text, preserving relative order");
        check(reordered.get(4) == uText1, "user text1 follows attachments");
        check(reordered.get(5) == uText2, "user text2 follows text1");
        check(reordered.get(6) == uFoot, "user footer stays last within user message");
        check(reordered.get(7) == aHead && reordered.get(8) == aText
                && reordered.get(9) == aImg && reordered.get(10) == aNote && reordered.get(11) == aFoot,
            "assistant blocks and attachment order stay completely untouched");

        // Non-"📎 " user NoteBlock stays in content order; separate user msgIds do not mix
        NoteBlock plainUserNote = note("u2:note", "u2", "user", "普通提示");
        ParagraphBlock u2Text = userPara("u2:0", "u2", "u2 body");
        ImageBlock u2Img = img("u2:img", "u2", "user", "/tmp/c.png");
        List<UiBlock> multiMsg = ChatViewTypes.reorderUserAttachmentsBeforeText(List.of(
            uText1, uImg1, plainUserNote, u2Text, u2Img
        ));
        check(multiMsg.get(0) == uImg1 && multiMsg.get(1) == uText1, "u1 attachments stay in u1");
        check(multiMsg.get(2) == u2Img && multiMsg.get(3) == plainUserNote && multiMsg.get(4) == u2Text,
            "u2 image moves before u2 plain note and text without crossing into u1");
    }

    private static void testComputeUserBubbleGroupFlagsCompactImages() {
        List<UiBlock> threeImgs = List.of(
            img("i1", "u1", "user", "1.png"),
            img("i2", "u1", "user", "2.png"),
            img("i3", "u1", "user", "3.png"),
            userPara("p1", "u1", "hello")
        );
        for (int i = 0; i < 3; i++) {
            int f = ChatViewTypes.computeUserBubbleGroupFlags(threeImgs, i);
            check((f & BlockBindContext.GROUP_COMPACT_USER_IMAGES) == 0,
                "3 user images in msgId (< 4) leaves GROUP_COMPACT_USER_IMAGES unset at index " + i);
        }

        List<UiBlock> fourImgs = List.of(
            img("i1", "u1", "user", "1.png"),
            img("i2", "u1", "user", "2.png"),
            note("n1", "u1", "user", "📎 a.txt"),
            img("i3", "u1", "user", "3.png"),
            img("i4", "u1", "user", "4.png"),
            userPara("p1", "u1", "hello")
        );
        for (int i : new int[] { 0, 1, 3, 4 }) {
            int f = ChatViewTypes.computeUserBubbleGroupFlags(fourImgs, i);
            check((f & BlockBindContext.GROUP_COMPACT_USER_IMAGES) != 0,
                "4 user images in same msgId sets GROUP_COMPACT_USER_IMAGES at index " + i);
        }
        check(ChatViewTypes.computeUserBubbleGroupFlags(fourImgs, 2) == BlockBindContext.GROUP_NONE,
            "NoteBlock does not receive GROUP_COMPACT_USER_IMAGES");

        // 4 assistant images must NOT set compact user images flag
        List<UiBlock> fourAsstImgs = List.of(
            img("a1", "m1", "assistant", "1.png"),
            img("a2", "m1", "assistant", "2.png"),
            img("a3", "m1", "assistant", "3.png"),
            img("a4", "m1", "assistant", "4.png")
        );
        for (int i = 0; i < 4; i++) {
            check(ChatViewTypes.computeUserBubbleGroupFlags(fourAsstImgs, i) == BlockBindContext.GROUP_NONE,
                "assistant images never set GROUP_COMPACT_USER_IMAGES");
        }

        // 2 + 2 across distinct msgIds must NOT set compact flag
        List<UiBlock> splitMsgs = List.of(
            img("x1", "u1", "user", "1.png"),
            img("x2", "u1", "user", "2.png"),
            img("y1", "u2", "user", "3.png"),
            img("y2", "u2", "user", "4.png")
        );
        for (int i = 0; i < 4; i++) {
            check(ChatViewTypes.computeUserBubbleGroupFlags(splitMsgs, i) == BlockBindContext.GROUP_NONE,
                "images across distinct msgIds do not sum to >= 4");
        }

        // User paragraph join flags remain intact
        List<UiBlock> joinedParas = List.of(
            userPara("p1", "u1", "one"),
            userPara("p2", "u1", "two")
        );
        check(ChatViewTypes.computeUserBubbleGroupFlags(joinedParas, 0) == BlockBindContext.GROUP_JOIN_NEXT,
            "first of two user paragraphs gets GROUP_JOIN_NEXT");
        check(ChatViewTypes.computeUserBubbleGroupFlags(joinedParas, 1) == BlockBindContext.GROUP_JOIN_PREV,
            "second of two user paragraphs gets GROUP_JOIN_PREV");
    }

    private static void testChatLiveFooterBgTaskAndDur() {
        check("45s".equals(ChatLiveFooterHelper.formatDur(45_000L)), "formatDur(45s) == 45s");
        check("34m 54s".equals(ChatLiveFooterHelper.formatDur(2_094_000L)), "formatDur(34m 54s)");
        check("1h 01m".equals(ChatLiveFooterHelper.formatDur(3_665_000L)), "formatDur(1h 01m)");

        ParagraphBlock u = userPara("u1:0", "u1", "run test");
        ParagraphBlock a = asstPara("a1:0", "a1", "working");
        ChatState streamingContent = ChatState.initial(1L, "s1", "T").withDocument(
            new BlockReducer.Document(1, List.of(u, a), Map.of()), true
        );

        // Preserve 1-arg and 3-arg semantics
        ChatLiveFooterHelper.FooterState fs1 = ChatLiveFooterHelper.resolveState(streamingContent);
        check(fs1.mode() == LivenessDotsView.Mode.TAIL && fs1.label().isEmpty(),
            "1-arg resolveState returns Mode.TAIL with empty label when content present");
        ChatLiveFooterHelper.FooterState fs3 = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 5L);
        check(fs3.mode() == LivenessDotsView.Mode.TAIL && fs3.label().isEmpty(),
            "3-arg resolveState preserves Mode.TAIL with empty label");

        // 5-arg overload with silent BgTaskInfo (>= 90s silence)
        long nowMs = 10_000_000L;
        long silenceMs = 2_094_000L; // 34m 54s
        LiveStatusModels.BgTaskInfo silentTask = new LiveStatusModels.BgTaskInfo(
            "bg1", "shell", "build", "running", 14_541L, nowMs - silenceMs - 5_000L, nowMs - silenceMs, 0L, false
        );
        ChatLiveFooterHelper.FooterState fsBgSilent = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 12L, List.of(silentTask), nowMs
        );
        check(fsBgSilent.mode() == LivenessDotsView.Mode.TAIL,
            "5-arg resolveState with bgTask keeps Mode.TAIL");
        check("等待后台任务 · 14.2 KB · 静默 34m 54s".equals(fsBgSilent.label()),
            "5-arg resolveState formats bytes + silence duration: " + fsBgSilent.label());
        check(fsBgSilent.slow(), "5-arg resolveState sets slow=true on >=90s observable silent bg task");

        // Non-observable / oneShot / daemon bg tasks >=90s must NOT trigger slow=true or 静默
        LiveStatusModels.BgTaskInfo unobsTask = new LiveStatusModels.BgTaskInfo(
            "bg-unobs", "shell", "build", "", 0L, nowMs - silenceMs - 5_000L, nowMs - silenceMs, 0L, false, false
        );
        ChatLiveFooterHelper.FooterState fsUnobs = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 12L, List.of(unobsTask), nowMs
        );
        check(!fsUnobs.slow() && !fsUnobs.label().contains("静默"),
            "observable=false bg task does not trigger slow or 静默: " + fsUnobs.label());

        LiveStatusModels.BgTaskInfo oneShotTask = new LiveStatusModels.BgTaskInfo(
            "bg-one", "monitor", "timer", "", 1024L, nowMs - silenceMs - 5_000L, nowMs - silenceMs, nowMs + 60_000L, true, true
        );
        ChatLiveFooterHelper.FooterState fsOneShot = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 12L, List.of(oneShotTask), nowMs
        );
        check(!fsOneShot.slow() && !fsOneShot.label().contains("静默"),
            "oneShot=true bg task does not trigger slow or 静默: " + fsOneShot.label());

        // WAITING >= 30s -> slow=true
        ChatLiveFooterHelper.FooterState fsWaitSlow = ChatLiveFooterHelper.resolveState(
            ChatState.initial(1L, "s1", "T").withDocument(new BlockReducer.Document(1, List.of(u), Map.of()), true),
            ChatLiveFooterHelper.Phase.WAITING, 30L
        );
        check(fsWaitSlow.mode() == LivenessDotsView.Mode.DOTS && fsWaitSlow.slow(),
            "WAITING >= 30s sets slow=true");

        // Verify 5-arg bindHolder(FooterViewHolder, Mode, String, NativeTheme, boolean) & LivenessDotsView.setMode(..., boolean)
        try {
            check(ChatLiveFooterHelper.class.getMethod("bindHolder",
                ChatLiveFooterHelper.FooterViewHolder.class, LivenessDotsView.Mode.class,
                String.class, ha.chi.mia.ui.theme.NativeTheme.class, boolean.class) != null,
                "ChatLiveFooterHelper exposes 5-arg bindHolder(..., boolean slow)");
            check(LivenessDotsView.class.getMethod("setMode",
                LivenessDotsView.Mode.class, String.class, boolean.class) != null,
                "LivenessDotsView exposes 3-arg setMode(Mode, String, boolean slow)");
        } catch (NoSuchMethodException e) {
            throw new AssertionError("FAIL: missing slow overload", e);
        }

        // 5-arg overload with 2 active BgTaskInfos (< 90s silence)
        LiveStatusModels.BgTaskInfo active1 = new LiveStatusModels.BgTaskInfo(
            "bg1", "shell", "t1", "", 1024L, nowMs - 15_000L, nowMs - 2_000L, 0L, false
        );
        LiveStatusModels.BgTaskInfo active2 = new LiveStatusModels.BgTaskInfo(
            "bg2", "agent", "t2", "", 1024L, nowMs - 10_000L, nowMs - 1_000L, 0L, false
        );
        ChatLiveFooterHelper.FooterState fsBgActive = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 15L, List.of(active1, active2), nowMs
        );
        check(fsBgActive.mode() == LivenessDotsView.Mode.TAIL
                && "等待后台任务 (2) · 2.0 KB · 15s".equals(fsBgActive.label()),
            "5-arg resolveState formats multi-task count, summed bytes, and elapsed: " + fsBgActive.label());

        // 5-arg overload with TOOLING phase and no bgTasks -> "等待工具返回…"
        ChatLiveFooterHelper.FooterState fsTooling = ChatLiveFooterHelper.resolveState(
            streamingContent, ChatLiveFooterHelper.Phase.TOOLING, 3L, List.of(), nowMs
        );
        check(fsTooling.mode() == LivenessDotsView.Mode.TAIL && "等待工具返回…".equals(fsTooling.label()),
            "5-arg TOOLING without bgTasks returns 等待工具返回…");

        // Compacting takes precedence over bgTasks
        ChatState compacting = streamingContent.withContextUsage(new ContextUsageState(80_000, 100_000, 75_000, true));
        ChatLiveFooterHelper.FooterState fsCompact = ChatLiveFooterHelper.resolveState(
            compacting, ChatLiveFooterHelper.Phase.COMPACTING, 20L, List.of(silentTask), nowMs
        );
        check(fsCompact.mode() == LivenessDotsView.Mode.TAIL && "正在压缩上下文…".equals(fsCompact.label()),
            "compacting label takes precedence over bgTasks");
    }

    private static void testRichTextFormatterFiveArgKeyAndToolColor() throws IOException {
        InlineSpan linkSpan = new InlineSpan(0, 4, "link", "https://example.com");
        RichTextFormatter.FormatKey k1 = new RichTextFormatter.FormatKey(
            "link", List.of(linkSpan), 0xFF0F1115, 0xFF2563EB, 0xFF0F1115);
        RichTextFormatter.FormatKey k2 = new RichTextFormatter.FormatKey(
            "link", List.of(linkSpan), 0xFF0F1115, 0xFF4176E6, 0xFF0F1115);
        check(k1.accent() == 0xFF2563EB && k1.inlineCodeFg() == 0xFF0F1115 && k1.fg() == 0xFF0F1115,
            "RichTextFormatter.FormatKey 5-arg constructor preserves colors");
        check(!k1.equals(k2), "FormatKey distinguishes distinct toolColor/accent values");

        String rtfSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java");
        check(rtfSrc.contains("new FormatKey(s, spans, theme.inlineCodeFg, theme.tokens.toolColor, theme.fg)"),
            "RichTextFormatter keys cache on theme.tokens.toolColor");
        check(rtfSrc.contains("new ForegroundColorSpan(theme.tokens.toolColor)"),
            "RichTextFormatter colors link spans with theme.tokens.toolColor");

        String ptvSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java");
        check(ptvSrc.contains("linkUnderlinePaint.setColor(theme.tokens.toolColor);"),
            "ParagraphTextView sets linkUnderlinePaint color to theme.tokens.toolColor");
    }

    private static void testNoteBinderPureHelpersAndRecycleReset() throws IOException {
        NoteBlock userFile = note("n1", "u1", "user", "📎 /data/user/0/ha.chi.mia/files/workspace/report.pdf");
        NoteBlock userPlain = note("n2", "u1", "user", "普通提示");
        NoteBlock asstFile = note("n3", "a1", "assistant", "📎 /tmp/output.txt");

        check(NoteBinder.isUserFileNote(userFile), "isUserFileNote true for user note starting with 📎 ");
        check(!NoteBinder.isUserFileNote(userPlain), "isUserFileNote false for user note without 📎 ");
        check(!NoteBinder.isUserFileNote(asstFile), "isUserFileNote false for assistant note");
        check(!NoteBinder.isUserFileNote(null), "isUserFileNote false for null");

        String label = NoteBinder.formatUserFilePillLabel(userFile.text());
        check("report.pdf".equals(label), "formatUserFilePillLabel strips 📎 and absolute path -> report.pdf");
        check(!label.contains("/data/user/0"), "formatUserFilePillLabel never exposes internal path");
        check("notes.md".equals(NoteBinder.formatUserFilePillLabel("📎 notes.md")),
            "formatUserFilePillLabel preserves plain filename");

        NoteBlock liveCmp = new NoteBlock("live:r1:a1:note:cmp0", "live:r1:a1", "note", "cmp0", "compact", "上下文已压缩：287,901 → ~5,281 tokens");
        NoteBlock histCmp = new NoteBlock("p0:n3", "p0:n3", "note", "compact", "compact", "上下文已压缩：287,901 → ~5,281 tokens");
        check(NoteBinder.isInlineRunNote(liveCmp), "live in-message compact note is left-aligned run-note");
        check(!NoteBinder.isInlineRunNote(histCmp), "standalone history compact note stays centered .note");

        String nbSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/NoteBinder.java");
        check(nbSrc.contains("ComposerTextUtil.basename("), "NoteBinder delegates filename extraction to ComposerTextUtil.basename");
        check(nbSrc.contains("ThemeIcons.applyTo(icon, \"ic_file\""), "NoteBinder applies ic_file icon on user file pill");
        check(nbSrc.contains("plp.gravity = isUserFile ? Gravity.END : (isInlineRunNote ? Gravity.START : Gravity.CENTER_HORIZONTAL);"),
            "NoteBinder switches Gravity between END, START (inline run-note/incomplete), and CENTER_HORIZONTAL on reuse");
        check(nbSrc.contains("icon.setVisibility(View.VISIBLE);") && nbSrc.contains("icon.setVisibility(View.GONE);"),
            "NoteBinder resets icon visibility between user file pill and system note");
        check(nbSrc.contains("tv.setSingleLine(true);") && nbSrc.contains("tv.setSingleLine(false);"),
            "NoteBinder resets singleLine/maxLines on ViewHolder recycle");
        check(nbSrc.contains("theme.uiTypeface"), "NoteBinder uses theme.uiTypeface");
    }

    private static void testImageBlockViewThumbSizingAndBinderGuards() throws IOException {
        check(ImageBlockView.userThumbSizeDp(false) == 89, "userThumbSizeDp(false) == 89dp");
        check(ImageBlockView.userThumbSizeDp(true) == 68, "userThumbSizeDp(true) == 68dp");

        String viewSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ImageBlockView.java");
        check(viewSrc.contains("userThumbMode ? rules.cornerOrZeroDp(13f) : rules.cornerOrZeroDp(10f)"),
            "ImageBlockView uses 13dp corner radius in userThumbMode and 10dp inline");
        check(viewSrc.contains("ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER"),
            "ImageBlockView switches ScaleType to CENTER_CROP in userThumbMode");
        check(viewSrc.contains("flp.gravity = Gravity.END;"),
            "ImageBlockView right-aligns user thumbnails");
        check(viewSrc.contains("int strokeCol = goucheng ? t.fg : t.tokens.border;")
                && viewSrc.contains("cardBg.setStroke(strokePx, strokeCol);"),
            "ImageBlockView applies 1dp border stroke (1.5dp goucheng)");

        String binderSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/ImageBinder.java");
        check(binderSrc.contains("view.setUserThumbOptions(\"user\".equals(block.role()), ctx.compactUserImages());"),
            "ImageBinder passes user role and ctx.compactUserImages() to ImageBlockView");
    }

    private static void testToolGroupDecouplingAndFoldPersistence() throws IOException {
        ToolEntry think1 = new ToolEntry("t0", "thinking", "", "分析需求", "", "详细思考", "done");
        ToolEntry read1 = new ToolEntry("t1", "tool", "read_file", "README.md", "README.md", "ok", "done");
        ToolEntry edit1 = new ToolEntry("t2", "tool", "edit_file", "Main.java", "Main.java", "ok", "done");

        ToolGroupBlock multiTool = new ToolGroupBlock("tg1", "a1", "assistant", "思考 · 2 个步骤", "", "done", false,
            List.of(think1, read1, edit1));
        ToolGroupBlock standaloneThink = new ToolGroupBlock("tg2", "a1", "assistant", "思考过程", "", "done", false,
            List.of(think1));

        check(!ToolGroupBinder.isStandaloneThinking(multiTool),
            "multi-entry group with tools is not standalone thinking");
        check(ToolGroupBinder.isStandaloneThinking(standaloneThink),
            "single thinking-entry group is standalone thinking");
        String groupTitle = ToolGroupBinder.formatGroupTitle(multiTool);
        check("2 个步骤".equals(groupTitle) && !groupTitle.startsWith("思考"),
            "multi-step tool group title counts tool steps without '思考 · ' prefix: " + groupTitle);
        String groupSummary = ToolGroupBinder.formatGroupSummary(multiTool);
        check("修改 · Main.java".equals(groupSummary),
            "formatGroupSummary picks last tool action verb + summary: " + groupSummary);

        check("读取".equals(ToolStepViewHelper.toolVerb("read_file")), "toolVerb(read_file) == 读取");
        check("修改".equals(ToolStepViewHelper.toolVerb("edit_file")), "toolVerb(edit_file) == 修改");
        check("运行".equals(ToolStepViewHelper.toolVerb("run_command")), "toolVerb(run_command) == 运行");
        check("ic_tool_read".equals(ToolStepViewHelper.toolIconName("read_file", "foo.java")),
            "toolIconName(read_file, .java) == ic_tool_read");
        check("ic_tool_img".equals(ToolStepViewHelper.toolIconName("read_file", "shot.png")),
            "toolIconName(read_file, .png) == ic_tool_img");

        String tgSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java");
        check(tgSrc.contains("outer.addView(headCard") && tgSrc.contains("outer.addView(bodyBox")
                && tgSrc.contains("outer.addView(agentsStrip"),
            "ToolGroupBinder lays out headCard, bodyBox, agentsStrip as flat siblings");
        check(tgSrc.contains("outer.setBackground(null);"),
            "ToolGroupBinder removes outer card background for non-standalone groups");
        check(tgSrc.contains("isToolStepExpanded(") && tgSrc.contains("setToolStepExpanded("),
            "ToolGroupBinder persists individual step expansion via BlockHostCallbacks");
        check(tgSrc.contains("isAgentsStripExpanded(") && tgSrc.contains("setAgentsStripExpanded("),
            "ToolGroupBinder persists agents strip expansion via BlockHostCallbacks");
        int thinkStart = tgSrc.indexOf("if (isThinkOnly) {");
        int thinkEnd = tgSrc.indexOf("headCard.setOnClickListener(v -> {", thinkStart);
        check(thinkStart > 0 && thinkEnd > thinkStart, "ToolGroupBinder has isolated isThinkOnly branch");
        String thinkBranch = tgSrc.substring(thinkStart, thinkEnd);
        check(thinkBranch.contains("state.expandedInit = false;") && thinkBranch.contains("state.lastExpanded = false;"),
            "ToolGroupBinder resets expandedInit & lastExpanded in isThinkOnly branch for safe recycling");

        String stepSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java");
        check(stepSrc.contains("headRow.setMinimumHeight(theme.dp(35));")
                && stepSrc.contains("headRow.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));")
                && stepSrc.contains("bodyTopDivider.setVisibility(")
                && stepSrc.contains("bodyBox.setVisibility(View.GONE);"),
            "ToolStepViewHelper aligns 35dp Web tool-head height (pad 7,10), adds bodyTopDivider, and defaults bodyBox GONE");
        check(stepSrc.contains("if (expandState != null) expandState.setExpanded(entryKey, next);"),
            "ToolStepViewHelper persists inline step toggle via StepExpandState");
        check(stepSrc.contains("theme.uiTypeface"), "ToolStepViewHelper uses theme.uiTypeface");

        String agSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/AgentsMiniStripView.java");
        check(agSrc.contains("setVisibility(GONE);") && agSrc.contains("rowsBox.setVisibility(GONE);"),
            "AgentsMiniStripView defaults to collapsed GONE details");
        check(!agSrc.contains("过程 >"), "AgentsMiniStripView removes legacy '过程 >' link");
        check(agSrc.contains("NativeTheme.t(\"子代理\")") && agSrc.contains("NativeTheme.f(\"{0} 在跑\""),
            "AgentsMiniStripView renders .agc header and running count");
        check(agSrc.contains("theme.uiBoldTypeface") && agSrc.contains("theme.uiTypeface"),
            "AgentsMiniStripView uses uiTypeface / uiBoldTypeface");
    }

    private static void testMsgHeaderPermCardLivenessSyncCodeBlockGuards() throws IOException {
        // C1 MsgHeaderBinder
        String mhSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/MsgHeaderBinder.java");
        check(mhSrc.contains("int dotColor = isSystem ? theme.tokens.rules.purpleColor(theme.tokens, theme.dark) : theme.accent;"),
            "MsgHeaderBinder uses purple for system dot and keeps assistant dot permanently theme.accent");
        check(!mhSrc.contains("生成中…"),
            "MsgHeaderBinder removes '生成中…' badge text");
        MsgHeaderBlock idle = new MsgHeaderBlock("m:h", "m", "assistant", "Antigravity", "等待中", true);
        check(idle.displayBadge(true).isEmpty() && "等待中".equals(idle.displayBadge(false)),
            "qiusuo light assistant header leaves waiting status to the live footer");
        check(idle.withStreaming(true, "").displayBadge(true).isEmpty()
                && "9.4s".equals(idle.withStreaming(false, "9.4s").displayBadge(true)),
            "assistant header keeps the completed duration after waiting and streaming");
        check(mhSrc.contains("boolean plainDuration = \"assistant\".equals(block.role()) || isSystem;")
                && mhSrc.contains("badge.setBackground(null);")
                && mhSrc.contains("badge.setText(badgeStr);"),
            "MsgHeaderBinder displays assistant/system duration badge as plain right-aligned text");
        check(mhSrc.contains("theme.uiBoldTypeface") && mhSrc.contains("theme.uiTypeface"),
            "MsgHeaderBinder uses uiBoldTypeface / uiTypeface");

        // H1 PermCardBinder
        String permSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/PermCardBinder.java");
        check(!permSrc.contains("LayerDrawable") && !permSrc.contains("stripeLayer"),
            "PermCardBinder removes LayerDrawable/stripeLayer left-hook artifact");
        check(permSrc.contains("state.cardBg.setColor(0);")
                && permSrc.contains("state.cardBg.setColor(theme.tokens.bg2);")
                && permSrc.contains("SkinVisuals.errLineColor(rules, theme.tokens, theme.dark) : theme.warnColor")
                && permSrc.contains("theme.tokens.border"),
            "PermCardBinder uses pending warnColor/errLineColor border and resolved transparent card background");
        check(permSrc.contains("theme.uiBoldTypeface") && permSrc.contains("theme.uiTypeface"),
            "PermCardBinder uses uiBoldTypeface / uiTypeface");

        // C4 ChatLivenessSync & LivenessDotsView
        String syncSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/ChatLivenessSync.java");
        check(syncSrc.contains("next.mode() == LivenessDotsView.Mode.DOTS")
                && syncSrc.contains("next.mode() == LivenessDotsView.Mode.TAIL && !next.label().isEmpty()")
                && syncSrc.contains("ui.postDelayed(waitTick, WAIT_TICK_MS);"),
            "ChatLivenessSync schedules 1s waitTick for both Mode.DOTS and labeled Mode.TAIL");
        String dotsSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/LivenessDotsView.java");
        check(dotsSrc.contains("slow ? theme.tokens.warnColor : theme.tokens.fg3Decor")
                && dotsSrc.contains("slow ? theme.tokens.warnColor : theme.fgMuted")
                && dotsSrc.contains("slow ? theme.tokens.warnColor : theme.tokens.accent"),
            "LivenessDotsView paints warnColor when slow == true and fg3Decor/accent otherwise");

        // C5 / SPEC 1.11 CodeBlockView & ParagraphBinder
        String codeSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/CodeBlockView.java");
        check(codeSrc.contains("private final TextView copyBtn;") && !codeSrc.contains("ImageView copyBtn"),
            "CodeBlockView replaces ImageView copyBtn with TextView pill");
        check(codeSrc.contains("headerBar.setVisibility(View.GONE);")
                && codeSrc.contains("headerDivider.setVisibility(View.GONE);"),
            "CodeBlockView hides headerBar and headerDivider when lang is empty");
        check(codeSrc.contains("copyShowingCheck ? \"已复制\" : \"复制\"")
                && codeSrc.contains("NativeTheme.t(\"复制失败\")")
                && codeSrc.contains("copyBtn.setTypeface(boundTheme.uiTypeface);"),
            "CodeBlockView floats non-bold copyBtn with 复制/已复制/复制失败 states");
        check(codeSrc.contains("1400L"), "CodeBlockView resets copied pill after 1400ms");
        check(codeSrc.contains("langText.setIncludeFontPadding(false);")
                && codeSrc.contains("copyBtn.setIncludeFontPadding(false);")
                && codeSrc.contains("expandBtn.setIncludeFontPadding(false);"),
            "CodeBlockView sets setIncludeFontPadding(false) on langText, copyBtn, and expandBtn");

        String paraSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/ParagraphBinder.java");
        check(paraSrc.contains("(!isUser || \"quote\".equals(variant)) ? theme.readTypeface : theme.uiTypeface")
                && paraSrc.contains("(!isUser || \"quote\".equals(variant)) ? theme.readBoldTypeface : theme.uiBoldTypeface"),
            "ParagraphBinder separates user bubble uiTypeface from assistant/quote readTypeface");
        check(paraSrc.contains("nTextSizeSp = theme.uiSp(theme.bodySp);"),
            "ParagraphBinder uses theme.uiSp(theme.bodySp) for non-quote user bubbles");
        int tfIdx = paraSrc.indexOf("boolean tfRoleChanged =");
        int stateIsUserIdx = paraSrc.indexOf("state.isUser = isUser;", Math.max(0, tfIdx));
        check(tfIdx > 0 && stateIsUserIdx > tfIdx
                && paraSrc.contains("themeChanged || tfRoleChanged")
                && paraSrc.contains("|| tfRoleChanged;"),
            "ParagraphBinder checks tfRoleChanged before updating state.isUser/state.variant");
    }

    private static void testQiusuoParityBlocksAndToolFolding() throws IOException {
        // 1. User 8-para single bubble clustering
        java.util.ArrayList<UiBlock> eightParas = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) eightParas.add(userPara("up:" + i, "u1", "para " + i));
        List<UiBlock> clusteredParas = UserClusterHelper.clusterUserBlocks(eightParas);
        check(clusteredParas.size() == 1 && clusteredParas.get(0) instanceof UserBubbleClusterBlock ubc
                && ubc.items().size() == 8,
            "8 user paragraphs cluster into 1 UserBubbleClusterBlock");
        check(ChatViewTypes.viewTypeFor(clusteredParas.get(0)) == ChatViewTypes.VT_USER_BUBBLE_CLUSTER,
            "UserBubbleClusterBlock maps to VT_USER_BUBBLE_CLUSTER");

        // Assistant paragraphs remain unclustered
        List<UiBlock> asstParas = UserClusterHelper.clusterUserBlocks(
            List.of(asstPara("ap:0", "a1", "p0"), asstPara("ap:1", "a1", "p1")));
        check(asstParas.size() == 2 && asstParas.get(0) instanceof ParagraphBlock,
            "assistant paragraphs stay unclustered");

        // 2. User 13-image 5+5+3 compact grid & click index preservation
        java.util.ArrayList<UiBlock> thirteenImgs = new java.util.ArrayList<>();
        for (int i = 0; i < 13; i++) thirteenImgs.add(img("ui:" + i, "u2", "user", "/tmp/" + i + ".png"));
        List<UiBlock> clusteredImgs = UserClusterHelper.clusterUserBlocks(thirteenImgs);
        check(clusteredImgs.size() == 1 && clusteredImgs.get(0) instanceof UserImageGridBlock uig
                && uig.images().size() == 13,
            "13 user images cluster into 1 UserImageGridBlock");
        check(ChatViewTypes.viewTypeFor(clusteredImgs.get(0)) == ChatViewTypes.VT_USER_IMAGE_GRID,
            "UserImageGridBlock maps to VT_USER_IMAGE_GRID");
        UserImageGridHelper.GridMetrics gm = UserImageGridHelper.computeGridMetrics(13, 1200, 170, 12);
        check(gm.cols() == 5 && gm.rows() == 3, "13 images produce 5+5+3 grid (cols=5, rows=3): " + gm);
        String gridBinderSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/UserImageGridBinder.java");
        check(gridBinderSrc.contains("bindTile(state.tilePool.get(i), images.get(i), ctx);")
                && gridBinderSrc.contains("boolean compact = count >= 4;")
                && gridBinderSrc.contains("UserImageGridHelper.layoutTilesInRows(")
                && gridBinderSrc.contains("ctx.callbacks().onImageClick(block);"),
            "UserImageGridBinder preserves exact click index mapping and passes compact = count >= 4");
        String gridHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/UserImageGridHelper.java");
        check(gridHelperSrc.contains("Math.round(usableW * 0.85f)")
                && gridHelperSrc.contains("ImageBlockView.userThumbSizeDp(compact)")
                && gridHelperSrc.contains("tile.setUserThumbOptions(true, compact);"),
            "UserImageGridHelper enforces 0.85f column cap and compact thumb sizing (89dp vs 68dp)");

        // 3. Single-tool unwrap (thinking + 1 tool)
        ToolEntry think = new ToolEntry("t0", "thinking", "", "558 字", "", "thought", "done");
        ToolEntry oneRead = new ToolEntry("t1", "tool", "read_file", "a.txt", "a.txt", "ok", "done");
        ToolGroupBlock singleWrap = new ToolGroupBlock("tg-single", "a1", "assistant", "1 个步骤", "", "done", false,
            List.of(think, oneRead));
        check(ToolGroupHeadHelper.isSingleToolUnwrap(singleWrap), "thinking + 1 tool -> isSingleToolUnwrap == true");
        String tgSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java");
        check(tgSrc.contains("if (isSingleUnwrap)") && tgSrc.contains("headCard.setVisibility(View.GONE)")
                && tgSrc.contains("applyBodyGuide(bodyBox, state.bodyLineBg, false)"),
            "ToolGroupBinder hides headCard and removes bodyBox guide line when single-tool unwrapped");

        // 4. Category summary (8 read + 1 edit + 3 shell), expanded 其他 N 步, failure & foldRuns (step 13 not truncated!)
        java.util.ArrayList<ToolEntry> manyTools = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            manyTools.add(new ToolEntry("r" + i, "tool", "read_file", "/ws/img" + i + ".png", "/ws/img" + i + ".png", "ok", "done"));
        }
        manyTools.add(new ToolEntry("e0", "tool", "edit_file", "/ws/a.java", "/ws/a.java", "ok", "done"));
        for (int i = 0; i < 3; i++) {
            manyTools.add(new ToolEntry("s" + i, "tool", "run_command", "echo " + i, "echo " + i, "ok", "done"));
        }
        manyTools.add(new ToolEntry("w13", "tool", "write_file", "/ws/out13.txt", "/ws/out13.txt", "ok", "done"));
        manyTools.add(new ToolEntry("ask1", "tool", "ask_question", "ok?", "", "yes", "done"));
        ToolGroupBlock richGroup = new ToolGroupBlock("tg-many", "a1", "assistant", "", "", "done", false, manyTools);
        String collapsedSum = ToolGroupBinder.formatGroupSummary(richGroup, false, "/ws");
        check("读取 8 个文件 · 修改 2 个文件 · 运行 3 条命令 · 其他 1 步".equals(collapsedSum),
            "collapsed category summary includes 其他 1 步: " + collapsedSum);
        String expandedSum = ToolGroupBinder.formatGroupSummary(richGroup, true, "/ws");
        check(expandedSum.contains("其他 1 步"), "expanded summary includes 其他 1 步: " + expandedSum);

        // 2-tool groups MUST NOT fold in ToolStepBatchHelper.foldRuns
        List<ToolEntry> twoReadsWithThink = List.of(
            new ToolEntry("tk", "thinking", "", "50 字", "", "thought", "done"),
            new ToolEntry("r1", "tool", "read_file", "a.txt", "a.txt", "ok", "done"),
            new ToolEntry("r2", "tool", "read_file", "b.txt", "b.txt", "ok", "done")
        );
        List<ToolStepBatchHelper.FoldedStep> foldedTwoRead = ToolStepBatchHelper.foldRuns(twoReadsWithThink, "tg-2r");
        check(foldedTwoRead.size() == 3 && foldedTwoRead.stream().noneMatch(ToolStepBatchHelper.FoldedStep::isBatch),
            "foldRuns does NOT fold [think, read1, read2] (only 2 tools)");

        List<ToolEntry> twoShells = List.of(
            new ToolEntry("s1", "tool", "run_command", "ls", "ls", "ok", "done"),
            new ToolEntry("s2", "tool", "run_command", "pwd", "pwd", "ok", "done")
        );
        List<ToolStepBatchHelper.FoldedStep> foldedTwoShell = ToolStepBatchHelper.foldRuns(twoShells, "tg-2s");
        check(foldedTwoShell.size() == 2 && foldedTwoShell.stream().noneMatch(ToolStepBatchHelper.FoldedStep::isBatch),
            "foldRuns does NOT fold [shell1, shell2] (only 2 tools)");

        List<ToolStepBatchHelper.FoldedStep> folded = ToolStepBatchHelper.foldRuns(manyTools, "tg-many");
        check(folded.size() == 5, "foldRuns keeps all 14 steps across 5 folded/single groups: " + folded.size());
        check(folded.get(0).isBatch() && "读取 8 张图片".equals(ToolStepBatchHelper.batchSummaryLabel(folded.get(0))),
            "8 consecutive image reads fold into 读取 8 张图片");
        check(folded.get(2).isBatch() && "运行 3 条命令".equals(ToolStepBatchHelper.batchSummaryLabel(folded.get(2))),
            "3 consecutive shell runs fold into 运行 3 条命令");
        check(!folded.get(3).isBatch() && "write_file".equals(folded.get(3).entries().get(0).name()),
            "step 13 write_file is NOT truncated by old 12-step limit");

        String batchSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepBatchHelper.java");
        check(batchSrc.contains("rv.status.setVisibility(View.GONE);"),
            "collapsed batch summary row omits 完成 status badge");
        String stepHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java");
        check(!stepHelperSrc.contains("MAX_RENDERED_STEPS"),
            "ToolStepViewHelper removes MAX_RENDERED_STEPS = 12 truncation");
        int errChangedIdx = stepHelperSrc.indexOf("boolean errorChanged = rv.lastError != isErr;");
        int lastErrSetIdx = stepHelperSrc.indexOf("rv.lastError = isErr;");
        int iconCondIdx = stepHelperSrc.indexOf("if (themeChanged || !iconName.equals(rv.lastIconName) || errorChanged)");
        check(errChangedIdx > 0 && lastErrSetIdx > errChangedIdx && iconCondIdx > lastErrSetIdx,
            "ToolStepViewHelper captures errorChanged before mutating rv.lastError so icon tint updates in-place");

        // Collapsed 2-tool group with one background entry + one done entry must NOT emit settled category summary
        ToolGroupBlock bgAndDoneGroup = new ToolGroupBlock(
            "tg-bg-done", "a1", "assistant", "", "", "background", false,
            List.of(
                new ToolEntry("r1", "tool", "read_file", "/ws/a.txt", "/ws/a.txt", "ok", "done"),
                new ToolEntry("ag1", "tool", "invoke_subagent", "Researcher", "Researcher", "", "background")
            )
        );
        String bgCollapsedSum = ToolGroupHeadHelper.formatGroupSummary(bgAndDoneGroup, false, "/ws");
        check("委派 · Researcher".equals(bgCollapsedSum) && !bgCollapsedSum.contains("读取 1 个文件"),
            "collapsed 2-tool group with background entry emits active step summary instead of category count: " + bgCollapsedSum);

        // Guard permission negative button key "不加载" must exist in java-en.json (and all 9 dicts via java-i18n)
        String enI18n = readRepoFile("android/assets/i18n/java-en.json");
        check(enI18n.contains("\"不加载\":"), "android/assets/i18n/java-en.json contains key 不加载");

        // 5. Status labels ("失败" / "完成" / "○ 后台运行" / "状态未知" / "中断" / "有失败"), toggle glyph, & AgMarkBinder
        check("失败".equals(ToolStepContentFormatter.statusLabel("error"))
                && "完成".equals(ToolStepContentFormatter.statusLabel("done"))
                && "○ 后台运行".equals(ToolStepContentFormatter.statusLabel("background"))
                && "状态未知".equals(ToolStepContentFormatter.statusLabel("unknown"))
                && "中断".equals(ToolStepContentFormatter.statusLabel("interrupted"))
                && "已停止".equals(ToolStepContentFormatter.statusLabel("stopped")),
            "ToolStepContentFormatter statusLabel returns 失败/完成/○ 后台运行/状态未知/中断/已停止");
        String headHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolGroupHeadHelper.java");
        check(headHelperSrc.contains("NativeTheme.t(\"有失败\")")
                && headHelperSrc.contains("case \"background\" ->"),
            "ToolGroupHeadHelper uses 有失败 and handles background status");
        check("\u25B6".equals(SkinRules.toggleTriGlyph(false)) && "\u25BC".equals(SkinRules.toggleTriGlyph(true)),
            "toggleTriGlyph uses ▶ / ▼ matching Web 02c-tool-timeline.js");

        // Rich body parser (update_steps checklist + edit_file diff)
        String stepsJson = "{\"steps\":[{\"status\":\"done\",\"title\":\"一\"},{\"status\":\"in_progress\",\"title\":\"二\"},{\"status\":\"pending\",\"title\":\"三\"}]}";
        ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.ParsedSteps ps =
            ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.parseSteps("update_steps", stepsJson);
        check(ps != null && ps.done() == 1 && ps.total() == 3 && ps.restJson().isEmpty(),
            "ToolStepRichBodyHelper.parseSteps parses lowercase steps JSON");
        check("1/3".equals(ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.summarizeStepsFallback("update_steps", stepsJson, stepsJson)),
            "ToolStepRichBodyHelper.summarizeStepsFallback converts legacy raw JSON summary to 1/3");
        String editJson = "{\"Path\":\"a.css\",\"Target\":\"width: 38px;\",\"Replacement\":\"width: 34px;\"}";
        ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.ParsedDiff pd =
            ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.parseEditDiff("edit_file", editJson);
        check(pd != null && pd.lines().size() == 2
                && "del".equals(pd.lines().get(0).kind()) && "add".equals(pd.lines().get(1).kind())
                && pd.restJson().contains("\"Path\""),
            "ToolStepRichBodyHelper.parseEditDiff builds del/add lines and preserves remaining Path param");

        // Shell non-zero exit code badge parsing (matching Web 02b-tool-render.js shellExitNote)
        check("退出码 255".equals(ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.shellExitNote(
                "run_command", "{\"CommandLine\":\"x\"}", "Command exited with code 255.\nCommand output:\nfail")),
            "shellExitNote parses non-zero exit code 255");
        check("".equals(ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.shellExitNote(
                "run_command", "{\"CommandLine\":\"x\"}", "Command exited with code 0.\nCommand output:\nCommand exited with code 2")),
            "shellExitNote returns empty for exit code 0 even when body mentions non-zero");
        check("被 SIGKILL 终止".equals(ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.shellExitNote(
                "bash", "{\"command\":\"x\"}", "Command was terminated by signal SIGKILL.")),
            "shellExitNote parses signal termination");
        check("".equals(ha.chi.mia.ui.widgets.ToolStepRichBodyHelper.shellExitNote(
                "read_file", "{\"Path\":\"a.txt\"}", "Command exited with code 2.")),
            "shellExitNote ignores non-shell tools");

        AgMarkBlock markDone = new AgMarkBlock("agm1", "a1", "assistant", "Researcher", "done", "");
        check(ChatViewTypes.viewTypeFor(markDone) == ChatViewTypes.VT_AG_MARK,
            "AgMarkBlock maps to VT_AG_MARK");
        check("ag_mark".equals(ChatViewTypes.typeLabel(ChatViewTypes.VT_AG_MARK)),
            "VT_AG_MARK typeLabel == ag_mark");
        check("← Researcher 完成".equals(AgMarkBinder.formatLabel(markDone)),
            "AgMarkBinder formats ← Researcher 完成");
        String diffSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/core/ChatAdapterDiffHelper.java");
        String adapterSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/core/ChatAdapter.java");
        check(diffSrc.contains("VT_AG_MARK -> agMark") && adapterSrc.contains("activeCwd")
                && adapterSrc.contains("ChatLiveFooterHelper.bindHolder(fh, liveFooter.mode(), liveFooter.label(), theme, liveFooter.slow());"),
            "ChatAdapterDiffHelper wires VT_AG_MARK and ChatAdapter wires activeCwd + 5-arg bindHolder slow");

        // Regression: batch card unnested + real filename peek + thinking phase label + quota warn level + custom accent
        check(batchSrc.contains("rv.box.setBackground(null);") && batchSrc.contains("rv.headRow.setBackground(rv.bg);"),
            "ToolStepBatchHelper avoids double-boxed outer container around expanded children");
        ToolStepBatchHelper.FoldedStep readBatch = new ToolStepBatchHelper.FoldedStep(
            true, "read", false, "k1",
            List.of(
                new ToolEntry("r1", "tool", "read_file", "3e42f4e0-23ff-4fac-ac0e-0...",
                    "{\"Path\":\"/data/user/0/ha.chi.mia/scratch/user_shot/left_web.png\"}", "ok", "done"),
                new ToolEntry("r2", "tool", "read_file", "QiusuoChatBlocksTest.java:605-665",
                    "{\"Path\":\"/ws/QiusuoChatBlocksTest.java:605-665\"}", "ok", "done")
            ), 0);
        check("left_web.png".equals(ToolStepBatchHelper.extractBatchPeek(readBatch, "/ws")),
            "extractBatchPeek extracts basename from inputPreview Path instead of truncated UUID summary");
        ToolStepBatchHelper.FoldedStep lineRangeBatch = new ToolStepBatchHelper.FoldedStep(
            true, "read", false, "k2",
            List.of(new ToolEntry("r3", "tool", "read_file", "QiusuoChatBlocksTest.java:605-665", "", "ok", "done")), 0);
        check("QiusuoChatBlocksTest.java".equals(ToolStepBatchHelper.extractBatchPeek(lineRangeBatch, "/ws")),
            "extractBatchPeek strips :start-end line range suffix");

        ChatState liveThinking = ChatState.initial(1L, "s1", "T").withDocument(
            new ha.chi.mia.ui.model.BlockReducer.Document(1, List.of(
                new ToolGroupBlock("tg1", "a1", "assistant", "", "", "running", true,
                    List.of(new ToolEntry("th1", "thinking", "思考过程", "100 字", "", "abc", "running")))
            ), Map.of()), true);
        ChatLiveFooterHelper.FooterState fsTh0 = ChatLiveFooterHelper.resolveState(
            liveThinking, ChatLiveFooterHelper.Phase.THINKING, 1L, List.of(), 1000L);
        ChatLiveFooterHelper.FooterState fsTh11 = ChatLiveFooterHelper.resolveState(
            liveThinking, ChatLiveFooterHelper.Phase.THINKING, 11L, List.of(), 11_000L);
        check("思考中".equals(fsTh0.label()) && "思考中 · 11s".equals(fsTh11.label()),
            "Phase.THINKING renders 思考中 (<3s) and 思考中 · 11s (>=3s): " + fsTh0.label() + " / " + fsTh11.label());

        check(ha.chi.mia.ui.shell.NativeContextBarView.resolveQuotaWarnLevel(
                new ha.chi.mia.ui.model.ComposerModels.QuotaBrief("5h 2%", "", 50.0, false, 2.0, 50.0)) == 0
            && ha.chi.mia.ui.shell.NativeContextBarView.resolveQuotaWarnLevel(
                new ha.chi.mia.ui.model.ComposerModels.QuotaBrief("5h 2%", "", 72.0, true, 2.0, 72.0)) == 1
            && ha.chi.mia.ui.shell.NativeContextBarView.resolveQuotaWarnLevel(
                new ha.chi.mia.ui.model.ComposerModels.QuotaBrief("5h 3%", "", 93.0, true, 3.0, 93.0)) == 2,
            "NativeContextBarView.resolveQuotaWarnLevel classifies <70 / 70..89 / >=90 matching Web");

        // Regression: thinking left bar removed, free-selection sheet removed, vector chevron & Web-sized spin ring, system footer hidden
        String tgHeadSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolGroupHeadHelper.java");
        String tgBinderSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java");
        String selSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/core/ChatSelectionOverlay.java");
        String footSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/blocks/MsgFooterBinder.java");
        check(!stepHelperSrc.contains("thinkLineBg") && !tgHeadSrc.contains("thinkLineBg") && !tgBinderSrc.contains("thinkLineBg"),
            "thinking left vertical bar (thinkLineBg) completely removed");
        check(!selSrc.contains("showMessageSelectionSheet") && !selSrc.contains("自由选字"),
            "free-selection bottom sheet removed from ChatSelectionOverlay");
        check(ha.chi.mia.ui.theme.SpinRingDrawable.RING_OUTER_DP >= 12f,
            "SpinRingDrawable outer diameter matches Web content-box 9px + 1.6px*2");
        check(ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, true, false, false, 1000L, 0L)
                && !ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, true, true, false, 1000L, 1025L)
                && ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, true, true, false, 1200L, 1025L)
                && ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, true, true, false, 1000L, 1480L)
                && !ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, true, true, true, 1000L, 1480L)
                && !ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(false, true, true, false, false, 1000L, 0L)
                && !ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, false, true, false, false, 1000L, 0L)
                && !ha.chi.mia.ui.theme.SpinRingDrawable.shouldScheduleOnDraw(true, true, false, false, false, 1000L, 0L),
            "SpinRingDrawable.shouldScheduleOnDraw self-heals first attached draw, watchdog & overlay resume while keeping idle 0-callback");
        String agStripSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/AgentsMiniStripView.java");
        check(!agStripSrc.contains("\"○ \"")
                && agStripSrc.contains("ToolGroupHeadHelper.applySpinningIcon(")
                && agStripSrc.contains("stopBadgeSpinners()"),
            "AgentsMiniStripView uses unified SpinRingDrawable instead of static Unicode circle and stops spinners on clear");
        check(ha.chi.mia.ui.theme.ToggleTriangleDrawable.sideDp(false) > ha.chi.mia.ui.theme.ToggleTriangleDrawable.sideDp(true),
            "ToggleTriangleDrawable provides consistent vector sizes for tool vs thinking");
        check(footSrc.contains("boolean isSystem = \"system\".equals(block.role());")
                && footSrc.contains("boolean canDelete = !block.streaming() && !isSystem;"),
            "MsgFooterBinder hides delete/bookmark buttons and collapses empty system message footers");

        // Regression: CSS fixed line-height, inline-code size compensation, list indent & subtle 1px error card border
        check(Math.abs(RichTextFormatter.inlineCodeRelativeSize(true) - (0.86f / 0.96f)) < 1e-4f
                && Math.abs(RichTextFormatter.inlineCodeRelativeSize(false) - (0.86f / 0.93f)) < 1e-4f,
            "RichTextFormatter.inlineCodeRelativeSize compensates 0.96/0.93 size-adjust for CC Mono");
        check(Math.abs(RichTextFormatter.cssLineHeightRatio(true) - 1.78f) < 1e-4f
                && Math.abs(RichTextFormatter.cssLineHeightRatio(false) - 1.70f) < 1e-4f,
            "RichTextFormatter.cssLineHeightRatio matches Web 1.78 (serif) / 1.70 (sans)");
        check(ha.chi.mia.ui.widgets.ParagraphBindHelper.listExtraLeftDp(0, "•") == 9
                && ha.chi.mia.ui.widgets.ParagraphBindHelper.listExtraLeftDp(1, "•") == 30
                && ha.chi.mia.ui.widgets.ParagraphBindHelper.listExtraLeftDp(0, "1.") == 5
                && ha.chi.mia.ui.widgets.ParagraphBindHelper.listExtraLeftDp(0, "10.") == 0,
            "ParagraphBindHelper.listExtraLeftDp aligns every nesting level to Web 21dp step");
        check(RichTextFormatter.isFilePathLink("file:///data/user/0/ha.chi.mia/a.txt")
                && RichTextFormatter.isFilePathLink("/sdcard/hachimia/app.apk")
                && !RichTextFormatter.isFilePathLink("https://example.com")
                && !RichTextFormatter.isFilePathLink("conversation://abc"),
            "RichTextFormatter.isFilePathLink classifies local file links for accent + dashed underline");
        check(RichTextFormatter.isLocalPathCode("/data/user/0/ha.chi.mia/a.txt")
                && !RichTextFormatter.isLocalPathCode("feat/native-p0"),
            "RichTextFormatter.isLocalPathCode detects device absolute paths only");
        String stepFmtSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepContentFormatter.java");
        check(stepHelperSrc.contains("int strokeW = theme.borderPx(1f);")
                && stepHelperSrc.contains("rules.errLineColor(theme.tokens, theme.dark)")
                && stepHelperSrc.contains("int iconTint = theme.tokens.fg3Decor;")
                && !stepFmtSrc.contains("entry.isError() ? theme.errColor")
                && stepFmtSrc.contains("RichTextFormatter.typefaceSpan(theme.uiBoldTypeface)")
                && batchSrc.contains("RichTextFormatter.typefaceSpan(theme.uiBoldTypeface)"),
            "ToolStep error cards use 1px errLineColor border, fg3Decor icon tint, and medium weight-600 tool verbs");

        ha.chi.mia.ui.theme.ThemeTokens qsLight = ha.chi.mia.ui.theme.ThemePalettes.forWebSkin("qiusuo", "", false, 1.0f, false);
        ha.chi.mia.ui.theme.ThemeTokens agyAccent = ha.chi.mia.ui.theme.AccentAdjuster.applyCustomAccent(
            qsLight, "qiusuo", false, "#4285f4");
        check(agyAccent.accent == 0xFF1E6EF2 && agyAccent.accentBtn == 0xFF1E6EF2 && agyAccent.toolColor == qsLight.toolColor,
            "AccentAdjuster AGY blue (#4285f4) maps to #1e6ef2 and preserves toolColor");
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
