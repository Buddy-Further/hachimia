package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 JVM 增量块归约器（与 gateway/gw/ui-blocks.js applyNativePatch 双向等价）：
 * - 支持 patch_blocks / update_block / reset_msg / reset_live；
 * - 强制丢弃过期 schemaEpoch 乱序补丁；
 * - 支持跨页 tool_result 关联与 8 页消息/页边界窗口裁剪。
 */
public final class BlockReducer {
    public static final int MAX_CACHED_PAGES = 8;

    public record Document(int schemaEpoch, List<UiBlock> blocks, Map<String, ToolResultPatch> toolResults) {
        public Document {
            schemaEpoch = Math.max(1, schemaEpoch);
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
            toolResults = toolResults == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(toolResults));
        }

        public static Document empty(int epoch) {
            return new Document(epoch, List.of(), Collections.emptyMap());
        }
    }

    public record PageSlice(String pageCursor, int blockCount) {}

    public record PagedWindow(
        List<UiBlock> blocks,
        List<PageSlice> pages,
        String oldestCursor,
        boolean hasMoreOlder,
        int droppedFromBottom
    ) {}

    private BlockReducer() {}

    public static Document applyEvent(Document doc, NativeStreamEvent ev) {
        return applyEvent(doc, ev, 0);
    }

    public static Document applyEvent(Document doc, NativeStreamEvent ev, int droppedFromBottom) {
        if (doc == null) doc = Document.empty(1);
        if (ev == null) return doc;

        if (ev instanceof NativeStreamEvent.ResetLive rl) {
            if (rl.schemaEpoch() <= doc.schemaEpoch()) return doc;
            List<UiBlock> kept = new ArrayList<>(doc.blocks().size());
            for (UiBlock b : doc.blocks()) {
                if (!b.msgId().startsWith("live:")) kept.add(b);
            }
            return new Document(rl.schemaEpoch(), kept, doc.toolResults());
        }

        if (ev instanceof NativeStreamEvent.PatchBlocks pb) {
            if (pb.schemaEpoch() < doc.schemaEpoch()) return doc;
            int nextEpoch = Math.max(doc.schemaEpoch(), pb.schemaEpoch());
            List<UiBlock> list = new ArrayList<>(doc.blocks());
            int first = -1, count = 0;
            for (int i = 0; i < list.size(); i++) {
                if (pb.msgId().equals(list.get(i).msgId())) {
                    if (first < 0) first = i;
                    count++;
                }
            }
            // 断层保护：底部最新页已裁剪出内存窗口时，禁止将未出现的 live:* 块直接追加到历史窗口末尾
            if (first < 0 && droppedFromBottom > 0 && pb.msgId().startsWith("live:")) {
                return doc;
            }
            List<UiBlock> incoming = correlateList(pb.blocks(), doc.toolResults());
            if (first < 0) {
                list.addAll(incoming);
            } else if (pb.fromIndex() == 0 && pb.deleteCount() == 0
                && !incoming.isEmpty()
                && incoming.get(0).blockId().equals(list.get(first).blockId())) {
                // SSE 整轮重放与初始页 liveBlocks 重叠时的幂等去重：整段替换该 msgId
                list.subList(first, first + count).clear();
                list.addAll(first, incoming);
            } else {
                int from = Math.max(0, Math.min(count, pb.fromIndex()));
                int del = Math.max(0, Math.min(count - from, pb.deleteCount()));
                if (del > 0) list.subList(first + from, first + from + del).clear();
                list.addAll(first + from, incoming);
            }
            return new Document(nextEpoch, list, doc.toolResults());
        }

        if (ev instanceof NativeStreamEvent.UpdateBlock ub) {
            if (ub.schemaEpoch() < doc.schemaEpoch()) return doc;
            int nextEpoch = Math.max(doc.schemaEpoch(), ub.schemaEpoch());
            List<UiBlock> list = new ArrayList<>(doc.blocks());
            for (int i = 0; i < list.size(); i++) {
                UiBlock cur = list.get(i);
                if (!ub.blockId().equals(cur.blockId())) continue;
                list.set(i, patchBlock(cur, ub.patch()));
                break;
            }
            return new Document(nextEpoch, list, doc.toolResults());
        }

        if (ev instanceof NativeStreamEvent.ResetMsg rm) {
            if (rm.schemaEpoch() < doc.schemaEpoch()) return doc;
            int nextEpoch = Math.max(doc.schemaEpoch(), rm.schemaEpoch());
            List<UiBlock> list = new ArrayList<>(doc.blocks());
            int first = -1, count = 0;
            for (int i = 0; i < list.size(); i++) {
                if (rm.msgId().equals(list.get(i).msgId())) {
                    if (first < 0) first = i;
                    count++;
                }
            }
            if (first < 0 && droppedFromBottom > 0 && rm.msgId().startsWith("live:")) {
                return doc;
            }
            List<UiBlock> rep = correlateList(rm.blocks(), doc.toolResults());
            if (first < 0) {
                list.addAll(rep);
            } else {
                list.subList(first, first + count).clear();
                list.addAll(first, rep);
            }
            return new Document(nextEpoch, list, doc.toolResults());
        }

        return doc;
    }

    /** 合并新老两页并执行跨页 tool_result 关联与 blockId 去重。 */
    public static Document prependOlderPage(Document current, NativeSessionPage older) {
        Map<String, ToolResultPatch> mergedResults = new LinkedHashMap<>(current.toolResults());
        mergedResults.putAll(older.toolResults());

        Set<String> existingIds = new HashSet<>(current.blocks().size());
        for (UiBlock b : current.blocks()) existingIds.add(b.blockId());

        List<UiBlock> combined = new ArrayList<>(older.blocks().size() + current.blocks().size());
        for (UiBlock b : older.blocks()) {
            if (!existingIds.contains(b.blockId())) {
                combined.add(correlateSingle(b, mergedResults));
            }
        }
        for (UiBlock b : current.blocks()) {
            combined.add(correlateSingle(b, mergedResults));
        }
        int nextEpoch = Math.max(current.schemaEpoch(), older.schemaEpoch());
        return new Document(nextEpoch, combined, mergedResults);
    }

    /** 按页边界裁剪至最多 maxPages 页（委托 PageWindowReducer 执行，保持公共签名兼容）。 */
    public static PagedWindow trimPagesFromBottom(
        List<UiBlock> blocks,
        List<PageSlice> pages,
        String oldestCursor,
        boolean hasMoreOlder,
        int maxPages
    ) {
        return PageWindowReducer.trimPagesFromBottom(blocks, pages, oldestCursor, hasMoreOlder, maxPages);
    }

    private static List<UiBlock> correlateList(List<UiBlock> list, Map<String, ToolResultPatch> results) {
        if (results == null || results.isEmpty() || list.isEmpty()) return list;
        List<UiBlock> out = new ArrayList<>(list.size());
        for (UiBlock b : list) out.add(correlateSingle(b, results));
        return out;
    }

    private static UiBlock correlateSingle(UiBlock b, Map<String, ToolResultPatch> results) {
        if (b instanceof ToolGroupBlock tg && results != null && !results.isEmpty()) {
            return tg.applyToolResults(results);
        }
        return b;
    }

    private static UiBlock patchBlock(UiBlock cur, Map<String, Object> patch) {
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
        return cur;
    }
}
