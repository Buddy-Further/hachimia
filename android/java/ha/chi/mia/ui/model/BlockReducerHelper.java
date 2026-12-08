package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 纯 JVM 块归约辅助器（从 BlockReducer 拆分：单块补丁合并、post-run_end sub_done/ag:done 工具组状态收口）。
 */
public final class BlockReducerHelper {
    private BlockReducerHelper() {}

    public static List<UiBlock> applySubDoneToToolGroups(
        List<UiBlock> blocks,
        String targetId,
        String targetStatus
    ) {
        return applySubDoneToToolGroups(blocks, targetId, "", targetStatus, "");
    }

    public static List<UiBlock> applySubDoneToToolGroups(
        List<UiBlock> blocks,
        String toolId,
        String altId,
        String targetStatus,
        String fallbackOutput
    ) {
        if (blocks == null || blocks.isEmpty()) return blocks;
        String t1 = UiBlock.safe(toolId);
        String t2 = UiBlock.safe(altId);
        if (t1.isEmpty() && t2.isEmpty()) return blocks;
        String nextStatus = (targetStatus == null || targetStatus.isEmpty()) ? "done" : targetStatus;
        String extraOut = fallbackOutput == null ? "" : fallbackOutput;

        List<UiBlock> out = null;
        for (int i = 0; i < blocks.size(); i++) {
            UiBlock b = blocks.get(i);
            if (!(b instanceof ToolGroupBlock tg) || tg.items().isEmpty()) continue;

            List<ToolEntry> curItems = tg.items();
            List<ToolEntry> nextItems = null;
            for (int j = 0; j < curItems.size(); j++) {
                ToolEntry e = curItems.get(j);
                if (!matchesId(e.id(), t1, t2) || !isPendingStatus(e.status())) continue;
                if (nextItems == null) nextItems = new ArrayList<>(curItems);
                String nextOut = e.outputPreview().isEmpty() && !extraOut.isEmpty()
                    ? extraOut
                    : e.outputPreview();
                nextItems.set(j, new ToolEntry(
                    e.id(), e.kind(), e.name(), e.summary(),
                    e.inputPreview(), nextOut, nextStatus
                ));
            }
            if (nextItems == null) continue;

            if (out == null) out = new ArrayList<>(blocks);
            String groupStatus = ToolGroupBlock.computeGroupStatus(nextItems);
            out.set(i, new ToolGroupBlock(
                tg.blockId(), tg.msgId(), tg.role(), tg.title(), tg.summary(),
                groupStatus, tg.expanded(), nextItems
            ));
        }
        return out != null ? out : blocks;
    }

    static BlockReducer.Document applySubDone(BlockReducer.Document doc, NativeStreamEvent.SubDoneEvent sub) {
        String st = normalizeStatus(sub.status(), sub.ok());
        String fallbackOut = !sub.error().isEmpty() ? sub.error() : sub.summary();
        List<UiBlock> next = applySubDoneToToolGroups(doc.blocks(), sub.toolId(), sub.id(), st, fallbackOut);
        if (next == doc.blocks()) return doc;
        return new BlockReducer.Document(doc.schemaEpoch(), next, doc.toolResults());
    }

    static BlockReducer.Document applyAgDone(BlockReducer.Document doc, NativeStreamEvent.AgEvent ag) {
        if (!ag.by().isEmpty() && !"main".equals(ag.by())) return doc;
        String keyId = !ag.id().isEmpty() ? ag.id() : ag.name();
        if (keyId.isEmpty()) return doc;

        String st = normalizeStatus(ag.status(), true);
        List<UiBlock> updatedBlocks = applySubDoneToToolGroups(doc.blocks(), ag.id(), "", st, "");
        String blockId = "ag_mark:" + keyId;
        String dispName = ag.name().isEmpty() ? keyId : ag.name();
        String suffix = "done".equals(st) ? "完成"
            : (("stopped".equals(st) || "cancelled".equals(st)) ? "已停止" : "失败");
        AgMarkBlock mark = new AgMarkBlock(blockId, blockId, "assistant", dispName, st, "← " + dispName + " " + suffix);

        List<UiBlock> list = new ArrayList<>(updatedBlocks);
        for (int i = 0; i < list.size(); i++) {
            UiBlock cur = list.get(i);
            if (blockId.equals(cur.blockId()) || (cur instanceof AgMarkBlock && cur.blockId().endsWith(":" + keyId))) {
                list.set(i, new AgMarkBlock(cur.blockId(), cur.msgId(), cur.role(), dispName, st, mark.text()));
                return new BlockReducer.Document(doc.schemaEpoch(), list, doc.toolResults());
            }
        }
        list.add(mark);
        return new BlockReducer.Document(doc.schemaEpoch(), list, doc.toolResults());
    }

