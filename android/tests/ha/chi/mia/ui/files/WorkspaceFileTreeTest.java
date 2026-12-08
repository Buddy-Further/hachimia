package ha.chi.mia.ui.files;

import ha.chi.mia.ui.model.WorkspaceFiles;
import java.util.ArrayList;
import java.util.List;

/** Host-JVM behavior tests for the tree; does not instantiate RecyclerView. */
public final class WorkspaceFileTreeTest {
    private static int passed;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
    private static WorkspaceFiles.Directory folder(String path, WorkspaceFiles.Entry... children) {
        return new WorkspaceFiles.Directory(path, WorkspaceFiles.parent(path), List.of(children), List.of(), false);
    }
    private static WorkspaceFiles.Entry dir(String name) { return new WorkspaceFiles.Entry(name, true, "dir"); }
    private static WorkspaceFiles.Entry file(String name) { return new WorkspaceFiles.Entry(name, false, "text"); }

    public static void run() {
        WorkspaceFileTree t = new WorkspaceFileTree();
        t.reset(folder("/repo", dir("src"), dir("link"), file("README.md")));
        check(t.rows().size() == 3 && !t.isOpen("/repo/src"), "directory entries start collapsed");
        check(t.open("/repo/src") && t.rows().get(0).loading(), "first open begins an async load");
        check(!t.open("/repo/src"), "repeated taps don't duplicate the in-flight request");
        t.close("/repo/src");
        t.completed("/repo/src", folder("/repo/src", file("Foo.java")), "");
        check(t.rows().size() == 3 && !t.hasVisiblePath("/repo/src/Foo.java"), "late result of closed branch is cached, not shown");
        check(!t.open("/repo/src") && t.rows().get(1).path().equals("/repo/src/Foo.java")
            && t.rows().get(1).depth() == 1, "reopening inserts children before the next sibling without refetching");
        check(t.open("/repo/link"), "start symlink lookup");
        t.completed("/repo/link", folder("/other", file("Foo.java")), "");
        check(t.rows().stream().anyMatch(row -> row.path().equals("/repo/link/Foo.java")),
            "symlink content keeps the browsed path rather than conflicting with another branch");
        t.reset(folder("/next", dir("new")));
        t.completed("/repo/src", folder("/repo/src", file("Late.java")), "");
        check(t.rows().size() == 1 && t.rows().get(0).path().equals("/next/new"), "switching work roots discards stale branch data");
        check(t.open("/next/new"), "new root starts its own request");
        t.completed("/next/new", null, "denied");
        check(t.rows().get(0).error().equals("denied") && t.open("/next/new"), "error belongs to the folder row and can be retried");
        t.cancelLoads();
        check(!t.rows().get(0).loading() && t.open("/next/new"), "closing the pane cancels pending tree state");

        var entries = new ArrayList<WorkspaceFiles.Entry>();
        for (int i = 0; i < 1000; i++) entries.add(file("x" + i));
        t.reset(folder("/big", dir("a"), dir("b"), dir("c")));
        for (String name : List.of("a", "b", "c")) {
            String path = "/big/" + name;
            t.open(path);
            t.completed(path, new WorkspaceFiles.Directory(path, "/big", entries, List.of(), false), "");
        }
        check(t.rows().size() == 2500 && t.partial(), "very wide trees cap row count and tell the user");
        System.out.println("PASS WorkspaceFileTreeTest (" + passed + " assertions)");
    }

    public static void main(String[] args) { run(); }
}
