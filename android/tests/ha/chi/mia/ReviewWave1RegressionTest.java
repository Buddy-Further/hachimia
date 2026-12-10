package ha.chi.mia;

import ha.chi.mia.ui.chat.core.ChatViewTypes;
import ha.chi.mia.ui.files.WorkspaceFilesController;
import ha.chi.mia.ui.model.BlockReducer;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.NativeStreamEvent;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.theme.UserFontStore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 波次 1 高危崩溃与数据安全纯逻辑回归测试：
 * - W1-04: BlockReducerHelper.applyBatch 清空尾/中消息后同批重插等价于逐条 applyEvent（零越界）
 * - W1-05: ChatViewTypes 含 null 块邻域/差分扫描零 NPE
 * - W1-08: WorkspaceFilesController.isCurrentTreeRow 拒绝旧目录行事件
 * - W1-09: DevBridgeClient 仅对 GET/HEAD 只读方法自动重试，写请求绝不自动重发
 * - W1-10: UserFontStore.replaceFileAtomically 原子覆盖且失败时不删原件
 */
public final class ReviewWave1RegressionTest {
    private static int checks = 0;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static ParagraphBlock para(String bid, String mid, String role, String text) {
        return new ParagraphBlock(bid, mid, role, "body", 0, 0, "", false, text, List.of());
    }

    private static BlockReducer.Document applySequential(
        BlockReducer.Document doc, List<NativeStreamEvent> events, int dropped
    ) {
        BlockReducer.Document cur = doc;
        for (NativeStreamEvent ev : events) cur = BlockReducer.applyEvent(cur, ev, dropped);
        return cur;
    }

