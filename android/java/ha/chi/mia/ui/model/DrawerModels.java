package ha.chi.mia.ui.model;

import java.util.List;

/**
 * 纯 JVM 左栏抽屉、全文搜索、回收站、书签与子代理联络簿不可变记录（零 Android 依赖）。
 */
public final class DrawerModels {
    private DrawerModels() {}

    public record SearchHit(
        String id,
        String title,
        String snippet,
        int count,
        boolean inTitle,
        long mtime,
        long pinned,
        int sizeKb,
        String cwd
    ) {
        public SearchHit {
            id = UiBlock.safe(id);
            title = title == null || title.isEmpty() ? "(无标题)" : title;
            snippet = UiBlock.safe(snippet);
            cwd = UiBlock.safe(cwd);
        }

        public SessionSummary toSummary() {
            return new SessionSummary(id, title, mtime, pinned, false, sizeKb, cwd);
        }
    }

    public record SearchResultPage(String query, List<SearchHit> results, int total) {
        public SearchResultPage {
            query = UiBlock.safe(query);
            results = results == null ? List.of() : List.copyOf(results);
        }
    }

    public record TrashItem(
        String id,
        String title,
        long deletedAt,
        long sizeBytes,
        boolean purgePending
    ) {
        public TrashItem {
            id = UiBlock.safe(id);
            title = title == null || title.isEmpty() ? id : title;
        }
    }

    public record TrashPage(List<TrashItem> items, int keepDays) {
        public TrashPage {
            items = items == null ? List.of() : List.copyOf(items);
            keepDays = keepDays > 0 ? keepDays : 30;
        }
    }

    public record BookmarkItem(
        String id,
        String sid,
        String title,
        String uuid,
        long off,
        int para,
        String role,
        String excerpt,
        long at
    ) {
        public BookmarkItem {
            id = UiBlock.safe(id);
            sid = UiBlock.safe(sid);
            title = UiBlock.safe(title);
            uuid = UiBlock.safe(uuid);
            role = "user".equals(role) ? "user" : "assistant";
            excerpt = UiBlock.safe(excerpt);
        }
    }

    public record AgentRecord(
        String id,
        String tool,
        String name,
        String parent,
        String by,
        int depth,
        String status,
        long at,
        long runAt,
        long endAt,
        int steps,
        String now,
        String why,
        String brief,
        String report
    ) {
        public AgentRecord {
            id = UiBlock.safe(id);
            tool = UiBlock.safe(tool);
            name = name == null || name.isEmpty() ? "agent" : name;
            parent = UiBlock.safe(parent);
            by = by == null || by.isEmpty() ? "main" : by;
            depth = Math.max(1, depth);
            status = status == null || status.isEmpty() ? "done" : status;
            now = UiBlock.safe(now);
            why = UiBlock.safe(why);
            brief = UiBlock.safe(brief);
            report = UiBlock.safe(report);
        }
    }

    public record AgentStepItem(
        String role,
        String id,
        String name,
        String summary,
        String text,
        boolean ok,
        boolean cancelled
    ) {
        public AgentStepItem {
            role = UiBlock.safe(role);
            id = UiBlock.safe(id);
            name = UiBlock.safe(name);
            summary = UiBlock.safe(summary);
            text = UiBlock.safe(text);
        }
    }

    public record SessionGroup(String key, String label, List<SessionSummary> items) {
        public SessionGroup {
            key = UiBlock.safe(key);
            label = UiBlock.safe(label);
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