    static UiBlock patchBlock(UiBlock cur, Map<String, Object> patch) {
        if (patch == null || patch.isEmpty()) return cur;
        if (cur instanceof ToolGroupBlock tg) {
            Object rawTr = patch.get("toolResult");
            if (rawTr instanceof Map<?, ?>) {
                Map<String, Object> tr = MiniJson.asObj(rawTr);
                String tid = MiniJson.str(tr, "id", "");
                ToolResultPatch trp = new ToolResultPatch(
                    tid,
                    MiniJson.bool(tr, "ok", true),
                    MiniJson.bool(tr, "cancelled", false),
                    MiniJson.str(tr, "text", "")
                );
                return tg.applyToolResults(Map.of(tid, trp));
            }
            List<Map<String, Object>> epMaps = null;
            Object rawEps = patch.get("entryPatches");
            if (rawEps instanceof List<?> list) {
                epMaps = new ArrayList<>(list.size());
                for (Object o : list) {
                    if (o instanceof Map<?, ?>) epMaps.add(MiniJson.asObj(o));
                }
            } else if (patch.get("entryPatch") instanceof Map<?, ?>) {
                epMaps = List.of(MiniJson.asObj(patch.get("entryPatch")));
            }
            if (epMaps != null) {
                ToolGroupBlock nextTg = tg.applyEntryPatchesFromMaps(epMaps);
                String title = patch.containsKey("title") ? MiniJson.str(patch, "title", nextTg.title()) : null;
                String summary = patch.containsKey("summary") ? MiniJson.str(patch, "summary", nextTg.summary()) : null;
                String status = patch.containsKey("status") ? MiniJson.str(patch, "status", nextTg.status()) : null;
                return (title != null || summary != null || status != null)
                    ? nextTg.withPatch(title, summary, status, null)
                    : nextTg;
            }
            String title = patch.containsKey("title") ? MiniJson.str(patch, "title", tg.title()) : null;
            String summary = patch.containsKey("summary") ? MiniJson.str(patch, "summary", tg.summary()) : null;
            String status = patch.containsKey("status") ? MiniJson.str(patch, "status", tg.status()) : null;
            List<ToolEntry> items = patch.containsKey("items")
                ? BlockCodec.decodeToolEntries(MiniJson.asArr(patch.get("items")))
                : null;
            return tg.withPatch(title, summary, status, items);
        }
        if (cur instanceof PermCardBlock pc) {
            String decision = patch.containsKey("decision") ? MiniJson.str(patch, "decision", pc.decision()) : null;
            boolean resolved = MiniJson.bool(patch, "resolved", pc.resolved());
            return pc.withDecision(decision, resolved);
        }
        if (cur instanceof NoteBlock nb) {
            String text = patch.containsKey("text") ? MiniJson.str(patch, "text", nb.text()) : null;
            String kind = patch.containsKey("kind") ? MiniJson.str(patch, "kind", nb.kind()) : null;
            return nb.withPatch(text, kind);
        }
        if (cur instanceof MsgHeaderBlock mh) {
            boolean streaming = MiniJson.bool(patch, "streaming", mh.streaming());
            String badge = patch.containsKey("badge") ? MiniJson.str(patch, "badge", mh.badge()) : null;
            return mh.withStreaming(streaming, badge);
        }
        if (cur instanceof MsgFooterBlock mf) {
            String meta = patch.containsKey("meta") ? MiniJson.str(patch, "meta", mf.meta()) : null;
            Boolean streaming = patch.containsKey("streaming") ? MiniJson.bool(patch, "streaming", mf.streaming()) : null;
            return mf.withPatch(meta, streaming);
        }
        if (cur instanceof ParagraphBlock pb) {
            String text = patch.containsKey("text") ? MiniJson.str(patch, "text", pb.text()) : null;
            List<InlineSpan> spans = patch.containsKey("spans")
                ? BlockCodec.decodeSpans(MiniJson.asArr(patch.get("spans")))
                : null;
            return pb.withText(text, spans);
        }
        if (cur instanceof AgMarkBlock am) {
            String name = patch.containsKey("name") ? MiniJson.str(patch, "name", am.name()) : am.name();
            String status = patch.containsKey("status") ? MiniJson.str(patch, "status", am.status()) : am.status();
            String text = patch.containsKey("text") ? MiniJson.str(patch, "text", am.text()) : am.text();
            return new AgMarkBlock(am.blockId(), am.msgId(), am.role(), name, status, text);
        }
        return cur;
    }

    private static boolean matchesId(String entryId, String t1, String t2) {
        if (entryId == null || entryId.isEmpty()) return false;
        return (!t1.isEmpty() && entryId.equals(t1)) || (!t2.isEmpty() && entryId.equals(t2));
    }

    private static boolean isPendingStatus(String status) {
        return "background".equals(status) || "running".equals(status) || "unknown".equals(status);
    }

    private static String normalizeStatus(String raw, boolean ok) {
        if (raw == null || raw.isEmpty()) return ok ? "done" : "error";
        return switch (raw) {
            case "completed", "done" -> "done";
            case "failed", "error" -> "error";
            case "cancelled", "canceled" -> "cancelled";
            case "stopped" -> "stopped";
            default -> ok ? "done" : "error";
        };
    }
}
