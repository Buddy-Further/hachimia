package ha.chi.mia.ui.shell;

import android.view.View;
import android.view.ViewGroup;

import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.TableBlock;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.widgets.BlockShellFrame;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 仅 dev 包真机压测数据集与辅助统计器（供 NativePerfBench 使用，严禁含业务写操作）。
 */
final class NativePerfBenchFixtures {
    static final String HUGE_TG_ID = "bench-tg-50";

    private NativePerfBenchFixtures() {}

    static List<UiBlock> buildDenseConversation() {
        List<UiBlock> list = new ArrayList<>(140);
        for (int turn = 0; turn < 12; turn++) {
            String um = "bm-u-" + turn;
            String am = "bm-a-" + turn;
            list.add(new ParagraphBlock("bu-" + turn, um, "user", "body", 0, 0, "", false,
                "第 " + (turn + 1) + " 轮压测提问：请分析 RecyclerView 144Hz 滚动掉帧、代码块高亮与超大工具组展开卡顿原因，并给出真机可复现的验证步骤。",
                List.of()));
            list.add(new MsgFooterBlock("buf-" + turn, um, "user", "", "user copy", false));
            list.add(new MsgHeaderBlock("bah-" + turn, am, "assistant", "Antigravity", "28.4s", false));

            if (turn == 11) {
                list.add(buildHugeToolGroup(HUGE_TG_ID, am, 50));
            } else if (turn % 2 == 0) {
                list.add(buildHugeToolGroup("btg-" + turn, am, 20));
            }

            list.add(new ParagraphBlock("bh-" + turn, am, "assistant", "heading", 2, 0, "", false,
                "性能剖析 #" + (turn + 1) + "：主线程排版与 View 膨胀定位", List.of()));

            String bodyText = "在 120Hz/144Hz 高刷平板上，单帧预算仅 6.94ms~8.33ms。"
                + "使用 PrecomputedText 后台预热与 BREAK_STRATEGY_SIMPLE 断行可显著降低 ParagraphTextView.onMeasure 耗时，"
                + "同时避免 ToolStepViewHelper 预建大量隐藏子视图，查看文档 https://example.com/perf/" + turn + " 获取详情。";
            int codeS = bodyText.indexOf("PrecomputedText");
            int codeE = codeS + "PrecomputedText".length();
            int boldS = bodyText.indexOf("6.94ms~8.33ms");
            int boldE = boldS + "6.94ms~8.33ms".length();
            int linkS = bodyText.indexOf("https://");
            int linkE = bodyText.indexOf(" 获取详情");
            List<InlineSpan> spans = List.of(
                new InlineSpan(boldS, boldE, "bold", ""),
                new InlineSpan(codeS, codeE, "code", ""),
                new InlineSpan(linkS, linkE, "link", "https://example.com/perf/" + turn)
            );
            list.add(new ParagraphBlock("bp1-" + turn, am, "assistant", "body", 0, 0, "", false, bodyText, spans));
            list.add(new ParagraphBlock("bq-" + turn, am, "assistant", "quote", 0, 0, "", false,
                "引用指标：当折叠工具组与防爆舱预建过多 GONE 视图时，ViewRootImpl 布局遍历与 GPU 指令提交均会线性放大。",
                List.of()));

            if (turn % 3 == 0) {
                list.add(new CodeBlock("bc-" + turn, am, "assistant", "java", buildSampleJavaCode(turn),
                    List.of(), true, 32, false));
            }
            if (turn % 4 == 1) {
                list.add(buildSampleTable("bt-" + turn, am));
            }
            list.add(new DividerBlock("bd-" + turn, am, "assistant"));
            list.add(new MsgFooterBlock("baf-" + turn, am, "assistant", "", "copy " + turn, false));
        }
        return list;
    }

    static ToolGroupBlock buildHugeToolGroup(String blockId, String msgId, int stepCount) {
        List<ToolEntry> entries = new ArrayList<>(stepCount);
        for (int i = 0; i < stepCount; i++) {
            int kind = i % 5;
            if (kind == 0) {
                // 故意混入截断 JSON inputPreview，回归测试 ToolStepBatchHelper 不得触发 [降级: tool_group]
                String truncJson = "{\"Path\":\"/data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java\",\"Replacement\":\"long truncated content without closing quote...";
                entries.add(new ToolEntry(blockId + "-e" + i, "tool", "edit_file",
                    "修改 ToolStepViewHelper.java", truncJson, "ok", "done"));
            } else if (kind == 1 || kind == 2) {
                String readJson = "{\"Path\":\"/ws/android/java/ha/chi/mia/ui/shell/NativeChatView.java\",\"StartLine\":1,\"EndLine\":200}";
                entries.add(new ToolEntry(blockId + "-e" + i, "tool", "read_file",
                    "读取 NativeChatView.java", readJson, "Showing lines 1-200", "done"));
            } else if (kind == 3) {
                entries.add(new ToolEntry(blockId + "-e" + i, "tool", "run_command",
                    "运行门禁检查 #" + i, "{\"CommandLine\":\"sh scripts/java-tests.sh\"}",
                    "Command exited with code 0.\nALL PASS", "done"));
            } else {
                entries.add(new ToolEntry(blockId + "-e" + i, "thinking", "thinking",
                    "思考过程 128 字", "", "正在核对 144Hz 帧预算与 ViewHolder 复用池状态。", "done"));
            }
        }
        return new ToolGroupBlock(blockId, msgId, "assistant",
            stepCount + " 个步骤", "读取 · 修改 · 运行命令", "done", false, entries);
    }

