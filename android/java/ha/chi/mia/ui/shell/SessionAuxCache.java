package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 会话级附属缓存（子代理联络簿与书签索引，从 NativeChatController 抽出保持单文件 ≤ 450 行）。
 */
final class SessionAuxCache {
    private final List<DrawerModels.AgentRecord> allAgents = new ArrayList<>();
    private final Set<String> bookmarkedUuids = new HashSet<>();
    private final Map<String, List<String>> bookmarkIdsByUuid = new HashMap<>();

    void clear() {
        allAgents.clear();
        bookmarkedUuids.clear();
        bookmarkIdsByUuid.clear();
    }

    void replaceAgents(List<DrawerModels.AgentRecord> list) {
        allAgents.clear();
        if (list != null) allAgents.addAll(list);
    }

    void replaceBookmarks(List<DrawerModels.BookmarkItem> list) {
        bookmarkedUuids.clear();
        bookmarkIdsByUuid.clear();
        if (list == null) return;
        for (DrawerModels.BookmarkItem bm : list) {
            if (!bm.uuid().isEmpty()) {
                bookmarkedUuids.add(bm.uuid());
                bookmarkIdsByUuid.computeIfAbsent(bm.uuid(), k -> new ArrayList<>()).add(bm.id());
            }
        }
    }

    List<DrawerModels.AgentRecord> agentsForToolIds(List<String> toolIds) {
        if (toolIds == null || toolIds.isEmpty() || allAgents.isEmpty()) return List.of();
        Set<String> tset = new HashSet<>(toolIds);
        List<DrawerModels.AgentRecord> out = new ArrayList<>();
        Set<String> rootIds = new HashSet<>();
        for (DrawerModels.AgentRecord a : allAgents) {
            if (tset.contains(a.tool())) {
                out.add(a);
                rootIds.add(a.id());
            }
        }
        if (out.isEmpty()) return List.of();
        for (DrawerModels.AgentRecord a : allAgents) {
            if (!a.parent().isEmpty() && rootIds.contains(a.parent()) && !out.contains(a)) {
                out.add(a);
            }
        }
        return out;
    }

    boolean isMessageBookmarked(String msgId) {
        String uuid = DrawerLogic.extractUuidFromMsgId(msgId);
        return !uuid.isEmpty() && bookmarkedUuids.contains(uuid);
    }

    List<String> bookmarkIdsForMsg(String msgId) {
        String uuid = DrawerLogic.extractUuidFromMsgId(msgId);
        if (uuid.isEmpty()) return List.of();
        List<String> ids = bookmarkIdsByUuid.get(uuid);
        return ids == null ? List.of() : List.copyOf(ids);
    }
}
