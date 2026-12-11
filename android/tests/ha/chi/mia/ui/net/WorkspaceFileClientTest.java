package ha.chi.mia.ui.net;

/** Content-Range contract without a running Android or a private gateway. */
public final class WorkspaceFileClientTest {
    private static int passed;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
    public static void main(String[] args) {
        check(WorkspaceFileClient.rangeHasMore("bytes 0-7/64", 8), "file has more than the prefix");
        check(!WorkspaceFileClient.rangeHasMore("bytes 0-7/8", 8), "206 can contain the entire small file");
        check(WorkspaceFileClient.rangeHasMore("bytes 0-7/*", 8), "unknown total is conservatively marked partial");
        check(WorkspaceFileClient.rangeHasMore(null, 8), "missing header cannot be declared complete");
        check(WorkspaceFileClient.rangeHasMore("invalid", 8), "malformed header cannot be declared complete");
        check(WorkspaceFileClient.rangeHasMore("bytes 100-107/8", 8), "invalid offsets are not treated as complete");
        System.out.println("PASS WorkspaceFileClientTest (" + passed + " assertions)");
    }
}