    static List<SessionSummary> buildDrawerSessions(int count) {
        List<SessionSummary> out = new ArrayList<>(count);
        long now = System.currentTimeMillis();
        for (int i = 0; i < count; i++) {
            long ageMs = i < 8 ? (i * 60_000L) : (i < 24 ? (90_000_000L + i * 60_000L) : (350_000_000L + i * 60_000L));
            out.add(new SessionSummary("bs-" + i, "压测会话 #" + (i + 1) + " 原生端流畅度与渲染优化验证",
                now - ageMs, 0L, i < 2, 12 + i, ""));
        }
        return out;
    }

    static ChatState stateOf(long seq, List<UiBlock> blocks, boolean streaming, Set<String> expandedTools) {
        return new ChatState(
            1L, "bench-session", "Bench", "/ws", 1,
            blocks, List.of(), Map.of(),
            "0:0", false, false, false,
            streaming, true, "",
            expandedTools == null ? Collections.emptySet() : expandedTools,
            seq, 0L, 0
        );
    }

    static int countViews(View root) {
        if (root == null) return 0;
        int total = 1;
        if (root instanceof ViewGroup vg) {
            for (int i = 0, n = vg.getChildCount(); i < n; i++) {
                total += countViews(vg.getChildAt(i));
            }
        }
        return total;
    }

    static int countTrippedFallbacks(View root) {
        if (root == null) return 0;
        int tripped = (root instanceof BlockShellFrame bsf && bsf.isTripped()) ? 1 : 0;
        if (root instanceof ViewGroup vg) {
            for (int i = 0, n = vg.getChildCount(); i < n; i++) {
                tripped += countTrippedFallbacks(vg.getChildAt(i));
            }
        }
        return tripped;
    }

    static BlockHostCallbacks makeCallbacks(Set<String> expandedGroups) {
        Set<String> expandedSteps = new HashSet<>();
        return new BlockHostCallbacks() {
            @Override public void onCopyText(String text, String label) {}
            @Override public void onLinkClick(String url) {}
            @Override public void onImageClick(ImageBlock block) {}
            @Override public void onMathCardClick(MathBlock block) {}
            @Override public void onToggleToolGroup(String blockId) {}
            @Override public void onLongPressMessage(String msgId) {}
            @Override public boolean isToolGroupExpanded(String blockId) { return expandedGroups.contains(blockId); }
            @Override public int getCodeScrollX(String blockId) { return 0; }
            @Override public void saveCodeScrollX(String blockId, int scrollX) {}
            @Override public boolean isToolStepExpanded(String entryId) { return expandedSteps.contains(entryId); }
            @Override public void setToolStepExpanded(String entryId, boolean expanded) {
                if (expanded) expandedSteps.add(entryId); else expandedSteps.remove(entryId);
            }
        };
    }

    private static String buildSampleJavaCode(int seed) {
        StringBuilder sb = new StringBuilder();
        sb.append("public final class FrameBudgetSample").append(seed).append(" {\n");
        for (int i = 0; i < 28; i++) {
            sb.append("    private static final int METRIC_").append(i).append(" = ").append(i * 17 + seed)
              .append("; // 144Hz budget check\n");
        }
        sb.append("    public static double ms(long ns) { return ns / 1_000_000.0; }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static TableBlock buildSampleTable(String blockId, String msgId) {
        List<List<String>> rows = new ArrayList<>(8);
        for (int r = 0; r < 8; r++) {
            rows.add(List.of("场景 #" + (r + 1), "3." + r + "ms", "6." + r + "ms", "144Hz PASS", "0 降级"));
        }
        return new TableBlock(blockId, msgId, "assistant",
            List.of("测试项", "p50", "p95", "状态", "防爆舱"),
            rows, List.of("left", "right", "right", "center", "center"));
    }
}
