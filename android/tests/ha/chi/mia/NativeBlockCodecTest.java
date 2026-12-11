package ha.chi.mia;

import ha.chi.mia.ui.model.BlockCodec;
import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.CodeToken;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ContextUsageState;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.LiveStatusCodec;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgProseBlock;
import ha.chi.mia.ui.model.NativeSessionPage;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.NoteBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.model.StreamEventCodec;
import ha.chi.mia.ui.model.TableBlock;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.model.UnknownBlock;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.store.Store;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 护栏 3：纯 JVM 双向黄金快照契约与归约等价测试（零 android.jar、零 aapt2）：
 * 读取 -Drepo.root 下 gateway/tests/fixtures/native-blocks/*.json 全部 12 份黄金样本，
 * 验证 MiniJson + BlockCodec + BlockReducer + Store<ChatState> 全链路等价与降级安全。
 */
public final class NativeBlockCodecTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static Map<String, Object> loadFixture(Path fixDir, String name) throws Exception {
        String raw = Files.readString(fixDir.resolve(name), StandardCharsets.UTF_8);
        return MiniJson.asObj(MiniJson.parse(raw));
    }

    private static void assertAllBlocksValid(List<UiBlock> blocks, String tag) {
        check(blocks != null && !blocks.isEmpty(), tag + " blocks non-empty");
        for (UiBlock b : blocks) {
            check(b != null, tag + " block non-null");
            check(b.blockId() != null && !b.blockId().isEmpty(), tag + " blockId non-empty");
            check(b.blockType() != null && !b.blockType().isEmpty(), tag + " blockType non-empty");
            check(b.fallbackPlainText() != null, tag + " fallbackPlainText non-null");
            check(b.equals(b) && b.hashCode() == b.hashCode(), tag + " equals/hashCode stable");
        }
    }

    private static void testReadOnlyWorkspaceFiles() throws Exception {
        var directory = WorkspaceFiles.parseDirectory("""
            {"path":"/workspace/项目","parent":"/workspace","roots":["/workspace", "/workspace", "relative"],
             "entries":[{"name":"src","dir":true,"kind":"dir"},{"name":"hello +?.txt","kind":"text"},
             {"name":".."},{"name":"unsafe/name"}],"truncated":true}
            """);
        check(directory.entries().size() == 2 && directory.truncated(), "file list keeps truncation and rejects non-segment names");
        check(directory.entries().get(0).directory() && directory.roots().equals(List.of("/workspace")),
            "file list preserves directory type and deduplicates absolute shortcuts");
        String file = WorkspaceFiles.child(directory.path(), directory.entries().get(1));
        check(file.equals("/workspace/项目/hello +?.txt"), "tree path preserves special filename characters");
        check(WorkspaceFiles.fileRequest(file).equals("/api/file?path=%2Fworkspace%2F%E9%A1%B9%E7%9B%AE%2Fhello%20%2B%3F.txt"),
            "filename encodes exactly once and cannot become extra query fields");
        check(WorkspaceFiles.listRequest("").equals("/api/files?path="), "blank directory selects workspace by existing contract");
        check(WorkspaceFiles.diffRequest("/workspace/项目/a+b.md").equals(
            "/api/git/diff?dir=%2Fworkspace%2F%E9%A1%B9%E7%9B%AE&file=%2Fworkspace%2F%E9%A1%B9%E7%9B%AE%2Fa%2Bb.md"),
            "Diff requests only the selected absolute path under its parent");
        try {
            WorkspaceFiles.diffRequest(file);
            throw new AssertionError("ambiguous filenames must not be used as Git pathspecs");
        } catch (IllegalArgumentException accepted) { check(true, "glob-like file has no ambiguous Git action"); }
        try {
            WorkspaceFiles.parseDirectory("{\"path\":\"/x\",\"entries\":[],\"error\":\"denied\"}");
            throw new AssertionError("HTTP 200 with an error cannot look like an empty directory");
        } catch (IllegalArgumentException failure) { check("denied".equals(failure.getMessage()), "directory error surfaced"); }

        byte[] utf8Bom = "﻿甲\r\nβ\r第三行\n".getBytes(StandardCharsets.UTF_8);
        var utf8 = WorkspaceFiles.decodeFile(file, utf8Bom, false);
        check(utf8.block().code().equals("甲\nβ\n第三行\n") && utf8.block().lineCount() == 4 && !utf8.partial(),
            "UTF-8 with BOM and mixed line endings retains content and line numbers");
        var syntax = WorkspaceFiles.decodeFile("/workspace/main.java", "class X { int n = 42; /* note */ String s = \"hi\"; }"
            .getBytes(StandardCharsets.UTF_8), false).block();
        check(syntax.tokens().stream().map(CodeToken::cls).toList().equals(List.of("keyword", "number", "comment", "string")),
            "native file preview supplies basic code colors without invoking a WebView");
        byte[] split = { 'a', (byte) 0xe4, (byte) 0xbd };
        var sample = WorkspaceFiles.decodeFile(file, split, true);
        check(sample.block().code().equals("a") && sample.partial(), "truncated UTF-8 sample drops only the incomplete tail");
        for (byte[] invalid : List.of(split, new byte[] { 0, 1, 2 })) {
            try {
                WorkspaceFiles.decodeFile(file, invalid, false);
                throw new AssertionError("invalid UTF-8 or binary content cannot be rendered as code");
            } catch (java.nio.charset.CharacterCodingException accepted) { check(true, "binary/invalid text rejected"); }
        }
        var large = WorkspaceFiles.decodeFile(file, "行\n".repeat(36_000).getBytes(StandardCharsets.UTF_8), false);
        check(large.partial() && large.block().code().length() <= WorkspaceFiles.MAX_PREVIEW_CHARS
            && large.block().code().endsWith("\n"), "large previews clip at a nearby line boundary and mark partial content");
        var git = WorkspaceFiles.parseDiff(file, """
            {"diff":"diff --git a/a b/a\\n--- a/a\\n+++ b/a\\n@@ -1,2 +1,2 @@\\n-之前\\n+以后\\n+++content\\n same\\n","truncated":true}
            """);
        check(git.partial() && git.block().lang().equals("diff"), "Diff honors truncation and uses the code widget's diff theme");
        check(git.block().tokens().stream().map(CodeToken::cls).toList().equals(
            List.of("meta", "meta", "meta", "meta", "deletion", "addition", "addition")),
            "Diff distinguishes headers from colored additions/deletions, including content starting with +++");
        check(WorkspaceFiles.parseDiff(file, "{\"diff\":\"\",\"truncated\":false}").block().code().isEmpty(),
            "unchanged files have an explicit empty Diff");
    }

    public static void main(String[] args) throws Exception {
        testReadOnlyWorkspaceFiles();
        String repoRoot = System.getProperty("repo.root", ".");
        Path fixDir = Path.of(repoRoot, "gateway", "tests", "fixtures", "native-blocks");
        check(Files.isDirectory(fixDir), "fixtures dir exists: " + fixDir);

        // 01: Markdown basic
        Map<String, Object> f01 = loadFixture(fixDir, "01-markdown-basic.json");
        List<UiBlock> b01 = BlockCodec.decodeBlockList(MiniJson.asArr(f01.get("expectedBlocks")));
        assertAllBlocksValid(b01, "01");
        check(b01.get(0) instanceof ParagraphBlock h1 && "heading".equals(h1.variant()) && h1.level() == 1, "01 H1 heading");
        ParagraphBlock p01 = (ParagraphBlock) b01.get(1);
        check(p01.spans().stream().anyMatch(s -> "bold".equals(s.kind())), "01 bold span");
        check(p01.spans().stream().anyMatch(s -> "italic".equals(s.kind())), "01 italic span");
        check(p01.spans().stream().anyMatch(s -> "code".equals(s.kind())), "01 inline code span");
        check(p01.spans().stream().anyMatch(s -> "link".equals(s.kind()) && "https://example.com/doc".equals(s.arg())), "01 link span");
        check(b01.get(b01.size() - 1) instanceof DividerBlock, "01 trailing divider");

        // 02: BiDi + inline code exact UTF-16 offsets
        Map<String, Object> f02 = loadFixture(fixDir, "02-bidi-inline-code.json");
        List<UiBlock> b02 = BlockCodec.decodeBlockList(MiniJson.asArr(f02.get("expectedBlocks")));
        assertAllBlocksValid(b02, "02");
        ParagraphBlock p02 = (ParagraphBlock) b02.get(0);
        List<String> codeTexts = new ArrayList<>();
        for (InlineSpan sp : p02.spans()) {
            check(sp.start() >= 0 && sp.end() <= p02.text().length(), "02 span bounds valid");
            if ("code".equals(sp.kind())) codeTexts.add(p02.text().substring(sp.start(), sp.end()));
        }
        check(codeTexts.equals(List.of("getSelectionPath(s, e)", "RegionIterator")), "02 BiDi UTF-16 code offsets exact: " + codeTexts);

        // 03: Table & alignments
        Map<String, Object> f03 = loadFixture(fixDir, "03-tables-alignments.json");
        List<UiBlock> b03 = BlockCodec.decodeBlockList(MiniJson.asArr(f03.get("expectedBlocks")));
        assertAllBlocksValid(b03, "03");
        check(b03.get(0) instanceof TableBlock tb
            && tb.headers().size() == 3
            && tb.rows().size() == 2
            && tb.alignments().equals(List.of("left", "center", "right")), "03 table structure & alignments");

        // 04: Nested code fences + hljs tokens
        Map<String, Object> f04 = loadFixture(fixDir, "04-code-nested-fences.json");
        List<UiBlock> b04 = BlockCodec.decodeBlockList(MiniJson.asArr(f04.get("expectedBlocks")));
        assertAllBlocksValid(b04, "04");
        CodeBlock cb04 = (CodeBlock) b04.get(1);
        check("js".equals(cb04.lang()) && cb04.closed(), "04 code lang & closed");
        check(cb04.code().contains("```python"), "04 nested fence preserved inside code");
        check(!cb04.tokens().isEmpty(), "04 hljs tokens decoded");
        for (CodeToken tk : cb04.tokens()) {
            check(tk.start() >= 0 && tk.end() <= cb04.code().length(), "04 token bounds valid");
        }

        // 05: Setext heading rewrite via streaming reducer
        verifyStreamEquivalence(fixDir, "05-setext-heading-rewrite.json");

        // 06: Math Unicode + complex card
        Map<String, Object> f06 = loadFixture(fixDir, "06-math-unicode-and-complex.json");
        List<UiBlock> b06 = BlockCodec.decodeBlockList(MiniJson.asArr(f06.get("expectedBlocks")));
        assertAllBlocksValid(b06, "06");
        ParagraphBlock p06 = (ParagraphBlock) b06.get(0);
        check(p06.text().contains("mc²") && p06.text().contains("α₁"), "06 inline unicode math");
        MathBlock mSimple = (MathBlock) b06.get(1);
        MathBlock mComplex = (MathBlock) b06.get(2);
        check(!mSimple.complex() && mSimple.unicode().contains("x²"), "06 simple math block");
        check(mComplex.complex() && mComplex.tex().contains("\\begin{pmatrix}"), "06 complex math card");

        // 07: Images & missing
        Map<String, Object> f07 = loadFixture(fixDir, "07-images-and-missing.json");
        List<UiBlock> b07 = BlockCodec.decodeBlockList(MiniJson.asArr(f07.get("expectedBlocks")));
        assertAllBlocksValid(b07, "07");
        check(b07.stream().anyMatch(x -> x instanceof ImageBlock ib && ib.width() == 1280 && ib.height() == 720 && !ib.missing()), "07 image dims");
        check(b07.stream().anyMatch(x -> x instanceof ImageBlock ib && ib.missing()), "07 missing image flag");
        check(b07.stream().anyMatch(x -> x instanceof ImageBlock ib && ib.missing()
            && "missing.png".equals(ib.missingDisplayName()) && ib.sourceKey().equals("/remote/only/missing.png")),
            "07 missing image shows only its name without changing the fetch path");
        ImageBlock link = new ImageBlock("i", "m", "user", "", "https://example.invalid/p/my%20photo.png?token=hidden", "alt", 0, 0, true);
        check("my photo.png".equals(link.missingDisplayName()), "missing image URL label omits the query");

        // 08: Interleaved tools, perms, noteK
        List<UiBlock> b08 = verifyStreamEquivalence(fixDir, "08-tools-and-perms-interleaved.json");
        check(b08.stream().anyMatch(x -> x instanceof ToolGroupBlock tg && "done".equals(tg.status())), "08 tool group settled");
        check(b08.stream().anyMatch(x -> x instanceof PermCardBlock pc && pc.resolved() && "allow".equals(pc.decision())), "08 perm card resolved");
        long cmpNotes = b08.stream().filter(x -> x instanceof NoteBlock nb && "cmp1".equals(nb.noteKey())).count();
        check(cmpNotes == 1, "08 noteK replaced in-place (count=" + cmpNotes + ")");

        // 09: Complex multi-chunk stream reducer equivalence
        verifyStreamEquivalence(fixDir, "09-stream-reducer-equivalence.json");

        // 10: schemaEpoch out-of-order rejection & reset_live
        Map<String, Object> f10 = loadFixture(fixDir, "10-schema-epoch-and-reset.json");
        int initEpoch = MiniJson.numInt(f10, "initialEpoch", 1);
        List<UiBlock> initBlocks = BlockCodec.decodeBlockList(MiniJson.asArr(f10.get("initialBlocks")));
        BlockReducer.Document doc10 = new BlockReducer.Document(initEpoch, initBlocks, Map.of());
        for (Object pObj : MiniJson.asArr(f10.get("patches"))) {
            NativeStreamEvent ev = BlockCodec.decodeStreamEventObj(MiniJson.asObj(pObj));
            doc10 = BlockReducer.applyEvent(doc10, ev);
        }
        int wantEpoch10 = MiniJson.numInt(f10, "expectedEpoch", 1);
        List<UiBlock> wantBlocks10 = BlockCodec.decodeBlockList(MiniJson.asArr(f10.get("expectedBlocks")));
        check(doc10.schemaEpoch() == wantEpoch10, "10 schemaEpoch == " + wantEpoch10);
        check(doc10.blocks().equals(wantBlocks10), "10 stale epoch dropped & reset_live matched");

        // 11: 200KB compound cursor sample
        Map<String, Object> f11 = loadFixture(fixDir, "11-large-200kb-compound-cursor.json");
        check(MiniJson.numInt(f11, "totalChars", 0) > 200000, "11 fixture > 200KB");
        UiBlock first11 = BlockCodec.decodeBlock(MiniJson.asObj(f11.get("sampleFirstBlock")));
        UiBlock last11 = BlockCodec.decodeBlock(MiniJson.asObj(f11.get("sampleLastBlock")));
        check(first11 instanceof ParagraphBlock && last11 instanceof ParagraphBlock, "11 sample blocks decoded");

        // 12: Cross-page tool_result correlation & unknown blockType degradation
        Map<String, Object> f12 = loadFixture(fixDir, "12-cross-page-tool-result-and-unknown.json");
        NativeSessionPage older12 = BlockCodec.decodeSessionPageObj(MiniJson.asObj(f12.get("olderPage")));
        NativeSessionPage newer12 = BlockCodec.decodeSessionPageObj(MiniJson.asObj(f12.get("newerPage")));
        BlockReducer.Document cur12 = new BlockReducer.Document(newer12.schemaEpoch(), newer12.blocks(), newer12.toolResults());
        BlockReducer.Document merged12 = BlockReducer.prependOlderPage(cur12, older12);

        ToolGroupBlock tg12 = null;
        UnknownBlock unk12 = null;
        for (UiBlock b : merged12.blocks()) {
            if (b instanceof ToolGroupBlock t) tg12 = t;
            if (b instanceof UnknownBlock u) unk12 = u;
        }
        check(tg12 != null, "12 ToolGroupBlock present");
        ToolEntry te12 = tg12.items().get(0);
        check(MiniJson.str(f12, "expectedCorrelatedStatus", "").equals(te12.status()), "12 cross-page tool_result status done");
        check(MiniJson.str(f12, "expectedCorrelatedOutput", "").equals(te12.outputPreview()), "12 cross-page tool_result output correlated");
        check(unk12 != null, "12 unknown blockType degraded to UnknownBlock");
        check(MiniJson.str(f12, "expectedUnknownType", "").equals(unk12.rawType()), "12 unknown rawType preserved");
        check(MiniJson.str(f12, "expectedUnknownFallback", "").equals(unk12.fallbackPlainText()), "12 unknown fallbackPlainText preserved");

        // MsgProseBlock + 8-page boundary window trim + Store<ChatState>
        MsgProseBlock prose = new MsgProseBlock("mp:0", "m_mp", "assistant", "合并段落测试", List.of());
        check("msg_prose".equals(prose.blockType()) && "合并段落测试".equals(prose.fallbackPlainText()), "MsgProseBlock contract");

        List<UiBlock> tenPagesBlocks = new ArrayList<>();
        List<BlockReducer.PageSlice> tenSlices = new ArrayList<>();
        for (int p = 0; p < 10; p++) {
            for (int k = 0; k < 5; k++) {
                tenPagesBlocks.add(new ParagraphBlock("p" + p + ":b" + k, "m" + p, "assistant", "body", 0, 0, "", false, "txt", List.of()));
            }
            tenSlices.add(new BlockReducer.PageSlice("off" + p + ":0", 5));
        }
        BlockReducer.PagedWindow win = BlockReducer.trimPagesFromBottom(tenPagesBlocks, tenSlices, "off0:0", true, BlockReducer.MAX_CACHED_PAGES);
        check(win.pages().size() == 8 && win.blocks().size() == 40 && win.droppedFromBottom() == 10, "8-page boundary trim exact");

        Store<ChatState> store = new Store<>(ChatState.initial(1L, "s1", "旧标题"));
        AtomicInteger titleHits = new AtomicInteger();
        Runnable unsub = store.select(ChatState::title, t -> titleHits.incrementAndGet());
        check(titleHits.get() == 1, "Store select initial delivery");
        store.dispatch(s -> s.withConnection(true));
        check(titleHits.get() == 1, "Store select dedup skips unchanged slice");
        store.dispatch(s -> s.withTitle("新标题"));
        check(titleHits.get() == 2 && "新标题".equals(store.getState().title()), "Store select fires on title change");
        store.dispatch(s -> s.toggleToolExpanded("tg1"));
        check(store.getState().expandedToolIds().contains("tg1"), "toggleToolExpanded adds");
        store.dispatch(s -> s.toggleToolExpanded("tg1"));
        check(!store.getState().expandedToolIds().contains("tg1"), "toggleToolExpanded removes");
        unsub.run();
        store.dispatch(s -> s.withTitle("退订后"));
        check(titleHits.get() == 2, "Store unsubscribe stops callbacks");

        // Idempotent live-replay dedup (initial page already had live blocks, SSE replays fromIndex=0)
        ParagraphBlock liveHead = new ParagraphBlock("live:r1:a1:head", "live:r1:a1", "assistant", "body", 0, 0, "", false, "A", List.of());
        ParagraphBlock liveBody = new ParagraphBlock("live:r1:a1:b0", "live:r1:a1", "assistant", "body", 0, 0, "", false, "B", List.of());
        BlockReducer.Document liveDoc = new BlockReducer.Document(1, List.of(liveHead, liveBody), Map.of());
        NativeStreamEvent replayStart = new NativeStreamEvent.PatchBlocks("s1", "r1", "live:r1:a1", 1, 0, 0, List.of(liveHead));
        BlockReducer.Document afterReplay = BlockReducer.applyEvent(liveDoc, replayStart);
        check(afterReplay.blocks().size() == 1 && "live:r1:a1:head".equals(afterReplay.blocks().get(0).blockId()), "live replay dedup replaces cleanly");

        // Wave 1 (RC-2 / RC-3): ChatState blocksSeq / prependSeq / droppedFromBottom 累加与断层保护
        ChatState cs0 = ChatState.initial(1L, "s1", "旧标题");
        check(cs0.blocksSeq() == 0L && cs0.prependSeq() == 0L && cs0.droppedFromBottom() == 0, "initial seq & dropped are 0");
        NativeSessionPage initPg = new NativeSessionPage(
            "s1", "标题A", "", 1,
            List.of(new ParagraphBlock("pg0:b0", "m0", "assistant", "body", 0, 0, "", false, "最新消息", List.of())),
            "1000:0", true, 2000L, "", Map.of()
        );
        ChatState cs1 = cs0.withInitialPage(initPg);
        check(cs1.blocksSeq() == 1L && cs1.prependSeq() == 0L && cs1.droppedFromBottom() == 0, "withInitialPage bumps blocksSeq only");

        // 元数据状态变化绝不递增 blocksSeq / prependSeq
        ChatState csMeta = cs1
            .withLoadingOlder(true)
            .withConnection(true)
            .withTitle("新标题X")
            .withError("临时错误")
            .toggleToolExpanded("tg_1")
            .withDocument(cs1.toDocument(), true);
        check(csMeta.blocksSeq() == 1L && csMeta.prependSeq() == 0L, "metadata & unchanged doc keep blocksSeq/prependSeq unchanged");

        // withDocument 块内容变动仅递增 blocksSeq，不递增 prependSeq
        ParagraphBlock extraLive = new ParagraphBlock("live:r2:a1:b0", "live:r2:a1", "assistant", "body", 0, 0, "", false, "流式新段", List.of());
        BlockReducer.Document docChanged = BlockReducer.applyEvent(cs1.toDocument(), new NativeStreamEvent.PatchBlocks("s1", "r2", "live:r2:a1", 1, 0, 0, List.of(extraLive)));
        ChatState csDoc = cs1.withDocument(docChanged, true);
        check(csDoc.blocksSeq() == 2L && csDoc.prependSeq() == 0L, "changed doc bumps blocksSeq only");

        // withOlderPage 严格递增 blocksSeq 与 prependSeq（含重复块 0 新增场景）并在超 32 页后累加 droppedFromBottom
        ChatState csPaged = cs1;
        for (int p = 1; p <= ChatState.UI_MAX_CACHED_PAGES + 3; p++) {
            List<UiBlock> olderBlks = List.of(
                new ParagraphBlock("old" + p + ":0", "mo" + p, "assistant", "body", 0, 0, "", false, "历史" + p, List.of()),
                new ParagraphBlock("old" + p + ":1", "mo" + p, "assistant", "body", 0, 0, "", false, "历史B" + p, List.of())
            );
            NativeSessionPage olderPg = new NativeSessionPage("s1", "", "", 1, olderBlks, (1000 - p * 10) + ":0", true, 2000L, "", Map.of());
            long prevBSeq = csPaged.blocksSeq();
            long prevPSeq = csPaged.prependSeq();
            csPaged = csPaged.withOlderPage(olderPg);
            check(csPaged.blocksSeq() == prevBSeq + 1L && csPaged.prependSeq() == prevPSeq + 1L, "withOlderPage bumps both seqs at p=" + p);
        }
        check(csPaged.pages().size() == ChatState.UI_MAX_CACHED_PAGES, "pages capped at UI_MAX_CACHED_PAGES=32");
        // 第 1 页有 1 块，第 2~4 页各 2 块，共裁剪 1 + 2 + 2 + 2 = 7 块（35 页 -> 留 32 页，裁掉最旧底部的 3 次？共 1+35=36 页 -> 裁掉底部 4 页 = 1+2+2+2=7 块）
        check(csPaged.droppedFromBottom() == 7, "droppedFromBottom accumulates across trims: got=" + csPaged.droppedFromBottom());

        // 重复块 older page 仍须递增 prependSeq 保证回调复位不死锁
        long preDupPSeq = csPaged.prependSeq();
        NativeSessionPage dupOlder = new NativeSessionPage("s1", "", "", 1, csPaged.blocks().subList(0, 1), "10:0", false, 2000L, "", Map.of());
        ChatState csDup = csPaged.withOlderPage(dupOlder);
        check(csDup.prependSeq() == preDupPSeq + 1L, "duplicate older page still increments prependSeq");

        // withInitialPage 不归零 prependSeq（单调不减），且清零 droppedFromBottom
        ChatState csResetInit = csDup.withInitialPage(initPg);
        check(csResetInit.prependSeq() == csDup.prependSeq(), "withInitialPage keeps prependSeq monotonic");
        check(csResetInit.droppedFromBottom() == 0, "withInitialPage resets droppedFromBottom to 0");

        // 13: msg_prose merge + compactToolPatches (entryPatches)
        List<UiBlock> b13 = verifyStreamEquivalence(fixDir, "13-prose-merge-and-tool-patch.json");
        long userParas13 = b13.stream().filter(x -> x instanceof ParagraphBlock p && "user".equals(p.role())).count();
        check(userParas13 == 2, "13 user paragraphs remain unmerged (count=" + userParas13 + ")");
        MsgProseBlock mp13 = (MsgProseBlock) b13.stream().filter(x -> x instanceof MsgProseBlock).findFirst().orElseThrow();
        check(mp13.spans().size() == 2 && "加粗".equals(mp13.text().substring(mp13.spans().get(0).start(), mp13.spans().get(0).end()))
            && "code".equals(mp13.text().substring(mp13.spans().get(1).start(), mp13.spans().get(1).end())), "13 msg_prose spans remapped");
        ToolGroupBlock tg13 = (ToolGroupBlock) b13.stream().filter(x -> x instanceof ToolGroupBlock).findFirst().orElseThrow();
        check("done".equals(tg13.status()) && tg13.items().size() == 2 && "OK".equals(tg13.items().get(1).outputPreview()), "13 entryPatches applied");

        // NativeSessionPage busBoot/busSeq + ToolGroupBlock.applyEntryPatchesFromMaps
        NativeSessionPage pg13 = BlockCodec.decodeSessionPage("{\"id\":\"s1\",\"busBoot\":\"boot9\",\"busSeq\":42,\"blocks\":[]}");
        check("boot9".equals(pg13.busBoot()) && pg13.busSeq() == 42L, "decodeSessionPage busBoot/busSeq");
        check(tg13.applyEntryPatchesFromMaps(List.of()) == tg13, "applyEntryPatchesFromMaps empty returns this");
        ToolGroupBlock tgMod = tg13.applyEntryPatchesFromMaps(List.of(Map.of("id", "tu_new", "kind", "tool", "name", "bash", "status", "running")));
        check(tgMod.items().size() == 3 && "running".equals(tgMod.status()), "applyEntryPatchesFromMaps appends & recomputes status");

        // droppedFromBottom > 0 时，未出现在当前窗口的 live:* PatchBlocks 必须被断层保护拦截
        BlockReducer.Document truncDoc = csPaged.toDocument();
        NativeStreamEvent unseenLive = new NativeStreamEvent.PatchBlocks("s1", "r9", "live:r9:a1", 1, 0, 0, List.of(
            new ParagraphBlock("live:r9:a1:b0", "live:r9:a1", "assistant", "body", 0, 0, "", false, "断层新块", List.of())
        ));
        BlockReducer.Document guardedDoc = BlockReducer.applyEvent(truncDoc, unseenLive, csPaged.droppedFromBottom());
        check(guardedDoc.blocks().equals(truncDoc.blocks()), "droppedFromBottom>0 blocks unseen live PatchBlocks append");
        BlockReducer.Document unguardedDoc = BlockReducer.applyEvent(truncDoc, unseenLive, 0);
        check(unguardedDoc.blocks().size() == truncDoc.blocks().size() + 1, "droppedFromBottom==0 appends live PatchBlocks normally");

        // M3: ChatState.withRefreshedInitialPage (single page vs multi-page preservation)
        NativeSessionPage samePg = new NativeSessionPage("s1", "刷新标题", "/w", 1, initPg.blocks(), "1000:0", true, 2000L, "r_live", Map.of(), "b1", 9L);
        ChatState refSame = cs1.withRefreshedInitialPage(samePg);
        check(refSame.blocksSeq() == cs1.blocksSeq() && refSame.liveStreaming() && "刷新标题".equals(refSame.title()), "withRefreshedInitialPage unchanged blocks keeps blocksSeq");
        NativeSessionPage diffPg = new NativeSessionPage("s1", "新首屏", "/w", 1, List.of(extraLive), "1100:0", false, 2100L, "", Map.of(), "b1", 10L);
        ChatState refDiff = cs1.withRefreshedInitialPage(diffPg);
        check(refDiff.blocksSeq() == cs1.blocksSeq() + 1L && refDiff.blocks().equals(List.of(extraLive)), "withRefreshedInitialPage changed blocks bumps blocksSeq");
        ChatState refPaged = csPaged.withRefreshedInitialPage(diffPg);
        check(refPaged.pages().size() == csPaged.pages().size() && refPaged.blocks().equals(csPaged.blocks())
            && refPaged.oldestCursor().equals(csPaged.oldestCursor()) && refPaged.blocksSeq() == csPaged.blocksSeq()
            && "新首屏".equals(refPaged.title()), "withRefreshedInitialPage preserves paged history when pages > 1");

        verifyWave0ContextUsageModels();
        verifyM6ProtocolAndSubagentLifecycle();
        verifyBatch03ModelContracts();

        System.out.println("PASS NativeBlockCodecTest (" + passed + " assertions, 13 golden fixtures)");
    }

    private static void verifyM6ProtocolAndSubagentLifecycle() {
        // 1. Empty interrupted turn: note(kind="incomplete", text="已中断") + msg_footer(meta="")
        List<UiBlock> intrBlocks = BlockCodec.decodeBlockList(MiniJson.asArr(MiniJson.parse(
            "[{\"type\":\"msg_header\",\"blockId\":\"a1:head\",\"msgId\":\"a1\",\"role\":\"assistant\",\"label\":\"Antigravity\",\"badge\":\"\"},"
                + "{\"type\":\"note\",\"blockId\":\"a1:intr\",\"msgId\":\"a1\",\"role\":\"assistant\",\"noteKey\":\"incomplete\",\"kind\":\"incomplete\",\"text\":\"已中断\"},"
                + "{\"type\":\"msg_footer\",\"blockId\":\"a1:foot\",\"msgId\":\"a1\",\"role\":\"assistant\",\"meta\":\"\",\"copyText\":\"\",\"streaming\":false}]"
        )));
        check(intrBlocks.size() == 3
                && intrBlocks.get(1) instanceof NoteBlock nbIntr
                && "incomplete".equals(nbIntr.kind()) && "已中断".equals(nbIntr.text())
                && intrBlocks.get(2) instanceof MsgFooterBlock mfIntr
                && mfIntr.meta().isEmpty() && !mfIntr.streaming(),
            "empty interrupted turn decodes note(kind=incomplete, 已中断) + msg_footer(meta='')");

        // 2. Compacted NoteBlock (kind="compact")
        UiBlock cmpBlk = BlockCodec.decodeBlock(MiniJson.asObj(MiniJson.parse(
            "{\"type\":\"note\",\"blockId\":\"n:cmp\",\"msgId\":\"m1\",\"role\":\"assistant\",\"noteKey\":\"compact-1\",\"kind\":\"compact\",\"text\":\"上下文已压缩：~12,000 → ~4,200\"}"
        )));
        check(cmpBlk instanceof NoteBlock nbCmp
                && "compact".equals(nbCmp.kind())
                && "compact-1".equals(nbCmp.noteKey())
                && nbCmp.text().contains("~12,000"),
            "compacted NoteBlock decodes kind='compact' cleanly");

        // 3. ToolEntry background / unknown / interrupted decoding & category()
        List<ToolEntry> stEntries = BlockCodec.decodeToolEntries(MiniJson.asArr(MiniJson.parse(
            "[{\"id\":\"t_bg\",\"kind\":\"tool\",\"name\":\"invoke_subagent\",\"summary\":\"Researcher\",\"status\":\"background\"},"
                + "{\"id\":\"t_unk\",\"kind\":\"tool\",\"name\":\"read_url_content\",\"summary\":\"https://example.com\",\"status\":\"unknown\"},"
                + "{\"id\":\"t_intr\",\"kind\":\"tool\",\"name\":\"send_message\",\"summary\":\"→ peer\",\"status\":\"interrupted\"},"
                + "{\"id\":\"t_done\",\"kind\":\"tool\",\"name\":\"read_file\",\"summary\":\"a.txt\",\"status\":\"done\"}]"
        )));
        check(stEntries.get(0).isBackground() && "other".equals(stEntries.get(0).category()),
            "ToolEntry background & invoke_subagent -> other");
        check(stEntries.get(1).isUnknown() && "search".equals(stEntries.get(1).category()),
            "ToolEntry unknown & read_url_content -> search");
        check(stEntries.get(2).isInterrupted() && "other".equals(stEntries.get(2).category()),
            "ToolEntry interrupted & send_message -> other");

        // 4. ToolGroupBlock.computeGroupStatus ("background" vs "running")
        check("background".equals(ToolGroupBlock.computeGroupStatus(List.of(stEntries.get(0), stEntries.get(3)))),
            "computeGroupStatus returns 'background' when background+done");
        ToolEntry runningEntry = new ToolEntry("t_run", "tool", "run_command", "ls", "ls", "", "running");
        check("running".equals(ToolGroupBlock.computeGroupStatus(List.of(stEntries.get(0), runningEntry))),
            "computeGroupStatus prefers 'running' over 'background'");

        // 5. Post-run_end AgEvent(k="done") & SubDoneEvent transitioning "background" -> "done"/"error" in BlockReducer
        ToolGroupBlock bgGroup = new ToolGroupBlock(
            "tg_bg", "m_bg", "assistant", "1 个步骤", "委派 · Researcher", "background", false,
            List.of(stEntries.get(0))
        );
        BlockReducer.Document docBg = new BlockReducer.Document(1, List.of(bgGroup), Map.of());

        NativeStreamEvent agDone = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"ag\",\"k\":\"done\",\"sessionId\":\"s1\",\"id\":\"t_bg\",\"name\":\"Researcher\",\"by\":\"main\",\"status\":\"done\",\"why\":\"ok\"}"
        );
        BlockReducer.Document afterAg = BlockReducer.applyEvent(docBg, agDone);
        ToolGroupBlock tgAfterAg = (ToolGroupBlock) afterAg.blocks().get(0);
        check("done".equals(tgAfterAg.status()) && tgAfterAg.items().get(0).isDone(),
            "post-run_end AgEvent(k=done) transitions background ToolEntry & ToolGroupBlock to done");
        check(afterAg.blocks().stream().anyMatch(b -> b instanceof ha.chi.mia.ui.model.AgMarkBlock am && "done".equals(am.status())),
            "AgEvent(k=done) emits AgMarkBlock");

        NativeStreamEvent subDoneEv = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"sub_done\",\"sessionId\":\"s1\",\"id\":\"ag_2\",\"parent\":\"t_bg\",\"status\":\"completed\",\"summary\":\"finished\"}"
        );
        check(subDoneEv instanceof NativeStreamEvent.SubDoneEvent sd
                && "t_bg".equals(sd.toolId()) && "done".equals(sd.status()) && sd.ok(),
            "StreamEventCodec decodes sub_done with parent->toolId fallback and completed->done normalization");
        BlockReducer.Document afterSub = BlockReducer.applyEvent(docBg, subDoneEv);
        ToolGroupBlock tgAfterSub = (ToolGroupBlock) afterSub.blocks().get(0);
        check("done".equals(tgAfterSub.status()) && tgAfterSub.items().get(0).isDone()
                && "finished".equals(tgAfterSub.items().get(0).outputPreview()),
            "SubDoneEvent transitions background ToolEntry & ToolGroupBlock to done with summary fallback");

        NativeStreamEvent bgErrEv = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"bg_done\",\"sessionId\":\"s1\",\"id\":\"t_bg\",\"status\":\"failed\",\"error\":\"boom\"}"
        );
        BlockReducer.Document afterBgErr = BlockReducer.applyEvent(docBg, bgErrEv);
        ToolGroupBlock tgAfterErr = (ToolGroupBlock) afterBgErr.blocks().get(0);
        check("error".equals(tgAfterErr.status()) && tgAfterErr.items().get(0).isError()
                && "boom".equals(tgAfterErr.items().get(0).outputPreview()),
            "bg_done failed transitions background ToolEntry & ToolGroupBlock to error");

        // 6. LiveStatusCodec BgTaskInfo.observable decoding
        LiveStatusModels.LiveSnapshot obsSnap = LiveStatusCodec.decodeSnapshotObj(MiniJson.asObj(MiniJson.parse(
            "{\"runs\":[{\"id\":\"r1\",\"sessionId\":\"s1\",\"bgList\":["
                + "{\"id\":\"b1\",\"type\":\"agent\",\"desc\":\"d1\",\"bytes\":512},"
                + "{\"id\":\"b2\",\"type\":\"shell\",\"desc\":\"d2\",\"bytes\":0,\"logPath\":\"/tmp/b2.log\"},"
                + "{\"id\":\"b3\",\"type\":\"shell\",\"desc\":\"d3\",\"bytes\":100,\"observable\":false}"
                + "]}]}"
        )));
        List<LiveStatusModels.BgTaskInfo> obsList = obsSnap.runs().get(0).bgList();
        check(obsList.size() == 3 && obsList.get(0).observable() && obsList.get(1).observable() && !obsList.get(2).observable(),
            "LiveStatusCodec decodes BgTaskInfo.observable from bytes/logPath/explicit false");
    }

    private static void verifyWave0ContextUsageModels() {
        // 1. ContextUsageState: EMPTY, normalization, clamping, percent, Level, transitions
        ContextUsageState empty = ContextUsageState.EMPTY;
        check(empty.contextTokens() == -1 && empty.contextWindow() == 0 && empty.compactLine() == 0 && !empty.compacting(),
            "ContextUsageState.EMPTY fields");
        check(!empty.hasBarData() && empty.percent() == -1 && empty.level() == ContextUsageState.Level.NORMAL,
            "ContextUsageState.EMPTY hasBarData/percent/level");

        ContextUsageState clampedNeg = new ContextUsageState(-50, -100, -20, true);
        check(clampedNeg.contextTokens() == -1 && clampedNeg.contextWindow() == 0 && clampedNeg.compactLine() == 0 && clampedNeg.compacting(),
            "ContextUsageState clamps negatives");

        ContextUsageState clampLine = new ContextUsageState(50_000, 100_000, 160_000, false);
        check(clampLine.effectiveCompactLine() == 100_000 && clampLine.effectiveScale() == 100_000,
            "effectiveCompactLine clamps compactLine > contextWindow");
        check(clampLine.hasBarData() && clampLine.percent() == 50 && clampLine.level() == ContextUsageState.Level.NORMAL,
            "50% ContextUsageState is NORMAL");

        ContextUsageState noWindowLine = new ContextUsageState(40_000, 0, 80_000, false);
        check(noWindowLine.effectiveCompactLine() == 80_000 && noWindowLine.effectiveScale() == 80_000 && noWindowLine.percent() == 50,
            "effectiveCompactLine uses compactLine when contextWindow == 0");

        ContextUsageState zeroTokens = new ContextUsageState(0, 200_000, 0, false);
        check(zeroTokens.hasBarData() && zeroTokens.percent() == 0 && zeroTokens.level() == ContextUsageState.Level.NORMAL,
            "0 tokens with positive window hasBarData=true, percent=0");

        // Level thresholds: <85 NORMAL, >=85 WARN, >=100 or >= compactLine DANGER
        ContextUsageState belowWarn = new ContextUsageState(844, 1000, 0, false);
        check(belowWarn.percent() == 84 && belowWarn.level() == ContextUsageState.Level.NORMAL, "84% -> NORMAL");
        ContextUsageState atWarn = new ContextUsageState(845, 1000, 0, false);
        check(atWarn.percent() == 85 && atWarn.level() == ContextUsageState.Level.WARN, "85% (rounded) -> WARN");
        ContextUsageState highWarn = new ContextUsageState(994, 1000, 0, false);
        check(highWarn.percent() == 99 && highWarn.level() == ContextUsageState.Level.WARN, "99% -> WARN");
        ContextUsageState atDanger = new ContextUsageState(1000, 1000, 0, false);
        check(atDanger.percent() == 100 && atDanger.level() == ContextUsageState.Level.DANGER, "100% -> DANGER");
        ContextUsageState overDanger = new ContextUsageState(1500, 2000, 1000, false);
        check(overDanger.percent() == 100 && overDanger.level() == ContextUsageState.Level.DANGER, "over compactLine clamps percent to 100 and is DANGER");

        // Immutable transitions
        ContextUsageState s = ContextUsageState.EMPTY.withModelLimits(200_000, 150_000);
        check(s.contextWindow() == 200_000 && s.compactLine() == 150_000 && s.contextTokens() == -1, "withModelLimits sets limits");
        check(s.withPageTokens(-1) == s, "withPageTokens(-1) returns same instance");
        s = s.withPageTokens(60_000);
        check(s.contextTokens() == 60_000 && s.contextWindow() == 200_000 && s.compactLine() == 150_000, "withPageTokens(60000) preserves limits");
        s = s.withCompacting(true);
        check(s.compacting() && s.contextTokens() == 60_000, "withCompacting(true) sets flag");
        s = s.withUsageEvent(-1, 0);
        check(!s.compacting() && s.contextTokens() == 60_000 && s.contextWindow() == 200_000, "withUsageEvent(-1, 0) preserves values and clears compacting");
        s = s.withUsageEvent(127_500, 250_000);
        check(!s.compacting() && s.contextTokens() == 127_500 && s.contextWindow() == 250_000 && s.compactLine() == 150_000, "withUsageEvent updates tokens/window");
        s = s.withCompacting(true).withCompacted(-1);
        check(!s.compacting() && s.contextTokens() == 127_500, "withCompacted(-1) preserves tokens and clears compacting");
        s = s.withCompacting(true).withCompacted(4200);
        check(!s.compacting() && s.contextTokens() == 4200, "withCompacted(4200) updates tokens and clears compacting");
        s = s.withModelLimits(-1, -1);
        check(s.contextWindow() == 250_000 && s.compactLine() == 150_000, "withModelLimits(-1, -1) preserves existing limits");

        // 2. NativeSessionPage 10-arg, 12-arg, 13-arg + BlockCodec.decodeSessionPage
        NativeSessionPage p10 = new NativeSessionPage("s1", "t", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of());
        NativeSessionPage p12 = new NativeSessionPage("s1", "t", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 5L);
        NativeSessionPage p13 = new NativeSessionPage("s1", "t", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 5L, 9876);
        NativeSessionPage p13Neg = new NativeSessionPage("s1", "t", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 5L, -5);
        check(p10.contextTokens() == -1 && p12.contextTokens() == -1 && p13.contextTokens() == 9876 && p13Neg.contextTokens() == -1,
            "NativeSessionPage 10/12/13-arg contextTokens");

        NativeSessionPage decWith = BlockCodec.decodeSessionPage("{\"id\":\"s1\",\"contextTokens\":45678,\"blocks\":[]}");
        NativeSessionPage decZero = BlockCodec.decodeSessionPage("{\"id\":\"s1\",\"contextTokens\":0,\"blocks\":[]}");
        NativeSessionPage decWithout = BlockCodec.decodeSessionPage("{\"id\":\"s1\",\"blocks\":[]}");
        NativeSessionPage decNull = BlockCodec.decodeSessionPage("{\"id\":\"s1\",\"contextTokens\":null,\"blocks\":[]}");
        check(decWith.contextTokens() == 45678 && decZero.contextTokens() == 0 && decWithout.contextTokens() == -1 && decNull.contextTokens() == -1,
            "BlockCodec.decodeSessionPage contextTokens with/zero/without/null");

        // 3. ComposerCodec.parseModelsCatalog + 8-arg ModelsCatalog
        ComposerModels.ModelsCatalog cat8 = new ComposerModels.ModelsCatalog("anthropic", "m1", "m0", "high", true, List.of("high"), List.of(), List.of());
        check(cat8.contextWindow() == 0 && cat8.compactLine() == 0, "8-arg ModelsCatalog defaults limits to 0");
        ComposerModels.ModelsCatalog catParsed = ComposerCodec.parseModelsCatalog(
            "{\"provider\":\"anthropic\",\"current\":\"c1\",\"contextWindow\":200000,\"compactLine\":160000,\"models\":[],\"providers\":[]}"
        );
        check(catParsed.contextWindow() == 200_000 && catParsed.compactLine() == 160_000,
            "ComposerCodec.parseModelsCatalog decodes contextWindow & compactLine");
        ComposerModels.ModelsCatalog catMissing = ComposerCodec.parseModelsCatalog("{\"provider\":\"anthropic\"}");
        check(catMissing.contextWindow() == 0 && catMissing.compactLine() == 0,
            "ComposerCodec.parseModelsCatalog missing limits default to 0");

        // 4. StreamEventCodec: usage / compacted / compacting
        NativeStreamEvent evUsage1 = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"usage\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"contextTokens\":12345,\"used\":999,\"context_tokens\":888,\"contextWindow\":200000}"
        );
        check(evUsage1 instanceof NativeStreamEvent.Usage u1 && u1.contextTokens() == 12345 && u1.contextWindow() == 200_000
            && "s1".equals(u1.sessionId()) && "r1".equals(u1.runId()), "StreamEventCodec usage prefers contextTokens");
        NativeStreamEvent evUsageUsed = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"usage\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"used\":5432,\"context_tokens\":111}"
        );
        check(evUsageUsed instanceof NativeStreamEvent.Usage u2 && u2.contextTokens() == 5432 && u2.contextWindow() == 0,
            "StreamEventCodec usage falls back to used & defaults window 0");
        NativeStreamEvent evUsageSnake = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"usage\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"context_tokens\":3210}"
        );
        check(evUsageSnake instanceof NativeStreamEvent.Usage u3 && u3.contextTokens() == 3210,
            "StreamEventCodec usage falls back to context_tokens");
        NativeStreamEvent evUsageMissing = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"usage\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"contextTokens\":null}"
        );
        check(evUsageMissing instanceof NativeStreamEvent.Usage u4 && u4.contextTokens() == -1 && u4.contextWindow() == 0,
            "StreamEventCodec usage missing/null uses -1 sentinel");
        NativeStreamEvent evUsageZero = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"usage\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"contextTokens\":0}"
        );
        check(evUsageZero instanceof NativeStreamEvent.Usage u5 && u5.contextTokens() == 0,
            "StreamEventCodec usage explicit 0 stays 0");

        NativeStreamEvent evComp1 = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"compacted\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"post\":4100,\"postTokens\":99}"
        );
        check(evComp1 instanceof NativeStreamEvent.Compacted c1 && c1.postTokens() == 4100,
            "StreamEventCodec compacted prefers post");
        NativeStreamEvent evComp2 = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"compacted\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"postTokens\":2200}"
        );
        check(evComp2 instanceof NativeStreamEvent.Compacted c2 && c2.postTokens() == 2200,
            "StreamEventCodec compacted falls back to postTokens");
        NativeStreamEvent evCompNull = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"compacted\",\"sessionId\":\"s1\",\"runId\":\"r1\",\"post\":null}"
        );
        check(evCompNull instanceof NativeStreamEvent.Compacted c3 && c3.postTokens() == -1,
            "StreamEventCodec compacted post=null uses -1 sentinel");

        NativeStreamEvent evCompacting = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"compacting\",\"sessionId\":\"s1\",\"runId\":\"r1\"}"
        );
        check(evCompacting instanceof NativeStreamEvent.Compacting cg && "s1".equals(cg.sessionId()) && "r1".equals(cg.runId()),
            "StreamEventCodec decodes compacting");

        // 5. ChatState: 19-arg ctor, withInitialPage / withRefreshedInitialPage limit preservation
        ChatState cs19 = new ChatState(1L, "s1", "T", "/w", 1, List.of(), List.of(), Map.of(),
            "0:0", false, false, false, false, false, "", java.util.Set.of(), 0L, 0L, 0);
        check(cs19.contextUsage().equals(ContextUsageState.EMPTY), "19-arg ChatState ctor defaults contextUsage to EMPTY");

        ChatState csWithLimits = cs19.withContextUsage(ContextUsageState.EMPTY.withModelLimits(200_000, 160_000));
        NativeSessionPage pageWithTok = new NativeSessionPage("s1", "T", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 1L, 88_000);
        ChatState csAfterInit = csWithLimits.withInitialPage(pageWithTok);
        check(csAfterInit.contextUsage().contextTokens() == 88_000
            && csAfterInit.contextUsage().contextWindow() == 200_000
            && csAfterInit.contextUsage().compactLine() == 160_000,
            "withInitialPage preserves model limits while applying page.contextTokens");

        NativeSessionPage pageNoTok = new NativeSessionPage("s1", "T", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 2L, -1);
        ChatState csAfterRefreshNoTok = csAfterInit.withRefreshedInitialPage(pageNoTok);
        check(csAfterRefreshNoTok.contextUsage().contextTokens() == 88_000
            && csAfterRefreshNoTok.contextUsage().contextWindow() == 200_000
            && csAfterRefreshNoTok.contextUsage().compactLine() == 160_000,
            "withRefreshedInitialPage with -1 preserves tokens and limits");

        NativeSessionPage pageNewTok = new NativeSessionPage("s1", "T", "/w", 1, List.of(), "0:0", false, 0L, "", Map.of(), "b1", 3L, 95_000);
        ChatState csAfterRefreshNewTok = csAfterInit.withRefreshedInitialPage(pageNewTok);
        check(csAfterRefreshNewTok.contextUsage().contextTokens() == 95_000
            && csAfterRefreshNewTok.contextUsage().contextWindow() == 200_000
            && csAfterRefreshNewTok.contextUsage().compactLine() == 160_000,
            "withRefreshedInitialPage updates tokens while preserving model limits");

        // Other ChatState transitions preserve contextUsage
        ChatState csOther = csAfterRefreshNewTok
            .withLoadingOlder(true)
            .withConnection(true)
            .withTitle("T2")
            .withError("err")
            .toggleToolExpanded("tg_x")
            .withOlderPage(pageNoTok);
        check(csOther.contextUsage().equals(csAfterRefreshNewTok.contextUsage()),
            "ChatState metadata and older-page transitions preserve contextUsage");
    }

    private static void verifyBatch03ModelContracts() {
        // #17: StreamEventCodec decodes session_switched
        NativeStreamEvent evSw = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"session_switched\",\"runId\":\"run-acp-1\",\"fromSessionId\":\"acp-A\",\"sessionId\":\"acp-B\"}"
        );
        check(evSw instanceof NativeStreamEvent.SessionSwitched sw
            && "run-acp-1".equals(sw.runId())
            && "acp-A".equals(sw.fromSessionId())
            && "acp-B".equals(sw.sessionId()),
            "#17 StreamEventCodec decodes session_switched with runId/fromSessionId/sessionId");

        // N01: multi-page ChatState.withRefreshedInitialPage merges tail & toolResults while keeping older pages when droppedFromBottom==0
        ParagraphBlock oldBlk = new ParagraphBlock("b-old", "m-old", "user", "body", 0, 0, "", false, "第0页历史消息", List.of());
        ParagraphBlock tailKeep = new ParagraphBlock("b-t1", "m-t1", "user", "body", 0, 0, "", false, "第1页问题", List.of());
        ParagraphBlock staleLive = new ParagraphBlock("live:r1:a1:b0", "live:r1:a1", "assistant", "body", 0, 0, "", false, "半截流式", List.of());
        ParagraphBlock finalReply = new ParagraphBlock("b-t2", "m-t2", "assistant", "body", 0, 0, "", false, "完整落盘回复", List.of());

        NativeSessionPage initTail = new NativeSessionPage("s-n01", "T", "/w", 1, List.of(tailKeep), "100:0", true, 500L, "r1", Map.of(), "b1", 1L);
        NativeSessionPage olderPg = new NativeSessionPage("s-n01", "T", "/w", 1, List.of(oldBlk), "0:0", false, 500L, "", Map.of(), "b1", 1L);
        ChatState multiPaged = ChatState.initial(1L, "s-n01", "T")
            .withInitialPage(initTail)
            .withOlderPage(olderPg);
        BlockReducer.Document liveDoc = BlockReducer.applyEvent(
            multiPaged.toDocument(),
            new NativeStreamEvent.PatchBlocks("s-n01", "r1", "live:r1:a1", 1, 0, 0, List.of(staleLive)),
            0
        );
        ChatState withStaleLive = multiPaged.withDocument(liveDoc, true);
        long prevPrependSeq = withStaleLive.prependSeq();

        ha.chi.mia.ui.model.ToolResultPatch trNew = new ha.chi.mia.ui.model.ToolResultPatch("tg-1", true, false, "工具输出结果");
        NativeSessionPage refreshedTail = new NativeSessionPage(
            "s-n01", "T刷新", "/w", 1,
            List.of(tailKeep, finalReply),
            "120:0", true, 900L, "", Map.of("tg-1", trNew), "b1", 5L
        );
        ChatState merged = withStaleLive.withRefreshedInitialPage(refreshedTail);
        check(merged.pages().size() == 2 && merged.droppedFromBottom() == 0,
            "N01 preserves 2 pages without bottom drop");
        check(merged.prependSeq() == prevPrependSeq && "0:0".equals(merged.oldestCursor()),
            "N01 keeps prependSeq and oldestCursor stable");
        check(!merged.liveStreaming(),
            "N01 exits liveStreaming when refreshed page has empty liveRunId");
        check(merged.blocks().size() == 3
            && "b-old".equals(merged.blocks().get(0).blockId())
            && "b-t1".equals(merged.blocks().get(1).blockId())
            && "b-t2".equals(merged.blocks().get(2).blockId()),
            "N01 preserves older page prefix and reconciles refreshed tail replacing live block");
        check(merged.toolResults().containsKey("tg-1") && "工具输出结果".equals(merged.toolResults().get("tg-1").text()),
            "N01 merges refreshed tail toolResults");

        // N01 / RT-A05: 零重叠且尾页游标不等时禁止静默拼接丢中间页，仅同步 toolResults 并标记 droppedFromBottom >= 1
        ParagraphBlock bNewTail = new ParagraphBlock("b-new-only", "m-new-only", "assistant", "body", 0, 0, "", false, "全新尾块", List.of());
        NativeSessionPage zeroOverlapTail = new NativeSessionPage(
            "s-n01", "T零重叠", "/w", 1, List.of(bNewTail), "300:0", true, 950L, "", Map.of(), "b1", 6L
        );
        ChatState zeroOverlapMerged = multiPaged.withRefreshedInitialPage(zeroOverlapTail);
        int sumCounts = 0;
        for (BlockReducer.PageSlice ps : zeroOverlapMerged.pages()) sumCounts += ps.blockCount();
        check(zeroOverlapMerged.blocks().size() == 2 && sumCounts == zeroOverlapMerged.blocks().size()
            && zeroOverlapMerged.droppedFromBottom() >= 1 && zeroOverlapMerged.canLoadNewerOrJumpLatest(),
            "RT-A05 zero-overlap multi-page refresh with differing cursor refuses splice & marks gap (sum="
                + sumCounts + ", size=" + zeroOverlapMerged.blocks().size() + ")");

        // #18 + #20: BlockCodec decodes anchored / nextCursor / hasMoreNewer / tasks, and ChatState.withNewerPage appends contiguously
        NativeSessionPage anchoredPage = BlockCodec.decodeSessionPage(
            "{\"id\":\"s-bm\",\"title\":\"BM\",\"cwd\":\"/w\",\"schemaEpoch\":1,"
            + "\"cursor\":\"100:0\",\"hasMore\":true,\"nextCursor\":\"200:0\",\"hasMoreNewer\":true,\"anchored\":true,"
            + "\"size\":900,\"busBoot\":\"b1\",\"busSeq\":2,"
            + "\"tasks\":[{\"id\":\"t1\",\"subject\":\"修复分页\",\"status\":\"in_progress\",\"activeForm\":\"修复中\"}],"
            + "\"blocks\":[{\"type\":\"paragraph\",\"blockId\":\"b10\",\"msgId\":\"m10\",\"role\":\"user\",\"variant\":\"body\",\"text\":\"书签消息\"}]}"
        );
        check(anchoredPage.anchored() && "200:0".equals(anchoredPage.nextCursor()) && anchoredPage.hasMoreNewer(),
            "#18 BlockCodec decodes anchored, nextCursor, hasMoreNewer");
        check(anchoredPage.tasks().size() == 1 && "修复分页".equals(anchoredPage.tasks().get(0).subject()),
            "#20 BlockCodec decodes session tasks list");

        ChatState bmState = ChatState.initial(2L, "s-bm", "BM").withInitialPage(anchoredPage);
        check(bmState.hasMoreNewer() && "200:0".equals(bmState.nextCursor()) && bmState.canLoadNewerOrJumpLatest(),
            "#18 ChatState preserves hasMoreNewer/nextCursor from anchored page");

        NativeSessionPage newerMid = BlockCodec.decodeSessionPage(
            "{\"id\":\"s-bm\",\"title\":\"BM\",\"cwd\":\"/w\",\"schemaEpoch\":1,"
            + "\"cursor\":\"100:0\",\"hasMore\":true,\"nextCursor\":\"300:0\",\"hasMoreNewer\":true,"
            + "\"size\":950,\"busBoot\":\"b1\",\"busSeq\":2,"
            + "\"blocks\":[{\"type\":\"paragraph\",\"blockId\":\"b10\",\"msgId\":\"m10\",\"role\":\"user\",\"variant\":\"body\",\"text\":\"书签消息\"},"
            + "{\"type\":\"paragraph\",\"blockId\":\"b20\",\"msgId\":\"m20\",\"role\":\"assistant\",\"variant\":\"body\",\"text\":\"中间页消息\"}]}"
        );
        ChatState afterMid = bmState.withNewerPage(newerMid);
        check(afterMid.blocks().size() == 2 && "b20".equals(afterMid.blocks().get(1).blockId())
            && afterMid.hasMoreNewer() && "300:0".equals(afterMid.nextCursor())
            && afterMid.prependSeq() == bmState.prependSeq(),
            "#18 ChatState.withNewerPage appends middle page deduplicated without bumping prependSeq");

        NativeSessionPage newerTail = BlockCodec.decodeSessionPage(
            "{\"id\":\"s-bm\",\"title\":\"BM\",\"cwd\":\"/w\",\"schemaEpoch\":1,"
            + "\"cursor\":\"200:0\",\"hasMore\":true,\"nextCursor\":\"\",\"hasMoreNewer\":false,"
            + "\"size\":1000,\"busBoot\":\"b1\",\"busSeq\":3,"
            + "\"blocks\":[{\"type\":\"paragraph\",\"blockId\":\"b30\",\"msgId\":\"m30\",\"role\":\"assistant\",\"variant\":\"body\",\"text\":\"真实最新消息\"}]}"
        );
        ChatState afterTail = afterMid.withNewerPage(newerTail);
        check(afterTail.blocks().size() == 3 && "b30".equals(afterTail.blocks().get(2).blockId())
            && !afterTail.hasMoreNewer() && afterTail.nextCursor().isEmpty(),
            "#18 ChatState.withNewerPage clears hasMoreNewer upon reaching real end");

        verifyRtA05PageWindowContracts();
        verifyRtB09SessionsChangedCwdCodec();
    }

    private static NativeSessionPage rtPage(String cursor, boolean hasMore, List<UiBlock> blocks,
                                            Map<String, ha.chi.mia.ui.model.ToolResultPatch> tr,
                                            String nextCursor, boolean hasMoreNewer) {
        return new NativeSessionPage("s-rt", "RT", "/ws", 1, blocks, cursor, hasMore, 1000L, "", tr,
            "b1", 1L, -1, 0L, 0, nextCursor, hasMoreNewer, false, List.of());
    }

    private static ParagraphBlock rtPara(String id, String msgId, String text) {
        return new ParagraphBlock(id, msgId, "assistant", "body", 0, 0, "", false, text, List.of());
    }

    private static int sumSlices(ChatState s) {
        int sum = 0;
        for (BlockReducer.PageSlice ps : s.pages()) sum += ps.blockCount();
        return sum;
    }

    private static void verifyRtA05PageWindowContracts() {
        // 7A: Zero-overlap differing cursor refuses splice & marks droppedFromBottom >= 1; same cursor replaces tail cleanly
        ChatState base2 = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("100:0", true, List.of(rtPara("b10", "m10", "10"), rtPara("b11", "m11", "11")), Map.of(), "", false))
            .withOlderPage(rtPage("0:0", false, List.of(rtPara("b0", "m0", "0"), rtPara("b1", "m1", "1")), Map.of(), "", false));
        ChatState gapRef = base2.withRefreshedInitialPage(
            rtPage("300:0", true, List.of(rtPara("b30", "m30", "30")), Map.of(), "", false));
        check(gapRef.blocks().size() == 4 && sumSlices(gapRef) == 4 && gapRef.droppedFromBottom() >= 1 && gapRef.canLoadNewerOrJumpLatest(),
            "RT-A05 7A: zero-overlap differing cursor refuses splice and flags droppedFromBottom");

        ChatState sameCurRef = base2.withRefreshedInitialPage(
            rtPage("100:0", true, List.of(rtPara("b10_alt", "m10", "10alt"), rtPara("b11_alt", "m11", "11alt"), rtPara("b12_alt", "m12", "12alt")), Map.of(), "", false));
        check(sameCurRef.blocks().size() == 5 && "b0".equals(sameCurRef.blocks().get(0).blockId())
            && "b10_alt".equals(sameCurRef.blocks().get(2).blockId()) && sumSlices(sameCurRef) == 5 && sameCurRef.droppedFromBottom() == 0,
            "RT-A05 7A: same tail cursor replaces tail slice cleanly without duplicating older pages");

        // 7B: Repeated refreshTailPage keeps pages <= UI_MAX_CACHED_PAGES (32) and slice sum invariant
        ChatState full32 = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("3100:0", true, List.of(rtPara("p31_0", "m31", "x"), rtPara("p31_1", "m31", "y")), Map.of(), "", false));
        for (int p = 30; p >= 0; p--) {
            full32 = full32.withOlderPage(rtPage((p * 100) + ":0", p > 0, List.of(rtPara("p" + p + "_0", "m" + p, "x")), Map.of(), "", false));
        }
        ChatState ref1 = full32.withRefreshedInitialPage(
            rtPage("3150:0", true, List.of(rtPara("p31_1", "m31", "y"), rtPara("p32_0", "m32", "z")), Map.of(), "", false));
        ChatState ref2 = ref1.withRefreshedInitialPage(
            rtPage("3200:0", true, List.of(rtPara("p32_0", "m32", "z"), rtPara("p33_0", "m33", "w")), Map.of(), "", false));
        check(ref1.pages().size() <= ChatState.UI_MAX_CACHED_PAGES && ref2.pages().size() <= ChatState.UI_MAX_CACHED_PAGES
            && sumSlices(ref2) == ref2.blocks().size(),
            "RT-A05 7B: refreshTailPage enforces UI_MAX_CACHED_PAGES=32 and slice sum invariant");

        // 7C: 0-block phantom PageSlice filtered & cut==0 syncs oldestCursor / hasMoreOlder
        ChatState threePages = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("200:0", true, List.of(rtPara("b2", "m2", "2")), Map.of(), "", false))
            .withOlderPage(rtPage("100:0", true, List.of(rtPara("b1", "m1", "1")), Map.of(), "", false))
            .withOlderPage(rtPage("50:0", true, List.of(rtPara("b0", "m0", "0")), Map.of(), "", false));
        ChatState cutAtZero = threePages.withRefreshedInitialPage(
            rtPage("0:0", false, List.of(rtPara("b0", "m0", "0"), rtPara("b0_new", "m0", "n")), Map.of(), "", false));
        boolean anyZeroSlice = cutAtZero.pages().stream().anyMatch(ps -> ps.blockCount() <= 0);
        check(!anyZeroSlice && cutAtZero.pages().size() == 1 && "0:0".equals(cutAtZero.oldestCursor())
            && !cutAtZero.hasMoreOlder() && sumSlices(cutAtZero) == cutAtZero.blocks().size(),
            "RT-A05 7C: cut==0 filters 0-block slices and updates oldestCursor/hasMoreOlder");

        // 7D: Cross-page toolResults correlated in BOTH refreshTailPage and appendNewerPage
        ToolGroupBlock pendingTg = new ToolGroupBlock("tg1", "m0", "assistant", "Tools", "", "running", false,
            List.of(new ToolEntry("tool_1", "tool", "Bash", "ls", "", "", "running")));
        ChatState withPendingOlder = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("100:0", true, List.of(rtPara("b1", "m1", "tail")), Map.of(), "", false))
            .withOlderPage(rtPage("0:0", false, List.of(pendingTg), Map.of(), "", false));
        ChatState refWithTr = withPendingOlder.withRefreshedInitialPage(
            rtPage("100:0", true, List.of(rtPara("b1", "m1", "tail"), rtPara("b2", "m2", "new")),
                Map.of("tool_1", new ha.chi.mia.ui.model.ToolResultPatch("tool_1", true, false, "RESULT_OK")), "", false));
        ToolGroupBlock tgRef = (ToolGroupBlock) refWithTr.blocks().get(0);
        check("done".equals(tgRef.items().get(0).status()) && "RESULT_OK".equals(tgRef.items().get(0).outputPreview()),
            "RT-A05 7D: refreshTailPage correlates cross-page toolResults");

        ChatState anchorWithPending = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("0:0", false, List.of(pendingTg), Map.of(), "100:0", true));
        ChatState appWithTr = anchorWithPending.withNewerPage(
            rtPage("100:0", true, List.of(rtPara("b1", "m1", "next")),
                Map.of("tool_1", new ha.chi.mia.ui.model.ToolResultPatch("tool_1", true, false, "RESULT_OK")), "", false));
        ToolGroupBlock tgApp = (ToolGroupBlock) appWithTr.blocks().get(0);
        check("done".equals(tgApp.items().get(0).status()) && "RESULT_OK".equals(tgApp.items().get(0).outputPreview()),
            "RT-A05 7D: appendNewerPage correlates cross-page toolResults");

        // 7E: Anchored bookmark -> scroll up >32 pages drops P35 -> nextCursor becomes P35 cursor & scroll down restores P35
        ChatState anchored = ChatState.initial(1L, "s-rt", "RT")
            .withInitialPage(rtPage("3500:0", true, List.of(rtPara("p35", "m35", "bookmark")), Map.of(), "3600:0", true));
        for (int p = 34; p >= 3; p--) {
            anchored = anchored.withOlderPage(rtPage((p * 100) + ":0", true, List.of(rtPara("p" + p, "m" + p, "old")), Map.of(), "", false));
        }
        check(anchored.droppedFromBottom() == 1 && anchored.hasMoreNewer() && "3500:0".equals(anchored.nextCursor()),
            "RT-A05 7E: withOlderPage updates nextCursor to earliest dropped page cursor (3500:0) and keeps hasMoreNewer=true");
        // Out-of-order / non-contiguous newer fetch must NOT wipe droppedFromBottom
        ChatState nonContig = anchored.withNewerPage(
            rtPage("3600:0", true, List.of(rtPara("p36", "m36", "newer")), Map.of(), "", false));
        check(nonContig.droppedFromBottom() == 1,
            "RT-A05 7E: non-contiguous appendNewerPage preserves droppedFromBottom");
        // Contiguous fetch starting at 3500:0 restores P35 without skipping
        ChatState restoredP35 = anchored.withNewerPage(
            rtPage("3500:0", true, List.of(rtPara("p35", "m35", "bookmark")), Map.of(), "3600:0", true));
        check(restoredP35.blocks().stream().anyMatch(b -> "p35".equals(b.blockId()))
            && restoredP35.hasMoreNewer() && "3600:0".equals(restoredP35.nextCursor())
            && sumSlices(restoredP35) == restoredP35.blocks().size(),
            "RT-A05 7E: contiguous appendNewerPage from updated nextCursor restores P35 without gap");

        // R2-A03: Compound cursor "4096:120" bottom-trimmed -> ?after= returns "4096:0" -> contiguous by byte offset!
        ChatState compSt = ChatState.initial(1L, "S1", "t").withInitialPage(
            new NativeSessionPage("S1", "t", "/ws", 1,
                List.of(rtPara("b_t0", "a:t0", "t0"), rtPara("b_t1", "a:t1", "t1")),
                "4096:120", true, 0L, "", Map.of()));
        for (int p = 31; p >= 0; p--) {
            compSt = compSt.withOlderPage(rtPage((p * 100) + ":0", p > 0, List.of(rtPara("bp" + p, "a:p" + p, "p" + p)), Map.of(), "", false));
        }
        check(compSt.droppedFromBottom() > 0 && "4096:120".equals(compSt.nextCursor()),
            "R2-A03: compound cursor 4096:120 retained as nextCursor after 32-page bottom trim");
        ChatState compRestored = compSt.withNewerPage(
            new NativeSessionPage("S1", "t", "/ws", 1,
                List.of(rtPara("b_t0", "a:t0", "t0"), rtPara("b_t1", "a:t1", "t1")),
                "4096:0", true, 0L, "r_live", Map.of(), "", 0L, -1, 0L, 0, "", false, false, List.of()));
        check(compRestored.droppedFromBottom() == 0 && !compRestored.hasMoreNewer() && compRestored.liveStreaming(),
            "R2-A03: matching byte offset 4096:0 clears droppedFromBottom and restores liveStreaming");

        // R2-A09: BlockReducer.pruneToolResults clears top-dropped tool IDs & refreshTailPage gap branch sets liveStreaming=false
        List<UiBlock> allMergedTop = new ArrayList<>();
        Map<String, ha.chi.mia.ui.model.ToolResultPatch> trTop = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 3; i++) {
            allMergedTop.add(new ToolGroupBlock("tg_top_" + i, "a:top" + i, "assistant", "Bash", "echo", "done", false,
                List.of(new ToolEntry("t_top_" + i, "tool", "Bash", "echo", "", "", "done"))));
            trTop.put("t_top_" + i, new ha.chi.mia.ui.model.ToolResultPatch("t_top_" + i, true, false, "out"));
        }
        List<UiBlock> keptBottom = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ToolGroupBlock tg = new ToolGroupBlock("tg_keep_" + i, "a:keep" + i, "assistant", "Bash", "echo", "done", false,
                List.of(new ToolEntry("t_keep_" + i, "tool", "Bash", "echo", "", "", "done")));
            allMergedTop.add(tg);
            keptBottom.add(tg);
            trTop.put("t_keep_" + i, new ha.chi.mia.ui.model.ToolResultPatch("t_keep_" + i, true, false, "out"));
        }
        Map<String, ha.chi.mia.ui.model.ToolResultPatch> prunedTop = BlockReducer.pruneToolResults(allMergedTop, keptBottom, trTop, 512);
        check(!prunedTop.containsKey("t_top_0") && !prunedTop.containsKey("t_top_1") && !prunedTop.containsKey("t_top_2")
                && prunedTop.containsKey("t_keep_0"),
            "R2-A09: pruneToolResults removes top-dropped tool IDs while keeping in-window IDs");

        ChatState twoPage = ChatState.initial(1L, "S1", "t")
            .withInitialPage(rtPage("100:0", true, List.of(rtPara("b2", "a:2", "2")), Map.of(), "", false))
            .withOlderPage(rtPage("0:0", false, List.of(rtPara("b1", "a:1", "1")), Map.of(), "", false));
        ChatState afterGap = twoPage.withRefreshedInitialPage(
            rtPage("900:0", true, List.of(rtPara("b99", "a:99", "99")), Map.of(), "r_live", false));
        check(afterGap.droppedFromBottom() >= 1 && !afterGap.liveStreaming(),
            "R2-A09: refreshTailPage gap branch sets liveStreaming=false when droppedFromBottom>=1");

        // Formal-Audit PageWindow-CE1: non-contiguous appendNewerPage MUST reject splice & preserve nextCursor/droppedFromBottom across 2 steps
        ChatState ce1Base = anchored; // droppedFromBottom == 1, nextCursor == "3500:0", hasMoreNewer == true
        ChatState ce1Step1 = ce1Base.withNewerPage(
            rtPage("3600:0", true, List.of(rtPara("p36", "m36", "newer")), Map.of(), "3700:0", true));
        check(ce1Step1.blocks().equals(ce1Base.blocks())
            && "3500:0".equals(ce1Step1.nextCursor())
            && ce1Step1.hasMoreNewer()
            && ce1Step1.droppedFromBottom() == 1
            && ce1Step1.blocks().stream().noneMatch(b -> "p36".equals(b.blockId())),
            "Formal PageWindow-CE1: non-contiguous appendNewerPage is a no-op and does not clobber nextCursor");
        ChatState ce1Step2 = ce1Step1.withNewerPage(
            rtPage("3700:0", true, List.of(rtPara("p37", "m37", "newest")), Map.of(), "", false));
        check(ce1Step2.droppedFromBottom() == 1 && "3500:0".equals(ce1Step2.nextCursor()) && ce1Step2.hasMoreNewer(),
            "Formal PageWindow-CE1: second non-contiguous append cannot silently erase droppedFromBottom");

        // Formal-Audit PageWindow-CE2: compound cursor 4096:120 restored via ?after= returning 4096:0 labels appended slice as 4096:120
        ChatState ce2State = ChatState.initial(1L, "S1", "t").withInitialPage(
            new NativeSessionPage("S1", "t", "/ws", 1,
                List.of(rtPara("b120", "m1", "120"), rtPara("b121", "m1", "121")),
                "4096:120", true, 0L, "", Map.of()));
        ce2State = ce2State.withOlderPage(rtPage("4096:0", true,
            List.of(rtPara("b0", "m1", "0"), rtPara("b1", "m1", "1")), Map.of(), "", false));
        for (int p = 30; p >= 0; p--) {
            ce2State = ce2State.withOlderPage(rtPage((p * 100) + ":0", p > 0,
                List.of(rtPara("bp_" + p, "mp_" + p, "p" + p)), Map.of(), "", false));
        }
        check(ce2State.droppedFromBottom() == 2 && "4096:120".equals(ce2State.nextCursor()),
            "Formal PageWindow-CE2: setup drops 4096:120 tail slice");
        ChatState ce2Restored = ce2State.withNewerPage(
            new NativeSessionPage("S1", "t", "/ws", 1,
                List.of(rtPara("b0", "m1", "0"), rtPara("b1", "m1", "1"), rtPara("b120", "m1", "120"), rtPara("b121", "m1", "121")),
                "4096:0", true, 0L, "", Map.of(), "", 0L, -1, 0L, 0, "5000:0", true, false, List.of()));
        BlockReducer.PageSlice lastRestoredSlice = ce2Restored.pages().get(ce2Restored.pages().size() - 1);
        check("4096:120".equals(lastRestoredSlice.pageCursor()) && lastRestoredSlice.blockCount() == 2
            && sumSlices(ce2Restored) == ce2Restored.blocks().size(),
            "Formal PageWindow-CE2: restored compound tail slice preserves 4096:120 cursor instead of mislabeling 4096:0");

        // Formal-Audit PageWindow-CE3: refreshTailPage gap branch strips zombie live:* blocks and preserves slice conservation
        ChatState ce3Live = ChatState.initial(1L, "S1", "t")
            .withInitialPage(rtPage("100:0", true, List.of(rtPara("b2", "a:2", "2")), Map.of(), "r_live", false))
            .withOlderPage(rtPage("0:0", false, List.of(rtPara("b1", "a:1", "1")), Map.of(), "", false));
        List<UiBlock> withZombie = new ArrayList<>(ce3Live.blocks());
        withZombie.add(rtPara("live:r_live:0", "live:r_live", "streaming..."));
        ChatState ce3BeforeGap = new ChatState(
            ce3Live.viewGen(), ce3Live.sessionId(), ce3Live.title(), ce3Live.cwd(), ce3Live.schemaEpoch(),
            java.util.Collections.unmodifiableList(withZombie), ce3Live.pages(), ce3Live.toolResults(),
            ce3Live.oldestCursor(), ce3Live.hasMoreOlder(), false, false, true, true, "",
            ce3Live.expandedToolIds(), ce3Live.blocksSeq(), ce3Live.prependSeq(), 0,
            ce3Live.contextUsage(), 0L, 0, "", false);
        ChatState ce3AfterGap = ce3BeforeGap.withRefreshedInitialPage(
            rtPage("900:0", true, List.of(rtPara("b99", "a:99", "99")), Map.of(), "r_live2", false));
        boolean anyLiveLeft = ce3AfterGap.blocks().stream()
            .anyMatch(b -> b.msgId().startsWith("live:") || b.blockId().startsWith("live:"));
        check(!anyLiveLeft && !ce3AfterGap.liveStreaming() && ce3AfterGap.droppedFromBottom() >= 1
            && sumSlices(ce3AfterGap) == ce3AfterGap.blocks().size()
            && ce3AfterGap.blocksSeq() == ce3BeforeGap.blocksSeq() + 1L,
            "Formal PageWindow-CE3: refreshTailPage gap branch strips zombie live:* blocks, conserves counts, and bumps blocksSeq");
    }

    private static void verifyRtB09SessionsChangedCwdCodec() {
        NativeStreamEvent ev = StreamEventCodec.decodeStreamEvent(
            "{\"type\":\"sessions_changed\",\"op\":\"move\",\"ids\":[\"s1\",\"s2\"],\"cwd\":\"/proj/B\"}"
        );
        check(ev instanceof NativeStreamEvent.SessionsChanged sc
            && "move".equals(sc.op())
            && List.of("s1", "s2").equals(sc.ids())
            && "/proj/B".equals(sc.cwd()),
            "RT-B09: StreamEventCodec decodes sessions_changed cwd");
        NativeStreamEvent.SessionsChanged compat = new NativeStreamEvent.SessionsChanged("add", List.of("s1"));
        check("".equals(compat.cwd()), "RT-B09: 2-arg SessionsChanged defaults cwd to empty");
    }

    private static List<UiBlock> verifyStreamEquivalence(Path fixDir, String name) throws Exception {
        Map<String, Object> fix = loadFixture(fixDir, name);
        BlockReducer.Document doc = BlockReducer.Document.empty(1);
        for (Object pObj : MiniJson.asArr(fix.get("expectedPatches"))) {
            NativeStreamEvent ev = BlockCodec.decodeStreamEventObj(MiniJson.asObj(pObj));
            doc = BlockReducer.applyEvent(doc, ev);
        }
        List<UiBlock> expected = BlockCodec.decodeBlockList(MiniJson.asArr(fix.get("expectedBlocks")));
        assertAllBlocksValid(doc.blocks(), name);
        if (!Objects.equals(doc.blocks(), expected)) {
            throw new AssertionError("FAIL: " + name + " reducer output != golden expectedBlocks\n  got=" + doc.blocks().size() + " want=" + expected.size());
        }
        passed++;
        return doc.blocks();
    }
}
