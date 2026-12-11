package ha.chi.mia.ui.model;

/** 权限确认卡块（支持增量决议状态回填）。 */
public record PermCardBlock(
    String blockId,
    String msgId,
    String role,
    String permId,
    String toolName,
    String summary,
    String detail,
    String decision,
    boolean resolved
) implements UiBlock {
    public PermCardBlock {
        blockId = UiBlock.safe(blockId);
        msgId = UiBlock.safe(msgId);
        role = UiBlock.safe(role);
        permId = UiBlock.safe(permId);
        toolName = UiBlock.safe(toolName);
        summary = UiBlock.safe(summary);
        detail = UiBlock.safe(detail);
        decision = UiBlock.safe(decision);
    }

    @Override public String blockType() { return "perm_card"; }

    @Override
    public String fallbackPlainText() {
        String st = resolved ? ("[" + decision + "] ") : "[待确认] ";
        return st + toolName + (summary.isEmpty() ? "" : ("：" + summary));
    }

    public PermCardBlock withDecision(String nextDecision, boolean nextResolved) {
        return new PermCardBlock(
            blockId, msgId, role, permId, toolName, summary, detail,
            nextDecision != null ? nextDecision : decision,
            nextResolved
        );
    }
}