    private static void testBatchClearAndReinsertEquivalence() {
        UiBlock m0 = para("m0:0", "m0", "assistant", "first");
        UiBlock m1 = para("m1:0", "m1", "assistant", "tail");
        UiBlock m2 = para("m2:0", "m2", "assistant", "last");

        // 1) 清空尾消息后，同批再从 0 插入新块（原实现 buf.get(buf.size()) 越界崩溃）
        BlockReducer.Document tailDoc = new BlockReducer.Document(1, List.of(m0, m1), null);
        UiBlock m1New = para("m1:0", "m1", "assistant", "tail-reborn");
        List<NativeStreamEvent> tailEvents = List.of(
            new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 1, List.of()),
            new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 0, List.of(m1New))
        );
        BlockReducer.Document seqTail = applySequential(tailDoc, tailEvents, 0);
        BlockReducer.Document batTail = BlockReducer.applyBatch(tailDoc, tailEvents, 0);
        check(seqTail.equals(batTail), "tail clear + reinsert batch must match sequential Document");
        check(batTail.blocks().size() == 2 && batTail.blocks().get(1).equals(m1New), "tail reborn at end");

        // 2) 清空中间消息后，同批再插入：批量与逐条位置必须严格一致（均追加至尾部）
        BlockReducer.Document midDoc = new BlockReducer.Document(1, List.of(m0, m1, m2), null);
        List<NativeStreamEvent> midEvents = List.of(
            new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 1, List.of()),
            new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 0, List.of(m1New))
        );
        BlockReducer.Document seqMid = applySequential(midDoc, midEvents, 0);
        BlockReducer.Document batMid = BlockReducer.applyBatch(midDoc, midEvents, 0);
        check(seqMid.equals(batMid), "middle clear + reinsert batch must match sequential Document");

        // 3) ResetMsg 清空尾消息后同批再 PatchBlocks
        List<NativeStreamEvent> resetEvents = List.of(
            new NativeStreamEvent.ResetMsg("s1", "r1", "m1", 1, List.of()),
            new NativeStreamEvent.PatchBlocks("s1", "r1", "m1", 1, 0, 0, List.of(m1New))
        );
        BlockReducer.Document seqReset = applySequential(tailDoc, resetEvents, 0);
        BlockReducer.Document batReset = BlockReducer.applyBatch(tailDoc, resetEvents, 0);
        check(seqReset.equals(batReset), "ResetMsg empty + PatchBlocks batch must match sequential Document");
    }

    private static void testChatViewTypesNullSafety() {
        ImageBlock img = new ImageBlock("i1", "u1", "user", "/a.png", "", "a.png", 10, 10, false);
        ParagraphBlock u1 = para("p1", "u1", "user", "hi");
        ParagraphBlock u2 = para("p2", "u1", "user", "there");

        List<UiBlock> withNulls = new ArrayList<>(Arrays.asList(null, img, null, u1, u2, null));
        int imgFlags = ChatViewTypes.computeUserBubbleGroupFlags(withNulls, 1);
        check(imgFlags == 0, "null neighbors around ImageBlock must not NPE");
        int u1Flags = ChatViewTypes.computeUserBubbleGroupFlags(withNulls, 3);
        check(u1Flags != 0, "u1 joins next u2 even with null neighbors");

        List<UiBlock> prev = new ArrayList<>(Arrays.asList(null, u1, null));
        List<UiBlock> next = new ArrayList<>(Arrays.asList(null, u1, u2, null));
        List<Integer> changed = ChatViewTypes.collectChangedUserBubbleIndices(prev, next, false, -1, 0);
        check(changed.contains(1), "collectChangedUserBubbleIndices tolerates null entries without NPE");
    }

    private static void testWorkspaceRowGenerationGuard() {
        check(WorkspaceFilesController.isCurrentTreeRow(5L, 5L, true), "matching gen + present row accepted");
        check(!WorkspaceFilesController.isCurrentTreeRow(4L, 5L, true), "stale directory gen rejected");
        check(!WorkspaceFilesController.isCurrentTreeRow(5L, 5L, false), "row missing from current tree rejected");
    }

    private static void testDevBridgeWriteRetryPolicy() {
        check(DevBridgeClient.isReadOnlyMethod("GET"), "GET is read-only");
        check(DevBridgeClient.isReadOnlyMethod("head"), "HEAD is read-only");
        check(!DevBridgeClient.isReadOnlyMethod("POST"), "POST is not read-only");
        check(!DevBridgeClient.isReadOnlyMethod("DELETE"), "DELETE is not read-only");
        check(!DevBridgeClient.isReadOnlyMethod("PUT"), "PUT is not read-only");

        check(DevBridgeClient.shouldAutoRetry(true, "GET", 0, false), "bridge GET retries IO failure");
        check(DevBridgeClient.shouldAutoRetry(true, "GET", 401, false), "bridge GET retries 401");
        check(!DevBridgeClient.shouldAutoRetry(true, "GET", 0, true), "GET skips retry on readTimeout");
        check(!DevBridgeClient.shouldAutoRetry(true, "POST", 0, false), "POST must NEVER auto-retry on IO failure");
        check(!DevBridgeClient.shouldAutoRetry(true, "POST", 401, false), "POST must NEVER auto-retry on 401");
        check(!DevBridgeClient.shouldAutoRetry(true, "DELETE", 0, false), "DELETE must NEVER auto-retry on IO failure");
        check(!DevBridgeClient.shouldAutoRetry(true, "DELETE", 403, false), "DELETE must NEVER auto-retry on 403");

        // P4 单包模式（bridgeOnly == false）：只读 GET/HEAD 允许对 0/401/403 自动重证并重试；POST/DELETE/PUT 与 readTimeout 绝不重试
        check(DevBridgeClient.shouldAutoRetry(false, "GET", 0, false), "P4 single-APK GET retries IO failure");
        check(DevBridgeClient.shouldAutoRetry(false, "GET", 401, false), "P4 single-APK GET retries 401");
        check(DevBridgeClient.shouldAutoRetry(false, "GET", 403, false), "P4 single-APK GET retries 403");
        check(DevBridgeClient.shouldAutoRetry(false, "HEAD", 0, false), "P4 single-APK HEAD retries IO failure");
        check(DevBridgeClient.shouldAutoRetry(false, "HEAD", 401, false), "P4 single-APK HEAD retries 401");
        check(DevBridgeClient.shouldAutoRetry(false, "HEAD", 403, false), "P4 single-APK HEAD retries 403");
        check(!DevBridgeClient.shouldAutoRetry(false, "GET", 500, false), "P4 single-APK GET skips retry on 500");
        check(!DevBridgeClient.shouldAutoRetry(false, "GET", 0, true), "P4 single-APK GET skips retry on readTimeout");
        check(!DevBridgeClient.shouldAutoRetry(false, "HEAD", 401, true), "P4 single-APK HEAD skips retry on readTimeout");
        check(!DevBridgeClient.shouldAutoRetry(false, "POST", 0, false), "P4 single-APK POST must NEVER auto-retry on IO failure");
        check(!DevBridgeClient.shouldAutoRetry(false, "POST", 401, false), "P4 single-APK POST must NEVER auto-retry on 401");
        check(!DevBridgeClient.shouldAutoRetry(false, "POST", 403, false), "P4 single-APK POST must NEVER auto-retry on 403");
        check(!DevBridgeClient.shouldAutoRetry(false, "DELETE", 0, false), "P4 single-APK DELETE must NEVER auto-retry on IO failure");
        check(!DevBridgeClient.shouldAutoRetry(false, "DELETE", 401, false), "P4 single-APK DELETE must NEVER auto-retry on 401");
        check(!DevBridgeClient.shouldAutoRetry(false, "DELETE", 403, false), "P4 single-APK DELETE must NEVER auto-retry on 403");
        check(!DevBridgeClient.shouldAutoRetry(false, "PUT", 0, false), "P4 single-APK PUT must NEVER auto-retry on IO failure");
        check(!DevBridgeClient.shouldAutoRetry(false, "PUT", 401, false), "P4 single-APK PUT must NEVER auto-retry on 401");
        check(!DevBridgeClient.shouldAutoRetry(false, "PUT", 403, false), "P4 single-APK PUT must NEVER auto-retry on 403");
    }

    private static void testUserFontAtomicReplace() throws IOException {
        File dir = Files.createTempDirectory("hachimia-font-atomic-").toFile();
        try {
            File target = new File(dir, "abcdef012345.font");
            Files.writeString(target.toPath(), "ORIGINAL_FONT_BYTES", StandardCharsets.UTF_8);

            // 失败路径：tmp 不存在时绝不能先删掉原 target
            File missingTmp = new File(dir, "missing.sfnt.tmp");
            boolean failed = false;
            try {
                UserFontStore.replaceFileAtomically(missingTmp, target);
            } catch (IOException expected) {
                failed = true;
            }
            check(failed, "replaceFileAtomically throws when tmp is missing");
            check(target.isFile(), "original font file MUST remain intact when replace fails");
            check("ORIGINAL_FONT_BYTES".equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                "original font content preserved on failure");

            // 成功路径：原子替换为新内容且 tmp 不残留
            File goodTmp = new File(dir, "good.sfnt.tmp");
            Files.writeString(goodTmp.toPath(), "UNPACKED_SFNT_BYTES", StandardCharsets.UTF_8);
            File out = UserFontStore.replaceFileAtomically(goodTmp, target);
            check(target.equals(out), "returns target file");
            check(!goodTmp.exists(), "tmp moved cleanly");
            check("UNPACKED_SFNT_BYTES".equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                "target replaced atomically with unpacked content");
        } finally {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            dir.delete();
        }
    }

    public static void main(String[] args) throws Exception {
        testBatchClearAndReinsertEquivalence();
        testChatViewTypesNullSafety();
        testWorkspaceRowGenerationGuard();
        testDevBridgeWriteRetryPolicy();
        testUserFontAtomicReplace();
        System.out.println("PASS ReviewWave1RegressionTest (" + checks + " checks)");
    }
}
