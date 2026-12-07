package ha.chi.mia;

import ha.chi.mia.ui.model.BlockCodec;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.DrawerCodec;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.LiveStatusCodec;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.UiBlock;

import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * P2 纯 JVM 回归单测（零 android.jar 依赖）：
 * 覆盖 JsonWriter 往返、输入框文本/附件/@/补全/草稿/模型额度、实时状态快照与权限批量守卫、
 * 新增 SSE 事件解码、左栏时间分组/搜索与书签精准定位、子代理联络簿与步骤解析。
 */
public final class P2NativeChatAndDrawerTest {
    private static int assertions;

    public static void main(String[] args) {
        testJsonWriterRoundTrip();
        testComposerTextUtil();
        testComposerCodecAndDrafts();
        testLiveStatusAndPermGuards();
        testP2StreamEvents();
        testDrawerGroupingAndFiltering();
        testBookmarkAndSearchJumpLocator();
        testDrawerCodecAndAgentsLedger();
        System.out.println("PASS P2NativeChatAndDrawerTest (" + assertions + " assertions)");
    }

    private static void testJsonWriterRoundTrip() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", "你好 \"世界\" \\ 换行\n制表\t回车\r控制\u0007");
        payload.put("count", 42);
        payload.put("ratio", 3.25);
        payload.put("ok", true);
        payload.put("nil", null);
        payload.put("arr", List.of("a", 1, false, Map.of("k", "v")));
        String json = JsonWriter.stringify(payload);
        Map<String, Object> parsed = MiniJson.asObj(MiniJson.parse(json));
        eq(MiniJson.str(parsed, "text", ""), "你好 \"世界\" \\ 换行\n制表\t回车\r控制\u0007", "json string escape roundtrip");
        eq(MiniJson.numInt(parsed, "count", -1), 42, "json int roundtrip");
        eq(MiniJson.bool(parsed, "ok", false), true, "json bool roundtrip");
        assertTrue(parsed.containsKey("nil") && parsed.get("nil") == null, "json null preserved");
        List<Object> arr = MiniJson.asArr(parsed.get("arr"));
        eq(arr.size(), 4, "json list size");
        eq(MiniJson.str(MiniJson.asObj(arr.get(3)), "k", ""), "v", "json nested object");
    }

    private static void testComposerTextUtil() {
        eq(ComposerTextUtil.formatAtPath("src/App.java"), "@src/App.java", "plain @path");
        eq(ComposerTextUtil.formatAtPath("my dir/a \"b\"\\c.txt"), "@\"my dir/a \\\"b\\\"\\\\c.txt\"", "quoted @path");

        ComposerModels.AttachmentItem small = new ComposerModels.AttachmentItem("uploads/a.png", "a.png", "image", 1024L, false);
        ComposerModels.AttachmentItem big = new ComposerModels.AttachmentItem("uploads/dump.bin", "dump.bin", "file", 25L << 20, true);
        eq(ComposerTextUtil.formatAttachmentRef(small), "@uploads/a.png", "small attachment ref");
        assertTrue(ComposerTextUtil.formatAttachmentRef(big).contains("文件较大没有直接读入"), "big attachment >20MB hint");
        assertTrue(!ComposerTextUtil.formatAttachmentRef(big).startsWith("@"), "big attachment must not emit @path");

        String composed = ComposerTextUtil.composeSendText("请看 @uploads/a.png", List.of(small, big));
        eq(composed.indexOf("@uploads/a.png"), composed.lastIndexOf("@uploads/a.png"), "existing @ref not duplicated");
        assertTrue(composed.contains("uploads/dump.bin"), "missing big ref appended");

        // Slash & @ completion token detection
        ComposerModels.CompletionMatch cmd = ComposerTextUtil.detectCompletionToken("  /comp", 7);
        assertTrue(cmd != null && "cmd".equals(cmd.mode()) && "comp".equals(cmd.query()), "detect /cmd");
        assertTrue(ComposerTextUtil.detectCompletionToken("http://a/b", 10) == null, "ignore slash inside url");

        ComposerModels.CompletionMatch file = ComposerTextUtil.detectCompletionToken("查看 @src/ui", 10);
        assertTrue(file != null && "file".equals(file.mode()) && "src/ui".equals(file.query()), "detect @file");
        assertTrue(ComposerTextUtil.detectCompletionToken("contact user@gmail.com", 22) == null, "ignore email address");

        ComposerModels.ReplaceResult rep = ComposerTextUtil.replaceCompletionToken("查看 @src/ui 吧", file, "@src/ui/Main.java ");
        eq(rep.text(), "查看 @src/ui/Main.java  吧", "replace completion token");
        eq(rep.nextCaret(), 21, "replace caret offset");
    }

    private static void testComposerCodecAndDrafts() {
        ComposerModels.SessionModelInfo sm = ComposerCodec.parseSessionModel(
            "{\"provider\":\"claude\",\"model\":\"claude-sonnet-4-6\",\"defaultModel\":\"claude-opus-4-6\","
                + "\"effort\":\"high\",\"effortRun\":\"high\",\"own\":true,"
                + "\"inherited\":{\"provider\":\"claude\",\"model\":\"claude-opus-4-6\",\"effort\":\"medium\"}}");
        eq(sm.provider(), "claude", "session model provider");
        eq(sm.effectiveModelName(), "claude-sonnet-4-6", "session effective model");
        eq(sm.own(), true, "session model own");
        eq(sm.inheritedModel(), "claude-opus-4-6", "inherited model");

        ComposerModels.ModelsCatalog cat = ComposerCodec.parseModelsCatalog(
            "{\"provider\":\"claude\",\"current\":\"claude-sonnet-4-6\",\"defaultModel\":\"claude-opus-4-6\","
                + "\"effort\":\"high\",\"nativeModels\":true,\"effortLevels\":[\"low\",\"medium\",\"high\"],"
                + "\"models\":[{\"id\":\"claude-sonnet-4-6\",\"name\":\"Sonnet 4.6\",\"context_window\":200000,\"input_modalities\":[\"text\",\"image\"]}],"
                + "\"providers\":[{\"id\":\"claude\",\"label\":\"Claude\",\"usable\":true}]}");
        eq(cat.models().size(), 1, "catalog models count");
        eq(cat.models().get(0).supportsImage(), true, "model image modality");
        eq(cat.effortLevels().size(), 3, "effort levels");
        eq(cat.providers().get(0).usable(), true, "provider usable");

        List<ComposerModels.SlashCommandItem> cmds = ComposerCodec.parseSlashCommands(
            "{\"slashCommands\":[{\"name\":\"compact\",\"cat\":\"session\",\"desc\":\"压缩上下文\",\"hint\":\"[主题]\",\"custom\":false}]}");
        eq(cmds.size(), 1, "slash cmd count");
        eq(cmds.get(0).name(), "compact", "slash cmd name");

        ComposerCodec.FilesPage fp = ComposerCodec.parseFilesPage(
            "{\"path\":\"/ws\",\"parent\":\"/\",\"entries\":[{\"name\":\"src\",\"dir\":true,\"size\":0},{\"name\":\"README.md\",\"dir\":false,\"size\":512}]}");
        eq(fp.entries().size(), 2, "files entries count");
        eq(fp.entries().get(0).dir(), true, "dir entry flag");

        ComposerModels.QuotaBrief lq = ComposerCodec.parseLoginQuota(
            "{\"loggedIn\":true,\"limits\":{\"5h\":{\"utilization\":0.84},\"7d\":{\"utilization\":0.32}}}");
        assertTrue(lq.hasData() && lq.warn(), "login quota warn >= 80%");
        eq(lq.shortLabel(), "额度 84%", "login quota max label");

        ComposerModels.QuotaBrief bq = ComposerCodec.parseBillingQuota("{\"balance\":0.42,\"currency\":\"$\"}");
        assertTrue(bq.warn() && bq.shortLabel().contains("0.42"), "billing low balance warn");

        // Draft + 7-day lost slot round-trip
        ComposerModels.AttachmentItem att = new ComposerModels.AttachmentItem("uploads/x.png", "x.png", "image", 2048L, false);
        ComposerModels.LostSlot lost = new ComposerModels.LostSlot("未发出的长文", List.of(att), 1700000000000L, "idem-12345");
        ComposerModels.DraftSlot slot = new ComposerModels.DraftSlot("草稿正文", List.of(att), 1700000001000L, lost);
        Map<String, ComposerModels.DraftSlot> map = new LinkedHashMap<>();
        map.put("sess-1", slot);
        Map<String, ComposerModels.DraftSlot> dec = ComposerCodec.decodeDraftMap(ComposerCodec.encodeDraftMap(map));
        ComposerModels.DraftSlot got = dec.get("sess-1");
        assertTrue(got != null && "草稿正文".equals(got.text()), "draft text roundtrip");
        assertTrue(got.lost() != null && "idem-12345".equals(got.lost().idem()), "lost slot idem roundtrip");
        eq(got.lost().attachments().size(), 1, "lost slot attachments roundtrip");
    }

    private static void testLiveStatusAndPermGuards() {
        String stateJson = "{"
            + "\"type\":\"state\",\"maxParallel\":3,\"provider\":\"claude\",\"model\":\"sonnet\",\"lastSessionId\":\"s1\","
            + "\"runs\":[{"
            + "  \"id\":\"r1\",\"sessionId\":\"s1\",\"text\":\"fix bug\",\"idle\":false,\"sealed\":false,\"permMode\":\"default\","
            + "  \"perms\":["
            + "    {\"id\":\"p1\",\"tool\":\"Bash\",\"input\":{\"command\":\"ls -la\"},"
            + "     \"suggestions\":[{\"type\":\"addRules\",\"rules\":[{\"toolName\":\"Bash\",\"ruleContent\":\"ls:*\"}]},"
            + "                      {\"type\":\"setMode\",\"mode\":\"acceptEdits\"}]},"
            + "    {\"id\":\"p2\",\"tool\":\"Edit\",\"input\":{\"file_path\":\"~/.bashrc\"},\"guard\":{\"cat\":\"userconf\",\"what\":\"用户配置\"}},"
            + "    {\"id\":\"p3\",\"tool\":\"AskUserQuestion\",\"input\":{\"questions\":[{\"question\":\"选哪项？\",\"multiSelect\":true,"
            + "     \"options\":[{\"label\":\"A\",\"description\":\"方案A\"},{\"label\":\"B\"}]}]}},"
            + "    {\"id\":\"p4\",\"tool\":\"ExitPlanMode\",\"input\":{\"plan\":\"1. 改模型\\n2. 跑单测\"}}"
            + "  ],"
            + "  \"bgList\":[{\"id\":\"bg1\",\"type\":\"bash\",\"desc\":\"npm test\",\"progress\":\"running\"}]"
            + "}],"
            + "\"queue\":[{\"id\":\"q1\",\"sessionId\":\"s1\",\"text\":\"顺便修一下 lint\"}],"
            + "\"interrupted\":[{\"id\":\"i1\",\"sessionId\":\"s1\",\"text\":\"上次中断的消息\",\"cause\":\"oom\"}]"
            + "}";
        LiveStatusModels.LiveSnapshot snap = LiveStatusCodec.decodeSnapshotObj(MiniJson.asObj(MiniJson.parse(stateJson)));
        eq(snap.runs().size(), 1, "runs count");
        List<LiveStatusModels.PendingPermInfo> perms = snap.pendingPermsForSession("s1", "");
        eq(perms.size(), 4, "pending perms count");

        LiveStatusModels.PendingPermInfo p1 = perms.get(0);
        LiveStatusModels.PendingPermInfo p2 = perms.get(1);
        LiveStatusModels.PendingPermInfo p3 = perms.get(2);
        LiveStatusModels.PendingPermInfo p4 = perms.get(3);

        assertTrue(p1.isSimpleBatchAllowable() && p1.isQuickAllowable(), "plain Bash perm is simple batch allowable");
        assertTrue(p1.suggestsEdits() && p1.suggestions().contains("Bash(ls:*)"), "perm suggestions decoded");
        assertTrue(p2.hasGuard() && !p2.isSimpleBatchAllowable() && !p2.isQuickAllowable(), "userconf guarded perm excluded from batch/quick");
        assertTrue(p3.isAsk() && !p3.isSimpleBatchAllowable() && p3.questions().size() == 1 && p3.questions().get(0).multiSelect(), "ask_question decoded & excluded from batch");
        assertTrue(p4.isPlan() && !p4.isSimpleBatchAllowable() && p4.detail().contains("改模型"), "ExitPlanMode decoded & excluded from batch");
        assertTrue(!LiveStatusModels.allSimpleBatchAllowable(perms), "mixed perms list fails allSimpleBatchAllowable");
        assertTrue(LiveStatusModels.allSimpleBatchAllowable(List.of(p1)), "pure simple perms list passes allSimpleBatchAllowable");
        assertTrue(snap.runForSession("s1", "") != null, "runForSession resolves s1");
        eq(snap.bgTasksForSession("s1", "").size(), 1, "bg tasks count");
        eq(snap.queueForSession("s1", "").size(), 1, "queue count");
        assertTrue(snap.interruptedForSession("s1") != null && snap.interruptedForSession("s1").canContinue(), "interrupted entry resolved");
        eq(LiveStatusModels.permissionModeLabel("acceptEdits"), "自动接受编辑", "perm mode label");
    }

    private static void testP2StreamEvents() {
        NativeStreamEvent e1 = BlockCodec.decodeStreamEvent(
            "{\"type\":\"hello\",\"boot\":\"b1\",\"cid\":\"c1\",\"busSeq\":9,\"schemaEpoch\":2,\"resume\":false,\"runs\":[{\"id\":\"r1\",\"sessionId\":\"s1\"}]}");
        assertTrue(e1 instanceof NativeStreamEvent.Hello h && h.snapshot().runs().size() == 1, "hello carries snapshot");

        NativeStreamEvent e2 = BlockCodec.decodeStreamEvent(
            "{\"type\":\"tasks\",\"sessionId\":\"s1\",\"tasks\":[{\"id\":\"t1\",\"subject\":\"跑测试\",\"status\":\"in_progress\"}]}");
        assertTrue(e2 instanceof NativeStreamEvent.TasksUpdate tu && tu.tasks().size() == 1 && "跑测试".equals(tu.tasks().get(0).subject()), "tasks event decoded");

        NativeStreamEvent e3 = BlockCodec.decodeStreamEvent("{\"type\":\"perm_mode\",\"mode\":\"plan\"}");
        assertTrue(e3 instanceof NativeStreamEvent.PermModeChanged pm && "plan".equals(pm.mode()), "perm_mode event decoded");

        NativeStreamEvent e4 = BlockCodec.decodeStreamEvent("{\"type\":\"session_model\",\"sessionId\":\"s1\",\"provider\":\"claude\",\"model\":\"opus\"}");
        assertTrue(e4 instanceof NativeStreamEvent.SessionModelChanged sm && "s1".equals(sm.sessionId()), "session_model event decoded");

        NativeStreamEvent e5 = BlockCodec.decodeStreamEvent("{\"type\":\"bookmarks_changed\",\"sessionId\":\"s1\",\"op\":\"add\"}");
        assertTrue(e5 instanceof NativeStreamEvent.BookmarksChanged bc && "s1".equals(bc.sessionId()) && "add".equals(bc.op()), "bookmarks_changed event decoded");
    }

    private static void testDrawerGroupingAndFiltering() {
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 7, 12, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        long now = c.getTimeInMillis();
        long[] bounds = DrawerLogic.localDayBoundaries(now);
        long today = bounds[0], week = bounds[1], month = bounds[2];

        SessionSummary sPin = new SessionSummary("s-pin", "置顶会话", month - 10_000_000L, now, false, 10, "");
        SessionSummary sToday = new SessionSummary("s-today", "今天会话", today + 3_600_000L, 0L, false, 5, "");
        SessionSummary sWeek = new SessionSummary("s-week", "三天前", today - 3L * 86400_000L, 0L, false, 5, "");
        SessionSummary sMonth = new SessionSummary("s-month", "两周前", week - 5L * 86400_000L, 0L, false, 5, "");
        SessionSummary sOld = new SessionSummary("s-old", "上上个月", month - 45L * 86400_000L, 0L, false, 5, "");
        SessionSummary sMisc = new SessionSummary("s-misc", "杂项会话", today + 1000L, 0L, true, 1, "");

        List<DrawerModels.SessionGroup> groups = DrawerLogic.groupSessions(
            List.of(sToday, sMisc, sPin, sWeek, sMonth, sOld), today, week, month);
        eq(groups.size(), 6, "6 groups: pin/today/week/month/older-month/misc");
        eq(groups.get(0).key(), "pin", "first group is pin");
        eq(groups.get(1).key(), "today", "second group is today");
        eq(groups.get(2).key(), "week", "third group is week");
        eq(groups.get(3).key(), "month", "fourth group is month");
        assertTrue(groups.get(4).key().startsWith("m:"), "fifth group is YYYY-M");
        eq(groups.get(5).key(), "misc", "last group is misc");

        LiveStatusModels.ActiveRunInfo newRun = new LiveStatusModels.ActiveRunInfo(
            "r-new", "c", "s-live-new", "正在跑的新会话", "/ws", "", now, false, false, "default", List.of(), List.of());
        List<SessionSummary> merged = DrawerLogic.mergeWithLiveRuns(List.of(sToday), List.of(newRun));
        eq(merged.size(), 2, "mergeWithLiveRuns prepends undisked live run");
        eq(merged.get(0).id(), "s-live-new", "new live session appears first");

        eq(DrawerLogic.filterSessions(List.of(sPin, sToday), "pin", Set.of()).size(), 1, "filter pin");
        eq(DrawerLogic.filterSessions(List.of(sPin, sToday), "live", Set.of("s-today")).size(), 1, "filter live");
    }

    private static void testBookmarkAndSearchJumpLocator() {
        List<UiBlock> blocks = List.of(
            new MsgHeaderBlock("h1", "u:11111111-1111-1111-1111-111111111111", "user", "你", "", false),
            new ParagraphBlock("p1", "u:11111111-1111-1111-1111-111111111111", "user", "body", 0, 0, "", false,
                "帮我查一下 WindowInsetsAnimation 的用法", List.of()),
            new MsgHeaderBlock("h2", "a:22222222-2222-2222-2222-222222222222", "assistant", "助手", "", false),
            new ParagraphBlock("p2", "a:22222222-2222-2222-2222-222222222222", "assistant", "body", 0, 0, "", false,
                "第一段解释", List.of()),
            new ParagraphBlock("p3", "a:22222222-2222-2222-2222-222222222222", "assistant", "body", 0, 0, "", false,
                "第二段核心结论：144Hz 不掉帧", List.of()),
            new MsgFooterBlock("f2", "a:22222222-2222-2222-2222-222222222222", "assistant", "", "第一段解释\n第二段核心结论", false)
        );

        eq(DrawerLogic.extractUuidFromMsgId("a:22222222-2222-2222-2222-222222222222"), "22222222-2222-2222-2222-222222222222", "extract uuid from a:msgId");
        eq(DrawerLogic.extractUuidFromMsgId("live:r1:1"), "", "live msgId yields empty uuid");
        eq(DrawerLogic.findBookmarkBlockIndex(blocks, "22222222-2222-2222-2222-222222222222", 1, ""), 4, "bookmark uuid + para=1 lands on second paragraph");
        eq(DrawerLogic.findBookmarkBlockIndex(blocks, "", 0, "144Hz 不掉帧"), 4, "bookmark fallback by excerpt");
        eq(DrawerLogic.findSearchHitBlockIndex(blocks, "windowinsetsanimation"), 1, "case-insensitive search hit");
    }

    private static void testDrawerCodecAndAgentsLedger() {
        DrawerModels.SearchResultPage sr = DrawerCodec.parseSearchResults(
            "{\"q\":\"insets\",\"total\":1,\"results\":[{\"id\":\"s1\",\"title\":\"键盘优化\",\"snippet\":\"...WindowInsets...\",\"count\":3,\"inTitle\":false,\"mtime\":123}]}");
        eq(sr.results().size(), 1, "search hit parsed");
        eq(sr.results().get(0).count(), 3, "search hit count");

        DrawerModels.TrashPage tp = DrawerCodec.parseTrashPage(
            "{\"keepDays\":30,\"items\":[{\"id\":\"s-del\",\"title\":\"旧会话\",\"deletedAt\":1000,\"size\":4096}]}");
        eq(tp.keepDays(), 30, "trash keepDays");
        eq(tp.items().size(), 1, "trash item count");

        List<DrawerModels.BookmarkItem> bms = DrawerCodec.parseBookmarks(
            "{\"items\":[{\"id\":\"bm1\",\"sid\":\"s1\",\"title\":\"T\",\"uuid\":\"u1\",\"off\":512,\"para\":2,\"role\":\"assistant\",\"excerpt\":\"摘录\"}]}");
        eq(bms.size(), 1, "bookmarks count");
        eq(bms.get(0).off(), 512L, "bookmark byte offset");

        List<DrawerModels.AgentRecord> agents = DrawerCodec.parseAgentsLedger(
            "{\"records\":["
                + "{\"k\":\"spawn\",\"id\":\"ag1\",\"tool\":\"toolu_1\",\"name\":\"research\",\"by\":\"main\",\"depth\":1,\"at\":100},"
                + "{\"k\":\"done\",\"id\":\"ag1\",\"status\":\"done\",\"steps\":7,\"at\":250}"
                + "]}");
        eq(agents.size(), 1, "agent ledger folded");
        eq(agents.get(0).status(), "done", "agent done status");
        eq(agents.get(0).steps(), 7, "agent steps");

        List<DrawerModels.AgentStepItem> steps = DrawerCodec.parseAgentSteps(
            "{\"items\":["
                + "{\"role\":\"tool_use\",\"id\":\"t1\",\"name\":\"read_file\",\"input\":{\"Path\":\"a.java\"}},"
                + "{\"role\":\"tool_result\",\"id\":\"t1\",\"ok\":true,\"text\":\"file content\"},"
                + "{\"role\":\"assistant\",\"id\":\"m1\",\"text\":\"调研结论\"}"
                + "]}");
        eq(steps.size(), 3, "agent steps count");
        eq(steps.get(0).summary(), "a.java", "agent tool_use summary");
        eq(steps.get(2).text(), "调研结论", "agent assistant reply");
    }

    private static void eq(Object actual, Object expected, String msg) {
        assertions++;
        if (actual == null ? expected != null : !actual.equals(expected)) {
            throw new AssertionError(msg + " — expected=[" + expected + "] actual=[" + actual + "]");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        assertions++;
        if (!cond) throw new AssertionError("Assertion failed: " + msg);
    }
}
