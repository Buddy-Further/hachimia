package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.util.List;
import java.util.Map;

/**
 * Batch 06 展示语义、批操作聚合反馈与多公告逐条确认回归（依赖 android.jar + AppConfig 桩）。
 * 覆盖：#10 删除确认文案、#28 杂项批量移入回收站、#29 多条公告逐条确认、N02 批量允许权限聚合提示。
 */
public final class Batch06UiSemanticsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        checks++;
    }

    public static void main(String[] args) {
        testDeleteConfirmSemantics();
        testBatchMiscTrashSemantics();
        testNoticeSequentialDismissSemantics();
        testBatchAllowPermOutcomeSemantics();
        testGlobalStreamDispatchForSidebarEvents();
        testNativeAccentUiPatchPayload();
        System.out.println("PASS Batch06UiSemanticsTest (" + checks + " assertions)");
    }

    private static void testDeleteConfirmSemantics() {
        String userMsg = NativeWorkspaceSessionOps.deleteConfirmMessage("user");
        String botMsg = NativeWorkspaceSessionOps.deleteConfirmMessage("bot");
        check(userMsg.contains("提问") && userMsg.contains("回复保留") && !userMsg.contains("这一轮对话"),
            "#10 user delete confirm states prompt-only and reply preserved: " + userMsg);
        check(botMsg.contains("回复") && botMsg.contains("工具调用"),
            "#10 bot delete confirm states reply and tool calls deleted: " + botMsg);
    }

    private static void testBatchMiscTrashSemantics() {
        var partialBusy = new NativeDrawerClient.BatchTrashResult(
            true, List.of("B"), List.of("A"), List.of("A"), "");
        check(!NativeDrawerController.shouldLeaveCurrentAfterBatchTrash("A", partialBusy),
            "#28 current running session A stays open when only B is in done");
        check(NativeDrawerController.shouldLeaveCurrentAfterBatchTrash("B", partialBusy),
            "#28 current session B switches to new chat when B is in done");
        String busyToast = NativeDrawerController.formatBatchTrashToast(partialBusy);
        check(busyToast.contains("1") && busyToast.contains("正在生成没删") && !busyToast.contains("杂项已移入回收站"),
            "#28 partial busy toast distinguishes deleted vs busy: " + busyToast);

        var partialGone = new NativeDrawerClient.BatchTrashResult(
            true, List.of("B", "C"), List.of("D"), List.of(), "");
        String goneToast = NativeDrawerController.formatBatchTrashToast(partialGone);
        check(goneToast.contains("2") && goneToast.contains("1") && goneToast.contains("不存在"),
            "#28 partial gone toast distinguishes deleted vs missing: " + goneToast);

        var mixed = new NativeDrawerClient.BatchTrashResult(
            true, List.of("B"), List.of("A", "D"), List.of("A"), "");
        String mixedToast = NativeDrawerController.formatBatchTrashToast(mixed);
        check(mixedToast.contains("正在生成没删") && mixedToast.contains("已不存在"),
            "#28 mixed busy+gone toast distinguishes all three counts: " + mixedToast);

        var allOk = new NativeDrawerClient.BatchTrashResult(true, List.of("A", "B"), List.of(), List.of(), "");
        check("杂项已移入回收站".equals(NativeDrawerController.formatBatchTrashToast(allOk)),
            "#28 all-succeeded toast keeps clean success wording");

        var fail = new NativeDrawerClient.BatchTrashResult(false, List.of(), List.of(), List.of(), "HTTP 500");
        check(!NativeDrawerController.shouldLeaveCurrentAfterBatchTrash("A", fail),
            "#28 failed request never switches away from current session");
        check(NativeDrawerController.formatBatchTrashToast(fail).contains("HTTP 500"),
            "#28 failed request surfaces failure reason");
    }

    private static void testNoticeSequentialDismissSemantics() {
        List<String> two = List.of("n1", "n2");
        List<String> afterFirst = NativeWelcomeHelper.remainingAfterDismissFirst(two);
        check(afterFirst.equals(List.of("n2")),
            "#29 dismissing first of two notices keeps second notice queued");
        List<String> afterSecond = NativeWelcomeHelper.remainingAfterDismissFirst(afterFirst);
        check(afterSecond.isEmpty(),
            "#29 dismissing last remaining notice empties list");
        check(NativeWelcomeHelper.remainingAfterDismissFirst(List.of()).isEmpty(),
            "#29 dismissing empty list returns empty safely");

        String multiHead = NativeWelcomeHelper.formatNoticeHead("2026-12-10", "重要通知", 2);
        check("(1/2) 2026-12-10 · 重要通知".equals(multiHead),
            "#29 multi-notice head displays queue indicator: " + multiHead);
        String singleHead = NativeWelcomeHelper.formatNoticeHead("2026-12-10", "第二条", 1);
        check("2026-12-10 · 第二条".equals(singleHead),
            "#29 single-notice head omits queue indicator: " + singleHead);
    }

    private static void testBatchAllowPermOutcomeSemantics() {
        var rOk = new NativeActionClient.SimpleResult(true, 200, "", "");
        var r409 = new NativeActionClient.SimpleResult(false, 409, "already answered", "");
        var r500 = new NativeActionClient.SimpleResult(false, 500, "gateway timeout", "");

        var mixed = NativeWorkspaceComposerRouter.summarizeBatchAllow(List.of(rOk, r409, r500));
        check(mixed.okCount() == 1 && mixed.alreadyHandledCount() == 1 && mixed.failedCount() == 1
                && "gateway timeout".equals(mixed.firstError()),
            "N02 mixed 1 ok + 1 409 + 1 500 counts accurately and ignores 409 as failure");
        String mixedToast = NativeWorkspaceComposerRouter.formatBatchAllowFailureToast(mixed);
        check(mixedToast.contains("已处理 2 项") && mixedToast.contains("1 项允许失败") && mixedToast.contains("gateway timeout"),
            "N02 mixed failure toast aggregates handled & failed counts: " + mixedToast);

        var okAnd409 = NativeWorkspaceComposerRouter.summarizeBatchAllow(List.of(rOk, r409));
        check(okAnd409.failedCount() == 0
                && NativeWorkspaceComposerRouter.formatBatchAllowFailureToast(okAnd409).isEmpty(),
            "N02 ok + 409 yields no error toast");

        var allFail = NativeWorkspaceComposerRouter.summarizeBatchAllow(List.of(r500, new NativeActionClient.SimpleResult(false, 0, "network down", "")));
        String allFailToast = NativeWorkspaceComposerRouter.formatBatchAllowFailureToast(allFail);
        check(allFail.failedCount() == 2 && allFailToast.contains("批量允许失败（2 项）") && allFailToast.contains("gateway timeout"),
            "N02 all-failed batch reports failed count and first error: " + allFailToast);
    }

    private static void testGlobalStreamDispatchForSidebarEvents() {
        check(NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.SessionCreated("s1", "r1", "/ws")),
            "SessionCreated must dispatch globally so sidebar refreshes");
        check(NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.SessionGone("s1")),
            "SessionGone must dispatch globally so permModeTracker and sidebar refresh");
        check(NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.RunLifecycle("run_start", "s1", "r1", false)),
            "RunLifecycle(run_start) dispatches globally");
        check(NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.RunLifecycle("run_end", "s1", "r1", false)),
            "RunLifecycle(run_end) dispatches globally");
        check(NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.Sync(1)),
            "Sync dispatches globally to end SSE replay window");
        check(!NativeChatStreamHelper.needsGlobalDispatch(new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 0, List.of())),
            "PatchBlocks remains view-local without global dispatch");
    }

    private static void testNativeAccentUiPatchPayload() {
        Map<String, Object> resetPatch = NativeUiSyncHelper.buildAccentUiPatch("");
        check(resetPatch.containsKey("accent") && resetPatch.get("accent") == null
                && "{\"accent\":null}".equals(JsonWriter.stringify(resetPatch)),
            "accent reset builds explicit {\"accent\":null} patch to delete accent in /api/ui");
        Map<String, Object> colorPatch = NativeUiSyncHelper.buildAccentUiPatch("#D23A2F");
        check("{\"accent\":\"#d23a2f\"}".equals(JsonWriter.stringify(colorPatch)),
            "valid uppercase accent builds normalized lowercase /api/ui patch");
        Map<String, Object> invalidPatch = NativeUiSyncHelper.buildAccentUiPatch("not-a-color");
        check("{\"accent\":null}".equals(JsonWriter.stringify(invalidPatch)),
            "malformed accent falls back to null delete patch");
    }
}
