package ha.chi.mia.ui.widgets;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * PermCardBinder 内容键、文案映射与按 (runId, permId) 归属的在途提交状态助手。
 */
public final class PermCardStateHelper {
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<>());

    private PermCardStateHelper() {}

    public static String submitKey(String runId, String permId) {
        return (runId == null ? "" : runId) + "|" + (permId == null ? "" : permId);
    }

    public static boolean markSubmitting(String runId, String permId) {
        if (permId == null || permId.isEmpty()) return false;
        return IN_FLIGHT.add(submitKey(runId, permId));
    }

    public static boolean isSubmitting(String runId, String permId) {
        if (permId == null || permId.isEmpty()) return false;
        if (IN_FLIGHT.contains(submitKey(runId, permId))) return true;
        return runId != null && !runId.isEmpty() && IN_FLIGHT.contains(submitKey("", permId));
    }

    public static void clearSubmitting(String runId, String permId) {
        if (permId == null || permId.isEmpty()) return;
        IN_FLIGHT.remove(submitKey(runId, permId));
        IN_FLIGHT.remove(submitKey("", permId));
    }

    public static void clearAllForTest() { IN_FLIGHT.clear(); }

    public static String buildRenderKey(
        PermCardBlock block, LiveStatusModels.PendingPermInfo live, boolean denyOpen, boolean submitting, NativeTheme theme
    ) {
        StringBuilder sb = new StringBuilder(192);
        sb.append(block.permId()).append('|').append(block.toolName()).append('|');
        if (live == null) {
            sb.append("basic");
        } else {
            sb.append(live.runId()).append('|').append(live.hasGuard()).append('|')
                .append(live.guardCat()).append('|').append(live.guardWhat()).append('|')
                .append(live.suggestsEdits()).append('|').append(live.answersUnsupported()).append('|');
            List<String> sugs = live.suggestions();
            sb.append(sugs.size()).append('[');
            for (int i = 0; i < sugs.size(); i++) {
                if (i > 0) sb.append('\u001f');
                sb.append(sugs.get(i));
            }
            sb.append("]|");
            List<LiveStatusModels.PermQuestion> qs = live.questions();
            sb.append(qs.size()).append('[');
            for (int i = 0; i < qs.size(); i++) {
                LiveStatusModels.PermQuestion q = qs.get(i);
                if (i > 0) sb.append('\u001e');
                sb.append(q.question()).append(':').append(q.multiSelect()).append('(');
                List<LiveStatusModels.PermOption> opts = q.options();
                for (int j = 0; j < opts.size(); j++) {
                    LiveStatusModels.PermOption o = opts.get(j);
                    if (j > 0) sb.append('\u001f');
                    sb.append(o.label()).append('=').append(o.description());
                }
                sb.append(')');
            }
            sb.append(']');
        }
        sb.append('|').append(denyOpen).append('|').append(submitting).append('|').append(System.identityHashCode(theme));
        if (theme != null) {
            sb.append('|').append(theme.skin).append('|').append(theme.dark)
                .append('|').append(theme.fontScale).append('|').append(theme.useSerif);
        }
        return sb.toString();
    }

    public static String resolveDecisionLabel(String dec, boolean isPlan, boolean isAsk, String baseTool) {
        if ("UserConfig".equals(baseTool)) {
            if ("allow".equals(dec) || "allow_always".equals(dec)) return NativeTheme.t("✓ 已保留");
            return "interrupt".equals(dec) ? NativeTheme.t("↩ 已撤销并停止") : NativeTheme.t("↩ 已撤销");
        }
        return switch (dec) {
            case "allow" -> isPlan ? NativeTheme.t("✓ 已批准计划") : isAsk ? NativeTheme.t("✓ 已回答") : NativeTheme.t("✓ 已允许");
            case "allow_always" -> NativeTheme.t("✓ 已允许（始终）");
            case "expired" -> NativeTheme.t("超时");
            case "interrupt" -> NativeTheme.t("✗ 已拒绝并停止");
            case "cancel" -> NativeTheme.t("已撤回");
            case "stopped" -> NativeTheme.t("已停止（这一轮结束了）");
            case "gone" -> NativeTheme.t("已失效");
            default -> isPlan ? NativeTheme.t("↩ 已退回修改") : NativeTheme.t("✗ 已拒绝");
        };
    }

    public static String guardDescription(String cat) {
        if ("userconf".equals(cat)) return NativeTheme.t("非本人改动请选「撤销」（还原配置并结束残留进程，新文件移入隔离目录）；本人改动选「保留」。");
        if ("error".equals(cat)) return NativeTheme.t("安全检查异常，若不确定操作内容建议拒绝。");
        if ("project".equals(cat)) return NativeTheme.t("项目配置将直接运行本地程序；来源不明请选「不加载」（不影响正常对话），允许后变更时再询问。");
        return NativeTheme.t("若非你主动要求，可能是网页或文件中的注入指令，建议拒绝。允许后本轮同类操作不再询问。");
    }

    public static String normalizeBaseTool(String tool) {
        String s = tool == null ? "" : tool.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("run ")) s = s.substring(4).trim();
        int paren = s.lastIndexOf('(');
        return (paren > 0 && s.endsWith(")")) ? s.substring(0, paren).trim() : s;
    }

    public static boolean isPlanTool(String bt) { return "ExitPlanMode".equals(bt) || "exit_plan_mode".equals(bt); }
    public static boolean isAskTool(String bt) { return "AskUserQuestion".equals(bt) || "ask_question".equals(bt); }
    public static boolean canSubmitAskAnswers(boolean isAsk, LiveStatusModels.PendingPermInfo live) {
        return isAsk && live != null && !live.answersUnsupported();
    }
    public static String askDegradedNotice(LiveStatusModels.PendingPermInfo live) {
        if (live == null || !live.answersUnsupported()) return "";
        return NativeTheme.t("当前 ACP 权限通道不支持回传提问答案，请只确认是否允许调用，或在对话中直接回复。");
    }

    public static String compactArg(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replaceAll("\\s+", " ").trim();
        return s.length() > 90 ? s.substring(0, 90) : s;
    }

    public static String buildDiffString(String oldS, String newS) {
        StringBuilder b = new StringBuilder();
        if (!oldS.isEmpty()) for (String l : oldS.split("\n", -1)) b.append("- ").append(l).append('\n');
        if (!newS.isEmpty()) {
            String[] nl = newS.split("\n", -1);
            for (int i = 0; i < Math.min(nl.length, 24); i++) b.append("+ ").append(nl[i]).append('\n');
        }
        return b.toString().trim();
    }

    public static String firstStr(Map<String, Object> m, String... keys) {
        for (String k : keys) { String v = MiniJson.str(m, k, ""); if (!v.isEmpty()) return v; }
        return "";
    }
}
